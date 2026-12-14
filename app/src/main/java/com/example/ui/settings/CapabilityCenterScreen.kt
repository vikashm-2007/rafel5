package com.example.ui.settings

import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PauseCircle
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.WifiOff
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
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
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.capability.CapabilitySettingsTarget
import com.example.capability.CapabilityStatus
import com.example.capability.EvaluatedCapability
import com.example.capability.SelfAwarenessEngine
import com.example.util.PermissionHelper

private enum class CapabilityFilter(
    val label: String,
    val status: CapabilityStatus?,
    val tag: String
) {
    ALL("All", null, "filter_chip_all"),
    AVAILABLE("Available", CapabilityStatus.AVAILABLE, "filter_chip_available"),
    NEEDS_PERMISSION("Needs Permission", CapabilityStatus.NEEDS_PERMISSION, "filter_chip_permission"),
    NEEDS_API_KEY("Needs API Key", CapabilityStatus.NEEDS_API_KEY, "filter_chip_api_key"),
    NEEDS_INTERNET("Needs Internet", CapabilityStatus.NEEDS_INTERNET, "filter_chip_internet"),
    SETUP_REQUIRED("Setup Required", CapabilityStatus.SETUP_REQUIRED, "filter_chip_setup_required"),
    NOT_IMPLEMENTED("Not Implemented", CapabilityStatus.NOT_IMPLEMENTED, "filter_chip_not_implemented"),
    TEMPORARILY_UNAVAILABLE("Temp. Unavailable", CapabilityStatus.TEMPORARILY_UNAVAILABLE, "filter_chip_temporarily_unavailable")
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CapabilityCenterScreen(
    onOpenSettingsTarget: (CapabilitySettingsTarget) -> Unit,
    onOpenApiKeyDialog: () -> Unit,
    onNavigateHomeScreenShare: () -> Unit
) {
    val context = LocalContext.current
    val engine = remember(context) { SelfAwarenessEngine.getInstance(context) }
    val report by engine.report.collectAsState()
    val summary = report.summary
    var activeFilter by remember { mutableStateOf(CapabilityFilter.ALL) }

    LaunchedEffect(Unit) {
        engine.refresh()
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                engine.refresh()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val filteredCapabilities = remember(report, activeFilter) {
        val targetStatus = activeFilter.status
        if (targetStatus == null) {
            report.capabilities
        } else {
            report.capabilities.filter { it.status == targetStatus }
        }
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp)
            .testTag("settings_section_capability_center"),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Spacer(modifier = Modifier.height(4.dp))
            SettingsCategoryHeader("SELF-AWARENESS & LIVE CAPABILITIES")
        }

        // Summary Dashboard Card (all 7 statuses shown separately from shared summary)
        item {
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, SettingsBorder, RoundedCornerShape(16.dp))
                    .testTag("capability_summary_card"),
                colors = CardDefaults.cardColors(containerColor = SettingsCardBg),
                shape = RoundedCornerShape(16.dp)
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "${summary.availableCount} of ${summary.totalCapabilities} Available",
                                color = Color.White,
                                fontWeight = FontWeight.Bold,
                                fontSize = 17.sp
                            )
                            Text(
                                text = buildString {
                                    append("Internet: ${if (report.isInternetAvailable) "Online" else "Offline"} • ")
                                    append("Gemini Key: ${if (report.isGeminiApiKeyConfigured) "Set" else "Missing"}")
                                },
                                color = Color.White.copy(alpha = 0.7f),
                                fontSize = 12.sp
                            )
                        }
                        OutlinedButton(
                            onClick = { engine.refresh() },
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("capability_refresh_button"),
                            border = BorderStroke(1.dp, SettingsGold.copy(alpha = 0.6f)),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = SettingsAmber),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Refresh,
                                contentDescription = "Refresh capabilities",
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Refresh", fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                        }
                    }

                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        maxItemsInEachRow = 3
                    ) {
                        SummaryStatPill(
                            label = "Available",
                            count = summary.availableCount,
                            color = StatusGreen,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("stat_pill_available")
                        )
                        SummaryStatPill(
                            label = "Needs Permission",
                            count = summary.needsPermissionCount,
                            color = SettingsGold,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("stat_pill_needs_permission")
                        )
                        SummaryStatPill(
                            label = "Needs API Key",
                            count = summary.needsApiKeyCount,
                            color = StatusOrange,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("stat_pill_needs_api_key")
                        )
                        SummaryStatPill(
                            label = "Needs Internet",
                            count = summary.needsInternetCount,
                            color = Color(0xFF00E5FF),
                            modifier = Modifier
                                .weight(1f)
                                .testTag("stat_pill_needs_internet")
                        )
                        SummaryStatPill(
                            label = "Setup Required",
                            count = summary.setupRequiredCount,
                            color = Color(0xFFFFAB40),
                            modifier = Modifier
                                .weight(1f)
                                .testTag("stat_pill_setup_required")
                        )
                        SummaryStatPill(
                            label = "Not Implemented",
                            count = summary.notImplementedCount,
                            color = Color(0xFFB0BEC5),
                            modifier = Modifier
                                .weight(1f)
                                .testTag("stat_pill_not_implemented")
                        )
                        SummaryStatPill(
                            label = "Temp. Unavailable",
                            count = summary.temporarilyUnavailableCount,
                            color = StatusRed,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("stat_pill_temporarily_unavailable")
                        )
                    }
                }
            }
        }

        // Separate Filter Chips (no ambiguous combined statuses)
        item {
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(vertical = 2.dp)
            ) {
                items(CapabilityFilter.entries) { filter ->
                    val selected = activeFilter == filter
                    val count = if (filter.status == null) {
                        summary.totalCapabilities
                    } else {
                        summary.countFor(filter.status)
                    }
                    FilterChip(
                        selected = selected,
                        onClick = { activeFilter = filter },
                        label = {
                            Text(
                                text = "${filter.label} ($count)",
                                fontSize = 12.sp,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
                            )
                        },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = SettingsGold.copy(alpha = 0.22f),
                            selectedLabelColor = SettingsAmber,
                            containerColor = SettingsCardBg,
                            labelColor = Color.White.copy(alpha = 0.78f)
                        ),
                        border = FilterChipDefaults.filterChipBorder(
                            enabled = true,
                            selected = selected,
                            selectedBorderColor = SettingsGold,
                            borderColor = Color.White.copy(alpha = 0.14f)
                        ),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag(filter.tag)
                    )
                }
            }
        }

        items(filteredCapabilities, key = { it.id }) { capability ->
            CapabilityStatusCard(
                capability = capability,
                onActionClick = { target ->
                    dispatchCapabilityTarget(
                        context = context,
                        target = target,
                        onOpenSettingsTarget = onOpenSettingsTarget,
                        onOpenApiKeyDialog = onOpenApiKeyDialog,
                        onNavigateHomeScreenShare = onNavigateHomeScreenShare
                    )
                }
            )
        }

        item { Spacer(modifier = Modifier.height(24.dp)) }
    }
}

