package com.freetime.app.notifications

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.os.Build
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.freetime.app.R
import com.freetime.app.data.local.SharedPreferencesHelper
import com.freetime.app.services.WebSocketManager
import java.net.URL

object NotificationHelper {
    const val MESSAGE_CHANNEL_ID = "messages"
    const val MESSAGE_SILENT_CHANNEL_ID = "messages_silent"
    const val SOCIAL_CHANNEL_ID = "social"
    const val SOCIAL_SILENT_CHANNEL_ID = "social_silent"
    const val MEDIA_CHANNEL_ID = "media"
    const val CHAT_CHANNEL_ID = "chat"
    const val CALL_CHANNEL_ID = "calls"
    const val CALL_SILENT_CHANNEL_ID = "calls_silent"

    const val MESSAGE_GROUP_KEY = "com.freetime.app.MESSAGE_GROUP"
    const val MESSAGE_SUMMARY_ID = 9999
    const val ONGOING_CALL_NOTIFICATION_ID = 88888

    private var notificationIdCounter = 10000

    @Volatile
    var currentActiveChatId: String? = null

    @Volatile
    var isAppInForeground: Boolean = false

    // Latest message, used so the grouped summary opens the right conversation
    // instead of just bringing the app to the foreground.
    @Volatile
    private var lastMessageSenderId: String? = null

    @Volatile
    private var lastMessageSenderName: String = "FreeTime"

    @Volatile
    private var lastMessageId: String? = null

    @Volatile
    private var lastMessageText: String = ""

    private val recentNotificationKeys = java.util.concurrent.ConcurrentHashMap<String, Long>()

    // callId -> callerId, so a remote end/reject event can cancel the ringing
    // notification even when the listener only knows the call id.
    private val callCallers = java.util.concurrent.ConcurrentHashMap<String, String>()

    // One heads-up notification per logical call. Socket.IO, FCM and the
    // pending-call poller can all deliver the same call within a few seconds.
    private val presentedCallIds = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    fun callerForCall(callId: String): String? {
        if (callId.isEmpty()) return null
        return callCallers.remove(callId)
    }

    // avoid showing the same notification twice
    private fun isDuplicate(key: String): Boolean {
        val now = System.currentTimeMillis()
        val lastShown = recentNotificationKeys[key] ?: return false
        return (now - lastShown) < 5000
    }

    private fun markShown(key: String) {
        recentNotificationKeys[key] = System.currentTimeMillis()
        if (recentNotificationKeys.size > 200) {
            val cutoff = System.currentTimeMillis() - 10000
            recentNotificationKeys.entries.removeAll { it.value < cutoff }
        }
    }

    private fun nextNotificationId(): Int = notificationIdCounter++

    private fun isSoundEnabled(context: Context): Boolean {
        return try {
            SharedPreferencesHelper(context).isNotifySoundEnabled()
        } catch (e: Exception) {
            true
        }
    }

    private fun isVibrationEnabled(context: Context): Boolean {
        return try {
            SharedPreferencesHelper(context).isNotifyVibrationEnabled()
        } catch (e: Exception) {
            true
        }
    }

    private fun shouldSuppressNotification(context: Context, dedupKey: String): Boolean {
        if (isDuplicate(dedupKey)) {
            android.util.Log.d("NotificationHelper", "Suppressed duplicate notification: $dedupKey")
            return true
        }
        return false
    }

    private fun isMessagesNotifyEnabled(context: Context): Boolean {
        return try {
            SharedPreferencesHelper(context).isNotifyMessagesEnabled()
        } catch (e: Exception) {
            true
        }
    }

    private fun isFriendRequestsNotifyEnabled(context: Context): Boolean {
        return try {
            SharedPreferencesHelper(context).isNotifyFriendRequestsEnabled()
        } catch (e: Exception) {
            true
        }
    }

    private fun isGroupUpdatesNotifyEnabled(context: Context): Boolean {
        return try {
            SharedPreferencesHelper(context).isNotifyGroupUpdatesEnabled()
        } catch (e: Exception) {
            true
        }
    }

    private fun isMentionAlertsNotifyEnabled(context: Context): Boolean {
        return try {
            SharedPreferencesHelper(context).isNotifyMentionAlertsEnabled()
        } catch (e: Exception) {
            true
        }
    }

