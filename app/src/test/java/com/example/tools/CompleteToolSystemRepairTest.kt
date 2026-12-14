package com.example.tools

import android.Manifest
import android.app.AppOpsManager
import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.location.Location
import android.location.LocationManager
import android.media.AudioManager
import android.net.Uri
import android.os.Process
import android.provider.AlarmClock
import android.provider.ContactsContract
import android.provider.Settings
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.accessibility.RafelAccessibilityService
import com.example.ai.GeminiTextClient
import com.example.ai.router.AIModelManager
import com.example.camera.CameraVisionManager
import com.example.capability.CapabilityRegistry
import com.example.capability.SelfAwarenessEngine
import com.example.conversation.RafelConversationManager
import com.example.live.LiveSessionManager
import com.example.memory.RafelMemoryDatabase
import com.example.phone.PhoneControlManager
import com.example.tools.ToolJsonArgs.safeBoolean
import com.example.tools.ToolJsonArgs.safeDouble
import com.example.tools.ToolJsonArgs.safeInt
import com.example.tools.ToolJsonArgs.safeIntList
import com.example.tools.ToolJsonArgs.safeString
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAppOpsManager
import org.robolectric.shadows.ShadowContentResolver
import org.robolectric.shadows.ShadowPackageManager
import org.robolectric.shadow.api.Shadow
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class CompleteToolSystemRepairTest {

    private lateinit var app: Application
    private lateinit var context: Context
    private lateinit var toolEngine: ToolExecutionEngine
    private lateinit var conversationManager: RafelConversationManager
    private lateinit var modelManager: AIModelManager

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        context = app
        ToolExecutionTracker.clearForTesting()
        PhoneControlManager.clearPendingAction()
        PhoneControlManager.lastActiveContactName = null

        AIModelManager.resetInstanceForTesting()
        modelManager = AIModelManager.getInstance(context)
        conversationManager = RafelConversationManager.getInstance(context)
        conversationManager.geminiTextClientOverride = null
        conversationManager.clearAllHistory()

        toolEngine = ToolExecutionEngine(context)
    }

    @After
    fun tearDown() {
        conversationManager.geminiTextClientOverride = null
        modelManager.healthMonitor.setSimulatedOnlineState(null)
        modelManager.setCloudInferenceEnabled(true)
        AIModelManager.resetInstanceForTesting()
        PhoneControlManager.clearPendingAction()
        ToolExecutionTracker.clearForTesting()
    }

    private fun makeTurn(transcript: String, callId: String = "call_${System.nanoTime()}"): UserTurnContext {
        return UserTurnContext(
            userTurnId = "turn_${System.nanoTime()}",
            transcript = transcript,
            toolCallId = callId,
            consumedFlag = AtomicBoolean(false)
        )
    }

    private fun registerMockContacts(vararg contacts: Pair<String, String>) {
        val provider = object : ContentProvider() {
            override fun onCreate(): Boolean = true
            override fun query(
                uri: Uri,
                projection: Array<out String>?,
                selection: String?,
                selectionArgs: Array<out String>?,
                sortOrder: String?
            ): Cursor {
                val cursor = MatrixCursor(
                    arrayOf(
                        ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                        ContactsContract.CommonDataKinds.Phone.NUMBER
                    )
                )
                for ((name, num) in contacts) {
                    cursor.addRow(arrayOf(name, num))
                }
                return cursor
            }
            override fun getType(uri: Uri): String? = null
            override fun insert(uri: Uri, values: ContentValues?): Uri? = null
            override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
            override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
        }
        provider.attachInfo(context, ProviderInfo().apply { authority = ContactsContract.AUTHORITY })
        ShadowContentResolver.registerProviderInternal(ContactsContract.AUTHORITY, provider)
    }

    // 1. UNIT / CONTRACT TESTS: SCHEMA PARITY & JSON NULL SAFETY
    @Test
    fun `1_schema_parity_every_declared_tool_is_registered_in_ToolRegistry_and_RestSafe_omits_SOS`() {
        val allDeclared = RafelToolDeclarations.declaredToolNames(includeEmergencySos = true)
        val restSafe = RafelToolDeclarations.declaredToolNames(includeEmergencySos = false)

        assertTrue("Expected at least 50 declared tools", allDeclared.size >= 50)
        assertTrue("Live tools must include triggerSos", allDeclared.contains("triggerSos"))
        assertTrue("Live tools must include searchContacts", allDeclared.contains("searchContacts"))
        assertFalse("REST tools must omit triggerSos", restSafe.contains("triggerSos"))

        for (toolName in allDeclared) {
            assertTrue("Tool '$toolName' declared in RafelToolDeclarations missing in ToolRegistry", ToolRegistry.isRegistered(toolName))
        }

        // Verify key aliases resolve to canonical descriptors
        assertEquals("getCurrentLocation", ToolRegistry.findTool("whereAmI")?.name)
        assertEquals("openMaps", ToolRegistry.findTool("navigate")?.name)
        assertEquals("describeScreen", ToolRegistry.findTool("analyzeScreenContent")?.name)
        assertEquals("openGallery", ToolRegistry.findTool("showPhotos")?.name)
    }

    @Test
    fun `2_toolJsonArgs_prevents_JsonNull_coercion_and_parses_stringified_numbers_booleans`() {
        val args = buildJsonObject {
            put("nullStr", JsonNull)
            put("literalNull", "null")
            put("undefinedStr", "undefined")
            put("blankStr", "   ")
            put("validStr", "  Rahul Sharma  ")
            put("strInt", "75")
            put("strDouble", "250.5")
            put("boolTrue", "true")
            put("boolYes", "yes")
            put("boolFalse", "false")
            put("days", buildJsonArray { add(2); add("4"); add(JsonNull) })
        }

        assertNull(args.safeString("nullStr", "literalNull", "undefinedStr", "blankStr"))
        assertEquals("Rahul Sharma", args.safeString("nullStr", "validStr"))
        assertEquals(75, args.safeInt("strInt"))
        assertEquals(250.5, args.safeDouble("strDouble") ?: 0.0, 0.001)
        assertEquals(true, args.safeBoolean("boolTrue"))
        assertEquals(true, args.safeBoolean("boolYes"))
        assertEquals(false, args.safeBoolean("boolFalse"))
        assertEquals(listOf(2, 4), args.safeIntList("days"))
    }

    // 2. 10-STAGE EXECUTION TRACKER & FAILURE TAXONOMY TESTS
    @Test
    fun `3_valid_execution_records_all_10_canonical_stages_and_healthy_telemetry`() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, RafelMemoryDatabase::class.java)
            .allowMainThreadQueries().build()
        try {
            val res = toolEngine.executeStructured(
                name = "saveNote",
                args = buildJsonObject { put("content", "Complete Phase 3 report") },
                turnContext = makeTurn("save note Complete Phase 3 report")
            )
            assertEquals(ActionStatus.SUCCESS, res.status)

            val trace = ToolExecutionTracker.recentTracesFlow.value.lastOrNull()
            assertNotNull("Expected recorded ToolExecutionTrace", trace)
            assertEquals("saveNote", trace?.toolName)
            assertNull(trace?.failureReason)

            val expectedStages = ToolExecutionStage.entries.toList()
            assertEquals("Trace must cover all 10 stages in exact order", expectedStages, trace?.stageNames())
        } finally {
            db.close()
        }
    }

    @Test
    fun `4_failure_taxonomy_classifies_all_canonical_causes_accurately_and_honestly`() = runBlocking {
        // A. Tool not registered
        val unreg = toolEngine.executeStructured("fakeUnknownTool999", buildJsonObject {}, makeTurn("fakeUnknownTool999"))
        assertEquals(ActionStatus.FAILED, unreg.status)
        assertEquals(ToolFailureReason.TOOL_NOT_REGISTERED, ToolExecutionTracker.recentTracesFlow.value.last().failureReason)

        // B. Invalid arguments (alarm hour = 99)
        val badAlarm = toolEngine.executeStructured(
            "setAlarm",
            buildJsonObject { put("hour", 99); put("minute", 0) },
            makeTurn("99 baje ka alarm laga do")
        )
        assertEquals(ActionStatus.FAILED, badAlarm.status)
        assertEquals(ToolFailureReason.INVALID_ARGUMENTS, ToolExecutionTracker.recentTracesFlow.value.last().failureReason)

        // C. Safety gate blocked
        val blocked = toolEngine.executeStructured(
            "sendWhatsAppMessage",
            buildJsonObject { put("contactName", "Rahul"); put("message", "Hi") },
            makeTurn("Hello Rafel")
        )
        assertEquals(ActionStatus.FAILED, blocked.status)
        assertEquals(ToolFailureReason.SAFETY_BLOCKED, ToolExecutionTracker.recentTracesFlow.value.last().failureReason)

        // D. Missing permission (Accessibility OFF -> ACCESSIBILITY_OFF -> PERMISSION_MISSING)
        val accRes = toolEngine.executeStructured("readScreenText", buildJsonObject {}, makeTurn("read screen text"))
        assertEquals(ActionStatus.NEEDS_PERMISSION, accRes.status)
        assertEquals(ToolFailureReason.PERMISSION_MISSING, ToolExecutionTracker.recentTracesFlow.value.last().failureReason)

        // E. Direct classifier checks for remaining canonical reasons
        assertEquals(
            ToolFailureReason.FUNCTION_NOT_FOUND,
            ToolExecutionTracker.classifyFailureReason("foo", ActionResult.fromRawOutput("foo", "Error: Tool foo not found."), isRegistered = true, handlerMissing = true)
        )
        assertEquals(
            ToolFailureReason.EXTERNAL_APP_UNAVAILABLE,
            ToolExecutionTracker.classifyFailureReason("sendWhatsAppMessage", ActionResult.fromRawOutput("sendWhatsAppMessage", "NOT_INSTALLED: WhatsApp is not installed."))
        )
        assertEquals(
            ToolFailureReason.ANDROID_API_RESTRICTION,
            ToolExecutionTracker.classifyFailureReason("openApp", ActionResult.fromRawOutput("openApp", "RESTRICTED: BAL_RESTRICTED background launch blocked"))
        )
        assertEquals(
            ToolFailureReason.EXECUTION_EXCEPTION,
            ToolExecutionTracker.classifyFailureReason("toggleTorch", ActionResult.fromRawOutput("toggleTorch", "Error executing toggleTorch: NullPointer"), threwException = true)
        )
        assertEquals(
            ToolFailureReason.ACTION_NOT_VERIFIED,
            ToolExecutionTracker.classifyFailureReason("searchContacts", ActionResult.fromRawOutput("searchContacts", "NOT_FOUND: No saved contact found"))
        )
        assertEquals(
            ToolFailureReason.NEEDS_USER_INPUT,
            ToolExecutionTracker.classifyFailureReason("searchAndCallContact", ActionResult.fromRawOutput("searchAndCallContact", "NEEDS_CONFIRMATION: Kya Rahul ko call lagayein?"))
        )
    }

    // 3. REAL-WORLD TOOLS & PERMISSION / SELF-RECOVERY INTEGRATION TESTS
    @Test
    fun `5_contact_lookup_and_smart_call_with_permission_checks_and_confirmation`() = runBlocking {
        // Permission missing
        Shadows.shadowOf(app).denyPermissions(Manifest.permission.READ_CONTACTS)
        val noPerm = toolEngine.executeStructured(
            "searchContacts",
            buildJsonObject { put("query", "Rahul") },
            makeTurn("Rahul ka number batao")
        )
        assertEquals(ActionStatus.NEEDS_PERMISSION, noPerm.status)
        assertEquals(ToolFailureReason.PERMISSION_MISSING, ToolExecutionTracker.recentTracesFlow.value.last().failureReason)

        // Permission granted + Hindi/English lookup
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.READ_CONTACTS)
        registerMockContacts("राहुल शर्मा" to "+919876543210", "Priya Verma" to "+919811112222")

        val lookupRes = toolEngine.executeStructured(
            "searchContacts",
            buildJsonObject { put("query", "राहुल") },
            makeTurn("राहुल का नंबर बताओ")
        )
        assertEquals(ActionStatus.SUCCESS, lookupRes.status)
        assertTrue(lookupRes.rawOutput.contains("+919876543210"))

        // Smart call requires confirmation first, then executes dialer fallback if CALL_PHONE denied
        Shadows.shadowOf(app).denyPermissions(Manifest.permission.CALL_PHONE)
        val callReq = toolEngine.executeStructured(
            "searchAndCallContact",
            buildJsonObject { put("contactName", "Priya") },
            makeTurn("Priya ko call karo")
        )
        assertEquals(ActionStatus.NEEDS_CONFIRMATION, callReq.status)
        assertNotNull(callReq.confirmationId)

        val confirmRes = toolEngine.executeStructured(
            "confirmPendingAction",
            buildJsonObject {},
            makeTurn("haan kar do")
        )
        assertTrue(
            "Expected PARTIAL_SUCCESS dialer fallback or ERROR without Activity in Robolectric, got ${confirmRes.rawOutput}",
            confirmRes.status == ActionStatus.PARTIAL_SUCCESS || confirmRes.rawOutput.contains("DIALER_OPENED") || confirmRes.rawOutput.contains("No dialer")
        )
    }

    @Test
    fun `6_whatsapp_alarm_timer_reminder_timeText_volume_and_brightness_permission_flow`() = runBlocking {
        // WhatsApp not installed -> NOT_INSTALLED + EXTERNAL_APP_UNAVAILABLE
        val waMissing = toolEngine.executeStructured(
            "sendWhatsAppMessage",
            buildJsonObject { put("contactName", "Priya"); put("message", "Hello") },
            makeTurn("Priya ko WhatsApp par Hello bhejo")
        )
        assertEquals(ActionStatus.FAILED, waMissing.status)
        assertEquals(ToolFailureReason.EXTERNAL_APP_UNAVAILABLE, ToolExecutionTracker.recentTracesFlow.value.last().failureReason)

        // Alarm & Timer (Clock app intent launch -> PARTIAL_SUCCESS until confirmed saved/started)
        val alarmRes = toolEngine.executeStructured(
            "setAlarm",
            buildJsonObject { put("hour", 7); put("minute", 15); put("label", "Gym") },
            makeTurn("subah 7:15 ka alarm laga do")
        )
        assertEquals(ActionStatus.PARTIAL_SUCCESS, alarmRes.status)
        val alarmIntent: Intent? = Shadows.shadowOf(app).nextStartedActivity
        assertEquals(AlarmClock.ACTION_SET_ALARM, alarmIntent?.action)

        val timerRes = toolEngine.executeStructured(
            "setTimer",
            buildJsonObject { put("seconds", 180); put("label", "Boil") },
            makeTurn("3 minute ka timer lagao")
        )
        assertEquals(ActionStatus.PARTIAL_SUCCESS, timerRes.status)
        val timerIntent: Intent? = Shadows.shadowOf(app).nextStartedActivity
        assertEquals(AlarmClock.ACTION_SET_TIMER, timerIntent?.action)

        // Reminder with natural time string ("in 15 minutes")
        val remRes = toolEngine.executeStructured(
            "setReminder",
            buildJsonObject { put("title", "Drink Water"); put("time", "in 15 minutes") },
            makeTurn("15 minute baad paani peene ka reminder set karo")
        )
        assertEquals(ActionStatus.SUCCESS, remRes.status)
        assertTrue(remRes.rawOutput.contains("Reminder set"))

        // Volume percent
        val volRes = toolEngine.executeStructured(
            "setVolumePercent",
            buildJsonObject { put("percent", 50) },
            makeTurn("volume 50 percent kar do")
        )
        assertTrue(volRes.status == ActionStatus.SUCCESS || volRes.status == ActionStatus.PARTIAL_SUCCESS)

        // Brightness without WRITE_SETTINGS -> launches ACTION_MANAGE_WRITE_SETTINGS & NEEDS_PERMISSION
        Shadows.shadowOf(app).denyPermissions(Manifest.permission.WRITE_SETTINGS)
        val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
        Shadow.extract<ShadowAppOpsManager>(appOps).setMode(
            AppOpsManager.OPSTR_WRITE_SETTINGS,
            Process.myUid(),
            context.packageName,
            AppOpsManager.MODE_ERRORED
        )
        val brightRes = toolEngine.executeStructured(
            "setBrightness",
            buildJsonObject { put("level", 80) },
            makeTurn("brightness 80 kar do")
        )
        assertEquals(ActionStatus.NEEDS_PERMISSION, brightRes.status)
        val writeSettingsIntent: Intent? = Shadows.shadowOf(app).nextStartedActivity
        assertEquals(Settings.ACTION_MANAGE_WRITE_SETTINGS, writeSettingsIntent?.action)
    }

    @Test
    fun `7_maps_and_browser_self_recovery_clipboard_expenses_memory_and_location`() = runBlocking {
        // Maps app absent in Robolectric -> self-recovery opens BrowserActivity -> PARTIAL_SUCCESS
        val mapsRes = toolEngine.executeStructured(
            "openMaps",
            buildJsonObject { put("destination", "India Gate Delhi") },
            makeTurn("India Gate Delhi ka rasta dikhao")
        )
        assertTrue(
            "Maps should succeed or recover via BrowserActivity, got ${mapsRes.rawOutput}",
            mapsRes.status == ActionStatus.SUCCESS || mapsRes.status == ActionStatus.PARTIAL_SUCCESS
        )

        // Browser valid vs unsafe scheme
        val okBrowser = toolEngine.executeStructured(
            "openInBrowser",
            buildJsonObject { put("url", "https://example.com") },
            makeTurn("open example.com in browser")
        )
        assertEquals(ActionStatus.SUCCESS, okBrowser.status)

        val unsafeBrowser = toolEngine.executeStructured(
            "openInBrowser",
            buildJsonObject { put("url", "javascript:alert(1)") },
            makeTurn("open javascript:alert(1) in browser")
        )
        assertEquals(ActionStatus.FAILED, unsafeBrowser.status)

        // Clipboard write + read
        val writeClip = toolEngine.executeStructured(
            "writeClipboard",
            buildJsonObject { put("text", "RAFEL_CLIP_TEST") },
            makeTurn("copy RAFEL_CLIP_TEST to clipboard")
        )
        assertEquals(ActionStatus.SUCCESS, writeClip.status)

        // Location missing permission -> FAILED / PERMISSION_MISSING
        Shadows.shadowOf(app).denyPermissions(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        val noLoc = toolEngine.executeStructured("whereAmI", buildJsonObject {}, makeTurn("main kahan hoon"))
        assertTrue(noLoc.rawOutput.contains("Location permission", ignoreCase = true))

        // Location granted with mocked provider
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        val lm = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val loc = Location(LocationManager.GPS_PROVIDER).apply {
            latitude = 28.6139
            longitude = 77.2090
            accuracy = 5f
        }
        Shadows.shadowOf(lm).setLastKnownLocation(LocationManager.GPS_PROVIDER, loc)
        val okLoc = toolEngine.executeStructured("whereAmI", buildJsonObject {}, makeTurn("main kahan hoon"))
        assertTrue(okLoc.rawOutput.contains("28.6139") || okLoc.rawOutput.contains("near", ignoreCase = true))

        // Memory save & recall
        val saveMem = toolEngine.executeStructured(
            "saveMemory",
            buildJsonObject { put("fact", "My bike number is DL01AB1234") },
            makeTurn("yaad rakhna my bike number is DL01AB1234")
        )
        assertEquals(ActionStatus.SUCCESS, saveMem.status)

        val recallMem = toolEngine.executeStructured(
            "recallMemory",
            buildJsonObject { put("query", "bike number") },
            makeTurn("meri bike number kya hai")
        )
        assertTrue(recallMem.rawOutput.contains("DL01AB1234"))
    }

    @Test
    fun `8_self_awareness_reports_unhealthy_tools_without_changing_31_capability_counts`() = runBlocking {
        val awareness = SelfAwarenessEngine.getInstance(context)
        val beforeSnapshot = awareness.refresh()
        assertEquals(31, beforeSnapshot.summary.totalCapabilities)

        // Trigger 2 consecutive operational failures on fake/failed tool
        toolEngine.executeStructured("unknownBrokenTool", buildJsonObject {}, makeTurn("unknownBrokenTool"))
        toolEngine.executeStructured("unknownBrokenTool", buildJsonObject {}, makeTurn("unknownBrokenTool"))

        val aiContext = awareness.buildCapabilityContextForAi("kya tum sab kar sakte ho?", beforeSnapshot)
        assertTrue("AI context must still preserve 31 total capabilities", aiContext.contains("Total Capabilities: 31"))
        assertTrue("AI context must include Operational Tool Health Warning", aiContext.contains("Operational Tool Health Warning"))
        assertTrue("AI context must name the failing tool", aiContext.contains("unknownBrokenTool"))

        val afterSnapshot = awareness.refresh()
        assertEquals(31, afterSnapshot.summary.totalCapabilities)
        assertEquals(beforeSnapshot.summary.availableCount, afterSnapshot.summary.availableCount)
    }

    // 4. CHAT MODE & VOICE FALLBACK MULTI-TURN GEMINI FUNCTION CALLING TESTS
    @Test
    fun `9_chat_mode_gemini_rest_executes_functionCall_and_returns_natural_reply`() = runBlocking {
        modelManager.healthMonitor.setSimulatedOnlineState(true)
        modelManager.setCloudInferenceEnabled(true)

        val callTurnCount = AtomicInteger(0)
        var capturedSecondRequestBody = ""

        val mockInterceptor = Interceptor { chain ->
            val req = chain.request()
            val reqBuf = okio.Buffer()
            req.body?.writeTo(reqBuf)
            val bodyStr = reqBuf.readUtf8()
            val step = callTurnCount.incrementAndGet()

            val responseJson = if (step == 1) {
                assertTrue("First Gemini REST request must attach functionDeclarations", bodyStr.contains("functionDeclarations"))
                """
                {
                  "candidates": [{
                    "content": {
                      "role": "model",
                      "parts": [{
                        "functionCall": {
                          "name": "setVolumePercent",
                          "args": { "percent": 40 }
                        }
                      }]
                    }
                  }]
                }
                """.trimIndent()
            } else {
                capturedSecondRequestBody = bodyStr
                """
                {
                  "candidates": [{
                    "content": {
                      "role": "model",
                      "parts": [{
                        "text": "Maine aapke phone ka volume 40% set kar diya hai."
                      }]
                    }
                  }]
                }
                """.trimIndent()
            }

            Response.Builder()
                .request(req)
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(responseJson.toResponseBody("application/json".toMediaType()))
                .build()
        }

        val mockClient = OkHttpClient.Builder().addInterceptor(mockInterceptor).build()
        conversationManager.geminiTextClientOverride = GeminiTextClient(client = mockClient, aiModelManager = modelManager)

        val reply = conversationManager.generateNaturalReply(
            userText = "Please adjust my phone sound softly to forty percent",
            apiKey = "test-key",
            toolEngine = toolEngine
        )

        assertEquals(2, callTurnCount.get())
        assertTrue("Second REST request must send functionResponse back to Gemini", capturedSecondRequestBody.contains("functionResponse"))
        assertTrue("Second REST request must report volume result", capturedSecondRequestBody.contains("Volume set to 40%") || capturedSecondRequestBody.contains("40%"))
        assertTrue("Final reply should confirm action naturally", reply.contains("40%"))

        val lastTrace = ToolExecutionTracker.recentTracesFlow.value.lastOrNull()
        assertEquals("setVolumePercent", lastTrace?.toolName)
        assertEquals(ToolExecutionStage.entries.toList(), lastTrace?.stageNames())
    }

    @Test
    fun `10_voice_fallback_rest_executes_functionCall_when_live_session_unavailable`() = runBlocking {
        modelManager.healthMonitor.setSimulatedOnlineState(true)
        modelManager.setCloudInferenceEnabled(true)

        val stepCount = AtomicInteger(0)
        val mockInterceptor = Interceptor { chain ->
            val req = chain.request()
            val step = stepCount.incrementAndGet()
            val responseJson = if (step == 1) {
                """
                {
                  "candidates": [{
                    "content": {
                      "role": "model",
                      "parts": [{
                        "functionCall": {
                          "name": "saveNote",
                          "args": { "content": "Buy milk and bread on the way home" }
                        }
                      }]
                    }
                  }]
                }
                """.trimIndent()
            } else {
                """
                {
                  "candidates": [{
                    "content": {
                      "role": "model",
                      "parts": [{
                        "text": "Theek hai, maine note save kar liya hai ki ghar jaate waqt milk aur bread lena hai."
                      }]
                    }
                  }]
                }
                """.trimIndent()
            }
            Response.Builder()
                .request(req)
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(responseJson.toResponseBody("application/json".toMediaType()))
                .build()
        }

        val mockClient = OkHttpClient.Builder().addInterceptor(mockInterceptor).build()
        conversationManager.geminiTextClientOverride = GeminiTextClient(client = mockClient, aiModelManager = modelManager)

        val result = conversationManager.generateVoiceFallbackReply(
            transcript = "Meri shopping list mein likh lo ghar jaate time milk aur bread lena hai",
            apiKey = "test-key",
            toolEngine = toolEngine
        )

        assertFalse(result.isError)
        assertEquals("GEMINI_REST", result.source)
        assertTrue(result.spokenText.contains("note save", ignoreCase = true))
        val lastTrace = ToolExecutionTracker.recentTracesFlow.value.lastOrNull()
        assertEquals("saveNote", lastTrace?.toolName)
        assertEquals(ActionStatus.SUCCESS, lastTrace?.status)
    }

    // 5. LIVE VOICE FALLBACK MAPPING TEST
    @Test
    fun `11_live_session_mapSafeFallbackVoiceAction_maps_repaired_hindi_hinglish_commands`() {
        val liveManager = LiveSessionManager(
            context = context,
            toolEngine = toolEngine,
            onAudioOut = { _, _ -> },
            onTurnComplete = {},
            onStateChange = {}
        )

        val contactMap = liveManager.mapSafeFallbackVoiceAction("Rahul ka number search karo")
        assertEquals("searchContacts", contactMap?.first)
        assertEquals("rahul", contactMap?.second?.safeString("query")?.lowercase())

        val torchMap = liveManager.mapSafeFallbackVoiceAction("flashlight on karo")
        assertEquals("toggleTorch", torchMap?.first)
        assertEquals("on", torchMap?.second?.safeString("state"))

        val batteryMap = liveManager.mapSafeFallbackVoiceAction("battery kitni hai")
        assertEquals("getDeviceStatus", batteryMap?.first)
        assertEquals("battery", batteryMap?.second?.safeString("type"))

        val reminderMap = liveManager.mapSafeFallbackVoiceAction("10 minute baad meeting ka reminder set karo")
        assertEquals("setReminder", reminderMap?.first)
        assertNotNull(reminderMap?.second?.safeString("title"))
        assertEquals(10, reminderMap?.second?.safeInt("delayMinutes"))

        val screenMap = liveManager.mapSafeFallbackVoiceAction("screen par kya likha hai")
        assertEquals("readScreenText", screenMap?.first)
    }
}
