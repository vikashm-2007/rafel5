package com.example.tools

import com.example.tools.ToolJsonArgs.safeBoolean
import com.example.tools.ToolJsonArgs.safeString
import kotlinx.serialization.json.JsonObject
import java.util.Locale

data class ToolDecisionResult(
    val userTurnId: String,
    val transcript: String?,
    val toolCallId: String,
    val userIntent: String,
    val requestedTool: String,
    val explicitAction: Boolean,
    val target: String?,
    val confidence: Float,
    val allowed: Boolean,
    val reason: String
)

/**
 * Validates tool execution safety against user semantic intent and current turn identity.
 *
 * Enforces:
 * 1. Default rule: NORMAL CONVERSATION. Tools are exceptional.
 * 2. Authoritative user transcript verification for tool calls (excluding live audio direct turns).
 * 3. Rejects pre-consumed turns and duplicate toolCallId replays while supporting multiple distinct
 *    explicit tool calls within a single compound user turn.
 * 4. Strict 1:1 matching between requested tool and validated intent (English, Hinglish, Devanagari).
 * 5. Default for unknown tools is DENY.
 */
object ToolSafetyGate {

    fun evaluate(
        toolName: String,
        args: JsonObject,
        userTranscript: String?
    ): ToolDecisionResult = evaluate(
        toolName,
        args,
        if (userTranscript != null) UserTurnContext("turn_compat", userTranscript, "call_compat") else null
    )

    fun evaluate(
        toolCallId: String,
        toolName: String,
        args: JsonObject,
        userTranscript: String?
    ): ToolDecisionResult = evaluate(
        toolName,
        args,
        if (userTranscript != null) UserTurnContext("turn_compat", userTranscript, toolCallId) else null
    )

    fun evaluate(
        toolCallId: String,
        toolName: String,
        args: JsonObject,
        turnContext: com.example.voice.UserTurnContext?
    ): ToolDecisionResult = evaluate(
        toolName,
        args,
        turnContext?.let {
            UserTurnContext(
                userTurnId = it.userTurnId.toString(),
                transcript = it.transcript,
                toolCallId = toolCallId
            )
        }
    )

