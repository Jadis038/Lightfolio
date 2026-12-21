package com.yingce.gallery.format

import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.os.Build
import android.util.Half
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.pow

/**
 * 统一 HDR ↔ SDR 色调映射与色彩空间转换工具。
 *
 * 目标：
 * 1. SDR 屏幕显示 HDR 图（或 HDR PNG/TIFF/JXL/EXR 缩略图）时，中灰与正常亮度区域保持还原（不发灰、不发暗），
 *    仅对超过 knee 的高光做平滑滚降（不硬裁切）。
 * 2. HDR 屏幕显示线性 EXR / PQ TIFF 时，准确转换原色到 BT.2020 并以 ST.2084 PQ 输出（1.0 = 203 nits），
 *    保住完整高光动态范围。
 */
object HdrToneMapper {

    /** 漫反射参考白亮度（ITU-R BT.2408 / Android 惯例）。 */
    const val REF_WHITE_NITS = 203.0
    const val PQ_MAX_NITS = 10000.0

    private const val PQ_M1 = 2610.0 / 16384.0
    private const val PQ_M2 = 2523.0 / 4096.0 * 128.0
    private const val PQ_C1 = 3424.0 / 4096.0
    private const val PQ_C2 = 2413.0 / 4096.0 * 32.0
    private const val PQ_C3 = 2392.0 / 4096.0 * 32.0

    // 源色域 → XYZ（D65）
    private val BT2020_TO_XYZ = floatArrayOf(
        0.636958f, 0.144617f, 0.168881f,
        0.262700f, 0.677998f, 0.059302f,
        0.000000f, 0.028073f, 1.060985f,
    )
    private val SRGB_TO_XYZ = floatArrayOf(
        0.4124564f, 0.3575761f, 0.1804375f,
        0.2126729f, 0.7151522f, 0.0721750f,
        0.0193339f, 0.1191920f, 0.9503041f,
    )
    private val P3_TO_XYZ = floatArrayOf(
        0.4865709f, 0.2656677f, 0.1982173f,
        0.2289746f, 0.6917385f, 0.0792869f,
        0.0000000f, 0.0451134f, 1.0439444f,
    )
    private val ADOBE_TO_XYZ = floatArrayOf(
        0.5767309f, 0.1855540f, 0.1881852f,
        0.2973769f, 0.6273491f, 0.0752741f,
        0.0270343f, 0.0706872f, 0.9911085f,
    )
    private val PROPHOTO_TO_XYZ = floatArrayOf(
        0.7976749f, 0.1351917f, 0.0313534f,
        0.2880402f, 0.7118741f, 0.0000857f,
        0.0000000f, 0.0000000f, 0.8252100f,
    )

    // XYZ（D65）→ 目标色域
    private val XYZ_TO_SRGB = floatArrayOf(
        3.2404542f, -1.5371385f, -0.4985314f,
        -0.9692660f, 1.8760108f, 0.0415560f,
        0.0556434f, -0.2040259f, 1.0572252f,
    )
    private val XYZ_TO_BT2020 = floatArrayOf(
        1.7166512f, -0.3556708f, -0.2533663f,
        -0.6666844f, 1.6164812f, 0.0157685f,
        0.0176399f, -0.0427706f, 0.9421031f,
    )

    private val IDENTITY = floatArrayOf(
        1f, 0f, 0f,
        0f, 1f, 0f,
        0f, 0f, 1f,
    )

    fun matMul(a: FloatArray, b: FloatArray): FloatArray {
        val out = FloatArray(9)
        for (r in 0 until 3) {
            for (c in 0 until 3) {
                var s = 0f
                for (k in 0 until 3) s += a[r * 3 + k] * b[k * 3 + c]
                out[r * 3 + c] = s
            }
        }
        return out
    }

    /** 源色域线性 → sRGB 线性 3×3 矩阵（sRGB / BT.709 / null 返回 null 表示无需转换）。 */
    fun toSrgbMatrix(primaries: ColorInfo.Primaries?): FloatArray? = when (primaries) {
        ColorInfo.Primaries.BT2020 -> matMul(XYZ_TO_SRGB, BT2020_TO_XYZ)
        ColorInfo.Primaries.DISPLAY_P3 -> matMul(XYZ_TO_SRGB, P3_TO_XYZ)
        ColorInfo.Primaries.ADOBE_RGB, ColorInfo.Primaries.ADOBE_WIDE -> matMul(XYZ_TO_SRGB, ADOBE_TO_XYZ)
        ColorInfo.Primaries.PROPHOTO -> matMul(XYZ_TO_SRGB, PROPHOTO_TO_XYZ)
        else -> null
    }

