package com.example.copyfi.ui.screens

import android.content.Intent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import com.example.copyfi.ui.components.CopyFiCard
import com.example.copyfi.ui.components.QrCodeCanvas
import com.example.copyfi.ui.components.StatusTag
import com.example.copyfi.ui.components.TagTone
import com.example.copyfi.ui.state.CopyFiAction
import com.example.copyfi.ui.state.CopyFiModalState
import com.example.copyfi.ui.state.CopyFiScreen
import com.example.copyfi.ui.state.CopyFiUiState
import com.example.copyfi.ui.state.DeviceItem
import com.example.copyfi.util.ClipboardHelper

/**
 * Receive screen displaying the animated radar scanner ("I want to receive")
 * with floating device bubbles, "Show QR code", and "Scan QR code".
 */
@Composable
fun ReceiveScreen(
    state: CopyFiUiState,
    onAction: (CopyFiAction) -> Unit,
) {
    val context = LocalContext.current
    val online = state.primaryIp != "127.0.0.1"
    val hasDevices = state.unifiedDevices.isNotEmpty()
    val folderLabel = remember(state.effectiveReceiveDir) {
        state.effectiveReceiveDir.trimEnd('/', '\\').substringAfterLast('/').substringAfterLast('\\').ifBlank { "Downloads" }
    }

    RadarScannerView(
        title = when {
            !online -> "Connect to a network"
            hasDevices -> "Tap a device to connect"
            else -> "Searching for devices…"
        },
        subtitle = "Tap your circle to show your QR code · Saves to $folderLabel",
        deviceName = state.config.device_name.ifBlank { "This device" },
        devices = state.unifiedDevices,
        scanning = state.scanning,
        emptyHint = if (online) {
            "Keep this screen open so nearby devices can find and send to you."
        } else {
            "Connect both devices to the same network to receive files."
        },
        isSendMode = false,
        onCenterClick = { onAction(CopyFiAction.OpenScreen(CopyFiScreen.SCAN_TO_CONNECT)) },
        onShowQrClick = { onAction(CopyFiAction.OpenScreen(CopyFiScreen.SCAN_TO_CONNECT)) },
        onDeviceClick = { item -> onAction(CopyFiAction.SendToDevice(item)) },
        onDisconnect = { item ->
            when (item) {
                is DeviceItem.PairedLanPeer -> onAction(CopyFiAction.UnpairSession(item.session.session_id))
                is DeviceItem.WebBrowserPeer -> onAction(CopyFiAction.DisconnectWebClient(item.device.ip))
                is DeviceItem.DiscoveredLanPeer -> Unit
            }
        },
        onBrowseShares = { paired ->
            onAction(CopyFiAction.BrowsePeerShares(paired.host, paired.port, paired.name))
        },
        onScanQrClick = { onAction(CopyFiAction.OpenModal(CopyFiModalState.QrScanner)) },
        extraBelowList = if (state.clipboardItems.isNotEmpty()) {
            {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = "Received Text & Links",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    for (entry in state.clipboardItems.take(5)) {
                        val urlMatch = Regex("""https?://\S+""").find(entry.text)?.value
                        CopyFiCard(contentPadding = 12.dp) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = entry.sender_name,
                                    style = MaterialTheme.typography.titleSmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false),
                                )
                                StatusTag("Text", TagTone.Blue)
                            }
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = entry.text,
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 4,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Spacer(Modifier.height(6.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(
                                    onClick = {
                                        ClipboardHelper.copyText(context, entry.text)
                                        onAction(CopyFiAction.Toast("Copied to clipboard"))
                                    },
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                                ) {
                                    Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(14.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Copy")
                                }
                                if (!urlMatch.isNullOrBlank()) {
                                    Button(
                                        onClick = {
                                            try {
                                                context.startActivity(Intent(Intent.ACTION_VIEW, urlMatch.toUri()))
                                            } catch (_: Exception) {
                                                onAction(CopyFiAction.Toast("No app found to open link"))
                                            }
                                        },
                                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                                    ) {
                                        Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null, modifier = Modifier.size(14.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text("Open")
                                    }
                                }
                            }
                        }
                    }
                }
            }
        } else null,
    )
}

/**
 * Clean dialog showing this device's scannable QR code without exposing IPs, ports, or raw URLs.
 */
@Composable
fun MyQrCodeDialog(
    state: CopyFiUiState,
    onAction: (CopyFiAction) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val dropUrl = state.qrState.url.ifBlank { state.webUrl }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = "My QR code",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
            )
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                ) {
                    Column(
                        modifier = Modifier.padding(18.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        QrCodeCanvas(
                            matrix = state.qrState.matrix,
                            modifier = Modifier
                                .size(204.dp)
                                .clickable { onAction(CopyFiAction.RotateQr) },
                        )
                        Spacer(Modifier.height(10.dp))
                        Text(
                            text = state.config.device_name,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Spacer(Modifier.height(12.dp))
                Text(
                    text = "Scan from another device to connect and send files directly.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(4.dp))
                TextButton(onClick = { onAction(CopyFiAction.RotateQr) }) {
                    Text("Can't scan? Refresh")
                }
                Spacer(Modifier.height(4.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        onClick = {
                            ClipboardHelper.copyText(context, dropUrl, "CopyFi Link")
                            onAction(CopyFiAction.Toast("Invite link copied"))
                        },
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(5.dp))
                        Text("Copy")
                    }
                    Button(
                        onClick = {
                            try {
                                val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                    type = "text/plain"
                                    putExtra(Intent.EXTRA_TEXT, dropUrl)
                                }
                                context.startActivity(Intent.createChooser(shareIntent, "Share CopyFi Link"))
                            } catch (_: Exception) {
                                onAction(CopyFiAction.Toast("Unable to open share sheet"))
                            }
                        },
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(5.dp))
                        Text("Share")
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Done") }
        },
    )
}
