package com.example.tools

import android.Manifest
import android.content.Context
import android.os.Build
import com.example.BuildConfig
import com.example.accessibility.RafelAccessibilityService
import com.example.camera.CameraVisionManager
import com.example.capability.PermissionChecker
import com.example.phone.IncomingCallManager
import com.example.phone.PhoneControlManager
import com.example.screen.ScreenCaptureManager
import com.example.tools.ToolJsonArgs.safeBoolean
import com.example.tools.ToolJsonArgs.safeDouble
import com.example.tools.ToolJsonArgs.safeInt
import com.example.tools.ToolJsonArgs.safeIntList
import com.example.tools.ToolJsonArgs.safeLong
import com.example.tools.ToolJsonArgs.safeString
import com.example.tools.ToolJsonArgs.safeStringList
import com.example.util.PermissionHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject

open class ToolExecutionEngine(private val context: Context) {

    val phoneControl = PhoneControlManager(context)
    val appLauncher = AppLauncherTool(context)
    val messagingHub = com.example.messaging.MessagingHub(context)
    val reminderScheduler = ReminderScheduler(context)
    val expenseTracker = ExpenseTracker(context)
    val routineEngine = RoutineEngine(context, phoneControl)
    val userRuleManager = com.example.memory.UserRuleManager.getInstance(context)
    val macroEngine = MacroEngine(context)
    val musicVibesManager = MusicVibesManager(context)
    val composioManager = com.example.composio.ComposioManager.getInstance(context)
    private val activityHistory = com.example.memory.ActivityHistoryManager.getInstance(context)
    private val memoryManager = com.example.memory.MemoryManager.getInstance(context)
    private val permissionChecker = PermissionChecker(context)
    private val permissionCoordinator = ToolPermissionCoordinator.getInstance(context)
    private val structuredResultsByCallId = java.util.concurrent.ConcurrentHashMap<String, ActionResult>()

    fun resolveStructuredResult(
        toolCallId: String?,
        toolName: String,
        rawOutput: String
    ): ActionResult {
        if (!toolCallId.isNullOrBlank()) {
            structuredResultsByCallId.remove(toolCallId)?.let { return it }
        }
        return ActionResult.fromRawOutput(toolName, rawOutput)
    }

    private fun cacheStructuredResult(turnContext: UserTurnContext?, result: ActionResult) {
        val callId = turnContext?.toolCallId ?: return
        if (callId.isBlank()) return
        if (structuredResultsByCallId.size > 64) {
            structuredResultsByCallId.clear()
        }
        structuredResultsByCallId[callId] = result
    }

