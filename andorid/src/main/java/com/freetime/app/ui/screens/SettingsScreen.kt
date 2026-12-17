@file:Suppress("UNUSED_VARIABLE", "DEPRECATION")

package com.freetime.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import com.freetime.app.ui.components.telegram.Button
import com.freetime.app.ui.components.telegram.ElevatedButton
import com.freetime.app.ui.components.telegram.OutlinedButton
import com.freetime.app.ui.components.telegram.TextButton
import com.freetime.app.ui.components.telegram.IconButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.layout.ContentScale
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.freetime.app.data.local.DeviceSyncManager
import com.freetime.app.ui.components.AvatarCropDialog
import com.freetime.app.ui.components.CyberpunkTheme
import com.freetime.app.api.FreeTimeApiService
import com.freetime.app.api.FriendRequest
import com.freetime.app.api.UserProfile
import com.freetime.app.api.OnlineStatus
import com.freetime.app.api.AdminStats
import com.freetime.app.api.AdminUserInfo
import com.freetime.app.services.ServerStatusManager
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.BorderStroke
import androidx.compose.ui.res.stringResource
import com.freetime.app.ui.utils.AppLanguage
import com.freetime.app.ui.utils.LocalizationManager
import coil.compose.AsyncImage
import coil.request.ImageRequest

