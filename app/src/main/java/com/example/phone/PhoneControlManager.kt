package com.example.phone

import android.Manifest
import android.app.ActivityOptions
import android.app.NotificationManager
import android.app.PendingIntent
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.location.Address
import android.location.Geocoder
import android.location.Location
import android.location.LocationManager
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.provider.AlarmClock
import android.provider.CallLog
import android.provider.CalendarContract
import android.provider.ContactsContract
import android.provider.MediaStore
import android.provider.Settings
import android.telephony.SmsManager
import android.telephony.TelephonyManager
import android.view.KeyEvent
import androidx.core.content.ContextCompat
import com.example.accessibility.RafelAccessibilityService
import com.example.memory.RafelMemoryDatabase
import com.example.notification.RafelNotificationListenerService
import com.example.screen.ScreenCaptureManager
import com.example.tools.AppLauncherTool
import com.example.tools.ClipboardHelper
import com.example.tools.ClipboardReadResult
import com.example.voice.RafelLogger
import com.example.voice.VoiceConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

data class PendingAction(
    val id: String,
    val type: ActionType,
    val title: String,
    val description: String,
    val onConfirm: suspend () -> String
) {
    enum class ActionType { CALL, SMS, WHATSAPP, DELETE, SETTINGS }
}

class PhoneControlManager(private val context: Context) {

