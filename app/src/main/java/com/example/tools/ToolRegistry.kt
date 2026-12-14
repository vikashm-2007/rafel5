package com.example.tools

import android.Manifest
import com.example.tools.ToolJsonArgs.safeBoolean
import com.example.tools.ToolJsonArgs.safeDouble
import com.example.tools.ToolJsonArgs.safeInt
import com.example.tools.ToolJsonArgs.safeLong
import com.example.tools.ToolJsonArgs.safeString
import kotlinx.serialization.json.JsonObject

enum class ToolSafetyCategory {
    READ_ONLY,
    CONTROL,
    SENSITIVE_ACTION,
    EMERGENCY
}

data class ToolDescriptor(
    val name: String,
    val aliases: List<String> = emptyList(),
    val category: String,
    val description: String,
    val requiredParams: List<String> = emptyList(),
    val anyOfRequiredParams: List<List<String>> = emptyList(),
    val requiredPermissions: List<String> = emptyList(),
    val safetyCategory: ToolSafetyCategory = ToolSafetyCategory.CONTROL,
    val availableInRestChat: Boolean = true,
    val availableInLiveAudio: Boolean = true
)

data class ToolValidationResult(
    val valid: Boolean,
    val missingParams: List<String> = emptyList(),
    val detail: String = "Arguments valid"
)

/**
 * Single authoritative registry of every RAFEL action tool, its schema parameters,
 * required Android permissions, and argument validator.
 */
object ToolRegistry {

