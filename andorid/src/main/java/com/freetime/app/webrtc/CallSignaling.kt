package com.freetime.app.webrtc

import android.util.Log
import kotlinx.coroutines.CoroutineScope
import org.webrtc.IceCandidate
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Process-wide scratch space for one active call's signalling.
 *
 * These buffers used to live in `remember { ... }` slots inside the
 * `ModernChatScreen` composable. Every extra remembered value added register
 * pressure to that already enormous method and pushed it past ART's verifier
 * limits (VerifyError: copy-cat1 ... MutableState). Keeping them here keeps
 * the composable lean and gives the socket listener and the peer-connection
 * factory one shared place to exchange candidates.
 */
object CallSignaling {

    private const val TAG = "FREETIME_CALL"

    private val answerGate = RemoteAnswerGate()

    /** One logical outgoing call at a time, keyed by recipient id. */
    @Volatile
    private var outgoingRecipient: String? = null

    /** Stable service key used before the server assigns a real call id. */
    @Volatile
    private var outgoingKey: String = ""

    /** Call ids whose end/reject REST request has already been sent. */
    private val terminatedCalls = ConcurrentHashMap.newKeySet<String>()

    @Volatile
    private var activeCallId: String = ""
    @Volatile
    private var activeRemoteUserId: String = ""
    @Volatile
    private var activeCallEnder: (() -> Unit)? = null
    @Volatile
    private var activeCallStartedAt: Long = 0L
    @Volatile
    private var waitingIncomingCallId: String = ""

    /**
     * Incoming SDP offers are stashed by call id so the ringing activity can
     * hand them to the chat screen without stuffing a multi-kilobyte SDP
     * string into an Intent or a navigation argument.
     */
    data class IncomingInfo(
        val callerId: String,
        val callerName: String,
        val callType: String,
        val offerSdp: String
    )

    private val incomingCalls = ConcurrentHashMap<String, IncomingInfo>()

    /**
     * Guards against answering the same call more than once.
     *
     * Several compositions of the chat screen can register socket listeners at
     * the same time (the chat is re-entered during call setup), and a single
     * tap on Accept then runs `performAccept` once per composition. Each run
     * builds a fresh SDP answer and posts it, which makes the server re-emit
     * `callAnswered` and leaves the caller applying an answer to an already
     * stable peer connection. Only the first accept for a call id may proceed.
     */
    private val acceptStarted = AtomicBoolean(false)
    private var acceptCallId = ""

    /** Local candidates gathered before the server returned a call id. */
    private val pendingLocalCandidates = mutableListOf<IceCandidate>()

    /** Remote candidates that arrived before a peer connection existed. */
    private val pendingRemoteCandidates = mutableListOf<IceCandidate>()

    fun reset() {
        answerGate.reset()
        synchronized(acceptStarted) {
            acceptCallId = ""
            acceptStarted.set(false)
        }
        synchronized(pendingLocalCandidates) { pendingLocalCandidates.clear() }
        synchronized(pendingRemoteCandidates) { pendingRemoteCandidates.clear() }
        outgoingRecipient = null
        outgoingKey = ""
        terminatedCalls.clear()
        // Incoming offers deliberately survive reset(): the ringing activity
        // hands them to the chat screen after reset() has run for the caller.
    }

    /** Claims the single outgoing-call slot. Returns false for duplicate taps. */
    @Synchronized
    fun beginOutgoing(recipientId: String): Boolean {
        if (recipientId.isEmpty()) return false
        if (outgoingRecipient != null) {
            Log.d(TAG, "Outgoing call to $outgoingRecipient still in progress - ignoring call to $recipientId")
            return false
        }
        outgoingRecipient = recipientId
        outgoingKey = "outgoing:$recipientId"
        return true
    }

    /** Key for the foreground service while the call id is still unknown. */
    fun currentOutgoingKey(): String = outgoingKey

    /** Releases the outgoing-call slot after failure, end or rejection. */
    @Synchronized
    fun endOutgoing(recipientId: String? = null) {
        if (recipientId == null || outgoingRecipient == recipientId) {
            outgoingRecipient = null
            outgoingKey = ""
        }
    }

    /** Only one REST end/reject request may be sent for a given call id. */
    fun beginTerminate(callId: String): Boolean {
        if (callId.isEmpty()) return true
        val claimed = terminatedCalls.add(callId)
        if (!claimed) Log.d(TAG, "Terminate already requested for $callId - ignoring duplicate")
        return claimed
    }

    fun endTerminate(callId: String) {
        if (callId.isNotEmpty()) terminatedCalls.remove(callId)
    }

    /** Stores an incoming offer so any entry point can recover it later. */
    fun rememberIncoming(
        callId: String,
        callerId: String,
        callerName: String,
        callType: String,
        offerSdp: String
    ) {
        if (callId.isEmpty()) return
        incomingCalls[callId] = IncomingInfo(callerId, callerName, callType, offerSdp)
    }

    fun incomingInfo(callId: String): IncomingInfo? = incomingCalls[callId]

    /** Consumes the stored offer exactly once. */
    fun takeIncomingOffer(callId: String): String = incomingCalls[callId]?.offerSdp.orEmpty()

    fun forgetIncoming(callId: String) {
        if (callId.isNotEmpty()) incomingCalls.remove(callId)
    }