@Composable
@androidx.compose.runtime.NonRestartableComposable
fun SettingsScreenEnhanced(
    onLogoutClick: () -> Unit = {},
    onBackClick: () -> Unit = {}
) {
    var notificationsEnabled by remember { mutableStateOf(true) }
    var darkModeEnabled by remember { mutableStateOf(true) }
    var encryptionEnabled by remember { mutableStateOf(true) }
    var showHelpDialog by remember { mutableStateOf(false) }
    var selectedTab by remember { mutableStateOf("PERSONALIZE") }
    val context = LocalContext.current
    val prefs = remember { com.freetime.app.data.local.SharedPreferencesHelper(context) }
    val apiService = remember { FreeTimeApiService(context) }

    // in-app admin panel: only visible to ADMIN-role accounts
    var isUserAdmin by remember { mutableStateOf(false) }

    // app settings
    LaunchedEffect(Unit) {
        darkModeEnabled = prefs.isDarkModeEnabled()
        try {
            apiService.getCurrentUserProfile().onSuccess { profile ->
                isUserAdmin = profile.role?.equals("ADMIN", ignoreCase = true) == true
            }
        } catch (e: Exception) {
            Log.d("SettingsScreen", "Admin role check failed: ${e.message}")
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(if (darkModeEnabled) Color(0xFF0A0A0A) else Color(0xFFF0F0F0))
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(56.dp)
                    .background(if (darkModeEnabled) Color(0xFF1A1A1A) else Color(0xFFF5F5F5)),
                color = Color.Transparent
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(
                        onClick = onBackClick,
                        modifier = Modifier.size(32.dp)
                    ) {
                        Icon(
                            Icons.Filled.ArrowBack,
                            contentDescription = "Back",
                            tint = if (darkModeEnabled) CyberpunkTheme.White else Color.Black,
                            modifier = Modifier.size(20.dp)
                        )
                    }

                    Text(
                        stringResource(com.freetime.app.R.string.settings),
                        style = MaterialTheme.typography.headlineSmall.copy(
                            fontSize = 18.sp,
                            fontWeight = FontWeight.SemiBold
                        ),
                        color = if (darkModeEnabled) CyberpunkTheme.White else Color.Black,
                        modifier = Modifier.weight(1f)
                    )

                    IconButton(
                        onClick = { showHelpDialog = true },
                        modifier = Modifier.size(32.dp)
                    ) {
                        Icon(
                            Icons.Filled.Settings,
                            contentDescription = "Settings",
                            tint = CyberpunkTheme.PrimaryPurple,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }

            if (showHelpDialog) {
                AlertDialog(
                    onDismissRequest = { showHelpDialog = false },
                    title = { Text("FreeTime Settings Help", color = CyberpunkTheme.White, fontWeight = FontWeight.Bold) },
                    text = {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("• PERSONALIZE — theme, font size, accent color", color = CyberpunkTheme.LightGray, fontSize = 13.sp)
                            Text("• ACCOUNT — username, display name, bio, avatar", color = CyberpunkTheme.LightGray, fontSize = 13.sp)
                            Text("• PRIVACY — who can message you and see your profile", color = CyberpunkTheme.LightGray, fontSize = 13.sp)
                            Text("• NOTIFICATIONS — push notification preferences", color = CyberpunkTheme.LightGray, fontSize = 13.sp)
                            Text("• PERMISSIONS — check and fix app permissions for calls, camera, and notifications", color = CyberpunkTheme.LightGray, fontSize = 13.sp)
                            Text("• SECURITY — change password, 2FA, account deletion", color = CyberpunkTheme.LightGray, fontSize = 13.sp)
                            if (isUserAdmin) {
                                Text("• ADMIN — in-app admin panel: platform stats and user management", color = CyberpunkTheme.LightGray, fontSize = 13.sp)
                            }
                            Text("• ABOUT — app version and legal information", color = CyberpunkTheme.LightGray, fontSize = 13.sp)
                        }
                    },
                    confirmButton = {
                        TextButton(onClick = { showHelpDialog = false }) {
                            Text("Got it", color = CyberpunkTheme.PrimaryPurple)
                        }
                    },
                    containerColor = Color(0xFF1A1A2E),
                    titleContentColor = CyberpunkTheme.White,
                    textContentColor = CyberpunkTheme.LightGray
                )
            }

            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .background(if (darkModeEnabled) Color(0xFF151515).copy(alpha = 0.8f) else Color(0xFFEEEEEE)),
                color = Color.Transparent
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val adminTabs = if (isUserAdmin) listOf("ADMIN") else emptyList()
                    (listOf("PERSONALIZE", "ACCOUNT", "PRIVACY", "NOTIFICATIONS", "PERMISSIONS", "SECURITY", "SYNC", "ABOUT", "SHARE") + adminTabs).forEach { tab ->
                        Surface(
                            modifier = Modifier
                                .height(40.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { selectedTab = tab }
                                .border(
                                    width = if (selectedTab == tab) 2.dp else 1.dp,
                                    color = if (selectedTab == tab) CyberpunkTheme.PrimaryPurple else CyberpunkTheme.MediumGray.copy(
                                        alpha = 0.3f
                                    ),
                                    shape = RoundedCornerShape(8.dp)
                                ),
                            color = if (selectedTab == tab) CyberpunkTheme.PrimaryPurple.copy(alpha = 0.2f) else Color.Transparent
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxHeight()
                                    .padding(horizontal = 16.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    tab,
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                        letterSpacing = 0.5.sp
                                    ),
                                    color = if (selectedTab == tab) CyberpunkTheme.PrimaryPurple else CyberpunkTheme.LightGray
                                )
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            when (selectedTab) {
                "PERSONALIZE" -> PersonalizationContent()
                "ACCOUNT" -> AccountSettingsContent(
                    notificationsEnabled = notificationsEnabled,
                    onNotificationsChange = { notificationsEnabled = it }
                )
                "PRIVACY" -> PrivacySettingsContent()
                "NOTIFICATIONS" -> NotificationsContent()
                "PERMISSIONS" -> PermissionsContent()
                "SECURITY" -> SecuritySettingsContent(
                    onLogoutClick = onLogoutClick
                )
                "SYNC" -> SyncSettingsContent()
                "ADMIN" -> AdminPanelContent()
                "ABOUT" -> AboutContent()
                "SHARE" -> ShareContent(context)
            }
        }
    }
}

@Composable
fun PersonalizationContent() {
    val context = LocalContext.current
    val prefs = remember { com.freetime.app.data.local.SharedPreferencesHelper(context) }

    var fontSizeIndex by remember { mutableStateOf(1) }
    var animationSpeedIndex by remember { mutableStateOf(1) }
    var selectedLanguageIndex by remember { mutableStateOf(LocalizationManager.getLanguage(context).ordinal) }

    LaunchedEffect(Unit) {
        try {
            fontSizeIndex = prefs.getFontSizeIndex()
            animationSpeedIndex = prefs.getAnimationSpeedIndex()
        } catch (e: Exception) {
            android.util.Log.e("PersonalizationContent", "Error loading settings", e)
        }
    }

    val fontSizes = listOf("Small", "Medium", "Large")
    val animationSpeeds = listOf("Slow", "Normal", "Fast")

    fun getFontSizeMultiplier(): Float {
        return when (fontSizeIndex) {
            0 -> 0.85f
            1 -> 1.0f
            2 -> 1.15f
            else -> 1.0f
        }
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        contentPadding = PaddingValues(vertical = 8.dp)
    ) {
        item {
            SettingsSectionHeader("Display & Theme")
        }

        item {
            SettingsDropdownItem(
                icon = Icons.Filled.TextFields,
                title = "Font Size",
                description = "Adjust text size throughout the app",
                options = fontSizes,
                selectedIndex = fontSizeIndex,
                onSelect = { newIndex ->
                    fontSizeIndex = newIndex
                    prefs.setFontSizeIndex(newIndex)
                },
                fontSizeMultiplier = getFontSizeMultiplier()
            )
        }

        item {
            SettingsDropdownItem(
                icon = Icons.Filled.Tune,
                title = "Animation Speed",
                description = "Set animation and transition speed",
                options = animationSpeeds,
                selectedIndex = animationSpeedIndex,
                onSelect = { newIndex ->
                    animationSpeedIndex = newIndex
                    prefs.setAnimationSpeedIndex(newIndex)
                },
                fontSizeMultiplier = getFontSizeMultiplier()
            )
        }

        item {
            SettingsDropdownItem(
                icon = Icons.Filled.Language,
                title = stringResource(com.freetime.app.R.string.language),
                description = stringResource(com.freetime.app.R.string.language_description),
                options = AppLanguage.values().map { it.displayName },
                selectedIndex = selectedLanguageIndex,
                onSelect = { newIndex ->
                    selectedLanguageIndex = newIndex
                    val language = AppLanguage.values()[newIndex]
                    LocalizationManager.setLanguage(context, language)
                    prefs.setLanguage(language.code)
                    prefs.setLanguageIndex(newIndex)
                    (context as? android.app.Activity)?.recreate()
                },
                fontSizeMultiplier = getFontSizeMultiplier()
            )
        }

        item {
            Spacer(modifier = Modifier.height(8.dp))
        }
    }
}

@Composable
fun SettingsDropdownItem(
    icon: ImageVector,
    title: String,
    description: String,
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    fontSizeMultiplier: Float = 1.0f,
    spacingMultiplier: Float = 1.0f,
    accentColor: androidx.compose.ui.graphics.Color = CyberpunkTheme.PrimaryPurple
) {
    var expanded by remember { mutableStateOf(false) }
    val baseSpacing = 8.dp * spacingMultiplier

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(CyberpunkTheme.DarkGray.copy(alpha = 0.3f))
            .border(
                width = 1.dp,
                color = accentColor.copy(alpha = 0.2f),
                shape = RoundedCornerShape(12.dp)
            )
            .clickable { expanded = true },
        colors = CardDefaults.cardColors(containerColor = Color.Transparent)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp * spacingMultiplier)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(baseSpacing),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = accentColor,
                    modifier = Modifier.size(20.dp)
                )

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 14.sp * fontSizeMultiplier
                        ),
                        color = CyberpunkTheme.White
                    )
                    Text(
                        text = description,
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontSize = 10.sp * fontSizeMultiplier
                        ),
                        color = CyberpunkTheme.LightGray
                    )
                }

                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(accentColor.copy(alpha = 0.2f))
                        .padding(8.dp * spacingMultiplier),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = options.getOrNull(selectedIndex) ?: "Select",
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontSize = 9.sp * fontSizeMultiplier
                        ),
                        color = accentColor
                    )
                }
            }

            DropdownMenu(
                expanded = expanded,
                onDismissRequest = { expanded = false },
                modifier = Modifier
                    .fillMaxWidth(0.9f)
                    .heightIn(max = 200.dp)
            ) {
                options.forEachIndexed { index, option ->
                    DropdownMenuItem(
                        text = {
                            Text(
                                option,
                                fontSize = 12.sp * fontSizeMultiplier
                            )
                        },
                        onClick = {
                            onSelect(index)
                            expanded = false
                        },
                        modifier = Modifier.background(
                            if (index == selectedIndex) accentColor.copy(alpha = 0.3f)
                            else Color.Transparent
                        )
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AccountSettingsContent(
    notificationsEnabled: Boolean,
    onNotificationsChange: (Boolean) -> Unit
) {
    var currentUsername by remember { mutableStateOf("") }
    var newUsername by remember { mutableStateOf("") }
    var currentDisplayName by remember { mutableStateOf("") }
    var newDisplayName by remember { mutableStateOf("") }
    var bio by remember { mutableStateOf("") }
    var newBio by remember { mutableStateOf("") }
    var userTags by remember { mutableStateOf(listOf<String>()) }
    var originalTags by remember { mutableStateOf(listOf<String>()) }
    var originalPronouns by remember { mutableStateOf("") }
    var isLoadingProfile by remember { mutableStateOf(false) }
    var isUpdatingUsername by remember { mutableStateOf(false) }
    var isUpdatingDisplayName by remember { mutableStateOf(false) }
    var isCheckingUsername by remember { mutableStateOf(false) }
    var isUpdatingBio by remember { mutableStateOf(false) }
    var lastUsernameChange by remember { mutableStateOf<Long?>(null) }
    var lastDisplayNameChange by remember { mutableStateOf<Long?>(null) }
    var usernameError by remember { mutableStateOf("") }
    var usernameSuccess by remember { mutableStateOf("") }
    var displayNameError by remember { mutableStateOf("") }
    var bioError by remember { mutableStateOf("") }
    var profileImageUrl by remember { mutableStateOf<String?>(null) }
    var isUploadingImage by remember { mutableStateOf(false) }
    var userRole by remember { mutableStateOf("") }
    var isEditingProfile by remember { mutableStateOf(false) }
    var hasChanges by remember { mutableStateOf(false) }
    var profileLoadError by remember { mutableStateOf("") }
    var lastSaveTime by remember { mutableStateOf<Long?>(null) }
    var pronouns by remember { mutableStateOf("") }
    var bannerUrl by remember { mutableStateOf<String?>(null) }
    var isUploadingBanner by remember { mutableStateOf(false) }
    var showPhotoCropDialog by remember { mutableStateOf(false) }
    var selectedPhotoUri by remember { mutableStateOf<Uri?>(null) }

    val context = LocalContext.current
    val apiService = remember { FreeTimeApiService(context) }
    val prefs = remember { com.freetime.app.data.local.SharedPreferencesHelper(context) }
    val scope = rememberCoroutineScope()
    var isServerDown by remember { mutableStateOf(ServerStatusManager.isDown()) }

    LaunchedEffect(Unit) {
        ServerStatusManager.isServerDown.collect { down -> isServerDown = down }
    }

    fun blockWhileOffline(action: String): Boolean {
        if (!isServerDown) return false
        Toast.makeText(
            context,
            "$action is unavailable while servers are offline. Your current profile has been kept.",
            Toast.LENGTH_SHORT
        ).show()
        return true
    }

    val imagePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri ->
        if (uri != null) {
            selectedPhotoUri = uri
            showPhotoCropDialog = true
        }
    }

    fun canChangeUsername(): Boolean {
        if (lastUsernameChange == null) return true
        val daysSinceChange = (System.currentTimeMillis() - lastUsernameChange!!) / (1000 * 60 * 60 * 24)
        return daysSinceChange >= 30
    }

    fun canChangeDisplayName(): Boolean {
        if (lastDisplayNameChange == null) return true
        val daysSinceChange = (System.currentTimeMillis() - lastDisplayNameChange!!) / (1000 * 60 * 60 * 24)
        return daysSinceChange >= 14
    }

    fun getDaysUntilUsernameChange(): Long {
        if (lastUsernameChange == null) return 0
        val daysSinceChange = (System.currentTimeMillis() - lastUsernameChange!!) / (1000 * 60 * 60 * 24)
        return maxOf(0, 30 - daysSinceChange)
    }

    fun getDaysUntilDisplayNameChange(): Long {
        if (lastDisplayNameChange == null) return 0
        val daysSinceChange = (System.currentTimeMillis() - lastDisplayNameChange!!) / (1000 * 60 * 60 * 24)
        return maxOf(0, 14 - daysSinceChange)
    }

    fun loadProfile() {
        scope.launch {
            isLoadingProfile = true
            profileLoadError = ""
            try {
                val result = apiService.getCurrentUserProfile()
                result.onSuccess { profile ->
                    currentUsername = profile.username
                    currentDisplayName = profile.displayName
                    bio = profile.bio
                    profileImageUrl = profile.avatar
                    bannerUrl = profile.banner
                    userTags = profile.tags
                    originalTags = profile.tags
                    userRole = profile.role ?: "User"
                    pronouns = profile.pronouns
                    originalPronouns = profile.pronouns
                    lastUsernameChange = profile.lastUsernameChangeAt?.toLongOrNull()
                    lastDisplayNameChange = profile.lastDisplayNameChangeAt?.toLongOrNull()
                    prefs.setUsername(profile.username)
                    newDisplayName = profile.displayName
                    newUsername = profile.username
                    newBio = profile.bio
                    hasChanges = false
                    profileLoadError = ""
                }.onFailure { e ->
                    profileLoadError = "Failed to load profile: ${e.message}"
                }
            } catch (e: Exception) {
                profileLoadError = "Error loading profile: ${e.message}"
            } finally {
                isLoadingProfile = false
        }
    }
}

@Composable
fun ProfileBackgroundPicker() {
    val context = LocalContext.current
    val prefs = remember { com.freetime.app.data.local.SharedPreferencesHelper(context) }
    val scope = rememberCoroutineScope()
    val currentBg = remember { mutableStateOf(prefs.getProfileBackground()) }

    val launcher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        if (uri != null) {
            try {
                val inputStream = context.contentResolver.openInputStream(uri)
                val bitmap = android.graphics.BitmapFactory.decodeStream(inputStream)
                inputStream?.close()

                val file = java.io.File(context.filesDir, "profile_background.jpg")
                file.outputStream().use { out ->
                    bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, 85, out)
                }
                currentBg.value = file.absolutePath
                prefs.setProfileBackground(file.absolutePath)
                scope.launch {
                    Toast.makeText(context, "Profile background set", Toast.LENGTH_SHORT).show()
                }
            } catch (e: Exception) {
                scope.launch {
                    Toast.makeText(context, "Failed to set background", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    Column {
        if (currentBg.value != null) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(100.dp)
                    .clip(RoundedCornerShape(10.dp)),
                color = CyberpunkTheme.DarkGray
            ) {
                AsyncImage(
                    model = currentBg.value,
                    contentDescription = "Profile Background",
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop
                )
            }
            Spacer(modifier = Modifier.height(8.dp))
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Button(
                onClick = { launcher.launch("image/*") },
                modifier = Modifier.weight(1f),
                colors = ButtonDefaults.buttonColors(containerColor = CyberpunkTheme.PrimaryPurple)
            ) {
                Icon(Icons.Default.Image, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text(if (currentBg.value != null) "Change" else "Set Background", fontSize = 12.sp)
            }
            if (currentBg.value != null) {
                OutlinedButton(
                    onClick = {
                        currentBg.value = null
                        prefs.setProfileBackground(null)
                        scope.launch {
                            Toast.makeText(context, "Background removed", Toast.LENGTH_SHORT).show()
                        }
                    },
                    border = BorderStroke(1.dp, Color(0xFFFF4444).copy(alpha = 0.6f)),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = Color(0xFFFF4444))
                ) {
                    Icon(Icons.Default.Delete, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Remove", fontSize = 12.sp)
                }
            }
        }
    }
}
    LaunchedEffect(Unit) {
        loadProfile()
    }

    if (isLoadingProfile) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 32.dp),
            contentAlignment = Alignment.Center
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                CircularProgressIndicator(color = CyberpunkTheme.PrimaryPurple)
                Spacer(modifier = Modifier.height(16.dp))
                Text("Loading your profile...", color = CyberpunkTheme.LightGray)
            }
        }
    }

    if (profileLoadError.isNotEmpty() && !isLoadingProfile) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            contentAlignment = Alignment.Center
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    "Unable to load your profile",
                    color = Color.Red,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold
                )
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    profileLoadError,
                    color = Color(0xFFFF6B6B),
                    fontSize = 12.sp,
                    textAlign = TextAlign.Center
                )
                Spacer(modifier = Modifier.height(16.dp))
                Button(
                    onClick = { loadProfile() },
                    colors = ButtonDefaults.buttonColors(containerColor = CyberpunkTheme.PrimaryPurple)
                ) {
                    Text("Retry")
                }
            }
        }
    }

    if (!isLoadingProfile && profileLoadError.isEmpty()) {
        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            contentPadding = PaddingValues(vertical = 16.dp)
        ) {
            item {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 12.dp),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Box {
                        Surface(
                            modifier = Modifier
                                .size(120.dp)
                                .clip(CircleShape)
                                .border(3.dp, CyberpunkTheme.PrimaryPurple, CircleShape),
                            color = CyberpunkTheme.DarkGray
                        ) {
                            val resolvedAvatarUrl = apiService.resolveAvatarUrl(profileImageUrl)
                            if (!resolvedAvatarUrl.isNullOrEmpty() && resolvedAvatarUrl != "null") {
                                AsyncImage(
                                    model = resolvedAvatarUrl,
                                    contentDescription = "Profile Picture",
                                    modifier = Modifier.fillMaxSize(),
                                    contentScale = ContentScale.Crop
                                )
                            } else {
                                Icon(
                                    Icons.Filled.Person,
                                    contentDescription = "Profile",
                                    tint = CyberpunkTheme.LightGray,
                                    modifier = Modifier.size(60.dp).padding(30.dp)
                                )
                            }
                        }

                        IconButton(
                            onClick = {
                                if (!blockWhileOffline("Profile photo changes")) {
                                    imagePickerLauncher.launch("image/*")
                                }
                            },
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .size(36.dp)
                                .clip(CircleShape)
                                .background(CyberpunkTheme.PrimaryPurple)
                        ) {
                            Icon(
                                Icons.Filled.PhotoCamera,
                                contentDescription = "Change photo",
                                tint = CyberpunkTheme.White,
                                modifier = Modifier.size(20.dp)
                            )
                        }

                        if (isUploadingImage) {
                            CircularProgressIndicator(
                                modifier = Modifier
                                    .align(Alignment.Center)
                                    .size(120.dp),
                                color = CyberpunkTheme.PrimaryPurple,
                                strokeWidth = 4.dp
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        "@$currentUsername",
                        color = CyberpunkTheme.PrimaryPurple,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Surface(
                        modifier = Modifier.clip(RoundedCornerShape(4.dp)),
                        color = CyberpunkTheme.PrimaryPurple.copy(alpha = 0.2f)
                    ) {
                        Text(
                            userRole.uppercase(),
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                            color = CyberpunkTheme.PrimaryPurple,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }

        item {
            Text(
                "Profile Editor",
                color = CyberpunkTheme.White,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(start = 4.dp)
            )
        }

        item {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .border(
                        1.dp,
                        if (displayNameError.isNotEmpty()) Color.Red else CyberpunkTheme.DarkGray,
                        RoundedCornerShape(12.dp)
                    ),
                color = CyberpunkTheme.DarkGray.copy(alpha = 0.5f)
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Display Name", color = CyberpunkTheme.White, fontWeight = FontWeight.Bold)
                        if (!canChangeDisplayName()) {
                            Text(
                                "Locked for ${getDaysUntilDisplayNameChange()} days",
                                color = Color(0xFFFFD93D),
                                fontSize = 10.sp
                            )
                        }
                    }

                    TextField(
                        value = newDisplayName,
                        onValueChange = {
                            newDisplayName = it
                            displayNameError = ""
                            isEditingProfile = true
                            hasChanges = true
                        },
                        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)),
                        colors = TextFieldDefaults.colors(
                            focusedContainerColor = CyberpunkTheme.Black,
                            unfocusedContainerColor = CyberpunkTheme.Black,
                            focusedTextColor = CyberpunkTheme.White,
                            unfocusedTextColor = CyberpunkTheme.White
                        ),
                        enabled = canChangeDisplayName(),
                        singleLine = true,
                        isError = displayNameError.isNotEmpty()
                    )
                }
            }
        }

        item {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .border(
                        1.dp,
                        if (usernameError.isNotEmpty()) Color.Red else CyberpunkTheme.DarkGray,
                        RoundedCornerShape(12.dp)
                    ),
                color = CyberpunkTheme.DarkGray.copy(alpha = 0.5f)
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Username", color = CyberpunkTheme.White, fontWeight = FontWeight.Bold)
                        if (!canChangeUsername()) {
                            Text(
                                "Locked for ${getDaysUntilUsernameChange()} days",
                                color = Color(0xFFFFD93D),
                                fontSize = 10.sp
                            )
                        }
                    }
                    TextField(
                        value = newUsername,
                        onValueChange = {
                            newUsername = it
                            usernameError = ""
                            isEditingProfile = true
                            hasChanges = true
                        },
                        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)),
                        colors = TextFieldDefaults.colors(
                            focusedContainerColor = CyberpunkTheme.Black,
                            unfocusedContainerColor = CyberpunkTheme.Black,
                            focusedTextColor = CyberpunkTheme.White,
                            unfocusedTextColor = CyberpunkTheme.White
                        ),
                        enabled = canChangeUsername(),
                        singleLine = true,
                        isError = usernameError.isNotEmpty()
                    )
                }
            }
        }

        item {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .border(1.dp, CyberpunkTheme.DarkGray, RoundedCornerShape(12.dp)),
                color = CyberpunkTheme.DarkGray.copy(alpha = 0.5f)
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text("Bio", color = CyberpunkTheme.White, fontWeight = FontWeight.Bold)
                    TextField(
                        value = newBio,
                        onValueChange = {
                            newBio = it
                            isEditingProfile = true
                            hasChanges = true
                        },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 100.dp).clip(RoundedCornerShape(8.dp)),
                        colors = TextFieldDefaults.colors(
                            focusedContainerColor = CyberpunkTheme.Black,
                            unfocusedContainerColor = CyberpunkTheme.Black,
                            focusedTextColor = CyberpunkTheme.White,
                            unfocusedTextColor = CyberpunkTheme.White
                        )
                    )
                }
            }
        }

        item {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .border(1.dp, CyberpunkTheme.DarkGray, RoundedCornerShape(12.dp)),
                color = CyberpunkTheme.DarkGray.copy(alpha = 0.5f)
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text("Pronouns", color = CyberpunkTheme.White, fontWeight = FontWeight.Bold)
                    TextField(
                        value = pronouns,
                        onValueChange = {
                            pronouns = it
                            isEditingProfile = true
                            hasChanges = true
                        },
                        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)),
                        placeholder = { Text("e.g. he/him, she/her, they/them", color = CyberpunkTheme.LightGray.copy(alpha = 0.5f)) },
                        colors = TextFieldDefaults.colors(
                            focusedContainerColor = CyberpunkTheme.Black,
                            unfocusedContainerColor = CyberpunkTheme.Black,
                            focusedTextColor = CyberpunkTheme.White,
                            unfocusedTextColor = CyberpunkTheme.White
                        ),
                        singleLine = true
                    )
                }
            }
        }

        item {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .border(1.dp, CyberpunkTheme.DarkGray, RoundedCornerShape(12.dp)),
                color = CyberpunkTheme.DarkGray.copy(alpha = 0.5f)
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text("Tags", color = CyberpunkTheme.White, fontWeight = FontWeight.Bold)
                    Text(
                        "Tags are assigned by administrators",
                        color = CyberpunkTheme.LightGray,
                        fontSize = 12.sp
                    )

                    if (userTags.isNotEmpty()) {
                        @OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
                        androidx.compose.foundation.layout.FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            userTags.forEach { tag ->
                                Surface(
                                    modifier = Modifier.clip(RoundedCornerShape(16.dp)),
                                    color = CyberpunkTheme.PrimaryPurple.copy(alpha = 0.3f)
                                ) {
                                    Text(
                                        tag,
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                        color = CyberpunkTheme.White,
                                        fontSize = 13.sp
                                    )
                                }
                            }
                        }
                    } else {
                        Text(
                            "No tags assigned yet",
                            color = CyberpunkTheme.LightGray,
                            fontSize = 12.sp,
                            fontStyle = FontStyle.Italic
                        )
                    }
                }
            }
        }

        item {
            val bannerPickerLauncher = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.GetContent()
            ) { uri: Uri? ->
                if (uri != null) {
                    isUploadingBanner = true
                    scope.launch {
                        try {
                            val inputStream = context.contentResolver.openInputStream(uri)
                            val bitmap = android.graphics.BitmapFactory.decodeStream(inputStream)
                            inputStream?.close()
                            val baos = java.io.ByteArrayOutputStream()
                            bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, 85, baos)
                            val byteArray = baos.toByteArray()
                            val mimeType = "image/jpeg"
                            val result = apiService.uploadProfileBanner(byteArray, mimeType)
                            result.onSuccess { url ->
                                bannerUrl = url.ifEmpty { null }
                                Toast.makeText(context, "Banner updated", Toast.LENGTH_SHORT).show()
                                loadProfile()
                            }.onFailure { e ->
                                Toast.makeText(context, "Failed: ${e.message}", Toast.LENGTH_SHORT).show()
                            }
                        } catch (e: Exception) {
                            Toast.makeText(context, "Error: ${e.message}", Toast.LENGTH_SHORT).show()
                        } finally {
                            isUploadingBanner = false
                        }
                    }
                }
            }
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .border(1.dp, CyberpunkTheme.DarkGray, RoundedCornerShape(12.dp)),
                color = CyberpunkTheme.DarkGray.copy(alpha = 0.5f)
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text("Banner", color = CyberpunkTheme.White, fontWeight = FontWeight.Bold)
                    if (!bannerUrl.isNullOrEmpty() && bannerUrl != "null") {
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(80.dp)
                                .clip(RoundedCornerShape(8.dp)),
                            color = CyberpunkTheme.MediumGray
                        ) {
                            AsyncImage(
                                model = ImageRequest.Builder(context)
                                    .data(apiService.resolveAvatarUrl(bannerUrl))
                                    .crossfade(true)
                                    .build(),
                                contentDescription = "Current Banner",
                                modifier = Modifier.fillMaxSize(),
                                contentScale = ContentScale.Crop
                            )
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = {
                                if (!blockWhileOffline("Banner changes")) {
                                    bannerPickerLauncher.launch("image/*")
                                }
                            },
                            modifier = Modifier.weight(1f),
                            colors = ButtonDefaults.buttonColors(containerColor = CyberpunkTheme.PrimaryPurple),
                            enabled = !isUploadingBanner
                        ) {
                            if (isUploadingBanner) {
                                CircularProgressIndicator(modifier = Modifier.size(16.dp), color = CyberpunkTheme.White, strokeWidth = 2.dp)
                            } else {
                                Icon(Icons.Default.Image, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(if (!bannerUrl.isNullOrEmpty() && bannerUrl != "null") "Change" else "Set Banner", fontSize = 10.sp)
                            }
                        }
                        if (!bannerUrl.isNullOrEmpty() && bannerUrl != "null") {
                            OutlinedButton(
                                onClick = {
                                    if (blockWhileOffline("Banner changes")) return@OutlinedButton
                                    scope.launch {
                                        try {
                                            val result = apiService.deleteBanner()
                                            result.onSuccess {
                                                bannerUrl = null
                                                Toast.makeText(context, "Banner removed", Toast.LENGTH_SHORT).show()
                                            }.onFailure { e ->
                                                Toast.makeText(context, "Failed: ${e.message}", Toast.LENGTH_SHORT).show()
                                            }
                                        } catch (e: Exception) {
                                            Toast.makeText(context, "Error: ${e.message}", Toast.LENGTH_SHORT).show()
                                        }
                                    }
                                },
                                border = BorderStroke(1.dp, Color(0xFFFF4444).copy(alpha = 0.6f)),
                                colors = ButtonDefaults.outlinedButtonColors(contentColor = Color(0xFFFF4444))
                            ) {
                                Icon(Icons.Default.Delete, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("Remove", fontSize = 12.sp)
                            }
                        }
                    }
                }
            }
        }

        item {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .border(1.dp, CyberpunkTheme.DarkGray, RoundedCornerShape(12.dp)),
                color = CyberpunkTheme.DarkGray.copy(alpha = 0.5f)
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text("Profile Picture", color = CyberpunkTheme.White, fontWeight = FontWeight.Bold)
                    Surface(
                        modifier = Modifier
                            .size(100.dp)
                            .clip(CircleShape)
                            .border(3.dp, CyberpunkTheme.PrimaryPurple, CircleShape),
                        color = CyberpunkTheme.MediumGray
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            if (!profileImageUrl.isNullOrEmpty() && profileImageUrl != "null") {
                                AsyncImage(
                                    model = ImageRequest.Builder(context)
                                        .data(profileImageUrl)
                                        .crossfade(true)
                                        .build(),
                                    contentDescription = "Profile Picture",
                                    modifier = Modifier.fillMaxSize(),
                                    contentScale = ContentScale.Crop
                                )
                            } else {
                                Icon(
                                    Icons.Filled.Person,
                                    contentDescription = "Profile",
                                    tint = CyberpunkTheme.LightGray,
                                    modifier = Modifier.size(50.dp)
                                )
                            }
                            if (isUploadingImage) {
                                CircularProgressIndicator(color = CyberpunkTheme.PrimaryPurple)
                            }
                        }
                    }
                    Button(
                        onClick = {
                            if (!blockWhileOffline("Profile photo changes")) {
                                imagePickerLauncher.launch("image/*")
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColors(containerColor = CyberpunkTheme.PrimaryPurple),
                        enabled = !isUploadingImage
                    ) {
                        Icon(Icons.Filled.PhotoCamera, null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Change Photo", fontSize = 16.sp)
                    }
                }
            }
        }

        if (isEditingProfile || hasChanges) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    ElevatedButton(
                        onClick = {
                            if (blockWhileOffline("Profile updates")) return@ElevatedButton
                            scope.launch {
                                if (profileLoadError.isNotEmpty()) {
                                    android.util.Log.e("FREETIME_SETTINGS", "Cannot save: profile load failed - $profileLoadError")
                                    Toast.makeText(context, "Cannot save: Profile failed to load. Please refresh.", Toast.LENGTH_LONG).show()
                                    return@launch
                                }
                                if (currentUsername.isEmpty() || currentDisplayName.isEmpty()) {
                                    android.util.Log.e("FREETIME_SETTINGS", "Cannot save: profile data not initialized (username='$currentUsername', displayName='$currentDisplayName')")
                                    Toast.makeText(context, "Cannot save: Profile data not fully loaded. Please refresh.", Toast.LENGTH_LONG).show()
                                    return@launch
                                }

                                isLoadingProfile = true
                                val errors = mutableListOf<String>()
                                try {
                                    if (newDisplayName != currentDisplayName && newDisplayName.isNotEmpty()) {
                                        apiService.updateDisplayName(newDisplayName)
                                            .exceptionOrNull()?.let { errors.add("Display name: ${it.message}") }
                                    }
                                    if (newBio != bio) {
                                        apiService.updateBio(newBio)
                                            .exceptionOrNull()?.let { errors.add("Bio: ${it.message}") }
                                    }
                                    if (newUsername != currentUsername && newUsername.isNotEmpty()) {
                                        val usernameResult = apiService.updateUsername(newUsername)
                                        usernameResult.exceptionOrNull()?.let { errors.add("Username: ${it.message}") }
                                        if (usernameResult.isSuccess) prefs.setUsername(newUsername)
                                    }
                                    if (pronouns != originalPronouns) {
                                        apiService.updateUserProfile(pronouns = pronouns)
                                            .exceptionOrNull()?.let { errors.add("Pronouns: ${it.message}") }
                                    }

                                    if (errors.isEmpty()) {
                                        Toast.makeText(context, "Profile updated!", Toast.LENGTH_SHORT).show()
                                        isEditingProfile = false
                                        hasChanges = false
                                        loadProfile()
                                    } else {
                                        Toast.makeText(context, errors.first(), Toast.LENGTH_LONG).show()
                                    }
                                } catch (e: Exception) {
                                    Toast.makeText(context, "Update failed: ${e.message}", Toast.LENGTH_SHORT).show()
                                } finally {
                                    isLoadingProfile = false
                                }
                            }
                        },
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.elevatedButtonColors(
                            containerColor = CyberpunkTheme.PrimaryPurple,
                            contentColor = CyberpunkTheme.White
                        ),
                        enabled = !isLoadingProfile && profileLoadError.isEmpty()
                    ) {
                        if (isLoadingProfile) {
                            CircularProgressIndicator(modifier = Modifier.size(20.dp), color = CyberpunkTheme.White)
                        } else {
                            Text("Save Changes", fontSize = 10.sp)
                        }
                    }

                    OutlinedButton(
                        onClick = {
                            isEditingProfile = false
                            hasChanges = false
                            newDisplayName = currentDisplayName
                            newUsername = currentUsername
                            newBio = bio
                            userTags = originalTags
                            pronouns = originalPronouns
                        },
                        modifier = Modifier.weight(0.5f)
                    ) {
                        Text("Cancel")
                    }
                }
            }
        }

        item {
            Spacer(modifier = Modifier.height(16.dp))
        }
    }
    }

    if (showPhotoCropDialog && selectedPhotoUri != null) {
        // Frame the photo first (drag + zoom), then upload the square result.
        // Uploading the raw gallery image made every client centre-crop it,
        // which is what left faces and logos off-centre.
        AvatarCropDialog(
            imageUri = selectedPhotoUri!!,
            onDismiss = {
                showPhotoCropDialog = false
                selectedPhotoUri = null
            },
            onCropped = { croppedUri ->
                scope.launch {
                    isUploadingImage = true
                    try {
                        val imageBytes = context.contentResolver
                            .openInputStream(croppedUri)
                            ?.use { it.readBytes() }
                        if (imageBytes == null) {
                            Toast.makeText(
                                context,
                                "Could not read the cropped photo",
                                Toast.LENGTH_LONG
                            ).show()
                            return@launch
                        }
                        val result = apiService.uploadProfileImage(imageBytes, "image/jpeg")
                        result.onSuccess { imageUrl ->
                            profileImageUrl = imageUrl
                            Toast.makeText(
                                context,
                                "Photo updated successfully!",
                                Toast.LENGTH_SHORT
                            ).show()
                            loadProfile()
                        }.onFailure { error ->
                            val msg = error.message ?: "Failed to update the photo!"
                            Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                        }
                    } catch (e: Exception) {
                        Toast.makeText(context, "Error: ${e.message}", Toast.LENGTH_SHORT).show()
                    } finally {
                        isUploadingImage = false
                        showPhotoCropDialog = false
                        selectedPhotoUri = null
                    }
                }
            }
        )
    }
}

