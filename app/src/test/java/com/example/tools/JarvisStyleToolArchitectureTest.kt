package com.example.tools

import android.app.Application
import android.content.Context
import android.content.pm.PackageInfo
import android.graphics.Rect
import androidx.test.core.app.ApplicationProvider
import com.example.accessibility.RafelAccessibilityService
import com.example.accessibility.ScreenElementNode
import com.example.ai.router.AIModelManager
import com.example.capability.CapabilityRegistry
import com.example.conversation.RafelConversationManager
import com.example.phone.PhoneControlManager
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicBoolean

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class JarvisStyleToolArchitectureTest {

    private lateinit var app: Application
    private lateinit var context: Context
    private lateinit var toolEngine: ToolExecutionEngine
    private lateinit var phoneControl: PhoneControlManager
    private lateinit var conversationManager: RafelConversationManager
    private lateinit var modelManager: AIModelManager
    private lateinit var permissionCoordinator: ToolPermissionCoordinator

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        context = app

        ToolExecutionTracker.clearForTesting()
        ToolTrustPreferences.resetAll(context)
        RafelAccessibilityService.setIndexedElementsForTesting(emptyList(), visible = false)
        PhoneControlManager.clearPendingAction()
        PhoneControlManager.lastActiveContactName = null

        permissionCoordinator = ToolPermissionCoordinator.getInstance(context)
        permissionCoordinator.clearForTesting()

        context.getSharedPreferences("rafel_settings", Context.MODE_PRIVATE).edit()
            .clear()
            .commit()

        AIModelManager.resetInstanceForTesting()
        modelManager = AIModelManager.getInstance(context)
        modelManager.setCloudInferenceEnabled(true)
        modelManager.healthMonitor.setSimulatedOnlineState(true)

        conversationManager = RafelConversationManager.getInstance(context)
        conversationManager.geminiTextClientOverride = null
        conversationManager.clearAllHistory()

        phoneControl = PhoneControlManager(context)
        toolEngine = ToolExecutionEngine(context)
    }

    @After
    fun tearDown() {
        ToolTrustPreferences.resetAll(context)
        RafelAccessibilityService.setIndexedElementsForTesting(emptyList(), visible = false)
        PhoneControlManager.clearPendingAction()
        permissionCoordinator.clearForTesting()
        conversationManager.geminiTextClientOverride = null
        modelManager.healthMonitor.setSimulatedOnlineState(null)
        AIModelManager.resetInstanceForTesting()
        ToolExecutionTracker.clearForTesting()
    }

    private fun makeTurn(transcript: String): UserTurnContext {
        return UserTurnContext(
            userTurnId = "turn_jarvis_${System.nanoTime()}",
            transcript = transcript,
            toolCallId = "call_jarvis_${System.nanoTime()}",
            consumedFlag = AtomicBoolean(false)
        )
    }

    @Test
    fun registryCapabilityCountsAndAccessibilitySchemaParityPreserved() {
        // Strict regression invariants
        assertEquals(73, ToolRegistry.TOOLS.size)
        assertEquals(31, CapabilityRegistry(context).definitions.size)

        // All new hands-free aliases resolve canonically to performAccessibilityAction
        val expectedAliases = listOf(
            "showScreenNumbers",
            "hideScreenNumbers",
            "tapScreenNumber",
            "tapByNumber",
            "typeTextOnScreen",
            "typeText"
        )
        expectedAliases.forEach { alias ->
            assertEquals(
                "Alias $alias must resolve to performAccessibilityAction",
                "performAccessibilityAction",
                ToolRegistry.findTool(alias)?.name
            )
        }

        // Verify Live & REST declarations both expose elementNumber on performAccessibilityAction
        listOf(RafelToolDeclarations.liveToolsJson, RafelToolDeclarations.restSafeToolsJson).forEach { schemaObj ->
            val decls = schemaObj["functionDeclarations"]!!.jsonArray
            val accDecl = decls.first {
                it.jsonObject["name"]?.toString()?.trim('"') == "performAccessibilityAction"
            }.jsonObject
            val props = accDecl["parameters"]!!.jsonObject["properties"]!!.jsonObject
            assertTrue("actionType must exist", props.containsKey("actionType"))
            assertTrue("targetText must exist", props.containsKey("targetText"))
            assertTrue("elementNumber must exist", props.containsKey("elementNumber"))
        }
    }

    @Test
    fun sortAndIndexCandidatesOrdersTopToBottomLeftToRightAndDeduplicates() {
        val candidates = listOf(
            // Tiny / invalid bounds that must be filtered out
            ScreenElementNode(0, "Empty", Rect(0, 0, 0, 0)),
            ScreenElementNode(0, "Tiny", Rect(10, 10, 18, 18)),
            // Row 2 right
            ScreenElementNode(0, "Send", Rect(800, 400, 1000, 480)),
            // Row 1 right
            ScreenElementNode(0, "Menu", Rect(900, 60, 1020, 140)),
            // Row 1 left
            ScreenElementNode(0, "Back", Rect(20, 50, 140, 130)),
            // Overlapping duplicate of Back (center within 24px)
            ScreenElementNode(0, "BackIcon", Rect(26, 54, 146, 134)),
            // Row 2 left editable text field
            ScreenElementNode(0, "Message box", Rect(40, 405, 760, 485), isEditable = true)
        )

        val indexed = RafelAccessibilityService.sortAndIndexCandidates(candidates)
        assertEquals(4, indexed.size)
        assertEquals(listOf(1, 2, 3, 4), indexed.map { it.index })
        assertEquals(listOf("Back", "Menu", "Message box", "Send"), indexed.map { it.label })
        assertTrue(indexed[2].isEditable)
    }

    @Test
    fun hindiHinglishEnglishHandsFreeIntentRoutingAndWhatsAppNonCollision() {
        val showHinglish = AssistantIntentRouter.classifyIntent("numbers dikhao")
        assertEquals(AssistantIntent.DEVICE_CONTROL, showHinglish.intent)
        assertEquals("show_numbers", showHinglish.target)

        val showHindi = AssistantIntentRouter.classifyIntent("नंबर दिखाओ")
        assertEquals(AssistantIntent.DEVICE_CONTROL, showHindi.intent)
        assertEquals("show_numbers", showHindi.target)

        val hideHinglish = AssistantIntentRouter.classifyIntent("numbers hatao")
        assertEquals(AssistantIntent.DEVICE_CONTROL, hideHinglish.intent)
        assertEquals("hide_numbers", hideHinglish.target)

        val tapHinglish = AssistantIntentRouter.classifyIntent("number 3 dabao")
        assertEquals(AssistantIntent.DEVICE_CONTROL, tapHinglish.intent)
        assertEquals("tap_number", tapHinglish.target)
        assertEquals("3", tapHinglish.secondaryData)

        val tapEnglish = AssistantIntentRouter.classifyIntent("tap number 5")
        assertEquals(AssistantIntent.DEVICE_CONTROL, tapEnglish.intent)
        assertEquals("tap_number", tapEnglish.target)
        assertEquals("5", tapEnglish.secondaryData)

        val tapHindi = AssistantIntentRouter.classifyIntent("नंबर 4 दबाओ")
        assertEquals(AssistantIntent.DEVICE_CONTROL, tapHindi.intent)
        assertEquals("tap_number", tapHindi.target)
        assertEquals("4", tapHindi.secondaryData)

        val typeInField = AssistantIntentRouter.classifyIntent("number 2 par hello world likho")
        assertEquals(AssistantIntent.DEVICE_CONTROL, typeInField.intent)
        assertEquals("type_text", typeInField.target)
        assertEquals("2:::hello world", typeInField.secondaryData)

        val directType = AssistantIntentRouter.classifyIntent("type good morning")
        assertEquals(AssistantIntent.DEVICE_CONTROL, directType.intent)
        assertEquals("type_text", directType.target)
        assertEquals("good morning", directType.secondaryData)

        val swipeLeft = AssistantIntentRouter.classifyIntent("बाएं स्वाइप करो")
        assertEquals(AssistantIntent.ACCESSIBILITY_GESTURE, swipeLeft.intent)
        assertEquals("scroll_left", swipeLeft.target)

        // Regression guard: WhatsApp messaging with "likho" must NEVER be hijacked by type_text
        val whatsappCmd = AssistantIntentRouter.classifyIntent("Rahul ko WhatsApp par hello likho")
        assertEquals(AssistantIntent.SEND_WHATSAPP, whatsappCmd.intent)
    }

    @Test
    fun argumentValidationSafetyGateAndAccessibilityPermissionGating() = runBlocking {
        // 1. Validation rejects unsupported actionType
        val invalidAction = ToolRegistry.validateArguments(
            "performAccessibilityAction",
            buildJsonObject { put("actionType", "laser_beam") }
        )
        assertFalse(invalidAction.valid)

        // 2. Validation rejects tap_number with missing or zero elementNumber
        val missingNumber = ToolRegistry.validateArguments(
            "performAccessibilityAction",
            buildJsonObject { put("actionType", "tap_number") }
        )
        assertFalse(missingNumber.valid)

        val zeroNumber = ToolRegistry.validateArguments(
            "performAccessibilityAction",
            buildJsonObject {
                put("actionType", "tap_number")
                put("elementNumber", 0)
            }
        )
        assertFalse(zeroNumber.valid)

        // 3. Validation rejects type_text with blank targetText
        val blankType = ToolRegistry.validateArguments(
            "performAccessibilityAction",
            buildJsonObject {
                put("actionType", "type_text")
                put("targetText", "   ")
            }
        )
        assertFalse(blankType.valid)

        // 4. SafetyGate permits valid hands-free command
        val gateAllowed = ToolSafetyGate.evaluate(
            toolName = "performAccessibilityAction",
            args = buildJsonObject {
                put("actionType", "tap_number")
                put("elementNumber", 3)
            },
            userTranscript = "number 3 dabao"
        )
        assertTrue("SafetyGate should allow valid tap_number: ${gateAllowed.reason}", gateAllowed.allowed)

        // 5. PermissionCoordinator blocks show_numbers when Accessibility is OFF
        val showResult = toolEngine.execute(
            name = "performAccessibilityAction",
            args = buildJsonObject { put("actionType", "show_numbers") },
            turnContext = makeTurn("numbers dikhao")
        )
        assertTrue(
            "Expected NEEDS_PERMISSION when Accessibility OFF, got: $showResult",
            showResult.startsWith("NEEDS_PERMISSION:")
        )

        // 6. hide_numbers works cleanly even when Accessibility is OFF and resets flows
        RafelAccessibilityService.setIndexedElementsForTesting(
            elements = listOf(ScreenElementNode(1, "Search", Rect(10, 10, 200, 80))),
            visible = true
        )
        assertTrue(RafelAccessibilityService.isNumberOverlayVisibleFlow.value)
        assertEquals(1, RafelAccessibilityService.indexedScreenElementsFlow.value.size)

        val hideResult = toolEngine.execute(
            name = "performAccessibilityAction",
            args = buildJsonObject { put("actionType", "hide_numbers") },
            turnContext = makeTurn("numbers hatao")
        )
        assertTrue("Expected SUCCESS for hide_numbers, got: $hideResult", hideResult.startsWith("SUCCESS:"))
        assertFalse(RafelAccessibilityService.isNumberOverlayVisibleFlow.value)
        assertTrue(RafelAccessibilityService.indexedScreenElementsFlow.value.isEmpty())
    }

    @Test
    fun toolTrustPreferencesDefaultsSafeAndAllowsOptInAutoConfirm() = runBlocking {
        // Default safety invariant: every trustable tool defaults to false, SOS is never trustable
        TrustableToolAction.entries.forEach { action ->
            assertFalse("Default must be false for $action", ToolTrustPreferences.isAutoAllowed(context, action))
            assertFalse("SOS must never be trustable", action.prefKey.contains("sos", ignoreCase = true))
        }

        // Default call requests confirmation
        val callConfirm = phoneControl.requestCallContact("9876543210")
        assertTrue("Default call must ask confirmation, got: $callConfirm", callConfirm.startsWith("NEEDS_CONFIRMATION:"))
        assertNotNull(PhoneControlManager.pendingActionFlow.value)
        PhoneControlManager.clearPendingAction()

        // Register WhatsApp in Robolectric PackageManager so WhatsApp trust-gate flow is exercised
        Shadows.shadowOf(context.packageManager).installPackage(
            PackageInfo().apply { packageName = "com.whatsapp" }
        )

        // Default WhatsApp requests confirmation
        val waConfirm = phoneControl.openWhatsAppChat("9876543210", "Hello")
        assertTrue("Default WhatsApp must ask confirmation, got: $waConfirm", waConfirm.startsWith("NEEDS_CONFIRMATION:"))
        assertNotNull(PhoneControlManager.pendingActionFlow.value)
        PhoneControlManager.clearPendingAction()

        // Opt-in PHONE_CALL auto-allow executes immediately without PendingAction
        ToolTrustPreferences.setAutoAllowed(context, TrustableToolAction.PHONE_CALL, true)
        assertTrue(ToolTrustPreferences.isAutoAllowed(context, TrustableToolAction.PHONE_CALL))
        val callAuto = phoneControl.requestCallContact("9876543210")
        assertFalse("Trusted call must skip confirmation, got: $callAuto", callAuto.startsWith("NEEDS_CONFIRMATION:"))
        assertNull(PhoneControlManager.pendingActionFlow.value)

        // Opt-in WHATSAPP_MESSAGE auto-allow opens/prepares without PendingAction
        ToolTrustPreferences.setAutoAllowed(context, TrustableToolAction.WHATSAPP_MESSAGE, true)
        assertTrue(ToolTrustPreferences.isAutoAllowed(context, TrustableToolAction.WHATSAPP_MESSAGE))
        val waAuto = phoneControl.openWhatsAppChat("9876543210", "Hello")
        assertFalse("Trusted WhatsApp must skip confirmation, got: $waAuto", waAuto.startsWith("NEEDS_CONFIRMATION:"))
        assertNull(PhoneControlManager.pendingActionFlow.value)

        // Reset restores strict confirmation gate
        ToolTrustPreferences.resetAll(context)
        assertFalse(ToolTrustPreferences.isAutoAllowed(context, TrustableToolAction.PHONE_CALL))
        assertFalse(ToolTrustPreferences.isAutoAllowed(context, TrustableToolAction.WHATSAPP_MESSAGE))
        val callAfterReset = phoneControl.requestCallContact("9876543210")
        assertTrue(callAfterReset.startsWith("NEEDS_CONFIRMATION:"))
    }

    @Test
    fun offlineFastPathExecutesHandsFreeHideNumbersWithoutCloudGemini() = runBlocking {
        modelManager.healthMonitor.setSimulatedOnlineState(false)
        RafelAccessibilityService.setIndexedElementsForTesting(
            elements = listOf(ScreenElementNode(1, "Profile", Rect(20, 20, 180, 90))),
            visible = true
        )

        val reply = conversationManager.generateVoiceFallbackReply(
            transcript = "numbers hatao",
            apiKey = "",
            toolEngine = toolEngine
        )

        assertEquals("DEVICE_TOOL", reply.source)
        assertFalse("Expected non-error reply, got: ${reply.spokenText}", reply.isError)
        assertFalse(RafelAccessibilityService.isNumberOverlayVisibleFlow.value)
    }

    @Test
    fun allGeminiToolDeclarationsNeverEmitEmptyObjectProperties() {
        listOf(
            "liveToolsJson" to RafelToolDeclarations.liveToolsJson,
            "restSafeToolsJson" to RafelToolDeclarations.restSafeToolsJson
        ).forEach { (label, schemaObj) ->
            val decls = schemaObj["functionDeclarations"]!!.jsonArray
            decls.forEach { entry ->
                val obj = entry.jsonObject
                val name = obj["name"]?.toString()?.trim('"') ?: "unknown"
                val params = obj["parameters"]?.jsonObject
                if (params != null) {
                    val props = params["properties"]?.jsonObject
                    assertNotNull("$label.$name has parameters without properties", props)
                    assertTrue(
                        "$label.$name must NOT emit empty properties:{} (triggers Gemini WS 1007 / HTTP 400)",
                        props!!.isNotEmpty()
                    )
                }
            }
        }
    }

    @Test
    fun liveSessionManagerSetupPromptAndVoiceFallbackSupportHandsFreeTools() {
        val liveManager = com.example.live.LiveSessionManager(
            context = context,
            toolEngine = toolEngine,
            onAudioOut = { _, _ -> }
        )

        val setupJson = liveManager.buildSetupMessageJson()
        val setupStr = setupJson.toString()
        assertTrue("Live setup prompt must mention performAccessibilityAction", setupStr.contains("performAccessibilityAction"))
        assertTrue("Live setup prompt must mention show_numbers", setupStr.contains("show_numbers"))
        assertTrue("Live setup prompt must mention tap_number", setupStr.contains("tap_number"))
        assertTrue("Live setup must enable inputAudioTranscription", setupStr.contains("inputAudioTranscription"))

        val showMapped = liveManager.mapSafeFallbackVoiceAction("numbers dikhao")
        assertNotNull(showMapped)
        assertEquals("performAccessibilityAction", showMapped!!.first)
        assertEquals("show_numbers", showMapped.second["actionType"]?.toString()?.trim('"'))

        val hideMapped = liveManager.mapSafeFallbackVoiceAction("numbers hatao")
        assertNotNull(hideMapped)
        assertEquals("performAccessibilityAction", hideMapped!!.first)
        assertEquals("hide_numbers", hideMapped.second["actionType"]?.toString()?.trim('"'))

        val tapMapped = liveManager.mapSafeFallbackVoiceAction("number 3 dabao")
        assertNotNull(tapMapped)
        assertEquals("performAccessibilityAction", tapMapped!!.first)
        assertEquals("tap_number", tapMapped.second["actionType"]?.toString()?.trim('"'))
        assertEquals("3", tapMapped.second["elementNumber"]?.toString())

        val typeFieldMapped = liveManager.mapSafeFallbackVoiceAction("number 2 par hello likho")
        assertNotNull(typeFieldMapped)
        assertEquals("performAccessibilityAction", typeFieldMapped!!.first)
        assertEquals("type_text", typeFieldMapped.second["actionType"]?.toString()?.trim('"'))
        assertEquals("hello", typeFieldMapped.second["targetText"]?.toString()?.trim('"'))
        assertEquals("2", typeFieldMapped.second["elementNumber"]?.toString())

        val swipeMapped = liveManager.mapSafeFallbackVoiceAction("बाएं स्वाइप करो")
        assertNotNull(swipeMapped)
        assertEquals("accessibilityGesture", swipeMapped!!.first)
        assertEquals("scroll_left", swipeMapped.second["action"]?.toString()?.trim('"'))
    }

    @Test
    fun floatingOverlayManagerSafeWhenInvokedFromBackgroundThread() = runBlocking {
        val overlay = com.example.floating.FloatingOverlayManager(context)
        val error = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            runCatching {
                overlay.showOverlay()
                overlay.hideOverlay()
            }.exceptionOrNull()
        }
        assertNull("Overlay calls from Dispatchers.IO must marshal to Main thread without throwing", error)
    }
}

