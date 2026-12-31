package com.example.copyfi.crypto

import java.math.BigInteger
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * RFC 3526 Group 14 DH-2048 Handshake + HKDF-SHA256 + 6-digit SAS + HMAC-SHA256 + AES-256-GCM.
 * Byte-for-byte compatible with CopyFi Desktop (copyfi/security.py).
 */
object SecurityCrypto {
    private const val DH_PRIME_HEX =
        "FFFFFFFFFFFFFFFFC90FDAA22168C234C4C6628B80DC1CD1" +
            "29024E088A67CC74020BBEA63B139B22514A08798E3404DD" +
            "EF9519B3CD3A431B302B0A6DF25F14374FE1356D6D51C245" +
            "E485B576625E7EC6F44C42E9A637ED6B0BFF5CB6F406B7ED" +
            "EE386BFB5A899FA5AE9F24117C4B1FE649286651ECE45B3D" +
            "C2007CB8A163BF0598DA48361C55D39A69163FA8FD24CF5F" +
            "83655D23DCA3AD961C62F356208552BB9ED529077096966D" +
            "670C354E4ABC9804F1746C08CA18217C32905E462E36CE3B" +
            "E39E772C180E86039B2783A2EC07A28FB5C55DF06F4C52C9" +
            "DE2BCBF6955817183995497CEA956AE515D2261898FA0510" +
            "15728E5A8AACAA68FFFFFFFFFFFFFFFF"

    val DH_P: BigInteger = BigInteger(DH_PRIME_HEX, 16)
    val DH_G: BigInteger = BigInteger.valueOf(2L)
    val DH_MIN_PUB: BigInteger = BigInteger.valueOf(2L)
    val DH_MAX_PUB: BigInteger = DH_P.subtract(BigInteger.valueOf(2L))

    private val random = SecureRandom()

    data class DerivedSecrets(
        val encKey: ByteArray,
        val macKey: ByteArray,
        val sasCode: String,
    )

    data class EncryptedBlock(
        val nonceHex: String,
        val tagHex: String,
        val ciphertext: ByteArray,
    )

    fun dhGenerateKeypair(): Pair<BigInteger, BigInteger> {
        val privBytes = ByteArray(32)
        random.nextBytes(privBytes)
        val priv = BigInteger(1, privBytes).setBit(255)
        val pub = DH_G.modPow(priv, DH_P)
        return priv to pub
    }

    fun dhComputeShared(priv: BigInteger, peerPub: BigInteger): ByteArray {
        require(peerPub >= DH_MIN_PUB && peerPub <= DH_MAX_PUB) {
            "Invalid Diffie-Hellman public key"
        }
        val sharedInt = peerPub.modPow(priv, DH_P)
        val raw = sharedInt.toByteArray()
        val out = ByteArray(256)
        if (raw.size >= 256) {
            System.arraycopy(raw, raw.size - 256, out, 0, 256)
        } else {
            System.arraycopy(raw, 0, out, 256 - raw.size, raw.size)
        }
        return out
    }

