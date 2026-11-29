package com.freetime.app.p2p

import android.content.Context
import android.util.Log
import com.freetime.app.data.local.SharedPreferencesHelper
import com.freetime.app.data.local.database.FreeTimeDatabase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.webrtc.IceCandidate
import org.webrtc.SessionDescription
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.PrintWriter
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Local-first direct transport: a tiny signal channel on [SIGNAL_PORT] plus
 * one [P2PDataChannelManager] per connected peer.
 *
 * Peers authenticate the initial handshake line with
 * `FREETIME-P2P-V1 <token> <userId>` and then exchange newline-delimited
 * JSON signal messages (`offer`, `answer`, `ice`). Chat payloads travel
 * over the WebRTC data channel; files are prefixed with `FILE:<name>\n`.
 */
class P2POfflineManager private constructor(private val context: Context) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val executor: ExecutorService = Executors.newCachedThreadPool()
    private val dataChannels = ConcurrentHashMap<String, P2PDataChannelManager>()
    private val signalWriters = ConcurrentHashMap<String, PrintWriter>()
    private var serverSocket: ServerSocket? = null
    private var active: Boolean = false

    var onPeerConnected: ((String, Boolean) -> Unit)? = null
    var onPeerFile: ((String, String, ByteArray) -> Unit)? = null
    var onPeerMessage: ((String, String) -> Unit)? = null

    val myUserId: String?
        get() = SharedPreferencesHelper(context).getUserId()

    val myToken: String?
        get() = P2PTokenManager.getToken(context)

    private fun isAuthenticated(): Boolean {
        val prefs = SharedPreferencesHelper(context)
        return prefs.isLoggedIn() && !prefs.getToken().isNullOrEmpty()
    }

    private fun resolvePeerByToken(token: String): String? {
        return try {
            runBlocking {
                FreeTimeDatabase.getInstance(context).p2pPeerDao().getPeerByToken(token)
            }?.userId
        } catch (e: Exception) {
            Log.e(TAG, "resolve token failed: ${e.message}")
            null
        }
    }

    private fun connectToPeer(peerId: String, host: String, port: Int, initiator: Boolean) {
        if (dataChannels.containsKey(peerId)) return
        scope.launch {
            try {
                val socket = Socket(InetAddress.getByName(host), port)
                socket.tcpNoDelay = true
                val reader = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.UTF_8))
                val writer = PrintWriter(socket.getOutputStream(), true)
                val token = myToken
                if (token == null) {
                    return@launch
                }
                writer.println("$HANDSHAKE $token $myUserId")
                val ready = reader.readLine()
                if (ready != "READY") {
                    Log.w(TAG, "peer rejected handshake")
                    socket.close()
                    return@launch
                }
                val dataManager = P2PDataChannelManager(
                    context,
                    { sendIce(peerId, it) },
                    { dispatchData(peerId, it) },
                    { onPeerConnected?.invoke(peerId, true) },
                    { cleanupPeer(peerId) }
                )
                dataChannels[peerId] = dataManager
                dataManager.createPeerConnection()
                if (initiator) {
                    dataManager.createDataChannel()
                    dataManager.listenForOffer { sdp ->
                        val msg = JSONObject()
                            .put("type", "offer")
                            .put("sdp", sdp.description)
                            .toString()
                        writer.println(msg)
                    }
                    dataManager.createOffer()
                } else {
                    dataManager.listenForAnswer { sdp ->
                        val msg = JSONObject()
                            .put("type", "answer")
                            .put("sdp", sdp.description)
                            .toString()
                        writer.println(msg)
                    }
                }
                onPeerConnected?.invoke(peerId, true)
                P2PEmergencyController.peerSeen(peerId)
                while (true) {
                    val line = reader.readLine() ?: break
                    try {
                        val msg = JSONObject(line)
                        when (msg.getString("type")) {
                            "answer" -> dataManager.setRemoteDescription(
                                SessionDescription(
                                    SessionDescription.Type.ANSWER,
                                    msg.getString("sdp")
                                )
                            )
                            "offer" -> {
                                dataManager.setRemoteDescription(
                                    SessionDescription(
                                        SessionDescription.Type.OFFER,
                                        msg.getString("sdp")
                                    )
                                )
                                dataManager.createAnswer()
                            }
                            "ice" -> dataManager.addIceCandidate(
                                IceCandidate(
                                    msg.optString("sdpMid"),
                                    msg.optInt("sdpMLineIndex"),
                                    msg.getString("candidate")
                                )
                            )
                        }
                    } catch (e: Exception) {
                        Log.e(TAG, "signal message error: ${e.message}")
                    }
                }
                socket.close()
            } catch (e: Exception) {
                Log.e(TAG, "connectToPeer error: ${e.message}")
            }
        }
    }

    fun start() {
        if (active) return
        if (!isAuthenticated()) {
            Log.w(TAG, "Offline P2P skipped - user not authenticated")
            return
        }
        active = true
        scope.launch {
            try {
                serverSocket = ServerSocket(SIGNAL_PORT)
                Log.i(TAG, "Offline P2P listening on port $SIGNAL_PORT")
                while (active) {
                    val client = serverSocket?.accept()
                    if (client == null) break
                    executor.execute {
                        handleSignalClient(client)
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Signal server error: ${e.message}")
            }
        }
    }

    fun connectByToken(friendToken: String, host: String, port: Int): Boolean {
        val peerId = resolvePeerByToken(friendToken) ?: return false
        connectToPeer(peerId, host, port, true)
        return true
    }

    /**
     * Re-establish direct links to peers discovered on earlier runs. Addresses
     * are stored locally, so this also works when the master server is down.
     */
    suspend fun connectKnownPeers() {
        try {
            val peers = FreeTimeDatabase.getInstance(context.applicationContext)
                .p2pPeerDao().getCachedPeers().first()
            for (peer in peers) {
                if (peer.peerToken.isNullOrBlank() || peer.hostAddress.isNullOrBlank() || peer.hostPort <= 0) continue
                if (isPeerConnected(peer.userId)) continue
                connectToPeer(peer.userId, peer.hostAddress, peer.hostPort, true)
            }
        } catch (e: Exception) {
            Log.e(TAG, "connectKnownPeers failed: ${e.message}")
        }
    }

    fun handleSignalClient(socket: Socket) {
        executor.execute {
            try {
                val reader = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.UTF_8))
                val writer = PrintWriter(socket.getOutputStream(), true)
                val handshake = reader.readLine()
                if (handshake == null) {
                    socket.close()
                    return@execute
                }
                val parts = handshake.split(" ")
                if (parts.size >= 3 && parts[0] == HANDSHAKE) {
                    val callerToken = parts[1]
                    val callerUserId = parts[2]
                    val peerId = resolvePeerByToken(callerToken)
                    if (peerId == null || peerId != callerUserId) {
                        Log.w(TAG, "incoming token rejected (unknown peer)")
                        socket.close()
                        return@execute
                    }
                    writer.println("READY")
                    signalWriters[peerId] = writer
                    onPeerConnected?.invoke(peerId, true)
                    P2PEmergencyController.peerSeen(peerId)
                    val dataManager = P2PDataChannelManager(
                        context,
                        { sendIce(peerId, it) },
                        { dispatchData(peerId, it) },
                        { onPeerConnected?.invoke(peerId, true) },
                        { cleanupPeer(peerId) }
                    )
                    dataChannels[peerId] = dataManager
                    dataManager.createPeerConnection()
                    dataManager.listenForAnswer { sdp ->
                        val msg = JSONObject()
                            .put("type", "answer")
                            .put("sdp", sdp.description)
                            .toString()
                        writer.println(msg)
                    }
                    while (true) {
                        val line = reader.readLine()
                        if (line == null) {
                            socket.close()
                            return@execute
                        }
                        try {
                            val msg = JSONObject(line)
                            when (msg.getString("type")) {
                                "offer" -> {
                                    dataManager.setRemoteDescription(
                                        SessionDescription(
                                            SessionDescription.Type.OFFER,
                                            msg.getString("sdp")
                                        )
                                    )
                                    dataManager.createAnswer()
                                }
                                "ice" -> dataManager.addIceCandidate(
                                    IceCandidate(
                                        msg.optString("sdpMid"),
                                        msg.optInt("sdpMLineIndex"),
                                        msg.getString("candidate")
                                    )
                                )
                            }
                        } catch (e: Exception) {
                            Log.e(TAG, "signal message error: ${e.message}")
                        }
                    }
                }
                Log.w(TAG, "bad handshake from incoming peer")
                socket.close()
            } catch (e: Exception) {
                Log.e(TAG, "Signal client error: ${e.message}")
                try {
                    socket.close()
                } catch (_: Exception) {
                }
            }
        }
    }

    fun sendIce(peerId: String, candidate: IceCandidate) {
        try {
            val msg = JSONObject()
                .put("type", "ice")
                .put("candidate", candidate.sdp)
                .put("sdpMid", candidate.sdpMid)
                .put("sdpMLineIndex", candidate.sdpMLineIndex)
                .toString()
            signalWriters[peerId]?.println(msg)
        } catch (e: Exception) {
            Log.e(TAG, "sendIce error: ${e.message}")
        }
    }

    fun dispatchData(peerId: String, buffer: ByteBuffer) {
        try {
            val bytes = ByteArray(buffer.remaining())
            buffer.get(bytes)
            val text = String(bytes, Charsets.UTF_8)
            if (text.startsWith("FILE:")) {
                val nl = text.indexOf('\n')
                if (nl > 0) {
                    val fileName = text.substring(5, nl)
                    val headerEnd = 5 + (nl + 1)
                    val payload = bytes.copyOfRange(headerEnd, bytes.size)
                    onPeerFile?.invoke(peerId, fileName, payload)
                }
            } else {
                onPeerMessage?.invoke(peerId, text)
            }
        } catch (e: Exception) {
            Log.e(TAG, "dispatchData error: ${e.message}")
        }
    }

    fun sendMessageToPeer(peerId: String, content: String): Boolean {
        return dataChannels[peerId]?.sendText(content) ?: false
    }

    fun sendFileToPeer(peerId: String, fileName: String, bytes: ByteArray): Boolean {
        val header = ("FILE:$fileName\n").toByteArray()
        val payload = header + bytes
        return dataChannels[peerId]?.sendBytes(payload) ?: false
    }

    fun isPeerConnected(peerId: String): Boolean {
        return dataChannels.containsKey(peerId)
    }

    fun cleanupPeer(peerId: String) {
        dataChannels.remove(peerId)?.close()
        signalWriters.remove(peerId)
        P2PEmergencyController.peerGone(peerId)
        onPeerConnected?.invoke(peerId, false)
    }

    fun stop() {
        active = false
        try {
            serverSocket?.close()
            serverSocket = null
        } catch (e: Exception) {
            Log.e(TAG, "stop error: ${e.message}")
        }
        for (dm in dataChannels.values) {
            try {
                dm.close()
            } catch (e: Exception) {
                Log.e(TAG, "stop error: ${e.message}")
            }
        }
        dataChannels.clear()
        signalWriters.clear()
        scope.cancel()
        executor.shutdownNow()
    }

    companion object {
        private const val HANDSHAKE = "FREETIME-P2P-V1"
        private const val SIGNAL_PORT = 54821
        private const val TAG = "P2POffline"

        @Volatile
        private var instance: P2POfflineManager? = null

        fun getInstance(context: Context): P2POfflineManager {
            return instance ?: synchronized(this) {
                instance ?: P2POfflineManager(context.applicationContext).also { instance = it }
            }
        }
    }
}
