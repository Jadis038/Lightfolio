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
import coil3.compose.AsyncImage
import coil3.request.crossfade
import com.yingce.gallery.format.TiffDecoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

/**
 * 缩略图。
 *
 * Coil/BitmapFactory 认不出的格式（TIFF、JXL、EXR）走这里：
 *  - TIFF：用内置 TiffDecoder 解到 360px 宽（带内存缓存）
 *  - JXL / EXR：先试平台的 ImageDecoder（部分厂商 ROM 支持 JXL），失败则显示格式标签
 *
 * 其余格式仍然交给 Coil（它已经有内存/磁盘缓存）。
 */
@Composable
fun SmartThumbnail(
    model: Any,
    displayName: String,
    modifier: Modifier = Modifier,
) {
    val ext = displayName.substringAfterLast('.', "").lowercase()
    when {
        com.yingce.gallery.data.MediaTypes.isVideoByName(displayName) -> Unit
        ext in RAW_EXTS -> RawThumb(model, displayName, modifier)
        ext == "tif" || ext == "tiff" -> TiffThumb(model, modifier)
        ext == "exr" -> ExrThumb(model, displayName, modifier)
        ext == "jxl" -> JxlThumb(model, displayName, modifier)
        else -> AsyncImage(
            model = coil3.request.ImageRequest.Builder(LocalContext.current)
                .data(model)
                .size(360)
                .crossfade(false)
                .build(),
            contentDescription = displayName,
            contentScale = ContentScale.Crop,
            modifier = modifier,
        )
    }
}

private val RAW_EXTS = setOf(
    "dng", "cr2", "cr3", "nef", "arw", "raf", "orf", "rw2", "pef", "srw",
    "x3f", "3fr", "mos", "mef", "dcr", "mrw", "erf", "sr2", "srf", "raw", "nrw",
)

private val tiffCache = ConcurrentHashMap<String, Bitmap>()

/** 缩略图磁盘缓存：解码一次后落盘，滚动时直接读图（JXL/EXR 解码要几秒，缓存很关键）。 */
private fun thumbCacheFile(context: android.content.Context, file: java.io.File, ext: String): java.io.File? {
    val dir = java.io.File(context.cacheDir, "thumbcache").apply { mkdirs() }
    val key = (file.absolutePath + "|" + file.length() + "|" + file.lastModified() + "|" + ext).hashCode().toString(16)
    return java.io.File(dir, key + ".png")
}

private fun loadCachedThumb(context: android.content.Context, file: java.io.File, ext: String): Bitmap? {
    val cache = thumbCacheFile(context, file, ext) ?: return null
    if (!cache.exists()) return null
    return runCatching { android.graphics.BitmapFactory.decodeFile(cache.absolutePath) }.getOrNull()
}

private fun saveCachedThumb(context: android.content.Context, file: java.io.File, ext: String, bmp: Bitmap) {
    val cache = thumbCacheFile(context, file, ext) ?: return
    runCatching {
        cache.outputStream().use { out -> bmp.compress(Bitmap.CompressFormat.PNG, 100, out) }
    }
}

/**
 * 把缩略图 model 解析成"本地可读文件"。
 * 仅引用模式下 model 是 content Uri，而 EXR/JXL/TIFF 解码器需要真实路径，
 * 所以先落一份到缓存再解。
 */
private fun resolveLocalFile(context: android.content.Context, model: Any): java.io.File? {
    when (model) {
        is java.io.File -> return model.takeIf { it.exists() }
        is String -> return java.io.File(model).takeIf { it.exists() }
        is android.net.Uri -> {
            val dir = java.io.File(context.cacheDir, "thumbtmp").apply { mkdirs() }
            val name = model.lastPathSegment?.replace(Regex("[^A-Za-z0-9._-]"), "_") ?: "img"
            val dst = java.io.File(dir, name)
            val tmp = java.io.File(dir, "$name.part")

            // 期望大小（SAF 文档可查），用来判断已存在的副本是否完整
            val expected = runCatching {
                context.contentResolver.query(model, arrayOf(android.provider.OpenableColumns.SIZE), null, null, null)
                    ?.use { cur -> if (cur.moveToFirst()) cur.getLong(0) else -1L } ?: -1L
            }.getOrDefault(-1L)

            val extOfName = name.substringAfterLast('.', "")
            fun complete(f: java.io.File): Boolean {
                if (!f.exists() || f.length() <= 0) return false
                if (expected > 0 && f.length() != expected) return false
                return looksLikeFormat(f, extOfName)
            }

            if (complete(dst)) return dst
            if (dst.exists()) dst.delete()

            // 先写 .part，完整后再改名：中断不会留下被误认为是有效缓存的残文件
            val ok = runCatching {
                if (tmp.exists()) tmp.delete()
                context.contentResolver.openInputStream(model)?.use { input ->
                    tmp.outputStream().use { out -> input.copyTo(out, 256 * 1024) }
                }
                complete(tmp) && tmp.renameTo(dst)
            }.getOrDefault(false)


            if (!ok) {
                tmp.delete()
                if (dst.exists() && !complete(dst)) dst.delete()
            }
            return if (ok) dst else null
        }
        else -> return null
    }
}
/**
 * 用文件头判断"这份缓存副本是否真的完整"。
 * 之前只判断 length>0，导致中断留下的 4KB 残文件被当成有效缓存，RAW/JXL 永远解不开。
 */
