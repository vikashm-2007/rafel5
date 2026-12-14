package com.example.live

import android.Manifest
import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.ContactsContract
import android.util.Base64
import androidx.test.core.app.ApplicationProvider
import com.example.ai.router.AIModelManager
import com.example.phone.PhoneControlManager
import com.example.tools.AssistantIntent
import com.example.tools.AssistantIntentRouter
import com.example.tools.ToolExecutionEngine
import com.example.tools.ToolSafetyGate
import com.example.tools.UserTurnContext
import com.example.voice.RafelLiveDiagnostics
import com.example.voice.RafelVoiceState
import com.example.voice.VoiceActivityDetector
import kotlinx.coroutines.delay
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver
import org.robolectric.shadows.ShadowLog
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
class StuckThinkingAndActionRegressionTest {

    private lateinit var context: Context
    private lateinit var modelManager: AIModelManager

    @Before
    fun setUp() {
        ShadowLog.clear()
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences("RafelPrefs", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("rafel_settings", Context.MODE_PRIVATE).edit().clear().commit()
        com.example.ai.security.SecureApiKeyStore.clearApiKey(context)
        context.getSharedPreferences("rafel_settings", Context.MODE_PRIVATE).edit()
            .putString("gemini_api_key", "regression-test-key")
            .commit()

        AIModelManager.resetInstanceForTesting()
        modelManager = AIModelManager.getInstance(context)
        modelManager.setCloudInferenceEnabled(true)
        modelManager.healthMonitor.setSimulatedOnlineState(true)
    }

    @After
    fun tearDown() {
        com.example.ai.security.SecureApiKeyStore.clearApiKey(context)
        modelManager.healthMonitor.setSimulatedOnlineState(null)
        AIModelManager.resetInstanceForTesting()
    }

    @Test
    fun testClearMessageCacheSchemaContainsProperties() {
        val sessionManager = LiveSessionManager(
            context = context,
            toolEngine = ToolExecutionEngine(context),
            onAudioOut = { _, _ -> }
        )
        val setup = sessionManager.buildSetupMessageJson()
        val decls = setup["setup"]!!.jsonObject["tools"]!!.jsonArray[0]
            .jsonObject["functionDeclarations"]!!.jsonArray
        val clearCacheDecl = decls.firstOrNull {
            it.jsonObject["name"]?.jsonPrimitive?.content == "clearMessageCache"
        }?.jsonObject
        assertNotNull("clearMessageCache declaration must exist", clearCacheDecl)
        val params = clearCacheDecl!!["parameters"]!!.jsonObject
        assertTrue(
            "clearMessageCache parameters must include properties object",
            params.containsKey("properties")
        )
    }

    @Test
    fun testLiveSessionManager_ToolCallGatingAndWatchdogPauseDuringSlowToolExecution() {
        val toolStarted = CountDownLatch(1)
        val toolResponseReceived = CountDownLatch(1)
        val setupReady = CountDownLatch(1)

        val slowEngine = object : ToolExecutionEngine(context) {
            override suspend fun execute(
                name: String,
                args: JsonObject,
                turnContext: UserTurnContext?
            ): String {
                toolStarted.countDown()
                delay(900L)
                return "SUCCESS: Opened $name"
            }
        }

        LocalTestWsServer(
            scriptedToolCallJson = """{"toolCall":{"functionCalls":[{"id":"call_slow_1","name":"openApp","args":{"appName":"YouTube"}}]}}""",
            onToolResponse = { toolResponseReceived.countDown() }
        ).use { server ->
            val sessionManager = LiveSessionManager(
                context = context,
                toolEngine = slowEngine,
                onAudioOut = { _, _ -> },
                onStateChange = { state ->
                    if (state == RafelVoiceState.LISTENING && RafelLiveDiagnostics.setupComplete.value) {
                        setupReady.countDown()
                    }
                }
            )
            // Short watchdog timeout (350ms) < slow tool duration (900ms) proves watchdog is paused/cancelled during tool execution.
            sessionManager.responseStartTimeoutMs = 350L
            sessionManager.wsEndpointOverride = "ws://127.0.0.1:${server.port}/ws/BidiGenerateContent"
            sessionManager.startSession()

            assertTrue("Expected WebSocket setupComplete", setupReady.await(5, TimeUnit.SECONDS))
            assertTrue("Expected slow tool execution to start", toolStarted.await(5, TimeUnit.SECONDS))

            // While tool execution is in flight (during the 900ms delay):
            assertTrue("hasPendingToolCall must be true while tool runs", sessionManager.hasPendingToolCall())

            val beforeBytes = sessionManager.getCurrentTurnAudioBytes()
            sessionManager.sendAudioData(ShortArray(640) { 900 }, 640)
            assertEquals("Audio streaming must be gated while tool call is pending", beforeBytes, sessionManager.getCurrentTurnAudioBytes())

            sessionManager.sendImageFrame("ZmFrZV9qcGVn")
            sessionManager.sendTurnComplete()
            assertFalse("sendProactiveTurn must be gated while tool call is pending", sessionManager.sendProactiveTurn("Hello"))

            // Wait for tool execution (900ms) to finish and toolResponse to arrive without watchdog timeout/reconnect.
            assertTrue("Expected toolResponse after slow tool completion", toolResponseReceived.await(5, TimeUnit.SECONDS))
            Thread.sleep(100)

            assertFalse("hasPendingToolCall must clear after toolResponse is sent", sessionManager.hasPendingToolCall())
            assertEquals("Watchdog must not reconnect mid-tool execution", 1, server.connectionCount.get())
            assertEquals("Expected 1 toolResponse frame", 1, server.receivedToolResponses.size)
            assertTrue(
                "No realtimeInput frames may leak while tool call was pending, got: ${server.receivedRealtimeInputs}",
                server.receivedRealtimeInputs.isEmpty()
            )

            val diagLogs = ShadowLog.getLogsForTag("RAFEL-DIAGNOSTIC").map { it.msg }
            assertFalse(
                "Watchdog TURN_TIMEOUT must not fire while tool is executing",
                diagLogs.any { it.contains("TURN_TIMEOUT") }
            )

            sessionManager.stopSession()
        }
    }

    @Test
    fun testLiveSessionManager_BatchesMultipleFunctionCallsIntoOneToolResponse() {
        val toolResponseReceived = CountDownLatch(1)
        val setupReady = CountDownLatch(1)

        val fastEngine = object : ToolExecutionEngine(context) {
            override suspend fun execute(
                name: String,
                args: JsonObject,
                turnContext: UserTurnContext?
            ): String = "OK:$name"
        }

        LocalTestWsServer(
            scriptedToolCallJson = """{"toolCall":{"functionCalls":[{"id":"c1","name":"openApp","args":{"appName":"YouTube"}},{"id":"c2","name":"getDeviceStatus","args":{"type":"battery"}}]}}""",
            onToolResponse = { toolResponseReceived.countDown() }
        ).use { server ->
            val sessionManager = LiveSessionManager(
                context = context,
                toolEngine = fastEngine,
                onAudioOut = { _, _ -> },
                onStateChange = { state ->
                    if (state == RafelVoiceState.LISTENING && RafelLiveDiagnostics.setupComplete.value) {
                        setupReady.countDown()
                    }
                }
            )
            sessionManager.wsEndpointOverride = "ws://127.0.0.1:${server.port}/ws/BidiGenerateContent"
            sessionManager.startSession()

            assertTrue("Expected WebSocket setupComplete", setupReady.await(5, TimeUnit.SECONDS))
            assertTrue("Expected batched toolResponse", toolResponseReceived.await(5, TimeUnit.SECONDS))

            assertEquals(1, server.receivedToolResponses.size)
            val json = Json { ignoreUnknownKeys = true }
            val responses = json.parseToJsonElement(server.receivedToolResponses.first())
                .jsonObject["toolResponse"]!!
                .jsonObject["functionResponses"]!!
                .jsonArray
            assertEquals("Both calls must be batched in one toolResponse", 2, responses.size)
            assertEquals("c1", responses[0].jsonObject["id"]?.jsonPrimitive?.content)
            assertEquals("c2", responses[1].jsonObject["id"]?.jsonPrimitive?.content)

            sessionManager.stopSession()
        }
    }

    @Test
    fun testPhoneControlManager_FindContactsDeduplicatesNormalizedPhoneNumbers() {
        Shadows.shadowOf(context as Application).grantPermissions(Manifest.permission.READ_CONTACTS)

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
                // Same subscriber number formatted 3 different ways (+91, leading 0, 10-digit)
                cursor.addRow(arrayOf("Rahul", "+91 98765 43210"))
                cursor.addRow(arrayOf("Rahul", "09876543210"))
                cursor.addRow(arrayOf("Rahul", "9876543210"))
                // Two genuinely distinct numbers for Amit
                cursor.addRow(arrayOf("Amit", "+91 98111 22222"))
                cursor.addRow(arrayOf("Amit", "+91 98111 33333"))
                return cursor
            }

            override fun getType(uri: Uri): String? = null
            override fun insert(uri: Uri, values: ContentValues?): Uri? = null
            override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
            override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
        }
        provider.attachInfo(context, ProviderInfo().apply {
            authority = ContactsContract.AUTHORITY
        })
        ShadowContentResolver.registerProviderInternal(ContactsContract.AUTHORITY, provider)

