package com.example.copyfi.ui.screens

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Computer
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Devices
import androidx.compose.material.icons.filled.FileOpen
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.LinkOff
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.TextFields
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.copyfi.ui.components.CopyFiCard
import com.example.copyfi.ui.components.EmptyStateCard
import com.example.copyfi.ui.components.SectionHeader
import com.example.copyfi.ui.components.StatusDot
import com.example.copyfi.ui.components.StatusTag
import com.example.copyfi.ui.state.CopyFiAction
import com.example.copyfi.ui.state.CopyFiModalState
import com.example.copyfi.ui.state.CopyFiUiState
import com.example.copyfi.ui.state.DeviceItem
import com.example.copyfi.ui.theme.CopyFiBlue
import com.example.copyfi.ui.theme.CopyFiOk
import com.example.copyfi.ui.theme.CopyFiTeal
import com.example.copyfi.util.PathUtils

@Composable
fun SendScreen(
    state: CopyFiUiState,
    onAction: (CopyFiAction) -> Unit,
    onPickFiles: () -> Unit,
    onPickMedia: () -> Unit,
    onPickFolder: () -> Unit,
) {
    var noteText by remember { mutableStateOf("") }
    val includedCount = state.stagedCount
    val includedBytes = remember(state.queuedItems) {
        state.queuedItems.filter { it.included }.sumOf { it.size }
    }
    val activeTargetName = when {
        state.activeSession != null -> state.activeSession.peer_name
        state.webClients.isNotEmpty() -> state.webClients.first().name
        else -> null
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // 1. Compact connected device banner with explicit Disconnect
        state.activeSession?.let { active ->
            item {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = CopyFiOk.copy(alpha = 0.09f),
                    border = BorderStroke(1.dp, CopyFiOk.copy(alpha = 0.30f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        StatusDot(CopyFiOk)
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = active.peer_name,
                                style = MaterialTheme.typography.titleSmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = if (active.encrypted) "Connected · Encrypted" else "Connected",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        OutlinedButton(
                            onClick = { onAction(CopyFiAction.UnpairSession(active.session_id)) },
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        ) {
                            Icon(Icons.Default.LinkOff, contentDescription = null, modifier = Modifier.size(15.dp))
                            Spacer(Modifier.width(5.dp))
                            Text("Disconnect", style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
            }
        }

        // 2. Fresh EasyShare-inspired hero picker card
        item {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(22.dp))
                    .background(Brush.linearGradient(listOf(CopyFiBlue, CopyFiTeal)))
                    .padding(16.dp),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Send Files",
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.Bold,
                                color = Color.White,
                            )
                            Text(
                                text = if (includedCount > 0) {
                                    "$includedCount selected · ${PathUtils.formatBytes(includedBytes)}"
                                } else {
                                    "Fast, private local transfer"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = Color.White.copy(alpha = 0.88f),
                            )
                        }
                        Surface(
                            onClick = { onAction(CopyFiAction.OpenModal(CopyFiModalState.SendText)) },
                            shape = RoundedCornerShape(999.dp),
                            color = Color.White.copy(alpha = 0.2f),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                            ) {
                                Icon(Icons.Default.TextFields, contentDescription = null, tint = Color.White, modifier = Modifier.size(15.dp))
                                Text("Text", color = Color.White, style = MaterialTheme.typography.labelMedium)
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        HeroPickerTile(Icons.Default.FileOpen, "Files", Modifier.weight(1f), onPickFiles)
                        HeroPickerTile(Icons.Default.PhotoLibrary, "Photos", Modifier.weight(1f), onPickMedia)
                        HeroPickerTile(Icons.Default.CreateNewFolder, "Folder", Modifier.weight(1f), onPickFolder)
                    }
                }
            }
        }

        // 3. Staged selection (automatically cleared right after sending!)
        if (state.queuedItems.isNotEmpty()) {
            item {
                CopyFiCard(contentPadding = 12.dp) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "Ready to send ($includedCount)",
                            style = MaterialTheme.typography.titleSmall,
                        )
                        TextButton(
                            onClick = { onAction(CopyFiAction.ClearQueue) },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                        ) {
                            Icon(Icons.Default.Clear, contentDescription = null, modifier = Modifier.size(15.dp))
                            Spacer(Modifier.width(3.dp))
                            Text("Clear")
                        }
                    }
                    for (q in state.queuedItems.take(20)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(
                                checked = q.included,
                                onCheckedChange = { onAction(CopyFiAction.ToggleQueueItem(q.id)) },
                                modifier = Modifier.size(30.dp),
                            )
                            Icon(
                                if (q.isDir) Icons.Default.Folder else Icons.AutoMirrored.Filled.InsertDriveFile,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(17.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    q.relPath,
                                    style = MaterialTheme.typography.bodySmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    PathUtils.formatBytes(q.size),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            IconButton(
                                onClick = { onAction(CopyFiAction.RemoveQueueItem(q.id)) },
                                modifier = Modifier.size(28.dp),
                            ) {
                                Icon(Icons.Default.DeleteOutline, contentDescription = "Remove", modifier = Modifier.size(16.dp))
                            }
                        }
                    }
                    if (state.queuedItems.size > 20) {
                        Text(
                            "+ ${state.queuedItems.size - 20} more item(s)",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    OutlinedTextField(
                        value = noteText,
                        onValueChange = { noteText = it },
                        label = { Text("Add a note (optional)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(8.dp))
                    Button(
                        onClick = {
                            val msg = noteText
                            noteText = ""
                            onAction(CopyFiAction.SendQueue(msg))
                        },
                        enabled = includedCount > 0 && activeTargetName != null,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(Icons.AutoMirrored.Filled.Send, contentDescription = null, modifier = Modifier.size(17.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(
                            if (activeTargetName != null) "Send to $activeTargetName"
                            else "Select a device below",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }

        // 4. Nearby Devices (zero IPs or ports displayed)
        item {
            SectionHeader(
                title = "Nearby Devices",
                subtitle = if (state.scanning) "Looking for nearby devices…"
                else "Tap a device to connect or send",
                trailing = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(
                            onClick = { onAction(CopyFiAction.OpenModal(CopyFiModalState.QrScanner)) },
                            modifier = Modifier.size(34.dp),
                        ) {
                            Icon(Icons.Default.QrCodeScanner, contentDescription = "Scan QR")
                        }
                        IconButton(
                            onClick = { onAction(CopyFiAction.ScanLan) },
                            modifier = Modifier.size(34.dp),
                        ) {
                            Icon(Icons.Default.Refresh, contentDescription = "Refresh devices")
                        }
                    }
                },
            )
            if (state.scanning) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth().padding(top = 4.dp))
            }
        }

        if (state.unifiedDevices.isEmpty()) {
            item {
                EmptyStateCard(
                    icon = Icons.Default.Devices,
                    title = "No Devices Found Yet",
                    subtitle = "Open CopyFi on the other device on the same network, or scan its QR code.",
                    actionLabel = "Scan Again",
                    onAction = { onAction(CopyFiAction.ScanLan) },
                )
            }
        } else {
            items(state.unifiedDevices, key = { it.stableKey }) { item ->
                CleanDeviceCard(
                    item = item,
                    hasStagedItems = includedCount > 0,
                    noteText = noteText,
                    onClearNote = { noteText = "" },
                    onAction = onAction,
                )
            }
        }
    }
}

@Composable
private fun HeroPickerTile(
    icon: ImageVector,
    label: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Surface(
        modifier = modifier
            .height(74.dp)
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(16.dp),
        color = Color.White.copy(alpha = 0.2f),
        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.26f)),
    ) {
        Column(
            modifier = Modifier.padding(8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Icon(icon, contentDescription = label, tint = Color.White, modifier = Modifier.size(24.dp))
            Spacer(Modifier.height(5.dp))
            Text(label, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold, color = Color.White, maxLines = 1)
        }
    }
}

@Composable
private fun CleanDeviceCard(
    item: DeviceItem,
    hasStagedItems: Boolean,
    noteText: String,
    onClearNote: () -> Unit,
    onAction: (CopyFiAction) -> Unit,
) {
    val icon = when (item) {
        is DeviceItem.PairedLanPeer -> if (item.isAndroid) Icons.Default.PhoneAndroid else Icons.Default.Computer
        is DeviceItem.DiscoveredLanPeer -> if (item.device.os.equals("Android", true)) Icons.Default.PhoneAndroid else Icons.Default.Computer
        is DeviceItem.WebBrowserPeer -> Icons.Default.Public
    }

    CopyFiCard(contentPadding = 13.dp) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceVariant,
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(9.dp).size(22.dp),
                )
            }
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = item.name,
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    StatusTag(item.badgeText, item.badgeTone)
                }
                Text(
                    text = item.subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Spacer(Modifier.height(10.dp))

        when (item) {
            is DeviceItem.PairedLanPeer -> {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (hasStagedItems) {
                        Button(
                            onClick = {
                                val msg = noteText
                                onClearNote()
                                onAction(CopyFiAction.SendQueueToPaired(item.session, msg))
                            },
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                        ) {
                            Icon(Icons.AutoMirrored.Filled.Send, contentDescription = null, modifier = Modifier.size(15.dp))
                            Spacer(Modifier.width(5.dp))
                            Text("Send")
                        }
                    } else if (!item.isActive) {
                        FilledTonalButton(
                            onClick = { onAction(CopyFiAction.SelectSession(item.session.session_id)) },
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                        ) { Text("Select") }
                    }
                    if ("browse" in item.session.roles) {
                        OutlinedButton(
                            onClick = { onAction(CopyFiAction.BrowsePeerShares(item.host, item.port, item.name)) },
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        ) {
                            Icon(Icons.Default.FolderOpen, contentDescription = null, modifier = Modifier.size(15.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Files")
                        }
                    }
                    Spacer(Modifier.weight(1f))
                    OutlinedButton(
                        onClick = { onAction(CopyFiAction.UnpairSession(item.session.session_id)) },
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    ) {
                        Icon(Icons.Default.LinkOff, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Disconnect", style = MaterialTheme.typography.labelMedium)
                    }
                }
            }

            is DeviceItem.DiscoveredLanPeer -> {
                Button(
                    onClick = { onAction(CopyFiAction.PairLanDevice(item.device)) },
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                ) {
                    Icon(Icons.Default.Link, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(5.dp))
                    Text("Connect")
                }
            }

            is DeviceItem.WebBrowserPeer -> {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = { onAction(CopyFiAction.SendQueueToWebClient(item.device)) },
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                    ) {
                        Icon(Icons.AutoMirrored.Filled.Send, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(5.dp))
                        Text("Send")
                    }
                    OutlinedButton(
                        onClick = { onAction(CopyFiAction.DisconnectWebClient(item.device.ip)) },
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    ) {
                        Icon(Icons.Default.LinkOff, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Disconnect", style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        }
    }
}
