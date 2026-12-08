package com.yingce.gallery.format

import android.graphics.Bitmap
import java.io.File

/**
 * JPEG XL 解码（`io.github.awxkee:jxl-coder`，内含 libjxl 各 ABI 原生库）。
 *
 * 说明：
 *  - 用 `decodeSampled(bytes, w, h)` 直接按目标尺寸解码（libjxl 支持降采样解码，省内存）
 *  - 解码失败返回 null，界面会给出明确提示
 */
object JxlDecoder {

    /**
     * 按 [targetWidth] 的方形包围盒解码（ScaleMode.FIT 保持比例）。
     * 用 mmap + ByteBuffer 而不是 readBytes()：JXL 动辄上百 MB，避免整份读进堆。
     */
    fun decodeScaled(file: File, targetWidth: Int): Bitmap? {
        if (targetWidth <= 0 || !file.exists() || file.length() == 0L) return null
        return runCatching {
            java.io.RandomAccessFile(file, "r").use { raf ->
                val mapped = raf.channel.map(java.nio.channels.FileChannel.MapMode.READ_ONLY, 0, raf.length())
                com.awxkee.jxlcoder.JxlCoder.decodeSampled(mapped, targetWidth, targetWidth)
            }
        }.getOrNull()
    }

    /** 原尺寸解码（用于需要精确尺寸的场合）。 */
    fun decode(bytes: ByteArray): Bitmap? = runCatching {
        com.awxkee.jxlcoder.JxlCoder.decode(bytes)
    }.getOrNull()
}
