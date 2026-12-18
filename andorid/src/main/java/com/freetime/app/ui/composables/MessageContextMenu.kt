package com.freetime.app.ui.composables

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.automirrored.filled.Reply
import androidx.compose.material.icons.automirrored.filled.Forward
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.res.stringResource
import com.freetime.app.ui.theme.CyberpunkTheme

@Composable
fun MessageContextMenu(
    messageId: String,
    messageText: String,
    isOwnMessage: Boolean,
    showMenu: Boolean,
    onDismiss: () -> Unit,
    onCopy: () -> Unit,
    onDelete: () -> Unit,
    onReact: (emoji: String) -> Unit,
    onReply: () -> Unit,
    onEdit: () -> Unit,
    onForward: () -> Unit = {},
    onSelect: () -> Unit = {},
    currentReactions: Map<String, List<String>> = emptyMap(),
    hasPublicMedia: Boolean = false,
    onDownload: () -> Unit = {}
) {
    if (!showMenu) return

    val quickEmojis = listOf("\uD83D\uDC4D", "\u2764\uFE0F", "\uD83D\uDE02", "\uD83D\uDE2E", "\uD83D\uDE22", "\uD83D\uDD25", "\uD83D\uDC4C", "\uD83C\uDF89")

    AnimatedVisibility(
        visible = showMenu,
        enter = fadeIn(tween(150)) + scaleIn(tween(200), initialScale = 0.92f),
        exit = fadeOut(tween(120)) + scaleOut(tween(150), targetScale = 0.92f)
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.5f))
                .clickable { onDismiss() },
            contentAlignment = Alignment.Center
        ) {
            Surface(
                modifier = Modifier
                    .widthIn(max = 340.dp)
                    .clickable {  },
                shape = RoundedCornerShape(20.dp),
                color = Color(0xFF1E1E30),
                shadowElevation = 16.dp,
                tonalElevation = 8.dp
            ) {
                Column(
                    modifier = Modifier.padding(6.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    if (messageText.isNotEmpty()) {
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                            shape = RoundedCornerShape(12.dp),
                            color = Color(0xFF2A2A40)
                        ) {
                            Row(
                                modifier = Modifier.padding(10.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.Top
                            ) {
                                Box(
                                    modifier = Modifier
                                        .width(3.dp)
                                        .height(32.dp)
                                        .clip(RoundedCornerShape(2.dp))
                                        .background(CyberpunkTheme.CyberCyan)
                                )
                                Text(
                                    text = messageText,
                                    color = CyberpunkTheme.LightGray,
                                    fontSize = 12.sp,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    lineHeight = 16.sp,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                    }

                    LazyRow(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally)
                    ) {
                        items(quickEmojis) { emoji ->
                            Surface(
                                modifier = Modifier
                                    .size(42.dp)
                                    .clip(CircleShape)
                                    .clickable {
                                        onReact(emoji)
                                        onDismiss()
                                    },
                                shape = CircleShape,
                                color = Color(0xFF2A2A40)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Text(emoji, fontSize = 22.sp)
                                }
                            }
                        }
                    }

                    HorizontalDivider(
                        color = Color(0xFF2A2A40),
                        thickness = 0.5.dp,
                        modifier = Modifier.padding(horizontal = 12.dp)
                    )

                    Column(modifier = Modifier.padding(vertical = 4.dp)) {
                        WhatsAppMenuAction(
                            icon = Icons.AutoMirrored.Filled.Reply,
                            label = stringResource(com.freetime.app.R.string.chat_reply),
                            iconTint = CyberpunkTheme.CyberCyan
                        ) {
                            onReply(); onDismiss()
                        }

                        WhatsAppMenuAction(
                            icon = Icons.Default.ContentCopy,
                            label = stringResource(com.freetime.app.R.string.chat_copy)
                        ) {
                            onCopy(); onDismiss()
                        }

                        WhatsAppMenuAction(
                            icon = Icons.AutoMirrored.Filled.Forward,
                            label = stringResource(com.freetime.app.R.string.chat_forward),
                            iconTint = CyberpunkTheme.CyberCyan
                        ) {
                            onForward(); onDismiss()
                        }

                        if (hasPublicMedia) {
                            WhatsAppMenuAction(
                                icon = Icons.Default.Download,
                                label = stringResource(com.freetime.app.R.string.chat_download),
                                iconTint = Color(0xFF00FF88)
                            ) {
                                onDownload(); onDismiss()
                            }
                        }

                        WhatsAppMenuAction(
                            icon = Icons.Default.CheckCircleOutline,
                            label = stringResource(com.freetime.app.R.string.chat_select),
                            iconTint = Color(0xFF00C9FF)
                        ) {
                            onSelect(); onDismiss()
                        }

                        if (isOwnMessage) {
                            HorizontalDivider(
                                color = Color(0xFF2A2A40),
                                thickness = 0.5.dp,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp)
                            )
                            WhatsAppMenuAction(
                                icon = Icons.Default.Delete,
                                label = stringResource(com.freetime.app.R.string.chat_delete),
                                iconTint = Color(0xFFFF4444),
                                textColor = Color(0xFFFF4444)
                            ) {
                                onDelete(); onDismiss()
                            }
                        } else {
                            HorizontalDivider(
                                color = Color(0xFF2A2A40),
                                thickness = 0.5.dp,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp)
                            )
                            // Grayed-out delete with a warning for other users' messages
                            Column(
                                modifier = Modifier
                                    .padding(horizontal = 6.dp, vertical = 1.dp)
                            ) {
                                Text(
                                    text = stringResource(com.freetime.app.R.string.chat_only_delete_own),
                                    color = Color(0xFF888888).copy(alpha = 0.7f),
                                    fontSize = 11.sp,
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 2.dp)
                                )
                                WhatsAppMenuAction(
                                    icon = Icons.Default.Delete,
                                    label = stringResource(com.freetime.app.R.string.chat_delete),
                                    iconTint = Color(0xFF666666),
                                    textColor = Color(0xFF888888)
                                ) {
                                    // Disabled: users cannot delete other people's messages
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun WhatsAppMenuAction(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    iconTint: Color = CyberpunkTheme.LightGray,
    textColor: Color = Color.White,
    onClick: () -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 6.dp, vertical = 1.dp)
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick),
        color = Color.Transparent
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 11.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = iconTint,
                modifier = Modifier.size(20.dp)
            )
            Text(
                label,
                color = textColor,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium
            )
        }
    }
}
