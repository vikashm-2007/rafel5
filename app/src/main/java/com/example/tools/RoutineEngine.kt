package com.example.tools

import android.content.Context
import com.example.memory.RafelMemoryDatabase
import com.example.phone.PhoneControlManager
import com.example.voice.VoiceConfig
import java.util.Locale

/**
 * Multi-action Routine Engine executing single-command preset & custom routines.
 */
class RoutineEngine(
    private val context: Context,
    private val phoneControlManager: PhoneControlManager = PhoneControlManager(context)
) {

    suspend fun runRoutine(
        routineName: String,
        navigationQuery: String? = null
    ): String {
        val normalized = normalizeRoutineKey(routineName)
        val steps = mutableListOf<String>()

        when (normalized) {
            "good_night" -> {
                steps.add(phoneControlManager.toggleDeviceSetting("dnd", "on"))
                steps.add(phoneControlManager.setBrightness(10))
                steps.add(phoneControlManager.controlMedia("pause"))
                val upcomingReminders = runCatching {
                    RafelMemoryDatabase.getInstance(context).memoryDao()
                        .getUpcomingReminders(System.currentTimeMillis())
                }.getOrDefault(emptyList())
                if (upcomingReminders.isNotEmpty()) {
                    val next = upcomingReminders.first()
                    steps.add("Next reminder: '${next.title}'. Subah ka alarm check ya set karne ke liye bol sakte ho.")
                } else {
                    steps.add("Good night! Agar subah ka alarm lagana hai to time bata do.")
                }
            }

            "office_mode", "study_mode" -> {
                val modeTitle = if (normalized == "study_mode") "Study Mode" else "Office Mode"
                steps.add(phoneControlManager.toggleDeviceSetting("silent", "on"))
                steps.add(phoneControlManager.controlMedia("pause"))
                val reminders = runCatching {
                    RafelMemoryDatabase.getInstance(context).memoryDao()
                        .getUpcomingReminders(System.currentTimeMillis())
                }.getOrDefault(emptyList())
                val calendarSummary = phoneControlManager.getTodayCalendarSummary()
                val pendingText = if (reminders.isEmpty()) {
                    "No pending reminders."
                } else {
                    "Pending reminders (${reminders.size}): " +
                        reminders.take(3).joinToString("; ") { it.title }
                }
                steps.add("$modeTitle activated. $pendingText $calendarSummary".trim())
            }

            "driving_mode" -> {
                VoiceConfig.setDrivingModeEnabled(context, true)
                steps.add("Driving Mode ON kar diya hai (hands-free notifications & call alerts active).")
                steps.add(phoneControlManager.setVolumePercent(85))
                if (!navigationQuery.isNullOrBlank()) {
                    steps.add(phoneControlManager.openMaps(navigationQuery))
                } else {
                    steps.add("Google Maps kholne ke liye destination bol sakte ho.")
                }
            }

            else -> {
                val customSteps = loadCustomRoutine(normalized)
                if (customSteps != null) {
                    customSteps.forEach { step ->
                        steps.add(executeCustomStep(step))
                    }
                } else {
                    return "Unknown routine '$routineName'. Available routines: Good Night, Office Mode, Study Mode, Driving Mode."
                }
            }
        }

        return steps.filter { it.isNotBlank() }.joinToString(" | ")
    }

    fun saveCustomRoutine(name: String, actions: List<String>): String {
        val key = normalizeRoutineKey(name)
        if (key.isBlank() || actions.isEmpty()) {
            return "Routine name and at least one action are required."
        }
        context.getSharedPreferences(PREFS_ROUTINES, Context.MODE_PRIVATE)
            .edit()
            .putString(key, actions.joinToString("\n") { it.trim() })
            .apply()
        return "Custom routine '$name' saved with ${actions.size} steps."
    }

    fun loadCustomRoutine(name: String): List<String>? {
        val key = normalizeRoutineKey(name)
        val raw = context.getSharedPreferences(PREFS_ROUTINES, Context.MODE_PRIVATE)
            .getString(key, null)
            ?.trim()
        if (raw.isNullOrBlank()) return null
        return raw.lines().map { it.trim() }.filter { it.isNotBlank() }
    }

    private fun executeCustomStep(step: String): String {
        val lower = step.lowercase(Locale.ROOT)
        return when {
            lower == "dnd_on" -> phoneControlManager.toggleDeviceSetting("dnd", "on")
            lower == "silent_on" -> phoneControlManager.toggleDeviceSetting("silent", "on")
            lower == "media_pause" -> phoneControlManager.controlMedia("pause")
            lower.startsWith("brightness:") -> {
                val pct = lower.substringAfter("brightness:").trim().toIntOrNull() ?: 50
                phoneControlManager.setBrightness(pct)
            }
            lower.startsWith("volume:") -> {
                val pct = lower.substringAfter("volume:").trim().toIntOrNull() ?: 70
                phoneControlManager.setVolumePercent(pct)
            }
            lower == "driving_on" -> {
                VoiceConfig.setDrivingModeEnabled(context, true)
                "Driving Mode enabled."
            }
            else -> "Executed step: $step"
        }
    }

    companion object {
        private const val PREFS_ROUTINES = "RafelRoutinePrefs"

        fun normalizeRoutineKey(raw: String): String {
            val lower = raw.trim().lowercase(Locale.ROOT)
            return when {
                lower.contains("good night") || lower.contains("goodnight") ||
                    lower.contains("night") || lower.contains("शुभ रात्रि") ||
                    lower.contains("गुड नाइट") || lower.contains("सोने") -> "good_night"
                lower.contains("study") || lower.contains("पढ़ाई") || lower.contains("padhai") -> "study_mode"
                lower.contains("office") || lower.contains("work") || lower.contains("ऑफिस") -> "office_mode"
                lower.contains("driving") || lower.contains("bike") || lower.contains("car") ||
                    lower.contains("ड्राइविंग") || lower.contains("बाइक") -> "driving_mode"
                else -> lower.replace(Regex("[^a-z0-9]+"), "_").trim('_')
            }
        }
    }
}
