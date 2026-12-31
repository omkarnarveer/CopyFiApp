package com.example.copyfi.ui.screens

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Computer
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.LinkOff
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.QrCode2
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.copyfi.ui.components.CopyFiCard
import com.example.copyfi.ui.components.StatusDot
import com.example.copyfi.ui.components.StatusTag
import com.example.copyfi.ui.state.CopyFiAction
import com.example.copyfi.ui.state.CopyFiModalState
import com.example.copyfi.ui.state.CopyFiScreen
import com.example.copyfi.ui.state.CopyFiUiState
import com.example.copyfi.ui.state.DeviceItem
import com.example.copyfi.ui.theme.CopyFiOk
import com.example.copyfi.util.PathUtils
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

private val EasyShareBlue = Color(0xFF477BFF)
private val SendCardStart = Color(0xFF44C7C9)
private val SendCardMid = Color(0xFF39C1E3)
private val SendCardEnd = Color(0xFF5CEAE7)
private val ReceiveCardStart = Color(0xFF819AF3)
private val ReceiveCardMid = Color(0xFF7B90EC)
private val ReceiveCardEnd = Color(0xFF9FB4FA)

private val OrbitAnglesDeg = listOf(-40.0, -140.0, 148.0, 32.0, -90.0, 90.0)

/**
 * Ambient translucent circular arcs rendered behind the Home screen.
 */
@Composable
fun HomeBackgroundBackdrop(modifier: Modifier = Modifier) {
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val arcColor = if (isDark) Color.White.copy(alpha = 0.04f) else Color.White.copy(alpha = 0.68f)
    val softTint = if (isDark) Color(0xFF477BFF).copy(alpha = 0.07f) else Color(0xFFE7ECF8).copy(alpha = 0.85f)

    Canvas(modifier = modifier.fillMaxSize()) {
        drawRect(color = if (isDark) Color(0xFF0A0F1A) else Color(0xFFF3F5F9))
        drawCircle(
            color = arcColor,
            radius = size.width * 0.72f,
            center = Offset(size.width * 0.08f, size.height * 0.16f),
        )
        drawCircle(
            color = softTint,
            radius = size.width * 0.62f,
            center = Offset(size.width * 0.92f, size.height * 0.44f),
        )
        drawCircle(
            color = arcColor,
            radius = size.width * 0.58f,
            center = Offset(size.width * 0.98f, size.height * 0.48f),
        )
    }
}

