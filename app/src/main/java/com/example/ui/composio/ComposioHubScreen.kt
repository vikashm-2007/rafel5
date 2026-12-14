package com.example.ui.composio

import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.composio.ComposioAppCategory
import com.example.composio.ComposioDeviceApp
import com.example.composio.ComposioManager
import kotlinx.coroutines.launch

private val HubBg = Color(0xFF07060A)
private val HubCardBg = Color(0xFF130F1C).copy(alpha = 0.88f)
private val HubGold = Color(0xFFFFB300)
private val HubAmber = Color(0xFFFFD54F)
private val HubBorder = Color(0xFFFFB300).copy(alpha = 0.22f)
private val HubGreen = Color(0xFF00E676)
private val HubOrange = Color(0xFFFF9100)
private val HubRed = Color(0xFFFF5252)

private enum class ComposioFilter(val label: String) {
    ALL("All"),
    INSTALLED("On Phone"),
    CONNECTED("Connected"),
    SOCIAL("Social"),
    GOOGLE("Google"),
    MEDIA("Media"),
    PRODUCTIVITY("Work & Dev")
}

/**
 * Composio App Hub inside Rafel Settings (Dark + Amber/Gold UI).
 * Scans installed apps on the user's phone (YouTube, WhatsApp, Instagram, Gmail, etc.)
 * and connects/disconnects them using the real Composio v3 REST API.
 */
