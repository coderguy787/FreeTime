package com.freetime.app.ui.screens.components

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import com.freetime.app.ui.components.telegram.TextButton
import com.freetime.app.ui.components.telegram.IconButton
import androidx.compose.runtime.*
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import android.graphics.Bitmap
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.foundation.text.ClickableText
import androidx.compose.ui.focus.onFocusChanged
import com.freetime.app.R
import com.freetime.app.ui.composables.MessageContextMenu
import com.freetime.app.ui.composables.GifPickerDialog
import com.freetime.app.ui.components.CyberpunkTheme
import com.freetime.app.ui.animations.TelegramMessageEntrance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalFocusManager
import androidx.activity.compose.BackHandler
import com.freetime.app.api.FreeTimeApiService
import coil.compose.AsyncImage
import coil.request.ImageRequest
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.collect
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import android.content.Context
import android.net.Uri
import android.webkit.MimeTypeMap
import android.Manifest
import android.content.pm.PackageManager
import android.content.Intent
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.compose.ui.graphics.vector.ImageVector
import com.freetime.app.model.CallState
import com.freetime.app.services.CallAudioRouter
import com.freetime.app.services.CallForegroundService
import com.freetime.app.services.CallStateManager
import androidx.documentfile.provider.DocumentFile
import android.provider.DocumentsContract
import com.freetime.app.services.ServerStatusManager
import com.freetime.app.services.OfflineMessageQueue
import com.freetime.app.ui.components.*
import com.freetime.app.ui.screens.Message
import java.util.UUID
import org.json.JSONObject
import android.widget.Toast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import okhttp3.OkHttpClient
import okhttp3.Request
import com.freetime.app.utils.ChatUtils
import com.freetime.app.utils.MediaUtils
import com.freetime.app.BuildConfig
import android.util.Log
import com.freetime.app.data.local.SharedPreferencesHelper
import com.freetime.app.data.local.database.FreeTimeDatabase
import com.freetime.app.data.local.encryption.EncryptionManager
import com.freetime.app.data.repository.MessageRepository
import com.freetime.app.data.network.ApiClient
import com.freetime.app.data.network.SendMessageRequest
import com.freetime.app.services.WebSocketManager
import com.freetime.app.ui.composables.StickerMessageImage
import com.freetime.app.ui.composables.stickerEmojiFromContent
import com.freetime.app.ui.composables.stickerIdFromContent

// Moved from ModernChatScreen.kt to reduce file size

@Composable
fun EmptyChatMessage(
    mascotVisible: Boolean,
    mascotRes: Int = R.drawable.open_arms,
    subtitle: String? = null
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        if (mascotVisible) {
            androidx.compose.foundation.Image(
                painter = androidx.compose.ui.res.painterResource(id = mascotRes),
                contentDescription = stringResource(com.freetime.app.R.string.chat_freetime_mascot_cd),
                contentScale = ContentScale.Fit,
                modifier = Modifier.size(140.dp)
            )
        }

        Text(
            stringResource(com.freetime.app.R.string.chat_no_messages_yet),
            color = CyberpunkTheme.LightGray,
            fontSize = 18.sp,
            fontWeight = androidx.compose.ui.text.font.FontWeight.Medium
        )

        val defaultSubtitleText = stringResource(com.freetime.app.R.string.chat_empty_subtitle_default)
        Text(
            subtitle ?: defaultSubtitleText,
            color = CyberpunkTheme.LightGray,
            fontSize = 13.sp,
            modifier = Modifier.padding(top = 8.dp)
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun AnnouncementChatHeader(
    onNavigateBack: () -> Unit
) {
    Column(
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
            )
            .padding(12.dp)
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
                IconButton(
                    onClick = onNavigateBack,
                    modifier = Modifier.size(40.dp)
                ) {
                    Icon(
                        Icons.AutoMirrored.Filled.ArrowBack,
                        null,
                        tint = Color.White,
                        modifier = Modifier.size(24.dp)
                    )
                }

                Image(
                    painter = painterResource(id = com.freetime.app.R.drawable.saying),
                    contentDescription = stringResource(com.freetime.app.R.string.chat_announcement_mascot_cd),
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .border(2.dp, Color.White, CircleShape),
                    contentScale = ContentScale.Crop
                )

                Column {
                    Text(
                        com.freetime.app.api.ANNOUNCEMENT_DISPLAY_NAME,
                        color = Color.White,
                        fontWeight = FontWeight.Bold,
                        fontSize = 16.sp
                    )
                    Text(
                        stringResource(com.freetime.app.R.string.chat_admin),
                        color = Color.White.copy(alpha = 0.7f),
                        fontSize = 12.sp
                    )
                }
            }
        }
    }
}

