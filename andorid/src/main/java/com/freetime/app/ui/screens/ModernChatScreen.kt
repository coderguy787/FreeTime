package com.freetime.app.ui.screens

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import com.freetime.app.ui.components.telegram.Button
import com.freetime.app.ui.components.telegram.TextButton
import com.freetime.app.ui.components.telegram.IconButton
import androidx.compose.runtime.*
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.foundation.text.ClickableText
import androidx.compose.ui.focus.onFocusChanged
import com.freetime.app.R
import com.freetime.app.ui.composables.MessageContextMenu
import com.freetime.app.ui.composables.GifPickerDialog
import com.freetime.app.ui.composables.EmojiStickerPickerSheet
import com.freetime.app.data.network.Sticker
import com.freetime.app.ui.components.CyberpunkTheme
import com.freetime.app.ui.animations.TelegramMessageEntrance
import com.freetime.app.ui.animations.TelegramTypingIndicator
import com.freetime.app.ui.components.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalFocusManager
import androidx.activity.compose.BackHandler
import com.freetime.app.api.FreeTimeApiService
import coil.compose.AsyncImage
import coil.request.ImageRequest
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.collect
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import android.content.Context
import android.net.Uri
import android.webkit.MimeTypeMap
import android.Manifest
import android.content.pm.PackageManager
import android.content.Intent
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.compose.ui.graphics.vector.ImageVector
import com.freetime.app.model.CallState
import com.freetime.app.services.CallAudioRouter
import com.freetime.app.services.CallForegroundService
import com.freetime.app.services.CallStateManager
import androidx.documentfile.provider.DocumentFile
import android.provider.DocumentsContract
import com.freetime.app.services.ServerStatusManager
import com.freetime.app.services.OfflineMessageQueue
import com.freetime.app.webrtc.WebRTCManager
import com.freetime.app.services.toJson
import org.webrtc.IceCandidate
import org.webrtc.PeerConnection
import org.webrtc.SessionDescription
import com.freetime.app.ui.components.*
import java.util.UUID
import org.json.JSONObject
import android.widget.Toast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import okhttp3.OkHttpClient
import okhttp3.Request

import com.freetime.app.utils.ChatUtils
import com.freetime.app.utils.MediaUtils
import com.freetime.app.ui.components.*
import com.freetime.app.ui.screens.components.ChatScreenHeader
import com.freetime.app.ui.screens.components.EmptyChatMessage
import com.freetime.app.ui.screens.components.ChatInputArea
import com.freetime.app.ui.screens.components.AnnouncementChatHeader
import com.freetime.app.ui.screens.components.ReadOnlyChatBanner
import com.freetime.app.ui.screens.components.NotFriendsChatBanner
import com.freetime.app.ui.screens.components.MessageBubble
import com.freetime.app.ui.screens.components.ReactionPicker
import com.freetime.app.ui.screens.components.ReactionChip
import com.freetime.app.ui.screens.components.MascotChatTip
import com.freetime.app.ui.screens.components.ChatCallOverlay
import com.freetime.app.data.network.ApiClient
import com.freetime.app.data.network.SendMessageRequest
import com.freetime.app.data.local.SharedPreferencesHelper
import com.freetime.app.data.local.ContactIdentityResolver
import com.freetime.app.data.local.PeerIdentity
import com.freetime.app.data.local.ContactProfileCache
import com.freetime.app.p2p.P2PChatTransport
import com.freetime.app.ui.composables.ReportUserDialog

private val MEDIA_ID_REGEX = """^\[Media: ([^|\]]+)(?:\|[^\]]*)?\]""".toRegex()

private fun resolvePeerIdentity(
    context: Context,
    userId: String,
    fallbackName: String? = null,
    fallbackAvatar: String? = null
): PeerIdentity = ContactIdentityResolver.resolve(context, userId, fallbackName, fallbackAvatar)

private fun unresolvedChatName(name: String, userId: String): Boolean =
    name.isBlank() || name == userId ||
        name.equals("User", ignoreCase = true) ||
        name.equals("Unknown", ignoreCase = true) ||
        name.equals("Unknown user", ignoreCase = true) ||
        name.equals("Friend", ignoreCase = true)

data class Message(
    val id: String,
    val content: String,
    val senderName: String,
    val isSender: Boolean,
    val timestamp: String,
    val isRead: Boolean = true,
    val hasReaction: String? = null,
    val reactions: List<String> = emptyList(),
    val status: String = "sent",
    val replyToMessageId: String? = null,
    val replyToUsername: String? = null,
    val replyToText: String? = null,
    val senderId: String = "",
    val mediaId: String? = null,
    val mediaType: String? = null,
    val mediaName: String? = null,
    val pendingRequests: List<com.freetime.app.services.WebSocketManager.MediaDownloadRequestData> = emptyList(),
    val senderTags: List<String> = emptyList(),
    val senderIsAdmin: Boolean = false,
    val senderIsModerator: Boolean = false,
    val senderRole: String = "",
    val subject: String? = null,
    val isAnnouncement: Boolean = false,
    val mediaShareMode: String? = null,
    val senderAvatar: String? = null,
    val stickerId: String? = null,
    val packId: String? = null,
    val stickerEmoji: String? = null
)

/**
 * All mutable chat-screen state lives in one remembered holder instead of
 * dozens of locals. D8/ART otherwise emit invalid high-register moves in
 * the giant ModernChatScreen composable (VerifyError: copy-cat1 ... Composer).
 */
