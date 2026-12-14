package com.example.tools

import android.app.Application
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.telephony.TelephonyManager
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.camera.CameraVisionManager
import com.example.conversation.RafelConversationManager
import com.example.live.LiveSessionManager
import com.example.memory.ExpenseEntity
import com.example.memory.RafelMemoryDatabase
import com.example.memory.ReminderEntity
import com.example.messaging.model.AppPlatform
import com.example.messaging.model.IncomingMessageNotification
import com.example.notification.RafelNotificationListenerService
import com.example.phone.IncomingCallManager
import com.example.phone.PhoneControlManager
import com.example.voice.OfflineSpeechManager
import com.example.voice.VoiceConfig
import kotlinx.coroutines.runBlocking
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
import java.util.concurrent.atomic.AtomicBoolean

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AdvancedCapabilitiesEndToEndTest {

    private lateinit var app: Application
    private lateinit var context: Context
    private lateinit var toolEngine: ToolExecutionEngine

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        context = app
        toolEngine = ToolExecutionEngine(context)
        VoiceConfig.setDrivingModeEnabled(context, false)
        RafelNotificationListenerService.clearNotifications()
    }

    @After
    fun tearDown() {
        RafelNotificationListenerService.onNewMessagePosted = null
        RafelNotificationListenerService.clearNotifications()
    }

    private fun makeTurn(transcript: String, toolCallId: String = "adv_call"): UserTurnContext {
        return UserTurnContext(
            userTurnId = "turn_adv_${System.nanoTime()}",
            transcript = transcript,
            toolCallId = toolCallId,
            consumedFlag = AtomicBoolean(false)
        )
    }

    @Test
    fun `1_live_camera_vision_throttling_encoding_and_intent_routing`() = runBlocking {
        val startEn = AssistantIntentRouter.classifyIntent("start camera vision")
        assertEquals(AssistantIntent.START_CAMERA_VISION, startEn.intent)
        val stopHi = AssistantIntentRouter.classifyIntent("कैमरा विज़न बंद करो")
        assertEquals(AssistantIntent.STOP_CAMERA_VISION, stopHi.intent)
        val snapHi = AssistantIntentRouter.classifyIntent("camera photo dekho")
        assertEquals(AssistantIntent.CAMERA_SNAPSHOT, snapHi.intent)

        val cam = CameraVisionManager.getInstance(context)
        assertTrue(cam.shouldEmitFrame(1000L, minIntervalMs = 1000L))
        assertFalse("Must throttle frames faster than 1 fps", cam.shouldEmitFrame(1500L, minIntervalMs = 1000L))
        assertTrue(cam.shouldEmitFrame(2100L, minIntervalMs = 1000L))

        val bmp = Bitmap.createBitmap(800, 400, Bitmap.Config.ARGB_8888)
        val encoded = cam.encodeBitmapToBase64Jpeg(bmp, maxDim = 640, quality = 70)
        bmp.recycle()
        assertTrue(encoded.isNotBlank())

        // Without CAMERA permission granted in Robolectric default manifest, returns actionable PERMISSION_REQUIRED message
        val res = toolEngine.execute(
            "startCameraVision",
            buildJsonObject { },
            makeTurn("camera vision chalu karo", "c_cam")
        )
        assertTrue(res.contains("Camera", ignoreCase = true))
    }

    @Test
    fun `2_incoming_call_announcer_and_voice_quick_reply_routing`() = runBlocking {
        val whoHi = AssistantIntentRouter.classifyIntent("kiska call aa raha hai")
        assertEquals(AssistantIntent.ANNOUNCE_INCOMING_CALL, whoHi.intent)
        val declineDev = AssistantIntentRouter.classifyIntent("कॉल काट दो")
        assertEquals(AssistantIntent.INCOMING_CALL_ACTION, declineDev.intent)
        assertEquals("decline", declineDev.target)
        val replyHi = AssistantIntentRouter.classifyIntent("call par reply boldo baad me call karta hoon")
        assertEquals(AssistantIntent.INCOMING_CALL_ACTION, replyHi.intent)
        assertEquals("reply", replyHi.target)

        val callManager = IncomingCallManager.getInstance(context)
        var detectedName: String? = null
        callManager.onIncomingCallDetected = { state ->
            detectedName = state.displayCaller
        }
        callManager.onCallStateChangedInternal(TelephonyManager.CALL_STATE_RINGING, "+919876543210")
        assertEquals("+919876543210", detectedName)
        assertTrue(callManager.announceIncomingCall().contains("+919876543210"))

        val silenceRes = toolEngine.execute(
            "handleIncomingCallAction",
            buildJsonObject { put("action", "silence") },
            makeTurn("call silence karo", "c_call_sil")
        )
        assertTrue(silenceRes.contains("mute", ignoreCase = true))

        callManager.onCallStateChangedInternal(TelephonyManager.CALL_STATE_IDLE, null)
        assertFalse(callManager.incomingCallState.value.isRinging)
        callManager.onIncomingCallDetected = null
    }

    @Test
    fun `3_driving_mode_toggle_and_notification_hook`() = runBlocking {
        val onIntent = AssistantIntentRouter.classifyIntent("driving mode on karo")
        assertEquals(AssistantIntent.SET_DRIVING_MODE, onIntent.intent)
        assertEquals("on", onIntent.target)

        val offDev = AssistantIntentRouter.classifyIntent("बाइक मोड बंद करो")
        assertEquals(AssistantIntent.SET_DRIVING_MODE, offDev.intent)
        assertEquals("off", offDev.target)

        val resOn = toolEngine.execute(
            "setDrivingMode",
            buildJsonObject { put("enabled", true) },
            makeTurn("driving mode on", "c_drv_on")
        )
        assertTrue(resOn.contains("ON", ignoreCase = true))
        assertTrue(VoiceConfig.isDrivingModeEnabled(context))

        var capturedSender: String? = null
        RafelNotificationListenerService.onNewMessagePosted = { msg ->
            capturedSender = msg.senderName
        }
        RafelNotificationListenerService.addNotification(
            IncomingMessageNotification(
                id = "n1",
                platform = AppPlatform.WHATSAPP,
                packageName = "com.whatsapp",
                senderName = "Amit",
                previewText = "Kahan pahunche?",
                timestamp = System.currentTimeMillis()
            )
        )
        assertEquals("Amit", capturedSender)

        toolEngine.execute(
            "setDrivingMode",
            buildJsonObject { put("enabled", false) },
            makeTurn("driving mode off", "c_drv_off")
        )
        assertFalse(VoiceConfig.isDrivingModeEnabled(context))
    }

    @Test
    fun `4_multi_action_routine_engine_presets_and_custom_routines`() = runBlocking {
        val goodNightRafel = AssistantIntentRouter.classifyIntent("Good Night Rafel")
        assertEquals(AssistantIntent.RUN_ROUTINE, goodNightRafel.intent)
        assertEquals("good_night", goodNightRafel.target)

        // Plain "good night" stays a friendly greeting
        val plainGoodNight = AssistantIntentRouter.classifyIntent("good night")
        assertEquals(AssistantIntent.GREETING, plainGoodNight.intent)

        val studyDev = AssistantIntentRouter.classifyIntent("पढ़ाई मोड चालू करो")
        assertEquals(AssistantIntent.RUN_ROUTINE, studyDev.intent)
        assertEquals("study_mode", studyDev.target)

        val routineRes = toolEngine.execute(
            "runRoutine",
            buildJsonObject { put("routineName", "study_mode") },
            makeTurn("study mode", "c_routine")
        )
        assertTrue(routineRes.contains("Study Mode", ignoreCase = true))

        val engine = RoutineEngine(context)
        val saveMsg = engine.saveCustomRoutine("Gym Mode", listOf("media_pause", "volume:80", "driving_on"))
        assertTrue(saveMsg.contains("saved"))
        val runCustom = engine.runRoutine("Gym Mode")
        assertTrue(runCustom.contains("Driving Mode enabled"))
    }

    @Test
    fun `5_daily_morning_briefing_combines_reminders_messages_and_telemetry`() = runBlocking {
        val morningIntent = AssistantIntentRouter.classifyIntent("Good morning Rafel")
        assertEquals(AssistantIntent.DAILY_BRIEFING, morningIntent.intent)
        val scheduleHi = AssistantIntentRouter.classifyIntent("aaj ka schedule batao")
        assertEquals(AssistantIntent.DAILY_BRIEFING, scheduleHi.intent)

        val dao = RafelMemoryDatabase.getInstance(context).memoryDao()
        dao.insertReminder(
            ReminderEntity(
                title = "Doctor Appointment",
                triggerAtMillis = System.currentTimeMillis() + 3600_000L
            )
        )
        RafelNotificationListenerService.addNotification(
            IncomingMessageNotification(
                id = "n2",
                platform = AppPlatform.WHATSAPP,
                packageName = "com.whatsapp",
                senderName = "Priya",
                previewText = "Meeting at 11 AM",
                timestamp = System.currentTimeMillis()
            )
        )

        val briefing = toolEngine.execute(
            "getDailyBriefing",
            buildJsonObject { },
            makeTurn("good morning", "c_brief")
        )
        assertTrue(briefing.contains("DAILY_BRIEFING"))
        assertTrue(briefing.contains("Doctor Appointment"))
        assertTrue(briefing.contains("Priya"))
        assertTrue(briefing.contains("Battery:"))
    }

    @Test
    fun `6_deep_link_app_actions_build_valid_uri_intents`() = runBlocking {
        val amazonHi = AssistantIntentRouter.classifyIntent("Amazon par wireless earbuds search karo")
        assertEquals(AssistantIntent.DEEP_LINK_ACTION, amazonHi.intent)
        assertEquals("amazon", amazonHi.target)
        assertEquals("search:::wireless earbuds", amazonHi.secondaryData)

        val spotifyHi = AssistantIntentRouter.classifyIntent("Spotify par Kesariya play karo")
        assertEquals(AssistantIntent.DEEP_LINK_ACTION, spotifyHi.intent)
        assertEquals("spotify", spotifyHi.target)
        assertEquals("play:::kesariya", spotifyHi.secondaryData)

        val mapsDev = AssistantIntentRouter.classifyIntent("नजदीकी पेट्रोल पंप दिखाओ")
        assertEquals(AssistantIntent.DEEP_LINK_ACTION, mapsDev.intent)
        assertEquals("maps", mapsDev.target)

        val amazonExec = toolEngine.execute(
            "deepLinkAction",
            buildJsonObject {
                put("app", "amazon")
                put("action", "search")
                put("query", "wireless earbuds")
            },
            makeTurn("Amazon par wireless earbuds search karo", "c_amz")
        )
        assertTrue(amazonExec.startsWith("SUCCESS:"))
        val amazonIntent: Intent? = Shadows.shadowOf(app).nextStartedActivity
        assertNotNull(amazonIntent)
        assertTrue(amazonIntent?.data?.toString()?.contains("amazon.in") == true)

        val mapsExec = toolEngine.execute(
            "deepLinkAction",
            buildJsonObject {
                put("app", "maps")
                put("action", "search")
                put("query", "nearest petrol pump")
            },
            makeTurn("maps par nearest petrol pump dikhao", "c_maps")
        )
        assertTrue(mapsExec.startsWith("SUCCESS:"))
        val mapsIntent: Intent? = Shadows.shadowOf(app).nextStartedActivity
        assertNotNull(mapsIntent)
        assertTrue(mapsIntent?.data?.scheme == "geo")
    }

    @Test
    fun `7_clipboard_smart_assistant_read_write_and_translate_routing`() = runBlocking {
        val readHi = AssistantIntentRouter.classifyIntent("clipboard me kya hai")
        assertEquals(AssistantIntent.READ_CLIPBOARD, readHi.intent)
        val translateDev = AssistantIntentRouter.classifyIntent("क्लिपबोर्ड को हिंदी में अनुवाद करो")
        assertEquals(AssistantIntent.READ_CLIPBOARD, translateDev.intent)
        assertEquals("translate:hindi", translateDev.target)

        val writeRes = toolEngine.execute(
            "writeClipboard",
            buildJsonObject { put("text", "Meeting rescheduled to 4 PM") },
            makeTurn("copy Meeting rescheduled to 4 PM", "c_clip_w")
        )
        assertTrue(writeRes.contains("Copied to clipboard"))

        val readRes = toolEngine.execute(
            "readClipboard",
            buildJsonObject { },
            makeTurn("read clipboard", "c_clip_r")
        )
        assertTrue(readRes.contains("Meeting rescheduled to 4 PM"))
    }

    @Test
    fun `8_voice_expense_hisab_tracker_compound_parsing_and_room_summary`() = runBlocking {
        val logHi = AssistantIntentRouter.classifyIntent("Aaj 250 rupaye petrol aur 80 chai me kharch hue")
        assertEquals(AssistantIntent.LOG_EXPENSE, logHi.intent)
        val sumDev = AssistantIntentRouter.classifyIntent("इस महीने का कुल खर्च बताओ")
        assertEquals(AssistantIntent.EXPENSE_SUMMARY, sumDev.intent)
        assertEquals("month", sumDev.target)

        val parsed = ExpenseTracker.parseExpenseItems("Aaj 250 rupaye petrol aur 80 chai me kharch hue")
        assertEquals(2, parsed.size)
        assertEquals(250.0, parsed[0].amount, 0.01)
        assertEquals("Petrol", parsed[0].category)
        assertEquals(80.0, parsed[1].amount, 0.01)
        assertEquals("Chai", parsed[1].category)

        val db = Room.inMemoryDatabaseBuilder(context, RafelMemoryDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val dao = db.memoryDao()
            val id = dao.insertExpense(ExpenseEntity(amount = 350.0, category = "Groceries", note = "Veg"))
            assertTrue(id > 0)
            assertEquals(1, dao.getAllExpenses().size)
        } finally {
            db.close()
        }

        val logRes = toolEngine.execute(
            "logExpense",
            buildJsonObject { put("rawText", "Aaj 250 rupaye petrol aur 80 chai me kharch hue") },
            makeTurn("Aaj 250 rupaye petrol aur 80 chai me kharch hue", "c_exp1")
        )
        assertTrue(logRes.contains("330"))

        val sumRes = toolEngine.execute(
            "getExpenseSummary",
            buildJsonObject { put("period", "today") },
            makeTurn("aaj ka kharch batao", "c_exp2")
        )
        assertTrue(sumRes.contains("330"))
        assertTrue(sumRes.contains("Petrol"))
    }

    @Test
    fun `9_offline_basic_mode_executes_tools_and_detects_tts_locale`() = runBlocking {
        val offlineSpeech = OfflineSpeechManager(context)
        assertEquals("hi", offlineSpeech.chooseLocaleForText("बैटरी 80 प्रतिशत है").language)
        assertEquals("en", offlineSpeech.chooseLocaleForText("Battery is at 80 percent").language)
        offlineSpeech.shutdown()

        val convManager = RafelConversationManager.getInstance(context)
        val offlineAlarm = convManager.executeOfflineVoiceUtterance("10 minute ka timer lagao", toolEngine)
        assertTrue(offlineAlarm.contains("timer", ignoreCase = true) || offlineAlarm.contains("10 minute"))

        val offlineBriefing = convManager.executeOfflineVoiceUtterance("aaj ka briefing batao", toolEngine)
        assertTrue(offlineBriefing.contains("Battery:", ignoreCase = true))

        // LiveSessionManager toolsJson declares all 13 new advanced tools
        val live = LiveSessionManager(context = context, toolEngine = toolEngine, onAudioOut = { _, _ -> })
        val declarations = live.buildSetupMessageJson()["setup"]!!
            .jsonObject["tools"]!!
            .jsonArray[0]!!
            .jsonObject["functionDeclarations"]!!
            .jsonArray
            .map { it.jsonObject["name"]!!.jsonPrimitive.content }
            .toSet()

        val expectedNewTools = listOf(
            "startCameraVision", "stopCameraVision", "captureCameraSnapshot",
            "announceIncomingCall", "handleIncomingCallAction",
            "setDrivingMode", "runRoutine", "getDailyBriefing",
            "deepLinkAction", "readClipboard", "writeClipboard",
            "logExpense", "getExpenseSummary"
        )
        expectedNewTools.forEach { toolName ->
            assertTrue("Missing Live declaration for $toolName", declarations.contains(toolName))
        }
    }
}
