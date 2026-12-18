package com.freetime.app.ui.composables

import android.widget.Toast
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.freetime.app.BuildConfig
import com.freetime.app.data.local.SavedStickerStore
import com.freetime.app.data.network.Sticker
import com.freetime.app.data.network.StickerPack
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val STICKER_ID_REGEX = """^\[Sticker:\s*([^\]\s]+)\]""".toRegex()
private val STICKER_EMOJI_REGEX = """^\[Sticker:[^\]]*\]\s*(.+)""".toRegex()

private val PICKER_SURFACE = Color(0xFF1A1A2E)
private val PICKER_ACCENT = Color(0xFF9D6CFF)

fun stickerDownloadUrl(stickerId: String): String =
    "${BuildConfig.MAIN_SERVER_URL.trimEnd('/')}/api/stickers/$stickerId/download"

fun stickerIdFromContent(content: String): String? =
    STICKER_ID_REGEX.find(content.trim())?.groupValues?.get(1)?.takeIf { it.isNotBlank() }

fun stickerEmojiFromContent(content: String): String? =
    STICKER_EMOJI_REGEX.find(content.trim())?.groupValues?.get(1)?.trim()?.takeIf { it.isNotBlank() }

/** Packs may hand back absolute URLs, root-relative paths or just a file id. */
fun resolveStickerUrl(sticker: Sticker): String {
    val raw = sticker.url.trim()
    if (raw.isEmpty()) return stickerDownloadUrl(sticker.id)
    if (raw.startsWith("http://", ignoreCase = true) || raw.startsWith("https://", ignoreCase = true)) return raw
    val base = BuildConfig.MAIN_SERVER_URL.trimEnd('/')
    return if (raw.startsWith("/")) "$base$raw" else "$base/$raw"
}

/** Synthetic pack that makes tapped stickers reusable from the unified picker. */
fun localSavedStickerPack(context: android.content.Context): StickerPack = StickerPack(
    id = "__saved__",
    name = context.getString(com.freetime.app.R.string.chat_saved_pack_name),
    publisher = context.getString(com.freetime.app.R.string.chat_saved_pack_publisher),
    description = context.getString(com.freetime.app.R.string.chat_saved_pack_description),
    stickers = SavedStickerStore.load(context)
)

private fun stickerRequest(
    context: android.content.Context,
    url: String,
    stickerId: String,
    authToken: String,
    cachePrefix: String,
    targetPx: Int
): ImageRequest = ImageRequest.Builder(context)
    .data(url)
    .apply {
        if (authToken.isNotBlank()) addHeader("Authorization", "Bearer $authToken")
    }
    .size(targetPx)
    // Cache keys are derived from the sticker id, never from the bearer token,
    // so the same sticker is a cache hit across sessions and accounts.
    .memoryCacheKey("$cachePrefix:$stickerId")
    .diskCacheKey("$cachePrefix:$stickerId")
    .crossfade(150)
    .build()

/**
 * WhatsApp-style action sheet opened by tapping a sticker in a chat.
 * Saving is local to this device and does not touch the sender's pack.
 */
