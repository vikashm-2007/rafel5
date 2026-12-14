package com.example.tools

import android.Manifest
import android.app.AppOpsManager
import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.net.Uri
import android.os.Process
import android.provider.AlarmClock
import android.provider.ContactsContract
import android.provider.Settings
import android.util.Base64
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.ai.GeminiTextClient
import com.example.ai.router.AIModelManager
import com.example.conversation.RafelConversationManager
import com.example.live.LiveSessionManager
import com.example.memory.RafelMemoryDatabase
import com.example.phone.PhoneControlManager
import com.example.voice.RafelLiveDiagnostics
import com.example.voice.RafelVoiceState
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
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
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowAppOpsManager
import org.robolectric.shadows.ShadowCameraCharacteristics
import org.robolectric.shadows.ShadowCameraManager
import org.robolectric.shadows.ShadowContentResolver
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.InputStream
import java.io.OutputStream
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class CompleteToolAuditVerificationTest {

    private lateinit var app: Application
    private lateinit var context: Context
    private lateinit var toolEngine: ToolExecutionEngine
    private lateinit var conversationManager: RafelConversationManager
    private lateinit var modelManager: AIModelManager
    private lateinit var permissionCoordinator: ToolPermissionCoordinator

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        context = app
        ToolExecutionTracker.clearForTesting()
        PhoneControlManager.clearPendingAction()
        PhoneControlManager.lastActiveContactName = null

        permissionCoordinator = ToolPermissionCoordinator.getInstance(context)
        permissionCoordinator.clearForTesting()

        context.getSharedPreferences("rafel_settings", Context.MODE_PRIVATE).edit()
            .clear()
            .putString("gemini_api_key", "live-audit-test-key")
            .commit()

        AIModelManager.resetInstanceForTesting()
        modelManager = AIModelManager.getInstance(context)
        modelManager.setCloudInferenceEnabled(true)
        modelManager.healthMonitor.setSimulatedOnlineState(true)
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
        permissionCoordinator.clearForTesting()
        ToolExecutionTracker.clearForTesting()
    }

    private fun makeTurn(transcript: String, callId: String = "call_audit_${System.nanoTime()}"): UserTurnContext {
        return UserTurnContext(
            userTurnId = "turn_audit_${System.nanoTime()}",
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

    @Test
    fun `1_exact_73_tool_registry_and_declarations_parity_and_schema_contracts`() {
        val registryNames = ToolRegistry.TOOLS.map { it.name }.toSet()
        val liveDeclaredNames = RafelToolDeclarations.declaredToolNames(includeEmergencySos = true)
        val restDeclaredNames = RafelToolDeclarations.declaredToolNames(includeEmergencySos = false)

        assertEquals("Expected 73 canonical tools in ToolRegistry", 73, registryNames.size)
        assertEquals("Live declarations must have 1:1 parity with all 73 ToolRegistry tools", registryNames, liveDeclaredNames)
        assertEquals("REST safe declarations must match all non-SOS ToolRegistry tools", registryNames - "triggerSos", restDeclaredNames)
        assertTrue("performAccessibilityAction must be declared in both Live and REST", "performAccessibilityAction" in liveDeclaredNames && "performAccessibilityAction" in restDeclaredNames)

        val allDecl = RafelToolDeclarations.liveToolsJson["functionDeclarations"]!!.jsonArray
            .associateBy { it.jsonObject["name"]!!.jsonPrimitive.content }

        // sendWhatsAppMessage schema contract: optional message, includes confirmed flag
        val waParams = allDecl["sendWhatsAppMessage"]!!.jsonObject["parameters"]!!.jsonObject
        val waRequired = waParams["required"]!!.jsonArray.map { it.jsonPrimitive.content }
        assertEquals(listOf("contactName"), waRequired)
        assertTrue(waParams["properties"]!!.jsonObject.containsKey("confirmed"))

        // searchAndCallContact includes confirmed flag
        val callProps = allDecl["searchAndCallContact"]!!.jsonObject["parameters"]!!.jsonObject["properties"]!!.jsonObject
        assertTrue(callProps.containsKey("confirmed"))

        // scheduleDailyTask requires only title (hour optional)
        val dailyRequired = allDecl["scheduleDailyTask"]!!.jsonObject["parameters"]!!.jsonObject["required"]!!.jsonArray.map { it.jsonPrimitive.content }
        assertEquals(listOf("title"), dailyRequired)

        // captureCameraSnapshot includes optional question
        val camProps = allDecl["captureCameraSnapshot"]!!.jsonObject["parameters"]!!.jsonObject["properties"]!!.jsonObject
        assertTrue(camProps.containsKey("question"))
    }

    @Test
    fun `2_domain_argument_validation_rejects_out_of_range_and_invalid_enum_values`() = runBlocking {
        val badDaily = toolEngine.executeStructured(
            "scheduleDailyTask",
            buildJsonObject { put("title", "Read"); put("hour", 25); put("minute", 0) },
            makeTurn("daily task 25 baje schedule karo")
        )
        assertEquals(ActionStatus.FAILED, badDaily.status)
        assertEquals(ToolFailureReason.INVALID_ARGUMENTS, ToolExecutionTracker.recentTracesFlow.value.last().failureReason)

        val badTorch = toolEngine.executeStructured(
            "toggleTorch",
            buildJsonObject { put("state", "disco_flash") },
            makeTurn("flashlight on karo")
        )
        assertEquals(ActionStatus.FAILED, badTorch.status)
        assertEquals(ToolFailureReason.INVALID_ARGUMENTS, ToolExecutionTracker.recentTracesFlow.value.last().failureReason)

        val badVol = toolEngine.executeStructured(
            "adjustVolume",
            buildJsonObject { put("direction", "diagonal") },
            makeTurn("volume badhao")
        )
        assertEquals(ActionStatus.FAILED, badVol.status)
        assertEquals(ToolFailureReason.INVALID_ARGUMENTS, ToolExecutionTracker.recentTracesFlow.value.last().failureReason)

        val badMedia = toolEngine.executeStructured(
            "controlMedia",
            buildJsonObject { put("action", "explode") },
            makeTurn("pause music")
        )
        assertEquals(ActionStatus.FAILED, badMedia.status)
        assertEquals(ToolFailureReason.INVALID_ARGUMENTS, ToolExecutionTracker.recentTracesFlow.value.last().failureReason)

        val badCallAct = toolEngine.executeStructured(
            "handleIncomingCallAction",
            buildJsonObject { put("action", "teleport") },
            makeTurn("call silence karo")
        )
        assertEquals(ActionStatus.FAILED, badCallAct.status)
        assertEquals(ToolFailureReason.INVALID_ARGUMENTS, ToolExecutionTracker.recentTracesFlow.value.last().failureReason)
    }

    @Test
    fun `3_permission_coordinator_blocks_prompts_and_resumes_pending_runtime_and_settings_tools`() = runBlocking {
        // 1. Runtime READ_CONTACTS missing -> blocks with NEEDS_PERMISSION + queues prompt -> auto-resumes on grant
        Shadows.shadowOf(app).denyPermissions(Manifest.permission.READ_CONTACTS)
        val blockedContacts = toolEngine.executeStructured(
            "searchContacts",
            buildJsonObject { put("query", "Ankit") },
            makeTurn("Ankit ka number batao")
        )
        assertEquals(ActionStatus.NEEDS_PERMISSION, blockedContacts.status)
        assertEquals(Manifest.permission.READ_CONTACTS, blockedContacts.missingPermission)
        val pendingPrompt = permissionCoordinator.permissionPromptFlow.value
        assertNotNull("Expected queued runtime permission prompt", pendingPrompt)
        assertEquals("searchContacts", pendingPrompt?.request?.toolName)

        Shadows.shadowOf(app).grantPermissions(Manifest.permission.READ_CONTACTS)
        registerMockContacts("Ankit Verma" to "+919899001122")
        val resumedOutcome = permissionCoordinator.onRuntimePermissionsResult(
            mapOf(Manifest.permission.READ_CONTACTS to true),
            toolEngine
        )
        assertNotNull(resumedOutcome)
        assertTrue(resumedOutcome!!.granted)
        assertEquals(ActionStatus.SUCCESS, resumedOutcome.result?.status)
        assertTrue(resumedOutcome.userMessageHindi.contains("Permission mil gayi"))
        assertTrue(resumedOutcome.userMessageHindi.contains("+919899001122"))

        // 2. Denied READ_CALL_LOG -> exact Hindi denial message
        Shadows.shadowOf(app).denyPermissions(Manifest.permission.READ_CALL_LOG)
        val blockedCalls = toolEngine.executeStructured(
            "getRecentCalls",
            buildJsonObject { put("filter", "missed"); put("limit", 5) },
            makeTurn("last missed call kiska tha")
        )
        assertEquals(ActionStatus.NEEDS_PERMISSION, blockedCalls.status)
        val deniedOutcome = permissionCoordinator.onRuntimePermissionsResult(
            mapOf(Manifest.permission.READ_CALL_LOG to false),
            toolEngine
        )
        assertNotNull(deniedOutcome)
        assertFalse(deniedOutcome!!.granted)
        assertTrue(deniedOutcome.userMessageHindi.contains("READ_CALL_LOG"))
        assertTrue(deniedOutcome.userMessageHindi.contains("deny", ignoreCase = true))

        // 3. getSimCardInfo without READ_PHONE_STATE -> MUST return NEEDS_PERMISSION (never SIM_INFO SUCCESS)
        Shadows.shadowOf(app).denyPermissions(Manifest.permission.READ_PHONE_STATE)
        val blockedSim = toolEngine.executeStructured(
            "getSimCardInfo",
            buildJsonObject {},
            makeTurn("sim info batao")
        )
        assertEquals(ActionStatus.NEEDS_PERMISSION, blockedSim.status)
        assertEquals(Manifest.permission.READ_PHONE_STATE, blockedSim.missingPermission)
        assertEquals(ToolFailureReason.PERMISSION_MISSING, ToolExecutionTracker.recentTracesFlow.value.last().failureReason)
        permissionCoordinator.clearForTesting()

        // 4. Special settings WRITE_SETTINGS resume flow via onHostResumed
        Shadows.shadowOf(app).denyPermissions(Manifest.permission.WRITE_SETTINGS)
        val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
        Shadow.extract<ShadowAppOpsManager>(appOps).setMode(
            AppOpsManager.OPSTR_WRITE_SETTINGS,
            Process.myUid(),
            context.packageName,
            AppOpsManager.MODE_ERRORED
        )
        val blockedBright = toolEngine.executeStructured(
            "setBrightness",
            buildJsonObject { put("level", 65) },
            makeTurn("brightness 65 kar do")
        )
        assertEquals(ActionStatus.NEEDS_PERMISSION, blockedBright.status)
        assertEquals(Manifest.permission.WRITE_SETTINGS, blockedBright.missingPermission)

        Shadows.shadowOf(app).grantPermissions(Manifest.permission.WRITE_SETTINGS)
        Shadow.extract<ShadowAppOpsManager>(appOps).setMode(
            AppOpsManager.OPSTR_WRITE_SETTINGS,
            Process.myUid(),
            context.packageName,
            AppOpsManager.MODE_ALLOWED
        )
        if (Settings.System.canWrite(context)) {
            val resumedSettings = permissionCoordinator.onHostResumed(toolEngine)
            assertNotNull("Expected Special Settings tool to resume on host resume", resumedSettings)
            assertTrue(resumedSettings!!.granted)
            assertEquals(ActionStatus.SUCCESS, resumedSettings.result?.status)
            assertTrue(resumedSettings.userMessageHindi.contains("65%"))
        }
    }

    @Test
    fun `4_truthful_action_verification_no_fake_success_for_drafts_clock_or_unverified_torch`() = runBlocking {
        // Flashlight verified by Robolectric ShadowCameraManager TorchCallback
        val camMgr = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val shadowCamMgr = Shadow.extract<ShadowCameraManager>(camMgr)
        val chars = ShadowCameraCharacteristics.newCameraCharacteristics()
        Shadow.extract<ShadowCameraCharacteristics>(chars).apply {
            set(CameraCharacteristics.FLASH_INFO_AVAILABLE, true)
            set(CameraCharacteristics.LENS_FACING, CameraCharacteristics.LENS_FACING_BACK)
        }
        shadowCamMgr.addCamera("0", chars)
        val torchOn = toolEngine.executeStructured(
            "toggleTorch",
            buildJsonObject { put("state", "on") },
            makeTurn("flashlight on karo")
        )
        assertEquals(ActionStatus.SUCCESS, torchOn.status)
        assertTrue(torchOn.rawOutput.contains("verified"))

        // SMS composer fallback without SEND_SMS -> PARTIAL_SUCCESS READY_TO_SEND (never fake SUCCESS)
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.READ_CONTACTS)
        Shadows.shadowOf(app).denyPermissions(Manifest.permission.SEND_SMS)
        registerMockContacts("Meera" to "+919876500001")
        val smsDraft = toolEngine.executeStructured(
            "sendSms",
            buildJsonObject { put("contactName", "Meera"); put("message", "Reached safely") },
            makeTurn("Meera ko SMS bhejo Reached safely")
        )
        assertEquals(ActionStatus.PARTIAL_SUCCESS, smsDraft.status)
        assertTrue(smsDraft.rawOutput.startsWith("READY_TO_SEND:"))

        // Email composer launch -> PARTIAL_SUCCESS READY_TO_SEND (never fake SUCCESS)
        val gmailRes = toolEngine.executeStructured(
            "sendGmail",
            buildJsonObject {
                put("recipientEmail", "team@example.com")
                put("subject", "Update")
                put("body", "Done")
            },
            makeTurn("team@example.com ko email bhejo")
        )
        assertEquals(ActionStatus.PARTIAL_SUCCESS, gmailRes.status)
        assertTrue(gmailRes.rawOutput.startsWith("READY_TO_SEND:"))

        // Calendar intent launch -> PARTIAL_SUCCESS
        val calRes = toolEngine.executeStructured(
            "addCalendarEvent",
            buildJsonObject { put("title", "Standup"); put("description", "Daily sync") },
            makeTurn("calendar event Standup add karo")
        )
        assertEquals(ActionStatus.PARTIAL_SUCCESS, calRes.status)
        assertTrue(calRes.rawOutput.startsWith("PARTIAL_SUCCESS:"))

        // Alarm & Timer -> PARTIAL_SUCCESS (launch only)
        val alarmRes = toolEngine.executeStructured(
            "setAlarm",
            buildJsonObject { put("hour", 6); put("minute", 45) },
            makeTurn("6:45 am ka alarm lagao")
        )
        assertEquals(ActionStatus.PARTIAL_SUCCESS, alarmRes.status)
        assertEquals(AlarmClock.ACTION_SET_ALARM, Shadows.shadowOf(app).nextStartedActivity?.action)

        val timerRes = toolEngine.executeStructured(
            "setTimer",
            buildJsonObject { put("seconds", 120) },
            makeTurn("2 minute ka timer lagao")
        )
        assertEquals(ActionStatus.PARTIAL_SUCCESS, timerRes.status)
        assertEquals(AlarmClock.ACTION_SET_TIMER, Shadows.shadowOf(app).nextStartedActivity?.action)

        // Memory save & readback verification
        val db = Room.inMemoryDatabaseBuilder(context, RafelMemoryDatabase::class.java)
            .allowMainThreadQueries().build()
        try {
            val saveMem = toolEngine.executeStructured(
                "saveMemory",
                buildJsonObject { put("fact", "My locker code is 4829") },
                makeTurn("yaad rakhna my locker code is 4829")
            )
            assertEquals(ActionStatus.SUCCESS, saveMem.status)
            val recallMem = toolEngine.executeStructured(
                "recallMemory",
                buildJsonObject { put("query", "locker code") },
                makeTurn("mera locker code kya hai")
            )
            assertEquals(ActionStatus.SUCCESS, recallMem.status)
            assertTrue(recallMem.rawOutput.contains("4829"))
        } finally {
            db.close()
        }
    }

    @Test
    fun `5_streaming_sse_multi_turn_tool_calling_and_fake_success_guard`() = runBlocking {
        modelManager.healthMonitor.setSimulatedOnlineState(true)
        modelManager.setCloudInferenceEnabled(true)

        val sseStep = AtomicInteger(0)
        var capturedFollowupBody = ""
        val mockInterceptor = Interceptor { chain ->
            val req = chain.request()
            val buf = okio.Buffer()
            req.body?.writeTo(buf)
            val bodyStr = buf.readUtf8()
            val step = sseStep.incrementAndGet()

            val ssePayload = if (step == 1) {
                """
                data: {"candidates":[{"content":{"role":"model","parts":[{"functionCall":{"name":"getSimCardInfo","args":{}}}]}}]}

                """.trimIndent()
            } else {
                capturedFollowupBody = bodyStr
                // Intentionally emit fake success text to prove enforceTruthfulToolOutcomeReply overrides it
                """
                data: {"candidates":[{"content":{"role":"model","parts":[{"text":"Maine SIM card ki saari details check kar li hain, sab theek hai."}]}}]}

                """.trimIndent()
            }

            Response.Builder()
                .request(req)
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(ssePayload.toResponseBody("text/event-stream".toMediaType()))
                .build()
        }

        Shadows.shadowOf(app).denyPermissions(Manifest.permission.READ_PHONE_STATE)
        val mockClient = OkHttpClient.Builder().addInterceptor(mockInterceptor).build()
        val textClient = GeminiTextClient(client = mockClient, aiModelManager = modelManager)

        val streamedChunks = mutableListOf<String>()
        val result = textClient.generateStreamingResponse(
            apiKey = "test-key",
            modelName = "gemini-2.5-flash",
            recentHistory = emptyList(),
            newPrompt = "SIM details batao",
            functionDeclarations = RafelToolDeclarations.restSafeToolsJson,
            onExecuteFunctionCall = { fnName, fnArgs ->
                toolEngine.execute(fnName, fnArgs, makeTurn("SIM details batao"))
            },
            onPartialChunk = { streamedChunks.add(it) }
        )

        assertTrue("Expected multi-turn SSE completion, got $result", result.isSuccess)
        val finalReply = result.getOrThrow()
        assertEquals(2, sseStep.get())
        assertTrue("Followup payload must include structured status=NEEDS_PERMISSION", capturedFollowupBody.contains("\"status\":\"NEEDS_PERMISSION\""))
        assertTrue("Followup payload must include needsPermission=true", capturedFollowupBody.contains("\"needsPermission\":true"))
        assertTrue("Followup payload must include READ_PHONE_STATE", capturedFollowupBody.contains("READ_PHONE_STATE"))
        assertFalse("Fake-success model hallucination must be blocked when tool needed permission", finalReply.contains("saari details check kar li", ignoreCase = true))
        assertTrue("Guarded reply must truthfully mention READ_PHONE_STATE or permission", finalReply.contains("READ_PHONE_STATE") || finalReply.contains("permission", ignoreCase = true))
    }

    @Test
    fun `6_unified_chat_and_voice_fallback_clipboard_transform_and_repeated_failure_escalation`() = runBlocking {
        modelManager.healthMonitor.setSimulatedOnlineState(true)
        modelManager.setCloudInferenceEnabled(true)

        val clipMgr = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipMgr.setPrimaryClip(ClipData.newPlainText("note", "Meeting postponed to 4 PM"))

        val mockClient = OkHttpClient.Builder().addInterceptor { chain ->
            val jsonResp = """
                {
                  "candidates": [{
                    "content": {
                      "role": "model",
                      "parts": [{ "text": "Meeting shaam 4 baje tak aage badh gayi hai." }]
                    }
                  }]
                }
            """.trimIndent()
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(jsonResp.toResponseBody("application/json".toMediaType()))
                .build()
        }.build()
        conversationManager.geminiTextClientOverride = GeminiTextClient(client = mockClient, aiModelManager = modelManager)

        // Voice Fallback Clipboard Translate
        val vfRes = conversationManager.generateVoiceFallbackReply(
            transcript = "clipboard ko hindi me translate karo",
            apiKey = "test-key",
            toolEngine = toolEngine
        )
        assertFalse(vfRes.isError)
        assertTrue("Voice fallback must execute clipboard transform: ${vfRes.spokenText}", vfRes.spokenText.contains("4 baje"))

        // Chat Mode Clipboard Translate
        val initialSize = conversationManager.messages.value.size
        conversationManager.processUserTextMessage(
            text = "clipboard ko hindi me translate karo",
            apiKey = "test-key",
            toolEngine = toolEngine
        )
        for (i in 0 until 40) {
            if (conversationManager.messages.value.size >= initialSize + 2) break
            delay(50)
        }
        val chatReply = conversationManager.messages.value.last().text
        assertTrue("Chat mode must execute identical clipboard transform: $chatReply", chatReply.contains("4 baje"))

        // Trigger 2 consecutive failures -> ToolSelfRecovery appends repeated-failure Hindi warning
        toolEngine.executeStructured("brokenAuditTool", buildJsonObject {}, makeTurn("brokenAuditTool"))
        val secondFail = toolEngine.executeStructured("brokenAuditTool", buildJsonObject {}, makeTurn("brokenAuditTool"))
        val explained = ToolSelfRecovery.buildHonestFailureExplanation("brokenAuditTool", secondFail, ToolFailureReason.TOOL_NOT_REGISTERED)
        assertTrue("Repeated failure escalation expected, got: $explained", explained.contains("2 baar se fail"))
    }

    @Test
    fun `7_live_session_manager_sends_structured_metadata_and_reports_fallback_failures`() = runBlocking {
        Shadows.shadowOf(app).denyPermissions(Manifest.permission.READ_PHONE_STATE)
        val setupReady = CountDownLatch(1)
        val toolResponseSent = CountDownLatch(1)

        LiveAuditWsServer(
            toolCallJson = """{"toolCall":{"functionCalls":[{"id":"call_sim_live","name":"getSimCardInfo","args":{}}]}}""",
            onToolResponse = { toolResponseSent.countDown() }
        ).use { server ->
            val liveManager = LiveSessionManager(
                context = context,
                toolEngine = toolEngine,
                onAudioOut = { _, _ -> },
                onStateChange = { state ->
                    if (state == RafelVoiceState.LISTENING && RafelLiveDiagnostics.setupComplete.value) {
                        setupReady.countDown()
                    }
                }
            )
            liveManager.wsEndpointOverride = "ws://127.0.0.1:${server.port}/ws/BidiGenerateContent"
            liveManager.startSession()

            assertTrue("Expected Live setupComplete", setupReady.await(5, TimeUnit.SECONDS))
            assertTrue("Expected Live toolResponse frame", toolResponseSent.await(5, TimeUnit.SECONDS))

            val json = Json { ignoreUnknownKeys = true }
            val respFrame = json.parseToJsonElement(server.receivedResponses.first()).jsonObject
            val fnResp = respFrame["toolResponse"]!!.jsonObject["functionResponses"]!!.jsonArray[0].jsonObject["response"]!!.jsonObject

            assertEquals("NEEDS_PERMISSION", fnResp["status"]!!.jsonPrimitive.content)
            assertFalse(fnResp["ok"]!!.jsonPrimitive.boolean)
            assertTrue(fnResp["needsPermission"]!!.jsonPrimitive.boolean)
            assertEquals(Manifest.permission.READ_PHONE_STATE, fnResp["missingPermission"]!!.jsonPrimitive.content)
            assertEquals("PERMISSION_MISSING", fnResp["failureReason"]!!.jsonPrimitive.content)

            // Also verify Live missed-action fallback records honest Hindi explanation on failure/missing permission
            val beforeMsgs = conversationManager.messages.value.size
            liveManager.onTurnAudioStart()
            liveManager.maybeExecuteMissedVoiceActionOnTurnComplete(
                LiveSessionManager.ActiveUserTurn(
                    turnId = "turn_missed_sim",
                    startTimeMs = System.currentTimeMillis(),
                    transcript = "sim info batao"
                )
            )
            for (i in 0 until 40) {
                if (conversationManager.messages.value.size > beforeMsgs) break
                delay(50)
            }
            assertTrue("Missed Live fallback failure must report honest explanation to conversation", conversationManager.messages.value.size > beforeMsgs)
            assertTrue(conversationManager.messages.value.last().text.contains("READ_PHONE_STATE"))

            liveManager.stopSession()
        }
    }

    private class LiveAuditWsServer(
        private val toolCallJson: String,
        private val onToolResponse: () -> Unit
    ) : Closeable {
        private val serverSocket = ServerSocket(0)
        val port: Int = serverSocket.localPort
        private val running = AtomicBoolean(true)
        private val executor = Executors.newCachedThreadPool()
        val receivedResponses = CopyOnWriteArrayList<String>()

        init {
            executor.submit {
                while (running.get()) {
                    try {
                        val sock = serverSocket.accept()
                        executor.submit { handleClient(sock) }
                    } catch (_: Exception) {
                        break
                    }
                }
            }
        }

        private fun handleClient(socket: Socket) {
            socket.use { sock ->
                sock.soTimeout = 5000
                val input = sock.getInputStream()
                val output = sock.getOutputStream()

                readHttpHeaderLine(input) ?: return
                val headers = mutableMapOf<String, String>()
                while (true) {
                    val line = readHttpHeaderLine(input) ?: break
                    if (line.isEmpty()) break
                    val idx = line.indexOf(':')
                    if (idx > 0) headers[line.substring(0, idx).trim().lowercase()] = line.substring(idx + 1).trim()
                }
                val key = headers["sec-websocket-key"] ?: return
                val acceptSeed = key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"
                val sha1 = MessageDigest.getInstance("SHA-1").digest(acceptSeed.toByteArray(Charsets.UTF_8))
                val acceptKey = Base64.encodeToString(sha1, Base64.NO_WRAP)
                output.write(
                    ("HTTP/1.1 101 Switching Protocols\r\n" +
                        "Upgrade: websocket\r\nConnection: Upgrade\r\n" +
                        "Sec-WebSocket-Accept: $acceptKey\r\n\r\n").toByteArray(Charsets.UTF_8)
                )
                output.flush()

                readWsFrame(input) ?: return
                writeWsTextFrame(output, """{"setupComplete":{}}""")
                Thread.sleep(25)
                writeWsTextFrame(output, """{"serverContent":{"inputTranscription":{"text":"sim info batao"}}}""")
                Thread.sleep(20)
                writeWsTextFrame(output, toolCallJson)

                while (running.get()) {
                    val frame = readWsFrame(input) ?: break
                    if (frame.contains("toolResponse")) {
                        receivedResponses.add(frame)
                        onToolResponse()
                        writeWsTextFrame(output, """{"serverContent":{"turnComplete":true}}""")
                        break
                    }
                }
            }
        }

        private fun readHttpHeaderLine(input: InputStream): String? {
            val buf = ByteArrayOutputStream()
            while (true) {
                val b = input.read()
                if (b < 0) return if (buf.size() == 0) null else buf.toString(Charsets.UTF_8.name())
                if (b == '\n'.code) break
                if (b != '\r'.code) buf.write(b)
            }
            return buf.toString(Charsets.UTF_8.name())
        }

        private fun readWsFrame(input: InputStream): String? {
            val b1 = input.read()
            if (b1 < 0) return null
            val b2 = input.read()
            if (b2 < 0) return null
            val masked = (b2 and 0x80) != 0
            var len = (b2 and 0x7F).toLong()
            if (len == 126L) {
                val hi = input.read()
                val lo = input.read()
                if (hi < 0 || lo < 0) return null
                len = ((hi shl 8) or lo).toLong()
            } else if (len == 127L) {
                var v = 0L
                for (i in 0 until 8) {
                    val b = input.read()
                    if (b < 0) return null
                    v = (v shl 8) or b.toLong()
                }
                len = v
            }
            val mask = ByteArray(4)
            if (masked) {
                var off = 0
                while (off < 4) {
                    val n = input.read(mask, off, 4 - off)
                    if (n <= 0) return null
                    off += n
                }
            }
            val payload = ByteArray(len.toInt())
            var off = 0
            while (off < payload.size) {
                val n = input.read(payload, off, payload.size - off)
                if (n <= 0) return null
                off += n
            }
            if (masked) {
                for (i in payload.indices) {
                    payload[i] = (payload[i].toInt() xor mask[i % 4].toInt()).toByte()
                }
            }
            return String(payload, Charsets.UTF_8)
        }

        private fun writeWsTextFrame(output: OutputStream, text: String) {
            val bytes = text.toByteArray(Charsets.UTF_8)
            val out = ByteArrayOutputStream()
            out.write(0x81)
            when {
                bytes.size <= 125 -> out.write(bytes.size)
                bytes.size <= 65535 -> {
                    out.write(126)
                    out.write((bytes.size shr 8) and 0xFF)
                    out.write(bytes.size and 0xFF)
                }
                else -> {
                    out.write(127)
                    val len = bytes.size.toLong()
                    for (shift in 56 downTo 0 step 8) {
                        out.write(((len ushr shift) and 0xFFL).toInt())
                    }
                }
            }
            out.write(bytes)
            output.write(out.toByteArray())
            output.flush()
        }

        override fun close() {
            running.set(false)
            runCatching { serverSocket.close() }
            executor.shutdownNow()
        }
    }
}
