package com.example.tools

import android.Manifest
import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.ContactsContract
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.core.app.ApplicationProvider
import com.example.accessibility.RafelAccessibilityService
import com.example.live.LiveSessionManager
import com.example.messaging.adapters.WhatsAppMessagingAdapter
import com.example.messaging.model.ComposeResult
import com.example.phone.PhoneControlManager
import com.example.voice.VoiceConfig
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class WhatsAppAndYouTubeReliabilityTest {

    private lateinit var app: Application
    private lateinit var phoneControl: PhoneControlManager

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        phoneControl = PhoneControlManager(app)
        VoiceConfig.setWhatsAppAutoSendEnabled(app, false)
    }

    @Test
    fun searchYouTube_launchesActionViewWithResultsUriAndYouTubePackage() {
        val result = phoneControl.searchYouTube("Arijit Singh songs")
        assertTrue("Expected SUCCESS response, got: $result", result.startsWith("SUCCESS:"))

        val startedIntent = Shadows.shadowOf(app).nextStartedActivity
        assertNotNull("Expected YouTube search Intent to be launched", startedIntent)
        assertEquals(Intent.ACTION_VIEW, startedIntent.action)
        assertEquals("com.google.android.youtube", startedIntent.`package`)
        assertEquals(
            "https://www.youtube.com/results?search_query=Arijit%20Singh%20songs",
            startedIntent.dataString
        )
        assertTrue(
            "Expected FLAG_ACTIVITY_NEW_TASK",
            (startedIntent.flags and Intent.FLAG_ACTIVITY_NEW_TASK) != 0
        )
    }

    @Test
    fun phoneNumberNormalization_addsCountryCodeAndStripsFormatting() {
        assertEquals("919876543210", PhoneControlManager.normalizeWhatsAppPhoneNumber("9876543210", app))
        assertEquals("919876543210", PhoneControlManager.normalizeWhatsAppPhoneNumber("98765-43210", app))
        assertEquals("919876543210", PhoneControlManager.normalizeWhatsAppPhoneNumber("09876543210", app))
        assertEquals("919876543210", PhoneControlManager.normalizeWhatsAppPhoneNumber("+91 98765-43210", app))
        assertEquals("919876543210", PhoneControlManager.normalizeWhatsAppPhoneNumber("0091 98765 43210", app))
        assertEquals("14155550199", PhoneControlManager.normalizeWhatsAppPhoneNumber("+1 (415) 555-0199", app))
    }

    @Test
    fun whatsAppMessagingAdapter_normalizesPhoneBeforeLaunchingApiLink() {
        val pkgInfo = PackageInfo().apply { packageName = "com.whatsapp" }
        Shadows.shadowOf(app.packageManager).installPackage(pkgInfo)

        val adapter = WhatsAppMessagingAdapter(isBusiness = false)
        val result = adapter.composeMessage(app, "Rahul", "098765-43210", "Hi bhai")

        assertTrue("Expected DraftPrepared, got $result", result is ComposeResult.DraftPrepared)
        val launched = Shadows.shadowOf(app).nextStartedActivity
        assertNotNull(launched)
        assertEquals(Intent.ACTION_VIEW, launched.action)
        assertEquals("com.whatsapp", launched.`package`)
        assertEquals(
            "https://api.whatsapp.com/send?phone=919876543210&text=Hi%20bhai",
            launched.dataString
        )
    }

    @Test
    fun crossScriptContactLookup_matchesDevanagariAndLatinAndWhatsAppProfileFallback() {
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.READ_CONTACTS)

        // Register a fake Contacts ContentProvider supporting both Phone & WhatsApp Profile Data rows
        Robolectric.buildContentProvider(FakeContactsProvider::class.java)
            .create(ContactsContract.AUTHORITY)

        // Latin query "Rahul" finds Devanagari contact "राहुल"
        val devMatch = phoneControl.findContacts("Rahul")
        assertEquals(1, devMatch.size)
        assertEquals("राहुल", devMatch.first().first)
        assertEquals("9876543210", devMatch.first().second)

        // Devanagari query "प्रिया" finds Latin contact "Priya"
        val latinMatch = phoneControl.findContacts("प्रिया")
        assertEquals(1, latinMatch.size)
        assertEquals("Priya", latinMatch.first().first)
        assertEquals("+919123456789", latinMatch.first().second)

        // Phonetic spelling tolerance: "Pooja" matches "पूजा"
        val poojaMatch = phoneControl.findContacts("Pooja")
        assertEquals(1, poojaMatch.size)
        assertEquals("पूजा", poojaMatch.first().first)

        // Fallback to ContactsContract.Data vnd.com.whatsapp.profile when Phone table has no entry
        val waOnlyMatch = phoneControl.findContacts("Vikram")
        assertEquals(1, waOnlyMatch.size)
        assertEquals("विक्रम", waOnlyMatch.first().first)
        assertEquals("919988776655", waOnlyMatch.first().second)
    }

    @Test
    fun intentRouterAndSafetyGate_handleBroadYouTubeAndWhatsAppPhrasings() {
        // 1. YouTube search variants
        val yt1 = AssistantIntentRouter.classifyIntent("YouTube par Arijit Singh dikhao")
        assertEquals(AssistantIntent.SEARCH_YOUTUBE, yt1.intent)
        assertEquals("arijit singh", yt1.target)
        assertTrue(
            ToolSafetyGate.evaluate(
                "searchYouTube",
                buildJsonObject { put("query", "Arijit Singh") },
                "YouTube par Arijit Singh dikhao"
            ).allowed
        )

        val yt2 = AssistantIntentRouter.classifyIntent("you tube par DJ song sunao")
        assertEquals(AssistantIntent.SEARCH_YOUTUBE, yt2.intent)
        assertEquals("dj song", yt2.target)
        assertTrue(
            ToolSafetyGate.evaluate(
                "searchYouTube",
                buildJsonObject { put("query", "DJ song") },
                "you tube par DJ song sunao"
            ).allowed
        )

        val yt3 = AssistantIntentRouter.classifyIntent("YouTube khol ke search karo lofi beats")
        assertEquals(AssistantIntent.SEARCH_YOUTUBE, yt3.intent)
        assertEquals("lofi beats", yt3.target)

        val yt4 = AssistantIntentRouter.classifyIntent("यू ट्यूब पर हनुमान चालीसा लगाओ")
        assertEquals(AssistantIntent.SEARCH_YOUTUBE, yt4.intent)
        assertEquals("हनुमान चालीसा", yt4.target)
        assertTrue(
            ToolSafetyGate.evaluate(
                "searchYouTube",
                buildJsonObject { put("query", "हनुमान चालीसा") },
                "यू ट्यूब पर हनुमान चालीसा लगाओ"
            ).allowed
        )

        // Pure YouTube open must NOT become SEARCH_YOUTUBE
        val ytOpen = AssistantIntentRouter.classifyIntent("you tube kholo")
        assertEquals(AssistantIntent.OPEN_APP, ytOpen.intent)

        // 2. WhatsApp messaging variants
        val wa1 = AssistantIntentRouter.classifyIntent("Rahul ko WhatsApp me hi bhej do")
        assertEquals(AssistantIntent.SEND_WHATSAPP, wa1.intent)
        assertEquals("Rahul", wa1.target)
        assertEquals("hi", wa1.secondaryData)
        assertTrue(
            ToolSafetyGate.evaluate(
                "sendWhatsAppMessage",
                buildJsonObject { put("contactName", "Rahul"); put("message", "hi") },
                "Rahul ko WhatsApp me hi bhej do"
            ).allowed
        )

        val wa2 = AssistantIntentRouter.classifyIntent("Rahul ko WhatsApp me hi likh do")
        assertEquals(AssistantIntent.SEND_WHATSAPP, wa2.intent)
        assertEquals("Rahul", wa2.target)
        assertEquals("hi", wa2.secondaryData)

        val wa3 = AssistantIntentRouter.classifyIntent("WhatsApp me message karo Rahul ko")
        assertEquals(AssistantIntent.SEND_WHATSAPP, wa3.intent)
        assertEquals("Rahul", wa3.target)
        assertTrue(
            ToolSafetyGate.evaluate(
                "sendWhatsAppMessage",
                buildJsonObject { put("contactName", "Rahul"); put("message", "hello") },
                "WhatsApp me message karo Rahul ko"
            ).allowed
        )

        val wa4 = AssistantIntentRouter.classifyIntent("WhatsApp pe Rahul ko bol do kal aana")
        assertEquals(AssistantIntent.SEND_WHATSAPP, wa4.intent)
        assertEquals("Rahul", wa4.target)
        assertEquals("kal aana", wa4.secondaryData)

        val wa5 = AssistantIntentRouter.classifyIntent("Rahul ko whats app par message bhej do")
        assertEquals(AssistantIntent.SEND_WHATSAPP, wa5.intent)
        assertEquals("Rahul", wa5.target)
        assertTrue(
            ToolSafetyGate.evaluate(
                "sendWhatsAppMessage",
                buildJsonObject { put("contactName", "Rahul"); put("message", "hello") },
                "Rahul ko whats app par message bhej do"
            ).allowed
        )

        val wa6 = AssistantIntentRouter.classifyIntent("Rahul ko what's app par hi bhej do")
        assertEquals(AssistantIntent.SEND_WHATSAPP, wa6.intent)
        assertEquals("Rahul", wa6.target)
        assertEquals("hi", wa6.secondaryData)

        val wa7 = AssistantIntentRouter.classifyIntent("राहुल को व्हाट्स ऐप पर हाय भेज दो")
        assertEquals(AssistantIntent.SEND_WHATSAPP, wa7.intent)
        assertEquals("राहुल", wa7.target)
        assertEquals("हाय", wa7.secondaryData)
        assertTrue(
            ToolSafetyGate.evaluate(
                "sendWhatsAppMessage",
                buildJsonObject { put("contactName", "Rahul"); put("message", "Hi") },
                "राहुल को व्हाट्स ऐप पर हाय भेज दो"
            ).allowed
        )
    }

    @Test
    fun liveSessionSetupPrompt_includesSearchYouTubeGuidance() {
        val session = LiveSessionManager(
            context = app,
            toolEngine = ToolExecutionEngine(app),
            onAudioOut = { _, _ -> }
        )
        val setupJson = session.buildSetupMessageJson().toString()
        assertTrue(
            "Setup prompt must list searchYouTube tool explicitly",
            setupJson.contains("searchYouTube") && setupJson.contains("YouTube par video/song search karo")
        )
        assertTrue(
            "Setup prompt must instruct Gemini to call searchYouTube instead of googleSearch",
            setupJson.contains("ALWAYS call `searchYouTube(query)`")
        )
    }

    @Test
    fun accessibilityService_detectsWhatsAppEntryAndSendResourceIdsAndDraftVerification() {
        val root = AccessibilityNodeInfo.obtain().apply {
            packageName = "com.whatsapp"
            isVisibleToUser = true
        }
        val entry = AccessibilityNodeInfo.obtain().apply {
            packageName = "com.whatsapp"
            viewIdResourceName = "com.whatsapp:id/entry"
            isEditable = true
            isVisibleToUser = true
            text = "Hi bhai kal milte hain"
            isShowingHintText = false
        }
        val sendBtn = AccessibilityNodeInfo.obtain().apply {
            packageName = "com.whatsapp"
            viewIdResourceName = "com.whatsapp:id/send"
            contentDescription = "Send"
            isClickable = true
            isVisibleToUser = true
        }
        Shadows.shadowOf(root).addChild(entry)
        Shadows.shadowOf(root).addChild(sendBtn)

        assertTrue(RafelAccessibilityService.isWhatsAppPackage("com.whatsapp"))
        assertTrue(RafelAccessibilityService.isWhatsAppPackage("com.whatsapp.w4b"))
        assertFalse(RafelAccessibilityService.isWhatsAppPackage("com.android.settings"))

        val foundEntry = RafelAccessibilityService.findWhatsAppEntryNode(root, "com.whatsapp")
        assertNotNull("Expected to detect com.whatsapp:id/entry node", foundEntry)
        assertEquals("com.whatsapp:id/entry", foundEntry?.viewIdResourceName)

        val foundSend = RafelAccessibilityService.findWhatsAppSendButtonNode(root, "com.whatsapp")
        assertNotNull("Expected to detect com.whatsapp:id/send node", foundSend)
        assertEquals("com.whatsapp:id/send", foundSend?.viewIdResourceName)

        // Draft verification before send
        assertTrue(RafelAccessibilityService.hasDraftInEntryNode(foundEntry, "Hi bhai kal milte hain"))
        assertFalse(RafelAccessibilityService.isEntryNodeCleared(foundEntry, "Hi bhai kal milte hain"))

        // After send clears the message box (empty or hint text)
        entry.text = "Message"
        entry.isShowingHintText = true
        assertFalse(RafelAccessibilityService.hasDraftInEntryNode(entry, "Hi bhai kal milte hain"))
        assertTrue(RafelAccessibilityService.isEntryNodeCleared(entry, "Hi bhai kal milte hain"))

        // WhatsApp Business `:id/send` and Hindi "भेजें" fallback
        val w4bRoot = AccessibilityNodeInfo.obtain().apply {
            packageName = "com.whatsapp.w4b"
            isVisibleToUser = true
        }
        val w4bSend = AccessibilityNodeInfo.obtain().apply {
            packageName = "com.whatsapp.w4b"
            viewIdResourceName = "com.whatsapp.w4b:id/send"
            isClickable = true
            isVisibleToUser = true
        }
        Shadows.shadowOf(w4bRoot).addChild(w4bSend)
        assertEquals(
            "com.whatsapp.w4b:id/send",
            RafelAccessibilityService.findWhatsAppSendButtonNode(w4bRoot, "com.whatsapp.w4b")?.viewIdResourceName
        )

        val hindiRoot = AccessibilityNodeInfo.obtain().apply {
            packageName = "com.whatsapp"
            isVisibleToUser = true
        }
        val hindiSend = AccessibilityNodeInfo.obtain().apply {
            packageName = "com.whatsapp"
            contentDescription = "भेजें"
            isClickable = true
            isVisibleToUser = true
        }
        Shadows.shadowOf(hindiRoot).addChild(hindiSend)
        assertEquals(
            "भेजें",
            RafelAccessibilityService.findWhatsAppSendButtonNode(hindiRoot, "com.whatsapp")?.contentDescription?.toString()
        )

        val emptyRoot = AccessibilityNodeInfo.obtain().apply { packageName = "com.whatsapp" }
        assertNull(RafelAccessibilityService.findWhatsAppSendButtonNode(emptyRoot, "com.whatsapp"))

        // VoiceConfig auto-send preference toggle
        assertFalse(VoiceConfig.isWhatsAppAutoSendEnabled(app))
        VoiceConfig.setWhatsAppAutoSendEnabled(app, true)
        assertTrue(VoiceConfig.isWhatsAppAutoSendEnabled(app))
    }

    class FakeContactsProvider : ContentProvider() {
        override fun onCreate(): Boolean = true

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?
        ): Cursor {
            return when (uri) {
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI -> {
                    MatrixCursor(
                        arrayOf(
                            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                            ContactsContract.CommonDataKinds.Phone.NUMBER
                        )
                    ).apply {
                        addRow(arrayOf("राहुल", "9876543210"))
                        addRow(arrayOf("Priya", "+919123456789"))
                        addRow(arrayOf("पूजा", "09988112233"))
                    }
                }
                ContactsContract.Data.CONTENT_URI -> {
                    MatrixCursor(
                        arrayOf(
                            ContactsContract.Data.DISPLAY_NAME,
                            ContactsContract.Data.DATA1,
                            ContactsContract.Data.DATA3
                        )
                    ).apply {
                        if (selectionArgs?.firstOrNull() == "vnd.android.cursor.item/vnd.com.whatsapp.profile") {
                            addRow(arrayOf("विक्रम", "919988776655@s.whatsapp.net", "Message +91 99887 76655"))
                        }
                    }
                }
                else -> MatrixCursor(arrayOf())
            }
        }

        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
    }
}
