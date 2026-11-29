package com.freetime.app.data.repository

import android.content.Context
import com.freetime.app.api.FreeTimeApiService
import com.freetime.app.data.local.SharedPreferencesHelper
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONObject

class CallRepository(
    private val prefs: SharedPreferencesHelper,
    private val context: Context
) {
    private val apiService = FreeTimeApiService(context)
    private val _callHistory = MutableStateFlow<List<String>>(emptyList())
    val callHistory: StateFlow<List<String>> = _callHistory

    suspend fun initiateCall(recipientId: String, callType: String = "voice"): Result<String> {
        return try {
            val result = apiService.initiateSimpleCall(recipientId, callType)
            val error = result.exceptionOrNull()
            if (error == null) {
                val callId = result.getOrThrow()
                addToHistory("$callType call to $recipientId (ID: $callId)")
                Result.success(callId)
            } else {
                Result.failure(error)
            }
        } catch (e: Exception) {
            e.printStackTrace()
            Result.failure(e)
        }
    }

    suspend fun answerCall(callId: String, answerSdp: String): Result<String> {
        return try {
            val result = apiService.answerCall(callId, answerSdp)
            val error = result.exceptionOrNull()
            if (error == null) {
                val response = result.getOrThrow()
                addToHistory("Answered call $callId")
                Result.success(response.callId)
            } else {
                Result.failure(error)
            }
        } catch (e: Exception) {
            e.printStackTrace()
            Result.failure(e)
        }
    }

    suspend fun endCall(callId: String): Result<String> {
        return try {
            val result = apiService.endCall(callId)
            val error = result.exceptionOrNull()
            if (error == null) {
                val response = result.getOrThrow()
                addToHistory("Ended call $callId")
                Result.success(response)
            } else {
                Result.failure(error)
            }
        } catch (e: Exception) {
            e.printStackTrace()
            Result.failure(e)
        }
    }

    suspend fun rejectCall(callId: String): Result<String> {
        return try {
            val result = apiService.rejectCall(callId, "")
            val error = result.exceptionOrNull()
            if (error == null) {
                val response = result.getOrThrow()
                addToHistory("Rejected call $callId")
                Result.success(response)
            } else {
                Result.failure(error)
            }
        } catch (e: Exception) {
            e.printStackTrace()
            Result.failure(e)
        }
    }

    fun getCallHistoryFlow(): Flow<List<String>> = _callHistory

    fun clearCallHistory() {
        _callHistory.value = emptyList()
    }

    suspend fun addCallCandidate(callId: String, candidate: String): Result<Unit> {
        return try {
            apiService.addCallCandidate(callId, candidate)
        } catch (e: Exception) {
            e.printStackTrace()
            Result.failure(e)
        }
    }

    suspend fun getCall(callId: String): Result<JSONObject> {
        return try {
            apiService.getCall(callId)
        } catch (e: Exception) {
            e.printStackTrace()
            Result.failure(e)
        }
    }

    suspend fun deleteCall(callId: String): Result<Unit> {
        return try {
            apiService.deleteCall(callId)
        } catch (e: Exception) {
            e.printStackTrace()
            Result.failure(e)
        }
    }

    private fun addToHistory(entry: String) {
        val currentHistory = _callHistory.value.toMutableList()
        currentHistory.add(0, entry)
        _callHistory.value = currentHistory.take(20)
    }
}
