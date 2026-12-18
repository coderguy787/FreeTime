package com.freetime.app.ui.screens

import android.util.Log
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CallEnd
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Phone
import androidx.compose.material.icons.filled.VolumeUp
import com.freetime.app.ui.components.telegram.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import com.freetime.app.ui.components.telegram.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.res.stringResource
import com.freetime.app.data.repository.CallRepository
import com.freetime.app.ui.composables.CallControlButton
import com.freetime.app.ui.theme.DarkBlack
import com.freetime.app.ui.theme.DarkCard
import com.freetime.app.ui.theme.ErrorRed
import com.freetime.app.ui.theme.PrimaryMagenta
import com.freetime.app.ui.theme.SecondaryMagenta
import com.freetime.app.ui.theme.SuccessGreen
import com.freetime.app.ui.theme.White
import org.json.JSONObject

/**
 * Call log screen. Shows the stored call history (raw record strings from
 * [CallRepository.getCallHistoryFlow]) and offers a way to re-dial any previous
 * contact. When a call is active, a compact [CallActiveView] fills the screen.
 */
@Composable
fun CallScreen(
    callRepository: CallRepository,
    onNavigateBack: () -> Unit
) {
    val callHistory by callRepository.getCallHistoryFlow().collectAsState(initial = emptyList())
    val callFallbackName = stringResource(com.freetime.app.R.string.prof_call)
    var isLoading by remember { mutableStateOf(false) }
    var selectedRecipientId by remember { mutableStateOf<String?>(null) }
    var selectedRecipientName by remember { mutableStateOf<String?>(null) }
    var isCallActive by remember { mutableStateOf(false) }
    var currentCallId by remember { mutableStateOf("") }
    var currentCallType by remember { mutableStateOf("voice") }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var callStartTime by remember { mutableStateOf(0L) }
    var missingCallId by remember { mutableStateOf("") }
    var isSavingMetrics by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(DarkBlack)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onNavigateBack) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = stringResource(com.freetime.app.R.string.prof_back),
                    tint = White
                )
            }
            Text(
                text = stringResource(com.freetime.app.R.string.prof_call_history),
                color = White,
                fontSize = 22.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(start = 8.dp)
            )
        }

        if (isCallActive && !selectedRecipientId.isNullOrEmpty()) {
            CallActiveView(
                recipientName = selectedRecipientName ?: callFallbackName,
                recipientId = selectedRecipientId.orEmpty(),
                callType = currentCallType,
                callDuration = if (callStartTime > 0) ((System.currentTimeMillis() - callStartTime) / 1000).toInt() else 0,
                isMuted = false,
                isSpeakerOn = true,
                isVideoEnabled = currentCallType == "video",
                onMuteToggle = { Log.d("CallScreen", "Mute toggle (unwired)") },
                onSpeakerToggle = { Log.d("CallScreen", "Speaker toggle (unwired)") },
                onVideoToggle = { Log.d("CallScreen", "Video toggle (unwired)") },
                onEndCall = {
                    isCallActive = false
                    callStartTime = 0L
                    Log.d("CallScreen", "Call ended locally (unwired)")
                }
            )
        } else if (isLoading) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = PrimaryMagenta)
            }
        } else if (callHistory.isEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(40.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Icon(
                    imageVector = Icons.Filled.Phone,
                    contentDescription = null,
                    tint = White.copy(alpha = 0.4f),
                    modifier = Modifier.size(64.dp)
                )
                Spacer(Modifier.height(16.dp))
                Text(
                    text = stringResource(com.freetime.app.R.string.prof_no_call_history),
                    color = White.copy(alpha = 0.6f),
                    fontSize = 16.sp,
                    textAlign = TextAlign.Center
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(callHistory, key = { it }) { record ->
                    CallHistoryItem(
                        callRecord = record,
                        onCallClick = { clicked ->
                            val parsed = parseCallRecord(record)
                            selectedRecipientId = parsed.callId.ifEmpty { clicked }
                            selectedRecipientName = parsed.recipientName.ifEmpty { callFallbackName }
                            isCallActive = true
                            callStartTime = System.currentTimeMillis()
                        }
                    )
                }
                if (errorMessage != null) {
                    item {
                        Text(
                            text = errorMessage.orEmpty(),
                            color = ErrorRed,
                            fontSize = 13.sp,
                            modifier = Modifier.padding(vertical = 8.dp)
                        )
                    }
                }
            }
        }
    }
}

/**
 * Full-width active call banner shown while a call is in progress.
 */
