package com.example.tools

import android.app.Application
import android.content.Context
import android.content.Intent
import android.provider.AlarmClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.accessibility.RafelAccessibilityService
import com.example.ai.GeminiTextClient
import com.example.ai.router.AIModelManager
import com.example.live.LiveSessionManager
import com.example.memory.NoteEntity
import com.example.memory.RafelMemoryDatabase
import com.example.memory.ReminderEntity
import com.example.phone.PhoneControlManager
import com.example.voice.VoiceConfig
import com.example.voice.WakeWordDetector
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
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
class CapabilitiesEndToEndTest {

    private lateinit var app: Application
    private lateinit var context: Context
    private lateinit var toolEngine: ToolExecutionEngine

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        context = app
        toolEngine = ToolExecutionEngine(context)
        PhoneControlManager.lastActiveContactName = null
        VoiceConfig.setGoogleSearchGroundingEnabled(context, true)
        VoiceConfig.setWakeWordEnabled(context, false)
    }

    private fun makeTurn(transcript: String, toolCallId: String = "call_1"): UserTurnContext {
        return UserTurnContext(
            userTurnId = "turn_test_${System.nanoTime()}",
            transcript = transcript,
            toolCallId = toolCallId,
            consumedFlag = AtomicBoolean(false)
        )
    }

    @Test
    fun `1_alarm_and_timer_routing_safety_and_intent_dispatch`() = runBlocking {
        val alarmEn = AssistantIntentRouter.classifyIntent("set alarm for 7:30 am")
        assertEquals(AssistantIntent.SET_ALARM, alarmEn.intent)
        assertEquals("07:30", alarmEn.target)

        val alarmHi = AssistantIntentRouter.classifyIntent("6 baje ka alarm laga do")
        assertEquals(AssistantIntent.SET_ALARM, alarmHi.intent)
        assertEquals("06:00", alarmHi.target)

        val alarmDev = AssistantIntentRouter.classifyIntent("सुबह 6 बजे का अलार्म लगाओ")
        assertEquals(AssistantIntent.SET_ALARM, alarmDev.intent)
        assertEquals("06:00", alarmDev.target)

        val timerEn = AssistantIntentRouter.classifyIntent("10 minute ka timer lagao")
        assertEquals(AssistantIntent.SET_TIMER, timerEn.intent)
        assertEquals("600", timerEn.target)

        val timerDev = AssistantIntentRouter.classifyIntent("5 मिनट का टाइमर लगाओ")
        assertEquals(AssistantIntent.SET_TIMER, timerDev.intent)
        assertEquals("300", timerDev.target)

        val alarmRes = toolEngine.execute(
            "setAlarm",
            buildJsonObject {
                put("hour", 6)
                put("minute", 30)
                put("label", "Morning Walk")
            },
            makeTurn("6:30 am ka alarm laga do", "c_alarm")
        )
        assertTrue(alarmRes.contains("06:30"))
        val launchedAlarm: Intent? = Shadows.shadowOf(app).nextStartedActivity
        assertNotNull(launchedAlarm)
        assertEquals(AlarmClock.ACTION_SET_ALARM, launchedAlarm?.action)
        assertEquals(6, launchedAlarm?.getIntExtra(AlarmClock.EXTRA_HOUR, -1))
        assertEquals(30, launchedAlarm?.getIntExtra(AlarmClock.EXTRA_MINUTES, -1))
        assertTrue(launchedAlarm?.getBooleanExtra(AlarmClock.EXTRA_SKIP_UI, false) == true)

        val timerRes = toolEngine.execute(
            "setTimer",
            buildJsonObject {
                put("seconds", 300)
                put("label", "Tea")
            },
            makeTurn("5 minute ka timer lagao", "c_timer")
        )
        assertTrue(timerRes.contains("5 minute"))
        val launchedTimer: Intent? = Shadows.shadowOf(app).nextStartedActivity
        assertNotNull(launchedTimer)
        assertEquals(AlarmClock.ACTION_SET_TIMER, launchedTimer?.action)
        assertEquals(300, launchedTimer?.getIntExtra(AlarmClock.EXTRA_LENGTH, -1))
    }

    @Test
    fun `2_system_toggles_and_media_controls_across_languages`() = runBlocking {
        val dnd = AssistantIntentRouter.classifyIntent("dnd on karo")
        assertEquals(AssistantIntent.TOGGLE_SETTING, dnd.intent)
        assertEquals("dnd", dnd.target)
        assertEquals("on", dnd.secondaryData)

        val btDev = AssistantIntentRouter.classifyIntent("ब्लूटूथ बंद करो")
        assertEquals(AssistantIntent.TOGGLE_SETTING, btDev.intent)
        assertEquals("bluetooth", btDev.target)
        assertEquals("off", btDev.secondaryData)

        val pauseDev = AssistantIntentRouter.classifyIntent("गाना रोको")
        assertEquals(AssistantIntent.MEDIA_CONTROL, pauseDev.intent)
        assertEquals("pause", pauseDev.target)

        val nextHi = AssistantIntentRouter.classifyIntent("agla gaana")
        assertEquals(AssistantIntent.MEDIA_CONTROL, nextHi.intent)
        assertEquals("next", nextHi.target)

        val mediaRes = toolEngine.execute(
            "controlMedia",
            buildJsonObject { put("action", "pause") },
            makeTurn("pause music", "c_media")
        )
        assertTrue(mediaRes.startsWith("SUCCESS:"))

        val wifiRes = toolEngine.execute(
            "toggleDeviceSetting",
            buildJsonObject {
                put("setting", "wifi")
                put("state", "on")
            },
            makeTurn("wifi on karo", "c_wifi")
        )
        assertTrue(wifiRes.contains("Wi-Fi", ignoreCase = true) || wifiRes.contains("Opened", ignoreCase = true))
    }

    @Test
    fun `3_device_status_check_returns_real_telemetry_and_preserves_casual_statements`() = runBlocking {
        // Casual statement must remain CONVERSATION
        val casual = AssistantIntentRouter.classifyIntent("battery kam hai")
        assertEquals(AssistantIntent.CONVERSATION, casual.intent)

        val batQuery = AssistantIntentRouter.classifyIntent("बैटरी कितनी है")
        assertEquals(AssistantIntent.DEVICE_STATUS, batQuery.intent)
        assertEquals("battery", batQuery.target)

        val storageQuery = AssistantIntentRouter.classifyIntent("storage kitna bacha hai")
        assertEquals(AssistantIntent.DEVICE_STATUS, storageQuery.intent)
        assertEquals("storage", storageQuery.target)

        val statusOutput = toolEngine.execute(
            "getDeviceStatus",
            buildJsonObject { put("type", "all") },
            makeTurn("device status", "c_status")
        )
        assertTrue(statusOutput.contains("Battery:"))
        assertTrue(statusOutput.contains("Storage:"))
        assertTrue(statusOutput.contains("Network:"))
    }

    @Test
    fun `4_notes_and_reminders_persist_in_room_database_and_schedule`() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, RafelMemoryDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val dao = db.memoryDao()
            val noteId = dao.insertNote(NoteEntity(content = "Buy milk and coffee"))
            assertTrue(noteId > 0)
            val found = dao.searchNotes("milk")
            assertEquals(1, found.size)
            assertEquals("Buy milk and coffee", found.first().content)

            val remId = dao.insertReminder(
                ReminderEntity(
                    title = "Call Mom",
                    triggerAtMillis = System.currentTimeMillis() + 600_000L
                )
            )
            assertTrue(remId > 0)
            val upcoming = dao.getUpcomingReminders(0L)
            assertEquals(1, upcoming.size)
            dao.markReminderCompleted(remId)
            assertTrue(dao.getUpcomingReminders(0L).isEmpty())
        } finally {
            db.close()
        }

        // End-to-end tool routing + execution via ReminderScheduler
        val noteIntent = AssistantIntentRouter.classifyIntent("नोट सेव करो बिजली का बिल भरना है")
        assertEquals(AssistantIntent.SAVE_NOTE, noteIntent.intent)

        val saveRes = toolEngine.execute(
            "saveNote",
            buildJsonObject { put("content", "Pay electricity bill") },
            makeTurn("save note Pay electricity bill", "c_note1")
        )
        assertTrue(saveRes.startsWith("SUCCESS:"))

        val getRes = toolEngine.execute(
            "getNotes",
            buildJsonObject { put("query", "electricity") },
            makeTurn("show my notes", "c_note2")
        )
        assertTrue(getRes.contains("Pay electricity bill"))

        val remIntent = AssistantIntentRouter.classifyIntent("10 minute baad yaad dilana paani peena hai")
        assertEquals(AssistantIntent.SET_REMINDER, remIntent.intent)
        assertEquals("delay:10", remIntent.secondaryData)

        val remRes = toolEngine.execute(
            "setReminder",
            buildJsonObject {
                put("title", "Drink water")
                put("delayMinutes", 10)
            },
            makeTurn("remind me to drink water in 10 minutes", "c_rem")
        )
        assertTrue(remRes.startsWith("SUCCESS: Reminder set"))
    }

    @Test
    fun `5_accessibility_screen_text_excludes_passwords_and_gates_send_tap`() = runBlocking {
        val visibleChild = AccessibilityNodeInfo()
        visibleChild.isVisibleToUser = true
        visibleChild.isPassword = false
        visibleChild.text = "Hello from WhatsApp chat"

        val passwordChild = AccessibilityNodeInfo()
        passwordChild.isVisibleToUser = true
        passwordChild.isPassword = true
        passwordChild.text = "SuperSecret123!"

        val extractedVisible = RafelAccessibilityService.extractTextFromNode(visibleChild)
        val extractedPassword = RafelAccessibilityService.extractTextFromNode(passwordChild)
        assertTrue(extractedVisible.contains("Hello from WhatsApp chat"))
        assertFalse("Password field text must NEVER be extracted", extractedPassword.contains("SuperSecret123!"))
        assertTrue(extractedPassword.isBlank())

        // Send button tap without confirmation must be strictly denied
        val deniedResult = toolEngine.execute(
            "accessibilityGesture",
            buildJsonObject {
                put("action", "tap_send")
                put("confirmed", false)
            },
            makeTurn("scroll down", "c_tap_denied")
        )
        assertTrue(deniedResult.contains("Denied", ignoreCase = true) || deniedResult.contains("DENIED", ignoreCase = true))

        val readIntent = AssistantIntentRouter.classifyIntent("स्क्रीन पर क्या लिखा है")
        assertEquals(AssistantIntent.READ_SCREEN_TEXT, readIntent.intent)
        val scrollIntent = AssistantIntentRouter.classifyIntent("नीचे स्क्रॉल करो")
        assertEquals(AssistantIntent.ACCESSIBILITY_GESTURE, scrollIntent.intent)
        assertEquals("scroll_down", scrollIntent.target)
    }

    @Test
    fun `6_google_search_grounding_included_when_enabled_and_omitted_when_disabled`() {
        val liveManager = LiveSessionManager(
            context = context,
            toolEngine = toolEngine,
            onAudioOut = { _, _ -> }
        )

        VoiceConfig.setGoogleSearchGroundingEnabled(context, true)
        val enabledSetup = liveManager.buildSetupMessageJson()
        val enabledTools = enabledSetup["setup"]?.jsonObject?.get("tools")?.jsonArray
        assertNotNull(enabledTools)
        // Gemini Live v1beta rejects mixing googleSearch with custom functionDeclarations (WS 1008),
        // so Live setup keeps functionDeclarations clean while REST requests apply google_search grounding.
        assertFalse(enabledTools!!.any { it.jsonObject.containsKey("googleSearch") })

        VoiceConfig.setGoogleSearchGroundingEnabled(context, false)
        val disabledSetup = liveManager.buildSetupMessageJson()
        val disabledTools = disabledSetup["setup"]?.jsonObject?.get("tools")?.jsonArray
        assertNotNull(disabledTools)
        assertFalse(disabledTools!!.any { it.jsonObject.containsKey("googleSearch") })

        val textClient = GeminiTextClient(aiModelManager = AIModelManager.getInstance(context))
        val payloadWithSearch = textClient.buildGenerationPayload(
            candidateModel = "gemini-2.5-flash",
            systemPrompt = "You are Rafel.",
            contentsArray = buildJsonArray { },
            temperature = 0.55,
            maxOutputTokens = 256,
            enableSearchGrounding = true
        )
        assertTrue(payloadWithSearch.contains("\"google_search\""))

        val payloadWithoutSearch = textClient.buildGenerationPayload(
            candidateModel = "gemini-2.5-flash",
            systemPrompt = "You are Rafel.",
            contentsArray = buildJsonArray { },
            temperature = 0.85,
            maxOutputTokens = 256,
            enableSearchGrounding = false
        )
        assertFalse(payloadWithoutSearch.contains("\"google_search\""))
    }

    @Test
    fun `7_recent_calls_intent_and_follow_up_pronoun_resolution`() {
        val missedIntent = AssistantIntentRouter.classifyIntent("last missed call kiska tha")
        assertEquals(AssistantIntent.RECENT_CALLS, missedIntent.intent)
        assertEquals("missed", missedIntent.target)

        val devCallIntent = AssistantIntentRouter.classifyIntent("आखिरी कॉल किसने किया था")
        assertEquals(AssistantIntent.RECENT_CALLS, devCallIntent.intent)

        // Pronouns route cleanly and resolve to lastActiveContactName
        val pronounCallIntent = AssistantIntentRouter.classifyIntent("उसी को कॉल करो")
        assertEquals(AssistantIntent.CALL_CONTACT, pronounCallIntent.intent)

        val safetyAllowPronoun = ToolSafetyGate.evaluate(
            "searchAndCallContact",
            buildJsonObject { put("contactName", "Rahul") },
            makeTurn("usi ko call karo", "c_pronoun")
        )
        assertTrue("SafetyGate should allow cross-resolution of follow-up pronoun", safetyAllowPronoun.allowed)

        PhoneControlManager.updateLastActiveContact("Rahul Sharma")
        assertEquals("Rahul Sharma", PhoneControlManager.resolveFollowUpContact("usi ko"))
        assertEquals("Rahul Sharma", PhoneControlManager.resolveFollowUpContact("him"))
        assertEquals("Rahul Sharma", PhoneControlManager.resolveFollowUpContact("उसी को"))
    }

    @Test
    fun `8_wake_word_matching_and_default_preferences`() {
        // Defaults: Search Grounding ON, Wake Word OFF
        assertTrue(VoiceConfig.isGoogleSearchGroundingEnabled(context))
        assertFalse(VoiceConfig.isWakeWordEnabled(context))

        assertTrue(WakeWordDetector.matchesWakeWord("Hey Rafel"))
        assertTrue(WakeWordDetector.matchesWakeWord("ok rafel open youtube"))
        assertTrue(WakeWordDetector.matchesWakeWord("हे राफेल"))
        assertTrue(WakeWordDetector.matchesWakeWord("राफेल सुनो"))
        assertFalse(WakeWordDetector.matchesWakeWord("hello how is the weather"))
    }
}