private fun looksLikeFormat(file: java.io.File, ext: String): Boolean {
    if (!file.exists() || file.length() < 8) return false
    val head = ByteArray(12)
    val read = runCatching {
        java.io.RandomAccessFile(file, "r").use { raf -> raf.read(head, 0, minOf(12, file.length().toInt())) }
    }.getOrDefault(0)
    if (read < 4) return false
    fun b(i: Int) = head[i].toInt() and 0xFF
    return when (ext.lowercase()) {
        // TIFF 系（NEF/CR2/DNG/TIF/ARW/ORF/RW2...）
        "tif", "tiff", "nef", "cr2", "dng", "arw", "raf", "orf", "rw2", "pef", "srw", "x3f", "raw" ->
            (b(0) == 0x49 && b(1) == 0x49 && b(2) == 0x2A) || (b(0) == 0x4D && b(1) == 0x4D && b(2) == 0x00)
        // JPEG XL：裸码流 0xFF 0x0A，或容器盒 "JXL "
        "jxl" -> (b(0) == 0xFF && b(1) == 0x0A) || (b(4) == 0x4A && b(5) == 0x58 && b(6) == 0x4C && b(7) == 0x20)
        // OpenEXR：0x76 0x2F 0x31 0x01
        "exr" -> (b(0) == 0x76 && b(1) == 0x2F && b(2) == 0x31 && b(3) == 0x01)
        else -> true
    }
}

private val rawCache = ConcurrentHashMap<String, Bitmap>()

