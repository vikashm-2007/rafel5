package com.example.voice

import android.content.Context
import com.example.ai.GeminiTextClient
import com.example.ai.router.AIModelManager
import com.example.conversation.RafelConversationManager
import com.example.tools.ToolExecutionEngine

/**
 * Outcome of a single automatic Voice Assistant fallback turn.
 */
data class VoiceFallbackTurnOutcome(
    val transcript: String,
    val replyText: String,
    val source: String,
    val isError: Boolean
)

/**
 * Automatic Voice Assistant Fallback Orchestrator:
 *
 *   Microphone (16kHz PCM / Android SpeechRecognizer)
 *     → Speech-to-Text (Android SpeechRecognizer or Gemini REST audio/wav STT)
 *     → Device Tool Check / Gemini REST API (generateContent)
 *     → Text Response
 *     → Text-to-Speech (OfflineSpeechManager)
 *
 * Activates seamlessly whenever Gemini Live WebSocket is disconnected or unavailable
 * so the user's Voice Assistant never goes silent, while always surfacing honest errors
 * if the Gemini API Key is missing or invalid.
 */
class VoiceFallbackOrchestrator(
    private val context: Context,
    private val conversationManager: RafelConversationManager = RafelConversationManager.getInstance(context),
    private val textClientProvider: () -> GeminiTextClient = {
        GeminiTextClient(aiModelManager = AIModelManager.getInstance(context))
    },
    private val speechManager: OfflineSpeechManager? = null
) {

    /**
     * Runs the fallback pipeline starting from an already-transcribed utterance
     * (for example, from Android SpeechRecognizer or Gemini REST STT).
     */
    suspend fun processTranscriptTurn(
        transcript: String,
        apiKey: String,
        toolEngine: ToolExecutionEngine? = null
    ): VoiceFallbackTurnOutcome {
        val cleanTranscript = transcript.trim()
        if (cleanTranscript.isBlank()) {
            return VoiceFallbackTurnOutcome(
                transcript = "",
                replyText = "",
                source = "EMPTY",
                isError = false
            )
        }

        val replyResult = conversationManager.generateVoiceFallbackReply(
            transcript = cleanTranscript,
            apiKey = apiKey,
            toolEngine = toolEngine
        )
        return VoiceFallbackTurnOutcome(
            transcript = cleanTranscript,
            replyText = replyResult.spokenText,
            source = replyResult.source,
            isError = replyResult.isError
        )
    }

    /**
     * Runs the full fallback pipeline from raw 16kHz 16-bit mono PCM audio captured by
     * [MicrophoneManager] + [VoiceActivityDetector]:
     *   PCM16 → WAV → Gemini REST STT → Tool Check / Gemini REST API → Text Response.
     *
     * Returns `null` if the captured audio contained only silence/noise.
     */
    suspend fun processCapturedPcmTurn(
        pcmBytes: ByteArray,
        apiKey: String,
        toolEngine: ToolExecutionEngine? = null
    ): VoiceFallbackTurnOutcome? {
        if (pcmBytes.size < 3200) {
            return null
        }

        val aiManager = AIModelManager.getInstance(context)
        val effectiveKey = apiKey.ifBlank { aiManager.resolveEffectiveApiKey() }
        val proxyOperational = com.example.ai.security.GeminiSecureGateway.isBackendProxyOperational()

        if (effectiveKey.isBlank() && !proxyOperational) {
            val errorReply = conversationManager.buildExplicitAiErrorReply(
                manager = aiManager,
                effectiveKey = "",
                error = null
            )
            return VoiceFallbackTurnOutcome(
                transcript = "",
                replyText = errorReply,
                source = "ERROR_NO_API_KEY",
                isError = true
            )
        }

        if (!aiManager.cloudInferenceEnabled.value || !aiManager.healthMonitor.isOnline.value) {
            val errorReply = conversationManager.buildExplicitAiErrorReply(
                manager = aiManager,
                effectiveKey = effectiveKey,
                error = null
            )
            return VoiceFallbackTurnOutcome(
                transcript = "",
                replyText = errorReply,
                source = "ERROR_OFFLINE",
                isError = true
            )
        }

        val wavBytes = GeminiTextClient.encodePcm16ToWav(
            pcmBytes = pcmBytes,
            sampleRate = VoiceConfig.SAMPLE_RATE_IN,
            channels = 1,
            bitsPerSample = 16
        )

        val sttResult = textClientProvider().transcribeAudioWav(
            apiKey = effectiveKey,
            wavBytes = wavBytes
        )
        if (sttResult.isFailure) {
            val errorReply = conversationManager.buildExplicitAiErrorReply(
                manager = aiManager,
                effectiveKey = effectiveKey,
                error = sttResult.exceptionOrNull()
            )
            return VoiceFallbackTurnOutcome(
                transcript = "",
                replyText = errorReply,
                source = RafelLiveDiagnostics.actualResponseSource.value,
                isError = true
            )
        }

        val transcript = sttResult.getOrNull()?.trim().orEmpty()
        if (transcript.isBlank()) {
            RafelLogger.logDiagnostic("VoiceFallbackOrchestrator: STT returned empty transcript (noise/silence ignored).")
            return null
        }

        RafelLogger.logDiagnostic("VoiceFallbackOrchestrator: STT recognized '$transcript' -> querying Gemini REST API...")
        return processTranscriptTurn(
            transcript = transcript,
            apiKey = effectiveKey,
            toolEngine = toolEngine
        )
    }

    /**
     * Speaks the generated text response using Android Text-to-Speech.
     */
    fun speakReply(
        replyText: String,
        onDone: (() -> Unit)? = null
    ) {
        val clean = replyText.trim()
        if (clean.isEmpty()) {
            onDone?.invoke()
            return
        }
        val tts = speechManager
        if (tts != null) {
            tts.speak(clean, flushQueue = true, onDone = onDone)
        } else {
            onDone?.invoke()
        }
    }
}
