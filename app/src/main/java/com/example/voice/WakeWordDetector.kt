package com.example.voice

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.core.content.ContextCompat
import java.text.Normalizer
import java.util.Locale

/**
 * Low-power standby wake-word detector for hands-free "Hey Rafel" / "राफेल" activation
 * when the microphone stream is paused/muted.
 */
class WakeWordDetector(
    private val context: Context,
    private val onWakeWordDetected: (String) -> Unit
) {
    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private var speechRecognizer: SpeechRecognizer? = null

    @Volatile
    var isStandbyActive: Boolean = false
        private set

    private var restartRunnable: Runnable? = null

    companion object {
        private val LATIN_WAKE_REGEX = Regex("\\b(?:hey\\s+rafel|hi\\s+rafel|ok\\s+rafel|okay\\s+rafel|rafel|hey\\s+rafael|rafael)\\b")
        private val DEVANAGARI_WAKE_TERMS = listOf(
            "हे राफेल",
            "अरे राफेल",
            "ओके राफेल",
            "सुनो राफेल",
            "राफेल"
        )

        fun matchesWakeWord(transcript: String?): Boolean {
            if (transcript.isNullOrBlank()) return false
            val normalized = Normalizer.normalize(transcript.trim(), Normalizer.Form.NFC)
                .lowercase(Locale.ROOT)
                .replace(Regex("\\s+"), " ")
            if (LATIN_WAKE_REGEX.containsMatchIn(normalized)) return true
            return DEVANAGARI_WAKE_TERMS.any { normalized.contains(it) }
        }
    }

    fun startStandbyListening() {
        val hasAudio = ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasAudio) {
            RafelLogger.logDiagnostic("WakeWordDetector skipped: RECORD_AUDIO permission missing")
            return
        }
        isStandbyActive = true
        mainHandler.post {
            startRecognizerOnMainThread()
        }
    }

    fun stopStandbyListening() {
        isStandbyActive = false
        mainHandler.post {
            restartRunnable?.let { mainHandler.removeCallbacks(it) }
            restartRunnable = null
            try {
                speechRecognizer?.stopListening()
                speechRecognizer?.cancel()
                speechRecognizer?.destroy()
            } catch (_: Exception) {
            } finally {
                speechRecognizer = null
            }
        }
    }

    fun destroy() {
        stopStandbyListening()
    }

    fun playReadyChime() {
        try {
            val toneGen = ToneGenerator(AudioManager.STREAM_NOTIFICATION, 75)
            toneGen.startTone(ToneGenerator.TONE_PROP_BEEP, 160)
            mainHandler.postDelayed({
                try {
                    toneGen.release()
                } catch (_: Exception) {}
            }, 250L)
        } catch (_: Exception) {
            // Best-effort ready chime
        }
    }

    private fun startRecognizerOnMainThread() {
        if (!isStandbyActive) return
        if (!SpeechRecognizer.isRecognitionAvailable(appContext)) {
            RafelLogger.logDiagnostic("WakeWordDetector: SpeechRecognizer unavailable on device")
            return
        }
        try {
            if (speechRecognizer == null) {
                speechRecognizer = SpeechRecognizer.createSpeechRecognizer(appContext).apply {
                    setRecognitionListener(createRecognitionListener())
                }
            }
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-IN")
            }
            speechRecognizer?.startListening(intent)
        } catch (e: Exception) {
            RafelLogger.logDiagnostic("WakeWordDetector startListening error: ${e.message}")
            scheduleRestart(1500L)
        }
    }

    private fun scheduleRestart(delayMs: Long) {
        if (!isStandbyActive) return
        restartRunnable?.let { mainHandler.removeCallbacks(it) }
        val r = Runnable {
            if (isStandbyActive) {
                startRecognizerOnMainThread()
            }
        }
        restartRunnable = r
        mainHandler.postDelayed(r, delayMs)
    }

    private fun createRecognitionListener(): RecognitionListener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {}
        override fun onBeginningOfSpeech() {}
        override fun onRmsChanged(rmsdB: Float) {}
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() {}

        override fun onError(error: Int) {
            if (!isStandbyActive) return
            val delay = when (error) {
                SpeechRecognizer.ERROR_RECOGNIZER_BUSY,
                SpeechRecognizer.ERROR_AUDIO -> 1200L
                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> {
                    isStandbyActive = false
                    return
                }
                else -> 450L
            }
            scheduleRestart(delay)
        }

        override fun onResults(results: Bundle?) {
            val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
            val hit = matches.firstOrNull { matchesWakeWord(it) }
            if (hit != null) {
                stopStandbyListening()
                playReadyChime()
                onWakeWordDetected(hit)
            } else {
                scheduleRestart(350L)
            }
        }

        override fun onPartialResults(partialResults: Bundle?) {
            val matches = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
            val hit = matches.firstOrNull { matchesWakeWord(it) }
            if (hit != null) {
                stopStandbyListening()
                playReadyChime()
                onWakeWordDetected(hit)
            }
        }

        override fun onEvent(eventType: Int, params: Bundle?) {}
    }
}
