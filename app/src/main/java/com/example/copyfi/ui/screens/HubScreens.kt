package com.example.copyfi.ui.screens

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.material.icons.filled.Android
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.example.copyfi.storage.DeviceBrowserItem
import com.example.copyfi.storage.DeviceMediaRepository
import com.example.copyfi.ui.components.QrCodeCanvas
import com.example.copyfi.ui.state.CopyFiAction
import com.example.copyfi.ui.state.CopyFiScreen
import com.example.copyfi.ui.state.CopyFiUiState
import com.example.copyfi.util.ClipboardHelper
import com.example.copyfi.util.PathUtils
import com.example.copyfi.util.QrCodeEncoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val HubAccentBlue = Color(0xFF477BFF)
const val COPYFI_RELEASE_URL = "https://github.com/omkarnarveer/CopyFiApp/releases/latest"

@Composable
private fun hubCardColor(): Color =
    if (MaterialTheme.colorScheme.surface.luminance() < 0.5f) {
        MaterialTheme.colorScheme.surfaceContainer
    } else {
        Color(0xFFF6F7F9)
    }

/**
 * File transfer hub matching the reference structure:
 * "I want to send", "I want to receive", and "Transfer files from iPhone".
 */
@Composable
fun FileTransferHubScreen(
    onAction: (CopyFiAction) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surface)
            .padding(horizontal = 22.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(Modifier.height(42.dp))
        Text(
            text = "File transfer",
            style = MaterialTheme.typography.headlineMedium.copy(
                fontWeight = FontWeight.SemiBold,
                fontSize = 29.sp,
            ),
            color = MaterialTheme.colorScheme.onSurface,
        )
        Spacer(Modifier.height(74.dp))

        FileTransferOptionCard(
            title = "I want to send",
            subtitle = "Send files to another device",
            icon = { SendGraphicBadge() },
            onClick = { onAction(CopyFiAction.OpenScreen(CopyFiScreen.SEND_SELECT)) },
        )
        Spacer(Modifier.height(16.dp))
        FileTransferOptionCard(
            title = "I want to receive",
            subtitle = "Receive files from another device",
            icon = { ReceiveGraphicBadge() },
            onClick = { onAction(CopyFiAction.OpenScreen(CopyFiScreen.RECEIVE)) },
        )
        Spacer(Modifier.height(40.dp))
        FileTransferOptionCard(
            title = "Transfer files from iPhone",
            subtitle = "Transfer files with iPhone",
            icon = { IphoneFolderBadge() },
            onClick = { onAction(CopyFiAction.OpenScreen(CopyFiScreen.IPHONE_TRANSFER)) },
        )
    }
}

@Composable
private fun FileTransferOptionCard(
    title: String,
    subtitle: String,
    icon: @Composable () -> Unit,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(20.dp),
        color = hubCardColor(),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 22.dp, vertical = 26.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleLarge.copy(
                        fontWeight = FontWeight.Medium,
                        fontSize = 20.sp,
                    ),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            icon()
        }
    }
}

@Composable
private fun SendGraphicBadge() {
    Canvas(modifier = Modifier.size(44.dp)) {
        drawRoundRect(
            color = Color(0xFF93DFD2),
            topLeft = Offset(0f, size.height * 0.14f),
            size = Size(size.width * 0.72f, size.height * 0.72f),
            cornerRadius = CornerRadius(4.dp.toPx(), 4.dp.toPx()),
        )
        val arrow = Path().apply {
            moveTo(size.width * 0.28f, size.height * 0.40f)
            lineTo(size.width * 0.64f, size.height * 0.40f)
            lineTo(size.width * 0.64f, size.height * 0.22f)
            lineTo(size.width * 0.98f, size.height * 0.50f)
            lineTo(size.width * 0.64f, size.height * 0.78f)
            lineTo(size.width * 0.64f, size.height * 0.60f)
            lineTo(size.width * 0.28f, size.height * 0.60f)
            close()
        }
        drawPath(arrow, color = Color(0xFF009D82))
    }
}

