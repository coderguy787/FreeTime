package com.freetime.app.services

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.util.Log
import org.webrtc.AudioTrack
import org.webrtc.MediaStreamTrack

class CallAudioRouter(private val context: Context) {
    private var audioFocusRequest: AudioFocusRequest? = null
    private val audioManager: AudioManager =
        context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private var previousAudioMode = 0
    private var previousSpeakerphoneOn = false

    fun initializeCallAudio(useSpeaker: Boolean = false) {
        Log.d(TAG, " Initializing call audio (useSpeaker=$useSpeaker)")
        try {
            previousAudioMode = audioManager.mode
            previousSpeakerphoneOn = audioManager.isSpeakerphoneOn
            Log.d(TAG, " Saved audio state: mode=$previousAudioMode, speaker=$previousSpeakerphoneOn")
            Log.d(TAG, " Setting audio mode to MODE_IN_COMMUNICATION (value=2)")
            try {
                audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
            } catch (_: Exception) {
                try { audioManager.mode = AudioManager.MODE_IN_CALL } catch (_: Exception) {}
            }
            try { audioManager.isMicrophoneMute = false } catch (_: Exception) {}
            Log.d(TAG, " Audio mode set to: ${audioManager.mode}")
            Log.d(TAG, " Requesting audio focus for VOICE_COMMUNICATION")
            requestAudioFocus()
            Log.d(TAG, " Audio focus requested")
            Log.d(TAG, " Setting speakerphone to: $useSpeaker")
            audioManager.isSpeakerphoneOn = useSpeaker
            Log.d(TAG, " Speakerphone enabled: ${audioManager.isSpeakerphoneOn}")
            Log.d(TAG, " Call audio initialized - Mode: IN_COMMUNICATION, Speaker: $useSpeaker")
        } catch (e: Exception) {
            Log.e(TAG, " Failed to initialize audio: ${e.message}", e)
            e.printStackTrace()
        }
    }

    fun routeRemoteAudio(audioTrack: AudioTrack, useSpeaker: Boolean = false) {
        Log.d(TAG, " Routing remote audio track (speaker=$useSpeaker)")
        try {
            Log.d(TAG, " Enabling remote audio track...")
            audioTrack.setEnabled(true)
            val trackEnabled = audioTrack.enabled()
            Log.d(TAG, " Remote audio track enabled: $trackEnabled")
            Log.d(TAG, " Setting speakerphone to: $useSpeaker")
            audioManager.isSpeakerphoneOn = useSpeaker
            val speakerActual = audioManager.isSpeakerphoneOn
            Log.d(TAG, " Speakerphone is now: $speakerActual")
            Log.d(TAG, " Ensuring audio focus is held...")
            requestAudioFocus()
            Log.d(TAG, " Audio focus maintained")
            Log.d(TAG, " Remote audio routed successfully (speaker=$speakerActual)")
        } catch (e: Exception) {
            Log.e(TAG, " Failed to route remote audio: ${e.message}", e)
            e.printStackTrace()
        }
    }

    fun setMicrophoneEnabled(enabled: Boolean) {
        Log.d(TAG, " Setting microphone enabled=$enabled")
    }

    fun setSpeakerphoneOn(enabled: Boolean) {
        try {
            audioManager.isSpeakerphoneOn = enabled
            Log.d(TAG, " Speakerphone set to: $enabled")
        } catch (e: Exception) {
            Log.e(TAG, " Failed to control speakerphone: ${e.message}", e)
        }
    }

    fun isSpeakerphoneOn(): Boolean {
        return try {
            audioManager.isSpeakerphoneOn
        } catch (e: Exception) {
            false
        }
    }

    fun cleanupCallAudio() {
        Log.d(TAG, " ========== CLEANING UP CALL AUDIO ==========")
        Log.d(TAG, " Current state: mode=${audioManager.mode}, speaker=${audioManager.isSpeakerphoneOn}")
        Log.d(TAG, " Previous state: mode=$previousAudioMode, speaker=$previousSpeakerphoneOn")
        try {
            Log.d(TAG, " Restoring audio mode to: $previousAudioMode")
            audioManager.mode = previousAudioMode
            Log.d(TAG, " Audio mode restored (now: ${audioManager.mode})")
            Log.d(TAG, " Restoring speakerphone to: $previousSpeakerphoneOn")
            audioManager.isSpeakerphoneOn = previousSpeakerphoneOn
            Log.d(TAG, " Speakerphone restored (now: ${audioManager.isSpeakerphoneOn})")
            Log.d(TAG, " Abandoning audio focus...")
            abandonAudioFocus()
            Log.d(TAG, " Audio focus abandoned")
            Log.d(TAG, " Audio cleaned up successfully")
            Log.d(TAG, " ========== AUDIO CLEANUP COMPLETE ==========")
        } catch (e: Exception) {
            Log.e(TAG, " Failed to cleanup audio: ${e.message}", e)
            e.printStackTrace()
        }
    }

    @Suppress("DEPRECATION")
    private fun requestAudioFocus() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val audioAttributes = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
                val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                    .setAudioAttributes(audioAttributes)
                    .setAcceptsDelayedFocusGain(false)
                    .build()
                audioFocusRequest = request
                val result = audioManager.requestAudioFocus(request)
                Log.d(TAG, " Audio focus requested: ${if (result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) "GRANTED" else "DENIED"}")
            } else {
                audioManager.requestAudioFocus(null, AudioManager.STREAM_VOICE_CALL, AudioManager.AUDIOFOCUS_GAIN)
                Log.d(TAG, " Audio focus requested (legacy)")
            }
        } catch (e: Exception) {
            Log.e(TAG, " Failed to request audio focus: ${e.message}", e)
        }
    }

    @Suppress("DEPRECATION")
    private fun abandonAudioFocus() {
        try {
            val request = audioFocusRequest
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && request != null) {
                audioManager.abandonAudioFocusRequest(request)
            } else {
                audioManager.abandonAudioFocus(null)
            }
            Log.d(TAG, " Audio focus abandoned")
        } catch (e: Exception) {
            Log.e(TAG, " Failed to abandon audio focus: ${e.message}", e)
        }
    }

    companion object {
        private const val TAG = "CallAudioRouter"
    }
}