    /**
     * Claims the right to answer [callId]. Returns false when another
     * composition (or a duplicate UI event) already started answering it.
     */
    fun beginAccept(callId: String): Boolean {
        synchronized(acceptStarted) {
            if (acceptCallId != callId) {
                acceptCallId = callId
                acceptStarted.set(false)
            }
            val claimed = acceptStarted.compareAndSet(false, true)
            if (!claimed) Log.d(TAG, "Accept already in progress for $callId - ignoring duplicate")
            return claimed
        }
    }

    /** Releases the accept guard so the user can retry after a failure. */
    fun endAccept() {
        synchronized(acceptStarted) { acceptStarted.set(false) }
    }

    fun isAnswerApplied(): Boolean = answerGate.isApplied()

    fun applyAnswer(manager: WebRTCManager?, raw: String, scope: CoroutineScope): Boolean =
        answerGate.apply(manager, raw, scope)

    fun bufferLocalCandidate(candidate: IceCandidate) {
        synchronized(pendingLocalCandidates) { pendingLocalCandidates.add(candidate) }
    }

    fun takeLocalCandidates(): List<IceCandidate> =
        synchronized(pendingLocalCandidates) {
            val copy = pendingLocalCandidates.toList()
            pendingLocalCandidates.clear()
            copy
        }

    fun localCandidateCount(): Int =
        synchronized(pendingLocalCandidates) { pendingLocalCandidates.size }

    fun bufferRemoteCandidate(candidate: IceCandidate) {
        synchronized(pendingRemoteCandidates) { pendingRemoteCandidates.add(candidate) }
    }

    fun takeRemoteCandidates(): List<IceCandidate> =
        synchronized(pendingRemoteCandidates) {
            val copy = pendingRemoteCandidates.toList()
            pendingRemoteCandidates.clear()
            copy
        }

    fun remoteCandidateCount(): Int =
        synchronized(pendingRemoteCandidates) { pendingRemoteCandidates.size }

    @Synchronized
    fun registerActiveCall(callId: String, remoteUserId: String, onEnd: () -> Unit) {
        if (callId.isBlank()) return
        // If this call was waiting, promote it to active.
        if (waitingIncomingCallId == callId) {
            waitingIncomingCallId = ""
        }
        activeCallId = callId
        activeRemoteUserId = remoteUserId
        activeCallEnder = onEnd
        activeCallStartedAt = System.currentTimeMillis()
        Log.d(TAG, "Registered active call $callId with $remoteUserId")
    }

    @Synchronized
    fun clearActiveCall(callId: String? = null) {
        if (callId.isNullOrBlank() || activeCallId == callId) {
            Log.d(TAG, "Clearing active call $activeCallId")
            activeCallId = ""
            activeRemoteUserId = ""
            activeCallEnder = null
        }
        if (callId.isNullOrBlank() || waitingIncomingCallId == callId) {
            if (waitingIncomingCallId.isNotBlank()) Log.d(TAG, "Clearing waiting incoming call $waitingIncomingCallId")
            waitingIncomingCallId = ""
        }
    }

    fun activeCallId(): String = activeCallId

    fun activeRemoteUserId(): String = activeRemoteUserId

    fun waitingIncomingCallId(): String = waitingIncomingCallId

    @Synchronized
    fun clearWaitingIncomingCall(callId: String? = null) {
        if (callId.isNullOrBlank() || waitingIncomingCallId == callId) {
            waitingIncomingCallId = ""
        }
    }

    @Synchronized
    fun isBusyForIncoming(incomingCallId: String): Boolean {
        // Clear stale active-call state so a previous call that did not clean up
        // cannot block new incoming calls forever.
        if (activeCallId.isNotBlank() && System.currentTimeMillis() - activeCallStartedAt > 120_000) {
            Log.d(TAG, "Clearing stale active call $activeCallId")
            activeCallId = ""
            activeRemoteUserId = ""
            activeCallEnder = null
            activeCallStartedAt = 0L
        }
        if (incomingCallId.isNotBlank() && (incomingCallId == activeCallId || incomingCallId == waitingIncomingCallId)) return false
        val hasActive = activeCallId.isNotBlank() || outgoingRecipient != null
        if (!hasActive) return false
        // Allow one waiting incoming call while already in a call; reject additional calls.
        if (waitingIncomingCallId.isBlank()) {
            waitingIncomingCallId = incomingCallId
            Log.d(TAG, "Allowing call-waiting incoming call $incomingCallId (active=$activeCallId)")
            return false
        }
        Log.d(TAG, "Rejecting extra incoming call $incomingCallId; waiting=$waitingIncomingCallId active=$activeCallId")
        return true
    }

    @Synchronized
    fun endActiveCallExcept(keepCallId: String) {
        val currentId = activeCallId
        if (currentId.isBlank() || currentId == keepCallId) return
        Log.d(TAG, "Ending active call $currentId to switch to $keepCallId")
        val ender = activeCallEnder
        // Clear first to avoid re-entrancy loops
        activeCallId = ""
        activeRemoteUserId = ""
        activeCallEnder = null
        try {
            ender?.invoke()
        } catch (e: Exception) {
            Log.e(TAG, "Failed to end active call $currentId: ${e.message}", e)
        }
    }

    fun log(message: String) {
        Log.d(TAG, message)
    }
}