@Composable
fun HomeScreen(
    state: CopyFiUiState,
    onAction: (CopyFiAction) -> Unit,
) {
    val connectedPeer = state.activeSession
    val firstWebClient = state.webClients.firstOrNull()

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val minContentHeight = maxHeight
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = minContentHeight)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 22.dp, vertical = 18.dp),
            verticalArrangement = Arrangement.Bottom,
        ) {
            if (connectedPeer != null || firstWebClient != null) {
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.92f),
                    border = BorderStroke(1.dp, CopyFiOk.copy(alpha = 0.35f)),
                    modifier = Modifier.padding(bottom = 28.dp),
                ) {
                    Row(
                        modifier = Modifier.padding(start = 14.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        StatusDot(CopyFiOk)
                        Text(
                            text = connectedPeer?.peer_name ?: firstWebClient?.name.orEmpty(),
                            style = MaterialTheme.typography.labelLarge,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        TextButton(
                            onClick = {
                                if (connectedPeer != null) {
                                    onAction(CopyFiAction.UnpairSession(connectedPeer.session_id))
                                } else if (firstWebClient != null) {
                                    onAction(CopyFiAction.DisconnectWebClient(firstWebClient.ip))
                                }
                            },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Default.LinkOff,
                                contentDescription = null,
                                modifier = Modifier.size(15.dp),
                            )
                            Spacer(Modifier.width(4.dp))
                            Text("Disconnect", style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
            } else {
                Spacer(Modifier.height(48.dp))
            }

            Text(
                text = "Fast & private across nearby devices",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = "Efficient transfer across\ndevices.",
                style = MaterialTheme.typography.headlineMedium.copy(
                    fontSize = 27.sp,
                    lineHeight = 34.sp,
                    fontWeight = FontWeight.Medium,
                    letterSpacing = (-0.3).sp,
                ),
                color = MaterialTheme.colorScheme.onBackground,
            )
            Spacer(Modifier.height(28.dp))

            HomeGradientActionCard(
                title = "Device clone",
                subtitle = "Migrate data to the new device with one tap",
                gradient = listOf(SendCardStart, SendCardMid, SendCardEnd),
                isWaveDecor = true,
                onClick = { onAction(CopyFiAction.OpenScreen(CopyFiScreen.DEVICE_CLONE)) },
            )
            Spacer(Modifier.height(18.dp))
            HomeGradientActionCard(
                title = "File transfer",
                subtitle = if (state.stagedCount > 0) {
                    "${state.stagedCount} item(s) selected · Transfer across systems"
                } else {
                    "Transfer files across systems"
                },
                gradient = listOf(ReceiveCardStart, ReceiveCardMid, ReceiveCardEnd),
                isWaveDecor = false,
                onClick = { onAction(CopyFiAction.OpenScreen(CopyFiScreen.FILE_TRANSFER)) },
            )
            Spacer(Modifier.height(28.dp))
        }
    }
}

@Composable
private fun HomeGradientActionCard(
    title: String,
    subtitle: String,
    gradient: List<Color>,
    isWaveDecor: Boolean,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(22.dp)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(148.dp)
            .clip(shape)
            .background(Brush.linearGradient(colors = gradient))
            .clickable(onClick = onClick),
    ) {
        Canvas(modifier = Modifier.matchParentSize()) {
            if (isWaveDecor) {
                drawCircle(
                    color = Color.White.copy(alpha = 0.14f),
                    radius = size.height * 0.92f,
                    center = Offset(size.width * 0.96f, size.height * 0.95f),
                )
                drawCircle(
                    color = Color.White.copy(alpha = 0.22f),
                    radius = size.height * 0.56f,
                    center = Offset(size.width * 0.84f, size.height * 0.72f),
                    style = Stroke(width = 2.dp.toPx()),
                )
                drawCircle(
                    color = Color.White.copy(alpha = 0.18f),
                    radius = size.height * 0.44f,
                    center = Offset(size.width * 0.88f, size.height * 0.72f),
                )
            } else {
                val tri1 = Path().apply {
                    moveTo(size.width * 0.56f, size.height * 1.05f)
                    lineTo(size.width * 0.76f, size.height * 0.20f)
                    lineTo(size.width * 0.80f, size.height * 1.05f)
                    close()
                }
                val tri2 = Path().apply {
                    moveTo(size.width * 0.77f, size.height * 0.22f)
                    lineTo(size.width * 0.96f, size.height * 1.05f)
                    lineTo(size.width * 0.79f, size.height * 1.05f)
                    close()
                }
                drawPath(tri1, color = Color(0xFF4F6AD6).copy(alpha = 0.22f))
                drawPath(tri2, color = Color(0xFF4F6AD6).copy(alpha = 0.34f))
            }
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 22.dp, vertical = 20.dp),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Column {
                Text(
                    text = title,
                    style = MaterialTheme.typography.headlineSmall.copy(
                        fontWeight = FontWeight.Bold,
                        fontSize = 23.sp,
                    ),
                    color = Color.White,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp),
                    color = Color.White.copy(alpha = 0.90f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Box(
                modifier = Modifier
                    .size(32.dp)
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.32f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

@Composable
fun DeviceScannerScreen(
    state: CopyFiUiState,
    onAction: (CopyFiAction) -> Unit,
) {
    val includedCount = state.stagedCount
    val includedBytes = remember(state.queuedItems) {
        state.queuedItems.filter { it.included }.sumOf { it.size }
    }
    val hasDevices = state.unifiedDevices.isNotEmpty()

    RadarScannerView(
        title = if (hasDevices) "Tap a device to send" else "Searching for devices…",
        subtitle = if (includedCount > 0) {
            "Sending $includedCount ${if (includedCount == 1) "item" else "items"} · ${PathUtils.formatBytes(includedBytes)}"
        } else {
            "Tap your circle or QR icon so the recipient can scan"
        },
        deviceName = state.config.device_name.ifBlank { "This device" },
        devices = state.unifiedDevices,
        scanning = state.scanning,
        emptyHint = if (state.scanning) {
            "Open CopyFi on the other device on the same network, or let them scan your QR code."
        } else {
            "No devices found yet. Open CopyFi on the other device or use QR code below."
        },
        isSendMode = true,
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
    )
}

/**
 * Shared animated concentric radar scanner with floating circular orbiting device bubbles
 * for phones, PCs, and browsers, used on both Send ("Select device") and Receive ("I want to receive").
 */
@Composable
fun RadarScannerView(
    title: String,
    subtitle: String?,
    deviceName: String,
    devices: List<DeviceItem>,
    scanning: Boolean,
    emptyHint: String,
    isSendMode: Boolean,
    onCenterClick: (() -> Unit)?,
    onShowQrClick: (() -> Unit)?,
    onDeviceClick: (DeviceItem) -> Unit,
    onDisconnect: (DeviceItem) -> Unit,
    onBrowseShares: (DeviceItem.PairedLanPeer) -> Unit,
    onScanQrClick: () -> Unit,
    extraBelowList: (@Composable () -> Unit)? = null,
) {
    val orbitDevices = remember(devices) { devices.take(OrbitAnglesDeg.size) }
    val overflowDevices = remember(devices) { if (devices.size > OrbitAnglesDeg.size) devices.drop(OrbitAnglesDeg.size) else emptyList() }
    val hasDevices = devices.isNotEmpty()
    val radarHeight = if (hasDevices) 410.dp else 360.dp

    val infiniteTransition = rememberInfiniteTransition(label = "radar")
    val pulse by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 2400, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "radarPulse",
    )
    val floatPhase by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 3600, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "bubbleFloat",
    )

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surface),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(Modifier.height(22.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.headlineSmall.copy(
                fontWeight = FontWeight.Bold,
                fontSize = 25.sp,
            ),
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(horizontal = 24.dp),
        )
        if (!subtitle.isNullOrBlank()) {
            Spacer(Modifier.height(6.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(horizontal = 24.dp),
            )
        }

        // Concentric radar rings + centered badge + floating circular orbiting device bubbles
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .height(radarHeight),
            contentAlignment = Alignment.Center,
        ) {
            val density = LocalDensity.current
            val widthPx = with(density) { maxWidth.toPx() }
            val heightPx = with(density) { maxHeight.toPx() }
            val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
            val baseRingColor = if (isDark) EasyShareBlue.copy(alpha = 0.22f) else EasyShareBlue.copy(alpha = 0.14f)
            val orbitRadiusX = (widthPx * 0.34f).coerceAtLeast(1f)
            val orbitRadiusY = (heightPx * 0.31f).coerceAtLeast(1f)
            val bubbleHalfW = with(density) { 48.dp.toPx() }
            val bubbleHalfH = with(density) { 52.dp.toPx() }

            Canvas(modifier = Modifier.fillMaxSize()) {
                val center = Offset(size.width / 2f, size.height / 2f)
                val maxRadius = (minOf(size.width, size.height) * 0.46f).coerceAtLeast(1f)
                val innerBase = maxRadius * 0.32f

                // Static guide rings
                for (factor in listOf(0.42f, 0.70f, 0.98f)) {
                    drawCircle(
                        color = baseRingColor,
                        radius = maxRadius * factor,
                        center = center,
                        style = Stroke(width = 1.dp.toPx()),
                    )
                }

                // Expanding sonar wave rings
                for (offset in listOf(0f, 0.5f)) {
                    val phase = (pulse + offset) % 1f
                    val waveRadius = innerBase + (maxRadius - innerBase) * phase
                    val waveAlpha = (1f - phase) * if (isDark) 0.36f else 0.24f
                    drawCircle(
                        color = EasyShareBlue.copy(alpha = waveAlpha),
                        radius = waveRadius,
                        center = center,
                        style = Stroke(width = 2.dp.toPx()),
                    )
                }

                // Subtle dashed link lines from center to orbiting device bubbles
                val dashEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 10f), 0f)
                orbitDevices.forEachIndexed { idx, item ->
                    val rad = Math.toRadians(OrbitAnglesDeg[idx])
                    val target = Offset(
                        center.x + (cos(rad) * orbitRadiusX).toFloat(),
                        center.y + (sin(rad) * orbitRadiusY).toFloat(),
                    )
                    val lineColor = if (item.isActive) CopyFiOk.copy(alpha = 0.42f) else EasyShareBlue.copy(alpha = 0.28f)
                    drawLine(
                        color = lineColor,
                        start = center,
                        end = target,
                        strokeWidth = 1.5.dp.toPx(),
                        pathEffect = dashEffect,
                    )
                }
            }

            // Center device badge
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Box(
                    modifier = Modifier
                        .size(92.dp)
                        .shadow(elevation = 8.dp, shape = CircleShape, clip = false)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.surface)
                        .then(
                            if (onCenterClick != null) Modifier.clickable(onClick = onCenterClick)
                            else Modifier,
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        drawCircle(
                            color = EasyShareBlue.copy(alpha = 0.9f),
                            radius = size.minDimension / 2f - 5.dp.toPx(),
                            style = Stroke(width = 2.2.dp.toPx()),
                        )
                    }
                    Text(
                        text = "CopyFi",
                        style = MaterialTheme.typography.titleSmall.copy(
                            fontWeight = FontWeight.ExtraBold,
                            fontSize = 15.sp,
                        ),
                        color = EasyShareBlue,
                    )
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    text = deviceName,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            // Floating circular orbiting bubbles for PC / phone / browser peers
            orbitDevices.forEachIndexed { idx, item ->
                val rad = Math.toRadians(OrbitAnglesDeg[idx])
                val dx = (cos(rad) * orbitRadiusX) - bubbleHalfW
                val dy = (sin(rad) * orbitRadiusY) - bubbleHalfH
                val bobPx = with(density) { (sin(floatPhase * 2.0 * PI + idx * 1.35) * 5.0).dp.toPx() }

                FloatingDeviceBubble(
                    item = item,
                    onClick = { onDeviceClick(item) },
                    onDisconnect = { onDisconnect(item) },
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .offset {
                            IntOffset(
                                x = (widthPx / 2f + dx).roundToInt(),
                                y = (heightPx / 2f + dy).roundToInt(),
                            )
                        }
                        .graphicsLayer { translationY = bobPx },
                )
            }
        }

        // Scrollable overflow (>6 devices) + optional received text section
        if (overflowDevices.isNotEmpty() || extraBelowList != null) {
            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(overflowDevices, key = { it.stableKey }) { item ->
                    RadarDeviceRow(
                        item = item,
                        isSendMode = isSendMode,
                        onTap = { onDeviceClick(item) },
                        onDisconnect = { onDisconnect(item) },
                        onBrowseShares = {
                            if (item is DeviceItem.PairedLanPeer) onBrowseShares(item)
                        },
                    )
                }
                if (extraBelowList != null) {
                    item { extraBelowList() }
                }
            }
        } else {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = 32.dp),
                contentAlignment = Alignment.TopCenter,
            ) {
                if (!hasDevices && (scanning || emptyHint.isNotBlank())) {
                    Text(
                        text = emptyHint,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                } else if (hasDevices) {
                    Text(
                        text = if (isSendMode) "Tap a device circle to send immediately" else "Tap a device circle to pair & receive",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }

        // Pinned footer QR controls: "Show QR code" & "Scan QR code"
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (onShowQrClick != null) {
                TextButton(
                    onClick = onShowQrClick,
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                ) {
                    Text(
                        text = "Show QR code",
                        style = MaterialTheme.typography.titleSmall,
                        color = EasyShareBlue,
                        fontWeight = FontWeight.Medium,
                    )
                    Spacer(Modifier.width(6.dp))
                    Icon(
                        imageVector = Icons.Default.QrCode2,
                        contentDescription = null,
                        tint = EasyShareBlue,
                        modifier = Modifier.size(19.dp),
                    )
                }
                Box(
                    modifier = Modifier
                        .padding(horizontal = 6.dp)
                        .width(1.dp)
                        .height(18.dp)
                        .background(MaterialTheme.colorScheme.outlineVariant),
                )
            }
            TextButton(
                onClick = onScanQrClick,
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
            ) {
                Text(
                    text = "Scan QR code",
                    style = MaterialTheme.typography.titleSmall,
                    color = EasyShareBlue,
                    fontWeight = FontWeight.Medium,
                )
                Spacer(Modifier.width(6.dp))
                Icon(
                    imageVector = Icons.Default.QrCodeScanner,
                    contentDescription = null,
                    tint = EasyShareBlue,
                    modifier = Modifier.size(19.dp),
                )
            }
        }
    }
}

