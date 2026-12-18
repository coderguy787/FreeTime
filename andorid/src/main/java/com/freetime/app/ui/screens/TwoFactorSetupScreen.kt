package com.freetime.app.ui.screens

import android.widget.Toast
import android.content.Context
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import com.freetime.app.ui.components.telegram.Button
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.Image
import androidx.compose.ui.graphics.asImageBitmap
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.freetime.app.data.network.ApiClient
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.util.Base64
import com.freetime.app.data.network.RawSocketHttpClient
import com.freetime.app.data.models.*
import com.freetime.app.data.local.SharedPreferencesHelper
import com.freetime.app.ui.theme.PrimaryMagenta
import com.freetime.app.ui.theme.PrimaryMagenta
import com.freetime.app.ui.utils.*
import kotlinx.coroutines.launch

@Composable
fun TwoFactorSetupDuringRegistrationScreen(
    tempToken: String,
    onSetupComplete: () -> Unit,
    onError: (String) -> Unit
) {
    val context = LocalContext.current
    val deviceSize = rememberDeviceSize(context)
    val scope = rememberCoroutineScope()

    var step by remember { mutableStateOf(1) }
    var qrCodeUrl by remember { mutableStateOf<String?>(null) }
    var secret by remember { mutableStateOf<String?>(null) }
    var backupCodes by remember { mutableStateOf<List<String>>(emptyList()) }
    var totpCode by remember { mutableStateOf("") }
    var isLoading by remember { mutableStateOf(true) }
    var errorMessage by remember { mutableStateOf("") }
    var hasFetchError by remember { mutableStateOf(false) }

    // 2fa setup with qr code
    LaunchedEffect(Unit) {
        scope.launch {
            fetchSetupAuthenticator(
                tempToken = tempToken,
                onSuccess = { response ->
                    qrCodeUrl = response.qrCode
                    secret = response.secret
                    backupCodes = response.backupCodes
                    isLoading = false
                    hasFetchError = false
                },
                onError = { error ->
                    errorMessage = error
                    isLoading = false
                    hasFetchError = true
                    onError(error)
                }
            )
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                brush = Brush.verticalGradient(
                    colors = listOf(Color(0xFF0A0E27), Color(0xFF1a1f3a))
                )
            )
    ) {
        if (hasFetchError) {
            ErrorRetryScreen(
                errorMessage = errorMessage,
                onRetry = {
                    isLoading = true
                    hasFetchError = false
                    scope.launch {
                        fetchSetupAuthenticator(
                            tempToken = tempToken,
                            onSuccess = { response ->
                                qrCodeUrl = response.qrCode
                                secret = response.secret
                                backupCodes = response.backupCodes
                                isLoading = false
                                hasFetchError = false
                            },
                            onError = { error ->
                                errorMessage = error
                                isLoading = false
                                hasFetchError = true
                                onError(error)
                            }
                        )
                    }
                }
            )
        } else {
            when (step) {
                1 -> {
                    TwoFactorQRCodeStep(
                        qrCodeUrl = qrCodeUrl,
                        secret = secret,
                        onNext = { step = 2 },
                        isLoading = isLoading
                    )
                }
                2 -> {
                    TwoFactorVerifySetupStep(
                        totpCode = totpCode,
                        onTotpChange = { totpCode = it },
                        errorMessage = errorMessage,
                        isLoading = isLoading,
                        onVerify = {
                            scope.launch {
                                verifyAuthenticatorCode(
                                    tempToken = tempToken,
                                    totpCode = totpCode,
                                    context = context,
                                    onSuccess = { step = 3 },
                                    onError = { errorMessage = it },
                                    setLoading = { isLoading = it }
                                )
                            }
                        }
                    )
                }
                3 -> {
                    TwoFactorBackupCodesStep(
                        backupCodes = backupCodes,
                        onComplete = {
                            val prefs = SharedPreferencesHelper(context)
                            prefs.clearTempToken()
                            onSetupComplete()
                        }
                    )
                }
            }
        }
    }
}

