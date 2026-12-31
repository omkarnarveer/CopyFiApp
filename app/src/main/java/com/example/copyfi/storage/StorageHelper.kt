package com.example.copyfi.storage

import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import androidx.documentfile.provider.DocumentFile
import com.example.copyfi.CopyFiConstants
import com.example.copyfi.model.JobFileEntry
import com.example.copyfi.model.QueuedSendItem
import com.example.copyfi.model.RemoteDirEntry
import com.example.copyfi.model.ShareConfigItem
import com.example.copyfi.server.ResolvedShareFile
import com.example.copyfi.server.ShareListResult
import com.example.copyfi.server.ShareWalkItem
import com.example.copyfi.server.ShareWalkResult
import com.example.copyfi.server.ZipStoredStream
import com.example.copyfi.util.PathUtils
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Unified Android File & Storage Access Framework (SAF) helper.
 * Supports both direct File paths (Downloads, External Storage) and content:// DocumentFile trees.
 */
class StorageHelper(private val context: Context) {

    private fun safeFromTreeUri(uri: Uri): DocumentFile? {
        return try {
            if (DocumentsContract.isTreeUri(uri)) {
                DocumentFile.fromTreeUri(context, uri)
            } else {
                null
            }
        } catch (_: Exception) {
            null
        }
    }

    fun collectQueuedItemFromUri(uri: Uri): List<QueuedSendItem> {
        val treeDoc = safeFromTreeUri(uri)
        if (treeDoc != null && treeDoc.isDirectory) {
            val rootName = PathUtils.sanitizeFilename(treeDoc.name, "Folder")
            val collected = mutableListOf<QueuedSendItem>()
            walkDocumentTree(treeDoc, rootName, collected)
            return collected
        }
        val (name, size) = queryUriNameAndSize(uri)
        val safeName = PathUtils.sanitizeFilename(name, "file")
        return listOf(
            QueuedSendItem(
                id = UUID.randomUUID().toString(),
                displayName = safeName,
                relPath = safeName,
                size = size,
                uriString = uri.toString(),
                isDir = false,
                included = true,
            ),
        )
    }

    fun collectFromTreeUri(treeUri: Uri): List<QueuedSendItem> {
        val doc = safeFromTreeUri(treeUri) ?: return emptyList()
        val rootName = PathUtils.sanitizeFilename(doc.name, "SharedFolder")
        val out = mutableListOf<QueuedSendItem>()
        walkDocumentTree(doc, rootName, out)
        return out
    }

    fun collectFromFilePath(path: String): List<QueuedSendItem> {
        val f = File(path)
        if (!f.exists()) return emptyList()
        if (f.isFile) {
            val safe = PathUtils.sanitizeFilename(f.name, "file")
            return listOf(
                QueuedSendItem(
                    id = UUID.randomUUID().toString(),
                    displayName = safe,
                    relPath = safe,
                    size = f.length().coerceAtLeast(0L),
                    filePath = f.absolutePath,
                    isDir = false,
                    included = true,
                ),
            )
        }
        val out = mutableListOf<QueuedSendItem>()
        val rootName = PathUtils.sanitizeFilename(f.name, "Folder")
        walkLocalDir(f, rootName, out)
        return out
    }

    private fun walkLocalDir(dir: File, prefix: String, out: MutableList<QueuedSendItem>) {
        val children = dir.listFiles() ?: return
        for (c in children) {
            if (out.size >= CopyFiConstants.MAX_WALK_FILES) break
            val rel = "$prefix/${PathUtils.sanitizeFilename(c.name, "item")}"
            if (c.isDirectory) {
                walkLocalDir(c, rel, out)
            } else if (c.isFile) {
                out.add(
                    QueuedSendItem(
                        id = UUID.randomUUID().toString(),
                        displayName = c.name,
                        relPath = rel,
                        size = c.length().coerceAtLeast(0L),
                        filePath = c.absolutePath,
                        isDir = false,
                        included = true,
                    ),
                )
            }
        }
    }

