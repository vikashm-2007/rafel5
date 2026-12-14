package com.example.conversation

import android.content.Context
import com.example.ai.GeminiTextClient
import com.example.ai.PersonaSettings
import com.example.memory.ConversationTurnEntity
import com.example.memory.MemoryManager
import com.example.memory.RafelMemoryDatabase
import com.example.phone.PhoneControlManager
import com.example.RafelForegroundService
import com.example.tools.ActionStatus
import com.example.tools.AssistantIntent
import com.example.tools.AssistantIntentRouter
import com.example.tools.RafelToolDeclarations
import com.example.tools.ResumedToolExecutionOutcome
import com.example.tools.SemanticIntentResult
import com.example.tools.ToolExecutionEngine
import com.example.tools.ToolExecutionStage
import com.example.tools.ToolExecutionTracker
import com.example.tools.ToolFailureReason
import com.example.tools.ToolSafetyGate
import com.example.tools.ToolSelfRecovery
import com.example.tools.UserTurnContext
import com.example.voice.RafelLogger
import com.example.voice.VoiceBehaviorSettings
import com.example.voice.VoiceConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.UUID

/**
 * Authoritative Central Conversation Manager for Rafel.
 *
 * UNIFIES Voice and Chat conversations into a SINGLE underlying conversation stream:
 * - Spoken turns (MIC -> STT -> Gemini Live audio) appear in the chat timeline with "Voice" badge.
 * - Typed turns (Chat -> Text -> Gemini) appear in the chat timeline with "Text" badge.
 * - Both share the same Room database persistence, intent routing, and memory context.
 * - Gemini Live is injected with recent typed messages so voice continuity is preserved.
 * - Gemini Text is injected with recent voice messages so chat continuity is preserved.
 */
class RafelConversationManager private constructor(private val appContext: Context) {

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val db = RafelMemoryDatabase.getInstance(appContext)
    private val memoryDao = db.memoryDao()
    val memoryManager: MemoryManager = MemoryManager.getInstance(appContext)
    val aiModelManager: com.example.ai.router.AIModelManager
        get() = com.example.ai.router.AIModelManager.getInstance(appContext)
    var geminiTextClientOverride: GeminiTextClient? = null
    private val defaultTextClient: GeminiTextClient by lazy {
        GeminiTextClient(aiModelManager = aiModelManager)
    }
    private fun resolveTextClient(): GeminiTextClient =
        geminiTextClientOverride ?: defaultTextClient

    private val _messages = MutableStateFlow<List<UnifiedMessage>>(emptyList())
    val messages: StateFlow<List<UnifiedMessage>> = _messages.asStateFlow()

    private val _isThinking = MutableStateFlow(false)
    val isThinking: StateFlow<Boolean> = _isThinking.asStateFlow()

    init {
        loadHistoryFromDatabase()
        scope.launch {
            defaultTextClient.prewarmConnection()
        }
    }

    private fun loadHistoryFromDatabase() {
        scope.launch {
            try {
                val entities = memoryDao.getRecentTurns(limit = 40)
                val loaded = entities.reversed().map { entity ->
                    val type = when (entity.messageType) {
                        "USER_VOICE" -> UnifiedMessageType.USER_VOICE
                        "RAFEL_VOICE" -> UnifiedMessageType.RAFEL_VOICE
                        "USER_TEXT" -> UnifiedMessageType.USER_TEXT
                        "RAFEL_TEXT" -> UnifiedMessageType.RAFEL_TEXT
                        else -> if (entity.role == "user") UnifiedMessageType.USER_TEXT else UnifiedMessageType.RAFEL_TEXT
                    }
                    UnifiedMessage(
                        id = "db_${entity.id}",
                        type = type,
                        text = entity.text,
                        timestamp = entity.timestamp
                    )
                }
                if (loaded.isNotEmpty()) {
                    _messages.value = loaded
                    RafelLogger.logDiagnostic("Loaded ${loaded.size} unified conversation turns from memory.")
                }
            } catch (e: Exception) {
                RafelLogger.logError("Failed to load conversation history from database", e)
            }
        }
    }

    fun addUserVoiceMessage(text: String) {
        val clean = text.trim()
        if (clean.isBlank()) return

        memoryManager.observeUserUtterance(clean)

        // Deduplicate rapid consecutive identical voice transcripts
        val current = _messages.value
        val last = current.lastOrNull()
        if (last != null && last.type == UnifiedMessageType.USER_VOICE && last.text.equals(clean, ignoreCase = true)) {
            return
        }

        val msg = UnifiedMessage(
            id = UUID.randomUUID().toString(),
            type = UnifiedMessageType.USER_VOICE,
            text = clean,
            timestamp = System.currentTimeMillis()
        )
        appendMessage(msg)
        persistTurn("user", clean, "USER_VOICE", msg.timestamp)
    }

    @Volatile
    private var lastUserVoiceTurnKey: String? = null
    @Volatile
    private var lastUserVoiceMsgId: String? = null

    /**
     * Replaces or creates the active USER_VOICE bubble with the accumulated input transcription
     * for a live voice turn so streaming chunks never create duplicate partial user bubbles.
     */
    fun updateUserVoiceTranscript(turnKey: String, fullTurnText: String, persistToDb: Boolean = false) {
        val clean = fullTurnText.trim()
        if (clean.isBlank()) return

        memoryManager.observeUserUtterance(clean)
        val now = System.currentTimeMillis()

        val existingMsgId = if (lastUserVoiceTurnKey == turnKey) lastUserVoiceMsgId else null
        if (existingMsgId != null && _messages.value.any { it.id == existingMsgId }) {
            updateMessageTextById(existingMsgId, clean)
        } else {
            val msg = UnifiedMessage(
                id = UUID.randomUUID().toString(),
                type = UnifiedMessageType.USER_VOICE,
                text = clean,
                timestamp = now
            )
            lastUserVoiceTurnKey = turnKey
            lastUserVoiceMsgId = msg.id
            appendMessage(msg)
        }

        if (persistToDb) {
            persistTurn("user", clean, "USER_VOICE", now)
        }
    }

    @Volatile
    private var forceNewAssistantVoiceBubble = false

    /**
     * Marks that the next assistant voice chunk belongs to a brand-new assistant turn
     * (e.g., a proactive voice turn or a new model response turn) so consecutive
     * assistant turns are never merged into the previous message bubble.
     */
    fun startNewAssistantVoiceTurn() {
        forceNewAssistantVoiceBubble = true
    }

    fun addRafelVoiceMessage(text: String): UnifiedMessage {
        val rawClean = text.trim()
        if (rawClean.isBlank()) {
            return UnifiedMessage(
                id = UUID.randomUUID().toString(),
                type = UnifiedMessageType.RAFEL_VOICE,
                text = "",
                timestamp = System.currentTimeMillis()
            )
        }
        forceNewAssistantVoiceBubble = false

        val historySnapshot = _messages.value
        val lastUserPrompt = historySnapshot.lastOrNull { it.isUser }?.text.orEmpty()
        val priorHistory = if (historySnapshot.lastOrNull()?.isUser == true) {
            historySnapshot.dropLast(1)
        } else {
            historySnapshot
        }
        val recentAssistant = historySnapshot.filter { !it.isUser }.takeLast(4).map { it.text }
        val clean = PersonaSettings.postProcessResponse(
            rawResponse = VoiceBehaviorSettings.sanitizeForNaturalDelivery(rawClean),
            userPrompt = lastUserPrompt,
            recentAssistantMessages = recentAssistant,
            recentHistory = priorHistory
        ).ifBlank { rawClean }

        val msg = UnifiedMessage(
            id = UUID.randomUUID().toString(),
            type = UnifiedMessageType.RAFEL_VOICE,
            text = clean,
            timestamp = System.currentTimeMillis()
        )
        appendMessage(msg)
        persistTurn("assistant", clean, "RAFEL_VOICE", msg.timestamp)
        return msg
    }

    fun appendRafelVoiceChunk(chunk: String) {
        val cleanChunk = VoiceBehaviorSettings.sanitizeForNaturalDelivery(chunk)
        if (cleanChunk.isBlank()) return
        val current = _messages.value
        val last = current.lastOrNull()
        if (!forceNewAssistantVoiceBubble && last != null && last.type == UnifiedMessageType.RAFEL_VOICE) {
            if (last.text.trim().endsWith(cleanChunk.trim(), ignoreCase = true)) {
                return
            }
            val updated = current.toMutableList()
            val sep = if (last.text.endsWith(" ") || cleanChunk.startsWith(" ")) "" else " "
            val combined = PersonaSettings.deduplicateSentencesInTurn(
                VoiceBehaviorSettings.sanitizeForNaturalDelivery(last.text + sep + cleanChunk)
            )
            updated[updated.lastIndex] = last.copy(text = combined)
            _messages.value = updated
        } else {
            addRafelVoiceMessage(cleanChunk)
        }
    }

    /**
     * Replaces or creates the active RAFEL_VOICE bubble with the full accumulated transcript
     * from Gemini Live outputAudioTranscription so word-level deltas never split words or duplicate text.
     * Set persistToDb = true on turnComplete to save the finalized spoken sentence to Room history.
     */
    fun updateRafelVoiceTranscript(fullTurnText: String, persistToDb: Boolean = false) {
        val clean = PersonaSettings.deduplicateSentencesInTurn(
            VoiceBehaviorSettings.sanitizeForNaturalDelivery(fullTurnText)
        ).trim()
        if (clean.isBlank()) return

        val current = _messages.value
        val last = current.lastOrNull()
        val now = System.currentTimeMillis()
        if (!forceNewAssistantVoiceBubble && last != null && last.type == UnifiedMessageType.RAFEL_VOICE) {
            val updated = current.toMutableList()
            updated[updated.lastIndex] = last.copy(text = clean)
            _messages.value = updated
            if (persistToDb) {
                persistTurn("assistant", clean, "RAFEL_VOICE", now)
            }
        } else {
            forceNewAssistantVoiceBubble = false
            val msg = UnifiedMessage(
                id = UUID.randomUUID().toString(),
                type = UnifiedMessageType.RAFEL_VOICE,
                text = clean,
                timestamp = now
            )
            appendMessage(msg)
            if (persistToDb) {
                persistTurn("assistant", clean, "RAFEL_VOICE", now)
            }
        }
    }

