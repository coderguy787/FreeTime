package com.freetime.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Chat
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.EmojiEvents
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Group
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.NotificationsOff
import androidx.compose.material.icons.filled.Phone
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Verified
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import com.freetime.app.ui.components.telegram.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import com.freetime.app.ui.components.telegram.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.freetime.app.api.BadgeDetail
import com.freetime.app.ui.theme.DarkBlack
import com.freetime.app.ui.theme.DarkCard
import com.freetime.app.ui.theme.ErrorRed
import com.freetime.app.ui.theme.PrimaryMagenta
import com.freetime.app.ui.theme.SecondaryMagenta
import com.freetime.app.ui.theme.SuccessGreen
import com.freetime.app.ui.theme.WarningOrange
import com.freetime.app.ui.theme.White

// Profile detail screen with stats, privacy controls and badge collection.
// Not wired into navigation (present for parity with the installed APK, where
// the screen is opened from the profile card overflow menu).

@Composable
fun UserProfileScreen(
    profile: UserProfile,
    onNavigateBack: () -> Unit,
    onCall: () -> Unit,
    onVideo: () -> Unit,
    onMessage: () -> Unit
) {
    var isBlocked by remember { mutableStateOf(profile.isBlocked) }
    var isMuted by remember { mutableStateOf(profile.isMuted) }
    var showBlockDialog by remember { mutableStateOf(false) }
    var expandedSection by remember { mutableStateOf("stats") }
    val userBadges = remember { mutableListOf<BadgeDetail>() }
    var isLoadingBadges by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(DarkBlack)
            .verticalScroll(rememberScrollState())
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onNavigateBack) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "Back",
                    tint = White
                )
            }
            Text(text = "Profile", color = White, fontSize = 20.sp, fontWeight = FontWeight.Bold)
        }

        // Header card
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            color = DarkCard,
            shape = RoundedCornerShape(20.dp)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(20.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Box(
                    modifier = Modifier
                        .size(96.dp)
                        .background(profile.avatarColor.copy(alpha = 0.25f), CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = profile.name.take(2).uppercase(),
                        color = profile.avatarColor,
                        fontSize = 34.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
                Spacer(Modifier.height(12.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = profile.name,
                        color = White,
                        fontSize = 22.sp,
                        fontWeight = FontWeight.Bold
                    )
                    if (profile.isVerified) {
                        Spacer(Modifier.width(6.dp))
                        Icon(
                            imageVector = Icons.Filled.Verified,
                            contentDescription = "Verified",
                            tint = PrimaryMagenta,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
                Text(
                    text = "@${profile.username}",
                    color = White.copy(alpha = 0.6f),
                    fontSize = 14.sp
                )
                Spacer(Modifier.height(8.dp))
                StatusItem(
                    status = profile.status.ifBlank { "Active" },
                    label = profile.lastSeen.ifBlank { "Last seen recently" },
                    icon = Icons.Filled.Star,
                    iconTint = SuccessGreen
                )
                if (profile.bio.isNotBlank()) {
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = profile.bio,
                        color = White.copy(alpha = 0.8f),
                        fontSize = 14.sp,
                        textAlign = TextAlign.Center
                    )
                }
            }
        }

        // Action buttons
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 16.dp),
            horizontalArrangement = Arrangement.SpaceEvenly
        ) {
            ActionButton(icon = Icons.Filled.Phone, label = "Call", onClick = onCall)
            ActionButton(icon = Icons.Filled.Videocam, label = "Video", onClick = onVideo)
            ActionButton(icon = Icons.Filled.Chat, label = "Message", onClick = onMessage)
            ActionButton(icon = Icons.Filled.Share, label = "Share", onClick = {})
        }

        // Stats section
        ExpandableSection(
            title = "Statistics",
            isExpanded = expandedSection == "stats",
            onToggle = { expandedSection = if (expandedSection == "stats") "" else "stats" }
        ) {
            StatisticItem(
                value = "${profile.sharedChats}",
                label = "Shared chats",
                icon = Icons.Filled.Chat
            )
            StatisticItem(
                value = "${profile.totalMessages}",
                label = "Messages",
                icon = Icons.Filled.Edit
            )
            StatisticItem(
                value = "${profile.commonGroups}",
                label = "Common groups",
                icon = Icons.Filled.Group
            )
        }

        // Badges section
        ExpandableSection(
            title = "Badges (${userBadges.size})",
            isExpanded = expandedSection == "badges",
            onToggle = { expandedSection = if (expandedSection == "badges") "" else "badges" }
        ) {
            if (isLoadingBadges) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(20.dp),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator(color = PrimaryMagenta, modifier = Modifier.size(26.dp))
                }
            } else if (userBadges.isEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {},
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Filled.EmojiEvents,
                        contentDescription = null,
                        tint = WarningOrange
                    )
                    Spacer(Modifier.width(12.dp))
                    Column {
                        Text("No badges yet", color = White, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                        Text(
                            "Earn badges by staying active",
                            color = White.copy(alpha = 0.55f),
                            fontSize = 12.sp
                        )
                    }
                }
            } else {
                userBadges.forEach { badge ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Filled.EmojiEvents,
                            contentDescription = null,
                            tint = PrimaryMagenta
                        )
                        Spacer(Modifier.width(12.dp))
                        Column {
                            Text(badge.name, color = White, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                            Text(
                                badge.description,
                                color = White.copy(alpha = 0.55f),
                                fontSize = 12.sp
                            )
                        }
                    }
                }
            }
        }

        // Privacy section
        ExpandableSection(
            title = "Privacy",
            isExpanded = expandedSection == "privacy",
            onToggle = { expandedSection = if (expandedSection == "privacy") "" else "privacy" }
        ) {
            PrivacyOption(
                label = if (isMuted) "Unmute notifications" else "Mute notifications",
                enabled = isMuted,
                onChange = { isMuted = it }
            )
            SettingToggle(
                title = "Block User",
                subtitle = if (isBlocked) "This user is blocked" else "Stop this user from contacting you",
                isEnabled = isBlocked,
                onChange = {
                    isBlocked = it
                    if (it) showBlockDialog = true
                },
                icon = Icons.Filled.Block,
                dangerTint = true
            )
            SettingToggle(
                title = "Hide Online Status",
                subtitle = "Don't show when you're active",
                isEnabled = false,
                onChange = {},
                icon = Icons.Filled.VisibilityOff,
                dangerTint = false
            )
        }

        InfoSection(title = "About") {
            StatusItem(
                status = "FreeTime",
                label = "End-to-end encrypted messaging",
                icon = Icons.Filled.Lock,
                iconTint = PrimaryMagenta
            )
        }

        Spacer(Modifier.height(24.dp))
    }

    if (showBlockDialog) {
        AlertDialog(
            onDismissRequest = { showBlockDialog = false },
            containerColor = DarkCard,
            title = { Text("Block ${profile.name}?", color = White, fontSize = 18.sp) },
            text = {
                Text(
                    "They will not be able to message or call you, and you will not appear in their chats.",
                    color = White.copy(alpha = 0.8f),
                    fontSize = 14.sp
                )
            },
            confirmButton = {
                TextButton(onClick = { showBlockDialog = false }) {
                    Text("Block", color = ErrorRed, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = {
                    isBlocked = false
                    showBlockDialog = false
                }) {
                    Text("Cancel", color = White.copy(alpha = 0.7f))
                }
            }
        )
    }
}

