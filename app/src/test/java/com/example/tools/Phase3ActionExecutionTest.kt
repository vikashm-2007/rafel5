package com.example.tools

import android.Manifest
import android.app.AppOpsManager
import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.os.Process
import android.provider.ContactsContract
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import com.example.capability.CapabilityStatus
import com.example.capability.SelfAwarenessEngine
import com.example.conversation.RafelConversationManager
import com.example.live.LiveSessionManager
import com.example.memory.ConversationTurnEntity
import com.example.memory.MemoryManager
import com.example.memory.RafelMemoryDatabase
import com.example.messaging.MessagingHub
import com.example.phone.PendingAction
import com.example.phone.PhoneControlManager
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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

/**
 * Phase 3 Advanced Action Execution & Real-World Intelligence verification suite.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Phase3ActionExecutionTest {

    private lateinit var app: Application
    private lateinit var context: Context
    private lateinit var phoneControl: PhoneControlManager
    private lateinit var toolEngine: ToolExecutionEngine
    private lateinit var conversationManager: RafelConversationManager

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        context = app
        context.getSharedPreferences("RafelPrefs", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("rafel_settings", Context.MODE_PRIVATE).edit().clear().commit()
        PhoneControlManager.clearPendingAction()
        SelfAwarenessEngine.resetInstanceForTesting()

        Shadows.shadowOf(app).denyPermissions(
            Manifest.permission.READ_CONTACTS,
            Manifest.permission.CALL_PHONE,
            Manifest.permission.POST_NOTIFICATIONS,
            Manifest.permission.SEND_SMS,
            Manifest.permission.WRITE_SETTINGS
        )

        val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
        Shadow.extract<ShadowAppOpsManager>(appOps).setMode(
            AppOpsManager.OPSTR_WRITE_SETTINGS,
            Process.myUid(),
            context.packageName,
            AppOpsManager.MODE_ERRORED
        )

        phoneControl = PhoneControlManager(context)
        toolEngine = ToolExecutionEngine(context)
        conversationManager = RafelConversationManager.getInstance(context)
        conversationManager.clearAllHistory()
    }

    @After
    fun tearDown() {
        PhoneControlManager.clearPendingAction()
        SelfAwarenessEngine.resetInstanceForTesting()
    }

    private fun registerMockContacts(rows: List<Pair<String, String>>) {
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
                rows.forEach { (name, num) -> cursor.addRow(arrayOf(name, num)) }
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

    // 1. Contact Intelligence
    @Test
    fun contactIntelligence_handlesMissingPermission_crossScript_honorifics_andMaskedDuplicates() = runBlocking {
        // Missing READ_CONTACTS permission -> honest PERMISSION_DENIED
        val deniedResult = phoneControl.requestCallContact("Rahul")
        assertTrue("Expected PERMISSION_DENIED, got: $deniedResult", deniedResult.startsWith("PERMISSION_DENIED:"))

        val hubDenied = MessagingHub(context).composeMessage(
            platformName = "WhatsApp",
            recipientName = "Rahul",
            messageText = "Hello"
        )
        assertTrue(
            "MessagingHub must report PERMISSION_DENIED/NOT_INSTALLED safely when contacts missing, got: $hubDenied",
            hubDenied.startsWith("PERMISSION_DENIED:") || hubDenied.startsWith("NOT_INSTALLED:")
        )

        @Suppress("DEPRECATION")
        Shadows.shadowOf(context.packageManager).installPackage(PackageInfo().apply { packageName = "com.whatsapp" })
        val hubContactsDenied = MessagingHub(context).composeMessage(
            platformName = "WhatsApp",
            recipientName = "Rahul",
            messageText = "Hello"
        )
        assertTrue(
            "MessagingHub must report PERMISSION_DENIED when WhatsApp is installed and READ_CONTACTS missing, got: $hubContactsDenied",
            hubContactsDenied.startsWith("PERMISSION_DENIED:")
        )

        Shadows.shadowOf(app).grantPermissions(Manifest.permission.READ_CONTACTS)
        registerMockContacts(
            listOf(
                "राहुल शर्मा" to "+91 98765 43210",
                "राहुल शर्मा" to "09876543210", // duplicate formatted number -> should deduplicate
                "राहुल ऑफिस" to "9811122233",
                "अमित भाई" to "9899900011"
            )
        )

        // Cross-script Hinglish -> Devanagari + honorific stripping ("Rahul" / "Amit ji")
        val rahulMatches = phoneControl.findContacts("Rahul")
        assertEquals("Normalized duplicates of +91 98765 43210 must dedup cleanly", 2, rahulMatches.size)

        val amitHonorific = phoneControl.findContacts("Amit ji")
        assertEquals(1, amitHonorific.size)
        assertEquals("अमित भाई", amitHonorific.first().first)

        // Ambiguous prompt must mask phone numbers (last 4 digits only)
        val ambiguousCall = phoneControl.requestCallContact("Rahul")
        assertTrue("Multiple matching numbers must prompt AMBIGUOUS, got: $ambiguousCall",
            ambiguousCall.startsWith("AMBIGUOUS:")
        )
        assertTrue(ambiguousCall.contains("***3210"))
        assertTrue(ambiguousCall.contains("***2233"))
        assertFalse("Full raw number must be masked in AMBIGUOUS prompt", ambiguousCall.contains("98765"))
    }

    // 2. Smart Calling
    @Test
    fun smartCalling_confirmationGate_andCallVsDialFallback() = runBlocking {
        val prefs = context.getSharedPreferences("RafelPrefs", Context.MODE_PRIVATE)
        assertFalse("direct_calling_enabled must remain false by default", prefs.getBoolean("direct_calling_enabled", false))

        Shadows.shadowOf(app).grantPermissions(Manifest.permission.READ_CONTACTS)
        registerMockContacts(listOf("Priya" to "+919876501234"))

        // Step 1: Unconfirmed call MUST create PendingAction and return NEEDS_CONFIRMATION
        val pendingRes = phoneControl.requestCallContact("Priya", useDialer = false, confirmed = false)
        assertTrue("Expected NEEDS_CONFIRMATION, got: $pendingRes", pendingRes.startsWith("NEEDS_CONFIRMATION:"))
        val pending = PhoneControlManager.pendingActionFlow.value
        assertNotNull("PendingAction should be populated for call confirmation", pending)
        assertEquals(PendingAction.ActionType.CALL, pending!!.type)
        assertTrue(pending.description.contains("Priya"))

        // Step 2: Confirm WITHOUT CALL_PHONE -> fallback to ACTION_DIAL -> PARTIAL_SUCCESS: DIALER_OPENED
        val dialFallbackRes = PhoneControlManager.confirmPendingAction()
        assertTrue(
            "Missing CALL_PHONE must fall back honestly to DIALER_OPENED, got: $dialFallbackRes",
            dialFallbackRes.contains("PARTIAL_SUCCESS") && dialFallbackRes.contains("DIALER_OPENED")
        )
        val parsedFallback = ActionResult.fromRawOutput("searchAndCallContact", dialFallbackRes)
        assertEquals(ActionStatus.PARTIAL_SUCCESS, parsedFallback.status)

        // Step 3: Grant CALL_PHONE and confirm -> ACTION_CALL -> CALL_INITIATED
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.CALL_PHONE)
        val directCallRes = phoneControl.requestCallContact("Priya", useDialer = false, confirmed = true)
        assertTrue(
            "Granted CALL_PHONE + confirmed must initiate direct call, got: $directCallRes",
            directCallRes.startsWith("CALL_INITIATED:")
        )
        val parsedCall = ActionResult.fromRawOutput("searchAndCallContact", directCallRes)
        assertEquals(ActionStatus.SUCCESS, parsedCall.status)
    }

    // 3. WhatsApp Automation
    @Test
    fun whatsappAutomation_confirmationGate_andHonestOpenedVsReadyToSendStates() = runBlocking {
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.READ_CONTACTS)
        @Suppress("DEPRECATION")
        Shadows.shadowOf(context.packageManager).installPackage(PackageInfo().apply { packageName = "com.whatsapp" })
        registerMockContacts(listOf("Neha" to "+919812345678"))

        // Non-empty message with confirmed=false -> NEEDS_CONFIRMATION PendingAction
        val confirmPrompt = phoneControl.openWhatsAppChat("Neha", "Kal milte hain", sendNow = false, confirmed = false)
        assertTrue("Expected NEEDS_CONFIRMATION, got: $confirmPrompt", confirmPrompt.startsWith("NEEDS_CONFIRMATION:"))
        val waPending = PhoneControlManager.pendingActionFlow.value
        assertNotNull(waPending)
        assertEquals(PendingAction.ActionType.WHATSAPP, waPending!!.type)
        assertTrue(waPending.description.contains("Kal milte hain"))

        // Confirmed with non-empty message (Accessibility OFF) -> READY_TO_SEND, never SENT
        val readyRes = PhoneControlManager.confirmPendingAction()
        assertTrue(
            "Without accessibility auto-send, result must be READY_TO_SEND, got: $readyRes",
            readyRes.startsWith("READY_TO_SEND:")
        )
        assertFalse("Must NEVER claim Message sent when only chat draft opened", readyRes.contains("Message sent"))
        val readyStructured = ActionResult.fromRawOutput("sendWhatsAppMessage", readyRes)
        assertEquals(ActionStatus.PARTIAL_SUCCESS, readyStructured.status)
        assertEquals(WhatsAppActionState.READY_TO_SEND, readyStructured.whatsAppState)

        // Empty message (just opening chat) -> OPENED -> SUCCESS
        val openedRes = phoneControl.openWhatsAppChat("Neha", "", sendNow = false, confirmed = false)
        assertTrue("Opening chat without message must return OPENED:, got: $openedRes", openedRes.startsWith("OPENED:"))
        val openedStructured = ActionResult.fromRawOutput("sendWhatsAppMessage", openedRes)
        assertEquals(ActionStatus.SUCCESS, openedStructured.status)
        assertEquals(WhatsAppActionState.OPENED, openedStructured.whatsAppState)
    }

    // 4. Device Control (Torch, Volume, Brightness)
    @Test
    fun deviceControl_flashlightToggle_volumeReadback_andBrightnessPermission() {
        val camMgr = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val shadowCamMgr = Shadow.extract<ShadowCameraManager>(camMgr)

        // No flash camera registered -> graceful ERROR
        val noFlashRes = phoneControl.controlFlashlight("on")
        assertTrue(
            "Missing torch hardware should return clean ERROR, got: $noFlashRes",
            noFlashRes.startsWith("ERROR:") && noFlashRes.contains("Flashlight")
        )

        // Register back camera with FLASH_INFO_AVAILABLE = true
        val chars = ShadowCameraCharacteristics.newCameraCharacteristics()
        val shadowChars = Shadow.extract<ShadowCameraCharacteristics>(chars)
        shadowChars.set(CameraCharacteristics.FLASH_INFO_AVAILABLE, true)
        shadowChars.set(CameraCharacteristics.LENS_FACING, CameraCharacteristics.LENS_FACING_BACK)
        shadowCamMgr.addCamera("0", chars)

        val onRes = phoneControl.controlFlashlight("on")
        assertTrue("Flashlight ON should succeed, got: $onRes", onRes.startsWith("SUCCESS:") && onRes.contains("ON"))

        val toggleRes = phoneControl.controlFlashlight("toggle")
        assertTrue("Flashlight toggle from ON should turn OFF, got: $toggleRes", toggleRes.startsWith("SUCCESS:") && toggleRes.contains("OFF"))

        // Volume percent readback verification
        val audioMgr = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        Shadows.shadowOf(audioMgr).setStreamMaxVolume(15)
        val volRes = phoneControl.setVolumePercent(60)
        assertTrue("Volume percent should verify readback, got: $volRes", volRes.startsWith("SUCCESS:"))
        assertEquals(9, audioMgr.getStreamVolume(AudioManager.STREAM_MUSIC))

        // Brightness without WRITE_SETTINGS -> NEEDS_PERMISSION
        val noBrightPerm = phoneControl.setBrightness(75)
        assertTrue(
            "Missing WRITE_SETTINGS must return NEEDS_PERMISSION, got: $noBrightPerm",
            noBrightPerm.startsWith("NEEDS_PERMISSION:")
        )

        // Grant WRITE_SETTINGS via AppOps + permission and verify SCREEN_BRIGHTNESS write if platform allows
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.WRITE_SETTINGS)
        val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
        Shadow.extract<ShadowAppOpsManager>(appOps).setMode(
            AppOpsManager.OPSTR_WRITE_SETTINGS,
            Process.myUid(),
            context.packageName,
            AppOpsManager.MODE_ALLOWED
        )
        if (Settings.System.canWrite(context)) {
            val brightOk = phoneControl.setBrightness(50)
            assertTrue("Granted WRITE_SETTINGS should verify brightness write, got: $brightOk", brightOk.startsWith("SUCCESS:"))
            val written = Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS, -1)
            assertTrue("SCREEN_BRIGHTNESS should be updated around 128, got $written", written in 126..130)
        }
    }

    // 5. Smart Alarm & Reminders
    @Test
    fun smartAlarmAndReminders_parseHindiDevanagari_andRequireClarificationWhenAmbiguousOrMissing() = runBlocking {
        // Hindi Devanagari digits + period -> explicit 07:00
        val hindiMorningAlarm = AssistantIntentRouter.classifyIntent("सुबह ७ बजे का अलार्म लगाओ")
        assertEquals(AssistantIntent.SET_ALARM, hindiMorningAlarm.intent)
        assertEquals("07:00", hindiMorningAlarm.target)
        assertNull(hindiMorningAlarm.secondaryData)

        // Hinglish "sadhe 6 baje subah ka alarm" -> 06:30
        val halfPast = AssistantIntentRouter.classifyIntent("sadhe 6 baje subah ka alarm lagao")
        assertEquals(AssistantIntent.SET_ALARM, halfPast.intent)
        assertEquals("06:30", halfPast.target)

        // Ambiguous 1..12 without AM/PM -> flags AMBIGUOUS_PERIOD and asks clarification without executing
        val ambiguous = AssistantIntentRouter.classifyIntent("6 baje ka alarm laga do")
        assertEquals(AssistantIntent.SET_ALARM, ambiguous.intent)
        assertEquals("06:00", ambiguous.target)
        assertEquals("AMBIGUOUS_PERIOD", ambiguous.secondaryData)

        val voiceClarify = conversationManager.generateVoiceFallbackReply(
            transcript = "6 baje ka alarm laga do",
            toolEngine = toolEngine
        )
        assertFalse(voiceClarify.isError)
        assertTrue(
            "Ambiguous alarm should ask subah/shaam clarification, got: ${voiceClarify.spokenText}",
            voiceClarify.spokenText.contains("subah", ignoreCase = true) ||
                voiceClarify.spokenText.contains("AM", ignoreCase = true)
        )

        // Missing alarm time -> NEEDS_TIME
        val missingAlarm = AssistantIntentRouter.classifyIntent("alarm lagao")
        assertEquals(AssistantIntent.SET_ALARM, missingAlarm.intent)
        assertEquals("NEEDS_TIME", missingAlarm.target)

        // Invalid time directly on PhoneControlManager -> ERROR
        assertTrue(phoneControl.setAlarm(25, 0).startsWith("ERROR:"))

        // Reminder without time/delay must ask clarification rather than silent 15m default
        val scheduler = ReminderScheduler(context)
        val missingRemRes = scheduler.scheduleReminder("Doctor ko call karna")
        assertTrue(
            "Reminder without time should ask NEEDS_CLARIFICATION, got: $missingRemRes",
            missingRemRes.startsWith("NEEDS_CLARIFICATION:")
        )

        // Reminder with explicit time & granted POST_NOTIFICATIONS -> SUCCESS
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val futureMs = System.currentTimeMillis() + 60 * 60 * 1000L
        val exactRemRes = scheduler.scheduleReminder("Meeting", triggerAtMillis = futureMs)
        assertTrue(
            "Reminder with exact triggerAtMillis should succeed, got: $exactRemRes",
            exactRemRes.startsWith("SUCCESS: Reminder set")
        )
    }

    // 6. Long-Term Memory
    @Test
    fun longTermMemory_savesDevanagariAndExplicitFacts_andRecallsRealHistoryOnly() = runBlocking {
        val db = RafelMemoryDatabase.getInstance(context)
        db.memoryDao().clearAllMemories()
        db.memoryDao().clearAllTurns()

        val memMgr = MemoryManager.getInstance(context)

        // Empty DB recall must NEVER invent facts
        val emptyRecall = memMgr.recallMemoryAndHistory("kal humne kya baat ki", "yesterday")
        assertTrue("Empty DB recall should start with EMPTY:, got: $emptyRecall", emptyRecall.startsWith("EMPTY:"))

        // Devanagari self-fact extraction + explicit saveMemory tool
        memMgr.observeUserUtterance("मेरा नाम रोहित है और मैं पुणे में रहता हूँ")
        var extracted = db.memoryDao().getAllMemories()
        var waitAttempts = 0
        while (extracted.none { it.value.contains("रोहित") } && waitAttempts < 20) {
            kotlinx.coroutines.delay(25)
            extracted = db.memoryDao().getAllMemories()
            waitAttempts++
        }
        assertTrue("Devanagari self-fact should persist in Room", extracted.any { it.value.contains("रोहित") })

        val saveRes = toolEngine.executeStructured(
            "saveMemory",
            buildJsonObject { put("fact", "Meri car ka number MH12AB1234 hai") },
            UserTurnContext("t_mem_1", "Yaad rakhna meri car ka number MH12AB1234 hai", "c_mem_1")
        )
        assertEquals(ActionStatus.SUCCESS, saveRes.status)

        // Seed a yesterday conversation turn directly in Room
        val yesterdayMs = System.currentTimeMillis() - 24L * 60L * 60L * 1000L
        db.memoryDao().insertTurn(
            ConversationTurnEntity(
                role = "user",
                text = "Kal mujhe DSA interview ki tayyari karni hai",
                messageType = "USER_VOICE",
                timestamp = yesterdayMs
            )
        )

        val recallRes = memMgr.recallMemoryAndHistory("kal humne kya baat ki", "yesterday")
        assertEquals(ActionStatus.SUCCESS, ActionResult.fromRawOutput("recallMemory", recallRes).status)
        assertTrue(recallRes.contains("Saved Memories:"))
        assertTrue(recallRes.contains("Conversation History:"))
        assertTrue(recallRes.contains("DSA interview"))
        assertTrue(recallRes.contains("रोहित") || recallRes.contains("MH12AB1234"))
    }

    // 7. Smart Intent & Tool Routing + Safety Guard
    @Test
    fun informationalQuestions_neverTriggerActions_andFallbackMapperSupportsToggleTorchAndMemory() {
        val questions = listOf(
            "alarm kaise set karte hain",
            "timer kya hota hai",
            "torch kaise jalate hain",
            "whatsapp par message kaise bhejte hain"
        )
        for (q in questions) {
            val classified = AssistantIntentRouter.classifyIntent(q)
            assertEquals("Question '$q' must classify as QUESTION", AssistantIntent.QUESTION, classified.intent)
            assertFalse("Question '$q' must have explicitAction = false", classified.explicitAction)

            val turn = UserTurnContext("t_q", q, "c_q")
            val gateDecision = ToolSafetyGate.evaluate("setAlarm", buildJsonObject { put("hour", 7) }, turn)
            assertFalse("ToolSafetyGate must deny action for question '$q'", gateDecision.allowed)
        }

        // Torch toggle & memory recall routing
        val toggleClassified = AssistantIntentRouter.classifyIntent("torch toggle karo")
        assertEquals(AssistantIntent.DEVICE_CONTROL, toggleClassified.intent)
        assertEquals("torch_toggle", toggleClassified.target)

        val liveMgr = LiveSessionManager(context, toolEngine, onAudioOut = { _, _ -> })
        val toggleMapped = liveMgr.mapSafeFallbackVoiceAction("flashlight toggle karo")
        assertNotNull(toggleMapped)
        assertEquals("toggleTorch", toggleMapped!!.first)
        assertEquals("toggle", toggleMapped.second["state"]?.toString()?.trim('"'))

        val recallMapped = liveMgr.mapSafeFallbackVoiceAction("kal humne kya baat ki")
        assertNotNull(recallMapped)
        assertEquals("recallMemory", recallMapped!!.first)
    }

    // 8. Action Verification & Truthful Reply Formatting
    @Test
    fun actionVerification_mapsRawResultsAndNeverMasksFailuresAsSuccess() = runBlocking {
        val permResult = ActionResult.fromRawOutput(
            "searchAndCallContact",
            "PERMISSION_DENIED: Contacts permission required."
        )
        assertEquals(ActionStatus.NEEDS_PERMISSION, permResult.status)
        assertTrue(permResult.toUserFacingMessage().contains("permission", ignoreCase = true))

        val dialFallback = ActionResult.fromRawOutput(
            "searchAndCallContact",
            "PARTIAL_SUCCESS: DIALER_OPENED for Priya."
        )
        assertEquals(ActionStatus.PARTIAL_SUCCESS, dialFallback.status)
        assertFalse(
            "Dialer fallback must NEVER claim 'call mila rahi rahi hoon'",
            dialFallback.toUserFacingMessage().contains("call mila rahi", ignoreCase = true)
        )

        val readyWa = ActionResult.fromRawOutput(
            "sendWhatsAppMessage",
            "READY_TO_SEND: WhatsApp draft ready for Neha"
        )
        assertEquals(ActionStatus.PARTIAL_SUCCESS, readyWa.status)
        assertEquals(WhatsAppActionState.READY_TO_SEND, readyWa.whatsAppState)
        assertFalse(readyWa.toUserFacingMessage().contains("bhej diya", ignoreCase = true))

        // End-to-end Voice Fallback action with missing permission must report failure honestly
        val voicePermDenied = conversationManager.generateVoiceFallbackReply(
            transcript = "Priya ko call karo",
            toolEngine = toolEngine
        )
        assertTrue(
            "Missing READ_CONTACTS on call command should surface permission message, got: ${voicePermDenied.spokenText}",
            voicePermDenied.spokenText.contains("permission", ignoreCase = true) ||
                voicePermDenied.spokenText.contains("Contacts", ignoreCase = true)
        )
    }

    // 9 & 10. Capability Integration & Phase 2 Consistency Guard
    @Test
    fun capabilityRegistry_keeps31Capabilities_andAddsHardwareContextForPhoneControls() {
        val report = SelfAwarenessEngine.getInstance(context).refresh()
        assertEquals(31, report.summary.totalCapabilities)
        assertEquals(CapabilityStatus.NOT_IMPLEMENTED, report.findById("cloud_account_sync")?.status)
        val phoneCap = report.findById("phone_controls")
        assertNotNull(phoneCap)
        assertEquals(CapabilityStatus.AVAILABLE, phoneCap!!.status)
        assertTrue(
            "phone_controls statusReason should describe real flash/settings readiness, got: ${phoneCap.statusReason}",
            phoneCap.statusReason.contains("Flashlight", ignoreCase = true)
        )
    }
}
