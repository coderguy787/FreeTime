package com.freetime.app.utils

import android.content.Context
import android.net.Uri
import android.util.Log
import android.webkit.MimeTypeMap
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.graphics.Color
import com.freetime.app.BuildConfig
import com.freetime.app.data.local.SharedPreferencesHelper

object ChatUtils {
    /**
     * Utility functions for chat formatting
     */
    fun formatMessageTime(timestamp: Long): String {
        val date = java.util.Date(timestamp)
        val now = java.util.Date()
        val calendar = java.util.Calendar.getInstance()
        calendar.time = now
        val today = calendar.get(java.util.Calendar.DAY_OF_YEAR)
        calendar.time = date
        val messageDay = calendar.get(java.util.Calendar.DAY_OF_YEAR)
        val diff = today - messageDay

        val timeFormat = java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault())
        val dateFormat = java.text.SimpleDateFormat("MMM d", java.util.Locale.getDefault())

        return when {
            diff == 0 -> timeFormat.format(date)
            diff == 1 -> "Yesterday ${timeFormat.format(date)}"
            diff < 7 -> {
                val dayFormat = java.text.SimpleDateFormat("EEE", java.util.Locale.getDefault())
                "${dayFormat.format(date)} ${timeFormat.format(date)}"
            }
            else -> dateFormat.format(date)
        }
    }

    fun formatCallDuration(seconds: Int): String {
        val hours = seconds / 3600
        val minutes = (seconds % 3600) / 60
        val secs = seconds % 60
        return if (hours > 0) {
            String.format("%02d:%02d:%02d", hours, minutes, secs)
        } else {
            String.format("%02d:%02d", minutes, secs)
        }
    }

    fun getUsernameColor(
        tags: List<String> = emptyList(),
        isAdmin: Boolean = false,
        isModerator: Boolean = false,
        role: String? = null
    ): Color {
        if (tags.isEmpty() && !isAdmin && !isModerator && role.isNullOrBlank()) {
            return Color.White
        }

        return when {
            tags.contains("OWNER") -> Color(0xFFFF00FF)
            tags.contains("VIP") -> Color(0xFFFFFF00)
            tags.contains("BETA TESTER") -> Color(0xFF00FFFF)
            isAdmin || role == "admin" || role == "ADMIN" -> Color(0xFFFF0000)
            isModerator || role == "moderator" || role == "MODERATOR" -> Color(0xFFFF8C00)
            else -> Color.White
        }
    }

    fun parseReactions(json: String): List<String> {
        if (json.isEmpty()) return emptyList()
        return try {
            val arr = org.json.JSONArray(json)
            (0 until arr.length()).map { arr.getString(it) }
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun inferMediaShareMode(content: String): String? {
        val regex = """^\[Media: ([^|\]]+)(?:\|([^\]]*))?\]""".toRegex()
        val match = regex.find(content)
        return when {
            match == null -> null
            match.groupValues.getOrNull(2).isNullOrEmpty() -> "public"
            else -> "protected"
        }
    }

    /**
     * Normalises whatever media metadata we have (a coarse ``image``/``video``
     * tag, a full MIME type, or nothing at all) plus the file name into one of
     * ``image``, ``video``, ``audio`` or ``file``. Received messages often
     * arrive without ``mediaType``, so the extension in the message body is the
     * only reliable hint.
     */
    fun inferMediaKind(mediaType: String?, fileName: String?): String {
        val type = mediaType?.trim()?.lowercase().orEmpty()
        if (type.contains("gif")) return "gif"
        when {
            type.startsWith("image") -> return "image"
            type.startsWith("video") -> return "video"
            type.startsWith("audio") -> return "audio"
        }
        val extension = fileName?.substringAfterLast('.', "")?.trim()?.lowercase().orEmpty()
        return when (extension) {
            "gif" -> "gif"
            "jpg", "jpeg", "png", "webp", "bmp", "heic", "heif" -> "image"
            "mp4", "mov", "mkv", "webm", "3gp", "m4v" -> "video"
            "mp3", "wav", "aac", "m4a", "flac", "ogg" -> "audio"
            else -> "file"
        }
    }

    private val STICKER_MARKER_REGEX = """\[Sticker:\s*[^\]]*\]""".toRegex()
    private val MEDIA_MARKER_REGEX = """\[(?:Public\s+|Protected\s+)?Media:\s*[^\]]*\]""".toRegex()
    private val MEDIA_FILENAME_REGEX = """\[(?:Public\s+|Protected\s+)?Media:\s*[^|\]]+(?:\|[^\]]*)?\]\s*(.*)""".toRegex()

    /**
     * WhatsApp-style notification body for a chat message.
     *
     * Media and sticker messages travel as wire markers inside the content, so
     * notifications would otherwise show the raw ``[Media: ...]`` marker. The
     * notification title already carries the sender name, so this returns the
     * part that follows it, e.g. ``sent you a video``. Plain text keeps its old
     * behaviour (the text itself, truncated).
     */
    fun notificationPreview(
        content: String?,
        mediaType: String? = null,
        maxLength: Int = 100
    ): String {
        val raw = content.orEmpty()
        if (STICKER_MARKER_REGEX.containsMatchIn(raw)) return "sent you a sticker"

        val mediaMarker = MEDIA_MARKER_REGEX.find(raw)
        if (mediaMarker != null) {
            val fileName = MEDIA_FILENAME_REGEX.find(raw)?.groupValues?.getOrNull(1)?.trim()
            val kind = inferMediaKind(mediaType, fileName)
            return "sent you " + when (kind) {
                "gif" -> "a GIF"
                "image" -> "an image"
                "video" -> "a video"
                "audio" -> "a voice message"
                else -> "a file"
            }
        }

        val plain = STICKER_MARKER_REGEX.replace(raw, "").trim()
        return if (plain.length > maxLength) plain.take(maxLength - 3) + "..." else plain
    }

    fun formatLastSeen(lastSeen: String?): String {
        if (lastSeen == null || lastSeen.isEmpty() || lastSeen == "null" || lastSeen == "undefined") {
            return "last seen recently"
        }
        val lowered = lastSeen.lowercase()
        when {
            lowered in setOf("offline", "hidden", "unknown", "n/a", "recently", "online now") -> return "last seen recently"
            lowered in setOf("just now", "now", "a moment ago", "moments ago") -> return "last seen just now"
            else -> return "last seen $lastSeen"
        }
    }

    fun resolvePrivateAvatarUrl(url: String?): String? = resolvePrivateAvatarUrl(null, url)

    /**
     * Private avatars are served by an endpoint that applies per-viewer privacy,
     * so image views must carry the viewer token as a query parameter. Keeping
     * this in one place stops the header and message bubbles from silently
     * falling back to placeholder initials.
     */
    fun resolvePrivateAvatarUrl(context: Context?, url: String?): String? {
        if (url.isNullOrBlank() || url == "null" || url == "undefined") return null
        if (url.startsWith("data:")) return url

        val base = BuildConfig.API_BASE_URL.trimEnd('/')
        val resolved = when {
            url.startsWith("http://") || url.startsWith("https://") -> url
            url.startsWith("/") -> "$base$url"
            else -> "$base/$url"
        }
        val token = context?.let { SharedPreferencesHelper(it).getToken() } ?: return resolved
        return try {
            val uri = Uri.parse(resolved)
            val baseUri = Uri.parse(base)
            if (uri.host.equals(baseUri.host, ignoreCase = true) &&
                uri.port == baseUri.port &&
                uri.getQueryParameter("token") == null
            ) {
                uri.buildUpon().appendQueryParameter("token", token).build().toString()
            } else {
                resolved
            }
        } catch (e: Exception) {
            resolved
        }
    }

    private val URL_REGEX = """(https?://[^\s]+|www\.[^\s]+)""".toRegex()

    fun buildClickableText(text: String): AnnotatedString {
        val annotatedString = buildAnnotatedString {
            var lastIndex = 0
            URL_REGEX.findAll(text).forEach { match ->
                append(text.substring(lastIndex, match.range.first))

                val url = match.value
                val fullUrl = if (url.startsWith("www.")) "https://${url}" else url
                pushStringAnnotation(
                    tag = "URL",
                    annotation = fullUrl
                )
                withStyle(
                    style = SpanStyle(
                        color = Color(0xFF00D4FF),
                        textDecoration = TextDecoration.Underline
                    )
                ) {
                    append(url)
                }
                pop()

                lastIndex = match.range.last + 1
            }
            append(text.substring(lastIndex))
        }
        return annotatedString
    }

    fun getFileNameFromUri(context: Context, uri: Uri): String? {
        var fileName: String? = null

        try {
            val cursor = context.contentResolver.query(uri, null, null, null, null)
            cursor?.use {
                if (it.moveToFirst()) {
                    val nameIndex = it.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                    if (nameIndex >= 0) {
                        fileName = it.getString(nameIndex)
                    }
                }
            }
        } catch (e: Exception) {
            Log.e("FREETIME_MEDIA", "Error getting filename from cursor: ${e.message}")
        }

        if (fileName == null) {
            fileName = uri.path?.substringAfterLast('/')
        }

        if (fileName != null) {
            // Smart-cast helper: the var is reassigned inside the block below.
            val resolvedName = fileName ?: return null
            try {
                val mimeType = context.contentResolver.getType(uri)
                if (mimeType != null) {
                    val extension = MimeTypeMap.getSingleton().getExtensionFromMimeType(mimeType)
                    if (extension != null) {
                        val expectedSuffix = ".$extension"
                        val lowerFileName = resolvedName.lowercase()
                        val lowerSuffix = expectedSuffix.lowercase()
                        if (!lowerFileName.endsWith(lowerSuffix)) {
                            if (!resolvedName.contains(".")) {
                                fileName = "$resolvedName.$extension"
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                Log.e("FREETIME_MEDIA", "Error ensuring extension: ${e.message}")
            }
        }

        return fileName
    }
}
