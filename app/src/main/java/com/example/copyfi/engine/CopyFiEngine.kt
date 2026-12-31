package com.example.copyfi.engine

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import androidx.core.app.NotificationCompat
import com.example.copyfi.CopyFiConstants
import com.example.copyfi.MainActivity
import com.example.copyfi.R
import com.example.copyfi.crypto.SecurityCrypto
import com.example.copyfi.model.AppConfig
import com.example.copyfi.model.ClipboardEntry
import com.example.copyfi.model.ConnectedWebDropClientState
import com.example.copyfi.model.JobFileEntry
import com.example.copyfi.model.KnownWebClient
import com.example.copyfi.model.LanDevice
import com.example.copyfi.model.LogEntry
import com.example.copyfi.model.OfferGroup
import com.example.copyfi.model.OfferGroupTreeNode
import com.example.copyfi.model.OutboundHandshakeState
import com.example.copyfi.model.PairedSession
import com.example.copyfi.model.PeerDevice
import com.example.copyfi.model.PendingHandshake
import com.example.copyfi.model.PendingTransferOffer
import com.example.copyfi.model.PendingWebApproval
import com.example.copyfi.model.PublicPeerInfo
import com.example.copyfi.model.QrState
import com.example.copyfi.model.QueuedSendItem
import com.example.copyfi.model.RemoteBrowserState
import com.example.copyfi.model.ShareConfigItem
import com.example.copyfi.model.StorageVolumeInfo
import com.example.copyfi.model.TransferHistoryItem
import com.example.copyfi.model.TransferJob
import com.example.copyfi.model.TrustedDevice
import com.example.copyfi.model.WebClientInfo
import com.example.copyfi.model.WebInboxFile
import com.example.copyfi.model.WebInboxItem
import com.example.copyfi.network.DiscoveryService
import com.example.copyfi.network.MdnsHelper
import com.example.copyfi.network.TransferProtocolClient
import com.example.copyfi.server.IncomingFileOffsetStatus
import com.example.copyfi.server.IncomingOfferDecision
import com.example.copyfi.server.IncomingOfferRequest
import com.example.copyfi.server.IncomingTransferSessionRuntime
import com.example.copyfi.server.LanShareServer
import com.example.copyfi.server.ResolvedShareFile
import com.example.copyfi.server.ServerBridge
import com.example.copyfi.server.ShareListResult
import com.example.copyfi.server.ShareWalkResult
import com.example.copyfi.server.WebEventListener
import com.example.copyfi.server.ZipStoredStream
import com.example.copyfi.service.CopyFiForegroundService
import com.example.copyfi.storage.StorageHelper
import com.example.copyfi.store.AtomicJson
import com.example.copyfi.store.ConfigStore
import com.example.copyfi.store.HistoryStore
import com.example.copyfi.store.JobStore
import com.example.copyfi.store.SessionStore
import com.example.copyfi.store.WebInboxStore
import com.example.copyfi.util.PathUtils
import com.example.copyfi.util.QrCodeEncoder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.math.BigInteger
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Central CopyFi Engine for Android:
 * Coordinates DH-2048 Pairing, AES-256-GCM Resumable Push/Pull Transfers,
 * Local Shares + WebDAV Server, and Web Drop + QR Hosting/Scanning.
 */
class CopyFiEngine(private val context: Context) : ServerBridge {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val workerPool = Executors.newCachedThreadPool { r -> Thread(r, "copyfi-worker").apply { isDaemon = true } }
    private val dataDir = File(context.filesDir, "CopyFi_data").apply { mkdirs() }

    val storage = StorageHelper(context)
    val protocol = TransferProtocolClient()

    val configStore = ConfigStore(
        file = File(dataDir, "config.json"),
        defaultReceiveDirProvider = { PathUtils.defaultReceiveDir(context).absolutePath },
        defaultDeviceNameProvider = { PathUtils.defaultDeviceName() },
    )
    val sessionStore = SessionStore(File(dataDir, "sessions.json"))
    val jobStore = JobStore(File(dataDir, "jobs.json"))
    val historyStore = HistoryStore(File(dataDir, "history.json"))
    val webInboxStore = WebInboxStore(File(dataDir, "web_inbox.json"))

    private val stateLock = Any()
    private val started = AtomicBoolean(false)
    private val sharesRev = AtomicInteger(1)
    private var lastReceiveDir: String = ""

    private val cancelFlags = ConcurrentHashMap<String, AtomicBoolean>()
    private val pauseFlags = ConcurrentHashMap<String, AtomicBoolean>()
    private val incomingSessions = ConcurrentHashMap<String, IncomingTransferSessionRuntime>()
    private val activeTransfersMap = ConcurrentHashMap<String, TransferJob>()

    private data class OfferHolder(
        val offer: PendingTransferOffer,
        val latch: CountDownLatch = CountDownLatch(1),
        @Volatile var accepted: Boolean = false,
        @Volatile var destDir: String = "",
        @Volatile var trustSender: Boolean = false,
    )

    private val pendingOfferHolders = ConcurrentHashMap<String, OfferHolder>()
    private val pendingHandshakeMap = ConcurrentHashMap<String, PendingHandshake>()

    private val webListeners = CopyOnWriteArrayList<WebEventListener>()
    private val webClientsMap = ConcurrentHashMap<String, WebClientInfo>()
    private val knownWebClientsMap = ConcurrentHashMap<String, KnownWebClient>()
    private val pendingWebApprovalsMap = ConcurrentHashMap<String, PendingWebApproval>()
    private val disconnectedWebIps = ConcurrentHashMap<String, Double>()
    private val webInboxTransferMap = ConcurrentHashMap<String, String>()

    private var qrToken: String = ""
    private var qrTokenExpiresSec: Double = 0.0
    private val qrValidTokens = ConcurrentHashMap<String, Double>()

    private var uiVersionCache: String = ""

    // Reactive UI StateFlows
    private val _config = MutableStateFlow(configStore.snapshot())
    val config: StateFlow<AppConfig> = _config.asStateFlow()

    private val _primaryIp = MutableStateFlow(PathUtils.getPrimaryIpv4())
    val primaryIp: StateFlow<String> = _primaryIp.asStateFlow()

    private val _actualSharePort = MutableStateFlow(configStore.snapshot().share_port)
    val actualSharePort: StateFlow<Int> = _actualSharePort.asStateFlow()

    private val _serverError = MutableStateFlow("")
    val serverError: StateFlow<String> = _serverError.asStateFlow()

    private val _peers = MutableStateFlow<List<PeerDevice>>(emptyList())
    val peers: StateFlow<List<PeerDevice>> = _peers.asStateFlow()

    private val _lanDevices = MutableStateFlow<List<LanDevice>>(emptyList())
    val lanDevices: StateFlow<List<LanDevice>> = _lanDevices.asStateFlow()

    private val _scanning = MutableStateFlow(false)
    val scanning: StateFlow<Boolean> = _scanning.asStateFlow()

    private val _lastScanSubnet = MutableStateFlow("")
    val lastScanSubnet: StateFlow<String> = _lastScanSubnet.asStateFlow()

    private val _pairedSessions = MutableStateFlow(sessionStore.listAll())
    val pairedSessions: StateFlow<List<PairedSession>> = _pairedSessions.asStateFlow()

    private val _activeSessionId = MutableStateFlow(sessionStore.listAll().firstOrNull()?.session_id.orEmpty())
    val activeSessionId: StateFlow<String> = _activeSessionId.asStateFlow()

    private val _pendingHandshakes = MutableStateFlow<List<PendingHandshake>>(emptyList())
    val pendingHandshakes: StateFlow<List<PendingHandshake>> = _pendingHandshakes.asStateFlow()

    private val _outboundHandshake = MutableStateFlow<OutboundHandshakeState?>(null)
    val outboundHandshake: StateFlow<OutboundHandshakeState?> = _outboundHandshake.asStateFlow()

    private val _pendingOffers = MutableStateFlow<List<PendingTransferOffer>>(emptyList())
    val pendingOffers: StateFlow<List<PendingTransferOffer>> = _pendingOffers.asStateFlow()

    private val _pendingWebApprovals = MutableStateFlow<List<PendingWebApproval>>(emptyList())
    val pendingWebApprovals: StateFlow<List<PendingWebApproval>> = _pendingWebApprovals.asStateFlow()

    private val _webClients = MutableStateFlow<List<WebClientInfo>>(emptyList())
    val webClients: StateFlow<List<WebClientInfo>> = _webClients.asStateFlow()

    private val _activeTransfers = MutableStateFlow<List<TransferJob>>(emptyList())
    val activeTransfers: StateFlow<List<TransferJob>> = _activeTransfers.asStateFlow()

    private val _resumableTransfers = MutableStateFlow(jobStore.listResumable())
    val resumableTransfers: StateFlow<List<TransferJob>> = _resumableTransfers.asStateFlow()

    private val _history = MutableStateFlow(historyStore.list())
    val history: StateFlow<List<TransferHistoryItem>> = _history.asStateFlow()

    private val _clipboard = MutableStateFlow<List<ClipboardEntry>>(emptyList())
    val clipboard: StateFlow<List<ClipboardEntry>> = _clipboard.asStateFlow()

    private val _logs = MutableStateFlow<List<LogEntry>>(emptyList())
    val logs: StateFlow<List<LogEntry>> = _logs.asStateFlow()

    private val _queuedItems = MutableStateFlow<List<QueuedSendItem>>(emptyList())
    val queuedItems: StateFlow<List<QueuedSendItem>> = _queuedItems.asStateFlow()

    private val _storageVolumes = MutableStateFlow(PathUtils.listStorageVolumes(context))
    val storageVolumes: StateFlow<List<StorageVolumeInfo>> = _storageVolumes.asStateFlow()

    private val _remoteBrowser = MutableStateFlow(RemoteBrowserState())
    val remoteBrowser: StateFlow<RemoteBrowserState> = _remoteBrowser.asStateFlow()

    private val _qrState = MutableStateFlow(QrState())
    val qrState: StateFlow<QrState> = _qrState.asStateFlow()

    private val _connectedWebDrop = MutableStateFlow<ConnectedWebDropClientState?>(null)
    val connectedWebDrop: StateFlow<ConnectedWebDropClientState?> = _connectedWebDrop.asStateFlow()

    private val _toasts = MutableSharedFlow<Pair<String, String>>(extraBufferCapacity = 32)
    val toasts: SharedFlow<Pair<String, String>> = _toasts.asSharedFlow()

    val lanServer = LanShareServer(this)
    val discovery = DiscoveryService(
        getSelfInfo = ::getPublicInfo,
        discoveryPort = configStore.snapshot().discovery_port,
        onPeersChanged = { list ->
            _peers.value = list
            rebuildLanDevices()
        },
        onPeerSharesChanged = { peer ->
            val rb = _remoteBrowser.value
            if (rb.host == peer.host && rb.port == peer.share_port) {
                loadRemoteShares(rb.host, rb.port, rb.peerName, silent = true)
            }
        },
        onScanStateChanged = { isScanning, subnet, _ ->
            _scanning.value = isScanning
            if (subnet.isNotBlank()) _lastScanSubnet.value = subnet
            rebuildLanDevices()
        },
    )
    val mdns = MdnsHelper(context) { host, port ->
        workerPool.execute {
            discovery.probeHost(host, port, timeoutMs = 1200, manual = false)
        }
    }

    init {
        scope.launch {
            while (true) {
                delay(5000L)
                if (!started.get()) continue
                val ip = PathUtils.getPrimaryIpv4()
                if (ip != _primaryIp.value) {
                    _primaryIp.value = ip
                    refreshQrState(forceRotate = false)
                    if (ip != "127.0.0.1") {
                        discovery.announceNow()
                        val cfg = configStore.snapshot()
                        if (cfg.mdns_enabled) {
                            mdns.start(cfg.device_name, _actualSharePort.value)
                        }
                    }
                }
                if (_config.value.qr_dynamic_enabled) {
                    val now = System.currentTimeMillis() / 1000.0
                    if (qrToken.isEmpty() || now >= qrTokenExpiresSec) {
                        refreshQrState(forceRotate = true)
                    } else {
                        val rem = (qrTokenExpiresSec - now).toInt().coerceAtLeast(1)
                        _qrState.value = _qrState.value.copy(expiresIn = rem)
                    }
                }
            }
        }
    }

    fun start() {
        if (!started.compareAndSet(false, true)) return
        val cfg = configStore.snapshot()
        _primaryIp.value = PathUtils.getPrimaryIpv4()
        val boundPort = lanServer.start(cfg.share_port)
        _actualSharePort.value = if (boundPort > 0) boundPort else cfg.share_port
        _serverError.value = lanServer.lastError
        discovery.discoveryPort = cfg.discovery_port
        discovery.start()
        if (cfg.mdns_enabled) {
            mdns.start(cfg.device_name, _actualSharePort.value)
        }
        refreshQrState(forceRotate = false)
        addLog("ok", "CopyFi started on ${_primaryIp.value}:${_actualSharePort.value}")
        val resumable = jobStore.listResumable()
        _resumableTransfers.value = resumable
        if (resumable.isNotEmpty()) {
            notifyToast("info", "${resumable.size} paused/interrupted transfer(s) ready to resume")
        }
    }

