package com.yingce.gallery.format

import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.os.Build
import android.util.Half
import android.util.Log
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.Inflater

/**
 * TIFF 像素解码器（只读查看与缩略图用）。
 *
 * 支持：
 *  - 压缩：未压缩(1)、LZW(5)、Deflate(8/32946)、PackBits(32773)
 *  - 预测器：Predictor 1（无）与 Predictor 2（水平差分，8bit / 16bit）
 *  - 布局：Chunky；RGB、灰度、白为零；8bit 与 16bit
 *  - HDR：16bit PQ/HLG TIFF 在 HDR 屏输出 `RGBA_F16` + `BT2020_PQ`；
 *         在 SDR 屏或缩略图走亮度保持型软肩色调映射输出 `ARGB_8888`（不发暗、不硬裁切）
 */
object TiffDecoder {

    private const val TAG = "YingCeHdr"
    private const val MAX_STRIP_BYTES = 256L * 1024 * 1024
    private const val TAG_ICC_PROFILE = 34675

    internal data class Tags(
        val width: Int,
        val height: Int,
        val bitsPerSample: Int,
        val compression: Int,
        val photometric: Int,
        val samplesPerPixel: Int,
        val rowsPerStrip: Int,
        val planarConfig: Int,
        val predictor: Int,
        val stripOffsets: LongArray,
        val stripByteCounts: LongArray,
        val little: Boolean,
        val iccProfile: ByteArray? = null,
    ) {
        val bytesPerSample: Int get() = if (bitsPerSample > 8) 2 else 1
        val rowBytes: Int get() = width * samplesPerPixel * bytesPerSample
    }

    data class InfoTags(val bitsPerSampleHint: Int)
    data class DecodedTiff(val bitmap: Bitmap, val isHdr: Boolean, val isWideGamut: Boolean)

    fun readTagsForInfo(file: File): InfoTags? = runCatching {
        RandomAccessFile(file, "r").use { raf ->
            val t = readTags(raf) ?: return null
            InfoTags(t.bitsPerSample)
        }
    }.getOrNull()

    fun iccForInfo(file: File): ByteArray? = runCatching {
        RandomAccessFile(file, "r").use { raf ->
            readTags(raf)?.iccProfile
        }
    }.getOrNull()

    fun peekIsHdr(file: File): Boolean = runCatching {
        RandomAccessFile(file, "r").use { raf ->
            val t = readTags(raf) ?: return false
            if (t.bitsPerSample <= 8) return false
            colorProfileOf(t)?.pq == true
        }
    }.getOrDefault(false)

    /** 兼容旧调用点：返回 SDR 色调映射位图（适合缩略图）。 */
    fun decodeScaled(file: File, targetWidth: Int, preferHdr: Boolean = false): Bitmap? =
        decodeScaledTiff(file, targetWidth, preferHdr)?.bitmap

    fun decodeScaledTiff(file: File, targetWidth: Int, preferHdr: Boolean = false): DecodedTiff? = runCatching {
        RandomAccessFile(file, "r").use { raf ->
            val t = readTags(raf) ?: return null
            if (t.planarConfig == 2 || t.photometric == 6) {
                Log.w(TAG, "TIFF unsupported layout file=${file.name} planar=${t.planarConfig} photo=${t.photometric}")
                return null
            }
            if (t.compression != 1 && t.compression != 5 && t.compression != 8 && t.compression != 32946 && t.compression != 32773) {
                Log.w(TAG, "TIFF unsupported compression=${t.compression} file=${file.name}")
                return null
            }

            val scale = if (targetWidth > 0 && t.width > targetWidth) t.width.toDouble() / targetWidth else 1.0
            val outW = (t.width / scale).toInt().coerceAtLeast(1)
            val outH = (t.height / scale).toInt().coerceAtLeast(1)

            val profile = colorProfileOf(t)
            val isPq = t.bitsPerSample > 8 && profile?.pq == true
            val isWide = profile != null && profile.primaries != ColorInfo.Primaries.SRGB && profile.primaries != ColorInfo.Primaries.BT709

            // 1) HDR 直通路径：HDR 屏 + 16bit PQ/HLG TIFF -> BT2020_PQ RGBA_F16
            if (isPq && preferHdr && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val bmp = decodeHdrPqF16(raf, t, scale, outW, outH, profile)
                if (bmp != null) {
                    Log.i(TAG, "TIFF[HDR-PQ] file=${file.name} comp=${t.compression} pred=${t.predictor} bits=${t.bitsPerSample} size=${outW}x${outH}")
                    return DecodedTiff(bmp, isHdr = true, isWideGamut = true)
                }
            }

            // 2) 16bit 色调映射 / 广色域转换路径 -> ARGB_8888
            val bmp = if (t.bitsPerSample > 8 && profile != null) {
                decodeToneMapped(raf, t, scale, outW, outH, profile)
            } else {
                decodeSdr(raf, t, scale, outW, outH)
            } ?: return null

            Log.i(TAG, "TIFF[SDR-TM] file=${file.name} comp=${t.compression} pred=${t.predictor} bits=${t.bitsPerSample} wide=$isWide size=${outW}x${outH}")
            DecodedTiff(bmp, isHdr = false, isWideGamut = isWide)
        }
    }.onFailure { e ->
        Log.w(TAG, "TIFF decode failed file=${file.name}: ${e::class.java.simpleName}: ${e.message}")
    }.getOrNull()

