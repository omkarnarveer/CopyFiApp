package com.example.copyfi.server

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Calendar
import java.util.zip.CRC32

/**
 * Deterministic ZIP64-capable ZIP_STORED stream with exact Content-Length & HTTP Range resume.
 * Port of copyfi/zip_stream.py so Android can stream folders/multi-file inbox items with real
 * progress bars and resume without double disk space or temp files.
 */
class ZipStoredStream(sources: List<ZipSourceEntry>) {
    companion object {
        private const val FLAG_UTF8 = 0x0800
        private const val FLAG_DATA_DESC = 0x0008
        private const val FLAGS = FLAG_UTF8 or FLAG_DATA_DESC
        private const val ZIP64_LIMIT = 0xFFFFFFFFL
        private const val COUNT64_LIMIT = 0xFFFF
        private const val READ_CHUNK = 1024 * 1024
    }

    data class ZipSourceEntry(
        val arcName: String,
        val size: Long,
        val mtimeMs: Long,
        val openStream: () -> InputStream,
    )

    private data class EntryLayout(
        val source: ZipSourceEntry,
        val arcBytes: ByteArray,
        val size: Long,
        val dosTime: Int,
        val dosDate: Int,
        val localOffset: Long,
        val localHeaderLen: Int,
        val dataOffset: Long,
        val descOffset: Long,
        val descLen: Int,
        val needSizeZip64: Boolean,
        val needCdOffsetZip64: Boolean,
        val cdExtra: ByteArray,
        val cdHeaderLen: Int,
    )

    private val entries = mutableListOf<EntryLayout>()
    val cdOffset: Long
    val cdSize: Long
    val needEocd64: Boolean
    val eocdOffset: Long
    val tailSize: Long
    val totalSize: Long

    init {
        var offset = 0L
        for (src in sources) {
            val cleanArc = src.arcName.replace('\\', '/').trimStart('/')
            val arcBytes = cleanArc.toByteArray(Charsets.UTF_8)
            if (arcBytes.isEmpty()) continue
            val sz = src.size.coerceAtLeast(0L)
            val (dosTime, dosDate) = toDosDateTime(src.mtimeMs)
            val needSz = sz >= ZIP64_LIMIT
            val needOff = offset >= ZIP64_LIMIT
            val lfhExtraLen = if (needSz) 20 else 0
            val lfhLen = 30 + arcBytes.size + lfhExtraLen
            val descLen = if (needSz) 24 else 16

            val cdPayloadBuf = ByteArrayOutputStream()
            if (needSz) {
                cdPayloadBuf.write(leLong(sz))
                cdPayloadBuf.write(leLong(sz))
            }
            if (needOff) {
                cdPayloadBuf.write(leLong(offset))
            }
            val cdPayload = cdPayloadBuf.toByteArray()
            val cdExtra = if (cdPayload.isNotEmpty()) {
                ByteBuffer.allocate(4 + cdPayload.size).order(ByteOrder.LITTLE_ENDIAN)
                    .putShort(0x0001.toShort())
                    .putShort(cdPayload.size.toShort())
                    .put(cdPayload)
                    .array()
            } else ByteArray(0)
            val cdLen = 46 + arcBytes.size + cdExtra.size
            val e = EntryLayout(
                source = src,
                arcBytes = arcBytes,
                size = sz,
                dosTime = dosTime,
                dosDate = dosDate,
                localOffset = offset,
                localHeaderLen = lfhLen,
                dataOffset = offset + lfhLen,
                descOffset = offset + lfhLen + sz,
                descLen = descLen,
                needSizeZip64 = needSz,
                needCdOffsetZip64 = needOff,
                cdExtra = cdExtra,
                cdHeaderLen = cdLen,
            )
            entries.add(e)
            offset += lfhLen + sz + descLen
        }
        cdOffset = offset
        cdSize = entries.sumOf { it.cdHeaderLen.toLong() }
        needEocd64 = entries.size >= COUNT64_LIMIT || cdSize >= ZIP64_LIMIT || cdOffset >= ZIP64_LIMIT
        eocdOffset = cdOffset + cdSize
        tailSize = if (needEocd64) 98L else 22L
        totalSize = eocdOffset + tailSize
    }