    fun hkdfSha256(ikm: ByteArray, salt: ByteArray, info: ByteArray, length: Int): ByteArray {
        val effectiveSalt = if (salt.isEmpty()) ByteArray(32) else salt
        val prk = hmacSha256(effectiveSalt, ikm)
        val out = ByteArray(length)
        var t = ByteArray(0)
        var offset = 0
        var counter = 1
        while (offset < length) {
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(prk, "HmacSHA256"))
            mac.update(t)
            mac.update(info)
            mac.update(counter.toByte())
            t = mac.doFinal()
            val take = minOf(t.size, length - offset)
            System.arraycopy(t, 0, out, offset, take)
            offset += take
            counter++
        }
        return out
    }

    fun deriveSessionSecrets(
        sharedSecret: ByteArray,
        nonceA: ByteArray,
        nonceB: ByteArray,
        idA: String,
        idB: String,
    ): DerivedSecrets {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(nonceA)
        digest.update('|'.code.toByte())
        digest.update(nonceB)
        val salt = digest.digest()

        val sortedIds = listOf(idA, idB).sorted().joinToString("|")
        val info = ("CopyFi-v2-Handshake|$sortedIds").toByteArray(Charsets.UTF_8)
        val material = hkdfSha256(sharedSecret, salt, info, 68)
        val encKey = material.copyOfRange(0, 32)
        val macKey = material.copyOfRange(32, 64)

        val sasUnsigned =
            ((material[64].toLong() and 0xFFL) shl 24) or
                ((material[65].toLong() and 0xFFL) shl 16) or
                ((material[66].toLong() and 0xFFL) shl 8) or
                (material[67].toLong() and 0xFFL)
        val sasInt = (sasUnsigned % 1_000_000L).toInt()
        val sasCode = String.format(Locale.US, "%03d-%03d", sasInt / 1000, sasInt % 1000)
        return DerivedSecrets(encKey = encKey, macKey = macKey, sasCode = sasCode)
    }

    fun signRequest(
        macKey: ByteArray,
        sessionId: String,
        ts: String,
        method: String,
        pathOnly: String,
    ): String {
        val msg = "$sessionId|$ts|${method.uppercase(Locale.US)}|$pathOnly".toByteArray(Charsets.UTF_8)
        return bytesToHex(hmacSha256(macKey, msg))
    }

    fun verifyRequest(
        macKey: ByteArray,
        sessionId: String,
        ts: String,
        method: String,
        pathOnly: String,
        sig: String,
        maxSkewSeconds: Double = 600.0,
        nowSeconds: Double = System.currentTimeMillis() / 1000.0,
    ): Boolean {
        if (sig.isBlank() || ts.isBlank()) return false
        val tsVal = ts.toDoubleOrNull() ?: return false
        if (kotlin.math.abs(nowSeconds - tsVal) > maxSkewSeconds) return false
        val expected = signRequest(macKey, sessionId, ts, method, pathOnly)
        return constantTimeEquals(
            expected.toByteArray(Charsets.US_ASCII),
            sig.trim().lowercase(Locale.US).toByteArray(Charsets.US_ASCII),
        )
    }

    fun encryptBlock(
        key: ByteArray,
        plaintext: ByteArray,
        aad: ByteArray = ByteArray(0),
    ): EncryptedBlock {
        val nonce = ByteArray(12)
        random.nextBytes(nonce)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
        if (aad.isNotEmpty()) {
            cipher.updateAAD(aad)
        }
        val combined = cipher.doFinal(plaintext)
        val ctLen = combined.size - 16
        val ct = combined.copyOfRange(0, ctLen)
        val tag = combined.copyOfRange(ctLen, combined.size)
        return EncryptedBlock(
            nonceHex = bytesToHex(nonce),
            tagHex = bytesToHex(tag),
            ciphertext = ct,
        )
    }

    fun decryptBlock(
        key: ByteArray,
        nonceHex: String,
        tagHex: String,
        ciphertext: ByteArray,
        aad: ByteArray = ByteArray(0),
    ): ByteArray {
        val nonce = hexToBytes(nonceHex)
        val tag = hexToBytes(tagHex)
        require(nonce.size == 12 && tag.size == 16) { "Invalid AES-256-GCM nonce or tag length" }
        val combined = ByteArray(ciphertext.size + 16)
        System.arraycopy(ciphertext, 0, combined, 0, ciphertext.size)
        System.arraycopy(tag, 0, combined, ciphertext.size, 16)

        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
        if (aad.isNotEmpty()) {
            cipher.updateAAD(aad)
        }
        return cipher.doFinal(combined)
    }

    fun hmacSha256(key: ByteArray, msg: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(msg)
    }

    fun constantTimeEquals(a: ByteArray, b: ByteArray): Boolean {
        return MessageDigest.isEqual(a, b)
    }

    fun randomBytes(count: Int): ByteArray {
        val b = ByteArray(count)
        random.nextBytes(b)
        return b
    }

    fun randomHex(byteCount: Int): String = bytesToHex(randomBytes(byteCount))

    fun bytesToHex(bytes: ByteArray): String {
        val chars = CharArray(bytes.size * 2)
        val hexDigits = "0123456789abcdef"
        for (i in bytes.indices) {
            val v = bytes[i].toInt() and 0xFF
            chars[i * 2] = hexDigits[v ushr 4]
            chars[i * 2 + 1] = hexDigits[v and 0x0F]
        }
        return String(chars)
    }

    fun hexToBytes(hex: String): ByteArray {
        val clean = hex.trim()
        require(clean.length % 2 == 0) { "Invalid hex string length" }
        val out = ByteArray(clean.length / 2)
        for (i in out.indices) {
            val hi = Character.digit(clean[i * 2], 16)
            val lo = Character.digit(clean[i * 2 + 1], 16)
            require(hi >= 0 && lo >= 0) { "Invalid hex character" }
            out[i] = ((hi shl 4) or lo).toByte()
        }
        return out
    }

    fun formatTimestampSeconds(): String =
        String.format(Locale.US, "%.3f", System.currentTimeMillis() / 1000.0)
}
