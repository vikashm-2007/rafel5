package com.example.tools

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.ContextCompat
import com.example.capability.PermissionChecker
import com.example.tools.ToolJsonArgs.safeString
import com.example.util.PermissionHelper
import com.example.voice.RafelLogger
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.JsonObject

enum class PermissionRequirementKind {
    RUNTIME,
    SPECIAL_SETTINGS,
    MANUAL_IN_APP
}

data class ToolPermissionSpec(
    val key: String,
    val kind: PermissionRequirementKind,
    val runtimePermissions: List<String> = emptyList(),
    val settingsAction: String? = null,
    val packageUriRequired: Boolean = false,
    val displayNameHindi: String,
    val reasonHindi: String
)

data class PendingPermissionToolRequest(
    val requestId: String,
    val toolName: String,
    val args: JsonObject,
    val turnContext: UserTurnContext?,
    val source: String,
    val spec: ToolPermissionSpec,
    val settingsLaunched: Boolean = false,
    val createdAtMs: Long = System.currentTimeMillis()
)

data class PermissionPromptRequest(
    val request: PendingPermissionToolRequest
)

data class ResumedToolExecutionOutcome(
    val request: PendingPermissionToolRequest,
    val granted: Boolean,
    val result: ActionResult?,
    val userMessageHindi: String
)

/**
 * Coordinates Android runtime permissions and Special Settings permissions across all tools:
 * - Maps every tool (and its arguments) to exact runtime / Settings requirements
 * - Emits live permission / Settings prompts for the active Activity/Compose host
 * - Preserves the interrupted tool request and automatically resumes execution once granted
 * - Produces exact, honest Hindi/Hinglish explanations when permissions are missing or denied
 */
class ToolPermissionCoordinator private constructor(context: Context) {

    private val appContext = context.applicationContext
    private val permissionChecker = PermissionChecker(appContext)
    private val lock = Any()

    private val _permissionPromptFlow = MutableStateFlow<PermissionPromptRequest?>(null)
    val permissionPromptFlow: StateFlow<PermissionPromptRequest?> = _permissionPromptFlow.asStateFlow()

    private val _pendingToolRequestFlow = MutableStateFlow<PendingPermissionToolRequest?>(null)
    val pendingToolRequestFlow: StateFlow<PendingPermissionToolRequest?> = _pendingToolRequestFlow.asStateFlow()

    private val _resumedOutcomeFlow = MutableSharedFlow<ResumedToolExecutionOutcome>(extraBufferCapacity = 16)
    val resumedOutcomeFlow: SharedFlow<ResumedToolExecutionOutcome> = _resumedOutcomeFlow.asSharedFlow()

    private var activePending: PendingPermissionToolRequest? = null

