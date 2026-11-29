package com.freetime.app.utils

import android.content.Context
import android.net.Uri
import android.util.Log

object MediaUtils {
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
                    val extension = android.webkit.MimeTypeMap.getSingleton().getExtensionFromMimeType(mimeType)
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

    /**
     * Kept here for callers that resolve avatars through ``MediaUtils``;
     * the canonical implementation lives in [ChatUtils].
     */
    fun resolvePrivateAvatarUrl(url: String?): String? =
        ChatUtils.resolvePrivateAvatarUrl(url)

    /** Token-aware resolver for private avatars shown inside the chat UI. */
    fun resolvePrivateAvatarUrl(context: Context, url: String?): String? =
        ChatUtils.resolvePrivateAvatarUrl(context, url)
}
