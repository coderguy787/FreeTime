package com.freetime.app.ui.screens

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import com.freetime.app.ui.components.telegram.Button
import com.freetime.app.ui.components.telegram.OutlinedButton
import com.freetime.app.ui.components.telegram.TextButton
import com.freetime.app.ui.components.telegram.IconButton
import com.freetime.app.ui.components.telegram.FloatingActionButton
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.BorderStroke
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.window.Popup
import com.freetime.app.R
import androidx.compose.ui.res.stringResource
import com.freetime.app.ui.components.CyberpunkTheme
import com.freetime.app.api.FreeTimeApiService
import com.freetime.app.data.network.ApiClient
import com.freetime.app.api.UserData
import com.freetime.app.api.FriendRequest
import com.freetime.app.api.Group
import com.freetime.app.data.local.SharedPreferencesHelper
import com.freetime.app.data.local.ContactIdentityResolver
import com.freetime.app.services.WebSocketManager
import com.freetime.app.services.BackgroundPollingService
import com.freetime.app.services.ConnectionState
import com.freetime.app.services.ServerStatusManager
import androidx.compose.ui.platform.LocalContext
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.freetime.app.notifications.InAppNotification
import com.freetime.app.notifications.InAppNotificationStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import android.Manifest
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import com.freetime.app.utils.GroupRefreshManager
import com.freetime.app.ui.animations.StaggeredItem
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.platform.LocalDensity
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

// home screen
object MascotBannerSessionState {
    var shownThisSession: Boolean = false

    // The mascot/"friends online" banner only reappears after this long,
    // instead of on every app open.
    const val MIN_INTERVAL_MS: Long = 7L * 24L * 60L * 60L * 1000L
    const val PREF_LAST_SHOWN_AT = "mascot_banner_last_shown_at"
}

data class ChatItem(
    val id: String,
    val name: String,
    val lastMessage: String,
    val timestamp: String,
    val isUnread: Boolean = false,
    val unreadCount: Int = 0,
    val isTyping: Boolean = false,
    val isOnline: Boolean = false,
    val avatarColor: Color = Color.Gray,
    val avatarUrl: String? = null,
    val tags: List<String> = emptyList(),
    val role: String = "",
    val isAdmin: Boolean = false,
    val isModerator: Boolean = false,
    val lastMessageTimestamp: Long = 0L
)

private fun isUnresolvedPeerName(name: String?, userId: String): Boolean =
    name.isNullOrBlank() || name == userId ||
        name.equals("User", ignoreCase = true) ||
        name.equals("Unknown", ignoreCase = true) ||
        name.equals("Unknown user", ignoreCase = true) ||
        name.equals("Friend", ignoreCase = true)

/**
 * Fills the chat list previews from the local Room database so a conversation
 * shows its last message even before the network round-trip completes.
 */
