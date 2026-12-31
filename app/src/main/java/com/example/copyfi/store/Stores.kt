package com.example.copyfi.store

import com.example.copyfi.CopyFiConstants
import com.example.copyfi.crypto.SecurityCrypto
import com.example.copyfi.model.AppConfig
import com.example.copyfi.model.PairedSession
import com.example.copyfi.model.TransferHistoryItem
import com.example.copyfi.model.TransferJob
import com.example.copyfi.model.WebInboxItem
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.reflect.TypeToken
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID

internal object AtomicJson {
    val gson: Gson = GsonBuilder().setPrettyPrinting().create()
    val compactGson: Gson = GsonBuilder().create()

    fun write(file: File, content: String) {
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, "${file.name}.tmp")
        FileOutputStream(tmp).use { fos ->
            fos.write(content.toByteArray(Charsets.UTF_8))
            fos.flush()
            fos.fd.sync()
        }
        try {
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (_: Exception) {
            if (!tmp.renameTo(file)) {
                tmp.copyTo(file, overwrite = true)
                tmp.delete()
            }
        }
    }
}

class ConfigStore(
    private val file: File,
    private val defaultReceiveDirProvider: () -> String,
    private val defaultDeviceNameProvider: () -> String,
) {
    private val lock = Any()
    private val random = SecureRandom()
    private var current: AppConfig = load()

    private fun makeDefault(): AppConfig {
        val devId = UUID.randomUUID().toString()
        val color = CopyFiConstants.AVATAR_PALETTE[kotlin.math.abs(devId.hashCode()) % CopyFiConstants.AVATAR_PALETTE.size]
        val pin = (100000 + random.nextInt(900000)).toString()
        return AppConfig(
            device_id = devId,
            device_name = defaultDeviceNameProvider(),
            avatar_color = color,
            receive_dir = defaultReceiveDirProvider(),
            pin_code = pin,
        )
    }

    private fun load(): AppConfig {
        synchronized(lock) {
            val base = makeDefault()
            if (!file.exists()) {
                saveLocked(base)
                return base
            }
            return try {
                val parsed = AtomicJson.gson.fromJson(file.readText(Charsets.UTF_8), AppConfig::class.java)
                    ?: base
                val normalized = parsed.copy(
                    device_id = parsed.device_id.ifBlank { base.device_id },
                    device_name = parsed.device_name.ifBlank { base.device_name }.take(48),
                    avatar_color = parsed.avatar_color.ifBlank { base.avatar_color },
                    receive_dir = parsed.receive_dir.ifBlank { base.receive_dir },
                    pin_code = parsed.pin_code.ifBlank { base.pin_code },
                    share_port = if (parsed.share_port in 1024..65535) parsed.share_port else CopyFiConstants.DEFAULT_SHARE_PORT,
                    discovery_port = if (parsed.discovery_port in 1024..65535) parsed.discovery_port else CopyFiConstants.DEFAULT_DISCOVERY_PORT,
                    parallel_transfers = parsed.parallel_transfers.coerceIn(1, 8),
                    qr_rotate_seconds = parsed.qr_rotate_seconds.coerceIn(10, 120),
                    conflict_policy = if (parsed.conflict_policy in setOf("merge", "resume", "rename", "overwrite", "skip")) parsed.conflict_policy else "merge",
                    theme = if (parsed.theme in setOf("system", "light", "dark")) parsed.theme else "system",
                )
                saveLocked(normalized)
                normalized
            } catch (_: Exception) {
                saveLocked(base)
                base
            }
        }
    }

    private fun saveLocked(cfg: AppConfig) {
        try {
            AtomicJson.write(file, AtomicJson.gson.toJson(cfg))
        } catch (_: Exception) {
        }
    }

    fun snapshot(): AppConfig = synchronized(lock) { current }

    fun update(transform: (AppConfig) -> AppConfig): AppConfig = synchronized(lock) {
        current = transform(current)
        saveLocked(current)
        current
    }
}

class SessionStore(private val file: File) {
    private val lock = Any()
    private val sessions = linkedMapOf<String, PairedSession>()

    init {
        load()
    }

    private fun load() {
        synchronized(lock) {
            sessions.clear()
            if (!file.exists()) return
            try {
                val type = object : TypeToken<Map<String, PairedSession>>() {}.type
                val map: Map<String, PairedSession>? = AtomicJson.gson.fromJson(file.readText(Charsets.UTF_8), type)
                if (map != null) sessions.putAll(map)
            } catch (_: Exception) {
            }
        }
    }

    private fun saveLocked() {
        try {
            AtomicJson.write(file, AtomicJson.gson.toJson(sessions))
        } catch (_: Exception) {
        }
    }

