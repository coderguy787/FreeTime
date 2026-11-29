package com.freetime.app.data.network

data class LoginRequest(
    val username: String,
    val password: String,
    val deviceId: String = "",
    val rememberMe: Boolean = false,
    val force: Boolean = false,
    val deviceInfo: DeviceInfo? = null
)

data class DeviceInfo(
    val platform: String,
    val deviceName: String,
    val osVersion: String,
    val appVersion: String,
    val androidId: String = "",
    val buildId: String = ""
)

data class LoginResponse(
    val success: Boolean,
    val message: String,
    val userId: String = "",
    val token: String = "",
    val user: UserResponse? = null,
    val requiresTwoFactor: Boolean = false,
    val tempToken: String? = null,
    val setupRequired: Boolean = false,
    val sessionId: String? = null,
    val deviceId: String? = null
)

data class SignUpRequest(
    val username: String,
    val email: String,
    val displayName: String? = null,
    val password: String,
    val confirmPassword: String,
    val deviceFingerprint: DeviceFingerprint? = null
)

data class DeviceFingerprint(
    val deviceId: String,
    val deviceModel: String,
    val deviceBrand: String,
    val osVersion: String,
    val appVersion: String,
    val buildFingerprint: String,
    val androidId: String,
    val timestamp: Long = System.currentTimeMillis(),
    val hardwareSerial: String = "unknown",
    val deviceName: String = "unknown",
    val product: String = "unknown",
    val fingerprintHash: String = ""
)

data class SignUpResponse(
    val success: Boolean,
    val message: String = "",
    val error: String? = null,
    val token: String = "",
    val user: SignUpUserInfo? = null,
    val tempToken: String? = null,
    val userId: String? = null
)

data class SignUpUserInfo(
    val id: String = "",
    val username: String = "",
    val email: String = "",
    val name: String = "",
    val role: String = "USER",
    val createdAt: String = ""
)

data class DeviceRegisterRequest(
    val deviceId: String,
    val deviceName: String,
    val deviceType: String = "android",
    val osVersion: String = "",
    val appVersion: String = ""
)

data class DeviceRegisterResponse(
    val success: Boolean,
    val message: String,
    val deviceId: String = ""
)

data class VerifyResponse(
    val success: Boolean,
    val valid: Boolean,
    val userId: String = "",
    val username: String = ""
)

data class UserResponse(
    val _id: String,
    val userId: String,
    val username: String,
    val email: String = "",
    val displayName: String = "",
    val bio: String = "",
    val profileImageUrl: String? = null,
    val avatar: String? = null,
    val tags: List<String> = emptyList(),
    val status: String = "offline",
    val privacyLevel: String = "public",
    val isOnline: Boolean = false,
    val lastSeen: Long = 0,
    val createdAt: Long = 0,
    val updatedAt: Long = 0
)

data class UpdateUserRequest(
    val email: String? = null,
    val status: String? = null,
    val bio: String? = null,
    val displayName: String? = null,
    val profilePicture: String? = null
)

// same id under two names depending on endpoint
data class MessageResponse(
    val _id: String,
    val id: String? = null,
    // The server returns the stable ``messageId`` alongside the Mongo
    // ``_id``; prefer it so deletes and reactions address the same row the
    // Linux client does.
    val messageId: String? = null,
    val senderId: String,
    val recipientId: String,
    val content: String? = null,
    val timestamp: Long,
    val read: Boolean = false,
    val type: String = "text",
    val senderAvatar: String? = null,
    val senderName: String? = null,
    val senderUsername: String? = null,
    val senderDisplayName: String? = null,
    val senderRole: String? = null,
    val mediaId: String? = null,
    val mediaType: String? = null,
    val mediaName: String? = null,
    val mediaShareMode: String? = null,
    val reactions: Map<String, List<String>> = emptyMap(),
    val replyToMessageId: String? = null,
    val replyToUsername: String? = null,
    val replyToText: String? = null,
    val senderTags: List<String> = emptyList(),
    val senderIsAdmin: Boolean = false,
    val senderIsModerator: Boolean = false,
    val subject: String? = null,
    val isAdminAnnouncement: Boolean = false,
    val stickerId: String? = null,
    val packId: String? = null,
    val stickerEmoji: String? = null
)

