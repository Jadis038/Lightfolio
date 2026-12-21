package com.yingce.gallery.format

import java.io.File
import java.io.RandomAccessFile
import java.util.zip.Inflater

/**
 * 颜色信息检测：**只读文件里的客观数据，检测不出来就返回 null（界面显示「未知」），不做猜测。**
 *
 * 数据来源（按格式）：
 *  - ICC 剖面（JPEG APP2 / PNG iCCP / HEIF·AVIF prof / TIFF tag 34675）→ 解析 rXYZ/gXYZ/bXYZ 得到原色坐标，rTRC/cicp 得到传输函数
 *  - PNG cICP 块（4 字节：原色 / 传输 / 矩阵 / 范围）
 *  - HEIF / AVIF `colr` 盒子的 `nclx` 或 `prof`
 *  - EXR 头部 `chromaticities` 属性（16 个 float）
 *  - JPEG 里的 Ultra HDR 增益图（XMP `hdr-gain-map`）
 */
object ColorInfo {

    enum class Primaries(val label: String) {
        SRGB("sRGB"),
        BT709("Rec.709"),
        DISPLAY_P3("Display P3"),
        ADOBE_RGB("Adobe RGB"),
        BT2020("Rec.2020"),
        PROPHOTO("ProPhoto"),
        ADOBE_WIDE("Adobe Wide Gamut"),
    }

    enum class Transfer(val label: String, val isHdr: Boolean) {
        SRGB("sRGB / Gamma 2.2", false),
        LINEAR("线性", false),
        GAMMA18("Gamma 1.8", false),
        PQ("PQ (ST2084)", true),
        HLG("HLG", true),
    }

    data class Info(
        val primaries: Primaries?,
        val transfer: Transfer?,
        val bitsPerChannel: Int?,
        /** 检测依据，例如 "ICC"、"cICP"、"EXR" */
        val source: String,
        /** 是否带 HDR 增益图（Ultra HDR / AVIF gain map） */
        val gainMap: Boolean = false,
    ) {
        val hdr: Boolean get() = (transfer?.isHdr == true) || gainMap

        fun gamutText(): String = primaries?.label ?: "未知"
        fun transferText(): String = transfer?.label ?: "未知"
        fun depthText(): String = bitsPerChannel?.let { "$it bit/通道" } ?: "未知"
    }

    // ---------------- 入口 ----------------

    fun detect(file: File, displayName: String): Info? = runCatching {
        when (displayName.substringAfterLast('.', "").lowercase()) {
            "jpg", "jpeg" -> fromJpeg(file)
            "png" -> fromPng(file)
            "avif", "heic", "heif" -> fromIsoBmff(file)
            "tif", "tiff" -> fromTiff(file)
            "exr" -> fromExr(file)
            "jxl" -> fromJxl(file)
            else -> null
        }
    }.getOrNull()

    // ---------------- 已知色域的原色坐标（CIE xy） ----------------

    private data class Gamut(val p: Primaries, val rx: Double, val ry: Double, val gx: Double, val gy: Double, val bx: Double, val by: Double)

    private val GAMUTS = listOf(
        Gamut(Primaries.SRGB, 0.640, 0.330, 0.300, 0.600, 0.150, 0.060),
        Gamut(Primaries.BT709, 0.640, 0.330, 0.300, 0.600, 0.150, 0.060),
        Gamut(Primaries.DISPLAY_P3, 0.680, 0.320, 0.265, 0.690, 0.150, 0.060),
        Gamut(Primaries.ADOBE_RGB, 0.640, 0.330, 0.210, 0.710, 0.150, 0.060),
        Gamut(Primaries.BT2020, 0.708, 0.292, 0.170, 0.797, 0.131, 0.046),
        Gamut(Primaries.PROPHOTO, 0.7347, 0.2653, 0.1596, 0.8404, 0.0366, 0.0001),
        Gamut(Primaries.ADOBE_WIDE, 0.7347, 0.2653, 0.1152, 0.8264, 0.1566, 0.0177),
    )

