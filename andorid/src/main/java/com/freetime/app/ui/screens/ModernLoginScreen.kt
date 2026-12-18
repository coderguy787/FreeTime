package com.freetime.app.ui.screens

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import com.freetime.app.ui.components.telegram.Button
import com.freetime.app.ui.components.telegram.IconButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import com.freetime.app.R
import com.freetime.app.ui.components.CyberpunkTheme

@Composable
fun ModernLoginScreen(
    onLoginSuccess: () -> Unit,
    onForgotPassword: () -> Unit = {},
    onForgotUsername: () -> Unit = {}
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    var isLoginMode by remember { mutableStateOf(true) }
    var isLoading by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf("") }
    var loginCooldownSeconds by remember { mutableIntStateOf(0) }
    var showMascot by remember { mutableStateOf(true) }

    LaunchedEffect(loginCooldownSeconds) {
        while (loginCooldownSeconds > 0) {
            delay(1000)
            loginCooldownSeconds--
        }
    }

    // login with 2fa support
    var show2FAScreen by remember { mutableStateOf(false) }
    var twoFATempToken by remember { mutableStateOf("") }
    var twoFASetupRequired by remember { mutableStateOf(false) }
    var isSignUpFlow by remember { mutableStateOf(false) }

    val mascotScale by animateFloatAsState(
        targetValue = if (showMascot) 1f else 0.85f,
        animationSpec = spring(dampingRatio = 0.65f, stiffness = 300f)
    )

    val mascotAlpha by animateFloatAsState(
        targetValue = if (showMascot) 1f else 0.6f,
        animationSpec = tween(300)
    )

    if (show2FAScreen) {
        android.util.Log.d("FREETIME_LOGIN", "ModernLoginScreen: Showing 2FA screen, isSignUpFlow=$isSignUpFlow, setupRequired=$twoFASetupRequired")
        if (isSignUpFlow) {
            TwoFactorSetupDuringRegistrationScreen(
                tempToken = twoFATempToken,
                onSetupComplete = {
                    android.util.Log.d("FREETIME_LOGIN", "ModernLoginScreen: 2FA setup complete during signup")
                    show2FAScreen = false
                    isSignUpFlow = false
                    onLoginSuccess()
                },
                onError = { error ->
                    android.util.Log.d("FREETIME_LOGIN", "ModernLoginScreen: 2FA setup error: $error")
                    errorMessage = error
                    show2FAScreen = false
                    isSignUpFlow = false
                    showMascot = true
                    isLoading = false
                }
            )
        } else {
            TwoFactorLoginVerificationScreen(
                tempToken = twoFATempToken,
                setupRequired = twoFASetupRequired,
                onSuccess = {
                    android.util.Log.d("FREETIME_LOGIN", "ModernLoginScreen: 2FA completed successfully")
                    show2FAScreen = false
                    onLoginSuccess()
                },
                onError = { error ->
                    android.util.Log.d("FREETIME_LOGIN", "ModernLoginScreen: 2FA error: $error")
                    errorMessage = error
                    show2FAScreen = false
                    showMascot = true
                    isLoading = false
                }
            )
        }
        return
    }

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
            ),
        contentAlignment = Alignment.TopCenter
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.systemBars.union(WindowInsets.ime))
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(24.dp)
        ) {
            Spacer(modifier = Modifier.height(20.dp))

            AnimatedVisibility(
                visible = showMascot,
                enter = fadeIn(animationSpec = tween(600)) + slideInVertically(initialOffsetY = { -100 }),
                exit = fadeOut(animationSpec = tween(300))
            ) {
                Box(
                    modifier = Modifier
                        .size(200.dp)
                        .scale(mascotScale)
                        .alpha(mascotAlpha),
                    contentAlignment = Alignment.Center
                ) {
                    Image(
                        painter = painterResource(
                            id = R.drawable.freetime_logo
                        ),
                        contentDescription = stringResource(com.freetime.app.R.string.auth_freetime_logo_cd),
                        modifier = Modifier
                            .fillMaxSize()
                            .clip(RoundedCornerShape(20.dp)),
                        contentScale = ContentScale.Fit
                    )
                }
            }

            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = stringResource(com.freetime.app.R.string.auth_app_name),
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.ExtraBold,
                    color = CyberpunkTheme.PrimaryPurple,
                    fontSize = 32.sp,
                    letterSpacing = 1.5.sp
                )

                Text(
                    text = if (isLoginMode) stringResource(com.freetime.app.R.string.auth_welcome_back) else stringResource(com.freetime.app.R.string.auth_join_us),
                    style = MaterialTheme.typography.titleMedium,
                    color = CyberpunkTheme.White,
                    fontSize = 18.sp
                )

                Text(
                    text = if (isLoginMode)
                        stringResource(com.freetime.app.R.string.auth_login_subtitle)
                    else
                        stringResource(com.freetime.app.R.string.auth_signup_subtitle),
                    style = MaterialTheme.typography.bodyMedium,
                    color = CyberpunkTheme.LightGray,
                    fontSize = 14.sp
                )
            }

            if (isLoginMode) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(
                            color = Color(0xFF0F5F4F).copy(alpha = 0.2f),
                            shape = RoundedCornerShape(12.dp)
                        )
                        .border(
                            width = 1.5.dp,
                            color = CyberpunkTheme.CyberCyan.copy(alpha = 0.5f),
                            shape = RoundedCornerShape(12.dp)
                        )
                        .padding(12.dp)
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.Top,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                "",
                                fontSize = 18.sp,
                                modifier = Modifier.padding(top = 2.dp)
                            )
                            Column(
                                modifier = Modifier.weight(1f)
                            ) {
                                Text(
                                    stringResource(com.freetime.app.R.string.auth_auto_login_enabled),
                                    color = CyberpunkTheme.CyberCyan,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    stringResource(com.freetime.app.R.string.auth_auto_login_desc),
                                    color = CyberpunkTheme.LightGray,
                                    fontSize = 12.sp,
                                    lineHeight = 16.sp
                                )
                            }
                        }
                    }
                }
            }

            AnimatedContent(
                targetState = isLoginMode,
                transitionSpec = {
                    (fadeIn(animationSpec = tween(300)) +
                     slideInHorizontally { width -> if (targetState) -width else width })
                        .togetherWith(
                            fadeOut(animationSpec = tween(300)) +
                            slideOutHorizontally { width -> if (targetState) width else -width }
                        )
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(20.dp))
            ) { loginMode ->
                if (loginMode) {
                    ModernLoginCard(
                        isLoading = isLoading,
                        errorMessage = errorMessage,
                        cooldownSeconds = loginCooldownSeconds,
                        onErrorClear = { errorMessage = "" },
                        onForgotPassword = onForgotPassword,
                        onForgotUsername = onForgotUsername,
                        onLoginClick = { username, password, rememberMe, force ->
                            showMascot = false
                            isLoading = true
                            scope.launch {
                                performLogin(
                                    username = username,
                                    password = password,
                                    context = context,
                                    force = force,
                                    onSuccess = {
                                        android.util.Log.d("FREETIME_LOGIN", "ModernLoginScreen: Login successful, calling onLoginSuccess")
                                        onLoginSuccess()
                                    },
                                    on2FARequired = { tempToken, setupRequired ->
                                        android.util.Log.d("FREETIME_LOGIN", "ModernLoginScreen: 2FA required, transitioning to 2FA screen")
                                        isLoading = false
                                        twoFATempToken = tempToken
                                        twoFASetupRequired = setupRequired
                                        show2FAScreen = true
                                    },
                                    onError = { error ->
                                        android.util.Log.d("FREETIME_LOGIN", "ModernLoginScreen: Login error: $error")
                                        errorMessage = error
                                        isLoading = false
                                        showMascot = true
                                    },
                                    onRateLimited = { seconds ->
                                        if (seconds > loginCooldownSeconds) {
                                            loginCooldownSeconds = seconds
                                        }
                                    },
                                    setLoading = { isLoading = it }
                                )
                            }
                        }
                    )
                } else {
                    ModernSignUpCard(
                        isLoading = isLoading,
                        errorMessage = errorMessage,
                        onErrorClear = { errorMessage = "" },
                        onSignUpClick = { username, email, displayName, password ->
                            if (username == "__ERROR__") {
                                errorMessage = email
                                return@ModernSignUpCard
                            }
                            showMascot = false
                            isLoading = true
                            errorMessage = ""
                            scope.launch {
                                performSignUp(
                                    username = username,
                                    email = email,
                                    displayName = displayName,
                                    password = password,
                                    context = context,
                                    on2FASetupRequired = { tempToken, userId ->
                                        android.util.Log.d("FREETIME_LOGIN", "ModernLoginScreen: 2FA setup required during signup")
                                        isLoading = false
                                        twoFATempToken = tempToken
                                        twoFASetupRequired = true
                                        isSignUpFlow = true
                                        show2FAScreen = true
                                    },
                                    onError = { error ->
                                        android.util.Log.d("FREETIME_LOGIN", "ModernLoginScreen: Signup error: $error")
                                        errorMessage = error
                                        isLoading = false
                                        showMascot = true
                                    },
                                    setLoading = { isLoading = it }
                                )
                            }
                        }
                    )
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 16.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (isLoginMode)
                        stringResource(com.freetime.app.R.string.auth_dont_have_account)
                    else
                        stringResource(com.freetime.app.R.string.auth_already_have_account),
                    color = CyberpunkTheme.LightGray,
                    fontSize = 14.sp
                )

                Text(
                    text = if (isLoginMode) stringResource(com.freetime.app.R.string.auth_sign_up) else stringResource(com.freetime.app.R.string.auth_log_in_link),
                    color = CyberpunkTheme.PrimaryPurple,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.clickable {
                        errorMessage = ""
                        isLoginMode = !isLoginMode
                    }
                )
            }

            Spacer(modifier = Modifier.height(20.dp))
        }
    }
}