@Composable
fun CallActiveView(
    recipientName: String,
    recipientId: String,
    callType: String,
    callDuration: Int,
    isMuted: Boolean,
    isSpeakerOn: Boolean,
    isVideoEnabled: Boolean,
    onMuteToggle: () -> Unit,
    onSpeakerToggle: () -> Unit,
    onVideoToggle: () -> Unit,
    onEndCall: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(16.dp)
            .background(DarkCard, RoundedCornerShape(20.dp))
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            modifier = Modifier
                .size(84.dp)
                .background(SecondaryMagenta.copy(alpha = 0.25f), CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = recipientName.take(2).uppercase(),
                color = White,
                fontSize = 30.sp,
                fontWeight = FontWeight.Bold
            )
        }
        Spacer(Modifier.height(16.dp))
        Text(
            text = recipientName,
            color = White,
            fontSize = 22.sp,
            fontWeight = FontWeight.Bold
        )
        Text(
            text = "${formatDuration(callDuration)} \u2022 ${if (isVideoEnabled) stringResource(com.freetime.app.R.string.prof_call_video_lower) else stringResource(com.freetime.app.R.string.prof_call_voice_lower)}",
            color = White.copy(alpha = 0.7f),
            fontSize = 14.sp
        )
        Spacer(Modifier.height(20.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically
        ) {
            CallControlButton(
                icon = Icons.Filled.Mic,
                label = stringResource(com.freetime.app.R.string.prof_mute),
                isActive = isMuted,
                onClick = onMuteToggle
            )
            CallControlButton(
                icon = Icons.Filled.VolumeUp,
                label = stringResource(com.freetime.app.R.string.prof_speaker),
                isActive = isSpeakerOn,
                onClick = onSpeakerToggle
            )
            CallControlButton(
                icon = Icons.Filled.CallEnd,
                label = stringResource(com.freetime.app.R.string.prof_end),
                isActive = false,
                onClick = onEndCall,
                tint = ErrorRed
            )
        }
    }
}

/**
 * Compact call history row for a raw history record string.
 */
@Composable
fun CallHistoryItem(
    callRecord: String,
    onCallClick: (String) -> Unit
) {
    val item = parseCallRecord(callRecord)
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCallClick(callRecord) },
        color = DarkCard,
        shape = RoundedCornerShape(14.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Filled.Phone,
                contentDescription = null,
                tint = if (item.status == "missed") ErrorRed else SuccessGreen,
                modifier = Modifier.size(26.dp)
            )
            Column(modifier = Modifier.padding(start = 14.dp).weight(1f)) {
                Text(
                    text = item.recipientName,
                    color = White,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Medium
                )
                Text(
                    text = stringResource(com.freetime.app.R.string.prof_call_history_summary, when (item.direction) { "incoming" -> stringResource(com.freetime.app.R.string.prof_direction_incoming); "outgoing" -> stringResource(com.freetime.app.R.string.prof_direction_outgoing); else -> item.direction }, formatDuration(item.durationSeconds), when (item.status) { "missed" -> stringResource(com.freetime.app.R.string.prof_status_missed_lower); else -> item.status }),
                    color = White.copy(alpha = 0.55f),
                    fontSize = 12.sp
                )
            }
            Text(
                text = when (item.status.lowercase()) { "missed" -> stringResource(com.freetime.app.R.string.prof_status_missed_upper); else -> item.status.uppercase() },
                color = if (item.status == "missed") ErrorRed else White.copy(alpha = 0.5f),
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold
            )
        }
    }
}

/**
 * Detailed card for a typed [com.freetime.app.api.CallHistoryItem], with an
 * action to report a missed call.
 */
@Composable
fun CallHistoryItemCard(
    item: com.freetime.app.api.CallHistoryItem,
    onReportMissedClick: () -> Unit
) {
    Surface(
        color = DarkCard,
        shape = RoundedCornerShape(16.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Filled.Phone,
                    contentDescription = null,
                    tint = if (item.status == "missed") ErrorRed else SuccessGreen
                )
                Column(modifier = Modifier.padding(start = 12.dp)) {
                    Text(text = item.recipientName, color = White, fontWeight = FontWeight.Bold)
                    Text(
                        text = formatDuration(item.durationSeconds),
                        color = White.copy(alpha = 0.6f),
                        fontSize = 13.sp
                    )
                }
            }
            if (item.status == "missed") {
                Spacer(Modifier.height(10.dp))
                Button(
                    onClick = onReportMissedClick,
                    colors = ButtonDefaults.buttonColors(containerColor = ErrorRed),
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Text(stringResource(com.freetime.app.R.string.prof_report_missed_call), color = White, fontSize = 13.sp)
                }
            }
        }
    }
}

private fun parseCallRecord(record: String): com.freetime.app.api.CallHistoryItem {
    return try {
        val json = JSONObject(record)
        com.freetime.app.api.CallHistoryItem(
            callId = json.optString("callId", ""),
            recipientName = json.optString("recipientName", "Unknown"),
            startTime = json.optLong("startTime", 0L),
            durationSeconds = json.optInt("durationSeconds", 0),
            status = json.optString("status", ""),
            direction = json.optString("direction", "")
        )
    } catch (e: Exception) {
        com.freetime.app.api.CallHistoryItem(record, "Unknown", 0L, 0, "", "")
    }
}

private fun formatDuration(seconds: Int): String {
    val minutes = seconds / 60
    val secs = seconds % 60
    return "%02d:%02d".format(minutes, secs)
}