    /** 源色域线性 → BT.2020 线性 3×3 矩阵（BT.2020 返回 null 表示无需转换）。 */
    fun toBt2020Matrix(primaries: ColorInfo.Primaries?): FloatArray? = when (primaries) {
        ColorInfo.Primaries.BT2020 -> null
        ColorInfo.Primaries.DISPLAY_P3 -> matMul(XYZ_TO_BT2020, P3_TO_XYZ)
        ColorInfo.Primaries.ADOBE_RGB, ColorInfo.Primaries.ADOBE_WIDE -> matMul(XYZ_TO_BT2020, ADOBE_TO_XYZ)
        ColorInfo.Primaries.PROPHOTO -> matMul(XYZ_TO_BT2020, PROPHOTO_TO_XYZ)
        ColorInfo.Primaries.SRGB, ColorInfo.Primaries.BT709, null -> matMul(XYZ_TO_BT2020, SRGB_TO_XYZ)
    }

    fun applyMatrix(m: FloatArray?, r: Float, g: Float, b: Float, out: FloatArray) {
        if (m == null) {
            out[0] = r; out[1] = g; out[2] = b
        } else {
            out[0] = r * m[0] + g * m[1] + b * m[2]
            out[1] = r * m[3] + g * m[4] + b * m[5]
            out[2] = r * m[6] + g * m[7] + b * m[8]
        }
    }

    /** ST.2084 PQ 码值 [0,1] → 归一化线性光（203 nits = 1.0，10000 nits ≈ 49.26）。 */
    fun pqToLinear(code: Float): Float {
        val v = code.toDouble().coerceIn(0.0, 1.0)
        if (v <= 0.0) return 0f
        val p = v.pow(1.0 / PQ_M2)
        val num = (p - PQ_C1).coerceAtLeast(0.0)
        val den = PQ_C2 - PQ_C3 * p
        if (den <= 0.0) return 0f
        val nitsNormalized = (num / den).pow(1.0 / PQ_M1)
        return (nitsNormalized * (PQ_MAX_NITS / REF_WHITE_NITS)).toFloat()
    }

    /** 归一化线性光（203 nits = 1.0）→ ST.2084 PQ 码值 [0,1]。 */
    fun linearToPq(linear: Float): Float {
        if (!linear.isFinite() || linear <= 0f) return 0f
        val y = (linear.toDouble() * (REF_WHITE_NITS / PQ_MAX_NITS)).coerceIn(0.0, 1.0)
        val ym1 = y.pow(PQ_M1)
        val num = PQ_C1 + PQ_C2 * ym1
        val den = 1.0 + PQ_C3 * ym1
        return (num / den).pow(PQ_M2).coerceIn(0.0, 1.0).toFloat()
    }

    /** HLG 码值 [0,1] → 归一化线性光（漫反射白 ≈ 1.0）。 */
    fun hlgToLinear(code: Float): Float {
        val e = code.toDouble().coerceIn(0.0, 1.0)
        val a = 0.17883277
        val b = 1.0 - 4.0 * a
        val c = 0.5 - a * kotlin.math.ln(4.0 * a)
        val oetfInv = if (e <= 0.5) {
            (e * e) / 3.0
        } else {
            (kotlin.math.exp((e - c) / a) + b) / 12.0
        }
        // 以 0.75 HLG 码值（≈ 0.265 相对线性）作为 SDR 漫反射白 1.0，避免整体发暗
        return (oetfInv * 3.77).toFloat()
    }

    /** 线性 [0,1] → sRGB 编码 [0,1]。 */
    fun srgbEncode(linear: Float): Float {
        val v = linear.coerceIn(0f, 1f).toDouble()
        val out = if (v <= 0.0031308) 12.92 * v else 1.055 * v.pow(1.0 / 2.4) - 0.055
        return out.coerceIn(0.0, 1.0).toFloat()
    }

