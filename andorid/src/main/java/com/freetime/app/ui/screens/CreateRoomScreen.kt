package com.freetime.app.ui.screens

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import com.freetime.app.ui.components.telegram.Button
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.res.stringResource
import com.freetime.app.ui.components.CyberpunkTheme

// deprecated, rooms merged into groups
@Composable
fun CreateRoomScreen(
    onRoomCreated: (String) -> Unit,
    onCancel: () -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(CyberpunkTheme.Black),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp),
            modifier = Modifier.padding(32.dp)
        ) {
            Text(
                stringResource(com.freetime.app.R.string.prof_room_deprecated),
                color = Color.Yellow,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold
            )
            Text(
                stringResource(com.freetime.app.R.string.prof_room_deprecated_message),
                color = CyberpunkTheme.LightGray,
                fontSize = 14.sp,
                textAlign = TextAlign.Center
            )
            Button(
                onClick = onCancel,
                colors = ButtonDefaults.buttonColors(containerColor = CyberpunkTheme.PrimaryPurple)
            ) {
                Text(stringResource(com.freetime.app.R.string.prof_back))
            }
        }
    }
}

@Deprecated("Use CreateRoomScreen")
@Composable
fun CreateChannelScreen(
    onChannelCreated: (String) -> Unit,
    onCancel: () -> Unit
) = CreateRoomScreen(onRoomCreated = onChannelCreated, onCancel = onCancel)
