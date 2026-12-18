package com.freetime.app.ui.screens

import androidx.compose.animation.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import com.freetime.app.ui.components.telegram.Button
import com.freetime.app.ui.components.telegram.FilledTonalButton
import com.freetime.app.ui.components.telegram.OutlinedButton
import com.freetime.app.ui.components.telegram.IconButton
import androidx.compose.material3.TabRowDefaults.tabIndicatorOffset
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.freetime.app.api.FreeTimeApiService
import com.freetime.app.api.UserData
import com.freetime.app.api.FriendRequest
import com.freetime.app.data.local.SharedPreferencesHelper
import com.freetime.app.ui.animations.StaggeredItem
import com.freetime.app.ui.components.CyberpunkTheme
import coil.compose.AsyncImage
import coil.request.ImageRequest
import kotlinx.coroutines.launch
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay

fun getSearchResultUserColor(
    tags: List<String>,
    isAdmin: Boolean = false,
    isModerator: Boolean = false,
    role: String? = null
): Color {
    return when {
        tags.contains("OWNER") -> Color(0xFFFF00FF)
        tags.contains("VIP") -> Color(0xFFFFFF00)
        tags.contains("BETA TESTER") -> Color(0xFF00FFFF)
        isAdmin || role?.uppercase() == "ADMIN" -> Color(0xFFFF0000)
        isModerator || role?.uppercase() == "MODERATOR" -> Color(0xFFFF8C00)
        else -> CyberpunkTheme.White
    }
}

