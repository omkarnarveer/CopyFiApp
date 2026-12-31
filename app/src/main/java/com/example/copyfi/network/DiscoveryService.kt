package com.example.copyfi.network

import com.example.copyfi.CopyFiConstants
import com.example.copyfi.model.PeerDevice
import com.example.copyfi.model.PublicPeerInfo
import com.example.copyfi.store.AtomicJson
import com.example.copyfi.util.PathUtils
import org.json.JSONObject
import java.net.DatagramPacket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URL
import java.net.HttpURLConnection
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

class DiscoveryService(
    private val getSelfInfo: () -> PublicPeerInfo,
    @Volatile var discoveryPort: Int = CopyFiConstants.DEFAULT_DISCOVERY_PORT,
    private val onPeersChanged: (List<PeerDevice>) -> Unit,
    private val onPeerSharesChanged: (PeerDevice) -> Unit,
    private val onScanStateChanged: (scanning: Boolean, subnet: String, lastScanTs: Double) -> Unit,
) {
    companion object {
        const val PEER_TTL_SECONDS = 18.0
        const val ANNOUNCE_INTERVAL_MS = 3500L
    }

    private val peers = ConcurrentHashMap<String, PeerDevice>()
    private val running = AtomicBoolean(false)
    private val scanning = AtomicBoolean(false)

    @Volatile
    private var runToken: AtomicBoolean = AtomicBoolean(false)
    private val workerThreads = java.util.concurrent.CopyOnWriteArrayList<Thread>()

    @Volatile
    private var sock: MulticastSocket? = null

    @Volatile
    var status: String = "stopped"
        private set

    @Volatile
    var lastScanSubnet: String = ""
        private set

    @Volatile
    var lastScanTs: Double = 0.0
        private set

    private val executor = Executors.newCachedThreadPool { r ->
        Thread(r, "copyfi-disc").apply { isDaemon = true }
    }

    val isScanning: Boolean get() = scanning.get()

    fun start() {
        if (!running.compareAndSet(false, true)) return
        val token = AtomicBoolean(true)
        runToken = token
        workerThreads.clear()
        setupSocket()
        executor.execute {
            val t = Thread.currentThread()
            workerThreads.add(t)
            try { listenLoop(token) } finally { workerThreads.remove(t) }
        }
        executor.execute {
            val t = Thread.currentThread()
            workerThreads.add(t)
            try { announceLoop(token) } finally { workerThreads.remove(t) }
        }
        executor.execute {
            val t = Thread.currentThread()
            workerThreads.add(t)
            try { pruneLoop(token) } finally { workerThreads.remove(t) }
        }
        executor.execute {
            val t = Thread.currentThread()
            workerThreads.add(t)
            try {
                Thread.sleep(600)
                if (token.get()) scanSubnet()
            } catch (_: InterruptedException) {
            } finally {
                workerThreads.remove(t)
            }
        }
    }

    fun stop() {
        if (!running.compareAndSet(true, false)) return
        runToken.set(false)
        try {
            sendBeacon("bye", null)
        } catch (_: Exception) {
        }
        try {
            sock?.close()
        } catch (_: Exception) {
        }
        sock = null
        for (t in workerThreads) {
            try { t.interrupt() } catch (_: Exception) {}
        }
        workerThreads.clear()
        status = "stopped"
    }

    fun updatePort(newPort: Int) {
        if (newPort != discoveryPort && newPort in 1024..65535) {
            discoveryPort = newPort
            if (running.get()) {
                stop()
                start()
            }
        } else {
            announceNow()
        }
    }

    fun announceNow() {
        if (!running.get()) return
        executor.execute { sendBeacon("hello", null) }
    }

    fun listPeers(): List<PeerDevice> {
        return peers.values.sortedWith(compareBy({ it.device_name.lowercase() }, { it.host }))
    }

    fun getPeer(deviceId: String): PeerDevice? = peers[deviceId]

    fun removePeer(deviceId: String) {
        if (peers.remove(deviceId) != null) {
            onPeersChanged(listPeers())
        }
    }

    private fun setupSocket() {
        try {
            val ms = MulticastSocket(null).apply {
                reuseAddress = true
                broadcast = true
                soTimeout = 1000
                timeToLive = 2
            }
            try {
                ms.bind(InetSocketAddress(discoveryPort))
                status = "active"
            } catch (_: Exception) {
                ms.bind(InetSocketAddress(0))
                status = "listen-ephemeral"
            }
            val group = InetAddress.getByName(CopyFiConstants.MULTICAST_GROUP)
            try {
                ms.joinGroup(group)
            } catch (_: Exception) {
            }
            try {
                val ifaces = NetworkInterface.getNetworkInterfaces()
                while (ifaces != null && ifaces.hasMoreElements()) {
                    val nif = ifaces.nextElement()
                    if (!nif.isUp || nif.isLoopback || nif.isVirtual) continue
                    try {
                        ms.joinGroup(InetSocketAddress(group, discoveryPort), nif)
                    } catch (_: Exception) {
                    }
                }
            } catch (_: Exception) {
            }
            sock = ms
        } catch (_: Exception) {
            status = "error"
        }
    }

    private fun buildBeacon(type: String): ByteArray {
        val self = getSelfInfo()
        val obj = JSONObject().apply {
            put("magic", "COPYFI_DISC")
            put("proto", CopyFiConstants.PROTOCOL_VERSION)
            put("type", type)
            put("app", CopyFiConstants.APP_NAME)
            put("version", CopyFiConstants.APP_VERSION)
            put("device_id", self.device_id)
            put("device_name", self.device_name)
            put("avatar_color", self.avatar_color)
            put("host", self.host)
            put("share_port", self.share_port)
            put("os", self.os)
            put("shared_count", self.shared_count)
            put("shares_rev", self.shares_rev)
            put("require_pin", self.require_pin)
            put("require_handshake", self.require_handshake)
            put("enc_supported", self.enc_supported)
            put("bt_addr", self.bt_addr)
            put("bt_channel", self.bt_channel)
            put("ts", System.currentTimeMillis() / 1000.0)
        }
        return obj.toString().toByteArray(Charsets.UTF_8)
    }

    private fun sendBeacon(type: String, unicastIp: String?) {
        val s = sock ?: return
        val payload = buildBeacon(type)
        val targets = linkedSetOf<String>()
        if (!unicastIp.isNullOrBlank()) {
            targets.add(unicastIp)
        } else {
            targets.add(CopyFiConstants.MULTICAST_GROUP)
            targets.add("255.255.255.255")
            for (iface in PathUtils.listNetworkInterfaces()) {
                if (iface.broadcast.isNotBlank()) targets.add(iface.broadcast)
            }
        }
        for (host in targets) {
            try {
                val addr = InetAddress.getByName(host)
                val pkt = DatagramPacket(payload, payload.size, addr, discoveryPort)
                s.send(pkt)
            } catch (_: Exception) {
            }
        }
    }

    private fun listenLoop(token: AtomicBoolean) {
        val buf = ByteArray(8192)
        while (token.get()) {
            val s = sock ?: break
            try {
                val pkt = DatagramPacket(buf, buf.size)
                s.receive(pkt)
                val text = String(pkt.data, pkt.offset, pkt.length, Charsets.UTF_8)
                val obj = JSONObject(text)
                if (obj.optString("magic") != "COPYFI_DISC") continue
                val senderIp = pkt.address?.hostAddress ?: continue
                handleBeacon(obj, senderIp)
            } catch (_: SocketTimeoutException) {
                continue
            } catch (_: Exception) {
                if (!token.get()) break
                try {
                    Thread.sleep(200)
                } catch (_: InterruptedException) {
                    break
                }
            }
        }
    }

    private fun handleBeacon(msg: JSONObject, senderIp: String) {
        val self = getSelfInfo()
        val devId = msg.optString("device_id").trim()
        if (devId.isBlank() || devId == self.device_id) return

        val msgType = msg.optString("type", "hello")
        if (msgType == "bye") {
            if (peers.remove(devId) != null) {
                onPeersChanged(listPeers())
            }
            return
        }

        val host = senderIp.ifBlank { msg.optString("host") }
        if (host.isBlank()) return
        val sharePort = msg.optInt("share_port", CopyFiConstants.DEFAULT_SHARE_PORT)
        val prev = peers[devId]
        val peer = PeerDevice(
            device_id = devId,
            device_name = msg.optString("device_name", host).take(64),
            avatar_color = msg.optString("avatar_color", "#0A84FF"),
            host = host,
            share_port = sharePort,
            os = msg.optString("os", "Unknown"),
            version = msg.optString("version", "1.0"),
            shared_count = msg.optInt("shared_count", 0),
            shares_rev = msg.optInt("shares_rev", 0),
            require_pin = msg.optBoolean("require_pin", false),
            bt_addr = msg.optString("bt_addr", ""),
            bt_channel = msg.optInt("bt_channel", 0),
            transport = "lan",
            last_seen = System.currentTimeMillis() / 1000.0,
            manual = prev?.manual ?: false,
        )
        peers[devId] = peer

        if (msgType == "hello" && running.get()) {
            executor.execute { sendBeacon("reply", senderIp) }
        }

        val changed = prev == null ||
            prev.device_name != peer.device_name ||
            prev.host != peer.host ||
            prev.share_port != peer.share_port ||
            prev.shared_count != peer.shared_count ||
            prev.shares_rev != peer.shares_rev ||
            prev.require_pin != peer.require_pin
        if (changed) {
            onPeersChanged(listPeers())
        }
        if (prev != null && (prev.shared_count != peer.shared_count || prev.shares_rev != peer.shares_rev)) {
            onPeerSharesChanged(peer)
        }
    }

    private fun announceLoop(token: AtomicBoolean) {
        val bursts = longArrayOf(100L, 500L, 1000L)
        for (delay in bursts) {
            if (!token.get()) return
            sendBeacon("hello", null)
            try {
                Thread.sleep(delay)
            } catch (_: InterruptedException) {
                return
            }
        }
        while (token.get()) {
            sendBeacon("hello", null)
            try {
                Thread.sleep(ANNOUNCE_INTERVAL_MS)
            } catch (_: InterruptedException) {
                return
            }
        }
    }

    private fun pruneLoop(token: AtomicBoolean) {
        while (token.get()) {
            try {
                Thread.sleep(4000L)
            } catch (_: InterruptedException) {
                return
            }
            if (!token.get()) return
            val now = System.currentTimeMillis() / 1000.0
            var removed = false
            val iter = peers.entries.iterator()
            while (iter.hasNext()) {
                val e = iter.next()
                if (!e.value.manual && (now - e.value.last_seen) > PEER_TTL_SECONDS) {
                    iter.remove()
                    removed = true
                }
            }
            if (removed) {
                onPeersChanged(listPeers())
            }
        }
    }

    fun probeHost(hostInput: String, portOverride: Int? = null, timeoutMs: Int = 900, manual: Boolean = false): PeerDevice? {
        var cleanHost = hostInput.trim()
        if (cleanHost.isBlank()) return null
        if (cleanHost.startsWith("http://", ignoreCase = true)) {
            cleanHost = cleanHost.substring(7).substringBefore('/')
        }
        var targetPort = portOverride
        if (cleanHost.count { it == ':' } == 1 && targetPort == null) {
            val idx = cleanHost.lastIndexOf(':')
            val maybePort = cleanHost.substring(idx + 1).toIntOrNull()
            if (maybePort != null) {
                cleanHost = cleanHost.substring(0, idx).trim()
                targetPort = maybePort
            }
        }
        val port = targetPort ?: getSelfInfo().share_port
        return try {
            val url = URL("http://$cleanHost:$port/api/info")
            val conn = (url.openConnection() as HttpURLConnection).apply {
                connectTimeout = timeoutMs
                readTimeout = timeoutMs
                requestMethod = "GET"
                setRequestProperty("Accept", "application/json")
                setRequestProperty("User-Agent", "${CopyFiConstants.APP_NAME}/${CopyFiConstants.APP_VERSION}")
            }
            try {
                if (conn.responseCode != 200) return null
                val raw = conn.inputStream.bufferedReader(Charsets.UTF_8).readText()
                val info = AtomicJson.gson.fromJson(raw, PublicPeerInfo::class.java) ?: return null
                if (info.app != CopyFiConstants.APP_NAME || info.device_id.isBlank()) return null
                if (info.device_id == getSelfInfo().device_id) return null
                val prev = peers[info.device_id]
                val peer = PeerDevice(
                    device_id = info.device_id,
                    device_name = info.device_name.ifBlank { cleanHost }.take(64),
                    avatar_color = info.avatar_color.ifBlank { "#0A84FF" },
                    host = cleanHost,
                    share_port = if (info.share_port > 0) info.share_port else port,
                    os = info.os.ifBlank { "Unknown" },
                    version = info.version.ifBlank { "1.0" },
                    shared_count = info.shared_count,
                    shares_rev = info.shares_rev,
                    require_pin = info.require_pin,
                    bt_addr = info.bt_addr,
                    bt_channel = info.bt_channel,
                    transport = "lan",
                    last_seen = System.currentTimeMillis() / 1000.0,
                    manual = manual || (prev?.manual ?: false),
                )
                peers[peer.device_id] = peer
                onPeersChanged(listPeers())
                peer
            } finally {
                conn.disconnect()
            }
        } catch (_: Exception) {
            null
        }
    }

    fun scanSubnet(portOverride: Int? = null): Int {
        if (!scanning.compareAndSet(false, true)) return 0
        val self = getSelfInfo()
        val targetPort = portOverride ?: self.share_port
        val ifaces = PathUtils.listNetworkInterfaces()
        val selfIps = ifaces.map { it.ip }.toSet()
        val primaryIp = ifaces.firstOrNull()?.ip ?: self.host
        val subnetLabel = if (primaryIp.contains('.')) primaryIp.substringBeforeLast('.') + ".0/24" else ""
        lastScanSubnet = subnetLabel
        onScanStateChanged(true, lastScanSubnet, lastScanTs)

        var found = 0
        try {
            val candidates = linkedSetOf<String>()
            for (iface in ifaces.take(2)) {
                val parts = iface.ip.split('.')
                if (parts.size != 4) continue
                val prefix = "${parts[0]}.${parts[1]}.${parts[2]}"
                for (hostNum in 1..254) {
                    val ip = "$prefix.$hostNum"
                    if (ip !in selfIps) candidates.add(ip)
                }
            }
            if (candidates.isNotEmpty()) {
                val pool = Executors.newFixedThreadPool(24)
                try {
                    val futures = candidates.map { ip ->
                        pool.submit<PeerDevice?> {
                            val tcpOk = try {
                                Socket().use { s ->
                                    s.connect(InetSocketAddress(ip, targetPort), 250)
                                    true
                                }
                            } catch (_: Exception) {
                                false
                            }
                            if (tcpOk) probeHost(ip, targetPort, timeoutMs = 800, manual = false) else null
                        }
                    }
                    for (f in futures) {
                        try {
                            if (f.get() != null) found++
                        } catch (_: Exception) {
                        }
                    }
                } finally {
                    pool.shutdownNow()
                }
            }
            lastScanTs = System.currentTimeMillis() / 1000.0
            return found
        } finally {
            scanning.set(false)
            onScanStateChanged(false, lastScanSubnet, lastScanTs)
        }
    }
}