    fun stop() {
        if (!started.compareAndSet(true, false)) return
        for ((tid, pf) in pauseFlags) {
            pf.set(true)
            jobStore.update(tid, forceFlush = true) {
                it.status = "interrupted"
                it.error = "Stopped cleanly — tap Resume to continue"
            }
        }
        for (h in pendingOfferHolders.values) {
            h.accepted = false
            h.latch.countDown()
        }
        mdns.stop()
        discovery.stop()
        lanServer.stop()
    }

    // ------------------------------------------------------------------
    // Info & Status Helpers
    // ------------------------------------------------------------------

    override fun getPublicInfo(): PublicPeerInfo {
        val cfg = configStore.snapshot()
        val ip = _primaryIp.value.ifBlank { PathUtils.getPrimaryIpv4() }
        val enabledShares = cfg.shares.count { it.enabled }
        return PublicPeerInfo(
            app = CopyFiConstants.APP_NAME,
            version = CopyFiConstants.APP_VERSION,
            device_id = cfg.device_id,
            device_name = cfg.device_name,
            avatar_color = cfg.avatar_color,
            host = ip,
            share_port = _actualSharePort.value,
            os = "Android",
            shared_count = enabledShares,
            shares_rev = sharesRev.get(),
            require_pin = cfg.require_pin,
            require_handshake = cfg.require_handshake,
            enc_supported = true,
            bt_addr = "",
            bt_channel = 0,
        )
    }

    override fun getSecurityPinConfig(): Triple<Boolean, String, Boolean> {
        val cfg = configStore.snapshot()
        return Triple(cfg.require_pin, cfg.pin_code, cfg.require_handshake)
    }

    override fun isRequireWebApproval(): Boolean = configStore.snapshot().require_web_approval

    override fun getSession(sessionId: String): PairedSession? = sessionStore.get(sessionId)

    fun getActiveSession(): PairedSession? {
        val list = _pairedSessions.value
        val curId = _activeSessionId.value
        return list.firstOrNull { it.session_id == curId } ?: list.firstOrNull()
    }

    fun setActiveSession(sessionId: String) {
        if (sessionId.isNotEmpty() && sessionStore.get(sessionId) == null) return
        _activeSessionId.value = sessionId
        val sess = sessionStore.get(sessionId)
        if (sess != null && "browse" in sess.roles) {
            loadRemoteShares(sess.peer_host, sess.peer_port, sess.peer_name, silent = true)
        }
    }

    fun getEffectiveReceiveDir(): String {
        activeTransfersMap.values.lastOrNull { it.direction == "incoming" && it.dest_dir.isNotBlank() }?.let { return it.dest_dir }
        if (lastReceiveDir.isNotBlank()) return lastReceiveDir
        _history.value.firstOrNull { it.direction == "incoming" && it.dest_dir.isNotBlank() }?.let { return it.dest_dir }
        return configStore.snapshot().receive_dir
    }

    fun getWebUrl(): String = "http://${_primaryIp.value}:${_actualSharePort.value}/"
    fun getWebDavUrl(): String = "http://${_primaryIp.value}:${_actualSharePort.value}/dav/"

    // ------------------------------------------------------------------
    // QR Hosting & Scanning
    // ------------------------------------------------------------------

    @Synchronized
    private fun ensureQrToken(forceRotate: Boolean): Triple<String, Int, Int> {
        val ttl = configStore.snapshot().qr_rotate_seconds.coerceIn(10, 120)
        val now = System.currentTimeMillis() / 1000.0
        val iter = qrValidTokens.entries.iterator()
        while (iter.hasNext()) {
            if (iter.next().value <= now) iter.remove()
        }
        if (forceRotate || qrToken.isEmpty() || now >= qrTokenExpiresSec) {
            qrToken = SecurityCrypto.randomHex(9)
            qrTokenExpiresSec = now + ttl
            qrValidTokens[qrToken] = qrTokenExpiresSec + 15.0
        }
        val rem = (qrTokenExpiresSec - now).toInt().coerceAtLeast(1)
        return Triple(qrToken, rem, ttl)
    }

    override fun validateQrToken(token: String): Boolean {
        val clean = token.trim()
        if (clean.isEmpty()) return false
        val now = System.currentTimeMillis() / 1000.0
        val exp = qrValidTokens[clean] ?: return false
        return exp > now
    }

    fun refreshQrState(forceRotate: Boolean = false) {
        val cfg = configStore.snapshot()
        val base = getWebUrl()
        val params = mutableListOf<String>()
        var expiresIn = 0
        var ttl = cfg.qr_rotate_seconds.coerceIn(10, 120)
        var tok = ""
        if (cfg.qr_dynamic_enabled) {
            val (t, rem, period) = ensureQrToken(forceRotate)
            tok = t
            expiresIn = rem
            ttl = period
            params.add("pair=$t")
        }
        if (cfg.qr_embed_pin && cfg.require_pin) {
            params.add("pin=${cfg.pin_code}")
        }
        val url = if (params.isNotEmpty()) "$base?${params.joinToString("&")}" else base
        val matrix = try {
            QrCodeEncoder.encodeMatrix(url)
        } catch (_: Exception) {
            emptyList()
        }
        _qrState.value = QrState(
            url = url,
            matrix = matrix,
            dynamic = cfg.qr_dynamic_enabled,
            token = tok,
            expiresIn = expiresIn,
            ttl = ttl,
            embedPin = cfg.qr_embed_pin,
        )
    }

    fun connectByQrOrHost(
        rawInput: String,
        autoPair: Boolean = true,
        onPaired: ((PairedSession) -> Unit)? = null,
    ) {
        val raw = rawInput.trim()
        if (raw.isEmpty()) return
        workerPool.execute {
            try {
                val parsedUri = if (raw.startsWith("http://", true) || raw.startsWith("https://", true) || raw.startsWith("copyfi://", true)) {
                    Uri.parse(raw)
                } else null

                val host: String
                val port: Int
                val uriHost = parsedUri?.host?.takeIf { it.isNotBlank() }
                if (uriHost != null) {
                    host = uriHost.trim('[', ']')
                    port = parsedUri.port.takeIf { it in 1..65535 } ?: CopyFiConstants.DEFAULT_SHARE_PORT
                } else if (raw.startsWith("[") && raw.contains("]")) {
                    host = raw.substringAfter('[').substringBefore(']')
                    val portPart = raw.substringAfter("]:", "").substringBefore('/')
                    port = portPart.toIntOrNull()?.takeIf { it in 1..65535 } ?: CopyFiConstants.DEFAULT_SHARE_PORT
                } else {
                    val trimmedPath = raw.substringBefore('/')
                    host = trimmedPath.substringBefore(':').trim()
                    port = trimmedPath.substringAfter(':', "").toIntOrNull()?.takeIf { it in 1..65535 }
                        ?: CopyFiConstants.DEFAULT_SHARE_PORT
                }
                val pin = parsedUri?.getQueryParameter("pin").orEmpty()

                val peer = discovery.probeHost(host, port, timeoutMs = 2500, manual = true)
                if (peer != null) {
                    notifyToast("success", "Found ${peer.device_name}")
                    if (autoPair) {
                        val existing = findSessionFor(peer.host, peer.share_port, peer.device_id)
                        if (existing != null) {
                            setActiveSession(existing.session_id)
                            notifyToast("info", "Already connected to ${peer.device_name}")
                            onPaired?.invoke(existing)
                        } else {
                            initiateHandshake(peer.host, peer.share_port, onPaired = onPaired)
                        }
                    }
                    if (pin.isNotBlank()) {
                        connectWebDropClient(host, port, pin)
                    }
                } else {
                    notifyToast("error", "Could not reach that device")
                }
            } catch (_: Exception) {
                notifyToast("error", "Connection failed")
            }
        }
    }

    fun connectWebDropClient(host: String, port: Int, pin: String = "") {
        workerPool.execute {
            try {
                val cfg = configStore.snapshot()
                val info = protocol.fetchWebDropInfo(host, port, pin, cfg.device_name, cfg.device_id)
                val pinOk = info.optBoolean("pin_ok", true)
                if (!pinOk && pin.isNotBlank()) {
                    protocol.verifyWebDropPin(host, port, pin, cfg.device_name, cfg.device_id)
                }
                val inbox = try {
                    protocol.listWebDropInbox(host, port, pin, cfg.device_name, cfg.device_id)
                } catch (_: Exception) {
                    emptyList()
                }
                _connectedWebDrop.value = ConnectedWebDropClientState(
                    baseUrl = "http://$host:$port/",
                    host = host,
                    port = port,
                    serverName = info.optString("device_name", host),
                    pin = pin,
                    clientId = cfg.device_id,
                    pinRequired = info.optBoolean("require_pin", false) && !pinOk,
                    approvalRequired = info.optBoolean("require_web_approval", false),
                    approved = info.optBoolean("approved", true),
                    inboxItems = inbox,
                )
            } catch (_: Exception) {
            }
        }
    }

    // ------------------------------------------------------------------
    // Web Drop Server Assets & SSE
    // ------------------------------------------------------------------

    override fun getWebDropAsset(filename: String): ByteArray? {
        val assetPath = if (filename == "copyfi.png") "copyfi.png" else "web/$filename"
        return try {
            context.assets.open(assetPath).use { it.readBytes() }
        } catch (_: Exception) {
            null
        }
    }

    override fun getWebDropUiVersion(): String {
        if (uiVersionCache.isNotEmpty()) return uiVersionCache
        val digest = MessageDigest.getInstance("SHA-256")
        for (f in listOf("webdrop.html", "webdrop.css", "webdrop.js", "manifest.webmanifest")) {
            getWebDropAsset(f)?.let {
                digest.update(f.toByteArray())
                digest.update(it)
            }
        }
        uiVersionCache = digest.digest().joinToString("") { "%02x".format(it) }.take(12)
        return uiVersionCache
    }

    override fun registerWebSseListener(listener: WebEventListener) {
        webListeners.add(listener)
    }

    override fun unregisterWebSseListener(listener: WebEventListener) {
        webListeners.remove(listener)
    }

    private fun publishWebEvent(event: String, data: Any, targetIp: String = "*", targetClientId: String = "") {
        val json = AtomicJson.compactGson.toJson(data)
        for (l in webListeners) {
            try {
                l.onEvent(event, json, targetIp, targetClientId)
            } catch (_: Exception) {
            }
        }
    }

    override fun recordWebClient(ip: String, name: String, userAgent: String, activeTransfer: Boolean?, reconnect: Boolean, clientId: String) {
        val cleanIp = ip.trim()
        if (cleanIp.isEmpty()) return
        val cleanCid = clientId.trim().take(64)
        val now = System.currentTimeMillis() / 1000.0
        val hint = parseUserAgentDevice(userAgent)
        if (reconnect) disconnectedWebIps.remove(cleanIp)
        else if (disconnectedWebIps.containsKey(cleanIp)) return

        var effectiveName = (name.ifBlank { hint }).take(64)
        if (cleanCid.isNotEmpty()) {
            val prevKnown = knownWebClientsMap[cleanCid]
            if (prevKnown == null) {
                knownWebClientsMap[cleanCid] = KnownWebClient(cleanCid, effectiveName, "", hint, false, cleanIp, now)
            } else {
                prevKnown.last_ip = cleanIp
                prevKnown.last_seen = now
                if (prevKnown.custom_name.isNotBlank()) effectiveName = prevKnown.custom_name
            }
        }
        val prev = webClientsMap[cleanIp]
        if (prev == null) {
            webClientsMap[cleanIp] = WebClientInfo(cleanIp, cleanCid, effectiveName, hint, activeTransfer ?: false, now, now)
        } else {
            webClientsMap[cleanIp] = prev.copy(
                client_id = cleanCid.ifBlank { prev.client_id },
                name = if (name.isNotBlank() && name != "Web Device") effectiveName else prev.name,
                device_hint = if (prev.device_hint == "Web Browser" && hint != "Web Browser") hint else prev.device_hint,
                active_transfer = activeTransfer ?: prev.active_transfer,
                last_seen = now,
            )
        }
        refreshWebClientsList()
    }

    override fun isWebClientDisconnected(ip: String): Boolean = disconnectedWebIps.containsKey(ip.trim())

    override fun isWebClientApproved(clientId: String, ip: String): Boolean {
        if (!configStore.snapshot().require_web_approval) return true
        val cleanCid = clientId.trim()
        if (cleanCid.isEmpty()) return false
        return knownWebClientsMap[cleanCid]?.approved == true
    }

