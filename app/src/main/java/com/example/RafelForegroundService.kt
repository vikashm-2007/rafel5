package com.example

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.ai.AiBackend
import com.example.ai.AiBackendManager
import com.example.camera.CameraVisionManager
import com.example.floating.FloatingOverlayManager
import com.example.live.LiveSessionManager
import com.example.memory.ConversationTurnEntity
import com.example.memory.RafelMemoryDatabase
import com.example.notification.RafelNotificationListenerService
import com.example.phone.IncomingCallManager
import com.example.phone.IncomingCallState
import com.example.phone.PhoneControlManager
import com.example.tools.AssistantIntent
import com.example.tools.AssistantIntentRouter
import com.example.tools.ToolExecutionEngine
import com.example.tools.ToolSafetyGate
import com.example.voice.AudioPlaybackManager
import com.example.voice.MicrophoneManager
import com.example.voice.OfflineSpeechManager
import com.example.voice.ProactiveConversationManager
import com.example.voice.RafelLogger
import com.example.voice.RafelVoiceState
import com.example.voice.UserTurnManager
import com.example.voice.VoiceActivityDetector
import com.example.voice.VoiceConfig
import com.example.voice.WakeWordDetector
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Foreground Service for Rafel Online Assistant.
 *
 * Coordinates the pure online real-time voice pipeline:
 * - MicrophoneManager (16kHz audio capture with AEC/NS)
 * - VoiceActivityDetector (VAD with pre-roll buffering & barge-in detection)
 * - LiveSessionManager (Gemini Live WebSocket streaming on models/gemini-2.5-flash-native-audio-latest)
 * - VoiceFallbackOrchestrator (Automatic STT -> Gemini REST API -> TTS fallback when Live WS is unavailable)
 * - AudioPlaybackManager (24kHz progressive PCM audio output with AudioFocus & cancellation)
 * - Centralized Voice State Machine (Single source of truth)
 */
class RafelForegroundService : Service() {

    private val serviceJob = Job()
    private val serviceScope = CoroutineScope(Dispatchers.Main + serviceJob)

    private lateinit var toolEngine: ToolExecutionEngine
    lateinit var liveSessionManager: LiveSessionManager
        private set
    private lateinit var playbackManager: AudioPlaybackManager
    private lateinit var micManager: MicrophoneManager
    private lateinit var vadEngine: VoiceActivityDetector
    private lateinit var floatingOverlayManager: FloatingOverlayManager
    lateinit var proactiveManager: ProactiveConversationManager
        private set
    private var wakeWordDetector: WakeWordDetector? = null
    lateinit var offlineSpeechManager: OfflineSpeechManager
        private set
    lateinit var voiceFallbackOrchestrator: com.example.voice.VoiceFallbackOrchestrator
        private set

    @Volatile
    var isVoiceRestFallbackActive: Boolean = false
        private set
    private val fallbackPcmLock = Any()
    private val fallbackPcmBuffer = java.io.ByteArrayOutputStream()
    private var fallbackTurnJob: Job? = null

    lateinit var aiBackendManager: AiBackendManager
        private set
    val userTurnManager = UserTurnManager()
    private var currentActiveTurnId: Long = 0L
    private val memoryDao by lazy { RafelMemoryDatabase.getInstance(this).memoryDao() }