@Composable
fun EmojiPicker(
    onEmojiClick: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val emojis = listOf(
        "\uD83D\uDE00", "\uD83D\uDE03", "\uD83D\uDE04", "\uD83D\uDE01", "\uD83D\uDE06",
        "\uD83D\uDE05", "\uD83D\uDE02", "\uD83E\uDD23", "\uD83D\uDE42", "\uD83D\uDE43",
        "\uD83D\uDE09", "\uD83D\uDE0A", "\uD83D\uDE07", "\uD83D\uDE0D", "\uD83D\uDE18",
        "\uD83D\uDE17", "\uD83D\uDE1A", "\uD83D\uDE19", "\uD83D\uDE0B", "\uD83D\uDE1B",
        "\uD83D\uDE1C", "\uD83D\uDE1D", "\uD83D\uDE1E", "\uD83D\uDE1F", "\uD83D\uDE20",
        "\uD83D\uDE21", "\uD83D\uDE22", "\uD83D\uDE23", "\uD83D\uDE24", "\uD83D\uDE25",
        "\uD83D\uDE26", "\uD83D\uDE27", "\uD83D\uDE28", "\uD83D\uDE29", "\uD83D\uDE2A",
        "\uD83D\uDE2B", "\uD83D\uDE2C", "\uD83D\uDE2D", "\uD83D\uDE2E", "\uD83D\uDE2F",
        "\uD83D\uDE30", "\uD83D\uDE31", "\uD83D\uDE32", "\uD83D\uDE33", "\uD83D\uDE34",
        "\uD83D\uDE35", "\uD83D\uDE36", "\uD83D\uDE37", "\uD83D\uDE38", "\uD83D\uDE39",
        "\uD83D\uDE3A", "\uD83D\uDE3B", "\uD83D\uDE3C", "\uD83D\uDE3D", "\uD83D\uDE3E",
        "\uD83D\uDE3F", "\uD83D\uDE40", "\u2764\uFE0F", "\uD83D\uDC95", "\uD83D\uDC96", "\uD83D\uDC97",
        "\uD83D\uDC98", "\uD83D\uDC99", "\uD83D\uDC9A", "\uD83D\uDC9B", "\uD83D\uDC9C", "\uD83D\uDC9D",
        "\uD83D\uDC9E", "\uD83D\uDC9F", "\uD83D\uDCA0", "\uD83D\uDCA1", "\uD83D\uDCA2", "\uD83D\uDCA3",
        "\uD83D\uDCA4", "\uD83D\uDCA5", "\uD83D\uDCA6", "\uD83D\uDCA7", "\uD83D\uDCA8", "\uD83D\uDCA9",
        "\uD83D\uDCAA", "\uD83D\uDCAB", "\uD83D\uDCAC", "\uD83D\uDCAD", "\uD83D\uDCAE", "\uD83D\uDCAF",
        "\uD83D\uDCB0", "\uD83D\uDCB1", "\uD83D\uDCB2", "\uD83D\uDCB3", "\uD83D\uDCB4", "\uD83D\uDCB5",
        "\uD83D\uDCB6", "\uD83D\uDCB7", "\uD83D\uDCB8", "\uD83D\uDCB9", "\uD83D\uDCBA", "\uD83D\uDCBB",
        "\uD83D\uDCBC", "\uD83D\uDCBD", "\uD83D\uDCBE", "\uD83D\uDCBF", "\uD83D\uDCC0", "\uD83D\uDCC1",
        "\uD83D\uDCC2", "\uD83D\uDCC3", "\uD83D\uDCC4", "\uD83D\uDCC5", "\uD83D\uDCC6", "\uD83D\uDCC7",
        "\uD83D\uDCC8", "\uD83D\uDCC9", "\uD83D\uDCCA", "\uD83D\uDCCB", "\uD83D\uDCCC", "\uD83D\uDCCD",
        "\uD83D\uDCCE", "\uD83D\uDCCF", "\uD83D\uDCD0", "\uD83D\uDCD1", "\uD83D\uDCD2", "\uD83D\uDCD3",
        "\uD83D\uDCD4", "\uD83D\uDCD5", "\uD83D\uDCD6", "\uD83D\uDCD7", "\uD83D\uDCD8", "\uD83D\uDCD9",
        "\uD83D\uDCDA", "\uD83D\uDCDB", "\uD83D\uDCDC", "\uD83D\uDCDD", "\uD83D\uDCDE", "\uD83D\uDCDF",
        "\uD83D\uDCE0", "\uD83D\uDCE1", "\uD83D\uDCE2", "\uD83D\uDCE3", "\uD83D\uDCE4", "\uD83D\uDCE5",
        "\uD83D\uDCE6", "\uD83D\uDCE7", "\uD83D\uDCE8", "\uD83D\uDCE9", "\uD83D\uDCEA", "\uD83D\uDCEB"
    )

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        emojis.chunked(8).forEach { row ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                row.forEach { emoji ->
                    Text(
                        text = emoji,
                        fontSize = 24.sp,
                        modifier = Modifier
                            .size(40.dp)
                            .fillMaxWidth()
                            .clickable { onEmojiClick(emoji) }
                            .background(
                                color = Color.Transparent,
                                shape = RoundedCornerShape(8.dp)
                            )
                            .padding(4.dp)
                    )
                }
            }
            Spacer(modifier = Modifier.height(4.dp))
        }
        Spacer(modifier = Modifier.height(8.dp))
        TextButton(onClick = onDismiss) {
            Text(stringResource(com.freetime.app.R.string.chat_done), color = CyberpunkTheme.CyberCyan, fontSize = 14.sp)
        }
    }
}

@Composable
fun ReactionPicker(
    onReactionSelected: (String) -> Unit,
    onReplyClick: () -> Unit,
    onDismiss: () -> Unit
) {
    val reactions = listOf("\uD83D\uDC4D", "\uD83D\uDC4E", "\u2764\uFE0F", "\uD83E\uDDE1", "\uD83D\uDD25", "\uD83D\uDCAB", "\uD83C\uDF1F", "\u2B50")

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        colors = CardDefaults.cardColors(containerColor = Color(0xFF1A1A2E)),
        shape = RoundedCornerShape(16.dp)
    ) {
        Column(
            modifier = Modifier.padding(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                reactions.forEach { emoji ->
                    Text(
                        text = emoji,
                        fontSize = 24.sp,
                        modifier = Modifier
                            .size(44.dp)
                            .fillMaxWidth()
                            .clickable { onReactionSelected(emoji) }
                            .background(
                                color = Color(0xFF2A2A40),
                                shape = CircleShape
                            )
                    )
                }
            }
            Spacer(modifier = Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                TextButton(onClick = { onReplyClick(); onDismiss() }) {
                    Text(stringResource(com.freetime.app.R.string.chat_reply), color = CyberpunkTheme.CyberCyan)
                }
                TextButton(onClick = onDismiss) {
                    Text(stringResource(com.freetime.app.R.string.chat_dismiss), color = CyberpunkTheme.LightGray)
                }
            }
        }
    }
}