@Composable
fun SearchFriendsScreen(
    onNavigateBack: () -> Unit,
    onFriendAdded: (String) -> Unit = {},
    onNavigateToFriendRequests: () -> Unit = {}
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val apiService = FreeTimeApiService(context)
    val prefs = SharedPreferencesHelper(context)

    var selectedTab by remember { mutableStateOf(0) }
    var searchQuery by remember { mutableStateOf("") }
    var searchResults by remember { mutableStateOf(listOf<UserData>()) }
    var isSearching by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf("") }
    // search users and send friend requests
    var sentRequests by remember { mutableStateOf(setOf<String>()) }
    var sentRequestIds by remember { mutableStateOf(mapOf<String, String>()) }
    var undoTimers by remember { mutableStateOf(mapOf<String, Int>()) }
    var loadingStates by remember { mutableStateOf(mapOf<String, Boolean>()) }
    var pendingRequests by remember { mutableStateOf(listOf<FriendRequest>()) }
    var isLoadingRequests by remember { mutableStateOf(true) }
    var isRefreshingRequests by remember { mutableStateOf(false) }

    val refreshPendingRequests = {
        scope.launch {
            try {
                isRefreshingRequests = true
                val result = apiService.getPendingRequests()
                result.onSuccess { requests ->
                    pendingRequests = requests
                    android.util.Log.d("FREETIME_SEARCH", "Refreshed pending requests: ${requests.size} loaded")
                }
                result.onFailure { error ->
                    android.util.Log.e("FREETIME_SEARCH", "Error refreshing requests: ${error.message}")
                }
            } catch (e: Exception) {
                android.util.Log.e("FREETIME_SEARCH", "Exception refreshing requests: ${e.message}")
            } finally {
                isRefreshingRequests = false
            }
        }
    }

    val friendListListener = object : com.freetime.app.services.WebSocketManager.WebSocketListener {
        override fun onNewMessage(message: com.freetime.app.services.WebSocketManager.MessageData) {}
        override fun onGroupMessage(message: com.freetime.app.services.WebSocketManager.GroupMessageData) {}
        override fun onRoomMessage(message: com.freetime.app.services.WebSocketManager.RoomMessageData) {}
        override fun onUserTyping(typingData: com.freetime.app.services.WebSocketManager.TypingData) {}
        override fun onMessageRead(readData: com.freetime.app.services.WebSocketManager.ReadReceiptData) {}
        override fun onConversationAllRead(readData: com.freetime.app.services.WebSocketManager.ConversationReadData) {}
        override fun onUserStatusChanged(statusData: com.freetime.app.services.WebSocketManager.UserStatusData) {}
        override fun onReactionReceived(reactionData: com.freetime.app.services.WebSocketManager.ReactionData) {}
        override fun onFriendRequestRejected(data: com.freetime.app.services.WebSocketManager.FriendRequestEventData) {
            android.util.Log.d("FREETIME_SEARCH", "Friend request rejected for user ${data.senderId}")
            sentRequests = sentRequests - data.senderId
            sentRequestIds = sentRequestIds - data.senderId
            undoTimers = undoTimers - data.senderId
            errorMessage = context.getString(com.freetime.app.R.string.home_friend_request_rejected_status)
        }
        override fun onFriendRequestAutoAccepted(data: com.freetime.app.services.WebSocketManager.FriendRequestAutoAcceptedData) {}
        override fun onFriendAdded(data: com.freetime.app.services.WebSocketManager.FriendAddedData) {
            android.util.Log.d("FREETIME_SEARCH", " Friend added event: ${data.username} (${data.userId})")
            if (selectedTab == 2) {
                refreshPendingRequests()
            }
        }
        override fun onFriendRemoved(data: com.freetime.app.services.WebSocketManager.FriendRemovedData) {
            android.util.Log.d("FREETIME_SEARCH", " Friend removed event: ${data.removedFriendId}")
            if (selectedTab == 2) {
                refreshPendingRequests()
            }
        }
        override fun onConnectionEstablished() {}
        override fun onConnectionLost() {}
        override fun onError(error: String) {}
        override fun onChatHistoryDeleted(data: com.freetime.app.services.WebSocketManager.ChatHistoryDeletedData) {}
    }

    DisposableEffect(Unit) {
        val wsManager = com.freetime.app.services.WebSocketManager.getInstance()
        wsManager.addListener(friendListListener)
        onDispose {
            wsManager.removeListener(friendListListener)
        }
    }

    var lastRequestTimestamps by remember { mutableStateOf(listOf<Long>()) }
    val MAX_REQUESTS_PER_WINDOW = 3
    val COOLDOWN_DURATION_MS = 3 * 60 * 1000L
    var cooldownTimeRemaining by remember { mutableStateOf(0L) }

    LaunchedEffect(lastRequestTimestamps.size) {
        while (true) {
            val now = System.currentTimeMillis()
            val validRequests = lastRequestTimestamps.filter { timestamp ->
                (now - timestamp) < COOLDOWN_DURATION_MS
            }
            lastRequestTimestamps = validRequests

            if (validRequests.size >= MAX_REQUESTS_PER_WINDOW) {
                val oldestRequest = validRequests.first()
                val timeRemaining = (oldestRequest + COOLDOWN_DURATION_MS - now) / 1000
                if (timeRemaining > 0) {
                    cooldownTimeRemaining = timeRemaining
                }
            } else {
                cooldownTimeRemaining = 0
            }

            kotlinx.coroutines.delay(1000)
        }
    }

    android.util.Log.d("FREETIME_SEARCH", "SearchFriendsScreen: Opened search friends")

    LaunchedEffect(Unit) {
        scope.launch {
            try {
                val result = apiService.getPendingRequests()
                result.onSuccess { requests ->
                    pendingRequests = requests
                    android.util.Log.d("FREETIME_SEARCH", "Loaded ${requests.size} pending friend requests")
                }
            } catch (e: Exception) {
                android.util.Log.e("FREETIME_SEARCH", "Error loading pending requests: ${e.message}")
            } finally {
                isLoadingRequests = false
            }
        }
    }

    var autoRefreshEnabled by remember { mutableStateOf(true) }
    LaunchedEffect(selectedTab, autoRefreshEnabled) {
        while (autoRefreshEnabled) {
            delay(10000)
            if (selectedTab == 1) {
                refreshPendingRequests()
            }
        }
    }

    LaunchedEffect(selectedTab) {
        if (selectedTab != 0) {
            searchResults = emptyList()
            searchQuery = ""
            errorMessage = ""
            android.util.Log.d("FREETIME_SEARCH", "Cleared search results when switching tabs")
        }
    }

    var lastSearchTime by remember { mutableStateOf(0L) }
    var searchResultsExpired by remember { mutableStateOf(false) }

    LaunchedEffect(searchResults) {
        if (searchResults.isNotEmpty()) {
            lastSearchTime = System.currentTimeMillis()
            delay(24 * 60 * 60 * 1000)
            searchResults = emptyList()
            searchResultsExpired = true
            android.util.Log.d("FREETIME_SEARCH", "Search results cache expired after 24 hours")
        }
    }

    val performSearch = {
        val trimmed = searchQuery.trim()
        if (trimmed.length >= 2) {
            isSearching = true
            errorMessage = ""
            scope.launch {
                try {
                    val result = apiService.searchUsers(trimmed)
                    result.onSuccess { users ->
                        android.util.Log.d("FREETIME_SEARCH", "SearchFriendsScreen: Found ${users.size} users")
                        searchResults = users
                    }
                    result.onFailure { error ->
                        android.util.Log.e("FREETIME_SEARCH", "SearchFriendsScreen: Search error: ${error.message}")
                        errorMessage = context.getString(com.freetime.app.R.string.home_search_failed_format, error.message ?: context.getString(com.freetime.app.R.string.home_unknown_error))
                        searchResults = emptyList()
                    }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    android.util.Log.d("FREETIME_SEARCH", "SearchFriendsScreen: Search cancelled")
                    throw e
                } catch (e: Exception) {
                    android.util.Log.e("FREETIME_SEARCH", "SearchFriendsScreen: Exception: ${e.message}", e)
                    errorMessage = context.getString(com.freetime.app.R.string.home_error_format, e.message ?: context.getString(com.freetime.app.R.string.home_unknown_error))
                    searchResults = emptyList()
                } finally {
                    isSearching = false
                }
            }
        } else {
            searchResults = emptyList()
            errorMessage = ""
            sentRequests = emptySet()
        }
        Unit
    }

    val sendFriendRequest = { userId: String ->
        val now = System.currentTimeMillis()

        val validRequests = lastRequestTimestamps.filter { timestamp ->
            (now - timestamp) < COOLDOWN_DURATION_MS
        }
        lastRequestTimestamps = validRequests

        android.util.Log.d("FREETIME_SEARCH", "SearchFriendsScreen: Rate check - Current requests in window: ${validRequests.size}/$MAX_REQUESTS_PER_WINDOW")

        if (validRequests.size >= MAX_REQUESTS_PER_WINDOW) {
            val oldestRequest = validRequests.first()
            val remainingTime = (oldestRequest + COOLDOWN_DURATION_MS - now) / 1000
            errorMessage = context.getString(com.freetime.app.R.string.home_rate_limit_active_format, remainingTime)
            android.util.Log.d("FREETIME_SEARCH", "SearchFriendsScreen: RATE LIMIT BLOCKED - 3 requests in window, ${remainingTime}s remaining")
        } else {
            lastRequestTimestamps = validRequests + now
            val currentCount = lastRequestTimestamps.filter { ts -> (now - ts) < COOLDOWN_DURATION_MS }.size

            android.util.Log.d("FREETIME_SEARCH", "SearchFriendsScreen: Sending request - Count will be: ${currentCount}/$MAX_REQUESTS_PER_WINDOW")

            loadingStates = loadingStates + (userId to true)
            scope.launch {
                try {
                    val result = apiService.sendFriendRequest(searchResults.find { it.userId == userId }?.username ?: "")
                    result.onSuccess { response ->
                        android.util.Log.d("FREETIME_SEARCH", "SearchFriendsScreen: Friend request sent successfully to $userId")

                        if (response.autoAccepted) {
                            android.util.Log.d("FREETIME_SEARCH", "SearchFriendsScreen: Mutual friend request - instant friendship! (${response.message})")
                            errorMessage = " ${response.message}"

                            try {
                                refreshPendingRequests()
                                android.util.Log.d("FREETIME_SEARCH", "SearchFriendsScreen: Refreshed pending requests after mutual accept")
                            } catch (e: Exception) {
                                android.util.Log.w("FREETIME_SEARCH", "Failed to refresh pending requests: ${e.message}")
                            }

                            onFriendAdded(userId)
                        } else {
                            sentRequests = sentRequests + userId
                            if (response.requestId != null) {
                                sentRequestIds = sentRequestIds + (userId to response.requestId)
                            }

                            scope.launch {
                                for (i in 5 downTo 1) {
                                    undoTimers = undoTimers + (userId to i)
                                    delay(1000)
                                }
                                undoTimers = undoTimers - userId
                            }

                            val recentCount = lastRequestTimestamps.filter { ts -> (System.currentTimeMillis() - ts) < COOLDOWN_DURATION_MS }.size
                            if (recentCount >= MAX_REQUESTS_PER_WINDOW) {
                                val oldestTs = lastRequestTimestamps.minOrNull() ?: now
                                val waitTime = (oldestTs + COOLDOWN_DURATION_MS - System.currentTimeMillis()) / 1000
                                errorMessage = context.getString(com.freetime.app.R.string.home_request_sent_limit_format, waitTime)
                                android.util.Log.d("FREETIME_SEARCH", "SearchFriendsScreen: LIMIT REACHED - ${recentCount}/3 requests, ${waitTime}s cooldown")
                            } else {
                                errorMessage = context.getString(com.freetime.app.R.string.home_request_sent_can_send_format, MAX_REQUESTS_PER_WINDOW - recentCount)
                                android.util.Log.d("FREETIME_SEARCH", "SearchFriendsScreen: Request ${recentCount}/$MAX_REQUESTS_PER_WINDOW - Can send ${MAX_REQUESTS_PER_WINDOW - recentCount} more")
                            }
                            onFriendAdded(userId)
                        }
                    }
                    result.onFailure { error ->
                        android.util.Log.e("FREETIME_SEARCH", "SearchFriendsScreen: Request failed: ${error.message}")
                        val recentCount = lastRequestTimestamps.filter { ts -> (System.currentTimeMillis() - ts) < COOLDOWN_DURATION_MS }.size

                        val userMessage = when {
                            error.message?.contains("already exists", ignoreCase = true) == true ->
                                context.getString(com.freetime.app.R.string.home_request_already_pending)
                            error.message?.contains("Already friends", ignoreCase = true) == true ->
                                context.getString(com.freetime.app.R.string.home_already_friends_with_user)
                            error.message?.contains("not found", ignoreCase = true) == true ->
                                context.getString(com.freetime.app.R.string.home_user_not_found_maybe_deleted)
                            else ->
                                context.getString(com.freetime.app.R.string.home_space_message_format, error.message ?: context.getString(com.freetime.app.R.string.home_failed_to_send_request))
                        }

                        errorMessage = context.getString(com.freetime.app.R.string.home_attempt_format, userMessage, recentCount, MAX_REQUESTS_PER_WINDOW)
                        android.util.Log.d("FREETIME_SEARCH", "SearchFriendsScreen: Failed attempt counted - ${recentCount}/$MAX_REQUESTS_PER_WINDOW in window")
                    }
                } catch (e: Exception) {
                    android.util.Log.e("FREETIME_SEARCH", "SearchFriendsScreen: Exception: ${e.message}", e)
                    val recentCount = lastRequestTimestamps.filter { ts -> (System.currentTimeMillis() - ts) < COOLDOWN_DURATION_MS }.size
                    errorMessage = context.getString(com.freetime.app.R.string.home_error_attempt_format, e.message ?: context.getString(com.freetime.app.R.string.home_unknown_error), recentCount, MAX_REQUESTS_PER_WINDOW)
                } finally {
                    loadingStates = loadingStates + (userId to false)
                }
            }
        }
        Unit
    }

    val cancelRequest = { userId: String ->
        val requestId = sentRequestIds[userId]
        if (requestId != null) {
            scope.launch {
                try {
                    val result = apiService.cancelFriendRequest(requestId)
                    result.onSuccess {
                        android.util.Log.d("FREETIME_SEARCH", "Cancelled request $requestId for user $userId")
                    }
                    result.onFailure { error ->
                        android.util.Log.e("FREETIME_SEARCH", "Server cancel failed for request $requestId: ${error.message}")
                        errorMessage = context.getString(com.freetime.app.R.string.home_could_not_cancel_on_server)
                    }
                } catch (e: Exception) {
                    android.util.Log.e("FREETIME_SEARCH", "Exception cancelling request: ${e.message}")
                }
            }
        } else {
            android.util.Log.w("FREETIME_SEARCH", "No requestId for user $userId — skipping server cancel")
        }
        undoTimers = undoTimers - userId
        sentRequests = sentRequests - userId
        sentRequestIds = sentRequestIds - userId
        errorMessage = context.getString(com.freetime.app.R.string.home_request_cancelled_status)
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF0A0E27))
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(CyberpunkTheme.Black)
                    .border(
                        width = 0.5.dp,
                        color = CyberpunkTheme.PrimaryPurple.copy(alpha = 0.15f)
                    )
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    onClick = onNavigateBack,
                    modifier = Modifier.size(40.dp)
                ) {
                    Icon(
                        Icons.Default.ArrowBack,
                        null,
                        tint = CyberpunkTheme.PrimaryPurple,
                        modifier = Modifier.size(24.dp)
                    )
                }

                Row(
                    modifier = Modifier
                        .weight(1f)
                        .padding(horizontal = 12.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        Icons.Default.PersonAdd,
                        null,
                        tint = CyberpunkTheme.CyberCyan,
                        modifier = Modifier
                            .size(20.dp)
                            .padding(end = 8.dp)
                    )
                    Text(
                        stringResource(com.freetime.app.R.string.home_add_friends),
                        color = CyberpunkTheme.White,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold
                    )
                }

                if (selectedTab == 1) {
                    IconButton(
                        onClick = { refreshPendingRequests() },
                        enabled = !isRefreshingRequests,
                        modifier = Modifier.size(40.dp)
                    ) {
                        Icon(
                            Icons.Default.Refresh,
                            null,
                            tint = if (isRefreshingRequests) CyberpunkTheme.LightGray else CyberpunkTheme.CyberCyan,
                            modifier = Modifier.size(24.dp)
                        )
                    }
                }
            }

            TabRow(
                selectedTabIndex = selectedTab,
                modifier = Modifier
                    .fillMaxWidth()
                    .background(CyberpunkTheme.Black),
                containerColor = CyberpunkTheme.Black,
                indicator = { tabPositions ->
                    Box(
                        modifier = Modifier
                            .tabIndicatorOffset(tabPositions[selectedTab])
                            .height(2.dp)
                            .background(CyberpunkTheme.CyberCyan)
                    )
                },
                divider = {
                    Divider(
                        thickness = 0.5.dp,
                        color = CyberpunkTheme.PrimaryPurple.copy(alpha = 0.15f)
                    )
                }
            ) {
                Tab(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    modifier = Modifier.background(CyberpunkTheme.Black),
                    text = {
                        Text(
                            stringResource(com.freetime.app.R.string.home_search),
                            color = if (selectedTab == 0) CyberpunkTheme.CyberCyan else CyberpunkTheme.LightGray,
                            fontSize = 14.sp,
                            fontWeight = if (selectedTab == 0) FontWeight.Bold else FontWeight.Normal
                        )
                    }
                )
                Tab(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    modifier = Modifier.background(CyberpunkTheme.Black),
                    text = {
                        Text(
                            stringResource(com.freetime.app.R.string.home_receive_count_format, pendingRequests.size),
                            color = if (selectedTab == 1) CyberpunkTheme.CyberCyan else CyberpunkTheme.LightGray,
                            fontSize = 14.sp,
                            fontWeight = if (selectedTab == 1) FontWeight.Bold else FontWeight.Normal
                        )
                    }
                )
            }

            when (selectedTab) {
                0 -> SearchContent(
                    searchQuery = searchQuery,
                    onSearchQueryChange = { searchQuery = it },
                    searchResults = searchResults,
                    isSearching = isSearching,
                    errorMessage = errorMessage,
                    sentRequests = sentRequests,
                    loadingStates = loadingStates,
                    undoTimers = undoTimers,
                    onPerformSearch = performSearch,
                    onSendFriendRequest = sendFriendRequest,
                    onCancelRequest = cancelRequest,
                    onClearSearch = {
                        searchQuery = ""
                        val empty = listOf<UserData>()
                        searchResults = empty
                    }
                )
                1 -> ReceiveContent(
                    pendingRequests = pendingRequests,
                    isLoadingRequests = isLoadingRequests,
                    isRefreshingRequests = isRefreshingRequests,
                    apiService = apiService,
                    scope = scope,
                    onRequestsUpdated = { pendingRequests = it },
                    onRefresh = { refreshPendingRequests() },
                    onFriendAdded = onFriendAdded
                )
            }
        }
    }
}

