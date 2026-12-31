package com.example.copyfi.ui.state

import android.net.Uri
import androidx.compose.runtime.Immutable
import com.example.copyfi.model.AppConfig
import com.example.copyfi.model.ClipboardEntry
import com.example.copyfi.model.LanDevice
import com.example.copyfi.model.OutboundHandshakeState
import com.example.copyfi.model.PairedSession
import com.example.copyfi.model.PeerDevice
import com.example.copyfi.model.PendingHandshake
import com.example.copyfi.model.PendingTransferOffer
import com.example.copyfi.model.PendingWebApproval
import com.example.copyfi.model.QrState
import com.example.copyfi.model.QueuedSendItem
import com.example.copyfi.model.RemoteBrowserState
import com.example.copyfi.model.StorageVolumeInfo
import com.example.copyfi.model.TransferHistoryItem
import com.example.copyfi.model.TransferJob
import com.example.copyfi.model.WebClientInfo
import com.example.copyfi.ui.components.TagTone

enum class CopyFiTab(val label: String) {
    SEND("Send"),
    RECEIVE("Receive"),
    HISTORY("History"),
}

sealed interface ConnectionBannerState {
    data class Paired(val session: PairedSession) : ConnectionBannerState
    data class WebDrop(val client: WebClientInfo) : ConnectionBannerState
    data class Unpaired(val discoveredCount: Int) : ConnectionBannerState
}

/**
 * Unified device representation merging paired sessions, live LAN peers,
 * and active Web Drop browsers without duplicate rows.
 */
sealed interface DeviceItem {
    val stableKey: String
    val name: String
    val subtitle: String
    val badgeText: String
    val badgeTone: TagTone
    val isActive: Boolean

    data class PairedLanPeer(
        val session: PairedSession,
        val onlineLanDevice: LanDevice?,
        override val isActive: Boolean,
    ) : DeviceItem {
        override val stableKey: String = "paired_${session.session_id}"
        override val name: String = onlineLanDevice?.name?.takeIf { it.isNotBlank() } ?: session.peer_name
        val host: String = onlineLanDevice?.ip?.takeIf { it.isNotBlank() } ?: session.peer_host
        val port: Int = onlineLanDevice?.share_port ?: session.peer_port
        val isOnline: Boolean = onlineLanDevice != null
        val isAndroid: Boolean = onlineLanDevice?.os.equals("Android", ignoreCase = true)
        override val subtitle: String = buildString {
            append(host)
            if (session.encrypted) append(" · Encrypted")
            if (session.sas_code.isNotBlank()) append(" · ${session.sas_code}")
        }
        override val badgeText: String = when {
            isActive && isOnline -> "Ready"
            isActive -> "Offline"
            isOnline -> "Online"
            else -> "Saved"
        }
        override val badgeTone: TagTone = when {
            isActive && isOnline -> TagTone.Ok
            isOnline -> TagTone.Blue
            isActive -> TagTone.Warn
            else -> TagTone.Neutral
        }
    }

    data class DiscoveredLanPeer(
        val device: LanDevice,
    ) : DeviceItem {
        override val stableKey: String = "lan_${device.ip}_${device.device_id}"
        override val name: String = device.name
        override val subtitle: String = "${device.ip} · ${device.os.ifBlank { "Device" }}"
        override val badgeText: String = "Nearby"
        override val badgeTone: TagTone = TagTone.Blue
        override val isActive: Boolean = false
    }

    data class WebBrowserPeer(
        val device: LanDevice,
    ) : DeviceItem {
        override val stableKey: String = "web_${device.ip}_${device.client_id}"
        override val name: String = device.name
        override val subtitle: String = "${device.ip} · Web browser"
        override val badgeText: String = if (device.active_transfer) "Sending" else "Browser"
        override val badgeTone: TagTone = TagTone.Ok
        override val isActive: Boolean = true
    }
}

sealed interface CopyFiModalState {
    data object None : CopyFiModalState
    data object QrScanner : CopyFiModalState
    data object ConnectIp : CopyFiModalState
    data object SendText : CopyFiModalState
    data class RemotePreview(
        val name: String,
        val path: String,
        val previewUrl: String,
    ) : CopyFiModalState
}

enum class TreePickerPurpose {
    QUEUE_FOLDER,
    DEFAULT_RECEIVE_DIR,
    INCOMING_OFFER_DEST,
}

@Immutable
data class CopyFiUiState(
    val currentTab: CopyFiTab = CopyFiTab.SEND,
    val showSettings: Boolean = false,
    val showRemoteBrowser: Boolean = false,
    val modal: CopyFiModalState = CopyFiModalState.None,
    val config: AppConfig = AppConfig(),
    val primaryIp: String = "127.0.0.1",
    val sharePort: Int = 38526,
    val webUrl: String = "",
    val effectiveReceiveDir: String = "",
    val connectionBanner: ConnectionBannerState = ConnectionBannerState.Unpaired(0),
    val activeSession: PairedSession? = null,
    val pairedSessions: List<PairedSession> = emptyList(),
    val discoveredPeers: List<PeerDevice> = emptyList(),
    val unifiedDevices: List<DeviceItem> = emptyList(),
    val webClients: List<WebClientInfo> = emptyList(),
    val scanning: Boolean = false,
    val pendingHandshakes: List<PendingHandshake> = emptyList(),
    val outboundHandshake: OutboundHandshakeState? = null,
    val pendingOffers: List<PendingTransferOffer> = emptyList(),
    val pendingWebApprovals: List<PendingWebApproval> = emptyList(),
    val activeTransfers: List<TransferJob> = emptyList(),
    val resumableTransfers: List<TransferJob> = emptyList(),
    val history: List<TransferHistoryItem> = emptyList(),
    val clipboardItems: List<ClipboardEntry> = emptyList(),
    val queuedItems: List<QueuedSendItem> = emptyList(),
    val storageVolumes: List<StorageVolumeInfo> = emptyList(),
    val remoteBrowser: RemoteBrowserState = RemoteBrowserState(),
    val qrState: QrState = QrState(),
    val offerPickedDestOverride: String? = null,
) {
    val activeOrResumableTaskCount: Int
        get() = activeTransfers.size + resumableTransfers.size

    val stagedCount: Int
        get() = queuedItems.count { it.included }
}

