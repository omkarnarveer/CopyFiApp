package com.example.copyfi.storage

import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Build
import android.provider.MediaStore
import android.util.LruCache
import android.util.Size
import androidx.core.graphics.createBitmap
import androidx.core.net.toUri
import com.example.copyfi.model.QueuedSendItem
import com.example.copyfi.util.PathUtils
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

data class DeviceBrowserItem(
    val key: String,
    val displayName: String,
    val uriString: String = "",
    val filePath: String = "",
    val size: Long = 0L,
    val dateAddedSec: Long = 0L,
    val dateGroup: String = "",
    val isVideo: Boolean = false,
    val isAudio: Boolean = false,
    val isApp: Boolean = false,
    val durationMs: Long = 0L,
    val mimeType: String = "",
    val packageName: String = "",
    val subtitle: String = "",
) {
    fun toQueuedSendItem(): QueuedSendItem {
        val safeName = PathUtils.sanitizeFilename(
            if (isApp && !displayName.lowercase(Locale.ROOT).endsWith(".apk")) "$displayName.apk" else displayName,
            "file",
        )
        return QueuedSendItem(
            id = key,
            displayName = safeName,
            relPath = safeName,
            size = size,
            filePath = filePath,
            uriString = uriString,
            isDir = false,
            included = true,
        )
    }
}

/**
 * Lightweight MediaStore & PackageManager browser with bounded in-memory thumbnail caching.
 * Avoids external image-loading dependencies while keeping scrolling smooth on mobile.
 */
object DeviceMediaRepository {
    private const val MAX_ITEMS_PER_TAB = 500
    private val thumbCache = object : LruCache<String, Bitmap>(10 * 1024) { // 10 MB in KiB
        override fun sizeOf(key: String, value: Bitmap): Int = (value.byteCount / 1024).coerceAtLeast(1)
    }

    fun getCachedThumbnail(key: String): Bitmap? = thumbCache.get(key)