@Composable
fun PrivacySettingsContent() {
    val context = LocalContext.current
    val prefs = remember { com.freetime.app.data.local.SharedPreferencesHelper(context) }
    val apiService = remember { FreeTimeApiService(context) }
    val scope = rememberCoroutineScope()

    // Keys are the canonical server fields. Aliases such as profilePhoto are
    // accepted by the API but are never written by clients any more.
    val fields = listOf(
        Triple("lastSeen", "Last Seen", Icons.Filled.AccessTime),
        Triple("onlineStatus", "Online Status", Icons.Filled.Visibility),
        Triple("bio", "Bio", Icons.Filled.Description),
        Triple("aboutBio", "About", Icons.Filled.Person),
        Triple("calls", "Calls", Icons.Filled.Phone),
        Triple("groups", "Groups", Icons.Filled.Groups),
        Triple("avatar", "Profile Photo", Icons.Filled.PhotoCamera),
        Triple("banner", "Profile Banner", Icons.Filled.Public),
        Triple("badges", "Badges", Icons.Filled.EmojiEvents),
        Triple("tags", "Tags", Icons.Filled.Star),
        Triple("status", "Status", Icons.Filled.Chat)
    )
    val levels = listOf("nobody", "friends", "everyone")
    val labels = listOf("Nobody", "Friends", "Everyone")

    var settings by remember {
        mutableStateOf(fields.associate { it.first to "friends" })
    }
    var isLoading by remember { mutableStateOf(true) }
    var isSaving by remember { mutableStateOf(false) }

    fun applyLoaded(loaded: Map<String, String>) {
        settings = fields.associate { (key, _, _) ->
            key to (loaded[key]?.takeIf { it in levels } ?: "friends")
        }
    }

    LaunchedEffect(Unit) {
        val userId = prefs.getUserId()
        if (userId == null) {
            isLoading = false
            return@LaunchedEffect
        }
        apiService.getPrivacySettings(userId)
            .onSuccess { applyLoaded(it) }
            .onFailure { error ->
                Log.e("PRIVACY", "Could not load privacy settings: ${error.message}")
                Toast.makeText(context, "Could not load privacy settings", Toast.LENGTH_SHORT).show()
            }
        isLoading = false
    }

    fun savePrivacySetting(next: Map<String, String>) {
        val previous = settings
        settings = next
        val userId = prefs.getUserId()
        if (userId == null) {
            settings = previous
            Toast.makeText(context, "Sign in to change privacy settings", Toast.LENGTH_SHORT).show()
            return
        }
        scope.launch {
            isSaving = true
            val result = apiService.updatePrivacySettings(userId, next)
            if (result.isFailure) {
                settings = previous
                Log.e("PRIVACY", "Error saving privacy settings: ${result.exceptionOrNull()?.message}")
                Toast.makeText(context, "Failed to save privacy setting", Toast.LENGTH_SHORT).show()
            } else {
                // Re-read so the UI reflects what the server actually stored.
                apiService.getPrivacySettings(userId)
                    .onSuccess { applyLoaded(it) }
                    .onFailure { Log.w("PRIVACY", "Reload after save failed: ${it.message}") }
            }
            isSaving = false
        }
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        contentPadding = PaddingValues(vertical = 8.dp)
    ) {
        if (isLoading) {
            item {
                Box(
                    modifier = Modifier.fillMaxWidth().height(200.dp),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator(color = CyberpunkTheme.PrimaryPurple, modifier = Modifier.size(32.dp))
                }
            }
        } else {
            item {
                SettingsSectionHeader("Who Can See My Info")
            }

            fields.forEach { (key, title, icon) ->
                item(key = key) {
                    PrivacyDropdownItem(
                        icon = icon,
                        title = title,
                        description = "Choose who can see this",
                        options = labels,
                        selectedIndex = levels.indexOf(settings[key] ?: "friends").coerceAtLeast(0),
                        onSelect = { index ->
                            if (!isSaving) {
                                savePrivacySetting(settings + (key to levels[index]))
                            }
                        }
                    )
                }
            }

            if (isSaving) {
                item {
                    Box(
                        modifier = Modifier.fillMaxWidth().padding(8.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        CircularProgressIndicator(
                            color = CyberpunkTheme.PrimaryPurple,
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp
                        )
                    }
                }
            }

            item {
                Spacer(modifier = Modifier.height(16.dp))
            }
        }
    }
}

@Composable
fun PrivacyDropdownItem(
    icon: ImageVector,
    title: String,
    description: String,
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable { expanded = true }
            .border(1.dp, CyberpunkTheme.MediumGray.copy(alpha = 0.2f), RoundedCornerShape(10.dp)),
        color = CyberpunkTheme.DarkGray.copy(alpha = 0.3f)
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(icon, contentDescription = null, tint = CyberpunkTheme.PrimaryPurple, modifier = Modifier.size(24.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(title, fontSize = 14.sp, fontWeight = FontWeight.Bold, color = CyberpunkTheme.White)
                    Text(description, fontSize = 11.sp, color = CyberpunkTheme.LightGray)
                }
                Surface(
                    modifier = Modifier.clip(RoundedCornerShape(6.dp)),
                    color = CyberpunkTheme.PrimaryPurple.copy(alpha = 0.2f)
                ) {
                    Text(
                        options.getOrNull(selectedIndex) ?: "Select",
                        fontSize = 10.sp,
                        color = CyberpunkTheme.PrimaryPurple,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
            }

            DropdownMenu(
                expanded = expanded,
                onDismissRequest = { expanded = false },
                modifier = Modifier.fillMaxWidth(0.9f)
            ) {
                options.forEachIndexed { index, option ->
                    DropdownMenuItem(
                        text = { Text(option, fontSize = 13.sp) },
                        onClick = {
                            onSelect(index)
                            expanded = false
                        },
                        modifier = Modifier.background(
                            if (index == selectedIndex) CyberpunkTheme.PrimaryPurple.copy(alpha = 0.3f)
                            else Color.Transparent
                        )
                    )
                }
            }
        }
    }
}

@Composable
fun SecuritySettingsContent(
    onLogoutClick: () -> Unit = {}
) {
    var oldPassword by remember { mutableStateOf("") }
    var newPassword by remember { mutableStateOf("") }
    var totpCode by remember { mutableStateOf("") }
    var accountDeletionReason by remember { mutableStateOf("") }
    var isLoadingPasswordChange by remember { mutableStateOf(false) }
    var isLoadingLogout by remember { mutableStateOf(false) }
    var isLoadingDelete by remember { mutableStateOf(false) }
    var showDeleteConfirmation by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val apiService = remember { FreeTimeApiService(context) }
    val scope = rememberCoroutineScope()

    LazyColumn(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        contentPadding = PaddingValues(vertical = 8.dp)
    ) {
        item {
            SettingsSectionHeader("Change Password")
        }

        item {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .border(1.dp, CyberpunkTheme.DarkGray, RoundedCornerShape(12.dp)),
                color = CyberpunkTheme.DarkGray.copy(alpha = 0.5f)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(
                        "Enter your current password and new password. You must provide your 2FA code to confirm.",
                        color = CyberpunkTheme.LightGray,
                        fontSize = 12.sp,
                        lineHeight = 16.sp
                    )

                    TextField(
                        value = oldPassword,
                        onValueChange = { oldPassword = it },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .clip(RoundedCornerShape(8.dp)),
                        colors = TextFieldDefaults.colors(
                            focusedContainerColor = CyberpunkTheme.Black,
                            unfocusedContainerColor = CyberpunkTheme.Black,
                            focusedTextColor = CyberpunkTheme.White,
                            unfocusedTextColor = CyberpunkTheme.White,
                            focusedIndicatorColor = CyberpunkTheme.PrimaryPurple,
                            unfocusedIndicatorColor = CyberpunkTheme.DarkGray
                        ),
                        placeholder = {
                            Text("Current password", color = CyberpunkTheme.LightGray)
                        },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true
                    )

                    TextField(
                        value = newPassword,
                        onValueChange = { if (it.length <= 15) newPassword = it },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .clip(RoundedCornerShape(8.dp)),
                        colors = TextFieldDefaults.colors(
                            focusedContainerColor = CyberpunkTheme.Black,
                            unfocusedContainerColor = CyberpunkTheme.Black,
                            focusedTextColor = CyberpunkTheme.White,
                            unfocusedTextColor = CyberpunkTheme.White,
                            focusedIndicatorColor = CyberpunkTheme.PrimaryPurple,
                            unfocusedIndicatorColor = CyberpunkTheme.DarkGray
                        ),
                        placeholder = {
                            Text("New password", color = CyberpunkTheme.LightGray)
                        },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true
                    )

                    TextField(
                        value = totpCode,
                        onValueChange = { if (it.length <= 6) totpCode = it },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .clip(RoundedCornerShape(8.dp)),
                        colors = TextFieldDefaults.colors(
                            focusedContainerColor = CyberpunkTheme.Black,
                            unfocusedContainerColor = CyberpunkTheme.Black,
                            focusedTextColor = CyberpunkTheme.White,
                            unfocusedTextColor = CyberpunkTheme.White,
                            focusedIndicatorColor = CyberpunkTheme.PrimaryPurple,
                            unfocusedIndicatorColor = CyberpunkTheme.DarkGray
                        ),
                        placeholder = {
                            Text("2FA Code (6 digits)", color = CyberpunkTheme.LightGray)
                        },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true
                    )

                    ElevatedButton(
                        onClick = {
                            if (oldPassword.isNotEmpty() && newPassword.isNotEmpty() && totpCode.length == 6) {
                                scope.launch {
                                    isLoadingPasswordChange = true
                                    try {
                                        val result = apiService.changePassword(oldPassword, newPassword, totpCode)
                                        result.onSuccess {
                                            Toast.makeText(context, "Password changed successfully!", Toast.LENGTH_SHORT).show()
                                            oldPassword = ""
                                            newPassword = ""
                                            totpCode = ""
                                        }.onFailure { e ->
                                            Toast.makeText(context, "Failed to change password: ${e.message}", Toast.LENGTH_SHORT).show()
                                        }
                                } catch (e: Exception) {
                                    Toast.makeText(context, "Failed to update the photo!", Toast.LENGTH_SHORT).show()
                                } finally {
                                        isLoadingPasswordChange = false
                                    }
                                }
                            } else {
                                Toast.makeText(context, "Please fill all fields correctly", Toast.LENGTH_SHORT).show()
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.elevatedButtonColors(
                            containerColor = CyberpunkTheme.PrimaryPurple,
                            contentColor = CyberpunkTheme.White
                        ),
                        enabled = oldPassword.isNotEmpty() && newPassword.isNotEmpty() && totpCode.length == 6 && !isLoadingPasswordChange
                    ) {
                        if (isLoadingPasswordChange) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                color = CyberpunkTheme.White,
                                strokeWidth = 2.dp
                            )
                        } else {
                            Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(16.dp))
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Change Password")
                    }
                }
            }
        }

        item {
            SettingsSectionHeader("Session", isDanger = false)
        }

        item {
            SettingsDangerItem(
                icon = Icons.Filled.Logout,
                title = "Logout",
                description = "Sign out from this device",
                onClick = {
                    scope.launch {
                        isLoadingLogout = true
                        try {
                            apiService.logout()
                        } catch (e: Exception) {
                            android.util.Log.e("SecuritySettings", "Logout API error: ${e.message}")
                        } finally {
                            isLoadingLogout = false
                            val prefs = com.freetime.app.data.local.SharedPreferencesHelper(context)
                            prefs.clearAuthData()
                            Toast.makeText(context, "Logged out successfully", Toast.LENGTH_SHORT).show()
                            onLogoutClick()
                        }
                    }
                }
            )
        }

        item {
            SettingsSectionHeader("Danger Zone", isDanger = true)
        }

        item {
            SettingsDangerItem(
                icon = Icons.Filled.Delete,
                title = "Delete Account",
                description = "Permanently delete your account and all data",
                onClick = {
                    showDeleteConfirmation = true
                }
            )
        }

        item {
            Spacer(modifier = Modifier.height(16.dp))
        }
    }

    if (showDeleteConfirmation) {
        AlertDialog(
            onDismissRequest = { showDeleteConfirmation = false },
            title = { Text("Delete Account", color = CyberpunkTheme.White) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        "This action is permanent. Please tell us why you're leaving.",
                        color = CyberpunkTheme.LightGray
                    )
                    TextField(
                        value = accountDeletionReason,
                        onValueChange = { accountDeletionReason = it },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 80.dp)
                            .clip(RoundedCornerShape(8.dp)),
                        colors = TextFieldDefaults.colors(
                            focusedContainerColor = CyberpunkTheme.Black,
                            unfocusedContainerColor = CyberpunkTheme.Black,
                            focusedTextColor = CyberpunkTheme.White,
                            unfocusedTextColor = CyberpunkTheme.White,
                            focusedIndicatorColor = CyberpunkTheme.PrimaryPurple.copy(alpha = 0.5f),
                            unfocusedIndicatorColor = CyberpunkTheme.DarkGray
                        ),
                        placeholder = { Text("Why are you leaving?", color = CyberpunkTheme.LightGray) }
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (accountDeletionReason.isNotEmpty()) {
                            scope.launch {
                                isLoadingDelete = true
                                try {
                                    val result = apiService.deleteAccount(accountDeletionReason)
                                    result.onSuccess {
                                        Toast.makeText(context, "Account deleted", Toast.LENGTH_SHORT).show()
                                        showDeleteConfirmation = false
                                        accountDeletionReason = ""
                                        onLogoutClick()
                                    }.onFailure { e ->
                                        Toast.makeText(context, "Deletion failed: ${e.message}", Toast.LENGTH_SHORT).show()
                                    }
                                } catch (e: Exception) {
                                    Toast.makeText(context, "Error: ${e.message}", Toast.LENGTH_SHORT).show()
                                } finally {
                                    isLoadingDelete = false
                                }
                            }
                        } else {
                            Toast.makeText(context, "Please provide a reason", Toast.LENGTH_SHORT).show()
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = Color.Red),
                    enabled = accountDeletionReason.isNotEmpty() && !isLoadingDelete
                ) {
                    Text("Delete Account")
                }
            },
            dismissButton = {
                Button(
                    onClick = { showDeleteConfirmation = false },
                    colors = ButtonDefaults.buttonColors(containerColor = CyberpunkTheme.DarkGray)
                ) {
                    Text("Cancel")
                }
            },
            containerColor = CyberpunkTheme.DarkGray,
            textContentColor = CyberpunkTheme.White
        )
    }
}

