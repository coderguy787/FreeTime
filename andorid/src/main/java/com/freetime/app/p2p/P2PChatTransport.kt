package com.freetime.app.p2p

import android.content.Context
import android.util.Log
import com.freetime.app.data.local.SharedPreferencesHelper
import com.freetime.app.data.local.database.FreeTimeDatabase
import com.freetime.app.data.local.database.MessageEntity
import com.freetime.app.data.local.encryption.EncryptionManager
import com.freetime.app.data.network.ApiClient
import com.freetime.app.data.network.SendMessageRequest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.io.File

/**
 * Bridges direct P2P delivery with the regular chat pipeline.
 *
 * Responsibilities:
 * - persist friend P2P tokens as peers;
 * - deliver chat messages over the local direct transport when allowed;
 * - persist inbound P2P messages and files so they appear in normal chat;
 * - flush offline-queued messages back to the server when it recovers.
 *
 * Some methods run synchronously on the caller's thread and others submit
 * work to [scope]; that mix is preserved so callers keep their timing.
 */
class P2PChatTransport(private val context: Context) {

    val database: FreeTimeDatabase
        get() = FreeTimeDatabase.getInstance(context)
    val messageDao
        get() = database.messageDao()
    val encryption
        get() = EncryptionManager(context)

    private val p2p: P2POfflineManager
        get() = P2POfflineManager.getInstance(context)
    private val scope = CoroutineScope(Dispatchers.IO)

    fun saveFriendToken(friendUserId: String, token: String, friendName: String?) {
        scope.launch {
            try {
                val peerDao = database.p2pPeerDao()
                val existing = peerDao.getPeer(friendUserId)
                peerDao.upsert(
                    com.freetime.app.data.local.database.P2PPeerEntity(
                        userId = friendUserId,
                        peerToken = token,
                        displayName = friendName ?: existing?.displayName,
                        lastSeenAt = System.currentTimeMillis(),
                        directSupported = true
                    )
                )
            } catch (e: Exception) {
                Log.e(TAG, "save friend token failed: ${e.message}")
            }
        }
    }

    fun resolvePeerByToken(token: String): String? {
        return try {
            runBlocking {
                FreeTimeDatabase.getInstance(context).p2pPeerDao().getPeerByToken(token)
            }?.userId
        } catch (e: Exception) {
            Log.e(TAG, "resolve peer token failed: ${e.message}")
            null
        }
    }

    fun canDeliverP2P(recipientId: String): Boolean {
        if (!p2p.isPeerConnected(recipientId)) return false
        return P2PEmergencyController.isEmergencyActive() ||
            com.freetime.app.services.ServerStatusManager.isDown()
    }

    fun connectByToken(friendToken: String, host: String, port: Int): Boolean {
        return p2p.connectByToken(friendToken, host, port)
    }

    fun deliverOfflineMessage(
        recipientId: String,
        localMessageId: String,
        content: String,
        senderId: String,
        replyToMessageId: String?,
        replayToUsername: String?,
        replyToText: String?
    ): Boolean {
        val sent = try {
            p2p.sendMessageToPeer(recipientId, content)
        } catch (e: Exception) {
            Log.e(TAG, "p2p send failed: ${e.message}")
            false
        }
        if (sent) {
            scope.launch {
                try {
                    messageDao.updateMessageId(localMessageId, "p2p_${System.currentTimeMillis()}_$recipientId")
                } catch (_: Exception) {
                }
            }
        }
        return sent
    }

    fun onPeerMessageReceived(senderId: String, content: String) {
        try {
            if (SharedPreferencesHelper(context).getUserId() == null) {
                return
            }
            val ts = System.currentTimeMillis()
            val enc = encryption.encrypt(content, "$senderId:$senderId")
            scope.launch {
                try {
                    messageDao.insertMessage(
                        MessageEntity(
                            messageId = "p2p_${ts}_$senderId",
                            chatId = senderId,
                            senderId = senderId,
                            contentEncrypted = enc,
                            timestamp = ts
                        )
                    )
                } catch (e: Exception) {
                    Log.e(TAG, "persist p2p message failed: ${e.message}")
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "persist p2p message failed: ${e.message}")
        }
    }

    fun sendFileOffline(
        recipientId: String,
        fileName: String,
        mimeType: String,
        fileData: ByteArray
    ): Boolean {
        val sent = try {
            p2p.sendFileToPeer(recipientId, fileName, fileData)
        } catch (e: Exception) {
            Log.e(TAG, "p2p file send failed: ${e.message}")
            false
        }
        try {
            val ts = System.currentTimeMillis()
            scope.launch {
                try {
                    messageDao.insertMessage(
                        MessageEntity(
                            messageId = "p2p_$ts",
                            chatId = recipientId,
                            senderId = SharedPreferencesHelper(context).getUserId() ?: "",
                            contentEncrypted = "",
                            timestamp = ts,
                            isRead = true,
                            mediaType = when {
                                mimeType.startsWith("video/") -> "video"
                                mimeType.startsWith("image/") -> "image"
                                else -> "file"
                            },
                            mediaName = fileName
                        )
                    )
                } catch (e: Exception) {
                    Log.e(TAG, "persist p2p file failed: ${e.message}")
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "persist p2p file failed: ${e.message}")
        }
        return sent
    }

    fun onPeerFileReceived(senderId: String, fileName: String, bytes: ByteArray) {
        try {
            val ts = System.currentTimeMillis()
            val dir = File(
                context.getExternalFilesDir(android.os.Environment.DIRECTORY_DOWNLOADS)
                    ?: context.filesDir,
                "P2P"
            )
            if (!dir.exists()) dir.mkdirs()
            val safeName = fileName.replace(Regex("[^A-Za-z0-9._-]"), "_")
            val file = File(dir, "P2P_${ts}_$safeName")
            file.writeBytes(bytes)
            val ext = safeName.substringAfterLast('.', "").lowercase()
            val mediaType = when (ext) {
                "jpg", "jpeg", "png", "gif", "webp" -> "image"
                "mp4", "mkv", "webm" -> "video"
                else -> "file"
            }
            scope.launch {
                try {
                    messageDao.insertMessage(
                        MessageEntity(
                            messageId = "p2p_${ts}_$senderId",
                            chatId = senderId,
                            senderId = senderId,
                            contentEncrypted = "",
                            mediaUrl = file.absolutePath,
                            timestamp = ts,
                            mediaType = mediaType,
                            mediaName = file.absolutePath
                        )
                    )
                } catch (e: Exception) {
                    Log.e(TAG, "persist p2p file receive failed: ${e.message}")
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "persist p2p file receive failed: ${e.message}")
        }
    }

    suspend fun flushPendingToServer() {
        val token = SharedPreferencesHelper(context).getToken()
        val myUserId = SharedPreferencesHelper(context).getUserId()
        if (token == null || myUserId == null) return
        try {
            val api = ApiClient.getInstance()
            val pending = messageDao.getMessagesBySyncState("pending").first()
            for (msg in pending) {
                try {
                    val request = SendMessageRequest(
                        recipientId = msg.chatId,
                        content = encryption.decrypt(
                            msg.contentEncrypted,
                            "${msg.chatId}:${msg.senderId}"
                        )
                    )
                    val response = api.sendMessage(request, "Bearer $token")
                    response.body()?._id?.let { serverId ->
                        messageDao.updateMessageId(msg.messageId, serverId)
                        messageDao.updateMessage(msg.copy(syncState = "synced"))
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "flush pending failed: ${e.message}")
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "flush pending failed: ${e.message}")
        }
    }

    companion object {
        private const val TAG = "P2PTransport"
    }
}