    private fun toDosDateTime(mtimeMs: Long): Pair<Int, Int> {
        val cal = Calendar.getInstance()
        if (mtimeMs > 0L) cal.timeInMillis = mtimeMs
        else cal.set(2020, Calendar.JANUARY, 1, 0, 0, 0)
        val year = cal.get(Calendar.YEAR).coerceIn(1980, 2107)
        val month = cal.get(Calendar.MONTH) + 1
        val day = cal.get(Calendar.DAY_OF_MONTH)
        val hour = cal.get(Calendar.HOUR_OF_DAY)
        val min = cal.get(Calendar.MINUTE)
        val sec = cal.get(Calendar.SECOND)
        val dosTime = (hour shl 11) or (min shl 5) or (sec / 2)
        val dosDate = ((year - 1980) shl 9) or (month shl 5) or day
        return dosTime to dosDate
    }

    private fun leLong(v: Long): ByteArray =
        ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(v).array()

    private fun buildLocalHeader(e: EntryLayout): ByteArray {
        val extra = if (e.needSizeZip64) {
            ByteBuffer.allocate(20).order(ByteOrder.LITTLE_ENDIAN)
                .putShort(0x0001.toShort()).putShort(16.toShort()).putLong(0L).putLong(0L).array()
        } else ByteArray(0)
        val ver = if (e.needSizeZip64) 45 else 20
        val csize = if (e.needSizeZip64) ZIP64_LIMIT.toInt() else 0
        val usize = if (e.needSizeZip64) ZIP64_LIMIT.toInt() else 0
        return ByteBuffer.allocate(30 + e.arcBytes.size + extra.size)
            .order(ByteOrder.LITTLE_ENDIAN)
            .put(byteArrayOf('P'.code.toByte(), 'K'.code.toByte(), 0x03, 0x04))
            .putShort(ver.toShort())
            .putShort(FLAGS.toShort())
            .putShort(0) // ZIP_STORED
            .putShort(e.dosTime.toShort())
            .putShort(e.dosDate.toShort())
            .putInt(0)
            .putInt(csize)
            .putInt(usize)
            .putShort(e.arcBytes.size.toShort())
            .putShort(extra.size.toShort())
            .put(e.arcBytes)
            .put(extra)
            .array()
    }

