package com.freetime.app

import android.content.ComponentName
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.VibrationEffect
import android.os.Vibrator
import android.util.Log
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ButtonDefaults
import com.freetime.app.ui.components.telegram.Button
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.lifecycleScope
import com.freetime.app.api.FreeTimeApiService
import com.freetime.app.notifications.NotificationHelper
import com.freetime.app.services.CallForegroundService
import com.freetime.app.services.CallManagementService
import com.freetime.app.services.WebSocketManager
import com.freetime.app.ui.theme.DarkCard
import com.freetime.app.ui.theme.ErrorRed
import com.freetime.app.ui.theme.FreeTimeTheme
import com.freetime.app.ui.theme.PrimaryMagenta
import com.freetime.app.ui.theme.SuccessGreen
import com.freetime.app.ui.theme.White
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.URL

/**
 * Full-screen incoming call UI shown when the app is in the background or the
 * device is locked (registered with `showWhenLocked` + `turnScreenOn`).
 *
 * The activity binds to [CallManagementService] so the decline action can send
 * the rejection over the signalling socket, and starts [CallForegroundService]
 * to keep the call session alive while this screen is visible.
 */
class IncomingCallActivity : ComponentActivity() {

    private val audioPermissionRequest = 4123
    private var callService: CallManagementService? = null
    private var isBound = false
    private var isCallHandled = false
    private var callAccepted = false
    private var activeCallId = ""
    private var activeCallerId = ""
    private var callListener: WebSocketManager.WebSocketListener? = null

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val binder = service as? CallManagementService.CallBinder ?: return
            callService = binder.getService()
            isBound = true
            Log.d(TAG, " Bound to CallManagementService")
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            callService = null
            isBound = false
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                    WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON or
                    WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
            )
        }

        bindService(
            Intent(this, CallManagementService::class.java),
            serviceConnection,
            BIND_AUTO_CREATE
        )

        val callerName = getIntent().getStringExtra("CALLER_NAME")
            ?: getIntent().getStringExtra("callerName")
            ?: DEFAULT_CALLER_NAME
        val callerId = getIntent().getStringExtra("CALLER_ID")
            ?: getIntent().getStringExtra("callerId")
            ?: ""
        val callId = getIntent().getStringExtra("CALL_ID")
            ?: getIntent().getStringExtra("callId")
            ?: ""
        val callType = getIntent().getStringExtra("CALL_TYPE")
            ?: getIntent().getStringExtra("callType")
            ?: "audio"
        val callerAvatarUrl = getIntent().getStringExtra("CALLER_AVATAR")
            ?: getIntent().getStringExtra("callerAvatar")
            ?: ""
        val offerSdp = getIntent().getStringExtra("OFFER_SDP")
            ?: getIntent().getStringExtra("offerSdp")
            ?: ""
        activeCallId = callId
        activeCallerId = callerId
        // Stash the offer process-wide so the chat screen can answer even when
        // this activity is finished before its socket listener is registered.
        com.freetime.app.webrtc.CallSignaling.rememberIncoming(
            callId, callerId, callerName, callType, offerSdp
        )
        registerCallListener()

        // Ring only on the receiving device; the caller never rings.
        CallForegroundService.start(this, callId, true, callType, callerName)

        Log.d(
            TAG,
            " Activity launched - callId: $callId, offer available: ${offerSdp.isNotEmpty()}, " +
                "offer length: ${offerSdp.length}"
        )

        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(
                arrayOf(android.Manifest.permission.RECORD_AUDIO),
                audioPermissionRequest
            )
        }
        // The foreground service owns the (single) continuous vibration.

        setContent {
            FreeTimeTheme {
                Surface(modifier = Modifier.fillMaxSize(), color = Color(0xFF0A0E27)) {
                    var callerBitmap by remember { mutableStateOf<Bitmap?>(null) }
                    var elapsedSeconds by remember { mutableStateOf(0) }

                    LaunchedEffect(Unit) {
                        var seconds = 0
                        while (true) {
                            delay(1000)
                            seconds++
                            elapsedSeconds = seconds
                            if (seconds >= RING_TIMEOUT_SECONDS) {
                                Log.d(TAG, " Call timeout after $RING_TIMEOUT_SECONDS seconds")
                                declineCall(callerId, callId)
                                return@LaunchedEffect
                            }
                        }
                    }

                    LaunchedEffect(callerAvatarUrl) {
                        Log.d(
                            TAG,
                            " Avatar LaunchedEffect triggered - URL: $callerAvatarUrl, " +
                                "empty: ${callerAvatarUrl.isEmpty()}"
                        )
                        if (callerAvatarUrl.isEmpty()) {
                            Log.d(TAG, " Avatar URL is null or empty - will show initials")
                            return@LaunchedEffect
                        }
                        try {
                            callerBitmap = withContext(Dispatchers.IO) {
                                loadAvatarBitmap(callerAvatarUrl)
                            }
                        } catch (e: Exception) {
                            Log.e(TAG, " Avatar loading exception: ${e.message}")
                        }
                    }

                    IncomingCallScreen(
                        callerName = callerName,
                        callType = callType,
                        callerAvatar = callerBitmap,
                        elapsedSeconds = elapsedSeconds,
                        onAccept = { acceptCall(callerId, callId) },
                        onDecline = { declineCall(callerId, callId) }
                    )
                }
            }
        }
    }

    private fun registerCallListener() {
        if (callListener != null) return
        val listener = object : WebSocketManager.WebSocketListener {
            override fun onCallEnded(callData: WebSocketManager.CallEndedData) {
                if (callData.callId.isNotEmpty() && activeCallId.isNotEmpty() &&
                    callData.callId != activeCallId
                ) return
                runOnUiThread { remoteEnded("Call ended") }
            }

            override fun onCallRejected(callData: WebSocketManager.CallRejectedData) {
                if (callData.callId.isNotEmpty() && activeCallId.isNotEmpty() &&
                    callData.callId != activeCallId
                ) return
                runOnUiThread { remoteEnded("Call declined") }
            }
        }
        callListener = listener
        try {
            WebSocketManager.getInstance().addListener(listener)
        } catch (e: Exception) {
            Log.w(TAG, " Could not register call listener: ${e.message}")
        }
    }

    private fun remoteEnded(message: String) {
        if (isFinishing || isDestroyed) return
        Log.d(TAG, " Remote call ended: $message")
        isCallHandled = true
        com.freetime.app.webrtc.CallSignaling.forgetIncoming(activeCallId)
        NotificationHelper.cancelCallNotification(this, activeCallerId, activeCallId)
        (getSystemService(VIBRATOR_SERVICE) as? Vibrator)?.cancel()
        CallForegroundService.stop(this, activeCallId)
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
        finish()
    }

    private fun acceptCall(callerId: String, callId: String) {
        if (isCallHandled) {
            Toast.makeText(this, "Call already being processed...", Toast.LENGTH_SHORT).show()
            return
        }
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            isCallHandled = true
            callAccepted = true
            vibrateSuccess()
            NotificationHelper.cancelCallNotification(this, callerId, callId)
            val navIntent = Intent(this, MainActivity::class.java).apply {
                putExtra("CHAT_ID", callerId)
                putExtra("CALL_ID", callId)
                putExtra("ACCEPT_CALL", true)
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            startActivity(navIntent)
            finish()
        } else {
            Toast.makeText(
                this,
                "Please grant microphone permission to answer calls",
                Toast.LENGTH_LONG
            ).show()
            requestPermissions(
                arrayOf(android.Manifest.permission.RECORD_AUDIO),
                audioPermissionRequest
            )
        }
    }

    private fun declineCall(callerId: String, callId: String) {
        if (isCallHandled) {
            finish()
            return
        }
        isCallHandled = true
        if (!com.freetime.app.webrtc.CallSignaling.beginTerminate(callId)) {
            finish()
            return
        }
        com.freetime.app.webrtc.CallSignaling.forgetIncoming(callId)
        vibrateCancel()
        NotificationHelper.cancelCallNotification(this, callerId, callId)
        val service = callService
        if (service != null) {
            service.rejectCall(callId)
        } else if (callId.isNotEmpty()) {
            // The service may not be bound yet if the user declines within the
            // first moments of ringing. Fall back to the REST endpoint so the
            // caller is never left ringing.
            lifecycleScope.launch(Dispatchers.IO) {
                try {
                    FreeTimeApiService(applicationContext).rejectCall(callId, "Declined")
                } catch (e: Exception) {
                    Log.w(TAG, " Reject fallback failed: ${e.message}")
                }
            }
        }
        finish()
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        if (intent != null) {
            setIntent(intent)
            Log.d(TAG, " onNewIntent called - updated intent extras")
            val newCallId = intent.getStringExtra("CALL_ID") ?: ""
            val newOfferSdp = intent.getStringExtra("OFFER_SDP") ?: ""
            if (newCallId.isNotEmpty()) {
                activeCallId = newCallId
                activeCallerId = intent.getStringExtra("CALLER_ID") ?: activeCallerId
            }
            Log.d(
                TAG,
                " New intent received - callId: $newCallId, offer available: ${newOfferSdp.isNotEmpty()}"
            )
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        callListener?.let {
            try {
                WebSocketManager.getInstance().removeListener(it)
            } catch (e: Exception) {
                Log.w(TAG, " Could not remove call listener: ${e.message}")
            }
        }
        callListener = null
        if (isBound) {
            unbindService(serviceConnection)
            isBound = false
        }
        (getSystemService(VIBRATOR_SERVICE) as? Vibrator)?.cancel()
        // When the user accepted, MainActivity now owns the call and keeps the
        // foreground service alive. Stopping it here would race the handover
        // and make Android kill the service for missing startForeground().
        if (!callAccepted) {
            CallForegroundService.stop(this, activeCallId)
        }
    }

    private fun vibrateIncomingCall() {
        vibratePattern(longArrayOf(0, 500, 200, 500))
    }

    private fun vibrateSuccess() {
        vibratePattern(longArrayOf(0, 50, 30, 50))
    }

    private fun vibrateCancel() {
        vibratePattern(longArrayOf(0, 100, 50, 100))
    }

    private fun vibratePattern(pattern: LongArray) {
        try {
            val vibrator = getSystemService(VIBRATOR_SERVICE) as? Vibrator ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vibrator.vibrate(VibrationEffect.createWaveform(pattern, 0))
            } else {
                @Suppress("DEPRECATION")
                vibrator.vibrate(pattern, 0)
            }
        } catch (e: Exception) {
            // some devices (notably emulators) report vibration but reject it
        }
    }

    private fun loadAvatarBitmap(avatarUrl: String): Bitmap? {
        return try {
            val baseUrl = BuildConfig.MAIN_SERVER_URL.trimEnd('/')
            Log.d(TAG, " Base URL: $baseUrl")
            Log.d(TAG, " Avatar URL from intent: $avatarUrl")
            val constructedUrl = if (!avatarUrl.startsWith("http", ignoreCase = true)) {
                if (avatarUrl.startsWith("/")) baseUrl + avatarUrl else "$baseUrl/$avatarUrl"
            } else {
                Log.d(TAG, " Avatar URL is absolute (starts with http)")
                avatarUrl
            }
            Log.d(TAG, " Loading avatar from: $constructedUrl")
            val connection = URL(constructedUrl).openConnection().apply {
                connectTimeout = AVATAR_TIMEOUT_MS
                readTimeout = AVATAR_TIMEOUT_MS
            }
            connection.getInputStream().use { input ->
                val bitmap = BitmapFactory.decodeStream(input)
                if (bitmap != null) {
                    Log.d(
                        TAG,
                        " Avatar bitmap loaded successfully - size: ${bitmap.width}x${bitmap.height}"
                    )
                } else {
                    Log.e(TAG, " BitmapFactory.decodeStream returned null")
                }
                bitmap
            }
        } catch (e: Exception) {
            Log.e(TAG, " Failed to load avatar: ${e.message} - Class: ${e.javaClass.simpleName}")
            null
        }
    }

    private companion object {
        const val TAG = "IncomingCall"
        const val DEFAULT_CALLER_NAME = "Someone"
        const val RING_TIMEOUT_SECONDS = 60
        const val AVATAR_TIMEOUT_MS = 5_000
    }
}