private suspend fun fillChatPreviews(context: Context, chats: List<ChatItem>): List<ChatItem> =
    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        try {
            val db = com.freetime.app.data.local.database.FreeTimeDatabase.getInstance(context)
            val enc = com.freetime.app.data.local.encryption.EncryptionManager(context)
            val repo = com.freetime.app.data.repository.MessageRepository(db, enc, context)
            val resolved = chats.map { chat ->
                if (isUnresolvedPeerName(chat.name, chat.id)) {
                    val identity = ContactIdentityResolver.resolve(context, chat.id, chat.name, chat.avatarUrl)
                    chat.copy(
                        name = identity.displayName,
                        avatarUrl = chat.avatarUrl?.takeIf { it.isNotBlank() } ?: identity.avatar
                    )
                } else chat
            }
            resolved.map { chat ->
                val latest = repo.getLatestMessage(chat.id)
                if (latest == null) {
                    chat
                } else {
                    val text = repo.decryptMessage(latest)
                    chat.copy(
                        lastMessage = if (text.isNotBlank()) text else chat.lastMessage,
                        lastMessageTimestamp = latest.timestamp
                    )
                }
            }
        } catch (e: Exception) {
            chats
        }
    }

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
@androidx.compose.runtime.NonRestartableComposable
fun ModernHomeScreen(
    onNavigateToChat: (String) -> Unit,
    onNavigateToSettings: () -> Unit,
    onNavigateToSearchFriends: () -> Unit,
    onNavigateToFriendRequests: () -> Unit,
    onNavigateToCreateGroup: () -> Unit,
    onNavigateToCreateRoom: () -> Unit,
    onNavigateToProfile: () -> Unit,
    onNavigateToJoinGroup: () -> Unit = {}
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs = SharedPreferencesHelper(context)
    var showApiResponseDialog by remember { mutableStateOf(false) }
    val savedFriendsApiResponse = remember { mutableStateOf(prefs.getString("last_api_friends_response", "")) }
    val apiService = remember(context) { FreeTimeApiService(context) }

    var selectedChat by remember { mutableStateOf<String?>(null) }
    var mascotShowMessage by remember {
        val lastShownAt = prefs.getLong(MascotBannerSessionState.PREF_LAST_SHOWN_AT, 0L)
        val intervalElapsed = lastShownAt <= 0L ||
            System.currentTimeMillis() - lastShownAt >= MascotBannerSessionState.MIN_INTERVAL_MS
        mutableStateOf(!MascotBannerSessionState.shownThisSession && intervalElapsed)
    }
    var searchQuery by remember { mutableStateOf("") }
    var chats by remember { mutableStateOf(listOf<ChatItem>()) }
    val lastSeenOfflineTimestamps = remember { mutableMapOf<String, Long>() }
    var isLoadingChats by remember { mutableStateOf(false) }
    var loadingError by remember { mutableStateOf("") }
    var pendingFriendRequestCount by remember { mutableStateOf(0) }
    val notifiedRequestIds = remember { mutableSetOf<String>() }
    var showNotificationCenter by remember { mutableStateOf(false) }
    var incomingMessages by remember { mutableStateOf(listOf<ChatItem>()) }
    var userGroups by remember { mutableStateOf(listOf<Group>()) }
    var isLoadingGroups by remember { mutableStateOf(false) }
    var groupsRefreshKey by remember { mutableStateOf(0) }
    var groupUnreadCounts by remember { mutableStateOf(mapOf<String, Int>()) }
    val homeListState = rememberLazyListState()
    var scrolledToGroupsOnOpen by remember { mutableStateOf(false) }

    // Groups load from the network while chats come from cache, so the list
    // first renders on the direct messages. Once groups first arrive, jump
    // back to the top so the app opens on the group chats.
    LaunchedEffect(userGroups) {
        if (!scrolledToGroupsOnOpen && userGroups.isNotEmpty()) {
            scrolledToGroupsOnOpen = true
            homeListState.scrollToItem(0)
        }
    }

    var githubRelease by remember { mutableStateOf<com.freetime.app.services.GitHubReleaseChecker.Release?>(null) }
    var showGithubUpdateDialog by remember { mutableStateOf(false) }
    var githubDownloading by remember { mutableStateOf(false) }

    // Checks the public GitHub releases feed for a newer build. Results are
    // cached for GitHubReleaseChecker.CACHE_TTL_MS, so this only performs a
    // real network request a few times per day.
    LaunchedEffect(Unit) {
        while (true) {
            val release = com.freetime.app.services.GitHubReleaseChecker.latest(context)
            githubRelease = release?.takeIf {
                com.freetime.app.services.GitHubReleaseChecker.isOutdated(it.version)
            }
            delay(com.freetime.app.services.GitHubReleaseChecker.CACHE_TTL_MS)
        }
    }

    val wsManager = remember { WebSocketManager.getInstance() }
    var connectionState by remember { mutableStateOf(wsManager.getConnectionState()) }

    LaunchedEffect(wsManager) {
        wsManager.connectionState.collect { newState ->
            connectionState = newState
        }
    }

    var isServerDown by remember { mutableStateOf(ServerStatusManager.isDown()) }
    LaunchedEffect(Unit) {
        ServerStatusManager.isServerDown.collect { down ->
            isServerDown = down
        }
    }

    val initCalledRef = remember { mutableStateOf(false) }
    if (!initCalledRef.value) {
        initCalledRef.value = true
        android.util.Log.d("FREETIME_HOME", "ModernHomeScreen: Initializing home screen")
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        android.util.Log.d("FREETIME_HOME", "POST_NOTIFICATIONS permission: ${if (isGranted) "GRANTED" else "DENIED"}")
    }

    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    if (showApiResponseDialog) {
        AlertDialog(
            onDismissRequest = { showApiResponseDialog = false },
            title = { Text(stringResource(R.string.home_raw_friends_api_response)) },
            text = {
                val body = prefs.getString("last_api_friends_response", stringResource(R.string.home_no_saved_response)) ?: stringResource(R.string.home_no_saved_response)
                Column {
                    Text(body, color = CyberpunkTheme.LightGray, fontSize = 12.sp)
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(stringResource(R.string.home_saved_format, prefs.getLong("last_api_friends_response_ts", 0)), color = CyberpunkTheme.GhostGray, fontSize = 10.sp)
                }
            },
            confirmButton = {
                TextButton(onClick = { showApiResponseDialog = false }) { Text(stringResource(R.string.home_close)) }
            },
            containerColor = Color(0xFF0D0D1A)
        )
    }

    LaunchedEffect(Unit) {
        scope.launch {
            try {
                apiService.connectWebSocket()
                android.util.Log.d("FREETIME_HOME", " WebSocket connected for real-time notifications")
            } catch (e: Exception) {
                android.util.Log.e("FREETIME_HOME", "WebSocket connection failed: ${e.message}")
            }
        }

        try {
            BackgroundPollingService.startPolling(context)
            android.util.Log.d("FREETIME_HOME", " Background polling started (max 1 min offline notification delay, NO Firebase needed!)")
        } catch (e: Exception) {
            android.util.Log.w("FREETIME_HOME", " Could not start background polling: ${e.message}")
        }
    }

    val globalNotificationListener = remember {
        object : com.freetime.app.services.WebSocketManager.WebSocketListener {
            override fun onNewMessage(message: com.freetime.app.services.WebSocketManager.MessageData) {
                android.util.Log.d("FREETIME_HOME", " New message notification from ${message.senderId}")

                val currentUserId = prefs.getUserId()
                if (!currentUserId.isNullOrBlank() && message.senderId != currentUserId) {
                    scope.launch(Dispatchers.IO) {
                        try {
                            val db = com.freetime.app.data.local.database.FreeTimeDatabase.getInstance(context)
                            val enc = com.freetime.app.data.local.encryption.EncryptionManager(context)
                            val chatId = message.senderId
                            val encrypted = enc.encrypt(message.content, "$chatId:${message.senderId}")
                            val isMediaContent = message.content.startsWith("[Media:")
                            val incomingMediaName = if (isMediaContent) {
                                message.mediaName?.takeIf { it.isNotBlank() && it != "null" }
                                    ?: message.content.substringAfter("]", "").trim().takeIf { it.isNotEmpty() }
                            } else null
                            val entity = com.freetime.app.data.local.database.MessageEntity(
                                messageId = message.messageId.ifBlank { java.util.UUID.randomUUID().toString() },
                                chatId = chatId,
                                senderId = message.senderId,
                                contentEncrypted = encrypted,
                                timestamp = if (message.createdAt > 0L) message.createdAt else System.currentTimeMillis(),
                                isRead = com.freetime.app.notifications.NotificationHelper.currentActiveChatId == chatId,
                                syncState = "synced",
                                replyToMessageId = message.replyToMessageId,
                                replyToUsername = message.replyToUsername,
                                replyToText = message.replyToText,
                                mediaType = message.mediaType ?: incomingMediaName?.let { com.freetime.app.utils.ChatUtils.inferMediaKind(null, it) },
                                mediaName = incomingMediaName
                            )
                            db.messageDao().insertMessage(entity)
                        } catch (e: Exception) {
                            android.util.Log.e("FREETIME_HOME", "Failed to persist incoming WS message: ${e.message}", e)
                        }
                    }
                }

                if (prefs.isUserMuted(message.senderId)) {
                    android.util.Log.d("FREETIME_HOME", " Muted user ${message.senderId} - skipping everything")
                    return
                }

                ContactIdentityResolver.cacheFromMessage(
                    context = context,
                    senderId = message.senderId,
                    username = message.senderUsername,
                    displayName = message.senderDisplayName ?: message.senderUsername,
                    avatar = message.senderAvatar
                )
                val senderIdentity = ContactIdentityResolver.resolve(
                    context,
                    message.senderId,
                    message.senderDisplayName ?: message.senderUsername,
                    message.senderAvatar
                )
                if (!prefs.isNotifyMessagesEnabled()) {
                    android.util.Log.d("FREETIME_HOME", " Message notifications disabled - skipping")
                } else {
                    val senderChat = chats.find { it.id == message.senderId }
                    val senderName = senderChat?.name?.takeIf {
                        !isUnresolvedPeerName(it, message.senderId)
                    } ?: senderIdentity.displayName
                    com.freetime.app.notifications.NotificationHelper.showMessageNotification(
                        context, senderName, message.content, message.senderId, messageId = message.messageId
                    )

                    com.freetime.app.notifications.InAppNotificationStore.addNotification(
                        com.freetime.app.notifications.InAppNotification(
                            type = "message",
                            title = senderName,
                            description = message.content,
                            senderId = message.senderId
                        )
                    )
                }

                val senderExists = chats.any { it.id == message.senderId }
                if (!senderExists) {
                    val displayName = if (message.senderId == com.freetime.app.api.ANNOUNCEMENT_USER_ID) {
                        com.freetime.app.api.ANNOUNCEMENT_DISPLAY_NAME
                    } else {
                        senderIdentity.displayName
                    }
                    val announcementItem = ChatItem(
                        id = message.senderId,
                        name = displayName,
                        lastMessage = message.content,
                        timestamp = context.getString(R.string.home_now),
                        isUnread = true,
                        unreadCount = 1,
                        isOnline = message.senderId == com.freetime.app.api.ANNOUNCEMENT_USER_ID,
                        avatarColor = Color(0xFFFFAA00),
                        avatarUrl = senderIdentity.avatar?.let { apiService.resolveAvatarUrl(it) },
                        tags = if (message.senderId == com.freetime.app.api.ANNOUNCEMENT_USER_ID) listOf("ADMIN", "ANNOUNCEMENT") else emptyList(),
                        role = if (message.senderId == com.freetime.app.api.ANNOUNCEMENT_USER_ID) "ADMIN" else "",
                        isAdmin = message.senderId == com.freetime.app.api.ANNOUNCEMENT_USER_ID,
                        isModerator = false,
                        lastMessageTimestamp = message.createdAt
                    )
                    chats = listOf(announcementItem) + chats
                } else {
                    chats = chats.map { chat ->
                        if (chat.id == message.senderId) {
                            chat.copy(
                                name = if (isUnresolvedPeerName(chat.name, chat.id)) {
                                    senderIdentity.displayName
                                } else chat.name,
                                avatarUrl = chat.avatarUrl?.takeIf { it.isNotBlank() }
                                    ?: senderIdentity.avatar?.let { apiService.resolveAvatarUrl(it) },
                                isUnread = true,
                                unreadCount = chat.unreadCount + 1,
                                lastMessage = message.content,
                                timestamp = context.getString(R.string.home_now),
                                lastMessageTimestamp = message.createdAt
                            )
                        } else chat
                    }
                }
            }
            override fun onGroupMessage(message: com.freetime.app.services.WebSocketManager.GroupMessageData) {
                android.util.Log.d("FREETIME_HOME", " Group message from ${message.senderUsername} in group ${message.groupId}")

                if (prefs.isGroupMuted(message.groupId)) {
                    android.util.Log.d("FREETIME_HOME", " Group ${message.groupId} is muted - skipping")
                    return
                }
                if (message.senderId.isNotEmpty() && prefs.isUserMuted(message.senderId)) {
                    android.util.Log.d("FREETIME_HOME", " Sender ${message.senderId} is muted - skipping group message")
                    return
                }

                if (!prefs.isNotifyGroupUpdatesEnabled()) {
                    android.util.Log.d("FREETIME_HOME", " Group notifications disabled - skipping")
                    return
                }

                if (com.freetime.app.notifications.NotificationHelper.currentActiveChatId == message.groupId) {
                    android.util.Log.d("FREETIME_HOME", " Skipping notification - user viewing this group")
                    return
                }

                val groupChat = chats.find { it.id == message.groupId }
                val groupName = groupChat?.name ?: context.getString(R.string.home_group)

                com.freetime.app.notifications.NotificationHelper.showGroupMessageNotification(
                    context, groupName, message.senderUsername, message.content, message.groupId, message.senderId
                )

                com.freetime.app.notifications.InAppNotificationStore.addNotification(
                    com.freetime.app.notifications.InAppNotification(
                        type = "groupMessage",
                        title = context.getString(R.string.home_user_in_group_format, message.senderUsername, groupName),
                        description = message.content,
                        senderId = message.senderId,
                        chatId = message.groupId
                    )
                )

                chats = chats.map { chat ->
                    if (chat.id == message.groupId) {
                        chat.copy(
                            isUnread = true,
                            unreadCount = chat.unreadCount + 1,
                            lastMessage = context.getString(R.string.home_user_message_format, message.senderUsername, message.content),
                            timestamp = context.getString(R.string.home_now)
                        )
                    } else chat
                }
                groupUnreadCounts = groupUnreadCounts + (message.groupId to ((groupUnreadCounts[message.groupId] ?: 0) + 1))
            }

            override fun onGroupMemberJoined(data: com.freetime.app.services.WebSocketManager.GroupMemberActionData) {
                android.util.Log.d("FREETIME_HOME", " ${data.username} joined group ${data.groupId}")

                if (!prefs.isNotifyGroupUpdatesEnabled()) {
                    android.util.Log.d("FREETIME_HOME", " Group notifications disabled - skipping")
                    return
                }

                val groupChat = chats.find { it.id == data.groupId }
                val groupName = groupChat?.name ?: context.getString(R.string.home_group)

                com.freetime.app.notifications.NotificationHelper.showGroupMemberActionNotification(
                    context, groupName, data.username, context.getString(R.string.home_action_joined), data.groupId
                )

                com.freetime.app.notifications.InAppNotificationStore.addNotification(
                    com.freetime.app.notifications.InAppNotification(
                        type = "groupMemberJoined",
                        title = groupName,
                        description = context.getString(R.string.home_user_joined_format, data.username),
                        senderId = data.userId
                    )
                )
            }

            override fun onGroupMemberLeft(data: com.freetime.app.services.WebSocketManager.GroupMemberActionData) {
                android.util.Log.d("FREETIME_HOME", " ${data.username} left group ${data.groupId}")

                if (!prefs.isNotifyGroupUpdatesEnabled()) {
                    android.util.Log.d("FREETIME_HOME", " Group notifications disabled - skipping")
                    return
                }

                val groupChat = chats.find { it.id == data.groupId }
                val groupName = groupChat?.name ?: context.getString(R.string.home_group)

                com.freetime.app.notifications.NotificationHelper.showGroupMemberActionNotification(
                    context, groupName, data.username, context.getString(R.string.home_action_left), data.groupId
                )

                com.freetime.app.notifications.InAppNotificationStore.addNotification(
                    com.freetime.app.notifications.InAppNotification(
                        type = "groupMemberLeft",
                        title = groupName,
                        description = context.getString(R.string.home_user_left_format, data.username),
                        senderId = data.userId
                    )
                )
            }

            override fun onGroupInviteReceived(data: com.freetime.app.services.WebSocketManager.GroupInviteData) {
                android.util.Log.d("FREETIME_HOME", " Group invite: ${data.inviterName} invited you to ${data.groupName}")

                if (!prefs.isNotifyGroupUpdatesEnabled()) {
                    android.util.Log.d("FREETIME_HOME", " Group notifications disabled - skipping")
                    return
                }

                com.freetime.app.notifications.NotificationHelper.showGroupInviteNotification(
                    context, data.groupName, data.inviterName, data.groupId
                )

                com.freetime.app.notifications.InAppNotificationStore.addNotification(
                    com.freetime.app.notifications.InAppNotification(
                        type = "groupInvite",
                        title = data.groupName,
                        description = context.getString(R.string.home_inviter_invited_you_format, data.inviterName),
                        senderId = data.groupId,
                        inviteId = data.inviteId
                    )
                )
            }

            override fun onGroupMemberPromoted(data: com.freetime.app.services.WebSocketManager.GroupMemberActionData) {
                android.util.Log.d("FREETIME_HOME", " ${data.username} promoted to admin in group ${data.groupId}")

                if (!prefs.isNotifyGroupUpdatesEnabled()) {
                    android.util.Log.d("FREETIME_HOME", " Group notifications disabled - skipping")
                    return
                }

                val groupChat = chats.find { it.id == data.groupId }
                val groupName = groupChat?.name ?: context.getString(R.string.home_group)

                com.freetime.app.notifications.NotificationHelper.showGroupMemberActionNotification(
                    context, groupName, data.username, context.getString(R.string.home_action_promoted), data.groupId
                )

                com.freetime.app.notifications.InAppNotificationStore.addNotification(
                    com.freetime.app.notifications.InAppNotification(
                        type = "groupMemberPromoted",
                        title = groupName,
                        description = context.getString(R.string.home_user_now_admin_format, data.username),
                        senderId = data.userId
                    )
                )
            }

            override fun onGroupMemberRemoved(data: com.freetime.app.services.WebSocketManager.GroupMemberActionData) {
                android.util.Log.d("FREETIME_HOME", " ${data.username} removed from group ${data.groupId}")

                if (!prefs.isNotifyGroupUpdatesEnabled()) {
                    android.util.Log.d("FREETIME_HOME", " Group notifications disabled - skipping")
                    return
                }

                val groupChat = chats.find { it.id == data.groupId }
                val groupName = groupChat?.name ?: context.getString(R.string.home_group)

                com.freetime.app.notifications.NotificationHelper.showGroupMemberActionNotification(
                    context, groupName, data.username, context.getString(R.string.home_action_removed), data.groupId
                )

                com.freetime.app.notifications.InAppNotificationStore.addNotification(
                    com.freetime.app.notifications.InAppNotification(
                        type = "groupMemberRemoved",
                        title = groupName,
                        description = context.getString(R.string.home_user_was_removed_format, data.username),
                        senderId = data.userId
                    )
                )
            }

            override fun onGroupMemberDemoted(data: com.freetime.app.services.WebSocketManager.GroupMemberActionData) {
                android.util.Log.d("FREETIME_HOME", " ${data.username} demoted in group ${data.groupId}")
                if (!prefs.isNotifyGroupUpdatesEnabled()) return
                val groupChat = chats.find { it.id == data.groupId }
                val groupName = groupChat?.name ?: context.getString(R.string.home_group)
                com.freetime.app.notifications.NotificationHelper.showGroupMemberActionNotification(
                    context, groupName, data.username, context.getString(R.string.home_action_demoted), data.groupId
                )
                com.freetime.app.notifications.InAppNotificationStore.addNotification(
                    com.freetime.app.notifications.InAppNotification(
                        type = "groupMemberDemoted",
                        title = groupName,
                        description = context.getString(R.string.home_user_no_longer_admin_format, data.username),
                        senderId = data.userId
                    )
                )
            }

            override fun onGroupHistoryCleared(data: com.freetime.app.services.WebSocketManager.GroupHistoryClearedData) {}

            override fun onRoomMessage(message: com.freetime.app.services.WebSocketManager.RoomMessageData) {}
            override fun onUserTyping(typingData: com.freetime.app.services.WebSocketManager.TypingData) {}
            override fun onMessageRead(readData: com.freetime.app.services.WebSocketManager.ReadReceiptData) {}
            override fun onConversationAllRead(readData: com.freetime.app.services.WebSocketManager.ConversationReadData) {}
            override fun onIncomingCall(callData: com.freetime.app.services.WebSocketManager.IncomingCallData) {
                android.util.Log.d("FREETIME_HOME", "Incoming call from ${callData.callerUsername}")

                if (com.freetime.app.webrtc.CallSignaling.isBusyForIncoming(callData.callId)) {
                    android.util.Log.d("FREETIME_HOME", "Busy - auto-rejecting incoming call ${callData.callId}")
                    scope.launch(Dispatchers.IO) {
                        try {
                            com.freetime.app.api.FreeTimeApiService(context)
                                .rejectCall(callData.callId, "User already in a call")
                        } catch (e: Exception) {
                            android.util.Log.e("FREETIME_HOME", "Failed to auto-reject busy call: ${e.message}")
                        }
                    }
                    return
                }

                com.freetime.app.notifications.NotificationHelper.showIncomingCallNotification(
                    context,
                    callData.callerUsername,
                    callData.callerId,
                    callData.callType,
                    callData.callId,
                    callData.callerAvatar,
                    callData.sdpOffer
                )

                com.freetime.app.notifications.InAppNotificationStore.addNotification(
                    com.freetime.app.notifications.InAppNotification(
                        type = "call",
                        title = callData.callerUsername,
                        description = context.getString(R.string.home_incoming_call_format, callData.callType),
                        senderId = callData.callerId
                    )
                )
            }
            override fun onCallAnswered(callData: com.freetime.app.services.WebSocketManager.CallAnsweredData) {}
            override fun onCallRejected(callData: com.freetime.app.services.WebSocketManager.CallRejectedData) {
                com.freetime.app.webrtc.CallSignaling.clearWaitingIncomingCall(callData.callId)
                // The caller cancelled while this device was still ringing.
                com.freetime.app.notifications.NotificationHelper.cancelCallNotification(
                    context, "", callData.callId
                )
                com.freetime.app.services.CallForegroundService.stop(context, callData.callId)
            }
            override fun onCallEnded(callData: com.freetime.app.services.WebSocketManager.CallEndedData) {
                com.freetime.app.webrtc.CallSignaling.clearWaitingIncomingCall(callData.callId)
                com.freetime.app.notifications.NotificationHelper.cancelCallNotification(
                    context, "", callData.callId
                )
                com.freetime.app.services.CallForegroundService.stop(context, callData.callId)
            }
            override fun onIceCandidate(iceData: com.freetime.app.services.WebSocketManager.IceCandidateData) {}
            override fun onUserStatusChanged(statusData: com.freetime.app.services.WebSocketManager.UserStatusData) {
                android.util.Log.d("FREETIME_HOME", " Online status changed: ${statusData.userId} online=${statusData.isOnline}")
                if (!statusData.isOnline) {
                    lastSeenOfflineTimestamps[statusData.userId] = System.currentTimeMillis()
                } else {
                    lastSeenOfflineTimestamps.remove(statusData.userId)
                }
                chats = chats.map { chat ->
                    if (chat.id == statusData.userId) {
                        chat.copy(
                            isOnline = statusData.isOnline,
                            timestamp = if (statusData.isOnline) context.getString(R.string.home_online_lower)
                                else formatLastSeen(statusData.lastSeen.ifEmpty { null })
                        )
                    } else chat
                }
            }
            override fun onReactionReceived(reactionData: com.freetime.app.services.WebSocketManager.ReactionData) {}
            override fun onFriendRequestAutoAccepted(data: com.freetime.app.services.WebSocketManager.FriendRequestAutoAcceptedData) {
                android.util.Log.d("FREETIME_HOME", " Friend request auto-accepted from ${data.userId}, refreshing badge")

                com.freetime.app.notifications.InAppNotificationStore.addNotification(
                    com.freetime.app.notifications.InAppNotification(
                        type = "friendAccepted",
                        title = data.username,
                        description = context.getString(R.string.home_user_accepted_request_format, data.username),
                        senderId = data.userId
                    )
                )

                scope.launch {
                    try {
                        val result = apiService.getPendingRequests()
                        result.onSuccess { requests ->
                            pendingFriendRequestCount = requests.size
                            android.util.Log.d("FREETIME_HOME", " Badge updated: ${requests.size} pending requests")
                        }
                    } catch (e: Exception) {
                        android.util.Log.e("FREETIME_HOME", "Error refreshing pending requests: ${e.message}")
                    }
                }
            }
            override fun onFriendAdded(data: com.freetime.app.services.WebSocketManager.FriendAddedData) {
                android.util.Log.d("FREETIME_HOME", " New friend added: ${data.username} (${data.userId})")
            }
            override fun onFriendRemoved(data: com.freetime.app.services.WebSocketManager.FriendRemovedData) {
                android.util.Log.d("FREETIME_HOME", " Friend removed: ${data.removedFriendId}")
            }
            override fun onUserProfileUpdated(data: com.freetime.app.services.WebSocketManager.UserProfileUpdatedData) {
                android.util.Log.d("FREETIME_HOME", " Profile updated for friend: ${data.userId}")
                val updatedAvatar = data.avatar ?: data.profileImageUrl
                ContactIdentityResolver.cacheFromMessage(
                    context = context,
                    senderId = data.userId,
                    username = null,
                    displayName = null,
                    avatar = updatedAvatar
                )
                val identity = ContactIdentityResolver.resolve(context, data.userId)
                chats = chats.map { chat ->
                    if (chat.id == data.userId) {
                        chat.copy(
                            name = if (isUnresolvedPeerName(chat.name, chat.id)) {
                                identity.displayName
                            } else chat.name,
                            avatarUrl = updatedAvatar?.let { apiService.resolveAvatarUrl(it) }
                                ?: identity.avatar?.let { apiService.resolveAvatarUrl(it) }
                                ?: chat.avatarUrl,
                            timestamp = if (chat.isOnline) context.getString(R.string.home_online_lower) else chat.timestamp
                        )
                    } else chat
                }
            }

            override fun onNotificationReceived(data: com.freetime.app.services.WebSocketManager.InternalNotificationData) {
                android.util.Log.d("FREETIME_HOME", " Internal notification received: ${data.title}")

                com.freetime.app.notifications.NotificationHelper.showInternalNotification(context, data)

                val senderId = data.data.optString("senderId", "")
                val type = data.data.optString("type", "notification")

                com.freetime.app.notifications.InAppNotificationStore.addNotification(
                    com.freetime.app.notifications.InAppNotification(
                        type = type,
                        title = data.title,
                        description = data.body,
                        senderId = senderId
                    )
                )

            }

            override fun onFriendRequestReceived(data: com.freetime.app.services.WebSocketManager.FriendRequestEventData) {
                android.util.Log.d("FREETIME_HOME", " Friend request received from ${data.senderName}")

                if (prefs.isNotifyFriendRequestsEnabled()) {
                    com.freetime.app.notifications.NotificationHelper.showFriendRequestNotification(
                        context, data.senderName, data.senderId, data.requestId
                    )
                }

                com.freetime.app.notifications.InAppNotificationStore.addNotification(
                    com.freetime.app.notifications.InAppNotification(
                        type = "friendRequest",
                        title = data.senderName,
                        description = context.getString(R.string.home_wants_to_be_your_friend),
                        senderId = data.senderId
                    )
                )

                scope.launch {
                    try {
                        val result = apiService.getPendingRequests()
                        result.onSuccess { requests ->
                            pendingFriendRequestCount = requests.size
                            android.util.Log.d("FREETIME_HOME", " Pending requests badge updated: ${requests.size}")
                        }
                    } catch (e: Exception) {
                        android.util.Log.e("FREETIME_HOME", "Error refreshing pending requests: ${e.message}")
                    }
                }
            }

            override fun onFriendRequestAccepted(data: com.freetime.app.services.WebSocketManager.FriendRequestEventData) {
                android.util.Log.d("FREETIME_HOME", " Friend request accepted by ${data.senderName}")

                if (prefs.isNotifyFriendRequestsEnabled()) {
                    com.freetime.app.notifications.NotificationHelper.showFriendRequestAcceptedNotification(
                        context, data.senderName, data.senderId
                    )
                }

                com.freetime.app.notifications.InAppNotificationStore.addNotification(
                    com.freetime.app.notifications.InAppNotification(
                        type = "friendAccepted",
                        title = data.senderName,
                        description = context.getString(R.string.home_accepted_your_friend_request),
                        senderId = data.senderId
                    )
                )
            }

            override fun onFriendRequestRejected(data: com.freetime.app.services.WebSocketManager.FriendRequestEventData) {
                android.util.Log.d("FREETIME_HOME", " Friend request rejected by ${data.senderName}")

                com.freetime.app.notifications.InAppNotificationStore.addNotification(
                    com.freetime.app.notifications.InAppNotification(
                        type = "friendRejected",
                        title = data.senderName,
                        description = context.getString(R.string.home_declined_your_friend_request),
                        senderId = data.senderId
                    )
                )
            }

            override fun onFriendRequestCanceled(data: com.freetime.app.services.WebSocketManager.FriendRequestEventData) {
                android.util.Log.d("FREETIME_HOME", " Friend request canceled by ${data.senderName}")

                com.freetime.app.notifications.InAppNotificationStore.addNotification(
                    com.freetime.app.notifications.InAppNotification(
                        type = "friendCanceled",
                        title = data.senderName,
                        description = context.getString(R.string.home_canceled_their_friend_request),
                        senderId = data.senderId
                    )
                )

                scope.launch {
                    try {
                        val result = apiService.getPendingRequests()
                        result.onSuccess { requests ->
                            pendingFriendRequestCount = requests.size
                        }
                    } catch (e: Exception) {
                        android.util.Log.e("FREETIME_HOME", "Error refreshing pending requests: ${e.message}")
                    }
                }
            }

            override fun onMediaDownloadRequested(data: com.freetime.app.services.WebSocketManager.MediaDownloadRequestData) {
                android.util.Log.d("FREETIME_HOME", " RECEIVED onMediaDownloadRequested: mediaId=${data.mediaId}, requester=${data.requesterName}, requestId=${data.requestId}")

                com.freetime.app.notifications.InAppNotificationStore.addNotification(
                    com.freetime.app.notifications.InAppNotification(
                        type = "downloadRequest",
                        title = data.requesterName,
                        description = context.getString(R.string.home_requested_to_download_your_media),
                        senderId = data.requesterId
                    )
                )
            }

            override fun onConnectionEstablished() {
                android.util.Log.d("FREETIME_HOME", " WebSocket connected for notifications")
            }
            override fun onConnectionLost() {
                android.util.Log.d("FREETIME_HOME", " WebSocket disconnected")
            }
            override fun onError(error: String) {
                android.util.Log.e("FREETIME_HOME", "WebSocket error: $error")
            }
        }
    }

    LaunchedEffect(globalNotificationListener) {
        val wsManager = com.freetime.app.services.WebSocketManager.getInstance()
        wsManager.addListener(globalNotificationListener)
        android.util.Log.d("FREETIME_HOME", " WebSocket listener registered BEFORE connection")
    }

    DisposableEffect(Unit) {
        onDispose {
            val wsManager = com.freetime.app.services.WebSocketManager.getInstance()
            wsManager.removeListener(globalNotificationListener)
            android.util.Log.d("FREETIME_HOME", "WebSocket listener removed")
        }
    }

    LaunchedEffect(Unit) {
        scope.launch {
            try {
                val result = apiService.getPendingRequests()
                result.onSuccess { requests ->
                    pendingFriendRequestCount = requests.size
                    android.util.Log.d("FREETIME_HOME", " Pending friend requests: ${requests.size}")
                }
            } catch (e: Exception) {
                android.util.Log.e("FREETIME_HOME", "Error fetching pending requests: ${e.message}")
            }
        }
    }

    val globalRefreshKey = GroupRefreshManager.refreshTrigger.value

    LaunchedEffect(groupsRefreshKey, globalRefreshKey) {
        isLoadingGroups = true
        try {
            if (globalRefreshKey > 0) {
                android.util.Log.d("FREETIME_HOME", " Refresh triggered by global signal (key=$globalRefreshKey), clearing old groups...")
                userGroups = emptyList()
            }

            var groupsLoaded = false
            for (attempt in 0..1) {
                val result = apiService.getUserGroups()
                result.onSuccess { groups ->
                    groupsLoaded = true
                    ServerStatusManager.reportReachable(context)
                    val enrichedGroups = groups.map { group ->
                        if (group.profilePictureUrl.isNullOrEmpty() || group.profilePictureUrl == "undefined") {
                            group.copy(
                                profilePictureUrl = "${ApiClient.getBaseUrl().trimEnd('/')}/api/groups/${group.groupId}/picture"
                            )
                        } else {
                            group
                        }
                    }

                    android.util.Log.d("FREETIME_HOME", " Loaded ${enrichedGroups.size} groups (was ${userGroups.size})")
                    val oldGroupIds = userGroups.map { it.groupId }.toSet()
                    val newGroupIds = enrichedGroups.map { it.groupId }.toSet()
                    val removedGroups = oldGroupIds - newGroupIds
                    val addedGroups = newGroupIds - oldGroupIds

                    if (removedGroups.isNotEmpty()) {
                        android.util.Log.d("FREETIME_HOME", " Removed: ${removedGroups.size} group(s)")
                        removedGroups.forEach { groupId ->
                            android.util.Log.d("FREETIME_HOME", " - Removed: $groupId")
                        }
                    }
                    if (addedGroups.isNotEmpty()) {
                        android.util.Log.d("FREETIME_HOME", " Added: ${addedGroups.size} group(s)")
                    }

                    userGroups = enrichedGroups

                    enrichedGroups.forEach { group ->
                        android.util.Log.d("FREETIME_HOME", " Group: ${group.name}")
                        android.util.Log.d("FREETIME_HOME", " - PFP URL: ${group.profilePictureUrl}")
                        android.util.Log.d("FREETIME_HOME", " - Avatar: ${group.avatar ?: "NULL"}")
                        android.util.Log.d("FREETIME_HOME", " - InviteCode: ${group.inviteCode ?: "NULL"}")
                        android.util.Log.d("FREETIME_HOME", " - InviteLink: ${group.inviteLink ?: "NULL"}")
                    }
                }.onFailure { error ->
                    android.util.Log.e("FREETIME_HOME", " Error loading groups (attempt ${attempt + 1}): ${error.message}")
                    if (error.message?.contains("401") == true) {
                        android.util.Log.e("FREETIME_HOME", "401 Unauthorized - clearing auth data")
                        prefs.clearAllAuthenticationData()
                    }
                }
                if (groupsLoaded) break
                // transient failures self-heal instead of waiting for a manual refresh
                if (attempt == 0) delay(1500)
            }
        } catch (e: Exception) {
            android.util.Log.e("FREETIME_HOME", " Exception loading groups: ${e.message}", e)
        } finally {
            isLoadingGroups = false
        }
    }

    LaunchedEffect(Unit) {
        isLoadingChats = true
        try {
            val cachedFriendsJson = prefs.getCachedFriends()
            if (!cachedFriendsJson.isNullOrEmpty()) {
                try {
                    val cachedFriends = org.json.JSONArray(cachedFriendsJson)
                    val friendsList = mutableListOf<UserData>()
                    for (i in 0 until cachedFriends.length()) {
                        val obj = cachedFriends.getJSONObject(i)
                        friendsList.add(UserData(
                            userId = obj.optString("userId", ""),
                            username = obj.optString("username", ""),
                            name = obj.optString("name", ""),
                            email = obj.optString("email", ""),
                            avatar = obj.optString("avatar", ""),
                            bio = obj.optString("bio", ""),
                            isOnline = obj.optBoolean("isOnline", false),
                            lastSeen = obj.optString("lastSeen", null),
                            tags = obj.optJSONArray("tags")?.let { arr ->
                                val tagList: MutableList<String> = mutableListOf()
                                for (j in 0 until arr.length()) tagList.add(arr.getString(j))
                                tagList.toList() as List<String>
                            } ?: emptyList<String>(),
                            role = obj.optString("role", null),
                            isAdmin = obj.optBoolean("isAdmin", false),
                            isModerator = obj.optBoolean("isModerator", false)
                        ))
                    }

                    friendsList.forEach { friend ->
                        ContactIdentityResolver.cacheFromMessage(
                            context = context,
                            senderId = friend.userId,
                            username = friend.username,
                            displayName = friend.name,
                            avatar = friend.avatar,
                            role = friend.role,
                            tags = friend.tags
                        )
                    }
                    chats = friendsList.mapIndexed { index, friend ->
                        val identity = ContactIdentityResolver.resolve(
                            context, friend.userId, friend.name.ifBlank { friend.username }, friend.avatar
                        )
                        ChatItem(
                            id = friend.userId,
                            name = identity.displayName,
                            lastMessage = context.getString(R.string.home_tap_to_start_chatting),
                            timestamp = formatLastSeen(friend.lastSeen),
                            isUnread = false,
                            unreadCount = 0,
                            isTyping = false,
                            isOnline = false,
                            avatarColor = listOf(
                                Color(0xFFFF1493), Color(0xFF00FFFF), Color(0xFF9D4EDD),
                                Color(0xFF3A86FF), Color(0xFFFF7A00), Color(0xFF00FF00)
                            )[index % 6],
                            avatarUrl = apiService.resolveAvatarUrl(friend.avatar.orEmpty().ifBlank { identity.avatar.orEmpty() }),
                            tags = friend.tags,
                            role = friend.role ?: "",
                            isAdmin = friend.isAdmin,
                            isModerator = friend.isModerator
                        )
                    }
                    android.util.Log.d("FREETIME_HOME", " Loaded ${friendsList.size} friends from cache")
                } catch (e: Exception) {
                    android.util.Log.w("FREETIME_HOME", "Failed to parse cached friends: ${e.message}")
                }
            }

            val result = apiService.getFriends()
            result.onSuccess { friends ->
                android.util.Log.d("FREETIME_HOME", " Updated with ${friends.size} friends from API")

                try {
                    val friendsArray = org.json.JSONArray()
                    friends.forEach { friend ->
                        val obj = org.json.JSONObject()
                        obj.put("userId", friend.userId)
                        obj.put("username", friend.username)
                        obj.put("name", friend.name)
                        obj.put("email", friend.email)
                        obj.put("avatar", friend.avatar)
                        obj.put("bio", friend.bio)
                        obj.put("isOnline", false)
                        obj.put("lastSeen", friend.lastSeen ?: "")
                        val tagsArr = org.json.JSONArray(friend.tags)
                        obj.put("tags", tagsArr)
                        obj.put("role", friend.role ?: "")
                        obj.put("isAdmin", friend.isAdmin)
                        obj.put("isModerator", friend.isModerator)
                        friendsArray.put(obj)
                    }
                    prefs.saveFriendsCache(friendsArray.toString())
                } catch (e: Exception) {
                    android.util.Log.w("FREETIME_HOME", "Failed to cache friends: ${e.message}")
                }

                chats = friends.mapIndexed { index, friend ->
                    val identity = ContactIdentityResolver.resolve(
                        context, friend.userId, friend.name.ifBlank { friend.username }, friend.avatar
                    )
                    ChatItem(
                        id = friend.userId,
                        name = identity.displayName,
                        lastMessage = context.getString(R.string.home_tap_to_start_chatting),
                        timestamp = if (friend.isOnline) context.getString(R.string.home_online_lower) else formatLastSeen(friend.lastSeen),
                        isUnread = false,
                        unreadCount = 0,
                        isTyping = false,
                        isOnline = friend.isOnline,
                        avatarColor = listOf(
                            Color(0xFFFF1493), Color(0xFF00FFFF), Color(0xFF9D4EDD),
                            Color(0xFF3A86FF), Color(0xFFFF7A00), Color(0xFF00FF00)
                        )[index % 6],
                        avatarUrl = apiService.resolveAvatarUrl(friend.avatar.orEmpty().ifBlank { identity.avatar.orEmpty() }),
                        tags = friend.tags,
                        role = friend.role ?: "",
                        isAdmin = friend.isAdmin,
                        isModerator = friend.isModerator
                    )
                }
                chats = fillChatPreviews(context, chats)
                loadingError = ""
                ServerStatusManager.reportReachable(context)
            }
            result.onFailure { error ->
                android.util.Log.e("FREETIME_HOME", " Failed to load friends from API: ${error.message}")

                if (error.message?.contains("401") == true) {
                    android.util.Log.w("FREETIME_HOME", " Session expired (401). Navigating to login.")
                    prefs.clearAllAuthenticationData()
                    onNavigateToSettings()
                }

                val devSaveEnabled = prefs.getBoolean("dev_save_api_responses", false)
                if (chats.isEmpty()) {
                    loadingError = context.getString(R.string.home_failed_to_load_friends_format, error.message ?: context.getString(R.string.home_unknown_lower))
                    if (devSaveEnabled) loadingError += context.getString(R.string.home_tap_details_to_view_raw)
                } else {
                    loadingError = context.getString(R.string.home_using_cached_friends)
                }
                savedFriendsApiResponse.value = prefs.getString("last_api_friends_response", "")
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            android.util.Log.d("FREETIME_HOME", "ModernHomeScreen: Loading cancelled - screen left")
            throw e
        } catch (e: Exception) {
            android.util.Log.e("FREETIME_HOME", "ModernHomeScreen: Exception: ${e.message}", e)
            loadingError = context.getString(R.string.home_error_format, e.message ?: context.getString(R.string.home_unknown_error))
            if (chats.isEmpty()) {
                chats = emptyList()
            }
        } finally {
            isLoadingChats = false
        }

        while (true) {
            delay(30_000)
            try {
                val result = apiService.getFriends()
                result.onSuccess { friends ->
                    android.util.Log.d("FREETIME_HOME", " Online status poll: ${friends.filter { it.isOnline }.size}/${friends.size} online")
                    val now = System.currentTimeMillis()
                    chats = chats.mapNotNull { chat ->
                        val updatedFriend = friends.find { it.userId == chat.id }
                        if (updatedFriend != null) {
                            val wsOfflineAt = lastSeenOfflineTimestamps[chat.id]
                            val isWsOfflineRecent = wsOfflineAt != null && (now - wsOfflineAt) < 60_000
                            val effectiveOnline = updatedFriend.isOnline && !isWsOfflineRecent
                            chat.copy(
                                isOnline = effectiveOnline,
                                timestamp = if (effectiveOnline) context.getString(R.string.home_online_lower) else formatLastSeen(updatedFriend.lastSeen)
                            )
                        } else {
                            chat
                        }
                    }
                }
            } catch (e: Exception) {
                android.util.Log.e("FREETIME_HOME", "Online status poll error: ${e.message}")
            }
        }
    }

    LaunchedEffect(Unit) {
        while (true) {
            delay(15000)
            try {
                val requestsResult = apiService.getPendingFriendRequestsViaREST()
                requestsResult.onSuccess { pendingRequests ->
                    if (pendingRequests.isNotEmpty()) {
                        pendingRequests.forEach { request ->
                            if (request.requestId.isNotEmpty() && notifiedRequestIds.contains(request.requestId)) return@forEach
                            if (request.requestId.isNotEmpty()) notifiedRequestIds.add(request.requestId)
                            val userName = request.senderUsername.ifEmpty { context.getString(R.string.home_someone) }
                            android.util.Log.d("FREETIME_HOME", "REST Fallback: New friend request from $userName")
                            com.freetime.app.notifications.NotificationHelper.showFriendRequestNotification(
                                context = context,
                                senderName = userName,
                                senderId = request.senderId,
                                requestId = request.requestId
                            )
                            com.freetime.app.notifications.InAppNotificationStore.addNotification(
                                com.freetime.app.notifications.InAppNotification(
                                    type = "friendRequest",
                                    title = userName,
                                    description = context.getString(R.string.home_sent_you_a_friend_request),
                                    senderId = request.senderId
                                )
                            )
                        }
                        pendingFriendRequestCount = pendingRequests.size
                    }
                }
            } catch (e: Exception) {
                android.util.Log.d("FREETIME_HOME", "Fallback polling error (non-critical): ${e.message}")
            }
        }
    }

    LaunchedEffect(Unit) {
        while (true) {
            delay(30000)
            try {
                val diagResult = apiService.testSocketIODiagnostic()
                diagResult.onSuccess { diag ->
                    val connected = diag["clientConnected"] as? String ?: "unknown"
                    val transport = diag["currentTransport"] as? String ?: "none"
                    val socketId = diag["socketId"] as? String ?: "N/A"
                    android.util.Log.d("FREETIME_DIAG", " Socket.IO Status: Connected=$connected, Transport=$transport, SocketId=$socketId")

                    if (connected == "false" || transport == "none") {
                        android.util.Log.w("FREETIME_DIAG", " Socket.IO NOT CONNECTED! Relying on REST API fallback polling...")
                    } else {
                        android.util.Log.d("FREETIME_DIAG", " Socket.IO connected via $transport")
                    }
                }
                diagResult.onFailure { error ->
                    android.util.Log.w("FREETIME_DIAG", " Diagnostic check failed: ${error.message}")
                }
            } catch (e: Exception) {
                android.util.Log.d("FREETIME_DIAG", "Diagnostic error (non-critical): ${e.message}")
            }
        }
    }

    val filteredChats = remember(chats, searchQuery) {
        chats
            .filter { chat ->
                chat.name.contains(searchQuery, ignoreCase = true) ||
                    chat.lastMessage.contains(searchQuery, ignoreCase = true)
            }
            .sortedWith(
                compareByDescending<ChatItem> {
                    val hasUnread = it.unreadCount > 0 || it.isUnread
                    when {
                        it.isOnline && hasUnread -> 3
                        !it.isOnline && hasUnread -> 2
                        it.isOnline -> 1
                        else -> 0
                    }
                }.thenByDescending { it.lastMessageTimestamp }
            )
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                brush = Brush.verticalGradient(
                    colors = listOf(
                        CyberpunkTheme.Black,
                        Color(0xFF0A0E27)
                    )
                )
            )
            .systemBarsPadding()
            .imePadding()
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            TopAppBar(
                title = {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .padding(vertical = 4.dp)
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    stringResource(R.string.home_messages),
                                    style = MaterialTheme.typography.headlineSmall,
                                    color = CyberpunkTheme.White,
                                    fontWeight = FontWeight.ExtraBold,
                                    fontSize = 24.sp
                                )
                                if (isServerDown) {
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Icon(
                                        Icons.Default.CloudOff,
                                        contentDescription = stringResource(R.string.home_server_offline_desc),
                                        tint = Color(0xFFFF4444),
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }
                            Text(
                                stringResource(R.string.home_conversations_format, filteredChats.size),
                                style = MaterialTheme.typography.bodySmall,
                                color = CyberpunkTheme.LightGray,
                                fontSize = 12.sp
                            )
                        }

                        if (githubRelease != null) {
                            val updatePulse by rememberInfiniteTransition(label = "githubUpdatePulse").animateFloat(
                                initialValue = 1f,
                                targetValue = 1.12f,
                                animationSpec = infiniteRepeatable(
                                    animation = tween(durationMillis = 1100, easing = FastOutSlowInEasing),
                                    repeatMode = RepeatMode.Reverse
                                ),
                                label = "githubUpdatePulseScale"
                            )
                            val updateAvailableDesc = stringResource(R.string.home_update_available)
                            IconButton(
                                onClick = { showGithubUpdateDialog = true },
                                modifier = Modifier
                                    .size(40.dp)
                                    .semantics { contentDescription = updateAvailableDesc }
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(22.dp)
                                        .scale(updatePulse)
                                        .clip(CircleShape)
                                        .background(Color(0xFFE53935)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        "!",
                                        color = Color.White,
                                        fontWeight = FontWeight.Black,
                                        fontSize = 16.sp,
                                        lineHeight = 16.sp
                                    )
                                }
                            }
                        }

                        Box {
                            var showMenu by remember { mutableStateOf(false) }
                            val unreadNotifCount = InAppNotificationStore.notifications.count { !it.isRead }

                            IconButton(
                                onClick = { showMenu = true },
                                modifier = Modifier.size(48.dp)
                            ) {
                                Icon(
                                    Icons.Default.MoreVert,
                                    null,
                                    tint = CyberpunkTheme.PrimaryPurple,
                                    modifier = Modifier.size(28.dp)
                                )
                            }

                            if (showMenu) {
                                Popup(
                                    alignment = Alignment.TopEnd,
                                    offset = IntOffset(0, 52),
                                    onDismissRequest = { showMenu = false }
                                ) {
                                    Surface(
                                        shape = RoundedCornerShape(10.dp),
                                        color = Color(0xFF1A1A2E),
                                        shadowElevation = 8.dp,
                                        border = BorderStroke(1.dp, CyberpunkTheme.CyberCyan.copy(alpha = 0.3f))
                                    ) {
                                        Column(modifier = Modifier.width(190.dp)) {
                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .clickable { showMenu = false; showNotificationCenter = !showNotificationCenter }
                                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Icon(Icons.Default.Notifications, null, tint = Color(0xFF00FFFF), modifier = Modifier.size(20.dp))
                                                Text(stringResource(R.string.home_notifications), color = Color.White, fontWeight = FontWeight.Medium, fontSize = 14.sp, modifier = Modifier.weight(1f))
                                                if (unreadNotifCount > 0) {
                                                    Surface(shape = CircleShape, color = Color(0xFFFF00FF)) {
                                                        Text(if (unreadNotifCount > 9) "9+" else unreadNotifCount.toString(), modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp), fontSize = 9.sp, color = Color.White, fontWeight = FontWeight.Bold)
                                                    }
                                                }
                                            }
                                            HorizontalDivider(color = CyberpunkTheme.CyberCyan.copy(alpha = 0.2f), thickness = 0.5.dp)
                                            val friendIconTint = if (pendingFriendRequestCount > 0) CyberpunkTheme.CyberCyan else CyberpunkTheme.PrimaryPurple
                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .clickable { showMenu = false; if (pendingFriendRequestCount > 0) onNavigateToFriendRequests() else onNavigateToSearchFriends() }
                                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Icon(Icons.Default.PersonAdd, null, tint = friendIconTint, modifier = Modifier.size(20.dp))
                                                Text(stringResource(R.string.home_find_friends), color = Color.White, fontWeight = FontWeight.Medium, fontSize = 14.sp, modifier = Modifier.weight(1f))
                                                if (pendingFriendRequestCount > 0) {
                                                    Surface(shape = CircleShape, color = Color(0xFFFF00FF)) {
                                                        Text(pendingFriendRequestCount.toString(), modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp), fontSize = 9.sp, color = Color.White, fontWeight = FontWeight.Bold)
                                                    }
                                                }
                                            }
                                            HorizontalDivider(color = CyberpunkTheme.CyberCyan.copy(alpha = 0.2f), thickness = 0.5.dp)
                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .clickable { showMenu = false; GroupRefreshManager.triggerRefresh() }
                                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Icon(Icons.Default.Refresh, null, tint = if (isLoadingGroups) Color(0xFF00FFFF) else CyberpunkTheme.PrimaryPurple, modifier = Modifier.size(20.dp))
                                                Text(stringResource(R.string.home_refresh_groups), color = Color.White, fontWeight = FontWeight.Medium, fontSize = 14.sp)
                                            }
                                            HorizontalDivider(color = CyberpunkTheme.CyberCyan.copy(alpha = 0.2f), thickness = 0.5.dp)
                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .clickable { showMenu = false; onNavigateToJoinGroup() }
                                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Icon(Icons.Default.GroupAdd, null, tint = CyberpunkTheme.PrimaryPurple, modifier = Modifier.size(20.dp))
                                                Text(stringResource(R.string.home_join_group), color = Color.White, fontWeight = FontWeight.Medium, fontSize = 14.sp)
                                            }
                                            HorizontalDivider(color = CyberpunkTheme.CyberCyan.copy(alpha = 0.2f), thickness = 0.5.dp)
                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .clickable { showMenu = false; onNavigateToSettings() }
                                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Icon(Icons.Default.Settings, null, tint = CyberpunkTheme.PrimaryPurple, modifier = Modifier.size(20.dp))
                                                Text(stringResource(R.string.home_settings), color = Color.White, fontWeight = FontWeight.Medium, fontSize = 14.sp)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        color = CyberpunkTheme.Black,
                        shape = RoundedCornerShape(bottomStart = 16.dp, bottomEnd = 16.dp)
                    )
                    .border(
                        width = 0.5.dp,
                        color = CyberpunkTheme.PrimaryPurple.copy(alpha = 0.15f),
                        shape = RoundedCornerShape(bottomStart = 16.dp, bottomEnd = 16.dp)
                    ),
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Color.Transparent,
                    titleContentColor = CyberpunkTheme.White
                )
            )

            SearchBar(
                query = searchQuery,
                onQueryChange = { searchQuery = it },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp)
            )

            if (isServerDown) {
                ServerOfflineBanner()
            }

            AnimatedVisibility(
                visible = showNotificationCenter,
                enter = slideInVertically() + fadeIn(),
                exit = slideOutVertically() + fadeOut()
            ) {
                NotificationCenter(
                    pendingFriendRequestCount = pendingFriendRequestCount,
                    apiService = apiService,
                    prefs = prefs,
                    onDismiss = { showNotificationCenter = false },
                    onNavigateToChat = onNavigateToChat
                )
            }

            // Keep showing the cached group list even if a health check went
            // stale; the banner still warns about the connection, but hiding
            // groups until a manual refresh makes the app look broken.
            val filteredGroups = userGroups.filter {
                it.name.contains(searchQuery, ignoreCase = true) ||
                it.description.contains(searchQuery, ignoreCase = true)
            }

            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 16.dp)
            ) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                ) {
                    if (filteredChats.isEmpty() && filteredGroups.isEmpty()) {
                        EmptyChatList(searchQuery = searchQuery)
                    } else {
                        LazyColumn(
                            state = homeListState,
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(bottom = 16.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            contentPadding = PaddingValues(vertical = 8.dp)
                        ) {
                            if (pendingFriendRequestCount > 0) {
                                item {
                                    StaggeredItem(index = 0) {
                                        FriendRequestBanner(
                                            count = pendingFriendRequestCount,
                                            onClick = onNavigateToFriendRequests
                                        )
                                    }
                                }
                            }

                            if (filteredGroups.isNotEmpty()) {
                                item {
                                    Text(
                                        text = stringResource(R.string.home_groups).uppercase(java.util.Locale.getDefault()),
                                        color = CyberpunkTheme.PrimaryPurple,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Bold,
                                        letterSpacing = 1.5.sp,
                                        modifier = Modifier.padding(vertical = 4.dp)
                                    )
                                }
                                itemsIndexed(
                                    items = filteredGroups,
                                    key = { _, group -> group.groupId }
                                ) { index, group ->
                                    StaggeredItem(index = index) {
                                        GroupListItem(
                                            group = group,
                                            isMuted = !prefs.isNotifyGroupUpdatesEnabled() || prefs.isGroupMuted(group.groupId),
                                            unreadCount = groupUnreadCounts[group.groupId] ?: 0,
                                            onClick = {
                                                groupUnreadCounts = groupUnreadCounts - group.groupId
                                                onNavigateToChat("group:${group.groupId}")
                                            }
                                        )
                                    }
                                }
                                item {
                                    Spacer(modifier = Modifier.height(8.dp))
                                    Divider(color = CyberpunkTheme.PrimaryPurple.copy(alpha = 0.2f))
                                    Spacer(modifier = Modifier.height(4.dp))
                                    Text(
                                        text = stringResource(R.string.home_direct_messages).uppercase(java.util.Locale.getDefault()),
                                        color = CyberpunkTheme.CyberCyan,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Bold,
                                        letterSpacing = 1.5.sp,
                                        modifier = Modifier.padding(vertical = 4.dp)
                                    )
                                }
                            }

                            itemsIndexed(
                                items = filteredChats,
                                key = { _, chat -> chat.id }
                            ) { index, chat ->
                                StaggeredItem(index = index) {
                                    ChatListItem(
                                        chat = chat,
                                        isSelected = selectedChat == chat.id,
                                        onClick = {
                                            selectedChat = chat.id
                                            onNavigateToChat(chat.id)
                                        }
                                    )
                                }
                            }
                        }
                    }
                }

                LaunchedEffect(mascotShowMessage) {
                    if (mascotShowMessage) {
                        MascotBannerSessionState.shownThisSession = true
                        prefs.saveLong(
                            MascotBannerSessionState.PREF_LAST_SHOWN_AT,
                            System.currentTimeMillis()
                        )
                    }
                }
                MascotSidebar(
                    mascotShowMessage = mascotShowMessage,
                    unreadCount = filteredChats.count { it.isOnline }.toString(),
                    onDismiss = { mascotShowMessage = false }
                )
            }
        }
    }

    var showCreateDialog by remember { mutableStateOf(false) }

    Box(modifier = Modifier.fillMaxSize()) {
        FloatingActionButton(
            onClick = {
                if (isServerDown) {
                    android.widget.Toast.makeText(
                        context,
                        context.getString(R.string.home_groups_unavailable_offline),
                        android.widget.Toast.LENGTH_SHORT
                    ).show()
                } else {
                    showCreateDialog = true
                }
            },
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(24.dp),
            containerColor = CyberpunkTheme.PrimaryPurple
        ) {
            Icon(Icons.Default.Add, contentDescription = stringResource(R.string.home_new_group_room), tint = Color.White)
        }

        if (showCreateDialog) {
            AlertDialog(
                onDismissRequest = { showCreateDialog = false },
                title = { Text(stringResource(R.string.home_create_new), color = CyberpunkTheme.White, fontWeight = FontWeight.Bold) },
                text = {
                    Column {
                        Text(stringResource(R.string.home_what_would_you_like_to_create), color = CyberpunkTheme.LightGray)
                        Spacer(Modifier.height(16.dp))
                        Button(
                            onClick = {
                                showCreateDialog = false
                                android.util.Log.d("FREETIME_HOME", " Navigate to Create Group")
                                onNavigateToCreateGroup()
                            },
                            modifier = Modifier.fillMaxWidth(),
                            colors = androidx.compose.material3.ButtonDefaults.buttonColors(
                                containerColor = CyberpunkTheme.PrimaryPurple
                            )
                        ) {
                            Icon(Icons.Default.Group, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.home_new_group), color = Color.White)
                        }
                        Spacer(Modifier.height(8.dp))
                        Button(
                            onClick = { },
                            modifier = Modifier.fillMaxWidth(),
                            enabled = false,
                            colors = androidx.compose.material3.ButtonDefaults.buttonColors(
                                disabledContainerColor = CyberpunkTheme.DarkGray.copy(alpha = 0.5f),
                                disabledContentColor = CyberpunkTheme.GhostGray
                            )
                        ) {
                            Icon(Icons.Default.Campaign, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.home_new_room_coming_soon))
                        }
                    }
                },
                confirmButton = {},
                dismissButton = {
                    TextButton(onClick = { showCreateDialog = false }) {
                        Text(stringResource(R.string.home_cancel), color = CyberpunkTheme.PrimaryPurple)
                    }
                },
                containerColor = Color(0xFF1A1A2E)
            )
        }

        if (showGithubUpdateDialog && githubRelease != null) {
            val release = githubRelease!!
            AlertDialog(
                onDismissRequest = { showGithubUpdateDialog = false },
                title = {
                    Text(stringResource(R.string.home_update_available), color = CyberpunkTheme.White, fontWeight = FontWeight.Bold)
                },
                text = {
                    Column {
                        Text(
                            stringResource(R.string.home_using_outdated_format, com.freetime.app.utils.VersionCheckUtil.getDisplayVersion()),
                            color = CyberpunkTheme.LightGray
                        )
                        Spacer(Modifier.height(8.dp))
                        Text(
                            stringResource(R.string.home_latest_version_format, release.version),
                            color = CyberpunkTheme.LightGray
                        )
                        val notes = release.releaseNotes.trim()
                        if (notes.isNotEmpty()) {
                            Spacer(Modifier.height(12.dp))
                            Text(
                                notes,
                                color = CyberpunkTheme.GhostGray,
                                fontSize = 13.sp,
                                maxLines = 8,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = {
                        showGithubUpdateDialog = false
                        val apkUrl = release.apkUrl
                        if (apkUrl.isNullOrBlank()) {
                            // No APK attached to the release: open the release page.
                            try {
                                if (release.releasePageUrl.isNotBlank()) {
                                    context.startActivity(
                                        Intent(Intent.ACTION_VIEW, Uri.parse(release.releasePageUrl))
                                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                    )
                                }
                            } catch (_: Exception) {
                            }
                        } else {
                            githubDownloading = true
                            val id = com.freetime.app.services.AppUpdateManager.downloadApkFromUrl(
                                context,
                                apkUrl,
                                release.version
                            ) { downloadId ->
                                githubDownloading = false
                                if (downloadId != -1L) {
                                    com.freetime.app.services.AppUpdateManager.installApk(context, downloadId)
                                }
                            }
                            if (id == -1L) {
                                githubDownloading = false
                            }
                        }
                    }) {
                        Text(
                            if (githubDownloading) stringResource(R.string.home_downloading) else stringResource(R.string.home_install_now),
                            color = Color(0xFF00FFFF),
                            fontWeight = FontWeight.Bold
                        )
                    }
                },
                dismissButton = {
                    TextButton(onClick = { showGithubUpdateDialog = false }) {
                        Text(stringResource(R.string.home_later), color = CyberpunkTheme.GhostGray)
                    }
                },
                containerColor = Color(0xFF1A1A2E)
            )
        }
    }
}

