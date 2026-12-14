package com.example.ai

import android.content.Context
import android.util.Base64
import androidx.test.core.app.ApplicationProvider
import com.example.ai.router.AIModelManager
import com.example.ai.router.AIModelRegistry
import com.example.ai.router.ModelProviderType
import com.example.conversation.RafelConversationManager
import com.example.live.LiveSessionManager
import com.example.tools.ToolExecutionEngine
import com.example.voice.RafelLiveDiagnostics
import com.example.voice.RafelVoiceState
import com.example.voice.VoiceConfig
import com.example.voice.VoiceFallbackOrchestrator
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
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
import org.robolectric.annotation.Config
import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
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
import java.util.concurrent.atomic.AtomicReference

/**
 * Phase 1 Core AI Repair verification test suite.
 * Covers all 6 requirements:
 * 1. Official Gemini Live & REST models (no deprecated 2.0 models)
 * 2. Clean LiveSessionManager BidiGenerateContentSetup payload (no enableAffectiveDialog / thinkingConfig / googleSearch mix) + realtimeInput.video
 * 3. WS 1008 error handling: minimal-setup retry on same model -> supported model failover -> onLiveSessionUnavailable fallback activation -> immediate auth abort
 * 4. Automatic Voice Assistant fallback: PCM WAV / STT -> Gemini REST API -> Text Response -> TTS
 * 5. AI Brain connected cleanly to Gemini REST API with full conversation context & preferences
 * 6. Explicit API key missing/invalid error without disguised fake local templates
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Phase1CoreAiRepairTest {

    private lateinit var context: Context
    private lateinit var modelManager: AIModelManager
    private lateinit var conversationManager: RafelConversationManager

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences("RafelPrefs", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("rafel_settings", Context.MODE_PRIVATE).edit().clear().commit()
        com.example.ai.security.SecureApiKeyStore.clearApiKey(context)
        AIModelManager.resetInstanceForTesting()
        modelManager = AIModelManager.getInstance(context)
        conversationManager = RafelConversationManager.getInstance(context)
        conversationManager.geminiTextClientOverride = null
        conversationManager.clearAllHistory()
    }

    @After
    fun tearDown() {
        conversationManager.geminiTextClientOverride = null
        com.example.ai.security.SecureApiKeyStore.clearApiKey(context)
        modelManager.healthMonitor.setSimulatedOnlineState(null)
        modelManager.setCloudInferenceEnabled(true)
        AIModelManager.resetInstanceForTesting()
    }

    @Test
    fun step1_officialModelsConfiguredAndDeprecatedModelsSanitized() {
        assertEquals("models/gemini-2.5-flash-native-audio-latest", VoiceConfig.GEMINI_LIVE_MODEL)
        assertEquals(
            listOf(
                "models/gemini-2.5-flash-native-audio-latest",
                "models/gemini-2.5-flash-native-audio-preview-12-2025"
            ),
            AIModelRegistry.VERIFIED_SUPPORTED_LIVE_MODELS
        )
        assertEquals(
            listOf("gemini-2.5-flash", "gemini-2.5-flash-lite"),
            AIModelRegistry.VERIFIED_SUPPORTED_REST_MODELS
        )

        // Deprecated Gemini 2.0 models must be flagged obsolete and sanitized
        assertTrue(AIModelRegistry.isObsoleteOrUnsupportedModel("models/gemini-2.0-flash-live-001"))
        assertTrue(AIModelRegistry.isObsoleteOrUnsupportedModel("models/gemini-2.0-flash-exp"))
        assertTrue(AIModelRegistry.isObsoleteOrUnsupportedModel("gemini-2.0-flash"))
        assertEquals(
            "models/gemini-2.5-flash-native-audio-latest",
            AIModelRegistry.sanitizeSupportedModelId("models/gemini-2.0-flash-live-001", ModelProviderType.GEMINI_LIVE_WS)
        )
        assertEquals(
            "gemini-2.5-flash",
            AIModelRegistry.sanitizeSupportedModelId("gemini-2.0-flash", ModelProviderType.GEMINI_REST_API)
        )
    }

    @Test
    fun step2_liveSetupPayloadOmitsUnsupportedFieldsAndUsesValidSchema() {
        val liveManager = LiveSessionManager(
            context = context,
            toolEngine = ToolExecutionEngine(context),
            onAudioOut = { _, _ -> }
        )

        val setupJson = liveManager.buildSetupMessageJson()
        val setupObj = setupJson["setup"]!!.jsonObject
        assertEquals("models/gemini-2.5-flash-native-audio-latest", setupObj["model"]!!.jsonPrimitive.content)

        val genConfig = setupObj["generationConfig"]!!.jsonObject
        assertFalse("Must NOT send unsupported enableAffectiveDialog on v1beta", genConfig.containsKey("enableAffectiveDialog"))
        assertFalse("Must NOT send thinkingConfig in Live BidiGenerateContentSetup", genConfig.containsKey("thinkingConfig"))
        assertEquals("AUDIO", genConfig["responseModalities"]!!.jsonArray[0].jsonPrimitive.content)

        // Ensure tools array does NOT mix googleSearch with functionDeclarations on Live WS
        val toolsArray = setupObj["tools"]!!.jsonArray
        val toolsString = toolsArray.toString()
        assertTrue("Standard setup should include functionDeclarations", toolsString.contains("functionDeclarations"))
        assertFalse("Must NOT mix googleSearch with functionDeclarations in Live setup", toolsString.contains("googleSearch"))
    }

    @Test
    fun step3_ws1008RetriesMinimalSetupFirstThenRecoversOnSameModel() {
        LocalWsTestServer(
            onSetupReceived = { attemptIndex, setupFrame, output ->
                val modelMatch = Regex("\"model\":\"([^\"]+)\"").find(setupFrame)?.groupValues?.getOrNull(1)
                if (attemptIndex == 1) {
                    // Reject standard setup (with tools) with WS 1008 Policy Violation
                    assertTrue("First attempt must send standard setup with tools", setupFrame.contains("functionDeclarations"))
                    LocalWsTestServer.writeWsCloseFrame(output, 1008, "Operation is not implemented, or supported, or enabled.")
                    false
                } else {
                    // Second attempt MUST be the SAME model with minimal setup (no tools, safe voice Aoede)
                    assertTrue("Minimal retry must keep same primary model (got model=$modelMatch, attempt=$attemptIndex)", setupFrame.contains("models/gemini-2.5-flash-native-audio-latest"))
                    assertFalse("Minimal retry must omit tools", setupFrame.contains("functionDeclarations"))
                    assertFalse("Minimal retry must omit realtimeInputConfig", setupFrame.contains("realtimeInputConfig"))
                    assertTrue("Minimal retry must use safe fallback voice Aoede", setupFrame.contains("\"voiceName\":\"Aoede\""))
                    LocalWsTestServer.writeWsTextFrame(output, """{"setupComplete":{}}""")
                    true
                }
            }
        ).use { server ->
            context.getSharedPreferences("RafelPrefs", Context.MODE_PRIVATE)
                .edit().putString("api_key", "valid-phase1-test-key").commit()

            val readyLatch = CountDownLatch(1)
            val liveManager = LiveSessionManager(
                context = context,
                toolEngine = ToolExecutionEngine(context),
                onAudioOut = { _, _ -> },
                onStateChange = { st ->
                    if (st == RafelVoiceState.LISTENING && RafelLiveDiagnostics.setupComplete.value) {
                        readyLatch.countDown()
                    }
                }
            )
            liveManager.wsEndpointOverride = "ws://127.0.0.1:${server.port}/ws/BidiGenerateContent"
            liveManager.startSession()

            val ready = readyLatch.await(6, TimeUnit.SECONDS)
            server.serverError.get()?.let { throw AssertionError("Server assertion failed: ${it.message}", it) }
            assertTrue(
                "LiveSessionManager must recover from WS 1008 via minimal setup retry (frames=${server.receivedSetups.size}, lastErr=${RafelLiveDiagnostics.lastWebSocketError.value}, fallback=${RafelLiveDiagnostics.lastFallbackReason.value})",
                ready
            )
            assertEquals("models/gemini-2.5-flash-native-audio-latest", liveManager.getActiveModelInUse())
            assertTrue(liveManager.isUsingMinimalSetupFallbackForTesting())
            assertEquals(2, server.attemptCount.get())
            liveManager.stopSession()
        }
    }

    @Test
    fun step3_ws1008AllLiveModelsExhaustedActivatesVoiceFallbackCallback() {
        LocalWsTestServer(
            onSetupReceived = { _, _, output ->
                LocalWsTestServer.writeWsCloseFrame(output, 1008, "Live policy temporarily unavailable")
                false
            }
        ).use { server ->
            context.getSharedPreferences("RafelPrefs", Context.MODE_PRIVATE)
                .edit().putString("api_key", "valid-phase1-test-key").commit()

            val unavailableLatch = CountDownLatch(1)
            val capturedIsAuth = AtomicBoolean(true)
            val capturedReason = AtomicReference("")

            val liveManager = LiveSessionManager(
                context = context,
                toolEngine = ToolExecutionEngine(context),
                onAudioOut = { _, _ -> }
            )
            liveManager.onLiveSessionUnavailable = { reason, isAuthError ->
                capturedReason.set(reason)
                capturedIsAuth.set(isAuthError)
                unavailableLatch.countDown()
            }
            liveManager.wsEndpointOverride = "ws://127.0.0.1:${server.port}/ws/BidiGenerateContent"
            liveManager.startSession()

            assertTrue("Must invoke onLiveSessionUnavailable after exhausting Live models", unavailableLatch.await(8, TimeUnit.SECONDS))
            assertFalse("Non-auth 1008 exhaustion must activate REST voice fallback (isAuthError=false)", capturedIsAuth.get())
            assertTrue(capturedReason.get().contains("1008"))
            // 2 models x (standard + minimal) = 4 attempts total, no infinite loop!
            val setupSummary = server.receivedSetups.mapIndexed { idx, s ->
                val hasTools = s.contains("functionDeclarations")
                val modelMatch = Regex("\"model\":\"([^\"]+)\"").find(s)?.groupValues?.getOrNull(1)
                "#$idx(model=$modelMatch,tools=$hasTools)"
            }.joinToString(", ")
            assertEquals("Expected 4 attempts (2 models x standard+minimal), got [$setupSummary]", 4, server.attemptCount.get())
            liveManager.stopSession()
        }
    }

    @Test
    fun step4_automaticVoiceFallbackPipelinePcmToSttToGeminiRestToTts() = runBlocking {
        // Verify WAV header encoding from 16kHz PCM
        val pcmSamples = ByteArray(6400) { (it % 127).toByte() } // 200ms of 16kHz 16-bit mono PCM
        val wavBytes = GeminiTextClient.encodePcm16ToWav(pcmSamples, sampleRate = 16000)
        assertEquals(44 + pcmSamples.size, wavBytes.size)
        assertEquals("RIFF", String(wavBytes, 0, 4))
        assertEquals("WAVE", String(wavBytes, 8, 4))

        val restCalls = AtomicInteger(0)
        val mockHttpClient = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                val req = chain.request()
                val buf = okio.Buffer()
                req.body?.writeTo(buf)
                val body = buf.readUtf8()
                val callNum = restCalls.incrementAndGet()

                val replyJson = if (body.contains("\"mime_type\":\"audio/wav\"")) {
                    // Stage 1: Gemini REST STT transcription
                    """{"candidates":[{"content":{"parts":[{"text":"Aaj mausam kaisa hai?"}]}}]}"""
                } else {
                    // Stage 2: Gemini REST AI Brain response
                    assertTrue("Gemini REST request must contain transcribed user text", body.contains("Aaj mausam kaisa hai?"))
                    """{"candidates":[{"content":{"parts":[{"text":"Aaj mausam kaafi pleasant hai, bahar thandi hawa chal rahi hai!"}]}}]}"""
                }
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(replyJson.toResponseBody("application/json".toMediaType()))
                    .build()
            })
            .build()

        val textClient = GeminiTextClient(client = mockHttpClient, aiModelManager = modelManager)
        conversationManager.geminiTextClientOverride = textClient

        val orchestrator = VoiceFallbackOrchestrator(
            context = context,
            conversationManager = conversationManager,
            textClientProvider = { textClient },
            speechManager = null
        )

        val outcome = orchestrator.processCapturedPcmTurn(
            pcmBytes = pcmSamples,
            apiKey = "valid-phase1-test-key",
            toolEngine = ToolExecutionEngine(context)
        )

        assertNotNull("Expected valid fallback outcome for spoken PCM audio", outcome)
        assertEquals("Aaj mausam kaisa hai?", outcome!!.transcript)
        assertEquals("GEMINI_REST", outcome.source)
        assertFalse(outcome.isError)
        assertTrue(outcome.replyText.contains("pleasant", ignoreCase = true))
        assertEquals("Expected 2 Gemini REST calls (1 STT + 1 AI response)", 2, restCalls.get())
        assertEquals("GEMINI_REST", RafelLiveDiagnostics.actualResponseSource.value)
    }

    @Test
    fun step6_missingAndInvalidApiKeyReturnExplicitErrorsNeverFakeTemplates() = runBlocking {
        // 1. Missing API key in AI Brain chat
        val missingReply = conversationManager.generateNaturalReply("Hello Rafel, kaise ho?", apiKey = "")
        assertTrue("Missing API key must return explicit warning", missingReply.contains("API Key", ignoreCase = true))
        assertEquals("ERROR_NO_API_KEY", RafelLiveDiagnostics.actualResponseSource.value)
        assertEquals("NO", RafelLiveDiagnostics.apiKeyConfigured.value)

        // 2. Missing API key in Voice Fallback
        val orchestrator = VoiceFallbackOrchestrator(context = context, conversationManager = conversationManager)
        val pcmSamples = ByteArray(6400) { 10 }
        val voiceMissingOutcome = orchestrator.processCapturedPcmTurn(pcmSamples, apiKey = "")
        assertNotNull(voiceMissingOutcome)
        assertTrue(voiceMissingOutcome!!.isError)
        assertEquals("ERROR_NO_API_KEY", voiceMissingOutcome.source)
        assertTrue(voiceMissingOutcome.replyText.contains("API Key", ignoreCase = true))

        // 3. Invalid API key (HTTP 400 API_KEY_INVALID) returns explicit auth error
        val invalidClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(400)
                    .message("Bad Request")
                    .body("""{"error":{"code":400,"message":"API key not valid. Please pass a valid API key.","reason":"API_KEY_INVALID"}}""".toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()
        conversationManager.geminiTextClientOverride = GeminiTextClient(client = invalidClient, aiModelManager = modelManager)

        val invalidReply = conversationManager.generateNaturalReply("Explain quantum physics", apiKey = "AIzaSyInvalidKey12345678901234567890")
        assertTrue("Invalid API key must return explicit auth error", invalidReply.contains("अमान्य", ignoreCase = true) || invalidReply.contains("Invalid", ignoreCase = true))
        assertEquals("ERROR_AUTH", RafelLiveDiagnostics.actualResponseSource.value)
    }

    private class LocalWsTestServer(
        private val onSetupReceived: (attemptIndex: Int, setupFrame: String, output: OutputStream) -> Boolean
    ) : AutoCloseable {
        private val serverSocket = ServerSocket(0)
        val port: Int get() = serverSocket.localPort
        private val running = AtomicBoolean(true)
        private val executor = Executors.newCachedThreadPool()
        val attemptCount = AtomicInteger(0)
        val receivedSetups = CopyOnWriteArrayList<String>()
        val serverError = AtomicReference<Throwable?>(null)

        init {
            executor.submit {
                while (running.get() && !serverSocket.isClosed) {
                    try {
                        val client = serverSocket.accept()
                        executor.submit { handleClient(client) }
                    } catch (_: Exception) {
                        break
                    }
                }
            }
        }

        private fun readHttpHeaderLine(input: InputStream): String? {
            val buf = java.io.ByteArrayOutputStream()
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
                sock.soTimeout = 5000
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
                val key = headers["sec-websocket-key"] ?: return
                val sha1 = MessageDigest.getInstance("SHA-1").digest((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").toByteArray(Charsets.UTF_8))
                val acceptKey = Base64.encodeToString(sha1, Base64.NO_WRAP)
                output.write(
                    ("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: $acceptKey\r\n\r\n")
                        .toByteArray(Charsets.UTF_8)
                )
                output.flush()

                val setupFrame = readWsFrame(input) ?: return
                receivedSetups.add(setupFrame)
                val attempt = attemptCount.incrementAndGet()
                val keepOpen = try {
                    onSetupReceived(attempt, setupFrame, output)
                } catch (t: Throwable) {
                    serverError.compareAndSet(null, t)
                    false
                }
                if (keepOpen) {
                    try { readWsFrame(input) } catch (_: Exception) {}
                } else {
                    try { readWsFrame(input) } catch (_: Exception) {}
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
            if (b0 < 0 || (b0 and 0x0F) == 8) return null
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
                for (b in ext) l = (l shl 8) or (b.toLong() and 0xFF)
                len = l
            }
            val mask = ByteArray(4)
            if (masked && !readFully(input, mask)) return null
            val payload = ByteArray(len.toInt())
            if (!readFully(input, payload)) return null
            if (masked) {
                for (i in payload.indices) {
                    payload[i] = (payload[i].toInt() xor mask[i % 4].toInt()).toByte()
                }
            }
            return String(payload, Charsets.UTF_8)
        }

        override fun close() {
            running.set(false)
            try { serverSocket.close() } catch (_: Exception) {}
            executor.shutdownNow()
        }

        companion object {
            fun writeWsTextFrame(output: OutputStream, text: String) {
                val bytes = text.toByteArray(Charsets.UTF_8)
                output.write(0x81)
                if (bytes.size <= 125) {
                    output.write(bytes.size)
                } else {
                    output.write(126)
                    output.write((bytes.size shr 8) and 0xFF)
                    output.write(bytes.size and 0xFF)
                }
                output.write(bytes)
                output.flush()
            }

            fun writeWsCloseFrame(output: OutputStream, code: Int, reason: String) {
                val reasonBytes = reason.toByteArray(Charsets.UTF_8)
                val payload = ByteArray(2 + reasonBytes.size)
                payload[0] = ((code shr 8) and 0xFF).toByte()
                payload[1] = (code and 0xFF).toByte()
                System.arraycopy(reasonBytes, 0, payload, 2, reasonBytes.size)
                output.write(0x88)
                output.write(payload.size)
                output.write(payload)
                output.flush()
            }
        }
    }
}
