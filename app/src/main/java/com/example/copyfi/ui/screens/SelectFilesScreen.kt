package com.example.copyfi.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Android
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.FileOpen
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.PermMedia
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.UnfoldMore
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SecondaryScrollableTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRowDefaults.SecondaryIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.example.copyfi.model.QueuedSendItem
import com.example.copyfi.storage.DeviceBrowserItem
import com.example.copyfi.storage.DeviceMediaRepository
import com.example.copyfi.ui.state.CopyFiAction
import com.example.copyfi.ui.state.CopyFiUiState
import com.example.copyfi.util.PathUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val PickerAccentBlue = Color(0xFF477BFF)
private val PickerAccentBlueDisabled = Color(0xFFC9D6FA)

private enum class SelectTab(val title: String) {
    MEDIA("Images or videos"),
    AUDIO("Audio"),
    FILES("Files"),
    APPS("Apps"),
    FOLDERS("Folders"),
    TEXT("Text"),
}

private enum class MediaFilter(val label: String) {
    ALL("All items"),
    IMAGES("Images"),
    VIDEOS("Videos"),
}

private enum class CheckVisual { UNCHECKED, INDETERMINATE, CHECKED }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SelectFilesScreen(
    state: CopyFiUiState,
    searchQuery: String,
    onAction: (CopyFiAction) -> Unit,
    onPickFiles: () -> Unit,
    onPickMedia: () -> Unit,
    onPickFolder: () -> Unit,
) {
    val context = LocalContext.current
    var activeTab by remember { mutableStateOf(SelectTab.MEDIA) }
    var mediaFilter by remember { mutableStateOf(MediaFilter.ALL) }
    var showFilterMenu by remember { mutableStateOf(false) }
    var showSelectedSheet by remember { mutableStateOf(false) }
    var permissionBump by remember { mutableIntStateOf(0) }
    var textDraft by remember { mutableStateOf("") }
    val collapsedGroups = remember { mutableStateMapOf<String, Boolean>() }

    val mediaPermissions = remember {
        when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE -> arrayOf(
                Manifest.permission.READ_MEDIA_IMAGES,
                Manifest.permission.READ_MEDIA_VIDEO,
                Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED,
            )
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> arrayOf(
                Manifest.permission.READ_MEDIA_IMAGES,
                Manifest.permission.READ_MEDIA_VIDEO,
            )
            else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
    }
    val audioPermissions = remember {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            arrayOf(Manifest.permission.READ_MEDIA_AUDIO)
        } else {
            arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
    }

    val mediaPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { permissionBump++ }

    val audioPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { permissionBump++ }

    val hasFullMediaAccess = remember(permissionBump) {
        when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> {
                ContextCompat.checkSelfPermission(context, Manifest.permission.READ_MEDIA_IMAGES) == PackageManager.PERMISSION_GRANTED ||
                    ContextCompat.checkSelfPermission(context, Manifest.permission.READ_MEDIA_VIDEO) == PackageManager.PERMISSION_GRANTED
            }
            else -> ContextCompat.checkSelfPermission(context, Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
        }
    }
    val hasPartialMediaAccess = remember(permissionBump) {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) == PackageManager.PERMISSION_GRANTED
    }
    val hasMediaAccess = hasFullMediaAccess || hasPartialMediaAccess

    val hasAudioAccess = remember(permissionBump) {
        val perm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.READ_MEDIA_AUDIO
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }
        ContextCompat.checkSelfPermission(context, perm) == PackageManager.PERMISSION_GRANTED
    }

    // Request media permission nicely once when first opening the Images or videos tab if not yet granted
    var askedMediaOnce by remember { mutableStateOf(false) }
    LaunchedEffect(activeTab) {
        if (activeTab == SelectTab.MEDIA && !hasMediaAccess && !askedMediaOnce) {
            askedMediaOnce = true
            try {
                mediaPermLauncher.launch(mediaPermissions)
            } catch (_: Exception) {
            }
        }
    }

    val mediaItems by produceState<List<DeviceBrowserItem>?>(initialValue = null, hasMediaAccess, permissionBump) {
        value = if (!hasMediaAccess) {
            emptyList()
        } else {
            withContext(Dispatchers.IO) { DeviceMediaRepository.loadImagesAndVideos(context) }
        }
    }
    val audioItems by produceState<List<DeviceBrowserItem>?>(initialValue = null, activeTab, hasAudioAccess, permissionBump) {
        value = if (activeTab != SelectTab.AUDIO || !hasAudioAccess) {
            if (!hasAudioAccess) emptyList() else value
        } else {
            withContext(Dispatchers.IO) { DeviceMediaRepository.loadAudio(context) }
        }
    }
    val fileItems by produceState<List<DeviceBrowserItem>?>(initialValue = null, activeTab, hasMediaAccess, hasAudioAccess, permissionBump) {
        value = if (activeTab != SelectTab.FILES) {
            value
        } else {
            withContext(Dispatchers.IO) { DeviceMediaRepository.loadDocuments(context) }
        }
    }
    val appItems by produceState<List<DeviceBrowserItem>?>(initialValue = null, activeTab) {
        value = if (activeTab != SelectTab.APPS) {
            value
        } else {
            withContext(Dispatchers.IO) { DeviceMediaRepository.loadInstalledApps(context) }
        }
    }

    val selectedIds = remember(state.queuedItems) {
        state.queuedItems.filter { it.included }.map { it.id }.toHashSet()
    }
    val selectedUris = remember(state.queuedItems) {
        state.queuedItems.filter { it.included && it.uriString.isNotBlank() }.map { it.uriString }.toHashSet()
    }
    val selectedPaths = remember(state.queuedItems) {
        state.queuedItems.filter { it.included && it.filePath.isNotBlank() }.map { it.filePath }.toHashSet()
    }

    fun isItemSelected(item: DeviceBrowserItem): Boolean =
        item.key in selectedIds ||
            (item.uriString.isNotBlank() && item.uriString in selectedUris) ||
            (item.filePath.isNotBlank() && item.filePath in selectedPaths)

    val includedItems = remember(state.queuedItems) { state.queuedItems.filter { it.included } }
    val includedCount = includedItems.size
    val includedBytes = remember(includedItems) { includedItems.sumOf { it.size } }
    val query = searchQuery.trim().lowercase()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surface),
    ) {
        // Horizontal scrollable category tabs matching screenshot layout
        SecondaryScrollableTabRow(
            selectedTabIndex = activeTab.ordinal,
            containerColor = MaterialTheme.colorScheme.surface,
            contentColor = PickerAccentBlue,
            edgePadding = 12.dp,
            indicator = {
                SecondaryIndicator(
                    modifier = Modifier.tabIndicatorOffset(activeTab.ordinal, matchContentSize = false),
                    height = 3.dp,
                    color = PickerAccentBlue,
                )
            },
            divider = { HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant) },
        ) {
            SelectTab.entries.forEach { tab ->
                val selected = tab == activeTab
                Tab(
                    selected = selected,
                    onClick = { activeTab = tab },
                    text = {
                        Text(
                            text = tab.title,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                            color = if (selected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                        )
                    },
                )
            }
        }

        // Main tab body
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            when (activeTab) {
                SelectTab.MEDIA -> {
                    if (!hasMediaAccess) {
                        PermissionPromptPanel(
                            title = "Allow access to photos & videos",
                            subtitle = "Show your recent images and videos right here so you can tap and send faster.",
                            primaryLabel = "Allow access",
                            onPrimary = {
                                try {
                                    mediaPermLauncher.launch(mediaPermissions)
                                } catch (_: Exception) {
                                    onPickMedia()
                                }
                            },
                            secondaryLabel = "Pick from gallery",
                            onSecondary = onPickMedia,
                        )
                    } else if (mediaItems == null) {
                        LoadingCenter()
                    } else {
                        val filtered = remember(mediaItems, mediaFilter, query) {
                            mediaItems.orEmpty().filter { item ->
                                val matchesFilter = when (mediaFilter) {
                                    MediaFilter.ALL -> true
                                    MediaFilter.IMAGES -> !item.isVideo
                                    MediaFilter.VIDEOS -> item.isVideo
                                }
                                val matchesQuery = query.isEmpty() || item.displayName.lowercase().contains(query)
                                matchesFilter && matchesQuery
                            }
                        }
                        val grouped = remember(filtered) { filtered.groupBy { it.dateGroup } }
                        val allVisual = selectionVisual(filtered.count(::isItemSelected), filtered.size)

                        Column(modifier = Modifier.fillMaxSize()) {
                            // Sub-header: "All items ↕" filter + global select-all checkbox
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Box {
                                    Row(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(8.dp))
                                            .clickable { showFilterMenu = true }
                                            .padding(horizontal = 4.dp, vertical = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            text = mediaFilter.label,
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.Medium,
                                        )
                                        Spacer(Modifier.width(2.dp))
                                        Icon(
                                            imageVector = Icons.Default.UnfoldMore,
                                            contentDescription = "Filter",
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                    DropdownMenu(
                                        expanded = showFilterMenu,
                                        onDismissRequest = { showFilterMenu = false },
                                    ) {
                                        MediaFilter.entries.forEach { f ->
                                            DropdownMenuItem(
                                                text = { Text(f.label) },
                                                onClick = {
                                                    mediaFilter = f
                                                    showFilterMenu = false
                                                },
                                            )
                                        }
                                    }
                                }
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    if (!hasFullMediaAccess) {
                                        TextButton(
                                            onClick = {
                                                try {
                                                    mediaPermLauncher.launch(mediaPermissions)
                                                } catch (_: Exception) {
                                                }
                                            },
                                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                        ) {
                                            Text("Allow more", fontSize = 12.sp, color = PickerAccentBlue)
                                        }
                                    }
                                    SquareSelectCheckbox(
                                        visual = allVisual,
                                        onClick = {
                                            val selectAll = allVisual != CheckVisual.CHECKED
                                            onAction(
                                                CopyFiAction.SetQueuedSelectionBatch(
                                                    items = filtered.map { it.toQueuedSendItem() },
                                                    selected = selectAll,
                                                ),
                                            )
                                        },
                                    )
                                }
                            }

                            if (filtered.isEmpty()) {
                                EmptyTabHint(
                                    icon = Icons.Default.PhotoLibrary,
                                    title = if (query.isNotEmpty()) "No matching media" else "No photos or videos found",
                                    actionLabel = "Pick from gallery",
                                    onAction = onPickMedia,
                                )
                            } else {
                                LazyVerticalGrid(
                                    columns = GridCells.Fixed(4),
                                    modifier = Modifier.fillMaxSize(),
                                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                    contentPadding = PaddingValues(bottom = 12.dp),
                                ) {
                                    grouped.forEach { (dateLabel, groupItems) ->
                                        val isCollapsed = collapsedGroups[dateLabel] == true
                                        val selCount = groupItems.count(::isItemSelected)
                                        val groupVisual = selectionVisual(selCount, groupItems.size)
                                        val headerText = if (selCount > 0) {
                                            "$dateLabel ($selCount/${groupItems.size})"
                                        } else {
                                            "$dateLabel (${groupItems.size})"
                                        }

                                        item(
                                            key = "hdr_$dateLabel",
                                            span = { GridItemSpan(4) },
                                        ) {
                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .clickable { collapsedGroups[dateLabel] = !isCollapsed }
                                                    .padding(horizontal = 16.dp, vertical = 10.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                            ) {
                                                SquareSelectCheckbox(
                                                    visual = groupVisual,
                                                    onClick = {
                                                        val selectGroup = groupVisual != CheckVisual.CHECKED
                                                        onAction(
                                                            CopyFiAction.SetQueuedSelectionBatch(
                                                                items = groupItems.map { it.toQueuedSendItem() },
                                                                selected = selectGroup,
                                                            ),
                                                        )
                                                    },
                                                )
                                                Spacer(Modifier.width(12.dp))
                                                Text(
                                                    text = headerText,
                                                    style = MaterialTheme.typography.titleSmall,
                                                    fontWeight = FontWeight.SemiBold,
                                                    modifier = Modifier.weight(1f),
                                                )
                                                Icon(
                                                    imageVector = if (isCollapsed) Icons.Default.KeyboardArrowDown else Icons.Default.KeyboardArrowUp,
                                                    contentDescription = if (isCollapsed) "Expand" else "Collapse",
                                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                                )
                                            }
                                        }

                                        if (!isCollapsed) {
                                            items(groupItems, key = { it.key }) { item ->
                                                MediaGridThumbnailTile(
                                                    item = item,
                                                    selected = isItemSelected(item),
                                                    onToggle = {
                                                        onAction(CopyFiAction.ToggleQueuedSelection(item.toQueuedSendItem()))
                                                    },
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                SelectTab.AUDIO -> {
                    if (!hasAudioAccess) {
                        PermissionPromptPanel(
                            title = "Allow access to audio",
                            subtitle = "Browse music, recordings, and audio clips directly inside CopyFi.",
                            primaryLabel = "Allow access",
                            onPrimary = {
                                try {
                                    audioPermLauncher.launch(audioPermissions)
                                } catch (_: Exception) {
                                    onPickFiles()
                                }
                            },
                            secondaryLabel = "Browse files",
                            onSecondary = onPickFiles,
                        )
                    } else if (audioItems == null) {
                        LoadingCenter()
                    } else {
                        val filtered = remember(audioItems, query) {
                            audioItems.orEmpty().filter { query.isEmpty() || it.displayName.lowercase().contains(query) }
                        }
                        SelectableItemList(
                            items = filtered,
                            emptyIcon = Icons.Default.MusicNote,
                            emptyTitle = if (query.isNotEmpty()) "No matching audio" else "No audio files found",
                            browseLabel = "Browse audio files",
                            onBrowse = onPickFiles,
                            isSelected = ::isItemSelected,
                            onToggle = { onAction(CopyFiAction.ToggleQueuedSelection(it.toQueuedSendItem())) },
                            onToggleAll = { sel ->
                                onAction(CopyFiAction.SetQueuedSelectionBatch(filtered.map { it.toQueuedSendItem() }, sel))
                            },
                        )
                    }
                }

                SelectTab.FILES -> {
                    val filtered = remember(fileItems, query) {
                        fileItems.orEmpty().filter { query.isEmpty() || it.displayName.lowercase().contains(query) }
                    }
                    Column(modifier = Modifier.fillMaxSize()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = "Documents & Downloads",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                            )
                            TextButton(
                                onClick = onPickFiles,
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                            ) {
                                Icon(Icons.Default.FileOpen, contentDescription = null, modifier = Modifier.size(16.dp), tint = PickerAccentBlue)
                                Spacer(Modifier.width(4.dp))
                                Text("Browse all", color = PickerAccentBlue)
                            }
                        }
                        if (fileItems == null) {
                            LoadingCenter()
                        } else {
                            SelectableItemList(
                                items = filtered,
                                emptyIcon = Icons.AutoMirrored.Filled.InsertDriveFile,
                                emptyTitle = if (query.isNotEmpty()) "No matching files" else "Tap Browse all to pick any file",
                                browseLabel = "Browse files",
                                onBrowse = onPickFiles,
                                isSelected = ::isItemSelected,
                                onToggle = { onAction(CopyFiAction.ToggleQueuedSelection(it.toQueuedSendItem())) },
                                onToggleAll = { sel ->
                                    onAction(CopyFiAction.SetQueuedSelectionBatch(filtered.map { it.toQueuedSendItem() }, sel))
                                },
                                showTopHeader = false,
                            )
                        }
                    }
                }

                SelectTab.APPS -> {
                    if (appItems == null) {
                        LoadingCenter()
                    } else {
                        val filtered = remember(appItems, query) {
                            appItems.orEmpty().filter { query.isEmpty() || it.displayName.lowercase().contains(query) }
                        }
                        SelectableItemList(
                            items = filtered,
                            emptyIcon = Icons.Default.Android,
                            emptyTitle = if (query.isNotEmpty()) "No matching apps" else "No shareable apps found",
                            browseLabel = null,
                            onBrowse = null,
                            isSelected = ::isItemSelected,
                            onToggle = { onAction(CopyFiAction.ToggleQueuedSelection(it.toQueuedSendItem())) },
                            onToggleAll = { sel ->
                                onAction(CopyFiAction.SetQueuedSelectionBatch(filtered.map { it.toQueuedSendItem() }, sel))
                            },
                        )
                    }
                }

                SelectTab.FOLDERS -> {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Surface(
                            shape = RoundedCornerShape(18.dp),
                            color = MaterialTheme.colorScheme.surfaceContainer,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(
                                modifier = Modifier.padding(20.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                Icon(
                                    imageVector = Icons.Default.CreateNewFolder,
                                    contentDescription = null,
                                    tint = PickerAccentBlue,
                                    modifier = Modifier.size(36.dp),
                                )
                                Spacer(Modifier.height(10.dp))
                                Text(
                                    text = "Share an entire folder",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    text = "Pick any folder and CopyFi will keep its structure intact.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    textAlign = TextAlign.Center,
                                )
                                Spacer(Modifier.height(14.dp))
                                Button(
                                    onClick = onPickFolder,
                                    colors = ButtonDefaults.buttonColors(containerColor = PickerAccentBlue),
                                    shape = RoundedCornerShape(999.dp),
                                ) {
                                    Icon(Icons.Default.Folder, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(8.dp))
                                    Text("Choose folder")
                                }
                            }
                        }

                        if (state.queuedItems.isNotEmpty()) {
                            Spacer(Modifier.height(16.dp))
                            LazyColumn(
                                modifier = Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                items(state.queuedItems, key = { it.id }) { q ->
                                    QueuedItemRow(
                                        item = q,
                                        onToggle = { onAction(CopyFiAction.ToggleQueueItem(q.id)) },
                                        onRemove = { onAction(CopyFiAction.RemoveQueueItem(q.id)) },
                                    )
                                }
                            }
                        }
                    }
                }

                SelectTab.TEXT -> {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(
                            text = "Send text or a link",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        OutlinedTextField(
                            value = textDraft,
                            onValueChange = { textDraft = it },
                            placeholder = { Text("Type or paste text or a link") },
                            minLines = 4,
                            maxLines = 8,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Button(
                            onClick = {
                                val trimmed = textDraft.trim()
                                if (trimmed.isNotEmpty()) {
                                    onAction(CopyFiAction.SendClipboard(trimmed))
                                    textDraft = ""
                                }
                            },
                            enabled = textDraft.isNotBlank(),
                            colors = ButtonDefaults.buttonColors(containerColor = PickerAccentBlue),
                            shape = RoundedCornerShape(999.dp),
                            modifier = Modifier.align(Alignment.End),
                        ) {
                            Icon(Icons.AutoMirrored.Filled.Send, contentDescription = null, modifier = Modifier.size(17.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Send text")
                        }
                    }
                }
            }
        }

        // Pinned EasyShare-style bottom Send bar
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface)
                .padding(horizontal = 18.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(10.dp))
                    .clickable(enabled = includedCount > 0) { showSelectedSheet = true }
                    .padding(vertical = 8.dp, horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (includedCount > 0) {
                    Icon(
                        imageVector = Icons.Default.KeyboardArrowUp,
                        contentDescription = "View selected items",
                        modifier = Modifier.size(20.dp),
                        tint = MaterialTheme.colorScheme.onSurface,
                    )
                    Spacer(Modifier.width(6.dp))
                }
                Text(
                    text = if (includedCount > 0) {
                        "$includedCount ${if (includedCount == 1) "item" else "items"}/${PathUtils.formatBytes(includedBytes)}"
                    } else {
                        "No files selected"
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = if (includedCount > 0) FontWeight.SemiBold else FontWeight.Normal,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(12.dp))
            Button(
                onClick = { onAction(CopyFiAction.StartSendScanner) },
                enabled = includedCount > 0,
                shape = RoundedCornerShape(999.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = PickerAccentBlue,
                    contentColor = Color.White,
                    disabledContainerColor = PickerAccentBlueDisabled,
                    disabledContentColor = Color.White,
                ),
                contentPadding = PaddingValues(horizontal = 30.dp, vertical = 12.dp),
                modifier = Modifier.height(48.dp),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.Send,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "Send",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }

    if (showSelectedSheet) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { showSelectedSheet = false },
            sheetState = sheetState,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp)
                    .padding(bottom = 24.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Selected ($includedCount)",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                    )
                    TextButton(
                        onClick = {
                            onAction(CopyFiAction.ClearQueue)
                            showSelectedSheet = false
                        },
                    ) {
                        Icon(Icons.Default.Clear, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Clear all")
                    }
                }
                Spacer(Modifier.height(8.dp))
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height((minOf(state.queuedItems.size, 6) * 62).dp.coerceAtLeast(62.dp)),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(state.queuedItems, key = { it.id }) { q ->
                        QueuedItemRow(
                            item = q,
                            onToggle = { onAction(CopyFiAction.ToggleQueueItem(q.id)) },
                            onRemove = { onAction(CopyFiAction.RemoveQueueItem(q.id)) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MediaGridThumbnailTile(
    item: DeviceBrowserItem,
    selected: Boolean,
    onToggle: () -> Unit,
) {
    val context = LocalContext.current
    val bitmap by produceState<Bitmap?>(initialValue = DeviceMediaRepository.getCachedThumbnail(item.key), item.key) {
        if (value == null) {
            value = withContext(Dispatchers.IO) {
                DeviceMediaRepository.loadMediaThumbnail(context, item.key, item.uriString, item.isVideo)
            }
        }
    }

    Box(
        modifier = Modifier
            .aspectRatio(1f)
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .clickable(onClick = onToggle),
    ) {
        val loadedThumb = bitmap
        if (loadedThumb != null) {
            Image(
                bitmap = loadedThumb.asImageBitmap(),
                contentDescription = item.displayName,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = if (item.isVideo) Icons.Default.PlayArrow else Icons.Default.PhotoLibrary,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                    modifier = Modifier.size(28.dp),
                )
            }
        }

        if (selected) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(PickerAccentBlue.copy(alpha = 0.18f)),
            )
        }

        if (item.isVideo && item.durationMs > 0L) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .height(26.dp)
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(Color.Transparent, Color.Black.copy(alpha = 0.62f)),
                        ),
                    ),
            )
            Text(
                text = DeviceMediaRepository.formatDuration(item.durationMs),
                style = MaterialTheme.typography.labelSmall.copy(
                    color = Color.White,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                ),
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(horizontal = 6.dp, vertical = 4.dp),
            )
        }

        // Crisp top-right overlay checkbox matching Image 2
        Box(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(5.dp)
                .size(22.dp)
                .clip(RoundedCornerShape(4.dp))
                .background(if (selected) PickerAccentBlue else Color.Black.copy(alpha = 0.25f))
                .border(
                    width = 1.5.dp,
                    color = if (selected) PickerAccentBlue else Color.White.copy(alpha = 0.92f),
                    shape = RoundedCornerShape(4.dp),
                ),
            contentAlignment = Alignment.Center,
        ) {
            if (selected) {
                Icon(
                    imageVector = Icons.Default.Check,
                    contentDescription = "Selected",
                    tint = Color.White,
                    modifier = Modifier.size(15.dp),
                )
            }
        }
    }
}

@Composable
private fun SelectableItemList(
    items: List<DeviceBrowserItem>,
    emptyIcon: androidx.compose.ui.graphics.vector.ImageVector,
    emptyTitle: String,
    browseLabel: String?,
    onBrowse: (() -> Unit)?,
    isSelected: (DeviceBrowserItem) -> Boolean,
    onToggle: (DeviceBrowserItem) -> Unit,
    onToggleAll: (Boolean) -> Unit,
    showTopHeader: Boolean = true,
) {
    if (items.isEmpty()) {
        EmptyTabHint(
            icon = emptyIcon,
            title = emptyTitle,
            actionLabel = browseLabel,
            onAction = onBrowse,
        )
        return
    }
    val allVisual = selectionVisual(items.count(isSelected), items.size)
    Column(modifier = Modifier.fillMaxSize()) {
        if (showTopHeader) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "${items.size} items",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                SquareSelectCheckbox(
                    visual = allVisual,
                    onClick = { onToggleAll(allVisual != CheckVisual.CHECKED) },
                )
            }
        }
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            items(items, key = { it.key }) { item ->
                val selected = isSelected(item)
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = if (selected) PickerAccentBlue.copy(alpha = 0.08f) else MaterialTheme.colorScheme.surfaceContainer,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onToggle(item) }
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        ItemLeadingIcon(item)
                        Spacer(Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = item.displayName,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = item.subtitle.ifBlank { PathUtils.formatBytes(item.size) },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        SquareSelectCheckbox(
                            visual = if (selected) CheckVisual.CHECKED else CheckVisual.UNCHECKED,
                            onClick = { onToggle(item) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ItemLeadingIcon(item: DeviceBrowserItem) {
    if (item.isApp && item.packageName.isNotBlank()) {
        val context = LocalContext.current
        val iconBmp by produceState<Bitmap?>(initialValue = null, item.packageName) {
            value = withContext(Dispatchers.IO) {
                DeviceMediaRepository.loadAppIcon(context, item.packageName)
            }
        }
        val loadedIcon = iconBmp
        if (loadedIcon != null) {
            Image(
                bitmap = loadedIcon.asImageBitmap(),
                contentDescription = item.displayName,
                modifier = Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(10.dp)),
            )
            return
        }
    }

    Box(
        modifier = Modifier
            .size(40.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(PickerAccentBlue.copy(alpha = 0.12f)),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = when {
                item.isAudio -> Icons.Default.MusicNote
                item.isApp -> Icons.Default.Android
                else -> Icons.AutoMirrored.Filled.InsertDriveFile
            },
            contentDescription = null,
            tint = PickerAccentBlue,
            modifier = Modifier.size(22.dp),
        )
    }
}

@Composable
private fun QueuedItemRow(
    item: QueuedSendItem,
    onToggle: () -> Unit,
    onRemove: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onToggle)
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SquareSelectCheckbox(
                visual = if (item.included) CheckVisual.CHECKED else CheckVisual.UNCHECKED,
                onClick = onToggle,
            )
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = item.relPath,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = PathUtils.formatBytes(item.size),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            IconButton(
                onClick = onRemove,
                modifier = Modifier.size(34.dp),
            ) {
                Icon(
                    imageVector = Icons.Default.DeleteOutline,
                    contentDescription = "Remove",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

@Composable
private fun SquareSelectCheckbox(
    visual: CheckVisual,
    onClick: () -> Unit,
) {
    val filled = visual != CheckVisual.UNCHECKED
    Box(
        modifier = Modifier
            .size(22.dp)
            .clip(RoundedCornerShape(4.dp))
            .background(if (filled) PickerAccentBlue else Color.Transparent)
            .border(
                width = 1.6.dp,
                color = if (filled) PickerAccentBlue else MaterialTheme.colorScheme.outline,
                shape = RoundedCornerShape(4.dp),
            )
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        when (visual) {
            CheckVisual.CHECKED -> Icon(
                imageVector = Icons.Default.Check,
                contentDescription = "Selected",
                tint = Color.White,
                modifier = Modifier.size(15.dp),
            )
            CheckVisual.INDETERMINATE -> Icon(
                imageVector = Icons.Default.Remove,
                contentDescription = "Partially selected",
                tint = Color.White,
                modifier = Modifier.size(15.dp),
            )
            CheckVisual.UNCHECKED -> Unit
        }
    }
}

@Composable
private fun PermissionPromptPanel(
    title: String,
    subtitle: String,
    primaryLabel: String,
    onPrimary: () -> Unit,
    secondaryLabel: String,
    onSecondary: () -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(28.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Box(
                modifier = Modifier
                    .size(72.dp)
                    .clip(CircleShape)
                    .background(PickerAccentBlue.copy(alpha = 0.1f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Default.PermMedia,
                    contentDescription = null,
                    tint = PickerAccentBlue,
                    modifier = Modifier.size(34.dp),
                )
            }
            Spacer(Modifier.height(16.dp))
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(18.dp))
            Button(
                onClick = onPrimary,
                shape = RoundedCornerShape(999.dp),
                colors = ButtonDefaults.buttonColors(containerColor = PickerAccentBlue),
            ) {
                Text(primaryLabel)
            }
            Spacer(Modifier.height(8.dp))
            OutlinedButton(
                onClick = onSecondary,
                shape = RoundedCornerShape(999.dp),
            ) {
                Text(secondaryLabel)
            }
        }
    }
}

@Composable
private fun EmptyTabHint(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    actionLabel: String?,
    onAction: (() -> Unit)?,
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(32.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                modifier = Modifier.size(44.dp),
            )
            Spacer(Modifier.height(12.dp))
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            if (actionLabel != null && onAction != null) {
                Spacer(Modifier.height(14.dp))
                OutlinedButton(
                    onClick = onAction,
                    shape = RoundedCornerShape(999.dp),
                ) {
                    Text(actionLabel)
                }
            }
        }
    }
}

@Composable
private fun LoadingCenter() {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        CircularProgressIndicator(color = PickerAccentBlue)
    }
}

private fun selectionVisual(selectedCount: Int, totalCount: Int): CheckVisual = when {
    totalCount <= 0 || selectedCount <= 0 -> CheckVisual.UNCHECKED
    selectedCount >= totalCount -> CheckVisual.CHECKED
    else -> CheckVisual.INDETERMINATE
}