/**
 * Pure mapper unifying PairedSessions with live discovered LAN and Web Drop devices
 * without duplicate entries.
 */
object DeviceDirectoryMapper {
    fun buildUnifiedList(
        pairedSessions: List<PairedSession>,
        activeSessionId: String,
        lanDevices: List<LanDevice>,
    ): List<DeviceItem> {
        val result = mutableListOf<DeviceItem>()
        val matchedLanKeys = HashSet<String>()

        fun lanKey(d: LanDevice): String = "${d.ip}_${d.device_id}"

        // 1. Paired sessions merged with live LAN presence
        for (sess in pairedSessions) {
            val onlineLan = lanDevices.firstOrNull { d ->
                d.is_copyfi && (
                    d.session_id == sess.session_id ||
                        (sess.peer_id.isNotBlank() && d.device_id == sess.peer_id) ||
                        (d.ip == sess.peer_host && d.share_port == sess.peer_port)
                    )
            }
            if (onlineLan != null) matchedLanKeys.add(lanKey(onlineLan))
            result.add(
                DeviceItem.PairedLanPeer(
                    session = sess,
                    onlineLanDevice = onlineLan,
                    isActive = sess.session_id == activeSessionId,
                ),
            )
        }

        // 2. Unpaired live CopyFi devices on the network
        for (d in lanDevices) {
            if (d.is_webdrop) continue
            if (lanKey(d) in matchedLanKeys) continue
            if (d.paired && pairedSessions.any { it.session_id == d.session_id }) continue
            result.add(DeviceItem.DiscoveredLanPeer(d))
        }

        // 3. Connected Web Drop browsers
        for (d in lanDevices) {
            if (d.is_webdrop) {
                result.add(DeviceItem.WebBrowserPeer(d))
            }
        }

        return result
    }
}

sealed interface CopyFiAction {
    data class SelectTab(val tab: CopyFiTab) : CopyFiAction
    data object OpenSettings : CopyFiAction
    data object CloseSettings : CopyFiAction
    data object CloseRemoteBrowser : CopyFiAction
    data class OpenModal(val modal: CopyFiModalState) : CopyFiAction
    data object CloseModal : CopyFiAction

    data class QueueUris(val uris: List<Uri>) : CopyFiAction
    data class QueueFolderTree(val treeUri: Uri) : CopyFiAction
    data class ToggleQueueItem(val id: String) : CopyFiAction
    data class RemoveQueueItem(val id: String) : CopyFiAction
    data object ClearQueue : CopyFiAction
    data class SendQueue(val message: String = "") : CopyFiAction
    data class SendQueueToPaired(val session: PairedSession, val message: String = "") : CopyFiAction
    data class SendClipboard(val text: String) : CopyFiAction
    data object RotateQr : CopyFiAction
    data class Toast(val message: String) : CopyFiAction

    data object ScanLan : CopyFiAction
    data class ConnectByQrOrHost(val rawInput: String) : CopyFiAction
    data class PairLanDevice(val device: LanDevice) : CopyFiAction
    data class SelectSession(val sessionId: String) : CopyFiAction
    data class UnpairSession(val sessionId: String) : CopyFiAction
    data class BrowsePeerShares(val host: String, val port: Int, val name: String) : CopyFiAction
    data class SendQueueToWebClient(val device: LanDevice) : CopyFiAction
    data class DisconnectWebClient(val ip: String) : CopyFiAction

    data class LoadRemoteShares(val host: String, val port: Int, val peerName: String) : CopyFiAction
    data class OpenRemoteFolder(val shareId: String, val shareName: String, val subpath: String) : CopyFiAction
    data object CloseRemoteFolder : CopyFiAction
    data class PullRemotePath(val shareId: String, val shareName: String, val subpath: String) : CopyFiAction
    data class UploadRemoteUris(val uris: List<Uri>) : CopyFiAction
    data class CreateRemoteFolder(val name: String) : CopyFiAction
    data class DeleteRemoteItem(val path: String) : CopyFiAction
    data class PreviewRemoteFile(val name: String, val path: String) : CopyFiAction

    data class PauseTransfer(val transferId: String) : CopyFiAction
    data class ResumeTransfer(val transferId: String) : CopyFiAction
    data object ResumeAllTransfers : CopyFiAction
    data class CancelTransfer(val transferId: String) : CopyFiAction
    data object ClearHistory : CopyFiAction

    data class DecideWebApproval(val clientId: String, val approved: Boolean) : CopyFiAction
    data class DecideHandshake(val sessionId: String, val accepted: Boolean, val roles: List<String> = emptyList()) : CopyFiAction
    data object DismissOutboundHandshake : CopyFiAction
    data class SetOfferPickedDestTree(val treeUri: Uri) : CopyFiAction
    data class DecideOffer(val transferId: String, val accepted: Boolean, val destDir: String = "", val trustSender: Boolean = false) : CopyFiAction

    data class SetDefaultReceiveTree(val treeUri: Uri) : CopyFiAction
    data class UpdateConfig(val transform: (AppConfig) -> AppConfig) : CopyFiAction
}
