package com.freetime.app.ui.screens

import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import com.freetime.app.ui.components.telegram.Button
import com.freetime.app.ui.components.telegram.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.freetime.app.data.models.VerifyLoginTotpRequest
import com.freetime.app.data.network.ApiClient
import com.freetime.app.data.network.RecoverRequest
import com.freetime.app.data.network.ResetPasswordRequest
import com.google.gson.Gson
import kotlinx.coroutines.launch

// empty placeholder screens
@Composable
fun HomeScreen(
    _onLogoutClick: () -> Unit = {},
    modifier: Modifier = Modifier,
    _onNavigateToChat: (String) -> Unit = {},
    _onNavigateToContacts: () -> Unit = {},
    _onNavigateToSettings: () -> Unit = {}
) {
}

@Composable
fun ChatScreen(
    _conversationId: String = "",
    _participantName: String = "",
    _onBackClick: () -> Unit = {},
    _recipientName: String = ""
) {
}

@Composable
fun ContactsScreen(
    modifier: Modifier = Modifier,
    _onNavigateToChat: (String) -> Unit = {},
    _onContactClick: (String) -> Unit = {}
) {
}

@Composable
fun SettingsScreen(
    _onLogoutClick: () -> Unit = {},
    modifier: Modifier = Modifier,
    _onBackClick: () -> Unit = {}
) {
}

@Composable
fun FriendRequestsScreen(
    modifier: Modifier = Modifier,
    _onFriendRequestsClick: (String) -> Unit = {},
    _onBackClick: () -> Unit = {}
) {
}

@Composable
fun TwoFactorSetupScreen(
    _onSetupComplete: () -> Unit = {},
    modifier: Modifier = Modifier
) {
}

@Composable
fun RoomAdminPanel(
    modifier: Modifier = Modifier
) {
}

@Deprecated("Use RoomAdminPanel")
@Composable
fun ChannelAdminPanel(
    modifier: Modifier = Modifier
) = RoomAdminPanel(modifier)