@Composable
fun ModernLoginCard(
    isLoading: Boolean,
    errorMessage: String,
    cooldownSeconds: Int = 0,
    onErrorClear: () -> Unit,
    onForgotPassword: () -> Unit = {},
    onForgotUsername: () -> Unit = {},
    onLoginClick: (username: String, password: String, rememberMe: Boolean, force: Boolean) -> Unit
) {
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var showPassword by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(
                color = Color(0xFF1A1A2E),
                shape = RoundedCornerShape(20.dp)
            )
            .border(
                width = 1.5.dp,
                color = CyberpunkTheme.PrimaryPurple.copy(alpha = 0.3f),
                shape = RoundedCornerShape(20.dp)
            )
            .padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        if (errorMessage.isNotEmpty()) {
            ModernErrorBox(message = errorMessage, onDismiss = onErrorClear)
        }

        if (cooldownSeconds > 0) {
            Text(
                text = stringResource(com.freetime.app.R.string.auth_login_paused_format, cooldownSeconds),
                color = CyberpunkTheme.CyberCyan,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold
            )
        }

        ModernTextInput(
            value = username,
            onValueChange = { username = it },
            label = stringResource(com.freetime.app.R.string.auth_username),
            placeholder = stringResource(com.freetime.app.R.string.auth_enter_username),
            icon = Icons.Default.Person,
            enabled = !isLoading && cooldownSeconds <= 0
        )

        ModernTextInput(
            value = password,
            onValueChange = { password = it },
            label = stringResource(com.freetime.app.R.string.auth_password),
            placeholder = stringResource(com.freetime.app.R.string.auth_enter_password),
            icon = Icons.Default.Lock,
            isPassword = true,
            showPassword = showPassword,
            onShowPasswordToggle = { showPassword = !showPassword },
            enabled = !isLoading && cooldownSeconds <= 0
        )

        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = stringResource(com.freetime.app.R.string.auth_forgot_password),
                color = Color(0xFFFF69B4),
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                textDecoration = TextDecoration.Underline,
                modifier = Modifier.clickable(enabled = !isLoading) { onForgotPassword() }
            )

            Text(
                text = stringResource(com.freetime.app.R.string.auth_forgot_username),
                color = Color(0xFFFF69B4),
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                textDecoration = TextDecoration.Underline,
                modifier = Modifier.clickable(enabled = !isLoading) { onForgotUsername() }
            )
        }

        ModernActionButton(
            text = stringResource(com.freetime.app.R.string.auth_log_in_button),
            isLoading = isLoading,
            enabled = cooldownSeconds <= 0,
            onClick = { onLoginClick(username, password, true, true) },
            modifier = Modifier.fillMaxWidth()
        )
    }
}

