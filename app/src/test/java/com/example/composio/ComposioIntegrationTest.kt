package com.example.composio

import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.ResolveInfo
import androidx.test.core.app.ApplicationProvider
import com.example.tools.AssistantIntent
import com.example.tools.AssistantIntentRouter
import com.example.tools.ToolSafetyGate
import com.example.tools.UserTurnContext
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ComposioIntegrationTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
    }

    @Suppress("DEPRECATION")
    private fun installFakeLaunchableApp(packageName: String, label: String) {
        val shadowPm = Shadows.shadowOf(context.packageManager)
        val appInfo = ApplicationInfo().apply {
            this.packageName = packageName
            this.nonLocalizedLabel = label
        }
        val pkgInfo = PackageInfo().apply {
            this.packageName = packageName
            this.applicationInfo = appInfo
        }
        shadowPm.installPackage(pkgInfo)

        val resolveInfo = ResolveInfo().apply {
            this.activityInfo = ActivityInfo().apply {
                this.packageName = packageName
                this.name = "$packageName.MainActivity"
                this.applicationInfo = appInfo
            }
            this.nonLocalizedLabel = label
        }
        val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        shadowPm.addResolveInfoForIntent(launcherIntent, resolveInfo)
    }

    @Test
    fun catalogScansInstalledPhoneAppsAndPrioritizesThemFirst() {
        installFakeLaunchableApp("com.google.android.youtube", "YouTube")
        installFakeLaunchableApp("com.whatsapp", "WhatsApp")
        installFakeLaunchableApp("com.instagram.android", "Instagram")

        val scanned = ComposioAppCatalog.scanDeviceApps(context)
        val installedSlugs = scanned.filter { it.isInstalledOnDevice }.map { it.spec.slug }

        assertTrue("YouTube should be detected", "youtube" in installedSlugs)
        assertTrue("WhatsApp should be detected", "whatsapp" in installedSlugs)
        assertTrue("Instagram should be detected", "instagram" in installedSlugs)
        // Installed apps must appear before non-installed apps
        assertTrue(scanned.first().isInstalledOnDevice)
    }

    @Test
    fun catalogResolvesHindiHinglishAndEnglishAliases() {
        assertEquals("whatsapp", ComposioAppCatalog.findToolkit("व्हाट्सऐप")?.slug)
        assertEquals("youtube", ComposioAppCatalog.findToolkit("यूट्यूब")?.slug)
        assertEquals("instagram", ComposioAppCatalog.findToolkit("इंस्टा")?.slug)
        assertEquals("gmail", ComposioAppCatalog.findToolkit("जीमेल")?.slug)
        assertEquals("spotify", ComposioAppCatalog.findToolkit("Spotify")?.slug)
    }

    @Test
    fun redirectUrlValidatorEnforcesHttpsAndBlocksUnsafeTargets() {
        assertTrue(ComposioClient.isValidRedirectUrl("https://connect.composio.dev/link/lk_abc123"))
        assertTrue(ComposioClient.isValidRedirectUrl("https://accounts.google.com/o/oauth2/v2/auth"))

        assertFalse(ComposioClient.isValidRedirectUrl("http://connect.composio.dev/link/lk_abc123"))
        assertFalse(ComposioClient.isValidRedirectUrl("javascript:alert(1)"))
        assertFalse(ComposioClient.isValidRedirectUrl("file:///etc/passwd"))
        assertFalse(ComposioClient.isValidRedirectUrl("https://localhost/oauth"))
        assertFalse(ComposioClient.isValidRedirectUrl("https://127.0.0.1/oauth"))
        assertFalse(ComposioClient.isValidRedirectUrl("https://192.168.1.1/oauth"))
        assertFalse(ComposioClient.isValidRedirectUrl("https://169.254.169.254/latest/meta-data"))
        assertFalse(ComposioClient.isValidRedirectUrl("https://10.0.0.5/oauth"))
        assertFalse(ComposioClient.isValidRedirectUrl("https://user:pass@connect.composio.dev/link"))
        assertFalse(ComposioClient.isValidRedirectUrl("https://0.0.0.0/oauth"))
    }

    @Test
    fun composioClientPerformsRealV3FlowWithApiKeyHeader() = runBlocking {
        val capturedCalls = mutableListOf<String>()
        val interceptor = Interceptor { chain ->
            val req = chain.request()
            assertEquals("test-composio-key-123", req.header("x-api-key"))
            val pathAndQuery = req.url.encodedPath + (req.url.encodedQuery?.let { "?$it" } ?: "")
            capturedCalls.add("${req.method} $pathAndQuery")

            val jsonBody = when {
                req.method == "GET" && req.url.encodedPath.endsWith("/connected_accounts") -> """
                    {"items":[{"id":"ca_yt_1","status":"ACTIVE","toolkit":{"slug":"youtube"},"auth_config":{"id":"ac_yt_1"}}]}
                """.trimIndent()
                req.method == "GET" && req.url.encodedPath.endsWith("/auth_configs") -> """
                    {"items":[]}
                """.trimIndent()
                req.method == "POST" && req.url.encodedPath.endsWith("/tool_router/session") -> """
                    {"session_id":"trs_test_1"}
                """.trimIndent()
                req.method == "POST" && req.url.encodedPath.endsWith("/tool_router/session/trs_test_1/link") -> """
                    {"redirect_url":"https://connect.composio.dev/link/lk_ig_99","connected_account_id":"ca_ig_pending","expires_at":"2026-12-01T00:00:00Z"}
                """.trimIndent()
                req.method == "POST" && req.url.encodedPath.endsWith("/auth_configs") -> """
                    {"auth_config":{"id":"ac_ig_new"}}
                """.trimIndent()
                req.method == "POST" && req.url.encodedPath.endsWith("/connected_accounts/link") -> """
                    {"redirect_url":"https://connect.composio.dev/link/lk_ig_99","connected_account_id":"ca_ig_pending","expires_at":"2026-12-01T00:00:00Z"}
                """.trimIndent()
                req.method == "POST" && req.url.encodedPath.contains("/tools/execute/") -> """
                    {"successful":true,"data":{"videos":[{"title":"Rafel Demo"}]},"error":null}
                """.trimIndent()
                req.method == "DELETE" && req.url.encodedPath.endsWith("/connected_accounts/ca_yt_1") -> """
                    {"deleted":true}
                """.trimIndent()
                else -> "{}"
            }

            Response.Builder()
                .request(req)
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(jsonBody.toResponseBody("application/json".toMediaType()))
                .build()
        }

        val httpClient = OkHttpClient.Builder().addInterceptor(interceptor).build()
        val client = ComposioClient(
            baseUrl = "https://backend.composio.dev/api/v3",
            apiKeyProvider = { "test-composio-key-123" },
            httpClient = httpClient
        )

        assertTrue(client.isApiKeyConfigured())

        val accounts = client.fetchConnectedAccounts("user_1").getOrThrow()
        assertEquals(1, accounts.size)
        assertEquals("youtube", accounts.first().toolkitSlug)
        assertTrue(accounts.first().isActive)

        val link = client.createConnectLink("instagram", "user_1").getOrThrow()
        assertEquals("instagram", link.toolkitSlug)
        assertEquals("https://connect.composio.dev/link/lk_ig_99", link.redirectUrl)
        assertEquals("ca_ig_pending", link.connectedAccountId)

        val execRes = client.executeTool(
            toolSlug = "YOUTUBE_SEARCH_YOU_TUBE",
            connectedAccountId = "ca_yt_1",
            userId = "user_1",
            arguments = buildJsonObject { put("q", "lofi") }
        ).getOrThrow()
        assertTrue(execRes.success)
        assertTrue(execRes.dataSummary.contains("Rafel Demo"))

        val disconnected = client.disconnectAccount("ca_yt_1").getOrThrow()
        assertTrue(disconnected)

        assertTrue(capturedCalls.any { it.startsWith("GET /api/v3/connected_accounts") })
        assertTrue(capturedCalls.any { it.startsWith("POST /api/v3/tool_router/session") })
        assertTrue(capturedCalls.any { it.startsWith("POST /api/v3/tool_router/session/trs_test_1/link") })
        assertTrue(capturedCalls.any { it.startsWith("POST /api/v3/tools/execute/YOUTUBE_SEARCH_YOU_TUBE") })
        assertTrue(capturedCalls.any { it.startsWith("DELETE /api/v3/connected_accounts/ca_yt_1") })
    }

    @Test
    fun scopedReadOnlyAuthConfigKeyUsesToolRouterSessionWithoutCallingPostAuthConfigs() = runBlocking {
        var postAuthConfigsCalled = false
        val interceptor = Interceptor { chain ->
            val req = chain.request()
            if (req.method == "POST" && req.url.encodedPath.endsWith("/auth_configs")) {
                postAuthConfigsCalled = true
                return@Interceptor Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(403)
                    .message("Forbidden")
                    .body("""{"error":{"slug":"APIKey_InsufficientPermissions"}}""".toResponseBody("application/json".toMediaType()))
                    .build()
            }
            val body = when {
                req.method == "GET" && req.url.encodedPath.endsWith("/auth_configs") -> """{"items":[]}"""
                req.method == "POST" && req.url.encodedPath.endsWith("/tool_router/session") -> """{"session_id":"trs_scoped_99"}"""
                req.method == "POST" && req.url.encodedPath.endsWith("/tool_router/session/trs_scoped_99/link") ->
                    """{"redirect_url":"https://connect.composio.dev/link/lk_yt_scoped","connected_account_id":"ca_yt_2"}"""
                else -> "{}"
            }
            Response.Builder()
                .request(req)
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(body.toResponseBody("application/json".toMediaType()))
                .build()
        }

        val client = ComposioClient(
            apiKeyProvider = { "scoped-readonly-key" },
            httpClient = OkHttpClient.Builder().addInterceptor(interceptor).build()
        )
        val link = client.createConnectLink("youtube", "user_1").getOrThrow()
        assertEquals("https://connect.composio.dev/link/lk_yt_scoped", link.redirectUrl)
        assertFalse("Should not need POST /auth_configs when Tool Router Session link succeeds", postAuthConfigsCalled)
    }

    @Test
    fun composioManagerSyncAndActionFlowWorksEndToEnd() = runBlocking {
        installFakeLaunchableApp("com.google.android.youtube", "YouTube")
        installFakeLaunchableApp("com.whatsapp", "WhatsApp")

        val interceptor = Interceptor { chain ->
            val req = chain.request()
            val body = when {
                req.method == "GET" && req.url.encodedPath.endsWith("/connected_accounts") -> """
                    {"items":[{"id":"ca_yt_1","status":"ACTIVE","toolkit":{"slug":"youtube"}}]}
                """.trimIndent()
                req.method == "POST" && req.url.encodedPath.contains("/tools/execute/") -> """
                    {"successful":true,"data":{"count":3},"error":null}
                """.trimIndent()
                else -> "{}"
            }
            Response.Builder()
                .request(req)
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(body.toResponseBody("application/json".toMediaType()))
                .build()
        }

        val client = ComposioClient(
            apiKeyProvider = { "valid-test-key" },
            httpClient = OkHttpClient.Builder().addInterceptor(interceptor).build()
        )
        val manager = ComposioManager(context, client)
        val hubState = manager.scanAndSync()

        assertTrue(hubState.isApiKeyConfigured)
        assertTrue(hubState.connectedApps.any { it.spec.slug == "youtube" })
        assertTrue(hubState.installedUnconnectedApps.any { it.spec.slug == "whatsapp" })

        val summary = manager.getStatusSummary()
        assertTrue(summary.contains("YouTube"))
        assertTrue(summary.contains("WhatsApp"))

        val actionOutput = manager.executeAction("youtube", "YOUTUBE_LIST_USER_SUBSCRIPTIONS", "{}")
        assertTrue("Expected SUCCESS prefix, got: $actionOutput", actionOutput.startsWith("SUCCESS"))
    }

    @Test
    fun intentRouterAndSafetyGateRouteComposioCommandsWithoutBreakingOpenAppOrGreetings() {
        val r1 = AssistantIntentRouter.classifyIntent("YouTube ko Composio se connect karo")
        assertEquals(AssistantIntent.CONNECT_COMPOSIO_APP, r1.intent)
        assertEquals("youtube", r1.target)

        val r2 = AssistantIntentRouter.classifyIntent("Mere sabhi apps Composio se connect karo")
        assertEquals(AssistantIntent.CONNECT_COMPOSIO_APP, r2.intent)
        assertEquals("all", r2.target)

        val r3 = AssistantIntentRouter.classifyIntent("WhatsApp connect karo")
        assertEquals(AssistantIntent.CONNECT_COMPOSIO_APP, r3.intent)
        assertEquals("whatsapp", r3.target)

        val r4 = AssistantIntentRouter.classifyIntent("Composio connected apps dikhao")
        assertEquals(AssistantIntent.LIST_COMPOSIO_APPS, r4.intent)

        // Ensure WhatsApp open & greetings are NOT hijacked
        val rOpen = AssistantIntentRouter.classifyIntent("WhatsApp खोलो")
        assertEquals(AssistantIntent.OPEN_APP, rOpen.intent)

        val rHello = AssistantIntentRouter.classifyIntent("Hello")
        assertEquals(AssistantIntent.GREETING, rHello.intent)

        // Safety gate allows verified Composio tool calls and denies greetings
        val allowDecision = ToolSafetyGate.evaluate(
            toolName = "connectAppViaComposio",
            args = buildJsonObject { put("appName", "youtube") },
            turnContext = UserTurnContext("turn_1", "YouTube ko Composio se connect karo", "call_1")
        )
        assertTrue(allowDecision.allowed)

        val denyDecision = ToolSafetyGate.evaluate(
            toolName = "connectAppViaComposio",
            args = buildJsonObject { put("appName", "youtube") },
            turnContext = UserTurnContext("turn_2", "Hello", "call_2")
        )
        assertFalse(denyDecision.allowed)

        val listDecision = ToolSafetyGate.evaluate(
            toolName = "listConnectedComposioApps",
            args = buildJsonObject {},
            turnContext = UserTurnContext("turn_3", "Composio connected apps dikhao", "call_3")
        )
        assertTrue(listDecision.allowed)
        assertNotNull(listDecision.reason)
    }

    @Test
    fun encryptedComposioKeyLifecycleUpdatesManagerState() {
        com.example.ai.security.SecureApiKeyStore.clearComposioApiKey(context)
        val manager = ComposioManager(context)
        assertFalse(manager.hasSavedDeviceKey())

        assertTrue(manager.saveApiKey("ak_test_device_key_999"))
        assertTrue(manager.hasSavedDeviceKey())
        assertTrue(manager.isConfigured())
        assertEquals("ak_test_device_key_999", ComposioManager.resolveEffectiveApiKey(context))

        manager.clearApiKey()
        assertFalse(manager.hasSavedDeviceKey())
    }
}
