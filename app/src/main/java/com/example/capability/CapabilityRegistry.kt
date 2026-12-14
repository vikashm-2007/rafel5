package com.example.capability

import android.app.AlarmManager
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.Build
import android.provider.Settings
import com.example.ai.router.AIModelManager
import com.example.ai.security.GeminiSecureGateway
import com.example.composio.ComposioManager
import com.example.messaging.model.AppPlatform
import com.example.messaging.registry.MessagingCapabilityRegistry
import com.example.security.SecurityManager
import com.example.security.SosManager
import com.example.voice.VoiceConfig

/**
 * Authoritative central registry of every feature in the RAFEL codebase.
 * Each capability maps directly to real source modules and evaluates its status
 * dynamically from live permissions, API keys, network state, device packages, and settings.
 */
class CapabilityRegistry(private val context: Context) {

    private val appContext: Context = context.applicationContext ?: context
    val permissionChecker: PermissionChecker = PermissionChecker(appContext)

    val definitions: List<CapabilityDefinition> = buildDefinitions()

    fun evaluateAll(): SelfAwarenessReport {
        val aiManager = AIModelManager.getInstance(appContext)
        aiManager.healthMonitor.refreshConnectivityState()
        val isOnline = aiManager.healthMonitor.isOnline.value
        val isCloudEnabled = aiManager.cloudInferenceEnabled.value
        val hasGeminiKey = aiManager.resolveEffectiveApiKey().isNotBlank() ||
            GeminiSecureGateway.isBackendProxyOperational()
        val hasComposioKey = ComposioManager.getInstance(appContext).isConfigured()

        val evaluated = definitions
            .distinctBy { it.id }
            .map { def ->
                evaluateCapability(
                    def = def,
                    isOnline = isOnline,
                    isCloudEnabled = isCloudEnabled,
                    hasGeminiKey = hasGeminiKey,
                    hasComposioKey = hasComposioKey
                )
            }
        val summary = CapabilityStatusAggregator.aggregate(evaluated)

        return SelfAwarenessReport(
            evaluatedAtMs = System.currentTimeMillis(),
            capabilities = evaluated,
            summary = summary,
            isInternetAvailable = isOnline,
            isGeminiApiKeyConfigured = hasGeminiKey,
            isCloudInferenceEnabled = isCloudEnabled,
            isComposioKeyConfigured = hasComposioKey
        )
    }

    fun evaluateById(id: String): EvaluatedCapability? =
        evaluateAll().findById(id)