@Composable
fun ComposioHubSection() {
    val context = LocalContext.current
    val clipboardManager = LocalClipboardManager.current
    val manager = remember { ComposioManager.getInstance(context) }
    val state by manager.state.collectAsState()
    val scope = rememberCoroutineScope()

    var selectedFilter by remember { mutableStateOf(ComposioFilter.ALL) }
    var searchQuery by remember { mutableStateOf("") }
    var apiKeyInput by remember { mutableStateOf("") }
    var showApiKey by remember { mutableStateOf(false) }
    var isEditingKey by remember { mutableStateOf(false) }

    // Initial scan & live sync with Composio
    LaunchedEffect(Unit) {
        manager.scanAndSync()
    }

    // Auto-sync whenever user returns from Chrome/browser after completing Composio OAuth
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                scope.launch { manager.scanAndSync() }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val filteredApps = remember(state.apps, selectedFilter, searchQuery) {
        val q = searchQuery.trim().lowercase()
        state.apps.filter { app ->
            val matchesFilter = when (selectedFilter) {
                ComposioFilter.ALL -> true
                ComposioFilter.INSTALLED -> app.isInstalledOnDevice
                ComposioFilter.CONNECTED -> app.isConnected
                ComposioFilter.SOCIAL -> app.spec.category == ComposioAppCategory.SOCIAL
                ComposioFilter.GOOGLE -> app.spec.category == ComposioAppCategory.GOOGLE
                ComposioFilter.MEDIA -> app.spec.category == ComposioAppCategory.MEDIA
                ComposioFilter.PRODUCTIVITY -> app.spec.category == ComposioAppCategory.PRODUCTIVITY
            }
            val matchesSearch = q.isBlank() ||
                app.spec.displayName.lowercase().contains(q) ||
                app.spec.slug.lowercase().contains(q) ||
                app.spec.description.lowercase().contains(q)
            matchesFilter && matchesSearch
        }
    }

    val installedCount = state.installedApps.size
    val connectedCount = state.connectedApps.size
    val nextToConnect = state.installedUnconnectedApps.firstOrNull()

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(HubBg)
            .padding(horizontal = 16.dp)
            .testTag("composio_hub_list"),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item { Spacer(modifier = Modifier.height(4.dp)) }

        // 1. Composio Status & Summary Card
        item {
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, HubBorder, RoundedCornerShape(16.dp))
                    .testTag("composio_status_card"),
                colors = CardDefaults.cardColors(containerColor = HubCardBg),
                shape = RoundedCornerShape(16.dp)
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(42.dp)
                                .clip(CircleShape)
                                .background(HubGold.copy(alpha = 0.16f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.Hub,
                                contentDescription = "Composio Hub",
                                tint = HubAmber,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Composio App Hub",
                                color = Color.White,
                                fontWeight = FontWeight.Bold,
                                fontSize = 16.sp
                            )
                            Text(
                                text = "YouTube, WhatsApp, Instagram & all mobile apps",
                                color = Color.White.copy(alpha = 0.65f),
                                fontSize = 12.sp
                            )
                        }
                        Surface(
                            color = if (state.isApiKeyConfigured) HubGreen.copy(alpha = 0.18f) else HubOrange.copy(alpha = 0.2f),
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            Text(
                                text = if (state.isApiKeyConfigured) "READY" else "KEY NEEDED",
                                color = if (state.isApiKeyConfigured) HubGreen else HubAmber,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.ExtraBold,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(14.dp))

                    // Symmetrical 2-column Live Stats Row
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        ComposioStatTile(
                            label = "Installed on Phone",
                            value = "$installedCount",
                            accent = HubAmber,
                            modifier = Modifier.weight(1f)
                        )
                        ComposioStatTile(
                            label = "Connected",
                            value = "$connectedCount",
                            accent = HubGreen,
                            modifier = Modifier.weight(1f)
                        )
                    }

                    Spacer(modifier = Modifier.height(12.dp))

                    if (!state.isApiKeyConfigured || isEditingKey) {
                        Surface(
                            color = HubOrange.copy(alpha = 0.10f),
                            border = BorderStroke(1.dp, HubGold.copy(alpha = 0.35f)),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("composio_api_key_card")
                        ) {
                            Column(modifier = Modifier.padding(12.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(
                                        imageVector = Icons.Default.Key,
                                        contentDescription = null,
                                        tint = HubAmber,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = "Composio API Key (Encrypted on Device)",
                                        color = HubAmber,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 12.5.sp
                                    )
                                }
                                Spacer(modifier = Modifier.height(6.dp))
                                Text(
                                    text = "Apni Composio API Key (ak_...) yahan paste karo — phone par encrypted save hogi aur turant sabhi apps connect hone lagenge.",
                                    color = Color.White.copy(alpha = 0.80f),
                                    fontSize = 11.5.sp,
                                    lineHeight = 16.sp
                                )
                                Spacer(modifier = Modifier.height(10.dp))
                                OutlinedTextField(
                                    value = apiKeyInput,
                                    onValueChange = { apiKeyInput = it },
                                    placeholder = {
                                        Text(
                                            "ak_...",
                                            color = Color.White.copy(alpha = 0.4f),
                                            fontSize = 13.sp
                                        )
                                    },
                                    singleLine = true,
                                    visualTransformation = if (showApiKey) VisualTransformation.None else PasswordVisualTransformation(),
                                    trailingIcon = {
                                        IconButton(onClick = { showApiKey = !showApiKey }) {
                                            Icon(
                                                imageVector = if (showApiKey) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                                contentDescription = if (showApiKey) "Hide key" else "Show key",
                                                tint = HubAmber
                                            )
                                        }
                                    },
                                    colors = OutlinedTextFieldDefaults.colors(
                                        focusedBorderColor = HubGold,
                                        unfocusedBorderColor = Color.White.copy(alpha = 0.22f),
                                        focusedTextColor = Color.White,
                                        unfocusedTextColor = Color.White
                                    ),
                                    shape = RoundedCornerShape(12.dp),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("composio_api_key_input")
                                )
                                Spacer(modifier = Modifier.height(10.dp))
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    OutlinedButton(
                                        onClick = {
                                            val clip = clipboardManager.getText()?.text?.trim().orEmpty()
                                            if (clip.isNotBlank()) {
                                                apiKeyInput = clip
                                                Toast.makeText(context, "API key pasted", Toast.LENGTH_SHORT).show()
                                            } else {
                                                Toast.makeText(context, "Clipboard empty hai", Toast.LENGTH_SHORT).show()
                                            }
                                        },
                                        border = BorderStroke(1.dp, HubGold.copy(alpha = 0.55f)),
                                        colors = ButtonDefaults.outlinedButtonColors(contentColor = HubAmber),
                                        shape = RoundedCornerShape(10.dp),
                                        modifier = Modifier
                                            .weight(1f)
                                            .height(44.dp)
                                            .testTag("composio_paste_key_button")
                                    ) {
                                        Icon(Icons.Default.ContentPaste, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text("Paste", fontWeight = FontWeight.Bold, fontSize = 12.5.sp)
                                    }

                                    Button(
                                        onClick = {
                                            val candidate = apiKeyInput.trim()
                                            if (candidate.length < 8) {
                                                Toast.makeText(context, "Valid Composio API key (ak_...) paste karo", Toast.LENGTH_SHORT).show()
                                                return@Button
                                            }
                                            val ok = manager.saveApiKey(candidate)
                                            if (ok) {
                                                apiKeyInput = ""
                                                isEditingKey = false
                                                scope.launch {
                                                    val synced = manager.scanAndSync()
                                                    val msg = if (synced.errorMessage == null) {
                                                        "Composio key saved & verified!"
                                                    } else {
                                                        "Key saved, check connection: ${synced.errorMessage}"
                                                    }
                                                    Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                                                }
                                            } else {
                                                Toast.makeText(context, "Could not save key securely", Toast.LENGTH_SHORT).show()
                                            }
                                        },
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = HubGold,
                                            contentColor = Color.Black
                                        ),
                                        shape = RoundedCornerShape(10.dp),
                                        modifier = Modifier
                                            .weight(1f)
                                            .height(44.dp)
                                            .testTag("composio_save_key_button")
                                    ) {
                                        Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text("Save & Verify", fontWeight = FontWeight.Bold, fontSize = 12.5.sp, maxLines = 1)
                                    }
                                }
                            }
                        }
                    } else {
                        Surface(
                            color = HubGreen.copy(alpha = 0.08f),
                            border = BorderStroke(1.dp, HubGreen.copy(alpha = 0.28f)),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("composio_key_saved_row")
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                                    Icon(
                                        imageVector = Icons.Default.VerifiedUser,
                                        contentDescription = null,
                                        tint = HubGreen,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = "Composio Key Active",
                                        color = Color.White.copy(alpha = 0.9f),
                                        fontSize = 12.5.sp,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                TextButton(
                                    onClick = { isEditingKey = true },
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                    modifier = Modifier.testTag("composio_change_key_button")
                                ) {
                                    Text("Change", color = HubAmber, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    }

                    state.errorMessage?.let { err ->
                        Spacer(modifier = Modifier.height(10.dp))
                        Text(
                            text = err,
                            color = HubRed,
                            fontSize = 12.sp,
                            modifier = Modifier.testTag("composio_error_text")
                        )
                    }

                    Spacer(modifier = Modifier.height(12.dp))

                    // Symmetrical 50/50 action buttons
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        OutlinedButton(
                            onClick = {
                                scope.launch {
                                    manager.scanAndSync()
                                    Toast.makeText(context, "Phone apps scanned & Composio synced", Toast.LENGTH_SHORT).show()
                                }
                            },
                            enabled = !state.isLoading,
                            border = BorderStroke(1.dp, HubGold.copy(alpha = 0.55f)),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = HubAmber),
                            shape = RoundedCornerShape(12.dp),
                            contentPadding = PaddingValues(horizontal = 10.dp),
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("composio_scan_sync_button")
                        ) {
                            if (state.isLoading) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp,
                                    color = HubAmber
                                )
                            } else {
                                Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Scan & Sync", fontWeight = FontWeight.Bold, fontSize = 12.sp, maxLines = 1)
                            }
                        }

                        Button(
                            onClick = {
                                scope.launch {
                                    val targetSlug = nextToConnect?.spec?.slug ?: "all"
                                    val res = manager.connectApp(targetSlug)
                                    Toast.makeText(context, res, Toast.LENGTH_LONG).show()
                                }
                            },
                            enabled = state.isApiKeyConfigured && state.connectingSlug == null && nextToConnect != null,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = HubGold,
                                contentColor = Color.Black,
                                disabledContainerColor = Color.White.copy(alpha = 0.12f),
                                disabledContentColor = Color.White.copy(alpha = 0.45f)
                            ),
                            shape = RoundedCornerShape(12.dp),
                            contentPadding = PaddingValues(horizontal = 10.dp),
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("composio_connect_next_button")
                        ) {
                            Icon(Icons.Default.Bolt, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(5.dp))
                            Text(
                                text = if (nextToConnect != null) "Link Next" else "All Linked",
                                fontWeight = FontWeight.Bold,
                                fontSize = 12.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }

        // 2. Search & Category Filters
        item {
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                placeholder = { Text("Search YouTube, WhatsApp, Instagram, Gmail...", color = Color.White.copy(alpha = 0.4f), fontSize = 13.sp) },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, tint = HubAmber) },
                singleLine = true,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = HubGold,
                    unfocusedBorderColor = Color.White.copy(alpha = 0.18f),
                    focusedTextColor = Color.White,
                    unfocusedTextColor = Color.White
                ),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("composio_search_input")
            )

            Spacer(modifier = Modifier.height(10.dp))

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                ComposioFilter.entries.forEach { filter ->
                    val active = selectedFilter == filter
                    FilterChip(
                        selected = active,
                        onClick = { selectedFilter = filter },
                        label = {
                            Text(
                                text = filter.label,
                                fontSize = 12.sp,
                                fontWeight = if (active) FontWeight.Bold else FontWeight.Medium
                            )
                        },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = HubGold.copy(alpha = 0.22f),
                            selectedLabelColor = HubAmber,
                            containerColor = Color.White.copy(alpha = 0.06f),
                            labelColor = Color.White.copy(alpha = 0.78f)
                        ),
                        border = FilterChipDefaults.filterChipBorder(
                            enabled = true,
                            selected = active,
                            borderColor = Color.White.copy(alpha = 0.14f),
                            selectedBorderColor = HubGold
                        ),
                        modifier = Modifier.testTag("composio_filter_${filter.name.lowercase()}")
                    )
                }
            }
        }

        // 3. App Cards List
        if (filteredApps.isEmpty()) {
            item {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, HubBorder, RoundedCornerShape(16.dp)),
                    colors = CardDefaults.cardColors(containerColor = HubCardBg),
                    shape = RoundedCornerShape(16.dp)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Icon(Icons.Default.Apps, contentDescription = null, tint = HubAmber, modifier = Modifier.size(28.dp))
                        Spacer(modifier = Modifier.height(8.dp))
                        Text("No matching apps in this filter", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                        Text("Try switching to 'All' or tap 'Scan & Sync'.", color = Color.White.copy(alpha = 0.6f), fontSize = 12.sp)
                    }
                }
            }
        } else {
            items(filteredApps, key = { it.spec.slug }) { app ->
                val isConnecting = state.connectingSlug == app.spec.slug
                ComposioAppItemCard(
                    app = app,
                    isApiKeyConfigured = state.isApiKeyConfigured,
                    isConnecting = isConnecting,
                    onConnect = {
                        scope.launch {
                            val res = manager.connectApp(app.spec.slug)
                            Toast.makeText(context, res, Toast.LENGTH_LONG).show()
                        }
                    },
                    onDisconnect = {
                        scope.launch {
                            val res = manager.disconnectApp(app.spec.slug)
                            Toast.makeText(context, res, Toast.LENGTH_SHORT).show()
                        }
                    }
                )
            }
        }

        item { Spacer(modifier = Modifier.height(24.dp)) }
    }
}