    companion object {
        const val CHANNEL_ID = "RAFEL_VOICE_CHANNEL"
        private val _currentState = MutableStateFlow(RafelVoiceState.IDLE)
        val currentStateFlow: StateFlow<RafelVoiceState> = _currentState.asStateFlow()
        val voiceStateFlow: StateFlow<RafelVoiceState> = currentStateFlow

        val currentState: RafelVoiceState
            get() = _currentState.value

        var onStateChange: ((RafelVoiceState) -> Unit)? = null

        private val _messages = MutableStateFlow<List<String>>(emptyList())
        val messages: StateFlow<List<String>> = _messages.asStateFlow()

        private val _isMicMuted = MutableStateFlow(false)
        val isMicMutedFlow: StateFlow<Boolean> = _isMicMuted.asStateFlow()

        private val _visualizerAmplitude = MutableStateFlow(0f)
        val visualizerAmplitudeFlow: StateFlow<Float> = _visualizerAmplitude.asStateFlow()

        private val _isServiceRunning = MutableStateFlow(false)
        val isServiceRunningFlow: StateFlow<Boolean> = _isServiceRunning.asStateFlow()

        @Volatile
        var activeService: RafelForegroundService? = null
        val activeToolEngine: ToolExecutionEngine?
            get() = activeService?.toolEngine
        val activeBackendManager: AiBackendManager?
            get() = activeService?.aiBackendManager

        fun toggleMicMute() {
            activeService?.toggleMicMuted()
        }

        fun showFloating() {
            activeService?.showFloatingOverlay()
        }

        fun hideFloating() {
            activeService?.hideFloatingOverlay()
        }

        fun isFloatingShowing(): Boolean {
            return activeService?.isFloatingOverlayShowing() ?: false
        }

        fun isServiceRunning(): Boolean = activeService != null

        fun isLiveConnected(): Boolean = activeService?.liveSessionManager?.isConnected() == true

        fun isMicActive(): Boolean = activeService?.isMicRunning() == true

        fun isPlaybackActive(): Boolean = activeService?.playbackManager?.isSpeaking() == true

        /**
         * Executes an instant local hands-free command triggered from the Floating Orb
         * (e.g., "numbers dikhao", "go back", "scroll down", "read screen text") via the
         * unified fast-path pipeline with voice feedback.
         */
        fun executeQuickHandsFreeCommand(commandText: String) {
            val svc = activeService ?: return
            svc.serviceScope.launch {
                val conv = com.example.conversation.RafelConversationManager.getInstance(svc)
                val outcome = conv.generateVoiceFallbackReply(
                    transcript = commandText,
                    apiKey = svc.getGeminiApiKey(),
                    toolEngine = svc.toolEngine
                )
                if (outcome.spokenText.isNotBlank()) {
                    _messages.value = (_messages.value + "Rafel: ${outcome.spokenText}").takeLast(50)
                    com.example.voice.RafelLiveDiagnostics.lastToolStatus.value = outcome.spokenText.take(80)
                    if (!svc.playbackManager.isSpeaking()) {
                        svc.speakOffline(outcome.spokenText)
                    }
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        activeService = this
        _isServiceRunning.value = true
        RafelLogger.logVoiceState(RafelVoiceState.IDLE, RafelVoiceState.IDLE)

        toolEngine = ToolExecutionEngine(this)

        // Initialize AI Backend Manager
        aiBackendManager = AiBackendManager(
            context = this,
            geminiKeyProvider = { getGeminiApiKey() }
        )

        // 1. Audio Playback Manager (Outputs Gemini Live speech at 24kHz)
        playbackManager = AudioPlaybackManager(
            context = this,
            onPlaybackStarted = {
                if (::proactiveManager.isInitialized) {
                    proactiveManager.onAssistantSpeechStarted()
                }
                updateVoiceState(RafelVoiceState.AI_SPEAKING)
            },
            onPlaybackFinished = {
                if (::vadEngine.isInitialized) {
                    vadEngine.notifyAiSpeechEnded()
                }
                if (_currentState.value == RafelVoiceState.AI_SPEAKING) {
                    _visualizerAmplitude.value = 0f
                    if (_isMicMuted.value) {
                        updateVoiceState(RafelVoiceState.MIC_OFF)
                    } else {
                        updateVoiceState(RafelVoiceState.LISTENING)
                    }
                    if (::proactiveManager.isInitialized) {
                        proactiveManager.onAssistantSpeechFinished(
                            isAiSpeaking = playbackManager.isSpeaking(),
                            isSessionConnected = isVoiceSessionReadyForProactive(),
                            isMicMuted = _isMicMuted.value
                        )
                    }
                }
            },
            onAudioPlayed = { pcmBytes ->
                com.example.avatar.RafelAvatarController.shared.onAudioChunk(pcmBytes)
            },
            onAmplitudeChanged = { amp ->
                if (_currentState.value == RafelVoiceState.AI_SPEAKING) {
                    _visualizerAmplitude.value = amp
                }
            }
        )

        // 2. Gemini Live Session Manager (models/gemini-2.5-flash-native-audio-latest)
        liveSessionManager = LiveSessionManager(
            context = this,
            toolEngine = toolEngine,
            onAudioOut = { generationId, audioData ->
                playbackManager.enqueueChunk(generationId, audioData)
            },
            onTurnComplete = { generationId ->
                playbackManager.markTurnComplete(generationId)
            },
            onServerInterrupted = {
                playbackManager.interruptAndFlush()
                _visualizerAmplitude.value = 0f
                updateVoiceState(RafelVoiceState.INTERRUPTED)
            },
            onStateChange = { sessionState ->
                updateVoiceState(sessionState)
            }
        ).apply {
            getPlaybackQueueBytes = { playbackManager.getQueuedBytes() }
            onSessionReady = {
                isVoiceRestFallbackActive = false
                if (::proactiveManager.isInitialized) {
                    proactiveManager.onSessionActivated(
                        isAiSpeaking = playbackManager.isSpeaking(),
                        isSessionConnected = true,
                        isMicMuted = _isMicMuted.value
                    )
                }
            }
            onLiveSessionUnavailable = { reason, isAuthError ->
                if (isAuthError) {
                    isVoiceRestFallbackActive = false
                    RafelLogger.logError("Gemini Live unavailable due to API Key error: $reason")
                    val currentMsgs = _messages.value
                    _messages.value = (currentMsgs + "⚠️ $reason").takeLast(50)
                    updateVoiceState(RafelVoiceState.ERROR)
                } else {
                    isVoiceRestFallbackActive = true
                    com.example.voice.RafelLiveDiagnostics.activeProvider.value = "GEMINI_REST_VOICE_FALLBACK"
                    com.example.voice.RafelLiveDiagnostics.lastFallbackReason.value = reason
                    RafelLogger.logDiagnostic("Gemini Live unavailable ($reason) — activating automatic Voice REST Fallback (STT → Gemini REST → TTS).")
                    val currentMsgs = _messages.value
                    _messages.value = (currentMsgs + "Rafel: Voice Fallback active (Gemini REST + TTS).").takeLast(50)
                    updateVoiceState(if (_isMicMuted.value) RafelVoiceState.MIC_OFF else RafelVoiceState.LISTENING)
                }
            }
        }

        // Proactive Conversation Manager (30-60s initial session delay + 60s silence delay + 3-5m subsequent cooldown)
        proactiveManager = ProactiveConversationManager(
            context = this,
            scope = serviceScope,
            onTriggerProactiveTurn = { prompt: String ->
                if (!_isMicMuted.value && !playbackManager.isSpeaking() && _currentState.value != RafelVoiceState.USER_SPEAKING) {
                    if (liveSessionManager.isConnected()) {
                        playbackManager.prepareForPlayback()
                        liveSessionManager.sendProactiveTurn(prompt)
                    } else if (isVoiceSessionReadyForProactive()) {
                        serviceScope.launch {
                            updateVoiceState(RafelVoiceState.WAITING_FOR_AI)
                            val openingLine = proactiveManager.lastGeneratedOpeningLine
                                ?: proactiveManager.selectNextProactiveOpeningLine()
                            val reply = com.example.conversation.RafelConversationManager.getInstance(this@RafelForegroundService)
                                .generateProactiveTurnReply(
                                    proactivePrompt = prompt,
                                    suggestedOpeningLine = openingLine,
                                    apiKey = getGeminiApiKey()
                                )
                            if (reply.isNotBlank()) {
                                val currentMsgs = _messages.value
                                _messages.value = (currentMsgs + "Rafel: $reply").takeLast(50)
                                com.example.avatar.RafelAvatarController.shared.onAssistantSpeechGenerated("Rafel: $reply")
                            }
                            updateVoiceState(if (_isMicMuted.value) RafelVoiceState.MIC_OFF else RafelVoiceState.LISTENING)
                            proactiveManager.onAssistantSpeechFinished(
                                isAiSpeaking = false,
                                isSessionConnected = isVoiceSessionReadyForProactive(),
                                isMicMuted = _isMicMuted.value
                            )
                        }
                    }
                }
            }
        )

        // Screen Capture Integration (Streams screen frames into Gemini Live)
        val screenManager = com.example.screen.ScreenCaptureManager.getInstance(this)
        screenManager.onFrameCaptured = { frameBase64 ->
            liveSessionManager.sendImageFrame(frameBase64)
        }
        screenManager.onSharingStateChanged = { _ ->
            updateForegroundServiceTypes()
        }

        // Offline Speech Manager (Local TTS announcements + SpeechRecognizer + Voice Fallback TTS)
        offlineSpeechManager = OfflineSpeechManager(this).apply {
            ensureInitialized()
        }
        voiceFallbackOrchestrator = com.example.voice.VoiceFallbackOrchestrator(
            context = this,
            speechManager = offlineSpeechManager
        )

        // Live Camera Vision Integration (Streams ~1 fps camera JPEG frames into Gemini Live)
        val cameraVisionManager = CameraVisionManager.getInstance(this)
        cameraVisionManager.onFrameCaptured = { frameBase64 ->
            liveSessionManager.sendImageFrame(frameBase64)
        }
        cameraVisionManager.onVisionStateChanged = { _ ->
            updateForegroundServiceTypes()
        }

        // Incoming Call Announcer Integration
        val incomingCallManager = IncomingCallManager.getInstance(this)
        incomingCallManager.onIncomingCallDetected = { callState ->
            handleIncomingCallAnnouncement(callState)
        }
        incomingCallManager.startMonitoring()

        // Driving / Bike Mode Auto-Readout for incoming WhatsApp / SMS / Messaging notifications
        RafelNotificationListenerService.onNewMessagePosted = { incomingMsg ->
            if (VoiceConfig.isDrivingModeEnabled(this) && !RafelNotificationListenerService.isReadingPaused) {
                PhoneControlManager.updateLastActiveContact(incomingMsg.senderName)
                val safePreview = incomingMsg.previewText.take(120)
                val spokenText = "${incomingMsg.platform.displayName} par ${incomingMsg.senderName} ka message aaya hai: $safePreview"
                if (liveSessionManager.isConnected() &&
                    !playbackManager.isSpeaking() &&
                    _currentState.value != RafelVoiceState.USER_SPEAKING
                ) {
                    playbackManager.prepareForPlayback()
                    liveSessionManager.sendProactiveTurn(
                        "Driving Mode incoming message alert: ${incomingMsg.platform.displayName} message from ${incomingMsg.senderName}: '$safePreview'. Read it aloud concisely in Hindi/Hinglish and ask if the user wants to reply."
                    )
                } else if (!playbackManager.isSpeaking()) {
                    offlineSpeechManager.speak(spokenText)
                }
            }
        }

        // 3. VAD Engine (Detects user speech onset, utterance end, and barge-in)
        vadEngine = VoiceActivityDetector(
            onSpeechStart = { preRollChunks ->
                if (::proactiveManager.isInitialized) {
                    proactiveManager.onUserSpeechStarted()
                }
                val isSpeaking = _currentState.value == RafelVoiceState.AI_SPEAKING ||
                        playbackManager.isSpeaking() ||
                        (::offlineSpeechManager.isInitialized && offlineSpeechManager.isSpeaking())

                // If user starts speaking while AI is speaking -> Instant Barge-in (when enabled in Voice Engine settings)
                if (isSpeaking && VoiceConfig.isBargeInEnabled(this)) {
                    RafelLogger.logInterruption("Barge-in on speech start! Halting playback.")
                    playbackManager.interruptAndFlush()
                    if (::offlineSpeechManager.isInitialized) {
                        offlineSpeechManager.stopSpeaking()
                    }
                    fallbackTurnJob?.cancel()
                    liveSessionManager.notifyBargeIn()
                    updateVoiceState(RafelVoiceState.INTERRUPTED)
                }
                updateVoiceState(RafelVoiceState.USER_SPEAKING)

                val turnId = userTurnManager.startNewTurn()
                currentActiveTurnId = turnId

                // Initialize fresh turn state and flush any prior turn audio
                liveSessionManager.onTurnAudioStart()
                playbackManager.flushPriorTurnAudio(liveSessionManager.getCurrentGenerationId())
                if (!_isMicMuted.value && liveSessionManager.isConnected()) {
                    // Send preceding pre-roll chunks (excluding the final triggering frame,
                    // which VAD dispatches immediately via onSpeechChunk).
                    val priorPreRoll = if (preRollChunks.size > 1) preRollChunks.dropLast(1) else emptyList()
                    priorPreRoll.forEach { chunk ->
                        liveSessionManager.sendAudioData(chunk, chunk.size)
                    }
                } else if (!_isMicMuted.value) {
                    // Buffer speech for automatic Voice REST Fallback (Mic -> STT -> Gemini REST -> TTS)
                    synchronized(fallbackPcmLock) {
                        fallbackPcmBuffer.reset()
                        val priorPreRoll = if (preRollChunks.size > 1) preRollChunks.dropLast(1) else emptyList()
                        priorPreRoll.forEach { chunk ->
                            appendShortsToFallbackBuffer(chunk, chunk.size)
                        }
                    }
                }
            },
            onSpeechChunk = { chunk, length ->
                if (!_isMicMuted.value && liveSessionManager.isConnected()) {
                    liveSessionManager.sendAudioData(chunk, length)
                } else if (!_isMicMuted.value) {
                    synchronized(fallbackPcmLock) {
                        appendShortsToFallbackBuffer(chunk, length)
                    }
                }
            },
            onSpeechEnd = {
                _visualizerAmplitude.value = 0f
                val isSpeaking = playbackManager.isSpeaking() ||
                    (::offlineSpeechManager.isInitialized && offlineSpeechManager.isSpeaking())

                if (!isSpeaking && _currentState.value != RafelVoiceState.AI_SPEAKING) {
                    if (liveSessionManager.isConnected()) {
                        val turnAudioBytes = liveSessionManager.getCurrentTurnAudioBytes()
                        val hasPendingTools = liveSessionManager.hasPendingToolCall()
                        if (hasPendingTools || turnAudioBytes < 2560L) {
                            RafelLogger.logDiagnostic("Skipping sendTurnComplete (bytes=$turnAudioBytes, pendingTools=$hasPendingTools)")
                            liveSessionManager.onTurnAudioEnd()
                            if (!hasPendingTools) {
                                updateVoiceState(if (_isMicMuted.value) RafelVoiceState.MIC_OFF else RafelVoiceState.LISTENING)
                            } else {
                                updateVoiceState(RafelVoiceState.WAITING_FOR_AI)
                            }
                        } else {
                            if (::proactiveManager.isInitialized) {
                                proactiveManager.onUserSpeechFinished(
                                    isAiSpeaking = true,
                                    isSessionConnected = true,
                                    isMicMuted = _isMicMuted.value
                                )
                            }
                            liveSessionManager.onUserSpeechFinished()
                            playbackManager.prepareForPlayback()
                            updateVoiceState(RafelVoiceState.WAITING_FOR_AI)
                        }
                    } else {
                        liveSessionManager.onTurnAudioEnd()
                        val capturedPcmBytes = synchronized(fallbackPcmLock) {
                            val bytes = fallbackPcmBuffer.toByteArray()
                            fallbackPcmBuffer.reset()
                            bytes
                        }
                        if (!_isMicMuted.value && capturedPcmBytes.size >= 3200) {
                            RafelLogger.logDiagnostic(
                                "Gemini Live disconnected — routing ${capturedPcmBytes.size}B audio to automatic Voice REST Fallback (STT → Gemini REST → TTS)."
                            )
                            isVoiceRestFallbackActive = true
                            processFallbackVoiceAudio(capturedPcmBytes)
                        } else {
                            updateVoiceState(if (_isMicMuted.value) RafelVoiceState.MIC_OFF else RafelVoiceState.LISTENING)
                        }
                    }
                } else {
                    RafelLogger.logDiagnostic("Speech ended but Rafel is already speaking. Preserving AI_SPEAKING.")
                }
            },
            onBargeInDetected = {
                if (!VoiceConfig.isBargeInEnabled(this)) {
                    return@VoiceActivityDetector
                }
                android.util.Log.i("RAFEL-DIAGNOSTIC", "BARGE_IN_DETECTED: user interrupted playback")
                RafelLogger.logInterruption("Instant barge-in detected. Stopping AI voice immediately.")
                if (::proactiveManager.isInitialized) {
                    proactiveManager.onUserSpeechStarted()
                }
                playbackManager.interruptAndFlush()
                if (::offlineSpeechManager.isInitialized) {
                    offlineSpeechManager.stopSpeaking()
                }
                fallbackTurnJob?.cancel()
                _visualizerAmplitude.value = 0f
                liveSessionManager.notifyBargeIn()
                updateVoiceState(RafelVoiceState.INTERRUPTED)
            }
        )

        // 4. Microphone Manager (16kHz capture)
        micManager = MicrophoneManager(
            context = this,
            onAudioChunkRead = { buffer, length ->
                val isSpeaking = _currentState.value == RafelVoiceState.AI_SPEAKING ||
                        playbackManager.isSpeaking() ||
                        (::offlineSpeechManager.isInitialized && offlineSpeechManager.isSpeaking())
                val isWaiting = _currentState.value == RafelVoiceState.WAITING_FOR_AI
                vadEngine.processFrame(buffer, length, isSpeaking, isWaiting)
            },
            onError = { errorMsg ->
                RafelLogger.logError("Microphone error: $errorMsg")
                updateVoiceState(RafelVoiceState.ERROR)
            },
            onAmplitudeChanged = { amp ->
                if (!_isMicMuted.value && (_currentState.value == RafelVoiceState.USER_SPEAKING || _currentState.value == RafelVoiceState.LISTENING)) {
                    _visualizerAmplitude.value = amp
                }
            }
        )

        // Observe messages from Gemini Live for UI logs and emotion detection
        serviceScope.launch {
            liveSessionManager.messages.collect { msgList ->
                _messages.value = msgList
                val lastMsg = msgList.lastOrNull()
                if (lastMsg != null) {
                    if (lastMsg.startsWith("Rafel:") || lastMsg.startsWith("Rafel is ready")) {
                        com.example.avatar.RafelAvatarController.shared.onAssistantSpeechGenerated(lastMsg)
                    } else if (lastMsg.startsWith("You:")) {
                        val userText = lastMsg.removePrefix("You:").trim()
                        com.example.avatar.RafelAvatarController.shared.onUserSpeechDetected(lastMsg)
                        if (::proactiveManager.isInitialized) {
                            proactiveManager.onUserTranscriptReceived(userText)
                        }
                    }
                }
            }
        }

        createNotificationChannel()
        if (!startForegroundServiceWithNotification()) {
            return
        }

        // Start subsystems
        floatingOverlayManager = FloatingOverlayManager(this)
        wakeWordDetector = WakeWordDetector(this) { matchedPhrase ->
            onWakeWordTriggered(matchedPhrase)
        }

        val micStarted = micManager.start()
        if (micStarted) {
            proactiveManager.onVoiceSessionStarted()
            updateVoiceState(RafelVoiceState.WAITING_FOR_AI)
            if (aiBackendManager.isGeminiActive()) {
                liveSessionManager.startSession()
                if (!liveSessionManager.isConnected() && isVoiceSessionReadyForProactive()) {
                    updateVoiceState(if (_isMicMuted.value) RafelVoiceState.MIC_OFF else RafelVoiceState.LISTENING)
                    proactiveManager.onSessionActivated(
                        isAiSpeaking = false,
                        isSessionConnected = true,
                        isMicMuted = _isMicMuted.value
                    )
                }
            } else if (isVoiceSessionReadyForProactive()) {
                updateVoiceState(if (_isMicMuted.value) RafelVoiceState.MIC_OFF else RafelVoiceState.LISTENING)
                proactiveManager.onSessionActivated(
                    isAiSpeaking = false,
                    isSessionConnected = true,
                    isMicMuted = _isMicMuted.value
                )
            }
        } else {
            proactiveManager.onVoiceSessionEnded()
            updateVoiceState(RafelVoiceState.ERROR)
        }
        updateWakeWordStandbyState()
    }

    private fun isVoiceSessionReadyForProactive(): Boolean {
        if (!isMicRunning()) return false
        val aiManager = com.example.ai.router.AIModelManager.getInstance(this)
        val isOfflineOrFallback = !aiManager.healthMonitor.isOnline.value ||
            !aiManager.cloudInferenceEnabled.value ||
            getGeminiApiKey().isBlank()
        return (::liveSessionManager.isInitialized && liveSessionManager.isConnected()) || isOfflineOrFallback
    }

    private var interruptedRestoreJob: kotlinx.coroutines.Job? = null

    private fun updateVoiceState(newState: RafelVoiceState) {
        val oldState = _currentState.value
        if (oldState != newState) {
            if (newState != RafelVoiceState.INTERRUPTED) {
                interruptedRestoreJob?.cancel()
                interruptedRestoreJob = null
            }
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

            _currentState.value = newState
            if (newState == RafelVoiceState.INTERRUPTED) {
                interruptedRestoreJob?.cancel()
                interruptedRestoreJob = serviceScope.launch {
                    kotlinx.coroutines.delay(150L)
                    if (_currentState.value == RafelVoiceState.INTERRUPTED &&
                        (!::playbackManager.isInitialized || !playbackManager.isSpeaking()) &&
                        (!::vadEngine.isInitialized || !vadEngine.isUserSpeaking())
                    ) {
                        updateVoiceState(if (_isMicMuted.value) RafelVoiceState.MIC_OFF else RafelVoiceState.LISTENING)
                    }
                }
            }
            if (newState == RafelVoiceState.LISTENING &&
                ::proactiveManager.isInitialized &&
                !proactiveManager.isScheduled() &&
                ::liveSessionManager.isInitialized &&
                ::playbackManager.isInitialized
            ) {
                proactiveManager.onSessionActivated(
                    isAiSpeaking = playbackManager.isSpeaking(),
                    isSessionConnected = isVoiceSessionReadyForProactive(),
                    isMicMuted = _isMicMuted.value
                )
            }
            RafelLogger.logDiagnostic("Rafel voice state: [${oldState.name}] -> [${newState.name}] ('${newState.displayText}')")
            RafelLogger.logVoiceState(oldState, newState)
            com.example.avatar.RafelAvatarController.shared.onVoiceStateChanged(newState)
            onStateChange?.invoke(newState)
            updateNotification(newState.displayText)
        }
    }

    private fun startForegroundServiceWithNotification(): Boolean {
        return updateForegroundServiceTypes()
    }

    fun updateForegroundServiceTypes(): Boolean {
        val hasRecordAudio = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && !hasRecordAudio) {
            RafelLogger.logError("Cannot start microphone foreground service on API 34+ without RECORD_AUDIO permission.")
            updateVoiceState(RafelVoiceState.ERROR)
            stopSelf()
            return false
        }

        val isScreenSharing = com.example.screen.ScreenCaptureManager.getInstance(this).isSharingFlow.value
        val isCameraVision = CameraVisionManager.getInstance(this).isVisionActiveFlow.value
        val hasCamera = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.CAMERA
        ) == PackageManager.PERMISSION_GRANTED
        val isDriving = VoiceConfig.isDrivingModeEnabled(this)

        val label = when {
            isCameraVision && isScreenSharing -> "Camera Vision, Screen & Voice Active"
            isCameraVision -> "Live Camera Vision & Voice Active"
            isScreenSharing -> "Live Screen Sharing & Voice Active"
            isDriving -> "Driving Mode • ${_currentState.value.displayText}"
            else -> _currentState.value.displayText
        }
        val notification = createNotification(label)
        val fgType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            var type = ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && isCameraVision && hasCamera) {
                type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
            }
            type
        } else {
            0
        }
        return try {
            androidx.core.app.ServiceCompat.startForeground(this, 101, notification, fgType)
            true
        } catch (e: Exception) {
            RafelLogger.logError("Failed to start microphone foreground service", e)
            updateVoiceState(RafelVoiceState.ERROR)
            stopSelf()
            false
        }
    }

    private fun updateNotification(contentText: String) {
        try {
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            manager?.notify(101, createNotification(contentText))
        } catch (e: Exception) {
            RafelLogger.logError("Failed to update notification", e)
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Rafel Assistant Service",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Shows real-time voice assistant status"
            }
            val manager = getSystemService(NotificationManager::class.java)
            manager?.createNotificationChannel(channel)
        }
    }

    private fun createNotification(contentText: String): Notification {
        val openAppIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val micActionTitle = if (_isMicMuted.value) "Resume mic" else "Pause mic"
        val toggleMicPendingIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, RafelForegroundService::class.java).apply { action = "TOGGLE_MIC" },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopPendingIntent = PendingIntent.getService(
            this,
            2,
            Intent(this, RafelForegroundService::class.java).apply { action = "STOP" },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val displayStatus = if (_isMicMuted.value) "Mic Muted" else contentText

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("RAFel is active")
            .setContentText(displayStatus)
            .setSmallIcon(R.mipmap.ic_launcher_round)
            .setContentIntent(openAppIntent)
            .addAction(
                if (_isMicMuted.value) android.R.drawable.ic_btn_speak_now else android.R.drawable.ic_lock_silent_mode,
                micActionTitle,
                toggleMicPendingIntent
            )
            .addAction(
                android.R.drawable.ic_menu_agenda,
                "Open Rafel",
                openAppIntent
            )
            .addAction(
                android.R.drawable.ic_menu_close_clear_cancel,
                "Stop Rafel",
                stopPendingIntent
            )
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOngoing(true)
            .build()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            "STOP" -> {
                stopSelf()
                return START_NOT_STICKY
            }
            "TOGGLE_MIC" -> {
                toggleMicMuted()
                return START_STICKY
            }
            "SHOW_FLOATING" -> {
                showFloatingOverlay()
                return START_STICKY
            }
            "HIDE_FLOATING" -> {
                hideFloatingOverlay()
                return START_STICKY
            }
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    fun sendTextMessage(text: String) {
        val convManager = com.example.conversation.RafelConversationManager.getInstance(this)
        convManager.processUserTextMessage(text, getGeminiApiKey(), toolEngine)
    }

    fun getGeminiApiKey(): String {
        return com.example.ai.security.SecureApiKeyStore.getApiKey(this)
    }

    fun setMicMuted(muted: Boolean) {
        _isMicMuted.value = muted
        micManager.setMuted(muted)
        updateNotification(if (muted) "Mic Muted" else _currentState.value.displayText)
        if (muted) {
            if (::proactiveManager.isInitialized) {
                proactiveManager.cancelScheduledPrompt("Microphone muted by user")
            }
            _visualizerAmplitude.value = 0f
            if (!playbackManager.isSpeaking() && _currentState.value != RafelVoiceState.AI_SPEAKING) {
                vadEngine.reset()
                updateVoiceState(RafelVoiceState.MIC_OFF)
            }
        } else {
            if (_currentState.value == RafelVoiceState.MIC_OFF) {
                updateVoiceState(RafelVoiceState.LISTENING)
            }
            if (::proactiveManager.isInitialized && isVoiceSessionReadyForProactive() && !playbackManager.isSpeaking()) {
                proactiveManager.onSessionActivated(
                    isAiSpeaking = false,
                    isSessionConnected = true,
                    isMicMuted = false
                )
            }
        }
        updateWakeWordStandbyState()
    }

    fun toggleMicMuted() {
        setMicMuted(!_isMicMuted.value)
    }

    fun setWakeWordModeEnabled(enabled: Boolean) {
        VoiceConfig.setWakeWordEnabled(this, enabled)
        updateWakeWordStandbyState()
    }

    fun updateWakeWordStandbyState() {
        val detector = wakeWordDetector ?: return
        val batterySaver = VoiceConfig.isBatterySaverEnabled(this)
        if (batterySaver) {
            detector.stopStandbyListening()
            CameraVisionManager.getInstance(this).stopCameraVision()
            return
        }
        val shouldStandby = VoiceConfig.isWakeWordEnabled(this) && _isMicMuted.value
        if (shouldStandby) {
            detector.startStandbyListening()
        } else {
            detector.stopStandbyListening()
        }
    }

    fun applyBatterySaverMode(enabled: Boolean) {
        VoiceConfig.setBatterySaverEnabled(this, enabled)
        if (enabled) {
            wakeWordDetector?.stopStandbyListening()
            CameraVisionManager.getInstance(this).stopCameraVision()
        } else {
            updateWakeWordStandbyState()
        }
    }

    fun handleWakeWordTranscriptTrigger(transcript: String): Boolean {
        if (!VoiceConfig.isWakeWordEnabled(this)) return false
        if (!WakeWordDetector.matchesWakeWord(transcript)) return false
        onWakeWordTriggered(transcript)
        return true
    }

    private fun onWakeWordTriggered(matchedPhrase: String) {
        RafelLogger.logDiagnostic("Wake word triggered: '$matchedPhrase'")
        wakeWordDetector?.stopStandbyListening()
        wakeWordDetector?.playReadyChime()
        if (_isMicMuted.value) {
            setMicMuted(false)
        }
        if (::micManager.isInitialized && !micManager.isRunning()) {
            micManager.start()
        }
        if (::liveSessionManager.isInitialized && !liveSessionManager.isConnected() && aiBackendManager.isGeminiActive()) {
            liveSessionManager.startSession()
        }
    }

    fun showFloatingOverlay() {
        floatingOverlayManager.showOverlay()
    }

    fun hideFloatingOverlay() {
        floatingOverlayManager.hideOverlay()
    }

    fun isFloatingOverlayShowing(): Boolean {
        return floatingOverlayManager.isShowing()
    }

    fun isMicRunning(): Boolean {
        return ::micManager.isInitialized && micManager.isRunning() && !_isMicMuted.value
    }

    fun reconnectSession() {
        RafelLogger.logDiagnostic("Reconnecting Gemini Live session...")
        vadEngine.reset()
        playbackManager.interruptAndFlush()
        liveSessionManager.stopSession()
        if (!micManager.isRunning()) {
            micManager.start()
        }
        if (::proactiveManager.isInitialized) {
            proactiveManager.onVoiceSessionStarted()
        }
        updateVoiceState(if (_isMicMuted.value) RafelVoiceState.MIC_OFF else RafelVoiceState.WAITING_FOR_AI)
        liveSessionManager.startSession()
        if (!liveSessionManager.isConnected() && isVoiceSessionReadyForProactive()) {
            updateVoiceState(if (_isMicMuted.value) RafelVoiceState.MIC_OFF else RafelVoiceState.LISTENING)
            if (::proactiveManager.isInitialized) {
                proactiveManager.onSessionActivated(
                    isAiSpeaking = false,
                    isSessionConnected = true,
                    isMicMuted = _isMicMuted.value
                )
            }
        }
    }

    private fun handleIncomingCallAnnouncement(callState: IncomingCallState) {
        val isDriving = VoiceConfig.isDrivingModeEnabled(this)
        if (_isMicMuted.value && !isDriving) return

        val announcement = "${callState.displayCaller} ka call aa raha hai."
        RafelLogger.logDiagnostic("IncomingCallAnnouncement: $announcement")
        if (::liveSessionManager.isInitialized &&
            liveSessionManager.isConnected() &&
            !playbackManager.isSpeaking() &&
            _currentState.value != RafelVoiceState.USER_SPEAKING
        ) {
            playbackManager.prepareForPlayback()
            liveSessionManager.sendProactiveTurn(
                "Incoming phone call alert: '${callState.displayCaller}' is calling right now. Announce in Hindi/Hinglish: '$announcement' and ask if the user wants to silence, decline, or send a quick reply."
            )
        } else if (::offlineSpeechManager.isInitialized && !playbackManager.isSpeaking()) {
            offlineSpeechManager.speak(announcement)
        }
    }

    fun refreshCallMonitoring() {
        IncomingCallManager.getInstance(this).startMonitoring()
    }

    fun speakOffline(text: String) {
        if (::offlineSpeechManager.isInitialized) {
            offlineSpeechManager.speak(text)
        }
    }

    private fun appendShortsToFallbackBuffer(chunk: ShortArray, length: Int) {
        // Cap buffered utterance at ~10 seconds (320,000 bytes @ 16kHz 16-bit mono)
        if (fallbackPcmBuffer.size() >= 320_000) return
        val safeLen = length.coerceAtMost(chunk.size)
        val bytes = ByteArray(safeLen * 2)
        for (i in 0 until safeLen) {
            val sample = chunk[i].toInt()
            bytes[i * 2] = (sample and 0x00FF).toByte()
            bytes[i * 2 + 1] = ((sample shr 8) and 0xFF).toByte()
        }
        fallbackPcmBuffer.write(bytes)
    }

    private fun processFallbackVoiceAudio(pcmBytes: ByteArray) {
        fallbackTurnJob?.cancel()
        fallbackTurnJob = serviceScope.launch {
            updateVoiceState(RafelVoiceState.WAITING_FOR_AI)
            val outcome = try {
                voiceFallbackOrchestrator.processCapturedPcmTurn(
                    pcmBytes = pcmBytes,
                    apiKey = getGeminiApiKey(),
                    toolEngine = toolEngine
                )
            } catch (e: Exception) {
                RafelLogger.logError("Automatic Voice REST Fallback error", e)
                null
            }

            if (outcome == null || outcome.replyText.isBlank()) {
                updateVoiceState(if (_isMicMuted.value) RafelVoiceState.MIC_OFF else RafelVoiceState.LISTENING)
                return@launch
            }

            if (outcome.transcript.isNotBlank()) {
                _messages.value = (_messages.value + "You: ${outcome.transcript}").takeLast(50)
                com.example.avatar.RafelAvatarController.shared.onUserSpeechDetected("You: ${outcome.transcript}")
            }
            val displayReply = if (outcome.isError) outcome.replyText else "Rafel: ${outcome.replyText}"
            _messages.value = (_messages.value + displayReply).takeLast(50)
            com.example.avatar.RafelAvatarController.shared.onAssistantSpeechGenerated(displayReply)

            updateVoiceState(RafelVoiceState.AI_SPEAKING)
            voiceFallbackOrchestrator.speakReply(outcome.replyText) {
                if (::vadEngine.isInitialized) {
                    vadEngine.notifyAiSpeechEnded()
                }
                if (outcome.source == "ERROR_NO_API_KEY" || outcome.source == "ERROR_AUTH") {
                    updateVoiceState(RafelVoiceState.ERROR)
                } else {
                    updateVoiceState(if (_isMicMuted.value) RafelVoiceState.MIC_OFF else RafelVoiceState.LISTENING)
                }
            }
        }
    }

    fun triggerOfflineVoiceCommand() {
        if (!::offlineSpeechManager.isInitialized) return
        val wasMicRunning = ::micManager.isInitialized && micManager.isRunning()
        if (wasMicRunning) {
            // Temporarily release AudioRecord so Android SpeechRecognizer can access the mic cleanly
            micManager.stop()
        }
        updateVoiceState(RafelVoiceState.LISTENING)
        offlineSpeechManager.listenOnceOffline(
            onResult = { spokenText ->
                serviceScope.launch {
                    updateVoiceState(RafelVoiceState.WAITING_FOR_AI)
                    val outcome = voiceFallbackOrchestrator.processTranscriptTurn(
                        transcript = spokenText,
                        apiKey = getGeminiApiKey(),
                        toolEngine = toolEngine
                    )
                    if (outcome.replyText.isNotBlank()) {
                        _messages.value = (_messages.value + "You: $spokenText" + "Rafel: ${outcome.replyText}").takeLast(50)
                        com.example.avatar.RafelAvatarController.shared.onAssistantSpeechGenerated("Rafel: ${outcome.replyText}")
                        updateVoiceState(RafelVoiceState.AI_SPEAKING)
                        voiceFallbackOrchestrator.speakReply(outcome.replyText) {
                            if (wasMicRunning && !_isMicMuted.value && ::micManager.isInitialized && !micManager.isRunning()) {
                                micManager.start()
                            }
                            if (::vadEngine.isInitialized) {
                                vadEngine.notifyAiSpeechEnded()
                            }
                            updateVoiceState(if (_isMicMuted.value) RafelVoiceState.MIC_OFF else RafelVoiceState.LISTENING)
                        }
                    } else {
                        if (wasMicRunning && !_isMicMuted.value && ::micManager.isInitialized && !micManager.isRunning()) {
                            micManager.start()
                        }
                        updateVoiceState(if (_isMicMuted.value) RafelVoiceState.MIC_OFF else RafelVoiceState.LISTENING)
                    }
                }
            },
            onError = { err ->
                RafelLogger.logDiagnostic("Voice Fallback STT error: $err")
                if (wasMicRunning && !_isMicMuted.value && ::micManager.isInitialized && !micManager.isRunning()) {
                    micManager.start()
                }
                updateVoiceState(if (_isMicMuted.value) RafelVoiceState.MIC_OFF else RafelVoiceState.LISTENING)
            }
        )
    }

    override fun onDestroy() {
        super.onDestroy()
        if (::proactiveManager.isInitialized) {
            proactiveManager.onVoiceSessionEnded()
        }
        RafelNotificationListenerService.onNewMessagePosted = null
        CameraVisionManager.getInstance(this).stopCameraVision()
        IncomingCallManager.getInstance(this).stopMonitoring()
        if (::offlineSpeechManager.isInitialized) {
            offlineSpeechManager.shutdown()
        }
        activeService = null
        _isServiceRunning.value = false
        RafelLogger.logVoiceState(_currentState.value, RafelVoiceState.IDLE)
        _currentState.value = RafelVoiceState.IDLE
        onStateChange?.invoke(RafelVoiceState.IDLE)

        if (::floatingOverlayManager.isInitialized) {
            floatingOverlayManager.destroy()
        }
        wakeWordDetector?.destroy()
        wakeWordDetector = null
        if (::micManager.isInitialized) {
            micManager.stop()
        }
        if (::playbackManager.isInitialized) {
            playbackManager.release()
        }
        if (::liveSessionManager.isInitialized) {
            liveSessionManager.stopSession()
        }
        serviceJob.cancel()
    }
}
