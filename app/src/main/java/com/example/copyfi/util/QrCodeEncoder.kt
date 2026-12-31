package com.example.copyfi.util

/**
 * Pure-Kotlin QR Code encoder (ISO/IEC 18004, Byte mode, Error Correction M, V1–V10).
 * Supports payloads up to 213 UTF-8 bytes — plenty for CopyFi LAN URLs, dynamic tokens, and PINs.
 */
object QrCodeEncoder {
    private val gfExp = IntArray(512)
    private val gfLog = IntArray(256)

    init {
        var x = 1
        for (i in 0 until 255) {
            gfExp[i] = x
            gfLog[x] = i
            x = x shl 1
            if ((x and 0x100) != 0) x = x xor 0x11D
        }
        for (i in 255 until 512) {
            gfExp[i] = gfExp[i - 255]
        }
    }

    private data class VersionSpec(
        val totalDataCw: Int,
        val ecCwPerBlock: Int,
        val g1Blocks: Int,
        val g1DataCw: Int,
        val g2Blocks: Int,
        val g2DataCw: Int,
        val alignmentCenters: IntArray,
    )

    private val versionSpecsM = mapOf(
        1 to VersionSpec(16, 10, 1, 16, 0, 0, intArrayOf()),
        2 to VersionSpec(28, 16, 1, 28, 0, 0, intArrayOf(6, 18)),
        3 to VersionSpec(44, 26, 1, 44, 0, 0, intArrayOf(6, 22)),
        4 to VersionSpec(64, 18, 2, 32, 0, 0, intArrayOf(6, 26)),
        5 to VersionSpec(86, 24, 2, 43, 0, 0, intArrayOf(6, 30)),
        6 to VersionSpec(108, 16, 4, 27, 0, 0, intArrayOf(6, 34)),
        7 to VersionSpec(124, 18, 4, 31, 0, 0, intArrayOf(6, 22, 38)),
        8 to VersionSpec(154, 22, 2, 38, 2, 39, intArrayOf(6, 24, 42)),
        9 to VersionSpec(182, 22, 3, 36, 2, 37, intArrayOf(6, 26, 46)),
        10 to VersionSpec(216, 26, 4, 43, 1, 44, intArrayOf(6, 28, 50)),
    )

    private fun gfMul(a: Int, b: Int): Int = if (a == 0 || b == 0) 0 else gfExp[gfLog[a] + gfLog[b]]

    private fun rsGeneratorPoly(degree: Int): IntArray {
        var g = intArrayOf(1)
        for (i in 0 until degree) {
            val ng = IntArray(g.size + 1)
            val root = gfExp[i]
            for (j in g.indices) {
                ng[j] = ng[j] xor g[j]
                ng[j + 1] = ng[j + 1] xor gfMul(g[j], root)
            }
            g = ng
        }
        return g
    }

    private fun rsRemainder(data: IntArray, ecLen: Int): IntArray {
        val gen = rsGeneratorPoly(ecLen)
        val res = IntArray(ecLen)
        for (b in data) {
            val factor = b xor res[0]
            System.arraycopy(res, 1, res, 0, ecLen - 1)
            res[ecLen - 1] = 0
            if (factor != 0) {
                for (i in 0 until ecLen) {
                    res[i] = res[i] xor gfMul(gen[i + 1], factor)
                }
            }
        }
        return res
    }

    private fun pickVersion(byteLen: Int): Int {
        for (v in 1..10) {
            val spec = versionSpecsM.getValue(v)
            val countBits = if (v <= 9) 8 else 16
            if (4 + countBits + 8 * byteLen <= spec.totalDataCw * 8) return v
        }
        throw IllegalArgumentException("QR payload too long ($byteLen bytes; max 213)")
    }

    private fun encodeCodewords(payload: ByteArray, version: Int): IntArray {
        val spec = versionSpecsM.getValue(version)
        val countBits = if (version <= 9) 8 else 16
        val bits = ArrayList<Int>(spec.totalDataCw * 8)

        fun push(value: Int, nbits: Int) {
            for (i in (nbits - 1) downTo 0) {
                bits.add((value ushr i) and 1)
            }
        }

        push(0b0100, 4)
        push(payload.size, countBits)
        for (b in payload) push(b.toInt() and 0xFF, 8)

        val capBits = spec.totalDataCw * 8
        push(0, minOf(4, capBits - bits.size))
        while (bits.size % 8 != 0) bits.add(0)

        val dataCw = ArrayList<Int>(spec.totalDataCw)
        var idx = 0
        while (idx < bits.size) {
            var byte = 0
            for (j in 0 until 8) {
                byte = (byte shl 1) or bits[idx + j]
            }
            dataCw.add(byte)
            idx += 8
        }

        val pad = intArrayOf(0xEC, 0x11)
        var pidx = 0
        while (dataCw.size < spec.totalDataCw) {
            dataCw.add(pad[pidx and 1])
            pidx++
        }

        val blocksData = mutableListOf<IntArray>()
        val blocksEc = mutableListOf<IntArray>()
        var pos = 0
        repeat(spec.g1Blocks) {
            val blk = dataCw.subList(pos, pos + spec.g1DataCw).toIntArray()
            pos += spec.g1DataCw
            blocksData.add(blk)
            blocksEc.add(rsRemainder(blk, spec.ecCwPerBlock))
        }
        repeat(spec.g2Blocks) {
            val blk = dataCw.subList(pos, pos + spec.g2DataCw).toIntArray()
            pos += spec.g2DataCw
            blocksData.add(blk)
            blocksEc.add(rsRemainder(blk, spec.ecCwPerBlock))
        }

        val maxData = blocksData.maxOf { it.size }
        val out = ArrayList<Int>(spec.totalDataCw + (spec.g1Blocks + spec.g2Blocks) * spec.ecCwPerBlock)
        for (i in 0 until maxData) {
            for (b in blocksData) {
                if (i < b.size) out.add(b[i])
            }
        }
        for (i in 0 until spec.ecCwPerBlock) {
            for (e in blocksEc) out.add(e[i])
        }
        return out.toIntArray()
    }