    fun addUserTextMessage(text: String): UnifiedMessage {
        val clean = text.trim()
        memoryManager.observeUserUtterance(clean)
        val msg = UnifiedMessage(
            id = UUID.randomUUID().toString(),
            type = UnifiedMessageType.USER_TEXT,
            text = clean,
            timestamp = System.currentTimeMillis()
        )
        appendMessage(msg)
        persistTurn("user", clean, "USER_TEXT", msg.timestamp)
        return msg
    }

    fun addRafelTextMessage(text: String): UnifiedMessage {
        val rawClean = text.trim()
        val historySnapshot = _messages.value
        val lastUserPrompt = historySnapshot.lastOrNull { it.isUser }?.text.orEmpty()
        val priorHistory = if (historySnapshot.lastOrNull()?.isUser == true) {
            historySnapshot.dropLast(1)
        } else {
            historySnapshot
        }
        val recentAssistant = historySnapshot.filter { !it.isUser }.takeLast(4).map { it.text }
        val clean = PersonaSettings.postProcessResponse(
            rawResponse = VoiceBehaviorSettings.sanitizeForNaturalDelivery(rawClean),
            userPrompt = lastUserPrompt,
            recentAssistantMessages = recentAssistant,
            recentHistory = priorHistory
        ).ifBlank { rawClean }
        val msg = UnifiedMessage(
            id = UUID.randomUUID().toString(),
            type = UnifiedMessageType.RAFEL_TEXT,
            text = clean,
            timestamp = System.currentTimeMillis()
        )
        appendMessage(msg)
        persistTurn("assistant", clean, "RAFEL_TEXT", msg.timestamp)
        return msg
    }

    /**
     * Complete lifecycle processor for a typed user chat message.
     * Evaluates intents, executes tools through the authoritative ToolSafetyGate,
     * or queries Gemini with full shared conversation context.
     */
    fun processUserTextMessage(
        text: String,
        apiKey: String,
        toolEngine: ToolExecutionEngine?
    ) {
        val clean = text.trim()
        if (clean.isBlank()) return

        addUserTextMessage(clean)
        _isThinking.value = true

        scope.launch {
            try {
                // 1. Identify intent (+ short confirmation override when an action awaits confirmation)
                val rawIntentResult = AssistantIntentRouter.classifyIntent(clean)
                val intentResult = if (toolEngine != null &&
                    PhoneControlManager.pendingActionFlow.value != null &&
                    isShortPendingConfirmation(clean) &&
                    rawIntentResult.intent != AssistantIntent.CANCEL_ACTION
                ) {
                    SemanticIntentResult(
                        intent = AssistantIntent.CONFIRM_ACTION,
                        explicitAction = true,
                        target = null,
                        secondaryData = null,
                        confidence = 0.96f,
                        reason = "Short confirmation reply for pending action"
                    )
                } else {
                    rawIntentResult
                }
                RafelLogger.logDiagnostic("Chat typed intent classified: ${intentResult.intent} (explicitAction=${intentResult.explicitAction})")

                // 2. If it's a device/phone tool action
                if (toolEngine != null && isActionIntent(intentResult.intent)) {
                    val handled = handleChatToolAction(clean, intentResult, toolEngine)
                    if (handled) {
                        _isThinking.value = false
                        return@launch
                    }
                }

                // 2B. Live Self-Awareness capability query ("What can you do?", "Kya tum WhatsApp chala sakte ho?")
                if (intentResult.intent == AssistantIntent.CAPABILITY_QUERY) {
                    val replyText = resolveCapabilityQueryResponse(
                        query = clean,
                        apiKey = apiKey,
                        recentHistory = _messages.value.dropLast(1)
                    )
                    addRafelTextMessage(replyText)
                    _isThinking.value = false
                    return@launch
                }

                // 3. Normal conversation / natural-language tool invocation via Gemini Function Calling
                val manager = aiModelManager
                val effectiveKey = apiKey.ifBlank { manager.resolveEffectiveApiKey() }
                val history = _messages.value.dropLast(1) // exclude the just-added message
                val transition = NaturalConversationEngine.detectTopicTransition(clean, history)
                val recentTopic = if (transition == TopicTransition.EXPLICIT_TOPIC_SHIFT || transition == TopicTransition.NEW_TOPIC) {
                    ""
                } else {
                    history.takeLast(2).joinToString(" ") { it.text }
                }
                val relevantMemPrompt = memoryManager.formatRelevantMemoryPrompt(clean, recentTopic)
                val activeRulesPrompt = buildActiveRulesAndPreferencesPrompt(clean)
                val textClient = resolveTextClient()
                val streamingMsgId = UUID.randomUUID().toString()
                val streamBuffer = StringBuilder()
                var streamingBubbleCreated = false

                val restToolBundle = if (shouldAttachRestTools(clean, intentResult.intent)) {
                    buildRestToolExecutor(toolEngine, source = "text", prompt = clean)
                } else {
                    null
                }
                val enableSearchGrounding = restToolBundle == null &&
                    VoiceConfig.isGoogleSearchGroundingEnabled(appContext) &&
                    manager.healthMonitor.isOnline.value
                val responseResult = withTimeoutOrNull(25000L) {
                    if (geminiTextClientOverride == null &&
                        manager.cloudInferenceEnabled.value &&
                        manager.healthMonitor.isOnline.value &&
                        (effectiveKey.isNotBlank() || com.example.ai.security.GeminiSecureGateway.isBackendProxyOperational())
                    ) {
                        val sseResult = textClient.generateStreamingResponseWithFailover(
                            apiKey = effectiveKey,
                            recentHistory = history,
                            newPrompt = clean,
                            relevantMemorySummary = relevantMemPrompt,
                            enableSearchGrounding = enableSearchGrounding,
                            activeRulesPrompt = activeRulesPrompt,
                            functionDeclarations = restToolBundle?.first,
                            onExecuteFunctionCall = restToolBundle?.second,
                            onPartialChunk = { delta ->
                                if (delta.isNotEmpty()) {
                                    streamBuffer.append(delta)
                                    val currentDraft = VoiceBehaviorSettings.sanitizeForNaturalDelivery(streamBuffer.toString())
                                    if (currentDraft.isNotBlank()) {
                                        if (!streamingBubbleCreated) {
                                            streamingBubbleCreated = true
                                            _isThinking.value = false
                                            appendMessage(
                                                UnifiedMessage(
                                                    id = streamingMsgId,
                                                    type = UnifiedMessageType.RAFEL_TEXT,
                                                    text = currentDraft,
                                                    timestamp = System.currentTimeMillis()
                                                )
                                            )
                                        } else {
                                            updateMessageTextById(streamingMsgId, currentDraft)
                                        }
                                    }
                                }
                            }
                        )
                        if (sseResult.isSuccess || streamingBubbleCreated) {
                            sseResult
                        } else {
                            // Graceful non-streaming fallback if SSE stream fails before first token
                            textClient.generateResponse(
                                apiKey = effectiveKey,
                                recentHistory = history,
                                newPrompt = clean,
                                relevantMemorySummary = relevantMemPrompt,
                                enableSearchGrounding = enableSearchGrounding,
                                activeRulesPrompt = activeRulesPrompt,
                                functionDeclarations = restToolBundle?.first,
                                onExecuteFunctionCall = restToolBundle?.second
                            )
                        }
                    } else {
                        textClient.generateResponse(
                            apiKey = effectiveKey,
                            recentHistory = history,
                            newPrompt = clean,
                            relevantMemorySummary = relevantMemPrompt,
                            enableSearchGrounding = enableSearchGrounding,
                            activeRulesPrompt = activeRulesPrompt,
                            functionDeclarations = restToolBundle?.first,
                            onExecuteFunctionCall = restToolBundle?.second
                        )
                    }
                } ?: Result.failure(java.util.concurrent.TimeoutException("Cloud generation timed out after 25000ms"))

                if (responseResult.isSuccess) {
                    val rawReply = responseResult.getOrNull().orEmpty()
                    if (streamingBubbleCreated) {
                        val recentAssistant = history.filter { !it.isUser }.takeLast(4).map { it.text }
                        val finalClean = PersonaSettings.postProcessResponse(
                            rawResponse = VoiceBehaviorSettings.sanitizeForNaturalDelivery(rawReply),
                            userPrompt = clean,
                            recentAssistantMessages = recentAssistant,
                            recentHistory = history
                        ).ifBlank { rawReply.trim() }
                        updateMessageTextById(streamingMsgId, finalClean)
                        persistTurn("assistant", finalClean, "RAFEL_TEXT", System.currentTimeMillis())
                    } else {
                        addRafelTextMessage(rawReply)
                    }
                } else if (streamingBubbleCreated && streamBuffer.isNotBlank()) {
                    val partialClean = VoiceBehaviorSettings.sanitizeForNaturalDelivery(streamBuffer.toString())
                    updateMessageTextById(streamingMsgId, partialClean)
                    persistTurn("assistant", partialClean, "RAFEL_TEXT", System.currentTimeMillis())
                } else {
                    val errorReply = buildExplicitAiErrorReply(
                        manager = manager,
                        effectiveKey = effectiveKey,
                        error = responseResult.exceptionOrNull()
                    )
                    addRafelTextMessage(errorReply)
                }
            } catch (e: Exception) {
                RafelLogger.logError("Error processing chat text message", e)
                val effectiveKey = apiKey.ifBlank { aiModelManager.resolveEffectiveApiKey() }
                val errorReply = buildExplicitAiErrorReply(
                    manager = aiModelManager,
                    effectiveKey = effectiveKey,
                    error = e
                )
                addRafelTextMessage(errorReply)
            } finally {
                _isThinking.value = false
            }
        }
    }

