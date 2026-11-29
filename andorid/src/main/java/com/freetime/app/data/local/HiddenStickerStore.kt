package com.freetime.app.data.local

import android.content.Context
import org.json.JSONArray

/**
 * Local-only hides for sticker packs and stickers.
 *
 * A hide never talks to the server: the pack or sticker stays in the account
 * and is still visible on other devices. This store only keeps this device's
 * sticker tray tidy. Saved/favourite stickers are a separate concept handled
 * by [SavedStickerStore], so unpinning and hiding do not interfere.
 */
object HiddenStickerStore {
    private const val PREFS_NAME = "freetime_hidden_stickers"
    private const val KEY_PACKS = "packs_json"
    private const val KEY_STICKERS = "stickers_json"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private fun readIds(context: Context, key: String): List<String> {
        val raw = prefs(context).getString(key, null) ?: return emptyList()
        return try {
            val array = JSONArray(raw)
            val result = mutableListOf<String>()
            val seen = mutableSetOf<String>()
            for (i in 0 until array.length()) {
                val value = array.optString(i).trim()
                if (value.isNotEmpty() && seen.add(value)) result.add(value)
            }
            result
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun writeIds(context: Context, key: String, ids: List<String>) {
        val array = JSONArray()
        ids.distinct().filter { it.isNotEmpty() }.forEach { array.put(it) }
        prefs(context).edit().putString(key, array.toString()).apply()
    }

    fun loadPacks(context: Context): List<String> = readIds(context, KEY_PACKS)

    fun loadStickers(context: Context): List<String> = readIds(context, KEY_STICKERS)

    fun isPackHidden(context: Context, packId: String): Boolean =
        packId.isNotBlank() && loadPacks(context).contains(packId)

    fun isStickerHidden(context: Context, stickerId: String): Boolean =
        stickerId.isNotBlank() && loadStickers(context).contains(stickerId)

    fun hidePack(context: Context, packId: String) {
        if (packId.isBlank()) return
        val ids = loadPacks(context).toMutableList()
        if (!ids.contains(packId)) ids.add(packId)
        writeIds(context, KEY_PACKS, ids)
    }

    fun hideSticker(context: Context, stickerId: String) {
        if (stickerId.isBlank()) return
        val ids = loadStickers(context).toMutableList()
        if (!ids.contains(stickerId)) ids.add(stickerId)
        writeIds(context, KEY_STICKERS, ids)
    }

    fun restorePack(context: Context, packId: String) {
        writeIds(context, KEY_PACKS, loadPacks(context).filterNot { it == packId })
    }

    fun restoreSticker(context: Context, stickerId: String) {
        writeIds(context, KEY_STICKERS, loadStickers(context).filterNot { it == stickerId })
    }

    fun clearAll(context: Context) {
        prefs(context).edit().remove(KEY_PACKS).remove(KEY_STICKERS).apply()
    }
}