    private fun bchFormatInfo(ecBits: Int, maskId: Int): Int {
        val data = (ecBits shl 3) or maskId
        var d = data shl 10
        val poly = 0x537
        for (i in 14 downTo 10) {
            if (((d ushr i) and 1) != 0) d = d xor (poly shl (i - 10))
        }
        return ((data shl 10) or d) xor 0x5412
    }

    private fun bchVersionInfo(version: Int): Int {
        var d = version shl 12
        val poly = 0x1F25
        for (i in 17 downTo 12) {
            if (((d ushr i) and 1) != 0) d = d xor (poly shl (i - 12))
        }
        return (version shl 12) or d
    }

    private fun buildBaseMatrix(version: Int): Pair<Array<IntArray>, Array<BooleanArray>> {
        val size = 17 + 4 * version
        val mat = Array(size) { IntArray(size) }
        val func = Array(size) { BooleanArray(size) }

        fun setFunc(r: Int, c: Int, v: Int) {
            if (r in 0 until size && c in 0 until size) {
                mat[r][c] = v
                func[r][c] = true
            }
        }

        fun placeFinder(r0: Int, c0: Int) {
            for (dr in -1..7) {
                for (dc in -1..7) {
                    val r = r0 + dr
                    val c = c0 + dc
                    if (r !in 0 until size || c !in 0 until size) continue
                    val v = when {
                        dr == -1 || dr == 7 || dc == -1 || dc == 7 -> 0
                        dr == 0 || dr == 6 || dc == 0 || dc == 6 || (dr in 2..4 && dc in 2..4) -> 1
                        else -> 0
                    }
                    setFunc(r, c, v)
                }
            }
        }

        placeFinder(0, 0)
        placeFinder(0, size - 7)
        placeFinder(size - 7, 0)

        for (i in 8 until size - 8) {
            val v = if (i % 2 == 0) 1 else 0
            setFunc(6, i, v)
            setFunc(i, 6, v)
        }

        val centers = versionSpecsM.getValue(version).alignmentCenters
        for (cy in centers) {
            for (cx in centers) {
                if (func[cy][cx]) continue
                for (dr in -2..2) {
                    for (dc in -2..2) {
                        val d = maxOf(kotlin.math.abs(dr), kotlin.math.abs(dc))
                        setFunc(cy + dr, cx + dc, if (d == 0 || d == 2) 1 else 0)
                    }
                }
            }
        }

        for (i in 0 until 9) {
            if (i != 6) {
                setFunc(8, i, 0)
                setFunc(i, 8, 0)
            }
        }
        for (i in 0 until 8) setFunc(8, size - 1 - i, 0)
        for (i in 0 until 7) setFunc(size - 1 - i, 8, 0)
        setFunc(4 * version + 9, 8, 1)

        if (version >= 7) {
            val vinfo = bchVersionInfo(version)
            for (i in 0 until 18) {
                val bit = (vinfo ushr i) and 1
                val r = i / 3
                val c = size - 11 + (i % 3)
                setFunc(r, c, bit)
                setFunc(c, r, bit)
            }
        }
        return mat to func
    }

    private fun maskBit(maskId: Int, r: Int, c: Int): Boolean = when (maskId) {
        0 -> (r + c) % 2 == 0
        1 -> r % 2 == 0
        2 -> c % 3 == 0
        3 -> (r + c) % 3 == 0
        4 -> (r / 2 + c / 3) % 2 == 0
        5 -> ((r * c) % 2 + (r * c) % 3) == 0
        6 -> (((r * c) % 2 + (r * c) % 3) % 2) == 0
        else -> (((r + c) % 2 + (r * c) % 3) % 2) == 0
    }

