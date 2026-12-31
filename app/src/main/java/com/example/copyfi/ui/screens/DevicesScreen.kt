package com.example.copyfi.ui.screens

import android.content.Intent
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
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.LinkOff
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalContext
import androidx.core.net.toUri
import com.example.copyfi.ui.components.CopyFiCard
import com.example.copyfi.ui.components.QrCodeCanvas
import com.example.copyfi.ui.components.SectionHeader
import com.example.copyfi.ui.components.StatusDot
import com.example.copyfi.ui.components.StatusTag
import com.example.copyfi.ui.components.TagTone
import com.example.copyfi.ui.state.CopyFiAction
import com.example.copyfi.ui.state.CopyFiUiState
import com.example.copyfi.ui.theme.CopyFiOk
import com.example.copyfi.ui.theme.CopyFiWarn
import com.example.copyfi.util.ClipboardHelper

@Composable
fun ReceiveScreen(
    state: CopyFiUiState,
    onAction: (CopyFiAction) -> Unit,
) {
    val context = LocalContext.current
    val dropUrl = state.qrState.url.ifBlank { state.webUrl }
    val online = state.primaryIp != "127.0.0.1"
    val folderLabel = remember(state.effectiveReceiveDir) {
        state.effectiveReceiveDir.trimEnd('/', '\\').substringAfterLast('/').substringAfterLast('\\').ifBlank { "Downloads" }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        // EasyShare-inspired minimalist Receive / QR screen (zero IP, port, or raw URL text shown)
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 12.dp, bottom = 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    StatusDot(if (online) CopyFiOk else CopyFiWarn)
                    Text(
                        text = if (online) "Waiting for a device to connect…" else "Connect to a network to receive",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        textAlign = TextAlign.Center,
                    )
                }
                Spacer(Modifier.height(22.dp))
                Surface(
                    shape = RoundedCornerShape(24.dp),
                    color = MaterialTheme.colorScheme.surface,
                    tonalElevation = 1.dp,
                    shadowElevation = 2.dp,
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 24.dp, vertical = 22.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        QrCodeCanvas(
                            matrix = state.qrState.matrix,
                            modifier = Modifier
                                .size(216.dp)
                                .clickable { onAction(CopyFiAction.RotateQr) },
                        )
                        Spacer(Modifier.height(14.dp))
                        Text(
                            text = state.config.device_name,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Spacer(Modifier.height(18.dp))
                Text(
                    text = "Open CopyFi on the other device or scan this QR code to connect. Incoming files save to $folderLabel.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(horizontal = 12.dp),
                )
                Spacer(Modifier.height(10.dp))
                TextButton(onClick = { onAction(CopyFiAction.RotateQr) }) {
                    Text("Can't scan? Refresh")
                }
                Spacer(Modifier.height(4.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(0.9f),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    OutlinedButton(
                        onClick = {
                            ClipboardHelper.copyText(context, dropUrl, "CopyFi Link")
                            onAction(CopyFiAction.Toast("Invite link copied"))
                        },
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Copy link")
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
                        Spacer(Modifier.width(6.dp))
                        Text("Share link")
                    }
                }
            }
        }

        // Connected Browsers (no IP displayed)
        if (state.webClients.isNotEmpty()) {
            item {
                SectionHeader("Connected (${state.webClients.size})")
            }
            items(state.webClients, key = { "${it.ip}_${it.client_id}" }) { wc ->
                CopyFiCard(contentPadding = 12.dp) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(Icons.Default.Public, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Column(modifier = Modifier.weight(1f)) {
                            Text(wc.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("Web browser", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        OutlinedButton(
                            onClick = { onAction(CopyFiAction.DisconnectWebClient(wc.ip)) },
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

        // Received Text & Links
        if (state.clipboardItems.isNotEmpty()) {
            item {
                SectionHeader("Received Text & Links")
            }
            items(state.clipboardItems.take(15), key = { it.id.ifBlank { "${it.timestamp}_${it.text.hashCode()}" } }) { entry ->
                val urlMatch = remember(entry.text) { Regex("""https?://\S+""").find(entry.text)?.value }
                CopyFiCard(contentPadding = 12.dp) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(entry.sender_name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        StatusTag("Text", TagTone.Blue)
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(entry.text, style = MaterialTheme.typography.bodySmall, maxLines = 5, overflow = TextOverflow.Ellipsis)
                    Spacer(Modifier.height(8.dp))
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
                            FilledTonalButton(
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
}