@Composable
private fun ReceiveGraphicBadge() {
    Canvas(modifier = Modifier.size(44.dp)) {
        drawRoundRect(
            color = Color(0xFFB3CCF8),
            topLeft = Offset(size.width * 0.04f, size.height * 0.14f),
            size = Size(size.width * 0.72f, size.height * 0.72f),
            cornerRadius = CornerRadius(4.dp.toPx(), 4.dp.toPx()),
        )
        val arrow = Path().apply {
            moveTo(size.width * 0.94f, size.height * 0.40f)
            lineTo(size.width * 0.52f, size.height * 0.40f)
            lineTo(size.width * 0.52f, size.height * 0.22f)
            lineTo(size.width * 0.18f, size.height * 0.50f)
            lineTo(size.width * 0.52f, size.height * 0.78f)
            lineTo(size.width * 0.52f, size.height * 0.60f)
            lineTo(size.width * 0.94f, size.height * 0.60f)
            close()
        }
        drawPath(arrow, color = Color(0xFF2872F6))
    }
}

@Composable
private fun IphoneFolderBadge() {
    Box(modifier = Modifier.size(width = 48.dp, height = 46.dp), contentAlignment = Alignment.Center) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            // Folder body
            drawRoundRect(
                color = Color(0xFF1F87FF),
                topLeft = Offset(2.dp.toPx(), size.height * 0.30f),
                size = Size(size.width - 4.dp.toPx(), size.height * 0.64f),
                cornerRadius = CornerRadius(5.dp.toPx(), 5.dp.toPx()),
            )
            // Soft up arrow emerging from folder
            val arrow = Path().apply {
                moveTo(size.width * 0.68f, size.height * 0.04f)
                lineTo(size.width * 0.92f, size.height * 0.34f)
                lineTo(size.width * 0.79f, size.height * 0.34f)
                lineTo(size.width * 0.79f, size.height * 0.62f)
                lineTo(size.width * 0.57f, size.height * 0.62f)
                lineTo(size.width * 0.57f, size.height * 0.34f)
                lineTo(size.width * 0.44f, size.height * 0.34f)
                close()
            }
            drawPath(arrow, color = Color(0xFF91C2FF))
        }
        Text(
            text = "iPhone",
            style = MaterialTheme.typography.labelSmall.copy(
                fontSize = 9.sp,
                fontWeight = FontWeight.Bold,
                color = Color.White,
            ),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 8.dp, end = 6.dp),
        )
    }
}

/**
 * Device clone hub matching the reference structure:
 * "This is an old device" (Export data) and "This is a new device" (Import data).
 */
@Composable
fun DeviceCloneHubScreen(
    onAction: (CopyFiAction) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surface)
            .padding(horizontal = 22.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(Modifier.height(42.dp))
        Text(
            text = "Device clone",
            style = MaterialTheme.typography.headlineMedium.copy(
                fontWeight = FontWeight.SemiBold,
                fontSize = 29.sp,
            ),
            color = MaterialTheme.colorScheme.onSurface,
        )
        Spacer(Modifier.height(82.dp))

        CloneRoleCard(
            title = "This is an old device",
            subtitle = "Export data",
            isNewDevice = false,
            onClick = { onAction(CopyFiAction.OpenScreen(CopyFiScreen.CLONE_EXPORT)) },
        )
        Spacer(Modifier.height(16.dp))
        CloneRoleCard(
            title = "This is a new device",
            subtitle = "Import data",
            isNewDevice = true,
            onClick = { onAction(CopyFiAction.OpenScreen(CopyFiScreen.RECEIVE)) },
        )
    }
}

