package com.example.tools

import android.util.Log
import com.example.voice.RafelLiveDiagnostics
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.ConcurrentHashMap

/**
 * 10-stage canonical execution lifecycle for every RAFEL tool/action.
 */
enum class ToolExecutionStage(val stepIndex: Int, val label: String) {
    COMMAND_RECEIVED(1, "COMMAND_RECEIVED"),
    INTENT_CLASSIFIED(2, "INTENT_CLASSIFIED"),
    TOOL_SELECTED(3, "TOOL_SELECTED"),
    TOOL_REGISTERED(4, "TOOL_REGISTERED"),
    SAFETY_CHECK(5, "SAFETY_CHECK"),
    PERMISSION_CHECK(6, "PERMISSION_CHECK"),
    TOOL_EXECUTING(7, "TOOL_EXECUTING"),
    TOOL_EXECUTION_RESULT(8, "TOOL_EXECUTION_RESULT"),
    ACTION_VERIFICATION(9, "ACTION_VERIFICATION"),
    FINAL_RESPONSE(10, "FINAL_RESPONSE")
}

/**
 * Canonical failure taxonomy for diagnostics, self-recovery, and truthful user reporting.
 */
enum class ToolFailureReason(val label: String) {
    PERMISSION_MISSING("Permission missing"),
    TOOL_NOT_REGISTERED("Tool not registered"),
    INVALID_ARGUMENTS("Invalid arguments"),
    FUNCTION_NOT_FOUND("Function not found"),
    EXECUTION_EXCEPTION("Execution exception"),
    ANDROID_API_RESTRICTION("Android API restriction"),
    EXTERNAL_APP_UNAVAILABLE("External application unavailable"),
    ACTION_NOT_VERIFIED("Action not verified"),
    SAFETY_BLOCKED("Safety gate blocked"),
    NEEDS_USER_INPUT("Needs user confirmation or clarification")
}

data class StageEvent(
    val stage: ToolExecutionStage,
    val passed: Boolean,
    val detail: String,
    val timestampMs: Long = System.currentTimeMillis()
)

data class ToolExecutionTrace(
    val traceId: String,
    val source: String,
    val rawCommand: String,
    val classifiedIntent: String,
    val toolName: String,
    val argumentsSummary: String,
    val stages: List<StageEvent>,
    val status: ActionStatus,
    val failureReason: ToolFailureReason?,
    val recoveryAttempted: Boolean = false,
    val recoverySucceeded: Boolean = false,
    val verificationNote: String? = null,
    val rawOutput: String = "",
    val completedAtMs: Long = System.currentTimeMillis()
) {
    fun stageNames(): List<ToolExecutionStage> = stages.map { it.stage }

    fun reachedStage(stage: ToolExecutionStage): Boolean = stages.any { it.stage == stage }
}

data class ToolOperationalStats(
    val toolName: String,
    val totalAttempts: Int = 0,
    val successCount: Int = 0,
    val consecutiveFailures: Int = 0,
    val totalFailures: Int = 0,
    val lastFailureReason: ToolFailureReason? = null,
    val lastErrorMessage: String? = null,
    val lastUpdatedMs: Long = 0L
)

/**
 * Central real-time 10-stage tracer and operational health monitor for all RAFEL tool calls.
 * Never alters CapabilityRegistry's 31 registered capability counts; tracks runtime tool health separately.
 */
object ToolExecutionTracker {

    private const val TAG = "RAFEL_TOOL_TRACE"
    private const val MAX_TRACES = 60

    private val tracesLock = Any()
    private val _recentTraces = MutableStateFlow<List<ToolExecutionTrace>>(emptyList())
    val recentTracesFlow: StateFlow<List<ToolExecutionTrace>> = _recentTraces.asStateFlow()

    private val statsByTool = ConcurrentHashMap<String, ToolOperationalStats>()
    private val _operationalStats = MutableStateFlow<Map<String, ToolOperationalStats>>(emptyMap())
    val operationalStatsFlow: StateFlow<Map<String, ToolOperationalStats>> = _operationalStats.asStateFlow()