@Composable
fun ForgotPasswordScreen(
    mode: String = "password",
    onBack: () -> Unit = {},
    onDone: () -> Unit = {}
) {
    val isUsernameMode = mode == "username"
    val title = if (isUsernameMode) "Forgot Username" else "Forgot Password"
    val scope = rememberCoroutineScope()
    val api = remember { ApiClient.getInstance() }

    var email by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var newPassword by remember { mutableStateOf("") }
    // email -> code -> (password for reset | done for username) -> done
    var stage by remember { mutableStateOf("email") }
    var tempToken by remember { mutableStateOf("") }
    var sessionToken by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var result by remember { mutableStateOf("") }
    var showSupportDialog by remember { mutableStateOf(false) }

    fun unsupportedAccount(raw: String, status: Int): Boolean =
        raw.contains("error852456", ignoreCase = true) ||
            raw.contains("contactSupport", ignoreCase = true) ||
            raw.contains("Two-factor authentication is not enabled", ignoreCase = true) ||
            (status == 403 && raw.contains("two-factor", ignoreCase = true))

    fun errorText(raw: String, status: Int): String {
        if (raw.isNotBlank()) {
            try {
                @Suppress("UNCHECKED_CAST")
                val body = Gson().fromJson(raw, Map::class.java) as? Map<String, Any?>
                val message = body?.get("error") as? String ?: body?.get("message") as? String
                if (!message.isNullOrBlank()) return message
            } catch (_: Exception) {
            }
            return raw
        }
        return "Request failed (HTTP $status)."
    }

    fun startRecovery() {
        if (!android.util.Patterns.EMAIL_ADDRESS.matcher(email.trim()).matches()) {
            error = "Enter a valid email address."
            return
        }
        busy = true
        error = ""
        scope.launch {
            try {
                val response = api.recoverAccount(RecoverRequest(email.trim()))
                val body = response.body()
                if (!response.isSuccessful || body == null) {
                    val raw = try {
                        response.errorBody()?.string().orEmpty()
                    } catch (_: Exception) {
                        ""
                    }
                    if (unsupportedAccount(raw, response.code())) {
                        showSupportDialog = true
                    } else {
                        error = errorText(raw, response.code())
                    }
                    return@launch
                }
                if (body.requiresTwoFactor || !body.tempToken.isNullOrBlank()) {
                    tempToken = body.tempToken.orEmpty()
                    stage = "code"
                } else {
                    result = body.message.ifBlank { "If that address is registered, check your email." }
                    stage = "done"
                }
            } catch (e: Exception) {
                error = "Network error: ${e.localizedMessage ?: "Connection failed"}"
            } finally {
                busy = false
            }
        }
    }

    fun verifyCode() {
        if (code.isBlank()) {
            error = "Enter the code from your authenticator app (a backup code also works)."
            return
        }
        busy = true
        error = ""
        scope.launch {
            try {
                val response = api.verifyRecoveryTotp(
                    "Bearer $tempToken",
                    VerifyLoginTotpRequest(totpCode = code.trim(), rememberMe = false, force = true)
                )
                val body = response.body()
                if (!response.isSuccessful || body == null) {
                    val raw = try {
                        response.errorBody()?.string().orEmpty()
                    } catch (_: Exception) {
                        ""
                    }
                    error = errorText(raw, response.code())
                    return@launch
                }
                sessionToken = body.token.orEmpty()
                if (sessionToken.isBlank()) {
                    error = "The server did not return a session token. Please try again."
                    return@launch
                }
                if (isUsernameMode) {
                    val username = body.user?.username.orEmpty()
                    result = if (username.isNotBlank()) {
                        "Your username is: $username"
                    } else {
                        "Your username could not be retrieved. Please contact support."
                    }
                    stage = "done"
                } else {
                    stage = "password"
                }
            } catch (e: Exception) {
                error = "Network error: ${e.localizedMessage ?: "Connection failed"}"
            } finally {
                busy = false
            }
        }
    }

    fun resetPassword() {
        if (newPassword.length !in 5..15) {
            error = "Choose a password between 5 and 15 characters."
            return
        }
        busy = true
        error = ""
        scope.launch {
            try {
                val response = api.resetPassword(
                    "Bearer $sessionToken",
                    ResetPasswordRequest(newPassword)
                )
                val body = response.body()
                if (!response.isSuccessful || body == null) {
                    val raw = try {
                        response.errorBody()?.string().orEmpty()
                    } catch (_: Exception) {
                        ""
                    }
                    error = errorText(raw, response.code())
                    return@launch
                }
                result = body.message.ifBlank { "Your password has been updated. You can now log in." }
                stage = "done"
            } catch (e: Exception) {
                error = "Network error: ${e.localizedMessage ?: "Connection failed"}"
            } finally {
                busy = false
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text(text = title, fontSize = 24.sp, textAlign = TextAlign.Center)
        Spacer(modifier = Modifier.height(16.dp))
        val prompt = when (stage) {
            "code" -> "Enter the 6-digit code from your authenticator app, or a backup code."
            "password" -> "Choose a new password for your account."
            "done" -> result
            else -> if (isUsernameMode) {
                "Enter your email to recover your username"
            } else {
                "Enter your email to reset your password"
            }
        }
        Text(text = prompt, textAlign = TextAlign.Center)
        Spacer(modifier = Modifier.height(24.dp))

        when (stage) {
            "email" -> OutlinedTextField(
                value = email,
                onValueChange = { email = it },
                label = { Text("Email") },
                singleLine = true,
                enabled = !busy,
                modifier = Modifier.fillMaxWidth()
            )
            "code" -> OutlinedTextField(
                value = code,
                onValueChange = { code = it },
                label = { Text("Authenticator code") },
                singleLine = true,
                enabled = !busy,
                modifier = Modifier.fillMaxWidth()
            )
            "password" -> OutlinedTextField(
                value = newPassword,
                onValueChange = { newPassword = it },
                label = { Text("New password") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                enabled = !busy,
                modifier = Modifier.fillMaxWidth()
            )
        }

        if (error.isNotBlank()) {
            Spacer(modifier = Modifier.height(12.dp))
            Text(text = error, color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center)
        }
        if (busy) {
            Spacer(modifier = Modifier.height(12.dp))
            CircularProgressIndicator()
        }

        Spacer(modifier = Modifier.height(24.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly
        ) {
            TextButton(onClick = {
                if (stage == "email") onBack() else {
                    stage = "email"
                    error = ""
                }
            }) { Text("Back") }
            when (stage) {
                "email" -> Button(onClick = { startRecovery() }, enabled = !busy) { Text("Continue") }
                "code" -> Button(onClick = { verifyCode() }, enabled = !busy) { Text("Verify") }
                "password" -> Button(onClick = { resetPassword() }, enabled = !busy) { Text("Change password") }
                else -> Button(onClick = onDone) { Text("Back to login") }
            }
        }
    }

    if (showSupportDialog) {
        AlertDialog(
            onDismissRequest = { showSupportDialog = false },
            title = { Text("Recovery unavailable") },
            text = { Text("Contact the FreeTime support saying the following error code: error852456") },
            confirmButton = {
                TextButton(onClick = { showSupportDialog = false }) { Text("OK") }
            }
        )
    }
}