@Composable
private fun CloneRoleCard(
    title: String,
    subtitle: String,
    isNewDevice: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(20.dp),
        color = hubCardColor(),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 22.dp, vertical = 28.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            Box(
                modifier = Modifier.size(44.dp),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .size(width = 24.dp, height = 40.dp)
                        .clip(RoundedCornerShape(5.dp))
                        .background(
                            Brush.verticalGradient(
                                if (isNewDevice) listOf(Color(0xFF83B9FF), Color(0xFF1F7BFF))
                                else listOf(Color(0xFFD5DAE2), Color(0xFF7D8898)),
                            ),
                        ),
                ) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(bottom = 5.dp)
                            .size(width = 8.dp, height = 2.5.dp)
                            .clip(RoundedCornerShape(2.dp))
                            .background(Color.White.copy(alpha = 0.85f)),
                    )
                }
                if (isNewDevice) {
                    Icon(
                        imageVector = Icons.Default.AutoAwesome,
                        contentDescription = null,
                        tint = Color(0xFF7AB3FF),
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .size(16.dp),
                    )
                }
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleLarge.copy(
                        fontWeight = FontWeight.Medium,
                        fontSize = 20.sp,
                    ),
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

private data class CloneCategory(
    val id: String,
    val label: String,
    val icon: ImageVector,
    val items: List<DeviceBrowserItem>,
) {
    val totalBytes: Long get() = items.sumOf { it.size }
}

/**
 * Export picker for Device Clone ("This is an old device"):
 * Computes real on-device counts & sizes across Photos, Videos, Audio, Files, and Apps,
 * then stages everything selected and launches the Radar scanner.
 */