    private fun evaluateCapability(
        def: CapabilityDefinition,
        isOnline: Boolean,
        isCloudEnabled: Boolean,
        hasGeminiKey: Boolean,
        hasComposioKey: Boolean
    ): EvaluatedCapability {
        val permResults = permissionChecker.checkAll(def.requiredPermissions)
        val mandatoryMissing = permResults.filter { !it.isGranted && !it.optionalForBasicUse }
        val apiConfigured = if (!def.requiresApiKey) {
            true
        } else if (def.id == "composio_apps") {
            hasComposioKey
        } else {
            hasGeminiKey
        }

        // 1. Strict guard: unimplemented features MUST never report AVAILABLE
        if (def.implementationStatus == ImplementationStatus.NOT_IMPLEMENTED) {
            val reason = when (def.id) {
                "offline_local_llm" -> "Local on-device LLM inference engine aur model weights (.gguf/.tflite) abhi app mein integrated nahi hain."
                "cloud_account_sync" -> "Google Account / Cloud Sync abhi Phase 3 mein add hona baaki hai."
                else -> "Yeh feature abhi implement nahi hua hai."
            }
            return EvaluatedCapability(
                definition = def,
                status = CapabilityStatus.NOT_IMPLEMENTED,
                statusReason = reason,
                remediationHint = "Future update (Phase 3 / runtime support) mein available hoga.",
                permissionResults = permResults,
                missingPermissions = mandatoryMissing,
                apiKeyConfigured = apiConfigured,
                internetAvailable = isOnline,
                setupComplete = false,
                missingSetupItems = def.setupRequirements,
                settingsTarget = def.defaultSettingsTarget
            )
        }

        // 2. Check missing mandatory runtime/special permissions first
        if (mandatoryMissing.isNotEmpty()) {
            val missingNames = mandatoryMissing.joinToString(", ") { it.label }
            val extraNote = when (def.id) {
                "whatsapp" -> {
                    val waInstalled = isWhatsAppInstalled()
                    if (!waInstalled) {
                        return buildSetupRequired(
                            def = def,
                            permResults = permResults,
                            mandatoryMissing = mandatoryMissing,
                            apiConfigured = apiConfigured,
                            isOnline = isOnline,
                            missingSetup = listOf("WhatsApp app installed on device"),
                            reason = "Device par WhatsApp ya WhatsApp Business installed nahi mila.",
                            hint = "Play Store se WhatsApp install karein aur Contacts/Accessibility permissions allow karein."
                        )
                    }
                    "WhatsApp installed hai, lekin naam se contact dhoondhne ya auto-send ke liye missing permissions chahiye: $missingNames."
                }
                "screen_capture" -> "Screen Capture ke liye interactive Screen Share consent (ya screen text ke liye Accessibility) zaroori hai."
                else -> "Required permission missing: $missingNames."
            }
            val permTarget = pickSettingsTargetForMissingPermission(mandatoryMissing.first(), def.defaultSettingsTarget)
            return EvaluatedCapability(
                definition = def,
                status = CapabilityStatus.NEEDS_PERMISSION,
                statusReason = extraNote,
                remediationHint = "Allow $missingNames permission to enable ${def.name}.",
                permissionResults = permResults,
                missingPermissions = mandatoryMissing,
                apiKeyConfigured = apiConfigured,
                internetAvailable = isOnline,
                setupComplete = false,
                missingSetupItems = emptyList(),
                settingsTarget = permTarget
            )
        }

        // 3. Feature-specific setup & runtime toggle gates
        when (def.id) {
            "ai_chat", "gemini_live", "voice_fallback" -> {
                if (!isCloudEnabled) {
                    return EvaluatedCapability(
                        definition = def,
                        status = CapabilityStatus.TEMPORARILY_UNAVAILABLE,
                        statusReason = "Cloud AI inference Settings mein temporary band (disabled) hai.",
                        remediationHint = "Settings > Assistant mein Cloud AI dobara enable karein.",
                        permissionResults = permResults,
                        missingPermissions = mandatoryMissing,
                        apiKeyConfigured = apiConfigured,
                        internetAvailable = isOnline,
                        setupComplete = false,
                        missingSetupItems = listOf("Enable Cloud AI inference"),
                        settingsTarget = CapabilitySettingsTarget.ASSISTANT_SETTINGS
                    )
                }
            }
            "wake_word" -> {
                if (VoiceConfig.isBatterySaverEnabled(appContext)) {
                    return EvaluatedCapability(
                        definition = def,
                        status = CapabilityStatus.TEMPORARILY_UNAVAILABLE,
                        statusReason = "Battery Saver ON hone ki wajah se hands-free 'Hey Rafel' wake-word listening pause hai.",
                        remediationHint = "Wake-word standby ke liye System & Security mein Battery Saver band karein.",
                        permissionResults = permResults,
                        missingPermissions = mandatoryMissing,
                        apiKeyConfigured = apiConfigured,
                        internetAvailable = isOnline,
                        setupComplete = false,
                        missingSetupItems = listOf("Disable Battery Saver mode"),
                        settingsTarget = CapabilitySettingsTarget.SYSTEM_SECURITY_SETTINGS
                    )
                }
                if (!VoiceConfig.isWakeWordEnabled(appContext)) {
                    return buildSetupRequired(
                        def = def,
                        permResults = permResults,
                        mandatoryMissing = mandatoryMissing,
                        apiConfigured = apiConfigured,
                        isOnline = isOnline,
                        missingSetup = listOf("Enable Wake-Word standby"),
                        reason = "Hands-free 'Hey Rafel' wake-word detection Settings mein OFF hai.",
                        hint = "Settings > Assistant mein Wake Word ON karein."
                    )
                }
            }
            "whatsapp" -> {
                if (!isWhatsAppInstalled()) {
                    return buildSetupRequired(
                        def = def,
                        permResults = permResults,
                        mandatoryMissing = mandatoryMissing,
                        apiConfigured = apiConfigured,
                        isOnline = isOnline,
                        missingSetup = listOf("WhatsApp app installed on device"),
                        reason = "Device par WhatsApp ya WhatsApp Business installed nahi mila.",
                        hint = "WhatsApp install karein taaki Rafel WhatsApp chats open aur message send kar sake."
                    )
                }
            }
            "sos" -> {
                val contacts = SosManager.getTrustedContacts(appContext)
                if (contacts.isEmpty()) {
                    return buildSetupRequired(
                        def = def,
                        permResults = permResults,
                        mandatoryMissing = mandatoryMissing,
                        apiConfigured = apiConfigured,
                        isOnline = isOnline,
                        missingSetup = listOf("At least 1 trusted SOS contact"),
                        reason = "Emergency SOS ke liye abhi koi trusted contact add nahi hai.",
                        hint = "Settings > System & Security mein kam se kam 1 Emergency SOS contact save karein."
                    )
                }
            }
            "browser" -> {
                if (!VoiceConfig.isInAppBrowserEnabled(appContext)) {
                    return EvaluatedCapability(
                        definition = def,
                        status = CapabilityStatus.TEMPORARILY_UNAVAILABLE,
                        statusReason = "In-App Mini Browser Settings > Personal mein disabled hai.",
                        remediationHint = "Settings > Personal mein In-App Browser ON karein.",
                        permissionResults = permResults,
                        missingPermissions = mandatoryMissing,
                        apiKeyConfigured = apiConfigured,
                        internetAvailable = isOnline,
                        setupComplete = false,
                        missingSetupItems = listOf("Enable In-App Browser setting"),
                        settingsTarget = CapabilitySettingsTarget.PERSONAL_SETTINGS
                    )
                }
            }
        }

        // 4. API key requirement check
        if (def.requiresApiKey && !apiConfigured) {
            return EvaluatedCapability(
                definition = def,
                status = CapabilityStatus.NEEDS_API_KEY,
                statusReason = "${def.apiKeyName} configured nahi hai.",
                remediationHint = if (def.id == "composio_apps") {
                    "Settings > Connected Apps (Composio) mein Composio API Key save karein."
                } else {
                    "Settings > Assistant mein apni Gemini API Key add karein."
                },
                permissionResults = permResults,
                missingPermissions = mandatoryMissing,
                apiKeyConfigured = false,
                internetAvailable = isOnline,
                setupComplete = false,
                missingSetupItems = listOf(def.apiKeyName),
                settingsTarget = if (def.id == "composio_apps") {
                    CapabilitySettingsTarget.COMPOSIO_HUB
                } else {
                    CapabilitySettingsTarget.API_KEY_DIALOG
                }
            )
        }

        // 5. Internet requirement check
        if (def.requiresInternet && !isOnline) {
            return EvaluatedCapability(
                definition = def,
                status = CapabilityStatus.NEEDS_INTERNET,
                statusReason = "Active internet connection available nahi hai.",
                remediationHint = "Wi-Fi ya Mobile Data ON karein taaki ${def.name} kaam kar sake.",
                permissionResults = permResults,
                missingPermissions = mandatoryMissing,
                apiKeyConfigured = apiConfigured,
                internetAvailable = false,
                setupComplete = true,
                missingSetupItems = emptyList(),
                settingsTarget = def.defaultSettingsTarget
            )
        }

        // 6. All required gates passed -> AVAILABLE (with honest optional notes if any)
        val optionalMissing = permResults.filter { !it.isGranted && it.optionalForBasicUse }
        val statusReason = buildString {
            append("${def.name} ready hai aur kaam karne ke liye available hai.")
            when (def.id) {
                "camera_vision" -> {
                    if (!hasGeminiKey || !isOnline) {
                        append(" Camera preview aur QR scan ready hain, par AI visual photo Q&A ke liye Gemini API Key aur Internet chahiye.")
                    }
                }
                "whatsapp" -> {
                    val hasAccessibility = permissionChecker.isAccessibilityEnabled()
                    if (!hasAccessibility) {
                        append(" WhatsApp chat draft open ho sakta hai; hands-free auto-send ke liye Accessibility enable karein.")
                    }
                }
                "phone_controls" -> {
                    val hasFlashHardware = runCatching {
                        val camMgr = appContext.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
                        camMgr?.cameraIdList?.any { id ->
                            camMgr.getCameraCharacteristics(id)
                                .get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
                        } == true
                    }.getOrDefault(false)
                    if (hasFlashHardware) {
                        append(" Flashlight hardware ready hai.")
                    } else {
                        append(" Flashlight hardware detect nahi hua (volume, alarm aur system controls ready hain).")
                    }
                    val canWriteSettings = runCatching { Settings.System.canWrite(appContext) }.getOrDefault(false)
                    if (!canWriteSettings) {
                        append(" Screen brightness control ke liye Modify System Settings (WRITE_SETTINGS) permission chahiye.")
                    }
                }
                "reminders" -> {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        val canExactAlarm = runCatching {
                            val alarmMgr = appContext.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
                            alarmMgr?.canScheduleExactAlarms() != false
                        }.getOrDefault(true)
                        if (!canExactAlarm) {
                            append(" Exact-time reminders ke liye Alarms & Reminders access enable karna helpful hai.")
                        }
                    }
                }
                "memory" -> {
                    append(" On-device Room database (saved memories aur conversation history) active aur ready hai.")
                }
                "security_lock" -> {
                    if (!SecurityManager.hasPin(appContext)) {
                        append(" Touch Guard ready hai; App Lock ke liye Settings > System & Security mein PIN set karein.")
                    }
                }
            }
            if (optionalMissing.isNotEmpty() && def.id != "whatsapp") {
                append(" (Optional: ${optionalMissing.joinToString(", ") { it.label }}).")
            }
        }