    fun put(session: PairedSession): PairedSession = synchronized(lock) {
        sessions[session.session_id] = session
        saveLocked()
        session
    }

    fun get(sessionId: String): PairedSession? = synchronized(lock) { sessions[sessionId] }

    fun findByPeer(peerId: String): PairedSession? = synchronized(lock) {
        sessions.values
            .filter { it.peer_id == peerId }
            .maxByOrNull { maxOf(it.updated_at, it.created_at) }
    }

    fun findByHost(host: String, port: Int? = null): PairedSession? = synchronized(lock) {
        sessions.values
            .filter { it.peer_host == host && (port == null || it.peer_port == port) }
            .maxByOrNull { maxOf(it.updated_at, it.created_at) }
    }

    fun remove(sessionId: String): Boolean = synchronized(lock) {
        val removed = sessions.remove(sessionId) != null
        if (removed) saveLocked()
        removed
    }

    fun listAll(): List<PairedSession> = synchronized(lock) {
        sessions.values.sortedByDescending { it.created_at }
    }

    companion object {
        fun getKeys(session: PairedSession): Pair<ByteArray, ByteArray> {
            val dec = Base64.getDecoder()
            return dec.decode(session.enc_key_b64) to dec.decode(session.mac_key_b64)
        }

        fun encodeKey(bytes: ByteArray): String = Base64.getEncoder().encodeToString(bytes)
    }
}

class JobStore(private val file: File) {
    private val lock = Any()
    private val jobs = linkedMapOf<String, TransferJob>()
    private var lastFlushMs = 0L

    private val activeStatuses = setOf("active", "waiting", "connecting", "scanning")

    init {
        loadAndRecover()
    }

    fun loadAndRecover(): List<TransferJob> = synchronized(lock) {
        jobs.clear()
        val recovered = mutableListOf<TransferJob>()
        if (!file.exists()) return recovered
        try {
            val type = object : TypeToken<Map<String, TransferJob>>() {}.type
            val map: Map<String, TransferJob>? = AtomicJson.gson.fromJson(file.readText(Charsets.UTF_8), type)
            if (map != null) jobs.putAll(map)
        } catch (_: Exception) {
            return recovered
        }
        var changed = false
        val now = System.currentTimeMillis() / 1000.0
        for (job in jobs.values) {
            if (job.status in activeStatuses) {
                job.status = "interrupted"
                job.error = "Interrupted by app exit or network drop — tap Resume to continue"
                job.speed = 0.0
                job.eta = 0.0
                job.updated_at = now
                recovered.add(job)
                changed = true
            }
        }
        if (changed) flushLocked(force = true)
        recovered
    }

    private fun flushLocked(force: Boolean = false) {
        val nowMs = System.currentTimeMillis()
        if (!force && (nowMs - lastFlushMs) < 450L) return
        lastFlushMs = nowMs
        try {
            AtomicJson.write(file, AtomicJson.compactGson.toJson(jobs))
        } catch (_: Exception) {
        }
    }

    fun put(job: TransferJob, forceFlush: Boolean = true): TransferJob = synchronized(lock) {
        val now = System.currentTimeMillis() / 1000.0
        val stored = job.copy(
            created_at = if (job.created_at > 0.0) job.created_at else now,
            updated_at = now,
        )
        jobs[stored.transfer_id] = stored
        flushLocked(forceFlush)
        stored
    }

    fun get(transferId: String): TransferJob? = synchronized(lock) {
        jobs[transferId]
    }

    fun update(transferId: String, forceFlush: Boolean = false, mutator: (TransferJob) -> Unit): TransferJob? = synchronized(lock) {
        val j = jobs[transferId] ?: return null
        mutator(j)
        j.updated_at = System.currentTimeMillis() / 1000.0
        flushLocked(forceFlush)
        j
    }

    fun updateFileProgress(
        transferId: String,
        relPath: String,
        bytesDone: Long,
        status: String? = null,
        forceFlush: Boolean = false,
    ) = synchronized(lock) {
        val j = jobs[transferId] ?: return
        val target = j.files.firstOrNull { it.rel_path == relPath }
        if (target != null) {
            val oldBytes = target.bytes_done
            val newBytes = bytesDone.coerceAtLeast(0L)
            val oldDone = target.status in setOf("completed", "skipped")
            target.bytes_done = newBytes
            if (status != null) target.status = status
            val newDone = target.status in setOf("completed", "skipped")
            j.bytes_done = (j.bytes_done + (newBytes - oldBytes)).coerceAtLeast(0L)
            if (newDone && !oldDone) j.files_done += 1
            else if (oldDone && !newDone) j.files_done = (j.files_done - 1).coerceAtLeast(0)
        } else {
            j.bytes_done = j.files.sumOf { it.bytes_done }
            j.files_done = j.files.count { it.status in setOf("completed", "skipped") }
        }
        j.updated_at = System.currentTimeMillis() / 1000.0
        flushLocked(forceFlush)
    }

