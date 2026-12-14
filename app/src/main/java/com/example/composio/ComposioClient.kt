package com.example.composio

import com.example.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.URI
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.TimeUnit

data class ComposioConnectLinkResult(
    val toolkitSlug: String,
    val redirectUrl: String,
    val connectedAccountId: String?,
    val expiresAt: String?
)

data class ComposioToolInfo(
    val slug: String,
    val name: String,
    val description: String
)

data class ComposioActionResult(
    val success: Boolean,
    val dataSummary: String,
    val error: String? = null
)

/**
 * Real Composio REST API v3 client using OkHttp and kotlinx.serialization.
 * Reads COMPOSIO_API_KEY exclusively from BuildConfig (configured via AI Studio Secrets panel).
 */
class ComposioClient(
    private val baseUrl: String = DEFAULT_BASE_URL,
    private val apiKeyProvider: () -> String = { BuildConfig.COMPOSIO_API_KEY },
    private val httpClient: OkHttpClient = defaultHttpClient()
) {
    companion object {
        const val DEFAULT_BASE_URL = "https://backend.composio.dev/api/v3"
        const val PLACEHOLDER_API_KEY = "COMPOSIO_API_KEY_DEFAULT_VALUE"
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private val jsonParser = Json { ignoreUnknownKeys = true; isLenient = true }

        private fun defaultHttpClient(): OkHttpClient {
            return OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(25, TimeUnit.SECONDS)
                .writeTimeout(15, TimeUnit.SECONDS)
                .build()
        }

        /**
         * Validates that an external Composio OAuth redirect URL is strictly HTTPS
         * and does not target loopback or private/link-local addresses.
         */
        fun isValidRedirectUrl(url: String?): Boolean {
            if (url.isNullOrBlank()) return false
            val trimmed = url.trim()
            return try {
                val uri = URI(trimmed)
                val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return false
                if (scheme != "https") return false
                if (!uri.userInfo.isNullOrEmpty()) return false
                val host = uri.host?.lowercase(Locale.ROOT) ?: return false
                val cleanHost = host.removePrefix("[").removeSuffix("]")
                if (cleanHost.isBlank() || cleanHost == "localhost" || cleanHost == "::1" ||
                    cleanHost == "0.0.0.0" || cleanHost.endsWith(".local") ||
                    cleanHost.startsWith("fe80:") || cleanHost.startsWith("fc") && cleanHost.contains(":") ||
                    cleanHost.startsWith("fd") && cleanHost.contains(":")
                ) {
                    return false
                }
                if (cleanHost.startsWith("127.") || cleanHost.startsWith("10.") || cleanHost.startsWith("169.254.") ||
                    cleanHost.startsWith("192.168.") || Regex("^172\\.(1[6-9]|2[0-9]|3[0-1])\\.").containsMatchIn(cleanHost)
                ) {
                    return false
                }
                true
            } catch (_: Exception) {
                false
            }
        }
    }

    fun isApiKeyConfigured(): Boolean {
        val key = apiKeyProvider().trim()
        return key.isNotBlank() && key != PLACEHOLDER_API_KEY
    }

    private fun requireApiKey(): String {
        val key = apiKeyProvider().trim()
        if (key.isBlank() || key == PLACEHOLDER_API_KEY) {
            throw IllegalStateException("COMPOSIO_API_KEY is not configured. Add COMPOSIO_API_KEY in the Secrets panel in AI Studio.")
        }
        return key
    }

    private fun normalizedBaseUrl(): String = baseUrl.trimEnd('/')

    private fun urlEncode(value: String): String = URLEncoder.encode(value, "UTF-8")

    suspend fun fetchConnectedAccounts(
        userId: String,
        toolkitSlug: String? = null
    ): Result<List<ComposioConnectedAccount>> = withContext(Dispatchers.IO) {
        runCatching {
            val apiKey = requireApiKey()
            val query = buildString {
                append("user_ids=").append(urlEncode(userId))
                if (!toolkitSlug.isNullOrBlank()) {
                    append("&toolkit_slugs=").append(urlEncode(toolkitSlug.lowercase(Locale.ROOT)))
                }
            }
            val request = Request.Builder()
                .url("${normalizedBaseUrl()}/connected_accounts?$query")
                .header("x-api-key", apiKey)
                .header("Accept", "application/json")
                .get()
                .build()

            val root = executeJsonRequest(request)
            val items = extractItemsArray(root)
            items.mapNotNull { elem ->
                val obj = elem as? JsonObject ?: return@mapNotNull null
                val id = obj["id"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                val status = obj["status"]?.jsonPrimitive?.content ?: "UNKNOWN"
                val slug = obj["toolkit"]?.jsonObject?.get("slug")?.jsonPrimitive?.content
                    ?: obj["toolkit_slug"]?.jsonPrimitive?.content
                    ?: obj["appName"]?.jsonPrimitive?.content
                    ?: return@mapNotNull null
                val authConfigId = obj["auth_config"]?.jsonObject?.get("id")?.jsonPrimitive?.content
                    ?: obj["auth_config_id"]?.jsonPrimitive?.content
                ComposioConnectedAccount(
                    id = id,
                    toolkitSlug = slug.lowercase(Locale.ROOT),
                    status = status.uppercase(Locale.ROOT),
                    authConfigId = authConfigId
                )
            }
        }
    }

    private fun findExistingAuthConfigId(apiKey: String, slug: String): String? {
        val listRequest = Request.Builder()
            .url("${normalizedBaseUrl()}/auth_configs?toolkit_slug=${urlEncode(slug)}")
            .header("x-api-key", apiKey)
            .header("Accept", "application/json")
            .get()
            .build()

        return runCatching {
            val root = executeJsonRequest(listRequest)
            val items = extractItemsArray(root)
            items.firstNotNullOfOrNull { elem ->
                val obj = elem as? JsonObject ?: return@firstNotNullOfOrNull null
                val itemSlug = obj["toolkit"]?.jsonObject?.get("slug")?.jsonPrimitive?.content
                    ?: obj["toolkit_slug"]?.jsonPrimitive?.content
                if (itemSlug != null && !itemSlug.equals(slug, ignoreCase = true)) {
                    return@firstNotNullOfOrNull null
                }
                obj["id"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }
            }
        }.getOrNull()
    }

    private fun createManagedAuthConfigId(apiKey: String, slug: String): String {
        val payload = buildJsonObject {
            putJsonObject("toolkit") {
                put("slug", slug)
            }
            putJsonObject("auth_config") {
                put("type", "use_composio_managed_auth")
            }
        }
        val createRequest = Request.Builder()
            .url("${normalizedBaseUrl()}/auth_configs")
            .header("x-api-key", apiKey)
            .header("Accept", "application/json")
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
            .build()

        val createdRoot = executeJsonRequest(createRequest)
        return createdRoot["auth_config"]?.jsonObject?.get("id")?.jsonPrimitive?.content
            ?: createdRoot["id"]?.jsonPrimitive?.content
            ?: throw IllegalStateException("Composio did not return an auth_config id for '$slug'.")
    }

    suspend fun findOrCreateAuthConfig(toolkitSlug: String): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val apiKey = requireApiKey()
            val slug = toolkitSlug.trim().lowercase(Locale.ROOT)
            findExistingAuthConfigId(apiKey, slug) ?: createManagedAuthConfigId(apiKey, slug)
        }
    }

    private fun linkWithAuthConfig(
        apiKey: String,
        slug: String,
        authConfigId: String,
        userId: String
    ): ComposioConnectLinkResult {
        val payload = buildJsonObject {
            put("auth_config_id", authConfigId)
            put("user_id", userId)
        }
        val request = Request.Builder()
            .url("${normalizedBaseUrl()}/connected_accounts/link")
            .header("x-api-key", apiKey)
            .header("Accept", "application/json")
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
            .build()

        val root = executeJsonRequest(request)
        return parseConnectLinkResponse(slug, root)
    }

    /**
     * Uses Composio v3 Tool Router Sessions (`POST /tool_router/session` + `POST /tool_router/session/{id}/link`)
     * so standard project API keys without `auth_configs` write access can still link toolkits seamlessly.
     */
    private fun createToolRouterSessionLink(
        apiKey: String,
        slug: String,
        userId: String
    ): ComposioConnectLinkResult {
        val sessionPayload = buildJsonObject {
            put("user_id", userId)
        }
        val sessionRequest = Request.Builder()
            .url("${normalizedBaseUrl()}/tool_router/session")
            .header("x-api-key", apiKey)
            .header("Accept", "application/json")
            .post(sessionPayload.toString().toRequestBody(JSON_MEDIA_TYPE))
            .build()

        val sessionRoot = executeJsonRequest(sessionRequest)
        val sessionId = sessionRoot["session_id"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }
            ?: sessionRoot["id"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }
            ?: throw IllegalStateException("Composio session did not return a session_id.")

        val linkPayload = buildJsonObject {
            put("toolkit", slug)
        }
        val linkRequest = Request.Builder()
            .url("${normalizedBaseUrl()}/tool_router/session/${urlEncode(sessionId)}/link")
            .header("x-api-key", apiKey)
            .header("Accept", "application/json")
            .post(linkPayload.toString().toRequestBody(JSON_MEDIA_TYPE))
            .build()

        val linkRoot = executeJsonRequest(linkRequest)
        return parseConnectLinkResponse(slug, linkRoot)
    }

    private fun parseConnectLinkResponse(slug: String, root: JsonObject): ComposioConnectLinkResult {
        val redirectUrl = root["redirect_url"]?.jsonPrimitive?.content
            ?: root["redirectUrl"]?.jsonPrimitive?.content
            ?: root["link_url"]?.jsonPrimitive?.content
            ?: throw IllegalStateException("Composio did not return a redirect_url for '$slug'.")
        if (!isValidRedirectUrl(redirectUrl)) {
            throw SecurityException("Rejected unsafe redirect URL returned for '$slug'.")
        }
        val connectedAccountId = root["connected_account_id"]?.jsonPrimitive?.content
            ?: root["connectedAccountId"]?.jsonPrimitive?.content
            ?: root["id"]?.jsonPrimitive?.content
        val expiresAt = root["expires_at"]?.jsonPrimitive?.content

        return ComposioConnectLinkResult(
            toolkitSlug = slug,
            redirectUrl = redirectUrl,
            connectedAccountId = connectedAccountId,
            expiresAt = expiresAt
        )
    }

    suspend fun createConnectLink(
        toolkitSlug: String,
        userId: String
    ): Result<ComposioConnectLinkResult> = withContext(Dispatchers.IO) {
        runCatching {
            val apiKey = requireApiKey()
            val slug = toolkitSlug.trim().lowercase(Locale.ROOT)

            // Tier 1: Use an already configured Auth Config (only requires read access to auth_configs)
            val existingAuthConfigId = findExistingAuthConfigId(apiKey, slug)
            if (!existingAuthConfigId.isNullOrBlank()) {
                return@runCatching linkWithAuthConfig(apiKey, slug, existingAuthConfigId, userId)
            }

            // Tier 2: Try Tool Router Session Link (works with Composio-managed auth without auth_configs write permission)
            val sessionAttempt = runCatching {
                createToolRouterSessionLink(apiKey, slug, userId)
            }
            if (sessionAttempt.isSuccess) {
                return@runCatching sessionAttempt.getOrThrow()
            }

            // Tier 3: Fall back to creating a managed Auth Config (for full-access API keys)
            try {
                val createdAuthConfigId = createManagedAuthConfigId(apiKey, slug)
                linkWithAuthConfig(apiKey, slug, createdAuthConfigId, userId)
            } catch (e: Exception) {
                val msg = e.message.orEmpty()
                if (msg.contains("403") || msg.contains("InsufficientPermissions", ignoreCase = true)) {
                    throw IllegalStateException(
                        "Is Composio API key mein full permissions nahi hain (auth_configs write access missing). " +
                            "Composio Dashboard -> Settings -> API Keys mein Full-Access key banakar yahan 'Change' par save karo, " +
                            "ya Dashboard -> Auth Configs mein '${slug}' add kar do."
                    )
                }
                throw e
            }
        }
    }

    suspend fun disconnectAccount(connectedAccountId: String): Result<Boolean> = withContext(Dispatchers.IO) {
        runCatching {
            val apiKey = requireApiKey()
            val cleanId = connectedAccountId.trim()
            if (cleanId.isBlank()) throw IllegalArgumentException("Missing connectedAccountId")
            val request = Request.Builder()
                .url("${normalizedBaseUrl()}/connected_accounts/${urlEncode(cleanId)}")
                .header("x-api-key", apiKey)
                .header("Accept", "application/json")
                .delete()
                .build()
            httpClient.newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) {
                    val errBody = resp.body?.string().orEmpty().take(240)
                    throw IllegalStateException("Composio disconnect failed (HTTP ${resp.code}): $errBody")
                }
                true
            }
        }
    }

    suspend fun listToolsForToolkit(toolkitSlug: String, limit: Int = 15): Result<List<ComposioToolInfo>> = withContext(Dispatchers.IO) {
        runCatching {
            val apiKey = requireApiKey()
            val slug = toolkitSlug.trim().lowercase(Locale.ROOT)
            val request = Request.Builder()
                .url("${normalizedBaseUrl()}/tools?toolkits=${urlEncode(slug)}&limit=$limit")
                .header("x-api-key", apiKey)
                .header("Accept", "application/json")
                .get()
                .build()

            val root = executeJsonRequest(request)
            val items = extractItemsArray(root)
            items.mapNotNull { elem ->
                val obj = elem as? JsonObject ?: return@mapNotNull null
                val toolSlug = obj["slug"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                val name = obj["name"]?.jsonPrimitive?.content ?: toolSlug
                val desc = obj["description"]?.jsonPrimitive?.content.orEmpty()
                ComposioToolInfo(slug = toolSlug, name = name, description = desc)
            }
        }
    }

    suspend fun executeTool(
        toolSlug: String,
        connectedAccountId: String,
        userId: String,
        arguments: JsonObject
    ): Result<ComposioActionResult> = withContext(Dispatchers.IO) {
        runCatching {
            val apiKey = requireApiKey()
            val cleanToolSlug = toolSlug.trim().uppercase(Locale.ROOT)
            if (cleanToolSlug.isBlank()) throw IllegalArgumentException("Missing Composio tool slug")

            val payload = buildJsonObject {
                put("connected_account_id", connectedAccountId)
                put("user_id", userId)
                put("arguments", arguments)
            }
            val request = Request.Builder()
                .url("${normalizedBaseUrl()}/tools/execute/${urlEncode(cleanToolSlug)}")
                .header("x-api-key", apiKey)
                .header("Accept", "application/json")
                .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
                .build()

            val root = executeJsonRequest(request)
            val isSuccess = root["successful"]?.jsonPrimitive?.content?.toBooleanStrictOrNull()
                ?: (root["error"] == null || root["error"]?.toString() == "null")
            val errMsg = root["error"]?.let { el ->
                val raw = el.toString().trim('"')
                if (raw.equals("null", ignoreCase = true) || raw.isBlank()) null else raw
            }
            val dataElement: JsonElement? = root["data"] ?: root
            val summary = dataElement?.toString()?.take(1200).orEmpty()

            ComposioActionResult(
                success = isSuccess && errMsg == null,
                dataSummary = summary,
                error = errMsg
            )
        }
    }

    private fun executeJsonRequest(request: Request): JsonObject {
        httpClient.newCall(request).execute().use { resp ->
            val rawBody = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                val cleanErr = rawBody.take(300).ifBlank { resp.message }
                throw IllegalStateException("Composio API error (HTTP ${resp.code}): $cleanErr")
            }
            if (rawBody.isBlank()) return buildJsonObject {}
            val parsed = jsonParser.parseToJsonElement(rawBody)
            return when (parsed) {
                is JsonObject -> parsed
                is JsonArray -> buildJsonObject { put("items", parsed) }
                else -> buildJsonObject { put("result", parsed.toString()) }
            }
        }
    }

    private fun extractItemsArray(root: JsonObject): JsonArray {
        return root["items"]?.jsonArray
            ?: root["data"]?.jsonArray
            ?: root["connected_accounts"]?.jsonArray
            ?: JsonArray(emptyList())
    }
}