@Composable
fun NotificationsContent() {
    val context = LocalContext.current
    val prefs = remember { com.freetime.app.data.local.SharedPreferencesHelper(context) }
    val scope = rememberCoroutineScope()

    var notifyMessages by remember { mutableStateOf(prefs.isNotifyMessagesEnabled()) }
    var notifyFriendRequests by remember { mutableStateOf(prefs.isNotifyFriendRequestsEnabled()) }
    var notifyGroupUpdates by remember { mutableStateOf(prefs.isNotifyGroupUpdatesEnabled()) }
    var notifyVibration by remember { mutableStateOf(prefs.isNotifyVibrationEnabled()) }
    var notifySound by remember { mutableStateOf(prefs.isNotifySoundEnabled()) }

    LaunchedEffect(Unit) {
        notifyMessages = prefs.isNotifyMessagesEnabled()
        notifyFriendRequests = prefs.isNotifyFriendRequestsEnabled()
        notifyGroupUpdates = prefs.isNotifyGroupUpdatesEnabled()
        notifyVibration = prefs.isNotifyVibrationEnabled()
        notifySound = prefs.isNotifySoundEnabled()
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        contentPadding = PaddingValues(vertical = 8.dp)
    ) {
        item {
            SettingsSectionHeader("Notification Types")
        }

        item {
            SettingsToggleItem(
                icon = Icons.Filled.Chat,
                title = "Message Notifications",
                description = "Get notified for incoming messages",
                checked = notifyMessages,
                onCheckedChange = { enabled ->
                    notifyMessages = enabled
                    prefs.setNotifyMessages(enabled)
                    com.freetime.app.notifications.NotificationHelper.recreateNotificationChannels(context)
                    scope.launch {
                        android.widget.Toast.makeText(
                            context,
                            if (enabled) "Message notifications enabled" else "Message notifications disabled",
                            android.widget.Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            )
        }

        item {
            SettingsToggleItem(
                icon = Icons.Filled.PersonAdd,
                title = "Friend Requests",
                description = "Get notified for new friend requests",
                checked = notifyFriendRequests,
                onCheckedChange = { enabled ->
                    notifyFriendRequests = enabled
                    prefs.setNotifyFriendRequests(enabled)
                    com.freetime.app.notifications.NotificationHelper.recreateNotificationChannels(context)
                    scope.launch {
                        android.widget.Toast.makeText(
                            context,
                            if (enabled) "Friend request notifications enabled" else "Friend request notifications disabled",
                            android.widget.Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            )
        }

        item {
            SettingsToggleItem(
                icon = Icons.Filled.VolumeUp,
                title = "Notification Sound",
                description = "Play sound for incoming notifications",
                checked = notifySound,
                onCheckedChange = { enabled ->
                    notifySound = enabled
                    prefs.setNotifySound(enabled)
                    com.freetime.app.notifications.NotificationHelper.recreateNotificationChannels(context)
                    scope.launch {
                        android.widget.Toast.makeText(
                            context,
                            if (enabled) "Notification sound enabled" else "Notification sound disabled",
                            android.widget.Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            )
        }

        item {
            SettingsToggleItem(
                icon = Icons.Filled.Groups,
                title = "Group Updates",
                description = "Get notified for group messages and events",
                checked = notifyGroupUpdates,
                onCheckedChange = { enabled ->
                    notifyGroupUpdates = enabled
                    prefs.setNotifyGroupUpdates(enabled)
                    com.freetime.app.notifications.NotificationHelper.recreateNotificationChannels(context)
                    scope.launch {
                        android.widget.Toast.makeText(
                            context,
                            if (enabled) "Group notifications enabled" else "Group notifications disabled",
                            android.widget.Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            )
        }

        item {
            SettingsToggleItem(
                icon = Icons.Filled.Vibration,
                title = "Vibration",
                description = "Vibrate for incoming notifications",
                checked = notifyVibration,
                onCheckedChange = { enabled ->
                    notifyVibration = enabled
                    prefs.setNotifyVibration(enabled)
                    com.freetime.app.notifications.NotificationHelper.recreateNotificationChannels(context)
                    scope.launch {
                        android.widget.Toast.makeText(
                            context,
                            if (enabled) "Vibration enabled" else "Vibration disabled",
                            android.widget.Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            )
        }

        item {
            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}

@Composable
fun PermissionsContent() {
    val context = LocalContext.current
    var refreshTick by remember { mutableStateOf(0) }

    fun isGranted(permission: String): Boolean =
        androidx.core.content.ContextCompat.checkSelfPermission(context, permission) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED

    data class PermissionItem(
        val title: String,
        val description: String,
        val permissions: List<String>,
        val required: Boolean = true
    )

    val permissionItems = remember {
        buildList {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                add(
                    PermissionItem(
                        "Notifications",
                        "Required to receive messages and call alerts when the app is closed.",
                        listOf(android.Manifest.permission.POST_NOTIFICATIONS)
                    )
                )
            }
            add(
                PermissionItem(
                    "Microphone",
                    "Required for voice calls and audio messages.",
                    listOf(android.Manifest.permission.RECORD_AUDIO)
                )
            )
            add(
                PermissionItem(
                    "Camera",
                    "Required for video calls and taking photos/videos.",
                    listOf(android.Manifest.permission.CAMERA)
                )
            )
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
                add(
                    PermissionItem(
                        "Nearby devices / Bluetooth",
                        "Helps with call audio routing to Bluetooth headsets.",
                        listOf(android.Manifest.permission.BLUETOOTH_CONNECT),
                        required = false
                    )
                )
            }
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                add(
                    PermissionItem(
                        "Photos and videos",
                        "Required to pick and send media from your device.",
                        listOf(
                            android.Manifest.permission.READ_MEDIA_IMAGES,
                            android.Manifest.permission.READ_MEDIA_VIDEO
                        )
                    )
                )
            } else {
                add(
                    PermissionItem(
                        "Storage",
                        "Required to pick and send media from your device.",
                        listOf(android.Manifest.permission.READ_EXTERNAL_STORAGE)
                    )
                )
            }
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { refreshTick++ }

    // Read refreshTick so Compose recomputes permission status after request/resume.
    @Suppress("UNUSED_VARIABLE")
    val tick = refreshTick

    LazyColumn(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        contentPadding = PaddingValues(vertical = 8.dp)
    ) {
        item { SettingsSectionHeader("App Permissions") }
        item {
            Text(
                "FreeTime needs these permissions for calls, notifications, and media. If calls do not ring or you cannot be heard, check here first.",
                color = CyberpunkTheme.LightGray,
                fontSize = 12.sp,
                modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp)
            )
        }

        items(permissionItems.size) { index ->
            val item = permissionItems[index]
            val granted = item.permissions.all { isGranted(it) }
            val statusColor = if (granted) CyberpunkTheme.SuccessGreen else if (item.required) CyberpunkTheme.ErrorRed else CyberpunkTheme.WarningOrange
            Surface(
                modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)),
                color = CyberpunkTheme.DarkGray.copy(alpha = 0.5f),
                border = BorderStroke(1.dp, statusColor.copy(alpha = 0.35f))
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(item.title, color = CyberpunkTheme.White, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                            Text(item.description, color = CyberpunkTheme.LightGray, fontSize = 12.sp)
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            if (granted) "Granted" else "Missing",
                            color = statusColor,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    if (!granted) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = { permissionLauncher.launch(item.permissions.toTypedArray()) },
                                colors = ButtonDefaults.buttonColors(containerColor = CyberpunkTheme.PrimaryPurple)
                            ) {
                                Text("Allow", color = Color.White)
                            }
                            OutlinedButton(
                                onClick = {
                                    val intent = Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                                        data = Uri.fromParts("package", context.packageName, null)
                                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                    }
                                    context.startActivity(intent)
                                },
                                border = BorderStroke(1.dp, CyberpunkTheme.PrimaryPurple.copy(alpha = 0.6f))
                            ) {
                                Text("Open Settings", color = CyberpunkTheme.PrimaryPurple)
                            }
                        }
                    }
                }
            }
        }

        item {
            Spacer(modifier = Modifier.height(8.dp))
            OutlinedButton(
                onClick = { refreshTick++ },
                modifier = Modifier.fillMaxWidth(),
                border = BorderStroke(1.dp, CyberpunkTheme.CyberCyan.copy(alpha = 0.5f))
            ) {
                Text("Refresh status", color = CyberpunkTheme.CyberCyan)
            }
        }

        item { Spacer(modifier = Modifier.height(16.dp)) }
    }
}

@Composable
fun FriendRequestNotificationCard(
    request: FriendRequest,
    apiService: FreeTimeApiService,
    onAcceptedOrDeclined: () -> Unit
) {
    var isProcessing by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .border(1.dp, Color(0xFF9D4EDD), RoundedCornerShape(12.dp)),
        color = CyberpunkTheme.DarkGray.copy(alpha = 0.5f)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Surface(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape),
                    color = Color(0xFF9D4EDD).copy(alpha = 0.3f)
                ) {
                    Icon(
                        imageVector = Icons.Filled.PersonAdd,
                        contentDescription = "User",
                        tint = Color(0xFF9D4EDD),
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(8.dp)
                    )
                }

                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                ) {
                    Text(
                        request.senderUsername,
                        color = CyberpunkTheme.White,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        "Sent at " + java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.getDefault()).format(java.util.Date(request.createdAt)),
                        color = CyberpunkTheme.LightGray,
                        fontSize = 10.sp
                    )
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(32.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = {
                        if (!isProcessing) {
                            isProcessing = true
                            scope.launch {
                                try {
                                    val result = apiService.acceptFriendRequest(request.senderId)
                                    if (result.isSuccess) {
                                        onAcceptedOrDeclined()
                                    } else {
                                        Log.e("FriendRequestCard", "Failed to accept: ${result.exceptionOrNull()?.message}")
                                    }
                                } catch (e: Exception) {
                                    Log.e("FriendRequestCard", "Error accepting request", e)
                                } finally {
                                    isProcessing = false
                                }
                            }
                        }
                    },
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight(),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Color(0xFF00FFFF),
                        disabledContainerColor = Color(0xFF00FFFF).copy(alpha = 0.5f),
                        contentColor = CyberpunkTheme.Black
                    ),
                    shape = RoundedCornerShape(6.dp),
                    enabled = !isProcessing
                ) {
                    Text("Accept", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }

                Button(
                    onClick = {
                        if (!isProcessing) {
                            isProcessing = true
                            scope.launch {
                                try {
                                    val result = apiService.declineFriendRequest(request.senderId)
                                    if (result.isSuccess) {
                                        onAcceptedOrDeclined()
                                    } else {
                                        Log.e("FriendRequestCard", "Failed to decline: ${result.exceptionOrNull()?.message}")
                                    }
                                } catch (e: Exception) {
                                    Log.e("FriendRequestCard", "Error declining request", e)
                                } finally {
                                    isProcessing = false
                                }
                            }
                        }
                    },
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight(),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Color(0xFFFF00FF).copy(alpha = 0.3f),
                        disabledContainerColor = Color(0xFFFF00FF).copy(alpha = 0.15f),
                        contentColor = Color(0xFFFF00FF)
                    ),
                    shape = RoundedCornerShape(6.dp),
                    enabled = !isProcessing
                ) {
                    Text("Decline", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

/**
 * One-time-code device sync.
 *
 * The phone owns the code: it asks the server for a short-lived code, shows
 * it, and waits.  When the desktop enters the code, the status flips to
 * "claimed" and this screen uploads the local message history.  The desktop
 * then imports it through the same `/api/sync/bundle` endpoint.
 */
@Composable
fun SyncSettingsContent() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val apiService = remember { FreeTimeApiService(context) }
    var isServerDown by remember { mutableStateOf(ServerStatusManager.isDown()) }

    LaunchedEffect(Unit) {
        ServerStatusManager.isServerDown.collect { down -> isServerDown = down }
    }

    var code by remember { mutableStateOf("") }
    var status by remember { mutableStateOf("Generating a one-time code…") }
    var expiresAt by remember { mutableStateOf(0L) }
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    var sending by remember { mutableStateOf(false) }
    var sentCount by remember { mutableStateOf(-1) }
    var error by remember { mutableStateOf("") }
    var generation by remember { mutableStateOf(0) }
    var importCode by remember { mutableStateOf("") }
    var importing by remember { mutableStateOf(false) }
    var importStatus by remember { mutableStateOf("") }
    var importedCount by remember { mutableStateOf(-1) }

    fun requestCode() {
        if (sending) return
        if (isServerDown) {
            code = ""
            status = "Sync is unavailable while servers are offline"
            error = ""
            Toast.makeText(context, status, Toast.LENGTH_SHORT).show()
            return
        }
        scope.launch {
            status = "Generating a one-time code…"
            error = ""
            sentCount = -1
            apiService.generateSyncCode()
                .onSuccess { response ->
                    code = response.code
                    expiresAt = response.expiresAt
                    now = System.currentTimeMillis()
                    status = "Waiting for the desktop to enter this code…"
                    generation += 1
                }
                .onFailure { failure ->
                    code = ""
                    status = "Could not generate a code."
                    error = failure.message ?: "Network error"
                }
        }
    }

    fun claimAndImport() {
        if (importing) return
        val code = importCode.filter { it.isDigit() }
        if (code.length != 6) {
            importStatus = "Enter the six-digit code shown in the desktop app."
            Toast.makeText(context, importStatus, Toast.LENGTH_SHORT).show()
            return
        }
        if (isServerDown) {
            importStatus = "Sync is unavailable while servers are offline"
            Toast.makeText(context, importStatus, Toast.LENGTH_SHORT).show()
            return
        }
        scope.launch {
            importing = true
            importStatus = "Claiming the code…"
            importedCount = -1
            error = ""
            apiService.claimSyncCode(code)
                .onSuccess {
                    importStatus = "Waiting for the desktop to send its history…"
                    val deadline = System.currentTimeMillis() + 60_000L
                    while (System.currentTimeMillis() < deadline) {
                        val bundleResult = withContext(Dispatchers.IO) {
                            apiService.getSyncBundle(code)
                        }
                        if (bundleResult.isSuccess) {
                            val bundle = bundleResult.getOrThrow()
                            withContext(Dispatchers.IO) {
                                DeviceSyncManager(context).importBundle(bundle)
                            }.onSuccess { count ->
                                importedCount = count
                                importStatus = "Imported $count message(s) from the desktop."
                            }.onFailure { failure ->
                                importStatus = "Could not import history."
                                error = failure.message ?: "Import failed"
                            }
                            break
                        }
                        delay(2000)
                    }
                    if (importStatus == "Waiting for the desktop to send its history…") {
                        importStatus = "The desktop did not send its history in time."
                    }
                }
                .onFailure { failure ->
                    importStatus = "Could not claim that code."
                    error = failure.message ?: "Network error"
                }
            importing = false
        }
    }

    LaunchedEffect(Unit) { requestCode() }

    LaunchedEffect(expiresAt) {
        while (true) {
            now = System.currentTimeMillis()
            delay(1000)
        }
    }

    LaunchedEffect(code, generation) {
        if (code.isBlank()) return@LaunchedEffect
        var claimed = false
        while (true) {
            if (isServerDown) {
                status = "Sync is unavailable while servers are offline"
                break
            }
            if (!claimed && expiresAt > 0 && System.currentTimeMillis() >= expiresAt) {
                status = "Code expired. Generate a new one."
                break
            }
            val result = withContext(Dispatchers.IO) { apiService.getSyncCodeStatus(code) }
            if (result.isSuccess) {
                val state = result.getOrNull()
                when (state?.status) {
                    "claimed" -> {
                        if (!claimed) {
                            claimed = true
                            sending = true
                            status = "Desktop connected. Preparing history…"
                            scope.launch {
                                try {
                                    val bundle = withContext(Dispatchers.IO) {
                                        DeviceSyncManager(context).buildBundle()
                                    }
                                    status = "Sending ${bundle.optInt("message_count", 0)} messages…"
                                    apiService.pushSyncBundle(code, bundle)
                                        .onSuccess { count ->
                                            sentCount = count
                                            sending = false
                                            status = "History sent. The desktop is importing it."
                                        }
                                        .onFailure { failure ->
                                            sending = false
                                            error = failure.message ?: "Upload failed"
                                            status = "Could not send history."
                                        }
                                } catch (failure: Exception) {
                                    sending = false
                                    error = failure.message ?: "Could not read local history"
                                    status = "Could not send history."
                                }
                            }
                        }
                    }
                    "ready" -> {
                        sending = false
                        status = "History sent. The desktop is importing it."
                        break
                    }
                    "expired" -> {
                        status = "Code expired. Generate a new one."
                        break
                    }
                    else -> {
                        // still pending - keep polling
                    }
                }
            }
            delay(2000)
        }
    }

    val remainingSeconds = if (expiresAt > 0) {
        ((expiresAt - now) / 1000L).coerceAtLeast(0L)
    } else 0L
    val countdown = "%d:%02d".format(remainingSeconds / 60, remainingSeconds % 60)

    LazyColumn(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        contentPadding = PaddingValues(vertical = 8.dp)
    ) {
        item { SettingsSectionHeader("Device Sync") }

        item {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .border(1.dp, CyberpunkTheme.DarkGray, RoundedCornerShape(12.dp)),
                color = CyberpunkTheme.DarkGray.copy(alpha = 0.5f)
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        "Show this code on your desktop client",
                        color = CyberpunkTheme.White,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        "Open Settings → Synchronization in the desktop client (Linux, Windows or Enterprise Linux) " +
                            "and enter the code below. Both devices must be signed into the same account. " +
                            "It is single-use and expires in five minutes.",
                        color = CyberpunkTheme.LightGray,
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                        textAlign = TextAlign.Center
                    )

                    if (code.isBlank()) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(28.dp),
                            color = CyberpunkTheme.PrimaryPurple,
                            strokeWidth = 2.dp
                        )
                    } else {
                        Text(
                            code,
                            style = MaterialTheme.typography.displayMedium.copy(
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 8.sp
                            ),
                            color = CyberpunkTheme.PrimaryPurple
                        )
                        Text(
                            if (remainingSeconds > 0) "Expires in $countdown" else "Expired",
                            color = if (remainingSeconds > 0) CyberpunkTheme.LightGray else CyberpunkTheme.ErrorRed,
                            fontSize = 11.sp
                        )
                    }

                    if (sending) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                color = CyberpunkTheme.PrimaryPurple,
                                strokeWidth = 2.dp
                            )
                            Text(status, color = CyberpunkTheme.LightGray, fontSize = 12.sp)
                        }
                    } else {
                        Text(
                            status,
                            color = if (error.isNotEmpty()) CyberpunkTheme.ErrorRed else CyberpunkTheme.LightGray,
                            fontSize = 12.sp,
                            textAlign = TextAlign.Center
                        )
                    }

                    if (sentCount >= 0) {
                        Text(
                            "$sentCount message(s) uploaded.",
                            color = CyberpunkTheme.SuccessGreen,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    if (error.isNotEmpty()) {
                        Text(error, color = CyberpunkTheme.ErrorRed, fontSize = 11.sp, textAlign = TextAlign.Center)
                    }

                    Button(
                        onClick = { requestCode() },
                        enabled = !sending,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = CyberpunkTheme.PrimaryPurple,
                            contentColor = CyberpunkTheme.White
                        )
                    ) {
                        Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Generate a new code")
                    }
                }
            }
        }

        item {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .border(1.dp, CyberpunkTheme.DarkGray, RoundedCornerShape(12.dp)),
                color = CyberpunkTheme.DarkGray.copy(alpha = 0.5f)
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        "Import from a desktop",
                        color = CyberpunkTheme.White,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        "If the desktop shows a pairing code, enter it here. " +
                            "Both devices must be signed into the same FreeTime account.",
                        color = CyberpunkTheme.LightGray,
                        fontSize = 12.sp,
                        lineHeight = 17.sp
                    )
                    OutlinedTextField(
                        value = importCode,
                        onValueChange = { value -> importCode = value.filter { it.isDigit() }.take(6) },
                        label = { Text("Desktop code") },
                        singleLine = true,
                        enabled = !importing,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (importing) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                color = CyberpunkTheme.PrimaryPurple,
                                strokeWidth = 2.dp
                            )
                            Text(importStatus, color = CyberpunkTheme.LightGray, fontSize = 12.sp)
                        }
                    } else if (importStatus.isNotBlank()) {
                        Text(
                            importStatus,
                            color = if (error.isNotEmpty()) CyberpunkTheme.ErrorRed else CyberpunkTheme.LightGray,
                            fontSize = 12.sp
                        )
                    }
                    if (importedCount >= 0) {
                        Text(
                            "$importedCount message(s) imported.",
                            color = CyberpunkTheme.SuccessGreen,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Button(
                        onClick = { claimAndImport() },
                        enabled = !importing && importCode.length == 6,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = CyberpunkTheme.PrimaryPurple,
                            contentColor = CyberpunkTheme.White
                        )
                    ) {
                        Text("Claim and import")
                    }
                }
            }
        }

        item { SettingsSectionHeader("How it works") }

        item {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .border(1.dp, CyberpunkTheme.DarkGray, RoundedCornerShape(12.dp)),
                color = CyberpunkTheme.DarkGray.copy(alpha = 0.5f)
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text("1. This phone creates a one-time code.", color = CyberpunkTheme.LightGray, fontSize = 12.sp)
                    Text("2. Enter the code on the desktop client.", color = CyberpunkTheme.LightGray, fontSize = 12.sp)
                    Text("3. This phone uploads its locally stored history.", color = CyberpunkTheme.LightGray, fontSize = 12.sp)
                    Text("4. The Linux client imports and re-encrypts it with its own key.", color = CyberpunkTheme.LightGray, fontSize = 12.sp)
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        "The bundle is only available while the code is valid. Nothing is uploaded until a desktop claims the code.",
                        color = CyberpunkTheme.GhostGray,
                        fontSize = 11.sp,
                        lineHeight = 16.sp
                    )
                }
            }
        }
    }
}

