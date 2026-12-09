package com.yingce.gallery.format

import android.graphics.Bitmap
import android.os.Build
import java.io.File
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

    /** HDR 输出优先用 F16（API 26+ 支持），否则交回默认。 */
    private fun hdrConfig(): com.radzivon.bartoshyk.avif.coder.PreferredColorConfig =
        if (Build.VERSION.SDK_INT >= 26) {
            com.radzivon.bartoshyk.avif.coder.PreferredColorConfig.RGBA_F16
        } else {
            com.radzivon.bartoshyk.avif.coder.PreferredColorConfig.DEFAULT
        }

    private fun defaultConfig(): com.radzivon.bartoshyk.avif.coder.PreferredColorConfig =
        com.radzivon.bartoshyk.avif.coder.PreferredColorConfig.DEFAULT

    /**
     * 按 [targetWidth] 解码。
     * [preferHdr] = true 时请求 F16 输出，保留高光；否则交给库自己选。
     */
    fun decodeScaled(file: File, targetWidth: Int, preferHdr: Boolean): Bitmap? {
        if (!file.exists() || file.length() == 0L || targetWidth <= 0) return null
        val w = targetWidth
        val h = targetWidth
        // 回退链：先按 HDR（F16）解，失败再用库的默认配置，最后交给调用方回退系统解码器
        val configs = if (preferHdr) listOf(hdrConfig(), defaultConfig()) else listOf(defaultConfig())
        for (config in configs) {
            val bmp = runCatching {
                java.io.RandomAccessFile(file, "r").use { raf ->
                    val mapped = raf.channel.map(FileChannel.MapMode.READ_ONLY, 0, raf.length())
                    com.radzivon.bartoshyk.avif.coder.Coder().decodeSampled(mapped, w, h, config)
                }
            }.getOrNull()
            if (bmp != null) return bmp
        }
        return null
    }
}