@Composable
fun ModernSignUpCard(
    isLoading: Boolean,
    errorMessage: String,
    onErrorClear: () -> Unit,
    onSignUpClick: (username: String, email: String, displayName: String, password: String) -> Unit
) {
    var username by remember { mutableStateOf("") }
    var email by remember { mutableStateOf("") }
    var displayName by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var confirmPassword by remember { mutableStateOf("") }
    var showPassword by remember { mutableStateOf(false) }
    var acceptedTerms by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(
                color = Color(0xFF1A1A2E),
                shape = RoundedCornerShape(20.dp)
            )
            .border(
                width = 1.5.dp,
                color = CyberpunkTheme.PrimaryPurple.copy(alpha = 0.3f),
                shape = RoundedCornerShape(20.dp)
            )
            .padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        if (errorMessage.isNotEmpty()) {
            ModernErrorBox(message = errorMessage, onDismiss = onErrorClear)
        }

        ModernTextInput(
            value = username,
            onValueChange = { username = it },
            label = stringResource(com.freetime.app.R.string.auth_username),
            placeholder = stringResource(com.freetime.app.R.string.auth_choose_username),
            icon = Icons.Default.Person,
            enabled = !isLoading
        )

        ModernTextInput(
            value = email,
            onValueChange = { email = it },
            label = stringResource(com.freetime.app.R.string.auth_email),
            placeholder = stringResource(com.freetime.app.R.string.auth_email_example_placeholder),
            icon = Icons.Default.Email,
            enabled = !isLoading
        )

        ModernTextInput(
            value = displayName,
            onValueChange = { displayName = it },
            label = stringResource(com.freetime.app.R.string.auth_display_name),
            placeholder = stringResource(com.freetime.app.R.string.auth_display_name_hint),
            icon = Icons.Default.Person,
            enabled = !isLoading
        )

        ModernTextInput(
            value = password,
            onValueChange = { password = it },
            label = stringResource(com.freetime.app.R.string.auth_password),
            placeholder = stringResource(com.freetime.app.R.string.auth_create_strong_password),
            icon = Icons.Default.Lock,
            isPassword = true,
            showPassword = showPassword,
            onShowPasswordToggle = { showPassword = !showPassword },
            enabled = !isLoading
        )

        ModernTextInput(
            value = confirmPassword,
            onValueChange = { confirmPassword = it },
            label = stringResource(com.freetime.app.R.string.auth_confirm_password),
            placeholder = stringResource(com.freetime.app.R.string.auth_reenter_password),
            icon = Icons.Default.Lock,
            isPassword = true,
            showPassword = showPassword,
            onShowPasswordToggle = { showPassword = !showPassword },
            enabled = !isLoading
        )

        val context = LocalContext.current
        Row(
            modifier = Modifier
                .fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Checkbox(
                checked = acceptedTerms,
                onCheckedChange = { acceptedTerms = it },
                modifier = Modifier.size(20.dp),
                colors = CheckboxDefaults.colors(
                    checkedColor = CyberpunkTheme.PrimaryPurple,
                    uncheckedColor = CyberpunkTheme.DarkGray
                )
            )
            ClickableTermsText(context = context)
        }

        ModernActionButton(
            text = stringResource(com.freetime.app.R.string.auth_create_account),
            isLoading = isLoading,
            onClick = {
                val validationError = when {
                    username.isBlank() -> context.getString(com.freetime.app.R.string.auth_username_required)
                    username.length < 3 -> context.getString(com.freetime.app.R.string.auth_username_min3)
                    !username.matches(Regex("^[a-zA-Z0-9_]+$")) -> context.getString(com.freetime.app.R.string.auth_username_chars_only)
                    email.isBlank() -> context.getString(com.freetime.app.R.string.auth_email_required)
                    !email.contains("@") || !email.contains(".") -> context.getString(com.freetime.app.R.string.auth_invalid_email)
                    displayName.isBlank() -> context.getString(com.freetime.app.R.string.auth_display_name_required)
                    password.isBlank() -> context.getString(com.freetime.app.R.string.auth_password_required)
                    password.length < 8 -> context.getString(com.freetime.app.R.string.auth_password_min8)
                    !password.contains(Regex("[A-Za-z]")) -> context.getString(com.freetime.app.R.string.auth_password_needs_letters)
                    !password.contains(Regex("[0-9]")) -> context.getString(com.freetime.app.R.string.auth_password_needs_numbers)
                    !password.contains(Regex("[@\$%^&*!]")) -> context.getString(com.freetime.app.R.string.auth_password_needs_special)
                    confirmPassword.isBlank() -> context.getString(com.freetime.app.R.string.auth_please_confirm_password)
                    password != confirmPassword -> context.getString(com.freetime.app.R.string.auth_passwords_dont_match)
                    !acceptedTerms -> context.getString(com.freetime.app.R.string.auth_must_accept_terms)
                    else -> null
                }
                if (validationError != null) {
                    onErrorClear()
                    onSignUpClick("__ERROR__", validationError, "", "")
                } else {
                    onSignUpClick(username.trim(), email.trim(), displayName.trim(), password)
                }
            },
            enabled = acceptedTerms,
            modifier = Modifier.fillMaxWidth()
        )
    }
}

