package com.example.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ScreenShare
import androidx.compose.material.icons.automirrored.filled.StopScreenShare
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import com.example.voice.VoiceConfig
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.example.BuildConfig
import com.example.RafelForegroundService
import com.example.camera.CameraVisionManager
import com.example.phone.IncomingCallManager
import com.example.phone.PhoneControlManager
import com.example.ui.settings.RafelSettingsScreen
import com.example.ui.setup.SetupFlowScreen
import com.example.voice.RafelVoiceState
import kotlinx.coroutines.launch

// Cinematic AI Core Palette
private val ColorCanvasDark = Color(0xFF030206)
private val ColorGlassSurface = Color(0xFF0D0A14).copy(alpha = 0.78f)
private val ColorGoldBright = Color(0xFFFFF7C2)
private val CoreAmberGold = Color(0xFFFFD54F)
private val ColorOrangeVibrant = Color(0xFFFF9100)
private val ColorOrangeDeep = Color(0xFFFF6D00)
private val ColorCrimsonAccent = Color(0xFFFF1744)
private val ColorGlassBorder = Color(0xFFFFB300).copy(alpha = 0.28f)
private val ColorSubtleBorder = Color.White.copy(alpha = 0.12f)
private val ColorNeonGreen = Color(0xFF00E676)
private val ColorNeonPink = Color(0xFFFF9100)
private val ColorNeonPinkSoft = Color(0xFFFFD54F)
private val ColorNeonCyan = Color(0xFF00E5FF)

