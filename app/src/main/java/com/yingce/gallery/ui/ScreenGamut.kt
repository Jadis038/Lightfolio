package com.yingce.gallery.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorSpace
import android.graphics.Paint
import android.hardware.display.DisplayManager
import android.os.Build
import android.view.Display

/**
 * 屏幕色域探测与内容色域压缩。
 *
 * 需求：照片色域比屏幕大时，**主动压缩到屏幕色域**再显示，
 * 而不是交给系统硬裁（硬裁会偏色/发灰）。
 *
 * 做法：
 *  - 用 `Display.supportedColorModes` 判断屏幕能力（sRGB / DCI-P3 / AdobeRGB / HDR10 / HLG）
 *  - 目标：屏幕支持 HDR → 保留 HDR 管线；否则若屏幕支持 P3 → P3；再否则 sRGB
 *  - 内容比目标更宽时，用 Canvas 把源位图重绘到目标色彩空间的位图上（由系统做色彩空间转换）
 */
object ScreenGamut {

    data class Target(val colorSpace: ColorSpace, val hdrCapable: Boolean, val label: String)

    fun target(context: Context): Target {
        val srgb = ColorSpace.get(ColorSpace.Named.SRGB)
        val p3 = runCatching { ColorSpace.get(ColorSpace.Named.DISPLAY_P3) }.getOrDefault(srgb)

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            return Target(srgb, false, "sRGB")
        }
        val display = runCatching {
            val dm = context.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
            dm.getDisplay(Display.DEFAULT_DISPLAY)
        }.getOrNull()

        val hasHdr = runCatching {
            display?.hdrCapabilities?.supportedHdrTypes?.isNotEmpty() == true
        }.getOrDefault(false)
        val hasP3 = runCatching { display?.isWideColorGamut == true }.getOrDefault(false)

        return when {
            hasHdr -> Target(
                runCatching { ColorSpace.get(ColorSpace.Named.BT2020_HLG) }.getOrDefault(p3),
                true,
                "HDR（BT.2020）",
            )
            hasP3 -> Target(p3, false, "DCI-P3")
            else -> Target(srgb, false, "sRGB")
        }
    }

    /** 目标色域比内容窄时，把内容转换到目标色域；否则原样返回。 */
    fun convertIfNarrower(source: Bitmap, target: ColorSpace): Bitmap {
        val srcSpace = source.colorSpace ?: return source
        if (srcSpace == target) return source
        // 目标更宽（或相同）就不动，避免无谓的重绘
        if (isTargetWider(srcSpace, target)) return source

        return runCatching {
            val out = Bitmap.createBitmap(
                source.width,
                source.height,
                Bitmap.Config.ARGB_8888,
                false,
                target,
            )
            val canvas = Canvas(out)
            val paint = Paint(Paint.FILTER_BITMAP_FLAG)
            canvas.drawBitmap(source, 0f, 0f, paint)
            out
        }.getOrDefault(source)
    }

    /** 粗略判断 target 是否包含 src 的色域（用白点+原色覆盖关系近似）。 */
    private fun isTargetWider(src: ColorSpace, target: ColorSpace): Boolean {
        val s = src as? ColorSpace.Rgb ?: return true
        val t = target as? ColorSpace.Rgb ?: return true
        // 用三个原色的色度面积近似判断：面积大的覆盖面广
        return gamutArea(t) >= gamutArea(s)
    }

    private fun gamutArea(space: ColorSpace.Rgb): Double {
        val p = space.primaries
        // 鞋带状行列式，够用
        val x1 = p[0]; val y1 = p[1]
        val x2 = p[2]; val y2 = p[3]
        val x3 = p[4]; val y3 = p[5]
        return kotlin.math.abs((x1 * (y2 - y3) + x2 * (y3 - y1) + x3 * (y1 - y2)) / 2.0)
    }
}
