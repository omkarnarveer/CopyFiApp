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
import com.example.copyfi.ui.state.CopyFiTab
import com.example.copyfi.ui.state.CopyFiUiState
import com.example.copyfi.ui.state.DeviceDirectoryMapper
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
        val tab: CopyFiTab = CopyFiTab.SEND,
        val showSettings: Boolean = false,
        val showRemoteBrowser: Boolean = false,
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
            currentTab = nav.tab,
            showSettings = nav.showSettings,
            showRemoteBrowser = nav.showRemoteBrowser,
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
        navState.value = navState.value.copy(
            tab = CopyFiTab.SEND,
            showSettings = false,
            showRemoteBrowser = false,
        )
    }

    fun handleSharedText(text: String) {
        if (text.isBlank()) return
        engine.sendClipboardToActivePeer(text)
    }

    fun dispatch(action: CopyFiAction) {
        when (action) {
            is CopyFiAction.SelectTab -> navState.value = navState.value.copy(
                tab = action.tab,
                showSettings = false,
                showRemoteBrowser = false,
            )
            is CopyFiAction.OpenSettings -> navState.value = navState.value.copy(
                showSettings = true,
                showRemoteBrowser = false,
            )
            is CopyFiAction.CloseSettings -> navState.value = navState.value.copy(showSettings = false)
            is CopyFiAction.CloseRemoteBrowser -> navState.value = navState.value.copy(showRemoteBrowser = false)
            is CopyFiAction.OpenModal -> navState.value = navState.value.copy(modal = action.modal)
            is CopyFiAction.CloseModal -> navState.value = navState.value.copy(modal = CopyFiModalState.None)

            is CopyFiAction.QueueUris -> ingestUrisToQueue(action.uris)
            is CopyFiAction.QueueFolderTree -> ingestTreeUriToQueue(action.treeUri)
            is CopyFiAction.ToggleQueueItem -> engine.toggleQueueItem(action.id)
            is CopyFiAction.RemoveQueueItem -> engine.removeQueueItem(action.id)
            is CopyFiAction.ClearQueue -> engine.clearQueue()
            is CopyFiAction.SendQueue -> {
                if (engine.sendQueuedToActivePeer(action.message)) {
                    navState.value = navState.value.copy(tab = CopyFiTab.HISTORY)
                }
            }
            is CopyFiAction.SendQueueToPaired -> {
                val items = engine.queuedItems.value.filter { it.included }
                if (items.isEmpty()) {
                    engine.notifyToast("info", "Add files or folders first")
                } else {
                    engine.setActiveSession(action.session.session_id)
                    engine.sendItemsToHost(
                        host = action.session.peer_host,
                        port = action.session.peer_port,
                        peerName = action.session.peer_name,
                        items = items,
                        peerId = action.session.peer_id,
                        message = action.message,
                    )
                    navState.value = navState.value.copy(tab = CopyFiTab.HISTORY)
                }
            }
            is CopyFiAction.SendClipboard -> engine.sendClipboardToActivePeer(action.text)
            is CopyFiAction.RotateQr -> engine.refreshQrState(forceRotate = true)
            is CopyFiAction.Toast -> engine.notifyToast("info", action.message)

            is CopyFiAction.ScanLan -> engine.scanLan()
            is CopyFiAction.ConnectByQrOrHost -> {
                engine.connectByQrOrHost(action.rawInput, autoPair = true)
                navState.value = navState.value.copy(modal = CopyFiModalState.None, tab = CopyFiTab.SEND)
            }
            is CopyFiAction.PairLanDevice -> engine.initiateHandshake(action.device.ip, action.device.share_port)
            is CopyFiAction.SelectSession -> engine.setActiveSession(action.sessionId)
            is CopyFiAction.UnpairSession -> engine.unpairSession(action.sessionId)
            is CopyFiAction.BrowsePeerShares -> {
                engine.loadRemoteShares(action.host, action.port, action.name)
                navState.value = navState.value.copy(showRemoteBrowser = true, showSettings = false)
            }
            is CopyFiAction.SendQueueToWebClient -> dispatchSendToWeb(action.device)
            is CopyFiAction.DisconnectWebClient -> engine.disconnectWebClient(action.ip)

            is CopyFiAction.LoadRemoteShares -> {
                engine.loadRemoteShares(action.host, action.port, action.peerName)
                navState.value = navState.value.copy(showRemoteBrowser = true)
            }
            is CopyFiAction.OpenRemoteFolder -> engine.openRemoteFolder(action.shareId, action.shareName, action.subpath)
            is CopyFiAction.CloseRemoteFolder -> engine.closeRemoteShareFolder()
            is CopyFiAction.PullRemotePath -> {
                val rb = engine.remoteBrowser.value
                if (rb.host.isNotBlank()) {
                    engine.copyFromRemoteShare(rb.host, rb.port, rb.peerName, action.shareId, action.subpath, action.shareName)
                    navState.value = navState.value.copy(showRemoteBrowser = false, tab = CopyFiTab.HISTORY)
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
                    navState.value = navState.value.copy(tab = CopyFiTab.HISTORY)
                } catch (e: Exception) {
                    engine.notifyToast("error", e.message ?: "Unable to resume")
                }
            }
            is CopyFiAction.ResumeAllTransfers -> {
                val count = engine.resumeAllTransfers()
                if (count > 0) navState.value = navState.value.copy(tab = CopyFiTab.HISTORY)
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
                navState.value = navState.value.copy(
                    offerPickedDestOverride = null,
                    tab = if (action.accepted) CopyFiTab.HISTORY else navState.value.tab,
                    showSettings = false,
                    showRemoteBrowser = false,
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

    private fun dispatchSendToWeb(device: LanDevice) {
        val items = engine.queuedItems.value.filter { it.included }
        if (items.isEmpty()) {
            engine.notifyToast("info", "Add files or folders first")
            navState.value = navState.value.copy(tab = CopyFiTab.SEND)
        } else {
            engine.sendItemsToWebClient(items, device.ip, device.client_id, device.name)
            navState.value = navState.value.copy(tab = CopyFiTab.HISTORY)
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
