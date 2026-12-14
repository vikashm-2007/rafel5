package com.example.tools

import java.text.Normalizer
import java.util.Locale

enum class AssistantIntent {
    CONVERSATION,
    QUESTION,
    GREETING,
    CAPABILITY_QUERY,
    CALL_CONTACT,
    SEARCH_CONTACTS,
    SEND_WHATSAPP,
    SEND_SMS,
    COMPOSE_MESSAGE,
    READ_MESSAGES,
    EXPLAIN_MESSAGE,
    CLEAR_MESSAGE_CACHE,
    SEND_EMAIL,
    OPEN_APP,
    SEARCH_YOUTUBE,
    DEVICE_CONTROL,
    SET_ALARM,
    SET_TIMER,
    TOGGLE_SETTING,
    MEDIA_CONTROL,
    DEVICE_STATUS,
    SAVE_NOTE,
    GET_NOTES,
    SET_REMINDER,
    READ_SCREEN_TEXT,
    ACCESSIBILITY_GESTURE,
    RECENT_CALLS,
    SCREEN_SHARE,
    STOP_SCREEN_SHARE,
    DESCRIBE_SCREEN,
    CONFIRM_ACTION,
    CANCEL_ACTION,
    STOP_LISTENING,
    START_CAMERA_VISION,
    STOP_CAMERA_VISION,
    CAMERA_SNAPSHOT,
    ANNOUNCE_INCOMING_CALL,
    INCOMING_CALL_ACTION,
    SET_DRIVING_MODE,
    RUN_ROUTINE,
    DAILY_BRIEFING,
    DEEP_LINK_ACTION,
    READ_CLIPBOARD,
    WRITE_CLIPBOARD,
    LOG_EXPENSE,
    EXPENSE_SUMMARY,
    SAVE_USER_RULE,
    LIST_USER_RULES,
    DELETE_USER_RULE,
    RUN_MACRO,
    SCAN_QR_BARCODE,
    FLIP_CAMERA,
    PLAY_MUSIC_VIBE,
    SHOW_WHITEBOARD,
    SCHEDULE_DAILY_TASK,
    OPEN_IN_BROWSER,
    CONFIGURE_AUTO_REPLY,
    SUMMARIZE_GROUP_MESSAGES,
    TRIGGER_SOS,
    CONNECT_COMPOSIO_APP,
    LIST_COMPOSIO_APPS,
    EXECUTE_COMPOSIO_ACTION,
    SAVE_MEMORY,
    RECALL_MEMORY,
    UNKNOWN
}

data class SemanticIntentResult(
    val intent: AssistantIntent,
    val explicitAction: Boolean,
    val target: String?,
    val secondaryData: String?,
    val confidence: Float,
    val reason: String
)

/**
 * Authoritative centralized intent routing layer for Rafel.
 *
 * Enforces:
 * 1. Default rule: NORMAL CONVERSATION. Tools are exceptional.
 * 2. Greetings and casual statements (English, Hinglish, and Hindi Devanagari) NEVER trigger tools.
 * 3. Strict semantic validation for Calls, WhatsApp, SMS, Screen Share, YouTube search, and App Launch.
 */
object AssistantIntentRouter {

    private const val TARGET_CHARS = "a-z0-9\\u0900-\\u097F\\s"

    private val GREETING_PHRASES = listOf(
        "hello", "hi", "hey", "good afternoon", "good evening",
        "good night", "how are you", "how r u", "kya haal", "kaisa hai", "kaisi ho",
        "kaise ho", "are you there", "are you listening", "sun rahi ho", "sun rahe ho",
        "what's up", "what s up", "whats up", "whatsup", "kya chal raha", "namaste", "namaskar",
        "kuch bolo", "bolo", "tell me a joke", "who are you",
        "kya ho raha hai", "suno", "rafel suno",
        // Devanagari greetings
        "नमस्ते", "नमस्कार", "हेलो", "हाय", "हे", "गुड इवनिंग", "गुड नाइट",
        "कैसे हो", "कैसी हो", "कैसा है", "क्या हाल", "क्या हाल है",
        "क्या चल रहा है", "क्या हो रहा है", "सुन रही हो", "सुन रहे हो", "सुनो", "राफेल सुनो",
        "कुछ बोलो", "बोलो", "तुम कौन हो"
    )

    private val CASUAL_STATEMENTS = listOf(
        "aur batao", "main theek hoon", "mujhe accha laga aapse baat karke",
        "rahul is here", "mom is here", "main rahul se mila", "rahul ko jaanta hai",
        "rahul aa gaya", "rahul kaisa hai", "main rahul ko jaanta hoon", "aaj main busy hoon",
        "phone charge ho raha hai", "battery kam hai", "kaisa laga", "achha hai",
        "theek hai", "kuch nahi", "sab theek hai", "nothing", "just chilling",
        "rahul ghar par hai", "amit ghar par hai",
        // Devanagari casual statements
        "और बताओ", "मैं ठीक हूँ", "मैं ठीक हूं", "मुझे अच्छा लगा",
        "राहुल घर पर है", "राहुल यहीं है", "राहुल आ गया", "राहुल चला गया",
        "राहुल कैसा है", "राहुल अच्छा है", "मम्मी यहीं हैं", "मम्मी घर पर हैं",
        "मैं राहुल से मिला", "मैं राहुल को जानता हूँ", "मैं राहुल को जानता हूं",
        "आज मैं बिजी हूँ", "आज मैं बिजी हूं", "फोन चार्ज हो रहा है", "फ़ोन चार्ज हो रहा है",
        "बैटरी कम है", "अच्छा है", "ठीक है", "कुछ नहीं", "सब ठीक है"
    )

    private val GREETING_ACTION_GUARD_WORDS = listOf(
        "call", "phone", "dial", "whatsapp", "whatapp", "watsapp", "whatsap", "open", "kholo", "search", "bhejo", "likho", "chalao",
        "alarm", "timer", "reminder", "note", "notes", "bluetooth", "wifi", "dnd", "silent",
        "hotspot", "battery", "storage", "scroll", "pause", "resume", "next", "previous",
        "camera", "briefing", "schedule", "routine", "driving", "clipboard", "kharch", "expense",
        "amazon", "flipkart", "spotify", "rule", "macro", "qr", "barcode", "whiteboard", "vibe",
        "browser", "auto reply", "autoreply", "group", "sos", "emergency",
        "composio", "compogio", "connect", "canet", "link",
        "number", "numbers", "dabao", "tap", "click", "type", "swipe",
        "कॉल", "फोन", "फ़ोन", "डायल", "व्हाट्सएप", "व्हाट्सऐप", "व्हॉट्सऐप", "व्हॉट्सएप", "वट्सअप", "वाट्सअप", "खोलो", "सर्च", "भेजो", "लिखो", "चलाओ", "लगाओ",
        "अलार्म", "टाइमर", "रिमाइंडर", "नोट", "नोट्स", "ब्लूटूथ", "वाईफाई", "साइलेंट", "बैटरी", "स्टोरेज", "स्क्रॉल",
        "कैमरा", "ब्रीफिंग", "शेड्यूल", "क्लिपबोर्ड", "खर्च", "हिसाब", "ड्राइविंग",
        "नियम", "रूल", "मैक्रो", "क्यूआर", "व्हाइटबोर्ड", "ब्राउज़र", "ऑटो रिप्लाई", "ग्रुप", "एसओएस", "इमरजेंसी",
        "कनेक्ट", "कंपोजियो", "कम्पोजियो", "नंबर", "दबाओ", "टैप", "टाइप", "स्वाइप"
    )

    private val CONVERSATIONAL_PREFIXES = listOf(
        "hey rafel ", "hi rafel ", "ok rafel ", "okay rafel ", "rafel please ", "rafel ",
        "अरे राफेल ", "राफेल सुनो ", "सुनो राफेल ", "राफेल प्लीज ", "राफेल ",
        "sunoo ", "suno ", "सुनो ", "अरे ", "please ", "प्लीज ", "प्लीज़ ", "zara ", "जरा ", "ज़रा ", "kripya ", "कृपया "
    )

    private val CONVERSATIONAL_SUFFIXES = listOf(
        " please", " rafel", " प्लीज", " प्लीज़", " राफेल", " कृपया", " यार", " जरा", " ज़रा"
    )