@Composable
fun AboutContent() {
    val context = LocalContext.current
    LazyColumn(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        contentPadding = PaddingValues(vertical = 8.dp)
    ) {
        item {
            SettingsSectionHeader("About FreeTime")
        }

        item {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .border(1.dp, CyberpunkTheme.DarkGray, RoundedCornerShape(12.dp)),
                color = CyberpunkTheme.DarkGray.copy(alpha = 0.5f)
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(
                        "FreeTime",
                        style = MaterialTheme.typography.headlineMedium.copy(
                            fontWeight = FontWeight.Bold
                        ),
                        color = CyberpunkTheme.White
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(24.dp)
                    ) {
                        Column {
                            Text("Version", color = CyberpunkTheme.LightGray, fontSize = 11.sp)
                            Text(com.freetime.app.utils.VersionCheckUtil.getDisplayVersion(), color = CyberpunkTheme.White, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                        }
                        Column {
                            Text("Build", color = CyberpunkTheme.LightGray, fontSize = 11.sp)
                            Text("Build 2026", color = CyberpunkTheme.White, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                        }
                    }

                    Text(
                        "A modern secure communication app with end-to-end encryption, built for privacy-conscious users.",
                        color = CyberpunkTheme.LightGray,
                        fontSize = 12.sp,
                        lineHeight = 18.sp
                    )
                }
            }
        }

        item {
            SettingsSectionHeader("Creator")
        }

        item {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .border(1.dp, CyberpunkTheme.DarkGray, RoundedCornerShape(12.dp)),
                color = CyberpunkTheme.DarkGray.copy(alpha = 0.5f)
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    horizontalAlignment = Alignment.Start
                ) {
                    Text(
                        "Developed by",
                        color = CyberpunkTheme.LightGray,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        "Coder",
                        color = CyberpunkTheme.White,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold
                    )

                    Text(
                        "Passionate about creating secure, modern communication tools. Available 24/7 for support.",
                        color = CyberpunkTheme.LightGray,
                        fontSize = 12.sp,
                        lineHeight = 16.sp,
                        modifier = Modifier.padding(top = 8.dp)
                    )
                }
            }
        }

        item {
            SettingsSectionHeader("Legal & Support")
        }

        item {
            SettingsClickableItem(
                icon = Icons.Filled.Description,
                title = "Terms of Service",
                description = "Read our terms and conditions",
                onClick = {
                    val intent = Intent(Intent.ACTION_VIEW, Uri.parse("https://freetime-official.org/terms"))
                    context.startActivity(intent)
                }
            )
        }

        item {
            SettingsClickableItem(
                icon = Icons.Filled.Public,
                title = "Visit Website",
                description = "Learn more about FreeTime",
                onClick = {
                    val intent = Intent(Intent.ACTION_VIEW, Uri.parse("https://freetime-official.org/"))
                    context.startActivity(intent)
                }
            )
        }

        item {
            SettingsClickableItem(
                icon = Icons.Filled.Email,
                title = "Send Feedback",
                description = "Email us at your-email@example.com",
                onClick = {
                    val intent = Intent(Intent.ACTION_SEND).apply {
                        type = "message/rfc822"
                        putExtra(Intent.EXTRA_EMAIL, arrayOf("your-email@example.com"))
                        putExtra(Intent.EXTRA_SUBJECT, "FreeTime Feedback & Suggestions")
                    }
                    context.startActivity(Intent.createChooser(intent, "Send Email"))
                }
            )
        }

        item {
            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}

