package com.freetime.app.services

import android.util.Log
import com.freetime.app.model.CallState
import java.util.concurrent.locks.ReentrantReadWriteLock

class CallStateManager {
    private var currentState: CallState? = null
    private val lock = ReentrantReadWriteLock()
    private var currentCallId = ""
    private val listeners = mutableListOf<(CallState?) -> Unit>()

    fun getState(): CallState? = lock.readLock().let { readLock ->
        readLock.lock()
        try {
            currentState
        } finally {
            readLock.unlock()
        }
    }

    fun getCallId(): String = lock.readLock().let { readLock ->
        readLock.lock()
        try {
            currentCallId
        } finally {
            readLock.unlock()
        }
    }

    fun isCallActive(): Boolean = lock.readLock().let { readLock ->
        readLock.lock()
        try {
            currentState == CallState.ACTIVE ||
                currentState == CallState.RINGING ||
                currentState == CallState.CONNECTING
        } finally {
            readLock.unlock()
        }
    }

    fun updateState(newState: CallState, callId: String = ""): Boolean = withWriteLock {
        val previousState = currentState
        if (!isValidTransition(previousState, newState)) {
            Log.w(TAG, "Invalid state transition: $previousState -> $newState. Ignoring.")
            false
        } else {
            currentState = newState
            if (callId.isNotEmpty()) {
                currentCallId = callId
            }
            Log.d(TAG, "CallState transition: $previousState -> $newState (callId=$currentCallId)")
            listeners.forEach { it(newState) }
            true
        }
    }

    fun clearState() = withWriteLock {
        currentState = null
        currentCallId = ""
        Log.d(TAG, "Call state cleared")
        listeners.forEach { it(null) }
    }

    fun addListener(listener: (CallState?) -> Unit): Boolean = withWriteLock {
        listeners.add(listener)
    }

    fun removeListener(listener: (CallState?) -> Unit): Boolean = withWriteLock {
        listeners.remove(listener)
    }

    private fun isValidTransition(from: CallState?, to: CallState?): Boolean {
        if (from == null) return true
        if (from == CallState.INITIATING && (to == CallState.RINGING || to == CallState.FAILED)) return true
        if (from == CallState.RINGING && (to == CallState.ACTIVE || to == CallState.CONNECTING || to == CallState.ENDED || to == CallState.FAILED)) return true
        if (from == CallState.CONNECTING && (to == CallState.ACTIVE || to == CallState.ENDED || to == CallState.FAILED)) return true
        if (from == CallState.ACTIVE && (to == CallState.ENDED || to == CallState.FAILED)) return true
        if ((from == CallState.FAILED || from == CallState.ENDED) && to == null) return true
        return from == to
    }

    // stdlib's write {} does the same read-hold release dance, spelled out here to keep it explicit
    private inline fun <T> withWriteLock(block: () -> T): T {
        val readLock = lock.readLock()
        val readHoldCount = if (lock.writeHoldCount == 0) lock.readHoldCount else 0
        repeat(readHoldCount) { readLock.unlock() }
        val writeLock = lock.writeLock()
        writeLock.lock()
        try {
            return block()
        } finally {
            repeat(readHoldCount) { readLock.lock() }
            writeLock.unlock()
        }
    }

    companion object {
        private const val TAG = "CallStateManager"
    }
}
