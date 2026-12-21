package com.yingce.gallery.ui

import android.app.Activity
import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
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
import androidx.compose.ui.unit.dp
import com.yingce.gallery.data.Photo
import com.yingce.gallery.format.TiffDecoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * TIFF 查看页：支持未压缩 / LZW / PackBits / Deflate（含 Predictor=2）。
 * HDR 屏看 16bit PQ/HLG TIFF 直通 `BT2020_PQ` `RGBA_F16`，SDR 屏做亮度保持型色调映射。
 */
@Composable
fun TiffViewerPage(
    photo: Photo,
    isCurrentPage: Boolean = true,
    onLoaded: (Int, Int) -> Unit = { _, _ -> },
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    var bitmap by remember(photo.id) { mutableStateOf<Bitmap?>(null) }
    var decodedKind by remember(photo.id) { mutableStateOf<HdrDisplay.Kind?>(null) }
    var note by remember(photo.id) { mutableStateOf("正在解码 TIFF…") }

    val widthDp = LocalConfiguration.current.screenWidthDp
    val density = LocalDensity.current
    val targetPx = with(density) { widthDp.dp.roundToPx() }.coerceIn(1080, 2560)

    LaunchedEffect(photo.id) {
        val result = withContext(Dispatchers.IO) {
            GlassPerformance.withHeavyDecode {
                val t0 = android.os.SystemClock.elapsedRealtime()
                val file = PhotoSource.materialize(context, photo)
                    ?: return@withHeavyDecode null
                val target = ScreenGamut.target(context)
                val decoded = TiffDecoder.decodeScaledTiff(file, targetPx, preferHdr = target.hdrCapable)
                    ?: return@withHeavyDecode null
                val kind = when {
                    decoded.isHdr -> HdrDisplay.Kind.HDR
                    decoded.isWideGamut -> HdrDisplay.Kind.WIDE_GAMUT
                    else -> HdrDisplay.Kind.SDR
                }
                val elapsed = android.os.SystemClock.elapsedRealtime() - t0
                android.util.Log.i(
                    "YingCePerf",
                    "TIFF decode name=${photo.displayName} ms=$elapsed kind=$kind " +
                        "out=${decoded.bitmap.width}x${decoded.bitmap.height} liveBlur=${GlassPerformance.allowLiveBackdrop}",
                )
                decoded.bitmap to kind
            }
        }
        bitmap = result?.first
        decodedKind = result?.second
        note = if (result == null) {
            "TIFF 解码器不支持该文件的布局（支持未压缩/LZW/PackBits/Deflate，Chunky RGB 或灰度）"
        } else ""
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
            Text(
                text = note,
                color = Color.White,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(24.dp),
            )
        }
    }
}