    private fun walkDocumentTree(dir: DocumentFile, prefix: String, out: MutableList<QueuedSendItem>) {
        for (c in dir.listFiles()) {
            if (out.size >= CopyFiConstants.MAX_WALK_FILES) break
            val name = PathUtils.sanitizeFilename(c.name, "item")
            val rel = "$prefix/$name"
            if (c.isDirectory) {
                walkDocumentTree(c, rel, out)
            } else if (c.isFile) {
                out.add(
                    QueuedSendItem(
                        id = UUID.randomUUID().toString(),
                        displayName = name,
                        relPath = rel,
                        size = c.length().coerceAtLeast(0L),
                        uriString = c.uri.toString(),
                        isDir = false,
                        included = true,
                    ),
                )
            }
        }
    }

    fun toJobManifest(items: List<QueuedSendItem>): Pair<List<JobFileEntry>, Long> {
        val seen = hashSetOf<String>()
        val entries = mutableListOf<JobFileEntry>()
        var total = 0L
        for (it in items) {
            if (!it.included) continue
            var rel = PathUtils.sanitizeRelpath(it.relPath)
            if (!seen.add(rel.lowercase())) {
                val parent = rel.substringBeforeLast('/', "")
                val leaf = rel.substringAfterLast('/')
                val dot = leaf.lastIndexOf('.')
                val stem = if (dot > 0) leaf.substring(0, dot) else leaf
                val ext = if (dot > 0) leaf.substring(dot) else ""
                var idx = 1
                while (true) {
                    val candLeaf = "$stem ($idx)$ext"
                    val cand = if (parent.isNotEmpty()) "$parent/$candLeaf" else candLeaf
                    if (seen.add(cand.lowercase())) {
                        rel = cand
                        break
                    }
                    idx++
                }
            }
            val size = resolveEntrySize(it)
            total += size
            entries.add(
                JobFileEntry(
                    rel_path = rel,
                    name = it.displayName.ifBlank { rel.substringAfterLast('/') },
                    abs_path = it.filePath,
                    content_uri = it.uriString,
                    size = size,
                    bytes_done = 0L,
                    status = "pending",
                ),
            )
        }
        return entries to total
    }

    fun resolveEntrySize(item: QueuedSendItem): Long {
        if (item.filePath.isNotBlank()) return File(item.filePath).length().coerceAtLeast(0L)
        if (item.size > 0L) return item.size
        if (item.uriString.isNotBlank()) {
            return queryUriNameAndSize(Uri.parse(item.uriString)).second
        }
        return 0L
    }

    fun openJobInputStream(entry: JobFileEntry): InputStream {
        if (entry.abs_path.isNotBlank()) {
            return FileInputStream(File(entry.abs_path))
        }
        if (entry.content_uri.isNotBlank()) {
            return context.contentResolver.openInputStream(Uri.parse(entry.content_uri))
                ?: throw IllegalStateException("Unable to open URI: ${entry.content_uri}")
        }
        throw IllegalStateException("Missing file source for ${entry.rel_path}")
    }

    fun computeSha256(entry: JobFileEntry, cancelFlag: AtomicBoolean? = null): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(1024 * 1024)
        openJobInputStream(entry).use { ins ->
            while (true) {
                if (cancelFlag?.get() == true) throw InterruptedException("Cancelled")
                val n = ins.read(buf)
                if (n <= 0) break
                digest.update(buf, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    fun queryUriNameAndSize(uri: Uri): Pair<String, Long> {
        var name = "file"
        var size = 0L
        try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val ni = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val si = c.getColumnIndex(OpenableColumns.SIZE)
                    if (ni >= 0 && !c.isNull(ni)) name = c.getString(ni) ?: name
                    if (si >= 0 && !c.isNull(si)) size = c.getLong(si).coerceAtLeast(0L)
                }
            }
        } catch (_: Exception) {
        }
        if (size == 0L) {
            try {
                context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { afd ->
                    if (afd.length > 0L) size = afd.length
                }
            } catch (_: Exception) {
            }
        }
        return name to size
    }

    fun resolveTreeUriToWritableDir(treeUri: Uri): String? {
        return try {
            val docId = DocumentsContract.getTreeDocumentId(treeUri)
            val split = docId.split(':')
            if (split.size == 2 && split[0].equals("primary", ignoreCase = true)) {
                @Suppress("DEPRECATION")
                val root = Environment.getExternalStorageDirectory()
                val target = if (split[1].isBlank()) root else File(root, split[1])
                if ((target.exists() || target.mkdirs()) && target.canWrite()) {
                    return target.absolutePath
                }
            }
            null
        } catch (_: Exception) {
            null
        }
    }

