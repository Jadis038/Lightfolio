package com.yingce.gallery.ui

import android.app.Activity
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import android.view.WindowManager
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.Image
import com.yingce.gallery.data.Photo
import com.yingce.gallery.format.AvifDecoder
import com.yingce.gallery.format.ColorInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * HDR / 广色域显示。
 *
 * 判定依据优先用**文件里的客观元数据**（ICC / cICP / colr / EXR 色度坐标 / Ultra HDR 增益图），
 * 拿不到再看解码出来的位图色彩空间；两者都拿不到就按 SDR 处理，不猜。
 */
object HdrDisplay {

    enum class Kind { SDR, WIDE_GAMUT, HDR }

    /** 供界面显示的角标文字。 */
    fun badgeOf(kind: Kind): String = when (kind) {
        Kind.HDR -> "HDR"
        Kind.WIDE_GAMUT -> "广色域"
        Kind.SDR -> ""
    }

    /** 判断某个色彩空间是否是 HDR 传递函数（PQ / HLG）。 */
    private fun isHdrSpace(space: ColorSpace?): Boolean {
        if (space == null) return false
        val pq = runCatching { ColorSpace.get(ColorSpace.Named.BT2020_PQ) }.getOrNull()
        val hlg = runCatching { ColorSpace.get(ColorSpace.Named.BT2020_HLG) }.getOrNull()
        return space == pq || space == hlg
    }

    /** 按位图色彩空间判定（兜底用）。 */
    fun classify(space: ColorSpace?): Kind {
        if (space == null) return Kind.SDR
        if (isHdrSpace(space)) return Kind.HDR
        val srgb = runCatching { ColorSpace.get(ColorSpace.Named.SRGB) }.getOrNull()
        if (space == srgb) return Kind.SDR
        return if (space is ColorSpace.Rgb) Kind.WIDE_GAMUT else Kind.SDR
    }

    fun classifyBitmap(bitmap: Bitmap): Kind = classify(bitmap.colorSpace)

    /** 结合文件元数据 + 位图，给出最终判定。 */
    fun classify(bitmap: Bitmap, info: ColorInfo.Info?): Kind {
        if (info != null) {
            if (info.hdr) return Kind.HDR
            val p = info.primaries
            if (p != null && p != ColorInfo.Primaries.SRGB && p != ColorInfo.Primaries.BT709) {
                return Kind.WIDE_GAMUT
            }
            if (p != null) return Kind.SDR
        }
        return classifyBitmap(bitmap)
    }

    /** 切窗口色彩模式：HDR 内容用 HDR 模式，广色域内容用广色域模式。 */
    fun applyWindowColorMode(activity: Activity, kind: Kind) {
        runCatching {
            val attrs: WindowManager.LayoutParams = activity.window.attributes
            attrs.colorMode = when {
                kind == Kind.HDR && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU ->
                    ActivityInfo.COLOR_MODE_HDR
                kind != Kind.SDR -> ActivityInfo.COLOR_MODE_WIDE_COLOR_GAMUT
                else -> ActivityInfo.COLOR_MODE_DEFAULT
            }
            activity.window.attributes = attrs
        }
    }

    data class Decoded(val bitmap: Bitmap, val kind: Kind, val note: String = "")

