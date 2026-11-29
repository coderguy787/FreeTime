package com.freetime.app.data.local

import android.content.Context
import com.freetime.app.data.local.database.ChatEntity
import com.freetime.app.data.local.database.FreeTimeDatabase
import com.freetime.app.data.local.database.MessageEntity
import com.freetime.app.data.local.encryption.EncryptionManager
import org.json.JSONArray
import org.json.JSONObject

/**
 * Builds the history bundle the phone uploads after a desktop claims its
 * one-time sync code.
 *
 * The bundle is intentionally plaintext JSON: it travels over the
 * authenticated HTTPS sync channel, and each device re-encrypts at rest with
 * its own key.  That matches the desktop's `import_delta` record shape:
 *
 *     conversation_id, kind, message_id, sender_id, content, timestamp, ...
 *
 * Group messages are keyed by their real group id rather than the local
 * `chat_group_…` chat id, so the desktop files them under the right group.
 */
class DeviceSyncManager(context: Context) {

    private val database = FreeTimeDatabase.getInstance(context)
    private val encryption = EncryptionManager(context)
    private val prefs = SharedPreferencesHelper(context)

    suspend fun buildBundle(): JSONObject {
        val me = prefs.getUserId().orEmpty()
        val chats = database.chatDao().getAllChatsSync().associateBy { it.chatId }
        val messages = database.messageDao().getAllMessages()
        val exported = JSONArray()

        for (message in messages) {
            if (message.deletedLocally) continue

            val chat = chats[message.chatId]
            val isGroup = chat?.isGroupChat == true
            val conversationId = when {
                isGroup -> chat?.participantId.orEmpty()
                else -> chat?.participantId?.takeIf { it.isNotBlank() } ?: message.chatId
            }
            if (conversationId.isBlank()) continue

            // Android encrypts with "$chatId:$senderId" for direct messages
            // and "$groupId:$senderId" for group messages.  Older rows may
            // have used either spelling, so try the likely bindings in order.
            val candidates = buildList {
                if (isGroup) {
                    add("$conversationId:${message.senderId}")
                    add("${message.chatId}:${message.senderId}")
                } else {
                    add("${message.chatId}:${message.senderId}")
                    if (chat?.participantId?.isNotBlank() == true) {
                        add("${chat.participantId}:${message.senderId}")
                    }
                }
            }.distinct()

            var content = ""
            var decrypted = false
            for (aad in candidates) {
                try {
                    content = encryption.decrypt(message.contentEncrypted, aad)
                    decrypted = true
                    break
                } catch (_: Exception) {
                    // try the next binding
                }
            }
            if (!decrypted) {
                // Not encrypted (or written by an older build).  Sending the
                // raw value is better than dropping the message; the desktop
                // will still store it under its own at-rest key.
                content = message.contentEncrypted
            }

            val recipient = if (isGroup) {
                conversationId
            } else if (message.senderId == me) {
                conversationId
            } else {
                me
            }

            exported.put(
                JSONObject().apply {
                    put("conversation_id", conversationId)
                    put("kind", if (isGroup) "group" else "private")
                    put("message_id", message.messageId)
                    put("sender_id", message.senderId)
                    put("sender_username", "")
                    put("recipient_id", recipient)
                    put("content", content)
                    put("timestamp", message.timestamp)
                    put("extra", JSONObject().apply {
                        put("mediaUrl", message.mediaUrl ?: "")
                        put("mediaType", message.mediaType ?: "")
                        put("mediaName", message.mediaName ?: "")
                        put("replyToMessageId", message.replyToMessageId ?: "")
                        put("replyToUsername", message.replyToUsername ?: "")
                        put("replyToText", message.replyToText ?: "")
                        put("reactions", message.reactions)
                    })
                }
            )
        }

        return JSONObject().apply {
            put("device_id", prefs.getDeviceId().orEmpty())
            put("account_id", me)
            put("exported_at", System.currentTimeMillis())
            put("messages", exported)
            put("message_count", exported.length())
        }
    }

