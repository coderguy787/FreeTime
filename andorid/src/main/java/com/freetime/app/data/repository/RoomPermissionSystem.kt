@file:Suppress("UNUSED_PARAMETER", "NO_CAST_NEEDED")

package com.freetime.app.data.repository

import android.util.Log
import com.freetime.app.data.local.SharedPreferencesHelper
import com.freetime.app.data.local.database.FreeTimeDatabase
import com.freetime.app.data.network.RawSocketHttpClient
import com.freetime.app.data.network.postResponse
import com.freetime.app.data.network.getResponse
import com.freetime.app.data.network.deleteResponse
import com.freetime.app.data.network.ApiClient
import com.freetime.app.data.models.RoomMember
import com.google.gson.Gson
import com.google.gson.JsonParser
import com.google.gson.JsonSyntaxException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class RoomPermissionSystem(
    private val database: FreeTimeDatabase,
    private val prefs: SharedPreferencesHelper
) {
    companion object {
        private const val TAG = "RoomPermissionSystem"
    }

    suspend fun canSendMessageInRoom(
        roomId: String,
        userId: String
    ): Result<RoomMessagePermission> = withContext(Dispatchers.IO) {
        try {
            val token = prefs.getToken() ?: return@withContext Result.failure(Exception("No auth token"))
            val baseUrl = ApiClient.getBaseUrl()

            Log.d(TAG, "Checking message permission for user $userId in room $roomId")

            val response = RawSocketHttpClient.getResponse(
                "$baseUrl/api/channels/$roomId/permissions/message",
                mapOf("Authorization" to "Bearer $token")
            )

            return@withContext if (response.statusCode == 200) {
                val permission = parseMessagePermission(response.body)
                Log.d(TAG, "Message permission: canMessage=${permission.canSendMessage}")
                Result.success(permission)
            } else {
                Log.e(TAG, "Failed to check permissions: ${response.statusCode}")
                Result.failure(Exception("Failed to check message permissions"))
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error checking message permission", e)
            Result.failure(e)
        }
    }

    suspend fun sendRoomMessage(
        roomId: String,
        content: String
    ): Result<RoomMessageResponse> = withContext(Dispatchers.IO) {
        try {
            val token = prefs.getToken() ?: return@withContext Result.failure(Exception("No auth token"))
            val baseUrl = ApiClient.getBaseUrl()

            Log.d(TAG, "Sending message to room: $roomId")

            // check permissions locally before calling the server
            val permissionResult = canSendMessageInRoom(roomId, prefs.getUserId() ?: "")
            if (permissionResult.isFailure) {
                return@withContext Result.failure(Exception("Permission denied"))
            }

            val permission = permissionResult.getOrNull()
            if (permission != null && !permission.canSendMessage) {
                return@withContext Result.failure(
                    Exception("Cannot send message: ${permission.reason ?: "Permission denied"}")
                )
            }

            val response = RawSocketHttpClient.postResponse(
                "$baseUrl/api/channels/$roomId/messages",
                "{\"content\": \"$content\"}",
                mapOf(
                    "Authorization" to "Bearer $token",
                    "Content-Type" to "application/json"
                )
            )

            return@withContext if (response.statusCode == 201) {
                Log.d(TAG, "Message sent successfully to room $roomId")
                Result.success(RoomMessageResponse(
                    success = true,
                    message = "Message sent",
                    messageId = extractMessageId(response.body)
                ))
            } else {
                Log.e(TAG, "Failed to send message: ${response.statusCode}")
                Result.failure(Exception("Failed to send message"))
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error sending room message", e)
            Result.failure(e)
        }
    }

    suspend fun promoteToRoomAdmin(
        roomId: String,
        memberId: String
    ): Result<Boolean> = withContext(Dispatchers.IO) {
        try {
            val token = prefs.getToken() ?: return@withContext Result.failure(Exception("No auth token"))
            val baseUrl = ApiClient.getBaseUrl()

            Log.d(TAG, "Promoting user $memberId to admin in room $roomId")

            val response = RawSocketHttpClient.postResponse(
                "$baseUrl/api/channels/$roomId/members/$memberId/promote",
                "{}",
                mapOf(
                    "Authorization" to "Bearer $token",
                    "Content-Type" to "application/json"
                )
            )

            return@withContext if (response.statusCode == 200) {
                Log.d(TAG, "User promoted to admin successfully")
                Result.success(true)
            } else {
                Log.e(TAG, "Failed to promote user: ${response.statusCode}")
                Result.failure(Exception("Failed to promote user"))
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error promoting user", e)
            Result.failure(e)
        }
    }

    suspend fun demoteFromRoomAdmin(
        roomId: String,
        adminId: String
    ): Result<Boolean> = withContext(Dispatchers.IO) {
        try {
            val token = prefs.getToken() ?: return@withContext Result.failure(Exception("No auth token"))
            val baseUrl = ApiClient.getBaseUrl()

            Log.d(TAG, "Demoting user $adminId from admin in room $roomId")

            val response = RawSocketHttpClient.postResponse(
                "$baseUrl/api/channels/$roomId/members/$adminId/demote",
                "{}",
                mapOf(
                    "Authorization" to "Bearer $token",
                    "Content-Type" to "application/json"
                )
            )

            return@withContext if (response.statusCode == 200) {
                Log.d(TAG, "User demoted successfully")
                Result.success(true)
            } else {
                Log.e(TAG, "Failed to demote user: ${response.statusCode}")
                Result.failure(Exception("Failed to demote user"))
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error demoting user", e)
            Result.failure(e)
        }
    }

    suspend fun getRoomMembers(
        roomId: String
    ): Result<List<RoomMember>> = withContext(Dispatchers.IO) {
        try {
            val token = prefs.getToken() ?: return@withContext Result.failure(Exception("No auth token"))
            val baseUrl = ApiClient.getBaseUrl()

            Log.d(TAG, "Fetching members for room: $roomId")

            val response = RawSocketHttpClient.getResponse(
                "$baseUrl/api/channels/$roomId/members",
                mapOf("Authorization" to "Bearer $token")
            )

            return@withContext if (response.statusCode == 200) {
                val members = parseRoomMembers(response.body)
                Log.d(TAG, "Retrieved ${members.size} room members")
                Result.success(members)
            } else {
                Log.e(TAG, "Failed to fetch members: ${response.statusCode}")
                Result.failure(Exception("Failed to fetch members"))
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error fetching room members", e)
            Result.failure(e)
        }
    }

    suspend fun deleteRoomMessage(
        roomId: String,
        messageId: String,
        _reason: String = "Removed by moderator"
    ): Result<Boolean> = withContext(Dispatchers.IO) {
        try {
            val token = prefs.getToken() ?: return@withContext Result.failure(Exception("No auth token"))
            val baseUrl = ApiClient.getBaseUrl()

            Log.d(TAG, "Deleting message $messageId from room $roomId")

            val response = RawSocketHttpClient.deleteResponse(
                "$baseUrl/api/channels/$roomId/messages/$messageId",
                mapOf(
                    "Authorization" to "Bearer $token",
                    "Content-Type" to "application/json"
                )
            )

            return@withContext if (response.statusCode == 200) {
                Log.d(TAG, "Message deleted successfully")
                Result.success(true)
            } else {
                Log.e(TAG, "Failed to delete message: ${response.statusCode}")
                Result.failure(Exception("Failed to delete message"))
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error deleting message", e)
            Result.failure(e)
        }
    }

    suspend fun getRoomInfo(
        roomId: String
    ): Result<RoomInfo> = withContext(Dispatchers.IO) {
        try {
            val token = prefs.getToken() ?: return@withContext Result.failure(Exception("No auth token"))
            val baseUrl = ApiClient.getBaseUrl()

            Log.d(TAG, "Fetching room info: $roomId")

            val response = RawSocketHttpClient.getResponse(
                "$baseUrl/api/channels/$roomId",
                mapOf("Authorization" to "Bearer $token")
            )

            return@withContext if (response.statusCode == 200) {
                val roomInfo = parseRoomInfo(response.body)
                Log.d(TAG, "Retrieved room info: ${roomInfo.name}")
                Result.success(roomInfo)
            } else {
                Log.e(TAG, "Failed to fetch room info: ${response.statusCode}")
                Result.failure(Exception("Failed to fetch room info"))
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error fetching room info", e)
            Result.failure(e)
        }
    }

    private fun parseMessagePermission(jsonBody: String): RoomMessagePermission {
        return try {
            val gson = Gson()
            gson.fromJson(jsonBody, RoomMessagePermission::class.java)
                ?: throw Exception("Null response")
        } catch (e: JsonSyntaxException) {
            Log.e(TAG, "Failed to parse message permission - invalid JSON", e)
            RoomMessagePermission(
                canSendMessage = false,
                reason = "Error parsing permissions",
                role = "none",
                permissionType = "unknown"
            )
        } catch (e: Exception) {
            Log.e(TAG, "Failed to parse message permission", e)
            RoomMessagePermission(
                canSendMessage = false,
                reason = "Error parsing permissions",
                role = "none",
                permissionType = "unknown"
            )
        }
    }

    private fun parseRoomMembers(jsonBody: String): List<RoomMember> {
        return try {
            val gson = Gson()
            val jsonArray = JsonParser.parseString(jsonBody).asJsonArray
            val members = mutableListOf<RoomMember>()

            for (element in jsonArray) {
                try {
                    val member = gson.fromJson(element, RoomMember::class.java)
                    members.add(member)
                } catch (e: JsonSyntaxException) {
                    Log.e(TAG, "Failed to parse individual room member", e)
                }
            }
            members
        } catch (e: Exception) {
            Log.e(TAG, "Failed to parse room members", e)
            emptyList()
        }
    }

    private fun parseRoomInfo(jsonBody: String): RoomInfo {
        return try {
            val gson = Gson()
            gson.fromJson(jsonBody, RoomInfo::class.java)
                ?: throw Exception("Null response")
        } catch (e: JsonSyntaxException) {
            Log.e(TAG, "Failed to parse room info - invalid JSON", e)
            RoomInfo(
                roomId = "",
                name = "",
                description = "",
                type = "unknown",
                isAdminOnly = false,
                adminIds = emptyList(),
                memberCount = 0,
                createdAt = 0
            )
        } catch (e: Exception) {
            Log.e(TAG, "Failed to parse room info", e)
            RoomInfo(
                roomId = "",
                name = "",
                description = "",
                type = "unknown",
                isAdminOnly = false,
                adminIds = emptyList(),
                memberCount = 0,
                createdAt = 0
            )
        }
    }

    private fun extractMessageId(jsonBody: String): String {
        return try {
            val gson = Gson()
            val jsonObject = gson.fromJson(jsonBody, com.google.gson.JsonObject::class.java)
            jsonObject.get("messageId")?.asString ?: "unknown"
        } catch (e: Exception) {
            Log.e(TAG, "Failed to extract message ID", e)
            "unknown"
        }
    }

    @Deprecated("Use canSendMessageInRoom()")
    suspend fun canSendMessageInChannel(roomId: String, userId: String) = canSendMessageInRoom(roomId, userId)

    @Deprecated("Use sendRoomMessage()")
    suspend fun sendChannelMessage(roomId: String, content: String) = sendRoomMessage(roomId, content)

    @Deprecated("Use promoteToRoomAdmin()")
    suspend fun promoteToChannelAdmin(roomId: String, memberId: String) = promoteToRoomAdmin(roomId, memberId)

    @Deprecated("Use demoteFromRoomAdmin()")
    suspend fun demoteFromChannelAdmin(roomId: String, adminId: String) = demoteFromRoomAdmin(roomId, adminId)

    @Deprecated("Use getRoomMembers()")
    suspend fun getChannelMembers(roomId: String) = getRoomMembers(roomId)

    @Deprecated("Use deleteRoomMessage()")
    suspend fun deleteChannelMessage(roomId: String, messageId: String, reason: String = "Removed by moderator") =
        deleteRoomMessage(roomId, messageId, reason)

    @Deprecated("Use getRoomInfo()")
    suspend fun getChannelInfo(roomId: String) = getRoomInfo(roomId)
}

data class RoomMessageResponse(
    val success: Boolean,
    val message: String,
    val messageId: String?
)

data class RoomMessagePermission(
    val canSendMessage: Boolean,
    val reason: String?,
    val role: String,
    val permissionType: String
)

data class RoomInfo(
    val roomId: String = "",
    // legacy wire spelling, accepted when roomId is absent
    val channelId: String = "",
    val name: String = "",
    val description: String = "",
    val type: String = "unknown",
    val isAdminOnly: Boolean = false,
    val adminIds: List<String> = emptyList(),
    val memberCount: Int = 0,
    val createdAt: Long = 0
) {
    fun resolveRoomId(): String = roomId.ifBlank { channelId }
}

@Deprecated("Use RoomMessageResponse")
typealias ChannelMessageResponse = RoomMessageResponse

@Deprecated("Use RoomMessagePermission")
typealias ChannelMessagePermission = RoomMessagePermission

@Deprecated("Use RoomInfo")
typealias ChannelInfo = RoomInfo

@Deprecated("Use RoomPermissionSystem")
typealias ChannelPermissionSystem = RoomPermissionSystem
