package com.example.tools

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.MediaStore
import android.provider.Settings
import android.util.Log
import com.example.phone.PhoneControlManager
import java.util.Locale

sealed class AppLaunchResult {
    data class Success(val appName: String, val packageName: String, val message: String) : AppLaunchResult()
    data class AppNotInstalled(val appName: String, val suggestedPackage: String?, val message: String) : AppLaunchResult()
    data class NoLaunchIntent(val appName: String, val packageName: String, val message: String) : AppLaunchResult()
    data class SecurityRestriction(val appName: String, val message: String) : AppLaunchResult()
    data class Failure(val appName: String, val message: String) : AppLaunchResult()

    fun toAiResponse(): String = when (this) {
        is Success -> "SUCCESS: $message"
        is AppNotInstalled -> "NOT_INSTALLED: $message"
        is NoLaunchIntent -> "NO_LAUNCH_INTENT: $message"
        is SecurityRestriction -> "RESTRICTED: $message"
        is Failure -> "FAILED: $message"
    }
}

class AppLauncherTool(private val context: Context) {

    companion object {
        const val TAG = "RAFEL-DIAGNOSTIC"

        val KNOWN_PACKAGES: Map<String, List<String>> = mapOf(
            "whatsapp" to listOf("com.whatsapp", "com.whatsapp.w4b"),
            "wa" to listOf("com.whatsapp", "com.whatsapp.w4b"),
            "whats app" to listOf("com.whatsapp", "com.whatsapp.w4b"),
            "what s app" to listOf("com.whatsapp", "com.whatsapp.w4b"),
            "watsapp" to listOf("com.whatsapp", "com.whatsapp.w4b"),
            "whatsap" to listOf("com.whatsapp", "com.whatsapp.w4b"),
            "whatsapp business" to listOf("com.whatsapp.w4b", "com.whatsapp"),
            "व्हाट्सएप" to listOf("com.whatsapp", "com.whatsapp.w4b"),
            "व्हाट्सऐप" to listOf("com.whatsapp", "com.whatsapp.w4b"),
            "वॉट्सऐप" to listOf("com.whatsapp", "com.whatsapp.w4b"),
            "वॉट्सएप" to listOf("com.whatsapp", "com.whatsapp.w4b"),
            "वाट्सएप" to listOf("com.whatsapp", "com.whatsapp.w4b"),
            "वाट्सऐप" to listOf("com.whatsapp", "com.whatsapp.w4b"),
            "व्हाट्सअप" to listOf("com.whatsapp", "com.whatsapp.w4b"),
            "व्हाट्स ऐप" to listOf("com.whatsapp", "com.whatsapp.w4b"),
            "वॉट्स ऐप" to listOf("com.whatsapp", "com.whatsapp.w4b"),
            "व्हाट्स एप" to listOf("com.whatsapp", "com.whatsapp.w4b"),
            "व्हाट्सएप बिजनेस" to listOf("com.whatsapp.w4b", "com.whatsapp"),
            "व्हाट्सऐप बिजनेस" to listOf("com.whatsapp.w4b", "com.whatsapp"),

            "instagram" to listOf("com.instagram.android"),
            "insta" to listOf("com.instagram.android"),
            "ig" to listOf("com.instagram.android"),
            "इंस्टाग्राम" to listOf("com.instagram.android"),
            "इंस्टा" to listOf("com.instagram.android"),
            "इन्स्टा" to listOf("com.instagram.android"),

            "youtube" to listOf("com.google.android.youtube"),
            "you tube" to listOf("com.google.android.youtube"),
            "yt" to listOf("com.google.android.youtube"),
            "यू ट्यूब" to listOf("com.google.android.youtube"),
            "यूट्यूब" to listOf("com.google.android.youtube"),

            "telegram" to listOf("org.telegram.messenger", "org.thunderdog.challegram"),
            "टेलीग्राम" to listOf("org.telegram.messenger", "org.thunderdog.challegram"),

            "messenger" to listOf("com.facebook.orca", "com.facebook.mlite"),
            "मैसेंजर" to listOf("com.facebook.orca", "com.facebook.mlite"),

            "settings" to listOf("com.android.settings"),
            "setting" to listOf("com.android.settings"),
            "phone settings" to listOf("com.android.settings"),
            "device settings" to listOf("com.android.settings"),
            "सेटिंग्स" to listOf("com.android.settings"),
            "सेटिंग" to listOf("com.android.settings"),

            "phone" to listOf("com.google.android.dialer", "com.android.dialer", "com.samsung.android.dialer"),
            "dialer" to listOf("com.google.android.dialer", "com.android.dialer", "com.samsung.android.dialer"),
            "call" to listOf("com.google.android.dialer", "com.android.dialer"),
            "caller" to listOf("com.google.android.dialer", "com.android.dialer"),
            "phone app" to listOf("com.google.android.dialer", "com.android.dialer"),
            "फोन" to listOf("com.google.android.dialer", "com.android.dialer"),
            "फ़ोन" to listOf("com.google.android.dialer", "com.android.dialer"),
            "डायलर" to listOf("com.google.android.dialer", "com.android.dialer"),

            "camera" to listOf("com.google.android.GoogleCamera", "com.android.camera", "com.sec.android.app.camera"),
            "kamera" to listOf("com.google.android.GoogleCamera", "com.android.camera"),
            "कैमरा" to listOf("com.google.android.GoogleCamera", "com.android.camera"),

            "gallery" to listOf("com.google.android.apps.photos", "com.android.gallery3d", "com.sec.android.gallery3d"),
            "photos" to listOf("com.google.android.apps.photos", "com.android.gallery3d"),
            "गैलरी" to listOf("com.google.android.apps.photos", "com.android.gallery3d"),
            "फोटो" to listOf("com.google.android.apps.photos", "com.android.gallery3d"),
            "फ़ोटो" to listOf("com.google.android.apps.photos", "com.android.gallery3d"),

            "maps" to listOf("com.google.android.apps.maps"),
            "map" to listOf("com.google.android.apps.maps"),
            "मैप" to listOf("com.google.android.apps.maps"),
            "मैप्स" to listOf("com.google.android.apps.maps"),
            "google maps" to listOf("com.google.android.apps.maps"),
            "गूगल मैप्स" to listOf("com.google.android.apps.maps"),

            "chrome" to listOf("com.android.chrome"),
            "browser" to listOf("com.android.chrome"),
            "क्रोम" to listOf("com.android.chrome"),

            "gmail" to listOf("com.google.android.gm"),
            "email" to listOf("com.google.android.gm"),
            "जीमेल" to listOf("com.google.android.gm"),

            "spotify" to listOf("com.spotify.music"),
            "स्पॉटिफाई" to listOf("com.spotify.music"),

            "amazon" to listOf("in.amazon.mShop.android.shopping", "com.amazon.mShop.android.shopping"),
            "अमेज़न" to listOf("in.amazon.mShop.android.shopping", "com.amazon.mShop.android.shopping"),
            "अमेजन" to listOf("in.amazon.mShop.android.shopping", "com.amazon.mShop.android.shopping"),

            "flipkart" to listOf("com.flipkart.android"),
            "फ्लिपकार्ट" to listOf("com.flipkart.android")
        )

        fun normalizeName(raw: String): String {
            val trimmed = raw.trim().lowercase(Locale.ROOT)
            // Preserve explicit Android package names (e.g., com.whatsapp) verbatim
            if (trimmed.contains(".") && !trimmed.contains(" ") && Regex("^[a-z0-9_.]+$").matches(trimmed)) {
                return trimmed
            }
            return trimmed
                .replace("'", " ")
                .replace("’", " ")
                .replace(Regex("[?!।,;:\"`~]+"), " ")
                .replace(Regex("(?i)\\bwhat\\s+s\\s+app\\b"), "whatsapp")
                .replace(Regex("(?i)\\bwhats\\s+app\\b"), "whatsapp")
                .replace("व्हाट्स ऐप", "व्हाट्सऐप")
                .replace("वॉट्स ऐप", "व्हाट्सऐप")
                .replace("व्हाट्स एप", "व्हाट्सऐप")
                .replace(Regex("(?i)\\b(?:please|pls|plz|bro|bhai|yaar|jara|zara|mera|meri|my|the|ko|na)\\b"), " ")
                .replace(Regex("(?i)\\b(?:app|application)\\b"), " ")
                .replace(Regex("(?i)\\b(?:open kar do|open karo|open|launch karo|launch|start karo|start|khol do na|khol do|khol dena|khol ke do|khol kar dikhao|kholo na|kholo|khol|chalu kar do|chalu karo|chala do|chalao|dikhao)\\b"), " ")
                .replace("खोल दो ना", " ")
                .replace("खोल कर दिखाओ", " ")
                .replace("खोल के दो", " ")
                .replace("खोल देना", " ")
                .replace("खोल दो", " ")
                .replace("खोलो ना", " ")
                .replace("खोलिए", " ")
                .replace("खोलो", " ")
                .replace("खोल", " ")
                .replace("ओपन कर दो", " ")
                .replace("ओपन करो", " ")
                .replace("ओपन", " ")
                .replace("चालू कर दो", " ")
                .replace("चालू करो", " ")
                .replace("चला दो", " ")
                .replace("चलाओ", " ")
                .replace("लॉन्च करो", " ")
                .replace("शुरू करो", " ")
                .replace("दिखाओ", " ")
                .replace(Regex("(?:^|\\s)कर दो(?:\\s|$)"), " ")
                .replace(Regex("(?:^|\\s)(?:करो|ऐप|एप|प्लीज|जरा|ज़रा|मेरा|मेरी|भाई|यार|को|ना)(?:\\s|$)"), " ")
                .replace(Regex("(?:^|\\s)(?:करो|ऐप|एप|प्लीज|जरा|ज़रा|मेरा|मेरी|भाई|यार|को|ना)(?:\\s|$)"), " ")
                .replace(Regex("\\s+"), " ")
                .trim()
        }

        fun getCanonicalName(cleanName: String, fallback: String): String {
            return when (cleanName) {
                "whatsapp", "wa", "whats app", "what s app", "watsapp", "whatsap", "whatsapp business",
                "व्हाट्सएप", "व्हाट्सऐप", "वॉट्सऐप", "वॉट्सएप", "वाट्सएप", "वाट्सऐप",
                "व्हाट्सअप", "व्हाट्स ऐप", "वॉट्स ऐप", "व्हाट्स एप",
                "व्हाट्सएप बिजनेस", "व्हाट्सऐप बिजनेस", "com.whatsapp", "com.whatsapp.w4b" -> "WhatsApp"
                "instagram", "insta", "ig", "इंस्टाग्राम", "इंस्टा", "इन्स्टा", "com.instagram.android" -> "Instagram"
                "youtube", "you tube", "yt", "यू ट्यूब", "यूट्यूब", "com.google.android.youtube" -> "YouTube"
                "telegram", "टेलीग्राम", "org.telegram.messenger" -> "Telegram"
                "messenger", "मैसेंजर", "com.facebook.orca" -> "Messenger"
                "settings", "setting", "phone settings", "device settings", "सेटिंग्स", "सेटिंग" -> "Settings"
                "phone", "dialer", "call", "caller", "phone app", "calling app", "फोन", "फ़ोन", "डायलर" -> "Phone"
                "camera", "kamera", "कैमरा" -> "Camera"
                "gallery", "photos", "गैलरी", "फोटो", "फ़ोटो" -> "Gallery"
                "chrome", "browser", "क्रोम", "com.android.chrome" -> "Chrome"
                "maps", "map", "मैप", "मैप्स", "google maps", "गूगल मैप्स" -> "Maps"
                "gmail", "email", "जीमेल", "com.google.android.gm" -> "Gmail"
                "spotify", "स्पॉटिफाई", "com.spotify.music" -> "Spotify"
                "amazon", "अमेज़न", "अमेजन" -> "Amazon"
                "flipkart", "फ्लिपकार्ट" -> "Flipkart"
                else -> fallback.trim().replaceFirstChar { it.uppercase() }
            }
        }
    }

