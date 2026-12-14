package com.example.ui.setup

import android.app.Application
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.example.ui.theme.MyApplicationTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h1400dp-xxhdpi", sdk = [36])
class Step1ConnectBrainTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var app: Application

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        val clipboard = app.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("", ""))
    }

    @Test
    fun step1_places_free_key_guide_above_ai_connection_status_and_preserves_ui() {
        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            MyApplicationTheme {
                SetupFlowScreen(onFinish = {})
            }
        }
        composeRule.mainClock.advanceTimeBy(150L)

        composeRule.onNodeWithText("RAFEL SETUP").assertIsDisplayed()
        composeRule.onNodeWithText("Connect Rafel's Brain").assertDoesNotExist()
        composeRule.onNodeWithText("Rafel uses Google's ultra-low-latency", substring = true).assertDoesNotExist()
        composeRule.onNodeWithText("AI Connection Status").assertIsDisplayed()
        composeRule.onNodeWithTag("gemini_api_key_input").assertIsDisplayed()
        composeRule.onNodeWithTag("test_connection_button").assertIsDisplayed()
        composeRule.onNodeWithTag("save_continue_button").assertIsDisplayed()

        // Compact 4-step Hinglish guide
        composeRule.onNodeWithTag("hinglish_api_guide_card").assertIsDisplayed()
        composeRule.onNodeWithText("FREE GEMINI KEY GUIDE").assertIsDisplayed()
        composeRule.onNodeWithText("Neeche \"Free key lo\" dabao. Google AI Studio khulega.").assertIsDisplayed()
        composeRule.onNodeWithText("Apne Google account se sign in karo.").assertIsDisplayed()
        composeRule.onNodeWithText("\"Create API key\" dabao. Koi bhi project chuno. Phir \"Copy\" dabao.").assertIsDisplayed()
        composeRule.onNodeWithText("Rafel me wapas aao aur \"Paste karo\" dabao.").assertIsDisplayed()

        // Verify vertical order: Guide -> Free Key button -> AI Connection Status card
        val guideBounds = composeRule.onNodeWithTag("hinglish_api_guide_card").getUnclippedBoundsInRoot()
        val freeKeyBounds = composeRule.onNodeWithTag("free_key_button").getUnclippedBoundsInRoot()
        val statusCardBounds = composeRule.onNodeWithTag("ai_connection_status_card").getUnclippedBoundsInRoot()

        assertTrue(
            "Free Gemini Key guide must appear above Free key button",
            guideBounds.bottom <= freeKeyBounds.top
        )
        assertTrue(
            "Free key button must appear above AI Connection Status card",
            freeKeyBounds.bottom <= statusCardBounds.top
        )
    }

    @Test
    fun free_key_button_cycles_only_hinglish_and_english_and_opens_chrome_url() {
        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            MyApplicationTheme {
                SetupFlowScreen(onFinish = {})
            }
        }
        composeRule.mainClock.advanceTimeBy(150L)

        composeRule.onNodeWithTag("free_key_button").assertIsDisplayed()
        composeRule.onNodeWithText("Free key lo").assertIsDisplayed()
        composeRule.onNodeWithText("फ्री API Key लें").assertDoesNotExist()

        composeRule.mainClock.advanceTimeBy(2550L)
        composeRule.mainClock.advanceTimeBy(450L)
        composeRule.onNodeWithText("Get Free Key").assertIsDisplayed()
        composeRule.onNodeWithText("फ्री API Key लें").assertDoesNotExist()

        composeRule.mainClock.advanceTimeBy(2550L)
        composeRule.mainClock.advanceTimeBy(450L)
        composeRule.onNodeWithText("Free key lo").assertIsDisplayed()
        composeRule.onNodeWithText("फ्री API Key लें").assertDoesNotExist()

        composeRule.onNodeWithTag("free_key_button").performClick()
        composeRule.mainClock.advanceTimeBy(100L)
        val launched: Intent? = Shadows.shadowOf(app).nextStartedActivity
        assertNotNull("Expected browser intent when Free key lo is tapped", launched)
        assertEquals(Intent.ACTION_VIEW, launched?.action)
        assertEquals(GEMINI_API_KEY_URL, launched?.data?.toString())
        assertEquals(CHROME_PACKAGE_NAME, launched?.`package`)
    }

    @Test
    fun openGeminiApiKeyInChrome_falls_back_to_default_browser_when_chrome_unavailable() {
        val startedIntents = mutableListOf<Intent>()
        val wrappedContext = object : ContextWrapper(app) {
            override fun startActivity(intent: Intent?) {
                if (intent != null) {
                    startedIntents.add(intent)
                    if (intent.`package` == CHROME_PACKAGE_NAME) {
                        throw ActivityNotFoundException("Chrome not installed")
                    }
                }
            }
        }

        val opened = openGeminiApiKeyInChrome(wrappedContext)
        assertTrue(opened)
        assertEquals(2, startedIntents.size)
        assertEquals(CHROME_PACKAGE_NAME, startedIntents[0].`package`)
        assertNull("Fallback intent must clear package to use default browser", startedIntents[1].`package`)
        assertEquals(GEMINI_API_KEY_URL, startedIntents[1].data?.toString())
    }

    @Test
    fun paste_karo_button_trims_clipboard_and_handles_empty_clipboard() {
        val clipboard = app.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager

        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            MyApplicationTheme {
                SetupFlowScreen(onFinish = {})
            }
        }
        composeRule.mainClock.advanceTimeBy(150L)

        // Empty clipboard -> warns user without crashing
        clipboard.setPrimaryClip(ClipData.newPlainText("empty", "   \n  "))
        composeRule.onNodeWithTag("paste_api_key_button").performClick()
        composeRule.mainClock.advanceTimeBy(150L)
        assertEquals("Clipboard khali hai.", ShadowToast.getTextOfLatestToast())

        // Non-empty clipboard with whitespace/newlines -> trimmed cleanly and enables Test Connection
        clipboard.setPrimaryClip(ClipData.newPlainText("key", " \n  AIzaSyRafelTestKey9876  \n "))
        composeRule.onNodeWithTag("paste_api_key_button").performClick()
        composeRule.mainClock.advanceTimeBy(150L)

        assertEquals("AIzaSyRafelTestKey9876", readTrimmedClipboardText(app))
        composeRule.onNodeWithTag("test_connection_button").assertIsEnabled()
    }
}