    val TOOLS: List<ToolDescriptor> = listOf(
        ToolDescriptor(
            name = "openApp",
            category = "app_launch",
            description = "Open an installed Android application",
            anyOfRequiredParams = listOf(listOf("appName", "packageName")),
            safetyCategory = ToolSafetyCategory.CONTROL
        ),
        ToolDescriptor(
            name = "searchContacts",
            category = "contacts",
            description = "Search saved phone contacts by Hindi, Hinglish, or English name or number",
            anyOfRequiredParams = listOf(listOf("query", "contactName", "name")),
            requiredPermissions = listOf(Manifest.permission.READ_CONTACTS),
            safetyCategory = ToolSafetyCategory.READ_ONLY
        ),
        ToolDescriptor(
            name = "searchAndCallContact",
            category = "phone_call",
            description = "Search for a contact and place a call with confirmation",
            anyOfRequiredParams = listOf(listOf("contactName", "recipient", "name", "query", "phoneNumber", "number")),
            requiredPermissions = listOf(Manifest.permission.READ_CONTACTS, Manifest.permission.CALL_PHONE),
            safetyCategory = ToolSafetyCategory.SENSITIVE_ACTION
        ),
        ToolDescriptor(
            name = "sendWhatsAppMessage",
            category = "messaging",
            description = "Open or send a WhatsApp message to a contact",
            anyOfRequiredParams = listOf(listOf("contactName", "recipient")),
            requiredPermissions = listOf(Manifest.permission.READ_CONTACTS),
            safetyCategory = ToolSafetyCategory.SENSITIVE_ACTION
        ),
        ToolDescriptor(
            name = "composeMessage",
            category = "messaging",
            description = "Compose or draft a message on WhatsApp, Instagram, Telegram, Messenger, Signal, or SMS",
            anyOfRequiredParams = listOf(listOf("recipient", "contactName", "recipientName")),
            safetyCategory = ToolSafetyCategory.SENSITIVE_ACTION
        ),
        ToolDescriptor(
            name = "sendSms",
            category = "messaging",
            description = "Send an SMS message to a contact or phone number",
            requiredParams = listOf("contactName"),
            requiredPermissions = listOf(Manifest.permission.SEND_SMS),
            safetyCategory = ToolSafetyCategory.SENSITIVE_ACTION
        ),
        ToolDescriptor(
            name = "readRecentMessages",
            category = "notifications",
            description = "Read recent incoming message notifications",
            requiredPermissions = listOf("NOTIFICATION_LISTENER"),
            safetyCategory = ToolSafetyCategory.READ_ONLY
        ),
        ToolDescriptor(
            name = "explainMessage",
            category = "notifications",
            description = "Explain the meaning of the latest read message",
            safetyCategory = ToolSafetyCategory.READ_ONLY
        ),
        ToolDescriptor(
            name = "clearMessageCache",
            category = "notifications",
            description = "Clear cached incoming message notifications",
            safetyCategory = ToolSafetyCategory.CONTROL
        ),
        ToolDescriptor(
            name = "sendGmail",
            category = "email",
            description = "Draft or compose an email via Gmail or email app",
            anyOfRequiredParams = listOf(listOf("recipientEmail", "recipient", "contactName")),
            safetyCategory = ToolSafetyCategory.SENSITIVE_ACTION
        ),
        ToolDescriptor(
            name = "searchYouTube",
            category = "media",
            description = "Search YouTube for a video or song query",
            requiredParams = listOf("query"),
            safetyCategory = ToolSafetyCategory.CONTROL
        ),
        ToolDescriptor(
            name = "playMedia",
            category = "media",
            description = "Play media or music by query",
            requiredParams = listOf("query"),
            safetyCategory = ToolSafetyCategory.CONTROL
        ),
        ToolDescriptor(
            name = "playMusicVibe",
            category = "media",
            description = "Play curated music vibe playlist",
            requiredParams = listOf("vibe"),
            safetyCategory = ToolSafetyCategory.CONTROL
        ),
        ToolDescriptor(
            name = "toggleTorch",
            category = "hardware",
            description = "Turn device flashlight on, off, or toggle",
            safetyCategory = ToolSafetyCategory.CONTROL
        ),
        ToolDescriptor(
            name = "adjustVolume",
            category = "audio",
            description = "Adjust media volume (up, down, mute, unmute, max)",
            requiredParams = listOf("direction"),
            safetyCategory = ToolSafetyCategory.CONTROL
        ),
        ToolDescriptor(
            name = "setVolumePercent",
            category = "audio",
            description = "Set media volume percentage (0-100)",
            anyOfRequiredParams = listOf(listOf("percent", "level")),
            safetyCategory = ToolSafetyCategory.CONTROL
        ),
        ToolDescriptor(
            name = "setBrightness",
            category = "display",
            description = "Set screen brightness (0-100)",
            anyOfRequiredParams = listOf(listOf("level", "percent")),
            requiredPermissions = listOf(Manifest.permission.WRITE_SETTINGS),
            safetyCategory = ToolSafetyCategory.CONTROL
        ),
        ToolDescriptor(
            name = "toggleDeviceSetting",
            category = "device_settings",
            description = "Toggle or open device setting: dnd, silent, bluetooth, wifi, hotspot, autorotate",
            requiredParams = listOf("setting"),
            safetyCategory = ToolSafetyCategory.CONTROL
        ),
        ToolDescriptor(
            name = "controlMedia",
            category = "media",
            description = "Control current media playback: pause, play, resume, next, previous, stop",
            requiredParams = listOf("action"),
            safetyCategory = ToolSafetyCategory.CONTROL
        ),
        ToolDescriptor(
            name = "getDeviceStatus",
            category = "device_status",
            description = "Check battery, storage, or network status",
            safetyCategory = ToolSafetyCategory.READ_ONLY
        ),
        ToolDescriptor(
            name = "getSimCardInfo",
            category = "telephony",
            description = "Check active SIM card information",
            requiredPermissions = listOf(Manifest.permission.READ_PHONE_STATE),
            safetyCategory = ToolSafetyCategory.READ_ONLY
        ),
        ToolDescriptor(
            name = "setAlarm",
            category = "clock",
            description = "Set an alarm for specific hour and minute",
            requiredParams = listOf("hour"),
            safetyCategory = ToolSafetyCategory.CONTROL
        ),
        ToolDescriptor(
            name = "setTimer",
            category = "clock",
            description = "Start a countdown timer in seconds",
            requiredParams = listOf("seconds"),
            safetyCategory = ToolSafetyCategory.CONTROL
        ),
        ToolDescriptor(
            name = "setReminder",
            category = "reminders",
            description = "Schedule a notification reminder",
            requiredParams = listOf("title"),
            safetyCategory = ToolSafetyCategory.CONTROL
        ),
        ToolDescriptor(
            name = "scheduleDailyTask",
            category = "reminders",
            description = "Schedule a daily recurring task",
            requiredParams = listOf("title"),
            safetyCategory = ToolSafetyCategory.CONTROL
        ),
        ToolDescriptor(
            name = "saveNote",
            category = "notes",
            description = "Save a text note",
            requiredParams = listOf("content"),
            safetyCategory = ToolSafetyCategory.CONTROL
        ),
        ToolDescriptor(
            name = "getNotes",
            category = "notes",
            description = "Retrieve saved notes",
            safetyCategory = ToolSafetyCategory.READ_ONLY
        ),
        ToolDescriptor(
            name = "saveMemory",
            category = "memory",
            description = "Save a persistent personal memory or fact",
            anyOfRequiredParams = listOf(listOf("fact", "value")),
            safetyCategory = ToolSafetyCategory.CONTROL
        ),
        ToolDescriptor(
            name = "recallMemory",
            category = "memory",
            description = "Recall saved personal memories or past conversation topics",
            safetyCategory = ToolSafetyCategory.READ_ONLY
        ),
        ToolDescriptor(
            name = "openCamera",
            category = "camera",
            description = "Launch the device camera app",
            safetyCategory = ToolSafetyCategory.CONTROL
        ),
        ToolDescriptor(
            name = "openGallery",
            aliases = listOf("showPhotos"),
            category = "gallery",
            description = "Open photo gallery",
            safetyCategory = ToolSafetyCategory.CONTROL
        ),
        ToolDescriptor(
            name = "openSettings",
            category = "device_settings",
            description = "Open device system settings page",
            safetyCategory = ToolSafetyCategory.CONTROL
        ),
        ToolDescriptor(
            name = "getCurrentLocation",
            aliases = listOf("whereAmI"),
            category = "location",
            description = "Get user's current GPS location and address",
            requiredPermissions = listOf(Manifest.permission.ACCESS_FINE_LOCATION),
            safetyCategory = ToolSafetyCategory.READ_ONLY
        ),
        ToolDescriptor(
            name = "openMaps",
            aliases = listOf("navigate"),
            category = "location",
            description = "Open Google Maps navigation to a destination",
            requiredParams = listOf("destination"),
            safetyCategory = ToolSafetyCategory.CONTROL
        ),
        ToolDescriptor(
            name = "addCalendarEvent",
            category = "calendar",
            description = "Create a calendar event",
            requiredParams = listOf("title"),
            safetyCategory = ToolSafetyCategory.CONTROL
        ),
        ToolDescriptor(
            name = "openInBrowser",
            category = "browser",
            description = "Open URL or web search in Rafel Mini Browser",
            requiredParams = listOf("url"),
            safetyCategory = ToolSafetyCategory.CONTROL
        ),
        ToolDescriptor(
            name = "describeScreen",
            aliases = listOf("analyzeScreenContent"),
            category = "screen_vision",
            description = "Describe what is currently visible on the shared screen",
            safetyCategory = ToolSafetyCategory.READ_ONLY
        ),
        ToolDescriptor(
            name = "stopScreenShare",
            category = "screen_vision",
            description = "Stop live screen sharing",
            safetyCategory = ToolSafetyCategory.CONTROL
        ),
        ToolDescriptor(
            name = "readScreenText",
            category = "accessibility",
            description = "Read visible text on screen via Accessibility",
            requiredPermissions = listOf("ACCESSIBILITY_SERVICE"),
            safetyCategory = ToolSafetyCategory.READ_ONLY
        ),
        ToolDescriptor(
            name = "accessibilityGesture",
            category = "accessibility",
            description = "Perform navigation/scroll gesture via Accessibility",
            requiredParams = listOf("action"),
            requiredPermissions = listOf("ACCESSIBILITY_SERVICE"),
            safetyCategory = ToolSafetyCategory.CONTROL
        ),
        ToolDescriptor(
            name = "performAccessibilityAction",
            aliases = listOf(
                "showScreenNumbers", "hideScreenNumbers",
                "tapScreenNumber", "tapByNumber",
                "typeTextOnScreen", "typeText"
            ),
            category = "accessibility",
            description = "Perform accessibility action, Tap-by-Number indexing, or on-screen typing",
            requiredParams = listOf("actionType"),
            requiredPermissions = listOf("ACCESSIBILITY_SERVICE"),
            safetyCategory = ToolSafetyCategory.CONTROL
        ),
        ToolDescriptor(
            name = "clickTextOnScreen",
            category = "accessibility",
            description = "Tap visible text on screen",
            requiredParams = listOf("text"),
            requiredPermissions = listOf("ACCESSIBILITY_SERVICE"),
            safetyCategory = ToolSafetyCategory.CONTROL
        ),
        ToolDescriptor(
            name = "openNotificationPanel",
            category = "accessibility",
            description = "Pull down notification shade",
            requiredPermissions = listOf("ACCESSIBILITY_SERVICE"),
            safetyCategory = ToolSafetyCategory.CONTROL
        ),
        ToolDescriptor(
            name = "openQuickSettings",
            category = "accessibility",
            description = "Pull down quick settings panel",
            requiredPermissions = listOf("ACCESSIBILITY_SERVICE"),
            safetyCategory = ToolSafetyCategory.CONTROL
        ),
        ToolDescriptor(
            name = "startCameraVision",
            category = "camera_vision",
            description = "Start live camera vision streaming",
            requiredPermissions = listOf(Manifest.permission.CAMERA),
            safetyCategory = ToolSafetyCategory.CONTROL
        ),
        ToolDescriptor(
            name = "stopCameraVision",
            category = "camera_vision",
            description = "Stop live camera vision streaming",
            safetyCategory = ToolSafetyCategory.CONTROL
        ),
        ToolDescriptor(
            name = "captureCameraSnapshot",
            category = "camera_vision",
            description = "Capture single camera frame for visual analysis",
            requiredPermissions = listOf(Manifest.permission.CAMERA),
            safetyCategory = ToolSafetyCategory.READ_ONLY
        ),
        ToolDescriptor(
            name = "scanQrBarcode",
            category = "camera_vision",
            description = "Activate QR and barcode scanner",
            requiredPermissions = listOf(Manifest.permission.CAMERA),
            safetyCategory = ToolSafetyCategory.CONTROL
        ),
        ToolDescriptor(
            name = "flipCamera",
            category = "camera_vision",
            description = "Flip camera lens between front and back",
            safetyCategory = ToolSafetyCategory.CONTROL
        ),
        ToolDescriptor(
            name = "getRecentCalls",
            category = "telephony",
            description = "Read recent call log entries",
            requiredPermissions = listOf(Manifest.permission.READ_CALL_LOG),
            safetyCategory = ToolSafetyCategory.READ_ONLY
        ),
        ToolDescriptor(
            name = "announceIncomingCall",
            category = "telephony",
            description = "Announce current incoming caller",
            safetyCategory = ToolSafetyCategory.READ_ONLY
        ),
        ToolDescriptor(
            name = "handleIncomingCallAction",
            category = "telephony",
            description = "Silence, decline, or reply to incoming call",
            requiredParams = listOf("action"),
            safetyCategory = ToolSafetyCategory.SENSITIVE_ACTION
        ),
        ToolDescriptor(
            name = "setDrivingMode",
            category = "driving",
            description = "Enable or disable Driving Mode",
            requiredParams = listOf("enabled"),
            safetyCategory = ToolSafetyCategory.CONTROL
        ),
        ToolDescriptor(
            name = "runRoutine",
            category = "routines",
            description = "Execute a multi-step assistant routine",
            requiredParams = listOf("routineName"),
            safetyCategory = ToolSafetyCategory.CONTROL
        ),
        ToolDescriptor(
            name = "getDailyBriefing",
            category = "briefing",
            description = "Get morning daily briefing",
            safetyCategory = ToolSafetyCategory.READ_ONLY
        ),
        ToolDescriptor(
            name = "deepLinkAction",
            category = "app_launch",
            description = "Open search or action inside Amazon, Flipkart, Spotify, or Maps",
            requiredParams = listOf("app", "query"),
            safetyCategory = ToolSafetyCategory.CONTROL
        ),
        ToolDescriptor(
            name = "readClipboard",
            category = "clipboard",
            description = "Read text stored in clipboard",
            safetyCategory = ToolSafetyCategory.READ_ONLY
        ),
        ToolDescriptor(
            name = "writeClipboard",
            category = "clipboard",
            description = "Write text to device clipboard",
            requiredParams = listOf("text"),
            safetyCategory = ToolSafetyCategory.CONTROL
        ),
        ToolDescriptor(
            name = "logExpense",
            category = "expenses",
            description = "Log an expense entry",
            safetyCategory = ToolSafetyCategory.CONTROL
        ),
        ToolDescriptor(
            name = "getExpenseSummary",
            category = "expenses",
            description = "Get expense summary breakdown",
            safetyCategory = ToolSafetyCategory.READ_ONLY
        ),
        ToolDescriptor(
            name = "saveUserRule",
            category = "preferences",
            description = "Save persistent assistant behavioral rule",
            safetyCategory = ToolSafetyCategory.CONTROL
        ),
        ToolDescriptor(
            name = "listUserRules",
            category = "preferences",
            description = "List custom user behavioral rules",
            safetyCategory = ToolSafetyCategory.READ_ONLY
        ),
        ToolDescriptor(
            name = "deleteUserRule",
            category = "preferences",
            description = "Delete a custom user rule",
            anyOfRequiredParams = listOf(listOf("queryOrId", "id")),
            safetyCategory = ToolSafetyCategory.CONTROL
        ),
        ToolDescriptor(
            name = "runMacro",
            category = "macros",
            description = "Run a multi-step UI macro playbook",
            requiredParams = listOf("macroName"),
            safetyCategory = ToolSafetyCategory.CONTROL
        ),
        ToolDescriptor(
            name = "showWhiteboard",
            category = "whiteboard",
            description = "Display visual study whiteboard",
            requiredParams = listOf("topic"),
            safetyCategory = ToolSafetyCategory.CONTROL
        ),
        ToolDescriptor(
            name = "configureAutoReply",
            category = "messaging",
            description = "Configure messaging auto-reply mode",
            requiredParams = listOf("mode"),
            safetyCategory = ToolSafetyCategory.CONTROL
        ),
        ToolDescriptor(
            name = "summarizeGroupMessages",
            category = "notifications",
            description = "Summarize unread group messages",
            safetyCategory = ToolSafetyCategory.READ_ONLY
        ),
        ToolDescriptor(
            name = "confirmPendingAction",
            category = "confirmation",
            description = "Confirm and execute pending sensitive action",
            safetyCategory = ToolSafetyCategory.SENSITIVE_ACTION
        ),
        ToolDescriptor(
            name = "cancelPendingAction",
            category = "confirmation",
            description = "Cancel pending sensitive action",
            safetyCategory = ToolSafetyCategory.CONTROL
        ),
        ToolDescriptor(
            name = "triggerSos",
            category = "emergency",
            description = "Trigger Emergency SOS alert",
            safetyCategory = ToolSafetyCategory.EMERGENCY,
            availableInRestChat = false
        ),
        ToolDescriptor(
            name = "connectAppViaComposio",
            category = "composio",
            description = "Connect app via Composio OAuth",
            safetyCategory = ToolSafetyCategory.CONTROL
        ),
        ToolDescriptor(
            name = "listConnectedComposioApps",
            category = "composio",
            description = "List connected Composio apps",
            safetyCategory = ToolSafetyCategory.READ_ONLY
        ),
        ToolDescriptor(
            name = "executeComposioAction",
            category = "composio",
            description = "Execute action on a Composio connected app",
            requiredParams = listOf("appName", "toolSlug"),
            safetyCategory = ToolSafetyCategory.CONTROL
        )
    )