@Composable
fun TwoFactorQRCodeStep(
    qrCodeUrl: String?,
    secret: String?,
    onNext: () -> Unit,
    isLoading: Boolean
) {
    val context = LocalContext.current
    val deviceSize = rememberDeviceSize(context)

    val contentPadding = responsivePaddingLarge(deviceSize)
    val spacing = responsiveSpacingMedium(deviceSize)
    val qrCodeSize = if (deviceSize == DeviceSize.PHONE) {
        minOf(280.dp, 300.dp)
    } else if (deviceSize == DeviceSize.TABLET) {
        minOf(400.dp, 400.dp)
    } else {
        minOf(450.dp, 450.dp)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(contentPadding),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(spacing)
    ) {
        Spacer(modifier = Modifier.height(responsiveSpacingLarge(deviceSize)))

        Text(
            stringResource(com.freetime.app.R.string.auth_scan_qr_code),
            style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.ExtraBold),
            color = PrimaryMagenta
        )

        Text(
            stringResource(com.freetime.app.R.string.auth_scan_qr_desc),
            style = MaterialTheme.typography.bodyMedium,
            color = Color.Gray,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(0.9f)
        )

        if (isLoading) {
            Column(
                modifier = Modifier
                    .size(qrCodeSize)
                    .background(Color(0xFF1a1f3a), RoundedCornerShape(15.dp)),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                CircularProgressIndicator(
                    color = PrimaryMagenta,
                    modifier = Modifier.size(48.dp),
                    strokeWidth = 4.dp
                )
            }
        } else if (qrCodeUrl != null && qrCodeUrl.isNotEmpty()) {
            val bitmap = remember(qrCodeUrl) {
                decodeBase64ToQRBitmap(qrCodeUrl)
            }

            val borderShape = RoundedCornerShape(15.dp)

            Surface(
                modifier = Modifier
                    .size(qrCodeSize)
                    .clip(borderShape),
                color = Color.White
            ) {
                if (bitmap != null) {
                    Image(
                        bitmap = bitmap.asImageBitmap(),
                        contentDescription = stringResource(com.freetime.app.R.string.auth_qr_code_cd),
                        modifier = Modifier.fillMaxSize(),
                        contentScale = androidx.compose.ui.layout.ContentScale.Fit
                    )
                } else {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(stringResource(com.freetime.app.R.string.auth_qr_code_unavailable), color = Color.Red)
                    }
                }
            }
        }

        if (secret != null) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color(0xFF1a1f3a), RoundedCornerShape(12.dp))
                    .padding(responsivePaddingMedium(deviceSize)),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(responsiveSpacingSmall(deviceSize))
            ) {
                Text(
                    stringResource(com.freetime.app.R.string.auth_cant_scan_enter_manually),
                    color = Color.Gray,
                    style = MaterialTheme.typography.labelSmall
                )
                Text(
                    secret,
                    style = MaterialTheme.typography.titleSmall.copy(
                        fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace
                    ),
                    color = PrimaryMagenta,
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color(0xFF0A0E27), RoundedCornerShape(8.dp))
                        .padding(responsivePaddingMedium(deviceSize)),
                    textAlign = TextAlign.Center,
                    fontSize = responsiveBodySmallFont(deviceSize)
                )

                Button(
                    onClick = {
                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                        val clip = android.content.ClipData.newPlainText(context.getString(com.freetime.app.R.string.auth_secret_clip_label), secret)
                        clipboard.setPrimaryClip(clip)
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(responsiveButtonHeight(deviceSize)),
                    colors = ButtonDefaults.buttonColors(containerColor = PrimaryMagenta),
                    shape = RoundedCornerShape(8.dp)
                ) {
                    Text(stringResource(com.freetime.app.R.string.auth_copy_secret), fontSize = responsiveBodySmallFont(deviceSize), fontWeight = FontWeight.Bold)
                }
            }
        }

        Spacer(modifier = Modifier.height(responsiveSpacingMedium(deviceSize)))

        Button(
            onClick = onNext,
            enabled = !isLoading && qrCodeUrl != null,
            modifier = Modifier
                .fillMaxWidth()
                .height(responsiveButtonHeight(deviceSize)),
            colors = ButtonDefaults.buttonColors(containerColor = PrimaryMagenta),
            shape = RoundedCornerShape(12.dp)
        ) {
            Text(stringResource(com.freetime.app.R.string.auth_i_scanned_code), fontWeight = FontWeight.Bold, fontSize = 16.sp)
        }
    }
}