    override fun requestWebApproval(clientId: String, ip: String, name: String, userAgent: String): Map<String, Any> {
        val cleanCid = clientId.trim().take(64)
        if (cleanCid.isEmpty()) return mapOf("ok" to false, "status" to "denied", "error" to "Missing client ID")
        if (isWebClientApproved(cleanCid, ip)) return mapOf("ok" to true, "status" to "approved")
        val hint = parseUserAgentDevice(userAgent)
        val existing = pendingWebApprovalsMap[cleanCid]
        if (existing != null) {
            return mapOf("ok" to (existing.status != "denied"), "status" to existing.status)
        }
        val req = PendingWebApproval(
            client_id = cleanCid,
            ip = ip,
            name = (name.ifBlank { hint }).take(64),
            device_hint = hint,
            status = "pending",
            requested_at = System.currentTimeMillis() / 1000.0,
        )
        pendingWebApprovalsMap[cleanCid] = req
        _pendingWebApprovals.value = pendingWebApprovalsMap.values.filter { it.status == "pending" }
        notifyToast("info", "${req.name} wants to connect")
        return mapOf("ok" to true, "status" to "pending")
    }

    fun decideWebApproval(clientId: String, approved: Boolean) {
        val req = pendingWebApprovalsMap[clientId]
        if (approved) {
            val krec = knownWebClientsMap[clientId] ?: KnownWebClient(
                client_id = clientId,
                name = req?.name ?: clientId,
                device_hint = req?.device_hint ?: "Web Browser",
                approved = true,
                last_ip = req?.ip.orEmpty(),
                last_seen = System.currentTimeMillis() / 1000.0,
            )
            krec.approved = true
            knownWebClientsMap[clientId] = krec
            pendingWebApprovalsMap.remove(clientId)
        } else {
            knownWebClientsMap[clientId]?.approved = false
            req?.status = "denied"
            pendingWebApprovalsMap.remove(clientId)
        }
        _pendingWebApprovals.value = pendingWebApprovalsMap.values.filter { it.status == "pending" }
        publishWebEvent(
            "web_approval_result",
            mapOf("target_ip" to "*", "target_client_id" to clientId, "approved" to approved),
            "*",
            clientId,
        )
        refreshWebClientsList()
    }

    fun disconnectWebClient(ip: String) {
        disconnectedWebIps[ip] = System.currentTimeMillis() / 1000.0
        webClientsMap.remove(ip)
        publishWebEvent("disconnected", mapOf("target_ip" to ip, "target_client_id" to ""), ip, "")
        refreshWebClientsList()
    }

    private fun refreshWebClientsList() {
        val now = System.currentTimeMillis() / 1000.0
        val activeIps = activeTransfersMap.values.filter { it.transport == "web" }.map { it.peer_host }.toSet()
        val list = mutableListOf<WebClientInfo>()
        val iter = webClientsMap.entries.iterator()
        while (iter.hasNext()) {
            val e = iter.next()
            val isActive = e.key in activeIps || e.value.active_transfer
            if (!isActive && (now - e.value.last_seen) > 90.0) {
                iter.remove()
            } else {
                list.add(e.value.copy(active_transfer = isActive))
            }
        }
        _webClients.value = list.sortedWith(compareBy({ !it.active_transfer }, { -it.last_seen }))
        rebuildLanDevices()
    }

    private fun rebuildLanDevices() {
        val peersList = _peers.value
        val webList = _webClients.value
        val sessions = _pairedSessions.value
        val map = linkedMapOf<String, LanDevice>()

        for (wc in webList) {
            map[wc.ip] = LanDevice(
                ip = wc.ip,
                name = wc.name.ifBlank { wc.device_hint },
                device_hint = wc.device_hint,
                is_webdrop = true,
                active_transfer = wc.active_transfer,
                client_id = wc.client_id,
                last_seen = wc.last_seen,
                kind = "webdrop",
            )
        }
        for (p in peersList) {
            val sess = sessions.firstOrNull {
                it.peer_id == p.device_id || (it.peer_host == p.host && it.peer_port == p.share_port)
            }
            val prev = map[p.host]
            map[p.host] = LanDevice(
                ip = p.host,
                name = p.device_name,
                device_hint = "CopyFi (${p.os})",
                is_copyfi = true,
                is_webdrop = prev?.is_webdrop ?: false,
                active_transfer = prev?.active_transfer ?: false,
                paired = sess != null,
                device_id = p.device_id,
                share_port = p.share_port,
                os = p.os,
                session_id = sess?.session_id.orEmpty(),
                sas_code = sess?.sas_code.orEmpty(),
                client_id = prev?.client_id.orEmpty(),
                last_seen = maxOf(prev?.last_seen ?: 0.0, p.last_seen),
                kind = "copyfi",
            )
        }
        _lanDevices.value = map.values.sortedWith(compareBy({ !it.is_copyfi }, { !it.is_webdrop }, { it.name.lowercase() }))
    }

    // ------------------------------------------------------------------
    // Secure Handshake (DH-2048 + 6-digit SAS + Mutual Role Opt-In)
    // ------------------------------------------------------------------

    override fun handleHandshakeInit(body: Map<String, Any?>, senderIp: String): Map<String, Any?> {
        val peerId = body["initiator_id"]?.toString()?.trim().orEmpty()
        val peerName = body["initiator_name"]?.toString()?.trim().orEmpty().ifBlank { senderIp }.take(64)
        val peerColor = body["initiator_color"]?.toString().orEmpty().ifBlank { "#0A84FF" }
        val peerPort = (body["initiator_port"] as? Number)?.toInt() ?: CopyFiConstants.DEFAULT_SHARE_PORT
        val pubHex = body["public_key"]?.toString()?.trim().orEmpty()
        val nonceAHex = body["nonce"]?.toString()?.trim().orEmpty()
        @Suppress("UNCHECKED_CAST")
        val reqRolesRaw = body["requested_roles"] as? List<*>
        val reqRoles = reqRolesRaw?.mapNotNull { it?.toString() }
            ?.filter { it in setOf("receive", "browse", "send") }
            ?.ifEmpty { listOf("receive", "browse", "send") }
            ?: listOf("receive", "browse", "send")
        require(peerId.isNotEmpty() && pubHex.isNotEmpty() && nonceAHex.isNotEmpty()) {
            "Incomplete handshake request"
        }
        val peerPub = BigInteger(pubHex, 16)
        val nonceA = SecurityCrypto.hexToBytes(nonceAHex)
        val nonceB = SecurityCrypto.randomBytes(16)
        val (privB, pubB) = SecurityCrypto.dhGenerateKeypair()
        val shared = SecurityCrypto.dhComputeShared(privB, peerPub)

        val cfg = configStore.snapshot()
        val secrets = SecurityCrypto.deriveSessionSecrets(shared, nonceA, nonceB, peerId, cfg.device_id)
        val sessionId = SecurityCrypto.randomHex(12)
        val encSupported = (body["enc_supported"] as? Boolean) ?: true
        val encrypted = cfg.encrypt_transfers && encSupported

        val hs = PendingHandshake(
            session_id = sessionId,
            initiator_id = peerId,
            initiator_name = peerName,
            initiator_host = senderIp,
            initiator_port = peerPort,
            initiator_color = peerColor,
            sas_code = secrets.sasCode,
            requested_roles = reqRoles,
            encrypted = encrypted,
            enc_key_b64 = SessionStore.encodeKey(secrets.encKey),
            mac_key_b64 = SessionStore.encodeKey(secrets.macKey),
            status = "pending",
            created_at = System.currentTimeMillis() / 1000.0,
        )
        pendingHandshakeMap[sessionId] = hs
        refreshPendingHandshakes()
        postAlertNotification("CopyFi Pairing Request", "$peerName wants to connect")
        notifyToast("info", "Pairing request from $peerName")

        return mapOf(
            "session_id" to sessionId,
            "status" to "pending",
            "responder_id" to cfg.device_id,
            "responder_name" to cfg.device_name,
            "responder_pub" to pubB.toString(16),
            "nonce_b" to SecurityCrypto.bytesToHex(nonceB),
            "enc_supported" to encrypted,
        )
    }

    override fun getHandshakeStatus(sessionId: String): Map<String, Any?> {
        val hs = pendingHandshakeMap[sessionId]
        if (hs == null) {
            val saved = sessionStore.get(sessionId)
            return if (saved != null) {
                mapOf("found" to true, "status" to "accepted", "granted_roles" to saved.roles, "encrypted" to saved.encrypted)
            } else {
                mapOf("found" to false, "status" to "unknown")
            }
        }
        return mapOf(
            "found" to true,
            "status" to hs.status,
            "granted_roles" to hs.granted_roles,
            "encrypted" to hs.encrypted,
        )
    }

    fun decideHandshake(sessionId: String, accepted: Boolean, grantedRoles: List<String>? = null) {
        val hs = pendingHandshakeMap[sessionId] ?: return
        if (!accepted) {
            hs.status = "declined"
            pendingHandshakeMap.remove(sessionId)
            refreshPendingHandshakes()
            return
        }
        val roles = (grantedRoles ?: hs.requested_roles).filter { it in setOf("receive", "browse", "send") }
        hs.status = "accepted"
        hs.granted_roles = roles
        val now = System.currentTimeMillis() / 1000.0
        val saved = sessionStore.put(
            PairedSession(
                session_id = sessionId,
                peer_id = hs.initiator_id,
                peer_name = hs.initiator_name,
                peer_host = hs.initiator_host,
                peer_port = hs.initiator_port,
                sas_code = hs.sas_code,
                roles = roles,
                encrypted = hs.encrypted,
                enc_key_b64 = hs.enc_key_b64,
                mac_key_b64 = hs.mac_key_b64,
                created_at = now,
                updated_at = now,
            ),
        )
        pendingHandshakeMap.remove(sessionId)
        refreshPendingHandshakes()
        _pairedSessions.value = sessionStore.listAll()
        _activeSessionId.value = saved.session_id
        rebuildLanDevices()
        addLog("ok", "Paired securely with ${hs.initiator_name}")
        notifyToast("success", "Connected to ${hs.initiator_name}")
        if ("browse" in roles) {
            loadRemoteShares(saved.peer_host, saved.peer_port, saved.peer_name, silent = true)
        }
    }

    fun initiateHandshake(
        host: String,
        port: Int,
        requestedRoles: List<String> = listOf("receive", "browse", "send"),
        onPaired: ((PairedSession) -> Unit)? = null,
    ) {
        val localId = SecurityCrypto.randomHex(6)
        workerPool.execute {
            try {
                val cfg = configStore.snapshot()
                val sess = protocol.performHandshake(
                    host = host,
                    port = port,
                    selfInfo = getPublicInfo(),
                    requestedRoles = requestedRoles,
                    requireEncryption = cfg.encrypt_transfers,
                    onSasReady = { info ->
                        _outboundHandshake.value = OutboundHandshakeState(
                            localId = localId,
                            peerName = info.peerName,
                            peerHost = info.peerHost,
                            peerPort = info.peerPort,
                            sasCode = info.sasCode,
                            encrypted = info.encrypted,
                            requestedRoles = info.requestedRoles,
                        )
                    },
                )
                sessionStore.put(sess)
                _outboundHandshake.value = null
                _pairedSessions.value = sessionStore.listAll()
                _activeSessionId.value = sess.session_id
                rebuildLanDevices()
                addLog("ok", "Connected & paired with ${sess.peer_name}")
                notifyToast("success", "Connected to ${sess.peer_name}")
                if (onPaired != null) {
                    onPaired(sess)
                } else if ("browse" in sess.roles) {
                    loadRemoteShares(sess.peer_host, sess.peer_port, sess.peer_name, silent = true)
                }
            } catch (_: Exception) {
                _outboundHandshake.value = null
                notifyToast("error", "Could not connect to device")
            }
        }
    }

    fun dismissOutboundHandshake() {
        _outboundHandshake.value = null
    }

    fun unpairSession(sessionId: String, silent: Boolean = false) {
        if (sessionStore.remove(sessionId)) {
            val remaining = sessionStore.listAll()
            _pairedSessions.value = remaining
            if (_activeSessionId.value == sessionId) {
                _activeSessionId.value = remaining.firstOrNull()?.session_id.orEmpty()
            }
            rebuildLanDevices()
            if (!silent) {
                notifyToast("info", "Disconnected paired device")
            }
        }
    }

    private fun refreshPendingHandshakes() {
        _pendingHandshakes.value = pendingHandshakeMap.values.filter { it.status == "pending" }
    }

    private fun findSessionFor(host: String, port: Int, peerId: String = ""): PairedSession? {
        if (peerId.isNotBlank()) {
            sessionStore.findByPeer(peerId)?.let { return it }
        }
        return sessionStore.findByHost(host, port)
    }

    // ------------------------------------------------------------------
    // Incoming Offers (Step 3: Hierarchy + Destination + Free Space)
    // ------------------------------------------------------------------