        return EvaluatedCapability(
            definition = def,
            status = CapabilityStatus.AVAILABLE,
            statusReason = statusReason,
            remediationHint = "Ready to use.",
            permissionResults = permResults,
            missingPermissions = mandatoryMissing,
            apiKeyConfigured = apiConfigured,
            internetAvailable = isOnline,
            setupComplete = true,
            missingSetupItems = emptyList(),
            settingsTarget = def.defaultSettingsTarget
        )
    }

    private fun buildSetupRequired(
        def: CapabilityDefinition,
        permResults: List<PermissionCheckResult>,
        mandatoryMissing: List<PermissionCheckResult>,
        apiConfigured: Boolean,
        isOnline: Boolean,
        missingSetup: List<String>,
        reason: String,
        hint: String
    ): EvaluatedCapability {
        return EvaluatedCapability(
            definition = def,
            status = CapabilityStatus.SETUP_REQUIRED,
            statusReason = reason,
            remediationHint = hint,
            permissionResults = permResults,
            missingPermissions = mandatoryMissing,
            apiKeyConfigured = apiConfigured,
            internetAvailable = isOnline,
            setupComplete = false,
            missingSetupItems = missingSetup,
            settingsTarget = def.defaultSettingsTarget
        )
    }

    private fun pickSettingsTargetForMissingPermission(
        missing: PermissionCheckResult,
        fallback: CapabilitySettingsTarget
    ): CapabilitySettingsTarget {
        return when (missing.permissionType) {
            PermissionType.SPECIAL_OVERLAY -> CapabilitySettingsTarget.ANDROID_OVERLAY_SETTINGS
            PermissionType.SPECIAL_ACCESSIBILITY -> CapabilitySettingsTarget.ANDROID_ACCESSIBILITY_SETTINGS
            PermissionType.SPECIAL_NOTIFICATION_LISTENER -> CapabilitySettingsTarget.ANDROID_NOTIFICATION_SETTINGS
            PermissionType.SPECIAL_BATTERY_OPTIMIZATION -> CapabilitySettingsTarget.ANDROID_BATTERY_SETTINGS
            PermissionType.INTERACTIVE_MEDIA_PROJECTION -> CapabilitySettingsTarget.SCREEN_SHARE_HOME
            PermissionType.RUNTIME -> if (fallback != CapabilitySettingsTarget.NONE) {
                fallback
            } else {
                CapabilitySettingsTarget.ANDROID_APP_SETTINGS
            }
        }
    }

    private fun isWhatsAppInstalled(): Boolean {
        val waAdapter = MessagingCapabilityRegistry.getInstance().getAdapter(AppPlatform.WHATSAPP)
        val waBizAdapter = MessagingCapabilityRegistry.getInstance().getAdapter(AppPlatform.WHATSAPP_BUSINESS)
        if (waAdapter.isInstalled(appContext) || waBizAdapter.isInstalled(appContext)) return true
        return isPackageInstalled("com.whatsapp") || isPackageInstalled("com.whatsapp.w4b")
    }

    private fun isPackageInstalled(pkg: String): Boolean {
        return try {
            appContext.packageManager.getPackageInfo(pkg, 0)
            true
        } catch (_: PackageManager.NameNotFoundException) {
            false
        } catch (_: Exception) {
            false
        }
    }

    private fun buildDefinitions(): List<CapabilityDefinition> = listOf(
        CapabilityDefinition(
            id = "ai_chat",
            name = "AI Chat (Gemini REST)",
            description = "Natural Hindi, Hinglish, and English text conversations with memory and streaming replies via Gemini REST API.",
            category = CapabilityCategory.AI_VOICE,
            requiresApiKey = true,
            apiKeyName = "Gemini API Key",
            requiresInternet = true,
            sourceModules = listOf("GeminiTextClient", "RafelConversationManager", "AIModelRouter"),
            keywords = listOf("chat", "ai chat", "gemini", "text ai", "rest api", "baat", "question", "answer"),
            defaultSettingsTarget = CapabilitySettingsTarget.ASSISTANT_SETTINGS
        ),
        CapabilityDefinition(
            id = "gemini_live",
            name = "Gemini Live Voice",
            description = "Real-time bidirectional voice conversation with barge-in and tool calling via Gemini Live WebSocket.",
            category = CapabilityCategory.AI_VOICE,
            requiredPermissions = listOf(PermissionChecker.MIC),
            requiresApiKey = true,
            apiKeyName = "Gemini API Key",
            requiresInternet = true,
            sourceModules = listOf("LiveSessionManager", "RafelForegroundService", "MicrophoneManager"),
            keywords = listOf("gemini live", "live voice", "voice call", "real time voice", "live session", "barge in"),
            defaultSettingsTarget = CapabilitySettingsTarget.ASSISTANT_SETTINGS
        ),
        CapabilityDefinition(
            id = "voice_fallback",
            name = "Voice Fallback (STT -> REST -> TTS)",
            description = "Automatic speech-to-text, Gemini REST, and Android TTS fallback whenever Gemini Live WebSocket is unavailable.",
            category = CapabilityCategory.AI_VOICE,
            requiredPermissions = listOf(PermissionChecker.MIC),
            requiresApiKey = true,
            apiKeyName = "Gemini API Key",
            requiresInternet = true,
            sourceModules = listOf("VoiceFallbackOrchestrator", "OfflineSpeechManager"),
            keywords = listOf("voice fallback", "stt", "tts", "voice assistant", "awaaz", "bolna", "speak"),
            defaultSettingsTarget = CapabilitySettingsTarget.ASSISTANT_SETTINGS
        ),
        CapabilityDefinition(
            id = "microphone",
            name = "Microphone Capture",
            description = "Live audio input and voice activity detection for voice commands and live calls.",
            category = CapabilityCategory.AI_VOICE,
            requiredPermissions = listOf(PermissionChecker.MIC),
            sourceModules = listOf("MicrophoneManager", "VoiceActivityDetector"),
            keywords = listOf("mic", "microphone", "audio", "sunna", "listen", "record"),
            defaultSettingsTarget = CapabilitySettingsTarget.ANDROID_APP_SETTINGS
        ),
        CapabilityDefinition(
            id = "wake_word",
            name = "Hands-Free Wake Word ('Hey Rafel')",
            description = "Listens in standby for 'Hey Rafel' to wake up hands-free without touching the screen.",
            category = CapabilityCategory.AI_VOICE,
            requiredPermissions = listOf(PermissionChecker.MIC),
            setupRequirements = listOf("Wake-word toggle enabled in Assistant settings", "Battery Saver OFF"),
            sourceModules = listOf("WakeWordDetector", "VoiceConfig"),
            keywords = listOf("wake word", "hey rafel", "standby", "hands free"),
            defaultSettingsTarget = CapabilitySettingsTarget.ASSISTANT_SETTINGS
        ),
        CapabilityDefinition(
            id = "camera_vision",
            name = "Camera Vision & Snapshot Q&A",
            description = "Live CameraX vision preview and visual photo Q&A using Gemini multimodal reasoning.",
            category = CapabilityCategory.VISION_SCREEN,
            requiredPermissions = listOf(PermissionChecker.CAMERA),
            sourceModules = listOf("CameraVisionManager", "GeminiTextClient"),
            keywords = listOf("camera", "vision", "photo", "snapshot", "kamera", "कैमरा", "dekho"),
            defaultSettingsTarget = CapabilitySettingsTarget.ANDROID_APP_SETTINGS
        ),
        CapabilityDefinition(
            id = "qr_scanner",
            name = "QR & Barcode Scanner",
            description = "On-device ML Kit QR code and barcode scanning using the phone camera.",
            category = CapabilityCategory.VISION_SCREEN,
            requiredPermissions = listOf(PermissionChecker.CAMERA),
            sourceModules = listOf("CameraVisionManager"),
            keywords = listOf("qr", "barcode", "scan", "scanner", "क्यूआर"),
            defaultSettingsTarget = CapabilitySettingsTarget.ANDROID_APP_SETTINGS
        ),
        CapabilityDefinition(
            id = "screen_capture",
            name = "Screen Capture & Screen Share",
            description = "Real-time screen sharing and on-screen analysis via Android MediaProjection and Accessibility.",
            category = CapabilityCategory.VISION_SCREEN,
            requiredPermissions = listOf(PermissionChecker.MEDIA_PROJECTION, PermissionChecker.ACCESSIBILITY_OPTIONAL),
            setupRequirements = listOf("Interactive MediaProjection screen cast approval"),
            sourceModules = listOf("ScreenCaptureManager", "ScreenProjectionForegroundService"),
            keywords = listOf("screen capture", "screen share", "screen cast", "describe screen", "screen padho", "स्क्रीन"),
            defaultSettingsTarget = CapabilitySettingsTarget.SCREEN_SHARE_HOME
        ),
        CapabilityDefinition(
            id = "app_launcher",
            name = "App Launcher",
            description = "Opens installed Android apps, YouTube searches, and Google Maps directions on command.",
            category = CapabilityCategory.DEVICE_CONTROL,
            sourceModules = listOf("AppLauncherTool", "PhoneControlManager"),
            keywords = listOf("open app", "app launcher", "launch app", "kholo", "youtube", "app kholo"),
            defaultSettingsTarget = CapabilitySettingsTarget.NONE
        ),
        CapabilityDefinition(
            id = "phone_controls",
            name = "Phone & Device Controls",
            description = "Controls flashlight/torch, volume, brightness, alarms, countdown timers, media playback, and battery/storage status.",
            category = CapabilityCategory.DEVICE_CONTROL,
            sourceModules = listOf("PhoneControlManager"),
            keywords = listOf("phone control", "torch", "flashlight", "volume", "brightness", "alarm", "timer", "battery", "wifi", "bluetooth"),
            defaultSettingsTarget = CapabilitySettingsTarget.SYSTEM_SECURITY_SETTINGS
        ),
        CapabilityDefinition(
            id = "phone_calls",
            name = "Voice Calling & Call Announcer",
            description = "Looks up contacts, initiates phone calls, reads recent call logs, and announces incoming callers.",
            category = CapabilityCategory.COMMUNICATION,
            requiredPermissions = listOf(
                PermissionChecker.CALLS,
                PermissionChecker.CONTACTS,
                PermissionChecker.PHONE_STATE,
                PermissionChecker.CALL_LOGS
            ),
            sourceModules = listOf("PhoneControlManager", "IncomingCallManager", "RafelCallService"),
            keywords = listOf("call", "phone call", "caller", "incoming call", "call log", "कॉल"),
            defaultSettingsTarget = CapabilitySettingsTarget.ANDROID_APP_SETTINGS
        ),
        CapabilityDefinition(
            id = "whatsapp",
            name = "WhatsApp Messaging",
            description = "Finds contacts and sends or prepares WhatsApp / WhatsApp Business messages hands-free via Accessibility.",
            category = CapabilityCategory.COMMUNICATION,
            requiredPermissions = listOf(
                PermissionChecker.CONTACTS,
                PermissionChecker.ACCESSIBILITY_OPTIONAL,
                PermissionChecker.NOTIFICATION_LISTENER_OPTIONAL
            ),
            setupRequirements = listOf("WhatsApp or WhatsApp Business installed"),
            sourceModules = listOf("WhatsAppMessagingAdapter", "PhoneControlManager", "RafelAccessibilityService"),
            keywords = listOf("whatsapp", "whatapp", "watsapp", "व्हाट्सएप", "व्हाट्सऐप", "wa message"),
            defaultSettingsTarget = CapabilitySettingsTarget.WORK_MESSAGES_SETTINGS
        ),
        CapabilityDefinition(
            id = "sms_messaging",
            name = "SMS Text Messaging",
            description = "Sends SMS text messages to saved contacts or phone numbers after confirmation.",
            category = CapabilityCategory.COMMUNICATION,
            requiredPermissions = listOf(PermissionChecker.SMS, PermissionChecker.CONTACTS),
            sourceModules = listOf("SmsMessagingAdapter", "PhoneControlManager"),
            keywords = listOf("sms", "text message", "message bhejo"),
            defaultSettingsTarget = CapabilitySettingsTarget.ANDROID_APP_SETTINGS
        ),
        CapabilityDefinition(
            id = "email_gmail",
            name = "Gmail & Email Composer",
            description = "Prepares email and Gmail drafts to recipients with voice-dictated subject and body.",
            category = CapabilityCategory.COMMUNICATION,
            requiredPermissions = listOf(PermissionChecker.CONTACTS_OPTIONAL),
            sourceModules = listOf("PhoneControlManager"),
            keywords = listOf("email", "gmail", "mail", "ईमेल", "जीमेल"),
            defaultSettingsTarget = CapabilitySettingsTarget.ANDROID_APP_SETTINGS
        ),
        CapabilityDefinition(
            id = "location_maps",
            name = "GPS Location & Maps Navigation",
            description = "Checks current GPS location and starts Google Maps navigation.",
            category = CapabilityCategory.DEVICE_CONTROL,
            requiredPermissions = listOf(PermissionChecker.LOCATION),
            sourceModules = listOf("PhoneControlManager"),
            keywords = listOf("location", "gps", "maps", "navigation", "where am i", "रास्ता", "लोकेशन"),
            defaultSettingsTarget = CapabilitySettingsTarget.ANDROID_APP_SETTINGS
        ),
        CapabilityDefinition(
            id = "notifications",
            name = "Notification Reader & Auto-Reply",
            description = "Reads incoming app notifications, summarizes group chats, and manages smart WhatsApp auto-reply rules.",
            category = CapabilityCategory.COMMUNICATION,
            requiredPermissions = listOf(PermissionChecker.NOTIFICATION_LISTENER, PermissionChecker.NOTIFICATIONS),
            sourceModules = listOf("RafelNotificationListenerService", "AutoReplyManager"),
            keywords = listOf("notification", "notifications", "auto reply", "group summary", "unread messages", "नोटिफिकेशन"),
            defaultSettingsTarget = CapabilitySettingsTarget.WORK_MESSAGES_SETTINGS
        ),
        CapabilityDefinition(
            id = "reminders",
            name = "Reminders & Scheduled Tasks",
            description = "Creates timed reminders and daily scheduled tasks saved in Room database with notification alerts.",
            category = CapabilityCategory.PRODUCTIVITY,
            requiredPermissions = listOf(PermissionChecker.NOTIFICATIONS),
            sourceModules = listOf("ReminderScheduler", "RafelMemoryDatabase"),
            keywords = listOf("reminder", "reminders", "schedule", "scheduled task", "yaad dilana", "रिमाइंडर"),
            defaultSettingsTarget = CapabilitySettingsTarget.ANDROID_APP_SETTINGS
        ),
        CapabilityDefinition(
            id = "routines",
            name = "Smart Routines & Daily Briefing",
            description = "Runs multi-step routines (Morning, Night, Study, Office, Drive) and daily briefings.",
            category = CapabilityCategory.AUTOMATION,
            sourceModules = listOf("RoutineEngine", "DailyBriefingGenerator"),
            keywords = listOf("routine", "routines", "briefing", "good morning routine", "driving mode", "रूटीन"),
            defaultSettingsTarget = CapabilitySettingsTarget.WORK_MESSAGES_SETTINGS
        ),
        CapabilityDefinition(
            id = "macros",
            name = "UI Automation Macros",
            description = "Executes automated multi-step UI tap and navigation macros across apps via Accessibility.",
            category = CapabilityCategory.AUTOMATION,
            requiredPermissions = listOf(PermissionChecker.ACCESSIBILITY),
            sourceModules = listOf("MacroEngine", "RafelAccessibilityService"),
            keywords = listOf("macro", "macros", "ui automation", "gesture", "accessibility macro", "मैक्रो"),
            defaultSettingsTarget = CapabilitySettingsTarget.WORK_MESSAGES_SETTINGS
        ),
        CapabilityDefinition(
            id = "memory",
            name = "Memory & Custom User Rules",
            description = "Stores personal memories, conversation turns, and custom assistant rules locally on device.",
            category = CapabilityCategory.PRODUCTIVITY,
            sourceModules = listOf("MemoryManager", "UserRuleManager", "RafelMemoryDatabase"),
            keywords = listOf("memory", "remember", "user rules", "yaad rakhna", "मेमोरी"),
            defaultSettingsTarget = CapabilitySettingsTarget.MEMORY_DATA_SETTINGS
        ),
        CapabilityDefinition(
            id = "notes",
            name = "Notes & Clipboard Manager",
            description = "Saves, searches, and reads personal notes plus clipboard copy/paste transforms.",
            category = CapabilityCategory.PRODUCTIVITY,
            sourceModules = listOf("RafelMemoryDatabase", "PhoneControlManager"),
            keywords = listOf("note", "notes", "clipboard", "नोट", "नोट्स"),
            defaultSettingsTarget = CapabilitySettingsTarget.MEMORY_DATA_SETTINGS
        ),
        CapabilityDefinition(
            id = "expenses",
            name = "Expense Tracker",
            description = "Logs daily spending by category and generates daily, weekly, or monthly expense summaries.",
            category = CapabilityCategory.PRODUCTIVITY,
            sourceModules = listOf("ExpenseTracker", "RafelMemoryDatabase"),
            keywords = listOf("expense", "expenses", "kharch", "spending", "budget", "खर्च"),
            defaultSettingsTarget = CapabilitySettingsTarget.MEMORY_DATA_SETTINGS
        ),
        CapabilityDefinition(
            id = "browser",
            name = "In-App Mini Browser",
            description = "Opens web pages directly inside Rafel without leaving the assistant flow.",
            category = CapabilityCategory.PRODUCTIVITY,
            requiresInternet = true,
            setupRequirements = listOf("In-App Browser toggle enabled in Personal settings"),
            sourceModules = listOf("BrowserActivity", "VoiceConfig"),
            keywords = listOf("browser", "web", "website", "open link", "ब्राउज़र"),
            defaultSettingsTarget = CapabilitySettingsTarget.PERSONAL_SETTINGS
        ),
        CapabilityDefinition(
            id = "whiteboard",
            name = "Study Whiteboard",
            description = "Interactive study whiteboard for visual explanations, diagrams, and topic breakdowns.",
            category = CapabilityCategory.PRODUCTIVITY,
            sourceModules = listOf("WhiteboardManager", "WhiteboardScreen"),
            keywords = listOf("whiteboard", "study board", "diagram", "explain board", "व्हाइटबोर्ड"),
            defaultSettingsTarget = CapabilitySettingsTarget.NONE
        ),
        CapabilityDefinition(
            id = "floating_overlay",
            name = "Floating Overlay & Edge Lighting",
            description = "Floating assistant orb over other apps with customizable edge lighting animations.",
            category = CapabilityCategory.DEVICE_CONTROL,
            requiredPermissions = listOf(PermissionChecker.OVERLAY),
            sourceModules = listOf("RafelFloatingService", "FloatingOverlayManager", "EdgeLightingController"),
            keywords = listOf("floating", "overlay", "bubble", "edge lighting", "floating assistant", "ओवरले"),
            defaultSettingsTarget = CapabilitySettingsTarget.ANDROID_OVERLAY_SETTINGS
        ),
        CapabilityDefinition(
            id = "sos",
            name = "Emergency SOS Alert",
            description = "Sends emergency alerts with location to configured trusted contacts and optional alarm tone.",
            category = CapabilityCategory.PRIVACY_SECURITY,
            requiredPermissions = listOf(PermissionChecker.SMS),
            setupRequirements = listOf("At least 1 trusted SOS contact saved"),
            sourceModules = listOf("SosManager"),
            keywords = listOf("sos", "emergency", "help alert", "trusted contact", "एसओएस", "इमरजेंसी"),
            defaultSettingsTarget = CapabilitySettingsTarget.SYSTEM_SECURITY_SETTINGS
        ),
        CapabilityDefinition(
            id = "composio_apps",
            name = "Connected Apps (Composio)",
            description = "Connects YouTube, Gmail, GitHub, Spotify, and external app actions via Composio API.",
            category = CapabilityCategory.INTEGRATIONS,
            requiresApiKey = true,
            apiKeyName = "Composio API Key",
            requiresInternet = true,
            sourceModules = listOf("ComposioManager", "ComposioClient", "ComposioAppCatalog"),
            keywords = listOf("composio", "connected apps", "integrations", "external tools"),
            defaultSettingsTarget = CapabilitySettingsTarget.COMPOSIO_HUB
        ),
        CapabilityDefinition(
            id = "security_lock",
            name = "App Lock & Touch Guard",
            description = "PIN/Biometric app lock and accidental-touch guard protection.",
            category = CapabilityCategory.PRIVACY_SECURITY,
            sourceModules = listOf("SecurityManager", "AppLockScreen"),
            keywords = listOf("app lock", "touch guard", "pin", "biometric", "lock"),
            defaultSettingsTarget = CapabilitySettingsTarget.SYSTEM_SECURITY_SETTINGS
        ),
        CapabilityDefinition(
            id = "local_backup",
            name = "Local JSON Backup & Restore",
            description = "Exports and restores local Rafel memories, notes, reminders, expenses, and rules as JSON.",
            category = CapabilityCategory.PRODUCTIVITY,
            sourceModules = listOf("BackupManager"),
            keywords = listOf("backup", "restore", "export json", "local backup"),
            defaultSettingsTarget = CapabilitySettingsTarget.MEMORY_DATA_SETTINGS
        ),
        CapabilityDefinition(
            id = "offline_local_llm",
            name = "Offline On-Device LLM",
            description = "Fully offline local LLM chat without internet using embedded on-device model weights.",
            category = CapabilityCategory.AI_VOICE,
            implementationStatus = ImplementationStatus.NOT_IMPLEMENTED,
            setupRequirements = listOf("On-device LLM runtime (MediaPipe/llama.cpp)", "Downloaded model weights (.gguf/.tflite)"),
            sourceModules = listOf("AIModelRegistry (model slot check only; no inference runtime bundled)"),
            keywords = listOf("offline ai", "offline llm", "local llm", "without internet ai", "on device model"),
            defaultSettingsTarget = CapabilitySettingsTarget.ASSISTANT_SETTINGS
        ),
        CapabilityDefinition(
            id = "cloud_account_sync",
            name = "Google Account & Cloud Sync",
            description = "Sign in with Google to sync memories, notes, reminders, expenses, and chat history across devices.",
            category = CapabilityCategory.INTEGRATIONS,
            implementationStatus = ImplementationStatus.NOT_IMPLEMENTED,
            setupRequirements = listOf("Google Account Auth & Firestore Cloud Sync (planned for Phase 3)"),
            sourceModules = emptyList(),
            keywords = listOf("google account", "cloud sync", "sync data", "cloud backup", "login", "sign in"),
            defaultSettingsTarget = CapabilitySettingsTarget.MEMORY_DATA_SETTINGS
        )
    )
}
