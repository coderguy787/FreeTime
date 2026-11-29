package com.freetime.app.data.local

import android.content.Context
import com.freetime.app.api.UserData
import com.freetime.app.api.UserProfile
import com.freetime.app.data.local.database.ContactProfileEntity
import com.freetime.app.data.local.database.FreeTimeDatabase
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Last-known profile snapshots for people the user chats with privately.
 *
 * Every successful API response refreshes the snapshot. Empty fields in a
 * partial response never replace a value we already have, which is what keeps
 * pfp/name/bio/pronouns/banner/role/tags visible while the servers are down.
 */
object ContactProfileCache {
    private val gson = Gson()
    private val tagType = object : TypeToken<List<String>>() {}.type

    suspend fun get(context: Context, userId: String): ContactProfileEntity? = withContext(Dispatchers.IO) {
        if (userId.isBlank()) null else db(context).contactProfileDao().get(userId)
    }

    suspend fun all(context: Context): List<ContactProfileEntity> = withContext(Dispatchers.IO) {
        db(context).contactProfileDao().getAll()
    }

    suspend fun cacheProfile(context: Context, profile: UserProfile) {
        val id = profile.userId.takeIf { it.isNotBlank() } ?: return
        withContext(Dispatchers.IO) {
            val dao = db(context).contactProfileDao()
            val old = dao.get(id)
            val redacted = profile.redactedFields.toSet()
            dao.upsert(
                ContactProfileEntity(
                    userId = id,
                    username = prefer(profile.username, old?.username),
                    displayName = prefer(profile.displayName, old?.displayName),
                    avatar = visible(profile.avatar, old?.avatar, "avatar", redacted),
                    bio = visible(profile.bio, old?.bio, "bio", redacted),
                    pronouns = prefer(profile.pronouns, old?.pronouns),
                    banner = visible(profile.banner, old?.banner, "banner", redacted),
                    role = prefer(profile.role, old?.role),
                    tags = gson.toJson(
                        if ("tags" in redacted) emptyList<String>()
                        else if (profile.tags.isNotEmpty()) profile.tags else tagsOf(old?.tags)
                    ),
                    status = visible(
                        profile.status.takeIf { it != "Available" },
                        old?.status,
                        "status",
                        redacted
                    ),
                    lastSeen = if ("lastSeen" in redacted) "" else old?.lastSeen.orEmpty(),
                    updatedAt = System.currentTimeMillis()
                )
            )
        }
    }

    suspend fun cacheFriend(context: Context, friend: UserData) {
        val id = friend.userId.takeIf { it.isNotBlank() } ?: return
        withContext(Dispatchers.IO) {
            val dao = db(context).contactProfileDao()
            val old = dao.get(id)
            val merged = merge(friend, old)
            val redacted = friend.redactedFields.toSet()
            dao.upsert(
                ContactProfileEntity(
                    userId = id,
                    username = merged.username,
                    displayName = prefer(merged.name, old?.displayName),
                    avatar = visible(merged.avatar, old?.avatar, "avatar", redacted),
                    bio = visible(merged.bio, old?.bio, "bio", redacted),
                    pronouns = old?.pronouns.orEmpty(),
                    banner = visible(null, old?.banner, "banner", redacted),
                    role = prefer(merged.role, old?.role),
                    tags = gson.toJson(
                        if ("tags" in redacted) emptyList<String>()
                        else if (merged.tags.isNotEmpty()) merged.tags else tagsOf(old?.tags)
                    ),
                    status = visible(
                        merged.status.takeIf { it.isNotBlank() && it != "Available" },
                        old?.status,
                        "status",
                        redacted
                    ),
                    lastSeen = if ("lastSeen" in redacted) "" else prefer(merged.lastSeen, old?.lastSeen),
                    updatedAt = System.currentTimeMillis()
                )
            )
        }
    }

    /** Cache partial sender metadata carried by a chat message. */
    suspend fun cacheMessageSender(
        context: Context,
        userId: String,
        username: String? = null,
        displayName: String? = null,
        avatar: String? = null,
        role: String? = null,
        tags: List<String> = emptyList()
    ) {
        if (userId.isBlank()) return
        withContext(Dispatchers.IO) {
            val dao = db(context).contactProfileDao()
            val old = dao.get(userId)
            dao.upsert(
                ContactProfileEntity(
                    userId = userId,
                    username = prefer(username, old?.username),
                    displayName = prefer(displayName, old?.displayName),
                    avatar = prefer(avatar, old?.avatar),
                    bio = old?.bio.orEmpty(),
                    pronouns = old?.pronouns.orEmpty(),
                    banner = old?.banner,
                    role = prefer(role, old?.role),
                    tags = gson.toJson(if (tags.isNotEmpty()) tags else tagsOf(old?.tags)),
                    status = old?.status.orEmpty(),
                    lastSeen = old?.lastSeen.orEmpty(),
                    updatedAt = System.currentTimeMillis()
                )
            )
        }
    }

    /** Fill blank fields of an API result from the local snapshot. */
    suspend fun mergeFriend(context: Context, friend: UserData): UserData {
        val cached = get(context, friend.userId) ?: return friend
        return merge(friend, cached)
    }

    private fun merge(friend: UserData, cached: ContactProfileEntity?): UserData {
        if (cached == null) return friend
        val redacted = friend.redactedFields.toSet()
        return friend.copy(
            username = prefer(friend.username, cached.username),
            name = prefer(friend.name, cached.displayName),
            avatar = visible(friend.avatar, cached.avatar, "avatar", redacted),
            bio = visible(friend.bio, cached.bio, "bio", redacted),
            tags = if ("tags" in redacted) emptyList()
                   else if (friend.tags.isNotEmpty()) friend.tags else tagsOf(cached.tags),
            role = prefer(friend.role, cached.role),
            lastSeen = if ("lastSeen" in redacted) "" else prefer(friend.lastSeen, cached.lastSeen)
        )
    }

    /** A fresh server response that says a field is hidden must clear the cache. */
    private fun visible(
        new: String?,
        old: String?,
        field: String,
        redacted: Set<String>
    ): String = if (field in redacted) "" else prefer(new, old)

    private fun prefer(new: String?, old: String?): String =
        if (!new.isNullOrBlank() && new != "null") new else old.orEmpty()

    private fun tagsOf(json: String?): List<String> = try {
        if (json.isNullOrBlank()) emptyList() else gson.fromJson<List<String>>(json, tagType) ?: emptyList()
    } catch (_: Exception) {
        emptyList()
    }

    private fun db(context: Context): FreeTimeDatabase =
        FreeTimeDatabase.getInstance(context.applicationContext)
}