        val phoneControl = PhoneControlManager(context)
        val rahulMatches = phoneControl.findContacts("Rahul")
        assertEquals("Duplicate +91/0/10-digit numbers must deduplicate to 1 match", 1, rahulMatches.size)

        val amitMatches = phoneControl.findContacts("Amit")
        assertEquals("Distinct numbers for Amit must remain 2 matches", 2, amitMatches.size)
    }

    @Test
    fun testAssistantIntentRouterAndSafetyGate_HinglishAsrWhatsAppAndYouTubeVariants() {
        // 1. ASR typo "whatapp par rahul ko hello bhejo"
        val whatappRes = AssistantIntentRouter.classifyIntent("whatapp par rahul ko hello bhejo")
        assertEquals(AssistantIntent.SEND_WHATSAPP, whatappRes.intent)
        assertTrue(whatappRes.explicitAction)
        val whatappGate = ToolSafetyGate.evaluate(
            "sendWhatsAppMessage",
            buildJsonObject {
                put("contactName", "Rahul")
                put("message", "hello")
            },
            "whatapp par rahul ko hello bhejo"
        )
        assertTrue("SafetyGate must allow ASR 'whatapp' WhatsApp command: ${whatappGate.reason}", whatappGate.allowed)

        // 2. English message-first: "send hi to rahul on whatsapp"
        val enMsgFirst = AssistantIntentRouter.classifyIntent("send hi to rahul on whatsapp")
        assertEquals(AssistantIntent.SEND_WHATSAPP, enMsgFirst.intent)
        assertTrue(enMsgFirst.explicitAction)
        assertEquals("rahul", enMsgFirst.target?.lowercase())
        assertEquals("hi", enMsgFirst.secondaryData?.lowercase())
        val enGate = ToolSafetyGate.evaluate(
            "sendWhatsAppMessage",
            buildJsonObject {
                put("contactName", "Rahul")
                put("message", "hi")
            },
            "send hi to rahul on whatsapp"
        )
        assertTrue("SafetyGate must allow 'send hi to rahul on whatsapp': ${enGate.reason}", enGate.allowed)

        // 3. Compound khol-ke command: "whatsapp khol ke rahul ko hello bhejo"
        val kholKe = AssistantIntentRouter.classifyIntent("whatsapp khol ke rahul ko hello bhejo")
        assertEquals(AssistantIntent.SEND_WHATSAPP, kholKe.intent)
        assertTrue(kholKe.explicitAction)
        assertEquals("rahul", kholKe.target?.lowercase())
        assertEquals("hello", kholKe.secondaryData?.lowercase())

        // 4. YouTube shorthand without trailing verb: "youtube par arijit singh", "youtube me ...", "utube par ..."
        val ytRes = AssistantIntentRouter.classifyIntent("youtube par arijit singh")
        assertEquals(AssistantIntent.SEARCH_YOUTUBE, ytRes.intent)
        assertTrue(ytRes.explicitAction)
        assertEquals("arijit singh", ytRes.target?.lowercase())
        val ytGate = ToolSafetyGate.evaluate(
            "searchYouTube",
            buildJsonObject { put("query", "arijit singh") },
            "youtube par arijit singh"
        )
        assertTrue("SafetyGate must allow 'youtube par arijit singh': ${ytGate.reason}", ytGate.allowed)

        val ytMeRes = AssistantIntentRouter.classifyIntent("youtube me arijit singh")
        assertEquals(AssistantIntent.SEARCH_YOUTUBE, ytMeRes.intent)
        assertTrue(ytMeRes.explicitAction)
        assertEquals("arijit singh", ytMeRes.target?.lowercase())
        val ytMeGate = ToolSafetyGate.evaluate(
            "searchYouTube",
            buildJsonObject { put("query", "arijit singh") },
            "youtube me arijit singh"
        )
        assertTrue("SafetyGate must allow 'youtube me arijit singh': ${ytMeGate.reason}", ytMeGate.allowed)

        val utubeRes = AssistantIntentRouter.classifyIntent("utube par lofi beats")
        assertEquals(AssistantIntent.SEARCH_YOUTUBE, utubeRes.intent)
        assertTrue(utubeRes.explicitAction)
        assertEquals("lofi beats", utubeRes.target?.lowercase())
        val utubeGate = ToolSafetyGate.evaluate(
            "searchYouTube",
            buildJsonObject { put("query", "lofi beats") },
            "utube par lofi beats"
        )
        assertTrue("SafetyGate must allow 'utube par lofi beats': ${utubeGate.reason}", utubeGate.allowed)

        // Trailing open/launch words must NOT trigger searchYouTube
        for (nonSearchPhrase in listOf("youtube me kholo", "utube par open", "youtube mein launch")) {
            val res = AssistantIntentRouter.classifyIntent(nonSearchPhrase)
            assertNotEquals("'$nonSearchPhrase' must not trigger SEARCH_YOUTUBE", AssistantIntent.SEARCH_YOUTUBE, res.intent)
            val gate = ToolSafetyGate.evaluate(
                "searchYouTube",
                buildJsonObject { put("query", "kholo") },
                nonSearchPhrase
            )
            assertFalse("SafetyGate must deny searchYouTube for '$nonSearchPhrase'", gate.allowed)
        }

        // 5. Greetings still never trigger tools
        val greeting = AssistantIntentRouter.classifyIntent("hello")
        assertEquals(AssistantIntent.GREETING, greeting.intent)
        assertFalse(greeting.explicitAction)
        assertFalse(
            ToolSafetyGate.evaluate(
                "sendWhatsAppMessage",
                buildJsonObject {
                    put("contactName", "Rahul")
                    put("message", "hello")
                },
                "hello"
            ).allowed
        )
    }

    @Test
    fun testLiveSessionManager_MapSafeFallbackVoiceActionParameters() {
        val sessionManager = LiveSessionManager(
            context = context,
            toolEngine = ToolExecutionEngine(context),
            onAudioOut = { _, _ -> }
        )

        val torchOn = sessionManager.mapSafeFallbackVoiceAction("turn on torch")
        assertNotNull(torchOn)
        assertEquals("toggleTorch", torchOn!!.first)
        assertEquals("on", torchOn.second["state"]?.jsonPrimitive?.content)
        assertFalse(torchOn.second.containsKey("enable"))

        val torchOff = sessionManager.mapSafeFallbackVoiceAction("torch off")
        assertNotNull(torchOff)
        assertEquals("toggleTorch", torchOff!!.first)
        assertEquals("off", torchOff.second["state"]?.jsonPrimitive?.content)
        assertFalse(torchOff.second.containsKey("enable"))

        val volUp = sessionManager.mapSafeFallbackVoiceAction("volume up")
        assertNotNull(volUp)
        assertEquals("adjustVolume", volUp!!.first)
        assertEquals("up", volUp.second["direction"]?.jsonPrimitive?.content)

        val volDown = sessionManager.mapSafeFallbackVoiceAction("volume down")
        assertNotNull(volDown)
        assertEquals("adjustVolume", volDown!!.first)
        assertEquals("down", volDown.second["direction"]?.jsonPrimitive?.content)

        val browserOpen = sessionManager.mapSafeFallbackVoiceAction("open https://example.com in browser")
        assertNotNull(browserOpen)
        assertEquals("openInBrowser", browserOpen!!.first)
        assertEquals("https://example.com", browserOpen.second["url"]?.jsonPrimitive?.content)
        assertFalse(browserOpen.second.containsKey("urlOrQuery"))

        val waFallback = sessionManager.mapSafeFallbackVoiceAction("WhatsApp par Rahul ko hello bhejo")
        assertNotNull("Expected WhatsApp safe draft fallback mapping", waFallback)
        assertEquals("sendWhatsAppMessage", waFallback!!.first)
        assertEquals("Rahul", waFallback.second["contactName"]?.jsonPrimitive?.content)
        assertEquals("hello", waFallback.second["message"]?.jsonPrimitive?.content)
        assertEquals("false", waFallback.second["sendNow"]?.jsonPrimitive?.content)
    }

    @Test
    fun testToolSafetyGate_PartialLiveTranscriptAuthorizationVsStrictTextTurns() {
        // 1. Live streaming turn (turn_live_*) with partial transcript missing trailing verb -> ALLOWED
        val executedIds = mutableSetOf<String>()
        val partialWaLive = UserTurnContext(
            userTurnId = "turn_live_101",
            transcript = "WhatsApp par Rahul",
            toolCallId = "call_live_wa_1",
            executedToolCallIds = executedIds
        )
        assertTrue(
            "Partial live WhatsApp turn must be allowed",
            ToolSafetyGate.evaluate(
                "sendWhatsAppMessage",
                buildJsonObject {
                    put("contactName", "Rahul")
                    put("message", "hello")
                },
                partialWaLive
            ).allowed
        )

        val partialYtLive = UserTurnContext("turn_live_102", "Arijit Singh", "call_live_yt_1")
        assertTrue(
            "Partial live YouTube turn must be allowed",
            ToolSafetyGate.evaluate(
                "searchYouTube",
                buildJsonObject { put("query", "Arijit Singh") },
                partialYtLive
            ).allowed
        )

        val partialOpenLive = UserTurnContext("turn_live_103", "Instagram", "call_live_open_1")
        assertTrue(
            "Partial live openApp turn must be allowed",
            ToolSafetyGate.evaluate(
                "openApp",
                buildJsonObject { put("appName", "Instagram") },
                partialOpenLive
            ).allowed
        )

        val partialCallLive = UserTurnContext("turn_live_104", "Rahul ko", "call_live_call_1")
        assertTrue(
            "Partial live call turn must be allowed",
            ToolSafetyGate.evaluate(
                "searchAndCallContact",
                buildJsonObject { put("contactName", "Rahul") },
                partialCallLive
            ).allowed
        )

        val partialSmsLive = UserTurnContext("turn_live_105", "Amit ko", "call_live_sms_1")
        assertTrue(
            "Partial live SMS turn must be allowed",
            ToolSafetyGate.evaluate(
                "sendSms",
                buildJsonObject {
                    put("contactName", "Amit")
                    put("message", "coming")
                },
                partialSmsLive
            ).allowed
        )

        val partialComposeLive = UserTurnContext("turn_live_106", "Telegram par Priya", "call_live_comp_1")
        assertTrue(
            "Partial live composeMessage turn must be allowed",
            ToolSafetyGate.evaluate(
                "composeMessage",
                buildJsonObject {
                    put("platform", "Telegram")
                    put("recipient", "Priya")
                    put("message", "hi")
                },
                partialComposeLive
            ).allowed
        )

        // Duplicate toolCallId on the same turn_live_* must STILL be denied
        assertFalse(
            "Duplicate toolCallId on turn_live_* must remain denied",
            ToolSafetyGate.evaluate(
                "sendWhatsAppMessage",
                buildJsonObject {
                    put("contactName", "Rahul")
                    put("message", "hello")
                },
                partialWaLive
            ).allowed
        )

        // 2. Greetings, casual statements, cancel commands, and pure app launches MUST STILL BE DENIED even on turn_live_*
        assertFalse(
            "Pure greeting on turn_live_* must be denied",
            ToolSafetyGate.evaluate(
                "sendWhatsAppMessage",
                buildJsonObject {
                    put("contactName", "Rahul")
                    put("message", "hi")
                },
                UserTurnContext("turn_live_201", "what's up", "call_greet_1")
            ).allowed
        )
        assertFalse(
            "Casual statement on turn_live_* must be denied",
            ToolSafetyGate.evaluate(
                "searchAndCallContact",
                buildJsonObject { put("contactName", "Rahul") },
                UserTurnContext("turn_live_202", "Rahul ghar par hai", "call_casual_1")
            ).allowed
        )
        assertFalse(
            "Cancel command on turn_live_* must be denied",
            ToolSafetyGate.evaluate(
                "sendWhatsAppMessage",
                buildJsonObject {
                    put("contactName", "Rahul")
                    put("message", "hi")
                },
                UserTurnContext("turn_live_203", "cancel", "call_cancel_1")
            ).allowed
        )
        assertFalse(
            "Pure app launch 'WhatsApp kholo' must be denied for sendWhatsAppMessage even on turn_live_*",
            ToolSafetyGate.evaluate(
                "sendWhatsAppMessage",
                buildJsonObject {
                    put("contactName", "Rahul")
                    put("message", "")
                },
                UserTurnContext("turn_live_204", "WhatsApp kholo", "call_open_only_1")
            ).allowed
        )

        // 3. Strict Chat / text / compat turns MUST STILL DENY incomplete transcripts without explicit action verb
        assertFalse(
            "text_* turn without verb must stay strictly denied",
            ToolSafetyGate.evaluate(
                "sendWhatsAppMessage",
                buildJsonObject {
                    put("contactName", "Rahul")
                    put("message", "hello")
                },
                UserTurnContext("text_301", "WhatsApp par Rahul", "call_text_1")
            ).allowed
        )
        assertFalse(
            "turn_compat without verb must stay strictly denied",
            ToolSafetyGate.evaluate(
                "searchAndCallContact",
                buildJsonObject { put("contactName", "Rahul") },
                "Rahul ko"
            ).allowed
        )
    }

    @Test
    fun testExpandedWhatsAppAndYouTubeAsrNormalization() {
        // Standalone greetings must remain GREETING
        assertEquals(AssistantIntent.GREETING, AssistantIntentRouter.classifyIntent("what's up").intent)
        assertEquals(AssistantIntent.GREETING, AssistantIntentRouter.classifyIntent("whats up").intent)
        assertEquals(AssistantIntent.GREETING, AssistantIntentRouter.classifyIntent("whatsup").intent)

        // WhatsApp ASR homophones & Devanagari variants in messaging context
        val waVariants = listOf(
            "whats up par rahul ko hello bhejo",
            "what's up me rahul ko hi bhejo",
            "whatsup par rahul ko kal milte hain bhejo",
            "व्हॉट्सऐप पर राहुल को हेलो भेजो",
            "व्हॉट्सएप पर राहुल को हेलो भेजो",
            "वट्सअप पर राहुल को हेलो भेजो",
            "वाट्सअप पर राहुल को हेलो भेजो"
        )
        for (phrase in waVariants) {
            val res = AssistantIntentRouter.classifyIntent(phrase)
            assertEquals("Expected SEND_WHATSAPP for '$phrase'", AssistantIntent.SEND_WHATSAPP, res.intent)
            assertTrue(
                "ToolSafetyGate must allow '$phrase'",
                ToolSafetyGate.evaluate(
                    "sendWhatsAppMessage",
                    buildJsonObject {
                        put("contactName", "Rahul")
                        put("message", "hello")
                    },
                    phrase
                ).allowed
            )
        }

        // YouTube ASR & Devanagari variants
        val ytVariants = listOf(
            "u tube par lofi beats",
            "youtobe par arijit singh",
            "युट्यूब पर अरिजीत सिंह",
            "युट्युब पर भजन",
            "यूटुब पर डीजे सॉन्ग"
        )
        for (phrase in ytVariants) {
            val res = AssistantIntentRouter.classifyIntent(phrase)
            assertEquals("Expected SEARCH_YOUTUBE for '$phrase'", AssistantIntent.SEARCH_YOUTUBE, res.intent)
            assertTrue(
                "ToolSafetyGate must allow '$phrase'",
                ToolSafetyGate.evaluate(
                    "searchYouTube",
                    buildJsonObject { put("query", res.target ?: "music") },
                    phrase
                ).allowed
            )
        }
    }

    @Test
    fun testLiveSessionManager_JsonErrorBeforeSetupRetriesMinimalSetupOnSameModel() {
        val setupReady = CountDownLatch(1)

        LocalTestWsServer(
            scriptedToolCallJson = "",
            onToolResponse = {},
            rejectFirstSetupWithJsonError = true
        ).use { server ->
            val sessionManager = LiveSessionManager(
                context = context,
                toolEngine = ToolExecutionEngine(context),
                onAudioOut = { _, _ -> },
                onStateChange = { state ->
                    if (state == RafelVoiceState.LISTENING && RafelLiveDiagnostics.setupComplete.value) {
                        setupReady.countDown()
                    }
                }
            )
            sessionManager.wsEndpointOverride = "ws://127.0.0.1:${server.port}/ws/BidiGenerateContent"
            sessionManager.startSession()

            assertTrue("Expected minimal-setup fallback to reach setupComplete", setupReady.await(6, TimeUnit.SECONDS))
            assertEquals(
                "Must stay on active primary model during minimal-setup retry before switching models",
                com.example.voice.VoiceConfig.GEMINI_LIVE_MODEL,
                sessionManager.getActiveModel()
            )
            assertTrue("Expected 2 setup attempts (full + minimal fallback)", server.receivedSetupPayloads.size >= 2)
            val firstSetup = server.receivedSetupPayloads[0]
            val secondSetup = server.receivedSetupPayloads[1]
            assertTrue("Initial setup should include functionDeclarations", firstSetup.contains("functionDeclarations"))
            assertTrue("Initial setup should include realtimeInputConfig", firstSetup.contains("realtimeInputConfig"))
            assertFalse("Standard v1beta Live setup must omit unsupported thinkingConfig", firstSetup.contains("\"thinkingConfig\""))
            assertFalse("Standard v1beta Live setup must not mix googleSearch with functionDeclarations", firstSetup.contains("\"googleSearch\""))
            assertFalse("Minimal fallback setup must omit functionDeclarations tools", secondSetup.contains("functionDeclarations"))
            assertFalse("Minimal fallback setup must omit realtimeInputConfig", secondSetup.contains("realtimeInputConfig"))
            assertTrue("Minimal fallback setup must select safe voice Aoede", secondSetup.contains("\"voiceName\":\"Aoede\""))
            assertEquals("NONE", RafelLiveDiagnostics.lastWebSocketError.value)

            sessionManager.stopSession()
        }
    }

    @Test
    fun testPhoneControlManager_LogsBalRestrictedDiagnosticWhenBackgroundedOnApi34Plus() {
        ShadowLog.clear()
        val intent = android.content.Intent(android.content.Intent.ACTION_VIEW, Uri.parse("https://example.com"))
        PhoneControlManager.startActivitySafe(context, intent)

        assertTrue("Expected lastLaunchBalRestricted=true when Accessibility & overlays are off on API 36", PhoneControlManager.lastLaunchBalRestricted)
        val balLogs = ShadowLog.getLogsForTag("RAFEL_BAL").map { it.msg }
        assertTrue(
            "Expected BAL_RESTRICTED diagnostic log, got: $balLogs",
            balLogs.any { it.contains("BAL_RESTRICTED: Enable Rafel Accessibility Service for background launches") }
        )
    }

    @Test
    fun testVoiceActivityDetector_StalledWaitingForAiUnlocksWithNormalSpeech() {
        var fakeClockMs = 1000L
        var bargeInCount = 0
        var speechStartCount = 0
        var speechChunksCount = 0

        val vad = VoiceActivityDetector(
            onSpeechStart = { speechStartCount++ },
            onSpeechChunk = { _, _ -> speechChunksCount++ },
            onSpeechEnd = {},
            onBargeInDetected = { bargeInCount++ },
            clockMs = { fakeClockMs }
        )

        val quietBuffer = ShortArray(640) { 60 }
        // Normal speech: > SPEECH_THRESHOLD (450.0) and < BARGE_IN_THRESHOLD (1750.0)
        val normalSpeechBuffer = ShortArray(640) { 750 }

        // Enter WAITING_FOR_AI at t=1000ms
        vad.processFrame(quietBuffer, 640, isAiSpeaking = false, isWaitingForAi = true)

        // Before 3500ms stall threshold (t=1500ms), normal speech should NOT break out of WAITING_FOR_AI
        fakeClockMs = 1500L
        vad.processFrame(normalSpeechBuffer, 640, isAiSpeaking = false, isWaitingForAi = true)
        fakeClockMs = 1540L
        vad.processFrame(normalSpeechBuffer, 640, isAiSpeaking = false, isWaitingForAi = true)
        assertEquals("Normal speech before 3500ms stall should remain suppressed", 0, bargeInCount)

        // Reset with quiet frame still waiting
        fakeClockMs = 2000L
        vad.processFrame(quietBuffer, 640, isAiSpeaking = false, isWaitingForAi = true)

        // Advance >= 3500ms since WAITING_FOR_AI started (t=4600ms >= 1000+3500)
        fakeClockMs = 4600L
        vad.processFrame(normalSpeechBuffer, 640, isAiSpeaking = false, isWaitingForAi = true)
        assertEquals("1st stalled normal-speech chunk should require 2 consecutive chunks", 0, bargeInCount)

        fakeClockMs = 4640L
        vad.processFrame(normalSpeechBuffer, 640, isAiSpeaking = false, isWaitingForAi = true)
        assertEquals("2nd stalled normal-speech chunk must unlock WAITING_FOR_AI", 1, bargeInCount)
        assertEquals(1, speechStartCount)
        assertTrue("Speech chunk must forward upon stalled unlock", speechChunksCount >= 1)
    }

    private class LocalTestWsServer(
        private val scriptedToolCallJson: String,
        private val onToolResponse: () -> Unit,
        private val rejectFirstSetupWithJsonError: Boolean = false
    ) : Closeable {
        private val serverSocket = ServerSocket(0)
        val port: Int = serverSocket.localPort
        private val running = AtomicBoolean(true)
        private val executor = Executors.newCachedThreadPool()
        val connectionCount = AtomicInteger(0)
        val receivedSetupPayloads = CopyOnWriteArrayList<String>()
        val receivedToolResponses = CopyOnWriteArrayList<String>()
        val receivedRealtimeInputs = CopyOnWriteArrayList<String>()

        init {
            executor.submit {
                while (running.get()) {
                    try {
                        val sock = serverSocket.accept()
                        connectionCount.incrementAndGet()
                        executor.submit { handleClient(sock) }
                    } catch (_: Exception) {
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

        private fun handleClient(socket: Socket) {
            socket.use { sock ->
                sock.soTimeout = 6000
                val input = sock.getInputStream()
                val output = sock.getOutputStream()

                readHttpHeaderLine(input) ?: return
                val headers = mutableMapOf<String, String>()
                while (true) {
                    val line = readHttpHeaderLine(input) ?: break
                    if (line.isEmpty()) break
                    val idx = line.indexOf(':')
                    if (idx > 0) {
                        headers[line.substring(0, idx).trim().lowercase()] = line.substring(idx + 1).trim()
                    }
                }
                if (headers["upgrade"]?.equals("websocket", ignoreCase = true) != true) return

                val key = headers["sec-websocket-key"] ?: return
                val acceptSeed = key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"
                val sha1 = MessageDigest.getInstance("SHA-1").digest(acceptSeed.toByteArray(Charsets.UTF_8))
                val acceptKey = Base64.encodeToString(sha1, Base64.NO_WRAP)
                output.write(
                    ("HTTP/1.1 101 Switching Protocols\r\n" +
                        "Upgrade: websocket\r\n" +
                        "Connection: Upgrade\r\n" +
                        "Sec-WebSocket-Accept: $acceptKey\r\n\r\n").toByteArray(Charsets.UTF_8)
                )
                output.flush()

                // Setup handshake
                val setupFrame = readWsFrame(input) ?: return
                receivedSetupPayloads.add(setupFrame)
                if (rejectFirstSetupWithJsonError && receivedSetupPayloads.size == 1) {
                    writeWsTextFrame(
                        output,
                        """{"error":{"code":400,"message":"Invalid setup field: thinkingConfig/googleSearch unsupported"}}"""
                    )
                    Thread.sleep(60)
                    return
                }
                writeWsTextFrame(output, """{"setupComplete":{}}""")
                Thread.sleep(30)

                // Send scripted toolCall if provided
                if (scriptedToolCallJson.isNotBlank()) {
                    writeWsTextFrame(output, scriptedToolCallJson)
                }

                while (running.get()) {
                    val frame = readWsFrame(input) ?: break
                    if (frame.contains("realtimeInput")) {
                        receivedRealtimeInputs.add(frame)
                    } else if (frame.contains("toolResponse")) {
                        receivedToolResponses.add(frame)
                        onToolResponse()
                        writeWsTextFrame(output, """{"serverContent":{"turnComplete":true}}""")
                    }
                }
            }
        }

        private fun readFully(input: InputStream, buf: ByteArray): Boolean {
            var offset = 0
            while (offset < buf.size) {
                val r = input.read(buf, offset, buf.size - offset)
                if (r < 0) return false
                offset += r
            }
            return true
        }

        private fun readWsFrame(input: InputStream): String? {
            val b0 = input.read()
            if (b0 < 0) return null
            val opcode = b0 and 0x0F
            if (opcode == 8) return null
            val b1 = input.read()
            if (b1 < 0) return null
            val masked = (b1 and 0x80) != 0
            var len = (b1 and 0x7F).toLong()
            if (len == 126L) {
                val ext = ByteArray(2)
                if (!readFully(input, ext)) return null
                len = (((ext[0].toInt() and 0xFF) shl 8) or (ext[1].toInt() and 0xFF)).toLong()
            } else if (len == 127L) {
                val ext = ByteArray(8)
                if (!readFully(input, ext)) return null
                var l = 0L
                for (b in ext) {
                    l = (l shl 8) or (b.toLong() and 0xFF)
                }
                len = l
            }
            val mask = ByteArray(4)
            if (masked) {
                if (!readFully(input, mask)) return null
            }
            val payload = ByteArray(len.toInt())
            if (!readFully(input, payload)) return null
            if (masked) {
                for (i in payload.indices) {
                    payload[i] = (payload[i].toInt() xor mask[i % 4].toInt()).toByte()
                }
            }
            return String(payload, Charsets.UTF_8)
        }

        private fun writeWsTextFrame(output: OutputStream, text: String) {
            val bytes = text.toByteArray(Charsets.UTF_8)
            output.write(0x81)
            if (bytes.size <= 125) {
                output.write(bytes.size)
            } else if (bytes.size <= 65535) {
                output.write(126)
                output.write((bytes.size shr 8) and 0xFF)
                output.write(bytes.size and 0xFF)
            } else {
                output.write(127)
                val len = bytes.size.toLong()
                for (i in 7 downTo 0) {
                    output.write(((len shr (i * 8)) and 0xFF).toInt())
                }
            }
            output.write(bytes)
            output.flush()
        }

        override fun close() {
            running.set(false)
            try { serverSocket.close() } catch (_: Exception) {}
            executor.shutdownNow()
        }
    }
}
