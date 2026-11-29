package com.freetime.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Reply
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.EmojiEmotions
import androidx.compose.material.icons.filled.Forward
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Phone
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Send
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import com.freetime.app.ui.components.telegram.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.freetime.app.ui.theme.DarkBlack
import com.freetime.app.ui.theme.DarkCard
import com.freetime.app.ui.theme.PrimaryMagenta
import com.freetime.app.ui.theme.SecondaryMagenta
import com.freetime.app.ui.theme.SuccessGreen
import com.freetime.app.ui.theme.White

// Enhanced chat screen: a richer message UI with reactions, replies, pinning,
// search and context menu actions. Not wired into navigation (feature parity
// with the installed APK where this screen is reachable via a chat settings
// entry point that is not exposed in the top-level nav graph).

@Composable
fun EnhancedChatScreen(
    chatName: String,
    chatAvatar: String,
    onNavigateBack: () -> Unit,
    onCall: () -> Unit,
    onVideo: () -> Unit
) {
    var messageText by remember { mutableStateOf("") }
    var isSearching by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    var selectedMessage by remember { mutableStateOf<String?>(null) }
    val messages = remember { mutableStateListOf<EnhancedMessage>() }
    val pinnedMessage = remember { mutableStateOf<EnhancedMessage?>(null) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(DarkBlack)
    ) {
        EnhancedChatHeader(
            chatName = chatName,
            isOnline = true,
            unreadCount = 0,
            isSearching = isSearching,
            onNavigateBack = onNavigateBack,
            onCall = onCall,
            onVideo = onVideo,
            onSearch = { isSearching = !isSearching }
        )

        if (isSearching) {
            EnhancedChatInput(
                messageText = searchQuery,
                onMessageChange = { searchQuery = it },
                onSendClick = { isSearching = false },
                onAttachClick = {},
                onEmojiClick = {},
                onVoiceRecord = {},
                hasReply = false
            )
        }

        val pinned = pinnedMessage.value
        if (pinned != null) {
            PinnedMessageBanner(
                message = pinned,
                onDismiss = { pinnedMessage.value = null },
                onOpen = { selectedMessage = pinned.id }
            )
        }

        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .weight(1f)
        ) {
            items(messages, key = { it.id }) { msg ->
                val isSelected = selectedMessage == msg.id
                EnhancedMessageBubble(
                    message = msg,
                    isSelected = isSelected,
                    onLongPress = { selectedMessage = msg.id },
                    onReplyClick = {},
                    onReaction = { emoji ->
                        val idx = messages.indexOfFirst { it.id == msg.id }
                        if (idx >= 0) {
                            val current = messages[idx].reactions
                            messages[idx] = messages[idx].copy(
                                reactions = current + (emoji to (current[emoji] ?: 0) + 1)
                            )
                        }
                    }
                )
            }
        }

        EnhancedChatInput(
            messageText = messageText,
            onMessageChange = { messageText = it },
            onSendClick = {
                if (messageText.isNotBlank()) {
                    messages.add(
                        EnhancedMessage(
                            id = System.nanoTime().toString(),
                            content = messageText,
                            senderName = "Me",
                            senderAvatar = "",
                            isSender = true,
                            timestamp = System.currentTimeMillis().toString()
                        )
                    )
                    messageText = ""
                }
            },
            onAttachClick = {},
            onEmojiClick = {},
            onVoiceRecord = {},
            hasReply = false
        )
    }
}

