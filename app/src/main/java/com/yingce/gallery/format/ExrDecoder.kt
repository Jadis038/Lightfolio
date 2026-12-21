package com.yingce.gallery.format

import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.os.Build
import android.util.Half
import android.util.Log
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * OpenEXR 解码（tinyexr 单头文件 + zlib，原生库 `libexrdec.so`）。
 *
 * - HDR 屏且检测到真实高光能量（p99.5 > 1.15）：转到 BT.2020 并以 ST.2084 PQ 输出 `RGBA_F16`
 *   （`1.0f = 203 nits`），保住完整高光动态范围，不压曝光、不硬裁切。
 * - SDR 屏 / SDR EXR / 缩略图：转到 sRGB，正常曝光区间保持 1.0 倍不发灰，超 0.75 使用
 *   [HdrToneMapper.toneMapLuminancePreserving] 亮度保持型软肩滚降。
 */
object ExrDecoder {

    private const val TAG = "YingCeHdr"
    private var loaded = false

    data class DecodedExr(val bitmap: Bitmap, val isHdr: Boolean)

    private fun ensureLoaded(): Boolean {
        if (loaded) return true
        return runCatching {
            System.loadLibrary("exrdec")
            loaded = true
            true
        }.getOrDefault(false)
    }

    /** native: 返回 [width:Int, height:Int, rgb:FloatArray(线性), error:String] */
    private external fun nativeDecode(path: String, targetWidth: Int): Array<Any>

    /** 兼容旧调用点：输出 SDR 色调映射位图。 */
    fun decodeScaled(file: File, targetWidth: Int, primaries: ColorInfo.Primaries? = null): Bitmap? =
        decodeScaledExr(file, targetWidth, primaries, preferHdr = false)?.bitmap

