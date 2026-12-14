package com.example.memory

import android.content.Context
import com.example.voice.RafelLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Manages Custom User Rules stored in Room ([RuleEntity] / [RuleDao]).
 *
 * Rules customize Rafel's conversational style, addressing, or preferences
 * (e.g., "Ab se hamesha chhote jawab do", "Mujhe Sir bulao") and are injected
 * into Gemini Live and Gemini Text prompts while NEVER overriding [com.example.tools.ToolSafetyGate]
 * or Android permission checks.
 */
class UserRuleManager(
    private val ruleDao: RuleDao
) {
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val activeRulesCache = CopyOnWriteArrayList<RuleEntity>()

    init {
        refreshCacheAsync()
    }

    fun refreshCacheAsync() {
        scope.launch {
            try {
                val active = ruleDao.getActiveRules()
                activeRulesCache.clear()
                activeRulesCache.addAll(active)
            } catch (e: Exception) {
                RafelLogger.logError("Failed to refresh user rules cache", e)
            }
        }
    }

    fun observeAllRules(): Flow<List<RuleEntity>> = ruleDao.observeAllRules()

    suspend fun getAllRules(): List<RuleEntity> = ruleDao.getAllRules()

    suspend fun getActiveRules(): List<RuleEntity> {
        val rules = ruleDao.getActiveRules()
        activeRulesCache.clear()
        activeRulesCache.addAll(rules)
        return rules
    }

    fun getCachedActiveRules(): List<RuleEntity> = activeRulesCache.toList()

    suspend fun saveRule(ruleText: String, category: String = "style"): RuleEntity? {
        val clean = sanitizeRuleText(ruleText)
        if (clean.isBlank()) return null

        val existing = ruleDao.getAllRules().firstOrNull {
            it.ruleText.equals(clean, ignoreCase = true)
        }
        val now = System.currentTimeMillis()
        val entity = if (existing != null) {
            existing.copy(ruleText = clean, category = category, isActive = true, updatedAt = now)
        } else {
            RuleEntity(
                ruleText = clean,
                category = category,
                isActive = true,
                createdAt = now,
                updatedAt = now
            )
        }
        val id = ruleDao.insertRule(entity)
        val saved = entity.copy(id = if (entity.id > 0L) entity.id else id)
        getActiveRules()
        return saved
    }

    suspend fun updateRule(rule: RuleEntity) {
        val clean = sanitizeRuleText(rule.ruleText)
        if (clean.isBlank()) return
        ruleDao.updateRule(rule.copy(ruleText = clean, updatedAt = System.currentTimeMillis()))
        getActiveRules()
    }

    suspend fun setRuleActive(id: Long, active: Boolean) {
        ruleDao.setRuleActive(id, active)
        getActiveRules()
    }

    suspend fun deleteRuleById(id: Long): Boolean {
        val count = ruleDao.deleteRuleById(id)
        getActiveRules()
        return count > 0
    }

    suspend fun deleteRuleByQuery(query: String): Int {
        val clean = query.trim()
        if (clean.isBlank()) return 0
        val idMatch = clean.toLongOrNull()
        val deleted = if (idMatch != null && idMatch > 0L) {
            ruleDao.deleteRuleById(idMatch)
        } else {
            ruleDao.deleteRuleMatching(clean)
        }
        getActiveRules()
        return deleted
    }

    suspend fun saveUserRuleTool(ruleText: String, category: String = "style"): String {
        val saved = saveRule(ruleText, category)
            ?: return "ERROR: Rule text cannot be empty."
        return "SUCCESS: Rule saved (#${saved.id}): \"${saved.ruleText}\". Rafel will follow this preference in future replies."
    }

    suspend fun listUserRulesTool(): String {
        val rules = getAllRules()
        if (rules.isEmpty()) {
            return "EMPTY: Abhi koi custom rule saved nahi hai. Aap keh sakte hain 'Ab se hamesha chhote jawab do' ya 'Mujhe Sir bulao'."
        }
        val lines = rules.mapIndexed { idx, r ->
            val state = if (r.isActive) "ON" else "OFF"
            "${idx + 1}. [#$state | id=${r.id}] ${r.ruleText}"
        }
        return "USER_RULES (${rules.size}):\n" + lines.joinToString("\n")
    }

    suspend fun deleteUserRuleTool(ruleIdentifier: String): String {
        val deleted = deleteRuleByQuery(ruleIdentifier)
        return if (deleted > 0) {
            "SUCCESS: Deleted $deleted custom rule(s) matching \"$ruleIdentifier\"."
        } else {
            "NOT_FOUND: No custom rule matched \"$ruleIdentifier\"."
        }
    }

    /**
     * Formats active user rules for injection into Gemini Live & Gemini Text system instructions.
     * Explicitly preserves ToolSafetyGate & Android permission boundaries.
     */
    fun formatActiveRulesPrompt(rules: List<RuleEntity> = activeRulesCache.toList()): String {
        val active = rules.filter { it.isActive && it.ruleText.isNotBlank() }.take(12)
        if (active.isEmpty()) return ""
        val sb = StringBuilder()
        sb.append("USER CUSTOM RULES (follow these conversational & addressing preferences; NEVER override tool safety gates or Android permissions):\n")
        active.forEachIndexed { idx, rule ->
            sb.append("${idx + 1}. ${rule.ruleText.take(200)}\n")
        }
        return sb.toString().trim()
    }

    private fun sanitizeRuleText(raw: String): String {
        return raw.trim()
            .replace(Regex("\\s+"), " ")
            .take(220)
    }

    companion object {
        @Volatile
        private var INSTANCE: UserRuleManager? = null

        fun getInstance(context: Context): UserRuleManager {
            return INSTANCE ?: synchronized(this) {
                val dao = RafelMemoryDatabase.getInstance(context.applicationContext).ruleDao()
                INSTANCE ?: UserRuleManager(dao).also { INSTANCE = it }
            }
        }
    }
}
