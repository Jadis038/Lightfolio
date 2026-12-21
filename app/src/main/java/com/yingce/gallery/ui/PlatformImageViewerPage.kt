package com.yingce.gallery.ui

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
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
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.yingce.gallery.data.Photo
import com.yingce.gallery.format.ColorInfo
import com.yingce.gallery.format.ExrDecoder
import com.yingce.gallery.format.HdrToneMapper
import com.yingce.gallery.format.JxlDecoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 平台 ImageDecoder 查看页（兜底）。
 */
@Composable
fun PlatformImageViewerPage(photo: Photo, onLoaded: (Int, Int) -> Unit = { _, _ -> }, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    var bitmap by remember(photo.id) { mutableStateOf<Bitmap?>(null) }
    var note by remember(photo.id) { mutableStateOf("正在解码 ${photo.displayName.substringAfterLast('.')}…") }

    LaunchedEffect(photo.id) {
        val result = withContext(Dispatchers.IO) {
            runCatching {
                val source = when (val m = PhotoSource.model(context, photo)) {
                    is File -> ImageDecoder.createSource(m)
                    is android.net.Uri -> ImageDecoder.createSource(context.contentResolver, m)
                    else -> return@withContext null to "无法定位文件"
                }
                ImageDecoder.decodeBitmap(source) { d, _, _ ->
                    d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                }
            }.fold(
                onSuccess = { bmp -> bmp to "平台解码成功" },
                onFailure = { t ->
                    null to "本机系统解码器不支持该格式（${t.javaClass.simpleName}）"
                },
            )
        }
        bitmap = result.first
        note = result.second
        result.first?.let { onLoaded(it.width, it.height) }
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
        } else {
            Text(note, color = Color.White, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(24.dp))
        }
    }
}

/**
 * OpenEXR 查看页：
 * - HDR 屏且图像含 >1.15 高光能量 → `BT2020_PQ` `RGBA_F16` 直通显示，并切窗口 HDR 模式
 * - SDR 屏 / SDR EXR → 亮度保持型软肩色调映射，不发灰、不硬裁切
 */
@Composable
fun ExrViewerPage(
    photo: Photo,
    isCurrentPage: Boolean = true,
    onLoaded: (Int, Int) -> Unit = { _, _ -> },
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    var bitmap by remember(photo.id) { mutableStateOf<Bitmap?>(null) }
    var decodedKind by remember(photo.id) { mutableStateOf<HdrDisplay.Kind?>(null) }
    var note by remember(photo.id) { mutableStateOf("正在解码 EXR…") }

    LaunchedEffect(photo.id) {
        val result = withContext(Dispatchers.IO) {
            GlassPerformance.withHeavyDecode {
                val t0 = android.os.SystemClock.elapsedRealtime()
                val file = PhotoSource.materialize(context, photo) ?: return@withHeavyDecode null
                val info = ColorInfo.detect(file, photo.displayName)
                val target = ScreenGamut.target(context)
                val decoded = ExrDecoder.decodeScaledExr(file, 2560, info?.primaries, preferHdr = target.hdrCapable)
                    ?: return@withHeavyDecode null
                val kind = when {
                    decoded.isHdr -> HdrDisplay.Kind.HDR
                    info?.primaries != null &&
                        info.primaries != ColorInfo.Primaries.SRGB &&
                        info.primaries != ColorInfo.Primaries.BT709 -> HdrDisplay.Kind.WIDE_GAMUT
                    else -> HdrDisplay.Kind.SDR
                }
                val elapsed = android.os.SystemClock.elapsedRealtime() - t0
                android.util.Log.i(
                    "YingCePerf",
                    "EXR decode name=${photo.displayName} ms=$elapsed kind=$kind " +
                        "out=${decoded.bitmap.width}x${decoded.bitmap.height} liveBlur=${GlassPerformance.allowLiveBackdrop}",
                )
                decoded.bitmap to kind
            }
        }
        bitmap = result?.first
        decodedKind = result?.second
        note = if (result == null) "无法解码该 EXR（可能使用了不支持的压缩方式）" else ""
        result?.first?.let { onLoaded(it.width, it.height) }
    }

    LaunchedEffect(isCurrentPage, decodedKind) {
        val kind = decodedKind
        if (isCurrentPage && kind != null) {
            (context as? Activity)?.let { HdrDisplay.applyWindowHdrState(it, kind) }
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
            val badge = decodedKind?.let { HdrDisplay.badgeOf(it) }.orEmpty()
            if (badge.isNotEmpty()) {
                ViewerColorBadge(badge = badge, isHdr = decodedKind == HdrDisplay.Kind.HDR, modifier = Modifier.align(Alignment.TopEnd))
            }
        } else {
            Text(note, color = Color.White, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(24.dp))
        }
    }
}

