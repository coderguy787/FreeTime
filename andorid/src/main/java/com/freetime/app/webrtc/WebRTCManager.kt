package com.freetime.app.webrtc

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.util.Log
import com.freetime.app.services.CallAudioRouter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import org.json.JSONObject
import org.webrtc.AudioSource
import org.webrtc.AudioTrack
import org.webrtc.Camera2Enumerator
import org.webrtc.DataChannel
import org.webrtc.DefaultVideoDecoderFactory
import org.webrtc.DefaultVideoEncoderFactory
import org.webrtc.EglBase
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.MediaStreamTrack
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpReceiver
import org.webrtc.RtpTransceiver
import org.webrtc.RTCStatsReport
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.SurfaceTextureHelper
import org.webrtc.VideoCapturer
import org.webrtc.VideoSource
import org.webrtc.VideoTrack
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class WebRTCManager(
    private val context: Context,
    private val onIceCandidate: (IceCandidate) -> Unit,
    private val onTrack: (MediaStream) -> Unit,
    private val onConnectionStateChanged: ((PeerConnection.PeerConnectionState) -> Unit)? = null,
    private val onIceConnectionFailed: ((PeerConnection.IceConnectionState?, Boolean) -> Unit)? = null
) {
    companion object {
        private const val TAG = "WebRTCManager"
        private const val AUDIO_TRACK_ID = "ARDAMSa0"
        private const val VIDEO_TRACK_ID = "ARDAMSv0"
        private const val ICE_CANDIDATE_DEBOUNCE_MS = 50L
    }

    private val audioRouter = CallAudioRouter(context)
    private val pendingIceCandidates = mutableListOf<IceCandidate>()
    // Remote candidates that arrived before the remote SDP. Adding those to a
    // PeerConnection in the "new"/"have-local-offer" state is rejected by
    // libwebrtc, so keep them until setRemoteDescription succeeds.
    @Volatile
    private var remoteDescriptionSet = false
    private val iceServers = listOf(
        PeerConnection.IceServer.builder("stun:stun.l.google.com:19302").createIceServer(),
        PeerConnection.IceServer.builder("stun:stun1.l.google.com:19302").createIceServer(),
        PeerConnection.IceServer.builder("stun:stun2.l.google.com:19302").createIceServer(),
        PeerConnection.IceServer.builder("turn:openrelay.metered.ca:80")
            .setUsername("openrelayproject")
            .setPassword("openrelayproject")
            .createIceServer(),
        PeerConnection.IceServer.builder("turn:openrelay.metered.ca:443")
            .setUsername("openrelayproject")
            .setPassword("openrelayproject")
            .createIceServer(),
        PeerConnection.IceServer.builder("turn:openrelay.metered.ca:443?transport=tcp")
            .setUsername("openrelayproject")
            .setPassword("openrelayproject")
            .createIceServer()
    )
    private val iceCandidateBuffer: MutableList<IceCandidate> = mutableListOf()

    init {
        WebRTCFactory.initialize(context)
        WebRTCFactory.setActiveManager(this)
    }

    private var iceCandidateScope: CoroutineScope? = CoroutineScope(Dispatchers.IO)

    private val peerConnectionObserver = object : PeerConnection.Observer {
        override fun onIceCandidate(candidate: IceCandidate?) {
            if (candidate != null) {
                Log.d(TAG, "ICE candidate generated: ${candidate.sdp}")
                debounceAndSendIceCandidate(candidate)
            }
        }

        override fun onAddStream(stream: MediaStream?) {
            if (stream != null) {
                for (audioTrack in stream.audioTracks) {
                    audioTrack.setEnabled(true)
                }
                Log.d(TAG, " onAddStream: received stream with ${stream.audioTracks.size} audio and ${stream.videoTracks.size} video tracks")
                onTrack(stream)
            }
        }

        override fun onTrack(transceiver: RtpTransceiver?) {
            Log.d(TAG, " ========== onTrack CALLBACK FIRED ==========")
            if (transceiver != null) {
                try {
                    val receiver: RtpReceiver? = transceiver.receiver
                    if (receiver != null) {
                        val track: MediaStreamTrack? = receiver.track()
                        Log.d(TAG, " Transceiver: ${transceiver?.hashCode()}")
                        Log.d(TAG, " Receiver: ${receiver?.hashCode()}")
                        Log.d(TAG, " Track: ${track?.hashCode()}")
                        Log.d(TAG, " Track kind: ${track?.kind()}")
                        Log.d(TAG, " Track ID: ${track?.id()}")
                        Log.d(TAG, " Track enabled: ${track?.enabled()}")
                        if (track != null) {
                            Log.d(TAG, " Configuring track...")
                            track.setEnabled(true)
                            Log.d(TAG, " Track enabled (enabled=${track.enabled()})")
                            val kind = track.kind()
                            if (kind == MediaStreamTrack.AUDIO_TRACK_KIND) {
                                Log.d(TAG, " ========== REMOTE AUDIO TRACK DETECTED ==========")
                                val audioTrack = track as? AudioTrack
                                if (audioTrack == null) {
                                    Log.e(TAG, " Failed to cast to AudioTrack (type: ${track.javaClass.simpleName})")
                                } else {
                                    Log.d(TAG, " AudioTrack cast successful")
                                    Log.d(TAG, " Routing to CallAudioRouter (useSpeaker=true)...")
                                    try {
                                        audioRouter.routeRemoteAudio(audioTrack, true)
                                        Log.d(TAG, " Audio routed successfully")
                                    } catch (e: Exception) {
                                        Log.e(TAG, " Failed to route audio: ${e.message}", e)
                                    }
                                }
                                Log.d(TAG, " Remote audio track routed and enabled")
                            } else if (kind == MediaStreamTrack.VIDEO_TRACK_KIND) {
                                Log.d(TAG, " Remote video track received (not yet supported)")
                            } else {
                                Log.d(TAG, " Unknown track kind: ${track.kind()}")
                            }
                        } else {
                            Log.e(TAG, " Track is null!")
                        }
                        Log.d(TAG, " ========== onTrack CALLBACK COMPLETE ==========")
                    }
                } catch (e: Exception) {
                    Log.e(TAG, " Exception in onTrack: ${e.message}", e)
                    e.printStackTrace()
                }
            }
        }

        override fun onDataChannel(dataChannel: DataChannel?) {
        }

        override fun onIceConnectionChange(newState: PeerConnection.IceConnectionState?) {
            if (newState == PeerConnection.IceConnectionState.DISCONNECTED ||
                newState == PeerConnection.IceConnectionState.FAILED
            ) {
                onIceConnectionFailed?.invoke(newState, true)
            }
        }

        override fun onConnectionChange(newState: PeerConnection.PeerConnectionState?) {
            if (newState == null) return
            if (newState == PeerConnection.PeerConnectionState.CONNECTED) {
                startAudioStatsLogging()
            }
            onConnectionStateChanged?.invoke(newState)
        }

        override fun onIceConnectionReceivingChange(receiving: Boolean) {
        }

        override fun onIceGatheringChange(newState: PeerConnection.IceGatheringState?) {
        }

        override fun onSignalingChange(newState: PeerConnection.SignalingState?) {
        }

        override fun onIceCandidatesRemoved(candidates: Array<IceCandidate>?) {
        }

        override fun onRemoveStream(stream: MediaStream?) {
        }

        override fun onRenegotiationNeeded() {
        }
    }

    private var isClosing = false
    private var isReleased = false
    private var statsScope: CoroutineScope? = null
    private var lastIceCandidateSentTime = 0L
    private var localAudioSource: AudioSource? = null
    private var localAudioTrack: AudioTrack? = null
    private var localVideoTrack: VideoTrack? = null
    private var peerConnection: PeerConnection? = null
    private var videoCapturer: VideoCapturer? = null
    private var videoSource: VideoSource? = null

    val isReleasedPublic: Boolean
        get() = isReleased

    fun debounceAndSendIceCandidate(candidate: IceCandidate) {
        synchronized(iceCandidateBuffer) {
            iceCandidateBuffer.add(candidate)
            val currentTime = System.currentTimeMillis()
            if (currentTime - lastIceCandidateSentTime >= ICE_CANDIDATE_DEBOUNCE_MS) {
                sendBufferedIceCandidates()
                lastIceCandidateSentTime = currentTime
            } else {
                iceCandidateScope?.launch {
                    delay(ICE_CANDIDATE_DEBOUNCE_MS)
                    synchronized(iceCandidateBuffer) {
                        if (iceCandidateBuffer.isNotEmpty()) {
                            sendBufferedIceCandidates()
                        }
                    }
                }
            }
        }
    }

    fun sendBufferedIceCandidates() {
        if (iceCandidateBuffer.isEmpty()) return
        val candidates = iceCandidateBuffer.toList()
        iceCandidateBuffer.clear()
        iceCandidateScope?.launch(Dispatchers.IO) {
            for (candidate in candidates) {
                try {
                    onIceCandidate(candidate)
                } catch (e: Exception) {
                    Log.e(TAG, "Error sending ICE candidate: ${e.message}")
                }
            }
        }
    }

    fun createPeerConnection() {
        try {
            val hasAudioPermission = context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
            Log.d(TAG, "createPeerConnection - hasAudioPermission: $hasAudioPermission")
            if (!hasAudioPermission) {
                Log.e(TAG, "RECORD_AUDIO permission not granted - cannot create PeerConnection")
                throw SecurityException("RECORD_AUDIO permission not granted - cannot create PeerConnection")
            }
            setupAudioForCall()
            val factory = WebRTCFactory.getPeerConnectionFactory()
            peerConnection = factory.createPeerConnection(iceServers, peerConnectionObserver)
            if (peerConnection == null) {
                throw IllegalStateException("Failed to create PeerConnection from factory")
            }
            val audioConstraints = MediaConstraints()
            audioConstraints.mandatory.add(MediaConstraints.KeyValuePair("echoCancellation", "true"))
            audioConstraints.optional.add(MediaConstraints.KeyValuePair("googEchoCancellation", "true"))
            audioConstraints.optional.add(MediaConstraints.KeyValuePair("googNoiseSuppression", "true"))
            audioConstraints.optional.add(MediaConstraints.KeyValuePair("googAutoGainControl", "true"))
            audioConstraints.optional.add(MediaConstraints.KeyValuePair("googHighpassFilter", "true"))
            val audioSource = factory.createAudioSource(audioConstraints)
            localAudioSource = audioSource
            val audioTrack = factory.createAudioTrack(AUDIO_TRACK_ID, audioSource)
            localAudioTrack = audioTrack
            audioTrack.setEnabled(true)
            peerConnection?.addTrack(audioTrack, emptyList())
            Log.d(TAG, " Local audio track added to PeerConnection with ID: $AUDIO_TRACK_ID")
            // Remote candidates stay buffered until setRemoteDescription has
            // succeeded; flushing them here would be rejected by libwebrtc.
            remoteDescriptionSet = false
        } catch (e: Exception) {
            Log.e(TAG, "Error creating peer connection: ${e.message}", e)
        }
    }

    fun isActive(): Boolean {
        return peerConnection != null && !isReleased
    }

    fun enableVideo(enabled: Boolean) {
        if (enabled) {
            if (localVideoTrack == null) {
                try {
                    val factory = WebRTCFactory.getPeerConnectionFactory()
                    videoCapturer = createVideoCapturer()
                    if (videoCapturer != null && videoSource == null) {
                        videoSource = factory.createVideoSource(false)
                        val capturer = videoCapturer
                        if (capturer != null) {
                            val surfaceTextureHelper = SurfaceTextureHelper.create(
                                "VideoCapturerThread",
                                WebRTCFactory.getEglBase().getEglBaseContext()
                            )
                            capturer.initialize(surfaceTextureHelper, context, videoSource?.capturerObserver)
                        }
                        videoCapturer?.startCapture(1280, 720, 30)
                        localVideoTrack = factory.createVideoTrack(VIDEO_TRACK_ID, videoSource)
                        localVideoTrack?.setEnabled(true)
                        peerConnection?.addTrack(localVideoTrack, emptyList())
                        Log.d(TAG, " Video track added with ID: $VIDEO_TRACK_ID")
                        return
                    }
                    if (videoCapturer == null) {
                        Log.w(TAG, " No camera device available for video capture")
                        return
                    }
                    return
                } catch (e: Exception) {
                    Log.e(TAG, " Error enabling video: ${e.message}", e)
                    videoCapturer = null
                    videoSource = null
                    localVideoTrack = null
                    return
                }
            }
            localVideoTrack?.setEnabled(true)
            videoCapturer?.startCapture(1280, 720, 30)
            return
        }
        localVideoTrack?.setEnabled(false)
        videoCapturer?.stopCapture()
    }

    private fun createVideoCapturer(): VideoCapturer? {
        try {
            val enumerator = Camera2Enumerator(context)
            val deviceNames = enumerator.deviceNames
            var capturer: VideoCapturer? = null
            for (deviceName in deviceNames) {
                if (capturer == null && enumerator.isFrontFacing(deviceName)) {
                    capturer = enumerator.createCapturer(deviceName, null)
                    if (capturer != null) {
                        Log.d(TAG, " Front camera capturer created")
                        break
                    }
                }
            }
            if (capturer == null) {
                for (deviceName in deviceNames) {
                    if (enumerator.isBackFacing(deviceName)) {
                        capturer = enumerator.createCapturer(deviceName, null)
                        if (capturer != null) {
                            Log.d(TAG, " Back camera capturer created")
                            break
                        }
                    }
                }
            }
            if (capturer == null) {
                Log.w(TAG, " No camera device available")
            }
            return capturer
        } catch (e: Exception) {
            Log.e(TAG, " Error creating video capturer: ${e.message}", e)
            return null
        }
    }

    private fun setupAudioForCall() {
        try {
            Log.d(TAG, " Setting up audio for call using CallAudioRouter")
            audioRouter.initializeCallAudio(true)
            Log.d(TAG, " Audio setup complete")
        } catch (e: Exception) {
            Log.e(TAG, "Error setting up audio: ${e.message}", e)
        }
    }

    fun setMuted(muted: Boolean) {
        localAudioTrack?.setEnabled(!muted)
    }

    fun setSpeakerPhoneOn(enabled: Boolean) {
        audioRouter.setSpeakerphoneOn(enabled)
    }

    fun isSpeakerPhoneOn(): Boolean {
        return audioRouter.isSpeakerphoneOn()
    }

    suspend fun createOffer(withVideo: Boolean = false): SessionDescription {
        val constraints = MediaConstraints()
        constraints.mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveAudio", "true"))
        constraints.mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveVideo", withVideo.toString()))
        val peerConnection = this.peerConnection
        if (peerConnection != null) {
            val offer = peerConnection.createOfferSdp(constraints)
            if (offer != null) {
                this.peerConnection?.setLocalDescriptionSuspend(offer)
                return offer
            }
        }
        throw IllegalStateException("Failed to create SDP offer")
    }

    suspend fun createAnswer(withVideo: Boolean = false): SessionDescription {
        try {
            Log.d(TAG, " Creating SDP answer (audio only)")
            val constraints = MediaConstraints()
            constraints.mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveAudio", "true"))
            constraints.mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveVideo", withVideo.toString()))
            val peerConnection = this.peerConnection
            if (peerConnection != null) {
                val answer = peerConnection.createAnswerSdp(constraints)
                if (answer != null) {
                    Log.d(TAG, " SDP answer created (length=${answer.description.length} chars)")
                    this.peerConnection?.setLocalDescriptionSuspend(answer)
                    return answer
                }
            }
            throw IllegalStateException("Failed to create SDP answer - peerConnection is null or returned null")
        } catch (e: Exception) {
            Log.e(TAG, " Failed to create answer: ${e.message}", e)
            throw e
        }
    }

    suspend fun setRemoteDescriptionSuspend(sdp: SessionDescription) {
        try {
            Log.d(TAG, " Setting remote SDP (type=${sdp.type}, length=${sdp.description.length} chars)")
suspendCancellableCoroutine<Unit> { continuation ->
                val peerConnection = this.peerConnection
                if (peerConnection != null) {
                    peerConnection.setRemoteDescription(object : SdpObserver {
                        override fun onCreateSuccess(sdp: SessionDescription?) {
                        }

                        override fun onSetSuccess() {
                            Log.d(TAG, " Remote description set successfully")
                            Log.d(TAG, " Enabling local audio track")
                            try {
                                localAudioTrack?.setEnabled(true)
                                Log.d(TAG, " Local audio track enabled")
                            } catch (e: Exception) {
                                Log.e(TAG, " Failed to enable local audio track: ${e.message}")
                            }
                            remoteDescriptionSet = true
                            flushPendingRemoteCandidates(peerConnection)
                            continuation.resume(Unit)
                        }

                        override fun onCreateFailure(error: String?) {
                        }

                        override fun onSetFailure(error: String?) {
                            Log.e(TAG, " Failed to set remote description: $error")
                            continuation.resumeWithException(RuntimeException(error))
                        }
                    }, sdp)
                } else {
                    Log.e(TAG, " Cannot set remote description: peerConnection is null")
                    continuation.resumeWithException(RuntimeException("peerConnection is null"))
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, " Exception setting remote description: ${e.message}", e)
            throw e
        }
    }

    fun setRemoteDescription(sdp: SessionDescription) {
        peerConnection?.setRemoteDescription(object : SdpObserver {
            override fun onCreateSuccess(sdp: SessionDescription?) {
            }

            override fun onSetSuccess() {
                localAudioTrack?.setEnabled(true)
                remoteDescriptionSet = true
                val pc = this@WebRTCManager.peerConnection
                if (pc != null) flushPendingRemoteCandidates(pc)
            }

            override fun onCreateFailure(error: String?) {
            }

            override fun onSetFailure(error: String?) {
            }
        }, sdp)
    }

    fun hasRemoteDescription(): Boolean = remoteDescriptionSet

    private fun flushPendingRemoteCandidates(peerConnection: PeerConnection) {
        val candidates: List<IceCandidate>
        synchronized(pendingIceCandidates) {
            if (pendingIceCandidates.isEmpty()) return
            candidates = pendingIceCandidates.toList()
            pendingIceCandidates.clear()
        }
        Log.d(TAG, " Applying ${candidates.size} buffered remote ICE candidate(s)")
        for (candidate in candidates) {
            try {
                peerConnection.addIceCandidate(candidate)
            } catch (e: Exception) {
                Log.e(TAG, " Failed to add buffered ICE candidate: ${e.message}")
            }
        }
    }

    fun addIceCandidate(candidate: IceCandidate) {
        val peerConnection = this.peerConnection
        if (peerConnection != null && remoteDescriptionSet) {
            try {
                peerConnection.addIceCandidate(candidate)
            } catch (e: Exception) {
                Log.e(TAG, " Failed to add ICE candidate: ${e.message}")
            }
        } else {
            synchronized(pendingIceCandidates) {
                pendingIceCandidates.add(candidate)
            }
        }
    }

    /**
     * Log inbound/outbound audio RTP counters every few seconds while the call
     * is connected. This is the cheapest way to tell whether audio actually
     * flows in both directions (0 inbound packets = remote audio never arrives,
     * 0 outbound packets = microphone never sends).
     */
    private fun startAudioStatsLogging() {
        if (statsScope != null) return
        val scope = CoroutineScope(Dispatchers.IO)
        statsScope = scope
        scope.launch {
            while (!isReleased && !isClosing) {
                val pc = peerConnection ?: break
                val report = suspendCancellableCoroutine<RTCStatsReport?> { cont ->
                    try {
                        pc.getStats { stats ->
                            if (cont.isActive) cont.resume(stats)
                        }
                    } catch (e: Exception) {
                        Log.w(TAG, "getStats failed: ${e.message}")
                        if (cont.isActive) cont.resume(null)
                    }
                }
                if (report != null) logAudioStats(report)
                delay(5000)
            }
        }
    }

    private fun logAudioStats(report: RTCStatsReport) {
        var inboundPackets = 0L
        var inboundLost = 0L
        var outboundPackets = 0L
        var outboundBytes = 0L
        for (stat in report.statsMap.values) {
            val kind = stat.members["kind"] as? String
            when (stat.type) {
                "inbound-rtp" -> if (kind == "audio") {
                    inboundPackets = (stat.members["packetsReceived"] as? Number)?.toLong() ?: 0L
                    inboundLost = (stat.members["packetsLost"] as? Number)?.toLong() ?: 0L
                }
                "outbound-rtp" -> if (kind == "audio") {
                    outboundPackets = (stat.members["packetsSent"] as? Number)?.toLong() ?: 0L
                    outboundBytes = (stat.members["bytesSent"] as? Number)?.toLong() ?: 0L
                }
            }
        }
        Log.d(
            TAG,
            "AUDIO STATS inbound=${inboundPackets}pkts lost=${inboundLost} " +
                "outbound=${outboundPackets}pkts ${outboundBytes}B"
        )
    }

    fun close() {
        Log.d(TAG, " ========== CLOSING WebRTC CONNECTION ==========")
        Log.d(TAG, " isClosing=$isClosing, isReleased=$isReleased")
        if (isClosing || isReleased) {
            Log.w(TAG, " Already closing or released - skipping close()")
            return
        }
        isClosing = true
        try {
            statsScope?.cancel()
            statsScope = null
            Log.d(TAG, " Cleaning up audio using CallAudioRouter...")
            audioRouter.cleanupCallAudio()
            Log.d(TAG, " Audio cleanup complete")
            Log.d(TAG, " Disabling and disposing audio tracks...")
            try {
                localAudioTrack?.setEnabled(false)
                Log.d(TAG, " Local audio track disabled")
            } catch (e: Exception) {
                Log.e(TAG, " Failed to disable audio track: ${e.message}")
            }
            try {
                localAudioTrack?.dispose()
                Log.d(TAG, " Local audio track disposed")
            } catch (e: Exception) {
                Log.e(TAG, " Failed to dispose audio track: ${e.message}")
            }
            try {
                localAudioSource?.dispose()
                Log.d(TAG, " Local audio source disposed (microphone released)")
            } catch (e: Exception) {
                Log.e(TAG, " Failed to dispose audio source: ${e.message}")
            }
            Log.d(TAG, " Disabling and disposing video tracks...")
            try {
                localVideoTrack?.dispose()
                Log.d(TAG, " Local video track disposed")
                videoCapturer?.stopCapture()
                Log.d(TAG, " Video capture stopped")
                videoCapturer?.dispose()
                Log.d(TAG, " Video capturer disposed")
                videoSource?.dispose()
                Log.d(TAG, " Video source disposed")
            } catch (e: Exception) {
                Log.e(TAG, " Failed to dispose video: ${e.message}")
            }
            Log.d(TAG, " Closing peer connection...")
            try {
                peerConnection?.close()
                Log.d(TAG, " Peer connection closed")
            } catch (e: Exception) {
                Log.e(TAG, " Failed to close peer connection: ${e.message}")
            }
            Log.d(TAG, " Cleaning up ICE candidates buffer...")
            synchronized(iceCandidateBuffer) {
                iceCandidateBuffer.clear()
            }
            synchronized(pendingIceCandidates) {
                pendingIceCandidates.clear()
            }
            remoteDescriptionSet = false
            iceCandidateScope = null
            try {
                if (WebRTCFactory.getActiveManager() === this) {
                    WebRTCFactory.setActiveManager(null)
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error unregistering from factory: ${e.message}")
            }
            isReleased = true
        } catch (e: Exception) {
            Log.e(TAG, "Error closing WebRTCManager: ${e.message}")
        }
    }

    suspend fun PeerConnection.createOfferSdp(constraints: MediaConstraints): SessionDescription? {
        return suspendCancellableCoroutine { continuation ->
            createOffer(object : SdpObserver {
                override fun onCreateSuccess(sdp: SessionDescription?) {
                    if (sdp != null) {
                        continuation.resume(sdp)
                    } else {
                        continuation.resumeWithException(RuntimeException("Offer creation returned null SDP"))
                    }
                }

                override fun onSetSuccess() {
                }

                override fun onCreateFailure(error: String?) {
                    continuation.resumeWithException(RuntimeException("Offer creation failed: $error"))
                }

                override fun onSetFailure(error: String?) {
                }
            }, constraints)
        }
    }

    suspend fun PeerConnection.createAnswerSdp(constraints: MediaConstraints): SessionDescription? {
        return suspendCancellableCoroutine { continuation ->
            createAnswer(object : SdpObserver {
                override fun onCreateSuccess(sdp: SessionDescription?) {
                    if (sdp != null) {
                        continuation.resume(sdp)
                    } else {
                        continuation.resumeWithException(RuntimeException("Answer creation returned null SDP"))
                    }
                }

                override fun onSetSuccess() {
                }

                override fun onCreateFailure(error: String?) {
                    continuation.resumeWithException(RuntimeException("Answer creation failed: $error"))
                }

                override fun onSetFailure(error: String?) {
                }
            }, constraints)
        }
    }

    suspend fun PeerConnection.setLocalDescriptionSuspend(sdp: SessionDescription?) {
        if (sdp == null) return
        suspendCancellableCoroutine { continuation ->
            setLocalDescription(object : SdpObserver {
                override fun onCreateSuccess(sdp: SessionDescription?) {
                }

                override fun onSetSuccess() {
                    continuation.resume(Unit)
                }

                override fun onCreateFailure(error: String?) {
                }

                override fun onSetFailure(error: String?) {
                    continuation.resumeWithException(RuntimeException("Failed to set local description: $error"))
                }
            }, sdp)
        }
    }
}

object WebRTCFactory {
    private const val TAG = "WebRTCFactory"

    private var activeManager: WebRTCManager? = null
    private var eglBase: EglBase? = null
    private var isInitialized = false
    private var nativeInitialized = false
    private var peerConnectionFactory: PeerConnectionFactory? = null

    fun initialize(context: Context) {
        if (isInitialized) return
        try {
            val appContext = context.applicationContext ?: context
            // Loads the native WebRTC library. This MUST happen before any
            // native factory is created: DefaultVideoDecoderFactory and
            // friends call into JNI from their constructors, so skipping this
            // makes the very first call throw UnsatisfiedLinkError and kill
            // the process (this used to crash the app when pressing "call").
            if (!nativeInitialized) {
                val initOptions = PeerConnectionFactory.InitializationOptions
                    .builder(appContext)
                    .setEnableInternalTracer(false)
                    .createInitializationOptions()
                PeerConnectionFactory.initialize(initOptions)
                nativeInitialized = true
            }
            eglBase = EglBase.create()
            val options = PeerConnectionFactory.Options()
            options.disableNetworkMonitor = false
            val builder = PeerConnectionFactory.builder()
                .setVideoDecoderFactory(DefaultVideoDecoderFactory(eglBase!!.eglBaseContext))
                .setVideoEncoderFactory(DefaultVideoEncoderFactory(eglBase!!.eglBaseContext, true, true))
                .setOptions(options)
            peerConnectionFactory = builder.createPeerConnectionFactory()
            isInitialized = true
            Log.d(TAG, "WebRTC Factory initialized successfully")
        } catch (e: Throwable) {
            // UnsatisfiedLinkError and other Errors are not Exception
            // subclasses. Convert them so callers can fail the call
            // gracefully instead of taking the whole app down.
            Log.e(TAG, "Failed to initialize WebRTC Factory: ${e.message}", e)
            throw IllegalStateException("WebRTC initialization failed: ${e.message}", e)
        }
    }

    fun getPeerConnectionFactory(): PeerConnectionFactory {
        if (!isInitialized) {
            throw IllegalStateException("WebRTCFactory not initialized. Call initialize() first.")
        }
        return peerConnectionFactory!!
    }

    fun getEglBase(): EglBase {
        if (!isInitialized) {
            throw IllegalStateException("WebRTCFactory not initialized. Call initialize() first.")
        }
        return eglBase!!
    }

    fun setActiveManager(manager: WebRTCManager?) {
        if (activeManager == manager) return
        val oldManager = activeManager
        activeManager = manager
        if (oldManager != null && oldManager != manager) {
            Log.d(TAG, "Closing previous WebRTC manager to prevent conflicts")
            try {
                oldManager.close()
            } catch (e: Exception) {
                Log.e(TAG, "Error closing previous manager: ${e.message}")
            }
        }
    }

    fun getActiveManager(): WebRTCManager? {
        return activeManager
    }

    fun hasActiveCall(): Boolean {
        val manager = activeManager
        if (manager != null && manager.isActive()) {
            return true
        }
        return false
    }

    fun dispose() {
        try {
            activeManager?.close()
            activeManager = null
            peerConnectionFactory?.dispose()
            eglBase?.release()
            peerConnectionFactory = null
            eglBase = null
            isInitialized = false
            Log.d(TAG, "WebRTC Factory disposed")
        } catch (e: Exception) {
            Log.e(TAG, "Error disposing WebRTC Factory: ${e.message}")
        }
    }
}

fun SessionDescription.toJson(): JSONObject = JSONObject().apply {
    put("type", type.canonicalForm())
    put("sdp", description)
}

fun IceCandidate.toJson(): JSONObject = JSONObject().apply {
    put("sdp", sdp)
    put("sdpMid", sdpMid)
    put("sdpMLineIndex", sdpMLineIndex)
}
