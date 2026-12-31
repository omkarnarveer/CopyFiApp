package com.example.copyfi.util

import android.content.Context
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.os.storage.StorageManager
import com.example.copyfi.CopyFiConstants
import com.example.copyfi.model.StorageVolumeInfo
import java.io.File
import java.io.FileInputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

object PathUtils {
    private val WINDOWS_RESERVED_NAMES = buildSet {
        addAll(listOf("CON", "PRN", "AUX", "NUL"))
        for (i in 1..9) {
            add("COM$i")
            add("LPT$i")
        }
    }

    private val INVALID_FILENAME_REGEX = Regex("""[<>:"/\\|?*\u0000-\u001f]""")

    fun sanitizeFilename(name: String?, fallback: String = "file"): String {
        var cleaned = INVALID_FILENAME_REGEX.replace(name.orEmpty(), "_")
        cleaned = cleaned.trim().trimEnd('.', ' ')
        if (cleaned.isEmpty() || cleaned == "." || cleaned == "..") return fallback
        val stem = cleaned.substringBefore('.').uppercase(Locale.US)
        if (stem in WINDOWS_RESERVED_NAMES) {
            cleaned = "_$cleaned"
        }
        return cleaned.take(200)
    }

    fun sanitizeRelpath(relpath: String?): String {
        var raw = relpath.orEmpty().replace('\\', '/').trim().trimStart('/')
        if (raw.length >= 2 && raw[1] == ':' && raw[0].isLetter()) {
            raw = raw[0] + "/" + raw.substring(2).trimStart('/')
        }
        val parts = mutableListOf<String>()
        for (seg in raw.split('/')) {
            val part = seg.trim()
            if (part.isEmpty() || part == "." || part == "..") continue
            parts.add(sanitizeFilename(part, fallback = "item"))
        }
        return if (parts.isEmpty()) "file" else parts.joinToString("/")
    }

    fun isWithinRoot(root: File, candidate: File): Boolean {
        return try {
            val r = root.canonicalPath
            val c = candidate.canonicalPath
            c == r || c.startsWith(r + File.separator)
        } catch (_: Exception) {
            false
        }
    }

    fun resolveDestinationPath(
        baseDir: File,
        relpath: String,
        conflictPolicy: String = "merge",
    ): Pair<File?, String> {
        val safeRel = sanitizeRelpath(relpath)
        var target = baseDir
        for (seg in safeRel.split('/')) {
            target = File(target, seg)
        }
        if (!isWithinRoot(baseDir, target)) {
            throw IllegalArgumentException("Resolved path escapes destination directory")
        }
        target.parentFile?.mkdirs()
        if (!target.exists()) return target to "write"
        if (conflictPolicy in setOf("merge", "overwrite", "resume")) return target to "write"
        if (conflictPolicy == "skip") return target to "skip"

        val parent = target.parentFile ?: baseDir
        val fullName = target.name
        val dotIdx = fullName.lastIndexOf('.')
        val stem = if (dotIdx > 0) fullName.substring(0, dotIdx) else fullName
        val ext = if (dotIdx > 0) fullName.substring(dotIdx) else ""
        var idx = 1
        while (true) {
            val cand = File(parent, "$stem ($idx)$ext")
            if (!cand.exists()) return cand to "write"
            idx++
        }
    }

    fun fileMatchesExisting(
        existing: File,
        expectedSize: Long,
        expectedSha256: String = "",
    ): Boolean {
        if (!existing.exists() || !existing.isFile) return false
        if (existing.length() != expectedSize) return false
        if (expectedSha256.isNotBlank()) {
            return try {
                computeSha256(existing).equals(expectedSha256, ignoreCase = true)
            } catch (_: Exception) {
                false
            }
        }
        return true
    }

