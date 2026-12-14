package com.example.memory

import android.content.Context
import com.example.voice.RafelLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Intelligent User Memory Manager for RAFEL.
 *
 * Extracts meaningful user facts from natural Hindi, Hinglish, and English conversation,
 * persists them to [RafelMemoryDatabase], and retrieves ONLY contextually relevant memories
 * for the current conversation topic so memories are never awkwardly forced into unrelated turns.
 */
class MemoryManager private constructor(context: Context) {

    private val appContext = context.applicationContext
    private val db = RafelMemoryDatabase.getInstance(appContext)
    private val memoryDao = db.memoryDao()
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    private val memoryCache = ConcurrentHashMap<String, UserMemoryEntity>()

    init {
        loadFromDatabase()
    }

    private fun loadFromDatabase() {
        scope.launch {
            try {
                val all = memoryDao.getAllMemories()
                all.forEach { entity ->
                    memoryCache[entity.key] = entity
                }
            } catch (e: Exception) {
                RafelLogger.logError("Failed to load user memories from Room", e)
            }
        }
    }

    /**
     * Inspects a user utterance and automatically extracts personal facts
     * (name, city, study/work/exam context, food/entertainment preferences) without
     * requiring explicit "remember this" commands.
     */
    fun observeUserUtterance(userText: String) {
        val clean = userText.trim()
        if (clean.length < 4) return
        val lower = clean.lowercase(Locale.ROOT)

        // 1. Extract User Name ("Mera naam X hai", "My name is X", "Mujhe X bulao", "मेरा नाम X है")
        val nameRegexes = listOf(
            Regex("(?i)\\bmera naam\\s+([A-Za-z\\u0900-\\u097F]{2,20})(?:\\s+hai)?\\b"),
            Regex("मेरा\\s+नाम\\s+([\\u0900-\\u097FA-Za-z]{2,20})(?:\\s+है)?"),
            Regex("(?i)\\bmy name is\\s+([A-Za-z\\u0900-\\u097F]{2,20})\\b"),
            Regex("(?i)\\bmujhe\\s+([A-Za-z\\u0900-\\u097F]{2,20})\\s+bulao\\b"),
            Regex("(?i)\\bcall me\\s+([A-Za-z\\u0900-\\u097F]{2,20})\\b")
        )
        for (regex in nameRegexes) {
            val match = regex.find(clean)
            if (match != null) {
                val rawName = match.groupValues[1].trim()
                val ignored = setOf(
                    "kya", "nahi", "nhi", "toh", "bhi", "what", "yaad", "pata",
                    "maloom", "batao", "bata", "hai", "tha", "mat", "bhool",
                    "क्या", "नहीं", "तो", "भी", "याद", "पता", "बताओ", "है", "था"
                )
                if (rawName.lowercase(Locale.ROOT) !in ignored && !clean.endsWith("?")) {
                    val formattedName = rawName.replaceFirstChar { it.uppercase() }
                    saveFact("user_name", formattedName, "identity")
                    break
                }
            }
        }

        // 2. Extract City / Location ("Main Delhi mein rehta hu", "I live in Mumbai", "मैं दिल्ली में रहता हूँ")
        val cityRegexes = listOf(
            Regex("(?i)\\bmain\\s+([A-Za-z\\u0900-\\u097F]{2,24})\\s+mein\\s+reh(?:ta|ti)\\s+(?:hoon|hu)\\b"),
            Regex("मैं\\s+([\\u0900-\\u097FA-Za-z]{2,24})\\s+में\\s+रह(?:ता|ती)\\s+(?:हूँ|हु)"),
            Regex("(?i)\\bi\\s+(?:live|stay)\\s+in\\s+([A-Za-z]{3,20})\\b"),
            Regex("(?i)\\bi\\s+am\\s+from\\s+([A-Za-z]{3,20})\\b")
        )
        for (regex in cityRegexes) {
            val match = regex.find(clean)
            if (match != null) {
                val city = match.groupValues[1].trim().replaceFirstChar { it.uppercase() }
                saveFact("user_city", city, "location")
                break
            }
        }

        // 3. Extract Study / Exam / Project / Important Event context
        if (lower.contains("mera exam") || lower.contains("mere exams") || lower.contains("my exam") ||
            lower.contains("exam hai") || lower.contains("paper hai") || lower.contains("मेरा एग्जाम") || lower.contains("परीक्षा")
        ) {
            saveFact("upcoming_event", clean, "study_work")
        } else if (lower.contains("mera interview") || lower.contains("my interview") || lower.contains("interview hai") || lower.contains("मेरा इंटरव्यू")) {
            saveFact("upcoming_event", clean, "study_work")
        } else if (lower.contains("mera project") || lower.contains("my project") ||
            lower.contains("project deadline") || lower.contains("project submission") ||
            lower.contains("project pe kaam") || lower.contains("working on a project")
        ) {
            saveFact("upcoming_event", clean, "study_work")
        } else if (lower.contains("mera presentation") || lower.contains("my presentation") ||
            lower.contains("important event") || lower.contains("important meeting") ||
            lower.contains("kal meeting hai") || lower.contains("demo hai")
        ) {
            saveFact("upcoming_event", clean, "study_work")
        }

        // 4. Extract Preferences ("Mujhe X pasand hai", "I love X", "Mera favorite X hai", "मुझे X पसंद है")
        val prefRegexes = listOf(
            Regex("(?i)\\bmujhe\\s+(.{3,35}?)\\s+(?:bahut\\s+)?pasand\\s+hai\\b"),
            Regex("मुझे\\s+(.{2,35}?)\\s+(?:बहुत\\s+)?पसंद\\s+है"),
            Regex("(?i)\\bi\\s+(?:really\\s+)?love\\s+(.{3,35})\\b"),
            Regex("(?i)\\bmera\\s+fav(?:ourite|orite)\\s+(.{3,35})\\s+hai\\b")
        )
        for (regex in prefRegexes) {
            val match = regex.find(clean)
            if (match != null) {
                val pref = match.groupValues[1].trim()
                saveFact("user_preference", pref, "preference")
                break
            }
        }
    }

