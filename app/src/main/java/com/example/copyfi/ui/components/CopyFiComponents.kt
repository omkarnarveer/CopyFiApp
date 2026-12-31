package com.example.copyfi.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Cancel
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.TextUnitType
import androidx.compose.ui.unit.dp
import com.example.copyfi.model.TransferJob
import com.example.copyfi.ui.state.ConnectionBannerState
import com.example.copyfi.ui.theme.CopyFiBlue
import com.example.copyfi.ui.theme.CopyFiErr
import com.example.copyfi.ui.theme.CopyFiOk
import com.example.copyfi.ui.theme.CopyFiTeal
import com.example.copyfi.ui.theme.CopyFiWarn
import com.example.copyfi.util.PathUtils

enum class TagTone { Neutral, Blue, Ok, Warn, Error }

@Composable
fun tagToneColors(tone: TagTone): Pair<Color, Color> = when (tone) {
    TagTone.Ok -> CopyFiOk.copy(alpha = 0.14f) to CopyFiOk
    TagTone.Warn -> CopyFiWarn.copy(alpha = 0.15f) to CopyFiWarn
    TagTone.Error -> CopyFiErr.copy(alpha = 0.14f) to CopyFiErr
    TagTone.Blue -> CopyFiBlue.copy(alpha = 0.14f) to CopyFiBlue
    TagTone.Neutral -> MaterialTheme.colorScheme.surfaceVariant to MaterialTheme.colorScheme.onSurfaceVariant
}

@Composable
fun CopyFiBrandMark(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .size(34.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(Brush.linearGradient(listOf(CopyFiBlue, CopyFiTeal))),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = Icons.Default.SwapHoriz,
            contentDescription = null,
            tint = Color.White,
            modifier = Modifier.size(20.dp),
        )
    }
}

@Composable
fun CopyFiCard(
    modifier: Modifier = Modifier,
    borderColor: Color = MaterialTheme.colorScheme.outlineVariant,
    containerColor: Color = MaterialTheme.colorScheme.surface,
    contentPadding: Dp = 15.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = containerColor),
        border = BorderStroke(1.dp, borderColor),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.5.dp),
    ) {
        Column(modifier = Modifier.padding(contentPadding), content = content)
    }
}

@Composable
fun StatusTag(
    text: String,
    tone: TagTone = TagTone.Neutral,
    modifier: Modifier = Modifier,
) {
    val (bg, fg) = tagToneColors(tone)
    Surface(
        modifier = modifier,
        color = bg,
        shape = RoundedCornerShape(999.dp),
    ) {
        Text(
            text = text,
            color = fg,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 3.5.dp),
        )
    }
}

@Composable
fun StatusDot(color: Color, size: Dp = 9.dp) {
    Box(
        modifier = Modifier
            .size(size)
            .clip(CircleShape)
            .background(color),
    )
}

@Composable
fun CopyFiConnectionStrip(
    state: ConnectionBannerState,
    onOpenDevices: () -> Unit,
    onDisconnect: (String) -> Unit,
) {
    val accent = when (state) {
        is ConnectionBannerState.Paired -> CopyFiOk
        is ConnectionBannerState.WebDrop -> CopyFiBlue
        is ConnectionBannerState.Unpaired -> CopyFiWarn
    }
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 4.dp),
        shape = RoundedCornerShape(14.dp),
        color = accent.copy(alpha = 0.08f),
        border = BorderStroke(1.dp, accent.copy(alpha = 0.28f)),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onOpenDevices)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            StatusDot(accent)
            when (state) {
                is ConnectionBannerState.Paired -> {
                    val s = state.session
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "${s.peer_name} (${s.peer_host})",
                            style = MaterialTheme.typography.labelLarge,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = "Paired · Code ${s.sas_code} · ${if (s.encrypted) "AES-256-GCM" else "HMAC"}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    OutlinedButton(
                        onClick = { onDisconnect(s.session_id) },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                    ) { Text("Unpair", style = MaterialTheme.typography.labelSmall) }
                }
                is ConnectionBannerState.WebDrop -> {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Web Drop: ${state.client.name} (${state.client.ip})", style = MaterialTheme.typography.labelLarge)
                        Text(
                            "Browser session active · ready to exchange",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                is ConnectionBannerState.Unpaired -> {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Not Paired", style = MaterialTheme.typography.labelLarge)
                        Text(
                            if (state.discoveredCount > 0) "${state.discoveredCount} CopyFi device(s) online · Tap to select"
                            else "Open Devices or scan QR to pair securely",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    FilledTonalButton(
                        onClick = onOpenDevices,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                    ) { Text("Select", style = MaterialTheme.typography.labelMedium) }
                }
            }
        }
    }
}