@Composable
fun ChatCallOverlay(
    recipientName: String,
    callState: com.freetime.app.model.CallState,
    callDuration: Int,
    callerAvatar: String?,
    isMuted: Boolean,
    isSpeakerOn: Boolean,
    errorMessage: String?,
    onToggleMute: () -> Unit,
    onToggleSpeaker: () -> Unit,
    onHangup: () -> Unit,
    onAccept: () -> Unit,
    onReject: () -> Unit,
    isIncomingCall: Boolean = false
) {
    val context = LocalContext.current
    val durationText = ChatUtils.formatCallDuration(callDuration)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xCC000000))
    ) {
        Column(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            AsyncImage(
                model = com.freetime.app.utils.MediaUtils.resolvePrivateAvatarUrl(context, callerAvatar),
                contentDescription = recipientName,
                modifier = Modifier
                    .size(120.dp)
                    .clip(CircleShape),
                contentScale = ContentScale.Crop,
                placeholder = painterResource(id = R.drawable.ic_avatar_placeholder),
                error = painterResource(id = R.drawable.ic_avatar_placeholder)
            )

            Spacer(modifier = Modifier.height(16.dp))

            Text(
                recipientName,
                color = Color.White,
                fontSize = 24.sp,
                fontWeight = FontWeight.Bold
            )

            Spacer(modifier = Modifier.height(8.dp))

            when (callState) {
                com.freetime.app.model.CallState.RINGING -> {
                    Text(
                        stringResource(com.freetime.app.R.string.chat_incoming_call),
                        color = CyberpunkTheme.LightGray,
                        fontSize = 16.sp
                    )
                    Spacer(modifier = Modifier.height(24.dp))
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(24.dp)
                    ) {
                        IconButton(
                            onClick = onReject,
                            modifier = Modifier.size(64.dp).background(Color(0xFFFF0000), CircleShape)
                        ) {
                            Icon(Icons.Default.CallEnd, contentDescription = stringResource(com.freetime.app.R.string.chat_reject_call_cd), tint = Color.White, modifier = Modifier.size(28.dp))
                        }
                        IconButton(
                            onClick = onAccept,
                            modifier = Modifier.size(64.dp).background(Color(0xFF00AA00), CircleShape)
                        ) {
                            Icon(Icons.Default.Call, contentDescription = stringResource(com.freetime.app.R.string.chat_accept_call_cd), tint = Color.White, modifier = Modifier.size(28.dp))
                        }
                    }
                }
                com.freetime.app.model.CallState.CONNECTING -> {
                    Text(
                        if (isIncomingCall) stringResource(com.freetime.app.R.string.chat_connecting) else stringResource(com.freetime.app.R.string.chat_calling),
                        color = CyberpunkTheme.CyberCyan,
                        fontSize = 16.sp
                    )
                    Spacer(modifier = Modifier.height(24.dp))
                    IconButton(
                        onClick = onHangup,
                        modifier = Modifier.size(64.dp).background(Color(0xFFFF0000), CircleShape)
                    ) {
                        Icon(Icons.Default.CallEnd, contentDescription = stringResource(com.freetime.app.R.string.chat_cancel), tint = Color.White, modifier = Modifier.size(28.dp))
                    }
                }
                com.freetime.app.model.CallState.ACTIVE -> {
                    Text(
                        durationText,
                        color = Color.White,
                        fontSize = 32.sp,
                        fontWeight = FontWeight.Medium,
                        fontFamily = FontFamily.Monospace
                    )
                    Spacer(modifier = Modifier.height(24.dp))
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(24.dp)
                    ) {
                        IconButton(
                            onClick = onToggleMute,
                            modifier = Modifier.size(56.dp).background(
                                color = if (isMuted) Color(0xFFFF0000) else Color(0xFF2A2A40),
                                shape = CircleShape
                            )
                        ) {
                            Icon(
                                if (isMuted) Icons.Default.MicOff else Icons.Default.Mic,
                                contentDescription = if (isMuted) stringResource(com.freetime.app.R.string.chat_unmute) else stringResource(com.freetime.app.R.string.chat_mute),
                                tint = if (isMuted) Color.White else CyberpunkTheme.CyberCyan,
                                modifier = Modifier.size(24.dp)
                            )
                        }
                        IconButton(
                            onClick = onToggleSpeaker,
                            modifier = Modifier.size(56.dp).background(
                                color = if (isSpeakerOn) CyberpunkTheme.CyberCyan else Color(0xFF2A2A40),
                                shape = CircleShape
                            )
                        ) {
                            Icon(
                                if (isSpeakerOn) Icons.Default.VolumeUp else Icons.Default.VolumeOff,
                                contentDescription = if (isSpeakerOn) stringResource(com.freetime.app.R.string.chat_speaker_on) else stringResource(com.freetime.app.R.string.chat_speaker_off),
                                tint = if (isSpeakerOn) Color.White else CyberpunkTheme.CyberCyan,
                                modifier = Modifier.size(24.dp)
                            )
                        }
                        IconButton(
                            onClick = onHangup,
                            modifier = Modifier.size(64.dp).background(Color(0xFFFF0000), CircleShape)
                        ) {
                            Icon(Icons.Default.CallEnd, contentDescription = stringResource(com.freetime.app.R.string.chat_end_call_cd), tint = Color.White, modifier = Modifier.size(28.dp))
                        }
                    }
                }
                com.freetime.app.model.CallState.ENDED, com.freetime.app.model.CallState.FAILED -> {
                    Text(
                        errorMessage ?: stringResource(com.freetime.app.R.string.chat_call_ended),
                        color = if (callState == com.freetime.app.model.CallState.FAILED) Color(0xFFFF6B6B) else CyberpunkTheme.LightGray,
                        fontSize = 16.sp
                    )
                    Spacer(modifier = Modifier.height(24.dp))
                    IconButton(
                        onClick = onHangup,
                        modifier = Modifier.size(56.dp).background(Color(0xFF2A2A40), CircleShape)
                    ) {
                        Icon(Icons.Default.Close, contentDescription = stringResource(com.freetime.app.R.string.chat_dismiss), tint = Color.White, modifier = Modifier.size(24.dp))
                    }
                }
                else -> Unit
            }
        }
    }
}

@Composable
fun ReadOnlyChatBanner() {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = Color(0xFF1A1A2E)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                Icons.Default.Lock,
                contentDescription = null,
                tint = Color(0xFFFFAA00),
                modifier = Modifier.size(16.dp)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                stringResource(com.freetime.app.R.string.chat_read_only_announcement),
                color = Color(0xFFFFAA00).copy(alpha = 0.8f),
                fontSize = 12.sp,
                textAlign = TextAlign.Center
            )
        }
    }
}