    private fun placeFormatInfo(mat: Array<IntArray>, size: Int, maskId: Int) {
        val fmt = bchFormatInfo(0b00, maskId)
        val bits = IntArray(15) { i -> (fmt ushr i) and 1 }
        val tl = arrayOf(
            8 to 0, 8 to 1, 8 to 2, 8 to 3, 8 to 4, 8 to 5, 8 to 7, 8 to 8,
            7 to 8, 5 to 8, 4 to 8, 3 to 8, 2 to 8, 1 to 8, 0 to 8,
        )
        for (i in tl.indices) mat[tl[i].first][tl[i].second] = bits[14 - i]
        val sec = arrayOf(
            size - 1 to 8, size - 2 to 8, size - 3 to 8, size - 4 to 8,
            size - 5 to 8, size - 6 to 8, size - 7 to 8,
            8 to size - 8, 8 to size - 7, 8 to size - 6, 8 to size - 5,
            8 to size - 4, 8 to size - 3, 8 to size - 2, 8 to size - 1,
        )
        for (i in sec.indices) mat[sec[i].first][sec[i].second] = bits[14 - i]
    }

    private fun penaltyScore(mat: Array<IntArray>): Int {
        val n = mat.size
        var score = 0
        for (r in 0 until n) {
            var run = 1
            for (c in 1 until n) {
                if (mat[r][c] == mat[r][c - 1]) run++
                else {
                    if (run >= 5) score += run - 2
                    run = 1
                }
            }
            if (run >= 5) score += run - 2
        }
        for (c in 0 until n) {
            var run = 1
            for (r in 1 until n) {
                if (mat[r][c] == mat[r - 1][c]) run++
                else {
                    if (run >= 5) score += run - 2
                    run = 1
                }
            }
            if (run >= 5) score += run - 2
        }
        for (r in 0 until n - 1) {
            for (c in 0 until n - 1) {
                val v = mat[r][c]
                if (mat[r][c + 1] == v && mat[r + 1][c] == v && mat[r + 1][c + 1] == v) score += 3
            }
        }
        val p1 = intArrayOf(1, 0, 1, 1, 1, 0, 1, 0, 0, 0, 0)
        val p2 = intArrayOf(0, 0, 0, 0, 1, 0, 1, 1, 1, 0, 1)
        for (r in 0 until n) {
            for (c in 0..(n - 11)) {
                var m1 = true
                var m2 = true
                for (k in 0 until 11) {
                    if (mat[r][c + k] != p1[k]) m1 = false
                    if (mat[r][c + k] != p2[k]) m2 = false
                }
                if (m1 || m2) score += 40
            }
        }
        for (c in 0 until n) {
            for (r in 0..(n - 11)) {
                var m1 = true
                var m2 = true
                for (k in 0 until 11) {
                    if (mat[r + k][c] != p1[k]) m1 = false
                    if (mat[r + k][c] != p2[k]) m2 = false
                }
                if (m1 || m2) score += 40
            }
        }
        var dark = 0
        for (r in 0 until n) for (c in 0 until n) dark += mat[r][c]
        val pct = dark * 100 / (n * n)
        val prev5 = (pct / 5) * 5
        val next5 = prev5 + 5
        score += minOf(kotlin.math.abs(prev5 - 50) / 5, kotlin.math.abs(next5 - 50) / 5) * 10
        return score
    }

    fun encodeMatrix(text: String): List<List<Boolean>> {
        val payload = text.toByteArray(Charsets.UTF_8)
        val version = pickVersion(payload.size)
        val codewords = encodeCodewords(payload, version)
        val bitstream = IntArray(codewords.size * 8)
        var bi = 0
        for (cw in codewords) {
            for (i in 7 downTo 0) bitstream[bi++] = (cw ushr i) and 1
        }
        val (base, func) = buildBaseMatrix(version)
        val size = base.size
        val dataMat = Array(size) { r -> base[r].clone() }
        var bitPos = 0
        var col = size - 1
        var upward = true
        while (col > 0) {
            if (col == 6) col--
            val rows = if (upward) (size - 1 downTo 0) else (0 until size)
            for (r in rows) {
                for (dc in intArrayOf(0, -1)) {
                    val c = col + dc
                    if (!func[r][c]) {
                        dataMat[r][c] = if (bitPos < bitstream.size) bitstream[bitPos++] else 0
                    }
                }
            }
            col -= 2
            upward = !upward
        }

        var bestMat: Array<IntArray>? = null
        var bestScore = Int.MAX_VALUE
        for (maskId in 0 until 8) {
            val cand = Array(size) { r -> dataMat[r].clone() }
            for (r in 0 until size) {
                for (c in 0 until size) {
                    if (!func[r][c] && maskBit(maskId, r, c)) cand[r][c] = cand[r][c] xor 1
                }
            }
            placeFormatInfo(cand, size, maskId)
            val sc = penaltyScore(cand)
            if (sc < bestScore) {
                bestScore = sc
                bestMat = cand
            }
        }
        val winner = bestMat ?: return emptyList()
        return winner.map { row -> row.map { it == 1 } }
    }
}