@Composable
fun SearchContent(
    searchQuery: String,
    onSearchQueryChange: (String) -> Unit,
    searchResults: List<UserData>,
    isSearching: Boolean,
    errorMessage: String,
    sentRequests: Set<String>,
    loadingStates: Map<String, Boolean>,
    undoTimers: Map<String, Int> = emptyMap(),
    onPerformSearch: () -> Unit,
    onSendFriendRequest: (String) -> Unit,
    onCancelRequest: (String) -> Unit = {},
    onClearSearch: () -> Unit
) {
    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp)
                .background(Color(0xFF1A1A2E), shape = RoundedCornerShape(12.dp))
                .border(
                    width = 1.5.dp,
                    color = CyberpunkTheme.PrimaryPurple.copy(alpha = 0.3f),
                    shape = RoundedCornerShape(12.dp)
                )
                .padding(12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                Icons.Default.Search,
                null,
                tint = CyberpunkTheme.PrimaryPurple,
                modifier = Modifier.size(20.dp)
            )

            TextField(
                value = searchQuery,
                onValueChange = { newValue ->
                    onSearchQueryChange(newValue.replace("\n", "").replace("\r", ""))
                },
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 40.dp),
                placeholder = {
                    Text(
                        stringResource(com.freetime.app.R.string.home_search_by_username),
                        color = CyberpunkTheme.GhostGray,
                        fontSize = 13.sp
                    )
                },
                colors = TextFieldDefaults.colors(
                    focusedTextColor = CyberpunkTheme.White,
                    unfocusedTextColor = CyberpunkTheme.White,
                    focusedContainerColor = Color.Transparent,
                    unfocusedContainerColor = Color.Transparent,
                    cursorColor = CyberpunkTheme.CyberCyan,
                    focusedIndicatorColor = Color.Transparent,
                    unfocusedIndicatorColor = Color.Transparent
                ),
                textStyle = androidx.compose.material3.MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp)
            )

            if (searchQuery.isNotEmpty()) {
                IconButton(
                    onClick = onClearSearch,
                    modifier = Modifier.size(24.dp)
                ) {
                    Icon(
                        Icons.Default.Close,
                        null,
                        tint = CyberpunkTheme.LightGray,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            IconButton(
                onClick = onPerformSearch,
                modifier = Modifier
                    .size(40.dp)
                    .background(
                        color = CyberpunkTheme.PrimaryPurple.copy(alpha = 0.2f),
                        shape = RoundedCornerShape(8.dp)
                    )
            ) {
                if (isSearching) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        color = CyberpunkTheme.CyberCyan,
                        strokeWidth = 2.dp
                    )
                } else {
                    Icon(
                        Icons.Default.Done,
                        null,
                        tint = CyberpunkTheme.CyberCyan,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        }

        if (errorMessage.isNotEmpty()) {
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                colors = CardDefaults.cardColors(
                    containerColor = Color(0xFFff4444).copy(alpha = 0.2f)
                ),
                shape = RoundedCornerShape(8.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        Icons.Default.Error,
                        null,
                        tint = Color(0xFFff4444),
                        modifier = Modifier.size(20.dp)
                    )
                    Text(
                        errorMessage,
                        color = Color(0xFFff4444),
                        fontSize = 12.sp
                    )
                }
            }
        }

        if (searchResults.isEmpty() && searchQuery.isNotEmpty() && !isSearching) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Icon(
                    Icons.Default.PersonOff,
                    null,
                    tint = CyberpunkTheme.LightGray,
                    modifier = Modifier.size(64.dp)
                )
                Spacer(modifier = Modifier.height(16.dp))
                Text(
                    stringResource(com.freetime.app.R.string.home_no_users_found),
                    color = CyberpunkTheme.White,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    stringResource(com.freetime.app.R.string.home_try_another_search_term),
                    color = CyberpunkTheme.LightGray,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(top = 8.dp)
                )
            }
        } else if (searchResults.isNotEmpty()) {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                itemsIndexed(searchResults) { rowIndex, user ->
                    StaggeredItem(index = rowIndex, modifier = Modifier.fillMaxWidth()) {
                    SearchResultCard(
                        user = user,
                        isRequested = user.userId in sentRequests,
                        isLoading = loadingStates[user.userId] ?: false,
                        undoSeconds = undoTimers[user.userId],
                        onSendRequest = { onSendFriendRequest(user.userId) },
                        onCancelRequest = { onCancelRequest(user.userId) }
                    )
                    }
                }
            }
        } else if (!isSearching) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Icon(
                    Icons.Default.Explore,
                    null,
                    tint = CyberpunkTheme.LightGray,
                    modifier = Modifier.size(64.dp)
                )
                Spacer(modifier = Modifier.height(16.dp))
                Text(
                    stringResource(com.freetime.app.R.string.home_search_for_friends),
                    color = CyberpunkTheme.White,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    stringResource(com.freetime.app.R.string.home_type_username_to_get_started),
                    color = CyberpunkTheme.LightGray,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(top = 8.dp)
                )
            }
        }
    }
}