    private fun isTrustedAutoAccept(senderId: String, pairedSession: PairedSession?): Boolean {
        val cfg = configStore.snapshot()
        if (cfg.require_dest_confirm) return false
        if (pairedSession != null && "receive" in pairedSession.roles) return true
        if (cfg.auto_accept) return true
        return cfg.trusted_devices.any { it.device_id == senderId }
    }

    private fun buildOfferGroups(files: List<Map<String, Any?>>): List<OfferGroup> {
        data class MutableNode(
            val name: String,
            var isDir: Boolean,
            var size: Long = 0L,
            var count: Int = 0,
            var totalBytes: Long = 0L,
            val children: LinkedHashMap<String, MutableNode> = linkedMapOf(),
        )
        // Use helper map per root
        val roots = linkedMapOf<String, MutableNode>()
        var nodeCap = 0
        for (f in files) {
            val rawRel = f["rel_path"]?.toString() ?: f["name"]?.toString() ?: "file"
            val rel = PathUtils.sanitizeRelpath(rawRel)
            val sz = (f["size"] as? Number)?.toLong()?.coerceAtLeast(0L) ?: 0L
            val parts = rel.split('/')
            val rootName = parts[0]
            val rootNode = roots.getOrPut(rootName) { MutableNode(rootName, parts.size > 1) }
            rootNode.count += 1
            rootNode.totalBytes += sz
            if (parts.size == 1) {
                rootNode.size = sz
            } else if (nodeCap < 250) {
                var cur = rootNode
                for (i in 1 until minOf(parts.size, 5)) {
                    val seg = parts[i]
                    val isLeaf = i == parts.lastIndex
                    val child = cur.children[seg]
                    if (child == null) {
                        val n = MutableNode(seg, !isLeaf, size = if (isLeaf) sz else 0L)
                        cur.children[seg] = n
                        nodeCap++
                        if (!isLeaf) {
                            n.count += 1
                            n.totalBytes += sz
                        }
                        cur = n
                    } else {
                        if (!isLeaf) {
                            child.count += 1
                            child.totalBytes += sz
                        }
                        cur = child
                    }
                }
            }
        }

        fun freeze(n: MutableNode): OfferGroupTreeNode = OfferGroupTreeNode(
            name = n.name,
            isDir = n.isDir,
            size = n.size,
            count = n.count,
            totalBytes = n.totalBytes,
            children = n.children.values.map { freeze(it) },
        )

        return roots.values.map { r ->
            OfferGroup(
                root = r.name,
                isDir = r.isDir,
                fileCount = r.count,
                totalBytes = r.totalBytes,
                children = r.children.values.map { freeze(it) },
            )
        }.sortedWith(compareBy({ !it.isDir }, { -it.totalBytes }, { it.root.lowercase() }))
    }

    override fun handleIncomingOffer(offer: IncomingOfferRequest, pairedSession: PairedSession?): IncomingOfferDecision {
        val resumeTid = offer.resumeTransferId.trim()
        if (resumeTid.isNotEmpty()) {
            val existing = jobStore.get(resumeTid)
            val peerMatches = existing != null &&
                (existing.peer_id.isBlank() || offer.senderId == existing.peer_id) &&
                (existing.session_id.isBlank() || offer.sessionId == existing.session_id)
            if (existing != null && existing.direction == "incoming" && peerMatches && existing.status in setOf("active", "paused", "interrupted")) {
                restoreIncomingRuntime(existing)
                jobStore.update(resumeTid, forceFlush = true) {
                    it.status = "active"
                    it.error = ""
                }
                emitJobStart(existing)
                return IncomingOfferDecision(accepted = true, transferId = resumeTid, resumed = true)
            }
        }

        val tid = UUID.randomUUID().toString()
        val cfg = configStore.snapshot()
        val defaultDir = File(cfg.receive_dir).apply { mkdirs() }

        val destDir: File
        if (isTrustedAutoAccept(offer.senderId, pairedSession)) {
            destDir = defaultDir
        } else {
            val pending = PendingTransferOffer(
                transferId = tid,
                senderId = offer.senderId,
                senderName = offer.senderName,
                senderHost = offer.senderHost,
                avatarColor = offer.avatarColor,
                message = offer.message,
                transport = offer.transport,
                sessionId = offer.sessionId,
                encrypted = offer.encrypted,
                fileCount = offer.files.size,
                totalBytes = offer.totalBytes,
                groups = buildOfferGroups(offer.files),
            )
            val holder = OfferHolder(pending)
            pendingOfferHolders[tid] = holder
            _pendingOffers.value = pendingOfferHolders.values.map { it.offer }
            postAlertNotification(
                "CopyFi Incoming Transfer",
                "${offer.senderName} wants to send ${offer.files.size} item(s) (${PathUtils.formatBytes(offer.totalBytes)})",
            )
            val answered = try {
                holder.latch.await(120, TimeUnit.SECONDS)
            } catch (_: InterruptedException) {
                false
            }
            pendingOfferHolders.remove(tid)
            _pendingOffers.value = pendingOfferHolders.values.map { it.offer }
            if (!answered || !holder.accepted) {
                return IncomingOfferDecision(accepted = false, reason = "Declined by receiver")
            }
            destDir = File(holder.destDir.ifBlank { defaultDir.absolutePath }).apply { mkdirs() }
            lastReceiveDir = destDir.absolutePath
            if (holder.trustSender && offer.senderId.isNotBlank()) {
                configStore.update { cur ->
                    if (cur.trusted_devices.any { it.device_id == offer.senderId }) cur
                    else cur.copy(trusted_devices = cur.trusted_devices + TrustedDevice(offer.senderId, offer.senderName))
                }
                _config.value = configStore.snapshot()
            }
        }

        val jobFiles = mutableListOf<JobFileEntry>()
        val seenRels = hashSetOf<String>()
        for (f in offer.files) {
            val rawRel = f["rel_path"]?.toString() ?: f["name"]?.toString() ?: "file"
            var rel = PathUtils.sanitizeRelpath(rawRel)
            if (!seenRels.add(rel.lowercase())) {
                val parent = rel.substringBeforeLast('/', "")
                val leaf = rel.substringAfterLast('/')
                val dot = leaf.lastIndexOf('.')
                val stem = if (dot > 0) leaf.substring(0, dot) else leaf
                val ext = if (dot > 0) leaf.substring(dot) else ""
                var idx = 1
                while (true) {
                    val candLeaf = "$stem ($idx)$ext"
                    val cand = if (parent.isNotEmpty()) "$parent/$candLeaf" else candLeaf
                    if (seenRels.add(cand.lowercase())) {
                        rel = cand
                        break
                    }
                    idx++
                }
            }
            jobFiles.add(
                JobFileEntry(
                    rel_path = rel,
                    name = f["name"]?.toString() ?: rel.substringAfterLast('/'),
                    size = (f["size"] as? Number)?.toLong()?.coerceAtLeast(0L) ?: 0L,
                    bytes_done = 0L,
                    status = "pending",
                ),
            )
        }
        val job = TransferJob(
            transfer_id = tid,
            direction = "incoming",
            kind = "receive",
            transport = offer.transport,
            peer_id = offer.senderId,
            peer_name = offer.senderName,
            peer_host = offer.senderHost,
            session_id = offer.sessionId,
            encrypted = offer.encrypted,
            dest_dir = destDir.absolutePath,
            conflict_policy = cfg.conflict_policy,
            file_count = jobFiles.size,
            total_bytes = offer.totalBytes,
            status = "active",
            current_file = "Preparing receive…",
            files = jobFiles,
        )
        jobStore.put(job, forceFlush = true)
        restoreIncomingRuntime(job)
        emitJobStart(job)
        return IncomingOfferDecision(accepted = true, transferId = tid)
    }

    fun decideOffer(transferId: String, accepted: Boolean, destDir: String = "", trustSender: Boolean = false) {
        val holder = pendingOfferHolders[transferId] ?: return
        holder.accepted = accepted
        holder.destDir = destDir
        holder.trustSender = trustSender
        holder.latch.countDown()
        pendingOfferHolders.remove(transferId)
        _pendingOffers.value = pendingOfferHolders.values.map { it.offer }
    }

    private fun restoreIncomingRuntime(job: TransferJob): IncomingTransferSessionRuntime {
        val tid = job.transfer_id
        val cFlag = AtomicBoolean(false)
        val pFlag = AtomicBoolean(false)
        cancelFlags[tid] = cFlag
        pauseFlags[tid] = pFlag
        val rt = IncomingTransferSessionRuntime(
            transferId = tid,
            transport = job.transport,
            peerHost = job.peer_host,
            destDir = job.dest_dir,
            destTreeUri = job.dest_tree_uri,
            conflictPolicy = job.conflict_policy,
            cancelFlag = cFlag,
            pauseFlag = pFlag,
            bytesDone = job.bytes_done,
            totalBytes = job.total_bytes,
            fileCount = job.file_count,
            filesDone = job.files_done,
            startBytes = job.bytes_done,
            lastSampleBytes = job.bytes_done,
        )
        incomingSessions[tid] = rt
        return rt
    }

    override fun getOrRestoreIncomingSession(transferId: String): IncomingTransferSessionRuntime? {
        incomingSessions[transferId]?.let { return it }
        val job = jobStore.get(transferId)
        if (job != null && job.direction == "incoming" && job.status in setOf("active", "paused", "interrupted")) {
            return restoreIncomingRuntime(job)
        }
        return null
    }

    override fun resolveIncomingDestDir(transferId: String, relpath: String): File? {
        val rt = getOrRestoreIncomingSession(transferId) ?: return null
        return File(rt.destDir)
    }

    override fun getIncomingFileOffset(
        transferId: String,
        relpath: String,
        expectedSize: Long,
        expectedSha: String,
        markDone: Boolean,
    ): IncomingFileOffsetStatus {
        val rt = getOrRestoreIncomingSession(transferId)
            ?: return IncomingFileOffsetStatus(ok = false, error = "Transfer session not found")
        if (rt.cancelFlag.get()) {
            return IncomingFileOffsetStatus(ok = true, cancelled = true, offset = 0L)
        }
        val paused = rt.pauseFlag.get()
        val destDir = File(rt.destDir)
        val safeRel = PathUtils.sanitizeRelpath(relpath)
        var target = destDir
        for (seg in safeRel.split('/')) target = File(target, seg)

        if (target.exists() && rt.conflictPolicy in setOf("merge", "resume") &&
            PathUtils.fileMatchesExisting(target, expectedSize, expectedSha)
        ) {
            if (markDone) recordIncomingFileDone(transferId, safeRel, target.absolutePath, expectedSize)
            return IncomingFileOffsetStatus(ok = true, completed = true, deduplicated = true, paused = paused, offset = expectedSize)
        }
        val part = File(target.parentFile, "${target.name}.copyfi.part")
        if (part.exists()) {
            val off = part.length()
            val clamped = if (expectedSize > 0L) minOf(off, expectedSize) else off
            return IncomingFileOffsetStatus(ok = true, paused = paused, offset = clamped)
        }
        return IncomingFileOffsetStatus(ok = true, paused = paused, offset = 0L)
    }

    override fun recordIncomingProgress(transferId: String, relpath: String, nbytes: Long, fileBytes: Long?, forceFlush: Boolean) {
        if (fileBytes != null) {
            jobStore.updateFileProgress(transferId, relpath, fileBytes, "partial", forceFlush)
        }
        val rt = getOrRestoreIncomingSession(transferId) ?: return
        synchronized(rt.lock) {
            val js = jobStore.get(transferId)
            val bd = js?.bytes_done ?: (rt.bytesDone + nbytes)
            val fdone = js?.files_done ?: rt.filesDone
            rt.bytesDone = bd
            rt.filesDone = fdone
            val now = System.currentTimeMillis()
            if (!forceFlush && (now - rt.lastEmitMs) < 120L) return
            rt.lastEmitMs = now
            val dt = (now - rt.lastSampleMs) / 1000.0
            if (dt >= 0.25) {
                val inst = ((bd - rt.lastSampleBytes).toDouble() / dt).coerceAtLeast(0.0)
                rt.emaSpeed = if (rt.emaSpeed == 0.0) inst else (0.65 * rt.emaSpeed + 0.35 * inst)
                rt.lastSampleMs = now
                rt.lastSampleBytes = bd
            }
            val totalElapsed = ((now - rt.startMs) / 1000.0).coerceAtLeast(0.001)
            val spd = if (rt.emaSpeed > 0.0) rt.emaSpeed else ((bd - rt.startBytes).coerceAtLeast(0L).toDouble() / totalElapsed)
            val eta = if (spd > 0.0) ((rt.totalBytes - bd).coerceAtLeast(0L).toDouble() / spd) else 0.0
            updateActiveTransferUi(transferId) {
                it.current_file = relpath
                it.files_done = fdone
                it.bytes_done = bd
                it.speed = spd
                it.eta = eta.coerceAtLeast(0.0)
                it.status = "active"
            }
        }
    }