    open suspend fun executeStructured(
        name: String,
        args: JsonObject,
        turnContext: UserTurnContext?
    ): ActionResult = withContext(Dispatchers.IO) {
        val rawCommand = turnContext?.transcript?.takeIf { it.isNotBlank() } ?: "$name($args)"
        val source = when {
            turnContext?.userTurnId?.startsWith("voice_fallback_") == true -> "voice_fallback"
            turnContext?.userTurnId?.startsWith("text_") == true -> "chat"
            turnContext?.toolCallId?.startsWith("call_fallback_") == true -> "live_fallback"
            turnContext != null -> "live_or_rest"
            else -> "direct"
        }

        val trace = ToolExecutionTracker.begin(
            source = source,
            rawCommand = rawCommand,
            toolName = name,
            argumentsSummary = args.toString()
        )

        val classifiedIntent = turnContext?.transcript
            ?.takeIf { it.isNotBlank() }
            ?.let { AssistantIntentRouter.classifyIntent(it).intent.name }
            ?: "MODEL_FUNCTION_CALL"
        trace.setIntent(classifiedIntent)
            .record(ToolExecutionStage.INTENT_CLASSIFIED, true, classifiedIntent)
            .record(ToolExecutionStage.TOOL_SELECTED, true, "$name args=${args.keys.joinToString(",")}")

        if (BuildConfig.DEBUG) {
            android.util.Log.i(
                "RAFEL_MESSAGE_TRACE",
                "Stage 1 & 2: Recognized tool function call: toolName=$name, turnTranscript=${turnContext?.transcript ?: "(no turn transcript)"}"
            )
        }

        // Stage 4: Authoritative Tool Registry verification
        val descriptor = ToolRegistry.findTool(name)
        if (descriptor == null) {
            val raw = "Error: Tool $name not found."
            val res = ActionResult.fromRawOutput(name, raw)
            trace.record(ToolExecutionStage.TOOL_REGISTERED, false, "Tool '$name' not registered in ToolRegistry")
                .record(ToolExecutionStage.SAFETY_CHECK, false, "Skipped: unregistered tool")
                .record(ToolExecutionStage.PERMISSION_CHECK, false, "Skipped: unregistered tool")
                .record(ToolExecutionStage.TOOL_EXECUTING, false, "Skipped: unregistered tool")
                .record(ToolExecutionStage.TOOL_EXECUTION_RESULT, false, raw)
                .record(ToolExecutionStage.ACTION_VERIFICATION, false, "Unregistered tool rejected")
                .complete(res, ToolFailureReason.TOOL_NOT_REGISTERED)
            activityHistory.recordToolExecutionAsync(name, raw, null)
            return@withContext res
        }
        trace.record(ToolExecutionStage.TOOL_REGISTERED, true, "Registered as '${descriptor.name}' (${descriptor.category})")

        // Stage 5: Safety Gate verification
        val gateDecision = try {
            ToolSafetyGate.evaluate(name, args, turnContext)
        } catch (e: Exception) {
            val err = "Error executing $name: ${e.message}"
            val res = ActionResult.fromRawOutput(name, err)
            trace.record(ToolExecutionStage.SAFETY_CHECK, false, "SafetyGate exception: ${e.message}")
                .record(ToolExecutionStage.PERMISSION_CHECK, false, "Aborted")
                .record(ToolExecutionStage.TOOL_EXECUTING, false, "Aborted")
                .record(ToolExecutionStage.TOOL_EXECUTION_RESULT, false, err)
                .record(ToolExecutionStage.ACTION_VERIFICATION, false, "Exception in safety gate")
                .complete(res, ToolFailureReason.EXECUTION_EXCEPTION)
            return@withContext res
        }

        if (!gateDecision.allowed) {
            android.util.Log.w("RAFEL_MESSAGE_TRACE", "ToolSafetyGate denied tool $name: ${gateDecision.reason}")
            val deniedRes = ActionResult.fromRawOutput(name, gateDecision.reason)
            trace.record(ToolExecutionStage.SAFETY_CHECK, false, gateDecision.reason)
                .record(ToolExecutionStage.PERMISSION_CHECK, false, "Blocked by ToolSafetyGate")
                .record(ToolExecutionStage.TOOL_EXECUTING, false, "Blocked by ToolSafetyGate")
                .record(ToolExecutionStage.TOOL_EXECUTION_RESULT, false, gateDecision.reason)
                .record(ToolExecutionStage.ACTION_VERIFICATION, false, "Denied before execution")
                .complete(deniedRes, ToolFailureReason.SAFETY_BLOCKED)
            activityHistory.recordToolExecutionAsync(name, gateDecision.reason, gateDecision.target)
            return@withContext deniedRes
        }
        trace.record(ToolExecutionStage.SAFETY_CHECK, true, gateDecision.reason)

        // Argument validation (after safety gate so openApp gateDecision.target fallback stays intact)
        val hasOpenAppFallbackTarget = descriptor.name == "openApp" &&
            !gateDecision.target.isNullOrBlank() &&
            gateDecision.target != "model_target"
        val validation = if (hasOpenAppFallbackTarget) {
            ToolValidationResult(valid = true, detail = "Validated openApp via safety target")
        } else {
            ToolRegistry.validateArguments(name, args, turnContext)
        }
        if (!validation.valid) {
            val invalidRaw = "ERROR: ${validation.detail}"
            val invalidRes = ActionResult.fromRawOutput(name, invalidRaw)
            trace.record(ToolExecutionStage.PERMISSION_CHECK, true, "Skipped permission check due to invalid args")
                .record(ToolExecutionStage.TOOL_EXECUTING, false, "Invalid arguments: ${validation.detail}")
                .record(ToolExecutionStage.TOOL_EXECUTION_RESULT, false, invalidRaw)
                .record(ToolExecutionStage.ACTION_VERIFICATION, false, "Argument validation failed")
                .complete(invalidRes, ToolFailureReason.INVALID_ARGUMENTS)
            activityHistory.recordToolExecutionAsync(name, invalidRaw, gateDecision.target)
            return@withContext invalidRes
        }

        // Stage 6: Mandatory Permission Gate + Recovery Request Coordinator
        val missingMandatorySpec = permissionCoordinator.inspectMissingMandatoryPermission(descriptor.name, args)
        if (missingMandatorySpec != null) {
            val promptReq = permissionCoordinator.enqueuePermissionPrompt(
                toolName = descriptor.name,
                args = args,
                turnContext = turnContext,
                source = source,
                spec = missingMandatorySpec
            )
            val hindiPermMsg = permissionCoordinator.buildHindiPermissionRequiredMessage(missingMandatorySpec, wasDenied = false)
            val rawPermError = "NEEDS_PERMISSION: $hindiPermMsg"
            val shouldLaunchSpecialSettingsDirectly =
                missingMandatorySpec.key == Manifest.permission.WRITE_SETTINGS ||
                    (missingMandatorySpec.kind == PermissionRequirementKind.SPECIAL_SETTINGS &&
                        com.example.RafelForegroundService.isFloatingShowing())
            if (shouldLaunchSpecialSettingsDirectly) {
                permissionCoordinator.buildSettingsIntent(missingMandatorySpec)?.let { intent ->
                    intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                    if (PhoneControlManager.startActivitySafe(context, intent)) {
                        permissionCoordinator.markPromptConsumedByLauncher(settingsLaunched = true)
                    }
                }
            }
            val permResult = ActionResult(
                status = ActionStatus.NEEDS_PERMISSION,
                toolName = descriptor.name,
                summary = rawPermError,
                rawOutput = rawPermError,
                missingPermission = missingMandatorySpec.key,
                verificationDetail = "Blocked at permission gate (${missingMandatorySpec.key}); requestId=${promptReq.requestId}"
            )
            trace.record(ToolExecutionStage.PERMISSION_CHECK, false, "Blocked: missing ${missingMandatorySpec.key} (prompt=${promptReq.requestId})")
                .record(ToolExecutionStage.TOOL_EXECUTING, false, "Skipped until permission '${missingMandatorySpec.key}' is granted")
                .record(ToolExecutionStage.TOOL_EXECUTION_RESULT, false, rawPermError)
                .record(ToolExecutionStage.ACTION_VERIFICATION, false, "Permission prompt queued (${missingMandatorySpec.key})")
                .complete(permResult, ToolFailureReason.PERMISSION_MISSING)
            activityHistory.recordToolExecutionAsync(name, rawPermError, gateDecision.target)
            android.util.Log.i(
                "RAFEL_MESSAGE_TRACE",
                "Stage 8: Tool $name execution result returned to Gemini: $rawPermError"
            )
            cacheStructuredResult(turnContext, permResult)
            return@withContext permResult
        }

        val missingOptionalFallback = inspectMissingPermissions(descriptor.requiredPermissions)
        val permSummary = if (missingOptionalFallback.isEmpty()) {
            if (descriptor.requiredPermissions.isEmpty()) "No special permissions required"
            else "Required permissions granted (${descriptor.requiredPermissions.joinToString(",")})"
        } else {
            "Fallback permissions note: ${missingOptionalFallback.joinToString(",")} missing (safe fallback active)"
        }
        trace.record(ToolExecutionStage.PERMISSION_CHECK, true, permSummary)

        // Stage 7: Tool Execution
        trace.record(ToolExecutionStage.TOOL_EXECUTING, true, "Dispatching '${descriptor.name}'")
        var threwException = false
        var handlerMissing = false
        val initialRaw = try {
            val output = dispatchTool(descriptor.name, args, gateDecision, turnContext)
            if (output == null) {
                handlerMissing = true
                "Error: Tool $name not found."
            } else {
                output
            }
        } catch (ce: kotlinx.coroutines.CancellationException) {
            throw ce
        } catch (e: Exception) {
            threwException = true
            android.util.Log.e("RAFEL_MESSAGE_TRACE", "Stage 8 error: Error executing $name: ${e.message}", e)
            "Error executing $name: ${e.message}"
        }

        val initialParsed = ActionResult.fromRawOutput(name, initialRaw)
        trace.record(
            ToolExecutionStage.TOOL_EXECUTION_RESULT,
            initialParsed.status != ActionStatus.FAILED,
            "${initialParsed.status.name}: ${initialRaw.replace('\n', ' ').take(120)}"
        )

        val initialFailure = ToolExecutionTracker.classifyFailureReason(
            toolName = name,
            actionResult = initialParsed,
            isRegistered = true,
            invalidArguments = false,
            handlerMissing = handlerMissing,
            threwException = threwException
        )

        // Stage 9: Action Verification + Safe Self-Recovery
        val recovery = ToolSelfRecovery.attemptRecoveryIfPossible(
            context = context,
            toolName = descriptor.name,
            args = args,
            initialResult = initialParsed,
            failureReason = initialFailure,
            phoneControl = phoneControl,
            appLauncher = appLauncher
        )
        if (recovery.attempted) {
            trace.markRecovery(attempted = true, succeeded = recovery.recovered, note = recovery.recoveryNote)
        }

        val resolvedResult = recovery.result
        val pendingId = if (resolvedResult.status == ActionStatus.NEEDS_CONFIRMATION) {
            PhoneControlManager.pendingActionFlow.value?.id
        } else null
        val balDetail = if (PhoneControlManager.lastLaunchBalRestricted) {
            "BAL_RESTRICTED: Enable Rafel Accessibility Service for background launches"
        } else null

        val finalResult = resolvedResult.copy(
            confirmationId = pendingId,
            verificationDetail = balDetail ?: resolvedResult.verificationDetail ?: recovery.recoveryNote
        )

        val finalFailureReason = ToolExecutionTracker.classifyFailureReason(
            toolName = name,
            actionResult = finalResult,
            isRegistered = true,
            handlerMissing = handlerMissing,
            threwException = threwException
        )

        val verifiedPassed = finalResult.status == ActionStatus.SUCCESS ||
            finalResult.status == ActionStatus.PARTIAL_SUCCESS ||
            finalResult.status == ActionStatus.NEEDS_CONFIRMATION
        val verificationSummary = buildString {
            append(if (verifiedPassed) "Verified (${finalResult.status.name})" else "Not verified (${finalFailureReason?.label ?: finalResult.status.name})")
            finalResult.verificationDetail?.let { append(" — $it") }
        }
        trace.record(ToolExecutionStage.ACTION_VERIFICATION, verifiedPassed, verificationSummary)

        if (finalResult.status == ActionStatus.NEEDS_PERMISSION) {
            permissionCoordinator.enqueueFromActionResult(
                toolName = descriptor.name,
                args = args,
                turnContext = turnContext,
                source = source,
                result = finalResult
            )
        }

        // Stage 10: Final Response & Diagnostics
        trace.complete(finalResult, finalFailureReason)
        activityHistory.recordToolExecutionAsync(
            toolName = name,
            rawResult = finalResult.rawOutput,
            targetHint = gateDecision.target ?: args.keys.firstOrNull()
        )
        android.util.Log.i(
            "RAFEL_MESSAGE_TRACE",
            "Stage 8: Tool $name execution result returned to Gemini: ${finalResult.rawOutput}"
        )
        cacheStructuredResult(turnContext, finalResult)

        return@withContext finalResult
    }

