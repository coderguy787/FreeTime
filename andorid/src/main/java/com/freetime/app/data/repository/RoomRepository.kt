@file:Suppress("UNUSED_PARAMETER", "NO_CAST_NEEDED", "DEPRECATION")

package com.freetime.app.data.repository

import com.freetime.app.data.models.Room
import com.freetime.app.data.models.RoomMember
import com.freetime.app.data.network.ApiClient
import com.freetime.app.data.network.CreateRoomRequestDto
import com.freetime.app.data.local.SharedPreferencesHelper
import android.content.Context
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

// rooms are server-backed, params kept for older call sites
class RoomRepository(private val context: Context? = null) {
    private val apiService = ApiClient.getInstance()

    suspend fun getRooms() = emptyList<Any>()

    suspend fun getRoom(roomId: String): Room? {
        return try {
            val prefs = context?.let { SharedPreferencesHelper(it) }
            val token = prefs?.getToken()
            if (token.isNullOrEmpty()) return null

            null
        } catch (e: Exception) {
            null
        }
    }

    fun getRoomsFlow(): Flow<List<Any>> = flow {
        try {
            val prefs = context?.let { SharedPreferencesHelper(it) }
            val token = prefs?.getToken()
            if (token.isNullOrEmpty()) {
                emit(emptyList())
                return@flow
            }

            val response = apiService.searchRooms("", "Bearer $token")
            if (response.isSuccessful && response.body() != null) {
                emit((response.body() ?: emptyList()).map { it as Any })
            } else {
                emit(emptyList())
            }
        } catch (e: Exception) {
            emit(emptyList())
        }
    }

    suspend fun createRoom(roomName: String, description: String? = null): String {
        return try {
            val prefs = context?.let { SharedPreferencesHelper(it) }
            val token = prefs?.getToken() ?: throw Exception("User not authenticated")

            // send both the new and legacy keys in the request body
            val request = CreateRoomRequestDto(
                roomName = roomName,
                channelName = roomName,
                roomDescription = description,
                channelDescription = description
            )

            val response = apiService.createRoom(request, "Bearer $token")
            if (response.isSuccessful && response.body() != null) {
                response.body()?.resolveRoomId() ?: throw Exception("Room response body is null")
            } else {
                throw Exception("Failed to create room")
            }
        } catch (e: Exception) {
            throw e
        }
    }

    suspend fun subscribeToRoom(roomId: String): Boolean {
        return try {
            val prefs = context?.let { SharedPreferencesHelper(it) }
            val token = prefs?.getToken() ?: throw Exception("User not authenticated")

            val request = com.freetime.app.data.network.SubscribeRoomRequestDto(
                roomId = roomId,
                channelId = roomId
            )
            val response = apiService.subscribeToRoom(roomId, request, "Bearer $token")
            response.isSuccessful
        } catch (e: Exception) {
            false
        }
    }

    suspend fun unsubscribeFromRoom(roomId: String): Boolean {
        return try {
            val prefs = context?.let { SharedPreferencesHelper(it) }
            val token = prefs?.getToken() ?: throw Exception("User not authenticated")

            val request = com.freetime.app.data.network.UnsubscribeRoomRequestDto(
                roomId = roomId,
                channelId = roomId
            )
            val response = apiService.unsubscribeFromRoom(roomId, request, "Bearer $token")
            response.isSuccessful
        } catch (e: Exception) {
            false
        }
    }

    suspend fun getRoomMembers(roomId: String): List<RoomMember> = emptyList()

    suspend fun promoteMember(roomId: String, userId: String) {
    }

    suspend fun demoteMember(roomId: String, userId: String) {
    }

    suspend fun muteMember(roomId: String, userId: String) {
    }

    suspend fun unmuteMember(roomId: String, userId: String) {
    }

    suspend fun removeMember(roomId: String, userId: String) {
    }

    suspend fun updateRoomPrivacy(roomId: String, isPrivate: Boolean) {
    }

    // --- legacy names kept as deprecated aliases ---

    @Deprecated("Use getRooms()")
    suspend fun getChannels() = getRooms()

    @Deprecated("Use getRoom()")
    suspend fun getChannel(roomId: String) = getRoom(roomId)

    @Deprecated("Use getRoomsFlow()")
    fun getChannelsFlow(): Flow<List<Any>> = getRoomsFlow()

    @Deprecated("Use createRoom()")
    suspend fun createChannel(roomName: String, description: String? = null) = createRoom(roomName, description)

    @Deprecated("Use subscribeToRoom()")
    suspend fun subscribeToChannel(roomId: String) = subscribeToRoom(roomId)

    @Deprecated("Use unsubscribeFromRoom()")
    suspend fun unsubscribeFromChannel(roomId: String) = unsubscribeFromRoom(roomId)

    @Deprecated("Use getRoomMembers()")
    suspend fun getChannelMembers(roomId: String) = getRoomMembers(roomId)

    @Deprecated("Use updateRoomPrivacy()")
    suspend fun updateChannelPrivacy(roomId: String, isPrivate: Boolean) = updateRoomPrivacy(roomId, isPrivate)
}
