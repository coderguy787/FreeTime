package com.freetime.app.data.local

import android.content.Context
import com.freetime.app.data.local.database.FreeTimeDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject

/** Public identity of a private-chat peer, safe to use when the server is down. */
data class PeerIdentity(
    val userId: String,
    val displayName: String,
    val username: String,
    val avatar: String?
)

/**
 * Resolves a peer's last-known name/avatar/username without ever falling back
 * to the raw database id. Prefs are checked first so the enterprise tree can
 * use this independently of ContactProfileCache / Room migrations.
 */
object ContactIdentityResolver {
    private const val TAG = "ContactIdentityResolver"
    private val placeholderNames = setOf(
        "user", "unknown", "unknown user", "friend", "someone", "null",
        "profile unavailable offline", "user not found"
    )

    fun resolve(
        context: Context,
        userId: String,
        fallbackName: String? = null,
        fallbackAvatar: String? = null
    ): PeerIdentity {
        val fallback = usable(fallbackName, userId, isName = true)
        if (userId.isBlank()) {
            return PeerIdentity("", fallback ?: "Unknown user", "", usable(fallbackAvatar))
        }

        val prefs = SharedPreferencesHelper(context)
        var displayName: String? = null
        var username: String? = null
        var avatar: String? = usable(fallbackAvatar)

        // 1. Explicitly cached contact profiles (API, WebSocket, FCM, messages).
        prefs.getContactProfile(userId)?.let { profile ->
            displayName = usable(profile.optString("displayName"), userId, isName = true)
                ?: usable(profile.optString("name"), userId, isName = true)
            username = usable(profile.optString("username"), userId, isName = true)
            avatar = usable(profile.optString("avatar"))
                ?: usable(profile.optString("avatarUrl"))
                ?: usable(profile.optString("profilePictureUrl"))
                ?: usable(profile.optString("profileImageUrl"))
                ?: usable(profile.optString("profilePhoto"))
                ?: usable(profile.optString("profileImage"))
                ?: avatar
        }

        // 2. The older cached-friends blob still used by the home screen.
        if (displayName == null || username == null || avatar == null) {
            readCachedFriend(prefs.getCachedFriends(), userId)?.let { friend ->
                if (displayName == null) {
                    displayName = usable(friend.optString("displayName"), userId, isName = true)
                        ?: usable(friend.optString("name"), userId, isName = true)
                }
                if (username == null) {
                    username = usable(friend.optString("username"), userId, isName = true)
                }
                if (avatar == null) {
                    avatar = usable(friend.optString("avatar"))
                        ?: usable(friend.optString("avatarUrl"))
                        ?: usable(friend.optString("profilePictureUrl"))
                        ?: usable(friend.optString("profileImageUrl"))
                        ?: usable(friend.optString("profilePhoto"))
                        ?: usable(friend.optString("profileImage"))
                }
            }
        }

        // 3. Locally known P2P peers and direct chats.
        readLocalRoom(context, userId)?.let { (peerName, chatName) ->
            if (displayName == null) displayName = peerName ?: chatName
        }

        // 4. Caller-provided hint, then a neutral label. Never the user id.
        return PeerIdentity(
            userId = userId,
            displayName = displayName ?: fallback ?: "Unknown user",
            username = username ?: "",
            avatar = avatar
        )
    }

    /** Store sender metadata carried by messages before the UI discards it. */
    fun cacheFromMessage(
        context: Context,
        senderId: String,
        username: String?,
        displayName: String?,
        avatar: String?,
        role: String? = null,
        tags: List<String>? = null
    ) {
        if (senderId.isBlank()) return
        val safeName = usable(displayName, senderId, isName = true)
        val safeUsername = usable(username, senderId, isName = true)
        val safeAvatar = usable(avatar)
        val safeRole = usable(role, senderId)
        if (safeName == null && safeUsername == null && safeAvatar == null &&
            safeRole == null && tags.isNullOrEmpty()
        ) return
        SharedPreferencesHelper(context).saveContactProfile(
            userId = senderId,
            username = safeUsername,
            displayName = safeName,
            avatar = safeAvatar,
            role = safeRole,
            tags = tags
        )
    }

    private fun readCachedFriend(json: String?, userId: String): JSONObject? {
        if (json.isNullOrBlank()) return null
        return try {
            val candidates: JSONArray = if (json.trimStart().startsWith("[")) {
                JSONArray(json)
            } else {
                val root = JSONObject(json)
                root.optJSONArray("friends")
                    ?: root.optJSONArray("users")
                    ?: root.optJSONArray("data")
                    ?: return null
            }
            for (i in 0 until candidates.length()) {
                val friend = candidates.optJSONObject(i) ?: continue
                val id = friend.optString(
                    "userId",
                    friend.optString("_id", friend.optString("id", ""))
                )
                if (id == userId) return friend
            }
            null
        } catch (e: Exception) {
            android.util.Log.w(TAG, "Could not read cached friends: ${e.message}")
            null
        }
    }

    private fun readLocalRoom(context: Context, userId: String): Pair<String?, String?>? = try {
        runBlocking(Dispatchers.IO) {
            val db = FreeTimeDatabase.getInstance(context.applicationContext)
            val peerName = db.p2pPeerDao().getPeer(userId)?.displayName
                ?.let { usable(it, userId, isName = true) }
            val chatName = db.chatDao().getChatByParticipant(userId)?.chatName
                ?.let { usable(it, userId, isName = true) }
                ?: db.chatDao().getChatById(userId)?.chatName
                    ?.let { usable(it, userId, isName = true) }
            if (peerName == null && chatName == null) null else peerName to chatName
        }
    } catch (e: Exception) {
        android.util.Log.w(TAG, "Could not read local peer identity: ${e.message}")
        null
    }

    private fun usable(value: String?, userId: String? = null, isName: Boolean = false): String? {
        val clean = value?.trim()?.takeIf { it.isNotEmpty() && it != "null" } ?: return null
        if (userId != null && clean == userId) return null
        if (isName && clean.lowercase() in placeholderNames) return null
        return clean
    }
}
