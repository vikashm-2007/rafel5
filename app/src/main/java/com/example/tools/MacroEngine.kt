package com.example.tools

import android.content.Context
import com.example.accessibility.RafelAccessibilityService
import com.example.voice.RafelLogger
import kotlinx.coroutines.delay
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class MacroStep(
    val action: String, // openApp, tapText, typeText, waitForText, goBack, scroll
    val target: String = "",
    val text: String = "",
    val optional: Boolean = false,
    val timeoutMs: Long = 2500L,
    val delayAfterMs: Long = 350L
)

@Serializable
data class MacroPlaybook(
    val id: String,
    val name: String,
    val aliases: List<String> = emptyList(),
    val description: String = "",
    val steps: List<MacroStep> = emptyList()
)

@Serializable
data class MacroPlaybookCatalog(
    val macros: List<MacroPlaybook> = emptyList()
)

data class MacroExecutionResult(
    val macroId: String,
    val macroName: String,
    val success: Boolean,
    val stepsCompleted: Int,
    val totalSteps: Int,
    val skippedOptionalSteps: Int,
    val message: String
)

/**
 * Abstraction for macro UI steps so both live Android AccessibilityService execution
 * and deterministic Robolectric/unit tests can execute playbooks reliably.
 */
interface MacroStepExecutor {
    suspend fun openApp(appName: String): Boolean
    suspend fun tapText(target: String, timeoutMs: Long): Boolean
    suspend fun typeText(text: String): Boolean
    suspend fun waitForText(target: String, timeoutMs: Long): Boolean
    suspend fun goBack(): Boolean
    suspend fun scroll(direction: String): Boolean
}

class AndroidAccessibilityMacroExecutor(
    private val context: Context
) : MacroStepExecutor {
    private val appLauncher = AppLauncherTool(context)

    override suspend fun openApp(appName: String): Boolean {
        val res = appLauncher.launchApp(appName)
        return res.toAiResponse().startsWith("SUCCESS", ignoreCase = true)
    }

    override suspend fun tapText(target: String, timeoutMs: Long): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs.coerceIn(300L, 10000L)
        while (System.currentTimeMillis() <= deadline) {
            if (RafelAccessibilityService.clickTextOnScreen(target)) return true
            delay(250L)
        }
        return false
    }

    override suspend fun typeText(text: String): Boolean {
        return RafelAccessibilityService.typeTextOnScreen(text)
    }

    override suspend fun waitForText(target: String, timeoutMs: Long): Boolean {
        return RafelAccessibilityService.waitForTextOnScreen(target, timeoutMs)
    }

    override suspend fun goBack(): Boolean {
        return RafelAccessibilityService.performNavigationOrScroll("back")
            .startsWith("SUCCESS", ignoreCase = true)
    }

    override suspend fun scroll(direction: String): Boolean {
        val action = if (direction.equals("up", ignoreCase = true)) "scroll_up" else "scroll_down"
        return RafelAccessibilityService.performNavigationOrScroll(action)
            .startsWith("SUCCESS", ignoreCase = true)
    }
}

object BuiltinMacros {
    private val json = Json { ignoreUnknownKeys = true }

    fun loadFromAssets(context: Context): List<MacroPlaybook> {
        return try {
            val raw = context.assets.open("macros/builtin_macros.json")
                .bufferedReader(Charsets.UTF_8)
                .use { it.readText() }
            val catalog = json.decodeFromString<MacroPlaybookCatalog>(raw)
            if (catalog.macros.isNotEmpty()) catalog.macros else fallbackMacros()
        } catch (e: Exception) {
            RafelLogger.logDiagnostic("BuiltinMacros asset fallback used: ${e.message}")
            fallbackMacros()
        }
    }

    fun parseCatalogJson(rawJson: String): List<MacroPlaybook> {
        return json.decodeFromString<MacroPlaybookCatalog>(rawJson).macros
    }

    fun findMacro(macros: List<MacroPlaybook>, query: String): MacroPlaybook? {
        val norm = query.trim().lowercase()
        if (norm.isBlank()) return null
        return macros.firstOrNull { m ->
            m.id.equals(norm, ignoreCase = true) ||
                m.name.equals(norm, ignoreCase = true) ||
                m.aliases.any { it.equals(norm, ignoreCase = true) }
        } ?: macros.firstOrNull { m ->
            norm.contains(m.id.lowercase()) ||
                norm.contains(m.name.lowercase()) ||
                m.aliases.any { norm.contains(it.lowercase()) || it.lowercase().contains(norm) }
        }
    }