    fun classifyIntent(userTranscript: String?): SemanticIntentResult {
        if (userTranscript.isNullOrBlank()) {
            return SemanticIntentResult(
                intent = AssistantIntent.CONVERSATION,
                explicitAction = false,
                target = null,
                secondaryData = null,
                confidence = 0.90f,
                reason = "Empty or null transcript defaults to normal conversation"
            )
        }

        val raw = Normalizer.normalize(userTranscript.trim(), Normalizer.Form.NFC)
        val lower = raw.lowercase(Locale.ROOT)
        // Preserve Latin letters/digits, Devanagari block (\u0900-\u097F), and spaces.
        val clean = lower.replace(Regex("[^a-z0-9\\u0900-\\u097F\\s]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()

        // 0. Explicit Custom User Rules (checked before generic self-naming so "Mujhe Sir bulao" / "Ab se hamesha..." saves a rule)
        matchUserRules(clean, raw)?.let { return it }

        // 1. Personal naming / memory (e.g. "call me Rahul", "mujhe Rahul bulao", "मेरा नाम राहुल")
        if (clean.startsWith("call me ") || clean.contains(" call me ") ||
            clean.startsWith("call me by ") ||
            (clean.contains("mujhe ") && clean.contains("bulao")) ||
            (clean.contains("मुझे ") && clean.contains("बुलाओ")) ||
            clean.startsWith("mera naam ") || clean.contains("mera naam ") ||
            clean.startsWith("मेरा नाम ") || clean.contains("मेरा नाम ")
        ) {
            val name = extractNameFromCallMe(clean)
            return SemanticIntentResult(
                intent = AssistantIntent.CONVERSATION,
                explicitAction = false,
                target = name,
                secondaryData = null,
                confidence = 0.95f,
                reason = "User stated self-identity or requested to be called by name ('$clean')"
            )
        }

        // 1B. Named multi-action Routines & Daily Briefing ("Good Night Rafel", "Good morning", "Aaj ka briefing batao")
        matchDailyBriefing(clean)?.let { return it }
        matchRoutineAndDrivingMode(clean)?.let { return it }

        // 1C. Self-Awareness / Capability Queries ("What can you do?", "Kya tum WhatsApp chala sakte ho?")
        if (com.example.capability.SelfAwarenessEngine.isCapabilityQuery(raw)) {
            return SemanticIntentResult(
                intent = AssistantIntent.CAPABILITY_QUERY,
                explicitAction = false,
                target = null,
                secondaryData = null,
                confidence = 0.98f,
                reason = "User asked about RAFEL's live capabilities or feature availability"
            )
        }

        // 2. Pure Greetings & Casual Queries (checked before stripping "rafel"/wake words)
        if (isPureGreeting(clean)) {
            return SemanticIntentResult(
                intent = AssistantIntent.GREETING,
                explicitAction = false,
                target = null,
                secondaryData = null,
                confidence = 0.99f,
                reason = "Recognized greeting or casual inquiry"
            )
        }

        // 3. Casual statements mentioning names/status without action verb
        if (isCasualStatement(clean)) {
            return SemanticIntentResult(
                intent = AssistantIntent.CONVERSATION,
                explicitAction = false,
                target = null,
                secondaryData = null,
                confidence = 0.95f,
                reason = "Conversational statement without action verb"
            )
        }

        // 3B. Informational "how/what" questions about tools must NEVER trigger device execution
        if (isInformationalHowOrWhatQuestion(raw)) {
            return SemanticIntentResult(
                intent = AssistantIntent.QUESTION,
                explicitAction = false,
                target = raw.trim(),
                secondaryData = null,
                confidence = 0.96f,
                reason = "Informational how/what question classified safely as QUESTION"
            )
        }

        // Strip optional conversational filler ("Hey Rafel ...", "राफेल जरा ...", "... please") for command matching
        val commandClean = stripConversationalFillers(clean)
        matchDailyBriefing(commandClean)?.let { return it }
        matchRoutineAndDrivingMode(commandClean)?.let { return it }

        // 4. Stop speaking / pause listening command
        if (isStopCommand(clean) || isStopCommand(commandClean)) {
            return SemanticIntentResult(
                intent = AssistantIntent.STOP_LISTENING,
                explicitAction = true,
                target = null,
                secondaryData = null,
                confidence = 0.98f,
                reason = "User commanded assistant to stop speaking or pause listening"
            )
        }

        // 4B. Action Confirmation / Cancellation
        val confirmPhrases = listOf(
            "yes", "proceed", "haan", "haan proceed karo", "haan kar do", "haan kardo",
            "han kar do", "theek hai kar do", "ok kar do", "okay kar do", "kar do", "kardo",
            "confirm", "theek hai call karo", "bhej do", "haan bhej do", "haan laga do",
            "sure", "okay call",
            "हाँ", "हां", "हाँ करो", "हां करो", "हाँ कर दो", "हां कर दो", "ठीक है कर दो",
            "ठीक है कॉल करो", "भेज दो", "कन्फर्म", "आगे बढ़ो"
        )
        if (commandClean in confirmPhrases || clean in confirmPhrases) {
            return SemanticIntentResult(
                intent = AssistantIntent.CONFIRM_ACTION,
                explicitAction = true,
                target = null,
                secondaryData = null,
                confidence = 0.95f,
                reason = "Confirmed pending sensitive action"
            )
        }

        val cancelPhrases = listOf(
            "no", "cancel", "nahi", "mat karo", "stop", "ruk jao", "cancel karo", "don't call", "dont send",
            "नहीं", "मत करो", "रुक जाओ", "कैंसल", "कैंसल करो", "बंद करो", "मत भेजो"
        )
        if (commandClean in cancelPhrases || clean in cancelPhrases) {
            return SemanticIntentResult(
                intent = AssistantIntent.CANCEL_ACTION,
                explicitAction = true,
                target = null,
                secondaryData = null,
                confidence = 0.95f,
                reason = "Cancelled pending action"
            )
        }

        // 4C. Emergency SOS, User Rules, QR/Camera Flip, Whiteboard, Music Vibes, Macros, Browser, Auto-Reply & Group Digest, Daily Tasks
        matchEmergencySos(commandClean)?.let { return it }
        matchUserRules(commandClean, raw)?.let { return it }
        matchQrAndCameraFlip(commandClean)?.let { return it }
        matchWhiteboard(commandClean, raw)?.let { return it }
        matchMusicVibes(commandClean)?.let { return it }
        matchMacroExecution(commandClean)?.let { return it }
        matchAutoReplyAndGroupDigest(commandClean, raw)?.let { return it }
        matchDailyScheduledTask(commandClean, raw)?.let { return it }
        matchComposioCommand(commandClean, raw)?.let { return it }
        matchInAppBrowser(commandClean, raw)?.let { return it }

        // 5. Screen Sharing, Camera Vision & Accessibility Screen Reading/Gestures
        matchCameraVision(commandClean)?.let { return it }
        matchIncomingCallActions(commandClean, raw)?.let { return it }
        matchScreenShare(commandClean, raw)?.let { return it }
        matchAccessibilityGesture(commandClean, raw)?.let { return it }

        // 5B. Alarm, Timer, Notes, Reminders, Long-Term Memory & Expense Tracker
        matchAlarmAndTimer(commandClean, raw)?.let { return it }
        matchExpenseTracker(commandClean, raw)?.let { return it }
        matchClipboard(commandClean, raw)?.let { return it }
        matchReminderAndNotes(commandClean, raw)?.let { return it }
        matchMemoryCommands(commandClean, raw)?.let { return it }

        // 5C. Recent Call Logs (must precede CALL_CONTACT so "missed call kiska tha" isn't treated as calling)
        matchRecentCalls(commandClean)?.let { return it }

        // 5D. Device Toggles, Media Playback Controls & Status Checks
        matchToggleDeviceSetting(commandClean)?.let { return it }
        matchMediaControl(commandClean)?.let { return it }
        matchDeviceStatus(commandClean)?.let { return it }

        // 5E. Deep-link actions (Amazon, Flipkart, Spotify, Google Maps category search)
        matchDeepLinkAction(commandClean)?.let { return it }

        // 6. YouTube Search
        matchYouTubeSearch(commandClean, raw)?.let { return it }

        // 6B. Read Messages Aloud
        matchReadMessages(commandClean, raw)?.let { return it }

        // 6C. Explain Message Meaning
        matchExplainMessage(commandClean, raw)?.let { return it }

        // 6D. Multi-app message compose
        matchMultiAppCompose(commandClean, raw)?.let { return it }

        // 7. WhatsApp Messaging
        matchWhatsAppMessaging(commandClean, raw)?.let { return it }

        // 8. SMS Messaging
        matchSmsMessaging(commandClean, raw)?.let { return it }

        // 9. Email Dispatch
        matchEmail(commandClean, raw)?.let { return it }

        // 10. Open App (Checked before CallContact so "Phone kholo" or "फ़ोन खोलो" is not misclassified as a call)
        matchOpenApp(commandClean, raw)?.let { return it }

        // 10B. Contact Lookup ("Rahul ka number batao", "search contact Priya")
        matchContactLookup(commandClean, raw)?.let { return it }

        // 11. Call Contact
        matchCallContact(commandClean, raw)?.let { return it }

        // 12. Hardware / Device Controls
        matchDeviceControl(commandClean)?.let { return it }

        // 13. Informational Questions
        matchQuestion(clean, raw)?.let { return it }

        // Default: Natural conversation / Chit-chat / Follow-up
        return SemanticIntentResult(
            intent = AssistantIntent.CONVERSATION,
            explicitAction = false,
            target = null,
            secondaryData = null,
            confidence = 0.85f,
            reason = "No explicit tool action pattern matched; handling as normal conversation"
        )
    }

    private fun stripConversationalFillers(clean: String): String {
        var result = clean
        var changed = true
        while (changed) {
            changed = false
            for (prefix in CONVERSATIONAL_PREFIXES) {
                if (result.startsWith(prefix) && result.length > prefix.length) {
                    result = result.removePrefix(prefix).trim()
                    changed = true
                }
            }
            for (suffix in CONVERSATIONAL_SUFFIXES) {
                if (result.endsWith(suffix) && result.length > suffix.length) {
                    result = result.removeSuffix(suffix).trim()
                    changed = true
                }
            }
        }
        return result
    }

    private fun isStopCommand(clean: String): Boolean {
        val stopPhrases = listOf(
            "chup", "chup ho jao", "chup raho", "chup ho ja", "shant", "shant raho",
            "so jao", "stop", "ruk jao", "quiet", "be quiet", "stop speaking",
            "bolna band karo", "rafel chup ho jao", "rafel so jao", "rafel stop",
            "चुप", "चुप हो जाओ", "चुप रहो", "चुप हो जा", "शांत", "शांत रहो",
            "सो जाओ", "रुक जाओ", "बोलना बंद करो", "राफेल चुप हो जाओ", "राफेल सो जाओ", "राफेल रुक जाओ"
        )
        val stripped = clean.replace("rafel", "").replace("राफेल", "").trim()
        return stopPhrases.any { clean == it || stripped == it || clean.startsWith("$it ") || clean.endsWith(" $it") }
    }

    private fun matchScreenShare(clean: String, raw: String): SemanticIntentResult? {
        val stopCommands = listOf(
            "stop screen share", "stop screen sharing", "stop sharing", "screen share band karo",
            "screen share stop karo", "stop sharing screen", "screen sharing band karo",
            "स्क्रीन शेयर बंद करो", "स्क्रीन शेयरिंग बंद करो", "स्क्रीन शेयर रोको", "स्क्रीन शेयरिंग बंद कर दो"
        )
        if (stopCommands.any { clean == it || clean.contains(it) }) {
            return SemanticIntentResult(
                intent = AssistantIntent.STOP_SCREEN_SHARE,
                explicitAction = true,
                target = null,
                secondaryData = null,
                confidence = 0.98f,
                reason = "User requested to stop screen sharing"
            )
        }

        val startCommands = listOf(
            "share screen with rafel", "share screen", "start screen share", "start screen sharing",
            "screen share karo", "screen share start karo", "screen share shuru karo", "screen share chalu karo",
            "स्क्रीन शेयर करो", "स्क्रीन शेयर कर दो", "स्क्रीन शेयर शुरू करो", "स्क्रीन शेयर चालू करो", "मेरी स्क्रीन शेयर करो"
        )
        if (startCommands.any { clean == it || clean.contains(it) }) {
            return SemanticIntentResult(
                intent = AssistantIntent.SCREEN_SHARE,
                explicitAction = true,
                target = null,
                secondaryData = null,
                confidence = 0.98f,
                reason = "User requested to start screen sharing"
            )
        }

        val readTextCommands = listOf(
            "read screen text", "read text on screen", "screen par kya likha hai",
            "screen text padho", "screen padho", "read the screen text",
            "स्क्रीन पर क्या लिखा है", "स्क्रीन टेक्स्ट पढ़ो", "स्क्रीन पर लिखा हुआ पढ़ो"
        )
        if (readTextCommands.any { clean == it || clean.contains(it) }) {
            return SemanticIntentResult(
                intent = AssistantIntent.READ_SCREEN_TEXT,
                explicitAction = true,
                target = null,
                secondaryData = null,
                confidence = 0.98f,
                reason = "User requested reading visible screen text via Accessibility"
            )
        }

        val describeCommands = listOf(
            "screen par kya hai", "screen par kya dikh raha hai", "meri screen dekho",
            "screen dekho", "what is on my screen", "what s on my screen", "whats on my screen",
            "describe my screen", "read my screen", "look at my screen", "screen check karo",
            "स्क्रीन पर क्या है", "स्क्रीन पर क्या दिख रहा है", "स्क्रीन पर क्या चल रहा है",
            "मेरी स्क्रीन देखो", "स्क्रीन देखो", "स्क्रीन चेक करो", "स्क्रीन पढ़ो", "स्क्रीन बताओ"
        )
        if (describeCommands.any { clean == it || clean.contains(it) }) {
            return SemanticIntentResult(
                intent = AssistantIntent.DESCRIBE_SCREEN,
                explicitAction = true,
                target = null,
                secondaryData = null,
                confidence = 0.98f,
                reason = "User requested visual understanding of current screen"
            )
        }

        return null
    }

    private fun matchQuestion(clean: String, raw: String): SemanticIntentResult? {
        val isQuestionMark = raw.trim().endsWith("?")
        val questionWordsEn = listOf(
            "what", "why", "how", "where", "when", "who", "which", "whose", "whom",
            "can you tell", "tell me about", "explain", "is it", "are you", "do you know", "will it"
        )
        val questionWordsHi = listOf(
            "kya", "kyun", "kyon", "kaise", "kahan", "kab", "kaun", "kiska", "kisko",
            "kitna", "kitne", "kitni", "batao", "bataiye",
            "क्या", "क्यों", "कैसे", "कहाँ", "कहां", "कब", "कौन", "किसका", "किसको",
            "कितना", "कितने", "कितनी", "बताओ", "बताइए"
        )
        val startsWithQ = questionWordsEn.any { clean.startsWith("$it ") || clean == it } ||
                questionWordsHi.any { clean.startsWith("$it ") || clean == it }
        val containsQ = isQuestionMark ||
                questionWordsEn.any { clean.contains(" $it ") } ||
                questionWordsHi.any { clean.contains(" $it ") || clean.endsWith(" $it") }

        if (startsWithQ || containsQ) {
            return SemanticIntentResult(
                intent = AssistantIntent.QUESTION,
                explicitAction = false,
                target = raw.trim(),
                secondaryData = null,
                confidence = 0.94f,
                reason = "User asked an informational question needing a spoken answer"
            )
        }
        return null
    }

    private fun isPureGreeting(clean: String): Boolean {
        if (clean.isBlank()) return true

        if (GREETING_PHRASES.any {
                clean == it ||
                    clean == "$it rafel" || clean == "rafel $it" ||
                    clean == "$it राफेल" || clean == "राफेल $it"
            }
        ) {
            return true
        }

        val startsWithGreetingWord = clean.startsWith("hello ") || clean.startsWith("hi ") ||
            clean.startsWith("hey ") || clean.startsWith("namaste ") ||
            clean.startsWith("हेलो ") || clean.startsWith("हाय ") ||
            clean.startsWith("नमस्ते ") || clean.startsWith("नमस्कार ")

        if (startsWithGreetingWord && GREETING_ACTION_GUARD_WORDS.none { clean.contains(it) }) {
            return true
        }

        return false
    }

    private fun isCasualStatement(clean: String): Boolean {
        if (CASUAL_STATEMENTS.any { clean == it || clean.contains(it) }) {
            return true
        }

        val nonActionPatterns = listOf(
            Regex("^[a-z]+\\s+(is here|is coming|came|went|is busy|called me earlier|messaged me)$"),
            Regex("^[a-z]+\\s+(aa gaya|chala gaya|kaisa hai|kaisi hai|theek hai|se mila|ghar par hai|yahan hai|yahi hai)$"),
            Regex("^main\\s+[a-z]+\\s+(se mila|ko jaanta hoon|ko bataya)$"),
            Regex("^[\\u0900-\\u097F]+\\s+(?:घर पर है|घर पर हैं|यहीं है|यहीं हैं|आ गया|आ गई|चला गया|चली गई|कैसा है|कैसी है|ठीक है|से मिला|से मिली)$"),
            Regex("^मैं\\s+[\\u0900-\\u097F]+\\s+(?:से मिला|से मिली|को जानता हूँ|को जानता हूं|को जानती हूँ|को जानती हूं|को बताया)$")
        )
        return nonActionPatterns.any { it.matches(clean) }
    }

    internal fun isCasualConversationalText(userTranscript: String?): Boolean {
        if (userTranscript.isNullOrBlank()) return false
        val raw = Normalizer.normalize(userTranscript.trim(), Normalizer.Form.NFC)
        val clean = raw.lowercase(Locale.ROOT)
            .replace(Regex("[^a-z0-9\\u0900-\\u097F\\s]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        if (isPureGreeting(clean) || isCasualStatement(clean)) return true
        return clean.startsWith("call me ") || clean.contains(" call me ") ||
            clean.startsWith("call me by ") ||
            (clean.contains("mujhe ") && clean.contains("bulao")) ||
            (clean.contains("मुझे ") && clean.contains("बुलाओ")) ||
            clean.startsWith("mera naam ") || clean.contains("mera naam ") ||
            clean.startsWith("मेरा नाम ") || clean.contains("मेरा नाम ")
    }

    private fun extractNameFromCallMe(clean: String): String? {
        val pattern1 = Regex("(?:call me|mera naam|mujhe|मेरा नाम|मुझे)\\s+([a-zA-Z\\u0900-\\u097F]+)")
        val match = pattern1.find(clean)
        return match?.groupValues?.get(1)?.replaceFirstChar { it.uppercase() }
    }

    private fun matchCallContact(clean: String, raw: String): SemanticIntentResult? {
        // Exclude self-naming, greeting, and app open verbs
        if (clean.contains("call me") || clean.contains("bulao") || clean.contains("बुलाओ") ||
            clean.startsWith("hello") || clean.startsWith("hi ") || clean.startsWith("नमस्ते") ||
            clean.contains("kholo") || clean.contains("open") || clean.contains("launch") || clean.contains("chalao") ||
            clean.contains("खोलो") || clean.contains("खोल दो") || clean.contains("चलाओ")
        ) {
            return null
        }

        var contactTarget: String? = null

        // Pattern 1: English "call <target>", "dial <target>", "phone <target>", "ring <target>"
        val enPattern = Regex("^(?:call|dial|phone|ring|make a call to|place a call to)\\s+([$TARGET_CHARS]+?)(?:\\s+(?:please|now|on sim \\d+))?$")
        enPattern.find(clean)?.let {
            contactTarget = it.groupValues[1].trim()
        }

        // Pattern 2: Hinglish "<target> ko [ek] call/phone/dial karo/lagao/milao"
        if (contactTarget == null) {
            val hiPattern1 = Regex("^([$TARGET_CHARS]+?)\\s+ko\\s+(?:ek\\s+|zara\\s+)?(?:call|phone|dial)\\s+(?:karo|lagao|kijiye|kar do|laga do|mila do|milao|karna)$")
            hiPattern1.find(clean)?.let {
                contactTarget = it.groupValues[1].trim()
            }
        }

        // Pattern 3: Hinglish "call lagao <target>", "phone karo <target>", "call karo <target>"
        if (contactTarget == null) {
            val hiPattern2 = Regex("^(?:call lagao|call karo|call kar do|phone lagao|phone karo|phone kar do|dial karo)\\s+([$TARGET_CHARS]+)$")
            hiPattern2.find(clean)?.let {
                contactTarget = it.groupValues[1].trim()
            }
        }

        // Pattern 4: Devanagari "<target> को [एक] कॉल/फोन/फ़ोन करो/कर दो/लगाओ/लगा दो/मिलाओ/कीजिए"
        if (contactTarget == null) {
            val devPattern1 = Regex("^([$TARGET_CHARS]+?)\\s+को\\s+(?:एक\\s+)?(?:कॉल|फोन|फ़ोन|डायल)\\s+(?:करो|कर दो|करें|कीजिए|लगाओ|लगा दो|मिलाओ|मिला दो|करना)$")
            devPattern1.find(clean)?.let {
                contactTarget = it.groupValues[1].trim()
            }
        }

        // Pattern 5: Devanagari "कॉल करो/लगाओ <target>", "फोन करो/लगाओ <target>"
        if (contactTarget == null) {
            val devPattern2 = Regex("^(?:कॉल करो|कॉल कर दो|कॉल लगाओ|कॉल लगा दो|फोन करो|फ़ोन करो|फोन लगाओ|फ़ोन लगा दो|डायल करो)\\s+([$TARGET_CHARS]+)$")
            devPattern2.find(clean)?.let {
                contactTarget = it.groupValues[1].trim()
            }
        }

        if (!contactTarget.isNullOrBlank()) {
            val cleanTarget = contactTarget!!
                .replace(Regex("(?:please|now|sim 1|sim 2|सिम 1|सिम 2|प्लीज|अभी)"), "")
                .replace(Regex("\\s+"), " ")
                .trim()
            if (isValidContactTarget(cleanTarget)) {
                return SemanticIntentResult(
                    intent = AssistantIntent.CALL_CONTACT,
                    explicitAction = true,
                    target = formatContactTarget(cleanTarget),
                    secondaryData = null,
                    confidence = 0.98f,
                    reason = "Explicit call action verb and valid contact target matched"
                )
            }
        }

        return null
    }

    internal fun normalizeWhatsAppText(clean: String): String {
        var result = clean
            .replace(Regex("\\bwhat\\s+s\\s+app\\b"), "whatsapp")
            .replace(Regex("\\bwhat['’]s\\s+app\\b"), "whatsapp")
            .replace(Regex("\\bwhats\\s+app\\b"), "whatsapp")
            .replace(Regex("\\bwhat\\s+app\\b"), "whatsapp")
            .replace(Regex("\\b(?:whatapp|watsapp|whatsap|whtsapp|whatssapp)\\b"), "whatsapp")
            .replace("व्हाट्स ऐप", "व्हाट्सएप")
            .replace("व्हाट्सऐप", "व्हाट्सएप")
            .replace("व्हॉट्सऐप", "व्हाट्सएप")
            .replace("व्हॉट्सएप", "व्हाट्सएप")
            .replace("वॉट्सऐप", "व्हाट्सएप")
            .replace("वाट्सएप", "व्हाट्सएप")
            .replace("वाट्सअप", "व्हाट्सएप")
            .replace("वट्सअप", "व्हाट्सएप")

        // Normalize ASR homophones ("what's up", "whats up", "whatsup") ONLY when combined
        // with contact/message context so standalone greetings ("what's up", "whats up") remain GREETING.
        val hasWhatsAppMessageContext =
            Regex("\\b(?:par|pe|me|mein|ko|send|message|msg|text|bhejo|bhej|likho|likh|bol\\s+do|on|in|via|to|khol\\s+ke|kholke|kholkar|khol\\s+kar)\\b")
                .containsMatchIn(result) ||
                listOf("पर", "पे", "में", "को", "भेजो", "भेज", "मैसेज", "संदेश", "लिखो", "लिख", "खोल के", "खोलकर")
                    .any { result.contains(it) }
        if (hasWhatsAppMessageContext) {
            result = result
                .replace(Regex("\\bwhat(?:'s|’s|\\s+s|s)\\s+up\\b"), "whatsapp")
                .replace(Regex("\\bwhatsup\\b"), "whatsapp")
        }
        return result
    }

    internal fun normalizeYouTubeText(clean: String): String {
        return clean
            .replace(Regex("\\byou\\s+tube\\b"), "youtube")
            .replace(Regex("\\bu\\s+tube\\b"), "youtube")
            .replace(Regex("\\b(?:youtobe|utube|youtuve|yootube)\\b"), "youtube")
            .replace("यू ट्यूब", "यूट्यूब")
            .replace("युट्यूब", "यूट्यूब")
            .replace("युट्युब", "यूट्यूब")
            .replace("यूटुब", "यूट्यूब")
    }

    private fun matchWhatsAppMessaging(clean: String, raw: String): SemanticIntentResult? {
        val waClean = normalizeWhatsAppText(clean)
        val waKeywords = listOf("whatsapp", "व्हाट्सएप")
        val matchedWa = waKeywords.firstOrNull { waClean.contains(it) } ?: return null

        // Any explicit app-open request (e.g. "WhatsApp खोलो", "WhatsApp खोल दो", "व्हाट्सऐप ओपन कर दो")
        // must route to OPEN_APP, never SEND_WHATSAPP.
        if (matchOpenApp(clean, raw) != null) {
            return null
        }
        if (waClean in listOf(
                "open whatsapp", "whatsapp kholo", "launch whatsapp", "whatsapp open karo", "start whatsapp",
                "whatsapp chalu karo", "whatsapp chalao",
                "व्हाट्सएप खोलो", "व्हाट्सएप खोल दो", "व्हाट्सएप चलाओ", "व्हाट्सएप चालू करो"
            )
        ) {
            return null
        }

        var target: String? = null
        var message: String? = null

        val hiVerbs = "(?:bhejo|bhej do|bhej de|karo|kar do|likho|likh do|likh de|bol do|bol de|bolo|send karo|send kar do|send|likh kar bhejo)"
        val devVerbs = "(?:भेजो|भेज दो|भेज दे|लिखो|लिख दो|लिख दे|करो|कर दो|बोलो|बोल दो|बोल दे|सेंड करो)"
        val waGroup = "(?:व्हाट्सएप|whatsapp)"
        val waBridge = "(?:par|pe|me|mein|khol\\s+ke|kholke|kholkar|khol\\s+kar|open\\s+karke|open\\s+kar\\s+ke)"
        val devWaBridge = "(?:पर|पे|में|खोल\\s+के|खोलकर|खोल\\s+कर|ओपन\\s+करके|ओपन\\s+कर\\s+के)"

        // Hinglish: "whatsapp [par/me/mein/pe/khol ke] message/msg karo/bhejo <target> ko [ki] <msg>"
        val hiMsgBeforeTargetKo = Regex("^whatsapp\\s+(?:$waBridge\\s+)?(?:message|msg)\\s+$hiVerbs\\s+([$TARGET_CHARS]+?)\\s+ko(?:\\s+(?:ki\\s+|saying\\s+)?(.+))?$")
        hiMsgBeforeTargetKo.find(waClean)?.let {
            target = it.groupValues[1].trim()
            if (it.groupValues.size > 2 && it.groupValues[2].isNotBlank()) {
                message = it.groupValues[2].trim()
            }
        }

        // Hinglish: "whatsapp [par/me/mein/pe/khol ke] message/msg karo/bhejo <target>" (without trailing "ko")
        if (target == null) {
            val hiMsgBeforeTargetNoKo = Regex("^whatsapp\\s+(?:$waBridge\\s+)?(?:message|msg)\\s+$hiVerbs\\s+([$TARGET_CHARS]+)$")
            hiMsgBeforeTargetNoKo.find(waClean)?.let {
                target = it.groupValues[1].trim()
            }
        }

        // Hinglish: "whatsapp par/me/mein/pe/khol ke <target> ko [message/msg] bhejo/likho/bol do/karo [ki] <msg>"
        if (target == null) {
            val hiPattern2 = Regex("^whatsapp\\s+$waBridge\\s+([$TARGET_CHARS]+?)\\s+ko\\s+(?:(?:message|msg)\\s+)?$hiVerbs(?:\\s+(?:ki\\s+|saying\\s+)?(.+))?$")
            hiPattern2.find(waClean)?.let {
                target = it.groupValues[1].trim()
                if (it.groupValues.size > 2 && it.groupValues[2].isNotBlank()) {
                    message = it.groupValues[2].trim()
                }
            }
        }

        // Hinglish: "whatsapp par/me/mein/pe/khol ke <target> ko <msg> [message] bhejo/likho/bol do"
        if (target == null) {
            val hiPattern2MsgBeforeVerb = Regex("^whatsapp\\s+$waBridge\\s+([$TARGET_CHARS]+?)\\s+ko\\s+(.+?)\\s+(?:(?:message|msg)\\s+)?$hiVerbs$")
            hiPattern2MsgBeforeVerb.find(waClean)?.let {
                target = it.groupValues[1].trim()
                val candidateMsg = it.groupValues[2].trim()
                if (candidateMsg.isNotBlank() && candidateMsg !in listOf("message", "msg", "par", "pe", "me", "mein")) {
                    message = candidateMsg
                }
            }
        }

        // Devanagari: "व्हाट्सएप पर/पे/में/खोल के <target> को [मैसेज] भेजो/भेज दो/लिखो/बोल दो [कि <msg>]"
        if (target == null) {
            val devPattern3 = Regex("^$waGroup\\s+$devWaBridge\\s+([$TARGET_CHARS]+?)\\s+को\\s+(?:(?:मैसेज|संदेश|message)\\s+)?$devVerbs(?:\\s+(?:कि\\s+)?(.+))?$")
            devPattern3.find(waClean)?.let {
                target = it.groupValues[1].trim()
                if (it.groupValues.size > 2 && it.groupValues[2].isNotBlank()) {
                    message = it.groupValues[2].trim()
                }
            }
        }

        // Devanagari: "व्हाट्सएप पर/पे/में/खोल के <target> को <msg> [मैसेज] भेजो/लिखो/बोल दो"
        if (target == null) {
            val devPattern4 = Regex("^$waGroup\\s+$devWaBridge\\s+([$TARGET_CHARS]+?)\\s+को\\s+(.+?)\\s+(?:(?:मैसेज|संदेश|message)\\s+)?$devVerbs$")
            devPattern4.find(waClean)?.let {
                target = it.groupValues[1].trim()
                val candidateMsg = it.groupValues[2].trim()
                if (candidateMsg.isNotBlank() && candidateMsg !in listOf("मैसेज", "संदेश", "message", "पर", "पे", "में")) {
                    message = candidateMsg
                }
            }
        }

        // Devanagari: "व्हाट्सएप में मैसेज करो/भेजो <target> को [कि <msg>]"
        if (target == null) {
            val devMsgBeforeTarget = Regex("^$waGroup\\s+(?:$devWaBridge\\s+)?(?:मैसेज|संदेश|message)\\s+$devVerbs\\s+([$TARGET_CHARS]+?)\\s+को(?:\\s+(?:कि\\s+)?(.+))?$")
            devMsgBeforeTarget.find(waClean)?.let {
                target = it.groupValues[1].trim()
                if (it.groupValues.size > 2 && it.groupValues[2].isNotBlank()) {
                    message = it.groupValues[2].trim()
                }
            }
        }

        // English: "send <msg> to <target> on whatsapp"
        if (target == null) {
            val enMsgFirst = Regex("^(?:send|write)\\s+(?!a\\s+whatsapp\\b)(?!an?\\s+(?:message|msg|text)\\s+to\\b)(.+?)\\s+to\\s+([$TARGET_CHARS]+?)\\s+(?:on|in|via)\\s+whatsapp(?:\\s+please)?$")
            enMsgFirst.find(waClean)?.let {
                val candidateMsg = it.groupValues[1].trim()
                val candidateTarget = it.groupValues[2].trim()
                if (candidateMsg.isNotBlank() && candidateTarget.isNotBlank()) {
                    target = candidateTarget
                    message = candidateMsg
                }
            }
        }

        if (target == null) {
            val enPattern1 = Regex("^(?:send\\s+(?:a\\s+)?whatsapp(?:\\s+message)?\\s+to|whatsapp|message\\s+on\\s+whatsapp\\s+to)\\s+([$TARGET_CHARS]+?)(?:\\s+(?:saying|with|that|message)\\s+(.+))?$")
            enPattern1.find(waClean)?.let {
                val candidateTarget = it.groupValues[1].trim()
                val openVerbTokens = listOf("khol", "open", "launch", "start", "chalu", "chalao", "खोल", "ओपन", "चालू", "चला")
                val hiBridgePrefixes = listOf("par ", "pe ", "me ", "mein ", "पर ", "पे ", "में ")
                if (openVerbTokens.none { token -> candidateTarget.contains(token) } &&
                    hiBridgePrefixes.none { prefix -> candidateTarget.startsWith(prefix) }
                ) {
                    target = candidateTarget
                    if (it.groupValues.size > 2 && it.groupValues[2].isNotBlank()) {
                        message = it.groupValues[2].trim()
                    }
                }
            }
        }

        if (target == null) {
            val enPattern2 = Regex("^(?:send|message|text)\\s+([$TARGET_CHARS]+?)\\s+(?:on\\s+|a\\s+)?whatsapp(?:\\s+message)?(?:\\s+(?:saying|with|that)\\s+(.+))?$")
            enPattern2.find(waClean)?.let {
                target = it.groupValues[1].trim()
                if (it.groupValues.size > 2 && it.groupValues[2].isNotBlank()) {
                    message = it.groupValues[2].trim()
                }
            }
        }

        // Hinglish: "<target> ko whatsapp [par/pe/me/mein] [message/msg] bhejo/bhej do/likho/likh do/bol do/karo [ki] <msg>"
        if (target == null) {
            val hiPattern = Regex("^([$TARGET_CHARS]+?)\\s+ko\\s+whatsapp\\s+(?:(?:par|pe|me|mein)\\s+)?(?:(?:message|msg)\\s+)?$hiVerbs(?:\\s+(?:ki\\s+|saying\\s+)?(.+))?$")
            hiPattern.find(waClean)?.let {
                target = it.groupValues[1].trim()
                if (it.groupValues.size > 2 && it.groupValues[2].isNotBlank()) {
                    message = it.groupValues[2].trim()
                }
            }
        }

        // Hinglish: "<target> ko whatsapp [par/pe/me/mein] <msg> [message] bhejo/bhej do/likho/likh do/bol do"
        if (target == null) {
            val hiPattern3 = Regex("^([$TARGET_CHARS]+?)\\s+ko\\s+whatsapp\\s+(?:(?:par|pe|me|mein)\\s+)?(.+?)\\s+(?:(?:message|msg)\\s+)?$hiVerbs$")
            hiPattern3.find(waClean)?.let {
                target = it.groupValues[1].trim()
                if (it.groupValues.size > 2 && it.groupValues[2].isNotBlank()) {
                    val candidateMsg = it.groupValues[2].trim()
                    if (candidateMsg !in listOf("message", "msg", "par", "pe", "me", "mein")) {
                        message = candidateMsg
                    }
                }
            }
        }

        // Devanagari: "<target> को व्हाट्सएप [पर/पे/में] [मैसेज/संदेश] भेजो/भेज दो/लिखो/लिख दो/बोल दो/करो [कि <msg>]"
        if (target == null) {
            val devPattern1 = Regex("^([$TARGET_CHARS]+?)\\s+को\\s+$waGroup\\s+(?:(?:पर|पे|में)\\s+)?(?:(?:मैसेज|संदेश|message)\\s+)?$devVerbs(?:\\s+(?:कि\\s+)?(.+))?$")
            devPattern1.find(waClean)?.let {
                target = it.groupValues[1].trim()
                if (it.groupValues.size > 2 && it.groupValues[2].isNotBlank()) {
                    message = it.groupValues[2].trim()
                }
            }
        }

        // Devanagari: "<target> को व्हाट्सएप [पर/पे/में] <msg> [मैसेज] भेजो/भेज दो/लिखो/लिख दो/बोल दो"
        if (target == null) {
            val devPattern2 = Regex("^([$TARGET_CHARS]+?)\\s+को\\s+$waGroup\\s+(?:(?:पर|पे|में)\\s+)?(.+?)\\s+(?:(?:मैसेज|संदेश|message)\\s+)?$devVerbs$")
            devPattern2.find(waClean)?.let {
                target = it.groupValues[1].trim()
                if (it.groupValues.size > 2 && it.groupValues[2].isNotBlank()) {
                    val candidateMsg = it.groupValues[2].trim()
                    if (candidateMsg !in listOf("मैसेज", "संदेश", "message", "पर", "पे", "में")) {
                        message = candidateMsg
                    }
                }
            }
        }

        val resolvedTarget = target
        if (!resolvedTarget.isNullOrBlank() && isValidContactTarget(resolvedTarget) && waClean.contains(matchedWa)) {
            return SemanticIntentResult(
                intent = AssistantIntent.SEND_WHATSAPP,
                explicitAction = true,
                target = formatContactTarget(resolvedTarget),
                secondaryData = message ?: "",
                confidence = 0.98f,
                reason = "Explicit WhatsApp messaging intent and target contact matched"
            )
        }

        return null
    }

    private fun matchSmsMessaging(clean: String, raw: String): SemanticIntentResult? {
        val smsKeywords = listOf("sms", "message", "sandesh", "text", "मैसेज", "संदेश", "एसएमएस", "टेक्स्ट")
        if (smsKeywords.none { clean.contains(it) }) return null
        val waNorm = normalizeWhatsAppText(clean)
        if (waNorm.contains("whatsapp") || waNorm.contains("व्हाट्सएप")) return null

        var target: String? = null
        var msg: String? = null

        val enPattern = Regex("^(?:send\\s+(?:an?\\s+)?(?:sms|text|message)\\s+to)\\s+([$TARGET_CHARS]+?)(?:\\s+(?:saying|with|that)\\s+(.+))?$")
        enPattern.find(clean)?.let {
            target = it.groupValues[1].trim()
            if (it.groupValues.size > 2 && it.groupValues[2].isNotBlank()) {
                msg = it.groupValues[2].trim()
            }
        }

        // Hinglish: "<target> ko message/sms likho/bhejo [ki] <msg>"
        if (target == null) {
            val hiPattern = Regex("^([$TARGET_CHARS]+?)\\s+ko\\s+(?:ek\\s+)?(?:sms|message|sandesh|text)\\s+(?:bhejo|bhej do|karo|kar do|likho)(?:\\s+(?:ki\\s+|saying\\s+)?(.+))?$")
            hiPattern.find(clean)?.let {
                target = it.groupValues[1].trim()
                if (it.groupValues.size > 2 && it.groupValues[2].isNotBlank()) {
                    msg = it.groupValues[2].trim()
                }
            }
        }

        // Hinglish: "message bhejo <target> ko [ki] <msg>"
        if (target == null) {
            val hiPattern2 = Regex("^(?:sms|message|sandesh)\\s+(?:bhejo|bhej do|karo|likho)\\s+([$TARGET_CHARS]+?)(?:\\s+ko)?(?:\\s+(?:ki\\s+)?(.+))?$")
            hiPattern2.find(clean)?.let {
                target = it.groupValues[1].trim()
                if (it.groupValues.size > 2 && it.groupValues[2].isNotBlank()) {
                    msg = it.groupValues[2].trim()
                }
            }
        }

        // Devanagari: "<target> को [एक] मैसेज/संदेश/एसएमएस भेजो/भेज दो/लिखो/लिख दो/करो [कि <msg>]"
        if (target == null) {
            val devPattern1 = Regex("^([$TARGET_CHARS]+?)\\s+को\\s+(?:एक\\s+)?(?:एसएमएस|मैसेज|संदेश|टेक्स्ट|sms|message)\\s+(?:भेजो|भेज दो|लिखो|लिख दो|करो|कर दो)(?:\\s+(?:कि\\s+)?(.+))?$")
            devPattern1.find(clean)?.let {
                target = it.groupValues[1].trim()
                if (it.groupValues.size > 2 && it.groupValues[2].isNotBlank()) {
                    msg = it.groupValues[2].trim()
                }
            }
        }

        // Devanagari: "मैसेज/संदेश भेजो <target> को [कि <msg>]"
        if (target == null) {
            val devPattern2 = Regex("^(?:एसएमएस|मैसेज|संदेश)\\s+(?:भेजो|भेज दो|लिखो|करो)\\s+([$TARGET_CHARS]+?)(?:\\s+को)?(?:\\s+(?:कि\\s+)?(.+))?$")
            devPattern2.find(clean)?.let {
                target = it.groupValues[1].trim()
                if (it.groupValues.size > 2 && it.groupValues[2].isNotBlank()) {
                    msg = it.groupValues[2].trim()
                }
            }
        }

        val resolvedTarget = target
        if (!resolvedTarget.isNullOrBlank() && isValidContactTarget(resolvedTarget)) {
            return SemanticIntentResult(
                intent = AssistantIntent.SEND_SMS,
                explicitAction = true,
                target = formatContactTarget(resolvedTarget),
                secondaryData = msg ?: "",
                confidence = 0.98f,
                reason = "Explicit SMS messaging intent and target contact matched"
            )
        }

        return null
    }

    private fun matchReadMessages(clean: String, raw: String): SemanticIntentResult? {
        val lower = clean.lowercase(Locale.ROOT).trim()

        // Negative check: compose or send verbs
        if (lower.contains("bhejo") || lower.contains("likho") || lower.contains("draft") ||
            lower.contains("send") || lower.contains("dial") ||
            lower.contains("भेजो") || lower.contains("लिखो") || lower.contains("ड्राफ्ट")
        ) {
            return null
        }

        val isReadVerb = lower.contains("padho") || lower.contains("sunao") || lower.contains("read") ||
            lower.contains("check karo") || lower.contains("batao") ||
            lower.contains("kya aaya hai") || lower.contains("kya message aaya") ||
            lower.contains("पढ़ो") || lower.contains("सुनाओ") || lower.contains("चेक करो") ||
            lower.contains("बताओ") || lower.contains("क्या मैसेज आया") || lower.contains("क्या आया है")

        val mentionsMessagesOrNotif = lower.contains("message") || lower.contains("messages") ||
            lower.contains("notification") || lower.contains("notifications") || lower.contains("sandesh") ||
            lower.contains("मैसेज") || lower.contains("मैसेजेस") || lower.contains("संदेश") ||
            lower.contains("नोटिफिकेशन") || lower.contains("नोटिफिकेशंस")

        if (!isReadVerb || !mentionsMessagesOrNotif) {
            return null
        }

        val platform = when {
            lower.contains("instagram") || lower.contains("insta") || lower.contains("इंस्टाग्राम") || lower.contains("इंस्टा") -> "Instagram"
            lower.contains("telegram") || lower.contains("tg") || lower.contains("टेलीग्राम") -> "Telegram"
            lower.contains("whatsapp") || lower.contains("wa") || lower.contains("व्हाट्सएप") || lower.contains("व्हाट्सऐप") -> "WhatsApp"
            lower.contains("messenger") || lower.contains("facebook") || lower.contains("मैसेंजर") || lower.contains("फेसबुक") -> "Messenger"
            lower.contains("sms") || lower.contains("एसएमएस") -> "SMS"
            lower.contains("signal") || lower.contains("सिग्नल") -> "Signal"
            else -> null
        }

        return SemanticIntentResult(
            intent = AssistantIntent.READ_MESSAGES,
            explicitAction = true,
            target = platform,
            secondaryData = null,
            confidence = 0.98f,
            reason = "Explicit request to read messages/notifications aloud" + if (platform != null) " for $platform" else ""
        )
    }

    private fun matchMultiAppCompose(clean: String, raw: String): SemanticIntentResult? {
        val lower = clean.lowercase(Locale.ROOT).trim()

        val appKeywords = when {
            lower.contains("instagram") || lower.contains("insta") || lower.contains("इंस्टाग्राम") || lower.contains("इंस्टा") ->
                "Instagram" to "(?:instagram|insta|इंस्टाग्राम|इंस्टा)"
            lower.contains("telegram") || lower.contains("tg") || lower.contains("टेलीग्राम") ->
                "Telegram" to "(?:telegram|tg|टेलीग्राम)"
            lower.contains("messenger") || lower.contains("facebook") || lower.contains("मैसेंजर") || lower.contains("फेसबुक") ->
                "Messenger" to "(?:messenger|facebook|मैसेंजर|फेसबुक)"
            lower.contains("signal") || lower.contains("सिग्नल") ->
                "Signal" to "(?:signal|सिग्नल)"
            else -> null
        } ?: return null

        val (app, appRegex) = appKeywords

        // Pattern 1: "<app> par <target> ko message draft/likho/bhejo [: / ki] <msg>"
        val p1 = Regex("(?:in|on|par|pe|पर|पे|में)?\\s*$appRegex\\s+(?:par|pe|me|पर|पे|में)?\\s*([$TARGET_CHARS]+?)\\s+(?:ko|को)\\s+(?:(?:message|मैसेज|संदेश)\\s+)?(?:draft\\s+karo|likho|bhejo|bhej do|bhejne ke liye chat kholo|ड्राफ्ट\\s+करो|लिखो|भेजो|भेज दो)(?:\\s*(?::|ki|कि|saying|that)?\\s*(.*))?$")
        p1.find(lower)?.let { m1 ->
            val target = m1.groupValues[1].trim()
            val msg = if (m1.groupValues.size > 2) m1.groupValues[2].trim() else ""
            if (isValidContactTarget(target)) {
                return SemanticIntentResult(
                    intent = AssistantIntent.COMPOSE_MESSAGE,
                    explicitAction = true,
                    target = formatContactTarget(target),
                    secondaryData = "$app:::$msg",
                    confidence = 0.98f,
                    reason = "Explicit multi-app message compose request for $app"
                )
            }
        }

        // Pattern 2: "<target> ko <app> [par] message draft/likho/bhejo [: / ki] <msg>"
        val p2 = Regex("^([$TARGET_CHARS]+?)\\s+(?:ko|को)\\s+$appRegex\\s+(?:par|pe|me|पर|पे|में)?\\s*(?:(?:message|मैसेज|संदेश)\\s+)?(?:draft\\s+karo|likho|bhejo|bhej do|ड्राफ्ट\\s+करो|लिखो|भेजो|भेज दो)(?:\\s*(?::|ki|कि|saying|that)?\\s*(.*))?$")
        p2.find(lower)?.let { m2 ->
            val target = m2.groupValues[1].trim()
            val msg = if (m2.groupValues.size > 2) m2.groupValues[2].trim() else ""
            if (isValidContactTarget(target)) {
                return SemanticIntentResult(
                    intent = AssistantIntent.COMPOSE_MESSAGE,
                    explicitAction = true,
                    target = formatContactTarget(target),
                    secondaryData = "$app:::$msg",
                    confidence = 0.98f,
                    reason = "Explicit multi-app message compose request for $app"
                )
            }
        }

        return null
    }

    private fun matchExplainMessage(clean: String, raw: String): SemanticIntentResult? {
        val lower = clean.lowercase(Locale.ROOT).trim()
        if (lower.contains("matlab samjhao") || lower.contains("explain this message") ||
            lower.contains("is message ka matlab") || lower.contains("message explain karo") ||
            lower.contains("ye message samjhao") ||
            lower.contains("मतलब समझाओ") || lower.contains("इस मैसेज का मतलब") ||
            lower.contains("मैसेज एक्सप्लेन करो") || lower.contains("यह मैसेज समझाओ") ||
            lower.contains("ये मैसेज समझाओ")
        ) {
            return SemanticIntentResult(
                intent = AssistantIntent.EXPLAIN_MESSAGE,
                explicitAction = true,
                target = null,
                secondaryData = null,
                confidence = 0.97f,
                reason = "User requested message explanation"
            )
        }
        return null
    }

    private fun matchYouTubeSearch(clean: String, raw: String): SemanticIntentResult? {
        val ytClean = normalizeYouTubeText(clean)
        val hasYt = ytClean.contains("youtube") || Regex("\\byt\\b").containsMatchIn(ytClean) || ytClean.contains("यूट्यूब")
        if (!hasYt) return null

        if (ytClean in listOf(
                "open youtube", "launch youtube", "youtube kholo", "youtube open karo", "start youtube",
                "open yt", "yt kholo", "youtube chalao", "youtube chalu karo",
                "यूट्यूब खोलो", "यूट्यूब खोल दो", "यूट्यूब चलाओ", "यूट्यूब चालू करो"
            )
        ) {
            return null
        }

        var query: String? = null
        val ytGroup = "(?:youtube|yt|यूट्यूब)"
        val ytTrailingVerbs = "(?:search\\s+karo|search\\s+kar\\s+do|search\\s+kar|search|find\\s+karo|find|play\\s+karo|play\\s+kar\\s+do|play|chalao|chala\\s+do|bajaao|bajao|dikhao|dikha\\s+do|nikalo|nikal\\s+do|lagao|laga\\s+do|sunao|suna\\s+do|dhoondho|dhundo|khojo|सर्च\\s+करो|सर्च\\s+कर\\s+दो|सर्च\\s+कर|सर्च|ढूंढो|खोजो|दिखाओ|दिखा\\s+दो|निकालो|निकाल\\s+दो|लगाओ|लगा\\s+दो|चलाओ|चला\\s+दो|सुनाओ|सुना\\s+दो|बजाओ|बजा\\s+दो)"
        val ytLeadingVerbs = "(?:search\\s+(?:for\\s+)?(?:karo\\s+)?|find\\s+|look\\s+up\\s+|play\\s+(?:karo\\s+)?|show\\s+|chalao\\s+|bajaao\\s+|bajao\\s+|dikhao\\s+|nikalo\\s+|lagao\\s+|sunao\\s+|dhoondho\\s+|dhundo\\s+|khojo\\s+|सर्च\\s+करो\\s+|सर्च\\s+|ढूंढो\\s+|खोजो\\s+|दिखाओ\\s+|निकालो\\s+|लगाओ\\s+|चलाओ\\s+|सुनाओ\\s+|बजाओ\\s+)"

        // Compound: "youtube khol ke / kholkar / खोल के search/सर्च [karo] <query>"
        Regex("^$ytGroup\\s+(?:khol\\s+ke|kholkar|khol\\s+kar|खोल\\s+के|खोलकर|खोल\\s+कर)\\s+$ytTrailingVerbs\\s+(.+)$")
            .find(ytClean)?.let { query = it.groupValues[1].trim() }

        // Compound: "youtube khol ke / खोल के <query> search/सर्च/dikhao/chalao"
        if (query.isNullOrBlank()) {
            Regex("^$ytGroup\\s+(?:khol\\s+ke|kholkar|khol\\s+kar|खोल\\s+के|खोलकर|खोल\\s+कर)\\s+(.+?)\\s+$ytTrailingVerbs$")
                .find(ytClean)?.let { query = it.groupValues[1].trim() }
        }

        // English/Hinglish/Devanagari: "search/find/play/dikhao/sunao <query> on/in/par/पर youtube"
        if (query.isNullOrBlank()) {
            Regex("^$ytLeadingVerbs(.+?)\\s+(?:on|in|par|pe|me|mein|पर|पे|में)\\s+$ytGroup$")
                .find(ytClean)?.let { query = it.groupValues[1].trim() }
        }

        // Hinglish/Devanagari: "youtube/यूट्यूब par/pe/me/mein/पर/पे/में <query> search karo/dikhao/nikalo/lagao/sunao/chalao/सर्च करो/दिखाओ"
        if (query.isNullOrBlank()) {
            Regex("^$ytGroup\\s+(?:par|pe|me|mein|पर|पे|में)\\s+(.+?)\\s+$ytTrailingVerbs$")
                .find(ytClean)?.let { query = it.groupValues[1].trim() }
        }

        // Hinglish/Devanagari: "youtube par search karo/play/dikhao/sunao <query>"
        if (query.isNullOrBlank()) {
            Regex("^$ytGroup\\s+(?:(?:par|pe|me|mein|पर|पे|में)\\s+)?$ytTrailingVerbs\\s+(.+)$")
                .find(ytClean)?.let { query = it.groupValues[1].trim() }
        }

        // "<query> youtube par/पर search/play/dikhao/nikalo/lagao/sunao/चलाओ/सर्च करो"
        if (query.isNullOrBlank()) {
            Regex("^(.+?)\\s+$ytGroup\\s+(?:(?:par|pe|me|mein|पर|पे|में)\\s+)?$ytTrailingVerbs$")
                .find(ytClean)?.let { query = it.groupValues[1].trim() }
        }

        // Hinglish/Devanagari direct query: "youtube par/pe/me/mein/on/in <query>" (without needing explicit trailing verb)
        if (query.isNullOrBlank()) {
            Regex("^$ytGroup\\s+(?:par|pe|me|mein|on|in|पर|पे|में)\\s+(.+)$")
                .find(ytClean)?.let {
                    val candidate = it.groupValues[1].trim()
                    if (candidate !in listOf(
                            "kholo", "khol", "khol do", "open", "open karo", "launch", "launch karo",
                            "start", "start karo", "chalu", "chalu karo", "chalao", "खोलो", "खोल दो", "चलाओ"
                        )
                    ) {
                        query = candidate
                    }
                }
        }

        val q = query?.trim()
        if (!q.isNullOrBlank() && q !in listOf("youtube", "yt", "यूट्यूब", "kholo", "खोलो", "open", "launch")) {
            return SemanticIntentResult(
                intent = AssistantIntent.SEARCH_YOUTUBE,
                explicitAction = true,
                target = q,
                secondaryData = null,
                confidence = 0.98f,
                reason = "Explicit YouTube search request for query '$q'"
            )
        }

        return null
    }

    private fun matchEmail(clean: String, raw: String): SemanticIntentResult? {
        if (!clean.contains("email") && !clean.contains("mail") && !clean.contains("gmail") &&
            !clean.contains("ईमेल") && !clean.contains("मेल") && !clean.contains("जीमेल")
        ) return null

        // Extract exact email address from raw so '@' and '.' are preserved
        val emailAddressMatch = Regex("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}").find(raw)
        if (emailAddressMatch != null) {
            val emailAddr = emailAddressMatch.value
            val bodyPart = raw.substringAfter(emailAddr, "").trim()
                .replace(Regex("^(?i)(?:को\\s+(?:ईमेल|मेल|जीमेल)\\s+(?:भेजो|करो|लिखो)\\s*(?:कि\\s+)?|(?:saying|about|with|message|that)\\s+)"), "")
                .trim()
            return SemanticIntentResult(
                intent = AssistantIntent.SEND_EMAIL,
                explicitAction = true,
                target = emailAddr,
                secondaryData = bodyPart,
                confidence = 0.96f,
                reason = "Explicit email dispatch request to '$emailAddr'"
            )
        }

        val p1 = Regex("^(?:send\\s+(?:an?\\s+)?(?:email|mail|gmail)\\s+to|email|mail)\\s+([$TARGET_CHARS@.]+?)(?:\\s+(?:saying|about|with)\\s+(.+))?$")
        p1.find(clean)?.let { m1 ->
            val target = m1.groupValues[1].trim()
            if (isValidContactTarget(target)) {
                return SemanticIntentResult(
                    intent = AssistantIntent.SEND_EMAIL,
                    explicitAction = true,
                    target = target,
                    secondaryData = if (m1.groupValues.size > 2) m1.groupValues[2].trim() else "",
                    confidence = 0.95f,
                    reason = "Explicit email dispatch request to '$target'"
                )
            }
        }

        val devEmail = Regex("^([$TARGET_CHARS]+?)\\s+को\\s+(?:ईमेल|मेल|जीमेल)\\s+(?:भेजो|भेज दो|लिखो|करो)(?:\\s+(?:कि\\s+)?(.+))?$")
        devEmail.find(clean)?.let { m2 ->
            val target = m2.groupValues[1].trim()
            if (isValidContactTarget(target)) {
                return SemanticIntentResult(
                    intent = AssistantIntent.SEND_EMAIL,
                    explicitAction = true,
                    target = formatContactTarget(target),
                    secondaryData = if (m2.groupValues.size > 2) m2.groupValues[2].trim() else "",
                    confidence = 0.94f,
                    reason = "Explicit Devanagari email request to '$target'"
                )
            }
        }

        return null
    }

    private fun matchOpenApp(clean: String, raw: String): SemanticIntentResult? {
        val normalized = clean
            .replace("'", " ")
            .replace("’", " ")
            .replace(Regex("\\s+"), " ")
            .trim()

        val openVerbs = listOf(
            "open ", "launch ", "start ", "kholo ", "khol do ", "open karo ", "open kar do ",
            "chalu karo ", "chalao ", "खोलो ", "खोल दो ", "ओपन करो ", "ओपन कर दो ", "चालू करो ",
            " kholo", " khol", " open karo", " open kar do", " open", " chalao", " chala", " chalu karo", " chalu kar do",
            " launch karo", " start karo",
            " खोलो", " खोल दो", " खोलिए", " खोल देना", " खोल के दो", " खोल कर दिखाओ", " खोल",
            " चलाओ", " चला दो", " चला", " चालू करो", " चालू कर दो", " शुरू करो",
            " ओपन करो", " ओपन कर दो", " ओपन", " लॉन्च करो"
        )
        val hasOpenVerb = openVerbs.any { normalized.startsWith(it) || normalized.endsWith(it) || normalized.contains(it) }
        if (!hasOpenVerb) return null

        // Strip common spoken Hindi/Hinglish/English polite wrappers at edges
        val stripped = normalized
            .replace(Regex("^(?:(?:hey|hi|hello|rafel|राफेल|रफेल|जरा|ज़रा|प्लीज|please|pls|plz|भाई|यार|bro|bhai|yaar|jara|zara|मेरा|मेरी|mera|meri|my)\\s+)+"), "")
            .replace(Regex("(?:\\s+(?:please|pls|plz|bro|bhai|yaar|na|ना|भाई|यार|प्लीज|जरा|ज़रा|जी))+$"), "")
            .trim()

        var appName: String? = null

        // 1. Verb-first: "open WhatsApp", "kholo WhatsApp", "open kar do WhatsApp", "खोलो व्हाट्सऐप"
        Regex("^(?:open kar do|open karo|open|launch karo|launch|start karo|start|khol do|kholo|chalu kar do|chalu karo|chalao|खोल दो|खोलो|खोलिए|ओपन कर दो|ओपन करो|चालू कर दो|चालू करो)\\s+(?:my\\s+|mera\\s+|meri\\s+|मेरा\\s+|मेरी\\s+)?([$TARGET_CHARS]+?)(?:\\s+(?:ko|को))?$")
            .find(stripped)?.let {
                appName = it.groupValues[1].trim()
            }

        // 2. App-first: "WhatsApp kholo", "WhatsApp ko open kar do", "व्हाट्सऐप खोल दो", "WhatsApp खोलिए"
        if (appName == null) {
            Regex("^([$TARGET_CHARS]+?)(?:\\s+(?:ko|को))?\\s+(?:khol do na|khol do|khol dena|khol ke do|khol kar dikhao|kholo na|kholo|khol|chalao|chala do|chala|chalu kar do|chalu karo|open kar do|open karo|open|launch karo|launch|start karo|start|खोल दो ना|खोल कर दिखाओ|खोल के दो|खोल देना|खोल दो|खोलो ना|खोलिए|खोलो|खोल|चलाओ|चला दो|चला|चालू कर दो|चालू करो|शुरू करो|ओपन कर दो|ओपन करो|ओपन|लॉन्च करो)$")
                .find(stripped)?.let {
                    appName = it.groupValues[1].trim()
                }
        }

        val hasWhatsAppMsgCompound = (normalized.contains("whatsapp") || normalized.contains("whatapp") ||
            normalized.contains("watsapp") || normalized.contains("whatsap") || normalized.contains("व्हाट्स")) &&
            listOf("bhejo", "likho", "message", "msg", "send", "भेजो", "लिखो", "मैसेज").any { normalized.contains(it) }
        if (hasWhatsAppMsgCompound) return null

        if (!appName.isNullOrBlank()) {
            val cleanApp = appName!!
                .replace(Regex("(?i)\\bwhat\\s+s\\s+app\\b"), "whatsapp")
                .replace(Regex("(?i)\\bwhats\\s+app\\b"), "whatsapp")
                .replace(Regex("(?i)\\b(?:whatapp|watsapp|whatsap|whtsapp)\\b"), "whatsapp")
                .replace("व्हाट्स ऐप", "व्हाट्सऐप")
                .replace("वॉट्स ऐप", "व्हाट्सऐप")
                .replace("व्हाट्स एप", "व्हाट्सऐप")
                .replace(Regex("(?i)\\b(?:app|application|mera|meri|my|ko)\\b"), " ")
                .replace(Regex("(?:^|\\s)(?:ऐप|एप|मेरा|मेरी|को)(?:\\s|$)"), " ")
                .replace(Regex("(?:^|\\s)(?:ऐप|एप|मेरा|मेरी|को)(?:\\s|$)"), " ")
                .replace(Regex("\\s+"), " ")
                .trim()
                .ifBlank { appName!! }
            if (cleanApp.isNotBlank() && !isGreetingWord(cleanApp)) {
                val canonicalTarget = when (cleanApp.lowercase(Locale.ROOT)) {
                    "whatsapp", "wa", "whats app", "what s app", "whatapp", "watsapp", "whatsap", "whatsapp business",
                    "व्हाट्सएप", "व्हाट्सऐप", "वॉट्सऐप", "वॉट्सएप", "वाट्सएप", "वाट्सऐप",
                    "व्हाट्सअप", "व्हाट्स ऐप", "वॉट्स ऐप", "व्हाट्स एप" -> "WhatsApp"
                    "instagram", "insta", "ig", "इंस्टाग्राम", "इंस्टा", "इन्स्टा" -> "Instagram"
                    "youtube", "you tube", "youtobe", "utube", "youtuve", "yootube", "yt", "यूट्यूब", "यू ट्यूब" -> "YouTube"
                    "telegram", "टेलीग्राम" -> "Telegram"
                    "messenger", "मैसेंजर" -> "Messenger"
                    "settings", "setting", "सेटिंग्स", "सेटिंग" -> "Settings"
                    "phone", "dialer", "call", "caller", "फोन", "फ़ोन", "डायलर" -> "Phone"
                    "camera", "kamera", "कैमरा" -> "Camera"
                    "gallery", "photos", "गैलरी", "फोटो", "फ़ोटो" -> "Gallery"
                    "maps", "google maps", "मैप", "मैप्स", "गूगल मैप्स" -> "Maps"
                    "gmail", "जीमेल" -> "Gmail"
                    "chrome", "क्रोम" -> "Chrome"
                    "calculator", "कैलकुलेटर" -> "Calculator"
                    "spotify", "स्पॉटिफाई" -> "Spotify"
                    "amazon", "अमेज़न", "अमेजन" -> "Amazon"
                    "flipkart", "फ्लिपकार्ट" -> "Flipkart"
                    else -> formatContactTarget(cleanApp)
                }
                return SemanticIntentResult(
                    intent = AssistantIntent.OPEN_APP,
                    explicitAction = true,
                    target = canonicalTarget,
                    secondaryData = null,
                    confidence = 0.97f,
                    reason = "Explicit request to launch app '$cleanApp'"
                )
            }
        }

        return null
    }

    private fun matchDeviceControl(clean: String): SemanticIntentResult? {
        val isTorchUtterance = clean.contains("torch") || clean.contains("flashlight") ||
            clean.contains("टॉर्च") || clean.contains("फ्लैशलाइट") || clean.contains("फ्लैश लाइट")
        if (isTorchUtterance) {
            if (clean in listOf(
                    "turn on torch", "turn on flashlight", "torch on", "flashlight on", "torch jalao", "torch on karo", "torch on kar", "flashlight jalao", "flashlight on karo", "flashlight chalu karo", "torch chalu karo",
                    "टॉर्च जलाओ", "टॉर्च जला दो", "टॉर्च ऑन करो", "टॉर्च चालू करो", "फ्लैशलाइट जलाओ", "फ्लैशलाइट ऑन करो", "फ्लैशलाइट चालू करो", "फ्लैश लाइट जलाओ"
                ) || clean.contains("turn on") || clean.contains(" on") || clean.contains("jalao") || clean.contains("chalu") ||
                clean.contains("जला") || clean.contains("ऑन") || clean.contains("चालू")
            ) {
                return SemanticIntentResult(AssistantIntent.DEVICE_CONTROL, true, "torch_on", null, 0.98f, "Torch ON command")
            }
            if (clean in listOf(
                    "turn off torch", "turn off flashlight", "torch off", "flashlight off", "torch band karo", "torch band kar do", "flashlight band karo", "flashlight off karo",
                    "टॉर्च बंद करो", "टॉर्च बंद कर दो", "टॉर्च ऑफ करो", "फ्लैशलाइट बंद करो", "फ्लैशलाइट ऑफ करो"
                ) || clean.contains("turn off") || clean.contains(" off") || clean.contains("band") ||
                clean.contains("बंद") || clean.contains("ऑफ")
            ) {
                return SemanticIntentResult(AssistantIntent.DEVICE_CONTROL, true, "torch_off", null, 0.98f, "Torch OFF command")
            }
            if (clean.contains("toggle") || clean.contains("switch") || clean.contains("टॉगल") ||
                clean.contains("पलटो") || clean in listOf("flashlight", "torch", "टॉर्च", "फ्लैशलाइट")
            ) {
                return SemanticIntentResult(AssistantIntent.DEVICE_CONTROL, true, "torch_toggle", null, 0.96f, "Torch toggle command")
            }
        }
        if (clean.contains("volume") || clean.contains("awaz") ||
            clean.contains("वॉल्यूम") || clean.contains("आवाज") || clean.contains("आवाज़")
        ) {
            val pctMatch = Regex("\\b(\\d{1,3})\\s*(?:percent|%)?\\b").find(clean)
            if (pctMatch != null && (clean.contains("%") || clean.contains("percent") || clean.contains("kar") || clean.contains("set") || clean.contains("कर"))) {
                val pct = pctMatch.groupValues[1].toIntOrNull()?.coerceIn(0, 100)
                if (pct != null) {
                    return SemanticIntentResult(AssistantIntent.DEVICE_CONTROL, true, "volume_percent", pct.toString(), 0.96f, "Volume percent command ($pct%)")
                }
            }
            val dir = when {
                (clean.contains("mute") || clean.contains("म्यूट")) &&
                    !clean.contains("unmute") && !clean.contains("अनम्यूट") -> "mute"
                clean.contains("unmute") || clean.contains("अनम्यूट") -> "unmute"
                clean.contains("max") || clean.contains("full") || clean.contains("फुल") -> "max"
                clean.contains("down") || clean.contains("kam") || clean.contains("slow") || clean.contains("low") ||
                    clean.contains("decrease") || clean.contains("ghata") ||
                    clean.contains("कम") || clean.contains("धीमी") || clean.contains("घटा") -> "down"
                else -> "up"
            }
            return SemanticIntentResult(AssistantIntent.DEVICE_CONTROL, true, "volume", dir, 0.95f, "Volume adjustment command ($dir)")
        }
        if (clean.contains("brightness") || clean.contains("roshni") || clean.contains("ब्राइटनेस") || clean.contains("रोशनी")) {
            val explicitLevel = Regex("\\b(\\d{1,3})\\b").find(clean)?.groupValues?.get(1)?.toIntOrNull()?.coerceIn(0, 100)
            val levelStr = when {
                explicitLevel != null -> explicitLevel.toString()
                clean.contains("max") || clean.contains("full") || clean.contains("high") ||
                    clean.contains("zyada") || clean.contains("badha") || clean.contains("बढ़ा") || clean.contains("फुल") -> "85"
                clean.contains("low") || clean.contains("kam") || clean.contains("down") ||
                    clean.contains("ghata") || clean.contains("कम") || clean.contains("घटा") -> "25"
                else -> "50"
            }
            return SemanticIntentResult(AssistantIntent.DEVICE_CONTROL, true, "brightness", levelStr, 0.95f, "Brightness control command")
        }
        if (Regex("\\bsim\\b").containsMatchIn(clean) || clean.contains("सिम")) {
            return SemanticIntentResult(AssistantIntent.DEVICE_CONTROL, true, "sim", null, 0.94f, "SIM card info command")
        }
        Regex("^(?:navigate\\s+to|maps\\s+(?:on|me|par|pe)|open\\s+maps\\s+(?:for|to))\\s+(.+)$").find(clean)?.let { m ->
            val dest = m.groupValues[1].trim()
            if (dest.isNotBlank()) {
                return SemanticIntentResult(AssistantIntent.DEVICE_CONTROL, true, "maps", dest, 0.95f, "Maps navigation command")
            }
        }
        Regex("^(.+?)\\s+(?:ka\\s+rasta\\s+batao|ka\\s+rasta\\s+dikhao|का\\s+रास्ता\\s+बताओ|का\\s+रास्ता\\s+दिखाओ)$").find(clean)?.let { m ->
            val dest = m.groupValues[1].trim()
            if (dest.isNotBlank()) {
                return SemanticIntentResult(AssistantIntent.DEVICE_CONTROL, true, "maps", dest, 0.94f, "Maps navigation command")
            }
        }
        Regex("^(?:play|bajaao|bajao)\\s+(.+)$").find(clean)?.let { m ->
            val query = m.groupValues[1].trim()
            if (query.isNotBlank() && !query.contains("store") && !query.contains("game")) {
                return SemanticIntentResult(AssistantIntent.DEVICE_CONTROL, true, "play_media", query, 0.94f, "Play media command")
            }
        }
        Regex("^(.+?)\\s+(?:gaana|song|music|गाना|सॉन्ग|म्यूजिक)\\s+(?:play\\s+karo|bajaao|bajao|chalao|बजाओ|चलाओ|लगाओ|प्ले\\s+करो)$").find(clean)?.let { m ->
            val query = m.groupValues[1].trim()
            if (query.isNotBlank()) {
                return SemanticIntentResult(AssistantIntent.DEVICE_CONTROL, true, "play_media", query, 0.94f, "Play media command")
            }
        }
        if (clean.contains("where am i") || clean.contains("meri location") || clean.contains("location kya hai") ||
            clean.contains("kahan hoon") || clean.contains("मेरी लोकेशन") || clean.contains("लोकेशन क्या है") ||
            clean.contains("लोकेशन बताओ") || clean.contains("मैं कहाँ हूँ") || clean.contains("मैं कहां हूं")
        ) {
            return SemanticIntentResult(AssistantIntent.DEVICE_CONTROL, true, "location", null, 0.95f, "Location inquiry command")
        }
        if (clean.contains("notification panel") || clean.contains("notifications kholo") || clean.contains("notification drawer") ||
            clean.contains("नोटिफिकेशन पैनल") || clean.contains("नोटिफिकेशन खोलो")
        ) {
            return SemanticIntentResult(AssistantIntent.DEVICE_CONTROL, true, "notifications", null, 0.95f, "Notification panel command")
        }
        if (clean.contains("quick settings") || clean.contains("क्विक सेटिंग्स") || clean.contains("क्विक सेटिंग")) {
            return SemanticIntentResult(AssistantIntent.DEVICE_CONTROL, true, "quick_settings", null, 0.95f, "Quick settings command")
        }
        if (clean.startsWith("click ") || clean.startsWith("tap ") ||
            clean.contains(" par click karo") || clean.contains(" par tap karo") ||
            clean.contains(" पर क्लिक करो") || clean.contains(" पर टैप करो")
        ) {
            val clickTarget = when {
                clean.startsWith("click ") -> clean.removePrefix("click ").trim()
                clean.startsWith("tap ") -> clean.removePrefix("tap ").trim()
                clean.contains(" par click karo") -> clean.substringBefore(" par click karo").trim()
                clean.contains(" par tap karo") -> clean.substringBefore(" par tap karo").trim()
                clean.contains(" पर क्लिक करो") -> clean.substringBefore(" पर क्लिक करो").trim()
                clean.contains(" पर टैप करो") -> clean.substringBefore(" पर टैप करो").trim()
                else -> ""
            }
            if (clickTarget.isNotBlank()) {
                return SemanticIntentResult(AssistantIntent.DEVICE_CONTROL, true, "click", clickTarget, 0.92f, "Accessibility click command")
            }
        }
        return null
    }

    private fun matchAccessibilityGesture(clean: String, raw: String = clean): SemanticIntentResult? {
        // 1. Show / Hide Screen Numbers Overlay ("Tap by Number")
        val showNumberPhrases = listOf(
            "show numbers", "show screen numbers", "screen numbers", "show number overlay",
            "numbers dikhao", "number dikhao", "screen par number dikhao", "screen par numbers dikhao",
            "screen numbers on", "numbers on karo", "tap by number", "number mode on",
            "नंबर दिखाओ", "नंबर्स दिखाओ", "स्क्रीन नंबर दिखाओ", "स्क्रीन पर नंबर दिखाओ"
        )
        if (showNumberPhrases.any { clean.contains(it) }) {
            return SemanticIntentResult(
                intent = AssistantIntent.DEVICE_CONTROL,
                explicitAction = true,
                target = "show_numbers",
                secondaryData = null,
                confidence = 0.98f,
                reason = "Explicit Show Screen Numbers (Tap-by-Number) command"
            )
        }

        val hideNumberPhrases = listOf(
            "hide numbers", "hide screen numbers", "clear numbers", "remove numbers",
            "numbers hatao", "number hatao", "numbers band karo", "number band karo",
            "screen numbers off", "numbers off karo", "number mode off",
            "नंबर हटाओ", "नंबर्स हटाओ", "नंबर बंद करो", "स्क्रीन नंबर बंद करो"
        )
        if (hideNumberPhrases.any { clean.contains(it) }) {
            return SemanticIntentResult(
                intent = AssistantIntent.DEVICE_CONTROL,
                explicitAction = true,
                target = "hide_numbers",
                secondaryData = null,
                confidence = 0.98f,
                reason = "Explicit Hide Screen Numbers overlay command"
            )
        }

        // 2. Type into a specific numbered field: "number 3 par hello likho" / "3 par hello type karo" / "type hello in number 3"
        val typeInNumberPatterns = listOf(
            Regex("^(?:number\\s+|नंबर\\s+)?(\\d{1,2})\\s+(?:number\\s+|नंबर\\s+)?(?:par|pe|me|mein|पर|पे|में)\\s+(.+?)\\s+(?:type\\s+karo|type\\s+kar\\s+do|likho|likh\\s+do|टाइप\\s+करो|लिखो|लिख\\s+दो)$"),
            Regex("^(?:type|input|enter|लिखो|टाइप\\s+करो)\\s+(.+?)\\s+(?:in|into|on|at)\\s+(?:number\\s+|field\\s+|box\\s+)?(\\d{1,2})$")
        )
        typeInNumberPatterns[0].find(clean)?.let { m ->
            val num = m.groupValues[1].toIntOrNull()
            val text = m.groupValues[2].trim()
            if (num != null && num > 0 && text.isNotBlank()) {
                return SemanticIntentResult(
                    intent = AssistantIntent.DEVICE_CONTROL,
                    explicitAction = true,
                    target = "type_text",
                    secondaryData = "$num:::$text",
                    confidence = 0.97f,
                    reason = "Explicit type text into numbered screen element #$num"
                )
            }
        }
        typeInNumberPatterns[1].find(clean)?.let { m ->
            val text = m.groupValues[1].trim()
            val num = m.groupValues[2].toIntOrNull()
            if (num != null && num > 0 && text.isNotBlank()) {
                return SemanticIntentResult(
                    intent = AssistantIntent.DEVICE_CONTROL,
                    explicitAction = true,
                    target = "type_text",
                    secondaryData = "$num:::$text",
                    confidence = 0.97f,
                    reason = "Explicit type text into numbered screen element #$num"
                )
            }
        }

        // 3. Tap by Number: "number 3 dabao", "tap number 5", "click 2", "3 number par tap karo", "नंबर 4 दबाओ"
        val tapNumberPatterns = listOf(
            Regex("^(?:tap|click|press|select|open|hit|दबाओ|टैप\\s+करो|क्लिक\\s+करो)\\s+(?:on\\s+)?(?:number\\s+|item\\s+|box\\s+|नंबर\\s+)?(\\d{1,2})$"),
            Regex("^(?:number|item|नंबर)\\s+(\\d{1,2})\\s+(?:par\\s+|pe\\s+|पर\\s+|पे\\s+)?(?:tap|click|press|dabao|daba\\s+do|kholo|tap\\s+karo|click\\s+karo|दबाओ|दबा\\s+दो|टैप\\s+करो|क्लिक\\s+करो|खोलो)$"),
            Regex("^(\\d{1,2})\\s+(?:number\\s+|नंबर\\s+)?(?:par\\s+|pe\\s+|पर\\s+|पे\\s+)?(?:tap|click|press|dabao|daba\\s+do|tap\\s+karo|click\\s+karo|दबाओ|दबा\\s+दो|टैप\\s+करो|क्लिक\\s+करो)$")
        )
        for (rx in tapNumberPatterns) {
            rx.find(clean)?.let { m ->
                val num = m.groupValues[1].toIntOrNull()
                if (num != null && num > 0) {
                    return SemanticIntentResult(
                        intent = AssistantIntent.DEVICE_CONTROL,
                        explicitAction = true,
                        target = "tap_number",
                        secondaryData = num.toString(),
                        confidence = 0.98f,
                        reason = "Explicit Tap-by-Number command for #$num"
                    )
                }
            }
        }

        // 4. Direct On-Screen Type Text (strictly guarded against WhatsApp/SMS/Notes commands)
        val isMessagingOrNote = listOf("whatsapp", "sms", "message", "sandesh", "note", "mail", "email", "व्हाट्सएप", "मैसेज", "नोट")
            .any { clean.contains(it) }
        if (!isMessagingOrNote) {
            val rawTrim = raw.trim()
            val directTypePatterns = listOf(
                Regex("(?i)^(?:type|input\\s+text|type\\s+text|टाइप\\s+करो)\\s+(.+)$"),
                Regex("(?i)^(?:screen\\s+par|स्क्रीन\\s+पर)\\s+(.+?)\\s+(?:type\\s+karo|likho|likh\\s+do|टाइप\\s+करो|लिखो)$"),
                Regex("(?i)^(.+?)\\s+(?:type\\s+karo|type\\s+kar\\s+do|टाइप\\s+करो|टाइप\\s+कर\\s+दो)$")
            )
            for (rx in directTypePatterns) {
                rx.find(rawTrim)?.let { m ->
                    val payload = m.groupValues[1].trim()
                    if (payload.isNotBlank() && payload.length <= 240) {
                        return SemanticIntentResult(
                            intent = AssistantIntent.DEVICE_CONTROL,
                            explicitAction = true,
                            target = "type_text",
                            secondaryData = payload,
                            confidence = 0.95f,
                            reason = "Explicit on-screen text typing command"
                        )
                    }
                }
            }
        }

        // 5. Scroll & Swipe gestures
        val scrollDownPhrases = listOf(
            "scroll down", "neeche scroll", "niche scroll", "scroll neeche", "scroll niche",
            "नीचे स्क्रॉल", "स्क्रॉल डाउन"
        )
        if (scrollDownPhrases.any { clean.contains(it) }) {
            return SemanticIntentResult(
                intent = AssistantIntent.ACCESSIBILITY_GESTURE,
                explicitAction = true,
                target = "scroll_down",
                secondaryData = null,
                confidence = 0.96f,
                reason = "Accessibility scroll down gesture"
            )
        }
        val scrollUpPhrases = listOf(
            "scroll up", "upar scroll", "scroll upar",
            "ऊपर स्क्रॉल", "स्क्रॉल अप"
        )
        if (scrollUpPhrases.any { clean.contains(it) }) {
            return SemanticIntentResult(
                intent = AssistantIntent.ACCESSIBILITY_GESTURE,
                explicitAction = true,
                target = "scroll_up",
                secondaryData = null,
                confidence = 0.96f,
                reason = "Accessibility scroll up gesture"
            )
        }
        val swipeLeftPhrases = listOf("swipe left", "left swipe", "scroll left", "बाएं स्वाइप", "बाईं तरफ स्वाइप")
        if (swipeLeftPhrases.any { clean.contains(it) }) {
            return SemanticIntentResult(
                intent = AssistantIntent.ACCESSIBILITY_GESTURE,
                explicitAction = true,
                target = "scroll_left",
                secondaryData = null,
                confidence = 0.96f,
                reason = "Accessibility swipe left gesture"
            )
        }
        val swipeRightPhrases = listOf("swipe right", "right swipe", "scroll right", "दाएं स्वाइप", "दाईं तरफ स्वाइप")
        if (swipeRightPhrases.any { clean.contains(it) }) {
            return SemanticIntentResult(
                intent = AssistantIntent.ACCESSIBILITY_GESTURE,
                explicitAction = true,
                target = "scroll_right",
                secondaryData = null,
                confidence = 0.96f,
                reason = "Accessibility swipe right gesture"
            )
        }
        if (clean in listOf(
                "go back", "piche jao", "peeche jao", "back jao", "go home", "home screen", "recent apps", "recents kholo",
                "पीछे जाओ", "वापस जाओ", "होम स्क्रीन", "होम पर जाओ", "रीसेंट ऐप्स"
            )
        ) {
            val navAction = when {
                clean.contains("home") || clean.contains("होम") -> "home"
                clean.contains("recent") || clean.contains("रीसेंट") -> "recents"
                else -> "back"
            }
            return SemanticIntentResult(
                intent = AssistantIntent.ACCESSIBILITY_GESTURE,
                explicitAction = true,
                target = navAction,
                secondaryData = null,
                confidence = 0.94f,
                reason = "Accessibility navigation command ($navAction)"
            )
        }
        return null
    }

    private fun matchAlarmAndTimer(clean: String, raw: String): SemanticIntentResult? {
        val hasAlarm = clean.contains("alarm") || clean.contains("अलार्म")
        if (hasAlarm && (
                clean.contains("set") || clean.contains("laga") || clean.contains("lagao") || clean.contains("baje") ||
                    clean.contains("wake") || clean.contains("लगा") || clean.contains("सेट") || clean.contains("बजे")
                )
        ) {
            val parsed = parseAlarmTimeDetails(raw)
            if (parsed == null) {
                return SemanticIntentResult(
                    intent = AssistantIntent.SET_ALARM,
                    explicitAction = true,
                    target = "NEEDS_TIME",
                    secondaryData = null,
                    confidence = 0.92f,
                    reason = "Alarm request is missing explicit time"
                )
            }
            val (hour, minute, ambiguousPeriod) = parsed
            val timeFormatted = String.format(Locale.US, "%02d:%02d", hour, minute)
            return SemanticIntentResult(
                intent = AssistantIntent.SET_ALARM,
                explicitAction = true,
                target = timeFormatted,
                secondaryData = if (ambiguousPeriod) "AMBIGUOUS_PERIOD" else extractAlarmLabel(raw),
                confidence = 0.96f,
                reason = "Explicit alarm scheduling request for $timeFormatted"
            )
        }

        val hasTimer = clean.contains("timer") || clean.contains("टाइमर")
        if (hasTimer) {
            val seconds = parseDurationSeconds(raw)
            return SemanticIntentResult(
                intent = AssistantIntent.SET_TIMER,
                explicitAction = true,
                target = seconds.toString(),
                secondaryData = null,
                confidence = 0.96f,
                reason = "Explicit countdown timer request for ${seconds}s"
            )
        }

        return null
    }

    private fun normalizeHindiDigitsAndNumberWords(input: String): String {
        val devDigitMap = mapOf(
            '०' to '0', '१' to '1', '२' to '2', '३' to '3', '४' to '4',
            '५' to '5', '६' to '6', '७' to '7', '८' to '8', '९' to '9'
        )
        val asciiDigits = buildString(input.length) {
            for (ch in input) {
                append(devDigitMap[ch] ?: ch)
            }
        }
        val wordPairs = listOf(
            Regex("\\b(?:ek|one)\\b|एक") to "1",
            Regex("\\b(?:do|two)\\b|दो") to "2",
            Regex("\\b(?:teen|three)\\b|तीन") to "3",
            Regex("\\b(?:chaar|char|four)\\b|चार") to "4",
            Regex("\\b(?:paanch|panch|five)\\b|पांच|पाँच") to "5",
            Regex("\\b(?:chhe|che|six)\\b|छह|छे") to "6",
            Regex("\\b(?:saat|seven)\\b|सात") to "7",
            Regex("\\b(?:aath|eight)\\b|आठ") to "8",
            Regex("\\b(?:nau|nine)\\b|नौ") to "9",
            Regex("\\b(?:das|ten)\\b|दस") to "10",
            Regex("\\b(?:gyarah|eleven)\\b|ग्यारह") to "11",
            Regex("\\b(?:barah|twelve)\\b|बारह") to "12"
        )
        var out = asciiDigits.lowercase(Locale.ROOT)
        for ((rx, digit) in wordPairs) {
            out = out.replace(rx, digit)
        }
        return out
    }

    private data class ParsedTimeDetails(
        val hour: Int,
        val minute: Int,
        val ambiguousPeriod: Boolean
    )

    private fun parseAlarmTimeDetails(raw: String): ParsedTimeDetails? {
        val lowerRaw = normalizeHindiDigitsAndNumberWords(raw)
        val colonMatch = Regex("\\b(\\d{1,2})\\s*[:.]\\s*(\\d{1,2})\\b").find(lowerRaw)
        var rawHour: Int? = null
        var minute = 0
        if (colonMatch != null) {
            rawHour = colonMatch.groupValues[1].toIntOrNull()?.coerceIn(0, 23)
            minute = colonMatch.groupValues[2].toIntOrNull()?.coerceIn(0, 59) ?: 0
        } else {
            val numMatch = Regex("\\b(\\d{1,2})\\b").find(lowerRaw)
            if (numMatch != null) {
                rawHour = numMatch.groupValues[1].toIntOrNull()?.coerceIn(0, 23)
            }
            if (rawHour != null) {
                if (lowerRaw.contains("sava ") || lowerRaw.contains("सवा ")) minute = 15
                else if (lowerRaw.contains("sadhe ") || lowerRaw.contains("साढ़े ")) minute = 30
                else if (lowerRaw.contains("paune ") || lowerRaw.contains("पौने ")) {
                    rawHour = if (rawHour > 1) rawHour - 1 else 12
                    minute = 45
                }
            }
        }
        if (rawHour == null) return null

        var hour = rawHour
        val isPm = Regex("\\bpm\\b").containsMatchIn(lowerRaw) ||
            lowerRaw.contains("shaam") || lowerRaw.contains("sham") ||
            lowerRaw.contains("raat") || lowerRaw.contains("dopahar") ||
            lowerRaw.contains("evening") || lowerRaw.contains("night") || lowerRaw.contains("afternoon") ||
            lowerRaw.contains("शाम") || lowerRaw.contains("रात") || lowerRaw.contains("दोपहर")
        val isAm = Regex("\\bam\\b").containsMatchIn(lowerRaw) ||
            lowerRaw.contains("subah") || lowerRaw.contains("morning") || lowerRaw.contains("सुबह")

        if (isPm && hour in 1..11) {
            hour += 12
        } else if (isAm && hour == 12) {
            hour = 0
        }

        val ambiguous = !isPm && !isAm && rawHour in 1..12
        return ParsedTimeDetails(hour.coerceIn(0, 23), minute.coerceIn(0, 59), ambiguous)
    }

    private fun extractAlarmLabel(raw: String): String? {
        val m = Regex("(?i)(?:for|labeled|label|called|named|ke liye)\\s+([A-Za-z0-9\\u0900-\\u097F\\s]{2,24})$")
            .find(raw.trim())
        val label = m?.groupValues?.getOrNull(1)?.trim() ?: return null
        val ignored = setOf("morning", "evening", "night", "alarm", "subah", "shaam", "अलार्म")
        return label.takeIf { it.lowercase(Locale.ROOT) !in ignored }
    }

    private fun parseDurationSeconds(rawOrClean: String): Int {
        val normalized = normalizeHindiDigitsAndNumberWords(rawOrClean)
        val numMatch = Regex("\\b(\\d{1,4})\\b").find(normalized)
        val amount = numMatch?.groupValues?.get(1)?.toIntOrNull()?.coerceAtLeast(1) ?: 5
        return when {
            normalized.contains("hour") || normalized.contains("hr") || normalized.contains("ghanta") ||
                normalized.contains("ghante") || normalized.contains("घंटा") || normalized.contains("घंटे") -> amount * 3600
            normalized.contains("second") || normalized.contains("sec") || normalized.contains("सेकंड") -> amount
            else -> amount * 60
        }
    }

    private fun matchReminderAndNotes(clean: String, raw: String): SemanticIntentResult? {
        // 1. Get Notes
        val getNotesPatterns = listOf(
            "show my notes", "get notes", "read my notes", "show notes", "my notes", "list notes",
            "mere notes dikhao", "notes dikhao", "notes padho", "saved notes", "note dikhao",
            "मेरे नोट्स दिखाओ", "नोट्स दिखाओ", "नोट्स पढ़ो", "नोट दिखाओ", "मेरे नोट्स"
        )
        if (getNotesPatterns.any { clean == it || clean.startsWith(it) || clean.contains(it) }) {
            val query = clean
                .replace(Regex("(?:show|get|read|list|mere|saved|dikhao|padho|notes|note|my|for|about|दिखाओ|पढ़ो|मेरे|नोट्स|नोट)"), "")
                .replace(Regex("\\s+"), " ")
                .trim()
            return SemanticIntentResult(
                intent = AssistantIntent.GET_NOTES,
                explicitAction = true,
                target = query,
                secondaryData = null,
                confidence = 0.95f,
                reason = "Explicit request to read saved notes"
            )
        }

        // 2. Save Note
        val saveNoteRegexes = listOf(
            Regex("^(?:save\\s+(?:a\\s+)?note|take\\s+(?:a\\s+)?note|write\\s+(?:a\\s+)?note|note\\s+(?:this\\s+)?down)(?:\\s+(?:that|saying|:))?\\s+(.+)$"),
            Regex("^(?:ek\\s+)?note\\s+(?:save\\s+karo|likho|banao|save\\s+kar\\s+do|note\\s+karo)(?:\\s+(?:ki|:))?\\s+(.+)$"),
            Regex("^(?:एक\\s+)?(?:नोट|नोट्स)\\s+(?:सेव\\s+करो|सेव\\s+कर\\s+दो|लिखो|लिख\\s+दो|बनाओ)(?:\\s+(?:कि|:))?\\s+(.+)$")
        )
        for (regex in saveNoteRegexes) {
            regex.find(clean)?.let { match ->
                val content = match.groupValues.getOrNull(1)?.trim().orEmpty()
                if (content.isNotBlank()) {
                    return SemanticIntentResult(
                        intent = AssistantIntent.SAVE_NOTE,
                        explicitAction = true,
                        target = content,
                        secondaryData = null,
                        confidence = 0.96f,
                        reason = "Explicit note saving request"
                    )
                }
            }
        }
        if (clean.endsWith(" note save karo") || clean.endsWith(" नोट सेव करो") || clean.endsWith(" note likho")) {
            val content = clean
                .removeSuffix(" note save karo")
                .removeSuffix(" नोट सेव करो")
                .removeSuffix(" note likho")
                .trim()
            if (content.isNotBlank()) {
                return SemanticIntentResult(
                    intent = AssistantIntent.SAVE_NOTE,
                    explicitAction = true,
                    target = content,
                    secondaryData = null,
                    confidence = 0.94f,
                    reason = "Explicit note saving request"
                )
            }
        }

        // 3. Set Reminder
        val hasReminderKeyword = clean.contains("remind") || clean.contains("reminder") ||
            clean.contains("yaad dila") || clean.contains("रिमाइंडर") || clean.contains("याद दिला")
        if (hasReminderKeyword) {
            val normalizedForTime = normalizeHindiDigitsAndNumberWords(raw)
            val delayRegex = Regex("(?:in|after)\\s+(\\d{1,4})\\s*(?:min|mins|minute|minutes|hr|hour|hours)|(\\d{1,4})\\s*(?:minute|min|ghante|मिनट|घंटे)\\s*(?:baad|ke baad|बाद)")
            val delayMatch = delayRegex.find(normalizedForTime)
            var delayMinutes: Int? = null
            if (delayMatch != null) {
                val num = (delayMatch.groupValues[1].ifBlank { delayMatch.groupValues[2] }).toIntOrNull()
                if (num != null && num > 0) {
                    val unitStr = delayMatch.value.lowercase(Locale.ROOT)
                    delayMinutes = if (unitStr.contains("hr") || unitStr.contains("hour") || unitStr.contains("ghante") || unitStr.contains("घंटे")) {
                        num * 60
                    } else {
                        num
                    }
                }
            }

            var triggerAtMillis: Long? = null
            if (delayMinutes == null) {
                val parsedClock = parseAlarmTimeDetails(raw)
                if (parsedClock != null && (normalizedForTime.contains("baje") || normalizedForTime.contains("बजे") ||
                        normalizedForTime.contains("at ") || Regex("\\b\\d{1,2}\\s*[:.]\\s*\\d{1,2}\\b").containsMatchIn(normalizedForTime) ||
                        Regex("\\b(?:am|pm)\\b").containsMatchIn(normalizedForTime) ||
                        normalizedForTime.contains("subah") || normalizedForTime.contains("shaam") || normalizedForTime.contains("raat") ||
                        normalizedForTime.contains("सुबह") || normalizedForTime.contains("शाम") || normalizedForTime.contains("रात"))
                ) {
                    val now = System.currentTimeMillis()
                    val cal = java.util.Calendar.getInstance().apply {
                        timeInMillis = now
                        set(java.util.Calendar.HOUR_OF_DAY, parsedClock.hour)
                        set(java.util.Calendar.MINUTE, parsedClock.minute)
                        set(java.util.Calendar.SECOND, 0)
                        set(java.util.Calendar.MILLISECOND, 0)
                    }
                    if (normalizedForTime.contains("kal") || normalizedForTime.contains("tomorrow") || normalizedForTime.contains("कल")) {
                        cal.add(java.util.Calendar.DAY_OF_YEAR, 1)
                    } else if (cal.timeInMillis <= now) {
                        cal.add(java.util.Calendar.DAY_OF_YEAR, 1)
                    }
                    triggerAtMillis = cal.timeInMillis
                }
            }

            var title = clean
                .replace(delayRegex, " ")
                .replace(Regex("\\b(?:remind me to|remind me|set a reminder to|set a reminder for|set reminder to|set reminder|reminder laga do|reminder lagao|reminder set karo|yaad dilana|yaad dila dena|mujhe|baje|subah|shaam|raat|kal|tomorrow|at|am|pm)\\b"), " ")
                .replace(Regex("(?:रिमाइंडर लगाओ|रिमाइंडर सेट करो|मुझे|याद दिलाना|याद दिला देना|याद दिला दो|को|का|बजे|सुबह|शाम|रात|कल)"), " ")
                .replace(Regex("\\b\\d{1,2}(?:[:.]\\d{1,2})?\\b"), " ")
                .replace(Regex("\\s+"), " ")
                .trim()
            if (title.isBlank()) {
                title = raw.trim()
            }
            val meta = when {
                delayMinutes != null -> "delay:$delayMinutes"
                triggerAtMillis != null -> "time:$triggerAtMillis"
                else -> "NEEDS_TIME"
            }
            return SemanticIntentResult(
                intent = AssistantIntent.SET_REMINDER,
                explicitAction = true,
                target = title,
                secondaryData = meta,
                confidence = 0.95f,
                reason = "Explicit scheduled reminder request"
            )
        }

        return null
    }

    private fun matchMemoryCommands(clean: String, raw: String): SemanticIntentResult? {
        val recallPhrases = listOf(
            "kal humne kya baat ki", "kal kya baat hui", "pichli baar humne kya baat ki", "pichli baar kya baat hui",
            "maine kya bataya tha", "maine tumhe kya bataya tha", "what did we talk about", "what did i tell you",
            "tumhe mere baare me kya", "mere baare mein kya yaad", "mere baare me kya yaad",
            "saved memories", "meri saved memory", "kya kya yaad hai", "remember what i told",
            "कल हमने क्या बात की", "कल क्या बात हुई", "पिछली बार हमने क्या बात की",
            "मैंने क्या बताया था", "तुम्हें मेरे बारे में क्या याद है", "क्या क्या याद है"
        )
        if (recallPhrases.any { clean.contains(it) }) {
            val timeHint = when {
                clean.contains("kal") || clean.contains("yesterday") || clean.contains("कल") -> "yesterday"
                clean.contains("aaj") || clean.contains("today") || clean.contains("आज") -> "today"
                clean.contains("week") || clean.contains("hafte") || clean.contains("हफ्ते") -> "week"
                else -> ""
            }
            return SemanticIntentResult(
                intent = AssistantIntent.RECALL_MEMORY,
                explicitAction = true,
                target = raw.trim(),
                secondaryData = timeHint,
                confidence = 0.96f,
                reason = "Explicit memory/history recall question"
            )
        }

        val savePatterns = listOf(
            Regex("^(?:yaad rakhna|yaad rakh lena|yaad rakho|remember that|remember this|remember)(?:\\s+(?:ki|that|:))?\\s+(.+)$"),
            Regex("^(?:याद रखना|याद रख लेना|याद रखो)(?:\\s+(?:कि|:))?\\s+(.+)$")
        )
        for (rx in savePatterns) {
            rx.find(clean)?.let { m ->
                val fact = m.groupValues[1].trim()
                if (fact.length >= 3) {
                    return SemanticIntentResult(
                        intent = AssistantIntent.SAVE_MEMORY,
                        explicitAction = true,
                        target = fact,
                        secondaryData = null,
                        confidence = 0.96f,
                        reason = "Explicit request to remember a personal fact"
                    )
                }
            }
        }
        return null
    }

    internal fun isInformationalHowOrWhatQuestion(userTranscript: String?): Boolean {
        if (userTranscript.isNullOrBlank()) return false
        val lower = Normalizer.normalize(userTranscript.trim(), Normalizer.Form.NFC)
            .lowercase(Locale.ROOT)
            .replace(Regex("[^a-z0-9\\u0900-\\u097F\\s]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        val isHowOrDefinition = listOf(
            "kaise karte", "kaise kare", "kaise set karte", "kaise lagate", "kaise jalate",
            "kaise bhejte", "kaise chalate", "kya hota hai", "how to ", "how do i ",
            "how does ", "what is a ", "what is an ", "what is ",
            "कैसे करते", "कैसे करें", "कैसे सेट करते", "कैसे लगाते", "कैसे जलाते", "कैसे चलाते", "क्या होता है"
        ).any { lower.contains(it) }
        if (!isHowOrDefinition) return false

        val isRealDataQuery = listOf(
            "kya message", "kya aaya", "kya likha", "screen par", "baat ki", "bataya tha",
            "time kya", "location kya", "battery kitni", "storage kitna"
        ).any { lower.contains(it) }
        return !isRealDataQuery
    }

    private fun matchRecentCalls(clean: String): SemanticIntentResult? {
        val recentCallPatterns = listOf(
            "recent call", "recent calls", "call log", "call history", "missed call", "last call",
            "incoming call", "outgoing call", "aakhri call", "akhri call", "kisne call kiya",
            "kiska call aaya", "call aaya tha", "missed calls",
            "मिस्ड कॉल", "कॉल हिस्ट्री", "कॉल लॉग", "रीसेंट कॉल", "आखिरी कॉल", "किसने कॉल किया", "किसका कॉल आया"
        )
        if (recentCallPatterns.none { clean.contains(it) }) return null

        val filter = when {
            clean.contains("miss") || clean.contains("मिस") -> "missed"
            clean.contains("incoming") || clean.contains("आने वाली") || clean.contains("किसने कॉल") || clean.contains("kisne call") || clean.contains("call aaya") -> "incoming"
            clean.contains("outgoing") || clean.contains("जाने वाली") -> "outgoing"
            else -> "all"
        }
        val limit = Regex("\\b(\\d{1,2})\\b").find(clean)?.groupValues?.get(1)?.toIntOrNull()?.coerceIn(1, 20) ?: 5
        return SemanticIntentResult(
            intent = AssistantIntent.RECENT_CALLS,
            explicitAction = true,
            target = filter,
            secondaryData = limit.toString(),
            confidence = 0.96f,
            reason = "Explicit call log query ($filter)"
        )
    }

    private fun matchToggleDeviceSetting(clean: String): SemanticIntentResult? {
        val setting = when {
            clean.contains("dnd") || clean.contains("do not disturb") || clean.contains("डीएनडी") || clean.contains("डू नॉट डिस्टर्ब") -> "dnd"
            clean.contains("silent") || clean.contains("साइलेंट") || clean.contains("रिंगर") -> "silent"
            clean.contains("bluetooth") || clean.contains("ब्लूटूथ") -> "bluetooth"
            clean.contains("wifi") || clean.contains("wi fi") || clean.contains("वाईफाई") || clean.contains("वाई फाई") -> "wifi"
            clean.contains("hotspot") || clean.contains("हॉटस्पॉट") -> "hotspot"
            clean.contains("autorotate") || clean.contains("auto rotate") || clean.contains("ऑटो रोटेट") || clean.contains("रोटेशन") -> "autorotate"
            else -> null
        } ?: return null

        val hasActionVerb = clean.contains("on") || clean.contains("off") || clean.contains("enable") ||
            clean.contains("disable") || clean.contains("turn") || clean.contains("toggle") ||
            clean.contains("karo") || clean.contains("kholo") || clean.contains("band") ||
            clean.contains("chalu") || clean.contains("lagao") || clean.contains("hataye") ||
            clean.contains("ऑन") || clean.contains("ऑफ") || clean.contains("चालू") ||
            clean.contains("बंद") || clean.contains("करो") || clean.contains("लगाओ") || clean.contains("हटाओ")
        if (!hasActionVerb) return null

        val state = if (
            clean.contains("off") || clean.contains("disable") || clean.contains("band") ||
            clean.contains("hatao") || clean.contains("hataye") || clean.contains("unmute") ||
            clean.contains("ऑफ") || clean.contains("बंद") || clean.contains("हटाओ")
        ) "off" else "on"

        return SemanticIntentResult(
            intent = AssistantIntent.TOGGLE_SETTING,
            explicitAction = true,
            target = setting,
            secondaryData = state,
            confidence = 0.96f,
            reason = "Explicit device setting toggle ($setting -> $state)"
        )
    }

    private fun matchMediaControl(clean: String): SemanticIntentResult? {
        val action = when {
            clean in listOf(
                "pause", "pause music", "pause song", "music pause karo", "gaana pause karo", "gaana roko", "music roko",
                "गाना रोको", "गाना पॉज़ करो", "म्यूजिक पॉज़ करो", "म्यूजिक रोको"
            ) || (clean.contains("pause") && (clean.contains("music") || clean.contains("song") || clean.contains("gaana") || clean.contains("media"))) -> "pause"
            clean in listOf(
                "resume", "resume music", "resume song", "play music", "music resume karo", "gaana wapas chalao", "music play karo",
                "गाना फिर चलाओ", "म्यूजिक प्ले करो", "म्यूजिक चलाओ", "रिज्यूम करो"
            ) -> "resume"
            clean in listOf(
                "next song", "next track", "skip song", "agla gaana", "next gaana", "gaana change karo",
                "अगला गाना", "गाना बदलो", "नेक्स्ट सॉन्ग"
            ) -> "next"
            clean in listOf(
                "previous song", "previous track", "pichla gaana", "last song",
                "पिछला गाना", "प्रीवियस सॉन्ग"
            ) -> "previous"
            clean in listOf(
                "stop music", "stop song", "gaana band karo", "music band karo",
                "गाना बंद करो", "म्यूजिक बंद करो"
            ) -> "stop"
            else -> null
        } ?: return null

        return SemanticIntentResult(
            intent = AssistantIntent.MEDIA_CONTROL,
            explicitAction = true,
            target = action,
            secondaryData = null,
            confidence = 0.96f,
            reason = "Explicit media playback control ($action)"
        )
    }

    private fun matchDeviceStatus(clean: String): SemanticIntentResult? {
        val isBatteryQuery = (clean.contains("battery") || clean.contains("बैटरी")) &&
            (clean.contains("status") || clean.contains("level") || clean.contains("percent") ||
                clean.contains("check") || clean.contains("kitni") || clean.contains("kitna") ||
                clean.contains("कितनी") || clean.contains("कितना") || clean.contains("चेक") || clean.contains("स्टेटस"))
        if (isBatteryQuery) {
            return SemanticIntentResult(AssistantIntent.DEVICE_STATUS, true, "battery", null, 0.96f, "Battery status query")
        }

        val isStorageQuery = (clean.contains("storage") || clean.contains("space") || clean.contains("memory") ||
            clean.contains("स्टोरेज") || clean.contains("मेमोरी")) &&
            (clean.contains("status") || clean.contains("check") || clean.contains("free") || clean.contains("kitna") ||
                clean.contains("kitni") || clean.contains("bacha") || clean.contains("khali") ||
                clean.contains("कितना") || clean.contains("कितनी") || clean.contains("खाली") || clean.contains("चेक"))
        if (isStorageQuery) {
            return SemanticIntentResult(AssistantIntent.DEVICE_STATUS, true, "storage", null, 0.96f, "Storage status query")
        }

        val isNetworkQuery = (clean.contains("network") || clean.contains("internet") || clean.contains("wifi") ||
            clean.contains("नेटवर्क") || clean.contains("इंटरनेट")) &&
            (clean.contains("status") || clean.contains("check") || clean.contains("connected") || clean.contains("speed") ||
                clean.contains("चेक") || clean.contains("स्टेटस") || clean.contains("कैसा") || clean.contains("है क्या"))
        if (isNetworkQuery) {
            return SemanticIntentResult(AssistantIntent.DEVICE_STATUS, true, "network", null, 0.95f, "Network status query")
        }

        if (clean in listOf(
                "device status", "phone status", "system status", "check device status",
                "फोन का स्टेटस", "फ़ोन का स्टेटस", "डिवाइस स्टेटस", "फोन स्टेटस बताओ"
            )
        ) {
            return SemanticIntentResult(AssistantIntent.DEVICE_STATUS, true, "all", null, 0.95f, "Device status overview query")
        }
        return null
    }

    private fun formatContactTarget(target: String): String {
        return target.split(Regex("\\s+"))
            .filter { it.isNotBlank() }
            .joinToString(" ") { word ->
                word.replaceFirstChar { c -> if (c.isLowerCase()) c.titlecase(Locale.ROOT) else c.toString() }
            }
    }

    private fun isValidContactTarget(target: String): Boolean {
        val t = target.lowercase(Locale.ROOT).trim()
        if (t.isBlank()) return false
        if (t in listOf(
                "rafel", "me", "myself", "friend", "someone", "there", "kisi ko", "ko", "kripya", "please",
                "call", "phone", "whatsapp", "kholo", "open", "launch", "chalao", "screen",
                "राफेल", "मुझे", "खुद", "किसी को", "को", "कृपया", "कॉल", "फोन", "फ़ोन",
                "व्हाट्सएप", "व्हाट्सऐप", "खोलो", "स्क्रीन", "चलाओ"
            )
        ) {
            return false
        }
        if (isGreetingWord(t)) return false
        return true
    }

    private fun isGreetingWord(word: String): Boolean {
        val w = word.lowercase(Locale.ROOT).trim()
        return w in listOf(
            "hello", "hi", "hey", "namaste", "good", "morning", "afternoon", "evening", "night", "there",
            "नमस्ते", "नमस्कार", "हेलो", "हाय", "हे"
        )
    }

    private fun matchCameraVision(clean: String): SemanticIntentResult? {
        val stopPhrases = listOf(
            "stop camera vision", "camera vision band", "camera vision off", "stop live camera",
            "live camera band", "कैमरा विज़न बंद", "कैमरा विज़न ऑफ", "लाइव कैमरा बंद"
        )
        if (stopPhrases.any { clean.contains(it) }) {
            return SemanticIntentResult(
                intent = AssistantIntent.STOP_CAMERA_VISION,
                explicitAction = true,
                target = null,
                secondaryData = null,
                confidence = 0.98f,
                reason = "Explicit stop camera vision command"
            )
        }
        val startPhrases = listOf(
            "start camera vision", "camera vision chalu", "camera vision start", "camera vision on",
            "live camera vision", "live camera on", "camera se dekho", "कैमरा विज़न चालू",
            "कैमरा विज़न ऑन", "कैमरा से देखो"
        )
        if (startPhrases.any { clean.contains(it) }) {
            return SemanticIntentResult(
                intent = AssistantIntent.START_CAMERA_VISION,
                explicitAction = true,
                target = "live",
                secondaryData = null,
                confidence = 0.98f,
                reason = "Explicit start camera vision command"
            )
        }
        val snapPhrases = listOf(
            "camera snapshot", "capture camera snapshot", "take camera photo", "camera photo dekho",
            "कैमरा स्नैपशॉट", "कैमरा फोटो देखो"
        )
        if (snapPhrases.any { clean.contains(it) }) {
            return SemanticIntentResult(
                intent = AssistantIntent.CAMERA_SNAPSHOT,
                explicitAction = true,
                target = "snapshot",
                secondaryData = null,
                confidence = 0.96f,
                reason = "Explicit camera snapshot command"
            )
        }
        return null
    }

    private fun matchIncomingCallActions(clean: String, raw: String): SemanticIntentResult? {
        val whoCallingPhrases = listOf(
            "who is calling", "kaun call kar raha hai", "kiska call aa raha hai", "kiska phone aa raha hai",
            "incoming call kiska hai", "कौन कॉल कर रहा है", "किसका कॉल आ रहा है"
        )
        if (whoCallingPhrases.any { clean.contains(it) }) {
            return SemanticIntentResult(
                intent = AssistantIntent.ANNOUNCE_INCOMING_CALL,
                explicitAction = true,
                target = null,
                secondaryData = null,
                confidence = 0.97f,
                reason = "Incoming caller announcement query"
            )
        }

        val declinePhrases = listOf(
            "decline call", "reject call", "cut the call", "call cut karo", "call kaat do",
            "call decline karo", "call reject karo", "कॉल काट दो", "कॉल कट करो", "कॉल रिजेक्ट करो"
        )
        val silencePhrases = listOf(
            "silence call", "mute call", "mute ringtone", "call silence karo", "call silent karo",
            "ringtone band karo", "कॉल साइलेंट करो", "कॉल म्यूट करो"
        )
        val hasReplyPrefix = clean.contains("boldo ") || clean.contains("bol do ") ||
            clean.contains("reply ") || clean.contains("बोल दो ")

        val action = when {
            declinePhrases.any { clean.contains(it) } -> "decline"
            silencePhrases.any { clean.contains(it) } -> "silence"
            hasReplyPrefix && (clean.contains("call") || clean.contains("baad me") || clean.contains("later") || clean.contains("कॉल") || clean.contains("बाद में")) -> "reply"
            else -> null
        } ?: return null

        val replyMessage = if (hasReplyPrefix) {
            raw.replace(Regex("(?i)^.*?(?:boldo|bol do|reply|बोल दो)\\s*(?:ki|that|:)?\\s*"), "").trim()
        } else null

        val channel = if (clean.contains("sms") || clean.contains("text")) "sms" else "whatsapp"
        return SemanticIntentResult(
            intent = AssistantIntent.INCOMING_CALL_ACTION,
            explicitAction = true,
            target = action,
            secondaryData = if (!replyMessage.isNullOrBlank()) "$channel:::$replyMessage" else null,
            confidence = 0.95f,
            reason = "Incoming call control action ($action)"
        )
    }

    private fun matchRoutineAndDrivingMode(clean: String): SemanticIntentResult? {
        // Explicit Driving / Bike Mode toggles first
        val isDrivingOrBike = clean.contains("driving mode") || clean.contains("bike mode") ||
            clean.contains("ड्राइविंग मोड") || clean.contains("बाइक मोड")
        if (isDrivingOrBike) {
            val isOff = clean.contains("off") || clean.contains("disable") || clean.contains("band") ||
                clean.contains("बंद") || clean.contains("ऑफ")
            val isOn = clean.contains("on") || clean.contains("enable") || clean.contains("chalu") ||
                clean.contains("start") || clean.contains("चालू") || clean.contains("ऑन") || clean.contains("करो")
            if (isOff || isOn) {
                return SemanticIntentResult(
                    intent = AssistantIntent.SET_DRIVING_MODE,
                    explicitAction = true,
                    target = if (isOff) "off" else "on",
                    secondaryData = null,
                    confidence = 0.97f,
                    reason = "Explicit Driving/Bike mode toggle"
                )
            }
            return SemanticIntentResult(
                intent = AssistantIntent.RUN_ROUTINE,
                explicitAction = true,
                target = "driving_mode",
                secondaryData = null,
                confidence = 0.96f,
                reason = "Driving mode routine trigger"
            )
        }

        if (clean == "good night rafel" || clean == "rafel good night" ||
            clean == "goodnight rafel" || clean == "गुड नाइट राफेल" || clean == "शुभ रात्रि राफेल" ||
            clean.contains("good night routine") || clean.contains("night routine")
        ) {
            return SemanticIntentResult(
                intent = AssistantIntent.RUN_ROUTINE,
                explicitAction = true,
                target = "good_night",
                secondaryData = null,
                confidence = 0.97f,
                reason = "Good Night Rafel multi-action routine"
            )
        }
        if (clean.contains("office mode") || clean.contains("ऑफिस मोड") || clean.contains("office routine")) {
            return SemanticIntentResult(
                intent = AssistantIntent.RUN_ROUTINE,
                explicitAction = true,
                target = "office_mode",
                secondaryData = null,
                confidence = 0.97f,
                reason = "Office Mode multi-action routine"
            )
        }
        if (clean.contains("study mode") || clean.contains("पढ़ाई मोड") || clean.contains("study routine")) {
            return SemanticIntentResult(
                intent = AssistantIntent.RUN_ROUTINE,
                explicitAction = true,
                target = "study_mode",
                secondaryData = null,
                confidence = 0.97f,
                reason = "Study Mode multi-action routine"
            )
        }
        return null
    }

    private fun matchDailyBriefing(clean: String): SemanticIntentResult? {
        if (clean.startsWith("type ") || clean.startsWith("input text ") || clean.startsWith("type text ") ||
            clean.startsWith("screen par ") || clean.endsWith(" type karo") || clean.endsWith(" likho") ||
            clean.startsWith("टाइप ") || clean.endsWith(" टाइप करो") || clean.endsWith(" लिखो")
        ) {
            return null
        }
        val phrases = listOf(
            "good morning", "good morning rafel", "rafel good morning",
            "daily briefing", "morning briefing", "aaj ka briefing", "briefing batao",
            "mera schedule kya hai", "aaj ka schedule", "today schedule", "today s schedule",
            "गुड मॉर्निंग", "शुभ प्रभात", "आज का ब्रीफिंग", "मेरा शेड्यूल क्या है", "आज का शेड्यूल"
        )
        if (phrases.any { clean == it || clean.contains(it) }) {
            return SemanticIntentResult(
                intent = AssistantIntent.DAILY_BRIEFING,
                explicitAction = true,
                target = "today",
                secondaryData = null,
                confidence = 0.97f,
                reason = "Daily morning briefing request"
            )
        }
        return null
    }

    private fun matchDeepLinkAction(clean: String): SemanticIntentResult? {
        // Amazon / Flipkart search
        val shopRegex1 = Regex("^(amazon|flipkart|अमेज़न|अमेजन|फ्लिपकार्ट)\\s+(?:par|pe|me|पर|पे|में)\\s+(.+?)\\s+(?:search\\s+karo|search|dhoondho|kholo|dikhao|खोजो|सर्च\\s+करो|दिखाओ)$")
        shopRegex1.find(clean)?.let { m ->
            val app = normalizeDeepLinkApp(m.groupValues[1])
            val query = m.groupValues[2].trim()
            if (query.isNotBlank()) {
                return SemanticIntentResult(
                    intent = AssistantIntent.DEEP_LINK_ACTION,
                    explicitAction = true,
                    target = app,
                    secondaryData = "search:::$query",
                    confidence = 0.97f,
                    reason = "Deep-link search on $app for '$query'"
                )
            }
        }
        val shopRegex2 = Regex("^(?:search\\s+(?:for\\s+)?|find\\s+)(.+?)\\s+(?:on|in)\\s+(amazon|flipkart|spotify)$")
        shopRegex2.find(clean)?.let { m ->
            val query = m.groupValues[1].trim()
            val app = normalizeDeepLinkApp(m.groupValues[2])
            if (query.isNotBlank()) {
                return SemanticIntentResult(
                    intent = AssistantIntent.DEEP_LINK_ACTION,
                    explicitAction = true,
                    target = app,
                    secondaryData = "search:::$query",
                    confidence = 0.97f,
                    reason = "Deep-link search on $app for '$query'"
                )
            }
        }
        // Spotify play/search
        val spotifyRegex1 = Regex("^(spotify|स्पॉटिफाई)\\s+(?:par|pe|me|पर|पे|में)\\s+(.+?)\\s+(?:play\\s+karo|play|bajao|bajaao|chalao|search\\s+karo|search|बजाओ|चलाओ|सर्च\\s+करो)$")
        spotifyRegex1.find(clean)?.let { m ->
            val query = m.groupValues[2].trim()
            if (query.isNotBlank()) {
                val act = if (clean.contains("search") || clean.contains("सर्च")) "search" else "play"
                return SemanticIntentResult(
                    intent = AssistantIntent.DEEP_LINK_ACTION,
                    explicitAction = true,
                    target = "spotify",
                    secondaryData = "$act:::$query",
                    confidence = 0.97f,
                    reason = "Spotify deep-link $act for '$query'"
                )
            }
        }
        val spotifyRegex2 = Regex("^(?:play|bajao|bajaao)\\s+(.+?)\\s+(?:on|par|in)\\s+spotify$")
        spotifyRegex2.find(clean)?.let { m ->
            val query = m.groupValues[1].trim()
            if (query.isNotBlank()) {
                return SemanticIntentResult(
                    intent = AssistantIntent.DEEP_LINK_ACTION,
                    explicitAction = true,
                    target = "spotify",
                    secondaryData = "play:::$query",
                    confidence = 0.97f,
                    reason = "Spotify deep-link play for '$query'"
                )
            }
        }
        // Maps category search ("maps par nearest petrol pump dikhao", "nearest atm near me")
        val mapsRegex1 = Regex("^(?:maps|google maps|मैप्स)\\s+(?:par|pe|me|पर|पे|में)\\s+(.+?)(?:\\s+(?:dikhao|search\\s+karo|search|batao|खोजो|दिखाओ))?$")
        mapsRegex1.find(clean)?.let { m ->
            val query = m.groupValues[1].trim()
            if (query.isNotBlank()) {
                return SemanticIntentResult(
                    intent = AssistantIntent.DEEP_LINK_ACTION,
                    explicitAction = true,
                    target = "maps",
                    secondaryData = "search:::$query",
                    confidence = 0.96f,
                    reason = "Google Maps deep-link search for '$query'"
                )
            }
        }
        val nearMeRegex = Regex("^(?:find\\s+)?(nearest\\s+.+|.+\\s+near\\s+me|नजदीकी\\s+.+?)(?:\\s+(?:on maps|dikhao|batao|दिखाओ|बताओ))?$")
        nearMeRegex.find(clean)?.let { m ->
            val query = m.groupValues[1].trim()
            if (query.isNotBlank()) {
                return SemanticIntentResult(
                    intent = AssistantIntent.DEEP_LINK_ACTION,
                    explicitAction = true,
                    target = "maps",
                    secondaryData = "search:::$query",
                    confidence = 0.95f,
                    reason = "Nearby Maps search for '$query'"
                )
            }
        }
        return null
    }

    private fun normalizeDeepLinkApp(rawApp: String): String {
        val lower = rawApp.lowercase(Locale.ROOT)
        return when {
            lower.contains("amazon") || lower.contains("अमेज़न") || lower.contains("अमेजन") -> "amazon"
            lower.contains("flipkart") || lower.contains("फ्लिपकार्ट") -> "flipkart"
            lower.contains("spotify") || lower.contains("स्पॉटिफाई") -> "spotify"
            else -> "maps"
        }
    }

    private fun matchClipboard(clean: String, raw: String): SemanticIntentResult? {
        val readPhrases = listOf(
            "clipboard me kya hai", "clipboard mein kya hai", "read clipboard", "clipboard padho",
            "what is in my clipboard", "what is in clipboard", "क्लिपबोर्ड में क्या है", "क्लिपबोर्ड पढ़ो"
        )
        if (readPhrases.any { clean.contains(it) }) {
            return SemanticIntentResult(
                intent = AssistantIntent.READ_CLIPBOARD,
                explicitAction = true,
                target = "read",
                secondaryData = null,
                confidence = 0.97f,
                reason = "Read clipboard text request"
            )
        }
        if ((clean.contains("translate") || clean.contains("ट्रांसलेट") || clean.contains("अनुवाद")) &&
            (clean.contains("clipboard") || clean.contains("क्लिपबोर्ड") || clean.contains("ise ") || clean.contains("इसे ") || clean.contains("copy") || clean.contains("कॉपी"))
        ) {
            val lang = if (clean.contains("hindi") || clean.contains("हिंदी") || clean.contains("हिन्दी")) "hindi" else "english"
            return SemanticIntentResult(
                intent = AssistantIntent.READ_CLIPBOARD,
                explicitAction = true,
                target = "translate:$lang",
                secondaryData = raw.trim(),
                confidence = 0.95f,
                reason = "Translate clipboard text to $lang"
            )
        }
        if ((clean.contains("formal email") || clean.contains("rewrite") || clean.contains("फॉर्मल ईमेल")) &&
            (clean.contains("copy") || clean.contains("clipboard") || clean.contains("क्लिपबोर्ड") || clean.contains("ise ") || clean.contains("इसे ") || clean.contains("कॉपी"))
        ) {
            return SemanticIntentResult(
                intent = AssistantIntent.READ_CLIPBOARD,
                explicitAction = true,
                target = "rewrite_formal_email",
                secondaryData = raw.trim(),
                confidence = 0.95f,
                reason = "Rewrite clipboard text as formal email and copy"
            )
        }
        val copyRegex = Regex("^(?:copy\\s+to\\s+clipboard|clipboard\\s+me\\s+copy\\s+karo|copy)\\s+(.+)$")
        copyRegex.find(clean)?.let { m ->
            val txt = m.groupValues[1].trim()
            if (txt.isNotBlank() && txt.length > 2) {
                return SemanticIntentResult(
                    intent = AssistantIntent.WRITE_CLIPBOARD,
                    explicitAction = true,
                    target = txt,
                    secondaryData = null,
                    confidence = 0.92f,
                    reason = "Explicit copy to clipboard request"
                )
            }
        }
        return null
    }

    private fun matchExpenseTracker(clean: String, raw: String): SemanticIntentResult? {
        val summaryPhrases = listOf(
            "kharch batao", "kharch dikhao", "total kharch", "expense summary", "hisab batao", "hisab dikhao",
            "kitna kharch", "कुल खर्च", "खर्च बताओ", "खर्च दिखाओ", "हिसाब बताओ", "कितना खर्च"
        )
        if (summaryPhrases.any { clean.contains(it) }) {
            val period = ExpenseTracker.normalizePeriod(clean)
            return SemanticIntentResult(
                intent = AssistantIntent.EXPENSE_SUMMARY,
                explicitAction = true,
                target = period,
                secondaryData = null,
                confidence = 0.96f,
                reason = "Expense summary request for period=$period"
            )
        }

        val hasAmount = Regex("""\d+""").containsMatchIn(clean)
        val hasExpenseWord = clean.contains("kharch") || clean.contains("hisab") || clean.contains("expense") ||
            clean.contains("spent") || clean.contains("rupaye") || clean.contains("rupees") ||
            clean.contains("खर्च") || clean.contains("हिसाब") || clean.contains("रुपये") || clean.contains("रुपए")
        if (hasAmount && hasExpenseWord) {
            return SemanticIntentResult(
                intent = AssistantIntent.LOG_EXPENSE,
                explicitAction = true,
                target = raw.trim(),
                secondaryData = null,
                confidence = 0.95f,
                reason = "Explicit expense / hisab logging request"
            )
        }
        return null
    }

    private fun matchEmergencySos(clean: String): SemanticIntentResult? {
        // Strictly reject questions or informational queries about SOS
        val questionGuards = listOf("kya hota", "what is", "meaning", "matlab", "kaise kaam", "क्या होता", "मतलब")
        if (questionGuards.any { clean.contains(it) }) return null

        val explicitSosTriggers = listOf(
            "emergency sos", "send sos", "trigger sos", "sos bhejo", "sos bhej do", "sos alert",
            "emergency alert bhejo", "bachao emergency", "help emergency sos",
            "आपातकालीन एसओएस", "एसओएस भेजो", "इमरजेंसी अलर्ट भेजो", "बचाओ इमरजेंसी"
        )
        if (explicitSosTriggers.any { clean.contains(it) }) {
            return SemanticIntentResult(
                intent = AssistantIntent.TRIGGER_SOS,
                explicitAction = true,
                target = "sos",
                secondaryData = null,
                confidence = 0.99f,
                reason = "Explicit Emergency SOS trigger verified"
            )
        }
        return null
    }

    private fun matchUserRules(clean: String, raw: String): SemanticIntentResult? {
        val listPhrases = listOf(
            "mere rules dikhao", "my rules", "list rules", "list my rules", "saved rules",
            "rules batao", "custom rules dikhao", "मेरे रूल्स दिखाओ", "मेरे नियम बताओ"
        )
        if (listPhrases.any { clean.contains(it) }) {
            return SemanticIntentResult(
                intent = AssistantIntent.LIST_USER_RULES,
                explicitAction = true,
                target = "all",
                secondaryData = null,
                confidence = 0.97f,
                reason = "Explicit request to list custom user rules"
            )
        }

        val deleteRegex = Regex("^(?:delete rule|remove rule|rule delete karo|rule hatao|नियम हटाओ|रूल हटाओ)\\s+(.+)$")
        deleteRegex.find(clean)?.let { m ->
            val target = m.groupValues[1].trim()
            if (target.isNotBlank()) {
                return SemanticIntentResult(
                    intent = AssistantIntent.DELETE_USER_RULE,
                    explicitAction = true,
                    target = target,
                    secondaryData = null,
                    confidence = 0.97f,
                    reason = "Explicit request to delete user rule '$target'"
                )
            }
        }

        val honorificBulao = Regex("^(?:ab se\\s+|hamesha\\s+)?(?:mujhe|मुझे)\\s+(sir|boss|maam|madam|bro|bhaiya|didi|jaan|chief|सर|बॉस|मैडम|भैया|दीदी)\\s+(?:bulao|bolna|bulana|बुलाओ|बोलना)$")
        if (honorificBulao.matches(clean)) {
            return SemanticIntentResult(
                intent = AssistantIntent.SAVE_USER_RULE,
                explicitAction = true,
                target = raw.trim(),
                secondaryData = "style",
                confidence = 0.97f,
                reason = "Explicit user preference rule for honorific addressing"
            )
        }

        val explicitRuleTriggers = listOf(
            "ab se hamesha ", "ab se ", "hamesha ", "rule save karo ", "save rule ", "add rule ",
            "remember this rule ", "always reply ", "always speak ", "always talk ", "always answer ",
            "अब से हमेशा ", "हमेशा ", "रूल सेव करो ", "नियम सेव करो "
        )
        val matchedPrefix = explicitRuleTriggers.firstOrNull { clean.startsWith(it) }
        if (matchedPrefix != null) {
            val remainder = raw.trim()
            val ruleKeywords = listOf(
                "jawab", "reply", "speak", "talk", "answer", "bulao", "bolna", "short", "chhote", "hindi", "english",
                "hinglish", "formal", "casual", "polite", "rule", "नियम", "जवाब", "बोलना", "बुलाओ", "छोटे"
            )
            if (remainder.length >= 6 && (matchedPrefix.contains("rule") || matchedPrefix.contains("नियम") || matchedPrefix.contains("रूल") ||
                    matchedPrefix.startsWith("always ") || matchedPrefix.startsWith("ab se hamesha") ||
                    ruleKeywords.any { clean.contains(it) })
            ) {
                return SemanticIntentResult(
                    intent = AssistantIntent.SAVE_USER_RULE,
                    explicitAction = true,
                    target = remainder,
                    secondaryData = "behavior",
                    confidence = 0.96f,
                    reason = "Explicit custom assistant rule instruction"
                )
            }
        }
        return null
    }

    private fun matchQrAndCameraFlip(clean: String): SemanticIntentResult? {
        val qrPhrases = listOf(
            "scan qr", "qr scan", "qr code scan", "barcode scan", "scan barcode",
            "qr scanner", "qr padho", "क्यूआर स्कैन", "बारकोड स्कैन", "क्यूआर कोड स्कैन"
        )
        if (qrPhrases.any { clean.contains(it) }) {
            return SemanticIntentResult(
                intent = AssistantIntent.SCAN_QR_BARCODE,
                explicitAction = true,
                target = "qr",
                secondaryData = null,
                confidence = 0.98f,
                reason = "Explicit QR/Barcode scan command"
            )
        }

        val flipPhrases = listOf(
            "flip camera", "switch camera", "camera flip", "camera switch", "camera palto",
            "front camera", "selfie camera", "back camera", "rear camera",
            "कैमरा फ्लिप", "कैमरा बदलो", "फ्रंट कैमरा", "बैक कैमरा"
        )
        if (flipPhrases.any { clean.contains(it) }) {
            val side = when {
                clean.contains("front") || clean.contains("selfie") || clean.contains("फ्रंट") -> "front"
                clean.contains("back") || clean.contains("rear") || clean.contains("बैक") -> "back"
                else -> "toggle"
            }
            return SemanticIntentResult(
                intent = AssistantIntent.FLIP_CAMERA,
                explicitAction = true,
                target = side,
                secondaryData = null,
                confidence = 0.97f,
                reason = "Explicit camera lens flip command ($side)"
            )
        }
        return null
    }

    private fun matchMusicVibes(clean: String): SemanticIntentResult? {
        if (clean.contains("alarm") || clean.contains("timer") || clean.contains("reminder") ||
            clean.contains("अलार्म") || clean.contains("टाइमर") || clean.contains("रिमाइंडर")
        ) {
            return null
        }
        val ytNorm = normalizeYouTubeText(clean)
        val hasYt = ytNorm.contains("youtube") || Regex("\\byt\\b").containsMatchIn(ytNorm) || ytNorm.contains("यूट्यूब")
        if (hasYt) {
            return null
        }
        val vibe = MusicVibe.fromQuery(clean) ?: return null
        val musicIndicators = listOf(
            "music", "vibe", "vibes", "songs", "song", "gaane", "gaana", "beats", "playlist",
            "play", "bajao", "bajaao", "chalao", "lagao", "म्यूजिक", "गाने", "गाना", "बजाओ", "चलाओ"
        )
        if (musicIndicators.any { clean.contains(it) } || vibe == MusicVibe.STUDY_BEATS) {
            return SemanticIntentResult(
                intent = AssistantIntent.PLAY_MUSIC_VIBE,
                explicitAction = true,
                target = vibe.id,
                secondaryData = vibe.displayName,
                confidence = 0.96f,
                reason = "Explicit Music Vibe launch command (${vibe.displayName})"
            )
        }
        return null
    }

    private fun matchWhiteboard(clean: String, raw: String): SemanticIntentResult? {
        if (clean.contains("whiteboard") || clean.contains("व्हाइटबोर्ड")) {
            val topic = raw.replace(Regex("(?i)(?:open|show|draw on|explain on|kholo|dikhao|par samjhao|par dikhao|whiteboard|व्हाइटबोर्ड|खोलो|दिखाओ|पर समझाओ)"), "")
                .trim()
                .ifBlank { "Study Whiteboard" }
            return SemanticIntentResult(
                intent = AssistantIntent.SHOW_WHITEBOARD,
                explicitAction = true,
                target = topic,
                secondaryData = raw.trim(),
                confidence = 0.97f,
                reason = "Explicit Study Whiteboard command for '$topic'"
            )
        }
        return null
    }

    private fun matchMacroExecution(clean: String): SemanticIntentResult? {
        if (clean.contains("macro") || clean.contains("playbook") || clean.contains("मैक्रो")) {
            val macroQuery = clean
                .replace(Regex("(?:run|execute|start|chalao|chalu karo|play|macro|playbook|मैक्रो|चलाओ)"), "")
                .trim()
                .ifBlank { clean }
            return SemanticIntentResult(
                intent = AssistantIntent.RUN_MACRO,
                explicitAction = true,
                target = macroQuery,
                secondaryData = null,
                confidence = 0.96f,
                reason = "Explicit UI macro playbook execution request for '$macroQuery'"
            )
        }
        val directMacroAliases = listOf(
            "whatsapp status check", "youtube shorts kholo", "instagram reels kholo", "scroll feed and read"
        )
        val matched = directMacroAliases.firstOrNull { clean.contains(it) }
        if (matched != null) {
            return SemanticIntentResult(
                intent = AssistantIntent.RUN_MACRO,
                explicitAction = true,
                target = matched,
                secondaryData = null,
                confidence = 0.95f,
                reason = "Matched built-in macro '$matched'"
            )
        }
        return null
    }

    private fun matchAutoReplyAndGroupDigest(clean: String, raw: String): SemanticIntentResult? {
        if (clean.contains("auto reply") || clean.contains("autoreply") || clean.contains("ऑटो रिप्लाई")) {
            val mode = when {
                clean.contains("off") || clean.contains("band") || clean.contains("disable") || clean.contains("stop") || clean.contains("बंद") -> "off"
                clean.contains("driving") || clean.contains("drive") || clean.contains("ड्राइविंग") -> "driving"
                clean.contains("busy") || clean.contains("meeting") || clean.contains("बिजी") -> "busy"
                else -> "custom"
            }
            return SemanticIntentResult(
                intent = AssistantIntent.CONFIGURE_AUTO_REPLY,
                explicitAction = true,
                target = mode,
                secondaryData = raw.trim(),
                confidence = 0.97f,
                reason = "Explicit auto-reply configuration ($mode)"
            )
        }

        val groupSummaryPhrases = listOf(
            "group summary", "group digest", "group messages summarize", "summarize group",
            "group me kya chal raha", "group mein kya chal raha", "group chat summary",
            "ग्रुप समरी", "ग्रुप मैसेज समरी", "ग्रुप में क्या चल रहा"
        )
        if (groupSummaryPhrases.any { clean.contains(it) }) {
            val groupName = Regex("(?:for|of|ka|ke)\\s+([a-z0-9\\u0900-\\u097F]+)\\s+group")
                .find(clean)?.groupValues?.getOrNull(1)
            return SemanticIntentResult(
                intent = AssistantIntent.SUMMARIZE_GROUP_MESSAGES,
                explicitAction = true,
                target = groupName,
                secondaryData = null,
                confidence = 0.97f,
                reason = "Explicit group message digest request"
            )
        }
        return null
    }

    private fun matchDailyScheduledTask(clean: String, raw: String): SemanticIntentResult? {
        val hasRecurring = clean.contains("roz ") || clean.contains("har roz") || clean.contains("daily ") ||
            clean.contains("every day") || clean.contains("everyday") || clean.contains("रोज़ ") || clean.contains("रोज ") || clean.contains("हर रोज")
        val timeMatch = Regex("(\\d{1,2})(?:[:.](\\d{2}))?\\s*(am|pm|baje|बजे)?").find(clean)
        if (hasRecurring && timeMatch != null && (clean.contains("briefing") || clean.contains("routine") || clean.contains("task") ||
                clean.contains("remind") || clean.contains("yaad") || clean.contains("schedule") || clean.contains("ब्रीफिंग") || clean.contains("याद"))
        ) {
            var hour = timeMatch.groupValues[1].toIntOrNull() ?: 8
            val minute = timeMatch.groupValues[2].toIntOrNull() ?: 0
            val suffix = timeMatch.groupValues[3].lowercase(Locale.ROOT)
            if ((suffix == "pm" || clean.contains("shaam") || clean.contains("raat") || clean.contains("शाम") || clean.contains("रात")) && hour in 1..11) {
                hour += 12
            } else if (suffix == "am" && hour == 12) {
                hour = 0
            }
            val actionType = when {
                clean.contains("briefing") || clean.contains("ब्रीफिंग") -> "DAILY_BRIEFING"
                clean.contains("good night") || clean.contains("office") || clean.contains("study") -> "ROUTINE"
                else -> "NOTIFICATION"
            }
            return SemanticIntentResult(
                intent = AssistantIntent.SCHEDULE_DAILY_TASK,
                explicitAction = true,
                target = "${hour.coerceIn(0, 23)}:${minute.coerceIn(0, 59)}",
                secondaryData = "$actionType:::${raw.trim()}",
                confidence = 0.96f,
                reason = "Explicit daily recurring scheduled task at $hour:$minute"
            )
        }
        return null
    }

    private fun matchContactLookup(clean: String, raw: String): SemanticIntentResult? {
        val hasCallingVerb = listOf("call", "dial", "ring", "phone lagao", "कॉल", "डायल", "फोन लगाओ").any {
            clean.contains(it)
        }
        val hasMsgVerb = listOf("whatsapp", "sms", "message", "msg", "bhejo", "भेजो", "मैसेज").any {
            clean.contains(it)
        }
        if (hasCallingVerb || hasMsgVerb) return null

        val patterns = listOf(
            Regex("^(.+?)\\s+(?:ka|ki|ke|का|की|के)\\s+(?:phone\\s+number|mobile\\s+number|contact\\s+number|contact|number|फ़ोन\\s+नंबर|फोन\\s+नंबर|मोबाइल\\s+नंबर|नंबर|कॉन्टैक्ट)\\s*(?:batao|bata|nikalo|dikhao|do|kya hai|check karo|search karo|बताओ|बता|निकालो|दिखाओ|क्या है)?$"),
            Regex("^(?:search|find|lookup|look up|check|get|show|batao|nikalo|dikhao)\\s+(?:contact|phone number|number|details of|contact of|for)?\\s*(.+)$"),
            Regex("^(?:कॉन्टैक्ट\\s+ढूंढो|कॉन्टैक्ट\\s+खोजो|कॉन्टैक्ट\\s+बताओ|नंबर\\s+बताओ|नंबर\\s+खोजो)\\s+(.+)$")
        )

        for (pattern in patterns) {
            val match = pattern.find(clean) ?: continue
            val candidate = match.groupValues[1]
                .replace(Regex("(?i)\\b(?:contact|number|phone|mobile|details|detail|of|for|ka|ki|ke|mera|meri|my|please|नंबर|कॉन्टैक्ट)\\b"), " ")
                .replace(Regex("\\s+"), " ")
                .trim()
            if (candidate.isNotBlank() &&
                candidate !in listOf("mere", "mera", "meri", "my", "this", "that", "kya", "क्या") &&
                !isInformationalHowOrWhatQuestion(raw)
            ) {
                return SemanticIntentResult(
                    intent = AssistantIntent.SEARCH_CONTACTS,
                    explicitAction = true,
                    target = candidate,
                    secondaryData = null,
                    confidence = 0.96f,
                    reason = "Explicit contact details lookup for '$candidate'"
                )
            }
        }
        return null
    }

    private fun matchInAppBrowser(clean: String, raw: String): SemanticIntentResult? {
        val urlRegex = Regex("https?://[^\\s]+", RegexOption.IGNORE_CASE)
        val explicitUrl = urlRegex.find(raw)?.value
        if (explicitUrl != null && (clean.contains("open") || clean.contains("kholo") || clean.contains("browser") || clean.contains("खोलो"))) {
            return SemanticIntentResult(
                intent = AssistantIntent.OPEN_IN_BROWSER,
                explicitAction = true,
                target = explicitUrl,
                secondaryData = null,
                confidence = 0.97f,
                reason = "Explicit URL open in In-App Mini Browser"
            )
        }
        val domainRegex = Regex("\\b([a-z0-9-]+\\.(?:com|in|org|net|edu|gov|io|co\\.in|ai)(?:/[^\\s]*)?)\\b", RegexOption.IGNORE_CASE)
        val bareDomain = domainRegex.find(raw)?.groupValues?.getOrNull(1)
        if (bareDomain != null && (clean.contains("open") || clean.contains("kholo") || clean.contains("browser") || clean.contains("website") || clean.contains("खोलो"))) {
            return SemanticIntentResult(
                intent = AssistantIntent.OPEN_IN_BROWSER,
                explicitAction = true,
                target = "https://$bareDomain",
                secondaryData = null,
                confidence = 0.96f,
                reason = "Explicit website domain open in In-App Mini Browser"
            )
        }
        if (clean.contains("mini browser") || clean.contains("in app browser") ||
            ((clean.contains("browser me") || clean.contains("browser mein") || clean.contains("ब्राउज़र में")) &&
                (clean.contains("kholo") || clean.contains("search") || clean.contains("open") || clean.contains("खोलो") || clean.contains("सर्च")))
        ) {
            val query = raw
                .replace(Regex("(?i)(?:mini browser|in app browser|browser me|browser mein|ब्राउज़र में|kholo|open|search karo|search|खोलो|सर्च करो)"), "")
                .trim()
                .ifBlank { "https://www.google.com" }
            return SemanticIntentResult(
                intent = AssistantIntent.OPEN_IN_BROWSER,
                explicitAction = true,
                target = query,
                secondaryData = null,
                confidence = 0.96f,
                reason = "Explicit In-App Mini Browser open request"
            )
        }
        return null
    }

    private fun matchComposioCommand(clean: String, raw: String): SemanticIntentResult? {
        // Never hijack hardware connectivity toggles like "wifi connect" or "bluetooth connect"
        val hardwareToggleWords = listOf("wifi", "wi fi", "bluetooth", "hotspot", "data", "internet", "वाईफाई", "ब्लूटूथ", "हॉटस्पॉट")
        val mentionsComposio = listOf("composio", "compogio", "compozio", "कंपोजियो", "कम्पोजियो", "कंपोगियो")
            .any { clean.contains(it) }
        if (!mentionsComposio && hardwareToggleWords.any { clean.contains(it) }) {
            return null
        }

        val listKeywords = listOf(
            "connected apps", "linked apps", "composio apps", "composio status", "compogio status",
            "kon kon se app connect", "kaun se app connect", "kaun se apps connect",
            "kya kya connect hai", "कौन से ऐप कनेक्ट", "कनेक्टेड ऐप", "कनेक्टेड ऐप्स"
        )
        val hasListVerb = listOf("list", "show", "dikhao", "batao", "status", "check", "दिखाओ", "बताओ")
            .any { clean.contains(it) }
        if (listKeywords.any { clean.contains(it) } || (mentionsComposio && hasListVerb && !listOf("connect ", "link ", "jod", "कनेक्ट ").any { clean.contains(it) })) {
            return SemanticIntentResult(
                intent = AssistantIntent.LIST_COMPOSIO_APPS,
                explicitAction = true,
                target = "composio_status",
                secondaryData = null,
                confidence = 0.97f,
                reason = "Explicit Composio connected apps list/status request"
            )
        }

        val hasConnectVerb = listOf(
            "connect", "canet", "cannect", "link", "integrate", "jod", "jodo",
            "कनेक्ट", "लिंक", "जोड़ो", "जोड़"
        ).any { clean.contains(it) }

        if (!hasConnectVerb) return null

        val allAppsMarkers = listOf(
            "all apps", "sabhi app", "sabhi apps", "sab app", "sab apps", "saare app", "saare apps",
            "sabhi ko", "jitne bhi app", "mobile ke app", "mobile me jitne", "सभी ऐप", "सारे ऐप", "सब ऐप"
        )
        val wantsAll = allAppsMarkers.any { clean.contains(it) }

        // Detect specific app mentioned from the Composio catalog (English, Hinglish, or Devanagari)
        val matchedSpec = com.example.composio.ComposioAppCatalog.TOOLKITS.firstOrNull { spec ->
            spec.aliases.any { alias ->
                val a = alias.lowercase(Locale.ROOT)
                if (a.length <= 2) {
                    Regex("(^|\\s)${Regex.escape(a)}($|\\s)").containsMatchIn(clean)
                } else {
                    clean.contains(a) || raw.lowercase(Locale.ROOT).contains(a)
                }
            }
        }

        if (wantsAll && (mentionsComposio || clean.contains("app") || clean.contains("ऐप"))) {
            return SemanticIntentResult(
                intent = AssistantIntent.CONNECT_COMPOSIO_APP,
                explicitAction = true,
                target = "all",
                secondaryData = null,
                confidence = 0.97f,
                reason = "Explicit Composio connect-all installed apps command"
            )
        }

        if (matchedSpec != null) {
            return SemanticIntentResult(
                intent = AssistantIntent.CONNECT_COMPOSIO_APP,
                explicitAction = true,
                target = matchedSpec.slug,
                secondaryData = matchedSpec.displayName,
                confidence = 0.98f,
                reason = "Explicit Composio connect command for ${matchedSpec.displayName}"
            )
        }

        if (mentionsComposio) {
            return SemanticIntentResult(
                intent = AssistantIntent.CONNECT_COMPOSIO_APP,
                explicitAction = true,
                target = "all",
                secondaryData = null,
                confidence = 0.95f,
                reason = "Explicit Composio connection command"
            )
        }

        return null
    }
}
