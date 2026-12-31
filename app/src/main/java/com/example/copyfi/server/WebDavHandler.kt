package com.example.copyfi.server

import com.example.copyfi.model.ShareConfigItem
import com.example.copyfi.util.PathUtils
import java.io.BufferedInputStream
import java.io.OutputStream
import java.net.URLDecoder
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID

/**
 * Cross-OS WebDAV Level 2 handler (/dav/) compatible with Windows File Explorer,
 * macOS Finder (Cmd+K), Linux Files (Nautilus/Dolphin), and CopyFi Desktop.
 */
object WebDavHandler {
    const val DAV_PREFIX = "/dav"

    private fun httpDate(mtimeMs: Long): String {
        val sdf = SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss 'GMT'", Locale.US)
        sdf.timeZone = TimeZone.getTimeZone("GMT")
        return sdf.format(Date(if (mtimeMs > 0L) mtimeMs else System.currentTimeMillis()))
    }

    private fun xmlEscape(s: String): String = buildString(s.length) {
        for (c in s) {
            when (c) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '"' -> append("&quot;")
                '\'' -> append("&apos;")
                else -> append(c)
            }
        }
    }

    private fun encodeHref(parts: List<String>, isDir: Boolean): String {
        val enc = parts.filter { it.isNotBlank() }
            .joinToString("/") { URLEncoder.encode(it, "UTF-8").replace("+", "%20") }
        val base = if (enc.isNotEmpty()) "$DAV_PREFIX/$enc" else "$DAV_PREFIX/"
        return if (isDir && !base.endsWith("/")) "$base/" else base
    }

    private fun parseDavPath(rawPath: String): Pair<String?, String> {
        val decoded = try {
            URLDecoder.decode(rawPath, "UTF-8")
        } catch (_: Exception) {
            rawPath
        }
        if (decoded == DAV_PREFIX || decoded == "$DAV_PREFIX/") return null to ""
        if (!decoded.startsWith("$DAV_PREFIX/")) return null to ""
        val rest = decoded.substring(DAV_PREFIX.length + 1).trim('/')
        if (rest.isEmpty()) return null to ""
        val parts = rest.split('/').filter { it.isNotEmpty() && it != "." }
        if (parts.any { it == ".." }) throw SecurityException("Path traversal blocked")
        return parts[0] to parts.drop(1).joinToString("/")
    }

    private fun shareSlug(s: ShareConfigItem): String {
        val clean = s.name.replace(Regex("""[<>:"/\\|?*]"""), "_").trim()
        return clean.ifBlank { s.id }
    }

    private fun propXml(
        href: String,
        displayName: String,
        isDir: Boolean,
        size: Long,
        mtimeMs: Long,
        ctype: String = "",
    ): String {
        val resType = if (isDir) "<D:collection/>" else ""
        val lenTag = if (isDir) "" else "<D:getcontentlength>$size</D:getcontentlength>"
        val ctTag = if (isDir) "" else "<D:getcontenttype>${xmlEscape(ctype.ifBlank { "application/octet-stream" })}</D:getcontenttype>"
        val etag = "\"${mtimeMs / 1000L}-$size\""
        return "<D:response>" +
            "<D:href>${xmlEscape(href)}</D:href>" +
            "<D:propstat><D:prop>" +
            "<D:displayname>${xmlEscape(displayName)}</D:displayname>" +
            "<D:resourcetype>$resType</D:resourcetype>" +
            lenTag + ctTag +
            "<D:getlastmodified>${httpDate(mtimeMs)}</D:getlastmodified>" +
            "<D:getetag>${xmlEscape(etag)}</D:getetag>" +
            "<D:supportedlock>" +
            "<D:lockentry><D:lockscope><D:exclusive/></D:lockscope><D:locktype><D:write/></D:locktype></D:lockentry>" +
            "</D:supportedlock>" +
            "</D:prop><D:status>HTTP/1.1 200 OK</D:status></D:propstat>" +
            "</D:response>"
    }

    fun handle(
        bridge: ServerBridge,
        method: String,
        path: String,
        headers: Map<String, String>,
        query: Map<String, String>,
        input: BufferedInputStream,
        out: OutputStream,
        pinChecker: (allowBasic: Boolean) -> Boolean,
        sendEmpty: (code: Int, statusText: String, extra: Map<String, String>) -> Unit,
        sendBytes: (code: Int, statusText: String, body: ByteArray, contentType: String, extra: Map<String, String>) -> Unit,
        serveFile: (ResolvedShareFile, headOnly: Boolean, inline: Boolean) -> Unit,
    ): Boolean {
        if (path != DAV_PREFIX && !path.startsWith("$DAV_PREFIX/")) return false

        if (method == "OPTIONS") {
            sendEmpty(
                200,
                "OK",
                mapOf(
                    "DAV" to "1, 2",
                    "MS-Author-Via" to "DAV",
                    "Allow" to "OPTIONS, PROPFIND, GET, HEAD, PUT, MKCOL, DELETE, MOVE, COPY, LOCK, UNLOCK",
                ),
            )
            return true
        }

        if (!pinChecker(true)) {
            sendEmpty(
                401,
                "Unauthorized",
                mapOf(
                    "Connection" to "close",
                    "WWW-Authenticate" to "Basic realm=\"CopyFi WebDAV (Enter PIN as password)\"",
                ),
            )
            return true
        }

        val contentLen = headers["content-length"]?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L
        fun drainShortBody() {
            if (contentLen in 1L..1_048_576L) {
                var rem = contentLen
                val skipBuf = ByteArray(8192)
                while (rem > 0L) {
                    val n = input.read(skipBuf, 0, minOf(skipBuf.size.toLong(), rem).toInt())
                    if (n <= 0) break
                    rem -= n
                }
            }
        }

        val (shareKey, subpath) = try {
            parseDavPath(path)
        } catch (_: SecurityException) {
            drainShortBody()
            sendEmpty(403, "Forbidden", emptyMap())
            return true
        }

        if (method == "LOCK") {
            drainShortBody()
            val token = "urn:uuid:${UUID.randomUUID()}"
            val xml = (
                "<?xml version=\"1.0\" encoding=\"utf-8\"?>" +
                    "<D:prop xmlns:D=\"DAV:\"><D:lockdiscovery><D:activelock>" +
                    "<D:locktype><D:write/></D:locktype><D:lockscope><D:exclusive/></D:lockscope>" +
                    "<D:depth>infinity</D:depth><D:timeout>Second-3600</D:timeout>" +
                    "<D:locktoken><D:href>$token</D:href></D:locktoken>" +
                    "</D:activelock></D:lockdiscovery></D:prop>"
                ).toByteArray(Charsets.UTF_8)
            sendBytes(
                200,
                "OK",
                xml,
                "application/xml; charset=\"utf-8\"",
                mapOf("Lock-Token" to "<$token>"),
            )
            return true
        }

        if (method == "UNLOCK") {
            drainShortBody()
            sendEmpty(204, "No Content", emptyMap())
            return true
        }

        if (method == "PROPFIND") {
            drainShortBody()
            val depth = (headers["depth"] ?: "1").trim().lowercase(Locale.US)
            val responses = mutableListOf<String>()
            if (shareKey == null) {
                val now = System.currentTimeMillis()
                responses.add(propXml("$DAV_PREFIX/", "CopyFi Shares", true, 0L, now))
                if (depth != "0") {
                    for ((slug, displayName, resolved) in bridge.listDavRootItems()) {
                        responses.add(
                            propXml(
                                encodeHref(listOf(slug), resolved.isDir),
                                displayName,
                                resolved.isDir,
                                if (resolved.isDir) 0L else resolved.size,
                                resolved.lastModifiedMs,
                                PathUtils.guessMime(resolved.name),
                            ),
                        )
                    }
                }
            } else {
                val share = bridge.getShareByIdOrSlug(shareKey)
                if (share == null) {
                    sendEmpty(404, "Not Found", emptyMap())
                    return true
                }
                val resolved = bridge.resolveShareFile(share, subpath)
                if (resolved == null) {
                    sendEmpty(404, "Not Found", emptyMap())
                    return true
                }
                val slug = shareSlug(share)
                val subParts = subpath.split('/').filter { it.isNotEmpty() }
                responses.add(
                    propXml(
                        encodeHref(listOf(slug) + subParts, resolved.isDir),
                        resolved.name.ifBlank { share.name },
                        resolved.isDir,
                        if (resolved.isDir) 0L else resolved.size,
                        resolved.lastModifiedMs,
                        PathUtils.guessMime(resolved.name),
                    ),
                )
                if (resolved.isDir && depth != "0") {
                    val listed = bridge.listShareDirectory(share, subpath)
                    if (listed != null) {
                        for (e in listed.entries) {
                            responses.add(
                                propXml(
                                    encodeHref(listOf(slug) + subParts + e.name, e.is_dir),
                                    e.name,
                                    e.is_dir,
                                    if (e.is_dir) 0L else e.size,
                                    (e.mtime * 1000.0).toLong(),
                                    PathUtils.guessMime(e.name),
                                ),
                            )
                        }
                    }
                }
            }
            val xml = (
                "<?xml version=\"1.0\" encoding=\"utf-8\"?>" +
                    "<D:multistatus xmlns:D=\"DAV:\">" +
                    responses.joinToString("") +
                    "</D:multistatus>"
                ).toByteArray(Charsets.UTF_8)
            sendBytes(207, "Multi-Status", xml, "application/xml; charset=\"utf-8\"", emptyMap())
            return true
        }

        if (shareKey == null) {
            if (method == "GET" || method == "HEAD") {
                val rows = bridge.listDavRootItems().joinToString("") { (slug, name, res) ->
                    "<li><a href=\"${xmlEscape(encodeHref(listOf(slug), res.isDir))}\">${xmlEscape(name)}</a></li>"
                }.ifEmpty { "<li><em>No active shares</em></li>" }
                val html = (
                    "<!DOCTYPE html><html><head><meta charset='utf-8'><title>CopyFi WebDAV</title>" +
                        "<style>body{font-family:system-ui,sans-serif;max-width:680px;margin:40px auto;padding:0 16px;}</style></head>" +
                        "<body><h1>CopyFi WebDAV Shares</h1><ul>$rows</ul>" +
                        "<p>Mount this URL in Windows Explorer, macOS Finder (Cmd+K), or Linux Files (dav://).</p></body></html>"
                    ).toByteArray(Charsets.UTF_8)
                if (method == "HEAD") {
                    sendEmpty(200, "OK", mapOf("Content-Type" to "text/html; charset=utf-8"))
                } else {
                    sendBytes(200, "OK", html, "text/html; charset=utf-8", emptyMap())
                }
                return true
            }
            drainShortBody()
            sendEmpty(403, "Forbidden", emptyMap())
            return true
        }

        val share = bridge.getShareByIdOrSlug(shareKey)
        if (share == null) {
            drainShortBody()
            sendEmpty(404, "Not Found", emptyMap())
            return true
        }

        if (method == "GET" || method == "HEAD") {
            val resolved = bridge.resolveShareFile(share, subpath)
            if (resolved == null) {
                sendEmpty(404, "Not Found", emptyMap())
                return true
            }
            if (resolved.isDir) {
                if (method == "HEAD") {
                    sendEmpty(200, "OK", mapOf("Content-Type" to "text/html; charset=utf-8"))
                    return true
                }
                val listed = bridge.listShareDirectory(share, subpath)
                val itemsHtml = listed?.entries.orEmpty().joinToString("") { e ->
                    val href = URLEncoder.encode(e.name, "UTF-8").replace("+", "%20") + if (e.is_dir) "/" else ""
                    "<li><a href=\"$href\">${xmlEscape(e.name)}${if (e.is_dir) "/" else ""}</a></li>"
                }
                val title = xmlEscape(resolved.name.ifBlank { share.name })
                val html = "<!DOCTYPE html><html><head><meta charset='utf-8'><title>$title</title></head>" +
                    "<body><h2>$title</h2><a href='../'>.. (Up)</a><ul>$itemsHtml</ul></body></html>"
                sendBytes(200, "OK", html.toByteArray(Charsets.UTF_8), "text/html; charset=utf-8", emptyMap())
                return true
            }
            serveFile(resolved, method == "HEAD", false)
            return true
        }

        val access = share.access.ifBlank { if (share.allow_upload) "read_write" else "read" }
        if (method == "DELETE") {
            drainShortBody()
            if (access != "full") {
                sendEmpty(403, "Forbidden", mapOf("Connection" to "close"))
                return true
            }
            val code = bridge.handleShareDeleteDav(share, subpath)
            sendEmpty(code, if (code == 204) "No Content" else "Error", emptyMap())
            return true
        }

        if (access !in setOf("read_write", "full")) {
            drainShortBody()
            sendEmpty(403, "Forbidden", mapOf("Connection" to "close"))
            return true
        }

        if (method == "PUT") {
            if (headers["transfer-encoding"]?.contains("chunked", ignoreCase = true) == true) {
                sendEmpty(411, "Length Required", mapOf("Connection" to "close"))
                return true
            }
            val code = bridge.handleSharePutDav(share, subpath, contentLen, input)
            sendEmpty(code, if (code == 201) "Created" else if (code == 204) "No Content" else "Error", emptyMap())
            return true
        }

        if (method == "MKCOL") {
            drainShortBody()
            val code = bridge.handleShareMkcolDav(share, subpath)
            sendEmpty(code, if (code == 201) "Created" else "Error", emptyMap())
            return true
        }

        if (method == "MOVE" || method == "COPY") {
            drainShortBody()
            val destHdr = headers["destination"].orEmpty()
            if (destHdr.isBlank()) {
                sendEmpty(400, "Bad Request", emptyMap())
                return true
            }
            val destPathRaw = try {
                java.net.URI(destHdr).rawPath ?: destHdr
            } catch (_: Exception) {
                destHdr
            }
            val (dstKey, dstSub) = try {
                parseDavPath(destPathRaw)
            } catch (_: SecurityException) {
                sendEmpty(403, "Forbidden", emptyMap())
                return true
            }
            val dstShare = dstKey?.let { bridge.getShareByIdOrSlug(it) }
            val dstAcc = dstShare?.access?.ifBlank { if (dstShare.allow_upload) "read_write" else "read" } ?: "read"
            if (dstShare == null || dstAcc !in setOf("read_write", "full")) {
                sendEmpty(403, "Forbidden", emptyMap())
                return true
            }
            val code = bridge.handleShareMoveCopyDav(share, subpath, dstShare, dstSub, method == "MOVE")
            sendEmpty(code, if (code == 201) "Created" else if (code == 204) "No Content" else "Error", emptyMap())
            return true
        }

        drainShortBody()
        sendEmpty(405, "Method Not Allowed", emptyMap())
        return true
    }
}
