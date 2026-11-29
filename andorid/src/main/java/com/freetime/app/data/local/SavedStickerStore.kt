package com.freetime.app.data.local

import android.content.Context
import com.freetime.app.data.network.Sticker
import org.json.JSONArray
import org.json.JSONObject

/**
 * Local favourites for stickers received from other users.
 *
 * Saving a sticker does not upload a copy to the user's own pack; it pins the
 * sticker id (and its catalogue metadata) on this device so it can be reused
 * from the Saved pack in the picker, like WhatsApp's favourites tray.
 */
object SavedStickerStore {
    private const val PREFS_NAME = "freetime_saved_stickers"
    private const val KEY_STICKERS = "stickers_json"
    private const val MAX_SAVED = 500

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private fun toJson(sticker: Sticker): JSONObject = JSONObject().apply {
        put("id", sticker.id)
        put("packId", sticker.packId)
        put("emoji", sticker.emoji)
        put("url", sticker.url)
        put("mimeType", sticker.mimeType)
        put("width", sticker.width)
        put("height", sticker.height)
        val keywords = JSONArray()
        sticker.keywords.filter { it.isNotBlank() }.forEach { keywords.put(it) }
        put("keywords", keywords)
    }

    private fun fromJson(value: Any?): Sticker? {
        if (value !is JSONObject) return null
        val id = value.optString("id").trim()
        if (id.isEmpty()) return null
        val keywords = mutableListOf<String>()
        value.optJSONArray("keywords")?.let { array ->
            for (i in 0 until array.length()) {
                array.optString(i).takeIf { it.isNotBlank() }?.let { keywords.add(it) }
            }
        }
        return Sticker(
            id = id,
            packId = value.optString("packId"),
            emoji = value.optString("emoji"),
            keywords = keywords,
            url = value.optString("url"),
            mimeType = value.optString("mimeType"),
            width = value.optInt("width"),
            height = value.optInt("height")
        )
    }

    fun load(context: Context): List<Sticker> {
        val raw = prefs(context).getString(KEY_STICKERS, null) ?: return emptyList()
        return try {
            val array = JSONArray(raw)
            val result = mutableListOf<Sticker>()
            val seen = mutableSetOf<String>()
            for (i in 0 until array.length()) {
                val sticker = fromJson(array.opt(i)) ?: continue
                if (seen.add(sticker.id)) result.add(sticker)
                if (result.size >= MAX_SAVED) break
            }
            result
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun isSaved(context: Context, stickerId: String): Boolean {
        if (stickerId.isBlank()) return false
        return load(context).any { it.id == stickerId }
    }

    fun save(context: Context, sticker: Sticker): List<Sticker> {
        if (sticker.id.isBlank()) return load(context)
        val rows = load(context).filter { it.id != sticker.id }.toMutableList()
        rows.add(0, sticker)
        val array = JSONArray()
        rows.take(MAX_SAVED).forEach { array.put(toJson(it)) }
        prefs(context).edit().putString(KEY_STICKERS, array.toString()).apply()
        return rows.take(MAX_SAVED)
    }

    fun remove(context: Context, stickerId: String): List<Sticker> {
        val rows = load(context).filter { it.id != stickerId }
        val array = JSONArray()
        rows.take(MAX_SAVED).forEach { array.put(toJson(it)) }
        prefs(context).edit().putString(KEY_STICKERS, array.toString()).apply()
        return rows.take(MAX_SAVED)
    }
}