    fun saveFact(key: String, value: String, category: String = "general") {
        val cleanKey = key.trim()
        val cleanVal = value.trim()
        if (cleanKey.isBlank() || cleanVal.isBlank()) return

        val entity = UserMemoryEntity(
            key = cleanKey,
            value = cleanVal,
            category = category,
            updatedAt = System.currentTimeMillis()
        )
        memoryCache[cleanKey] = entity
        scope.launch {
            try {
                val existing = memoryDao.getMemoryByKey(cleanKey)
                if (existing != null) {
                    memoryDao.saveMemory(entity.copy(id = existing.id))
                } else {
                    memoryDao.saveMemory(entity)
                }
            } catch (e: Exception) {
                RafelLogger.logError("Failed to save memory key=$cleanKey", e)
            }
        }
    }

    suspend fun saveFactSync(key: String, value: String, category: String = "general"): Boolean {
        val cleanKey = key.trim()
        val cleanVal = value.trim()
        if (cleanKey.isBlank() || cleanVal.isBlank()) return false

        val entity = UserMemoryEntity(
            key = cleanKey,
            value = cleanVal,
            category = category,
            updatedAt = System.currentTimeMillis()
        )
        memoryCache[cleanKey] = entity
        return try {
            val existing = memoryDao.getMemoryByKey(cleanKey)
            if (existing != null) {
                memoryDao.saveMemory(entity.copy(id = existing.id))
            } else {
                memoryDao.saveMemory(entity)
            }
            true
        } catch (e: Exception) {
            RafelLogger.logError("Failed to persist memory synchronously key=$cleanKey", e)
            false
        }
    }

    suspend fun saveExplicitMemory(
        fact: String,
        keyHint: String? = null,
        category: String? = null
    ): String {
        val cleanFact = fact.trim()
        if (cleanFact.isBlank()) {
            return "ERROR: Yaad rakhne ke liye kya save karna hai, woh batayein."
        }
        observeUserUtterance(cleanFact)
        val slug = cleanFact.lowercase(Locale.ROOT)
            .replace(Regex("[^a-z0-9\\u0900-\\u097f]+"), "_")
            .trim('_')
            .take(28)
            .ifBlank { "fact" }
        val resolvedKey = keyHint?.trim()?.takeIf { it.isNotBlank() }
            ?: "note_${slug}_${System.currentTimeMillis() % 100000}"
        val resolvedCategory = category?.trim()?.takeIf { it.isNotBlank() } ?: "user_fact"
        val persisted = saveFactSync(resolvedKey, cleanFact, resolvedCategory)
        return if (persisted) {
            "SUCCESS: Yaad rakh liya ($resolvedKey): \"$cleanFact\""
        } else {
            "ERROR: Memory database mein save nahi ho paayi."
        }
    }