    data class VoiceFallbackReplyResult(
        val spokenText: String,
        val source: String,
        val isError: Boolean
    )

    /**
     * Classifies an AI failure honestly, updates [AIModelManager] & [RafelLiveDiagnostics],
     * and returns a clear user-facing error message. NEVER disguises local template replies as Gemini AI.
     */
    internal fun buildExplicitAiErrorReply(
        manager: com.example.ai.router.AIModelManager = aiModelManager,
        effectiveKey: String = manager.resolveEffectiveApiKey(),
        error: Throwable? = null
    ): String {
        val proxyOperational = com.example.ai.security.GeminiSecureGateway.isBackendProxyOperational()
        val restEx = error as? com.example.ai.GeminiRestException
        val rawErrMsg = error?.message.orEmpty()

        return when {
            effectiveKey.isBlank() && !proxyOperational -> {
                com.example.voice.RafelLiveDiagnostics.apiKeyConfigured.value = "NO"
                com.example.voice.RafelLiveDiagnostics.restRequestStatus.value = "FAILED (MISSING_API_KEY)"
                manager.recordApiError("ERROR_NO_API_KEY", "Gemini API key not configured", effectiveKey)
                "⚠️ Gemini API Key सेट नहीं है। असली AI जवाब के लिए Settings → AI Brain में अपनी Gemini API Key जोड़ें।"
            }
            restEx?.isFatalAuthError == true ||
                rawErrMsg.contains("API_KEY_INVALID", ignoreCase = true) ||
                rawErrMsg.contains("UNAUTHORIZED_401", ignoreCase = true) ||
                rawErrMsg.contains("FORBIDDEN_403", ignoreCase = true) ||
                rawErrMsg.contains("HTTP 401", ignoreCase = true) ||
                rawErrMsg.contains("HTTP 403", ignoreCase = true) -> {
                com.example.voice.RafelLiveDiagnostics.restRequestStatus.value = "FAILED (INVALID_API_KEY)"
                manager.recordApiError("ERROR_AUTH", rawErrMsg.ifBlank { "Invalid or unauthorized API key" }, effectiveKey)
                "⚠️ Gemini API Key अमान्य (Invalid/Unauthorized) है। कृपया Settings → AI Brain में सही Gemini API Key डालें।"
            }
            !manager.cloudInferenceEnabled.value -> {
                com.example.voice.RafelLiveDiagnostics.onlineOrOfflineMode.value = "OFFLINE"
                com.example.voice.RafelLiveDiagnostics.restRequestStatus.value = "OFFLINE"
                manager.recordApiError("ERROR_OFFLINE", "Cloud inference explicitly disabled", effectiveKey)
                "⚠️ Cloud AI अभी बंद है। असली Gemini AI जवाब के लिए Cloud AI चालू करें (ऑफलाइन डिवाइस कमांड काम करते रहेंगे)।"
            }
            !manager.healthMonitor.isOnline.value -> {
                com.example.voice.RafelLiveDiagnostics.onlineOrOfflineMode.value = "OFFLINE"
                com.example.voice.RafelLiveDiagnostics.restRequestStatus.value = "OFFLINE"
                manager.recordApiError("ERROR_OFFLINE", "Device is offline", effectiveKey)
                "⚠️ इंटरनेट कनेक्शन उपलब्ध नहीं है। असली Gemini AI जवाब के लिए ऑनलाइन आएँ।"
            }
            restEx?.errorKind == com.example.ai.GeminiRestErrorKind.RATE_LIMITED_429 -> {
                manager.recordApiError("ERROR_RATE_LIMIT", rawErrMsg, effectiveKey)
                "⚠️ Gemini API की रेट लिमिट (HTTP 429) पूरी हो गई है। कृपया थोड़ी देर बाद दोबारा कोशिश करें।"
            }
            else -> {
                val safeDetail = com.example.ai.router.AIModelManager.redactSecrets(
                    rawErrMsg.ifBlank { "Network or Gemini API error" },
                    effectiveKey
                ).take(120)
                manager.recordApiError("ERROR_API", safeDetail, effectiveKey)
                "⚠️ Gemini API से संपर्क नहीं हो पाया ($safeDetail)। कृपया इंटरनेट या API Key जांचें।"
            }
        }
    }

    /**
     * Generates a contextual, human-like response for a user turn via the Gemini REST API.
     * Shows a clear, honest error if API Key is missing/invalid or Gemini REST fails —
     * never disguises local templates as AI responses.
     */
    suspend fun generateNaturalReply(
        userText: String,
        apiKey: String = "",
        toolEngine: ToolExecutionEngine? = null
    ): String {
        val clean = userText.trim()
        if (clean.isBlank()) return ""

        addUserTextMessage(clean)
        val classified = AssistantIntentRouter.classifyIntent(clean)
        if (classified.intent == AssistantIntent.CAPABILITY_QUERY) {
            val replyText = resolveCapabilityQueryResponse(
                query = clean,
                apiKey = apiKey,
                recentHistory = _messages.value.dropLast(1)
            )
            val addedMsg = addRafelTextMessage(replyText)
            return addedMsg.text
        }
        val manager = aiModelManager
        val effectiveKey = apiKey.ifBlank { manager.resolveEffectiveApiKey() }
        val history = _messages.value.dropLast(1)
        val transition = NaturalConversationEngine.detectTopicTransition(clean, history)
        val recentTopic = if (transition == TopicTransition.EXPLICIT_TOPIC_SHIFT || transition == TopicTransition.NEW_TOPIC) {
            ""
        } else {
            history.takeLast(2).joinToString(" ") { it.text }
        }
        val relevantMemPrompt = memoryManager.formatRelevantMemoryPrompt(clean, recentTopic)
        val activeRulesPrompt = buildActiveRulesAndPreferencesPrompt(clean)
        val restToolBundle = if (shouldAttachRestTools(clean, classified.intent)) {
            buildRestToolExecutor(toolEngine, source = "text", prompt = clean)
        } else {
            null
        }
        val enableSearchGrounding = restToolBundle == null &&
            VoiceConfig.isGoogleSearchGroundingEnabled(appContext) &&
            manager.healthMonitor.isOnline.value

        val proxyOperational = com.example.ai.security.GeminiSecureGateway.isBackendProxyOperational()
        val rawReply = if ((effectiveKey.isNotBlank() || proxyOperational) &&
            manager.healthMonitor.isOnline.value &&
            manager.cloudInferenceEnabled.value
        ) {
            val res = withContext(Dispatchers.IO) {
                withTimeoutOrNull(25000L) {
                    resolveTextClient().generateResponse(
                        apiKey = effectiveKey,
                        recentHistory = history,
                        newPrompt = clean,
                        relevantMemorySummary = relevantMemPrompt,
                        enableSearchGrounding = enableSearchGrounding,
                        activeRulesPrompt = activeRulesPrompt,
                        functionDeclarations = restToolBundle?.first,
                        onExecuteFunctionCall = restToolBundle?.second
                    )
                }
            } ?: Result.failure(java.util.concurrent.TimeoutException("Cloud generation timed out after 25000ms"))
            val cloudText = res.getOrNull()
            if (!cloudText.isNullOrBlank()) {
                cloudText
            } else {
                buildExplicitAiErrorReply(
                    manager = manager,
                    effectiveKey = effectiveKey,
                    error = res.exceptionOrNull()
                )
            }
        } else {
            buildExplicitAiErrorReply(
                manager = manager,
                effectiveKey = effectiveKey,
                error = null
            )
        }

        val addedMsg = addRafelTextMessage(rawReply)
        return addedMsg.text
    }