@Composable
private fun SummaryStatPill(
    label: String,
    count: Int,
    color: Color,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        color = color.copy(alpha = 0.12f),
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(1.dp, color.copy(alpha = 0.28f))
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = count.toString(),
                color = color,
                fontWeight = FontWeight.Bold,
                fontSize = 15.sp
            )
            Text(
                text = label,
                color = Color.White.copy(alpha = 0.72f),
                fontSize = 10.sp,
                maxLines = 1
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CapabilityStatusCard(
    capability: EvaluatedCapability,
    onActionClick: (CapabilitySettingsTarget) -> Unit
) {
    val badgeColor = statusColor(capability.status)
    val badgeIcon = statusIcon(capability.status)

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, badgeColor.copy(alpha = 0.35f), RoundedCornerShape(16.dp))
            .testTag("capability_card_${capability.id}"),
        colors = CardDefaults.cardColors(containerColor = SettingsCardBg),
        shape = RoundedCornerShape(16.dp)
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(badgeColor.copy(alpha = 0.16f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = badgeIcon,
                        contentDescription = capability.status.label,
                        tint = badgeColor,
                        modifier = Modifier.size(18.dp)
                    )
                }
                Spacer(modifier = Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = capability.name,
                        color = Color.White,
                        fontWeight = FontWeight.Bold,
                        fontSize = 15.sp
                    )
                    Text(
                        text = capability.category.title,
                        color = Color.White.copy(alpha = 0.55f),
                        fontSize = 11.sp
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                Surface(
                    color = badgeColor.copy(alpha = 0.16f),
                    shape = RoundedCornerShape(8.dp),
                    border = BorderStroke(1.dp, badgeColor.copy(alpha = 0.45f))
                ) {
                    Text(
                        text = capability.status.label.uppercase(),
                        color = badgeColor,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
            }

            Text(
                text = capability.description,
                color = Color.White.copy(alpha = 0.78f),
                fontSize = 12.5.sp,
                lineHeight = 17.sp
            )

            // Requirements Pills: Permissions, API Key, Internet, Setup
            val hasRequirements = capability.permissionResults.isNotEmpty() ||
                capability.definition.requiresApiKey ||
                capability.definition.requiresInternet ||
                capability.definition.setupRequirements.isNotEmpty()

            if (hasRequirements) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    capability.permissionResults.forEach { perm ->
                        val chipColor = when {
                            perm.isGranted -> StatusGreen
                            perm.optionalForBasicUse -> SettingsAmber
                            else -> StatusRed
                        }
                        RequirementChip(
                            text = if (perm.isGranted) "${perm.label}: Granted" else "${perm.label}: Missing",
                            color = chipColor
                        )
                    }
                    if (capability.definition.requiresApiKey) {
                        RequirementChip(
                            text = if (capability.apiKeyConfigured) "${capability.definition.apiKeyName}: Set" else "${capability.definition.apiKeyName}: Missing",
                            color = if (capability.apiKeyConfigured) StatusGreen else StatusOrange
                        )
                    }
                    if (capability.definition.requiresInternet) {
                        RequirementChip(
                            text = if (capability.internetAvailable) "Internet: Online" else "Internet: Offline",
                            color = if (capability.internetAvailable) StatusGreen else Color(0xFF00E5FF)
                        )
                    }
                    capability.missingSetupItems.forEach { setupItem ->
                        RequirementChip(
                            text = "Setup: $setupItem",
                            color = Color(0xFFFFAB40)
                        )
                    }
                }
            }

            if (capability.status != CapabilityStatus.AVAILABLE || capability.statusReason.isNotBlank()) {
                HorizontalDivider(color = Color.White.copy(alpha = 0.08f))
                Text(
                    text = capability.statusReason,
                    color = if (capability.status == CapabilityStatus.AVAILABLE) {
                        Color.White.copy(alpha = 0.72f)
                    } else {
                        badgeColor.copy(alpha = 0.95f)
                    },
                    fontSize = 12.sp,
                    lineHeight = 16.sp
                )
                if (capability.status != CapabilityStatus.AVAILABLE && capability.remediationHint.isNotBlank()) {
                    Text(
                        text = capability.remediationHint,
                        color = Color.White.copy(alpha = 0.65f),
                        fontSize = 11.5.sp,
                        lineHeight = 15.sp
                    )
                }
            }

            val actionLabel = actionLabelFor(capability)
            if (actionLabel != null && capability.settingsTarget != CapabilitySettingsTarget.NONE) {
                OutlinedButton(
                    onClick = { onActionClick(capability.settingsTarget) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("capability_action_${capability.id}"),
                    border = BorderStroke(1.dp, badgeColor.copy(alpha = 0.55f)),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = badgeColor),
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Text(
                        text = actionLabel,
                        fontWeight = FontWeight.Bold,
                        fontSize = 12.5.sp
                    )
                }
            }
        }
    }
}