    suspend fun recallMemoryAndHistory(
        query: String? = null,
        timePeriodHint: String? = null
    ): String {
        val dbMemories = try {
            memoryDao.getAllMemories().also { list ->
                list.forEach { memoryCache[it.key] = it }
            }
        } catch (e: Exception) {
            RafelLogger.logError("Failed reading memories from Room", e)
            emptyList()
        }
        val allMemories = (dbMemories + memoryCache.values)
            .distinctBy { it.key }
            .sortedByDescending { it.updatedAt }

        val combinedHint = listOfNotNull(timePeriodHint, query).joinToString(" ").lowercase(Locale.ROOT)
        val now = System.currentTimeMillis()
        val cal = java.util.Calendar.getInstance()

        val timeWindow: Pair<Long, Long>? = when {
            combinedHint.contains("yesterday") || combinedHint.contains("kal ") ||
                combinedHint == "kal" || combinedHint.contains("बीते कल") || combinedHint.contains("कल ") -> {
                val endCal = (cal.clone() as java.util.Calendar).apply {
                    set(java.util.Calendar.HOUR_OF_DAY, 0)
                    set(java.util.Calendar.MINUTE, 0)
                    set(java.util.Calendar.SECOND, 0)
                    set(java.util.Calendar.MILLISECOND, 0)
                }
                val startCal = (endCal.clone() as java.util.Calendar).apply {
                    add(java.util.Calendar.DAY_OF_YEAR, -1)
                }
                Pair(startCal.timeInMillis, endCal.timeInMillis - 1L)
            }
            combinedHint.contains("today") || combinedHint.contains("aaj") || combinedHint.contains("आज") -> {
                val startCal = (cal.clone() as java.util.Calendar).apply {
                    set(java.util.Calendar.HOUR_OF_DAY, 0)
                    set(java.util.Calendar.MINUTE, 0)
                    set(java.util.Calendar.SECOND, 0)
                    set(java.util.Calendar.MILLISECOND, 0)
                }
                Pair(startCal.timeInMillis, now)
            }
            combinedHint.contains("week") || combinedHint.contains("hafte") || combinedHint.contains("हफ्ते") -> {
                Pair(now - 7L * 24L * 60L * 60L * 1000L, now)
            }
            else -> null
        }

        val cleanQuery = query?.trim().orEmpty()
        val stopwords = setOf(
            "kal", "aaj", "humne", "kya", "baat", "ki", "thi", "maine", "bataya", "tha",
            "tumhe", "mere", "baare", "me", "mein", "yaad", "hai", "kuch", "sab", "recent",
            "history", "memory", "memories", "what", "did", "we", "talk", "about", "told",
            "you", "remember", "last", "time", "pichli", "baar", "yesterday", "today",
            "कल", "आज", "हमने", "क्या", "बात", "की", "थी", "मैंने", "बताया", "था", "याद", "है"
        )
        val keywords = cleanQuery.lowercase(Locale.ROOT)
            .replace(Regex("[^a-z0-9\\u0900-\\u097f\\s]"), " ")
            .split(Regex("\\s+"))
            .filter { it.length >= 3 && it !in stopwords }

        val matchedMemories = if (keywords.isEmpty()) {
            allMemories.take(10)
        } else {
            val filtered = allMemories.filter { mem ->
                val haystack = "${mem.key} ${mem.value} ${mem.category}".lowercase(Locale.ROOT)
                keywords.any { haystack.contains(it) }
            }
            if (filtered.isNotEmpty()) filtered.take(10) else allMemories.take(6)
        }

        val turns: List<ConversationTurnEntity> = try {
            when {
                timeWindow != null -> memoryDao.getTurnsInRange(timeWindow.first, timeWindow.second, 30)
                keywords.isNotEmpty() -> {
                    val kwMatches = keywords.flatMap { kw -> memoryDao.searchTurns(kw, 12) }
                        .distinctBy { it.id }
                        .sortedBy { it.timestamp }
                    if (kwMatches.isNotEmpty()) kwMatches.takeLast(12) else memoryDao.getRecentTurns(12).reversed()
                }
                else -> memoryDao.getRecentTurns(12).reversed()
            }
        } catch (e: Exception) {
            RafelLogger.logError("Failed reading conversation history from Room", e)
            emptyList()
        }

        val filteredTurns = if (keywords.isNotEmpty() && timeWindow != null) {
            val narrow = turns.filter { t -> keywords.any { t.text.lowercase(Locale.ROOT).contains(it) } }
            if (narrow.isNotEmpty()) narrow else turns
        } else {
            turns
        }

        if (matchedMemories.isEmpty() && filteredTurns.isEmpty()) {
            val windowLabel = when {
                timeWindow != null && combinedHint.contains("kal") -> "kal (yesterday)"
                timeWindow != null && combinedHint.contains("yesterday") -> "yesterday"
                timeWindow != null -> "specified time period"
                else -> "abhi tak"
            }
            return "EMPTY: Mujhe $windowLabel ke baare me koi saved memory ya conversation history nahi mili."
        }

        val dateFmt = java.text.SimpleDateFormat("dd MMM, hh:mm a", Locale.getDefault())
        val sb = StringBuilder()
        sb.append("Saved Memories:\n")
        if (matchedMemories.isEmpty()) {
            sb.append("• Koi explicit personal memory abhi save nahi hai.\n")
        } else {
            matchedMemories.forEach { mem ->
                sb.append("• [${mem.category}] ${mem.key}: ${mem.value}\n")
            }
        }

        sb.append("\nConversation History:\n")
        if (filteredTurns.isEmpty()) {
            sb.append("• Is samay ki koi conversation history recorded nahi hai.")
        } else {
            filteredTurns.takeLast(10).forEach { turn ->
                val who = if (turn.role.equals("user", ignoreCase = true)) "Aap" else "Rafel"
                sb.append("• (${dateFmt.format(java.util.Date(turn.timestamp))}) $who: ${turn.text.take(160)}\n")
            }
        }
        return sb.toString().trim()
    }