@Composable
fun CloneExportScreen(
    onAction: (CopyFiAction) -> Unit,
) {
    val context = LocalContext.current
    var permissionBump by remember { mutableIntStateOf(0) }
    val selectedCategories = remember { mutableStateMapOf<String, Boolean>() }

    val allMediaPerms = remember {
        when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE -> arrayOf(
                Manifest.permission.READ_MEDIA_IMAGES,
                Manifest.permission.READ_MEDIA_VIDEO,
                Manifest.permission.READ_MEDIA_AUDIO,
                Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED,
            )
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> arrayOf(
                Manifest.permission.READ_MEDIA_IMAGES,
                Manifest.permission.READ_MEDIA_VIDEO,
                Manifest.permission.READ_MEDIA_AUDIO,
            )
            else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
    }
    val permLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { permissionBump++ }

    val hasAnyMediaPerm = remember(permissionBump) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.READ_MEDIA_IMAGES) == PackageManager.PERMISSION_GRANTED ||
                ContextCompat.checkSelfPermission(context, Manifest.permission.READ_MEDIA_VIDEO) == PackageManager.PERMISSION_GRANTED ||
                ContextCompat.checkSelfPermission(context, Manifest.permission.READ_MEDIA_AUDIO) == PackageManager.PERMISSION_GRANTED ||
                (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
                    ContextCompat.checkSelfPermission(context, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) == PackageManager.PERMISSION_GRANTED)
        } else {
            ContextCompat.checkSelfPermission(context, Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
        }
    }

    var askedOnce by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (!hasAnyMediaPerm && !askedOnce) {
            askedOnce = true
            try {
                permLauncher.launch(allMediaPerms)
            } catch (_: Exception) {
            }
        }
    }

    val categories by produceState<List<CloneCategory>?>(initialValue = null, hasAnyMediaPerm, permissionBump) {
        value = withContext(Dispatchers.IO) {
            val media = if (hasAnyMediaPerm) DeviceMediaRepository.loadImagesAndVideos(context) else emptyList()
            val photos = media.filter { !it.isVideo }
            val videos = media.filter { it.isVideo }
            val audio = if (hasAnyMediaPerm) DeviceMediaRepository.loadAudio(context) else emptyList()
            val docs = DeviceMediaRepository.loadDocuments(context)
            val apps = DeviceMediaRepository.loadInstalledApps(context)
            listOf(
                CloneCategory("photos", "Photos", Icons.Default.PhotoLibrary, photos),
                CloneCategory("videos", "Videos", Icons.Default.Videocam, videos),
                CloneCategory("audio", "Audio", Icons.Default.MusicNote, audio),
                CloneCategory("files", "Documents & Files", Icons.Default.Description, docs),
                CloneCategory("apps", "Apps", Icons.Default.Android, apps),
            )
        }
    }

    // Pre-select non-empty categories once loaded
    LaunchedEffect(categories) {
        categories?.forEach { cat ->
            if (cat.id !in selectedCategories) {
                selectedCategories[cat.id] = cat.items.isNotEmpty()
            }
        }
    }

    val loadedList = categories.orEmpty()
    val chosenItems = remember(loadedList, selectedCategories.toMap()) {
        loadedList.filter { selectedCategories[it.id] == true }.flatMap { it.items }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surface)
            .padding(horizontal = 20.dp),
    ) {
        Spacer(Modifier.height(10.dp))
        Text(
            text = "Choose data to migrate",
            style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.SemiBold),
            color = MaterialTheme.colorScheme.onSurface,
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = "Select categories to send to your new device.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (!hasAnyMediaPerm) {
            Spacer(Modifier.height(10.dp))
            TextButton(
                onClick = {
                    try {
                        permLauncher.launch(allMediaPerms)
                    } catch (_: Exception) {
                    }
                },
                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 2.dp),
            ) {
                Text("Allow media access to include photos, videos & audio", color = HubAccentBlue)
            }
        }
        Spacer(Modifier.height(14.dp))

        if (categories == null) {
            Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = HubAccentBlue)
            }
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(loadedList, key = { it.id }) { cat ->
                    val checked = selectedCategories[cat.id] == true && cat.items.isNotEmpty()
                    Surface(
                        onClick = {
                            if (cat.items.isNotEmpty()) {
                                selectedCategories[cat.id] = !(selectedCategories[cat.id] == true)
                            }
                        },
                        shape = RoundedCornerShape(18.dp),
                        color = if (checked) HubAccentBlue.copy(alpha = 0.08f) else hubCardColor(),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(44.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(HubAccentBlue.copy(alpha = 0.12f)),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(cat.icon, contentDescription = null, tint = HubAccentBlue, modifier = Modifier.size(23.dp))
                            }
                            Spacer(Modifier.width(14.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = cat.label,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    text = if (cat.items.isEmpty()) "0 items"
                                    else "${cat.items.size} items · ${PathUtils.formatBytes(cat.totalBytes)}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Box(
                                modifier = Modifier
                                    .size(24.dp)
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(if (checked) HubAccentBlue else Color.Transparent)
                                    .border(
                                        width = 1.6.dp,
                                        color = if (checked) HubAccentBlue else MaterialTheme.colorScheme.outline,
                                        shape = RoundedCornerShape(6.dp),
                                    ),
                                contentAlignment = Alignment.Center,
                            ) {
                                if (checked) {
                                    Icon(Icons.Default.Check, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp))
                                }
                            }
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(14.dp))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 18.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = if (chosenItems.isNotEmpty()) {
                    "${chosenItems.size} items · ${PathUtils.formatBytes(chosenItems.sumOf { it.size })}"
                } else {
                    "Nothing selected"
                },
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = if (chosenItems.isNotEmpty()) FontWeight.SemiBold else FontWeight.Normal,
                modifier = Modifier.weight(1f),
            )
            Button(
                onClick = {
                    onAction(CopyFiAction.StartCloneTransfer(chosenItems.map { it.toQueuedSendItem() }))
                },
                enabled = chosenItems.isNotEmpty(),
                shape = RoundedCornerShape(999.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = HubAccentBlue,
                    disabledContainerColor = Color(0xFFC9D6FA),
                ),
                contentPadding = PaddingValues(horizontal = 26.dp, vertical = 12.dp),
                modifier = Modifier.height(48.dp),
            ) {
                Text("Start transfer", fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

/**
 * Full-screen QR bridge used for "Transfer files from iPhone" and "Back up to PC",
 * matching the clean iPhone transfer screenshot (zero IPs, ports, or raw URLs shown).
 */
@Composable
fun QrBridgeScreen(
    state: CopyFiUiState,
    heading: String,
    scanPromptTitle: String,
    scanPromptBody: String,
    onAction: (CopyFiAction) -> Unit,
) {
    val context = LocalContext.current
    val dropUrl = state.qrState.url.ifBlank { state.webUrl }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surface)
            .padding(horizontal = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(Modifier.height(34.dp))
        Text(
            text = heading,
            style = MaterialTheme.typography.headlineMedium.copy(
                fontWeight = FontWeight.Medium,
                fontSize = 27.sp,
            ),
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(42.dp))

        Surface(
            shape = RoundedCornerShape(22.dp),
            color = hubCardColor(),
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 26.dp, vertical = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                QrCodeCanvas(
                    matrix = state.qrState.matrix,
                    modifier = Modifier
                        .size(214.dp)
                        .clickable { onAction(CopyFiAction.RotateQr) },
                )
                Spacer(Modifier.height(14.dp))
                Text(
                    text = state.config.device_name.ifBlank { "This device" },
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        Spacer(Modifier.height(26.dp))
        Text(
            text = scanPromptTitle,
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(10.dp))
        Text(
            text = scanPromptBody,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )

        Spacer(Modifier.weight(1f))

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            Text(
                text = "Failed to scan? ",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = "Refresh QR code",
                style = MaterialTheme.typography.bodySmall.copy(
                    color = HubAccentBlue,
                    fontWeight = FontWeight.Medium,
                ),
                modifier = Modifier.clickable { onAction(CopyFiAction.RotateQr) },
            )
        }
        Spacer(Modifier.height(10.dp))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            Text(
                text = "Browser link? ",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = "Share link",
                style = MaterialTheme.typography.bodySmall.copy(
                    color = HubAccentBlue,
                    fontWeight = FontWeight.Medium,
                ),
                modifier = Modifier.clickable {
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
            )
            Text(
                text = "  ·  ",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = "Copy link",
                style = MaterialTheme.typography.bodySmall.copy(
                    color = HubAccentBlue,
                    fontWeight = FontWeight.Medium,
                ),
                modifier = Modifier.clickable {
                    ClipboardHelper.copyText(context, dropUrl, "CopyFi Link")
                    onAction(CopyFiAction.Toast("Invite link copied"))
                },
            )
        }
        Spacer(Modifier.height(26.dp))
    }
}

/**
 * Full-screen "Scan to connect" QR pairing screen shown from Send or Receive radar,
 * matching the reference layout ("Waiting for the recipient to connect…").
 */
@Composable
fun ScanToConnectScreen(
    state: CopyFiUiState,
    onAction: (CopyFiAction) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surface)
            .padding(horizontal = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(Modifier.height(32.dp))
        Text(
            text = "Waiting for the recipient to\nconnect…",
            style = MaterialTheme.typography.headlineMedium.copy(
                fontWeight = FontWeight.Medium,
                fontSize = 26.sp,
                lineHeight = 33.sp,
            ),
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(38.dp))

        Surface(
            shape = RoundedCornerShape(22.dp),
            color = hubCardColor(),
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 26.dp, vertical = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                QrCodeCanvas(
                    matrix = state.qrState.matrix,
                    modifier = Modifier
                        .size(214.dp)
                        .clickable { onAction(CopyFiAction.RotateQr) },
                )
                Spacer(Modifier.height(14.dp))
                Text(
                    text = state.config.device_name.ifBlank { "This device" },
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        Spacer(Modifier.height(28.dp))
        Text(
            text = "Go to CopyFi > File transfer > I want to receive on the other device and search for this device or scan this QR code.",
            style = MaterialTheme.typography.bodyMedium.copy(lineHeight = 22.sp),
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(horizontal = 6.dp),
        )

        Spacer(Modifier.weight(1f))

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            Text(
                text = "Can't scan? Refresh it and try again. ",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = "Refresh",
                style = MaterialTheme.typography.bodySmall.copy(
                    color = HubAccentBlue,
                    fontWeight = FontWeight.Medium,
                ),
                modifier = Modifier.clickable { onAction(CopyFiAction.RotateQr) },
            )
        }
        Spacer(Modifier.height(10.dp))
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
            ) {
                Text(
                    text = "CopyFi not installed on the other device? ",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = "Share",
                    style = MaterialTheme.typography.bodySmall.copy(
                        color = HubAccentBlue,
                        fontWeight = FontWeight.Medium,
                    ),
                    modifier = Modifier.clickable { onAction(CopyFiAction.OpenScreen(CopyFiScreen.SHARE_APP)) },
                )
            }
            Text(
                text = "with the other device",
                style = MaterialTheme.typography.bodySmall.copy(
                    color = HubAccentBlue,
                    fontWeight = FontWeight.Medium,
                ),
                modifier = Modifier.clickable { onAction(CopyFiAction.OpenScreen(CopyFiScreen.SHARE_APP)) },
            )
        }
        Spacer(Modifier.height(26.dp))
    }
}

