package com.example.copyfi.ui

import android.graphics.BitmapFactory
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.example.copyfi.model.OfferGroupTreeNode
import com.example.copyfi.model.OutboundHandshakeState
import com.example.copyfi.model.PairedSession
import com.example.copyfi.model.PendingHandshake
import com.example.copyfi.model.PendingTransferOffer
import com.example.copyfi.model.StorageVolumeInfo
import com.example.copyfi.ui.components.SasCodeBox
import com.example.copyfi.ui.components.StatusTag
import com.example.copyfi.ui.components.TagTone
import com.example.copyfi.ui.theme.CopyFiErr
import com.example.copyfi.ui.theme.CopyFiOk
import com.example.copyfi.util.PathUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL

@Composable
fun InboundHandshakeDialog(
    hs: PendingHandshake,
    onAccept: (roles: List<String>) -> Unit,
    onDecline: () -> Unit,
) {
    var allowReceive by remember(hs.session_id) { mutableStateOf("receive" in hs.requested_roles || hs.requested_roles.isEmpty()) }
    var allowBrowse by remember(hs.session_id) { mutableStateOf("browse" in hs.requested_roles || hs.requested_roles.isEmpty()) }
    var allowSend by remember(hs.session_id) { mutableStateOf("send" in hs.requested_roles || hs.requested_roles.isEmpty()) }

    AlertDialog(
        onDismissRequest = onDecline,
        title = { Text("Incoming Pairing Request") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    "${hs.initiator_name} (${hs.initiator_host}) wants to establish a secure DH-2048 connection.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                SasCodeBox(hs.sas_code, hs.encrypted)
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                ) {
                    Column(modifier = Modifier.padding(10.dp)) {
                        Text("Permitted Actions:", style = MaterialTheme.typography.titleSmall)
                        RoleCheckbox("Allow Receive (peer can send items here)", allowReceive) { allowReceive = it }
                        RoleCheckbox("Allow Browse Shares (view my shared folders)", allowBrowse) { allowBrowse = it }
                        RoleCheckbox("Allow Send (paired both ways)", allowSend) { allowSend = it }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val roles = buildList {
                        if (allowReceive) add("receive")
                        if (allowBrowse) add("browse")
                        if (allowSend) add("send")
                    }
                    onAccept(roles)
                },
            ) { Text("Accept & Connect") }
        },
        dismissButton = {
            TextButton(onClick = onDecline) { Text("Decline") }
        },
    )
}

@Composable
private fun RoleCheckbox(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().clickable { onChange(!checked) }.padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked = checked, onCheckedChange = onChange)
        Spacer(Modifier.width(4.dp))
        Text(label, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
fun OutboundHandshakeDialog(
    state: OutboundHandshakeState,
    onHide: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onHide,
        title = { Text("Waiting for Remote Approval") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "Ask ${state.peerName} (${state.peerHost}) to confirm this 6-digit code and click Accept:",
                    style = MaterialTheme.typography.bodyMedium,
                )
                SasCodeBox(state.sasCode, state.encrypted)
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
        },
        confirmButton = {
            TextButton(onClick = onHide) { Text("Hide") }
        },
    )
}

