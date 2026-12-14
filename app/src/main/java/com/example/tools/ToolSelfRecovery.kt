package com.example.tools

import android.content.Context
import com.example.camera.CameraVisionManager
import com.example.phone.PhoneControlManager
import com.example.tools.ToolJsonArgs.safeString
import kotlinx.serialization.json.JsonObject

data class RecoveryOutcome(
    val attempted: Boolean,
    val recovered: Boolean,
    val result: ActionResult,
    val recoveryNote: String? = null
)

/**
 * Self-diagnosis and safe automatic recovery handler for failed/blocked RAFEL tool calls.
 * Always remains 100% honest: never marks an unverified or failed action as successful.
 */
object ToolSelfRecovery {

    suspend fun attemptRecoveryIfPossible(
        context: Context,
        toolName: String,
        args: JsonObject,
        initialResult: ActionResult,
        failureReason: ToolFailureReason?,
        phoneControl: PhoneControlManager,
        appLauncher: AppLauncherTool
    ): RecoveryOutcome {
        if (initialResult.status == ActionStatus.SUCCESS ||
            initialResult.status == ActionStatus.PARTIAL_SUCCESS ||
            initialResult.status == ActionStatus.NEEDS_CONFIRMATION
        ) {
            return RecoveryOutcome(attempted = false, recovered = false, result = initialResult)
        }

        val lower = initialResult.rawOutput.lowercase()

        // 1. Torch hardware busy while CameraVisionManager holds camera -> release camera vision & retry once
        if (toolName == "toggleTorch" &&
            (lower.contains("in use") || lower.contains("camera_in_use") || lower.contains("unavailable"))
        ) {
            val visionManager = runCatching { CameraVisionManager.getInstance(context) }.getOrNull()
            if (visionManager != null && visionManager.isVisionActiveFlow.value) {
                visionManager.stopCameraVision()
                val mode = args.safeString("state", "mode") ?: "toggle"
                val retriedRaw = phoneControl.controlFlashlight(mode)
                val retried = ActionResult.fromRawOutput(toolName, retriedRaw)
                return RecoveryOutcome(
                    attempted = true,
                    recovered = retried.status == ActionStatus.SUCCESS,
                    result = if (retried.status == ActionStatus.SUCCESS) {
                        retried.copy(verificationDetail = "Recovered after releasing active Camera Vision session")
                    } else retried,
                    recoveryNote = if (retried.status == ActionStatus.SUCCESS) {
                        "Stopped active Camera Vision so flashlight could turn $mode."
                    } else null
                )
            }
        }

        // 2. Camera app launch failed -> try AppLauncherTool("Camera")
        if (toolName == "openCamera" && initialResult.status == ActionStatus.FAILED) {
            val fallback = appLauncher.launchApp("Camera")
            if (fallback is AppLaunchResult.Success) {
                val res = ActionResult.fromRawOutput(toolName, fallback.toAiResponse())
                    .copy(verificationDetail = "Recovered via AppLauncher Camera lookup")
                return RecoveryOutcome(attempted = true, recovered = true, result = res, recoveryNote = "Opened Camera via app launcher fallback.")
            }
        }

        // 3. OpenMaps failed -> open Google Maps search in Rafel In-App Browser
        if ((toolName == "openMaps" || toolName == "navigate") && initialResult.status == ActionStatus.FAILED) {
            val dest = args.safeString("destination")
            if (!dest.isNullOrBlank()) {
                val url = "https://www.google.com/maps/search/?api=1&query=${android.net.Uri.encode(dest)}"
                val opened = com.example.ui.browser.BrowserActivity.launch(context, url)
                if (opened) {
                    val res = ActionResult(
                        status = ActionStatus.PARTIAL_SUCCESS,
                        toolName = toolName,
                        summary = "PARTIAL_SUCCESS: Maps app unavailable; opened route for '$dest' in Rafel Mini Browser.",
                        rawOutput = "PARTIAL_SUCCESS: Maps app unavailable; opened route for '$dest' in Rafel Mini Browser.",
                        verificationDetail = "Recovered using Rafel In-App Browser fallback"
                    )
                    return RecoveryOutcome(attempted = true, recovered = true, result = res, recoveryNote = "Opened Maps web search in Mini Browser.")
                }
            }
        }

        // 4. YouTube search failed -> open YouTube web search in Rafel In-App Browser
        if (toolName == "searchYouTube" && initialResult.status == ActionStatus.FAILED) {
            val query = args.safeString("query")
            if (!query.isNullOrBlank()) {
                val url = "https://www.youtube.com/results?search_query=${android.net.Uri.encode(query)}"
                val opened = com.example.ui.browser.BrowserActivity.launch(context, url)
                if (opened) {
                    val res = ActionResult(
                        status = ActionStatus.PARTIAL_SUCCESS,
                        toolName = toolName,
                        summary = "PARTIAL_SUCCESS: YouTube app unavailable; opened '$query' search in Rafel Mini Browser.",
                        rawOutput = "PARTIAL_SUCCESS: YouTube app unavailable; opened '$query' search in Rafel Mini Browser.",
                        verificationDetail = "Recovered via Rafel Mini Browser fallback"
                    )
                    return RecoveryOutcome(attempted = true, recovered = true, result = res, recoveryNote = "Opened YouTube search in Mini Browser.")
                }
            }
        }

        return RecoveryOutcome(
            attempted = false,
            recovered = false,
            result = initialResult,
            recoveryNote = failureReason?.let { "Diagnosed: ${it.label}" }
        )
    }

