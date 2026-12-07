package com.yingce.gallery.format

import android.graphics.Bitmap
import android.graphics.ColorSpace
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.Inflater

/**
 * 最小 TIFF 像素解码器（只读查看用）。
 *
 * 支持：未压缩 / PackBits / Deflate；RGB、灰度、白为零；8bit 与 16bit；Chunky。
 * 不支持：LZW(5)、Planar(2)、YCbCr 光度 —— 这些情况返回 null，界面会明确提示"解码器不支持"。
 *
 * **HDR**：若文件带 ICC 剖面且位深为 16，会输出 **RGBA_F16** 位图并打上该 ICC 的色彩空间
 * （例如 "Rec. 2020 PQ"），这样在 HDR 窗口里才是正确的 HDR 观感，而不是被压成 8bit sRGB。
 *
 * 内存策略：未压缩时只按需读需要的行（相机 TIFF 常常是 200MB+ 的单条 strip，
 * 不能整条读进内存）；压缩格式要求单条 strip 不超过 64MB 才处理。
 */
object TiffDecoder {

    private const val MAX_STRIP_BYTES = 64L * 1024 * 1024
    private const val TAG_ICC_PROFILE = 34675

    private data class Tags(
        val width: Int,
        val height: Int,
        val bitsPerSample: Int,
        val compression: Int,
        val photometric: Int,
        val samplesPerPixel: Int,
        val rowsPerStrip: Int,
        val planarConfig: Int,
        val stripOffsets: LongArray,
        val stripByteCounts: LongArray,
        val little: Boolean,
        /** ICC 色彩剖面（tag 34675）；HDR/广色域 TIFF 靠它确定色彩空间 */
        val iccProfile: ByteArray? = null,
    ) {
        val bytesPerSample: Int get() = if (bitsPerSample > 8) 2 else 1
        val rowBytes: Int get() = width * samplesPerPixel * bytesPerSample
    }

    fun decodeScaled(file: File, targetWidth: Int): Bitmap? = runCatching {
        RandomAccessFile(file, "r").use { raf ->
            val t = readTags(raf) ?: return null
            if (t.compression == 5 || t.planarConfig == 2 || t.photometric == 6) return null

            val scale = if (targetWidth > 0 && t.width > targetWidth) t.width.toDouble() / targetWidth else 1.0
            val outW = (t.width / scale).toInt().coerceAtLeast(1)
            val outH = (t.height / scale).toInt().coerceAtLeast(1)

            // HDR 路径：16bit + 可识别 ICC → RGBA_F16 + 该色彩空间（PQ 会转成线性光）
            val profile = colorProfileOf(t)
            val hdr = t.bitsPerSample > 8 && profile != null

            if (hdr) {
                decodeHdr(raf, t, scale, outW, outH, profile!!)
            } else {
                decodeSdr(raf, t, scale, outW, outH)
            }
        }
    }.getOrNull()

    /**
     * 由 ICC 描述串映射到**系统命名色彩空间**（不要自建 Rgb 空间：
     * 自定义空间在 Bitmap 上会变成 "Unknown"，HDR 管线不认）。
     */
    private data class Profile(val space: ColorSpace, val pq: Boolean)