    private data class Profile(
        val primaries: ColorInfo.Primaries,
        val pq: Boolean,
        val hlg: Boolean,
    )

    private fun colorProfileOf(t: Tags): Profile? {
        val icc = t.iccProfile ?: return null
        val parsed = ColorInfo.parseIcc(icc, t.bitsPerSample) ?: return null
        val primaries = parsed.primaries ?: return null
        val isPq = parsed.transfer == ColorInfo.Transfer.PQ
        val isHlg = parsed.transfer == ColorInfo.Transfer.HLG
        return Profile(primaries, pq = isPq || isHlg, hlg = isHlg)
    }

    private fun readSample16(row: ByteArray, pos: Int, little: Boolean): Float {
        if (pos + 1 >= row.size) return 0f
        val v = if (little) {
            ((row[pos + 1].toInt() and 0xFF) shl 8) or (row[pos].toInt() and 0xFF)
        } else {
            ((row[pos].toInt() and 0xFF) shl 8) or (row[pos + 1].toInt() and 0xFF)
        }
        return v / 65535f
    }

    private fun decodeHdrPqF16(
        raf: RandomAccessFile,
        t: Tags,
        scale: Double,
        outW: Int,
        outH: Int,
        profile: Profile,
    ): Bitmap? {
        val pqSpace = runCatching { ColorSpace.get(ColorSpace.Named.BT2020_PQ) }.getOrNull() ?: return null
        val to2020 = HdrToneMapper.toBt2020Matrix(profile.primaries)
        val buf = ByteBuffer.allocateDirect(outW * outH * 8).order(ByteOrder.nativeOrder())
        val sb = buf.asShortBuffer()
        val oneHalf = Half.toHalf(1.0f)
        val tmp = FloatArray(3)

        var cachedStrip = -1
        var cachedData: ByteArray? = null

        for (oy in 0 until outH) {
            val sy = (oy * scale).toInt().coerceIn(0, t.height - 1)
            val stripIndex = (sy / t.rowsPerStrip).coerceIn(0, t.stripOffsets.lastIndex)
            val stripRow = sy - stripIndex * t.rowsPerStrip
            val rowBytes = readRowBytes(raf, t, stripIndex, stripRow) { idx ->
                if (cachedStrip != idx) {
                    cachedStrip = idx
                    cachedData = decodeStrip(raf, t, idx)
                }
                cachedData
            }
            for (ox in 0 until outW) {
                var r = 0f; var g = 0f; var b = 0f
                if (rowBytes != null) {
                    val sx = (ox * scale).toInt().coerceIn(0, t.width - 1)
                    val o = sx * t.samplesPerPixel * t.bytesPerSample
                    if (t.photometric == 2 && t.samplesPerPixel >= 3) {
                        r = readSample16(rowBytes, o, t.little)
                        g = readSample16(rowBytes, o + 2, t.little)
                        b = readSample16(rowBytes, o + 4, t.little)
                    } else {
                        val v = readSample16(rowBytes, o, t.little)
                        val w = if (t.photometric == 0) 1f - v else v
                        r = w; g = w; b = w
                    }
                }
                val pr: Float; val pg: Float; val pb: Float
                if (to2020 == null && !profile.hlg) {
                    // 已经是 BT.2020 PQ 码值，直写！
                    pr = r; pg = g; pb = b
                } else {
                    val lr = if (profile.hlg) HdrToneMapper.hlgToLinear(r) else HdrToneMapper.pqToLinear(r)
                    val lg = if (profile.hlg) HdrToneMapper.hlgToLinear(g) else HdrToneMapper.pqToLinear(g)
                    val lb = if (profile.hlg) HdrToneMapper.hlgToLinear(b) else HdrToneMapper.pqToLinear(b)
                    HdrToneMapper.applyMatrix(to2020, lr, lg, lb, tmp)
                    pr = HdrToneMapper.linearToPq(tmp[0])
                    pg = HdrToneMapper.linearToPq(tmp[1])
                    pb = HdrToneMapper.linearToPq(tmp[2])
                }
                val pos = (oy * outW + ox) * 4
                sb.put(pos, Half.toHalf(pr))
                sb.put(pos + 1, Half.toHalf(pg))
                sb.put(pos + 2, Half.toHalf(pb))
                sb.put(pos + 3, oneHalf)
            }
        }
        buf.rewind()
        return runCatching {
            Bitmap.createBitmap(outW, outH, Bitmap.Config.RGBA_F16, false, pqSpace).apply {
                copyPixelsFromBuffer(buf)
            }
        }.getOrNull()
    }

