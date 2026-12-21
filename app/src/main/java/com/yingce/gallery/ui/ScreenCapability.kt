package com.yingce.gallery.ui

import android.app.Activity
import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Build
import android.view.Display
import android.view.WindowManager

/**
 * 手机屏幕能力探测 + 观看 HDR 时的亮度补偿。
 *
 * 为什么需要：
 *  - 屏幕峰值亮度低时，HDR 高光没有余量，观感与 SDR 几乎无差别
 *  - 很多机型默认亮度只有 30%~50%，HDR 内容看起来更平
 *  - 观看 HDR 图时把窗口亮度提到最高，看完恢复原亮度
 */
object ScreenCapability {

    data class Info(
        /** 支持的 HDR 类型名，如 HDR10 / HLG / Dolby Vision */
        val hdrTypes: List<String>,
        /** 屏幕能表达的峰值亮度（nits），0 表示系统未提供 */
        val maxLuminance: Float,
        /** 峰值平均亮度（nits） */
        val maxAvgLuminance: Float,
        val wideGamut: Boolean,
        val hdrCapable: Boolean,
    ) {
        fun summary(): String {
            val types = if (hdrTypes.isEmpty()) "无" else hdrTypes.joinToString(" / ")
            val nits = if (maxLuminance > 0) "${maxLuminance.toInt()} nits（峰值）" else "系统未提供峰值亮度"
            return "HDR：$types · $nits · 广色域：${if (wideGamut) "支持" else "不支持"}"
        }
    }

    private fun typeName(t: Int): String = when (t) {
        Display.HdrCapabilities.HDR_TYPE_DOLBY_VISION -> "Dolby Vision"
        Display.HdrCapabilities.HDR_TYPE_HDR10 -> "HDR10"
        Display.HdrCapabilities.HDR_TYPE_HLG -> "HLG"
        Display.HdrCapabilities.HDR_TYPE_HDR10_PLUS -> "HDR10+"
        else -> "type$t"
    }

    fun read(context: Context): Info {
        val display = runCatching {
            (context.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager)
                .getDisplay(Display.DEFAULT_DISPLAY)
        }.getOrNull()

        if (display == null) {
            return Info(emptyList(), 0f, 0f, false, false)
        }
        val caps = runCatching { display.hdrCapabilities }.getOrNull()
        val types = caps?.supportedHdrTypes?.map { typeName(it) }.orEmpty()
        val wide = runCatching { display.isWideColorGamut }.getOrDefault(false)
        return Info(
            hdrTypes = types,
            maxLuminance = caps?.desiredMaxLuminance ?: 0f,
            maxAvgLuminance = caps?.desiredMaxAverageLuminance ?: 0f,
            wideGamut = wide,
            hdrCapable = types.isNotEmpty(),
        )
    }

    /** 观看 HDR 时把窗口亮度提到最高（不影响系统设置）；返回是否成功。 */
    fun boostBrightness(activity: Activity): Boolean = runCatching {
        val attrs: WindowManager.LayoutParams = activity.window.attributes
        attrs.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_FULL
        activity.window.attributes = attrs
        true
    }.getOrDefault(false)

    /** 恢复跟随系统亮度。 */
    fun restoreBrightness(activity: Activity) {
        runCatching {
            val attrs: WindowManager.LayoutParams = activity.window.attributes
            attrs.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
            activity.window.attributes = attrs
        }
    }
}