@Composable
fun IncomingOfferDialog(
    offer: PendingTransferOffer,
    initialDestDir: String,
    storageVolumes: List<StorageVolumeInfo>,
    pickedDestOverride: String?,
    onBrowseDest: () -> Unit,
    onAccept: (destDir: String, trustSender: Boolean) -> Unit,
    onDecline: () -> Unit,
) {
    var destDir by remember(offer.transferId, initialDestDir) { mutableStateOf(initialDestDir) }
    LaunchedEffect(pickedDestOverride) {
        if (!pickedDestOverride.isNullOrBlank()) destDir = pickedDestOverride
    }
    var trustSender by remember(offer.transferId) { mutableStateOf(false) }

    val freeBytes = remember(destDir) { PathUtils.getFreeSpaceBytes(destDir) }
    val hasEnoughSpace = freeBytes >= offer.totalBytes || freeBytes == 0L

    Dialog(onDismissRequest = onDecline) {
        Surface(
            shape = RoundedCornerShape(22.dp),
            color = MaterialTheme.colorScheme.surface,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier
                    .padding(18.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text("Incoming Transfer Offer", style = MaterialTheme.typography.titleMedium)
                Text(
                    "${offer.senderName} (${offer.senderHost}) wants to send ${offer.fileCount} item(s) — ${PathUtils.formatBytes(offer.totalBytes)}",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                if (offer.message.isNotBlank()) {
                    Surface(
                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f),
                        shape = RoundedCornerShape(10.dp),
                    ) {
                        Text(offer.message, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(10.dp))
                    }
                }

                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                ) {
                    Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Destination Folder:", style = MaterialTheme.typography.titleSmall)
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            OutlinedTextField(
                                value = destDir,
                                onValueChange = { destDir = it },
                                singleLine = true,
                                modifier = Modifier.weight(1f),
                                textStyle = MaterialTheme.typography.bodySmall,
                            )
                            OutlinedButton(onClick = onBrowseDest, contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp)) {
                                Text("Browse")
                            }
                        }
                        if (storageVolumes.isNotEmpty()) {
                            Row(
                                modifier = Modifier.horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                OutlinedButton(
                                    onClick = { destDir = initialDestDir },
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                                ) { Text("Downloads/CopyFi", style = MaterialTheme.typography.labelSmall) }
                                for (v in storageVolumes) {
                                    OutlinedButton(
                                        onClick = { destDir = "${v.path}/CopyFi" },
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                                    ) {
                                        Text("${v.name.take(14)} (${PathUtils.formatBytes(v.freeBytes)} free)", style = MaterialTheme.typography.labelSmall)
                                    }
                                }
                            }
                        }
                    }
                }

                Text("Incoming Files & Folders:", style = MaterialTheme.typography.titleSmall)
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier.fillMaxWidth().heightIn(max = 180.dp),
                ) {
                    Column(
                        modifier = Modifier.padding(8.dp).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        for (g in offer.groups) {
                            OfferGroupView(g.root, g.isDir, g.fileCount, g.totalBytes, g.children)
                        }
                    }
                }

                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Icon(
                        if (hasEnoughSpace) Icons.Default.CheckCircle else Icons.Default.ErrorOutline,
                        contentDescription = null,
                        tint = if (hasEnoughSpace) CopyFiOk else CopyFiErr,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        if (hasEnoughSpace) {
                            "Space OK — Need ${PathUtils.formatBytes(offer.totalBytes)} / Free ${PathUtils.formatBytes(freeBytes)}"
                        } else {
                            "INSUFFICIENT SPACE — Need ${PathUtils.formatBytes(offer.totalBytes)} / Free ${PathUtils.formatBytes(freeBytes)}"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = if (hasEnoughSpace) CopyFiOk else CopyFiErr,
                        fontWeight = FontWeight.SemiBold,
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth().clickable { trustSender = !trustSender },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(checked = trustSender, onCheckedChange = { trustSender = it })
                    Spacer(Modifier.width(4.dp))
                    Text("Trust ${offer.senderName} for future transfers", style = MaterialTheme.typography.bodySmall)
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(onClick = onDecline) { Text("Decline") }
                    Spacer(Modifier.width(8.dp))
                    Button(
                        onClick = { onAccept(destDir.trim(), trustSender) },
                        enabled = destDir.isNotBlank() && hasEnoughSpace,
                    ) { Text("Start Receiving →") }
                }
            }
        }
    }
}

@Composable
private fun OfferGroupView(
    root: String,
    isDir: Boolean,
    count: Int,
    totalBytes: Long,
    children: List<OfferGroupTreeNode>,
) {
    var expanded by remember { mutableStateOf(false) }
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(enabled = children.isNotEmpty()) { expanded = !expanded }
                .padding(vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                if (isDir) Icons.Default.Folder else Icons.AutoMirrored.Filled.InsertDriveFile,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(6.dp))
            Text(root, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            StatusTag("$count · ${PathUtils.formatBytes(totalBytes)}", TagTone.Blue)
            if (children.isNotEmpty()) {
                Icon(if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore, contentDescription = null, modifier = Modifier.size(18.dp))
            }
        }
        if (expanded) {
            Column(modifier = Modifier.padding(start = 16.dp)) {
                for (child in children) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 2.dp)) {
                        Icon(
                            if (child.isDir) Icons.Default.Folder else Icons.AutoMirrored.Filled.InsertDriveFile,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(15.dp),
                        )
                        Spacer(Modifier.width(5.dp))
                        val info = if (child.isDir) "${child.count} files · ${PathUtils.formatBytes(child.totalBytes)}" else PathUtils.formatBytes(child.size)
                        Text("${child.name} ($info)", style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }
    }
}

