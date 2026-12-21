package com.yingce.gallery

import android.graphics.Bitmap
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.yingce.gallery.format.JxlDecoder
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * 逐个文件探测 JXL 解码：找出相册缩略图里失败的那几个，并记录耗时/原因。
 *
 * 文件来源：`<app files>/jxlprobe/`（用 adb + run-as 拷进去），没有就跳过。
 */
@RunWith(AndroidJUnit4::class)
class JxlProbeTest {

    private val tag = "YingCeJxl"

    /** RAW 缩略图路径耗时（相册里那个 "RAW" 标签的来源）。 */
    @Test
    fun probeRawThumb() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val dir = File(context.filesDir, "jxlprobe")
        val file = dir.listFiles()?.firstOrNull { it.name.uppercase().endsWith(".NEF") } ?: run {
            Log.i(tag, "no NEF in probe dir")
            return
        }
        val t0 = System.currentTimeMillis()
        val image = com.yingce.gallery.raw.RawImage.open(file.absolutePath)
        val openMs = System.currentTimeMillis() - t0
        if (image == null) {
            Log.i(tag, "RAW open FAIL ${file.name}")
            return
        }
        val t1 = System.currentTimeMillis()
        val bytes = image.thumbnail()
        val thumbMs = System.currentTimeMillis() - t1
        val t2 = System.currentTimeMillis()
        val bmp = bytes?.let { b ->
            android.graphics.BitmapFactory.decodeByteArray(b, 0, b.size)
        }
        val decodeMs = System.currentTimeMillis() - t2
        Log.i(tag, "---- RAW ${file.name}")
        Log.i(tag, "  open=${openMs}ms thumb=${thumbMs}ms(${bytes?.size ?: 0} bytes) decode=${decodeMs}ms size=${bmp?.width}x${bmp?.height}")
        bmp?.recycle()
        image.close()
    }

    @Test
    fun probeJxlFiles() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val dir = File(context.filesDir, "jxlprobe")
        if (!dir.exists()) {
            Log.i(tag, "no probe dir: ${dir.absolutePath}")
            return
        }
        val files = dir.listFiles()?.filter { it.name.lowercase().endsWith(".jxl") }?.sortedBy { it.name } ?: emptyList()
        Log.i(tag, "=== jxl probe dir=${dir.absolutePath} files=${files.size} ===")

        for (f in files) {
            val sizeMb = f.length() / (1024.0 * 1024.0)
            // 缩略图尺寸
            val t0 = System.currentTimeMillis()
            val small = runCatching { JxlDecoder.decodeScaled(f, 360) }
            val smallMs = System.currentTimeMillis() - t0
            val smallBmp: Bitmap? = small.getOrNull()
            val smallErr = small.exceptionOrNull()?.let { it::class.java.simpleName + ": " + (it.message ?: "") }

            // 查看器尺寸
            val t1 = System.currentTimeMillis()
            val big = runCatching { JxlDecoder.decodeScaled(f, 1440) }
            val bigMs = System.currentTimeMillis() - t1
            val bigBmp = big.getOrNull()
            val bigErr = big.exceptionOrNull()?.let { it::class.java.simpleName + ": " + (it.message ?: "") }

            Log.i(tag, "---- ${f.name} (${"%.1f".format(sizeMb)} MB)")
            Log.i(tag, "  thumb360 -> ${smallBmp?.let { "${it.width}x${it.height}" } ?: "FAIL"} in ${smallMs}ms ${smallErr ?: ""}")
            Log.i(tag, "  view1440 -> ${bigBmp?.let { "${it.width}x${it.height}" } ?: "FAIL"} in ${bigMs}ms ${bigErr ?: ""}")
            smallBmp?.recycle()
            bigBmp?.recycle()
        }
    }
}