@Composable
fun ModernTextInput(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    placeholder: String,
    icon: ImageVector,
    isPassword: Boolean = false,
    showPassword: Boolean = false,
    onShowPasswordToggle: () -> Unit = {},
    enabled: Boolean = true
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text(
            label,
            color = CyberpunkTheme.PrimaryPurple,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 0.5.sp
        )

        OutlinedTextField(
            value = value,
            onValueChange = onValueChange,
            placeholder = { Text(placeholder, color = CyberpunkTheme.GhostGray) },
            leadingIcon = { Icon(icon, null, tint = CyberpunkTheme.PrimaryPurple) },
            trailingIcon = if (isPassword) {
                {
                    IconButton(onClick = onShowPasswordToggle, modifier = Modifier.size(20.dp)) {
                        Icon(
                            if (showPassword) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                            null,
                            tint = CyberpunkTheme.PrimaryPurple,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            } else null,
            visualTransformation = if (isPassword && !showPassword)
                PasswordVisualTransformation() else VisualTransformation.None,
            enabled = enabled,
            modifier = Modifier
                .fillMaxWidth()
                .height(56.dp)
                .border(
                    width = 1.5.dp,
                    color = CyberpunkTheme.PrimaryPurple.copy(alpha = 0.3f),
                    shape = RoundedCornerShape(12.dp)
                ),
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = CyberpunkTheme.CyberCyan,
                focusedTextColor = CyberpunkTheme.White,
                unfocusedTextColor = CyberpunkTheme.White,
                unfocusedBorderColor = CyberpunkTheme.DarkGray,
                cursorColor = CyberpunkTheme.CyberCyan,
                focusedContainerColor = Color(0xFF0F0F1E),
                unfocusedContainerColor = Color(0xFF0F0F1E)
            ),
            shape = RoundedCornerShape(12.dp)
        )
    }
}

@Composable
fun ModernActionButton(
    text: String,
    isLoading: Boolean = false,
    enabled: Boolean = true,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Button(
        onClick = onClick,
        enabled = enabled && !isLoading,
        modifier = modifier
            .height(56.dp)
            .border(
                width = 2.dp,
                color = CyberpunkTheme.CyberCyan,
                shape = RoundedCornerShape(12.dp)
            ),
        colors = ButtonDefaults.buttonColors(
            containerColor = CyberpunkTheme.PrimaryPurple,
            contentColor = CyberpunkTheme.White,
            disabledContainerColor = CyberpunkTheme.DarkGray.copy(alpha = 0.5f)
        ),
        shape = RoundedCornerShape(12.dp),
        elevation = ButtonDefaults.buttonElevation(
            defaultElevation = 12.dp,
            pressedElevation = 16.dp
        )
    ) {
        if (isLoading) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(20.dp),
                    color = CyberpunkTheme.White,
                    strokeWidth = 2.dp
                )
                Text(
                    stringResource(com.freetime.app.R.string.auth_loading),
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.sp,
                    fontSize = 15.sp
                )
            }
        } else {
            Text(
                text,
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.5.sp,
                fontSize = 15.sp
            )
        }
    }
}