    fun recreateNotificationChannels(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val notificationManager: NotificationManager =
                context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            notificationManager.deleteNotificationChannel(CALL_CHANNEL_ID)
            notificationManager.deleteNotificationChannel(CALL_SILENT_CHANNEL_ID)
            notificationManager.deleteNotificationChannel(MESSAGE_CHANNEL_ID)
            notificationManager.deleteNotificationChannel(MESSAGE_SILENT_CHANNEL_ID)
            notificationManager.deleteNotificationChannel(SOCIAL_CHANNEL_ID)
            notificationManager.deleteNotificationChannel(SOCIAL_SILENT_CHANNEL_ID)
            notificationManager.deleteNotificationChannel(MEDIA_CHANNEL_ID)
            notificationManager.deleteNotificationChannel(CHAT_CHANNEL_ID)
        }
        createNotificationChannels(context)
    }

    private fun getMessageChannel(context: Context): String {
        return if (isSoundEnabled(context)) MESSAGE_CHANNEL_ID else MESSAGE_SILENT_CHANNEL_ID
    }

    private fun getSocialChannel(context: Context): String {
        return if (isSoundEnabled(context)) SOCIAL_CHANNEL_ID else SOCIAL_SILENT_CHANNEL_ID
    }

    private fun getCallChannel(context: Context): String {
        return if (isSoundEnabled(context)) CALL_CHANNEL_ID else CALL_SILENT_CHANNEL_ID
    }

    private fun buildDefaults(context: Context): Int {
        var defaults = NotificationCompat.DEFAULT_LIGHTS
        if (isSoundEnabled(context)) defaults = defaults or NotificationCompat.DEFAULT_SOUND
        if (isVibrationEnabled(context)) defaults = defaults or NotificationCompat.DEFAULT_VIBRATE
        return defaults
    }

    private fun createFTBitmap(): Bitmap {
        val size = 128
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)

        val paint = Paint().apply {
            color = Color.parseColor("#00C9FF")
            isAntiAlias = true
            style = Paint.Style.FILL
        }
        canvas.drawCircle(size / 2f, size / 2f, size / 2f, paint)

        val textPaint = Paint().apply {
            color = Color.WHITE
            textSize = 50f
            textAlign = Paint.Align.CENTER
            isAntiAlias = true
            typeface = android.graphics.Typeface.create(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
        }
        val x = size / 2f
        val y = size / 2f + 15f
        canvas.drawText("FT", x, y, textPaint)

        return bitmap
    }

    fun createNotificationChannels(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val notificationManager: NotificationManager =
                context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

            val prefs = SharedPreferencesHelper(context)
            if (!prefs.areNotificationChannelsUpgraded()) {
                notificationManager.deleteNotificationChannel(CALL_CHANNEL_ID)
                notificationManager.deleteNotificationChannel(MESSAGE_CHANNEL_ID)
                notificationManager.deleteNotificationChannel(SOCIAL_CHANNEL_ID)
                notificationManager.deleteNotificationChannel(MEDIA_CHANNEL_ID)
                prefs.setNotificationChannelsUpgraded(true)
            }

            val callSilentChannel = NotificationChannel(
                CALL_SILENT_CHANNEL_ID,
                context.getString(R.string.notif_ch_incoming_calls_silent),
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = context.getString(R.string.notif_ch_incoming_calls_silent_desc)
                setShowBadge(true)
                enableVibration(false)
            }

            val messageSilentChannel = NotificationChannel(
                MESSAGE_SILENT_CHANNEL_ID,
                context.getString(R.string.notif_ch_new_messages_silent),
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = context.getString(R.string.notif_ch_new_messages_silent_desc)
                setShowBadge(true)
                enableVibration(false)
            }

            val socialSilentChannel = NotificationChannel(
                SOCIAL_SILENT_CHANNEL_ID,
                context.getString(R.string.notif_ch_friend_requests_silent),
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = context.getString(R.string.notif_ch_friend_requests_silent_desc)
                setShowBadge(true)
                enableVibration(false)
            }

            val callChannel = NotificationChannel(
                CALL_CHANNEL_ID,
                context.getString(R.string.notif_ch_incoming_calls),
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = context.getString(R.string.notif_ch_incoming_calls_desc)
                setShowBadge(true)
                enableVibration(true)
                vibrationPattern = longArrayOf(0, 500, 200, 500, 200, 500)
                setSound(
                    RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE),
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
            }

            val messageChannel = NotificationChannel(
                MESSAGE_CHANNEL_ID,
                context.getString(R.string.notif_ch_new_messages),
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = context.getString(R.string.notif_ch_new_messages_desc)
                setShowBadge(true)
                enableVibration(true)
                vibrationPattern = longArrayOf(0, 250, 100, 250)
                setSound(
                    RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION),
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_NOTIFICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
            }

            val socialChannel = NotificationChannel(
                SOCIAL_CHANNEL_ID,
                context.getString(R.string.notif_ch_friend_requests),
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = context.getString(R.string.notif_ch_friend_requests_desc)
                setShowBadge(true)
                enableVibration(true)
                vibrationPattern = longArrayOf(0, 300, 100, 300)
                setSound(
                    RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION),
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_NOTIFICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
            }

            val mediaChannel = NotificationChannel(
                MEDIA_CHANNEL_ID,
                context.getString(R.string.notif_ch_media_downloads),
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = context.getString(R.string.notif_ch_media_downloads_desc)
                setShowBadge(true)
                enableVibration(true)
                setSound(
                    RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION),
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_NOTIFICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
            }

            val chatChannel = NotificationChannel(
                CHAT_CHANNEL_ID,
                context.getString(R.string.notif_ch_sync_service),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = context.getString(R.string.notif_ch_sync_service_desc)
                setShowBadge(false)
            }

            notificationManager.createNotificationChannel(callSilentChannel)
            notificationManager.createNotificationChannel(messageSilentChannel)
            notificationManager.createNotificationChannel(socialSilentChannel)
            notificationManager.createNotificationChannel(callChannel)
            notificationManager.createNotificationChannel(messageChannel)
            notificationManager.createNotificationChannel(socialChannel)
            notificationManager.createNotificationChannel(mediaChannel)
            notificationManager.createNotificationChannel(chatChannel)
        }
    }

    fun showIncomingCallNotification(context: Context, callerName: String, callerId: String, callType: String, callId: String = "", callerAvatarUrl: String? = null, offerSdp: String? = null) {
        if (currentActiveChatId == callerId) return
        val effectiveCallId = callId.ifBlank { "incoming_${callerId}_${System.currentTimeMillis()}" }
        // Socket.IO, FCM and polling frequently report the same incoming call.
        // Presenting it more than once restarts the notification sound and
        // launches multiple ringing screens.
        if (!presentedCallIds.add(effectiveCallId)) {
            android.util.Log.d("NotificationHelper", "Incoming call $effectiveCallId already presented - ignoring duplicate")
            return
        }
        if (com.freetime.app.webrtc.CallSignaling.isBusyForIncoming(effectiveCallId)) {
            presentedCallIds.remove(effectiveCallId)
            android.util.Log.d("NotificationHelper", "Busy - suppressing incoming call notification for $effectiveCallId")
            return
        }
        callCallers[effectiveCallId] = callerId
        com.freetime.app.webrtc.CallSignaling.rememberIncoming(
            effectiveCallId, callerId, callerName, callType, offerSdp.orEmpty()
        )
        createNotificationChannels(context)

        var wakeLock: PowerManager.WakeLock? = null
        try {
            val powerManager = context.getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = powerManager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP, "FreeTimeApp:CallWakeLock")
            wakeLock.acquire(15000)
        } catch (e: Exception) {
            android.util.Log.e("NotificationHelper", "Failed to acquire wake-lock: ${e.message}")
        }

        val fullScreenIntent = Intent(context, com.freetime.app.IncomingCallActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra("CALLER_NAME", callerName)
            putExtra("CALLER_ID", callerId)
            putExtra("CALL_TYPE", callType)
            putExtra("CALL_ID", effectiveCallId)
            if (!callerAvatarUrl.isNullOrEmpty()) putExtra("CALLER_AVATAR", callerAvatarUrl)
            if (!offerSdp.isNullOrEmpty()) putExtra("OFFER_SDP", offerSdp)
        }
        val fullScreenPendingIntent = PendingIntent.getActivity(context, callerId.hashCode() + 9000, fullScreenIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

        val acceptIntent = Intent(context, com.freetime.app.MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra("CHAT_ID", callerId)
            putExtra("CALLER_ID", callerId)
            putExtra("CALL_ID", effectiveCallId)
            putExtra("ACCEPT_CALL", true)
            putExtra("CALL_TYPE", callType)
        }
        val acceptPendingIntent = PendingIntent.getActivity(context, callerId.hashCode() + 9001, acceptIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

        val declineIntent = Intent(context, com.freetime.app.MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra("DECLINE_CALL", effectiveCallId)
            putExtra("CALLER_ID", callerId)
        }
        val declinePendingIntent = PendingIntent.getActivity(context, callerId.hashCode() + 9002, declineIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

        // Ringing audio is owned exclusively by CallForegroundService. Using
        // the audible call channel here as well played a second ringtone and
        // restarted it every time this notification was re-posted.
        val notificationBuilder = NotificationCompat.Builder(context, CALL_SILENT_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setLargeIcon(createFTBitmap())
            .setColor(context.getColor(R.color.notification_color))
            .setContentTitle(context.getString(R.string.notif_incoming_call, callType))
            .setContentText("$callerName is calling you")
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setFullScreenIntent(fullScreenPendingIntent, true)
            .setContentIntent(fullScreenPendingIntent)
            .setOngoing(true)
            .setAutoCancel(false)
            .addAction(android.R.drawable.ic_menu_call, "Answer", acceptPendingIntent)
            .addAction(R.mipmap.ic_launcher_foreground, "Decline", declinePendingIntent)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setLights(Color.CYAN, 500, 500)

        if (!callerAvatarUrl.isNullOrEmpty()) {
            try {
                val baseUrl = com.freetime.app.BuildConfig.MAIN_SERVER_URL.trimEnd('/')
                val finalUrl = if (callerAvatarUrl.startsWith("http")) callerAvatarUrl else "$baseUrl/${callerAvatarUrl.removePrefix("/")}"

                val url = URL(finalUrl)
                val connection = url.openConnection()
                connection.doInput = true
                connection.connectTimeout = 20000
                connection.readTimeout = 20000
                val token = com.freetime.app.data.local.SharedPreferencesHelper(context).getToken()
                if (!token.isNullOrBlank()) connection.setRequestProperty("Authorization", "Bearer $token")
                val input = connection.getInputStream()
                val bitmap = BitmapFactory.decodeStream(input)
                if (bitmap != null) {
                    notificationBuilder.setLargeIcon(bitmap)
                }
            } catch (e: Exception) {
            }
        }

        com.freetime.app.services.CallForegroundService.start(
            context, effectiveCallId, true, callType, callerName,
            callerId, callerAvatarUrl.orEmpty(), offerSdp.orEmpty()
        )

        try {
            NotificationManagerCompat.from(context).notify(callerId.hashCode() + 1000, notificationBuilder.build())
            android.util.Log.d("NotificationHelper", " Incoming call notification shown for $callerName")
        } catch (e: SecurityException) {
            android.util.Log.e("NotificationHelper", " SecurityException showing call notification: ${e.message}")
        } finally {
            try {
                if (wakeLock?.isHeld == true) {
                    wakeLock.release()
                }
            } catch (e: Exception) {
                android.util.Log.e("NotificationHelper", "Failed to release wake-lock: ${e.message}")
            }
        }
    }

    fun showMessageNotification(context: Context, senderName: String, messagePreview: String, senderId: String, senderAvatarUrl: String? = null, messageId: String? = null) {
        val dedupKey = if (!messageId.isNullOrBlank()) "msgid:$messageId" else "msg:$senderId:$messagePreview"
        if (shouldSuppressNotification(context, dedupKey)) return
        // FCM and WebSocket can deliver the same message; also guard by sender+preview.
        val previewKey = "msg:$senderId:$messagePreview"
        if (dedupKey != previewKey && shouldSuppressNotification(context, previewKey)) return
        if (currentActiveChatId == senderId) return
        if (isAppInForeground) return
        if (!isMessagesNotifyEnabled(context)) return
        if (SharedPreferencesHelper(context).isUserMuted(senderId)) {
            android.util.Log.d("NotificationHelper", "Suppressed notification from muted user: $senderId")
            return
        }
        markShown(dedupKey)
        if (dedupKey != previewKey) markShown(previewKey)

        createNotificationChannels(context)

        var wakeLock: PowerManager.WakeLock? = null
        try {
            val powerManager = context.getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = powerManager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP, "FreeTimeApp:MsgWakeLock")
            wakeLock.acquire(5000)
        } catch (e: Exception) {
            android.util.Log.e("NotificationHelper", "Failed to acquire message wake-lock: ${e.message}")
        }

        lastMessageSenderId = senderId
        lastMessageSenderName = senderName
        lastMessageId = messageId
        lastMessageText = messagePreview

        val intent = Intent(context, com.freetime.app.MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra("CHAT_ID", senderId)
            putExtra("SENDER_NAME", senderName)
            putExtra("MESSAGE_TEXT", messagePreview)
            if (!messageId.isNullOrBlank()) putExtra("MESSAGE_ID", messageId)
        }
        val pendingIntent = PendingIntent.getActivity(context, senderId.hashCode(), intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

        val channelId = getMessageChannel(context)

        val notificationBuilder = NotificationCompat.Builder(context, channelId)
            .setSmallIcon(R.drawable.ic_notification)
            .setLargeIcon(createFTBitmap())
            .setColor(context.getColor(R.color.notification_color))
            .setContentTitle(senderName)
            .setContentText(messagePreview)
            .setStyle(NotificationCompat.BigTextStyle().bigText(messagePreview))
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setDefaults(buildDefaults(context))
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)
            .setGroup(MESSAGE_GROUP_KEY)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)

        if (!senderAvatarUrl.isNullOrEmpty()) {
            try {
                val baseUrl = com.freetime.app.BuildConfig.MAIN_SERVER_URL.trimEnd('/')
                val finalUrl = if (senderAvatarUrl.startsWith("http")) senderAvatarUrl else "$baseUrl/${senderAvatarUrl.removePrefix("/")}"

                val url = URL(finalUrl)
                val connection = url.openConnection()
                connection.doInput = true
                connection.connect()
                val input = connection.getInputStream()
                val bitmap = BitmapFactory.decodeStream(input)
                if (bitmap != null) {
                    notificationBuilder.setLargeIcon(bitmap)
                } else {
                    notificationBuilder.setLargeIcon(BitmapFactory.decodeResource(context.resources, R.drawable.freetime_logo))
                }
            } catch (e: Exception) {
                notificationBuilder.setLargeIcon(BitmapFactory.decodeResource(context.resources, R.drawable.freetime_logo))
            }
        } else {
            notificationBuilder.setLargeIcon(BitmapFactory.decodeResource(context.resources, R.drawable.freetime_logo))
        }

        if (isSoundEnabled(context)) {
            notificationBuilder.setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION))
        } else {
            notificationBuilder.setSilent(true)
        }

        if (isVibrationEnabled(context)) {
            notificationBuilder.setVibrate(longArrayOf(0, 250, 100, 250))
        } else {
            notificationBuilder.setVibrate(longArrayOf(0))
        }

        // Tapping the grouped summary should also land in the most recent chat.
        val summaryIntent = Intent(context, com.freetime.app.MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            lastMessageSenderId?.let { putExtra("CHAT_ID", it) }
            putExtra("SENDER_NAME", lastMessageSenderName)
            putExtra("MESSAGE_TEXT", lastMessageText)
            lastMessageId?.let { putExtra("MESSAGE_ID", it) }
        }
        val summaryPendingIntent = PendingIntent.getActivity(
            context,
            7001,
            summaryIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val summaryBuilder = NotificationCompat.Builder(context, channelId)
            .setSmallIcon(R.drawable.ic_notification)
            .setLargeIcon(createFTBitmap())
            .setColor(context.getColor(R.color.notification_color))
            .setContentTitle("FreeTime")
            .setContentText(context.getString(R.string.notif_new_messages))
            .setGroup(MESSAGE_GROUP_KEY)
            .setGroupSummary(true)
            .setContentIntent(summaryPendingIntent)
            .setAutoCancel(true)

        try {
            val mgr = NotificationManagerCompat.from(context)
            mgr.notify(senderId.hashCode(), notificationBuilder.build())
            mgr.notify(MESSAGE_SUMMARY_ID, summaryBuilder.build())
        } catch (e: SecurityException) {
            android.util.Log.e("NotificationHelper", "Failed to show message notification: ${e.message}")
        } finally {
            try {
                if (wakeLock?.isHeld == true) {
                    wakeLock.release()
                }
            } catch (e: Exception) {
                android.util.Log.e("NotificationHelper", "Failed to release wake-lock: ${e.message}")
            }
        }
    }

    fun showServerDownNotification(context: Context) {
        createNotificationChannels(context)

        val intent = Intent(context, com.freetime.app.MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pendingIntent = PendingIntent.getActivity(
            context,
            "server_down".hashCode(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notificationBuilder = NotificationCompat.Builder(context, SOCIAL_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setLargeIcon(BitmapFactory.decodeResource(context.resources, R.drawable.freetime_logo))
            .setColor(context.getColor(R.color.notification_color))
            .setContentTitle(context.getString(R.string.notif_servers_offline))
            .setContentText("Private text and sticker messages are saved locally and delivered directly when a peer is reachable. Group chats, sync and profile updates are disabled.")
            .setStyle(NotificationCompat.BigTextStyle().bigText("FreeTime servers are offline. Private text and sticker messages are saved locally and delivered directly when a peer is reachable. Group chats, sync and profile updates are disabled."))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_SYSTEM)
            .setContentIntent(pendingIntent)
            .setAutoCancel(false)

        if (isSoundEnabled(context)) {
            notificationBuilder.setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION))
        } else {
            notificationBuilder.setSilent(true)
        }
        if (isVibrationEnabled(context)) {
            notificationBuilder.setVibrate(longArrayOf(0, 250, 100, 250))
        } else {
            notificationBuilder.setVibrate(longArrayOf(0))
        }

        try {
            NotificationManagerCompat.from(context).notify("server_down".hashCode(), notificationBuilder.build())
        } catch (e: SecurityException) {
            android.util.Log.e("NotificationHelper", "Failed to show server-down notification: ${e.message}")
        }
    }

    fun showServerUnstableNotification(context: Context) {
        createNotificationChannels(context)

        val intent = Intent(context, com.freetime.app.MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pendingIntent = PendingIntent.getActivity(
            context,
            "server_unstable".hashCode(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notificationBuilder = NotificationCompat.Builder(context, SOCIAL_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setLargeIcon(BitmapFactory.decodeResource(context.resources, R.drawable.freetime_logo))
            .setColor(context.getColor(R.color.notification_color))
            .setContentTitle(context.getString(R.string.notif_server_unstable))
            .setContentText("Your connection with the FreeTime servers is unstable. Some messages or media might take a while to be sent.")
            .setStyle(NotificationCompat.BigTextStyle().bigText("Your connection with the FreeTime servers is unstable. Note that some messages or media might take a while to be sent."))
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setCategory(NotificationCompat.CATEGORY_SYSTEM)
            .setContentIntent(pendingIntent)
            .setAutoCancel(false)

        if (isSoundEnabled(context)) {
            notificationBuilder.setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION))
        } else {
            notificationBuilder.setSilent(true)
        }
        if (isVibrationEnabled(context)) {
            notificationBuilder.setVibrate(longArrayOf(0, 150, 100, 150))
        } else {
            notificationBuilder.setVibrate(longArrayOf(0))
        }

        try {
            NotificationManagerCompat.from(context).notify("server_unstable".hashCode(), notificationBuilder.build())
        } catch (e: SecurityException) {
            android.util.Log.e("NotificationHelper", "Failed to show server-unstable notification: ${e.message}")
        }
    }

    fun showFriendRequestNotification(context: Context, senderName: String, senderId: String, requestId: String = "") {
        val dedupKey = "friend_req:$senderId"
        if (shouldSuppressNotification(context, dedupKey)) return
        if (!isFriendRequestsNotifyEnabled(context)) return
        markShown(dedupKey)
        val powerManager = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        val wakeLock = powerManager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP, "FreeTimeApp:SocialWakeLock")
        try { wakeLock.acquire(5000) } catch (e: Exception) {}

        val notifId = senderId.hashCode() + 2000

        val intent = Intent(context, com.freetime.app.MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra("NAVIGATE_TO", "publicProfile")
            putExtra("PROFILE_USER_ID", senderId)
        }
        val pendingIntent = PendingIntent.getActivity(context, notifId, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

        val acceptIntent = Intent(context, com.freetime.app.notifications.NotificationActionReceiver::class.java).apply {
            action = com.freetime.app.notifications.NotificationActionReceiver.ACTION_ACCEPT_FRIEND_REQUEST
            putExtra(com.freetime.app.notifications.NotificationActionReceiver.EXTRA_SENDER_ID, senderId)
            putExtra(com.freetime.app.notifications.NotificationActionReceiver.EXTRA_NOTIFICATION_ID, notifId)
            if (requestId.isNotEmpty()) {
                putExtra(com.freetime.app.notifications.NotificationActionReceiver.EXTRA_REQUEST_ID, requestId)
            }
        }
        val acceptPendingIntent = PendingIntent.getBroadcast(context, notifId + 1, acceptIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

        val declineIntent = Intent(context, com.freetime.app.notifications.NotificationActionReceiver::class.java).apply {
            action = com.freetime.app.notifications.NotificationActionReceiver.ACTION_DECLINE_FRIEND_REQUEST
            putExtra(com.freetime.app.notifications.NotificationActionReceiver.EXTRA_SENDER_ID, senderId)
            putExtra(com.freetime.app.notifications.NotificationActionReceiver.EXTRA_NOTIFICATION_ID, notifId)
            if (requestId.isNotEmpty()) {
                putExtra(com.freetime.app.notifications.NotificationActionReceiver.EXTRA_REQUEST_ID, requestId)
            }
        }
        val declinePendingIntent = PendingIntent.getBroadcast(context, notifId + 2, declineIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

        val channelId = getSocialChannel(context)

        val notificationBuilder = NotificationCompat.Builder(context, channelId)
            .setSmallIcon(R.drawable.ic_notification)
            .setLargeIcon(createFTBitmap())
            .setColor(context.getColor(R.color.notification_color))
            .setContentTitle(context.getString(R.string.notif_friend_request))
            .setContentText("$senderName sent you a friend request")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_SOCIAL)
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Decline", declinePendingIntent)
            .addAction(android.R.drawable.ic_menu_add, "Accept", acceptPendingIntent)

        if (isSoundEnabled(context)) {
            notificationBuilder.setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION))
        } else {
            notificationBuilder.setSilent(true)
        }

        if (isVibrationEnabled(context)) {
            notificationBuilder.setVibrate(longArrayOf(0, 300, 100, 300))
        } else {
            notificationBuilder.setVibrate(longArrayOf(0))
        }

        try {
            NotificationManagerCompat.from(context).notify(notifId, notificationBuilder.build())
        } catch (e: SecurityException) {
            android.util.Log.e("NotificationHelper", "Failed to show message notification: ${e.message}")
        } finally {
            try {
                if (wakeLock?.isHeld == true) {
                    wakeLock.release()
                }
            } catch (e: Exception) {}
        }
    }

    fun showGroupMessageNotification(context: Context, groupName: String, senderName: String, messagePreview: String, groupId: String, senderId: String? = null, senderAvatarUrl: String? = null) {
        val dedupKey = "grp_msg:$groupId:$senderName:$messagePreview"
        if (shouldSuppressNotification(context, dedupKey)) return
        if (currentActiveChatId == groupId) return
        if (isAppInForeground) return
        markShown(dedupKey)

        val isGroupEnabled = isGroupUpdatesNotifyEnabled(context)
        if (!isGroupEnabled) return

        val prefs = SharedPreferencesHelper(context)
        if (prefs.isGroupMuted(groupId)) {
            android.util.Log.d("NotificationHelper", "Suppressed notification from muted group: $groupId")
            return
        }

        if (!senderId.isNullOrEmpty() && prefs.isUserMuted(senderId)) {
            android.util.Log.d("NotificationHelper", "Suppressed group notification from muted user: $senderId")
            return
        }

        createNotificationChannels(context)

        var wakeLock: PowerManager.WakeLock? = null
        try {
            val powerManager = context.getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = powerManager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP, "FreeTimeApp:GroupMsgWakeLock")
            wakeLock.acquire(5000)
            android.util.Log.d("NotificationHelper", " Group message wake-lock acquired for $groupName")
        } catch (e: Exception) {
            android.util.Log.e("NotificationHelper", "Failed to acquire group message wake-lock: ${e.message}")
        }

        val intent = Intent(context, com.freetime.app.MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra("NAVIGATE_TO", "groupChat")
            putExtra("GROUP_ID", groupId)
        }

        val notificationId = if (senderId != null) (groupId + senderId).hashCode() else groupId.hashCode()
        val pendingIntent = PendingIntent.getActivity(context, notificationId, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

        val channelId = getMessageChannel(context)

        val popupText = "$messagePreview from $senderName in $groupName"
        val notificationBuilder = NotificationCompat.Builder(context, channelId)
            .setSmallIcon(R.drawable.ic_notification)
            .setLargeIcon(createFTBitmap())
            .setColor(context.getColor(R.color.notification_color))
            .setContentTitle(groupName)
            .setContentText(popupText)
            .setStyle(NotificationCompat.BigTextStyle().bigText(popupText))
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setDefaults(buildDefaults(context))
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)
            .setGroup(MESSAGE_GROUP_KEY)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)

        if (!senderAvatarUrl.isNullOrEmpty()) {
            try {
                val baseUrl = com.freetime.app.BuildConfig.MAIN_SERVER_URL.trimEnd('/')
                val finalUrl = if (senderAvatarUrl.startsWith("http")) senderAvatarUrl else "$baseUrl/${senderAvatarUrl.removePrefix("/")}"

                val url = URL(finalUrl)
                val connection = url.openConnection()
                connection.doInput = true
                connection.connect()
                val input = connection.getInputStream()
                val bitmap = BitmapFactory.decodeStream(input)
                if (bitmap != null) {
                    notificationBuilder.setLargeIcon(bitmap)
                } else {
                    notificationBuilder.setLargeIcon(BitmapFactory.decodeResource(context.resources, R.drawable.freetime_logo))
                }
            } catch (e: Exception) {
                notificationBuilder.setLargeIcon(BitmapFactory.decodeResource(context.resources, R.drawable.freetime_logo))
            }
        } else {
            notificationBuilder.setLargeIcon(BitmapFactory.decodeResource(context.resources, R.drawable.freetime_logo))
        }

        if (isSoundEnabled(context)) {
            notificationBuilder.setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION))
        } else {
            notificationBuilder.setSilent(true)
        }

        if (isVibrationEnabled(context)) {
            notificationBuilder.setVibrate(longArrayOf(0, 250, 100, 250))
        } else {
            notificationBuilder.setVibrate(longArrayOf(0))
        }

        try {
            NotificationManagerCompat.from(context).notify(notificationId, notificationBuilder.build())
            android.util.Log.d("NotificationHelper", " Group message notification shown: $senderName in $groupName")
        } catch (e: SecurityException) {
            android.util.Log.e("NotificationHelper", " SecurityException showing group notification: ${e.message}")
        } finally {
            try {
                if (wakeLock?.isHeld == true) {
                    wakeLock.release()
                    android.util.Log.d("NotificationHelper", " Group message wake-lock released")
                }
            } catch (e: Exception) {
                android.util.Log.e("NotificationHelper", "Failed to release wake-lock: ${e.message}")
            }
        }
    }

    fun showFriendRequestAcceptedNotification(context: Context, friendName: String, friendId: String) {
        val dedupKey = "friend_accepted:$friendId"
        if (shouldSuppressNotification(context, dedupKey)) return
        markShown(dedupKey)
        val intent = Intent(context, com.freetime.app.MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra("CHAT_ID", friendId)
        }
        val pendingIntent = PendingIntent.getActivity(context, friendId.hashCode() + 3000, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

        val channelId = getSocialChannel(context)

        val notificationBuilder = NotificationCompat.Builder(context, channelId)
            .setSmallIcon(R.drawable.ic_notification)
            .setLargeIcon(createFTBitmap())
            .setColor(context.getColor(R.color.notification_color))
            .setContentTitle(context.getString(R.string.notif_friend_request_accepted))
            .setContentText("$friendName accepted your request!")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_SOCIAL)
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)

        try {
            NotificationManagerCompat.from(context).notify(friendId.hashCode() + 3000, notificationBuilder.build())
        } catch (e: SecurityException) {}
    }

    fun showMediaDownloadRequestNotification(
        context: Context,
        requesterName: String,
        mediaId: String,
        chatId: String = "",
        messageId: String = "",
        groupId: String = ""
    ) {
        val dedupKey = "media_request:$mediaId:$messageId"
        if (shouldSuppressNotification(context, dedupKey)) return
        markShown(dedupKey)
        val powerManager = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        @Suppress("DEPRECATION")
        val wakeLock = powerManager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP, "FreeTimeApp:MediaWakeLock")
        try { wakeLock.acquire(5000) } catch (e: Exception) {}

        val intent = Intent(context, com.freetime.app.MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            if (groupId.isNotBlank()) {
                putExtra("NAVIGATE_TO", "groupChat")
                putExtra("GROUP_ID", groupId)
            } else if (chatId.isNotBlank()) {
                putExtra("CHAT_ID", chatId)
            } else {
                putExtra("NAVIGATE_TO", "mediaRequests")
            }
            putExtra("TARGET_MEDIA_ID", mediaId)
            if (messageId.isNotBlank()) putExtra("TARGET_MESSAGE_ID", messageId)
        }
        val pendingIntent = PendingIntent.getActivity(context, (mediaId + messageId).hashCode(), intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

        val notificationBuilder = NotificationCompat.Builder(context, MEDIA_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setLargeIcon(createFTBitmap())
            .setColor(context.getColor(R.color.notification_color))
            .setContentTitle(context.getString(R.string.notif_download_request))
            .setContentText("$requesterName wants to download your media")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)

        try {
            NotificationManagerCompat.from(context).notify(mediaId.hashCode(), notificationBuilder.build())
        } catch (e: SecurityException) {}
    }

    fun showMediaDownloadApprovedNotification(context: Context, mediaName: String, mediaKey: String = "") {
        val dedupKey = "media_approved:$mediaName"
        if (shouldSuppressNotification(context, dedupKey)) return
        markShown(dedupKey)
        val powerManager = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        @Suppress("DEPRECATION")
        val wakeLock = powerManager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP, "FreeTimeApp:MediaWakeLock")
        try { wakeLock.acquire(5000) } catch (e: Exception) {}

        val intent = Intent(context, com.freetime.app.MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            if (mediaKey.isNotEmpty()) putExtra("MEDIA_KEY", mediaKey)
        }
        val pendingIntent = PendingIntent.getActivity(context, mediaName.hashCode() + 4000, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

        val notificationBuilder = NotificationCompat.Builder(context, MEDIA_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setLargeIcon(createFTBitmap())
            .setColor(context.getColor(R.color.notification_color))
            .setContentTitle(context.getString(R.string.notif_download_approved))
            .setContentText(context.getString(R.string.notif_download_approved_text, mediaName))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)

        try {
            NotificationManagerCompat.from(context).notify(mediaName.hashCode() + 4000, notificationBuilder.build())
        } catch (e: SecurityException) {}
    }

    fun showMediaDownloadDeniedNotification(context: Context, mediaName: String, reason: String?) {
        val notificationBuilder = NotificationCompat.Builder(context, MEDIA_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setLargeIcon(createFTBitmap())
            .setColor(context.getColor(R.color.notification_color))

            .setContentTitle(context.getString(R.string.notif_download_denied))
            .setContentText(context.getString(R.string.notif_download_denied_text, mediaName) + if (reason != null) ": $reason" else "")
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setAutoCancel(true)

        try {
            NotificationManagerCompat.from(context).notify(mediaName.hashCode() + 5000, notificationBuilder.build())
        } catch (e: SecurityException) {}
    }

    fun showMediaDownloadSuccessNotification(context: Context, fileName: String) {
        val notificationBuilder = NotificationCompat.Builder(context, MEDIA_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setLargeIcon(createFTBitmap())
            .setColor(context.getColor(R.color.notification_color))
            .setContentTitle(context.getString(R.string.notif_download_complete))
            .setContentText(context.getString(R.string.notif_download_complete_text, fileName))
            .setAutoCancel(true)

        try {
            NotificationManagerCompat.from(context).notify(fileName.hashCode() + 6000, notificationBuilder.build())
        } catch (e: SecurityException) {}
    }

    fun showMediaDownloadErrorNotification(context: Context, fileName: String, error: String) {
        val notificationBuilder = NotificationCompat.Builder(context, MEDIA_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setLargeIcon(createFTBitmap())
            .setColor(context.getColor(R.color.notification_color))
            .setContentTitle(context.getString(R.string.notif_download_failed))
            .setContentText(context.getString(R.string.notif_download_failed_text, fileName, error))
            .setAutoCancel(true)

        try {
            NotificationManagerCompat.from(context).notify(fileName.hashCode() + 7000, notificationBuilder.build())
        } catch (e: SecurityException) {}
    }

    fun showGroupMemberActionNotification(context: Context, groupName: String, memberName: String, action: String, groupId: String) {
        val dedupKey = "group_action:$groupId:$memberName:$action"
        if (shouldSuppressNotification(context, dedupKey)) return
        markShown(dedupKey)
        val actionText = context.getString(R.string.notif_group_action_text, memberName, action, groupName)
        val notificationBuilder = NotificationCompat.Builder(context, SOCIAL_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setLargeIcon(createFTBitmap())
            .setColor(context.getColor(R.color.notification_color))
            .setContentTitle(groupName)
            .setContentText(actionText)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setAutoCancel(true)

        try {
            NotificationManagerCompat.from(context).notify("group_action_${groupId}_${memberName}".hashCode(), notificationBuilder.build())
        } catch (e: SecurityException) {}
    }

    fun showGroupInviteNotification(context: Context, groupName: String, inviterName: String, groupId: String) {
        val dedupKey = "group_invite:$groupId:$inviterName"
        if (shouldSuppressNotification(context, dedupKey)) return
        if (!isGroupUpdatesNotifyEnabled(context)) return
        markShown(dedupKey)
        val intent = Intent(context, com.freetime.app.MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra("NAVIGATE_TO", "groups")
        }
        val pendingIntent = PendingIntent.getActivity(context, groupId.hashCode() + 8000, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

        val notificationBuilder = NotificationCompat.Builder(context, SOCIAL_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setLargeIcon(createFTBitmap())
            .setColor(context.getColor(R.color.notification_color))
            .setContentTitle(context.getString(R.string.notif_group_invite))
            .setContentText(context.getString(R.string.notif_group_invite_text, inviterName, groupName))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)

        try {
            NotificationManagerCompat.from(context).notify(groupId.hashCode() + 8000, notificationBuilder.build())
        } catch (e: SecurityException) {}
    }

    fun showGroupVotingNotification(context: Context, groupName: String, message: String, groupId: String) {
        val dedupKey = "group_vote:$groupId:$message"
        if (shouldSuppressNotification(context, dedupKey)) return
        if (!isGroupUpdatesNotifyEnabled(context)) return
        markShown(dedupKey)
        val intent = Intent(context, com.freetime.app.MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra("NAVIGATE_TO", "groupVoting")
        }
        val pendingIntent = PendingIntent.getActivity(context, groupId.hashCode() + 9000, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

        val notificationBuilder = NotificationCompat.Builder(context, SOCIAL_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setLargeIcon(createFTBitmap())
            .setColor(context.getColor(R.color.notification_color))
            .setContentTitle(context.getString(R.string.notif_group_vote, groupName))
            .setContentText(message)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)

        try {
            NotificationManagerCompat.from(context).notify(groupId.hashCode() + 9000, notificationBuilder.build())
        } catch (e: SecurityException) {}
    }

    fun showInternalNotification(context: Context, data: WebSocketManager.InternalNotificationData) {
        val dedupKey = "internal:${data.title}:${data.body}"
        if (shouldSuppressNotification(context, dedupKey)) return
        if (!isMessagesNotifyEnabled(context)) return
        markShown(dedupKey)
        val notificationBuilder = NotificationCompat.Builder(context, CHAT_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setLargeIcon(createFTBitmap())
            .setColor(context.getColor(R.color.notification_color))
            .setContentTitle(data.title)
            .setContentText(data.body)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)

        try {
            NotificationManagerCompat.from(context).notify(data.timestamp.toInt(), notificationBuilder.build())
        } catch (e: SecurityException) {}
    }

    fun showMissedCallNotification(context: Context, callerName: String, callerId: String) {
        if (!isMessagesNotifyEnabled(context)) return
        val intent = Intent(context, com.freetime.app.MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra("CHAT_ID", callerId)
        }
        val pendingIntent = PendingIntent.getActivity(context, callerId.hashCode() + 10000, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

        val notificationBuilder = NotificationCompat.Builder(context, CALL_SILENT_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setLargeIcon(createFTBitmap())
            .setColor(context.getColor(R.color.notification_color))
            .setContentTitle(context.getString(R.string.notif_missed_call))
            .setContentText(context.getString(R.string.notif_missed_call_text, callerName))
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setCategory(NotificationCompat.CATEGORY_MISSED_CALL)
            .setContentIntent(pendingIntent)
            .setSilent(true)
            .setAutoCancel(true)

        try {
            NotificationManagerCompat.from(context).notify(callerId.hashCode() + 10000, notificationBuilder.build())
        } catch (e: SecurityException) {}
    }

    fun showCallEndedNotification(context: Context, callerName: String, duration: String) {
        val notificationBuilder = NotificationCompat.Builder(context, CALL_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setLargeIcon(createFTBitmap())
            .setColor(context.getColor(R.color.notification_color))
            .setSubText("FreeTime")
            .setContentTitle(context.getString(R.string.call_ended))
            .setContentText(context.getString(R.string.notif_call_duration_text, callerName, duration))
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setAutoCancel(true)

        try {
            NotificationManagerCompat.from(context).notify("call_ended_$callerName".hashCode(), notificationBuilder.build())
        } catch (e: SecurityException) {}
    }

    fun showRoomMessageNotification(context: Context, roomName: String, senderName: String, messagePreview: String, roomId: String) {
        val dedupKey = "room_msg:$roomId:$senderName:$messagePreview"
        if (shouldSuppressNotification(context, dedupKey)) return
        if (isAppInForeground) return
        if (!isMessagesNotifyEnabled(context)) return
        markShown(dedupKey)
        val intent = Intent(context, com.freetime.app.MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            // keep the legacy route/extra so existing deep links still work
            putExtra("NAVIGATE_TO", "channelMessages")
            putExtra("ROOM_ID", roomId)
            putExtra("CHANNEL_ID", roomId)
        }
        val pendingIntent = PendingIntent.getActivity(context, roomId.hashCode() + 11000, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

        val channel = getMessageChannel(context)

        val notificationBuilder = NotificationCompat.Builder(context, channel)
            .setSmallIcon(R.drawable.ic_notification)
            .setLargeIcon(BitmapFactory.decodeResource(context.resources, R.drawable.freetime_logo))
            .setColor(context.getColor(R.color.notification_color))
            .setSubText("FreeTime")
            .setContentTitle(roomName)
            .setContentText("$senderName: $messagePreview")
            .setStyle(NotificationCompat.BigTextStyle().bigText("$senderName: $messagePreview"))
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setDefaults(buildDefaults(context))
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)

        if (isSoundEnabled(context)) {
            notificationBuilder.setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION))
        } else {
            notificationBuilder.setSilent(true)
        }

        try {
            NotificationManagerCompat.from(context).notify(roomId.hashCode() + 11000, notificationBuilder.build())
        } catch (e: SecurityException) {}
    }

    @Deprecated("Use showRoomMessageNotification()")
    fun showChannelMessageNotification(context: Context, channelName: String, senderName: String, messagePreview: String, channelId: String) =
        showRoomMessageNotification(context, channelName, senderName, messagePreview, channelId)

    fun cancelCallNotification(context: Context, callerId: String, callId: String = "") {
        try {
            // Do not clear presentedCallIds here. Accepting a call cancels the
            // heads-up notification before handing over to the chat screen;
            // keeping the key prevents polling/socket duplicates from ringing
            // again during that handover.
            val target = if (callId.isNotEmpty()) callerForCall(callId) ?: callerId else callerId
            if (target.isNotEmpty()) {
                NotificationManagerCompat.from(context).cancel(target.hashCode() + 1000)
            }
            // Deliberately do NOT stop CallForegroundService here. This method is
            // called while a call is being handed over between the ringing
            // activity and the in-call screen, and stopping the service in that
            // window made Android kill it for not calling startForeground() in
            // time. The call flow stops the service explicitly when it ends.
        } catch (e: Exception) {}
    }

    fun cancelMessageNotification(context: Context, senderId: String) {
        try {
            NotificationManagerCompat.from(context).cancel(senderId.hashCode())
        } catch (e: Exception) {}
    }

    fun cancelAllNotifications(context: Context) {
        try {
            NotificationManagerCompat.from(context).cancelAll()
            currentActiveChatId = null
        } catch (e: Exception) {}
    }

    fun showOngoingCallNotification(context: Context, recipientName: String, recipientId: String) {
        val intent = Intent(context, com.freetime.app.MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra("CHAT_ID", recipientId)
        }
        val pendingIntent = PendingIntent.getActivity(context, ONGOING_CALL_NOTIFICATION_ID, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

        val notificationBuilder = NotificationCompat.Builder(context, CALL_SILENT_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setLargeIcon(BitmapFactory.decodeResource(context.resources, R.drawable.freetime_logo))
            .setColor(context.getColor(R.color.notification_color))
            .setSubText("FreeTime")
            .setContentTitle(context.getString(R.string.notif_ongoing_call))
            .setContentText(context.getString(R.string.notif_in_call_with, recipientName))
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setOngoing(true)
            .setContentIntent(pendingIntent)
            .setUsesChronometer(true)

        try {
            NotificationManagerCompat.from(context).notify(ONGOING_CALL_NOTIFICATION_ID, notificationBuilder.build())
        } catch (e: SecurityException) {}
    }

    fun cancelOngoingCallNotification(context: Context) {
        try {
            NotificationManagerCompat.from(context).cancel(ONGOING_CALL_NOTIFICATION_ID)
        } catch (e: Exception) {}
    }

    }