    fun buildHonestFailureExplanation(
        toolName: String,
        result: ActionResult,
        failureReason: ToolFailureReason?
    ): String {
        val base = result.toUserFacingMessage()
        val effectiveReason = failureReason ?: when (result.status) {
            ActionStatus.NEEDS_PERMISSION -> ToolFailureReason.PERMISSION_MISSING
            ActionStatus.NEEDS_CONFIRMATION -> ToolFailureReason.NEEDS_USER_INPUT
            else -> null
        }
        val core = when (effectiveReason) {
            ToolFailureReason.PERMISSION_MISSING ->
                "$base (Karan: ${result.missingPermission ?: "Android permission / Accessibility"} missing hai — Settings se allow karke dubara bolein.)"
            ToolFailureReason.EXTERNAL_APP_UNAVAILABLE ->
                "$base (Required app is device par available ya installed nahi mila.)"
            ToolFailureReason.ANDROID_API_RESTRICTION ->
                "$base (Android OS background/system restriction ke kaaran direct action block hua.)"
            ToolFailureReason.INVALID_ARGUMENTS ->
                "$base (Kripya poori jankari ke saath dubara command dein.)"
            ToolFailureReason.TOOL_NOT_REGISTERED, ToolFailureReason.FUNCTION_NOT_FOUND ->
                "Tool '$toolName' abhi system registry mein connected nahi hai."
            ToolFailureReason.EXECUTION_EXCEPTION ->
                "Action execute karte waqt error aaya: $base"
            ToolFailureReason.ACTION_NOT_VERIFIED ->
                "$base (Action verify nahi ho paya, isliye main jhootha success nahi bol raha.)"
            else -> base
        }
        val stats = ToolExecutionTracker.operationalStatsFlow.value
        val canonical = ToolRegistry.findTool(toolName)?.name ?: toolName
        val toolStats = stats[canonical] ?: stats[toolName]
        return if (toolStats != null && toolStats.consecutiveFailures >= 2) {
            "$core (Dhyan dein: '$canonical' pichli ${toolStats.consecutiveFailures} baar se fail ho raha hai — ${toolStats.lastFailureReason?.label ?: "Error"}.)"
        } else {
            core
        }
    }
}