@Composable
fun SearchBar(
    query: String,
    onQueryChange: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    TextField(
        value = query,
        onValueChange = onQueryChange,
        modifier = modifier
            .height(52.dp)
            .background(
                color = Color(0xFF1A1A2E),
                shape = RoundedCornerShape(12.dp)
            )
            .border(
                width = 1.5.dp,
                color = CyberpunkTheme.PrimaryPurple.copy(alpha = 0.3f),
                shape = RoundedCornerShape(12.dp)
            ),
        placeholder = {
            Text(
                stringResource(R.string.home_search_conversations),
                color = CyberpunkTheme.GhostGray,
                fontSize = 13.sp,
                maxLines = 1
            )
        },
        leadingIcon = {
            Icon(
                Icons.Default.Search,
                null,
                tint = CyberpunkTheme.PrimaryPurple,
                modifier = Modifier.size(18.dp)
            )
        },
        trailingIcon = if (query.isNotEmpty()) {
            {
                IconButton(
                    onClick = { onQueryChange("") },
                    modifier = Modifier.size(20.dp)
                ) {
                    Icon(
                        Icons.Default.Close,
                        null,
                        tint = CyberpunkTheme.DarkGray,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
        } else null,
        colors = TextFieldDefaults.colors(
            focusedTextColor = CyberpunkTheme.White,
            unfocusedTextColor = CyberpunkTheme.White,
            focusedContainerColor = Color.Transparent,
            unfocusedContainerColor = Color.Transparent,
            cursorColor = CyberpunkTheme.CyberCyan,
            focusedIndicatorColor = Color.Transparent,
            unfocusedIndicatorColor = Color.Transparent
        ),
        textStyle = MaterialTheme.typography.bodyMedium.copy(
            fontSize = 13.sp,
            lineHeight = 16.sp
        ),
        singleLine = true,
        maxLines = 1
    )
}

@Composable
fun NotificationCenter(
    pendingFriendRequestCount: Int,
    apiService: FreeTimeApiService,
    prefs: SharedPreferencesHelper,
    onDismiss: () -> Unit,
    onNavigateToChat: (String) -> Unit
) {
    var pendingRequests by remember { mutableStateOf(listOf<FriendRequest>()) }
    var pendingGroupInvites by remember { mutableStateOf(listOf<FreeTimeApiService.GroupInvitation>()) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val inAppNotifications = InAppNotificationStore.notifications

    LaunchedEffect(Unit) {
        scope.launch {
            val result = apiService.getPendingRequests()
            result.onSuccess { requests ->
                pendingRequests = requests
            }
        }
        scope.launch {
            val result = apiService.getPendingGroupInvitations()
            result.onSuccess { invites ->
                pendingGroupInvites = invites
                for (invite in invites) {
                    if (inAppNotifications.none { it.type == "groupInvite" && it.inviteId == invite.inviteId }) {
                        InAppNotificationStore.addNotification(
                            InAppNotification(
                                type = "groupInvite",
                                title = invite.groupName,
                                description = context.getString(R.string.home_inviter_invited_you_format, invite.inviterDisplayName.ifEmpty { invite.inviterUsername }),
                                senderId = invite.groupId,
                                inviteId = invite.inviteId
                            )
                        )
                    }
                }
            }
        }
        InAppNotificationStore.markAllRead()
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = 400.dp)
            .padding(16.dp)
            .clip(RoundedCornerShape(12.dp))
            .border(1.dp, CyberpunkTheme.PrimaryPurple.copy(alpha = 0.3f), RoundedCornerShape(12.dp)),
        color = Color(0xFF0D0D1A),
        contentColor = CyberpunkTheme.White
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    stringResource(R.string.home_notifications),
                    fontWeight = FontWeight.Bold,
                    fontSize = 16.sp,
                    color = CyberpunkTheme.White
                )
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (inAppNotifications.isNotEmpty()) {
                        IconButton(onClick = { InAppNotificationStore.clearAll() }, modifier = Modifier.size(24.dp)) {
                            Icon(Icons.Default.DeleteSweep, null, tint = CyberpunkTheme.LightGray)
                        }
                    }
                    IconButton(onClick = onDismiss, modifier = Modifier.size(24.dp)) {
                        Icon(Icons.Default.Close, null, tint = CyberpunkTheme.LightGray)
                    }
                }
            }

            Divider(color = CyberpunkTheme.DarkGray.copy(alpha = 0.5f), thickness = 0.5.dp)

            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 350.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(8.dp)
            ) {
                if (pendingRequests.isNotEmpty()) {
                    item {
                        Text(
                            stringResource(R.string.home_friend_requests_count_format, pendingRequests.size),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color(0xFF00FFFF),
                            modifier = Modifier.padding(vertical = 4.dp)
                        )
                    }

                    items(pendingRequests.size, key = { pendingRequests[it].senderId }) { index ->
                        val request = pendingRequests[index]
                        FriendRequestActionCard(
                            username = request.senderUsername,
                            time = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.getDefault()).format(java.util.Date(request.createdAt)),
                            onAccept = {
                                scope.launch {
                                    apiService.acceptFriendRequest(request.senderId).onSuccess {
                                        pendingRequests = pendingRequests.filter { r -> r.senderId != request.senderId }
                                    }
                                }
                            },
                            onDecline = {
                                scope.launch {
                                    apiService.declineFriendRequest(request.senderId).onSuccess {
                                        pendingRequests = pendingRequests.filter { r -> r.senderId != request.senderId }
                                    }
                                }
                            }
                        )
                    }
                }

                if (inAppNotifications.isNotEmpty()) {
                    item {
                        Text(
                            stringResource(R.string.home_recent_activity_count_format, inAppNotifications.size),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            color = CyberpunkTheme.PrimaryPurple,
                            modifier = Modifier.padding(vertical = 4.dp)
                        )
                    }

                    items(inAppNotifications.size, key = { inAppNotifications[it].id }) { index ->
                        val notif = inAppNotifications[index]
                        val timeAgo = getTimeAgo(notif.time)

                        when (notif.type) {
                            "friendRequest" -> {
                                if (notif.senderId.isNotEmpty()) {
                                    FriendRequestActionCard(
                                        username = notif.title,
                                        time = timeAgo,
                                        onAccept = {
                                            scope.launch {
                                                apiService.acceptFriendRequest(notif.senderId).onSuccess {
                                                    InAppNotificationStore.removeById(notif.id)
                                                }
                                            }
                                        },
                                        onDecline = {
                                            scope.launch {
                                                apiService.declineFriendRequest(notif.senderId).onSuccess {
                                                    InAppNotificationStore.removeById(notif.id)
                                                }
                                            }
                                        }
                                    )
                                } else {
                                    NotificationItem(
                                        icon = Icons.Default.PersonAdd,
                                        title = notif.title,
                                        description = notif.description,
                                        time = timeAgo,
                                        color = Color(0xFF00FFFF),
                                        badge = stringResource(R.string.home_friend_request_badge)
                                    )
                                }
                            }

                            "message", "roomMessage", "channelMessage" -> {
                                val isMuted = remember(notif.senderId) {
                                    mutableStateOf(prefs.isUserMuted(notif.senderId))
                                }
                                Column {
                                    NotificationItem(
                                        icon = Icons.Default.Chat,
                                        title = notif.title,
                                        description = notif.description,
                                        time = timeAgo,
                                        color = Color(0xFF00FF00),
                                        badge = if (notif.type == "roomMessage" || notif.type == "channelMessage") stringResource(R.string.home_room) else stringResource(R.string.home_message)
                                    )
                                    if (notif.senderId.isNotEmpty()) {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(end = 4.dp),
                                            horizontalArrangement = Arrangement.End
                                        ) {
                                            val muteColor = if (isMuted.value) Color(0xFFFF4444) else CyberpunkTheme.LightGray
                                            TextButton(
                                                onClick = {
                                                    if (isMuted.value) prefs.unmuteUser(notif.senderId)
                                                    else prefs.muteUser(notif.senderId)
                                                    isMuted.value = !isMuted.value
                                                },
                                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                                                modifier = Modifier.height(24.dp)
                                            ) {
                                                Icon(
                                                    imageVector = if (isMuted.value) Icons.Default.VolumeOff else Icons.Default.VolumeUp,
                                                    contentDescription = if (isMuted.value) stringResource(R.string.home_unmute) else stringResource(R.string.home_mute),
                                                    tint = muteColor,
                                                    modifier = Modifier.size(12.dp)
                                                )
                                                Spacer(modifier = Modifier.width(3.dp))
                                                Text(
                                                    if (isMuted.value) stringResource(R.string.home_unmute) else stringResource(R.string.home_mute),
                                                    fontSize = 10.sp,
                                                    color = muteColor
                                                )
                                            }
                                        }
                                    }
                                }
                            }

                            "groupMessage" -> {
                                val targetGroupId = notif.chatId.ifEmpty { notif.senderId }
                                val isMuted = targetGroupId.isNotEmpty() && prefs.isGroupMuted(targetGroupId)
                                Column {
                                    Surface(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable {
                                                if (targetGroupId.isNotEmpty()) {
                                                    onNavigateToChat("group:$targetGroupId")
                                                    onDismiss()
                                                }
                                            },
                                        color = Color.Transparent
                                    ) {
                                        NotificationItem(
                                            icon = Icons.Default.Group,
                                            title = notif.title,
                                            description = notif.description,
                                            time = timeAgo,
                                            color = CyberpunkTheme.CyberCyan,
                                            badge = stringResource(R.string.home_group)
                                        )
                                    }
                                    if (isMuted) {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(end = 4.dp),
                                            horizontalArrangement = Arrangement.End,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.VolumeOff,
                                                contentDescription = stringResource(R.string.home_muted),
                                                tint = Color(0xFFFF4444),
                                                modifier = Modifier.size(12.dp)
                                            )
                                            Spacer(modifier = Modifier.width(3.dp))
                                            Text(
                                                stringResource(R.string.home_muted),
                                                fontSize = 10.sp,
                                                color = Color(0xFFFF4444)
                                            )
                                        }
                                    }
                                }
                            }

                            "groupInvite" -> {
                                if (notif.inviteId.isNotEmpty()) {
                                    GroupInviteActionCard(
                                        groupName = notif.title,
                                        description = notif.description,
                                        time = timeAgo,
                                        onJoin = {
                                            scope.launch {
                                                apiService.acceptGroupInvitation(notif.inviteId).onSuccess {
                                                    InAppNotificationStore.removeById(notif.id)
                                                }
                                            }
                                        },
                                        onDecline = {
                                            scope.launch {
                                                apiService.declineGroupInvitation(notif.inviteId).onSuccess {
                                                    InAppNotificationStore.removeById(notif.id)
                                                }
                                            }
                                        }
                                    )
                                } else {
                                    NotificationItem(
                                        icon = Icons.Default.Group,
                                        title = notif.title,
                                        description = notif.description,
                                        time = timeAgo,
                                        color = Color(0xFFFFAA00),
                                        badge = stringResource(R.string.home_group_invite)
                                    )
                                }
                            }

                            else -> {
                                val (icon, color, badge) = when (notif.type) {
                                    "friendAccepted" -> Triple(Icons.Default.CheckCircle, Color(0xFF00FF00), stringResource(R.string.home_accepted))
                                    "groupVote", "group_vote", "group_invite" -> Triple(Icons.Default.Group, Color(0xFFFFAA00), stringResource(R.string.home_group))
                                    "mediaDownloadRequest", "media_req" -> Triple(Icons.Default.Download, Color(0xFFFFAA00), stringResource(R.string.home_download_req))
                                    "mediaApproved" -> Triple(Icons.Default.CheckCircle, Color(0xFF00FF00), stringResource(R.string.home_approved))
                                    "mediaDenied" -> Triple(Icons.Default.Block, Color(0xFFFF4444), stringResource(R.string.home_denied))
                                    else -> Triple(Icons.Default.Notifications, CyberpunkTheme.PrimaryPurple, stringResource(R.string.home_notification))
                                }

                                Surface(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            if (notif.senderId.isNotEmpty()) {
                                                onNavigateToChat(notif.senderId)
                                                onDismiss()
                                            }
                                        },
                                    color = Color.Transparent
                                ) {
                                    NotificationItem(
                                        icon = icon,
                                        title = notif.title,
                                        description = notif.description,
                                        time = timeAgo,
                                        color = color,
                                        badge = badge
                                    )
                                }
                            }
                        }
                    }
                }

                if (pendingRequests.isEmpty() && inAppNotifications.isEmpty()) {
                    item {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(32.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Center
                            ) {
                                Icon(
                                    Icons.Default.Notifications,
                                    null,
                                    tint = CyberpunkTheme.DarkGray,
                                    modifier = Modifier.size(32.dp)
                                )
                                Spacer(modifier = Modifier.height(8.dp))
                                Text(
                                    stringResource(R.string.home_no_new_notifications),
                                    color = CyberpunkTheme.LightGray,
                                    fontSize = 12.sp
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun getTimeAgo(timestamp: Long): String {
    val diff = System.currentTimeMillis() - timestamp
    return when {
        diff < 60_000 -> "Just now"
        diff < 3_600_000 -> "${diff / 60_000}m ago"
        diff < 86_400_000 -> "${diff / 3_600_000}h ago"
        else -> "${diff / 86_400_000}d ago"
    }
}

@Composable
fun NotificationItem(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    description: String,
    time: String,
    color: Color,
    badge: String
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .border(1.dp, color.copy(alpha = 0.3f), RoundedCornerShape(8.dp)),
        color = color.copy(alpha = 0.1f)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                icon,
                null,
                tint = color,
                modifier = Modifier.size(24.dp)
            )
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
            ) {
                Text(
                    title,
                    fontWeight = FontWeight.Bold,
                    fontSize = 12.sp,
                    color = CyberpunkTheme.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    description,
                    fontSize = 11.sp,
                    color = CyberpunkTheme.LightGray,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Column(
                horizontalAlignment = Alignment.End,
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Surface(
                    modifier = Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .background(color.copy(alpha = 0.2f)),
                    color = Color.Transparent
                ) {
                    Text(
                        badge,
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Bold,
                        color = color,
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp)
                    )
                }
                Text(
                    time,
                    fontSize = 9.sp,
                    color = CyberpunkTheme.DarkGray
                )
            }
        }
    }
}

@Composable
fun FriendRequestActionCard(
    username: String,
    time: String,
    onAccept: () -> Unit,
    onDecline: () -> Unit
) {
    var isActing by remember { mutableStateOf(false) }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .border(1.dp, Color(0xFF00FFFF).copy(alpha = 0.35f), RoundedCornerShape(8.dp)),
        color = Color(0xFF00FFFF).copy(alpha = 0.07f)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    Icons.Default.PersonAdd, null,
                    tint = Color(0xFF00FFFF),
                    modifier = Modifier.size(22.dp)
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        username,
                        fontWeight = FontWeight.Bold, fontSize = 12.sp,
                        color = CyberpunkTheme.White,
                        maxLines = 1, overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        stringResource(R.string.home_sent_you_a_friend_request),
                        fontSize = 11.sp, color = CyberpunkTheme.LightGray
                    )
                }
                Text(
                    time,
                    fontSize = 9.sp, color = CyberpunkTheme.DarkGray
                )
            }

            Spacer(modifier = Modifier.height(8.dp))

            if (isActing) {
                Box(
                    modifier = Modifier.fillMaxWidth(),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(20.dp),
                        color = Color(0xFF00FFFF), strokeWidth = 2.dp
                    )
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)
                ) {
                    OutlinedButton(
                        onClick = { isActing = true; onDecline() },
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp),
                        modifier = Modifier.height(28.dp),
                        border = BorderStroke(1.dp, Color(0xFFFF4444).copy(alpha = 0.6f)),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = Color(0xFFFF4444))
                    ) {
                        Text(stringResource(R.string.home_decline_upper), fontSize = 10.sp, fontWeight = FontWeight.Bold)
                    }
                    Button(
                        onClick = { isActing = true; onAccept() },
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp),
                        modifier = Modifier.height(28.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Color(0xFF00FFFF).copy(alpha = 0.25f),
                            contentColor = Color(0xFF00FFFF)
                        )
                    ) {
                        Text(stringResource(R.string.home_accept_upper), fontSize = 10.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

@Composable
fun GroupInviteActionCard(
    groupName: String,
    description: String,
    time: String,
    onJoin: () -> Unit,
    onDecline: () -> Unit
) {
    var isActing by remember { mutableStateOf(false) }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .border(1.dp, Color(0xFFFFAA00).copy(alpha = 0.35f), RoundedCornerShape(8.dp)),
        color = Color(0xFFFFAA00).copy(alpha = 0.07f)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    Icons.Default.Group, null,
                    tint = Color(0xFFFFAA00),
                    modifier = Modifier.size(22.dp)
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        groupName,
                        fontWeight = FontWeight.Bold, fontSize = 12.sp,
                        color = CyberpunkTheme.White,
                        maxLines = 1, overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        description,
                        fontSize = 11.sp, color = CyberpunkTheme.LightGray,
                        maxLines = 1, overflow = TextOverflow.Ellipsis
                    )
                }
                Text(
                    time,
                    fontSize = 9.sp, color = CyberpunkTheme.DarkGray
                )
            }

            Spacer(modifier = Modifier.height(8.dp))

            if (isActing) {
                Box(
                    modifier = Modifier.fillMaxWidth(),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(20.dp),
                        color = Color(0xFFFFAA00), strokeWidth = 2.dp
                    )
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)
                ) {
                    OutlinedButton(
                        onClick = { isActing = true; onDecline() },
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp),
                        modifier = Modifier.height(28.dp),
                        border = BorderStroke(1.dp, Color(0xFFFF4444).copy(alpha = 0.6f)),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = Color(0xFFFF4444))
                    ) {
                        Text(stringResource(R.string.home_decline_upper), fontSize = 10.sp, fontWeight = FontWeight.Bold)
                    }
                    Button(
                        onClick = { isActing = true; onJoin() },
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp),
                        modifier = Modifier.height(28.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Color(0xFFFFAA00).copy(alpha = 0.25f),
                            contentColor = Color(0xFFFFAA00)
                        )
                    ) {
                        Text(stringResource(R.string.home_join_upper), fontSize = 10.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

fun getUsernameColor(
    tags: List<String> = emptyList(),
    isAdmin: Boolean = false,
    isModerator: Boolean = false,
    role: String = ""
): Color {
    if (tags.isEmpty() && !isAdmin && !isModerator && role.isBlank()) {
        return CyberpunkTheme.White
    }

    return when {
        tags.contains("OWNER") -> Color(0xFFFF00FF)
        tags.contains("VIP") -> Color(0xFFFFFF00)
        tags.contains("BETA TESTER") -> Color(0xFF00FFFF)
        isAdmin || role.equals("admin", ignoreCase = true) -> Color(0xFFFF0000)
        isModerator || role.equals("moderator", ignoreCase = true) -> Color(0xFFFF8C00)
        else -> CyberpunkTheme.White
    }
}

@Composable
fun ChatListItem(
    chat: ChatItem,
    isSelected: Boolean,
    onClick: () -> Unit
) {
    val scale by animateFloatAsState(
        targetValue = if (isSelected) 1.02f else 1f,
        animationSpec = spring(stiffness = 300f)
    )

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .scale(scale)
            .clip(RoundedCornerShape(14.dp))
            .background(
                if (isSelected) {
                    Brush.horizontalGradient(
                        colors = listOf(
                            CyberpunkTheme.PrimaryPurple.copy(alpha = 0.3f),
                            CyberpunkTheme.CyberCyan.copy(alpha = 0.2f)
                        )
                    )
                } else {
                    Brush.horizontalGradient(
                        colors = listOf(
                            Color(0xFF1A1A2E),
                            Color(0xFF0F0F1E)
                        )
                    )
                }
            )
            .border(
                width = if (isSelected) 2.dp else 1.5.dp,
                color = if (isSelected)
                    CyberpunkTheme.CyberCyan
                else
                    CyberpunkTheme.PrimaryPurple.copy(alpha = 0.2f),
                shape = RoundedCornerShape(14.dp)
            )
            .clickable(onClick = onClick)
            .padding(12.dp),
        colors = CardDefaults.cardColors(containerColor = Color.Transparent),
        shape = RoundedCornerShape(14.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(8.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(modifier = Modifier.size(56.dp)) {
                if (chat.id == com.freetime.app.api.ANNOUNCEMENT_USER_ID) {
                    Image(
                        painter = painterResource(id = com.freetime.app.R.drawable.saying),
                        contentDescription = stringResource(R.string.home_announcement_mascot),
                        modifier = Modifier
                            .size(56.dp)
                            .clip(CircleShape)
                            .border(2.dp, Color(0xFFFFAA00), CircleShape),
                        contentScale = ContentScale.Crop
                    )
                } else if (!chat.avatarUrl.isNullOrEmpty()) {
                    AsyncImage(
                        model = ImageRequest.Builder(LocalContext.current)
                            .data(chat.avatarUrl)
                            .crossfade(true)
                            .build(),
                        contentDescription = stringResource(R.string.home_user_avatar_format, chat.name),
                        modifier = Modifier
                            .size(56.dp)
                            .clip(CircleShape)
                            .border(2.dp, chat.avatarColor, CircleShape),
                        contentScale = ContentScale.Crop
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .size(56.dp)
                            .background(
                                color = chat.avatarColor.copy(alpha = 0.3f),
                                shape = CircleShape
                            )
                            .border(
                                width = 2.dp,
                                color = chat.avatarColor,
                                shape = CircleShape
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            (chat.name.firstOrNull() ?: '?').toString().uppercase(),
                            color = chat.avatarColor,
                            fontWeight = FontWeight.Bold,
                            fontSize = 20.sp
                        )
                    }
                }

                Box(
                    modifier = Modifier
                        .size(18.dp)
                        .background(
                            color = if (chat.isOnline) Color(0xFF00FF00) else Color(0xFF888888),
                            shape = CircleShape
                        )
                        .border(
                            width = 3.dp,
                            color = CyberpunkTheme.Black,
                            shape = CircleShape
                        )
                        .align(Alignment.BottomEnd)
                        .offset(x = (-3.dp), y = (-3.dp))
                )
            }

            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight(),
                verticalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            modifier = Modifier.weight(1f),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                chat.name,
                                color = getUsernameColor(chat.tags, chat.isAdmin, chat.isModerator, chat.role),
                                fontWeight = FontWeight.Bold,
                                fontSize = 15.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            if (com.freetime.app.data.local.SharedPreferencesHelper(LocalContext.current).isUserMuted(chat.id)) {
                                Icon(
                                    Icons.Default.VolumeOff,
                                    contentDescription = stringResource(R.string.home_muted),
                                    tint = Color(0xFFFF6B6B).copy(alpha = 0.7f),
                                    modifier = Modifier.size(12.dp)
                                )
                            }
                        }

                        Text(
                            chat.timestamp,
                            color = if (chat.isOnline) Color(0xFF00FF88) else CyberpunkTheme.LightGray,
                            fontSize = 11.sp
                        )
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 4.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            if (chat.isTyping) {
                                TypingIndicator()
                            } else {
                                Text(
                                    chat.lastMessage,
                                    color = if (chat.isUnread) CyberpunkTheme.White else CyberpunkTheme.LightGray,
                                    fontSize = 13.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    fontWeight = if (chat.isUnread) FontWeight.Bold else FontWeight.Normal
                                )
                            }
                        }
                    }

                    if (chat.tags.isNotEmpty()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 6.dp)
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            chat.tags.take(3).forEach { tag ->
                                Surface(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(CyberpunkTheme.PrimaryPurple.copy(alpha = 0.15f))
                                        .border(
                                            width = 0.5.dp,
                                            color = CyberpunkTheme.PrimaryPurple.copy(alpha = 0.4f),
                                            shape = RoundedCornerShape(6.dp)
                                        )
                                        .padding(horizontal = 6.dp, vertical = 2.dp),
                                    color = Color.Transparent
                                ) {
                                    Text(
                                        text = "#$tag",
                                        color = CyberpunkTheme.CyberCyan,
                                        fontSize = 9.sp,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                            }
                            if (chat.tags.size > 3) {
                                Surface(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(CyberpunkTheme.PrimaryPurple.copy(alpha = 0.1f))
                                        .padding(horizontal = 6.dp, vertical = 2.dp),
                                    color = Color.Transparent
                                ) {
                                    Text(
                                        text = "+${chat.tags.size - 3}",
                                        color = CyberpunkTheme.LightGray,
                                        fontSize = 9.sp,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                            }
                        }
                    }
                }

                if (chat.unreadCount > 0) {
                    val infiniteTransition = rememberInfiniteTransition(label = "badge_pulse")
                    val badgeScale by infiniteTransition.animateFloat(
                        initialValue = 1f,
                        targetValue = 1.15f,
                        animationSpec = infiniteRepeatable(
                            animation = tween(800, easing = androidx.compose.animation.core.FastOutSlowInEasing),
                            repeatMode = RepeatMode.Reverse
                        ),
                        label = "badge_scale"
                    )
                    Badge(
                        modifier = Modifier
                            .size(24.dp)
                            .graphicsLayer {
                                scaleX = badgeScale
                                scaleY = badgeScale
                            },
                        containerColor = CyberpunkTheme.PrimaryPurple,
                        contentColor = CyberpunkTheme.Black
                    ) {
                        Text(
                            if (chat.unreadCount > 999) "999+" else chat.unreadCount.toString(),
                            fontSize = if (chat.unreadCount > 99) 8.sp else 10.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun TypingIndicator() {
    Row(
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        for (i in 0..2) {
            val scale by animateFloatAsState(
                targetValue = if (i % 2 == 0) 1f else 0.6f,
                animationSpec = infiniteRepeatable(
                    animation = tween(400),
                    repeatMode = RepeatMode.Reverse
                )
            )

            Box(
                modifier = Modifier
                    .size(6.dp)
                    .scale(scale)
                    .background(
                        color = CyberpunkTheme.CyberCyan,
                        shape = CircleShape
                    )
            )
        }
    }
}

@Composable
fun MascotSidebar(
    mascotShowMessage: Boolean,
    unreadCount: String,
    onDismiss: () -> Unit
) {
    val scope = rememberCoroutineScope()
    var dragOffsetX by remember { mutableStateOf(0f) }
    val dragThresholdPx = with(LocalDensity.current) { 100.dp.toPx() }

    AnimatedVisibility(
        visible = mascotShowMessage,
        enter = slideInHorizontally(initialOffsetX = { 250 }),
        exit = slideOutHorizontally(targetOffsetX = { 250 }),
        modifier = Modifier
            .widthIn(min = 200.dp, max = 320.dp)
            .fillMaxHeight()
            .padding(start = 12.dp, end = 12.dp)
            .offset { IntOffset(dragOffsetX.roundToInt(), 0) }
            .pointerInput(Unit) {
                detectHorizontalDragGestures(
                    onDragStart = { dragOffsetX = 0f },
                    onHorizontalDrag = { _, dragAmount ->
                        dragOffsetX = (dragOffsetX + dragAmount).coerceAtLeast(0f)
                    },
                    onDragEnd = {
                        if (dragOffsetX > dragThresholdPx) {
                            onDismiss()
                        } else {
                            scope.launch {
                                animate(dragOffsetX, 0f) { value, _ -> dragOffsetX = value }
                            }
                        }
                    },
                    onDragCancel = {
                        scope.launch {
                            animate(dragOffsetX, 0f) { value, _ -> dragOffsetX = value }
                        }
                    }
                )
            }
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .clip(RoundedCornerShape(16.dp))
                .background(
                    color = Color(0xFF1A1A2E),
                    shape = RoundedCornerShape(16.dp)
                )
                .border(
                    width = 1.5.dp,
                    color = CyberpunkTheme.PrimaryPurple.copy(alpha = 0.3f),
                    shape = RoundedCornerShape(16.dp)
                )
                .padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            IconButton(
                onClick = onDismiss,
                modifier = Modifier
                    .size(32.dp)
                    .background(
                        color = Color(0xFF0F0F1E),
                        shape = RoundedCornerShape(8.dp)
                    )
                    .align(Alignment.End)
            ) {
                Icon(
                    Icons.Default.Close,
                    null,
                    tint = CyberpunkTheme.LightGray,
                    modifier = Modifier.size(16.dp)
                )
            }

            Box(
                modifier = Modifier
                    .size(180.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color(0xFF0F0F1E)),
                contentAlignment = Alignment.Center
            ) {
                Image(
                    painter = painterResource(id = R.drawable.saying),
                    contentDescription = stringResource(R.string.home_cody_helper_mascot),
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(8.dp),
                    contentScale = ContentScale.Fit
                )
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        color = CyberpunkTheme.PrimaryPurple.copy(alpha = 0.15f),
                        shape = RoundedCornerShape(12.dp)
                    )
                    .padding(12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    stringResource(R.string.you_have),
                    color = CyberpunkTheme.LightGray,
                    fontSize = 11.sp,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    maxLines = 1
                )

                Text(
                    unreadCount,
                    color = CyberpunkTheme.CyberCyan,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    maxLines = 1
                )

                Text(
                    stringResource(R.string.friends_online),
                    color = CyberpunkTheme.LightGray,
                    fontSize = 11.sp,
                    style = MaterialTheme.typography.bodySmall,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    maxLines = 2
                )
            }

            Spacer(modifier = Modifier.height(4.dp))
        }
    }
}

@Composable
fun ServerOfflineBanner() {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .padding(bottom = 4.dp),
        shape = RoundedCornerShape(12.dp),
        color = Color(0xFF5A3200).copy(alpha = 0.9f),
        border = BorderStroke(1.dp, Color(0xFFFFAA00).copy(alpha = 0.5f))
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "",
                fontSize = 16.sp
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = stringResource(R.string.home_server_connection_unstable),
                color = Color(0xFFFFD98A),
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium
            )
        }
    }
}

@Composable
fun GroupListItem(
    group: Group,
    isMuted: Boolean = false,
    unreadCount: Int = 0,
    onClick: () -> Unit
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .border(
                width = 1.5.dp,
                color = CyberpunkTheme.CyberCyan.copy(alpha = 0.25f),
                shape = RoundedCornerShape(14.dp)
            )
            .clickable(onClick = onClick),
        colors = CardDefaults.cardColors(containerColor = Color(0xFF12122A)),
        shape = RoundedCornerShape(14.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(50.dp)
                    .background(
                        color = CyberpunkTheme.CyberCyan.copy(alpha = 0.2f),
                        shape = RoundedCornerShape(12.dp)
                    )
                    .border(
                        width = 1.5.dp,
                        color = CyberpunkTheme.CyberCyan.copy(alpha = 0.5f),
                        shape = RoundedCornerShape(12.dp)
                    )
                    .clip(RoundedCornerShape(12.dp)),
                contentAlignment = Alignment.Center
            ) {
                android.util.Log.d("FREETIME_HOME_GROUP_AVATAR", " ${group.name}: profilePictureUrl=${group.profilePictureUrl ?: "NULL"}, avatar=${group.avatar ?: "NULL"}")

                val pictureUrl = if (!group.profilePictureUrl.isNullOrEmpty()) {
                    group.profilePictureUrl
                } else if (!group.avatar.isNullOrEmpty()) {
                    group.avatar
                } else {
                    "/api/groups/${group.groupId}/picture"
                }

                if (!pictureUrl.isNullOrEmpty() && pictureUrl != "/api/groups/${group.groupId}/picture") {
                    var imageLoaded by remember { mutableStateOf(false) }
                    var imageError by remember { mutableStateOf(false) }

                    val baseUrl = ApiClient.getBaseUrl().trimEnd('/')
                    val absoluteUrl = if (pictureUrl.startsWith("http")) {
                        pictureUrl
                    } else if (pictureUrl.startsWith("/")) {
                        "$baseUrl$pictureUrl"
                    } else {
                        "$baseUrl/$pictureUrl"
                    }

                    val imageUrl = if (!group.profilePictureUpdatedAt.isNullOrEmpty()) {
                        "$absoluteUrl?v=${group.profilePictureUpdatedAt?.hashCode() ?: System.currentTimeMillis()}"
                    } else {
                        "$absoluteUrl?v=${System.currentTimeMillis()}"
                    }

                    android.util.Log.d("FREETIME_HOME_GROUP_AVATAR", " ${group.name}: Loading image from $imageUrl")

                    if (!imageError && imageUrl.isNotEmpty()) {
                        AsyncImage(
                            model = ImageRequest.Builder(LocalContext.current)
                                .data(imageUrl)
                                .crossfade(true)
                                .build(),
                            contentDescription = group.name,
                            contentScale = ContentScale.Crop,
                            onSuccess = {
                                imageLoaded = true
                                android.util.Log.d("FREETIME_HOME_GROUP_AVATAR", " ${group.name}: Image loaded successfully")
                            },
                            onError = {
                                imageError = true
                                android.util.Log.w("FREETIME_HOME_GROUP_AVATAR", " ${group.name}: Failed to load image from $imageUrl")
                            },
                            modifier = Modifier.fillMaxSize()
                        )
                    }

                    if (imageError || !imageLoaded) {
                        Icon(
                            Icons.Default.Group,
                            contentDescription = null,
                            tint = CyberpunkTheme.CyberCyan,
                            modifier = Modifier.size(24.dp)
                        )
                    }
                } else {
                    Icon(
                        Icons.Default.Group,
                        contentDescription = null,
                        tint = CyberpunkTheme.CyberCyan,
                        modifier = Modifier.size(24.dp)
                    )
                }
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    group.name,
                    color = CyberpunkTheme.White,
                    fontWeight = FontWeight.Bold,
                    fontSize = 15.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (group.description.isNotEmpty()) {
                    Text(
                        group.description,
                        color = CyberpunkTheme.LightGray,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Text(
                    stringResource(R.string.home_members_format, group.memberCount),
                    color = CyberpunkTheme.CyberCyan.copy(alpha = 0.7f),
                    fontSize = 11.sp
                )
            }

            if (unreadCount > 0) {
                Box(
                    modifier = Modifier
                        .background(CyberpunkTheme.PrimaryPurple, RoundedCornerShape(10.dp))
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = if (unreadCount > 99) "99+" else unreadCount.toString(),
                        color = Color.White,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            if (isMuted) {
                Icon(
                    Icons.Default.VolumeOff,
                    contentDescription = stringResource(R.string.home_muted),
                    tint = Color(0xFFFF4444),
                    modifier = Modifier.size(18.dp)
                )
            }

            Icon(
                Icons.Default.ChevronRight,
                contentDescription = null,
                tint = CyberpunkTheme.LightGray,
                modifier = Modifier.size(20.dp)
            )
        }
    }
}

@Composable
fun EmptyChatList(searchQuery: String) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Image(
            painter = painterResource(id = R.drawable.open_arms),
            contentDescription = stringResource(R.string.home_no_chats_desc),
            modifier = Modifier
                .size(120.dp),
            contentScale = ContentScale.Fit
        )

        Spacer(modifier = Modifier.height(24.dp))

        Text(
            if (searchQuery.isEmpty()) stringResource(R.string.home_no_conversations_yet) else stringResource(R.string.home_no_results_found),
            color = CyberpunkTheme.White,
            fontSize = 18.sp,
            fontWeight = FontWeight.Bold,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            maxLines = 2
        )

        Text(
            if (searchQuery.isEmpty())
                stringResource(R.string.home_start_new_conversation_to_get_going)
            else
                stringResource(R.string.home_try_a_different_search_term),
            color = CyberpunkTheme.LightGray,
            fontSize = 13.sp,
            modifier = Modifier.padding(top = 8.dp),
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            maxLines = 2
        )
    }
}

fun formatLastSeen(lastSeen: String?): String {
    if (lastSeen.isNullOrEmpty() || lastSeen == "Offline" || lastSeen == "offline") return "last seen recently"
    return try {
        val formats = listOf(
            SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US),
            SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US),
            SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSSZ", Locale.US)
        )
        formats.forEach { it.timeZone = TimeZone.getTimeZone("UTC") }

        var date: Date? = null
        for (fmt in formats) {
            try {
                date = fmt.parse(lastSeen)
                if (date != null) break
            } catch (_: Exception) {}
        }

        if (date == null) return "last seen recently"

        val now = System.currentTimeMillis()
        val diffMs = now - date.time
        if (diffMs < 0) return "last seen recently"

        val diffMin = TimeUnit.MILLISECONDS.toMinutes(diffMs)
        val diffHours = TimeUnit.MILLISECONDS.toHours(diffMs)
        val diffDays = TimeUnit.MILLISECONDS.toDays(diffMs)
        val calendar = java.util.Calendar.getInstance()
        val today = calendar.clone() as java.util.Calendar
        calendar.time = date

        when {
            diffMin < 1 -> "last seen just now"
            diffHours < 1 -> "last seen ${diffMin}m ago"
            diffDays < 1 -> "last seen today at ${SimpleDateFormat("HH:mm", Locale.US).format(date)}"
            diffDays == 1L -> "last seen yesterday at ${SimpleDateFormat("HH:mm", Locale.US).format(date)}"
            diffDays < 7 -> "last seen ${SimpleDateFormat("EEEE", Locale.US).format(date)}"
            else -> "last seen ${SimpleDateFormat("dd/MM/yy", Locale.US).format(date)}"
        }
    } catch (e: Exception) {
        "last seen recently"
    }
}