    fun inspectMissingMandatoryPermission(
        toolName: String,
        args: JsonObject
    ): ToolPermissionSpec? {
        val canonical = ToolRegistry.findTool(toolName)?.name ?: toolName
        val spec: ToolPermissionSpec? = when (canonical) {
            "searchContacts" -> specForPermissionKey(Manifest.permission.READ_CONTACTS)
            "searchAndCallContact" -> {
                val target = args.safeString("contactName", "recipient", "name", "query", "phoneNumber", "number").orEmpty()
                if (looksLikeRawPhoneNumber(target)) null else specForPermissionKey(Manifest.permission.READ_CONTACTS)
            }
            "getCurrentLocation" -> specForPermissionKey(Manifest.permission.ACCESS_FINE_LOCATION)
            "getRecentCalls" -> specForPermissionKey(Manifest.permission.READ_CALL_LOG)
            "getSimCardInfo" -> specForPermissionKey(Manifest.permission.READ_PHONE_STATE)
            "setBrightness" -> specForPermissionKey(Manifest.permission.WRITE_SETTINGS)
            "toggleDeviceSetting" -> {
                val setting = args.safeString("setting")?.lowercase()?.trim().orEmpty()
                when (setting) {
                    "autorotate", "auto_rotate", "auto-rotate", "rotate", "rotation" ->
                        specForPermissionKey(Manifest.permission.WRITE_SETTINGS)
                    "dnd", "do_not_disturb", "do not disturb", "silent", "ringer" ->
                        specForPermissionKey("NOTIFICATION_POLICY_ACCESS")
                    "bluetooth", "bt" ->
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                            specForPermissionKey(Manifest.permission.BLUETOOTH_CONNECT)
                        } else null
                    else -> null
                }
            }
            "startCameraVision", "captureCameraSnapshot", "scanQrBarcode" ->
                specForPermissionKey(Manifest.permission.CAMERA)
            "readRecentMessages", "summarizeGroupMessages" ->
                specForPermissionKey("NOTIFICATION_LISTENER")
            "performAccessibilityAction" -> {
                val act = args.safeString("actionType")?.lowercase()?.trim().orEmpty()
                if (act in setOf("hide_numbers", "numbers_off", "clear_numbers")) {
                    null
                } else {
                    specForPermissionKey("ACCESSIBILITY_SERVICE")
                }
            }
            "readScreenText", "accessibilityGesture",
            "clickTextOnScreen", "openNotificationPanel", "openQuickSettings" ->
                specForPermissionKey("ACCESSIBILITY_SERVICE")
            else -> null
        }
        return if (spec != null && !isSpecGranted(spec)) spec else null
    }

    fun specForActionResult(
        toolName: String,
        args: JsonObject,
        result: ActionResult
    ): ToolPermissionSpec? {
        val raw = result.rawOutput
        val lower = raw.lowercase()
        result.missingPermission?.takeIf { it.isNotBlank() }?.let { explicit ->
            return specForPermissionKey(explicit)
        }
        return when {
            lower.startsWith("accessibility_off:") || lower.contains("accessibility service is off") ->
                specForPermissionKey("ACCESSIBILITY_SERVICE")
            lower.contains("notification access") || lower.contains("notification_listener") ->
                specForPermissionKey("NOTIFICATION_LISTENER")
            lower.contains("notification policy") || lower.contains("do not disturb permission") ->
                specForPermissionKey("NOTIFICATION_POLICY_ACCESS")
            lower.startsWith("screen_share_inactive:") ->
                specForPermissionKey("SCREEN_SHARE")
            lower.contains("write_settings") || lower.contains("modify system settings") ->
                specForPermissionKey(Manifest.permission.WRITE_SETTINGS)
            else -> inspectMissingMandatoryPermission(toolName, args)
        }
    }

    fun specForPermissionKey(key: String): ToolPermissionSpec {
        return when (key) {
            Manifest.permission.READ_CONTACTS -> ToolPermissionSpec(
                key = Manifest.permission.READ_CONTACTS,
                kind = PermissionRequirementKind.RUNTIME,
                runtimePermissions = listOf(Manifest.permission.READ_CONTACTS),
                settingsAction = Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                packageUriRequired = true,
                displayNameHindi = "Contacts permission (READ_CONTACTS)",
                reasonHindi = "contact naam aur phone number dhundhne ke liye"
            )
            Manifest.permission.CALL_PHONE -> ToolPermissionSpec(
                key = Manifest.permission.CALL_PHONE,
                kind = PermissionRequirementKind.RUNTIME,
                runtimePermissions = listOf(Manifest.permission.CALL_PHONE),
                settingsAction = Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                packageUriRequired = true,
                displayNameHindi = "Phone Call permission (CALL_PHONE)",
                reasonHindi = "seedhe phone call lagane ke liye"
            )
            Manifest.permission.SEND_SMS -> ToolPermissionSpec(
                key = Manifest.permission.SEND_SMS,
                kind = PermissionRequirementKind.RUNTIME,
                runtimePermissions = listOf(Manifest.permission.SEND_SMS),
                settingsAction = Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                packageUriRequired = true,
                displayNameHindi = "SMS permission (SEND_SMS)",
                reasonHindi = "SMS message bhejne ke liye"
            )
            Manifest.permission.CAMERA -> ToolPermissionSpec(
                key = Manifest.permission.CAMERA,
                kind = PermissionRequirementKind.RUNTIME,
                runtimePermissions = listOf(Manifest.permission.CAMERA),
                settingsAction = Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                packageUriRequired = true,
                displayNameHindi = "Camera permission (CAMERA)",
                reasonHindi = "Camera Vision, photo snapshot ya QR scan chalane ke liye"
            )
            Manifest.permission.RECORD_AUDIO -> ToolPermissionSpec(
                key = Manifest.permission.RECORD_AUDIO,
                kind = PermissionRequirementKind.RUNTIME,
                runtimePermissions = listOf(Manifest.permission.RECORD_AUDIO),
                settingsAction = Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                packageUriRequired = true,
                displayNameHindi = "Microphone permission (RECORD_AUDIO)",
                reasonHindi = "aapki aawaz sunne ke liye"
            )
            Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION -> ToolPermissionSpec(
                key = Manifest.permission.ACCESS_FINE_LOCATION,
                kind = PermissionRequirementKind.RUNTIME,
                runtimePermissions = listOf(
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION
                ),
                settingsAction = Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                packageUriRequired = true,
                displayNameHindi = "Location permission (ACCESS_FINE_LOCATION)",
                reasonHindi = "aapki current GPS location pata karne ke liye"
            )
            Manifest.permission.READ_CALL_LOG -> ToolPermissionSpec(
                key = Manifest.permission.READ_CALL_LOG,
                kind = PermissionRequirementKind.RUNTIME,
                runtimePermissions = listOf(Manifest.permission.READ_CALL_LOG),
                settingsAction = Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                packageUriRequired = true,
                displayNameHindi = "Call Log permission (READ_CALL_LOG)",
                reasonHindi = "recent aur missed calls check karne ke liye"
            )
            Manifest.permission.READ_PHONE_STATE -> ToolPermissionSpec(
                key = Manifest.permission.READ_PHONE_STATE,
                kind = PermissionRequirementKind.RUNTIME,
                runtimePermissions = listOf(Manifest.permission.READ_PHONE_STATE),
                settingsAction = Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                packageUriRequired = true,
                displayNameHindi = "Phone State permission (READ_PHONE_STATE)",
                reasonHindi = "SIM card aur network details padhne ke liye"
            )
            Manifest.permission.POST_NOTIFICATIONS -> ToolPermissionSpec(
                key = Manifest.permission.POST_NOTIFICATIONS,
                kind = PermissionRequirementKind.RUNTIME,
                runtimePermissions = listOf(Manifest.permission.POST_NOTIFICATIONS),
                settingsAction = Settings.ACTION_APP_NOTIFICATION_SETTINGS,
                packageUriRequired = false,
                displayNameHindi = "Notifications permission (POST_NOTIFICATIONS)",
                reasonHindi = "reminder alerts dikhane ke liye"
            )
            Manifest.permission.BLUETOOTH_CONNECT -> ToolPermissionSpec(
                key = Manifest.permission.BLUETOOTH_CONNECT,
                kind = PermissionRequirementKind.RUNTIME,
                runtimePermissions = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    listOf(Manifest.permission.BLUETOOTH_CONNECT)
                } else emptyList(),
                settingsAction = Settings.ACTION_BLUETOOTH_SETTINGS,
                packageUriRequired = false,
                displayNameHindi = "Nearby Devices / Bluetooth permission (BLUETOOTH_CONNECT)",
                reasonHindi = "Bluetooth connect ya toggle karne ke liye"
            )
            Manifest.permission.WRITE_SETTINGS -> ToolPermissionSpec(
                key = Manifest.permission.WRITE_SETTINGS,
                kind = PermissionRequirementKind.SPECIAL_SETTINGS,
                settingsAction = Settings.ACTION_MANAGE_WRITE_SETTINGS,
                packageUriRequired = true,
                displayNameHindi = "Modify System Settings (WRITE_SETTINGS)",
                reasonHindi = "screen brightness ya auto-rotate badalne ke liye"
            )
            "ACCESSIBILITY_SERVICE" -> ToolPermissionSpec(
                key = "ACCESSIBILITY_SERVICE",
                kind = PermissionRequirementKind.SPECIAL_SETTINGS,
                settingsAction = Settings.ACTION_ACCESSIBILITY_SETTINGS,
                packageUriRequired = false,
                displayNameHindi = "Rafel Accessibility Service",
                reasonHindi = "screen reading, auto-tap, aur screen navigation chalane ke liye"
            )
            "NOTIFICATION_LISTENER" -> ToolPermissionSpec(
                key = "NOTIFICATION_LISTENER",
                kind = PermissionRequirementKind.SPECIAL_SETTINGS,
                settingsAction = Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS,
                packageUriRequired = false,
                displayNameHindi = "Notification Access (NOTIFICATION_LISTENER)",
                reasonHindi = "naye WhatsApp/SMS notifications padhne aur summarize karne ke liye"
            )
            "NOTIFICATION_POLICY_ACCESS" -> ToolPermissionSpec(
                key = "NOTIFICATION_POLICY_ACCESS",
                kind = PermissionRequirementKind.SPECIAL_SETTINGS,
                settingsAction = Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS,
                packageUriRequired = false,
                displayNameHindi = "Do Not Disturb Access",
                reasonHindi = "Do Not Disturb ya Silent mode badalne ke liye"
            )
            "SCREEN_SHARE" -> ToolPermissionSpec(
                key = "SCREEN_SHARE",
                kind = PermissionRequirementKind.MANUAL_IN_APP,
                displayNameHindi = "Screen Share consent",
                reasonHindi = "screen par dikh raha content dekhne ke liye"
            )
            else -> ToolPermissionSpec(
                key = key,
                kind = PermissionRequirementKind.RUNTIME,
                runtimePermissions = listOf(key),
                settingsAction = Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                packageUriRequired = true,
                displayNameHindi = key,
                reasonHindi = "is action ko poora karne ke liye"
            )
        }
    }

    fun isSpecGranted(spec: ToolPermissionSpec): Boolean {
        return when (spec.key) {
            "ACCESSIBILITY_SERVICE" -> permissionChecker.isAccessibilityEnabled()
            "NOTIFICATION_LISTENER" -> permissionChecker.isNotificationAccessGranted()
            "NOTIFICATION_POLICY_ACCESS" -> {
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) true
                else {
                    val nm = appContext.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                    nm?.isNotificationPolicyAccessGranted == true
                }
            }
            "SCREEN_SHARE" -> com.example.screen.ScreenCaptureManager.getInstance(appContext).isSharingFlow.value
            Manifest.permission.WRITE_SETTINGS ->
                Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.System.canWrite(appContext)
            Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION ->
                permissionChecker.hasLocationPermission()
            Manifest.permission.READ_CONTACTS -> permissionChecker.hasContactsPermission()
            Manifest.permission.CALL_PHONE -> permissionChecker.hasCallPhonePermission()
            Manifest.permission.SEND_SMS -> permissionChecker.hasSmsPermission()
            Manifest.permission.CAMERA -> permissionChecker.hasCameraPermission()
            Manifest.permission.READ_PHONE_STATE -> permissionChecker.hasPhoneStatePermission()
            Manifest.permission.READ_CALL_LOG -> permissionChecker.hasCallLogPermission()
            Manifest.permission.POST_NOTIFICATIONS -> {
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) true
                else ContextCompat.checkSelfPermission(appContext, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
            }
            Manifest.permission.BLUETOOTH_CONNECT -> {
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) true
                else ContextCompat.checkSelfPermission(appContext, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
            }
            else -> {
                if (spec.runtimePermissions.isEmpty()) true
                else spec.runtimePermissions.any { PermissionHelper.isPermissionGranted(appContext, it) }
            }
        }
    }

    fun enqueuePermissionPrompt(
        toolName: String,
        args: JsonObject,
        turnContext: UserTurnContext?,
        source: String,
        spec: ToolPermissionSpec
    ): PendingPermissionToolRequest {
        val req = PendingPermissionToolRequest(
            requestId = "perm_${System.currentTimeMillis()}_${toolName}",
            toolName = toolName,
            args = args,
            turnContext = turnContext,
            source = source,
            spec = spec
        )
        synchronized(lock) {
            activePending = req
            _pendingToolRequestFlow.value = req
            _permissionPromptFlow.value = PermissionPromptRequest(req)
        }
        RafelLogger.logDiagnostic("ToolPermissionCoordinator queued permission request: tool=$toolName key=${spec.key} kind=${spec.kind}")
        return req
    }

    fun enqueueFromActionResult(
        toolName: String,
        args: JsonObject,
        turnContext: UserTurnContext?,
        source: String,
        result: ActionResult
    ): PendingPermissionToolRequest? {
        if (result.status != ActionStatus.NEEDS_PERMISSION) return null
        val spec = specForActionResult(toolName, args, result) ?: return null
        if (spec.kind == PermissionRequirementKind.MANUAL_IN_APP) return null
        return enqueuePermissionPrompt(toolName, args, turnContext, source, spec)
    }

    fun markPromptConsumedByLauncher(settingsLaunched: Boolean = false) {
        synchronized(lock) {
            _permissionPromptFlow.value = null
            if (settingsLaunched) {
                activePending = activePending?.copy(settingsLaunched = true)
                _pendingToolRequestFlow.value = activePending
            }
        }
    }

    fun buildSettingsIntent(spec: ToolPermissionSpec): Intent? {
        val action = spec.settingsAction ?: return null
        return Intent(action).apply {
            if (spec.packageUriRequired) {
                data = Uri.parse("package:${appContext.packageName}")
            }
            if (action == Settings.ACTION_APP_NOTIFICATION_SETTINGS) {
                putExtra(Settings.EXTRA_APP_PACKAGE, appContext.packageName)
            }
        }
    }

    fun buildHindiPermissionRequiredMessage(
        spec: ToolPermissionSpec,
        wasDenied: Boolean = false
    ): String {
        return when {
            spec.kind == PermissionRequirementKind.MANUAL_IN_APP ->
                "Screen dekhne ke liye pehle Home screen se 'Share Screen' permission ON karein."
            spec.kind == PermissionRequirementKind.SPECIAL_SETTINGS -> {
                if (wasDenied) {
                    "${spec.displayNameHindi} abhi enable nahi ki gayi hai. ${spec.reasonHindi.replaceFirstChar { it.uppercase() }} Android Settings mein ise ON karke dubara bolein."
                } else {
                    "Is kaam ke liye ${spec.displayNameHindi} zaroori hai (${spec.reasonHindi}). Settings screen kholi ja rahi hai — enable karke wapas aaiye, kaam apne aap poora ho jayega."
                }
            }
            wasDenied ->
                "${spec.displayNameHindi} deny ho gayi hai, isliye ${spec.reasonHindi} action poora nahi ho sakta. Kripya App Settings se permission allow karein."
            else ->
                "${spec.displayNameHindi} zaroori hai (${spec.reasonHindi}). Permission prompt bhej diya hai — Allow karte hi aapka action apne aap chalega."
        }
    }

    suspend fun onRuntimePermissionsResult(
        permissionsResult: Map<String, Boolean>,
        toolEngine: ToolExecutionEngine
    ): ResumedToolExecutionOutcome? {
        val pending = synchronized(lock) {
            val current = activePending ?: return null
            activePending = null
            _permissionPromptFlow.value = null
            _pendingToolRequestFlow.value = null
            current
        }
        val grantedNow = isSpecGranted(pending.spec) ||
            pending.spec.runtimePermissions.any { permissionsResult[it] == true }

        return finalizePermissionOutcome(pending, grantedNow, toolEngine)
    }

    suspend fun onHostResumed(toolEngine: ToolExecutionEngine): ResumedToolExecutionOutcome? {
        val pending = synchronized(lock) {
            val current = activePending ?: return null
            if (!current.settingsLaunched && !isSpecGranted(current.spec)) {
                return null
            }
            activePending = null
            _permissionPromptFlow.value = null
            _pendingToolRequestFlow.value = null
            current
        }
        val grantedNow = isSpecGranted(pending.spec)
        return finalizePermissionOutcome(pending, grantedNow, toolEngine)
    }

    private suspend fun finalizePermissionOutcome(
        pending: PendingPermissionToolRequest,
        grantedNow: Boolean,
        toolEngine: ToolExecutionEngine
    ): ResumedToolExecutionOutcome {
        val outcome = if (grantedNow) {
            val freshTurn = pending.turnContext?.let {
                UserTurnContext(
                    userTurnId = "${it.userTurnId}_resumed_${System.currentTimeMillis()}",
                    transcript = it.transcript,
                    toolCallId = "resumed_${it.toolCallId}_${System.currentTimeMillis()}"
                )
            }
            val result = toolEngine.executeStructured(pending.toolName, pending.args, freshTurn)
            val msg = when (result.status) {
                ActionStatus.SUCCESS, ActionStatus.PARTIAL_SUCCESS, ActionStatus.NEEDS_CONFIRMATION ->
                    "Permission mil gayi! ${result.toUserFacingMessage()}"
                ActionStatus.NEEDS_PERMISSION ->
                    result.toUserFacingMessage()
                ActionStatus.FAILED ->
                    ToolSelfRecovery.buildHonestFailureExplanation(pending.toolName, result, null)
            }
            ResumedToolExecutionOutcome(
                request = pending,
                granted = true,
                result = result,
                userMessageHindi = msg
            )
        } else {
            val deniedMsg = buildHindiPermissionRequiredMessage(pending.spec, wasDenied = true)
            ResumedToolExecutionOutcome(
                request = pending,
                granted = false,
                result = ActionResult(
                    status = ActionStatus.NEEDS_PERMISSION,
                    toolName = pending.toolName,
                    summary = "PERMISSION_DENIED: $deniedMsg",
                    rawOutput = "PERMISSION_DENIED: $deniedMsg",
                    missingPermission = pending.spec.key
                ),
                userMessageHindi = deniedMsg
            )
        }
        _resumedOutcomeFlow.tryEmit(outcome)
        return outcome
    }

    fun clearForTesting() {
        synchronized(lock) {
            activePending = null
            _permissionPromptFlow.value = null
            _pendingToolRequestFlow.value = null
        }
    }

    companion object {
        @Volatile
        private var instance: ToolPermissionCoordinator? = null

        fun getInstance(context: Context): ToolPermissionCoordinator {
            return instance ?: synchronized(this) {
                instance ?: ToolPermissionCoordinator(context.applicationContext).also { instance = it }
            }
        }

        fun looksLikeRawPhoneNumber(value: String): Boolean {
            val trimmed = value.trim()
            if (trimmed.isEmpty()) return false
            val digits = trimmed.count { it.isDigit() }
            return digits >= 5 && trimmed.all { it.isDigit() || it in setOf('+', '-', ' ', '(', ')') }
        }
    }
}
