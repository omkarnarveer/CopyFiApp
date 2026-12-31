package com.example.copyfi

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.QrCode2
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.example.copyfi.engine.CopyFiEngine
import com.example.copyfi.service.CopyFiForegroundService
import com.example.copyfi.ui.ConnectIpDialog
import com.example.copyfi.ui.InboundHandshakeDialog
import com.example.copyfi.ui.IncomingOfferDialog
import com.example.copyfi.ui.OutboundHandshakeDialog
import com.example.copyfi.ui.QrScannerDialog
import com.example.copyfi.ui.RemotePreviewDialog
import com.example.copyfi.ui.SendTextDialog
import com.example.copyfi.ui.components.CopyFiAlertStrip
import com.example.copyfi.ui.components.TagTone
import com.example.copyfi.ui.screens.COPYFI_RELEASE_URL
import com.example.copyfi.ui.screens.CloneExportScreen
import com.example.copyfi.ui.screens.DeviceCloneHubScreen
import com.example.copyfi.ui.screens.DeviceScannerScreen
import com.example.copyfi.ui.screens.FileTransferHubScreen
import com.example.copyfi.ui.screens.HistoryScreen
import com.example.copyfi.ui.screens.HomeBackgroundBackdrop
import com.example.copyfi.ui.screens.HomeScreen
import com.example.copyfi.ui.screens.MyQrCodeDialog
import com.example.copyfi.ui.screens.QrBridgeScreen
import com.example.copyfi.ui.screens.ReceiveScreen
import com.example.copyfi.ui.screens.ScanToConnectScreen
import com.example.copyfi.ui.screens.SelectFilesScreen
import com.example.copyfi.ui.screens.SettingsScreen
import com.example.copyfi.ui.screens.ShareAppScreen
import com.example.copyfi.ui.screens.SharesScreen
import com.example.copyfi.ui.state.CopyFiAction
import com.example.copyfi.ui.state.CopyFiModalState
import com.example.copyfi.ui.state.CopyFiScreen
import com.example.copyfi.ui.state.CopyFiUiState
import com.example.copyfi.ui.state.TreePickerPurpose
import com.example.copyfi.ui.theme.CopyFiTheme
import com.example.copyfi.ui.theme.isCopyFiDarkTheme
import com.example.copyfi.ui.viewmodel.CopyFiViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class MainActivity : ComponentActivity() {
    private val engine: CopyFiEngine by lazy { (application as CopyFiApp).engine }
    private val viewModel: CopyFiViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (engine.configStore.snapshot().run_in_background) {
            try {
                CopyFiForegroundService.start(this)
            } catch (_: Exception) {
                engine.start()
            }
        } else {
            engine.start()
        }
        handleIncomingShareIntent(intent)

        setContent {
            val state by viewModel.uiState.collectAsState()
            val darkTheme = isCopyFiDarkTheme(state.config.theme)
            LaunchedEffect(darkTheme) {
                val barStyle = if (darkTheme) {
                    SystemBarStyle.dark(Color.Transparent.toArgb())
                } else {
                    SystemBarStyle.light(Color.Transparent.toArgb(), Color.Transparent.toArgb())
                }
                enableEdgeToEdge(statusBarStyle = barStyle, navigationBarStyle = barStyle)
            }

            CopyFiTheme(themeMode = state.config.theme) {
                CopyFiRootScreen(
                    state = state,
                    viewModel = viewModel,
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIncomingShareIntent(intent)
    }

    private fun handleIncomingShareIntent(intent: Intent?) {
        if (intent == null) return
        try {
            when (intent.action) {
                Intent.ACTION_SEND -> {
                    val streamUri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                    } else {
                        @Suppress("DEPRECATION")
                        intent.getParcelableExtra(Intent.EXTRA_STREAM)
                    }
                    if (streamUri != null) {
                        viewModel.handleSharedUris(listOf(streamUri))
                    } else {
                        val txt = intent.getStringExtra(Intent.EXTRA_TEXT)
                        if (!txt.isNullOrBlank()) viewModel.handleSharedText(txt)
                    }
                }
                Intent.ACTION_SEND_MULTIPLE -> {
                    val uris = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
                    } else {
                        @Suppress("DEPRECATION")
                        intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM)
                    }
                    if (!uris.isNullOrEmpty()) viewModel.handleSharedUris(uris)
                }
            }
        } catch (_: Exception) {
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CopyFiRootScreen(
    state: CopyFiUiState,
    viewModel: CopyFiViewModel,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    var treePickerPurpose by remember { mutableStateOf(TreePickerPurpose.QUEUE_FOLDER) }
    var searchExpanded by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    var homeMenuExpanded by remember { mutableStateOf(false) }

    LaunchedEffect(state.currentScreen) {
        if (state.currentScreen != CopyFiScreen.SEND_SELECT) {
            searchExpanded = false
            searchQuery = ""
        }
    }

    val notifPermLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            try {
                notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            } catch (_: Exception) {
            }
        }
    }

    LaunchedEffect(Unit) {
        viewModel.toasts.collect { (_, msg) ->
            snackbarHostState.showSnackbar(msg)
        }
    }

    val filesPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) viewModel.dispatch(CopyFiAction.QueueUris(uris))
    }

    val mediaPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) viewModel.dispatch(CopyFiAction.QueueUris(uris))
    }

    val remoteUploadPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) viewModel.dispatch(CopyFiAction.UploadRemoteUris(uris))
    }

    val folderTreePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { treeUri ->
        if (treeUri != null) {
            try {
                val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                context.contentResolver.takePersistableUriPermission(treeUri, flags)
            } catch (_: Exception) {
                try {
                    context.contentResolver.takePersistableUriPermission(treeUri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                } catch (_: Exception) {
                }
            }
            when (treePickerPurpose) {
                TreePickerPurpose.QUEUE_FOLDER -> viewModel.dispatch(CopyFiAction.QueueFolderTree(treeUri))
                TreePickerPurpose.DEFAULT_RECEIVE_DIR -> viewModel.dispatch(CopyFiAction.SetDefaultReceiveTree(treeUri))
                TreePickerPurpose.INCOMING_OFFER_DEST -> viewModel.dispatch(CopyFiAction.SetOfferPickedDestTree(treeUri))
            }
        }
    }

    fun shareCopyFiLink() {
        try {
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, COPYFI_RELEASE_URL)
            }
            context.startActivity(Intent.createChooser(intent, "Share CopyFi"))
        } catch (_: Exception) {
            viewModel.dispatch(CopyFiAction.Toast("Unable to open share sheet"))
        }
    }

    fun shareCopyFiApk() {
        scope.launch {
            val sharedApkUri = withContext(Dispatchers.IO) {
                try {
                    val src = File(context.applicationInfo.publicSourceDir)
                    val dst = File(context.cacheDir, "CopyFi.apk")
                    src.copyTo(dst, overwrite = true)
                    FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", dst)
                } catch (_: Exception) {
                    null
                }
            }
            try {
                if (sharedApkUri != null) {
                    val intent = Intent(Intent.ACTION_SEND).apply {
                        type = "application/vnd.android.package-archive"
                        putExtra(Intent.EXTRA_STREAM, sharedApkUri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    context.startActivity(Intent.createChooser(intent, "Share CopyFi APK"))
                } else {
                    shareCopyFiLink()
                }
            } catch (_: Exception) {
                viewModel.dispatch(CopyFiAction.Toast("Unable to open share sheet"))
            }
        }
    }

    val isHome = state.currentScreen == CopyFiScreen.HOME

    BackHandler(enabled = !isHome) {
        if (state.currentScreen == CopyFiScreen.SEND_SELECT && searchExpanded) {
            searchExpanded = false
            searchQuery = ""
        } else {
            viewModel.dispatch(CopyFiAction.NavigateBack)
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        if (isHome) {
            HomeBackgroundBackdrop()
        }

        Scaffold(
            containerColor = if (isHome) Color.Transparent else MaterialTheme.colorScheme.background,
            snackbarHost = { SnackbarHost(snackbarHostState) },
            topBar = {
                Column {
                    when (state.currentScreen) {
                        CopyFiScreen.HOME -> TopAppBar(
                            colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent),
                            title = {
                                Text(
                                    text = "CopyFi",
                                    style = MaterialTheme.typography.headlineSmall.copy(
                                        fontWeight = FontWeight.Medium,
                                        fontSize = 25.sp,
                                    ),
                                )
                            },
                            actions = {
                                IconButton(onClick = { viewModel.dispatch(CopyFiAction.OpenModal(CopyFiModalState.QrScanner)) }) {
                                    Icon(Icons.Default.QrCodeScanner, contentDescription = "Scan QR Code")
                                }
                                Box {
                                    IconButton(onClick = { homeMenuExpanded = true }) {
                                        if (state.activeOrResumableTaskCount > 0) {
                                            BadgedBox(badge = { Badge { Text(state.activeOrResumableTaskCount.toString()) } }) {
                                                Icon(Icons.Default.MoreVert, contentDescription = "More options")
                                            }
                                        } else {
                                            Icon(Icons.Default.MoreVert, contentDescription = "More options")
                                        }
                                    }
                                    MaterialTheme(shapes = MaterialTheme.shapes.copy(extraSmall = RoundedCornerShape(16.dp))) {
                                        DropdownMenu(
                                            expanded = homeMenuExpanded,
                                            onDismissRequest = { homeMenuExpanded = false },
                                            containerColor = MaterialTheme.colorScheme.surface,
                                        ) {
                                            DropdownMenuItem(
                                                text = { Text("Back up to PC", style = MaterialTheme.typography.bodyLarge) },
                                                onClick = {
                                                    homeMenuExpanded = false
                                                    viewModel.dispatch(CopyFiAction.OpenScreen(CopyFiScreen.PC_BACKUP))
                                                },
                                            )
                                            DropdownMenuItem(
                                                text = { Text("Share CopyFi", style = MaterialTheme.typography.bodyLarge) },
                                                onClick = {
                                                    homeMenuExpanded = false
                                                    viewModel.dispatch(CopyFiAction.OpenScreen(CopyFiScreen.SHARE_APP))
                                                },
                                            )
                                            HorizontalDivider(
                                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                                                color = MaterialTheme.colorScheme.outlineVariant,
                                            )
                                            DropdownMenuItem(
                                                text = { Text("History", style = MaterialTheme.typography.bodyLarge) },
                                                onClick = {
                                                    homeMenuExpanded = false
                                                    viewModel.dispatch(CopyFiAction.OpenScreen(CopyFiScreen.HISTORY))
                                                },
                                            )
                                            DropdownMenuItem(
                                                text = { Text("Settings", style = MaterialTheme.typography.bodyLarge) },
                                                onClick = {
                                                    homeMenuExpanded = false
                                                    viewModel.dispatch(CopyFiAction.OpenScreen(CopyFiScreen.SETTINGS))
                                                },
                                            )
                                        }
                                    }
                                }
                            },
                        )

                        CopyFiScreen.DEVICE_CLONE,
                        CopyFiScreen.IPHONE_TRANSFER,
                        CopyFiScreen.PC_BACKUP,
                        -> TopAppBar(
                            colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface),
                            title = {},
                            navigationIcon = {
                                IconButton(onClick = { viewModel.dispatch(CopyFiAction.NavigateBack) }) {
                                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                                }
                            },
                        )

                        CopyFiScreen.CLONE_EXPORT -> TopAppBar(
                            colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface),
                            title = { Text("Device clone", fontWeight = FontWeight.SemiBold) },
                            navigationIcon = {
                                IconButton(onClick = { viewModel.dispatch(CopyFiAction.NavigateBack) }) {
                                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                                }
                            },
                        )

                        CopyFiScreen.FILE_TRANSFER -> TopAppBar(
                            colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface),
                            title = {},
                            navigationIcon = {
                                IconButton(onClick = { viewModel.dispatch(CopyFiAction.NavigateBack) }) {
                                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                                }
                            },
                            actions = {
                                IconButton(onClick = { viewModel.dispatch(CopyFiAction.OpenScreen(CopyFiScreen.HISTORY)) }) {
                                    if (state.activeOrResumableTaskCount > 0) {
                                        BadgedBox(badge = { Badge { Text(state.activeOrResumableTaskCount.toString()) } }) {
                                            Icon(Icons.Default.History, contentDescription = "History")
                                        }
                                    } else {
                                        Icon(Icons.Default.History, contentDescription = "History")
                                    }
                                }
                            },
                        )

                        CopyFiScreen.SEND_SELECT -> if (searchExpanded) {
                            TopAppBar(
                                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface),
                                navigationIcon = {
                                    IconButton(onClick = {
                                        searchExpanded = false
                                        searchQuery = ""
                                    }) {
                                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Close search")
                                    }
                                },
                                title = {
                                    TextField(
                                        value = searchQuery,
                                        onValueChange = { searchQuery = it },
                                        placeholder = { Text("Search files…") },
                                        singleLine = true,
                                        colors = TextFieldDefaults.colors(
                                            focusedContainerColor = Color.Transparent,
                                            unfocusedContainerColor = Color.Transparent,
                                            focusedIndicatorColor = Color.Transparent,
                                            unfocusedIndicatorColor = Color.Transparent,
                                        ),
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                },
                                actions = {
                                    if (searchQuery.isNotEmpty()) {
                                        IconButton(onClick = { searchQuery = "" }) {
                                            Icon(Icons.Default.Close, contentDescription = "Clear search")
                                        }
                                    }
                                },
                            )
                        } else {
                            TopAppBar(
                                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface),
                                title = { Text("Select files", fontWeight = FontWeight.SemiBold) },
                                navigationIcon = {
                                    IconButton(onClick = { viewModel.dispatch(CopyFiAction.NavigateBack) }) {
                                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                                    }
                                },
                                actions = {
                                    IconButton(onClick = { searchExpanded = true }) {
                                        Icon(Icons.Default.Search, contentDescription = "Search")
                                    }
                                    IconButton(onClick = { viewModel.dispatch(CopyFiAction.OpenScreen(CopyFiScreen.HISTORY)) }) {
                                        if (state.activeOrResumableTaskCount > 0) {
                                            BadgedBox(badge = { Badge { Text(state.activeOrResumableTaskCount.toString()) } }) {
                                                Icon(Icons.Default.History, contentDescription = "History")
                                            }
                                        } else {
                                            Icon(Icons.Default.History, contentDescription = "History")
                                        }
                                    }
                                },
                            )
                        }

                        CopyFiScreen.DEVICE_SCANNER -> TopAppBar(
                            colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface),
                            title = { Text("Select device", fontWeight = FontWeight.SemiBold) },
                            navigationIcon = {
                                IconButton(onClick = { viewModel.dispatch(CopyFiAction.NavigateBack) }) {
                                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                                }
                            },
                            actions = {
                                IconButton(onClick = { viewModel.dispatch(CopyFiAction.OpenScreen(CopyFiScreen.SCAN_TO_CONNECT)) }) {
                                    Icon(Icons.Default.QrCode2, contentDescription = "Show QR code")
                                }
                                IconButton(onClick = { viewModel.dispatch(CopyFiAction.ScanLan) }) {
                                    Icon(Icons.Default.Refresh, contentDescription = "Scan again")
                                }
                            },
                        )

                        CopyFiScreen.RECEIVE -> TopAppBar(
                            colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface),
                            title = { Text("I want to receive", fontWeight = FontWeight.SemiBold) },
                            navigationIcon = {
                                IconButton(onClick = { viewModel.dispatch(CopyFiAction.NavigateBack) }) {
                                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                                }
                            },
                            actions = {
                                IconButton(onClick = { viewModel.dispatch(CopyFiAction.OpenScreen(CopyFiScreen.SCAN_TO_CONNECT)) }) {
                                    Icon(Icons.Default.QrCode2, contentDescription = "Show my QR code")
                                }
                            },
                        )

                        CopyFiScreen.SCAN_TO_CONNECT -> TopAppBar(
                            colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface),
                            title = { Text("Scan to connect", fontWeight = FontWeight.SemiBold) },
                            navigationIcon = {
                                IconButton(onClick = { viewModel.dispatch(CopyFiAction.NavigateBack) }) {
                                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                                }
                            },
                        )

                        CopyFiScreen.SHARE_APP -> TopAppBar(
                            colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface),
                            title = { Text("Share CopyFi", fontWeight = FontWeight.SemiBold) },
                            navigationIcon = {
                                IconButton(onClick = { viewModel.dispatch(CopyFiAction.NavigateBack) }) {
                                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                                }
                            },
                        )

                        CopyFiScreen.HISTORY -> TopAppBar(
                            colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface),
                            title = { Text("Transfer history", fontWeight = FontWeight.SemiBold) },
                            navigationIcon = {
                                IconButton(onClick = { viewModel.dispatch(CopyFiAction.NavigateBack) }) {
                                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                                }
                            },
                            actions = {
                                if (state.history.isNotEmpty()) {
                                    IconButton(onClick = { viewModel.dispatch(CopyFiAction.ClearHistory) }) {
                                        Icon(Icons.Default.DeleteOutline, contentDescription = "Clear history")
                                    }
                                }
                            },
                        )

                        CopyFiScreen.SETTINGS -> TopAppBar(
                            title = { Text("Settings", fontWeight = FontWeight.SemiBold) },
                            navigationIcon = {
                                IconButton(onClick = { viewModel.dispatch(CopyFiAction.NavigateBack) }) {
                                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                                }
                            },
                        )

                        CopyFiScreen.REMOTE_BROWSER -> TopAppBar(
                            title = {
                                Text(
                                    text = state.remoteBrowser.peerName.ifBlank { "Shared Files" },
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            },
                            navigationIcon = {
                                IconButton(onClick = { viewModel.dispatch(CopyFiAction.NavigateBack) }) {
                                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                                }
                            },
                        )
                    }

                    state.pendingWebApprovals.firstOrNull()?.let { req ->
                        CopyFiAlertStrip(
                            tone = TagTone.Blue,
                            message = "${req.name} wants to connect",
                            primaryLabel = "Allow",
                            onPrimary = { viewModel.dispatch(CopyFiAction.DecideWebApproval(req.client_id, true)) },
                            secondaryLabel = "Deny",
                            onSecondary = { viewModel.dispatch(CopyFiAction.DecideWebApproval(req.client_id, false)) },
                        )
                    }
                }
            },
        ) { innerPadding ->
            Surface(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
                color = if (isHome) Color.Transparent else MaterialTheme.colorScheme.background,
            ) {
                when (state.currentScreen) {
                    CopyFiScreen.HOME -> HomeScreen(
                        state = state,
                        onAction = viewModel::dispatch,
                    )
                    CopyFiScreen.DEVICE_CLONE -> DeviceCloneHubScreen(
                        onAction = viewModel::dispatch,
                    )
                    CopyFiScreen.CLONE_EXPORT -> CloneExportScreen(
                        onAction = viewModel::dispatch,
                    )
                    CopyFiScreen.FILE_TRANSFER -> FileTransferHubScreen(
                        onAction = viewModel::dispatch,
                    )
                    CopyFiScreen.IPHONE_TRANSFER -> QrBridgeScreen(
                        state = state,
                        heading = "Transfer files from iPhone",
                        scanPromptTitle = "Scan the QR code using your iPhone:",
                        scanPromptBody = "Open Camera or Safari on your iPhone to scan the QR code and transfer files over your local network.",
                        onAction = viewModel::dispatch,
                    )
                    CopyFiScreen.PC_BACKUP -> QrBridgeScreen(
                        state = state,
                        heading = "Back up to PC",
                        scanPromptTitle = "Connect from your PC browser:",
                        scanPromptBody = "Share or copy the link to open CopyFi in any browser on your computer and back up files.",
                        onAction = viewModel::dispatch,
                    )
                    CopyFiScreen.SEND_SELECT -> SelectFilesScreen(
                        state = state,
                        searchQuery = searchQuery,
                        onAction = viewModel::dispatch,
                        onPickFiles = {
                            try { filesPicker.launch(arrayOf("*/*")) } catch (_: Exception) {}
                        },
                        onPickMedia = {
                            try { mediaPicker.launch(arrayOf("image/*", "video/*")) } catch (_: Exception) {}
                        },
                        onPickFolder = {
                            treePickerPurpose = TreePickerPurpose.QUEUE_FOLDER
                            try { folderTreePicker.launch(null) } catch (_: Exception) {}
                        },
                    )
                    CopyFiScreen.DEVICE_SCANNER -> DeviceScannerScreen(
                        state = state,
                        onAction = viewModel::dispatch,
                    )
                    CopyFiScreen.RECEIVE -> ReceiveScreen(
                        state = state,
                        onAction = viewModel::dispatch,
                    )
                    CopyFiScreen.SCAN_TO_CONNECT -> ScanToConnectScreen(
                        state = state,
                        onAction = viewModel::dispatch,
                    )
                    CopyFiScreen.SHARE_APP -> ShareAppScreen(
                        onMoreSharingOptions = { shareCopyFiLink() },
                        onShareApkFile = { shareCopyFiApk() },
                    )
                    CopyFiScreen.HISTORY -> HistoryScreen(
                        state = state,
                        onAction = viewModel::dispatch,
                    )
                    CopyFiScreen.SETTINGS -> SettingsScreen(
                        config = state.config,
                        onAction = viewModel::dispatch,
                        onPickReceiveDir = {
                            treePickerPurpose = TreePickerPurpose.DEFAULT_RECEIVE_DIR
                            try { folderTreePicker.launch(null) } catch (_: Exception) {}
                        },
                    )
                    CopyFiScreen.REMOTE_BROWSER -> SharesScreen(
                        state = state,
                        onAction = viewModel::dispatch,
                        onUploadToRemoteShare = {
                            try { remoteUploadPicker.launch(arrayOf("*/*")) } catch (_: Exception) {}
                        },
                    )
                }
            }
        }
    }

    when (val m = state.modal) {
        CopyFiModalState.None -> Unit
        CopyFiModalState.QrScanner -> QrScannerDialog(
            onDismiss = { viewModel.dispatch(CopyFiAction.CloseModal) },
            onResult = { scanned -> viewModel.dispatch(CopyFiAction.ConnectByQrOrHost(scanned)) },
        )
        CopyFiModalState.MyQrCode -> MyQrCodeDialog(
            state = state,
            onAction = viewModel::dispatch,
            onDismiss = { viewModel.dispatch(CopyFiAction.CloseModal) },
        )
        CopyFiModalState.ConnectIp -> ConnectIpDialog(
            onDismiss = { viewModel.dispatch(CopyFiAction.CloseModal) },
            onConnect = { hostInput -> viewModel.dispatch(CopyFiAction.ConnectByQrOrHost(hostInput)) },
        )
        CopyFiModalState.SendText -> SendTextDialog(
            onDismiss = { viewModel.dispatch(CopyFiAction.CloseModal) },
            onSend = { text ->
                viewModel.dispatch(CopyFiAction.SendClipboard(text))
                viewModel.dispatch(CopyFiAction.CloseModal)
            },
        )
        is CopyFiModalState.RemotePreview -> RemotePreviewDialog(
            name = m.name,
            previewUrl = m.previewUrl,
            onDownload = {
                viewModel.dispatch(
                    CopyFiAction.PullRemotePath(
                        shareId = state.remoteBrowser.currentShareId,
                        shareName = m.name,
                        subpath = m.path,
                    ),
                )
            },
            onDismiss = { viewModel.dispatch(CopyFiAction.CloseModal) },
        )
    }

    state.pendingHandshakes.firstOrNull()?.let { hs ->
        InboundHandshakeDialog(
            hs = hs,
            onAccept = { roles -> viewModel.dispatch(CopyFiAction.DecideHandshake(hs.session_id, true, roles)) },
            onDecline = { viewModel.dispatch(CopyFiAction.DecideHandshake(hs.session_id, false)) },
        )
    }

    state.outboundHandshake?.let { ob ->
        OutboundHandshakeDialog(
            state = ob,
            onHide = { viewModel.dispatch(CopyFiAction.DismissOutboundHandshake) },
        )
    }

    state.pendingOffers.firstOrNull()?.let { offer ->
        IncomingOfferDialog(
            offer = offer,
            initialDestDir = state.effectiveReceiveDir,
            storageVolumes = state.storageVolumes,
            pickedDestOverride = state.offerPickedDestOverride,
            onBrowseDest = {
                treePickerPurpose = TreePickerPurpose.INCOMING_OFFER_DEST
                try { folderTreePicker.launch(null) } catch (_: Exception) {}
            },
            onAccept = { dest, trust ->
                viewModel.dispatch(CopyFiAction.DecideOffer(offer.transferId, true, dest, trust))
            },
            onDecline = {
                viewModel.dispatch(CopyFiAction.DecideOffer(offer.transferId, false))
            },
        )
    }
}
