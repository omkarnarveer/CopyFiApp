package com.example.copyfi.server

import com.example.copyfi.model.PairedSession
import com.example.copyfi.model.PublicPeerInfo
import com.example.copyfi.model.RemoteDirEntry
import com.example.copyfi.model.RemoteShareSummary
import com.example.copyfi.model.ShareConfigItem
import com.example.copyfi.model.WebInboxItem
import java.io.File
import java.io.InputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

data class IncomingTransferSessionRuntime(
    val transferId: String,
    val transport: String,
    val peerHost: String,
    val destDir: String,
    val destTreeUri: String,
    val conflictPolicy: String,
    val cancelFlag: AtomicBoolean = AtomicBoolean(false),
    val pauseFlag: AtomicBoolean = AtomicBoolean(false),
    var bytesDone: Long = 0L,
    val totalBytes: Long = 0L,
    val fileCount: Int = 0,
    var filesDone: Int = 0,
    val startMs: Long = System.currentTimeMillis(),
    val startBytes: Long = 0L,
    var lastEmitMs: Long = 0L,
    var lastSampleMs: Long = System.currentTimeMillis(),
    var lastSampleBytes: Long = 0L,
    var emaSpeed: Double = 0.0,
    val fileRanges: ConcurrentHashMap<String, MutableList<LongRange>> = ConcurrentHashMap(),
    val lock: Any = Any(),
)

data class ResolvedShareFile(
    val name: String,
    val size: Long,
    val lastModifiedMs: Long,
    val isDir: Boolean,
    val file: File? = null,
    val openStream: (() -> InputStream)? = null,
)

data class ShareWalkResult(
    val isDir: Boolean,
    val truncated: Boolean,
    val files: List<ShareWalkItem>,
    val totalBytes: Long,
)

data class ShareWalkItem(
    val name: String,
    val rel_path: String,
    val share_path: String,
    val size: Long,
)

data class ShareListResult(
    val shareId: String,
    val shareName: String,
    val path: String,
    val access: String,
    val allowUpload: Boolean,
    val allowDelete: Boolean,
    val isSingleFile: Boolean,
    val entries: List<RemoteDirEntry>,
    val truncated: Boolean,
)

data class IncomingOfferRequest(
    val senderId: String,
    val senderName: String,
    val senderHost: String,
    val avatarColor: String,
    val message: String,
    val transport: String,
    val sessionId: String,
    val encrypted: Boolean,
    val files: List<Map<String, Any?>>,
    val totalBytes: Long,
    val resumeTransferId: String,
)

data class IncomingOfferDecision(
    val accepted: Boolean,
    val transferId: String = "",
    val resumed: Boolean = false,
    val reason: String = "",
)

data class IncomingFileOffsetStatus(
    val ok: Boolean,
    val completed: Boolean = false,
    val deduplicated: Boolean = false,
    val paused: Boolean = false,
    val cancelled: Boolean = false,
    val offset: Long = 0L,
    val error: String = "",
)

interface WebEventListener {
    fun onEvent(event: String, jsonPayload: String, targetIp: String, targetClientId: String)
}

interface ServerBridge {
    fun getPublicInfo(): PublicPeerInfo
    fun getSecurityPinConfig(): Triple<Boolean, String, Boolean> // (requirePin, pinCode, requireHandshake)
    fun isRequireWebApproval(): Boolean
    fun getSession(sessionId: String): PairedSession?

    fun validateQrToken(token: String): Boolean
    fun getWebDropAsset(filename: String): ByteArray?
    fun getWebDropUiVersion(): String

    fun recordWebClient(ip: String, name: String, userAgent: String, activeTransfer: Boolean?, reconnect: Boolean, clientId: String)
    fun isWebClientDisconnected(ip: String): Boolean
    fun isWebClientApproved(clientId: String, ip: String): Boolean
    fun requestWebApproval(clientId: String, ip: String, name: String, userAgent: String): Map<String, Any>