    open suspend fun execute(
        name: String,
        args: JsonObject,
        turnContext: UserTurnContext?
    ): String = executeStructured(name, args, turnContext).rawOutput

    suspend fun execute(
        name: String,
        args: JsonObject,
        userTranscript: String?
    ): String = execute(
        name,
        args,
        if (userTranscript != null) UserTurnContext("turn_compat", userTranscript, "call_compat") else null
    )

    private fun inspectMissingPermissions(requiredPermissions: List<String>): List<String> {
        if (requiredPermissions.isEmpty()) return emptyList()
        val missing = mutableListOf<String>()
        for (perm in requiredPermissions) {
            val granted = when (perm) {
                "ACCESSIBILITY_SERVICE" -> permissionChecker.isAccessibilityEnabled()
                "NOTIFICATION_LISTENER" -> permissionChecker.isNotificationAccessGranted()
                Manifest.permission.WRITE_SETTINGS ->
                    Build.VERSION.SDK_INT < Build.VERSION_CODES.M || android.provider.Settings.System.canWrite(context)
                Manifest.permission.READ_CONTACTS -> permissionChecker.hasContactsPermission()
                Manifest.permission.CALL_PHONE -> permissionChecker.hasCallPhonePermission()
                Manifest.permission.SEND_SMS -> permissionChecker.hasSmsPermission()
                Manifest.permission.CAMERA -> permissionChecker.hasCameraPermission()
                Manifest.permission.ACCESS_FINE_LOCATION -> permissionChecker.hasLocationPermission()
                Manifest.permission.READ_PHONE_STATE -> permissionChecker.hasPhoneStatePermission()
                Manifest.permission.READ_CALL_LOG -> permissionChecker.hasCallLogPermission()
                else -> PermissionHelper.isPermissionGranted(context, perm)
            }
            if (!granted) missing.add(perm)
        }
        return missing
    }