    override fun recordIncomingRange(
        transferId: String,
        relpath: String,
        start: Long,
        end: Long,
        expectedTotal: Long,
    ): Triple<Long, Long, Boolean> {
        val rt = getOrRestoreIncomingSession(transferId)
            ?: return Triple(end, end, expectedTotal == 0L || end >= expectedTotal)
        val safeRel = PathUtils.sanitizeRelpath(relpath)
        val endClamped = if (end < start) start else end
        var contiguous = 0L
        var covered = 0L
        var isComplete = false
        synchronized(rt.lock) {
            val existing = rt.fileRanges[safeRel] ?: mutableListOf()
            val sorted = (existing + listOf(start..endClamped)).sortedBy { it.first }
            val merged = mutableListOf<LongRange>()
            for (r in sorted) {
                if (merged.isNotEmpty() && r.first <= merged.last().last) {
                    val last = merged.removeAt(merged.lastIndex)
                    merged.add(last.first..maxOf(last.last, r.last))
                } else {
                    merged.add(r)
                }
            }
            rt.fileRanges[safeRel] = merged
            covered = merged.sumOf { it.last - it.first }
            contiguous = if (merged.isNotEmpty() && merged[0].first == 0L) merged[0].last else 0L
            isComplete = (expectedTotal == 0L) || (merged.size == 1 && merged[0].first == 0L && merged[0].last >= expectedTotal)
            if (isComplete) rt.fileRanges.remove(safeRel)
        }
        recordIncomingProgress(transferId, safeRel, (endClamped - start).coerceAtLeast(0L), covered, false)
        return Triple(contiguous, covered, isComplete)
    }

    override fun recordIncomingFileDone(transferId: String, relpath: String, savedPath: String?, finalSize: Long) {
        jobStore.updateFileProgress(transferId, relpath, finalSize, if (savedPath != null) "completed" else "skipped", true)
        val rt = getOrRestoreIncomingSession(transferId) ?: return
        synchronized(rt.lock) {
            val js = jobStore.get(transferId)
            if (js != null) {
                rt.bytesDone = js.bytes_done
                rt.filesDone = js.files_done
                if (savedPath != null && savedPath !in js.saved_paths && js.saved_paths.size < 30) {
                    js.saved_paths.add(savedPath)
                }
            } else {
                rt.filesDone += 1
            }
            val now = System.currentTimeMillis()
            val totalElapsed = ((now - rt.startMs) / 1000.0).coerceAtLeast(0.001)
            val spd = if (rt.emaSpeed > 0.0) rt.emaSpeed else ((rt.bytesDone - rt.startBytes).coerceAtLeast(0L).toDouble() / totalElapsed)
            val eta = if (spd > 0.0) ((rt.totalBytes - rt.bytesDone).coerceAtLeast(0L).toDouble() / spd) else 0.0
            updateActiveTransferUi(transferId) {
                it.current_file = relpath
                it.files_done = rt.filesDone
                it.bytes_done = rt.bytesDone
                it.speed = spd
                it.eta = eta.coerceAtLeast(0.0)
            }
        }
    }

    override fun completeIncomingTransfer(transferId: String): Map<String, Any?> {
        val rt = incomingSessions.remove(transferId)
        cancelFlags.remove(transferId)
        pauseFlags.remove(transferId)
        val job = jobStore.remove(transferId)
        if (rt == null && job == null) return mapOf("ok" to false, "error" to "Session not found")
        val destDir = rt?.destDir ?: job?.dest_dir.orEmpty()
        val bytesDone = rt?.bytesDone ?: job?.bytes_done ?: 0L
        val totalBytes = rt?.totalBytes ?: job?.total_bytes ?: 0L
        val filesDone = rt?.filesDone ?: job?.files_done ?: 0
        val peerHost = rt?.peerHost ?: job?.peer_host.orEmpty()
        val transport = rt?.transport ?: job?.transport ?: "lan"
        val elapsed = if (rt != null) ((System.currentTimeMillis() - rt.startMs) / 1000.0).coerceAtLeast(0.001) else 0.001
        if (transport == "web") clearWebClientTransfer(peerHost)

        finishTransferUi(
            transferId = transferId,
            status = "completed",
            bytesDone = bytesDone,
            totalBytes = totalBytes,
            filesDone = filesDone,
            destDir = destDir,
            elapsed = elapsed,
            speed = bytesDone.toDouble() / elapsed,
        )
        return mapOf("ok" to true, "dest_dir" to destDir, "saved" to filesDone)
    }

    private fun clearWebClientTransfer(ip: String) {
        val wc = webClientsMap[ip] ?: return
        if (wc.active_transfer) {
            webClientsMap[ip] = wc.copy(active_transfer = false, last_seen = System.currentTimeMillis() / 1000.0)
            refreshWebClientsList()
        }
    }

    // ------------------------------------------------------------------
    // Outgoing Transfers, Pause, Resume, Pull & Queue
    // ------------------------------------------------------------------

    fun addQueuedItems(items: List<QueuedSendItem>) {
        if (items.isEmpty()) return
        val cur = _queuedItems.value.toMutableList()
        for (it in items) {
            if (cur.none { existing ->
                    (it.filePath.isNotBlank() && existing.filePath == it.filePath) ||
                        (it.uriString.isNotBlank() && existing.uriString == it.uriString && existing.relPath == it.relPath)
                }
            ) {
                cur.add(it)
            }
        }
        _queuedItems.value = cur
    }

    fun toggleQueuedSelection(item: QueuedSendItem) {
        val cur = _queuedItems.value
        val existingIdx = cur.indexOfFirst { sameQueuedSource(it, item) }
        _queuedItems.value = if (existingIdx >= 0) {
            cur.toMutableList().also { it.removeAt(existingIdx) }
        } else {
            cur + item.copy(included = true)
        }
    }

    fun setQueuedSelectionBatch(items: List<QueuedSendItem>, selected: Boolean) {
        if (items.isEmpty()) return
        val cur = _queuedItems.value.toMutableList()
        if (selected) {
            for (item in items) {
                if (cur.none { sameQueuedSource(it, item) }) {
                    cur.add(item.copy(included = true))
                }
            }
        } else {
            cur.removeAll { existing -> items.any { sameQueuedSource(existing, it) } }
        }
        _queuedItems.value = cur
    }

    private fun sameQueuedSource(a: QueuedSendItem, b: QueuedSendItem): Boolean =
        a.id == b.id ||
            (b.filePath.isNotBlank() && a.filePath == b.filePath) ||
            (b.uriString.isNotBlank() && a.uriString == b.uriString && a.relPath == b.relPath)

    fun toggleQueueItem(id: String) {
        _queuedItems.value = _queuedItems.value.map { if (it.id == id) it.copy(included = !it.included) else it }
    }

    fun removeQueueItem(id: String) {
        _queuedItems.value = _queuedItems.value.filterNot { it.id == id }
    }

    fun removeQueuedItems(ids: Set<String>) {
        if (ids.isEmpty()) return
        _queuedItems.value = _queuedItems.value.filterNot { it.id in ids }
    }

    fun clearQueue() {
        _queuedItems.value = emptyList()
    }

    fun sendQueuedToActivePeer(message: String = ""): Boolean {
        val sess = getActiveSession()
        val items = _queuedItems.value.filter { it.included }
        if (items.isEmpty()) {
            notifyToast("info", "Add files or folders to the share queue first")
            return false
        }
        if (sess == null) {
            val webClients = _webClients.value
            if (webClients.isNotEmpty()) {
                val single = webClients.singleOrNull()
                sendItemsToWebClient(
                    items = items,
                    targetIp = single?.ip ?: "*",
                    targetClientId = single?.client_id.orEmpty(),
                    targetName = single?.name ?: "All Connected Browsers",
                    message = message,
                )
                return true
            }
            notifyToast("info", "Pair with a device or connect a browser via QR first")
            return false
        }
        sendItemsToHost(sess.peer_host, sess.peer_port, sess.peer_name, items, sess.peer_id, message)
        return true
    }

    fun sendItemsToHost(
        host: String,
        port: Int,
        peerName: String,
        items: List<QueuedSendItem>,
        peerId: String = "",
        message: String = "",
    ) {
        workerPool.execute {
            try {
                val (manifest, totalBytes) = storage.toJobManifest(items)
                if (manifest.isEmpty()) {
                    notifyToast("error", "No readable files in selection")
                    return@execute
                }
                val tid = UUID.randomUUID().toString()
                val sess = findSessionFor(host, port, peerId)
                val cfg = configStore.snapshot()
                val encrypt = cfg.encrypt_transfers && (sess?.encrypted == true)
                val job = TransferJob(
                    transfer_id = tid,
                    direction = "outgoing",
                    kind = "push",
                    transport = "lan",
                    peer_id = peerId.ifBlank { sess?.peer_id.orEmpty() },
                    peer_name = peerName.ifBlank { host },
                    peer_host = host,
                    peer_port = port,
                    session_id = sess?.session_id.orEmpty(),
                    encrypted = encrypt,
                    message = message,
                    file_count = manifest.size,
                    total_bytes = totalBytes,
                    status = "waiting",
                    current_file = "Starting…",
                    files = manifest.toMutableList(),
                )
                jobStore.put(job, forceFlush = true)
                removeQueuedItems(items.map { it.id }.toSet())
                launchPushWorker(job, sess)
            } catch (e: Exception) {
                notifyToast("error", e.message ?: "Failed starting transfer")
            }
        }
    }

    private fun launchPushWorker(job: TransferJob, session: PairedSession?) {
        val tid = job.transfer_id
        val cFlag = AtomicBoolean(false)
        val pFlag = AtomicBoolean(false)
        cancelFlags[tid] = cFlag
        pauseFlags[tid] = pFlag
        val cfg = configStore.snapshot()
        workerPool.execute {
            protocol.sendManifestHttp(
                jobStore = jobStore,
                transferId = tid,
                host = job.peer_host,
                port = job.peer_port,
                peerName = job.peer_name,
                manifest = job.files,
                totalBytes = job.total_bytes,
                selfInfo = getPublicInfo(),
                cancelFlag = cFlag,
                pauseFlag = pFlag,
                openStream = { entry -> storage.openJobInputStream(entry) },
                computeSha = { entry, cf -> storage.computeSha256(entry, cf) },
                onEvent = ::handleTransferCallbackEvent,
                verifyChecksum = cfg.verify_checksum,
                pin = if (cfg.require_pin) cfg.pin_code else "",
                session = session,
                message = job.message,
                parallel = cfg.parallel_transfers,
                resumeRemoteTid = job.remote_tid,
                encrypt = cfg.encrypt_transfers,
            )
        }
    }

    fun copyFromRemoteShare(
        host: String,
        port: Int,
        peerName: String,
        shareId: String,
        subpath: String,
        shareName: String,
        destDir: String = "",
    ) {
        val cfg = configStore.snapshot()
        val targetDir = File(destDir.ifBlank { cfg.receive_dir }).apply { mkdirs() }
        lastReceiveDir = targetDir.absolutePath
        val tid = UUID.randomUUID().toString()
        val sess = findSessionFor(host, port)
        val job = TransferJob(
            transfer_id = tid,
            direction = "incoming",
            kind = "pull",
            transport = "lan",
            peer_id = sess?.peer_id.orEmpty(),
            peer_name = peerName.ifBlank { host },
            peer_host = host,
            peer_port = port,
            session_id = sess?.session_id.orEmpty(),
            share_id = shareId,
            subpath = subpath,
            share_name = shareName,
            dest_dir = targetDir.absolutePath,
            conflict_policy = cfg.conflict_policy,
            status = "scanning",
            current_file = "Listing remote files…",
        )
        jobStore.put(job, forceFlush = true)
        launchPullWorker(job, sess, resume = false)
        notifyToast("info", "Copying $shareName from $peerName…")
    }

    private fun launchPullWorker(job: TransferJob, session: PairedSession?, resume: Boolean) {
        val tid = job.transfer_id
        val cFlag = AtomicBoolean(false)
        val pFlag = AtomicBoolean(false)
        cancelFlags[tid] = cFlag
        pauseFlags[tid] = pFlag
        val cfg = configStore.snapshot()
        workerPool.execute {
            protocol.pullRemoteShare(
                jobStore = jobStore,
                transferId = tid,
                host = job.peer_host,
                port = job.peer_port,
                peerName = job.peer_name,
                shareId = job.share_id,
                subpath = job.subpath,
                shareName = job.share_name,
                destDir = File(job.dest_dir),
                conflictPolicy = job.conflict_policy,
                parallel = cfg.parallel_transfers,
                pin = if (cfg.require_pin) cfg.pin_code else "",
                session = session,
                cancelFlag = cFlag,
                pauseFlag = pFlag,
                onEvent = ::handleTransferCallbackEvent,
                resumeFiles = if (resume) job.files.toList() else null,
            )
        }
    }