    private fun buildDataDescriptor(e: EntryLayout, crc: Long): ByteArray {
        val crcInt = (crc and 0xFFFFFFFFL).toInt()
        return if (e.needSizeZip64) {
            ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN)
                .put(byteArrayOf('P'.code.toByte(), 'K'.code.toByte(), 0x07, 0x08))
                .putInt(crcInt).putLong(e.size).putLong(e.size).array()
        } else {
            ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
                .put(byteArrayOf('P'.code.toByte(), 'K'.code.toByte(), 0x07, 0x08))
                .putInt(crcInt).putInt(e.size.toInt()).putInt(e.size.toInt()).array()
        }
    }

    private fun buildCdHeader(e: EntryLayout, crc: Long): ByteArray {
        val needZ64 = e.needSizeZip64 || e.needCdOffsetZip64
        val ver = if (needZ64) 45 else 20
        val csize = if (e.needSizeZip64) ZIP64_LIMIT.toInt() else e.size.toInt()
        val usize = if (e.needSizeZip64) ZIP64_LIMIT.toInt() else e.size.toInt()
        val off = if (e.needCdOffsetZip64) ZIP64_LIMIT.toInt() else e.localOffset.toInt()
        return ByteBuffer.allocate(46 + e.arcBytes.size + e.cdExtra.size)
            .order(ByteOrder.LITTLE_ENDIAN)
            .put(byteArrayOf('P'.code.toByte(), 'K'.code.toByte(), 0x01, 0x02))
            .putShort(ver.toShort()).putShort(ver.toShort())
            .putShort(FLAGS.toShort()).putShort(0)
            .putShort(e.dosTime.toShort()).putShort(e.dosDate.toShort())
            .putInt((crc and 0xFFFFFFFFL).toInt())
            .putInt(csize).putInt(usize)
            .putShort(e.arcBytes.size.toShort()).putShort(e.cdExtra.size.toShort())
            .putShort(0).putShort(0).putShort(0).putInt(0)
            .putInt(off)
            .put(e.arcBytes).put(e.cdExtra)
            .array()
    }

    private fun buildTail(): ByteArray {
        val n = entries.size
        val buf = ByteArrayOutputStream()
        if (needEocd64) {
            val e64 = ByteBuffer.allocate(56).order(ByteOrder.LITTLE_ENDIAN)
                .put(byteArrayOf('P'.code.toByte(), 'K'.code.toByte(), 0x06, 0x06))
                .putLong(44L).putShort(45).putShort(45).putInt(0).putInt(0)
                .putLong(n.toLong()).putLong(n.toLong())
                .putLong(cdSize).putLong(cdOffset)
                .array()
            val loc = ByteBuffer.allocate(20).order(ByteOrder.LITTLE_ENDIAN)
                .put(byteArrayOf('P'.code.toByte(), 'K'.code.toByte(), 0x06, 0x07))
                .putInt(0).putLong(eocdOffset).putInt(1).array()
            buf.write(e64)
            buf.write(loc)
        }
        val eocd = ByteBuffer.allocate(22).order(ByteOrder.LITTLE_ENDIAN)
            .put(byteArrayOf('P'.code.toByte(), 'K'.code.toByte(), 0x05, 0x06))
            .putShort(0).putShort(0)
            .putShort(minOf(n, COUNT64_LIMIT).toShort())
            .putShort(minOf(n, COUNT64_LIMIT).toShort())
            .putInt(minOf(cdSize, ZIP64_LIMIT).toInt())
            .putInt(minOf(cdOffset, ZIP64_LIMIT).toInt())
            .putShort(0)
            .array()
        buf.write(eocd)
        return buf.toByteArray()
    }

    private fun computeFileCrc(src: ZipSourceEntry): Long {
        val crc = CRC32()
        val buf = ByteArray(READ_CHUNK)
        var rem = src.size
        try {
            src.openStream().use { ins ->
                while (rem > 0L) {
                    val n = ins.read(buf, 0, minOf(READ_CHUNK.toLong(), rem).toInt())
                    if (n <= 0) break
                    crc.update(buf, 0, n)
                    rem -= n
                }
            }
        } catch (_: Exception) {
            return 0L
        }
        return crc.value
    }

    private fun emitSlice(
        buf: ByteArray,
        bufStart: Long,
        reqStart: Long,
        reqEndExcl: Long,
        emit: (ByteArray, Int, Int) -> Unit,
    ) {
        val bufEnd = bufStart + buf.size
        val lo = maxOf(bufStart, reqStart)
        val hi = minOf(bufEnd, reqEndExcl)
        if (lo < hi) {
            emit(buf, (lo - bufStart).toInt(), (hi - lo).toInt())
        }
    }

    fun writeRange(
        start: Long = 0L,
        end: Long = totalSize - 1L,
        onProgress: ((delta: Int, completedArc: String?, isFullEnd: Boolean) -> Unit)? = null,
        emit: (ByteArray, Int, Int) -> Unit,
    ) {
        if (totalSize <= 0L) return
        val reqStart = start.coerceAtLeast(0L)
        val reqEnd = end.coerceAtMost(totalSize - 1L)
        if (reqStart > reqEnd) return
        val reqEndExcl = reqEnd + 1L
        val needCd = reqEndExcl > cdOffset
        val crcs = LongArray(entries.size)
        val readBuf = ByteArray(READ_CHUNK)

        for (idx in entries.indices) {
            val e = entries[idx]
            val entryEnd = e.descOffset + e.descLen
            if (entryEnd <= reqStart || e.localOffset >= reqEndExcl) {
                if (needCd) crcs[idx] = computeFileCrc(e.source)
                continue
            }
            val lfh = buildLocalHeader(e)
            emitSlice(lfh, e.localOffset, reqStart, reqEndExcl, emit)

            val needCrc = needCd || (e.descOffset < reqEndExcl && e.descOffset + e.descLen > reqStart)
            val crc = CRC32()
            val dataEnd = e.dataOffset + e.size
            if (e.size > 0L) {
                var bytesRead = 0L
                try {
                    e.source.openStream().use { ins ->
                        if (!needCrc && reqStart > e.dataOffset) {
                            var toSkip = minOf(e.size, reqStart - e.dataOffset)
                            while (toSkip > 0L) {
                                val skipped = ins.skip(toSkip)
                                if (skipped > 0L) toSkip -= skipped
                                else {
                                    val r = ins.read(readBuf, 0, minOf(READ_CHUNK.toLong(), toSkip).toInt())
                                    if (r <= 0) break
                                    toSkip -= r
                                }
                            }
                            bytesRead = minOf(e.size, reqStart - e.dataOffset)
                        }
                        while (bytesRead < e.size) {
                            val curPos = e.dataOffset + bytesRead
                            if (!needCrc && curPos >= reqEndExcl) break
                            val toRead = minOf(READ_CHUNK.toLong(), e.size - bytesRead).toInt()
                            val n = ins.read(readBuf, 0, toRead)
                            val len: Int
                            if (n <= 0) {
                                java.util.Arrays.fill(readBuf, 0, toRead, 0.toByte())
                                len = toRead
                            } else {
                                len = n
                            }
                            if (needCrc) crc.update(readBuf, 0, len)
                            val lo = maxOf(curPos, reqStart)
                            val hi = minOf(curPos + len, reqEndExcl)
                            if (lo < hi) {
                                val off = (lo - curPos).toInt()
                                val cnt = (hi - lo).toInt()
                                emit(readBuf, off, cnt)
                                onProgress?.invoke(cnt, null, false)
                            }
                            bytesRead += len
                        }
                    }
                } catch (_: Exception) {
                    var rem = e.size - bytesRead
                    while (rem > 0L) {
                        val curPos = e.dataOffset + bytesRead
                        val toZero = minOf(READ_CHUNK.toLong(), rem).toInt()
                        java.util.Arrays.fill(readBuf, 0, toZero, 0.toByte())
                        if (needCrc) crc.update(readBuf, 0, toZero)
                        val lo = maxOf(curPos, reqStart)
                        val hi = minOf(curPos + toZero, reqEndExcl)
                        if (lo < hi) emit(readBuf, (lo - curPos).toInt(), (hi - lo).toInt())
                        bytesRead += toZero
                        rem -= toZero
                    }
                }
            }
            crcs[idx] = crc.value
            if (onProgress != null && reqStart <= e.dataOffset && reqEndExcl >= dataEnd) {
                onProgress(0, e.source.arcName, false)
            }
            val desc = buildDataDescriptor(e, crcs[idx])
            emitSlice(desc, e.descOffset, reqStart, reqEndExcl, emit)
        }

        if (needCd) {
            var cdPos = cdOffset
            for (idx in entries.indices) {
                val cdh = buildCdHeader(entries[idx], crcs[idx])
                emitSlice(cdh, cdPos, reqStart, reqEndExcl, emit)
                cdPos += cdh.size
            }
            val tail = buildTail()
            emitSlice(tail, eocdOffset, reqStart, reqEndExcl, emit)
        }
        if (onProgress != null && reqStart == 0L && reqEnd == totalSize - 1L) {
            onProgress(0, null, true)
        }
    }
}