@Composable
private fun RequirementChip(text: String, color: Color) {
    Surface(
        color = color.copy(alpha = 0.12f),
        shape = RoundedCornerShape(6.dp),
        border = BorderStroke(1.dp, color.copy(alpha = 0.35f))
    ) {
        Text(
            text = text,
            color = color,
            fontSize = 10.5.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
        )
    }
}

private fun statusColor(status: CapabilityStatus): Color = when (status) {
    CapabilityStatus.AVAILABLE -> StatusGreen
    CapabilityStatus.NEEDS_PERMISSION -> SettingsGold
    CapabilityStatus.NEEDS_API_KEY -> StatusOrange
    CapabilityStatus.NEEDS_INTERNET -> Color(0xFF00E5FF)
    CapabilityStatus.SETUP_REQUIRED -> Color(0xFFFFAB40)
    CapabilityStatus.NOT_IMPLEMENTED -> Color(0xFFB0BEC5)
    CapabilityStatus.TEMPORARILY_UNAVAILABLE -> StatusRed
}

private fun statusIcon(status: CapabilityStatus): ImageVector = when (status) {
    CapabilityStatus.AVAILABLE -> Icons.Default.CheckCircle
    CapabilityStatus.NEEDS_PERMISSION -> Icons.Default.Lock
    CapabilityStatus.NEEDS_API_KEY -> Icons.Default.Key
    CapabilityStatus.NEEDS_INTERNET -> Icons.Default.WifiOff
    CapabilityStatus.SETUP_REQUIRED -> Icons.Default.Build
    CapabilityStatus.NOT_IMPLEMENTED -> Icons.Default.ErrorOutline
    CapabilityStatus.TEMPORARILY_UNAVAILABLE -> Icons.Default.PauseCircle
}