@Composable
fun ShareContent(context: android.content.Context) {
    LazyColumn(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        contentPadding = PaddingValues(vertical = 8.dp)
    ) {
        item {
            SettingsSectionHeader("Share FreeTime")
        }

        item {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .border(1.dp, CyberpunkTheme.PrimaryPurple.copy(alpha = 0.3f), RoundedCornerShape(12.dp)),
                color = CyberpunkTheme.PrimaryPurple.copy(alpha = 0.08f)
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(
                        "Spread the Word",
                        style = MaterialTheme.typography.headlineSmall.copy(
                            fontWeight = FontWeight.Bold,
                            fontSize = 16.sp
                        ),
                        color = CyberpunkTheme.White
                    )

                    Text(
                        "Share FreeTime with your friends and help us build a privacy-first community.",
                        color = CyberpunkTheme.LightGray,
                        fontSize = 12.sp,
                        lineHeight = 18.sp
                    )
                }
            }
        }

        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                ShareOption(
                    icon = Icons.Filled.Share,
                    title = "Share App",
                    description = "Send to friends via messaging apps",
                    onClick = {
                        val shareIntent = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_TEXT, "Check out FreeTime - A secure communication app! Download it now.")
                        }
                        context.startActivity(Intent.createChooser(shareIntent, "Share FreeTime"))
                    }
                )

                ShareOption(
                    icon = Icons.Filled.OpenInBrowser,
                    title = "Visit Website",
                    description = "Learn more about FreeTime",
                    onClick = {
                        val intent = Intent(Intent.ACTION_VIEW, Uri.parse("https://freetime-official.org/"))
                        context.startActivity(intent)
                    }
                )

                ShareOption(
                    icon = Icons.Filled.Code,
                    title = "View Source Code",
                    description = "FreeTime source code",
                    onClick = {
                        val intent = Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/coderguy787/FreeTime"))
                        context.startActivity(intent)
                    }
                )

            }
        }

        item {
            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}