    private suspend fun dispatchTool(
        canonicalName: String,
        args: JsonObject,
        gateDecision: ToolDecisionResult,
        turnContext: UserTurnContext?
    ): String? {
        return when (canonicalName) {
        "openApp" -> {
            val requestedPkg = args.safeString("packageName")
            val requestedApp = args.safeString("appName")
            val fallbackTarget = gateDecision.target?.trim()?.takeIf { it.isNotBlank() && it != "model_target" }

            val primaryTarget = requestedApp ?: requestedPkg ?: fallbackTarget
                ?: return "Error: Missing app name"
            if (BuildConfig.DEBUG) {
                android.util.Log.i(
                    "RAFEL_MESSAGE_TRACE",
                    "Stage 3 parsed: primaryTarget=$primaryTarget (appName=$requestedApp, packageName=$requestedPkg)"
                )
            }
            var launchResult = appLauncher.launchApp(primaryTarget)
            if (launchResult !is AppLaunchResult.Success && requestedPkg != null && !requestedPkg.equals(primaryTarget, ignoreCase = true)) {
                val pkgResult = appLauncher.launchApp(requestedPkg)
                if (pkgResult is AppLaunchResult.Success) {
                    launchResult = pkgResult
                }
            }
            if (launchResult !is AppLaunchResult.Success && fallbackTarget != null &&
                !fallbackTarget.equals(primaryTarget, ignoreCase = true) &&
                !fallbackTarget.equals(requestedPkg, ignoreCase = true)
            ) {
                val fallbackResult = appLauncher.launchApp(fallbackTarget)
                if (fallbackResult is AppLaunchResult.Success) {
                    launchResult = fallbackResult
                }
            }
            launchResult.toAiResponse()
        }
        "searchContacts" -> {
            val query = args.safeString("query", "contactName", "name")
                ?: return "Error: Missing contact search query"
            phoneControl.searchContactDetails(query)
        }
        "searchAndCallContact" -> {
            val contactName = args.safeString("contactName", "recipient", "name", "query", "phoneNumber", "number")
                ?: return "Error: Missing contactName"
            val useDialer = args.safeBoolean("useDialer") ?: false
            val simSlot = args.safeInt("simSlot")
            val confirmed = args.safeBoolean("confirmed") ?: false
            android.util.Log.i("RAFEL_CALL_TRACE", "Stage 1 & 2: Tool searchAndCallContact invoked with contactName length=${contactName.length}, useDialer=$useDialer")
            phoneControl.requestCallContact(contactName, useDialer, simSlot, confirmed)
        }
        "sendSms" -> {
            val contactName = args.safeString("contactName", "recipient")
                ?: return "Error: Missing contactName"
            val message = args.safeString("message") ?: ""
            val confirmed = args.safeBoolean("confirmed") ?: false
            android.util.Log.i("RAFEL_MESSAGE_TRACE", "Stage 3 parsed sms: contactName length=${contactName.length}, messageLen=${message.length}")
            phoneControl.requestSendSms(contactName, message, confirmed)
        }
        "sendWhatsAppMessage" -> {
            val contactName = args.safeString("contactName", "recipient")
                ?: return "Error: Missing contactName"
            val message = args.safeString("message") ?: ""
            val sendNow = args.safeBoolean("sendNow") ?: false
            val confirmed = args.safeBoolean("confirmed") ?: false
            android.util.Log.i("RAFEL_MESSAGE_TRACE", "Stage 3 parsed WhatsApp: contactName length=${contactName.length}, messageLen=${message.length}, sendNow=$sendNow, confirmed=$confirmed")
            phoneControl.openWhatsAppChat(contactName, message, sendNow, confirmed)
        }
        "composeMessage" -> {
            val platform = args.safeString("platform") ?: "WhatsApp"
            val recipient = args.safeString("recipient", "contactName", "recipientName")
                ?: return "Error: Missing recipient"
            val message = args.safeString("message") ?: ""
            android.util.Log.i("RAFEL_MESSAGE_TRACE", "Stage 3 parsed composeMessage: platform=$platform, recipient length=${recipient.length}, messageLen=${message.length}")
            messagingHub.composeMessage(platform, recipient, message)
        }
        "readRecentMessages" -> {
            val platform = args.safeString("platform")
            val limit = args.safeInt("limit") ?: 3
            messagingHub.readRecentMessages(platform, limit)
        }
        "explainMessage" -> {
            val messageText = args.safeString("messageText", "message")
            messagingHub.explainLastMessage(messageText)
        }
        "clearMessageCache" -> messagingHub.clearMessageCache()
        "describeScreen" -> phoneControl.describeScreenContent()
        "stopScreenShare" -> {
            ScreenCaptureManager.getInstance(context).stopProjection()
            "SUCCESS: Screen sharing stopped."
        }
        "confirmPendingAction" -> phoneControl.confirmPendingAction()
        "cancelPendingAction" -> {
            phoneControl.clearPendingAction()
            "SUCCESS: Pending action cancelled."
        }
        "openCamera" -> phoneControl.openCamera()
        "openGallery" -> phoneControl.openGallery()
        "getCurrentLocation" -> phoneControl.getCurrentLocation()
        "openMaps" -> {
            val destination = args.safeString("destination", "query", "place", "location")
                ?: return "Error: Missing destination"
            phoneControl.openMaps(destination)
        }
        "addCalendarEvent" -> {
            val title = args.safeString("title") ?: return "Error: Missing title"
            val description = args.safeString("description") ?: ""
            phoneControl.addCalendarEvent(title, description)
        }
        "openSettings" -> {
            val type = args.safeString("type") ?: "main"
            phoneControl.openSystemSettings(type)
        }
        "adjustVolume" -> {
            val direction = args.safeString("direction")
                ?: return "Error: Missing direction (up/down/mute/unmute/max)"
            phoneControl.adjustVolume(direction)
        }
        "setVolumePercent" -> {
            val percent = args.safeInt("percent", "level")
                ?: return "Error: Missing volume percent (0-100)"
            phoneControl.setVolumePercent(percent)
        }
        "getSimCardInfo" -> phoneControl.getSimCardInfo()
        "setBrightness" -> {
            val level = args.safeInt("level", "percent")
                ?: return "Error: Missing brightness level (0-100)"
            phoneControl.setBrightness(level)
        }
        "sendGmail" -> {
            val recipientEmail = args.safeString("recipientEmail", "recipient", "contactName")
                ?: return "Error: Missing recipientEmail"
            val subject = args.safeString("subject") ?: "Message from Rafel"
            val body = args.safeString("body", "message") ?: ""
            phoneControl.sendGmail(recipientEmail, subject, body)
        }
        "playMedia" -> {
            val query = args.safeString("query") ?: return "Error: Missing query"
            phoneControl.playMedia(query)
        }
        "performAccessibilityAction" -> {
            val actionType = args.safeString("actionType") ?: return "Error: Missing actionType"
            val targetText = args.safeString("targetText", "text")
            val elementNumber = args.safeInt("elementNumber", "number", "index")
            phoneControl.performAccessibilityAction(actionType, targetText, elementNumber)
        }
        "clickTextOnScreen" -> {
            val text = args.safeString("text") ?: return "Error: Missing text"
            phoneControl.performAccessibilityAction("click", text)
        }
        "openNotificationPanel" -> phoneControl.performAccessibilityAction("notifications")
        "openQuickSettings" -> phoneControl.performAccessibilityAction("quick_settings")
        "searchYouTube" -> {
            val query = args.safeString("query") ?: return "Error: Missing query"
            phoneControl.searchYouTube(query)
        }
        "toggleTorch" -> {
            val state = args.safeString("state", "mode") ?: "toggle"
            phoneControl.controlFlashlight(state)
        }
        "setAlarm" -> {
            val hour = args.safeInt("hour")
                ?: return "ERROR: Alarm ka samay clear nahi hai. Kripya sahi ghanta (0-23) aur minute batayein."
            val minute = args.safeInt("minute") ?: 0
            if (hour !in 0..23 || minute !in 0..59) {
                return "ERROR: Invalid alarm time ($hour:$minute). Hour 0-23 aur minute 0-59 ke beech hona chahiye."
            }
            val label = args.safeString("label")
            val days = args.safeIntList("days")
            phoneControl.setAlarm(hour, minute, label, days)
        }
        "setTimer" -> {
            val seconds = args.safeInt("seconds")
                ?: return "Error: Missing timer duration in seconds"
            val label = args.safeString("label")
            phoneControl.setTimer(seconds, label)
        }
        "toggleDeviceSetting" -> {
            val setting = args.safeString("setting") ?: return "Error: Missing setting name"
            val state = args.safeString("state") ?: "on"
            phoneControl.toggleDeviceSetting(setting, state)
        }
        "controlMedia" -> {
            val action = args.safeString("action") ?: return "Error: Missing media control action"
            phoneControl.controlMedia(action)
        }
        "getDeviceStatus" -> {
            val type = args.safeString("type") ?: "all"
            phoneControl.getDeviceStatus(type)
        }
        "saveNote" -> {
            val content = args.safeString("content") ?: return "Error: Missing note content"
            reminderScheduler.saveNote(content)
        }
        "getNotes" -> {
            val query = args.safeString("query")
            reminderScheduler.getNotes(query)
        }
        "setReminder" -> {
            val title = args.safeString("title") ?: return "Error: Missing reminder title"
            val triggerAtMillis = args.safeLong("triggerAtMillis")
            val delayMinutes = args.safeInt("delayMinutes")
            val timeText = args.safeString("time", "timeText", "when")
            reminderScheduler.scheduleReminder(title, triggerAtMillis, delayMinutes, timeText)
        }
        "readScreenText" -> phoneControl.readScreenText()
        "accessibilityGesture" -> {
            val action = args.safeString("action")
                ?: return "Error: Missing accessibility gesture action"
            if (action.equals("tap_send", ignoreCase = true)) {
                val confirmed = args.safeBoolean("confirmed") ?: false
                RafelAccessibilityService.tapSendButtonIfConfirmed(confirmed)
            } else {
                phoneControl.accessibilityGesture(action)
            }
        }
        "getRecentCalls" -> {
            val filter = args.safeString("filter") ?: "all"
            val limit = args.safeInt("limit") ?: 5
            phoneControl.getRecentCalls(filter, limit)
        }
        "startCameraVision" -> {
            val mode = args.safeString("mode")?.lowercase()?.trim().orEmpty()
            val camMgr = CameraVisionManager.getInstance(context)
            if (mode == "qr" || mode == "barcode") camMgr.scanQrBarcode() else camMgr.startCameraVision()
        }
        "stopCameraVision" -> CameraVisionManager.getInstance(context).stopCameraVision()
        "captureCameraSnapshot" -> executeVerifiedCameraSnapshot(
            question = args.safeString("question") ?: turnContext?.transcript
        )
        "announceIncomingCall" -> IncomingCallManager.getInstance(context).announceIncomingCall()
        "handleIncomingCallAction" -> {
            val action = args.safeString("action") ?: "silence"
            val replyMessage = args.safeString("replyMessage")
            val channel = args.safeString("channel")
            IncomingCallManager.getInstance(context).handleIncomingCallAction(
                action = action,
                replyMessage = replyMessage,
                channel = channel,
                phoneControlManager = phoneControl
            )
        }
        "setDrivingMode" -> {
            val enabled = args.safeBoolean("enabled") ?: true
            phoneControl.setDrivingMode(enabled)
        }
        "runRoutine" -> {
            val routineName = args.safeString("routineName")
                ?: return "Error: Missing routineName"
            val destination = args.safeString("destination")
            routineEngine.runRoutine(routineName, destination)
        }
        "getDailyBriefing" -> phoneControl.getDailyBriefing()
        "deepLinkAction" -> {
            val app = args.safeString("app") ?: return "Error: Missing app"
            val action = args.safeString("action") ?: "search"
            val query = args.safeString("query") ?: return "Error: Missing query"
            appLauncher.deepLinkAction(app, action, query)
        }
        "readClipboard" -> phoneControl.readClipboard()
        "writeClipboard" -> {
            val text = args.safeString("text") ?: return "Error: Missing text"
            phoneControl.writeClipboard(text)
        }
        "logExpense" -> {
            val rawText = args.safeString("rawText")
            val amount = args.safeDouble("amount")
            val category = args.safeString("category")
            val note = args.safeString("note") ?: ""
            if (amount != null && amount > 0.0 && !category.isNullOrBlank()) {
                expenseTracker.logExpense(amount, category, note)
            } else if (!rawText.isNullOrBlank()) {
                expenseTracker.logCompoundExpenses(rawText)
            } else if (!turnContext?.transcript.isNullOrBlank()) {
                expenseTracker.logCompoundExpenses(turnContext!!.transcript!!)
            } else {
                "Error: Missing expense amount and category."
            }
        }
        "getExpenseSummary" -> {
            val period = args.safeString("period") ?: "month"
            expenseTracker.getExpenseSummary(period)
        }
        "saveUserRule" -> {
            val ruleText = args.safeString("ruleText")
                ?: turnContext?.transcript
                ?: return "Error: Missing rule text."
            val category = args.safeString("category") ?: "general"
            userRuleManager.saveUserRuleTool(ruleText, category)
        }
        "listUserRules" -> userRuleManager.listUserRulesTool()
        "deleteUserRule" -> {
            val queryOrId = args.safeString("queryOrId", "id")
                ?: return "Error: Missing rule id or text."
            userRuleManager.deleteUserRuleTool(queryOrId)
        }
        "runMacro" -> {
            val macroName = args.safeString("macroName")
                ?: return "Error: Missing macroName"
            macroEngine.runMacroByName(macroName).message
        }
        "scanQrBarcode" -> CameraVisionManager.getInstance(context).scanQrBarcode()
        "flipCamera" -> CameraVisionManager.getInstance(context).flipCamera()
        "playMusicVibe" -> {
            val vibeName = args.safeString("vibe") ?: "chill"
            musicVibesManager.playVibe(vibeName)
        }
        "showWhiteboard" -> {
            val topic = args.safeString("topic") ?: "Study Board"
            val summary = args.safeString("summary") ?: ""
            val stepsArr = args.safeStringList("steps").mapIndexed { idx, str ->
                WhiteboardStep(stepNumber = idx + 1, heading = "Step ${idx + 1}", detail = str)
            }
            WhiteboardManager.setStructuredContent(
                WhiteboardContent(
                    title = topic,
                    topic = "Visual Study Sheet",
                    steps = stepsArr.ifEmpty {
                        listOf(
                            WhiteboardStep(
                                stepNumber = 1,
                                heading = "Concept Overview",
                                detail = summary.ifBlank { "Whiteboard opened for $topic" }
                            )
                        )
                    },
                    summaryFormula = summary
                )
            )
            "SUCCESS: Study Whiteboard '$topic' ke saath ready hai. Home screen ya Chat se Whiteboard open karke visual diagram aur notes dekh sakte hain."
        }
        "scheduleDailyTask" -> {
            val title = args.safeString("title")
                ?: turnContext?.transcript
                ?: "Daily Task"
            val hour = args.safeInt("hour") ?: 8
            val minute = args.safeInt("minute") ?: 0
            if (hour !in 0..23 || minute !in 0..59) {
                return "ERROR: Invalid daily task time ($hour:$minute). Hour 0-23 aur minute 0-59 ke beech hona chahiye."
            }
            val actionType = args.safeString("actionType") ?: "briefing"
            val payload = args.safeString("actionPayload") ?: ""
            val saved = reminderScheduler.scheduleRecurringTask(
                title = title,
                hour = hour,
                minute = minute,
                actionType = actionType,
                actionPayload = payload,
                isDaily = true
            )
            if (saved != null) {
                "SUCCESS: Daily task '${saved.title}' scheduled for %02d:%02d.".format(saved.hour, saved.minute)
            } else {
                "ERROR: Could not schedule daily task."
            }
        }
        "openInBrowser" -> {
            val url = args.safeString("url") ?: return "Error: Missing URL"
            val launched = com.example.ui.browser.BrowserActivity.launch(context, url)
            if (launched) {
                "SUCCESS: '$url' Rafel Mini Browser mein open kar diya gaya hai."
            } else {
                "ERROR: Invalid ya unsupported URL scheme. Sirf http/https links supported hain."
            }
        }
        "configureAutoReply" -> {
            val mode = args.safeString("mode") ?: "custom"
            val customMsg = args.safeString("customMessage")
            val skipGroups = args.safeBoolean("skipGroups")
            messagingHub.configureAutoReply(mode, customMsg, skipGroups)
        }
        "summarizeGroupMessages" -> {
            val groupName = args.safeString("groupName")
            messagingHub.summarizeGroupMessages(groupName)
        }
        "triggerSos" -> {
            val customNote = args.safeString("customNote")
            com.example.security.SosManager.triggerSos(context, customNote)
        }
        "connectAppViaComposio" -> {
            val appName = args.safeString("appName")
                ?: gateDecision.target
                ?: "all"
            composioManager.connectApp(appName)
        }
        "listConnectedComposioApps" -> composioManager.getStatusSummary()
        "executeComposioAction" -> {
            val appName = args.safeString("appName")
                ?: return "Error: Missing appName for Composio action."
            val toolSlug = args.safeString("toolSlug").orEmpty()
            val argumentsJson = args.safeString("argumentsJson")
            composioManager.executeAction(appName, toolSlug, argumentsJson)
        }
        "saveMemory" -> {
            val fact = args.safeString("fact", "value")
                ?: turnContext?.transcript
                ?: return "ERROR: Yaad rakhne ke liye kya save karna hai, woh batayein."
            val key = args.safeString("key")
            val category = args.safeString("category") ?: "user_fact"
            memoryManager.saveExplicitMemory(fact = fact, keyHint = key, category = category)
        }
        "recallMemory" -> {
            val query = args.safeString("query")
                ?: turnContext?.transcript
                ?: ""
            val timePeriod = args.safeString("timePeriod")
            memoryManager.recallMemoryAndHistory(query = query, timePeriodHint = timePeriod)
        }
        else -> null
        }
    }