private class ChatScreenUiState(
    initialChatName: String,
    initialServerDown: Boolean,
    initialTime: Long
) {
    var callId by mutableStateOf("")
    var callState by mutableStateOf<CallState?>(null)
    var callDurationSeconds by mutableStateOf(0)
    var callErrorMessage by mutableStateOf<String?>(null)
    var incomingCallType by mutableStateOf("voice")
    var isIncomingCall by mutableStateOf(false)
    var pendingIncomingSdpOffer by mutableStateOf("")
    var pendingCallAfterPermission by mutableStateOf(false)
    var pendingAcceptAfterPermission by mutableStateOf(false)
    var isMuted by mutableStateOf(false)
    var isSpeakerOn by mutableStateOf(false)
    var showVideoComingSoon by mutableStateOf(false)
    var webRtcManager by mutableStateOf<WebRTCManager?>(null)
    var callForegroundRunning by mutableStateOf(false)
    var messageText by mutableStateOf("")
    var isInputFocused by mutableStateOf(false)
    var replyingToMessage by mutableStateOf<Message?>(null)
    var showMascotTip by mutableStateOf(true)
    var isTyping by mutableStateOf(false)
    var messages by mutableStateOf(listOf<Message>())
    var isLoadingMessages by mutableStateOf(false)
    var jumpedToLatestForChat by mutableStateOf<String?>(null)
    var isServerDown by mutableStateOf(initialServerDown)
    var isSendingMessage by mutableStateOf(false)
    var recipientName by mutableStateOf(initialChatName.ifBlank { "Unknown user" })
    var recipientIsOnline by mutableStateOf(false)
    var recipientLastSeen by mutableStateOf<String?>(null)
    var recipientIsMuted by mutableStateOf(false)
    var currentChatBgPath by mutableStateOf<String?>(null)
    var recipientExists by mutableStateOf(true)
    var showDeleteHistoryDialog by mutableStateOf(false)
    var deleteHistoryStatus by mutableStateOf("")
    var mediaDownloadRequests by mutableStateOf(mapOf<String, String>())
    var showMediaRequestDialog by mutableStateOf<String?>(null)
    var visibleImageMediaIds by mutableStateOf(setOf<String>())
    var selectedMessages by mutableStateOf(setOf<String>())
    var isMultiSelectMode by mutableStateOf(false)
    var showMessageContextMenu by mutableStateOf(false)
    var selectedMessageId by mutableStateOf<String?>(null)
    var selectedMessageText by mutableStateOf("")
    var selectedMessageIsOwn by mutableStateOf(false)
    var showForwardDialog by mutableStateOf(false)
    var friendsList by mutableStateOf(listOf<com.freetime.app.api.UserData>())
    var isForwarding by mutableStateOf(false)
    var isFriend by mutableStateOf(false)
    var recipientTags by mutableStateOf(listOf<String>())
    var recipientIsAdmin by mutableStateOf(false)
    var recipientIsModerator by mutableStateOf(false)
    var recipientRole by mutableStateOf("")
    var recipientAvatar by mutableStateOf<String?>(null)
    var recipientUsername by mutableStateOf("")
    var recipientBio by mutableStateOf("")
    var recipientPronouns by mutableStateOf("")
    var recipientBanner by mutableStateOf<String?>(null)
    var lastSendTimeMs by mutableStateOf(0L)
    var searchQuery by mutableStateOf("")
    var isSearching by mutableStateOf(false)
    var searchResults by mutableStateOf<List<Message>>(emptyList())
    var showSearchResults by mutableStateOf(false)
    var lastSearchQuery by mutableStateOf("")
    var isRecipientTyping by mutableStateOf(false)
    var typingTimeoutJob by mutableStateOf<kotlinx.coroutines.Job?>(null)
    var lastTypingIndicatorSentMs by mutableStateOf(0L)
    var wsConnected by mutableStateOf(false)
    var selectedMediaUri by mutableStateOf<Uri?>(null)
    var mediaPickerError by mutableStateOf("")
    var isProcessingMedia by mutableStateOf(false)
    var showEmojiPicker by mutableStateOf(false)
    var showGifPicker by mutableStateOf(false)
    var pickerTab by mutableIntStateOf(0)
    var showMediaModeDialog by mutableStateOf(false)
    var pendingMediaShareMode by mutableStateOf("protected")
    var lastPollTimestamp by mutableStateOf(initialTime)
    var messageToReact by mutableStateOf<Message?>(null)
    var showMenu by mutableStateOf(false)
    var removeDialog by mutableStateOf(false)
    var reportDialog by mutableStateOf(false)
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ModernChatScreen(
    recipientId: String,
    chatName: String = "",
    acceptCallOnOpen: Boolean = false,
    pendingCallId: String? = null,
    targetMediaId: String = "",
    onNavigateBack: () -> Unit,
    onNavigateToHome: () -> Unit = {},
    onViewProfile: (userId: String) -> Unit = {},
    onNavigateToStickerMaker: (String?) -> Unit = {}
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val apiClient = ApiClient.getInstance()
    val prefs = SharedPreferencesHelper(context)
    val apiService = remember { FreeTimeApiService(context) }
    val currentUserId = prefs.getUserId() ?: ""
    val youFallbackText = stringResource(com.freetime.app.R.string.chat_you)
    val currentUsername = prefs.getUsername() ?: youFallbackText

    val ui = remember(recipientId, chatName) {
        ChatScreenUiState(
            initialChatName = chatName,
            initialServerDown = ServerStatusManager.isDown(),
            initialTime = System.currentTimeMillis()
        )
    }
    with(ui) {

    // --- v1.3 call state -------------------------------------------------

    val callStateManager = remember { CallStateManager() }
    val callAudioRouter = remember { CallAudioRouter(context) }

    val startCallForeground: (Boolean) -> Unit = { ring ->
        val foregroundCallId = callId
            .ifEmpty { pendingCallId.orEmpty() }
            .ifEmpty { com.freetime.app.webrtc.CallSignaling.currentOutgoingKey() }
        CallForegroundService.start(context, foregroundCallId, ring, incomingCallType, recipientId)
        callForegroundRunning = true
    }

    val stopCallForeground: () -> Unit = {
        if (callForegroundRunning) {
            CallForegroundService.stop(context, callId)
            callForegroundRunning = false
        }
    }

    // Call signalling scratch space lives in CallSignaling (a plain object)
    // instead of extra remember slots: the answer gate and the two candidate
    // buffers used to push this composable past ART's verifier limits.
    // Relays a local ICE candidate to the peer. The server only exposes the
    // REST endpoint (/api/calls/:id/ice-candidate); it has no
    // `call:ice-candidate` Socket.IO handler, so candidates sent over the
    // socket were silently dropped and calls stayed in `connecting`.
    fun relayIceCandidate(activeCallId: String, candidate: IceCandidate) {
        scope.launch(Dispatchers.IO) {
            try {
                apiService.sendIceCandidate(
                    activeCallId,
                    recipientId,
                    candidate.toJson().toString()
                )
                android.util.Log.d("FREETIME_CALL", "Relayed ICE candidate to $recipientId")
            } catch (e: Exception) {
                android.util.Log.w("FREETIME_CALL", "Failed to relay ICE candidate: ${e.message}")
            }
        }
    }

    fun flushPendingIceCandidates(activeCallId: String) {
        val buffered = com.freetime.app.webrtc.CallSignaling.takeLocalCandidates()
        if (buffered.isEmpty()) return
        android.util.Log.d("FREETIME_CALL", "Flushing ${buffered.size} buffered ICE candidate(s)")
        buffered.forEach { relayIceCandidate(activeCallId, it) }
    }

    // Creates the peer connection used for encrypted (DTLS-SRTP) call audio.
    // ICE candidates are relayed over Socket.IO, falling back to the REST API.
    val ensureWebRtc: () -> WebRTCManager = {
        webRtcManager ?: WebRTCManager(
            context,
            { candidate ->
                val activeCallId = callId
                if (activeCallId.isEmpty()) {
                    com.freetime.app.webrtc.CallSignaling.bufferLocalCandidate(candidate)
                    android.util.Log.d("FREETIME_CALL", "Buffered ICE candidate until call id is known")
                } else {
                    relayIceCandidate(activeCallId, candidate)
                }
            },
            { _ -> },
            { state ->
                if (state == PeerConnection.PeerConnectionState.CONNECTED) {
                    scope.launch(Dispatchers.Main) {
                        android.util.Log.d("FREETIME_CALL", "WebRTC connected - call is active")
                        callStateManager.updateState(CallState.ACTIVE, callId)
                        callState = CallState.ACTIVE
                    }
                }
            },
            audioRouter = callAudioRouter
        ).also { manager ->
            webRtcManager = manager
            val buffered = com.freetime.app.webrtc.CallSignaling.takeRemoteCandidates()
            if (buffered.isNotEmpty()) {
                android.util.Log.d("FREETIME_CALL", "Handing ${buffered.size} buffered remote ICE candidate(s) to WebRTC")
                buffered.forEach { manager.addIceCandidate(it) }
            }
        }
    }

    val clearCallState: () -> Unit = {
        callStateManager.clearState()
        com.freetime.app.webrtc.CallSignaling.endOutgoing(recipientId)
        callAudioRouter.cleanupCallAudio()
        stopCallForeground()
        try {
            webRtcManager?.close()
        } catch (e: Exception) {
            android.util.Log.w("FREETIME_CALL", "Error closing WebRTC: ${e.message}")
        }
        webRtcManager = null
        callId = ""
        callState = null
        callDurationSeconds = 0
        callErrorMessage = null
        pendingIncomingSdpOffer = ""
        isIncomingCall = false
        isMuted = false
        isSpeakerOn = false
        com.freetime.app.webrtc.CallSignaling.clearActiveCall()
        com.freetime.app.webrtc.CallSignaling.reset()
    }

    val toggleMute: () -> Unit = {
        isMuted = !isMuted
        webRtcManager?.setMuted(isMuted)
        callAudioRouter.setMicrophoneEnabled(!isMuted)
        android.util.Log.d("FREETIME_CALL", "Microphone muted: $isMuted")
    }

    val toggleSpeaker: () -> Unit = {
        isSpeakerOn = !isSpeakerOn
        callAudioRouter.setSpeakerphoneOn(isSpeakerOn)
        android.util.Log.d("FREETIME_CALL", "Speakerphone enabled: $isSpeakerOn")
    }

    val initiateOutgoingCall: (String) -> Unit = initiateOutgoingCall@ { callType ->
        // Clear stale signalling buffers first, then claim the single
        // outgoing slot (reset() releases the outgoing key).
        com.freetime.app.webrtc.CallSignaling.reset()
        if (!com.freetime.app.webrtc.CallSignaling.beginOutgoing(recipientId)) {
            android.util.Log.w("FREETIME_CALL", "Outgoing call already in progress - ignoring duplicate tap")
            return@initiateOutgoingCall
        }
        callId = ""
        callState = CallState.INITIATING
        callDurationSeconds = 0
        callErrorMessage = null
        startCallForeground(false)
        scope.launch {
            val offerSdp = try {
                val rtc = ensureWebRtc()
                rtc.createPeerConnection()
                rtc.createOffer(withVideo = false).toJson().toString()
            } catch (e: Exception) {
                android.util.Log.e("FREETIME_CALL", "Failed to build SDP offer: ${e.message}")
                ""
            }
            initiateCall(context, recipientId, callType, offerSdp)
                .onSuccess { response ->
                    val current = callState
                    if (current == null || current == CallState.ENDED || current == CallState.FAILED) {
                        android.util.Log.w("FREETIME_CALL", "Call cancelled before initiate returned - ending ${response.callId}")
                        if (com.freetime.app.webrtc.CallSignaling.beginTerminate(response.callId)) {
                            endCall(context, response.callId)
                        }
                        com.freetime.app.webrtc.CallSignaling.endOutgoing(recipientId)
                        return@onSuccess
                    }
                    callId = response.callId
                    // Replace the temporary outgoing service key with the real
                    // call id so end/remote-end can stop the right call.
                    CallForegroundService.start(context, response.callId, false, incomingCallType, recipientId)
                    flushPendingIceCandidates(response.callId)
                    // The callee can answer before this response arrives. Only
                    // move INITIATING forward; never downgrade an ACTIVE call.
                    if (current == CallState.INITIATING) {
                        callStateManager.updateState(CallState.CONNECTING, response.callId)
                        callState = CallState.CONNECTING
                    }
                    android.util.Log.d("FREETIME_CALL", "Voice call initiated with callId: ${response.callId} (offer=${offerSdp.length} chars)")
                    // The REST initiate call already emits `incomingCall` to the
                    // callee through Socket.IO. A second `call:initiate` socket
                    // event has no server handler, so it only added noise.
                }
                .onFailure { e ->
                    if (callState != CallState.INITIATING) return@onFailure
                    android.util.Log.e("FREETIME_CALL", "Failed to initiate call: ${e.message}")
                    com.freetime.app.webrtc.CallSignaling.endOutgoing(recipientId)
                    callErrorMessage = context.getString(com.freetime.app.R.string.chat_failed_initiate_call, e.message)
                    callStateManager.updateState(CallState.FAILED)
                    callState = CallState.FAILED
                }
        }
    }

    val performAccept: () -> Unit = {
        val acceptedCallId = callId
        if (acceptedCallId.isNotEmpty() &&
            com.freetime.app.webrtc.CallSignaling.beginAccept(acceptedCallId)
        ) {
            com.freetime.app.webrtc.CallSignaling.clearWaitingIncomingCall(acceptedCallId)
            val previousCallId = com.freetime.app.webrtc.CallSignaling.endActiveCallExcept(acceptedCallId)
            if (previousCallId.isNotBlank()) {
                try { webRtcManager?.close() } catch (_: Exception) {}
                webRtcManager = null
                try { callAudioRouter.cleanupCallAudio() } catch (_: Exception) {}
            }
            // Stop ringing as soon as the user accepts; keep foreground alive.
            startCallForeground(false)
            callStateManager.updateState(CallState.CONNECTING, acceptedCallId)
            callState = CallState.CONNECTING
            scope.launch {
                val answerSdp = try {
                    val rtc = ensureWebRtc()
                    rtc.createPeerConnection()
                    if (pendingIncomingSdpOffer.isNotEmpty()) {
                        val rawOffer = if (pendingIncomingSdpOffer.startsWith("{")) {
                            JSONObject(pendingIncomingSdpOffer).optString("sdp", pendingIncomingSdpOffer)
                        } else {
                            pendingIncomingSdpOffer
                        }
                        rtc.setRemoteDescriptionSuspend(
                            SessionDescription(SessionDescription.Type.OFFER, rawOffer)
                        )
                        val bufferedRemote = com.freetime.app.webrtc.CallSignaling.takeRemoteCandidates()
                        if (bufferedRemote.isNotEmpty()) {
                            android.util.Log.d("FREETIME_CALL", "Applying ${bufferedRemote.size} buffered remote ICE candidate(s)")
                            bufferedRemote.forEach { rtc.addIceCandidate(it) }
                        }
                        rtc.createAnswer(withVideo = false).toJson().toString()
                    } else {
                        android.util.Log.w("FREETIME_CALL", "No remote SDP offer available for answer")
                        ""
                    }
                } catch (e: Exception) {
                    android.util.Log.e("FREETIME_CALL", "Failed to build SDP answer: ${e.message}")
                    ""
                }
                answerCall(context, acceptedCallId, answerSdp)
                    .onSuccess {
                        callStateManager.updateState(CallState.ACTIVE, acceptedCallId)
                        callState = CallState.ACTIVE
                        callDurationSeconds = 0
                        android.util.Log.d("FREETIME_CALL", "Call answered: $acceptedCallId (answer=${answerSdp.length} chars)")
                    }
                    .onFailure { e ->
                        android.util.Log.e("FREETIME_CALL", "Failed to accept call: ${e.message}")
                        com.freetime.app.webrtc.CallSignaling.endAccept()
                        callErrorMessage = context.getString(com.freetime.app.R.string.chat_failed_accept_call, e.message)
                        callStateManager.updateState(CallState.FAILED, acceptedCallId)
                        callState = CallState.FAILED
                    }
            }
        }
    }

    val rejectCurrentCall: () -> Unit = rejectCurrentCall@ {
        val rejectedCallId = callId
        com.freetime.app.webrtc.CallSignaling.clearWaitingIncomingCall(rejectedCallId)
        if (!com.freetime.app.webrtc.CallSignaling.beginTerminate(rejectedCallId)) return@rejectCurrentCall
        com.freetime.app.webrtc.CallSignaling.endOutgoing(recipientId)
        com.freetime.app.webrtc.CallSignaling.forgetIncoming(rejectedCallId)
        com.freetime.app.services.CallForegroundService.stop(context, rejectedCallId)
        if (callErrorMessage == null) callErrorMessage = context.getString(com.freetime.app.R.string.chat_call_declined)
        callStateManager.updateState(CallState.ENDED, rejectedCallId)
        callState = CallState.ENDED
        if (rejectedCallId.isNotEmpty()) {
            scope.launch(Dispatchers.IO) {
                rejectCall(context, rejectedCallId)
                    .onFailure { e ->
                        android.util.Log.e("FREETIME_CALL", "Failed to reject call: ${e.message}")
                    }
            }
        }
    }

    val endCallById: (String) -> Unit = endCallById@ { targetCallId ->
        val endingId = targetCallId.ifBlank { callId }
        if (endingId.isBlank()) return@endCallById
        val isCurrentCall = endingId == callId
        com.freetime.app.webrtc.CallSignaling.clearWaitingIncomingCall(endingId)
        if (!com.freetime.app.webrtc.CallSignaling.beginTerminate(endingId)) return@endCallById
        if (isCurrentCall) {
            com.freetime.app.webrtc.CallSignaling.endOutgoing(recipientId)
            com.freetime.app.webrtc.CallSignaling.forgetIncoming(endingId)
            com.freetime.app.services.CallForegroundService.stop(context, endingId)
            if (callErrorMessage == null) callErrorMessage = context.getString(com.freetime.app.R.string.chat_call_ended)
            if (callState != CallState.FAILED) {
                callStateManager.updateState(CallState.ENDED, endingId)
            }
            callState = CallState.ENDED
        } else {
            com.freetime.app.webrtc.CallSignaling.forgetIncoming(endingId)
            com.freetime.app.services.CallForegroundService.stop(context, endingId)
        }
        scope.launch(Dispatchers.IO) {
            endCall(context, endingId)
                .onFailure { e ->
                    android.util.Log.e("FREETIME_CALL", "Failed to end call $endingId: ${e.message}")
                }
            try {
                com.freetime.app.services.WebSocketManager.getInstance()
                    .send("call:end", org.json.JSONObject().apply { put("callId", endingId) })
            } catch (_: Exception) {}
        }
    }
    val hangUpCall: () -> Unit = { endCallById(callId) }

    val micPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (!granted) {
            pendingCallAfterPermission = false
            pendingAcceptAfterPermission = false
            android.util.Log.w("FREETIME_CALL", "Microphone permission denied")
            callErrorMessage = context.getString(com.freetime.app.R.string.chat_microphone_permission_required)
            callStateManager.updateState(CallState.FAILED)
            callState = CallState.FAILED
        }
        // The LaunchedEffect below owns the pending flags. Calling them here
        // as well started two WebRTC calls / two answers after one permission
        // grant.
    }

    val startOutgoingCall: (String) -> Unit = { callType ->
        if (callType == "video") {
            // Video calls are not available yet. Do not start any signalling.
            showVideoComingSoon = true
        } else if (callState == null) {
            incomingCallType = callType
            isIncomingCall = false
            callErrorMessage = null
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
            ) {
                initiateOutgoingCall(callType)
            } else {
                pendingCallAfterPermission = true
                micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            }
        }
    }

    val answerCurrentCall: () -> Unit = {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            performAccept()
        } else {
            pendingAcceptAfterPermission = true
            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    LaunchedEffect(pendingCallAfterPermission, pendingAcceptAfterPermission) {
        val hasMic = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        if (hasMic && pendingCallAfterPermission) {
            pendingCallAfterPermission = false
            initiateOutgoingCall(incomingCallType)
        }
        if (hasMic && pendingAcceptAfterPermission) {
            pendingAcceptAfterPermission = false
            performAccept()
        }
    }

    LaunchedEffect(acceptCallOnOpen, pendingCallId) {
        if (acceptCallOnOpen && !pendingCallId.isNullOrEmpty()) {
            val autoAcceptCallId = pendingCallId ?: ""
            android.util.Log.d("FREETIME_CALL", "Auto-accept call from notification: callId=$autoAcceptCallId")
            callId = autoAcceptCallId
            isIncomingCall = true
            incomingCallType = "voice"
            callErrorMessage = null
            callState = CallState.RINGING
            callStateManager.updateState(CallState.RINGING, autoAcceptCallId)

            // The ringing activity stashed the offer before navigating here.
            // Prefer it over waiting for a socket event that may have fired
            // before this composition existed.
            com.freetime.app.webrtc.CallSignaling.incomingInfo(autoAcceptCallId)?.let { info ->
                if (info.callType.isNotEmpty()) incomingCallType = info.callType
                if (pendingIncomingSdpOffer.isEmpty()) pendingIncomingSdpOffer = info.offerSdp
            }
            if (pendingIncomingSdpOffer.isEmpty()) {
                val stashedOffer = com.freetime.app.webrtc.CallSignaling.takeIncomingOffer(autoAcceptCallId)
                if (stashedOffer.isNotEmpty()) pendingIncomingSdpOffer = stashedOffer
            }

            var waitMs = 0
            while (pendingIncomingSdpOffer.isEmpty() && waitMs < 5000) {
                delay(500)
                waitMs += 500
            }

            if (pendingIncomingSdpOffer.isEmpty()) {
                android.util.Log.d("FREETIME_CALL", "No SDP from WebSocket - fetching call details via REST API")
                withContext(Dispatchers.IO) { apiService.getCall(autoAcceptCallId) }
                    .onSuccess { json ->
                        val offerObject = json.optJSONObject("offer")
                        val sdp = if (offerObject != null) {
                            val raw = offerObject.optString("sdp", "")
                            if (raw.startsWith("{")) {
                                try { JSONObject(raw).optString("sdp", raw) } catch (e: Exception) { raw }
                            } else if (raw.isEmpty()) {
                                offerObject.toString()
                            } else {
                                raw
                            }
                        } else {
                            val raw = json.optString("offer", "")
                            if (raw.startsWith("{")) {
                                try { JSONObject(raw).optString("sdp", raw) } catch (e: Exception) { raw }
                            } else {
                                raw
                            }
                        }
                        val status = json.optString("status", "")
                        if (sdp.isNotEmpty() && status == "ringing") {
                            pendingIncomingSdpOffer = sdp
                            android.util.Log.d("FREETIME_CALL", "Got SDP offer from REST API (${sdp.length} chars)")
                        } else {
                            android.util.Log.w("FREETIME_CALL", "Call status=$status, no valid SDP offer")
                        }
                    }
                    .onFailure { e ->
                        android.util.Log.e("FREETIME_CALL", "REST getCall failed: ${e.message}")
                    }
            }

            if (pendingIncomingSdpOffer.isNotEmpty()) {
                android.util.Log.d("FREETIME_CALL", "Got SDP offer - auto-accepting call")
                answerCurrentCall()
            } else {
                android.util.Log.w("FREETIME_CALL", "No SDP offer available - call may have ended")
                callErrorMessage = context.getString(com.freetime.app.R.string.chat_call_no_longer_available)
                callStateManager.updateState(CallState.ENDED, autoAcceptCallId)
                callState = CallState.ENDED
            }
        }
    }

    LaunchedEffect(Unit) {
        com.freetime.app.webrtc.CallSignaling.autoAcceptCallId.collect { reqId ->
            if (reqId.isBlank()) return@collect
            val info = com.freetime.app.webrtc.CallSignaling.incomingInfo(reqId)
            if (info == null || info.callerId != recipientId) return@collect
            com.freetime.app.webrtc.CallSignaling.consumeAutoAccept(reqId)
            if (callState == CallState.ACTIVE && callId == reqId) return@collect
            android.util.Log.d("FREETIME_CALL", "Auto-accept requested via signal: $reqId")
            callId = reqId
            isIncomingCall = true
            incomingCallType = info.callType.ifBlank { "voice" }
            callErrorMessage = null
            callState = CallState.RINGING
            callStateManager.updateState(CallState.RINGING, reqId)
            if (pendingIncomingSdpOffer.isEmpty()) pendingIncomingSdpOffer = info.offerSdp
            if (pendingIncomingSdpOffer.isEmpty()) {
                val stashed = com.freetime.app.webrtc.CallSignaling.takeIncomingOffer(reqId)
                if (stashed.isNotEmpty()) pendingIncomingSdpOffer = stashed
            }
            var waitMs = 0
            while (pendingIncomingSdpOffer.isEmpty() && waitMs < 5000) {
                delay(500)
                waitMs += 500
            }
            if (pendingIncomingSdpOffer.isEmpty()) {
                withContext(Dispatchers.IO) { apiService.getCall(reqId) }
                    .onSuccess { json ->
                        val offerObject = json.optJSONObject("offer")
                        val raw = when {
                            offerObject != null -> offerObject.optString("sdp", "").ifEmpty { offerObject.toString() }
                            else -> json.optString("offer", "")
                        }
                        val sdp = if (raw.startsWith("{")) try { JSONObject(raw).optString("sdp", raw) } catch (_: Exception) { raw } else raw
                        if (sdp.isNotEmpty() && json.optString("status", "") == "ringing") pendingIncomingSdpOffer = sdp
                    }
            }
            if (pendingIncomingSdpOffer.isNotEmpty()) answerCurrentCall() else {
                callErrorMessage = context.getString(com.freetime.app.R.string.chat_call_no_longer_available)
                callStateManager.updateState(CallState.ENDED, reqId)
                callState = CallState.ENDED
            }
        }
    }

    LaunchedEffect(callState, callId) {
        val state = callState
        val id = callId
        if (state != null && state != CallState.ENDED && state != CallState.FAILED && id.isNotBlank()) {
            com.freetime.app.webrtc.CallSignaling.registerActiveCall(id, recipientId) { endingId ->
                endCallById(endingId)
            }
        } else {
            com.freetime.app.webrtc.CallSignaling.clearActiveCall(id.ifBlank { null })
        }
    }

    DisposableEffect(callId) {
        onDispose {
            com.freetime.app.webrtc.CallSignaling.clearActiveCall(callId.ifBlank { null })
        }
    }

    LaunchedEffect(callState, callId) {
        val waiting = callState == CallState.RINGING || callState == CallState.CONNECTING
        if (waiting && callId.isNotEmpty()) {
            android.util.Log.d("FREETIME_CALL", "Waiting for call: $callId (timeout in 60s, incoming=$isIncomingCall)")
            delay(60_000)
            val stillWaiting = callState == CallState.RINGING || callState == CallState.CONNECTING
            if (stillWaiting) {
                callErrorMessage = if (isIncomingCall) context.getString(com.freetime.app.R.string.chat_missed_call) else context.getString(com.freetime.app.R.string.chat_no_answer_timeout)
                android.util.Log.d("FREETIME_CALL", "Call timeout after 60 seconds (incoming=$isIncomingCall)")
                if (isIncomingCall) rejectCurrentCall() else hangUpCall()
            }
        }
    }

    LaunchedEffect(callState, callId) {
        if (callState == CallState.CONNECTING && callId.isNotEmpty() && !isIncomingCall) {
            var waitedMs = 0
            while (callState == CallState.CONNECTING && waitedMs < 60_000) {
                delay(2000)
                waitedMs += 2000
                withContext(Dispatchers.IO) { apiService.getCall(callId) }
                    .onSuccess { json ->
                        when (json.optString("status", "")) {
                            "answered", "active" -> {
                                // The Socket.IO event may have been missed
                                // while reconnecting; apply the stored answer
                                // from the REST record as a fallback.
                                val answerRaw = json.optString("answer", "")
                                if (answerRaw.isNotEmpty() && !answerRaw.equals("null", ignoreCase = true)) {
                                    com.freetime.app.webrtc.CallSignaling.applyAnswer(webRtcManager, answerRaw, scope)
                                }
                                callStateManager.updateState(CallState.ACTIVE, callId)
                                callState = CallState.ACTIVE
                                callDurationSeconds = 0
                                android.util.Log.d("FREETIME_CALL", "Call answered: $callId")
                            }
                            "rejected", "declined", "ended", "missed", "failed" -> {
                                android.util.Log.w("FREETIME_CALL", "Call ended by remote party: $callId")
                                callErrorMessage = context.getString(com.freetime.app.R.string.chat_call_ended)
                                callStateManager.updateState(CallState.ENDED, callId)
                                callState = CallState.ENDED
                            }
                        }
                    }
            }
        }
    }

    LaunchedEffect(callState) {
        when (callState) {
            CallState.ACTIVE -> {
                startCallForeground(false)
                callAudioRouter.initializeCallAudio(isSpeakerOn)
                callAudioRouter.setMicrophoneEnabled(!isMuted)
                while (callState == CallState.ACTIVE) {
                    delay(1000)
                    callDurationSeconds += 1
                    android.util.Log.d("FREETIME_CALL", "Call duration: ${ChatUtils.formatCallDuration(callDurationSeconds)}")
                }
            }
            CallState.ENDED -> {
                // Stop audio/media immediately so the user doesn't hear remote audio
                // after hanging up; keep the ENDED UI visible briefly.
                try { callAudioRouter.cleanupCallAudio() } catch (_: Exception) {}
                stopCallForeground()
                try { webRtcManager?.close() } catch (_: Exception) {}
                webRtcManager = null
                delay(2000)
                if (callState == CallState.ENDED) clearCallState()
            }
            CallState.FAILED -> {
                try { callAudioRouter.cleanupCallAudio() } catch (_: Exception) {}
                stopCallForeground()
                try { webRtcManager?.close() } catch (_: Exception) {}
                webRtcManager = null
                delay(3000)
                if (callState == CallState.FAILED) clearCallState()
            }
            else -> Unit
        }
    }

    val database = remember { com.freetime.app.data.local.database.FreeTimeDatabase.getInstance(context) }
    val encryptionManager = remember { com.freetime.app.data.local.encryption.EncryptionManager(context) }
    val messageRepository = remember { com.freetime.app.data.repository.MessageRepository(database, encryptionManager, context) }
    val offlineTransport = remember { P2PChatTransport(context) }


    // Deletions happen locally first. The other device is notified through a
    // dedicated control signal (works even after the master's short message
    // relay TTL), while the REST delete still cleans the relay when it is
    // still present. If the request cannot reach the server it is queued and
    // replayed by OfflineMessageQueue on reconnect, so the message never pops
    // back into the conversation.
    fun deletePrivateMessage(msgId: String) {
        scope.launch {
            messages = messages.filterNot { it.id == msgId }
            withContext(Dispatchers.IO) {
                try {
                    messageRepository.deleteMessageLocally(msgId)
                } catch (_: Exception) {
                }
            }

            // Keep this queued until the peer acknowledges it (or it expires),
            // so a recipient that was offline still learns about the deletion
            // on a later reconnect.
            com.freetime.app.data.local.PendingDeletionStore.enqueue(
                context, "message", msgId, recipientId
            )
            com.freetime.app.services.WebSocketManager.getInstance()
                .sendMessageDeleted(recipientId, listOf(msgId))

            val result = apiService.deleteMessage(msgId)
            if (result.isSuccess) {
                Toast.makeText(context, context.getString(com.freetime.app.R.string.chat_message_deleted), Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(
                    context,
                    context.getString(com.freetime.app.R.string.chat_message_deleted_locally_sync),
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    LaunchedEffect(Unit) {
        ServerStatusManager.isServerDown.collect { down ->
            isServerDown = down
        }
    }

    // Resolve before any network call so an offline chat shows the cached peer
    // identity instead of the raw database id.



    // Full last-known profile, kept in the local database for offline chats.
    val isAnnouncementChat = recipientId == com.freetime.app.api.ANNOUNCEMENT_USER_ID
    val announcementDeliveredAt = remember { mutableStateOf(mutableMapOf<String, Long>()) }
    val announcementNow = remember { mutableStateOf(System.currentTimeMillis()) }
    if (isAnnouncementChat) {
        LaunchedEffect(Unit) {
            while (true) {
                announcementNow.value = System.currentTimeMillis()
                kotlinx.coroutines.delay(1000)
            }
        }
        LaunchedEffect(messages) {
            messages.forEach { msg ->
                if (!announcementDeliveredAt.value.containsKey(msg.id)) {
                    announcementDeliveredAt.value[msg.id] = System.currentTimeMillis()
                }
            }
        }
    }
    val SEND_DEBOUNCE_MS = 500L


    val TYPING_INDICATOR_DEBOUNCE_MS = 1000L

    val keyboardController = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current

    BackHandler {
        if (isInputFocused) {
            keyboardController?.hide()
            focusManager.clearFocus()
        } else {
            onNavigateBack()
        }
    }

    LaunchedEffect(Unit) {
        val wsManager = com.freetime.app.services.WebSocketManager.getInstance()
        wsManager.connectionState.collect { state ->
            wsConnected = state == com.freetime.app.services.ConnectionState.CONNECTED
        }
    }

    LaunchedEffect(recipientId) {
        try {
            val result = apiService.getFriends()
            result.onSuccess { friends ->
                isFriend = friends.any { it.userId == recipientId }
                android.util.Log.d("FREETIME_CHAT", "Friendship status for $recipientId: $isFriend")
            }.onFailure {
                android.util.Log.e("FREETIME_CHAT", "Failed to check friendship status: ${it.message}")
            }
        } catch (e: Exception) {
            android.util.Log.e("FREETIME_CHAT", "Error checking friendship: ${e.message}")
        }
    }

    LaunchedEffect(recipientId, chatName) {
        resolvePeerIdentity(context, recipientId, chatName).let { identity ->
            if (unresolvedChatName(recipientName, recipientId)) recipientName = identity.displayName
            if (recipientUsername.isBlank() || recipientUsername == recipientId) recipientUsername = identity.username
            if (recipientAvatar.isNullOrBlank()) recipientAvatar = identity.avatar
        }
    }

    LaunchedEffect(messages.size, recipientId, recipientName, recipientAvatar) {
        if (messages.isNotEmpty()) {
            val peer = resolvePeerIdentity(context, recipientId, recipientName, recipientAvatar)
            val repairedName = if (unresolvedChatName(recipientName, recipientId)) peer.displayName else recipientName
            if (repairedName != recipientName) recipientName = repairedName
            if (recipientUsername.isBlank() || recipientUsername == recipientId) recipientUsername = peer.username
            if (recipientAvatar.isNullOrBlank()) recipientAvatar = peer.avatar
            messages = messages.map { message ->
                if (message.isSender) message else {
                    val unresolvedPeer = unresolvedChatName(message.senderName, message.senderId)
                    val name = if (unresolvedPeer) repairedName else message.senderName
                    val avatar = message.senderAvatar?.takeIf { it.isNotBlank() && it != "null" } ?: recipientAvatar ?: peer.avatar
                    if (name != message.senderName || avatar != message.senderAvatar) {
                        message.copy(senderName = name, senderAvatar = avatar)
                    } else message
                }
            }
        }
    }

    LaunchedEffect(visibleImageMediaIds) {
        if (visibleImageMediaIds.isNotEmpty()) {
            val recentlyAdded = visibleImageMediaIds.last()
            delay(3000)
            visibleImageMediaIds = visibleImageMediaIds - recentlyAdded
            android.util.Log.d("FREETIME_MEDIA", "View-once expired for: $recentlyAdded")
        }
    }

    fun sendMediaDownloadRequests(mediaIds: List<String>) {
        scope.launch {
            try {
                var successCount = 0
                var failureCount = 0

                for (mediaId in mediaIds) {
                    try {
                        val result = apiService.requestMediaDownload(mediaId)
                        result.onSuccess {
                            android.util.Log.d("FREETIME_MEDIA", "Download request sent for $mediaId")
                            mediaDownloadRequests = mediaDownloadRequests + (mediaId to "pending")
                            successCount++
                        }
                        result.onFailure { error ->
                            android.util.Log.e("FREETIME_MEDIA", "Failed: ${error.message}")
                            failureCount++
                        }
                    } catch (e: Exception) {
                        android.util.Log.e("FREETIME_MEDIA", "Exception: ${e.message}")
                        failureCount++
                    }
                }

                val msg = if (successCount > 0) context.getString(com.freetime.app.R.string.chat_sent_requests, successCount) else context.getString(com.freetime.app.R.string.chat_failed_send_requests)
                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                isMultiSelectMode = false
                selectedMessages = emptySet()
            } catch (e: Exception) {
                android.util.Log.e("FREETIME_MEDIA", "Error: ${e.message}")
                Toast.makeText(context, context.getString(com.freetime.app.R.string.chat_error_with_message, e.message), Toast.LENGTH_SHORT).show()
            }
        }
    }

    fun approveDownloadRequest(requestId: String) {
        scope.launch {
            val req = messages.firstNotNullOfOrNull { m -> m.pendingRequests.find { it.requestId == requestId } }
            apiService.approveMediaDownloadRequest(requestId).onSuccess {
                messages = messages.map { m ->
                    m.copy(pendingRequests = m.pendingRequests.filterNot { it.requestId == requestId })
                }
                com.freetime.app.utils.DownloadRequestHistory.record(
                    context,
                    com.freetime.app.utils.DownloadRequestHistory.Entry(
                        requestId = requestId,
                        mediaId = req?.mediaId ?: "",
                        requesterName = req?.requesterName ?: "",
                        chatId = recipientId,
                        action = "approved",
                        timestamp = System.currentTimeMillis()
                    )
                )
                Toast.makeText(context, context.getString(com.freetime.app.R.string.chat_download_request_approved), Toast.LENGTH_SHORT).show()
            }.onFailure { e ->
                Toast.makeText(context, context.getString(com.freetime.app.R.string.chat_failed_approve, e.message), Toast.LENGTH_SHORT).show()
            }
        }
    }

    fun denyDownloadRequest(requestId: String) {
        scope.launch {
            val req = messages.firstNotNullOfOrNull { m -> m.pendingRequests.find { it.requestId == requestId } }
            apiService.denyMediaDownloadRequest(requestId).onSuccess {
                messages = messages.map { m ->
                    m.copy(pendingRequests = m.pendingRequests.filterNot { it.requestId == requestId })
                }
                com.freetime.app.utils.DownloadRequestHistory.record(
                    context,
                    com.freetime.app.utils.DownloadRequestHistory.Entry(
                        requestId = requestId,
                        mediaId = req?.mediaId ?: "",
                        requesterName = req?.requesterName ?: "",
                        chatId = recipientId,
                        action = "denied",
                        timestamp = System.currentTimeMillis()
                    )
                )
                Toast.makeText(context, context.getString(com.freetime.app.R.string.chat_download_request_denied), Toast.LENGTH_SHORT).show()
            }.onFailure { e ->
                Toast.makeText(context, context.getString(com.freetime.app.R.string.chat_failed_deny, e.message), Toast.LENGTH_SHORT).show()
            }
        }
    }

    fun downloadAndSaveMediaFile(data: com.freetime.app.services.WebSocketManager.MediaDownloadResponseData, originalFileName: String? = null) {
        scope.launch(Dispatchers.IO) {
            try {
                android.util.Log.d("FREETIME_MEDIA", " Starting auto-download of approved media: ${data.mediaId}")

                val downloadUrl = if (data.downloadUrl?.startsWith("http") == true) {
                    data.downloadUrl
                } else if (!data.downloadUrl.isNullOrEmpty()) {
                    val baseUrl = apiService.getBaseUrl()
                    "${baseUrl.trimEnd('/')}${data.downloadUrl}"
                } else {
                    android.util.Log.e("FREETIME_MEDIA", "No download URL provided in approval")
                    return@launch
                }

                val token = prefs.getToken() ?: return@launch
                val request = okhttp3.Request.Builder()
                    .url(downloadUrl)
                    .addHeader("Authorization", "Bearer $token")
                    .get()
                    .build()

            val trustAllCerts = arrayOf<javax.net.ssl.TrustManager>(object : javax.net.ssl.X509TrustManager {
                override fun getAcceptedIssuers(): Array<java.security.cert.X509Certificate> = arrayOf()
                override fun checkClientTrusted(certs: Array<java.security.cert.X509Certificate>, authType: String) {}
                override fun checkServerTrusted(certs: Array<java.security.cert.X509Certificate>, authType: String) {}
            })
            val sslContext = javax.net.ssl.SSLContext.getInstance("TLS")
            sslContext.init(null, trustAllCerts, java.security.SecureRandom())

            val client = okhttp3.OkHttpClient.Builder()
                .sslSocketFactory(sslContext.socketFactory, trustAllCerts[0] as javax.net.ssl.X509TrustManager)
                .hostnameVerifier { _, _ -> true }
                .build()

            val response = client.newCall(request).execute()

            if (!response.isSuccessful) {
                android.util.Log.e("FREETIME_MEDIA", "Download failed: ${response.code}")
                return@launch
            }

                val encryptedBytes = response.body?.bytes() ?: return@launch
                android.util.Log.d("FREETIME_MEDIA", "Downloaded ${encryptedBytes.size} bytes")

                val decryptedBytes = if (data.encrypted && !data.encryptionKey.isNullOrEmpty() && data.encryptionKey != "client-side") {
                    try {
                        val encryptor = com.freetime.app.security.MediaEncryption(context)
                        encryptor.decryptMedia(encryptedBytes, data.encryptionKey)
                    } catch (decryptError: Exception) {
                        android.util.Log.e("FREETIME_MEDIA", "Decryption failed: ${decryptError.message}")
                        return@launch
                    }
                } else {
                    encryptedBytes
                }

                val mimeType = data.mimeType ?: when {
                    data.fileName?.endsWith(".mp4") == true || data.fileName?.endsWith(".mov") == true || data.fileName?.endsWith(".avi") == true || data.fileName?.endsWith(".mkv") == true || data.fileName?.endsWith(".webm") == true || data.fileName?.endsWith(".flv") == true || data.fileName?.endsWith(".wmv") == true -> "video/mp4"
                    data.fileName?.endsWith(".png") == true -> "image/png"
                    data.fileName?.endsWith(".jpg") == true || data.fileName?.endsWith(".jpeg") == true -> "image/jpeg"
                    data.fileName?.endsWith(".gif") == true -> "image/gif"
                    data.fileName?.endsWith(".webp") == true -> "image/webp"
                    data.fileName?.endsWith(".bmp") == true -> "image/bmp"
                    data.fileName?.endsWith(".svg") == true -> "image/svg+xml"
                    data.fileName?.endsWith(".mp3") == true || data.fileName?.endsWith(".wav") == true || data.fileName?.endsWith(".flac") == true || data.fileName?.endsWith(".aac") == true || data.fileName?.endsWith(".ogg") == true || data.fileName?.endsWith(".wma") == true -> "audio/mpeg"
                    data.fileName?.endsWith(".pdf") == true -> "application/pdf"
                    data.fileName?.endsWith(".zip") == true || data.fileName?.endsWith(".rar") == true || data.fileName?.endsWith(".7z") == true || data.fileName?.endsWith(".tar") == true || data.fileName?.endsWith(".gz") == true -> "application/zip"
                    data.fileName?.endsWith(".doc") == true || data.fileName?.endsWith(".docx") == true -> "application/msword"
                    data.fileName?.endsWith(".xls") == true || data.fileName?.endsWith(".xlsx") == true -> "application/vnd.ms-excel"
                    data.fileName?.endsWith(".ppt") == true || data.fileName?.endsWith(".pptx") == true -> "application/vnd.ms-powerpoint"
                    data.fileName?.endsWith(".txt") == true -> "text/plain"
                    data.fileName?.endsWith(".csv") == true -> "text/csv"
                    data.fileName?.endsWith(".json") == true -> "application/json"
                    data.fileName?.endsWith(".xml") == true -> "application/xml"
                    data.fileName?.endsWith(".apk") == true -> "application/vnd.android.package-archive"
                    else -> "application/octet-stream"
                }

                val mediaType = when {
                    mimeType.startsWith("image") -> "image"
                    mimeType.startsWith("video") -> "video"
                    mimeType.startsWith("audio") -> "audio"
                    else -> "document"
                }

                var finalFileName = originalFileName ?: data.fileName ?: "media_${System.currentTimeMillis()}"
                val baseName = finalFileName.substringBeforeLast(".")
                val ext = android.webkit.MimeTypeMap.getSingleton().getExtensionFromMimeType(mimeType)
                    ?: finalFileName.substringAfterLast(".", "").takeIf { it.length <= 4 && it.all { c -> c.isLetterOrDigit() } }
                finalFileName = if (!ext.isNullOrEmpty()) "$baseName.$ext" else finalFileName

                android.util.Log.d("FREETIME_MEDIA", " Saving media to public storage: $finalFileName")
                val saved = if (android.os.Build.VERSION.SDK_INT >= 29) {
                    val contentValues = android.content.ContentValues().apply {
                        put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, finalFileName)
                        put(android.provider.MediaStore.MediaColumns.MIME_TYPE, mimeType)
                        when (mediaType) {
                            "image" -> {
                                put(android.provider.MediaStore.MediaColumns.RELATIVE_PATH, "${android.os.Environment.DIRECTORY_PICTURES}/FreeTime")
                            }
                            "video" -> {
                                put(android.provider.MediaStore.MediaColumns.RELATIVE_PATH, "${android.os.Environment.DIRECTORY_MOVIES}/FreeTime")
                            }
                            else -> {
                                put(android.provider.MediaStore.MediaColumns.RELATIVE_PATH, "${android.os.Environment.DIRECTORY_DOWNLOADS}/FreeTime")
                            }
                        }
                    }
                    val collectionUri = when (mediaType) {
                        "image" -> android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                        "video" -> android.provider.MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                        else -> android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI
                    }
                    try {
                        val uri = context.contentResolver.insert(collectionUri, contentValues)
                        if (uri != null) {
                            context.contentResolver.openOutputStream(uri)?.use { it.write(decryptedBytes) }
                            true
                        } else false
                    } catch (e: Exception) {
                        android.util.Log.e("FREETIME_MEDIA", "MediaStore save failed: ${e.message}")
                        false
                    }
                } else {
                    try {
                        val targetDir = when (mediaType) {
                            "image" -> android.os.Environment.DIRECTORY_PICTURES
                            "video" -> android.os.Environment.DIRECTORY_MOVIES
                            else -> android.os.Environment.DIRECTORY_DOWNLOADS
                        }
                        val mediaDir = java.io.File(android.os.Environment.getExternalStoragePublicDirectory(targetDir), "FreeTime")
                        if (!mediaDir.exists()) mediaDir.mkdirs()
                        val file = java.io.File(mediaDir, finalFileName)
                        file.writeBytes(decryptedBytes)
                        val intent = android.content.Intent(android.content.Intent.ACTION_MEDIA_SCANNER_SCAN_FILE)
                        intent.data = android.net.Uri.fromFile(file)
                        context.sendBroadcast(intent)
                        true
                    } catch (e: Exception) {
                        android.util.Log.e("FREETIME_MEDIA", "Legacy save failed: ${e.message}")
                        false
                    }
                }
                if (saved) {
                    android.util.Log.d("FREETIME_MEDIA", " Media saved to public storage: $finalFileName")
                    val displayType = when (mediaType) {
                        "image" -> context.getString(com.freetime.app.R.string.chat_media_type_image)
                        "video" -> context.getString(com.freetime.app.R.string.chat_media_type_video)
                        "audio" -> context.getString(com.freetime.app.R.string.chat_media_type_audio)
                        else -> context.getString(com.freetime.app.R.string.chat_media_type_file)
                    }
                    val friendlyName = finalFileName.substringBeforeLast(".").take(30)
                    scope.launch(Dispatchers.Main) {
                        Toast.makeText(context, context.getString(com.freetime.app.R.string.chat_media_saved_named, displayType, friendlyName, mediaType), Toast.LENGTH_SHORT).show()
                    }
                } else {
                    android.util.Log.e("FREETIME_MEDIA", " Failed to save media to public storage, falling back to private")
                    scope.launch(Dispatchers.Main) {
                        Toast.makeText(context, context.getString(com.freetime.app.R.string.chat_media_saved_app_storage), Toast.LENGTH_SHORT).show()
                    }
                }
            } catch (e: Exception) {
                android.util.Log.e("FREETIME_MEDIA", "Error downloading media: ${e.message}", e)
                scope.launch(Dispatchers.Main) {
                    Toast.makeText(context, context.getString(com.freetime.app.R.string.chat_failed_download_media, e.message ?: context.getString(com.freetime.app.R.string.chat_unknown_error_try_again)), Toast.LENGTH_SHORT).show()
                }
            }
        }
    }


    val chatBgPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        if (uri != null) {
            try {
                val bgDir = java.io.File(context.getExternalFilesDir(null), "chat_backgrounds")
                if (!bgDir.exists()) bgDir.mkdirs()
                val destFile = java.io.File(bgDir, "bg_${recipientId}.jpg")
                context.contentResolver.openInputStream(uri)?.use { input ->
                    destFile.outputStream().use { output ->
                        input.copyTo(output)
                    }
                }
                prefs.setChatBackgroundForUser(recipientId, destFile.absolutePath)
                currentChatBgPath = destFile.absolutePath
                Toast.makeText(context, context.getString(com.freetime.app.R.string.chat_background_set), Toast.LENGTH_SHORT).show()
            } catch (e: Exception) {
                Toast.makeText(context, context.getString(com.freetime.app.R.string.chat_failed_set_background, e.message), Toast.LENGTH_SHORT).show()
            }
        }
    }

    // 0 = Emoji, 1 = Stickers. Lets the dedicated sticker button open the
    // shared picker straight on the sticker tab.
    val pickerVisible = showEmojiPicker || showGifPicker
    LaunchedEffect(pickerVisible) {
        if (pickerVisible) {
            keyboardController?.hide()
            focusManager.clearFocus()
        }
    }

    LaunchedEffect(recipientId) {
        val wsManager = com.freetime.app.services.WebSocketManager.getInstance()
        if (!wsManager.isConnected()) {
            android.util.Log.d("FREETIME_CHAT", " WebSocket not connected, initiating connection...")
            scope.launch {
                try {
                    apiService.connectWebSocket()
                    android.util.Log.d("FREETIME_CHAT", " WebSocket connected in chat screen")
                } catch (e: Exception) {
                    android.util.Log.w("FREETIME_CHAT", " WebSocket connection attempted but failed: ${e.message}")
                }
            }
        }
    }

    LaunchedEffect(searchQuery) {
        if (searchQuery.isBlank()) {
            showSearchResults = false
            searchResults = emptyList()
            lastSearchQuery = ""
            return@LaunchedEffect
        }

        delay(500)

        if (searchQuery == lastSearchQuery) {
            return@LaunchedEffect
        }

        isSearching = true
        lastSearchQuery = searchQuery

        try {
            val result = apiService.searchMessages(recipientId, searchQuery, limit = 50)
            result.onSuccess { results ->
                searchResults = results.map { apiMsg ->
                    val peer = ContactIdentityResolver.resolve(
                        context = context,
                        userId = apiMsg.senderId,
                        fallbackName = recipientName.takeIf { it != apiMsg.senderId }
                    )
                    Message(
                        id = apiMsg._id,
                        content = apiMsg.content,
                        senderName = if (apiMsg.senderId == currentUserId) currentUsername else peer.displayName,
                        isSender = apiMsg.senderId == currentUserId,
                        timestamp = apiMsg.timestamp.toString(),
                        isRead = true,
                        status = "sent",
                        mediaType = apiMsg.mediaType,
                        mediaName = apiMsg.mediaName,
                        senderId = apiMsg.senderId,
                        senderAvatar = if (apiMsg.senderId == currentUserId) null else peer.avatar,
                        senderTags = emptyList(),
                        senderIsAdmin = false,
                        senderIsModerator = false
                    )
                }
                showSearchResults = true
                android.util.Log.d("FREETIME_CHAT", "Found ${results.size} messages matching: $searchQuery")
            }.onFailure { error ->
                android.util.Log.e("FREETIME_CHAT", "Search error: ${error.message}")
                showSearchResults = false
                searchResults = emptyList()
            }
        } catch (e: Exception) {
            android.util.Log.e("FREETIME_CHAT", "Search exception: ${e.message}")
            showSearchResults = false
            searchResults = emptyList()
        } finally {
            isSearching = false
        }
    }

    val listState = key(recipientId) { rememberLazyListState() }
    var targetMediaScrolled by remember(recipientId, targetMediaId) { mutableStateOf(false) }

    val token = prefs.getToken() ?: ""

    val webSocketListener = remember {
        object : com.freetime.app.services.WebSocketManager.WebSocketListener {
            override fun onNewMessage(message: com.freetime.app.services.WebSocketManager.MessageData) {
                android.util.Log.d("FREETIME_CHAT", " WebSocket onNewMessage called: from=${message.senderId}, to=${message.recipientId}, content='${message.content}'")
                scope.launch(Dispatchers.Main) {
                    if (message.senderId == recipientId && message.recipientId == currentUserId) {
                        if (message.senderId != currentUserId) {
                            ContactIdentityResolver.cacheFromMessage(
                                context = context,
                                senderId = message.senderId,
                                username = message.senderUsername,
                                displayName = message.senderDisplayName ?: message.senderUsername,
                                avatar = message.senderAvatar
                            )
                        }
                        val incomingIdentity = ContactIdentityResolver.resolve(
                            context, message.senderId, recipientName, message.senderAvatar
                        )
                        recipientName = incomingIdentity.displayName
                        recipientUsername = incomingIdentity.username.ifBlank { recipientUsername }
                        recipientAvatar = incomingIdentity.avatar ?: recipientAvatar
                        val dedupMediaId = """^\[Media: ([^|\]]+)(?:\|[^\]]*)?\]""".toRegex()
                            .find(message.content)?.groupValues?.get(1)
                        val isDuplicateById = messages.any { it.id == message.messageId }
                        val isDuplicateByMedia = dedupMediaId != null && messages.any { it.mediaId == dedupMediaId }
                        val isDuplicateByContent = !isDuplicateById && !isDuplicateByMedia &&
                            messages.any { it.content == message.content && it.isSender == (message.senderId == currentUserId) }
                        if (isDuplicateById || isDuplicateByMedia || isDuplicateByContent) {
                            android.util.Log.d("FREETIME_CHAT", " Duplicate message received via WebSocket - ignoring: ${message.messageId} (id=$isDuplicateById, media=$isDuplicateByMedia, content=$isDuplicateByContent)")
                        } else {
                            android.util.Log.d("FREETIME_CHAT", " Message matches current chat - adding to UI: ${message.content}")

                            scope.launch(Dispatchers.IO) {
                                val encryptedContent = encryptionManager.encrypt(
                                    message.content,
                                    "$recipientId:${message.senderId}"
                                )
                                val isMediaContent = message.content.startsWith("[Media:")
                                val incomingMediaName = if (isMediaContent) {
                                    message.mediaName?.takeIf { it.isNotBlank() && it != "null" }
                                        ?: message.content.substringAfter("]", "").trim().takeIf { it.isNotEmpty() }
                                } else null
                                val entity = com.freetime.app.data.local.database.MessageEntity(
                                    messageId = message.messageId,
                                    chatId = recipientId,
                                    senderId = message.senderId,
                                    contentEncrypted = encryptedContent,
                                    timestamp = message.createdAt,
                                    isRead = false,
                                    syncState = "synced",
                                    replyToMessageId = message.replyToMessageId,
                                    replyToUsername = message.replyToUsername,
                                    replyToText = message.replyToText,
                                    mediaType = message.mediaType
                                        ?: incomingMediaName?.let { com.freetime.app.utils.ChatUtils.inferMediaKind(null, it) },
                                    mediaName = incomingMediaName
                                )
                                database.messageDao().insertMessage(entity)
                            }

                            val mediaIdRegex = """^\[Media: ([^|\]]+)(?:\|([^\]]*))?\]""".toRegex()
                            val mediaMatch = mediaIdRegex.find(message.content)
                            val mediaId = mediaMatch?.groupValues?.get(1)
                            val mediaKey = mediaMatch?.groupValues?.get(2)

                            if (mediaId != null && message.senderId != currentUserId) {
                                scope.launch(Dispatchers.IO) {
                                    try {
                                        android.util.Log.d("FREETIME_MEDIA", " Auto-downloading encrypted media: $mediaId (key present: ${!mediaKey.isNullOrEmpty()})")
                                        val token = SharedPreferencesHelper(context).getToken() ?: ""

                                        val mediaData = apiService.downloadMedia(mediaId, "Bearer $token")
                                        if (mediaData != null && !mediaKey.isNullOrEmpty()) {
                                            val fileName = message.content.substringAfter("] ").takeIf { it.isNotEmpty() } ?: "downloaded_media"
                                            val mimeType = context.contentResolver.getType(Uri.parse(mediaId)) ?: "application/octet-stream"

                                            android.util.Log.d("FREETIME_MEDIA", " Media $mediaId downloaded and cached")

                                        }
                                    } catch (e: Exception) {
                                        android.util.Log.e("FREETIME_MEDIA", "Failed to auto-download media: ${e.message}")
                                    }
                                }
                            }

                            messages = listOf(Message(
                                id = message.messageId,
                                senderName = if (message.senderId == currentUserId) currentUsername else incomingIdentity.displayName,
                                content = message.content,
                                timestamp = ChatUtils.formatMessageTime(message.createdAt),
                                isSender = message.senderId == currentUserId,
                                isRead = false,
                                status = "delivered",
                                replyToMessageId = message.replyToMessageId,
                                replyToUsername = message.replyToUsername,
                                replyToText = message.replyToText,
                                senderId = message.senderId,
                                mediaId = mediaId,
                                mediaType = message.mediaType,
                                mediaName = message.mediaName,
                                mediaShareMode = message.mediaShareMode ?: if (mediaKey.isNullOrEmpty()) "public" else "protected",
                                senderTags = if (message.senderId == currentUserId) emptyList() else recipientTags,
                                senderIsAdmin = if (message.senderId == currentUserId) false else recipientIsAdmin,
                                senderIsModerator = if (message.senderId == currentUserId) false else recipientIsModerator,
                                subject = message.subject,
                                isAnnouncement = message.senderId == com.freetime.app.api.ANNOUNCEMENT_USER_ID,
                                senderAvatar = if (message.senderId == currentUserId) null
                                    else incomingIdentity.avatar
                            )) + messages

                            if (messages.size > 500) {
                                messages = messages.take(500)
                            }
                        }
                    }
                }
            }

            override fun onGroupMessage(message: com.freetime.app.services.WebSocketManager.GroupMessageData) {
                android.util.Log.d("FREETIME_CHAT", " WebSocket onGroupMessage called (not used yet)")
            }

            override fun onRoomMessage(message: com.freetime.app.services.WebSocketManager.RoomMessageData) {
                android.util.Log.d("FREETIME_CHAT", " WebSocket onRoomMessage called (not used yet)")
            }

            override fun onMediaDownloadRequested(data: com.freetime.app.services.WebSocketManager.MediaDownloadRequestData) {
                android.util.Log.d("FREETIME_CHAT", " Media download requested: ${data.mediaId} by ${data.requesterName}")
                scope.launch(Dispatchers.Main) {
                    com.freetime.app.utils.DownloadRequestHistory.record(
                        context,
                        com.freetime.app.utils.DownloadRequestHistory.Entry(
                            requestId = data.requestId,
                            mediaId = data.mediaId ?: "",
                            requesterName = data.requesterName,
                            chatId = recipientId,
                            action = "pending",
                            timestamp = System.currentTimeMillis()
                        )
                    )
                    var attached = false
                    messages = messages.map { msg ->
                        val mediaIdRegex = """^\[Media: ([^|\]]+)(?:\|[^\]]*)?\]""".toRegex()
                        val msgMediaId = mediaIdRegex.find(msg.content)?.groupValues?.get(1)

                        if (!data.mediaId.isNullOrEmpty() && (msgMediaId == data.mediaId || msg.mediaId == data.mediaId)) {
                            attached = true
                            if (msg.pendingRequests.none { it.requestId == data.requestId }) {
                                msg.copy(pendingRequests = msg.pendingRequests + data)
                            } else msg
                        } else msg
                    }

                    if (!attached) {
                        val requestIdToResolve = data.requestId
                        val apiServiceLocal = apiService
                        val dataCopy = data
                        scope.launch(Dispatchers.IO) {
                            try {
                                val pending = apiServiceLocal?.getPendingMediaDownloadRequests()
                                val resolved = pending?.getOrNull()?.find { it.requestId == requestIdToResolve }
                                val resolvedMediaId = resolved?.mediaId
                                if (!resolvedMediaId.isNullOrEmpty()) {
                                    scope.launch(Dispatchers.Main) {
                                        com.freetime.app.utils.DownloadRequestHistory.record(
                                            context,
                                            com.freetime.app.utils.DownloadRequestHistory.Entry(
                                                requestId = requestIdToResolve,
                                                mediaId = resolvedMediaId,
                                                requesterName = dataCopy.requesterName,
                                                chatId = recipientId,
                                                action = "pending",
                                                timestamp = System.currentTimeMillis()
                                            )
                                        )
                                        messages = messages.map { msg ->
                                            val mediaIdRegex = """^\[Media: ([^|\]]+)(?:\|[^\]]*)?\]""".toRegex()
                                            val msgMediaId = mediaIdRegex.find(msg.content)?.groupValues?.get(1)
                                            if (msgMediaId == resolvedMediaId || msg.mediaId == resolvedMediaId) {
                                                if (msg.pendingRequests.none { it.requestId == requestIdToResolve }) {
                                                    msg.copy(pendingRequests = msg.pendingRequests + dataCopy.copy(mediaId = resolvedMediaId))
                                                } else msg
                                            } else msg
                                        }
                                    }
                                }
                            } catch (e: Exception) {
                                android.util.Log.w("FREETIME_CHAT", "Failed to resolve pending request via REST: ${e.message}")
                            }
                        }
                    }
                }
            }

            override fun onMediaDownloadApproved(data: com.freetime.app.services.WebSocketManager.MediaDownloadResponseData) {
                android.util.Log.d("FREETIME_CHAT", " Media download approved: ${data.mediaId}, encrypted=${data.encrypted}, key=${!data.encryptionKey.isNullOrEmpty()}")
                scope.launch(Dispatchers.Main) {
                    mediaDownloadRequests = mediaDownloadRequests + (data.mediaId to "approved")

                    messages = messages.map { msg ->
                        val mediaIdRegex = """^\[Media: ([^|\]]+)(?:\|[^\]]*)?\]""".toRegex()
                        val msgMediaId = mediaIdRegex.find(msg.content)?.groupValues?.get(1)

                        if (msgMediaId == data.mediaId || msg.mediaId == data.mediaId) {
                            msg.copy(pendingRequests = msg.pendingRequests.filterNot { it.mediaId == data.mediaId })
                        } else msg
                    }
                }

                    if (data.downloadUrl != null && data.downloadUrl.isNotEmpty()) {
                        android.util.Log.d("FREETIME_CHAT", " Starting auto-download for mediaId: ${data.mediaId}")
                        scope.launch(Dispatchers.IO) {
                            try {
                                val origName = messages.find { msg ->
                                    val regex = """^\[Media: ([^|\]]+)(?:\|[^\]]*)?\]""".toRegex()
                                    val mid = regex.find(msg.content)?.groupValues?.get(1)
                                    mid == data.mediaId || msg.mediaId == data.mediaId
                                }?.mediaName
                                downloadAndSaveMediaFile(data, origName)
                                android.util.Log.d("FREETIME_CHAT", " Media file downloaded and saved to gallery")
                                scope.launch(Dispatchers.Main) {
                                    android.widget.Toast.makeText(context, context.getString(com.freetime.app.R.string.chat_media_downloaded_gallery), android.widget.Toast.LENGTH_SHORT).show()
                                }
                            } catch (e: Exception) {
                                android.util.Log.e("FREETIME_CHAT", " Failed to download media: ${e.message}", e)
                                scope.launch(Dispatchers.Main) {
                                    android.widget.Toast.makeText(context, context.getString(com.freetime.app.R.string.chat_failed_download_with_message, e.message ?: context.getString(com.freetime.app.R.string.chat_connection_error)), android.widget.Toast.LENGTH_SHORT).show()
                                }
                            }
                        }
                    }
            }
            override fun onUserTyping(typingData: com.freetime.app.services.WebSocketManager.TypingData) {
                if (typingData.userId == recipientId) {
                    scope.launch(Dispatchers.Main) {
                        android.util.Log.d("FREETIME_CHAT", " WebSocket: ${typingData.username} is typing")
                        isRecipientTyping = true

                        typingTimeoutJob?.cancel()

                        typingTimeoutJob = scope.launch {
                            delay(3000)
                            isRecipientTyping = false
                            android.util.Log.d("FREETIME_CHAT", " Typing indicator timeout")
                        }
                    }
                }
            }
            override fun onMessageRead(readData: com.freetime.app.services.WebSocketManager.ReadReceiptData) {
                android.util.Log.d("FREETIME_CHAT", " WebSocket onMessageRead: ${readData.messageId}")
                scope.launch(Dispatchers.Main) {
                    messages = messages.map { msg ->
                        if (msg.id == readData.messageId && msg.isSender) {
                            msg.copy(isRead = true, status = "read")
                        } else msg
                    }
                }
                scope.launch(Dispatchers.IO) {
                    val existing = database.messageDao().getMessageById(readData.messageId)
                    if (existing != null && existing.senderId == currentUserId) {
                        database.messageDao().updateMessage(existing.copy(isRead = true))
                    }
                }
            }

            override fun onConversationAllRead(readData: com.freetime.app.services.WebSocketManager.ConversationReadData) {
                if (readData.conversationId.isNotEmpty() && readData.conversationId != recipientId) return
                android.util.Log.d("FREETIME_CHAT", " WebSocket onConversationAllRead: ${readData.conversationId}")
                scope.launch(Dispatchers.Main) {
                    messages = messages.map { msg ->
                        if (msg.isSender) msg.copy(isRead = true, status = "read") else msg
                    }
                }
                scope.launch(Dispatchers.IO) {
                    database.messageDao().getMessagesByChatIdSync(recipientId, Int.MAX_VALUE)
                        .filter { it.senderId == currentUserId && !it.isRead }
                        .forEach { entity ->
                            database.messageDao().updateMessage(entity.copy(isRead = true))
                        }
                }
            }
            override fun onIncomingCall(callData: com.freetime.app.services.WebSocketManager.IncomingCallData) {
                if (com.freetime.app.webrtc.CallSignaling.isBusyForIncoming(callData.callId)) {
                    android.util.Log.d("FREETIME_CALL", "Busy - auto-rejecting incoming call ${callData.callId} from ${callData.callerId}")
                    scope.launch {
                        apiService.rejectCall(callData.callId, "User already in a call")
                        try {
                            com.freetime.app.services.WebSocketManager.getInstance().send(
                                "call:reject",
                                org.json.JSONObject().apply {
                                    put("callId", callData.callId)
                                    put("callerId", callData.callerId)
                                    put("reason", "User already in a call")
                                }
                            )
                        } catch (_: Exception) {}
                    }
                    return
                }
                val localCallActive = callState != null && callState != CallState.ENDED && callState != CallState.FAILED
                if (callData.callerId == recipientId && !localCallActive) {
                    // call targets the chat we are viewing - show the in-chat incoming call UI
                    com.freetime.app.webrtc.CallSignaling.rememberIncoming(
                        callData.callId,
                        callData.callerId,
                        callData.callerUsername,
                        callData.callType,
                        callData.sdpOffer
                    )
                    callId = callData.callId
                    incomingCallType = callData.callType
                    pendingIncomingSdpOffer = callData.sdpOffer
                    isIncomingCall = true
                    callErrorMessage = null
                    if (callState == CallState.ENDED || callState == CallState.FAILED) {
                        callStateManager.clearState()
                    }
                    callStateManager.updateState(CallState.RINGING, callData.callId)
                    callState = CallState.RINGING
                    // Replace the heads-up notification with the in-chat overlay,
                    // but keep ringing on this (receiving) device only.
                    com.freetime.app.notifications.NotificationHelper.cancelCallNotification(context, recipientId)
                    startCallForeground(true)
                    android.util.Log.d("FREETIME_CALL", "Showing incoming call UI for: $recipientName")
                } else if (callData.callerId == recipientId && localCallActive) {
                    com.freetime.app.webrtc.CallSignaling.clearWaitingIncomingCall(callData.callId)
                    scope.launch {
                        try { apiService.rejectCall(callData.callId, "User already in a call") } catch (_: Exception) {}
                    }
                } else {
                    android.util.Log.d("FREETIME_CALL", "Incoming call ${callData.callId} from ${callData.callerId} (not current chat) - deferring to global handler")
                }
            }
            override fun onCallAnswered(callData: com.freetime.app.services.WebSocketManager.CallAnsweredData) {
                val current = callStateManager.getState()
                val activeId = callId
                if (callData.callId.isNotEmpty() && activeId.isNotEmpty() && callData.callId != activeId) {
                    android.util.Log.w("FREETIME_CALL", "Answer for ${callData.callId} does not match active call $activeId - ignoring")
                    return
                }
                if (current == CallState.ENDED || current == CallState.FAILED) {
                    android.util.Log.w("FREETIME_CALL", "Call already finished (state=$current) - ignoring answer")
                    return
                }
                if (current == CallState.ACTIVE && com.freetime.app.webrtc.CallSignaling.isAnswerApplied()) {
                    android.util.Log.d("FREETIME_CALL", "Call already active with answer applied - ignoring duplicate")
                    return
                }
                android.util.Log.d("FREETIME_CALL", "Call answered (state=$current) - applying SDP and going ACTIVE")
                if (callData.callId.isNotEmpty()) callId = callData.callId
                if (callData.answer.isNotEmpty()) {
                    com.freetime.app.webrtc.CallSignaling.applyAnswer(webRtcManager, callData.answer, scope)
                } else {
                    android.util.Log.w("FREETIME_CALL", "callAnswered carried no SDP answer")
                }
                callStateManager.updateState(CallState.ACTIVE, callData.callId)
                callState = CallState.ACTIVE
                callDurationSeconds = 0
                callErrorMessage = null
            }
            override fun onIceCandidate(iceData: com.freetime.app.services.WebSocketManager.IceCandidateData) {
                if (iceData.callId.isNotEmpty() && iceData.callId != callId) return
                scope.launch {
                    try {
                        val obj = JSONObject(iceData.candidate)
                        val candidate = IceCandidate(
                            obj.optString("sdpMid", ""),
                            obj.optInt("sdpMLineIndex", 0),
                            obj.optString("sdp", iceData.candidate)
                        )
                        val manager = webRtcManager
                        if (manager == null) {
                            // The peer connection may not exist yet (ringing);
                            // keep the candidate until ensureWebRtc() runs.
                            com.freetime.app.webrtc.CallSignaling.bufferRemoteCandidate(candidate)
                            android.util.Log.d("FREETIME_CALL", "Buffered remote ICE candidate until peer connection exists")
                        } else {
                            manager.addIceCandidate(candidate)
                            android.util.Log.d("FREETIME_CALL", "Remote ICE candidate queued")
                        }
                    } catch (e: Exception) {
                        android.util.Log.e("FREETIME_CALL", "Failed to add ICE candidate: ${e.message}")
                    }
                }
            }
            override fun onCallRejected(callData: com.freetime.app.services.WebSocketManager.CallRejectedData) {
                com.freetime.app.webrtc.CallSignaling.clearWaitingIncomingCall(callData.callId)
                val matchesCurrent = callData.callId.isNotBlank() && callData.callId == callId
                val matchesPendingOutgoing = callId.isBlank() &&
                    (callState == CallState.INITIATING || callState == CallState.CONNECTING) &&
                    callData.rejectedBy == recipientId
                if (!matchesCurrent && !matchesPendingOutgoing) return
                android.util.Log.d("FREETIME_CALL", "Call rejected for current call - ending (reason=${callData.reason})")
                if (callId.isBlank() && callData.callId.isNotBlank()) callId = callData.callId
                com.freetime.app.notifications.NotificationHelper.cancelCallNotification(context, recipientId, callData.callId)
                if (callErrorMessage == null) {
                    callErrorMessage = if (callData.reason.isNotBlank()) callData.reason else context.getString(com.freetime.app.R.string.chat_call_declined)
                }
                callStateManager.updateState(CallState.ENDED, callData.callId)
                callState = CallState.ENDED
                scope.launch {
                    delay(2000)
                    callStateManager.clearState()
                    isIncomingCall = false
                    isMuted = false
                    isSpeakerOn = false
                }
            }
            override fun onCallEnded(callData: com.freetime.app.services.WebSocketManager.CallEndedData) {
                com.freetime.app.webrtc.CallSignaling.clearWaitingIncomingCall(callData.callId)
                val matchesCurrent = callData.callId.isNotBlank() && callData.callId == callId
                val matchesPendingOutgoing = callId.isBlank() &&
                    (callState == CallState.INITIATING || callState == CallState.CONNECTING) &&
                    callData.endedBy == recipientId
                if (!matchesCurrent && !matchesPendingOutgoing) return
                val duration = callData.duration ?: 0
                android.util.Log.d("FREETIME_CALL", "Call ended for current call (duration=${duration}s)")
                if (callId.isBlank() && callData.callId.isNotBlank()) callId = callData.callId
                com.freetime.app.notifications.NotificationHelper.cancelCallNotification(context, recipientId, callData.callId)
                if (callErrorMessage == null) callErrorMessage = context.getString(com.freetime.app.R.string.chat_call_ended)
                callStateManager.updateState(CallState.ENDED, callData.callId)
                callState = CallState.ENDED
                scope.launch {
                    delay(2000)
                    callStateManager.clearState()
                    callDurationSeconds = 0
                    callId = ""
                    pendingIncomingSdpOffer = ""
                    isIncomingCall = false
                    isMuted = false
                    isSpeakerOn = false
                    if (duration == 0L) {
                        com.freetime.app.notifications.NotificationHelper.showMissedCallNotification(context, recipientName, recipientId)
                    }
                }
            }

            override fun onNotificationReceived(data: com.freetime.app.services.WebSocketManager.InternalNotificationData) {
                android.util.Log.d("FREETIME_CHAT", " Internal notification received while in chat: ${data.title}")

            }

                        override fun onUserStatusChanged(statusData: com.freetime.app.services.WebSocketManager.UserStatusData) {
                android.util.Log.d("FREETIME_CHAT", " WebSocket onUserStatusChanged called (not used yet)")
            }
            override fun onReactionReceived(reactionData: com.freetime.app.services.WebSocketManager.ReactionData) {
                android.util.Log.d("FREETIME_CHAT", " WebSocket onReactionReceived: ${reactionData.emoji} on ${reactionData.messageId}")
                scope.launch(Dispatchers.Main) {
                    messages = messages.map { msg ->
                        if (msg.id == reactionData.messageId) {
                            msg.copy(reactions = (msg.reactions + reactionData.emoji).distinct())
                        } else msg
                    }
                }
                scope.launch(Dispatchers.IO) {
                    val existing = database.messageDao().getMessageById(reactionData.messageId)
                    if (existing != null) {
                        val updatedReactions = (parseReactions(existing.reactions) + reactionData.emoji).distinct()
                        database.messageDao().updateMessage(existing.copy(reactions = com.google.gson.Gson().toJson(updatedReactions)))
                    }
                }
            }
            override fun onReactionRemoved(reactionData: com.freetime.app.services.WebSocketManager.ReactionData) {
                android.util.Log.d("FREETIME_CHAT", " WebSocket onReactionRemoved: ${reactionData.emoji} from ${reactionData.messageId}")
                scope.launch(Dispatchers.Main) {
                    messages = messages.map { msg ->
                        if (msg.id == reactionData.messageId) {
                            msg.copy(reactions = msg.reactions.filter { it != reactionData.emoji })
                        } else msg
                    }
                }
                scope.launch(Dispatchers.IO) {
                    val existing = database.messageDao().getMessageById(reactionData.messageId)
                    if (existing != null) {
                        val updatedReactions = parseReactions(existing.reactions).filter { it != reactionData.emoji }
                        database.messageDao().updateMessage(existing.copy(reactions = com.google.gson.Gson().toJson(updatedReactions)))
                    }
                }
            }
            override fun onMessageDeleted(messageId: String) {
                android.util.Log.d("FREETIME_CHAT", " WebSocket onMessageDeleted: $messageId")
                scope.launch(Dispatchers.Main) {
                    messages = messages.filterNot { it.id == messageId }
                }
                scope.launch(Dispatchers.IO) {
                    database.messageDao().deleteMessageById(messageId)
                }
            }
            override fun onConnectionEstablished() {
                android.util.Log.d("FREETIME_CHAT", " WebSocket onConnectionEstablished called - REAL-TIME READY")
            }
            override fun onConnectionLost() {
                android.util.Log.d("FREETIME_CHAT", " WebSocket onConnectionLost called - REAL-TIME OFFLINE")
            }
            override fun onError(error: String) {
                android.util.Log.e("FREETIME_CHAT", " WebSocket onError: $error")
            }
            override fun onChatHistoryDeleted(data: com.freetime.app.services.WebSocketManager.ChatHistoryDeletedData) {
                val isCurrentConversation = (data.deletedBy == recipientId) ||
                    (data.recipientId == recipientId && data.deletedBy == currentUserId) ||
                    (data.recipientId == currentUserId && data.deletedBy == recipientId)
                if (isCurrentConversation) {
                    scope.launch(Dispatchers.Main) {
                        messages = emptyList()
                        kotlinx.coroutines.withContext(Dispatchers.IO) {
                            try {
                                messageRepository.deleteAllMessagesForChat(recipientId)
                                android.util.Log.d("FREETIME_CHAT", " Local DB cleared for chat with $recipientId")
                            } catch (e: Exception) {
                                android.util.Log.e("FREETIME_CHAT", " Failed to clear local DB: ${e.message}")
                            }
                        }
                        android.util.Log.d("FREETIME_CHAT", " Chat history cleared by ${data.deletedBy}")
                        onNavigateToHome()
                    }
                }
            }
        }
    }

    DisposableEffect(Unit) {
        android.util.Log.d("FREETIME_CHAT", " Registering WebSocket listener for real-time chat")
        val wsManager = com.freetime.app.services.WebSocketManager.getInstance()
        wsManager.addListener(webSocketListener)
        com.freetime.app.notifications.NotificationHelper.currentActiveChatId = recipientId
        com.freetime.app.notifications.NotificationHelper.cancelMessageNotification(context, recipientId)
        com.freetime.app.notifications.InAppNotificationStore.removeByTypeAndSender("message", recipientId)
        android.util.Log.d("FREETIME_CHAT", " WebSocket listener registered + active chat set: $recipientId")
        onDispose {
            android.util.Log.d("FREETIME_CHAT", " Unregistering WebSocket listener")
            wsManager.removeListener(webSocketListener)
            com.freetime.app.notifications.NotificationHelper.currentActiveChatId = null
            android.util.Log.d("FREETIME_CHAT", " WebSocket listener unregistered + active chat cleared")
        }
    }

    // Open every conversation at its latest message. Subsequent updates only
    // follow the bottom when the user is already near it.
    LaunchedEffect(recipientId, isLoadingMessages, messages.size) {
        if (isLoadingMessages || messages.isEmpty()) return@LaunchedEffect
        if (jumpedToLatestForChat != recipientId || listState.firstVisibleItemIndex < 3) {
            try {
                listState.animateScrollToItem(0)
                jumpedToLatestForChat = recipientId
            } catch (e: Exception) {
                android.util.Log.e("FREETIME_CHAT", "Scroll error: ${e.message}")
            }
        }
    }

    LaunchedEffect(isInputFocused) {
        if (isInputFocused && messages.isNotEmpty()) {
            try {
                listState.animateScrollToItem(0)
            } catch (e: Exception) {
                android.util.Log.e("FREETIME_CHAT", "Keyboard scroll error: ${e.message}")
            }
        }
    }

    val mediaPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        if (uri != null) {
            selectedMediaUri = uri
            isProcessingMedia = true
            try {
                context.contentResolver.takePersistableUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (_: Exception) { }
            scope.launch {
                try {
                    val fileName = com.freetime.app.utils.FileUtils.getFileNameFromUri(context, uri) ?: "media_${System.currentTimeMillis()}"
                    val mimeType = context.contentResolver.getType(uri) ?: "application/octet-stream"
                    val fileData = withContext(Dispatchers.IO) {
                        context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                    } ?: byteArrayOf()

                    if (fileData.isEmpty()) {
                        mediaPickerError = context.getString(com.freetime.app.R.string.chat_failed_read_file)
                        android.util.Log.e("FREETIME_MEDIA", "Empty file data for $fileName")
                    } else if (fileData.size > 500 * 1024 * 1024) {
                        mediaPickerError = context.getString(com.freetime.app.R.string.chat_file_exceeds_500mb)
                        isProcessingMedia = false
                        Toast.makeText(context, context.getString(com.freetime.app.R.string.chat_file_too_large_500mb), Toast.LENGTH_SHORT).show()
                        android.util.Log.w("FREETIME_MEDIA", "File rejected: ${fileData.size} bytes > 500MB")
                    } else {
                        try {
                            val uploadResult = apiService.uploadMediaToChat(
                                mediaData = fileData,
                                fileName = fileName,
                                mimeType = mimeType,
                                recipientId = recipientId,
                                token = token,
                                mediaShareMode = pendingMediaShareMode
                            )

                            if (uploadResult != null) {
                                val (serverMediaId, mediaKey) = uploadResult
                                val isPublic = pendingMediaShareMode == "public"
                                val mediaContent = if (isPublic) {
                                    "[Media: $serverMediaId] $fileName"
                                } else {
                                    "[Media: $serverMediaId|${mediaKey ?: ""}] $fileName"
                                }

                                val sendRequest = SendMessageRequest(
                                    recipientId = recipientId,
                                    content = mediaContent
                                )
                                val response = kotlinx.coroutines.withTimeoutOrNull(20_000L) {
                                    apiClient.sendMessage(sendRequest, "Bearer $token")
                                } ?: throw java.io.IOException("Send timed out")
                                if (response.isSuccessful) {
                                    android.util.Log.d("FREETIME_MEDIA", "Media uploaded and sent: $serverMediaId ($fileName, mode=$pendingMediaShareMode)")

                                    messages = listOf(Message(
                                        id = serverMediaId,
                                        senderName = currentUsername,
                                        content = mediaContent,
                                        timestamp = context.getString(com.freetime.app.R.string.chat_now),
                                        isSender = true,
                                        status = "sent",
                                        mediaId = serverMediaId,
                                        mediaType = if (mimeType.startsWith("video/")) "video" else "image",
                                        mediaName = fileName,
                                        senderTags = emptyList(),
                                        senderIsAdmin = false,
                                        senderIsModerator = false,
                                        mediaShareMode = pendingMediaShareMode
                                    )) + messages
                                    scope.launch(Dispatchers.IO) {
                                        try {
                                            val encryptedContent = encryptionManager.encrypt(
                                                mediaContent,
                                                "$recipientId:$currentUserId"
                                            )
                                            val entity = com.freetime.app.data.local.database.MessageEntity(
                                                messageId = serverMediaId,
                                                chatId = recipientId,
                                                senderId = currentUserId,
                                                contentEncrypted = encryptedContent,
                                                timestamp = System.currentTimeMillis(),
                                                isRead = true,
                                                syncState = "synced",
                                                mediaType = if (mimeType.startsWith("video/")) "video" else "image",
                                                mediaName = fileName
                                            )
                                            database.messageDao().insertMessage(entity)
                                        } catch (e: Exception) {
                                            android.util.Log.e("FREETIME_MEDIA", "Failed to persist media message: ${e.message}")
                                        }
                                    }
                                    mediaPickerError = ""
                                } else {
                                    mediaPickerError = context.getString(com.freetime.app.R.string.chat_failed_send_media)
                                    android.util.Log.e("FREETIME_MEDIA", "API send error: ${response.code()}")
                                }
                            } else {
                                mediaPickerError = context.getString(com.freetime.app.R.string.chat_failed_upload_media_server)
                            }
                        } catch (e: Exception) {
                            mediaPickerError = context.getString(com.freetime.app.R.string.chat_media_upload_error, e.message)
                            android.util.Log.e("FREETIME_MEDIA", "Media upload exception", e)
                        }
                    }
                } catch (e: Exception) {
                    mediaPickerError = context.getString(com.freetime.app.R.string.chat_error_with_message, e.message)
                    android.util.Log.e("FREETIME_MEDIA", "Media picker error: ${e.message}", e)
                } finally {
                    isProcessingMedia = false
                    selectedMediaUri = null
                }
            }
        }
    }

    android.util.Log.d("FREETIME_CHAT", "ModernChatScreen: Opened chat with $recipientId, name=$chatName")

    LaunchedEffect(recipientId) {
        // Paint the last-known identity first. The resolver reads prefs, the
        // legacy friends cache and local Room rows; none of it needs a server.
        val cachedIdentity = ContactIdentityResolver.resolve(context, recipientId, chatName)
        recipientName = cachedIdentity.displayName
        recipientUsername = cachedIdentity.username
        recipientAvatar = cachedIdentity.avatar
        recipientIsMuted = prefs.isUserMuted(recipientId)
        currentChatBgPath = prefs.getChatBackgroundForUser(recipientId)

        try {
            ContactProfileCache.get(context, recipientId)?.let { cached ->
                recipientBio = cached.bio
                recipientPronouns = cached.pronouns
                recipientBanner = cached.banner
                recipientRole = cached.role
                recipientTags = try {
                    com.google.gson.Gson().fromJson(
                        cached.tags,
                        Array<String>::class.java
                    )?.toList() ?: emptyList()
                } catch (_: Exception) {
                    emptyList()
                }
                val cachedName = cached.displayName.ifBlank { cached.username }
                    .takeIf { it.isNotBlank() && it != recipientId }
                if (cachedName != null) recipientName = cachedName
                val cachedUsername = cached.username.takeIf { it.isNotBlank() && it != recipientId }
                if (cachedUsername != null) recipientUsername = cachedUsername
                val cachedAvatar = cached.avatar?.takeIf { it.isNotBlank() }
                if (cachedAvatar != null) recipientAvatar = cachedAvatar
                recipientIsAdmin = cached.role.equals("ADMIN", ignoreCase = true)
                recipientIsModerator = cached.role.equals("MODERATOR", ignoreCase = true)
                recipientExists = true
            }
        } catch (e: Exception) {
            android.util.Log.w("FREETIME_CHAT", "Could not load cached recipient: ${e.message}")
        }

        try {
            val response = apiService.getPublicUserProfile(recipientId)
            response.onSuccess { user ->
                val displayName = user.displayName.takeIf { it.isNotEmpty() && it != "null" }
                val username = user.username.takeIf { it.isNotEmpty() && it != "null" }
                // A successful lookup also feeds the offline identity cache.
                prefs.saveContactProfile(
                    userId = recipientId,
                    username = username,
                    displayName = displayName,
                    avatar = user.avatar,
                    bio = user.bio,
                    banner = user.banner,
                    role = user.role,
                    tags = user.tags
                )
                val loadedName = displayName ?: username ?: cachedIdentity.displayName

                recipientName = loadedName
                recipientUsername = username ?: recipientUsername
                recipientBio = user.bio.ifBlank { recipientBio }
                recipientPronouns = user.pronouns.ifBlank { recipientPronouns }
                recipientBanner = user.banner ?: recipientBanner
                recipientTags = user.tags.ifEmpty { recipientTags }
                recipientRole = user.role?.takeIf { it.isNotBlank() } ?: recipientRole
                recipientIsAdmin = user.role.equals("ADMIN", ignoreCase = true)
                recipientIsModerator = user.role.equals("MODERATOR", ignoreCase = true)
                recipientAvatar = user.avatar ?: recipientAvatar
                recipientIsOnline = false
                recipientIsMuted = prefs.isUserMuted(recipientId)
                currentChatBgPath = prefs.getChatBackgroundForUser(recipientId)
                recipientExists = true

                android.util.Log.d("FREETIME_CHAT", " Recipient profile loaded - Name: $loadedName, Tags: $recipientTags, Role: ${user.role}")
            }.onFailure { error ->
                // A transient profile lookup failure must not lock the chat or
                // discard the cached identity we just painted.
                val identity = ContactIdentityResolver.resolve(context, recipientId, chatName)
                recipientName = identity.displayName
                recipientUsername = identity.username
                recipientAvatar = identity.avatar
                val msg = error.message ?: ""
                val definitiveMissing = msg.contains("404") || msg.contains("not found", ignoreCase = true)
                recipientExists = !(definitiveMissing && ContactProfileCache.get(context, recipientId) == null)
                android.util.Log.e("FREETIME_CHAT", " Failed to load recipient: ${error.message}")
            }
        } catch (e: Exception) {
            android.util.Log.e("FREETIME_CHAT", " Exception loading recipient: ${e.message}", e)
        }
    }

    LaunchedEffect(recipientId) {
        while (true) {
            delay(10000)
            try {
                val statusResult = apiService.getUserStatus(recipientId)
                statusResult.onSuccess { statusMap ->
                    val isOnline = (statusMap["isOnline"] as? Boolean) ?: false
                    val lastSeen = statusMap["lastSeen"] as? String
                    if (recipientIsOnline != isOnline) {
                        recipientIsOnline = isOnline
                        android.util.Log.d("FREETIME_CHAT", "Status updated: $recipientName is now ${if (isOnline) "online" else "offline"}")
                    }
                    if (lastSeen != null) {
                        recipientLastSeen = lastSeen
                    }
                }.onFailure { error ->
                    android.util.Log.e("FREETIME_CHAT", "Failed to poll status: ${error.message}")
                }
            } catch (e: Exception) {
                android.util.Log.e("FREETIME_CHAT", "Exception polling status: ${e.message}")
            }
        }
    }

    LaunchedEffect(recipientId) {
        try {
            var waited = 0
            while (messages.isEmpty() && waited < 5000) {
                delay(200)
                waited += 200
            }

            val apiServiceLocal = apiService
            withContext(Dispatchers.IO) {
                apiServiceLocal.getPendingMediaDownloadRequests()
            }.onSuccess { requests ->
                if (requests.isNotEmpty()) {
                    android.util.Log.d("FREETIME_CHAT", " Found ${requests.size} pending media requests from API")
                    messages = messages.map { msg ->
                        val mediaIdRegex = """^\[Media: ([^|\]]+)(?:\|[^\]]*)?\]""".toRegex()
                        val msgMediaId = mediaIdRegex.find(msg.content)?.groupValues?.get(1)

                        if (msgMediaId != null) {
                            val msgRequests = requests.filter { it.mediaId == msgMediaId }
                            if (msgRequests.isNotEmpty()) {
                                val mappedRequests = msgRequests.map { req ->
                                    com.freetime.app.services.WebSocketManager.MediaDownloadRequestData(
                                        requestId = req.requestId,
                                        mediaId = req.mediaId ?: "",
                                        requesterId = req.requesterId ?: "",
                                        requesterName = req.requesterName ?: context.getString(com.freetime.app.R.string.chat_user_fallback)
                                    )
                                }
                                msg.copy(pendingRequests = mappedRequests)
                            } else msg
                        } else msg
                    }
                }
            }.onFailure { error ->
                android.util.Log.e("FREETIME_CHAT", "Failed to sync pending requests: ${error.message}")
            }
        } catch (e: Exception) {
            android.util.Log.e("FREETIME_CHAT", "Error syncing pending requests: ${e.message}")
        }
    }

    LaunchedEffect(recipientId) {
        isLoadingMessages = true
        jumpedToLatestForChat = null
        messages = emptyList()

        fun mapEntity(
            entity: com.freetime.app.data.local.database.MessageEntity,
            existingReactions: Map<String, List<String>> = emptyMap()
        ): Message {
            val decryptedContent = messageRepository.decryptMessage(entity)
            val peerIdentity = ContactIdentityResolver.resolve(
                context, entity.senderId, recipientName, recipientAvatar
            )
            return Message(
                id = entity.messageId,
                senderName = if (entity.senderId == currentUserId) currentUsername else peerIdentity.displayName,
                content = decryptedContent,
                isSender = entity.senderId == currentUserId,
                timestamp = ChatUtils.formatMessageTime(entity.timestamp),
                isRead = entity.isRead,
                status = when (entity.syncState) {
                    "pending" -> "pending"
                    "failed" -> "failed"
                    else -> "delivered"
                },
                senderId = entity.senderId,
                replyToMessageId = entity.replyToMessageId,
                replyToUsername = entity.replyToUsername,
                replyToText = entity.replyToText,
                mediaId = MEDIA_ID_REGEX.find(decryptedContent)?.groupValues?.get(1),
                mediaType = entity.mediaType,
                mediaName = entity.mediaName,
                mediaShareMode = ChatUtils.inferMediaShareMode(decryptedContent),
                subject = null,
                isAnnouncement = entity.senderId == com.freetime.app.api.ANNOUNCEMENT_USER_ID,
                senderAvatar = if (entity.senderId == currentUserId) null else peerIdentity.avatar,
                reactions = existingReactions[entity.messageId] ?: parseReactions(entity.reactions)
            )
        }

        try {
            val localEntities = messageRepository.getMessagesForChat(recipientId).first()
            val existingReactions = messages.associate { it.id to it.reactions }
            messages = localEntities.map { mapEntity(it, existingReactions) }

            val apiMessages = messageRepository.fetchMessagesFromAPI(recipientId)
            apiMessages.forEach { entity ->
                database.messageDao().insertMessage(entity)
            }

            val reactionByMessage = apiMessages.associate { it.messageId to it.reactions }
            if (reactionByMessage.isNotEmpty()) {
                messages = messages.map { msg ->
                    val stored = reactionByMessage[msg.id] ?: return@map msg
                    val keys = stored
                        .takeIf { it.isNotBlank() && it != "[]" }
                        ?.let {
                            runCatching {
                                com.google.gson.Gson()
                                    .fromJson(it, Array<String>::class.java)
                                    ?.toList()
                            }.getOrNull()
                        }
                    if (!keys.isNullOrEmpty() && keys != msg.reactions) {
                        msg.copy(reactions = keys)
                    } else msg
                }
            }

            // Safety net: if the Flow collector hasn't populated messages yet (e.g. after
            // process death / notification tap on aggressive Android 14), force a DB read.
            if (messages.isEmpty()) {
                val fallbackEntities = messageRepository.getMessagesForChat(recipientId).first()
                if (fallbackEntities.isNotEmpty()) {
                    messages = fallbackEntities.map { mapEntity(it) }
                }
            }
        } catch (e: Exception) {
            android.util.Log.e("FREETIME_CHAT", "Error syncing messages: ${e.message}")
            if (messages.isEmpty()) {
                try {
                    val fallbackEntities = messageRepository.getMessagesForChat(recipientId).first()
                    if (fallbackEntities.isNotEmpty()) {
                        messages = fallbackEntities.map { mapEntity(it) }
                    }
                } catch (_: Exception) {}
            }
        } finally {
            isLoadingMessages = false
        }
    }

    LaunchedEffect(recipientId, recipientName, recipientUsername, recipientAvatar) {
        messageRepository.getMessagesForChat(recipientId).collect { localEntities ->
            val existingReactions = messages.associate { it.id to it.reactions }
            messages = localEntities.map { entity ->
                val decryptedContent = messageRepository.decryptMessage(entity)
                val peerIdentity = ContactIdentityResolver.resolve(
                    context, entity.senderId, recipientName, recipientAvatar
                )
                Message(
                    id = entity.messageId,
                    senderName = if (entity.senderId == currentUserId) currentUsername else peerIdentity.displayName,
                    content = decryptedContent,
                    isSender = entity.senderId == currentUserId,
                    timestamp = ChatUtils.formatMessageTime(entity.timestamp),
                    isRead = entity.isRead,
                    status = when (entity.syncState) {
                        "pending" -> "pending"
                        "failed" -> "failed"
                        else -> "delivered"
                    },
                    senderId = entity.senderId,
                    replyToMessageId = entity.replyToMessageId,
                    replyToUsername = entity.replyToUsername,
                    replyToText = entity.replyToText,
                    mediaId = MEDIA_ID_REGEX.find(decryptedContent)?.groupValues?.get(1),
                    mediaType = entity.mediaType,
                    mediaName = entity.mediaName,
                    mediaShareMode = ChatUtils.inferMediaShareMode(decryptedContent),
                    subject = null,
                    isAnnouncement = entity.senderId == com.freetime.app.api.ANNOUNCEMENT_USER_ID,
                    senderAvatar = if (entity.senderId == currentUserId) null else peerIdentity.avatar,
                    reactions = existingReactions[entity.messageId] ?: parseReactions(entity.reactions)
                )
            }
        }
    }


    // fallback polling while the websocket is down
    LaunchedEffect(recipientId, wsConnected) {
        while (true) {
            delay(5000)

            if (wsConnected) {
                continue
            }

            try {
                val response = apiClient.getMessages(recipientId, "Bearer $token")
                if (response.isSuccessful) {
                    response.body()?.let { body ->
                        val newMessages = body.mapNotNull { msgResponse ->
                            try {
                                val msgId = msgResponse.id?.takeIf { it.isNotEmpty() } ?: msgResponse._id?.takeIf { it.isNotEmpty() } ?: java.util.UUID.randomUUID().toString()

                                if (msgResponse.senderId != currentUserId) {
                                    android.util.Log.d("FREETIME_CHAT", " Poll: senderDisplayName='${msgResponse.senderDisplayName}' senderName='${msgResponse.senderName}'")
                                    ContactIdentityResolver.cacheFromMessage(
                                        context = context,
                                        senderId = msgResponse.senderId,
                                        username = msgResponse.senderUsername ?: msgResponse.senderName,
                                        displayName = msgResponse.senderDisplayName ?: msgResponse.senderName,
                                        avatar = msgResponse.senderAvatar,
                                        role = msgResponse.senderRole,
                                        tags = msgResponse.senderTags
                                    )
                                }
                                val pollIdentity = ContactIdentityResolver.resolve(
                                    context,
                                    msgResponse.senderId,
                                    msgResponse.senderDisplayName ?: msgResponse.senderName ?: recipientName,
                                    msgResponse.senderAvatar
                                )

                                val senderDisplayName = if (msgResponse.senderId == currentUserId) {
                                    currentUsername
                                } else {
                                    pollIdentity.displayName
                                }

                                Message(
                                    id = msgId,
                                    senderName = senderDisplayName,
                                    content = msgResponse.content ?: "",
                                    timestamp = ChatUtils.formatMessageTime(msgResponse.timestamp),
                                    isSender = msgResponse.senderId == currentUserId,
                                    isRead = msgResponse.read,
                                    status = "delivered",
                                    replyToMessageId = msgResponse.replyToMessageId,
                                    replyToUsername = msgResponse.replyToUsername,
                                    replyToText = msgResponse.replyToText,
                                    mediaType = msgResponse.mediaType,
                                    mediaName = msgResponse.mediaName,
                                    mediaShareMode = msgResponse.mediaShareMode,
                                    senderTags = if (msgResponse.senderId == currentUserId) emptyList() else (msgResponse.senderTags.takeIf { it.isNotEmpty() } ?: recipientTags),
                                    senderIsAdmin = if (msgResponse.senderId == currentUserId) false else (msgResponse.senderIsAdmin || recipientIsAdmin),
                                    senderIsModerator = if (msgResponse.senderId == currentUserId) false else (msgResponse.senderIsModerator || recipientIsModerator),
                                    subject = msgResponse.subject,
                                    isAnnouncement = msgResponse.isAdminAnnouncement,
                                    senderAvatar = if (msgResponse.senderId == currentUserId) null
                                        else pollIdentity.avatar,
                                    reactions = msgResponse.reactions.keys.toList()
                                )
                            } catch (e: Exception) {
                                android.util.Log.e("FREETIME_CHAT", "Error parsing poll message: ${e.message}")
                                null
                            }
                        }

                        val existingIds = messages.map { it.id }.toSet()
                        val existingContentPairs = messages.map { it.content to it.senderName }.toSet()
                        val onlyNew = newMessages.filter { msg ->
                            msg.id !in existingIds &&
                            (msg.content to msg.senderName) !in existingContentPairs
                        }
                        if (onlyNew.isNotEmpty()) {
                            android.util.Log.d("FREETIME_CHAT", " Poll added ${onlyNew.size} new messages (dedup'd from ${newMessages.size})")
                            messages = onlyNew + messages
                            lastPollTimestamp = System.currentTimeMillis()
                        }

                        val reactionMap = newMessages.associate { it.id to it.reactions }
                        messages = messages.map { msg ->
                            val apiReactions = reactionMap[msg.id]
                            if (apiReactions != null && apiReactions != msg.reactions) {
                                msg.copy(reactions = apiReactions)
                            } else msg
                        }
                    }
                }
            } catch (e: Exception) {
                android.util.Log.w("FREETIME_CHAT", "Fallback poll failed (non-blocking): ${e.message}")
            }
        }
    }


    fun addReaction(messageId: String, emoji: String) {
        scope.launch {
            try {
                messages = messages.map {
                    if (it.id == messageId) {
                        it.copy(reactions = (it.reactions + emoji).distinct())
                    } else it
                }

                withContext(Dispatchers.IO) {
                    try {
                        apiService.addReaction(messageId, emoji)
                    } catch (e: Exception) {
                        android.util.Log.e("FREETIME_CHAT", "REST reaction failed: ${e.message}")
                    }
                }

                val payload = JSONObject().apply {
                    put("messageId", messageId)
                    put("emoji", emoji)
                    put("recipientId", recipientId)
                }
                com.freetime.app.services.WebSocketManager.getInstance().send("message:reaction:add", payload)

            } catch (e: Exception) {
                android.util.Log.e("FREETIME_CHAT", "Error adding reaction: ${e.message}")
            }
        }
    }

    fun removeReaction(messageId: String, emoji: String) {
        scope.launch {
            try {
                messages = messages.map {
                    if (it.id == messageId) {
                        it.copy(reactions = it.reactions.filter { r -> r != emoji })
                    } else it
                }

                withContext(Dispatchers.IO) {
                    try {
                        apiService.removeReaction(messageId, emoji)
                    } catch (e: Exception) {
                        android.util.Log.e("FREETIME_CHAT", "REST reaction removal failed: ${e.message}")
                    }
                }

                val payload = JSONObject().apply {
                    put("messageId", messageId)
                    put("emoji", emoji)
                    put("recipientId", recipientId)
                }
                com.freetime.app.services.WebSocketManager.getInstance().send("message:reaction:remove", payload)

            } catch (e: Exception) {
                android.util.Log.e("FREETIME_CHAT", "Error removing reaction: ${e.message}")
            }
        }
    }

    fun addOrUpdateMessage(newMsg: Message) {
        val index = messages.indexOfFirst { it.id == newMsg.id }
        if (index != -1) {
            val existing = messages[index]
            messages = messages.toMutableList().apply {
                this[index] = newMsg.copy(
                    reactions = if (newMsg.reactions.isEmpty()) existing.reactions else newMsg.reactions,
                    replyToMessageId = newMsg.replyToMessageId?.takeIf { it != "null" } ?: existing.replyToMessageId,
                    replyToUsername = newMsg.replyToUsername?.takeIf { it != "null" } ?: existing.replyToUsername,
                    replyToText = newMsg.replyToText?.takeIf { it != "null" } ?: existing.replyToText
                )
            }
        } else {
            messages = listOf(newMsg) + messages
        }
    }

    fun replyToPrivateMessage(messageId: String) {
        val message = messages.find { it.id == messageId }
        if (message != null) {
            replyingToMessage = message
        }
    }

    /**
     * Store a private message in the local database and try direct delivery.
     * Nothing here requires the master server: if no peer is reachable the
     * message remains queued and is flushed automatically on reconnection.
     */
    suspend fun saveOfflinePrivateMessage(
        localMessageId: String,
        content: String,
        replyTo: Message?,
        sticker: Sticker? = null
    ) {
        val queueId = OfflineMessageQueue.enqueue(
            chatId = recipientId,
            content = content,
            recipientId = recipientId,
            senderId = currentUserId,
            localMessageId = localMessageId,
            messageType = if (sticker != null) "sticker" else "text",
            replyToMessageId = replyTo?.id,
            replyToUsername = replyTo?.senderName,
            replyToText = replyTo?.content,
            stickerId = sticker?.id,
            packId = sticker?.packId,
            stickerEmoji = sticker?.emoji
        )

        val deliveredToPeer = offlineTransport.canDeliverP2P(recipientId) &&
            offlineTransport.deliverOfflineMessage(
                recipientId = recipientId,
                localMessageId = localMessageId,
                content = content,
                senderId = currentUserId,
                replyToMessageId = replyTo?.id,
                replayToUsername = replyTo?.senderName,
                replyToText = replyTo?.content
            )

        if (deliveredToPeer) {
            if (queueId >= 0) OfflineMessageQueue.remove(queueId)
            try {
                val saved = database.messageDao().getMessageById(localMessageId)
                if (saved != null) database.messageDao().updateMessage(saved.copy(syncState = "p2p"))
            } catch (e: Exception) {
                android.util.Log.w("FREETIME_CHAT", "Could not mark P2P message: ${e.message}")
            }
            withContext(Dispatchers.Main) {
                Toast.makeText(context, context.getString(com.freetime.app.R.string.chat_delivered_direct_peer), Toast.LENGTH_SHORT).show()
            }
        } else {
            withContext(Dispatchers.Main) {
                Toast.makeText(
                    context,
                    context.getString(com.freetime.app.R.string.chat_saved_offline_will_send),
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    val sendMessage: () -> Unit = send@{
        val now = System.currentTimeMillis()
        if (now - lastSendTimeMs < SEND_DEBOUNCE_MS) {
            android.util.Log.w("FREETIME_CHAT", "Send throttled - last send was ${now - lastSendTimeMs}ms ago")
            return@send
        }
        lastSendTimeMs = now

        if (messageText.trim().isNotEmpty() && !isSendingMessage) {
            if (!recipientExists) {
                android.util.Log.e("FREETIME_CHAT", "Cannot send message: Recipient does not exist in database")
            } else {
                isSendingMessage = true
                val messageToSend = messageText.trim()
                val replyTo = replyingToMessage
                messageText = ""
                replyingToMessage = null

                if (messages.size > 500) {
                    messages = messages.take(500)
                    android.util.Log.d("FREETIME_CHAT", " Trimmed messages to 500 to prevent memory bloat")
                }

                scope.launch {
                    try {
                        val localMessageId = messageRepository.sendMessage(
                            chatId = recipientId,
                            senderId = currentUserId,
                            content = messageToSend,
                            replyToMessageId = replyTo?.id,
                            replyToUsername = replyTo?.senderName,
                            replyToText = replyTo?.content
                        )

                        val msgForUi = Message(
                            id = localMessageId,
                            senderName = currentUsername,
                            content = messageToSend,
                            isSender = true,
                            timestamp = ChatUtils.formatMessageTime(System.currentTimeMillis()),
                            isRead = true,
                            status = "pending",
                            replyToMessageId = replyTo?.id,
                            replyToUsername = replyTo?.senderName,
                            replyToText = replyTo?.content,
                            senderTags = emptyList(),
                            senderIsAdmin = false,
                            senderIsModerator = false
                        )
                        if (messages.none { it.id == localMessageId }) {
                            messages = listOf(msgForUi) + messages
                        }

                        if (isServerDown || token.isBlank()) {
                            // Private chat is a local database first. Do not
                            // block the composer waiting for a dead server.
                            withContext(kotlinx.coroutines.NonCancellable) {
                                messageRepository.updateSyncState(localMessageId, "pending")
                            }
                            saveOfflinePrivateMessage(localMessageId, messageToSend, replyTo)
                        } else {
                            try {
                                val sendRequest = SendMessageRequest(
                                    recipientId = recipientId,
                                    content = messageToSend,
                                    replyToMessageId = replyTo?.id,
                                    replyToUsername = replyTo?.senderName,
                                    replyToText = replyTo?.content
                                )
                                val response = kotlinx.coroutines.withTimeoutOrNull(20_000L) {
                                    apiClient.sendMessage(sendRequest, "Bearer $token")
                                } ?: throw java.io.IOException("Send timed out")

                                if (response.isSuccessful) {
                                    withContext(kotlinx.coroutines.NonCancellable) {
                                        messageRepository.updateSyncState(localMessageId, "synced")
                                        val serverMsgId = response.body()?.id?.takeIf { it.isNotEmpty() }
                                            ?: response.body()?._id?.takeIf { it.isNotEmpty() }
                                        if (serverMsgId != null && serverMsgId != localMessageId) {
                                            messageRepository.updateMessageId(localMessageId, serverMsgId)
                                        }
                                    }
                                    val serverMsgId = response.body()?.id?.takeIf { it.isNotEmpty() }
                                        ?: response.body()?._id?.takeIf { it.isNotEmpty() }
                                    if (serverMsgId != null && serverMsgId != localMessageId) {
                                        messages = messages.map { if (it.id == localMessageId) it.copy(id = serverMsgId, status = "delivered") else it }
                                    } else {
                                        messages = messages.map { if (it.id == localMessageId) it.copy(status = "delivered") else it }
                                    }
                                } else {
                                    // HTTP failure is still a valid offline send:
                                    // keep the message and queue it for later.
                                    withContext(kotlinx.coroutines.NonCancellable) {
                                        messageRepository.updateSyncState(localMessageId, "pending")
                                    }
                                    saveOfflinePrivateMessage(localMessageId, messageToSend, replyTo)
                                }
                            } catch (e: Exception) {
                                withContext(kotlinx.coroutines.NonCancellable) {
                                    messageRepository.updateSyncState(localMessageId, "pending")
                                }
                                saveOfflinePrivateMessage(localMessageId, messageToSend, replyTo)
                            }
                        }
                    } catch (e: Exception) {
                        android.util.Log.e("FREETIME_CHAT", "Fatal error sending message: ${e.message}")
                        Toast.makeText(context, context.getString(com.freetime.app.R.string.chat_message_failed, e.message), Toast.LENGTH_LONG).show()
                        messageText = messageToSend
                    } finally {
                        isSendingMessage = false
                    }
                }
            }
        } else if (messageText.trim().isEmpty()) {
            android.util.Log.d("FREETIME_CHAT", "Empty message - ignoring send")
        } else if (isSendingMessage) {
            android.util.Log.d("FREETIME_CHAT", "Message already sending - ignoring duplicate send")
        }
    }

    fun sendSticker(sticker: Sticker) {
        if (isSendingMessage || sticker.id.isBlank()) return
        if (!recipientExists) {
            android.util.Log.e("FREETIME_CHAT", "Cannot send sticker: Recipient does not exist in database")
            return
        }
        val content = "[Sticker: ${sticker.id}] ${sticker.emoji}".trim()
        isSendingMessage = true
        scope.launch {
            try {
                val localMessageId = messageRepository.sendMessage(
                    chatId = recipientId,
                    senderId = currentUserId,
                    content = content
                )
                val msgForUi = Message(
                    id = localMessageId,
                    senderName = currentUsername,
                    content = content,
                    isSender = true,
                    timestamp = ChatUtils.formatMessageTime(System.currentTimeMillis()),
                    isRead = true,
                    status = "pending",
                    senderTags = emptyList(),
                    senderIsAdmin = false,
                    senderIsModerator = false,
                    stickerId = sticker.id,
                    packId = sticker.packId,
                    stickerEmoji = sticker.emoji
                )
                if (messages.none { it.id == localMessageId }) {
                    messages = listOf(msgForUi) + messages
                }

                if (isServerDown || token.isBlank()) {
                    withContext(kotlinx.coroutines.NonCancellable) {
                        messageRepository.updateSyncState(localMessageId, "pending")
                    }
                    saveOfflinePrivateMessage(localMessageId, content, null, sticker)
                } else {
                    try {
                        val response = apiClient.sendMessage(
                            SendMessageRequest(
                                recipientId = recipientId,
                                content = content,
                                stickerId = sticker.id,
                                packId = sticker.packId,
                                stickerEmoji = sticker.emoji
                            ),
                            "Bearer $token"
                        )
                        if (response.isSuccessful) {
                            withContext(kotlinx.coroutines.NonCancellable) {
                                messageRepository.updateSyncState(localMessageId, "synced")
                                val serverMsgId = response.body()?.id?.takeIf { it.isNotEmpty() }
                                    ?: response.body()?._id?.takeIf { it.isNotEmpty() }
                                if (serverMsgId != null && serverMsgId != localMessageId) {
                                    messageRepository.updateMessageId(localMessageId, serverMsgId)
                                }
                            }
                            val serverMsgId = response.body()?.id?.takeIf { it.isNotEmpty() }
                                ?: response.body()?._id?.takeIf { it.isNotEmpty() }
                            messages = messages.map { msg ->
                                if (msg.id == localMessageId) {
                                    msg.copy(
                                        id = serverMsgId?.takeIf { it != localMessageId } ?: localMessageId,
                                        status = "delivered"
                                    )
                                } else msg
                            }
                        } else {
                            withContext(kotlinx.coroutines.NonCancellable) {
                                messageRepository.updateSyncState(localMessageId, "pending")
                            }
                            saveOfflinePrivateMessage(localMessageId, content, null, sticker)
                        }
                    } catch (e: Exception) {
                        withContext(kotlinx.coroutines.NonCancellable) {
                            messageRepository.updateSyncState(localMessageId, "pending")
                        }
                        saveOfflinePrivateMessage(localMessageId, content, null, sticker)
                    }
                }
            } catch (e: Exception) {
                android.util.Log.e("FREETIME_CHAT", "Fatal error sending sticker: ${e.message}")
                Toast.makeText(context, context.getString(com.freetime.app.R.string.chat_sticker_failed, e.message), Toast.LENGTH_LONG).show()
            } finally {
                isSendingMessage = false
            }
        }
    }

    val checkMediaStatus = { mediaId: String ->
        scope.launch {
            try {
                val result = apiService.getPendingMediaDownloadRequests()
                result.onSuccess { requests ->
                    val request = requests.find { it.mediaId == mediaId }
                    if (request != null) {
                        mediaDownloadRequests = mediaDownloadRequests + (mediaId to "pending")
                    }
                }
            } catch (e: Exception) {
                android.util.Log.e("FREETIME_CHAT", "Error checking media status: ${e.message}")
            }
        }
    }

    val sendTypingIndicator: () -> Unit = {
        val now = System.currentTimeMillis()
        if (now - lastTypingIndicatorSentMs >= TYPING_INDICATOR_DEBOUNCE_MS && recipientExists) {
            lastTypingIndicatorSentMs = now
            scope.launch(Dispatchers.IO) {
                try {
                    apiService.sendTypingIndicator(recipientId)
                    android.util.Log.d("FREETIME_CHAT", " Typing indicator sent to $recipientId")
                } catch (e: Exception) {
                    android.util.Log.v("FREETIME_CHAT", "Typing indicator send failed (non-critical): ${e.message}")
                }
            }
        }
    }

    LaunchedEffect(visibleImageMediaIds) {
        if (visibleImageMediaIds.isNotEmpty()) {
            delay(3000)
            visibleImageMediaIds = setOf()
            android.util.Log.d("FREETIME_MEDIA", "Auto-hid image previews after 3 seconds")
        }
    }


    val chatBgPath = remember(recipientId) { prefs.getChatBackgroundForUser(recipientId) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                brush = Brush.verticalGradient(
                    colors = listOf(
                        CyberpunkTheme.Black,
                        Color(0xFF0A0E27)
                    )
                )
            )
    ) {
        if (chatBgPath != null) {
            val bgFile = java.io.File(chatBgPath)
            if (bgFile.exists()) {
                AsyncImage(
                    model = bgFile,
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop,
                    alpha = 0.3f
                )
            }
        }
        Column(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.systemBars)
                // While a picker is open the keyboard is hidden and the sheet
                // overlays the chat; resizing for the IME would push the
                // conversation out of view (the WhatsApp-style regression).
                .then(if (pickerVisible) Modifier else Modifier.imePadding())
        ) {
            if (isAnnouncementChat) {
                AnnouncementChatHeader(
                    onNavigateBack = onNavigateBack
                )
            } else {
                ChatScreenHeader(
                    chatName = recipientName,
                    isOnline = recipientIsOnline,
                    lastSeen = recipientLastSeen,
                    onNavigateBack = onNavigateBack,
                    onCallClick = { startOutgoingCall("voice") },
                    onVideoClick = { startOutgoingCall("video") },
                    onMoreClick = { showMenu = true },
                    onViewProfile = onViewProfile,
                    recipientId = recipientId,
                    avatarUrl = recipientAvatar,
                    nameColor = ChatUtils.getUsernameColor(recipientTags, recipientIsAdmin, recipientIsModerator, recipientRole),
                    callState = callState
                )
            }

            val isServerDown by ServerStatusManager.isServerDown.collectAsState()
            if (isServerDown) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    color = Color(0xFF3D2B00).copy(alpha = 0.8f)
                ) {
                    Text(
                        text = stringResource(com.freetime.app.R.string.chat_offline_messages_queued),
                        color = Color(0xFFFFAA00),
                        fontSize = 10.sp,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                        textAlign = TextAlign.Center
                    )
                }
            }

            DropdownMenu(
                expanded = showMenu,
                onDismissRequest = { showMenu = false },
                modifier = Modifier
                    .background(
                        color = Color(0xFF1A1A2E),
                        shape = RoundedCornerShape(12.dp)
                    )
                    .border(
                        width = 1.5.dp,
                        color = CyberpunkTheme.CyberCyan.copy(alpha = 0.3f),
                        shape = RoundedCornerShape(12.dp)
                    )
            ) {
                DropdownMenuItem(
                    text = {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(
                                if (recipientIsMuted) Icons.Default.VolumeUp else Icons.Default.VolumeOff,
                                contentDescription = null,
                                tint = if (recipientIsMuted) Color(0xFF00FF88) else Color(0xFFFF6B6B),
                                modifier = Modifier.size(20.dp)
                            )
                            Text(
                                if (recipientIsMuted) stringResource(com.freetime.app.R.string.chat_unmute_user) else stringResource(com.freetime.app.R.string.chat_mute_user),
                                color = Color.White,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    },
                    onClick = {
                        showMenu = false
                        recipientIsMuted = !recipientIsMuted
                        if (recipientIsMuted) prefs.muteUser(recipientId)
                        else prefs.unmuteUser(recipientId)
                    }
                )
                HorizontalDivider(color = CyberpunkTheme.CyberCyan.copy(alpha = 0.2f), thickness = 1.dp)
                DropdownMenuItem(
                    text = {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.Default.Wallpaper, contentDescription = null, tint = CyberpunkTheme.CyberCyan, modifier = Modifier.size(20.dp))
                            Text(stringResource(com.freetime.app.R.string.chat_set_chat_background), color = Color.White, fontWeight = FontWeight.Medium)
                        }
                    },
                    onClick = {
                        showMenu = false
                        chatBgPickerLauncher.launch("image/*")
                    }
                )
                if (currentChatBgPath != null) {
                    HorizontalDivider(color = CyberpunkTheme.CyberCyan.copy(alpha = 0.2f), thickness = 1.dp)
                    DropdownMenuItem(
                        text = {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Icon(Icons.Default.Delete, contentDescription = null, tint = Color(0xFFFF6B6B), modifier = Modifier.size(20.dp))
                                Text(stringResource(com.freetime.app.R.string.chat_remove_chat_background), color = Color.White, fontWeight = FontWeight.Medium)
                            }
                        },
                        onClick = {
                            showMenu = false
                            try { java.io.File(currentChatBgPath!!).delete() } catch (_: Exception) {}
                            prefs.clearChatBackgroundForUser(recipientId)
                            currentChatBgPath = null
                        }
                    )
                }
                HorizontalDivider(color = CyberpunkTheme.CyberCyan.copy(alpha = 0.2f), thickness = 1.dp)
                DropdownMenuItem(
                    text = {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.Default.PersonRemove, contentDescription = null, tint = Color(0xFFFFB800), modifier = Modifier.size(20.dp))
                            Text(stringResource(com.freetime.app.R.string.chat_remove_user), color = Color.White, fontWeight = FontWeight.Medium)
                        }
                    },
                    onClick = {
                        showMenu = false
                        removeDialog = true
                    }
                )
                HorizontalDivider(color = CyberpunkTheme.CyberCyan.copy(alpha = 0.2f), thickness = 1.dp)
                DropdownMenuItem(
                    text = {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.Default.Flag, contentDescription = null, tint = Color(0xFFFF00FF), modifier = Modifier.size(20.dp))
                            Text(stringResource(com.freetime.app.R.string.chat_report_user), color = Color.White, fontWeight = FontWeight.Medium)
                        }
                    },
                    onClick = {
                        showMenu = false
                        reportDialog = true
                    }
                )
                HorizontalDivider(color = CyberpunkTheme.CyberCyan.copy(alpha = 0.2f), thickness = 1.dp)
                DropdownMenuItem(
                    text = {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.Default.Delete, contentDescription = null, tint = Color(0xFF00D4FF), modifier = Modifier.size(20.dp))
                            Text(stringResource(com.freetime.app.R.string.chat_delete_history), color = Color.White, fontWeight = FontWeight.Medium)
                        }
                    },
                    onClick = {
                        showMenu = false
                        showDeleteHistoryDialog = true
                    }
                )
            }

            PrivateChatDialogs(
                recipientId = recipientId,
                recipientName = recipientName,
                scope = scope,
                context = context,
                removeDialog = removeDialog,
                onDismissRemove = { removeDialog = false },
                onFriendRemoved = {
                    if (onNavigateToHome != null) onNavigateToHome() else onNavigateBack()
                },
                reportDialog = reportDialog,
                onDismissReport = { reportDialog = false },
                showDeleteHistoryDialog = showDeleteHistoryDialog,
                deleteHistoryStatus = deleteHistoryStatus,
                onDeleteHistoryStatusChange = { deleteHistoryStatus = it },
                onDismissDeleteHistory = { showDeleteHistoryDialog = false },
                onHistoryDeleted = {
                    showDeleteHistoryDialog = false
                    deleteHistoryStatus = ""
                    messages = emptyList()
                    onNavigateToHome()
                }
            )

            if (!recipientExists) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color(0xFFD32F2F))
                        .padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        Icons.Default.Warning,
                        stringResource(com.freetime.app.R.string.chat_warning),
                        modifier = Modifier.size(20.dp),
                        tint = Color.White
                    )
                    Text(
                        stringResource(com.freetime.app.R.string.chat_user_not_found_db),
                        color = Color.White,
                        fontSize = 12.sp,
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            if (showSearchResults || searchQuery.isNotEmpty()) {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(8.dp),
                    shape = RoundedCornerShape(8.dp),
                    color = Color(0xFFF5F5F5),
                    shadowElevation = 2.dp
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            Icons.Default.Search,
                            stringResource(com.freetime.app.R.string.chat_search),
                            modifier = Modifier.size(20.dp),
                            tint = Color.Gray
                        )

                        TextField(
                            value = searchQuery,
                            onValueChange = { searchQuery = it },
                            placeholder = { Text(stringResource(com.freetime.app.R.string.chat_search_messages_placeholder), fontSize = 13.sp) },
                            modifier = Modifier
                                .weight(1f)
                                .height(40.dp),
                            singleLine = true,
                            colors = TextFieldDefaults.colors(
                                focusedContainerColor = Color.Transparent,
                                unfocusedContainerColor = Color.Transparent,
                                focusedIndicatorColor = Color.Transparent,
                                unfocusedIndicatorColor = Color.Transparent
                            ),
                            textStyle = TextStyle(fontSize = 14.sp)
                        )

                        if (searchQuery.isNotEmpty()) {
                            IconButton(
                                onClick = {
                                    searchQuery = ""
                                    showSearchResults = false
                                    searchResults = emptyList()
                                },
                                modifier = Modifier.size(24.dp)
                            ) {
                                Icon(
                                    Icons.Default.Close,
                                    stringResource(com.freetime.app.R.string.chat_clear_search),
                                    modifier = Modifier.size(18.dp),
                                    tint = Color.Gray
                                )
                            }
                        }

                        if (isSearching) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(20.dp),
                                strokeWidth = 2.dp,
                                color = Color.Blue
                            )
                        } else if (showSearchResults && searchResults.isNotEmpty()) {
                            Text(
                                "${searchResults.size}",
                                fontSize = 12.sp,
                                color = Color.Gray
                            )
                        }
                    }
                }
            }

            AnimatedVisibility(
                visible = isRecipientTyping,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut()
            ) {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp),
                    color = Color(0xFFF0F0F0),
                    shape = RoundedCornerShape(8.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            Icons.Default.Edit,
                            stringResource(com.freetime.app.R.string.chat_typing_label),
                            modifier = Modifier.size(16.dp),
                            tint = Color.Gray
                        )
                        Text(
                            stringResource(com.freetime.app.R.string.chat_user_is_typing, recipientName),
                            fontSize = 13.sp,
                            color = Color.Gray,
                            fontStyle = FontStyle.Italic
                        )
                        TelegramTypingIndicator(
                            color = Color.Gray,
                            size = 5.dp,
                            spacing = 2.dp
                        )
                    }
                }
            }

            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
            ) {
                val messagesToDisplay = if (showSearchResults && searchResults.isNotEmpty()) {
                    searchResults
                } else if (showSearchResults && searchQuery.isNotEmpty()) {
                    emptyList()
                } else if (isAnnouncementChat && messages.isNotEmpty()) {
                    val now = announcementNow.value
                    val threeMinAgo = now - 3 * 60 * 1000L
                    val activeAnnouncements = messages.filter { msg ->
                        val delivered = announcementDeliveredAt.value[msg.id] ?: 0L
                        delivered >= threeMinAgo
                    }
                    if (activeAnnouncements.isNotEmpty()) listOf(activeAnnouncements.first()) else emptyList()
                } else {
                    messages
                }

                LaunchedEffect(targetMediaId, targetMediaScrolled, messagesToDisplay.size) {
                    if (targetMediaId.isBlank() || targetMediaScrolled) return@LaunchedEffect
                    val targetIndex = messagesToDisplay.indexOfFirst { msg ->
                        msg.mediaId == targetMediaId || msg.content.contains("[Media: $targetMediaId")
                    }
                    if (targetIndex >= 0) {
                        listState.animateScrollToItem(targetIndex)
                        targetMediaScrolled = true
                    }
                }

                if (messagesToDisplay.isEmpty() && (messages.isEmpty() || (showSearchResults && searchQuery.isNotEmpty()))) {
                    if (showSearchResults && searchQuery.isNotEmpty()) {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(16.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center
                        ) {
                            Icon(
                                Icons.Default.Search,
                                stringResource(com.freetime.app.R.string.chat_no_results),
                                modifier = Modifier.size(48.dp),
                                tint = Color.Gray
                            )
                            Spacer(modifier = Modifier.height(12.dp))
                            Text(
                                stringResource(com.freetime.app.R.string.chat_no_messages_matching, searchQuery),
                                color = Color.Gray,
                                textAlign = TextAlign.Center,
                                fontSize = 14.sp
                            )
                        }
                    } else {
                        EmptyChatMessage(mascotVisible = showMascotTip)
                    }
                } else {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                        contentPadding = PaddingValues(vertical = 16.dp),
                        reverseLayout = true
                    ) {
                        itemsIndexed(
                            items = messagesToDisplay,
                            key = { _, message -> message.id }
                        ) { index, message ->
                            val isSelected = selectedMessages.contains(message.id)

                            val isMsgMediaMessage = MEDIA_ID_REGEX.find(message.content) != null

                            TelegramMessageEntrance(
                                messageId = message.id,
                                index = index,
                                staggerDelayMs = 30
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .combinedClickable(
                                        onClick = {
                                            if (isMultiSelectMode) {
                                                selectedMessages = if (isSelected) {
                                                    selectedMessages - message.id
                                                } else {
                                                    selectedMessages + message.id
                                                }
                                                if (selectedMessages.isEmpty()) isMultiSelectMode = false
                                            }
                                        },
                                        onLongClick = {
                                            if (isMultiSelectMode) {
                                                selectedMessages = if (isSelected) {
                                                    selectedMessages - message.id
                                                } else {
                                                    selectedMessages + message.id
                                                }
                                                if (selectedMessages.isEmpty()) isMultiSelectMode = false
                                            } else if (isMsgMediaMessage && !message.isSender && message.mediaShareMode == "protected") {
                                                val mediaId = MEDIA_ID_REGEX.find(message.content)?.groupValues?.get(1)
                                                if (mediaId != null) {
                                                    sendMediaDownloadRequests(listOf(mediaId))
                                                }
                                            } else {
                                                selectedMessageId = message.id
                                                selectedMessageText = message.content
                                                selectedMessageIsOwn = message.isSender
                                                showMessageContextMenu = true
                                            }
                                        }
                                    )
                                    .background(
                                        if (isSelected) CyberpunkTheme.PrimaryPurple.copy(alpha = 0.2f)
                                        else Color.Transparent
                                    )
                                ) {
                                    Column(modifier = Modifier.fillMaxWidth()) {
                                        MessageBubble(
                                            message = message,
                                            isLast = index == messagesToDisplay.size - 1,
                                            onLongPress = null,
                                            onReply = { msg ->
                                                replyingToMessage = msg
                                            },
                                            onForward = { msg ->
                                                selectedMessages = setOf(msg.id)
                                                isMultiSelectMode = true
                                                scope.launch {
                                                    val result = apiService.getFriends()
                                                    result.onSuccess { friends ->
                                                        friendsList = friends
                                                        showForwardDialog = true
                                                    }.onFailure {
                                                        Toast.makeText(context, context.getString(com.freetime.app.R.string.chat_failed_load_friends), Toast.LENGTH_SHORT).show()
                                                    }
                                                }
                                            },
                                            onDelete = { msgId ->
                                                deletePrivateMessage(msgId)
                                            },
                                            onReactionAdd = { emoji -> addReaction(message.id, emoji) },
                                            onReactionRemove = { emoji -> removeReaction(message.id, emoji) },
                                            isMultiSelectMode = isMultiSelectMode,
                                            isSelected = isSelected,
                                            onSelectionChange = { id, selected ->
                                                selectedMessages = if (selected) selectedMessages + id else selectedMessages - id
                                                if (selectedMessages.isEmpty()) isMultiSelectMode = false
                                            },
                                            currentUserId = currentUserId,
                                            isOwnSender = message.isSender,
                                            recipientId = recipientId,
                                            recipientName = recipientName,
                                            recipientAvatar = recipientAvatar,
                                            mediaBaseUrl = apiService.getBaseUrl(),
                                            authToken = token,
                                            onDownloadMedia = { mediaId ->
                                                val mediaIds = listOf(mediaId)
                                                sendMediaDownloadRequests(mediaIds)
                                            },
                                            onViewOnceOpen = { mediaId ->
                                                visibleImageMediaIds = visibleImageMediaIds + mediaId
                                            },
                                            onMediaDownloadRequested = { mediaId ->
                                                sendMediaDownloadRequests(listOf(mediaId))
                                            }
                                        )

                                        if (message.isSender && message.pendingRequests.isNotEmpty()) {
                                            Surface(
                                                color = Color.Black.copy(alpha = 0.35f),
                                                shape = RoundedCornerShape(8.dp),
                                                modifier = Modifier
                                                    .padding(top = 6.dp)
                                                    .fillMaxWidth(0.85f)
                                                    .align(Alignment.End)
                                            ) {
                                                Column(modifier = Modifier.padding(8.dp)) {
                                                    Text(
                                                        stringResource(com.freetime.app.R.string.chat_download_requests),
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = CyberpunkTheme.CyberCyan,
                                                        fontWeight = FontWeight.Bold
                                                    )
                                                    message.pendingRequests.forEach { request ->
                                                        Row(
                                                            modifier = Modifier
                                                                .fillMaxWidth()
                                                                .padding(vertical = 4.dp),
                                                            horizontalArrangement = Arrangement.SpaceBetween,
                                                            verticalAlignment = Alignment.CenterVertically
                                                        ) {
                                                            Text(
                                                                request.requesterName,
                                                                style = MaterialTheme.typography.labelSmall,
                                                                color = Color.White,
                                                                modifier = Modifier.weight(1f)
                                                            )
                                                            Row {
                                                                IconButton(
                                                                    onClick = { approveDownloadRequest(request.requestId) },
                                                                    modifier = Modifier.size(28.dp)
                                                                ) {
                                                                    Icon(Icons.Default.Check, contentDescription = stringResource(com.freetime.app.R.string.chat_approve), tint = Color.Green, modifier = Modifier.size(18.dp))
                                                                }
                                                                IconButton(
                                                                    onClick = { denyDownloadRequest(request.requestId) },
                                                                    modifier = Modifier.size(28.dp)
                                                                ) {
                                                                    Icon(Icons.Default.Close, contentDescription = stringResource(com.freetime.app.R.string.chat_deny), tint = Color.Red, modifier = Modifier.size(18.dp))
                                                                }
                                                            }
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }

                                    if (messageToReact?.id == message.id) {
                                        ReactionPicker(
                                            onReactionSelected = { emoji ->
                                                addReaction(message.id, emoji)
                                                messageToReact = null
                                            },
                                            onReplyClick = {
                                                replyingToMessage = message
                                                messageToReact = null
                                            },
                                            onDismiss = { messageToReact = null }
                                        )
                                    }

                                    if (isMultiSelectMode) {
                                        Checkbox(
                                            checked = isSelected,
                                            onCheckedChange = {
                                                selectedMessages = if (it) selectedMessages + message.id else selectedMessages - message.id
                                                if (selectedMessages.isEmpty()) isMultiSelectMode = false
                                            },
                                            modifier = Modifier.align(Alignment.CenterStart),
                                            colors = CheckboxDefaults.colors(checkedColor = CyberpunkTheme.PrimaryPurple)
                                        )
                                    }
                                }
                            }
                        }
                    }

                    if (isMultiSelectMode) {
                        val selectedOwnMessages = messages.filter {
                            it.id in selectedMessages && it.isSender
                        }
                        val allSelectedAreOwn = selectedOwnMessages.size == selectedMessages.size

                        Surface(
                            modifier = Modifier
                                .align(Alignment.TopCenter)
                                .fillMaxWidth(),
                            color = CyberpunkTheme.DarkGray,
                            shadowElevation = 4.dp
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .statusBarsPadding()
                                    .padding(horizontal = 4.dp, vertical = 2.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(2.dp)
                                ) {
                                    IconButton(onClick = {
                                        isMultiSelectMode = false
                                        selectedMessages = emptySet()
                                    }) {
                                        Icon(Icons.Default.Close, stringResource(com.freetime.app.R.string.chat_close), tint = CyberpunkTheme.White, modifier = Modifier.size(22.dp))
                                    }
                                    Text(
                                        "${selectedMessages.size}",
                                        color = CyberpunkTheme.White,
                                        fontWeight = FontWeight.Medium,
                                        fontSize = 16.sp
                                    )
                                }

                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(0.dp)
                                ) {
                                    IconButton(onClick = {
                                        scope.launch {
                                            try {
                                                val result = apiService.getFriends()
                                                result.onSuccess { friends ->
                                                    friendsList = friends
                                                    showForwardDialog = true
                                                }.onFailure {
                                                    Toast.makeText(context, context.getString(com.freetime.app.R.string.chat_failed_load_friends), Toast.LENGTH_SHORT).show()
                                                }
                                            } catch (e: Exception) {
                                                Toast.makeText(context, context.getString(com.freetime.app.R.string.chat_failed_load_friends), Toast.LENGTH_SHORT).show()
                                            }
                                        }
                                    }) {
                                        Icon(Icons.Default.Forward, stringResource(com.freetime.app.R.string.chat_forward), tint = CyberpunkTheme.CyberCyan, modifier = Modifier.size(22.dp))
                                    }

                                    IconButton(onClick = {
                                        val mediaIdRegex = """^\[Media: ([^|\]]+)(?:\|[^\]]*)?\]""".toRegex()
                                        val mediaIds = messages.filter { it.id in selectedMessages }
                                            .mapNotNull { mediaIdRegex.find(it.content)?.groupValues?.get(1) }
                                        if (mediaIds.isNotEmpty()) {
                                            sendMediaDownloadRequests(mediaIds)
                                        } else {
                                            Toast.makeText(context, context.getString(com.freetime.app.R.string.chat_no_media_selected), Toast.LENGTH_SHORT).show()
                                        }
                                    }) {
                                        Icon(Icons.Default.Download, stringResource(com.freetime.app.R.string.chat_download), tint = CyberpunkTheme.CyberCyan, modifier = Modifier.size(22.dp))
                                    }

                                    if (allSelectedAreOwn) {
                                        IconButton(onClick = {
                                            // Each message is removed locally first and queued for
                                            // server replay if the device is offline.
                                            val toDelete = selectedMessages.toList()
                                            toDelete.forEach { deletePrivateMessage(it) }
                                            isMultiSelectMode = false
                                            selectedMessages = emptySet()
                                        }) {
                                            Icon(Icons.Default.Delete, stringResource(com.freetime.app.R.string.chat_delete), tint = Color(0xFFFF6B6B), modifier = Modifier.size(22.dp))
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                if (showMascotTip && messages.size > 2) {
                    androidx.compose.animation.AnimatedVisibility(
                        visible = true,
                        enter = slideInVertically(initialOffsetY = { 100 }) + fadeIn(),
                        exit = slideOutVertically(targetOffsetY = { 100 }) + fadeOut()
                    ) {
                        MascotChatTip(
                            onDismiss = { showMascotTip = false }
                        )
                    }
                }

            }

            if (isAnnouncementChat) {
                ReadOnlyChatBanner()
            } else if (!pickerVisible && callState == null) {
                // Hide the composer while a picker is docked or a call overlay
                // is active so the send button, media/GIF/emoji buttons and
                // text box never ride up into the conversation/call UI. The
                // draft text is kept in state and restored as soon as it closes.
                ChatInputArea(
                    messageText = messageText,
                    onMessageChange = { messageText = it },
                    isTyping = isTyping,
                    replyTo = replyingToMessage,
                    onCancelReply = { replyingToMessage = null },
                    onSendClick = {
                        sendMessage()
                    },
                    onTyping = {
                        sendTypingIndicator()
                    },
                    onAttachClick = {
                        if (isServerDown) {
                            Toast.makeText(context, context.getString(com.freetime.app.R.string.chat_media_unavailable_offline), Toast.LENGTH_SHORT).show()
                        } else if (!isProcessingMedia) {
                            showMediaModeDialog = true
                        }
                    },
                    onGifClick = {
                        if (isServerDown) {
                            Toast.makeText(context, context.getString(com.freetime.app.R.string.chat_gifs_unavailable_offline), Toast.LENGTH_SHORT).show()
                        } else if (!isProcessingMedia) {
                            showGifPicker = true
                        }
                    },
                    onEmojiClick = {
                        pickerTab = 0
                        showEmojiPicker = !showEmojiPicker
                    },
                    onFocusChange = { focused -> isInputFocused = focused },
                    offlineMode = isServerDown,
                    isExpanded = false
                )
            }


        if (showMediaModeDialog) {
            AlertDialog(
                onDismissRequest = { showMediaModeDialog = false },
                title = { Text(stringResource(com.freetime.app.R.string.chat_share_media_as_title)) },
                text = {
                    Text(
                        stringResource(com.freetime.app.R.string.chat_share_media_choose_body)
                    )
                },
                confirmButton = {
                    Button(
                        onClick = {
                            pendingMediaShareMode = "public"
                            showMediaModeDialog = false
                            mediaPickerLauncher.launch("*/*")
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF00AA00))
                    ) {
                        Text(stringResource(com.freetime.app.R.string.chat_public))
                    }
                },
                dismissButton = {
                    Button(
                        onClick = {
                            pendingMediaShareMode = "protected"
                            showMediaModeDialog = false
                            mediaPickerLauncher.launch("*/*")
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFAA8800))
                    ) {
                        Text(stringResource(com.freetime.app.R.string.chat_protected))
                    }
                },
                containerColor = Color(0xFF1A1A2E),
                textContentColor = CyberpunkTheme.LightGray,
                titleContentColor = CyberpunkTheme.PrimaryPurple
            )
        }

        if (showForwardDialog) {
            val selectedMessagesContent = messages
                .filter { it.id in selectedMessages }
                .sortedByDescending { it.timestamp }
            AlertDialog(
                onDismissRequest = { showForwardDialog = false },
                title = {
                    Text(
                        stringResource(com.freetime.app.R.string.chat_forward_count_to, selectedMessagesContent.size),
                        color = CyberpunkTheme.LightGray,
                        fontWeight = FontWeight.Bold
                    )
                },
                text = {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 400.dp)
                            .verticalScroll(rememberScrollState())
                    ) {
                        if (friendsList.isEmpty()) {
                            Text(
                                stringResource(com.freetime.app.R.string.chat_no_friends_found),
                                color = CyberpunkTheme.LightGray.copy(alpha = 0.5f),
                                modifier = Modifier.padding(16.dp)
                            )
                        } else {
                            friendsList.forEach { friend ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            if (isForwarding) return@clickable
                                            isForwarding = true
                                            scope.launch {
                                                val token = prefs.getToken() ?: ""
                                                var successCount = 0
                                                selectedMessagesContent.forEach { msg ->
                                                    try {
                                                        val fwdContent = context.getString(com.freetime.app.R.string.chat_forwarded_from, msg.senderName, msg.content)
                                                        val request = SendMessageRequest(
                                                            recipientId = friend.userId,
                                                            content = fwdContent
                                                        )
                                                        val response = apiClient.sendMessage(request, "Bearer $token")
                                                        if (response.isSuccessful) successCount++
                                                    } catch (_: Exception) {}
                                                }
                                                isForwarding = false
                                                showForwardDialog = false
                                                isMultiSelectMode = false
                                                selectedMessages = emptySet()
                                                val toastMsg = if (successCount > 0)
                                                    context.getString(com.freetime.app.R.string.chat_forwarded_success, successCount, friend.name.ifEmpty { friend.username })
                                                else
                                                    context.getString(com.freetime.app.R.string.chat_failed_forward)
                                                Toast.makeText(context, toastMsg, Toast.LENGTH_SHORT).show()
                                            }
                                        }
                                        .padding(vertical = 12.dp, horizontal = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    AsyncImage(
                                        model = apiService.resolveAvatarUrl(friend.avatar),
                                        contentDescription = null,
                                        modifier = Modifier
                                            .size(40.dp)
                                            .clip(CircleShape),
                                        contentScale = ContentScale.Crop
                                    )
                                    Spacer(modifier = Modifier.width(12.dp))
                                    Column {
                                        Text(
                                            friend.name.ifEmpty { friend.username },
                                            color = CyberpunkTheme.White,
                                            fontWeight = FontWeight.Medium,
                                            fontSize = 15.sp
                                        )
                                        if (friend.name.isNotEmpty() && friend.username.isNotEmpty()) {
                                            Text(
                                                "@${friend.username}",
                                                color = CyberpunkTheme.LightGray.copy(alpha = 0.5f),
                                                fontSize = 12.sp
                                            )
                                        }
                                    }
                                    if (isForwarding) {
                                        Spacer(modifier = Modifier.weight(1f))
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(18.dp),
                                            color = CyberpunkTheme.CyberCyan,
                                            strokeWidth = 2.dp
                                        )
                                    }
                                }
                            }
                        }
                    }
                },
                confirmButton = {},
                dismissButton = {
                    TextButton(onClick = { showForwardDialog = false }) {
                        Text(stringResource(com.freetime.app.R.string.chat_cancel), color = CyberpunkTheme.CyberCyan)
                    }
                },
                containerColor = Color(0xFF1A1A2E),
                textContentColor = CyberpunkTheme.LightGray,
                titleContentColor = CyberpunkTheme.PrimaryPurple
            )
        }

        if (showVideoComingSoon) {
            AlertDialog(
                onDismissRequest = { showVideoComingSoon = false },
                title = {
                    Text(
                        stringResource(com.freetime.app.R.string.chat_video_calls_title),
                        color = CyberpunkTheme.LightGray,
                        fontWeight = FontWeight.Bold
                    )
                },
                text = {
                    Text(
                        stringResource(com.freetime.app.R.string.chat_video_calls_coming_soon),
                        color = CyberpunkTheme.LightGray
                    )
                },
                confirmButton = {
                    TextButton(onClick = { showVideoComingSoon = false }) {
                        Text(stringResource(com.freetime.app.R.string.chat_ok), color = CyberpunkTheme.CyberCyan)
                    }
                },
                containerColor = Color(0xFF1A1A2E),
                textContentColor = CyberpunkTheme.LightGray,
                titleContentColor = CyberpunkTheme.PrimaryPurple
            )
        }

        GifPickerDialog(
            visible = showGifPicker,
            onDismiss = { showGifPicker = false },
            onGifSelected = { gifUrl, _ ->
                showGifPicker = false
                if (ServerStatusManager.isDown()) {
                    Toast.makeText(context, context.getString(com.freetime.app.R.string.chat_gifs_unavailable_offline), Toast.LENGTH_SHORT).show()
                    return@GifPickerDialog
                }
                scope.launch {
                    isProcessingMedia = true
                    try {
                        val gifBytes = withContext(Dispatchers.IO) {
                            val client = OkHttpClient.Builder()
                                .connectTimeout(15, java.util.concurrent.TimeUnit.SECONDS)
                                .readTimeout(30, java.util.concurrent.TimeUnit.SECONDS)
                                .build()
                            val request = Request.Builder().url(gifUrl).build()
                            val response = client.newCall(request).execute()
                            response.body?.bytes() ?: byteArrayOf()
                        }
                        if (gifBytes.isNotEmpty()) {
                            val fileName = "gif_${System.currentTimeMillis()}.gif"
                            val uploadResult = apiService.uploadMediaToChat(
                                mediaData = gifBytes,
                                fileName = fileName,
                                mimeType = "image/gif",
                                recipientId = recipientId,
                                token = token,
                                mediaShareMode = "public"
                            )
                            if (uploadResult != null) {
                                val (serverMediaId, _) = uploadResult
                                val sendRequest = SendMessageRequest(
                                    recipientId = recipientId,
                                    content = "[Media: $serverMediaId] $fileName"
                                )
                                val response = kotlinx.coroutines.withTimeoutOrNull(20_000L) {
                                    apiClient.sendMessage(sendRequest, "Bearer $token")
                                } ?: throw java.io.IOException("Send timed out")
                                if (response.isSuccessful) {
                                    messages = listOf(Message(
                                        id = serverMediaId,
                                        senderName = currentUsername,
                                        content = "[Media: $serverMediaId] $fileName",
                                        timestamp = context.getString(com.freetime.app.R.string.chat_now),
                                        isSender = true,
                                        status = "sent",
                                        mediaId = serverMediaId,
                                        mediaType = "image/gif",
                                        mediaName = fileName,
                                        senderTags = emptyList(),
                                        senderIsAdmin = false,
                                        senderIsModerator = false,
                                        mediaShareMode = "public"
                                    )) + messages
                                    scope.launch(Dispatchers.IO) {
                                        try {
                                            val encryptedContent = encryptionManager.encrypt(
                                                "[Media: $serverMediaId] $fileName",
                                                "$recipientId:$currentUserId"
                                            )
                                            val entity = com.freetime.app.data.local.database.MessageEntity(
                                                messageId = serverMediaId,
                                                chatId = recipientId,
                                                senderId = currentUserId,
                                                contentEncrypted = encryptedContent,
                                                timestamp = System.currentTimeMillis(),
                                                isRead = true,
                                                syncState = "synced",
                                                mediaType = "image/gif",
                                                mediaName = fileName
                                            )
                                            database.messageDao().insertMessage(entity)
                                        } catch (e: Exception) {
                                            android.util.Log.e("FREETIME_MEDIA", "Failed to persist GIF: ${e.message}")
                                        }
                                    }
                                }
                            }
                        }
                    } catch (e: Exception) {
                        android.util.Log.e("FREETIME_MEDIA", "GIF upload error: ${e.message}")
                    } finally {
                        isProcessingMedia = false
                    }
                }
            }
        )

        EmojiStickerPickerSheet(
            visible = showEmojiPicker,
            authToken = token,
            initialTab = pickerTab,
            onDismiss = { showEmojiPicker = false },
            onEmojiSelected = { emoji -> messageText += emoji },
            onBackspace = {
                if (messageText.isNotEmpty()) messageText = messageText.dropLast(1)
            },
            onStickerSelected = { sticker ->
                showEmojiPicker = false
                sendSticker(sticker)
            },
            onOpenGifPicker = {
                showGifPicker = true
                showEmojiPicker = false
            },
            onOpenStickerMaker = { id ->
                showEmojiPicker = false
                onNavigateToStickerMaker(id)
            }
        )

        val contextMessage = messages.find { it.id == selectedMessageId }
        val contextMediaId = contextMessage?.let { msg ->
            val regex = """^\[Media: ([^|\]]+)(?:\|[^\]]*)?\]""".toRegex()
            regex.find(msg.content)?.groupValues?.get(1) ?: msg.mediaId
        }
        val hasPublicMedia = contextMessage?.let { msg ->
            msg.mediaShareMode == "public"
        } ?: false
        if (showMessageContextMenu && selectedMessageId != null) {
            MessageContextMenu(
                messageId = selectedMessageId ?: "",
                messageText = selectedMessageText,
                isOwnMessage = selectedMessageIsOwn,
                showMenu = showMessageContextMenu,
                onDismiss = { showMessageContextMenu = false },
                onCopy = {
                    val clipboard = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                    clipboard.setPrimaryClip(android.content.ClipData.newPlainText("message", selectedMessageText))
                    showMessageContextMenu = false
                },
                onDelete = {
                    selectedMessageId?.let { msgId ->
                        deletePrivateMessage(msgId)
                        showMessageContextMenu = false
                    }
                },
                onReact = { emoji ->
                    selectedMessageId?.let { addReaction(it, emoji) }
                    showMessageContextMenu = false
                },
                onReply = { selectedMessageId?.let { replyToPrivateMessage(it); showMessageContextMenu = false } },
                onEdit = { },
                onSelect = {
                    selectedMessageId?.let { msgId ->
                        isMultiSelectMode = true
                        selectedMessages = setOf(msgId)
                    }
                },
                currentReactions = emptyMap(),
                hasPublicMedia = hasPublicMedia,
                onDownload = {
                    val mediaId = contextMediaId
                    if (mediaId != null && mediaId.isNotEmpty()) {
                        scope.launch {
                            try {
                                val baseUrl = com.freetime.app.BuildConfig.MAIN_SERVER_URL.trimEnd('/')
                                val trustAllCerts = arrayOf<javax.net.ssl.TrustManager>(object : javax.net.ssl.X509TrustManager {
                                    override fun getAcceptedIssuers(): Array<java.security.cert.X509Certificate> = arrayOf()
                                    override fun checkClientTrusted(certs: Array<java.security.cert.X509Certificate>, authType: String) {}
                                    override fun checkServerTrusted(certs: Array<java.security.cert.X509Certificate>, authType: String) {}
                                })
                                val sslContext = javax.net.ssl.SSLContext.getInstance("TLS")
                                sslContext.init(null, trustAllCerts, java.security.SecureRandom())
                                val client = OkHttpClient.Builder()
                                    .connectTimeout(30, java.util.concurrent.TimeUnit.SECONDS)
                                    .readTimeout(60, java.util.concurrent.TimeUnit.SECONDS)
                                    .sslSocketFactory(sslContext.socketFactory, trustAllCerts[0] as javax.net.ssl.X509TrustManager)
                                    .hostnameVerifier { _, _ -> true }
                                    .build()
                                val downloadReq = Request.Builder()
                                    .url("$baseUrl/api/media/$mediaId/download")
                                    .addHeader("Authorization", "Bearer $token")
                                    .get()
                                    .build()
                                val response = client.newCall(downloadReq).execute()
                                if (response.isSuccessful) {
                                    val bytes = response.body?.bytes() ?: return@launch
                                    val fileName = contextMessage?.mediaName ?: "media_$mediaId"
                                    val mimeType = response.body?.contentType()?.toString() ?: "application/octet-stream"
                                    if (android.os.Build.VERSION.SDK_INT >= 29) {
                                        val contentValues = android.content.ContentValues().apply {
                                            put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                                            put(android.provider.MediaStore.MediaColumns.MIME_TYPE, mimeType)
                                            put(android.provider.MediaStore.MediaColumns.RELATIVE_PATH, "${android.os.Environment.DIRECTORY_DOWNLOADS}/FreeTime")
                                        }
                                        val uri = context.contentResolver.insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, contentValues)
                                        if (uri != null) {
                                            context.contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
                                        }
                                    } else {
                                        val dir = java.io.File(android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS), "FreeTime")
                                        if (!dir.exists()) dir.mkdirs()
                                        java.io.File(dir, fileName).writeBytes(bytes)
                                    }
                                    Toast.makeText(context, context.getString(com.freetime.app.R.string.chat_saved_file, fileName), Toast.LENGTH_SHORT).show()
                                }
                            } catch (e: Exception) {
                                Toast.makeText(context, context.getString(com.freetime.app.R.string.chat_download_failed_with_message, e.message), Toast.LENGTH_SHORT).show()
                            }
                            showMessageContextMenu = false
                        }
                    }
                }
            )
        }

        val activeCallState = callState
        if (activeCallState != null) {
            ChatCallOverlay(
                recipientName = recipientName,
                callState = activeCallState,
                callDuration = callDurationSeconds,
                callerAvatar = recipientAvatar,
                isMuted = isMuted,
                isSpeakerOn = isSpeakerOn,
                errorMessage = callErrorMessage,
                onToggleMute = toggleMute,
                onToggleSpeaker = toggleSpeaker,
                onHangup = hangUpCall,
                onAccept = answerCurrentCall,
                onReject = rejectCurrentCall,
                isIncomingCall = isIncomingCall
            )
        }

    }
}
}
}