@Composable
fun StickerActionsDialog(
    stickerId: String,
    emoji: String? = null,
    authToken: String,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var saved by remember(stickerId) { mutableStateOf(false) }
    var busy by remember(stickerId) { mutableStateOf(false) }

    LaunchedEffect(stickerId) {
        saved = withContext(Dispatchers.IO) { SavedStickerStore.isSaved(context, stickerId) }
    }

    val sticker = remember(stickerId, emoji) {
        Sticker(
            id = stickerId,
            emoji = emoji.orEmpty(),
            url = stickerDownloadUrl(stickerId)
        )
    }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(stringResource(com.freetime.app.R.string.chat_sticker_title), color = Color.White) },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Box(
                    modifier = Modifier
                        .size(180.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(PICKER_SURFACE),
                    contentAlignment = Alignment.Center
                ) {
                    StickerThumbnail(sticker = sticker, authToken = authToken, size = 160.dp)
                }
                Spacer(Modifier.height(12.dp))
                Text(
                    text = if (saved) {
                        stringResource(com.freetime.app.R.string.chat_sticker_saved_body)
                    } else {
                        stringResource(com.freetime.app.R.string.chat_sticker_save_body)
                    },
                    color = Color(0xFFB8B8CC),
                    fontSize = 13.sp
                )
                if (busy) {
                    Spacer(Modifier.height(10.dp))
                    CircularProgressIndicator(color = PICKER_ACCENT)
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    busy = true
                    scope.launch {
                        val nowSaved = withContext(Dispatchers.IO) {
                            if (saved) {
                                SavedStickerStore.remove(context, stickerId)
                                false
                            } else {
                                SavedStickerStore.save(context, sticker)
                                true
                            }
                        }
                        saved = nowSaved
                        busy = false
                        Toast.makeText(
                            context,
                            if (nowSaved) context.getString(com.freetime.app.R.string.chat_sticker_saved_toast) else context.getString(com.freetime.app.R.string.chat_sticker_removed_toast),
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                },
                enabled = !busy,
                colors = ButtonDefaults.buttonColors(containerColor = PICKER_ACCENT)
            ) {
                Text(if (saved) stringResource(com.freetime.app.R.string.chat_remove_from_favorites) else stringResource(com.freetime.app.R.string.chat_add_to_favorites), color = Color.White)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(com.freetime.app.R.string.chat_close), color = Color(0xFFB8B8CC)) }
        },
        containerColor = PICKER_SURFACE,
        titleContentColor = Color.White,
        textContentColor = Color.White
    )
}

/**
 * Renders a sent/received sticker without the usual text bubble background.
 * Tapping opens the save/manage sheet; long-press is forwarded to the message
 * row so reactions and context menus keep working.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun StickerMessageImage(
    stickerId: String,
    authToken: String,
    emoji: String? = null,
    modifier: Modifier = Modifier,
    multiSelect: Boolean = false,
    onStickerTap: (() -> Unit)? = null,
    onStickerLongPress: (() -> Unit)? = null
) {
    val context = LocalContext.current
    var showActions by remember(stickerId) { mutableStateOf(false) }
    val targetPx = with(LocalDensity.current) { 160.dp.roundToPx() }.coerceAtLeast(256)
    val request = remember(stickerId, authToken, targetPx) {
        stickerRequest(
            context = context,
            url = stickerDownloadUrl(stickerId),
            stickerId = stickerId,
            authToken = authToken,
            cachePrefix = "chat-sticker",
            targetPx = targetPx
        )
    }
    val stickerCdFallbackText = stringResource(com.freetime.app.R.string.chat_sticker_title)
    AsyncImage(
        model = request,
        contentDescription = emoji?.takeIf { it.isNotBlank() } ?: stickerCdFallbackText,
        modifier = modifier
            .size(144.dp)
            .widthIn(min = 120.dp, max = 160.dp)
            .heightIn(min = 120.dp, max = 160.dp)
            .combinedClickable(
                enabled = true,
                onClick = {
                    if (multiSelect) {
                        onStickerTap?.invoke()
                    } else if (onStickerTap != null) {
                        onStickerTap()
                    } else {
                        showActions = true
                    }
                },
                onLongClick = { onStickerLongPress?.invoke() }
            ),
        contentScale = ContentScale.Fit
    )
    if (showActions) {
        StickerActionsDialog(
            stickerId = stickerId,
            emoji = emoji,
            authToken = authToken,
            onDismiss = { showActions = false }
        )
    }
}

/** Square thumbnail used by the sticker packs tab. */
@Composable
fun StickerThumbnail(
    sticker: Sticker,
    authToken: String,
    modifier: Modifier = Modifier,
    size: Dp = 72.dp
) {
    val context = LocalContext.current
    val targetPx = with(LocalDensity.current) { size.roundToPx() }.coerceAtLeast(128)
    val url = resolveStickerUrl(sticker)
    val request = remember(sticker.id, url, authToken, targetPx) {
        stickerRequest(
            context = context,
            url = url,
            stickerId = sticker.id,
            authToken = authToken,
            cachePrefix = "sticker-thumb",
            targetPx = targetPx
        )
    }
    val thumbnailCdFallbackText = stringResource(com.freetime.app.R.string.chat_sticker_title)
    AsyncImage(
        model = request,
        contentDescription = sticker.emoji.ifBlank { thumbnailCdFallbackText },
        modifier = modifier.size(size).clip(RoundedCornerShape(8.dp)),
        contentScale = ContentScale.Fit
    )
}
