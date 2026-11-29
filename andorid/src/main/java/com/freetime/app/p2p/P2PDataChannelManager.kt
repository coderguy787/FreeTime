package com.freetime.app.p2p

import android.content.Context
import android.util.Log
import com.freetime.app.webrtc.WebRTCFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.webrtc.DataChannel
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.PeerConnection
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import java.nio.ByteBuffer

class P2PDataChannelManager(
    private val context: Context,
    private val onLocalIceCandidate: (IceCandidate) -> Unit,
    private val onData: (ByteBuffer) -> Unit,
    private val onOpen: () -> Unit,
    private val onClosed: () -> Unit
) {
    companion object {
        private const val TAG = "P2PDataChannel"
        private const val DATA_CHANNEL_LABEL = "freetime-p2p-channel"
    }

    private var dataChannel: DataChannel? = null
    private var isReleased = false
    private var peerConnection: PeerConnection? = null
    private val pendingIceCandidates = mutableListOf<IceCandidate>()
    private val iceServers = listOf(
        PeerConnection.IceServer.builder("stun:stun.l.google.com:19302").createIceServer()
    )
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val dataChannelObserver = object : DataChannel.Observer {
        override fun onBufferedAmountChange(previousAmount: Long) {
        }

        override fun onStateChange() {
            when (dataChannel?.state()) {
                DataChannel.State.OPEN -> onOpen()
                DataChannel.State.CLOSED -> onClosed()
                else -> Unit
            }
        }

        override fun onMessage(buffer: DataChannel.Buffer) {
            val msg = buffer.data
            if (msg != null) {
                val copy = ByteBuffer.allocate(msg.remaining())
                copy.put(msg)
                copy.flip()
                onData(copy)
            }
        }
    }

    private var onOfferCreated: (SessionDescription) -> Unit = {}
    private var onAnswerCreated: (SessionDescription) -> Unit = {}

    private val noopSdpObserver = object : SdpObserver {
        override fun onCreateSuccess(sdp: SessionDescription?) {
        }

        override fun onCreateFailure(error: String?) {
        }

        override fun onSetSuccess() {
        }

        override fun onSetFailure(error: String?) {
        }
    }

    fun createPeerConnection() {
        try {
            WebRTCFactory.initialize(context)
            val factory = WebRTCFactory.getPeerConnectionFactory()
            peerConnection = factory.createPeerConnection(iceServers, object : PeerConnection.Observer {
                override fun onIceCandidate(candidate: IceCandidate?) {
                    if (candidate != null) {
                        onLocalIceCandidate(candidate)
                    }
                }

                override fun onDataChannel(channel: DataChannel?) {
                    if (channel != null) {
                        bindDataChannel(channel)
                    }
                }

                override fun onIceConnectionChange(newState: PeerConnection.IceConnectionState?) {
                    if (newState == PeerConnection.IceConnectionState.CLOSED) {
                        onClosed()
                    }
                }

                override fun onConnectionChange(newState: PeerConnection.PeerConnectionState?) {
                    if (newState == PeerConnection.PeerConnectionState.DISCONNECTED ||
                        newState == PeerConnection.PeerConnectionState.FAILED ||
                        newState == PeerConnection.PeerConnectionState.CLOSED
                    ) {
                        onClosed()
                    }
                }

                override fun onIceConnectionReceivingChange(receiving: Boolean) {
                }

                override fun onIceGatheringChange(newState: PeerConnection.IceGatheringState?) {
                }

                override fun onSignalingChange(newState: PeerConnection.SignalingState?) {
                }

                override fun onAddStream(stream: MediaStream?) {
                }

                override fun onRemoveStream(stream: MediaStream?) {
                }

                override fun onIceCandidatesRemoved(candidates: Array<IceCandidate>?) {
                }

                override fun onRenegotiationNeeded() {
                }
            })
            for (candidate in pendingIceCandidates) {
                peerConnection?.addIceCandidate(candidate)
            }
            pendingIceCandidates.clear()
        } catch (e: Exception) {
            Log.e(TAG, "Error creating peer connection: ${e.message}")
        }
    }

    fun bindDataChannel(channel: DataChannel) {
        dataChannel = channel
        dataChannel?.registerObserver(dataChannelObserver)
    }

    fun createDataChannel() {
        if (dataChannel != null) return
        val init = DataChannel.Init()
        init.ordered = true
        init.maxRetransmits = -1
        init.id = 1
        dataChannel = peerConnection?.createDataChannel(DATA_CHANNEL_LABEL, init)
        dataChannel?.registerObserver(dataChannelObserver)
    }

    fun sendText(text: String): Boolean {
        val data = Charsets.UTF_8.encode(text)
        val channel = dataChannel
        if (channel == null || channel.state() != DataChannel.State.OPEN) {
            return false
        }
        channel.send(DataChannel.Buffer(data, false))
        return true
    }

    fun sendBytes(bytes: ByteArray): Boolean {
        val channel = dataChannel
        if (channel == null || channel.state() != DataChannel.State.OPEN) {
            return false
        }
        channel.send(DataChannel.Buffer(ByteBuffer.wrap(bytes), true))
        return true
    }

    fun addIceCandidate(candidate: IceCandidate) {
        val peerConnection = this.peerConnection
        if (peerConnection == null) {
            pendingIceCandidates.add(candidate)
        } else {
            peerConnection.addIceCandidate(candidate)
        }
    }

    fun setRemoteDescription(sdp: SessionDescription) {
        peerConnection?.setRemoteDescription(noopSdpObserver, sdp)
    }

    fun createOffer() {
        val constraints = MediaConstraints()
        constraints.mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveAudio", "false"))
        constraints.mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveVideo", "false"))
        val peerConnection = this.peerConnection ?: return
        peerConnection.createOffer(object : SdpObserver {
            override fun onCreateSuccess(sdp: SessionDescription?) {
                if (sdp != null) {
                    this@P2PDataChannelManager.peerConnection?.setLocalDescription(noopSdpObserver, sdp)
                    onOfferCreated(sdp)
                }
            }

            override fun onCreateFailure(error: String?) {
                Log.e(TAG, "Offer create failed: $error")
            }

            override fun onSetSuccess() {
            }

            override fun onSetFailure(error: String?) {
            }
        }, constraints)
    }

    fun createAnswer() {
        val constraints = MediaConstraints()
        constraints.mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveAudio", "false"))
        constraints.mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveVideo", "false"))
        val peerConnection = this.peerConnection ?: return
        peerConnection.createAnswer(object : SdpObserver {
            override fun onCreateSuccess(sdp: SessionDescription?) {
                if (sdp != null) {
                    this@P2PDataChannelManager.peerConnection?.setLocalDescription(noopSdpObserver, sdp)
                    onAnswerCreated(sdp)
                }
            }

            override fun onCreateFailure(error: String?) {
                Log.e(TAG, "Answer create failed: $error")
            }

            override fun onSetSuccess() {
            }

            override fun onSetFailure(error: String?) {
            }
        }, constraints)
    }

    fun listenForOffer(cb: (SessionDescription) -> Unit) {
        onOfferCreated = cb
    }

    fun listenForAnswer(cb: (SessionDescription) -> Unit) {
        onAnswerCreated = cb
    }

    fun close() {
        if (isReleased) return
        try {
            dataChannel?.close()
            dataChannel = null
            peerConnection?.close()
            peerConnection = null
        } catch (e: Exception) {
            Log.e(TAG, "Error closing p2p connection: ${e.message}")
        }
        scope.cancel()
        isReleased = true
    }
}