@Composable
fun ActionButton(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tint: Color = SecondaryMagenta
) {
    Column(
        modifier = modifier.clickable(onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Box(
            modifier = Modifier
                .size(52.dp)
                .background(tint.copy(alpha = 0.18f), CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Icon(imageVector = icon, contentDescription = label, tint = tint, modifier = Modifier.size(24.dp))
        }
        Text(text = label, color = White.copy(alpha = 0.75f), fontSize = 12.sp)
    }
}

@Composable
fun ExpandableSection(
    title: String,
    isExpanded: Boolean,
    onToggle: () -> Unit,
    content: @Composable ColumnScope.() -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp),
        color = DarkCard,
        shape = RoundedCornerShape(16.dp)
    ) {
        Column {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onToggle)
                    .padding(16.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = title,
                    color = White,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f)
                )
                Icon(
                    imageVector = if (isExpanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                    contentDescription = if (isExpanded) "Collapse" else "Expand",
                    tint = White.copy(alpha = 0.6f)
                )
            }
            if (isExpanded) {
                Column(modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                    content()
                }
            }
        }
    }
}

@Composable
fun InfoSection(
    title: String,
    content: @Composable ColumnScope.() -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp),
        color = DarkCard,
        shape = RoundedCornerShape(16.dp)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(text = title, color = White, fontSize = 16.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(10.dp))
            content()
        }
    }
}

@Composable
fun PrivacyOption(
    label: String,
    enabled: Boolean,
    onChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            color = White.copy(alpha = 0.85f),
            fontSize = 14.sp,
            modifier = Modifier.weight(1f)
        )
        Switch(
            checked = enabled,
            onCheckedChange = onChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = White,
                checkedTrackColor = PrimaryMagenta
            )
        )
    }
}

@Composable
fun SettingToggle(
    title: String,
    subtitle: String,
    isEnabled: Boolean,
    onChange: (Boolean) -> Unit,
    icon: ImageVector,
    dangerTint: Boolean
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (dangerTint) ErrorRed else PrimaryMagenta
        )
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                color = if (dangerTint && isEnabled) ErrorRed else White.copy(alpha = 0.9f),
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium
            )
            Text(
                text = subtitle,
                color = White.copy(alpha = 0.55f),
                fontSize = 12.sp
            )
        }
        Switch(
            checked = isEnabled,
            onCheckedChange = onChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = White,
                checkedTrackColor = if (dangerTint) ErrorRed else PrimaryMagenta
            )
        )
    }
}

@Composable
fun ColumnScope.StatisticItem(
    value: String,
    label: String,
    icon: ImageVector
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(imageVector = icon, contentDescription = null, tint = PrimaryMagenta)
        Spacer(Modifier.width(14.dp))
        Text(
            text = value,
            color = White,
            fontSize = 16.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.width(60.dp)
        )
        Text(
            text = label,
            color = White.copy(alpha = 0.7f),
            fontSize = 14.sp
        )
    }
}

@Composable
fun ColumnScope.StatusItem(
    status: String,
    label: String,
    icon: ImageVector,
    iconTint: Color
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(imageVector = icon, contentDescription = null, tint = iconTint, modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(8.dp))
        Text(
            text = status,
            color = White.copy(alpha = 0.85f),
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium
        )
        Spacer(Modifier.width(10.dp))
        Text(text = "\u2022 $label", color = White.copy(alpha = 0.5f), fontSize = 12.sp)
    }
}