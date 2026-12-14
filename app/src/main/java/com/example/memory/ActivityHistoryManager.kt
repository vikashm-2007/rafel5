package com.example.memory

import android.content.Context
import com.example.voice.RafelLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

/**
 * Privacy-safe Activity History tracker for executed tools.
 * Logs tool name, high-level action summary (never storing private message bodies),
 * status, and timestamp.
 */
class ActivityHistoryManager(
    private val memoryDao: MemoryDao
) {
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    fun observeRecent(limit: Int = 100): Flow<List<ActivityHistoryEntity>> =
        memoryDao.observeRecentActivity(limit)

    suspend fun getRecent(limit: Int = 100): List<ActivityHistoryEntity> =
        memoryDao.getRecentActivity(limit)

    suspend fun clearAll() {
        memoryDao.clearActivityHistory()
    }

    fun recordToolExecutionAsync(toolName: String, rawResult: String, targetHint: String? = null) {
        val status = when {
            rawResult.startsWith("ERROR", ignoreCase = true) ||
                rawResult.startsWith("Denied", ignoreCase = true) -> "BLOCKED_OR_ERROR"
            rawResult.startsWith("PERMISSION_REQUIRED", ignoreCase = true) -> "PERMISSION_NEEDED"
            else -> "SUCCESS"
        }
        val summary = buildPrivacySafeSummary(toolName, status, targetHint)
        scope.launch {
            try {
                memoryDao.insertActivity(
                    ActivityHistoryEntity(
                        toolName = toolName,
                        summary = summary,
                        status = status,
                        timestamp = System.currentTimeMillis()
                    )
                )
            } catch (e: Exception) {
                RafelLogger.logError("Failed to log activity history for $toolName", e)
            }
        }
    }

    companion object {
        private val MESSAGE_BODY_SENSITIVE_TOOLS = setOf(
            "sendSms", "sendWhatsAppMessage", "composeMessage", "sendGmail",
            "readRecentMessages", "explainMessage", "summarizeGroupMessages",
            "readClipboard", "writeClipboard", "handleIncomingCallAction"
        )

        fun buildPrivacySafeSummary(toolName: String, status: String, targetHint: String? = null): String {
            val safeTarget = targetHint?.trim()?.take(40).orEmpty()
            return if (toolName in MESSAGE_BODY_SENSITIVE_TOOLS) {
                if (safeTarget.isNotBlank()) {
                    "$toolName ($safeTarget) — content hidden for privacy [$status]"
                } else {
                    "$toolName — message content hidden for privacy [$status]"
                }
            } else {
                if (safeTarget.isNotBlank()) {
                    "$toolName → $safeTarget [$status]"
                } else {
                    "$toolName executed [$status]"
                }
            }
        }

        @Volatile
        private var INSTANCE: ActivityHistoryManager? = null

        fun getInstance(context: Context): ActivityHistoryManager {
            return INSTANCE ?: synchronized(this) {
                val dao = RafelMemoryDatabase.getInstance(context.applicationContext).memoryDao()
                INSTANCE ?: ActivityHistoryManager(dao).also { INSTANCE = it }
            }
        }
    }
}