@Composable
fun ReceiveChoiceDialog(
    activeSession: PairedSession?,
    onBrowsePeerShares: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Receive Files") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    if (activeSession != null) "Connected to: ${activeSession.peer_name} (${activeSession.peer_host})"
                    else "Ready to receive from any paired peer or Web Drop browser.",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("Wait for Incoming Offer", style = MaterialTheme.typography.titleSmall)
                        Text(
                            "Stay on any screen. When the sender sends files, CopyFi pops up a folder-tree preview and storage picker.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.4f),
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Pull from Paired Peer's Shared Drives", style = MaterialTheme.typography.titleSmall)
                        Text(
                            "Browse drives & folders exposed by your PC and download directly over Wi-Fi.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        if (activeSession != null) {
                            Button(onClick = {
                                onDismiss()
                                onBrowsePeerShares()
                            }) { Text("Browse ${activeSession.peer_name} Drives →") }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } },
    )
}

@Composable
fun ConnectIpDialog(
    onDismiss: () -> Unit,
    onConnect: (String) -> Unit,
) {
    var input by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Connect by IP Address") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Enter the CopyFi PC's IP address (or IP:Port) shown in its top bar:", style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it },
                    label = { Text("IP Address or Host") },
                    placeholder = { Text("192.168.1.25:38526") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { if (input.isNotBlank()) onConnect(input.trim()) },
                enabled = input.isNotBlank(),
            ) { Text("Connect & Pair") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}

@Composable
fun RemotePreviewDialog(
    name: String,
    previewUrl: String,
    onDownload: () -> Unit,
    onDismiss: () -> Unit,
) {
    val isImage = name.substringAfterLast('.', "").lowercase() in setOf("jpg", "jpeg", "png", "gif", "webp", "bmp")
    var bitmap by remember(previewUrl) { mutableStateOf<ImageBitmap?>(null) }
    var textPreview by remember(previewUrl) { mutableStateOf<String?>(null) }
    var error by remember(previewUrl) { mutableStateOf<String?>(null) }

    LaunchedEffect(previewUrl) {
        withContext(Dispatchers.IO) {
            var conn: HttpURLConnection? = null
            try {
                conn = (URL(previewUrl).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 8000
                    readTimeout = 15000
                }
                val maxPreviewBytes = 8 * 1024 * 1024
                conn.inputStream.use { ins ->
                    val buf = ByteArray(16 * 1024)
                    val out = java.io.ByteArrayOutputStream()
                    while (out.size() < maxPreviewBytes) {
                        val n = ins.read(buf, 0, minOf(buf.size, maxPreviewBytes - out.size()))
                        if (n <= 0) break
                        out.write(buf, 0, n)
                    }
                    val bytes = out.toByteArray()
                    if (isImage) {
                        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                        if (bmp != null) bitmap = bmp.asImageBitmap()
                        else error = "Unable to decode image"
                    } else {
                        textPreview = String(bytes.copyOf(minOf(bytes.size, 80_000)), Charsets.UTF_8)
                    }
                }
            } catch (e: Exception) {
                error = e.message ?: "Preview failed"
            } finally {
                try { conn?.disconnect() } catch (_: Exception) {}
            }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(name, maxLines = 1) },
        text = {
            Column(modifier = Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                val err = error
                val bmp = bitmap
                val txt = textPreview
                when {
                    err != null -> Text(err, color = MaterialTheme.colorScheme.error)
                    bmp != null -> Image(bitmap = bmp, contentDescription = name, modifier = Modifier.fillMaxWidth())
                    txt != null -> Text(txt, style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace)
                    else -> LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            }
        },
        confirmButton = {
            Button(onClick = {
                onDownload()
                onDismiss()
            }) { Text("Download") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}

@Composable
fun SendTextDialog(
    onDismiss: () -> Unit,
    onSend: (String) -> Unit,
) {
    var text by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Send Text or Link") },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                label = { Text("Paste or type message") },
                minLines = 3,
                maxLines = 6,
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = {
            Button(
                onClick = { if (text.isNotBlank()) onSend(text.trim()) },
                enabled = text.isNotBlank(),
            ) { Text("Send") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}
