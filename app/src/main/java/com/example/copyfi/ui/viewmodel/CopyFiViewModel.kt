package com.example.copyfi.ui.viewmodel

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.copyfi.CopyFiApp
import com.example.copyfi.engine.CopyFiEngine
import com.example.copyfi.model.AppConfig
import com.example.copyfi.model.ClipboardEntry
import com.example.copyfi.model.LanDevice
import com.example.copyfi.model.OutboundHandshakeState
import com.example.copyfi.model.PairedSession
import com.example.copyfi.model.PeerDevice
import com.example.copyfi.model.PendingHandshake
import com.example.copyfi.model.PendingTransferOffer
import com.example.copyfi.model.PendingWebApproval
import com.example.copyfi.model.QueuedSendItem
import com.example.copyfi.model.TransferHistoryItem
import com.example.copyfi.model.TransferJob
import com.example.copyfi.model.WebClientInfo
import com.example.copyfi.ui.state.ConnectionBannerState
import com.example.copyfi.ui.state.CopyFiAction
import com.example.copyfi.ui.state.CopyFiModalState
import com.example.copyfi.ui.state.CopyFiScreen
import com.example.copyfi.ui.state.CopyFiUiState
import com.example.copyfi.ui.state.DeviceDirectoryMapper
import com.example.copyfi.ui.state.DeviceItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * Presentation-layer ViewModel encapsulating CopyFiEngine behind an immutable
 * reactive UI state stream and crash-safe action handlers.
 */
class CopyFiViewModel(application: Application) : AndroidViewModel(application) {
    private val engine: CopyFiEngine = (application as CopyFiApp).engine

    private data class NavigationState(
        val screen: CopyFiScreen = CopyFiScreen.HOME,
        val previousScreen: CopyFiScreen = CopyFiScreen.HOME,
        val modal: CopyFiModalState = CopyFiModalState.None,
        val offerPickedDestOverride: String? = null,
    )

    private val navState = MutableStateFlow(NavigationState())
    val toasts: SharedFlow<Pair<String, String>> = engine.toasts

    private val coreNetworkFlow = combine(
        engine.config,
        engine.primaryIp,
        engine.actualSharePort,
        engine.peers,
        engine.lanDevices,
        engine.scanning,
        engine.pairedSessions,
        engine.activeSessionId,
        engine.webClients,
    ) { arr ->
        @Suppress("UNCHECKED_CAST")
        CoreNetworkBundle(
            config = arr[0] as AppConfig,
            primaryIp = arr[1] as String,
            sharePort = arr[2] as Int,
            peers = arr[3] as List<PeerDevice>,
            lanDevices = arr[4] as List<LanDevice>,
            scanning = arr[5] as Boolean,
            pairedSessions = arr[6] as List<PairedSession>,
            activeSessionId = arr[7] as String,
            webClients = arr[8] as List<WebClientInfo>,
        )
    }

    private val workflowFlow = combine(
        engine.pendingHandshakes,
        engine.outboundHandshake,
        engine.pendingOffers,
        engine.pendingWebApprovals,
        engine.activeTransfers,
        engine.resumableTransfers,
        engine.history,
        engine.clipboard,
        engine.queuedItems,
    ) { arr ->
        @Suppress("UNCHECKED_CAST")
        WorkflowBundle(
            pendingHandshakes = arr[0] as List<PendingHandshake>,
            outboundHandshake = arr[1] as OutboundHandshakeState?,
            pendingOffers = arr[2] as List<PendingTransferOffer>,
            pendingWebApprovals = arr[3] as List<PendingWebApproval>,
            activeTransfers = arr[4] as List<TransferJob>,
            resumableTransfers = arr[5] as List<TransferJob>,
            history = arr[6] as List<TransferHistoryItem>,
            clipboardItems = arr[7] as List<ClipboardEntry>,
            queuedItems = arr[8] as List<QueuedSendItem>,
        )
    }