    /**
     * 解码普通位图（JPEG/PNG/HEIF/AVIF/WebP…）。
     *
     * AVIF 优先走自带的 libavif（系统解码器对大图/10bit 会失败），
     * 其余交给 ImageDecoder，并保留源色彩空间。
     */
    suspend fun decode(context: android.content.Context, photo: Photo): Decoded? =
        withContext(Dispatchers.IO) {
            val file = PhotoSource.fileOf(context, photo)
                ?: PhotoSource.materialize(context, photo)
            val ext = photo.displayName.substringAfterLast('.', "").lowercase()

            // 文件级颜色信息（检测不到就是 null，不猜）
            val info = file?.let { ColorInfo.detect(it, photo.displayName) }
            val preferHdr = info?.hdr == true || ScreenGamut.target(context).hdrCapable

            // AVIF：先用自己的库，失败再退回系统解码器
            if (ext == "avif" && file != null && file.exists()) {
                val avif = AvifDecoder.decodeScaled(file, 2160, preferHdr)
                if (avif != null) {
                    val kind = classify(avif, info)
                    android.util.Log.i(
                        "YingCeHdr",
                        "avif name=${photo.displayName} kind=$kind gamut=${info?.gamutText()} transfer=${info?.transferText()} hdr=${info?.hdr} bitmapCs=${avif.colorSpace}",
                    )
                    return@withContext Decoded(avif, kind)
                }
                android.util.Log.w("YingCeHdr", "avif decode failed, falling back: ${photo.displayName}")
            }

            val source = when {
                file != null && file.exists() -> ImageDecoder.createSource(file)
                photo.sourceUri != null -> ImageDecoder.createSource(
                    context.contentResolver,
                    Uri.parse(photo.sourceUri),
                )
                else -> return@withContext null
            }

            val raw = runCatching {
                ImageDecoder.decodeBitmap(source) { decoder, srcInfo, _ ->
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    // 目标是 HDR 时请求 PQ 输出（API 34+），否则保留源色彩空间
                    val wantHdr = preferHdr && Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE
                    if (wantHdr) {
                        val pq = runCatching { ColorSpace.get(ColorSpace.Named.BT2020_PQ) }.getOrNull()
                        if (pq != null) runCatching { decoder.setTargetColorSpace(pq) }
                    } else {
                        runCatching { decoder.setTargetColorSpace(srcInfo.colorSpace) }
                    }
                    val maxSide = 4096
                    val longest = maxOf(srcInfo.size.width, srcInfo.size.height)
                    if (longest > maxSide) {
                        val s = maxSide.toFloat() / longest
                        decoder.setTargetSize(
                            (srcInfo.size.width * s).toInt().coerceAtLeast(1),
                            (srcInfo.size.height * s).toInt().coerceAtLeast(1),
                        )
                    }
                }
            }.getOrNull() ?: return@withContext null

            val kind = classify(raw, info)
            android.util.Log.i(
                "YingCeHdr",
                "decode name=${photo.displayName} kind=$kind gamut=${info?.gamutText()} transfer=${info?.transferText()} depth=${info?.depthText()} hdr=${info?.hdr} src=${info?.source}",
            )
            // 屏幕色域比图片窄时压缩到屏幕色域，避免硬裁剪偏色
            val target = ScreenGamut.target(context)
            val converted = if (kind == Kind.HDR) raw else ScreenGamut.convertIfNarrower(raw, target.colorSpace)
            Decoded(converted, kind)
        }
}

/**
 * HDR / 广色域查看器：按真实内容切窗口色彩模式、必要时提亮屏幕，离开时恢复。
 */
@Composable
fun HdrImageViewerPage(
    photo: Photo,
    onLoaded: (Int, Int) -> Unit = { _, _ -> },
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    var bitmap by remember(photo.id) { mutableStateOf<Bitmap?>(null) }
    var note by remember(photo.id) { mutableStateOf("正在解码…") }
    var badge by remember(photo.id) { mutableStateOf("") }

    LaunchedEffect(photo.id) {
        val decoded = HdrDisplay.decode(context, photo)
        bitmap = decoded?.bitmap
        note = if (decoded == null) "无法解码该图片（格式可能不受支持）" else ""
        decoded?.let {
            badge = HdrDisplay.badgeOf(it.kind)
            (context as? Activity)?.let { a ->
                HdrDisplay.applyWindowColorMode(a, it.kind)
                // HDR 内容：窗口亮度拉满，否则高光没有余量，看起来和 SDR 一样平
                if (it.kind == HdrDisplay.Kind.HDR) ScreenCapability.boostBrightness(a)
            }
            onLoaded(it.bitmap.width, it.bitmap.height)
        }
    }

    DisposableEffect(photo.id) {
        onDispose {
            (context as? Activity)?.let { a ->
                HdrDisplay.applyWindowColorMode(a, HdrDisplay.Kind.SDR)
                ScreenCapability.restoreBrightness(a)
            }
        }
    }

    Box(modifier = modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
        val bmp = bitmap
        if (bmp != null) {
            Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = photo.displayName,
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize(),
            )
            if (badge.isNotEmpty()) {
                Text(
                    text = badge,
                    color = Color.White,
                    style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.align(Alignment.TopEnd).padding(12.dp),
                )
            }
        } else {
            Text(
                text = note,
                color = Color.White,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(24.dp),
            )
        }
    }
}

/** 读取照片的可视文件（复制模式直接读，仅引用模式落到缓存）。 */
internal fun fileOfPhoto(context: android.content.Context, photo: Photo): File? =
    PhotoSource.fileOf(context, photo)