    fun evaluate(
        toolName: String,
        args: JsonObject,
        turnContext: UserTurnContext?
    ): ToolDecisionResult {
        val userTurnId = turnContext?.userTurnId ?: "turn_unknown"
        val rawTranscript = turnContext?.transcript
        val toolCallId = turnContext?.toolCallId ?: ""

        // 1. Mandatory Transcript Verification
        if (rawTranscript.isNullOrBlank()) {
            val isDirectOrLiveAudioTurn = turnContext == null ||
                turnContext.userTurnId == "turn_none" ||
                turnContext.userTurnId.startsWith("turn_live_")
            val nonDestructiveTools = listOf(
                "openApp", "openSettings", "searchYouTube", "openCamera", "openGallery", "showPhotos",
                "searchContacts",
                "getCurrentLocation", "whereAmI", "adjustVolume", "setVolumePercent", "getSimCardInfo",
                "setBrightness", "openMaps", "navigate", "addCalendarEvent", "playMedia",
                "readRecentMessages", "explainMessage", "clearMessageCache",
                "describeScreen", "analyzeScreenContent", "stopScreenShare",
                "toggleTorch", "performAccessibilityAction", "clickTextOnScreen",
                "openNotificationPanel", "openQuickSettings", "confirmPendingAction", "cancelPendingAction",
                "setAlarm", "setTimer", "toggleDeviceSetting", "controlMedia", "getDeviceStatus",
                "saveNote", "getNotes", "setReminder", "readScreenText", "accessibilityGesture", "getRecentCalls",
                "startCameraVision", "stopCameraVision", "captureCameraSnapshot",
                "announceIncomingCall", "handleIncomingCallAction", "setDrivingMode",
                "runRoutine", "getDailyBriefing", "deepLinkAction",
                "readClipboard", "writeClipboard", "logExpense", "getExpenseSummary",
                "saveUserRule", "listUserRules", "deleteUserRule", "runMacro",
                "scanQrBarcode", "flipCamera", "playMusicVibe", "showWhiteboard",
                "scheduleDailyTask", "openInBrowser", "configureAutoReply", "summarizeGroupMessages",
                "connectAppViaComposio", "listConnectedComposioApps", "executeComposioAction",
                "saveMemory", "recallMemory"
            )
            val callingTools = listOf("searchAndCallContact", "sendSms", "sendWhatsAppMessage", "composeMessage", "sendGmail")
            if (isDirectOrLiveAudioTurn && (toolName in nonDestructiveTools || toolName in callingTools)) {
                if (turnContext != null && turnContext.isConsumed) {
                    return ToolDecisionResult(
                        userTurnId = userTurnId,
                        transcript = null,
                        toolCallId = toolCallId,
                        userIntent = "ALREADY_CONSUMED",
                        requestedTool = toolName,
                        explicitAction = false,
                        target = null,
                        confidence = 0f,
                        allowed = false,
                        reason = "Tool request rejected because the current user command could not be verified."
                    )
                }
                if (turnContext != null && turnContext.hasExecutedToolCall(toolCallId)) {
                    return ToolDecisionResult(
                        userTurnId = userTurnId,
                        transcript = null,
                        toolCallId = toolCallId,
                        userIntent = "DUPLICATE_TOOL_CALL",
                        requestedTool = toolName,
                        explicitAction = false,
                        target = null,
                        confidence = 0f,
                        allowed = false,
                        reason = "Tool request rejected because toolCallId '$toolCallId' was already executed."
                    )
                }

                val targetArg = args.safeString(
                    "contactName", "recipient", "name", "query", "phoneNumber", "appName", "packageName", "destination"
                ) ?: "model_target"

                turnContext?.recordToolCallExecuted(toolCallId)
                return ToolDecisionResult(
                    userTurnId = userTurnId,
                    transcript = "AUDIO_RECOGNIZED_BY_MODEL",
                    toolCallId = toolCallId,
                    userIntent = if (toolName in callingTools) "CALL_OR_MESSAGE" else "NON_DESTRUCTIVE_ACTION",
                    requestedTool = toolName,
                    explicitAction = true,
                    target = targetArg,
                    confidence = 0.95f,
                    allowed = true,
                    reason = "Tool authorized directly from Gemini Live audio recognition."
                )
            }

            return ToolDecisionResult(
                userTurnId = userTurnId,
                transcript = null,
                toolCallId = toolCallId,
                userIntent = "UNKNOWN",
                requestedTool = toolName,
                explicitAction = false,
                target = null,
                confidence = 0f,
                allowed = false,
                reason = "Tool request rejected because the current user command could not be verified."
            )
        }

        // 2. Stale / Already-Consumed Turn & Duplicate ToolCallId Protection
        if (turnContext.isConsumed) {
            return ToolDecisionResult(
                userTurnId = userTurnId,
                transcript = rawTranscript,
                toolCallId = toolCallId,
                userIntent = "ALREADY_CONSUMED",
                requestedTool = toolName,
                explicitAction = false,
                target = null,
                confidence = 0f,
                allowed = false,
                reason = "Tool request rejected because the current user command could not be verified."
            )
        }

        if (turnContext.hasExecutedToolCall(toolCallId)) {
            return ToolDecisionResult(
                userTurnId = userTurnId,
                transcript = rawTranscript,
                toolCallId = toolCallId,
                userIntent = "DUPLICATE_TOOL_CALL",
                requestedTool = toolName,
                explicitAction = false,
                target = null,
                confidence = 0f,
                allowed = false,
                reason = "Tool request rejected because toolCallId '$toolCallId' was already executed in this turn."
            )
        }

        // 3. Centralized Intent Classification (whole transcript + compound clauses)
        val semanticResult = AssistantIntentRouter.classifyIntent(rawTranscript)
        val lowerTranscript = rawTranscript.lowercase(Locale.ROOT)
        val clauseResults: List<SemanticIntentResult> =
            if (semanticResult.intent == AssistantIntent.GREETING) {
                emptyList()
            } else {
                rawTranscript.split(Regex("(?i)\\s+(?:aur|and|then|phir|fir|और|फिर)\\s+|\\s*,\\s*"))
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                    .let { clauses ->
                        if (clauses.size > 1) {
                            clauses.map { AssistantIntentRouter.classifyIntent(it) }
                                .filter { it.explicitAction }
                        } else {
                            emptyList()
                        }
                    }
            }

        val allActionIntents = buildList {
            add(semanticResult)
            addAll(clauseResults)
        }

        fun matchingIntent(intent: AssistantIntent): SemanticIntentResult? {
            return allActionIntents.firstOrNull { it.intent == intent }
        }

        val contactTarget = args.safeString("contactName", "recipientEmail", "target")
            ?: semanticResult.target

        val appTarget = args.safeString("appName", "packageName")
            ?: semanticResult.target

        val queryTarget = args.safeString("query")
            ?: semanticResult.target

        val isLiveAudioTurn = userTurnId.startsWith("turn_live_")
        val isExplicitRestTurn = userTurnId.startsWith("text_") || userTurnId.startsWith("voice_fallback_")
        val isBlockedLivePartialTranscript = semanticResult.intent == AssistantIntent.GREETING ||
            semanticResult.intent == AssistantIntent.CANCEL_ACTION ||
            semanticResult.intent == AssistantIntent.STOP_LISTENING ||
            AssistantIntentRouter.isCasualConversationalText(rawTranscript)
        val allowModelNonDestructive = (isLiveAudioTurn || isExplicitRestTurn) &&
            !isBlockedLivePartialTranscript &&
            semanticResult.intent != AssistantIntent.GREETING &&
            semanticResult.intent != AssistantIntent.CAPABILITY_QUERY

        if (AssistantIntentRouter.isInformationalHowOrWhatQuestion(rawTranscript)) {
            return ToolDecisionResult(
                userTurnId = userTurnId,
                transcript = rawTranscript,
                toolCallId = toolCallId,
                userIntent = "QUESTION",
                requestedTool = toolName,
                explicitAction = false,
                target = null,
                confidence = 0.96f,
                allowed = false,
                reason = "Denied: Informational question does not request executing '$toolName'."
            )
        }

        // 4. Strict Intent to Tool Matching (Default: UNKNOWN TOOL = DENY)
        val decision: ToolDecisionResult = when (toolName) {
            "searchContacts" -> {
                val matched = matchingIntent(AssistantIntent.SEARCH_CONTACTS)
                val effectiveQuery = args.safeString("query", "contactName", "name") ?: matched?.target
                val isAllowed = !effectiveQuery.isNullOrBlank() && (
                    matched != null || allowModelNonDestructive ||
                        listOf("contact", "number", "phone", "mobile", "dhundo", "search", "नंबर", "कॉन्टैक्ट")
                            .any { lowerTranscript.contains(it) }
                    )
                ToolDecisionResult(
                    userTurnId = userTurnId,
                    transcript = rawTranscript,
                    toolCallId = toolCallId,
                    userIntent = if (isAllowed) "SEARCH_CONTACTS" else semanticResult.intent.name,
                    requestedTool = toolName,
                    explicitAction = isAllowed,
                    target = effectiveQuery,
                    confidence = if (isAllowed) (matched?.confidence ?: 0.94f) else 0.25f,
                    allowed = isAllowed,
                    reason = if (isAllowed) "Contact lookup verified for '$effectiveQuery'." else "Denied: Requires contact name or digits to search."
                )
            }

            "searchAndCallContact" -> {
                val matched = matchingIntent(AssistantIntent.CALL_CONTACT)
                val isCallIntent = matched != null
                val intentTarget = matched?.target ?: semanticResult.target
                val effectiveTarget = args.safeString("contactName", "recipient", "name", "phoneNumber", "target")
                    ?: intentTarget
                val isValidTarget = !effectiveTarget.isNullOrBlank() &&
                    !effectiveTarget.equals("rafel", ignoreCase = true) &&
                    !effectiveTarget.equals("राफेल", ignoreCase = true) &&
                    !effectiveTarget.equals("me", ignoreCase = true)

                val isCrossScript = intentTarget != null && effectiveTarget != null &&
                    ((hasDevanagari(intentTarget) && hasLatin(effectiveTarget)) ||
                        (hasLatin(intentTarget) && hasDevanagari(effectiveTarget)))
                val isPronounFollowUp = com.example.phone.PhoneControlManager.isFollowUpPronoun(intentTarget) ||
                    com.example.phone.PhoneControlManager.isFollowUpPronoun(effectiveTarget)

                val targetsMatch = intentTarget == null || effectiveTarget == null ||
                    isCrossScript ||
                    isPronounFollowUp ||
                    effectiveTarget.contains(intentTarget, ignoreCase = true) ||
                    intentTarget.contains(effectiveTarget, ignoreCase = true)

                val allowPartialLiveCall = isLiveAudioTurn &&
                    !isBlockedLivePartialTranscript &&
                    semanticResult.intent != AssistantIntent.OPEN_APP
                val isAllowed = (isCallIntent || allowPartialLiveCall) && isValidTarget && targetsMatch
                ToolDecisionResult(
                    userTurnId = userTurnId,
                    transcript = rawTranscript,
                    toolCallId = toolCallId,
                    userIntent = if (isAllowed) "CALL_CONTACT" else semanticResult.intent.name,
                    requestedTool = toolName,
                    explicitAction = isAllowed,
                    target = if (isValidTarget) effectiveTarget else null,
                    confidence = if (isAllowed) (matched?.confidence ?: if (allowPartialLiveCall) 0.90f else semanticResult.confidence) else 0.30f,
                    allowed = isAllowed,
                    reason = if (isAllowed) {
                        if (isCallIntent) "Explicit call action verb and valid contact target verified."
                        else "Authorized from Gemini Live streaming audio turn for contact '$effectiveTarget'."
                    } else "Denied: Requires explicit call action verb (e.g., 'call', 'dial', 'phone', 'कॉल') matching contact '$effectiveTarget'."
                )
            }

            "sendWhatsAppMessage" -> {
                val matched = matchingIntent(AssistantIntent.SEND_WHATSAPP)
                val normalizedWaTranscript = AssistantIntentRouter.normalizeWhatsAppText(lowerTranscript)
                val hasWhatsAppKeyword = listOf(
                    "whatsapp", "व्हाट्सएप", "व्हाट्सऐप", "व्हॉट्सऐप", "व्हॉट्सएप", "वॉट्सऐप", "वाट्सएप", "वाट्सअप", "वट्सअप"
                ).any { normalizedWaTranscript.contains(it) }
                val whatsAppMessagingVerbs = listOf(
                    "message", "msg", "bhejo", "bhej", "karo", "kar do", "send",
                    "likho", "likh", "bol do", "bolo", "text",
                    "मैसेज", "संदेश", "भेजो", "भेज", "करो", "लिखो", "लिख", "बोल", "बोलो"
                )
                val isPureAppLaunch = semanticResult.intent == AssistantIntent.OPEN_APP &&
                    listOf(
                        "message", "msg", "bhejo", "bhej", "send", "likho", "likh", "bol do", "bolo",
                        "मैसेज", "संदेश", "भेजो", "भेज", "लिखो", "लिख", "बोल"
                    ).none { normalizedWaTranscript.contains(it) }
                val hasExplicitWhatsAppMessaging = semanticResult.intent != AssistantIntent.GREETING &&
                    !isPureAppLaunch &&
                    hasWhatsAppKeyword &&
                    whatsAppMessagingVerbs.any { normalizedWaTranscript.contains(it) }
                val isWhatsAppIntent = matched != null || hasExplicitWhatsAppMessaging
                val effectiveTarget = args.safeString("contactName", "recipient", "target")
                    ?: matched?.target
                    ?: semanticResult.target
                val allowPartialLiveWhatsApp = isLiveAudioTurn &&
                    !isBlockedLivePartialTranscript &&
                    !isPureAppLaunch &&
                    !effectiveTarget.isNullOrBlank()
                val isAllowed = (isWhatsAppIntent || allowPartialLiveWhatsApp) && !effectiveTarget.isNullOrBlank()

                ToolDecisionResult(
                    userTurnId = userTurnId,
                    transcript = rawTranscript,
                    toolCallId = toolCallId,
                    userIntent = if (isAllowed) "SEND_WHATSAPP" else semanticResult.intent.name,
                    requestedTool = toolName,
                    explicitAction = isAllowed,
                    target = effectiveTarget,
                    confidence = if (isAllowed) (matched?.confidence ?: if (allowPartialLiveWhatsApp) 0.90f else semanticResult.confidence) else 0.35f,
                    allowed = isAllowed,
                    reason = if (isAllowed) {
                        if (isWhatsAppIntent) "Explicit WhatsApp messaging intent verified for '$effectiveTarget'."
                        else "Authorized from Gemini Live streaming audio turn for WhatsApp target '$effectiveTarget'."
                    } else "Denied: Requires explicit request to send a WhatsApp message."
                )
            }

            "sendSms" -> {
                val matched = matchingIntent(AssistantIntent.SEND_SMS)
                val isSmsIntent = matched != null
                val effectiveTarget = args.safeString("contactName", "target")
                    ?: matched?.target
                    ?: semanticResult.target
                val isPureAppLaunch = semanticResult.intent == AssistantIntent.OPEN_APP &&
                    listOf("sms", "message", "msg", "send", "bhejo", "bhej", "text", "मैसेज", "संदेश", "भेजो")
                        .none { lowerTranscript.contains(it) }
                val allowPartialLiveSms = isLiveAudioTurn &&
                    !isBlockedLivePartialTranscript &&
                    !isPureAppLaunch &&
                    !effectiveTarget.isNullOrBlank()
                val isAllowed = (isSmsIntent || allowPartialLiveSms) && !effectiveTarget.isNullOrBlank()

                ToolDecisionResult(
                    userTurnId = userTurnId,
                    transcript = rawTranscript,
                    toolCallId = toolCallId,
                    userIntent = if (isAllowed) "SEND_SMS" else semanticResult.intent.name,
                    requestedTool = toolName,
                    explicitAction = isAllowed,
                    target = effectiveTarget,
                    confidence = if (isAllowed) (matched?.confidence ?: if (allowPartialLiveSms) 0.90f else semanticResult.confidence) else 0.35f,
                    allowed = isAllowed,
                    reason = if (isAllowed) {
                        if (isSmsIntent) "Explicit SMS messaging intent verified for '$effectiveTarget'."
                        else "Authorized from Gemini Live streaming audio turn for SMS target '$effectiveTarget'."
                    } else "Denied: Requires explicit request to send an SMS message."
                )
            }

            "readRecentMessages" -> {
                val isReadIntent = matchingIntent(AssistantIntent.READ_MESSAGES) != null ||
                    lowerTranscript.contains("padho") ||
                    lowerTranscript.contains("पढ़ो") ||
                    lowerTranscript.contains("messages") ||
                    lowerTranscript.contains("मैसेज") ||
                    lowerTranscript.contains("संदेश") ||
                    lowerTranscript.contains("notification") ||
                    lowerTranscript.contains("नोटिफिकेशन")
                val platformArg = args.safeString("platform") ?: semanticResult.target

                ToolDecisionResult(
                    userTurnId = userTurnId,
                    transcript = rawTranscript,
                    toolCallId = toolCallId,
                    userIntent = if (isReadIntent) "READ_MESSAGES" else semanticResult.intent.name,
                    requestedTool = toolName,
                    explicitAction = isReadIntent,
                    target = platformArg,
                    confidence = if (isReadIntent) semanticResult.confidence else 0.40f,
                    allowed = isReadIntent,
                    reason = if (isReadIntent) "Explicit request to read messages aloud verified."
                    else "Denied: Requires explicit request to read messages or notifications."
                )
            }

            "composeMessage" -> {
                val matched = matchingIntent(AssistantIntent.COMPOSE_MESSAGE)
                    ?: matchingIntent(AssistantIntent.SEND_WHATSAPP)
                    ?: matchingIntent(AssistantIntent.SEND_SMS)
                val effectiveTarget = args.safeString("recipient", "contactName", "target")
                    ?: matched?.target
                    ?: semanticResult.target
                val isPureAppLaunch = semanticResult.intent == AssistantIntent.OPEN_APP &&
                    listOf("message", "msg", "send", "bhejo", "bhej", "likho", "draft", "मैसेज", "संदेश", "भेजो", "लिखो")
                        .none { lowerTranscript.contains(it) }
                val allowPartialLiveCompose = isLiveAudioTurn &&
                    !isBlockedLivePartialTranscript &&
                    !isPureAppLaunch &&
                    !effectiveTarget.isNullOrBlank()
                val isAllowed = (matched != null || allowPartialLiveCompose) && !effectiveTarget.isNullOrBlank()

                ToolDecisionResult(
                    userTurnId = userTurnId,
                    transcript = rawTranscript,
                    toolCallId = toolCallId,
                    userIntent = if (isAllowed) "COMPOSE_MESSAGE" else semanticResult.intent.name,
                    requestedTool = toolName,
                    explicitAction = isAllowed,
                    target = effectiveTarget,
                    confidence = if (isAllowed) (matched?.confidence ?: if (allowPartialLiveCompose) 0.90f else semanticResult.confidence) else 0.35f,
                    allowed = isAllowed,
                    reason = if (isAllowed) {
                        if (matched != null) "Explicit message compose intent verified for '$effectiveTarget'."
                        else "Authorized from Gemini Live streaming audio turn for compose target '$effectiveTarget'."
                    } else "Denied: Requires explicit message drafting request."
                )
            }

            "explainMessage" -> {
                val isExplainIntent = matchingIntent(AssistantIntent.EXPLAIN_MESSAGE) != null ||
                    lowerTranscript.contains("matlab") ||
                    lowerTranscript.contains("explain") ||
                    lowerTranscript.contains("मतलब") ||
                    lowerTranscript.contains("समझाओ")

                ToolDecisionResult(
                    userTurnId = userTurnId,
                    transcript = rawTranscript,
                    toolCallId = toolCallId,
                    userIntent = if (isExplainIntent) "EXPLAIN_MESSAGE" else semanticResult.intent.name,
                    requestedTool = toolName,
                    explicitAction = isExplainIntent,
                    target = null,
                    confidence = if (isExplainIntent) semanticResult.confidence else 0.40f,
                    allowed = isExplainIntent,
                    reason = if (isExplainIntent) "User requested message explanation."
                    else "Denied: Requires request to explain message."
                )
            }

            "clearMessageCache" -> {
                val isClearIntent = lowerTranscript.contains("clear") ||
                    lowerTranscript.contains("क्लियर") ||
                    lowerTranscript.contains("साफ") ||
                    lowerTranscript.contains("साफ़") ||
                    semanticResult.intent == AssistantIntent.CLEAR_MESSAGE_CACHE
                ToolDecisionResult(
                    userTurnId = userTurnId,
                    transcript = rawTranscript,
                    toolCallId = toolCallId,
                    userIntent = if (isClearIntent) "CLEAR_MESSAGE_CACHE" else semanticResult.intent.name,
                    requestedTool = toolName,
                    explicitAction = isClearIntent,
                    target = null,
                    confidence = 0.95f,
                    allowed = isClearIntent,
                    reason = if (isClearIntent) "User requested to clear message notifications cache." else "Denied: Requires clear command."
                )
            }

            "sendGmail" -> {
                val matched = matchingIntent(AssistantIntent.SEND_EMAIL)
                val emailTarget = args.safeString("recipientEmail", "recipient", "contactName")
                    ?: matched?.target ?: contactTarget
                val hasEmailCue = emailTarget?.contains("@") == true ||
                    listOf("mail", "email", "gmail", "ईमेल").any { lowerTranscript.contains(it) }
                val isAllowed = matched != null ||
                    (allowModelNonDestructive && !emailTarget.isNullOrBlank() && hasEmailCue)

                ToolDecisionResult(
                    userTurnId = userTurnId,
                    transcript = rawTranscript,
                    toolCallId = toolCallId,
                    userIntent = if (isAllowed) "SEND_EMAIL" else semanticResult.intent.name,
                    requestedTool = toolName,
                    explicitAction = isAllowed,
                    target = emailTarget,
                    confidence = if (isAllowed) (matched?.confidence ?: 0.90f) else 0.30f,
                    allowed = isAllowed,
                    reason = if (isAllowed) "Explicit email intent verified."
                    else "Denied: Requires explicit email dispatch request."
                )
            }

            "openApp" -> {
                val matchedOpen = matchingIntent(AssistantIntent.OPEN_APP)
                val hasExplicitOpenVerb = lowerTranscript.contains("kholo") ||
                    lowerTranscript.contains("khol") ||
                    lowerTranscript.contains("open") ||
                    lowerTranscript.contains("launch") ||
                    lowerTranscript.contains("start") ||
                    lowerTranscript.contains("chalao") ||
                    lowerTranscript.contains("chala") ||
                    lowerTranscript.contains("chalu") ||
                    lowerTranscript.contains("dikhao") ||
                    lowerTranscript.contains("खोलो") ||
                    lowerTranscript.contains("खोल दो") ||
                    lowerTranscript.contains("खोलिए") ||
                    lowerTranscript.contains("खोल") ||
                    lowerTranscript.contains("खुल") ||
                    lowerTranscript.contains("चलाओ") ||
                    lowerTranscript.contains("चला") ||
                    lowerTranscript.contains("चालू") ||
                    lowerTranscript.contains("ओपन") ||
                    lowerTranscript.contains("दिखाओ") ||
                    lowerTranscript.contains("शुरू") ||
                    lowerTranscript.contains("लॉन्च")
                val effectiveApp = args.safeString("appName", "packageName")
                    ?: matchedOpen?.target
                    ?: appTarget
                val allowPartialLiveOpen = (isLiveAudioTurn || isExplicitRestTurn) &&
                    !isBlockedLivePartialTranscript &&
                    !effectiveApp.isNullOrBlank() &&
                    semanticResult.intent != AssistantIntent.GREETING
                val isAllowed = (matchedOpen != null || (hasExplicitOpenVerb && !effectiveApp.isNullOrBlank()) || allowPartialLiveOpen) &&
                    !effectiveApp.isNullOrBlank()

                ToolDecisionResult(
                    userTurnId = userTurnId,
                    transcript = rawTranscript,
                    toolCallId = toolCallId,
                    userIntent = if (isAllowed) "OPEN_APP" else semanticResult.intent.name,
                    requestedTool = toolName,
                    explicitAction = isAllowed,
                    target = effectiveApp,
                    confidence = if (isAllowed) (matchedOpen?.confidence ?: if (allowPartialLiveOpen) 0.90f else semanticResult.confidence) else 0.35f,
                    allowed = isAllowed,
                    reason = if (isAllowed) {
                        if (matchedOpen != null || hasExplicitOpenVerb) "Explicit app launch verb verified for '$effectiveApp'."
                        else "Authorized from Gemini Live streaming audio turn to open '$effectiveApp'."
                    } else "Denied: Requires explicit open verb ('open', 'launch', 'kholo', 'खोलो')."
                )
            }

            "searchYouTube" -> {
                val matchedYt = matchingIntent(AssistantIntent.SEARCH_YOUTUBE)
                val normalizedYtTranscript = AssistantIntentRouter.normalizeYouTubeText(lowerTranscript)
                val hasYtKeyword = normalizedYtTranscript.contains("youtube") ||
                    Regex("\\byt\\b").containsMatchIn(normalizedYtTranscript) ||
                    normalizedYtTranscript.contains("यूट्यूब")
                val ytActionVerbs = listOf(
                    "search", "find", "play", "chalao", "bajaao", "bajao", "dikhao", "nikalo",
                    "lagao", "sunao", "dhoondho", "dhundo", "khojo", "खोल के search",
                    "सर्च", "ढूंढो", "खोजो", "दिखाओ", "निकालो", "लगाओ", "चलाओ", "सुनाओ", "बजाओ"
                )
                val isPureYtAppOpen = semanticResult.intent == AssistantIntent.OPEN_APP &&
                    ytActionVerbs.none { normalizedYtTranscript.contains(it) }
                val hasDirectYtQueryPreposition = Regex("(?:youtube|yt|यूट्यूब)\\s+(?:par|pe|me|mein|on|in|पर|पे|में)\\s+(.+)")
                    .find(normalizedYtTranscript)
                    ?.let { match ->
                        val candidate = match.groupValues[1].trim()
                        candidate !in listOf(
                            "kholo", "khol", "khol do", "open", "open karo", "launch", "launch karo",
                            "start", "start karo", "chalu", "chalu karo", "chalao", "खोलो", "खोल दो", "चलाओ"
                        )
                    } == true
                val hasCompoundYtSearch = semanticResult.intent != AssistantIntent.GREETING &&
                    !isPureYtAppOpen &&
                    hasYtKeyword &&
                    (ytActionVerbs.any { normalizedYtTranscript.contains(it) } || hasDirectYtQueryPreposition)
                val effectiveQuery = args.safeString("query") ?: matchedYt?.target ?: queryTarget
                val allowPartialLiveYt = (isLiveAudioTurn || isExplicitRestTurn) &&
                    !isBlockedLivePartialTranscript &&
                    !isPureYtAppOpen &&
                    !effectiveQuery.isNullOrBlank()
                val isAllowed = (matchedYt != null || hasCompoundYtSearch || allowPartialLiveYt) && !effectiveQuery.isNullOrBlank()

                ToolDecisionResult(
                    userTurnId = userTurnId,
                    transcript = rawTranscript,
                    toolCallId = toolCallId,
                    userIntent = if (isAllowed) "SEARCH_YOUTUBE" else semanticResult.intent.name,
                    requestedTool = toolName,
                    explicitAction = isAllowed,
                    target = effectiveQuery,
                    confidence = if (isAllowed) (matchedYt?.confidence ?: if (allowPartialLiveYt) 0.90f else 0.92f) else 0.40f,
                    allowed = isAllowed,
                    reason = if (isAllowed) {
                        if (matchedYt != null || hasCompoundYtSearch) "Explicit YouTube search intent verified for query '$effectiveQuery'."
                        else "Authorized from Gemini Live streaming audio turn for YouTube query '$effectiveQuery'."
                    } else "Denied: Requires explicit request to search or play on YouTube."
                )
            }

            "confirmPendingAction" -> {
                val hasPending = com.example.phone.PhoneControlManager.pendingActionFlow.value != null
                val isShortConfirmWord = hasPending && lowerTranscript.trim() in setOf(
                    "ok", "okay", "haan", "han", "yes", "confirm", "kar do", "kardo",
                    "haan kar do", "haan kardo", "han kar do", "theek hai kar do",
                    "ok kar do", "okay kar do", "haan bhej do", "haan laga do",
                    "theek hai", "thik hai", "bhej do", "laga do", "हां", "हाँ", "ठीक है", "कर दो", "हाँ कर दो"
                )
                val isAllowed = semanticResult.intent == AssistantIntent.CONFIRM_ACTION || isShortConfirmWord
                ToolDecisionResult(
                    userTurnId = userTurnId,
                    transcript = rawTranscript,
                    toolCallId = toolCallId,
                    userIntent = if (isAllowed) "CONFIRM_ACTION" else semanticResult.intent.name,
                    requestedTool = toolName,
                    explicitAction = isAllowed,
                    target = null,
                    confidence = 0.95f,
                    allowed = isAllowed,
                    reason = if (isAllowed) "User confirmed pending action." else "Denied confirmation: User did not say confirm/yes."
                )
            }

            "cancelPendingAction" -> {
                val isAllowed = semanticResult.intent == AssistantIntent.CANCEL_ACTION
                ToolDecisionResult(
                    userTurnId = userTurnId,
                    transcript = rawTranscript,
                    toolCallId = toolCallId,
                    userIntent = if (isAllowed) "CANCEL_ACTION" else semanticResult.intent.name,
                    requestedTool = toolName,
                    explicitAction = isAllowed,
                    target = null,
                    confidence = 0.95f,
                    allowed = isAllowed,
                    reason = if (isAllowed) "User cancelled pending action." else "Denied cancel: User did not say cancel/no."
                )
            }

            "toggleTorch" -> {
                val matchedDev = matchingIntent(AssistantIntent.DEVICE_CONTROL)
                val isTorch = (matchedDev?.target?.contains("torch") == true) ||
                    lowerTranscript.contains("torch") ||
                    lowerTranscript.contains("flashlight") ||
                    lowerTranscript.contains("flash") ||
                    lowerTranscript.contains("light") ||
                    lowerTranscript.contains("टॉर्च") ||
                    lowerTranscript.contains("फ्लैशलाइट") ||
                    allowModelNonDestructive
                ToolDecisionResult(
                    userTurnId = userTurnId,
                    transcript = rawTranscript,
                    toolCallId = toolCallId,
                    userIntent = if (isTorch) "DEVICE_CONTROL" else semanticResult.intent.name,
                    requestedTool = toolName,
                    explicitAction = isTorch,
                    target = "torch",
                    confidence = if (isTorch) 0.95f else 0.20f,
                    allowed = isTorch,
                    reason = if (isTorch) "Explicit torch control command verified." else "Denied: Requires explicit torch/flashlight command."
                )
            }

            "adjustVolume", "setVolumePercent" -> {
                val matchedDev = matchingIntent(AssistantIntent.DEVICE_CONTROL)
                val isVolume = (matchedDev?.target?.contains("volume") == true) ||
                    lowerTranscript.contains("volume") ||
                    lowerTranscript.contains("awaz") ||
                    lowerTranscript.contains("sound") ||
                    lowerTranscript.contains("वॉल्यूम") ||
                    lowerTranscript.contains("आवाज") ||
                    lowerTranscript.contains("आवाज़") ||
                    allowModelNonDestructive
                ToolDecisionResult(
                    userTurnId = userTurnId,
                    transcript = rawTranscript,
                    toolCallId = toolCallId,
                    userIntent = if (isVolume) "DEVICE_CONTROL" else semanticResult.intent.name,
                    requestedTool = toolName,
                    explicitAction = isVolume,
                    target = "volume",
                    confidence = if (isVolume) 0.95f else 0.20f,
                    allowed = isVolume,
                    reason = if (isVolume) "Explicit volume control command verified." else "Denied: Requires explicit volume command."
                )
            }

            "getCurrentLocation", "whereAmI" -> {
                val matchedDev = matchingIntent(AssistantIntent.DEVICE_CONTROL)
                val isLoc = (matchedDev?.target == "location") ||
                    lowerTranscript.contains("location") ||
                    lowerTranscript.contains("where am i") ||
                    lowerTranscript.contains("लोकेशन") ||
                    lowerTranscript.contains("कहाँ") ||
                    lowerTranscript.contains("कहां") ||
                    allowModelNonDestructive
                ToolDecisionResult(
                    userTurnId = userTurnId,
                    transcript = rawTranscript,
                    toolCallId = toolCallId,
                    userIntent = if (isLoc) "DEVICE_CONTROL" else semanticResult.intent.name,
                    requestedTool = toolName,
                    explicitAction = isLoc,
                    target = "location",
                    confidence = if (isLoc) 0.95f else 0.20f,
                    allowed = isLoc,
                    reason = if (isLoc) "Explicit location query verified." else "Denied: Requires explicit location inquiry."
                )
            }

            "openSettings" -> {
                val matchedOpen = matchingIntent(AssistantIntent.OPEN_APP)
                val isSettings = (matchedOpen?.target?.contains("setting", ignoreCase = true) == true) ||
                    ((matchingIntent(AssistantIntent.DEVICE_CONTROL) != null || matchedOpen != null) &&
                        (lowerTranscript.contains("setting") || lowerTranscript.contains("सेटिंग"))) ||
                    allowModelNonDestructive
                ToolDecisionResult(
                    userTurnId = userTurnId,
                    transcript = rawTranscript,
                    toolCallId = toolCallId,
                    userIntent = if (isSettings) "OPEN_SETTINGS" else semanticResult.intent.name,
                    requestedTool = toolName,
                    explicitAction = isSettings,
                    target = "settings",
                    confidence = if (isSettings) 0.95f else 0.20f,
                    allowed = isSettings,
                    reason = if (isSettings) "Explicit settings request verified." else "Denied: Requires explicit settings command."
                )
            }

            "openCamera" -> {
                val matchedOpen = matchingIntent(AssistantIntent.OPEN_APP)
                val isCamera = (matchedOpen?.target?.contains("camera", ignoreCase = true) == true) ||
                    lowerTranscript.contains("camera") ||
                    lowerTranscript.contains("kamera") ||
                    lowerTranscript.contains("कैमरा") ||
                    allowModelNonDestructive
                ToolDecisionResult(
                    userTurnId = userTurnId,
                    transcript = rawTranscript,
                    toolCallId = toolCallId,
                    userIntent = if (isCamera) "OPEN_CAMERA" else semanticResult.intent.name,
                    requestedTool = toolName,
                    explicitAction = isCamera,
                    target = "camera",
                    confidence = if (isCamera) 0.95f else 0.20f,
                    allowed = isCamera,
                    reason = if (isCamera) "Explicit camera launch command verified." else "Denied: Requires explicit camera command."
                )
            }

            "openGallery", "showPhotos" -> {
                val matchedOpen = matchingIntent(AssistantIntent.OPEN_APP)
                val isGallery = (matchedOpen?.target?.contains("gallery", ignoreCase = true) == true ||
                    matchedOpen?.target?.contains("photo", ignoreCase = true) == true) ||
                    lowerTranscript.contains("gallery") ||
                    lowerTranscript.contains("photos") ||
                    lowerTranscript.contains("गैलरी") ||
                    lowerTranscript.contains("फोटो") ||
                    lowerTranscript.contains("फ़ोटो") ||
                    allowModelNonDestructive
                ToolDecisionResult(
                    userTurnId = userTurnId,
                    transcript = rawTranscript,
                    toolCallId = toolCallId,
                    userIntent = if (isGallery) "OPEN_GALLERY" else semanticResult.intent.name,
                    requestedTool = toolName,
                    explicitAction = isGallery,
                    target = "gallery",
                    confidence = if (isGallery) 0.95f else 0.20f,
                    allowed = isGallery,
                    reason = if (isGallery) "Explicit gallery launch command verified." else "Denied: Requires explicit gallery command."
                )
            }

            "describeScreen", "analyzeScreenContent" -> {
                val isScreen = matchingIntent(AssistantIntent.DESCRIBE_SCREEN) != null ||
                    matchingIntent(AssistantIntent.SCREEN_SHARE) != null ||
                    lowerTranscript.contains("screen") ||
                    lowerTranscript.contains("स्क्रीन") ||
                    allowModelNonDestructive
                ToolDecisionResult(
                    userTurnId = userTurnId,
                    transcript = rawTranscript,
                    toolCallId = toolCallId,
                    userIntent = if (isScreen) "DESCRIBE_SCREEN" else semanticResult.intent.name,
                    requestedTool = toolName,
                    explicitAction = isScreen,
                    target = "screen",
                    confidence = if (isScreen) 0.98f else 0.20f,
                    allowed = isScreen,
                    reason = if (isScreen) "Screen visual understanding command verified." else "Denied: Requires screen context command."
                )
            }

            "stopScreenShare" -> {
                val isStopScreen = matchingIntent(AssistantIntent.STOP_SCREEN_SHARE) != null ||
                    ((lowerTranscript.contains("stop") || lowerTranscript.contains("band") ||
                        lowerTranscript.contains("रोको") || lowerTranscript.contains("बंद")) &&
                        (lowerTranscript.contains("screen") || lowerTranscript.contains("स्क्रीन"))) ||
                    allowModelNonDestructive
                ToolDecisionResult(
                    userTurnId = userTurnId,
                    transcript = rawTranscript,
                    toolCallId = toolCallId,
                    userIntent = if (isStopScreen) "STOP_SCREEN_SHARE" else semanticResult.intent.name,
                    requestedTool = toolName,
                    explicitAction = isStopScreen,
                    target = "screen",
                    confidence = if (isStopScreen) 0.98f else 0.20f,
                    allowed = isStopScreen,
                    reason = if (isStopScreen) "Stop screen sharing command verified." else "Denied: Requires stop screen share command."
                )
            }

            "clickTextOnScreen", "performAccessibilityAction", "openNotificationPanel", "openQuickSettings",
            "showScreenNumbers", "hideScreenNumbers", "tapScreenNumber", "tapByNumber", "typeTextOnScreen", "typeText" -> {
                val isAction = matchingIntent(AssistantIntent.DEVICE_CONTROL) != null ||
                    matchingIntent(AssistantIntent.ACCESSIBILITY_GESTURE) != null ||
                    allowModelNonDestructive ||
                    listOf(
                        "notification", "quick setting", "tap", "click", "press", "dabao",
                        "number", "numbers", "type", "likho", "back", "home", "recents",
                        "scroll", "swipe", "नोटिफिकेशन", "क्लिक", "टैप", "दबाओ", "नंबर", "टाइप", "लिखो", "स्वाइप"
                    ).any { lowerTranscript.contains(it) }
                ToolDecisionResult(
                    userTurnId = userTurnId,
                    transcript = rawTranscript,
                    toolCallId = toolCallId,
                    userIntent = if (isAction) "DEVICE_CONTROL" else semanticResult.intent.name,
                    requestedTool = toolName,
                    explicitAction = isAction,
                    target = args.safeString("targetText", "text", "actionType") ?: toolName,
                    confidence = if (isAction) 0.90f else 0.20f,
                    allowed = isAction,
                    reason = if (isAction) "Explicit accessibility device action verified." else "Denied: Requires explicit accessibility action."
                )
            }

            "setBrightness" -> {
                val isBrightness = matchingIntent(AssistantIntent.DEVICE_CONTROL)?.target == "brightness" ||
                    lowerTranscript.contains("brightness") ||
                    lowerTranscript.contains("roshni") ||
                    lowerTranscript.contains("ब्राइटनेस") ||
                    lowerTranscript.contains("रोशनी") ||
                    allowModelNonDestructive
                ToolDecisionResult(
                    userTurnId = userTurnId,
                    transcript = rawTranscript,
                    toolCallId = toolCallId,
                    userIntent = if (isBrightness) "DEVICE_CONTROL" else semanticResult.intent.name,
                    requestedTool = toolName,
                    explicitAction = isBrightness,
                    target = "brightness",
                    confidence = if (isBrightness) 0.95f else 0.20f,
                    allowed = isBrightness,
                    reason = if (isBrightness) "Explicit brightness command verified." else "Denied: Requires explicit brightness command."
                )
            }

            "getSimCardInfo" -> {
                val isSimOrCall = matchingIntent(AssistantIntent.CALL_CONTACT) != null ||
                    matchingIntent(AssistantIntent.DEVICE_CONTROL) != null ||
                    lowerTranscript.contains("sim") ||
                    lowerTranscript.contains("सिम") ||
                    allowModelNonDestructive
                ToolDecisionResult(
                    userTurnId = userTurnId,
                    transcript = rawTranscript,
                    toolCallId = toolCallId,
                    userIntent = if (isSimOrCall) "DEVICE_CONTROL" else semanticResult.intent.name,
                    requestedTool = toolName,
                    explicitAction = isSimOrCall,
                    target = "sim",
                    confidence = if (isSimOrCall) 0.95f else 0.20f,
                    allowed = isSimOrCall,
                    reason = if (isSimOrCall) "SIM card info query verified." else "Denied: Requires call or SIM info command."
                )
            }

            "openMaps", "navigate" -> {
                val destArg = args.safeString("destination") ?: semanticResult.target
                val isMaps = !destArg.isNullOrBlank() && (
                    allowModelNonDestructive ||
                        lowerTranscript.contains("map") ||
                        lowerTranscript.contains("navigate") ||
                        lowerTranscript.contains("direction") ||
                        lowerTranscript.contains("rasta") ||
                        lowerTranscript.contains("मैप") ||
                        lowerTranscript.contains("रास्ता") ||
                        lowerTranscript.contains("नेविगेट") ||
                        matchingIntent(AssistantIntent.OPEN_APP) != null ||
                        matchingIntent(AssistantIntent.DEVICE_CONTROL) != null
                    )
                ToolDecisionResult(
                    userTurnId = userTurnId,
                    transcript = rawTranscript,
                    toolCallId = toolCallId,
                    userIntent = if (isMaps) "OPEN_MAPS" else semanticResult.intent.name,
                    requestedTool = toolName,
                    explicitAction = isMaps,
                    target = destArg,
                    confidence = if (isMaps) 0.95f else 0.20f,
                    allowed = isMaps,
                    reason = if (isMaps) "Navigation/Maps request verified for '$destArg'." else "Denied: Requires explicit navigation or maps request."
                )
            }

            "addCalendarEvent" -> {
                val titleArg = args.safeString("title") ?: semanticResult.target
                val isCalendar = !titleArg.isNullOrBlank() && (
                    allowModelNonDestructive ||
                        lowerTranscript.contains("calendar") ||
                        lowerTranscript.contains("schedule") ||
                        lowerTranscript.contains("event") ||
                        lowerTranscript.contains("reminder") ||
                        lowerTranscript.contains("meeting") ||
                        lowerTranscript.contains("कैलेंडर") ||
                        lowerTranscript.contains("मीटिंग") ||
                        lowerTranscript.contains("रिमाइंडर")
                    )
                ToolDecisionResult(
                    userTurnId = userTurnId,
                    transcript = rawTranscript,
                    toolCallId = toolCallId,
                    userIntent = if (isCalendar) "ADD_CALENDAR_EVENT" else semanticResult.intent.name,
                    requestedTool = toolName,
                    explicitAction = isCalendar,
                    target = titleArg,
                    confidence = if (isCalendar) 0.95f else 0.20f,
                    allowed = isCalendar,
                    reason = if (isCalendar) "Calendar event request verified for '$titleArg'." else "Denied: Requires explicit calendar/schedule request."
                )
            }

            "playMedia" -> {
                val qArg = args.safeString("query") ?: semanticResult.target
                val isPlay = !qArg.isNullOrBlank() && (
                    allowModelNonDestructive ||
                        matchingIntent(AssistantIntent.SEARCH_YOUTUBE) != null ||
                        lowerTranscript.contains("play") ||
                        lowerTranscript.contains("bajaao") ||
                        lowerTranscript.contains("chalao") ||
                        lowerTranscript.contains("song") ||
                        lowerTranscript.contains("gaana") ||
                        lowerTranscript.contains("बजाओ") ||
                        lowerTranscript.contains("चलाओ") ||
                        lowerTranscript.contains("गाना") ||
                        lowerTranscript.contains("गाने") ||
                        lowerTranscript.contains("सॉन्ग")
                    )
                ToolDecisionResult(
                    userTurnId = userTurnId,
                    transcript = rawTranscript,
                    toolCallId = toolCallId,
                    userIntent = if (isPlay) "PLAY_MEDIA" else semanticResult.intent.name,
                    requestedTool = toolName,
                    explicitAction = isPlay,
                    target = qArg,
                    confidence = if (isPlay) 0.95f else 0.20f,
                    allowed = isPlay,
                    reason = if (isPlay) "Media playback request verified for '$qArg'." else "Denied: Requires explicit media playback request."
                )
            }

            "setAlarm" -> {
                val matched = matchingIntent(AssistantIntent.SET_ALARM)
                val isAllowed = matched != null ||
                    allowModelNonDestructive ||
                    lowerTranscript.contains("alarm") ||
                    lowerTranscript.contains("अलार्म")
                ToolDecisionResult(
                    userTurnId = userTurnId,
                    transcript = rawTranscript,
                    toolCallId = toolCallId,
                    userIntent = if (isAllowed) "SET_ALARM" else semanticResult.intent.name,
                    requestedTool = toolName,
                    explicitAction = isAllowed,
                    target = matched?.target ?: args.safeString("hour"),
                    confidence = if (isAllowed) 0.95f else 0.20f,
                    allowed = isAllowed,
                    reason = if (isAllowed) "Explicit alarm command verified." else "Denied: Requires explicit alarm command."
                )
            }

            "setTimer" -> {
                val matched = matchingIntent(AssistantIntent.SET_TIMER)
                val isAllowed = matched != null ||
                    allowModelNonDestructive ||
                    lowerTranscript.contains("timer") ||
                    lowerTranscript.contains("टाइमर")
                ToolDecisionResult(
                    userTurnId = userTurnId,
                    transcript = rawTranscript,
                    toolCallId = toolCallId,
                    userIntent = if (isAllowed) "SET_TIMER" else semanticResult.intent.name,
                    requestedTool = toolName,
                    explicitAction = isAllowed,
                    target = matched?.target ?: args.safeString("seconds"),
                    confidence = if (isAllowed) 0.95f else 0.20f,
                    allowed = isAllowed,
                    reason = if (isAllowed) "Explicit timer command verified." else "Denied: Requires explicit timer command."
                )
            }

            "toggleDeviceSetting" -> {
                val matched = matchingIntent(AssistantIntent.TOGGLE_SETTING)
                val settingArg = args.safeString("setting") ?: matched?.target
                val isAllowed = matched != null || (allowModelNonDestructive && !settingArg.isNullOrBlank()) || (
                    !settingArg.isNullOrBlank() && listOf(
                        "dnd", "silent", "bluetooth", "wifi", "hotspot", "autorotate",
                        "डीएनडी", "साइलेंट", "ब्लूटूथ", "वाईफाई", "हॉटस्पॉट", "रोटेट"
                    ).any { lowerTranscript.contains(it) }
                )
                ToolDecisionResult(
                    userTurnId = userTurnId,
                    transcript = rawTranscript,
                    toolCallId = toolCallId,
                    userIntent = if (isAllowed) "TOGGLE_SETTING" else semanticResult.intent.name,
                    requestedTool = toolName,
                    explicitAction = isAllowed,
                    target = settingArg,
                    confidence = if (isAllowed) 0.95f else 0.20f,
                    allowed = isAllowed,
                    reason = if (isAllowed) "Explicit device setting toggle verified." else "Denied: Requires explicit setting toggle request."
                )
            }

            "controlMedia" -> {
                val matched = matchingIntent(AssistantIntent.MEDIA_CONTROL)
                val actionArg = args.safeString("action") ?: matched?.target
                val isAllowed = matched != null || (allowModelNonDestructive && !actionArg.isNullOrBlank()) || (
                    !actionArg.isNullOrBlank() && listOf(
                        "pause", "resume", "next", "previous", "stop", "play",
                        "पॉज़", "रोको", "अगला", "पिछला", "बंद", "चलाओ"
                    ).any { lowerTranscript.contains(it) }
                )
                ToolDecisionResult(
                    userTurnId = userTurnId,
                    transcript = rawTranscript,
                    toolCallId = toolCallId,
                    userIntent = if (isAllowed) "MEDIA_CONTROL" else semanticResult.intent.name,
                    requestedTool = toolName,
                    explicitAction = isAllowed,
                    target = actionArg,
                    confidence = if (isAllowed) 0.95f else 0.20f,
                    allowed = isAllowed,
                    reason = if (isAllowed) "Explicit media playback control verified." else "Denied: Requires explicit media control command."
                )
            }

            "getDeviceStatus" -> {
                val matched = matchingIntent(AssistantIntent.DEVICE_STATUS)
                val isAllowed = matched != null || allowModelNonDestructive || listOf(
                    "battery", "storage", "network", "device status", "phone status",
                    "बैटरी", "स्टोरेज", "नेटवर्क", "स्टेटस"
                ).any { lowerTranscript.contains(it) }
                ToolDecisionResult(
                    userTurnId = userTurnId,
                    transcript = rawTranscript,
                    toolCallId = toolCallId,
                    userIntent = if (isAllowed) "DEVICE_STATUS" else semanticResult.intent.name,
                    requestedTool = toolName,
                    explicitAction = isAllowed,
                    target = args.safeString("type") ?: matched?.target ?: "all",
                    confidence = if (isAllowed) 0.95f else 0.20f,
                    allowed = isAllowed,
                    reason = if (isAllowed) "Device status inquiry verified." else "Denied: Requires device status query."
                )
            }

            "saveNote" -> {
                val matched = matchingIntent(AssistantIntent.SAVE_NOTE)
                val contentArg = args.safeString("content") ?: matched?.target
                val isAllowed = !contentArg.isNullOrBlank() && (
                    matched != null || allowModelNonDestructive || lowerTranscript.contains("note") || lowerTranscript.contains("नोट")
                    )
                ToolDecisionResult(
                    userTurnId = userTurnId,
                    transcript = rawTranscript,
                    toolCallId = toolCallId,
                    userIntent = if (isAllowed) "SAVE_NOTE" else semanticResult.intent.name,
                    requestedTool = toolName,
                    explicitAction = isAllowed,
                    target = contentArg,
                    confidence = if (isAllowed) 0.95f else 0.20f,
                    allowed = isAllowed,
                    reason = if (isAllowed) "Explicit note saving request verified." else "Denied: Requires explicit note save command."
                )
            }

            "getNotes" -> {
                val matched = matchingIntent(AssistantIntent.GET_NOTES)
                val isAllowed = matched != null ||
                    allowModelNonDestructive ||
                    lowerTranscript.contains("notes") ||
                    lowerTranscript.contains("note") ||
                    lowerTranscript.contains("नोट्स") ||
                    lowerTranscript.contains("नोट")
                ToolDecisionResult(
                    userTurnId = userTurnId,
                    transcript = rawTranscript,
                    toolCallId = toolCallId,
                    userIntent = if (isAllowed) "GET_NOTES" else semanticResult.intent.name,
                    requestedTool = toolName,
                    explicitAction = isAllowed,
                    target = args.safeString("query") ?: matched?.target,
                    confidence = if (isAllowed) 0.95f else 0.20f,
                    allowed = isAllowed,
                    reason = if (isAllowed) "Explicit notes retrieval request verified." else "Denied: Requires explicit notes lookup command."
                )
            }

            "setReminder" -> {
                val matched = matchingIntent(AssistantIntent.SET_REMINDER)
                val titleArg = args.safeString("title") ?: matched?.target
                val isAllowed = !titleArg.isNullOrBlank() && (
                    matched != null ||
                        allowModelNonDestructive ||
                        lowerTranscript.contains("remind") ||
                        lowerTranscript.contains("reminder") ||
                        lowerTranscript.contains("yaad") ||
                        lowerTranscript.contains("रिमाइंडर") ||
                        lowerTranscript.contains("याद")
                    )
                ToolDecisionResult(
                    userTurnId = userTurnId,
                    transcript = rawTranscript,
                    toolCallId = toolCallId,
                    userIntent = if (isAllowed) "SET_REMINDER" else semanticResult.intent.name,
                    requestedTool = toolName,
                    explicitAction = isAllowed,
                    target = titleArg,
                    confidence = if (isAllowed) 0.95f else 0.20f,
                    allowed = isAllowed,
                    reason = if (isAllowed) "Explicit reminder request verified." else "Denied: Requires explicit reminder command."
                )
            }

            "readScreenText" -> {
                val isAllowed = matchingIntent(AssistantIntent.READ_SCREEN_TEXT) != null ||
                    matchingIntent(AssistantIntent.DESCRIBE_SCREEN) != null ||
                    allowModelNonDestructive ||
                    lowerTranscript.contains("screen") ||
                    lowerTranscript.contains("स्क्रीन")
                ToolDecisionResult(
                    userTurnId = userTurnId,
                    transcript = rawTranscript,
                    toolCallId = toolCallId,
                    userIntent = if (isAllowed) "READ_SCREEN_TEXT" else semanticResult.intent.name,
                    requestedTool = toolName,
                    explicitAction = isAllowed,
                    target = "screen_text",
                    confidence = if (isAllowed) 0.96f else 0.20f,
                    allowed = isAllowed,
                    reason = if (isAllowed) "Accessibility screen text reading verified." else "Denied: Requires explicit read screen text request."
                )
            }

            "accessibilityGesture" -> {
                val matched = matchingIntent(AssistantIntent.ACCESSIBILITY_GESTURE)
                val actionArg = args.safeString("action") ?: matched?.target
                val confirmedArg = args.safeBoolean("confirmed") ?: false
                val isSendTapDenied = actionArg.equals("tap_send", ignoreCase = true) && !confirmedArg
                val isAllowed = !isSendTapDenied && (
                    matched != null ||
                        (!actionArg.isNullOrBlank() && allowModelNonDestructive) ||
                        matchingIntent(AssistantIntent.DEVICE_CONTROL)?.target == "accessibility_nav" ||
                        listOf("scroll", "back", "home", "recent", "स्क्रॉल", "पीछे", "वापस", "होम", "रीसेंट")
                            .any { lowerTranscript.contains(it) }
                    )
                ToolDecisionResult(
                    userTurnId = userTurnId,
                    transcript = rawTranscript,
                    toolCallId = toolCallId,
                    userIntent = if (isAllowed) "ACCESSIBILITY_GESTURE" else semanticResult.intent.name,
                    requestedTool = toolName,
                    explicitAction = isAllowed,
                    target = actionArg,
                    confidence = if (isAllowed) 0.95f else 0.20f,
                    allowed = isAllowed,
                    reason = when {
                        isSendTapDenied -> "Denied: Send button tap requires explicit user confirmation (confirmed=true)."
                        isAllowed -> "Explicit accessibility navigation gesture verified."
                        else -> "Denied: Requires explicit navigation or scroll command."
                    }
                )
            }

            "getRecentCalls" -> {
                val matched = matchingIntent(AssistantIntent.RECENT_CALLS)
                val isAllowed = matched != null || allowModelNonDestructive || listOf(
                    "recent call", "call log", "call history", "missed call", "last call",
                    "मिस्ड कॉल", "कॉल हिस्ट्री", "कॉल लॉग", "आखिरी कॉल", "किसने कॉल"
                ).any { lowerTranscript.contains(it) }
                ToolDecisionResult(
                    userTurnId = userTurnId,
                    transcript = rawTranscript,
                    toolCallId = toolCallId,
                    userIntent = if (isAllowed) "RECENT_CALLS" else semanticResult.intent.name,
                    requestedTool = toolName,
                    explicitAction = isAllowed,
                    target = args.safeString("filter") ?: matched?.target ?: "all",
                    confidence = if (isAllowed) 0.96f else 0.20f,
                    allowed = isAllowed,
                    reason = if (isAllowed) "Explicit call log inquiry verified." else "Denied: Requires explicit call history request."
                )
            }

            "startCameraVision" -> {
                val isAllowed = matchingIntent(AssistantIntent.START_CAMERA_VISION) != null ||
                    allowModelNonDestructive ||
                    lowerTranscript.contains("camera") || lowerTranscript.contains("कैमरा")
                ToolDecisionResult(
                    userTurnId, rawTranscript, toolCallId,
                    userIntent = if (isAllowed) "START_CAMERA_VISION" else semanticResult.intent.name,
                    requestedTool = toolName, explicitAction = isAllowed, target = "live",
                    confidence = if (isAllowed) 0.96f else 0.20f, allowed = isAllowed,
                    reason = if (isAllowed) "Camera vision activation verified." else "Denied: Requires explicit camera vision command."
                )
            }

            "stopCameraVision" -> {
                val isAllowed = matchingIntent(AssistantIntent.STOP_CAMERA_VISION) != null ||
                    allowModelNonDestructive ||
                    lowerTranscript.contains("camera") || lowerTranscript.contains("कैमरा") || lowerTranscript.contains("band")
                ToolDecisionResult(
                    userTurnId, rawTranscript, toolCallId,
                    userIntent = if (isAllowed) "STOP_CAMERA_VISION" else semanticResult.intent.name,
                    requestedTool = toolName, explicitAction = isAllowed, target = "stop",
                    confidence = if (isAllowed) 0.96f else 0.20f, allowed = isAllowed,
                    reason = if (isAllowed) "Stop camera vision verified." else "Denied: Requires explicit stop camera vision command."
                )
            }

            "captureCameraSnapshot" -> {
                val isAllowed = matchingIntent(AssistantIntent.CAMERA_SNAPSHOT) != null ||
                    matchingIntent(AssistantIntent.START_CAMERA_VISION) != null ||
                    allowModelNonDestructive ||
                    listOf("camera", "snapshot", "photo", "bill", "error", "ye kya", "कैमरा", "बिल", "फोटो").any {
                        lowerTranscript.contains(it)
                    }
                ToolDecisionResult(
                    userTurnId, rawTranscript, toolCallId,
                    userIntent = if (isAllowed) "CAMERA_SNAPSHOT" else semanticResult.intent.name,
                    requestedTool = toolName, explicitAction = isAllowed, target = "snapshot",
                    confidence = if (isAllowed) 0.95f else 0.20f, allowed = isAllowed,
                    reason = if (isAllowed) "Camera snapshot request verified." else "Denied: Requires visual/camera question."
                )
            }

            "announceIncomingCall" -> {
                val isAllowed = matchingIntent(AssistantIntent.ANNOUNCE_INCOMING_CALL) != null ||
                    allowModelNonDestructive ||
                    lowerTranscript.contains("call") || lowerTranscript.contains("कॉल")
                ToolDecisionResult(
                    userTurnId, rawTranscript, toolCallId,
                    userIntent = if (isAllowed) "ANNOUNCE_INCOMING_CALL" else semanticResult.intent.name,
                    requestedTool = toolName, explicitAction = isAllowed, target = "caller",
                    confidence = if (isAllowed) 0.95f else 0.20f, allowed = isAllowed,
                    reason = if (isAllowed) "Incoming caller announcement verified." else "Denied: Requires caller check command."
                )
            }

            "handleIncomingCallAction" -> {
                val matched = matchingIntent(AssistantIntent.INCOMING_CALL_ACTION)
                val actionArg = args.safeString("action") ?: matched?.target
                val isAllowed = !actionArg.isNullOrBlank() && (
                    matched != null || allowModelNonDestructive || listOf("call", "decline", "reject", "silence", "mute", "reply", "boldo", "कॉल", "साइलेंट", "काट", "बोल दो").any {
                        lowerTranscript.contains(it)
                    }
                    )
                ToolDecisionResult(
                    userTurnId, rawTranscript, toolCallId,
                    userIntent = if (isAllowed) "INCOMING_CALL_ACTION" else semanticResult.intent.name,
                    requestedTool = toolName, explicitAction = isAllowed, target = actionArg,
                    confidence = if (isAllowed) 0.95f else 0.20f, allowed = isAllowed,
                    reason = if (isAllowed) "Incoming call action verified." else "Denied: Requires explicit incoming call action."
                )
            }

            "setDrivingMode" -> {
                val matched = matchingIntent(AssistantIntent.SET_DRIVING_MODE)
                val isAllowed = matched != null ||
                    allowModelNonDestructive ||
                    lowerTranscript.contains("driving") || lowerTranscript.contains("bike") ||
                    lowerTranscript.contains("ड्राइविंग") || lowerTranscript.contains("बाइक")
                ToolDecisionResult(
                    userTurnId, rawTranscript, toolCallId,
                    userIntent = if (isAllowed) "SET_DRIVING_MODE" else semanticResult.intent.name,
                    requestedTool = toolName, explicitAction = isAllowed,
                    target = args.safeString("enabled") ?: matched?.target ?: "true",
                    confidence = if (isAllowed) 0.96f else 0.20f, allowed = isAllowed,
                    reason = if (isAllowed) "Driving mode toggle verified." else "Denied: Requires driving mode command."
                )
            }

            "runRoutine" -> {
                val matched = matchingIntent(AssistantIntent.RUN_ROUTINE)
                val routineArg = args.safeString("routineName") ?: matched?.target
                val isAllowed = !routineArg.isNullOrBlank() && (
                    matched != null || allowModelNonDestructive || listOf("routine", "mode", "good night", "night", "office", "study", "driving", "नाइट", "ऑफिस", "पढ़ाई").any {
                        lowerTranscript.contains(it)
                    }
                    )
                ToolDecisionResult(
                    userTurnId, rawTranscript, toolCallId,
                    userIntent = if (isAllowed) "RUN_ROUTINE" else semanticResult.intent.name,
                    requestedTool = toolName, explicitAction = isAllowed, target = routineArg,
                    confidence = if (isAllowed) 0.96f else 0.20f, allowed = isAllowed,
                    reason = if (isAllowed) "Routine execution verified." else "Denied: Requires explicit routine command."
                )
            }

            "getDailyBriefing" -> {
                val isAllowed = matchingIntent(AssistantIntent.DAILY_BRIEFING) != null ||
                    allowModelNonDestructive ||
                    listOf("briefing", "morning", "schedule", "मॉर्निंग", "प्रभात", "ब्रीफिंग", "शेड्यूल").any {
                        lowerTranscript.contains(it)
                    }
                ToolDecisionResult(
                    userTurnId, rawTranscript, toolCallId,
                    userIntent = if (isAllowed) "DAILY_BRIEFING" else semanticResult.intent.name,
                    requestedTool = toolName, explicitAction = isAllowed, target = "today",
                    confidence = if (isAllowed) 0.97f else 0.20f, allowed = isAllowed,
                    reason = if (isAllowed) "Daily briefing request verified." else "Denied: Requires morning briefing or schedule query."
                )
            }

            "deepLinkAction" -> {
                val matched = matchingIntent(AssistantIntent.DEEP_LINK_ACTION)
                val appArg = args.safeString("app") ?: matched?.target
                val queryArg = args.safeString("query") ?: matched?.secondaryData?.substringAfter(":::")
                val isAllowed = !appArg.isNullOrBlank() && !queryArg.isNullOrBlank() && (
                    matched != null || allowModelNonDestructive || listOf("amazon", "flipkart", "spotify", "map", "petrol", "near", "अमेज़न", "फ्लिपकार्ट", "स्पॉटिफाई", "नजदीकी").any {
                        lowerTranscript.contains(it)
                    }
                    )
                ToolDecisionResult(
                    userTurnId, rawTranscript, toolCallId,
                    userIntent = if (isAllowed) "DEEP_LINK_ACTION" else semanticResult.intent.name,
                    requestedTool = toolName, explicitAction = isAllowed, target = "$appArg:$queryArg",
                    confidence = if (isAllowed) 0.96f else 0.20f, allowed = isAllowed,
                    reason = if (isAllowed) "Deep-link action verified." else "Denied: Requires explicit deep-link app and query."
                )
            }

            "readClipboard" -> {
                val isAllowed = matchingIntent(AssistantIntent.READ_CLIPBOARD) != null ||
                    allowModelNonDestructive ||
                    listOf("clipboard", "translate", "rewrite", "formal", "क्लिपबोर्ड", "ट्रांसलेट", "ईमेल").any {
                        lowerTranscript.contains(it)
                    }
                ToolDecisionResult(
                    userTurnId, rawTranscript, toolCallId,
                    userIntent = if (isAllowed) "READ_CLIPBOARD" else semanticResult.intent.name,
                    requestedTool = toolName, explicitAction = isAllowed, target = "clipboard",
                    confidence = if (isAllowed) 0.96f else 0.20f, allowed = isAllowed,
                    reason = if (isAllowed) "Clipboard read verified." else "Denied: Requires clipboard read/translate command."
                )
            }

            "writeClipboard" -> {
                val textArg = args.safeString("text")
                val isAllowed = !textArg.isNullOrBlank() && (
                    allowModelNonDestructive ||
                        matchingIntent(AssistantIntent.WRITE_CLIPBOARD) != null ||
                        matchingIntent(AssistantIntent.READ_CLIPBOARD) != null ||
                        listOf("copy", "clipboard", "translate", "email", "कॉपी", "क्लिपबोर्ड").any {
                            lowerTranscript.contains(it)
                        }
                    )
                ToolDecisionResult(
                    userTurnId, rawTranscript, toolCallId,
                    userIntent = if (isAllowed) "WRITE_CLIPBOARD" else semanticResult.intent.name,
                    requestedTool = toolName, explicitAction = isAllowed, target = textArg?.take(40),
                    confidence = if (isAllowed) 0.95f else 0.20f, allowed = isAllowed,
                    reason = if (isAllowed) "Clipboard write verified." else "Denied: Requires explicit copy/clipboard command."
                )
            }

            "logExpense" -> {
                val isAllowed = matchingIntent(AssistantIntent.LOG_EXPENSE) != null ||
                    (allowModelNonDestructive && (args.safeString("rawText") != null || args["amount"] != null)) ||
                    (Regex("""\d+""").containsMatchIn(lowerTranscript) &&
                        listOf("kharch", "hisab", "expense", "spent", "rupaye", "rupees", "खर्च", "हिसाब", "रुपये", "रुपए").any {
                            lowerTranscript.contains(it)
                        })
                ToolDecisionResult(
                    userTurnId, rawTranscript, toolCallId,
                    userIntent = if (isAllowed) "LOG_EXPENSE" else semanticResult.intent.name,
                    requestedTool = toolName, explicitAction = isAllowed,
                    target = args.safeString("category") ?: "expense",
                    confidence = if (isAllowed) 0.96f else 0.20f, allowed = isAllowed,
                    reason = if (isAllowed) "Expense logging verified." else "Denied: Requires explicit expense amount and context."
                )
            }

            "getExpenseSummary" -> {
                val isAllowed = matchingIntent(AssistantIntent.EXPENSE_SUMMARY) != null ||
                    allowModelNonDestructive ||
                    listOf("kharch", "hisab", "expense", "spent", "खर्च", "हिसाब").any {
                        lowerTranscript.contains(it)
                    }
                ToolDecisionResult(
                    userTurnId, rawTranscript, toolCallId,
                    userIntent = if (isAllowed) "EXPENSE_SUMMARY" else semanticResult.intent.name,
                    requestedTool = toolName, explicitAction = isAllowed,
                    target = args.safeString("period") ?: "month",
                    confidence = if (isAllowed) 0.96f else 0.20f, allowed = isAllowed,
                    reason = if (isAllowed) "Expense summary query verified." else "Denied: Requires explicit expense summary query."
                )
            }

            "saveUserRule" -> {
                val matched = matchingIntent(AssistantIntent.SAVE_USER_RULE)
                val ruleText = args.safeString("ruleText") ?: matched?.target
                val isAllowed = !ruleText.isNullOrBlank() && (
                    matched != null || allowModelNonDestructive || listOf("rule", "ab se", "hamesha", "always", "bulao", "नियम", "रूल", "हमेशा", "बुलाओ").any {
                        lowerTranscript.contains(it)
                    }
                    )
                ToolDecisionResult(
                    userTurnId, rawTranscript, toolCallId,
                    userIntent = if (isAllowed) "SAVE_USER_RULE" else semanticResult.intent.name,
                    requestedTool = toolName, explicitAction = isAllowed, target = ruleText?.take(60),
                    confidence = if (isAllowed) 0.96f else 0.20f, allowed = isAllowed,
                    reason = if (isAllowed) "Explicit custom user rule instruction verified." else "Denied: Requires explicit user rule instruction."
                )
            }

            "listUserRules" -> {
                val isAllowed = matchingIntent(AssistantIntent.LIST_USER_RULES) != null ||
                    allowModelNonDestructive ||
                    listOf("rule", "rules", "नियम", "रूल").any { lowerTranscript.contains(it) }
                ToolDecisionResult(
                    userTurnId, rawTranscript, toolCallId,
                    userIntent = if (isAllowed) "LIST_USER_RULES" else semanticResult.intent.name,
                    requestedTool = toolName, explicitAction = isAllowed, target = "rules",
                    confidence = if (isAllowed) 0.96f else 0.20f, allowed = isAllowed,
                    reason = if (isAllowed) "List user rules request verified." else "Denied: Requires explicit rules query."
                )
            }

            "deleteUserRule" -> {
                val isAllowed = matchingIntent(AssistantIntent.DELETE_USER_RULE) != null ||
                    allowModelNonDestructive ||
                    (listOf("rule", "rules", "नियम", "रूल").any { lowerTranscript.contains(it) } &&
                        listOf("delete", "remove", "hatao", "clear", "हटाओ").any { lowerTranscript.contains(it) })
                ToolDecisionResult(
                    userTurnId, rawTranscript, toolCallId,
                    userIntent = if (isAllowed) "DELETE_USER_RULE" else semanticResult.intent.name,
                    requestedTool = toolName, explicitAction = isAllowed,
                    target = args.safeString("queryOrId", "id"),
                    confidence = if (isAllowed) 0.96f else 0.20f, allowed = isAllowed,
                    reason = if (isAllowed) "Delete user rule request verified." else "Denied: Requires explicit delete rule command."
                )
            }

            "runMacro" -> {
                val matched = matchingIntent(AssistantIntent.RUN_MACRO)
                val macroArg = args.safeString("macroName") ?: matched?.target
                val isAllowed = !macroArg.isNullOrBlank() && (
                    matched != null || allowModelNonDestructive || listOf("macro", "playbook", "status", "shorts", "reels", "मैक्रो").any {
                        lowerTranscript.contains(it)
                    }
                    )
                ToolDecisionResult(
                    userTurnId, rawTranscript, toolCallId,
                    userIntent = if (isAllowed) "RUN_MACRO" else semanticResult.intent.name,
                    requestedTool = toolName, explicitAction = isAllowed, target = macroArg,
                    confidence = if (isAllowed) 0.95f else 0.20f, allowed = isAllowed,
                    reason = if (isAllowed) "Explicit UI macro command verified." else "Denied: Requires explicit macro/playbook command."
                )
            }

            "scanQrBarcode" -> {
                val isAllowed = matchingIntent(AssistantIntent.SCAN_QR_BARCODE) != null ||
                    allowModelNonDestructive ||
                    listOf("qr", "barcode", "scan", "क्यूआर", "बारकोड", "स्कैन").any { lowerTranscript.contains(it) }
                ToolDecisionResult(
                    userTurnId, rawTranscript, toolCallId,
                    userIntent = if (isAllowed) "SCAN_QR_BARCODE" else semanticResult.intent.name,
                    requestedTool = toolName, explicitAction = isAllowed, target = "qr",
                    confidence = if (isAllowed) 0.97f else 0.20f, allowed = isAllowed,
                    reason = if (isAllowed) "QR/Barcode scan command verified." else "Denied: Requires explicit QR/barcode scan command."
                )
            }

            "flipCamera" -> {
                val isAllowed = matchingIntent(AssistantIntent.FLIP_CAMERA) != null ||
                    allowModelNonDestructive ||
                    listOf("flip", "switch", "front", "back", "selfie", "फ्लिप", "फ्रंट", "बैक", "पलटो").any { lowerTranscript.contains(it) }
                ToolDecisionResult(
                    userTurnId, rawTranscript, toolCallId,
                    userIntent = if (isAllowed) "FLIP_CAMERA" else semanticResult.intent.name,
                    requestedTool = toolName, explicitAction = isAllowed, target = "camera_lens",
                    confidence = if (isAllowed) 0.97f else 0.20f, allowed = isAllowed,
                    reason = if (isAllowed) "Camera lens flip command verified." else "Denied: Requires explicit camera flip command."
                )
            }

            "playMusicVibe" -> {
                val matched = matchingIntent(AssistantIntent.PLAY_MUSIC_VIBE)
                val vibeArg = args.safeString("vibe") ?: matched?.target
                val isAllowed = !vibeArg.isNullOrBlank() && (
                    matched != null || allowModelNonDestructive || MusicVibe.fromQuery(lowerTranscript) != null ||
                        listOf("vibe", "music", "beats", "playlist", "song", "म्यूजिक", "गाने").any { lowerTranscript.contains(it) }
                    )
                ToolDecisionResult(
                    userTurnId, rawTranscript, toolCallId,
                    userIntent = if (isAllowed) "PLAY_MUSIC_VIBE" else semanticResult.intent.name,
                    requestedTool = toolName, explicitAction = isAllowed, target = vibeArg,
                    confidence = if (isAllowed) 0.96f else 0.20f, allowed = isAllowed,
                    reason = if (isAllowed) "Music Vibe launch verified." else "Denied: Requires explicit music vibe command."
                )
            }

            "showWhiteboard" -> {
                val isAllowed = matchingIntent(AssistantIntent.SHOW_WHITEBOARD) != null ||
                    allowModelNonDestructive ||
                    listOf("whiteboard", "board", "draw", "diagram", "explain", "samjhao", "व्हाइटबोर्ड", "समझाओ").any {
                        lowerTranscript.contains(it)
                    }
                ToolDecisionResult(
                    userTurnId, rawTranscript, toolCallId,
                    userIntent = if (isAllowed) "SHOW_WHITEBOARD" else semanticResult.intent.name,
                    requestedTool = toolName, explicitAction = isAllowed,
                    target = args.safeString("topic") ?: semanticResult.target ?: "Whiteboard",
                    confidence = if (isAllowed) 0.96f else 0.20f, allowed = isAllowed,
                    reason = if (isAllowed) "Whiteboard study view verified." else "Denied: Requires explicit whiteboard/explain command."
                )
            }

            "scheduleDailyTask" -> {
                val isAllowed = matchingIntent(AssistantIntent.SCHEDULE_DAILY_TASK) != null ||
                    allowModelNonDestructive ||
                    listOf("roz", "daily", "every day", "everyday", "schedule", "रोज", "रोज़").any { lowerTranscript.contains(it) }
                ToolDecisionResult(
                    userTurnId, rawTranscript, toolCallId,
                    userIntent = if (isAllowed) "SCHEDULE_DAILY_TASK" else semanticResult.intent.name,
                    requestedTool = toolName, explicitAction = isAllowed,
                    target = args.safeString("title") ?: semanticResult.target,
                    confidence = if (isAllowed) 0.96f else 0.20f, allowed = isAllowed,
                    reason = if (isAllowed) "Daily scheduled task verified." else "Denied: Requires explicit daily schedule command."
                )
            }

            "openInBrowser" -> {
                val urlArg = args.safeString("url") ?: semanticResult.target
                val isAllowed = !urlArg.isNullOrBlank() && (
                    allowModelNonDestructive ||
                        matchingIntent(AssistantIntent.OPEN_IN_BROWSER) != null ||
                        listOf("browser", "http://", "https://", "website", "open", "kholo", "ब्राउज़र", "खोलो").any {
                            lowerTranscript.contains(it)
                        }
                    )
                ToolDecisionResult(
                    userTurnId, rawTranscript, toolCallId,
                    userIntent = if (isAllowed) "OPEN_IN_BROWSER" else semanticResult.intent.name,
                    requestedTool = toolName, explicitAction = isAllowed, target = urlArg,
                    confidence = if (isAllowed) 0.96f else 0.20f, allowed = isAllowed,
                    reason = if (isAllowed) "In-App Mini Browser navigation verified." else "Denied: Requires explicit browser/URL command."
                )
            }

            "configureAutoReply" -> {
                val isAllowed = matchingIntent(AssistantIntent.CONFIGURE_AUTO_REPLY) != null ||
                    allowModelNonDestructive ||
                    listOf("auto reply", "autoreply", "ऑटो रिप्लाई").any { lowerTranscript.contains(it) }
                ToolDecisionResult(
                    userTurnId, rawTranscript, toolCallId,
                    userIntent = if (isAllowed) "CONFIGURE_AUTO_REPLY" else semanticResult.intent.name,
                    requestedTool = toolName, explicitAction = isAllowed,
                    target = args.safeString("mode") ?: semanticResult.target,
                    confidence = if (isAllowed) 0.97f else 0.20f, allowed = isAllowed,
                    reason = if (isAllowed) "Auto-reply configuration verified." else "Denied: Requires explicit auto-reply command."
                )
            }

            "summarizeGroupMessages" -> {
                val isAllowed = matchingIntent(AssistantIntent.SUMMARIZE_GROUP_MESSAGES) != null ||
                    allowModelNonDestructive ||
                    (listOf("group", "ग्रुप").any { lowerTranscript.contains(it) } &&
                        listOf("summary", "summarize", "digest", "chal raha", "समरी", "चल रहा").any { lowerTranscript.contains(it) })
                ToolDecisionResult(
                    userTurnId, rawTranscript, toolCallId,
                    userIntent = if (isAllowed) "SUMMARIZE_GROUP_MESSAGES" else semanticResult.intent.name,
                    requestedTool = toolName, explicitAction = isAllowed,
                    target = args.safeString("groupName"),
                    confidence = if (isAllowed) 0.97f else 0.20f, allowed = isAllowed,
                    reason = if (isAllowed) "Group message digest request verified." else "Denied: Requires explicit group summary command."
                )
            }

            "triggerSos" -> {
                // STRICT: Only allowed on explicit verified TRIGGER_SOS intent — never casual conversation or questions
                val isAllowed = matchingIntent(AssistantIntent.TRIGGER_SOS) != null
                ToolDecisionResult(
                    userTurnId, rawTranscript, toolCallId,
                    userIntent = if (isAllowed) "TRIGGER_SOS" else semanticResult.intent.name,
                    requestedTool = toolName, explicitAction = isAllowed, target = "emergency_sos",
                    confidence = if (isAllowed) 0.99f else 0.05f, allowed = isAllowed,
                    reason = if (isAllowed) "Explicit Emergency SOS trigger verified." else "Denied: Emergency SOS requires an explicit emergency SOS command."
                )
            }

            "connectAppViaComposio" -> {
                val appTarget = args.safeString("appName")
                    ?: semanticResult.target
                    ?: "all"
                val hasExplicitConnectCue = listOf(
                    "composio", "compogio", "connect", "canet", "link", "jod", "कनेक्ट", "लिंक", "जोड़", "कंपोजियो"
                ).any { lowerTranscript.contains(it) }
                val isAllowed = matchingIntent(AssistantIntent.CONNECT_COMPOSIO_APP) != null ||
                    allowModelNonDestructive ||
                    (hasExplicitConnectCue && semanticResult.intent != AssistantIntent.GREETING)
                ToolDecisionResult(
                    userTurnId, rawTranscript, toolCallId,
                    userIntent = if (isAllowed) "CONNECT_COMPOSIO_APP" else semanticResult.intent.name,
                    requestedTool = toolName, explicitAction = isAllowed, target = appTarget,
                    confidence = if (isAllowed) 0.97f else 0.15f, allowed = isAllowed,
                    reason = if (isAllowed) "Composio app connection request verified." else "Denied: Requires explicit app connect/link command."
                )
            }

            "listConnectedComposioApps" -> {
                val hasCue = listOf(
                    "composio", "compogio", "connected app", "linked app", "कनेक्टेड", "कंपोजियो"
                ).any { lowerTranscript.contains(it) }
                val isAllowed = matchingIntent(AssistantIntent.LIST_COMPOSIO_APPS) != null ||
                    allowModelNonDestructive ||
                    (hasCue && semanticResult.intent != AssistantIntent.GREETING)
                ToolDecisionResult(
                    userTurnId, rawTranscript, toolCallId,
                    userIntent = if (isAllowed) "LIST_COMPOSIO_APPS" else semanticResult.intent.name,
                    requestedTool = toolName, explicitAction = isAllowed, target = "composio_status",
                    confidence = if (isAllowed) 0.96f else 0.15f, allowed = isAllowed,
                    reason = if (isAllowed) "Composio status request verified." else "Denied: Requires explicit connected-apps status query."
                )
            }

            "executeComposioAction" -> {
                val appTarget = args.safeString("appName").orEmpty()
                val toolSlug = args.safeString("toolSlug").orEmpty()
                val isNonCasual = semanticResult.intent != AssistantIntent.GREETING &&
                    rawTranscript.trim().length >= 4
                val isAllowed = appTarget.isNotBlank() && toolSlug.isNotBlank() &&
                    (matchingIntent(AssistantIntent.EXECUTE_COMPOSIO_ACTION) != null || isNonCasual)
                ToolDecisionResult(
                    userTurnId, rawTranscript, toolCallId,
                    userIntent = if (isAllowed) "EXECUTE_COMPOSIO_ACTION" else semanticResult.intent.name,
                    requestedTool = toolName, explicitAction = isAllowed, target = "$appTarget:$toolSlug",
                    confidence = if (isAllowed) 0.94f else 0.15f, allowed = isAllowed,
                    reason = if (isAllowed) "Composio connected-app action verified." else "Denied: Missing target app/tool or non-actionable utterance."
                )
            }

            "saveMemory" -> {
                val matched = matchingIntent(AssistantIntent.SAVE_MEMORY)
                val factArg = args.safeString("fact", "value") ?: matched?.target
                val isAllowed = !factArg.isNullOrBlank() && (
                    matched != null || allowModelNonDestructive || listOf("yaad", "remember", "memory", "याद").any { lowerTranscript.contains(it) }
                    )
                ToolDecisionResult(
                    userTurnId, rawTranscript, toolCallId,
                    userIntent = if (isAllowed) "SAVE_MEMORY" else semanticResult.intent.name,
                    requestedTool = toolName, explicitAction = isAllowed, target = factArg?.take(60),
                    confidence = if (isAllowed) 0.96f else 0.20f, allowed = isAllowed,
                    reason = if (isAllowed) "Explicit memory save instruction verified." else "Denied: Requires explicit remember/yaad rakhna instruction."
                )
            }

            "recallMemory" -> {
                val matched = matchingIntent(AssistantIntent.RECALL_MEMORY)
                val hasPersonalRecallPattern = (
                    listOf("mera ", "meri ", "mere ", "my ", "maine ", "i told", "i saved")
                        .any { lowerTranscript.contains(it) } &&
                        listOf("kya", "kahan", "kab", "kaun", "what", "where", "when", "who", "saved", "bataya", "tha", "क्या", "कहाँ", "बताया")
                            .any { lowerTranscript.contains(it) }
                    )
                val isAllowed = matched != null || allowModelNonDestructive || hasPersonalRecallPattern || listOf(
                    "yaad", "memory", "memories", "baat ki", "bataya tha", "talk about", "told you", "याद", "बताया था", "बात की"
                ).any { lowerTranscript.contains(it) }
                ToolDecisionResult(
                    userTurnId, rawTranscript, toolCallId,
                    userIntent = if (isAllowed) "RECALL_MEMORY" else semanticResult.intent.name,
                    requestedTool = toolName, explicitAction = isAllowed,
                    target = args.safeString("query") ?: matched?.target,
                    confidence = if (isAllowed) 0.96f else 0.20f, allowed = isAllowed,
                    reason = if (isAllowed) "Memory/history recall query verified." else "Denied: Requires explicit memory or history recall question."
                )
            }

            // UNKNOWN TOOL = DENY
            else -> {
                ToolDecisionResult(
                    userTurnId = userTurnId,
                    transcript = rawTranscript,
                    toolCallId = toolCallId,
                    userIntent = "UNKNOWN_TOOL",
                    requestedTool = toolName,
                    explicitAction = false,
                    target = null,
                    confidence = 0f,
                    allowed = false,
                    reason = "Denied: Unknown tool '$toolName' has no authorized intent mapping."
                )
            }
        }

        // Record executed toolCallId so duplicate replays are rejected while allowing
        // multiple distinct explicit tools within the same user turn.
        if (decision.allowed) {
            turnContext.recordToolCallExecuted(toolCallId)
        }

        return decision
    }

    private fun hasDevanagari(text: String): Boolean = text.any { it in '\u0900'..'\u097F' }

    private fun hasLatin(text: String): Boolean = text.any { it in 'a'..'z' || it in 'A'..'Z' }
}