    /**
     * 解码并按 [targetWidth] 降采样。
     * [preferHdr] 为 true 且图片含 > 1.15 的线性高光时，直接输出 `BT2020_PQ` `RGBA_F16`。
     */
    fun decodeScaledExr(
        file: File,
        targetWidth: Int,
        primaries: ColorInfo.Primaries? = null,
        preferHdr: Boolean = false,
    ): DecodedExr? {
        if (!ensureLoaded()) return null
        val t0 = System.currentTimeMillis()
        val result = runCatching { nativeDecode(file.absolutePath, targetWidth) }
            .onFailure { e -> Log.w(TAG, "EXR nativeDecode failed ${file.name}: ${e.message}") }
            .getOrNull() ?: return null
        if (result.size < 4) return null

        val w = result[0] as? Int ?: return null
        val h = result[1] as? Int ?: return null
        val rgb = result[2] as? FloatArray ?: return null
        val err = result[3] as? String
        if (w <= 0 || h <= 0 || rgb.size < w * h * 3) {
            Log.w(TAG, "EXR decode invalid ${file.name}: err=$err size=${w}x${h}")
            return null
        }

        val pixelCount = w * h
        val stats = sampleLuminanceStats(rgb, pixelCount)
        val hasHdrHighlights = stats.p995 > 1.15f

        // 1) HDR 直通路径：HDR 屏 + 含真实高光能量 -> BT.2020 PQ RGBA_F16
        if (preferHdr && hasHdrHighlights && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val pqSpace = runCatching { ColorSpace.get(ColorSpace.Named.BT2020_PQ) }.getOrNull()
            if (pqSpace != null) {
                val m = HdrToneMapper.toBt2020Matrix(primaries)
                val tmp = FloatArray(3)
                val buf = ByteBuffer.allocateDirect(pixelCount * 8).order(ByteOrder.nativeOrder())
                val sb = buf.asShortBuffer()
                val oneHalf = Half.toHalf(1.0f)
                for (i in 0 until pixelCount) {
                    val base = i * 3
                    val r0 = rgb[base].takeIf { it.isFinite() && it > 0f } ?: 0f
                    val g0 = rgb[base + 1].takeIf { it.isFinite() && it > 0f } ?: 0f
                    val b0 = rgb[base + 2].takeIf { it.isFinite() && it > 0f } ?: 0f
                    HdrToneMapper.applyMatrix(m, r0, g0, b0, tmp)
                    val pr = HdrToneMapper.linearToPq(tmp[0])
                    val pg = HdrToneMapper.linearToPq(tmp[1])
                    val pb = HdrToneMapper.linearToPq(tmp[2])
                    val o = i * 4
                    sb.put(o, Half.toHalf(pr))
                    sb.put(o + 1, Half.toHalf(pg))
                    sb.put(o + 2, Half.toHalf(pb))
                    sb.put(o + 3, oneHalf)
                }
                buf.rewind()
                val bmp = runCatching {
                    Bitmap.createBitmap(w, h, Bitmap.Config.RGBA_F16, false, pqSpace).apply {
                        copyPixelsFromBuffer(buf)
                    }
                }.getOrNull()
                if (bmp != null) {
                    Log.i(
                        TAG,
                        "EXR[HDR-PQ] file=${file.name} primaries=$primaries p50=${stats.p50} p995=${stats.p995} " +
                            "size=${w}x${h} ms=${System.currentTimeMillis() - t0}",
                    )
                    return DecodedExr(bmp, isHdr = true)
                }
            }
        }

        // 2) SDR / 色调映射路径：正常曝光区间保持 1.0x 不压暗/不发灰，仅极端暗/亮图做温和归一
        val exposure = when {
            stats.p995 in 0.2f..20f -> 1.0f
            stats.p995 < 0.05f -> (0.85f / stats.p995.coerceAtLeast(1e-4f)).coerceIn(1f, 32f)
            stats.p995 > 50f -> (12f / stats.p995).coerceIn(0.02f, 1f)
            else -> 1.0f
        }
        val m = HdrToneMapper.toSrgbMatrix(primaries)
        val tmp = FloatArray(3)
        val mapped = FloatArray(3)
        val pixels = IntArray(pixelCount)
        for (i in 0 until pixelCount) {
            val base = i * 3
            val r0 = (rgb[base].takeIf { it.isFinite() && it > 0f } ?: 0f) * exposure
            val g0 = (rgb[base + 1].takeIf { it.isFinite() && it > 0f } ?: 0f) * exposure
            val b0 = (rgb[base + 2].takeIf { it.isFinite() && it > 0f } ?: 0f) * exposure
            HdrToneMapper.applyMatrix(m, r0, g0, b0, tmp)
            HdrToneMapper.toneMapLuminancePreserving(tmp[0], tmp[1], tmp[2], mapped)
            val ri = (HdrToneMapper.srgbEncode(mapped[0]) * 255f + 0.5f).toInt().coerceIn(0, 255)
            val gi = (HdrToneMapper.srgbEncode(mapped[1]) * 255f + 0.5f).toInt().coerceIn(0, 255)
            val bi = (HdrToneMapper.srgbEncode(mapped[2]) * 255f + 0.5f).toInt().coerceIn(0, 255)
            pixels[i] = (0xFF shl 24) or (ri shl 16) or (gi shl 8) or bi
        }

        val srgb = runCatching { ColorSpace.get(ColorSpace.Named.SRGB) }.getOrNull()
        val bmp = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && srgb != null) {
                Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888, false, srgb).apply {
                    setPixels(pixels, 0, w, 0, 0, w, h)
                }
            } else {
                Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888)
            }
        }.getOrNull() ?: return null

        Log.i(
            TAG,
            "EXR[SDR-TM] file=${file.name} primaries=$primaries p50=${stats.p50} p995=${stats.p995} " +
                "exposure=$exposure hasHdr=$hasHdrHighlights size=${w}x${h} ms=${System.currentTimeMillis() - t0}",
        )
        return DecodedExr(bmp, isHdr = false)
    }

    private data class LumStats(val p50: Float, val p995: Float)

    private fun sampleLuminanceStats(rgb: FloatArray, pixelCount: Int): LumStats {
        val sampleCount = minOf(pixelCount, 60000)
        if (sampleCount <= 0) return LumStats(0.5f, 1f)
        val step = (pixelCount / sampleCount).coerceAtLeast(1)
        val lums = FloatArray(sampleCount)
        var n = 0
        var i = 0
        while (i < pixelCount && n < sampleCount) {
            val b = i * 3
            val r = rgb[b].takeIf { it.isFinite() && it > 0f } ?: 0f
            val g = rgb[b + 1].takeIf { it.isFinite() && it > 0f } ?: 0f
            val bl = rgb[b + 2].takeIf { it.isFinite() && it > 0f } ?: 0f
            lums[n++] = 0.2126f * r + 0.7152f * g + 0.0722f * bl
            i += step
        }
        if (n == 0) return LumStats(0.5f, 1f)
        lums.sort(0, n)
        val p50 = lums[((n - 1) * 0.50f).toInt().coerceIn(0, n - 1)]
        val p995 = lums[((n - 1) * 0.995f).toInt().coerceIn(0, n - 1)]
        return LumStats(
            if (p50.isFinite() && p50 >= 0f) p50 else 0.5f,
            if (p995.isFinite() && p995 > 0f) p995 else 1f,
        )
    }
}
