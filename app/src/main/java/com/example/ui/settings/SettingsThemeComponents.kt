package com.example.ui.settings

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
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.util.PermissionItem
import kotlinx.coroutines.launch

internal val SettingsBg = Color(0xFF07060A)
internal val SettingsGold = Color(0xFFFFB300)
internal val SettingsAmber = Color(0xFFFFD54F)
internal val SettingsCardBg = Color(0xFF130F1C).copy(alpha = 0.85f)
internal val SettingsBorder = Color(0xFFFFB300).copy(alpha = 0.2f)
internal val StatusGreen = Color(0xFF00E676)
internal val StatusOrange = Color(0xFFFF9100)
internal val StatusRed = Color(0xFFFF5252)

@Composable
internal fun SettingsCategoryHeader(text: String) {
    Text(
        text = text,
        color = SettingsGold,
        fontSize = 12.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = 1.2.sp,
        modifier = Modifier.padding(vertical = 4.dp, horizontal = 4.dp)
    )
}

@Composable
internal fun SettingsCard(content: @Composable ColumnScope.() -> Unit) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, SettingsBorder, RoundedCornerShape(16.dp)),
        colors = CardDefaults.cardColors(containerColor = SettingsCardBg),
        shape = RoundedCornerShape(16.dp)
    ) {
        Column(modifier = Modifier.padding(14.dp), content = content)
    }
}

@Composable
internal fun SettingsRowWithIcon(
    icon: ImageVector,
    title: String,
    subtitle: String,
    badgeText: String,
    isBadgePositive: Boolean,
    onClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .then(if (onClick != null) Modifier.clickable { onClick() } else Modifier),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(38.dp)
                .clip(CircleShape)
                .background(SettingsGold.copy(alpha = 0.15f)),
            contentAlignment = Alignment.Center
        ) {
            Icon(icon, contentDescription = null, tint = SettingsAmber, modifier = Modifier.size(20.dp))
        }
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 15.sp)
            Text(text = subtitle, color = Color.White.copy(alpha = 0.65f), fontSize = 12.sp)
        }
        Spacer(modifier = Modifier.width(8.dp))
        Surface(
            color = if (isBadgePositive) StatusGreen.copy(alpha = 0.18f) else Color.White.copy(alpha = 0.12f),
            shape = RoundedCornerShape(6.dp)
        ) {
            Text(
                text = badgeText,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                color = if (isBadgePositive) StatusGreen else Color.White.copy(alpha = 0.6f),
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
            )
        }
    }
}

@Composable
internal fun SettingsHubCategoryCard(
    icon: ImageVector,
    title: String,
    subtitle: String,
    badgeText: String,
    onClick: () -> Unit,
    testTag: String
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag(testTag)
            .border(1.dp, SettingsBorder, RoundedCornerShape(16.dp))
            .clickable { onClick() },
        colors = CardDefaults.cardColors(containerColor = SettingsCardBg),
        shape = RoundedCornerShape(16.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 72.dp)
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(SettingsGold.copy(alpha = 0.16f))
                    .border(1.dp, SettingsGold.copy(alpha = 0.4f), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = title,
                    tint = SettingsAmber,
                    modifier = Modifier.size(22.dp)
                )
            }
            Spacer(modifier = Modifier.width(14.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    color = Color.White,
                    fontWeight = FontWeight.Bold,
                    fontSize = 15.5.sp
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    color = Color.White.copy(alpha = 0.68f),
                    fontSize = 12.sp,
                    lineHeight = 16.sp
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            if (badgeText.isNotBlank()) {
                Surface(
                    color = SettingsGold.copy(alpha = 0.16f),
                    shape = RoundedCornerShape(8.dp)
                ) {
                    Text(
                        text = badgeText,
                        color = SettingsAmber,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                    )
                }
                Spacer(modifier = Modifier.width(4.dp))
            }
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = "Open $title",
                tint = SettingsAmber.copy(alpha = 0.8f),
                modifier = Modifier.size(22.dp)
            )
        }
    }
}

