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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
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

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // 1. Clean Hero Receive Card with QR code
        item {
            CopyFiCard(contentPadding = 18.dp) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        StatusDot(if (online) CopyFiOk else CopyFiWarn)
                        Text(
                            text = if (online) "Ready to Receive" else "Waiting for Network",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = state.config.device_name,
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = "Saves to ${state.effectiveReceiveDir}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(16.dp))
                    QrCodeCanvas(
                        matrix = state.qrState.matrix,
                        modifier = Modifier
                            .size(196.dp)
                            .clickable { onAction(CopyFiAction.RotateQr) },
                    )
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = "Scan from any phone or computer browser to send files without installing the app",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(6.dp))
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = dropUrl,
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        IconButton(
                            onClick = { onAction(CopyFiAction.RotateQr) },
                            modifier = Modifier.size(28.dp),
                        ) {
                            Icon(Icons.Default.Refresh, contentDescription = "Refresh QR", modifier = Modifier.size(16.dp))
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedButton(
                            onClick = {
                                ClipboardHelper.copyText(context, dropUrl, "CopyFi Link")
                                onAction(CopyFiAction.Toast("Link copied"))
                            },
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Copy Link")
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
                            Text("Share")
                        }
                    }
                }
            }
        }

        // 2. Active Browser Connections (only shown when present)
        if (state.webClients.isNotEmpty()) {
            item {
                SectionHeader("Connected Browsers (${state.webClients.size})")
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
                            Text(wc.ip, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        OutlinedButton(
                            onClick = { onAction(CopyFiAction.DisconnectWebClient(wc.ip)) },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        ) { Text("Disconnect") }
                    }
                }
            }
        }

        // 3. Received Text & Links (only shown when present)
        if (state.clipboardItems.isNotEmpty()) {
            item {
                SectionHeader(
                    title = "Received Text & Links",
                    subtitle = "Sent from nearby devices or browsers",
                )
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
                        StatusTag(entry.transport.uppercase(), TagTone.Blue)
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