    fun getFactValue(key: String): String? = memoryCache[key]?.value

    fun getAllMemoriesMap(): Map<String, String> =
        memoryCache.mapValues { it.value.value }

    /**
     * Returns ONLY memories that are contextually relevant to [userQuery] or [recentTopicText].
     * Unrelated memories are omitted so RAFEL never forces stored facts into unrelated casual turns.
     */
    fun getRelevantMemories(userQuery: String, recentTopicText: String = ""): Map<String, String> {
        if (memoryCache.isEmpty()) return emptyMap()
        val combined = "$userQuery $recentTopicText".lowercase(Locale.ROOT)
        val result = mutableMapOf<String, String>()

        for ((key, entity) in memoryCache) {
            val isRelevant = when (entity.category) {
                "identity" -> {
                    combined.contains("naam") || combined.contains("name") ||
                        combined.contains("kaun") || combined.contains("who am i") ||
                        combined.contains("jaanti ho") || combined.contains("yaad") ||
                        combined.contains("नाम") || combined.contains("कौन") || combined.contains("याद")
                }
                "location" -> {
                    combined.contains("sheher") || combined.contains("city") ||
                        combined.contains("kahan") || combined.contains("where") ||
                        combined.contains("mausam") || combined.contains("weather") ||
                        combined.contains(entity.value.lowercase(Locale.ROOT))
                }
                "study_work" -> {
                    combined.contains("exam") || combined.contains("padhai") ||
                        combined.contains("study") || combined.contains("college") ||
                        combined.contains("interview") || combined.contains("office") ||
                        combined.contains("kaam") || combined.contains("subject") ||
                        combined.contains("preparation") || combined.contains("taiyari")
                }
                "preference" -> {
                    val prefWords = entity.value.lowercase(Locale.ROOT).split(Regex("\\s+")).filter { it.length >= 3 }
                    combined.contains("pasand") || combined.contains("favorite") ||
                        combined.contains("favourite") || combined.contains("bore") ||
                        combined.contains("chai") || combined.contains("coffee") ||
                        combined.contains("movie") || combined.contains("music") ||
                        combined.contains("khana") || prefWords.any { combined.contains(it) }
                }
                else -> {
                    val valueWords = entity.value.lowercase(Locale.ROOT).split(Regex("\\s+")).filter { it.length >= 4 }
                    combined.contains("yaad") || combined.contains("remember") ||
                        combined.contains("याद") || valueWords.any { combined.contains(it) }
                }
            }
            if (isRelevant) {
                result[key] = entity.value
            }
        }
        return result
    }