@Composable
fun ModernErrorBox(
    message: String,
    onDismiss: () -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .background(
                color = Color(0xFFFF00FF).copy(alpha = 0.15f),
                shape = RoundedCornerShape(12.dp)
            )
            .border(
                width = 1.5.dp,
                color = Color(0xFFFF00FF).copy(alpha = 0.5f),
                shape = RoundedCornerShape(12.dp)
            )
            .padding(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(message, color = Color(0xFFFF00FF), fontSize = 13.sp, modifier = Modifier.weight(1f))
            IconButton(onClick = onDismiss, modifier = Modifier.size(24.dp)) {
                Icon(
                    Icons.Default.Close,
                    null,
                    tint = Color(0xFFFF00FF),
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}
@Composable
fun ClickableTermsText(context: Context) {
    val termsUrl = "https://freetime-official.org/terms"

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Text(stringResource(com.freetime.app.R.string.auth_i_agree_to), color = CyberpunkTheme.LightGray, fontSize = 13.sp)
        Text(
            text = stringResource(com.freetime.app.R.string.auth_terms_and_privacy),
            color = Color(0xFFFF69B4),
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            textDecoration = TextDecoration.Underline,
            modifier = Modifier
                .clickable {
                    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(termsUrl))
                    context.startActivity(intent)
                }
        )
    }
}

suspend fun performLogin(
    username: String,
    password: String,
    context: Context,
    force: Boolean = false,
    onSuccess: () -> Unit,
    on2FARequired: (tempToken: String, setupRequired: Boolean) -> Unit,
    onError: (error: String) -> Unit,
    onRateLimited: (seconds: Int) -> Unit = {},
    setLoading: (Boolean) -> Unit
) {
    try {
        setLoading(true)

        val connectivityManager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? android.net.ConnectivityManager
        val activeNetwork = connectivityManager?.activeNetwork
        val networkCapabilities = connectivityManager?.getNetworkCapabilities(activeNetwork)
        val hasInternet = networkCapabilities?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
        if (!hasInternet) {
            android.util.Log.e("FREETIME_LOGIN", "No internet connectivity detected")
            setLoading(false)
            onError(context.getString(com.freetime.app.R.string.auth_no_internet))
            return
        }
        android.util.Log.d("FREETIME_LOGIN", "Network connectivity confirmed")

        val api = com.freetime.app.data.network.ApiClient.getInstance()
        val prefs = com.freetime.app.data.local.SharedPreferencesHelper(context)

        val sessionManager = com.freetime.app.services.SessionManager(context)
        val deviceId = sessionManager.getDeviceId()
        val deviceInfo = sessionManager.getDeviceInfo()

        android.util.Log.d("FREETIME_LOGIN", "Device ID: $deviceId")
        android.util.Log.d("FREETIME_LOGIN", "Device: ${deviceInfo.optString("deviceName")}")

        val serverUrl = com.freetime.app.data.network.ApiClient.getBaseUrl()
        android.util.Log.d("FREETIME_LOGIN", "Connecting to: $serverUrl")

        val loginRequest = com.freetime.app.data.network.LoginRequest(
            username = username,
            password = password,
            deviceId = deviceId,
            force = force,
            deviceInfo = com.freetime.app.data.network.DeviceInfo(
                platform = deviceInfo.optString("platform"),
                deviceName = deviceInfo.optString("deviceName"),
                osVersion = deviceInfo.optString("osVersion"),
                appVersion = deviceInfo.optString("appVersion"),
                androidId = deviceInfo.optString("androidId"),
                buildId = deviceInfo.optString("buildId")
            )
        )

        val response = try {
            api.login(loginRequest)
        } catch (e: java.net.UnknownHostException) {
            android.util.Log.e("FREETIME_LOGIN", "DNS Resolution Failed: Cannot find server at $serverUrl")
            setLoading(false)
            onError(context.getString(com.freetime.app.R.string.auth_cannot_reach_server_dns))
            return
        } catch (e: java.net.ConnectException) {
            android.util.Log.e("FREETIME_LOGIN", "Connection Refused: Server not responding at $serverUrl")
            setLoading(false)
            onError(context.getString(com.freetime.app.R.string.auth_server_not_responding))
            return
        } catch (e: java.net.SocketTimeoutException) {
            android.util.Log.e("FREETIME_LOGIN", "Connection Timeout: Server took too long to respond")
            setLoading(false)
            onError(context.getString(com.freetime.app.R.string.auth_server_timeout))
            return
        } catch (e: javax.net.ssl.SSLException) {
            android.util.Log.e("FREETIME_LOGIN", "SSL Error: ${e.message}")
            setLoading(false)
            onError(context.getString(com.freetime.app.R.string.auth_ssl_error))
            return
        } catch (e: java.io.IOException) {
            android.util.Log.e("FREETIME_LOGIN", "Network Error: ${e.message}")
            setLoading(false)
            onError(context.getString(com.freetime.app.R.string.auth_network_error_format, e.message ?: context.getString(com.freetime.app.R.string.auth_connection_failed)))
            return
        } catch (e: Exception) {
            android.util.Log.e("FREETIME_LOGIN", "Unexpected error: ${e.javaClass.simpleName}: ${e.message}")
            setLoading(false)
            onError(context.getString(com.freetime.app.R.string.auth_unexpected_error_format, e.message ?: context.getString(com.freetime.app.R.string.auth_unknown_error)))
            return
        }

        if (!response.isSuccessful) {
            val errorBody = response.errorBody()?.string() ?: "{}"
            android.util.Log.e("FREETIME_LOGIN", "Login failed (HTTP ${response.code()}): $errorBody")
            setLoading(false)

            val errorMsg = try {
                val json = org.json.JSONObject(errorBody)
                val rawError = json.optString("error", "")
                val fallbackMessage = json.optString("message", "")
                val errorCode = json.optString("code", "")
                val retryAfter = json.optInt("retryAfter", 0)
                if (retryAfter > 0) {
                    onRateLimited(retryAfter)
                }
                when {
                    errorCode == "CONCURRENT_LOGIN" || rawError == "CONCURRENT_LOGIN" -> context.getString(com.freetime.app.R.string.auth_account_already_in_use)
                    rawError.isNotBlank() -> rawError
                    fallbackMessage.isNotBlank() -> fallbackMessage
                    else -> context.getString(com.freetime.app.R.string.auth_login_failed_check_credentials)
                }
            } catch (e: Exception) {
                context.getString(com.freetime.app.R.string.auth_login_failed_check_credentials)
            }

            onError(errorMsg)
            return
        }

        val loginResponse = response.body() ?: run {
            setLoading(false)
            onError(context.getString(com.freetime.app.R.string.auth_invalid_server_response))
            return
        }

        if (loginResponse.requiresTwoFactor) {
            android.util.Log.d("FREETIME_LOGIN", "2FA required")
            setLoading(false)
            on2FARequired(
                loginResponse.tempToken ?: "",
                loginResponse.setupRequired
            )
            return
        }

        val token = loginResponse.token ?: run {
            setLoading(false)
            onError(context.getString(com.freetime.app.R.string.auth_no_token_received))
            return
        }

        val userId = loginResponse.user?.userId
            ?: loginResponse.userId
            ?: loginResponse.user?._id
            ?: username

        val sessionId = loginResponse.sessionId ?: ""
        sessionManager.saveSession(sessionId, deviceId, token)

        prefs.saveRememberMeToken(token, userId, username)
        android.util.Log.d("FREETIME_LOGIN", "30-day auto-login token saved for user: $userId")
        android.util.Log.d("FREETIME_LOGIN", " User will stay logged in for 30 days - no password required on app restart")

        prefs.saveAuthData(
            token = token,
            userId = userId,
            username = username,
            deviceId = deviceId
        )
        android.util.Log.d("FREETIME_LOGIN", "Session token saved - API calls will now work")

        prefs.saveBoolean("show_remember_me_info", true)

        setLoading(false)
        android.util.Log.d("FREETIME_LOGIN", "Login successful - auto-login enabled for 30 days")
        onSuccess()

    } catch (e: Exception) {
        android.util.Log.e("FREETIME_LOGIN", "Login exception: ${e.message}", e)
        setLoading(false)
        onError(context.getString(com.freetime.app.R.string.auth_login_error_format, e.message ?: context.getString(com.freetime.app.R.string.auth_unknown_error)))
    }
}
