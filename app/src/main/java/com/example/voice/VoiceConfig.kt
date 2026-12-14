package com.example.voice

import android.content.Context
import android.media.AudioFormat

/**
 * Centralized configuration values for Rafel's voice, VAD, and audio streaming systems.
 * Engineered for natural human conversational prosody, ultra-low latency, and zero clipping.
 */
object VoiceConfig {
    const val PREFS_NAME = "RafelPrefs"
    const val KEY_GOOGLE_SEARCH_GROUNDING = "google_search_grounding_enabled"
    const val KEY_WAKE_WORD_ENABLED = "wake_word_enabled"
    const val KEY_DRIVING_MODE = "driving_mode_enabled"
    const val KEY_WHATSAPP_AUTO_SEND_ACCESSIBILITY = "whatsapp_auto_send_accessibility_enabled"

    // Microphone Input (Gemini Live expects 16kHz, 16-bit PCM, Mono)
    const val SAMPLE_RATE_IN = 16000
    const val CHANNEL_IN = AudioFormat.CHANNEL_IN_MONO
    const val AUDIO_FORMAT = AudioFormat.ENCODING_PCM_16BIT

    // 40ms chunk at 16kHz = 640 samples
    const val CHUNK_SIZE_SAMPLES = 640

    // Audio Output from Gemini Live (24kHz, 16-bit PCM, Mono)
    const val SAMPLE_RATE_OUT = 24000
    const val CHANNEL_OUT = AudioFormat.CHANNEL_OUT_MONO

    // Output startup buffer threshold in bytes:
    // With progressive streaming, we start playback immediately on the first valid chunk.
    // Kept minimal to eliminate unnecessary TTFA delay while preserving PCM 16-bit frame alignment.
    const val STARTUP_BUFFER_BYTES = 0

    // Max bounded queue size: 1024 chunks (~20-30 seconds of audio)
    // Prevents chunk drops during multi-sentence Gemini generation bursts while strictly bounding memory.
    const val MAX_AUDIO_QUEUE_SIZE = 1024

    // Continuous AudioTrack internal hardware buffer capacity (14400 bytes = 300ms)
    // Low latency onset while still absorbing network packet jitter without underrun.
    const val AUDIOTRACK_BUFFER_BYTES = 14400

    // Natural Conversational VAD Parameters
    // RMS threshold for speech detection (16-bit PCM amplitude scale ~ 0 to 32767)
    const val SPEECH_THRESHOLD = 450.0

    // Stricter RMS threshold during AI speech playback for intentional user barge-in detection
    const val BARGE_IN_THRESHOLD = 1750.0

    // Minimum consecutive speech chunks required to trigger speech onset (1 chunk = 40ms)
    // Instant user speech reaction without waiting for multiple chunk buffers.
    const val VAD_MIN_SPEECH_CHUNKS = 1

    // Minimum consecutive chunks required to trigger barge-in during AI speech (2 chunks = 80ms)
    const val VAD_MIN_BARGE_IN_CHUNKS = 2

    // Post-playback echo suppression window (220ms) to prevent loudspeaker reverb tail
    // from being misinterpreted as user speech while allowing snappy conversational turns
    const val POST_AI_SPEECH_ECHO_GUARD_MS = 220L

    // Natural End-of-Speech silence timeout (850-950ms):
    // Prevents brief mid-command pauses ("WhatsApp par Rahul ko ... hello bhejo") from cutting utterances short
    const val END_SILENCE_SHORT_UTTERANCE_MS = 950L
    const val END_SILENCE_NORMAL_MS = 850L

    // Pre-buffer duration to capture starting consonants (~160ms = 4 chunks of 40ms)
    const val PRE_BUFFER_CHUNKS = 4

    // Post-buffer duration to retain trailing speech and word endings (~80ms = 2 chunks of 40ms)
    const val POST_BUFFER_CHUNKS = 2

    // Maximum utterance safeguard (25 seconds)
    const val VAD_MAX_UTTERANCE_MS = 25000L

    // Gemini Live Model - Native Audio (Official v1beta BidiGenerateContent)
    const val GEMINI_LIVE_MODEL = "models/gemini-2.5-flash-native-audio-latest"
    // Sulafat: Gemini 2.5 Native Audio's warmest, sweetest, most emotionally expressive HD female voice
    const val GEMINI_VOICE_NAME = "Sulafat"

