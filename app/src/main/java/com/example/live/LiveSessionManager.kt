package com.example.live

import android.content.Context
import android.util.Base64
import com.example.BuildConfig
import com.example.conversation.RafelConversationManager
import com.example.tools.ActionResult
import com.example.tools.ActionStatus
import com.example.tools.ToolExecutionEngine
import com.example.tools.ToolExecutionTracker
import com.example.tools.ToolSelfRecovery
import com.example.tools.UserTurnContext
import com.example.voice.RafelLiveDiagnostics
import com.example.voice.RafelLogger
import com.example.voice.RafelVoiceState
import com.example.voice.VoiceConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.*
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Manages the real-time bidirectional WebSocket session with Gemini Live API for Rafel.
 *
 * Capabilities:
 * - Native streaming audio input (16kHz PCM) and output (24kHz PCM).
 * - Response generation tracking to cleanly isolate responses and ignore interrupted turns.
 * - System instructions optimized for Hindi, Hinglish, and English real-time conversations.
 * - Tool calling for Android device interactions.
 */
class LiveSessionManager(
    private val context: Context,
    private val toolEngine: ToolExecutionEngine,
    private val onAudioOut: (generationId: Long, audioData: ByteArray) -> Unit,
    private val onTurnComplete: (generationId: Long) -> Unit = {},
    private val onServerInterrupted: () -> Unit = {},
    private val onStateChange: (RafelVoiceState) -> Unit = {}
) {
    private val _rafelState = MutableStateFlow(RafelVoiceState.IDLE)
    val rafelState: StateFlow<RafelVoiceState> = _rafelState.asStateFlow()

    private val _messages = MutableStateFlow<List<String>>(emptyList())
    val messages: StateFlow<List<String>> = _messages.asStateFlow()

    @Volatile private var webSocket: WebSocket? = null
    private val client = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .pingInterval(15, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    private val scope = CoroutineScope(Dispatchers.IO + Job())
    private val json = Json { ignoreUnknownKeys = true }

    @Volatile private var isSetupComplete = false
    @Volatile private var useMinimalSetupFallback = false
    private val attemptedLiveModels = java.util.Collections.synchronizedSet(linkedSetOf<String>())
    val currentGenerationId = AtomicLong(1L)
    val currentSessionId = AtomicLong(100L)
    private var isConnecting = false
    @Volatile private var activeModelInUse = VoiceConfig.GEMINI_LIVE_MODEL
    private val aiModelManager get() = com.example.ai.router.AIModelManager.getInstance(context)
    private val sessionConnectStartTimeMs = AtomicLong(0L)
    private val turnRequestSentTimeMs = AtomicLong(0L)
    private val currentTurnTtfrMs = AtomicLong(0L)
    private val currentTurnTtfaMs = AtomicLong(0L)
    var wsEndpointOverride: String? = null

    val modelTurnChunkCount = AtomicInteger(0)
    val modelTurnTotalAudioBytes = AtomicLong(0L)
    val modelTurnInProgress = AtomicBoolean(false)
    private val pendingToolCallCount = AtomicInteger(0)
    private val cancelledToolCallIds = java.util.Collections.synchronizedSet(mutableSetOf<String>())
    private val postSetupReconnectCount = AtomicInteger(0)
    private var connectWatchdogJob: Job? = null
    var connectTimeoutMs: Long = 10000L
    var getPlaybackQueueBytes: (() -> Long)? = null
    var onSessionReady: (() -> Unit)? = null
    var onLiveSessionUnavailable: ((reason: String, isAuthError: Boolean) -> Unit)? = null
    @Volatile private var forceNewUiAssistantLine = false

    fun hasPendingToolCall(): Boolean = pendingToolCallCount.get() > 0

    fun getCurrentTurnAudioBytes(): Long = activeTurnAudioBytes

    fun getActiveModelInUse(): String = activeModelInUse

    internal fun isUsingMinimalSetupFallbackForTesting(): Boolean = useMinimalSetupFallback

    private companion object {
        const val MAX_POST_SETUP_RECONNECTS = 2
        const val TOOL_EXECUTION_TIMEOUT_MS = 18000L
    }

    private var lastReceivedServerMessageType = "NONE"
    private val recentServerMessages = java.util.concurrent.ConcurrentLinkedQueue<String>()

    private fun recordRecentServerMessage(summary: String) {
        recentServerMessages.offer(summary)
        while (recentServerMessages.size > 10) {
            recentServerMessages.poll()
        }
    }

    private fun extractMessageType(text: String): String {
        return try {
            val element = json.parseToJsonElement(text).jsonObject
            val keys = mutableListOf<String>()
            if (element.containsKey("serverContent") || element.containsKey("server_content")) {
                val sc = (element["serverContent"] ?: element["server_content"])?.jsonObject
                val scKeys = sc?.keys ?: emptySet()
                keys.add("serverContent(${scKeys.joinToString(",")})")
            }
            if (element.containsKey("setupComplete") || element.containsKey("setup_complete")) {
                keys.add("setupComplete")
            }
            if (element.containsKey("toolCall") || element.containsKey("tool_call")) {
                keys.add("toolCall")
            }
            if (element.containsKey("error")) {
                val err = element["error"]?.jsonObject
                val code = err?.get("code")?.jsonPrimitive?.content ?: "err"
                keys.add("error($code)")
            }
            if (keys.isEmpty()) {
                element.keys.joinToString(",")
            } else {
                keys.joinToString("|")
            }
        } catch (_: Exception) {
            "RAW"
        }
    }

    // Android device control tool definitions — shared single source of truth
    private val toolsJson
        get() = com.example.tools.RafelToolDeclarations.liveToolsJson

    /**
     * Resolves the user-configured API key from encrypted storage.
     */
    fun getEffectiveApiKey(): String {
        val storedKey = com.example.ai.security.SecureApiKeyStore.getApiKey(context)
        if (storedKey.isNotBlank()) return storedKey
        return aiModelManager.resolveEffectiveApiKey()
    }

    @Synchronized
    fun startSession(overrideModel: String? = null) {
        startSessionInternal(overrideModel = overrideModel, preserveFallbacks = false, resetRecoveryBudget = true)
    }

    @Synchronized
    private fun startSessionInternal(
        overrideModel: String? = null,
        preserveFallbacks: Boolean = false,
        resetRecoveryBudget: Boolean = true
    ) {
        if (webSocket != null) {
            RafelLogger.logDiagnostic("startSession ignored: webSocket already active")
            return
        }

        if (!preserveFallbacks) {
            useMinimalSetupFallback = false
        }
        if (resetRecoveryBudget) {
            postSetupReconnectCount.set(0)
            attemptedLiveModels.clear()
        }
        pendingToolCallCount.set(0)
        cancelledToolCallIds.clear()

        if (!aiModelManager.cloudInferenceEnabled.value || !aiModelManager.healthMonitor.isOnline.value) {
            RafelLiveDiagnostics.onlineOrOfflineMode.value = "OFFLINE"
            RafelLiveDiagnostics.webSocketState.value = "DISCONNECTED"
            RafelLiveDiagnostics.lastFallbackReason.value = "Offline mode active — cloud Live WebSocket disabled"
            RafelLogger.logDiagnostic("startSession blocked: device is in OFFLINE mode")
            updateState(RafelVoiceState.IDLE)
            return
        }

        val apiKey = getEffectiveApiKey()
        if (apiKey.isBlank()) {
            val missingMsg = "Gemini API Key सेट नहीं है। कृपया Settings → AI Brain में अपनी Gemini API Key जोड़ें।"
            RafelLiveDiagnostics.apiKeyConfigured.value = "NO"
            RafelLiveDiagnostics.webSocketState.value = "DISCONNECTED"
            RafelLiveDiagnostics.lastFallbackReason.value = "Gemini API key not configured"
            aiModelManager.recordApiError("ERROR_NO_API_KEY", "Gemini API key not configured")
            RafelLogger.logError("No Gemini API Key available.")
            addMessage("⚠️ $missingMsg")
            updateState(RafelVoiceState.ERROR)
            onLiveSessionUnavailable?.invoke(missingMsg, true)
            return
        }
        RafelLiveDiagnostics.apiKeyConfigured.value = "YES"

        val sessionId = currentSessionId.incrementAndGet()
        activeModelInUse = if (overrideModel != null) {
            overrideModel
        } else {
            val routed = aiModelManager.selectModelForTask(
                taskType = com.example.ai.router.ModelTaskType.LIVE_AUDIO,
                hasApiKey = true,
                currentActiveModelId = activeModelInUse,
                isTurnInProgress = modelTurnInProgress.get()
            )
            val candidate = routed.selectedModel?.liveSetupModelName ?: VoiceConfig.GEMINI_LIVE_MODEL
            if (wsEndpointOverride == null) {
                com.example.ai.router.AIModelRegistry.sanitizeSupportedModelId(
                    candidate,
                    com.example.ai.router.ModelProviderType.GEMINI_LIVE_WS
                )
            } else {
                candidate
            }
        }
        attemptedLiveModels.add(activeModelInUse)
        sessionConnectStartTimeMs.set(System.currentTimeMillis())
        isSetupComplete = false
        RafelLiveDiagnostics.setupComplete.value = false
        updateState(RafelVoiceState.WAITING_FOR_AI)

        val baseEndpoint = wsEndpointOverride ?: com.example.ai.router.AIModelRegistry.GEMINI_WS_ENDPOINT
        val sep = if (baseEndpoint.contains("?")) "&" else "?"
        val sanitizedEndpoint = "${baseEndpoint}${sep}key=[REDACTED]"
        RafelLogger.logGeminiConnection("Connecting to Gemini Live API WebSocket v1beta (sessionId=$sessionId, model=$activeModelInUse, minimalSetup=$useMinimalSetupFallback)...")
        val url = "${baseEndpoint}${sep}key=$apiKey"
        val request = Request.Builder().url(url).build()
        val sessionTerminated = AtomicBoolean(false)
        val sessionLifecycleHandled = AtomicBoolean(false)

        webSocket = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (sessionId != currentSessionId.get()) {
                    RafelLogger.logDiagnostic("Stale onOpen for sessionId=$sessionId discarded (current=${currentSessionId.get()})")
                    try { webSocket.close(1000, "Stale session") } catch (_: Exception) {}
                    return
                }
                this@LiveSessionManager.webSocket = webSocket
                android.util.Log.i("RAFEL-WS", "[WS_OPEN] sessionId=$sessionId model=$activeModelInUse minimalSetup=$useMinimalSetupFallback")
                android.util.Log.i("RAFEL-LIVE", "[LIVE] SESSION_CONNECTED")
                android.util.Log.i("RAFEL-DIAGNOSTIC", "SESSION_CONNECTED: sessionId=$sessionId, model=$activeModelInUse")
                RafelLiveDiagnostics.webSocketState.value = "CONNECTED"
                RafelLiveDiagnostics.activeProvider.value = "GEMINI_LIVE_WS"
                RafelLiveDiagnostics.onlineOrOfflineMode.value = "ONLINE"
                RafelLiveDiagnostics.apiKeyConfigured.value = "YES"
                RafelLiveDiagnostics.sessionId.value = sessionId
                RafelLogger.logLiveSessionConnected(sessionId)
                RafelLogger.logGeminiConnection("[WS_OPEN] WebSocket connected successfully for session #$sessionId.")
                isSetupComplete = false
                sendSetupMessage(webSocket, sessionId)
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (sessionId != currentSessionId.get()) {
                    RafelLogger.logDiagnostic("Stale onMessage for sessionId=$sessionId discarded (current=${currentSessionId.get()})")
                    return
                }
                this@LiveSessionManager.webSocket = webSocket
                val msgType = extractMessageType(text)
                lastReceivedServerMessageType = msgType
                recordRecentServerMessage(msgType)
                android.util.Log.i("RAFEL-WS", "[WS_MESSAGE] type=$msgType (sessionId=$sessionId)")
                android.util.Log.i("RAFEL-LIVE", "[LIVE] SERVER_MESSAGE_RECEIVED")
                handleServerMessage(text, sessionId)
            }

            override fun onMessage(webSocket: WebSocket, bytes: okio.ByteString) {
                if (sessionId != currentSessionId.get()) return
                this@LiveSessionManager.webSocket = webSocket
                val str = bytes.utf8()
                val msgType = extractMessageType(str)
                lastReceivedServerMessageType = msgType
                recordRecentServerMessage(msgType)
                android.util.Log.i("RAFEL-WS", "[WS_MESSAGE] (bytes) type=$msgType (sessionId=$sessionId)")
                handleServerMessage(str, sessionId)
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                if (sessionId != currentSessionId.get()) return
                if (!sessionLifecycleHandled.compareAndSet(false, true)) {
                    try { webSocket.close(code, reason) } catch (_: Exception) {}
                    return
                }
                val recent = recentServerMessages.toList().joinToString(" -> ")
                android.util.Log.w("RAFEL-WS", "[WS_CLOSING] code=$code reason='$reason' setupComplete=$isSetupComplete minimalSetup=$useMinimalSetupFallback lastMsgType=$lastReceivedServerMessageType recentMsgs=[$recent]")
                try {
                    webSocket.close(code, reason)
                } catch (_: Exception) {}

                if (!isSetupComplete) {
                    if (handlePreSetupRejection(sessionId, code, reason, isJsonError = false)) {
                        return
                    }
                    if (sessionTerminated.compareAndSet(false, true)) {
                        finalizeLiveSessionFailure(sessionId, code, reason, isAuthFailure = isAuthErrorCodeOrReason(code, reason))
                    }
                    return
                }

                if (isSetupComplete && code != 1000 && code != 1001 && !isAuthErrorCodeOrReason(code, reason) &&
                    postSetupReconnectCount.incrementAndGet() <= MAX_POST_SETUP_RECONNECTS
                ) {
                    RafelLogger.logDiagnostic("Post-setup WS closing ($code: $reason) — auto-recovering (${postSetupReconnectCount.get()}/$MAX_POST_SETUP_RECONNECTS)")
                    cancelConnectWatchdog()
                    cancelWatchdog()
                    pendingToolCallCount.set(0)
                    modelTurnInProgress.set(false)
                    this@LiveSessionManager.webSocket = null
                    isSetupComplete = false
                    startSessionInternal(overrideModel = activeModelInUse, preserveFallbacks = useMinimalSetupFallback, resetRecoveryBudget = false)
                    return
                }

                if (sessionTerminated.compareAndSet(false, true)) {
                    finalizeLiveSessionFailure(sessionId, code, reason, isAuthFailure = isAuthErrorCodeOrReason(code, reason))
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (sessionId != currentSessionId.get()) {
                    RafelLogger.logDiagnostic("Stale onFailure for sessionId=$sessionId ignored (current=${currentSessionId.get()})")
                    return
                }
                if (!sessionLifecycleHandled.compareAndSet(false, true)) {
                    RafelLogger.logDiagnostic("Duplicate onFailure for sessionId=$sessionId ignored (already handled)")
                    return
                }
                val excClass = t.javaClass.name
                val excMsg = t.message ?: "Unknown"
                val causeStr = t.cause?.toString() ?: "None"
                val stackTraceStr = android.util.Log.getStackTraceString(t)
                val responseCode = response?.code ?: 0
                val errorBody = try { response?.body?.string() ?: "None" } catch (_: Exception) { "None" }
                val recent = recentServerMessages.toList().joinToString(" -> ")
                val wasSetupComplete = isSetupComplete
                val combinedReason = "$excMsg ($errorBody)"
                val isAuthErr = isAuthErrorCodeOrReason(responseCode, combinedReason)

                android.util.Log.e("RAFEL-WS", """
                    [WS_FAILURE]
                    exceptionClass: $excClass
                    exceptionMessage: $excMsg
                    cause: $causeStr
                    currentModel: $activeModelInUse
                    setupComplete: $isSetupComplete
                    socketState: ${this@LiveSessionManager.webSocket != null}
                    responseCode: $responseCode
                    responseBody: $errorBody
                    recentMsgs: [$recent]
                    stackTrace: $stackTraceStr
                """.trimIndent())

                val formattedErr = "Gemini Live Error:\nHTTP/code: $responseCode\nmessage: $combinedReason\ncloseCode: $responseCode\ncloseReason: ${t.localizedMessage ?: "Connection Failure"}"
                cancelConnectWatchdog()
                cancelWatchdog()
                pendingToolCallCount.set(0)
                currentGenerationId.incrementAndGet()
                modelTurnInProgress.set(false)
                onServerInterrupted()
                android.util.Log.e("RAFEL-DIAGNOSTIC", "WEBSOCKET_ERROR: $formattedErr")
                RafelLiveDiagnostics.webSocketState.value = "ERROR"
                RafelLiveDiagnostics.lastWebSocketError.value = formattedErr
                RafelLogger.logLiveErrorDetailed(
                    exceptionClass = t.javaClass.simpleName,
                    exceptionMessage = excMsg,
                    responseCode = responseCode,
                    rawBody = errorBody,
                    model = activeModelInUse,
                    sanitizedEndpoint = sanitizedEndpoint
                )

                val elapsedBeforeFail = (System.currentTimeMillis() - sessionConnectStartTimeMs.get()).coerceAtLeast(1L)
                this@LiveSessionManager.webSocket = null
                isSetupComplete = false

                if (!wasSetupComplete && !isAuthErr) {
                    val nextFallback = selectNextSupportedLiveModel(
                        failedModel = activeModelInUse,
                        code = responseCode,
                        reason = combinedReason,
                        elapsedMs = elapsedBeforeFail
                    )
                    if (nextFallback != null) {
                        android.util.Log.i("RAFEL-WS", "Auto-switching Live model from $activeModelInUse to $nextFallback after connection failure...")
                        startSessionInternal(overrideModel = nextFallback, preserveFallbacks = false, resetRecoveryBudget = false)
                        return
                    }
                } else {
                    aiModelManager.latencyTracker.recordFailure(activeModelInUse, elapsedBeforeFail)
                    aiModelManager.healthMonitor.recordModelFailure(activeModelInUse, excMsg, responseCode)
                }

                if (wasSetupComplete && !isAuthErr &&
                    postSetupReconnectCount.incrementAndGet() <= MAX_POST_SETUP_RECONNECTS
                ) {
                    RafelLogger.logDiagnostic("Post-setup WS failure ($responseCode: $excMsg) — auto-recovering (${postSetupReconnectCount.get()}/$MAX_POST_SETUP_RECONNECTS)")
                    startSessionInternal(overrideModel = activeModelInUse, preserveFallbacks = useMinimalSetupFallback, resetRecoveryBudget = false)
                    return
                }

                if (sessionTerminated.compareAndSet(false, true)) {
                    RafelLogger.logLiveError(formattedErr)
                    RafelLogger.logRafelError("LIVE_CONNECTION", formattedErr, t)
                    finalizeLiveSessionFailure(sessionId, responseCode, combinedReason, isAuthFailure = isAuthErr)
                }
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (sessionId != currentSessionId.get()) {
                    RafelLogger.logDiagnostic("Stale onClosed for sessionId=$sessionId discarded")
                    return
                }
                if (!sessionLifecycleHandled.compareAndSet(false, true)) {
                    RafelLogger.logDiagnostic("Duplicate onClosed for sessionId=$sessionId ignored (already handled by onClosing)")
                    return
                }
                val recent = recentServerMessages.toList().joinToString(" -> ")
                android.util.Log.w("RAFEL-WS", "[WS_CLOSED] code=$code reason='$reason' setupComplete=$isSetupComplete minimalSetup=$useMinimalSetupFallback lastMsgType=$lastReceivedServerMessageType recentMsgs=[$recent]")
                cancelConnectWatchdog()

                if (!isSetupComplete) {
                    if (handlePreSetupRejection(sessionId, code, reason, isJsonError = false)) {
                        return
                    }
                    if (sessionTerminated.compareAndSet(false, true)) {
                        finalizeLiveSessionFailure(sessionId, code, reason, isAuthFailure = isAuthErrorCodeOrReason(code, reason))
                    }
                    return
                }

                if (isSetupComplete && code != 1000 && code != 1001 && !isAuthErrorCodeOrReason(code, reason) &&
                    postSetupReconnectCount.incrementAndGet() <= MAX_POST_SETUP_RECONNECTS
                ) {
                    RafelLogger.logDiagnostic("Post-setup WS closed ($code: $reason) — auto-recovering (${postSetupReconnectCount.get()}/$MAX_POST_SETUP_RECONNECTS)")
                    cancelWatchdog()
                    pendingToolCallCount.set(0)
                    modelTurnInProgress.set(false)
                    this@LiveSessionManager.webSocket = null
                    isSetupComplete = false
                    startSessionInternal(overrideModel = activeModelInUse, preserveFallbacks = useMinimalSetupFallback, resetRecoveryBudget = false)
                    return
                }

                if (sessionTerminated.compareAndSet(false, true)) {
                    finalizeLiveSessionFailure(sessionId, code, reason, isAuthFailure = isAuthErrorCodeOrReason(code, reason))
                }
            }
        })
        startConnectWatchdog(sessionId)
    }

    internal fun isAuthErrorCodeOrReason(code: Int, reason: String): Boolean {
        return code == 401 || code == 403 ||
            reason.contains("API_KEY_INVALID", ignoreCase = true) ||
            reason.contains("API key not valid", ignoreCase = true) ||
            reason.contains("invalid api key", ignoreCase = true) ||
            reason.contains("PERMISSION_DENIED", ignoreCase = true) ||
            reason.contains("UNAUTHENTICATED", ignoreCase = true)
    }

    internal fun isModelNotFoundReason(code: Int, reason: String): Boolean {
        return code == 404 ||
            reason.contains("not found", ignoreCase = true) ||
            reason.contains("not supported for bidiGenerateContent", ignoreCase = true) ||
            reason.contains("invalid model", ignoreCase = true)
    }

    /**
     * Centralized pre-setup rejection handler for WS 1008 / 1007 / 1011 / JSON setup errors.
     * Step 1: Abort immediately on Auth/API Key errors (401/403/API_KEY_INVALID).
     * Step 2: If model itself is NOT FOUND (404 / "not found"), fail over directly to the next supported Live model.
     * Step 3: On WS 1008 / 1007 / 1011 / JSON setup rejection, FIRST retry the SAME model with a minimal
     *         official BidiGenerateContentSetup payload (no tools, no realtimeInputConfig, safe voice).
     * Step 4: If minimal setup also fails, fail over to the next unattempted supported Live model.
     * Returns true if a retry/failover was launched, false if all Live options are exhausted.
     */
    @Synchronized
    private fun handlePreSetupRejection(sessionId: Long, code: Int, reason: String, isJsonError: Boolean): Boolean {
        if (sessionId != currentSessionId.get()) {
            return true
        }
        val elapsedMs = (System.currentTimeMillis() - sessionConnectStartTimeMs.get()).coerceAtLeast(1L)

        if (isAuthErrorCodeOrReason(code, reason)) {
            RafelLogger.logError("Gemini Live rejected due to invalid/unauthorized API key ($code: $reason)")
            aiModelManager.latencyTracker.recordFailure(activeModelInUse, elapsedMs)
            aiModelManager.healthMonitor.recordModelFailure(activeModelInUse, reason, code)
            return false
        }

        val modelMissing = isModelNotFoundReason(code, reason)
        val isSetupConfigRejection = !modelMissing &&
            (code == 1007 || code == 1008 || code == 1011 || isJsonError)

        // First retry: SAME model with bare minimal official BidiGenerateContentSetup
        if (isSetupConfigRejection && !useMinimalSetupFallback) {
            android.util.Log.w(
                "RAFEL-WS",
                "Model $activeModelInUse rejected standard setup (code=$code, reason='$reason'). Retrying same model with minimal supported setup..."
            )
            RafelLiveDiagnostics.lastFallbackReason.value = "Live setup rejected ($code); retrying minimal setup on $activeModelInUse"
            cancelConnectWatchdog()
            useMinimalSetupFallback = true
            try { webSocket?.close(1000, "Minimal setup retry") } catch (_: Exception) {}
            webSocket = null
            isSetupComplete = false
            startSessionInternal(
                overrideModel = activeModelInUse,
                preserveFallbacks = true,
                resetRecoveryBudget = false
            )
            return true
        }

        // Second retry: switch to next unattempted supported Live model
        val nextModel = selectNextSupportedLiveModel(
            failedModel = activeModelInUse,
            code = code,
            reason = reason,
            elapsedMs = elapsedMs
        )
        if (nextModel != null && nextModel != activeModelInUse) {
            android.util.Log.i(
                "RAFEL-WS",
                "Live model $activeModelInUse unavailable (code=$code, reason='$reason'). Failing over to $nextModel..."
            )
            cancelConnectWatchdog()
            try { webSocket?.close(1000, "Model failover") } catch (_: Exception) {}
            webSocket = null
            isSetupComplete = false
            startSessionInternal(
                overrideModel = nextModel,
                preserveFallbacks = false,
                resetRecoveryBudget = false
            )
            return true
        }

        return false
    }

    private fun selectNextSupportedLiveModel(
        failedModel: String,
        code: Int,
        reason: String,
        elapsedMs: Long
    ): String? {
        val fallbackDescriptor = aiModelManager.onModelFailureAndSelectFallback(
            taskType = com.example.ai.router.ModelTaskType.LIVE_AUDIO,
            failedModelId = failedModel,
            reason = "WS/Live Error ($code: $reason)",
            httpOrWsCode = code,
            hasApiKey = getEffectiveApiKey().isNotBlank(),
            elapsedBeforeFailureMs = elapsedMs
        )
        val routedCandidate = fallbackDescriptor?.liveSetupModelName
        if (routedCandidate != null &&
            routedCandidate != failedModel &&
            !attemptedLiveModels.contains(routedCandidate)
        ) {
            return routedCandidate
        }
        return com.example.ai.router.AIModelRegistry.VERIFIED_SUPPORTED_LIVE_MODELS
            .firstOrNull { it != failedModel && !attemptedLiveModels.contains(it) }
    }

    private fun finalizeLiveSessionFailure(
        sessionId: Long,
        code: Int,
        reason: String,
        isAuthFailure: Boolean
    ) {
        RafelLiveDiagnostics.webSocketState.value = "CLOSED ($code: $reason)"
        val formattedErr = "Gemini Live Error:\nHTTP/code: $code\nmessage: Closed: $reason\ncloseCode: $code\ncloseReason: $reason"
        cancelConnectWatchdog()
        cancelWatchdog()
        pendingToolCallCount.set(0)
        currentGenerationId.incrementAndGet()
        modelTurnInProgress.set(false)
        onServerInterrupted()
        android.util.Log.e("RAFEL-DIAGNOSTIC", "WEBSOCKET_ERROR: $formattedErr")
        RafelLiveDiagnostics.lastWebSocketError.value = formattedErr
        RafelLogger.logLiveSessionClosed(sessionId, code, reason)
        webSocket = null
        isSetupComplete = false

        if (isAuthFailure) {
            val authMsg = "Gemini API Key अमान्य (Invalid/Unauthorized) है। कृपया Settings → AI Brain में सही API Key डालें।"
            aiModelManager.recordApiError("ERROR_AUTH", "HTTP/WS $code: $reason")
            addMessage("⚠️ $authMsg")
            updateState(RafelVoiceState.ERROR)
            onLiveSessionUnavailable?.invoke(authMsg, true)
        } else {
            addMessage(formattedErr)
            if (onLiveSessionUnavailable != null) {
                onLiveSessionUnavailable?.invoke("Gemini Live disconnected (code=$code: $reason)", false)
            } else {
                updateState(RafelVoiceState.ERROR)
            }
        }
    }

    private fun sendSetupMessage(ws: WebSocket, sessionId: Long) {
        val setupMsg = buildSetupMessageJson()
        RafelLogger.logGeminiConnection("Sending setup message with model $activeModelInUse (sessionId=$sessionId, minimalSetup=$useMinimalSetupFallback)")
        RafelLogger.logDiagnostic("Sending setup message with model $activeModelInUse (sessionId=$sessionId, minimalSetup=$useMinimalSetupFallback)")
        ws.send(setupMsg.toString())
    }

    internal fun buildSetupMessageJson(): JsonObject {
        val systemPrompt = com.example.ai.RafelPersona.VOICE_LIVE_HUMAN_SYSTEM_PROMPT + "\n\n" +
            com.example.voice.VoiceBehaviorSettings.VOICE_DELIVERY_DIRECTIVE + "\n\n" + """
PHONE TOOLS (SILENT & NATURAL):
- Default to normal conversation. Greetings or casual talk ("Hello", "Hi", "Hey Rafel", "Hello Rahul", "Kya haal hai") NEVER call any tool—"Hello" never means "Call".
- Only call tools on an explicit action verb: `searchAndCallContact` (call/phone lagao), `openApp` (open/kholo), `searchYouTube` (YouTube par video/song search karo), `sendWhatsAppMessage` (WhatsApp bhejo), `composeMessage` (Instagram/Telegram/Messenger/Signal/SMS draft), `readRecentMessages`, `explainMessage`, `sendSms`, `describeScreen`, `setAlarm`, `setTimer`, `toggleTorch`, `adjustVolume`, `setVolumePercent`, `setBrightness`, `toggleDeviceSetting`, `controlMedia`, `getDeviceStatus`, `saveNote`, `getNotes`, `setReminder`, `saveMemory`, `recallMemory`, `readScreenText`, `accessibilityGesture`, `performAccessibilityAction` (show_numbers / hide_numbers / tap_number / type_text / click / back / home / recents / scroll_up / scroll_down / scroll_left / scroll_right), `clickTextOnScreen`, `getRecentCalls`, `startCameraVision`, `stopCameraVision`, `captureCameraSnapshot`, `announceIncomingCall`, `handleIncomingCallAction`, `setDrivingMode`, `runRoutine`, `getDailyBriefing`, `deepLinkAction`, `readClipboard`, `writeClipboard`, `logExpense`, `getExpenseSummary`, `saveUserRule`, `listUserRules`, `deleteUserRule`, `runMacro`, `scanQrBarcode`, `flipCamera`, `playMusicVibe`, `showWhiteboard`, `scheduleDailyTask`, `openInBrowser`, `configureAutoReply`, `summarizeGroupMessages`, `connectAppViaComposio` (mobile apps ko Composio se connect karo), `listConnectedComposioApps` (connected apps list karo), `executeComposioAction` (Composio connected app par action chalao), `triggerSos` (ONLY on explicit emergency SOS command).
- Hands-free Tap-by-Number & Screen Control rule: For "numbers dikhao"/"show numbers" ALWAYS call `performAccessibilityAction(actionType='show_numbers')`; for "numbers hatao"/"hide numbers" call `performAccessibilityAction(actionType='hide_numbers')`; for "number 3 dabao"/"tap 3" call `performAccessibilityAction(actionType='tap_number', elementNumber=3)`; for "type hello"/"number 2 par hello likho" call `performAccessibilityAction(actionType='type_text', targetText='hello', elementNumber=2)`; for "swipe left"/"swipe right" call `accessibilityGesture(action='scroll_left'/'scroll_right')`.
- Composio Connected Apps rule: When the user asks to connect/link apps like YouTube, WhatsApp, Instagram, Gmail, Spotify, or all mobile apps via Composio, ALWAYS call `connectAppViaComposio(appName=...)`; when they ask which apps are connected, call `listConnectedComposioApps()`.
- App open rule: Whenever the user asks to open/kholo/launch/chalao any app (e.g. "WhatsApp खोलो", "Open WhatsApp", "व्हाट्सऐप खोल दो", "Instagram kholo", "Settings kholo"), ALWAYS call `openApp(appName=...)` immediately — NEVER verbally claim you opened the app without calling `openApp`.
- YouTube rule: Whenever the user asks to search, play, show, or find a video/song on YouTube (e.g. "YouTube par Arijit Singh dikhao", "YouTube par DJ song search karo", "play lofi on YouTube"), ALWAYS call `searchYouTube(query)`—NEVER call `googleSearch` or plain `openApp("YouTube")`.
- Torch & Memory rule: `toggleTorch` accepts `'on'`, `'off'`, or `'toggle'`. When the user asks to remember something ("yaad rakhna", "remember this"), call `saveMemory(fact=...)`. When asked what they told you or what was discussed earlier ("kal humne kya baat ki", "maine kya bataya tha"), call `recallMemory(query=..., timePeriod=...)` and NEVER invent facts if `recallMemory` returns `EMPTY:`.
- Alarm/Reminder clarity rule: If an alarm or reminder request has no time or an ambiguous 1-12 hour without AM/PM (subah/shaam/raat), ask the user to clarify before setting.
- Follow-up context: When user says "usi ko" / "usko" / "him" / "her" / "them" right after checking recent calls or messaging/calling someone, use that contact name (or pass the pronoun so the phone controller resolves it).
- Execute tools silently without announcing your plan. Never invent phone numbers or dial 121; always pass the exact spoken `contactName`.
- After a tool returns, reply casually and truthfully like a friend in 1 short sentence:
  * `openApp` SUCCESS -> "[App] khol diya!" | NOT_INSTALLED -> tell them it's not installed and they can grab it from Play Store (don't blame a technical error).
  * `searchYouTube` SUCCESS -> confirm YouTube par search khol diya hai.
  * `searchAndCallContact` SUCCESS -> casually confirm the dialer/call is up | AMBIGUOUS -> ask which contact | NOT_FOUND -> say you couldn't find that contact.
  * `sendWhatsAppMessage` -> reply strictly matching the returned result: if it says `Message sent on WhatsApp` -> confirm WhatsApp par message bhej diya hai; if it says `draft` / `tap Send` -> say WhatsApp khul gaya hai aur message ready hai, bas Send daba dena (never claim it was sent unless the tool confirmed it was sent); if `NOT_INSTALLED` -> say WhatsApp isn't installed.
  * Other tools (Tap-by-Number screen numbers, tap/type, camera vision, QR scan, camera flip, custom user rules, UI macros, music vibes, study whiteboard, daily scheduled tasks, mini browser, auto-reply, group digest, SOS, incoming call actions, driving mode, routines, briefing, deep-links, clipboard, expenses, alarms, timers, reminders, notes, memory, settings) -> reply naturally and truthfully based on the returned result.
        """.trimIndent()

        val memoryContext = com.example.conversation.RafelConversationManager.getInstance(context).formatVoiceHistoryContext(limit = 10)
        val userRulesContext = com.example.memory.UserRuleManager.getInstance(context).formatActiveRulesPrompt()
        val userDisplayName = VoiceConfig.getUserName(context)
        val personaStyle = VoiceConfig.getPersonaStyle(context)
        val preferredLanguage = VoiceConfig.getPreferredLanguage(context)
        val profileDirective = buildString {
            if (userDisplayName.isNotBlank()) append("User's name: $userDisplayName. ")
            append("Persona tone: $personaStyle. Preferred language: $preferredLanguage.")
        }

        val liveCapabilityContext = runCatching {
            com.example.capability.SelfAwarenessEngine.getInstance(context).buildCapabilityContextForAi()
        }.getOrDefault("")

        val finalSystemPrompt = buildString {
            append(systemPrompt)
            append("\n\nUSER PREFERENCES: ").append(profileDirective)
            if (liveCapabilityContext.isNotBlank()) {
                append("\n\n").append(liveCapabilityContext)
            }
            if (userRulesContext.isNotBlank()) {
                append("\n\n").append(userRulesContext)
            }
            if (memoryContext.isNotBlank()) {
                append("\n\n").append(memoryContext)
            }
        }

        val selectedVoice = VoiceConfig.getSelectedGeminiVoice(context)
        val effectiveVoiceName = if (useMinimalSetupFallback) "Aoede" else selectedVoice

        // Official Gemini Live API v1beta BidiGenerateContentSetup schema:
        // - Standard setup omits unsupported fields (`enableAffectiveDialog`, `thinkingConfig`,
        //   and `googleSearch` combined with custom `functionDeclarations`) that trigger WS 1008.
        // - Minimal setup strips optional blocks (`tools`, `realtimeInputConfig`, audio transcriptions)
        //   so WS 1008/1007 retries with the cleanest supported baseline configuration.
        return buildJsonObject {
            putJsonObject("setup") {
                put("model", activeModelInUse)
                putJsonObject("generationConfig") {
                    if (!useMinimalSetupFallback) {
                        put("temperature", 1.0)
                        put("topP", 0.95)
                    }
                    putJsonArray("responseModalities") { add("AUDIO") }
                    putJsonObject("speechConfig") {
                        putJsonObject("voiceConfig") {
                            putJsonObject("prebuiltVoiceConfig") {
                                put("voiceName", effectiveVoiceName)
                            }
                        }
                    }
                }
                if (!useMinimalSetupFallback) {
                    putJsonObject("realtimeInputConfig") {
                        putJsonObject("automaticActivityDetection") {
                            put("disabled", false)
                            put("startOfSpeechSensitivity", "START_SENSITIVITY_HIGH")
                            put("endOfSpeechSensitivity", "END_SENSITIVITY_HIGH")
                            put("prefixPaddingMs", 120)
                            put("silenceDurationMs", 420)
                        }
                    }
                    putJsonObject("outputAudioTranscription") {}
                }
                // Keep inputAudioTranscription active even in minimal setup so voice commands
                // still populate turn.transcript and execute via the verified local tool fallback.
                putJsonObject("inputAudioTranscription") {}
                putJsonObject("systemInstruction") {
                    putJsonArray("parts") {
                        add(buildJsonObject { put("text", finalSystemPrompt) })
                    }
                }
                if (!useMinimalSetupFallback) {
                    putJsonArray("tools") {
                        add(toolsJson)
                    }
                }
            }
        }
    }

    private var watchdogJob: Job? = null
    private val lastAudioChunkTimeMs = AtomicLong(0L)
    private val activeWatchedTurnId = java.util.concurrent.atomic.AtomicReference<String>("")
    private val activeWatchedGenId = AtomicLong(0L)

    var responseStartTimeoutMs: Long = 8000L
    var interChunkTimeoutMs: Long = 6000L
    var maxTurnDurationMs: Long = 30000L

    private fun startConnectWatchdog(sessionId: Long) {
        cancelConnectWatchdog()
        connectWatchdogJob = scope.launch {
            delay(connectTimeoutMs)
            if (sessionId == currentSessionId.get() && !isSetupComplete) {
                RafelLogger.logLiveError("Connect watchdog timeout waiting for setupComplete (sessionId=$sessionId)")
                val elapsedMs = (System.currentTimeMillis() - sessionConnectStartTimeMs.get()).coerceAtLeast(connectTimeoutMs)
                val nextModel = if (wsEndpointOverride == null) {
                    selectNextSupportedLiveModel(
                        failedModel = activeModelInUse,
                        code = 408,
                        reason = "Connect handshake timeout (${connectTimeoutMs}ms)",
                        elapsedMs = elapsedMs
                    )
                } else null
                if (nextModel != null && nextModel != activeModelInUse) {
                    reconnectSession("Connect timeout fallback", overrideModel = nextModel)
                } else if (!useMinimalSetupFallback) {
                    useMinimalSetupFallback = true
                    try { webSocket?.close(1000, "Connect timeout minimal retry") } catch (_: Exception) {}
                    webSocket = null
                    isSetupComplete = false
                    startSessionInternal(overrideModel = activeModelInUse, preserveFallbacks = true, resetRecoveryBudget = false)
                } else {
                    try { webSocket?.close(1000, "Connect timeout") } catch (_: Exception) {}
                    webSocket = null
                    isSetupComplete = false
                    RafelLiveDiagnostics.webSocketState.value = "ERROR"
                    RafelLiveDiagnostics.lastWebSocketError.value = "Connection timed out before setupComplete"
                    if (onLiveSessionUnavailable != null) {
                        onLiveSessionUnavailable?.invoke("Gemini Live connection timed out before setupComplete", false)
                    } else {
                        updateState(RafelVoiceState.ERROR)
                    }
                }
            }
        }
    }

    private fun cancelConnectWatchdog() {
        connectWatchdogJob?.cancel()
        connectWatchdogJob = null
    }

    fun startWatchdog(turnId: String, genId: Long) {
        watchdogJob?.cancel()
        activeWatchedTurnId.set(turnId)
        activeWatchedGenId.set(genId)
        lastAudioChunkTimeMs.set(System.currentTimeMillis())

        watchdogJob = scope.launch {
            val startMs = System.currentTimeMillis()
            var lastLoopMs = startMs
            var waitingElapsedMs = 0L
            while (true) {
                delay(300L)
                val now = System.currentTimeMillis()
                val delta = (now - lastLoopMs).coerceAtLeast(0L)
                lastLoopMs = now

                // Check 1: Old generation check: If currentGenerationId has moved forward, abort old watchdog
                if (currentGenerationId.get() != genId) {
                    break
                }

                // Check 2: If turn is already completed and state has returned to normal (not waiting or speaking), stop watchdog
                val state = _rafelState.value
                if (!modelTurnInProgress.get() && state != RafelVoiceState.WAITING_FOR_AI && state != RafelVoiceState.AI_SPEAKING) {
                    break
                }

                // Stage 1: Waiting for model to begin response (paused while tool calls are running)
                if (state == RafelVoiceState.WAITING_FOR_AI && !modelTurnInProgress.get()) {
                    if (!hasPendingToolCall()) {
                        waitingElapsedMs += delta
                        if (waitingElapsedMs > responseStartTimeoutMs) {
                            handleWatchdogTimeout(turnId, genId, "No response from Gemini Live within ${responseStartTimeoutMs}ms")
                            break
                        }
                    }
                } else {
                    waitingElapsedMs = 0L
                }

                // Stage 2: Model response started, receiving audio chunks, waiting for turnComplete
                if (modelTurnInProgress.get() || state == RafelVoiceState.AI_SPEAKING) {
                    val lastChunk = lastAudioChunkTimeMs.get()
                    val timeSinceLastChunk = now - lastChunk
                    if (timeSinceLastChunk > interChunkTimeoutMs) {
                        handleWatchdogTimeout(turnId, genId, "Audio generation stalled (no chunks for ${interChunkTimeoutMs}ms)")
                        break
                    }
                    if (now - startMs > maxTurnDurationMs) {
                        handleWatchdogTimeout(turnId, genId, "Max turn duration exceeded (${maxTurnDurationMs}ms)")
                        break
                    }
                }
            }
        }
    }

    fun cancelWatchdog() {
        watchdogJob?.cancel()
        watchdogJob = null
    }

    private fun startTurnTimeout(turnId: String, genId: Long) {
        startWatchdog(turnId, genId)
    }

    private fun cancelTurnTimeout() {
        cancelWatchdog()
    }

    fun handleWatchdogTimeout(turnId: String, genId: Long, reason: String) {
        // Strict generation check: prevent an old timeout from resetting a newer turn
        if (currentGenerationId.get() != genId) {
            android.util.Log.i("RAFEL-DIAGNOSTIC", "Old turn timeout ignored for turnId=$turnId (stale genId=$genId, current=${currentGenerationId.get()})")
            return
        }

        android.util.Log.w("RAFEL-DIAGNOSTIC", "TURN_TIMEOUT: turnId=$turnId genId=$genId, reason=$reason")
        RafelLogger.logDiagnostic("TURN_TIMEOUT: turnId=$turnId genId=$genId ($reason)")

        // 1. Invalidate the stalled generation so any late/in-flight chunks are dropped
        val newGen = currentGenerationId.incrementAndGet()
        modelTurnInProgress.set(false)

        // 2. Stop and flush queued audio
        onServerInterrupted()

        // 3. Reset voice state safely
        updateState(RafelVoiceState.LISTENING)

        // 4. Record timeout in AIModelManager and recover stalled Live session
        val timeoutElapsed = if (turnRequestSentTimeMs.get() > 0L) {
            (System.currentTimeMillis() - turnRequestSentTimeMs.get()).coerceAtLeast(1L)
        } else {
            responseStartTimeoutMs
        }
        val fallbackOnTimeout = aiModelManager.onModelFailureAndSelectFallback(
            taskType = com.example.ai.router.ModelTaskType.LIVE_AUDIO,
            failedModelId = activeModelInUse,
            reason = "Timeout: $reason",
            httpOrWsCode = 408,
            hasApiKey = getEffectiveApiKey().isNotBlank(),
            elapsedBeforeFailureMs = timeoutElapsed
        )

        if (webSocket != null) {
            reconnectSession("Watchdog timeout: $reason", overrideModel = fallbackOnTimeout?.liveSetupModelName)
        }
    }

    @Synchronized
    fun reconnectSession(reason: String, overrideModel: String? = null, resetRecoveryBudget: Boolean = false) {
        cancelConnectWatchdog()
        cancelWatchdog()
        pendingToolCallCount.set(0)
        try {
            webSocket?.close(1000, reason)
        } catch (_: Exception) {}
        webSocket = null
        isSetupComplete = false
        startSessionInternal(
            overrideModel = overrideModel,
            preserveFallbacks = false,
            resetRecoveryBudget = resetRecoveryBudget
        )
    }

    private fun handleServerMessage(text: String, sessionId: Long) {
        if (sessionId != currentSessionId.get()) {
            RafelLogger.logDiagnostic("handleServerMessage ignored for old sessionId=$sessionId (current=${currentSessionId.get()})")
            return
        }

        try {
            val jsonMsg = json.parseToJsonElement(text).jsonObject
            RafelLiveDiagnostics.serverMessageCount.value++

            if (jsonMsg.containsKey("error")) {
                val errObj = jsonMsg["error"]?.jsonObject
                val errMsg = com.example.ai.router.AIModelManager.redactSecrets(
                    errObj?.get("message")?.jsonPrimitive?.content ?: text,
                    getEffectiveApiKey()
                )
                val errCode = errObj?.get("code")?.jsonPrimitive?.content ?: "UNKNOWN"
                val errCodeInt = errObj?.get("code")?.jsonPrimitive?.intOrNull ?: 500
                val formattedErr = "Gemini Live Error:\nHTTP/code: $errCode\nmessage: $errMsg\ncloseCode: $errCode\ncloseReason: Server Error"
                RafelLiveDiagnostics.lastWebSocketError.value = formattedErr
                android.util.Log.e("RAFEL-WS", "[WS_MESSAGE] Server returned error: $formattedErr")
                RafelLogger.logRafelError("GEMINI_RESPONSE", "code=$errCode message=$errMsg")
                RafelLogger.logLiveError(formattedErr)
                RafelLogger.logError("Gemini Live server error ($errCode): $errMsg")
                RafelLogger.logDiagnostic("Gemini Live server error ($errCode): $errMsg")

                if (!isSetupComplete) {
                    if (handlePreSetupRejection(sessionId, errCodeInt, errMsg, isJsonError = true)) {
                        return
                    }
                } else if (!isAuthErrorCodeOrReason(errCodeInt, errMsg)) {
                    val elapsedBeforeFail = if (sessionConnectStartTimeMs.get() > 0L) {
                        (System.currentTimeMillis() - sessionConnectStartTimeMs.get()).coerceAtLeast(1L)
                    } else {
                        1L
                    }
                    val nextModel = selectNextSupportedLiveModel(
                        failedModel = activeModelInUse,
                        code = errCodeInt,
                        reason = "Server error ($errCode): $errMsg",
                        elapsedMs = elapsedBeforeFail
                    )
                    if (nextModel != null && nextModel != activeModelInUse) {
                        android.util.Log.i("RAFEL-WS", "Auto-switching Live model from $activeModelInUse to $nextModel after server error ($errCode)...")
                        reconnectSession("Server error fallback ($errCode)", overrideModel = nextModel)
                        return
                    }
                }

                finalizeLiveSessionFailure(
                    sessionId = sessionId,
                    code = errCodeInt,
                    reason = errMsg,
                    isAuthFailure = isAuthErrorCodeOrReason(errCodeInt, errMsg)
                )
                return
            }

            if (jsonMsg.containsKey("setupComplete") || jsonMsg.containsKey("setup_complete")) {
                cancelConnectWatchdog()
                isSetupComplete = true
                RafelLiveDiagnostics.lastWebSocketError.value = "NONE"
                val connectElapsedMs = if (sessionConnectStartTimeMs.get() > 0L) {
                    (System.currentTimeMillis() - sessionConnectStartTimeMs.get()).coerceAtLeast(1L)
                } else {
                    0L
                }
                aiModelManager.recordConnectionEstablished(activeModelInUse, connectElapsedMs)
                RafelLiveDiagnostics.activeModel.value = activeModelInUse
                android.util.Log.i("RAFEL-LIVE", "[LIVE] SETUP_COMPLETE (connectTime=${connectElapsedMs}ms)")
                android.util.Log.i("RAFEL-DIAGNOSTIC", "SETUP_COMPLETE: session ready, model=$activeModelInUse, connectTime=${connectElapsedMs}ms")
                RafelLiveDiagnostics.setupComplete.value = true
                RafelLiveDiagnostics.log("SETUP_COMPLETE")
                RafelLogger.logLiveSessionSetupComplete(sessionId)
                RafelLogger.logGeminiConnection("Gemini Live setup complete for session #$sessionId. Ready for real-time conversation.")
                RafelLogger.logDiagnostic("Gemini Live setup complete (sessionId=$sessionId)")
                addMessage("Rafel is ready.")
                updateState(RafelVoiceState.LISTENING)
                onSessionReady?.invoke()
            }

            val serverContent = jsonMsg["serverContent"]?.jsonObject ?: jsonMsg["server_content"]?.jsonObject
            if (serverContent != null) {
                RafelLiveDiagnostics.serverContentReceived.value = true
                RafelLiveDiagnostics.log("SERVER_CONTENT_RECEIVED")

                // Parse input audio transcription from Gemini Live if available
                var inText: String? = null
                val inputTransObj = serverContent["inputTranscription"]?.jsonObject 
                    ?: serverContent["input_transcription"]?.jsonObject
                if (inputTransObj != null) {
                    inText = inputTransObj["text"]?.jsonPrimitive?.content
                        ?: inputTransObj["parts"]?.jsonArray?.firstOrNull()?.jsonObject?.get("text")?.jsonPrimitive?.content
                }
                if (inText.isNullOrBlank()) {
                    val interimObj = serverContent["interimInputTranscription"]?.jsonObject
                        ?: serverContent["interim_input_transcription"]?.jsonObject
                    if (interimObj != null) {
                        inText = interimObj["text"]?.jsonPrimitive?.content
                            ?: interimObj["parts"]?.jsonArray?.firstOrNull()?.jsonObject?.get("text")?.jsonPrimitive?.content
                    }
                }
                if (inText.isNullOrBlank()) {
                    val audioTransObj = serverContent["inputAudioTranscription"]?.jsonObject
                        ?: serverContent["input_audio_transcription"]?.jsonObject
                    if (audioTransObj != null) {
                        inText = audioTransObj["text"]?.jsonPrimitive?.content
                    }
                }
                if (!inText.isNullOrBlank()) {
                    if (BuildConfig.DEBUG) {
                        android.util.Log.i("RAFEL-DIAGNOSTIC", "INPUT_TRANSCRIPT: text=\"$inText\"")
                    }
                    onUserTranscriptReceived(inText)
                }

                val isInterrupted = serverContent.get("interrupted")?.jsonPrimitive?.content == "true" ||
                        serverContent.get("interrupted")?.jsonPrimitive?.booleanOrNull == true

                if (isInterrupted) {
                    RafelLogger.logInterruption("Server acknowledged interruption.")
                    cancelWatchdog()
                    val newGen = currentGenerationId.incrementAndGet()
                    RafelLogger.logDiagnostic("Server acknowledged interruption -> incremented genId=$newGen")
                    modelTurnInProgress.set(false)
                    onServerInterrupted()
                    updateState(RafelVoiceState.INTERRUPTED)
                    return
                }

                val modelTurn = serverContent.get("modelTurn")?.jsonObject ?: serverContent.get("model_turn")?.jsonObject
                if (modelTurn != null) {
                    val nowMs = System.currentTimeMillis()
                    lastAudioChunkTimeMs.set(nowMs)
                    RafelLiveDiagnostics.activeModel.value = activeModelInUse
                    RafelLiveDiagnostics.activeProvider.value = "GEMINI_LIVE_WS"
                    RafelLiveDiagnostics.actualResponseSource.value = "GEMINI_LIVE"
                    RafelLiveDiagnostics.lastSuccessfulModelResponseTimestamp.value = nowMs
                    aiModelManager.recordRuntimeResponseDelivered(
                        source = "GEMINI_LIVE",
                        provider = "GEMINI_LIVE_WS",
                        modelId = activeModelInUse,
                        explicitApiKey = getEffectiveApiKey()
                    )
                    if (modelTurnInProgress.compareAndSet(false, true)) {
                        currentTurnAssistantText.clear()
                        currentTurnOutputTranscript.clear()
                        forceNewUiAssistantLine = true
                        com.example.conversation.RafelConversationManager.getInstance(context).startNewAssistantVoiceTurn()
                        val reqStart = turnRequestSentTimeMs.get()
                        val ttfr = if (reqStart > 0L) (nowMs - reqStart).coerceAtLeast(1L) else 0L
                        currentTurnTtfrMs.set(ttfr)
                        aiModelManager.recordTimeToFirstResponse(activeModelInUse, ttfr)
                        updateState(RafelVoiceState.AI_SPEAKING)
                        android.util.Log.i("RAFEL-TURN", "[TURN] MODEL_TURN_STARTED (TTFR=${ttfr}ms)")
                        android.util.Log.i("RAFEL-PIPE", "5. SERVER_RESPONSE_RECEIVED (modelTurn started, TTFR=${ttfr}ms)")
                        RafelLogger.logDiagnostic("[TURN] MODEL_TURN_STARTED (TTFR=${ttfr}ms)")
                    }
                    RafelLiveDiagnostics.modelTurnReceived.value = true
                    RafelLiveDiagnostics.log("MODEL_TURN_RECEIVED")
                }

                modelTurn?.get("parts")?.jsonArray?.forEach { partElement ->
                    val part = partElement.jsonObject

                    val inlineObj = part["inlineData"]?.jsonObject 
                        ?: part["inline_data"]?.jsonObject
                        ?: part["audio"]?.jsonObject
                    val dataBase64 = inlineObj?.get("data")?.jsonPrimitive?.content
                        ?: part["data"]?.jsonPrimitive?.content
                    if (!dataBase64.isNullOrEmpty()) {
                        try {
                            val rawBytes = Base64.decode(dataBase64, Base64.NO_WRAP)
                            val chunkIndex = modelTurnChunkCount.incrementAndGet()
                            val totalBytes = modelTurnTotalAudioBytes.addAndGet(rawBytes.size.toLong())
                            val nowChunkMs = System.currentTimeMillis()
                            lastAudioChunkTimeMs.set(nowChunkMs)
                            RafelLiveDiagnostics.audioPartCount.value = chunkIndex
                            RafelLiveDiagnostics.totalAudioBytesReceived.value = totalBytes

                            if (chunkIndex == 1) {
                                RafelLiveDiagnostics.firstAudioChunkReceived.value = true
                                val reqStart = turnRequestSentTimeMs.get()
                                val ttfa = if (reqStart > 0L) (nowChunkMs - reqStart).coerceAtLeast(1L) else 0L
                                currentTurnTtfaMs.set(ttfa)
                                aiModelManager.recordTimeToFirstAudioChunk(activeModelInUse, ttfa)
                            }

                            val genId = currentGenerationId.get()
                            onAudioOut(genId, rawBytes)
                        } catch (e: Exception) {
                            RafelLogger.logError("Audio Base64 decode error: ${e.message}", e)
                        }
                    }

                    if (part.containsKey("text")) {
                        val textContent = part["text"]?.jsonPrimitive?.content
                        if (!textContent.isNullOrBlank() && currentTurnOutputTranscript.isEmpty()) {
                            val cleanPart = textContent.trim()
                            val existingTurnText = currentTurnAssistantText.toString().trim()
                            if (!existingTurnText.endsWith(cleanPart, ignoreCase = true)) {
                                if (currentTurnAssistantText.isNotEmpty() && !currentTurnAssistantText.endsWith(" ")) {
                                    currentTurnAssistantText.append(" ")
                                }
                                currentTurnAssistantText.append(cleanPart)
                                if (BuildConfig.DEBUG) {
                                    android.util.Log.i("RAFEL-PIPE", "6. MODEL_TEXT_TRANSCRIPT: \"$cleanPart\"")
                                }
                                appendAssistantText(cleanPart)
                            }
                        }
                    }
                }

                // Parse output audio transcription from Gemini 2.5 Native Audio (syncs spoken replies to chat + avatar emotion)
                val outputTransObj = serverContent["outputTranscription"]?.jsonObject
                    ?: serverContent["output_transcription"]?.jsonObject
                val outDelta = outputTransObj?.get("text")?.jsonPrimitive?.content
                if (!outDelta.isNullOrEmpty()) {
                    currentTurnOutputTranscript.append(outDelta)
                    val fullOutText = currentTurnOutputTranscript.toString()
                    currentTurnAssistantText.clear()
                    currentTurnAssistantText.append(fullOutText.trim())
                    updateAssistantOutputTranscript(fullOutText, persistToDb = false)
                }

                val isTurnComplete = serverContent.get("turnComplete")?.jsonPrimitive?.content == "true" ||
                        serverContent.get("turnComplete")?.jsonPrimitive?.booleanOrNull == true ||
                        serverContent.get("turn_complete")?.jsonPrimitive?.content == "true" ||
                        serverContent.get("turn_complete")?.jsonPrimitive?.booleanOrNull == true ||
                        serverContent.get("generationComplete")?.jsonPrimitive?.content == "true" ||
                        serverContent.get("generationComplete")?.jsonPrimitive?.booleanOrNull == true ||
                        jsonMsg.get("turnComplete")?.jsonPrimitive?.content == "true" ||
                        jsonMsg.get("turnComplete")?.jsonPrimitive?.booleanOrNull == true

                if (isTurnComplete) {
                    var completedTurnForFallback: ActiveUserTurn? = null
                    synchronized(turnSyncLock) {
                        val t = currentTurn
                        val finalUserText = t?.transcript?.trim()
                        if (t != null && !finalUserText.isNullOrBlank() && !t.persistedToDb) {
                            t.persistedToDb = true
                            com.example.conversation.RafelConversationManager.getInstance(context)
                                .updateUserVoiceTranscript(t.turnId, finalUserText, persistToDb = true)
                        }
                        completedTurnForFallback = t
                    }
                    completedTurnForFallback?.let { maybeExecuteMissedVoiceActionOnTurnComplete(it) }
                    if (currentTurnOutputTranscript.isNotEmpty()) {
                        updateAssistantOutputTranscript(currentTurnOutputTranscript.toString(), persistToDb = true)
                    }
                    val genId = currentGenerationId.get()
                    val totalChunks = modelTurnChunkCount.get()
                    val totalBytes = modelTurnTotalAudioBytes.get()
                    val queueBytes = getPlaybackQueueBytes?.invoke() ?: 0L
                    val effectiveTurnId = if (lastTurnId.isNotBlank()) lastTurnId else (currentTurn?.turnId ?: "turn_$genId")
                    val respText = currentTurnAssistantText.toString().trim()

                    if (BuildConfig.DEBUG) {
                        val liveTranscript = liveInputTranscript ?: "TRANSCRIPTION_UNAVAILABLE"
                        val debugHistory = com.example.conversation.RafelConversationManager.getInstance(context).getDebugHistoryRedacted(limit = 10)
                        val routerDec = if (lastToolName != null) "TOOL_EXECUTION ($lastToolName)" else "DIRECT_CONVERSATION"
                        val finalResp = if (lastToolResult != null) lastToolResult!! else respText

                        android.util.Log.i("RAFEL-DIAGNOSTIC", "=== LIVE CONVERSATION DEBUG TRACE ===")
                        android.util.Log.i("RAFEL-DIAGNOSTIC", "TURN_ID: $effectiveTurnId, genId=$genId, model=$activeModelInUse")
                        android.util.Log.i("RAFEL-DIAGNOSTIC", "RAW_AUDIO_METADATA: sampleRate=16000, channels=1, bytes=$lastTurnPcmBytes, durationMs=$lastTurnDurationMs, chunks=$currentTurnChunkCount")
                        android.util.Log.i("RAFEL-DIAGNOSTIC", "LIVE_INPUT_TRANSCRIPT: $liveTranscript")
                        android.util.Log.i("RAFEL-DIAGNOSTIC", "CONVERSATION_HISTORY: [${debugHistory.joinToString(" | ")}]")
                        android.util.Log.i("RAFEL-DIAGNOSTIC", "ROUTER_DECISION: $routerDec")
                        android.util.Log.i("RAFEL-DIAGNOSTIC", "MODEL_RESPONSE: $respText")
                        android.util.Log.i("RAFEL-DIAGNOSTIC", "FINAL_SPOKEN_TEXT: $finalResp")
                    }

                    cancelTurnTimeout()
                    android.util.Log.i("RAFEL-DIAGNOSTIC", "TURN_COMPLETE: genId=$genId, totalChunks=$totalChunks, totalBytes=$totalBytes")
                    RafelLogger.logDiagnostic("[TURN] MODEL_TURN_COMPLETED (chunks=$totalChunks, bytes=$totalBytes, queueBytes=$queueBytes)")

                    modelTurnInProgress.set(false)
                    val totalTurnResponseMs = if (turnRequestSentTimeMs.get() > 0L) {
                        (System.currentTimeMillis() - turnRequestSentTimeMs.get()).coerceAtLeast(1L)
                    } else {
                        -1L
                    }
                    aiModelManager.recordTurnCompleted(
                        modelId = activeModelInUse,
                        totalResponseTimeMs = totalTurnResponseMs,
                        ttfrMs = currentTurnTtfrMs.get().takeIf { it > 0L },
                        ttfaMs = currentTurnTtfaMs.get().takeIf { it > 0L }
                    )
                    if (totalChunks > 0) {
                        postSetupReconnectCount.set(0)
                    } else {
                        updateState(RafelVoiceState.LISTENING)
                    }
                    onTurnComplete(genId)
                }
            }

            val toolCallObj = (jsonMsg["toolCall"] ?: jsonMsg["tool_call"])?.jsonObject
            if (toolCallObj != null) {
                val functionCalls = (toolCallObj["functionCalls"] ?: toolCallObj["function_calls"])?.jsonArray
                if (functionCalls != null && functionCalls.isNotEmpty()) {
                    executeToolCallsAndRespond(functionCalls, sessionId)
                }
            }

            val cancelObj = (jsonMsg["toolCallCancellation"] ?: jsonMsg["tool_call_cancellation"])?.jsonObject
            if (cancelObj != null) {
                val ids = cancelObj["ids"]?.jsonArray?.mapNotNull { it.jsonPrimitive.contentOrNull }.orEmpty()
                RafelLogger.logDiagnostic("Server sent toolCallCancellation: ids=$ids")
                if (ids.isNotEmpty()) {
                    cancelledToolCallIds.addAll(ids)
                }
            }

            if (jsonMsg.containsKey("goAway")) {
                RafelLogger.logLiveError("Server sent goAway signal (session expiring).")
                RafelLiveDiagnostics.lastFallbackReason.value = "Server goAway (session expiring) — reconnecting"
                if (!modelTurnInProgress.get()) {
                    reconnectSession("Server goAway session expiry", overrideModel = activeModelInUse)
                }
            }
        } catch (e: Exception) {
            RafelLogger.logError("Error parsing server message", e)
        }
    }

    data class ActiveUserTurn(
        val turnId: String,
        val startTimeMs: Long,
        var endTimeMs: Long = 0L,
        @Volatile var isFrozen: Boolean = false,
        @Volatile var transcript: String? = null,
        val consumed: AtomicBoolean = AtomicBoolean(false),
        val executedToolCallIds: MutableSet<String> = java.util.Collections.synchronizedSet(mutableSetOf()),
        val modelEmittedToolCall: AtomicBoolean = AtomicBoolean(false),
        val fallbackActionExecuted: AtomicBoolean = AtomicBoolean(false),
        @Volatile var hasUiMessage: Boolean = false,
        @Volatile var persistedToDb: Boolean = false
    )

    private val turnSeqCounter = AtomicLong(0L)
    @Volatile private var currentTurn: ActiveUserTurn? = null
    private val turnSyncLock = Any()

    fun getCurrentGenerationId(): Long = currentGenerationId.get()
    fun getCurrentSessionId(): Long = currentSessionId.get()
    fun getActiveModel(): String = activeModelInUse

    private var currentTurnChunkCount = 0
    @Volatile private var liveInputTranscript: String? = null
    @Volatile private var currentTurnAssistantText = StringBuilder()
    @Volatile private var currentTurnOutputTranscript = StringBuilder()
    @Volatile private var lastTurnDurationMs: Long = 0L
    @Volatile private var lastTurnPcmBytes: Long = 0L
    @Volatile private var lastTurnId: String = ""

    fun onTurnAudioStart(): String = synchronized(turnSyncLock) {
        currentTurn?.let { prevTurn ->
            val prevText = prevTurn.transcript?.trim()
            if (!prevText.isNullOrBlank() && !prevTurn.persistedToDb) {
                prevTurn.persistedToDb = true
                com.example.conversation.RafelConversationManager.getInstance(context)
                    .updateUserVoiceTranscript(prevTurn.turnId, prevText, persistToDb = true)
            }
        }
        val newTurnId = "turn_live_${System.currentTimeMillis()}_${turnSeqCounter.incrementAndGet()}"
        activeTurnStartTime = System.currentTimeMillis()
        activeTurnAudioBytes = 0L
        currentTurnChunkCount = 0
        liveInputTranscript = null
        lastToolName = null
        lastToolArgs = null
        lastToolResult = null
        currentTurnAssistantText.clear()
        currentTurnOutputTranscript.clear()
        val turn = ActiveUserTurn(
            turnId = newTurnId,
            startTimeMs = activeTurnStartTime
        )
        currentTurn = turn
        val newGen = currentGenerationId.incrementAndGet()
        modelTurnChunkCount.set(0)
        modelTurnTotalAudioBytes.set(0L)
        modelTurnInProgress.set(false)
        android.util.Log.i("RAFEL-TURN", "[TURN] USER_TURN_STARTED")
        android.util.Log.i("RAFEL-PIPE", "1. USER_AUDIO_START (turnId=$newTurnId, genId=$newGen, sessionId=${currentSessionId.get()})")
        RafelLogger.logDiagnostic("[TURN] USER_TURN_STARTED: $newTurnId (genId=$newGen)")
        newTurnId
    }

    fun onTurnAudioEnd() = synchronized(turnSyncLock) {
        currentTurn?.let {
            it.isFrozen = true
            it.endTimeMs = System.currentTimeMillis()
            android.util.Log.i("RAFEL-TURN", "[TURN] USER_TURN_ENDED")
            android.util.Log.i("RAFEL-PIPE", "2. USER_AUDIO_END (turnId=${it.turnId})")
            RafelLogger.logDiagnostic("[TURN] USER_TURN_ENDED: ${it.turnId}")
        }
    }

    fun onUserTranscriptReceived(transcript: String) = synchronized(turnSyncLock) {
        val incoming = transcript.trim()
        if (incoming.isBlank()) return@synchronized

        val turn = currentTurn ?: run {
            val newTurnId = "turn_live_${System.currentTimeMillis()}_${turnSeqCounter.incrementAndGet()}"
            ActiveUserTurn(
                turnId = newTurnId,
                startTimeMs = System.currentTimeMillis()
            ).also { created ->
                currentTurn = created
                lastTurnId = created.turnId
                RafelLogger.logDiagnostic("Created ActiveUserTurn for incoming transcript: ${created.turnId}")
            }
        }

        val existing = turn.transcript?.trim().orEmpty()
        val accumulated = when {
            existing.isEmpty() -> incoming
            incoming.startsWith(existing, ignoreCase = true) -> incoming
            existing.endsWith(incoming, ignoreCase = true) -> existing
            else -> "$existing $incoming"
        }

        turn.transcript = accumulated
        liveInputTranscript = accumulated

        if (BuildConfig.DEBUG) {
            android.util.Log.i("RAFEL-DIAGNOSTIC", "INPUT_TRANSCRIPT_ACCUMULATED: turnId=${turn.turnId}, text=\"$accumulated\"")
        }

        val uiLine = "You: $accumulated"
        val currentMsgs = _messages.value
        if (turn.hasUiMessage) {
            val idx = currentMsgs.indexOfLast { it.startsWith("You: ") }
            if (idx >= 0) {
                val updated = currentMsgs.toMutableList()
                updated[idx] = uiLine
                _messages.value = updated
            } else {
                addMessage(uiLine)
            }
        } else {
            turn.hasUiMessage = true
            addMessage(uiLine)
        }

        com.example.conversation.RafelConversationManager.getInstance(context)
            .updateUserVoiceTranscript(turn.turnId, accumulated, persistToDb = false)
    }

    fun setUserTranscript(transcript: String) {
        onUserTranscriptReceived(transcript)
    }

    fun getCurrentTurnSnapshot(toolCallId: String): UserTurnContext = synchronized(turnSyncLock) {
        val turn = currentTurn
        if (turn == null) {
            UserTurnContext(
                userTurnId = "turn_none",
                transcript = null,
                toolCallId = toolCallId,
                consumedFlag = AtomicBoolean(false)
            )
        } else {
            UserTurnContext(
                userTurnId = turn.turnId,
                transcript = turn.transcript,
                toolCallId = toolCallId,
                consumedFlag = turn.consumed,
                executedToolCallIds = turn.executedToolCallIds
            )
        }
    }

    @Volatile private var lastToolName: String? = null
    @Volatile private var lastToolArgs: String? = null
    @Volatile private var lastToolResult: String? = null

    private fun executeToolCallsAndRespond(functionCalls: JsonArray, sessionId: Long) {
        val parsedCalls = functionCalls.map { callElement ->
            val callObj = callElement.jsonObject
            val id = callObj["id"]?.jsonPrimitive?.content ?: ""
            val name = callObj["name"]?.jsonPrimitive?.content ?: ""
            val args = callObj["args"]?.jsonObject ?: buildJsonObject { }
            Triple(id, name, args)
        }
        if (parsedCalls.isEmpty()) return

        // Synchronously mark tool-call active and cancel pre-tool watchdog BEFORE launching execution
        // so the 8s Stage-1 watchdog never kills long-running WhatsApp/YouTube/Contacts actions.
        synchronized(turnSyncLock) {
            currentTurn?.modelEmittedToolCall?.set(true)
        }
        cancelWatchdog()
        pendingToolCallCount.incrementAndGet()

        val turnSnapshots = parsedCalls.map { (id, name, args) ->
            if (BuildConfig.DEBUG) {
                android.util.Log.i("RAFEL-DIAGNOSTIC", "TOOL_CALL_RECEIVED: id=$id, name=$name, args=$args")
            }
            Triple(id, name, args) to getCurrentTurnSnapshot(toolCallId = id)
        }
        lastToolName = parsedCalls.last().second
        lastToolArgs = parsedCalls.last().third.toString()
        updateState(RafelVoiceState.WAITING_FOR_AI)

        scope.launch {
            var decremented = false
            try {
                val functionResponses = mutableListOf<JsonObject>()
                for ((callTriple, turnSnapshot) in turnSnapshots) {
                    val (id, name, args) = callTriple
                    if (id.isNotBlank() && cancelledToolCallIds.remove(id)) {
                        RafelLogger.logDiagnostic("Skipping cancelled toolCall before execution: id=$id, name=$name")
                        continue
                    }
                    if (BuildConfig.DEBUG) {
                        RafelLogger.logDiagnostic("Evaluating tool execution request: $name with turn=${turnSnapshot.userTurnId}, transcript: '${turnSnapshot.transcript}'")
                    }
                    val resultStr = try {
                        withTimeoutOrNull(TOOL_EXECUTION_TIMEOUT_MS) {
                            toolEngine.execute(name, args, turnSnapshot)
                        } ?: "TIMEOUT: Tool '$name' exceeded ${TOOL_EXECUTION_TIMEOUT_MS / 1000}s execution limit."
                    } catch (ce: kotlinx.coroutines.CancellationException) {
                        throw ce
                    } catch (e: Exception) {
                        "ERROR: Tool '$name' failed: ${e.message}"
                    }

                    val actionResult = toolEngine.resolveStructuredResult(id, name, resultStr)
                    lastToolResult = resultStr
                    if (BuildConfig.DEBUG) {
                        android.util.Log.i("RAFEL-DIAGNOSTIC", "TOOL_RESULT_SENT: id=$id, name=$name, status=${actionResult.status}, result=$resultStr")

                        val effectiveTranscript = turnSnapshot.transcript ?: liveInputTranscript ?: "VOICE_INPUT"
                        android.util.Log.i("RAFEL-ROUTER", "=== REQUEST ROUTER DIAGNOSTIC ===")
                        android.util.Log.i("RAFEL-ROUTER", "[REQUEST]\ntranscript=$effectiveTranscript\nintent=$name\nrouterDecision=TOOL_EXECUTION\ntoolSelected=$name\ntoolArguments=$args\nconversationContextUsed=true")
                        android.util.Log.i("RAFEL-ROUTER", "[RESPONSE]\nmodelText=${currentTurnAssistantText.toString().trim()}\ntoolResult=$resultStr\nfinalResponse=$resultStr")
                    }

                    if (id.isNotBlank() && cancelledToolCallIds.remove(id)) {
                        RafelLogger.logDiagnostic("Dropping toolResponse for cancelled call: id=$id, name=$name")
                        continue
                    }

                    val isOk = actionResult.status == ActionStatus.SUCCESS || actionResult.status == ActionStatus.PARTIAL_SUCCESS
                    val failureReason = if (actionResult.status == ActionStatus.FAILED || actionResult.status == ActionStatus.NEEDS_PERMISSION) {
                        ToolExecutionTracker.classifyFailureReason(name, actionResult)?.name
                    } else null

                    functionResponses.add(
                        buildJsonObject {
                            put("id", id)
                            put("name", name)
                            putJsonObject("response") {
                                put("result", resultStr)
                                put("status", actionResult.status.name)
                                put("ok", isOk)
                                put("needsConfirmation", actionResult.status == ActionStatus.NEEDS_CONFIRMATION)
                                put("needsPermission", actionResult.status == ActionStatus.NEEDS_PERMISSION)
                                actionResult.missingPermission?.let { put("missingPermission", it) }
                                actionResult.whatsAppState?.let { put("whatsAppState", it.name) }
                                failureReason?.let { put("failureReason", it) }
                            }
                        }
                    )
                }

                if (sessionId != currentSessionId.get()) {
                    RafelLogger.logDiagnostic("Dropping batched toolResponse: session changed (expected=$sessionId, current=${currentSessionId.get()})")
                    return@launch
                }

                pendingToolCallCount.decrementAndGet()
                decremented = true

                if (functionResponses.isEmpty()) {
                    if (_rafelState.value == RafelVoiceState.WAITING_FOR_AI && !modelTurnInProgress.get()) {
                        updateState(RafelVoiceState.LISTENING)
                    }
                    return@launch
                }

                val responseMsg = buildJsonObject {
                    putJsonObject("toolResponse") {
                        putJsonArray("functionResponses") {
                            functionResponses.forEach { add(it) }
                        }
                    }
                }
                turnRequestSentTimeMs.set(System.currentTimeMillis())
                currentTurnTtfrMs.set(0L)
                currentTurnTtfaMs.set(0L)
                webSocket?.send(responseMsg.toString())
                val turnIdForWatchdog = turnSnapshots.first().second.userTurnId
                startWatchdog(turnIdForWatchdog, currentGenerationId.get())
            } finally {
                if (!decremented) {
                    pendingToolCallCount.decrementAndGet()
                }
            }
        }
    }

    /**
     * Safety-net for Gemini Live turns where the audio model replies verbally (e.g. "WhatsApp khol diya!")
     * without emitting a toolCall frame. Only runs once per turn when NO tool was executed during the turn
     * and the verified user transcript clearly matches a safe, non-destructive local phone action.
     */
    internal fun mapSafeFallbackVoiceAction(transcript: String): Pair<String, JsonObject>? {
        val clean = transcript.trim()
        if (clean.isBlank()) return null
        val intentResult = com.example.tools.AssistantIntentRouter.classifyIntent(clean)
        if (!intentResult.explicitAction || intentResult.confidence < 0.90f) return null
        return when (intentResult.intent) {
            com.example.tools.AssistantIntent.OPEN_APP -> {
                val targetApp = intentResult.target?.takeIf { it.isNotBlank() } ?: return null
                "openApp" to buildJsonObject { put("appName", targetApp) }
            }
            com.example.tools.AssistantIntent.SEARCH_CONTACTS -> {
                val q = intentResult.target?.takeIf { it.isNotBlank() } ?: return null
                "searchContacts" to buildJsonObject { put("query", q) }
            }
            com.example.tools.AssistantIntent.CALL_CONTACT -> {
                val contact = intentResult.target?.takeIf { it.isNotBlank() } ?: return null
                // Safety: only opens dialer/confirmation (confirmed = false)
                "searchAndCallContact" to buildJsonObject {
                    put("contactName", contact)
                    put("useDialer", false)
                    put("confirmed", false)
                }
            }
            com.example.tools.AssistantIntent.SEARCH_YOUTUBE -> {
                val query = intentResult.target?.takeIf { it.isNotBlank() } ?: return null
                "searchYouTube" to buildJsonObject { put("query", query) }
            }
            com.example.tools.AssistantIntent.SEND_WHATSAPP -> {
                val contact = intentResult.target?.takeIf { it.isNotBlank() } ?: return null
                val msg = intentResult.secondaryData.orEmpty()
                "sendWhatsAppMessage" to buildJsonObject {
                    put("contactName", contact)
                    put("message", msg)
                    put("sendNow", false)
                    put("confirmed", false)
                }
            }
            com.example.tools.AssistantIntent.DEVICE_CONTROL -> {
                when (intentResult.target) {
                    "torch_on" -> "toggleTorch" to buildJsonObject { put("state", "on") }
                    "torch_off" -> "toggleTorch" to buildJsonObject { put("state", "off") }
                    "torch_toggle" -> "toggleTorch" to buildJsonObject { put("state", "toggle") }
                    "volume" -> {
                        val dir = intentResult.secondaryData ?: "up"
                        "adjustVolume" to buildJsonObject { put("direction", dir) }
                    }
                    "volume_percent" -> {
                        val pct = intentResult.secondaryData?.toIntOrNull()
                        if (pct != null) {
                            "setVolumePercent" to buildJsonObject { put("percent", pct) }
                        } else null
                    }
                    "brightness" -> {
                        val lvl = intentResult.secondaryData?.toIntOrNull()
                        if (lvl != null) {
                            "setBrightness" to buildJsonObject { put("level", lvl) }
                        } else null
                    }
                    "sim" -> "getSimCardInfo" to buildJsonObject {}
                    "maps", "navigate" -> {
                        val dest = intentResult.secondaryData?.takeIf { it.isNotBlank() } ?: return null
                        "openMaps" to buildJsonObject { put("destination", dest) }
                    }
                    "play_media" -> {
                        val q = intentResult.secondaryData?.takeIf { it.isNotBlank() } ?: return null
                        "playMedia" to buildJsonObject { put("query", q) }
                    }
                    "location" -> "getCurrentLocation" to buildJsonObject {}
                    "notifications" -> "openNotificationPanel" to buildJsonObject {}
                    "quick_settings" -> "openQuickSettings" to buildJsonObject {}
                    "click" -> {
                        val t = intentResult.secondaryData?.takeIf { it.isNotBlank() } ?: return null
                        "clickTextOnScreen" to buildJsonObject { put("text", t) }
                    }
                    "show_numbers" -> "performAccessibilityAction" to buildJsonObject {
                        put("actionType", "show_numbers")
                    }
                    "hide_numbers" -> "performAccessibilityAction" to buildJsonObject {
                        put("actionType", "hide_numbers")
                    }
                    "tap_number" -> {
                        val num = intentResult.secondaryData?.toIntOrNull() ?: return null
                        "performAccessibilityAction" to buildJsonObject {
                            put("actionType", "tap_number")
                            put("elementNumber", num)
                        }
                    }
                    "type_text" -> {
                        val rawSec = intentResult.secondaryData?.takeIf { it.isNotBlank() } ?: return null
                        if (rawSec.contains(":::")) {
                            val parts = rawSec.split(":::", limit = 2)
                            val fieldNum = parts[0].toIntOrNull()
                            val textVal = parts.getOrNull(1).orEmpty()
                            if (textVal.isBlank()) null
                            else "performAccessibilityAction" to buildJsonObject {
                                put("actionType", "type_text")
                                put("targetText", textVal)
                                if (fieldNum != null && fieldNum > 0) put("elementNumber", fieldNum)
                            }
                        } else {
                            "performAccessibilityAction" to buildJsonObject {
                                put("actionType", "type_text")
                                put("targetText", rawSec)
                            }
                        }
                    }
                    "accessibility_nav" -> "performAccessibilityAction" to buildJsonObject {
                        put("actionType", intentResult.secondaryData ?: "back")
                    }
                    else -> null
                }
            }
            com.example.tools.AssistantIntent.SET_ALARM -> {
                if (intentResult.target == "NEEDS_TIME" || intentResult.secondaryData == "AMBIGUOUS_PERIOD") {
                    null
                } else {
                    val parts = (intentResult.target ?: "").split(":")
                    val h = parts.getOrNull(0)?.toIntOrNull() ?: return null
                    val m = parts.getOrNull(1)?.toIntOrNull() ?: 0
                    "setAlarm" to buildJsonObject {
                        put("hour", h)
                        put("minute", m)
                        if (!intentResult.secondaryData.isNullOrBlank()) {
                            put("label", intentResult.secondaryData)
                        }
                    }
                }
            }
            com.example.tools.AssistantIntent.SET_TIMER -> {
                val sec = intentResult.target?.toIntOrNull()?.takeIf { it > 0 } ?: return null
                "setTimer" to buildJsonObject {
                    put("seconds", sec)
                    if (!intentResult.secondaryData.isNullOrBlank()) put("label", intentResult.secondaryData)
                }
            }
            com.example.tools.AssistantIntent.SET_REMINDER -> {
                if (intentResult.secondaryData == "NEEDS_TIME") {
                    null
                } else {
                    val title = intentResult.target?.takeIf { it.isNotBlank() } ?: return null
                    val meta = intentResult.secondaryData.orEmpty()
                    "setReminder" to buildJsonObject {
                        put("title", title)
                        when {
                            meta.startsWith("delay:") -> put("delayMinutes", meta.removePrefix("delay:").toIntOrNull() ?: 15)
                            meta.startsWith("time:") -> meta.removePrefix("time:").toLongOrNull()?.let { put("triggerAtMillis", it) }
                        }
                    }
                }
            }
            com.example.tools.AssistantIntent.SAVE_NOTE -> {
                val content = intentResult.target?.takeIf { it.isNotBlank() } ?: return null
                "saveNote" to buildJsonObject { put("content", content) }
            }
            com.example.tools.AssistantIntent.GET_NOTES -> {
                "getNotes" to buildJsonObject {
                    intentResult.target?.takeIf { it.isNotBlank() }?.let { put("query", it) }
                }
            }
            com.example.tools.AssistantIntent.TOGGLE_SETTING -> {
                val setting = intentResult.target?.takeIf { it.isNotBlank() } ?: return null
                "toggleDeviceSetting" to buildJsonObject {
                    put("setting", setting)
                    put("state", intentResult.secondaryData ?: "on")
                }
            }
            com.example.tools.AssistantIntent.MEDIA_CONTROL -> {
                "controlMedia" to buildJsonObject { put("action", intentResult.target ?: "pause") }
            }
            com.example.tools.AssistantIntent.DEVICE_STATUS -> {
                "getDeviceStatus" to buildJsonObject { put("type", intentResult.target ?: "all") }
            }
            com.example.tools.AssistantIntent.READ_MESSAGES -> {
                "readRecentMessages" to buildJsonObject {
                    intentResult.target?.takeIf { it.isNotBlank() }?.let { put("platform", it) }
                    put("limit", 3)
                }
            }
            com.example.tools.AssistantIntent.RECENT_CALLS -> {
                "getRecentCalls" to buildJsonObject {
                    put("filter", intentResult.target ?: "all")
                    put("limit", intentResult.secondaryData?.toIntOrNull() ?: 5)
                }
            }
            com.example.tools.AssistantIntent.DAILY_BRIEFING -> "getDailyBriefing" to buildJsonObject {}
            com.example.tools.AssistantIntent.RUN_ROUTINE -> {
                val r = intentResult.target?.takeIf { it.isNotBlank() } ?: return null
                "runRoutine" to buildJsonObject {
                    put("routineName", r)
                    intentResult.secondaryData?.takeIf { it.isNotBlank() }?.let { put("destination", it) }
                }
            }
            com.example.tools.AssistantIntent.LOG_EXPENSE -> {
                val raw = intentResult.target?.takeIf { it.isNotBlank() } ?: return null
                "logExpense" to buildJsonObject { put("rawText", raw) }
            }
            com.example.tools.AssistantIntent.EXPENSE_SUMMARY -> {
                "getExpenseSummary" to buildJsonObject { put("period", intentResult.target ?: "month") }
            }
            com.example.tools.AssistantIntent.READ_CLIPBOARD -> "readClipboard" to buildJsonObject {}
            com.example.tools.AssistantIntent.CONFIRM_ACTION -> "confirmPendingAction" to buildJsonObject {}
            com.example.tools.AssistantIntent.CANCEL_ACTION -> "cancelPendingAction" to buildJsonObject {}
            com.example.tools.AssistantIntent.DESCRIBE_SCREEN -> "describeScreen" to buildJsonObject {}
            com.example.tools.AssistantIntent.STOP_SCREEN_SHARE -> "stopScreenShare" to buildJsonObject {}
            com.example.tools.AssistantIntent.READ_SCREEN_TEXT -> "readScreenText" to buildJsonObject {}
            com.example.tools.AssistantIntent.ACCESSIBILITY_GESTURE -> {
                "accessibilityGesture" to buildJsonObject { put("action", intentResult.target ?: "back") }
            }
            com.example.tools.AssistantIntent.SAVE_MEMORY -> {
                val fact = intentResult.target?.takeIf { it.isNotBlank() } ?: clean
                "saveMemory" to buildJsonObject { put("fact", fact) }
            }
            com.example.tools.AssistantIntent.RECALL_MEMORY -> {
                "recallMemory" to buildJsonObject {
                    put("query", intentResult.target?.takeIf { it.isNotBlank() } ?: clean)
                    val timeHint = intentResult.secondaryData?.takeIf { it.isNotBlank() }
                    if (timeHint != null) put("timePeriod", timeHint)
                }
            }
            com.example.tools.AssistantIntent.SCAN_QR_BARCODE -> "scanQrBarcode" to buildJsonObject {}
            com.example.tools.AssistantIntent.FLIP_CAMERA -> "flipCamera" to buildJsonObject {}
            com.example.tools.AssistantIntent.START_CAMERA_VISION -> "startCameraVision" to buildJsonObject {}
            com.example.tools.AssistantIntent.STOP_CAMERA_VISION -> "stopCameraVision" to buildJsonObject {}
            com.example.tools.AssistantIntent.PLAY_MUSIC_VIBE -> {
                val vibe = intentResult.target?.takeIf { it.isNotBlank() } ?: "chill"
                "playMusicVibe" to buildJsonObject { put("vibe", vibe) }
            }
            com.example.tools.AssistantIntent.OPEN_IN_BROWSER -> {
                val urlOrQuery = intentResult.target?.takeIf { it.isNotBlank() } ?: return null
                "openInBrowser" to buildJsonObject { put("url", urlOrQuery) }
            }
            com.example.tools.AssistantIntent.CONNECT_COMPOSIO_APP -> {
                val appName = intentResult.target?.takeIf { it.isNotBlank() } ?: "all"
                "connectAppViaComposio" to buildJsonObject { put("appName", appName) }
            }
            com.example.tools.AssistantIntent.LIST_COMPOSIO_APPS -> {
                "listConnectedComposioApps" to buildJsonObject {}
            }
            else -> null
        }
    }

    internal fun maybeExecuteMissedVoiceActionOnTurnComplete(turn: ActiveUserTurn): Boolean {
        val transcript = turn.transcript?.trim().orEmpty()
        if (transcript.isBlank()) return false
        if (turn.modelEmittedToolCall.get() || turn.executedToolCallIds.isNotEmpty() || turn.consumed.get()) return false
        val mapped = mapSafeFallbackVoiceAction(transcript) ?: return false
        if (!turn.fallbackActionExecuted.compareAndSet(false, true)) return false

        val (toolName, toolArgs) = mapped
        val fallbackCallId = "live_fallback_${turn.turnId}_$toolName"
        val turnSnapshot = UserTurnContext(
            userTurnId = turn.turnId,
            transcript = transcript,
            toolCallId = fallbackCallId,
            consumedFlag = turn.consumed,
            executedToolCallIds = turn.executedToolCallIds
        )
        lastToolName = toolName
        lastToolArgs = toolArgs.toString()
        android.util.Log.i("RAFEL-DIAGNOSTIC", "LIVE_FALLBACK_ACTION: Model skipped toolCall for '$transcript'; executing $toolName($toolArgs) locally.")
        scope.launch {
            val resultStr = toolEngine.execute(toolName, toolArgs, turnSnapshot)
            val actionResult = toolEngine.resolveStructuredResult(fallbackCallId, toolName, resultStr)
            lastToolResult = resultStr
            android.util.Log.i("RAFEL-DIAGNOSTIC", "LIVE_FALLBACK_ACTION_RESULT: $toolName [${actionResult.status}] -> $resultStr")
            if (actionResult.status == ActionStatus.FAILED || actionResult.status == ActionStatus.NEEDS_PERMISSION) {
                val honestMsg = ToolSelfRecovery.buildHonestFailureExplanation(
                    toolName = toolName,
                    result = actionResult,
                    failureReason = null
                )
                runCatching {
                    val conv = RafelConversationManager.getInstance(context)
                    conv.startNewAssistantVoiceTurn()
                    conv.addRafelVoiceMessage(honestMsg)
                }
                com.example.RafelForegroundService.activeService?.speakOffline(honestMsg)
            }
        }
        return true
    }

    /**
     * Sends a proactive conversation turn to Gemini Live without reconnecting.
     * Returns true if sent over the active Live WebSocket, or false if unavailable.
     */
    fun sendProactiveTurn(prompt: String): Boolean {
        val ws = webSocket ?: return false
        if (!isSetupComplete) return false
        if (hasPendingToolCall()) {
            RafelLogger.logDiagnostic("sendProactiveTurn gated: pending toolResponse in flight")
            return false
        }
        val newGen = currentGenerationId.incrementAndGet()
        modelTurnChunkCount.set(0)
        modelTurnTotalAudioBytes.set(0L)
        modelTurnInProgress.set(false)
        currentTurnAssistantText.clear()
        currentTurnOutputTranscript.clear()
        forceNewUiAssistantLine = true
        com.example.conversation.RafelConversationManager.getInstance(context).startNewAssistantVoiceTurn()
        turnRequestSentTimeMs.set(System.currentTimeMillis())
        currentTurnTtfrMs.set(0L)
        currentTurnTtfaMs.set(0L)
        val turnId = "turn_proactive_${System.currentTimeMillis()}"
        startWatchdog(turnId, newGen)
        updateState(RafelVoiceState.WAITING_FOR_AI)

        // Cleanly close any open ambient mic audio stream so Gemini Live immediately responds to proactive clientContent
        ws.send("{\"realtimeInput\":{\"audioStreamEnd\":true}}")

        val msg = buildJsonObject {
            putJsonObject("clientContent") {
                putJsonArray("turns") {
                    add(buildJsonObject {
                        put("role", "user")
                        putJsonArray("parts") {
                            add(buildJsonObject { put("text", prompt) })
                        }
                    })
                }
                put("turnComplete", true)
            }
        }
        return ws.send(msg.toString())
    }

    private var activeTurnStartTime = 0L
    private var activeTurnAudioBytes = 0L

    /**
     * Streams an input PCM audio chunk (16kHz, mono) directly into Gemini Live.
     */
    fun sendAudioData(pcmData: ShortArray, length: Int) {
        val ws = webSocket ?: return
        if (!isSetupComplete) return
        if (hasPendingToolCall()) return

        if (activeTurnStartTime == 0L) {
            activeTurnStartTime = System.currentTimeMillis()
        }

        val byteArray = ByteArray(length * 2)
        for (i in 0 until length) {
            val sample = pcmData[i]
            byteArray[i * 2] = (sample.toInt() and 0x00FF).toByte()
            byteArray[i * 2 + 1] = (sample.toInt() shr 8).toByte()
        }
        activeTurnAudioBytes += byteArray.size
        currentTurnChunkCount++

        val base64Data = Base64.encodeToString(byteArray, Base64.NO_WRAP)
        val jsonString = "{\"realtimeInput\":{\"audio\":{\"mimeType\":\"audio/pcm;rate=16000\",\"data\":\"$base64Data\"}}}"
        RafelLiveDiagnostics.inputPcmBytesSent.value += byteArray.size
        ws.send(jsonString)
    }

    /**
     * Streams a captured screen frame (JPEG Base64) to the active Gemini Live Multimodal session.
     */
    fun sendImageFrame(base64Jpeg: String) {
        val ws = webSocket ?: return
        if (!isSetupComplete) return
        if (hasPendingToolCall()) {
            RafelLogger.logDiagnostic("sendImageFrame gated: pending toolResponse in flight")
            return
        }
        try {
            val jsonString = buildJsonObject {
                putJsonObject("realtimeInput") {
                    putJsonObject("video") {
                        put("mimeType", "image/jpeg")
                        put("data", base64Jpeg)
                    }
                }
            }.toString()
            ws.send(jsonString)
            android.util.Log.i("RAFEL-SCREEN", "Sent screen frame to Gemini Live (${base64Jpeg.length} chars)")
        } catch (e: Exception) {
            android.util.Log.e("RAFEL-SCREEN", "Failed to send image frame: ${e.message}")
        }
    }

    /**
     * Called when the user has finished speaking an utterance.
     * Let server-side VAD detect end of speech from continuous audio.
     * Starts the turn timeout watchdog to ensure UI never stays stuck on Thinking.
     */
    fun onUserSpeechFinished() {
        sendTurnComplete()
    }

    fun sendTurnComplete() {
        val ws = webSocket ?: return
        if (!isSetupComplete) {
            RafelLogger.logDiagnostic("sendTurnComplete deferred: setup not complete yet")
            return
        }
        if (hasPendingToolCall()) {
            RafelLogger.logDiagnostic("sendTurnComplete gated: pending toolResponse in flight")
            return
        }

        val endTime = System.currentTimeMillis()
        val startTime = if (activeTurnStartTime > 0L) activeTurnStartTime else endTime
        val duration = endTime - startTime

        RafelLiveDiagnostics.turnCompleteSent.value = true
        RafelLiveDiagnostics.log("TURN_COMPLETE_SENT")

        val bytesSent = activeTurnAudioBytes
        val turnId = currentTurn?.turnId ?: "turn_${System.currentTimeMillis()}"
        val genId = currentGenerationId.get()
        lastTurnId = turnId
        lastTurnDurationMs = duration
        lastTurnPcmBytes = bytesSent

        // Immediately signal audioStreamEnd so Gemini Live flushes its audio buffer
        // and starts streaming response right away instead of waiting for a silence timeout.
        ws.send("{\"realtimeInput\":{\"audioStreamEnd\":true}}")

        // Reset turn state and record turn send timestamp for TTFR & TTFA measurement
        turnRequestSentTimeMs.set(System.currentTimeMillis())
        currentTurnTtfrMs.set(0L)
        currentTurnTtfaMs.set(0L)
        activeTurnStartTime = 0L
        activeTurnAudioBytes = 0L
        onTurnAudioEnd()

        RafelLogger.logDiagnostic("[LIVE] audioStreamEnd sent, awaiting model turn")
        android.util.Log.i("RAFEL-DIAGNOSTIC", "MIC_AUDIO_SENT: bytes=$bytesSent, duration=${duration}ms, chunks=$currentTurnChunkCount, turnId=$turnId")
        android.util.Log.i("RAFEL-TURN", "[TURN] USER_TURN_AUDIO_STREAMED")
        android.util.Log.i("RAFEL-LIVE", "[LIVE] WAITING_FOR_MODEL_RESPONSE")

        startTurnTimeout(turnId, genId)
    }

    fun sendTextMessage(text: String) {
        if (webSocket == null || !isSetupComplete) return
        val newGen = currentGenerationId.incrementAndGet()
        modelTurnChunkCount.set(0)
        modelTurnTotalAudioBytes.set(0L)
        modelTurnInProgress.set(false)
        turnRequestSentTimeMs.set(System.currentTimeMillis())
        currentTurnTtfrMs.set(0L)
        currentTurnTtfaMs.set(0L)
        android.util.Log.i("RAFEL-TURN", "[TURN] USER_TURN_STARTED")
        synchronized(turnSyncLock) {
            val id = "turn_${System.currentTimeMillis()}_${turnSeqCounter.incrementAndGet()}"
            val turn = ActiveUserTurn(
                turnId = id,
                startTimeMs = System.currentTimeMillis(),
                endTimeMs = System.currentTimeMillis(),
                isFrozen = true,
                transcript = text
            )
            currentTurn = turn
            RafelLogger.logDiagnostic("Text UserTurn started: $id (genId=$newGen)")
        }
        android.util.Log.i("RAFEL-TURN", "[TURN] USER_TURN_ENDED")
        android.util.Log.i("RAFEL-TURN", "[TURN] USER_TURN_SENT")
        addMessage("You: $text")
        com.example.conversation.RafelConversationManager.getInstance(context).addUserVoiceMessage(text)
        updateState(RafelVoiceState.WAITING_FOR_AI)
        val turnIdVal = currentTurn?.turnId ?: "turn_text_$newGen"
        startWatchdog(turnIdVal, newGen)
        val msg = buildJsonObject {
            putJsonObject("clientContent") {
                putJsonArray("turns") {
                    add(buildJsonObject {
                        put("role", "user")
                        putJsonArray("parts") {
                            add(buildJsonObject { put("text", text) })
                        }
                    })
                }
                put("turnComplete", true)
            }
        }
        webSocket?.send(msg.toString())
    }

    fun notifyBargeIn() {
        cancelWatchdog()
        // Increment generation ID so that incoming audio chunks for current response are discarded
        val newGen = currentGenerationId.incrementAndGet()
        modelTurnInProgress.set(false)
        onServerInterrupted()
        RafelLogger.logDiagnostic("Barge-in notified to LiveSessionManager -> new genId=$newGen")
        updateState(RafelVoiceState.INTERRUPTED)
    }

    fun handleServerInterruption() {
        cancelWatchdog()
        currentGenerationId.incrementAndGet()
        modelTurnInProgress.set(false)
        onServerInterrupted()
        updateState(RafelVoiceState.INTERRUPTED)
    }

    fun updateState(newState: RafelVoiceState) {
        val oldState = _rafelState.value
        if (oldState != newState) {
            if (oldState == RafelVoiceState.WAITING_FOR_AI) {
                android.util.Log.i("RAFEL-STATE", "[STATE] THINKING_EXIT")
            }
            if (oldState == RafelVoiceState.AI_SPEAKING) {
                android.util.Log.i("RAFEL-STATE", "[STATE] SPEAKING_EXIT")
            }
            if (newState == RafelVoiceState.WAITING_FOR_AI) {
                android.util.Log.i("RAFEL-STATE", "[STATE] THINKING_ENTER")
            }
            if (newState == RafelVoiceState.AI_SPEAKING) {
                android.util.Log.i("RAFEL-STATE", "[STATE] SPEAKING_ENTER")
            }

            _rafelState.value = newState
            RafelLogger.logVoiceState(oldState, newState)
            onStateChange(newState)
        }
    }

    private fun updateAssistantOutputTranscript(fullRawText: String, persistToDb: Boolean) {
        val sanitized = com.example.ai.PersonaSettings.deduplicateSentencesInTurn(
            com.example.voice.VoiceBehaviorSettings.sanitizeForNaturalDelivery(fullRawText)
        ).trim()
        if (sanitized.isBlank()) return
        com.example.conversation.RafelConversationManager.getInstance(context)
            .updateRafelVoiceTranscript(sanitized, persistToDb = persistToDb)
        val current = _messages.value
        val last = current.lastOrNull()
        if (!forceNewUiAssistantLine && last != null && last.startsWith("Rafel: ")) {
            val updated = current.toMutableList()
            updated[updated.lastIndex] = "Rafel: $sanitized"
            _messages.value = updated
        } else {
            forceNewUiAssistantLine = false
            addMessage("Rafel: $sanitized")
        }
    }

    fun appendAssistantText(text: String) {
        val sanitized = com.example.voice.VoiceBehaviorSettings.sanitizeForNaturalDelivery(text)
        if (sanitized.isBlank()) return
        com.example.conversation.RafelConversationManager.getInstance(context).appendRafelVoiceChunk(sanitized)
        val current = _messages.value
        val last = current.lastOrNull()
        if (!forceNewUiAssistantLine && last != null && last.startsWith("Rafel: ")) {
            val prevBody = last.removePrefix("Rafel: ").trim()
            if (prevBody.endsWith(sanitized.trim(), ignoreCase = true)) {
                return
            }
            val updated = current.toMutableList()
            val sep = if (prevBody.isEmpty() || prevBody.endsWith(" ") || sanitized.startsWith(" ")) "" else " "
            val dedupedBody = com.example.ai.PersonaSettings.deduplicateSentencesInTurn(prevBody + sep + sanitized)
            updated[updated.lastIndex] = "Rafel: $dedupedBody"
            _messages.value = updated
        } else {
            forceNewUiAssistantLine = false
            addMessage("Rafel: ${com.example.ai.PersonaSettings.deduplicateSentencesInTurn(sanitized)}")
        }
    }

    private fun addMessage(msg: String) {
        val current = _messages.value
        // Bound conversation UI history to the most recent 50 messages to prevent memory growth in long sessions
        val updated = if (current.size >= 50) {
            current.drop(current.size - 49) + msg
        } else {
            current + msg
        }
        _messages.value = updated
    }

    @Synchronized
    fun stopSession() {
        currentSessionId.incrementAndGet()
        cancelConnectWatchdog()
        cancelWatchdog()
        pendingToolCallCount.set(0)
        cancelledToolCallIds.clear()
        postSetupReconnectCount.set(0)
        try {
            webSocket?.close(1000, "User stopped")
        } catch (e: Exception) {}
        webSocket = null
        isSetupComplete = false
        useMinimalSetupFallback = false
        attemptedLiveModels.clear()
        synchronized(turnSyncLock) {
            currentTurn = null
        }
        RafelLiveDiagnostics.webSocketState.value = "DISCONNECTED"
        RafelLiveDiagnostics.setupComplete.value = false
        updateState(RafelVoiceState.IDLE)
        addMessage("Session ended.")
    }

    fun isConnected(): Boolean = webSocket != null && isSetupComplete
}