    fun describeTreeUriDisplay(treeUri: Uri): String {
        return resolveTreeUriToWritableDir(treeUri)
            ?: safeFromTreeUri(treeUri)?.name
            ?: treeUri.toString()
    }

    // ------------------------------------------------------------------
    // Share Storage Operations (both raw File & SAF content:// Tree)
    // ------------------------------------------------------------------

    fun shareExists(share: ShareConfigItem): Boolean {
        return if (share.path.startsWith("content://")) {
            safeFromTreeUri(Uri.parse(share.path))?.exists() == true
        } else {
            File(share.path).exists()
        }
    }

    private fun resolveSubDoc(root: DocumentFile, subpath: String): DocumentFile? {
        val clean = subpath.replace('\\', '/').trim('/')
        if (clean.isEmpty()) return root
        var cur: DocumentFile? = root
        for (seg in clean.split('/')) {
            if (seg.isEmpty() || seg == ".") continue
            if (seg == "..") return null
            cur = cur?.findFile(seg) ?: return null
        }
        return cur
    }

    private fun resolveSubFile(root: File, subpath: String): File? {
        if (root.isFile) return root
        val clean = subpath.replace('\\', '/').trim('/')
        if (clean.isEmpty()) return root
        var cur = root
        for (seg in clean.split('/')) {
            if (seg.isEmpty() || seg == ".") continue
            if (seg == "..") return null
            cur = File(cur, seg)
        }
        return if (PathUtils.isWithinRoot(root, cur)) cur else null
    }

    fun listShareDirectory(share: ShareConfigItem, subpath: String): ShareListResult? {
        val access = share.access.ifBlank { if (share.allow_upload) "read_write" else "read" }
        val allowUp = access in setOf("read_write", "full")
        val allowDel = access == "full"
        val cleanSub = subpath.replace('\\', '/').trim('/')

        if (share.path.startsWith("content://")) {
            val root = safeFromTreeUri(Uri.parse(share.path)) ?: return null
            val target = resolveSubDoc(root, cleanSub) ?: return null
            if (!target.exists()) return null
            if (target.isFile) {
                val nm = target.name ?: share.name
                return ShareListResult(
                    shareId = share.id,
                    shareName = share.name,
                    path = "",
                    access = access,
                    allowUpload = false,
                    allowDelete = false,
                    isSingleFile = true,
                    entries = listOf(RemoteDirEntry(nm, nm, false, target.length(), target.lastModified() / 1000.0)),
                    truncated = false,
                )
            }
            val list = target.listFiles().map { e ->
                val nm = e.name ?: "item"
                val rel = if (cleanSub.isEmpty()) nm else "$cleanSub/$nm"
                RemoteDirEntry(nm, rel, e.isDirectory, if (e.isDirectory) 0L else e.length(), e.lastModified() / 1000.0)
            }.sortedWith(compareBy({ !it.is_dir }, { it.name.lowercase() }))
            return ShareListResult(
                shareId = share.id,
                shareName = share.name,
                path = cleanSub,
                access = access,
                allowUpload = allowUp,
                allowDelete = allowDel,
                isSingleFile = false,
                entries = list.take(20_000),
                truncated = list.size > 20_000,
            )
        }

        val root = File(share.path)
        val target = resolveSubFile(root, cleanSub) ?: return null
        if (!target.exists()) return null
        if (target.isFile) {
            return ShareListResult(
                shareId = share.id,
                shareName = share.name,
                path = "",
                access = access,
                allowUpload = false,
                allowDelete = false,
                isSingleFile = true,
                entries = listOf(RemoteDirEntry(target.name, target.name, false, target.length(), target.lastModified() / 1000.0)),
                truncated = false,
            )
        }
        val list = (target.listFiles() ?: emptyArray()).map { e ->
            val rel = if (cleanSub.isEmpty()) e.name else "$cleanSub/${e.name}"
            RemoteDirEntry(e.name, rel, e.isDirectory, if (e.isDirectory) 0L else e.length(), e.lastModified() / 1000.0)
        }.sortedWith(compareBy({ !it.is_dir }, { it.name.lowercase() }))
        return ShareListResult(
            shareId = share.id,
            shareName = share.name,
            path = cleanSub,
            access = access,
            allowUpload = allowUp,
            allowDelete = allowDel,
            isSingleFile = false,
            entries = list.take(20_000),
            truncated = list.size > 20_000,
        )
    }