    companion object {
        private val _pendingAction = MutableStateFlow<PendingAction?>(null)
        val pendingActionFlow: StateFlow<PendingAction?> = _pendingAction.asStateFlow()

        @Volatile
        var lastActiveContactName: String? = null

        private val FOLLOW_UP_PRONOUNS = setOf(
            "usi", "usi ko", "usiko", "usko", "usse", "unka", "unhe", "unse",
            "him", "her", "them", "that person", "same person", "same contact", "last",
            "उसी", "उसी को", "उसको", "उससे", "उन्हें", "उनको", "उनसे"
        )

        fun isFollowUpPronoun(query: String?): Boolean {
            val clean = query?.trim()?.lowercase(Locale.ROOT)?.replace(Regex("\\s+"), " ") ?: return false
            return clean in FOLLOW_UP_PRONOUNS
        }

        fun resolveFollowUpContact(rawQuery: String): String {
            val trimmed = rawQuery.trim()
            return if (isFollowUpPronoun(trimmed)) {
                lastActiveContactName ?: trimmed
            } else {
                trimmed
            }
        }

        fun updateLastActiveContact(contactName: String?) {
            val clean = contactName?.trim().orEmpty()
            if (clean.isNotBlank() && !isFollowUpPronoun(clean)) {
                lastActiveContactName = clean
            }
        }

        fun setPendingAction(action: PendingAction?) {
            _pendingAction.value = action
        }

        fun clearPendingAction() {
            _pendingAction.value = null
        }

        suspend fun confirmPendingAction(): String {
            val action = _pendingAction.value ?: return "No pending action to confirm."
            _pendingAction.value = null
            return action.onConfirm()
        }

        @Volatile
        var lastLaunchBalRestricted: Boolean = false

        /**
         * Background-safe Activity launcher supporting AccessibilityService (BAL-exempt),
         * active foreground Activity priority, API 34+ BAL options, and PendingIntent fallback.
         * Returns false immediately on ActivityNotFoundException so callers can run clean fallbacks.
         */
        fun startActivitySafe(context: Context, intent: Intent): Boolean {
            lastLaunchBalRestricted = false
            val launchIntent = Intent(intent).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
            }

            // 1. Prefer active RafelAccessibilityService (BAL-exempt even when backgrounded/overlay)
            val accService = RafelAccessibilityService.instance
            if (accService != null) {
                try {
                    accService.startActivity(launchIntent)
                    return true
                } catch (_: android.content.ActivityNotFoundException) {
                    return false
                } catch (_: Exception) {
                    // Fall through to foreground Activity / PendingIntent path
                }
            }

            // 2. Prefer an active resumed foreground Activity (exempt from Android 12–15 BAL blocks)
            val foregroundActivity = com.example.MainActivity.getForegroundActivity()
            if (foregroundActivity != null) {
                try {
                    foregroundActivity.startActivity(launchIntent)
                    return true
                } catch (_: android.content.ActivityNotFoundException) {
                    return false
                } catch (_: Exception) {
                    // Fall through to Service/Context + PendingIntent BAL-safe launch below
                }
            }

            // 3. If caller passed an Activity context directly, use it
            if (context is android.app.Activity && !context.isFinishing && !context.isDestroyed) {
                try {
                    context.startActivity(launchIntent)
                    return true
                } catch (_: android.content.ActivityNotFoundException) {
                    return false
                } catch (_: Exception) {
                    // Fall through to BAL-safe path
                }
            }

            // 4. Background / Foreground-Service launch path with API 34+ PendingIntent BAL opts + truthful BAL check
            return try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    val canDrawOverlays = runCatching { Settings.canDrawOverlays(context) }.getOrDefault(false)
                    val isBalRestricted = RafelAccessibilityService.instance == null && !canDrawOverlays
                    if (isBalRestricted) {
                        lastLaunchBalRestricted = true
                        val balMsg = "BAL_RESTRICTED: Enable Rafel Accessibility Service for background launches"
                        android.util.Log.w("RAFEL_BAL", balMsg)
                        android.util.Log.w("RAFEL-DIAGNOSTIC", balMsg)
                        com.example.voice.RafelLiveDiagnostics.lastToolStatus.value = balMsg
                    }
                    val opts = ActivityOptions.makeBasic().apply {
                        setPendingIntentBackgroundActivityStartMode(
                            ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED
                        )
                    }
                    try {
                        val pi = PendingIntent.getActivity(
                            context,
                            (System.currentTimeMillis() and 0x7FFFFFFF).toInt(),
                            launchIntent,
                            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                        )
                        pi.send(context, 0, null, null, null, null, opts.toBundle())
                        true
                    } catch (_: android.content.ActivityNotFoundException) {
                        false
                    } catch (_: Exception) {
                        try {
                            context.startActivity(launchIntent, opts.toBundle())
                            true
                        } catch (_: android.content.ActivityNotFoundException) {
                            false
                        } catch (_: Exception) {
                            false
                        }
                    }
                } else {
                    context.startActivity(launchIntent)
                    true
                }
            } catch (_: android.content.ActivityNotFoundException) {
                false
            } catch (_: Exception) {
                try {
                    val pi = PendingIntent.getActivity(
                        context,
                        (System.currentTimeMillis() and 0x7FFFFFFF).toInt(),
                        launchIntent,
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                    )
                    pi.send()
                    true
                } catch (_: Exception) {
                    false
                }
            }
        }

        private val COUNTRY_ISO_TO_CALLING_CODE = mapOf(
            "IN" to "91",
            "US" to "1",
            "CA" to "1",
            "GB" to "44",
            "AE" to "971",
            "AU" to "61",
            "SG" to "65",
            "SA" to "966",
            "DE" to "49",
            "FR" to "33",
            "PK" to "92",
            "BD" to "880",
            "NP" to "977",
            "LK" to "94",
            "MY" to "60",
            "ID" to "62",
            "PH" to "63",
            "JP" to "81"
        )

        fun resolveSimOrNetworkCallingCode(context: Context?): String? {
            if (context == null) return null
            val tm = runCatching {
                context.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
            }.getOrNull()
            val iso = listOfNotNull(
                runCatching { tm?.simCountryIso }.getOrNull(),
                runCatching { tm?.networkCountryIso }.getOrNull()
            ).map { it.trim().uppercase(Locale.ROOT) }
                .firstOrNull { it.length == 2 }
            return iso?.let { COUNTRY_ISO_TO_CALLING_CODE[it] }
        }

        /**
         * Normalizes a phone number into digits-only country-code-prefixed format for WhatsApp
         * `https://api.whatsapp.com/send?phone=...`.
         * - Strips spaces, dashes, parentheses, and non-digit symbols.
         * - Converts leading `00` to digits-only international number.
         * - Drops leading `0` on 11-digit local numbers (`0XXXXXXXXXX`).
         * - Prepends SIM/device country calling code (e.g. `91` for IN, falling back to `91` for
         *   10-digit Indian mobile numbers `[6-9]\d{9}`) when no country code is present.
         */
        fun normalizeWhatsAppPhoneNumber(
            rawPhone: String,
            context: Context? = null,
            countryCallingCodeOverride: String? = null
        ): String {
            val trimmed = rawPhone.trim()
            if (trimmed.isBlank()) return ""

            val compact = trimmed.replace(Regex("[\\s\\-().]"), "")
            val hasExplicitInternationalPrefix = compact.startsWith("+") || compact.startsWith("00")
            var digits = compact.replace(Regex("[^0-9]"), "")
            if (digits.isBlank()) return ""

            if (compact.startsWith("00") && digits.length > 2) {
                digits = digits.substring(2)
            }

            if (hasExplicitInternationalPrefix) {
                return digits
            }

            // 11-digit local trunk format: 0XXXXXXXXXX -> drop leading 0
            if (digits.length == 11 && digits.startsWith("0")) {
                digits = digits.substring(1)
            }

            // 10-digit local number without country code -> prepend country calling code
            if (digits.length == 10) {
                val overrideCode = countryCallingCodeOverride?.replace(Regex("[^0-9]"), "")?.takeIf { it.isNotBlank() }
                val simOrNetCode = resolveSimOrNetworkCallingCode(context)
                val localeIso = Locale.getDefault().country.uppercase(Locale.ROOT)
                val localeCode = COUNTRY_ISO_TO_CALLING_CODE[localeIso]
                val isIndianMobilePattern = digits.matches(Regex("^[6-9]\\d{9}$"))

                val callingCode = when {
                    overrideCode != null -> overrideCode
                    simOrNetCode != null -> simOrNetCode
                    localeIso == "IN" -> "91"
                    isIndianMobilePattern -> "91"
                    localeCode != null -> localeCode
                    else -> "91"
                }
                return "$callingCode$digits"
            }

            return digits
        }

        private val DEVANAGARI_VOWELS = mapOf(
            'अ' to "a", 'आ' to "aa", 'इ' to "i", 'ई' to "ee", 'उ' to "u", 'ऊ' to "oo",
            'ऋ' to "ri", 'ए' to "e", 'ऐ' to "ai", 'ओ' to "o", 'औ' to "au", 'ऑ' to "o", 'ऍ' to "e"
        )

        private val DEVANAGARI_MATRAS = mapOf(
            'ा' to "a", 'ि' to "i", 'ी' to "i", 'ु' to "u", 'ू' to "u",
            'ृ' to "ri", 'े' to "e", 'ै' to "ai", 'ो' to "o", 'ौ' to "au",
            'ॉ' to "o", 'ॅ' to "e"
        )

        private val DEVANAGARI_CONSONANTS = mapOf(
            'क' to "k", 'ख' to "kh", 'ग' to "g", 'घ' to "gh", 'ङ' to "ng",
            'च' to "ch", 'छ' to "chh", 'ज' to "j", 'झ' to "jh", 'ञ' to "ny",
            'ट' to "t", 'ठ' to "th", 'ड' to "d", 'ढ' to "dh", 'ण' to "n",
            'त' to "t", 'थ' to "th", 'द' to "d", 'ध' to "dh", 'न' to "n",
            'प' to "p", 'फ' to "ph", 'ब' to "b", 'भ' to "bh", 'म' to "m",
            'य' to "y", 'र' to "r", 'ल' to "l", 'ळ' to "l", 'व' to "v",
            'श' to "sh", 'ष' to "sh", 'स' to "s", 'ह' to "h",
            'क़' to "k", 'ख़' to "kh", 'ग़' to "g", 'ज़' to "z", 'ड़' to "d", 'ढ़' to "dh", 'फ़' to "f", 'य़' to "y"
        )

        /**
         * Transliterates Hindi Devanagari script into clean Latin characters with Hindi schwa deletion
         * so cross-script contact lookups ("राहुल" <-> "Rahul", "प्रिया" <-> "Priya") match accurately.
         */
        fun transliterateDevanagariToLatin(input: String): String {
            val normalized = java.text.Normalizer.normalize(input, java.text.Normalizer.Form.NFC)
            val sb = StringBuilder(normalized.length * 2)
            var i = 0
            while (i < normalized.length) {
                val ch = normalized[i]
                when {
                    ch in DEVANAGARI_VOWELS -> {
                        sb.append(DEVANAGARI_VOWELS[ch])
                    }
                    ch in DEVANAGARI_CONSONANTS -> {
                        var base = DEVANAGARI_CONSONANTS[ch]!!
                        // Handle nukta combining mark (़)
                        if (i + 1 < normalized.length && normalized[i + 1] == '़') {
                            base = when (ch) {
                                'ज' -> "z"
                                'फ' -> "f"
                                'क' -> "q"
                                'ड' -> "d"
                                'ढ' -> "dh"
                                else -> base
                            }
                            i++
                        }
                        sb.append(base)
                        val next = normalized.getOrNull(i + 1)
                        when {
                            next == '्' -> {
                                // Halant suppresses inherent vowel
                                i++
                            }
                            next != null && next in DEVANAGARI_MATRAS -> {
                                sb.append(DEVANAGARI_MATRAS[next])
                                i++
                            }
                            next != null && (next in DEVANAGARI_CONSONANTS || next == 'ं' || next == 'ँ' || next == 'ः') -> {
                                // Medial consonant keeps inherent schwa 'a'
                                sb.append('a')
                            }
                            // Word-final consonant drops inherent schwa
                        }
                    }
                    ch == 'ं' || ch == 'ँ' -> sb.append('n')
                    ch == 'ः' -> sb.append('h')
                    ch == '़' || ch == '्' -> { /* handled above */ }
                    else -> sb.append(ch)
                }
                i++
            }
            return sb.toString().lowercase(Locale.ROOT)
        }

        /**
         * Produces a phonetic Latin comparison key tolerant of Devanagari <-> Latin spelling
         * differences (e.g. "पूजा" == "Pooja" == "Puja", "राहुल" == "Rahul", "दीपक" == "Deepak").
         */
        fun phoneticContactKey(input: String): String {
            val latin = transliterateDevanagariToLatin(input)
                .lowercase(Locale.ROOT)
                .replace(Regex("[^a-z0-9\\s]"), " ")
                .replace(Regex("\\s+"), " ")
                .trim()
            if (latin.isBlank()) return ""
            return latin.split(" ").joinToString(" ") { word ->
                var w = word
                    .replace("aa", "a")
                    .replace("ee", "i")
                    .replace("ii", "i")
                    .replace("oo", "u")
                    .replace("uu", "u")
                    .replace("ph", "f")
                    .replace("bh", "b")
                    .replace("dh", "d")
                    .replace("gh", "g")
                    .replace("kh", "k")
                    .replace("th", "t")
                    .replace("sh", "s")
                    .replace("w", "v")
                    .replace("q", "k")
                    .replace("z", "j")
                w = w.replace(Regex("([a-z])\\1+"), "$1")
                if (w.length > 2 && w.endsWith("y")) {
                    w = w.dropLast(1) + "i"
                }
                w
            }
        }
    }

    var pendingAction: PendingAction?
        get() = _pendingAction.value
        private set(value) {
            _pendingAction.value = value
        }

    fun clearPendingAction() {
        Companion.clearPendingAction()
    }

    suspend fun confirmPendingAction(): String {
        return Companion.confirmPendingAction()
    }

    /**
     * Read-only contact lookup via Android ContactsContract. Never invents phone numbers.
     */
    suspend fun searchContactDetails(query: String): String = withContext(Dispatchers.IO) {
        val resolvedName = resolveFollowUpContact(query)
        if (resolvedName.isBlank() || isFollowUpPronoun(resolvedName)) {
            return@withContext "NOT_FOUND: Kaunse contact ka number ya detail search karna hai?"
        }
        val hasContactsPermission = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_CONTACTS
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasContactsPermission) {
            return@withContext "PERMISSION_DENIED: READ_CONTACTS permission is required to search contacts. Please grant Contacts permission in Settings."
        }
        val matches = findContacts(resolvedName)
        if (matches.isEmpty()) {
            return@withContext "NOT_FOUND: No saved contact found matching '$resolvedName'."
        }
        updateLastActiveContact(matches.first().first)
        val formatted = matches.take(5).mapIndexed { idx, pair ->
            "${idx + 1}. ${pair.first}: ${pair.second}"
        }.joinToString("\n")
        "CONTACT_MATCHES (${matches.size}):\n$formatted"
    }

    /**
     * Contact Search and Calling implementation:
     * - Checks READ_CONTACTS permission
     * - Searches Contacts Provider for matching names/numbers
     * - Asks user clarification if ambiguous (>1 matches)
     * - Defaults to Intent.ACTION_DIAL (prefilling dialer without auto-calling)
     * - Only initiates direct call (ACTION_CALL) if CALL_PHONE permission is granted AND direct calling is enabled in Settings
     */
    suspend fun requestCallContact(
        contactName: String,
        useDialer: Boolean = false,
        simSlot: Int? = null,
        confirmed: Boolean = false
    ): String = withContext(Dispatchers.IO) {
        val resolvedName = resolveFollowUpContact(contactName)
        if (isFollowUpPronoun(resolvedName)) {
            return@withContext "NOT_FOUND: Kaunse contact ko call karna hai? Pehle kisi ka naam batao."
        }
        android.util.Log.i("RAFEL_CALL_TRACE", "Stage 1 & 2: requestCallContact invoked for query length=${resolvedName.length}")
        val hasContactsPermission = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_CONTACTS
        ) == PackageManager.PERMISSION_GRANTED
        android.util.Log.i("RAFEL_CALL_TRACE", "Stage 4: READ_CONTACTS permission granted = $hasContactsPermission")

        val isRawNumber = resolvedName.replace(Regex("[^0-9+]"), "").length >= 3 &&
                resolvedName.matches(Regex("^[0-9+\\-*#\\s()]+$"))

        if (!hasContactsPermission && !isRawNumber) {
            android.util.Log.w("RAFEL_CALL_TRACE", "Stage 4 failed: READ_CONTACTS permission missing and query is not a raw number.")
            return@withContext "PERMISSION_DENIED: READ_CONTACTS permission is required to search contacts. Please grant Contacts permission in Settings."
        }

        val matches = if (isRawNumber) {
            listOf(Pair(resolvedName.trim(), resolvedName.replace(Regex("[^0-9+]"), "")))
        } else {
            findContacts(resolvedName)
        }

        android.util.Log.i("RAFEL_CALL_TRACE", "Stage 3: Contact lookup results count=${matches.size}, isRawNumber=$isRawNumber")

        if (matches.isEmpty()) {
            android.util.Log.w("RAFEL_CALL_TRACE", "Stage 3 failed: No contact found matching query.")
            return@withContext "NOT_FOUND: No contact found matching '$resolvedName'. Please check the name or spelling."
        }

        if (matches.size > 1 && !isRawNumber) {
            val summary = matches.take(3).joinToString("; ") { pair ->
                val cleanNum = pair.second.replace(Regex("[^0-9+]"), "")
                val masked = if (cleanNum.length > 4) "***${cleanNum.takeLast(4)}" else "***"
                "${pair.first} ($masked)"
            }
            android.util.Log.i("RAFEL_CALL_TRACE", "Stage 3 ambiguous: Found ${matches.size} matching contacts.")
            return@withContext "AMBIGUOUS: Found ${matches.size} matching contacts for '$resolvedName': $summary. Which one would you like to call?"
        }

        val target = matches.first()
        val displayName = target.first
        val phoneNumber = target.second
        updateLastActiveContact(displayName)

        val cleanNum = phoneNumber.replace(Regex("[^0-9+*#]"), "")
        val maskedNumber = if (cleanNum.length > 4) "***${cleanNum.takeLast(4)}" else "***"

        val hasCallPermission = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.CALL_PHONE
        ) == PackageManager.PERMISSION_GRANTED
        android.util.Log.i("RAFEL_CALL_TRACE", "Stage 4: CALL_PHONE permission granted = $hasCallPermission, useDialer=$useDialer, confirmed=$confirmed")

        // Always confirm before placing a phone call unless caller explicitly requested dialer-only,
        // already confirmed, or the user explicitly enabled Always Allow for Phone Calls.
        val effectiveConfirmed = confirmed || com.example.tools.ToolTrustPreferences.isAutoAllowed(
            context,
            com.example.tools.TrustableToolAction.PHONE_CALL
        )
        if (!useDialer && !effectiveConfirmed) {
            pendingAction = PendingAction(
                id = "call_${System.currentTimeMillis()}",
                type = PendingAction.ActionType.CALL,
                title = "Call: $displayName",
                description = "Kya $displayName ($maskedNumber) ko phone call lagayein?",
                onConfirm = { executeCall(phoneNumber, displayName, directCallRequested = true, simSlot = simSlot) }
            )
            return@withContext "NEEDS_CONFIRMATION: Kya $displayName ($maskedNumber) ko call lagayein? Confirm karein."
        }

        return@withContext executeCall(
            phoneNumber = phoneNumber,
            displayName = displayName,
            directCallRequested = !useDialer,
            simSlot = simSlot
        )
    }

    private fun executeCall(
        phoneNumber: String,
        displayName: String,
        directCallRequested: Boolean,
        simSlot: Int?
    ): String {
        val cleanNumber = phoneNumber.replace(Regex("[^0-9+*#]"), "")
        if (cleanNumber.length < 3) {
            return "ERROR: Invalid phone number for '$displayName'."
        }
        val maskedNumber = if (cleanNumber.length > 4) "***${cleanNumber.takeLast(4)}" else "***"
        if (com.example.BuildConfig.DEBUG) {
            android.util.Log.i("RAFEL_CALL_TRACE", "Stage 3 resolved: Contact '$displayName', number masked=$maskedNumber")
        }

        val hasCallPermission = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.CALL_PHONE
        ) == PackageManager.PERMISSION_GRANTED

        val shouldDirectCall = directCallRequested && hasCallPermission
        android.util.Log.i("RAFEL_CALL_TRACE", "Stage 5: shouldDirectCall=$shouldDirectCall")

        val uri = try {
            Uri.parse("tel:$cleanNumber")
        } catch (e: Exception) {
            android.util.Log.e("RAFEL_CALL_TRACE", "Stage 5 error: Malformed tel URI: ${e.message}")
            return "ERROR: Malformed phone number URI."
        }

        val intent = if (shouldDirectCall) {
            Intent(Intent.ACTION_CALL, uri).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                if (simSlot != null) {
                    val slotIndex = simSlot - 1
                    putExtra("com.android.phone.force.slot", true)
                    putExtra("com.android.phone.extra.slot", slotIndex)
                    putExtra("simSlot", slotIndex)
                }
            }
        } else {
            Intent(Intent.ACTION_DIAL, uri).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }

        val pm = context.packageManager
        val isRobolectric = Build.FINGERPRINT.equals("robolectric", ignoreCase = true)
        val resolved = intent.resolveActivity(pm) != null
        android.util.Log.i("RAFEL_CALL_TRACE", "Stage 5 & 6: Intent action=${intent.action}, resolvedActivity=$resolved")
        if (!isRobolectric && !resolved) {
            return "ERROR: No dialer activity found on device to handle phone call."
        }

        return try {
            val launched = startActivitySafe(context, intent)
            if (!launched) {
                android.util.Log.e("RAFEL_CALL_TRACE", "Stage 6 error: No dialer activity or BAL launch failed for action=${intent.action}")
                return "ERROR: No dialer activity found on device to handle phone call."
            }
            android.util.Log.i("RAFEL_CALL_TRACE", "Stage 6 success: startActivitySafe completed for action=${intent.action}")
            if (shouldDirectCall) {
                "CALL_INITIATED: Direct call placed to $displayName ($maskedNumber)."
            } else if (directCallRequested && !hasCallPermission) {
                "PARTIAL_SUCCESS: DIALER_OPENED (CALL_PHONE permission missing fallback) for $displayName ($maskedNumber). Tap call button to dial."
            } else {
                "DIALER_OPENED: Opened phone dialer for $displayName ($maskedNumber). Tap call button to dial."
            }
        } catch (e: android.content.ActivityNotFoundException) {
            android.util.Log.e("RAFEL_CALL_TRACE", "Stage 6 error: ActivityNotFoundException: ${e.message}", e)
            "ERROR: No dialer activity found on device to handle phone call."
        } catch (e: Exception) {
            android.util.Log.e("RAFEL_CALL_TRACE", "Stage 6 error: Exception placing call: ${e.message}", e)
            "ERROR: Unable to place call: ${e.message}"
        }
    }

    /**
     * SMS Tool implementation:
     * - Resolves recipient contact
     * - Uses Intent.ACTION_SENDTO with smsto: for user safety
     * - Only dispatches direct SMS if SEND_SMS permission is granted AND explicit user confirmation is given
     */
    suspend fun requestSendSms(
        contactName: String,
        message: String,
        confirmed: Boolean = false
    ): String = withContext(Dispatchers.IO) {
        val resolvedName = resolveFollowUpContact(contactName)
        if (isFollowUpPronoun(resolvedName)) {
            return@withContext "NOT_FOUND: Kaunse contact ko SMS bhejna hai? Pehle kisi ka naam batao."
        }
        val hasContactsPermission = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_CONTACTS
        ) == PackageManager.PERMISSION_GRANTED

        val isRawNumber = resolvedName.replace(Regex("[^0-9+]"), "").length >= 3 &&
                resolvedName.matches(Regex("^[0-9+\\-*#\\s()]+$"))

        if (!hasContactsPermission && !isRawNumber) {
            return@withContext "PERMISSION_DENIED: READ_CONTACTS permission is required to find '$resolvedName'. Please grant Contacts permission in Settings."
        }

        val matches = if (isRawNumber) {
            listOf(Pair(resolvedName.trim(), resolvedName.replace(Regex("[^0-9+]"), "")))
        } else {
            findContacts(resolvedName)
        }

        if (matches.isEmpty()) {
            return@withContext "NOT_FOUND: Could not find a contact matching '$resolvedName' to send SMS."
        }

        if (matches.size > 1 && !isRawNumber) {
            val summary = matches.take(3).joinToString("; ") { "${it.first} (${it.second})" }
            return@withContext "AMBIGUOUS: Found ${matches.size} contacts for '$resolvedName': $summary. Which one should I message?"
        }

        val target = matches.first()
        val displayName = target.first
        val phoneNumber = target.second
        updateLastActiveContact(displayName)

        val hasSmsPermission = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.SEND_SMS
        ) == PackageManager.PERMISSION_GRANTED

        val effectiveSmsConfirmed = confirmed || com.example.tools.ToolTrustPreferences.isAutoAllowed(
            context,
            com.example.tools.TrustableToolAction.SEND_SMS
        )
        if (hasSmsPermission && !effectiveSmsConfirmed) {
            pendingAction = PendingAction(
                id = "sms_${System.currentTimeMillis()}",
                type = PendingAction.ActionType.SMS,
                title = "Send SMS to $displayName",
                description = "Send message: \"$message\" to $displayName ($phoneNumber)?",
                onConfirm = { executeSendSms(phoneNumber, displayName, message) }
            )
            return@withContext "Sending SMS to $displayName: \"$message\". Please confirm to send."
        }

        return@withContext executeSendSms(phoneNumber, displayName, message)
    }

    private fun executeSendSms(phoneNumber: String, targetName: String, message: String): String {
        val cleanNumber = phoneNumber.replace(Regex("[^0-9+*#]"), "")
        val hasSmsPermission = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.SEND_SMS
        ) == PackageManager.PERMISSION_GRANTED

        if (hasSmsPermission) {
            return try {
                val smsManager: SmsManager = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    context.getSystemService(SmsManager::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    SmsManager.getDefault()
                }
                smsManager.sendTextMessage(cleanNumber, null, message, null, null)
                "SUCCESS: SMS sent successfully to $targetName."
            } catch (e: Exception) {
                openSmsComposer(cleanNumber, message)
                "DIALER_FALLBACK: Direct SMS sending encountered an error (${e.message}). Opened message composer with draft for $targetName instead."
            }
        } else {
            openSmsComposer(cleanNumber, message)
            return "READY_TO_SEND: Direct SEND_SMS permission nahi hai, isliye $targetName ke liye SMS draft composer khol diya hai: \"$message\". Bhejne ke liye Send dabaiye."
        }
    }

    private fun openSmsComposer(number: String, message: String) {
        val intent = Intent(Intent.ACTION_SENDTO).apply {
            data = Uri.parse("smsto:$number")
            putExtra("sms_body", message)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        startActivitySafe(context, intent)
    }

    /**
     * WhatsApp Tool implementation:
     * - Checks if WhatsApp or WhatsApp Business is installed
     * - Resolves contact recipient (with Devanagari <-> Latin cross-script matching & WhatsApp profile fallback)
     * - Normalizes phone number with country code for `https://api.whatsapp.com/send?phone=...&text=...`
     * - Uses background-safe launcher (`startActivitySafe`)
     * - If Accessibility Service is active AND opt-in auto-send is enabled (or `sendNow = true`),
     *   verifies draft in `:id/entry`, clicks `:id/send`, and verifies box cleared before claiming sent
     * - Falls back to Accessibility in-app WhatsApp search if contact number isn't found or READ_CONTACTS is off
     * - Always reports truthful status (sent vs draft opened)
     */
    suspend fun openWhatsAppChat(
        contactName: String,
        message: String,
        sendNow: Boolean = false,
        confirmed: Boolean = false
    ): String = withContext(Dispatchers.IO) {
        val resolvedName = resolveFollowUpContact(contactName)
        if (isFollowUpPronoun(resolvedName)) {
            return@withContext "NOT_FOUND: Kaunse contact ko WhatsApp message karna hai? Pehle kisi ka naam batao."
        }
        val pm = context.packageManager
        val isStandardInstalled = try {
            pm.getPackageInfo("com.whatsapp", 0)
            true
        } catch (_: Exception) { false }

        val isBusinessInstalled = try {
            pm.getPackageInfo("com.whatsapp.w4b", 0)
            true
        } catch (_: Exception) { false }

        if (!isStandardInstalled && !isBusinessInstalled) {
            return@withContext "NOT_INSTALLED: WhatsApp is not installed on this device. Please install WhatsApp from the Google Play Store."
        }

        val targetPackage = if (isStandardInstalled) "com.whatsapp" else "com.whatsapp.w4b"
        val isAccessibilityActive = RafelAccessibilityService.instance != null
        val shouldAutoSend = isAccessibilityActive && (VoiceConfig.isWhatsAppAutoSendEnabled(context) || sendNow)

        val isRawNumber = resolvedName.replace(Regex("[^0-9+]"), "").length >= 3 &&
                resolvedName.matches(Regex("^[0-9+\\-*#\\s()]+$"))

        val hasContactsPermission = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_CONTACTS
        ) == PackageManager.PERMISSION_GRANTED

        val effectiveWaConfirmed = confirmed || com.example.tools.ToolTrustPreferences.isAutoAllowed(
            context,
            com.example.tools.TrustableToolAction.WHATSAPP_MESSAGE
        )
        if (!isRawNumber && !hasContactsPermission) {
            if (isAccessibilityActive) {
                if (message.isNotBlank() && !effectiveWaConfirmed) {
                    pendingAction = PendingAction(
                        id = "wa_${System.currentTimeMillis()}",
                        type = PendingAction.ActionType.WHATSAPP,
                        title = "WhatsApp: $resolvedName",
                        description = "Kya $resolvedName ko WhatsApp par \"$message\" bhejein?",
                        onConfirm = {
                            runWhatsAppInAppSearchFallback(
                                targetPackage = targetPackage,
                                contactName = resolvedName,
                                message = message,
                                autoSend = shouldAutoSend
                            )
                        }
                    )
                    return@withContext "NEEDS_CONFIRMATION: $resolvedName ko WhatsApp par \"$message\" bhejne ke liye confirm karein."
                }
                return@withContext runWhatsAppInAppSearchFallback(
                    targetPackage = targetPackage,
                    contactName = resolvedName,
                    message = message,
                    autoSend = shouldAutoSend
                )
            }
            return@withContext "PERMISSION_DENIED: READ_CONTACTS permission is required to find '$resolvedName'. Please grant Contacts permission in Settings."
        }

        val matches = if (isRawNumber) {
            listOf(Pair(resolvedName.trim(), resolvedName.trim()))
        } else {
            findContacts(resolvedName)
        }

        if (matches.isEmpty()) {
            if (isAccessibilityActive) {
                if (message.isNotBlank() && !effectiveWaConfirmed) {
                    pendingAction = PendingAction(
                        id = "wa_${System.currentTimeMillis()}",
                        type = PendingAction.ActionType.WHATSAPP,
                        title = "WhatsApp: $resolvedName",
                        description = "Kya $resolvedName ko WhatsApp par \"$message\" bhejein?",
                        onConfirm = {
                            runWhatsAppInAppSearchFallback(
                                targetPackage = targetPackage,
                                contactName = resolvedName,
                                message = message,
                                autoSend = shouldAutoSend
                            )
                        }
                    )
                    return@withContext "NEEDS_CONFIRMATION: $resolvedName ko WhatsApp par \"$message\" bhejne ke liye confirm karein."
                }
                return@withContext runWhatsAppInAppSearchFallback(
                    targetPackage = targetPackage,
                    contactName = resolvedName,
                    message = message,
                    autoSend = shouldAutoSend
                )
            }
            return@withContext "NOT_FOUND: Could not find a contact matching '$resolvedName' to open WhatsApp."
        }

        if (matches.size > 1 && !isRawNumber) {
            val summary = matches.take(3).joinToString("; ") { pair ->
                val cleanNum = pair.second.replace(Regex("[^0-9+]"), "")
                val masked = if (cleanNum.length > 4) "***${cleanNum.takeLast(4)}" else "***"
                "${pair.first} ($masked)"
            }
            return@withContext "AMBIGUOUS: Multiple contacts found for '$resolvedName': $summary. Please specify which contact you want to message."
        }

        val target = matches.first()
        val displayName = target.first
        val phoneNumber = target.second
        updateLastActiveContact(displayName)
        val normalizedPhone = normalizeWhatsAppPhoneNumber(phoneNumber, context)
        if (normalizedPhone.isBlank()) {
            return@withContext "NOT_FOUND: '$displayName' ka valid phone number nahi mila."
        }

        val maskedPhone = if (normalizedPhone.length > 4) "***${normalizedPhone.takeLast(4)}" else "***"
        if (message.isNotBlank() && !effectiveWaConfirmed) {
            pendingAction = PendingAction(
                id = "wa_${System.currentTimeMillis()}",
                type = PendingAction.ActionType.WHATSAPP,
                title = "WhatsApp: $displayName",
                description = "Kya $displayName ($maskedPhone) ko WhatsApp par \"$message\" bhejein?",
                onConfirm = {
                    executeWhatsAppLaunch(
                        targetPackage = targetPackage,
                        displayName = displayName,
                        normalizedPhone = normalizedPhone,
                        message = message,
                        shouldAutoSend = shouldAutoSend
                    )
                }
            )
            return@withContext "NEEDS_CONFIRMATION: $displayName ($maskedPhone) ko WhatsApp par \"$message\" bhejne ke liye confirm karein."
        }

        return@withContext executeWhatsAppLaunch(
            targetPackage = targetPackage,
            displayName = displayName,
            normalizedPhone = normalizedPhone,
            message = message,
            shouldAutoSend = shouldAutoSend
        )
    }

    private suspend fun executeWhatsAppLaunch(
        targetPackage: String,
        displayName: String,
        normalizedPhone: String,
        message: String,
        shouldAutoSend: Boolean
    ): String {
        val uri = Uri.parse("https://api.whatsapp.com/send?phone=$normalizedPhone&text=" + Uri.encode(message))
        val directIntent = Intent(Intent.ACTION_VIEW, uri).apply {
            setPackage(targetPackage)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

        val launched = startActivitySafe(context, directIntent) || run {
            val fallbackIntent = Intent(Intent.ACTION_VIEW, uri).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivitySafe(context, fallbackIntent)
        }

        if (!launched) {
            return "ERROR: WhatsApp could not be opened."
        }

        if (message.isBlank()) {
            return "OPENED: WhatsApp chat opened for $displayName."
        }

        if (shouldAutoSend) {
            val autoResult = RafelAccessibilityService.autoSendWhatsAppDraft(
                targetPackage = targetPackage,
                expectedDraft = message,
                timeoutMs = 4500L
            )
            if (autoResult.status == RafelAccessibilityService.WhatsAppAutoSendStatus.SENT_VERIFIED) {
                return "SENT: Message sent on WhatsApp to $displayName."
            }
        }

        return "READY_TO_SEND: WhatsApp chat opened for $displayName with message draft—tap Send to deliver."
    }

    private suspend fun runWhatsAppInAppSearchFallback(
        targetPackage: String,
        contactName: String,
        message: String,
        autoSend: Boolean
    ): String {
        val launchIntent = context.packageManager.getLaunchIntentForPackage(targetPackage)
            ?: return "ERROR: Could not launch WhatsApp for in-app search."
        if (!startActivitySafe(context, launchIntent)) {
            return "ERROR: WhatsApp could not be launched."
        }
        val result = RafelAccessibilityService.sendOrDraftViaWhatsAppSearch(
            targetPackage = targetPackage,
            contactName = contactName,
            message = message,
            autoSend = autoSend
        )
        return when (result.status) {
            RafelAccessibilityService.WhatsAppAutoSendStatus.SENT_VERIFIED -> {
                updateLastActiveContact(contactName)
                "SENT: Message sent on WhatsApp to $contactName."
            }
            RafelAccessibilityService.WhatsAppAutoSendStatus.DRAFT_OPEN_NOT_SENT -> {
                updateLastActiveContact(contactName)
                if (message.isBlank()) {
                    "OPENED: WhatsApp chat opened for $contactName."
                } else {
                    "READY_TO_SEND: WhatsApp chat opened for $contactName with message draft—tap Send to deliver."
                }
            }
            RafelAccessibilityService.WhatsAppAutoSendStatus.CHAT_NOT_FOUND ->
                "NOT_FOUND: Could not find '$contactName' in Contacts or WhatsApp search."
            RafelAccessibilityService.WhatsAppAutoSendStatus.ACCESSIBILITY_OFF ->
                "NOT_FOUND: Could not find '$contactName' in Contacts."
        }
    }

    /**
     * Screen Understanding / Screen Analysis tool implementation:
     * - Checks if ScreenCaptureManager is actively sharing
     * - Captures current visible frame and returns status for Gemini analysis
     */
    fun describeScreenContent(): String {
        android.util.Log.i("RAFEL_SCREEN_TRACE", "Stage 1: Screen-capture permission and projection active state check.")
        val screenManager = ScreenCaptureManager.getInstance(context)
        val isSharing = screenManager.isSharingFlow.value
        android.util.Log.i("RAFEL_SCREEN_TRACE", "Stage 1 result: isSharing=$isSharing")
        if (!isSharing) {
            android.util.Log.w("RAFEL_SCREEN_TRACE", "Stage 1 failed: Screen sharing is currently OFF.")
            return "SCREEN_SHARE_INACTIVE: Screen sharing is currently OFF. Please grant consent to enable live screen understanding."
        }

        android.util.Log.i("RAFEL_SCREEN_TRACE", "Stage 2: Capturing fresh frame...")
        val frameBase64 = screenManager.captureCurrentFrame()
        if (frameBase64.isNullOrBlank()) {
            android.util.Log.e("RAFEL_SCREEN_TRACE", "Stage 2 failed: Captured frame is null or blank.")
            return "ERROR: Could not capture screen frame from active projection."
        }
        android.util.Log.i("RAFEL_SCREEN_TRACE", "Stage 2 success: Base64 length = ${frameBase64.length} chars.")

        android.util.Log.i("RAFEL_SCREEN_TRACE", "Stage 3: Base64 decoding/encoding validation...")
        val decodedBytes = try {
            android.util.Base64.decode(frameBase64, android.util.Base64.NO_WRAP)
        } catch (e: Exception) {
            android.util.Log.e("RAFEL_SCREEN_TRACE", "Stage 3 failed: Base64 decode error: ${e.message}")
            null
        }
        if (decodedBytes == null || decodedBytes.isEmpty()) {
            android.util.Log.e("RAFEL_SCREEN_TRACE", "Stage 3 failed: Decoded JPEG bytes empty or invalid.")
            return "ERROR: Screen frame decoding failed."
        }
        android.util.Log.i("RAFEL_SCREEN_TRACE", "Stage 3 success: JPEG byte count = ${decodedBytes.size} bytes.")

        android.util.Log.i("RAFEL_SCREEN_TRACE", "Stage 4: Checking active Gemini Live session and setup-complete state...")
        val service = com.example.RafelForegroundService.activeService
        val liveSession = service?.liveSessionManager
        val isConnected = liveSession?.isConnected() == true
        android.util.Log.i("RAFEL_SCREEN_TRACE", "Stage 4 state: serviceExists=${service != null}, sessionExists=${liveSession != null}, connected=$isConnected")

        if (liveSession == null || !isConnected) {
            android.util.Log.e("RAFEL_SCREEN_TRACE", "Stage 4 failed: Gemini Live session not connected or setup incomplete.")
            return "ERROR: Gemini Live session is not connected or setup is incomplete. Please ensure Rafel is connected."
        }

        android.util.Log.i("RAFEL_SCREEN_TRACE", "Stage 5: Preparing exact image-input message type (realtimeInput.mediaChunks mimeType=image/jpeg)...")
        android.util.Log.i("RAFEL_SCREEN_TRACE", "Stage 5 ready: Sending image payload of size ${frameBase64.length} chars over WebSocket.")

        android.util.Log.i("RAFEL_SCREEN_TRACE", "Stage 6: Initiating WebSocket image frame send...")
        try {
            liveSession.sendImageFrame(frameBase64)
            android.util.Log.i("RAFEL_SCREEN_TRACE", "Stage 6 success: WebSocket image frame sent.")
        } catch (e: Exception) {
            android.util.Log.e("RAFEL_SCREEN_TRACE", "Stage 6 failed: WebSocket send threw exception: ${e.message}", e)
            return "ERROR: Failed to transmit screen frame to Gemini: ${e.message}"
        }

        android.util.Log.i("RAFEL_SCREEN_TRACE", "Stage 7: Returning clean toolResponse so Gemini describes the sent frame.")
        return "SUCCESS: Screen frame captured and sent (${decodedBytes.size} bytes). Describe what is visible on the user's screen now."
    }

    fun findContacts(namePattern: String): List<Pair<String, String>> {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            return emptyList()
        }

        val cleanPattern = java.text.Normalizer.normalize(namePattern, java.text.Normalizer.Form.NFC)
            .lowercase(Locale.ROOT)
            .replace(Regex("[^\\p{L}\\p{M}\\p{N}\\s]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        val searchWords = cleanPattern.split(" ").filter { it.isNotEmpty() }
        val phoneticPattern = phoneticContactKey(namePattern)
        val phoneticWords = phoneticPattern.split(" ").filter { it.isNotEmpty() }

        fun phoneDedupKey(rawPhone: String): String {
            val digits = rawPhone.replace(Regex("[^0-9]"), "")
            return when {
                digits.length >= 10 -> digits.takeLast(10)
                digits.isNotEmpty() -> digits.trimStart('0').ifEmpty { digits }
                else -> rawPhone.trim()
            }
        }

        fun rankCandidates(candidates: List<Pair<String, String>>): List<Pair<String, String>> {
            val exactMatches = mutableListOf<Pair<String, String>>()
            val startsWithMatches = mutableListOf<Pair<String, String>>()
            val containsMatches = mutableListOf<Pair<String, String>>()
            val crossScriptExact = mutableListOf<Pair<String, String>>()
            val crossScriptPartial = mutableListOf<Pair<String, String>>()

            for ((contactName, contactNum) in candidates) {
                val cleanContact = java.text.Normalizer.normalize(contactName, java.text.Normalizer.Form.NFC)
                    .lowercase(Locale.ROOT)
                    .replace(Regex("[^\\p{L}\\p{M}\\p{N}\\s]"), " ")
                    .replace(Regex("\\s+"), " ")
                    .trim()
                if (cleanContact.isEmpty()) continue

                when {
                    cleanContact == cleanPattern -> exactMatches.add(Pair(contactName, contactNum))
                    cleanPattern.isNotEmpty() && cleanContact.startsWith(cleanPattern) ->
                        startsWithMatches.add(Pair(contactName, contactNum))
                    searchWords.isNotEmpty() && searchWords.all { cleanContact.contains(it) } ->
                        containsMatches.add(Pair(contactName, contactNum))
                    phoneticPattern.isNotEmpty() -> {
                        val contactPhonetic = phoneticContactKey(contactName)
                        when {
                            contactPhonetic == phoneticPattern ->
                                crossScriptExact.add(Pair(contactName, contactNum))
                            contactPhonetic.startsWith(phoneticPattern) ||
                                (phoneticWords.isNotEmpty() && phoneticWords.all { contactPhonetic.contains(it) }) ->
                                crossScriptPartial.add(Pair(contactName, contactNum))
                        }
                    }
                }
            }

            if (exactMatches.isNotEmpty()) return exactMatches.distinctBy { phoneDedupKey(it.second) }
            if (crossScriptExact.isNotEmpty()) return crossScriptExact.distinctBy { phoneDedupKey(it.second) }
            if (startsWithMatches.isNotEmpty()) return startsWithMatches.distinctBy { phoneDedupKey(it.second) }
            if (containsMatches.isNotEmpty()) return containsMatches.distinctBy { phoneDedupKey(it.second) }
            if (crossScriptPartial.isNotEmpty()) return crossScriptPartial.distinctBy { phoneDedupKey(it.second) }
            return emptyList()
        }

        // 1. Standard Android Phone Contacts lookup
        try {
            val uri = ContactsContract.CommonDataKinds.Phone.CONTENT_URI
            val projection = arrayOf(
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                ContactsContract.CommonDataKinds.Phone.NUMBER
            )
            val phoneRows = mutableListOf<Pair<String, String>>()
            context.contentResolver.query(uri, projection, null, null, null)?.use { cursor ->
                val nameIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
                val numIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
                if (nameIdx >= 0 && numIdx >= 0) {
                    while (cursor.moveToNext()) {
                        val contactName = cursor.getString(nameIdx) ?: continue
                        val contactNum = cursor.getString(numIdx) ?: continue
                        if (contactNum.isNotBlank()) {
                            phoneRows.add(Pair(contactName, contactNum))
                        }
                    }
                }
            }
            val phoneMatches = rankCandidates(phoneRows)
            if (phoneMatches.isNotEmpty()) return phoneMatches
            val strippedPattern = cleanPattern
                .replace(Regex("(?:\\s+(?:ji|sir|bhai|maam|madam|mam|जी|सर|भाई))+$"), "")
                .trim()
            if (strippedPattern.isNotBlank() && strippedPattern != cleanPattern) {
                return findContacts(strippedPattern)
            }
        } catch (e: Exception) {
            RafelLogger.logError("Error reading contacts: ${e.message}")
        }

        // 2. Fallback: Query WhatsApp profile rows in ContactsContract.Data
        try {
            val dataUri = ContactsContract.Data.CONTENT_URI
            val projection = arrayOf(
                ContactsContract.Data.DISPLAY_NAME,
                ContactsContract.Data.DATA1,
                ContactsContract.Data.DATA3
            )
            val selection = "${ContactsContract.Data.MIMETYPE} = ?"
            val selectionArgs = arrayOf("vnd.android.cursor.item/vnd.com.whatsapp.profile")
            val waRows = mutableListOf<Pair<String, String>>()
            context.contentResolver.query(dataUri, projection, selection, selectionArgs, null)?.use { cursor ->
                val nameIdx = cursor.getColumnIndex(ContactsContract.Data.DISPLAY_NAME)
                val data1Idx = cursor.getColumnIndex(ContactsContract.Data.DATA1)
                val data3Idx = cursor.getColumnIndex(ContactsContract.Data.DATA3)
                while (cursor.moveToNext()) {
                    val displayName = if (nameIdx >= 0) cursor.getString(nameIdx) else null
                    val rawJid = if (data1Idx >= 0) cursor.getString(data1Idx) else null
                    val altLabel = if (data3Idx >= 0) cursor.getString(data3Idx) else null
                    val extractedNum = rawJid
                        ?.substringBefore("@")
                        ?.replace(Regex("[^0-9+]"), "")
                        ?.takeIf { it.length >= 7 }
                        ?: altLabel?.replace(Regex("[^0-9+]"), "")?.takeIf { it.length >= 7 }
                        ?: continue
                    if (!displayName.isNullOrBlank()) {
                        waRows.add(Pair(displayName, extractedNum))
                    }
                }
            }
            val waMatches = rankCandidates(waRows)
            if (waMatches.isNotEmpty()) return waMatches
        } catch (e: Exception) {
            RafelLogger.logError("Error reading WhatsApp profile contacts: ${e.message}")
        }

        return emptyList()
    }

    suspend fun openApp(appName: String): String {
        return com.example.tools.AppLauncherTool(context).launchApp(appName).toAiResponse()
    }

    fun searchYouTube(query: String): String {
        val cleanQuery = query.trim()
        if (cleanQuery.isBlank()) {
            return "ERROR: YouTube search query is empty."
        }
        return try {
            val searchUri = Uri.parse("https://www.youtube.com/results?search_query=${Uri.encode(cleanQuery)}")
            val appIntent = Intent(Intent.ACTION_VIEW, searchUri).apply {
                setPackage("com.google.android.youtube")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (startActivitySafe(context, appIntent)) {
                return "SUCCESS: Searched YouTube for '$cleanQuery'."
            }
            val appSearchIntent = Intent(Intent.ACTION_SEARCH).apply {
                setPackage("com.google.android.youtube")
                putExtra(android.app.SearchManager.QUERY, cleanQuery)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (startActivitySafe(context, appSearchIntent)) {
                return "SUCCESS: Searched YouTube for '$cleanQuery'."
            }
            val webIntent = Intent(Intent.ACTION_VIEW, searchUri).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (startActivitySafe(context, webIntent)) {
                "SUCCESS: Opened YouTube search in browser for '$cleanQuery'."
            } else {
                "ERROR: Unable to open YouTube search for '$cleanQuery'."
            }
        } catch (e: Exception) {
            "ERROR: Unable to search YouTube: ${e.message}"
        }
    }

    fun openCamera(): String {
        val cameraIntents = listOf(
            Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            },
            Intent(MediaStore.ACTION_IMAGE_CAPTURE).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        )
        for (intent in cameraIntents) {
            try {
                if (intent.resolveActivity(context.packageManager) != null && startActivitySafe(context, intent)) {
                    return "SUCCESS: Camera opened."
                }
            } catch (_: Exception) {
            }
        }
        val knownCameraPackages = listOf(
            "com.google.android.GoogleCamera",
            "com.sec.android.app.camera",
            "com.android.camera",
            "com.android.camera2",
            "com.miui.camera",
            "com.oneplus.camera",
            "com.oplus.camera",
            "org.lineageos.snap"
        )
        for (pkg in knownCameraPackages) {
            try {
                val launch = context.packageManager.getLaunchIntentForPackage(pkg)
                if (launch != null && startActivitySafe(context, launch)) {
                    return "SUCCESS: Camera opened."
                }
            } catch (_: Exception) {
            }
        }
        return "ERROR: Unable to open camera."
    }

    fun openGallery(): String {
        val candidateIntents = listOf(
            Intent(Intent.ACTION_VIEW).apply {
                type = "image/*"
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            },
            Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_GALLERY).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            },
            Intent(Intent.ACTION_MAIN).apply {
                addCategory(Intent.CATEGORY_APP_GALLERY)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            },
            Intent(Intent.ACTION_VIEW, MediaStore.Images.Media.EXTERNAL_CONTENT_URI).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            },
            Intent(Intent.ACTION_GET_CONTENT).apply {
                type = "image/*"
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        )
        for (intent in candidateIntents) {
            try {
                if (intent.resolveActivity(context.packageManager) != null && startActivitySafe(context, intent)) {
                    return "SUCCESS: Opened photo gallery."
                }
            } catch (_: Exception) {
            }
        }
        // Retry direct startActivitySafe without strict resolveActivity filter for broad device compatibility
        for (intent in candidateIntents) {
            try {
                if (startActivitySafe(context, intent)) {
                    return "SUCCESS: Opened photo gallery."
                }
            } catch (_: Exception) {
            }
        }
        return "ERROR: Unable to open gallery."
    }

    fun openSystemSettings(settingType: String): String {
        val action = when (settingType.lowercase().trim()) {
            "wifi", "wi-fi", "internet" -> Settings.ACTION_WIFI_SETTINGS
            "bluetooth", "bt" -> Settings.ACTION_BLUETOOTH_SETTINGS
            "display", "screen", "brightness" -> Settings.ACTION_DISPLAY_SETTINGS
            "sound", "volume", "audio" -> Settings.ACTION_SOUND_SETTINGS
            "battery", "power" -> Settings.ACTION_BATTERY_SAVER_SETTINGS
            "notification", "notifications" -> Settings.ACTION_APP_NOTIFICATION_SETTINGS
            "accessibility" -> Settings.ACTION_ACCESSIBILITY_SETTINGS
            "default_apps", "assistant" -> Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS
            else -> Settings.ACTION_SETTINGS
        }

        return try {
            val intent = Intent(action).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                if (action == Settings.ACTION_APP_NOTIFICATION_SETTINGS) {
                    putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                }
            }
            if (startActivitySafe(context, intent)) {
                "SUCCESS: Opened ${settingType.replaceFirstChar { it.uppercase() }} settings."
            } else {
                "ERROR: Unable to open settings."
            }
        } catch (e: Exception) {
            "ERROR: Unable to open settings: ${e.message}"
        }
    }

    suspend fun getCurrentLocation(): String = withContext(Dispatchers.IO) {
        val hasFine = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        val hasCoarse = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED

        if (!hasFine && !hasCoarse) {
            return@withContext "NEEDS_PERMISSION: ACCESS_FINE_LOCATION (Location) permission is not granted. Please allow Location in Settings."
        }

        try {
            val locationManager = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
            val providers = locationManager.getProviders(true)
            var bestLocation: Location? = null

            for (provider in providers) {
                @Suppress("MissingPermission")
                val loc = locationManager.getLastKnownLocation(provider) ?: continue
                if (bestLocation == null || loc.accuracy < bestLocation.accuracy) {
                    bestLocation = loc
                }
            }

            if (bestLocation != null) {
                val lat = bestLocation.latitude
                val lon = bestLocation.longitude

                try {
                    val geocoder = Geocoder(context, Locale.getDefault())
                    @Suppress("DEPRECATION")
                    val addresses = geocoder.getFromLocation(lat, lon, 1)
                    if (!addresses.isNullOrEmpty()) {
                        val address: Address = addresses[0]
                        val locality = address.locality ?: address.subAdminArea ?: ""
                        val admin = address.adminArea ?: ""
                        val country = address.countryName ?: ""
                        val fullAddress = listOf(locality, admin, country).filter { it.isNotBlank() }.joinToString(", ")
                        return@withContext "You are currently near $fullAddress (Coordinates: ${String.format(Locale.US, "%.4f, %.4f", lat, lon)})."
                    }
                } catch (e: Exception) {
                    // Geocoder failed or offline
                }

                return@withContext "Your coordinates are: Latitude ${String.format(Locale.US, "%.4f", lat)}, Longitude ${String.format(Locale.US, "%.4f", lon)}."
            } else {
                return@withContext "Waiting for GPS satellite lock. Please ensure Location is enabled in device settings."
            }
        } catch (e: Exception) {
            return@withContext "Error fetching location: ${e.message}"
        }
    }

    fun openMaps(destination: String): String {
        return try {
            val uri = Uri.parse("geo:0,0?q=" + Uri.encode(destination))
            val intent = Intent(Intent.ACTION_VIEW, uri).apply {
                setPackage("com.google.android.apps.maps")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (startActivitySafe(context, intent)) {
                "SUCCESS: Opened Google Maps navigating to '$destination'."
            } else {
                val browserIntent = Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/maps/search/?api=1&query=" + Uri.encode(destination))).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                if (startActivitySafe(context, browserIntent)) {
                    "PARTIAL_SUCCESS: Maps app unavailable; opened Maps in browser for '$destination'."
                } else {
                    "ERROR: Unable to open navigation."
                }
            }
        } catch (e: Exception) {
            "ERROR: Unable to open navigation: ${e.message}"
        }
    }

    fun addCalendarEvent(title: String, description: String = "", beginTimeMillis: Long = System.currentTimeMillis() + 3600000): String {
        return try {
            val intent = Intent(Intent.ACTION_INSERT).apply {
                data = CalendarContract.Events.CONTENT_URI
                putExtra(CalendarContract.Events.TITLE, title)
                putExtra(CalendarContract.Events.DESCRIPTION, description)
                putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, beginTimeMillis)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (startActivitySafe(context, intent)) {
                "PARTIAL_SUCCESS: Calendar event screen '$title' ke liye khol di hai. Save karne ke liye Calendar app mein Save dabaiye."
            } else {
                "ERROR: Unable to add calendar event."
            }
        } catch (e: Exception) {
            "ERROR: Unable to add calendar event: ${e.message}"
        }
    }

    fun adjustVolume(direction: String): String {
        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            ?: return "ERROR: Audio service unavailable."
        if (audioManager.isVolumeFixed) {
            return "ERROR: Device volume is fixed and cannot be adjusted."
        }
        val stream = AudioManager.STREAM_MUSIC
        return try {
            val max = audioManager.getStreamMaxVolume(stream).coerceAtLeast(1)
            val before = audioManager.getStreamVolume(stream)
            when (direction.lowercase().trim()) {
                "up", "raise", "increase" -> {
                    audioManager.adjustStreamVolume(stream, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI)
                    val after = audioManager.getStreamVolume(stream)
                    "SUCCESS: Volume increased ($before/$max -> $after/$max)."
                }
                "down", "lower", "decrease" -> {
                    audioManager.adjustStreamVolume(stream, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI)
                    val after = audioManager.getStreamVolume(stream)
                    "SUCCESS: Volume decreased ($before/$max -> $after/$max)."
                }
                "mute" -> {
                    audioManager.adjustStreamVolume(stream, AudioManager.ADJUST_MUTE, AudioManager.FLAG_SHOW_UI)
                    val after = audioManager.getStreamVolume(stream)
                    "SUCCESS: Volume muted ($after/$max)."
                }
                "unmute" -> {
                    audioManager.adjustStreamVolume(stream, AudioManager.ADJUST_UNMUTE, AudioManager.FLAG_SHOW_UI)
                    val after = audioManager.getStreamVolume(stream)
                    "SUCCESS: Volume unmuted ($after/$max)."
                }
                "max" -> {
                    audioManager.setStreamVolume(stream, max, AudioManager.FLAG_SHOW_UI)
                    val after = audioManager.getStreamVolume(stream)
                    if (after == max) {
                        "SUCCESS: Volume set to maximum ($after/$max)."
                    } else {
                        "PARTIAL_SUCCESS: Requested max volume, current level is $after/$max."
                    }
                }
                else -> "ERROR: Unknown volume command '$direction'. Use up, down, mute, unmute, or max."
            }
        } catch (e: SecurityException) {
            "PERMISSION_DENIED: Cannot adjust volume: ${e.message}"
        } catch (e: Exception) {
            "ERROR: Failed to adjust volume: ${e.message}"
        }
    }

    @Volatile
    private var lastKnownTorchState: Boolean? = null

    fun controlFlashlight(mode: String): String {
        val norm = mode.trim().lowercase(Locale.ROOT)
        val cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
            ?: return "ERROR: Camera service unavailable for flashlight."
        val flashCameraId = try {
            val ids = cameraManager.cameraIdList
            var backFlashId: String? = null
            var anyFlashId: String? = null
            for (id in ids) {
                val chars = cameraManager.getCameraCharacteristics(id)
                val hasFlash = chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
                if (hasFlash) {
                    if (anyFlashId == null) anyFlashId = id
                    val facing = chars.get(CameraCharacteristics.LENS_FACING)
                    if (facing == CameraCharacteristics.LENS_FACING_BACK) {
                        backFlashId = id
                        break
                    }
                }
            }
            backFlashId ?: anyFlashId
        } catch (e: Exception) {
            return "ERROR: Unable to inspect flashlight hardware: ${e.message}"
        } ?: return "ERROR: Flashlight hardware is not available on this device."

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) {
            return "ERROR: Torch control requires Android 6.0 or higher."
        }

        var liveCallbackState: Boolean? = null
        val stateLatch = java.util.concurrent.CountDownLatch(1)
        val callback = object : CameraManager.TorchCallback() {
            override fun onTorchModeChanged(cameraId: String, enabled: Boolean) {
                if (cameraId == flashCameraId) {
                    liveCallbackState = enabled
                    lastKnownTorchState = enabled
                    stateLatch.countDown()
                }
            }

            override fun onTorchModeUnavailable(cameraId: String) {
                if (cameraId == flashCameraId) {
                    stateLatch.countDown()
                }
            }
        }

        val handlerThread = android.os.HandlerThread("rafel_torch_cb").apply { start() }
        return try {
            val handler = android.os.Handler(handlerThread.looper)
            cameraManager.registerTorchCallback(callback, handler)
            stateLatch.await(80, java.util.concurrent.TimeUnit.MILLISECONDS)

            val desiredState: Boolean = when (norm) {
                "on", "enable", "enabled", "start", "chalu", "true" -> true
                "off", "disable", "disabled", "stop", "band", "false" -> false
                "toggle" -> !(liveCallbackState ?: lastKnownTorchState ?: false)
                else -> return "ERROR: Invalid torch mode '$mode'. Use on, off, or toggle."
            }

            val changeLatch = java.util.concurrent.CountDownLatch(1)
            var postState: Boolean? = null
            val verifyCallback = object : CameraManager.TorchCallback() {
                override fun onTorchModeChanged(cameraId: String, enabled: Boolean) {
                    if (cameraId == flashCameraId) {
                        postState = enabled
                        lastKnownTorchState = enabled
                        if (enabled == desiredState) {
                            changeLatch.countDown()
                        }
                    }
                }
            }
            cameraManager.registerTorchCallback(verifyCallback, handler)
            try {
                cameraManager.setTorchMode(flashCameraId, desiredState)
                changeLatch.await(350, java.util.concurrent.TimeUnit.MILLISECONDS)
            } finally {
                runCatching { cameraManager.unregisterTorchCallback(verifyCallback) }
            }

            when {
                postState == desiredState -> {
                    lastKnownTorchState = desiredState
                    "SUCCESS: Flashlight turned ${if (desiredState) "ON" else "OFF"} (verified)."
                }
                postState != null -> {
                    lastKnownTorchState = postState
                    "ERROR: Flashlight command failed to verify target state (${if (desiredState) "ON" else "OFF"}; actual=${if (postState == true) "ON" else "OFF"})."
                }
                else -> {
                    "ERROR: Flashlight command hardware ko bheji gayi, lekin TorchCallback se state verify nahi ho payi."
                }
            }
        } catch (e: android.hardware.camera2.CameraAccessException) {
            val busyTag = if (e.reason == android.hardware.camera2.CameraAccessException.CAMERA_IN_USE ||
                e.reason == android.hardware.camera2.CameraAccessException.MAX_CAMERAS_IN_USE
            ) "camera_in_use " else ""
            "ERROR: Flashlight camera access failed (${busyTag}in use or unavailable): ${e.message}"
        } catch (se: SecurityException) {
            "PERMISSION_DENIED: Flashlight access blocked: ${se.message}"
        } catch (e: Exception) {
            "ERROR: Flashlight failed: ${e.message}"
        } finally {
            runCatching { cameraManager.unregisterTorchCallback(callback) }
            runCatching { handlerThread.quitSafely() }
        }
    }

    fun performAccessibilityAction(
        actionType: String,
        targetText: String? = null,
        elementNumber: Int? = null
    ): String {
        val norm = actionType.lowercase().trim()
        if (norm in setOf("hide_numbers", "numbers_off", "clear_numbers")) {
            return RafelAccessibilityService.hideScreenNumbers()
        }

        val service = RafelAccessibilityService.instance
            ?: return "ACCESSIBILITY_OFF: Accessibility Service is OFF. Turn ON 'Rafel Automation' in Android Accessibility Settings."

        return when (norm) {
            "click" -> {
                if (targetText.isNullOrBlank()) return "ERROR: Missing target text to click."
                val success = RafelAccessibilityService.clickTextOnScreen(targetText)
                if (success) "SUCCESS: Clicked '$targetText' on screen." else "FAILED: Could not find '$targetText' on current screen."
            }
            "show_numbers", "numbers_on", "index_screen" -> RafelAccessibilityService.showScreenNumbers()
            "tap_number", "click_number" -> {
                val parsedNum = elementNumber ?: targetText?.trim()?.toIntOrNull()
                if (parsedNum == null || parsedNum <= 0) {
                    return "ERROR: Valid screen element number batayein (jaise 1, 2, 3)."
                }
                val textPayload = if (elementNumber != null && !targetText.isNullOrBlank() && targetText.trim().toIntOrNull() == null) {
                    targetText.trim()
                } else {
                    null
                }
                RafelAccessibilityService.tapElementByNumber(parsedNum, textPayload)
            }
            "type_text", "input_text" -> {
                val text = targetText?.trim().orEmpty()
                if (text.isBlank()) return "ERROR: Type karne ke liye text batayein."
                RafelAccessibilityService.typeTextOnScreenWithField(text, elementNumber)
            }
            "back" -> {
                val success = service.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
                if (success) "SUCCESS: Navigated back." else "FAILED: Failed to navigate back."
            }
            "home" -> {
                val success = service.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME)
                if (success) "SUCCESS: Navigated to home screen." else "FAILED: Failed to navigate home."
            }
            "recents" -> {
                val success = service.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_RECENTS)
                if (success) "SUCCESS: Opened recent apps." else "FAILED: Failed to open recent apps."
            }
            "notifications" -> {
                val success = service.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS)
                if (success) "SUCCESS: Opened notification drawer." else "FAILED: Failed to open notifications."
            }
            "quick_settings" -> {
                val success = service.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS)
                if (success) "SUCCESS: Opened quick settings." else "FAILED: Failed to open quick settings."
            }
            "scroll_up", "scroll_down", "scroll_left", "scroll_right", "swipe_left", "swipe_right" ->
                RafelAccessibilityService.performNavigationOrScroll(norm)
            else -> "ERROR: Unknown accessibility action '$actionType'."
        }
    }

    fun sendGmail(recipientEmail: String, subject: String, body: String): String {
        return try {
            val mailtoUri = Uri.parse("mailto:${Uri.encode(recipientEmail.trim())}?subject=${Uri.encode(subject)}&body=${Uri.encode(body)}")
            val gmailIntent = Intent(Intent.ACTION_SENDTO, mailtoUri).apply {
                setPackage("com.google.android.gm")
                putExtra(Intent.EXTRA_EMAIL, arrayOf(recipientEmail.trim()))
                putExtra(Intent.EXTRA_SUBJECT, subject)
                putExtra(Intent.EXTRA_TEXT, body)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (startActivitySafe(context, gmailIntent)) {
                "READY_TO_SEND: Opened Gmail compose screen for $recipientEmail with subject '$subject'. Tap Send in Gmail to deliver."
            } else {
                val fallbackIntent = Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:${Uri.encode(recipientEmail.trim())}")).apply {
                    putExtra(Intent.EXTRA_EMAIL, arrayOf(recipientEmail.trim()))
                    putExtra(Intent.EXTRA_SUBJECT, subject)
                    putExtra(Intent.EXTRA_TEXT, body)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                if (startActivitySafe(context, fallbackIntent)) {
                    "READY_TO_SEND: Opened email composer for $recipientEmail with subject '$subject'. Tap Send in your email app."
                } else {
                    "ERROR: Unable to open email composer."
                }
            }
        } catch (e: Exception) {
            "ERROR: Unable to open email composer: ${e.message}"
        }
    }

    fun setVolumePercent(percent: Int): String {
        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            ?: return "ERROR: Audio service unavailable."
        if (audioManager.isVolumeFixed) {
            return "ERROR: Device volume is fixed and cannot be changed."
        }
        val stream = AudioManager.STREAM_MUSIC
        return try {
            val clamped = percent.coerceIn(0, 100)
            val max = audioManager.getStreamMaxVolume(stream).coerceAtLeast(1)
            val targetVol = Math.round((clamped / 100.0) * max).toInt().coerceIn(0, max)
            audioManager.setStreamVolume(stream, targetVol, AudioManager.FLAG_SHOW_UI)
            val actual = audioManager.getStreamVolume(stream)
            if (actual == targetVol) {
                "SUCCESS: Volume set to $clamped% ($actual/$max)."
            } else {
                "PARTIAL_SUCCESS: Requested $clamped% ($targetVol/$max), actual volume is $actual/$max."
            }
        } catch (e: SecurityException) {
            "PERMISSION_DENIED: Cannot change volume: ${e.message}"
        } catch (e: Exception) {
            "ERROR: Failed to set volume percent: ${e.message}"
        }
    }

    fun getSimCardInfo(): String {
        val hasPhoneState = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_PHONE_STATE
        ) == PackageManager.PERMISSION_GRANTED

        if (!hasPhoneState) {
            return "NEEDS_PERMISSION: READ_PHONE_STATE permission nahi mili hai. SIM card details read karne ke liye Phone permission allow karein."
        }

        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP_MR1) {
                val subManager = context.getSystemService(Context.TELEPHONY_SUBSCRIPTION_SERVICE) as? android.telephony.SubscriptionManager
                @Suppress("MissingPermission")
                val subs = subManager?.activeSubscriptionInfoList
                if (!subs.isNullOrEmpty()) {
                    val info = subs.joinToString(", ") { sub ->
                        "SIM ${sub.simSlotIndex + 1}: ${sub.carrierName ?: sub.displayName ?: "Active"}"
                    }
                    "Active SIM cards (${subs.size}): $info"
                } else {
                    "1 active default SIM detected."
                }
            } else {
                "Default SIM active."
            }
        } catch (e: Exception) {
            "Default SIM active (${e.message})."
        }
    }

    fun setBrightness(level: Int): String {
        val clamped = level.coerceIn(0, 100)
        val systemBrightness = Math.round((clamped / 100.0) * 255).toInt().coerceIn(0, 255)
        return try {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.System.canWrite(context)) {
                val modeOk = Settings.System.putInt(
                    context.contentResolver,
                    Settings.System.SCREEN_BRIGHTNESS_MODE,
                    Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL
                )
                val valOk = Settings.System.putInt(
                    context.contentResolver,
                    Settings.System.SCREEN_BRIGHTNESS,
                    systemBrightness
                )
                val verified = Settings.System.getInt(
                    context.contentResolver,
                    Settings.System.SCREEN_BRIGHTNESS,
                    -1
                )
                if (modeOk && valOk && verified == systemBrightness) {
                    "SUCCESS: Screen brightness set to $clamped%."
                } else {
                    "PARTIAL_SUCCESS: Brightness write returned mode=$modeOk, val=$valOk (readback=$verified)."
                }
            } else {
                val openedWriteSettings = runCatching {
                    val manageIntent = Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:${context.packageName}")).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    startActivitySafe(context, manageIntent)
                }.getOrDefault(false)
                if (!openedWriteSettings) {
                    openSystemSettings("display")
                }
                "NEEDS_PERMISSION: WRITE_SETTINGS (Modify System Settings) permission missing. Opened permission settings so brightness can be set to $clamped%."
            }
        } catch (se: SecurityException) {
            val openedWriteSettings = runCatching {
                val manageIntent = Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:${context.packageName}")).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                startActivitySafe(context, manageIntent)
            }.getOrDefault(false)
            if (!openedWriteSettings) {
                openSystemSettings("display")
            }
            "NEEDS_PERMISSION: WRITE_SETTINGS (Modify System Settings) permission required for brightness control."
        } catch (e: Exception) {
            openSystemSettings("display")
            "ERROR: Could not change brightness (${e.message}). Opened Display settings."
        }
    }

    fun playMedia(query: String): String {
        return try {
            val mediaIntent = Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH).apply {
                putExtra(android.app.SearchManager.QUERY, query)
                putExtra(MediaStore.EXTRA_MEDIA_FOCUS, "vnd.android.cursor.item/*")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (mediaIntent.resolveActivity(context.packageManager) != null && startActivitySafe(context, mediaIntent)) {
                "PARTIAL_SUCCESS: Media app mein '$query' search/play command bhej diya hai."
            } else {
                searchYouTube(query)
            }
        } catch (_: Exception) {
            searchYouTube(query)
        }
    }

    /**
     * Capability 1A: Set an alarm using Android AlarmClock provider.
     */
    fun setAlarm(
        hour: Int,
        minute: Int,
        label: String? = null,
        days: List<Int>? = null
    ): String {
        if (hour !in 0..23 || minute !in 0..59) {
            return "ERROR: Invalid alarm time ($hour:$minute). Hour must be 0-23 and minute 0-59."
        }
        return try {
            val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
                putExtra(AlarmClock.EXTRA_HOUR, hour)
                putExtra(AlarmClock.EXTRA_MINUTES, minute)
                putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                if (!label.isNullOrBlank()) {
                    putExtra(AlarmClock.EXTRA_MESSAGE, label.trim())
                }
                if (!days.isNullOrEmpty()) {
                    putIntegerArrayListExtra(AlarmClock.EXTRA_DAYS, ArrayList(days))
                }
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            val isRobolectric = Build.FINGERPRINT.equals("robolectric", ignoreCase = true)
            if (!isRobolectric && intent.resolveActivity(context.packageManager) == null) {
                return "ERROR: No Clock app found on device to set alarm."
            }
            if (!startActivitySafe(context, intent)) {
                return "ERROR: No Clock app found on device to set alarm."
            }
            val timeStr = String.format(Locale.US, "%02d:%02d", hour, minute)
            val labelSuffix = if (!label.isNullOrBlank()) " for '${label.trim()}'" else ""
            "PARTIAL_SUCCESS: Clock app mein $timeStr$labelSuffix ka alarm launch kar diya hai (Clock app mein save confirm karein)."
        } catch (e: android.content.ActivityNotFoundException) {
            "ERROR: No Clock app found on device to set alarm."
        } catch (e: Exception) {
            "ERROR: Unable to set alarm: ${e.message}"
        }
    }

    /**
     * Capability 1B: Set a countdown timer using Android AlarmClock provider.
     */
    fun setTimer(seconds: Int, label: String? = null): String {
        val safeSeconds = seconds.coerceAtLeast(1)
        return try {
            val intent = Intent(AlarmClock.ACTION_SET_TIMER).apply {
                putExtra(AlarmClock.EXTRA_LENGTH, safeSeconds)
                putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                if (!label.isNullOrBlank()) {
                    putExtra(AlarmClock.EXTRA_MESSAGE, label.trim())
                }
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (!startActivitySafe(context, intent)) {
                return "ERROR: No Clock app found on device to set timer."
            }
            val durationLabel = if (safeSeconds >= 60 && safeSeconds % 60 == 0) {
                "${safeSeconds / 60} minute(s)"
            } else {
                "$safeSeconds second(s)"
            }
            val labelSuffix = if (!label.isNullOrBlank()) " (${label.trim()})" else ""
            "PARTIAL_SUCCESS: Clock app mein $durationLabel$labelSuffix ka timer launch kar diya hai (Clock app mein start confirm karein)."
        } catch (e: android.content.ActivityNotFoundException) {
            "ERROR: No Clock app found on device to set timer."
        } catch (e: Exception) {
            "ERROR: Unable to set timer: ${e.message}"
        }
    }

    /**
     * Capability 2A: Toggle or open core device settings (dnd, silent, bluetooth, wifi, hotspot, autorotate).
     */
    fun toggleDeviceSetting(setting: String, state: String): String {
        val normSetting = setting.lowercase(Locale.ROOT).trim()
        val normState = state.lowercase(Locale.ROOT).trim()
        val enable = normState in listOf("on", "enable", "enabled", "true", "start", "chalu")

        return when (normSetting) {
            "dnd", "do_not_disturb", "do not disturb" -> {
                val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                if (nm == null) {
                    openSystemSettings("notification")
                    return "ERROR: NotificationManager unavailable. Opened Notification settings."
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !nm.isNotificationPolicyAccessGranted) {
                    return try {
                        val intent = Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        startActivitySafe(context, intent)
                        "PERMISSION_REQUIRED: Opened Do Not Disturb access settings. Please allow Rafel to toggle DND."
                    } catch (e: Exception) {
                        openSystemSettings("sound")
                        "PERMISSION_REQUIRED: Opened Sound settings to manage Do Not Disturb."
                    }
                }
                try {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                        val targetFilter = if (enable) NotificationManager.INTERRUPTION_FILTER_PRIORITY
                        else NotificationManager.INTERRUPTION_FILTER_ALL
                        nm.setInterruptionFilter(targetFilter)
                        val actual = nm.currentInterruptionFilter
                        if (actual == targetFilter || (enable && actual != NotificationManager.INTERRUPTION_FILTER_ALL)) {
                            "SUCCESS: Do Not Disturb turned ${if (enable) "ON" else "OFF"}."
                        } else {
                            "PARTIAL_SUCCESS: DND change requested, current filter state=$actual."
                        }
                    } else {
                        "ERROR: DND toggle requires Android 6.0+."
                    }
                } catch (e: Exception) {
                    "ERROR: Could not change Do Not Disturb mode: ${e.message}"
                }
            }

            "silent", "ring", "ringer" -> {
                val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                    ?: return "ERROR: Audio service unavailable."
                val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && nm != null && !nm.isNotificationPolicyAccessGranted && enable) {
                    return try {
                        audioManager.ringerMode = AudioManager.RINGER_MODE_VIBRATE
                        val actual = audioManager.ringerMode
                        if (actual == AudioManager.RINGER_MODE_VIBRATE) {
                            "PARTIAL_SUCCESS: Phone switched to Vibrate mode (grant DND access for full Silent)."
                        } else {
                            "PERMISSION_REQUIRED: DND access missing for Silent mode."
                        }
                    } catch (_: Exception) {
                        val intent = Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        startActivitySafe(context, intent)
                        "PERMISSION_REQUIRED: Opened DND access settings so Rafel can enable Silent mode."
                    }
                }
                try {
                    val targetMode = if (enable) AudioManager.RINGER_MODE_SILENT else AudioManager.RINGER_MODE_NORMAL
                    audioManager.ringerMode = targetMode
                    val actual = audioManager.ringerMode
                    if (actual == targetMode) {
                        "SUCCESS: Phone ringer set to ${if (enable) "Silent" else "Normal"} mode."
                    } else {
                        "PARTIAL_SUCCESS: Requested ${if (enable) "Silent" else "Normal"}, actual ringer mode=$actual."
                    }
                } catch (se: SecurityException) {
                    openSystemSettings("sound")
                    "PERMISSION_REQUIRED: DND access required for ringer change. Opened Sound settings."
                }
            }

            "bluetooth", "bt" -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    openSystemSettings("bluetooth")
                    "PARTIAL_SUCCESS: Opened Bluetooth settings so you can turn Bluetooth ${if (enable) "ON" else "OFF"} (Android 13+ restriction)."
                } else {
                    val hasBtPerm = Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
                        ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
                    val btManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
                    @Suppress("DEPRECATION")
                    val adapter = btManager?.adapter
                    if (hasBtPerm && adapter != null) {
                        try {
                            @Suppress("DEPRECATION", "MissingPermission")
                            val ok = if (enable) adapter.enable() else adapter.disable()
                            if (ok) {
                                "SUCCESS: Bluetooth turned ${if (enable) "ON" else "OFF"}."
                            } else {
                                openSystemSettings("bluetooth")
                                "PARTIAL_SUCCESS: Opened Bluetooth settings."
                            }
                        } catch (_: Exception) {
                            openSystemSettings("bluetooth")
                            "PARTIAL_SUCCESS: Opened Bluetooth settings."
                        }
                    } else {
                        openSystemSettings("bluetooth")
                        if (!hasBtPerm) {
                            "NEEDS_PERMISSION: BLUETOOTH_CONNECT permission missing. Opened Bluetooth settings."
                        } else {
                            "PARTIAL_SUCCESS: Opened Bluetooth settings."
                        }
                    }
                }
            }

            "wifi", "wi-fi" -> {
                try {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        val panelIntent = Intent(Settings.Panel.ACTION_WIFI).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        if (panelIntent.resolveActivity(context.packageManager) != null && startActivitySafe(context, panelIntent)) {
                            return "PARTIAL_SUCCESS: Opened Wi-Fi quick control panel so you can toggle Wi-Fi ${if (enable) "ON" else "OFF"}."
                        }
                    }
                } catch (_: Exception) {}
                val opened = openSystemSettings("wifi")
                if (opened.startsWith("ERROR:")) opened else "PARTIAL_SUCCESS: $opened"
            }

            "hotspot", "tethering" -> {
                try {
                    val tetherIntent = Intent(Intent.ACTION_MAIN).apply {
                        setClassName("com.android.settings", "com.android.settings.TetherSettings")
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    if (tetherIntent.resolveActivity(context.packageManager) != null && startActivitySafe(context, tetherIntent)) {
                        return "PARTIAL_SUCCESS: Opened Hotspot & Tethering settings."
                    }
                } catch (_: Exception) {}
                try {
                    val wirelessIntent = Intent(Settings.ACTION_WIRELESS_SETTINGS).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    if (startActivitySafe(context, wirelessIntent)) {
                        "PARTIAL_SUCCESS: Opened Network & Hotspot settings."
                    } else {
                        "PARTIAL_SUCCESS: ${openSystemSettings("main")}"
                    }
                } catch (e: Exception) {
                    "PARTIAL_SUCCESS: ${openSystemSettings("main")}"
                }
            }

            "autorotate", "auto_rotate", "auto-rotate", "rotate", "rotation" -> {
                try {
                    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.System.canWrite(context)) {
                        val target = if (enable) 1 else 0
                        val ok = Settings.System.putInt(
                            context.contentResolver,
                            Settings.System.ACCELEROMETER_ROTATION,
                            target
                        )
                        val verified = Settings.System.getInt(
                            context.contentResolver,
                            Settings.System.ACCELEROMETER_ROTATION,
                            -1
                        )
                        if (ok && verified == target) {
                            "SUCCESS: Auto-rotate turned ${if (enable) "ON" else "OFF"}."
                        } else {
                            "ERROR: Could not verify auto-rotate change."
                        }
                    } else {
                        val openedWriteSettings = runCatching {
                            val manageIntent = Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:${context.packageName}")).apply {
                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            }
                            startActivitySafe(context, manageIntent)
                        }.getOrDefault(false)
                        if (!openedWriteSettings) {
                            openSystemSettings("display")
                        }
                        "NEEDS_PERMISSION: WRITE_SETTINGS (Modify System Settings) permission not granted. Opened permission settings to change Auto-rotate."
                    }
                } catch (e: Exception) {
                    openSystemSettings("display")
                    "ERROR: Failed to toggle auto-rotate (${e.message}). Opened Display settings."
                }
            }

            else -> openSystemSettings(normSetting)
        }
    }

    /**
     * Capability 2B: Control active media playback via standard Media KeyEvents.
     */
    fun controlMedia(action: String): String {
        val norm = action.lowercase(Locale.ROOT).trim()
        val keyCode = when (norm) {
            "pause", "play", "resume", "play_pause", "toggle" -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
            "next", "skip", "forward" -> KeyEvent.KEYCODE_MEDIA_NEXT
            "previous", "prev", "back" -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
            "stop" -> KeyEvent.KEYCODE_MEDIA_STOP
            else -> return "ERROR: Unknown media action '$action'. Use pause, play, resume, next, previous, or stop."
        }
        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            ?: return "ERROR: Audio service unavailable."

        return try {
            val wasMusicActive = audioManager.isMusicActive
            val downEvent = KeyEvent(KeyEvent.ACTION_DOWN, keyCode)
            val upEvent = KeyEvent(KeyEvent.ACTION_UP, keyCode)
            audioManager.dispatchMediaKeyEvent(downEvent)
            audioManager.dispatchMediaKeyEvent(upEvent)
            val afterMusicActive = audioManager.isMusicActive
            when (norm) {
                "pause", "stop" -> {
                    if (wasMusicActive && afterMusicActive) {
                        "PARTIAL_SUCCESS: Dispatched $norm media key, lekin active audio playback abhi bhi chal raha hai."
                    } else if (wasMusicActive) {
                        "SUCCESS: Paused/stopped active media playback (verified)."
                    } else {
                        "SUCCESS: Dispatched '$norm' media control command to player."
                    }
                }
                "play", "resume" -> "SUCCESS: Dispatched resume/play media control command."
                "next", "skip", "forward" -> "SUCCESS: Skipped to next track."
                "previous", "prev", "back" -> "SUCCESS: Returned to previous track."
                else -> "SUCCESS: Media command '$norm' dispatched."
            }
        } catch (e: Exception) {
            "ERROR: Could not control media playback: ${e.message}"
        }
    }

    /**
     * Capability 3: Read real-time battery, storage, and network status.
     */
    fun getDeviceStatus(type: String = "all"): String {
        val norm = type.lowercase(Locale.ROOT).trim().ifBlank { "all" }
        val parts = mutableListOf<String>()

        if (norm == "battery" || norm == "all") {
            parts.add(readBatteryStatus())
        }
        if (norm == "storage" || norm == "all") {
            parts.add(readStorageStatus())
        }
        if (norm == "network" || norm == "all") {
            parts.add(readNetworkStatus())
        }
        if (parts.isEmpty()) {
            parts.add(readBatteryStatus())
            parts.add(readStorageStatus())
            parts.add(readNetworkStatus())
        }
        return "DEVICE_STATUS:\n${parts.joinToString("\n")}"
    }

    private fun readBatteryStatus(): String {
        return try {
            val batteryIntent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            val bm = context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
            val pctFromIntent = if (batteryIntent != null) {
                val level = batteryIntent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
                val scale = batteryIntent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
                if (level >= 0 && scale > 0) ((level * 100f) / scale).toInt() else -1
            } else -1
            val pctFromBm = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1
            val pct = when {
                pctFromIntent in 0..100 -> pctFromIntent
                pctFromBm in 0..100 -> pctFromBm
                else -> -1
            }
            val status = batteryIntent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
            val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
                status == BatteryManager.BATTERY_STATUS_FULL
            val pctLabel = if (pct >= 0) "$pct%" else "Unknown"
            val chargeLabel = if (charging) "Charging" else "Discharging"
            "Battery: $pctLabel ($chargeLabel)"
        } catch (e: Exception) {
            "Battery: Unavailable (${e.message})"
        }
    }

    private fun readStorageStatus(): String {
        return try {
            val stat = StatFs(Environment.getDataDirectory().path)
            val availBytes = stat.availableBytes
            val totalBytes = stat.totalBytes
            val availGb = availBytes / (1024.0 * 1024.0 * 1024.0)
            val totalGb = totalBytes / (1024.0 * 1024.0 * 1024.0)
            String.format(Locale.US, "Storage: %.1f GB free of %.1f GB", availGb, totalGb)
        } catch (e: Exception) {
            "Storage: Unavailable (${e.message})"
        }
    }

    private fun readNetworkStatus(): String {
        return try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return "Network: Unavailable"
            val activeNetwork = cm.activeNetwork
            val caps = if (activeNetwork != null) cm.getNetworkCapabilities(activeNetwork) else null
            if (caps == null) {
                "Network: Offline"
            } else when {
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Network: Connected via Wi-Fi"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Network: Connected via Ethernet"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> {
                    val cellLabel = resolveCellularGeneration()
                    "Network: Connected via $cellLabel"
                }
                else -> "Network: Online"
            }
        } catch (e: Exception) {
            "Network: Unknown (${e.message})"
        }
    }

    private fun resolveCellularGeneration(): String {
        return try {
            val hasPhoneState = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.READ_PHONE_STATE
            ) == PackageManager.PERMISSION_GRANTED
            if (!hasPhoneState) return "Mobile Data"
            val tm = context.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager ?: return "Mobile Data"
            @Suppress("MissingPermission")
            val netType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) tm.dataNetworkType else tm.networkType
            when (netType) {
                TelephonyManager.NETWORK_TYPE_NR -> "5G Cellular"
                TelephonyManager.NETWORK_TYPE_LTE -> "4G LTE Cellular"
                TelephonyManager.NETWORK_TYPE_HSPAP,
                TelephonyManager.NETWORK_TYPE_HSPA,
                TelephonyManager.NETWORK_TYPE_UMTS -> "3G Cellular"
                else -> "Mobile Data"
            }
        } catch (_: Exception) {
            "Mobile Data"
        }
    }

    /**
     * Capability 5: Screen text extraction & navigation gestures.
     */
    fun readScreenText(): String = RafelAccessibilityService.readVisibleScreenText()

    fun accessibilityGesture(action: String): String = RafelAccessibilityService.performNavigationOrScroll(action)

    /**
     * Capability 7: Read recent call logs and store the latest named caller for follow-up context.
     */
    suspend fun getRecentCalls(filter: String? = "all", limit: Int = 5): String = withContext(Dispatchers.IO) {
        val hasCallLog = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_CALL_LOG
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasCallLog) {
            return@withContext "PERMISSION_DENIED: READ_CALL_LOG permission is required to check recent calls. Please grant Call Logs permission in Settings."
        }

        val normFilter = filter?.lowercase(Locale.ROOT)?.trim().orEmpty().ifBlank { "all" }
        val safeLimit = limit.coerceIn(1, 20)
        val selection = when (normFilter) {
            "missed" -> "${CallLog.Calls.TYPE} = ${CallLog.Calls.MISSED_TYPE}"
            "incoming" -> "${CallLog.Calls.TYPE} = ${CallLog.Calls.INCOMING_TYPE}"
            "outgoing" -> "${CallLog.Calls.TYPE} = ${CallLog.Calls.OUTGOING_TYPE}"
            else -> null
        }

        val entries = mutableListOf<String>()
        var latestNamedContact: String? = null
        val fmt = SimpleDateFormat("dd MMM, hh:mm a", Locale.getDefault())

        try {
            val projection = arrayOf(
                CallLog.Calls.CACHED_NAME,
                CallLog.Calls.NUMBER,
                CallLog.Calls.TYPE,
                CallLog.Calls.DATE
            )
            context.contentResolver.query(
                CallLog.Calls.CONTENT_URI,
                projection,
                selection,
                null,
                "${CallLog.Calls.DATE} DESC"
            )?.use { cursor ->
                val nameIdx = cursor.getColumnIndex(CallLog.Calls.CACHED_NAME)
                val numIdx = cursor.getColumnIndex(CallLog.Calls.NUMBER)
                val typeIdx = cursor.getColumnIndex(CallLog.Calls.TYPE)
                val dateIdx = cursor.getColumnIndex(CallLog.Calls.DATE)

                while (cursor.moveToNext() && entries.size < safeLimit) {
                    val cachedName = if (nameIdx >= 0) cursor.getString(nameIdx)?.trim() else null
                    val number = if (numIdx >= 0) cursor.getString(numIdx)?.trim() else null
                    val callTypeInt = if (typeIdx >= 0) cursor.getInt(typeIdx) else 0
                    val dateMs = if (dateIdx >= 0) cursor.getLong(dateIdx) else 0L

                    val displayLabel = when {
                        !cachedName.isNullOrBlank() -> cachedName
                        !number.isNullOrBlank() -> number
                        else -> "Unknown"
                    }
                    if (latestNamedContact == null && !cachedName.isNullOrBlank()) {
                        latestNamedContact = cachedName
                    } else if (latestNamedContact == null && !number.isNullOrBlank()) {
                        latestNamedContact = number
                    }

                    val typeLabel = when (callTypeInt) {
                        CallLog.Calls.INCOMING_TYPE -> "Incoming"
                        CallLog.Calls.OUTGOING_TYPE -> "Outgoing"
                        CallLog.Calls.MISSED_TYPE -> "Missed"
                        CallLog.Calls.REJECTED_TYPE -> "Rejected"
                        else -> "Call"
                    }
                    val dateStr = if (dateMs > 0L) fmt.format(Date(dateMs)) else "Recent"
                    entries.add("${entries.size + 1}. $displayLabel ($typeLabel, $dateStr)")
                }
            }
        } catch (e: Exception) {
            RafelLogger.logError("Failed reading CallLog", e)
            return@withContext "ERROR: Could not read call logs: ${e.message}"
        }

        if (!latestNamedContact.isNullOrBlank()) {
            updateLastActiveContact(latestNamedContact)
        }

        if (entries.isEmpty()) {
            "EMPTY: No ${if (normFilter == "all") "recent" else normFilter} calls found."
        } else {
            "RECENT_CALLS ($normFilter):\n${entries.joinToString("\n")}"
        }
    }

    fun setDrivingMode(enabled: Boolean): String {
        VoiceConfig.setDrivingModeEnabled(context, enabled)
        return if (enabled) {
            "SUCCESS: Driving / Bike Mode ON. Incoming messages and calls will be announced hands-free."
        } else {
            "SUCCESS: Driving / Bike Mode OFF."
        }
    }

    fun readClipboard(): String {
        return when (val res = ClipboardHelper.readClipboard(context)) {
            is ClipboardReadResult.Success -> "CLIPBOARD_TEXT: ${res.text}"
            is ClipboardReadResult.Empty -> "CLIPBOARD_EMPTY: Clipboard me abhi koi text nahi hai."
            is ClipboardReadResult.Restricted -> "CLIPBOARD_RESTRICTED: ${res.reason}"
        }
    }

    fun writeClipboard(text: String): String {
        return ClipboardHelper.writeClipboard(context, text)
    }

    fun deepLinkAction(app: String, action: String = "search", query: String): String {
        return AppLauncherTool(context).deepLinkAction(app, action, query)
    }

    fun getTodayCalendarSummary(): String {
        val hasCalendar = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_CALENDAR
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasCalendar) {
            return "Calendar: Permission not granted (grant Read Calendar for schedule)."
        }
        return try {
            val now = System.currentTimeMillis()
            val endCal = Calendar.getInstance().apply {
                timeInMillis = now
                set(Calendar.HOUR_OF_DAY, 23)
                set(Calendar.MINUTE, 59)
                set(Calendar.SECOND, 59)
            }
            val projection = arrayOf(
                CalendarContract.Events.TITLE,
                CalendarContract.Events.DTSTART
            )
            val selection = "${CalendarContract.Events.DTSTART} >= ? AND ${CalendarContract.Events.DTSTART} <= ? AND ${CalendarContract.Events.DELETED} != 1"
            val selectionArgs = arrayOf(now.toString(), endCal.timeInMillis.toString())
            val events = mutableListOf<String>()
            val timeFmt = SimpleDateFormat("hh:mm a", Locale.getDefault())
            context.contentResolver.query(
                CalendarContract.Events.CONTENT_URI,
                projection,
                selection,
                selectionArgs,
                "${CalendarContract.Events.DTSTART} ASC"
            )?.use { cursor ->
                val titleIdx = cursor.getColumnIndex(CalendarContract.Events.TITLE)
                val startIdx = cursor.getColumnIndex(CalendarContract.Events.DTSTART)
                while (cursor.moveToNext() && events.size < 5) {
                    val title = if (titleIdx >= 0) cursor.getString(titleIdx)?.trim() else null
                    val startMs = if (startIdx >= 0) cursor.getLong(startIdx) else 0L
                    if (!title.isNullOrBlank()) {
                        val tStr = if (startMs > 0L) timeFmt.format(Date(startMs)) else "Today"
                        events.add("$title ($tStr)")
                    }
                }
            }
            if (events.isEmpty()) {
                "Calendar: Aaj koi upcoming event nahi hai."
            } else {
                "Calendar (${events.size}): ${events.joinToString("; ")}"
            }
        } catch (e: Exception) {
            "Calendar: Unavailable (${e.message})"
        }
    }

    suspend fun getDailyBriefing(): String = withContext(Dispatchers.IO) {
        val calendarSummary = getTodayCalendarSummary()
        val reminders = runCatching {
            RafelMemoryDatabase.getInstance(context).memoryDao()
                .getUpcomingReminders(System.currentTimeMillis())
        }.getOrDefault(emptyList())
        val reminderSummary = if (reminders.isEmpty()) {
            "Reminders: Koi pending reminder nahi hai."
        } else {
            val fmt = SimpleDateFormat("hh:mm a", Locale.getDefault())
            "Reminders (${reminders.size}): " + reminders.take(4).joinToString("; ") {
                "${it.title} (${fmt.format(Date(it.triggerAtMillis))})"
            }
        }
        val unreadMsgs = RafelNotificationListenerService.getRecentMessages(limit = 3)
        val msgSummary = if (unreadMsgs.isEmpty()) {
            "Messages: Koi naya unread message nahi hai."
        } else {
            "Unread Messages (${unreadMsgs.size}): " + unreadMsgs.joinToString("; ") {
                "${it.senderName} (${it.platform.displayName}): ${it.previewText.take(45)}"
            }
        }
        val battery = readBatteryStatus()
        val network = readNetworkStatus()
        val isOnline = !network.contains("Offline", ignoreCase = true)
        val weatherHint = if (isOnline) {
            "Weather: Online — agar aaj ka mausam jaanna hai to Google Search se live weather bata sakti hoon."
        } else {
            "Weather: Offline mode — live weather check karne ke liye internet chahiye."
        }
        "DAILY_BRIEFING:\n- $calendarSummary\n- $reminderSummary\n- $msgSummary\n- $battery | $network\n- $weatherHint"
    }
}