data class SendMessageRequest(
    val recipientId: String,
    val content: String,
    val type: String = "text",
    val replyToMessageId: String? = null,
    val replyToUsername: String? = null,
    val replyToText: String? = null,
    val stickerId: String? = null,
    val packId: String? = null,
    val stickerEmoji: String? = null
)

// --- Sticker catalog DTOs (shared by the chat picker and the API service) ---
data class Sticker(
    val id: String = "",
    val packId: String = "",
    val emoji: String = "",
    val keywords: List<String> = emptyList(),
    val url: String = "",
    val mimeType: String = "",
    val width: Int = 0,
    val height: Int = 0,
    val ownerId: String = ""
)

data class StickerPack(
    val id: String = "",
    val name: String = "",
    val publisher: String = "",
    val description: String = "",
    val coverUrl: String = "",
    val stickers: List<Sticker> = emptyList(),
    val isPersonal: Boolean = false,
    val ownerId: String = ""
)

data class StickerPacksResponse(
    val success: Boolean = false,
    val packs: List<StickerPack> = emptyList()
)


data class FcmTokenRequest(
    val fcmToken: String,
    val deviceId: String = ""
)

data class FcmTokenResponse(
    val success: Boolean,
    val message: String
)

data class FileUploadRequest(
    val fileName: String,
    val fileData: String,
    val fileType: String,
    val fileSize: Long
)

data class FileUploadResponse(
    val success: Boolean,
    val message: String,
    val fileId: String = "",
    val url: String = ""
)

data class FileResponse(
    val _id: String,
    val fileId: String,
    val fileName: String,
    val fileType: String,
    val fileSize: Long,
    val uploadedBy: String,
    val uploadedAt: Long,
    val url: String = ""
)

data class DeleteFileResponse(
    val success: Boolean,
    val message: String
)

data class ProfileImageUploadRequest(
    val imageData: String,
    val imageType: String = "image/jpeg"
)

data class ProfileImageResponse(
    val success: Boolean,
    val message: String = "",
    val imageUrl: String = ""
)

data class DeleteProfileImageResponse(
    val success: Boolean,
    val message: String
)

data class UpdateUserProfileRequest(
    val username: String? = null,
    val displayName: String? = null,
    val bio: String? = null,
    val phone: String? = null,
    val status: String? = null,
    val privacyLevel: String? = null,
    val tags: List<String>? = null,
    val profilePicture: String? = null,
    val pronouns: String? = null
)

data class PrivacySettingsRequest(
    val lastSeen: String = "friends",
    val onlineStatus: String = "friends",
    val bio: String = "friends",
    val aboutBio: String = "friends",
    val calls: String = "friends",
    val groups: String = "friends",
    val avatar: String = "friends",
    val banner: String = "friends",
    val badges: String = "friends",
    val tags: String = "friends",
    val status: String = "friends"
)

data class PrivacySettingsResponse(
    val success: Boolean = true,
    val message: String = "",
    val privacySettings: Map<String, String> = emptyMap(),
    val settings: Map<String, String> = emptyMap()
)

typealias PrivacySettings = Map<String, String>


data class SendFcmNotificationRequest(
    val recipientId: String,
    val title: String,
    val body: String,
    val data: Map<String, String> = emptyMap()
)

data class NotificationResponse(
    val success: Boolean,
    val message: String,
    val notificationId: String = ""
)

data class NotificationSubscriptionRequest(
    val topics: List<String> = emptyList(),
    val enabled: Boolean = true
)

data class NotificationUnsubscriptionRequest(
    val topics: List<String> = emptyList()
)

data class KeyExchangeRequest(
    val publicKey: String,
    val keyType: String = "RSA"
)

data class KeyExchangeResponse(
    val success: Boolean,
    val message: String,
    val peerPublicKey: String = ""
)

data class PublicKeyResponse(
    val success: Boolean,
    val message: String = "",
    val userId: String = "",
    val publicKey: String = ""
)

data class HealthCheckResponse(
    val status: String,
    val timestamp: Long = 0,
    val uptime: Long = 0,
    val version: String = ""
)
data class RefreshTokenRequest(
    val refreshToken: String
)

