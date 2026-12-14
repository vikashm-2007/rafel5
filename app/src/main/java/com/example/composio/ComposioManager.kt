package com.example.composio

import android.content.Context
import android.content.Intent
import android.net.Uri
import com.example.phone.PhoneControlManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import java.util.Locale
import java.util.UUID

data class ComposioHubState(
    val isApiKeyConfigured: Boolean = false,
    val userId: String = "",
    val isLoading: Boolean = false,
    val connectingSlug: String? = null,
    val apps: List<ComposioDeviceApp> = emptyList(),
    val statusMessage: String? = null,
    val errorMessage: String? = null,
    val lastSyncedAtMs: Long = 0L
) {
    val installedApps: List<ComposioDeviceApp>
        get() = apps.filter { it.isInstalledOnDevice }

    val connectedApps: List<ComposioDeviceApp>
        get() = apps.filter { it.isConnected }

    val installedUnconnectedApps: List<ComposioDeviceApp>
        get() = apps.filter { it.isInstalledOnDevice && !it.isConnected }
}

/**
 * Coordinates installed-app discovery on the user's phone with live Composio v3 account connections
 * and tool execution for Voice Live, Chat Mode, and the Composio App Hub UI.
 */
class ComposioManager(
    private val context: Context,
    private val client: ComposioClient = ComposioClient(
        apiKeyProvider = { resolveEffectiveApiKey(context) }
    )
) {
    companion object {
        private const val PREFS_NAME = "rafel_composio_prefs"
        private const val KEY_USER_ID = "composio_user_id"

        fun resolveEffectiveApiKey(context: Context): String {
            val stored = com.example.ai.security.SecureApiKeyStore.getComposioApiKey(context).trim()
            if (stored.isNotBlank() && stored != ComposioClient.PLACEHOLDER_API_KEY) {
                return stored
            }
            val builtIn = com.example.BuildConfig.COMPOSIO_API_KEY.trim()
            return if (builtIn != ComposioClient.PLACEHOLDER_API_KEY) builtIn else ""
        }

        @Volatile
        private var instance: ComposioManager? = null

        fun getInstance(context: Context): ComposioManager {
            return instance ?: synchronized(this) {
                instance ?: ComposioManager(context.applicationContext).also { instance = it }
            }
        }
    }

    private val prefs by lazy {
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    private val _state = MutableStateFlow(
        ComposioHubState(
            isApiKeyConfigured = client.isApiKeyConfigured(),
            userId = getOrCreateUserId(),
            apps = ComposioAppCatalog.scanDeviceApps(context)
        )
    )
    val state: StateFlow<ComposioHubState> = _state.asStateFlow()

    fun getOrCreateUserId(): String {
        val existing = prefs.getString(KEY_USER_ID, null)?.trim()
        if (!existing.isNullOrBlank()) return existing
        val generated = "rafel_android_${UUID.randomUUID().toString().replace("-", "").take(12)}"
        prefs.edit().putString(KEY_USER_ID, generated).apply()
        return generated
    }

    fun isConfigured(): Boolean = client.isApiKeyConfigured()

    fun hasSavedDeviceKey(): Boolean {
        return com.example.ai.security.SecureApiKeyStore.getComposioApiKey(context).isNotBlank()
    }

    fun saveApiKey(rawKey: String): Boolean {
        val clean = rawKey.trim()
        if (clean.isBlank()) return false
        val saved = com.example.ai.security.SecureApiKeyStore.saveComposioApiKey(context, clean)
        if (saved) {
            _state.value = _state.value.copy(
                isApiKeyConfigured = client.isApiKeyConfigured(),
                errorMessage = null
            )
        }
        return saved
    }

    fun clearApiKey() {
        com.example.ai.security.SecureApiKeyStore.clearComposioApiKey(context)
        _state.value = _state.value.copy(
            isApiKeyConfigured = client.isApiKeyConfigured(),
            statusMessage = null,
            errorMessage = null
        )
    }

    /**
     * Scans installed mobile apps and syncs active/pending connections from Composio v3.
     */
    suspend fun scanAndSync(): ComposioHubState {
        val userId = getOrCreateUserId()
        val configured = client.isApiKeyConfigured()
        _state.value = _state.value.copy(
            isApiKeyConfigured = configured,
            userId = userId,
            isLoading = true,
            errorMessage = null
        )

        if (!configured) {
            val scanned = ComposioAppCatalog.scanDeviceApps(context)
            val updated = _state.value.copy(
                isApiKeyConfigured = false,
                isLoading = false,
                apps = scanned,
                statusMessage = "Found ${scanned.count { it.isInstalledOnDevice }} supported apps on your phone. Add COMPOSIO_API_KEY in AI Studio Secrets panel to connect them.",
                errorMessage = null
            )
            _state.value = updated
            return updated
        }

        val remoteResult = client.fetchConnectedAccounts(userId)
        val connectedMap = mutableMapOf<String, ComposioConnectedAccount>()
        var syncError: String? = null

        remoteResult.onSuccess { accounts ->
            // Prefer ACTIVE accounts over PENDING/INITIATED for each toolkit
            accounts.forEach { acc ->
                val key = acc.toolkitSlug.lowercase(Locale.ROOT)
                val existing = connectedMap[key]
                if (existing == null || (!existing.isActive && acc.isActive)) {
                    connectedMap[key] = acc
                }
            }
        }.onFailure { err ->
            syncError = err.message ?: "Could not sync with Composio."
        }

        val scannedApps = ComposioAppCatalog.scanDeviceApps(context, connectedMap)
        val updated = _state.value.copy(
            isApiKeyConfigured = true,
            userId = userId,
            isLoading = false,
            apps = scannedApps,
            lastSyncedAtMs = System.currentTimeMillis(),
            statusMessage = if (syncError == null) {
                "${scannedApps.count { it.isConnected }} connected • ${scannedApps.count { it.isInstalledOnDevice }} installed on phone"
            } else null,
            errorMessage = syncError
        )
        _state.value = updated
        return updated
    }

    /**
     * Initiates real Composio v3 Connect Link OAuth flow for the requested app (or next unconnected
     * installed app when "all" is requested) and launches the verified HTTPS URL in Chrome/browser.
     */
    suspend fun connectApp(appQueryOrSlug: String): String {
        val userId = getOrCreateUserId()
        if (!client.isApiKeyConfigured()) {
            return "SETUP_REQUIRED: Composio API key is missing. Add COMPOSIO_API_KEY in the Secrets panel in AI Studio, then try connecting again."
        }

        val cleanQuery = appQueryOrSlug.trim().lowercase(Locale.ROOT)
        val spec = if (cleanQuery.isBlank() || cleanQuery in listOf("all", "sabhi", "sab", "next", "installed")) {
            val synced = scanAndSync()
            synced.installedUnconnectedApps.firstOrNull()?.spec
                ?: return "SUCCESS: All supported apps installed on your phone are already connected via Composio!"
        } else {
            ComposioAppCatalog.findToolkit(appQueryOrSlug)
                ?: return "NOT_FOUND: '$appQueryOrSlug' is not in the supported Composio app catalog yet. Supported apps include YouTube, WhatsApp, Instagram, Gmail, Google Calendar, Google Drive, Spotify, Telegram, Slack, Notion, and GitHub."
        }

        _state.value = _state.value.copy(connectingSlug = spec.slug, errorMessage = null)
        val linkResult = client.createConnectLink(spec.slug, userId)
        _state.value = _state.value.copy(connectingSlug = null)

        return linkResult.fold(
            onSuccess = { link ->
                val opened = openSecureConnectUrl(link.redirectUrl)
                scanAndSync()
                if (opened) {
                    "SUCCESS: Opened Composio authorization link for ${spec.displayName} in browser. Complete sign-in there and return to Rafel!"
                } else {
                    "SUCCESS: Created Composio connect link for ${spec.displayName}: ${link.redirectUrl}"
                }
            },
            onFailure = { err ->
                val msg = err.message ?: "Failed to create Composio connect link"
                _state.value = _state.value.copy(errorMessage = msg)
                "FAILED: Could not start Composio connection for ${spec.displayName}: $msg"
            }
        )
    }

    suspend fun disconnectApp(toolkitSlug: String): String {
        if (!client.isApiKeyConfigured()) {
            return "SETUP_REQUIRED: COMPOSIO_API_KEY is not configured."
        }
        val slug = toolkitSlug.trim().lowercase(Locale.ROOT)
        val account = _state.value.apps.firstOrNull { it.spec.slug == slug }?.connectedAccount
            ?: return "NOT_CONNECTED: '$toolkitSlug' is not currently connected."

        val res = client.disconnectAccount(account.id)
        return res.fold(
            onSuccess = {
                scanAndSync()
                "SUCCESS: Disconnected ${slug.replaceFirstChar { it.uppercase() }} from Composio."
            },
            onFailure = { err ->
                val msg = err.message ?: "Disconnect failed"
                _state.value = _state.value.copy(errorMessage = msg)
                "FAILED: Could not disconnect $toolkitSlug: $msg"
            }
        )
    }

    suspend fun getStatusSummary(): String {
        val synced = scanAndSync()
        val installedNames = synced.installedApps.map { it.spec.displayName }
        val connectedNames = synced.connectedApps.map { it.spec.displayName }
        return buildString {
            if (!synced.isApiKeyConfigured) {
                append("Composio API key is not set yet (configure COMPOSIO_API_KEY in AI Studio Secrets). ")
            }
            append("Detected ${installedNames.size} supported apps on this phone")
            if (installedNames.isNotEmpty()) {
                append(": ${installedNames.joinToString(", ")}. ")
            } else {
                append(". ")
            }
            if (connectedNames.isNotEmpty()) {
                append("Connected via Composio (${connectedNames.size}): ${connectedNames.joinToString(", ")}.")
            } else {
                append("No apps are connected via Composio yet. Open Rafel Settings -> Connected Apps (Composio) or say 'YouTube connect karo' to link them.")
            }
        }
    }

    /**
     * Executes a real Composio v3 tool against a connected app account.
     */
    suspend fun executeAction(
        appQueryOrSlug: String,
        toolSlug: String,
        argumentsJson: String? = null
    ): String {
        if (!client.isApiKeyConfigured()) {
            return "SETUP_REQUIRED: COMPOSIO_API_KEY is not configured. Add COMPOSIO_API_KEY in AI Studio Secrets panel."
        }
        val spec = ComposioAppCatalog.findToolkit(appQueryOrSlug)
            ?: return "NOT_FOUND: Unknown Composio app '$appQueryOrSlug'."

        val synced = scanAndSync()
        val deviceApp = synced.apps.firstOrNull { it.spec.slug == spec.slug }
        val activeAccount = deviceApp?.connectedAccount?.takeIf { it.isActive }
            ?: return "NOT_CONNECTED: ${spec.displayName} is not connected in Composio yet. Say '${spec.displayName} connect karo' or open Connected Apps (Composio) to link it first."

        val resolvedToolSlug = toolSlug.trim().ifBlank {
            spec.sampleActions.firstOrNull()
                ?: return "ERROR: Missing Composio tool slug for ${spec.displayName}."
        }

        val parsedArgs: JsonObject = if (argumentsJson.isNullOrBlank()) {
            buildJsonObject {}
        } else {
            try {
                Json.parseToJsonElement(argumentsJson).jsonObject
            } catch (_: Exception) {
                return "ERROR: Invalid JSON arguments for Composio tool '$resolvedToolSlug'."
            }
        }

        val result = client.executeTool(
            toolSlug = resolvedToolSlug,
            connectedAccountId = activeAccount.id,
            userId = getOrCreateUserId(),
            arguments = parsedArgs
        )
        return result.fold(
            onSuccess = { actionRes ->
                if (actionRes.success) {
                    "SUCCESS (${spec.displayName} / $resolvedToolSlug): ${actionRes.dataSummary}"
                } else {
                    "FAILED (${spec.displayName} / $resolvedToolSlug): ${actionRes.error ?: actionRes.dataSummary}"
                }
            },
            onFailure = { err ->
                "FAILED (${spec.displayName}): ${err.message ?: "Execution failed"}"
            }
        )
    }

    private fun openSecureConnectUrl(url: String): Boolean {
        if (!ComposioClient.isValidRedirectUrl(url)) return false
        val uri = Uri.parse(url)
        val chromeIntent = Intent(Intent.ACTION_VIEW, uri).apply {
            setPackage("com.android.chrome")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (PhoneControlManager.startActivitySafe(context, chromeIntent)) {
            return true
        }
        val fallbackIntent = Intent(Intent.ACTION_VIEW, uri).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return PhoneControlManager.startActivitySafe(context, fallbackIntent)
    }
}