/**
 * Remove-friend / report-user / delete-history dialogs for a private chat.
 *
 * Kept out of [ModernChatScreen] on purpose: that composable is already huge,
 * and folding these dialog lambdas into it made D8 emit bytecode that the ART
 * verifier rejects (``VerifyError ... copy-cat1 ... ManagedActivityResultLauncher``).
 */
@Composable
private fun PrivateChatDialogs(
    recipientId: String,
    recipientName: String,
    scope: kotlinx.coroutines.CoroutineScope,
    context: Context,
    removeDialog: Boolean,
    onDismissRemove: () -> Unit,
    onFriendRemoved: () -> Unit,
    reportDialog: Boolean,
    onDismissReport: () -> Unit,
    showDeleteHistoryDialog: Boolean,
    deleteHistoryStatus: String,
    onDeleteHistoryStatusChange: (String) -> Unit,
    onDismissDeleteHistory: () -> Unit,
    onHistoryDeleted: () -> Unit,
) {
    // Wipe the conversation on this device straight away, then tell the
    // server. If that call cannot reach the server we queue it and keep the
    // local view cleared - OfflineMessageQueue replays it on reconnect.
    fun clearHistory(scope: kotlinx.coroutines.CoroutineScope, deletionType: String) {
        scope.launch {
            onDeleteHistoryStatusChange(context.getString(com.freetime.app.R.string.chat_deleting))
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                try {
                    val db = com.freetime.app.data.local.database.FreeTimeDatabase.getInstance(context)
                    db.messageDao().deleteAllMessagesForChat(recipientId)
                } catch (_: Exception) {
                }
            }
            val result = FreeTimeApiService(context)
                .deleteChatHistoryWithUser(recipientId, deletionType)
            if (result.isFailure) {
                com.freetime.app.data.local.PendingDeletionStore.enqueue(
                    context, "history", recipientId, deletionType
                )
                Toast.makeText(
                    context,
                    context.getString(com.freetime.app.R.string.chat_history_cleared_locally),
                    Toast.LENGTH_SHORT
                ).show()
            }
            onHistoryDeleted()
        }
    }

    if (removeDialog) {
        AlertDialog(
            onDismissRequest = onDismissRemove,
            title = { Text(stringResource(com.freetime.app.R.string.chat_remove_friend_title)) },
            text = { Text(stringResource(com.freetime.app.R.string.chat_remove_friend_confirm_body)) },
            confirmButton = {
                TextButton(onClick = {
                    onDismissRemove()
                    scope.launch {
                        try {
                            val result = FreeTimeApiService(context).removeFriend(recipientId)
                            result.onSuccess {
                                android.util.Log.d("FREETIME_CHAT", "Friend removed successfully")
                                onFriendRemoved()
                            }.onFailure {
                                android.util.Log.e("FREETIME_CHAT", "Failed to remove friend: ${it.message}")
                            }
                        } catch (e: Exception) {
                            android.util.Log.e("FREETIME_CHAT", "Error removing friend: ${e.message}")
                        }
                    }
                }) { Text(stringResource(com.freetime.app.R.string.chat_remove)) }
            },
            dismissButton = {
                TextButton(onClick = onDismissRemove) { Text(stringResource(com.freetime.app.R.string.chat_cancel)) }
            }
        )
    }
    if (reportDialog) {
        ReportUserDialog(
            userId = recipientId,
            userName = recipientName,
            onDismiss = onDismissReport
        )
    }

    if (showDeleteHistoryDialog) {
        AlertDialog(
            onDismissRequest = {
                if (deleteHistoryStatus.isBlank()) onDismissDeleteHistory()
            },
            title = { Text(stringResource(com.freetime.app.R.string.chat_delete_chat_history_title)) },
            text = {
                if (deleteHistoryStatus.isBlank())
                    Text(
                        stringResource(com.freetime.app.R.string.chat_delete_history_body)
                    )
                else
                    Text(deleteHistoryStatus)
            },
            confirmButton = {
                if (deleteHistoryStatus.isBlank()) {
                    Row {
                        TextButton(onClick = { clearHistory(scope, "one_side") }) { Text(stringResource(com.freetime.app.R.string.chat_for_me)) }
                        TextButton(onClick = { clearHistory(scope, "both") }) { Text(stringResource(com.freetime.app.R.string.chat_for_everyone)) }
                    }
                } else {
                    TextButton(onClick = {
                        onDismissDeleteHistory()
                        onDeleteHistoryStatusChange("")
                    }) { Text(stringResource(com.freetime.app.R.string.chat_ok)) }
                }
            },
            dismissButton = {
                if (deleteHistoryStatus.isBlank())
                    TextButton(onClick = onDismissDeleteHistory) { Text(stringResource(com.freetime.app.R.string.chat_cancel)) }
            }
        )
    }
}

fun parseReactions(json: String): List<String> {
    if (json.isEmpty()) return emptyList()
    return try {
        val arr = org.json.JSONArray(json)
        (0 until arr.length()).map { arr.getString(it) }
    } catch (e: Exception) {
        emptyList()
    }
}
