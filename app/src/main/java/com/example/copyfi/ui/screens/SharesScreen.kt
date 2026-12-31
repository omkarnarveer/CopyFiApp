package com.example.copyfi.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderShared
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.copyfi.ui.components.CopyFiCard
import com.example.copyfi.ui.components.EmptyStateCard
import com.example.copyfi.ui.components.MacriumUsageBar
import com.example.copyfi.ui.components.StatusTag
import com.example.copyfi.ui.components.TagTone
import com.example.copyfi.ui.state.CopyFiAction
import com.example.copyfi.ui.state.CopyFiUiState
import com.example.copyfi.util.PathUtils
import java.util.Locale

@Composable
fun SharesScreen(
    state: CopyFiUiState,
    onAction: (CopyFiAction) -> Unit,
    onUploadToRemoteShare: () -> Unit,
) {
    var showMkdirDialog by remember { mutableStateOf(false) }
    var mkdirName by remember { mutableStateOf("") }
    var deleteConfirmPath by remember { mutableStateOf<String?>(null) }

    val remoteBrowser = state.remoteBrowser

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (remoteBrowser.loading) {
            item { LinearProgressIndicator(modifier = Modifier.fillMaxWidth()) }
        }
        if (remoteBrowser.error.isNotBlank()) {
            item {
                CopyFiCard {
                    Text(remoteBrowser.error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
            }
        }

        if (remoteBrowser.currentShareId.isBlank()) {
            if (remoteBrowser.shares.isEmpty() && !remoteBrowser.loading) {
                item {
                    EmptyStateCard(
                        icon = Icons.Default.FolderShared,
                        title = "No Shared Folders",
                        subtitle = "${remoteBrowser.peerName.ifBlank { "This device" }} has no shared folders enabled.",
                    )
                }
            } else {
                items(remoteBrowser.shares, key = { it.id }) { rs ->
                    CopyFiCard {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.weight(1f),
                            ) {
                                Icon(
                                    if (rs.kind == "drive") Icons.Default.Storage else Icons.Default.Folder,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                )
                                Column {
                                    Text(rs.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(
                                        "${rs.drive_type.ifBlank { rs.kind }} · ${rs.file_system}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                            StatusTag(accessLabel(rs.access), accessTone(rs.access))
                        }
                        if (rs.has_usage && rs.total > 0L) {
                            Spacer(Modifier.height(8.dp))
                            MacriumUsageBar(usedPct = rs.used_pct.toFloat())
                            Spacer(Modifier.height(4.dp))
                            Text(
                                "${PathUtils.formatBytes(rs.free)} free of ${PathUtils.formatBytes(rs.total)}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Spacer(Modifier.height(10.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = { onAction(CopyFiAction.OpenRemoteFolder(rs.id, rs.name, "")) },
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                            ) { Text("Browse") }
                            FilledTonalButton(
                                onClick = { onAction(CopyFiAction.PullRemotePath(rs.id, rs.name, "")) },
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                            ) {
                                Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Download")
                            }
                        }
                    }
                }
            }
        } else {
            item {
                CopyFiCard(contentPadding = 10.dp) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                            IconButton(
                                onClick = {
                                    val parent = remoteBrowser.currentPath.substringBeforeLast('/', "")
                                    if (remoteBrowser.currentPath.isEmpty()) {
                                        onAction(CopyFiAction.CloseRemoteFolder)
                                    } else {
                                        onAction(
                                            CopyFiAction.OpenRemoteFolder(
                                                remoteBrowser.currentShareId,
                                                remoteBrowser.currentShareName,
                                                parent,
                                            ),
                                        )
                                    }
                                },
                            ) {
                                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Up")
                            }
                            Column {
                                Text(
                                    remoteBrowser.currentShareName,
                                    style = MaterialTheme.typography.titleSmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    "/${remoteBrowser.currentPath}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        if (remoteBrowser.allowUpload) {
                            Row {
                                IconButton(onClick = { showMkdirDialog = true }) {
                                    Icon(Icons.Default.CreateNewFolder, contentDescription = "New Folder")
                                }
                                IconButton(onClick = onUploadToRemoteShare) {
                                    Icon(Icons.Default.UploadFile, contentDescription = "Upload")
                                }
                            }
                        }
                    }
                }
            }

            if (remoteBrowser.entries.isEmpty()) {
                item {
                    EmptyStateCard(
                        icon = Icons.Default.Folder,
                        title = "Empty Folder",
                        subtitle = "No files inside /${remoteBrowser.currentPath}.",
                    )
                }
            } else {
                items(remoteBrowser.entries, key = { it.path }) { e ->
                    val canPreview = !e.is_dir && isPreviewable(e.name)
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                when {
                                    e.is_dir -> onAction(
                                        CopyFiAction.OpenRemoteFolder(
                                            remoteBrowser.currentShareId,
                                            remoteBrowser.currentShareName,
                                            e.path,
                                        ),
                                    )
                                    canPreview -> onAction(CopyFiAction.PreviewRemoteFile(e.name, e.path))
                                    else -> onAction(
                                        CopyFiAction.PullRemotePath(
                                            remoteBrowser.currentShareId,
                                            e.name,
                                            e.path,
                                        ),
                                    )
                                }
                            },
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surface,
                        tonalElevation = 0.5.dp,
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                if (e.is_dir) Icons.Default.Folder else Icons.AutoMirrored.Filled.InsertDriveFile,
                                contentDescription = null,
                                tint = if (e.is_dir) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(e.name, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                if (!e.is_dir) {
                                    Text(PathUtils.formatBytes(e.size), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                            if (canPreview) {
                                IconButton(onClick = { onAction(CopyFiAction.PreviewRemoteFile(e.name, e.path)) }) {
                                    Icon(Icons.Default.Visibility, contentDescription = "Preview")
                                }
                            }
                            IconButton(
                                onClick = {
                                    onAction(CopyFiAction.PullRemotePath(remoteBrowser.currentShareId, e.name, e.path))
                                },
                            ) {
                                Icon(Icons.Default.Download, contentDescription = "Download")
                            }
                            if (remoteBrowser.allowDelete) {
                                IconButton(onClick = { deleteConfirmPath = e.path }) {
                                    Icon(Icons.Default.Delete, contentDescription = "Delete", tint = MaterialTheme.colorScheme.error)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showMkdirDialog) {
        AlertDialog(
            onDismissRequest = { showMkdirDialog = false },
            title = { Text("Create Folder") },
            text = {
                OutlinedTextField(
                    value = mkdirName,
                    onValueChange = { mkdirName = it },
                    label = { Text("Folder name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        onAction(CopyFiAction.CreateRemoteFolder(mkdirName))
                        mkdirName = ""
                        showMkdirDialog = false
                    },
                    enabled = mkdirName.isNotBlank(),
                ) { Text("Create") }
            },
            dismissButton = { TextButton(onClick = { showMkdirDialog = false }) { Text("Cancel") } },
        )
    }

    deleteConfirmPath?.let { delPath ->
        AlertDialog(
            onDismissRequest = { deleteConfirmPath = null },
            title = { Text("Delete Item?") },
            text = { Text("Delete \"$delPath\" on ${remoteBrowser.peerName}?") },
            confirmButton = {
                Button(
                    onClick = {
                        onAction(CopyFiAction.DeleteRemoteItem(delPath))
                        deleteConfirmPath = null
                    },
                ) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { deleteConfirmPath = null }) { Text("Cancel") } },
        )
    }
}

private fun accessLabel(acc: String): String = when (acc) {
    "full" -> "Full Access"
    "read_write" -> "Read + Write"
    else -> "Read-Only"
}

private fun accessTone(acc: String): TagTone = when (acc) {
    "full" -> TagTone.Warn
    "read_write" -> TagTone.Ok
    else -> TagTone.Blue
}

private fun isPreviewable(name: String): Boolean {
    val ext = name.substringAfterLast('.', "").lowercase(Locale.US)
    return ext in setOf("jpg", "jpeg", "png", "gif", "webp", "bmp", "txt", "md", "json", "csv", "log", "xml")
}
