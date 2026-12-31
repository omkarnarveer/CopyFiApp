package com.example.copyfi.network

import com.example.copyfi.CopyFiConstants
import com.example.copyfi.crypto.SecurityCrypto
import com.example.copyfi.model.JobFileEntry
import com.example.copyfi.model.PairedSession
import com.example.copyfi.model.PublicPeerInfo
import com.example.copyfi.model.RemoteDirEntry
import com.example.copyfi.model.RemoteShareSummary
import com.example.copyfi.model.WebDropRemoteFile
import com.example.copyfi.model.WebDropRemoteInboxItem
import com.example.copyfi.store.AtomicJson
import com.example.copyfi.store.JobStore
import com.example.copyfi.store.SessionStore
import com.example.copyfi.util.PathUtils
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.io.RandomAccessFile
import java.math.BigInteger
import java.net.URLEncoder
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * HTTP/LAN Client Protocol Helpers:
 * - RFC 3526 DH-2048 Handshake + SAS
 * - Resumable AES-256-GCM 4 MiB Block Push
 * - Remote Shares Browser + HTTP Range Pull
 * - Clipboard Sync + Web Drop Client
 */
class TransferProtocolClient {
    private val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .writeTimeout(120, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    data class SasReadyInfo(
        val sessionId: String,
        val peerId: String,
        val peerName: String,
        val peerHost: String,
        val peerPort: Int,
        val sasCode: String,
        val encrypted: Boolean,
        val requestedRoles: List<String>,
    )

    sealed class TransferCallbackEvent {
        data class Start(val payload: Map<String, Any?>) : TransferCallbackEvent()
        data class Progress(val payload: Map<String, Any?>) : TransferCallbackEvent()
        data class Paused(val payload: Map<String, Any?>) : TransferCallbackEvent()
        data class Done(val payload: Map<String, Any?>) : TransferCallbackEvent()
    }

    private class PausedException : Exception()

    private fun authHeadersBuilder(
        builder: Request.Builder,
        session: PairedSession?,
        method: String,
        pathOnly: String,
        pin: String = "",
        clientName: String = "",
        clientId: String = "",
    ): Request.Builder {
        builder.header("User-Agent", "${CopyFiConstants.APP_NAME}/${CopyFiConstants.APP_VERSION}")
        if (pin.isNotBlank()) builder.header("X-CopyFi-PIN", pin)
        if (clientName.isNotBlank()) builder.header("X-CopyFi-Client", URLEncoder.encode(clientName, "UTF-8").replace("+", "%20"))
        if (clientId.isNotBlank()) builder.header("X-CopyFi-Client-Id", clientId)
        if (session != null) {
            val (_, macKey) = SessionStore.getKeys(session)
            val ts = SecurityCrypto.formatTimestampSeconds()
            val sig = SecurityCrypto.signRequest(macKey, session.session_id, ts, method, pathOnly)
            builder.header("X-CopyFi-Session", session.session_id)
            builder.header("X-CopyFi-TS", ts)
            builder.header("X-CopyFi-Sig", sig)
        }
        return builder
    }

    private fun httpJson(
        host: String,
        port: Int,
        method: String,
        pathWithQuery: String,
        body: Any? = null,
        pin: String = "",
        session: PairedSession? = null,
        timeoutSec: Long = 15L,
        clientName: String = "",
        clientId: String = "",
    ): JSONObject {
        val pathOnly = pathWithQuery.substringBefore('?')
        val url = "http://$host:$port$pathWithQuery"
        val rb = Request.Builder().url(url).header("Accept", "application/json")
        authHeadersBuilder(rb, session, method, pathOnly, pin, clientName, clientId)
        if (body != null) {
            val jsonStr = when (body) {
                is JSONObject -> body.toString()
                is String -> body
                else -> AtomicJson.compactGson.toJson(body)
            }
            rb.method(method, jsonStr.toRequestBody("application/json; charset=utf-8".toMediaType()))
        } else if (method == "POST") {
            rb.post("{}".toRequestBody("application/json; charset=utf-8".toMediaType()))
        } else {
            rb.method(method, null)
        }
        val client = if (timeoutSec == 15L) http else http.newBuilder().readTimeout(timeoutSec, TimeUnit.SECONDS).build()
        client.newCall(rb.build()).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                val errMsg = try {
                    JSONObject(raw).optString("error").ifBlank { raw }
                } catch (_: Exception) {
                    raw
                }
                throw RuntimeException(errMsg.ifBlank { "HTTP ${resp.code}" })
            }
            return if (raw.isBlank()) JSONObject() else JSONObject(raw)
        }
    }

    fun performHandshake(
        host: String,
        port: Int,
        selfInfo: PublicPeerInfo,
        requestedRoles: List<String>,
        requireEncryption: Boolean = true,
        onSasReady: ((SasReadyInfo) -> Unit)? = null,
        cancelFlag: AtomicBoolean? = null,
        timeoutSec: Double = 90.0,
    ): PairedSession {
        val (priv, pub) = SecurityCrypto.dhGenerateKeypair()
        val nonceA = SecurityCrypto.randomBytes(16)
        val initBody = JSONObject().apply {
            put("initiator_id", selfInfo.device_id)
            put("initiator_name", selfInfo.device_name)
            put("initiator_color", selfInfo.avatar_color)
            put("initiator_port", selfInfo.share_port)
            put("public_key", pub.toString(16))
            put("nonce", SecurityCrypto.bytesToHex(nonceA))
            put("requested_roles", JSONArray(requestedRoles))
            put("enc_supported", requireEncryption)
        }
        val initResp = httpJson(host, port, "POST", "/api/handshake/init", initBody, timeoutSec = 15L)
        val hid = initResp.optString("session_id")
        val peerPubHex = initResp.optString("responder_pub")
        val nonceBHex = initResp.optString("nonce_b")
        val peerId = initResp.optString("responder_id")
        val peerName = initResp.optString("responder_name").ifBlank { host }
        require(hid.isNotBlank() && peerPubHex.isNotBlank() && nonceBHex.isNotBlank()) {
            "Invalid handshake response from remote peer"
        }

        val shared = SecurityCrypto.dhComputeShared(priv, BigInteger(peerPubHex, 16))
        val nonceB = SecurityCrypto.hexToBytes(nonceBHex)
        val secrets = SecurityCrypto.deriveSessionSecrets(shared, nonceA, nonceB, selfInfo.device_id, peerId)
        val encrypted = requireEncryption && initResp.optBoolean("enc_supported", true)

        onSasReady?.invoke(
            SasReadyInfo(
                sessionId = hid,
                peerId = peerId,
                peerName = peerName,
                peerHost = host,
                peerPort = port,
                sasCode = secrets.sasCode,
                encrypted = encrypted,
                requestedRoles = requestedRoles,
            ),
        )

        val deadline = System.currentTimeMillis() + (timeoutSec * 1000).toLong()
        while (System.currentTimeMillis() < deadline) {
            if (cancelFlag?.get() == true) throw InterruptedException("Handshake cancelled")
            val stResp = httpJson(
                host,
                port,
                "GET",
                "/api/handshake/status/${enc(hid)}",
                timeoutSec = 10L,
            )
            when (stResp.optString("status")) {
                "accepted" -> {
                    val rolesArr = stResp.optJSONArray("granted_roles")
                    val roles = mutableListOf<String>()
                    if (rolesArr != null) {
                        for (i in 0 until rolesArr.length()) roles.add(rolesArr.getString(i))
                    }
                    val now = System.currentTimeMillis() / 1000.0
                    return PairedSession(
                        session_id = hid,
                        peer_id = peerId,
                        peer_name = peerName,
                        peer_host = host,
                        peer_port = port,
                        sas_code = secrets.sasCode,
                        roles = roles,
                        encrypted = encrypted && stResp.optBoolean("encrypted", true),
                        enc_key_b64 = SessionStore.encodeKey(secrets.encKey),
                        mac_key_b64 = SessionStore.encodeKey(secrets.macKey),
                        created_at = now,
                        updated_at = now,
                    )
                }
                "declined" -> throw RuntimeException("Remote device declined the secure handshake")
            }
            Thread.sleep(500L)
        }
        throw RuntimeException("Handshake timed out waiting for remote approval")
    }

    fun sendClipboardHttp(
        host: String,
        port: Int,
        text: String,
        selfInfo: PublicPeerInfo,
        pin: String = "",
        session: PairedSession? = null,
    ) {
        val body = JSONObject().apply {
            put("text", text)
            put("sender_name", selfInfo.device_name)
            put("sender_id", selfInfo.device_id)
        }
        httpJson(host, port, "POST", "/api/clipboard/receive", body, pin = pin, session = session, timeoutSec = 10L)
    }

    fun sendManifestHttp(
        jobStore: JobStore,
        transferId: String,
        host: String,
        port: Int,
        peerName: String,
        manifest: List<JobFileEntry>,
        totalBytes: Long,
        selfInfo: PublicPeerInfo,
        cancelFlag: AtomicBoolean,
        pauseFlag: AtomicBoolean,
        openStream: (JobFileEntry) -> InputStream,
        computeSha: (JobFileEntry, AtomicBoolean) -> String,
        onEvent: (TransferCallbackEvent) -> Unit,
        verifyChecksum: Boolean = true,
        pin: String = "",
        session: PairedSession? = null,
        message: String = "",
        parallel: Int = 1,
        resumeRemoteTid: String = "",
        encrypt: Boolean = true,
    ) {
        val useEnc = encrypt && session != null && session.encrypted
        val encKey = if (useEnc) SessionStore.getKeys(session).first else ByteArray(0)
        val initialDone = manifest.sumOf { it.bytes_done }

        onEvent(
            TransferCallbackEvent.Start(
                mapOf(
                    "transfer_id" to transferId,
                    "direction" to "outgoing",
                    "kind" to "push",
                    "transport" to "lan",
                    "peer_name" to peerName.ifBlank { host },
                    "peer_host" to host,
                    "peer_port" to port,
                    "file_count" to manifest.size,
                    "total_bytes" to totalBytes,
                    "bytes_done" to initialDone,
                    "speed" to 0.0,
                    "eta" to 0.0,
                    "encrypted" to useEnc,
                    "status" to "waiting",
                    "current_file" to if (resumeRemoteTid.isNotBlank()) "Connecting to receiver…" else "Waiting for receiver to accept…",
                ),
            ),
        )

        var remoteTid = resumeRemoteTid
        try {
            val filesMeta = JSONArray()
            for (item in manifest) {
                filesMeta.put(
                    JSONObject().apply {
                        put("rel_path", item.rel_path)
                        put("name", item.name)
                        put("size", item.size)
                    },
                )
            }
            val offerBody = JSONObject().apply {
                put("sender_id", selfInfo.device_id)
                put("sender_name", selfInfo.device_name)
                put("avatar_color", selfInfo.avatar_color)
                put("message", message)
                put("total_bytes", totalBytes)
                put("files", filesMeta)
                put("encrypted", useEnc)
                put("resume_transfer_id", resumeRemoteTid)
            }
            val offerResp = httpJson(host, port, "POST", "/api/transfer/offer", offerBody, pin = pin, session = session, timeoutSec = 125L)
            if (cancelFlag.get()) throw InterruptedException("Cancelled")
            if (pauseFlag.get()) throw PausedException()
            if (!offerResp.optBoolean("accepted", false)) {
                throw RuntimeException(offerResp.optString("reason").ifBlank { "Receiver declined the transfer" })
            }
            remoteTid = offerResp.optString("transfer_id")
            require(remoteTid.isNotBlank()) { "Receiver did not return a transfer ID" }
            jobStore.update(transferId, forceFlush = true) {
                it.remote_tid = remoteTid
                it.status = "active"
                it.encrypted = useEnc
            }

            val bytesMap = ConcurrentHashMap<String, Long>()
            for (f in manifest) bytesMap[f.rel_path] = f.bytes_done
            val filesDone = AtomicInteger(manifest.count { it.status in setOf("completed", "skipped") })
            val startMs = System.currentTimeMillis()
            val startBytes = bytesMap.values.sum()
            val statsLock = Any()
            var lastEmitMs = 0L
            var lastSampleMs = startMs
            var lastSampleBytes = startBytes
            var emaSpeed = 0.0

            fun report(currentFile: String, force: Boolean = false) {
                val now = System.currentTimeMillis()
                val bd = bytesMap.values.sum()
                var spd: Double
                var eta: Double
                synchronized(statsLock) {
                    if (!force && (now - lastEmitMs) < 120L) return
                    lastEmitMs = now
                    val dt = (now - lastSampleMs) / 1000.0
                    if (dt >= 0.25) {
                        val inst = ((bd - lastSampleBytes).toDouble() / dt).coerceAtLeast(0.0)
                        emaSpeed = if (emaSpeed == 0.0) inst else (0.65 * emaSpeed + 0.35 * inst)
                        lastSampleMs = now
                        lastSampleBytes = bd
                    }
                    val totalElapsed = ((now - startMs) / 1000.0).coerceAtLeast(0.001)
                    spd = if (emaSpeed > 0.0) emaSpeed else ((bd - startBytes).coerceAtLeast(0L).toDouble() / totalElapsed)
                    eta = if (spd > 0.0) ((totalBytes - bd).coerceAtLeast(0L).toDouble() / spd) else 0.0
                }
                onEvent(
                    TransferCallbackEvent.Progress(
                        mapOf(
                            "transfer_id" to transferId,
                            "status" to "active",
                            "current_file" to currentFile,
                            "file_index" to minOf(manifest.size, filesDone.get() + 1),
                            "file_count" to manifest.size,
                            "files_done" to filesDone.get(),
                            "bytes_done" to bd,
                            "total_bytes" to totalBytes,
                            "speed" to spd,
                            "eta" to eta.coerceAtLeast(0.0),
                            "encrypted" to useEnc,
                        ),
                    ),
                )
            }

            fun uploadOne(item: JobFileEntry) {
                if (cancelFlag.get()) throw InterruptedException("Cancelled")
                if (pauseFlag.get()) throw PausedException()
                val rel = item.rel_path
                val size = item.size
                var sha = ""
                if (verifyChecksum && size <= 2L * 1024 * 1024 * 1024) {
                    report("Hashing ${item.name}…", false)
                    sha = computeSha(item, cancelFlag)
                }
                var offset = 0L
                try {
                    val stPath = "/api/transfer/status/${enc(remoteTid)}?relpath=${enc(rel)}&size=$size&sha256=${enc(sha)}"
                    val stResp = httpJson(host, port, "GET", stPath, pin = pin, session = session, timeoutSec = 10L)
                    if (stResp.optBoolean("completed", false)) {
                        bytesMap[rel] = size
                        filesDone.incrementAndGet()
                        jobStore.updateFileProgress(transferId, rel, size, "completed", true)
                        report("$rel (skipped duplicate)", true)
                        return
                    }
                    if (resumeRemoteTid.isNotBlank()) {
                        offset = stResp.optLong("offset", 0L).coerceIn(0L, size)
                    }
                } catch (_: Exception) {
                    offset = 0L
                }
                bytesMap[rel] = offset

                if (size == 0L) {
                    val pathOnly = "/api/transfer/upload/$remoteTid"
                    val qs = "relpath=${enc(rel)}&size=0&offset=0&final=1&sha256=${enc(sha)}"
                    val rb = Request.Builder().url("http://$host:$port$pathOnly?$qs")
                        .post(ByteArray(0).toRequestBody("application/octet-stream".toMediaType()))
                    authHeadersBuilder(rb, session, "POST", pathOnly, pin)
                    http.newCall(rb.build()).execute().use { resp ->
                        if (!resp.isSuccessful) throw RuntimeException("Upload failed (HTTP ${resp.code})")
                    }
                    filesDone.incrementAndGet()
                    jobStore.updateFileProgress(transferId, rel, 0L, "completed", true)
                    report(rel, true)
                    return
                }

                openStream(item).use { ins ->
                    var toSkip = offset
                    val skipBuf = ByteArray(64 * 1024)
                    while (toSkip > 0L) {
                        val skipped = ins.skip(toSkip)
                        if (skipped > 0L) toSkip -= skipped
                        else {
                            val r = ins.read(skipBuf, 0, minOf(skipBuf.size.toLong(), toSkip).toInt())
                            if (r <= 0) throw java.io.IOException("Source file ended before resume offset $offset")
                            toSkip -= r
                        }
                    }
                    var curOffset = offset
                    val blockBuf = ByteArray(CopyFiConstants.BLOCK_SIZE)
                    while (curOffset < size) {
                        if (cancelFlag.get()) throw InterruptedException("Cancelled")
                        if (pauseFlag.get()) throw PausedException()
                        var filled = 0
                        while (filled < blockBuf.size && (curOffset + filled) < size) {
                            val n = ins.read(blockBuf, filled, minOf(blockBuf.size - filled, (size - curOffset - filled).toInt()))
                            if (n <= 0) break
                            filled += n
                        }
                        if (filled <= 0) break
                        val plain = if (filled == blockBuf.size) blockBuf else blockBuf.copyOf(filled)
                        val isFinal = (curOffset + filled) >= size
                        val qs = "relpath=${enc(rel)}&size=$size&offset=$curOffset&final=${if (isFinal) 1 else 0}&sha256=${enc(sha)}"
                        val pathOnly = "/api/transfer/upload/$remoteTid"
                        val rb = Request.Builder().url("http://$host:$port$pathOnly?$qs")
                        authHeadersBuilder(rb, session, "POST", pathOnly, pin)
                        val bodyBytes = if (useEnc) {
                            val aad = "$remoteTid|$rel|$curOffset".toByteArray(Charsets.UTF_8)
                            val encBlock = SecurityCrypto.encryptBlock(encKey, plain, aad)
                            rb.header("X-CopyFi-Enc", "aes256-gcm")
                            rb.header("X-CopyFi-Nonce", encBlock.nonceHex)
                            rb.header("X-CopyFi-Tag", encBlock.tagHex)
                            rb.header("X-CopyFi-PlainLen", plain.size.toString())
                            encBlock.ciphertext
                        } else {
                            plain
                        }
                        rb.post(bodyBytes.toRequestBody("application/octet-stream".toMediaType()))
                        http.newCall(rb.build()).execute().use { resp ->
                            if (resp.code == 423) throw PausedException()
                            if (!resp.isSuccessful) {
                                val raw = resp.body?.string().orEmpty()
                                val err = try { JSONObject(raw).optString("error").ifBlank { raw } } catch (_: Exception) { raw }
                                throw RuntimeException(err.ifBlank { "Upload failed (HTTP ${resp.code})" })
                            }
                        }
                        curOffset += filled
                        bytesMap[rel] = curOffset
                        jobStore.updateFileProgress(transferId, rel, curOffset, if (isFinal) "completed" else "partial", isFinal)
                        report(rel, isFinal)
                    }
                }
                filesDone.incrementAndGet()
                report(rel, true)
            }

            val workers = parallel.coerceIn(1, minOf(6, manifest.size.coerceAtLeast(1)))
            if (workers == 1) {
                for (item in manifest) uploadOne(item)
            } else {
                val pool = Executors.newFixedThreadPool(workers)
                val futs = manifest.map { item -> pool.submit(Callable { uploadOne(item) }) }
                try {
                    for (f in futs) {
                        try {
                            f.get()
                        } catch (ee: java.util.concurrent.ExecutionException) {
                            futs.forEach { it.cancel(true) }
                            throw ee.cause ?: ee
                        }
                    }
                } finally {
                    pool.shutdownNow()
                }
            }

            try {
                httpJson(host, port, "POST", "/api/transfer/complete/${enc(remoteTid)}", JSONObject(), pin = pin, session = session, timeoutSec = 15L)
            } catch (_: Exception) {
            }

            val elapsed = ((System.currentTimeMillis() - startMs) / 1000.0).coerceAtLeast(0.001)
            val finalBytes = bytesMap.values.sum()
            onEvent(
                TransferCallbackEvent.Done(
                    mapOf(
                        "transfer_id" to transferId,
                        "status" to "completed",
                        "bytes_done" to finalBytes,
                        "total_bytes" to totalBytes,
                        "files_done" to manifest.size,
                        "elapsed" to elapsed,
                        "speed" to ((finalBytes - startBytes).coerceAtLeast(0L).toDouble() / elapsed),
                    ),
                ),
            )
        } catch (_: PausedException) {
            if (remoteTid.isNotBlank()) {
                try {
                    httpJson(host, port, "POST", "/api/transfer/pause/${enc(remoteTid)}", JSONObject(), pin = pin, session = session, timeoutSec = 3L)
                } catch (_: Exception) {
                }
            }
            onEvent(
                TransferCallbackEvent.Paused(
                    mapOf(
                        "transfer_id" to transferId,
                        "status" to "paused",
                        "remote_tid" to remoteTid,
                        "error" to "Paused — tap Resume to continue from the exact byte offset",
                    ),
                ),
            )
        } catch (_: InterruptedException) {
            if (remoteTid.isNotBlank()) {
                try {
                    httpJson(host, port, "POST", "/api/transfer/cancel/${enc(remoteTid)}?delete=1", JSONObject(), pin = pin, session = session, timeoutSec = 3L)
                } catch (_: Exception) {
                }
            }
            onEvent(
                TransferCallbackEvent.Done(
                    mapOf("transfer_id" to transferId, "status" to "cancelled", "error" to "Cancelled"),
                ),
            )
        } catch (e: Exception) {
            val st = if (remoteTid.isNotBlank()) "interrupted" else "failed"
            val payload = mapOf(
                "transfer_id" to transferId,
                "status" to st,
                "remote_tid" to remoteTid,
                "error" to (e.message ?: "Transfer failed"),
            )
            if (remoteTid.isNotBlank()) onEvent(TransferCallbackEvent.Paused(payload))
            else onEvent(TransferCallbackEvent.Done(payload))
        }
    }

    // ------------------------------------------------------------------
    // Remote Share Browser & Range Pull
    // ------------------------------------------------------------------

    fun listRemoteShares(host: String, port: Int, pin: String = "", session: PairedSession? = null): List<RemoteShareSummary> {
        val obj = httpJson(host, port, "GET", "/api/shares", pin = pin, session = session, timeoutSec = 8L)
        val arr = obj.optJSONArray("shares") ?: return emptyList()
        return (0 until arr.length()).map { i ->
            AtomicJson.gson.fromJson(arr.getJSONObject(i).toString(), RemoteShareSummary::class.java)
        }
    }

    data class RemoteBrowseResponse(
        val path: String,
        val access: String,
        val allowUpload: Boolean,
        val allowDelete: Boolean,
        val entries: List<RemoteDirEntry>,
    )

    fun browseRemoteShare(
        host: String,
        port: Int,
        shareId: String,
        subpath: String = "",
        pin: String = "",
        session: PairedSession? = null,
    ): RemoteBrowseResponse {
        val obj = httpJson(host, port, "GET", "/api/shares/${enc(shareId)}/list?path=${enc(subpath)}", pin = pin, session = session, timeoutSec = 12L)
        val arr = obj.optJSONArray("entries") ?: JSONArray()
        val entries = (0 until arr.length()).map { i ->
            AtomicJson.gson.fromJson(arr.getJSONObject(i).toString(), RemoteDirEntry::class.java)
        }
        return RemoteBrowseResponse(
            path = obj.optString("path"),
            access = obj.optString("access", "read"),
            allowUpload = obj.optBoolean("allow_upload", false),
            allowDelete = obj.optBoolean("allow_delete", false),
            entries = entries,
        )
    }

    fun remoteShareMkdir(host: String, port: Int, shareId: String, parentPath: String, name: String, pin: String = "", session: PairedSession? = null) {
        httpJson(host, port, "POST", "/api/shares/${enc(shareId)}/mkdir", mapOf("path" to parentPath, "name" to name), pin = pin, session = session)
    }

    fun remoteShareDelete(host: String, port: Int, shareId: String, itemPath: String, pin: String = "", session: PairedSession? = null) {
        httpJson(host, port, "POST", "/api/shares/${enc(shareId)}/delete", mapOf("path" to itemPath), pin = pin, session = session)
    }

    fun remoteShareUploadStream(
        host: String,
        port: Int,
        shareId: String,
        targetFolder: String,
        fileName: String,
        size: Long,
        openStream: () -> InputStream,
        pin: String = "",
        session: PairedSession? = null,
    ) {
        val pathOnly = "/api/shares/${enc(shareId)}/upload"
        val qs = "path=${enc(targetFolder)}&name=${enc(fileName)}"
        val rb = Request.Builder().url("http://$host:$port$pathOnly?$qs")
        authHeadersBuilder(rb, session, "POST", pathOnly, pin)
        val reqBody = object : okhttp3.RequestBody() {
            override fun contentType() = "application/octet-stream".toMediaType()
            override fun contentLength() = size
            override fun writeTo(sink: okio.BufferedSink) {
                val buf = ByteArray(256 * 1024)
                openStream().use { ins ->
                    while (true) {
                        val n = ins.read(buf)
                        if (n <= 0) break
                        sink.write(buf, 0, n)
                    }
                }
            }
        }
        rb.post(reqBody)
        http.newCall(rb.build()).execute().use { resp ->
            if (!resp.isSuccessful) {
                val raw = resp.body?.string().orEmpty()
                val err = try { JSONObject(raw).optString("error").ifBlank { raw } } catch (_: Exception) { raw }
                throw RuntimeException(err.ifBlank { "Upload failed (HTTP ${resp.code})" })
            }
        }
    }

    fun pullRemoteShare(
        jobStore: JobStore,
        transferId: String,
        host: String,
        port: Int,
        peerName: String,
        shareId: String,
        subpath: String,
        shareName: String,
        destDir: File,
        conflictPolicy: String,
        parallel: Int,
        pin: String,
        session: PairedSession?,
        cancelFlag: AtomicBoolean,
        pauseFlag: AtomicBoolean,
        onEvent: (TransferCallbackEvent) -> Unit,
        resumeFiles: List<JobFileEntry>? = null,
    ) {
        onEvent(
            TransferCallbackEvent.Start(
                mapOf(
                    "transfer_id" to transferId,
                    "direction" to "incoming",
                    "kind" to "pull",
                    "transport" to "lan",
                    "peer_name" to peerName.ifBlank { host },
                    "peer_host" to host,
                    "peer_port" to port,
                    "dest_dir" to destDir.absolutePath,
                    "file_count" to (resumeFiles?.size ?: 0),
                    "total_bytes" to (resumeFiles?.sumOf { it.size } ?: 0L),
                    "bytes_done" to (resumeFiles?.sumOf { it.bytes_done } ?: 0L),
                    "speed" to 0.0,
                    "eta" to 0.0,
                    "status" to if (resumeFiles == null) "scanning" else "active",
                    "current_file" to if (resumeFiles == null) "Listing remote files…" else "Resuming…",
                ),
            ),
        )
        try {
            val baseOut: File
            val files: List<JobFileEntry>
            if (resumeFiles != null) {
                files = resumeFiles
                baseOut = destDir
            } else {
                val walkObj = httpJson(host, port, "GET", "/api/shares/${enc(shareId)}/walk?path=${enc(subpath)}", pin = pin, session = session, timeoutSec = 60L)
                val rawArr = walkObj.optJSONArray("files") ?: JSONArray()
                if (rawArr.length() == 0) throw RuntimeException("No files found in the selected share path")
                val isDir = walkObj.optBoolean("is_dir", true)
                val rawName = subpath.trim('/').substringAfterLast('/').ifBlank { shareName }
                val rootFolder = PathUtils.sanitizeFilename(rawName, "SharedData")
                baseOut = if (rawArr.length() > 1 || isDir) File(destDir, rootFolder) else destDir
                baseOut.mkdirs()
                files = (0 until rawArr.length()).map { i ->
                    val f = rawArr.getJSONObject(i)
                    JobFileEntry(
                        rel_path = f.optString("rel_path"),
                        name = f.optString("name"),
                        abs_path = f.optString("share_path"),
                        size = f.optLong("size", 0L),
                        bytes_done = 0L,
                        status = "pending",
                    )
                }
                val totalB = files.sumOf { it.size }
                jobStore.update(transferId, forceFlush = true) {
                    it.dest_dir = baseOut.absolutePath
                    it.file_count = files.size
                    it.total_bytes = totalB
                    it.status = "active"
                    it.files.clear()
                    it.files.addAll(files)
                }
            }

            val totalBytes = files.sumOf { it.size }
            val bytesMap = ConcurrentHashMap<String, Long>()
            for (f in files) bytesMap[f.rel_path] = f.bytes_done
            val filesDone = AtomicInteger(files.count { it.status in setOf("completed", "skipped") })
            val startMs = System.currentTimeMillis()
            val startBytes = bytesMap.values.sum()
            val statsLock = Any()
            var lastEmitMs = 0L
            var lastSampleMs = startMs
            var lastSampleBytes = startBytes
            var emaSpeed = 0.0

            fun report(curFile: String, force: Boolean = false) {
                val now = System.currentTimeMillis()
                val bd = bytesMap.values.sum()
                var spd: Double
                var eta: Double
                synchronized(statsLock) {
                    if (!force && (now - lastEmitMs) < 120L) return
                    lastEmitMs = now
                    val dt = (now - lastSampleMs) / 1000.0
                    if (dt >= 0.25) {
                        val inst = ((bd - lastSampleBytes).toDouble() / dt).coerceAtLeast(0.0)
                        emaSpeed = if (emaSpeed == 0.0) inst else (0.65 * emaSpeed + 0.35 * inst)
                        lastSampleMs = now
                        lastSampleBytes = bd
                    }
                    val totalElapsed = ((now - startMs) / 1000.0).coerceAtLeast(0.001)
                    spd = if (emaSpeed > 0.0) emaSpeed else ((bd - startBytes).coerceAtLeast(0L).toDouble() / totalElapsed)
                    eta = if (spd > 0.0) ((totalBytes - bd).coerceAtLeast(0L).toDouble() / spd) else 0.0
                }
                onEvent(
                    TransferCallbackEvent.Progress(
                        mapOf(
                            "transfer_id" to transferId,
                            "status" to "active",
                            "current_file" to curFile,
                            "file_index" to minOf(files.size, filesDone.get() + 1),
                            "file_count" to files.size,
                            "files_done" to filesDone.get(),
                            "bytes_done" to bd,
                            "total_bytes" to totalBytes,
                            "speed" to spd,
                            "eta" to eta.coerceAtLeast(0.0),
                        ),
                    ),
                )
            }

            fun downloadOne(finfo: JobFileEntry) {
                if (cancelFlag.get()) throw InterruptedException("Cancelled")
                if (pauseFlag.get()) throw PausedException()
                if (finfo.status in setOf("completed", "skipped")) return
                val rel = PathUtils.sanitizeRelpath(finfo.rel_path)
                val remotePath = finfo.abs_path
                val size = finfo.size
                val (target, action) = PathUtils.resolveDestinationPath(baseOut, rel, conflictPolicy)
                if (action == "skip" || target == null) {
                    bytesMap[rel] = size
                    filesDone.incrementAndGet()
                    jobStore.updateFileProgress(transferId, rel, size, "skipped", true)
                    report(rel, true)
                    return
                }
                if (target.exists() && conflictPolicy in setOf("merge", "resume") && PathUtils.fileMatchesExisting(target, size)) {
                    bytesMap[rel] = size
                    filesDone.incrementAndGet()
                    jobStore.updateFileProgress(transferId, rel, size, "completed", true)
                    report("$rel (already exists)", true)
                    return
                }
                val part = File(target.parentFile, "${target.name}.copyfi.part")
                var offset = if (part.exists() && conflictPolicy in setOf("merge", "resume", "overwrite")) part.length() else 0L
                if (offset > size) offset = 0L
                bytesMap[rel] = offset

                if (offset < size || size == 0L) {
                    val pathOnly = "/api/shares/${enc(shareId)}/file"
                    val rb = Request.Builder().url("http://$host:$port$pathOnly?path=${enc(remotePath)}")
                    authHeadersBuilder(rb, session, "GET", pathOnly, pin)
                    if (offset > 0L) rb.header("Range", "bytes=$offset-")
                    http.newCall(rb.build()).execute().use { resp ->
                        if (!resp.isSuccessful) throw RuntimeException("Failed downloading $rel (HTTP ${resp.code})")
                        if (offset > 0L && resp.code == 200) {
                            offset = 0L
                            part.delete()
                        }
                        target.parentFile?.mkdirs()
                        var cur = offset
                        val buf = ByteArray(256 * 1024)
                        val bodyStream = resp.body?.byteStream() ?: throw RuntimeException("Empty stream")
                        RandomAccessFile(part, "rw").use { raf ->
                            raf.seek(offset)
                            bodyStream.use { ins ->
                                while (true) {
                                    if (cancelFlag.get()) throw InterruptedException("Cancelled")
                                    if (pauseFlag.get()) {
                                        raf.fd.sync()
                                        jobStore.updateFileProgress(transferId, rel, cur, "partial", true)
                                        throw PausedException()
                                    }
                                    val n = ins.read(buf)
                                    if (n <= 0) break
                                    raf.write(buf, 0, n)
                                    cur += n
                                    bytesMap[rel] = cur
                                    jobStore.updateFileProgress(transferId, rel, cur, "partial", false)
                                    report(rel, false)
                                }
                            }
                            raf.fd.sync()
                        }
                    }
                }
                if (part.exists()) {
                    if (target.exists()) target.delete()
                    if (!part.renameTo(target)) {
                        part.copyTo(target, overwrite = true)
                        part.delete()
                    }
                }
                bytesMap[rel] = size
                filesDone.incrementAndGet()
                jobStore.updateFileProgress(transferId, rel, size, "completed", true)
                report(rel, true)
            }

            val workers = parallel.coerceIn(1, minOf(6, files.size.coerceAtLeast(1)))
            if (workers == 1) {
                for (f in files) downloadOne(f)
            } else {
                val pool = Executors.newFixedThreadPool(workers)
                val futs = files.map { f -> pool.submit(Callable { downloadOne(f) }) }
                try {
                    for (fut in futs) {
                        try {
                            fut.get()
                        } catch (ee: java.util.concurrent.ExecutionException) {
                            futs.forEach { it.cancel(true) }
                            throw ee.cause ?: ee
                        }
                    }
                } finally {
                    pool.shutdownNow()
                }
            }

            val elapsed = ((System.currentTimeMillis() - startMs) / 1000.0).coerceAtLeast(0.001)
            val finalBytes = bytesMap.values.sum()
            onEvent(
                TransferCallbackEvent.Done(
                    mapOf(
                        "transfer_id" to transferId,
                        "status" to "completed",
                        "bytes_done" to finalBytes,
                        "total_bytes" to totalBytes,
                        "files_done" to files.size,
                        "dest_dir" to baseOut.absolutePath,
                        "elapsed" to elapsed,
                        "speed" to ((finalBytes - startBytes).coerceAtLeast(0L).toDouble() / elapsed),
                    ),
                ),
            )
        } catch (_: PausedException) {
            onEvent(
                TransferCallbackEvent.Paused(
                    mapOf(
                        "transfer_id" to transferId,
                        "status" to "paused",
                        "error" to "Paused — tap Resume to continue right where it stopped",
                    ),
                ),
            )
        } catch (_: InterruptedException) {
            onEvent(TransferCallbackEvent.Done(mapOf("transfer_id" to transferId, "status" to "cancelled", "error" to "Cancelled")))
        } catch (e: Exception) {
            onEvent(TransferCallbackEvent.Paused(mapOf("transfer_id" to transferId, "status" to "interrupted", "error" to (e.message ?: "Interrupted"))))
        }
    }

    fun buildRemotePreviewUrl(host: String, port: Int, shareId: String, path: String, pin: String = ""): String {
        val q = StringBuilder("path=").append(enc(path)).append("&inline=1")
        if (pin.isNotBlank()) q.append("&pin=").append(enc(pin))
        return "http://$host:$port/api/shares/${enc(shareId)}/file?$q"
    }

    // ------------------------------------------------------------------
    // Web Drop Client helpers (when scanning Desktop QR without full pairing)
    // ------------------------------------------------------------------

    fun fetchWebDropInfo(host: String, port: Int, pin: String, clientName: String, clientId: String): JSONObject {
        val qs = buildString {
            append("?cid=").append(enc(clientId))
            if (pin.isNotBlank()) append("&pin=").append(enc(pin))
        }
        return httpJson(host, port, "GET", "/api/info$qs", pin = pin, clientName = clientName, clientId = clientId, timeoutSec = 8L)
    }

    fun verifyWebDropPin(host: String, port: Int, pin: String, clientName: String, clientId: String): Boolean {
        return try {
            val res = httpJson(
                host,
                port,
                "POST",
                "/api/pin/verify",
                mapOf("pin" to pin, "sender_name" to clientName),
                pin = pin,
                clientName = clientName,
                clientId = clientId,
                timeoutSec = 8L,
            )
            res.optBoolean("ok", false)
        } catch (_: Exception) {
            false
        }
    }

    fun listWebDropInbox(host: String, port: Int, pin: String, clientName: String, clientId: String): List<WebDropRemoteInboxItem> {
        val res = httpJson(
            host,
            port,
            "GET",
            "/api/web/inbox?cid=${enc(clientId)}",
            pin = pin,
            clientName = clientName,
            clientId = clientId,
            timeoutSec = 10L,
        )
        val arr = res.optJSONArray("items") ?: return emptyList()
        return (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            val filesArr = o.optJSONArray("files") ?: JSONArray()
            val files = (0 until filesArr.length()).map { j ->
                val f = filesArr.getJSONObject(j)
                WebDropRemoteFile(
                    rel_path = f.optString("rel_path"),
                    name = f.optString("name"),
                    size = f.optLong("size", 0L),
                    downloaded = f.optBoolean("downloaded", false),
                )
            }
            WebDropRemoteInboxItem(
                id = o.optString("id"),
                kind = o.optString("kind", "files"),
                sender_name = o.optString("sender_name"),
                text = o.optString("text"),
                message = o.optString("message"),
                created_at = o.optDouble("created_at", 0.0),
                status = o.optString("status", "pending"),
                file_count = o.optInt("file_count", files.size),
                total_bytes = o.optLong("total_bytes", 0L),
                files = files,
            )
        }
    }

    fun downloadWebDropFile(
        host: String,
        port: Int,
        itemId: String,
        relPath: String,
        destFile: File,
        pin: String,
        clientName: String,
        clientId: String,
    ) {
        val url = "http://$host:$port/api/web/inbox/${enc(itemId)}/file?rel=${enc(relPath)}&cid=${enc(clientId)}"
        val rb = Request.Builder().url(url)
        authHeadersBuilder(rb, null, "GET", "/api/web/inbox/$itemId/file", pin, clientName, clientId)
        http.newCall(rb.build()).execute().use { resp ->
            if (!resp.isSuccessful) throw RuntimeException("HTTP ${resp.code}")
            destFile.parentFile?.mkdirs()
            val part = File(destFile.parentFile, "${destFile.name}.copyfi.part")
            resp.body?.byteStream()?.use { ins ->
                part.outputStream().use { fos ->
                    ins.copyTo(fos, 256 * 1024)
                    fos.flush()
                }
            }
            if (destFile.exists()) destFile.delete()
            if (!part.renameTo(destFile)) {
                part.copyTo(destFile, overwrite = true)
                part.delete()
            }
        }
    }

    private fun enc(s: String): String = URLEncoder.encode(s, "UTF-8").replace("+", "%20")
}
