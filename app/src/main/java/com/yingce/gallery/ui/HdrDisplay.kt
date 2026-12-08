package com.yingce.gallery.ui

import android.app.Activity
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.os.Build
import android.view.WindowManager
import androidx.compose.foundation.Image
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
import com.yingce.gallery.data.Photo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * HDR / 广色域显示支持。
 *
 * **判定方式（V1.61 修正）**：不再靠扫文件头字串猜（二进制里随机出现 "PQ" 就会误判），
 * 而是**解码之后看位图真实的 ColorSpace**：
 *  - BT.2020 + PQ/HLG → HDR
 *  - 比 sRGB 更宽的色域（P3 / AdobeRGB / BT.2020 线性）→ 广色域
 *  - 其余 → SDR
 *
 * 显示时：
 *  - HDR → 窗口切到 COLOR_MODE_HDR（API 33+）
 *  - 广色域 → 窗口切到 COLOR_MODE_WIDE_COLOR_GAMUT
 *  - 若内容色域比屏幕宽，先压缩到屏幕色域再绘制（避免系统硬裁导致偏色）
 */
object HdrDisplay {

    enum class Kind { SDR, WIDE_GAMUT, HDR }

    /** 按位图色彩空间判定 HDR / 广色域 / SDR。 */
    fun classify(space: ColorSpace?): Kind {
        if (space == null) return Kind.SDR
        val srgb = runCatching { ColorSpace.get(ColorSpace.Named.SRGB) }.getOrNull()
        val pq = runCatching { ColorSpace.get(ColorSpace.Named.BT2020_PQ) }.getOrNull()
        val hlg = runCatching { ColorSpace.get(ColorSpace.Named.BT2020_HLG) }.getOrNull()

        if (space == pq || space == hlg) return Kind.HDR
        if (space == srgb) return Kind.SDR
        // 非 sRGB 且是 RGB 空间 → 视为广色域（P3 / AdobeRGB / BT2020）
        return if (space is ColorSpace.Rgb) Kind.WIDE_GAMUT else Kind.SDR
    }

    /** 把窗口切到对应色彩模式。 */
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
     * 用 ImageDecoder 解码并保留源色彩空间；
     * 若内容色域比屏幕宽，则压缩到屏幕色域（返回的位图已是目标色域）。
     */
    suspend fun decode(context: android.content.Context, photo: Photo): Decoded? =
        withContext(Dispatchers.IO) {
            val file = PhotoSource.fileOf(context, photo)
            val source = when {
                file != null && file.exists() -> ImageDecoder.createSource(file)
                photo.sourceUri != null -> ImageDecoder.createSource(
                    context.contentResolver,
                    android.net.Uri.parse(photo.sourceUri),
                )
                else -> return@withContext null
            }
            val raw = runCatching {
                ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    runCatching { decoder.setTargetColorSpace(info.colorSpace) }
                    val maxSide = 4096
                    val longest = maxOf(info.size.width, info.size.height)
                    if (longest > maxSide) {
                        val s = maxSide.toFloat() / longest
                        decoder.setTargetSize(
                            (info.size.width * s).toInt().coerceAtLeast(1),
                            (info.size.height * s).toInt().coerceAtLeast(1),
                        )
                    }
                }
            }.getOrNull() ?: return@withContext null

            val kind = classify(raw.colorSpace)
            val target = ScreenGamut.target(context)
            val converted = ScreenGamut.convertIfNarrower(raw, target.colorSpace)
            Decoded(converted, kind)
        }

    /** 从 TIFF 解码结果（F16 + 命名色彩空间）判定 HDR。 */
    fun classifyBitmap(bitmap: Bitmap): Kind = classify(bitmap.colorSpace)
}

/**
 * HDR / 广色域查看器：解码后按真实色彩空间切换窗口模式，并在离开时恢复。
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
    var kindLabel by remember(photo.id) { mutableStateOf("") }

    LaunchedEffect(photo.id) {
        val decoded = HdrDisplay.decode(context, photo)
        bitmap = decoded?.bitmap
        note = if (decoded == null) "无法解码该图片（格式可能不受系统支持）" else ""
        decoded?.let {
            kindLabel = when (it.kind) {
                HdrDisplay.Kind.HDR -> "HDR"
                HdrDisplay.Kind.WIDE_GAMUT -> "广色域"
                HdrDisplay.Kind.SDR -> ""
            }
            (context as? Activity)?.let { a ->
                HdrDisplay.applyWindowColorMode(a, it.kind)
                // HDR 内容：把窗口亮度拉到最高，否则高光没有余量，看起来和 SDR 一样平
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
            if (kindLabel.isNotEmpty()) {
                Text(
                    text = kindLabel,
                    color = Color.White.copy(alpha = 0.85f),
                    style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.align(Alignment.TopEnd).padding(10.dp),
                )
            }
        } else {
            Text(note, color = Color.White, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(24.dp))
        }
    }
}
