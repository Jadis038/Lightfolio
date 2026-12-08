package com.yingce.gallery.format

import android.graphics.Bitmap
import java.io.File

/**
 * OpenEXR 解码（tinyexr，单头文件 + miniz，原生库 `libexrdec.so`）。
 *
 * EXR 存的是**线性浮点**（常见 16bit half，也可能是 32bit float），
 * 所以这里读出来后做：ACES 色调映射 → sRGB 编码，得到正常亮度的 8bit 位图。
 *
 * 支持 tinyexr 覆盖的压缩方式（ZIP/ZIPS/PIZ/RLE/PXR24/B44 等）。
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

    /** native: 返回 [width:Int, height:Int, rgb:FloatArray(linear), error:String] */
    private external fun nativeDecode(path: String, targetWidth: Int): Array<Any>

    /**
     * 解码并按 [targetWidth] 做最近邻抽样（EXR 常常是 4K~8K，直接整幅转位图会吃内存）。
     */
    fun decodeScaled(file: File, targetWidth: Int): Bitmap? {
        if (!ensureLoaded()) return null
        val result = runCatching { nativeDecode(file.absolutePath, targetWidth) }.getOrNull() ?: return null
        if (result.size < 4) return null

        val w = result[0] as? Int ?: return null
        val h = result[1] as? Int ?: return null
        val rgb = result[2] as? FloatArray ?: return null
        val error = result[3] as? String ?: ""
        if (w <= 0 || h <= 0 || rgb.size < w * h * 3) {
            if (error.isNotBlank()) android.util.Log.w("YingCeExr", "decode failed: $error")
            return null
        }

        // native 侧已按 targetWidth 降采样，这里直接映射成 8bit
        val outW = w
        val outH = h
        val pixels = IntArray(outW * outH)

        for (oy in 0 until outH) {
            for (ox in 0 until outW) {
                val i = (oy * outW + ox) * 3
                val r = aces(rgb[i].coerceAtLeast(0f))
                val g = aces(rgb[i + 1].coerceAtLeast(0f))
                val b = aces(rgb[i + 2].coerceAtLeast(0f))
                val ri = (srgbEncode(r) * 255f + 0.5f).toInt().coerceIn(0, 255)
                val gi = (srgbEncode(g) * 255f + 0.5f).toInt().coerceIn(0, 255)
                val bi = (srgbEncode(b) * 255f + 0.5f).toInt().coerceIn(0, 255)
                pixels[oy * outW + ox] = (0xFF shl 24) or (ri shl 16) or (gi shl 8) or bi
            }
        }
        return runCatching { Bitmap.createBitmap(pixels, outW, outH, Bitmap.Config.ARGB_8888) }.getOrNull()
    }

    /** ACES 近似曲线。 */
    private fun aces(x: Float): Float {
        val v = x.toDouble()
        val out = (v * (2.51 * v + 0.03)) / (v * (2.43 * v + 0.59) + 0.14)
        return out.coerceIn(0.0, 1.0).toFloat()
    }

    private fun srgbEncode(linear: Float): Float {
        val v = linear.coerceIn(0f, 1f).toDouble()
        val out = if (v <= 0.0031308) 12.92 * v else 1.055 * Math.pow(v, 1.0 / 2.4) - 0.055
        return out.coerceIn(0.0, 1.0).toFloat()
    }
}