    /** sRGB 编码 [0,1] → 线性 [0,1]。 */
    fun srgbDecode(code: Float): Float {
        val v = code.coerceIn(0f, 1f).toDouble()
        val out = if (v <= 0.04045) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4)
        return out.coerceAtLeast(0.0).toFloat()
    }

    /**
     * 亮度保持型软肩色调映射（线性域）：
     * - L ≤ 0.75：1:1 恒等映射，保证正常亮度/肤色/暗部完全准确不发灰；
     * - L > 0.75：平滑有理滚降渐近趋近 1.0，高光细节保留且不硬裁切；
     * - 若高饱和像素单通道溢出 1.0，按柔和比例向目标亮度去饱和，避免偏色。
     */
    fun toneMapLuminancePreserving(rIn: Float, gIn: Float, bIn: Float, out: FloatArray, knee: Float = 0.75f) {
        var r = if (rIn.isFinite() && rIn > 0f) rIn else 0f
        var g = if (gIn.isFinite() && gIn > 0f) gIn else 0f
        var b = if (bIn.isFinite() && bIn > 0f) bIn else 0f

        val l = 0.2126f * r + 0.7152f * g + 0.0722f * b
        if (l <= 1e-6f) {
            out[0] = 0f; out[1] = 0f; out[2] = 0f
            return
        }

        val lOut = if (l <= knee) {
            l
        } else {
            val range = 1f - knee
            val d = l - knee
            knee + range * (d / (d + range))
        }

        val scale = lOut / l
        r *= scale
        g *= scale
        b *= scale

        val maxC = maxOf(r, maxOf(g, b))
        if (maxC > 1f) {
            val denom = (maxC - lOut).coerceAtLeast(1e-5f)
            val t = ((maxC - 1f) / denom).coerceIn(0f, 1f)
            r = r + (lOut - r) * t
            g = g + (lOut - g) * t
            b = b + (lOut - b) * t
        }

        out[0] = r.coerceIn(0f, 1f)
        out[1] = g.coerceIn(0f, 1f)
        out[2] = b.coerceIn(0f, 1f)
    }

    /**
     * 将 HDR 位图（PQ / HLG / 扩展线性 F16）色调映射为自然亮度的 SDR `ARGB_8888`（sRGB）位图。
     * 用于：
     * 1. SDR 屏幕显示 HDR 图片
     * 2. 相册网格里的 HDR PNG / 广色域高动态缩略图（避免系统把 PQ 直接当 sRGB 画而发暗）
     */
    fun toneMapBitmapToSdr(source: Bitmap, info: ColorInfo.Info? = null): Bitmap {
        val w = source.width
        val h = source.height
        if (w <= 0 || h <= 0) return source

        val srcCs = source.colorSpace
        val csName = srcCs?.name?.lowercase().orEmpty()
        val transfer = when {
            info?.transfer == ColorInfo.Transfer.PQ -> ColorInfo.Transfer.PQ
            info?.transfer == ColorInfo.Transfer.HLG -> ColorInfo.Transfer.HLG
            csName.contains("perceptual quantizer") || csName.contains("pq") || csName.contains("2084") ->
                ColorInfo.Transfer.PQ
            csName.contains("hlg") -> ColorInfo.Transfer.HLG
            info?.transfer == ColorInfo.Transfer.LINEAR || csName.contains("linear") ->
                ColorInfo.Transfer.LINEAR
            else -> info?.transfer ?: ColorInfo.Transfer.SRGB
        }

        val primaries = info?.primaries ?: when {
            csName.contains("2020") || csName.contains("perceptual quantizer") -> ColorInfo.Primaries.BT2020
            csName.contains("p3") -> ColorInfo.Primaries.DISPLAY_P3
            csName.contains("adobe") -> ColorInfo.Primaries.ADOBE_RGB
            csName.contains("prophoto") -> ColorInfo.Primaries.PROPHOTO
            else -> ColorInfo.Primaries.SRGB
        }

        val matrix = toSrgbMatrix(primaries)
        val tmp = FloatArray(3)
        val mapped = FloatArray(3)
        val outPixels = IntArray(w * h)

        val isF16 = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && source.config == Bitmap.Config.RGBA_F16
        val workBmp: Bitmap = when {
            isF16 -> source
            source.config == Bitmap.Config.ARGB_8888 -> source
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.O -> {
                runCatching { source.copy(Bitmap.Config.RGBA_F16, false) }.getOrNull()
                    ?: runCatching { source.copy(Bitmap.Config.ARGB_8888, false) }.getOrNull()
                    ?: return source
            }
            else -> runCatching { source.copy(Bitmap.Config.ARGB_8888, false) }.getOrNull() ?: return source
        }

        val workIsF16 = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && workBmp.config == Bitmap.Config.RGBA_F16

        if (workIsF16 && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val byteBuf = ByteBuffer.allocateDirect(w * h * 8).order(ByteOrder.nativeOrder())
            workBmp.copyPixelsToBuffer(byteBuf)
            byteBuf.rewind()
            val shortBuf = byteBuf.asShortBuffer()
            for (i in 0 until w * h) {
                val base = i * 4
                var r = Half.toFloat(shortBuf.get(base))
                var g = Half.toFloat(shortBuf.get(base + 1))
                var b = Half.toFloat(shortBuf.get(base + 2))
                val a = Half.toFloat(shortBuf.get(base + 3)).coerceIn(0f, 1f)

                when (transfer) {
                    ColorInfo.Transfer.PQ -> {
                        r = pqToLinear(r); g = pqToLinear(g); b = pqToLinear(b)
                    }
                    ColorInfo.Transfer.HLG -> {
                        r = hlgToLinear(r); g = hlgToLinear(g); b = hlgToLinear(b)
                    }
                    ColorInfo.Transfer.LINEAR -> { /* 已是线性 */ }
                    else -> {
                        // scRGB-nl / sRGB F16 保留符号并解 gamma（避免负值截断过早）
                        r = srgbDecodeExt(r); g = srgbDecodeExt(g); b = srgbDecodeExt(b)
                    }
                }

                applyMatrix(matrix, r, g, b, tmp)
                toneMapLuminancePreserving(tmp[0], tmp[1], tmp[2], mapped)
                val ri = (srgbEncode(mapped[0]) * 255f + 0.5f).toInt().coerceIn(0, 255)
                val gi = (srgbEncode(mapped[1]) * 255f + 0.5f).toInt().coerceIn(0, 255)
                val bi = (srgbEncode(mapped[2]) * 255f + 0.5f).toInt().coerceIn(0, 255)
                val ai = (a * 255f + 0.5f).toInt().coerceIn(0, 255)
                outPixels[i] = (ai shl 24) or (ri shl 16) or (gi shl 8) or bi
            }
        } else {
            val inPixels = IntArray(w * h)
            workBmp.getPixels(inPixels, 0, w, 0, 0, w, h)
            for (i in inPixels.indices) {
                val p = inPixels[i]
                val ai = (p ushr 24) and 0xFF
                var r = ((p ushr 16) and 0xFF) / 255f
                var g = ((p ushr 8) and 0xFF) / 255f
                var b = (p and 0xFF) / 255f

                when (transfer) {
                    ColorInfo.Transfer.PQ -> {
                        r = pqToLinear(r); g = pqToLinear(g); b = pqToLinear(b)
                    }
                    ColorInfo.Transfer.HLG -> {
                        r = hlgToLinear(r); g = hlgToLinear(g); b = hlgToLinear(b)
                    }
                    ColorInfo.Transfer.LINEAR -> { /* 已是线性 */ }
                    else -> {
                        r = srgbDecode(r); g = srgbDecode(g); b = srgbDecode(b)
                    }
                }

                applyMatrix(matrix, r, g, b, tmp)
                toneMapLuminancePreserving(tmp[0], tmp[1], tmp[2], mapped)
                val ri = (srgbEncode(mapped[0]) * 255f + 0.5f).toInt().coerceIn(0, 255)
                val gi = (srgbEncode(mapped[1]) * 255f + 0.5f).toInt().coerceIn(0, 255)
                val bi = (srgbEncode(mapped[2]) * 255f + 0.5f).toInt().coerceIn(0, 255)
                outPixels[i] = (ai shl 24) or (ri shl 16) or (gi shl 8) or bi
            }
        }

        if (workBmp !== source) {
            runCatching { workBmp.recycle() }
        }

        val srgb = runCatching { ColorSpace.get(ColorSpace.Named.SRGB) }.getOrNull()
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && srgb != null) {
            Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888, true, srgb).apply {
                setPixels(outPixels, 0, w, 0, 0, w, h)
            }
        } else {
            Bitmap.createBitmap(outPixels, w, h, Bitmap.Config.ARGB_8888)
        }
    }

    private fun srgbDecodeExt(v: Float): Float {
        if (!v.isFinite()) return 0f
        if (v <= 0f) return 0f
        val d = abs(v.toDouble())
        val lin = if (d <= 0.04045) d / 12.92 else ((d + 0.055) / 1.055).pow(2.4)
        return lin.toFloat()
    }
}
