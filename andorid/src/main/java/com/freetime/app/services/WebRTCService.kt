package com.freetime.app.services

import android.content.Context
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class WebRTCConnectionState {
    NEW,
    CONNECTING,
    CONNECTED,
    DISCONNECTED,
    FAILED,
    CLOSED
}

// webRTC support is disabled in this build, everything here is a stub
class WebRTCService(private val context: Context) {
    private val _connectionState = MutableStateFlow(WebRTCConnectionState.NEW)
    val connectionState: StateFlow<WebRTCConnectionState> = _connectionState.asStateFlow()

    private val _errorMessage = MutableStateFlow<String?>(null)
    val errorMessage: StateFlow<String?> = _errorMessage.asStateFlow()

    private val _iceCandidates = MutableStateFlow<List<Any>>(emptyList())
    val iceCandidates: StateFlow<List<Any>> = _iceCandidates.asStateFlow()

    var currentCallId: String? = null
        private set

    private var isInitiator = false

    init {
        Log.e(TAG, "WebRTC support is disabled - calls will not work without WebRTC dependency")
    }

    fun createPeerConnection(callId: String, isInitiator: Boolean = false): Boolean {
        Log.e(TAG, "WebRTC not available - cannot create peer connection")
        currentCallId = callId
        this.isInitiator = isInitiator
        _errorMessage.value = "WebRTC support is disabled. Please enable WebRTC dependency."
        return false
    }

    fun addLocalTracks(callType: String) {
        Log.e(TAG, "WebRTC not available - cannot add local tracks")
    }

    fun createOffer() {
        Log.e(TAG, "WebRTC not available - cannot create offer")
        _errorMessage.value = "WebRTC not available"
    }

    fun createAnswer(offer: Any) {
        Log.e(TAG, "WebRTC not available - cannot create answer")
        _errorMessage.value = "WebRTC not available"
    }

    fun handleRemoteDescription(description: Any) {
        Log.e(TAG, "WebRTC not available - cannot handle remote description")
    }

    fun handleIceCandidate(candidate: Any) {
        Log.e(TAG, "WebRTC not available - cannot handle ICE candidate")
    }

    fun endCall() {
        Log.d(TAG, "Ending call (WebRTC stub)")
        _connectionState.value = WebRTCConnectionState.DISCONNECTED
        currentCallId = null
    }

    fun cleanup() {
        Log.d(TAG, "Cleaning up WebRTC resources (stub)")
        _connectionState.value = WebRTCConnectionState.CLOSED
    }

    fun isConnected(): Boolean = _connectionState.value == WebRTCConnectionState.CONNECTED

    fun getOfferAsJson(): String? = null

    fun getAnswerAsJson(): String? = null

    companion object {
        private const val TAG = "WebRTCService"
    }
}