    /**
     * Generates a voice fallback reply (STT -> Tool Check / Gemini REST API -> Text Response)
     * when Gemini Live WebSocket is disconnected or unavailable.
     */
    suspend fun generateVoiceFallbackReply(
        transcript: String,
        apiKey: String = "",
        toolEngine: ToolExecutionEngine? = null
    ): VoiceFallbackReplyResult {
        val clean = transcript.trim()
        if (clean.isBlank()) {
            return VoiceFallbackReplyResult(
                spokenText = "",
                source = "EMPTY",
                isError = false
            )
        }

        addUserVoiceMessage(clean)

        val rawClassified = AssistantIntentRouter.classifyIntent(clean)
        val classifiedIntent = if (toolEngine != null &&
            PhoneControlManager.pendingActionFlow.value != null &&
            isShortPendingConfirmation(clean) &&
            rawClassified.intent != AssistantIntent.CANCEL_ACTION
        ) {
            SemanticIntentResult(
                intent = AssistantIntent.CONFIRM_ACTION,
                explicitAction = true,
                target = null,
                secondaryData = null,
                confidence = 0.96f,
                reason = "Short confirmation reply for pending action"
            )
        } else {
            rawClassified
        }

        // 1. Check explicit device actions through the unified execution pipeline shared with Chat
        if (toolEngine != null && isActionIntent(classifiedIntent.intent)) {
            val outcome = executeUnifiedMappedAction(
                transcript = clean,
                intentResult = classifiedIntent,
                toolEngine = toolEngine,
                source = "voice_fallback"
            )
            if (outcome.handled) {
                startNewAssistantVoiceTurn()
                addRafelVoiceMessage(outcome.replyText)
                return VoiceFallbackReplyResult(
                    spokenText = outcome.replyText,
                    source = outcome.source,
                    isError = outcome.isError
                )
            }
        }

        // 1B. Live Self-Awareness capability queries
        if (classifiedIntent.intent == AssistantIntent.CAPABILITY_QUERY) {
            val replyText = resolveCapabilityQueryResponse(
                query = clean,
                apiKey = apiKey,
                recentHistory = _messages.value.dropLast(1)
            )
            val usedCloud = replyText.isNotBlank() &&
                aiModelManager.resolveEffectiveApiKey().let { apiKey.ifBlank { it } }.isNotBlank() &&
                aiModelManager.healthMonitor.isOnline.value
            startNewAssistantVoiceTurn()
            val added = addRafelVoiceMessage(replyText)
            return VoiceFallbackReplyResult(
                spokenText = added.text,
                source = if (usedCloud) "GEMINI_REST_SELF_AWARENESS" else "SELF_AWARENESS",
                isError = false
            )
        }

        // 2. Query real Gemini REST API with unified history, memory, preferences, and function calling
        val manager = aiModelManager
        val effectiveKey = apiKey.ifBlank { manager.resolveEffectiveApiKey() }
        val proxyOperational = com.example.ai.security.GeminiSecureGateway.isBackendProxyOperational()
        val history = _messages.value.dropLast(1)
        val recentTopic = history.takeLast(2).joinToString(" ") { it.text }
        val relevantMemPrompt = memoryManager.formatRelevantMemoryPrompt(clean, recentTopic)
        val activeRulesPrompt = buildActiveRulesAndPreferencesPrompt(clean)
        val restToolBundle = if (shouldAttachRestTools(clean, classifiedIntent.intent)) {
            buildRestToolExecutor(toolEngine, source = "voice_fallback", prompt = clean)
        } else {
            null
        }
        val enableSearchGrounding = restToolBundle == null &&
            VoiceConfig.isGoogleSearchGroundingEnabled(appContext) &&
            manager.healthMonitor.isOnline.value

        if ((effectiveKey.isNotBlank() || proxyOperational) &&
            manager.healthMonitor.isOnline.value &&
            manager.cloudInferenceEnabled.value
        ) {
            val res = withContext(Dispatchers.IO) {
                withTimeoutOrNull(25000L) {
                    resolveTextClient().generateResponse(
                        apiKey = effectiveKey,
                        recentHistory = history,
                        newPrompt = clean,
                        relevantMemorySummary = relevantMemPrompt,
                        enableSearchGrounding = enableSearchGrounding,
                        activeRulesPrompt = activeRulesPrompt,
                        functionDeclarations = restToolBundle?.first,
                        onExecuteFunctionCall = restToolBundle?.second
                    )
                }
            } ?: Result.failure(java.util.concurrent.TimeoutException("Voice fallback REST timed out after 25000ms"))

            val cloudText = res.getOrNull()
            if (!cloudText.isNullOrBlank()) {
                startNewAssistantVoiceTurn()
                val added = addRafelVoiceMessage(cloudText)
                return VoiceFallbackReplyResult(
                    spokenText = added.text,
                    source = "GEMINI_REST",
                    isError = false
                )
            }

            val errorMsg = buildExplicitAiErrorReply(manager, effectiveKey, res.exceptionOrNull())
            startNewAssistantVoiceTurn()
            addRafelVoiceMessage(errorMsg)
            return VoiceFallbackReplyResult(
                spokenText = errorMsg,
                source = com.example.voice.RafelLiveDiagnostics.actualResponseSource.value,
                isError = true
            )
        } else {
            val errorMsg = buildExplicitAiErrorReply(manager, effectiveKey, null)
            startNewAssistantVoiceTurn()
            addRafelVoiceMessage(errorMsg)
            return VoiceFallbackReplyResult(
                spokenText = errorMsg,
                source = com.example.voice.RafelLiveDiagnostics.actualResponseSource.value,
                isError = true
            )
        }
    }

    /**
     * Generates a proactive voice turn via real Gemini REST API when Live WebSocket is unavailable.
     * Never emits a disguised local template when API key is missing/invalid or cloud inference fails.
     */
    suspend fun generateProactiveTurnReply(
        proactivePrompt: String,
        suggestedOpeningLine: String,
        apiKey: String = ""
    ): String {
        val manager = aiModelManager
        val effectiveKey = apiKey.ifBlank { manager.resolveEffectiveApiKey() }
        val proxyOperational = com.example.ai.security.GeminiSecureGateway.isBackendProxyOperational()
        val history = _messages.value
        val lastUserText = history.lastOrNull { it.isUser }?.text.orEmpty()
        val recentTopic = history.takeLast(3).joinToString(" ") { it.text }
        val relevantMemPrompt = memoryManager.formatRelevantMemoryPrompt(lastUserText, recentTopic)
        val activeRulesPrompt = buildActiveRulesAndPreferencesPrompt()

        if ((effectiveKey.isNotBlank() || proxyOperational) &&
            manager.healthMonitor.isOnline.value &&
            manager.cloudInferenceEnabled.value
        ) {
            val res = withContext(Dispatchers.IO) {
                withTimeoutOrNull(25000L) {
                    resolveTextClient().generateResponse(
                        apiKey = effectiveKey,
                        recentHistory = history,
                        newPrompt = proactivePrompt,
                        relevantMemorySummary = relevantMemPrompt,
                        activeRulesPrompt = activeRulesPrompt
                    )
                }
            } ?: Result.failure(java.util.concurrent.TimeoutException("Proactive cloud generation timed out after 25000ms"))
            val cloudText = res.getOrNull()
            if (!cloudText.isNullOrBlank()) {
                startNewAssistantVoiceTurn()
                val addedMsg = addRafelVoiceMessage(cloudText)
                return addedMsg.text
            }
            buildExplicitAiErrorReply(manager, effectiveKey, res.exceptionOrNull())
            return ""
        } else {
            buildExplicitAiErrorReply(manager, effectiveKey, null)
            return ""
        }
    }

    private fun buildClarificationPrompt(intentResult: SemanticIntentResult): String? {
        return when (intentResult.intent) {
            AssistantIntent.SET_ALARM -> when {
                intentResult.target == "NEEDS_TIME" ->
                    "Kitne baje ka alarm lagana hai? (Jaise: subah 6:30 baje)"
                intentResult.secondaryData == "AMBIGUOUS_PERIOD" ->
                    "Kya aap ${intentResult.target} AM (subah) ya ${intentResult.target} PM (shaam/raat) ke liye alarm set karna chahte hain?"
                else -> null
            }
            AssistantIntent.SET_REMINDER -> if (intentResult.secondaryData == "NEEDS_TIME") {
                "Is reminder ko kis samay ya kitne minute baad set karna hai?"
            } else {
                null
            }
            else -> null
        }
    }

    private data class UnifiedMappedActionOutcome(
        val handled: Boolean,
        val replyText: String = "",
        val source: String = "DEVICE_TOOL",
        val isError: Boolean = false
    )

    private suspend fun executeUnifiedMappedAction(
        transcript: String,
        intentResult: SemanticIntentResult,
        toolEngine: ToolExecutionEngine,
        source: String
    ): UnifiedMappedActionOutcome {
        buildClarificationPrompt(intentResult)?.let { clarify ->
            return UnifiedMappedActionOutcome(
                handled = true,
                replyText = clarify,
                source = "DEVICE_TOOL_CLARIFICATION",
                isError = false
            )
        }
        val (toolName, rawArgs) = mapIntentToTool(intentResult)
            ?: return UnifiedMappedActionOutcome(handled = false)

        val toolArgs = if (intentResult.intent == AssistantIntent.CAMERA_SNAPSHOT && !rawArgs.containsKey("question")) {
            buildJsonObject {
                rawArgs.forEach { (k, v) -> put(k, v) }
                put("question", transcript)
            }
        } else {
            rawArgs
        }

        val turnIdPrefix = if (source == "voice_fallback") "voice_fallback" else "text"
        val turnContext = UserTurnContext(
            userTurnId = "${turnIdPrefix}_${System.currentTimeMillis()}",
            transcript = transcript,
            toolCallId = "call_${turnIdPrefix}_${System.currentTimeMillis()}"
        )

        val actionResult = toolEngine.executeStructured(toolName, toolArgs, turnContext)
        val execResult = actionResult.rawOutput

        // Clipboard Smart Transform (Translate / Formal Email) shared across Chat & Voice Fallback
        if (intentResult.intent == AssistantIntent.READ_CLIPBOARD &&
            execResult.startsWith("CLIPBOARD_TEXT:")
        ) {
            val clipText = execResult.removePrefix("CLIPBOARD_TEXT:").trim()
            val effectiveKey = aiModelManager.resolveEffectiveApiKey()
            val transformKind = intentResult.target ?: intentResult.secondaryData
            val instruction = when (transformKind) {
                "translate:english", "translate_en" ->
                    "Translate the following clipboard text cleanly into natural English:\n\n$clipText"
                "translate:hindi", "translate_hi" ->
                    "Translate the following clipboard text cleanly into natural Hindi/Hinglish:\n\n$clipText"
                "rewrite_formal_email", "formal_email" ->
                    "Convert the following clipboard text into a polite, well-structured formal email draft:\n\n$clipText"
                else -> null
            }
            if (instruction != null &&
                (effectiveKey.isNotBlank() || geminiTextClientOverride != null || com.example.ai.security.GeminiSecureGateway.isBackendProxyOperational()) &&
                aiModelManager.healthMonitor.isOnline.value
            ) {
                val res = withContext(Dispatchers.IO) {
                    withTimeoutOrNull(25000L) {
                        resolveTextClient().generateResponse(
                            apiKey = effectiveKey,
                            recentHistory = emptyList(),
                            newPrompt = instruction
                        )
                    }
                } ?: Result.failure(java.util.concurrent.TimeoutException("Clipboard transform timed out after 25000ms"))
                val transformed = res.getOrNull()?.trim()
                if (!transformed.isNullOrBlank()) {
                    return UnifiedMappedActionOutcome(
                        handled = true,
                        replyText = transformed,
                        source = "DEVICE_TOOL",
                        isError = false
                    )
                }
            }
        }

        val response = when (actionResult.status) {
            ActionStatus.FAILED, ActionStatus.NEEDS_PERMISSION -> {
                ToolSelfRecovery.buildHonestFailureExplanation(
                    toolName = toolName,
                    result = actionResult,
                    failureReason = null
                )
            }
            else -> formatToolConfirmation(intentResult.intent, intentResult.target, execResult, actionResult)
        }
        return UnifiedMappedActionOutcome(
            handled = true,
            replyText = response,
            source = "DEVICE_TOOL",
            isError = actionResult.status == ActionStatus.FAILED || actionResult.status == ActionStatus.NEEDS_PERMISSION
        )
    }