@Composable
fun FriendRequestBanner(
    count: Int,
    onClick: () -> Unit
) {
    val pulseAnim = rememberInfiniteTransition(label = "pulse")
    val pulseScale by pulseAnim.animateFloat(
        initialValue = 1f,
        targetValue = 1.03f,
        animationSpec = infiniteRepeatable(
            animation = tween(1200, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "pulseScale"
    )

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .graphicsLayer { scaleX = pulseScale; scaleY = pulseScale }
            .clip(RoundedCornerShape(10.dp))
            .border(1.dp, Color(0xFFFF00FF).copy(alpha = 0.4f), RoundedCornerShape(10.dp))
            .clickable { onClick() },
        color = Color(0xFFFF00FF).copy(alpha = 0.08f)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Surface(
                shape = CircleShape,
                color = Color(0xFFFF00FF).copy(alpha = 0.2f),
                modifier = Modifier.size(36.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        Icons.Default.PersonAdd,
                        contentDescription = null,
                        tint = Color(0xFFFF00FF),
                        modifier = Modifier.size(20.dp)
                    )
                }
            }

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.home_friend_requests),
                    fontWeight = FontWeight.Bold,
                    fontSize = 13.sp,
                    color = Color.White
                )
                Text(
                    text = stringResource(if (count != 1) R.string.home_pending_requests_format else R.string.home_pending_request_format, count),
                    fontSize = 11.sp,
                    color = CyberpunkTheme.LightGray
                )
            }

            Surface(
                shape = RoundedCornerShape(6.dp),
                color = Color(0xFFFF00FF).copy(alpha = 0.15f)
            ) {
                Text(
                    text = stringResource(R.string.home_view_upper),
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color(0xFFFF00FF)
                )
            }
        }
    }
}
