package com.example.copyfi

import com.example.copyfi.crypto.SecurityCrypto
import com.example.copyfi.model.JobFileEntry
import com.example.copyfi.model.TransferJob
import com.example.copyfi.server.ZipStoredStream
import com.example.copyfi.store.JobStore
import com.example.copyfi.util.PathUtils
import com.example.copyfi.util.QrCodeEncoder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.math.BigInteger
import java.util.zip.ZipFile
import javax.crypto.AEADBadTagException

class SecurityCryptoAndUtilsTest {
    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun dh2048AndHkdfMatchDesktopCopyFiVector() {
        val privA = BigInteger("123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef1", 16)
        val privB = BigInteger("fedcba9876543210fedcba9876543210fedcba9876543210fedcba9876543211", 16)
        val pubA = SecurityCrypto.DH_G.modPow(privA, SecurityCrypto.DH_P)
        val pubB = SecurityCrypto.DH_G.modPow(privB, SecurityCrypto.DH_P)

        val sharedA = SecurityCrypto.dhComputeShared(privA, pubB)
        val sharedB = SecurityCrypto.dhComputeShared(privB, pubA)
        assertEquals(256, sharedA.size)
        assertArrayEquals(sharedA, sharedB)

        val nonceA = SecurityCrypto.hexToBytes("00112233445566778899aabbccddeeff")
        val nonceB = SecurityCrypto.hexToBytes("ffeeddccbbaa99887766554433221100")

        // Exact test vector produced by Desktop CopyFi copyfi/security.py
        val secretsA = SecurityCrypto.deriveSessionSecrets(sharedA, nonceA, nonceB, "android-dev-1", "win-desktop-1")
        val secretsB = SecurityCrypto.deriveSessionSecrets(sharedB, nonceA, nonceB, "win-desktop-1", "android-dev-1")

        assertEquals("a0a0586c677cb30e29c65cd7ddd26a22ee82c25a0d73da92deb60dabd868e5d9", SecurityCrypto.bytesToHex(secretsA.encKey))
        assertEquals("8e1134c34c093f59cb4fc7c051c52527179276a8a744f339161692e4180b2ca3", SecurityCrypto.bytesToHex(secretsA.macKey))
        assertEquals("022-465", secretsA.sasCode)
        assertEquals(secretsA.sasCode, secretsB.sasCode)
        assertArrayEquals(secretsA.encKey, secretsB.encKey)
        assertArrayEquals(secretsA.macKey, secretsB.macKey)

        val sig = SecurityCrypto.signRequest(secretsA.macKey, "sess42", "1700000000.125", "POST", "/api/transfer/offer")
        assertEquals("1f04bbf66ed09b25f76b326dda5ada43fe7061d55bb006d14fe591aa481b923a", sig)
        assertTrue(SecurityCrypto.verifyRequest(secretsB.macKey, "sess42", "1700000000.125", "post", "/api/transfer/offer", sig, maxSkewSeconds = 60.0, nowSeconds = 1700000010.0))
        assertFalse(SecurityCrypto.verifyRequest(secretsB.macKey, "sess42", "1700000000.125", "POST", "/api/transfer/offer", sig, maxSkewSeconds = 5.0, nowSeconds = 1700000010.0))
        assertFalse(SecurityCrypto.verifyRequest(secretsB.macKey, "sess42", "1700000000.125", "POST", "/api/shares", sig, maxSkewSeconds = 60.0, nowSeconds = 1700000010.0))
    }

    @Test(expected = IllegalArgumentException::class)
    fun dhComputeSharedRejectsSmallInvalidPublicKey() {
        val (priv, _) = SecurityCrypto.dhGenerateKeypair()
        SecurityCrypto.dhComputeShared(priv, BigInteger.ONE)
    }

    @Test
    fun aesGcmEncryptDecryptRoundtripAndTamperChecks() {
        val key = SecurityCrypto.randomBytes(32)
        val plaintext = ByteArray(150_000) { (it * 31 + 7).toByte() }
        val aad = "tid-9|folder/archive.tar|4194304".toByteArray(Charsets.UTF_8)

        val enc = SecurityCrypto.encryptBlock(key, plaintext, aad)
        assertEquals(24, enc.nonceHex.length)
        assertEquals(32, enc.tagHex.length)
        val dec = SecurityCrypto.decryptBlock(key, enc.nonceHex, enc.tagHex, enc.ciphertext, aad)
        assertArrayEquals(plaintext, dec)

        // Wrong AAD must fail AEAD authentication
        var aadFailed = false
        try {
            SecurityCrypto.decryptBlock(key, enc.nonceHex, enc.tagHex, enc.ciphertext, "tid-9|folder/other.tar|4194304".toByteArray())
        } catch (_: AEADBadTagException) {
            aadFailed = true
        }
        assertTrue("Expected AEADBadTagException on modified AAD", aadFailed)

        // Empty plaintext block must also round-trip cleanly
        val emptyEnc = SecurityCrypto.encryptBlock(key, ByteArray(0), aad)
        assertEquals(0, SecurityCrypto.decryptBlock(key, emptyEnc.nonceHex, emptyEnc.tagHex, emptyEnc.ciphertext, aad).size)
    }