/**
 * JPEG XL 查看页：
 * - 先加载缓存缩略图作为即时占位，避免白屏/黑屏干等
 * - 目标分辨率改用真实屏幕像素（`screenWidthDp * density * 2`，2160..3840），解决模糊问题
 * - HDR 屏优先请求 `RGBA_F16` / `RGBA_1010102`；SDR 屏若解出 HDR 则走统一色调映射
 */
@Composable
fun JxlViewerPage(
    photo: Photo,
    isCurrentPage: Boolean = true,
    onLoaded: (Int, Int) -> Unit = { _, _ -> },
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    var bitmap by remember(photo.id) { mutableStateOf<Bitmap?>(null) }
    var decodedKind by remember(photo.id) { mutableStateOf<HdrDisplay.Kind?>(null) }
    var isPlaceholder by remember(photo.id) { mutableStateOf(false) }
    var note by remember(photo.id) { mutableStateOf("正在解码 JPEG XL…") }

    val screenWidthDp = LocalConfiguration.current.screenWidthDp
    val density = LocalDensity.current.density
    val targetPx = (screenWidthDp * density * 2f).toInt().coerceIn(2160, 3840)

    LaunchedEffect(photo.id) {
        // 1) 秒开缓存缩略图占位（如果存在）
        val file = withContext(Dispatchers.IO) { PhotoSource.materialize(context, photo) }
        if (file == null) {
            note = "无法读取该 JXL 文件"
            return@LaunchedEffect
        }
        val cached = withContext(Dispatchers.IO) {
            val key = (file.absolutePath + "|" + file.length() + "|" + file.lastModified() + "|jxl_v3").hashCode().toString(16)
            val cacheFile = File(context.cacheDir, "thumbcache/$key.png")
            if (cacheFile.exists()) runCatching { BitmapFactory.decodeFile(cacheFile.absolutePath) }.getOrNull() else null
        }
        if (cached != null && bitmap == null) {
            bitmap = cached
            isPlaceholder = true
        }

        // 2) 后台高分辨率解码
        val result = withContext(Dispatchers.IO) {
            GlassPerformance.withHeavyDecode {
                val t0 = android.os.SystemClock.elapsedRealtime()
                val screenTarget = ScreenGamut.target(context)
                val raw = JxlDecoder.decodeScaled(file, targetPx, preferHdr = screenTarget.hdrCapable)
                    ?: return@withHeavyDecode null
                val kind = HdrDisplay.classifyBitmap(raw)
                val finalBmp = if (kind == HdrDisplay.Kind.HDR && !screenTarget.hdrCapable) {
                    val mapped = HdrToneMapper.toneMapBitmapToSdr(raw)
                    if (mapped !== raw) runCatching { raw.recycle() }
                    mapped
                } else {
                    raw
                }
                val elapsed = android.os.SystemClock.elapsedRealtime() - t0
                android.util.Log.i(
                    "YingCePerf",
                    "JXL decode name=${photo.displayName} ms=$elapsed kind=$kind " +
                        "out=${finalBmp.width}x${finalBmp.height} liveBlur=${GlassPerformance.allowLiveBackdrop}",
                )
                finalBmp to kind
            }
        }
        if (result != null) {
            bitmap = result.first
            decodedKind = result.second
            isPlaceholder = false
            note = ""
            onLoaded(result.first.width, result.first.height)
        } else if (bitmap == null) {
            note = "无法解码该 JXL 文件"
        }
    }

    LaunchedEffect(isCurrentPage, decodedKind) {
        val kind = decodedKind
        if (isCurrentPage && kind != null) {
            (context as? Activity)?.let { HdrDisplay.applyWindowHdrState(it, kind) }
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
            if (isPlaceholder) {
                Text(
                    text = "高清解码中…",
                    color = Color.White,
                    style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(top = 60.dp, end = 16.dp)
                        .background(Color.Black.copy(alpha = 0.58f), RoundedCornerShape(999.dp))
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                )
            } else {
                val badge = decodedKind?.let { HdrDisplay.badgeOf(it) }.orEmpty()
                if (badge.isNotEmpty()) {
                    ViewerColorBadge(badge = badge, isHdr = decodedKind == HdrDisplay.Kind.HDR, modifier = Modifier.align(Alignment.TopEnd))
                }
            }
        } else {
            Text(note, color = Color.White, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(24.dp))
        }
    }
}

@Composable
internal fun ViewerColorBadge(badge: String, isHdr: Boolean, modifier: Modifier = Modifier) {
    val accent = if (isHdr) Color(0xFFFFC14D) else Color(0xFF6FD3A4)
    YingceGlass.ViewerGlassPill(
        accentBorder = accent,
        modifier = modifier.padding(top = 64.dp, end = 14.dp),
    ) {
        Text(
            text = badge,
            color = accent,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(horizontal = 11.dp, vertical = 5.dp),
        )
    }
}
