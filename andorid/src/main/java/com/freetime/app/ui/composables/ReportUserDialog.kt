package com.freetime.app.ui.composables

import androidx.compose.ui.res.stringResource

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import com.freetime.app.ui.components.telegram.Button
import com.freetime.app.ui.components.telegram.IconButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import android.util.Log
import android.widget.Toast
import com.freetime.app.api.FreeTimeApiService
import kotlinx.coroutines.launch

@Composable
fun ReportUserDialog(
    userId: String,
    userName: String,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val apiService = remember { FreeTimeApiService(context) }

    var selectedReason by remember { mutableStateOf("") }
    var description by remember { mutableStateOf("") }
    var isSubmitting by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    // Reason IDs stay in English (they are sent to the moderation API); labels/descriptions are localized at render below.
    val reportReasons = listOf(
        "Harassment or bullying",
        "Hate speech",
        "Spam",
        "Inappropriate content",
        "Scam or fraud",
        "Impersonation",
        "Other"
    )

    // report user dialog
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            dismissOnBackPress = !isSubmitting,
            dismissOnClickOutside = !isSubmitting
        )
    ) {
        Card(
            modifier = Modifier
                .fillMaxWidth(0.9f)
                .background(Color(0xFF1A1A1A), RoundedCornerShape(16.dp)),
            colors = CardDefaults.cardColors(containerColor = Color(0xFF1A1A1A)),
            shape = RoundedCornerShape(16.dp)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(20.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        stringResource(com.freetime.app.R.string.grp_report_user),
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White
                    )
                    IconButton(
                        onClick = onDismiss,
                        enabled = !isSubmitting
                    ) {
                        Icon(
                            Icons.Filled.Close,
                            stringResource(com.freetime.app.R.string.grp_close),
                            tint = Color.White
                        )
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                Text(
                    stringResource(com.freetime.app.R.string.grp_reporting_user, userName),
                    fontSize = 14.sp,
                    color = Color(0xFFB0B0B0)
                )

                Spacer(modifier = Modifier.height(20.dp))

                if (error != null) {
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 12.dp),
                        colors = CardDefaults.cardColors(containerColor = Color(0xFF662A2A))
                    ) {
                        Text(
                            error ?: stringResource(com.freetime.app.R.string.grp_unknown_error),
                            color = Color(0xFFFF6B6B),
                            modifier = Modifier.padding(12.dp),
                            fontSize = 12.sp
                        )
                    }
                }

                Text(
                    stringResource(com.freetime.app.R.string.grp_select_reason),
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = Color.White,
                    modifier = Modifier.padding(bottom = 10.dp)
                )

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color(0xFF2A2A2A), RoundedCornerShape(8.dp))
                        .padding(8.dp)
                ) {
                    reportReasons.forEach { reason ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(
                                selected = selectedReason == reason,
                                onClick = { selectedReason = reason },
                                enabled = !isSubmitting,
                                colors = RadioButtonDefaults.colors(
                                    selectedColor = Color(0xFFFF00FF),
                                    unselectedColor = Color.Gray
                                )
                            )
                            Column(modifier = Modifier.padding(start = 12.dp)) {
                                Text(
                                    when (reason) {
                                        "Harassment or bullying" -> stringResource(com.freetime.app.R.string.grp_report_harassment)
                                        "Hate speech" -> stringResource(com.freetime.app.R.string.grp_report_hate_speech)
                                        "Spam" -> stringResource(com.freetime.app.R.string.grp_report_spam)
                                        "Inappropriate content" -> stringResource(com.freetime.app.R.string.grp_report_inappropriate)
                                        "Scam or fraud" -> stringResource(com.freetime.app.R.string.grp_report_scam)
                                        "Impersonation" -> stringResource(com.freetime.app.R.string.grp_report_impersonation)
                                        "Other" -> stringResource(com.freetime.app.R.string.grp_report_other)
                                        else -> reason
                                    },
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = Color.White
                                )
                                Text(
                                    when (reason) {
                                        "Harassment or bullying" -> stringResource(com.freetime.app.R.string.grp_report_harassment_desc)
                                        "Hate speech" -> stringResource(com.freetime.app.R.string.grp_report_hate_speech_desc)
                                        "Spam" -> stringResource(com.freetime.app.R.string.grp_report_spam_desc)
                                        "Inappropriate content" -> stringResource(com.freetime.app.R.string.grp_report_inappropriate_desc)
                                        "Scam or fraud" -> stringResource(com.freetime.app.R.string.grp_report_scam_desc)
                                        "Impersonation" -> stringResource(com.freetime.app.R.string.grp_report_impersonation_desc)
                                        "Other" -> stringResource(com.freetime.app.R.string.grp_report_other_desc)
                                        else -> ""
                                    },
                                    fontSize = 12.sp,
                                    color = Color(0xFFB0B0B0),
                                    modifier = Modifier.padding(top = 4.dp)
                                )
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))

                Text(
                    stringResource(com.freetime.app.R.string.grp_additional_details_optional),
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = Color.White,
                    modifier = Modifier.padding(bottom = 10.dp)
                )

                OutlinedTextField(
                    value = description,
                    onValueChange = { description = it },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(100.dp),
                    placeholder = { Text(stringResource(com.freetime.app.R.string.grp_additional_details_placeholder), color = Color.Gray) },
                    textStyle = androidx.compose.ui.text.TextStyle(color = Color.White, fontSize = 14.sp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = Color(0xFFFF00FF),
                        unfocusedBorderColor = Color(0xFF3A3A3A),
                        focusedTextColor = Color.White,
                        unfocusedTextColor = Color.White
                    ),
                    enabled = !isSubmitting
                )

                Spacer(modifier = Modifier.height(20.dp))

                Row(
                    modifier = Modifier
                        .fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Button(
                        onClick = onDismiss,
                        modifier = Modifier
                            .weight(1f)
                            .height(44.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Color(0xFF3A3A3A)
                        ),
                        enabled = !isSubmitting
                    ) {
                        Text(stringResource(com.freetime.app.R.string.grp_cancel), color = Color.White, fontWeight = FontWeight.Bold)
                    }

                    Button(
                        onClick = {
                            if (selectedReason.isEmpty()) {
                                error = context.getString(com.freetime.app.R.string.grp_please_select_reason)
                                return@Button
                            }

                            isSubmitting = true
                            error = null

                            scope.launch {
                                try {
                                    Log.d("REPORT_USER", "Reporting user $userId for reason: $selectedReason")
                                    val result = apiService.reportUser(
                                        reportedUserId = userId,
                                        reason = selectedReason,
                                        description = description
                                    )

                                    result.fold(
                                        onSuccess = { reportId ->
                                            Log.d("REPORT_USER", " User reported successfully: $reportId")
                                            Toast.makeText(
                                                context,
                                                context.getString(com.freetime.app.R.string.grp_report_submitted),
                                                Toast.LENGTH_SHORT
                                            ).show()
                                            onDismiss()
                                        },
                                        onFailure = { ex ->
                                            Log.e("REPORT_USER", " Failed to report user: ${ex.message}")
                                            error = ex.message ?: context.getString(com.freetime.app.R.string.grp_failed_submit_report)
                                        }
                                    )
                                } finally {
                                    isSubmitting = false
                                }
                            }
                        },
                        modifier = Modifier
                            .weight(1f)
                            .height(44.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Color(0xFFFF00FF)
                        ),
                        enabled = !isSubmitting && selectedReason.isNotEmpty()
                    ) {
                        if (isSubmitting) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(20.dp),
                                color = Color.Black,
                                strokeWidth = 2.dp
                            )
                        } else {
                            Text(stringResource(com.freetime.app.R.string.grp_report_button), color = Color.Black, fontWeight = FontWeight.Bold)
                        }
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                Text(
                    stringResource(com.freetime.app.R.string.grp_report_safety_note),
                    fontSize = 12.sp,
                    color = Color(0xFF808080),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp)
                )
            }
        }
    }
}
