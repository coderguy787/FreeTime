package com.freetime.app.data.local.database

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * Offline snapshot of another user's public profile.
 *
 * The server is the source of truth when it is reachable, but a singular
 * private chat must keep the last known identity of its peer when the servers
 * are down. Only non-empty values are written, so a partial/empty API response
 * can never erase a previously cached avatar, banner, pronouns, role or tags.
 */
@Entity(tableName = "contact_profiles")
data class ContactProfileEntity(
    @PrimaryKey val userId: String = "",
    val username: String = "",
    val displayName: String = "",
    val avatar: String? = null,
    val bio: String = "",
    val pronouns: String = "",
    val banner: String? = null,
    val role: String = "",
    val tags: String = "[]",
    val status: String = "",
    val lastSeen: String = "",
    val updatedAt: Long = System.currentTimeMillis()
)