    fun resolveShareFile(share: ShareConfigItem, subpath: String): ResolvedShareFile? {
        val cleanSub = subpath.replace('\\', '/').trim('/')
        if (share.path.startsWith("content://")) {
            val root = safeFromTreeUri(Uri.parse(share.path)) ?: return null
            val target = resolveSubDoc(root, cleanSub) ?: return null
            if (!target.exists()) return null
            val uri = target.uri
            return ResolvedShareFile(
                name = target.name ?: share.name,
                size = if (target.isDirectory) 0L else target.length(),
                lastModifiedMs = target.lastModified(),
                isDir = target.isDirectory,
                file = null,
                openStream = {
                    context.contentResolver.openInputStream(uri)
                        ?: throw IllegalStateException("Cannot open $uri")
                },
            )
        }
        val root = File(share.path)
        val target = resolveSubFile(root, cleanSub) ?: return null
        if (!target.exists()) return null
        return ResolvedShareFile(
            name = target.name.ifBlank { share.name },
            size = if (target.isDirectory) 0L else target.length(),
            lastModifiedMs = target.lastModified(),
            isDir = target.isDirectory,
            file = target,
            openStream = { FileInputStream(target) },
        )
    }

    fun walkShare(share: ShareConfigItem, subpath: String): ShareWalkResult? {
        val cleanSub = subpath.replace('\\', '/').trim('/')
        val files = mutableListOf<ShareWalkItem>()
        var truncated = false
        if (share.path.startsWith("content://")) {
            val root = safeFromTreeUri(Uri.parse(share.path)) ?: return null
            val target = resolveSubDoc(root, cleanSub) ?: return null
            if (!target.exists()) return null
            if (target.isFile) {
                val nm = target.name ?: share.name
                val sz = target.length()
                return ShareWalkResult(false, false, listOf(ShareWalkItem(nm, nm, cleanSub, sz)), sz)
            }
            fun walkDoc(cur: DocumentFile, relTarget: String, relRoot: String) {
                for (c in cur.listFiles()) {
                    if (files.size >= CopyFiConstants.MAX_WALK_FILES) { truncated = true; return }
                    val nm = c.name ?: continue
                    val rt = if (relTarget.isEmpty()) nm else "$relTarget/$nm"
                    val rr = if (relRoot.isEmpty()) nm else "$relRoot/$nm"
                    if (c.isDirectory) walkDoc(c, rt, rr)
                    else if (c.isFile) files.add(ShareWalkItem(nm, rt, rr, c.length()))
                }
            }
            walkDoc(target, "", cleanSub)
            return ShareWalkResult(true, truncated, files, files.sumOf { it.size })
        }

        val root = File(share.path)
        val target = resolveSubFile(root, cleanSub) ?: return null
        if (!target.exists()) return null
        if (target.isFile) {
            return ShareWalkResult(
                isDir = false,
                truncated = false,
                files = listOf(ShareWalkItem(target.name, target.name, if (root.isFile) "" else cleanSub, target.length())),
                totalBytes = target.length(),
            )
        }
        fun walkF(cur: File) {
            for (c in cur.listFiles() ?: emptyArray()) {
                if (files.size >= CopyFiConstants.MAX_WALK_FILES) { truncated = true; return }
                if (!PathUtils.isWithinRoot(root, c)) continue
                if (c.isDirectory) walkF(c)
                else if (c.isFile) {
                    val relT = c.relativeTo(target).invariantSeparatorsPath
                    val relR = c.relativeTo(root).invariantSeparatorsPath
                    files.add(ShareWalkItem(c.name, relT, relR, c.length()))
                }
            }
        }
        walkF(target)
        return ShareWalkResult(true, truncated, files, files.sumOf { it.size })
    }