    fun computeSha256(file: File, cancelFlag: AtomicBoolean? = null): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(1024 * 1024)
        FileInputStream(file).use { fis ->
            while (true) {
                if (cancelFlag?.get() == true) throw InterruptedException("Cancelled")
                val n = fis.read(buf)
                if (n <= 0) break
                digest.update(buf, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    fun formatBytes(num: Long): String {
        var n = num.coerceAtLeast(0L).toDouble()
        val units = arrayOf("B", "KB", "MB", "GB", "TB", "PB")
        for (u in units) {
            if (n < 1024.0 || u == "PB") {
                return if (u == "B") "${n.toInt()} B" else String.format(Locale.US, "%.1f %s", n, u)
            }
            n /= 1024.0
        }
        return String.format(Locale.US, "%.1f PB", n)
    }

    fun formatSpeed(bytesPerSec: Double): String = "${formatBytes(bytesPerSec.toLong().coerceAtLeast(0L))}/s"

    fun formatEta(seconds: Double): String {
        val s = seconds.toLong().coerceAtLeast(0L)
        if (s == 0L) return "—"
        if (s < 60L) return "${s}s"
        val m = s / 60L
        return if (m < 60L) "${m}m ${s % 60L}s" else "${m / 60L}h ${m % 60L}m"
    }

    fun guessMime(filename: String): String {
        val ext = filename.substringAfterLast('.', "").lowercase(Locale.US)
        return when (ext) {
            "html", "htm" -> "text/html; charset=utf-8"
            "css" -> "text/css; charset=utf-8"
            "js" -> "application/javascript; charset=utf-8"
            "json" -> "application/json; charset=utf-8"
            "txt", "md", "log", "csv", "ini", "xml" -> "text/plain; charset=utf-8"
            "png" -> "image/png"
            "jpg", "jpeg" -> "image/jpeg"
            "gif" -> "image/gif"
            "webp" -> "image/webp"
            "svg" -> "image/svg+xml"
            "bmp" -> "image/bmp"
            "mp4", "m4v" -> "video/mp4"
            "webm" -> "video/webm"
            "mov" -> "video/quicktime"
            "mkv" -> "video/x-matroska"
            "mp3" -> "audio/mpeg"
            "wav" -> "audio/wav"
            "m4a" -> "audio/mp4"
            "ogg" -> "audio/ogg"
            "flac" -> "audio/flac"
            "pdf" -> "application/pdf"
            "zip" -> "application/zip"
            "apk" -> "application/vnd.android.package-archive"
            else -> "application/octet-stream"
        }
    }

    data class NetInterfaceInfo(
        val name: String,
        val ip: String,
        val broadcast: String,
        val prefixLength: Int,
        val isWifi: Boolean,
        val score: Int,
    )

    fun listNetworkInterfaces(): List<NetInterfaceInfo> {
        val out = mutableListOf<NetInterfaceInfo>()
        try {
            val ifaces = NetworkInterface.getNetworkInterfaces() ?: return out
            while (ifaces.hasMoreElements()) {
                val nif = ifaces.nextElement()
                if (!nif.isUp || nif.isLoopback || nif.isVirtual) continue
                val lname = (nif.name + " " + nif.displayName).lowercase(Locale.US)
                if (lname.contains("tun") || lname.contains("tap") || lname.contains("rmnet") || lname.contains("ccmni")) {
                    // Skip VPN tunnels and cellular data interfaces unless no Wi-Fi exists
                    continue
                }
                for (ia in nif.interfaceAddresses) {
                    val addr = ia.address
                    if (addr !is Inet4Address || addr.isLoopbackAddress || addr.isLinkLocalAddress || addr.isMulticastAddress) continue
                    val ip = addr.hostAddress ?: continue
                    val prefix = ia.networkPrefixLength.toInt().coerceIn(8, 30)
                    val bcast = ia.broadcast?.hostAddress ?: computeBroadcast(ip, prefix)
                    val isWifi = lname.contains("wlan") || lname.contains("wifi") || lname.contains("ap")
                    var score = 50
                    if (isWifi) score += 30
                    if (ip.startsWith("192.168.")) score += 20
                    else if (ip.startsWith("10.")) score += 12
                    else if (ip.startsWith("172.")) score += 8
                    out.add(NetInterfaceInfo(nif.displayName ?: nif.name, ip, bcast, prefix, isWifi, score))
                }
            }
        } catch (_: Exception) {
        }
        if (out.isEmpty()) {
            // Fallback: include any non-loopback IPv4 even if mobile/tethered
            try {
                val ifaces = NetworkInterface.getNetworkInterfaces()
                while (ifaces != null && ifaces.hasMoreElements()) {
                    val nif = ifaces.nextElement()
                    if (!nif.isUp || nif.isLoopback) continue
                    for (ia in nif.interfaceAddresses) {
                        val addr = ia.address
                        if (addr is Inet4Address && !addr.isLoopbackAddress && !addr.isLinkLocalAddress) {
                            val ip = addr.hostAddress ?: continue
                            val prefix = ia.networkPrefixLength.toInt().coerceIn(8, 30)
                            out.add(NetInterfaceInfo(nif.name, ip, ia.broadcast?.hostAddress ?: computeBroadcast(ip, prefix), prefix, false, 10))
                        }
                    }
                }
            } catch (_: Exception) {
            }
        }
        return out.sortedByDescending { it.score }
    }

    fun getPrimaryIpv4(): String {
        return listNetworkInterfaces().firstOrNull()?.ip ?: "127.0.0.1"
    }

    fun computeBroadcast(ip: String, prefix: Int): String {
        return try {
            val bytes = InetAddress.getByName(ip).address
            val ipInt = ((bytes[0].toInt() and 0xFF) shl 24) or
                ((bytes[1].toInt() and 0xFF) shl 16) or
                ((bytes[2].toInt() and 0xFF) shl 8) or
                (bytes[3].toInt() and 0xFF)
            val mask = if (prefix == 0) 0 else (-1 shl (32 - prefix))
            val bcast = ipInt or mask.inv()
            "${(bcast ushr 24) and 0xFF}.${(bcast ushr 16) and 0xFF}.${(bcast ushr 8) and 0xFF}.${bcast and 0xFF}"
        } catch (_: Exception) {
            "255.255.255.255"
        }
    }

    fun defaultReceiveDir(context: Context): File {
        val publicDownloads = try {
            @Suppress("DEPRECATION")
            val dl = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            File(dl, CopyFiConstants.APP_NAME).apply { mkdirs() }
        } catch (_: Exception) {
            null
        }
        if (publicDownloads != null && publicDownloads.exists() && publicDownloads.canWrite()) {
            return publicDownloads
        }
        val appExternal = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
        if (appExternal != null) {
            val dir = File(appExternal, CopyFiConstants.APP_NAME)
            if (dir.mkdirs() || dir.exists()) return dir
        }
        return File(context.filesDir, "Received").apply { mkdirs() }
    }

    fun defaultDeviceName(): String {
        val model = (Build.MODEL ?: "").trim()
        val manufacturer = (Build.MANUFACTURER ?: "").trim()
        val raw = when {
            model.isNotBlank() && manufacturer.isNotBlank() && !model.startsWith(manufacturer, ignoreCase = true) ->
                "$manufacturer $model"
            model.isNotBlank() -> model
            else -> "CopyFi-Android"
        }
        return raw.take(48)
    }

    fun getFreeSpaceBytes(path: String): Long {
        return try {
            var f = File(path)
            while (!f.exists()) {
                f = f.parentFile ?: break
            }
            val sf = StatFs(f.absolutePath)
            sf.availableBytes
        } catch (_: Exception) {
            0L
        }
    }

    fun listStorageVolumes(context: Context): List<StorageVolumeInfo> {
        val out = mutableListOf<StorageVolumeInfo>()
        try {
            val sm = context.getSystemService(Context.STORAGE_SERVICE) as? StorageManager
            if (sm != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                for (vol in sm.storageVolumes) {
                    val dir = vol.directory ?: continue
                    if (!dir.exists()) continue
                    val sf = try { StatFs(dir.absolutePath) } catch (_: Exception) { continue }
                    val total = sf.totalBytes
                    val free = sf.availableBytes
                    val used = (total - free).coerceAtLeast(0L)
                    out.add(
                        StorageVolumeInfo(
                            id = vol.uuid ?: "primary",
                            name = vol.getDescription(context) ?: if (vol.isPrimary) "Internal Shared Storage" else "External Storage",
                            path = dir.absolutePath,
                            fileSystem = if (vol.isPrimary) "F2FS / Scoped" else "exFAT / FAT32",
                            isRemovable = vol.isRemovable,
                            totalBytes = total,
                            freeBytes = free,
                            usedBytes = used,
                        ),
                    )
                }
            }
        } catch (_: Exception) {
        }
        if (out.isEmpty()) {
            @Suppress("DEPRECATION")
            val root = Environment.getExternalStorageDirectory()
            if (root != null && root.exists()) {
                try {
                    val sf = StatFs(root.absolutePath)
                    val total = sf.totalBytes
                    val free = sf.availableBytes
                    out.add(
                        StorageVolumeInfo(
                            id = "primary",
                            name = "Internal Shared Storage",
                            path = root.absolutePath,
                            fileSystem = "Android Storage",
                            isRemovable = false,
                            totalBytes = total,
                            freeBytes = free,
                            usedBytes = (total - free).coerceAtLeast(0L),
                        ),
                    )
                } catch (_: Exception) {
                }
            }
        }
        return out
    }
}
