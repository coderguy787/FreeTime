package com.freetime.app.data.local.database

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "p2p_peers")
data class P2PPeerEntity(
    @PrimaryKey val userId: String = "",
    val peerToken: String? = null,
    val displayName: String? = null,
    val serviceName: String? = null,
    val hostAddress: String? = null,
    val hostPort: Int = 0,
    val lastSeenAt: Long = 0L,
    val directSupported: Boolean = false
)
