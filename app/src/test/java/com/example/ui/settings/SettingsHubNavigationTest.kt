package com.example.ui.settings

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.example.ui.theme.MyApplicationTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h1400dp-xxhdpi", sdk = [36])
class SettingsHubNavigationTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun `settings hub renders all 5 categories and navigates into each subscreen and back cleanly`() {
        composeTestRule.setContent {
            MyApplicationTheme(darkTheme = true) {
                RafelSettingsScreen(
                    onNavigateBack = {},
                    onRelaunchSetup = {}
                )
            }
        }
        composeTestRule.waitForIdle()

        // Verify all 5 Hub Categories are visible
        composeTestRule.onNodeWithTag("settings_hub_assistant").assertIsDisplayed()
        composeTestRule.onNodeWithTag("settings_hub_work_messages").assertIsDisplayed()
        composeTestRule.onNodeWithTag("settings_hub_memory_data").assertIsDisplayed()
        composeTestRule.onNodeWithTag("settings_hub_system_security").assertIsDisplayed()
        composeTestRule.onNodeWithTag("settings_hub_personal").assertIsDisplayed()

        // 1. Assistant
        composeTestRule.onNodeWithTag("settings_hub_assistant").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("settings_section_assistant").assertIsDisplayed()
        composeTestRule.onNodeWithTag("settings_back_button").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("settings_hub_list").assertIsDisplayed()

        // 2. Work & Messages
        composeTestRule.onNodeWithTag("settings_hub_work_messages").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("settings_section_work_messages").assertIsDisplayed()
        composeTestRule.onNodeWithTag("settings_back_button").performClick()
        composeTestRule.waitForIdle()

        // 3. Memory & Data
        composeTestRule.onNodeWithTag("settings_hub_memory_data").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("settings_section_memory_data").assertIsDisplayed()
        composeTestRule.onNodeWithTag("settings_back_button").performClick()
        composeTestRule.waitForIdle()

        // 4. System & Security
        composeTestRule.onNodeWithTag("settings_hub_system_security").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("settings_section_system_security").assertIsDisplayed()
        composeTestRule.onNodeWithTag("settings_back_button").performClick()
        composeTestRule.waitForIdle()

        // 5. Personal
        composeTestRule.onNodeWithTag("settings_hub_personal").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("settings_section_personal").assertIsDisplayed()
        composeTestRule.onNodeWithTag("settings_back_button").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("settings_hub_list").assertIsDisplayed()
    }
}