    /**
     * Resolves a launch Intent for a package using getLaunchIntentForPackage first,
     * then falling back to querying ACTION_MAIN + CATEGORY_LAUNCHER activities (more reliable
     * across OEM ROMs, cloned apps, and Android 11+ package visibility).
     */
    internal fun resolveLaunchIntentForPackage(pm: PackageManager, pkg: String): Intent? {
        try {
            val direct = pm.getLaunchIntentForPackage(pkg)
            if (direct != null) return direct
        } catch (_: Exception) {
            // Fall through to queryIntentActivities fallback
        }

        return try {
            val mainIntent = Intent(Intent.ACTION_MAIN).apply {
                addCategory(Intent.CATEGORY_LAUNCHER)
                setPackage(pkg)
            }
            val matches = pm.queryIntentActivities(mainIntent, 0)
            val resolved = matches.firstOrNull()?.activityInfo ?: return null
            Intent(Intent.ACTION_MAIN).apply {
                addCategory(Intent.CATEGORY_LAUNCHER)
                component = ComponentName(resolved.packageName, resolved.name)
            }
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Resolves app name to target package name without launching.
     */
    fun resolvePackage(requestedName: String): String? {
        val clean = normalizeName(requestedName)
        if (clean.contains(".") && !clean.contains(" ")) {
            return clean
        }
        val candidate = KNOWN_PACKAGES[clean]?.firstOrNull()
        if (candidate != null) return candidate

        val pm = context.packageManager

        // 1. Check launcher activities first (works with <queries> MAIN/LAUNCHER on Android 11+)
        try {
            val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            val activities = pm.queryIntentActivities(launcherIntent, 0)
            for (info in activities) {
                val label = info.loadLabel(pm).toString().lowercase(Locale.ROOT)
                if (label == clean || label.contains(clean) || (label.length >= 3 && clean.contains(label))) {
                    return info.activityInfo.packageName
                }
            }
        } catch (_: Exception) {}

        // 2. Fallback to installed applications list
        return try {
            val installed = pm.getInstalledApplications(PackageManager.GET_META_DATA)
            for (app in installed) {
                val label = pm.getApplicationLabel(app).toString().lowercase(Locale.ROOT)
                if (label == clean || label.contains(clean) || (label.length >= 3 && clean.contains(label))) {
                    return app.packageName
                }
            }
            null
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Resolves and launches an application safely from any coroutine context.
     */
    suspend fun launchApp(requestedName: String): AppLaunchResult {
        val cleanName = normalizeName(requestedName)
        val canonicalName = getCanonicalName(cleanName, requestedName)
        Log.i(TAG, "APP_LAUNCH_REQUEST: appName='$requestedName' (normalized='$cleanName', canonical='$canonicalName')")

        if (cleanName.isBlank()) {
            return AppLaunchResult.Failure(
                appName = requestedName,
                message = "No application name was provided."
            )
        }

        // 1. System Settings intent
        if (cleanName in listOf("settings", "setting", "phone settings", "device settings", "सेटिंग्स", "सेटिंग")) {
            val settingsIntent = Intent(Settings.ACTION_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            Log.i(TAG, "APP_RESOLVED: appName='$requestedName' -> package='com.android.settings'")
            return launchSystemIntent(settingsIntent, "Settings", "com.android.settings")
        }

        // 2. Phone / Dialer intent
        if (cleanName in listOf("phone", "dialer", "call", "caller", "phone app", "calling app", "फोन", "फ़ोन", "डायलर")) {
            val dialIntent = Intent(Intent.ACTION_DIAL).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            Log.i(TAG, "APP_RESOLVED: appName='$requestedName' -> package='com.android.dialer'")
            return launchSystemIntent(dialIntent, "Phone", "com.android.dialer")
        }

        // 3. Camera intent
        if (cleanName in listOf("camera", "kamera", "कैमरा")) {
            val camIntent = Intent(MediaStore.ACTION_IMAGE_CAPTURE).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (camIntent.resolveActivity(context.packageManager) != null) {
                Log.i(TAG, "APP_RESOLVED: appName='$requestedName' -> package='camera'")
                return launchSystemIntent(camIntent, "Camera", "camera")
            }
        }

        val pm = context.packageManager

        // 4. Known aliases lookup (direct launch intent + ACTION_MAIN/LAUNCHER fallback)
        val candidates = KNOWN_PACKAGES[cleanName]
            ?: KNOWN_PACKAGES[canonicalName.lowercase(Locale.ROOT)]
            ?: emptyList()
        for (pkg in candidates) {
            val launchIntent = resolveLaunchIntentForPackage(pm, pkg)
            if (launchIntent != null) {
                Log.i(TAG, "APP_RESOLVED: appName='$requestedName' -> package='$pkg'")
                return tryLaunchIntent(launchIntent, canonicalName, pkg)
            }
        }

        // 5. Direct package name given (e.g. "com.whatsapp")
        if (cleanName.contains(".") && !cleanName.contains(" ")) {
            val launchIntent = resolveLaunchIntentForPackage(pm, cleanName)
            if (launchIntent != null) {
                Log.i(TAG, "APP_RESOLVED: appName='$requestedName' -> package='$cleanName'")
                return tryLaunchIntent(launchIntent, canonicalName, cleanName)
            }
        }

        // 6. Launcher activities scan (Android 11+ <queries> MAIN/LAUNCHER compatible!)
        val launcherMatches = try {
            val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            pm.queryIntentActivities(launcherIntent, 0)
        } catch (_: Exception) {
            emptyList()
        }

        val canonicalLower = canonicalName.lowercase(Locale.ROOT)
        for (resolveInfo in launcherMatches) {
            val label = resolveInfo.loadLabel(pm).toString()
            val labelLower = label.lowercase(Locale.ROOT)
            val pkg = resolveInfo.activityInfo.packageName
            if (labelLower == cleanName ||
                labelLower == canonicalLower ||
                labelLower.contains(cleanName) ||
                labelLower.contains(canonicalLower) ||
                (labelLower.length >= 3 && cleanName.contains(labelLower))
            ) {
                Log.i(TAG, "APP_RESOLVED_LAUNCHER: appName='$requestedName' -> package='$pkg' (label='$label')")
                val explicitIntent = resolveLaunchIntentForPackage(pm, pkg)
                    ?: Intent(Intent.ACTION_MAIN).apply {
                        addCategory(Intent.CATEGORY_LAUNCHER)
                        component = ComponentName(pkg, resolveInfo.activityInfo.name)
                    }
                return tryLaunchIntent(explicitIntent, label.ifBlank { canonicalName }, pkg)
            }
        }

        // 7. Installed apps scanning fallback
        val installedApps = try {
            pm.getInstalledApplications(PackageManager.GET_META_DATA)
        } catch (_: Exception) {
            emptyList()
        }

        var matchedPkg: String? = null
        var matchedLabel: String? = null

        for (appInfo in installedApps) {
            val label = pm.getApplicationLabel(appInfo).toString().lowercase(Locale.ROOT)
            if (label == cleanName ||
                label == canonicalLower ||
                label.contains(cleanName) ||
                label.contains(canonicalLower) ||
                (label.length >= 3 && cleanName.contains(label))
            ) {
                matchedPkg = appInfo.packageName
                matchedLabel = pm.getApplicationLabel(appInfo).toString()
                break
            }
        }

        if (matchedPkg != null) {
            Log.i(TAG, "APP_RESOLVED: appName='$requestedName' -> package='$matchedPkg' (label='$matchedLabel')")
            val launchIntent = resolveLaunchIntentForPackage(pm, matchedPkg)
            if (launchIntent != null) {
                return tryLaunchIntent(launchIntent, matchedLabel ?: canonicalName, matchedPkg)
            } else {
                Log.e(TAG, "APP_LAUNCH_FAILED: appName='$requestedName', reason='No launch intent for package $matchedPkg'")
                return AppLaunchResult.NoLaunchIntent(
                    appName = matchedLabel ?: canonicalName,
                    packageName = matchedPkg,
                    message = "App '${matchedLabel ?: canonicalName}' is installed, but it does not have a default launchable activity."
                )
            }
        }

        // 8. WhatsApp URI handler fallback (handles dual-app / OEM cloned WhatsApp profiles)
        if (canonicalName.equals("WhatsApp", ignoreCase = true)) {
            val waUriIntent = Intent(Intent.ACTION_VIEW, Uri.parse("whatsapp://")).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (waUriIntent.resolveActivity(pm) != null) {
                val resolvedPkg = waUriIntent.resolveActivity(pm)?.packageName ?: "com.whatsapp"
                Log.i(TAG, "APP_RESOLVED_URI: appName='$requestedName' -> whatsapp:// ($resolvedPkg)")
                return tryLaunchIntent(waUriIntent, "WhatsApp", resolvedPkg)
            }
        }

        // 9. App not installed
        val suggestedPkg = candidates.firstOrNull()
        Log.e(TAG, "APP_LAUNCH_FAILED: appName='$requestedName', reason='App not installed'")
        return AppLaunchResult.AppNotInstalled(
            appName = canonicalName,
            suggestedPackage = suggestedPkg,
            message = "App '$canonicalName' is not installed on this device. You can download it from Google Play Store."
        )
    }

    private fun tryLaunchIntent(intent: Intent, appName: String, packageName: String): AppLaunchResult {
        return try {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
            val launched = PhoneControlManager.startActivitySafe(context, intent)
            if (launched) {
                Log.i(TAG, "APP_LAUNCH_SUCCESS: appName='$appName', package='$packageName'")
                AppLaunchResult.Success(
                    appName = appName,
                    packageName = packageName,
                    message = "Opened $appName successfully."
                )
            } else {
                Log.e(TAG, "APP_LAUNCH_FAILED: appName='$appName', reason='startActivitySafe returned false for $packageName'")
                AppLaunchResult.Failure(
                    appName = appName,
                    message = "Android blocked or could not launch $appName. Please ensure Rafel has 'Display over other apps' or open $appName once manually."
                )
            }
        } catch (e: SecurityException) {
            Log.e(TAG, "APP_LAUNCH_FAILED: appName='$appName', reason='Security restriction: ${e.message}'")
            AppLaunchResult.SecurityRestriction(
                appName = appName,
                message = "Permission or security restriction prevented opening $appName: ${e.message}"
            )
        } catch (e: Exception) {
            Log.e(TAG, "APP_LAUNCH_FAILED: appName='$appName', reason='${e.message}'")
            AppLaunchResult.Failure(
                appName = appName,
                message = "Failed to launch $appName: ${e.message}"
            )
        }
    }

    private fun launchSystemIntent(intent: Intent, appName: String, fallbackPackage: String): AppLaunchResult {
        return try {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
            val launched = PhoneControlManager.startActivitySafe(context, intent)
            if (launched) {
                Log.i(TAG, "APP_LAUNCH_SUCCESS: appName='$appName', package='$fallbackPackage'")
                AppLaunchResult.Success(
                    appName = appName,
                    packageName = fallbackPackage,
                    message = "Opened $appName successfully."
                )
            } else {
                Log.e(TAG, "APP_LAUNCH_FAILED: appName='$appName', reason='startActivitySafe returned false'")
                AppLaunchResult.Failure(
                    appName = appName,
                    message = "Failed to open $appName."
                )
            }
        } catch (e: Exception) {
            Log.e(TAG, "APP_LAUNCH_FAILED: appName='$appName', reason='${e.message}'")
            AppLaunchResult.Failure(
                appName = appName,
                message = "Failed to open $appName: ${e.message}"
            )
        }
    }

    /**
     * Deep-link actions into Amazon, Flipkart, Spotify, Google Maps, or web/Play Store fallback.
     */
    fun deepLinkAction(app: String, action: String = "search", query: String): String {
        val normApp = normalizeName(app)
        val cleanQuery = query.trim()
        if (cleanQuery.isBlank()) {
            return "ERROR: Missing query for deep-link action in '$app'."
        }
        val encoded = Uri.encode(cleanQuery)
        val pm = context.packageManager

        return when {
            normApp.contains("amazon") || normApp.contains("अमेज़न") || normApp.contains("अमेजन") -> {
                val url = "https://www.amazon.in/s?k=$encoded"
                val pkg = listOf("in.amazon.mShop.android.shopping", "com.amazon.mShop.android.shopping")
                    .firstOrNull { resolveLaunchIntentForPackage(pm, it) != null }
                launchDeepLinkUri(
                    uriString = url,
                    preferredPackage = pkg,
                    fallbackPlayStorePkg = "in.amazon.mShop.android.shopping",
                    displayLabel = "Amazon search for '$cleanQuery'"
                )
            }

            normApp.contains("flipkart") || normApp.contains("फ्लिपकार्ट") -> {
                val url = "https://www.flipkart.com/search?q=$encoded"
                val pkg = if (resolveLaunchIntentForPackage(pm, "com.flipkart.android") != null) "com.flipkart.android" else null
                launchDeepLinkUri(
                    uriString = url,
                    preferredPackage = pkg,
                    fallbackPlayStorePkg = "com.flipkart.android",
                    displayLabel = "Flipkart search for '$cleanQuery'"
                )
            }

            normApp.contains("spotify") || normApp.contains("स्पॉटिफाई") -> {
                val spotifyPkg = "com.spotify.music"
                val hasSpotify = resolveLaunchIntentForPackage(pm, spotifyPkg) != null
                if (hasSpotify) {
                    val searchAction = if (action.equals("play", ignoreCase = true)) {
                        MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH
                    } else {
                        Intent.ACTION_VIEW
                    }
                    val intent = if (searchAction == MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH) {
                        Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH).apply {
                            setPackage(spotifyPkg)
                            putExtra(MediaStore.EXTRA_MEDIA_FOCUS, "vnd.android.cursor.item/*")
                            putExtra(android.app.SearchManager.QUERY, cleanQuery)
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                    } else {
                        Intent(Intent.ACTION_VIEW, Uri.parse("spotify:search:$encoded")).apply {
                            setPackage(spotifyPkg)
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                    }
                    if (PhoneControlManager.startActivitySafe(context, intent)) {
                        return "SUCCESS: Opened Spotify for '$cleanQuery'."
                    }
                }
                launchDeepLinkUri(
                    uriString = "https://open.spotify.com/search/$encoded",
                    preferredPackage = if (hasSpotify) spotifyPkg else null,
                    fallbackPlayStorePkg = spotifyPkg,
                    displayLabel = "Spotify search for '$cleanQuery'"
                )
            }

            normApp.contains("map") || normApp.contains("maps") || normApp.contains("मैप") -> {
                val geoIntent = Intent(
                    Intent.ACTION_VIEW,
                    Uri.parse("geo:0,0?q=$encoded")
                ).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    if (resolveLaunchIntentForPackage(pm, "com.google.android.apps.maps") != null) {
                        setPackage("com.google.android.apps.maps")
                    }
                }
                if (PhoneControlManager.startActivitySafe(context, geoIntent)) {
                    "SUCCESS: Opened Google Maps search for '$cleanQuery'."
                } else {
                    launchDeepLinkUri(
                        uriString = "https://www.google.com/maps/search/?api=1&query=$encoded",
                        preferredPackage = null,
                        fallbackPlayStorePkg = "com.google.android.apps.maps",
                        displayLabel = "Maps search for '$cleanQuery'"
                    )
                }
            }

            else -> {
                val url = "https://www.google.com/search?q=$encoded+${Uri.encode(normApp)}"
                launchDeepLinkUri(
                    uriString = url,
                    preferredPackage = null,
                    fallbackPlayStorePkg = null,
                    displayLabel = "$app search for '$cleanQuery'"
                )
            }
        }
    }

    private fun launchDeepLinkUri(
        uriString: String,
        preferredPackage: String?,
        fallbackPlayStorePkg: String?,
        displayLabel: String
    ): String {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(uriString)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (!preferredPackage.isNullOrBlank()) {
                setPackage(preferredPackage)
            }
        }
        if (PhoneControlManager.startActivitySafe(context, intent)) {
            return "SUCCESS: Opened $displayLabel."
        }
        if (!preferredPackage.isNullOrBlank()) {
            val browserIntent = Intent(Intent.ACTION_VIEW, Uri.parse(uriString)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (PhoneControlManager.startActivitySafe(context, browserIntent)) {
                return "SUCCESS: Opened $displayLabel in browser."
            }
        }
        if (!fallbackPlayStorePkg.isNullOrBlank()) {
            val marketIntent = Intent(
                Intent.ACTION_VIEW,
                Uri.parse("market://details?id=$fallbackPlayStorePkg")
            ).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (PhoneControlManager.startActivitySafe(context, marketIntent)) {
                return "NOT_INSTALLED: Opened Play Store for $fallbackPlayStorePkg."
            }
        }
        return "FAILED: Could not open $displayLabel."
    }
}