    private suspend fun handleChatToolAction(
        transcript: String,
        intentResult: SemanticIntentResult,
        toolEngine: ToolExecutionEngine
    ): Boolean {
        val outcome = executeUnifiedMappedAction(
            transcript = transcript,
            intentResult = intentResult,
            toolEngine = toolEngine,
            source = "chat"
        )
        if (!outcome.handled) return false
        addRafelTextMessage(outcome.replyText)
        return true
    }

    /**
     * Delivers the resumed execution result (or Hindi denial message) back into the active
     * Chat/Voice timeline once a permission prompt or Android Settings screen returns.
     */
    fun handleResumedToolOutcome(outcome: ResumedToolExecutionOutcome) {
        val msgText = outcome.userMessageHindi.trim()
        if (msgText.isBlank()) return
        val isVoiceSource = outcome.request.source.contains("voice", ignoreCase = true) ||
            outcome.request.source.contains("live", ignoreCase = true)
        if (isVoiceSource) {
            startNewAssistantVoiceTurn()
            addRafelVoiceMessage(msgText)
            RafelForegroundService.activeService?.speakOffline(msgText)
        } else {
            addRafelTextMessage(msgText)
        }
    }

    /**
     * Executes a single voice utterance (from OfflineSpeechManager / Voice Fallback) through
     * explicit device tools first, then real Gemini REST API — never faking AI replies when
     * API Key is missing or Gemini REST fails.
     */
    suspend fun executeOfflineVoiceUtterance(
        transcript: String,
        toolEngine: ToolExecutionEngine
    ): String {
        val clean = transcript.trim()
        if (clean.isBlank()) return "Kuch sunai nahi diya."
        val outcome = generateVoiceFallbackReply(
            transcript = clean,
            apiKey = aiModelManager.resolveEffectiveApiKey(),
            toolEngine = toolEngine
        )
        return outcome.spokenText.ifBlank { "Kuch sunai nahi diya." }
    }

    private fun isShortPendingConfirmation(text: String): Boolean {
        val norm = text.trim().lowercase(java.util.Locale.ROOT)
        return norm in setOf(
            "ok", "okay", "haan", "han", "yes", "confirm", "kar do", "kardo",
            "theek hai", "thik hai", "bhej do", "laga do", "हां", "ठीक है", "कर दो"
        )
    }

    private fun shouldAttachRestTools(prompt: String, intent: AssistantIntent): Boolean {
        if (intent == AssistantIntent.GREETING ||
            intent == AssistantIntent.CAPABILITY_QUERY ||
            intent == AssistantIntent.CANCEL_ACTION ||
            intent == AssistantIntent.STOP_LISTENING
        ) {
            return false
        }
        val classified = AssistantIntentRouter.classifyIntent(prompt)
        if (classified.explicitAction || isActionIntent(classified.intent)) return true
        if (AssistantIntentRouter.isCasualConversationalText(prompt)) return false
        val lower = prompt.lowercase(java.util.Locale.ROOT)
        val hasDeviceKeyword = listOf(
            "contact", "number", "call", "whatsapp", "sms", "message", "mail", "email",
            "torch", "flashlight", "volume", "brightness", "roshni", "alarm", "timer",
            "reminder", "note", "memory", "yaad", "battery", "storage", "network",
            "wifi", "bluetooth", "dnd", "silent", "hotspot", "rotate", "camera", "gallery",
            "photo", "location", "map", "browser", "clipboard", "expense", "kharch",
            "hisab", "routine", "briefing", "rule", "macro", "qr", "scan", "settings",
            "screen", "whiteboard", "sos", "sim", "kholo", "banao", "dikhao", "chalao",
            "lagao", "batao", "karo", "padho", "likho", "bhejo", "dabao", "tap", "click", "type", "swipe",
            "नंबर", "कॉल", "मैसेज", "बैटरी", "टॉर्च", "अलार्म", "टाइमर", "रिमाइंडर", "नोट",
            "खोलो", "बनाओ", "दिखाओ", "चलाओ", "लगाओ", "पढ़ो", "लिखो", "भेजो", "दबाओ", "टैप", "टाइप", "स्वाइप"
        ).any { lower.contains(it) }
        if (AssistantIntentRouter.isInformationalHowOrWhatQuestion(prompt) && !hasDeviceKeyword) {
            return false
        }
        return true
    }

    private fun buildRestToolExecutor(
        toolEngine: ToolExecutionEngine?,
        source: String,
        prompt: String
    ): Pair<JsonObject, suspend (String, JsonObject) -> String>? {
        if (toolEngine == null) return null
        val callCounter = java.util.concurrent.atomic.AtomicInteger(0)
        val sharedExecuted = java.util.Collections.synchronizedSet(mutableSetOf<String>())
        val sharedConsumed = java.util.concurrent.atomic.AtomicBoolean(false)
        val baseTurnId = "${source}_${System.currentTimeMillis()}"
        val executor: suspend (String, JsonObject) -> String = { fnName, fnArgs ->
            val idx = callCounter.incrementAndGet()
            val turnCtx = UserTurnContext(
                userTurnId = baseTurnId,
                transcript = prompt,
                toolCallId = "call_${source}_${idx}_${System.currentTimeMillis()}",
                consumedFlag = sharedConsumed,
                executedToolCallIds = sharedExecuted
            )
            toolEngine.execute(fnName, fnArgs, turnCtx)
        }
        return RafelToolDeclarations.restSafeToolsJson to executor
    }

    private fun isActionIntent(intent: AssistantIntent): Boolean {
        return when (intent) {
            AssistantIntent.OPEN_APP,
            AssistantIntent.SEARCH_CONTACTS,
            AssistantIntent.CALL_CONTACT,
            AssistantIntent.SEND_WHATSAPP,
            AssistantIntent.SEND_SMS,
            AssistantIntent.COMPOSE_MESSAGE,
            AssistantIntent.READ_MESSAGES,
            AssistantIntent.EXPLAIN_MESSAGE,
            AssistantIntent.CLEAR_MESSAGE_CACHE,
            AssistantIntent.SEND_EMAIL,
            AssistantIntent.SEARCH_YOUTUBE,
            AssistantIntent.DEVICE_CONTROL,
            AssistantIntent.SET_ALARM,
            AssistantIntent.SET_TIMER,
            AssistantIntent.TOGGLE_SETTING,
            AssistantIntent.MEDIA_CONTROL,
            AssistantIntent.DEVICE_STATUS,
            AssistantIntent.SAVE_NOTE,
            AssistantIntent.GET_NOTES,
            AssistantIntent.SET_REMINDER,
            AssistantIntent.READ_SCREEN_TEXT,
            AssistantIntent.ACCESSIBILITY_GESTURE,
            AssistantIntent.RECENT_CALLS,
            AssistantIntent.DESCRIBE_SCREEN,
            AssistantIntent.STOP_SCREEN_SHARE,
            AssistantIntent.CONFIRM_ACTION,
            AssistantIntent.CANCEL_ACTION,
            AssistantIntent.START_CAMERA_VISION,
            AssistantIntent.STOP_CAMERA_VISION,
            AssistantIntent.CAMERA_SNAPSHOT,
            AssistantIntent.ANNOUNCE_INCOMING_CALL,
            AssistantIntent.INCOMING_CALL_ACTION,
            AssistantIntent.SET_DRIVING_MODE,
            AssistantIntent.RUN_ROUTINE,
            AssistantIntent.DAILY_BRIEFING,
            AssistantIntent.DEEP_LINK_ACTION,
            AssistantIntent.READ_CLIPBOARD,
            AssistantIntent.WRITE_CLIPBOARD,
            AssistantIntent.LOG_EXPENSE,
            AssistantIntent.EXPENSE_SUMMARY,
            AssistantIntent.SAVE_USER_RULE,
            AssistantIntent.LIST_USER_RULES,
            AssistantIntent.DELETE_USER_RULE,
            AssistantIntent.RUN_MACRO,
            AssistantIntent.SCAN_QR_BARCODE,
            AssistantIntent.FLIP_CAMERA,
            AssistantIntent.PLAY_MUSIC_VIBE,
            AssistantIntent.SHOW_WHITEBOARD,
            AssistantIntent.SCHEDULE_DAILY_TASK,
            AssistantIntent.OPEN_IN_BROWSER,
            AssistantIntent.CONFIGURE_AUTO_REPLY,
            AssistantIntent.SUMMARIZE_GROUP_MESSAGES,
            AssistantIntent.TRIGGER_SOS,
            AssistantIntent.CONNECT_COMPOSIO_APP,
            AssistantIntent.LIST_COMPOSIO_APPS,
            AssistantIntent.EXECUTE_COMPOSIO_ACTION,
            AssistantIntent.SAVE_MEMORY,
            AssistantIntent.RECALL_MEMORY -> true
            else -> false
        }
    }