    override fun pauseTransfer(transferId: String, remoteInitiated: Boolean): Boolean {
        pauseFlags[transferId]?.set(true)
        activeTransfersMap.remove(transferId)
        val updated = jobStore.update(transferId, forceFlush = true) {
            it.status = "paused"
            it.speed = 0.0
            it.eta = 0.0
            it.error = if (remoteInitiated) "Paused by remote peer" else "Paused — tap Resume to continue"
        }
        refreshTransferFlows()
        return updated != null
    }

    fun pauseAllTransfers(): Int {
        var count = 0
        for (tid in activeTransfersMap.keys.toList()) {
            if (pauseTransfer(tid, false)) count++
        }
        return count
    }

    fun resumeTransfer(transferId: String) {
        val job = jobStore.get(transferId) ?: throw IllegalStateException("Transfer not found")
        if (!job.isResumable) throw IllegalStateException("Transfer is ${job.status}")
        val sess = if (job.session_id.isNotBlank()) sessionStore.get(job.session_id)
        else findSessionFor(job.peer_host, job.peer_port, job.peer_id)
        jobStore.update(transferId, forceFlush = true) {
            it.status = "waiting"
            it.error = ""
        }
        refreshTransferFlows()
        if (job.kind == "pull") launchPullWorker(job, sess, resume = true)
        else launchPushWorker(job, sess)
    }

    fun resumeAllTransfers(): Int {
        var startedCount = 0
        for (job in jobStore.listResumable()) {
            try {
                resumeTransfer(job.transfer_id)
                startedCount++
            } catch (_: Exception) {
            }
        }
        return startedCount
    }

    override fun resumeIncomingTransfer(transferId: String): Map<String, Any?> {
        val rt = getOrRestoreIncomingSession(transferId)
            ?: return mapOf("ok" to false, "error" to "Transfer session not found")
        if (rt.cancelFlag.get()) return mapOf("ok" to false, "error" to "Transfer was cancelled")
        rt.pauseFlag.set(false)
        val job = jobStore.update(transferId, forceFlush = true) {
            it.status = "active"
            it.error = ""
        }
        if (job != null) emitJobStart(job)
        return mapOf("ok" to true, "transfer_id" to transferId)
    }

    override fun cancelTransfer(transferId: String, deleteParts: Boolean): Boolean {
        val inboxItem = webInboxStore.removeByTransferId(transferId)
        if (inboxItem != null) {
            publishWebEvent(
                "inbox_updated",
                mapOf(
                    "target_ip" to inboxItem.target_ip,
                    "target_client_id" to inboxItem.target_client_id,
                    "item_id" to inboxItem.id,
                    "action" to "cancelled",
                ),
                inboxItem.target_ip,
                inboxItem.target_client_id,
            )
            finishTransferUi(transferId, "cancelled", 0L, inboxItem.total_bytes, 0, "", 0.0, 0.0, "Cancelled")
            return true
        }
        val cFlag = cancelFlags[transferId]
        cFlag?.set(true)
        incomingSessions.remove(transferId)
        pauseFlags.remove(transferId)
        val job = jobStore.remove(transferId)
        if (deleteParts && job != null && job.direction == "incoming" && job.dest_dir.isNotBlank()) {
            val base = File(job.dest_dir)
            for (f in job.files) {
                try {
                    val safe = PathUtils.sanitizeRelpath(f.rel_path)
                    var t = base
                    for (seg in safe.split('/')) t = File(t, seg)
                    File(t.parentFile, "${t.name}.copyfi.part").delete()
                } catch (_: Exception) {
                }
            }
        }
        if (job?.transport == "web") clearWebClientTransfer(job.peer_host)
        if (cFlag != null || job != null) {
            finishTransferUi(transferId, "cancelled", job?.bytes_done ?: 0L, job?.total_bytes ?: 0L, job?.files_done ?: 0, job?.dest_dir.orEmpty(), 0.0, 0.0, "Cancelled")
            return true
        }
        return false
    }

    private fun emitJobStart(job: TransferJob) {
        activeTransfersMap[job.transfer_id] = job.copy()
        refreshTransferFlows()
    }

    private fun updateActiveTransferUi(tid: String, mutator: (TransferJob) -> Unit) {
        val cur = activeTransfersMap[tid] ?: return
        val copy = cur.copy()
        mutator(copy)
        activeTransfersMap[tid] = copy
        _activeTransfers.value = activeTransfersMap.values.sortedByDescending { it.updated_at }
    }

    private fun finishTransferUi(
        transferId: String,
        status: String,
        bytesDone: Long,
        totalBytes: Long,
        filesDone: Int,
        destDir: String,
        elapsed: Double,
        speed: Double,
        error: String = "",
    ) {
        val prev = activeTransfersMap.remove(transferId)
        cancelFlags.remove(transferId)
        pauseFlags.remove(transferId)
        val job = jobStore.remove(transferId)
        val rec = TransferHistoryItem(
            transfer_id = transferId,
            direction = prev?.direction ?: job?.direction ?: "outgoing",
            kind = prev?.kind ?: job?.kind ?: "push",
            transport = prev?.transport ?: job?.transport ?: "lan",
            peer_name = prev?.peer_name ?: job?.peer_name ?: "Peer",
            peer_host = prev?.peer_host ?: job?.peer_host.orEmpty(),
            dest_dir = destDir.ifBlank { prev?.dest_dir ?: job?.dest_dir.orEmpty() },
            file_count = prev?.file_count ?: job?.file_count ?: filesDone,
            files_done = filesDone,
            bytes_done = bytesDone,
            total_bytes = totalBytes,
            elapsed = elapsed,
            speed = speed,
            status = status,
            error = error,
            encrypted = prev?.encrypted ?: job?.encrypted ?: false,
            finished_at = System.currentTimeMillis() / 1000.0,
        )
        historyStore.add(rec)
        _history.value = historyStore.list()
        refreshTransferFlows()
        if (status == "completed") {
            val prevSessionId = prev?.session_id ?: job?.session_id.orEmpty()
            val prevPeerId = prev?.peer_id ?: job?.peer_id.orEmpty()
            val prevPeerPort = prev?.peer_port ?: job?.peer_port ?: 0
            val disconnected = autoDisconnectAfterSuccess(rec, prevSessionId, prevPeerId, prevPeerPort)
            val dir = if (rec.direction == "incoming") "Received" else "Sent"
            val msg = "$dir ${rec.file_count} item(s) (${PathUtils.formatBytes(rec.bytes_done)})" +
                if (disconnected) " · Disconnected" else ""
            notifyToast("success", msg)
            postAlertNotification("CopyFi Transfer Complete", msg)
        } else if (status == "failed") {
            val msg = "Transfer failed: ${error.ifBlank { "Unknown error" }}"
            notifyToast("error", msg)
        }
    }

    private fun autoDisconnectAfterSuccess(
        rec: TransferHistoryItem,
        sessionId: String,
        peerId: String,
        peerPort: Int,
    ): Boolean {
        val hasOtherActive = activeTransfersMap.values.any { t ->
            (sessionId.isNotBlank() && t.session_id == sessionId) ||
                (peerId.isNotBlank() && t.peer_id == peerId) ||
                (rec.peer_host.isNotBlank() && t.peer_host == rec.peer_host)
        }
        if (hasOtherActive) return false

        if (rec.transport == "web") {
            if (rec.peer_host.isNotBlank() && webClientsMap.containsKey(rec.peer_host)) {
                disconnectWebClient(rec.peer_host)
                return true
            }
            return false
        }

        val matchingSessions = sessionStore.listAll().filter { s ->
            (sessionId.isNotBlank() && s.session_id == sessionId) ||
                (peerId.isNotBlank() && s.peer_id == peerId) ||
                (rec.peer_host.isNotBlank() && s.peer_host == rec.peer_host && (peerPort <= 0 || s.peer_port == peerPort))
        }
        if (matchingSessions.isEmpty()) return false
        for (sess in matchingSessions) {
            unpairSession(sess.session_id, silent = true)
        }
        return true
    }

    private fun handleTransferCallbackEvent(ev: TransferProtocolClient.TransferCallbackEvent) {
        when (ev) {
            is TransferProtocolClient.TransferCallbackEvent.Start -> {
                val p = ev.payload
                val tid = p["transfer_id"]?.toString() ?: return
                val stored = jobStore.get(tid)
                val job = (stored ?: TransferJob(transfer_id = tid)).copy(
                    direction = p["direction"]?.toString() ?: stored?.direction ?: "outgoing",
                    kind = p["kind"]?.toString() ?: stored?.kind ?: "push",
                    transport = p["transport"]?.toString() ?: stored?.transport ?: "lan",
                    peer_name = p["peer_name"]?.toString() ?: stored?.peer_name ?: "Peer",
                    peer_host = p["peer_host"]?.toString() ?: stored?.peer_host.orEmpty(),
                    peer_port = (p["peer_port"] as? Number)?.toInt() ?: stored?.peer_port ?: 38526,
                    dest_dir = p["dest_dir"]?.toString() ?: stored?.dest_dir.orEmpty(),
                    file_count = (p["file_count"] as? Number)?.toInt() ?: stored?.file_count ?: 0,
                    total_bytes = (p["total_bytes"] as? Number)?.toLong() ?: stored?.total_bytes ?: 0L,
                    bytes_done = (p["bytes_done"] as? Number)?.toLong() ?: stored?.bytes_done ?: 0L,
                    encrypted = (p["encrypted"] as? Boolean) ?: stored?.encrypted ?: false,
                    status = p["status"]?.toString() ?: "active",
                    current_file = p["current_file"]?.toString().orEmpty(),
                )
                activeTransfersMap[tid] = job
                refreshTransferFlows()
            }
            is TransferProtocolClient.TransferCallbackEvent.Progress -> {
                val p = ev.payload
                val tid = p["transfer_id"]?.toString() ?: return
                updateActiveTransferUi(tid) { j ->
                    j.status = p["status"]?.toString() ?: "active"
                    j.current_file = p["current_file"]?.toString().orEmpty()
                    j.files_done = (p["files_done"] as? Number)?.toInt() ?: j.files_done
                    j.file_count = (p["file_count"] as? Number)?.toInt() ?: j.file_count
                    j.bytes_done = (p["bytes_done"] as? Number)?.toLong() ?: j.bytes_done
                    j.total_bytes = (p["total_bytes"] as? Number)?.toLong() ?: j.total_bytes
                    j.speed = (p["speed"] as? Number)?.toDouble() ?: j.speed
                    j.eta = (p["eta"] as? Number)?.toDouble() ?: j.eta
                }
            }
            is TransferProtocolClient.TransferCallbackEvent.Paused -> {
                val p = ev.payload
                val tid = p["transfer_id"]?.toString() ?: return
                activeTransfersMap.remove(tid)
                cancelFlags.remove(tid)
                pauseFlags.remove(tid)
                jobStore.update(tid, forceFlush = true) { j ->
                    j.status = p["status"]?.toString() ?: "paused"
                    p["remote_tid"]?.toString()?.takeIf { it.isNotBlank() }?.let { j.remote_tid = it }
                    j.speed = 0.0
                    j.eta = 0.0
                    j.error = p["error"]?.toString() ?: "Paused"
                }
                refreshTransferFlows()
            }
            is TransferProtocolClient.TransferCallbackEvent.Done -> {
                val p = ev.payload
                val tid = p["transfer_id"]?.toString() ?: return
                finishTransferUi(
                    transferId = tid,
                    status = p["status"]?.toString() ?: "completed",
                    bytesDone = (p["bytes_done"] as? Number)?.toLong() ?: 0L,
                    totalBytes = (p["total_bytes"] as? Number)?.toLong() ?: 0L,
                    filesDone = (p["files_done"] as? Number)?.toInt() ?: 0,
                    destDir = p["dest_dir"]?.toString().orEmpty(),
                    elapsed = (p["elapsed"] as? Number)?.toDouble() ?: 0.0,
                    speed = (p["speed"] as? Number)?.toDouble() ?: 0.0,
                    error = p["error"]?.toString().orEmpty(),
                )
            }
        }
    }

    private fun refreshTransferFlows() {
        _activeTransfers.value = activeTransfersMap.values.sortedByDescending { it.updated_at }
        _resumableTransfers.value = jobStore.listResumable()
    }

    fun clearHistory() {
        historyStore.clear()
        _history.value = emptyList()
    }

    // ------------------------------------------------------------------
    // Web Drop Outbound Inbox (Phone -> Connected Browser)
    // ------------------------------------------------------------------

