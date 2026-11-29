package com.freetime.app.data.local.database

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        ChatEntity::class,
        MessageEntity::class,
        GroupEntity::class,
        GroupMemberEntity::class,
        RoomEntity::class,
        FriendRequestEntity::class,
        FriendEntity::class,
        ContactProfileEntity::class,
        MediaEntity::class,
        DeleteRequestEntity::class,
        DeleteApprovalEntity::class,
        OfflineQueueEntity::class,
        CallHistoryEntity::class,
        SyncStateEntity::class,
        P2PPeerEntity::class
    ],
    version = 9
)
abstract class FreeTimeDatabase : RoomDatabase() {
    abstract fun chatDao(): ChatDao
    abstract fun messageDao(): MessageDao
    abstract fun groupDao(): GroupDao
    abstract fun groupMemberDao(): GroupMemberDao
    abstract fun roomDao(): RoomDao

    @Deprecated("Use roomDao()")
    fun channelDao(): RoomDao = roomDao()
    abstract fun friendRequestDao(): FriendRequestDao
    abstract fun friendDao(): FriendDao
    abstract fun contactProfileDao(): ContactProfileDao
    abstract fun mediaDao(): MediaDao
    abstract fun deleteRequestDao(): DeleteRequestDao
    abstract fun deleteApprovalDao(): DeleteApprovalDao
    abstract fun offlineQueueDao(): OfflineQueueDao
    abstract fun callHistoryDao(): CallHistoryDao
    abstract fun syncStateDao(): SyncStateDao
    abstract fun p2pPeerDao(): P2PPeerDao

    companion object {
        // single shared database instance
        @Volatile
        private var instance: FreeTimeDatabase? = null

        fun getInstance(context: Context): FreeTimeDatabase {
            return instance ?: synchronized(this) {
                instance ?: createDatabase(context).also { instance = it }
            }
        }

        private fun createDatabase(context: Context): FreeTimeDatabase {
            return Room.databaseBuilder(
                context.applicationContext,
                FreeTimeDatabase::class.java,
                "freetime_local_db"
            )
                .addMigrations(
                    Migration_1_2, Migration_2_3, Migration_3_4,
                    Migration_4_5, Migration_5_6, Migration_6_7, Migration_7_8,
                    Migration_8_9
                )
                // fallback migration, drops local data
                .fallbackToDestructiveMigration()
                .build()
        }
    }
}