    private fun colorProfileOf(t: Tags): Profile? {
        val icc = t.iccProfile ?: return null
        val text = String(icc, Charsets.ISO_8859_1)
        val lower = text.lowercase()

        fun named(name: ColorSpace.Named): ColorSpace? =
            runCatching { ColorSpace.get(name) }.getOrNull()

        val isPq = lower.contains("pq") || lower.contains("2084")
        val isHlg = lower.contains("hlg") || lower.contains("2100 hlg")
        val is2020 = lower.contains("2020")

        return when {
            is2020 && isPq -> named(ColorSpace.Named.BT2020_PQ)?.let { Profile(it, true) }
            is2020 && isHlg -> named(ColorSpace.Named.BT2020_HLG)?.let { Profile(it, true) }
            is2020 -> named(ColorSpace.Named.BT2020)?.let { Profile(it, false) }
            lower.contains("display p3") || lower.contains("p3") ->
                named(ColorSpace.Named.DISPLAY_P3)?.let { Profile(it, false) }
            lower.contains("adobe rgb") ->
                named(ColorSpace.Named.ADOBE_RGB)?.let { Profile(it, false) }
            else -> null
        }
    }
    // ---------- SDR（8bit ARGB_8888）----------
    private fun decodeSdr(raf: RandomAccessFile, t: Tags, scale: Double, outW: Int, outH: Int): Bitmap? {
        val pixels = IntArray(outW * outH)
        var cachedStrip = -1
        var cachedData: ByteArray? = null

        for (oy in 0 until outH) {
            val sy = (oy * scale).toInt().coerceIn(0, t.height - 1)
            val stripIndex = (sy / t.rowsPerStrip).coerceIn(0, t.stripOffsets.lastIndex)
            val stripRow = sy - stripIndex * t.rowsPerStrip

            val rowBytes: ByteArray? = if (t.compression == 1) {
                readAt(raf, t.stripOffsets[stripIndex] + stripRow.toLong() * t.rowBytes, t.rowBytes)
            } else {
                if (cachedStrip != stripIndex) {
                    cachedStrip = stripIndex
                    cachedData = decodeStrip(raf, t, stripIndex)
                }
                val data = cachedData
                if (data != null) {
                    val start = stripRow * t.rowBytes
                    if (start + t.rowBytes <= data.size) data.copyOfRange(start, start + t.rowBytes) else null
                } else null
            }
            if (rowBytes == null) continue

            for (ox in 0 until outW) {
                val sx = (ox * scale).toInt().coerceIn(0, t.width - 1)
                val o = sx * t.samplesPerPixel * t.bytesPerSample
                val (r, g, b) = toRgb(rowBytes, o, t)
                pixels[oy * outW + ox] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
        return Bitmap.createBitmap(pixels, outW, outH, Bitmap.Config.ARGB_8888)
    }

    // ---------- HDR（RGBA_F16 + ICC 色彩空间）----------
    private fun decodeHdr(
        raf: RandomAccessFile,
        t: Tags,
        scale: Double,
        outW: Int,
        outH: Int,
        profile: Profile,
    ): Bitmap? {
        val colorSpace = profile.space
        // 每个像素 4 个 half（R,G,B,A）
        val buf = ByteBuffer.allocate(outW * outH * 8).order(ByteOrder.LITTLE_ENDIAN)
        var cachedStrip = -1
        var cachedData: ByteArray? = null

        for (oy in 0 until outH) {
            val sy = (oy * scale).toInt().coerceIn(0, t.height - 1)
            val stripIndex = (sy / t.rowsPerStrip).coerceIn(0, t.stripOffsets.lastIndex)
            val stripRow = sy - stripIndex * t.rowsPerStrip

            val rowBytes: ByteArray? = if (t.compression == 1) {
                readAt(raf, t.stripOffsets[stripIndex] + stripRow.toLong() * t.rowBytes, t.rowBytes)
            } else {
                if (cachedStrip != stripIndex) {
                    cachedStrip = stripIndex
                    cachedData = decodeStrip(raf, t, stripIndex)
                }
                val data = cachedData
                if (data != null) {
                    val start = stripRow * t.rowBytes
                    if (start + t.rowBytes <= data.size) data.copyOfRange(start, start + t.rowBytes) else null
                } else null
            }

            for (ox in 0 until outW) {
                var r = 0f; var g = 0f; var b = 0f
                if (rowBytes != null) {
                    val sx = (ox * scale).toInt().coerceIn(0, t.width - 1)
                    val o = sx * t.samplesPerPixel * t.bytesPerSample
                    fun sample(pos: Int): Int {
                        if (pos + 1 >= rowBytes.size) return 0
                        return if (t.little) {
                            ((rowBytes[pos + 1].toInt() and 0xFF) shl 8) or (rowBytes[pos].toInt() and 0xFF)
                        } else {
                            ((rowBytes[pos].toInt() and 0xFF) shl 8) or (rowBytes[pos + 1].toInt() and 0xFF)
                        }
                    }
                    val step = 2
                    if (t.photometric == 2 && t.samplesPerPixel >= 3) {
                        r = sample(o) / 65535f
                        g = sample(o + step) / 65535f
                        b = sample(o + 2 * step) / 65535f
                    } else {
                        val v = sample(o) / 65535f
                        val w = if (t.photometric == 0) 1f - v else v
                        r = w; g = w; b = w
                    }
                    // 标注为 BT2020_PQ 时保持 PQ 码值原样，由系统 HDR 管线完成映射
                }
                buf.putShort(floatToHalf(r))
                buf.putShort(floatToHalf(g))
                buf.putShort(floatToHalf(b))
                buf.putShort(floatToHalf(1f))
            }
        }
        buf.rewind()

        val bmp = Bitmap.createBitmap(outW, outH, Bitmap.Config.RGBA_F16, false, colorSpace)
        bmp.copyPixelsFromBuffer(buf)
        return bmp
    }

    /** IEEE-754 浮点 → 16bit 半精度。 */
    private fun floatToHalf(value: Float): Short {
        val f = value.coerceIn(0f, 1f)
        val bits = java.lang.Float.floatToIntBits(f)
        val sign = (bits ushr 16) and 0x8000
        var exp = ((bits ushr 23) and 0xFF) - 127 + 15
        var mant = bits and 0x7FFFFF
        if (exp <= 0) {
            // 次正规数/下溢：直接给 0（颜色值不需要这么精确）
            return sign.toShort()
        }
        if (exp >= 31) {
            // 溢出：返回 1.0
            return (sign or 0x3C00).toShort()
        }
        // 保留 10 位尾数
        mant = mant shr 13
        return (sign or (exp shl 10) or mant).toShort()
    }

    private fun decodeStrip(raf: RandomAccessFile, t: Tags, stripIndex: Int): ByteArray? {
        val off = t.stripOffsets.getOrNull(stripIndex) ?: return null
        val len = t.stripByteCounts.getOrNull(stripIndex) ?: 0L
        if (len <= 0 || len > MAX_STRIP_BYTES) return null
        val raw = readAt(raf, off, len.toInt()) ?: return null
        val rows = minOf(t.rowsPerStrip, t.height - stripIndex * t.rowsPerStrip)
        val outLen = rows * t.rowBytes
        return when (t.compression) {
            32773 -> packBits(raw, outLen)
            8 -> inflate(raw, outLen)
            else -> null
        }
    }

    private fun readAt(raf: RandomAccessFile, offset: Long, len: Int): ByteArray? {
        if (len <= 0 || offset < 0 || offset + len > raf.length()) return null
        val buf = ByteArray(len)
        raf.seek(offset)
        return if (raf.read(buf) == len) buf else null
    }

    private fun packBits(src: ByteArray, outLen: Int): ByteArray? {
        val out = ByteArray(outLen)
        var i = 0
        var o = 0
        while (i < src.size && o < outLen) {
            val n = src[i++].toInt()
            if (n >= 0) {
                val count = n + 1
                for (k in 0 until count) {
                    if (i >= src.size || o >= outLen) break
                    out[o++] = src[i++]
                }
            } else if (n != -128) {
                val count = 1 - n
                if (i >= src.size) break
                val b = src[i++]
                for (k in 0 until count) {
                    if (o >= outLen) break
                    out[o++] = b
                }
            }
        }
        return if (o > 0) out else null
    }

    private fun inflate(src: ByteArray, outLen: Int): ByteArray? = runCatching {
        val inflater = Inflater()
        inflater.setInput(src)
        val out = ByteArray(outLen)
        var written = 0
        while (written < outLen && !inflater.finished()) {
            val n = inflater.inflate(out, written, outLen - written)
            if (n <= 0) break
            written += n
        }
        inflater.end()
        if (written > 0) out else null
    }.getOrNull()

    private fun toRgb(row: ByteArray, o: Int, t: Tags): Triple<Int, Int, Int> {
        fun sample(pos: Int): Int = if (t.bytesPerSample == 2) {
            if (pos + 1 >= row.size) 0
            else {
                val v = if (t.little) {
                    ((row[pos + 1].toInt() and 0xFF) shl 8) or (row[pos].toInt() and 0xFF)
                } else {
                    ((row[pos].toInt() and 0xFF) shl 8) or (row[pos + 1].toInt() and 0xFF)
                }
                v shr 8
            }
        } else {
            if (pos >= row.size) 0 else row[pos].toInt() and 0xFF
        }
        val step = t.bytesPerSample
        return if (t.photometric == 2 && t.samplesPerPixel >= 3) {
            Triple(sample(o), sample(o + step), sample(o + 2 * step))
        } else {
            val g = sample(o)
            val v = if (t.photometric == 0) 255 - g else g
            Triple(v, v, v)
        }
    }

    /** 读取 tag 34675（ICC 剖面原始字节）。 */
    private fun readIcc(
        raf: RandomAccessFile,
        data: ByteArray,
        values: HashMap<Int, LongArray>,
        order: ByteOrder,
    ): ByteArray? {
        if (!values.containsKey(TAG_ICC_PROFILE)) return null
        // tag 目录里重新定位，拿到 type/count/offset
        val n = data.size / 12
        for (i in 0 until n) {
            val o = i * 12
            val tag = readU16(data, o, order)
            if (tag != TAG_ICC_PROFILE) continue
            val count = readU32(data, o + 4, order)
            if (count <= 0 || count > 4 * 1024 * 1024) return null
            val off = readU32(data, o + 8, order)
            return readAt(raf, off, count.toInt())
        }
        return null
    }

    private fun readTags(raf: RandomAccessFile): Tags? {
        val head = readAt(raf, 0, 8) ?: return null
        val little = head[0] == 0x49.toByte()
        val order = if (little) ByteOrder.LITTLE_ENDIAN else ByteOrder.BIG_ENDIAN
        if (readU16(head, 2, order) != 42) return null
        val ifdOffset = readU32(head, 4, order)
        val cnt = readAt(raf, ifdOffset, 2) ?: return null
        val n = readU16(cnt, 0, order)
        if (n <= 0 || n > 2000) return null
        val data = readAt(raf, ifdOffset + 2, n * 12) ?: return null

        val values = HashMap<Int, LongArray>()
        for (i in 0 until n) {
            val o = i * 12
            val tag = readU16(data, o, order)
            val type = readU16(data, o + 2, order)
            val count = readU32(data, o + 4, order)
            val sizePer = when (type) { 1, 2, 6, 7 -> 1; 3, 8 -> 2; 4, 9 -> 4; 5, 10 -> 8; else -> 1 }
            val total = count * sizePer
            if (total > 4 * 1024 * 1024) continue
            val buf = if (total <= 4) {
                data.copyOfRange(o + 8, o + 12)
            } else {
                val off = readU32(data, o + 8, order)
                readAt(raf, off, total.toInt()) ?: continue
            }
            values[tag] = parseLongs(buf, type, count.toInt(), order)
        }

        val width = values[256]?.firstOrNull()?.toInt() ?: return null
        val height = values[257]?.firstOrNull()?.toInt() ?: return null
        if (width <= 0 || height <= 0) return null
        val bits = values[258]?.firstOrNull()?.toInt() ?: 8
        val compression = values[259]?.firstOrNull()?.toInt() ?: 1
        val photometric = values[262]?.firstOrNull()?.toInt() ?: 2
        val spp = values[277]?.firstOrNull()?.toInt() ?: 3
        val rowsPerStrip = (values[278]?.firstOrNull()?.toInt() ?: height).coerceAtLeast(1)
        val planar = values[284]?.firstOrNull()?.toInt() ?: 1
        val offsets = values[273] ?: return null
        val counts = values[279] ?: LongArray(0)
        val icc = readIcc(raf, data, values, order)
        return Tags(width, height, bits, compression, photometric, spp, rowsPerStrip, planar, offsets, counts, little, icc)
    }

    private fun parseLongs(b: ByteArray, type: Int, count: Int, order: ByteOrder): LongArray {
        val out = LongArray(count)
        for (i in 0 until count) {
            out[i] = when (type) {
                1, 6, 7 -> (b.getOrNull(i)?.toLong() ?: 0L) and 0xFF
                3 -> readU16(b, i * 2, order).toLong()
                4, 9 -> readU32(b, i * 4, order)
                5, 10 -> {
                    val num = readU32(b, i * 8, order)
                    val den = readU32(b, i * 8 + 4, order)
                    if (den == 0L) 0L else num / den
                }
                else -> 0L
            }
        }
        return out
    }

    private fun readU16(b: ByteArray, o: Int, order: ByteOrder): Int {
        if (o + 1 >= b.size) return 0
        return if (order == ByteOrder.LITTLE_ENDIAN) {
            (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8)
        } else {
            ((b[o].toInt() and 0xFF) shl 8) or (b[o + 1].toInt() and 0xFF)
        }
    }

    private fun readU32(b: ByteArray, o: Int, order: ByteOrder): Long {
        if (o + 3 >= b.size) return 0
        return ByteBuffer.wrap(b, o, 4).order(order).int.toLong() and 0xFFFFFFFFL
    }
}