    /**
     * Import a bundle pushed by a desktop client that claimed this phone's
     * pairing code. The account check is repeated here so a bundle can never
     * be imported into a different signed-in account even if the server guard
     * is bypassed by an old client.
     */
    suspend fun importBundle(bundle: JSONObject): Result<Int> = runCatching {
        val me = prefs.getUserId().orEmpty()
        if (me.isBlank()) throw IllegalStateException("Not signed in")

        val account = bundle.optString("account_id").ifBlank { bundle.optString("accountId") }
        if (account.isBlank()) throw IllegalArgumentException("Sync bundle is missing its account id")
        if (account != me) throw IllegalArgumentException("Account mismatch - cannot sync different accounts")

        val records = bundle.optJSONArray("messages") ?: JSONArray()
        val now = System.currentTimeMillis()
        var imported = 0

        for (i in 0 until records.length()) {
            val record = records.optJSONObject(i) ?: continue
            val messageId = record.optString("message_id").ifBlank { record.optString("messageId") }
            if (messageId.isBlank()) continue

            val conversationId = record.optString("conversation_id")
                .ifBlank { record.optString("conversationId") }
                .ifBlank { record.optString("chatId") }
                .ifBlank { record.optString("groupId") }
            if (conversationId.isBlank()) continue

            val senderId = record.optString("sender_id").ifBlank { record.optString("senderId") }
            if (senderId.isBlank()) continue

            val kind = record.optString("kind").ifBlank { "private" }.lowercase()
            val isGroup = kind == "group" || kind == "channel" || kind == "room"

            val chatId = if (isGroup) {
                val existing = database.chatDao().getChatByParticipant(conversationId)
                existing?.chatId ?: run {
                    val generated = "chat_group_$conversationId"
                    database.chatDao().insertChat(
                        ChatEntity(
                            chatId = generated,
                            participantId = conversationId,
                            chatName = "Group",
                            createdAt = now,
                            updatedAt = now,
                            isGroupChat = true
                        )
                    )
                    generated
                }
            } else {
                conversationId
            }

            // Keep local tombstones: a message hidden/deleted on this phone
            // must not reappear because another device still has it.
            if (database.messageDao().getMessageById(messageId)?.deletedLocally == true) continue

            val extra = record.optJSONObject("extra") ?: JSONObject()
            val timestamp = record.optLong("timestamp").let { if (it == 0L) now else it }
            val content = record.optString("content")
            val encrypted = if (content.isEmpty()) "" else encryption.encrypt(content, "$chatId:$senderId")
            val reactions = extra.opt("reactions")?.toString().orEmpty()

            database.messageDao().insertMessage(
                MessageEntity(
                    messageId = messageId,
                    chatId = chatId,
                    senderId = senderId,
                    contentEncrypted = encrypted,
                    mediaUrl = extra.optString("mediaUrl").ifBlank { null },
                    timestamp = timestamp,
                    isRead = true,
                    deletedLocally = false,
                    deletedByRecipient = false,
                    syncState = "synced",
                    replyToMessageId = extra.optString("replyToMessageId").ifBlank { null },
                    replyToUsername = extra.optString("replyToUsername").ifBlank { null },
                    replyToText = extra.optString("replyToText").ifBlank { null },
                    mediaType = extra.optString("mediaType").ifBlank { null },
                    mediaName = extra.optString("mediaName").ifBlank { null },
                    reactions = reactions
                )
            )

            val existingChat = database.chatDao().getChatById(chatId)
            if (existingChat != null) {
                database.chatDao().updateChat(
                    existingChat.copy(
                        lastMessageTime = maxOf(existingChat.lastMessageTime, timestamp),
                        updatedAt = maxOf(existingChat.updatedAt, timestamp)
                    )
                )
            } else if (!isGroup) {
                database.chatDao().insertChat(
                    ChatEntity(
                        chatId = chatId,
                        participantId = chatId,
                        lastMessageTime = timestamp,
                        createdAt = now,
                        updatedAt = timestamp
                    )
                )
            }

            imported += 1
        }
        imported
    }
}