@Composable
fun TwoFactorVerifySetupStep(
    totpCode: String,
    onTotpChange: (String) -> Unit,
    errorMessage: String,
    isLoading: Boolean,
    onVerify: () -> Unit
) {
    val context = LocalContext.current
    val deviceSize = rememberDeviceSize(context)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.systemBars.union(WindowInsets.ime))
            .verticalScroll(rememberScrollState())
            .padding(responsivePaddingLarge(deviceSize)),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(responsiveSpacingLarge(deviceSize))
    ) {
        Spacer(modifier = Modifier.height(responsiveSpacingLarge(deviceSize)))

        Icon(
            Icons.Filled.Lock,
            contentDescription = stringResource(com.freetime.app.R.string.auth_verify),
            tint = PrimaryMagenta,
            modifier = Modifier.size(responsiveIconLarge(deviceSize))
        )

        Text(
            stringResource(com.freetime.app.R.string.auth_verify_your_code),
            style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.ExtraBold),
            color = PrimaryMagenta
        )

        Text(
            stringResource(com.freetime.app.R.string.auth_enter_6digit_from_app),
            style = MaterialTheme.typography.bodyMedium,
            color = Color.Gray,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(0.9f)
        )

        OutlinedTextField(
            value = totpCode,
            onValueChange = { if (it.length <= 6) onTotpChange(it) },
            label = { Text(stringResource(com.freetime.app.R.string.auth_6digit_code_label), color = Color.Gray) },
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 480.dp)
                .heightIn(min = if (deviceSize == DeviceSize.PHONE) 64.dp else 72.dp)
                .clip(RoundedCornerShape(12.dp)),
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Number,
                autoCorrect = false
            ),
            singleLine = true,
            shape = RoundedCornerShape(12.dp),
            textStyle = MaterialTheme.typography.headlineSmall.copy(
                textAlign = TextAlign.Center,
                letterSpacing = 2.sp
            ),
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = PrimaryMagenta,
                unfocusedBorderColor = PrimaryMagenta.copy(alpha = 0.3f),
                focusedTextColor = Color.White,
                unfocusedTextColor = Color.White,
                focusedContainerColor = Color(0xFF0A0E27),
                unfocusedContainerColor = Color(0xFF0A0E27),
                cursorColor = PrimaryMagenta
            )
        )

        AnimatedVisibility(
            visible = errorMessage.isNotEmpty(),
            enter = slideInVertically(initialOffsetY = { -it }) + fadeIn(),
            exit = slideOutVertically(targetOffsetY = { -it }) + fadeOut()
        ) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth(if (deviceSize == DeviceSize.PHONE) 1f else 0.6f)
                    .clip(RoundedCornerShape(10.dp)),
                color = Color(0xFF7F1D1D)
            ) {
                Text(
                    " $errorMessage",
                    modifier = Modifier.padding(responsivePaddingMedium(deviceSize)),
                    color = Color(0xFFFF5252),
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Bold
                )
            }
        }

        Spacer(modifier = Modifier.height(responsiveSpacingMedium(deviceSize)))

        Button(
            onClick = onVerify,
            enabled = totpCode.length == 6 && !isLoading,
            modifier = Modifier
                .fillMaxWidth(if (deviceSize == DeviceSize.PHONE) 1f else 0.6f)
                .height(responsiveButtonHeight(deviceSize)),
            colors = ButtonDefaults.buttonColors(containerColor = PrimaryMagenta),
            shape = RoundedCornerShape(12.dp)
        ) {
            if (isLoading) {
                CircularProgressIndicator(
                    modifier = Modifier.size(20.dp),
                    color = Color.White,
                    strokeWidth = 2.dp
                )
            } else {
                Text(stringResource(com.freetime.app.R.string.auth_verify_code_button), fontWeight = FontWeight.Bold, fontSize = responsiveBodySmallFont(deviceSize))
            }
        }
    }
}