@Composable
internal fun SettingsSwitchRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    switchTestTag: String? = null
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(38.dp)
                .clip(CircleShape)
                .background(SettingsGold.copy(alpha = 0.15f)),
            contentAlignment = Alignment.Center
        ) {
            Icon(icon, contentDescription = null, tint = SettingsAmber, modifier = Modifier.size(20.dp))
        }
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 15.sp)
            Text(text = subtitle, color = Color.White.copy(alpha = 0.65f), fontSize = 12.sp)
        }
        Spacer(modifier = Modifier.width(8.dp))
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = Modifier
                .minimumInteractiveComponentSize()
                .then(if (switchTestTag != null) Modifier.testTag(switchTestTag) else Modifier),
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.Black,
                checkedTrackColor = SettingsGold,
                uncheckedTrackColor = Color.White.copy(alpha = 0.15f)
            )
        )
    }
}

@Composable
internal fun PrivacyDashboard(
    permissionsList: List<PermissionItem>,
    onOpenAppSettings: () -> Unit
) {
    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            Spacer(modifier = Modifier.height(4.dp))
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, SettingsBorder, RoundedCornerShape(16.dp)),
                colors = CardDefaults.cardColors(containerColor = SettingsCardBg),
                shape = RoundedCornerShape(16.dp)
            ) {
                Column(modifier = Modifier.padding(18.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.VerifiedUser, contentDescription = null, tint = StatusGreen, modifier = Modifier.size(24.dp))
                        Spacer(modifier = Modifier.width(10.dp))
                        Text("Rafel Privacy Promise", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "• Zero hidden surveillance, background spying, or secret recordings.\n" +
                            "• Microphone audio is only streamed while active conversation is in progress.\n" +
                            "• Sensitive actions (calls, SMS, SOS, file changes) require explicit confirmation.\n" +
                            "• Activity History never stores private SMS or WhatsApp message bodies.\n" +
                            "• You can revoke any permission anytime directly in Android Settings.",
                        fontSize = 13.sp,
                        color = Color.White.copy(alpha = 0.78f),
                        lineHeight = 19.sp
                    )
                    Spacer(modifier = Modifier.height(14.dp))
                    OutlinedButton(
                        onClick = onOpenAppSettings,
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = SettingsAmber),
                        border = BorderStroke(1.dp, SettingsAmber.copy(alpha = 0.5f)),
                        shape = RoundedCornerShape(10.dp)
                    ) {
                        Icon(Icons.Default.Settings, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Open Android App Settings to Revoke Permissions")
                    }
                }
            }
        }

        item {
            Text(
                text = "ACTIVE PERMISSION USAGE",
                color = SettingsGold,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.sp
            )
        }

        items(permissionsList, key = { it.id }) { item ->
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, Color.White.copy(alpha = 0.08f), RoundedCornerShape(12.dp)),
                colors = CardDefaults.cardColors(containerColor = SettingsCardBg),
                shape = RoundedCornerShape(12.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(text = item.name, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                            Spacer(modifier = Modifier.width(8.dp))
                            Surface(
                                color = if (item.isGranted) StatusGreen.copy(alpha = 0.18f) else Color.White.copy(alpha = 0.12f),
                                shape = RoundedCornerShape(4.dp)
                            ) {
                                Text(
                                    text = if (item.isGranted) "ALLOWED" else "DENIED",
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = if (item.isGranted) StatusGreen else Color.White.copy(alpha = 0.5f),
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(3.dp))
                        Text(text = item.description, fontSize = 12.sp, color = Color.White.copy(alpha = 0.65f))
                    }
                }
            }
        }

        item { Spacer(modifier = Modifier.height(24.dp)) }
    }
}