    private fun mapIntentToTool(intentResult: SemanticIntentResult): Pair<String, JsonObject>? {
        return when (intentResult.intent) {
            AssistantIntent.OPEN_APP -> {
                val targetApp = intentResult.target ?: "Settings"
                Pair("openApp", buildJsonObject {
                    put("appName", targetApp)
                })
            }
            AssistantIntent.SEARCH_CONTACTS -> {
                val query = intentResult.target ?: return null
                Pair("searchContacts", buildJsonObject {
                    put("query", query)
                })
            }
            AssistantIntent.CALL_CONTACT -> {
                val contact = intentResult.target ?: return null
                Pair("searchAndCallContact", buildJsonObject {
                    put("contactName", contact)
                    put("useDialer", false)
                })
            }
            AssistantIntent.SEND_WHATSAPP -> {
                val contact = intentResult.target ?: return null
                val msg = intentResult.secondaryData ?: ""
                Pair("sendWhatsAppMessage", buildJsonObject {
                    put("contactName", contact)
                    put("message", msg)
                })
            }
            AssistantIntent.SEND_SMS -> {
                val contact = intentResult.target ?: return null
                val msg = intentResult.secondaryData ?: ""
                Pair("sendSms", buildJsonObject {
                    put("contactName", contact)
                    put("message", msg)
                    put("confirmed", false)
                })
            }
            AssistantIntent.COMPOSE_MESSAGE -> {
                val contact = intentResult.target ?: return null
                val parts = (intentResult.secondaryData ?: "WhatsApp:::").split(":::", limit = 2)
                val platform = parts.getOrNull(0)?.ifBlank { "WhatsApp" } ?: "WhatsApp"
                val msg = parts.getOrNull(1) ?: ""
                Pair("composeMessage", buildJsonObject {
                    put("platform", platform)
                    put("recipient", contact)
                    put("message", msg)
                })
            }
            AssistantIntent.READ_MESSAGES -> {
                val platform = intentResult.target
                Pair("readRecentMessages", buildJsonObject {
                    if (!platform.isNullOrBlank()) {
                        put("platform", platform)
                    }
                    put("limit", 3)
                })
            }
            AssistantIntent.EXPLAIN_MESSAGE -> {
                Pair("explainMessage", buildJsonObject {})
            }
            AssistantIntent.CLEAR_MESSAGE_CACHE -> {
                Pair("clearMessageCache", buildJsonObject {})
            }
            AssistantIntent.SEND_EMAIL -> {
                val recipient = intentResult.target ?: return null
                val body = intentResult.secondaryData ?: ""
                Pair("sendGmail", buildJsonObject {
                    put("recipientEmail", recipient)
                    put("subject", "Message from Rafel")
                    put("body", body)
                })
            }
            AssistantIntent.SEARCH_YOUTUBE -> {
                val query = intentResult.target ?: return null
                Pair("searchYouTube", buildJsonObject { put("query", query) })
            }
            AssistantIntent.DEVICE_CONTROL -> {
                when (intentResult.target) {
                    "torch_on" -> Pair("toggleTorch", buildJsonObject { put("state", "on") })
                    "torch_off" -> Pair("toggleTorch", buildJsonObject { put("state", "off") })
                    "torch_toggle" -> Pair("toggleTorch", buildJsonObject { put("state", "toggle") })
                    "volume" -> Pair("adjustVolume", buildJsonObject { put("direction", intentResult.secondaryData ?: "up") })
                    "volume_percent" -> {
                        val pct = intentResult.secondaryData?.toIntOrNull()?.coerceIn(0, 100) ?: 50
                        Pair("setVolumePercent", buildJsonObject { put("percent", pct) })
                    }
                    "brightness" -> {
                        val level = intentResult.secondaryData?.toIntOrNull()?.coerceIn(0, 100) ?: 50
                        Pair("setBrightness", buildJsonObject { put("level", level) })
                    }
                    "sim" -> Pair("getSimCardInfo", buildJsonObject {})
                    "maps", "navigate" -> {
                        val destination = intentResult.secondaryData?.trim()
                        if (destination.isNullOrBlank()) null
                        else Pair("openMaps", buildJsonObject { put("destination", destination) })
                    }
                    "play_media" -> {
                        val mediaQuery = intentResult.secondaryData?.trim()
                        if (mediaQuery.isNullOrBlank()) null
                        else Pair("playMedia", buildJsonObject { put("query", mediaQuery) })
                    }
                    "location" -> Pair("getCurrentLocation", buildJsonObject {})
                    "notifications" -> Pair("openNotificationPanel", buildJsonObject {})
                    "quick_settings" -> Pair("openQuickSettings", buildJsonObject {})
                    "click" -> {
                        val clickText = intentResult.secondaryData
                        if (clickText.isNullOrBlank()) null
                        else Pair("clickTextOnScreen", buildJsonObject { put("text", clickText) })
                    }
                    "show_numbers" -> Pair("performAccessibilityAction", buildJsonObject { put("actionType", "show_numbers") })
                    "hide_numbers" -> Pair("performAccessibilityAction", buildJsonObject { put("actionType", "hide_numbers") })
                    "tap_number" -> {
                        val num = intentResult.secondaryData?.toIntOrNull() ?: return null
                        Pair("performAccessibilityAction", buildJsonObject {
                            put("actionType", "tap_number")
                            put("elementNumber", num)
                        })
                    }
                    "type_text" -> {
                        val rawSec = intentResult.secondaryData ?: return null
                        if (rawSec.contains(":::")) {
                            val parts = rawSec.split(":::", limit = 2)
                            val fieldNum = parts[0].toIntOrNull()
                            val textVal = parts.getOrNull(1).orEmpty()
                            if (textVal.isBlank()) null
                            else Pair("performAccessibilityAction", buildJsonObject {
                                put("actionType", "type_text")
                                put("targetText", textVal)
                                if (fieldNum != null && fieldNum > 0) put("elementNumber", fieldNum)
                            })
                        } else {
                            Pair("performAccessibilityAction", buildJsonObject {
                                put("actionType", "type_text")
                                put("targetText", rawSec)
                            })
                        }
                    }
                    "accessibility_nav" -> Pair("performAccessibilityAction", buildJsonObject { put("actionType", intentResult.secondaryData ?: "back") })
                    else -> null
                }
            }
            AssistantIntent.SET_ALARM -> {
                val timeParts = (intentResult.target ?: "07:00").split(":")
                val hour = timeParts.getOrNull(0)?.toIntOrNull()?.coerceIn(0, 23) ?: 7
                val minute = timeParts.getOrNull(1)?.toIntOrNull()?.coerceIn(0, 59) ?: 0
                Pair("setAlarm", buildJsonObject {
                    put("hour", hour)
                    put("minute", minute)
                    if (!intentResult.secondaryData.isNullOrBlank()) {
                        put("label", intentResult.secondaryData)
                    }
                })
            }
            AssistantIntent.SET_TIMER -> {
                val seconds = intentResult.target?.toIntOrNull()?.coerceAtLeast(1) ?: 300
                Pair("setTimer", buildJsonObject {
                    put("seconds", seconds)
                    if (!intentResult.secondaryData.isNullOrBlank()) {
                        put("label", intentResult.secondaryData)
                    }
                })
            }
            AssistantIntent.TOGGLE_SETTING -> {
                val setting = intentResult.target ?: "wifi"
                val state = intentResult.secondaryData ?: "on"
                Pair("toggleDeviceSetting", buildJsonObject {
                    put("setting", setting)
                    put("state", state)
                })
            }
            AssistantIntent.MEDIA_CONTROL -> {
                val action = intentResult.target ?: "pause"
                Pair("controlMedia", buildJsonObject { put("action", action) })
            }
            AssistantIntent.DEVICE_STATUS -> {
                val type = intentResult.target ?: "all"
                Pair("getDeviceStatus", buildJsonObject { put("type", type) })
            }
            AssistantIntent.SAVE_NOTE -> {
                val content = intentResult.target ?: return null
                Pair("saveNote", buildJsonObject { put("content", content) })
            }
            AssistantIntent.GET_NOTES -> {
                val query = intentResult.target.orEmpty()
                Pair("getNotes", buildJsonObject {
                    if (query.isNotBlank()) put("query", query)
                })
            }
            AssistantIntent.SET_REMINDER -> {
                val title = intentResult.target ?: return null
                val meta = intentResult.secondaryData.orEmpty()
                Pair("setReminder", buildJsonObject {
                    put("title", title)
                    when {
                        meta.startsWith("delay:") -> {
                            val mins = meta.removePrefix("delay:").toIntOrNull() ?: 15
                            put("delayMinutes", mins)
                        }
                        meta.startsWith("time:") -> {
                            val ms = meta.removePrefix("time:").toLongOrNull()
                            if (ms != null) put("triggerAtMillis", ms)
                        }
                    }
                })
            }
            AssistantIntent.READ_SCREEN_TEXT -> {
                Pair("readScreenText", buildJsonObject {})
            }
            AssistantIntent.ACCESSIBILITY_GESTURE -> {
                val action = intentResult.target ?: "back"
                Pair("accessibilityGesture", buildJsonObject { put("action", action) })
            }
            AssistantIntent.RECENT_CALLS -> {
                val filter = intentResult.target ?: "all"
                val limit = intentResult.secondaryData?.toIntOrNull() ?: 5
                Pair("getRecentCalls", buildJsonObject {
                    put("filter", filter)
                    put("limit", limit)
                })
            }
            AssistantIntent.DESCRIBE_SCREEN -> {
                Pair("describeScreen", buildJsonObject {})
            }
            AssistantIntent.STOP_SCREEN_SHARE -> {
                Pair("stopScreenShare", buildJsonObject {})
            }
            AssistantIntent.CONFIRM_ACTION -> {
                Pair("confirmPendingAction", buildJsonObject {})
            }
            AssistantIntent.CANCEL_ACTION -> {
                Pair("cancelPendingAction", buildJsonObject {})
            }
            AssistantIntent.START_CAMERA_VISION -> {
                Pair("startCameraVision", buildJsonObject {})
            }
            AssistantIntent.STOP_CAMERA_VISION -> {
                Pair("stopCameraVision", buildJsonObject {})
            }
            AssistantIntent.CAMERA_SNAPSHOT -> {
                Pair("captureCameraSnapshot", buildJsonObject {})
            }
            AssistantIntent.ANNOUNCE_INCOMING_CALL -> {
                Pair("announceIncomingCall", buildJsonObject {})
            }
            AssistantIntent.INCOMING_CALL_ACTION -> {
                val action = intentResult.target ?: "silence"
                val sec = intentResult.secondaryData.orEmpty()
                val parts = sec.split(":::", limit = 2)
                val channel = parts.getOrNull(0)?.takeIf { it.isNotBlank() }
                val replyMsg = parts.getOrNull(1)?.takeIf { it.isNotBlank() }
                Pair("handleIncomingCallAction", buildJsonObject {
                    put("action", action)
                    if (replyMsg != null) put("replyMessage", replyMsg)
                    if (channel != null) put("channel", channel)
                })
            }
            AssistantIntent.SET_DRIVING_MODE -> {
                val enabled = !intentResult.target.equals("off", ignoreCase = true)
                Pair("setDrivingMode", buildJsonObject { put("enabled", enabled) })
            }
            AssistantIntent.RUN_ROUTINE -> {
                val routineName = intentResult.target ?: "good_night"
                Pair("runRoutine", buildJsonObject {
                    put("routineName", routineName)
                    if (!intentResult.secondaryData.isNullOrBlank()) {
                        put("destination", intentResult.secondaryData)
                    }
                })
            }
            AssistantIntent.DAILY_BRIEFING -> {
                Pair("getDailyBriefing", buildJsonObject {})
            }
            AssistantIntent.DEEP_LINK_ACTION -> {
                val app = intentResult.target ?: "google_maps"
                val sec = intentResult.secondaryData.orEmpty()
                val parts = sec.split(":::", limit = 2)
                val action = parts.getOrNull(0)?.ifBlank { "search" } ?: "search"
                val query = parts.getOrNull(1).orEmpty().ifBlank { app }
                Pair("deepLinkAction", buildJsonObject {
                    put("app", app)
                    put("action", action)
                    put("query", query)
                })
            }
            AssistantIntent.READ_CLIPBOARD -> {
                Pair("readClipboard", buildJsonObject {})
            }
            AssistantIntent.WRITE_CLIPBOARD -> {
                val textToCopy = intentResult.target ?: return null
                Pair("writeClipboard", buildJsonObject { put("text", textToCopy) })
            }
            AssistantIntent.LOG_EXPENSE -> {
                val raw = intentResult.target ?: return null
                Pair("logExpense", buildJsonObject { put("rawText", raw) })
            }
            AssistantIntent.EXPENSE_SUMMARY -> {
                val period = intentResult.target ?: "month"
                Pair("getExpenseSummary", buildJsonObject { put("period", period) })
            }
            AssistantIntent.SAVE_USER_RULE -> {
                val ruleText = intentResult.target ?: return null
                val category = intentResult.secondaryData ?: "general"
                Pair("saveUserRule", buildJsonObject {
                    put("ruleText", ruleText)
                    put("category", category)
                })
            }
            AssistantIntent.LIST_USER_RULES -> {
                Pair("listUserRules", buildJsonObject {})
            }
            AssistantIntent.DELETE_USER_RULE -> {
                val query = intentResult.target ?: return null
                Pair("deleteUserRule", buildJsonObject { put("queryOrId", query) })
            }
            AssistantIntent.RUN_MACRO -> {
                val macroName = intentResult.target ?: return null
                Pair("runMacro", buildJsonObject { put("macroName", macroName) })
            }
            AssistantIntent.SCAN_QR_BARCODE -> {
                Pair("scanQrBarcode", buildJsonObject {})
            }
            AssistantIntent.FLIP_CAMERA -> {
                Pair("flipCamera", buildJsonObject {})
            }
            AssistantIntent.PLAY_MUSIC_VIBE -> {
                val vibe = intentResult.target ?: "chill"
                Pair("playMusicVibe", buildJsonObject { put("vibe", vibe) })
            }
            AssistantIntent.SHOW_WHITEBOARD -> {
                val topic = intentResult.target ?: "Study Whiteboard"
                Pair("showWhiteboard", buildJsonObject {
                    put("topic", topic)
                    put("summary", intentResult.secondaryData ?: "")
                })
            }
            AssistantIntent.SCHEDULE_DAILY_TASK -> {
                val timeParts = (intentResult.target ?: "08:00").split(":")
                val hour = timeParts.getOrNull(0)?.toIntOrNull()?.coerceIn(0, 23) ?: 8
                val minute = timeParts.getOrNull(1)?.toIntOrNull()?.coerceIn(0, 59) ?: 0
                val metaParts = (intentResult.secondaryData ?: "NOTIFICATION:::Daily Task").split(":::", limit = 2)
                val actionType = metaParts.getOrNull(0)?.ifBlank { "NOTIFICATION" } ?: "NOTIFICATION"
                val title = metaParts.getOrNull(1)?.ifBlank { "Daily Task" } ?: "Daily Task"
                Pair("scheduleDailyTask", buildJsonObject {
                    put("title", title)
                    put("hour", hour)
                    put("minute", minute)
                    put("actionType", actionType)
                })
            }
            AssistantIntent.OPEN_IN_BROWSER -> {
                val url = intentResult.target ?: "https://www.google.com"
                Pair("openInBrowser", buildJsonObject { put("url", url) })
            }
            AssistantIntent.CONFIGURE_AUTO_REPLY -> {
                val mode = intentResult.target ?: "custom"
                Pair("configureAutoReply", buildJsonObject { put("mode", mode) })
            }
            AssistantIntent.SUMMARIZE_GROUP_MESSAGES -> {
                Pair("summarizeGroupMessages", buildJsonObject {
                    if (!intentResult.target.isNullOrBlank()) {
                        put("groupName", intentResult.target)
                    }
                })
            }
            AssistantIntent.TRIGGER_SOS -> {
                Pair("triggerSos", buildJsonObject {})
            }
            AssistantIntent.CONNECT_COMPOSIO_APP -> {
                val appName = intentResult.target?.ifBlank { "all" } ?: "all"
                Pair("connectAppViaComposio", buildJsonObject { put("appName", appName) })
            }
            AssistantIntent.LIST_COMPOSIO_APPS -> {
                Pair("listConnectedComposioApps", buildJsonObject {})
            }
            AssistantIntent.EXECUTE_COMPOSIO_ACTION -> {
                val appName = intentResult.target ?: return null
                val sec = intentResult.secondaryData.orEmpty()
                val parts = sec.split(":::", limit = 2)
                val toolSlug = parts.getOrNull(0).orEmpty()
                val argsJson = parts.getOrNull(1)
                Pair("executeComposioAction", buildJsonObject {
                    put("appName", appName)
                    put("toolSlug", toolSlug)
                    if (!argsJson.isNullOrBlank()) put("argumentsJson", argsJson)
                })
            }
            AssistantIntent.SAVE_MEMORY -> {
                val fact = intentResult.target ?: return null
                Pair("saveMemory", buildJsonObject { put("fact", fact) })
            }
            AssistantIntent.RECALL_MEMORY -> {
                Pair("recallMemory", buildJsonObject {
                    if (!intentResult.target.isNullOrBlank()) put("query", intentResult.target)
                    if (!intentResult.secondaryData.isNullOrBlank()) put("timePeriod", intentResult.secondaryData)
                })
            }
            else -> null
        }
    }

