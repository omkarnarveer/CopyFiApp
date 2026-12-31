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
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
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
import com.example.copyfi.ui.components.CopyFiBrandMark
import com.example.copyfi.ui.components.TagTone
import com.example.copyfi.ui.screens.ReceiveScreen
import com.example.copyfi.ui.screens.HistoryScreen
import com.example.copyfi.ui.screens.SendScreen
import com.example.copyfi.ui.screens.SettingsScreen
import com.example.copyfi.ui.screens.SharesScreen
import com.example.copyfi.ui.state.CopyFiAction
import com.example.copyfi.ui.state.CopyFiModalState
import com.example.copyfi.ui.state.CopyFiTab
import com.example.copyfi.ui.state.CopyFiUiState
import com.example.copyfi.ui.state.TreePickerPurpose
import com.example.copyfi.ui.theme.CopyFiTheme
import com.example.copyfi.ui.theme.isCopyFiDarkTheme
import com.example.copyfi.ui.viewmodel.CopyFiViewModel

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
    val snackbarHostState = remember { SnackbarHostState() }
    var treePickerPurpose by remember { mutableStateOf(TreePickerPurpose.QUEUE_FOLDER) }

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

    val isOverlayScreen = state.showSettings || state.showRemoteBrowser

    BackHandler(enabled = isOverlayScreen) {
        if (state.showSettings) viewModel.dispatch(CopyFiAction.CloseSettings)
        else if (state.showRemoteBrowser) viewModel.dispatch(CopyFiAction.CloseRemoteBrowser)
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            Column {
                if (state.showSettings) {
                    TopAppBar(
                        title = { Text("Settings", fontWeight = FontWeight.Bold) },
                        navigationIcon = {
                            IconButton(onClick = { viewModel.dispatch(CopyFiAction.CloseSettings) }) {
                                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                            }
                        },
                    )
                } else if (state.showRemoteBrowser) {
                    TopAppBar(
                        title = {
                            Text(
                                text = state.remoteBrowser.peerName.ifBlank { "Shared Files" },
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                        navigationIcon = {
                            IconButton(onClick = { viewModel.dispatch(CopyFiAction.CloseRemoteBrowser) }) {
                                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                            }
                        },
                    )
                } else {
                    val statusSubtitle = when {
                        state.activeSession != null -> "Paired · ${state.activeSession.peer_name}"
                        state.primaryIp != "127.0.0.1" -> "Ready · ${state.primaryIp}"
                        else -> "Connect to a network to share"
                    }
                    TopAppBar(
                        title = {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                CopyFiBrandMark()
                                Column {
                                    Text("CopyFi", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.ExtraBold)
                                    Text(
                                        text = statusSubtitle,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        },
                        actions = {
                            IconButton(onClick = { viewModel.dispatch(CopyFiAction.OpenModal(CopyFiModalState.QrScanner)) }) {
                                Icon(Icons.Default.QrCodeScanner, contentDescription = "Scan QR Code")
                            }
                            IconButton(onClick = { viewModel.dispatch(CopyFiAction.OpenSettings) }) {
                                Icon(Icons.Default.Settings, contentDescription = "Settings")
                            }
                        },
                    )
                }

                if (!isOverlayScreen) {
                    state.pendingWebApprovals.firstOrNull()?.let { req ->
                        CopyFiAlertStrip(
                            tone = TagTone.Blue,
                            message = "${req.name} (${req.ip}) wants to connect",
                            primaryLabel = "Allow",
                            onPrimary = { viewModel.dispatch(CopyFiAction.DecideWebApproval(req.client_id, true)) },
                            secondaryLabel = "Deny",
                            onSecondary = { viewModel.dispatch(CopyFiAction.DecideWebApproval(req.client_id, false)) },
                        )
                    }
                }
            }
        },
        bottomBar = {
            if (!isOverlayScreen) {
                NavigationBar {
                    val navItems = listOf(
                        Triple(CopyFiTab.SEND, Icons.Default.ArrowUpward, state.stagedCount),
                        Triple(CopyFiTab.RECEIVE, Icons.Default.ArrowDownward, state.webClients.size),
                        Triple(CopyFiTab.HISTORY, Icons.Default.History, state.activeOrResumableTaskCount),
                    )
                    for ((tab, icon, badgeCount) in navItems) {
                        NavigationBarItem(
                            selected = state.currentTab == tab,
                            onClick = { viewModel.dispatch(CopyFiAction.SelectTab(tab)) },
                            icon = {
                                if (badgeCount > 0) {
                                    BadgedBox(badge = { Badge { Text(badgeCount.toString()) } }) {
                                        Icon(icon, contentDescription = tab.label)
                                    }
                                } else {
                                    Icon(icon, contentDescription = tab.label)
                                }
                            },
                            label = { Text(tab.label, maxLines = 1) },
                        )
                    }
                }
            }
        },
    ) { innerPadding ->
        Surface(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            color = MaterialTheme.colorScheme.background,
        ) {
            when {
                state.showSettings -> SettingsScreen(
                    config = state.config,
                    onAction = viewModel::dispatch,
                    onPickReceiveDir = {
                        treePickerPurpose = TreePickerPurpose.DEFAULT_RECEIVE_DIR
                        try { folderTreePicker.launch(null) } catch (_: Exception) {}
                    },
                )
                state.showRemoteBrowser -> SharesScreen(
                    state = state,
                    onAction = viewModel::dispatch,
                    onUploadToRemoteShare = {
                        try { remoteUploadPicker.launch(arrayOf("*/*")) } catch (_: Exception) {}
                    },
                )
                state.currentTab == CopyFiTab.SEND -> SendScreen(
                    state = state,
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
                state.currentTab == CopyFiTab.RECEIVE -> ReceiveScreen(
                    state = state,
                    onAction = viewModel::dispatch,
                )
                state.currentTab == CopyFiTab.HISTORY -> HistoryScreen(
                    state = state,
                    onAction = viewModel::dispatch,
                )
            }
        }
    }

    when (val m = state.modal) {
        CopyFiModalState.None -> Unit
        CopyFiModalState.QrScanner -> QrScannerDialog(
            onDismiss = { viewModel.dispatch(CopyFiAction.CloseModal) },
            onResult = { scanned -> viewModel.dispatch(CopyFiAction.ConnectByQrOrHost(scanned)) },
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