@Composable
fun EnhancedChatHeader(
    chatName: String,
    isOnline: Boolean,
    unreadCount: Int,
    isSearching: Boolean,
    onNavigateBack: () -> Unit,
    onCall: () -> Unit,
    onVideo: () -> Unit,
    onSearch: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconButton(onClick = onNavigateBack) {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                contentDescription = "Back",
                tint = White
            )
        }
        Column(
            modifier = Modifier
                .padding(start = 8.dp)
                .weight(1f)
        ) {
            Text(text = chatName, color = White, fontSize = 19.sp, fontWeight = FontWeight.Bold)
            Text(
                text = if (isOnline) "Online" else "Offline",
                color = if (isOnline) SuccessGreen else White.copy(alpha = 0.5f),
                fontSize = 12.sp
            )
        }
        if (unreadCount > 0) {
            Box(
                modifier = Modifier
                    .padding(end = 8.dp)
                    .clip(CircleShape)
                    .background(SecondaryMagenta)
                    .padding(horizontal = 8.dp, vertical = 2.dp)
            ) {
                Text(text = "$unreadCount", color = White, fontSize = 12.sp)
            }
        }
        IconButton(onClick = onSearch) {
            Icon(
                imageVector = Icons.Filled.Search,
                contentDescription = "Search",
                tint = if (isSearching) PrimaryMagenta else White
            )
        }
        IconButton(onClick = onCall) {
            Icon(imageVector = Icons.Filled.Phone, contentDescription = "Voice call", tint = White)
        }
        IconButton(onClick = onVideo) {
            Icon(imageVector = Icons.Filled.Videocam, contentDescription = "Video call", tint = White)
        }
    }
}

@Composable
fun EnhancedChatInput(
    messageText: String,
    onMessageChange: (String) -> Unit,
    onSendClick: () -> Unit,
    onAttachClick: () -> Unit,
    onEmojiClick: () -> Unit,
    onVoiceRecord: () -> Unit,
    hasReply: Boolean
) {
    Surface(color = DarkCard) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onAttachClick) {
                Icon(
                    imageVector = Icons.Filled.AttachFile,
                    contentDescription = "Attach",
                    tint = White.copy(alpha = 0.7f)
                )
            }
            Box(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(22.dp))
                    .background(Color.White.copy(alpha = 0.08f))
                    .padding(horizontal = 14.dp, vertical = 9.dp)
            ) {
                if (messageText.isEmpty()) {
                    Text(
                        text = "Type a message...",
                        color = White.copy(alpha = 0.4f),
                        fontSize = 14.sp
                    )
                }
                BasicTextField(
                    value = messageText,
                    onValueChange = onMessageChange,
                    singleLine = false,
                    textStyle = androidx.compose.ui.text.TextStyle(color = White, fontSize = 14.sp)
                )
            }
            IconButton(onClick = onEmojiClick) {
                Icon(
                    imageVector = Icons.Filled.EmojiEmotions,
                    contentDescription = "Emoji",
                    tint = White.copy(alpha = 0.7f)
                )
            }
            if (messageText.isBlank()) {
                IconButton(onClick = onVoiceRecord) {
                    Icon(
                        imageVector = Icons.Filled.Mic,
                        contentDescription = "Record",
                        tint = White.copy(alpha = 0.7f)
                    )
                }
            } else {
                IconButton(onClick = onSendClick) {
                    Icon(
                        imageVector = Icons.Filled.Send,
                        contentDescription = "Send",
                        tint = PrimaryMagenta
                    )
                }
            }
        }
    }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun EnhancedMessageBubble(
    message: EnhancedMessage,
    isSelected: Boolean,
    onLongPress: () -> Unit,
    onReplyClick: () -> Unit,
    onReaction: (String) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp),
        horizontalAlignment = if (message.isSender) Alignment.End else Alignment.Start
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth(if (message.isSender) 0.78f else 0.78f)
                .combinedClickable(
                    onClick = { if (isSelected) onReplyClick() },
                    onLongClick = onLongPress
                ),
            color = if (message.isSender) SecondaryMagenta.copy(alpha = 0.85f) else DarkCard,
            shape = RoundedCornerShape(
                topStart = 16.dp,
                topEnd = 16.dp,
                bottomStart = if (message.isSender) 16.dp else 4.dp,
                bottomEnd = if (message.isSender) 4.dp else 16.dp
            )
        ) {
            Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                if (!message.isSender) {
                    Text(
                        text = message.senderName,
                        color = PrimaryMagenta,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Spacer(Modifier.height(2.dp))
                }
                message.replyTo?.let { replyTo ->
                    Text(
                        text = "Replying to: $replyTo",
                        color = White.copy(alpha = 0.5f),
                        fontSize = 12.sp
                    )
                    Spacer(Modifier.height(2.dp))
                }
                Text(text = message.content, color = White, fontSize = 15.sp)
                Spacer(Modifier.height(4.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    message.reactions.forEach { (emoji, count) ->
                        ReactionBubble(emoji = emoji, count = count)
                    }
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = if (message.isEdited) "edited \u2022 " else "",
                        color = White.copy(alpha = 0.4f),
                        fontSize = 10.sp
                    )
                    Text(
                        text = message.status,
                        color = White.copy(alpha = 0.4f),
                        fontSize = 10.sp
                    )
                }
            }
        }
    }
}