@Composable
fun CopyFiAlertStrip(
    tone: TagTone,
    message: String,
    primaryLabel: String,
    onPrimary: () -> Unit,
    secondaryLabel: String? = null,
    onSecondary: (() -> Unit)? = null,
) {
    val (_, fg) = tagToneColors(tone)
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 3.dp),
        shape = RoundedCornerShape(12.dp),
        color = fg.copy(alpha = 0.12f),
        border = BorderStroke(1.dp, fg.copy(alpha = 0.35f)),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (secondaryLabel != null && onSecondary != null) {
                OutlinedButton(
                    onClick = onSecondary,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                ) { Text(secondaryLabel, style = MaterialTheme.typography.labelSmall) }
            }
            Button(
                onClick = onPrimary,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
            ) { Text(primaryLabel, style = MaterialTheme.typography.labelSmall) }
        }
    }
}

@Composable
fun SectionHeader(
    title: String,
    subtitle: String = "",
    trailing: @Composable (() -> Unit)? = null,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            if (subtitle.isNotBlank()) {
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (trailing != null) {
            Spacer(Modifier.width(8.dp))
            trailing()
        }
    }
}

@Composable
fun EmptyStateCard(
    icon: ImageVector,
    title: String,
    subtitle: String,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) {
    CopyFiCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.6f),
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(10.dp).size(22.dp),
                )
            }
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(title, style = MaterialTheme.typography.titleSmall)
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (actionLabel != null && onAction != null) {
            Spacer(Modifier.height(10.dp))
            FilledTonalButton(onClick = onAction, modifier = Modifier.fillMaxWidth()) {
                Text(actionLabel)
            }
        }
    }
}

@Composable
fun CopyableEndpointRow(
    title: String,
    url: String,
    onCopy: () -> Unit,
    onShare: (() -> Unit)? = null,
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.labelMedium)
                Text(
                    text = url,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            IconButton(onClick = onCopy, modifier = Modifier.size(34.dp)) {
                Icon(Icons.Default.ContentCopy, contentDescription = "Copy URL", modifier = Modifier.size(18.dp))
            }
            if (onShare != null) {
                IconButton(onClick = onShare, modifier = Modifier.size(34.dp)) {
                    Icon(Icons.Default.Share, contentDescription = "Share URL", modifier = Modifier.size(18.dp))
                }
            }
        }
    }
}

@Composable
fun LabeledDropdownSelector(
    buttonText: String,
    options: List<Pair<String, String>>,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
    fullWidth: Boolean = false,
) {
    var expanded by remember { mutableStateOf(false) }
    Box(modifier = modifier) {
        OutlinedButton(
            onClick = { expanded = true },
            modifier = if (fullWidth) Modifier.fillMaxWidth() else Modifier,
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
        ) {
            Text(
                text = buttonText,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = if (fullWidth) Modifier.weight(1f) else Modifier,
            )
            Spacer(Modifier.width(4.dp))
            Icon(Icons.Default.ArrowDropDown, contentDescription = null, modifier = Modifier.size(18.dp))
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            for ((key, label) in options) {
                DropdownMenuItem(
                    text = { Text(label) },
                    onClick = {
                        expanded = false
                        onSelect(key)
                    },
                )
            }
        }
    }
}