data class RefreshTokenResponse(
    val success: Boolean,
    val message: String = "",
    val token: String = "",
    val refreshToken: String = "",
    val rememberMeEnabled: Boolean = false,
    val tokenExpiry: String = "24h",
    val refreshTokenExpiry: String = "30d"
)

// Request bodies carry the new room keys together with the legacy channel keys.
// The server accepts either spelling; keeping both is additive and keeps older
// deployments working.
data class CreateRoomRequestDto(
    val roomName: String = "",
    val channelName: String = "",
    val roomDescription: String? = null,
    val channelDescription: String? = null
)

data class SubscribeRoomRequestDto(
    val roomId: String = "",
    val channelId: String = ""
)

data class UnsubscribeRoomRequestDto(
    val roomId: String = "",
    val channelId: String = ""
)

@Deprecated("Use CreateRoomRequestDto")
typealias CreateChannelRequestDto = CreateRoomRequestDto

@Deprecated("Use SubscribeRoomRequestDto")
typealias SubscribeChannelRequestDto = SubscribeRoomRequestDto

@Deprecated("Use UnsubscribeRoomRequestDto")
typealias UnsubscribeChannelRequestDto = UnsubscribeRoomRequestDto

data class PostAnnouncementRequestDto(
    val content: String,
    val timestamp: Long = System.currentTimeMillis()
)

data class PinMessageRequestDto(
    val messageId: String,
    val roomId: String = "",
    val channelId: String = ""
)

// Responses accept both spellings and prefer the new one via resolveRoomId()/resolveRoomName().
data class RoomResponse(
    val roomId: String = "",
    val channelId: String = "",
    val roomName: String = "",
    val channelName: String = "",
    val roomDescription: String? = null,
    val channelDescription: String? = null,
    val createdBy: String = "",
    val createdAt: Long = 0,
    val subscriberCount: Int = 0
) {
    fun resolveRoomId(): String = roomId.ifBlank { channelId }
    fun resolveRoomName(): String = roomName.ifBlank { channelName }
    fun resolveRoomDescription(): String? = roomDescription ?: channelDescription
}

data class RoomMessageResponse(
    val messageId: String = "",
    val roomId: String = "",
    val channelId: String = "",
    val senderId: String = "",
    val content: String = "",
    val timestamp: Long = 0,
    val isPinned: Boolean = false
) {
    fun resolveRoomId(): String = roomId.ifBlank { channelId }
}

@Deprecated("Use RoomResponse")
typealias ChannelResponse = RoomResponse

@Deprecated("Use RoomMessageResponse")
typealias ChannelMessageResponse = RoomMessageResponse

data class DeleteHistoryRequestDto(
    val targetUserId: String,
    val chatId: String,
    val deletionType: String
)

data class DeleteHistoryResponseDto(
    val success: Boolean,
    val message: String,
    val deletedCount: Int = 0
)

data class CreateGroupRequest(
    val name: String,
    val description: String? = null,
    val members: List<String> = emptyList()
)

data class AddGroupMemberRequest(
    val userId: String,
    val username: String
)

data class LeaveGroupRequest(
    val groupId: String,
    val userId: String
)

data class SendGroupMessageRequest(
    val messageId: String,
    val groupId: String,
    val content: String,
    val timestamp: Long
)

data class GroupResponse(
    val success: Boolean = false,
    val groupId: String = "",
    val inviteLink: String? = null
)

data class MediaUploadRequest(
    val fileName: String,
    val mediaType: String,
    val mimeType: String,
    val messageId: String,
    val chatId: String,
    val fileData: String
)

data class MediaUploadResponse(
    val success: Boolean,
    val mediaId: String = "",
    val mediaType: String = "",
    val uploadUrl: String = "",
    val fileName: String = "",
    val message: String = "",
    val error: String? = null
)

data class SendFriendRequestRequest(
    val recipientId: String
)

data class FriendRequest(
    val id: String,
    val senderId: String,
    val senderName: String,
    val avatar: String? = null,
    val timestamp: Long,
    // some endpoints use different field names, parse both
    val requestId: String = id,
    val senderUsername: String = senderName,
    val avatarUrl: String? = avatar
)

data class Friend(
    val userId: String,
    val username: String,
    val displayName: String = "",
    val bio: String = "",
    val avatar: String? = null,
    val tags: List<String> = emptyList(),
    val status: String = "offline",
    val privacyLevel: String = "public",
    val isOnline: Boolean = false,
    val lastSeen: Long = 0
)