@Composable
fun ReactionBubble(
    emoji: String,
    count: Int
) {
    Surface(
        color = Color.White.copy(alpha = 0.12f),
        shape = RoundedCornerShape(10.dp)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(text = emoji, fontSize = 12.sp)
            Spacer(Modifier.width(4.dp))
            Text(text = "$count", color = White, fontSize = 11.sp)
        }
    }
}

@Composable
fun PinnedMessageBanner(
    message: EnhancedMessage,
    onDismiss: () -> Unit,
    onOpen: () -> Unit
) {
    Surface(color = PrimaryMagenta.copy(alpha = 0.15f)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onOpen)
                .padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Filled.PushPin,
                contentDescription = null,
                tint = PrimaryMagenta,
                modifier = Modifier.size(18.dp)
            )
            Column(modifier = Modifier.padding(start = 10.dp).weight(1f)) {
                Text(text = "Pinned message", color = PrimaryMagenta, fontSize = 12.sp)
                Text(
                    text = message.content.take(60),
                    color = White.copy(alpha = 0.8f),
                    fontSize = 13.sp,
                    maxLines = 1
                )
            }
            IconButton(onClick = onDismiss) {
                Icon(
                    imageVector = Icons.Filled.Delete,
                    contentDescription = "Unpin",
                    tint = White.copy(alpha = 0.6f),
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}

@Composable
fun MessageContextMenu(
    message: EnhancedMessage,
    onDismiss: () -> Unit,
    onReply: () -> Unit,
    onForward: () -> Unit,
    onPin: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    DropdownMenu(expanded = true, onDismissRequest = onDismiss) {
        DropdownMenuItem(
            text = { Text("Reply") },
            leadingIcon = { Icon(Icons.AutoMirrored.Filled.Reply, null) },
            onClick = onReply
        )
        DropdownMenuItem(
            text = { Text("Forward") },
            leadingIcon = { Icon(Icons.Filled.Forward, null) },
            onClick = onForward
        )
        DropdownMenuItem(
            text = { Text(if (message.isPinned) "Unpin" else "Pin") },
            leadingIcon = { Icon(Icons.Filled.PushPin, null) },
            onClick = onPin
        )
        if (message.isSender) {
            DropdownMenuItem(
                text = { Text("Edit") },
                leadingIcon = { Icon(Icons.Filled.Edit, null) },
                onClick = onEdit
            )
            DropdownMenuItem(
                text = { Text("Delete") },
                leadingIcon = { Icon(Icons.Filled.Delete, null) },
                onClick = onDelete
            )
        }
    }
}

@Composable
fun ContextMenuItem(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    tint: Color = White
) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(imageVector = icon, contentDescription = label, tint = tint, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(12.dp))
        Text(text = label, color = tint, fontSize = 14.sp)
    }
}

@Composable
fun EmojiReactionPicker(onEmojiSelected: (String) -> Unit) {
    val emojis = listOf("\uD83D\uDE00", "\uD83D\uDE42", "\uD83D\uDE2E", "\u2764\uFE0F", "\uD83D\uDC4D", "\uD83D\uDC4E", "\uD83D\uDE02", "\uD83D\uDE20")
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(DarkCard)
            .padding(vertical = 10.dp),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically
    ) {
        emojis.forEach { emoji ->
            Text(
                text = emoji,
                fontSize = 22.sp,
                modifier = Modifier.clickable { onEmojiSelected(emoji) }
            )
        }
    }
}

@Composable
fun EmptySearchResult(query: String) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(40.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(text = "No results", color = White, fontSize = 16.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(6.dp))
        Text(
            text = "Nothing found for \"$query\"",
            color = White.copy(alpha = 0.6f),
            fontSize = 13.sp
        )
    }
}