package com.freetime.app.services

import android.app.AlarmManager
import android.app.PendingIntent
import android.app.Service
import androidx.core.app.NotificationCompat
import android.content.Context
import android.content.Intent
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import androidx.work.*
import com.freetime.app.api.FreeTimeApiService
import com.freetime.app.data.local.SharedPreferencesHelper
import com.freetime.app.notifications.NotificationHelper
import com.freetime.app.utils.ChatUtils
import kotlinx.coroutines.*
import java.util.concurrent.TimeUnit

// periodic background polling for new messages
class BackgroundPollingService : Service() {
    private lateinit var apiService: FreeTimeApiService
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var incomingCallJob: Job? = null

    companion object {
        private const val TAG = "BackgroundPollingService"
        const val POLL_INTERVAL_MINUTES = 1
        const val INCOMING_CALL_POLL_MS = 3_000L
        const val ACTION_POLL = "com.freetime.app.action.POLL_NOTIFICATIONS"

        fun startPolling(context: Context) {
            Log.d(TAG, " Starting background polling service")

            val intent = Intent(context, BackgroundPollingService::class.java)
            context.startService(intent)

            schedulePeriodicPolling(context)
        }

        fun stopPolling(context: Context) {
            Log.d(TAG, " Stopping background polling")
            val intent = Intent(context, BackgroundPollingService::class.java)
            context.stopService(intent)

            WorkManager.getInstance(context).cancelUniqueWork("notification_polling")
        }

        private fun schedulePeriodicPolling(context: Context) {
            val pollingWork = PeriodicWorkRequestBuilder<NotificationPollingWorker>(
                POLL_INTERVAL_MINUTES.toLong(),
                TimeUnit.MINUTES
            )
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(NetworkType.CONNECTED)
                        .build()
                )
                .setBackoffCriteria(
                    BackoffPolicy.LINEAR,
                    15000L,
                    TimeUnit.MILLISECONDS
                )
                .build()

            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                "notification_polling",
                ExistingPeriodicWorkPolicy.KEEP,
                pollingWork
            )

