package com.yingce.gallery.ui

import android.app.Activity
import android.content.Context
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import android.util.Log
import android.view.WindowManager
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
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
 * 其次看解码出来的位图（Gainmap / 色彩空间）；两者都拿不到就按 SDR 处理，不猜。
 */
object HdrDisplay {

    private const val TAG = "YingCeHdr"

    enum class Kind { SDR, WIDE_GAMUT, HDR }

    /** 供界面显示的角标文字。 */
    fun badgeOf(kind: Kind): String = when (kind) {
        Kind.HDR -> "HDR"
        Kind.WIDE_GAMUT -> "广色域"
        Kind.SDR -> ""
    }

    /** 判断某个色彩空间是否是 HDR 传递函数（PQ / HLG）。不把 16bit SDR 的 scRGB-nl 误判为 HDR。 */
    private fun isHdrSpace(space: ColorSpace?): Boolean {
        if (space == null) return false
        val pq = runCatching { ColorSpace.get(ColorSpace.Named.BT2020_PQ) }.getOrNull()
        val hlg = runCatching { ColorSpace.get(ColorSpace.Named.BT2020_HLG) }.getOrNull()
        if (space == pq || space == hlg) return true
        val n = space.name.lowercase()
        return n.contains("pq") || n.contains("hlg") || n.contains("2084") || n.contains("2100")
    }

    private fun hasGainmapCompat(bitmap: Bitmap): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
            runCatching { bitmap.hasGainmap() }.getOrDefault(false)

    /** 按位图色彩空间判定（兜底用）。 */
    fun classify(space: ColorSpace?): Kind {
        if (space == null) return Kind.SDR
        if (isHdrSpace(space)) return Kind.HDR
        val srgb = runCatching { ColorSpace.get(ColorSpace.Named.SRGB) }.getOrNull()
        if (space == srgb) return Kind.SDR
        return if (space is ColorSpace.Rgb) Kind.WIDE_GAMUT else Kind.SDR
    }

    fun classifyBitmap(bitmap: Bitmap): Kind {
        if (hasGainmapCompat(bitmap)) return Kind.HDR
        return classify(bitmap.colorSpace)
    }

    /** 结合文件元数据 + 位图，给出最终判定。 */
    fun classify(bitmap: Bitmap, info: ColorInfo.Info?): Kind {
        if (hasGainmapCompat(bitmap)) return Kind.HDR
        if (info != null) {
            if (info.hdr) return Kind.HDR
            val p = info.primaries
            if (p != null && p != ColorInfo.Primaries.SRGB && p != ColorInfo.Primaries.BT709) {
                return Kind.WIDE_GAMUT
            }
            if (p != null) {
                // 元数据说是 sRGB/Rec.709，但如果位图本身已是 HDR 空间则按 HDR 算
                if (isHdrSpace(bitmap.colorSpace)) return Kind.HDR
                return Kind.SDR
            }
        }
        return classifyBitmap(bitmap)
    }

    /**
     * 一次性更新窗口的色彩模式与屏幕亮度，减少两次 relayout 带来的闪烁/延迟。
     */
    fun applyWindowHdrState(activity: Activity, kind: Kind) {
        runCatching {
            val attrs: WindowManager.LayoutParams = activity.window.attributes
            attrs.colorMode = when {
                kind == Kind.HDR && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU ->
                    ActivityInfo.COLOR_MODE_HDR
                kind != Kind.SDR -> ActivityInfo.COLOR_MODE_WIDE_COLOR_GAMUT
                else -> ActivityInfo.COLOR_MODE_DEFAULT
            }
            attrs.screenBrightness = if (kind == Kind.HDR) {
                WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_FULL
            } else {
                WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
            }
            activity.window.attributes = attrs
            Log.i(TAG, "windowHdrState kind=$kind colorMode=${attrs.colorMode} brightness=${attrs.screenBrightness}")
        }
    }

    /** 兼容旧调用点：仅切窗口色彩模式。 */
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