@Composable
fun NotFriendsChatBanner() {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = Color(0xFF1A1A2E)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                Icons.Default.Person,
                contentDescription = null,
                tint = Color(0xFFFF6B6B),
                modifier = Modifier.size(16.dp)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                stringResource(com.freetime.app.R.string.chat_must_be_friends),
                color = Color(0xFFFF6B6B).copy(alpha = 0.8f),
                fontSize = 12.sp,
                textAlign = TextAlign.Center
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ChatScreenHeader(
    chatName: String,
    isOnline: Boolean,
    lastSeen: String? = null,
    onNavigateBack: () -> Unit,
    onCallClick: () -> Unit = {},
    onVideoClick: () -> Unit = {},
    onMoreClick: () -> Unit,
    onViewProfile: (userId: String) -> Unit = {},
    recipientId: String = "",
    avatarUrl: String? = null,
    nameColor: Color = Color.White,
    callState: CallState? = null,
) {
    val context = LocalContext.current
    val onlineStatusText = stringResource(com.freetime.app.R.string.chat_online)
    val offlineStatusText = stringResource(com.freetime.app.R.string.chat_offline)
    val statusText = (if (isOnline) onlineStatusText else ChatUtils.formatLastSeen(lastSeen))
        .replace('\r', ' ')
        .replace('\n', ' ')
        .trim()
        .ifBlank { offlineStatusText }
    android.util.Log.d("CHAT_HEADER", "Rendering header - Name: '$chatName', Color: ${nameColor}, Online: $isOnline")
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .background(
                color = CyberpunkTheme.Black,
                shape = RoundedCornerShape(bottomStart = 16.dp, bottomEnd = 16.dp)
            )
            .border(
                width = 0.5.dp,
                color = CyberpunkTheme.PrimaryPurple.copy(alpha = 0.15f),
                shape = RoundedCornerShape(bottomStart = 16.dp, bottomEnd = 16.dp)
            )
            .padding(12.dp)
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
                IconButton(
                    onClick = onNavigateBack,
                    modifier = Modifier.size(40.dp)
                ) {
                    Icon(
                        Icons.AutoMirrored.Filled.ArrowBack,
                        null,
                        tint = CyberpunkTheme.PrimaryPurple,
                        modifier = Modifier.size(24.dp)
                    )
                }

                val headerAvatar = avatarUrl?.takeIf { it.isNotBlank() && it != "null" }
                if (headerAvatar != null) {
                    AsyncImage(
                        model = com.freetime.app.utils.MediaUtils.resolvePrivateAvatarUrl(context, headerAvatar),
                        contentDescription = chatName,
                        modifier = Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                            .border(1.dp, CyberpunkTheme.PrimaryPurple.copy(alpha = 0.5f), CircleShape)
                            .clickable(enabled = recipientId.isNotEmpty()) { onViewProfile(recipientId) },
                        contentScale = ContentScale.Crop,
                        placeholder = painterResource(id = R.drawable.ic_avatar_placeholder),
                        error = painterResource(id = R.drawable.ic_avatar_placeholder)
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                            .background(CyberpunkTheme.DarkGray)
                            .border(1.dp, CyberpunkTheme.PrimaryPurple.copy(alpha = 0.5f), CircleShape)
                            .clickable(enabled = recipientId.isNotEmpty()) { onViewProfile(recipientId) },
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = chatName.take(1).ifBlank { "?" }.uppercase(),
                            color = CyberpunkTheme.LightGray,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }

                Column(
                    modifier = Modifier
                        .weight(1f)
                        .clickable(
                            enabled = recipientId.isNotEmpty(),
                            onClick = { onViewProfile(recipientId) }
                        )
                ) {
                    val userFallbackText = stringResource(com.freetime.app.R.string.chat_user_fallback)
                    val displayNameToShow = (chatName.takeIf { it.isNotBlank() } ?: userFallbackText)
                        .replace('\r', ' ')
                        .replace('\n', ' ')
                        .trim()

                    androidx.compose.runtime.LaunchedEffect(displayNameToShow) {
                        android.util.Log.d("CHAT_HEADER", " Displaying header name: '$displayNameToShow' (chatName='$chatName')")
                    }

                    Text(
                        displayNameToShow,
                        color = nameColor,
                        fontWeight = FontWeight.Bold,
                        fontSize = 16.sp,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.fillMaxWidth()
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .background(
                                    color = if (isOnline) Color(0xFF00FF00) else Color(0xFF888888),
                                    shape = CircleShape
                                )
                        )

                        Text(
                            statusText,
                            color = CyberpunkTheme.LightGray,
                            fontSize = 12.sp,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
            
            Row(
                modifier = Modifier
                    .padding(horizontal = 4.dp)
                    .wrapContentSize(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Call buttons would go here
                if (callState == null) {
                    IconButton(
                        onClick = onCallClick,
                        modifier = Modifier.size(40.dp),
                        colors = IconButtonDefaults.iconButtonColors(
                            containerColor = CyberpunkTheme.Black.copy(alpha = 0.5f)
                        )
                    ) {
                        Icon(Icons.Default.Call, contentDescription = stringResource(com.freetime.app.R.string.chat_voice_call_cd), tint = CyberpunkTheme.PrimaryPurple, modifier = Modifier.size(22.dp))
                    }
                    
                    IconButton(
                        onClick = onVideoClick,
                        modifier = Modifier.size(40.dp),
                        colors = IconButtonDefaults.iconButtonColors(
                            containerColor = CyberpunkTheme.Black.copy(alpha = 0.5f)
                        )
                    ) {
                        Icon(Icons.Default.Videocam, contentDescription = stringResource(com.freetime.app.R.string.chat_video_call_cd), tint = CyberpunkTheme.PrimaryPurple, modifier = Modifier.size(22.dp))
                    }
                }
                
                IconButton(
                    onClick = onMoreClick,
                    modifier = Modifier.size(40.dp),
                    colors = IconButtonDefaults.iconButtonColors(
                        containerColor = CyberpunkTheme.Black.copy(alpha = 0.5f)
                    )
                ) {
                    Icon(Icons.Default.MoreVert, contentDescription = stringResource(com.freetime.app.R.string.chat_more_options_cd), tint = CyberpunkTheme.PrimaryPurple, modifier = Modifier.size(22.dp))
                }
            }
        }
    }
}

/**
 * A real quote card for a replied-to message. The previous preview was a
 * single clipped line, so users could not tell what they were answering.
 */
@Composable
fun ReplyPreview(message: Message) {
    val messageFallbackText = stringResource(com.freetime.app.R.string.chat_message_fallback)
    val messageParenFallbackText = stringResource(com.freetime.app.R.string.chat_message_paren_fallback)
    val who = message.replyToUsername?.takeIf { it.isNotBlank() && it != "null" } ?: messageFallbackText
    val quoted = message.replyToText?.takeIf { it.isNotBlank() && it != "null" } ?: messageParenFallbackText
    Surface(
        color = Color.White.copy(alpha = 0.07f),
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier
            .fillMaxWidth()
            .widthIn(max = 280.dp)
            .padding(bottom = 8.dp)
    ) {
        Row(modifier = Modifier.height(IntrinsicSize.Min)) {
            Box(
                modifier = Modifier
                    .width(5.dp)
                    .fillMaxHeight()
                    .background(CyberpunkTheme.PrimaryPurple)
            )
            Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
                Text(
                    text = stringResource(com.freetime.app.R.string.chat_replying_to, who),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    color = CyberpunkTheme.PrimaryPurple
                )
                Spacer(modifier = Modifier.height(3.dp))
                Text(
                    text = quoted,
                    fontSize = 13.sp,
                    color = Color.White.copy(alpha = 0.85f),
                    maxLines = 4,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun MessageBubble(
    message: Message,
    isLast: Boolean = false,
    onLongPress: ((String) -> Unit)? = null,
    onReply: ((Message) -> Unit)? = null,
    onForward: ((Message) -> Unit)? = null,
    onDelete: ((String) -> Unit)? = null,
    onReactionAdd: ((String) -> Unit)? = null,
    onReactionRemove: ((String) -> Unit)? = null,
    isMultiSelectMode: Boolean = false,
    isSelected: Boolean = false,
    onSelectionChange: ((String, Boolean) -> Unit)? = null,
    currentUserId: String = "",
    isOwnSender: Boolean? = null,
    recipientId: String = "",
    recipientName: String = "",
    recipientAvatar: String? = null,
    showAvatar: Boolean = true,
    isAnnouncement: Boolean = false,
    mediaBaseUrl: String = "",
    authToken: String = "",
    onDownloadMedia: ((String) -> Unit)? = null,
    onViewOnceOpen: ((String) -> Unit)? = null,
    onMediaDownloadRequested: ((String) -> Unit)? = null,
) {
    val isSender = isOwnSender ?: message.isSender
    val showTime = isLast || !isSender
    val messageColor = if (isSender) CyberpunkTheme.Black else Color.White
    val bubbleColor = if (isSender) CyberpunkTheme.CyberCyan else Color(0xFF1A1A2E)
    // The chat background is almost black and own messages use black text, so
    // the bubble behind the text is what makes sent messages readable.
    val bubbleModifier = Modifier
        .background(bubbleColor, RoundedCornerShape(16.dp))
        .padding(horizontal = 12.dp, vertical = 8.dp)
    val senderNameColor = if (message.senderIsAdmin) Color(0xFFFF0000)
        else if (message.senderIsModerator) Color(0xFFFF8C00)
        else if (message.senderTags.contains("OWNER")) Color(0xFFFF00FF)
        else if (message.senderTags.contains("VIP")) Color(0xFFFFFF00)
        else if (message.senderTags.contains("BETA TESTER")) Color(0xFF00FFFF)
        else CyberpunkTheme.LightGray

    val mediaIdRegex = """^\[Media: ([^|\]]+)(?:\|([^\]]*))?\]""".toRegex()
    val mediaMatch = mediaIdRegex.find(message.content)
    val mediaId = mediaMatch?.groupValues?.get(1)
    val mediaKey = mediaMatch?.groupValues?.get(2)
    val hasMedia = mediaId != null
    val isViewOnce = mediaKey?.contains("view_once") == true
    // A non-empty media key means the file is protected; the server only marks
    // it public when the message body has no key at all.
    val isProtected = !mediaKey.isNullOrEmpty() || isViewOnce
    val isPublicShare = !isProtected && hasMedia

    // Received messages are often stored without media metadata (the DB sync
    // drops it), so fall back to the file name embedded in the message body.
    val mediaNameFromContent = if (hasMedia) {
        message.content.substringAfter("]", "").trim().takeIf { it.isNotEmpty() }
    } else null
    val effectiveMediaName = message.mediaName
        ?.takeIf { it.isNotBlank() && it != "null" }
        ?: mediaNameFromContent
    val mediaKind = ChatUtils.inferMediaKind(message.mediaType, effectiveMediaName)
    val mediaUrl = if (mediaId != null && mediaBaseUrl.isNotEmpty()) {
        "$mediaBaseUrl/api/media/$mediaId/download"
    } else null
    
    val textContent = if (hasMedia) {
        message.content.substringAfter("] ").takeIf { it.isNotEmpty() } ?: ""
    } else {
        message.content
    }

    val stickerId = message.stickerId?.takeIf { it.isNotBlank() }
        ?: stickerIdFromContent(message.content)
    val stickerEmoji = message.stickerEmoji ?: stickerEmojiFromContent(message.content)

    // Never render a raw peer id as a name. The chat screen passes the cached
    // identity here so offline bubbles keep the last-known name and avatar.
    val unresolvedName = message.senderName.isBlank() ||
        message.senderName == message.senderId ||
        message.senderName.equals("User", ignoreCase = true) ||
        message.senderName.equals("Unknown", ignoreCase = true) ||
        message.senderName.equals("Friend", ignoreCase = true)
    val unknownUserText = stringResource(com.freetime.app.R.string.chat_unknown_user)
    val peerName = recipientName
        .takeIf { it.isNotBlank() && it != recipientId && !it.equals("Unknown user", ignoreCase = true) }
        ?: unknownUserText
    val displayName = when {
        isAnnouncement -> com.freetime.app.api.ANNOUNCEMENT_DISPLAY_NAME
        unresolvedName && !isSender -> peerName
        else -> message.senderName
    }
    val bubbleAvatar = message.senderAvatar?.takeIf { it.isNotBlank() && it != "null" }
        ?: recipientAvatar?.takeIf { it.isNotBlank() && it != "null" }
    val bubbleAvatarContext = LocalContext.current

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .wrapContentSize()
            .padding(horizontal = 12.dp, vertical = 4.dp)
            .then(if (onLongPress != null) Modifier
                .pointerInput(message.id) {
                    detectTapGestures(
                        onLongPress = { onLongPress(message.id) }
                    )
                } else Modifier)
            .then(if (isMultiSelectMode) Modifier
                .pointerInput(message.id) {
                    detectTapGestures(
                        onTap = { onSelectionChange?.invoke(message.id, !isSelected) }
                    )
                } else Modifier)
            .graphicsLayer {
                if (isMultiSelectMode && isSelected) {
                    alpha = 0.5f
                }
            },
        horizontalAlignment = if (isSender) Alignment.End else Alignment.Start
    ) {
        if (!isSender && showAvatar) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.Bottom,
                modifier = Modifier.padding(start = 4.dp)
            ) {
                AsyncImage(
                    model = com.freetime.app.utils.MediaUtils.resolvePrivateAvatarUrl(bubbleAvatarContext, bubbleAvatar),
                    contentDescription = displayName,
                    modifier = Modifier
                        .size(28.dp)
                        .clip(CircleShape),
                    contentScale = ContentScale.Crop,
                    placeholder = painterResource(id = R.drawable.ic_avatar_placeholder),
                    error = painterResource(id = R.drawable.ic_avatar_placeholder)
                )
                
                Column(
                    horizontalAlignment = if (isSender) Alignment.End else Alignment.Start,
                    modifier = Modifier.weight(1f).padding(bottom = 2.dp)
                ) {
                    if (!isAnnouncement && !isSender) {
                        Text(
                            text = displayName,
                            color = senderNameColor,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    if (!message.replyToMessageId.isNullOrBlank() ||
                        !message.replyToText.isNullOrBlank() ||
                        !message.replyToUsername.isNullOrBlank()) {
                        ReplyPreview(message)
                    }

                    // Message content would be here
                    if (hasMedia) {
                        MediaAttachment(
                            mediaId = mediaId ?: "",
                            mediaName = effectiveMediaName,
                            mediaKind = mediaKind,
                            mediaUrl = mediaUrl,
                            authToken = authToken,
                            isPublicShare = isPublicShare,
                            isViewOnce = isViewOnce,
                            isSender = isSender,
                            onRequestDownload = {
                                (onMediaDownloadRequested ?: onDownloadMedia)?.invoke(mediaId ?: "")
                            }
                        )
                    } else if (stickerId != null) {
                        StickerMessageImage(
                            stickerId = stickerId,
                            authToken = authToken,
                            emoji = stickerEmoji,
                            multiSelect = isMultiSelectMode,
                            onStickerTap = if (isMultiSelectMode) {
                                { onSelectionChange?.invoke(message.id, !isSelected) }
                            } else null,
                            onStickerLongPress = { onLongPress?.invoke(message.id) }
                        )
                    } else {
                        val annotatedText = ChatUtils.buildClickableText(textContent)
                        val uriHandler = LocalUriHandler.current
                        ClickableText(
                            text = annotatedText,
                            modifier = bubbleModifier,
                            style = TextStyle(color = messageColor, fontSize = 14.sp),
                            onClick = { offset ->
                                annotatedText
                                    .getStringAnnotations(tag = "URL", start = offset, end = offset)
                                    .firstOrNull()
                                    ?.let { uriHandler.openUri(it.item) }
                            }
                        )
                    }
                    
                    if (showTime) {
                        Row(
                            horizontalArrangement = Arrangement.End,
                            modifier = Modifier.padding(top = 4.dp)
                        ) {
                            Text(
                                message.timestamp,
                                color = CyberpunkTheme.LightGray.copy(alpha = 0.6f),
                                fontSize = 10.sp
                            )
                            if (isSender) {
                                Spacer(modifier = Modifier.width(4.dp))
                                // Status checkmarks would go here
                            }
                        }
                    }

                    if (message.reactions.isNotEmpty()) {
                        Row(
                            modifier = Modifier.padding(top = 6.dp),
                            horizontalArrangement = if (isSender) Arrangement.End else Arrangement.Start
                        ) {
                            message.reactions.distinct().forEach { reaction ->
                                val count = message.reactions.count { it == reaction }
                                val alreadyReacted = reaction in message.reactions
                                Surface(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(
                                            color = if (alreadyReacted) CyberpunkTheme.PrimaryPurple.copy(alpha = 0.2f)
                                            else CyberpunkTheme.White.copy(alpha = 0.1f),
                                            shape = RoundedCornerShape(12.dp)
                                        )
                                        .border(
                                            width = 0.5.dp,
                                            color = CyberpunkTheme.White.copy(alpha = 0.2f),
                                            shape = RoundedCornerShape(12.dp)
                                        )
                                        .padding(4.dp)
                                        .clickable {
                                            if (alreadyReacted) {
                                                onReactionRemove?.invoke(reaction)
                                            } else {
                                                onReactionAdd?.invoke(reaction)
                                            }
                                        },
                                    color = Color.Transparent
                                ) {
                                    Text(
                                        "$reaction ×$count",
                                        fontSize = 11.sp,
                                        color = CyberpunkTheme.LightGray
                                    )
                                }
                            }
                        }
                    }
                }
            }
        } else {
            Column(
                horizontalAlignment = if (isSender) Alignment.End else Alignment.Start,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 36.dp)
            ) {
                if (!isAnnouncement && !isSender) {
                    Text(
                        text = displayName,
                        color = senderNameColor,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(bottom = 2.dp, start = 4.dp)
                    )
                }

                if (!message.replyToMessageId.isNullOrBlank() ||
                    !message.replyToText.isNullOrBlank() ||
                    !message.replyToUsername.isNullOrBlank()) {
                    ReplyPreview(message)
                }

                // Message content
                if (hasMedia) {
                    MediaAttachment(
                        mediaId = mediaId ?: "",
                        mediaName = effectiveMediaName,
                        mediaKind = mediaKind,
                        mediaUrl = mediaUrl,
                        authToken = authToken,
                        isPublicShare = isPublicShare,
                        isViewOnce = isViewOnce,
                        isSender = isSender,
                        onRequestDownload = {
                            (onMediaDownloadRequested ?: onDownloadMedia)?.invoke(mediaId ?: "")
                        }
                    )
                } else if (stickerId != null) {
                    StickerMessageImage(
                        stickerId = stickerId,
                        authToken = authToken,
                        emoji = stickerEmoji,
                        multiSelect = isMultiSelectMode,
                        onStickerTap = if (isMultiSelectMode) {
                            { onSelectionChange?.invoke(message.id, !isSelected) }
                        } else null,
                        onStickerLongPress = { onLongPress?.invoke(message.id) }
                    )
                } else {
                    val annotatedText = ChatUtils.buildClickableText(textContent)
                    val uriHandler = LocalUriHandler.current
                    ClickableText(
                        text = annotatedText,
                        modifier = bubbleModifier,
                        style = TextStyle(color = messageColor, fontSize = 14.sp),
                        onClick = { offset ->
                            annotatedText
                                .getStringAnnotations(tag = "URL", start = offset, end = offset)
                                .firstOrNull()
                                ?.let { uriHandler.openUri(it.item) }
                        }
                    )
                }
                
                if (showTime) {
                    Row(
                        horizontalArrangement = Arrangement.End,
                        modifier = Modifier.padding(top = 4.dp)
                    ) {
                        Text(
                            message.timestamp,
                            color = CyberpunkTheme.LightGray.copy(alpha = 0.6f),
                            fontSize = 10.sp
                        )
                        if (isSender) {
                            Spacer(modifier = Modifier.width(4.dp))
                            // Status checkmarks would go here
                        }
                    }
                }

                if (message.reactions.isNotEmpty()) {
                    Row(
                        modifier = Modifier.padding(top = 6.dp),
                        horizontalArrangement = if (isSender) Arrangement.End else Arrangement.Start
                    ) {
                        message.reactions.distinct().forEach { reaction ->
                            val count = message.reactions.count { it == reaction }
                            val alreadyReacted = reaction in message.reactions
                            Surface(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(
                                        color = if (alreadyReacted) CyberpunkTheme.PrimaryPurple.copy(alpha = 0.2f)
                                        else CyberpunkTheme.White.copy(alpha = 0.1f),
                                        shape = RoundedCornerShape(12.dp)
                                    )
                                    .border(
                                        width = 0.5.dp,
                                        color = CyberpunkTheme.White.copy(alpha = 0.2f),
                                        shape = RoundedCornerShape(12.dp)
                                    )
                                    .padding(4.dp)
                                    .clickable {
                                        if (alreadyReacted) {
                                            onReactionRemove?.invoke(reaction)
                                        } else {
                                            onReactionAdd?.invoke(reaction)
                                        }
                                    },
                                color = Color.Transparent
                            ) {
                                Text(
                                    "$reaction ×$count",
                                    fontSize = 11.sp,
                                    color = CyberpunkTheme.LightGray
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun mediaMimeType(kind: String, fileName: String?): String {
    val extension = fileName?.substringAfterLast('.', "")?.lowercase().orEmpty()
    return when (kind) {
        "video" -> "video/*"
        "audio" -> "audio/*"
        "image" -> "image/*"
        else -> when (extension) {
            "pdf" -> "application/pdf"
            "txt" -> "text/plain"
            "zip" -> "application/zip"
            else -> "*/*"
        }
    }
}

private fun openCachedMedia(context: Context, file: File, mimeType: String) {
    try {
        val uri = androidx.core.content.FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            file
        )
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mimeType)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(intent)
    } catch (e: Exception) {
        Toast.makeText(context, context.getString(com.freetime.app.R.string.chat_no_app_to_open_file), Toast.LENGTH_SHORT).show()
    }
}

/**
 * Renders a chat media message. Public images/GIFs are shown inline (with the
 * bearer token the download endpoint requires), public videos get an inline
 * thumbnail with a play button, and only protected or non-previewable files
 * fall back to a compact card.
 */
@Composable
private fun MediaAttachment(
    mediaId: String,
    mediaName: String?,
    mediaKind: String,
    mediaUrl: String?,
    authToken: String,
    isPublicShare: Boolean,
    isViewOnce: Boolean,
    isSender: Boolean,
    onRequestDownload: (() -> Unit)?,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val downloadAndOpen: () -> Unit = {
        scope.launch {
            val fileName = mediaName?.takeIf { it.isNotBlank() } ?: when (mediaKind) {
                "video" -> "video.mp4"
                "image" -> "image.jpg"
                "audio" -> "audio.mp3"
                else -> "file"
            }
            FreeTimeApiService(context)
                .downloadPublicMediaToCache(mediaId, fileName, authToken)
                .onSuccess { file -> openCachedMedia(context, file, mediaMimeType(mediaKind, mediaName)) }
                .onFailure {
                    Toast.makeText(context, context.getString(com.freetime.app.R.string.chat_download_failed), Toast.LENGTH_SHORT).show()
                }
        }
    }

    when {
        // Older GIF rows are normalised to mediaKind "gif" by ChatUtils.
        // They are images too, so render them inline instead of hiding them
        // behind a compact download card.
        isPublicShare && (mediaKind == "image" || mediaKind == "gif") && mediaUrl != null -> {
            AuthenticatedMediaImage(
                url = mediaUrl,
                name = mediaName,
                authToken = authToken,
                mediaId = mediaId
            )
        }
        isPublicShare && mediaKind == "video" && authToken.isNotBlank() -> {
            VideoAttachment(mediaId = mediaId, mediaName = mediaName, authToken = authToken)
        }
        else -> {
            CompactMediaCard(
                mediaName = mediaName,
                mediaKind = mediaKind,
                isPublicShare = isPublicShare,
                isViewOnce = isViewOnce,
                isSender = isSender,
                onClick = if (isPublicShare) downloadAndOpen else onRequestDownload
            )
        }
    }
}

@Composable
private fun AuthenticatedMediaImage(url: String, name: String?, authToken: String, mediaId: String) {
    val context = LocalContext.current
    // Decode at the size the bubble actually paints. Without an explicit size
    // Coil decodes multi-megapixel photos at full resolution, which is the
    // slow part of opening an image-heavy chat (and wastes a lot of memory).
    val targetPx = with(androidx.compose.ui.platform.LocalDensity.current) {
        260.dp.roundToPx()
    }.coerceAtLeast(320)
    val request = remember(url, authToken, targetPx, mediaId) {
        ImageRequest.Builder(context)
            .data(url)
            .apply {
                if (authToken.isNotBlank()) {
                    addHeader("Authorization", "Bearer $authToken")
                }
            }
            .size(targetPx)
            // A stable key keeps the memory/disk cache independent of the
            // bearer token, so re-opening a chat is an instant cache hit.
            .memoryCacheKey("chat-media:$mediaId")
            .diskCacheKey("chat-media:$mediaId")
            .crossfade(150)
            .build()
    }
    val imageFallbackText = stringResource(com.freetime.app.R.string.chat_media_type_image)
    AsyncImage(
        model = request,
        contentDescription = name ?: imageFallbackText,
        modifier = Modifier
            .fillMaxWidth()
            .widthIn(max = 260.dp)
            .heightIn(min = 80.dp, max = 260.dp)
            .clip(RoundedCornerShape(12.dp))
            .border(
                width = 1.dp,
                color = CyberpunkTheme.CyberCyan.copy(alpha = 0.3f),
                shape = RoundedCornerShape(12.dp)
            ),
        contentScale = ContentScale.Crop,
        placeholder = painterResource(id = R.drawable.ic_avatar_placeholder),
        error = painterResource(id = R.drawable.ic_avatar_placeholder)
    )
}

// Extracted video frames are expensive to produce (the whole video has to be
// fetched and decoded once), so keep the last few in memory and on disk. This
// makes scrolling past a video bubble instant instead of re-extracting a frame
// every time the row is composed again.
private val videoThumbnailCache = android.util.LruCache<String, Bitmap>(16)

private suspend fun loadVideoThumbnail(
    context: Context,
    mediaId: String,
    mediaName: String?,
    authToken: String
): Bitmap? {
    videoThumbnailCache.get(mediaId)?.let { return it }

    val dir = File(context.cacheDir, "chat_media").apply { mkdirs() }
    val thumbFile = File(dir, "${mediaId}_thumb.jpg")
    if (thumbFile.exists() && thumbFile.length() > 0L) {
        android.graphics.BitmapFactory.decodeFile(thumbFile.absolutePath)?.let {
            videoThumbnailCache.put(mediaId, it)
            return it
        }
    }

    val fileName = mediaName?.takeIf { it.isNotBlank() } ?: "video.mp4"
    val cached = FreeTimeApiService(context)
        .downloadPublicMediaToCache(mediaId, fileName, authToken)
        .getOrNull() ?: return null

    val frame = withContext(Dispatchers.IO) {
        runCatching {
            val retriever = android.media.MediaMetadataRetriever()
            try {
                retriever.setDataSource(cached.absolutePath)
                retriever.getFrameAtTime(
                    0,
                    android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC
                )
            } finally {
                retriever.release()
            }
        }.getOrNull()
    } ?: return null

    val scaled = withContext(Dispatchers.Default) {
        val maxWidth = 640
        if (frame.width <= maxWidth) {
            frame
        } else {
            val height = (frame.height * (maxWidth.toFloat() / frame.width)).toInt().coerceAtLeast(1)
            Bitmap.createScaledBitmap(frame, maxWidth, height, true).also {
                if (it !== frame) frame.recycle()
            }
        }
    }
    videoThumbnailCache.put(mediaId, scaled)
    withContext(Dispatchers.IO) {
        runCatching {
            thumbFile.outputStream().use { scaled.compress(Bitmap.CompressFormat.JPEG, 85, it) }
        }
    }
    return scaled
}

@Composable
private fun VideoAttachment(mediaId: String, mediaName: String?, authToken: String) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val videoFallbackText = stringResource(com.freetime.app.R.string.chat_media_type_video)
    val cacheKey = "$mediaId:${mediaName ?: ""}"
    var thumbnail by remember(cacheKey, authToken) { mutableStateOf<Bitmap?>(null) }
    var isLoading by remember(cacheKey, authToken) { mutableStateOf(true) }

    LaunchedEffect(cacheKey, authToken) {
        isLoading = true
        thumbnail = loadVideoThumbnail(context, mediaId, mediaName, authToken)
        isLoading = false
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .widthIn(max = 260.dp)
            .heightIn(min = 150.dp, max = 260.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(Color(0xFF101018))
            .border(
                width = 1.dp,
                color = CyberpunkTheme.CyberCyan.copy(alpha = 0.3f),
                shape = RoundedCornerShape(12.dp)
            )
            .clickable {
                scope.launch {
                    val fileName = mediaName?.takeIf { it.isNotBlank() } ?: "video.mp4"
                    val file = FreeTimeApiService(context)
                        .downloadPublicMediaToCache(mediaId, fileName, authToken)
                        .getOrNull()
                    if (file != null) {
                        openCachedMedia(context, file, "video/*")
                    } else {
                        Toast.makeText(context, context.getString(com.freetime.app.R.string.chat_video_not_available), Toast.LENGTH_SHORT).show()
                    }
                }
            },
        contentAlignment = Alignment.Center
    ) {
        val frame = thumbnail
        if (frame != null) {
            Image(
                bitmap = frame.asImageBitmap(),
                contentDescription = mediaName ?: videoFallbackText,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop
            )
        }
        if (isLoading) {
            CircularProgressIndicator(
                color = CyberpunkTheme.CyberCyan,
                strokeWidth = 2.dp,
                modifier = Modifier.size(26.dp)
            )
        } else {
            Box(
                modifier = Modifier
                    .size(54.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.55f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    Icons.Default.PlayArrow,
                    contentDescription = stringResource(com.freetime.app.R.string.chat_play_video_cd),
                    tint = Color.White,
                    modifier = Modifier.size(34.dp)
                )
            }
        }
    }
}

@Composable
private fun CompactMediaCard(
    mediaName: String?,
    mediaKind: String,
    isPublicShare: Boolean,
    isViewOnce: Boolean,
    isSender: Boolean,
    onClick: (() -> Unit)?,
) {
    val icon = when (mediaKind) {
        "video" -> Icons.Default.Videocam
        "audio" -> Icons.Default.Audiotrack
        "image" -> Icons.Default.Image
        else -> Icons.Default.InsertDriveFile
    }
    val videoTypeText = stringResource(com.freetime.app.R.string.chat_media_type_video)
    val audioTypeText = stringResource(com.freetime.app.R.string.chat_media_type_audio)
    val imageTypeText = stringResource(com.freetime.app.R.string.chat_media_type_image)
    val fileTypeText = stringResource(com.freetime.app.R.string.chat_media_type_file)
    val typeLabel = when (mediaKind) {
        "video" -> videoTypeText
        "audio" -> audioTypeText
        "image" -> imageTypeText
        else -> fileTypeText
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .widthIn(max = 260.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(
                color = if (isSender) CyberpunkTheme.CyberCyan.copy(alpha = 0.1f) else Color(0xFF1A1A2E)
            )
            .border(
                width = 1.dp,
                color = CyberpunkTheme.CyberCyan.copy(alpha = 0.3f),
                shape = RoundedCornerShape(12.dp)
            )
            .then(if (onClick != null) Modifier.clickable { onClick() } else Modifier)
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Icon(
            icon,
            contentDescription = typeLabel,
            tint = CyberpunkTheme.CyberCyan,
            modifier = Modifier.size(30.dp)
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = mediaName?.takeIf { it.isNotBlank() } ?: typeLabel,
                color = CyberpunkTheme.LightGray,
                fontSize = 12.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            when {
                isViewOnce -> Text(
                    stringResource(com.freetime.app.R.string.chat_view_once),
                    color = Color(0xFFFF6B6B),
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold
                )
                !isPublicShare -> Text(
                    stringResource(com.freetime.app.R.string.chat_tap_to_request_download),
                    color = CyberpunkTheme.CyberCyan.copy(alpha = 0.8f),
                    fontSize = 10.sp
                )
                else -> Text(
                    stringResource(com.freetime.app.R.string.chat_tap_to_open),
                    color = CyberpunkTheme.CyberCyan.copy(alpha = 0.8f),
                    fontSize = 10.sp
                )
            }
        }
    }
}

@Composable
fun ReactionChip(
    reaction: String
) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(12.dp))
            .background(
                color = CyberpunkTheme.White.copy(alpha = 0.1f),
                shape = RoundedCornerShape(12.dp)
            )
            .border(
                width = 0.5.dp,
                color = CyberpunkTheme.White.copy(alpha = 0.2f),
                shape = RoundedCornerShape(12.dp)
            )
            .padding(4.dp)
    ) {
        Text(
            reaction,
            fontSize = 12.sp,
            modifier = Modifier.padding(horizontal = 4.dp)
        )
    }
}

@Composable
fun MascotChatTip(
    onDismiss: () -> Unit
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .padding(bottom = 12.dp)
            .background(
                color = Color(0xFF1A1A2E),
                shape = RoundedCornerShape(12.dp)
            )
            .border(
                width = 1.5.dp,
                color = CyberpunkTheme.CyberCyan.copy(alpha = 0.3f),
                shape = RoundedCornerShape(12.dp)
            ),
        colors = CardDefaults.cardColors(containerColor = Color.Transparent),
        shape = RoundedCornerShape(12.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Image(
                painter = painterResource(id = R.drawable.half_hello),
                contentDescription = stringResource(com.freetime.app.R.string.chat_cody_tip_cd),
                modifier = Modifier
                    .size(48.dp),
                contentScale = ContentScale.Fit
            )

            Column(
                modifier = Modifier
                    .weight(1f)
                    .wrapContentHeight(),
                verticalArrangement = Arrangement.SpaceEvenly
            ) {
                Text(
                    stringResource(com.freetime.app.R.string.chat_tip_use_reactions),
                    color = CyberpunkTheme.CyberCyan,
                    fontWeight = FontWeight.Bold,
                    fontSize = 13.sp
                )

                Text(
                    stringResource(com.freetime.app.R.string.chat_tip_long_press_react),
                    color = CyberpunkTheme.LightGray,
                    fontSize = 11.sp
                )
            }

            IconButton(
                onClick = onDismiss,
                modifier = Modifier.size(32.dp)
            ) {
                Icon(
                    Icons.Default.Close,
                    null,
                    tint = CyberpunkTheme.LightGray,
                    modifier = Modifier.size(16.dp)
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ChatInputArea(
    messageText: String,
    onMessageChange: (String) -> Unit,
    isTyping: Boolean,
    replyTo: Message? = null,
    onCancelReply: () -> Unit = {},
    onSendClick: () -> Unit,
    onTyping: (() -> Unit)? = null,
    onAttachClick: () -> Unit,
    onEmojiClick: () -> Unit,
    onGifClick: (() -> Unit)? = null,
    onFocusChange: ((Boolean) -> Unit) = {},
    offlineMode: Boolean = false,
    isExpanded: Boolean = false
) {
    LaunchedEffect(messageText) {
        if (messageText.isNotEmpty()) {
            onTyping?.invoke()
        }
    }

    val configuration = LocalConfiguration.current
    val screenWidthDp = configuration.screenWidthDp.dp

    // Picker panels are owned by the chat screen and rendered as overlays so
    // the conversation stays visible. This composer only exposes the buttons.
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .animateContentSize(
                animationSpec = spring(dampingRatio = 0.78f, stiffness = 650f)
            )
            .background(Color(0xFF0F0F1E))
    ) {
        // Reply bar
        replyTo?.let {
            AnimatedVisibility(
                visible = true,
                enter = slideInVertically(initialOffsetY = { -it }),
                exit = slideOutVertically(targetOffsetY = { -it })
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color(0xFF1A1A2E))
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(stringResource(com.freetime.app.R.string.chat_replying_to_prefix), color = CyberpunkTheme.LightGray, fontSize = 11.sp)
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .padding(start = 4.dp),
                        horizontalAlignment = Alignment.Start
                    ) {
                        Text(
                            text = it.senderName,
                            fontSize = 11.sp,
                            color = CyberpunkTheme.CyberCyan,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = it.content,
                            fontSize = 12.sp,
                            color = CyberpunkTheme.LightGray,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    IconButton(
                        onClick = onCancelReply,
                        modifier = Modifier.size(32.dp).align(Alignment.CenterVertically)
                    ) {
                        Icon(
                            Icons.Default.Close,
                            null,
                            tint = CyberpunkTheme.LightGray,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }
        }

        // Main input row
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(Color(0xFF0F0F1E))
                .padding(horizontal = 4.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(
                onClick = {
                    if (!offlineMode) onAttachClick()
                },
                enabled = !offlineMode,
                modifier = Modifier.size(32.dp)
            ) {
                Icon(
                    Icons.Default.AttachFile,
                    null,
                    tint = if (offlineMode) Color.Gray.copy(alpha = 0.4f) else Color.Gray,
                    modifier = Modifier.size(18.dp)
                )
            }

            if (onGifClick != null) {
                IconButton(
                    onClick = {
                        if (!offlineMode) onGifClick()
                    },
                    enabled = !offlineMode,
                    modifier = Modifier.size(32.dp)
                ) {
                    Text(
                        stringResource(com.freetime.app.R.string.chat_gif_label),
                        fontWeight = FontWeight.Bold,
                        fontSize = 10.sp,
                        color = if (offlineMode) Color.Gray.copy(alpha = 0.4f) else Color.Gray
                    )
                }
            }

            IconButton(
                onClick = onEmojiClick,
                modifier = Modifier.size(32.dp)
            ) {
                Icon(Icons.Default.EmojiEmotions, null, tint = Color.Gray, modifier = Modifier.size(18.dp))
            }

            TextField(
                value = messageText,
                onValueChange = { newValue ->
                    val filtered = newValue.replace("\n", "").replace("\r", "")
                    onMessageChange(filtered)
                },
                modifier = Modifier
                    .weight(1f)
                    .onFocusChanged { focusState -> onFocusChange(focusState.isFocused) },
                placeholder = { Text(stringResource(com.freetime.app.R.string.chat_message_placeholder), color = Color.Gray, fontSize = 13.sp) },
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = Color(0xFF1A1A2E),
                    unfocusedContainerColor = Color(0xFF1A1A2E),
                    focusedTextColor = Color.White,
                    unfocusedTextColor = Color.White,
                    cursorColor = CyberpunkTheme.CyberCyan,
                    focusedIndicatorColor = Color.Transparent,
                    unfocusedIndicatorColor = Color.Transparent
                ),
                shape = RoundedCornerShape(20.dp),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { onSendClick() }),
                textStyle = TextStyle(fontSize = 13.sp)
            )

            IconButton(
                onClick = onSendClick,
                enabled = messageText.isNotBlank(),
                modifier = Modifier.size(32.dp)
            ) {
                Icon(
                    Icons.Default.Send,
                    null,
                    tint = if (messageText.isNotBlank()) CyberpunkTheme.CyberCyan else Color.Gray,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}