    val uiState: StateFlow<CopyFiUiState> = combine(
        navState,
        coreNetworkFlow,
        workflowFlow,
        engine.storageVolumes,
        engine.remoteBrowser,
        engine.qrState,
    ) { arr ->
        val nav = arr[0] as NavigationState
        val net = arr[1] as CoreNetworkBundle
        val wf = arr[2] as WorkflowBundle
        @Suppress("UNCHECKED_CAST")
        val volumes = arr[3] as List<com.example.copyfi.model.StorageVolumeInfo>
        val remote = arr[4] as com.example.copyfi.model.RemoteBrowserState
        val qr = arr[5] as com.example.copyfi.model.QrState

        val activeSess = net.pairedSessions.firstOrNull { it.session_id == net.activeSessionId }
            ?: net.pairedSessions.firstOrNull()

        val banner = when {
            activeSess != null -> ConnectionBannerState.Paired(activeSess)
            net.webClients.isNotEmpty() -> ConnectionBannerState.WebDrop(net.webClients.first())
            else -> ConnectionBannerState.Unpaired(net.peers.size)
        }

        val unified = DeviceDirectoryMapper.buildUnifiedList(
            pairedSessions = net.pairedSessions,
            activeSessionId = activeSess?.session_id.orEmpty(),
            lanDevices = net.lanDevices,
        )

        CopyFiUiState(
            currentScreen = nav.screen,
            modal = nav.modal,
            config = net.config,
            primaryIp = net.primaryIp,
            sharePort = net.sharePort,
            webUrl = engine.getWebUrl(),
            effectiveReceiveDir = engine.getEffectiveReceiveDir(),
            connectionBanner = banner,
            activeSession = activeSess,
            pairedSessions = net.pairedSessions,
            discoveredPeers = net.peers,
            unifiedDevices = unified,
            webClients = net.webClients,
            scanning = net.scanning,
            pendingHandshakes = wf.pendingHandshakes,
            outboundHandshake = wf.outboundHandshake,
            pendingOffers = wf.pendingOffers,
            pendingWebApprovals = wf.pendingWebApprovals,
            activeTransfers = wf.activeTransfers,
            resumableTransfers = wf.resumableTransfers,
            history = wf.history,
            clipboardItems = wf.clipboardItems,
            queuedItems = wf.queuedItems,
            storageVolumes = volumes,
            remoteBrowser = remote,
            qrState = qr,
            offerPickedDestOverride = nav.offerPickedDestOverride,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = CopyFiUiState(
            config = engine.config.value,
            primaryIp = engine.primaryIp.value,
            sharePort = engine.actualSharePort.value,
            webUrl = engine.getWebUrl(),
            effectiveReceiveDir = engine.getEffectiveReceiveDir(),
        ),
    )

    fun handleSharedUris(uris: List<Uri>) {
        if (uris.isEmpty()) return
        ingestUrisToQueue(uris)
        navigateTo(CopyFiScreen.SEND_SELECT)
    }

    fun handleSharedText(text: String) {
        if (text.isBlank()) return
        engine.sendClipboardToActivePeer(text)
    }

    fun dispatch(action: CopyFiAction) {
        when (action) {
            is CopyFiAction.OpenScreen -> {
                navigateTo(action.screen)
                if (action.screen == CopyFiScreen.RECEIVE) {
                    engine.scanLan()
                }
            }
            is CopyFiAction.NavigateBack -> navigateBack()
            is CopyFiAction.StartSendScanner -> {
                navigateTo(CopyFiScreen.DEVICE_SCANNER)
                engine.scanLan()
            }
            is CopyFiAction.OpenModal -> navState.value = navState.value.copy(modal = action.modal)
            is CopyFiAction.CloseModal -> navState.value = navState.value.copy(modal = CopyFiModalState.None)

            is CopyFiAction.QueueUris -> ingestUrisToQueue(action.uris)
            is CopyFiAction.QueueFolderTree -> ingestTreeUriToQueue(action.treeUri)
            is CopyFiAction.ToggleQueuedSelection -> engine.toggleQueuedSelection(action.item)
            is CopyFiAction.SetQueuedSelectionBatch -> engine.setQueuedSelectionBatch(action.items, action.selected)
            is CopyFiAction.StartCloneTransfer -> {
                if (action.items.isEmpty()) {
                    engine.notifyToast("info", "Select at least one category")
                } else {
                    engine.clearQueue()
                    engine.addQueuedItems(action.items)
                    navigateTo(CopyFiScreen.DEVICE_SCANNER, fromScreen = CopyFiScreen.CLONE_EXPORT)
                    engine.scanLan()
                }
            }
            is CopyFiAction.ToggleQueueItem -> engine.toggleQueueItem(action.id)
            is CopyFiAction.RemoveQueueItem -> engine.removeQueueItem(action.id)
            is CopyFiAction.ClearQueue -> engine.clearQueue()
            is CopyFiAction.SendToDevice -> dispatchSendToDevice(action.item)
            is CopyFiAction.SendClipboard -> engine.sendClipboardToActivePeer(action.text)
            is CopyFiAction.RotateQr -> engine.refreshQrState(forceRotate = true)
            is CopyFiAction.Toast -> engine.notifyToast("info", action.message)

            is CopyFiAction.ScanLan -> engine.scanLan()
            is CopyFiAction.ConnectByQrOrHost -> {
                val cur = navState.value
                val fromScanner = cur.screen == CopyFiScreen.DEVICE_SCANNER
                val items = if (fromScanner) engine.queuedItems.value.filter { it.included } else emptyList()
                navState.value = cur.copy(modal = CopyFiModalState.None)
                engine.connectByQrOrHost(
                    rawInput = action.rawInput,
                    autoPair = true,
                    onPaired = if (items.isNotEmpty()) {
                        { sess ->
                            engine.sendItemsToHost(sess.peer_host, sess.peer_port, sess.peer_name, items, sess.peer_id)
                            navigateTo(CopyFiScreen.HISTORY, fromScreen = CopyFiScreen.HOME)
                        }
                    } else {
                        null
                    },
                )
            }
            is CopyFiAction.UnpairSession -> engine.unpairSession(action.sessionId)
            is CopyFiAction.BrowsePeerShares -> {
                engine.loadRemoteShares(action.host, action.port, action.name)
                navigateTo(CopyFiScreen.REMOTE_BROWSER)
            }
            is CopyFiAction.DisconnectWebClient -> engine.disconnectWebClient(action.ip)

            is CopyFiAction.OpenRemoteFolder -> engine.openRemoteFolder(action.shareId, action.shareName, action.subpath)
            is CopyFiAction.CloseRemoteFolder -> engine.closeRemoteShareFolder()
            is CopyFiAction.PullRemotePath -> {
                val rb = engine.remoteBrowser.value
                if (rb.host.isNotBlank()) {
                    engine.copyFromRemoteShare(rb.host, rb.port, rb.peerName, action.shareId, action.subpath, action.shareName)
                    navigateTo(CopyFiScreen.HISTORY, fromScreen = CopyFiScreen.HOME)
                }
            }
            is CopyFiAction.UploadRemoteUris -> engine.uploadUrisToRemoteShare(action.uris)
            is CopyFiAction.CreateRemoteFolder -> engine.createRemoteFolder(action.name)
            is CopyFiAction.DeleteRemoteItem -> engine.deleteRemoteItem(action.path)
            is CopyFiAction.PreviewRemoteFile -> {
                val rb = engine.remoteBrowser.value
                val cfg = engine.config.value
                val url = engine.protocol.buildRemotePreviewUrl(
                    host = rb.host,
                    port = rb.port,
                    shareId = rb.currentShareId,
                    path = action.path,
                    pin = if (cfg.require_pin) cfg.pin_code else "",
                )
                navState.value = navState.value.copy(
                    modal = CopyFiModalState.RemotePreview(action.name, action.path, url),
                )
            }

            is CopyFiAction.PauseTransfer -> engine.pauseTransfer(action.transferId, false)
            is CopyFiAction.ResumeTransfer -> {
                try {
                    engine.resumeTransfer(action.transferId)
                    navigateTo(CopyFiScreen.HISTORY, fromScreen = CopyFiScreen.HOME)
                } catch (e: Exception) {
                    engine.notifyToast("error", e.message ?: "Unable to resume")
                }
            }
            is CopyFiAction.ResumeAllTransfers -> {
                val count = engine.resumeAllTransfers()
                if (count > 0) navigateTo(CopyFiScreen.HISTORY, fromScreen = CopyFiScreen.HOME)
            }
            is CopyFiAction.CancelTransfer -> engine.cancelTransfer(action.transferId, deleteParts = true)
            is CopyFiAction.ClearHistory -> engine.clearHistory()

            is CopyFiAction.DecideWebApproval -> engine.decideWebApproval(action.clientId, action.approved)
            is CopyFiAction.DecideHandshake -> {
                if (action.accepted) engine.decideHandshake(action.sessionId, true, action.roles)
                else engine.decideHandshake(action.sessionId, false)
            }
            is CopyFiAction.DismissOutboundHandshake -> engine.dismissOutboundHandshake()
            is CopyFiAction.SetOfferPickedDestTree -> {
                val writable = engine.storage.resolveTreeUriToWritableDir(action.treeUri)
                if (writable != null) {
                    navState.value = navState.value.copy(offerPickedDestOverride = writable)
                } else {
                    engine.notifyToast("info", "Please choose a folder in internal storage")
                }
            }
            is CopyFiAction.DecideOffer -> {
                val cur = navState.value
                navState.value = cur.copy(
                    offerPickedDestOverride = null,
                    screen = if (action.accepted) CopyFiScreen.HISTORY else cur.screen,
                    previousScreen = if (action.accepted) CopyFiScreen.HOME else cur.previousScreen,
                )
                engine.decideOffer(action.transferId, action.accepted, action.destDir, action.trustSender)
            }

            is CopyFiAction.SetDefaultReceiveTree -> {
                val writable = engine.storage.resolveTreeUriToWritableDir(action.treeUri)
                if (writable != null) {
                    engine.updateSettings { it.copy(receive_dir = writable) }
                } else {
                    engine.notifyToast("info", "Please pick a folder in internal storage (e.g. Downloads/CopyFi)")
                }
            }
            is CopyFiAction.UpdateConfig -> engine.updateSettings(action.transform)
        }
    }

    private fun navigateTo(screen: CopyFiScreen, fromScreen: CopyFiScreen? = null) {
        val cur = navState.value
        val prev = fromScreen ?: if (cur.screen != screen) cur.screen else cur.previousScreen
        navState.value = cur.copy(
            screen = screen,
            previousScreen = prev,
        )
    }

    private fun navigateBack() {
        val cur = navState.value
        val target = when (cur.screen) {
            CopyFiScreen.HOME -> CopyFiScreen.HOME
            CopyFiScreen.DEVICE_CLONE -> CopyFiScreen.HOME
            CopyFiScreen.CLONE_EXPORT -> CopyFiScreen.DEVICE_CLONE
            CopyFiScreen.FILE_TRANSFER -> CopyFiScreen.HOME
            CopyFiScreen.IPHONE_TRANSFER -> CopyFiScreen.FILE_TRANSFER
            CopyFiScreen.PC_BACKUP -> CopyFiScreen.HOME
            CopyFiScreen.SEND_SELECT -> CopyFiScreen.FILE_TRANSFER
            CopyFiScreen.DEVICE_SCANNER -> if (cur.previousScreen == CopyFiScreen.CLONE_EXPORT) CopyFiScreen.CLONE_EXPORT else CopyFiScreen.SEND_SELECT
            CopyFiScreen.RECEIVE -> if (cur.previousScreen == CopyFiScreen.DEVICE_CLONE) CopyFiScreen.DEVICE_CLONE else CopyFiScreen.FILE_TRANSFER
            CopyFiScreen.SCAN_TO_CONNECT -> when (cur.previousScreen) {
                CopyFiScreen.DEVICE_SCANNER, CopyFiScreen.RECEIVE -> cur.previousScreen
                else -> CopyFiScreen.HOME
            }
            CopyFiScreen.SHARE_APP -> when (cur.previousScreen) {
                CopyFiScreen.SCAN_TO_CONNECT, CopyFiScreen.IPHONE_TRANSFER, CopyFiScreen.PC_BACKUP -> cur.previousScreen
                else -> CopyFiScreen.HOME
            }
            CopyFiScreen.HISTORY -> when (cur.previousScreen) {
                CopyFiScreen.FILE_TRANSFER, CopyFiScreen.SEND_SELECT -> cur.previousScreen
                else -> CopyFiScreen.HOME
            }
            CopyFiScreen.SETTINGS -> CopyFiScreen.HOME
            CopyFiScreen.REMOTE_BROWSER -> if (cur.previousScreen != CopyFiScreen.REMOTE_BROWSER) cur.previousScreen else CopyFiScreen.HOME
        }
        val nextPrev = when (target) {
            CopyFiScreen.SEND_SELECT -> CopyFiScreen.FILE_TRANSFER
            CopyFiScreen.CLONE_EXPORT -> CopyFiScreen.DEVICE_CLONE
            CopyFiScreen.DEVICE_SCANNER -> CopyFiScreen.SEND_SELECT
            CopyFiScreen.RECEIVE -> CopyFiScreen.FILE_TRANSFER
            else -> CopyFiScreen.HOME
        }
        navState.value = cur.copy(
            screen = target,
            previousScreen = nextPrev,
        )
    }

    private fun dispatchSendToDevice(item: DeviceItem) {
        val sendStaged = navState.value.screen == CopyFiScreen.DEVICE_SCANNER
        when (item) {
            is DeviceItem.PairedLanPeer -> {
                if (!sendStaged) {
                    engine.setActiveSession(item.session.session_id)
                    engine.notifyToast("info", "Connected to ${item.name}")
                    return
                }
                val items = engine.queuedItems.value.filter { it.included }
                if (items.isEmpty()) {
                    engine.notifyToast("info", "Select files first")
                    navigateTo(CopyFiScreen.SEND_SELECT)
                } else {
                    engine.setActiveSession(item.session.session_id)
                    engine.sendItemsToHost(
                        host = item.host,
                        port = item.port,
                        peerName = item.name,
                        items = items,
                        peerId = item.session.peer_id,
                    )
                    navigateTo(CopyFiScreen.HISTORY, fromScreen = CopyFiScreen.HOME)
                }
            }
            is DeviceItem.WebBrowserPeer -> {
                if (!sendStaged) {
                    engine.notifyToast("info", "Browser ready to share")
                    return
                }
                dispatchSendToWeb(item.device)
            }
            is DeviceItem.DiscoveredLanPeer -> {
                val items = if (sendStaged) engine.queuedItems.value.filter { it.included } else emptyList()
                engine.initiateHandshake(
                    host = item.device.ip,
                    port = item.device.share_port,
                    onPaired = if (sendStaged && items.isNotEmpty()) {
                        { sess ->
                            engine.sendItemsToHost(
                                host = sess.peer_host,
                                port = sess.peer_port,
                                peerName = sess.peer_name,
                                items = items,
                                peerId = sess.peer_id,
                            )
                            navigateTo(CopyFiScreen.HISTORY, fromScreen = CopyFiScreen.HOME)
                        }
                    } else {
                        null
                    },
                )
            }
        }
    }

    private fun dispatchSendToWeb(device: LanDevice) {
        val items = engine.queuedItems.value.filter { it.included }
        if (items.isEmpty()) {
            engine.notifyToast("info", "Select files first")
            navigateTo(CopyFiScreen.SEND_SELECT)
        } else {
            engine.sendItemsToWebClient(items, device.ip, device.client_id, device.name)
            navigateTo(CopyFiScreen.HISTORY, fromScreen = CopyFiScreen.HOME)
        }
    }

    private fun ingestUrisToQueue(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val items = mutableListOf<QueuedSendItem>()
                var skipped = 0
                for (uri in uris) {
                    try {
                        items.addAll(engine.storage.collectQueuedItemFromUri(uri))
                    } catch (_: Exception) {
                        skipped++
                    }
                }
                if (items.isNotEmpty()) {
                    engine.addQueuedItems(items)
                }
                if (skipped > 0) {
                    engine.notifyToast("warn", "Could not read $skipped selected item(s)")
                }
            } catch (e: Exception) {
                engine.notifyToast("error", e.message ?: "Could not add selected files")
            }
        }
    }

    private fun ingestTreeUriToQueue(treeUri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val collected = engine.storage.collectFromTreeUri(treeUri)
                if (collected.isNotEmpty()) {
                    engine.addQueuedItems(collected)
                } else {
                    engine.notifyToast("info", "Selected folder is empty or unreadable")
                }
            } catch (e: Exception) {
                engine.notifyToast("error", e.message ?: "Could not read selected folder")
            }
        }
    }

    private class CoreNetworkBundle(
        val config: AppConfig,
        val primaryIp: String,
        val sharePort: Int,
        val peers: List<PeerDevice>,
        val lanDevices: List<LanDevice>,
        val scanning: Boolean,
        val pairedSessions: List<PairedSession>,
        val activeSessionId: String,
        val webClients: List<WebClientInfo>,
    )

    private class WorkflowBundle(
        val pendingHandshakes: List<PendingHandshake>,
        val outboundHandshake: OutboundHandshakeState?,
        val pendingOffers: List<PendingTransferOffer>,
        val pendingWebApprovals: List<PendingWebApproval>,
        val activeTransfers: List<TransferJob>,
        val resumableTransfers: List<TransferJob>,
        val history: List<TransferHistoryItem>,
        val clipboardItems: List<ClipboardEntry>,
        val queuedItems: List<QueuedSendItem>,
    )
}
