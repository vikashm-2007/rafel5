package com.example.ui.settings

import android.Manifest
import android.content.Context
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.RafelForegroundService
import com.example.camera.CameraVisionManager
import com.example.security.SecurityManager
import com.example.security.SosManager
import com.example.util.PermissionHelper
import com.example.util.PermissionItem
import com.example.voice.VoiceConfig

@Composable
internal fun SystemSecuritySettingsSection(
    permissionsList: List<PermissionItem>,
    isFloatingActive: Boolean,
    isAccessibilityOn: Boolean,
    isBatteryOptimized: Boolean,
    onToggleFloating: (Boolean) -> Unit,
    onOpenAccessibility: () -> Unit,
    onOpenBattery: () -> Unit,
    onOpenDefaultAssistant: () -> Unit,
    onOpenPrivacy: () -> Unit,
    onOpenEdgeLighting: () -> Unit
) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("RafelPrefs", Context.MODE_PRIVATE) }
    val grantedCount = permissionsList.count { it.isGranted }

    var isBatterySaver by remember { mutableStateOf(VoiceConfig.isBatterySaverEnabled(context)) }
    var isWakeWordEnabled by remember { mutableStateOf(VoiceConfig.isWakeWordEnabled(context)) }
    var isDirectCallingEnabled by remember { mutableStateOf(prefs.getBoolean("direct_calling_enabled", false)) }

    var hasPin by remember { mutableStateOf(SecurityManager.hasPin(context)) }
    var isAppLockEnabled by remember { mutableStateOf(SecurityManager.isAppLockEnabled(context)) }
    var isBiometricEnabled by remember { mutableStateOf(SecurityManager.isBiometricEnabled(context)) }
    val canUseBiometric = remember { SecurityManager.canUseBiometric(context) }
    var isTouchGuardEnabled by remember { mutableStateOf(SecurityManager.isTouchGuardEnabled(context)) }

    var sosContacts by remember { mutableStateOf(SosManager.getTrustedContacts(context)) }
    var sosMessage by remember { mutableStateOf(SosManager.getSosMessage(context)) }
    var sosAlarmTone by remember { mutableStateOf(SosManager.isAlarmToneEnabled(context)) }

    var showPinDialog by remember { mutableStateOf(false) }
    var showAddSosDialog by remember { mutableStateOf(false) }
    var showTestSosConfirm by remember { mutableStateOf(false) }

    val cameraMgr = remember { CameraVisionManager.getInstance(context) }
    val isCameraActive by cameraMgr.isVisionActiveFlow.collectAsState()
    var hasCameraPerm by remember { mutableStateOf(cameraMgr.hasCameraPermission()) }
    val cameraPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasCameraPerm = granted
        if (granted) {
            cameraMgr.startCameraVision()
            RafelForegroundService.activeService?.updateForegroundServiceTypes()
        }
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp)
            .testTag("settings_section_system_security"),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item { Spacer(modifier = Modifier.height(4.dp)) }

        // App Lock, Biometric & Touch Guard
        item {
            SettingsCategoryHeader("APP LOCK & TOUCH GUARD")
            SettingsCard {
                SettingsRowWithIcon(
                    icon = Icons.Default.Pin,
                    title = if (hasPin) "Change App Lock PIN" else "Set App Lock PIN",
                    subtitle = if (hasPin) "Salted SHA-256 PIN configured (4–8 digits)" else "Protect Rafel with a local PIN",
                    badgeText = if (hasPin) "SET" else "SETUP",
                    isBadgePositive = hasPin,
                    onClick = { showPinDialog = true },
                    modifier = Modifier.testTag("app_lock_pin_setup_row")
                )

                HorizontalDivider(color = Color.White.copy(alpha = 0.08f), modifier = Modifier.padding(vertical = 8.dp))

                SettingsSwitchRow(
                    icon = Icons.Default.Lock,
                    title = "Enable App Lock",
                    subtitle = if (isAppLockEnabled) "Locks Rafel when you leave the app" else "Off",
                    checked = isAppLockEnabled,
                    onCheckedChange = { enabled ->
                        if (enabled && !hasPin) {
                            showPinDialog = true
                        } else {
                            isAppLockEnabled = enabled
                            SecurityManager.setAppLockEnabled(context, enabled)
                        }
                    },
                    switchTestTag = "app_lock_switch"
                )

                HorizontalDivider(color = Color.White.copy(alpha = 0.08f), modifier = Modifier.padding(vertical = 8.dp))

                SettingsSwitchRow(
                    icon = Icons.Default.Fingerprint,
                    title = "Biometric Unlock",
                    subtitle = if (canUseBiometric) "Use fingerprint / face unlock with App Lock" else "No biometric enrolled on device",
                    checked = isBiometricEnabled,
                    onCheckedChange = { enabled ->
                        if (canUseBiometric) {
                            isBiometricEnabled = enabled
                            SecurityManager.setBiometricEnabled(context, enabled)
                        } else {
                            Toast.makeText(context, "Enroll fingerprint/face in Android Settings first.", Toast.LENGTH_SHORT).show()
                        }
                    }
                )

                HorizontalDivider(color = Color.White.copy(alpha = 0.08f), modifier = Modifier.padding(vertical = 8.dp))

                SettingsSwitchRow(
                    icon = Icons.Default.TouchApp,
                    title = "Touch Guard (Pocket Lock)",
                    subtitle = "Prevents accidental screen taps on Home until you tap Unlock",
                    checked = isTouchGuardEnabled,
                    onCheckedChange = { enabled ->
                        isTouchGuardEnabled = enabled
                        SecurityManager.setTouchGuardEnabled(context, enabled)
                    },
                    switchTestTag = "touch_guard_switch"
                )
            }
        }

        // Emergency SOS
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                SettingsCategoryHeader("EMERGENCY SOS (${sosContacts.size}/5)")
                if (sosContacts.size < 5) {
                    TextButton(
                        onClick = { showAddSosDialog = true },
                        modifier = Modifier.testTag("add_sos_contact_button")
                    ) {
                        Text("+ Add Contact", color = SettingsGold, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                    }
                }
            }
            SettingsCard {
                if (sosContacts.isEmpty()) {
                    Text(
                        text = "Add up to 5 trusted emergency contacts. Saying \"Emergency SOS bhejo\" alerts them with your location.",
                        color = Color.White.copy(alpha = 0.68f),
                        fontSize = 12.sp
                    )
                } else {
                    sosContacts.forEachIndexed { idx, c ->
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Default.ContactEmergency, contentDescription = null, tint = StatusRed, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(c.name, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 13.5.sp)
                                Text(c.phone, color = Color.White.copy(alpha = 0.65f), fontSize = 12.sp)
                            }
                            IconButton(onClick = {
                                SosManager.removeTrustedContact(context, c.phone)
                                sosContacts = SosManager.getTrustedContacts(context)
                            }) {
                                Icon(Icons.Default.DeleteOutline, contentDescription = "Remove Contact", tint = Color(0xFFFF8A80))
                            }
                        }
                        if (idx < sosContacts.lastIndex) {
                            HorizontalDivider(color = Color.White.copy(alpha = 0.06f))
                        }
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))
                OutlinedTextField(
                    value = sosMessage,
                    onValueChange = { sosMessage = it },
                    label = { Text("Custom SOS Alert Message", color = SettingsAmber, fontSize = 12.sp) },
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = SettingsGold,
                        unfocusedBorderColor = Color.White.copy(alpha = 0.2f),
                        focusedTextColor = Color.White,
                        unfocusedTextColor = Color.White
                    ),
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(modifier = Modifier.height(6.dp))
                SettingsSwitchRow(
                    icon = Icons.Default.Campaign,
                    title = "SOS Alarm Tone",
                    subtitle = "Play loud alarm siren when SOS is triggered",
                    checked = sosAlarmTone,
                    onCheckedChange = { enabled ->
                        sosAlarmTone = enabled
                        SosManager.setAlarmToneEnabled(context, enabled)
                    }
                )
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = {
                            SosManager.setSosMessage(context, sosMessage)
                            Toast.makeText(context, "SOS message saved", Toast.LENGTH_SHORT).show()
                        },
                        border = BorderStroke(1.dp, SettingsGold.copy(alpha = 0.55f)),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = SettingsAmber),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Save Message", fontSize = 12.sp)
                    }
                    Button(
                        onClick = { showTestSosConfirm = true },
                        colors = ButtonDefaults.buttonColors(containerColor = StatusRed, contentColor = Color.White),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.weight(1f).testTag("test_sos_button")
                    ) {
                        Text("Test SOS", fontWeight = FontWeight.Bold, fontSize = 12.sp)
                    }
                }
            }
        }

        // Battery Saver & System Controls
        item {
            SettingsCategoryHeader("BATTERY, OVERLAY & VOICE TRIGGERS")
            SettingsCard {
                SettingsSwitchRow(
                    icon = Icons.Default.BatterySaver,
                    title = "Battery Saver Mode",
                    subtitle = if (isBatterySaver) "Active: Wake-word & background camera polling disabled" else "Balanced power mode",
                    checked = isBatterySaver,
                    onCheckedChange = { enabled ->
                        isBatterySaver = enabled
                        VoiceConfig.setBatterySaverEnabled(context, enabled)
                        if (enabled) isWakeWordEnabled = false
                        RafelForegroundService.activeService?.applyBatterySaverMode(enabled)
                    },
                    switchTestTag = "battery_saver_switch"
                )

                HorizontalDivider(color = Color.White.copy(alpha = 0.08f), modifier = Modifier.padding(vertical = 8.dp))

                SettingsSwitchRow(
                    icon = Icons.Default.GraphicEq,
                    title = "Wake-Word Standby (\"Hey Rafel\")",
                    subtitle = if (isWakeWordEnabled) "Listens for \"Hey Rafel\" / \"राफेल\" when mic paused" else "Disabled (saves battery)",
                    checked = isWakeWordEnabled,
                    onCheckedChange = { enabled ->
                        isWakeWordEnabled = enabled
                        if (enabled && isBatterySaver) {
                            isBatterySaver = false
                            VoiceConfig.setBatterySaverEnabled(context, false)
                        }
                        VoiceConfig.setWakeWordEnabled(context, enabled)
                        RafelForegroundService.activeService?.setWakeWordModeEnabled(enabled)
                    },
                    switchTestTag = "wake_word_switch"
                )

                HorizontalDivider(color = Color.White.copy(alpha = 0.08f), modifier = Modifier.padding(vertical = 8.dp))

                SettingsSwitchRow(
                    icon = Icons.Default.Layers,
                    title = "Floating Assistant Bubble",
                    subtitle = if (isFloatingActive) "Floating orb active over other apps" else "Disabled",
                    checked = isFloatingActive,
                    onCheckedChange = onToggleFloating
                )

                HorizontalDivider(color = Color.White.copy(alpha = 0.08f), modifier = Modifier.padding(vertical = 8.dp))

                SettingsSwitchRow(
                    icon = Icons.Default.Phone,
                    title = "Direct Phone Calling",
                    subtitle = if (isDirectCallingEnabled) "Direct Call (CALL_PHONE) active" else "Dialer Safe Mode: Opens dialer prefilled",
                    checked = isDirectCallingEnabled,
                    onCheckedChange = { enabled ->
                        isDirectCallingEnabled = enabled
                        prefs.edit().putBoolean("direct_calling_enabled", enabled).apply()
                    }
                )

                HorizontalDivider(color = Color.White.copy(alpha = 0.08f), modifier = Modifier.padding(vertical = 8.dp))

                SettingsRowWithIcon(
                    icon = Icons.Default.BlurOn,
                    title = "Edge Lighting",
                    subtitle = "Customize glowing side borders, colors & bloom",
                    badgeText = "CUSTOMIZE",
                    isBadgePositive = true,
                    onClick = onOpenEdgeLighting
                )

                HorizontalDivider(color = Color.White.copy(alpha = 0.08f), modifier = Modifier.padding(vertical = 8.dp))

                SettingsRowWithIcon(
                    icon = Icons.Default.Videocam,
                    title = "Live Camera Vision",
                    subtitle = if (isCameraActive) "Streaming 1 fps frames to Gemini Live" else "Point camera & ask questions or scan QR",
                    badgeText = if (isCameraActive) "ACTIVE" else if (hasCameraPerm) "READY" else "GRANT",
                    isBadgePositive = isCameraActive || hasCameraPerm,
                    onClick = {
                        if (!hasCameraPerm) {
                            cameraPermLauncher.launch(Manifest.permission.CAMERA)
                        } else if (isCameraActive) {
                            cameraMgr.stopCameraVision()
                            RafelForegroundService.activeService?.updateForegroundServiceTypes()
                        } else {
                            cameraMgr.startCameraVision()
                            RafelForegroundService.activeService?.updateForegroundServiceTypes()
                        }
                    }
                )

                HorizontalDivider(color = Color.White.copy(alpha = 0.08f), modifier = Modifier.padding(vertical = 8.dp))

                SettingsRowWithIcon(
                    icon = Icons.Default.Assistant,
                    title = "Default Digital Assistant",
                    subtitle = "Launch Rafel via power button or corner swipe gesture",
                    badgeText = "CONFIGURE",
                    isBadgePositive = true,
                    onClick = onOpenDefaultAssistant
                )

                HorizontalDivider(color = Color.White.copy(alpha = 0.08f), modifier = Modifier.padding(vertical = 8.dp))

                SettingsRowWithIcon(
                    icon = Icons.Default.Security,
                    title = "Permissions & Privacy Dashboard",
                    subtitle = "$grantedCount of ${permissionsList.size} permissions granted",
                    badgeText = "$grantedCount/${permissionsList.size}",
                    isBadgePositive = grantedCount >= 7,
                    onClick = onOpenPrivacy
                )
            }
        }

        // OEM Reliability & Accessibility Recovery Helper
        item {
            SettingsCategoryHeader("OEM RELIABILITY & ACCESSIBILITY RECOVERY")
            SettingsCard {
                Text(
                    text = "Device: ${Build.MANUFACTURER.uppercase()} ${Build.MODEL} (Android ${Build.VERSION.RELEASE})\n" +
                        "If Accessibility or background voice turns off after reboot on Xiaomi/Samsung/Vivo/Oppo/OnePlus:\n" +
                        "1. Open App Info → tap ⋮ → 'Allow restricted settings' (Android 13+).\n" +
                        "2. Enable Rafel Automation in Accessibility Settings.\n" +
                        "3. Set Battery usage to Unrestricted / Allow Autostart.",
                    color = Color.White.copy(alpha = 0.78f),
                    fontSize = 12.sp,
                    lineHeight = 17.sp
                )
                Spacer(modifier = Modifier.height(10.dp))
                SettingsRowWithIcon(
                    icon = Icons.Default.AccessibilityNew,
                    title = "Rafel Accessibility Service",
                    subtitle = if (isAccessibilityOn) "Active for screen reading & UI Macros" else "Tap to re-enable Accessibility",
                    badgeText = if (isAccessibilityOn) "ACTIVE" else "RECOVERY",
                    isBadgePositive = isAccessibilityOn,
                    onClick = onOpenAccessibility
                )
                HorizontalDivider(color = Color.White.copy(alpha = 0.08f), modifier = Modifier.padding(vertical = 8.dp))
                SettingsRowWithIcon(
                    icon = Icons.Default.BatteryChargingFull,
                    title = "Background Battery Optimization",
                    subtitle = if (isBatteryOptimized) "Unrestricted (reliable background voice)" else "Restricted — tap to exempt Rafel",
                    badgeText = if (isBatteryOptimized) "OPTIMIZED" else "FIX",
                    isBadgePositive = isBatteryOptimized,
                    onClick = onOpenBattery
                )
                HorizontalDivider(color = Color.White.copy(alpha = 0.08f), modifier = Modifier.padding(vertical = 8.dp))
                SettingsRowWithIcon(
                    icon = Icons.Default.AdminPanelSettings,
                    title = "Allow Restricted Settings / Autostart",
                    subtitle = "Opens Android App Info for Rafel",
                    badgeText = "OPEN",
                    isBadgePositive = true,
                    onClick = { PermissionHelper.openAppSettings(context) }
                )
            }
        }

        item { Spacer(modifier = Modifier.height(24.dp)) }
    }

    if (showPinDialog) {
        var pinInput by remember { mutableStateOf("") }
        var pinConfirm by remember { mutableStateOf("") }
        var pinError by remember { mutableStateOf<String?>(null) }

        AlertDialog(
            onDismissRequest = { showPinDialog = false },
            containerColor = Color(0xFF130F1C),
            shape = RoundedCornerShape(20.dp),
            title = { Text(if (hasPin) "Update App Lock PIN" else "Create App Lock PIN", color = Color.White, fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = pinInput,
                        onValueChange = { pinInput = it.filter { c -> c.isDigit() }.take(8); pinError = null },
                        label = { Text("Enter 4–8 digit PIN", color = SettingsAmber) },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = SettingsGold,
                            unfocusedBorderColor = Color.White.copy(alpha = 0.25f),
                            focusedTextColor = Color.White,
                            unfocusedTextColor = Color.White
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = pinConfirm,
                        onValueChange = { pinConfirm = it.filter { c -> c.isDigit() }.take(8); pinError = null },
                        label = { Text("Confirm PIN", color = SettingsAmber) },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = SettingsGold,
                            unfocusedBorderColor = Color.White.copy(alpha = 0.25f),
                            focusedTextColor = Color.White,
                            unfocusedTextColor = Color.White
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (pinError != null) {
                        Text(pinError!!, color = StatusRed, fontSize = 12.sp)
                    }
                    if (hasPin) {
                        TextButton(onClick = {
                            SecurityManager.clearPin(context)
                            hasPin = false
                            isAppLockEnabled = false
                            isBiometricEnabled = false
                            showPinDialog = false
                            Toast.makeText(context, "App Lock PIN removed", Toast.LENGTH_SHORT).show()
                        }) {
                            Text("Remove Existing PIN", color = StatusRed, fontSize = 12.sp)
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        when {
                            pinInput.length < 4 -> pinError = "PIN must be at least 4 digits."
                            pinInput != pinConfirm -> pinError = "PINs do not match."
                            SecurityManager.setPin(context, pinInput) -> {
                                hasPin = true
                                isAppLockEnabled = true
                                showPinDialog = false
                                Toast.makeText(context, "App Lock PIN saved", Toast.LENGTH_SHORT).show()
                            }
                            else -> pinError = "Invalid PIN."
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = SettingsGold, contentColor = Color.Black)
                ) {
                    Text("Save PIN", fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showPinDialog = false }) {
                    Text("Cancel", color = Color.White.copy(alpha = 0.7f))
                }
            }
        )
    }

    if (showAddSosDialog) {
        var name by remember { mutableStateOf("") }
        var phone by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showAddSosDialog = false },
            containerColor = Color(0xFF130F1C),
            shape = RoundedCornerShape(20.dp),
            title = { Text("Add Trusted SOS Contact", color = Color.White, fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it },
                        label = { Text("Contact Name", color = SettingsAmber) },
                        singleLine = true,
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = SettingsGold,
                            unfocusedBorderColor = Color.White.copy(alpha = 0.25f),
                            focusedTextColor = Color.White,
                            unfocusedTextColor = Color.White
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = phone,
                        onValueChange = { phone = it },
                        label = { Text("Phone Number", color = SettingsAmber) },
                        singleLine = true,
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = SettingsGold,
                            unfocusedBorderColor = Color.White.copy(alpha = 0.25f),
                            focusedTextColor = Color.White,
                            unfocusedTextColor = Color.White
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (SosManager.addTrustedContact(context, name, phone)) {
                            sosContacts = SosManager.getTrustedContacts(context)
                            showAddSosDialog = false
                        } else {
                            Toast.makeText(context, "Enter a valid name and phone number.", Toast.LENGTH_SHORT).show()
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = SettingsGold, contentColor = Color.Black)
                ) {
                    Text("Add", fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showAddSosDialog = false }) {
                    Text("Cancel", color = Color.White.copy(alpha = 0.7f))
                }
            }
        )
    }

    if (showTestSosConfirm) {
        AlertDialog(
            onDismissRequest = { showTestSosConfirm = false },
            containerColor = Color(0xFF130F1C),
            shape = RoundedCornerShape(20.dp),
            title = { Text("Confirm Emergency SOS Test", color = StatusRed, fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    text = "This will dispatch your SOS alert to ${sosContacts.size} trusted contact(s) (or open the SMS composer if SMS permission is off).",
                    color = Color.White.copy(alpha = 0.8f),
                    fontSize = 13.sp
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showTestSosConfirm = false
                        val res = SosManager.triggerSos(context)
                        Toast.makeText(context, res.take(120), Toast.LENGTH_LONG).show()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = StatusRed, contentColor = Color.White)
                ) {
                    Text("Trigger SOS", fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showTestSosConfirm = false }) {
                    Text("Cancel", color = Color.White.copy(alpha = 0.7f))
                }
            }
        )
    }
}