@Composable
fun ThemeOption(
    label: String,
    isSelected: Boolean,
    onClick: () -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable { onClick() }
            .border(
                width = if (isSelected) 2.dp else 1.dp,
                color = if (isSelected) CyberpunkTheme.PrimaryPurple else CyberpunkTheme.MediumGray,
                shape = RoundedCornerShape(10.dp)
            ),
        color = if (isSelected) CyberpunkTheme.PrimaryPurple.copy(alpha = 0.15f) else CyberpunkTheme.DarkGray.copy(alpha = 0.3f)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Surface(
                modifier = Modifier.size(32.dp),
                shape = RoundedCornerShape(8.dp),
                color = if (label == "Dark") CyberpunkTheme.DarkGray
                        else if (label == "Light") Color(0xFFF0F0F0)
                        else CyberpunkTheme.MediumGray,
                shadowElevation = 4.dp
            ) {}

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    label,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    color = CyberpunkTheme.White
                )
            }

            if (isSelected) {
                Icon(
                    Icons.Filled.Check,
                    contentDescription = "Selected",
                    tint = CyberpunkTheme.PrimaryPurple,
                    modifier = Modifier.size(20.dp)
                )
            }
        }
    }
}

@Composable
fun ColorOption(
    label: String,
    colorCode: Color,
    isSelected: Boolean,
    onClick: () -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable { onClick() }
            .border(
                width = if (isSelected) 2.dp else 1.dp,
                color = if (isSelected) colorCode else CyberpunkTheme.MediumGray,
                shape = RoundedCornerShape(10.dp)
            ),
        color = if (isSelected) colorCode.copy(alpha = 0.15f) else CyberpunkTheme.DarkGray.copy(alpha = 0.3f)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Surface(
                modifier = Modifier.size(32.dp),
                shape = RoundedCornerShape(8.dp),
                color = colorCode,
                shadowElevation = 4.dp
            ) {}

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    label,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    color = CyberpunkTheme.White
                )
            }

            if (isSelected) {
                Icon(
                    Icons.Filled.Check,
                    contentDescription = "Selected",
                    tint = colorCode,
                    modifier = Modifier.size(20.dp)
                )
            }
        }
    }
}

@Composable
fun ShareOption(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    description: String,
    onClick: () -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable { onClick() }
            .border(1.dp, CyberpunkTheme.PrimaryPurple.copy(alpha = 0.3f), RoundedCornerShape(10.dp)),
        color = CyberpunkTheme.DarkGray.copy(alpha = 0.3f)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                icon,
                contentDescription = title,
                tint = CyberpunkTheme.PrimaryPurple,
                modifier = Modifier.size(24.dp)
            )

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    title,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    color = CyberpunkTheme.White
                )
                Text(
                    description,
                    fontSize = 11.sp,
                    color = CyberpunkTheme.LightGray
                )
            }

            Icon(
                Icons.Filled.ChevronRight,
                contentDescription = "Open",
                tint = CyberpunkTheme.PrimaryPurple.copy(alpha = 0.6f),
                modifier = Modifier.size(18.dp)
            )
        }
    }
}

@Composable
fun SettingsSectionHeader(
    title: String,
    isDanger: Boolean = false
) {
    Text(
        title.uppercase(),
        style = MaterialTheme.typography.labelSmall.copy(
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 1.sp
        ),
        color = if (isDanger) Color(0xFFFF4444) else CyberpunkTheme.PrimaryPurple,
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 12.dp, horizontal = 4.dp)
    )
}

@Composable
fun SettingsToggleItem(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    description: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    fontSizeMultiplier: Float = 1.0f,
    spacingMultiplier: Float = 1.0f,
    accentColor: androidx.compose.ui.graphics.Color = CyberpunkTheme.PrimaryPurple
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .border(1.dp, CyberpunkTheme.MediumGray.copy(alpha = 0.2f), RoundedCornerShape(10.dp)),
        color = CyberpunkTheme.DarkGray.copy(alpha = 0.3f)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp * spacingMultiplier),
            horizontalArrangement = Arrangement.spacedBy(12.dp * spacingMultiplier),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                icon,
                contentDescription = title,
                tint = accentColor,
                modifier = Modifier.size(24.dp)
            )

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    title,
                    fontSize = 14.sp * fontSizeMultiplier,
                    fontWeight = FontWeight.Bold,
                    color = CyberpunkTheme.White
                )
                Text(
                    description,
                    fontSize = 11.sp * fontSizeMultiplier,
                    color = CyberpunkTheme.LightGray
                )
            }

            Switch(
                checked = checked,
                onCheckedChange = onCheckedChange,
                modifier = Modifier.size(48.dp, 24.dp)
            )
        }
    }
}

@Composable
fun SettingsClickableItem(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    description: String,
    onClick: () -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable { onClick() }
            .border(1.dp, CyberpunkTheme.MediumGray.copy(alpha = 0.2f), RoundedCornerShape(10.dp)),
        color = CyberpunkTheme.DarkGray.copy(alpha = 0.3f)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                icon,
                contentDescription = title,
                tint = CyberpunkTheme.PrimaryPurple,
                modifier = Modifier.size(24.dp)
            )

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    title,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    color = CyberpunkTheme.White
                )
                Text(
                    description,
                    fontSize = 11.sp,
                    color = CyberpunkTheme.LightGray
                )
            }

            Icon(
                Icons.Filled.ChevronRight,
                contentDescription = "Navigate",
                tint = CyberpunkTheme.PrimaryPurple.copy(alpha = 0.6f),
                modifier = Modifier.size(18.dp)
            )
        }
    }
}

@Composable
fun SettingsDangerItem(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    description: String,
    onClick: () -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable { onClick() }
            .border(1.dp, CyberpunkTheme.PrimaryPurple.copy(alpha = 0.3f), RoundedCornerShape(10.dp)),
        color = CyberpunkTheme.PrimaryPurple.copy(alpha = 0.08f)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                icon,
                contentDescription = title,
                tint = CyberpunkTheme.PrimaryPurple,
                modifier = Modifier.size(24.dp)
            )

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    title,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    color = CyberpunkTheme.White
                )
                Text(
                    description,
                    fontSize = 11.sp,
                    color = CyberpunkTheme.LightGray
                )
            }

            Icon(
                Icons.Filled.ChevronRight,
                contentDescription = "Navigate",
                tint = CyberpunkTheme.PrimaryPurple.copy(alpha = 0.6f),
                modifier = Modifier.size(18.dp)
            )
        }
    }
}


// ---------------------------------------------------------------------------
// In-app admin panel — visible ONLY to accounts with the ADMIN role.
// The backend enforces the role server-side for every admin endpoint.
// ---------------------------------------------------------------------------

