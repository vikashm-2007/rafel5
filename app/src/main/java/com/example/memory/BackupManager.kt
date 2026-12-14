package com.example.memory

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
data class BackupMemoryItem(
    val key: String,
    val value: String,
    val category: String = "general",
    val updatedAt: Long = 0L
)

@Serializable
data class BackupRuleItem(
    val ruleText: String,
    val category: String = "style",
    val isActive: Boolean = true,
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L
)

@Serializable
data class BackupNoteItem(
    val content: String,
    val createdAt: Long = 0L
)

@Serializable
data class BackupReminderItem(
    val title: String,
    val triggerAtMillis: Long,
    val isCompleted: Boolean = false,
    val createdAt: Long = 0L
)

@Serializable
data class BackupExpenseItem(
    val amount: Double,
    val category: String,
    val note: String = "",
    val timestamp: Long = 0L
)

@Serializable
data class BackupChatTurnItem(
    val role: String,
    val text: String,
    val messageType: String = "USER_TEXT",
    val timestamp: Long = 0L
)

@Serializable
data class BackupScheduledTaskItem(
    val title: String,
    val actionType: String = "briefing",
    val actionPayload: String = "",
    val hour: Int = 8,
    val minute: Int = 0,
    val isDaily: Boolean = true,
    val isEnabled: Boolean = true
)

@Serializable
data class RafelBackupPayload(
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
    val app: String = "Rafel",
    val exportedAt: Long = System.currentTimeMillis(),
    val memories: List<BackupMemoryItem> = emptyList(),
    val rules: List<BackupRuleItem> = emptyList(),
    val notes: List<BackupNoteItem> = emptyList(),
    val reminders: List<BackupReminderItem> = emptyList(),
    val expenses: List<BackupExpenseItem> = emptyList(),
    val chatHistory: List<BackupChatTurnItem> = emptyList(),
    val scheduledTasks: List<BackupScheduledTaskItem> = emptyList()
) {
    companion object {
        const val CURRENT_SCHEMA_VERSION = 1
    }
}

data class BackupImportResult(
    val success: Boolean,
    val message: String,
    val memoriesImported: Int = 0,
    val rulesImported: Int = 0,
    val notesImported: Int = 0,
    val remindersImported: Int = 0,
    val expensesImported: Int = 0,
    val chatTurnsImported: Int = 0,
    val tasksImported: Int = 0
)

/**
 * Privacy-safe local JSON Backup & Restore manager for Rafel Room database records.
 * Supports exporting/importing Memories, Rules, Notes, Reminders, Expenses, Chat History,
 * and Scheduled Tasks via Android SAF (CreateDocument / OpenDocument).
 */
