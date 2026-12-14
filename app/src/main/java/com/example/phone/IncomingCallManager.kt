package com.example.phone

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.ContactsContract
import android.telecom.TelecomManager
import android.telephony.PhoneStateListener
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import com.example.voice.RafelLogger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class IncomingCallState(
    val isRinging: Boolean = false,
    val phoneNumber: String = "",
    val callerName: String? = null,
    val timestampMs: Long = 0L
) {
    val displayCaller: String
        get() = callerName?.takeIf { it.isNotBlank() }
            ?: phoneNumber.takeIf { it.isNotBlank() }
            ?: "Unknown caller"
}

/**
 * Monitors incoming phone calls via TelephonyCallback (API 31+) / PhoneStateListener (< API 31),
 * resolves caller name from Contacts, announces caller, and executes silence/decline + quick-reply actions.
 */
class IncomingCallManager private constructor(private val context: Context) {

    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val telephonyManager = appContext.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager

    private val _incomingCallState = MutableStateFlow(IncomingCallState())
    val incomingCallState: StateFlow<IncomingCallState> = _incomingCallState.asStateFlow()

    @Volatile
    var lastKnownCaller: IncomingCallState? = null
        private set

    @Volatile
    var onIncomingCallDetected: ((IncomingCallState) -> Unit)? = null

    private var isMonitoring = false
    private var lastAnnouncedKey: String = ""
    private var lastAnnouncedMs: Long = 0L

    private var modernCallback: Any? = null
    @Suppress("DEPRECATION")
    private var legacyListener: PhoneStateListener? = null