    fun loadImagesAndVideos(context: Context): List<DeviceBrowserItem> {
        val result = mutableListOf<DeviceBrowserItem>()
        val uri = MediaStore.Files.getContentUri("external")
        val projection = arrayOf(
            MediaStore.Files.FileColumns._ID,
            MediaStore.Files.FileColumns.DISPLAY_NAME,
            MediaStore.Files.FileColumns.SIZE,
            MediaStore.Files.FileColumns.DATE_ADDED,
            MediaStore.Files.FileColumns.DATE_MODIFIED,
            MediaStore.Files.FileColumns.MEDIA_TYPE,
            MediaStore.Files.FileColumns.MIME_TYPE,
            MediaStore.MediaColumns.DURATION,
        )
        val selection = "${MediaStore.Files.FileColumns.MEDIA_TYPE}=? OR ${MediaStore.Files.FileColumns.MEDIA_TYPE}=?"
        val selectionArgs = arrayOf(
            MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE.toString(),
            MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO.toString(),
        )
        val sortOrder = "${MediaStore.Files.FileColumns.DATE_ADDED} DESC"
        val dayFmt = SimpleDateFormat("yyyy-MM-dd", Locale.ROOT)
        val todayStr = dayFmt.format(Date())

        try {
            context.contentResolver.query(uri, projection, selection, selectionArgs, sortOrder)?.use { c ->
                val idIdx = c.getColumnIndex(MediaStore.Files.FileColumns._ID)
                val nameIdx = c.getColumnIndex(MediaStore.Files.FileColumns.DISPLAY_NAME)
                val sizeIdx = c.getColumnIndex(MediaStore.Files.FileColumns.SIZE)
                val dateAddedIdx = c.getColumnIndex(MediaStore.Files.FileColumns.DATE_ADDED)
                val dateModIdx = c.getColumnIndex(MediaStore.Files.FileColumns.DATE_MODIFIED)
                val typeIdx = c.getColumnIndex(MediaStore.Files.FileColumns.MEDIA_TYPE)
                val mimeIdx = c.getColumnIndex(MediaStore.Files.FileColumns.MIME_TYPE)
                val durIdx = c.getColumnIndex(MediaStore.MediaColumns.DURATION)

                while (c.moveToNext() && result.size < MAX_ITEMS_PER_TAB) {
                    if (idIdx < 0) break
                    val id = c.getLong(idIdx)
                    val mediaType = if (typeIdx >= 0) c.getInt(typeIdx) else MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE
                    val isVideo = mediaType == MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO
                    val contentUri = if (isVideo) {
                        ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, id)
                    } else {
                        ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id)
                    }
                    val name = (if (nameIdx >= 0) c.getString(nameIdx) else null)
                        ?.takeIf { it.isNotBlank() }
                        ?: if (isVideo) "video_$id.mp4" else "image_$id.jpg"
                    val size = if (sizeIdx >= 0 && !c.isNull(sizeIdx)) c.getLong(sizeIdx).coerceAtLeast(0L) else 0L
                    val rawSec = when {
                        dateAddedIdx >= 0 && !c.isNull(dateAddedIdx) && c.getLong(dateAddedIdx) > 0L -> c.getLong(dateAddedIdx)
                        dateModIdx >= 0 && !c.isNull(dateModIdx) && c.getLong(dateModIdx) > 0L -> c.getLong(dateModIdx)
                        else -> System.currentTimeMillis() / 1000L
                    }
                    val durationMs = if (durIdx >= 0 && !c.isNull(durIdx)) c.getLong(durIdx).coerceAtLeast(0L) else 0L
                    val mime = if (mimeIdx >= 0) c.getString(mimeIdx).orEmpty() else ""
                    result.add(
                        DeviceBrowserItem(
                            key = "media_${if (isVideo) "v" else "i"}_$id",
                            displayName = name,
                            uriString = contentUri.toString(),
                            size = size,
                            dateAddedSec = rawSec,
                            dateGroup = formatDateGroup(rawSec, todayStr, dayFmt),
                            isVideo = isVideo,
                            durationMs = durationMs,
                            mimeType = mime,
                        ),
                    )
                }
            }
        } catch (_: Exception) {
        }
        return result
    }

    fun loadAudio(context: Context): List<DeviceBrowserItem> {
        val result = mutableListOf<DeviceBrowserItem>()
        val uri = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        val projection = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.DISPLAY_NAME,
            MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.SIZE,
            MediaStore.Audio.Media.DURATION,
            MediaStore.Audio.Media.DATE_ADDED,
            MediaStore.Audio.Media.MIME_TYPE,
        )
        val sortOrder = "${MediaStore.Audio.Media.DATE_ADDED} DESC"
        val dayFmt = SimpleDateFormat("yyyy-MM-dd", Locale.ROOT)
        val todayStr = dayFmt.format(Date())

        try {
            context.contentResolver.query(uri, projection, null, null, sortOrder)?.use { c ->
                val idIdx = c.getColumnIndex(MediaStore.Audio.Media._ID)
                val nameIdx = c.getColumnIndex(MediaStore.Audio.Media.DISPLAY_NAME)
                val titleIdx = c.getColumnIndex(MediaStore.Audio.Media.TITLE)
                val artistIdx = c.getColumnIndex(MediaStore.Audio.Media.ARTIST)
                val sizeIdx = c.getColumnIndex(MediaStore.Audio.Media.SIZE)
                val durIdx = c.getColumnIndex(MediaStore.Audio.Media.DURATION)
                val dateIdx = c.getColumnIndex(MediaStore.Audio.Media.DATE_ADDED)
                val mimeIdx = c.getColumnIndex(MediaStore.Audio.Media.MIME_TYPE)

                while (c.moveToNext() && result.size < MAX_ITEMS_PER_TAB) {
                    if (idIdx < 0) break
                    val id = c.getLong(idIdx)
                    val contentUri = ContentUris.withAppendedId(uri, id)
                    val rawName = if (nameIdx >= 0) c.getString(nameIdx).orEmpty() else ""
                    val title = if (titleIdx >= 0) c.getString(titleIdx).orEmpty() else ""
                    val displayName = rawName.ifBlank { title.ifBlank { "audio_$id.mp3" } }
                    val artist = if (artistIdx >= 0) c.getString(artistIdx).orEmpty() else ""
                    val cleanArtist = if (artist == "<unknown>") "" else artist
                    val size = if (sizeIdx >= 0 && !c.isNull(sizeIdx)) c.getLong(sizeIdx).coerceAtLeast(0L) else 0L
                    val durationMs = if (durIdx >= 0 && !c.isNull(durIdx)) c.getLong(durIdx).coerceAtLeast(0L) else 0L
                    val dateSec = if (dateIdx >= 0 && !c.isNull(dateIdx)) c.getLong(dateIdx) else 0L
                    val mime = if (mimeIdx >= 0) c.getString(mimeIdx).orEmpty() else ""
                    val sub = buildString {
                        if (cleanArtist.isNotBlank()) append(cleanArtist).append(" · ")
                        if (durationMs > 0L) append(formatDuration(durationMs)).append(" · ")
                        append(PathUtils.formatBytes(size))
                    }
                    result.add(
                        DeviceBrowserItem(
                            key = "audio_$id",
                            displayName = displayName,
                            uriString = contentUri.toString(),
                            size = size,
                            dateAddedSec = dateSec,
                            dateGroup = formatDateGroup(dateSec, todayStr, dayFmt),
                            isAudio = true,
                            durationMs = durationMs,
                            mimeType = mime,
                            subtitle = sub,
                        ),
                    )
                }
            }
        } catch (_: Exception) {
        }
        return result
    }

    fun loadDocuments(context: Context): List<DeviceBrowserItem> {
        val result = mutableListOf<DeviceBrowserItem>()
        val uri = MediaStore.Files.getContentUri("external")
        val projection = arrayOf(
            MediaStore.Files.FileColumns._ID,
            MediaStore.Files.FileColumns.DISPLAY_NAME,
            MediaStore.Files.FileColumns.SIZE,
            MediaStore.Files.FileColumns.DATE_MODIFIED,
            MediaStore.Files.FileColumns.MIME_TYPE,
            MediaStore.Files.FileColumns.MEDIA_TYPE,
        )
        val selection = "${MediaStore.Files.FileColumns.SIZE}>0 AND " +
            "${MediaStore.Files.FileColumns.MEDIA_TYPE}!=? AND " +
            "${MediaStore.Files.FileColumns.MEDIA_TYPE}!=? AND " +
            "${MediaStore.Files.FileColumns.MEDIA_TYPE}!=?"
        val selectionArgs = arrayOf(
            MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE.toString(),
            MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO.toString(),
            MediaStore.Files.FileColumns.MEDIA_TYPE_AUDIO.toString(),
        )
        val sortOrder = "${MediaStore.Files.FileColumns.DATE_MODIFIED} DESC"
        val dayFmt = SimpleDateFormat("yyyy-MM-dd", Locale.ROOT)
        val todayStr = dayFmt.format(Date())

        try {
            context.contentResolver.query(uri, projection, selection, selectionArgs, sortOrder)?.use { c ->
                val idIdx = c.getColumnIndex(MediaStore.Files.FileColumns._ID)
                val nameIdx = c.getColumnIndex(MediaStore.Files.FileColumns.DISPLAY_NAME)
                val sizeIdx = c.getColumnIndex(MediaStore.Files.FileColumns.SIZE)
                val dateIdx = c.getColumnIndex(MediaStore.Files.FileColumns.DATE_MODIFIED)
                val mimeIdx = c.getColumnIndex(MediaStore.Files.FileColumns.MIME_TYPE)

                while (c.moveToNext() && result.size < MAX_ITEMS_PER_TAB) {
                    if (idIdx < 0) break
                    val name = (if (nameIdx >= 0) c.getString(nameIdx) else null)?.trim().orEmpty()
                    if (name.isEmpty() || name.startsWith(".")) continue
                    val id = c.getLong(idIdx)
                    val contentUri = ContentUris.withAppendedId(uri, id)
                    val size = if (sizeIdx >= 0 && !c.isNull(sizeIdx)) c.getLong(sizeIdx).coerceAtLeast(0L) else 0L
                    val dateSec = if (dateIdx >= 0 && !c.isNull(dateIdx)) c.getLong(dateIdx) else 0L
                    val mime = if (mimeIdx >= 0) c.getString(mimeIdx).orEmpty() else ""
                    val dateLabel = formatDateGroup(dateSec, todayStr, dayFmt)
                    result.add(
                        DeviceBrowserItem(
                            key = "file_$id",
                            displayName = name,
                            uriString = contentUri.toString(),
                            size = size,
                            dateAddedSec = dateSec,
                            dateGroup = dateLabel,
                            mimeType = mime,
                            subtitle = "${PathUtils.formatBytes(size)} · $dateLabel",
                        ),
                    )
                }
            }
        } catch (_: Exception) {
        }
        return result
    }

    fun loadInstalledApps(context: Context): List<DeviceBrowserItem> {
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val seen = HashSet<String>()
        val items = mutableListOf<DeviceBrowserItem>()
        try {
            val resolved = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                pm.queryIntentActivities(intent, 0)
            }
            for (ri in resolved) {
                val ai = ri.activityInfo?.applicationInfo ?: continue
                val pkg = ai.packageName ?: continue
                if (pkg == context.packageName || !seen.add(pkg)) continue
                val apkPath = ai.publicSourceDir?.takeIf { it.isNotBlank() } ?: continue
                val apkFile = File(apkPath)
                if (!apkFile.isFile || !apkFile.canRead()) continue
                val label = try {
                    pm.getApplicationLabel(ai).toString().ifBlank { pkg }
                } catch (_: Exception) {
                    pkg
                }
                val size = apkFile.length().coerceAtLeast(0L)
                items.add(
                    DeviceBrowserItem(
                        key = "app_$pkg",
                        displayName = label,
                        filePath = apkPath,
                        size = size,
                        isApp = true,
                        packageName = pkg,
                        subtitle = "${PathUtils.formatBytes(size)} · App",
                    ),
                )
            }
        } catch (_: Exception) {
        }
        return items.sortedBy { it.displayName.lowercase(Locale.ROOT) }
    }

    fun loadMediaThumbnail(context: Context, key: String, uriString: String, isVideo: Boolean): Bitmap? {
        thumbCache.get(key)?.let { return it }
        if (uriString.isBlank()) return null
        val uri = try { uriString.toUri() } catch (_: Exception) { return null }
        val bmp = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                context.contentResolver.loadThumbnail(uri, Size(240, 240), null)
            } else {
                val id = ContentUris.parseId(uri)
                @Suppress("DEPRECATION")
                if (isVideo) {
                    MediaStore.Video.Thumbnails.getThumbnail(
                        context.contentResolver,
                        id,
                        MediaStore.Video.Thumbnails.MINI_KIND,
                        null,
                    )
                } else {
                    MediaStore.Images.Thumbnails.getThumbnail(
                        context.contentResolver,
                        id,
                        MediaStore.Images.Thumbnails.MINI_KIND,
                        null,
                    )
                }
            }
        } catch (_: Exception) {
            null
        }
        if (bmp != null) thumbCache.put(key, bmp)
        return bmp
    }

    fun loadAppIcon(context: Context, packageName: String): Bitmap? {
        val cacheKey = "icon_$packageName"
        thumbCache.get(cacheKey)?.let { return it }
        if (packageName.isBlank()) return null
        val bmp = try {
            val drawable = context.packageManager.getApplicationIcon(packageName)
            val sizePx = 112
            val out = createBitmap(sizePx, sizePx)
            val canvas = Canvas(out)
            drawable.setBounds(0, 0, sizePx, sizePx)
            drawable.draw(canvas)
            out
        } catch (_: Exception) {
            null
        }
        if (bmp != null) thumbCache.put(cacheKey, bmp)
        return bmp
    }

    fun formatDuration(ms: Long): String {
        val totalSec = (ms / 1000L).coerceAtLeast(0L)
        val hours = totalSec / 3600L
        val minutes = (totalSec % 3600L) / 60L
        val seconds = totalSec % 60L
        return if (hours > 0L) {
            String.format(Locale.ROOT, "%d:%02d:%02d", hours, minutes, seconds)
        } else {
            String.format(Locale.ROOT, "%02d:%02d", minutes, seconds)
        }
    }

    private fun formatDateGroup(epochSec: Long, todayStr: String, dayFmt: SimpleDateFormat): String {
        if (epochSec <= 0L) return "Earlier"
        val dateStr = dayFmt.format(Date(epochSec * 1000L))
        if (dateStr == todayStr) return "Today"
        val cal = Calendar.getInstance()
        cal.add(Calendar.DAY_OF_YEAR, -1)
        return if (dateStr == dayFmt.format(cal.time)) "Yesterday" else dateStr
    }
}