    class Builder(
        private val traceId: String,
        private val source: String,
        private val rawCommand: String,
        private val toolName: String,
        private val argumentsSummary: String
    ) {
        private var classifiedIntent: String = "UNKNOWN"
        private val events = mutableListOf<StageEvent>()
        private var recoveryAttempted = false
        private var recoverySucceeded = false
        private var verificationNote: String? = null

        fun setIntent(intent: String): Builder {
            classifiedIntent = intent
            return this
        }

        fun record(stage: ToolExecutionStage, passed: Boolean, detail: String): Builder {
            events.add(StageEvent(stage = stage, passed = passed, detail = detail))
            if (stage.stepIndex <= ToolExecutionStage.TOOL_EXECUTING.stepIndex || !passed) {
                logSafe("$traceId [$toolName] ${stage.stepIndex}/10 ${stage.label} (${if (passed) "OK" else "FAIL"}): $detail")
            }
            return this
        }

        fun markRecovery(attempted: Boolean, succeeded: Boolean, note: String? = null): Builder {
            recoveryAttempted = attempted
            recoverySucceeded = succeeded
            if (!note.isNullOrBlank()) {
                verificationNote = note
            }
            return this
        }

        fun setVerificationNote(note: String?): Builder {
            verificationNote = note
            return this
        }

        fun complete(
            result: ActionResult,
            failureReason: ToolFailureReason?
        ): ToolExecutionTrace {
            // Guarantee canonical 10-stage completion log if short-circuited or completed
            if (events.none { it.stage == ToolExecutionStage.FINAL_RESPONSE }) {
                events.add(
                    StageEvent(
                        stage = ToolExecutionStage.FINAL_RESPONSE,
                        passed = result.status == ActionStatus.SUCCESS || result.status == ActionStatus.PARTIAL_SUCCESS || result.status == ActionStatus.NEEDS_CONFIRMATION,
                        detail = "${result.status.name}: ${result.toUserFacingMessage().take(120)}"
                    )
                )
            }
            val trace = ToolExecutionTrace(
                traceId = traceId,
                source = source,
                rawCommand = rawCommand.take(180),
                classifiedIntent = classifiedIntent,
                toolName = toolName,
                argumentsSummary = argumentsSummary.take(180),
                stages = events.toList(),
                status = result.status,
                failureReason = failureReason,
                recoveryAttempted = recoveryAttempted,
                recoverySucceeded = recoverySucceeded,
                verificationNote = verificationNote ?: result.verificationDetail,
                rawOutput = result.rawOutput
            )
            publish(trace)
            return trace
        }
    }

    fun begin(
        source: String,
        rawCommand: String,
        toolName: String,
        argumentsSummary: String = ""
    ): Builder {
        val traceId = "tr_${System.currentTimeMillis()}_${(100..999).random()}"
        return Builder(
            traceId = traceId,
            source = source,
            rawCommand = rawCommand,
            toolName = toolName,
            argumentsSummary = argumentsSummary
        ).record(
            ToolExecutionStage.COMMAND_RECEIVED,
            passed = true,
            detail = "source=$source, cmd='${rawCommand.take(80)}'"
        )
    }

    private fun publish(trace: ToolExecutionTrace) {
        synchronized(tracesLock) {
            _recentTraces.value = (_recentTraces.value + trace).takeLast(MAX_TRACES)
        }
        updateStats(trace)

        val summary = if (trace.failureReason != null && trace.status == ActionStatus.FAILED) {
            "FAILED (${trace.toolName}) [${trace.failureReason.label}]: ${trace.rawOutput.take(90)}"
        } else {
            "${trace.status.name} (${trace.toolName}): ${trace.rawOutput.take(90)}"
        }
        runCatching {
            RafelLiveDiagnostics.lastToolStatus.value = summary
        }
    }

    private fun updateStats(trace: ToolExecutionTrace) {
        val countsAsOperationalFailure = trace.status == ActionStatus.FAILED &&
            trace.failureReason != ToolFailureReason.SAFETY_BLOCKED &&
            trace.failureReason != ToolFailureReason.NEEDS_USER_INPUT

        val prev = statsByTool[trace.toolName] ?: ToolOperationalStats(toolName = trace.toolName)
        val updated = when (trace.status) {
            ActionStatus.SUCCESS, ActionStatus.PARTIAL_SUCCESS -> prev.copy(
                totalAttempts = prev.totalAttempts + 1,
                successCount = prev.successCount + 1,
                consecutiveFailures = 0,
                lastUpdatedMs = trace.completedAtMs
            )
            ActionStatus.NEEDS_CONFIRMATION, ActionStatus.NEEDS_PERMISSION -> prev.copy(
                totalAttempts = prev.totalAttempts + 1,
                lastFailureReason = trace.failureReason,
                lastErrorMessage = trace.rawOutput.take(140),
                lastUpdatedMs = trace.completedAtMs
            )
            ActionStatus.FAILED -> if (countsAsOperationalFailure) {
                prev.copy(
                    totalAttempts = prev.totalAttempts + 1,
                    consecutiveFailures = prev.consecutiveFailures + 1,
                    totalFailures = prev.totalFailures + 1,
                    lastFailureReason = trace.failureReason,
                    lastErrorMessage = trace.rawOutput.take(140),
                    lastUpdatedMs = trace.completedAtMs
                )
            } else {
                prev.copy(
                    totalAttempts = prev.totalAttempts + 1,
                    lastFailureReason = trace.failureReason,
                    lastErrorMessage = trace.rawOutput.take(140),
                    lastUpdatedMs = trace.completedAtMs
                )
            }
        }
        statsByTool[trace.toolName] = updated
        _operationalStats.value = statsByTool.toMap()
    }

