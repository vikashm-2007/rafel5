package com.example.tools

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.camera.CameraVisionManager
import com.example.memory.*
import com.example.security.SecurityManager
import com.example.security.SosManager
import com.example.ui.browser.BrowserActivity
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Calendar

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class MayaUpgradeCapabilitiesTest {

    private lateinit var context: Context
    private lateinit var db: RafelMemoryDatabase
    private lateinit var memoryDao: MemoryDao
    private lateinit var ruleDao: RuleDao

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, RafelMemoryDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        memoryDao = db.memoryDao()
        ruleDao = db.ruleDao()
        SecurityManager.clearPin(context)
    }

    @After
    fun tearDown() {
        db.close()
        SecurityManager.clearPin(context)
    }

    // 1. Custom User Rules Engine + Intent Router + Safety Gate
    @Test
    fun `user rule manager CRUD and prompt formatting preserve safety boundaries`() = runBlocking {
        val manager = UserRuleManager(ruleDao)

        val r1 = manager.saveRule("Ab se hamesha chhote jawab do")
        val r2 = manager.saveRule("Mujhe Sir bulao")
        assertNotNull(r1)
        assertNotNull(r2)

        val all = manager.getAllRules()
        assertEquals(2, all.size)

        val prompt = manager.formatActiveRulesPrompt(all)
        assertTrue(prompt.contains("Ab se hamesha chhote jawab do"))
        assertTrue(prompt.contains("Mujhe Sir bulao"))
        assertTrue(prompt.contains("NEVER override tool safety gates"))

        // Toggle rule off and ensure excluded from active prompt
        manager.setRuleActive(r1!!.id, false)
        val activeAfterToggle = manager.getActiveRules()
        assertEquals(1, activeAfterToggle.size)
        val updatedPrompt = manager.formatActiveRulesPrompt(activeAfterToggle)
        assertFalse(updatedPrompt.contains("Ab se hamesha chhote jawab do"))
        assertTrue(updatedPrompt.contains("Mujhe Sir bulao"))

        // Delete by query
        val deleted = manager.deleteRuleByQuery("Sir")
        assertEquals(1, deleted)
        assertEquals(1, manager.getAllRules().size)
    }

    @Test
    fun `intent router and safety gate match multilingual custom rule commands`() {
        val saveParsed = AssistantIntentRouter.classifyIntent("Ab se hamesha chhote jawab do")
        assertEquals(AssistantIntent.SAVE_USER_RULE, saveParsed.intent)
        val saveGate = ToolSafetyGate.evaluate(
            "saveUserRule",
            buildJsonObject { put("ruleText", "Ab se hamesha chhote jawab do") },
            "Ab se hamesha chhote jawab do"
        )
        assertTrue(saveGate.allowed)

        val callMeParsed = AssistantIntentRouter.classifyIntent("Mujhe Sir bulao")
        assertEquals(AssistantIntent.SAVE_USER_RULE, callMeParsed.intent)

        val listParsed = AssistantIntentRouter.classifyIntent("mere rules dikhao")
        assertEquals(AssistantIntent.LIST_USER_RULES, listParsed.intent)
        assertTrue(ToolSafetyGate.evaluate("listUserRules", buildJsonObject {}, "mere rules dikhao").allowed)

        val delParsed = AssistantIntentRouter.classifyIntent("rule delete karo 1")
        assertEquals(AssistantIntent.DELETE_USER_RULE, delParsed.intent)
        assertTrue(
            ToolSafetyGate.evaluate(
                "deleteUserRule",
                buildJsonObject { put("queryOrId", "1") },
                "rule delete karo 1"
            ).allowed
        )
    }

    // 2. Local JSON Backup & Restore round-trip + malformed JSON rejection
    @Test
    fun `backup manager exports and restores all Room entities accurately`() = runBlocking {
        memoryDao.saveMemory(UserMemoryEntity(key = "user_name", value = "Aarav", category = "identity"))
        ruleDao.insertRule(RuleEntity(ruleText = "Always answer in 2 lines", category = "style", isActive = true))
        memoryDao.insertNote(NoteEntity(content = "Buy milk and bread"))
        memoryDao.insertReminder(ReminderEntity(title = "Call Mom", triggerAtMillis = 1900000000000L))
        memoryDao.insertExpense(ExpenseEntity(amount = 250.0, category = "Transport", note = "Petrol"))
        memoryDao.insertTurn(ConversationTurnEntity(role = "user", text = "Hello Rafel", messageType = "USER_TEXT"))
        memoryDao.insertScheduledTask(
            ScheduledTaskEntity(title = "Morning Briefing", actionType = "briefing", hour = 8, minute = 30, isDaily = true)
        )

        val backupManager = BackupManager(memoryDao, ruleDao)
        val json = backupManager.exportToJson()
        assertTrue(json.contains("Aarav"))
        assertTrue(json.contains("Always answer in 2 lines"))
        assertTrue(json.contains("Morning Briefing"))

        // Wipe DB completely
        memoryDao.clearAllMemories()
        ruleDao.clearAllRules()
        memoryDao.clearAllNotes()
        memoryDao.clearAllReminders()
        memoryDao.clearAllExpenses()
        memoryDao.clearAllTurns()
        memoryDao.clearScheduledTasks()
        assertEquals(0, memoryDao.getAllMemories().size)
        assertEquals(0, ruleDao.getAllRules().size)

        // Restore from JSON
        val result = backupManager.importFromJson(json, replaceExisting = true)
        assertTrue(result.success)
        assertEquals(1, result.memoriesImported)
        assertEquals(1, result.rulesImported)
        assertEquals(1, result.notesImported)
        assertEquals(1, result.remindersImported)
        assertEquals(1, result.expensesImported)
        assertEquals(1, result.chatTurnsImported)
        assertEquals(1, result.tasksImported)

        assertEquals("Aarav", memoryDao.getMemoryByKey("user_name")?.value)
        assertEquals(1, ruleDao.getAllRules().size)
        assertEquals(1, memoryDao.getAllNotes().size)
        assertEquals(1, memoryDao.getAllReminders().size)
        assertEquals(1, memoryDao.getAllExpenses().size)
        assertEquals(1, memoryDao.getAllTurns().size)
        assertEquals(1, memoryDao.getAllScheduledTasks().size)

        // Malformed JSON must fail cleanly
        val badRes = backupManager.importFromJson("{not_valid_json")
        assertFalse(badRes.success)
        val emptyRes = backupManager.importFromJson("")
        assertFalse(emptyRes.success)
    }

    // 3. UI Macro / Playbook Step Runner
    @Test
    fun `macro engine executes all 6 actions skips failing optional steps and halts on required failure`() = runBlocking {
        val log = mutableListOf<String>()
        val fakeExecutor = object : MacroStepExecutor {
            override suspend fun openApp(appName: String): Boolean {
                log.add("openApp:$appName"); return true
            }
            override suspend fun tapText(target: String, timeoutMs: Long): Boolean {
                log.add("tapText:$target"); return target != "MissingOptional" && target != "MissingRequired"
            }
            override suspend fun typeText(text: String): Boolean {
                log.add("typeText:$text"); return true
            }
            override suspend fun waitForText(target: String, timeoutMs: Long): Boolean {
                log.add("waitForText:$target"); return true
            }
            override suspend fun goBack(): Boolean {
                log.add("goBack"); return true
            }
            override suspend fun scroll(direction: String): Boolean {
                log.add("scroll:$direction"); return true
            }
        }

        val playbook = MacroPlaybook(
            id = "full_test_macro",
            name = "Full Test Macro",
            steps = listOf(
                MacroStep(action = "openApp", target = "YouTube"),
                MacroStep(action = "waitForText", target = "Search"),
                MacroStep(action = "tapText", target = "MissingOptional", optional = true),
                MacroStep(action = "typeText", text = "lofi beats"),
                MacroStep(action = "scroll", target = "down"),
                MacroStep(action = "goBack")
            )
        )

        val engine = MacroEngine(stepExecutor = fakeExecutor, macroProvider = { listOf(playbook) })
        val res = engine.runMacroByName("full_test_macro")
        assertTrue(res.success)
        assertEquals(5, res.stepsCompleted)
        assertEquals(1, res.skippedOptionalSteps)
        assertEquals(
            listOf("openApp:YouTube", "waitForText:Search", "tapText:MissingOptional", "typeText:lofi beats", "scroll:down", "goBack"),
            log
        )

        // Required failure must halt immediately
        val failingPlaybook = MacroPlaybook(
            id = "fail_macro",
            name = "Fail Macro",
            steps = listOf(
                MacroStep(action = "openApp", target = "WhatsApp"),
                MacroStep(action = "tapText", target = "MissingRequired", optional = false),
                MacroStep(action = "goBack")
            )
        )
        val failRes = engine.runPlaybook(failingPlaybook)
        assertFalse(failRes.success)
        assertEquals(1, failRes.stepsCompleted)
        assertTrue(failRes.message.contains("FAILED"))

        // Parse catalog JSON test
        val catalogJson = """{"macros":[{"id":"m1","name":"Macro One","steps":[{"action":"goBack"}]}]}"""
        val parsed = BuiltinMacros.parseCatalogJson(catalogJson)
        assertEquals(1, parsed.size)
        assertEquals("m1", parsed.first().id)
    }

    // 4. Scheduled Tasks Trigger Computation & Room Persistence
    @Test
    fun `scheduled task trigger calculation handles same day future and next day rollover`() = runBlocking {
        val baseCal = Calendar.getInstance().apply {
            set(2026, Calendar.OCTOBER, 15, 10, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val nowMs = baseCal.timeInMillis

        // 14:30 should schedule on the SAME day (Oct 15)
        val sameDayMs = ReminderScheduler.computeNextDailyTriggerMillis(14, 30, nowMs)
        val sameDayCal = Calendar.getInstance().apply { timeInMillis = sameDayMs }
        assertEquals(15, sameDayCal.get(Calendar.DAY_OF_MONTH))
        assertEquals(14, sameDayCal.get(Calendar.HOUR_OF_DAY))
        assertEquals(30, sameDayCal.get(Calendar.MINUTE))

        // 08:00 is already past 10:00, so it must roll over to NEXT day (Oct 16)
        val nextDayMs = ReminderScheduler.computeNextDailyTriggerMillis(8, 0, nowMs)
        val nextDayCal = Calendar.getInstance().apply { timeInMillis = nextDayMs }
        assertEquals(16, nextDayCal.get(Calendar.DAY_OF_MONTH))
        assertEquals(8, nextDayCal.get(Calendar.HOUR_OF_DAY))
        assertEquals(0, nextDayCal.get(Calendar.MINUTE))

        // Room persistence + toggle + delete
        val id = memoryDao.insertScheduledTask(
            ScheduledTaskEntity(title = "Evening Check", actionType = "briefing", hour = 20, minute = 0, isDaily = true)
        )
        assertTrue(id > 0)
        memoryDao.setScheduledTaskEnabled(id, false)
        assertFalse(memoryDao.getScheduledTaskById(id)!!.isEnabled)
        memoryDao.deleteScheduledTask(id)
        assertNull(memoryDao.getScheduledTaskById(id))
    }

    // 5. Security (Salted SHA-256 PIN), Strict SOS Gate, QR Parser, Music Vibes, Mini Browser Sanitizer & Privacy-Safe Activity Log
    @Test
    fun `security pin hashing SOS safety gate QR parser music vibes and browser sanitizer work strictly`() {
        // PIN hashing & verification
        assertFalse(SecurityManager.setPin(context, "12")) // too short
        assertFalse(SecurityManager.setPin(context, "abcd")) // non-digits
        assertTrue(SecurityManager.setPin(context, "2580"))
        assertTrue(SecurityManager.isAppLockEnabled(context))
        assertTrue(SecurityManager.verifyPin(context, "2580"))
        assertFalse(SecurityManager.verifyPin(context, "9999"))
        SecurityManager.lockSession(context)
        assertTrue(SecurityManager.needsUnlock(context))
        SecurityManager.unlockSession()
        assertFalse(SecurityManager.needsUnlock(context))
        SecurityManager.clearPin(context)
        assertFalse(SecurityManager.isAppLockEnabled(context))

        // Trusted SOS contact add/remove
        SosManager.addTrustedContact(context, "Mom", "+919876543210")
        assertTrue(SosManager.getTrustedContacts(context).any { it.phone == "+919876543210" })
        SosManager.removeTrustedContact(context, "+919876543210")

        // Strict SOS Safety Gate: allow explicit emergency request, deny casual/info/blank
        assertTrue(ToolSafetyGate.evaluate("triggerSos", buildJsonObject {}, "Emergency SOS bhejo").allowed)
        assertFalse(ToolSafetyGate.evaluate("triggerSos", buildJsonObject {}, "hello how are you").allowed)
        assertFalse(ToolSafetyGate.evaluate("triggerSos", buildJsonObject {}, "sos kya hota hai").allowed)
        assertFalse(ToolSafetyGate.evaluate("triggerSos", buildJsonObject {}, "").allowed)

        // QR Payload Parser
        val upiQr = CameraVisionManager.parseQrPayload("upi://pay?pa=merchant@upi&pn=ChaiPoint&am=45")
        assertEquals("UPI", upiQr.type)
        assertTrue(upiQr.displaySummary.contains("ChaiPoint"))
        assertTrue(upiQr.displaySummary.contains("45"))

        val urlQr = CameraVisionManager.parseQrPayload("https://developer.android.com")
        assertEquals("URL", urlQr.type)

        val wifiQr = CameraVisionManager.parseQrPayload("WIFI:T:WPA;S:HomeFiber;P:secret;;")
        assertEquals("WIFI", wifiQr.type)
        assertTrue(wifiQr.displaySummary.contains("HomeFiber"))

        // Music Vibes matcher
        assertEquals(MusicVibe.GYM, MusicVibe.fromQuery("gym workout"))
        assertEquals(MusicVibe.STUDY_BEATS, MusicVibe.fromQuery("padhai study beats"))
        assertEquals(MusicVibe.ROMANTIC, MusicVibe.fromQuery("रोमांटिक गाने"))

        // Mini Browser URL scheme enforcement
        assertEquals("https://example.com", BrowserActivity.sanitizeNavigationUrl("example.com"))
        assertEquals("https://google.com", BrowserActivity.sanitizeNavigationUrl("https://google.com"))
        assertNull(BrowserActivity.sanitizeNavigationUrl("file:///etc/passwd"))
        assertNull(BrowserActivity.sanitizeNavigationUrl("javascript:alert(1)"))
        assertNull(BrowserActivity.sanitizeNavigationUrl("content://com.example/secret"))

        // Privacy-safe Activity History hides message bodies
        val msgSummary = ActivityHistoryManager.buildPrivacySafeSummary("sendWhatsAppMessage", "SUCCESS", "Rahul")
        assertTrue(msgSummary.contains("content hidden for privacy"))
    }
}