    @Test
    fun pathSanitizationPreventsTraversalAndHandlesConflictPolicies() {
        assertEquals("_CON.txt", PathUtils.sanitizeFilename("CON.txt"))
        assertEquals("hello_world_.txt", PathUtils.sanitizeFilename("hello:world?.txt"))
        assertEquals("C/Users/docs/report.pdf", PathUtils.sanitizeRelpath("C:\\Users\\..\\docs\\./report.pdf"))
        assertEquals("etc/passwd", PathUtils.sanitizeRelpath("../../etc/passwd"))

        val base = tmp.newFolder("dest")
        val existing = File(base, "photo.jpg")
        existing.writeText("v1")

        val (skipFile, skipAction) = PathUtils.resolveDestinationPath(base, "photo.jpg", conflictPolicy = "skip")
        assertEquals("skip", skipAction)
        assertEquals(existing.canonicalPath, skipFile?.canonicalPath)

        val (renameFile, renameAction) = PathUtils.resolveDestinationPath(base, "photo.jpg", conflictPolicy = "rename")
        assertEquals("write", renameAction)
        assertEquals("photo (1).jpg", renameFile?.name)

        val (mergeFile, mergeAction) = PathUtils.resolveDestinationPath(base, "sub/new.txt", conflictPolicy = "merge")
        assertEquals("write", mergeAction)
        assertTrue(PathUtils.isWithinRoot(base, mergeFile!!))
    }

    @Test
    fun qrEncoderProducesValidIsoFinderAndDimensionMatrix() {
        val matShort = QrCodeEncoder.encodeMatrix("HELLO")
        assertEquals(21, matShort.size) // Version 1 is 21x21
        assertEquals(21, matShort[0].size)
        // Top-left 7x7 finder outer border must be dark, inner 1-ring light, 3x3 core dark
        assertTrue(matShort[0][0])
        assertFalse(matShort[1][1])
        assertTrue(matShort[3][3])
        // Separator ring around finder at row/col 7 is light
        for (i in 0..7) {
            assertFalse(matShort[7][i])
            assertFalse(matShort[i][7])
        }

        val url = "http://192.168.1.42:38526/?t=abcdef0123456789&pin=654321"
        val matUrl = QrCodeEncoder.encodeMatrix(url)
        assertTrue(matUrl.size in listOf(29, 33, 37, 41, 45))
        assertEquals(matUrl.size, matUrl[0].size)
    }

    @Test
    fun zipStoredStreamExactSizeAndRangeSplicingMatchesZipInputStream() {
        val payloadA = "CopyFi multi-device stream test A\n".repeat(400).toByteArray(Charsets.UTF_8)
        val payloadB = ByteArray(12345) { (it * 13).toByte() }
        val sources = listOf(
            ZipStoredStream.ZipSourceEntry("folder/readme.txt", payloadA.size.toLong(), 1_700_000_000_000L) {
                ByteArrayInputStream(payloadA)
            },
            ZipStoredStream.ZipSourceEntry("folder/empty.bin", 0L, 1_700_000_000_000L) {
                ByteArrayInputStream(ByteArray(0))
            },
            ZipStoredStream.ZipSourceEntry("folder/data.bin", payloadB.size.toLong(), 1_700_000_000_000L) {
                ByteArrayInputStream(payloadB)
            },
        )
        val zipStream = ZipStoredStream(sources)
        assertTrue(zipStream.totalSize > payloadA.size + payloadB.size)

        // Fetch ZIP in two disjoint HTTP-style byte ranges to verify stateless Range resume
        val splitPoint = zipStream.totalSize / 2
        val combined = ByteArrayOutputStream()
        zipStream.writeRange(0L, splitPoint - 1L) { buf, off, len -> combined.write(buf, off, len) }
        zipStream.writeRange(splitPoint, zipStream.totalSize - 1L) { buf, off, len -> combined.write(buf, off, len) }
        val bytes = combined.toByteArray()
        assertEquals(zipStream.totalSize.toInt(), bytes.size)

        val zipOut = File(tmp.root, "spliced.zip")
        zipOut.writeBytes(bytes)
        val extracted = linkedMapOf<String, ByteArray>()
        ZipFile(zipOut).use { zf ->
            val en = zf.entries()
            while (en.hasMoreElements()) {
                val entry = en.nextElement()
                extracted[entry.name] = zf.getInputStream(entry).use { it.readBytes() }
            }
        }
        assertArrayEquals(payloadA, extracted["folder/readme.txt"])
        assertArrayEquals(ByteArray(0), extracted["folder/empty.bin"])
        assertArrayEquals(payloadB, extracted["folder/data.bin"])
    }

    @Test
    fun jobStorePersistsAndRecoversActiveJobsAsInterruptedOnRestart() {
        val jobsFile = File(tmp.root, "jobs.json")
        val store1 = JobStore(jobsFile)
        store1.put(
            TransferJob(
                transfer_id = "t-active",
                remote_tid = "r-1",
                direction = "outgoing",
                kind = "push",
                peer_id = "p1",
                peer_name = "Desktop-PC",
                file_count = 1,
                total_bytes = 1000L,
                status = "active",
                files = mutableListOf(JobFileEntry(rel_path = "a.bin", name = "a.bin", size = 1000L)),
            ),
            forceFlush = true,
        )
        store1.updateFileProgress("t-active", "a.bin", 450L, status = "partial", forceFlush = true)
        store1.put(
            TransferJob(
                transfer_id = "t-paused",
                direction = "outgoing",
                kind = "push",
                peer_id = "p1",
                status = "paused",
            ),
            forceFlush = true,
        )

        // Simulate fresh app restart reading persisted jobs.json
        val store2 = JobStore(jobsFile)
        val recovered = store2.get("t-active")
        assertNotNull(recovered)
        assertEquals("interrupted", recovered!!.status)
        assertEquals(450L, recovered.bytes_done)
        assertEquals("paused", store2.get("t-paused")?.status)
        assertEquals(2, store2.listResumable().size)
    }
}