    private fun decodeViaImageDecoder(
        context: Context,
        photo: Photo,
        file: File?,
        info: ColorInfo.Info?,
        hasGainMapMeta: Boolean,
    ): Bitmap? {
        val source = when {
            file != null && file.exists() -> ImageDecoder.createSource(file)
            photo.sourceUri != null -> ImageDecoder.createSource(
                context.contentResolver,
                Uri.parse(photo.sourceUri),
            )
            else -> return null
        }

        return runCatching {
            ImageDecoder.decodeBitmap(source) { decoder, srcInfo, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE

                // 关键：
                // 1) 含增益图（Ultra HDR JPEG / ISO 21496-1 AVIF）：不要强制 setTargetColorSpace(BT2020_PQ)，
                //    否则系统会丢弃或破坏 Bitmap.gainmap！留空让系统保留基础图 + Gainmap。
                // 2) 非增益图的 PQ HDR 图片（如 16bit HDR PNG）：若源色彩空间已带 HDR 传输则保留，
                //    若源色彩空间缺失或被识别成 SDR/sRGB，再显式请求 BT2020_PQ。
                // 3) SDR 图片：严格保留源色彩空间（Adobe RGB / sRGB / P3），绝不误拉成 PQ。
                if (!hasGainMapMeta) {
                    val srcCs = srcInfo.colorSpace
                    val wantPq = info?.transfer == ColorInfo.Transfer.PQ &&
                        Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
                        !isHdrSpace(srcCs)
                    if (wantPq) {
                        val pq = runCatching { ColorSpace.get(ColorSpace.Named.BT2020_PQ) }.getOrNull()
                        if (pq != null) runCatching { decoder.setTargetColorSpace(pq) }
                    } else if (srcCs != null) {
                        runCatching { decoder.setTargetColorSpace(srcCs) }
                    }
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
        }.onFailure { e ->
            Log.w(TAG, "ImageDecoder failed name=${photo.displayName}: ${e::class.java.simpleName}: ${e.message}")
        }.getOrNull()
    }

    /**
     * 解码普通位图（JPEG/PNG/HEIF/AVIF/WebP…）。
     *
     * - API 34+ 的增益图 AVIF：优先走系统 ImageDecoder（保留原生 Bitmap.gainmap），失败回退 libavif
     * - 其余 AVIF：优先走自带 libavif（F16 -> 1010102 -> DEFAULT），失败回退系统 ImageDecoder
     * - JPEG/PNG/HEIF 等：走 ImageDecoder，增益图不强改 targetColorSpace，SDR 不误转 PQ
     */
    suspend fun decode(context: Context, photo: Photo): Decoded? =
        withContext(Dispatchers.IO) {
            GlassPerformance.withHeavyDecode {
                val t0 = android.os.SystemClock.elapsedRealtime()
                val file = PhotoSource.fileOf(context, photo)
                    ?: PhotoSource.materialize(context, photo)
                val ext = photo.displayName.substringAfterLast('.', "").lowercase()

                // 文件级颜色信息（检测不到就是 null，不猜）
                val info = file?.let { ColorInfo.detect(it, photo.displayName) }
                val isHdrMeta = info?.hdr == true
                val hasGainMapMeta = info?.gainMap == true

                val raw: Bitmap?
                val pathLabel: String

                if (ext == "avif" && file != null && file.exists()) {
                    // 实测 avif-coder 3.0.2 原生支持保留 Gainmap（Bitmap.hasGainmap() == true），
                    // 且避免了三星等机型系统 ImageDecoder 对 10bit/gainmap AVIF 报 invalid input。
                    val libBmp = AvifDecoder.decodeScaled(file, 2160, preferHdr = isHdrMeta)
                    if (libBmp != null) {
                        raw = libBmp
                        pathLabel = "libavif"
                    } else {
                        Log.w(TAG, "libavif failed, falling back to sys ImageDecoder: ${photo.displayName}")
                        raw = decodeViaImageDecoder(context, photo, file, info, hasGainMapMeta)
                        pathLabel = "sys-avif-fb"
                    }
                } else {
                    raw = decodeViaImageDecoder(context, photo, file, info, hasGainMapMeta)
                    pathLabel = "sys"
                }

                if (raw == null) {
                    Log.w(TAG, "decode returned null name=${photo.displayName}")
                    return@withHeavyDecode null
                }

                val kind = classify(raw, info)
                val bmpHasGm = hasGainmapCompat(raw)
                val elapsed = android.os.SystemClock.elapsedRealtime() - t0
                Log.i(
                    TAG,
                    "decode[$pathLabel] name=${photo.displayName} ms=$elapsed kind=$kind gamut=${info?.gamutText()} " +
                        "transfer=${info?.transferText()} depth=${info?.depthText()} hdr=${info?.hdr} " +
                        "gainMap=$hasGainMapMeta src=${info?.source} size=${raw.width}x${raw.height} " +
                        "bmpConfig=${raw.config} bmpCs=${raw.colorSpace?.name} bmpHasGainmap=$bmpHasGm " +
                        "liveBlur=${GlassPerformance.allowLiveBackdrop}",
                )

                // 显示端是 SDR 屏且图片是不带 Gainmap 的 PQ/HLG HDR 图：
                // 主动做亮度保持型色调映射到 sRGB（中灰准确不发灰，高光滚降不裁切）
                // 显示端是 HDR 屏或带 Gainmap：原样保留，交由系统 HDR 管线绘制
                val target = ScreenGamut.target(context)
                val converted = when {
                    kind == Kind.HDR && !target.hdrCapable && !bmpHasGm -> {
                        Log.i(TAG, "toneMapping HDR->SDR for SDR display name=${photo.displayName}")
                        val mapped = com.yingce.gallery.format.HdrToneMapper.toneMapBitmapToSdr(raw, info)
                        if (mapped !== raw) runCatching { raw.recycle() }
                        mapped
                    }
                    kind == Kind.HDR || bmpHasGm -> raw
                    else -> ScreenGamut.convertIfNarrower(raw, target.colorSpace)
                }
                Decoded(converted, kind)
            }
        }
}

/**
 * HDR / 广色域查看器：
 * 仅在 [isCurrentPage] 为 true 时切窗口色彩模式与亮度，避免 HorizontalPager 预加载的相邻页覆盖当前页状态。
 * 退出查看器时由 ViewerScreen 统一恢复 SDR 与系统亮度。
 */
@Composable
fun HdrImageViewerPage(
    photo: Photo,
    isCurrentPage: Boolean = true,
    onLoaded: (Int, Int) -> Unit = { _, _ -> },
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    var bitmap by remember(photo.id) { mutableStateOf<Bitmap?>(null) }
    var decodedKind by remember(photo.id) { mutableStateOf<HdrDisplay.Kind?>(null) }
    var note by remember(photo.id) { mutableStateOf("正在解码…") }
    var badge by remember(photo.id) { mutableStateOf("") }

    LaunchedEffect(photo.id) {
        val decoded = HdrDisplay.decode(context, photo)
        bitmap = decoded?.bitmap
        decodedKind = decoded?.kind
        note = if (decoded == null) "无法解码该图片（格式可能不受支持）" else ""
        decoded?.let {
            badge = HdrDisplay.badgeOf(it.kind)
            onLoaded(it.bitmap.width, it.bitmap.height)
        }
    }

    LaunchedEffect(isCurrentPage, decodedKind) {
        val kind = decodedKind
        if (isCurrentPage && kind != null) {
            (context as? Activity)?.let { a ->
                HdrDisplay.applyWindowHdrState(a, kind)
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
                ViewerColorBadge(
                    badge = badge,
                    isHdr = decodedKind == HdrDisplay.Kind.HDR,
                    modifier = Modifier.align(Alignment.TopEnd),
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
