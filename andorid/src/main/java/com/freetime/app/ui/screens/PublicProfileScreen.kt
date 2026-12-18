package com.freetime.app.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import com.freetime.app.ui.components.telegram.Button
import com.freetime.app.ui.components.telegram.OutlinedButton
import com.freetime.app.ui.components.telegram.TextButton
import com.freetime.app.ui.components.telegram.IconButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.freetime.app.api.FreeTimeApiService
import com.freetime.app.api.BadgeDetail
import com.freetime.app.api.UserProfile
import com.freetime.app.ui.components.CyberpunkTheme
import com.freetime.app.data.local.ContactProfileCache
import com.freetime.app.data.local.ContactIdentityResolver
import com.freetime.app.data.local.SharedPreferencesHelper
import coil.compose.AsyncImage
import coil.request.ImageRequest
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// public profile view
fun getProfileNameColor(
    tags: List<String>,
    role: String? = null
): Color {
    return when {
        tags.contains("OWNER") -> Color(0xFFFF00FF)
        tags.contains("VIP") -> Color(0xFFFFFF00)
        tags.contains("BETA TESTER") -> Color(0xFF00FFFF)
        role?.uppercase() == "ADMIN" -> Color(0xFFFF0000)
        role?.uppercase() == "MODERATOR" -> Color(0xFFFF8C00)
        else -> CyberpunkTheme.White
    }
}