    fun hasPhoneStatePermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.READ_PHONE_STATE
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun startMonitoring() {
        if (isMonitoring || !hasPhoneStatePermission() || telephonyManager == null) return
        isMonitoring = true
        mainHandler.post {
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    registerModernCallback()
                } else {
                    registerLegacyListener()
                }
                RafelLogger.logDiagnostic("IncomingCallManager monitoring started")
            } catch (e: Exception) {
                isMonitoring = false
                RafelLogger.logDiagnostic("IncomingCallManager start failed: ${e.message}")
            }
        }
    }

    fun stopMonitoring() {
        if (!isMonitoring) return
        isMonitoring = false
        mainHandler.post {
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    (modernCallback as? TelephonyCallback)?.let {
                        telephonyManager?.unregisterTelephonyCallback(it)
                    }
                    modernCallback = null
                } else {
                    @Suppress("DEPRECATION")
                    legacyListener?.let {
                        telephonyManager?.listen(it, PhoneStateListener.LISTEN_NONE)
                    }
                    legacyListener = null
                }
            } catch (_: Exception) {}
        }
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private fun registerModernCallback() {
        val cb = object : TelephonyCallback(), TelephonyCallback.CallStateListener {
            override fun onCallStateChanged(state: Int) {
                onCallStateChangedInternal(state, null)
            }
        }
        modernCallback = cb
        telephonyManager?.registerTelephonyCallback(appContext.mainExecutor, cb)
    }

    @Suppress("DEPRECATION")
    private fun registerLegacyListener() {
        val listener = object : PhoneStateListener() {
            @Deprecated("Deprecated in Java")
            override fun onCallStateChanged(state: Int, phoneNumber: String?) {
                onCallStateChangedInternal(state, phoneNumber)
            }
        }
        legacyListener = listener
        telephonyManager?.listen(listener, PhoneStateListener.LISTEN_CALL_STATE)
    }

    internal fun onCallStateChangedInternal(state: Int, incomingNumber: String?) {
        val now = System.currentTimeMillis()
        when (state) {
            TelephonyManager.CALL_STATE_RINGING -> {
                val number = incomingNumber?.trim().orEmpty()
                val resolvedName = if (number.isNotBlank()) resolveCallerName(number) else null
                val callState = IncomingCallState(
                    isRinging = true,
                    phoneNumber = number,
                    callerName = resolvedName,
                    timestampMs = now
                )
                _incomingCallState.value = callState
                lastKnownCaller = callState

                val dedupeKey = "${resolvedName ?: ""}|$number"
                if (dedupeKey != lastAnnouncedKey || now - lastAnnouncedMs > 8000L) {
                    lastAnnouncedKey = dedupeKey
                    lastAnnouncedMs = now
                    onIncomingCallDetected?.invoke(callState)
                }
            }
            TelephonyManager.CALL_STATE_OFFHOOK,
            TelephonyManager.CALL_STATE_IDLE -> {
                val current = _incomingCallState.value
                if (current.isRinging) {
                    _incomingCallState.value = current.copy(isRinging = false)
                }
            }
        }
    }

    fun resolveCallerName(phoneNumber: String): String? {
        if (phoneNumber.isBlank()) return null
        val hasContacts = ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.READ_CONTACTS
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasContacts) return null

        return try {
            val lookupUri = Uri.withAppendedPath(
                ContactsContract.PhoneLookup.CONTENT_FILTER_URI,
                Uri.encode(phoneNumber)
            )
            appContext.contentResolver.query(
                lookupUri,
                arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    cursor.getString(0)?.takeIf { it.isNotBlank() }
                } else null
            }
        } catch (_: Exception) {
            null
        }
    }

    fun announceIncomingCall(): String {
        val active = _incomingCallState.value
        val candidate = when {
            active.isRinging -> active
            lastKnownCaller != null && (System.currentTimeMillis() - lastKnownCaller!!.timestampMs) < 120_000L -> lastKnownCaller
            else -> null
        }
        return if (candidate != null) {
            "${candidate.displayCaller} ka call aa raha hai."
        } else {
            "Abhi koi incoming call ring nahi ho raha hai."
        }
    }

    suspend fun handleIncomingCallAction(
        action: String,
        replyMessage: String? = null,
        channel: String? = null,
        phoneControlManager: PhoneControlManager? = null
    ): String {
        val normalized = action.trim().lowercase()
        val caller = _incomingCallState.value.takeIf { it.isRinging || it.phoneNumber.isNotBlank() }
            ?: lastKnownCaller

        val actionSummary = when {
            normalized in setOf("decline", "reject", "end", "cut", "hangup", "kaat", "band") -> {
                declineOrSilenceRingingCall()
            }
            normalized in setOf("silence", "mute", "silent", "chup", "band_ring") -> {
                silenceRinger()
            }
            normalized in setOf("reply", "quick_reply", "message", "msg") -> {
                "Call reply mode active."
            }
            else -> silenceRinger()
        }

        if (!replyMessage.isNullOrBlank()) {
            val target = caller?.callerName?.takeIf { it.isNotBlank() }
                ?: caller?.phoneNumber?.takeIf { it.isNotBlank() }
            if (target.isNullOrBlank()) {
                return "$actionSummary Quick reply ke liye caller number ya contact nahi mila."
            }
            val pcm = phoneControlManager ?: PhoneControlManager(appContext)
            val useSms = channel.equals("sms", ignoreCase = true)
            val replyResult = if (useSms) {
                pcm.requestSendSms(target, replyMessage)
            } else {
                pcm.openWhatsAppChat(target, replyMessage)
            }
            return "$actionSummary $replyResult"
        }

        return actionSummary
    }

    @Suppress("DEPRECATION")
    fun declineOrSilenceRingingCall(): String {
        val hasAnswerPerm = ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.ANSWER_PHONE_CALLS
        ) == PackageManager.PERMISSION_GRANTED

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && hasAnswerPerm) {
            try {
                val telecom = appContext.getSystemService(Context.TELECOM_SERVICE) as? TelecomManager
                val ended = telecom?.endCall() == true
                if (ended) {
                    _incomingCallState.value = _incomingCallState.value.copy(isRinging = false)
                    return "Incoming call decline kar diya gaya hai."
                }
            } catch (e: SecurityException) {
                RafelLogger.logDiagnostic("TelecomManager.endCall SecurityException: ${e.message}")
            } catch (e: Exception) {
                RafelLogger.logDiagnostic("TelecomManager.endCall failed: ${e.message}")
            }
        }
        val silenced = silenceRinger()
        return "$silenced (Call directly kaatne ke liye Answer Phone Calls permission chahiye.)"
    }

    fun silenceRinger(): String {
        return try {
            val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            if (audioManager != null) {
                audioManager.adjustStreamVolume(
                    AudioManager.STREAM_RING,
                    AudioManager.ADJUST_MUTE,
                    0
                )
            }
            "Incoming call ringer mute kar diya gaya hai."
        } catch (e: Exception) {
            "Ringer mute nahi ho paya: ${e.message}"
        }
    }

    companion object {
        @Volatile
        private var INSTANCE: IncomingCallManager? = null

        fun getInstance(context: Context): IncomingCallManager {
            return INSTANCE ?: synchronized(this) {
                val inst = IncomingCallManager(context.applicationContext)
                INSTANCE = inst
                inst
            }
        }
    }
}