@Composable
private fun FloatingDeviceBubble(
    item: DeviceItem,
    onClick: () -> Unit,
    onDisconnect: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val icon = when (item) {
        is DeviceItem.WebBrowserPeer -> Icons.Default.Public
        is DeviceItem.PairedLanPeer -> if (item.isAndroid) Icons.Default.PhoneAndroid else Icons.Default.Computer
        is DeviceItem.DiscoveredLanPeer -> {
            if (item.device.os.equals("Android", ignoreCase = true)) Icons.Default.PhoneAndroid
            else Icons.Default.Computer
        }
    }
    val accent = if (item.isActive) CopyFiOk else EasyShareBlue
    val canDisconnect = item is DeviceItem.PairedLanPeer || item is DeviceItem.WebBrowserPeer

    Column(
        modifier = modifier.widthIn(min = 96.dp, max = 104.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier = Modifier.size(68.dp),
            contentAlignment = Alignment.Center,
        ) {
            // Soft outer halo
            Box(
                modifier = Modifier
                    .size(68.dp)
                    .clip(CircleShape)
                    .background(accent.copy(alpha = 0.14f)),
            )
            // Elevated floating circular device avatar
            Box(
                modifier = Modifier
                    .size(58.dp)
                    .shadow(elevation = 6.dp, shape = CircleShape, clip = false)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.surface)
                    .border(2.dp, accent, CircleShape)
                    .clickable(onClick = onClick),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = item.name,
                    tint = accent,
                    modifier = Modifier.size(27.dp),
                )
            }
            // Live presence indicator dot
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(4.dp)
                    .size(12.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.surface)
                    .padding(2.dp)
                    .clip(CircleShape)
                    .background(accent),
            )
        }
        Spacer(Modifier.height(4.dp))
        Text(
            text = item.name,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )
        if (canDisconnect) {
            Spacer(Modifier.height(2.dp))
            Surface(
                onClick = onDisconnect,
                shape = RoundedCornerShape(999.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
            ) {
                Text(
                    text = "Disconnect",
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                )
            }
        } else {
            Text(
                text = item.badgeText,
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                color = accent,
                fontWeight = FontWeight.Medium,
            )
        }
    }
}

