package com.freetime.app.data.local

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * A deletion the user already performed locally but that the server has not
 * acknowledged yet. Kept in SharedPreferences (no Room migration needed) and
 * replayed by [com.freetime.app.services.OfflineMessageQueue] on reconnect.
 */
data class PendingDeletion(
    val id: String = UUID.randomUUID().toString(),
    val kind: String,
    val targetId: String,
    val scope: String = "",
    val groupId: String = "",
    val createdAt: Long = System.currentTimeMillis()
)

object PendingDeletionStore {
    private const val KEY_PENDING_DELETIONS = "pending_message_deletions_json"
    private val lock = Any()

    private fun parse(raw: String?): MutableList<PendingDeletion> {
        if (raw.isNullOrBlank()) return mutableListOf()
        return try {
            val array = JSONArray(raw)
            (0 until array.length()).mapNotNull { index ->
                val item = array.optJSONObject(index) ?: return@mapNotNull null
                PendingDeletion(
                    id = item.optString("id").ifBlank { UUID.randomUUID().toString() },
                    kind = item.optString("kind"),
                    targetId = item.optString("targetId"),
                    scope = item.optString("scope"),
                    groupId = item.optString("groupId"),
                    createdAt = item.optLong("createdAt", System.currentTimeMillis())
                )
            }.toMutableList()
        } catch (e: Exception) {
            mutableListOf()
        }
    }

    private fun serialize(items: List<PendingDeletion>): String {
        val array = JSONArray()
        items.forEach { item ->
            array.put(
                JSONObject().apply {
                    put("id", item.id)
                    put("kind", item.kind)
                    put("targetId", item.targetId)
                    put("scope", item.scope)
                    put("groupId", item.groupId)
                    put("createdAt", item.createdAt)
                }
            )
        }
        return array.toString()
    }

    fun all(context: Context): List<PendingDeletion> = synchronized(lock) {
        val prefs = SharedPreferencesHelper(context.applicationContext)
        parse(prefs.getString(KEY_PENDING_DELETIONS, null)).toList()
    }

    /** Returns true when this deletion was newly queued. */
    fun enqueue(
        context: Context,
        kind: String,
        targetId: String,
        scope: String = "",
        groupId: String = ""
    ): Boolean = synchronized(lock) {
        if (targetId.isBlank()) return false
        val prefs = SharedPreferencesHelper(context.applicationContext)
        val items = parse(prefs.getString(KEY_PENDING_DELETIONS, null))
        if (items.any { it.kind == kind && it.targetId == targetId && it.scope == scope }) {
            return false
        }
        items.add(
            PendingDeletion(
                kind = kind,
                targetId = targetId,
                scope = scope,
                groupId = groupId
            )
        )
        prefs.saveString(KEY_PENDING_DELETIONS, serialize(items))
        true
    }

    fun remove(context: Context, id: String) = synchronized(lock) {
        if (id.isBlank()) return@synchronized
        val prefs = SharedPreferencesHelper(context.applicationContext)
        val items = parse(prefs.getString(KEY_PENDING_DELETIONS, null))
        if (items.removeAll { it.id == id }) {
            prefs.saveString(KEY_PENDING_DELETIONS, serialize(items))
        }
    }
}
