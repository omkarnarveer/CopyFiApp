package com.example.copyfi.model

data class TrustedDevice(
    val device_id: String = "",
    val device_name: String = "",
)

data class ShareConfigItem(
    val id: String = "",
    val name: String = "",
    val path: String = "", // Absolute directory/file path OR content:// tree URI
    val kind: String = "folder", // "folder" | "drive" | "file"
    val access: String = "read", // "read" | "read_write" | "full"
    val allow_upload: Boolean = false,
    val enabled: Boolean = true,
    val created_at: Double = 0.0,
)

data class AppConfig(
    val device_id: String = "",
    val device_name: String = "CopyFi-Android",
    val avatar_color: String = "#0A84FF",
    val receive_dir: String = "",
    val receive_tree_uri: String = "",
    val share_port: Int = 38526,
    val discovery_port: Int = 38525,
    val auto_accept: Boolean = false,
    val require_dest_confirm: Boolean = true,
    val run_in_background: Boolean = true,
    val desktop_notifications: Boolean = true,
    val trusted_devices: List<TrustedDevice> = emptyList(),
    val require_pin: Boolean = false,
    val require_handshake: Boolean = true,
    val require_web_approval: Boolean = false,
    val encrypt_transfers: Boolean = true,
    val mdns_enabled: Boolean = true,
    val qr_dynamic_enabled: Boolean = false,
    val qr_embed_pin: Boolean = false,
    val qr_rotate_seconds: Int = 30,
    val pin_code: String = "123456",
    val conflict_policy: String = "merge", // merge | resume | rename | overwrite | skip
    val verify_checksum: Boolean = true,
    val parallel_transfers: Int = 4,
    val theme: String = "system", // system | light | dark
    val bluetooth_enabled: Boolean = true,
    val shares: List<ShareConfigItem> = emptyList(),
)

data class PublicPeerInfo(
    val app: String = "CopyFi",
    val version: String = "1.0.0",
    val device_id: String = "",
    val device_name: String = "",
    val avatar_color: String = "#0A84FF",
    val host: String = "",
    val share_port: Int = 38526,
    val os: String = "Android",
    val shared_count: Int = 0,
    val shares_rev: Int = 1,
    val require_pin: Boolean = false,
    val require_handshake: Boolean = true,
    val enc_supported: Boolean = true,
    val bt_addr: String = "",
    val bt_channel: Int = 0,
)

data class PeerDevice(
    val device_id: String = "",
    val device_name: String = "",
    val avatar_color: String = "#0A84FF",
    val host: String = "",
    val share_port: Int = 38526,
    val os: String = "Unknown",
    val version: String = "1.0",
    val shared_count: Int = 0,
    val shares_rev: Int = 0,
    val require_pin: Boolean = false,
    val bt_addr: String = "",
    val bt_channel: Int = 0,
    val transport: String = "lan",
    val last_seen: Double = 0.0,
    val manual: Boolean = false,
)

data class LanDevice(
    val ip: String,
    val name: String,
    val device_hint: String,
    val is_copyfi: Boolean = false,
    val is_webdrop: Boolean = false,
    val active_transfer: Boolean = false,
    val paired: Boolean = false,
    val device_id: String = "",
    val share_port: Int = 38526,
    val os: String = "",
    val session_id: String = "",
    val sas_code: String = "",
    val client_id: String = "",
    val last_seen: Double = 0.0,
    val kind: String = "lan", // copyfi | webdrop | lan
)

data class PairedSession(
    val session_id: String = "",
    val peer_id: String = "",
    val peer_name: String = "",
    val peer_host: String = "",
    val peer_port: Int = 38526,
    val sas_code: String = "",
    val roles: List<String> = emptyList(),
    val encrypted: Boolean = true,
    val enc_key_b64: String = "",
    val mac_key_b64: String = "",
    val created_at: Double = 0.0,
    val updated_at: Double = 0.0,
)

data class PendingHandshake(
    val session_id: String,
    val initiator_id: String,
    val initiator_name: String,
    val initiator_host: String,
    val initiator_port: Int,
    val initiator_color: String,
    val sas_code: String,
    val requested_roles: List<String>,
    val encrypted: Boolean,
    val enc_key_b64: String,
    val mac_key_b64: String,
    var status: String = "pending", // pending | accepted | declined
    var granted_roles: List<String> = emptyList(),
    val created_at: Double = 0.0,
)

