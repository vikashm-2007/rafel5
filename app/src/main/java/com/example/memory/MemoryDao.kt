package com.example.memory

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface MemoryDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertTurn(turn: ConversationTurnEntity): Long

    @Query("SELECT * FROM conversation_turns ORDER BY timestamp DESC LIMIT :limit")
    suspend fun getRecentTurns(limit: Int = 10): List<ConversationTurnEntity>

    @Query("SELECT * FROM conversation_turns ORDER BY timestamp ASC")
    fun observeAllTurns(): Flow<List<ConversationTurnEntity>>

    @Query("DELETE FROM conversation_turns")
    suspend fun clearAllTurns()

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveMemory(memory: UserMemoryEntity): Long

    @Query("SELECT * FROM user_memories WHERE `key` = :key LIMIT 1")
    suspend fun getMemoryByKey(key: String): UserMemoryEntity?

    @Query("SELECT * FROM user_memories ORDER BY updatedAt DESC")
    suspend fun getAllMemories(): List<UserMemoryEntity>

    @Query("SELECT * FROM user_memories ORDER BY updatedAt DESC")
    fun observeAllMemories(): Flow<List<UserMemoryEntity>>

    @Query("DELETE FROM user_memories WHERE `key` = :key")
    suspend fun deleteMemory(key: String)

    @Query("DELETE FROM user_memories WHERE id = :id")
    suspend fun deleteMemoryById(id: Long)

    @Query("DELETE FROM user_memories")
    suspend fun clearAllMemories()

    @Query("SELECT * FROM conversation_turns ORDER BY timestamp ASC")
    suspend fun getAllTurns(): List<ConversationTurnEntity>

    @Query("SELECT * FROM conversation_turns WHERE timestamp >= :fromMillis AND timestamp <= :toMillis ORDER BY timestamp ASC LIMIT :limit")
    suspend fun getTurnsInRange(fromMillis: Long, toMillis: Long, limit: Int = 60): List<ConversationTurnEntity>

    @Query("SELECT * FROM conversation_turns WHERE text LIKE '%' || :query || '%' ORDER BY timestamp DESC LIMIT :limit")
    suspend fun searchTurns(query: String, limit: Int = 25): List<ConversationTurnEntity>

    @Query("SELECT * FROM user_memories WHERE `key` LIKE '%' || :query || '%' OR value LIKE '%' || :query || '%' OR category LIKE '%' || :query || '%' ORDER BY updatedAt DESC")
    suspend fun searchMemories(query: String): List<UserMemoryEntity>

    // Notes
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertNote(note: NoteEntity): Long

    @Query("SELECT * FROM notes ORDER BY createdAt DESC")
    suspend fun getAllNotes(): List<NoteEntity>

    @Query("SELECT * FROM notes ORDER BY createdAt DESC")
    fun observeAllNotes(): Flow<List<NoteEntity>>

    @Query("SELECT * FROM notes WHERE content LIKE '%' || :query || '%' ORDER BY createdAt DESC")
    suspend fun searchNotes(query: String): List<NoteEntity>

    @Query("DELETE FROM notes WHERE id = :id")
    suspend fun deleteNote(id: Long)

    @Query("DELETE FROM notes")
    suspend fun clearAllNotes()

    // Reminders
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertReminder(reminder: ReminderEntity): Long

    @Query("SELECT * FROM reminders ORDER BY triggerAtMillis ASC")
    suspend fun getAllReminders(): List<ReminderEntity>

    @Query("SELECT * FROM reminders WHERE triggerAtMillis >= :fromMillis AND isCompleted = 0 ORDER BY triggerAtMillis ASC")
    suspend fun getUpcomingReminders(fromMillis: Long): List<ReminderEntity>

    @Query("SELECT * FROM reminders ORDER BY triggerAtMillis ASC")
    fun observeAllReminders(): Flow<List<ReminderEntity>>

    @Query("UPDATE reminders SET isCompleted = 1 WHERE id = :id")
    suspend fun markReminderCompleted(id: Long)

    @Query("DELETE FROM reminders")
    suspend fun clearAllReminders()

    // Expenses / Hisab Tracker
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertExpense(expense: ExpenseEntity): Long

    @Query("SELECT * FROM expenses ORDER BY timestamp DESC")
    suspend fun getAllExpenses(): List<ExpenseEntity>

    @Query("SELECT * FROM expenses ORDER BY timestamp DESC")
    fun observeAllExpenses(): Flow<List<ExpenseEntity>>

    @Query("SELECT * FROM expenses WHERE timestamp >= :fromMillis ORDER BY timestamp DESC")
    suspend fun getExpensesSince(fromMillis: Long): List<ExpenseEntity>

    @Query("SELECT COALESCE(SUM(amount), 0.0) FROM expenses WHERE timestamp >= :fromMillis")
    suspend fun getTotalExpenseSince(fromMillis: Long): Double

    @Query("SELECT COALESCE(SUM(amount), 0.0) FROM expenses")
    suspend fun getTotalExpenseAll(): Double

    @Query("DELETE FROM expenses WHERE id = :id")
    suspend fun deleteExpense(id: Long)

    @Query("DELETE FROM expenses")
    suspend fun clearAllExpenses()

    // Activity History (privacy-safe executed tool log without message bodies)
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertActivity(entry: ActivityHistoryEntity): Long

    @Query("SELECT * FROM activity_history ORDER BY timestamp DESC LIMIT :limit")
    fun observeRecentActivity(limit: Int = 100): Flow<List<ActivityHistoryEntity>>

    @Query("SELECT * FROM activity_history ORDER BY timestamp DESC LIMIT :limit")
    suspend fun getRecentActivity(limit: Int = 100): List<ActivityHistoryEntity>

    @Query("DELETE FROM activity_history")
    suspend fun clearActivityHistory()

    // Recurring Scheduled Tasks
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertScheduledTask(task: ScheduledTaskEntity): Long

    @Query("SELECT * FROM scheduled_tasks ORDER BY hour ASC, minute ASC")
    fun observeScheduledTasks(): Flow<List<ScheduledTaskEntity>>

    @Query("SELECT * FROM scheduled_tasks ORDER BY hour ASC, minute ASC")
    suspend fun getAllScheduledTasks(): List<ScheduledTaskEntity>

    @Query("SELECT * FROM scheduled_tasks WHERE id = :id LIMIT 1")
    suspend fun getScheduledTaskById(id: Long): ScheduledTaskEntity?

    @Query("UPDATE scheduled_tasks SET isEnabled = :enabled WHERE id = :id")
    suspend fun setScheduledTaskEnabled(id: Long, enabled: Boolean)

    @Query("UPDATE scheduled_tasks SET lastTriggeredAt = :triggeredAt WHERE id = :id")
    suspend fun markScheduledTaskTriggered(id: Long, triggeredAt: Long)

    @Query("DELETE FROM scheduled_tasks WHERE id = :id")
    suspend fun deleteScheduledTask(id: Long)

    @Query("DELETE FROM scheduled_tasks")
    suspend fun clearScheduledTasks()

    // Auto-Reply Logs (privacy-safe: sender + platform + mode + timestamp only)
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAutoReplyLog(log: AutoReplyLogEntity): Long

    @Query("SELECT * FROM auto_reply_logs ORDER BY repliedAt DESC LIMIT :limit")
    fun observeAutoReplyLogs(limit: Int = 50): Flow<List<AutoReplyLogEntity>>

    @Query("SELECT * FROM auto_reply_logs ORDER BY repliedAt DESC LIMIT :limit")
    suspend fun getRecentAutoReplyLogs(limit: Int = 50): List<AutoReplyLogEntity>

    @Query("DELETE FROM auto_reply_logs")
    suspend fun clearAutoReplyLogs()
}