@Composable
fun ReceiveContent(
    pendingRequests: List<FriendRequest>,
    isLoadingRequests: Boolean,
    isRefreshingRequests: Boolean,
    apiService: FreeTimeApiService,
    scope: CoroutineScope,
    onRequestsUpdated: (List<FriendRequest>) -> Unit,
    onRefresh: () -> Unit,
    onFriendAdded: (String) -> Unit
) {
    var selectedRequests by remember { mutableStateOf<Set<String>>(setOf()) }
    var isAcceptingAll by remember { mutableStateOf(false) }

    val toggleRequestSelection = { requestId: String ->
        selectedRequests = if (requestId in selectedRequests) {
            selectedRequests - requestId
        } else {
            selectedRequests + requestId
        }
    }

    val selectAll = {
        selectedRequests = pendingRequests.map { it.senderId }.toSet()
    }

    val deselectAll = {
        selectedRequests = setOf()
    }

    val acceptSelectedRequests: () -> Unit = {
        scope.launch {
            try {
                isAcceptingAll = true
                val requestsToAccept = pendingRequests.filter { it.senderId in selectedRequests }
                var successCount = 0

                requestsToAccept.forEach { request ->
                    try {
                        val result = apiService.acceptFriendRequest(request.senderId)
                        result.onSuccess {
                            successCount++
                            onFriendAdded(request.senderId)
                            android.util.Log.d("FREETIME_SEARCH", "Accepted request from ${request.senderUsername}")
                        }
                        result.onFailure { error ->
                            android.util.Log.e("FREETIME_SEARCH", "Failed to accept request from ${request.senderUsername}: ${error.message}")
                        }
                    } catch (e: Exception) {
                        android.util.Log.e("FREETIME_SEARCH", "Exception accepting request from ${request.senderUsername}: ${e.message}")
                    }
                }

                onRefresh()
                selectedRequests = setOf()
                android.util.Log.d("FREETIME_SEARCH", "Bulk accept complete: $successCount/${requestsToAccept.size} accepted")
            } catch (e: Exception) {
                android.util.Log.e("FREETIME_SEARCH", "Error in bulk accept: ${e.message}")
            } finally {
                isAcceptingAll = false
            }
        }
    }

    if (isLoadingRequests && pendingRequests.isEmpty()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            CircularProgressIndicator(
                modifier = Modifier.size(48.dp),
                color = CyberpunkTheme.CyberCyan,
                strokeWidth = 2.dp
            )
            Spacer(modifier = Modifier.height(16.dp))
            Text(
                stringResource(com.freetime.app.R.string.home_loading_requests),
                color = CyberpunkTheme.White,
                fontSize = 14.sp
            )
        }
    } else if (pendingRequests.isEmpty()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Icon(
                Icons.Default.DoneAll,
                null,
                tint = CyberpunkTheme.LightGray,
                modifier = Modifier.size(64.dp)
            )
            Spacer(modifier = Modifier.height(16.dp))
            Text(
                stringResource(com.freetime.app.R.string.home_no_pending_requests),
                color = CyberpunkTheme.White,
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold
            )
            Text(
                stringResource(com.freetime.app.R.string.home_all_caught_up),
                color = CyberpunkTheme.LightGray,
                fontSize = 12.sp,
                modifier = Modifier.padding(top = 8.dp)
            )
        }
    } else {
        Column(modifier = Modifier.fillMaxSize()) {
            if (pendingRequests.isNotEmpty()) {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp)
                        .clip(RoundedCornerShape(12.dp)),
                    color = Color(0xFF0D0D1A),
                    border = BorderStroke(1.dp, CyberpunkTheme.PrimaryPurple.copy(alpha = 0.3f)),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            stringResource(com.freetime.app.R.string.home_selected_count_format, selectedRequests.size, pendingRequests.size),
                            color = CyberpunkTheme.CyberCyan,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium
                        )

                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            if (selectedRequests.isEmpty()) {
                                OutlinedButton(
                                    onClick = selectAll,
                                    modifier = Modifier.height(30.dp),
                                    colors = ButtonDefaults.outlinedButtonColors(
                                        contentColor = CyberpunkTheme.PrimaryPurple
                                    ),
                                    border = BorderStroke(1.dp, CyberpunkTheme.PrimaryPurple.copy(alpha = 0.5f)),
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                                    shape = RoundedCornerShape(8.dp)
                                ) {
                                    Text(stringResource(com.freetime.app.R.string.home_select_all), fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
                                }
                            } else {
                                FilledTonalButton(
                                    onClick = acceptSelectedRequests,
                                    enabled = !isAcceptingAll,
                                    modifier = Modifier.height(30.dp),
                                    colors = ButtonDefaults.filledTonalButtonColors(
                                        containerColor = Color(0xFF00FF00).copy(alpha = 0.2f),
                                        contentColor = Color(0xFF00FF00)
                                    ),
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                                    shape = RoundedCornerShape(8.dp)
                                ) {
                                    if (isAcceptingAll) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(12.dp),
                                            strokeWidth = 1.5.dp,
                                            color = Color(0xFF00FF00)
                                        )
                                    } else {
                                        Icon(Icons.Default.Check, null, modifier = Modifier.size(14.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text(stringResource(com.freetime.app.R.string.home_accept_count_format, selectedRequests.size), fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
                                    }
                                }

                                OutlinedButton(
                                    onClick = deselectAll,
                                    modifier = Modifier.height(30.dp),
                                    colors = ButtonDefaults.outlinedButtonColors(
                                        contentColor = CyberpunkTheme.LightGray
                                    ),
                                    border = BorderStroke(1.dp, Color.Gray.copy(alpha = 0.4f)),
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                                    shape = RoundedCornerShape(8.dp)
                                ) {
                                    Text(stringResource(com.freetime.app.R.string.home_clear), fontSize = 10.sp)
                                }
                            }
                        }
                    }
                }
            }

            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                itemsIndexed(pendingRequests, key = { _, request -> request.senderId }) { rowIndex, request ->
                    StaggeredItem(index = rowIndex, modifier = Modifier.fillMaxWidth()) {
                    FriendRequestCard(
                        request = request,
                        apiService = apiService,
                        scope = scope,
                        isSelected = request.senderId in selectedRequests,
                        onToggleSelection = { toggleRequestSelection(request.senderId) },
                        onRequestRemoved = {
                            onRequestsUpdated(pendingRequests.filter { it.senderId != request.senderId })
                            selectedRequests = selectedRequests - request.senderId
                            onFriendAdded(request.senderId)
                        }
                    )
                    }
                }
            }
        }
    }
}