    /**
     * Maps any tool output + exception/gate context to the canonical 8+2 failure taxonomy.
     */
    fun classifyFailureReason(
        toolName: String,
        actionResult: ActionResult,
        isRegistered: Boolean = true,
        safetyDenied: Boolean = false,
        invalidArguments: Boolean = false,
        handlerMissing: Boolean = false,
        threwException: Boolean = false
    ): ToolFailureReason? {
        if (threwException) return ToolFailureReason.EXECUTION_EXCEPTION
        if (actionResult.status == ActionStatus.SUCCESS || actionResult.status == ActionStatus.PARTIAL_SUCCESS) {
            return null
        }
        val raw = actionResult.rawOutput
        val lower = raw.lowercase()

        if (!isRegistered) return ToolFailureReason.TOOL_NOT_REGISTERED
        if (handlerMissing || lower.startsWith("error: tool $toolName not found") || lower.contains("function not found")) {
            return ToolFailureReason.FUNCTION_NOT_FOUND
        }
        if (invalidArguments ||
            lower.startsWith("error: missing ") ||
            lower.startsWith("error: invalid ") ||
            lower.contains("argument") && lower.contains("missing")
        ) {
            return ToolFailureReason.INVALID_ARGUMENTS
        }
        if (safetyDenied || lower.startsWith("denied:") || lower.startsWith("tool request rejected")) {
            return ToolFailureReason.SAFETY_BLOCKED
        }
        if (actionResult.status == ActionStatus.NEEDS_PERMISSION ||
            lower.startsWith("permission_denied:") ||
            lower.startsWith("permission_required:") ||
            lower.startsWith("needs_permission:") ||
            lower.startsWith("accessibility_off:") ||
            lower.startsWith("screen_share_inactive:") ||
            lower.contains("permission is required") ||
            lower.contains("permission not granted") ||
            lower.contains("accessibility service is off")
        ) {
            return ToolFailureReason.PERMISSION_MISSING
        }
        if (actionResult.status == ActionStatus.NEEDS_CONFIRMATION ||
            lower.startsWith("needs_confirmation:") ||
            lower.startsWith("ambiguous:") ||
            lower.startsWith("ambiguous_period:") ||
            lower.startsWith("needs_clarification:")
        ) {
            return ToolFailureReason.NEEDS_USER_INPUT
        }
        if (lower.startsWith("not_installed:") ||
            lower.contains("not installed") ||
            lower.contains("no dialer activity") ||
            lower.contains("no clock app") ||
            lower.contains("no launch intent") ||
            lower.contains("no email") ||
            lower.contains("activitynotfoundexception")
        ) {
            return ToolFailureReason.EXTERNAL_APP_UNAVAILABLE
        }
        if (lower.startsWith("restricted:") ||
            lower.contains("bal_restricted") ||
            lower.contains("background launch") ||
            lower.contains("volume is fixed") ||
            lower.contains("requires android ") ||
            lower.contains("security restriction") ||
            lower.contains("securityexception")
        ) {
            return ToolFailureReason.ANDROID_API_RESTRICTION
        }
        if (lower.contains("verify") ||
            lower.contains("readback") ||
            lower.contains("verification") ||
            lower.contains("could not capture") ||
            lower.contains("not_found:")
        ) {
            return ToolFailureReason.ACTION_NOT_VERIFIED
        }
        if (threwException || lower.startsWith("error executing $toolName")) {
            return ToolFailureReason.EXECUTION_EXCEPTION
        }
        return ToolFailureReason.ACTION_NOT_VERIFIED
    }

    fun getUnhealthyTools(minConsecutiveFailures: Int = 2): List<ToolOperationalStats> {
        return statsByTool.values
            .filter { it.consecutiveFailures >= minConsecutiveFailures }
            .sortedByDescending { it.consecutiveFailures }
    }

    /**
     * Separates live operational tool health from CapabilityRegistry's 31 static/permission capability statuses.
     */
    fun buildOperationalHealthSummary(): String {
        val unhealthy = getUnhealthyTools(minConsecutiveFailures = 2)
        if (unhealthy.isEmpty()) {
            val recentFailures = statsByTool.values.filter { it.totalFailures > 0 && it.consecutiveFailures > 0 }
            if (recentFailures.isEmpty()) {
                return "Operational Tool Health: All executed tools are healthy with zero ongoing failures."
            }
            val single = recentFailures.joinToString("; ") { stat ->
                "${stat.toolName}: ${stat.lastFailureReason?.label ?: "Error"}"
            }
            return "Operational Tool Health: Recent single-turn issues -> $single"
        }
        val details = unhealthy.joinToString("; ") { stat ->
            "${stat.toolName} failed ${stat.consecutiveFailures}x (${stat.lastFailureReason?.label ?: "Unknown"}: ${stat.lastErrorMessage?.take(80) ?: "error"})"
        }
        return "Operational Tool Health Warning: Repeated runtime failures detected -> $details"
    }

    fun clearForTesting() {
        synchronized(tracesLock) {
            _recentTraces.value = emptyList()
        }
        statsByTool.clear()
        _operationalStats.value = emptyMap()
    }

    private fun logSafe(msg: String) {
        runCatching { Log.i(TAG, msg) }
    }
}