@Composable
fun TwoFactorBackupCodesStep(
    backupCodes: List<String>,
    onComplete: () -> Unit
) {
    val context = LocalContext.current
    var codesCopied by remember { mutableStateOf(false) }
    val deviceSize = rememberDeviceSize(context)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(responsivePaddingLarge(deviceSize)),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(responsiveSpacingMedium(deviceSize))
    ) {
        Spacer(modifier = Modifier.height(responsiveSpacingLarge(deviceSize)))

        Icon(
            Icons.Filled.Save,
            contentDescription = stringResource(com.freetime.app.R.string.auth_backup_cd),
            tint = PrimaryMagenta,
            modifier = Modifier.size(responsiveIconLarge(deviceSize))
        )

        Text(
            stringResource(com.freetime.app.R.string.auth_save_backup_codes),
            style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.ExtraBold),
            color = PrimaryMagenta,
            textAlign = TextAlign.Center
        )

        Text(
            stringResource(com.freetime.app.R.string.auth_backup_codes_warning),
            style = MaterialTheme.typography.bodySmall,
            color = Color(0xFFFFB74D),
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(0.9f)
        )

        Surface(
            modifier = Modifier
                .fillMaxWidth(if (deviceSize == DeviceSize.PHONE) 1f else 0.8f)
                .clip(RoundedCornerShape(12.dp)),
            color = Color(0xFF0A0E27)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(responsivePaddingMedium(deviceSize)),
                verticalArrangement = Arrangement.spacedBy(responsiveSpacingSmall(deviceSize))
            ) {
                backupCodes.forEachIndexed { index, code ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(
                                Color(0xFF1a1f3a),
                                RoundedCornerShape(8.dp)
                            )
                            .padding(responsivePaddingMedium(deviceSize)),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "${index + 1}.",
                            color = Color.Gray,
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            code,
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace
                            ),
                            color = PrimaryMagenta,
                            fontSize = responsiveBodySmallFont(deviceSize)
                        )
                    }
                }
            }
        }

        Button(
            onClick = {
                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                val clip = android.content.ClipData.newPlainText(context.getString(com.freetime.app.R.string.auth_backup_codes_clip_label), backupCodes.joinToString("\n"))
                clipboard.setPrimaryClip(clip)
                codesCopied = true
                Toast.makeText(context, context.getString(com.freetime.app.R.string.auth_codes_copied_toast), Toast.LENGTH_SHORT).show()
            },
            modifier = Modifier
                .fillMaxWidth(if (deviceSize == DeviceSize.PHONE) 1f else 0.8f)
                .height(responsiveButtonHeight(deviceSize)),
            colors = ButtonDefaults.buttonColors(containerColor = PrimaryMagenta),
            shape = RoundedCornerShape(12.dp)
        ) {
            Text(if (codesCopied) stringResource(com.freetime.app.R.string.auth_codes_copied_button) else stringResource(com.freetime.app.R.string.auth_copy_all_codes), fontWeight = FontWeight.Bold, fontSize = responsiveBodySmallFont(deviceSize))
        }

        Spacer(modifier = Modifier.height(responsiveSpacingMedium(deviceSize)))

        Button(
            onClick = onComplete,
            modifier = Modifier
                .fillMaxWidth(if (deviceSize == DeviceSize.PHONE) 1f else 0.8f)
                .height(responsiveButtonHeight(deviceSize)),
            colors = ButtonDefaults.buttonColors(containerColor = PrimaryMagenta),
            shape = RoundedCornerShape(12.dp)
        ) {
            Text(stringResource(com.freetime.app.R.string.auth_continue_to_app), fontWeight = FontWeight.Bold, fontSize = responsiveBodySmallFont(deviceSize))
        }
    }
}

suspend fun fetchSetupAuthenticator(
    tempToken: String,
    onSuccess: (SetupAuthenticatorResponse) -> Unit,
    onError: (String) -> Unit
) {
    try {
        val baseUrl = com.freetime.app.BuildConfig.MAIN_SERVER_URL
        val setupUrl = "$baseUrl/api/setup-authenticator"
        val jsonBody = "{\"setupMode\":\"setup\"}"

        android.util.Log.d("TwoFactorSetup", "Fetching authenticator setup from: $setupUrl")

        val responseBody = RawSocketHttpClient.post(setupUrl, jsonBody, mapOf(
            "Authorization" to "Bearer $tempToken",
            "Content-Type" to "application/json"
        ))

        android.util.Log.d("TwoFactorSetup", "Setup response received: $responseBody")

        val gson = com.google.gson.Gson()
        val setupResponse = gson.fromJson(responseBody, SetupAuthenticatorResponse::class.java)

        android.util.Log.d("TwoFactorSetup", "Parsed response - Success: ${setupResponse.success}, QR: ${setupResponse.qrCode?.take(50)}, Secret: ${setupResponse.secret}")

        if (setupResponse.success) {
            onSuccess(setupResponse)
        } else {
            onError(setupResponse.error ?: "Failed to generate QR code")
        }
    } catch (e: Exception) {
        android.util.Log.e("TwoFactorSetup", "Setup error: ${e.message}", e)
        onError(e.message ?: "Connection error")
    }
}