private fun actionLabelFor(capability: EvaluatedCapability): String? {
    if (capability.status == CapabilityStatus.AVAILABLE || capability.status == CapabilityStatus.NOT_IMPLEMENTED) {
        return null
    }
    return when (capability.settingsTarget) {
        CapabilitySettingsTarget.API_KEY_DIALOG -> "Configure Gemini API Key"
        CapabilitySettingsTarget.ASSISTANT_SETTINGS -> "Open Assistant Settings"
        CapabilitySettingsTarget.WORK_MESSAGES_SETTINGS -> "Open Work & Messages Settings"
        CapabilitySettingsTarget.MEMORY_DATA_SETTINGS -> "Open Memory & Data Settings"
        CapabilitySettingsTarget.SYSTEM_SECURITY_SETTINGS -> "Open System & Security Settings"
        CapabilitySettingsTarget.PERSONAL_SETTINGS -> "Open Personal Settings"
        CapabilitySettingsTarget.COMPOSIO_HUB -> "Open Connected Apps (Composio)"
        CapabilitySettingsTarget.PRIVACY_DASHBOARD -> "Open Privacy Dashboard"
        CapabilitySettingsTarget.ANDROID_APP_SETTINGS -> "Open App Permissions"
        CapabilitySettingsTarget.ANDROID_OVERLAY_SETTINGS -> "Grant Overlay Permission"
        CapabilitySettingsTarget.ANDROID_ACCESSIBILITY_SETTINGS -> "Enable Accessibility Service"
        CapabilitySettingsTarget.ANDROID_NOTIFICATION_SETTINGS -> "Enable Notification Access"
        CapabilitySettingsTarget.ANDROID_BATTERY_SETTINGS -> "Disable Battery Optimization"
        CapabilitySettingsTarget.SCREEN_SHARE_HOME -> "Go to Home for Screen Share"
        CapabilitySettingsTarget.NONE -> null
    }
}

private fun dispatchCapabilityTarget(
    context: Context,
    target: CapabilitySettingsTarget,
    onOpenSettingsTarget: (CapabilitySettingsTarget) -> Unit,
    onOpenApiKeyDialog: () -> Unit,
    onNavigateHomeScreenShare: () -> Unit
) {
    when (target) {
        CapabilitySettingsTarget.API_KEY_DIALOG -> onOpenApiKeyDialog()
        CapabilitySettingsTarget.ANDROID_APP_SETTINGS -> PermissionHelper.openAppSettings(context)
        CapabilitySettingsTarget.ANDROID_OVERLAY_SETTINGS -> PermissionHelper.openOverlaySettings(context)
        CapabilitySettingsTarget.ANDROID_ACCESSIBILITY_SETTINGS -> PermissionHelper.openAccessibilitySettings(context)
        CapabilitySettingsTarget.ANDROID_NOTIFICATION_SETTINGS -> PermissionHelper.openNotificationListenerSettings(context)
        CapabilitySettingsTarget.ANDROID_BATTERY_SETTINGS -> PermissionHelper.openBatterySettings(context)
        CapabilitySettingsTarget.SCREEN_SHARE_HOME -> onNavigateHomeScreenShare()
        CapabilitySettingsTarget.NONE -> Unit
        else -> onOpenSettingsTarget(target)
    }
}