/**
 * "Share CopyFi" screen matching the reference layout:
 * Scannable install QR code + "More sharing options" pill launching Android's share sheet,
 * plus direct offline APK share option.
 */
@Composable
fun ShareAppScreen(
    onMoreSharingOptions: () -> Unit,
    onShareApkFile: () -> Unit,
) {
    val qrMatrix by produceState<List<List<Boolean>>>(initialValue = emptyList()) {
        value = withContext(Dispatchers.Default) {
            try {
                QrCodeEncoder.encodeMatrix(COPYFI_RELEASE_URL)
            } catch (_: Exception) {
                emptyList()
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surface)
            .padding(horizontal = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(Modifier.height(34.dp))

        Surface(
            shape = RoundedCornerShape(22.dp),
            color = hubCardColor(),
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 26.dp, vertical = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                QrCodeCanvas(
                    matrix = qrMatrix,
                    modifier = Modifier.size(214.dp),
                )
                Spacer(Modifier.height(14.dp))
                Text(
                    text = "Scan the QR code to install\nCopyFi",
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontWeight = FontWeight.Medium,
                        lineHeight = 22.sp,
                    ),
                    color = MaterialTheme.colorScheme.onSurface,
                    textAlign = TextAlign.Center,
                )
            }
        }

        Spacer(Modifier.height(28.dp))
        Text(
            text = "Use your browser to scan the QR code to download and install CopyFi or open the official release page:\n$COPYFI_RELEASE_URL",
            style = MaterialTheme.typography.bodyMedium.copy(lineHeight = 22.sp),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(horizontal = 6.dp),
        )

        Spacer(Modifier.weight(1f))

        Button(
            onClick = onMoreSharingOptions,
            shape = RoundedCornerShape(999.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = if (MaterialTheme.colorScheme.surface.luminance() < 0.5f) {
                    MaterialTheme.colorScheme.surfaceContainerHigh
                } else {
                    Color(0xFFF0F2F5)
                },
                contentColor = MaterialTheme.colorScheme.onSurface,
            ),
            elevation = ButtonDefaults.buttonElevation(defaultElevation = 0.dp),
            modifier = Modifier
                .fillMaxWidth()
                .height(50.dp),
        ) {
            Text(
                text = "More sharing options",
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Medium),
            )
        }
        Spacer(Modifier.height(6.dp))
        TextButton(onClick = onShareApkFile) {
            Text(
                text = "Share APK file offline",
                style = MaterialTheme.typography.labelLarge,
                color = HubAccentBlue,
            )
        }
        Spacer(Modifier.height(18.dp))
    }
}