    private suspend fun resolveCapabilityQueryResponse(
        query: String,
        apiKey: String,
        recentHistory: List<UnifiedMessage>
    ): String {
        val awareness = com.example.capability.SelfAwarenessEngine.getInstance(appContext)
        val snapshot = awareness.refresh()
        val manager = aiModelManager
        val effectiveKey = apiKey.ifBlank { manager.resolveEffectiveApiKey() }
        val proxyOperational = com.example.ai.security.GeminiSecureGateway.isBackendProxyOperational()
        val canUseCloud = (effectiveKey.isNotBlank() || proxyOperational || geminiTextClientOverride != null) &&
            manager.healthMonitor.isOnline.value &&
            manager.cloudInferenceEnabled.value

        val cloudReply = if (canUseCloud) {
            val groundedContext = buildActiveRulesAndPreferencesPrompt(
                userQuery = query,
                forceFullCapabilityContext = true,
                reportSnapshot = snapshot
            )
            val res = withContext(Dispatchers.IO) {
                withTimeoutOrNull(25000L) {
                    resolveTextClient().generateResponse(
                        apiKey = effectiveKey,
                        recentHistory = recentHistory,
                        newPrompt = query,
                        relevantMemorySummary = memoryManager.formatRelevantMemoryPrompt(query, ""),
                        enableSearchGrounding = false,
                        activeRulesPrompt = groundedContext
                    )
                }
            }
            res?.getOrNull()?.trim()
        } else {
            null
        }
        return awareness.formatAuthoritativeAiCapabilityResponse(
            query = query,
            cloudReply = cloudReply,
            reportSnapshot = snapshot
        )
    }