@Composable
private fun RadarDeviceRow(
    item: DeviceItem,
    isSendMode: Boolean,
    onTap: () -> Unit,
    onDisconnect: () -> Unit,
    onBrowseShares: () -> Unit,
) {
    val icon = when (item) {
        is DeviceItem.WebBrowserPeer -> Icons.Default.Public
        is DeviceItem.PairedLanPeer -> if (item.isAndroid) Icons.Default.PhoneAndroid else Icons.Default.Computer
        is DeviceItem.DiscoveredLanPeer -> {
            if (item.device.os.equals("Android", ignoreCase = true)) Icons.Default.PhoneAndroid
            else Icons.Default.Computer
        }
    }
    val canDisconnect = item is DeviceItem.PairedLanPeer || item is DeviceItem.WebBrowserPeer

    CopyFiCard(
        contentPadding = 12.dp,
        borderColor = if (item.isActive) EasyShareBlue.copy(alpha = 0.55f) else MaterialTheme.colorScheme.outlineVariant,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onTap),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(EasyShareBlue.copy(alpha = 0.12f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = EasyShareBlue,
                    modifier = Modifier.size(22.dp),
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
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
            Icon(
                imageVector = if (isSendMode) Icons.AutoMirrored.Filled.Send else Icons.Default.Link,
                contentDescription = if (isSendMode) "Send to ${item.name}" else "Connect to ${item.name}",
                tint = EasyShareBlue,
                modifier = Modifier.size(20.dp),
            )
        }

        if (canDisconnect) {
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (item is DeviceItem.PairedLanPeer && "browse" in item.session.roles) {
                    TextButton(
                        onClick = onBrowseShares,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                    ) {
                        Icon(Icons.Default.FolderOpen, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Files", style = MaterialTheme.typography.labelMedium)
                    }
                    Spacer(Modifier.width(6.dp))
                }
                OutlinedButton(
                    onClick = onDisconnect,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                ) {
                    Icon(Icons.Default.LinkOff, contentDescription = null, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Disconnect", style = MaterialTheme.typography.labelMedium)
                }
            }
        }
    }
}
