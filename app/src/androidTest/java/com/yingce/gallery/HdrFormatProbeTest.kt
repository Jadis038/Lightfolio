package com.yingce.gallery

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.yingce.gallery.format.TiffDecoder
import com.yingce.gallery.ui.HdrDisplay
import com.yingce.gallery.ui.ScreenGamut
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * HDR 格式探针：用真实测试文件报告"能不能解、解出来是什么色彩空间/位深"。
 * 结果在 logcat（tag = YingCeHdr）。
 */
@RunWith(AndroidJUnit4::class)
class HdrFormatProbeTest {

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun probeAllFormats() {
        val candidates = listOf(
            File(context.filesDir, "hdr"),
            File(context.getExternalFilesDir(null), "hdr"),
        )
        val dir = candidates.firstOrNull { (it.listFiles()?.size ?: 0) > 0 } ?: candidates.first()

        val sb = StringBuilder()
        val target = ScreenGamut.target(context)
        sb.appendLine("screen target = ${target.label} / hdrCapable=${target.hdrCapable}")
        sb.appendLine("dir = ${dir.absolutePath} files=${dir.listFiles()?.size ?: 0}")

        dir.listFiles()?.sortedBy { it.name }?.forEach { file ->
            sb.appendLine("---- ${file.name} (${file.length() / 1024 / 1024} MB) ----")

            if (file.extension.lowercase() in setOf("tif", "tiff")) {
                val bmp = runCatching { TiffDecoder.decodeScaled(file, 1080) }.getOrNull()
                if (bmp == null) {
                    sb.appendLine("  TIFF decode = FAILED")
                } else {
                    val kind = HdrDisplay.classifyBitmap(bmp)
                    sb.appendLine("  TIFF decode = ${bmp.width}x${bmp.height} cfg=${bmp.config} cs=${bmp.colorSpace?.name} kind=$kind")
                }
                bmp?.recycle()
                return@forEach
            }

            val decoded = runCatching {
                val src = ImageDecoder.createSource(file)
                ImageDecoder.decodeBitmap(src) { d, info, _ ->
                    d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    runCatching { d.setTargetColorSpace(info.colorSpace) }
                    val longest = maxOf(info.size.width, info.size.height)
                    if (longest > 4096) {
                        val s = 4096f / longest
                        d.setTargetSize((info.size.width * s).toInt(), (info.size.height * s).toInt())
                    }
                }
            }
            decoded.fold(
                onSuccess = { bmp: Bitmap ->
                    val kind = HdrDisplay.classify(bmp.colorSpace)
                    val converted = ScreenGamut.convertIfNarrower(bmp, target.colorSpace)
                    sb.appendLine("  decode = ${bmp.width}x${bmp.height} cfg=${bmp.config} cs=${bmp.colorSpace?.name} kind=$kind")
                    sb.appendLine("  gamut-converted cs=${converted.colorSpace?.name} cfg=${converted.config}")
                    bmp.recycle()
                },
                onFailure = { sb.appendLine("  decode = FAILED: ${it.javaClass.simpleName}: ${it.message}") },
            )
        }
        android.util.Log.i("YingCeHdr", "\n$sb")
        println(sb)
    }
}