            Log.d(TAG, " WorkManager periodic polling scheduled every $POLL_INTERVAL_MINUTES minutes")
        }
    }

    override fun onCreate() {
        super.onCreate()
        Log.d(TAG, " BackgroundPollingService created")
        apiService = FreeTimeApiService(this)

        startPeriodicAlarm()
        incomingCallJob = scope.launch { incomingCallPollLoop() }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Log.d(TAG, " BackgroundPollingService started with action: ${intent?.action}")

        if (intent?.action == ACTION_POLL) {
            scope.launch {
                pollNotifications()
            }
        }

        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        Log.d(TAG, " BackgroundPollingService destroyed")
        incomingCallJob?.cancel()
        scope.cancel()
        super.onDestroy()
    }

    /**
     * Polls for ringing calls every few seconds so incoming calls surface
     * almost immediately when the Socket.IO connection is not available.
     * Skipped while the socket is connected, because the push arrives there.
     */
    private suspend fun incomingCallPollLoop() {
        val prefs = SharedPreferencesHelper(this)
        var lastNotifiedCallId: String? = null
        var lastBusyRejectedCallId: String? = null
        while (true) {
            try {
                val userId = prefs.getUserId()
                val wsConnected =
                    WebSocketManager.getInstance().connectionState.value == ConnectionState.CONNECTED
                if (!userId.isNullOrBlank() && !wsConnected) {
                    val calls = apiService.getPendingIncomingCalls().getOrNull().orEmpty()
                    if (calls.isEmpty()) {
                        lastNotifiedCallId = null
                        lastBusyRejectedCallId = null
                    } else {
                        val call = calls.first()
                        if (call.callId.isNotEmpty() && com.freetime.app.webrtc.CallSignaling.isBusyForIncoming(call.callId)) {
                            if (call.callId != lastBusyRejectedCallId) {
                                lastBusyRejectedCallId = call.callId
                                Log.d(TAG, " Busy - auto-rejecting polled incoming call ${call.callId}")
                                try {
                                    apiService.rejectCall(call.callId, "User already in a call")
                                } catch (e: Exception) {
                                    Log.e(TAG, "Failed to auto-reject busy polled call: ${e.message}")
                                }
                            }
                        } else if (call.callId.isNotEmpty() && call.callId != lastNotifiedCallId) {
                            lastNotifiedCallId = call.callId
                            Log.d(TAG, " Surfacing ringing call ${call.callId} from ${call.callerName}")
                            NotificationHelper.showIncomingCallNotification(
                                this,
                                call.callerName,
                                call.callerId,
                                call.callType,
                                call.callId,
                                call.callerAvatar,
                                call.offerSdp
                            )
                        }
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Incoming call poll error: ${e.message}")
            }
            delay(INCOMING_CALL_POLL_MS)
        }
    }

    private fun startPeriodicAlarm() {
        val alarmManager = getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val intent = Intent(this, NotificationPollingReceiver::class.java)
        intent.action = ACTION_POLL

        val pendingIntent = PendingIntent.getBroadcast(
            this,
            0,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        try {
            alarmManager.setExactAndAllowWhileIdle(
                AlarmManager.ELAPSED_REALTIME_WAKEUP,
                SystemClock.elapsedRealtime() + (POLL_INTERVAL_MINUTES * 60 * 1000),
                pendingIntent
            )
            Log.d(TAG, " Periodic alarm set for every $POLL_INTERVAL_MINUTES minutes")
        } catch (e: SecurityException) {
            Log.e(TAG, " Cannot set exact alarm (permission denied): ${e.message}")
            alarmManager.setAndAllowWhileIdle(
                AlarmManager.ELAPSED_REALTIME_WAKEUP,
                SystemClock.elapsedRealtime() + (POLL_INTERVAL_MINUTES * 60 * 1000),
                pendingIntent
            )
        }
    }

    private suspend fun pollNotifications() {
        try {
            Log.d(TAG, " Polling for pending notifications...")

            val prefs = SharedPreferencesHelper(this)
            val userId = prefs.getUserId() ?: run {
                Log.w(TAG, " User not logged in, skipping poll")
                return
            }

            val lastFetchTime = prefs.getString("lastNotificationFetch", "") ?: ""

            val response = apiService.getPendingNotifications(userId, lastFetchTime)

            if (response.isSuccess) {
                val data = response.getOrNull() ?: return

                Log.d(TAG, " Got ${data.messages.size} messages")

                for (message in data.messages) {
                    Log.d(TAG, " Showing notification for message from ${message.senderName}")

                    val msgId = message.messageId?.takeIf { it.isNotBlank() } ?: "poll_${message.senderId}_${message.timestamp}_${message.content.hashCode()}"
                    try {
                        val db = com.freetime.app.data.local.database.FreeTimeDatabase.getInstance(this@BackgroundPollingService)
                        val enc = com.freetime.app.data.local.encryption.EncryptionManager(this@BackgroundPollingService)
                        val chatId = message.senderId
                        val encrypted = enc.encrypt(message.content, "$chatId:${message.senderId}")
                        db.messageDao().insertMessage(
                            com.freetime.app.data.local.database.MessageEntity(
                                messageId = msgId,
                                chatId = chatId,
                                senderId = message.senderId,
                                contentEncrypted = encrypted,
                                timestamp = if (message.timestamp > 0L) message.timestamp else System.currentTimeMillis(),
                                isRead = com.freetime.app.notifications.NotificationHelper.currentActiveChatId == chatId,
                                syncState = "synced"
                            )
                        )
                    } catch (e: Exception) {
                        Log.e(TAG, "Failed to persist polled message: ${e.message}", e)
                    }

                    NotificationHelper.showMessageNotification(
                        this,
                        message.senderDisplayName?.takeIf { it.isNotBlank() } ?: message.senderName,
                        ChatUtils.notificationPreview(message.content),
                        message.senderId,
                        message.senderAvatar,
                        msgId
                    )
                }

                for (call in data.calls) {
                    Log.d(TAG, " Showing notification for missed call from ${call.callerName}")

                    NotificationHelper.showMissedCallNotification(this, call.callerName, call.callerId)
                }

                prefs.saveString("lastNotificationFetch", System.currentTimeMillis().toString())
                Log.d(TAG, " Poll completed successfully")
            } else {
                Log.e(TAG, " Poll failed: ${response.exceptionOrNull()?.message}")
            }
        } catch (e: Exception) {
            Log.e(TAG, " Error polling notifications: ${e.message}", e)
        }
    }
}

class NotificationPollingReceiver : android.content.BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == BackgroundPollingService.ACTION_POLL) {
            Log.d("NotificationPollingReceiver", " Alarm triggered, starting poll...")

            val serviceIntent = Intent(context, BackgroundPollingService::class.java)
            serviceIntent.action = BackgroundPollingService.ACTION_POLL
            try {
                context.startService(serviceIntent)
            } catch (e: Exception) {
                Log.e("NotificationPollingReceiver", "Failed to start service: ${e.message}")
            }

            val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            val pendingIntent = PendingIntent.getBroadcast(
                context,
                0,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            try {
                alarmManager.setExactAndAllowWhileIdle(
                    AlarmManager.ELAPSED_REALTIME_WAKEUP,
                    SystemClock.elapsedRealtime() + (BackgroundPollingService.POLL_INTERVAL_MINUTES * 60 * 1000),
                    pendingIntent
                )
            } catch (e: SecurityException) {
                Log.e("NotificationPollingReceiver", "Cannot reschedule alarm: ${e.message}")
                alarmManager.setAndAllowWhileIdle(
                    AlarmManager.ELAPSED_REALTIME_WAKEUP,
                    SystemClock.elapsedRealtime() + (BackgroundPollingService.POLL_INTERVAL_MINUTES * 60 * 1000),
                    pendingIntent
                )
            }
        }
    }
}