@Composable
private fun ComposioStatTile(
    label: String,
    value: String,
    accent: Color,
    modifier: Modifier = Modifier
) {
    Surface(
        color = Color.White.copy(alpha = 0.05f),
        border = BorderStroke(1.dp, accent.copy(alpha = 0.25f)),
        shape = RoundedCornerShape(12.dp),
        modifier = modifier
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Text(value, color = accent, fontWeight = FontWeight.ExtraBold, fontSize = 20.sp)
            Spacer(modifier = Modifier.height(2.dp))
            Text(label, color = Color.White.copy(alpha = 0.7f), fontSize = 11.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun ComposioAppItemCard(
    app: ComposioDeviceApp,
    isApiKeyConfigured: Boolean,
    isConnecting: Boolean,
    onConnect: () -> Unit,
    onDisconnect: () -> Unit
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .border(
                width = 1.dp,
                color = if (app.isConnected) HubGreen.copy(alpha = 0.45f) else HubBorder,
                shape = RoundedCornerShape(16.dp)
            )
            .testTag("composio_app_card_${app.spec.slug}"),
        colors = CardDefaults.cardColors(containerColor = HubCardBg),
        shape = RoundedCornerShape(16.dp)
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(42.dp)
                        .clip(CircleShape)
                        .background(
                            if (app.isConnected) HubGreen.copy(alpha = 0.16f)
                            else HubGold.copy(alpha = 0.15f)
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = iconForToolkit(app.spec.slug),
                        contentDescription = app.spec.displayName,
                        tint = if (app.isConnected) HubGreen else HubAmber,
                        modifier = Modifier.size(21.dp)
                    )
                }
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = app.spec.displayName,
                            color = Color.White,
                            fontWeight = FontWeight.Bold,
                            fontSize = 15.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (app.isInstalledOnDevice) {
                            Surface(
                                color = HubGold.copy(alpha = 0.18f),
                                shape = RoundedCornerShape(6.dp)
                            ) {
                                Text(
                                    text = "ON PHONE",
                                    color = HubAmber,
                                    fontSize = 9.5.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                )
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = app.spec.description,
                        color = Color.White.copy(alpha = 0.66f),
                        fontSize = 12.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                val (statusLabel, statusColor) = when {
                    app.isConnected -> "CONNECTED" to HubGreen
                    app.isPending -> "PENDING AUTH" to HubOrange
                    else -> "NOT CONNECTED" to Color.White.copy(alpha = 0.55f)
                }
                Surface(
                    color = statusColor.copy(alpha = 0.15f),
                    shape = RoundedCornerShape(8.dp)
                ) {
                    Text(
                        text = statusLabel,
                        color = statusColor,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }

                if (app.isConnected) {
                    OutlinedButton(
                        onClick = onDisconnect,
                        border = BorderStroke(1.dp, HubRed.copy(alpha = 0.55f)),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = HubRed),
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                        modifier = Modifier
                            .heightIn(min = 40.dp)
                            .testTag("composio_disconnect_${app.spec.slug}")
                    ) {
                        Text("Disconnect", fontWeight = FontWeight.Bold, fontSize = 12.sp)
                    }
                } else {
                    Button(
                        onClick = onConnect,
                        enabled = isApiKeyConfigured && !isConnecting,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = HubGold,
                            contentColor = Color.Black,
                            disabledContainerColor = Color.White.copy(alpha = 0.12f),
                            disabledContentColor = Color.White.copy(alpha = 0.45f)
                        ),
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
                        modifier = Modifier
                            .heightIn(min = 40.dp)
                            .testTag("composio_connect_${app.spec.slug}")
                    ) {
                        if (isConnecting) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(14.dp),
                                strokeWidth = 2.dp,
                                color = Color.Black
                            )
                        } else {
                            Icon(Icons.Default.Link, contentDescription = null, modifier = Modifier.size(15.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = if (app.isPending) "Finish Connect" else "Connect",
                                fontWeight = FontWeight.Bold,
                                fontSize = 12.sp
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun iconForToolkit(slug: String): ImageVector = when (slug) {
    "youtube" -> Icons.Default.PlayCircle
    "whatsapp" -> Icons.AutoMirrored.Filled.Chat
    "instagram" -> Icons.Default.PhotoCamera
    "gmail" -> Icons.Default.Email
    "googlecalendar" -> Icons.Default.CalendarMonth
    "googledrive" -> Icons.Default.Cloud
    "googlesheets" -> Icons.Default.TableChart
    "googledocs" -> Icons.Default.Description
    "spotify" -> Icons.Default.MusicNote
    "telegram" -> Icons.AutoMirrored.Filled.Send
    "slack" -> Icons.Default.Forum
    "notion" -> Icons.Default.EditNote
    "github" -> Icons.Default.Code
    "twitter" -> Icons.Default.Tag
    "linkedin" -> Icons.Default.Work
    "reddit" -> Icons.Default.Public
    "discord" -> Icons.Default.HeadsetMic
    "dropbox" -> Icons.Default.FolderShared
    "trello" -> Icons.Default.Dashboard
    else -> Icons.Default.Apps
}
