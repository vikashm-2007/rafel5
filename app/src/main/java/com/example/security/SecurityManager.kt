package com.example.security

import android.content.Context
import android.util.Base64
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * Manages App Lock (salted SHA-256 PIN + BiometricPrompt) and Touch Guard settings.
 * Never stores plaintext PINs; compares digests using constant-time MessageDigest.isEqual.
 */
object SecurityManager {
    private const val PREFS_NAME = "RafelSecurityPrefs"
    private const val KEY_APP_LOCK_ENABLED = "app_lock_enabled"
    private const val KEY_BIOMETRIC_ENABLED = "biometric_enabled"
    private const val KEY_TOUCH_GUARD_ENABLED = "touch_guard_enabled"
    private const val KEY_PIN_SALT = "pin_salt_b64"
    private const val KEY_PIN_HASH = "pin_hash_b64"

    private val _isSessionUnlocked = MutableStateFlow(true)
    val isSessionUnlockedFlow: StateFlow<Boolean> = _isSessionUnlocked.asStateFlow()

    private val _isTouchGuardActive = MutableStateFlow(false)
    val isTouchGuardActiveFlow: StateFlow<Boolean> = _isTouchGuardActive.asStateFlow()

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun isAppLockEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_APP_LOCK_ENABLED, false) && hasPin(context)

    fun setAppLockEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_APP_LOCK_ENABLED, enabled && hasPin(context)).apply()
        if (!enabled) {
            _isSessionUnlocked.value = true
        }
    }

    fun isBiometricEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_BIOMETRIC_ENABLED, false)

    fun setBiometricEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_BIOMETRIC_ENABLED, enabled).apply()
    }

    fun isTouchGuardEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_TOUCH_GUARD_ENABLED, false)

    fun setTouchGuardEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_TOUCH_GUARD_ENABLED, enabled).apply()
        _isTouchGuardActive.value = enabled
    }

    fun refreshTouchGuardState(context: Context) {
        _isTouchGuardActive.value = isTouchGuardEnabled(context)
    }

    fun hasPin(context: Context): Boolean {
        val p = prefs(context)
        return !p.getString(KEY_PIN_HASH, null).isNullOrBlank() &&
            !p.getString(KEY_PIN_SALT, null).isNullOrBlank()
    }

    fun setPin(context: Context, rawPin: String): Boolean {
        val clean = rawPin.trim()
        if (clean.length < 4 || clean.length > 8 || !clean.all { it.isDigit() }) {
            return false
        }
        val salt = ByteArray(16)
        SecureRandom().nextBytes(salt)
        val hash = computeSaltedHash(clean, salt)
        prefs(context).edit()
            .putString(KEY_PIN_SALT, Base64.encodeToString(salt, Base64.NO_WRAP))
            .putString(KEY_PIN_HASH, Base64.encodeToString(hash, Base64.NO_WRAP))
            .putBoolean(KEY_APP_LOCK_ENABLED, true)
            .apply()
        _isSessionUnlocked.value = true
        return true
    }

    fun verifyPin(context: Context, rawPin: String): Boolean {
        val p = prefs(context)
        val saltB64 = p.getString(KEY_PIN_SALT, null) ?: return false
        val expectedHashB64 = p.getString(KEY_PIN_HASH, null) ?: return false
        return try {
            val salt = Base64.decode(saltB64, Base64.NO_WRAP)
            val expectedHash = Base64.decode(expectedHashB64, Base64.NO_WRAP)
            val actualHash = computeSaltedHash(rawPin.trim(), salt)
            MessageDigest.isEqual(expectedHash, actualHash)
        } catch (_: Exception) {
            false
        }
    }

    fun clearPin(context: Context) {
        prefs(context).edit()
            .remove(KEY_PIN_SALT)
            .remove(KEY_PIN_HASH)
            .putBoolean(KEY_APP_LOCK_ENABLED, false)
            .putBoolean(KEY_BIOMETRIC_ENABLED, false)
            .apply()
        _isSessionUnlocked.value = true
    }

    fun lockSession(context: Context) {
        if (isAppLockEnabled(context)) {
            _isSessionUnlocked.value = false
        }
    }

    fun unlockSession() {
        _isSessionUnlocked.value = true
    }

    fun needsUnlock(context: Context): Boolean {
        return isAppLockEnabled(context) && !_isSessionUnlocked.value
    }

    fun canUseBiometric(context: Context): Boolean {
        val manager = BiometricManager.from(context.applicationContext)
        val result = manager.canAuthenticate(
            BiometricManager.Authenticators.BIOMETRIC_STRONG or
                BiometricManager.Authenticators.BIOMETRIC_WEAK
        )
        return result == BiometricManager.BIOMETRIC_SUCCESS
    }

    fun promptBiometricUnlock(
        activity: FragmentActivity,
        title: String = "Unlock Rafel",
        subtitle: String = "Verify your identity to continue",
        onSuccess: () -> Unit,
        onError: (String) -> Unit
    ) {
        val executor = ContextCompat.getMainExecutor(activity)
        val prompt = BiometricPrompt(
            activity,
            executor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    super.onAuthenticationSucceeded(result)
                    unlockSession()
                    onSuccess()
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    super.onAuthenticationError(errorCode, errString)
                    onError(errString.toString())
                }
            }
        )
        val promptInfo = BiometricPrompt.PromptInfo.Builder()
            .setTitle(title)
            .setSubtitle(subtitle)
            .setNegativeButtonText("Use PIN")
            .build()
        prompt.authenticate(promptInfo)
    }

    private fun computeSaltedHash(pin: String, salt: ByteArray): ByteArray {
        val md = MessageDigest.getInstance("SHA-256")
        md.update(salt)
        md.update(pin.toByteArray(Charsets.UTF_8))
        var digest = md.digest()
        // Multiple rounds for basic brute-force hardening
        repeat(1000) {
            md.reset()
            md.update(salt)
            md.update(digest)
            digest = md.digest()
        }
        return digest
    }
}
