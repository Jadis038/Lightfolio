package com.yingce.gallery.format

import android.graphics.Bitmap
import java.io.File
import kotlin.math.pow

/**
 * OpenEXR 解码（tinyexr，单头文件 + zlib，原生库 `libexrdec.so`）。
 *
 * EXR 存的是**线性浮点**，常见 16bit half，也可能是 32bit float。
 * 显示前要做三件事，缺一件就会出现"高光裁切/发灰/偏色"：
 *  1. 按文件里的 chromaticities 把原色转换到 sRGB（偏色）
 *  2. 按画面亮度的 99.5% 分位做曝光归一（发灰/过曝）
 *  3. 用 ACES 曲线把高光滚降而不是直接截断（高光裁切）
 */
object ExrDecoder {

    private var loaded = false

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

    // 原色 → sRGB 线性矩阵（行主序）
    private val BT2020_TO_SRGB = floatArrayOf(
        1.6605f, -0.5876f, -0.0728f,
        -0.1246f, 1.1329f, -0.0083f,
        -0.0182f, -0.1006f, 1.1187f,
    )
    private val P3_TO_SRGB = floatArrayOf(
        1.2249f, -0.2247f, 0.0000f,
        -0.0420f, 1.0419f, 0.0000f,
        -0.0197f, -0.0786f, 1.0979f,
    )
    private val ADOBE_RGB_TO_SRGB = floatArrayOf(
        1.3983f, -0.3983f, 0.0000f,
        0.0000f, 1.0000f, 0.0000f,
        0.0000f, -0.0429f, 1.0429f,
    )
    private val PROPHOTO_TO_SRGB = floatArrayOf(
        1.3459f, -0.2556f, -0.0511f,
        -0.0926f, 1.0778f, 0.0149f,
        0.0024f, -0.0295f, 1.0271f,
    )

    private fun matrixFor(primaries: ColorInfo.Primaries?): FloatArray? = when (primaries) {
        ColorInfo.Primaries.BT2020 -> BT2020_TO_SRGB
        ColorInfo.Primaries.DISPLAY_P3 -> P3_TO_SRGB
        ColorInfo.Primaries.ADOBE_RGB, ColorInfo.Primaries.ADOBE_WIDE -> ADOBE_RGB_TO_SRGB
        ColorInfo.Primaries.PROPHOTO -> PROPHOTO_TO_SRGB
        else -> null
    }

    /**
     * 解码并按 [targetWidth] 降采样，输出正常亮度、不裁切高光的 sRGB 位图。
     * [primaries] 来自 [ExrColorProbe]（检测不到就传 null，按 sRGB 处理）。
     */
    fun decodeScaled(file: File, targetWidth: Int, primaries: ColorInfo.Primaries? = null): Bitmap? {
        if (!ensureLoaded()) return null
        val result = runCatching { nativeDecode(file.absolutePath, targetWidth) }.getOrNull() ?: return null
        if (result.size < 4) return null

        val w = result[0] as? Int ?: return null
        val h = result[1] as? Int ?: return null
        val rgb = result[2] as? FloatArray ?: return null
        if (w <= 0 || h <= 0 || rgb.size < w * h * 3) return null

        val m = matrixFor(primaries)

        // 1) 曝光归一：按亮度 99.5% 分位，避免整幅过曝/发灰
        val exposure = estimateExposure(rgb, w * h)

        val pixels = IntArray(w * h)
        for (i in 0 until w * h) {
            var r = rgb[i * 3] * exposure
            var g = rgb[i * 3 + 1] * exposure
            var b = rgb[i * 3 + 2] * exposure
            if (m != null) {
                val nr = r * m[0] + g * m[1] + b * m[2]
                val ng = r * m[3] + g * m[4] + b * m[5]
                val nb = r * m[6] + g * m[7] + b * m[8]
                r = nr; g = ng; b = nb
            }
            val ri = to8(srgbEncode(aces(r.coerceAtLeast(0f))))
            val gi = to8(srgbEncode(aces(g.coerceAtLeast(0f))))
            val bi = to8(srgbEncode(aces(b.coerceAtLeast(0f))))
            pixels[i] = (0xFF shl 24) or (ri shl 16) or (gi shl 8) or bi
        }
        return runCatching { Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888) }.getOrNull()
    }

    /** 采样估计曝光系数：让 99.5% 分位落在 ~0.9（ACES 后的高光区）。 */
    private fun estimateExposure(rgb: FloatArray, pixelCount: Int): Float {
        val sampleCount = minOf(pixelCount, 60000)
        if (sampleCount <= 0) return 1f
        val step = (pixelCount / sampleCount).coerceAtLeast(1)
        val lums = FloatArray(sampleCount)
        var n = 0
        var i = 0
        while (i < pixelCount && n < sampleCount) {
            val r = rgb[i * 3]
            val g = rgb[i * 3 + 1]
            val b = rgb[i * 3 + 2]
            lums[n++] = 0.2126f * r + 0.7152f * g + 0.0722f * b
            i += step
        }
        if (n == 0) return 1f
        lums.sort(0, n)
        var p = lums[((n - 1) * 0.995f).toInt().coerceIn(0, n - 1)]
        if (!p.isFinite() || p <= 0f) p = 1f
        // 目标：0.9 的显示亮度对应 p；ACES 单调，近似反算
        val target = 0.9f
        val desired = target / (1.0f - target * 0.65f)   // 近似 ACES 反函数
        val exposure = (desired / p).coerceIn(0.05f, 64f)
        return exposure
    }

    private fun to8(v: Float): Int = (v * 255f + 0.5f).toInt().coerceIn(0, 255)

    /** ACES 近似曲线（Narkowicz）。 */
    private fun aces(x: Float): Float {
        val v = x.toDouble()
        val out = (v * (2.51 * v + 0.03)) / (v * (2.43 * v + 0.59) + 0.14)
        return out.coerceIn(0.0, 1.0).toFloat()
    }

    /** 线性 → sRGB 传输曲线。 */
    private fun srgbEncode(linear: Float): Float {
        val v = linear.coerceIn(0f, 1f).toDouble()
        val out = if (v <= 0.0031308) 12.92 * v else 1.055 * v.pow(1.0 / 2.4) - 0.055
        return out.coerceIn(0.0, 1.0).toFloat()
    }
}
