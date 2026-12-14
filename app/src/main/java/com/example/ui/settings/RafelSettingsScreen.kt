package com.example.ui.settings

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.example.RafelForegroundService
import com.example.floating.RafelFloatingService
import com.example.memory.UserRuleManager
import com.example.messaging.AutoReplyManager
import com.example.security.SecurityManager
import com.example.util.PermissionHelper
import com.example.voice.VoiceConfig

private enum class SettingsHubRoute(val title: String) {
    HUB("Rafel Settings"),
    ASSISTANT("Assistant"),
    WORK_MESSAGES("Work & Messages"),
    MEMORY_DATA("Memory & Data"),
    SYSTEM_SECURITY("System & Security"),
    PERSONAL("Personal"),
    COMPOSIO_HUB("Connected Apps (Composio)"),
    CAPABILITY_CENTER("Capability Center"),
    PRIVACY("Privacy & Security"),
    EDGE_LIGHTING("Edge Lighting")
}

/**
 * Categorized 5-Hub Settings Screen preserving Rafel's Dark + Amber/Gold visual aesthetic.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RafelSettingsScreen(
    onNavigateBack: () -> Unit,
    onRelaunchSetup: () -> Unit
) {
    val context = LocalContext.current
    var currentRoute by remember { mutableStateOf(SettingsHubRoute.HUB) }

    BackHandler(enabled = currentRoute != SettingsHubRoute.HUB) {
        currentRoute = if (currentRoute == SettingsHubRoute.PRIVACY || currentRoute == SettingsHubRoute.EDGE_LIGHTING) {
            SettingsHubRoute.SYSTEM_SECURITY
        } else {
            SettingsHubRoute.HUB
        }
    }

    if (currentRoute == SettingsHubRoute.EDGE_LIGHTING) {
        EdgeLightingSettingsScreen(
            onNavigateBack = { currentRoute = SettingsHubRoute.SYSTEM_SECURITY }
        )
        return
    }

    val isServiceRunning by RafelForegroundService.isServiceRunningFlow.collectAsState()
    val isMicMuted by RafelForegroundService.isMicMutedFlow.collectAsState()
    val micPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            ContextCompat.startForegroundService(context, Intent(context, RafelForegroundService::class.java))
        } else {
            Toast.makeText(context, "Microphone permission is required!", Toast.LENGTH_SHORT).show()
        }
    }

    var isFloatingActive by remember { mutableStateOf(RafelFloatingService.isRunning(context) && PermissionHelper.isOverlayGranted(context)) }
    var isAccessibilityOn by remember { mutableStateOf(PermissionHelper.isAccessibilityEnabled(context)) }
    var isNotifAccessOn by remember { mutableStateOf(PermissionHelper.isNotificationAccessGranted(context)) }
    var isBatteryOptimized by remember { mutableStateOf(PermissionHelper.isBatteryOptimizationIgnored(context)) }
    var permissionsList by remember { mutableStateOf(PermissionHelper.getAllPermissions(context)) }
    var geminiKey by remember { mutableStateOf(com.example.ai.security.SecureApiKeyStore.getApiKey(context)) }
    var showApiKeyDialog by remember { mutableStateOf(false) }

    val ruleCount by remember { UserRuleManager.getInstance(context).observeAllRules() }
        .collectAsState(initial = emptyList())

    fun refreshAll() {
        isFloatingActive = RafelFloatingService.isRunning(context) && PermissionHelper.isOverlayGranted(context)
        isAccessibilityOn = PermissionHelper.isAccessibilityEnabled(context)
        isNotifAccessOn = PermissionHelper.isNotificationAccessGranted(context)
        isBatteryOptimized = PermissionHelper.isBatteryOptimizationIgnored(context)
        permissionsList = PermissionHelper.getAllPermissions(context)
        geminiKey = com.example.ai.security.SecureApiKeyStore.getApiKey(context)
        com.example.capability.SelfAwarenessEngine.getInstance(context).refresh()
    }

    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                refreshAll()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    Scaffold(
        containerColor = SettingsBg,
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = currentRoute.title,
                        color = Color.White,
                        fontWeight = FontWeight.Bold,
                        fontSize = 19.sp
                    )
                },
                navigationIcon = {
                    IconButton(
                        onClick = {
                            when (currentRoute) {
                                SettingsHubRoute.HUB -> onNavigateBack()
                                SettingsHubRoute.PRIVACY, SettingsHubRoute.EDGE_LIGHTING -> {
                                    currentRoute = SettingsHubRoute.SYSTEM_SECURITY
                                }
                                else -> currentRoute = SettingsHubRoute.HUB
                            }
                        },
                        modifier = Modifier.testTag("settings_back_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back",
                            tint = Color.White
                        )
                    }
                },
                actions = {
                    IconButton(onClick = { refreshAll() }) {
                        Icon(Icons.Default.Refresh, contentDescription = "Refresh", tint = SettingsAmber)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = SettingsBg)
            )
        }
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            when (currentRoute) {
                SettingsHubRoute.HUB -> {
                    val autoReplyMode = remember(currentRoute) { AutoReplyManager(context).getMode() }
                    val appLockOn = remember(currentRoute) { SecurityManager.isAppLockEnabled(context) }
                    val selectedVoice = remember(currentRoute) { VoiceConfig.getSelectedGeminiVoice(context) }
                    val userName = remember(currentRoute) { VoiceConfig.getUserName(context) }

                    LazyColumn(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 16.dp)
                            .testTag("settings_hub_list"),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        item {
                            Spacer(modifier = Modifier.height(4.dp))
                            SettingsCategoryHeader("RAFEL CONTROL HUB")
                        }

                        // 1. Assistant
                        item {
                            SettingsHubCategoryCard(
                                icon = Icons.Default.Psychology,
                                title = "Assistant",
                                subtitle = "Persona, Language, Voice Engine ($selectedVoice + Barge-in), Custom Rules",
                                badgeText = if (ruleCount.isNotEmpty()) "${ruleCount.size} RULES" else selectedVoice,
                                onClick = { currentRoute = SettingsHubRoute.ASSISTANT },
                                testTag = "settings_hub_assistant"
                            )
                        }

                        // 2. Work & Messages
                        item {
                            SettingsHubCategoryCard(
                                icon = Icons.Default.MarkChatUnread,
                                title = "Work & Messages",
                                subtitle = "WhatsApp Auto-Reply, Group Summary Reports, Driving Mode, Scheduled Tasks & UI Macros",
                                badgeText = autoReplyMode.id.uppercase(),
                                onClick = { currentRoute = SettingsHubRoute.WORK_MESSAGES },
                                testTag = "settings_hub_work_messages"
                            )
                        }

                        // 3. Memory & Data
                        item {
                            SettingsHubCategoryCard(
                                icon = Icons.Default.Storage,
                                title = "Memory & Data",
                                subtitle = "Saved Memories Manager, Privacy-Safe Activity History, Local JSON Backup & Restore",
                                badgeText = "JSON",
                                onClick = { currentRoute = SettingsHubRoute.MEMORY_DATA },
                                testTag = "settings_hub_memory_data"
                            )
                        }

                        // 4. System & Security
                        item {
                            SettingsHubCategoryCard(
                                icon = Icons.Default.Shield,
                                title = "System & Security",
                                subtitle = "Battery Saver, App Lock, Touch Guard, Emergency SOS, Permissions & OEM Recovery",
                                badgeText = if (appLockOn) "LOCKED" else "SAFE",
                                onClick = { currentRoute = SettingsHubRoute.SYSTEM_SECURITY },
                                testTag = "settings_hub_system_security"
                            )
                        }

                        // 5. Personal
                        item {
                            SettingsHubCategoryCard(
                                icon = Icons.Default.Person,
                                title = "Personal",
                                subtitle = "User Name, Preferred Music App & Vibe, API Key, Search, Maps & Mini Browser",
                                badgeText = userName.ifBlank { "PROFILE" },
                                onClick = { currentRoute = SettingsHubRoute.PERSONAL },
                                testTag = "settings_hub_personal"
                            )
                        }

                        // 6. Connected Apps (Composio)
                        item {
                            val composioState by remember { com.example.composio.ComposioManager.getInstance(context).state }.collectAsState()
                            val connectedCount = composioState.connectedApps.size
                            SettingsHubCategoryCard(
                                icon = Icons.Default.Hub,
                                title = "Connected Apps (Composio)",
                                subtitle = "Connect YouTube, WhatsApp, Instagram, Gmail & all installed mobile apps via Composio",
                                badgeText = if (connectedCount > 0) "$connectedCount LINKED" else "CONNECT",
                                onClick = { currentRoute = SettingsHubRoute.COMPOSIO_HUB },
                                testTag = "settings_hub_composio"
                            )
                        }

                        // 7. Capability Center (Live Self-Awareness)
                        item {
                            val awarenessReport by remember {
                                com.example.capability.SelfAwarenessEngine.getInstance(context).report
                            }.collectAsState()
                            SettingsHubCategoryCard(
                                icon = Icons.Default.AutoAwesome,
                                title = "Capability Center",
                                subtitle = "Live feature readiness, missing permissions, API keys, internet & unimplemented checks",
                                badgeText = "${awarenessReport.summary.availableCount}/${awarenessReport.summary.totalCapabilities} AVAILABLE",
                                onClick = {
                                    com.example.capability.SelfAwarenessEngine.getInstance(context).refresh()
                                    currentRoute = SettingsHubRoute.CAPABILITY_CENTER
                                },
                                testTag = "settings_hub_capability_center"
                            )
                        }

                        // Quick App Utilities
                        item {
                            Spacer(modifier = Modifier.height(6.dp))
                            SettingsCategoryHeader("APP & SETUP")
                            SettingsCard {
                                SettingsRowWithIcon(
                                    icon = Icons.Default.RestartAlt,
                                    title = "Relaunch Setup Wizard",
                                    subtitle = "Run through the 3-step Brain, Phone & Active setup flow",
                                    badgeText = "SETUP",
                                    isBadgePositive = false,
                                    onClick = onRelaunchSetup
                                )
                                HorizontalDivider(color = Color.White.copy(alpha = 0.08f), modifier = Modifier.padding(vertical = 8.dp))
                                SettingsRowWithIcon(
                                    icon = Icons.Default.Info,
                                    title = "About Rafel",
                                    subtitle = "Version 2.0 • Real-time Multimodal AI Voice Assistant",
                                    badgeText = "v2.0",
                                    isBadgePositive = true
                                )
                            }
                        }

                        item { Spacer(modifier = Modifier.height(24.dp)) }
                    }
                }

                SettingsHubRoute.ASSISTANT -> {
                    AssistantSettingsSection(
                        geminiKey = geminiKey,
                        isMicMuted = !isServiceRunning || isMicMuted,
                        onToggleMic = {
                            val service = RafelForegroundService.activeService
                            if (service != null) {
                                service.toggleMicMuted()
                            } else if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                                ContextCompat.startForegroundService(context, Intent(context, RafelForegroundService::class.java))
                            } else {
                                micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                            }
                        },
                        onOpenApiKeyDialog = { showApiKeyDialog = true }
                    )
                }

                SettingsHubRoute.WORK_MESSAGES -> {
                    WorkMessagesSettingsSection(
                        isNotifAccessOn = isNotifAccessOn,
                        onOpenNotifications = { PermissionHelper.openNotificationListenerSettings(context) }
                    )
                }

                SettingsHubRoute.MEMORY_DATA -> {
                    MemoryDataSettingsSection()
                }

                SettingsHubRoute.SYSTEM_SECURITY -> {
                    SystemSecuritySettingsSection(
                        permissionsList = permissionsList,
                        isFloatingActive = isFloatingActive,
                        isAccessibilityOn = isAccessibilityOn,
                        isBatteryOptimized = isBatteryOptimized,
                        onToggleFloating = { enable ->
                            if (enable) {
                                if (PermissionHelper.isOverlayGranted(context)) {
                                    RafelFloatingService.start(context)
                                    isFloatingActive = true
                                } else {
                                    PermissionHelper.openOverlaySettings(context)
                                }
                            } else {
                                RafelFloatingService.stop(context)
                                isFloatingActive = false
                            }
                        },
                        onOpenAccessibility = { PermissionHelper.openAccessibilitySettings(context) },
                        onOpenBattery = { PermissionHelper.openBatterySettings(context) },
                        onOpenDefaultAssistant = { PermissionHelper.openDefaultAssistantSettings(context) },
                        onOpenPrivacy = { currentRoute = SettingsHubRoute.PRIVACY },
                        onOpenEdgeLighting = { currentRoute = SettingsHubRoute.EDGE_LIGHTING }
                    )
                }

                SettingsHubRoute.PERSONAL -> {
                    PersonalSettingsSection(
                        geminiKey = geminiKey,
                        onOpenApiKeyDialog = { showApiKeyDialog = true },
                        onOpenComposioHub = { currentRoute = SettingsHubRoute.COMPOSIO_HUB }
                    )
                }

                SettingsHubRoute.COMPOSIO_HUB -> {
                    com.example.ui.composio.ComposioHubSection()
                }

                SettingsHubRoute.CAPABILITY_CENTER -> {
                    CapabilityCenterScreen(
                        onOpenSettingsTarget = { target ->
                            currentRoute = when (target) {
                                com.example.capability.CapabilitySettingsTarget.ASSISTANT_SETTINGS -> SettingsHubRoute.ASSISTANT
                                com.example.capability.CapabilitySettingsTarget.WORK_MESSAGES_SETTINGS -> SettingsHubRoute.WORK_MESSAGES
                                com.example.capability.CapabilitySettingsTarget.MEMORY_DATA_SETTINGS -> SettingsHubRoute.MEMORY_DATA
                                com.example.capability.CapabilitySettingsTarget.SYSTEM_SECURITY_SETTINGS -> SettingsHubRoute.SYSTEM_SECURITY
                                com.example.capability.CapabilitySettingsTarget.PERSONAL_SETTINGS -> SettingsHubRoute.PERSONAL
                                com.example.capability.CapabilitySettingsTarget.COMPOSIO_HUB -> SettingsHubRoute.COMPOSIO_HUB
                                com.example.capability.CapabilitySettingsTarget.PRIVACY_DASHBOARD -> SettingsHubRoute.PRIVACY
                                else -> SettingsHubRoute.HUB
                            }
                        },
                        onOpenApiKeyDialog = { showApiKeyDialog = true },
                        onNavigateHomeScreenShare = onNavigateBack
                    )
                }

                SettingsHubRoute.PRIVACY -> {
                    PrivacyDashboard(
                        permissionsList = permissionsList,
                        onOpenAppSettings = { PermissionHelper.openAppSettings(context) }
                    )
                }

                SettingsHubRoute.EDGE_LIGHTING -> Unit
            }
        }
    }

    if (showApiKeyDialog) {
        var tempGemini by remember { mutableStateOf(geminiKey) }
        AlertDialog(
            onDismissRequest = { showApiKeyDialog = false },
            containerColor = Color(0xFF130F1C),
            shape = RoundedCornerShape(20.dp),
            title = {
                Text("Gemini API Key", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 18.sp)
            },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(
                        text = "Your Gemini API Key is securely stored in Android Keystore and used exclusively for Gemini Live and Text models.",
                        color = Color.White.copy(alpha = 0.65f),
                        fontSize = 12.sp
                    )
                    OutlinedTextField(
                        value = tempGemini,
                        onValueChange = { tempGemini = it },
                        placeholder = { Text("AIza...", color = Color.White.copy(alpha = 0.3f)) },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = SettingsGold,
                            unfocusedBorderColor = Color.White.copy(alpha = 0.2f),
                            focusedTextColor = Color.White,
                            unfocusedTextColor = Color.White
                        ),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val trimmedKey = tempGemini.trim()
                        val saved = com.example.ai.security.SecureApiKeyStore.saveApiKey(context, trimmedKey)
                        if (!saved && trimmedKey.isNotBlank()) {
                            Toast.makeText(
                                context,
                                "Secure storage error: kripya Gemini API key dobara daalo.",
                                Toast.LENGTH_LONG
                            ).show()
                        } else {
                            geminiKey = trimmedKey
                            val aiManager = com.example.ai.router.AIModelManager.getInstance(context)
                            aiManager.healthMonitor.clearCooldowns()
                            aiManager.isApiKeyConfigured()
                            com.example.capability.SelfAwarenessEngine.getInstance(context).refresh()
                            RafelForegroundService.activeBackendManager?.updateActiveBackend()
                            if (trimmedKey.isNotBlank()) {
                                RafelForegroundService.activeService?.reconnectSession()
                            }
                            showApiKeyDialog = false
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = SettingsGold)
                ) {
                    Text("Save", color = Color.Black, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showApiKeyDialog = false }) {
                    Text("Cancel", color = Color.White.copy(alpha = 0.7f))
                }
            }
        )
    }
}