    private fun readRowBytes(
        raf: RandomAccessFile,
        t: Tags,
        stripIndex: Int,
        stripRow: Int,
        stripCache: (Int) -> ByteArray?,
    ): ByteArray? {
        return if (t.compression == 1) {
            readAt(raf, t.stripOffsets[stripIndex] + stripRow.toLong() * t.rowBytes, t.rowBytes)
        } else {
            val data = stripCache(stripIndex) ?: return null
            val start = stripRow * t.rowBytes
            if (start + t.rowBytes <= data.size) data.copyOfRange(start, start + t.rowBytes) else null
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
            val rowBytes = readRowBytes(raf, t, stripIndex, stripRow) { idx ->
                if (cachedStrip != idx) {
                    cachedStrip = idx
                    cachedData = decodeStrip(raf, t, idx)
                }
                cachedData
            } ?: continue

            for (ox in 0 until outW) {
                val sx = (ox * scale).toInt().coerceIn(0, t.width - 1)
                val o = sx * t.samplesPerPixel * t.bytesPerSample
                val (r, g, b) = toRgb(rowBytes, o, t)
                pixels[oy * outW + ox] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
        return Bitmap.createBitmap(pixels, outW, outH, Bitmap.Config.ARGB_8888)
    }

    // ---------- HDR / 16bit 色调映射到 sRGB ----------
    private fun decodeToneMapped(
        raf: RandomAccessFile,
        t: Tags,
        scale: Double,
        outW: Int,
        outH: Int,
        profile: Profile,
    ): Bitmap? {
        val pixels = IntArray(outW * outH)
        val toSrgb = HdrToneMapper.toSrgbMatrix(profile.primaries)
        val tmp = FloatArray(3)
        val mapped = FloatArray(3)
        var cachedStrip = -1
        var cachedData: ByteArray? = null

        for (oy in 0 until outH) {
            val sy = (oy * scale).toInt().coerceIn(0, t.height - 1)
            val stripIndex = (sy / t.rowsPerStrip).coerceIn(0, t.stripOffsets.lastIndex)
            val stripRow = sy - stripIndex * t.rowsPerStrip
            val rowBytes = readRowBytes(raf, t, stripIndex, stripRow) { idx ->
                if (cachedStrip != idx) {
                    cachedStrip = idx
                    cachedData = decodeStrip(raf, t, idx)
                }
                cachedData
            }

            for (ox in 0 until outW) {
                var r = 0f; var g = 0f; var b = 0f
                if (rowBytes != null) {
                    val sx = (ox * scale).toInt().coerceIn(0, t.width - 1)
                    val o = sx * t.samplesPerPixel * t.bytesPerSample
                    if (t.photometric == 2 && t.samplesPerPixel >= 3) {
                        r = readSample16(rowBytes, o, t.little)
                        g = readSample16(rowBytes, o + 2, t.little)
                        b = readSample16(rowBytes, o + 4, t.little)
                    } else {
                        val v = readSample16(rowBytes, o, t.little)
                        val w = if (t.photometric == 0) 1f - v else v
                        r = w; g = w; b = w
                    }
                    when {
                        profile.hlg -> {
                            r = HdrToneMapper.hlgToLinear(r)
                            g = HdrToneMapper.hlgToLinear(g)
                            b = HdrToneMapper.hlgToLinear(b)
                        }
                        profile.pq -> {
                            r = HdrToneMapper.pqToLinear(r)
                            g = HdrToneMapper.pqToLinear(g)
                            b = HdrToneMapper.pqToLinear(b)
                        }
                        else -> {
                            r = HdrToneMapper.srgbDecode(r)
                            g = HdrToneMapper.srgbDecode(g)
                            b = HdrToneMapper.srgbDecode(b)
                        }
                    }
                }
                HdrToneMapper.applyMatrix(toSrgb, r, g, b, tmp)
                HdrToneMapper.toneMapLuminancePreserving(tmp[0], tmp[1], tmp[2], mapped)
                val ri = (HdrToneMapper.srgbEncode(mapped[0]) * 255f + 0.5f).toInt().coerceIn(0, 255)
                val gi = (HdrToneMapper.srgbEncode(mapped[1]) * 255f + 0.5f).toInt().coerceIn(0, 255)
                val bi = (HdrToneMapper.srgbEncode(mapped[2]) * 255f + 0.5f).toInt().coerceIn(0, 255)
                pixels[oy * outW + ox] = (0xFF shl 24) or (ri shl 16) or (gi shl 8) or bi
            }
        }
        val srgb = runCatching { ColorSpace.get(ColorSpace.Named.SRGB) }.getOrNull()
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && srgb != null) {
            Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888, false, srgb).apply {
                setPixels(pixels, 0, outW, 0, 0, outW, outH)
            }
        } else {
            Bitmap.createBitmap(pixels, outW, outH, Bitmap.Config.ARGB_8888)
        }
    }