class BackupManager(
    private val memoryDao: MemoryDao,
    private val ruleDao: RuleDao
) {
    private val json = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    suspend fun exportToJson(): String = withContext(Dispatchers.IO) {
        val payload = RafelBackupPayload(
            schemaVersion = RafelBackupPayload.CURRENT_SCHEMA_VERSION,
            exportedAt = System.currentTimeMillis(),
            memories = memoryDao.getAllMemories().map {
                BackupMemoryItem(it.key, it.value, it.category, it.updatedAt)
            },
            rules = ruleDao.getAllRules().map {
                BackupRuleItem(it.ruleText, it.category, it.isActive, it.createdAt, it.updatedAt)
            },
            notes = memoryDao.getAllNotes().map {
                BackupNoteItem(it.content, it.createdAt)
            },
            reminders = memoryDao.getAllReminders().map {
                BackupReminderItem(it.title, it.triggerAtMillis, it.isCompleted, it.createdAt)
            },
            expenses = memoryDao.getAllExpenses().map {
                BackupExpenseItem(it.amount, it.category, it.note, it.timestamp)
            },
            chatHistory = memoryDao.getAllTurns().map {
                BackupChatTurnItem(it.role, it.text, it.messageType, it.timestamp)
            },
            scheduledTasks = memoryDao.getAllScheduledTasks().map {
                BackupScheduledTaskItem(it.title, it.actionType, it.actionPayload, it.hour, it.minute, it.isDaily, it.isEnabled)
            }
        )
        json.encodeToString(payload)
    }

    suspend fun importFromJson(
        jsonString: String,
        replaceExisting: Boolean = false
    ): BackupImportResult = withContext(Dispatchers.IO) {
        if (jsonString.isBlank()) {
            return@withContext BackupImportResult(false, "Backup file is empty.")
        }
        if (jsonString.length > MAX_BACKUP_BYTES) {
            return@withContext BackupImportResult(false, "Backup file exceeds 10 MB safety limit.")
        }

        val payload = try {
            json.decodeFromString<RafelBackupPayload>(jsonString)
        } catch (e: Exception) {
            return@withContext BackupImportResult(false, "Invalid Rafel backup JSON: ${e.message}")
        }

        if (payload.schemaVersion <= 0 || payload.schemaVersion > RafelBackupPayload.CURRENT_SCHEMA_VERSION) {
            return@withContext BackupImportResult(false, "Unsupported backup version: ${payload.schemaVersion}")
        }

        if (replaceExisting) {
            memoryDao.clearAllMemories()
            ruleDao.clearAllRules()
            memoryDao.clearAllNotes()
            memoryDao.clearAllReminders()
            memoryDao.clearAllExpenses()
            memoryDao.clearAllTurns()
            memoryDao.clearScheduledTasks()
        }

        var memCount = 0
        payload.memories.forEach { item ->
            val k = item.key.trim()
            val v = item.value.trim()
            if (k.isNotBlank() && v.isNotBlank()) {
                val existing = memoryDao.getMemoryByKey(k)
                memoryDao.saveMemory(
                    UserMemoryEntity(
                        id = existing?.id ?: 0L,
                        key = k,
                        value = v,
                        category = item.category.ifBlank { "general" },
                        updatedAt = if (item.updatedAt > 0L) item.updatedAt else System.currentTimeMillis()
                    )
                )
                memCount++
            }
        }

        var ruleCount = 0
        val existingRules = ruleDao.getAllRules().map { it.ruleText.lowercase() }.toMutableSet()
        payload.rules.forEach { item ->
            val txt = item.ruleText.trim()
            if (txt.isNotBlank() && (replaceExisting || existingRules.add(txt.lowercase()))) {
                val now = System.currentTimeMillis()
                ruleDao.insertRule(
                    RuleEntity(
                        ruleText = txt,
                        category = item.category.ifBlank { "style" },
                        isActive = item.isActive,
                        createdAt = if (item.createdAt > 0L) item.createdAt else now,
                        updatedAt = if (item.updatedAt > 0L) item.updatedAt else now
                    )
                )
                ruleCount++
            }
        }

        var noteCount = 0
        payload.notes.forEach { item ->
            val content = item.content.trim()
            if (content.isNotBlank()) {
                memoryDao.insertNote(
                    NoteEntity(
                        content = content,
                        createdAt = if (item.createdAt > 0L) item.createdAt else System.currentTimeMillis()
                    )
                )
                noteCount++
            }
        }

        var remCount = 0
        payload.reminders.forEach { item ->
            val title = item.title.trim()
            if (title.isNotBlank()) {
                memoryDao.insertReminder(
                    ReminderEntity(
                        title = title,
                        triggerAtMillis = item.triggerAtMillis,
                        isCompleted = item.isCompleted,
                        createdAt = if (item.createdAt > 0L) item.createdAt else System.currentTimeMillis()
                    )
                )
                remCount++
            }
        }

        var expCount = 0
        payload.expenses.forEach { item ->
            if (item.amount > 0.0) {
                memoryDao.insertExpense(
                    ExpenseEntity(
                        amount = item.amount,
                        category = item.category.ifBlank { "Other" },
                        note = item.note,
                        timestamp = if (item.timestamp > 0L) item.timestamp else System.currentTimeMillis()
                    )
                )
                expCount++
            }
        }

        var chatCount = 0
        payload.chatHistory.forEach { item ->
            val text = item.text.trim()
            if (text.isNotBlank()) {
                val safeRole = if (item.role == "user") "user" else "assistant"
                memoryDao.insertTurn(
                    ConversationTurnEntity(
                        role = safeRole,
                        text = text,
                        messageType = item.messageType.ifBlank { if (safeRole == "user") "USER_TEXT" else "RAFEL_TEXT" },
                        timestamp = if (item.timestamp > 0L) item.timestamp else System.currentTimeMillis()
                    )
                )
                chatCount++
            }
        }

        var taskCount = 0
        payload.scheduledTasks.forEach { item ->
            val title = item.title.trim()
            if (title.isNotBlank()) {
                memoryDao.insertScheduledTask(
                    ScheduledTaskEntity(
                        title = title,
                        actionType = item.actionType.ifBlank { "briefing" },
                        actionPayload = item.actionPayload,
                        hour = item.hour.coerceIn(0, 23),
                        minute = item.minute.coerceIn(0, 59),
                        isDaily = item.isDaily,
                        isEnabled = item.isEnabled,
                        createdAt = System.currentTimeMillis()
                    )
                )
                taskCount++
            }
        }

        BackupImportResult(
            success = true,
            message = "Restored $memCount memories, $ruleCount rules, $noteCount notes, $remCount reminders, $expCount expenses, $chatCount chat turns, and $taskCount tasks.",
            memoriesImported = memCount,
            rulesImported = ruleCount,
            notesImported = noteCount,
            remindersImported = remCount,
            expensesImported = expCount,
            chatTurnsImported = chatCount,
            tasksImported = taskCount
        )
    }

    suspend fun exportToUri(context: Context, uri: Uri): Result<String> = withContext(Dispatchers.IO) {
        try {
            val content = exportToJson()
            context.contentResolver.openOutputStream(uri)?.use { stream ->
                stream.write(content.toByteArray(Charsets.UTF_8))
                stream.flush()
            } ?: return@withContext Result.failure(IllegalStateException("Unable to open output stream for selected file."))
            Result.success("Backup exported successfully (${content.length / 1024 + 1} KB).")
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun importFromUri(
        context: Context,
        uri: Uri,
        replaceExisting: Boolean = false
    ): BackupImportResult = withContext(Dispatchers.IO) {
        try {
            val raw = context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use {
                it.readText()
            } ?: return@withContext BackupImportResult(false, "Unable to read selected backup file.")
            val result = importFromJson(raw, replaceExisting)
            if (result.success) {
                MemoryManager.getInstance(context).reloadMemories()
                UserRuleManager.getInstance(context).refreshCacheAsync()
            }
            result
        } catch (e: Exception) {
            BackupImportResult(false, "Import failed: ${e.message}")
        }
    }

    companion object {
        private const val MAX_BACKUP_BYTES = 10 * 1024 * 1024

        fun create(context: Context): BackupManager {
            val db = RafelMemoryDatabase.getInstance(context.applicationContext)
            return BackupManager(db.memoryDao(), db.ruleDao())
        }
    }
}
