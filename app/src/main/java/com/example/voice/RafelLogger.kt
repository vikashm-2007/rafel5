package com.example.voice

import android.util.Log
import com.example.BuildConfig

/**
 * Concise logger for Rafel.
 * Preserves active runtime diagnostics, voice state transitions, connection lifecycle,
 * and errors without empty no-op stubs or per-chunk hot-path log spam.
 */
object RafelLogger {
    private const val TAG_PREFIX = "Rafel_"

    private fun safeLogE(tag: String, msg: String, tr: Throwable? = null) {
        try {
            if (tr != null) {
                Log.e(tag, msg, tr)
            } else {
                Log.e(tag, msg)
            }
        } catch (_: Throwable) {
            System.err.println("ERROR [$tag] $msg")
            tr?.printStackTrace()
        }
    }

    private fun safeLogW(tag: String, msg: String) {
        try {
            Log.w(tag, msg)
        } catch (_: Throwable) {
            // silent in test
        }
    }

    private fun safeLogI(tag: String, msg: String) {
        try {
            Log.i(tag, msg)
        } catch (_: Throwable) {
            // silent in test
        }
    }

    fun logVoiceState(from: RafelVoiceState, to: RafelVoiceState) {
        safeLogI("${TAG_PREFIX}STATE", "${from.name} -> ${to.name}")
    }

    fun logAudioOneTime(message: String) {
        safeLogI("AUDIO", message)
    }

    fun logRafelError(category: String, details: String, tr: Throwable? = null) {
        safeLogE("RAFEL-ERROR", "$category: $details", tr)
    }

    fun logGeminiConnection(message: String) {
        safeLogI("${TAG_PREFIX}CONNECTION", sanitize(message))
    }

    fun logInterruption(message: String) {
        safeLogW("${TAG_PREFIX}INTERRUPT", message)
    }

    fun logDiagnostic(message: String) {
        if (BuildConfig.DEBUG) {
            safeLogI("RAFEL-DIAG", sanitize(message))
        }
    }

    fun logError(message: String, throwable: Throwable? = null) {
        safeLogE("${TAG_PREFIX}ERROR", message, throwable)
    }

    fun logLiveSessionConnected(sessionId: Long) {
        safeLogI("LIVE", "Live session connected: $sessionId")
    }

    fun logLiveSessionSetupComplete(sessionId: Long) {
        safeLogI("LIVE", "Live session setup complete: $sessionId")
    }

    fun logLiveSessionClosed(sessionId: Long, code: Int, reason: String) {
        safeLogI("LIVE", "Live session closed: code=$code, reason=$reason")
    }

    fun logLiveError(errorMessage: String) {
        safeLogE("LIVE-ERROR", errorMessage)
    }

    fun logLiveErrorDetailed(
        exceptionClass: String,
        exceptionMessage: String,
        responseCode: Int?,
        rawBody: String?,
        model: String,
        sanitizedEndpoint: String
    ) {
        safeLogE("LIVE-ERROR", "$exceptionClass: $exceptionMessage (code=$responseCode, model=$model)")
    }

    private fun sanitize(message: String): String {
        return message.replace(Regex("(?i)(key=)[A-Za-z0-9_-]{10,}"), "$1[REDACTED]")
            .replace(Regex("(?i)(Bearer\\s+)[A-Za-z0-9_.-]{10,}"), "$1[REDACTED]")
    }
}