    private fun decodeStrip(raf: RandomAccessFile, t: Tags, stripIndex: Int): ByteArray? {
        val off = t.stripOffsets.getOrNull(stripIndex) ?: return null
        val len = t.stripByteCounts.getOrNull(stripIndex) ?: 0L
        if (len <= 0 || len > MAX_STRIP_BYTES) return null
        val raw = readAt(raf, off, len.toInt()) ?: return null
        val rows = minOf(t.rowsPerStrip, t.height - stripIndex * t.rowsPerStrip)
        val outLen = rows * t.rowBytes
        val decoded = when (t.compression) {
            32773 -> packBits(raw, outLen)
            8, 32946 -> inflate(raw, outLen)
            5 -> lzwDecode(raw, outLen)
            else -> null
        } ?: return null
        if (t.predictor == 2) {
            undoHorizontalPredictor(decoded, rows, t.width, t.samplesPerPixel, t.bytesPerSample, t.little)
        }
        return decoded
    }

    /**
     * TIFF 6.0 MSB-first LZW 解码器（early-change = 1，无每码堆分配）。
     * CLEAR = 256, EOI = 257, FIRST = 258, 最大表项 4096。
     */
    internal fun lzwDecode(src: ByteArray, outLen: Int): ByteArray? {
        if (src.isEmpty() || outLen <= 0) return null
        val CLEAR = 256
        val EOI = 257
        val FIRST = 258
        val MAX_CODES = 4096

        val prefix = IntArray(MAX_CODES)
        val suffix = ByteArray(MAX_CODES)
        val firstByte = ByteArray(MAX_CODES)
        val stack = ByteArray(MAX_CODES)
        for (i in 0 until 256) {
            prefix[i] = -1
            suffix[i] = i.toByte()
            firstByte[i] = i.toByte()
        }

        val out = ByteArray(outLen)
        var outPos = 0

        var bitBuf = 0
        var bitsInBuf = 0
        var srcPos = 0
        var codeSize = 9
        var tableLen = FIRST
        var prevCode = -1

        fun nextCode(): Int {
            while (bitsInBuf < codeSize) {
                if (srcPos >= src.size) return EOI
                bitBuf = (bitBuf shl 8) or (src[srcPos++].toInt() and 0xFF)
                bitsInBuf += 8
            }
            bitsInBuf -= codeSize
            return (bitBuf ushr bitsInBuf) and ((1 shl codeSize) - 1)
        }

        fun emitCode(code: Int): Boolean {
            var c = code
            var sp = 0
            while (c >= 0 && sp < MAX_CODES) {
                stack[sp++] = suffix[c]
                c = prefix[c]
            }
            while (sp > 0 && outPos < outLen) {
                out[outPos++] = stack[--sp]
            }
            return outPos < outLen
        }

        while (outPos < outLen) {
            val code = nextCode()
            if (code == EOI) break
            if (code == CLEAR) {
                codeSize = 9
                tableLen = FIRST
                prevCode = -1
                continue
            }
            if (prevCode == -1) {
                if (code >= tableLen) break
                emitCode(code)
                prevCode = code
                continue
            }

            if (code < tableLen) {
                emitCode(code)
                if (tableLen < MAX_CODES) {
                    prefix[tableLen] = prevCode
                    suffix[tableLen] = firstByte[code]
                    firstByte[tableLen] = firstByte[prevCode]
                    tableLen++
                }
            } else if (code == tableLen && tableLen < MAX_CODES) {
                val fb = firstByte[prevCode]
                prefix[tableLen] = prevCode
                suffix[tableLen] = fb
                firstByte[tableLen] = fb
                tableLen++
                emitCode(code)
            } else {
                break
            }
            prevCode = code

            // TIFF 6.0 early-change = 1
            when (tableLen) {
                511 -> codeSize = 10
                1023 -> codeSize = 11
                2047 -> codeSize = 12
            }
        }
        return if (outPos > 0) out else null
    }