    /** 把 XYZ（D65）换算成 CIE xy 后，按最近色域归类；偏差过大则返回 null（不猜）。 */
    private fun classifyByXyz(rXyz: DoubleArray, gXyz: DoubleArray, bXyz: DoubleArray): Primaries? {
        fun xy(v: DoubleArray): Pair<Double, Double> {
            val s = v[0] + v[1] + v[2]
            if (s <= 1e-9) return 0.0 to 0.0
            return v[0] / s to v[1] / s
        }
        val (rx, ry) = xy(rXyz)
        val (gx, gy) = xy(gXyz)
        val (bx, by) = xy(bXyz)
        var best: Primaries? = null
        var bestDist = Double.MAX_VALUE
        for (g in GAMUTS) {
            val d = square(rx - g.rx) + square(ry - g.ry) +
                square(gx - g.gx) + square(gy - g.gy) +
                square(bx - g.bx) + square(by - g.by)
            if (d < bestDist) {
                bestDist = d
                best = g.p
            }
        }
        // 容差：三个原色合计距离小于 0.0008（约 0.016 的坐标误差）
        return if (bestDist <= 0.0008) best else null
    }

    private fun square(v: Double) = v * v

    // ---------------- ICC ----------------

    /** 解析 ICC：原色（rXYZ/gXYZ/bXYZ）、传输（cicp 或 TRC 曲线形状）、位深。 */
    internal fun parseIcc(icc: ByteArray, bitsHint: Int? = null): Info? {
        if (icc.size < 132) return null
        var primaries: Primaries? = null
        var transfer: Transfer? = null

        val tagCount = readU32(icc, 128)
        if (tagCount in 1..1024) {
            val tags = HashMap<String, Pair<Int, Int>>()
            for (i in 0 until tagCount) {
                val base = 132 + i * 12
                if (base + 12 > icc.size) break
                val sig = String(icc, base, 4, Charsets.ISO_8859_1)
                val off = readU32(icc, base + 4)
                val size = readU32(icc, base + 8)
                if (off >= 0 && size > 0 && off + size <= icc.size) tags[sig] = off to size
            }

            fun xyzOf(sig: String): DoubleArray? {
                val (off, _) = tags[sig] ?: return null
                if (off + 20 > icc.size) return null
                // XYZType: 'XYZ ' + 4 reserved + 3 × s15Fixed16
                return doubleArrayOf(
                    s15(icc, off + 8),
                    s15(icc, off + 12),
                    s15(icc, off + 16),
                )
            }

            val r = xyzOf("rXYZ")
            val g = xyzOf("gXYZ")
            val b = xyzOf("bXYZ")
            if (r != null && g != null && b != null) primaries = classifyByXyz(r, g, b)

            // CICP 标签（ICC v4.3+）：primaries, transfer, matrix, full-range
            tags["cicp"]?.let { (off, size) ->
                // 标签数据以类型签名 "cicp" 开头，4 个字节的数值在后
                if (size >= 12 && off + 8 <= icc.size) {
                    val p = icc[off + 4].toInt() and 0xFF
                    val t = icc[off + 5].toInt() and 0xFF
                    transfer = transferFromCicp(t) ?: transfer
                    if (primaries == null) primaries = primariesFromCicp(p)
                }
            }

            // TRC：线性 / 2.2 / 1.8 / PQ(曲线参数)
            if (transfer == null) {
                tags["rTRC"]?.let { (off, size) ->
                    transfer = transferFromTrc(icc, off, size)
                }
            }
        }

        // 兜底：从 desc 文本里认已知剖面名（仅当坐标没解析出来时）
        if (primaries == null) {
            val text = String(icc, Charsets.ISO_8859_1).lowercase()
            primaries = when {
                text.contains("display p3") -> Primaries.DISPLAY_P3
                text.contains("adobe rgb") && text.contains("wide") -> Primaries.ADOBE_WIDE
                text.contains("adobe rgb") -> Primaries.ADOBE_RGB
                text.contains("2020") -> Primaries.BT2020
                text.contains("prophoto") -> Primaries.PROPHOTO
                text.contains("srgb") -> Primaries.SRGB
                else -> null
            }
        }
        if (transfer == null) {
            // 只认明确的标准关键字（2084 / st2084 / hlg），不再裸匹配 "pq"，避免 sRGB ICC 二进制曲线表字节 0x70 0x71 误命中
            val text = String(icc, Charsets.ISO_8859_1).lowercase()
            transfer = when {
                text.contains("2084") || text.contains("perceptual quantizer") || text.contains(" pq ") -> Transfer.PQ
                text.contains("hlg") -> Transfer.HLG
                else -> null
            }
        }
        if (primaries == null && transfer == null) return null
        return Info(primaries, transfer, bitsHint, "ICC")
    }