    private val byNameOrAlias: Map<String, ToolDescriptor> by lazy {
        buildMap {
            for (tool in TOOLS) {
                put(tool.name, tool)
                for (alias in tool.aliases) {
                    put(alias, tool)
                }
            }
        }
    }

    fun findTool(toolName: String): ToolDescriptor? = byNameOrAlias[toolName]

    fun isRegistered(toolName: String): Boolean = byNameOrAlias.containsKey(toolName)

    fun allRegisteredNames(): Set<String> = byNameOrAlias.keys

    fun validateArguments(
        toolName: String,
        args: JsonObject,
        turnContext: UserTurnContext? = null
    ): ToolValidationResult {
        val descriptor = findTool(toolName)
            ?: return ToolValidationResult(valid = false, detail = "Tool '$toolName' is not registered.")

        val missing = mutableListOf<String>()

        for (param in descriptor.requiredParams) {
            val present = when (param) {
                "hour", "seconds" -> args.safeInt(param) != null
                "level", "percent" -> args.safeInt(param) != null
                "enabled" -> args.safeBoolean(param) != null
                "title" -> args.safeString(param) != null || (toolName == "scheduleDailyTask" && !turnContext?.transcript.isNullOrBlank())
                else -> args.safeString(param) != null
            }
            if (!present) missing.add(param)
        }

        for (group in descriptor.anyOfRequiredParams) {
            val anyPresent = group.any { key ->
                args.safeString(key) != null || args.safeInt(key) != null
            }
            val transcriptFallbackOk = descriptor.name == "saveMemory" && !turnContext?.transcript.isNullOrBlank()
            if (!anyPresent && !transcriptFallbackOk) {
                missing.add(group.first())
            }
        }

        // Domain range validation
        when (descriptor.name) {
            "openMaps" -> {
                if (args.safeString("destination", "query", "place", "location") != null) {
                    missing.remove("destination")
                }
            }
            "setAlarm" -> {
                val hour = args.safeInt("hour")
                val minute = args.safeInt("minute") ?: 0
                if (hour != null && (hour !in 0..23 || minute !in 0..59)) {
                    return ToolValidationResult(false, detail = "Invalid alarm time ($hour:$minute): hour must be 0..23 and minute 0..59.")
                }
            }
            "setTimer" -> {
                val sec = args.safeInt("seconds")
                if (sec != null && sec <= 0) {
                    return ToolValidationResult(false, detail = "Invalid timer duration ($sec seconds): must be positive.")
                }
            }
            "scheduleDailyTask" -> {
                val hour = args.safeInt("hour")
                val minute = args.safeInt("minute") ?: 0
                if (hour != null && (hour !in 0..23 || minute !in 0..59)) {
                    return ToolValidationResult(false, detail = "Invalid daily task time ($hour:$minute): hour must be 0..23 and minute 0..59.")
                }
            }
            "toggleTorch" -> {
                val state = args.safeString("state", "mode")?.lowercase()?.trim()
                val validStates = setOf("on", "enable", "enabled", "start", "chalu", "true", "off", "disable", "disabled", "stop", "band", "false", "toggle")
                if (state != null && state !in validStates) {
                    return ToolValidationResult(false, detail = "Invalid torch state '$state'. Use on, off, or toggle.")
                }
            }
            "adjustVolume" -> {
                val dir = args.safeString("direction")?.lowercase()?.trim()
                val validDirs = setOf("up", "raise", "increase", "down", "lower", "decrease", "mute", "unmute", "max")
                if (dir != null && dir !in validDirs) {
                    return ToolValidationResult(false, detail = "Invalid volume direction '$dir'. Use up, down, mute, unmute, or max.")
                }
            }
            "controlMedia" -> {
                val act = args.safeString("action")?.lowercase()?.trim()
                val validActions = setOf("pause", "play", "resume", "play_pause", "toggle", "next", "skip", "forward", "previous", "prev", "back", "stop")
                if (act != null && act !in validActions) {
                    return ToolValidationResult(false, detail = "Invalid media action '$act'. Use pause, play, resume, next, previous, or stop.")
                }
            }
            "handleIncomingCallAction" -> {
                val act = args.safeString("action")?.lowercase()?.trim()
                if (act != null && act !in setOf("silence", "decline", "reply")) {
                    return ToolValidationResult(false, detail = "Invalid incoming call action '$act'. Use silence, decline, or reply.")
                }
            }
            "setVolumePercent" -> {
                val pct = args.safeInt("percent", "level")
                if (pct != null && pct !in 0..100) {
                    return ToolValidationResult(false, detail = "Volume percent ($pct) must be between 0 and 100.")
                }
            }
            "setBrightness" -> {
                val lvl = args.safeInt("level", "percent")
                if (lvl != null && lvl !in 0..100) {
                    return ToolValidationResult(false, detail = "Brightness level ($lvl) must be between 0 and 100.")
                }
            }
            "logExpense" -> {
                val amount = args.safeDouble("amount")
                val rawText = args.safeString("rawText")
                val hasTranscript = !turnContext?.transcript.isNullOrBlank()
                if ((amount == null || amount <= 0.0) && rawText == null && !hasTranscript) {
                    return ToolValidationResult(false, listOf("amount"), "Missing positive expense amount or description.")
                }
            }
            "performAccessibilityAction" -> {
                val act = args.safeString("actionType")?.lowercase()?.trim()
                val validActions = setOf(
                    "click", "show_numbers", "numbers_on", "index_screen",
                    "hide_numbers", "numbers_off", "clear_numbers",
                    "tap_number", "click_number", "type_text", "input_text",
                    "back", "home", "recents", "notifications", "quick_settings",
                    "scroll_up", "scroll_down", "scroll_left", "scroll_right", "swipe_left", "swipe_right"
                )
                if (act != null && act !in validActions) {
                    return ToolValidationResult(
                        false,
                        detail = "Invalid accessibility actionType '$act'."
                    )
                }
                if (act in setOf("tap_number", "click_number")) {
                    val num = args.safeInt("elementNumber", "number", "index")
                        ?: args.safeString("targetText", "text")?.toIntOrNull()
                    if (num == null || num <= 0) {
                        return ToolValidationResult(
                            false,
                            listOf("elementNumber"),
                            "Missing positive elementNumber for tap_number."
                        )
                    }
                }
                if (act in setOf("type_text", "input_text") &&
                    args.safeString("targetText", "text").isNullOrBlank()
                ) {
                    return ToolValidationResult(
                        false,
                        listOf("targetText"),
                        "Missing non-blank text to type on screen."
                    )
                }
            }
            "setReminder" -> {
                val hasTime = args.safeLong("triggerAtMillis") != null ||
                    args.safeInt("delayMinutes") != null ||
                    args.safeString("time", "timeText", "when") != null
                if (!hasTime && args.safeString("title") == null) {
                    missing.add("title")
                }
            }
        }

        return if (missing.isEmpty()) {
            ToolValidationResult(valid = true, detail = "Validated ${descriptor.name} arguments")
        } else {
            ToolValidationResult(
                valid = false,
                missingParams = missing.distinct(),
                detail = "Missing required argument(s) for ${descriptor.name}: ${missing.distinct().joinToString(", ")}"
            )
        }
    }
}
