package com.freetime.app.services

import android.content.Context
import android.util.Log
import com.freetime.app.api.FreeTimeApiService
import com.freetime.app.data.local.PendingDeletionStore
import com.freetime.app.data.local.SharedPreferencesHelper
import com.freetime.app.data.local.database.FreeTimeDatabase
import com.freetime.app.data.local.database.OfflineQueueEntity
import com.freetime.app.data.network.ApiClient
import com.freetime.app.data.network.SendMessageRequest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

object OfflineMessageQueue {
    private const val TAG = "OfflineMessageQueue"
    private const val MAX_RETRIES = 3

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var db: FreeTimeDatabase? = null

    private val _pendingCount = MutableStateFlow(0)
    val pendingCount: StateFlow<Int> = _pendingCount.asStateFlow()

    private val _isFlushing = MutableStateFlow(false)
    val isFlushing: StateFlow<Boolean> = _isFlushing.asStateFlow()

    fun init(context: Context) {
        db = FreeTimeDatabase.getInstance(context.applicationContext)
        scope.launch {
            db!!.offlineQueueDao().getPendingMessagesFlow().collect { list ->
                _pendingCount.value = list.size
            }
        }
    }

    // queue for messages composed while offline
    suspend fun enqueue(
        chatId: String,
        content: String,
        recipientId: String = chatId,
        mediaPath: String? = null,
        mediaType: String? = null,
        fileName: String? = null,
        senderId: String = "",
        localMessageId: String = "",
        messageType: String = "text",
        replyToMessageId: String? = null,
        replyToUsername: String? = null,
        replyToText: String? = null,
        stickerId: String? = null,
        packId: String? = null,
        stickerEmoji: String? = null
    ): Long {
        val dao = db?.offlineQueueDao() ?: return -1
        val entry = OfflineQueueEntity(
            chatId = chatId,
            recipientId = recipientId,
            content = content,
            messageType = messageType,
            mediaPath = mediaPath,
            mediaType = mediaType,
            fileName = fileName,
            senderId = senderId,
            localMessageId = localMessageId,
            replyToMessageId = replyToMessageId,
            replyToUsername = replyToUsername,
            replyToText = replyToText,
            stickerId = stickerId,
            packId = packId,
            stickerEmoji = stickerEmoji
        )
        val id = dao.insert(entry)
        Log.i(TAG, "Enqueued offline message #$id for chat=$chatId")
        return id
    }

    suspend fun remove(id: Long) {
        db?.offlineQueueDao()?.deleteById(id)
    }

    suspend fun flush(context: Context) {
        val dao = db?.offlineQueueDao() ?: return
        val pending = dao.getPendingMessages()
        if (pending.isEmpty() && PendingDeletionStore.all(context).isEmpty()) {
            Log.d(TAG, "No pending messages or deletions to flush")
            return
        }
        Log.i(TAG, "Flushing ${pending.size} pending message(s)")
        val token = SharedPreferencesHelper(context.applicationContext).getToken()
        if (token.isNullOrEmpty()) {
            Log.w(TAG, "No auth token — cannot flush")
            return
        }

        _isFlushing.value = true
        try {
            dao.retryFailed(MAX_RETRIES)
            for (entry in pending) {
                try {
                    val sendRequest = SendMessageRequest(
                        recipientId = entry.recipientId,
                        content = entry.content,
                        type = entry.messageType.ifBlank { "text" },
                        replyToMessageId = entry.replyToMessageId,
                        replyToUsername = entry.replyToUsername,
                        replyToText = entry.replyToText,
                        stickerId = entry.stickerId,
                        packId = entry.packId,
                        stickerEmoji = entry.stickerEmoji
                    )
                    val response = ApiClient.getInstance().sendMessage(sendRequest, "Bearer $token")
                    if (response.isSuccessful) {
                        dao.markSent(entry.id)
                        markLocalMessageDelivered(entry.localMessageId, response.body()?.id ?: response.body()?._id)
                        Log.i(TAG, "Flushed message #${entry.id} successfully")
                    } else {
                        dao.markFailed(entry.id, "HTTP ${response.code()}")
                        Log.w(TAG, "Flush HTTP error #${entry.id}: ${response.code()}")
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "Flush failed for #${entry.id}: ${e.message}")
                    dao.markFailed(entry.id, e.message ?: "Unknown error")
                }
            }
        } finally {
            _isFlushing.value = false
        }

        try {
            dao.cleanupOldSent(System.currentTimeMillis() - 86_400_000L)
        } catch (e: Exception) {
            Log.w(TAG, "Cleanup failed: ${e.message}")
        }

        replayPendingDeletions(context, token)
    }

    /**
     * Deletions and history clears are applied to the local database the moment
     * the user confirms them. If the server was unreachable at that point we
     * replay the request here, once the connection is back.
     */
    private suspend fun replayPendingDeletions(context: Context, token: String) {
        val pending = PendingDeletionStore.all(context)
        if (pending.isEmpty()) return
        val api = FreeTimeApiService(context.applicationContext)
        Log.i(TAG, "Replaying ${pending.size} pending deletion(s)")
        for (item in pending) {
            val ok = try {
                when (item.kind) {
                    "message" -> api.deleteMessage(item.targetId, "Bearer $token").isSuccess
                    "group_message" -> api.deleteGroupMessage(item.groupId, item.targetId).isSuccess
                    "history" -> api.deleteChatHistoryWithUser(
                        item.targetId,
                        item.scope.ifBlank { "one_side" }
                    ).isSuccess
                    else -> true
                }
            } catch (e: Exception) {
                Log.w(TAG, "Deletion replay failed for ${item.kind}:${item.targetId}: ${e.message}")
                false
            }
            if (!ok) break
            PendingDeletionStore.remove(context, item.id)
        }
    }

    private suspend fun markLocalMessageDelivered(localMessageId: String, serverMessageId: String?) {
        if (localMessageId.isBlank()) return
        val messageDao = db?.messageDao() ?: return
        try {
            val message = messageDao.getMessageById(localMessageId) ?: return
            if (!serverMessageId.isNullOrBlank() && serverMessageId != localMessageId) {
                messageDao.updateMessageId(localMessageId, serverMessageId)
                messageDao.updateMessage(message.copy(messageId = serverMessageId, syncState = "synced"))
            } else {
                messageDao.updateMessage(message.copy(syncState = "synced"))
            }
        } catch (e: Exception) {
            Log.w(TAG, "Could not update local message $localMessageId: ${e.message}")
        }
    }
}
