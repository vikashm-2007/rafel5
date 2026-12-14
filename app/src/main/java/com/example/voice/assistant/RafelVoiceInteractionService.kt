package com.example.voice.assistant

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.service.voice.VoiceInteractionService
import android.service.voice.VoiceInteractionSession
import android.service.voice.VoiceInteractionSessionService
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.RafelForegroundService
import com.example.voice.RafelLogger

/**
 * Android System Digital Assistant integration via VoiceInteractionService.
 * Enables launching Rafel from the system power-button / home-button long-press assist trigger.
 */
class RafelVoiceInteractionService : VoiceInteractionService() {
    override fun onReady() {
        super.onReady()
        RafelLogger.logDiagnostic("RafelVoiceInteractionService ready as system assistant.")
    }
}

class RafelVoiceInteractionSessionService : VoiceInteractionSessionService() {
    override fun onNewSession(args: Bundle?): VoiceInteractionSession {
        return RafelVoiceInteractionSession(this)
    }
}

class RafelVoiceInteractionSession(private val sessionContext: Context) : VoiceInteractionSession(sessionContext) {
    override fun onShow(args: Bundle?, showFlags: Int) {
        super.onShow(args, showFlags)
        RafelLogger.logDiagnostic("RafelVoiceInteractionSession shown (flags=$showFlags). Launching Rafel Assist.")
        try {
            val assistIntent = Intent(sessionContext, RafelAssistActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
            sessionContext.startActivity(assistIntent)
        } catch (e: Exception) {
            RafelLogger.logError("Failed to launch RafelAssistActivity from VoiceInteractionSession", e)
        }
        hide()
    }
}

/**
 * Lightweight trampoline Activity for ACTION_VOICE_COMMAND / System Assist invocations.
 * Starts RafelForegroundService (if mic permission granted) and opens MainActivity in active voice mode.
 */
class RafelAssistActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try {
            val prefs = getSharedPreferences("RafelPrefs", MODE_PRIVATE)
            val setupDone = prefs.getBoolean("setup_completed", false)
            val hasMic = ContextCompat.checkSelfPermission(
                this,
                android.Manifest.permission.RECORD_AUDIO
            ) == android.content.pm.PackageManager.PERMISSION_GRANTED

            if (setupDone && hasMic && !RafelForegroundService.isServiceRunning()) {
                val serviceIntent = Intent(this, RafelForegroundService::class.java)
                ContextCompat.startForegroundService(this, serviceIntent)
            } else if (RafelForegroundService.isServiceRunning()) {
                RafelForegroundService.activeService?.setMicMuted(false)
            }

            val mainIntent = Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                putExtra(EXTRA_LAUNCH_ASSIST_VOICE, true)
            }
            startActivity(mainIntent)
        } catch (e: Exception) {
            RafelLogger.logError("RafelAssistActivity error", e)
        } finally {
            finish()
        }
    }

    companion object {
        const val EXTRA_LAUNCH_ASSIST_VOICE = "extra_launch_assist_voice"
    }
}
