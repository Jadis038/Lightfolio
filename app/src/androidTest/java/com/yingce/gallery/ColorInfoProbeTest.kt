package com.yingce.gallery

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.yingce.gallery.format.ColorInfo
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * 对测试文件夹里的每个文件跑一遍颜色信息检测，验证"检测不出来不要猜"这条：
 * 每个文件都应打印出色彩空间 / 传输函数 / 位深 / 是否 HDR。
 */
@RunWith(AndroidJUnit4::class)
class ColorInfoProbeTest {

    private val tag = "YingCeColor"

    @Test
    fun probeColorInfo() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val dirs = listOf(
            File("/sdcard/DCIM/HDR测试"),
            File(context.filesDir, "hdrprobe"),
        )
        val dir = dirs.firstOrNull { it.exists() && (it.listFiles()?.isNotEmpty() == true) }
        if (dir == null) {
            Log.i(tag, "no test dir found")
            return
        }
        val files = dir.listFiles()?.filter { it.isFile && !it.name.startsWith(".") }?.sortedBy { it.name } ?: emptyList()
        Log.i(tag, "=== dir=${dir.absolutePath} files=${files.size} ===")
        for (f in files) {
            val info = ColorInfo.detect(f, f.name)
            val text = if (info == null) {
                "未知"
            } else {
                "gamut=${info.gamutText()} transfer=${info.transferText()} depth=${info.depthText()} hdr=${info.hdr} source=${info.source}"
            }
            Log.i(tag, "${f.name} -> $text")
        }
    }
}