    fun fallbackMacros(): List<MacroPlaybook> = listOf(
        MacroPlaybook(
            id = "whatsapp_status_check",
            name = "WhatsApp Status Check",
            aliases = listOf("whatsapp status", "status dikhao", "whatsapp updates"),
            description = "Opens WhatsApp and opens the Updates/Status tab.",
            steps = listOf(
                MacroStep(action = "openApp", target = "WhatsApp", delayAfterMs = 900L),
                MacroStep(action = "waitForText", target = "Updates", optional = true, timeoutMs = 2500L),
                MacroStep(action = "tapText", target = "Updates", optional = true, timeoutMs = 2000L),
                MacroStep(action = "tapText", target = "Status", optional = true, timeoutMs = 1500L)
            )
        ),
        MacroPlaybook(
            id = "youtube_shorts",
            name = "YouTube Shorts",
            aliases = listOf("youtube shorts", "shorts chalao"),
            description = "Opens YouTube and taps Shorts.",
            steps = listOf(
                MacroStep(action = "openApp", target = "YouTube", delayAfterMs = 900L),
                MacroStep(action = "waitForText", target = "Shorts", optional = true, timeoutMs = 2500L),
                MacroStep(action = "tapText", target = "Shorts", optional = false, timeoutMs = 2000L)
            )
        ),
        MacroPlaybook(
            id = "instagram_reels",
            name = "Instagram Reels",
            aliases = listOf("instagram reels", "reels chalao"),
            description = "Opens Instagram and taps Reels.",
            steps = listOf(
                MacroStep(action = "openApp", target = "Instagram", delayAfterMs = 900L),
                MacroStep(action = "waitForText", target = "Reels", optional = true, timeoutMs = 2500L),
                MacroStep(action = "tapText", target = "Reels", optional = false, timeoutMs = 2000L)
            )
        ),
        MacroPlaybook(
            id = "scroll_feed_and_read",
            name = "Scroll Current Feed",
            aliases = listOf("scroll feed", "neeche scroll karo"),
            description = "Scrolls down on the active screen.",
            steps = listOf(
                MacroStep(action = "scroll", target = "down", optional = false, timeoutMs = 1500L),
                MacroStep(action = "scroll", target = "down", optional = true, timeoutMs = 1500L)
            )
        )
    )
}

/**
 * Multi-step UI Macro / Playbook runner supporting optional steps and per-step timeouts.
 */
class MacroEngine(
    private val context: Context? = null,
    private val stepExecutor: MacroStepExecutor? = null,
    private val macroProvider: (() -> List<MacroPlaybook>)? = null
) {
    fun listMacros(): List<MacroPlaybook> {
        return macroProvider?.invoke()
            ?: context?.let { BuiltinMacros.loadFromAssets(it) }
            ?: BuiltinMacros.fallbackMacros()
    }

    suspend fun runMacroByName(macroQuery: String): MacroExecutionResult {
        val macros = listMacros()
        val playbook = BuiltinMacros.findMacro(macros, macroQuery)
            ?: return MacroExecutionResult(
                macroId = macroQuery,
                macroName = macroQuery,
                success = false,
                stepsCompleted = 0,
                totalSteps = 0,
                skippedOptionalSteps = 0,
                message = "NOT_FOUND: Macro '$macroQuery' not found. Available: ${macros.joinToString(", ") { it.name }}."
            )
        return runPlaybook(playbook)
    }

    suspend fun runPlaybook(playbook: MacroPlaybook): MacroExecutionResult {
        val executor = stepExecutor
            ?: context?.let { AndroidAccessibilityMacroExecutor(it) }
            ?: return MacroExecutionResult(
                macroId = playbook.id,
                macroName = playbook.name,
                success = false,
                stepsCompleted = 0,
                totalSteps = playbook.steps.size,
                skippedOptionalSteps = 0,
                message = "ERROR: Macro executor unavailable."
            )

        val needsAccessibility = playbook.steps.any { !it.action.equals("openApp", ignoreCase = true) }
        if (stepExecutor == null && needsAccessibility && RafelAccessibilityService.instance == null) {
            return MacroExecutionResult(
                macroId = playbook.id,
                macroName = playbook.name,
                success = false,
                stepsCompleted = 0,
                totalSteps = playbook.steps.size,
                skippedOptionalSteps = 0,
                message = "ACCESSIBILITY_OFF: Macro '${playbook.name}' needs Rafel Automation Accessibility enabled in Settings."
            )
        }

        var completed = 0
        var skippedOptional = 0

        for ((idx, step) in playbook.steps.withIndex()) {
            val ok = executeSingleStep(executor, step)
            if (ok) {
                completed++
                if (step.delayAfterMs > 0L && stepExecutor == null) {
                    delay(step.delayAfterMs.coerceAtMost(3000L))
                }
            } else if (step.optional) {
                skippedOptional++
            } else {
                return MacroExecutionResult(
                    macroId = playbook.id,
                    macroName = playbook.name,
                    success = false,
                    stepsCompleted = completed,
                    totalSteps = playbook.steps.size,
                    skippedOptionalSteps = skippedOptional,
                    message = "FAILED: Macro '${playbook.name}' stopped at step ${idx + 1} (${step.action} '${step.target.ifBlank { step.text }}')."
                )
            }
        }

        return MacroExecutionResult(
            macroId = playbook.id,
            macroName = playbook.name,
            success = true,
            stepsCompleted = completed,
            totalSteps = playbook.steps.size,
            skippedOptionalSteps = skippedOptional,
            message = "SUCCESS: Macro '${playbook.name}' finished ($completed/${playbook.steps.size} steps executed" +
                (if (skippedOptional > 0) ", $skippedOptional optional skipped)." else ").")
        )
    }

    private suspend fun executeSingleStep(executor: MacroStepExecutor, step: MacroStep): Boolean {
        return when (step.action.trim().lowercase()) {
            "openapp" -> executor.openApp(step.target)
            "taptext" -> executor.tapText(step.target, step.timeoutMs)
            "typetext" -> executor.typeText(step.text.ifBlank { step.target })
            "waitfortext" -> executor.waitForText(step.target, step.timeoutMs)
            "goback" -> executor.goBack()
            "scroll" -> executor.scroll(step.target.ifBlank { "down" })
            else -> false
        }
    }
}