    fun buildShareZipSources(share: ShareConfigItem, subpath: String): Pair<String, List<ZipStoredStream.ZipSourceEntry>> {
        val resolved = resolveShareFile(share, subpath) ?: return "CopyFi_Share.zip" to emptyList()
        val zipBase = PathUtils.sanitizeFilename(resolved.name.ifBlank { share.name }, "CopyFi_Share")
        val zipName = "$zipBase.zip"
        if (!resolved.isDir) {
            val opener = resolved.openStream ?: return zipName to emptyList()
            return zipName to listOf(
                ZipStoredStream.ZipSourceEntry(
                    arcName = resolved.name,
                    size = resolved.size,
                    mtimeMs = resolved.lastModifiedMs,
                    openStream = opener,
                ),
            )
        }
        val cleanSub = subpath.replace('\\', '/').trim('/')
        val entries = mutableListOf<ZipStoredStream.ZipSourceEntry>()
        if (share.path.startsWith("content://")) {
            val root = safeFromTreeUri(Uri.parse(share.path)) ?: return zipName to emptyList()
            val target = resolveSubDoc(root, cleanSub) ?: return zipName to emptyList()
            fun walkDoc(cur: DocumentFile, rel: String) {
                for (c in cur.listFiles()) {
                    if (entries.size >= CopyFiConstants.MAX_ZIP_FILES) return
                    val nm = c.name ?: continue
                    val next = if (rel.isEmpty()) nm else "$rel/$nm"
                    if (c.isDirectory) walkDoc(c, next)
                    else if (c.isFile) {
                        val u = c.uri
                        entries.add(
                            ZipStoredStream.ZipSourceEntry(
                                arcName = "$zipBase/$next",
                                size = c.length(),
                                mtimeMs = c.lastModified(),
                                openStream = {
                                    context.contentResolver.openInputStream(u)
                                        ?: throw IllegalStateException("Cannot open $u")
                                },
                            ),
                        )
                    }
                }
            }
            walkDoc(target, "")
            return zipName to entries
        }

        val root = File(share.path)
        val target = resolveSubFile(root, cleanSub) ?: return zipName to emptyList()
        fun walkF(cur: File) {
            for (c in cur.listFiles() ?: emptyArray()) {
                if (entries.size >= CopyFiConstants.MAX_ZIP_FILES) return
                if (!PathUtils.isWithinRoot(root, c)) continue
                if (c.isDirectory) walkF(c)
                else if (c.isFile) {
                    val rel = c.relativeTo(target).invariantSeparatorsPath
                    entries.add(
                        ZipStoredStream.ZipSourceEntry(
                            arcName = "$zipBase/$rel",
                            size = c.length(),
                            mtimeMs = c.lastModified(),
                            openStream = { FileInputStream(c) },
                        ),
                    )
                }
            }
        }
        walkF(target)
        return zipName to entries
    }

    fun handleShareUploadStream(
        share: ShareConfigItem,
        folderSubpath: String,
        relOrName: String,
        contentLen: Long,
        input: InputStream,
    ): Map<String, Any?> {
        val safeRel = PathUtils.sanitizeRelpath(relOrName)
        if (share.path.startsWith("content://")) {
            val root = safeFromTreeUri(Uri.parse(share.path))
                ?: return mapOf("ok" to false, "error" to "Share unavailable")
            var dir = resolveSubDoc(root, folderSubpath) ?: return mapOf("ok" to false, "error" to "Invalid target folder")
            val parts = safeRel.split('/')
            for (p in parts.dropLast(1)) {
                dir = dir.findFile(p) ?: dir.createDirectory(p) ?: return mapOf("ok" to false, "error" to "Cannot create subfolder $p")
            }
            val fileName = uniqueDocName(dir, parts.last())
            val created = dir.createFile(PathUtils.guessMime(fileName), fileName)
                ?: return mapOf("ok" to false, "error" to "Cannot create file $fileName")
            return try {
                context.contentResolver.openOutputStream(created.uri)?.use { os ->
                    copyFixedStream(input, os, contentLen)
                } ?: throw IllegalStateException("Cannot open output stream")
                mapOf("ok" to true, "saved_as" to fileName, "rel_path" to safeRel)
            } catch (e: Exception) {
                created.delete()
                mapOf("ok" to false, "error" to (e.message ?: "Upload failed"))
            }
        }

        val root = File(share.path)
        val destFolder = resolveSubFile(root, folderSubpath) ?: return mapOf("ok" to false, "error" to "Invalid target folder")
        if (!destFolder.isDirectory) return mapOf("ok" to false, "error" to "Target is not a directory")
        val (target, _) = PathUtils.resolveDestinationPath(destFolder, safeRel, "rename")
        if (target == null || !PathUtils.isWithinRoot(root, target)) {
            return mapOf("ok" to false, "error" to "Forbidden path")
        }
        val part = File(target.parentFile, "${target.name}.copyfi.part")
        return try {
            target.parentFile?.mkdirs()
            FileOutputStream(part).use { fos ->
                copyFixedStream(input, fos, contentLen)
                fos.flush()
                fos.fd.sync()
            }
            if (!part.renameTo(target)) {
                part.copyTo(target, overwrite = true)
                part.delete()
            }
            mapOf("ok" to true, "saved_as" to target.name, "rel_path" to safeRel)
        } catch (e: Exception) {
            part.delete()
            mapOf("ok" to false, "error" to (e.message ?: "Upload failed"))
        }
    }

