package com.freetime.app.viewmodel

import android.content.Context
import android.util.Log
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.freetime.app.api.FreeTimeApiService
import com.freetime.app.services.CallManagementService
import com.freetime.app.ui.components.CyberpunkTheme
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.webrtc.MediaStreamTrack

class CallViewModel(
    private val context: Context,
    private val callManager: CallManagementService,
    private val apiService: FreeTimeApiService
) : ViewModel() {

    private val _callId = MutableStateFlow<String?>(null)
    val callId: StateFlow<String?> = _callId.asStateFlow()

    private val _remoteName = MutableStateFlow("")
    val remoteName: StateFlow<String> = _remoteName.asStateFlow()

    private val _remoteUserId = MutableStateFlow("")
    val remoteUserId: StateFlow<String> = _remoteUserId.asStateFlow()

    private val _callType = MutableStateFlow(MediaStreamTrack.AUDIO_TRACK_KIND)
    val callType: StateFlow<String> = _callType.asStateFlow()

    private val _isVideoEnabled = MutableStateFlow(false)
    val isVideoEnabled: StateFlow<Boolean> = _isVideoEnabled.asStateFlow()

    private val _isMuted = MutableStateFlow(false)
    val isMuted: StateFlow<Boolean> = _isMuted.asStateFlow()

    private val _isSpeakerOn = MutableStateFlow(true)
    val isSpeakerOn: StateFlow<Boolean> = _isSpeakerOn.asStateFlow()

    private val _callDuration = MutableStateFlow(0L)
    val callDuration: StateFlow<Long> = _callDuration.asStateFlow()

    private val _connectionStatus = MutableStateFlow("connecting")
    val connectionStatus: StateFlow<String> = _connectionStatus.asStateFlow()

    private val _connectionQuality = MutableStateFlow("good")
    val connectionQuality: StateFlow<String> = _connectionQuality.asStateFlow()

    private val _isCallActive = MutableStateFlow(false)
    val isCallActive: StateFlow<Boolean> = _isCallActive.asStateFlow()

    private val _errorMessage = MutableStateFlow<String?>(null)
    val errorMessage: StateFlow<String?> = _errorMessage.asStateFlow()

    private var durationJob: Job? = null

    fun initiateCall(recipientId: String, recipientName: String, callType: String = MediaStreamTrack.AUDIO_TRACK_KIND) {
        viewModelScope.launch {
            try {
                Log.d(TAG, "Initiating $callType call to $recipientName")
                _remoteName.value = recipientName
                _remoteUserId.value = recipientId
                _callType.value = callType
                _isVideoEnabled.value = callType == MediaStreamTrack.VIDEO_TRACK_KIND
                _connectionStatus.value = "connecting"
                _isCallActive.value = true

                val managedCallType = if (callType == MediaStreamTrack.VIDEO_TRACK_KIND) {
                    CallManagementService.CallType.VIDEO
                } else {
                    CallManagementService.CallType.AUDIO
                }

                val result = callManager.initiateCall(recipientId, recipientName, managedCallType)
                val error = result.exceptionOrNull()
                if (error == null) {
                    val serverCallId = result.getOrThrow()
                    _callId.value = serverCallId
                    _connectionStatus.value = "connected"
                    startDurationTimer()
                    Log.d(TAG, " Call initiated: $serverCallId")
                } else {
                    _connectionStatus.value = "failed"
                    _errorMessage.value = "Failed to initiate call: ${error.message}"
                    _isCallActive.value = false
                    Log.e(TAG, " Call initiation failed: ${error.message}")
                }
            } catch (e: Exception) {
                _connectionStatus.value = "failed"
                _errorMessage.value = "Exception during call: ${e.message}"
                _isCallActive.value = false
                Log.e(TAG, "Exception: ${e.message}", e)
            }
        }
    }

    fun acceptCall(callId: String, remoteUserId: String, remoteName: String, callType: String = MediaStreamTrack.AUDIO_TRACK_KIND) {
        viewModelScope.launch {
            try {
                Log.d(TAG, "Accepting call from $remoteName")
                _callId.value = callId
                _remoteUserId.value = remoteUserId
                _remoteName.value = remoteName
                _callType.value = callType
                _isVideoEnabled.value = callType == MediaStreamTrack.VIDEO_TRACK_KIND
                _connectionStatus.value = "connected"
                _isCallActive.value = true
                startDurationTimer()
                Log.d(TAG, " Call accepted: $callId")
            } catch (e: Exception) {
                _errorMessage.value = "Failed to accept call: ${e.message}"
                _isCallActive.value = false
                Log.e(TAG, "Exception accepting call: ${e.message}")
            }
        }
    }

    fun toggleMute() {
        _isMuted.value = !_isMuted.value
        Log.d(TAG, if (_isMuted.value) " Muted" else " Unmuted")
    }

    fun toggleSpeaker() {
        _isSpeakerOn.value = !_isSpeakerOn.value
        Log.d(TAG, if (_isSpeakerOn.value) " Speaker on" else " Speaker off")
    }

    fun toggleVideo(enable: Boolean) {
        if (_callType.value == MediaStreamTrack.VIDEO_TRACK_KIND) {
            _isVideoEnabled.value = enable
            Log.d(TAG, if (enable) " Video enabled" else " Video disabled")
        }
    }

    fun endCall() {
        viewModelScope.launch {
            try {
                val currentCallId = _callId.value
                if (currentCallId != null) {
                    stopDurationTimer()
                    callManager.endCall(currentCallId)
                    _isCallActive.value = false
                    _connectionStatus.value = "disconnected"
                    clearCallState()
                    Log.d(TAG, " Call ended: $currentCallId, duration: ${_callDuration.value}s")
                }
            } catch (e: Exception) {
                _errorMessage.value = "Exception ending call: ${e.message}"
                _isCallActive.value = false
            }
        }
    }

    fun getFormattedDuration(durationSeconds: Long): String {
        val minutes = durationSeconds / 60
        val seconds = durationSeconds % 60
        return String.format("%02d:%02d", minutes, seconds)
    }

    fun getStatusColor(status: String): Color = when (status) {
        "disconnected" -> Color.Gray
        "failed" -> Color.Red
        "connecting" -> Color.Yellow
        "connected" -> CyberpunkTheme.PrimaryPurple
        else -> Color.White
    }

    override fun onCleared() {
        super.onCleared()
        stopDurationTimer()
    }

    private fun startDurationTimer() {
        stopDurationTimer()
        _callDuration.value = 0L
        durationJob = viewModelScope.launch {
            while (true) {
                delay(1000)
                _callDuration.value = _callDuration.value + 1
                _connectionQuality.value = when {
                    _callDuration.value < 5 -> "connecting"
                    _callDuration.value < 30 -> "excellent"
                    _callDuration.value < 300 -> "good"
                    else -> "fair"
                }
            }
        }
    }

    private fun stopDurationTimer() {
        durationJob?.cancel()
        durationJob = null
    }

    private fun clearCallState() {
        _callId.value = null
        _remoteName.value = ""
        _remoteUserId.value = ""
        _callType.value = MediaStreamTrack.AUDIO_TRACK_KIND
        _isVideoEnabled.value = false
        _isMuted.value = false
        _isSpeakerOn.value = true
        _callDuration.value = 0L
        _connectionStatus.value = "disconnected"
    }

    companion object {
        private const val TAG = "CallViewModel"
    }
}
