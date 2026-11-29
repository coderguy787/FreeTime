package com.freetime.app.webrtc

import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.json.JSONObject
import org.webrtc.SessionDescription
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Applies the remote call answer SDP exactly once.
 *
 * The answer can arrive twice (Socket.IO event and REST poll fallback), and
 * libwebrtc rejects a second setRemoteDescription on an established call.
 * Keeping this logic out of the Compose function also keeps
 * `ModernChatScreenKt` inside the ART verifier's method size limits, which a
 * large local function here used to exceed (VerifyError on startup).
 */
class RemoteAnswerGate {

    private val applied = AtomicBoolean(false)

    fun reset() {
        applied.set(false)
    }

    fun isApplied(): Boolean = applied.get()

    fun apply(manager: WebRTCManager?, raw: String, scope: CoroutineScope): Boolean {
        if (raw.isBlank()) return false
        if (!applied.compareAndSet(false, true)) {
            Log.d(TAG, "Remote answer already applied - ignoring duplicate")
            return true
        }
        val sdp = if (raw.trimStart().startsWith("{")) {
            try {
                JSONObject(raw).optString("sdp", raw)
            } catch (_: Exception) {
                raw
            }
        } else {
            raw
        }
        if (manager == null) {
            Log.e(TAG, "Remote answer arrived without a peer connection")
            applied.set(false)
            return false
        }
        scope.launch {
            try {
                manager.setRemoteDescriptionSuspend(
                    SessionDescription(SessionDescription.Type.ANSWER, sdp)
                )
                Log.d(TAG, "Remote answer applied (${sdp.length} chars)")
            } catch (e: Exception) {
                Log.e(TAG, "Failed to apply remote answer: ${e.message}")
                applied.set(false)
            }
        }
        return true
    }

    private companion object {
        const val TAG = "FREETIME_CALL"
    }
}