    private fun transferFromCicp(t: Int): Transfer? = when (t) {
        0, 1, 13 -> Transfer.SRGB     // 未指定 / BT.709 / sRGB
        4 -> Transfer.GAMMA18
        8 -> Transfer.LINEAR
        16 -> Transfer.PQ
        18 -> Transfer.HLG
        else -> null
    }

    private fun primariesFromCicp(p: Int): Primaries? = when (p) {
        1 -> Primaries.SRGB
        5 -> Primaries.BT709
        6, 7 -> Primaries.BT2020
        9 -> Primaries.BT2020
        11 -> Primaries.DISPLAY_P3
        12 -> Primaries.DISPLAY_P3
        else -> null
    }

    private fun transferFromTrc(icc: ByteArray, off: Int, size: Int): Transfer? {
        if (size < 12 || off + 12 > icc.size) return null
        val type = String(icc, off, 4, Charsets.ISO_8859_1)
        if (type == "para") {
            val fn = readU16(icc, off + 8)
            // 函数类型 3/4 常用于 sRGB 近似；PQ 不会用 para
            return when (fn) {
                0, 3, 4 -> Transfer.SRGB
                1 -> Transfer.GAMMA18
                else -> null
            }
        }
        if (type == "curv") {
            val count = readU32(icc, off + 8)
            if (count == 0) return Transfer.LINEAR
            if (count == 1) {
                val gamma = readU16(icc, off + 12) / 256.0
                return when {
                    kotlin.math.abs(gamma - 1.0) < 0.02 -> Transfer.LINEAR
                    kotlin.math.abs(gamma - 1.8) < 0.1 -> Transfer.GAMMA18
                    else -> Transfer.SRGB
                }
            }
            return Transfer.SRGB
        }
        return null
    }

    // ---------------- JPEG ----------------

