package com.example.copyfi

import com.example.copyfi.crypto.SecurityCrypto
import com.example.copyfi.model.JobFileEntry
import com.example.copyfi.model.PairedSession
import com.example.copyfi.model.PublicPeerInfo
import com.example.copyfi.model.RemoteDirEntry
import com.example.copyfi.model.RemoteShareSummary
import com.example.copyfi.model.ShareConfigItem
import com.example.copyfi.model.TransferJob
import com.example.copyfi.model.WebInboxItem
import com.example.copyfi.network.TransferProtocolClient
import com.example.copyfi.server.IncomingFileOffsetStatus
import com.example.copyfi.server.IncomingOfferDecision
import com.example.copyfi.server.IncomingOfferRequest
import com.example.copyfi.server.IncomingTransferSessionRuntime
import com.example.copyfi.server.LanShareServer
import com.example.copyfi.server.ResolvedShareFile
import com.example.copyfi.server.ServerBridge
import com.example.copyfi.server.ShareListResult
import com.example.copyfi.server.ShareWalkItem
import com.example.copyfi.server.ShareWalkResult
import com.example.copyfi.server.WebEventListener
import com.example.copyfi.server.ZipStoredStream
import com.example.copyfi.store.JobStore
import com.example.copyfi.store.SessionStore
import com.example.copyfi.util.PathUtils
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.math.BigInteger
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

class LanProtocolIntegrationTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var incomingDir: File
    private lateinit var shareDir: File
    private lateinit var clientPullDir: File
    private lateinit var clientJobsFile: File
    private lateinit var bridge: TestServerBridge
    private lateinit var server: LanShareServer
    private lateinit var client: TransferProtocolClient
    private var port: Int = 0

    private val clientSelf = PublicPeerInfo(
        device_id = "android-client-01",
        device_name = "Pixel-Client",
        avatar_color = "#0A84FF",
        host = "127.0.0.1",
        share_port = 38527,
        os = "Android",
        require_pin = false,
        require_handshake = true,
        enc_supported = true,
    )

    @Before
    fun setUp() {
        incomingDir = tmp.newFolder("incoming")
        shareDir = tmp.newFolder("share_root")
        clientPullDir = tmp.newFolder("client_pull")
        clientJobsFile = File(tmp.root, "client_jobs.json")
        bridge = TestServerBridge(
            incomingDir = incomingDir,
            shareDir = shareDir,
            serverJobsFile = File(tmp.root, "server_jobs.json"),
            serverSessionsFile = File(tmp.root, "server_sessions.json"),
        )
        server = LanShareServer(bridge)
        port = server.start(0)
        assertTrue("Server failed to start on ephemeral port: ${server.lastError}", port > 0)
        client = TransferProtocolClient()
    }

    @After
    fun tearDown() {
        server.stop()
    }

    @Test
    fun endToEndHandshakeEncryptedPushPauseResumeAndClipboard() {
        var clientObservedSas = ""
        val paired = client.performHandshake(
            host = "127.0.0.1",
            port = port,
            selfInfo = clientSelf,
            requestedRoles = listOf("receive", "browse", "send"),
            requireEncryption = true,
            onSasReady = { info -> clientObservedSas = info.sasCode },
            timeoutSec = 10.0,
        )
        assertTrue(paired.encrypted)
        assertTrue(clientObservedSas.matches(Regex("""\d{3}-\d{3}""")))
        assertEquals(bridge.lastDerivedSas, clientObservedSas)
        assertEquals(listOf("receive", "browse", "send"), paired.roles)

        // Clipboard push over HMAC-authenticated session
        client.sendClipboardHttp(
            host = "127.0.0.1",
            port = port,
            text = "https://copyfi.local/shared-note-123",
            selfInfo = clientSelf,
            session = paired,
        )
        assertEquals(1, bridge.clipboardReceived.size)
        assertEquals("https://copyfi.local/shared-note-123", bridge.clipboardReceived[0].first)
        assertEquals("Pixel-Client", bridge.clipboardReceived[0].second)

        // Encrypted multi-file manifest push (> 512 KB binary + text + empty file)
        val payloadTxt = "Hello CopyFi encrypted stream\n".repeat(100).toByteArray(Charsets.UTF_8)
        val payloadBin = ByteArray(750_000) { ((it * 17) xor (it ushr 8)).toByte() }
        val fileMap = mapOf(
            "docs/readme.txt" to payloadTxt,
            "media/chunk.bin" to payloadBin,
            "empty.txt" to ByteArray(0),
        )
        val manifest = fileMap.entries.map { (rel, bytes) ->
            JobFileEntry(
                rel_path = rel,
                name = rel.substringAfterLast('/'),
                abs_path = rel,
                size = bytes.size.toLong(),
            )
        }
        val clientJobs = JobStore(clientJobsFile)
        val tid = "push-enc-1"
        val total = manifest.sumOf { it.size }
        clientJobs.put(
            TransferJob(
                transfer_id = tid,
                direction = "outgoing",
                kind = "push",
                peer_id = bridge.serverId,
                peer_name = bridge.serverName,
                peer_host = "127.0.0.1",
                peer_port = port,
                session_id = paired.session_id,
                encrypted = true,
                file_count = manifest.size,
                total_bytes = total,
                files = manifest.toMutableList(),
            ),
            forceFlush = true,
        )

        val events = CopyOnWriteArrayList<TransferProtocolClient.TransferCallbackEvent>()
        client.sendManifestHttp(
            jobStore = clientJobs,
            transferId = tid,
            host = "127.0.0.1",
            port = port,
            peerName = bridge.serverName,
            manifest = manifest,
            totalBytes = total,
            selfInfo = clientSelf,
            cancelFlag = AtomicBoolean(false),
            pauseFlag = AtomicBoolean(false),
            openStream = { entry -> ByteArrayInputStream(fileMap.getValue(entry.rel_path)) },
            computeSha = { entry, _ ->
                val md = java.security.MessageDigest.getInstance("SHA-256")
                SecurityCrypto.bytesToHex(md.digest(fileMap.getValue(entry.rel_path)))
            },
            onEvent = { ev -> events.add(ev) },
            verifyChecksum = true,
            session = paired,
            message = "Batch from Android test",
            parallel = 1,
            encrypt = true,
        )

        val doneEv = events.lastOrNull() as? TransferProtocolClient.TransferCallbackEvent.Done
        assertNotNull("Expected final Done event", doneEv)
        assertEquals("completed", doneEv!!.payload["status"])
        assertEquals(total, doneEv.payload["bytes_done"])

        assertArrayEquals(payloadTxt, File(incomingDir, "docs/readme.txt").readBytes())
        assertArrayEquals(payloadBin, File(incomingDir, "media/chunk.bin").readBytes())
        assertArrayEquals(ByteArray(0), File(incomingDir, "empty.txt").readBytes())
        assertFalse(File(incomingDir, "media/chunk.bin.copyfi.part").exists())
    }

    @Test
    fun resumableEncryptedPushContinuesFromExactPartialOffset() {
        val paired = client.performHandshake(
            host = "127.0.0.1",
            port = port,
            selfInfo = clientSelf,
            requestedRoles = listOf("receive"),
            requireEncryption = true,
            timeoutSec = 10.0,
        )

        // Pre-seed a prior partial transfer on server side (e.g. half of a 120 KB file already flushed in .part)
        val fullBytes = ByteArray(120_000) { ((it * 29) + 3).toByte() }
        val priorTid = "srv-resume-tid"
        val partialBytes = fullBytes.copyOfRange(0, 48_000)
        val partFile = File(incomingDir, "resume.bin.copyfi.part")
        partFile.writeBytes(partialBytes)
        bridge.seedResumableIncomingJob(
            transferId = priorTid,
            relPath = "resume.bin",
            size = fullBytes.size.toLong(),
            sessionId = paired.session_id,
            bytesDone = partialBytes.size.toLong(),
        )

        val clientJobs = JobStore(clientJobsFile)
        val entry = JobFileEntry(rel_path = "resume.bin", name = "resume.bin", abs_path = "resume.bin", size = fullBytes.size.toLong())
        val tid = "push-resume-1"
        clientJobs.put(
            TransferJob(
                transfer_id = tid,
                remote_tid = priorTid,
                direction = "outgoing",
                kind = "push",
                peer_id = bridge.serverId,
                peer_host = "127.0.0.1",
                peer_port = port,
                session_id = paired.session_id,
                encrypted = true,
                file_count = 1,
                total_bytes = fullBytes.size.toLong(),
                files = mutableListOf(entry),
            ),
            forceFlush = true,
        )

        val events = CopyOnWriteArrayList<TransferProtocolClient.TransferCallbackEvent>()
        client.sendManifestHttp(
            jobStore = clientJobs,
            transferId = tid,
            host = "127.0.0.1",
            port = port,
            peerName = bridge.serverName,
            manifest = listOf(entry),
            totalBytes = fullBytes.size.toLong(),
            selfInfo = clientSelf,
            cancelFlag = AtomicBoolean(false),
            pauseFlag = AtomicBoolean(false),
            openStream = { ByteArrayInputStream(fullBytes) },
            computeSha = { _, _ -> SecurityCrypto.bytesToHex(java.security.MessageDigest.getInstance("SHA-256").digest(fullBytes)) },
            onEvent = { ev -> events.add(ev) },
            verifyChecksum = true,
            session = paired,
            resumeRemoteTid = priorTid,
            encrypt = true,
        )

        val doneEv = events.lastOrNull() as? TransferProtocolClient.TransferCallbackEvent.Done
        assertNotNull(doneEv)
        assertEquals("completed", doneEv!!.payload["status"])
        assertArrayEquals(fullBytes, File(incomingDir, "resume.bin").readBytes())
        assertFalse(partFile.exists())
    }

    @Test
    fun pinEnforcementSharesBrowseUploadPullDeleteAndWebDavLevel2() {
        bridge.requirePin = true
        bridge.pinCode = "246810"

        // Seed remote share files
        val existingFolder = File(shareDir, "notes").apply { mkdirs() }
        val noteBytes = "CopyFi share note\n".repeat(50).toByteArray(Charsets.UTF_8)
        File(existingFolder, "todo.txt").writeBytes(noteBytes)

        // Wrong PIN rejected (or throws)
        var wrongPinRejected = false
        try {
            client.listRemoteShares("127.0.0.1", port, pin = "000000")
        } catch (_: Exception) {
            wrongPinRejected = true
        }
        assertTrue("Expected wrong PIN to be rejected", wrongPinRejected)

        val paired = client.performHandshake(
            host = "127.0.0.1",
            port = port,
            selfInfo = clientSelf,
            requestedRoles = listOf("receive", "browse", "send"),
            requireEncryption = true,
            timeoutSec = 10.0,
        )

        val shares = client.listRemoteShares("127.0.0.1", port, pin = "246810", session = paired)
        assertEquals(1, shares.size)
        assertEquals("full", shares[0].access)

        // Create directory, upload file, browse directory
        client.remoteShareMkdir("127.0.0.1", port, shares[0].id, "", "uploads", pin = "246810", session = paired)
        val uploadedPayload = ByteArray(64_000) { (it * 7).toByte() }
        client.remoteShareUploadStream(
            host = "127.0.0.1",
            port = port,
            shareId = shares[0].id,
            targetFolder = "uploads",
            fileName = "backup.bin",
            size = uploadedPayload.size.toLong(),
            openStream = { ByteArrayInputStream(uploadedPayload) },
            pin = "246810",
            session = paired,
        )
        assertArrayEquals(uploadedPayload, File(shareDir, "uploads/backup.bin").readBytes())

        val browseRoot = client.browseRemoteShare("127.0.0.1", port, shares[0].id, "", pin = "246810", session = paired)
        assertTrue(browseRoot.entries.any { it.name == "notes" && it.is_dir })
        assertTrue(browseRoot.entries.any { it.name == "uploads" && it.is_dir })

        // Pull entire remote share concurrently into clientPullDir
        val pullJobs = JobStore(File(tmp.root, "pull_jobs.json"))
        val pullTid = "pull-1"
        pullJobs.put(TransferJob(transfer_id = pullTid, direction = "incoming", kind = "pull", status = "scanning"), forceFlush = true)
        val pullEvents = CopyOnWriteArrayList<TransferProtocolClient.TransferCallbackEvent>()
        client.pullRemoteShare(
            jobStore = pullJobs,
            transferId = pullTid,
            host = "127.0.0.1",
            port = port,
            peerName = bridge.serverName,
            shareId = shares[0].id,
            subpath = "",
            shareName = shares[0].name,
            destDir = clientPullDir,
            conflictPolicy = "merge",
            parallel = 2,
            pin = "246810",
            session = paired,
            cancelFlag = AtomicBoolean(false),
            pauseFlag = AtomicBoolean(false),
            onEvent = { pullEvents.add(it) },
        )
        val pullDone = pullEvents.lastOrNull() as? TransferProtocolClient.TransferCallbackEvent.Done
        assertNotNull(pullDone)
        assertEquals("completed", pullDone!!.payload["status"])
        assertArrayEquals(noteBytes, File(clientPullDir, "${shares[0].name}/notes/todo.txt").readBytes())
        assertArrayEquals(uploadedPayload, File(clientPullDir, "${shares[0].name}/uploads/backup.bin").readBytes())

        // Delete remote uploaded file over API
        client.remoteShareDelete("127.0.0.1", port, shares[0].id, "uploads/backup.bin", pin = "246810", session = paired)
        assertFalse(File(shareDir, "uploads/backup.bin").exists())

        // Verify WebDAV Level 2 (/dav/) OPTIONS, PROPFIND, MKCOL, PUT, GET, DELETE
        val okHttp = OkHttpClient()
        val davBase = "http://127.0.0.1:$port/dav/${shares[0].slug}"

        okHttp.newCall(
            Request.Builder().url("$davBase/")
                .method("OPTIONS", null)
                .header("X-CopyFi-PIN", "246810")
                .build(),
        ).execute().use { resp ->
            assertEquals(200, resp.code)
            assertTrue(resp.header("DAV").orEmpty().contains("2"))
        }

        okHttp.newCall(
            Request.Builder().url("$davBase/")
                .method("PROPFIND", "".toRequestBody("application/xml".toMediaType()))
                .header("Depth", "1")
                .header("X-CopyFi-PIN", "246810")
                .build(),
        ).execute().use { resp ->
            assertEquals(207, resp.code)
            val xml = resp.body?.string().orEmpty()
            assertTrue(xml.contains("notes"))
        }

        okHttp.newCall(
            Request.Builder().url("$davBase/davfolder")
                .method("MKCOL", ByteArray(0).toRequestBody(null))
                .header("X-CopyFi-PIN", "246810")
                .build(),
        ).execute().use { resp ->
            assertEquals(201, resp.code)
        }

        val davPayload = "WebDAV payload test 123".toByteArray(Charsets.UTF_8)
        okHttp.newCall(
            Request.Builder().url("$davBase/davfolder/hello.txt")
                .put(davPayload.toRequestBody("application/octet-stream".toMediaType()))
                .header("X-CopyFi-PIN", "246810")
                .build(),
        ).execute().use { resp ->
            assertTrue(resp.code in listOf(200, 201, 204))
        }

        okHttp.newCall(
            Request.Builder().url("$davBase/davfolder/hello.txt")
                .get()
                .header("X-CopyFi-PIN", "246810")
                .build(),
        ).execute().use { resp ->
            assertEquals(200, resp.code)
            assertArrayEquals(davPayload, resp.body?.bytes())
        }

        okHttp.newCall(
            Request.Builder().url("$davBase/davfolder/hello.txt")
                .delete()
                .header("X-CopyFi-PIN", "246810")
                .build(),
        ).execute().use { resp ->
            assertEquals(204, resp.code)
        }
        assertFalse(File(shareDir, "davfolder/hello.txt").exists())
    }

    @Test
    fun parallelPushPauseAndCancelUnwrapExecutionException() {
        val paired = client.performHandshake(
            host = "127.0.0.1",
            port = port,
            selfInfo = clientSelf,
            requestedRoles = listOf("receive"),
            requireEncryption = true,
            timeoutSec = 10.0,
        )
        val data = ByteArray(16_384) { (it % 127).toByte() }
        val manifest = (1..3).map { i ->
            JobFileEntry(rel_path = "p$i.bin", name = "p$i.bin", abs_path = "p$i.bin", size = data.size.toLong())
        }
        val total = manifest.sumOf { it.size }
        val clientJobs = JobStore(clientJobsFile)

        // Test PAUSE with parallel=4
        val pauseTid = "parallel-pause-1"
        clientJobs.put(
            TransferJob(
                transfer_id = pauseTid,
                direction = "outgoing",
                kind = "push",
                peer_id = bridge.serverId,
                peer_host = "127.0.0.1",
                peer_port = port,
                session_id = paired.session_id,
                encrypted = true,
                file_count = manifest.size,
                total_bytes = total,
                files = manifest.map { it.copy() }.toMutableList(),
            ),
            forceFlush = true,
        )
        val pauseEvents = CopyOnWriteArrayList<TransferProtocolClient.TransferCallbackEvent>()
        client.sendManifestHttp(
            jobStore = clientJobs,
            transferId = pauseTid,
            host = "127.0.0.1",
            port = port,
            peerName = bridge.serverName,
            manifest = manifest.map { it.copy() },
            totalBytes = total,
            selfInfo = clientSelf,
            cancelFlag = AtomicBoolean(false),
            pauseFlag = AtomicBoolean(true),
            openStream = { ByteArrayInputStream(data) },
            computeSha = { _, _ -> "" },
            onEvent = { pauseEvents.add(it) },
            verifyChecksum = false,
            session = paired,
            parallel = 4,
            encrypt = true,
        )
        val pausedEv = pauseEvents.lastOrNull() as? TransferProtocolClient.TransferCallbackEvent.Paused
        assertNotNull("Expected Paused event for parallel push, got $pauseEvents", pausedEv)
        assertEquals("paused", pausedEv!!.payload["status"])

        // Test CANCEL with parallel=4
        val cancelTid = "parallel-cancel-1"
        clientJobs.put(
            TransferJob(
                transfer_id = cancelTid,
                direction = "outgoing",
                kind = "push",
                peer_id = bridge.serverId,
                peer_host = "127.0.0.1",
                peer_port = port,
                session_id = paired.session_id,
                encrypted = true,
                file_count = manifest.size,
                total_bytes = total,
                files = manifest.map { it.copy() }.toMutableList(),
            ),
            forceFlush = true,
        )
        val cancelEvents = CopyOnWriteArrayList<TransferProtocolClient.TransferCallbackEvent>()
        client.sendManifestHttp(
            jobStore = clientJobs,
            transferId = cancelTid,
            host = "127.0.0.1",
            port = port,
            peerName = bridge.serverName,
            manifest = manifest.map { it.copy() },
            totalBytes = total,
            selfInfo = clientSelf,
            cancelFlag = AtomicBoolean(true),
            pauseFlag = AtomicBoolean(false),
            openStream = { ByteArrayInputStream(data) },
            computeSha = { _, _ -> "" },
            onEvent = { cancelEvents.add(it) },
            verifyChecksum = false,
            session = paired,
            parallel = 4,
            encrypt = true,
        )
        val cancelledEv = cancelEvents.lastOrNull() as? TransferProtocolClient.TransferCallbackEvent.Done
        assertNotNull("Expected Done(cancelled) event for parallel push, got $cancelEvents", cancelledEv)
        assertEquals("cancelled", cancelledEv!!.payload["status"])
    }

    @Test
    fun parallelPullPauseUnwrapsExecutionException() {
        val sampleA = File(shareDir, "a.bin").apply { writeBytes(ByteArray(32_768) { 1 }) }
        val sampleB = File(shareDir, "b.bin").apply { writeBytes(ByteArray(32_768) { 2 }) }
        val entries = listOf(
            JobFileEntry(rel_path = "a.bin", name = "a.bin", abs_path = "a.bin", size = sampleA.length()),
            JobFileEntry(rel_path = "b.bin", name = "b.bin", abs_path = "b.bin", size = sampleB.length()),
        )
        val clientJobs = JobStore(clientJobsFile)
        val tid = "parallel-pull-pause-1"
        clientJobs.put(
            TransferJob(
                transfer_id = tid,
                direction = "incoming",
                kind = "pull",
                peer_host = "127.0.0.1",
                peer_port = port,
                dest_dir = clientPullDir.absolutePath,
                file_count = entries.size,
                total_bytes = entries.sumOf { it.size },
                files = entries.map { it.copy() }.toMutableList(),
            ),
            forceFlush = true,
        )
        val events = CopyOnWriteArrayList<TransferProtocolClient.TransferCallbackEvent>()
        client.pullRemoteShare(
            jobStore = clientJobs,
            transferId = tid,
            host = "127.0.0.1",
            port = port,
            peerName = bridge.serverName,
            shareId = bridge.mainShare.id,
            subpath = "",
            shareName = bridge.mainShare.name,
            destDir = clientPullDir,
            conflictPolicy = "resume",
            parallel = 4,
            pin = "246810",
            session = null,
            cancelFlag = AtomicBoolean(false),
            pauseFlag = AtomicBoolean(true),
            onEvent = { events.add(it) },
            resumeFiles = entries.map { it.copy() },
        )
        val pausedEv = events.lastOrNull() as? TransferProtocolClient.TransferCallbackEvent.Paused
        assertNotNull("Expected Paused event for parallel pull, got $events", pausedEv)
        assertEquals("paused", pausedEv!!.payload["status"])
    }

    @Test
    fun malformedRangeAndUrlEncodingAndChunkedUploadReturnCleanHttpErrors() {
        bridge.requirePin = true
        bridge.pinCode = "246810"
        val sample = File(shareDir, "range_test.txt")
        sample.writeText("0123456789abcdef")
        val okHttp = OkHttpClient()

        // Overflowing Range header returns 416 instead of crashing with NumberFormatException
        okHttp.newCall(
            Request.Builder()
                .url("http://127.0.0.1:$port/api/shares/${bridge.mainShare.id}/file?path=range_test.txt")
                .header("X-CopyFi-PIN", "246810")
                .header("Range", "bytes=999999999999999999999999999999-")
                .build(),
        ).execute().use { resp ->
            assertEquals(416, resp.code)
        }

        // Malformed URL encoding returns HTTP 400
        okHttp.newCall(
            Request.Builder()
                .url("http://127.0.0.1:$port/api/handshake/status/%ZZ")
                .build(),
        ).execute().use { resp ->
            assertEquals(400, resp.code)
        }

        // Chunked upload to share endpoint returns 411 Length Required
        val chunkedBody = object : okhttp3.RequestBody() {
            override fun contentType() = "application/octet-stream".toMediaType()
            override fun writeTo(sink: okio.BufferedSink) {
                sink.writeUtf8("hello chunked")
            }
        }
        okHttp.newCall(
            Request.Builder()
                .url("http://127.0.0.1:$port/api/shares/${bridge.mainShare.id}/upload?name=chunk.txt")
                .header("X-CopyFi-PIN", "246810")
                .post(chunkedBody)
                .build(),
        ).execute().use { resp ->
            assertEquals(411, resp.code)
        }

        // Chunked WebDAV PUT returns 411 Length Required
        okHttp.newCall(
            Request.Builder()
                .url("http://127.0.0.1:$port/dav/testshare/chunk_dav.txt")
                .header("X-CopyFi-PIN", "246810")
                .put(chunkedBody)
                .build(),
        ).execute().use { resp ->
            assertEquals(411, resp.code)
        }

        // PIN verify Set-Cookie includes HttpOnly flag
        okHttp.newCall(
            Request.Builder()
                .url("http://127.0.0.1:$port/api/pin/verify")
                .post("""{"pin":"246810","sender_name":"Test"}""".toRequestBody("application/json".toMediaType()))
                .build(),
        ).execute().use { resp ->
            assertEquals(200, resp.code)
            val setCookie = resp.header("Set-Cookie").orEmpty()
            assertTrue("Expected HttpOnly cookie attribute, got: $setCookie", setCookie.contains("HttpOnly"))
        }
    }

    /**
     * Pure-JVM ServerBridge implementation backed by TemporaryFolder dirs for hermetic integration tests.
     */
    private class TestServerBridge(
        private val incomingDir: File,
        private val shareDir: File,
        serverJobsFile: File,
        serverSessionsFile: File,
    ) : ServerBridge {
        val serverId = "win-test-server-01"
        val serverName = "CopyFi-TestServer"
        var requirePin: Boolean = false
        var pinCode: String = "123456"
        var requireHandshake: Boolean = true
        var lastDerivedSas: String = ""

        val clipboardReceived = CopyOnWriteArrayList<Pair<String, String>>()
        private val sessions = SessionStore(serverSessionsFile)
        private val jobs = JobStore(serverJobsFile)
        private val incomingSessions = ConcurrentHashMap<String, IncomingTransferSessionRuntime>()

        val mainShare = ShareConfigItem(
            id = "share-1",
            name = "TestShare",
            path = shareDir.absolutePath,
            kind = "folder",
            access = "full",
            allow_upload = true,
            enabled = true,
        )

        override fun getPublicInfo() = PublicPeerInfo(
            device_id = serverId,
            device_name = serverName,
            host = "127.0.0.1",
            share_port = 38526,
            os = "JVM-Test",
            shared_count = 1,
            require_pin = requirePin,
            require_handshake = requireHandshake,
            enc_supported = true,
        )

        override fun getSecurityPinConfig(): Triple<Boolean, String, Boolean> =
            Triple(requirePin, pinCode, requireHandshake)

        override fun isRequireWebApproval(): Boolean = false

        override fun getSession(sessionId: String): PairedSession? = sessions.get(sessionId)

        override fun validateQrToken(token: String): Boolean = true

        override fun getWebDropAsset(filename: String): ByteArray? =
            if (filename == "webdrop.html") "<html><body>CopyFi Web Drop</body></html>".toByteArray() else null

        override fun getWebDropUiVersion(): String = "1.0.0"

        override fun recordWebClient(ip: String, name: String, userAgent: String, activeTransfer: Boolean?, reconnect: Boolean, clientId: String) {}
        override fun isWebClientDisconnected(ip: String): Boolean = false
        override fun isWebClientApproved(clientId: String, ip: String): Boolean = true
        override fun requestWebApproval(clientId: String, ip: String, name: String, userAgent: String): Map<String, Any> =
            mapOf("approved" to true, "pending" to false)

        override fun registerWebSseListener(listener: WebEventListener) {}
        override fun unregisterWebSseListener(listener: WebEventListener) {}

        override fun handleHandshakeInit(body: Map<String, Any?>, senderIp: String): Map<String, Any?> {
            val peerId = body["initiator_id"]?.toString().orEmpty()
            val peerName = body["initiator_name"]?.toString().orEmpty().ifBlank { senderIp }
            val peerPort = (body["initiator_port"] as? Number)?.toInt() ?: 38526
            val pubHex = body["public_key"]?.toString().orEmpty()
            val nonceAHex = body["nonce"]?.toString().orEmpty()
            val nonceA = SecurityCrypto.hexToBytes(nonceAHex)
            val nonceB = SecurityCrypto.randomBytes(16)
            val (privB, pubB) = SecurityCrypto.dhGenerateKeypair()
            val shared = SecurityCrypto.dhComputeShared(privB, BigInteger(pubHex, 16))
            val secrets = SecurityCrypto.deriveSessionSecrets(shared, nonceA, nonceB, peerId, serverId)
            lastDerivedSas = secrets.sasCode

            @Suppress("UNCHECKED_CAST")
            val roles = (body["requested_roles"] as? List<*>)?.mapNotNull { it?.toString() } ?: listOf("receive", "browse", "send")
            val encrypted = (body["enc_supported"] as? Boolean) ?: true
            val sessionId = SecurityCrypto.randomHex(12)
            val now = System.currentTimeMillis() / 1000.0
            sessions.put(
                PairedSession(
                    session_id = sessionId,
                    peer_id = peerId,
                    peer_name = peerName,
                    peer_host = senderIp,
                    peer_port = peerPort,
                    sas_code = secrets.sasCode,
                    roles = roles,
                    encrypted = encrypted,
                    enc_key_b64 = SessionStore.encodeKey(secrets.encKey),
                    mac_key_b64 = SessionStore.encodeKey(secrets.macKey),
                    created_at = now,
                    updated_at = now,
                ),
            )
            return mapOf(
                "session_id" to sessionId,
                "status" to "pending",
                "responder_id" to serverId,
                "responder_name" to serverName,
                "responder_pub" to pubB.toString(16),
                "nonce_b" to SecurityCrypto.bytesToHex(nonceB),
                "enc_supported" to encrypted,
            )
        }

        override fun getHandshakeStatus(sessionId: String): Map<String, Any?> {
            val saved = sessions.get(sessionId)
            return if (saved != null) {
                mapOf("found" to true, "status" to "accepted", "granted_roles" to saved.roles, "encrypted" to saved.encrypted)
            } else {
                mapOf("found" to false, "status" to "unknown")
            }
        }

        override fun receiveClipboard(text: String, senderName: String, senderHost: String, transport: String) {
            clipboardReceived.add(text to senderName)
        }

        fun seedResumableIncomingJob(transferId: String, relPath: String, size: Long, sessionId: String, bytesDone: Long) {
            val job = TransferJob(
                transfer_id = transferId,
                direction = "incoming",
                kind = "receive",
                peer_host = "127.0.0.1",
                session_id = sessionId,
                encrypted = true,
                dest_dir = incomingDir.absolutePath,
                conflict_policy = "resume",
                file_count = 1,
                total_bytes = size,
                bytes_done = bytesDone,
                status = "paused",
                files = mutableListOf(JobFileEntry(rel_path = relPath, name = relPath.substringAfterLast('/'), size = size, bytes_done = bytesDone, status = "partial")),
            )
            jobs.put(job, forceFlush = true)
            incomingSessions[transferId] = IncomingTransferSessionRuntime(
                transferId = transferId,
                transport = "lan",
                peerHost = "127.0.0.1",
                destDir = incomingDir.absolutePath,
                destTreeUri = "",
                conflictPolicy = "resume",
                bytesDone = bytesDone,
                totalBytes = size,
                fileCount = 1,
            )
        }

        override fun handleIncomingOffer(offer: IncomingOfferRequest, pairedSession: PairedSession?): IncomingOfferDecision {
            if (offer.resumeTransferId.isNotBlank()) {
                val rt = getOrRestoreIncomingSession(offer.resumeTransferId)
                if (rt != null) {
                    rt.pauseFlag.set(false)
                    return IncomingOfferDecision(accepted = true, transferId = rt.transferId, resumed = true)
                }
            }
            val tid = UUID.randomUUID().toString()
            val files = offer.files.map { m ->
                val rel = PathUtils.sanitizeRelpath(m["rel_path"]?.toString())
                val sz = (m["size"] as? Number)?.toLong() ?: 0L
                JobFileEntry(rel_path = rel, name = rel.substringAfterLast('/'), size = sz)
            }.toMutableList()
            val job = TransferJob(
                transfer_id = tid,
                direction = "incoming",
                kind = "receive",
                peer_id = offer.senderId,
                peer_name = offer.senderName,
                peer_host = offer.senderHost,
                session_id = offer.sessionId,
                encrypted = offer.encrypted,
                dest_dir = incomingDir.absolutePath,
                conflict_policy = "merge",
                file_count = files.size,
                total_bytes = offer.totalBytes,
                status = "active",
                files = files,
            )
            jobs.put(job, forceFlush = true)
            incomingSessions[tid] = IncomingTransferSessionRuntime(
                transferId = tid,
                transport = offer.transport,
                peerHost = offer.senderHost,
                destDir = incomingDir.absolutePath,
                destTreeUri = "",
                conflictPolicy = "merge",
                totalBytes = offer.totalBytes,
                fileCount = files.size,
            )
            return IncomingOfferDecision(accepted = true, transferId = tid)
        }

        override fun getOrRestoreIncomingSession(transferId: String): IncomingTransferSessionRuntime? = incomingSessions[transferId]

        override fun resolveIncomingDestDir(transferId: String, relpath: String): File? = incomingSessions[transferId]?.let { File(it.destDir) }

        override fun getIncomingFileOffset(transferId: String, relpath: String, expectedSize: Long, expectedSha: String, markDone: Boolean): IncomingFileOffsetStatus {
            val rt = incomingSessions[transferId] ?: return IncomingFileOffsetStatus(ok = false, error = "Not found")
            val safeRel = PathUtils.sanitizeRelpath(relpath)
            var target = File(rt.destDir)
            for (s in safeRel.split('/')) target = File(target, s)
            if (target.exists() && PathUtils.fileMatchesExisting(target, expectedSize, expectedSha)) {
                return IncomingFileOffsetStatus(ok = true, completed = true, deduplicated = true, offset = expectedSize)
            }
            val part = File(target.parentFile, "${target.name}.copyfi.part")
            val off = if (part.exists()) minOf(part.length(), expectedSize.coerceAtLeast(part.length())) else 0L
            return IncomingFileOffsetStatus(ok = true, offset = off)
        }

        override fun recordIncomingProgress(transferId: String, relpath: String, nbytes: Long, fileBytes: Long?, forceFlush: Boolean) {
            if (fileBytes != null) jobs.updateFileProgress(transferId, relpath, fileBytes, "partial", forceFlush)
        }

        override fun recordIncomingRange(transferId: String, relpath: String, start: Long, end: Long, expectedTotal: Long): Triple<Long, Long, Boolean> =
            Triple(end, end, expectedTotal == 0L || end >= expectedTotal)

        override fun recordIncomingFileDone(transferId: String, relpath: String, savedPath: String?, finalSize: Long) {
            jobs.updateFileProgress(transferId, relpath, finalSize, "completed", true)
        }

        override fun completeIncomingTransfer(transferId: String): Map<String, Any?> {
            incomingSessions.remove(transferId)
            val j = jobs.remove(transferId)
            return mapOf("ok" to true, "bytes_done" to (j?.bytes_done ?: 0L))
        }

        override fun pauseTransfer(transferId: String, remoteInitiated: Boolean): Boolean = true
        override fun resumeIncomingTransfer(transferId: String): Map<String, Any?> = mapOf("ok" to true)
        override fun cancelTransfer(transferId: String, deleteParts: Boolean): Boolean = true

        override fun listWebInboxForClient(clientIp: String, clientId: String): List<Map<String, Any?>> = emptyList()
        override fun getWebInboxItem(itemId: String, clientIp: String, clientId: String): WebInboxItem? = null
        override fun resolveWebInboxFile(item: WebInboxItem, relPath: String): ResolvedShareFile? = null
        override fun buildWebInboxZipSources(item: WebInboxItem, subPrefix: String): Pair<String, List<ZipStoredStream.ZipSourceEntry>> = "" to emptyList()
        override fun recordWebInboxProgress(itemId: String, bytesDelta: Long, currentFile: String, fileCompletedRel: String, zipCompleted: Boolean, clientIp: String) {}
        override fun decideWebInboxItem(itemId: String, action: String, clientIp: String, clientId: String): Map<String, Any?> = mapOf("ok" to false)

        override fun getPublicShares(): List<RemoteShareSummary> = listOf(
            RemoteShareSummary(
                id = mainShare.id,
                name = mainShare.name,
                slug = "testshare",
                kind = "folder",
                access = "full",
                allow_upload = true,
                allow_delete = true,
            ),
        )

        override fun getShareByIdOrSlug(key: String): ShareConfigItem? =
            if (key == mainShare.id || key.equals("testshare", ignoreCase = true) || key == mainShare.name) mainShare else null

        private fun resolveWithinShare(subpath: String): File? {
            val rel = subpath.replace('\\', '/').trim('/')
            var target = shareDir
            if (rel.isNotEmpty()) {
                for (seg in PathUtils.sanitizeRelpath(rel).split('/')) target = File(target, seg)
            }
            return if (PathUtils.isWithinRoot(shareDir, target)) target else null
        }

        override fun listShareDirectory(share: ShareConfigItem, subpath: String): ShareListResult? {
            val dir = resolveWithinShare(subpath) ?: return null
            if (!dir.exists() || !dir.isDirectory) return null
            val entries = (dir.listFiles() ?: emptyArray()).sortedWith(compareBy({ !it.isDirectory }, { it.name.lowercase() })).map { f ->
                val rel = f.relativeTo(shareDir).path.replace('\\', '/')
                RemoteDirEntry(name = f.name, path = rel, is_dir = f.isDirectory, size = if (f.isFile) f.length() else 0L, mtime = f.lastModified() / 1000.0)
            }
            return ShareListResult(shareId = share.id, shareName = share.name, path = subpath, access = "full", allowUpload = true, allowDelete = true, isSingleFile = false, entries = entries, truncated = false)
        }

        override fun walkShare(share: ShareConfigItem, subpath: String): ShareWalkResult? {
            val target = resolveWithinShare(subpath) ?: return null
            if (!target.exists()) return null
            val items = mutableListOf<ShareWalkItem>()
            var total = 0L
            target.walkTopDown().filter { it.isFile }.forEach { f ->
                val rel = f.relativeTo(target).path.replace('\\', '/')
                val sp = f.relativeTo(shareDir).path.replace('\\', '/')
                val sz = f.length()
                total += sz
                items.add(ShareWalkItem(name = f.name, rel_path = rel, share_path = sp, size = sz))
            }
            return ShareWalkResult(isDir = target.isDirectory, truncated = false, files = items, totalBytes = total)
        }

        override fun resolveShareFile(share: ShareConfigItem, subpath: String): ResolvedShareFile? {
            val f = resolveWithinShare(subpath) ?: return null
            if (!f.exists()) return null
            return ResolvedShareFile(name = f.name, size = if (f.isFile) f.length() else 0L, lastModifiedMs = f.lastModified(), isDir = f.isDirectory, file = f)
        }

        override fun buildShareZipSources(share: ShareConfigItem, subpath: String): Pair<String, List<ZipStoredStream.ZipSourceEntry>> {
            val target = resolveWithinShare(subpath) ?: return "share.zip" to emptyList()
            val sources = target.walkTopDown().filter { it.isFile }.map { f ->
                val rel = f.relativeTo(target).path.replace('\\', '/')
                ZipStoredStream.ZipSourceEntry(rel, f.length(), f.lastModified()) { f.inputStream() }
            }.toList()
            return "${share.name}.zip" to sources
        }

        override fun handleShareUploadStream(share: ShareConfigItem, folderSubpath: String, relOrName: String, contentLen: Long, input: InputStream): Map<String, Any?> {
            val parent = resolveWithinShare(folderSubpath) ?: return mapOf("ok" to false, "error" to "Invalid path")
            val dest = resolveWithinShare(if (folderSubpath.isBlank()) relOrName else "$folderSubpath/$relOrName") ?: return mapOf("ok" to false)
            parent.mkdirs()
            dest.parentFile?.mkdirs()
            FileOutputStream(dest).use { out ->
                val buf = ByteArray(64 * 1024)
                var rem = contentLen
                while (rem > 0L) {
                    val n = input.read(buf, 0, minOf(buf.size.toLong(), rem).toInt())
                    if (n <= 0) break
                    out.write(buf, 0, n)
                    rem -= n
                }
            }
            return mapOf("ok" to true, "saved_as" to dest.name, "size" to dest.length())
        }

        override fun handleShareMkdir(share: ShareConfigItem, parentPath: String, name: String): Map<String, Any?> {
            val dir = resolveWithinShare(if (parentPath.isBlank()) name else "$parentPath/$name") ?: return mapOf("ok" to false)
            return mapOf("ok" to (dir.mkdirs() || dir.isDirectory))
        }

        override fun handleShareRename(share: ShareConfigItem, itemPath: String, newName: String): Map<String, Any?> {
            val src = resolveWithinShare(itemPath) ?: return mapOf("ok" to false)
            val dst = File(src.parentFile, PathUtils.sanitizeFilename(newName))
            return mapOf("ok" to src.renameTo(dst))
        }

        override fun handleShareDelete(share: ShareConfigItem, itemPath: String): Map<String, Any?> {
            val t = resolveWithinShare(itemPath) ?: return mapOf("ok" to false)
            return mapOf("ok" to t.deleteRecursively())
        }

        override fun handleSharePutDav(share: ShareConfigItem, subpath: String, contentLen: Long, input: InputStream): Int {
            val target = resolveWithinShare(subpath) ?: return 403
            val existed = target.exists()
            target.parentFile?.mkdirs()
            FileOutputStream(target).use { out ->
                val buf = ByteArray(32 * 1024)
                var rem = contentLen
                while (rem > 0L) {
                    val n = input.read(buf, 0, minOf(buf.size.toLong(), rem).toInt())
                    if (n <= 0) break
                    out.write(buf, 0, n)
                    rem -= n
                }
            }
            return if (existed) 204 else 201
        }

        override fun handleShareMkcolDav(share: ShareConfigItem, subpath: String): Int {
            val target = resolveWithinShare(subpath) ?: return 403
            if (target.exists()) return 405
            return if (target.mkdirs()) 201 else 409
        }

        override fun handleShareDeleteDav(share: ShareConfigItem, subpath: String): Int {
            val target = resolveWithinShare(subpath) ?: return 403
            if (!target.exists()) return 404
            return if (target.deleteRecursively()) 204 else 500
        }

        override fun handleShareMoveCopyDav(share: ShareConfigItem, srcSubpath: String, dstShare: ShareConfigItem, dstSubpath: String, isMove: Boolean): Int {
            val s = resolveWithinShare(srcSubpath) ?: return 404
            val d = resolveWithinShare(dstSubpath) ?: return 403
            val ok = if (isMove) s.renameTo(d) else s.copyRecursively(d, overwrite = true)
            return if (ok) 201 else 500
        }

        override fun listDavRootItems(): List<Triple<String, String, ResolvedShareFile>> = listOf(
            Triple("testshare", mainShare.name, ResolvedShareFile(mainShare.name, 0L, shareDir.lastModified(), true, shareDir)),
        )
    }
}