@Composable
fun AdminPanelContent() {
    val context = LocalContext.current
    val prefs = remember { com.freetime.app.data.local.SharedPreferencesHelper(context) }
    val apiService = remember { FreeTimeApiService(context) }
    val scope = rememberCoroutineScope()
    val currentUserId = remember { prefs.getUserId() }

    var section by remember { mutableStateOf("OVERVIEW") }
    var stats by remember { mutableStateOf<AdminStats?>(null) }
    var users by remember { mutableStateOf<List<AdminUserInfo>>(emptyList()) }
    var isLoading by remember { mutableStateOf(true) }
    var loadingError by remember { mutableStateOf("") }
    var searchQuery by remember { mutableStateOf("") }
    var actionBusy by remember { mutableStateOf(false) }

    // single dialog state machine: MENU / ROLE / STATUS / PASSWORD / DELETE / FORCE
    var actionUser by remember { mutableStateOf<AdminUserInfo?>(null) }
    var dialogMode by remember { mutableStateOf<String?>(null) }
    var dialogText by remember { mutableStateOf("") }

    fun showToast(msg: String) {
        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
    }

    fun loadData() {
        scope.launch {
            isLoading = true
            loadingError = ""
            val statsResult = apiService.getAdminStats()
            val usersResult = apiService.getAdminUsers()
            statsResult.onSuccess { stats = it }
            usersResult.onSuccess { users = it }
            if (statsResult.isFailure && usersResult.isFailure) {
                loadingError = "Failed to load admin data. Check your connection and admin rights."
            }
            isLoading = false
        }
    }

    fun performAction(description: String, action: suspend () -> Result<Unit>) {
        scope.launch {
            actionBusy = true
            val result = action()
            actionBusy = false
            result.onSuccess {
                showToast(description + " \u2713")
                actionUser = null
                dialogMode = null
            }.onFailure { e ->
                Log.e("AdminPanel", "Action failed: ${e.message}")
                showToast("Failed: ${e.message}")
            }
            loadData()
        }
    }

    LaunchedEffect(Unit) { loadData() }

    val filteredUsers = users.filter { user ->
        val q = searchQuery.trim().lowercase()
        q.isEmpty() ||
            user.username.lowercase().contains(q) ||
            user.name.lowercase().contains(q) ||
            user.email.lowercase().contains(q)
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // section selector
        item {
            Spacer(modifier = Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("OVERVIEW" to Icons.Filled.Dashboard, "USERS" to Icons.Filled.People).forEach { (label, icon) ->
                    Surface(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { section = label }
                            .border(
                                width = if (section == label) 2.dp else 1.dp,
                                color = if (section == label) CyberpunkTheme.PrimaryPurple else CyberpunkTheme.MediumGray.copy(alpha = 0.3f),
                                shape = RoundedCornerShape(8.dp)
                            ),
                        color = if (section == label) CyberpunkTheme.PrimaryPurple.copy(alpha = 0.2f) else Color.Transparent
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(icon, contentDescription = null, tint = if (section == label) CyberpunkTheme.PrimaryPurple else CyberpunkTheme.LightGray, modifier = Modifier.size(16.dp))
                            Text(
                                label,
                                style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp, fontWeight = FontWeight.Bold),
                                color = if (section == label) CyberpunkTheme.PrimaryPurple else CyberpunkTheme.LightGray
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.weight(1f))

                IconButton(onClick = { loadData() }, modifier = Modifier.size(32.dp)) {
                    Icon(
                        Icons.Filled.Refresh,
                        contentDescription = "Refresh",
                        tint = CyberpunkTheme.PrimaryPurple,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }

        item {
            SettingsSectionHeader("Admin Panel")
        }

        if (isLoading) {
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 40.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    CircularProgressIndicator(color = CyberpunkTheme.PrimaryPurple, modifier = Modifier.size(28.dp))
                    Spacer(modifier = Modifier.height(12.dp))
                    Text("Loading admin data…", fontSize = 12.sp, color = CyberpunkTheme.LightGray)
                }
            }
        } else if (loadingError.isNotEmpty()) {
            item {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(10.dp),
                    color = CyberpunkTheme.ErrorRed.copy(alpha = 0.1f)
                ) {
                    Text(
                        loadingError,
                        color = CyberpunkTheme.ErrorRed,
                        fontSize = 13.sp,
                        modifier = Modifier.padding(12.dp)
                    )
                }
            }
        } else if (section == "OVERVIEW") {
            val currentStats = stats
            if (currentStats != null) {
                item {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        AdminStatCard("Total Users", currentStats.totalUsers.toString(), Icons.Filled.People, CyberpunkTheme.CyberCyan, Modifier.weight(1f))
                        AdminStatCard("Online Now", currentStats.onlineUsers.toString(), Icons.Filled.Wifi, CyberpunkTheme.SuccessGreen, Modifier.weight(1f))
                    }
                }
                item {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        AdminStatCard("Admins", currentStats.admins.toString(), Icons.Filled.Shield, CyberpunkTheme.PrimaryPurple, Modifier.weight(1f))
                        AdminStatCard("Moderators", currentStats.moderators.toString(), Icons.Filled.Star, CyberpunkTheme.WarningOrange, Modifier.weight(1f))
                    }
                }
                item {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        AdminStatCard("Open Reports", currentStats.openReports.toString(), Icons.Filled.Report, CyberpunkTheme.ErrorRed, Modifier.weight(1f))
                        AdminStatCard("VIP Users", currentStats.vipUsers.toString(), Icons.Filled.EmojiEvents, CyberpunkTheme.PrimaryMagenta, Modifier.weight(1f))
                    }
                }
                item {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        AdminStatCard("Connected Peers", "${currentStats.connectedPeers}/${currentStats.totalPeers}", Icons.Filled.DeviceHub, CyberpunkTheme.AquaCyan, Modifier.weight(1f))
                        AdminStatCard("WS Queue", "${currentStats.queueActive}/${currentStats.queueMaximum}", Icons.Filled.Dns, CyberpunkTheme.CyberCyan, Modifier.weight(1f))
                    }
                }
                item {
                    Spacer(modifier = Modifier.height(8.dp))
                    SettingsClickableItem(
                        icon = Icons.Filled.People,
                        title = "Manage Users",
                        description = "Open the user list to moderate accounts",
                        onClick = { section = "USERS" }
                    )
                }
            }
        } else {
            item {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    placeholder = { Text("Search username / name / email", fontSize = 12.sp, color = CyberpunkTheme.GhostGray) },
                    leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null, tint = CyberpunkTheme.GhostGray, modifier = Modifier.size(18.dp)) },
                    trailingIcon = {
                        if (searchQuery.isNotEmpty()) {
                            IconButton(onClick = { searchQuery = "" }) {
                                Icon(Icons.Filled.Close, contentDescription = "Clear", tint = CyberpunkTheme.GhostGray, modifier = Modifier.size(16.dp))
                            }
                        }
                    },
                    singleLine = true,
                    textStyle = androidx.compose.ui.text.TextStyle(fontSize = 13.sp, color = CyberpunkTheme.White),
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(10.dp)
                )
            }

            if (filteredUsers.isEmpty()) {
                item {
                    Text(
                        "No users match your search",
                        fontSize = 13.sp,
                        color = CyberpunkTheme.LightGray,
                        modifier = Modifier.padding(vertical = 20.dp)
                    )
                }
            } else {
                items(filteredUsers.size) { index ->
                    val user = filteredUsers[index]
                    AdminUserRow(
                        user = user,
                        isSelf = user.id == currentUserId,
                        onClick = {
                            actionUser = user
                            dialogMode = "MENU"
                            dialogText = ""
                        }
                    )
                }
            }
        }

        item { Spacer(modifier = Modifier.height(24.dp)) }
    }

    // ---------------- admin action dialog ----------------
    val dialogUser = actionUser
    if (dialogUser != null && dialogMode != null) {
        AlertDialog(
            onDismissRequest = {
                actionUser = null
                dialogMode = null
            },
            containerColor = Color(0xFF1A1A2E),
            title = { Text(dialogUser.username, color = CyberpunkTheme.White, fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "${dialogUser.name} · ${dialogUser.email}" +
                            "\nRole: ${dialogUser.role} · " + (if (dialogUser.isOnline) "online" else "offline") +
                            (if (dialogUser.status == "suspended") " · SUSPENDED" else ""),
                        color = CyberpunkTheme.LightGray,
                        fontSize = 12.sp
                    )

                    when (dialogMode) {
                        "MENU" -> {
                            if (dialogUser.id == currentUserId) {
                                Text(
                                    "This is your own account. Role changes, force logout and deletion are disabled for safety.",
                                    color = CyberpunkTheme.WarningOrange, fontSize = 12.sp
                                )
                            } else {
                            AdminDialogAction("Change role", Icons.Filled.Shield) { dialogMode = "ROLE" }
                            AdminDialogAction(
                                if (dialogUser.status == "suspended") "Reactivate account" else "Suspend account",
                                Icons.Filled.Block
                            ) {
                                val newStatus = if (dialogUser.status == "suspended") "active" else "suspended"
                                dialogMode = null
                                actionUser = null
                                performAction("Status updated to $newStatus") {
                                    apiService.adminUpdateUser(userId = dialogUser.id, status = newStatus)
                                }
                            }
                            AdminDialogAction("Force logout all devices", Icons.Filled.ExitToApp) { dialogMode = "FORCE" }
                            AdminDialogAction("Reset password", Icons.Filled.Lock) { dialogMode = "PASSWORD" }
                            AdminDialogAction("Delete account", Icons.Filled.DeleteForever, danger = true) { dialogMode = "DELETE" }
                            }
                        }
                        "ROLE" -> {
                            Text("Select the new role for this account:", color = CyberpunkTheme.LightGray, fontSize = 12.sp)
                            listOf("USER", "MODERATOR", "ADMIN").forEach { role ->
                                Surface(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(6.dp))
                                        .clickable {
                                            dialogMode = null
                                            actionUser = null
                                            performAction("Role set to $role") {
                                                apiService.adminUpdateUser(userId = dialogUser.id, role = role)
                                            }
                                        }
                                        .border(1.dp, CyberpunkTheme.MediumGray.copy(alpha = 0.3f), RoundedCornerShape(6.dp)),
                                    color = CyberpunkTheme.DarkGray.copy(alpha = 0.3f)
                                ) {
                                    Row(
                                        modifier = Modifier.padding(10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Icon(Icons.Filled.Star, contentDescription = null, tint = CyberpunkTheme.PrimaryPurple, modifier = Modifier.size(16.dp))
                                        Text(role, color = CyberpunkTheme.White, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                                    }
                                }
                            }
                        }
                        "FORCE" -> {
                            Text(
                                "Terminate every active session of ${'\u00A0'}${dialogUser.username} and remove their notification registrations? The user will be signed out on all devices.",
                                color = CyberpunkTheme.LightGray, fontSize = 12.sp
                            )
                        }
                        "PASSWORD" -> {
                            Text("New password (5–15 characters):", color = CyberpunkTheme.LightGray, fontSize = 12.sp)
                            OutlinedTextField(
                                value = dialogText,
                                onValueChange = { dialogText = it },
                                singleLine = true,
                                textStyle = androidx.compose.ui.text.TextStyle(fontSize = 13.sp, color = CyberpunkTheme.White),
                                visualTransformation = PasswordVisualTransformation(),
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                        "DELETE" -> {
                            Text(
                                "PERMANENTLY delete ${'\u00A0'}${dialogUser.username}'s account, messages and data? This cannot be undone.",
                                color = CyberpunkTheme.ErrorRed, fontSize = 12.sp, fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            },
            confirmButton = {
                when (dialogMode) {
                    "MENU", "ROLE" -> {
                        TextButton(onClick = { dialogMode = null; dialogText = "" }) { Text("Close", color = CyberpunkTheme.PrimaryPurple) }
                    }
                    "FORCE" -> {
                        Row {
                            TextButton(onClick = { dialogMode = "MENU" }) { Text("Back", color = CyberpunkTheme.LightGray) }
                            TextButton(
                                enabled = !actionBusy,
                                onClick = {
                                    dialogMode = null; actionUser = null
                                    performAction("User force logged out") {
                                        apiService.adminForceLogout(dialogUser.id)
                                    }
                                }
                            ) { Text("Force logout", color = CyberpunkTheme.ErrorRed) }
                        }
                    }
                    "PASSWORD" -> {
                        Row {
                            TextButton(onClick = { dialogMode = "MENU"; dialogText = "" }) { Text("Back", color = CyberpunkTheme.LightGray) }
                            TextButton(
                                enabled = !actionBusy && dialogText.length in 5..15,
                                onClick = {
                                    val pwd = dialogText
                                    dialogMode = null; dialogText = ""; actionUser = null
                                    performAction("Password reset") {
                                        apiService.adminUpdateUser(userId = dialogUser.id, password = pwd)
                                    }
                                }
                            ) { Text("Reset", color = CyberpunkTheme.PrimaryPurple) }
                        }
                    }
                    "DELETE" -> {
                        Row {
                            TextButton(onClick = { dialogMode = "MENU" }) { Text("Back", color = CyberpunkTheme.LightGray) }
                            TextButton(
                                enabled = !actionBusy,
                                onClick = {
                                    dialogMode = null; actionUser = null
                                    performAction("Account deleted") {
                                        apiService.adminDeleteUser(dialogUser.id)
                                    }
                                }
                            ) { Text("Delete forever", color = CyberpunkTheme.ErrorRed) }
                        }
                    }
                    else -> {
                        TextButton(onClick = { dialogMode = null; dialogText = "" }) { Text("Close", color = CyberpunkTheme.PrimaryPurple) }
                    }
                }
            }
        )
    }
}

@Composable
private fun AdminStatCard(
    label: String,
    value: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    color: Color,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier
            .border(1.dp, CyberpunkTheme.MediumGray.copy(alpha = 0.2f), RoundedCornerShape(10.dp)),
        shape = RoundedCornerShape(10.dp),
        color = CyberpunkTheme.DarkGray.copy(alpha = 0.3f)
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(16.dp))
                Text(label, fontSize = 10.sp, color = CyberpunkTheme.TextSecondary, fontWeight = FontWeight.Bold)
            }
            Text(value, fontSize = 22.sp, fontWeight = FontWeight.Bold, color = CyberpunkTheme.White)
        }
    }
}

@Composable
private fun AdminUserRow(
    user: AdminUserInfo,
    isSelf: Boolean,
    onClick: () -> Unit
) {
    val roleColor = when (user.role.uppercase()) {
        "ADMIN" -> CyberpunkTheme.ErrorRed
        "MODERATOR" -> CyberpunkTheme.WarningOrange
        else -> CyberpunkTheme.GhostGray
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable { onClick() }
            .border(1.dp, CyberpunkTheme.MediumGray.copy(alpha = 0.2f), RoundedCornerShape(10.dp)),
        color = CyberpunkTheme.DarkGray.copy(alpha = 0.3f)
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .background(CyberpunkTheme.PrimaryPurple.copy(alpha = 0.2f), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    user.username.take(1).uppercase(),
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    color = CyberpunkTheme.PrimaryPurple
                )
            }

            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        user.username,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        color = CyberpunkTheme.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (user.role.uppercase() != "USER") {
                        Text(
                            user.role.uppercase(),
                            fontSize = 9.sp,
                            fontWeight = FontWeight.Bold,
                            color = roleColor,
                            modifier = Modifier
                                .background(roleColor.copy(alpha = 0.15f), RoundedCornerShape(4.dp))
                                .padding(horizontal = 5.dp, vertical = 2.dp)
                        )
                    }
                    if (user.status == "suspended") {
                        Text(
                            "SUSPENDED",
                            fontSize = 9.sp,
                            fontWeight = FontWeight.Bold,
                            color = CyberpunkTheme.ErrorRed,
                            modifier = Modifier
                                .background(CyberpunkTheme.ErrorRed.copy(alpha = 0.15f), RoundedCornerShape(4.dp))
                                .padding(horizontal = 5.dp, vertical = 2.dp)
                        )
                    }
                }
                Text(
                    (user.name.ifEmpty { user.email }) + if (isSelf) " · you" else "",
                    fontSize = 11.sp,
                    color = CyberpunkTheme.LightGray,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            // online indicator
            Box(
                modifier = Modifier
                    .size(10.dp)
                    .background(
                        if (user.isOnline) CyberpunkTheme.SuccessGreen else CyberpunkTheme.GhostGray.copy(alpha = 0.4f),
                        CircleShape
                    )
            )

            Icon(Icons.Filled.ChevronRight, contentDescription = "Actions", tint = CyberpunkTheme.PrimaryPurple.copy(alpha = 0.6f), modifier = Modifier.size(18.dp))
        }
    }
}

@Composable
private fun AdminDialogAction(
    title: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    danger: Boolean = false,
    onClick: () -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(6.dp))
            .clickable { onClick() }
            .border(1.dp, CyberpunkTheme.MediumGray.copy(alpha = 0.3f), RoundedCornerShape(6.dp)),
        color = CyberpunkTheme.DarkGray.copy(alpha = 0.3f)
    ) {
        Row(
            modifier = Modifier.padding(10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                icon,
                contentDescription = null,
                tint = if (danger) CyberpunkTheme.ErrorRed else CyberpunkTheme.PrimaryPurple,
                modifier = Modifier.size(16.dp)
            )
            Text(
                title,
                fontSize = 13.sp,
                color = if (danger) CyberpunkTheme.ErrorRed else CyberpunkTheme.White,
                fontWeight = FontWeight.Bold
            )
        }
    }
}