    fun remove(transferId: String): TransferJob? = synchronized(lock) {
        val removed = jobs.remove(transferId)
        if (removed != null) flushLocked(force = true)
        removed
    }

    fun listResumable(): List<TransferJob> = synchronized(lock) {
        jobs.values.filter { it.isResumable }.sortedByDescending { it.updated_at }
    }

    fun listAll(): List<TransferJob> = synchronized(lock) {
        jobs.values.sortedByDescending { it.updated_at }
    }
}

class HistoryStore(private val file: File) {
    private val lock = Any()
    private val items = mutableListOf<TransferHistoryItem>()

    init {
        load()
    }

    private fun load() {
        synchronized(lock) {
            items.clear()
            if (!file.exists()) return
            try {
                val type = object : TypeToken<List<TransferHistoryItem>>() {}.type
                val list: List<TransferHistoryItem>? = AtomicJson.gson.fromJson(file.readText(Charsets.UTF_8), type)
                if (list != null) items.addAll(list.take(CopyFiConstants.MAX_HISTORY))
            } catch (_: Exception) {
            }
        }
    }

    fun add(item: TransferHistoryItem) = synchronized(lock) {
        items.add(0, item)
        while (items.size > CopyFiConstants.MAX_HISTORY) {
            items.removeAt(items.lastIndex)
        }
        try {
            AtomicJson.write(file, AtomicJson.gson.toJson(items))
        } catch (_: Exception) {
        }
    }

    fun clear() = synchronized(lock) {
        items.clear()
        try {
            AtomicJson.write(file, "[]")
        } catch (_: Exception) {
        }
    }

    fun list(): List<TransferHistoryItem> = synchronized(lock) { items.toList() }
}

class WebInboxStore(private val file: File) {
    private val lock = Any()
    private val items = linkedMapOf<String, WebInboxItem>()

    init {
        load()
    }

    private fun load() {
        synchronized(lock) {
            items.clear()
            if (!file.exists()) return
            try {
                val type = object : TypeToken<Map<String, WebInboxItem>>() {}.type
                val map: Map<String, WebInboxItem>? = AtomicJson.gson.fromJson(file.readText(Charsets.UTF_8), type)
                val now = System.currentTimeMillis() / 1000.0
                if (map != null) {
                    for ((k, v) in map) {
                        if (v.expires_at >= now && v.status !in setOf("cancelled", "declined")) {
                            items[k] = v
                        }
                    }
                }
            } catch (_: Exception) {
            }
        }
    }

    fun save() = synchronized(lock) {
        val now = System.currentTimeMillis() / 1000.0
        val toSave = items.filterValues { it.expires_at >= now && it.status !in setOf("cancelled", "declined") }
        try {
            AtomicJson.write(file, AtomicJson.gson.toJson(toSave))
        } catch (_: Exception) {
        }
    }

    fun put(item: WebInboxItem) = synchronized(lock) {
        pruneLocked()
        items[item.id] = item
        save()
    }

    fun get(id: String): WebInboxItem? = synchronized(lock) {
        pruneLocked()
        items[id]
    }

    fun removeByTransferId(tid: String): WebInboxItem? = synchronized(lock) {
        val match = items.values.firstOrNull { it.transfer_id == tid }
        if (match != null) {
            items.remove(match.id)
            save()
        }
        match
    }

    fun listForClient(clientIp: String, clientId: String): List<WebInboxItem> = synchronized(lock) {
        pruneLocked()
        val key = clientId.ifBlank { clientIp }
        items.values
            .filter { matches(it, clientIp, clientId) }
            .filter { it.status !in setOf("cancelled", "declined") }
            .filter { key.isBlank() || key !in it.dismissed_by }
            .filter { clientIp.isBlank() || clientIp !in it.dismissed_by }
            .sortedByDescending { it.created_at }
    }

    fun matches(item: WebInboxItem, clientIp: String, clientId: String): Boolean {
        if (item.target_ip == "*" && item.target_client_id.isBlank()) return true
        if (item.target_client_id.isNotBlank() && clientId.isNotBlank() && item.target_client_id == clientId) return true
        if (item.target_ip.isNotBlank() && clientIp.isNotBlank() && item.target_ip == clientIp) return true
        return false
    }

    private fun pruneLocked() {
        val now = System.currentTimeMillis() / 1000.0
        val iter = items.entries.iterator()
        while (iter.hasNext()) {
            val e = iter.next()
            if (e.value.expires_at < now) iter.remove()
        }
    }
}
