package com.freetime.app.ui.screens

/**
 * Simple message model used by the [EnhancedChatScreen] UI. It wraps the fields
 * an enhanced chat needs beyond the base message entity (reactions, pinning,
 * replies, forwarding and optional media attachments).
 */
data class EnhancedMessage(
    val id: String,
    val content: String,
    val senderName: String,
    val senderAvatar: String,
    val isSender: Boolean,
    val timestamp: String,
    val status: String = "sent",
    val reactions: Map<String, Int> = emptyMap(),
    val isEdited: Boolean = false,
    val isPinned: Boolean = false,
    val replyTo: String? = null,
    val forwardedFrom: String? = null,
    val mediaType: String? = null,
    val mediaUrl: String? = null
)