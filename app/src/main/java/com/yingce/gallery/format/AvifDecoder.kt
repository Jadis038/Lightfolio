package com.yingce.gallery.format

import android.graphics.Bitmap
import android.os.Build
import android.util.Log
import com.radzivon.bartoshyk.avif.coder.Coder
import com.radzivon.bartoshyk.avif.coder.PreferredColorConfig
import java.io.File
import java.io.RandomAccessFile
import java.nio.channels.FileChannel

/**
 * AVIF 解码（`io.github.awxkee:avif-coder`，内含 libavif 原生库）。
 *
 * 相比系统 ImageDecoder：
 *  - 系统解码器对部分 AVIF（10bit / 大尺寸 / 特定编码）直接失败
 *  - 这个库可以按 [PreferredColorConfig] 输出 HDR（RGBA_F16）或 10bit（RGBA_1010102）
 *  - 支持 gain map（Android 14+ 挂到 Bitmap.gainmap 上）
 */
object AvifDecoder {

    private const val TAG = "YingCeHdr"

    /** HDR 输出候选：优先 F16，其次 10bit 1010102，最后默认与 RGBA_8888（兼容 setColorSpace 范围限制）。 */
    private fun configsFor(preferHdr: Boolean): List<PreferredColorConfig> {
        val list = ArrayList<PreferredColorConfig>(4)
        if (preferHdr) {
            if (Build.VERSION.SDK_INT >= 26) list.add(PreferredColorConfig.RGBA_F16)
            if (Build.VERSION.SDK_INT >= 33) list.add(PreferredColorConfig.RGBA_1010102)
            list.add(PreferredColorConfig.DEFAULT)
            list.add(PreferredColorConfig.RGBA_8888)
        } else {
            // 部分 10bit Rec.2020/P3 AVIF 在 DEFAULT(F16/scRGB) 下会因 Bitmap.setColorSpace 抛出范围异常，
            // 回退到 RGBA_1010102 / RGBA_8888 即可正常解码。
            list.add(PreferredColorConfig.DEFAULT)
            if (Build.VERSION.SDK_INT >= 33) list.add(PreferredColorConfig.RGBA_1010102)
            list.add(PreferredColorConfig.RGBA_8888)
        }
        return list
    }

    /**
     * 按 [targetWidth] 解码。
     * [preferHdr] = true 时优先请求 F16 / 10bit 输出，保留高光；否则交给库自己选。
     */
    fun decodeScaled(file: File, targetWidth: Int, preferHdr: Boolean): Bitmap? {
        if (!file.exists() || file.length() == 0L || targetWidth <= 0) return null
        val w = targetWidth
        val h = targetWidth
        val configs = configsFor(preferHdr)
        for (config in configs) {
            val bmp = runCatching {
                RandomAccessFile(file, "r").use { raf ->
                    val mapped = raf.channel.map(FileChannel.MapMode.READ_ONLY, 0, raf.length())
                    Coder().decodeSampled(mapped, w, h, config)
                }
            }.onFailure { e ->
                Log.w(TAG, "AvifDecoder failed file=${file.name} config=$config: ${e::class.java.simpleName}: ${e.message}")
            }.getOrNull()
            if (bmp != null) {
                Log.i(TAG, "AvifDecoder ok file=${file.name} config=$config bmpConfig=${bmp.config} cs=${bmp.colorSpace?.name} size=${bmp.width}x${bmp.height}")
                return bmp
            }
        }
        return null
    }
}