    fun sendItemsToWebClient(
        items: List<QueuedSendItem>,
        targetIp: String = "*",
        targetClientId: String = "",
        targetName: String = "",
        message: String = "",
    ) {
        val label = targetName.ifBlank { if (targetIp == "*") "All Connected Browsers" else targetIp }
        val itemId = SecurityCrypto.randomHex(8)
        val tid = UUID.randomUUID().toString()
        val now = System.currentTimeMillis() / 1000.0
        workerPool.execute {
            val (manifest, totalBytes) = storage.toJobManifest(items)
            if (manifest.isEmpty()) {
                notifyToast("error", "No readable files selected")
                return@execute
            }
            val files = manifest.map {
                WebInboxFile(it.rel_path, it.name, it.abs_path, it.content_uri, it.size)
            }
            val item = WebInboxItem(
                id = itemId,
                transfer_id = tid,
                kind = "files",
                sender_name = configStore.snapshot().device_name,
                target_ip = targetIp,
                target_client_id = targetClientId,
                target_name = label,
                message = message.take(500),
                created_at = now,
                expires_at = now + 86400.0,
                status = "pending",
                files = files,
                file_count = files.size,
                total_bytes = totalBytes,
            )
            webInboxStore.put(item)
            webInboxTransferMap[tid] = itemId
            removeQueuedItems(items.map { it.id }.toSet())
            publishWebEvent(
                "inbox_item",
                mapOf("target_ip" to targetIp, "target_client_id" to targetClientId, "item" to serializeWebInboxItem(item)),
                targetIp,
                targetClientId,
            )
            val safeLabel = if (label.matches(Regex("""^\d{1,3}(\.\d{1,3}){3}$"""))) "Browser" else label
            notifyToast("success", "Ready for $safeLabel: ${files.size} item(s)")
        }
    }

    fun sendClipboardToWebClients(text: String, targetIp: String = "*", targetClientId: String = "") {
        val clean = text.trim()
        if (clean.isEmpty()) return
        val now = System.currentTimeMillis() / 1000.0
        val item = WebInboxItem(
            id = SecurityCrypto.randomHex(8),
            kind = "text",
            sender_name = configStore.snapshot().device_name,
            target_ip = targetIp,
            target_client_id = targetClientId,
            target_name = if (targetIp == "*") "All Connected Browsers" else targetIp,
            text = clean.take(500_000),
            created_at = now,
            expires_at = now + 86400.0,
            status = "pending",
        )
        webInboxStore.put(item)
        publishWebEvent(
            "inbox_item",
            mapOf("target_ip" to targetIp, "target_client_id" to targetClientId, "item" to serializeWebInboxItem(item)),
            targetIp,
            targetClientId,
        )
        notifyToast("success", "Sent text/link to Web Drop browser(s)")
    }

    private fun serializeWebInboxItem(item: WebInboxItem): Map<String, Any?> {
        if (item.kind == "text") {
            return mapOf(
                "id" to item.id,
                "kind" to "text",
                "sender_name" to item.sender_name,
                "target_ip" to item.target_ip,
                "target_name" to item.target_name,
                "text" to item.text,
                "created_at" to item.created_at,
                "status" to item.status,
            )
        }
        val publicFiles = item.files.take(5000).map {
            mapOf("rel_path" to it.rel_path, "name" to it.name, "size" to it.size, "downloaded" to (it.rel_path in item.downloaded_files))
        }
        val groups = buildOfferGroups(item.files.map { mapOf("rel_path" to it.rel_path, "name" to it.name, "size" to it.size) })
            .map { g -> mapOf("root" to g.root, "is_dir" to g.isDir, "file_count" to g.fileCount, "total_bytes" to g.totalBytes) }
        return mapOf(
            "id" to item.id,
            "transfer_id" to item.transfer_id,
            "kind" to "files",
            "sender_name" to item.sender_name,
            "target_ip" to item.target_ip,
            "target_name" to item.target_name,
            "message" to item.message,
            "created_at" to item.created_at,
            "status" to item.status,
            "file_count" to item.file_count,
            "total_bytes" to item.total_bytes,
            "bytes_done" to item.bytes_done,
            "files_downloaded" to item.downloaded_files.size,
            "groups" to groups,
            "files" to publicFiles,
            "files_truncated" to (item.files.size > 5000),
        )
    }

    override fun listWebInboxForClient(clientIp: String, clientId: String): List<Map<String, Any?>> =
        webInboxStore.listForClient(clientIp, clientId).map { serializeWebInboxItem(it) }

    override fun getWebInboxItem(itemId: String, clientIp: String, clientId: String): WebInboxItem? {
        val it = webInboxStore.get(itemId) ?: return null
        if (!webInboxStore.matches(it, clientIp, clientId)) return null
        if (it.status in setOf("cancelled", "declined")) return null
        return it
    }

    override fun resolveWebInboxFile(item: WebInboxItem, relPath: String): ResolvedShareFile? {
        val matched = item.files.firstOrNull { it.rel_path == relPath } ?: return null
        return if (matched.abs_path.isNotBlank()) {
            val f = File(matched.abs_path)
            if (!f.exists() || !f.isFile) return null
            ResolvedShareFile(matched.name, f.length(), f.lastModified(), false, f) { FileInputStream(f) }
        } else if (matched.content_uri.isNotBlank()) {
            val u = Uri.parse(matched.content_uri)
            ResolvedShareFile(matched.name, matched.size, System.currentTimeMillis(), false, null) {
                context.contentResolver.openInputStream(u)
                    ?: throw IllegalStateException("Cannot open $u")
            }
        } else null
    }

    override fun buildWebInboxZipSources(item: WebInboxItem, subPrefix: String): Pair<String, List<ZipStoredStream.ZipSourceEntry>> {
        val selected = if (subPrefix.isNotEmpty()) {
            item.files.filter { it.rel_path.startsWith("$subPrefix/") || it.rel_path == subPrefix }
        } else item.files
        val baseName = PathUtils.sanitizeFilename(
            if (subPrefix.isNotEmpty()) subPrefix.substringAfterLast('/')
            else "CopyFi_${item.sender_name}",
            "CopyFi_Files",
        )
        val entries = selected.take(CopyFiConstants.MAX_ZIP_FILES).mapNotNull { f ->
            val arc = if (subPrefix.isNotEmpty() && f.rel_path.startsWith("$subPrefix/")) {
                "$baseName/${f.rel_path.substring(subPrefix.length + 1)}"
            } else {
                "$baseName/${f.rel_path}"
            }
            if (f.abs_path.isNotBlank()) {
                val file = File(f.abs_path)
                if (!file.exists()) null
                else ZipStoredStream.ZipSourceEntry(arc, file.length(), file.lastModified()) { FileInputStream(file) }
            } else if (f.content_uri.isNotBlank()) {
                val u = Uri.parse(f.content_uri)
                ZipStoredStream.ZipSourceEntry(arc, f.size, System.currentTimeMillis()) {
                    context.contentResolver.openInputStream(u)
                        ?: throw IllegalStateException("Cannot open $u")
                }
            } else null
        }
        return "$baseName.zip" to entries
    }

    override fun recordWebInboxProgress(
        itemId: String,
        bytesDelta: Long,
        currentFile: String,
        fileCompletedRel: String,
        zipCompleted: Boolean,
        clientIp: String,
    ) {
        val item = webInboxStore.get(itemId) ?: return
        if (item.status == "pending") item.status = "downloading"
        if (bytesDelta > 0L) {
            item.bytes_done = if (item.total_bytes > 0L) minOf(item.total_bytes, item.bytes_done + bytesDelta) else item.bytes_done + bytesDelta
        }
        if (fileCompletedRel.isNotEmpty()) item.downloaded_files.add(fileCompletedRel)
        if (zipCompleted) {
            item.files.forEach { item.downloaded_files.add(it.rel_path) }
            item.bytes_done = item.total_bytes
        }
        val allDone = zipCompleted || item.downloaded_files.size >= item.file_count
        if (allDone && item.status != "completed") {
            item.status = "completed"
            item.bytes_done = item.total_bytes
            webInboxStore.save()
            publishWebEvent(
                "inbox_updated",
                mapOf("target_ip" to item.target_ip, "target_client_id" to item.target_client_id, "item_id" to itemId, "action" to "completed", "item" to serializeWebInboxItem(item)),
                item.target_ip,
                item.target_client_id,
            )
            if (item.target_ip.isNotBlank() && item.target_ip != "*") {
                val otherActive = activeTransfersMap.values.any { it.transport == "web" && it.peer_host == item.target_ip }
                if (!otherActive && webClientsMap.containsKey(item.target_ip)) {
                    disconnectWebClient(item.target_ip)
                    notifyToast("success", "Sent ${item.file_count} item(s) · Disconnected")
                }
            }
        }
    }

    override fun decideWebInboxItem(itemId: String, action: String, clientIp: String, clientId: String): Map<String, Any?> {
        val item = webInboxStore.get(itemId) ?: return mapOf("ok" to false, "error" to "Inbox item not found")
        if (!webInboxStore.matches(item, clientIp, clientId)) return mapOf("ok" to false, "error" to "Not addressed to device")
        when (action.trim().lowercase()) {
            "accept" -> if (item.status == "pending") item.status = "accepted"
            "decline" -> item.status = "declined"
            "complete" -> {
                item.status = "completed"
                item.bytes_done = item.total_bytes
            }
            "dismiss" -> {
                if (clientId.isNotBlank()) item.dismissed_by.add(clientId)
                if (clientIp.isNotBlank()) item.dismissed_by.add(clientIp)
            }
            else -> return mapOf("ok" to false, "error" to "Unknown action")
        }
        webInboxStore.save()
        publishWebEvent(
            "inbox_updated",
            mapOf("target_ip" to item.target_ip, "target_client_id" to item.target_client_id, "item_id" to itemId, "action" to action, "item" to serializeWebInboxItem(item)),
            item.target_ip,
            item.target_client_id,
        )
        return mapOf("ok" to true, "action" to action)
    }

    // ------------------------------------------------------------------
    // Clipboard Sync
    // ------------------------------------------------------------------

