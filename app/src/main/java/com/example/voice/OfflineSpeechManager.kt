package com.example.voice

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.core.content.ContextCompat
import java.util.Locale
import java.util.UUID

/**
 * Local Android TextToSpeech + SpeechRecognizer helper used for:
 * - True Offline Basic Mode voice commands & spoken confirmations
 * - Driving Mode incoming message readouts when Live WebSocket is idle/offline
 * - Incoming call announcements
 */
class OfflineSpeechManager(context: Context) {

    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    private var tts: TextToSpeech? = null
    @Volatile
    private var isTtsReady = false
    private val pendingQueue = mutableListOf<Pair<String, (() -> Unit)?>>()
    private val utteranceCallbacks = java.util.concurrent.ConcurrentHashMap<String, () -> Unit>()
    private val utteranceTimeouts = java.util.concurrent.ConcurrentHashMap<String, Runnable>()

    private var speechRecognizer: SpeechRecognizer? = null

    @Volatile
    var onSpeechStart: (() -> Unit)? = null

    @Volatile
    var onSpeechDone: (() -> Unit)? = null

    fun isSpeaking(): Boolean {
        return try {
            tts?.isSpeaking == true
        } catch (_: Exception) {
            false
        }
    }

    private fun dispatchUtteranceComplete(utteranceId: String?) {
        if (utteranceId != null) {
            utteranceTimeouts.remove(utteranceId)?.let { mainHandler.removeCallbacks(it) }
            utteranceCallbacks.remove(utteranceId)?.let { cb ->
                mainHandler.post { cb.invoke() }
            }
        }
        onSpeechDone?.invoke()
    }

    fun ensureInitialized() {
        if (tts != null) return
        try {
            tts = TextToSpeech(appContext) { status ->
                isTtsReady = (status == TextToSpeech.SUCCESS)
                if (isTtsReady) {
                    tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                        override fun onStart(utteranceId: String?) {
                            onSpeechStart?.invoke()
                        }

                        override fun onDone(utteranceId: String?) {
                            dispatchUtteranceComplete(utteranceId)
                        }

                        @Deprecated("Deprecated in Java")
                        override fun onError(utteranceId: String?) {
                            dispatchUtteranceComplete(utteranceId)
                        }
                    })
                    flushPendingQueue()
                } else {
                    flushPendingCallbacksOnly()
                }
            }
        } catch (e: Exception) {
            RafelLogger.logDiagnostic("OfflineSpeechManager TTS init unavailable: ${e.message}")
            isTtsReady = false
        }
    }

    fun speak(text: String, flushQueue: Boolean = true, onDone: (() -> Unit)? = null) {
        val clean = text.trim()
        if (clean.isEmpty()) {
            onDone?.invoke()
            return
        }
        ensureInitialized()
        if (!isTtsReady) {
            synchronized(pendingQueue) {
                if (pendingQueue.size < 8) {
                    pendingQueue.add(clean to onDone)
                }
            }
            return
        }
        speakInternal(clean, flushQueue, onDone)
    }

    private fun flushPendingQueue() {
        val items = synchronized(pendingQueue) {
            val copy = pendingQueue.toList()
            pendingQueue.clear()
            copy
        }
        items.forEachIndexed { idx, (text, cb) ->
            speakInternal(text, flushQueue = (idx == 0), onDone = cb)
        }
    }

    private fun flushPendingCallbacksOnly() {
        val items = synchronized(pendingQueue) {
            val copy = pendingQueue.toList()
            pendingQueue.clear()
            copy
        }
        items.forEach { (_, cb) -> cb?.invoke() }
    }

    private fun speakInternal(text: String, flushQueue: Boolean, onDone: (() -> Unit)?) {
        try {
            val engine = tts
            if (engine == null) {
                onDone?.invoke()
                return
            }
            val locale = chooseLocaleForText(text)
            val res = engine.setLanguage(locale)
            if (res == TextToSpeech.LANG_MISSING_DATA || res == TextToSpeech.LANG_NOT_SUPPORTED) {
                engine.setLanguage(Locale("en", "IN"))
            }
            val mode = if (flushQueue) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
            val uttId = "rafel_tts_${UUID.randomUUID()}"
            if (onDone != null) {
                utteranceCallbacks[uttId] = onDone
                val timeoutMs = (text.length * 90L).coerceIn(4000L, 25000L)
                val timeoutRunnable = Runnable {
                    utteranceTimeouts.remove(uttId)
                    utteranceCallbacks.remove(uttId)?.invoke()
                }
                utteranceTimeouts[uttId] = timeoutRunnable
                mainHandler.postDelayed(timeoutRunnable, timeoutMs)
            }
            val result = engine.speak(text, mode, null, uttId)
            if (result != TextToSpeech.SUCCESS) {
                utteranceTimeouts.remove(uttId)?.let { mainHandler.removeCallbacks(it) }
                utteranceCallbacks.remove(uttId)?.invoke()
            }
        } catch (e: Exception) {
            RafelLogger.logDiagnostic("TTS speak error: ${e.message}")
            onDone?.invoke()
        }
    }

    internal fun chooseLocaleForText(text: String): Locale {
        val hasDevanagari = text.any { it in '\u0900'..'\u097F' }
        return if (hasDevanagari) {
            Locale("hi", "IN")
        } else {
            Locale("en", "IN")
        }
    }

    fun stopSpeaking() {
        try {
            utteranceTimeouts.values.forEach { mainHandler.removeCallbacks(it) }
            utteranceTimeouts.clear()
            utteranceCallbacks.clear()
            tts?.stop()
        } catch (_: Exception) {}
    }

    fun listenOnceOffline(onResult: (String) -> Unit, onError: (String) -> Unit) {
        val hasAudio = ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasAudio) {
            onError("Microphone permission missing for offline voice command.")
            return
        }
        mainHandler.post {
            if (!SpeechRecognizer.isRecognitionAvailable(appContext)) {
                onError("Offline speech recognition engine is unavailable on this device.")
                return@post
            }
            try {
                speechRecognizer?.destroy()
                speechRecognizer = SpeechRecognizer.createSpeechRecognizer(appContext).apply {
                    setRecognitionListener(object : RecognitionListener {
                        override fun onReadyForSpeech(params: Bundle?) {}
                        override fun onBeginningOfSpeech() {}
                        override fun onRmsChanged(rmsdB: Float) {}
                        override fun onBufferReceived(buffer: ByteArray?) {}
                        override fun onEndOfSpeech() {}
                        override fun onPartialResults(partialResults: Bundle?) {}
                        override fun onEvent(eventType: Int, params: Bundle?) {}

                        override fun onError(error: Int) {
                            onError("Offline STT could not hear speech (code=$error).")
                        }

                        override fun onResults(results: Bundle?) {
                            val best = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                                ?.firstOrNull()
                                ?.trim()
                            if (!best.isNullOrBlank()) {
                                onResult(best)
                            } else {
                                onError("No speech recognized.")
                            }
                        }
                    })
                    val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                        putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-IN")
                        putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                    }
                    startListening(intent)
                }
            } catch (e: Exception) {
                onError("Offline voice input error: ${e.message}")
            }
        }
    }

    fun shutdown() {
        try {
            tts?.stop()
            tts?.shutdown()
        } catch (_: Exception) {}
        tts = null
        isTtsReady = false
        mainHandler.post {
            try {
                speechRecognizer?.destroy()
            } catch (_: Exception) {}
            speechRecognizer = null
        }
    }
}