@Composable
internal fun UniversalAiRouterSettingsCard(
    geminiKey: String,
    onOpenApiKeyDialog: () -> Unit
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val modelManager = remember { com.example.ai.router.AIModelManager.getInstance(context) }
    val snapshot by modelManager.telemetrySnapshot.collectAsState()
    val isAutoMode by modelManager.isAutoModeEnabled.collectAsState()
    val requiresKeyReentry by com.example.ai.security.SecureApiKeyStore.requiresKeyReentry.collectAsState()
    val reentryMessage by com.example.ai.security.SecureApiKeyStore.reentryMessage.collectAsState()
    var isProbing by remember { mutableStateOf(false) }
    var probeResults by remember { mutableStateOf<List<com.example.ai.router.ModelEndpointProbeResult>>(emptyList()) }

    SettingsCard {
        if (requiresKeyReentry) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 8.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(Color(0xFF3E1518))
                    .border(1.dp, StatusRed.copy(alpha = 0.6f), RoundedCornerShape(10.dp))
                    .clickable { onOpenApiKeyDialog() }
                    .padding(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Default.Warning, contentDescription = null, tint = Color(0xFFFF8A80), modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = reentryMessage ?: "Secure storage reset ho gaya — kripya Gemini API key dobara daalo.",
                    color = Color.White,
                    fontSize = 11.5.sp,
                    modifier = Modifier.weight(1f)
                )
            }
        }
        SettingsRowWithIcon(
            icon = Icons.Default.Psychology,
            title = "Active Model: ${snapshot.activeLiveModelId.removePrefix("models/")}",
            subtitle = "Text/REST: ${snapshot.activeTextModelId} • Status: ${snapshot.connectionStatus}",
            badgeText = if (!snapshot.isOnline) "OFFLINE" else if (geminiKey.isNotBlank()) "ONLINE" else "KEY NEEDED",
            isBadgePositive = snapshot.isOnline && geminiKey.isNotBlank(),
            onClick = onOpenApiKeyDialog
        )

        HorizontalDivider(color = Color.White.copy(alpha = 0.08f), modifier = Modifier.padding(vertical = 8.dp))

        SettingsSwitchRow(
            icon = Icons.Default.AutoAwesome,
            title = "Automatic Model Router",
            subtitle = if (isAutoMode) {
                "AUTO ON — Selects fastest healthy model & auto-switches on failure"
            } else {
                "AUTO OFF — Uses pinned model unless failover is required"
            },
            checked = isAutoMode,
            onCheckedChange = { enabled -> modelManager.setAutoModeEnabled(enabled) },
            switchTestTag = "auto_model_router_switch"
        )

        HorizontalDivider(color = Color.White.copy(alpha = 0.08f), modifier = Modifier.padding(vertical = 8.dp))

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(Color.Black.copy(alpha = 0.35f))
                .border(1.dp, Color.White.copy(alpha = 0.08f), RoundedCornerShape(10.dp))
                .padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "ROUTER TELEMETRY & HEALTH",
                    color = SettingsGold,
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 0.8.sp
                )
                Text(
                    text = if (snapshot.isOnline) "NETWORK: ONLINE" else "NETWORK: OFFLINE",
                    color = if (snapshot.isOnline) StatusGreen else StatusOrange,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold
                )
            }

            Text(
                text = "• Live Model: ${snapshot.activeLiveModelId.removePrefix("models/")} | Text: ${snapshot.activeTextModelId}\n" +
                    "• WebSocket: ${snapshot.webSocketState} | Setup Complete: ${snapshot.setupComplete}\n" +
                    "• Latency: ${snapshot.recentLatencyMs}ms | Fallbacks: ${snapshot.fallbackEvents.size}",
                color = Color.White.copy(alpha = 0.82f),
                fontSize = 11.sp,
                lineHeight = 15.sp
            )
        }

        if (probeResults.isNotEmpty()) {
            Spacer(modifier = Modifier.height(8.dp))
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color.Black.copy(alpha = 0.45f))
                    .padding(8.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                Text(
                    text = "LIVE ENDPOINT PROBE RESULTS",
                    color = Color(0xFF00E5FF),
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold
                )
                probeResults.forEach { res ->
                    Text(
                        text = "${if (res.isReachable) "✓" else "○"} ${res.modelId.removePrefix("models/")}: ${res.detailMessage} (${res.latencyMs}ms)",
                        color = if (res.isReachable) StatusGreen else Color.White.copy(alpha = 0.7f),
                        fontSize = 10.sp
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedButton(
                onClick = onOpenApiKeyDialog,
                modifier = Modifier.weight(1f),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = SettingsAmber),
                border = BorderStroke(1.dp, SettingsAmber.copy(alpha = 0.5f)),
                shape = RoundedCornerShape(10.dp),
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)
            ) {
                Icon(Icons.Default.VpnKey, contentDescription = null, modifier = Modifier.size(15.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("API Key", fontSize = 12.sp)
            }

            Button(
                onClick = {
                    coroutineScope.launch {
                        isProbing = true
                        try {
                            probeResults = modelManager.probeAllModels(geminiKey)
                        } finally {
                            isProbing = false
                        }
                    }
                },
                enabled = !isProbing,
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF00E5FF)),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier
                    .weight(1.3f)
                    .testTag("probe_models_button"),
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)
            ) {
                Text(
                    text = if (isProbing) "Probing..." else "Verify All Models",
                    color = Color.Black,
                    fontWeight = FontWeight.Bold,
                    fontSize = 12.sp
                )
            }
        }
    }
}
