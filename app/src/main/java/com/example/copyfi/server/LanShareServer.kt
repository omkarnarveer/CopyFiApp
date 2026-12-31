package com.example.copyfi.server

import com.example.copyfi.CopyFiConstants
import com.example.copyfi.crypto.SecurityCrypto
import com.example.copyfi.model.PairedSession
import com.example.copyfi.model.ShareConfigItem
import com.example.copyfi.store.AtomicJson
import com.example.copyfi.store.SessionStore
import com.example.copyfi.util.PathUtils
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.Base64
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Multi-threaded HTTP/1.1 Server implementing CopyFi Desktop's full LAN protocol:
 * - Secure DH-2048 Handshake (/api/handshake/init, /api/handshake/status/{id})
 * - Resumable Encrypted Block Upload (/api/transfer/...) + Parallel out-of-order range upload
 * - Shared Storage Browser + Range File/ZIP Download + Write/Delete (/api/shares/...)
 * - Clipboard Receive (/api/clipboard/receive)
 * - Web Drop HTML/CSS/JS + Live SSE Events + Inbox (/api/web/...)
 * - Cross-OS WebDAV Level 2 (/dav/...)
 */
class LanShareServer(
    private val bridge: ServerBridge,
) {
    private val running = AtomicBoolean(false)
    private var serverSocket: ServerSocket? = null
    private val executor = java.util.concurrent.ThreadPoolExecutor(
        4,
        32,
        30L,
        TimeUnit.SECONDS,
        LinkedBlockingQueue(128),
        { r -> Thread(r, "copyfi-http").apply { isDaemon = true } },
    ).apply { allowCoreThreadTimeOut(true) }

    @Volatile
    var actualPort: Int = CopyFiConstants.DEFAULT_SHARE_PORT
        private set

    @Volatile
    var lastError: String = ""
        private set

    fun start(preferredPort: Int): Int {
        stop()
        lastError = ""
        val candidates = listOf(preferredPort, preferredPort + 1, preferredPort + 2, 0).distinct()
        for (p in candidates) {
            try {
                val ss = ServerSocket().apply {
                    reuseAddress = true
                    bind(InetSocketAddress("0.0.0.0", p), 64)
                }
                serverSocket = ss
                actualPort = ss.localPort
                if (p != preferredPort && preferredPort != 0) {
                    lastError = "Port $preferredPort busy, using $actualPort"
                }
                running.set(true)
                executor.execute { acceptLoop(ss) }
                return actualPort
            } catch (e: Exception) {
                lastError = e.message ?: "Failed to bind port $p"
            }
        }
        return -1
    }

    fun stop() {
        running.set(false)
        try {
            serverSocket?.close()
        } catch (_: Exception) {
        }
        serverSocket = null
    }

    private fun acceptLoop(ss: ServerSocket) {
        while (running.get()) {
            try {
                val sock = ss.accept()
                try {
                    executor.execute { handleConnection(sock) }
                } catch (_: Exception) {
                    try { sock.close() } catch (_: Exception) {}
                }
            } catch (_: Exception) {
                if (!running.get()) break
            }
        }
    }

    private fun handleConnection(sock: Socket) {
        try {
            sock.tcpNoDelay = true
            sock.soTimeout = 60_000
            val clientIp = sock.inetAddress?.hostAddress ?: "127.0.0.1"
            val input = BufferedInputStream(sock.getInputStream(), 64 * 1024)
            val out = sock.getOutputStream()

            while (running.get()) {
                val req = readHttpRequestHead(input) ?: break
                val keepAlive = handleSingleRequest(req, clientIp, input, out)
                out.flush()
                if (!keepAlive) break
            }
        } catch (_: IllegalArgumentException) {
            try {
                val resp = "HTTP/1.1 400 Bad Request\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                sock.getOutputStream().write(resp.toByteArray(Charsets.ISO_8859_1))
                sock.getOutputStream().flush()
            } catch (_: Exception) {
            }
        } catch (_: Exception) {
        } finally {
            try {
                sock.close()
            } catch (_: Exception) {
            }
        }
    }

    private data class HttpRequestHead(
        val method: String,
        val rawTarget: String,
        val path: String,
        val query: Map<String, String>,
        val version: String,
        val headers: Map<String, String>,
    )

    private fun readLineCrLf(input: BufferedInputStream): String? {
        val buf = ByteArrayOutputStream(128)
        var prev = -1
        while (true) {
            val b = input.read()
            if (b == -1) {
                return if (buf.size() == 0) null else buf.toString(Charsets.ISO_8859_1.name())
            }
            if (b == '\n'.code) {
                val arr = buf.toByteArray()
                val len = if (prev == '\r'.code && arr.isNotEmpty()) arr.size - 1 else arr.size
                return String(arr, 0, len, Charsets.ISO_8859_1)
            }
            buf.write(b)
            prev = b
            if (buf.size() > 32 * 1024) throw IllegalArgumentException("Header line too long")
        }
    }

    private fun readHttpRequestHead(input: BufferedInputStream): HttpRequestHead? {
        var reqLine: String?
        do {
            reqLine = readLineCrLf(input) ?: return null
        } while (reqLine.isEmpty())

        val parts = reqLine.split(' ', limit = 3)
        if (parts.size < 2) return null
        val method = parts[0].uppercase(Locale.US)
        val rawTarget = parts[1]
        val version = if (parts.size >= 3) parts[2] else "HTTP/1.1"

        val headers = linkedMapOf<String, String>()
        while (true) {
            val line = readLineCrLf(input) ?: break
            if (line.isEmpty()) break
            val colon = line.indexOf(':')
            if (colon > 0) {
                val k = line.substring(0, colon).trim().lowercase(Locale.US)
                val v = line.substring(colon + 1).trim()
                headers[k] = v
            }
        }

        val qIdx = rawTarget.indexOf('?')
        val rawPath = if (qIdx >= 0) rawTarget.substring(0, qIdx) else rawTarget
        val rawQuery = if (qIdx >= 0) rawTarget.substring(qIdx + 1) else ""
        val query = parseQueryString(rawQuery)
        return HttpRequestHead(method, rawTarget, rawPath, query, version, headers)
    }

    private fun parseQueryString(qs: String): Map<String, String> {
        if (qs.isBlank()) return emptyMap()
        val map = linkedMapOf<String, String>()
        for (pair in qs.split('&')) {
            if (pair.isEmpty()) continue
            val eq = pair.indexOf('=')
            val k = if (eq >= 0) pair.substring(0, eq) else pair
            val v = if (eq >= 0) pair.substring(eq + 1) else ""
            try {
                map[URLDecoder.decode(k, "UTF-8")] = URLDecoder.decode(v, "UTF-8")
            } catch (_: Exception) {
                map[k] = v
            }
        }
        return map
    }

    private fun handleSingleRequest(
        req: HttpRequestHead,
        clientIp: String,
        input: BufferedInputStream,
        out: OutputStream,
    ): Boolean {
        var keepAlive = !req.headers["connection"].equals("close", ignoreCase = true) && req.version != "HTTP/1.0"
        val contentLen = req.headers["content-length"]?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L

        fun sendStatusHeaders(code: Int, statusText: String, respHeaders: Map<String, String>) {
            val sb = StringBuilder()
            val safeStatus = statusText.replace('\r', ' ').replace('\n', ' ')
            sb.append("HTTP/1.1 ").append(code).append(' ').append(safeStatus).append("\r\n")
            for ((k, v) in respHeaders) {
                val sk = k.replace('\r', ' ').replace('\n', ' ')
                val sv = v.replace('\r', ' ').replace('\n', ' ')
                sb.append(sk).append(": ").append(sv).append("\r\n")
            }
            sb.append("\r\n")
            out.write(sb.toString().toByteArray(Charsets.ISO_8859_1))
        }

        fun corsHeaders(): MutableMap<String, String> = linkedMapOf(
            "Access-Control-Allow-Origin" to "*",
            "Access-Control-Allow-Headers" to "Content-Type, X-CopyFi-PIN, X-CopyFi-Client, X-CopyFi-Client-Id, X-CopyFi-Session, X-CopyFi-TS, X-CopyFi-Sig, X-CopyFi-Enc, X-CopyFi-Nonce, X-CopyFi-Tag, X-CopyFi-PlainLen",
            "Access-Control-Allow-Methods" to "GET, POST, PUT, HEAD, DELETE, OPTIONS, PROPFIND, MKCOL, MOVE, COPY, LOCK, UNLOCK",
            "X-Content-Type-Options" to "nosniff",
        )

        fun sendJson(code: Int, obj: Any, extra: Map<String, String> = emptyMap()) {
            val raw = AtomicJson.compactGson.toJson(obj).toByteArray(Charsets.UTF_8)
            val hdrs = corsHeaders()
            hdrs["Content-Type"] = "application/json; charset=utf-8"
            hdrs["Content-Length"] = raw.size.toString()
            hdrs["Cache-Control"] = "no-store"
            if (!keepAlive) hdrs["Connection"] = "close"
            hdrs.putAll(extra)
            sendStatusHeaders(code, statusReason(code), hdrs)
            out.write(raw)
        }

        fun sendBytes(
            code: Int,
            statusText: String,
            data: ByteArray,
            contentType: String,
            extra: Map<String, String> = emptyMap(),
        ) {
            val hdrs = corsHeaders()
            hdrs["Content-Type"] = contentType
            hdrs["Content-Length"] = data.size.toString()
            hdrs.putAll(extra)
            if (!keepAlive) hdrs["Connection"] = "close"
            sendStatusHeaders(code, statusText, hdrs)
            if (req.method != "HEAD") out.write(data)
        }

        fun sendEmpty(code: Int, statusText: String, extra: Map<String, String>) {
            val hdrs = corsHeaders()
            hdrs["Content-Length"] = "0"
            hdrs.putAll(extra)
            if (hdrs["Connection"].equals("close", ignoreCase = true)) keepAlive = false
            else if (!keepAlive) hdrs["Connection"] = "close"
            sendStatusHeaders(code, statusText, hdrs)
        }

        fun drainBody() {
            if (contentLen <= 0L) return
            var rem = contentLen
            val buf = ByteArray(16 * 1024)
            while (rem > 0L) {
                val n = input.read(buf, 0, minOf(buf.size.toLong(), rem).toInt())
                if (n <= 0) break
                rem -= n
            }
        }

        fun readBodyBytes(maxBytes: Int = 32 * 1024 * 1024): ByteArray {
            if (contentLen > maxBytes) throw IllegalArgumentException("Payload too large")
            val len = contentLen.toInt()
            val outBytes = ByteArray(len)
            var off = 0
            while (off < len) {
                val n = input.read(outBytes, off, len - off)
                if (n <= 0) throw IllegalStateException("Truncated body")
                off += n
            }
            return outBytes
        }

        fun readJsonMap(maxBytes: Int = 32 * 1024 * 1024): Map<String, Any?> {
            val raw = readBodyBytes(maxBytes)
            if (raw.isEmpty()) return emptyMap()
            @Suppress("UNCHECKED_CAST")
            return AtomicJson.gson.fromJson(String(raw, Charsets.UTF_8), Map::class.java) as? Map<String, Any?> ?: emptyMap()
        }

        fun getClientId(): String {
            return (req.headers["x-copyfi-client-id"] ?: req.query["cid"] ?: "").trim().take(64)
        }

        fun noteWebClient(name: String = "", activeTransfer: Boolean? = null, force: Boolean = false, reconnect: Boolean = false) {
            val ua = req.headers["user-agent"].orEmpty()
            val rawHdr = req.headers["x-copyfi-client"]?.trim().orEmpty()
            val hdrName = try {
                if (rawHdr.isNotEmpty()) URLDecoder.decode(rawHdr, "UTF-8") else ""
            } catch (_: Exception) {
                rawHdr
            }
            val cid = getClientId()
            if (!force && hdrName.isEmpty() && cid.isEmpty() && ua.startsWith("CopyFi/")) return
            if (!force && hdrName.isEmpty() && cid.isEmpty() && !ua.contains("Mozilla/") && !ua.contains("AppleWebKit/")) return
            bridge.recordWebClient(clientIp, (name.ifBlank { hdrName }).take(64), ua, activeTransfer, reconnect, cid)
        }

        fun checkPin(allowBasic: Boolean = false): Boolean {
            val (requirePin, expected, _) = bridge.getSecurityPinConfig()
            if (!requirePin) return true
            var provided = req.headers["x-copyfi-pin"].orEmpty()
            if (provided.isEmpty()) provided = req.query["pin"].orEmpty()
            if (provided.isEmpty() && allowBasic) {
                val auth = req.headers["authorization"].orEmpty()
                if (auth.startsWith("Basic ", ignoreCase = true)) {
                    try {
                        val decoded = String(Base64.getDecoder().decode(auth.substring(6).trim()), Charsets.UTF_8)
                        if (':' in decoded) provided = decoded.substringAfter(':')
                    } catch (_: Exception) {
                    }
                }
            }
            if (provided.isEmpty()) {
                val cookie = req.headers["cookie"].orEmpty()
                for (part in cookie.split(';')) {
                    val trimmed = part.trim()
                    if (trimmed.startsWith("copyfi_pin=")) {
                        provided = try {
                            URLDecoder.decode(trimmed.substringAfter('='), "UTF-8")
                        } catch (_: Exception) {
                            trimmed.substringAfter('=')
                        }
                        break
                    }
                }
            }
            if (provided.isEmpty()) return false
            return SecurityCrypto.constantTimeEquals(
                provided.toByteArray(Charsets.UTF_8),
                expected.toByteArray(Charsets.UTF_8),
            )
        }

        fun getValidSession(): PairedSession? {
            val sid = req.headers["x-copyfi-session"]?.trim().orEmpty()
            val ts = req.headers["x-copyfi-ts"]?.trim().orEmpty()
            val sig = req.headers["x-copyfi-sig"]?.trim().orEmpty()
            if (sid.isEmpty() || sig.isEmpty()) return null
            val sess = bridge.getSession(sid) ?: return null
            val (_, macKey) = SessionStore.getKeys(sess)
            return if (SecurityCrypto.verifyRequest(macKey, sid, ts, req.method, req.path, sig)) sess else null
        }

        fun authorize(requiredRole: String? = null): Triple<Boolean, PairedSession?, Pair<Int, Map<String, Any>>?> {
            val sess = getValidSession()
            if (sess != null) {
                if (requiredRole != null && requiredRole !in sess.roles) {
                    return Triple(
                        false,
                        sess,
                        403 to mapOf("error" to "Session does not have '$requiredRole' permission granted by receiver"),
                    )
                }
                return Triple(true, sess, null)
            }
            val (_, _, requireHandshake) = bridge.getSecurityPinConfig()
            if (requireHandshake && !req.headers["x-copyfi-session"].isNullOrBlank()) {
                return Triple(
                    false,
                    null,
                    401 to mapOf("error" to "Invalid or expired handshake session — please pair again", "handshake_required" to true),
                )
            }
            if (!checkPin(false)) {
                return Triple(false, null, 401 to mapOf("error" to "PIN required", "pin_required" to true))
            }
            if (bridge.isRequireWebApproval() && req.path !in setOf("/api/info", "/api/web/events", "/api/web/approval/request", "/api/pin/verify")) {
                val cid = getClientId()
                if (!bridge.isWebClientApproved(cid, clientIp)) {
                    val rawName = req.headers["x-copyfi-client"].orEmpty()
                    val decodedName = try { URLDecoder.decode(rawName, "UTF-8") } catch (_: Exception) { rawName }
                    val st = bridge.requestWebApproval(cid, clientIp, decodedName, req.headers["user-agent"].orEmpty())
                    return Triple(
                        false,
                        null,
                        403 to mapOf(
                            "error" to "Approval required on device",
                            "approval_required" to true,
                            "status" to (st["status"] ?: "pending"),
                        ),
                    )
                }
            }
            return Triple(true, null, null)
        }

        fun serveResolvedFile(
            resolved: ResolvedShareFile,
            headOnly: Boolean,
            inline: Boolean,
            onProgress: ((delta: Int, completed: Boolean) -> Unit)? = null,
        ) {
            val fileSize = resolved.size.coerceAtLeast(0L)
            var start = 0L
            var end = if (fileSize > 0L) fileSize - 1L else 0L
            var status = 200
            val rangeHdr = req.headers["range"]
            if (!rangeHdr.isNullOrBlank() && fileSize > 0L) {
                val m = Regex("""bytes=(\d*)-(\d*)""").find(rangeHdr.trim())
                if (m != null) {
                    val sStr = m.groupValues[1]
                    val eStr = m.groupValues[2]
                    if (sStr.isNotEmpty()) {
                        start = sStr.toLongOrNull() ?: run {
                            sendEmpty(416, "Range Not Satisfiable", mapOf("Content-Range" to "bytes */$fileSize"))
                            return
                        }
                        end = if (eStr.isNotEmpty()) {
                            eStr.toLongOrNull() ?: run {
                                sendEmpty(416, "Range Not Satisfiable", mapOf("Content-Range" to "bytes */$fileSize"))
                                return
                            }
                        } else fileSize - 1L
                    } else if (eStr.isNotEmpty()) {
                        val reqLen = eStr.toLongOrNull() ?: run {
                            sendEmpty(416, "Range Not Satisfiable", mapOf("Content-Range" to "bytes */$fileSize"))
                            return
                        }
                        start = (fileSize - reqLen).coerceAtLeast(0L)
                    }
                    if (start < 0L || start >= fileSize || start > end) {
                        sendEmpty(416, "Range Not Satisfiable", mapOf("Content-Range" to "bytes */$fileSize"))
                        return
                    }
                    end = minOf(end, fileSize - 1L)
                    status = 206
                }
            }
            val length = if (fileSize > 0L) (end - start + 1L).coerceAtLeast(0L) else 0L
            val ctype = PathUtils.guessMime(resolved.name)
            val isFullDownload = status == 200 || (start == 0L && end == fileSize - 1L)
            val etag = if (inline) "\"$fileSize-${resolved.lastModifiedMs / 1000L}\"" else ""
            if (inline && etag.isNotEmpty() && req.headers["if-none-match"] == etag) {
                sendEmpty(304, "Not Modified", mapOf("ETag" to etag))
                return
            }

            val hdrs = corsHeaders()
            hdrs["Content-Type"] = ctype
            hdrs["Content-Length"] = length.toString()
            hdrs["Accept-Ranges"] = "bytes"
            hdrs["Content-Disposition"] = contentDisposition(resolved.name, inline)
            if (etag.isNotEmpty()) {
                hdrs["ETag"] = etag
                hdrs["Cache-Control"] = "private, max-age=3600"
            }
            if (status == 206) {
                hdrs["Content-Range"] = "bytes $start-$end/$fileSize"
            }
            if (!keepAlive) hdrs["Connection"] = "close"
            sendStatusHeaders(status, statusReason(status), hdrs)
            if (headOnly) return
            if (length == 0L) {
                if (!inline) onProgress?.invoke(0, true)
                return
            }
            val buf = ByteArray(512 * 1024)
            var rem = length
            val openStream = resolved.openStream ?: {
                val f = resolved.file ?: throw IllegalStateException("File unavailable")
                FileInputStream(f)
            }
            openStream().use { ins ->
                if (start > 0L) {
                    var toSkip = start
                    while (toSkip > 0L) {
                        val skipped = ins.skip(toSkip)
                        if (skipped > 0L) toSkip -= skipped
                        else {
                            val r = ins.read(buf, 0, minOf(buf.size.toLong(), toSkip).toInt())
                            if (r <= 0) break
                            toSkip -= r
                        }
                    }
                }
                while (rem > 0L) {
                    val n = ins.read(buf, 0, minOf(buf.size.toLong(), rem).toInt())
                    if (n <= 0) break
                    out.write(buf, 0, n)
                    rem -= n
                    if (!inline) onProgress?.invoke(n, false)
                }
            }
            if (!inline && rem == 0L && isFullDownload) {
                onProgress?.invoke(0, true)
            }
        }

        fun serveZip(
            zipName: String,
            sources: List<ZipStoredStream.ZipSourceEntry>,
            headOnly: Boolean,
            onProgress: ((delta: Int, completedArc: String?, isFullEnd: Boolean) -> Unit)? = null,
        ) {
            val zs = ZipStoredStream(sources)
            val total = zs.totalSize
            var start = 0L
            var end = if (total > 0L) total - 1L else 0L
            var status = 200
            val rangeHdr = req.headers["range"]
            if (!rangeHdr.isNullOrBlank() && total > 0L) {
                val m = Regex("""bytes=(\d*)-(\d*)""").find(rangeHdr.trim())
                if (m != null) {
                    val sStr = m.groupValues[1]
                    val eStr = m.groupValues[2]
                    if (sStr.isNotEmpty()) {
                        start = sStr.toLongOrNull() ?: run {
                            sendEmpty(416, "Range Not Satisfiable", mapOf("Content-Range" to "bytes */$total"))
                            return
                        }
                        end = if (eStr.isNotEmpty()) {
                            eStr.toLongOrNull() ?: run {
                                sendEmpty(416, "Range Not Satisfiable", mapOf("Content-Range" to "bytes */$total"))
                                return
                            }
                        } else total - 1L
                    } else if (eStr.isNotEmpty()) {
                        val reqLen = eStr.toLongOrNull() ?: run {
                            sendEmpty(416, "Range Not Satisfiable", mapOf("Content-Range" to "bytes */$total"))
                            return
                        }
                        start = (total - reqLen).coerceAtLeast(0L)
                    }
                    if (start < 0L || start >= total || start > end) {
                        sendEmpty(416, "Range Not Satisfiable", mapOf("Content-Range" to "bytes */$total"))
                        return
                    }
                    end = minOf(end, total - 1L)
                    status = 206
                }
            }
            val length = if (total > 0L) (end - start + 1L).coerceAtLeast(0L) else 0L
            val hdrs = corsHeaders()
            hdrs["Content-Type"] = "application/zip"
            hdrs["Content-Length"] = length.toString()
            hdrs["Accept-Ranges"] = "bytes"
            hdrs["Content-Disposition"] = contentDisposition(zipName, false)
            hdrs["Cache-Control"] = "no-store"
            if (status == 206) hdrs["Content-Range"] = "bytes $start-$end/$total"
            if (!keepAlive) hdrs["Connection"] = "close"
            sendStatusHeaders(status, statusReason(status), hdrs)
            if (headOnly || length == 0L) return
            zs.writeRange(start, end, onProgress) { bytes, off, len ->
                out.write(bytes, off, len)
            }
        }

        // Dispatch WebDAV (/dav/*)
        if (WebDavHandler.handle(
                bridge = bridge,
                method = req.method,
                path = req.path,
                headers = req.headers,
                query = req.query,
                input = input,
                out = out,
                pinChecker = ::checkPin,
                sendEmpty = ::sendEmpty,
                sendBytes = ::sendBytes,
                serveFile = ::serveResolvedFile,
            )
        ) {
            return keepAlive
        }

        if (req.method == "OPTIONS") {
            drainBody()
            sendEmpty(204, "No Content", emptyMap())
            return keepAlive
        }

        if (req.method == "GET" || req.method == "HEAD") {
            if (req.path == "/" || req.path == "/index.html") {
                val pairTok = req.query["pair"].orEmpty()
                if (pairTok.isNotEmpty() && !bridge.validateQrToken(pairTok)) {
                    val expiredHtml = (
                        "<!DOCTYPE html><html><head><meta name='viewport' content='width=device-width,initial-scale=1'>" +
                            "<title>CopyFi - QR Expired</title></head>" +
                            "<body style='font-family:system-ui,sans-serif;text-align:center;padding:48px 20px;background:#f4f6f9;'>" +
                            "<h2 style='color:#0f172a;'>QR Code Expired</h2>" +
                            "<p style='color:#475569;'>This dynamic QR code has refreshed. Please scan the latest QR code shown inside CopyFi.</p>" +
                            "</body></html>"
                        ).toByteArray(Charsets.UTF_8)
                    sendBytes(403, "Forbidden", expiredHtml, "text/html; charset=utf-8", mapOf("Cache-Control" to "no-store"))
                    return keepAlive
                }
                noteWebClient(force = true, reconnect = true)
                val raw = bridge.getWebDropAsset("webdrop.html")
                    ?: return true.also { sendJson(404, mapOf("error" to "Missing webdrop.html")) }
                val ver = bridge.getWebDropUiVersion()
                val html = String(raw, Charsets.UTF_8)
                    .replace("href=\"/webdrop.css\"", "href=\"/webdrop.css?v=$ver\"")
                    .replace("href=\"/manifest.webmanifest\"", "href=\"/manifest.webmanifest?v=$ver\"")
                    .replace(
                        "<script src=\"/webdrop.js\"></script>",
                        "<script>window.__COPYFI_UI_VER__=\"$ver\";</script>\n  <script src=\"/webdrop.js?v=$ver\"></script>",
                    )
                sendBytes(
                    200,
                    "OK",
                    html.toByteArray(Charsets.UTF_8),
                    "text/html; charset=utf-8",
                    mapOf(
                        "Cache-Control" to "no-store",
                        "Referrer-Policy" to "no-referrer",
                        "X-Frame-Options" to "SAMEORIGIN",
                    ),
                )
                return keepAlive
            }

            when (req.path) {
                "/webdrop.css" -> {
                    val data = bridge.getWebDropAsset("webdrop.css") ?: return true.also { sendJson(404, mapOf("error" to "Missing")) }
                    sendBytes(200, "OK", data, "text/css; charset=utf-8", mapOf("Cache-Control" to "no-store"))
                    return keepAlive
                }
                "/webdrop.js" -> {
                    val data = bridge.getWebDropAsset("webdrop.js") ?: return true.also { sendJson(404, mapOf("error" to "Missing")) }
                    sendBytes(200, "OK", data, "application/javascript; charset=utf-8", mapOf("Cache-Control" to "no-store"))
                    return keepAlive
                }
                "/manifest.webmanifest" -> {
                    val data = bridge.getWebDropAsset("manifest.webmanifest") ?: return true.also { sendJson(404, mapOf("error" to "Missing")) }
                    sendBytes(200, "OK", data, "application/manifest+json; charset=utf-8", mapOf("Cache-Control" to "no-store"))
                    return keepAlive
                }
                "/favicon.png" -> {
                    val data = bridge.getWebDropAsset("copyfi.png") ?: return true.also { sendJson(404, mapOf("error" to "Missing")) }
                    sendBytes(200, "OK", data, "image/png", mapOf("Cache-Control" to "public, max-age=3600"))
                    return keepAlive
                }
                "/api/info" -> {
                    noteWebClient()
                    val p = bridge.getPublicInfo()
                    val cid = getClientId()
                    val info = linkedMapOf<String, Any?>(
                        "app" to p.app,
                        "version" to p.version,
                        "device_id" to p.device_id,
                        "device_name" to p.device_name,
                        "avatar_color" to p.avatar_color,
                        "host" to p.host,
                        "share_port" to p.share_port,
                        "os" to p.os,
                        "shared_count" to p.shared_count,
                        "shares_rev" to p.shares_rev,
                        "require_pin" to p.require_pin,
                        "require_handshake" to p.require_handshake,
                        "enc_supported" to true,
                        "bt_addr" to p.bt_addr,
                        "bt_channel" to p.bt_channel,
                        "pin_ok" to checkPin(false),
                        "disconnected" to bridge.isWebClientDisconnected(clientIp),
                        "ui_version" to bridge.getWebDropUiVersion(),
                        "require_web_approval" to bridge.isRequireWebApproval(),
                        "approved" to bridge.isWebClientApproved(cid, clientIp),
                        "https_active" to false,
                    )
                    sendJson(200, info)
                    return keepAlive
                }
                "/api/web/events" -> {
                    val (ok, _, err) = authorize()
                    if (!ok && err != null) {
                        sendJson(err.first, err.second)
                        return keepAlive
                    }
                    if (bridge.isWebClientDisconnected(clientIp)) {
                        sendJson(403, mapOf("error" to "Disconnected"))
                        return keepAlive
                    }
                    noteWebClient()
                    val cid = getClientId()
                    val q = LinkedBlockingQueue<Triple<String, String, Pair<String, String>>>(128)
                    val listener = object : WebEventListener {
                        override fun onEvent(event: String, jsonPayload: String, targetIp: String, targetClientId: String) {
                            q.offer(Triple(event, jsonPayload, targetIp to targetClientId))
                        }
                    }
                    bridge.registerWebSseListener(listener)
                    try {
                        val hdrs = corsHeaders()
                        hdrs["Content-Type"] = "text/event-stream; charset=utf-8"
                        hdrs["Cache-Control"] = "no-cache, no-store"
                        hdrs["Connection"] = "keep-alive"
                        sendStatusHeaders(200, "OK", hdrs)
                        val inboxCount = if (bridge.isWebClientApproved(cid, clientIp)) bridge.listWebInboxForClient(clientIp, cid).size else 0
                        val helloJson = AtomicJson.compactGson.toJson(
                            mapOf(
                                "ok" to true,
                                "inbox_count" to inboxCount,
                                "ui_version" to bridge.getWebDropUiVersion(),
                                "approved" to bridge.isWebClientApproved(cid, clientIp),
                            ),
                        )
                        out.write("event: hello\ndata: $helloJson\n\n".toByteArray(Charsets.UTF_8))
                        out.flush()
                        while (running.get()) {
                            val msg = q.poll(15, TimeUnit.SECONDS)
                            if (msg == null) {
                                out.write(": ping\n\n".toByteArray(Charsets.UTF_8))
                                out.flush()
                                continue
                            }
                            val (ev, payload, target) = msg
                            val (tip, tcid) = target
                            val matches = (tip == "*" && tcid.isEmpty()) ||
                                (tcid.isNotEmpty() && cid.isNotEmpty() && tcid == cid) ||
                                (tip == clientIp)
                            if (!matches) continue
                            if (ev in setOf("inbox_item", "inbox_updated", "shares_updated") && !bridge.isWebClientApproved(cid, clientIp)) continue
                            out.write("event: $ev\ndata: $payload\n\n".toByteArray(Charsets.UTF_8))
                            out.flush()
                            if (ev == "disconnected") break
                        }
                    } catch (_: Exception) {
                    } finally {
                        bridge.unregisterWebSseListener(listener)
                    }
                    return false
                }
                "/api/web/inbox" -> {
                    val (ok, _, err) = authorize()
                    if (!ok && err != null) {
                        sendJson(err.first, err.second)
                        return keepAlive
                    }
                    noteWebClient()
                    val items = bridge.listWebInboxForClient(clientIp, getClientId())
                    sendJson(200, mapOf("ok" to true, "items" to items))
                    return keepAlive
                }
                "/api/shares" -> {
                    val (ok, _, err) = authorize(requiredRole = "browse")
                    if (!ok && err != null) {
                        sendJson(err.first, err.second)
                        return keepAlive
                    }
                    noteWebClient()
                    sendJson(200, mapOf("shares" to bridge.getPublicShares()))
                    return keepAlive
                }
            }

            Regex("^/api/web/inbox/([^/]+)/(file|zip)$").matchEntire(req.path)?.let { m ->
                val (ok, _, err) = authorize()
                if (!ok && err != null) {
                    sendJson(err.first, err.second)
                    return keepAlive
                }
                val itemId = URLDecoder.decode(m.groupValues[1], "UTF-8")
                val action = m.groupValues[2]
                val item = bridge.getWebInboxItem(itemId, clientIp, getClientId())
                if (item == null || item.kind != "files") {
                    sendJson(404, mapOf("error" to "Transfer item not found or expired"))
                    return keepAlive
                }
                if (action == "file") {
                    val rel = PathUtils.sanitizeRelpath(req.query["rel"].orEmpty())
                    val resolved = bridge.resolveWebInboxFile(item, rel)
                    if (resolved == null) {
                        sendJson(404, mapOf("error" to "File not found in this transfer"))
                        return keepAlive
                    }
                    val inline = req.query["inline"] == "1"
                    serveResolvedFile(resolved, req.method == "HEAD", inline) { delta, completed ->
                        bridge.recordWebInboxProgress(item.id, delta.toLong(), resolved.name, if (completed) rel else "", false, clientIp)
                    }
                } else {
                    val subPrefix = req.query["path"].orEmpty().replace('\\', '/').trim('/')
                    val (zipName, sources) = bridge.buildWebInboxZipSources(item, subPrefix)
                    if (sources.isEmpty()) {
                        sendJson(404, mapOf("error" to "No matching files found for ZIP"))
                        return keepAlive
                    }
                    serveZip(zipName, sources, req.method == "HEAD") { delta, completedArc, isFullEnd ->
                        val relDone = if (completedArc != null && subPrefix.isEmpty()) completedArc else ""
                        bridge.recordWebInboxProgress(item.id, delta.toLong(), completedArc ?: zipName, relDone, isFullEnd && subPrefix.isEmpty(), clientIp)
                    }
                }
                return keepAlive
            }

            Regex("^/api/handshake/status/([^/]+)$").matchEntire(req.path)?.let { m ->
                val hid = URLDecoder.decode(m.groupValues[1], "UTF-8")
                val res = bridge.getHandshakeStatus(hid)
                val code = if (res["found"] == true) 200 else 404
                sendJson(code, res)
                return keepAlive
            }

            Regex("^/api/transfer/status/([^/]+)$").matchEntire(req.path)?.let { m ->
                val (ok, _, err) = authorize(requiredRole = "receive")
                if (!ok && err != null) {
                    sendJson(err.first, err.second)
                    return keepAlive
                }
                val tid = URLDecoder.decode(m.groupValues[1], "UTF-8")
                val rel = req.query["relpath"].orEmpty()
                val expectedSize = req.query["size"]?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L
                val expectedSha = req.query["sha256"]?.trim()?.lowercase(Locale.US).orEmpty()
                val markDone = req.query["mark_done"] == "1"
                val st = bridge.getIncomingFileOffset(tid, rel, expectedSize, expectedSha, markDone)
                val resMap = mapOf(
                    "ok" to st.ok,
                    "completed" to st.completed,
                    "deduplicated" to st.deduplicated,
                    "paused" to st.paused,
                    "cancelled" to st.cancelled,
                    "offset" to st.offset,
                    "error" to st.error,
                )
                sendJson(if (st.ok) 200 else 404, resMap)
                return keepAlive
            }

            Regex("^/api/shares/([^/]+)/(list|walk|file|zip)$").matchEntire(req.path)?.let { m ->
                val (ok, _, err) = authorize(requiredRole = "browse")
                if (!ok && err != null) {
                    sendJson(err.first, err.second)
                    return keepAlive
                }
                val shareId = URLDecoder.decode(m.groupValues[1], "UTF-8")
                val action = m.groupValues[2]
                val subpath = req.query["path"].orEmpty()
                val share = bridge.getShareByIdOrSlug(shareId)
                if (share == null || !share.enabled) {
                    sendJson(404, mapOf("error" to "Share not found"))
                    return keepAlive
                }
                when (action) {
                    "list" -> {
                        val list = bridge.listShareDirectory(share, subpath)
                        if (list == null) sendJson(404, mapOf("error" to "Path not found"))
                        else sendJson(
                            200,
                            mapOf(
                                "share_id" to list.shareId,
                                "share_name" to list.shareName,
                                "path" to list.path,
                                "access" to list.access,
                                "allow_upload" to list.allowUpload,
                                "allow_delete" to list.allowDelete,
                                "is_single_file" to list.isSingleFile,
                                "entries" to list.entries,
                                "truncated" to list.truncated,
                            ),
                        )
                    }
                    "walk" -> {
                        val walk = bridge.walkShare(share, subpath)
                        if (walk == null) sendJson(404, mapOf("error" to "Path not found"))
                        else sendJson(
                            200,
                            mapOf(
                                "is_dir" to walk.isDir,
                                "truncated" to walk.truncated,
                                "files" to walk.files,
                                "total_bytes" to walk.totalBytes,
                            ),
                        )
                    }
                    "file" -> {
                        val resolved = bridge.resolveShareFile(share, subpath)
                        if (resolved == null || resolved.isDir) sendJson(404, mapOf("error" to "File not found"))
                        else serveResolvedFile(resolved, req.method == "HEAD", req.query["inline"] == "1")
                    }
                    "zip" -> {
                        val (zipName, sources) = bridge.buildShareZipSources(share, subpath)
                        if (sources.isEmpty()) sendJson(404, mapOf("error" to "Path not found or empty"))
                        else serveZip(zipName, sources, req.method == "HEAD")
                    }
                }
                return keepAlive
            }

            sendJson(404, mapOf("error" to "Not found"))
            return keepAlive
        }

        if (req.method == "POST") {
            if (req.path == "/api/pin/verify") {
                val body = try { readJsonMap(64 * 1024) } catch (_: Exception) {
                    sendJson(400, mapOf("error" to "Invalid JSON"))
                    return keepAlive
                }
                val (requirePin, expected, _) = bridge.getSecurityPinConfig()
                if (!requirePin) {
                    sendJson(200, mapOf("ok" to true))
                    return keepAlive
                }
                val provided = body["pin"]?.toString().orEmpty()
                if (SecurityCrypto.constantTimeEquals(provided.toByteArray(Charsets.UTF_8), expected.toByteArray(Charsets.UTF_8))) {
                    noteWebClient(name = body["sender_name"]?.toString().orEmpty().take(64), force = true)
                    val encoded = URLEncoder.encode(provided, "UTF-8")
                    sendJson(200, mapOf("ok" to true), mapOf("Set-Cookie" to "copyfi_pin=$encoded; Path=/; HttpOnly; SameSite=Lax"))
                } else {
                    sendJson(403, mapOf("ok" to false, "error" to "Incorrect PIN"))
                }
                return keepAlive
            }

            if (req.path == "/api/handshake/init") {
                return try {
                    val body = readJsonMap(256 * 1024)
                    val res = bridge.handleHandshakeInit(body, clientIp)
                    sendJson(200, res)
                    keepAlive
                } catch (e: Exception) {
                    sendJson(400, mapOf("error" to (e.message ?: "Handshake error")))
                    keepAlive
                }
            }

            if (req.path == "/api/web/approval/request") {
                if (!checkPin(false)) {
                    drainBody()
                    sendJson(401, mapOf("error" to "PIN required", "pin_required" to true))
                    return keepAlive
                }
                val body = try { readJsonMap(64 * 1024) } catch (_: Exception) { emptyMap() }
                val cid = getClientId().ifBlank { body["client_id"]?.toString().orEmpty().trim().take(64) }
                val name = body["sender_name"]?.toString().orEmpty().trim().take(64)
                noteWebClient(name = name, force = true)
                val res = bridge.requestWebApproval(cid, clientIp, name, req.headers["user-agent"].orEmpty())
                sendJson(200, res)
                return keepAlive
            }

            val requiredRole = if (req.path.startsWith("/api/transfer/") || req.path == "/api/clipboard/receive") {
                "receive"
            } else if (req.path.startsWith("/api/shares/")) {
                "browse"
            } else null

            val (ok, sess, err) = authorize(requiredRole)
            if (!ok && err != null) {
                drainBody()
                keepAlive = false
                sendJson(err.first, err.second)
                return false
            }

            if (req.path == "/api/clipboard/receive") {
                val body = try { readJsonMap(2 * 1024 * 1024) } catch (e: Exception) {
                    sendJson(400, mapOf("error" to (e.message ?: "Invalid JSON")))
                    return keepAlive
                }
                val text = body["text"]?.toString().orEmpty()
                if (text.isBlank()) {
                    sendJson(400, mapOf("error" to "Empty text"))
                    return keepAlive
                }
                val viaWeb = body["via_web"] == true
                val senderName = body["sender_name"]?.toString().orEmpty().ifBlank { clientIp }.take(64)
                if (viaWeb) noteWebClient(name = senderName, force = true)
                bridge.receiveClipboard(text.take(500_000), senderName, clientIp, if (viaWeb) "web" else "lan")
                sendJson(200, mapOf("ok" to true))
                return keepAlive
            }

            if (req.path == "/api/transfer/offer") {
                val body = try { readJsonMap(32 * 1024 * 1024) } catch (e: Exception) {
                    sendJson(400, mapOf("error" to (e.message ?: "Invalid JSON")))
                    return keepAlive
                }
                @Suppress("UNCHECKED_CAST")
                val files = body["files"] as? List<Map<String, Any?>>
                if (files.isNullOrEmpty()) {
                    sendJson(400, mapOf("error" to "No files specified"))
                    return keepAlive
                }
                val viaWeb = body["via_web"] == true
                val senderId = body["sender_id"]?.toString()?.takeIf { it.isNotBlank() }
                    ?: sess?.peer_id
                    ?: "web-$clientIp"
                val senderName = body["sender_name"]?.toString()?.takeIf { it.isNotBlank() }
                    ?: sess?.peer_name
                    ?: clientIp
                val totalBytes = files.sumOf { (it["size"] as? Number)?.toLong()?.coerceAtLeast(0L) ?: 0L }
                val offer = IncomingOfferRequest(
                    senderId = senderId.take(80),
                    senderName = senderName.take(64),
                    senderHost = clientIp,
                    avatarColor = body["avatar_color"]?.toString().orEmpty().ifBlank { "#00BFA6" },
                    message = body["message"]?.toString().orEmpty().take(500),
                    transport = if (viaWeb) "web" else "lan",
                    sessionId = sess?.session_id.orEmpty(),
                    encrypted = (body["encrypted"] == true) && (sess?.encrypted == true),
                    files = files,
                    totalBytes = totalBytes,
                    resumeTransferId = body["resume_transfer_id"]?.toString().orEmpty(),
                )
                if (viaWeb) noteWebClient(name = offer.senderName, activeTransfer = true, force = true)
                val dec = bridge.handleIncomingOffer(offer, sess)
                if (viaWeb && !dec.accepted) noteWebClient(name = offer.senderName, activeTransfer = false, force = true)
                sendJson(
                    200,
                    mapOf(
                        "accepted" to dec.accepted,
                        "transfer_id" to dec.transferId,
                        "resumed" to dec.resumed,
                        "reason" to dec.reason,
                    ),
                )
                return keepAlive
            }

            Regex("^/api/transfer/upload/([^/]+)$").matchEntire(req.path)?.let { m ->
                val tid = URLDecoder.decode(m.groupValues[1], "UTF-8")
                return handleTransferUpload(tid, req, clientIp, contentLen, input, sess, ::sendJson, ::noteWebClient)
            }

            Regex("^/api/transfer/complete/([^/]+)$").matchEntire(req.path)?.let { m ->
                drainBody()
                val tid = URLDecoder.decode(m.groupValues[1], "UTF-8")
                val res = bridge.completeIncomingTransfer(tid)
                sendJson(if (res["ok"] == true) 200 else 404, res)
                return keepAlive
            }

            Regex("^/api/transfer/pause/([^/]+)$").matchEntire(req.path)?.let { m ->
                drainBody()
                val tid = URLDecoder.decode(m.groupValues[1], "UTF-8")
                sendJson(200, mapOf("ok" to bridge.pauseTransfer(tid, true)))
                return keepAlive
            }

            Regex("^/api/transfer/resume/([^/]+)$").matchEntire(req.path)?.let { m ->
                drainBody()
                val tid = URLDecoder.decode(m.groupValues[1], "UTF-8")
                val res = bridge.resumeIncomingTransfer(tid)
                sendJson(if (res["ok"] == true) 200 else 404, res)
                return keepAlive
            }

            Regex("^/api/transfer/cancel/([^/]+)$").matchEntire(req.path)?.let { m ->
                drainBody()
                val tid = URLDecoder.decode(m.groupValues[1], "UTF-8")
                val del = (req.query["delete"] ?: "1") == "1"
                sendJson(200, mapOf("ok" to bridge.cancelTransfer(tid, del)))
                return keepAlive
            }

            Regex("^/api/web/inbox/([^/]+)/decide$").matchEntire(req.path)?.let { m ->
                val body = try { readJsonMap(64 * 1024) } catch (e: Exception) {
                    sendJson(400, mapOf("error" to (e.message ?: "Invalid JSON")))
                    return keepAlive
                }
                val itemId = URLDecoder.decode(m.groupValues[1], "UTF-8")
                val res = bridge.decideWebInboxItem(itemId, body["action"]?.toString().orEmpty(), clientIp, getClientId())
                sendJson(if (res["ok"] == true) 200 else 404, res)
                return keepAlive
            }

            Regex("^/api/shares/([^/]+)/(upload|mkdir|rename|delete)$").matchEntire(req.path)?.let { m ->
                val shareId = URLDecoder.decode(m.groupValues[1], "UTF-8")
                val act = m.groupValues[2]
                val share = bridge.getShareByIdOrSlug(shareId)
                if (share == null || !share.enabled) {
                    drainBody()
                    sendJson(404, mapOf("error" to "Share not found"))
                    return keepAlive
                }
                val access = share.access.ifBlank { if (share.allow_upload) "read_write" else "read" }
                when (act) {
                    "upload" -> {
                        if (access !in setOf("read_write", "full")) {
                            drainBody()
                            sendJson(403, mapOf("error" to "Share is Read-Only (write access disabled)"))
                            return keepAlive
                        }
                        if (req.headers["transfer-encoding"]?.contains("chunked", ignoreCase = true) == true) {
                            sendJson(411, mapOf("error" to "Chunked transfer encoding not supported; send Content-Length"), mapOf("Connection" to "close"))
                            return false
                        }
                        val sub = req.query["path"].orEmpty()
                        val rel = req.query["relpath"]?.trim().orEmpty().ifBlank { req.query["name"].orEmpty().ifBlank { "upload.bin" } }
                        val res = bridge.handleShareUploadStream(share, sub, rel, contentLen, input)
                        sendJson(if (res["ok"] == true) 200 else 400, res)
                    }
                    "mkdir" -> {
                        if (access !in setOf("read_write", "full")) {
                            drainBody()
                            sendJson(403, mapOf("error" to "Write access is required to create folders"))
                            return keepAlive
                        }
                        val body = readJsonMap(64 * 1024)
                        val res = bridge.handleShareMkdir(share, body["path"]?.toString().orEmpty(), body["name"]?.toString().orEmpty())
                        sendJson(if (res["ok"] == true) 200 else 400, res)
                    }
                    "rename" -> {
                        if (access !in setOf("read_write", "full")) {
                            drainBody()
                            sendJson(403, mapOf("error" to "Write access is required to rename items"))
                            return keepAlive
                        }
                        val body = readJsonMap(64 * 1024)
                        val res = bridge.handleShareRename(share, body["path"]?.toString().orEmpty(), body["new_name"]?.toString().orEmpty())
                        sendJson(if (res["ok"] == true) 200 else 400, res)
                    }
                    "delete" -> {
                        if (access != "full") {
                            drainBody()
                            sendJson(403, mapOf("error" to "Full Access permission is required to delete items"))
                            return keepAlive
                        }
                        val body = readJsonMap(64 * 1024)
                        val res = bridge.handleShareDelete(share, body["path"]?.toString().orEmpty())
                        sendJson(if (res["ok"] == true) 200 else 400, res)
                    }
                }
                return keepAlive
            }
        }

        drainBody()
        sendJson(404, mapOf("error" to "Not found"))
        return keepAlive
    }

    private fun handleTransferUpload(
        transferId: String,
        req: HttpRequestHead,
        clientIp: String,
        contentLen: Long,
        input: BufferedInputStream,
        sess: PairedSession?,
        sendJson: (Int, Any, Map<String, String>) -> Unit,
        noteWebClient: (String, Boolean?, Boolean, Boolean) -> Unit,
    ): Boolean {
        val session = bridge.getOrRestoreIncomingSession(transferId)
        if (session == null) {
            drainFixed(input, contentLen)
            sendJson(404, mapOf("error" to "Transfer session not found or expired"), mapOf("Connection" to "close"))
            return false
        }
        if (session.cancelFlag.get()) {
            drainFixed(input, contentLen)
            sendJson(409, mapOf("error" to "Transfer cancelled"), mapOf("Connection" to "close"))
            return false
        }
        if (session.pauseFlag.get()) {
            drainFixed(input, contentLen)
            sendJson(423, mapOf("error" to "Transfer paused"), mapOf("Connection" to "close"))
            return false
        }

        if (req.headers["transfer-encoding"]?.contains("chunked", ignoreCase = true) == true) {
            sendJson(411, mapOf("error" to "Chunked transfer encoding not supported; send Content-Length"), mapOf("Connection" to "close"))
            return false
        }

        val relpath = PathUtils.sanitizeRelpath(req.query["relpath"] ?: "file")
        val expectedSha = req.query["sha256"].orEmpty().trim().lowercase(Locale.US)
        val totalFileSize = req.query["size"]?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L
        val offset = req.query["offset"]?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L
        val finalize = (req.query["final"] ?: "1") == "1"

        if (session.transport == "web" || !req.headers["x-copyfi-client"].isNullOrBlank()) {
            noteWebClient("", true, false, false)
        }

        val destDir = bridge.resolveIncomingDestDir(transferId, relpath) ?: File(session.destDir)
        val (target, action) = try {
            PathUtils.resolveDestinationPath(destDir, relpath, session.conflictPolicy)
        } catch (e: Exception) {
            drainFixed(input, contentLen)
            sendJson(400, mapOf("error" to (e.message ?: "Invalid destination")), mapOf("Connection" to "close"))
            return false
        }

        if (action == "write" && target != null &&
            session.conflictPolicy in setOf("merge", "resume") &&
            offset == 0L && finalize &&
            PathUtils.fileMatchesExisting(target, totalFileSize, expectedSha)
        ) {
            if (!drainFixed(input, contentLen)) {
                sendJson(400, mapOf("error" to "Stream interrupted"), mapOf("Connection" to "close"))
                return false
            }
            bridge.recordIncomingFileDone(transferId, relpath, target.absolutePath, totalFileSize)
            sendJson(200, mapOf("ok" to true, "completed" to true, "deduplicated" to true, "offset" to totalFileSize), emptyMap())
            return true
        }

        if (action == "skip" || target == null) {
            if (!drainFixed(input, contentLen)) {
                sendJson(400, mapOf("error" to "Stream interrupted"), mapOf("Connection" to "close"))
                return false
            }
            bridge.recordIncomingFileDone(transferId, relpath, null, totalFileSize)
            sendJson(200, mapOf("ok" to true, "skipped" to true), emptyMap())
            return true
        }

        val part = File(target.parentFile, "${target.name}.copyfi.part")
        val encMode = req.headers["x-copyfi-enc"].orEmpty().lowercase(Locale.US)

        return try {
            val newSize: Long
            if (encMode == "aes256-gcm") {
                if (sess == null) {
                    drainFixed(input, contentLen)
                    sendJson(401, mapOf("error" to "Encrypted block requires authenticated handshake session"), mapOf("Connection" to "close"))
                    return false
                }
                if (contentLen > 16L * 1024 * 1024) {
                    drainFixed(input, contentLen)
                    sendJson(400, mapOf("error" to "Encrypted block too large"), mapOf("Connection" to "close"))
                    return false
                }
                val ct = ByteArray(contentLen.toInt())
                var readOff = 0
                while (readOff < ct.size) {
                    if (session.cancelFlag.get()) {
                        sendJson(409, mapOf("error" to "Cancelled"), mapOf("Connection" to "close"))
                        return false
                    }
                    if (session.pauseFlag.get()) {
                        sendJson(423, mapOf("error" to "Paused"), mapOf("Connection" to "close"))
                        return false
                    }
                    val n = input.read(ct, readOff, minOf(CopyFiConstants.UPLOAD_READ_SIZE, ct.size - readOff))
                    if (n <= 0) {
                        sendJson(400, mapOf("error" to "Truncated encrypted block"), mapOf("Connection" to "close"))
                        return false
                    }
                    readOff += n
                }
                val (encKey, _) = SessionStore.getKeys(sess)
                val nonceHex = req.headers["x-copyfi-nonce"].orEmpty()
                val tagHex = req.headers["x-copyfi-tag"].orEmpty()
                val aad = "$transferId|$relpath|$offset".toByteArray(Charsets.UTF_8)
                val plain = try {
                    SecurityCrypto.decryptBlock(encKey, nonceHex, tagHex, ct, aad)
                } catch (_: Exception) {
                    sendJson(422, mapOf("error" to "AES-256-GCM authentication failed"), emptyMap())
                    return true
                }
                if (totalFileSize > 0L && (offset + plain.size) > totalFileSize) {
                    sendJson(409, mapOf("error" to "Decrypted block exceeds declared file size", "offset" to offset), mapOf("Connection" to "close"))
                    return false
                }
                target.parentFile?.mkdirs()
                if (offset > 0L) {
                    val actual = if (part.exists()) part.length() else 0L
                    if (actual < offset) {
                        sendJson(409, mapOf("error" to "Offset mismatch", "offset" to actual), mapOf("Connection" to "close"))
                        return false
                    }
                }
                if (offset == 0L && part.exists()) part.delete()
                RandomAccessFile(part, "rw").use { raf ->
                    raf.seek(offset)
                    raf.write(plain)
                    if (finalize && totalFileSize > 0L && (offset + plain.size) == totalFileSize) {
                        raf.setLength(totalFileSize)
                    }
                    raf.fd.sync()
                }
                newSize = part.length()
                bridge.recordIncomingProgress(transferId, relpath, plain.size.toLong(), newSize, false)
            } else {
                val parallelMode = req.query["parallel"] == "1"
                target.parentFile?.mkdirs()
                if (!parallelMode && offset > 0L) {
                    val actual = if (part.exists()) part.length() else 0L
                    if (actual < offset) {
                        drainFixed(input, contentLen)
                        sendJson(409, mapOf("error" to "Offset mismatch", "offset" to actual), mapOf("Connection" to "close"))
                        return false
                    }
                }
                if (!parallelMode && offset == 0L && part.exists()) part.delete()
                if (parallelMode) {
                    synchronized(session.lock) {
                        if (!part.exists()) part.createNewFile()
                    }
                }
                val hasher = if (expectedSha.isNotEmpty() && offset == 0L && finalize && !parallelMode) {
                    MessageDigest.getInstance("SHA-256")
                } else null
                var rem = contentLen
                var written = 0L
                var sinceSync = 0L
                val buf = ByteArray(CopyFiConstants.UPLOAD_READ_SIZE)
                RandomAccessFile(part, "rw").use { raf ->
                    raf.seek(offset)
                    while (rem > 0L) {
                        if (session.cancelFlag.get()) {
                            sendJson(409, mapOf("error" to "Cancelled"), mapOf("Connection" to "close"))
                            return false
                        }
                        if (session.pauseFlag.get()) {
                            raf.fd.sync()
                            bridge.recordIncomingProgress(transferId, relpath, 0L, offset + written, true)
                            sendJson(423, mapOf("error" to "Paused", "offset" to (offset + written)), mapOf("Connection" to "close"))
                            return false
                        }
                        val n = input.read(buf, 0, minOf(buf.size.toLong(), rem).toInt())
                        if (n <= 0) {
                            raf.fd.sync()
                            bridge.recordIncomingProgress(transferId, relpath, 0L, offset + written, true)
                            sendJson(400, mapOf("error" to "Stream interrupted", "offset" to (offset + written)), mapOf("Connection" to "close"))
                            return false
                        }
                        raf.write(buf, 0, n)
                        hasher?.update(buf, 0, n)
                        rem -= n
                        written += n
                        sinceSync += n
                        if (sinceSync >= CopyFiConstants.FSYNC_INTERVAL_BYTES) {
                            raf.fd.sync()
                            sinceSync = 0L
                        }
                        if (!parallelMode) {
                            bridge.recordIncomingProgress(transferId, relpath, n.toLong(), offset + written, false)
                        }
                    }
                    if (!parallelMode && finalize && totalFileSize > 0L && (offset + written) == totalFileSize) {
                        raf.setLength(totalFileSize)
                    }
                    if (finalize || offset == 0L || sinceSync > 0L) {
                        raf.fd.sync()
                    }
                }
                if (hasher != null) {
                    val actualSha = hasher.digest().joinToString("") { "%02x".format(it) }
                    if (!actualSha.equals(expectedSha, ignoreCase = true)) {
                        part.delete()
                        sendJson(422, mapOf("error" to "Checksum mismatch for $relpath"), emptyMap())
                        return true
                    }
                }
                if (parallelMode) {
                    val (contig, covered, rangeDone) = bridge.recordIncomingRange(transferId, relpath, offset, offset + written, totalFileSize)
                    if (rangeDone) {
                        synchronized(session.lock) {
                            if (part.exists()) {
                                if (totalFileSize > 0L && part.length() > totalFileSize) {
                                    RandomAccessFile(part, "rw").use { it.setLength(totalFileSize) }
                                }
                                atomicReplace(part, target)
                            }
                        }
                        bridge.recordIncomingFileDone(transferId, relpath, target.absolutePath, totalFileSize)
                        sendJson(200, mapOf("ok" to true, "completed" to true, "offset" to totalFileSize, "covered" to covered, "saved_as" to target.name), emptyMap())
                        return true
                    }
                    sendJson(200, mapOf("ok" to true, "completed" to false, "offset" to contig, "covered" to covered), emptyMap())
                    return true
                }
                newSize = part.length()
            }

            if (finalize && (totalFileSize == 0L || newSize >= totalFileSize)) {
                if (totalFileSize > 0L && newSize > totalFileSize) {
                    sendJson(409, mapOf("error" to "Partial file larger than expected", "offset" to 0), mapOf("Connection" to "close"))
                    return false
                }
                if (expectedSha.isNotEmpty() && (encMode == "aes256-gcm" || offset > 0L)) {
                    val actualSha = PathUtils.computeSha256(part)
                    if (!actualSha.equals(expectedSha, ignoreCase = true)) {
                        part.delete()
                        sendJson(422, mapOf("error" to "Final SHA-256 mismatch for $relpath"), emptyMap())
                        return true
                    }
                }
                atomicReplace(part, target)
                bridge.recordIncomingFileDone(transferId, relpath, target.absolutePath, newSize)
                sendJson(200, mapOf("ok" to true, "completed" to true, "offset" to newSize, "saved_as" to target.name), emptyMap())
                return true
            }
            sendJson(200, mapOf("ok" to true, "completed" to false, "offset" to newSize), emptyMap())
            true
        } catch (e: Exception) {
            sendJson(500, mapOf("error" to (e.message ?: "Upload failed")), mapOf("Connection" to "close"))
            false
        }
    }

    private fun atomicReplace(src: File, dst: File) {
        try {
            Files.move(src.toPath(), dst.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (_: Exception) {
            if (dst.exists()) dst.delete()
            if (!src.renameTo(dst)) {
                src.copyTo(dst, overwrite = true)
                src.delete()
            }
        }
    }

    private fun drainFixed(input: InputStream, count: Long): Boolean {
        var rem = count
        val buf = ByteArray(32 * 1024)
        while (rem > 0L) {
            val n = input.read(buf, 0, minOf(buf.size.toLong(), rem).toInt())
            if (n <= 0) return false
            rem -= n
        }
        return true
    }

    private fun contentDisposition(filename: String, inline: Boolean): String {
        val safe = filename.replace('\r', ' ').replace('\n', ' ').ifBlank { "file" }
        val ascii = safe.map { if (it.code in 32..126 && it != '"') it else '_' }.joinToString("")
        val utf8 = URLEncoder.encode(safe, "UTF-8").replace("+", "%20")
        val disp = if (inline) "inline" else "attachment"
        return "$disp; filename=\"$ascii\"; filename*=UTF-8''$utf8"
    }

    private fun statusReason(code: Int): String = when (code) {
        200 -> "OK"
        201 -> "Created"
        204 -> "No Content"
        206 -> "Partial Content"
        207 -> "Multi-Status"
        304 -> "Not Modified"
        400 -> "Bad Request"
        401 -> "Unauthorized"
        403 -> "Forbidden"
        404 -> "Not Found"
        405 -> "Method Not Allowed"
        409 -> "Conflict"
        411 -> "Length Required"
        416 -> "Range Not Satisfiable"
        422 -> "Unprocessable Entity"
        423 -> "Locked"
        else -> "Internal Server Error"
    }
}