    fun registerWebSseListener(listener: WebEventListener)
    fun unregisterWebSseListener(listener: WebEventListener)

    fun handleHandshakeInit(body: Map<String, Any?>, senderIp: String): Map<String, Any?>
    fun getHandshakeStatus(sessionId: String): Map<String, Any?>

    fun receiveClipboard(text: String, senderName: String, senderHost: String, transport: String)

    fun handleIncomingOffer(offer: IncomingOfferRequest, pairedSession: PairedSession?): IncomingOfferDecision
    fun getOrRestoreIncomingSession(transferId: String): IncomingTransferSessionRuntime?
    fun resolveIncomingDestDir(transferId: String, relpath: String): File?
    fun getIncomingFileOffset(transferId: String, relpath: String, expectedSize: Long, expectedSha: String, markDone: Boolean): IncomingFileOffsetStatus
    fun recordIncomingProgress(transferId: String, relpath: String, nbytes: Long, fileBytes: Long?, forceFlush: Boolean)
    fun recordIncomingRange(transferId: String, relpath: String, start: Long, end: Long, expectedTotal: Long): Triple<Long, Long, Boolean>
    fun recordIncomingFileDone(transferId: String, relpath: String, savedPath: String?, finalSize: Long)
    fun completeIncomingTransfer(transferId: String): Map<String, Any?>
    fun pauseTransfer(transferId: String, remoteInitiated: Boolean): Boolean
    fun resumeIncomingTransfer(transferId: String): Map<String, Any?>
    fun cancelTransfer(transferId: String, deleteParts: Boolean): Boolean

    fun listWebInboxForClient(clientIp: String, clientId: String): List<Map<String, Any?>>
    fun getWebInboxItem(itemId: String, clientIp: String, clientId: String): WebInboxItem?
    fun resolveWebInboxFile(item: WebInboxItem, relPath: String): ResolvedShareFile?
    fun buildWebInboxZipSources(item: WebInboxItem, subPrefix: String): Pair<String, List<ZipStoredStream.ZipSourceEntry>>
    fun recordWebInboxProgress(itemId: String, bytesDelta: Long, currentFile: String, fileCompletedRel: String, zipCompleted: Boolean, clientIp: String)
    fun decideWebInboxItem(itemId: String, action: String, clientIp: String, clientId: String): Map<String, Any?>

    fun getPublicShares(): List<RemoteShareSummary>
    fun getShareByIdOrSlug(key: String): ShareConfigItem?
    fun listShareDirectory(share: ShareConfigItem, subpath: String): ShareListResult?
    fun walkShare(share: ShareConfigItem, subpath: String): ShareWalkResult?
    fun resolveShareFile(share: ShareConfigItem, subpath: String): ResolvedShareFile?
    fun buildShareZipSources(share: ShareConfigItem, subpath: String): Pair<String, List<ZipStoredStream.ZipSourceEntry>>
    fun handleShareUploadStream(share: ShareConfigItem, folderSubpath: String, relOrName: String, contentLen: Long, input: InputStream): Map<String, Any?>
    fun handleShareMkdir(share: ShareConfigItem, parentPath: String, name: String): Map<String, Any?>
    fun handleShareRename(share: ShareConfigItem, itemPath: String, newName: String): Map<String, Any?>
    fun handleShareDelete(share: ShareConfigItem, itemPath: String): Map<String, Any?>
    fun handleSharePutDav(share: ShareConfigItem, subpath: String, contentLen: Long, input: InputStream): Int
    fun handleShareMkcolDav(share: ShareConfigItem, subpath: String): Int
    fun handleShareDeleteDav(share: ShareConfigItem, subpath: String): Int
    fun handleShareMoveCopyDav(share: ShareConfigItem, srcSubpath: String, dstShare: ShareConfigItem, dstSubpath: String, isMove: Boolean): Int
    fun listDavRootItems(): List<Triple<String, String, ResolvedShareFile>>
}