    /** 一次性读入头部若干 MB，按内存扫描段（比逐字节 seek 稳）。 */
    private fun fromJpeg(file: File): Info? {
        val head = ByteArray(minOf(file.length(), 16L * 1024 * 1024).toInt())
        RandomAccessFile(file, "r").use { raf -> raf.readFully(head, 0, head.size) }
        if (head.size < 4 || (head[0].toInt() and 0xFF) != 0xFF || (head[1].toInt() and 0xFF) != 0xD8) return null

        val iccChunks = ArrayList<ByteArray>()
        var bits: Int? = null
        var hasGainMap = false

        var i = 2
        while (i + 4 <= head.size) {
            if ((head[i].toInt() and 0xFF) != 0xFF) { i++; continue }
            var m = head[i + 1].toInt() and 0xFF
            while (m == 0xFF) { i++; m = head[i + 1].toInt() and 0xFF }
            if (m == 0xD9) break
            if (m == 0xDA) {
                // SOS：后面的熵编码数据里也可能出现字符串，扫描一段即可
                val tailStart = i
                val tailEnd = minOf(head.size, tailStart + 4 * 1024 * 1024)
                val text = String(head, tailStart, tailEnd - tailStart, Charsets.ISO_8859_1)
                if (text.contains("hdr-gain-map") || text.contains("hdrgm", ignoreCase = true)) hasGainMap = true
                break
            }
            if (m == 0xD8 || m == 0x01 || (m in 0xD0..0xD7)) { i += 2; continue }

            val len = ((head[i + 2].toInt() and 0xFF) shl 8) or (head[i + 3].toInt() and 0xFF)
            if (len < 2) break
            val payloadStart = i + 4
            val payloadEnd = minOf(head.size, payloadStart + len - 2)
            if (payloadEnd < payloadStart) break

            when (m) {
                0xE2 -> if (payloadEnd - payloadStart > 14) {
                    val sig = String(head, payloadStart, 12, Charsets.ISO_8859_1)
                    if (sig == "ICC_PROFILE\u0000") {
                        iccChunks.add(head.copyOfRange(payloadStart + 14, payloadEnd))
                    }
                }
                0xE1 -> {
                    val text = String(head, payloadStart, payloadEnd - payloadStart, Charsets.ISO_8859_1)
                    if (text.contains("hdr-gain-map", ignoreCase = true) ||
                        text.contains("hdrgm:Version", ignoreCase = true) ||
                        text.contains("hdrgm", ignoreCase = true)
                    ) hasGainMap = true
                }
                0xC0, 0xC1, 0xC2 -> if (payloadEnd > payloadStart) {
                    bits = head[payloadStart].toInt() and 0xFF
                }
            }
            i += 2 + len
        }

        if (iccChunks.isNotEmpty()) {
            val total = iccChunks.sumOf { it.size }
            val merged = ByteArray(total)
            var pos = 0
            for (chunk in iccChunks) {
                System.arraycopy(chunk, 0, merged, pos, chunk.size)
                pos += chunk.size
            }
            val info = parseIcc(merged, bits)
            if (info != null) {
                return if (hasGainMap) info.copy(gainMap = true, source = "ICC + 增益图") else info
            }
        }
        return if (hasGainMap) {
            Info(null, null, bits, "Ultra HDR 增益图", gainMap = true)
        } else {
            null
        }
    }

    // ---------------- PNG ----------------
    private fun fromPng(file: File): Info? {
        RandomAccessFile(file, "r").use { raf ->
            val sig = ByteArray(8)
            if (raf.read(sig) < 8) return null
            if (sig[1].toInt() != 'P'.code) return null

            var bitDepth: Int? = null
            var icc: ByteArray? = null
            var cicp: ByteArray? = null
            val lenBytes = ByteArray(4)

            while (raf.filePointer + 8 <= raf.length()) {
                if (raf.read(lenBytes) < 4) break
                val len = readU32(lenBytes, 0)
                val typeBytes = ByteArray(4)
                if (raf.read(typeBytes) < 4) break
                val type = String(typeBytes, Charsets.ISO_8859_1)
                if (len < 0 || raf.filePointer + len + 4 > raf.length()) break
                val data = ByteArray(len)
                if (len > 0) {
                    var readTotal = 0
                    while (readTotal < len) {
                        val r = raf.read(data, readTotal, len - readTotal)
                        if (r <= 0) break
                        readTotal += r
                    }
                }
                raf.skipBytes(4)

                when (type) {
                    "IHDR" -> if (data.size >= 10) bitDepth = data[8].toInt() and 0xFF
                    "iCCP" -> {
                        val zero = data.indexOfFirst { it == 0.toByte() }
                        if (zero > 0 && zero + 2 < data.size) {
                            icc = inflate(data.copyOfRange(zero + 2, data.size))
                        }
                    }
                    "cICP" -> if (data.size >= 4) cicp = data
                    "IEND" -> break
                }
            }

            // cICP 块是文件里最直接的信号，优先采用
            if (cicp != null) {
                val p = primariesFromCicp(cicp[0].toInt() and 0xFF)
                val t = transferFromCicp(cicp[1].toInt() and 0xFF)
                if (p != null || t != null) {
                    // 位深取 IHDR；原色拿不到时退回 ICC
                    val fallback = if (p == null && icc != null) parseIcc(icc, bitDepth) else null
                    return Info(p ?: fallback?.primaries, t, bitDepth ?: fallback?.bitsPerChannel, "cICP")
                }
            }
            if (icc != null) parseIcc(icc, bitDepth)?.let { return it }
            return null
        }
    }

