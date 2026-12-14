package com.example.live

import android.content.Context
import android.util.Base64
import androidx.test.core.app.ApplicationProvider
import com.example.ai.router.AIModelManager
import com.example.conversation.RafelConversationManager
import com.example.conversation.UnifiedMessageType
import com.example.tools.ToolExecutionEngine
import com.example.voice.RafelLiveDiagnostics
import com.example.voice.RafelVoiceState
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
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
class LiveToolExecutionAndTranscriptTest {

    private lateinit var context: Context
    private lateinit var conversationManager: RafelConversationManager
    private lateinit var modelManager: AIModelManager

    @Before
    fun setUp() {
        ShadowLog.clear()
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences("RafelPrefs", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("rafel_settings", Context.MODE_PRIVATE).edit()
            .clear()
            .putString("gemini_api_key", "live-tool-test-key")
            .commit()

        AIModelManager.resetInstanceForTesting()
        modelManager = AIModelManager.getInstance(context)
        modelManager.setCloudInferenceEnabled(true)
        modelManager.healthMonitor.setSimulatedOnlineState(true)

        conversationManager = RafelConversationManager.getInstance(context)
        conversationManager.clearAllHistory()
    }

    @After
    fun tearDown() {
        modelManager.healthMonitor.setSimulatedOnlineState(null)
        AIModelManager.resetInstanceForTesting()
    }

    @Test
    fun testStreamingChunkAccumulationAndAutoCreatedTurn_NoPartialDuplicates() {
        val toolEngine = ToolExecutionEngine(context)
        val sessionManager = LiveSessionManager(
            context = context,
            toolEngine = toolEngine,
            onAudioOut = { _, _ -> }
        )

        // Ensure currentTurn == null initially (no onTurnAudioStart() called yet)
        assertEquals("turn_none", sessionManager.getCurrentTurnSnapshot("pre").userTurnId)

        // 1. Streaming progressive/incremental chunks while currentTurn == null
        sessionManager.onUserTranscriptReceived("You")
        sessionManager.onUserTranscriptReceived("YouTube")
        sessionManager.onUserTranscriptReceived("kholo")
        // Repeated trailing token should be ignored
        sessionManager.onUserTranscriptReceived("kholo")

        val snap = sessionManager.getCurrentTurnSnapshot("call_open_1")
        assertTrue(
            "Expected auto-created turn_live_* when currentTurn was null, got: ${snap.userTurnId}",
            snap.userTurnId.startsWith("turn_live_")
        )
        assertEquals("YouTube kholo", snap.transcript)

        // LiveSessionManager UI log must have only ONE "You: ..." message with accumulated text
        val liveUserMsgs = sessionManager.messages.value.filter { it.startsWith("You: ") }
        assertEquals("Expected single accumulated UI line, got $liveUserMsgs", 1, liveUserMsgs.size)
        assertEquals("You: YouTube kholo", liveUserMsgs.first())

        // Unified conversation manager must also have only ONE USER_VOICE bubble with accumulated text
        val unifiedUserMsgs = conversationManager.messages.value.filter { it.type == UnifiedMessageType.USER_VOICE }
        assertEquals("Expected single accumulated USER_VOICE bubble, got $unifiedUserMsgs", 1, unifiedUserMsgs.size)
        assertEquals("YouTube kholo", unifiedUserMsgs.first().text)

        // Verify RAFEL-DIAGNOSTIC logged INPUT_TRANSCRIPT_ACCUMULATED
        val diagLogs = ShadowLog.getLogsForTag("RAFEL-DIAGNOSTIC").map { it.msg }
        assertTrue(
            "Expected INPUT_TRANSCRIPT_ACCUMULATED diagnostic log",
            diagLogs.any { it.contains("INPUT_TRANSCRIPT_ACCUMULATED") && it.contains("YouTube kholo") }
        )

        // 2. Starting a second voice turn creates a fresh turn and appends words cleanly
        sessionManager.onTurnAudioStart()
        sessionManager.onUserTranscriptReceived("Rahul")
        sessionManager.onUserTranscriptReceived("ko")
        sessionManager.onUserTranscriptReceived("call karo")

        val snap2 = sessionManager.getCurrentTurnSnapshot("call_2")
        assertNotEquals(snap.userTurnId, snap2.userTurnId)
        assertEquals("Rahul ko call karo", snap2.transcript)

        val liveUserMsgs2 = sessionManager.messages.value.filter { it.startsWith("You: ") }
        assertEquals(2, liveUserMsgs2.size)
        assertEquals("You: Rahul ko call karo", liveUserMsgs2.last())
    }

    @Test
    fun testEndToEndGeminiLiveToolCalls_OpenAppWhatsAppAndCallPassSafetyGateAndExecute() {
        LocalToolWsServer().use { server ->
            val wsUrl = "ws://127.0.0.1:${server.port}/ws/BidiGenerateContent"
            val setupLatch = CountDownLatch(1)
            val turnCompleteCount = AtomicInteger(0)
            val turn1Done = CountDownLatch(1)
            val turn2Done = CountDownLatch(1)
            val turn3Done = CountDownLatch(1)

            val sessionManager = LiveSessionManager(
                context = context,
                toolEngine = ToolExecutionEngine(context),
                onAudioOut = { _, _ -> },
                onTurnComplete = {
                    when (turnCompleteCount.incrementAndGet()) {
                        1 -> turn1Done.countDown()
                        2 -> turn2Done.countDown()
                        3 -> turn3Done.countDown()
                    }
                },
                onStateChange = { state ->
                    if (state == RafelVoiceState.LISTENING && RafelLiveDiagnostics.setupComplete.value) {
                        setupLatch.countDown()
                    }
                }
            )
            sessionManager.wsEndpointOverride = wsUrl
            sessionManager.startSession()

            assertTrue("Expected WebSocket setupComplete", setupLatch.await(6, TimeUnit.SECONDS))

            // Turn 1 runs immediately after setup with currentTurn == null:
            // "You" -> "YouTube" -> "kholo" + toolCall("openApp", appName="YouTube")
            assertTrue("Expected Turn 1 (openApp) completion", turn1Done.await(6, TimeUnit.SECONDS))

            // Turn 2: explicit user voice turn -> "WhatsApp me" -> "Rahul ko" -> "message karo" + sendWhatsAppMessage
            sessionManager.onTurnAudioStart()
            sessionManager.sendTurnComplete()
            assertTrue("Expected Turn 2 (sendWhatsAppMessage) completion", turn2Done.await(6, TimeUnit.SECONDS))

            // Turn 3: Devanagari speech + Latin contactName -> "राहुल को कॉल करो" + searchAndCallContact(Rahul)
            sessionManager.onTurnAudioStart()
            sessionManager.sendTurnComplete()
            assertTrue("Expected Turn 3 (searchAndCallContact) completion", turn3Done.await(6, TimeUnit.SECONDS))

            // Give coroutine dispatchers a brief moment to flush logs
            Thread.sleep(150)

            assertEquals("Expected 3 toolResponse frames sent back over WebSocket", 3, server.receivedToolResponses.size)

            val json = Json { ignoreUnknownKeys = true }
            val resultsByTool = server.receivedToolResponses.associate { frame ->
                val respObj = json.parseToJsonElement(frame).jsonObject["toolResponse"]!!
                    .jsonObject["functionResponses"]!!.jsonArray[0].jsonObject
                val name = respObj["name"]!!.jsonPrimitive.content
                val result = respObj["response"]!!.jsonObject["result"]!!.jsonPrimitive.content
                name to result
            }

            assertTrue("openApp toolResponse missing", resultsByTool.containsKey("openApp"))
            assertTrue("sendWhatsAppMessage toolResponse missing", resultsByTool.containsKey("sendWhatsAppMessage"))
            assertTrue("searchAndCallContact toolResponse missing", resultsByTool.containsKey("searchAndCallContact"))

            for ((toolName, result) in resultsByTool) {
                assertFalse("Tool '$toolName' was rejected by ToolSafetyGate: $result", result.contains("Tool request rejected"))
                assertFalse("Tool '$toolName' was denied by ToolSafetyGate: $result", result.contains("Denied:"))
            }

            // Verify RAFEL-DIAGNOSTIC & RAFEL_MESSAGE_TRACE recorded real execution of all 3 tools
            val diagLogs = ShadowLog.getLogsForTag("RAFEL-DIAGNOSTIC").map { it.msg }
            val traceLogs = ShadowLog.getLogsForTag("RAFEL_MESSAGE_TRACE").map { it.msg }

            for (toolName in listOf("openApp", "sendWhatsAppMessage", "searchAndCallContact")) {
                assertTrue(
                    "Expected RAFEL-DIAGNOSTIC TOOL_CALL_RECEIVED for $toolName",
                    diagLogs.any { it.contains("TOOL_CALL_RECEIVED") && it.contains("name=$toolName") }
                )
                assertTrue(
                    "Expected RAFEL-DIAGNOSTIC TOOL_RESULT_SENT for $toolName",
                    diagLogs.any { it.contains("TOOL_RESULT_SENT") && it.contains("name=$toolName") }
                )
                assertTrue(
                    "Expected RAFEL_MESSAGE_TRACE ToolExecutionEngine execution for $toolName",
                    traceLogs.any { it.contains("Stage 8: Tool $toolName execution result") }
                )
            }

            sessionManager.stopSession()
        }
    }

    private class LocalToolWsServer : Closeable {
        private val serverSocket = ServerSocket(0)
        val port: Int = serverSocket.localPort
        private val running = AtomicBoolean(true)
        private val executor = Executors.newCachedThreadPool()
        val receivedToolResponses = CopyOnWriteArrayList<String>()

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

                // Read setup frame and respond with setupComplete
                readWsFrame(input) ?: return
                writeWsTextFrame(output, """{"setupComplete":{}}""")
                Thread.sleep(30)

                // Turn 1: Streaming inputTranscription while currentTurn == null + openApp toolCall
                writeWsTextFrame(output, """{"serverContent":{"inputTranscription":{"text":"You"}}}""")
                Thread.sleep(15)
                writeWsTextFrame(output, """{"serverContent":{"inputTranscription":{"text":"YouTube"}}}""")
                Thread.sleep(15)
                writeWsTextFrame(output, """{"serverContent":{"inputTranscription":{"text":"kholo"}}}""")
                Thread.sleep(15)
                writeWsTextFrame(output, """{"toolCall":{"functionCalls":[{"id":"call_yt_1","name":"openApp","args":{"appName":"YouTube"}}]}}""")

                val resp1 = readNextNonAudioFrame(input) ?: return
                receivedToolResponses.add(resp1)
                writeWsTextFrame(output, """{"serverContent":{"turnComplete":true}}""")

                // Wait for Turn 2 trigger from client (audioStreamEnd)
                readNextTriggerFrame(input) ?: return
                writeWsTextFrame(output, """{"serverContent":{"inputTranscription":{"text":"WhatsApp me"}}}""")
                Thread.sleep(15)
                writeWsTextFrame(output, """{"serverContent":{"inputTranscription":{"text":"Rahul ko"}}}""")
                Thread.sleep(15)
                writeWsTextFrame(output, """{"serverContent":{"inputTranscription":{"text":"message karo"}}}""")
                Thread.sleep(15)
                writeWsTextFrame(output, """{"toolCall":{"functionCalls":[{"id":"call_wa_2","name":"sendWhatsAppMessage","args":{"contactName":"Rahul","message":"kal milte hain"}}]}}""")

                val resp2 = readNextNonAudioFrame(input) ?: return
                receivedToolResponses.add(resp2)
                writeWsTextFrame(output, """{"serverContent":{"turnComplete":true}}""")

                // Wait for Turn 3 trigger from client (audioStreamEnd)
                readNextTriggerFrame(input) ?: return
                writeWsTextFrame(output, """{"serverContent":{"inputTranscription":{"text":"राहुल को कॉल करो"}}}""")
                Thread.sleep(15)
                writeWsTextFrame(output, """{"toolCall":{"functionCalls":[{"id":"call_call_3","name":"searchAndCallContact","args":{"contactName":"Rahul"}}]}}""")

                val resp3 = readNextNonAudioFrame(input) ?: return
                receivedToolResponses.add(resp3)
                writeWsTextFrame(output, """{"serverContent":{"turnComplete":true}}""")

                try { readWsFrame(input) } catch (_: Exception) {}
            }
        }

        private fun readNextNonAudioFrame(input: InputStream): String? {
            while (true) {
                val frame = readWsFrame(input) ?: return null
                if (frame.contains("toolResponse")) return frame
            }
        }

        private fun readNextTriggerFrame(input: InputStream): String? {
            while (true) {
                val frame = readWsFrame(input) ?: return null
                if (frame.contains("audioStreamEnd") || frame.contains("clientContent")) return frame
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
