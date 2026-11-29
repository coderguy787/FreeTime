package com.freetime.app.p2p

import android.util.Log
import com.freetime.app.services.ServerStatusManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Decides when direct P2P mode is allowed to take over from the server.
 *
 * While the server is down for long enough - or no known peer has been
 * responsive for a while - emergency P2P is enabled so chat can continue
 * without the backend. As soon as the server is reachable again the mode
 * is turned off and normal delivery is preferred.
 */
object P2PEmergencyController {

    private const val CHECK_INTERVAL_MS = 15000L
    private const val PEER_RESPONSE_TIMEOUT_MS = 180000L
    private const val TAG = "P2PEmergency"

    private var lastServerUpTimeMs = 0L
    private var timerJob: Job? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _isEmergencyMode = MutableStateFlow(false)
    val isEmergencyMode: StateFlow<Boolean> = _isEmergencyMode.asStateFlow()

    private var peerLastSeenMsMap: MutableMap<String, Long> = LinkedHashMap()

    fun start() {
        if (timerJob?.isActive == true) return
        timerJob = scope.launch {
            while (isActive) {
                evaluate()
                delay(CHECK_INTERVAL_MS)
            }
        }
    }

    fun stop() {
        timerJob?.cancel()
        timerJob = null
    }

    fun markServerDown() {
        lastServerUpTimeMs = 0L
        evaluate()
    }

    fun markServerUp() {
        lastServerUpTimeMs = System.currentTimeMillis()
        if (_isEmergencyMode.value) {
            Log.i(TAG, "server back online - disabling emergency P2P")
            _isEmergencyMode.value = false
        }
    }

    fun peerSeen(peerId: String) {
        peerLastSeenMsMap[peerId] = System.currentTimeMillis()
    }

    fun peerGone(peerId: String) {
        peerLastSeenMsMap.remove(peerId)
    }

    fun isEmergencyActive(): Boolean {
        return _isEmergencyMode.value
    }

    private fun evaluate() {
        val serverDown = ServerStatusManager.isDown()
        if (!serverDown) {
            if (_isEmergencyMode.value) {
                Log.i(TAG, "network online - preferring normal mode")
                _isEmergencyMode.value = false
            }
            return
        }
        val now = System.currentTimeMillis()
        val downForMs = if (lastServerUpTimeMs == 0L) Long.MAX_VALUE else now - lastServerUpTimeMs
        val anyPeerResponsive = peerLastSeenMsMap.values.any { now - it < PEER_RESPONSE_TIMEOUT_MS }
        val activate = downForMs >= PEER_RESPONSE_TIMEOUT_MS || !anyPeerResponsive
        if (activate != _isEmergencyMode.value) {
            Log.i(
                TAG,
                "emergency P2P ${if (activate) "enabled" else "disabled"} " +
                        "(serverDown=$serverDown downForMs=$downForMs peerResponsive=$anyPeerResponsive)"
            )
            _isEmergencyMode.value = activate
        }
    }
}