    private fun buildActiveRulesAndPreferencesPrompt(
        userQuery: String = "",
        forceFullCapabilityContext: Boolean = false,
        reportSnapshot: com.example.capability.SelfAwarenessReport? = null
    ): String {
        val rulesPrompt = com.example.memory.UserRuleManager.getInstance(appContext).formatActiveRulesPrompt()
        val userName = VoiceConfig.getUserName(appContext)
        val persona = VoiceConfig.getPersonaStyle(appContext)
        val language = VoiceConfig.getPreferredLanguage(appContext)
        val awareness = com.example.capability.SelfAwarenessEngine.getInstance(appContext)
        val shouldIncludeCapabilityContext = forceFullCapabilityContext ||
            (userQuery.isNotBlank() && (
                com.example.capability.SelfAwarenessEngine.isCapabilityQuery(userQuery) ||
                    awareness.matchCapabilitiesInQuery(userQuery).isNotEmpty()
                ))
        return buildString {
            if (userName.isNotBlank()) append("User name: $userName. ")
            append("Tone: $persona. Language preference: $language.")
            if (rulesPrompt.isNotBlank()) {
                append("\n").append(rulesPrompt)
            }
            if (shouldIncludeCapabilityContext) {
                append("\n\n").append(awareness.buildCapabilityContextForAi(userQuery, reportSnapshot))
            }
        }
    }

    private fun formatToolConfirmation(
        intent: AssistantIntent,
        target: String?,
        execResult: String,
        actionResult: com.example.tools.ActionResult? = null
    ): String {
        val structured = actionResult ?: com.example.tools.ActionResult.fromRawOutput(intent.name, execResult)
        if (structured.status != com.example.tools.ActionStatus.SUCCESS) {
            return structured.toUserFacingMessage()
        }
        return when (intent) {
            AssistantIntent.OPEN_APP -> structured.toUserFacingMessage()
            AssistantIntent.CALL_CONTACT,
            AssistantIntent.SEND_WHATSAPP,
            AssistantIntent.SEND_SMS,
            AssistantIntent.COMPOSE_MESSAGE,
            AssistantIntent.SAVE_MEMORY,
            AssistantIntent.RECALL_MEMORY,
            AssistantIntent.SET_ALARM,
            AssistantIntent.SET_TIMER,
            AssistantIntent.TOGGLE_SETTING,
            AssistantIntent.DEVICE_CONTROL,
            AssistantIntent.SET_REMINDER -> structured.toUserFacingMessage()
            AssistantIntent.READ_CLIPBOARD -> execResult
                .removePrefix("CLIPBOARD_TEXT: ")
                .removePrefix("CLIPBOARD_EMPTY: ")
                .removePrefix("CLIPBOARD_RESTRICTED: ")
            AssistantIntent.SEARCH_YOUTUBE -> structured.toUserFacingMessage()
            else -> structured.toUserFacingMessage()
        }
    }

    /**
     * Formats recent conversation turns, relevant memories, and turn style guidance
     * to inject into Gemini Live setup instructions and prompt continuation.
     */
    fun formatPromptContext(limit: Int = 10): String {
        val recent = _messages.value.takeLast(limit)
        val latestUserMsg = recent.lastOrNull { it.isUser }?.text.orEmpty()
        val priorHistory = if (recent.lastOrNull()?.isUser == true) recent.dropLast(1) else recent
        val transition = NaturalConversationEngine.detectTopicTransition(latestUserMsg, priorHistory)
        val recentTopicText = if (transition == TopicTransition.EXPLICIT_TOPIC_SHIFT || transition == TopicTransition.NEW_TOPIC) {
            ""
        } else {
            priorHistory.takeLast(2).joinToString(" ") { it.text }
        }
        val relevantMemories = memoryManager.formatRelevantMemoryPrompt(latestUserMsg, recentTopicText)

        if (recent.isEmpty() && relevantMemories.isBlank()) return ""

        val sb = StringBuilder()
        if (recent.isNotEmpty()) {
            sb.append("PAST CONVERSATION HISTORY (CHRONOLOGICAL ORDER — OLDEST TO NEWEST):\n")
            recent.forEach { msg ->
                val speaker = if (msg.isUser) "User" else "Rafel"
                sb.append("- ").append(speaker).append(": \"").append(msg.text).append("\"\n")
            }
        }
        if (relevantMemories.isNotBlank()) {
            sb.append("\nRELEVANT SAVED USER MEMORIES (use ONLY when naturally relevant to current topic):\n")
            sb.append("- ").append(relevantMemories).append("\n")
        }
        if (latestUserMsg.isNotBlank()) {
            sb.append("\n").append(
                PersonaSettings.buildDynamicTurnGuidance(
                    userMessage = latestUserMsg,
                    recentMessages = priorHistory,
                    relevantMemorySummary = relevantMemories
                )
            ).append("\n")
        }
        sb.append("\nIMPORTANT CONTINUITY & RELEVANCE RULES:\n")
        sb.append("1. Before replying, understand the exact meaning and intent of the latest user message.\n")
        sb.append("2. Respond directly to what the user just said. Never insert unrelated food items, memories, or generic advice.\n")
        sb.append("3. Understand short replies ('hmm', 'achha', 'haan', 'nahi', 'pata nahi', 'kuch nahi') in the context of the immediate previous turn.\n")
        sb.append("4. When the user shifts topics, pivot immediately without dragging in old topics.\n")
        sb.append("5. If the user's meaning or reference is unclear, ask a natural clarification instead of guessing.")
        return sb.toString()
    }

    /**
     * Lightweight chronological conversation + user-memory summary for Gemini Live voice setup.
     * Keeps chat-to-voice continuity intact without injecting stale single-turn guidance or heavy rule walls
     * that can make native audio models sound stiff or scripted.
     */
    fun formatVoiceHistoryContext(limit: Int = 10): String {
        val recent = _messages.value.takeLast(limit)
        val latestUserMsg = recent.lastOrNull { it.isUser }?.text.orEmpty()
        val recentTopicText = recent.takeLast(3).joinToString(" ") { it.text }
        val relevantMemories = memoryManager.formatRelevantMemoryPrompt(latestUserMsg, recentTopicText)

        if (recent.isEmpty() && relevantMemories.isBlank()) return ""

        val sb = StringBuilder()
        if (recent.isNotEmpty()) {
            sb.append("RECENT CHAT & VOICE HISTORY (remember naturally if referenced):\n")
            recent.forEach { msg ->
                val speaker = if (msg.isUser) "User" else "Rafel"
                sb.append("$speaker: ${msg.text}\n")
            }
        }
        if (relevantMemories.isNotBlank()) {
            sb.append("KNOWN ABOUT USER (bring up only when it fits naturally): ")
                .append(relevantMemories.take(300))
        }
        return sb.toString().trim()
    }

    fun getDebugHistoryRedacted(limit: Int = 10): List<String> {
        val recent = _messages.value.takeLast(limit)
        return recent.map { msg ->
            val speaker = if (msg.isUser) "USER" else "RAFEL"
            val redactedText = msg.text
                .replace(Regex("\\b[6-9]\\d{9}\\b"), "[PHONE_REDACTED]")
                .replace(Regex("\\b[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}\\b"), "[EMAIL_REDACTED]")
            "$speaker: \"$redactedText\""
        }
    }

    fun clearAllHistory() {
        _messages.value = emptyList()
        memoryManager.clearAllMemories()
        scope.launch {
            try {
                memoryDao.clearAllTurns()
            } catch (e: Exception) {
                RafelLogger.logError("Failed to clear memory database", e)
            }
        }
    }

    private fun appendMessage(msg: UnifiedMessage) {
        val current = _messages.value
        val updated = if (current.size >= 80) {
            current.drop(current.size - 79) + msg
        } else {
            current + msg
        }
        _messages.value = updated
    }

    private fun updateMessageTextById(id: String, newText: String) {
        val current = _messages.value
        val idx = current.indexOfLast { it.id == id }
        if (idx >= 0) {
            val updated = current.toMutableList()
            updated[idx] = updated[idx].copy(text = newText)
            _messages.value = updated
        }
    }

    private fun persistTurn(role: String, text: String, messageType: String, timestamp: Long) {
        scope.launch {
            try {
                memoryDao.insertTurn(
                    ConversationTurnEntity(
                        role = role,
                        text = text,
                        messageType = messageType,
                        timestamp = timestamp
                    )
                )
            } catch (e: Exception) {
                RafelLogger.logError("Failed to persist conversation turn", e)
            }
        }
    }

    companion object {
        @Volatile
        private var INSTANCE: RafelConversationManager? = null

        fun getInstance(context: Context): RafelConversationManager {
            return INSTANCE ?: synchronized(this) {
                val inst = RafelConversationManager(context.applicationContext)
                INSTANCE = inst
                inst
            }
        }
    }
}