class NotificationPollingWorker(
    context: Context,
    params: WorkerParameters
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        try {
            Log.d("NotificationPollingWorker", " WorkManager polling triggered")

            val prefs = SharedPreferencesHelper(applicationContext)
            val userId = prefs.getUserId() ?: return@withContext Result.retry()

            val apiService = FreeTimeApiService(applicationContext)
            val lastFetchTime = prefs.getString("lastNotificationFetch", "") ?: ""

            val response = apiService.getPendingNotifications(userId, lastFetchTime)

            if (response.isSuccess) {
                val data = response.getOrNull()
                if (data != null) {
                    Log.d("NotificationPollingWorker", " Got ${data.messages.size} messages")

                    for (message in data.messages) {
                        val msgId = message.messageId?.takeIf { it.isNotBlank() } ?: "poll_${message.senderId}_${message.timestamp}_${message.content.hashCode()}"
                        try {
                            val db = com.freetime.app.data.local.database.FreeTimeDatabase.getInstance(applicationContext)
                            val enc = com.freetime.app.data.local.encryption.EncryptionManager(applicationContext)
                            val chatId = message.senderId
                            val encrypted = enc.encrypt(message.content, "$chatId:${message.senderId}")
                            db.messageDao().insertMessage(
                                com.freetime.app.data.local.database.MessageEntity(
                                    messageId = msgId,
                                    chatId = chatId,
                                    senderId = message.senderId,
                                    contentEncrypted = encrypted,
                                    timestamp = if (message.timestamp > 0L) message.timestamp else System.currentTimeMillis(),
                                    isRead = com.freetime.app.notifications.NotificationHelper.currentActiveChatId == chatId,
                                    syncState = "synced"
                                )
                            )
                        } catch (e: Exception) {
                            Log.e("NotificationPollingWorker", "Failed to persist polled message: ${e.message}", e)
                        }

                        NotificationHelper.showMessageNotification(
                            applicationContext,
                            message.senderDisplayName?.takeIf { it.isNotBlank() } ?: message.senderName,
                            ChatUtils.notificationPreview(message.content),
                            message.senderId,
                            message.senderAvatar,
                            msgId
                        )
                    }

                    for (call in data.calls) {
                        Log.d("NotificationPollingWorker", " Showing notification for missed call from ${call.callerName}")

                        NotificationHelper.showMissedCallNotification(
                            applicationContext,
                            call.callerName,
                            call.callerId
                        )
                    }

                    prefs.saveString("lastNotificationFetch", System.currentTimeMillis().toString())
                }
                Log.d("NotificationPollingWorker", " WorkManager poll succeeded")
                Result.success()
            } else {
                Log.e("NotificationPollingWorker", " WorkManager poll failed, retrying")
                Result.retry()
            }
        } catch (e: Exception) {
            Log.e("NotificationPollingWorker", " WorkManager poll error: ${e.message}")
            Result.retry()
        }
    }
}
