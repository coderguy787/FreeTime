package com.freetime.app.ui.screens

import androidx.compose.ui.graphics.Color
import com.freetime.app.ui.theme.PrimaryMagenta

/**
 * Profile snapshot displayed by [UserProfileScreen]. Stands alone from the REST
 * models so the screen can be rendered with fallback values until the profile
 * detail request completes.
 */
data class UserProfile(
    val id: String,
    val name: String,
    val username: String,
    val status: String = "",
    val bio: String = "",
    val lastSeen: String = "",
    val avatarColor: Color = PrimaryMagenta,
    val isVerified: Boolean = false,
    val isBlocked: Boolean = false,
    val isMuted: Boolean = false,
    val sharedChats: Int = 0,
    val totalMessages: Int = 0,
    val commonGroups: Int = 0
)