    fun sendClipboardToActivePeer(text: String) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        val sess = getActiveSession()
        if (sess == null) {
            if (_webClients.value.isNotEmpty()) {
                sendClipboardToWebClients(clean)
            } else {
                notifyToast("info", "Pair with a device or connect Web Drop first")
            }
            return
        }
        workerPool.execute {
            try {
                protocol.sendClipboardHttp(sess.peer_host, sess.peer_port, clean, getPublicInfo(), session = sess)
                notifyToast("success", "Sent text to ${sess.peer_name}")
            } catch (e: Exception) {
                notifyToast("error", "Clipboard send failed: ${e.message}")
            }
        }
    }

    override fun receiveClipboard(text: String, senderName: String, senderHost: String, transport: String) {
        val entry = ClipboardEntry(
            id = SecurityCrypto.randomHex(4),
            text = text,
            sender_name = senderName,
            sender_host = senderHost,
            transport = transport,
            timestamp = System.currentTimeMillis() / 1000.0,
        )
        _clipboard.value = (listOf(entry) + _clipboard.value).take(50)
        notifyToast("info", "Text received from $senderName")
    }

    // ------------------------------------------------------------------
    // Local Shares Management & ServerBridge Delegation
    // ------------------------------------------------------------------

    fun addShareFolderPath(path: String, name: String = "", access: String = "read") {
        val cleanAcc = if (access in setOf("read", "read_write", "full")) access else "read"
        val isTree = path.startsWith("content://")
        val resolvedName = name.ifBlank {
            if (isTree) storage.describeTreeUriDisplay(Uri.parse(path)) else File(path).name.ifBlank { "Storage" }
        }
        configStore.update { cfg ->
            val existing = cfg.shares.firstOrNull { it.path.equals(path, ignoreCase = true) }
            val updated = if (existing != null) {
                cfg.shares.map {
                    if (it.id == existing.id) it.copy(enabled = true, access = cleanAcc, allow_upload = cleanAcc in setOf("read_write", "full")) else it
                }
            } else {
                val isFile = !isTree && File(path).isFile
                val item = ShareConfigItem(
                    id = SecurityCrypto.randomHex(6),
                    name = resolvedName.take(80),
                    path = path,
                    kind = if (isFile) "file" else "folder",
                    access = if (isFile) "read" else cleanAcc,
                    allow_upload = !isFile && cleanAcc in setOf("read_write", "full"),
                    enabled = true,
                    created_at = System.currentTimeMillis() / 1000.0,
                )
                cfg.shares + item
            }
            cfg.copy(shares = updated)
        }
        onSharesChanged()
        notifyToast("success", "Shared $resolvedName")
    }

    fun updateShareAccess(shareId: String, access: String) {
        val clean = if (access in setOf("read", "read_write", "full")) access else "read"
        configStore.update { cfg ->
            cfg.copy(
                shares = cfg.shares.map {
                    if (it.id == shareId && it.kind != "file") {
                        it.copy(access = clean, allow_upload = clean in setOf("read_write", "full"))
                    } else it
                },
            )
        }
        onSharesChanged()
    }

    fun removeShare(shareId: String) {
        configStore.update { cfg ->
            cfg.copy(shares = cfg.shares.filterNot { it.id == shareId })
        }
        onSharesChanged()
    }

    private fun onSharesChanged() {
        sharesRev.incrementAndGet()
        _config.value = configStore.snapshot()
        publishWebEvent("shares_updated", mapOf("target_ip" to "*", "target_client_id" to "", "shares_rev" to sharesRev.get()))
        discovery.announceNow()
    }

    override fun getPublicShares(): List<com.example.copyfi.model.RemoteShareSummary> {
        val vols = PathUtils.listStorageVolumes(context)
        return configStore.snapshot().shares
            .filter { it.enabled && storage.shareExists(it) }
            .map { s ->
                val slug = s.name.replace(Regex("""[<>:"/\\|?*]"""), "_").trim().ifBlank { s.id }
                val acc = s.access.ifBlank { if (s.allow_upload) "read_write" else "read" }
                val vol = vols.firstOrNull { it.path.equals(s.path, ignoreCase = true) }
                if (vol != null) {
                    com.example.copyfi.model.RemoteShareSummary(
                        id = s.id,
                        name = s.name,
                        slug = slug,
                        kind = "drive",
                        access = acc,
                        allow_upload = acc in setOf("read_write", "full"),
                        allow_delete = acc == "full",
                        size = vol.totalBytes,
                        total = vol.totalBytes,
                        used = vol.usedBytes,
                        free = vol.freeBytes,
                        used_pct = vol.usedPct.toDouble(),
                        has_usage = vol.totalBytes > 0L,
                        file_system = vol.fileSystem,
                        drive_type = if (vol.isRemovable) "Removable" else "Android Storage",
                    )
                } else {
                    com.example.copyfi.model.RemoteShareSummary(
                        id = s.id,
                        name = s.name,
                        slug = slug,
                        kind = s.kind,
                        access = acc,
                        allow_upload = acc in setOf("read_write", "full"),
                        allow_delete = acc == "full",
                        file_system = if (s.kind == "file") "File" else "Folder",
                        drive_type = if (s.kind == "file") "File" else "Folder",
                    )
                }
            }
    }

    override fun getShareByIdOrSlug(key: String): ShareConfigItem? {
        val kl = key.lowercase()
        return configStore.snapshot().shares.firstOrNull { s ->
            if (!s.enabled) return@firstOrNull false
            val slug = s.name.replace(Regex("""[<>:"/\\|?*]"""), "_").trim()
            s.id.lowercase() == kl || s.name.lowercase() == kl || slug.lowercase() == kl
        }
    }

    override fun listShareDirectory(share: ShareConfigItem, subpath: String): ShareListResult? =
        storage.listShareDirectory(share, subpath)

    override fun walkShare(share: ShareConfigItem, subpath: String): ShareWalkResult? =
        storage.walkShare(share, subpath)

    override fun resolveShareFile(share: ShareConfigItem, subpath: String): ResolvedShareFile? =
        storage.resolveShareFile(share, subpath)

    override fun buildShareZipSources(share: ShareConfigItem, subpath: String): Pair<String, List<ZipStoredStream.ZipSourceEntry>> =
        storage.buildShareZipSources(share, subpath)

    override fun handleShareUploadStream(share: ShareConfigItem, folderSubpath: String, relOrName: String, contentLen: Long, input: InputStream): Map<String, Any?> {
        val res = storage.handleShareUploadStream(share, folderSubpath, relOrName, contentLen, input)
        if (res["ok"] == true) notifyToast("success", "Uploaded to ${share.name}: ${res["saved_as"]}")
        return res
    }

    override fun handleShareMkdir(share: ShareConfigItem, parentPath: String, name: String): Map<String, Any?> =
        storage.handleShareMkdir(share, parentPath, name)

    override fun handleShareRename(share: ShareConfigItem, itemPath: String, newName: String): Map<String, Any?> =
        storage.handleShareRename(share, itemPath, newName)

    override fun handleShareDelete(share: ShareConfigItem, itemPath: String): Map<String, Any?> =
        storage.handleShareDelete(share, itemPath)

    override fun handleSharePutDav(share: ShareConfigItem, subpath: String, contentLen: Long, input: InputStream): Int =
        storage.handleSharePutDav(share, subpath, contentLen, input)

    override fun handleShareMkcolDav(share: ShareConfigItem, subpath: String): Int =
        storage.handleShareMkcolDav(share, subpath)

    override fun handleShareDeleteDav(share: ShareConfigItem, subpath: String): Int =
        storage.handleShareDeleteDav(share, subpath)

    override fun handleShareMoveCopyDav(share: ShareConfigItem, srcSubpath: String, dstShare: ShareConfigItem, dstSubpath: String, isMove: Boolean): Int =
        storage.handleShareMoveCopyDav(share, srcSubpath, dstShare, dstSubpath, isMove)

    override fun listDavRootItems(): List<Triple<String, String, ResolvedShareFile>> {
        return configStore.snapshot().shares
            .filter { it.enabled && storage.shareExists(it) }
            .mapNotNull { s ->
                val resolved = storage.resolveShareFile(s, "") ?: return@mapNotNull null
                val slug = s.name.replace(Regex("""[<>:"/\\|?*]"""), "_").trim().ifBlank { s.id }
                Triple(slug, s.name, resolved)
            }
    }

    // ------------------------------------------------------------------
    // Remote Share Browser Client
    // ------------------------------------------------------------------

    fun loadRemoteShares(host: String, port: Int, peerName: String, silent: Boolean = false) {
        workerPool.execute {
            if (!silent) _remoteBrowser.value = _remoteBrowser.value.copy(loading = true, error = "")
            try {
                val sess = findSessionFor(host, port)
                val cfg = configStore.snapshot()
                val shares = protocol.listRemoteShares(host, port, pin = if (cfg.require_pin) cfg.pin_code else "", session = sess)
                val cur = _remoteBrowser.value
                val keepShare = cur.currentShareId.takeIf { id -> shares.any { it.id == id } }.orEmpty()
                _remoteBrowser.value = RemoteBrowserState(
                    host = host,
                    port = port,
                    peerName = peerName,
                    shares = shares,
                    currentShareId = keepShare,
                    currentShareName = if (keepShare.isNotEmpty()) cur.currentShareName else "",
                    currentPath = if (keepShare.isNotEmpty()) cur.currentPath else "",
                    entries = if (keepShare.isNotEmpty()) cur.entries else emptyList(),
                    loading = false,
                    error = "",
                )
            } catch (e: Exception) {
                if (!silent) {
                    _remoteBrowser.value = _remoteBrowser.value.copy(
                        host = host,
                        port = port,
                        peerName = peerName,
                        loading = false,
                        error = e.message ?: "Unable to load shares",
                    )
                }
            }
        }
    }

    fun openRemoteFolder(shareId: String, shareName: String, subpath: String = "") {
        val cur = _remoteBrowser.value
        if (cur.host.isBlank()) return
        workerPool.execute {
            _remoteBrowser.value = cur.copy(loading = true, error = "")
            try {
                val sess = findSessionFor(cur.host, cur.port)
                val cfg = configStore.snapshot()
                val res = protocol.browseRemoteShare(cur.host, cur.port, shareId, subpath, pin = if (cfg.require_pin) cfg.pin_code else "", session = sess)
                _remoteBrowser.value = _remoteBrowser.value.copy(
                    currentShareId = shareId,
                    currentShareName = shareName,
                    currentPath = res.path,
                    access = res.access,
                    allowUpload = res.allowUpload,
                    allowDelete = res.allowDelete,
                    entries = res.entries,
                    loading = false,
                    error = "",
                )
            } catch (e: Exception) {
                _remoteBrowser.value = _remoteBrowser.value.copy(loading = false, error = e.message ?: "Browse failed")
            }
        }
    }

    fun closeRemoteShareFolder() {
        _remoteBrowser.value = _remoteBrowser.value.copy(currentShareId = "", currentShareName = "", currentPath = "", entries = emptyList())
    }

    fun createRemoteFolder(name: String) {
        val cur = _remoteBrowser.value
        if (cur.host.isBlank() || cur.currentShareId.isBlank() || name.isBlank()) return
        workerPool.execute {
            try {
                val sess = findSessionFor(cur.host, cur.port)
                protocol.remoteShareMkdir(cur.host, cur.port, cur.currentShareId, cur.currentPath, name.trim(), session = sess)
                openRemoteFolder(cur.currentShareId, cur.currentShareName, cur.currentPath)
            } catch (e: Exception) {
                notifyToast("error", e.message ?: "Create folder failed")
            }
        }
    }

    fun deleteRemoteItem(itemPath: String) {
        val cur = _remoteBrowser.value
        if (cur.host.isBlank() || cur.currentShareId.isBlank()) return
        workerPool.execute {
            try {
                val sess = findSessionFor(cur.host, cur.port)
                protocol.remoteShareDelete(cur.host, cur.port, cur.currentShareId, itemPath, session = sess)
                openRemoteFolder(cur.currentShareId, cur.currentShareName, cur.currentPath)
            } catch (e: Exception) {
                notifyToast("error", e.message ?: "Delete failed")
            }
        }
    }

    fun uploadUrisToRemoteShare(uris: List<Uri>) {
        val cur = _remoteBrowser.value
        if (cur.host.isBlank() || cur.currentShareId.isBlank() || uris.isEmpty()) return
        workerPool.execute {
            try {
                val sess = findSessionFor(cur.host, cur.port)
                var count = 0
                for (uri in uris) {
                    val (name, size) = storage.queryUriNameAndSize(uri)
                    protocol.remoteShareUploadStream(
                        host = cur.host,
                        port = cur.port,
                        shareId = cur.currentShareId,
                        targetFolder = cur.currentPath,
                        fileName = PathUtils.sanitizeFilename(name, "upload.bin"),
                        size = size,
                        openStream = {
                            context.contentResolver.openInputStream(uri)
                                ?: throw IllegalStateException("Cannot open $uri")
                        },
                        session = sess,
                    )
                    count++
                }
                notifyToast("success", "Uploaded $count file(s) to ${cur.currentShareName}")
                openRemoteFolder(cur.currentShareId, cur.currentShareName, cur.currentPath)
            } catch (e: Exception) {
                notifyToast("error", e.message ?: "Upload failed")
            }
        }
    }

    // ------------------------------------------------------------------
    // Actions & Settings Updates
    // ------------------------------------------------------------------

    fun scanLan() {
        workerPool.execute {
            discovery.announceNow()
            val found = discovery.scanSubnet(_actualSharePort.value)
            if (found == 0 && pairedSessions.value.isEmpty() && webClients.value.isEmpty()) {
                notifyToast("info", "No devices found on this network yet")
            }
        }
    }

    fun refreshStorageVolumes() {
        _storageVolumes.value = PathUtils.listStorageVolumes(context)
    }

    fun updateSettings(transform: (AppConfig) -> AppConfig) {
        val old = configStore.snapshot()
        val updated = configStore.update(transform)
        _config.value = updated
        val oldPort = _actualSharePort.value
        if (updated.share_port != old.share_port) {
            val port = lanServer.start(updated.share_port)
            _actualSharePort.value = if (port > 0) port else updated.share_port
            _serverError.value = lanServer.lastError
        }
        if (updated.discovery_port != old.discovery_port) {
            discovery.updatePort(updated.discovery_port)
        } else {
            discovery.announceNow()
        }
        if (updated.mdns_enabled != old.mdns_enabled || updated.device_name != old.device_name || _actualSharePort.value != oldPort) {
            if (updated.mdns_enabled) mdns.start(updated.device_name, _actualSharePort.value)
            else mdns.stop()
        }
        refreshQrState(forceRotate = false)
        notifyToast("success", "Settings saved")
    }

    fun addLog(level: String, message: String) {
        val entry = LogEntry(System.currentTimeMillis() / 1000.0, level, message)
        _logs.value = (listOf(entry) + _logs.value).take(CopyFiConstants.MAX_LOGS)
    }

    fun clearLogs() {
        _logs.value = emptyList()
    }

    fun notifyToast(level: String, message: String) {
        addLog(level, message)
        _toasts.tryEmit(level to message)
    }

    private fun postAlertNotification(title: String, body: String) {
        if (!configStore.snapshot().desktop_notifications) return
        try {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val intent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val pi = PendingIntent.getActivity(
                context,
                101,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val notif = NotificationCompat.Builder(context, CopyFiForegroundService.CHANNEL_ALERTS)
                .setSmallIcon(R.drawable.ic_launcher_foreground)
                .setContentTitle(title)
                .setContentText(body)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true)
                .setContentIntent(pi)
                .build()
            nm.notify((System.currentTimeMillis() % 10000).toInt() + 40000, notif)
        } catch (_: Exception) {
        }
    }

    private fun parseUserAgentDevice(ua: String): String {
        val low = ua.lowercase()
        return when {
            "android" in low -> "Android Phone"
            "iphone" in low -> "iPhone"
            "ipad" in low -> "iPad"
            "macintosh" in low || "mac os x" in low -> "Mac Browser"
            "windows" in low -> "Windows Browser"
            "linux" in low -> "Linux Browser"
            else -> "Web Browser"
        }
    }
}