    /** TIFF Predictor = 2：还原水平差分编码（支持 8bit 与 16bit）。 */
    internal fun undoHorizontalPredictor(
        data: ByteArray,
        rows: Int,
        width: Int,
        samplesPerPixel: Int,
        bytesPerSample: Int,
        little: Boolean,
    ) {
        val rowBytes = width * samplesPerPixel * bytesPerSample
        for (r in 0 until rows) {
            val rowStart = r * rowBytes
            if (rowStart + rowBytes > data.size) break
            if (bytesPerSample == 1) {
                for (i in samplesPerPixel until rowBytes) {
                    val sum = (data[rowStart + i].toInt() and 0xFF) + (data[rowStart + i - samplesPerPixel].toInt() and 0xFF)
                    data[rowStart + i] = (sum and 0xFF).toByte()
                }
            } else if (bytesPerSample == 2) {
                val stride = samplesPerPixel * 2
                for (i in stride until rowBytes step 2) {
                    val pCur = rowStart + i
                    val pPrev = pCur - stride
                    val cur = if (little) {
                        (data[pCur].toInt() and 0xFF) or ((data[pCur + 1].toInt() and 0xFF) shl 8)
                    } else {
                        ((data[pCur].toInt() and 0xFF) shl 8) or (data[pCur + 1].toInt() and 0xFF)
                    }
                    val prev = if (little) {
                        (data[pPrev].toInt() and 0xFF) or ((data[pPrev + 1].toInt() and 0xFF) shl 8)
                    } else {
                        ((data[pPrev].toInt() and 0xFF) shl 8) or (data[pPrev + 1].toInt() and 0xFF)
                    }
                    val sum = (cur + prev) and 0xFFFF
                    if (little) {
                        data[pCur] = (sum and 0xFF).toByte()
                        data[pCur + 1] = ((sum ushr 8) and 0xFF).toByte()
                    } else {
                        data[pCur] = ((sum ushr 8) and 0xFF).toByte()
                        data[pCur + 1] = (sum and 0xFF).toByte()
                    }
                }
            }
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

    private fun readIcc(
        raf: RandomAccessFile,
        data: ByteArray,
        values: HashMap<Int, LongArray>,
        order: ByteOrder,
    ): ByteArray? {
        if (!values.containsKey(TAG_ICC_PROFILE)) return null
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
        val predictor = values[317]?.firstOrNull()?.toInt() ?: 1
        val offsets = values[273] ?: return null
        val counts = values[279] ?: LongArray(0)
        val icc = readIcc(raf, data, values, order)
        return Tags(width, height, bits, compression, photometric, spp, rowsPerStrip, planar, predictor, offsets, counts, little, icc)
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
