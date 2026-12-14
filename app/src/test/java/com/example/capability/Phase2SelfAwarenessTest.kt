package com.example.capability

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.pm.PackageInfo
import android.provider.Settings
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.example.ai.GeminiTextClient
import com.example.ai.router.AIModelManager
import com.example.ai.security.GeminiSecureGateway
import com.example.ai.security.SecureApiKeyStore
import com.example.conversation.RafelConversationManager
import com.example.security.SosManager
import com.example.tools.AssistantIntent
import com.example.tools.AssistantIntentRouter
import com.example.tools.ToolExecutionEngine
import com.example.ui.settings.CapabilityCenterScreen
import com.example.ui.settings.RafelSettingsScreen
import com.example.ui.theme.MyApplicationTheme
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicReference

/**
 * Phase 2 Smart Capability & Self-Awareness System verification test suite.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h1400dp-xxhdpi", sdk = [36])
class Phase2SelfAwarenessTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private lateinit var app: Application
    private lateinit var context: Context
    private lateinit var modelManager: AIModelManager
    private lateinit var engine: SelfAwarenessEngine
    private lateinit var conversationManager: RafelConversationManager

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        context = app
        context.getSharedPreferences("RafelPrefs", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("rafel_settings", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("RafelSosPrefs", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("RafelSecurityPrefs", Context.MODE_PRIVATE).edit().clear().commit()
        SecureApiKeyStore.clearApiKey(context)
        SecureApiKeyStore.clearComposioApiKey(context)
        GeminiSecureGateway.clearBackendProxy(context)
        AIModelManager.resetInstanceForTesting()
        SelfAwarenessEngine.resetInstanceForTesting()

        Settings.Secure.putString(
            context.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            ""
        )
        Settings.Secure.putString(
            context.contentResolver,
            "enabled_notification_listeners",
            ""
        )

        val shadowApp = Shadows.shadowOf(app)
        shadowApp.denyPermissions(
            Manifest.permission.RECORD_AUDIO,
            Manifest.permission.CAMERA,
            Manifest.permission.POST_NOTIFICATIONS,
            Manifest.permission.READ_CONTACTS,
            Manifest.permission.SEND_SMS,
            Manifest.permission.CALL_PHONE,
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION,
            Manifest.permission.READ_PHONE_STATE,
            Manifest.permission.READ_CALL_LOG
        )

        modelManager = AIModelManager.getInstance(context)
        modelManager.healthMonitor.setSimulatedOnlineState(true)
        modelManager.setCloudInferenceEnabled(true)
        engine = SelfAwarenessEngine.getInstance(context)
        conversationManager = RafelConversationManager.getInstance(context)
        conversationManager.geminiTextClientOverride = null
        conversationManager.clearAllHistory()
    }

    @After
    fun tearDown() {
        conversationManager.geminiTextClientOverride = null
        SecureApiKeyStore.clearApiKey(context)
        SecureApiKeyStore.clearComposioApiKey(context)
        GeminiSecureGateway.clearBackendProxy(context)
        modelManager.healthMonitor.setSimulatedOnlineState(null)
        modelManager.setCloudInferenceEnabled(true)
        SelfAwarenessEngine.resetInstanceForTesting()
        AIModelManager.resetInstanceForTesting()
    }

    @Test
    fun capabilityDiscovery_registersAllCoreRafelModulesWithValidUniqueIds() {
        val report = engine.refresh()
        val ids = report.capabilities.map { it.id }
        assertEquals("Every capability ID must be unique", ids.size, ids.toSet().size)

        val expectedCoreIds = listOf(
            "ai_chat", "gemini_live", "voice_fallback", "microphone",
            "camera_vision", "qr_scanner", "screen_capture", "app_launcher",
            "phone_controls", "phone_calls", "whatsapp", "sms_messaging",
            "notifications", "reminders", "routines", "macros",
            "memory", "notes", "expenses", "browser", "whiteboard",
            "floating_overlay", "sos", "composio_apps", "offline_local_llm",
            "cloud_account_sync"
        )
        for (expectedId in expectedCoreIds) {
            val found = report.findById(expectedId)
            assertNotNull("Expected capability '$expectedId' to be registered", found)
            assertTrue(found!!.name.isNotBlank())
            assertTrue(found.description.isNotBlank())
        }
    }

    @Test
    fun permissionChecker_missingPermissionsPreventAvailableAndGrantingUpdatesStatus() {
        val initial = engine.refresh()
        assertEquals(CapabilityStatus.NEEDS_PERMISSION, initial.findById("microphone")?.status)
        assertEquals(CapabilityStatus.NEEDS_PERMISSION, initial.findById("camera_vision")?.status)
        assertEquals(CapabilityStatus.NEEDS_PERMISSION, initial.findById("qr_scanner")?.status)
        assertEquals(CapabilityStatus.NEEDS_PERMISSION, initial.findById("gemini_live")?.status)
        assertEquals(CapabilityStatus.NEEDS_PERMISSION, initial.findById("voice_fallback")?.status)
        assertEquals(CapabilityStatus.NEEDS_PERMISSION, initial.findById("macros")?.status)
        assertEquals(CapabilityStatus.NEEDS_PERMISSION, initial.findById("notifications")?.status)
        assertEquals(CapabilityStatus.NEEDS_PERMISSION, initial.findById("screen_capture")?.status)

        // Grant CAMERA and enable Accessibility + Notification Listener
        Shadows.shadowOf(app).grantPermissions(
            Manifest.permission.CAMERA,
            Manifest.permission.POST_NOTIFICATIONS
        )
        Settings.Secure.putString(
            context.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            "${context.packageName}/com.example.accessibility.RafelAccessibilityService"
        )
        Settings.Secure.putString(
            context.contentResolver,
            "enabled_notification_listeners",
            "${context.packageName}/com.example.notifications.RafelNotificationListenerService"
        )

        val updated = engine.refresh()
        assertEquals(CapabilityStatus.AVAILABLE, updated.findById("camera_vision")?.status)
        assertEquals(CapabilityStatus.AVAILABLE, updated.findById("qr_scanner")?.status)
        assertEquals(CapabilityStatus.AVAILABLE, updated.findById("macros")?.status)
        assertEquals(CapabilityStatus.AVAILABLE, updated.findById("notifications")?.status)
        // Mic is still revoked -> microphone stays NEEDS_PERMISSION
        assertEquals(CapabilityStatus.NEEDS_PERMISSION, updated.findById("microphone")?.status)
    }

    @Test
    fun missingApiKeyAndOfflineInternet_reportExactDynamicStatuses() {
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)

        // Online, Mic granted, NO Gemini/Composio API key
        val noKeyReport = engine.refresh()
        assertEquals(CapabilityStatus.NEEDS_API_KEY, noKeyReport.findById("ai_chat")?.status)
        assertEquals(CapabilityStatus.NEEDS_API_KEY, noKeyReport.findById("gemini_live")?.status)
        assertEquals(CapabilityStatus.NEEDS_API_KEY, noKeyReport.findById("voice_fallback")?.status)
        assertEquals(CapabilityStatus.NEEDS_API_KEY, noKeyReport.findById("composio_apps")?.status)

        // Save valid API key while online -> becomes AVAILABLE
        SecureApiKeyStore.saveApiKey(context, "AIzaSyPhase2ValidTestKey1234567890abc")
        val onlineKeyReport = engine.refresh()
        assertEquals(CapabilityStatus.AVAILABLE, onlineKeyReport.findById("ai_chat")?.status)
        assertEquals(CapabilityStatus.AVAILABLE, onlineKeyReport.findById("gemini_live")?.status)
        assertEquals(CapabilityStatus.AVAILABLE, onlineKeyReport.findById("voice_fallback")?.status)

        // Drop Internet -> AI Chat, Gemini Live, Voice Fallback, Browser become NEEDS_INTERNET
        modelManager.healthMonitor.setSimulatedOnlineState(false)
        val offlineReport = engine.refresh()
        assertEquals(CapabilityStatus.NEEDS_INTERNET, offlineReport.findById("ai_chat")?.status)
        assertEquals(CapabilityStatus.NEEDS_INTERNET, offlineReport.findById("gemini_live")?.status)
        assertEquals(CapabilityStatus.NEEDS_INTERNET, offlineReport.findById("voice_fallback")?.status)
        assertEquals(CapabilityStatus.NEEDS_INTERNET, offlineReport.findById("browser")?.status)
        // Local Room / device controls remain AVAILABLE offline
        assertEquals(CapabilityStatus.AVAILABLE, offlineReport.findById("notes")?.status)
        assertEquals(CapabilityStatus.AVAILABLE, offlineReport.findById("expenses")?.status)
        assertEquals(CapabilityStatus.AVAILABLE, offlineReport.findById("phone_controls")?.status)

        // Cloud AI explicitly disabled -> TEMPORARILY_UNAVAILABLE
        modelManager.healthMonitor.setSimulatedOnlineState(true)
        modelManager.setCloudInferenceEnabled(false)
        val cloudDisabledReport = engine.refresh()
        assertEquals(CapabilityStatus.TEMPORARILY_UNAVAILABLE, cloudDisabledReport.findById("ai_chat")?.status)
    }

    @Test
    fun unimplementedAndSetupRequiredCapabilities_neverFalselyClaimAvailable() {
        val initial = engine.refresh()
        assertEquals(CapabilityStatus.NOT_IMPLEMENTED, initial.findById("offline_local_llm")?.status)
        assertEquals(CapabilityStatus.NOT_IMPLEMENTED, initial.findById("cloud_account_sync")?.status)

        // SOS without contacts is never AVAILABLE
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.SEND_SMS)
        assertEquals(CapabilityStatus.SETUP_REQUIRED, engine.refresh().findById("sos")?.status)

        // Add trusted contact -> SOS becomes AVAILABLE
        SosManager.addTrustedContact(context, "Mom", "+919876543210")
        assertEquals(CapabilityStatus.AVAILABLE, engine.refresh().findById("sos")?.status)

        // WhatsApp without package installed -> SETUP_REQUIRED
        assertEquals(CapabilityStatus.SETUP_REQUIRED, engine.refresh().findById("whatsapp")?.status)

        // Install WhatsApp package without Contacts permission -> NEEDS_PERMISSION
        val pkgInfo = PackageInfo().apply { packageName = "com.whatsapp" }
        @Suppress("DEPRECATION")
        Shadows.shadowOf(context.packageManager).installPackage(pkgInfo)
        assertEquals(CapabilityStatus.NEEDS_PERMISSION, engine.refresh().findById("whatsapp")?.status)

        // Grant Contacts -> WhatsApp becomes AVAILABLE (noting Accessibility optional for auto-send)
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.READ_CONTACTS)
        val waReady = engine.refresh().findById("whatsapp")
        assertEquals(CapabilityStatus.AVAILABLE, waReady?.status)
    }

    @Test
    fun capabilityQueries_classifySafelyWithoutTriggeringActionsAndReturnLiveStatus() = runBlocking {
        // Ensure queries classify cleanly to CAPABILITY_QUERY without false tool triggers
        val queries = listOf(
            "What can you do?",
            "Tum kya kar sakte ho?",
            "RAFEL ke features batao.",
            "Kya tum WhatsApp chala sakte ho?",
            "Kya tum camera use kar sakte ho?"
        )
        for (q in queries) {
            val res = AssistantIntentRouter.classifyIntent(q)
            assertEquals("Query '$q' must classify as CAPABILITY_QUERY", AssistantIntent.CAPABILITY_QUERY, res.intent)
            assertFalse("Capability query '$q' must have explicitAction = false", res.explicitAction)
        }

        // Action macros and explicit commands must NOT be hijacked by capability detection
        assertEquals(AssistantIntent.RUN_MACRO, AssistantIntentRouter.classifyIntent("whatsapp status check").intent)
        assertEquals(AssistantIntent.START_CAMERA_VISION, AssistantIntentRouter.classifyIntent("camera vision chalu karo").intent)

        // With Camera permission missing and no API key, answers must reflect live missing requirements honestly
        val cameraReply = conversationManager.generateNaturalReply("Kya tum camera use kar sakte ho?")
        assertTrue("Expected permission-needed reply for camera, got: $cameraReply",
            cameraReply.contains("permission", ignoreCase = true) || cameraReply.contains("Camera", ignoreCase = true)
        )
        assertFalse(cameraReply.contains("AVAILABLE hai", ignoreCase = true))

        val overviewReply = conversationManager.generateNaturalReply("RAFEL ke features batao.")
        assertTrue(overviewReply.contains("Needs Permission", ignoreCase = true))
        assertTrue(overviewReply.contains("Needs API Key", ignoreCase = true))
        assertTrue(overviewReply.contains("Not Implemented", ignoreCase = true))

        // Grant Camera & verify Voice Fallback reflects updated live state
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.CAMERA)
        val cameraReadyVoice = conversationManager.generateVoiceFallbackReply(
            transcript = "Kya tum camera use kar sakte ho?",
            toolEngine = ToolExecutionEngine(context)
        )
        assertFalse(cameraReadyVoice.isError)
        assertTrue("Camera should now report AVAILABLE, got: ${cameraReadyVoice.spokenText}",
            cameraReadyVoice.spokenText.contains("AVAILABLE", ignoreCase = true)
        )
    }

    @Test
    fun capabilityQueryWithOnlineGeminiKey_injectsLiveSelfAwarenessSnapshotIntoAiBrain() = runBlocking {
        SecureApiKeyStore.saveApiKey(context, "AIzaSyPhase2MockCloudKey1234567890abc")
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.CAMERA)

        val capturedBody = AtomicReference<String>("")
        val mockHttp = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                val req = chain.request()
                val buf = okio.Buffer()
                req.body?.writeTo(buf)
                capturedBody.set(buf.readUtf8())
                val jsonPayload = """
                    {"candidates":[{"content":{"parts":[{"text":"Haan, Camera Vision abhi available hai, par Gemini Live aur Voice ke liye Microphone permission chahiye aur Cloud Account Sync abhi implemented nahi hai."}]}}]}
                """.trimIndent()
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(jsonPayload.toResponseBody("application/json".toMediaType()))
                    .build()
            })
            .build()
        conversationManager.geminiTextClientOverride = GeminiTextClient(
            client = mockHttp,
            aiModelManager = modelManager
        )

        val reply = conversationManager.generateNaturalReply("What can you do?")
        assertTrue(reply.contains("Camera Vision", ignoreCase = true))
        val sentPrompt = capturedBody.get()
        assertTrue("AI Brain payload must contain live Self-Awareness Snapshot",
            sentPrompt.contains("RAFEL LIVE SELF-AWARENESS SNAPSHOT")
        )
        assertTrue("Snapshot must list Offline On-Device LLM or Cloud Sync as NOT_IMPLEMENTED",
            sentPrompt.contains("NOT_IMPLEMENTED")
        )
        val summary = engine.getCurrentReport().summary
        assertTrue(reply.contains("Available (${summary.availableCount})"))
        assertTrue(reply.contains("Needs Permission (${summary.needsPermissionCount})"))
        assertTrue(reply.contains("Needs API Key (${summary.needsApiKeyCount})"))
        assertTrue(reply.contains("Needs Internet (${summary.needsInternetCount})"))
        assertTrue(reply.contains("Setup Required (${summary.setupRequiredCount})"))
        assertTrue(reply.contains("Not Implemented (${summary.notImplementedCount})"))
        assertTrue(reply.contains("Temporarily Unavailable (${summary.temporarilyUnavailableCount})"))
    }

    @Test
    fun capabilityCenterUi_displaysSummaryFiltersCardsAndSettingsNavigation() {
        composeTestRule.setContent {
            MyApplicationTheme(darkTheme = true) {
                RafelSettingsScreen(
                    onNavigateBack = {},
                    onRelaunchSetup = {}
                )
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("settings_hub_capability_center").performScrollTo().performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("settings_section_capability_center").assertIsDisplayed()
        composeTestRule.onNodeWithTag("capability_summary_card").assertIsDisplayed()
        composeTestRule.onNodeWithTag("capability_refresh_button").assertIsDisplayed().performClick()
        composeTestRule.waitForIdle()

        // Filter to Not Implemented and confirm offline_local_llm card appears cleanly
        composeTestRule.onNodeWithTag("filter_chip_not_implemented").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("capability_card_offline_local_llm").assertIsDisplayed()
        composeTestRule.onNodeWithTag("capability_card_cloud_account_sync").assertIsDisplayed()

        // Grant Camera & switch back to Available -> verify camera_vision appears after refresh
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.CAMERA)
        composeTestRule.onNodeWithTag("capability_refresh_button").performClick()
        composeTestRule.onNodeWithTag("filter_chip_available").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("capability_card_camera_vision").assertIsDisplayed()
    }

    @Test
    fun sharedStatusAggregation_countsAll31CapabilitiesExactlyOnceAcross7Statuses() {
        val report = engine.refresh()
        val summary = report.summary

        assertEquals(31, report.capabilities.size)
        assertEquals(31, summary.totalCapabilities)
        assertEquals(31, summary.accountedTotal)
        assertEquals(report.availableCapabilities.size, summary.availableCount)
        assertEquals(report.needsPermissionCapabilities.size, summary.needsPermissionCount)
        assertEquals(report.needsApiKeyCapabilities.size, summary.needsApiKeyCount)
        assertEquals(report.needsInternetCapabilities.size, summary.needsInternetCount)
        assertEquals(report.setupRequiredCapabilities.size, summary.setupRequiredCount)
        assertEquals(report.notImplementedCapabilities.size, summary.notImplementedCount)
        assertEquals(report.temporarilyUnavailableCapabilities.size, summary.temporarilyUnavailableCount)

        // Verify direct call to shared aggregator yields identical summary
        assertEquals(summary, engine.aggregateStatuses(report.capabilities))
    }

    @Test
    fun regression_capabilityCenterUiCountsAndAiResponsesAlwaysMatchAcross7StatusesAndRefresh() = runBlocking {
        // Configure online + valid Gemini API key, but leave permissions/SOS/Composio incomplete
        SecureApiKeyStore.saveApiKey(context, "AIzaSyPhase2RegressionKey1234567890abcd")

        // Deliberately simulate an LLM that tries to output mismatched counts (like physical device 23 vs 24 bug)
        val hallucinatingClient = GeminiTextClient(
            client = OkHttpClient.Builder()
                .addInterceptor { chain ->
                    val payload = """
                        {"candidates":[{"content":{"parts":[{"text":"Abhi 23 Available, 3 Needs Permission, 1 Needs API Key, 2 Setup Required, 2 Not Implemented hain."}]}}]}
                    """.trimIndent()
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(payload.toResponseBody("application/json".toMediaType()))
                        .build()
                }
                .build(),
            aiModelManager = modelManager
        )
        conversationManager.geminiTextClientOverride = hallucinatingClient

        composeTestRule.setContent {
            MyApplicationTheme(darkTheme = true) {
                CapabilityCenterScreen(
                    onOpenSettingsTarget = {},
                    onOpenApiKeyDialog = {},
                    onNavigateHomeScreenShare = {}
                )
            }
        }
        composeTestRule.waitForIdle()

        val initialSummary = engine.getCurrentReport().summary
        assertEquals(31, initialSummary.accountedTotal)

        // Verify UI shows separate stat pills for ALL 7 statuses (no ambiguous Key/Net/Setup grouping)
        composeTestRule.onNodeWithTag("stat_pill_available").assertIsDisplayed()
        composeTestRule.onNodeWithTag("stat_pill_needs_permission").assertIsDisplayed()
        composeTestRule.onNodeWithTag("stat_pill_needs_api_key").assertIsDisplayed()
        composeTestRule.onNodeWithTag("stat_pill_needs_internet").assertIsDisplayed()
        composeTestRule.onNodeWithTag("stat_pill_setup_required").assertIsDisplayed()
        composeTestRule.onNodeWithTag("stat_pill_not_implemented").assertIsDisplayed()
        composeTestRule.onNodeWithTag("stat_pill_temporarily_unavailable").assertIsDisplayed()
        composeTestRule.onNodeWithText(
            "${initialSummary.availableCount} of ${initialSummary.totalCapabilities} Available"
        ).assertIsDisplayed()

        // Verify filter chip labels expose exact individual counts matching shared summary
        composeTestRule.onNodeWithTag("filter_chip_available", useUnmergedTree = true).assertIsDisplayed()
        composeTestRule.onNodeWithText("Available (${initialSummary.availableCount})").assertIsDisplayed()
        composeTestRule.onNodeWithText("Needs Permission (${initialSummary.needsPermissionCount})").assertIsDisplayed()

        // Query AI and prove hallucinated LLM counts are rejected in favor of exact snapshot counts
        val aiReplyBeforeRefresh = conversationManager.generateNaturalReply("What can you do?")
        assertTrue(aiReplyBeforeRefresh.contains("Total ${initialSummary.totalCapabilities} capabilities"))
        assertTrue(aiReplyBeforeRefresh.contains("Available (${initialSummary.availableCount})"))
        assertTrue(aiReplyBeforeRefresh.contains("Needs Permission (${initialSummary.needsPermissionCount})"))
        assertTrue(aiReplyBeforeRefresh.contains("Needs API Key (${initialSummary.needsApiKeyCount})"))
        assertTrue(aiReplyBeforeRefresh.contains("Needs Internet (${initialSummary.needsInternetCount})"))
        assertTrue(aiReplyBeforeRefresh.contains("Setup Required (${initialSummary.setupRequiredCount})"))
        assertTrue(aiReplyBeforeRefresh.contains("Not Implemented (${initialSummary.notImplementedCount})"))
        assertTrue(aiReplyBeforeRefresh.contains("Temporarily Unavailable (${initialSummary.temporarilyUnavailableCount})"))
        assertFalse(
            "Hallucinated LLM mismatch count must never appear in AI response",
            aiReplyBeforeRefresh.contains("23 Available")
        )

        // Now change live state: grant CAMERA + RECORD_AUDIO, add SOS contact, set Composio key
        Shadows.shadowOf(app).grantPermissions(
            Manifest.permission.CAMERA,
            Manifest.permission.RECORD_AUDIO
        )
        SosManager.addTrustedContact(context, "Dad", "+919811112222")
        SecureApiKeyStore.saveComposioApiKey(context, "composio-test-key-123")

        // Trigger UI Refresh button and verify BOTH UI and AI state reflect exact same new counts
        composeTestRule.onNodeWithTag("capability_refresh_button").performClick()
        composeTestRule.waitForIdle()

        val updatedSummary = engine.getCurrentReport().summary
        assertEquals(31, updatedSummary.accountedTotal)
        assertTrue(updatedSummary.availableCount > initialSummary.availableCount)
        assertEquals(0, updatedSummary.needsApiKeyCount)

        composeTestRule.onNodeWithText(
            "${updatedSummary.availableCount} of ${updatedSummary.totalCapabilities} Available"
        ).assertIsDisplayed()
        composeTestRule.onNodeWithText("Available (${updatedSummary.availableCount})").assertIsDisplayed()

        val aiReplyAfterRefresh = conversationManager.generateNaturalReply("Tum kya kar sakte ho?")
        assertTrue(aiReplyAfterRefresh.contains("Available (${updatedSummary.availableCount})"))
        assertTrue(aiReplyAfterRefresh.contains("Needs Permission (${updatedSummary.needsPermissionCount})"))
        assertTrue(aiReplyAfterRefresh.contains("Needs API Key (${updatedSummary.needsApiKeyCount})"))
        assertTrue(aiReplyAfterRefresh.contains("Needs Internet (${updatedSummary.needsInternetCount})"))
        assertTrue(aiReplyAfterRefresh.contains("Setup Required (${updatedSummary.setupRequiredCount})"))
        assertTrue(aiReplyAfterRefresh.contains("Not Implemented (${updatedSummary.notImplementedCount})"))
        assertTrue(aiReplyAfterRefresh.contains("Temporarily Unavailable (${updatedSummary.temporarilyUnavailableCount})"))
    }
}
