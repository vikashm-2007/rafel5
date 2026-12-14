package com.example.memory

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        ConversationTurnEntity::class,
        UserMemoryEntity::class,
        NoteEntity::class,
        ReminderEntity::class,
        ExpenseEntity::class,
        RuleEntity::class,
        ActivityHistoryEntity::class,
        ScheduledTaskEntity::class,
        AutoReplyLogEntity::class
    ],
    version = 5,
    exportSchema = true
)
abstract class RafelMemoryDatabase : RoomDatabase() {
    abstract fun memoryDao(): MemoryDao
    abstract fun ruleDao(): RuleDao

    companion object {
        @Volatile
        private var INSTANCE: RafelMemoryDatabase? = null

        val MIGRATION_1_2: Migration = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                if (!tableExists(db, "conversation_turns")) {
                    db.execSQL(
                        """
                        CREATE TABLE IF NOT EXISTS `conversation_turns` (
                            `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                            `role` TEXT NOT NULL,
                            `text` TEXT NOT NULL,
                            `messageType` TEXT NOT NULL,
                            `timestamp` INTEGER NOT NULL
                        )
                        """.trimIndent()
                    )
                } else if (!columnExists(db, "conversation_turns", "messageType")) {
                    db.execSQL(
                        "ALTER TABLE `conversation_turns` ADD COLUMN `messageType` TEXT NOT NULL DEFAULT 'USER_TEXT'"
                    )
                }

                if (!tableExists(db, "user_memories")) {
                    db.execSQL(
                        """
                        CREATE TABLE IF NOT EXISTS `user_memories` (
                            `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                            `key` TEXT NOT NULL,
                            `value` TEXT NOT NULL,
                            `category` TEXT NOT NULL,
                            `updatedAt` INTEGER NOT NULL
                        )
                        """.trimIndent()
                    )
                } else if (!columnExists(db, "user_memories", "category")) {
                    db.execSQL(
                        "ALTER TABLE `user_memories` ADD COLUMN `category` TEXT NOT NULL DEFAULT 'general'"
                    )
                }
            }

            private fun tableExists(db: SupportSQLiteDatabase, tableName: String): Boolean {
                db.query(
                    "SELECT name FROM sqlite_master WHERE type = 'table' AND name = ?",
                    arrayOf(tableName)
                ).use { cursor ->
                    return cursor.moveToFirst()
                }
            }

            private fun columnExists(
                db: SupportSQLiteDatabase,
                tableName: String,
                columnName: String
            ): Boolean {
                db.query("PRAGMA table_info(`$tableName`)").use { cursor ->
                    val nameIndex = cursor.getColumnIndex("name")
                    if (nameIndex < 0) return false
                    while (cursor.moveToNext()) {
                        if (cursor.getString(nameIndex) == columnName) {
                            return true
                        }
                    }
                    return false
                }
            }
        }

        val MIGRATION_2_3: Migration = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `notes` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `content` TEXT NOT NULL,
                        `createdAt` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `reminders` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `title` TEXT NOT NULL,
                        `triggerAtMillis` INTEGER NOT NULL,
                        `isCompleted` INTEGER NOT NULL DEFAULT 0,
                        `createdAt` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
            }
        }

        val MIGRATION_3_4: Migration = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `expenses` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `amount` REAL NOT NULL,
                        `category` TEXT NOT NULL,
                        `note` TEXT NOT NULL DEFAULT '',
                        `timestamp` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
            }
        }

        val MIGRATION_4_5: Migration = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `user_rules` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `ruleText` TEXT NOT NULL,
                        `category` TEXT NOT NULL DEFAULT 'style',
                        `isActive` INTEGER NOT NULL DEFAULT 1,
                        `createdAt` INTEGER NOT NULL,
                        `updatedAt` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `activity_history` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `toolName` TEXT NOT NULL,
                        `summary` TEXT NOT NULL,
                        `status` TEXT NOT NULL DEFAULT 'SUCCESS',
                        `timestamp` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `scheduled_tasks` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `title` TEXT NOT NULL,
                        `actionType` TEXT NOT NULL DEFAULT 'briefing',
                        `actionPayload` TEXT NOT NULL DEFAULT '',
                        `hour` INTEGER NOT NULL DEFAULT 8,
                        `minute` INTEGER NOT NULL DEFAULT 0,
                        `isDaily` INTEGER NOT NULL DEFAULT 1,
                        `isEnabled` INTEGER NOT NULL DEFAULT 1,
                        `lastTriggeredAt` INTEGER NOT NULL DEFAULT 0,
                        `createdAt` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `auto_reply_logs` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `platform` TEXT NOT NULL,
                        `senderName` TEXT NOT NULL,
                        `replyMode` TEXT NOT NULL,
                        `repliedAt` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
            }
        }

        fun getInstance(context: Context): RafelMemoryDatabase {
            return INSTANCE ?: synchronized(this) {
                val instance = Room.databaseBuilder(
                    context.applicationContext,
                    RafelMemoryDatabase::class.java,
                    "rafel_memory.db"
                )
                    .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5)
                    .build()
                INSTANCE = instance
                instance
            }
        }
    }
}