data class OutboundHandshakeState(
    val localId: String,
    val peerName: String,
    val peerHost: String,
    val peerPort: Int,
    val sasCode: String,
    val encrypted: Boolean,
    val requestedRoles: List<String>,
)

data class OfferFileMeta(
    val rel_path: String = "",
    val name: String = "",
    val size: Long = 0L,
)

data class OfferGroupTreeNode(
    val name: String,
    val isDir: Boolean,
    val size: Long = 0L,
    val count: Int = 0,
    val totalBytes: Long = 0L,
    val children: List<OfferGroupTreeNode> = emptyList(),
)

data class OfferGroup(
    val root: String,
    val isDir: Boolean,
    val fileCount: Int,
    val totalBytes: Long,
    val children: List<OfferGroupTreeNode> = emptyList(),
)

data class PendingTransferOffer(
    val transferId: String,
    val senderId: String,
    val senderName: String,
    val senderHost: String,
    val avatarColor: String,
    val message: String,
    val transport: String,
    val sessionId: String,
    val encrypted: Boolean,
    val fileCount: Int,
    val totalBytes: Long,
    val groups: List<OfferGroup>,
)

data class JobFileEntry(
    val rel_path: String = "",
    val name: String = "",
    val abs_path: String = "",
    val content_uri: String = "",
    val size: Long = 0L,
    var bytes_done: Long = 0L,
    var status: String = "pending", // pending | partial | completed | skipped
)

data class TransferJob(
    val transfer_id: String = "",
    var remote_tid: String = "",
    val direction: String = "outgoing", // outgoing | incoming
    val kind: String = "push", // push | receive | pull | web_push | bt_push | bt_receive
    val transport: String = "lan", // lan | web | bluetooth
    val peer_id: String = "",
    val peer_name: String = "",
    val peer_host: String = "",
    val peer_port: Int = 38526,
    val session_id: String = "",
    var encrypted: Boolean = false,
    var dest_dir: String = "",
    var dest_tree_uri: String = "",
    val conflict_policy: String = "merge",
    val share_id: String = "",
    val subpath: String = "",
    val share_name: String = "",
    val message: String = "",
    var file_count: Int = 0,
    var files_done: Int = 0,
    var total_bytes: Long = 0L,
    var bytes_done: Long = 0L,
    var speed: Double = 0.0,
    var eta: Double = 0.0,
    var status: String = "waiting", // waiting | scanning | connecting | active | paused | interrupted | completed | cancelled | failed
    var current_file: String = "",
    var error: String = "",
    val files: MutableList<JobFileEntry> = mutableListOf(),
    val saved_paths: MutableList<String> = mutableListOf(),
    val created_at: Double = 0.0,
    var updated_at: Double = 0.0,
) {
    val isResumable: Boolean
        get() = status in setOf("paused", "interrupted", "failed") && kind != "receive"
}

data class TransferHistoryItem(
    val transfer_id: String = "",
    val direction: String = "outgoing",
    val kind: String = "push",
    val transport: String = "lan",
    val peer_name: String = "",
    val peer_host: String = "",
    val dest_dir: String = "",
    val file_count: Int = 0,
    val files_done: Int = 0,
    val bytes_done: Long = 0L,
    val total_bytes: Long = 0L,
    val elapsed: Double = 0.0,
    val speed: Double = 0.0,
    val status: String = "completed",
    val error: String = "",
    val encrypted: Boolean = false,
    val finished_at: Double = 0.0,
)

data class QueuedSendItem(
    val id: String,
    val displayName: String,
    val relPath: String,
    val size: Long,
    val uriString: String = "",
    val filePath: String = "",
    val isDir: Boolean = false,
    val included: Boolean = true,
)

data class RemoteShareSummary(
    val id: String = "",
    val name: String = "",
    val slug: String = "",
    val kind: String = "folder",
    val access: String = "read",
    val allow_upload: Boolean = false,
    val allow_delete: Boolean = false,
    val size: Long = 0L,
    val total: Long = 0L,
    val used: Long = 0L,
    val free: Long = 0L,
    val used_pct: Double = 0.0,
    val has_usage: Boolean = false,
    val file_system: String = "",
    val drive_type: String = "",
)

data class RemoteDirEntry(
    val name: String = "",
    val path: String = "",
    val is_dir: Boolean = false,
    val size: Long = 0L,
    val mtime: Double = 0.0,
)