    fun handleShareMkdir(share: ShareConfigItem, parentPath: String, name: String): Map<String, Any?> {
        val safeName = PathUtils.sanitizeFilename(name, "")
        if (safeName.isEmpty()) return mapOf("ok" to false, "error" to "Invalid folder name")
        if (share.path.startsWith("content://")) {
            val root = safeFromTreeUri(Uri.parse(share.path))
                ?: return mapOf("ok" to false, "error" to "Share unavailable")
            val parent = resolveSubDoc(root, parentPath) ?: return mapOf("ok" to false, "error" to "Invalid folder path")
            val created = parent.findFile(safeName) ?: parent.createDirectory(safeName)
                ?: return mapOf("ok" to false, "error" to "Could not create folder")
            return mapOf("ok" to true, "name" to (created.name ?: safeName))
        }
        val root = File(share.path)
        val parent = resolveSubFile(root, parentPath) ?: return mapOf("ok" to false, "error" to "Invalid folder path")
        val target = File(parent, safeName)
        if (!PathUtils.isWithinRoot(root, target)) return mapOf("ok" to false, "error" to "Forbidden path")
        return if (target.exists() || target.mkdir()) mapOf("ok" to true, "name" to target.name)
        else mapOf("ok" to false, "error" to "Could not create folder")
    }

    fun handleShareRename(share: ShareConfigItem, itemPath: String, newName: String): Map<String, Any?> {
        val safeName = PathUtils.sanitizeFilename(newName, "")
        if (safeName.isEmpty()) return mapOf("ok" to false, "error" to "Invalid name")
        if (share.path.startsWith("content://")) {
            val root = safeFromTreeUri(Uri.parse(share.path))
                ?: return mapOf("ok" to false, "error" to "Share unavailable")
            val src = resolveSubDoc(root, itemPath) ?: return mapOf("ok" to false, "error" to "Item not found")
            return if (src.renameTo(safeName)) mapOf("ok" to true, "new_name" to safeName)
            else mapOf("ok" to false, "error" to "Rename failed")
        }
        val root = File(share.path)
        val src = resolveSubFile(root, itemPath) ?: return mapOf("ok" to false, "error" to "Item not found")
        if (!src.exists() || src.canonicalFile == root.canonicalFile) {
            return mapOf("ok" to false, "error" to "Invalid item")
        }
        val dst = File(src.parentFile, safeName)
        if (!PathUtils.isWithinRoot(root, dst)) return mapOf("ok" to false, "error" to "Forbidden path")
        return if (src.renameTo(dst)) mapOf("ok" to true, "new_name" to dst.name)
        else mapOf("ok" to false, "error" to "Rename failed")
    }

    fun handleShareDelete(share: ShareConfigItem, itemPath: String): Map<String, Any?> {
        if (share.path.startsWith("content://")) {
            val root = safeFromTreeUri(Uri.parse(share.path))
                ?: return mapOf("ok" to false, "error" to "Share unavailable")
            val target = resolveSubDoc(root, itemPath) ?: return mapOf("ok" to false, "error" to "Not found")
            if (target.uri == root.uri) return mapOf("ok" to false, "error" to "Cannot delete share root")
            return if (target.delete()) mapOf("ok" to true) else mapOf("ok" to false, "error" to "Delete failed")
        }
        val root = File(share.path)
        val target = resolveSubFile(root, itemPath) ?: return mapOf("ok" to false, "error" to "Invalid path")
        if (!target.exists() || target.canonicalFile == root.canonicalFile) {
            return mapOf("ok" to false, "error" to "Invalid target path")
        }
        return if (target.deleteRecursively()) mapOf("ok" to true)
        else mapOf("ok" to false, "error" to "Delete failed")
    }

