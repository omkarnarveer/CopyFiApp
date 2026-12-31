package com.example.copyfi.ui.screens

import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SecondaryTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRowDefaults.SecondaryIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.copyfi.ui.components.CopyFiCard
import com.example.copyfi.ui.components.SectionHeader
import com.example.copyfi.ui.components.StatusTag
import com.example.copyfi.ui.components.TagTone
import com.example.copyfi.ui.components.TransferJobCard
import com.example.copyfi.ui.state.CopyFiAction
import com.example.copyfi.ui.state.CopyFiScreen
import com.example.copyfi.ui.state.CopyFiUiState
import com.example.copyfi.ui.theme.CopyFiOk
import com.example.copyfi.util.PathUtils
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val HistoryAccentBlue = Color(0xFF477BFF)

private enum class HistoryTab(val label: String, val direction: String) {
    SENT("Sent", "outgoing"),
    RECEIVED("Received", "incoming"),
}

@Composable
fun HistoryScreen(
    state: CopyFiUiState,
    onAction: (CopyFiAction) -> Unit,
) {
    var activeTab by remember { mutableStateOf(HistoryTab.RECEIVED) }
    var showStorageDialog by remember { mutableStateOf(false) }

    val active = remember(state.activeTransfers, activeTab) {
        state.activeTransfers.filter { it.direction == activeTab.direction }
    }
    val resumable = remember(state.resumableTransfers, activeTab) {
        state.resumableTransfers.filter { it.direction == activeTab.direction }
    }
    val done = remember(state.history, activeTab) {
        state.history.filter { it.direction == activeTab.direction }
    }
    val isEmpty = active.isEmpty() && resumable.isEmpty() && done.isEmpty()

    val folderName = remember(state.effectiveReceiveDir) {
        state.effectiveReceiveDir.trimEnd('/', '\\').substringAfterLast('/').substringAfterLast('\\').ifBlank { "Downloads" }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surface),
    ) {
        SecondaryTabRow(
            selectedTabIndex = activeTab.ordinal,
            containerColor = MaterialTheme.colorScheme.surface,
            contentColor = HistoryAccentBlue,
            indicator = {
                SecondaryIndicator(
                    modifier = Modifier.tabIndicatorOffset(activeTab.ordinal, matchContentSize = false),
                    height = 3.dp,
                    color = HistoryAccentBlue,
                )
            },
            divider = { HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant) },
        ) {
            HistoryTab.entries.forEach { tab ->
                val selected = tab == activeTab
                Tab(
                    selected = selected,
                    onClick = { activeTab = tab },
                    text = {
                        Text(
                            text = tab.label,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                            color = if (selected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    },
                )
            }
        }

        if (isEmpty) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentAlignment = Alignment.Center,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(
                        imageVector = Icons.Default.Description,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.36f),
                        modifier = Modifier.size(64.dp),
                    )
                    Spacer(Modifier.height(14.dp))
                    Text(
                        text = if (activeTab == HistoryTab.SENT) {
                            "No sent files history"
                        } else {
                            "No received files history"
                        },
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
                    )
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (active.isNotEmpty()) {
                    item { SectionHeader("Active (${active.size})") }
                    items(active, key = { it.transfer_id }) { job ->
                        TransferJobCard(
                            job = job,
                            resumableMode = false,
                            onPause = { onAction(CopyFiAction.PauseTransfer(job.transfer_id)) },
                            onResume = {},
                            onCancel = { onAction(CopyFiAction.CancelTransfer(job.transfer_id)) },
                        )
                    }
                }

                if (resumable.isNotEmpty()) {
                    item {
                        SectionHeader(
                            title = "Paused (${resumable.size})",
                            trailing = {
                                Button(
                                    onClick = { onAction(CopyFiAction.ResumeAllTransfers) },
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                                ) { Text("Resume All") }
                            },
                        )
                    }
                    items(resumable, key = { "res_${it.transfer_id}" }) { job ->
                        TransferJobCard(
                            job = job,
                            resumableMode = true,
                            onPause = {},
                            onResume = { onAction(CopyFiAction.ResumeTransfer(job.transfer_id)) },
                            onCancel = { onAction(CopyFiAction.CancelTransfer(job.transfer_id)) },
                        )
                    }
                }

                if (done.isNotEmpty()) {
                    item { SectionHeader("Completed (${done.size})") }
                    items(done, key = { "${it.transfer_id}_${it.finished_at}" }) { h ->
                        val tone = when (h.status) {
                            "completed" -> TagTone.Ok
                            "cancelled", "declined" -> TagTone.Neutral
                            else -> TagTone.Error
                        }
                        CopyFiCard(contentPadding = 12.dp) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    modifier = Modifier.weight(1f),
                                ) {
                                    if (h.encrypted) {
                                        Icon(
                                            imageVector = Icons.Default.Lock,
                                            contentDescription = "Protected",
                                            tint = CopyFiOk,
                                            modifier = Modifier.size(14.dp),
                                        )
                                    }
                                    Text(
                                        text = "${h.peer_name} · ${h.file_count} item(s)",
                                        style = MaterialTheme.typography.titleSmall,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                StatusTag(h.status.replaceFirstChar { it.uppercase() }, tone)
                            }
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = "${PathUtils.formatBytes(h.bytes_done)} · ${formatTime(h.finished_at)}",
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = FontFamily.Monospace,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            if (h.dest_dir.isNotBlank() && h.direction == "incoming") {
                                val savedFolder = h.dest_dir.trimEnd('/', '\\').substringAfterLast('/').substringAfterLast('\\').ifBlank { "Downloads" }
                                Text(
                                    text = "Saved to $savedFolder",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            if (h.error.isNotBlank()) {
                                Text(h.error, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                            }
                        }
                    }
                }
            }
        }

        // Bottom "View storage location >" link matching screenshot layout
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { showStorageDialog = true }
                .padding(vertical = 18.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "View storage location",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.width(2.dp))
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp),
            )
        }
    }

    if (showStorageDialog) {
        AlertDialog(
            onDismissRequest = { showStorageDialog = false },
            icon = { Icon(Icons.Default.FolderOpen, contentDescription = null, tint = HistoryAccentBlue) },
            title = { Text("Storage location") },
            text = {
                Text(
                    text = "Received files are saved in your $folderName folder. You can change it anytime in Settings.",
                    style = MaterialTheme.typography.bodyMedium,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showStorageDialog = false
                        onAction(CopyFiAction.OpenScreen(CopyFiScreen.SETTINGS))
                    },
                ) {
                    Text("Change in Settings")
                }
            },
            dismissButton = {
                TextButton(onClick = { showStorageDialog = false }) { Text("OK") }
            },
        )
    }
}

private fun formatTime(epochSec: Double): String {
    if (epochSec <= 0.0) return ""
    return SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date((epochSec * 1000.0).toLong()))
}
