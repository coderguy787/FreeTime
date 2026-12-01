package com.freetime.app.services

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.os.Build
import android.os.IBinder
import android.os.VibrationEffect
import android.os.Vibrator
import android.util.Log
import androidx.core.app.NotificationCompat
import com.freetime.app.R

/**
 * Foreground service that keeps a call alive.
 *
 * The ringtone/vibration must only play on the device that is *receiving* a
 * call. Outgoing calls and already-active calls start this service with
 * [EXTRA_RING] = false so the caller never hears their own ringtone.
 */
class CallForegroundService : Service() {
    private var mediaPlayer: MediaPlayer? = null
    private var isRinging = false
    private var currentCallId = ""

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val shouldRing = intent?.getBooleanExtra(EXTRA_RING, false) ?: false
        val callType = intent?.getStringExtra(EXTRA_CALL_TYPE) ?: "voice"
        val peerName = intent?.getStringExtra(EXTRA_PEER_NAME) ?: ""
        currentCallId = intent?.getStringExtra(EXTRA_CALL_ID).orEmpty()
        Log.d(TAG, " CallForegroundService started (callId=$currentCallId, ring=$shouldRing)")
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val channel = NotificationChannel(CALL_CHANNEL_ID, "Incoming Calls", NotificationManager.IMPORTANCE_HIGH)
                channel.description = "Foreground service for active calls"
                channel.setShowBadge(true)
                channel.enableVibration(shouldRing)
                val notificationManager = getSystemService("notification") as NotificationManager
                notificationManager.createNotificationChannel(channel)
            }

            val notification: Notification = NotificationCompat.Builder(this, CALL_CHANNEL_ID)
                .setContentTitle(if (shouldRing) "Incoming $callType call" else "FreeTime Call")
                .setContentText(if (shouldRing) peerName.ifBlank { "Calling..." } else "Call in progress...")
                .setSmallIcon(R.drawable.ic_notification)
                .setLargeIcon(BitmapFactory.decodeResource(resources, R.drawable.freetime_logo))
                .setColor(getColor(R.color.notification_color))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setCategory(NotificationCompat.CATEGORY_CALL)
                .setOngoing(true)
                .build()

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(CALL_NOTIFICATION_ID, notification, FOREGROUND_SERVICE_TYPE_MICROPHONE)
            } else {
                startForeground(CALL_NOTIFICATION_ID, notification)
            }
            Log.d(TAG, " Foreground service notification displayed (ring=$shouldRing)")

            if (shouldRing) {
                startRinging()
            } else {
                stopRinging()
            }
        } catch (e: Exception) {
            Log.e(TAG, " Error starting foreground service: ${e.message}", e)
        }
        return START_NOT_STICKY
    }

    private fun startRinging() {
        // Multiple entry points (notification, full-screen activity, in-chat
        // overlay, polling) can ask this service to ring for the same call.
        // Never recreate the player while it is already playing: that is what
        // made the ringtone "restart" every few seconds.
        if (isRinging && mediaPlayer?.isPlaying == true) return
        stopRinging()
        isRinging = true
        try {
            val ringtoneUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
            mediaPlayer = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
                setOnErrorListener { _, _, _ ->
                    // Reset the guard so a later start can try again.
                    isRinging = false
                    false
                }
                setDataSource(this@CallForegroundService, ringtoneUri)
                isLooping = true
                prepare()
                start()
            }

            val vibrator = getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            if (vibrator != null) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    vibrator.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 500, 200, 500), 0))
                } else {
                    @Suppress("DEPRECATION")
                    vibrator.vibrate(longArrayOf(0, 500, 200, 500), 0)
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start ringtone/vibration: ${e.message}", e)
        }
    }

    private fun stopRinging() {
        if (!isRinging) return
        isRinging = false
        try {
            mediaPlayer?.let {
                if (it.isPlaying) it.stop()
                it.release()
            }
            mediaPlayer = null
            val vibrator = getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            vibrator?.cancel()
        } catch (e: Exception) {
            Log.e(TAG, "Error stopping ringtone/vibration: ${e.message}", e)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        super.onDestroy()
        Log.d(TAG, " CallForegroundService destroyed (callId=$currentCallId)")
        stopRinging()
        if (activeCallId == currentCallId) activeCallId = ""
        if (ringingCallId == currentCallId) ringingCallId = ""
    }

    companion object {
        private const val TAG = "CallForegroundService"
        private const val CALL_CHANNEL_ID = "call_foreground_channel"
        private const val CALL_NOTIFICATION_ID = 1337
        private const val FOREGROUND_SERVICE_TYPE_MICROPHONE = 128

        /** true only for incoming calls that should actually ring the device. */
        const val EXTRA_RING = "extra_ring"
        const val EXTRA_CALL_TYPE = "extra_call_type"
        const val EXTRA_PEER_NAME = "extra_peer_name"
        const val EXTRA_CALL_ID = "extra_call_id"

        @Volatile
        private var activeCallId: String = ""

        @Volatile
        private var ringingCallId: String = ""

        /**
         * Single entry point for every caller. Repeated starts for the same
         * call id are ignored, and a second call cannot steal the ringtone
         * while another call is still active.
         */
        @JvmStatic
        fun start(context: Context, callId: String, ring: Boolean, callType: String, peerName: String) {
            if (callId.isEmpty()) return
            synchronized(this) {
                if (ring) {
                    if (ringingCallId == callId) return
                    if (activeCallId.isNotEmpty() && activeCallId != callId) {
                        Log.d(TAG, "Ignoring ring for $callId while $activeCallId is active")
                        return
                    }
                    ringingCallId = callId
                } else {
                    if (activeCallId == callId) return
                    activeCallId = callId
                    ringingCallId = ""
                }
            }
            try {
                val intent = Intent(context, CallForegroundService::class.java).apply {
                    putExtra(EXTRA_RING, ring)
                    putExtra(EXTRA_CALL_TYPE, callType)
                    putExtra(EXTRA_PEER_NAME, peerName)
                    putExtra(EXTRA_CALL_ID, callId)
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            } catch (e: Exception) {
                synchronized(this) {
                    if (ring && ringingCallId == callId) ringingCallId = ""
                    if (!ring && activeCallId == callId) activeCallId = ""
                }
                Log.e(TAG, "Failed to start foreground service: ${e.message}")
            }
        }

        @JvmStatic
        fun stop(context: Context, callId: String = "") {
            synchronized(this) {
                if (callId.isEmpty() || callId == ringingCallId) ringingCallId = ""
                if (callId.isEmpty() || callId == activeCallId) activeCallId = ""
            }
            try {
                context.stopService(Intent(context, CallForegroundService::class.java))
            } catch (e: Exception) {
                Log.w(TAG, "Failed to stop foreground service: ${e.message}")
            }
        }
    }
}