data class RemoteBrowserState(
    val host: String = "",
    val port: Int = 38526,
    val peerName: String = "",
    val shares: List<RemoteShareSummary> = emptyList(),
    val currentShareId: String = "",
    val currentShareName: String = "",
    val currentPath: String = "",
    val access: String = "read",
    val allowUpload: Boolean = false,
    val allowDelete: Boolean = false,
    val entries: List<RemoteDirEntry> = emptyList(),
    val loading: Boolean = false,
    val error: String = "",
)

data class ClipboardEntry(
    val id: String = "",
    val text: String = "",
    val sender_name: String = "",
    val sender_host: String = "",
    val transport: String = "lan",
    val timestamp: Double = 0.0,
)

data class WebClientInfo(
    val ip: String = "",
    val client_id: String = "",
    val name: String = "",
    val device_hint: String = "Web Browser",
    val active_transfer: Boolean = false,
    val first_seen: Double = 0.0,
    val last_seen: Double = 0.0,
)

data class KnownWebClient(
    val client_id: String = "",
    val name: String = "",
    val custom_name: String = "",
    val device_hint: String = "Web Browser",
    var approved: Boolean = false,
    var last_ip: String = "",
    var last_seen: Double = 0.0,
)

data class PendingWebApproval(
    val client_id: String = "",
    val ip: String = "",
    val name: String = "",
    val device_hint: String = "Web Browser",
    var status: String = "pending",
    val requested_at: Double = 0.0,
)

data class WebInboxFile(
    val rel_path: String = "",
    val name: String = "",
    val abs_path: String = "",
    val content_uri: String = "",
    val size: Long = 0L,
)

data class WebInboxItem(
    val id: String = "",
    val transfer_id: String = "",
    val kind: String = "files", // "files" | "text"
    val sender_name: String = "",
    val target_ip: String = "*",
    val target_client_id: String = "",
    val target_name: String = "All Connected Browsers",
    val message: String = "",
    val text: String = "",
    val created_at: Double = 0.0,
    val expires_at: Double = 0.0,
    var status: String = "pending",
    val files: List<WebInboxFile> = emptyList(),
    val file_count: Int = 0,
    val total_bytes: Long = 0L,
    var bytes_done: Long = 0L,
    val downloaded_files: MutableSet<String> = mutableSetOf(),
    val dismissed_by: MutableSet<String> = mutableSetOf(),
)

data class StorageVolumeInfo(
    val id: String,
    val name: String,
    val path: String,
    val fileSystem: String,
    val isRemovable: Boolean,
    val totalBytes: Long,
    val freeBytes: Long,
    val usedBytes: Long,
) {
    val usedPct: Float
        get() = if (totalBytes > 0L) ((usedBytes.toDouble() / totalBytes.toDouble()) * 100.0).toFloat().coerceIn(0f, 100f) else 0f
}

data class BluetoothPeerDevice(
    val address: String,
    val name: String,
    val paired: Boolean,
    val kind: String,
)

data class LogEntry(
    val ts: Double,
    val level: String, // info | ok | success | warn | error
    val message: String,
)

data class QrState(
    val url: String = "",
    val matrix: List<List<Boolean>> = emptyList(),
    val dynamic: Boolean = false,
    val token: String = "",
    val expiresIn: Int = 0,
    val ttl: Int = 30,
    val embedPin: Boolean = false,
)

data class ConnectedWebDropClientState(
    val baseUrl: String,
    val host: String,
    val port: Int,
    val serverName: String,
    val pin: String = "",
    val clientId: String = "",
    val pinRequired: Boolean = false,
    val approvalRequired: Boolean = false,
    val approved: Boolean = true,
    val inboxItems: List<WebDropRemoteInboxItem> = emptyList(),
)

data class WebDropRemoteInboxItem(
    val id: String = "",
    val kind: String = "files",
    val sender_name: String = "",
    val text: String = "",
    val message: String = "",
    val created_at: Double = 0.0,
    val status: String = "pending",
    val file_count: Int = 0,
    val total_bytes: Long = 0L,
    val files: List<WebDropRemoteFile> = emptyList(),
)

data class WebDropRemoteFile(
    val rel_path: String = "",
    val name: String = "",
    val size: Long = 0L,
    val downloaded: Boolean = false,
)