/** Reads the authoritative presence flag for the avatar dot. */
private suspend fun refreshPresence(
    userId: String,
    apiService: FreeTimeApiService,
    onResult: (Boolean) -> Unit
) {
    try {
        apiService.getUserStatus(userId)
            .onSuccess { statusMap ->
                onResult((statusMap["isOnline"] as? Boolean) ?: false)
            }
            .onFailure { error ->
                android.util.Log.w("PublicProfileScreen", "Could not refresh presence: ${error.message}")
                onResult(false)
            }
    } catch (e: Exception) {
        android.util.Log.w("PublicProfileScreen", "Could not refresh presence: ${e.message}")
        onResult(false)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PublicProfileScreen(
    userId: String,
    onBackClick: () -> Unit = {},
    onSendFriendRequest: (String) -> Unit = {}
) {
    val context = LocalContext.current
    val apiService = remember { FreeTimeApiService(context) }
    val scope = rememberCoroutineScope()
    val prefs = SharedPreferencesHelper(context)

    var displayName by remember { mutableStateOf("") }
    var username by remember { mutableStateOf("") }
    var bio by remember { mutableStateOf("") }
    var pronouns by remember { mutableStateOf("") }
    var avatar by remember { mutableStateOf<String?>(null) }
    var banner by remember { mutableStateOf<String?>(null) }
    var tags by remember { mutableStateOf(listOf<String>()) }
    var role by remember { mutableStateOf<String?>(null) }
    var badges by remember { mutableStateOf(listOf<BadgeDetail>()) }
    var isLoading by remember { mutableStateOf(true) }
    var isCurrentUser by remember { mutableStateOf(false) }
    var friendRequestSent by remember { mutableStateOf(false) }
    var isAlreadyFriend by remember { mutableStateOf(false) }
    // Presence is not part of the public-profile payload. Keep it separate and
    // default to offline so the avatar dot never claims "online" without proof.
    var isOnline by remember { mutableStateOf(false) }
    var showRemoveDialog by remember { mutableStateOf(false) }
    var isProcessingAction by remember { mutableStateOf(false) }

    LaunchedEffect(userId) {
        scope.launch {
            // Seed from the SharedPreferences identity cache; this works in the
            // enterprise tree too, where the Room profile cache is absent.
            val offlineIdentity = ContactIdentityResolver.resolve(context, userId)
            displayName = offlineIdentity.displayName
            username = offlineIdentity.username
            if (avatar.isNullOrBlank()) avatar = offlineIdentity.avatar

            // Show the last known profile first so offline viewing keeps every
            // saved profile field instead of immediately showing "not found".
            try {
                ContactProfileCache.get(context, userId)?.let { cached ->
                    displayName = cached.displayName.ifBlank { cached.username }
                        .takeIf { it.isNotBlank() } ?: displayName
                    username = cached.username.takeIf { it.isNotBlank() } ?: username
                    bio = cached.bio.ifBlank { bio }
                    pronouns = cached.pronouns.ifBlank { pronouns }
                    avatar = cached.avatar?.takeIf { it.isNotBlank() } ?: avatar
                    banner = cached.banner?.takeIf { it.isNotBlank() } ?: banner
                    tags = try {
                        com.google.gson.Gson().fromJson(cached.tags, Array<String>::class.java)?.toList() ?: emptyList()
                    } catch (_: Exception) {
                        emptyList()
                    }
                    role = cached.role.takeIf { it.isNotBlank() } ?: role
                    isLoading = false
                }
            } catch (e: Exception) {
                android.util.Log.w("PublicProfileScreen", "Could not load cached profile: ${e.message}")
            }

            try {
                val result = apiService.getPublicUserProfile(userId)
                result.onSuccess { profile ->
                    displayName = profile.displayName.ifBlank { displayName }
                    username = profile.username.ifBlank { username }
                    bio = profile.bio.ifBlank { bio }
                    pronouns = profile.pronouns.ifBlank { pronouns }
                    avatar = profile.avatar?.takeIf { it.isNotBlank() } ?: avatar
                    banner = profile.banner?.takeIf { it.isNotBlank() } ?: banner
                    tags = profile.tags.takeIf { it.isNotEmpty() } ?: tags
                    role = profile.role?.takeIf { it.isNotBlank() } ?: role
                    badges = profile.badges
                    isCurrentUser = profile.isCurrentUser
                }.onFailure {
                    val identity = ContactIdentityResolver.resolve(context, userId)
                    if (displayName.isBlank() || displayName == "Profile unavailable offline") {
                        displayName = identity.displayName
                    }
                    if (username.isBlank()) username = identity.username
                    if (avatar.isNullOrBlank()) avatar = identity.avatar
                }

                if (!isCurrentUser) {
                    try {
                        val token = prefs.getToken() ?: ""
                        val friendsResult = apiService.getFriends("Bearer $token")
                        friendsResult.onSuccess { friendsList ->
                            val friend = friendsList.firstOrNull { it.userId == userId }
                            isAlreadyFriend = friend != null
                            // Seed from the friends response for an immediate
                            // value; the status call below is authoritative.
                            if (friend != null) isOnline = friend.isOnline
                        }
                    } catch (e: Exception) {
                        android.util.Log.e("PublicProfileScreen", "Error checking friendship: ${e.message}")
                    }
                }

                // Authoritative presence comes from the status endpoint, which
                // also honours the target user's online-status privacy setting.
                refreshPresence(userId, apiService) { online -> isOnline = online }

                isLoading = false
            } catch (e: Exception) {
                isLoading = false
            }
        }
    }

    // Keep the dot in sync if the user stays on the profile while presence
    // changes, matching the private-chat header's 10-second poll.
    LaunchedEffect(userId) {
        while (true) {
            delay(10_000)
            refreshPresence(userId, apiService) { online -> isOnline = online }
        }
    }

    val removeFriend: () -> Unit = {
        isProcessingAction = true
        scope.launch {
            try {
                val token = prefs.getToken() ?: ""
                val deleteResponse = apiService.removeFriend(userId, "Bearer $token")
                if (deleteResponse.isSuccess) {
                    android.util.Log.d("PublicProfileScreen", "Friend removed successfully")
                    isAlreadyFriend = false
                    try {
                        val chatDeleteResponse = apiService.deleteChatHistory(userId)
                        android.util.Log.d("PublicProfileScreen", "Chat history deleted")
                    } catch (e: Exception) {
                        android.util.Log.e("PublicProfileScreen", "Error deleting chat: ${e.message}")
                    }
                    showRemoveDialog = false
                } else {
                    android.util.Log.e("PublicProfileScreen", "Failed to remove friend: ${deleteResponse.exceptionOrNull()?.message}")
                }
            } catch (e: Exception) {
                android.util.Log.e("PublicProfileScreen", "Error removing friend: ${e.message}")
            } finally {
                isProcessingAction = false
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(CyberpunkTheme.DarkBlack)
    ) {
        Column(
            modifier = Modifier.fillMaxSize()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onBackClick) {
                    Icon(
                        Icons.Filled.ArrowBack,
                        contentDescription = stringResource(com.freetime.app.R.string.home_back),
                        tint = CyberpunkTheme.White,
                        modifier = Modifier.size(24.dp)
                    )
                }

                Text(
                    stringResource(com.freetime.app.R.string.home_profile_title),
                    style = MaterialTheme.typography.headlineSmall,
                    color = CyberpunkTheme.White,
                    fontWeight = FontWeight.Bold
                )

                Spacer(modifier = Modifier.width(40.dp))
            }

            if (!isLoading) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    val bannerColor = when {
                        tags.contains("OWNER") -> Color(0xFFFF00FF)
                        tags.contains("VIP") -> Color(0xFFFFFF00)
                        tags.contains("BETA TESTER") -> Color(0xFF00FFFF)
                        role?.uppercase() == "ADMIN" -> Color(0xFFFF0000)
                        role?.uppercase() == "MODERATOR" -> Color(0xFFFF8C00)
                        else -> CyberpunkTheme.PrimaryPurple
                    }

                    val resolvedBannerUrl = if (!banner.isNullOrEmpty()) {
                        apiService.resolveAvatarUrl(banner)
                    } else null

                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(140.dp)
                            .clip(RoundedCornerShape(12.dp))
                    ) {
                        if (!resolvedBannerUrl.isNullOrEmpty()) {
                            AsyncImage(
                                model = ImageRequest.Builder(LocalContext.current)
                                    .data(resolvedBannerUrl)
                                    .crossfade(true)
                                    .build(),
                                contentDescription = stringResource(com.freetime.app.R.string.home_profile_banner),
                                modifier = Modifier.fillMaxSize(),
                                contentScale = ContentScale.Crop
                            )
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .background(
                                        Brush.verticalGradient(
                                            colors = listOf(
                                                Color.Transparent,
                                                Color.Black.copy(alpha = 0.4f)
                                            )
                                        )
                                    )
                            )
                        } else {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .background(
                                        Brush.verticalGradient(
                                            colors = listOf(
                                                bannerColor.copy(alpha = 0.7f),
                                                bannerColor.copy(alpha = 0.15f)
                                            )
                                        )
                                    )
                            )
                        }
                    }

                    Box(
                        modifier = Modifier
                            .offset(y = (-50).dp)
                            .padding(start = 12.dp)
                    ) {
                        val resolvedAvatarUrl = apiService.resolveAvatarUrl(avatar)

                        if (!resolvedAvatarUrl.isNullOrEmpty()) {
                            AsyncImage(
                                model = ImageRequest.Builder(LocalContext.current)
                                    .data(resolvedAvatarUrl)
                                    .crossfade(true)
                                    .build(),
                                contentDescription = stringResource(com.freetime.app.R.string.home_user_avatar),
                                modifier = Modifier
                                    .size(96.dp)
                                    .clip(CircleShape)
                                    .border(4.dp, CyberpunkTheme.DarkBlack, CircleShape),
                                contentScale = ContentScale.Crop
                            )
                        } else {
                            Box(
                                modifier = Modifier
                                    .size(96.dp)
                                    .background(
                                        color = bannerColor,
                                        shape = CircleShape
                                    )
                                    .clip(CircleShape)
                                    .border(4.dp, CyberpunkTheme.DarkBlack, CircleShape),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    (displayName.ifEmpty { "U" }).firstOrNull()?.uppercaseChar()?.toString() ?: "U",
                                    fontSize = 40.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = CyberpunkTheme.White
                                )
                            }
                        }

                        if (isAlreadyFriend || isCurrentUser) {
                            val statusColor = if (isOnline) Color(0xFF00FF88) else CyberpunkTheme.GhostGray
                            // Small ring on the lower-right edge of the 96dp avatar,
                            // proportional to the picture instead of covering it.
                            Surface(
                                modifier = Modifier
                                    .align(Alignment.BottomEnd)
                                    .offset(x = 2.dp, y = 2.dp),
                                shape = CircleShape,
                                color = CyberpunkTheme.DarkBlack
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(16.dp)
                                        .padding(3.dp)
                                        .background(statusColor, CircleShape)
                                )
                            }
                        }
                    }

                    val userFallback = stringResource(com.freetime.app.R.string.home_user)
                    val unknownFallback = stringResource(com.freetime.app.R.string.home_unknown)
                    Column(
                        modifier = Modifier.offset(y = (-36).dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                displayName.ifEmpty { userFallback },
                                fontSize = 24.sp,
                                fontWeight = FontWeight.ExtraBold,
                                color = getProfileNameColor(tags, role),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false)
                            )
                            if (pronouns.isNotEmpty()) {
                                Surface(
                                    shape = RoundedCornerShape(6.dp),
                                    color = CyberpunkTheme.DarkGray,
                                    modifier = Modifier.wrapContentWidth()
                                ) {
                                    Text(
                                        pronouns,
                                        fontSize = 11.sp,
                                        color = CyberpunkTheme.LightGray,
                                        fontWeight = FontWeight.Medium,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                    )
                                }
                            }
                        }

                        Text(
                            "@${username.ifEmpty { unknownFallback }}",
                            fontSize = 14.sp,
                            color = CyberpunkTheme.LightGray,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .padding(top = 2.dp)
                                .fillMaxWidth()
                        )

                        if (tags.isNotEmpty()) {
                            FlowRow(
                                modifier = Modifier
                                    .padding(top = 8.dp)
                                    .fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                tags.take(5).forEach { tag ->
                                    val tagColor = when (tag.uppercase()) {
                                        "OWNER" -> Color(0xFFFF00FF)
                                        "VIP" -> Color(0xFFFFFF00)
                                        "BETA TESTER" -> Color(0xFF00FFFF)
                                        else -> CyberpunkTheme.PrimaryPurple
                                    }
                                    Surface(
                                        shape = RoundedCornerShape(6.dp),
                                        color = tagColor.copy(alpha = 0.2f)
                                    ) {
                                        Text(
                                            "#$tag",
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = tagColor,
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }

                    HorizontalDivider(color = CyberpunkTheme.DarkGray, thickness = 2.dp)

                    if (bio.isNotEmpty()) {
                        Column {
                            Text(
                                stringResource(com.freetime.app.R.string.home_about_me),
                                fontSize = 11.sp,
                                fontWeight = FontWeight.ExtraBold,
                                color = CyberpunkTheme.LightGray,
                                letterSpacing = 1.sp,
                                modifier = Modifier.padding(bottom = 8.dp)
                            )
                            Surface(
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(10.dp),
                                color = CyberpunkTheme.DarkGray.copy(alpha = 0.5f)
                            ) {
                                Text(
                                    bio,
                                    fontSize = 14.sp,
                                    color = CyberpunkTheme.White,
                                    modifier = Modifier.padding(14.dp),
                                    lineHeight = 20.sp
                                )
                            }
                        }
                    }

                    if (badges.isNotEmpty()) {
                        Column {
                            Text(
                                stringResource(com.freetime.app.R.string.home_badges),
                                fontSize = 11.sp,
                                fontWeight = FontWeight.ExtraBold,
                                color = CyberpunkTheme.LightGray,
                                letterSpacing = 1.sp,
                                modifier = Modifier.padding(bottom = 8.dp)
                            )
                            Surface(
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(10.dp),
                                color = CyberpunkTheme.DarkGray.copy(alpha = 0.5f)
                            ) {
                                BadgesGrid(badges = badges)
                            }
                        }
                    }

                    if (!isCurrentUser) {
                        when {
                            isAlreadyFriend -> {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    OutlinedButton(
                                        onClick = { showRemoveDialog = true },
                                        modifier = Modifier.weight(1f),
                                        enabled = !isProcessingAction,
                                        border = BorderStroke(1.dp, Color(0xFFFF6B6B).copy(alpha = 0.6f)),
                                        colors = ButtonDefaults.outlinedButtonColors(contentColor = Color(0xFFFF6B6B))
                                    ) {
                                        Icon(Icons.Filled.PersonRemove, contentDescription = null, modifier = Modifier.size(18.dp))
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text(stringResource(com.freetime.app.R.string.home_remove_friend), fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                    }
                                }
                            }
                            friendRequestSent -> {
                                Button(
                                    onClick = {},
                                    modifier = Modifier.fillMaxWidth(),
                                    enabled = false,
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = Color(0xFF4CAF50),
                                        disabledContainerColor = Color(0xFF4CAF50)
                                    )
                                ) {
                                    Icon(Icons.Filled.Check, contentDescription = null)
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(stringResource(com.freetime.app.R.string.home_request_sent), fontWeight = FontWeight.Bold)
                                }
                            }
                            else -> {
                                Button(
                                    onClick = {
                                        friendRequestSent = true
                                        onSendFriendRequest(userId)
                                    },
                                    modifier = Modifier.fillMaxWidth(),
                                    colors = ButtonDefaults.buttonColors(containerColor = CyberpunkTheme.PrimaryPurple)
                                ) {
                                    Icon(Icons.Filled.PersonAdd, contentDescription = null)
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(stringResource(com.freetime.app.R.string.home_send_friend_request), fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(16.dp))
                }
            }
        }

        if (showRemoveDialog) {
            AlertDialog(
                onDismissRequest = { showRemoveDialog = false },
                title = { Text(stringResource(com.freetime.app.R.string.home_remove_friend)) },
                text = { Text(stringResource(com.freetime.app.R.string.home_remove_friend_confirm_format, displayName)) },
                dismissButton = {
                    TextButton(onClick = { showRemoveDialog = false }, enabled = !isProcessingAction) {
                        Text(stringResource(com.freetime.app.R.string.home_cancel))
                    }
                },
                confirmButton = {
                    TextButton(onClick = removeFriend, enabled = !isProcessingAction) {
                        Text(stringResource(com.freetime.app.R.string.home_remove), color = Color(0xFFFF6B6B))
                    }
                }
            )
        }

        if (isLoading) {
            CircularProgressIndicator(
                modifier = Modifier.align(Alignment.Center),
                color = CyberpunkTheme.PrimaryPurple
            )
        }
    }
}

@Composable
fun BadgesGrid(badges: List<BadgeDetail>) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(16.dp)
    ) {
        var rows = (badges.size + 3) / 4

        repeat(rows) { rowIndex ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = if (rowIndex < rows - 1) 12.dp else 0.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                repeat(4) { colIndex ->
                    val badgeIndex = rowIndex * 4 + colIndex
                    if (badgeIndex < badges.size) {
                        BadgeItem(badges[badgeIndex])
                    } else {
                        Spacer(modifier = Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

@Composable
fun BadgeItem(badge: BadgeDetail) {
    val badgeColor = try {
        Color(android.graphics.Color.parseColor(badge.color))
    } catch (e: Exception) {
        CyberpunkTheme.PrimaryPurple
    }

    Surface(
        modifier = Modifier
            .size(60.dp)
            .clip(RoundedCornerShape(8.dp)),
        color = badgeColor.copy(alpha = 0.2f),
        border = BorderStroke(1.dp, badgeColor)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(4.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Text(
                badge.icon,
                fontSize = 24.sp
            )
            Text(
                badge.name.take(3),
                fontSize = 8.sp,
                color = CyberpunkTheme.White,
                maxLines = 1
            )
        }
    }
}
