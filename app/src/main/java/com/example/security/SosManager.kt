package com.example.security

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.media.Ringtone
import android.media.RingtoneManager
import android.net.Uri
import android.telephony.SmsManager
import androidx.core.content.ContextCompat
import com.example.voice.RafelLogger
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
data class SosContact(
    val name: String,
    val phone: String
)

/**
 * Manages Emergency SOS trusted contacts, custom alert message, optional alarm tone,
 * and location-enriched SOS dispatch.
 */
object SosManager {
    private const val PREFS_NAME = "RafelSosPrefs"
    private const val KEY_CONTACTS_JSON = "sos_contacts_json"
    private const val KEY_SOS_MESSAGE = "sos_custom_message"
    private const val KEY_ALARM_TONE_ENABLED = "sos_alarm_tone_enabled"
    private const val DEFAULT_SOS_MESSAGE = "EMERGENCY! Mujhe madad chahiye, please mujhe turant call karo. — Sent via Rafel SOS"

    private val json = Json { ignoreUnknownKeys = true }

    @Volatile
    private var activeAlarmRingtone: Ringtone? = null

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun getTrustedContacts(context: Context): List<SosContact> {
        val raw = prefs(context).getString(KEY_CONTACTS_JSON, null) ?: return emptyList()
        return try {
            json.decodeFromString<List<SosContact>>(raw)
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun addTrustedContact(context: Context, name: String, phone: String): Boolean {
        val cleanName = name.trim()
        val cleanPhone = phone.trim()
        if (cleanName.isBlank() || cleanPhone.replace(Regex("[^0-9+]"), "").length < 3) return false
        val current = getTrustedContacts(context).toMutableList()
        if (current.size >= 5) return false
        if (current.any { it.phone == cleanPhone }) return true
        current.add(SosContact(cleanName, cleanPhone))
        saveTrustedContacts(context, current)
        return true
    }

    fun removeTrustedContact(context: Context, phone: String) {
        val filtered = getTrustedContacts(context).filterNot { it.phone == phone }
        saveTrustedContacts(context, filtered)
    }

    private fun saveTrustedContacts(context: Context, contacts: List<SosContact>) {
        prefs(context).edit().putString(KEY_CONTACTS_JSON, json.encodeToString(contacts)).apply()
        com.example.capability.SelfAwarenessEngine.refreshIfInitialized()
    }

    fun getSosMessage(context: Context): String {
        val saved = prefs(context).getString(KEY_SOS_MESSAGE, null)?.trim().orEmpty()
        return saved.ifBlank { DEFAULT_SOS_MESSAGE }
    }

    fun setSosMessage(context: Context, message: String) {
        prefs(context).edit().putString(KEY_SOS_MESSAGE, message.trim()).apply()
    }

    fun isAlarmToneEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_ALARM_TONE_ENABLED, false)

    fun setAlarmToneEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_ALARM_TONE_ENABLED, enabled).apply()
    }

    fun triggerSos(context: Context, customNote: String? = null): String {
        val appContext = context.applicationContext
        val contacts = getTrustedContacts(appContext)
        if (contacts.isEmpty()) {
            return "SOS_NOT_CONFIGURED: Koi bhi Emergency SOS contact set nahi hai. Settings > System & Security > Emergency SOS mein trusted contacts add karein."
        }

        val locationLink = buildBestLastLocationLink(appContext)
        val baseMsg = customNote?.takeIf { it.isNotBlank() } ?: getSosMessage(appContext)
        val fullAlert = buildString {
            append(baseMsg)
            if (!locationLink.isNullOrBlank()) {
                append("\nLocation: ")
                append(locationLink)
            }
        }

        if (isAlarmToneEnabled(appContext)) {
            startAlarmTone(appContext)
        }

        val hasSmsPermission = ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.SEND_SMS
        ) == PackageManager.PERMISSION_GRANTED

        if (hasSmsPermission) {
            var sentCount = 0
            val smsManager = appContext.getSystemService(SmsManager::class.java)
            contacts.forEach { contact ->
                try {
                    val parts = smsManager?.divideMessage(fullAlert)
                    if (parts != null && parts.size > 1) {
                        smsManager.sendMultipartTextMessage(contact.phone, null, parts, null, null)
                    } else {
                        smsManager?.sendTextMessage(contact.phone, null, fullAlert, null, null)
                    }
                    sentCount++
                } catch (e: Exception) {
                    RafelLogger.logError("Failed sending SOS SMS to ${contact.name}", e)
                }
            }
            if (sentCount > 0) {
                val names = contacts.joinToString(", ") { it.name }
                return "SUCCESS: Emergency SOS alert $sentCount trusted contact(s) ($names) ko bhej diya gaya hai."
            }
        }

        // Fallback: open prefilled SMS composer to primary trusted contact (zero extra permission needed)
        val primary = contacts.first()
        return try {
            val smsIntent = Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:${Uri.encode(primary.phone)}")).apply {
                putExtra("sms_body", fullAlert)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            appContext.startActivity(smsIntent)
            "SUCCESS: ${primary.name} ke liye Emergency SOS SMS ready kar diya hai—turant Send tap karein."
        } catch (e: Exception) {
            RafelLogger.logError("Failed launching SOS SMS intent", e)
            "ERROR: SOS composer open nahi ho saka: ${e.localizedMessage}"
        }
    }

    fun startAlarmTone(context: Context) {
        try {
            stopAlarmTone()
            val alarmUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
                ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
            val ringtone = RingtoneManager.getRingtone(context.applicationContext, alarmUri)
            ringtone?.play()
            activeAlarmRingtone = ringtone
        } catch (e: Exception) {
            RafelLogger.logError("SOS alarm tone failed", e)
        }
    }

    fun stopAlarmTone() {
        try {
            activeAlarmRingtone?.stop()
        } catch (_: Exception) {
        }
        activeAlarmRingtone = null
    }

    @SuppressLint("MissingPermission")
    private fun buildBestLastLocationLink(context: Context): String? {
        val hasFine = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        val hasCoarse = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasFine && !hasCoarse) return null

        return try {
            val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return null
            val providers = lm.getProviders(true)
            var best: Location? = null
            for (provider in providers) {
                val loc = lm.getLastKnownLocation(provider) ?: continue
                if (best == null || loc.accuracy < best.accuracy) {
                    best = loc
                }
            }
            best?.let { "https://maps.google.com/?q=${it.latitude},${it.longitude}" }
        } catch (_: Exception) {
            null
        }
    }
}