/**
 * Full-screen ringing UI for an incoming call.
 *
 * [callType] is "audio" or "video"; a non-null [callerAvatar] is drawn inside
 * the avatar circle while the [callerName] initials are used as a fallback.
 * [elapsedSeconds] drives the ringing duration shown under the name.
 */
@Composable
fun IncomingCallScreen(
    callerName: String,
    callType: String,
    callerAvatar: Bitmap?,
    elapsedSeconds: Int,
    onAccept: () -> Unit,
    onDecline: () -> Unit
) {
    val isVideo = callType.equals("video", ignoreCase = true)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text(
            text = if (isVideo) "Incoming video call" else "Incoming audio call",
            color = White.copy(alpha = 0.8f),
            fontSize = 18.sp,
            fontWeight = FontWeight.Light,
            textAlign = TextAlign.Center
        )

        Spacer(Modifier.height(40.dp))

        Box(
            modifier = Modifier
                .size(140.dp)
                .clip(CircleShape)
                .background(DarkCard),
            contentAlignment = Alignment.Center
        ) {
            val avatar = callerAvatar
            if (avatar != null) {
                Image(
                    bitmap = avatar.asImageBitmap(),
                    contentDescription = "Caller avatar",
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                Text(
                    text = callerName.take(2).uppercase(),
                    color = PrimaryMagenta,
                    fontSize = 48.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }

        Spacer(Modifier.height(40.dp))

        Text(
            text = callerName,
            color = White,
            fontSize = 32.sp,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center
        )

        Spacer(Modifier.height(16.dp))

        Text(
            text = if (elapsedSeconds > 0) {
                val minutes = elapsedSeconds / 60
                val seconds = elapsedSeconds % 60
                "Ringing... %02d:%02d".format(minutes, seconds)
            } else {
                "Ringing..."
            },
            color = White.copy(alpha = 0.7f),
            fontSize = 16.sp
        )

        Spacer(Modifier.height(64.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Button(
                onClick = onDecline,
                shape = CircleShape,
                colors = ButtonDefaults.buttonColors(containerColor = ErrorRed),
                modifier = Modifier.size(76.dp)
            ) {
                Text(text = "\u2715", color = White, fontSize = 30.sp)
            }
            Spacer(Modifier.width(48.dp))
            Button(
                onClick = onAccept,
                shape = CircleShape,
                colors = ButtonDefaults.buttonColors(containerColor = SuccessGreen),
                modifier = Modifier.size(76.dp)
            ) {
                Text(text = "\u2713", color = White, fontSize = 30.sp)
            }
        }

        Spacer(Modifier.height(16.dp))

        Text(
            text = "Microphone permission is required to answer",
            color = White.copy(alpha = 0.5f),
            fontSize = 12.sp,
            textAlign = TextAlign.Center
        )
    }
}