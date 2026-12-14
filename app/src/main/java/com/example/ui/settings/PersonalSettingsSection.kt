package com.example.ui.settings

import android.widget.Toast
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
import com.example.RafelForegroundService
import com.example.tools.MusicVibe
import com.example.ui.browser.BrowserActivity
import com.example.voice.VoiceConfig

@Composable
internal fun PersonalSettingsSection(
    geminiKey: String,
    onOpenApiKeyDialog: () -> Unit,
    onOpenComposioHub: () -> Unit = {}
) {
    val context = LocalContext.current
    var userName by remember { mutableStateOf(VoiceConfig.getUserName(context)) }
    var preferredMusicApp by remember { mutableStateOf(VoiceConfig.getPreferredMusicApp(context)) }
    var preferredMusicVibe by remember { mutableStateOf(VoiceConfig.getPreferredMusicVibe(context)) }
    var isSearchGrounding by remember { mutableStateOf(VoiceConfig.isGoogleSearchGroundingEnabled(context)) }
    var isMapsEnabled by remember { mutableStateOf(VoiceConfig.isMapsIntegrationEnabled(context)) }
    var isMiniBrowserEnabled by remember { mutableStateOf(VoiceConfig.isInAppBrowserEnabled(context)) }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp)
            .testTag("settings_section_personal"),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item { Spacer(modifier = Modifier.height(4.dp)) }

        item {
            SettingsCategoryHeader("YOUR PROFILE")
            SettingsCard {
                Text("Display Name (for Greeting & Voice)", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                Spacer(modifier = Modifier.height(8.dp))
                OutlinedTextField(
                    value = userName,
                    onValueChange = { userName = it },
                    placeholder = { Text("Enter your name...", color = Color.White.copy(alpha = 0.35f)) },
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = SettingsGold,
                        unfocusedBorderColor = Color.White.copy(alpha = 0.2f),
                        focusedTextColor = Color.White,
                        unfocusedTextColor = Color.White
                    ),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth().testTag("personal_user_name_input")
                )
                Spacer(modifier = Modifier.height(8.dp))
                Button(
                    onClick = {
                        VoiceConfig.setUserName(context, userName)
                        Toast.makeText(context, "Saved! Rafel will greet you as ${userName.ifBlank { "Friend" }}.", Toast.LENGTH_SHORT).show()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = SettingsGold, contentColor = Color.Black),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.align(Alignment.End)
                ) {
                    Text("Save Name", fontWeight = FontWeight.Bold, fontSize = 12.5.sp)
                }
            }
        }

        item {
            SettingsCategoryHeader("MUSIC VIBES PREFERENCES")
            SettingsCard {
                Text("Preferred Music App", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    VoiceConfig.MUSIC_APPS.forEach { app ->
                        val active = preferredMusicApp == app
                        Surface(
                            onClick = {
                                preferredMusicApp = app
                                VoiceConfig.setPreferredMusicApp(context, app)
                            },
                            color = if (active) SettingsGold.copy(alpha = 0.22f) else Color.White.copy(alpha = 0.06f),
                            border = BorderStroke(1.dp, if (active) SettingsGold else Color.White.copy(alpha = 0.12f)),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.weight(1f).heightIn(min = 40.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(4.dp)) {
                                Text(app, color = if (active) SettingsAmber else Color.White.copy(alpha = 0.85f), fontSize = 11.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                            }
                        }
                    }
                }

                HorizontalDivider(color = Color.White.copy(alpha = 0.08f), modifier = Modifier.padding(vertical = 10.dp))

                Text("Default Favourite Vibe", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                Spacer(modifier = Modifier.height(8.dp))
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    MusicVibe.entries.filter { it != MusicVibe.FAVOURITE }.chunked(3).forEach { rowVibes ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            rowVibes.forEach { vibe ->
                                val active = preferredMusicVibe.equals(vibe.displayName, ignoreCase = true)
                                Surface(
                                    onClick = {
                                        preferredMusicVibe = vibe.displayName
                                        VoiceConfig.setPreferredMusicVibe(context, vibe.displayName)
                                    },
                                    color = if (active) SettingsGold.copy(alpha = 0.22f) else Color.White.copy(alpha = 0.06f),
                                    border = BorderStroke(1.dp, if (active) SettingsGold else Color.White.copy(alpha = 0.12f)),
                                    shape = RoundedCornerShape(10.dp),
                                    modifier = Modifier.weight(1f).heightIn(min = 38.dp)
                                ) {
                                    Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(6.dp)) {
                                        Text(vibe.displayName, color = if (active) SettingsAmber else Color.White, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        item {
            SettingsCategoryHeader("API KEY & INTEGRATIONS")
            SettingsCard {
                SettingsRowWithIcon(
                    icon = Icons.Default.VpnKey,
                    title = "Gemini API Key",
                    subtitle = if (geminiKey.isNotBlank()) "Key configured securely in Android Keystore" else "Tap to add your Gemini API key",
                    badgeText = if (geminiKey.isNotBlank()) "SAVED" else "ADD KEY",
                    isBadgePositive = geminiKey.isNotBlank(),
                    onClick = onOpenApiKeyDialog
                )

                HorizontalDivider(color = Color.White.copy(alpha = 0.08f), modifier = Modifier.padding(vertical = 8.dp))

                val composioManager = remember { com.example.composio.ComposioManager.getInstance(context) }
                val composioState by composioManager.state.collectAsState()
                SettingsRowWithIcon(
                    icon = Icons.Default.Hub,
                    title = "Composio Connected Apps",
                    subtitle = "Scan phone & link YouTube, WhatsApp, Instagram, Gmail & more",
                    badgeText = if (composioState.connectedApps.isNotEmpty()) "${composioState.connectedApps.size} ACTIVE" else "OPEN HUB",
                    isBadgePositive = composioState.connectedApps.isNotEmpty(),
                    onClick = onOpenComposioHub,
                    modifier = Modifier.testTag("personal_composio_hub_row")
                )

                HorizontalDivider(color = Color.White.copy(alpha = 0.08f), modifier = Modifier.padding(vertical = 8.dp))

                SettingsSwitchRow(
                    icon = Icons.Default.Public,
                    title = "Google Search Grounding",
                    subtitle = "Live news, weather, cricket scores & factual web search",
                    checked = isSearchGrounding,
                    onCheckedChange = { enabled ->
                        isSearchGrounding = enabled
                        VoiceConfig.setGoogleSearchGroundingEnabled(context, enabled)
                        RafelForegroundService.activeService?.reconnectSession()
                    }
                )

                HorizontalDivider(color = Color.White.copy(alpha = 0.08f), modifier = Modifier.padding(vertical = 8.dp))

                SettingsSwitchRow(
                    icon = Icons.Default.Map,
                    title = "Google Maps Navigation",
                    subtitle = "Launch turn-by-turn directions from voice or chat",
                    checked = isMapsEnabled,
                    onCheckedChange = { enabled ->
                        isMapsEnabled = enabled
                        VoiceConfig.setMapsIntegrationEnabled(context, enabled)
                    }
                )

                HorizontalDivider(color = Color.White.copy(alpha = 0.08f), modifier = Modifier.padding(vertical = 8.dp))

                SettingsSwitchRow(
                    icon = Icons.Default.Language,
                    title = "In-App Mini Browser",
                    subtitle = "Open web links inside Rafel's secure Dark/Gold mini-browser",
                    checked = isMiniBrowserEnabled,
                    onCheckedChange = { enabled ->
                        isMiniBrowserEnabled = enabled
                        VoiceConfig.setInAppBrowserEnabled(context, enabled)
                    }
                )

                Spacer(modifier = Modifier.height(8.dp))

                OutlinedButton(
                    onClick = { BrowserActivity.launch(context, "https://www.google.com") },
                    border = BorderStroke(1.dp, SettingsGold.copy(alpha = 0.55f)),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = SettingsAmber),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth().testTag("launch_mini_browser_button")
                ) {
                    Icon(Icons.Default.OpenInBrowser, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Open Rafel Mini Browser", fontWeight = FontWeight.Bold, fontSize = 12.5.sp)
                }
            }
        }

        item { Spacer(modifier = Modifier.height(24.dp)) }
    }
}