@Composable
fun SettingSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(12.dp))
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
fun TransferJobCard(
    job: TransferJob,
    resumableMode: Boolean,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onCancel: () -> Unit,
) {
    val frac = if (job.total_bytes > 0L) (job.bytes_done.toFloat() / job.total_bytes.toFloat()).coerceIn(0f, 1f) else 0f
    CopyFiCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "${if (job.direction == "incoming") "↓ Receiving from" else "↑ Sending to"} ${job.peer_name}",
                style = MaterialTheme.typography.titleSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                if (job.encrypted) StatusTag("AES-256", TagTone.Ok)
                if (resumableMode) StatusTag(job.status.uppercase(), TagTone.Warn)
                else StatusTag(job.transport.uppercase(), TagTone.Blue)
            }
        }
        Spacer(Modifier.height(4.dp))
        val detailLine = if (resumableMode && job.error.isNotBlank()) job.error else job.current_file.ifBlank { job.status }
        Text(
            text = detailLine,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(8.dp))
        LinearProgressIndicator(
            progress = { frac },
            modifier = Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(4.dp)),
        )
        Spacer(Modifier.height(6.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = "${PathUtils.formatBytes(job.bytes_done)} / ${PathUtils.formatBytes(job.total_bytes)} (${(frac * 100).toInt()}%)",
                style = MaterialTheme.typography.labelSmall,
                fontFamily = FontFamily.Monospace,
            )
            Text(
                text = if (resumableMode) "${job.files_done}/${job.file_count} files"
                else "${PathUtils.formatSpeed(job.speed)} · ETA ${PathUtils.formatEta(job.eta)}",
                style = MaterialTheme.typography.labelSmall,
                fontFamily = FontFamily.Monospace,
            )
        }
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (resumableMode) {
                Button(onClick = onResume, contentPadding = PaddingValues(horizontal = 14.dp, vertical = 4.dp)) {
                    Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Resume")
                }
                OutlinedButton(onClick = onCancel, contentPadding = PaddingValues(horizontal = 14.dp, vertical = 4.dp)) {
                    Text("Discard")
                }
            } else {
                FilledTonalButton(onClick = onPause, contentPadding = PaddingValues(horizontal = 14.dp, vertical = 4.dp)) {
                    Icon(Icons.Default.Pause, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Pause")
                }
                OutlinedButton(onClick = onCancel, contentPadding = PaddingValues(horizontal = 14.dp, vertical = 4.dp)) {
                    Icon(Icons.Default.Cancel, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Cancel")
                }
            }
        }
    }
}

@Composable
fun QrCodeCanvas(
    matrix: List<List<Boolean>>,
    modifier: Modifier = Modifier,
    darkColor: Color = Color(0xFF0E1726),
    lightColor: Color = Color.White,
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        color = lightColor,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Box(
            modifier = Modifier.padding(10.dp),
            contentAlignment = Alignment.Center,
        ) {
            if (matrix.isEmpty()) {
                Text("QR unavailable", style = MaterialTheme.typography.bodySmall, color = Color.Gray)
            } else {
                Canvas(modifier = Modifier.matchParentSize()) {
                    val n = matrix.size
                    val border = 2
                    val total = n + border * 2
                    val cell = minOf(size.width, size.height) / total.toFloat()
                    val offsetX = (size.width - cell * total) / 2f
                    val offsetY = (size.height - cell * total) / 2f
                    drawRect(color = lightColor)
                    for (r in 0 until n) {
                        val row = matrix[r]
                        for (c in 0 until n) {
                            if (row[c]) {
                                drawRect(
                                    color = darkColor,
                                    topLeft = Offset(offsetX + (c + border) * cell, offsetY + (r + border) * cell),
                                    size = Size(cell + 0.35f, cell + 0.35f),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun MacriumUsageBar(
    usedPct: Float,
    modifier: Modifier = Modifier,
) {
    val pct = usedPct.coerceIn(0f, 100f) / 100f
    val brush = if (usedPct >= 85f) {
        Brush.horizontalGradient(listOf(CopyFiWarn, CopyFiErr))
    } else {
        Brush.horizontalGradient(listOf(CopyFiBlue, CopyFiTeal))
    }
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(9.dp)
            .clip(RoundedCornerShape(5.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant),
    ) {
        if (pct > 0f) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(pct)
                    .height(9.dp)
                    .clip(RoundedCornerShape(5.dp))
                    .background(brush),
            )
        }
    }
}

@Composable
fun SasCodeBox(sasCode: String, encrypted: Boolean) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = CopyFiBlue.copy(alpha = 0.08f),
        border = BorderStroke(1.dp, CopyFiBlue.copy(alpha = 0.3f)),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                "Verify this 6-digit code matches the other device:",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = sasCode,
                style = MaterialTheme.typography.headlineMedium.copy(
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.ExtraBold,
                    letterSpacing = TextUnit(3f, TextUnitType.Sp),
                ),
                color = MaterialTheme.colorScheme.primary,
            )
            Spacer(Modifier.height(4.dp))
            StatusTag(
                text = if (encrypted) "AES-256-GCM Encrypted Session" else "HMAC-SHA256 Authenticated",
                tone = if (encrypted) TagTone.Ok else TagTone.Blue,
            )
        }
    }
}
