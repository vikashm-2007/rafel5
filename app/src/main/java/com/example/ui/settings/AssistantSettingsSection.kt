package com.example.ui.settings

import android.content.Context
import android.speech.tts.TextToSpeech
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.RafelForegroundService
import com.example.memory.UserRuleManager
import com.example.voice.VoiceConfig
import kotlinx.coroutines.launch
import java.util.Locale

@Composable
internal fun AssistantSettingsSection(
    geminiKey: String,
    isMicMuted: Boolean,
    onToggleMic: () -> Unit,
    onOpenApiKeyDialog: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val proactivePrefs = remember { context.getSharedPreferences("rafel_proactive_prefs", Context.MODE_PRIVATE) }
    val ruleManager = remember { UserRuleManager.getInstance(context) }
    val rules by ruleManager.observeAllRules().collectAsState(initial = emptyList())

    var selectedPersona by remember { mutableStateOf(VoiceConfig.getPersonaStyle(context)) }
    var selectedLanguage by remember { mutableStateOf(VoiceConfig.getPreferredLanguage(context)) }
    var selectedVoice by remember { mutableStateOf(VoiceConfig.getSelectedGeminiVoice(context)) }
    var isBargeInEnabled by remember { mutableStateOf(VoiceConfig.isBargeInEnabled(context)) }
    var bargeInSensitivity by remember { mutableStateOf(VoiceConfig.getBargeInSensitivity(context)) }
    var isProactiveEnabled by remember { mutableStateOf(proactivePrefs.getBoolean("proactive_enabled", true)) }
    var showAddRuleDialog by remember { mutableStateOf(false) }
    val trustMap by com.example.tools.ToolTrustPreferences.trustStateFlow.collectAsState()
    LaunchedEffect(Unit) {
        com.example.tools.ToolTrustPreferences.refresh(context)
    }

    // Local TTS strictly for short voice sample preview in Voice Picker
    var ttsReady by remember { mutableStateOf(false) }
    val previewTts = remember {
        var engine: TextToSpeech? = null
        engine = TextToSpeech(context.applicationContext) { status ->
            if (status == TextToSpeech.SUCCESS) {
                engine?.language = Locale("en", "IN")
                ttsReady = true
            }
        }
        engine
    }
    DisposableEffect(Unit) {
        onDispose {
            try {
                previewTts.stop()
                previewTts.shutdown()
            } catch (_: Exception) {}
        }
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp)
            .testTag("settings_section_assistant"),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item { Spacer(modifier = Modifier.height(4.dp)) }

        // Persona & Language
        item {
            SettingsCategoryHeader("PERSONA & LANGUAGE")
            SettingsCard {
                Text("Assistant Persona", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    VoiceConfig.PERSONA_STYLES.take(2).forEach { style ->
                        val active = selectedPersona == style
                        Surface(
                            onClick = {
                                selectedPersona = style
                                VoiceConfig.setPersonaStyle(context, style)
                            },
                            color = if (active) SettingsGold.copy(alpha = 0.22f) else Color.White.copy(alpha = 0.06f),
                            border = BorderStroke(1.dp, if (active) SettingsGold else Color.White.copy(alpha = 0.12f)),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.weight(1f).heightIn(min = 42.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp)) {
                                Text(style, color = if (active) SettingsAmber else Color.White.copy(alpha = 0.85f), fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    VoiceConfig.PERSONA_STYLES.drop(2).forEach { style ->
                        val active = selectedPersona == style
                        Surface(
                            onClick = {
                                selectedPersona = style
                                VoiceConfig.setPersonaStyle(context, style)
                            },
                            color = if (active) SettingsGold.copy(alpha = 0.22f) else Color.White.copy(alpha = 0.06f),
                            border = BorderStroke(1.dp, if (active) SettingsGold else Color.White.copy(alpha = 0.12f)),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.weight(1f).heightIn(min = 42.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp)) {
                                Text(style, color = if (active) SettingsAmber else Color.White.copy(alpha = 0.85f), fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }

                HorizontalDivider(color = Color.White.copy(alpha = 0.08f), modifier = Modifier.padding(vertical = 12.dp))

                Text("Preferred Language", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    VoiceConfig.LANGUAGE_OPTIONS.forEach { lang ->
                        val active = selectedLanguage == lang
                        Surface(
                            onClick = {
                                selectedLanguage = lang
                                VoiceConfig.setPreferredLanguage(context, lang)
                            },
                            color = if (active) SettingsGold.copy(alpha = 0.22f) else Color.White.copy(alpha = 0.06f),
                            border = BorderStroke(1.dp, if (active) SettingsGold else Color.White.copy(alpha = 0.12f)),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.weight(1f).heightIn(min = 42.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 6.dp, vertical = 8.dp)) {
                                Text(lang, color = if (active) SettingsAmber else Color.White.copy(alpha = 0.85f), fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                            }
                        }
                    }
                }
            }
        }

        // Voice Engine: Gemini Voice Picker + Sample Preview + Barge-in
        item {
            SettingsCategoryHeader("VOICE ENGINE & BARGE-IN")
            SettingsCard {
                Text("Gemini Live Voice", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                Text(
                    text = "Applies on next reconnect. Tap play to hear a quick preview.",
                    color = Color.White.copy(alpha = 0.6f),
                    fontSize = 11.5.sp
                )
                Spacer(modifier = Modifier.height(8.dp))

                VoiceConfig.GEMINI_VOICES.forEachIndexed { idx, voice ->
                    val isSelected = selectedVoice.equals(voice.id, ignoreCase = true)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (isSelected) SettingsGold.copy(alpha = 0.14f) else Color.Transparent)
                            .clickable {
                                selectedVoice = voice.id
                                VoiceConfig.setSelectedGeminiVoice(context, voice.id)
                                Toast.makeText(context, "Voice set to ${voice.id}. Reconnecting...", Toast.LENGTH_SHORT).show()
                                RafelForegroundService.activeService?.reconnectSession()
                            }
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(
                            selected = isSelected,
                            onClick = {
                                selectedVoice = voice.id
                                VoiceConfig.setSelectedGeminiVoice(context, voice.id)
                                RafelForegroundService.activeService?.reconnectSession()
                            },
                            colors = RadioButtonDefaults.colors(selectedColor = SettingsGold, unselectedColor = Color.White.copy(alpha = 0.45f))
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(voice.label, color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 13.5.sp)
                            Text(voice.vibe, color = Color.White.copy(alpha = 0.62f), fontSize = 11.5.sp)
                        }
                        IconButton(
                            onClick = {
                                if (ttsReady) {
                                    previewTts.setPitch(
                                        when (voice.id) {
                                            "Sulafat", "Leda" -> 1.12f
                                            "Charon", "Fenrir" -> 0.85f
                                            else -> 1.0f
                                        }
                                    )
                                    previewTts.speak(voice.sampleLine, TextToSpeech.QUEUE_FLUSH, null, "preview_${voice.id}")
                                } else {
                                    Toast.makeText(context, voice.sampleLine, Toast.LENGTH_SHORT).show()
                                }
                            },
                            modifier = Modifier.testTag("voice_preview_${voice.id.lowercase()}")
                        ) {
                            Icon(
                                imageVector = Icons.Default.PlayCircleOutline,
                                contentDescription = "Preview ${voice.label}",
                                tint = SettingsAmber
                            )
                        }
                    }
                    if (idx < VoiceConfig.GEMINI_VOICES.lastIndex) {
                        HorizontalDivider(color = Color.White.copy(alpha = 0.06f))
                    }
                }

                HorizontalDivider(color = Color.White.copy(alpha = 0.10f), modifier = Modifier.padding(vertical = 10.dp))

                SettingsSwitchRow(
                    icon = Icons.Default.RecordVoiceOver,
                    title = "Barge-In (Interrupt AI)",
                    subtitle = if (isBargeInEnabled) "Speak anytime to interrupt Rafel mid-sentence" else "Wait until Rafel finishes speaking",
                    checked = isBargeInEnabled,
                    onCheckedChange = { enabled ->
                        isBargeInEnabled = enabled
                        VoiceConfig.setBargeInEnabled(context, enabled)
                    },
                    switchTestTag = "barge_in_switch"
                )

                if (isBargeInEnabled) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Text("Barge-In Sensitivity", color = Color.White.copy(alpha = 0.75f), fontSize = 12.sp)
                    Spacer(modifier = Modifier.height(6.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        VoiceConfig.BARGE_IN_SENSITIVITIES.forEach { level ->
                            val active = bargeInSensitivity == level
                            Surface(
                                onClick = {
                                    bargeInSensitivity = level
                                    VoiceConfig.setBargeInSensitivity(context, level)
                                },
                                color = if (active) SettingsGold.copy(alpha = 0.22f) else Color.White.copy(alpha = 0.06f),
                                border = BorderStroke(1.dp, if (active) SettingsGold else Color.White.copy(alpha = 0.12f)),
                                shape = RoundedCornerShape(8.dp),
                                modifier = Modifier.weight(1f).heightIn(min = 38.dp)
                            ) {
                                Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(6.dp)) {
                                    Text(level, color = if (active) SettingsAmber else Color.White.copy(alpha = 0.8f), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                                }
                            }
                        }
                    }
                }

                HorizontalDivider(color = Color.White.copy(alpha = 0.08f), modifier = Modifier.padding(vertical = 10.dp))

                SettingsSwitchRow(
                    icon = if (isMicMuted) Icons.Default.MicOff else Icons.Default.Mic,
                    title = "Microphone Active",
                    subtitle = if (isMicMuted) "Voice capture paused" else "Ready for live speech",
                    checked = !isMicMuted,
                    onCheckedChange = { onToggleMic() }
                )

                HorizontalDivider(color = Color.White.copy(alpha = 0.08f), modifier = Modifier.padding(vertical = 8.dp))

                SettingsSwitchRow(
                    icon = Icons.Default.Forum,
                    title = "Proactive Follow-Ups",
                    subtitle = "Gentle contextual check-ins during active sessions",
                    checked = isProactiveEnabled,
                    onCheckedChange = { enabled ->
                        isProactiveEnabled = enabled
                        proactivePrefs.edit().putBoolean("proactive_enabled", enabled).apply()
                    }
                )
            }
        }

        // Custom User Rules CRUD
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                SettingsCategoryHeader("CUSTOM USER RULES (${rules.size})")
                TextButton(
                    onClick = { showAddRuleDialog = true },
                    modifier = Modifier.testTag("add_custom_rule_button")
                ) {
                    Icon(Icons.Default.Add, contentDescription = "Add Rule", tint = SettingsGold, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Add Rule", color = SettingsGold, fontWeight = FontWeight.Bold, fontSize = 12.5.sp)
                }
            }
            SettingsCard {
                if (rules.isEmpty()) {
                    Text(
                        text = "No custom rules yet. Tap 'Add Rule' or say \"Ab se hamesha chhote jawab do\" or \"Mujhe Sir bulao\".",
                        color = Color.White.copy(alpha = 0.65f),
                        fontSize = 12.5.sp,
                        lineHeight = 18.sp
                    )
                } else {
                    rules.forEachIndexed { idx, rule ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Switch(
                                checked = rule.isActive,
                                onCheckedChange = { active ->
                                    scope.launch { ruleManager.setRuleActive(rule.id, active) }
                                },
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = Color.Black,
                                    checkedTrackColor = SettingsGold,
                                    uncheckedTrackColor = Color.White.copy(alpha = 0.15f)
                                )
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = rule.ruleText,
                                    color = if (rule.isActive) Color.White else Color.White.copy(alpha = 0.45f),
                                    fontSize = 13.5.sp,
                                    fontWeight = FontWeight.Medium
                                )
                                Text(
                                    text = "#${rule.id} • ${rule.category}",
                                    color = SettingsAmber.copy(alpha = 0.7f),
                                    fontSize = 11.sp
                                )
                            }
                            IconButton(
                                onClick = {
                                    scope.launch { ruleManager.deleteRuleById(rule.id) }
                                }
                            ) {
                                Icon(Icons.Default.DeleteOutline, contentDescription = "Delete Rule", tint = Color(0xFFFF8A80))
                            }
                        }
                        if (idx < rules.lastIndex) {
                            HorizontalDivider(color = Color.White.copy(alpha = 0.06f))
                        }
                    }
                }
            }
        }

        // Tool Trust & Auto-Allow Controls
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                SettingsCategoryHeader("TOOL TRUST & AUTO-ALLOW")
                TextButton(
                    onClick = {
                        com.example.tools.ToolTrustPreferences.resetAll(context)
                        Toast.makeText(context, "Sabhi sensitive actions ab confirmation maangenge", Toast.LENGTH_SHORT).show()
                    },
                    modifier = Modifier.testTag("reset_tool_trust_button")
                ) {
                    Text("Reset All", color = SettingsGold, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                }
            }
            SettingsCard {
                Text(
                    text = "By default, Rafel asks confirmation before placing calls or sending messages. Enable per-tool Always Allow only for actions you want hands-free (Emergency SOS is always protected).",
                    color = Color.White.copy(alpha = 0.68f),
                    fontSize = 12.sp,
                    lineHeight = 17.sp
                )
                Spacer(modifier = Modifier.height(10.dp))
                com.example.tools.TrustableToolAction.entries.forEachIndexed { idx, action ->
                    val isAllowed = trustMap[action] == true
                    val icon = when (action) {
                        com.example.tools.TrustableToolAction.PHONE_CALL -> Icons.Default.Call
                        com.example.tools.TrustableToolAction.SEND_SMS -> Icons.Default.Sms
                        com.example.tools.TrustableToolAction.WHATSAPP_MESSAGE -> Icons.Default.Chat
                    }
                    SettingsSwitchRow(
                        icon = icon,
                        title = action.displayTitle,
                        subtitle = action.subtitle,
                        checked = isAllowed,
                        onCheckedChange = { enabled ->
                            com.example.tools.ToolTrustPreferences.setAutoAllowed(context, action, enabled)
                        },
                        switchTestTag = "trust_toggle_${action.prefKey}"
                    )
                    if (idx < com.example.tools.TrustableToolAction.entries.lastIndex) {
                        HorizontalDivider(color = Color.White.copy(alpha = 0.07f), modifier = Modifier.padding(vertical = 8.dp))
                    }
                }
            }
        }

        // AI Model Router
        item {
            SettingsCategoryHeader("AI ENGINE & AUTO-ROUTER")
            UniversalAiRouterSettingsCard(
                geminiKey = geminiKey,
                onOpenApiKeyDialog = onOpenApiKeyDialog
            )
        }

        item { Spacer(modifier = Modifier.height(24.dp)) }
    }

    if (showAddRuleDialog) {
        var ruleInput by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showAddRuleDialog = false },
            containerColor = Color(0xFF130F1C),
            shape = RoundedCornerShape(20.dp),
            title = { Text("Add Custom Rule", color = Color.White, fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Rafel will follow this rule in voice & chat replies (never overrides safety or Android permissions).",
                        color = Color.White.copy(alpha = 0.65f),
                        fontSize = 12.sp
                    )
                    OutlinedTextField(
                        value = ruleInput,
                        onValueChange = { ruleInput = it },
                        placeholder = { Text("e.g. Hamesha chhote jawab do / Call me Boss", color = Color.White.copy(alpha = 0.35f)) },
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = SettingsGold,
                            unfocusedBorderColor = Color.White.copy(alpha = 0.25f),
                            focusedTextColor = Color.White,
                            unfocusedTextColor = Color.White
                        ),
                        modifier = Modifier.fillMaxWidth().testTag("custom_rule_input")
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val trimmed = ruleInput.trim()
                        if (trimmed.isNotBlank()) {
                            scope.launch {
                                ruleManager.saveRule(trimmed)
                                showAddRuleDialog = false
                            }
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = SettingsGold, contentColor = Color.Black)
                ) {
                    Text("Save Rule", fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showAddRuleDialog = false }) {
                    Text("Cancel", color = Color.White.copy(alpha = 0.7f))
                }
            }
        )
    }
}
