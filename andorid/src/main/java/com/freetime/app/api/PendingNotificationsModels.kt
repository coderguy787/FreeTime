package com.freetime.app.api

data class PendingNotificationsResponse(
    val messages: List<PendingMessage>,
    val calls: List<PendingCall> = emptyList()
)

data class PendingMessage(
    val chatId: String,
    val senderId: String,
    val senderName: String,
    val senderAvatar: String?,
    val content: String,
    val timestamp: Long,
    val messageId: String? = null,
    val senderDisplayName: String? = null
)

data class PendingCall(
    val callerId: String,
    val callerName: String,
    val callerAvatar: String?,
    val callType: String,
    val timestamp: Long
)

/** A call that is currently ringing and addressed to this user. */
data class PendingIncomingCall(
    val callId: String,
    val callerId: String,
    val callerName: String,
    val callerUsername: String,
    val callerAvatar: String?,
    val callType: String,
    val offerSdp: String,
    val createdAt: Long
)
