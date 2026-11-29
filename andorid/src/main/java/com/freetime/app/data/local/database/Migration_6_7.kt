package com.freetime.app.data.local.database

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

object Migration_6_7 : Migration(6, 7) {
    override fun migrate(db: SupportSQLiteDatabase) {
        // new table: offline p2p peers discovered on the local network
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS p2p_peers (
                userId TEXT NOT NULL PRIMARY KEY,
                peerToken TEXT,
                displayName TEXT,
                serviceName TEXT,
                hostAddress TEXT,
                hostPort INTEGER NOT NULL DEFAULT 0,
                lastSeenAt INTEGER NOT NULL DEFAULT 0,
                directSupported INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent()
        )
    }
}