    private suspend fun executeVerifiedCameraSnapshot(question: String?): String {
        val cameraMgr = CameraVisionManager.getInstance(context)
        if (!cameraMgr.hasCameraPermission()) {
            return "PERMISSION_DENIED: CAMERA permission is required for Camera Vision."
        }
        val existingFrame = cameraMgr.latestFrameBase64Flow.value
        val frameBase64 = if (!existingFrame.isNullOrBlank() &&
            cameraMgr.isVisionActiveFlow.value &&
            System.currentTimeMillis() - cameraMgr.lastFrameTimestampFlow.value <= 4000L
        ) {
            existingFrame
        } else {
            val capturedDeferred = kotlinx.coroutines.CompletableDeferred<String?>()
            val status = cameraMgr.captureSnapshot { captured ->
                capturedDeferred.complete(captured)
            }
            if (status.startsWith("PERMISSION_REQUIRED")) {
                return "PERMISSION_DENIED: CAMERA permission is required for Camera Vision."
            }
            kotlinx.coroutines.withTimeoutOrNull(3500L) {
                capturedDeferred.await()
            } ?: cameraMgr.latestFrameBase64Flow.value
        }

        if (frameBase64.isNullOrBlank()) {
            return "ERROR: Camera frame capture returned blank. Kripya Camera Vision on karke dobara poochho."
        }

        val liveMgr = com.example.RafelForegroundService.activeService?.liveSessionManager
        if (liveMgr != null && liveMgr.isConnected()) {
            liveMgr.sendImageFrame(frameBase64)
        }

        val prompt = question?.trim().orEmpty()
        if (prompt.isBlank()) {
            return "SUCCESS: Camera snapshot captured (${frameBase64.length} base64 chars)."
        }

        val aiManager = com.example.ai.router.AIModelManager.getInstance(context)
        val effectiveKey = aiManager.resolveEffectiveApiKey()
        val proxyOperational = com.example.ai.security.GeminiSecureGateway.isBackendProxyOperational()
        if ((effectiveKey.isBlank() && !proxyOperational) ||
            !aiManager.healthMonitor.isOnline.value ||
            !aiManager.cloudInferenceEnabled.value
        ) {
            return "PARTIAL_SUCCESS: Camera snapshot capture ho gaya hai (${frameBase64.length} chars), lekin visual analysis ke liye internet aur Gemini API key chahiye."
        }

        val visionRes = kotlinx.coroutines.withTimeoutOrNull(25000L) {
            com.example.ai.GeminiTextClient(aiModelManager = aiManager).generateMultimodalResponse(
                apiKey = effectiveKey,
                prompt = prompt,
                base64Jpeg = frameBase64,
                relevantMemorySummary = memoryManager.formatRelevantMemoryPrompt(prompt, "")
            )
        }
        val visionReply = visionRes?.getOrNull()?.trim()
        return if (!visionReply.isNullOrBlank()) {
            "SUCCESS: $visionReply"
        } else {
            "PARTIAL_SUCCESS: Camera snapshot capture ho gaya hai (${frameBase64.length} chars), lekin Gemini Vision se response nahi mil paya."
        }
    }
}
