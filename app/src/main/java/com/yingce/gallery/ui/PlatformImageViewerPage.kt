package com.yingce.gallery.ui

import android.graphics.Bitmap
import android.graphics.ImageDecoder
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.yingce.gallery.data.Photo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 平台 ImageDecoder 查看页（JXL / EXR 这类 Coil 认不出的格式）。
 *
 * 部分厂商 ROM（如 ColorOS）在系统解码器里加了 JPEG XL 支持，这时能直接显示；
 * 没有支持的系统会明确提示，而不是黑屏无反应。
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
                    is java.io.File -> ImageDecoder.createSource(m)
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

/** OpenEXR 查看页：tinyexr 解码 + ACES 色调映射。 */
@Composable
fun ExrViewerPage(photo: Photo, onLoaded: (Int, Int) -> Unit = { _, _ -> }, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    var bitmap by remember(photo.id) { mutableStateOf<Bitmap?>(null) }
    var note by remember(photo.id) { mutableStateOf("正在解码 EXR…") }

    LaunchedEffect(photo.id) {
        val result = withContext(Dispatchers.IO) {
            val file = PhotoSource.materialize(context, photo)
            if (file == null) null
            else {
                // 按文件里的色度坐标做原色转换，避免 EXR 偏色
                val info = com.yingce.gallery.format.ColorInfo.detect(file, photo.displayName)
                com.yingce.gallery.format.ExrDecoder.decodeScaled(file, 2560, info?.primaries)
            }
        }
        bitmap = result
        note = if (result == null) "无法解码该 EXR（可能使用了不支持的压缩方式）" else ""
        result?.let { onLoaded(it.width, it.height) }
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
/** JPEG XL 查看页：jxl-coder（libjxl）+ 按屏宽降采样。 */
@Composable
fun JxlViewerPage(photo: Photo, onLoaded: (Int, Int) -> Unit = { _, _ -> }, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    var bitmap by remember(photo.id) { mutableStateOf<Bitmap?>(null) }
    var note by remember(photo.id) { mutableStateOf("正在解码 JPEG XL…") }

    val screenWidth = androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp

    LaunchedEffect(photo.id) {
        val result = withContext(Dispatchers.IO) {
            val file = PhotoSource.materialize(context, photo) ?: return@withContext null
            // 用屏幕宽度的 3 倍解码（上限 4096），否则 JXL 看起来会糊
            val target = (screenWidth * 3).coerceIn(1080, 4096)
            com.yingce.gallery.format.JxlDecoder.decodeScaled(file, target)
        }
        bitmap = result
        note = if (result == null) "无法解码该 JXL 文件" else ""
        result?.let { bmp ->
            onLoaded(bmp.width, bmp.height)
            // HDR JXL：按真实色彩空间 / 元数据切窗口模式并提亮
            val info = withContext(Dispatchers.IO) {
                PhotoSource.materialize(context, photo)?.let { f ->
                    com.yingce.gallery.format.ColorInfo.detect(f, photo.displayName)
                }
            }
            val kind = HdrDisplay.classify(bmp, info)
            (context as? android.app.Activity)?.let { a ->
                HdrDisplay.applyWindowColorMode(a, kind)
                if (kind == HdrDisplay.Kind.HDR) ScreenCapability.boostBrightness(a)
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
        } else {
            Text(note, color = Color.White, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(24.dp))
        }
    }
}