    fun isGoogleSearchGroundingEnabled(context: Context): Boolean {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_GOOGLE_SEARCH_GROUNDING, true)
    }

    fun setGoogleSearchGroundingEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_GOOGLE_SEARCH_GROUNDING, enabled)
            .apply()
    }

    fun isWakeWordEnabled(context: Context): Boolean {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_WAKE_WORD_ENABLED, false)
    }

    fun setWakeWordEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_WAKE_WORD_ENABLED, enabled)
            .apply()
    }

    fun isDrivingModeEnabled(context: Context): Boolean {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_DRIVING_MODE, false)
    }

    fun setDrivingModeEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_DRIVING_MODE, enabled)
            .apply()
    }

    // Extended Assistant, Voice, System & Personal Preferences
    const val KEY_USER_NAME = "user_display_name"
    const val KEY_PERSONA_STYLE = "persona_style"
    const val KEY_PREFERRED_LANGUAGE = "preferred_language"
    const val KEY_SELECTED_GEMINI_VOICE = "selected_gemini_voice"
    const val KEY_BARGE_IN_ENABLED = "barge_in_enabled"
    const val KEY_BARGE_IN_SENSITIVITY = "barge_in_sensitivity"
    const val KEY_BATTERY_SAVER_MODE = "battery_saver_mode"
    const val KEY_PREFERRED_MUSIC_APP = "preferred_music_app"
    const val KEY_PREFERRED_MUSIC_VIBE = "preferred_music_vibe"
    const val KEY_MAPS_INTEGRATION_ENABLED = "maps_integration_enabled"
    const val KEY_IN_APP_BROWSER_ENABLED = "in_app_browser_enabled"

    data class GeminiVoiceOption(
        val id: String,
        val label: String,
        val vibe: String,
        val sampleLine: String
    )

    val GEMINI_VOICES: List<GeminiVoiceOption> = listOf(
        GeminiVoiceOption("Sulafat", "Sulafat (Default)", "Warm, expressive Indian-friendly female voice", "Namaste! Main Rafel hoon, aapki awaaz sunne ke liye bilkul ready."),
        GeminiVoiceOption("Aoede", "Aoede", "Breezy, articulate, cheerful", "Hey! I'm Rafel — ready whenever you need a hand."),
        GeminiVoiceOption("Kore", "Kore", "Firm, clear, confident", "Hello! Rafel online and ready to execute your commands."),
        GeminiVoiceOption("Leda", "Leda", "Youthful, bright, conversational", "Hi yaar! Kya plan hai aaj ka?"),
        GeminiVoiceOption("Zephyr", "Zephyr", "Light, calm, smooth", "Take it easy, I've got your reminders and tasks handled."),
        GeminiVoiceOption("Puck", "Puck", "Upbeat, playful, energetic", "Let's go! Tell me what we're building today."),
        GeminiVoiceOption("Charon", "Charon", "Deep, informative, steady", "Good day. Your briefing and schedule are ready."),
        GeminiVoiceOption("Fenrir", "Fenrir", "Bold, excitable, dynamic", "All systems live! Say the word and we move.")
    )

    val PERSONA_STYLES = listOf("Friendly", "Professional", "Concise", "Study Tutor")
    val LANGUAGE_OPTIONS = listOf("Auto (Hinglish)", "Hindi", "English")
    val BARGE_IN_SENSITIVITIES = listOf("Low", "Balanced", "High")
    val MUSIC_APPS = listOf("Auto", "YouTube", "Spotify", "YouTube Music")

    fun getUserName(context: Context): String =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_USER_NAME, "")?.trim().orEmpty()

    fun setUserName(context: Context, name: String) {
        val clean = name.trim()
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putString(KEY_USER_NAME, clean).apply()
        if (clean.isNotBlank()) {
            com.example.memory.MemoryManager.getInstance(context).saveFact("user_name", clean, "identity")
        }
    }

    fun getPersonaStyle(context: Context): String =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_PERSONA_STYLE, "Friendly") ?: "Friendly"

    fun setPersonaStyle(context: Context, style: String) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putString(KEY_PERSONA_STYLE, style).apply()
    }

    fun getPreferredLanguage(context: Context): String =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_PREFERRED_LANGUAGE, "Auto (Hinglish)") ?: "Auto (Hinglish)"

    fun setPreferredLanguage(context: Context, lang: String) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putString(KEY_PREFERRED_LANGUAGE, lang).apply()
    }

    fun getSelectedGeminiVoice(context: Context): String =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_SELECTED_GEMINI_VOICE, GEMINI_VOICE_NAME) ?: GEMINI_VOICE_NAME

    fun setSelectedGeminiVoice(context: Context, voiceName: String) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putString(KEY_SELECTED_GEMINI_VOICE, voiceName).apply()
    }

    fun isBargeInEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_BARGE_IN_ENABLED, true)

    fun setBargeInEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_BARGE_IN_ENABLED, enabled).apply()
    }

    fun getBargeInSensitivity(context: Context): String =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_BARGE_IN_SENSITIVITY, "Balanced") ?: "Balanced"

    fun setBargeInSensitivity(context: Context, sensitivity: String) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putString(KEY_BARGE_IN_SENSITIVITY, sensitivity).apply()
    }

    fun isBatterySaverEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_BATTERY_SAVER_MODE, false)

    fun setBatterySaverEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_BATTERY_SAVER_MODE, enabled).apply()
        if (enabled) {
            setWakeWordEnabled(context, false)
        }
    }

    fun getPreferredMusicApp(context: Context): String =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_PREFERRED_MUSIC_APP, "Auto") ?: "Auto"

    fun setPreferredMusicApp(context: Context, app: String) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putString(KEY_PREFERRED_MUSIC_APP, app).apply()
    }

    fun getPreferredMusicVibe(context: Context): String =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_PREFERRED_MUSIC_VIBE, "Chill") ?: "Chill"

    fun setPreferredMusicVibe(context: Context, vibe: String) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putString(KEY_PREFERRED_MUSIC_VIBE, vibe).apply()
    }

    fun isMapsIntegrationEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_MAPS_INTEGRATION_ENABLED, true)

    fun setMapsIntegrationEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_MAPS_INTEGRATION_ENABLED, enabled).apply()
    }

    fun isInAppBrowserEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_IN_APP_BROWSER_ENABLED, true)

    fun setInAppBrowserEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_IN_APP_BROWSER_ENABLED, enabled).apply()
    }

    fun isWhatsAppAutoSendEnabled(context: Context): Boolean {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_WHATSAPP_AUTO_SEND_ACCESSIBILITY, false)
    }

    fun setWhatsAppAutoSendEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_WHATSAPP_AUTO_SEND_ACCESSIBILITY, enabled).apply()
    }
}
