package com.example.tools

import android.app.Application
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.ResolveInfo
import androidx.test.core.app.ApplicationProvider
import com.example.live.LiveSessionManager
import kotlinx.coroutines.runBlocking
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
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class WhatsAppOpenReliabilityTest {

    private lateinit var app: Application

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
    }

    private fun installFakeWhatsApp(packageName: String = "com.whatsapp", label: String = "WhatsApp") {
        val shadowPm = shadowOf(app.packageManager)
        val appInfo = ApplicationInfo().apply {
            this.packageName = packageName
            this.nonLocalizedLabel = label
        }
        val activityInfo = ActivityInfo().apply {
            this.packageName = packageName
            this.name = "$packageName.Main"
            this.applicationInfo = appInfo
            this.nonLocalizedLabel = label
            this.exported = true
        }
        val pkgInfo = PackageInfo().apply {
            this.packageName = packageName
            this.applicationInfo = appInfo
            this.activities = arrayOf(activityInfo)
        }
        shadowPm.installPackage(pkgInfo)

        val resolveInfo = ResolveInfo().apply {
            this.activityInfo = activityInfo
            this.nonLocalizedLabel = label
        }
        val mainLauncherIntent = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
            setPackage(packageName)
        }
        @Suppress("DEPRECATION")
        shadowPm.addResolveInfoForIntent(mainLauncherIntent, resolveInfo)
        @Suppress("DEPRECATION")
        shadowPm.addResolveInfoForIntent(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER),
            resolveInfo
        )
    }

    @Test
    fun appLauncherTool_normalizesAndLaunchesAllHindiAndHinglishWhatsAppVariants() = runBlocking {
        installFakeWhatsApp()
        val launcher = AppLauncherTool(app)

        val variants = listOf(
            "WhatsApp",
            "whatsapp",
            "Whats App",
            "What's App",
            "watsapp",
            "व्हाट्सएप",
            "व्हाट्सऐप",
            "वॉट्सऐप",
            "वाट्सएप",
            "व्हाट्स ऐप",
            "व्हाट्सऐप खोलो",
            "जरा व्हाट्सऐप खोल दो ना",
            "मेरा WhatsApp ओपन कर दो",
            "com.whatsapp"
        )

        variants.forEach { variant ->
            val result = launcher.launchApp(variant)
            assertTrue("Expected Success for '$variant', got $result", result is AppLaunchResult.Success)
            val success = result as AppLaunchResult.Success
            assertEquals("WhatsApp", success.appName)
            assertEquals("com.whatsapp", success.packageName)
        }
    }

    @Test
    fun appLauncherTool_launchesWhatsAppBusinessWhenStandardWhatsAppAbsent() = runBlocking {
        installFakeWhatsApp(packageName = "com.whatsapp.w4b", label = "WhatsApp Business")
        val launcher = AppLauncherTool(app)

        val result = launcher.launchApp("व्हाट्सऐप")
        assertTrue("Expected Success via com.whatsapp.w4b, got $result", result is AppLaunchResult.Success)
        assertEquals("com.whatsapp.w4b", (result as AppLaunchResult.Success).packageName)
    }

    @Test
    fun safetyGateAndExecutionEngine_ignoreEmptyOrWrongPackageNameAndOpenWhatsApp() = runBlocking {
        installFakeWhatsApp()
        val engine = ToolExecutionEngine(app)

        // Bug case 1: Gemini passes {"appName": "WhatsApp", "packageName": ""}
        val argsEmptyPkg = buildJsonObject {
            put("appName", "WhatsApp")
            put("packageName", "")
        }
        val gate1 = ToolSafetyGate.evaluate(
            toolName = "openApp",
            args = argsEmptyPkg,
            turnContext = UserTurnContext("turn_1", "WhatsApp खोलो", "call_empty_pkg")
        )
        assertTrue("ToolSafetyGate must allow openApp when packageName is empty string: ${gate1.reason}", gate1.allowed)
        assertEquals("WhatsApp", gate1.target)

        val exec1 = engine.execute(
            name = "openApp",
            args = argsEmptyPkg,
            turnContext = UserTurnContext("turn_1b", "WhatsApp खोलो", "call_empty_pkg_exec")
        )
        assertTrue("Execution must succeed with empty packageName, got: $exec1", exec1.startsWith("SUCCESS:"))

        // Bug case 2: Gemini guesses wrong packageName alongside valid appName
        val argsWrongPkg = buildJsonObject {
            put("appName", "व्हाट्सऐप")
            put("packageName", "com.whatsapp.android.fake")
        }
        val exec2 = engine.execute(
            name = "openApp",
            args = argsWrongPkg,
            turnContext = UserTurnContext("turn_2", "व्हाट्सऐप खोल दो", "call_wrong_pkg")
        )
        assertTrue("Execution must fall back to appName and succeed, got: $exec2", exec2.startsWith("SUCCESS:"))
    }

    @Test
    fun intentRouter_matchesNaturalSpokenHindiHinglishAndEnglishWhatsAppOpenPhrases() {
        val phrases = listOf(
            "WhatsApp खोलो",
            "WhatsApp खोल दो",
            "WhatsApp खोल दो ना",
            "WhatsApp खोलिए",
            "व्हाट्सऐप खोलो",
            "व्हाट्सऐप को खोल दो",
            "वॉट्सऐप ओपन कर दो",
            "व्हाट्स ऐप चालू करो",
            "मेरा WhatsApp खोलो भाई",
            "जरा WhatsApp खोल दो यार",
            "kholo WhatsApp",
            "open kar do WhatsApp",
            "What's app kholo",
            "WhatsApp ko open karo",
            "WhatsApp khol kar dikhao",
            "Open WhatsApp please"
        )

        phrases.forEach { phrase ->
            val result = AssistantIntentRouter.classifyIntent(phrase)
            assertEquals("Expected OPEN_APP for '$phrase', got $result", AssistantIntent.OPEN_APP, result.intent)
            assertTrue("Expected explicitAction=true for '$phrase'", result.explicitAction)
            assertEquals("Expected target='WhatsApp' for '$phrase'", "WhatsApp", result.target)
        }

        // Greetings must STILL never be classified as OPEN_APP
        val greeting = AssistantIntentRouter.classifyIntent("Hello")
        assertEquals(AssistantIntent.GREETING, greeting.intent)
        assertFalse(greeting.explicitAction)
    }

    @Test
    fun liveSessionManager_fallbackSafetyNetRunsOnlyWhenModelSkippedToolCall() {
        installFakeWhatsApp()
        val engine = ToolExecutionEngine(app)
        val liveManager = LiveSessionManager(
            context = app,
            toolEngine = engine,
            onAudioOut = { _, _ -> },
            onTurnComplete = {},
            onServerInterrupted = {},
            onStateChange = {}
        )

        // 1. Setup message must require appName on openApp
        val setupStr = liveManager.buildSetupMessageJson().toString()
        assertTrue("openApp must require appName", setupStr.contains("\"required\":[\"appName\"]"))
        assertTrue("System prompt must contain App open rule", setupStr.contains("App open rule:"))

        // 2. Fallback maps explicit WhatsApp open transcript, but rejects greetings
        val mapped = liveManager.mapSafeFallbackVoiceAction("व्हाट्सऐप खोल दो ना")
        assertNotNull("Expected fallback action for explicit WhatsApp open", mapped)
        assertEquals("openApp", mapped!!.first)
        assertEquals("WhatsApp", mapped.second["appName"]?.toString()?.trim('"'))
        assertNull("Greeting must never map to fallback action", liveManager.mapSafeFallbackVoiceAction("Hello Rafel"))

        // 3. When Gemini skipped toolCall on turnComplete, fallback triggers ONCE
        val missedTurn = LiveSessionManager.ActiveUserTurn(
            turnId = "turn_live_missed_1",
            startTimeMs = System.currentTimeMillis(),
            transcript = "WhatsApp खोलो"
        )
        assertTrue("First fallback check should trigger", liveManager.maybeExecuteMissedVoiceActionOnTurnComplete(missedTurn))
        assertFalse("Second fallback check on same turn must NOT double-fire", liveManager.maybeExecuteMissedVoiceActionOnTurnComplete(missedTurn))

        // 4. When Gemini DID emit a toolCall, fallback must NOT fire
        val handledTurn = LiveSessionManager.ActiveUserTurn(
            turnId = "turn_live_handled_2",
            startTimeMs = System.currentTimeMillis(),
            transcript = "WhatsApp खोलो"
        )
        handledTurn.modelEmittedToolCall.set(true)
        assertFalse("Fallback must not fire if model already emitted a toolCall", liveManager.maybeExecuteMissedVoiceActionOnTurnComplete(handledTurn))
    }
}
