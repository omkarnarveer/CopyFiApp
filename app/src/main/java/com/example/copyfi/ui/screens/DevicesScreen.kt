package com.example.copyfi.ui.screens

import android.content.Intent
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import com.example.copyfi.ui.components.CopyFiCard
import com.example.copyfi.ui.components.StatusTag
import com.example.copyfi.ui.components.TagTone
import com.example.copyfi.ui.state.CopyFiAction
import com.example.copyfi.ui.state.CopyFiModalState
import com.example.copyfi.ui.state.CopyFiUiState
import com.example.copyfi.ui.state.DeviceItem
import com.example.copyfi.util.ClipboardHelper

/**
 * Receive screen displaying the animated radar scanner ("I want to receive")
 * with floating device bubbles and a single pinned "Scan QR code" action.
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
        subtitle = "Saves to $folderLabel",
        deviceName = state.config.device_name.ifBlank { "This device" },
        devices = state.unifiedDevices,
        scanning = state.scanning,
        emptyHint = if (online) {
            "Keep this screen open or scan the sender's QR code to connect."
        } else {
            "Connect both devices to the same network to receive files."
        },
        isSendMode = false,
        onCenterClick = null,
        onShowQrClick = null,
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