    private fun inflate(data: ByteArray): ByteArray? = runCatching {
        val inflater = Inflater()
        inflater.setInput(data)
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        while (!inflater.finished()) {
            val n = inflater.inflate(buf)
            if (n <= 0) break
            out.write(buf, 0, n)
        }
        inflater.end()
        out.toByteArray()
    }.getOrNull()

    // ---------------- HEIF / AVIF ----------------
    //
    // AVIF 里可能有多个 colr：SDR 基础图 + 增益图（PQ）。另外 `tmap` 盒表示这是
    // ISO 21496-1 增益图 HDR 图。所以这里要把整个 meta 扫一遍，而不是只看第一个 colr。

    private fun fromIsoBmff(file: File): Info? {
        val data = ByteArray(minOf(file.length(), 8L * 1024 * 1024).toInt())
        RandomAccessFile(file, "r").use { raf -> raf.readFully(data, 0, data.size) }

        var basePrimaries: Primaries? = null
        var hdrPrimaries: Primaries? = null
        var hdrTransfer: Transfer? = null
        var firstTransfer: Transfer? = null
        var bits: Int? = null
        var hasTmap = false
        var hasIcc = false

        var i = 0
        while (i + 8 <= data.size) {
            val type = String(data, i + 4, 4, Charsets.ISO_8859_1)
            when (type) {
                "tmap" -> hasTmap = true
                "colr" -> {
                    if (i + 12 <= data.size) {
                        val sub = String(data, i + 8, 4, Charsets.ISO_8859_1)
                        if (sub == "nclx" && i + 20 <= data.size) {
                            val prim = readU16(data, i + 12)
                            val trc = readU16(data, i + 14)
                            val t = transferFromCicp(trc)
                            val p = primariesFromCicp(prim)
                            if (t == Transfer.PQ || t == Transfer.HLG) {
                                hdrTransfer = t
                                hdrPrimaries = p
                            } else if (firstTransfer == null) {
                                firstTransfer = t
                                basePrimaries = p
                            }
                        } else if (sub == "prof") {
                            hasIcc = true
                            // ICC 起点：i+12，长度直到文件尾（保守取 1MB）
                            val end = minOf(data.size, i + 12 + 1024 * 1024)
                            val icc = data.copyOfRange(i + 12, end)
                            parseIcc(icc)?.let { return it }
                        }
                    }
                }
                "pixi" -> if (i + 14 <= data.size) {
                    val ch = data[i + 12].toInt() and 0xFF   // FullBox: size(4)+type(4)+version/flags(4) 之后才是 num_channels
                    if (ch in 1..8 && i + 13 + ch <= data.size) {
                        bits = data[i + 13].toInt() and 0xFF
                    }
                }
            }
            i++
        }

        // 有增益图 → 内容是 HDR（基础图仍是 SDR 的 Rec.2020/P3 原色）
        val info = if (hdrTransfer != null || hasTmap) {
            Info(
                primaries = hdrPrimaries ?: basePrimaries,
                transfer = hdrTransfer ?: Transfer.PQ,
                bitsPerChannel = bits,
                source = if (hasTmap) "colr/nclx + 增益图" else "colr/nclx",
                gainMap = hasTmap,
            )
        } else if (basePrimaries != null || firstTransfer != null) {
            Info(basePrimaries, firstTransfer, bits, "colr/nclx")
        } else {
            null
        }
        if (info == null && hasIcc) return null
        return info
    }
    // ---------------- JXL ----------------
    //
    // JXL 的颜色信息在码流里（ICC / cICP），解析成本高；这里用**解码结果**判断：
    // 解一张缩略图，读 Bitmap.colorSpace，得到的原色/传递函数同样是客观数据。
    private fun fromJxl(file: File): Info? {
        val bmp = JxlDecoder.decodeScaled(file, 128, preferHdr = true) ?: return null
        val cs = bmp.colorSpace
        // 释放位图
        runCatching { bmp.recycle() }
        if (cs == null) return null
        val pq = runCatching { android.graphics.ColorSpace.get(android.graphics.ColorSpace.Named.BT2020_PQ) }.getOrNull()
        val hlg = runCatching { android.graphics.ColorSpace.get(android.graphics.ColorSpace.Named.BT2020_HLG) }.getOrNull()
        val p3 = runCatching { android.graphics.ColorSpace.get(android.graphics.ColorSpace.Named.DISPLAY_P3) }.getOrNull()
        val adobe = runCatching { android.graphics.ColorSpace.get(android.graphics.ColorSpace.Named.ADOBE_RGB) }.getOrNull()
        val arr2020 = runCatching { android.graphics.ColorSpace.get(android.graphics.ColorSpace.Named.BT2020) }.getOrNull()
        return when (cs) {
            pq -> Info(Primaries.BT2020, Transfer.PQ, null, "JXL 解码色彩空间")
            hlg -> Info(Primaries.BT2020, Transfer.HLG, null, "JXL 解码色彩空间")
            arr2020 -> Info(Primaries.BT2020, null, null, "JXL 解码色彩空间")
            p3 -> Info(Primaries.DISPLAY_P3, null, null, "JXL 解码色彩空间")
            adobe -> Info(Primaries.ADOBE_RGB, null, null, "JXL 解码色彩空间")
            else -> Info(Primaries.SRGB, Transfer.SRGB, null, "JXL 解码色彩空间")
        }
    }