@Composable
fun RafelScreen() {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("RafelPrefs", Context.MODE_PRIVATE) }
    val isSetupCompleted = prefs.getBoolean("setup_completed", false)
    val navController = rememberNavController()
    val isSessionUnlocked by com.example.security.SecurityManager.isSessionUnlockedFlow.collectAsState()
    val appLockEnabled = remember(isSessionUnlocked) {
        com.example.security.SecurityManager.isAppLockEnabled(context)
    }

    val permissionCoordinator = remember { com.example.tools.ToolPermissionCoordinator.getInstance(context) }
    val permissionPrompt by permissionCoordinator.permissionPromptFlow.collectAsState()
    val coordinatorScope = rememberCoroutineScope()
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current

    fun resolveActiveToolEngine(): com.example.tools.ToolExecutionEngine {
        return RafelForegroundService.activeToolEngine ?: com.example.tools.ToolExecutionEngine(context)
    }

    val toolRuntimePermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { resultMap ->
        coordinatorScope.launch {
            val outcome = permissionCoordinator.onRuntimePermissionsResult(resultMap, resolveActiveToolEngine())
            if (outcome != null) {
                com.example.conversation.RafelConversationManager.getInstance(context)
                    .handleResumedToolOutcome(outcome)
            }
        }
    }

    val toolSettingsPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        coordinatorScope.launch {
            val outcome = permissionCoordinator.onHostResumed(resolveActiveToolEngine())
            if (outcome != null) {
                com.example.conversation.RafelConversationManager.getInstance(context)
                    .handleResumedToolOutcome(outcome)
            }
        }
    }

    LaunchedEffect(permissionPrompt) {
        val req = permissionPrompt?.request ?: return@LaunchedEffect
        val spec = req.spec
        when (spec.kind) {
            com.example.tools.PermissionRequirementKind.RUNTIME -> {
                if (spec.runtimePermissions.isNotEmpty()) {
                    permissionCoordinator.markPromptConsumedByLauncher(settingsLaunched = false)
                    toolRuntimePermissionLauncher.launch(spec.runtimePermissions.toTypedArray())
                }
            }
            com.example.tools.PermissionRequirementKind.SPECIAL_SETTINGS -> {
                val intent = permissionCoordinator.buildSettingsIntent(spec)
                if (intent != null) {
                    permissionCoordinator.markPromptConsumedByLauncher(settingsLaunched = true)
                    runCatching {
                        toolSettingsPermissionLauncher.launch(intent)
                    }.onFailure {
                        android.widget.Toast.makeText(
                            context,
                            "Settings screen kholne mein samasya aayi: ${spec.displayNameHindi}",
                            android.widget.Toast.LENGTH_SHORT
                        ).show()
                    }
                } else {
                    permissionCoordinator.markPromptConsumedByLauncher(settingsLaunched = false)
                }
            }
            com.example.tools.PermissionRequirementKind.MANUAL_IN_APP -> {
                permissionCoordinator.markPromptConsumedByLauncher(settingsLaunched = false)
            }
        }
    }

    androidx.compose.runtime.DisposableEffect(lifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                coordinatorScope.launch {
                    val outcome = permissionCoordinator.onHostResumed(resolveActiveToolEngine())
                    if (outcome != null) {
                        com.example.conversation.RafelConversationManager.getInstance(context)
                            .handleResumedToolOutcome(outcome)
                    }
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(Unit) {
        com.example.security.SecurityManager.refreshTouchGuardState(context)
    }

    Box(modifier = Modifier.fillMaxSize()) {
        NavHost(
            navController = navController,
            startDestination = if (isSetupCompleted) "home" else "setup"
        ) {
            composable("setup") {
                SetupFlowScreen(
                    onFinish = {
                        navController.navigate("home") {
                            popUpTo("setup") { inclusive = true }
                        }
                    }
                )
            }
            composable("home") {
                HomeScreen(
                    onNavigateToChat = { navController.navigate("chat") },
                    onNavigateToSettings = { navController.navigate("settings") },
                    onNavigateToWhiteboard = { navController.navigate("whiteboard") }
                )
            }
            composable("settings") {
                RafelSettingsScreen(
                    onNavigateBack = { navController.popBackStack() },
                    onRelaunchSetup = { navController.navigate("setup") }
                )
            }
            composable("chat") {
                ChatScreen(
                    onNavigateBack = { navController.popBackStack() },
                    onNavigateToWhiteboard = { navController.navigate("whiteboard") }
                )
            }
            composable("whiteboard") {
                com.example.ui.whiteboard.WhiteboardScreen(
                    onNavigateBack = { navController.popBackStack() }
                )
            }
        }

        if (appLockEnabled && !isSessionUnlocked) {
            com.example.ui.security.AppLockScreen(
                onUnlocked = { com.example.security.SecurityManager.unlockSession() }
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    onNavigateToChat: () -> Unit,
    onNavigateToSettings: () -> Unit,
    onNavigateToWhiteboard: () -> Unit = {}
) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("RafelPrefs", Context.MODE_PRIVATE) }
    var apiKey by remember {
        mutableStateOf(com.example.ai.security.SecureApiKeyStore.getApiKey(context))
    }
    var showSettingsDialog by remember { mutableStateOf(false) }
    var showMusicVibesSheet by remember { mutableStateOf(false) }

    // Screen Sharing State & Official MediaProjection Consent Launcher
    val screenManager = remember { com.example.screen.ScreenCaptureManager.getInstance(context) }
    val isScreenSharing by screenManager.isSharingFlow.collectAsState()
    val screenShareError by screenManager.lastErrorFlow.collectAsState()
    val requiresKeyReentry by com.example.ai.security.SecureApiKeyStore.requiresKeyReentry.collectAsState()
    val reentryMessage by com.example.ai.security.SecureApiKeyStore.reentryMessage.collectAsState()
    var showScreenPrivacyDialog by remember { mutableStateOf(false) }
    var showMessagingDialog by remember { mutableStateOf(false) }
    var showPermissionExplanationDialog by remember { mutableStateOf(false) }
    var pendingScreenShareStart by remember { mutableStateOf(false) }

    LaunchedEffect(isScreenSharing, screenShareError, pendingScreenShareStart) {
        if (!pendingScreenShareStart) return@LaunchedEffect
        if (isScreenSharing) {
            pendingScreenShareStart = false
            android.widget.Toast.makeText(context, "Screen sharing started with Rafel", android.widget.Toast.LENGTH_SHORT).show()
        } else if (!screenShareError.isNullOrBlank()) {
            pendingScreenShareStart = false
            android.widget.Toast.makeText(context, screenShareError, android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    val screenCaptureLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == android.app.Activity.RESULT_OK && result.data != null) {
            pendingScreenShareStart = true
            com.example.screen.ScreenProjectionForegroundService.startWithConsent(
                context = context,
                resultCode = result.resultCode,
                consentData = result.data!!
            )
        } else {
            pendingScreenShareStart = false
            android.widget.Toast.makeText(context, "Screen share permission was cancelled/denied", android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    // Collect real-time state from ForegroundService & Advanced Managers
    val voiceStateFromService by RafelForegroundService.currentStateFlow.collectAsState()
    val isMicMuted by RafelForegroundService.isMicMutedFlow.collectAsState()
    val visualizerAmplitude by RafelForegroundService.visualizerAmplitudeFlow.collectAsState()
    val serviceStarted by RafelForegroundService.isServiceRunningFlow.collectAsState()
    val lastWebSocketError by com.example.voice.RafelLiveDiagnostics.lastWebSocketError.collectAsState()
    val lastToolStatus by com.example.voice.RafelLiveDiagnostics.lastToolStatus.collectAsState()
    val cameraVisionManager = remember { CameraVisionManager.getInstance(context) }
    val isCameraVisionActive by cameraVisionManager.isVisionActiveFlow.collectAsState()
    val lastScannedQr by cameraVisionManager.lastScannedQrFlow.collectAsState()
    val isQrScanning by cameraVisionManager.isQrScanningFlow.collectAsState()
    val incomingCallManager = remember { IncomingCallManager.getInstance(context) }
    val incomingCallState by incomingCallManager.incomingCallState.collectAsState()
    val aiModelManager = remember { com.example.ai.router.AIModelManager.getInstance(context) }
    val isNetworkOnline by aiModelManager.healthMonitor.isOnline.collectAsState()
    val isTouchGuardActive by com.example.security.SecurityManager.isTouchGuardActiveFlow.collectAsState()
    val reminders by remember { com.example.memory.MemoryManager.getInstance(context).observeReminders() }
        .collectAsState(initial = emptyList())
    val scheduledTasks by remember {
        com.example.memory.RafelMemoryDatabase.getInstance(context).memoryDao().observeScheduledTasks()
    }.collectAsState(initial = emptyList())

    var isDrivingModeEnabled by remember { mutableStateOf(VoiceConfig.isDrivingModeEnabled(context)) }
    var userName by remember { mutableStateOf(VoiceConfig.getUserName(context)) }
    var batteryPct by remember {
        mutableStateOf(
            runCatching {
                val bm = context.getSystemService(Context.BATTERY_SERVICE) as? android.os.BatteryManager
                bm?.getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY)?.takeIf { it in 1..100 }
            }.getOrNull() ?: 100
        )
    }
    var isOverlayGranted by remember { mutableStateOf(com.example.util.PermissionHelper.isOverlayGranted(context)) }
    val pendingAction by PhoneControlManager.pendingActionFlow.collectAsState()
    val coroutineScope = rememberCoroutineScope()
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current

    val cameraPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            val res = cameraVisionManager.startCameraVision(lifecycleOwner = lifecycleOwner)
            RafelForegroundService.activeService?.updateForegroundServiceTypes()
            android.widget.Toast.makeText(context, res, android.widget.Toast.LENGTH_SHORT).show()
        } else {
            android.widget.Toast.makeText(context, "Camera permission is required for Live Camera Vision!", android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { permissions ->
        if (permissions[android.Manifest.permission.RECORD_AUDIO] == true) {
            val intent = Intent(context, RafelForegroundService::class.java)
            ContextCompat.startForegroundService(context, intent)
        } else {
            android.widget.Toast.makeText(context, "Microphone permission is required!", android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    androidx.compose.runtime.DisposableEffect(lifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                isOverlayGranted = com.example.util.PermissionHelper.isOverlayGranted(context)
                apiKey = com.example.ai.security.SecureApiKeyStore.getApiKey(context)
                isDrivingModeEnabled = VoiceConfig.isDrivingModeEnabled(context)
                userName = VoiceConfig.getUserName(context)
                val bm = context.getSystemService(Context.BATTERY_SERVICE) as? android.os.BatteryManager
                bm?.getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY)
                    ?.takeIf { it in 1..100 }
                    ?.let { batteryPct = it }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    LaunchedEffect(voiceStateFromService) {
        com.example.avatar.RafelAvatarController.shared.onVoiceStateChanged(voiceStateFromService)
    }

    // Determine normalized status label
    val statusText = when {
        !serviceStarted -> "READY"
        voiceStateFromService == RafelVoiceState.AI_SPEAKING -> "SPEAKING"
        isMicMuted || voiceStateFromService == RafelVoiceState.MIC_OFF -> "MIC OFF"
        voiceStateFromService == RafelVoiceState.WAITING_FOR_AI -> "THINKING"
        voiceStateFromService == RafelVoiceState.LISTENING || voiceStateFromService == RafelVoiceState.USER_SPEAKING -> "LISTENING"
        voiceStateFromService == RafelVoiceState.INTERRUPTED -> "READY"
        voiceStateFromService == RafelVoiceState.ERROR -> "ERROR"
        else -> "READY"
    }

    val hintText = when {
        !serviceStarted -> "Tap to start Rafel"
        isMicMuted || statusText == "MIC OFF" -> "Microphone is off • Tap mic to listen"
        statusText == "LISTENING" -> "Listening to your voice..."
        statusText == "THINKING" -> "Processing response..."
        statusText == "SPEAKING" -> "Rafel is speaking..."
        statusText == "ERROR" -> "Tap Reconnect to resume"
        else -> "Rafel is ready"
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(start = 4.dp)
                    ) {
                        Text(
                            text = "RAFel",
                            color = Color.White,
                            fontWeight = FontWeight.Bold,
                            fontSize = 22.sp,
                            letterSpacing = 2.sp
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        // Small online/status indicator beside it
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .background(
                                    color = if (serviceStarted) ColorNeonGreen else ColorNeonPink.copy(alpha = 0.6f),
                                    shape = CircleShape
                                )
                                .border(
                                    1.dp,
                                    if (serviceStarted) ColorNeonGreen.copy(alpha = 0.4f) else ColorNeonPink.copy(alpha = 0.3f),
                                    CircleShape
                                )
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        // Online / Offline Compact Status Pill
                        val isOnline = serviceStarted && voiceStateFromService != RafelVoiceState.ERROR
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .clip(RoundedCornerShape(12.dp))
                                .background(
                                    if (isOnline) ColorNeonGreen.copy(alpha = 0.15f) else Color(0xFFFF5252).copy(alpha = 0.15f)
                                )
                                .border(
                                    1.dp,
                                    if (isOnline) ColorNeonGreen.copy(alpha = 0.4f) else Color(0xFFFF5252).copy(alpha = 0.4f),
                                    RoundedCornerShape(12.dp)
                                )
                                .padding(horizontal = 8.dp, vertical = 2.dp)
                        ) {
                            Text(
                                text = if (isOnline) "ONLINE" else "OFFLINE",
                                color = if (isOnline) ColorNeonGreen else Color(0xFFFF8A80),
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1
                            )
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = ColorCanvasDark
                ),
                actions = {
                    // Chat quick access button (40.dp circle)
                    IconButton(
                        onClick = onNavigateToChat,
                        modifier = Modifier
                            .testTag("top_chat_button")
                            .size(40.dp)
                            .background(Color.White.copy(alpha = 0.06f), CircleShape)
                            .border(1.dp, ColorSubtleBorder, CircleShape)
                    ) {
                        Icon(
                            imageVector = Icons.Default.ChatBubbleOutline,
                            contentDescription = "Conversation Logs",
                            tint = Color.White.copy(alpha = 0.9f),
                            modifier = Modifier.size(19.dp)
                        )
                    }

                    Spacer(modifier = Modifier.width(8.dp))

                    // Settings button (40.dp circle)
                    IconButton(
                        onClick = onNavigateToSettings,
                        modifier = Modifier
                            .testTag("top_settings_button")
                            .padding(end = 10.dp)
                            .size(40.dp)
                            .background(Color.White.copy(alpha = 0.06f), CircleShape)
                            .border(1.dp, ColorSubtleBorder, CircleShape)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Settings,
                            contentDescription = "Settings",
                            tint = Color.White.copy(alpha = 0.9f),
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            )
        },
        containerColor = ColorCanvasDark
    ) { paddingValues ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(ColorCanvasDark)
                .padding(paddingValues),
            contentAlignment = Alignment.Center
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 16.dp, vertical = 6.dp)
            ) {
                // Floating Overlay Permission Banner (Requirement 9)
                AnimatedVisibility(
                    visible = !isOverlayGranted,
                    enter = fadeIn(),
                    exit = fadeOut()
                ) {
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 6.dp),
                        colors = CardDefaults.cardColors(
                            containerColor = Color(0xFF0F0B1E).copy(alpha = 0.95f)
                        ),
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(1.dp, Color(0xFF00E5FF).copy(alpha = 0.5f))
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(34.dp)
                                    .clip(CircleShape)
                                    .background(Color(0xFF00E5FF).copy(alpha = 0.16f)),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Warning,
                                    contentDescription = null,
                                    tint = Color(0xFF00E5FF),
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                            Spacer(modifier = Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Floating Assistant",
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 13.sp,
                                    color = Color.White
                                )
                                Text(
                                    text = "Floating Rafel needs permission to appear over other apps.",
                                    fontSize = 11.sp,
                                    color = Color.White.copy(alpha = 0.72f),
                                    lineHeight = 15.sp
                                )
                            }
                            Spacer(modifier = Modifier.width(8.dp))
                            Button(
                                onClick = {
                                    com.example.util.PermissionHelper.openOverlaySettings(context)
                                },
                                shape = RoundedCornerShape(8.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF00E5FF)),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                            ) {
                                Text(
                                    text = "Allow Floating Rafel",
                                    color = Color.Black,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }
                }

                // Secure Keystore Re-entry Warning Banner
                AnimatedVisibility(
                    visible = requiresKeyReentry,
                    enter = fadeIn(),
                    exit = fadeOut()
                ) {
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 6.dp),
                        colors = CardDefaults.cardColors(
                            containerColor = Color(0xFF2B1215).copy(alpha = 0.95f)
                        ),
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(1.dp, ColorCrimsonAccent.copy(alpha = 0.65f))
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Default.VpnKey,
                                contentDescription = null,
                                tint = Color(0xFFFF8A80),
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                            Text(
                                text = reentryMessage ?: "Secure storage reset ho gaya — kripya Gemini API key dobara daalo.",
                                fontSize = 11.5.sp,
                                color = Color.White,
                                modifier = Modifier.weight(1f),
                                lineHeight = 15.sp
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Button(
                                onClick = { showSettingsDialog = true },
                                shape = RoundedCornerShape(8.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = CoreAmberGold),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                            ) {
                                Text("Key Daalo", color = Color.Black, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }

                // Symmetrical Top Greeting + Compact Context Strip (Time/Greeting + User, Battery/Network, Pending Count)
                val greetingPrefix = remember {
                    val hour = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)
                    when {
                        hour < 12 -> "Good Morning"
                        hour < 17 -> "Good Afternoon"
                        else -> "Good Evening"
                    }
                }
                val pendingCount = remember(reminders, scheduledTasks) {
                    reminders.count { !it.isCompleted } + scheduledTasks.count { it.isEnabled }
                }
                Surface(
                    color = ColorGlassSurface,
                    shape = RoundedCornerShape(16.dp),
                    border = BorderStroke(1.dp, ColorGlassBorder),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 4.dp)
                        .testTag("home_greeting_strip")
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 9.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = if (userName.isNotBlank()) "$greetingPrefix, $userName" else "$greetingPrefix!",
                                color = Color.White,
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = if (isCameraVisionActive) {
                                    "Live Camera Vision Active"
                                } else if (isDrivingModeEnabled) {
                                    "Hands-Free Driving Mode"
                                } else {
                                    "Battery $batteryPct% • ${if (isNetworkOnline) "Wi-Fi/Data Online" else "Offline Mode"}"
                                },
                                color = CoreAmberGold.copy(alpha = 0.82f),
                                fontSize = 11.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Surface(
                            onClick = {
                                coroutineScope.launch {
                                    val conv = com.example.conversation.RafelConversationManager.getInstance(context)
                                    val engine = RafelForegroundService.activeToolEngine
                                        ?: com.example.tools.ToolExecutionEngine(context)
                                    conv.processUserTextMessage("Aaj ka daily briefing batao", apiKey, engine)
                                    onNavigateToChat()
                                }
                            },
                            color = CoreAmberGold.copy(alpha = 0.14f),
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(1.dp, CoreAmberGold.copy(alpha = 0.4f))
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Default.NotificationsNone,
                                    contentDescription = "Today's Pending Count",
                                    tint = CoreAmberGold,
                                    modifier = Modifier.size(13.dp)
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(
                                    text = if (pendingCount > 0) "$pendingCount Pending" else "Briefing",
                                    color = CoreAmberGold,
                                    fontSize = 10.5.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }
                }

                // Live Camera Vision compact preview card when active (with Camera Flip + QR Scan controls)
                AnimatedVisibility(
                    visible = isCameraVisionActive,
                    enter = fadeIn(),
                    exit = fadeOut()
                ) {
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(150.dp)
                            .padding(vertical = 4.dp)
                            .testTag("camera_vision_preview_card"),
                        shape = RoundedCornerShape(16.dp),
                        border = BorderStroke(1.2.dp, CoreAmberGold.copy(alpha = 0.65f)),
                        colors = CardDefaults.cardColors(containerColor = Color(0xFF0E0A16))
                    ) {
                        Box(modifier = Modifier.fillMaxSize()) {
                            AndroidView(
                                factory = { ctx ->
                                    androidx.camera.view.PreviewView(ctx).also { previewView ->
                                        cameraVisionManager.attachPreviewView(lifecycleOwner, previewView)
                                    }
                                },
                                modifier = Modifier.fillMaxSize()
                            )
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(8.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Surface(
                                    color = Color.Black.copy(alpha = 0.65f),
                                    shape = RoundedCornerShape(10.dp)
                                ) {
                                    Text(
                                        text = if (isQrScanning) "● QR SCANNING" else "● VISION 1 FPS",
                                        color = CoreAmberGold,
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                    )
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    IconButton(
                                        onClick = {
                                            val res = cameraVisionManager.scanQrBarcode(lifecycleOwner = lifecycleOwner)
                                            android.widget.Toast.makeText(context, res, android.widget.Toast.LENGTH_SHORT).show()
                                        },
                                        modifier = Modifier
                                            .testTag("camera_qr_scan_button")
                                            .size(36.dp)
                                            .background(Color.Black.copy(alpha = 0.65f), CircleShape)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.QrCodeScanner,
                                            contentDescription = "Scan QR or Barcode",
                                            tint = CoreAmberGold,
                                            modifier = Modifier.size(17.dp)
                                        )
                                    }
                                    IconButton(
                                        onClick = {
                                            val res = cameraVisionManager.flipCamera(lifecycleOwner = lifecycleOwner)
                                            android.widget.Toast.makeText(context, res.removePrefix("SUCCESS: "), android.widget.Toast.LENGTH_SHORT).show()
                                        },
                                        modifier = Modifier
                                            .testTag("camera_flip_button")
                                            .size(36.dp)
                                            .background(Color.Black.copy(alpha = 0.65f), CircleShape)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Cameraswitch,
                                            contentDescription = "Flip Camera",
                                            tint = Color.White,
                                            modifier = Modifier.size(17.dp)
                                        )
                                    }
                                    IconButton(
                                        onClick = {
                                            cameraVisionManager.stopCameraVision()
                                            RafelForegroundService.activeService?.updateForegroundServiceTypes()
                                        },
                                        modifier = Modifier
                                            .size(36.dp)
                                            .background(Color.Black.copy(alpha = 0.65f), CircleShape)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Close,
                                            contentDescription = "Close Camera Vision",
                                            tint = Color.White,
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // Incoming Call Quick Banner
                AnimatedVisibility(
                    visible = incomingCallState.isRinging,
                    enter = fadeIn(),
                    exit = fadeOut()
                ) {
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp)
                            .testTag("incoming_call_banner"),
                        shape = RoundedCornerShape(14.dp),
                        colors = CardDefaults.cardColors(containerColor = Color(0xFF1A1226)),
                        border = BorderStroke(1.2.dp, ColorNeonGreen.copy(alpha = 0.7f))
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Default.PhoneInTalk,
                                contentDescription = null,
                                tint = ColorNeonGreen,
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "${incomingCallState.displayCaller} ka call aa raha hai",
                                    color = Color.White,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 12.5.sp
                                )
                                Text(
                                    text = "Say 'Decline', 'Silence', or 'Reply busy hoon'",
                                    color = Color.White.copy(alpha = 0.65f),
                                    fontSize = 10.5.sp
                                )
                            }
                            TextButton(onClick = { incomingCallManager.silenceRinger() }) {
                                Text("Silence", color = CoreAmberGold, fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
                            }
                            TextButton(onClick = { incomingCallManager.declineOrSilenceRingingCall() }) {
                                Text("Decline", color = Color(0xFFFF8A80), fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }

                // CENTER: Large animated Rafel Energy Core (Cinematic AI Core presence)
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    contentAlignment = Alignment.Center
                ) {
                    RafelEnergyCore(
                        voiceState = voiceStateFromService,
                        visualizerAmplitude = visualizerAmplitude,
                        isMicMuted = isMicMuted,
                        serviceStarted = serviceStarted,
                        modifier = Modifier.fillMaxSize()
                    )
                }

                // Symmetrical 2x2 Quick Action Grid (Camera Vision, Screen Share, Driving Mode, Daily Briefing)
                Column(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp)
                ) {
                    // Row 1: Camera Vision + Screen Share
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Surface(
                            onClick = {
                                if (isCameraVisionActive) {
                                    cameraVisionManager.stopCameraVision()
                                    RafelForegroundService.activeService?.updateForegroundServiceTypes()
                                    android.widget.Toast.makeText(context, "Camera Vision stopped", android.widget.Toast.LENGTH_SHORT).show()
                                } else if (cameraVisionManager.hasCameraPermission()) {
                                    val res = cameraVisionManager.startCameraVision(lifecycleOwner = lifecycleOwner)
                                    RafelForegroundService.activeService?.updateForegroundServiceTypes()
                                    android.widget.Toast.makeText(context, res, android.widget.Toast.LENGTH_SHORT).show()
                                } else {
                                    cameraPermissionLauncher.launch(android.Manifest.permission.CAMERA)
                                }
                            },
                            shape = RoundedCornerShape(14.dp),
                            color = if (isCameraVisionActive) CoreAmberGold.copy(alpha = 0.22f) else ColorGlassSurface,
                            border = BorderStroke(
                                1.dp,
                                if (isCameraVisionActive) CoreAmberGold else ColorSubtleBorder
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .height(42.dp)
                                .testTag("camera_vision_button")
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(horizontal = 10.dp)
                            ) {
                                Icon(
                                    imageVector = if (isCameraVisionActive) Icons.Default.Videocam else Icons.Default.VideocamOff,
                                    contentDescription = if (isCameraVisionActive) "Stop Camera Vision" else "Start Live Camera Vision",
                                    tint = if (isCameraVisionActive) CoreAmberGold else CoreAmberGold.copy(alpha = 0.85f),
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = if (isCameraVisionActive) "Vision ON" else "Camera Vision",
                                    color = Color.White,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }

                        Surface(
                            onClick = {
                                if (isScreenSharing) {
                                    pendingScreenShareStart = false
                                    screenManager.stopProjection()
                                    android.widget.Toast.makeText(context, "Screen sharing stopped", android.widget.Toast.LENGTH_SHORT).show()
                                } else {
                                    showScreenPrivacyDialog = true
                                }
                            },
                            shape = RoundedCornerShape(14.dp),
                            color = if (isScreenSharing) ColorNeonCyan.copy(alpha = 0.20f) else ColorGlassSurface,
                            border = BorderStroke(
                                1.dp,
                                if (isScreenSharing) ColorNeonCyan else ColorSubtleBorder
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .height(42.dp)
                                .testTag("screen_share_button")
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(horizontal = 10.dp)
                            ) {
                                Icon(
                                    imageVector = if (isScreenSharing) Icons.AutoMirrored.Filled.StopScreenShare else Icons.AutoMirrored.Filled.ScreenShare,
                                    contentDescription = if (isScreenSharing) "Stop Screen Sharing" else "Share Screen with Rafel",
                                    tint = if (isScreenSharing) ColorNeonCyan else ColorNeonCyan.copy(alpha = 0.85f),
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = if (isScreenSharing) "Sharing ON" else "Screen Share",
                                    color = Color.White,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }

                    // Row 2: Driving Mode + Daily Briefing
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Surface(
                            onClick = {
                                val next = !isDrivingModeEnabled
                                isDrivingModeEnabled = next
                                VoiceConfig.setDrivingModeEnabled(context, next)
                                RafelForegroundService.activeService?.updateForegroundServiceTypes()
                                android.widget.Toast.makeText(
                                    context,
                                    if (next) "Driving Mode ON" else "Driving Mode OFF",
                                    android.widget.Toast.LENGTH_SHORT
                                ).show()
                            },
                            shape = RoundedCornerShape(14.dp),
                            color = if (isDrivingModeEnabled) ColorOrangeVibrant.copy(alpha = 0.24f) else ColorGlassSurface,
                            border = BorderStroke(
                                1.dp,
                                if (isDrivingModeEnabled) ColorOrangeVibrant else ColorSubtleBorder
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .height(42.dp)
                                .testTag("driving_mode_chip")
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(horizontal = 10.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.DirectionsCar,
                                    contentDescription = "Driving Mode",
                                    tint = if (isDrivingModeEnabled) CoreAmberGold else Color.White.copy(alpha = 0.85f),
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = if (isDrivingModeEnabled) "Driving ON" else "Driving Mode",
                                    color = Color.White,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }

                        Surface(
                            onClick = {
                                coroutineScope.launch {
                                    val conv = com.example.conversation.RafelConversationManager.getInstance(context)
                                    val engine = RafelForegroundService.activeToolEngine
                                        ?: com.example.tools.ToolExecutionEngine(context)
                                    conv.processUserTextMessage("Aaj ka daily briefing batao", apiKey, engine)
                                    onNavigateToChat()
                                }
                            },
                            shape = RoundedCornerShape(14.dp),
                            color = ColorGlassSurface,
                            border = BorderStroke(1.dp, ColorSubtleBorder),
                            modifier = Modifier
                                .weight(1f)
                                .height(42.dp)
                                .testTag("daily_briefing_chip")
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(horizontal = 10.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Today,
                                    contentDescription = "Daily Briefing",
                                    tint = ColorNeonCyan,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = "Daily Briefing",
                                    color = Color.White,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }

                    // Row 3: Music Vibes + Study Whiteboard
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Surface(
                            onClick = { showMusicVibesSheet = true },
                            shape = RoundedCornerShape(14.dp),
                            color = ColorGlassSurface,
                            border = BorderStroke(1.dp, ColorSubtleBorder),
                            modifier = Modifier
                                .weight(1f)
                                .height(42.dp)
                                .testTag("music_vibes_button")
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(horizontal = 10.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.MusicNote,
                                    contentDescription = "Music Vibes",
                                    tint = CoreAmberGold,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = "Music Vibes",
                                    color = Color.White,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }

                        Surface(
                            onClick = onNavigateToWhiteboard,
                            shape = RoundedCornerShape(14.dp),
                            color = ColorGlassSurface,
                            border = BorderStroke(1.dp, ColorSubtleBorder),
                            modifier = Modifier
                                .weight(1f)
                                .height(42.dp)
                                .testTag("whiteboard_button")
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(horizontal = 10.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Draw,
                                    contentDescription = "Study Whiteboard",
                                    tint = ColorNeonCyan,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = "Whiteboard",
                                    color = Color.White,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }

                    // Full-width Offline Voice pill when offline/disconnected
                    if (!isNetworkOnline || (serviceStarted && !RafelForegroundService.isLiveConnected())) {
                        Surface(
                            onClick = {
                                val active = RafelForegroundService.activeService
                                if (active != null) {
                                    active.triggerOfflineVoiceCommand()
                                } else {
                                    android.widget.Toast.makeText(
                                        context,
                                        "Start Rafel first to use Offline Voice Mode.",
                                        android.widget.Toast.LENGTH_SHORT
                                    ).show()
                                }
                            },
                            shape = RoundedCornerShape(14.dp),
                            color = Color(0xFF1A1628),
                            border = BorderStroke(1.dp, CoreAmberGold.copy(alpha = 0.6f)),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(42.dp)
                                .testTag("offline_voice_chip")
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(horizontal = 12.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.WifiOff,
                                    contentDescription = "Offline Voice Command",
                                    tint = CoreAmberGold,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = "Offline Voice",
                                    color = CoreAmberGold,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(6.dp))

                // Pending Action Confirmation Banner
                AnimatedVisibility(
                    visible = pendingAction != null,
                    enter = fadeIn(),
                    exit = fadeOut()
                ) {
                    pendingAction?.let { action ->
                        Card(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 8.dp, vertical = 6.dp),
                            shape = RoundedCornerShape(16.dp),
                            colors = CardDefaults.cardColors(containerColor = Color(0xFF1E1528)),
                            border = BorderStroke(1.5.dp, ColorOrangeVibrant)
                        ) {
                            Column(modifier = Modifier.padding(14.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(
                                        imageVector = Icons.Default.Warning,
                                        contentDescription = null,
                                        tint = ColorOrangeVibrant,
                                        modifier = Modifier.size(20.dp)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = "Confirmation Required",
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = Color.White
                                    )
                                }
                                Spacer(modifier = Modifier.height(6.dp))
                                Text(
                                    text = action.title,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = ColorGoldBright
                                )
                                Text(
                                    text = action.description,
                                    fontSize = 12.sp,
                                    color = Color.White.copy(alpha = 0.75f)
                                )
                                Spacer(modifier = Modifier.height(10.dp))
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    OutlinedButton(
                                        onClick = {
                                            coroutineScope.launch {
                                                PhoneControlManager.clearPendingAction()
                                                com.example.conversation.RafelConversationManager
                                                    .getInstance(context)
                                                    .addRafelTextMessage("Action cancel kar diya gaya hai.")
                                            }
                                        },
                                        modifier = Modifier.weight(1f),
                                        colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White.copy(alpha = 0.8f)),
                                        shape = RoundedCornerShape(8.dp)
                                    ) {
                                        Text("Cancel", fontSize = 12.sp)
                                    }
                                    Button(
                                        onClick = {
                                            coroutineScope.launch {
                                                val result = PhoneControlManager.confirmPendingAction()
                                                val parsed = com.example.tools.ActionResult.fromRawOutput("confirmPendingAction", result)
                                                com.example.conversation.RafelConversationManager
                                                    .getInstance(context)
                                                    .addRafelTextMessage(parsed.toUserFacingMessage())
                                            }
                                        },
                                        modifier = Modifier.weight(1f).testTag("pending_action_confirm_button"),
                                        colors = ButtonDefaults.buttonColors(containerColor = ColorOrangeVibrant, contentColor = Color.White),
                                        shape = RoundedCornerShape(8.dp)
                                    ) {
                                        Text("Confirm", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                    }
                                }
                                val trustTarget = when (action.type) {
                                    com.example.phone.PendingAction.ActionType.CALL -> com.example.tools.TrustableToolAction.PHONE_CALL
                                    com.example.phone.PendingAction.ActionType.SMS -> com.example.tools.TrustableToolAction.SEND_SMS
                                    com.example.phone.PendingAction.ActionType.WHATSAPP -> com.example.tools.TrustableToolAction.WHATSAPP_MESSAGE
                                    else -> null
                                }
                                if (trustTarget != null) {
                                    Spacer(modifier = Modifier.height(6.dp))
                                    TextButton(
                                        onClick = {
                                            coroutineScope.launch {
                                                com.example.tools.ToolTrustPreferences.setAutoAllowed(context, trustTarget, true)
                                                val result = PhoneControlManager.confirmPendingAction()
                                                val parsed = com.example.tools.ActionResult.fromRawOutput("confirmPendingAction", result)
                                                com.example.conversation.RafelConversationManager
                                                    .getInstance(context)
                                                    .addRafelTextMessage(parsed.toUserFacingMessage())
                                            }
                                        },
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .testTag("pending_action_always_allow_button"),
                                        contentPadding = PaddingValues(vertical = 4.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.VerifiedUser,
                                            contentDescription = null,
                                            tint = CoreAmberGold,
                                            modifier = Modifier.size(15.dp)
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text(
                                            text = "Always Allow ${trustTarget.shortLabel} & Confirm",
                                            fontSize = 11.5.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = CoreAmberGold
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // VOICE AREA at the bottom
                VoiceControlSection(
                    serviceStarted = serviceStarted,
                    statusText = statusText,
                    hintText = hintText,
                    voiceState = voiceStateFromService,
                    isMicMuted = isMicMuted,
                    visualizerAmplitude = visualizerAmplitude,
                    lastWebSocketError = lastWebSocketError,
                    lastToolStatus = lastToolStatus,
                    onNavigateToChat = onNavigateToChat,
                    onToggleMic = {
                        RafelForegroundService.activeService?.toggleMicMuted()
                    },
                    onStartRafel = {
                        val hasMic = ContextCompat.checkSelfPermission(
                            context,
                            android.Manifest.permission.RECORD_AUDIO
                        ) == android.content.pm.PackageManager.PERMISSION_GRANTED

                        if (hasMic) {
                            val intent = Intent(context, RafelForegroundService::class.java)
                            ContextCompat.startForegroundService(context, intent)
                        } else {
                            val acknowledged = prefs.getBoolean("permission_explanation_acknowledged", false)
                            if (acknowledged) {
                                permissionLauncher.launch(arrayOf(android.Manifest.permission.RECORD_AUDIO))
                            } else {
                                showPermissionExplanationDialog = true
                            }
                        }
                    },
                    onStopRafel = {
                        val intent = Intent(context, RafelForegroundService::class.java)
                        context.stopService(intent)
                    },
                    onReconnect = {
                        RafelForegroundService.activeService?.reconnectSession()
                    }
                )
            }

            // Touch Guard (Pocket Lock) overlay
            if (isTouchGuardActive) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = 0.82f))
                        .clickable(enabled = true, onClick = {})
                        .testTag("touch_guard_overlay"),
                    contentAlignment = Alignment.Center
                ) {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = Color(0xFF130F1C)),
                        border = BorderStroke(1.2.dp, CoreAmberGold.copy(alpha = 0.6f)),
                        shape = RoundedCornerShape(20.dp),
                        modifier = Modifier.padding(24.dp)
                    ) {
                        Column(
                            modifier = Modifier.padding(20.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Icon(
                                imageVector = Icons.Default.TouchApp,
                                contentDescription = "Touch Guard Active",
                                tint = CoreAmberGold,
                                modifier = Modifier.size(34.dp)
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                            Text("Touch Guard Active", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = "Voice assistant continues running while screen taps are locked.",
                                color = Color.White.copy(alpha = 0.7f),
                                fontSize = 12.5.sp
                            )
                            Spacer(modifier = Modifier.height(14.dp))
                            Button(
                                onClick = { com.example.security.SecurityManager.setTouchGuardEnabled(context, false) },
                                colors = ButtonDefaults.buttonColors(containerColor = CoreAmberGold, contentColor = Color.Black),
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.testTag("touch_guard_unlock_button")
                            ) {
                                Text("Unlock Touch Guard", fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }
        }
    }

    if (showMusicVibesSheet) {
        com.example.ui.components.MusicVibesSheet(
            onDismiss = { showMusicVibesSheet = false }
        )
    }

    lastScannedQr?.let { qr ->
        AlertDialog(
            onDismissRequest = { cameraVisionManager.clearLastScannedQr() },
            containerColor = Color(0xFF130F1C),
            shape = RoundedCornerShape(20.dp),
            title = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.QrCode2, contentDescription = null, tint = CoreAmberGold, modifier = Modifier.size(22.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("QR / Barcode Detected (${qr.type})", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                }
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(qr.displaySummary, color = CoreAmberGold, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold)
                    Text(qr.rawValue, color = Color.White.copy(alpha = 0.78f), fontSize = 12.sp)
                }
            },
            confirmButton = {
                when (qr.type) {
                    "URL" -> Button(
                        onClick = {
                            if (VoiceConfig.isInAppBrowserEnabled(context)) {
                                com.example.ui.browser.BrowserActivity.launch(context, qr.rawValue)
                            } else {
                                runCatching {
                                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(qr.rawValue)).apply {
                                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                    })
                                }
                            }
                            cameraVisionManager.clearLastScannedQr()
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = CoreAmberGold, contentColor = Color.Black)
                    ) {
                        Text("Open Link", fontWeight = FontWeight.Bold)
                    }
                    "UPI" -> Button(
                        onClick = {
                            runCatching {
                                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(qr.rawValue)).apply {
                                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                })
                            }
                            cameraVisionManager.clearLastScannedQr()
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = CoreAmberGold, contentColor = Color.Black)
                    ) {
                        Text("Open UPI App", fontWeight = FontWeight.Bold)
                    }
                    else -> Button(
                        onClick = {
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
                            cm?.setPrimaryClip(android.content.ClipData.newPlainText("QR Scan", qr.rawValue))
                            android.widget.Toast.makeText(context, "Copied QR content", android.widget.Toast.LENGTH_SHORT).show()
                            cameraVisionManager.clearLastScannedQr()
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = CoreAmberGold, contentColor = Color.Black)
                    ) {
                        Text("Copy", fontWeight = FontWeight.Bold)
                    }
                }
            },
            dismissButton = {
                TextButton(onClick = { cameraVisionManager.clearLastScannedQr() }) {
                    Text("Close", color = Color.White.copy(alpha = 0.75f))
                }
            }
        )
    }

    if (showScreenPrivacyDialog) {
        AlertDialog(
            onDismissRequest = { showScreenPrivacyDialog = false },
            containerColor = Color(0xFF130F1C),
            title = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Default.Lock,
                        contentDescription = null,
                        tint = Color(0xFF00E5FF),
                        modifier = Modifier.size(22.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Screen Sharing Privacy",
                        color = Color.White,
                        fontWeight = FontWeight.Bold,
                        fontSize = 16.sp
                    )
                }
            },
            text = {
                Column {
                    Text(
                        text = "When active, Rafel captures screen frames at controlled intervals so she can visually understand and answer your questions about on-screen content in Hindi/Hinglish.",
                        color = Color.White.copy(alpha = 0.85f),
                        fontSize = 13.sp,
                        lineHeight = 18.sp
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Card(
                        colors = CardDefaults.cardColors(containerColor = Color(0xFF2D1600)),
                        border = BorderStroke(1.dp, ColorOrangeVibrant.copy(alpha = 0.5f)),
                        shape = RoundedCornerShape(10.dp)
                    ) {
                        Row(modifier = Modifier.padding(10.dp), verticalAlignment = Alignment.Top) {
                            Icon(
                                imageVector = Icons.Default.Warning,
                                contentDescription = null,
                                tint = ColorOrangeVibrant,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "Privacy Warning: Do NOT share passwords, OTPs, debit/credit cards, or banking/UPI screens. You can stop sharing at any moment.",
                                color = Color(0xFFFFCC80),
                                fontSize = 11.5.sp,
                                lineHeight = 15.sp
                            )
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        showScreenPrivacyDialog = false
                        com.example.screen.ScreenCaptureManager.setPrivacyNoticeAccepted(context, true)
                        screenCaptureLauncher.launch(screenManager.createScreenCaptureIntent())
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF00E5FF), contentColor = Color.Black),
                    shape = RoundedCornerShape(8.dp)
                ) {
                    Text("Proceed to Android Consent", fontWeight = FontWeight.Bold, fontSize = 12.sp)
                }
            },
            dismissButton = {
                OutlinedButton(
                    onClick = { showScreenPrivacyDialog = false },
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White.copy(alpha = 0.8f)),
                    shape = RoundedCornerShape(8.dp)
                ) {
                    Text("Cancel", fontSize = 12.sp)
                }
            }
        )
    }

    if (showPermissionExplanationDialog) {
        AlertDialog(
            onDismissRequest = { showPermissionExplanationDialog = false },
            containerColor = Color(0xFF130F1C),
            title = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Default.Mic,
                        contentDescription = null,
                        tint = Color(0xFF00E5FF),
                        modifier = Modifier.size(22.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Microphone Permission",
                        color = Color.White,
                        fontWeight = FontWeight.Bold,
                        fontSize = 16.sp
                    )
                }
            },
            text = {
                Text(
                    text = "Rafel needs microphone access to start voice interaction and respond to your voice commands in real time. Audio is processed only during active voice sessions.",
                    color = Color.White.copy(alpha = 0.85f),
                    fontSize = 13.sp,
                    lineHeight = 18.sp
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showPermissionExplanationDialog = false
                        prefs.edit().putBoolean("permission_explanation_acknowledged", true).apply()
                        permissionLauncher.launch(arrayOf(android.Manifest.permission.RECORD_AUDIO))
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF00E5FF), contentColor = Color.Black),
                    shape = RoundedCornerShape(8.dp)
                ) {
                    Text("Proceed", fontWeight = FontWeight.Bold, fontSize = 12.sp)
                }
            },
            dismissButton = {
                OutlinedButton(
                    onClick = { showPermissionExplanationDialog = false },
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White.copy(alpha = 0.8f)),
                    shape = RoundedCornerShape(8.dp)
                ) {
                    Text("Cancel", fontSize = 12.sp)
                }
            }
        )
    }

    if (showMessagingDialog) {
        com.example.ui.settings.MessagingSettingsDialog(
            onDismiss = { showMessagingDialog = false }
        )
    }

    if (showSettingsDialog) {
        FuturisticSettingsDialog(
            geminiApiKey = apiKey,
            onSaveSettings = { newGeminiKey ->
                val trimmedKey = newGeminiKey.trim()
                val saved = com.example.ai.security.SecureApiKeyStore.saveApiKey(context, trimmedKey)
                if (!saved && trimmedKey.isNotBlank()) {
                    android.widget.Toast.makeText(
                        context,
                        "Secure storage error: kripya Gemini API key dobara daalo.",
                        android.widget.Toast.LENGTH_LONG
                    ).show()
                } else {
                    apiKey = trimmedKey
                    val aiManager = com.example.ai.router.AIModelManager.getInstance(context)
                    aiManager.healthMonitor.clearCooldowns()
                    aiManager.isApiKeyConfigured()
                    RafelForegroundService.activeBackendManager?.updateActiveBackend()
                    if (trimmedKey.isNotBlank()) {
                        RafelForegroundService.activeService?.reconnectSession()
                    }
                    showSettingsDialog = false
                }
            },
            onDismiss = { showSettingsDialog = false },
            onOpenAccessibility = {
                val intent = Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS)
                intent.flags = Intent.FLAG_ACTIVITY_NEW_TASK
                context.startActivity(intent)
            },
            onOpenChatLogs = {
                showSettingsDialog = false
                onNavigateToChat()
            }
        )
    }
}

/**
 * Bottom Voice Area
 */
@Composable
private fun VoiceControlSection(
    serviceStarted: Boolean,
    statusText: String,
    hintText: String,
    voiceState: RafelVoiceState,
    isMicMuted: Boolean,
    visualizerAmplitude: Float,
    lastWebSocketError: String = "NONE",
    lastToolStatus: String = "NONE",
    onNavigateToChat: () -> Unit,
    onToggleMic: () -> Unit,
    onStartRafel: () -> Unit,
    onStopRafel: () -> Unit,
    onReconnect: () -> Unit
) {
    val haptic = LocalHapticFeedback.current

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 12.dp)
    ) {
        // Status indicator pill
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
            modifier = Modifier
                .background(
                    color = ColorGlassSurface,
                    shape = RoundedCornerShape(22.dp)
                )
                .border(1.dp, ColorGlassBorder, RoundedCornerShape(22.dp))
                .padding(horizontal = 20.dp, vertical = 7.dp)
        ) {
            // Visual element beside status
            when (statusText) {
                "LISTENING", "SPEAKING" -> {
                    StatusWaveform(statusText == "SPEAKING")
                    Spacer(modifier = Modifier.width(8.dp))
                }
                "THINKING" -> {
                    StatusProcessingSpinner()
                    Spacer(modifier = Modifier.width(8.dp))
                }
                "MIC OFF" -> {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .background(Color(0xFFFF5252), CircleShape)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                }
                else -> {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .background(
                                color = if (serviceStarted) ColorNeonGreen else ColorOrangeVibrant,
                                shape = CircleShape
                            )
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                }
            }

            Text(
                text = statusText,
                color = when (statusText) {
                    "LISTENING" -> ColorGoldBright
                    "THINKING" -> ColorOrangeVibrant
                    "SPEAKING" -> Color(0xFFFFF9C4)
                    "MIC OFF" -> Color(0xFFFF8A80)
                    "ERROR" -> Color(0xFFFF5252)
                    else -> Color.White.copy(alpha = 0.95f)
                },
                fontWeight = FontWeight.Bold,
                fontSize = 13.sp,
                letterSpacing = 1.6.sp
            )
        }

        Spacer(modifier = Modifier.height(10.dp))

        // Real-Time Voice Waveform Visualizer
        VoiceWaveformVisualizer(
            amplitude = visualizerAmplitude,
            isSpeaking = (statusText == "SPEAKING"),
            isListening = (statusText == "LISTENING"),
            isMicOff = isMicMuted || !serviceStarted,
            modifier = Modifier.fillMaxWidth()
        )

        Spacer(modifier = Modifier.height(10.dp))

        if (!serviceStarted) {
            // Main button: "START RAFEL"
            Button(
                modifier = Modifier
                    .testTag("start_rafel_button")
                    .height(56.dp)
                    .fillMaxWidth(0.80f),
                colors = ButtonDefaults.buttonColors(
                    containerColor = Color.Transparent
                ),
                elevation = ButtonDefaults.buttonElevation(defaultElevation = 10.dp),
                shape = RoundedCornerShape(28.dp),
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    onStartRafel()
                }
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            brush = Brush.horizontalGradient(
                                listOf(ColorOrangeDeep, ColorOrangeVibrant, CoreAmberGold)
                            ),
                            shape = RoundedCornerShape(28.dp)
                        )
                        .border(1.2.dp, Color(0xFFFFF9C4).copy(alpha = 0.5f), RoundedCornerShape(28.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.Mic,
                            contentDescription = "Start Rafel",
                            tint = Color.White,
                            modifier = Modifier.size(22.dp)
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Text(
                            "START RAFEL",
                            color = Color.White,
                            fontWeight = FontWeight.Bold,
                            fontSize = 16.sp,
                            letterSpacing = 1.8.sp
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            // Secondary visual hint
            Text(
                text = hintText,
                color = Color.White.copy(alpha = 0.6f),
                fontSize = 12.sp,
                letterSpacing = 0.5.sp
            )
        } else {
            // Centered Symmetrical Active Voice Controls Row: [Stop (48.dp)] — [Mic (168.dp × 52.dp)] — [Reconnect (48.dp)]
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically
            ) {
                // 1. Stop button (48.dp)
                IconButton(
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        onStopRafel()
                    },
                    modifier = Modifier
                        .testTag("stop_rafel_button")
                        .size(48.dp)
                        .background(Color(0xFFE53935).copy(alpha = 0.16f), CircleShape)
                        .border(1.dp, Color(0xFFE53935).copy(alpha = 0.40f), CircleShape)
                ) {
                    Icon(
                        imageVector = Icons.Default.Stop,
                        contentDescription = "Stop Rafel",
                        tint = Color(0xFFFF8A80),
                        modifier = Modifier.size(22.dp)
                    )
                }

                // 2. Microphone ON / OFF Toggle Button (168.dp × 52.dp)
                val micActive = !isMicMuted
                Box(
                    modifier = Modifier
                        .testTag("mic_toggle_button")
                        .width(168.dp)
                        .height(52.dp)
                        .background(
                            brush = if (micActive) {
                                Brush.horizontalGradient(
                                    listOf(
                                        ColorOrangeDeep,
                                        ColorOrangeVibrant
                                    )
                                )
                            } else {
                                Brush.horizontalGradient(
                                    listOf(
                                        Color(0xFF261820),
                                        Color(0xFF1B1117)
                                    )
                                )
                            },
                            shape = RoundedCornerShape(26.dp)
                        )
                        .border(
                            width = 1.4.dp,
                            brush = if (micActive) {
                                Brush.linearGradient(
                                    listOf(Color(0xFFFFF9C4).copy(alpha = 0.6f), CoreAmberGold)
                                )
                            } else {
                                Brush.linearGradient(
                                    listOf(Color(0xFFFF5252).copy(alpha = 0.75f), Color.White.copy(alpha = 0.15f))
                                )
                            },
                            shape = RoundedCornerShape(26.dp)
                        )
                        .clickable {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onToggleMic()
                        }
                        .padding(horizontal = 20.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center
                    ) {
                        Icon(
                            imageVector = if (micActive) Icons.Default.Mic else Icons.Default.MicOff,
                            contentDescription = if (micActive) "Mute Microphone" else "Unmute Microphone",
                            tint = if (micActive) Color.White else Color(0xFFFF8A80),
                            modifier = Modifier.size(22.dp)
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Text(
                            text = if (micActive) "MIC ON" else "MIC OFF",
                            color = if (micActive) Color.White else Color(0xFFFF8A80),
                            fontWeight = FontWeight.Bold,
                            fontSize = 15.sp,
                            letterSpacing = 1.sp
                        )
                    }
                }

                // 3. Reconnect button (48.dp)
                IconButton(
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onReconnect()
                    },
                    modifier = Modifier
                        .testTag("reconnect_button")
                        .size(48.dp)
                        .background(Color.White.copy(alpha = 0.08f), CircleShape)
                        .border(1.dp, ColorSubtleBorder, CircleShape)
                ) {
                    Icon(
                        imageVector = Icons.Default.Refresh,
                        contentDescription = "Reconnect Rafel",
                        tint = Color.White.copy(alpha = 0.85f),
                        modifier = Modifier.size(22.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // Secondary visual hint
            Text(
                text = hintText,
                color = Color.White.copy(alpha = 0.65f),
                fontSize = 12.sp,
                letterSpacing = 0.5.sp
            )
        }

        // Real-time WebSocket error pill when in ERROR state (visible without Logcat)
        if (voiceState == RafelVoiceState.ERROR &&
            lastWebSocketError.isNotBlank() &&
            lastWebSocketError != "NONE"
        ) {
            val compactError = remember(lastWebSocketError) {
                lastWebSocketError
                    .replace("Gemini Live Error:", "")
                    .replace("\n", " • ")
                    .replace(Regex("\\s+"), " ")
                    .trim()
            }
            Spacer(modifier = Modifier.height(6.dp))
            Surface(
                color = Color(0xFF2B1215).copy(alpha = 0.92f),
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, Color(0xFFFF5252).copy(alpha = 0.55f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp)
                    .testTag("live_error_pill")
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Warning,
                        contentDescription = "Live Connection Error",
                        tint = Color(0xFFFF8A80),
                        modifier = Modifier.size(14.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = compactError,
                        color = Color(0xFFFFCDD2),
                        fontSize = 11.sp,
                        lineHeight = 14.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        // Last executed / denied / BAL-restricted tool status pill
        if (lastToolStatus.isNotBlank() && lastToolStatus != "NONE") {
            val isToolWarning = lastToolStatus.startsWith("DENIED", ignoreCase = true) ||
                lastToolStatus.startsWith("ERROR", ignoreCase = true) ||
                lastToolStatus.startsWith("BAL_RESTRICTED", ignoreCase = true)
            Spacer(modifier = Modifier.height(6.dp))
            Surface(
                color = if (isToolWarning) {
                    Color(0xFF281A10).copy(alpha = 0.92f)
                } else {
                    ColorGlassSurface
                },
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(
                    1.dp,
                    if (isToolWarning) ColorOrangeVibrant.copy(alpha = 0.6f) else ColorNeonCyan.copy(alpha = 0.35f)
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp)
                    .testTag("last_tool_status_pill")
            ) {
                Text(
                    text = lastToolStatus,
                    color = if (isToolWarning) Color(0xFFFFCC80) else Color.White.copy(alpha = 0.85f),
                    fontSize = 11.sp,
                    lineHeight = 14.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                )
            }
        }
    }
}

/**
 * Real-time Voice Visualizer
 * Reacts dynamically to:
 * - Playback audio when Rafel speaks (vibrant reactive bars)
 * - Microphone audio when user speaks (vibrant reactive bars)
 * - Idle: very subtle, slow gentle wave
 * - Mic OFF: resting bars that do not react to microphone
 */
@Composable
fun VoiceWaveformVisualizer(
    amplitude: Float,
    isSpeaking: Boolean,
    isListening: Boolean,
    isMicOff: Boolean,
    modifier: Modifier = Modifier
) {
    val infiniteTransition = rememberInfiniteTransition(label = "idle_wave")
    val idlePhase by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 6.28318f,
        animationSpec = infiniteRepeatable(
            animation = tween(3200, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "phase"
    )

    val barCount = 26
    val animatedAmplitude by androidx.compose.animation.core.animateFloatAsState(
        targetValue = if (isMicOff) 0f else amplitude,
        animationSpec = androidx.compose.animation.core.spring(
            dampingRatio = 0.72f,
            stiffness = 750f
        ),
        label = "amp"
    )

    Canvas(
        modifier = modifier
            .height(36.dp)
            .padding(horizontal = 24.dp)
    ) {
        val width = size.width
        val height = size.height
        val centerY = height / 2f
        val step = width / (barCount + 1)
        val barWidth = (step * 0.52f).coerceIn(2.5f, 6f)

        for (i in 0 until barCount) {
            val x = (i + 1) * step
            val distFromCenter = kotlin.math.abs((i - barCount / 2f) / (barCount / 2f))
            val bellFactor = (1f - distFromCenter * 0.65f).coerceAtLeast(0.2f)

            val barHeight: Float = when {
                isMicOff -> {
                    3.dp.toPx()
                }
                animatedAmplitude > 0.03f -> {
                    val freqMod = 0.7f + 0.3f * kotlin.math.sin(i * 0.75f).toFloat()
                    val dynamicH = animatedAmplitude * (height - 6.dp.toPx()) * bellFactor * freqMod
                    (dynamicH + 4.dp.toPx()).coerceIn(4.dp.toPx(), height)
                }
                else -> {
                    val subtleWave = kotlin.math.sin(idlePhase + i * 0.24f).toFloat()
                    (3.5.dp.toPx() + 2.5.dp.toPx() * subtleWave * bellFactor).coerceAtLeast(2.5.dp.toPx())
                }
            }

            val brush = when {
                isMicOff -> Brush.verticalGradient(
                    listOf(Color(0xFF42382E).copy(alpha = 0.35f), Color(0xFF261F1A).copy(alpha = 0.25f))
                )
                isSpeaking -> Brush.verticalGradient(
                    listOf(ColorGoldBright, ColorOrangeVibrant, ColorCrimsonAccent)
                )
                isListening -> Brush.verticalGradient(
                    listOf(CoreAmberGold, ColorOrangeDeep, Color(0xFF80D8FF))
                )
                else -> Brush.verticalGradient(
                    listOf(CoreAmberGold.copy(alpha = 0.45f), ColorOrangeDeep.copy(alpha = 0.22f))
                )
            }

            drawRoundRect(
                brush = brush,
                topLeft = Offset(x - barWidth / 2f, centerY - barHeight / 2f),
                size = androidx.compose.ui.geometry.Size(barWidth, barHeight),
                cornerRadius = androidx.compose.ui.geometry.CornerRadius(barWidth / 2f, barWidth / 2f)
            )
        }
    }
}

/**
 * Animated mini waveform for LISTENING / SPEAKING state
 */
@Composable
private fun StatusWaveform(isSpeaking: Boolean) {
    val infiniteTransition = rememberInfiniteTransition(label = "status_eq")
    val v1 by infiniteTransition.animateFloat(
        initialValue = 4f,
        targetValue = 16f,
        animationSpec = infiniteRepeatable(
            animation = tween(380, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "w1"
    )
    val v2 by infiniteTransition.animateFloat(
        initialValue = 14f,
        targetValue = 6f,
        animationSpec = infiniteRepeatable(
            animation = tween(460, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "w2"
    )
    val v3 by infiniteTransition.animateFloat(
        initialValue = 6f,
        targetValue = 18f,
        animationSpec = infiniteRepeatable(
            animation = tween(320, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "w3"
    )

    val tint = if (isSpeaking) ColorGoldBright else ColorOrangeVibrant

    Row(
        horizontalArrangement = Arrangement.spacedBy(2.5.dp),
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.height(18.dp)
    ) {
        listOf(v1, v2, v3, v1 * 0.8f).forEach { h ->
            Box(
                modifier = Modifier
                    .width(2.5.dp)
                    .height(h.dp)
                    .background(tint, RoundedCornerShape(1.dp))
            )
        }
    }
}

/**
 * Animated processing indicator for THINKING state
 */
@Composable
private fun StatusProcessingSpinner() {
    val infiniteTransition = rememberInfiniteTransition(label = "spinner_rot")
    val angle by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(1000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "angle"
    )

    Canvas(modifier = Modifier.size(16.dp)) {
        val center = Offset(size.width / 2f, size.height / 2f)
        rotate(angle, center) {
            drawCircle(
                brush = Brush.sweepGradient(
                    listOf(
                        ColorOrangeDeep.copy(alpha = 0.1f),
                        ColorOrangeVibrant,
                        CoreAmberGold
                    )
                ),
                radius = size.minDimension / 2f - 1f,
                center = center,
                style = Stroke(width = 2f)
            )
        }
    }
}

/**
 * Modern Unified Chat Screen for conversation history and interactive text/voice chat
 */
@Composable
fun ChatScreen(
    onNavigateBack: () -> Unit,
    onNavigateToWhiteboard: () -> Unit = {}
) {
    com.example.ui.chat.UnifiedChatScreen(
        onNavigateBack = onNavigateBack,
        onNavigateToWhiteboard = onNavigateToWhiteboard
    )
}

/**
 * Settings Dialog for Gemini Live configuration and utilities
 */
@Composable
fun FuturisticSettingsDialog(
    geminiApiKey: String,
    onSaveSettings: (geminiKey: String) -> Unit,
    onDismiss: () -> Unit,
    onOpenAccessibility: () -> Unit,
    onOpenChatLogs: () -> Unit
) {
    var tempGeminiKey by remember { mutableStateOf(geminiApiKey) }
    val context = LocalContext.current

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Color(0xFF13101C),
        shape = RoundedCornerShape(26.dp),
        title = {
            Text(
                text = "Rafel Gemini Settings",
                color = Color.White,
                fontWeight = FontWeight.Bold,
                fontSize = 20.sp,
                letterSpacing = 1.sp
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                // Gemini API Key entry
                Column {
                    Text(
                        text = "Gemini API Key",
                        color = ColorNeonCyan,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 13.sp
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "Required for Gemini Live. Injected from AI Studio secrets or enter below.",
                        color = Color.White.copy(alpha = 0.6f),
                        fontSize = 11.5.sp
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    OutlinedTextField(
                        value = tempGeminiKey,
                        onValueChange = { tempGeminiKey = it },
                        placeholder = { Text("AIza...", color = Color.White.copy(alpha = 0.3f)) },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = ColorNeonCyan,
                            unfocusedBorderColor = ColorSubtleBorder,
                            focusedTextColor = Color.White,
                            unfocusedTextColor = Color.White,
                            cursorColor = ColorNeonCyan
                        ),
                        shape = RoundedCornerShape(14.dp),
                        trailingIcon = {
                            if (tempGeminiKey.isNotEmpty()) {
                                IconButton(onClick = { tempGeminiKey = "" }) {
                                    Icon(
                                        imageVector = Icons.Filled.Clear,
                                        contentDescription = "Clear",
                                        tint = Color.White.copy(alpha = 0.6f)
                                    )
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                Spacer(modifier = Modifier.height(2.dp))

                // Action buttons inside settings
                Button(
                    onClick = onOpenChatLogs,
                    colors = ButtonDefaults.buttonColors(containerColor = Color.White.copy(alpha = 0.08f)),
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, ColorSubtleBorder),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(imageVector = Icons.Default.ChatBubbleOutline, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("View Conversation Logs", color = Color.White, fontSize = 13.5.sp)
                }

                Button(
                    onClick = onOpenAccessibility,
                    colors = ButtonDefaults.buttonColors(containerColor = Color.White.copy(alpha = 0.08f)),
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, ColorSubtleBorder),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Accessibility Settings", color = Color.White, fontSize = 13.5.sp)
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onSaveSettings(tempGeminiKey) },
                colors = ButtonDefaults.buttonColors(containerColor = ColorNeonPink),
                shape = RoundedCornerShape(16.dp)
            ) {
                Text("Save", fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = Color.White.copy(alpha = 0.7f))
            }
        }
    )
}