    fun handleSharePutDav(share: ShareConfigItem, subpath: String, contentLen: Long, input: InputStream): Int {
        if (share.path.startsWith("content://")) {
            val root = safeFromTreeUri(Uri.parse(share.path)) ?: return 404
            val clean = subpath.replace('\\', '/').trim('/')
            val parts = clean.split('/').filter { it.isNotEmpty() }
            if (parts.isEmpty()) return 409
            var dir = root
            for (p in parts.dropLast(1)) {
                dir = dir.findFile(p) ?: dir.createDirectory(p) ?: return 500
            }
            val existing = dir.findFile(parts.last())
            val existed = existing != null
            val target = existing ?: dir.createFile(PathUtils.guessMime(parts.last()), parts.last()) ?: return 500
            return try {
                context.contentResolver.openOutputStream(target.uri, "wt")?.use { os ->
                    copyFixedStream(input, os, contentLen)
                } ?: return 500
                if (existed) 204 else 201
            } catch (_: Exception) {
                500
            }
        }
        val root = File(share.path)
        val target = resolveSubFile(root, subpath) ?: return 403
        if (target.isDirectory) return 409
        target.parentFile?.mkdirs()
        val existed = target.exists()
        val part = File(target.parentFile, "${target.name}.copyfi.part")
        return try {
            FileOutputStream(part).use { fos ->
                copyFixedStream(input, fos, contentLen)
                fos.flush()
                fos.fd.sync()
            }
            if (!part.renameTo(target)) {
                part.copyTo(target, overwrite = true)
                part.delete()
            }
            if (existed) 204 else 201
        } catch (_: Exception) {
            part.delete()
            500
        }
    }

    fun handleShareMkcolDav(share: ShareConfigItem, subpath: String): Int {
        val clean = subpath.replace('\\', '/').trim('/')
        val parentSub = clean.substringBeforeLast('/', "")
        val name = clean.substringAfterLast('/')
        if (name.isBlank()) return 405
        val res = handleShareMkdir(share, parentSub, name)
        return if (res["ok"] == true) 201 else 409
    }

    fun handleShareDeleteDav(share: ShareConfigItem, subpath: String): Int {
        val res = handleShareDelete(share, subpath)
        return if (res["ok"] == true) 204 else 404
    }

    fun handleShareMoveCopyDav(
        srcShare: ShareConfigItem,
        srcSub: String,
        dstShare: ShareConfigItem,
        dstSub: String,
        isMove: Boolean,
    ): Int {
        if (!srcShare.path.startsWith("content://") && !dstShare.path.startsWith("content://")) {
            val sRoot = File(srcShare.path)
            val dRoot = File(dstShare.path)
            val src = resolveSubFile(sRoot, srcSub) ?: return 404
            val dst = resolveSubFile(dRoot, dstSub) ?: return 403
            if (!src.exists()) return 404
            dst.parentFile?.mkdirs()
            val existed = dst.exists()
            return try {
                if (isMove) {
                    if (!src.renameTo(dst)) {
                        src.copyRecursively(dst, overwrite = true)
                        src.deleteRecursively()
                    }
                } else {
                    src.copyRecursively(dst, overwrite = true)
                }
                if (existed) 204 else 201
            } catch (_: Exception) {
                500
            }
        }
        return 405
    }

    private fun uniqueDocName(dir: DocumentFile, name: String): String {
        if (dir.findFile(name) == null) return name
        val dot = name.lastIndexOf('.')
        val stem = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        var idx = 1
        while (true) {
            val cand = "$stem ($idx)$ext"
            if (dir.findFile(cand) == null) return cand
            idx++
        }
    }

    private fun copyFixedStream(input: InputStream, out: java.io.OutputStream, contentLen: Long) {
        var rem = contentLen
        val buf = ByteArray(CopyFiConstants.UPLOAD_READ_SIZE)
        while (rem > 0L) {
            val n = input.read(buf, 0, minOf(buf.size.toLong(), rem).toInt())
            if (n <= 0) throw IllegalStateException("Stream interrupted")
            out.write(buf, 0, n)
            rem -= n
        }
        out.flush()
    }
}
