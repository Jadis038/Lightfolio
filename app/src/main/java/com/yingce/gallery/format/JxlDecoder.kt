package com.yingce.gallery.format

import android.graphics.Bitmap
import android.os.Build
import android.util.Log
import com.awxkee.jxlcoder.JxlCoder
import com.awxkee.jxlcoder.PreferredColorConfig
import com.awxkee.jxlcoder.ScaleMode
import java.io.File
import java.io.RandomAccessFile
import java.nio.channels.FileChannel

/**
 * JPEG XL 解码（`io.github.awxkee:jxl-coder`，内含 libjxl 各 ABI 原生库）。
 */
object JxlDecoder {

    private const val TAG = "YingCeHdr"

    private fun configsFor(preferHdr: Boolean): List<PreferredColorConfig> {
        val list = ArrayList<PreferredColorConfig>(4)
        if (preferHdr) {
            if (Build.VERSION.SDK_INT >= 26) list.add(PreferredColorConfig.RGBA_F16)
            if (Build.VERSION.SDK_INT >= 33) list.add(PreferredColorConfig.RGBA_1010102)
            list.add(PreferredColorConfig.DEFAULT)
            list.add(PreferredColorConfig.RGBA_8888)
        } else {
            // 缩略图 / SDR 路径优先直接要 ARGB_8888，避免部分 HDR JXL 输出 RGBA_1010102 被误标成 sRGB 或损坏 PNG 缓存
            list.add(PreferredColorConfig.RGBA_8888)
            list.add(PreferredColorConfig.DEFAULT)
            if (Build.VERSION.SDK_INT >= 33) list.add(PreferredColorConfig.RGBA_1010102)
        }
        return list
    }

    /**
     * 按 [targetWidth] 的方形包围盒解码（ScaleMode.FIT 保持比例）。
     * 使用 mmap + ByteBuffer，避免百 MB 大文件整份读入 JVM 堆。
     */
    fun decodeScaled(file: File, targetWidth: Int, preferHdr: Boolean = false): Bitmap? {
        if (targetWidth <= 0 || !file.exists() || file.length() == 0L) return null
        val t0 = System.currentTimeMillis()
        for (config in configsFor(preferHdr)) {
            val bmp = runCatching {
                RandomAccessFile(file, "r").use { raf ->
                    val mapped = raf.channel.map(FileChannel.MapMode.READ_ONLY, 0, raf.length())
                    JxlCoder.decodeSampled(mapped, targetWidth, targetWidth, config, ScaleMode.FIT)
                }
            }.onFailure { e ->
                Log.w(TAG, "JxlDecoder failed file=${file.name} config=$config: ${e::class.java.simpleName}: ${e.message}")
            }.getOrNull()
            if (bmp != null) {
                Log.i(
                    TAG,
                    "JxlDecoder ok file=${file.name} config=$config bmpConfig=${bmp.config} " +
                        "cs=${bmp.colorSpace?.name} size=${bmp.width}x${bmp.height} target=$targetWidth " +
                        "ms=${System.currentTimeMillis() - t0}",
                )
                return bmp
            }
        }
        return null
    }

    /** 原尺寸解码（用于需要精确尺寸的场合）。 */
    fun decode(bytes: ByteArray): Bitmap? = runCatching {
        JxlCoder.decode(bytes)
    }.getOrNull()
}