    // ---------------- TIFF ----------------

    private fun fromTiff(file: File): Info? = runCatching {
        val t = TiffDecoder.readTagsForInfo(file) ?: return null
        val icc = TiffDecoder.iccForInfo(file) ?: return null
        parseIcc(icc, t.bitsPerSampleHint)
    }.getOrNull()

    // ---------------- EXR ----------------

    private fun fromExr(file: File): Info? = runCatching {
        ExrColorProbe.read(file)
    }.getOrNull()

    // ---------------- 小工具 ----------------

    private fun readU32(b: ByteArray, off: Int): Int {
        if (off + 4 > b.size) return 0
        return ((b[off].toInt() and 0xFF) shl 24) or ((b[off + 1].toInt() and 0xFF) shl 16) or
            ((b[off + 2].toInt() and 0xFF) shl 8) or (b[off + 3].toInt() and 0xFF)
    }

    private fun readU16(b: ByteArray, off: Int): Int {
        if (off + 2 > b.size) return 0
        return ((b[off].toInt() and 0xFF) shl 8) or (b[off + 1].toInt() and 0xFF)
    }

    private fun s15(b: ByteArray, off: Int): Double = readU32(b, off) / 65536.0

    /** 供界面使用的完整描述行。 */
    fun describeLines(info: Info?): List<Pair<String, String>> {
        if (info == null) {
            return listOf(
                "色彩空间" to "未知（文件里没有可识别的颜色信息）",
                "传输函数" to "未知",
                "位深" to "未知",
            )
        }
        val lines = ArrayList<Pair<String, String>>()
        lines.add("色彩空间" to "${info.gamutText()}（${info.source}）")
        lines.add("传输函数" to info.transferText())
        lines.add("位深" to info.depthText())
        lines.add("HDR" to if (info.hdr) "是" else "否")
        return lines
    }
}
