package com.freetime.app.services

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.BitmapFactory
import android.os.Build
import android.os.Binder
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import com.freetime.app.MainActivity
import com.freetime.app.R
import com.freetime.app.api.FreeTimeApiService
import com.freetime.app.notifications.NotificationHelper
import com.freetime.app.webrtc.WebRTCManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.webrtc.IceCandidate
import org.webrtc.PeerConnection
import org.webrtc.SessionDescription
import java.util.UUID

class CallManagementService : Service() {
    private lateinit var apiService: FreeTimeApiService
    private var audioRouter: CallAudioRouter? = null
    private var webRtcManager: WebRTCManager? = null

    private val binder = CallBinder()
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val callSessions = LinkedHashMap<String, CallSession>()

    enum class CallType {
        AUDIO,
        VIDEO
    }

    inner class CallBinder : Binder() {
        fun getService(): CallManagementService = this@CallManagementService
    }

    override fun onCreate() {
        super.onCreate()
        Log.d(TAG, " CallManagementService created")
        audioRouter = CallAudioRouter(this)
        apiService = FreeTimeApiService(this)
        NotificationHelper.createNotificationChannels(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Log.d(TAG, "onStartCommand: ${intent?.action}")
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onDestroy() {
        super.onDestroy()
        Log.d(TAG, "CallManagementService destroyed")
        cleanup()
    }

    fun initializeIncomingCallSession(
        callId: String,
        remoteUserId: String,
        remoteUsername: String,
        callType: CallType,
        offerSdp: String = ""
    ) {
        if (callSessions.containsKey(callId)) return
        val session = CallSession(
            callId = callId,
            remoteUserId = remoteUserId,
            remoteUsername = remoteUsername,
            callType = callType,
            remoteSdpOffer = offerSdp
        )
        callSessions[callId] = session
        Log.d(TAG, " Session initialized: $callId, offer available: ${offerSdp.length > 0}, offer length: ${offerSdp.length}")
    }

    fun startForegroundForCall(callId: String) {
        val session = callSessions[callId] ?: return

        val intent = Intent(this, MainActivity::class.java).apply {
            putExtra("chatId", session.remoteUserId)
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification: Notification = NotificationCompat.Builder(this, CALL_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setLargeIcon(BitmapFactory.decodeResource(resources, R.drawable.freetime_logo))
            .setColor(getColor(R.color.notification_color))
            .setContentTitle("Ongoing Call")
            .setContentText("In call with ${session.remoteUsername}")
            .setOngoing(true)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setContentIntent(pendingIntent)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE or ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    fun stopForegroundService() {
        stopForeground(STOP_FOREGROUND_REMOVE)
    }

    suspend fun initiateCall(remoteUserId: String, remoteUsername: String, callType: CallType): Result<String> =
        withContext(Dispatchers.Default) {
            try {
                val localCallId = UUID.randomUUID().toString()
                val session = CallSession(
                    callId = localCallId,
                    remoteUserId = remoteUserId,
                    remoteUsername = remoteUsername,
                    callType = callType,
                    isInitiator = true
                )
                callSessions[localCallId] = session

                initWebRtc(localCallId, remoteUserId)
                webRtcManager?.createPeerConnection()
                if (callType == CallType.VIDEO) {
                    webRtcManager?.enableVideo(true)
                }

                val offer = webRtcManager?.createOffer()
                    ?: throw Exception("Offer creation failed")
                val offerJson = offer.toJson().toString()
                session.localSdpOffer = offerJson

                val result = apiService.initiateCall(
                    remoteUserId,
                    callType.name.lowercase(),
                    offerJson
                )
                val error = result.exceptionOrNull()
                if (error == null) {
                    val serverId = result.getOrThrow()
                    callSessions.remove(localCallId)
                    callSessions[serverId] = session.copy(callId = serverId)
                    Result.success(serverId)
                } else {
                    Result.failure(error)
                }
            } catch (e: Exception) {
                Result.failure(e)
            }
        }

    suspend fun createAndSendAnswer(callId: String): String? {
        Log.d(TAG, " createAndSendAnswer START for callId=$callId")
        return try {
            try {
                val session = callSessions[callId]
                if (session == null) {
                    Log.e(TAG, " Session not found for callId=$callId")
                    return null
                }

                initWebRtc(callId, session.remoteUserId)
                Log.d(TAG, " Creating PeerConnection...")
                webRtcManager?.createPeerConnection()

                if (session.callType == CallType.VIDEO) {
                    Log.d(TAG, " Enabling video for call")
                    webRtcManager?.enableVideo(true)
                }

                if (session.remoteSdpOffer.length <= 0) {
                    Log.w(TAG, " No offer SDP available for answer creation")
                    return null
                }

                Log.d(TAG, " Setting remote SDP offer (length=${session.remoteSdpOffer.length})...")
                val offerSdp = if (session.remoteSdpOffer.startsWith("{")) {
                    try {
                        JSONObject(session.remoteSdpOffer).getString("sdp")
                    } catch (e: Exception) {
                        Log.e(TAG, "Failed to parse offer JSON: ${e.message}")
                        session.remoteSdpOffer
                    }
                } else {
                    session.remoteSdpOffer
                }

                try {
                    webRtcManager?.setRemoteDescriptionSuspend(
                        SessionDescription(SessionDescription.Type.OFFER, offerSdp)
                    )
                } catch (e: Exception) {
                    Log.e(TAG, " Failed to set remote description: ${e.message}", e)
                    throw e
                }

                Log.d(TAG, " Remote offer set successfully")
                Log.d(TAG, " Creating answer SDP...")
                val answer = webRtcManager?.createAnswer()
                if (answer == null) {
                    Log.e(TAG, " createAnswer returned null")
                    return null
                }

                val answerJson = answer.toJson().toString()
                session.remoteSdpAnswer = answerJson
                Log.d(TAG, " Answer created successfully (length=${answerJson.length})")
                answerJson
            } catch (e: Exception) {
                Log.e(TAG, " Failed to create answer: ${e.message}", e)
                throw e
            }
        } catch (e: Exception) {
            Log.e(TAG, " CRITICAL ERROR in createAndSendAnswer: ${e.message}", e)
            null
        }
    }

    suspend fun addRemoteIceCandidate(candidateSdp: String, sdpMLineIndex: Int, sdpMid: String?) {
        val candidate = IceCandidate(sdpMid ?: "", sdpMLineIndex, candidateSdp)
        webRtcManager?.addIceCandidate(candidate)
    }

    fun endCall(callId: String) {
        serviceScope.launch {
            apiService.endCall(callId)
            cleanup()
            stopForegroundService()
            callSessions.remove(callId)
        }
    }

    fun rejectCall(callId: String) {
        serviceScope.launch {
            apiService.rejectCall(callId, "")
            cleanup()
            stopForegroundService()
            callSessions.remove(callId)
        }
    }

    fun setMuted(muted: Boolean) {
        webRtcManager?.setMuted(muted)
        Log.d(TAG, if (muted) "Microphone muted" else "Microphone unmuted")
    }

    fun setSpeakerPhoneOn(enabled: Boolean) {
        audioRouter?.setSpeakerphoneOn(enabled)
        Log.d(TAG, if (enabled) "Speakerphone enabled" else "Speakerphone disabled")
    }

    fun isSpeakerPhoneOn(): Boolean {
        return audioRouter?.isSpeakerphoneOn() ?: false
    }

    private fun initWebRtc(callId: String, remoteUserId: String) {
        if (webRtcManager != null) return

        webRtcManager = WebRTCManager(
            this,
            { candidate ->
                serviceScope.launch(Dispatchers.IO) {
                    try {
                        val payload = JSONObject().apply {
                            put("callId", callId)
                            put("to", remoteUserId)
                            put("candidate", candidate.toJson())
                        }
                        WebSocketManager.getInstance().send("call:ice-candidate", payload)
                    } catch (e: Exception) {
                        Log.e(TAG, "Failed to send ICE candidate via WebSocket: ${e.message}")
                        try {
                            apiService.sendIceCandidate(callId, remoteUserId, candidate.toJson().toString())
                        } catch (sendError: Exception) {
                            // fall back failed as well, candidate is dropped
                        }
                    }
                }
            },
            {
                // remote stream added, nothing to do here
            },
            { state ->
                if (state == PeerConnection.PeerConnectionState.CONNECTED) {
                    configureAudioForCall()
                    startForegroundForCall(callId)
                }
            }
        )
    }

    private fun configureAudioForCall() {
        Log.d(TAG, " Configuring audio for call using CallAudioRouter")
        audioRouter?.initializeCallAudio(true)
    }

    private fun cleanup() {
        Log.d(TAG, " Cleaning up audio using CallAudioRouter")
        audioRouter?.cleanupCallAudio()
        webRtcManager?.close()
        webRtcManager = null
        serviceScope.coroutineContext.cancelChildren()
    }

    data class CallSession(
        val callId: String,
        val remoteUserId: String,
        val remoteUsername: String,
        val callType: CallType,
        val isInitiator: Boolean = false,
        var localSdpOffer: String? = null,
        var remoteSdpOffer: String = "",
        var remoteSdpAnswer: String? = null
    )

    companion object {
        private const val NOTIFICATION_ID = 8888
        private const val TAG = "CallMgmtService"

        // the original used NotificationHelper.CALL_CHANNEL_ID ("calls"), which this repo's
        // NotificationHelper does not expose, so the channel id is declared locally
        private const val CALL_CHANNEL_ID = "calls"

        fun start(context: Context) {
            val intent = Intent(context, CallManagementService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }
    }
}

fun SessionDescription.toJson(): JSONObject = JSONObject().apply {
    put("type", type.canonicalForm())
    put("sdp", description)
}

fun IceCandidate.toJson(): JSONObject = JSONObject().apply {
    put("sdp", sdp)
    put("sdpMid", sdpMid)
    put("sdpMLineIndex", sdpMLineIndex)
}
