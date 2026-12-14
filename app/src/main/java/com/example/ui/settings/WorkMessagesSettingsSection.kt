package com.example.ui.settings

import android.Manifest
import android.content.pm.PackageManager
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.example.RafelForegroundService
import com.example.memory.RafelMemoryDatabase
import com.example.messaging.AutoReplyManager
import com.example.messaging.AutoReplyMode
import com.example.messaging.MessagingHub
import com.example.tools.BuiltinMacros
import com.example.tools.MacroEngine
import com.example.tools.ReminderScheduler
import com.example.voice.VoiceConfig
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
internal fun WorkMessagesSettingsSection(
    isNotifAccessOn: Boolean,
    onOpenNotifications: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val autoReplyManager = remember { AutoReplyManager(context) }
    val reminderScheduler = remember { ReminderScheduler(context) }
    val macroEngine = remember { MacroEngine(context = context) }
    val db = remember { RafelMemoryDatabase.getInstance(context) }

    val replyLogs by autoReplyManager.observeReplyLogs(20).collectAsState(initial = emptyList())
    val scheduledTasks by db.memoryDao().observeScheduledTasks().collectAsState(initial = emptyList())
    val builtinMacros = remember { BuiltinMacros.loadFromAssets(context) }

    var showMessagingDialog by remember { mutableStateOf(false) }
    var showAddTaskDialog by remember { mutableStateOf(false) }
    var groupDigestResult by remember { mutableStateOf<String?>(null) }

    var autoReplyMode by remember { mutableStateOf(autoReplyManager.getMode()) }
    var customTemplate by remember { mutableStateOf(autoReplyManager.getCustomTemplate()) }
    var skipGroups by remember { mutableStateOf(autoReplyManager.isSkipGroupsEnabled()) }
    var isDrivingModeEnabled by remember { mutableStateOf(VoiceConfig.isDrivingModeEnabled(context)) }
    var isWhatsAppAutoSendEnabled by remember { mutableStateOf(VoiceConfig.isWhatsAppAutoSendEnabled(context)) }
    val isAccessibilityServiceOn = com.example.accessibility.RafelAccessibilityService.instance != null
    var hasPhoneState by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED
        )
    }

    val phoneStateLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        hasPhoneState = results[Manifest.permission.READ_PHONE_STATE] == true
        RafelForegroundService.activeService?.refreshCallMonitoring()
    }

    val timeFmt = remember { SimpleDateFormat("dd MMM, hh:mm a", Locale.getDefault()) }

    if (showMessagingDialog) {
        MessagingSettingsDialog(onDismiss = { showMessagingDialog = false })
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp)
            .testTag("settings_section_work_messages"),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item { Spacer(modifier = Modifier.height(4.dp)) }

        item {
            SettingsCategoryHeader("MESSAGES, WHATSAPP & EMAIL")
            SettingsCard {
                SettingsRowWithIcon(
                    icon = Icons.Default.NotificationsActive,
                    title = "Notification Listener",
                    subtitle = "Required for reading messages, auto-reply & group digest",
                    badgeText = if (isNotifAccessOn) "ON" else "OFF",
                    isBadgePositive = isNotifAccessOn,
                    onClick = onOpenNotifications
                )

                HorizontalDivider(color = Color.White.copy(alpha = 0.08f), modifier = Modifier.padding(vertical = 8.dp))

                SettingsRowWithIcon(
                    icon = Icons.Default.Chat,
                    title = "Messaging & Notification Apps",
                    subtitle = "Configure WhatsApp, Instagram, Telegram, SMS & Gmail alerts",
                    badgeText = "CONFIGURE",
                    isBadgePositive = true,
                    onClick = { showMessagingDialog = true }
                )

                HorizontalDivider(color = Color.White.copy(alpha = 0.08f), modifier = Modifier.padding(vertical = 8.dp))

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                        Text(
                            text = "Auto-Send WhatsApp via Accessibility",
                            color = Color.White,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 14.sp
                        )
                        Text(
                            text = if (isAccessibilityServiceOn) {
                                "Verifies draft in WhatsApp and taps Send automatically on your command"
                            } else {
                                "Requires Rafel Accessibility Service ON in System & Security"
                            },
                            color = Color.White.copy(alpha = 0.65f),
                            fontSize = 11.sp,
                            lineHeight = 15.sp
                        )
                    }
                    Switch(
                        checked = isWhatsAppAutoSendEnabled && isAccessibilityServiceOn,
                        onCheckedChange = { checked ->
                            if (checked && !isAccessibilityServiceOn) {
                                Toast.makeText(
                                    context,
                                    "Turn ON Rafel Accessibility Service first in System & Security",
                                    Toast.LENGTH_SHORT
                                ).show()
                                VoiceConfig.setWhatsAppAutoSendEnabled(context, false)
                                isWhatsAppAutoSendEnabled = false
                            } else {
                                isWhatsAppAutoSendEnabled = checked
                                VoiceConfig.setWhatsAppAutoSendEnabled(context, checked)
                            }
                        },
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = Color.Black,
                            checkedTrackColor = SettingsGold
                        ),
                        modifier = Modifier.testTag("toggle_whatsapp_auto_send")
                    )
                }

                HorizontalDivider(color = Color.White.copy(alpha = 0.08f), modifier = Modifier.padding(vertical = 8.dp))

                SettingsRowWithIcon(
                    icon = Icons.Default.Groups,
                    title = "WhatsApp Group Summary Report",
                    subtitle = "Digest recent active group messages into key highlights",
                    badgeText = "DIGEST",
                    isBadgePositive = isNotifAccessOn,
                    onClick = {
                        scope.launch {
                            groupDigestResult = MessagingHub(context).summarizeGroupMessages(null)
                        }
                    }
                )

                if (!groupDigestResult.isNullOrBlank()) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Surface(
                        color = Color.Black.copy(alpha = 0.35f),
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, SettingsGold.copy(alpha = 0.3f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = groupDigestResult.orEmpty(),
                            color = Color.White.copy(alpha = 0.85f),
                            fontSize = 12.sp,
                            lineHeight = 17.sp,
                            modifier = Modifier.padding(10.dp)
                        )
                    }
                }
            }
        }

        item {
            SettingsCategoryHeader("WHATSAPP AUTO-REPLY ENGINE")
            SettingsCard {
                Text("Auto-Reply Mode", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    AutoReplyMode.entries.forEach { mode ->
                        val active = autoReplyMode == mode
                        Surface(
                            onClick = {
                                autoReplyMode = mode
                                autoReplyManager.setMode(mode)
                                Toast.makeText(context, "Auto-Reply: ${mode.displayName}", Toast.LENGTH_SHORT).show()
                            },
                            color = if (active) SettingsGold.copy(alpha = 0.22f) else Color.White.copy(alpha = 0.06f),
                            border = BorderStroke(1.dp, if (active) SettingsGold else Color.White.copy(alpha = 0.12f)),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.weight(1f).heightIn(min = 40.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(4.dp)) {
                                Text(
                                    text = mode.id.replaceFirstChar { it.uppercase() },
                                    color = if (active) SettingsAmber else Color.White.copy(alpha = 0.85f),
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1
                                )
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                OutlinedTextField(
                    value = customTemplate,
                    onValueChange = { customTemplate = it },
                    label = { Text("Custom Auto-Reply Message", color = SettingsAmber, fontSize = 12.sp) },
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = SettingsGold,
                        unfocusedBorderColor = Color.White.copy(alpha = 0.2f),
                        focusedTextColor = Color.White,
                        unfocusedTextColor = Color.White
                    ),
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    TextButton(
                        onClick = {
                            autoReplyManager.setCustomTemplate(customTemplate)
                            Toast.makeText(context, "Auto-reply template saved", Toast.LENGTH_SHORT).show()
                        }
                    ) {
                        Text("Save Template", color = SettingsGold, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                    }
                }

                SettingsSwitchRow(
                    icon = Icons.Default.GroupOff,
                    title = "Skip Group Chats",
                    subtitle = "Prevent auto-replying inside noisy WhatsApp groups",
                    checked = skipGroups,
                    onCheckedChange = {
                        skipGroups = it
                        autoReplyManager.setSkipGroupsEnabled(it)
                    }
                )

                if (replyLogs.isNotEmpty()) {
                    HorizontalDivider(color = Color.White.copy(alpha = 0.08f), modifier = Modifier.padding(vertical = 8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("RECENT AUTO-REPLIES (${replyLogs.size})", color = SettingsGold, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        TextButton(onClick = { scope.launch { autoReplyManager.clearReplyLogs() } }) {
                            Text("Clear", color = Color(0xFFFF8A80), fontSize = 11.5.sp)
                        }
                    }
                    replyLogs.take(5).forEach { entry ->
                        Text(
                            text = "• ${entry.senderName} (${entry.platform}) — ${entry.replyMode} • ${timeFmt.format(Date(entry.repliedAt))}",
                            color = Color.White.copy(alpha = 0.72f),
                            fontSize = 11.5.sp,
                            modifier = Modifier.padding(vertical = 2.dp)
                        )
                    }
                }
            }
        }

        item {
            SettingsCategoryHeader("DRIVING & INCOMING CALLS")
            SettingsCard {
                SettingsSwitchRow(
                    icon = Icons.Default.DirectionsCar,
                    title = "Driving / Bike Mode",
                    subtitle = if (isDrivingModeEnabled) "Active: Auto-reads incoming messages & calls hands-free" else "Off: Tap to enable hands-free readouts",
                    checked = isDrivingModeEnabled,
                    onCheckedChange = { enabled ->
                        isDrivingModeEnabled = enabled
                        VoiceConfig.setDrivingModeEnabled(context, enabled)
                        RafelForegroundService.activeService?.updateForegroundServiceTypes()
                    },
                    switchTestTag = "driving_mode_switch"
                )
                HorizontalDivider(color = Color.White.copy(alpha = 0.08f), modifier = Modifier.padding(vertical = 8.dp))
                SettingsRowWithIcon(
                    icon = Icons.Default.PhoneInTalk,
                    title = "Incoming Call Announcer",
                    subtitle = "Announces caller name and supports voice silence/decline/reply",
                    badgeText = if (hasPhoneState) "ACTIVE" else "ENABLE",
                    isBadgePositive = hasPhoneState,
                    onClick = {
                        val perms = mutableListOf(Manifest.permission.READ_PHONE_STATE)
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                            perms.add(Manifest.permission.ANSWER_PHONE_CALLS)
                        }
                        phoneStateLauncher.launch(perms.toTypedArray())
                    }
                )
            }
        }

        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                SettingsCategoryHeader("SCHEDULED TASKS (${scheduledTasks.size})")
                TextButton(
                    onClick = { showAddTaskDialog = true },
                    modifier = Modifier.testTag("add_scheduled_task_button")
                ) {
                    Icon(Icons.Default.AddAlarm, contentDescription = "Add Scheduled Task", tint = SettingsGold, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Add Task", color = SettingsGold, fontWeight = FontWeight.Bold, fontSize = 12.5.sp)
                }
            }
            SettingsCard {
                if (scheduledTasks.isEmpty()) {
                    Text(
                        text = "No recurring tasks scheduled. Example: \"Roz subah 8 baje daily briefing sunao\".",
                        color = Color.White.copy(alpha = 0.65f),
                        fontSize = 12.5.sp
                    )
                } else {
                    scheduledTasks.forEachIndexed { idx, task ->
                        val timeLabel = String.format(Locale.US, "%02d:%02d", task.hour, task.minute)
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Switch(
                                checked = task.isEnabled,
                                onCheckedChange = { enabled ->
                                    scope.launch { reminderScheduler.toggleScheduledTask(task.id, enabled) }
                                },
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = Color.Black,
                                    checkedTrackColor = SettingsGold,
                                    uncheckedTrackColor = Color.White.copy(alpha = 0.15f)
                                )
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(task.title, color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 13.5.sp)
                                Text(
                                    text = "$timeLabel • ${if (task.isDaily) "Daily" else "One-time"} • ${task.actionType}",
                                    color = SettingsAmber.copy(alpha = 0.78f),
                                    fontSize = 11.5.sp
                                )
                            }
                            IconButton(
                                onClick = { scope.launch { reminderScheduler.deleteScheduledTask(task.id) } }
                            ) {
                                Icon(Icons.Default.DeleteOutline, contentDescription = "Delete Task", tint = Color(0xFFFF8A80))
                            }
                        }
                        if (idx < scheduledTasks.lastIndex) {
                            HorizontalDivider(color = Color.White.copy(alpha = 0.06f))
                        }
                    }
                }
            }
        }

        item {
            SettingsCategoryHeader("UI MACROS & PLAYBOOKS (${builtinMacros.size})")
            SettingsCard {
                builtinMacros.forEachIndexed { idx, macro ->
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(macro.name, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                            Text(
                                text = "${macro.description} (${macro.steps.size} steps)",
                                color = Color.White.copy(alpha = 0.65f),
                                fontSize = 11.5.sp
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        OutlinedButton(
                            onClick = {
                                scope.launch {
                                    val res = macroEngine.runPlaybook(macro)
                                    Toast.makeText(context, res.message.take(100), Toast.LENGTH_LONG).show()
                                }
                            },
                            border = BorderStroke(1.dp, SettingsGold.copy(alpha = 0.55f)),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = SettingsAmber),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                            shape = RoundedCornerShape(10.dp)
                        ) {
                            Text("Run", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                    if (idx < builtinMacros.lastIndex) {
                        HorizontalDivider(color = Color.White.copy(alpha = 0.06f))
                    }
                }
            }
        }

        item { Spacer(modifier = Modifier.height(24.dp)) }
    }

    if (showAddTaskDialog) {
        var title by remember { mutableStateOf("Daily Morning Briefing") }
        var hourText by remember { mutableStateOf("8") }
        var minuteText by remember { mutableStateOf("0") }
        var actionType by remember { mutableStateOf("briefing") }

        AlertDialog(
            onDismissRequest = { showAddTaskDialog = false },
            containerColor = Color(0xFF130F1C),
            shape = RoundedCornerShape(20.dp),
            title = { Text("Schedule Daily Task", color = Color.White, fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = title,
                        onValueChange = { title = it },
                        label = { Text("Task Title", color = SettingsAmber) },
                        singleLine = true,
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = SettingsGold,
                            unfocusedBorderColor = Color.White.copy(alpha = 0.2f),
                            focusedTextColor = Color.White,
                            unfocusedTextColor = Color.White
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = hourText,
                            onValueChange = { hourText = it.filter { c -> c.isDigit() }.take(2) },
                            label = { Text("Hour (0-23)", color = SettingsAmber) },
                            singleLine = true,
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = SettingsGold,
                                unfocusedBorderColor = Color.White.copy(alpha = 0.2f),
                                focusedTextColor = Color.White,
                                unfocusedTextColor = Color.White
                            ),
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = minuteText,
                            onValueChange = { minuteText = it.filter { c -> c.isDigit() }.take(2) },
                            label = { Text("Min (0-59)", color = SettingsAmber) },
                            singleLine = true,
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = SettingsGold,
                                unfocusedBorderColor = Color.White.copy(alpha = 0.2f),
                                focusedTextColor = Color.White,
                                unfocusedTextColor = Color.White
                            ),
                            modifier = Modifier.weight(1f)
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("briefing", "reminder", "speak").forEach { type ->
                            val selected = actionType == type
                            Surface(
                                onClick = { actionType = type },
                                color = if (selected) SettingsGold.copy(alpha = 0.22f) else Color.White.copy(alpha = 0.06f),
                                border = BorderStroke(1.dp, if (selected) SettingsGold else Color.White.copy(alpha = 0.12f)),
                                shape = RoundedCornerShape(8.dp),
                                modifier = Modifier.weight(1f)
                            ) {
                                Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(8.dp)) {
                                    Text(type.replaceFirstChar { it.uppercase() }, color = if (selected) SettingsAmber else Color.White, fontSize = 11.5.sp)
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val h = hourText.toIntOrNull()?.coerceIn(0, 23) ?: 8
                        val m = minuteText.toIntOrNull()?.coerceIn(0, 59) ?: 0
                        scope.launch {
                            reminderScheduler.scheduleRecurringTask(
                                title = title.ifBlank { "Daily Briefing" },
                                hour = h,
                                minute = m,
                                actionType = actionType,
                                isDaily = true
                            )
                            showAddTaskDialog = false
                            Toast.makeText(context, "Daily task scheduled for %02d:%02d".format(h, m), Toast.LENGTH_SHORT).show()
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = SettingsGold, contentColor = Color.Black)
                ) {
                    Text("Save", fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showAddTaskDialog = false }) {
                    Text("Cancel", color = Color.White.copy(alpha = 0.7f))
                }
            }
        )
    }
}