data class MediaDownloadRequestDto(
    val mediaId: String,
    val reason: String = "User requested download"
)

data class MediaDownloadResponse(
    val success: Boolean,
    val downloadRequest: DownloadRequestData? = null,
    val message: String = ""
)

data class DownloadRequestData(
    val id: String,
    val mediaId: String,
    val requesterId: String,
    val ownerId: String,
    val reason: String,
    val status: String,
    val createdAt: String
)

data class MediaDownloadApprovalResponse(
    val success: Boolean,
    val downloadUrl: String = "",
    val expiresAt: String = "",
    val approvedAt: String = "",
    val message: String = ""
)

data class MediaDownloadDenialResponse(
    val success: Boolean,
    val message: String = ""
)

data class MediaAttachment(
    val id: String,
    val mediaId: String,
    val fileName: String,
    val fileType: String,
    val mimeType: String,
    val fileSize: Long,
    val encryptedHash: String,
    val uploadedAt: Long,
    val uploadedBy: String
)

data class AddReactionRequest(
    val emoji: String
)

data class ReactionResponse(
    val success: Boolean,
    val messageId: String = "",
    val emoji: String = "",
    val reactions: Map<String, List<String>> = emptyMap()
)

data class GroupPictureResponse(
    val success: Boolean,
    val message: String,
    val pictureUrl: String? = null,
    val fileId: String? = null
)

data class ClearHistoryVoteResponse(
    val success: Boolean,
    val voteId: String,
    val requiredVotes: Int,
    val memberCount: Int,
    val message: String
)

data class CastVoteRequest(
    val vote: String
)

data class CastVoteResponse(
    val success: Boolean,
    val voteRecorded: Boolean,
    val yesVotes: Int,
    val noVotes: Int,
    val requiredVotes: Int,
    val result: String? = null,
    val message: String
)

// --- Call signalling / account recovery DTOs (ported from v1.3) ---

data class AddIceCandidateRequest(
    val candidate: String
)

data class AnswerCallRequest(
    val answer: String,
    val sdpAnswer: String? = null
)

data class CallCandidateRequest(
    val candidate: String,
    val sdpMLineIndex: Int = 0,
    val sdpMid: String? = null
)

data class CallResponse(
    val _id: String = "",
    val callId: String = "",
    val callerId: String = "",
    val recipientId: String = "",
    val callType: String = "",
    val status: String = "",
    val startTime: Long = 0L,
    val endTime: Long = 0L,
    val offer: String? = null,
    val answer: String? = null,
    val candidates: List<String> = emptyList()
)

data class DeleteCallResponse(
    val success: Boolean = false,
    val message: String
)

data class EndCallRequest(
    val duration: Int = 0
)

data class InitiateCallRequest(
    val recipientId: String = "",
    val callType: String = "",
    val offer: String? = null
)

data class RecoverRequest(
    val email: String
)

data class RecoverResponse(
    val success: Boolean = false,
    val message: String = "",
    val requiresTwoFactor: Boolean = false,
    val tempToken: String? = null,
    val has2FA: Boolean = false,
    val twoFaMethod: String = "",
    val nextStep: String = "",
    val contactSupport: Boolean = false,
    val errorCode: String = "",
    val error: String = ""
)

/** Minimal user shape returned by the 2FA exchange during recovery. */
data class RecoveryUser(
    val id: String = "",
    val username: String = "",
    val email: String = "",
    val name: String = ""
)

/** The 2FA exchange is shared by login and account recovery. */
data class RecoveryVerifyResponse(
    val success: Boolean = false,
    val token: String? = null,
    val user: RecoveryUser? = null,
    val error: String? = null,
    val message: String = ""
)

data class RejectCallRequest(
    val reason: String
)

data class ResetPasswordRequest(
    val newPassword: String
)

data class ResetPasswordResponse(
    val success: Boolean = false,
    val message: String = "",
    val error: String = ""
)

data class UpdateCallStatusRequest(
    val status: String
)

data class UpdateUserAdminRequest(
    val username: String? = null,
    val email: String? = null,
    val name: String? = null,
    val password: String? = null,
    val role: String? = null,
    val tags: List<String>? = null,
    val status: String? = null
)