/** RAW 缩略图：取内嵌预览并按 flip 纠正方向（列表面里也要正着显示）。 */
@Composable
private fun RawThumb(model: Any, displayName: String, modifier: Modifier) {
    val context = LocalContext.current
    var bmp by remember(model) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(model) {
        bmp = withContext(Dispatchers.IO) {
            val file = resolveLocalFile(context, model)
            if (file == null) {
                android.util.Log.w("YingCeThumb", "RAW: cannot resolve local file for $model")
                return@withContext null
            }
            val key = file.absolutePath
            rawCache[key]?.let { return@withContext it }
            val raw = com.yingce.gallery.raw.RawImage.open(key)
            if (raw == null) {
                android.util.Log.w("YingCeThumb", "RAW: RawImage.open returned null for $key (exists=${file.exists()} len=${file.length()})")
                return@withContext null
            }
            mine@ runCatching {
                raw.use { r ->
                    val bytes = r.thumbnail() ?: return@use null
                    // 内嵌预览可能是整幅大图（8256×5504 约 182MB），先按 inSampleSize 降采样再解
                    val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                    var sample = 1
                    val longestSide = maxOf(bounds.outWidth, bounds.outHeight)
                    while (longestSide / sample > 720) sample *= 2
                    val opts = android.graphics.BitmapFactory.Options().apply {
                        inSampleSize = sample
                        inPreferredConfig = Bitmap.Config.ARGB_8888
                    }
                    val decoded = android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
                        ?: return@use null
                    val oriented = com.yingce.gallery.raw.RawOrientation.applyToBitmap(decoded, r.flip)
                    val longest = maxOf(oriented.width, oriented.height)
                    val scaled = if (longest > 360) {
                        val s = 360.0 / longest
                        android.graphics.Bitmap.createScaledBitmap(
                            oriented,
                            (oriented.width * s).toInt().coerceAtLeast(1),
                            (oriented.height * s).toInt().coerceAtLeast(1),
                            true,
                        )
                    } else oriented
                    rawCache[key] = scaled
                    scaled
                }
            }.onFailure { e -> android.util.Log.w("YingCeThumb", "RAW thumb failed: ${key} -> ${e::class.java.simpleName}: ${e.message}") }.getOrNull()
        }
    }
    Box(modifier.background(Color(0xFF202124))) {
        val image = bmp
        if (image != null) {
            Image(
                bitmap = image.asImageBitmap(),
                contentDescription = displayName,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Text("RAW", color = Color(0xFF9AA0A6), style = MaterialTheme.typography.labelSmall, modifier = Modifier.align(Alignment.Center))
        }
    }
}

@Composable
private fun TiffThumb(model: Any, modifier: Modifier) {
    val context = LocalContext.current
    var bmp by remember(model) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(model) {
        bmp = withContext(Dispatchers.IO) {
            val file = resolveLocalFile(context, model) ?: return@withContext null
            val key = file.absolutePath
            tiffCache[key]?.let { return@withContext it }
            TiffDecoder.decodeScaled(file, 360)?.also { b -> tiffCache[key] = b }
        }
    }
    Box(modifier.background(Color(0xFF202124))) {
        val image = bmp
        if (image != null) {
            Image(
                bitmap = image.asImageBitmap(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Text(
                "TIFF",
                color = Color(0xFF9AA0A6),
                style = MaterialTheme.typography.labelSmall,
                modifier = Modifier.align(Alignment.Center),
            )
        }
    }
}

/** JXL 缩略图：用 jxl-coder（libjxl）解到 360px。 */
@Composable
private fun JxlThumb(model: Any, displayName: String, modifier: Modifier) {
    val context = LocalContext.current
    var bmp by remember(model) { mutableStateOf<Bitmap?>(null) }
    var failed by remember(model) { mutableStateOf(false) }
    LaunchedEffect(model) {
        bmp = withContext(Dispatchers.IO) {
            val usable = resolveLocalFile(context, model) ?: return@withContext null
            loadCachedThumb(context, usable, "jxl")?.let { return@withContext it }
            com.yingce.gallery.format.JxlDecoder.decodeScaled(usable, 360)?.also { saveCachedThumb(context, usable, "jxl", it) }
        }
        if (bmp == null) failed = true
    }
    Box(modifier.background(Color(0xFF202124))) {
        val image = bmp
        if (image != null) {
            Image(bitmap = image.asImageBitmap(), contentDescription = displayName, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        } else if (failed) {
            Text("JXL", color = Color(0xFF9AA0A6), style = MaterialTheme.typography.labelSmall, modifier = Modifier.align(Alignment.Center))
        }
    }
}

/** EXR 缩略图：用 tinyexr 原生库解到 360px。 */
@Composable
private fun ExrThumb(model: Any, displayName: String, modifier: Modifier) {
    val context = LocalContext.current
    var bmp by remember(model) { mutableStateOf<Bitmap?>(null) }
    var failed by remember(model) { mutableStateOf(false) }
    LaunchedEffect(model) {
        bmp = withContext(Dispatchers.IO) {
            val usable = resolveLocalFile(context, model) ?: return@withContext null
            loadCachedThumb(context, usable, "exr")?.let { return@withContext it }
            com.yingce.gallery.format.ExrDecoder.decodeScaled(usable, 360)?.also { saveCachedThumb(context, usable, "exr", it) }
        }
        if (bmp == null) failed = true
    }
    Box(modifier.background(Color(0xFF202124))) {
        val image = bmp
        if (image != null) {
            Image(
                bitmap = image.asImageBitmap(),
                contentDescription = displayName,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else if (failed) {
            Text("EXR", color = Color(0xFF9AA0A6), style = MaterialTheme.typography.labelSmall, modifier = Modifier.align(Alignment.Center))
        }
    }
}

@Composable
private fun PlatformThumb(model: Any, displayName: String, modifier: Modifier) {
    val context = LocalContext.current
    var bmp by remember(model) { mutableStateOf<Bitmap?>(null) }
    var failed by remember(model) { mutableStateOf(false) }
    LaunchedEffect(model) {
        bmp = withContext(Dispatchers.IO) {
            runCatching {
                val source = when (model) {
                    is java.io.File -> ImageDecoder.createSource(model)
                    is android.net.Uri -> ImageDecoder.createSource(context.contentResolver, model)
                    else -> return@withContext null
                }
                ImageDecoder.decodeBitmap(source) { d, info, _ ->
                    val longest = maxOf(info.size.width, info.size.height)
                    if (longest > 360) {
                        val s = 360.0 / longest
                        d.setTargetSize((info.size.width * s).toInt(), (info.size.height * s).toInt())
                    }
                    d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                }
            }.getOrNull()
        }
        if (bmp == null) failed = true
    }
    Box(modifier.background(Color(0xFF202124))) {
        val image = bmp
        if (image != null) {
            Image(
                bitmap = image.asImageBitmap(),
                contentDescription = displayName,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else if (failed) {
            Text(
                displayName.substringAfterLast('.', "?").uppercase(),
                color = Color(0xFF9AA0A6),
                style = MaterialTheme.typography.labelSmall,
                modifier = Modifier.align(Alignment.Center).padding(4.dp),
            )
        }
    }
}
