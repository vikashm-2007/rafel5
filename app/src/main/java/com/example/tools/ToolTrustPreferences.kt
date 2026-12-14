package com.example.tools

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Sensitive device actions for which the user may explicitly opt into
 * "Always Allow (Skip Confirmation)" — inspired by hands-free trust controls.
 *
 * Security invariants:
 * - Every action defaults to `false` (always ask confirmation before executing).
 * - Emergency SOS (`triggerSos`) is deliberately excluded and can NEVER be bypassed.
 */
enum class TrustableToolAction(
    val prefKey: String,
    val displayTitle: String,
    val subtitle: String,
    val shortLabel: String
) {
    PHONE_CALL(
        prefKey = "trust_auto_call",
        displayTitle = "Auto-Confirm Phone Calls",
        subtitle = "Resolved contact par bina confirmation popup ke seedhe call lagayein",
        shortLabel = "Phone Calls"
    ),
    SEND_SMS(
        prefKey = "trust_auto_sms",
        displayTitle = "Auto-Confirm Direct SMS",
        subtitle = "SEND_SMS permission hone par bina confirmation popup ke SMS bhejein",
        shortLabel = "Direct SMS"
    ),
    WHATSAPP_MESSAGE(
        prefKey = "trust_auto_whatsapp",
        displayTitle = "Auto-Confirm WhatsApp Messages",
        subtitle = "WhatsApp draft/message bina confirmation popup ke seedhe kholein",
        shortLabel = "WhatsApp"
    )
}

/**
 * Persistent SharedPreferences-backed trust store for sensitive RAFEL tools.
 */
object ToolTrustPreferences {

    private const val PREFS_NAME = "rafel_tool_trust_prefs"

    private val _trustState = MutableStateFlow(
        TrustableToolAction.entries.associateWith { false }
    )
    val trustStateFlow: StateFlow<Map<TrustableToolAction, Boolean>> = _trustState.asStateFlow()

    fun refresh(context: Context): Map<TrustableToolAction, Boolean> {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val snapshot = TrustableToolAction.entries.associateWith { action ->
            prefs.getBoolean(action.prefKey, false)
        }
        _trustState.value = snapshot
        return snapshot
    }

    fun isAutoAllowed(context: Context, action: TrustableToolAction): Boolean {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getBoolean(action.prefKey, false)
    }

    fun setAutoAllowed(context: Context, action: TrustableToolAction, allowed: Boolean) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putBoolean(action.prefKey, allowed).apply()
        refresh(context)
    }

    fun resetAll(context: Context) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().clear().apply()
        _trustState.value = TrustableToolAction.entries.associateWith { false }
    }
}
