package com.example.messaging

import android.content.Context
import com.example.memory.AutoReplyLogEntity
import com.example.memory.RafelMemoryDatabase
import com.example.messaging.model.IncomingMessageNotification
import com.example.voice.RafelLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

enum class AutoReplyMode(val id: String, val displayName: String, val defaultTemplate: String) {
    OFF("off", "Off", ""),
    DRIVING("driving", "Driving Mode", "Abhi drive kar raha hoon, thodi der mein call ya reply karta hoon. — Sent via Rafel"),
    BUSY("busy", "Busy Mode", "Abhi thoda busy hoon, free hote hi reply karta hoon. — Sent via Rafel"),
    CUSTOM("custom", "Custom Auto-Reply", "Abhi available nahi hoon, baad mein reply karunga. — Sent via Rafel");

    companion object {
        fun fromId(raw: String?): AutoReplyMode {
            val clean = raw?.trim()?.lowercase().orEmpty()
            return entries.firstOrNull { it.id == clean || it.displayName.equals(clean, ignoreCase = true) } ?: OFF
        }
    }
}

/**
 * Manages WhatsApp & messaging Auto-Reply preferences, per-sender cooldown protection,
 * and privacy-safe reply logging (stores sender, platform, mode, timestamp — never private message body).
 */
class AutoReplyManager(private val context: Context) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val dao by lazy { RafelMemoryDatabase.getInstance(appContext).memoryDao() }

    fun getMode(): AutoReplyMode = AutoReplyMode.fromId(prefs.getString(KEY_AUTO_REPLY_MODE, AutoReplyMode.OFF.id))

    fun setMode(mode: AutoReplyMode) {
        prefs.edit().putString(KEY_AUTO_REPLY_MODE, mode.id).apply()
    }

    fun getCustomTemplate(): String {
        val saved = prefs.getString(KEY_AUTO_REPLY_TEMPLATE, "")?.trim().orEmpty()
        return saved.ifBlank { getMode().defaultTemplate }
    }

    fun setCustomTemplate(template: String) {
        prefs.edit().putString(KEY_AUTO_REPLY_TEMPLATE, template.trim()).apply()
    }

    fun isSkipGroupsEnabled(): Boolean = prefs.getBoolean(KEY_SKIP_GROUPS, true)

    fun setSkipGroupsEnabled(skip: Boolean) {
        prefs.edit().putBoolean(KEY_SKIP_GROUPS, skip).apply()
    }

    fun resolveActiveReplyText(): String {
        val mode = getMode()
        if (mode == AutoReplyMode.OFF) return ""
        val custom = prefs.getString(KEY_AUTO_REPLY_TEMPLATE, "")?.trim().orEmpty()
        return if (mode == AutoReplyMode.CUSTOM && custom.isNotBlank()) custom else mode.defaultTemplate
    }

    fun shouldAutoReplyTo(item: IncomingMessageNotification, nowMs: Long = System.currentTimeMillis()): Boolean {
        val mode = getMode()
        if (mode == AutoReplyMode.OFF) return false
        if (item.isGroup && isSkipGroupsEnabled()) return false
        val key = "${item.packageName}:${item.senderName.lowercase()}"
        val lastSent = lastReplyBySender[key] ?: 0L
        if (nowMs - lastSent < COOLDOWN_MS) return false
        return true
    }

    fun recordAutoReplySent(item: IncomingMessageNotification, mode: AutoReplyMode = getMode()) {
        val now = System.currentTimeMillis()
        val key = "${item.packageName}:${item.senderName.lowercase()}"
        lastReplyBySender[key] = now
        scope.launch {
            try {
                dao.insertAutoReplyLog(
                    AutoReplyLogEntity(
                        platform = item.platform.displayName,
                        senderName = item.senderName.take(60),
                        replyMode = mode.displayName,
                        repliedAt = now
                    )
                )
            } catch (e: Exception) {
                RafelLogger.logError("Failed to record auto-reply log", e)
            }
        }
    }

    fun observeReplyLogs(limit: Int = 50): Flow<List<AutoReplyLogEntity>> = dao.observeAutoReplyLogs(limit)

    suspend fun clearReplyLogs() = dao.clearAutoReplyLogs()

    companion object {
        private const val PREFS_NAME = "RafelMessagingPrefs"
        private const val KEY_AUTO_REPLY_MODE = "auto_reply_mode"
        private const val KEY_AUTO_REPLY_TEMPLATE = "auto_reply_template"
        private const val KEY_SKIP_GROUPS = "auto_reply_skip_groups"
        private const val COOLDOWN_MS = 5 * 60_000L
        private val lastReplyBySender = ConcurrentHashMap<String, Long>()
    }
}
