package com.freetime.app.data.local.database

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Adds the offline contact profile snapshot and the metadata needed to replay
 * offline private messages with their sticker/reply information intact.
 */
object Migration_7_8 : Migration(7, 8) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS contact_profiles (
                userId TEXT NOT NULL PRIMARY KEY,
                username TEXT NOT NULL DEFAULT '',
                displayName TEXT NOT NULL DEFAULT '',
                avatar TEXT,
                bio TEXT NOT NULL DEFAULT '',
                pronouns TEXT NOT NULL DEFAULT '',
                banner TEXT,
                role TEXT NOT NULL DEFAULT '',
                tags TEXT NOT NULL DEFAULT '[]',
                status TEXT NOT NULL DEFAULT '',
                lastSeen TEXT NOT NULL DEFAULT '',
                updatedAt INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent()
        )

        db.execSQL("ALTER TABLE offline_queue ADD COLUMN senderId TEXT NOT NULL DEFAULT ''")
        db.execSQL("ALTER TABLE offline_queue ADD COLUMN localMessageId TEXT NOT NULL DEFAULT ''")
        db.execSQL("ALTER TABLE offline_queue ADD COLUMN replyToMessageId TEXT")
        db.execSQL("ALTER TABLE offline_queue ADD COLUMN replyToUsername TEXT")
        db.execSQL("ALTER TABLE offline_queue ADD COLUMN replyToText TEXT")
        db.execSQL("ALTER TABLE offline_queue ADD COLUMN stickerId TEXT")
        db.execSQL("ALTER TABLE offline_queue ADD COLUMN packId TEXT")
        db.execSQL("ALTER TABLE offline_queue ADD COLUMN stickerEmoji TEXT")
    }
}
