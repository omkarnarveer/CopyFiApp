package com.example.copyfi.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.copyfi.ui.components.CopyFiCard
import com.example.copyfi.ui.components.EmptyStateCard
import com.example.copyfi.ui.components.SectionHeader
import com.example.copyfi.ui.components.StatusTag
import com.example.copyfi.ui.components.TagTone
import com.example.copyfi.ui.components.TransferJobCard
import com.example.copyfi.ui.state.CopyFiAction
import com.example.copyfi.ui.state.CopyFiUiState
import com.example.copyfi.ui.theme.CopyFiOk
import com.example.copyfi.util.PathUtils
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun HistoryScreen(
    state: CopyFiUiState,
    onAction: (CopyFiAction) -> Unit,
) {
    val allEmpty = state.activeTransfers.isEmpty() && state.resumableTransfers.isEmpty() && state.history.isEmpty()

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (allEmpty) {
            item {
                EmptyStateCard(
                    icon = Icons.Default.History,
                    title = "No Transfers Yet",
                    subtitle = "Active progress and completed transfers will appear here.",
                )
            }
        }

        if (state.activeTransfers.isNotEmpty()) {
            item {
                SectionHeader("Active (${state.activeTransfers.size})")
            }
            items(state.activeTransfers, key = { it.transfer_id }) { job ->
                TransferJobCard(
                    job = job,
                    resumableMode = false,
                    onPause = { onAction(CopyFiAction.PauseTransfer(job.transfer_id)) },
                    onResume = {},
                    onCancel = { onAction(CopyFiAction.CancelTransfer(job.transfer_id)) },
                )
            }
        }

        if (state.resumableTransfers.isNotEmpty()) {
            item {
                SectionHeader(
                    title = "Paused (${state.resumableTransfers.size})",
                    trailing = {
                        Button(
                            onClick = { onAction(CopyFiAction.ResumeAllTransfers) },
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                        ) { Text("Resume All") }
                    },
                )
            }
            items(state.resumableTransfers, key = { "res_${it.transfer_id}" }) { job ->
                TransferJobCard(
                    job = job,
                    resumableMode = true,
                    onPause = {},
                    onResume = { onAction(CopyFiAction.ResumeTransfer(job.transfer_id)) },
                    onCancel = { onAction(CopyFiAction.CancelTransfer(job.transfer_id)) },
                )
            }
        }

        if (state.history.isNotEmpty()) {
            item {
                SectionHeader(
                    title = "Completed (${state.history.size})",
                    trailing = {
                        OutlinedButton(
                            onClick = { onAction(CopyFiAction.ClearHistory) },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        ) {
                            Icon(Icons.Default.DeleteSweep, contentDescription = null, modifier = Modifier.size(15.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Clear")
                        }
                    },
                )
            }
            items(state.history, key = { "${it.transfer_id}_${it.finished_at}" }) { h ->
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
                                Icon(Icons.Default.Lock, contentDescription = "Encrypted", tint = CopyFiOk, modifier = Modifier.size(14.dp))
                            }
                            Text(
                                "${if (h.direction == "incoming") "↓" else "↑"} ${h.peer_name} · ${h.file_count} item(s)",
                                style = MaterialTheme.typography.titleSmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        StatusTag(h.status.replaceFirstChar { it.uppercase() }, tone)
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "${PathUtils.formatBytes(h.bytes_done)} · ${formatTime(h.finished_at)}",
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (h.dest_dir.isNotBlank() && h.direction == "incoming") {
                        val folderName = h.dest_dir.trimEnd('/', '\\').substringAfterLast('/').substringAfterLast('\\').ifBlank { "Downloads" }
                        Text(
                            "Saved to $folderName",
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

private fun formatTime(epochSec: Double): String {
    if (epochSec <= 0.0) return ""
    return SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date((epochSec * 1000.0).toLong()))
}