@Composable
fun FriendRequestCard(
    request: FriendRequest,
    apiService: FreeTimeApiService,
    scope: CoroutineScope,
    isSelected: Boolean = false,
    onToggleSelection: () -> Unit = {},
    onRequestRemoved: () -> Unit
) {
    var isAccepting by remember { mutableStateOf(false) }
    var isDeclining by remember { mutableStateOf(false) }

    val userColor = getSearchResultUserColor(
        tags = request.senderTags,
        isAdmin = request.senderIsAdmin,
        isModerator = request.senderIsModerator,
        role = request.senderRole
    )

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 80.dp),
        colors = CardDefaults.cardColors(
            containerColor = if (isSelected) Color(0xFF2A1A3E) else Color(0xFF1A1A2E)
        ),
        border = BorderStroke(
            width = if (isSelected) 2.dp else 1.5.dp,
            color = if (isSelected) CyberpunkTheme.CyberCyan else userColor.copy(alpha = 0.4f)
        ),
        shape = RoundedCornerShape(12.dp)
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onToggleSelection() },
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Checkbox(
                        checked = isSelected,
                        onCheckedChange = { onToggleSelection() },
                        modifier = Modifier.size(24.dp),
                        colors = CheckboxDefaults.colors(
                            checkedColor = CyberpunkTheme.CyberCyan,
                            uncheckedColor = userColor
                        )
                    )

                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .background(userColor.copy(alpha = 0.15f), shape = CircleShape)
                            .clip(CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        val resolvedAvatar = apiService.resolveAvatarUrl(request.avatarUrl)
                        if (!resolvedAvatar.isNullOrEmpty() && resolvedAvatar != "null") {
                            AsyncImage(
                                model = ImageRequest.Builder(LocalContext.current)
                                    .data(resolvedAvatar)
                                    .crossfade(true)
                                    .build(),
                                contentDescription = stringResource(com.freetime.app.R.string.home_avatar_of_format, request.senderUsername),
                                modifier = Modifier.fillMaxSize().clip(CircleShape),
                                contentScale = ContentScale.Crop
                            )
                        } else {
                            Text(
                                request.senderUsername.firstOrNull()?.uppercase() ?: "?",
                                color = userColor,
                                fontSize = 20.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }

                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(
                            request.senderUsername,
                            color = userColor,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1
                        )
                        Text(
                            stringResource(com.freetime.app.R.string.home_wants_to_be_your_friend),
                            color = CyberpunkTheme.LightGray,
                            fontSize = 11.sp
                        )
                        if (request.senderTags.isNotEmpty()) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                modifier = Modifier.padding(top = 2.dp)
                            ) {
                                request.senderTags.take(3).forEach { tag ->
                                    Surface(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(userColor.copy(alpha = 0.12f))
                                            .padding(horizontal = 6.dp, vertical = 2.dp),
                                        color = Color.Transparent
                                    ) {
                                        Text(
                                            "#$tag",
                                            color = userColor.copy(alpha = 0.7f),
                                            fontSize = 9.sp,
                                            fontWeight = FontWeight.Medium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                                if (request.senderTags.size > 3) {
                                    Text(
                                        "+${request.senderTags.size - 3}",
                                        color = CyberpunkTheme.LightGray,
                                        fontSize = 9.sp
                                    )
                                }
                            }
                        }
                    }
                }

                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Button(
                        onClick = {
                            isAccepting = true
                            scope.launch {
                                try {
                                    val result = apiService.acceptFriendRequest(request.senderId)
                                    result.onSuccess {
                                        android.util.Log.d("FREETIME_RECEIVE", "Accepted friend request from ${request.senderUsername}")
                                        onRequestRemoved()
                                    }
                                    result.onFailure { error ->
                                        android.util.Log.e("FREETIME_RECEIVE", "Failed to accept: ${error.message}")
                                        isAccepting = false
                                    }
                                } catch (e: Exception) {
                                    android.util.Log.e("FREETIME_RECEIVE", "Exception: ${e.message}")
                                    isAccepting = false
                                }
                            }
                        },
                        enabled = !isAccepting && !isDeclining,
                        modifier = Modifier.height(36.dp).widthIn(min = 56.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Color(0xFF00FF00).copy(alpha = 0.7f),
                            disabledContainerColor = Color(0xFF00FF00).copy(alpha = 0.3f)
                        ),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        if (isAccepting) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 1.5.dp,
                                color = CyberpunkTheme.Black
                            )
                        } else {
                            Icon(Icons.Default.Check, null, modifier = Modifier.size(16.dp), tint = CyberpunkTheme.Black)
                        }
                    }

                    Button(
                        onClick = {
                            isDeclining = true
                            scope.launch {
                                try {
                                    val result = apiService.declineFriendRequest(request.senderId)
                                    result.onSuccess {
                                        android.util.Log.d("FREETIME_RECEIVE", "Declined friend request from ${request.senderUsername}")
                                        onRequestRemoved()
                                    }
                                    result.onFailure { error ->
                                        android.util.Log.e("FREETIME_RECEIVE", "Failed to decline: ${error.message}")
                                        isDeclining = false
                                    }
                                } catch (e: Exception) {
                                    android.util.Log.e("FREETIME_RECEIVE", "Exception: ${e.message}")
                                    isDeclining = false
                                }
                            }
                        },
                        enabled = !isAccepting && !isDeclining,
                        modifier = Modifier.height(36.dp).widthIn(min = 56.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Color(0xFFFF0000).copy(alpha = 0.6f),
                            disabledContainerColor = Color(0xFFFF0000).copy(alpha = 0.25f)
                        ),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        if (isDeclining) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 1.5.dp,
                                color = CyberpunkTheme.White
                            )
                        } else {
                            Icon(Icons.Default.Close, null, modifier = Modifier.size(16.dp), tint = CyberpunkTheme.White)
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun SearchResultCard(
    user: UserData,
    isRequested: Boolean,
    isLoading: Boolean,
    undoSeconds: Int? = null,
    onSendRequest: () -> Unit,
    onCancelRequest: () -> Unit = {}
) {
    val context = LocalContext.current
    val apiService = remember { FreeTimeApiService(context) }
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 80.dp),
        colors = CardDefaults.cardColors(
            containerColor = Color(0xFF1A1A2E)
        ),
        border = BorderStroke(
            width = 1.5.dp,
            color = CyberpunkTheme.PrimaryPurple.copy(alpha = 0.3f)
        ),
        shape = RoundedCornerShape(12.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .background(CyberpunkTheme.PrimaryPurple.copy(alpha = 0.3f), shape = CircleShape)
                            .clip(CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        val resolvedAvatarUrl = apiService.resolveAvatarUrl(user.avatar)
                        if (!resolvedAvatarUrl.isNullOrEmpty() && resolvedAvatarUrl != "null") {
                            AsyncImage(
                                model = ImageRequest.Builder(LocalContext.current)
                                    .data(resolvedAvatarUrl)
                                    .crossfade(true)
                                    .build(),
                                contentDescription = stringResource(com.freetime.app.R.string.home_avatar_of_format, user.username),
                                modifier = Modifier.fillMaxSize().clip(CircleShape),
                                contentScale = ContentScale.Crop
                            )
                        } else {
                            Text(
                                user.username.firstOrNull()?.uppercase() ?: "?",
                                color = CyberpunkTheme.CyberCyan,
                                fontSize = 20.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }

                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(
                            user.name.ifEmpty { user.username },
                            color = getSearchResultUserColor(user.tags, user.isAdmin, user.isModerator, user.role),
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1
                        )
                        Text(
                            "@${user.username}",
                            color = getSearchResultUserColor(user.tags, user.isAdmin, user.isModerator, user.role),
                            fontSize = 11.sp,
                            maxLines = 1
                        )
                    }
                }

                Button(
                    onClick = if (undoSeconds != null) onCancelRequest else onSendRequest,
                    enabled = (!isRequested && !isLoading) || undoSeconds != null,
                    modifier = Modifier
                        .height(36.dp)
                        .clip(RoundedCornerShape(8.dp)),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = when {
                            undoSeconds != null -> Color(0xFF6B4040)
                            isRequested -> CyberpunkTheme.LightGray.copy(alpha = 0.3f)
                            else -> CyberpunkTheme.PrimaryPurple
                        },
                        disabledContainerColor = CyberpunkTheme.LightGray.copy(alpha = 0.2f)
                    ),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                ) {
                    if (isLoading) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            color = CyberpunkTheme.White,
                            strokeWidth = 2.dp
                        )
                    } else if (undoSeconds != null) {
                        Text(
                            stringResource(com.freetime.app.R.string.home_cancel_seconds_format, undoSeconds),
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            color = CyberpunkTheme.White
                        )
                    } else if (isRequested) {
                        Text(
                            stringResource(com.freetime.app.R.string.home_requested),
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            color = CyberpunkTheme.White
                        )
                    } else {
                        Text(
                            stringResource(com.freetime.app.R.string.home_add),
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            color = CyberpunkTheme.White
                        )
                    }
                }
            }

            if (user.bio.isNotEmpty()) {
                Text(
                    user.bio,
                    color = CyberpunkTheme.LightGray,
                    fontSize = 12.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 60.dp)
                )
            }

            if (user.tags.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 60.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    user.tags.take(5).forEach { tag ->
                        Surface(
                            modifier = Modifier
                                .clip(RoundedCornerShape(12.dp))
                                .background(CyberpunkTheme.PrimaryPurple.copy(alpha = 0.2f))
                                .border(
                                    width = 0.5.dp,
                                    color = CyberpunkTheme.PrimaryPurple.copy(alpha = 0.5f),
                                    shape = RoundedCornerShape(12.dp)
                                )
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                            color = Color.Transparent
                        ) {
                            Text(
                                text = "#$tag",
                                color = CyberpunkTheme.CyberCyan,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                            )
                        }
                    }
                    if (user.tags.size > 5) {
                        Surface(
                            modifier = Modifier
                                .clip(RoundedCornerShape(12.dp))
                                .background(CyberpunkTheme.PrimaryPurple.copy(alpha = 0.15f))
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                            color = Color.Transparent
                        ) {
                            Text(
                                text = "+${user.tags.size - 5}",
                                color = CyberpunkTheme.LightGray,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }
            }
        }
    }
}