    /**
     * Formats relevant memories into a concise prompt line only when relevant memories exist.
     */
    fun formatRelevantMemoryPrompt(userQuery: String, recentTopicText: String = ""): String {
        val relevant = getRelevantMemories(userQuery, recentTopicText)
        if (relevant.isEmpty()) return ""
        return relevant.entries.joinToString("; ") { (k, v) -> "$k=$v" }
    }

    fun observeAllMemories(): kotlinx.coroutines.flow.Flow<List<UserMemoryEntity>> =
        memoryDao.observeAllMemories()

    fun deleteMemoryByKey(key: String) {
        val clean = key.trim()
        if (clean.isBlank()) return
        memoryCache.remove(clean)
        scope.launch {
            try {
                memoryDao.deleteMemory(clean)
            } catch (e: Exception) {
                RafelLogger.logError("Failed to delete memory key=$clean", e)
            }
        }
    }

    fun deleteMemoryById(id: Long, key: String? = null) {
        if (!key.isNullOrBlank()) {
            memoryCache.remove(key)
        }
        scope.launch {
            try {
                memoryDao.deleteMemoryById(id)
                val all = memoryDao.getAllMemories()
                memoryCache.clear()
                all.forEach { memoryCache[it.key] = it }
            } catch (e: Exception) {
                RafelLogger.logError("Failed to delete memory id=$id", e)
            }
        }
    }

    fun reloadMemories() {
        scope.launch {
            try {
                val all = memoryDao.getAllMemories()
                memoryCache.clear()
                all.forEach { memoryCache[it.key] = it }
            } catch (e: Exception) {
                RafelLogger.logError("Failed to reload user memories from Room", e)
            }
        }
    }

    fun clearAllMemories() {
        memoryCache.clear()
        scope.launch {
            try {
                memoryDao.clearAllMemories()
            } catch (_: Exception) {}
        }
    }

    suspend fun saveNote(content: String): NoteEntity? {
        val clean = content.trim()
        if (clean.isBlank()) return null
        val entity = NoteEntity(content = clean, createdAt = System.currentTimeMillis())
        return try {
            val id = memoryDao.insertNote(entity)
            entity.copy(id = id)
        } catch (e: Exception) {
            RafelLogger.logError("Failed to save note", e)
            null
        }
    }

    suspend fun getNotes(query: String? = null): List<NoteEntity> {
        return try {
            val q = query?.trim().orEmpty()
            if (q.isBlank()) memoryDao.getAllNotes() else memoryDao.searchNotes(q)
        } catch (e: Exception) {
            RafelLogger.logError("Failed to load notes", e)
            emptyList()
        }
    }

    fun observeNotes(): kotlinx.coroutines.flow.Flow<List<NoteEntity>> = memoryDao.observeAllNotes()

    suspend fun saveReminder(title: String, triggerAtMillis: Long): ReminderEntity? {
        val clean = title.trim()
        if (clean.isBlank()) return null
        val entity = ReminderEntity(
            title = clean,
            triggerAtMillis = triggerAtMillis,
            isCompleted = false,
            createdAt = System.currentTimeMillis()
        )
        return try {
            val id = memoryDao.insertReminder(entity)
            entity.copy(id = id)
        } catch (e: Exception) {
            RafelLogger.logError("Failed to save reminder", e)
            null
        }
    }

    suspend fun getUpcomingReminders(fromMillis: Long = System.currentTimeMillis()): List<ReminderEntity> {
        return try {
            memoryDao.getUpcomingReminders(fromMillis)
        } catch (e: Exception) {
            RafelLogger.logError("Failed to query upcoming reminders", e)
            emptyList()
        }
    }

    fun observeReminders(): kotlinx.coroutines.flow.Flow<List<ReminderEntity>> = memoryDao.observeAllReminders()

    companion object {
        @Volatile
        private var INSTANCE: MemoryManager? = null

        fun getInstance(context: Context): MemoryManager {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: MemoryManager(context.applicationContext).also { INSTANCE = it }
            }
        }
    }
}
