package com.example.ui.settings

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
import com.example.memory.ActivityHistoryManager
import com.example.memory.BackupManager
import com.example.memory.MemoryManager
import com.example.memory.UserMemoryEntity
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
internal fun MemoryDataSettingsSection() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val memoryManager = remember { MemoryManager.getInstance(context) }
    val activityHistoryManager = remember { ActivityHistoryManager.getInstance(context) }
    val backupManager = remember { BackupManager.create(context) }

    val memories by memoryManager.observeAllMemories().collectAsState(initial = emptyList())
    val activityHistory by activityHistoryManager.observeRecent(40).collectAsState(initial = emptyList())

    var searchQuery by remember { mutableStateOf("") }
    var editingMemory by remember { mutableStateOf<UserMemoryEntity?>(null) }
    var showAddMemoryDialog by remember { mutableStateOf(false) }
    var replaceOnImport by remember { mutableStateOf(false) }
    var lastBackupStatus by remember { mutableStateOf<String?>(null) }

    val timeFmt = remember { SimpleDateFormat("dd MMM, hh:mm a", Locale.getDefault()) }

    val filteredMemories = remember(memories, searchQuery) {
        val q = searchQuery.trim().lowercase()
        if (q.isBlank()) memories else memories.filter {
            it.key.lowercase().contains(q) || it.value.lowercase().contains(q) || it.category.lowercase().contains(q)
        }
    }

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri != null) {
            scope.launch {
                val res = backupManager.exportToUri(context, uri)
                val msg = res.getOrElse { "Export failed: ${it.message}" }
                lastBackupStatus = msg
                Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
            }
        }
    }

    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            scope.launch {
                val res = backupManager.importFromUri(context, uri, replaceExisting = replaceOnImport)
                lastBackupStatus = res.message
                Toast.makeText(context, res.message, Toast.LENGTH_LONG).show()
            }
        }
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp)
            .testTag("settings_section_memory_data"),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item { Spacer(modifier = Modifier.height(4.dp)) }

        item {
            SettingsCategoryHeader("LOCAL JSON BACKUP & RESTORE")
            SettingsCard {
                Text(
                    text = "Export or restore your Memories, Custom Rules, Notes, Reminders, Expenses, Chat History, and Scheduled Tasks using Android's system file picker.",
                    color = Color.White.copy(alpha = 0.72f),
                    fontSize = 12.sp,
                    lineHeight = 17.sp
                )
                Spacer(modifier = Modifier.height(10.dp))

                SettingsSwitchRow(
                    icon = Icons.Default.SwapHoriz,
                    title = "Replace Existing Data on Import",
                    subtitle = if (replaceOnImport) "Clears current DB before restoring backup" else "Merges backup records safely with existing data",
                    checked = replaceOnImport,
                    onCheckedChange = { replaceOnImport = it }
                )

                Spacer(modifier = Modifier.height(10.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = {
                            val stamp = SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).format(Date())
                            exportLauncher.launch("rafel_backup_$stamp.json")
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = SettingsGold, contentColor = Color.Black),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("backup_export_button")
                    ) {
                        Icon(Icons.Default.UploadFile, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Export JSON", fontWeight = FontWeight.Bold, fontSize = 12.5.sp)
                    }
                    OutlinedButton(
                        onClick = { importLauncher.launch(arrayOf("application/json", "text/plain")) },
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = SettingsAmber),
                        border = BorderStroke(1.dp, SettingsGold.copy(alpha = 0.55f)),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("backup_import_button")
                    ) {
                        Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Import JSON", fontWeight = FontWeight.Bold, fontSize = 12.5.sp)
                    }
                }

                if (!lastBackupStatus.isNullOrBlank()) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = lastBackupStatus.orEmpty(),
                        color = StatusGreen,
                        fontSize = 11.5.sp
                    )
                }
            }
        }

        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                SettingsCategoryHeader("SAVED MEMORIES (${memories.size})")
                Row {
                    TextButton(
                        onClick = { showAddMemoryDialog = true },
                        modifier = Modifier.testTag("add_memory_button")
                    ) {
                        Text("+ Add", color = SettingsGold, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                    }
                    if (memories.isNotEmpty()) {
                        TextButton(onClick = {
                            memoryManager.clearAllMemories()
                            Toast.makeText(context, "All saved memories cleared", Toast.LENGTH_SHORT).show()
                        }) {
                            Text("Wipe", color = Color(0xFFFF8A80), fontSize = 12.sp)
                        }
                    }
                }
            }
            SettingsCard {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    placeholder = { Text("Search saved memories...", color = Color.White.copy(alpha = 0.4f), fontSize = 13.sp) },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, tint = SettingsAmber) },
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = SettingsGold,
                        unfocusedBorderColor = Color.White.copy(alpha = 0.16f),
                        focusedTextColor = Color.White,
                        unfocusedTextColor = Color.White
                    ),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth().testTag("memories_search_input")
                )

                Spacer(modifier = Modifier.height(10.dp))

                if (filteredMemories.isEmpty()) {
                    Text(
                        text = if (memories.isEmpty()) "No memories stored yet." else "No memories match \"$searchQuery\".",
                        color = Color.White.copy(alpha = 0.6f),
                        fontSize = 12.5.sp
                    )
                } else {
                    filteredMemories.forEachIndexed { idx, mem ->
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "${mem.key}: ${mem.value}",
                                    color = Color.White,
                                    fontSize = 13.5.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    text = "${mem.category} • Updated ${timeFmt.format(Date(mem.updatedAt))}",
                                    color = Color.White.copy(alpha = 0.55f),
                                    fontSize = 11.sp
                                )
                            }
                            IconButton(onClick = { editingMemory = mem }) {
                                Icon(Icons.Default.Edit, contentDescription = "Edit Memory", tint = SettingsAmber, modifier = Modifier.size(18.dp))
                            }
                            IconButton(onClick = { memoryManager.deleteMemoryById(mem.id, mem.key) }) {
                                Icon(Icons.Default.DeleteOutline, contentDescription = "Delete Memory", tint = Color(0xFFFF8A80), modifier = Modifier.size(18.dp))
                            }
                        }
                        if (idx < filteredMemories.lastIndex) {
                            HorizontalDivider(color = Color.White.copy(alpha = 0.06f))
                        }
                    }
                }
            }
        }

        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                SettingsCategoryHeader("ACTIVITY HISTORY (${activityHistory.size})")
                if (activityHistory.isNotEmpty()) {
                    TextButton(onClick = { scope.launch { activityHistoryManager.clearAll() } }) {
                        Text("Clear Log", color = Color(0xFFFF8A80), fontSize = 12.sp)
                    }
                }
            }
            SettingsCard {
                Text(
                    text = "Privacy-safe audit log of executed assistant actions (never stores SMS/WhatsApp message content).",
                    color = Color.White.copy(alpha = 0.6f),
                    fontSize = 11.5.sp
                )
                Spacer(modifier = Modifier.height(8.dp))
                if (activityHistory.isEmpty()) {
                    Text(
                        text = "No assistant actions recorded yet.",
                        color = Color.White.copy(alpha = 0.6f),
                        fontSize = 12.5.sp
                    )
                } else {
                    activityHistory.take(25).forEachIndexed { idx, item ->
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(item.summary, color = Color.White.copy(alpha = 0.9f), fontSize = 12.5.sp)
                                Text(
                                    text = timeFmt.format(Date(item.timestamp)),
                                    color = Color.White.copy(alpha = 0.5f),
                                    fontSize = 10.5.sp
                                )
                            }
                        }
                        if (idx < minOf(activityHistory.size, 25) - 1) {
                            HorizontalDivider(color = Color.White.copy(alpha = 0.06f))
                        }
                    }
                }
            }
        }

        item { Spacer(modifier = Modifier.height(24.dp)) }
    }

    if (showAddMemoryDialog || editingMemory != null) {
        val current = editingMemory
        var keyText by remember(current) { mutableStateOf(current?.key.orEmpty()) }
        var valueText by remember(current) { mutableStateOf(current?.value.orEmpty()) }
        var categoryText by remember(current) { mutableStateOf(current?.category ?: "general") }

        AlertDialog(
            onDismissRequest = {
                showAddMemoryDialog = false
                editingMemory = null
            },
            containerColor = Color(0xFF130F1C),
            shape = RoundedCornerShape(20.dp),
            title = {
                Text(
                    text = if (current == null) "Add Saved Memory" else "Edit Memory",
                    color = Color.White,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = keyText,
                        onValueChange = { keyText = it },
                        enabled = current == null,
                        label = { Text("Memory Key (e.g. user_city)", color = SettingsAmber) },
                        singleLine = true,
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = SettingsGold,
                            unfocusedBorderColor = Color.White.copy(alpha = 0.2f),
                            focusedTextColor = Color.White,
                            unfocusedTextColor = Color.White
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = valueText,
                        onValueChange = { valueText = it },
                        label = { Text("Value", color = SettingsAmber) },
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = SettingsGold,
                            unfocusedBorderColor = Color.White.copy(alpha = 0.2f),
                            focusedTextColor = Color.White,
                            unfocusedTextColor = Color.White
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = categoryText,
                        onValueChange = { categoryText = it },
                        label = { Text("Category", color = SettingsAmber) },
                        singleLine = true,
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = SettingsGold,
                            unfocusedBorderColor = Color.White.copy(alpha = 0.2f),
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
                        if (keyText.isNotBlank() && valueText.isNotBlank()) {
                            memoryManager.saveFact(keyText, valueText, categoryText.ifBlank { "general" })
                            showAddMemoryDialog = false
                            editingMemory = null
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = SettingsGold, contentColor = Color.Black)
                ) {
                    Text("Save", fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = {
                    showAddMemoryDialog = false
                    editingMemory = null
                }) {
                    Text("Cancel", color = Color.White.copy(alpha = 0.7f))
                }
            }
        )
    }
}