suspend fun verifyAuthenticatorCode(
    tempToken: String,
    totpCode: String,
    context: Context,
    onSuccess: () -> Unit,
    onError: (String) -> Unit,
    setLoading: (Boolean) -> Unit
) {
    setLoading(true)
    try {
        val baseUrl = com.freetime.app.BuildConfig.MAIN_SERVER_URL
        val verifyUrl = "$baseUrl/api/verify-authenticator"
        val jsonBody = "{\"totpCode\":\"$totpCode\",\"rememberMe\":false}"

        android.util.Log.d("TwoFactorSetup", "Verifying TOTP code at: $verifyUrl")

        val responseBody = RawSocketHttpClient.post(verifyUrl, jsonBody, mapOf(
            "Authorization" to "Bearer $tempToken",
            "Content-Type" to "application/json"
        ))

        android.util.Log.d("TwoFactorSetup", "Verify response received")

        val gson = com.google.gson.Gson()
        val verifyResponse = gson.fromJson(responseBody, VerifyAuthenticatorResponse::class.java)

        if (verifyResponse.success && verifyResponse.token != null) {
            val prefs = SharedPreferencesHelper(context)
            val user = verifyResponse.user
            if (user != null) {
                prefs.saveAuthData(
                    token = verifyResponse.token,
                    userId = user.id.ifEmpty { user.userId },
                    username = user.username,
                    deviceId = android.os.Build.ID
                )
            }
            onSuccess()
        } else {
            onError(verifyResponse.error ?: context.getString(com.freetime.app.R.string.auth_code_verification_failed))
        }
    } catch (e: Exception) {
        android.util.Log.e("TwoFactorSetup", "Verify error: ${e.message}", e)
        onError(e.message ?: context.getString(com.freetime.app.R.string.auth_connection_error))
    } finally {
        setLoading(false)
    }
}

@Composable
fun ErrorRetryScreen(
    errorMessage: String,
    onRetry: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Icon(
            Icons.Filled.Error,
            contentDescription = stringResource(com.freetime.app.R.string.auth_error_cd),
            tint = Color.Red,
            modifier = Modifier.size(64.dp)
        )

        Spacer(modifier = Modifier.height(24.dp))

        Text(
            stringResource(com.freetime.app.R.string.auth_setup_failed),
            style = MaterialTheme.typography.headlineSmall,
            color = Color.White
        )

        Spacer(modifier = Modifier.height(12.dp))

        Text(
            errorMessage,
            style = MaterialTheme.typography.bodyMedium,
            color = Color.Gray,
            textAlign = TextAlign.Center
        )

        Spacer(modifier = Modifier.height(32.dp))

        Button(
            onClick = onRetry,
            modifier = Modifier
                .fillMaxWidth()
                .height(50.dp),
            colors = ButtonDefaults.buttonColors(containerColor = PrimaryMagenta),
            shape = RoundedCornerShape(12.dp)
        ) {
            Text(stringResource(com.freetime.app.R.string.auth_retry), fontWeight = FontWeight.Bold, fontSize = 16.sp)
        }
    }
}

fun decodeBase64ToQRBitmap(dataUri: String): Bitmap? {
    return try {
        val base64String = if (dataUri.contains(",")) {
            dataUri.substringAfter(",")
        } else {
            dataUri
        }

        val decodedBytes = Base64.getDecoder().decode(base64String)

        BitmapFactory.decodeByteArray(decodedBytes, 0, decodedBytes.size)
    } catch (e: Exception) {
        android.util.Log.e("QRCodeDecoder", "Failed to decode QR code: ${e.message}")
        null
    }
}

