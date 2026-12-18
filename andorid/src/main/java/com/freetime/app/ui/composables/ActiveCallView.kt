package com.freetime.app.ui.composables

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CallEnd
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.VolumeUp
import com.freetime.app.ui.components.telegram.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.res.stringResource
import com.freetime.app.ui.theme.DarkBlack
import com.freetime.app.ui.theme.DarkCard
import com.freetime.app.ui.theme.ErrorRed
import com.freetime.app.ui.theme.PrimaryMagenta
import com.freetime.app.ui.theme.SecondaryMagenta
import com.freetime.app.ui.theme.White
import com.freetime.app.viewmodel.CallViewModel

/**
 * Full-screen active call view driven by a [CallViewModel]. The view observes
 * the call's state flows (remote party, elapsed time, mute/speaker/video toggles
 * and connection quality) and renders the standard call control cluster.
 */
@Composable
fun ActiveCallView(
    viewModel: CallViewModel,
    modifier: Modifier = Modifier
) {
    val remoteName by viewModel.remoteName.collectAsState()
    val callDuration by viewModel.callDuration.collectAsState()
    val isMuted by viewModel.isMuted.collectAsState()
    val isSpeakerOn by viewModel.isSpeakerOn.collectAsState()
    val isVideoEnabled by viewModel.isVideoEnabled.collectAsState()
    val connectionStatus by viewModel.connectionStatus.collectAsState()
    val connectionQuality by viewModel.connectionQuality.collectAsState()
    val callType by viewModel.callType.collectAsState()
    val connectingFallback = stringResource(com.freetime.app.R.string.prof_connecting)

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(DarkBlack)
            .padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text(
            text = if (isVideoEnabled) stringResource(com.freetime.app.R.string.prof_video_call) else stringResource(com.freetime.app.R.string.prof_voice_call),
            color = White.copy(alpha = 0.75f),
            fontSize = 14.sp,
            fontWeight = FontWeight.Light
        )

        Spacer(Modifier.height(24.dp))

        Box(
            modifier = Modifier
                .size(130.dp)
                .clip(CircleShape)
                .background(DarkCard),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = remoteName.take(2).uppercase(),
                color = PrimaryMagenta,
                fontSize = 44.sp,
                fontWeight = FontWeight.Bold
            )
        }

        Spacer(Modifier.height(28.dp))

        Text(
            text = remoteName.ifEmpty { connectingFallback },
            color = White,
            fontSize = 30.sp,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center
        )

        Spacer(Modifier.height(10.dp))

        Text(
            text = viewModel.getFormattedDuration(callDuration),
            color = White.copy(alpha = 0.8f),
            fontSize = 18.sp
        )

        Spacer(Modifier.height(8.dp))

        Text(
            text = when (connectionStatus) {
                "connected" -> stringResource(com.freetime.app.R.string.prof_connected_signal, connectionQuality.uppercase())
                "connecting" -> stringResource(com.freetime.app.R.string.prof_connecting)
                "failed" -> stringResource(com.freetime.app.R.string.prof_connection_failed)
                else -> connectionStatus
            },
            color = when (connectionStatus) {
                "connected" -> White.copy(alpha = 0.6f)
                "failed" -> ErrorRed
                else -> White.copy(alpha = 0.6f)
            },
            fontSize = 13.sp
        )

        Spacer(Modifier.height(56.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically
        ) {
            CallControlButton(
                icon = if (isMuted) Icons.Filled.MicOff else Icons.Filled.Mic,
                label = if (isMuted) stringResource(com.freetime.app.R.string.prof_unmute) else stringResource(com.freetime.app.R.string.prof_mute),
                isActive = isMuted,
                onClick = viewModel::toggleMute
            )
            CallControlButton(
                icon = Icons.Filled.VolumeUp,
                label = if (isSpeakerOn) stringResource(com.freetime.app.R.string.prof_speaker_on) else stringResource(com.freetime.app.R.string.prof_speaker_off),
                isActive = isSpeakerOn,
                onClick = viewModel::toggleSpeaker
            )
            CallControlButton(
                icon = Icons.Filled.CallEnd,
                label = stringResource(com.freetime.app.R.string.prof_end),
                isActive = false,
                onClick = viewModel::endCall,
                tint = ErrorRed
            )
        }
    }
}

/**
 * Round control button used by [ActiveCallView] for mute/speaker/end actions.
 * When [isActive] the button is highlighted with the tint color.
 */
@Composable
fun CallControlButton(
    icon: ImageVector,
    label: String,
    isActive: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tint: Color = PrimaryMagenta
) {
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        val activeColor = if (isActive) tint else SecondaryMagenta
        FilledIconButton(
            onClick = onClick,
            modifier = Modifier,
            colors = IconButtonDefaults.filledIconButtonColors(
                containerColor = activeColor.copy(alpha = if (isActive) 1f else 0.85f),
                contentColor = White
            )
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                modifier = Modifier.size(28.dp)
            )
        }
        Text(
            text = label,
            color = White.copy(alpha = 0.7f),
            fontSize = 12.sp
        )
    }
}

/**
 * Dark preview surface used to visually test [ActiveCallView] outside the
 * activity wiring (the call screen is reachable in-app while a call runs).
 */
@Composable
fun ActiveCallPreviewContainer(viewModel: CallViewModel) {
    Surface(color = Color.Transparent) {
        ActiveCallView(viewModel = viewModel)
    }
}