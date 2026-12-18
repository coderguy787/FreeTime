package com.freetime.app.ui.composables

import androidx.compose.ui.res.stringResource

import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.*
import com.freetime.app.ui.components.telegram.Button
import com.freetime.app.ui.components.telegram.TextButton
import com.freetime.app.ui.components.telegram.IconButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import com.freetime.app.ui.theme.CyberpunkTheme

@Composable
fun ShareGroupInviteDialog(
    groupId: String,
    groupName: String,
    inviteCode: String,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val clipboardManager = LocalClipboardManager.current
    val apiService = remember { com.freetime.app.api.FreeTimeApiService(context) }
    val scope = rememberCoroutineScope()

    // share dialog for group invites
    val deepLink = "freetime://group/invite/$groupId"
    val webLink = "https://freetime.publicvm.com:8443/group/invite/$inviteCode"
    val shareMessage = stringResource(com.freetime.app.R.string.grp_join_group_share, groupName, webLink)

    var copiedLink by remember { mutableStateOf<String?>(null) }
    var selectedExpiration by remember { mutableStateOf("24hours") }
    var generatedLink by remember { mutableStateOf(webLink) }
    val expiresIn24hText = stringResource(com.freetime.app.R.string.grp_expires_in_24h)
    var expiryText by remember { mutableStateOf(expiresIn24hText) }
    var isGeneratingLink by remember { mutableStateOf(false) }
    var showExpirationPicker by remember { mutableStateOf(true) }

    // invite expiry selectable before generating
    if (!showExpirationPicker && isGeneratingLink) {
        LaunchedEffect(selectedExpiration) {
            try {
                val expiresIn = if (selectedExpiration == "24hours") 86400000L else 0L
                val result = apiService.generateExpiringInviteLink(groupId, expiresIn)
                result.onSuccess { inviteLink ->
                    generatedLink = inviteLink.shareLink
                    val expiryTime = if (selectedExpiration == "24hours") {
                        context.getString(com.freetime.app.R.string.grp_expires_in_24h)
                    } else {
                        context.getString(com.freetime.app.R.string.grp_never_expires)
                    }
                    expiryText = expiryTime
                }.onFailure { error ->
                    Toast.makeText(context, context.getString(com.freetime.app.R.string.grp_failed_generate_link, error.message ?: context.getString(com.freetime.app.R.string.grp_unknown_error)), Toast.LENGTH_SHORT).show()
                }
                isGeneratingLink = false
            } catch (e: Exception) {
                Toast.makeText(context, context.getString(com.freetime.app.R.string.grp_error_colon, e.message ?: context.getString(com.freetime.app.R.string.grp_unknown_error)), Toast.LENGTH_SHORT).show()
                isGeneratingLink = false
            }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier
            .fillMaxWidth(0.95f)
            .background(
                color = Color(0xFF1A1A1A),
                shape = RoundedCornerShape(16.dp)
            ),
        title = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    stringResource(com.freetime.app.R.string.grp_share_group_invite),
                    style = MaterialTheme.typography.headlineSmall,
                    color = Color(0xFFFF00FF)
                )
                IconButton(onClick = onDismiss) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = stringResource(com.freetime.app.R.string.grp_close),
                        tint = Color(0xFFFF00FF)
                    )
                }
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                Text(
                    stringResource(com.freetime.app.R.string.grp_share_invite_desc),
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color(0xFFB0B0B0)
                )

                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(
                            color = Color(0xFF2A2A2A),
                            shape = RoundedCornerShape(12.dp)
                        ),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            groupName,
                            style = MaterialTheme.typography.titleMedium,
                            color = Color.White
                        )
                        Text(
                            stringResource(com.freetime.app.R.string.grp_invite_code_colon, inviteCode),
                            style = MaterialTheme.typography.bodySmall,
                            color = Color(0xFF80FF00)
                        )
                    }
                }

                if (showExpirationPicker) {
                    Text(
                        stringResource(com.freetime.app.R.string.grp_link_expiration),
                        style = MaterialTheme.typography.labelMedium,
                        color = Color(0xFFFF00FF)
                    )

                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    selectedExpiration = "24hours"
                                }
                                .background(
                                    color = if (selectedExpiration == "24hours") Color(0xFF2A4A2A) else Color(0xFF2A2A2A),
                                    shape = RoundedCornerShape(12.dp)
                                ),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column {
                                    Text(
                                        stringResource(com.freetime.app.R.string.grp_24h_expiry),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = Color.White
                                    )
                                    Text(
                                        stringResource(com.freetime.app.R.string.grp_link_expires_24h),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = Color(0xFFB0B0B0)
                                    )
                                }
                                RadioButton(
                                    selected = selectedExpiration == "24hours",
                                    onClick = { selectedExpiration = "24hours" },
                                    colors = RadioButtonDefaults.colors(
                                        selectedColor = Color(0xFF80FF00)
                                    )
                                )
                            }
                        }

                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    selectedExpiration = "never"
                                }
                                .background(
                                    color = if (selectedExpiration == "never") Color(0xFF2A4A2A) else Color(0xFF2A2A2A),
                                    shape = RoundedCornerShape(12.dp)
                                ),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column {
                                    Text(
                                        stringResource(com.freetime.app.R.string.grp_never_expires_title),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = Color.White
                                    )
                                    Text(
                                        stringResource(com.freetime.app.R.string.grp_link_works_indefinitely),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = Color(0xFFB0B0B0)
                                    )
                                }
                                RadioButton(
                                    selected = selectedExpiration == "never",
                                    onClick = { selectedExpiration = "never" },
                                    colors = RadioButtonDefaults.colors(
                                        selectedColor = Color(0xFF80FF00)
                                    )
                                )
                            }
                        }
                    }

                    Button(
                        onClick = { isGeneratingLink = true },
                        enabled = !isGeneratingLink,
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Color(0xFFFF00FF),
                            contentColor = Color.Black
                        ),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        if (isGeneratingLink) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(20.dp),
                                color = Color.Black,
                                strokeWidth = 2.dp
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                        }
                        Text(if (isGeneratingLink) stringResource(com.freetime.app.R.string.grp_generating_link) else stringResource(com.freetime.app.R.string.grp_generate_link))
                    }
                } else {
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(
                                color = Color(0xFF2A4A2A),
                                shape = RoundedCornerShape(12.dp)
                            ),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                stringResource(com.freetime.app.R.string.grp_link_generated),
                                style = MaterialTheme.typography.labelMedium,
                                color = Color(0xFF80FF00)
                            )
                            Text(
                                expiryText,
                                style = MaterialTheme.typography.bodySmall,
                                color = Color(0xFF80FF00)
                            )
                        }
                    }

                    TextButton(
                        onClick = { showExpirationPicker = true },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            stringResource(com.freetime.app.R.string.grp_change_expiration),
                            color = Color(0xFFFF00FF)
                        )
                    }
                }

                Text(
                    stringResource(com.freetime.app.R.string.grp_web_link_social),
                    style = MaterialTheme.typography.labelMedium,
                    color = Color(0xFFFF00FF)
                )

                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(
                            color = Color(0xFF2A2A2A),
                            shape = RoundedCornerShape(12.dp)
                        ),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .padding(end = 12.dp)
                        ) {
                            Text(
                                generatedLink,
                                style = MaterialTheme.typography.bodySmall,
                                color = Color(0xFF80FF00),
                                maxLines = 2
                            )
                        }
                        IconButton(
                            onClick = {
                                clipboardManager.setText(AnnotatedString(generatedLink))
                                copiedLink = context.getString(com.freetime.app.R.string.grp_web_link_label)
                                Toast.makeText(context, context.getString(com.freetime.app.R.string.grp_web_link_copied), Toast.LENGTH_SHORT).show()
                            },
                            modifier = Modifier.size(40.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.ContentCopy,
                                contentDescription = stringResource(com.freetime.app.R.string.grp_copy),
                                tint = Color(0xFF80FF00)
                            )
                        }
                    }
                }

                Text(
                    stringResource(com.freetime.app.R.string.grp_deep_link_app),
                    style = MaterialTheme.typography.labelMedium,
                    color = Color(0xFFFF00FF)
                )

                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(
                            color = Color(0xFF2A2A2A),
                            shape = RoundedCornerShape(12.dp)
                        ),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .padding(end = 12.dp)
                        ) {
                            Text(
                                deepLink,
                                style = MaterialTheme.typography.bodySmall,
                                color = Color(0xFF80FF00),
                                maxLines = 2
                            )
                        }
                        IconButton(
                            onClick = {
                                clipboardManager.setText(AnnotatedString(deepLink))
                                copiedLink = context.getString(com.freetime.app.R.string.grp_deep_link_label)
                                Toast.makeText(context, context.getString(com.freetime.app.R.string.grp_deep_link_copied), Toast.LENGTH_SHORT).show()
                            },
                            modifier = Modifier.size(40.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.ContentCopy,
                                contentDescription = stringResource(com.freetime.app.R.string.grp_copy),
                                tint = Color(0xFF80FF00)
                            )
                        }
                    }
                }

                Text(
                    stringResource(com.freetime.app.R.string.grp_share_social),
                    style = MaterialTheme.typography.labelMedium,
                    color = Color(0xFFFF00FF)
                )

                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = {
                            val shareMsg = context.getString(com.freetime.app.R.string.grp_join_group_share, groupName, generatedLink)
                            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                putExtra(Intent.EXTRA_SUBJECT, context.getString(com.freetime.app.R.string.grp_join_my_freetime_group))
                                putExtra(Intent.EXTRA_TEXT, shareMsg)
                            }
                            context.startActivity(Intent.createChooser(shareIntent, context.getString(com.freetime.app.R.string.grp_share_group_invite_via)))
                            onDismiss()
                        },
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Color(0xFF80FF00),
                            contentColor = Color.Black
                        ),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Share,
                            contentDescription = stringResource(com.freetime.app.R.string.grp_share),
                            modifier = Modifier
                                .size(20.dp)
                                .padding(end = 8.dp)
                        )
                        Text(stringResource(com.freetime.app.R.string.grp_share_to_all_platforms))
                    }

                    Button(
                        onClick = {
                            val shareMsg = context.getString(com.freetime.app.R.string.grp_join_group_share, groupName, generatedLink)
                            val whatsappIntent = Intent(Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                setPackage("com.whatsapp")
                                putExtra(Intent.EXTRA_TEXT, shareMsg)
                            }
                            try {
                                context.startActivity(whatsappIntent)
                                onDismiss()
                            } catch (e: Exception) {
                                Toast.makeText(context, context.getString(com.freetime.app.R.string.grp_whatsapp_not_installed), Toast.LENGTH_SHORT).show()
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Color(0xFF25D366),
                            contentColor = Color.White
                        ),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Text(stringResource(com.freetime.app.R.string.grp_share_via_whatsapp))
                    }

                    Button(
                        onClick = {
                            val shareMsg = context.getString(com.freetime.app.R.string.grp_join_group_share, groupName, generatedLink)
                            val telegramIntent = Intent(Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                setPackage("org.telegram.messenger")
                                putExtra(Intent.EXTRA_TEXT, shareMsg)
                            }
                            try {
                                context.startActivity(telegramIntent)
                                onDismiss()
                            } catch (e: Exception) {
                                Toast.makeText(context, context.getString(com.freetime.app.R.string.grp_telegram_not_installed), Toast.LENGTH_SHORT).show()
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Color(0xFF0088cc),
                            contentColor = Color.White
                        ),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Text(stringResource(com.freetime.app.R.string.grp_share_via_telegram))
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = onDismiss,
                colors = ButtonDefaults.buttonColors(
                    containerColor = Color(0xFF80FF00),
                    contentColor = Color.Black
                ),
                shape = RoundedCornerShape(12.dp)
            ) {
                Text(stringResource(com.freetime.app.R.string.grp_done))
            }
        },
        containerColor = Color(0xFF1A1A1A),
        tonalElevation = 8.dp
    )
}
