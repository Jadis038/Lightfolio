package com.yingce.gallery.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.unit.sp
import com.yingce.gallery.format.ColorInfo
import com.yingce.gallery.format.HdrToneMapper
import com.yingce.gallery.hdr.VideoHdrProbe
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap

private data class VideoThumbResult(val bitmap: Bitmap, val isHdr: Boolean)

private val videoThumbCache = ConcurrentHashMap<String, VideoThumbResult>()

/**
 * 视频封面：用 MediaMetadataRetriever 按缩放尺寸抽帧，
 * 若为 HDR（PQ/HLG/Dolby Vision）则经 HdrToneMapper 色调映射为自然亮度的 sRGB ARGB_8888 后落盘缓存，
 * 并在缩略图右上角标注紧凑 HDR 角标。
 */
@Composable
fun VideoThumbnail(model: Any, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    var result by remember(model) { mutableStateOf<VideoThumbResult?>(null) }
    var failed by remember(model) { mutableStateOf(false) }

    LaunchedEffect(model) {
        result = null
        failed = false
        val loaded = withContext(Dispatchers.IO) { runCatching { extractVideoThumb(context, model) }.getOrNull() }
        if (loaded == null) failed = true else result = loaded
    }

    Box(modifier = modifier.background(Color(0xFF202124))) {
        val r = result
        if (r != null) {
            Image(
                bitmap = r.bitmap.asImageBitmap(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else if (failed) {
            Text(
                text = "无封面",
                style = MaterialTheme.typography.labelSmall,
                color = Color(0xFF9AA0A6),
                modifier = Modifier.align(Alignment.Center),
            )
        }

        // 播放角标
        Box(
            modifier = Modifier
                .align(Alignment.Center)
                .background(Color.Black.copy(alpha = 0.45f), CircleShape)
                .padding(6.dp),
        ) {
            Text("▶", color = Color.White, style = MaterialTheme.typography.labelMedium)
        }

        // 右上角紧凑 HDR 徽标
        if (r?.isHdr == true) {
            Text(
                text = "HDR",
                color = Color(0xFFFFC14D),
                fontSize = 9.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(4.dp)
                    .background(Color.Black.copy(alpha = 0.62f), RoundedCornerShape(4.dp))
                    .border(0.6.dp, Color(0xFFFFC14D).copy(alpha = 0.7f), RoundedCornerShape(4.dp))
                    .padding(horizontal = 4.dp, vertical = 1.dp),
            )
        }
    }
}

private fun localFileOf(model: Any): File? = when (model) {
    is File -> model.takeIf { it.exists() }
    is String -> File(model).takeIf { it.exists() }
    is Uri -> if (model.scheme == "file") model.path?.let { File(it) }?.takeIf { it.exists() } else null
    else -> null
}

private fun videoCacheFile(context: Context, file: File, isHdr: Boolean): File {
    val dir = File(context.cacheDir, "thumbcache").apply { mkdirs() }
    val key = (file.absolutePath + "|" + file.length() + "|" + file.lastModified() + "|vid_v1").hashCode().toString(16)
    return File(dir, if (isHdr) "${key}.vhdr.png" else "${key}.vsdr.png")
}

private fun loadVideoCache(context: Context, file: File): VideoThumbResult? {
    val hdrFile = videoCacheFile(context, file, true)
    if (hdrFile.exists()) {
        val bmp = runCatching { BitmapFactory.decodeFile(hdrFile.absolutePath) }.getOrNull()
        if (bmp != null) return VideoThumbResult(bmp, isHdr = true)
    }
    val sdrFile = videoCacheFile(context, file, false)
    if (sdrFile.exists()) {
        val bmp = runCatching { BitmapFactory.decodeFile(sdrFile.absolutePath) }.getOrNull()
        if (bmp != null) return VideoThumbResult(bmp, isHdr = false)
    }
    return null
}

private fun saveVideoCache(context: Context, file: File, result: VideoThumbResult) {
    val dst = videoCacheFile(context, file, result.isHdr)
    runCatching {
        val toSave = if (result.bitmap.config == Bitmap.Config.ARGB_8888) {
            result.bitmap
        } else {
            HdrToneMapper.toneMapBitmapToSdr(result.bitmap)
        }
        dst.outputStream().use { out -> toSave.compress(Bitmap.CompressFormat.PNG, 95, out) }
        if (toSave !== result.bitmap) runCatching { toSave.recycle() }
    }
}

private fun extractVideoThumb(context: Context, model: Any): VideoThumbResult? {
    val localFile = localFileOf(model)
    val memKey = localFile?.let { "${it.absolutePath}|${it.length()}|${it.lastModified()}" }
    if (memKey != null) {
        videoThumbCache[memKey]?.let { return it }
        localFile.let { f ->
            loadVideoCache(context, f)?.let {
                videoThumbCache[memKey] = it
                return it
            }
        }
    }

    val probe = localFile?.let { VideoHdrProbe.probe(it) }
    val retriever = MediaMetadataRetriever()
    return try {
        when (model) {
            is Uri -> retriever.setDataSource(context, model)
            is File -> retriever.setDataSource(model.absolutePath)
            is String -> retriever.setDataSource(model)
            else -> return null
        }

        val mmrTransfer = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_COLOR_TRANSFER)?.toIntOrNull()
        val isPq = mmrTransfer == MediaFormat.COLOR_TRANSFER_ST2084 || probe?.isPq == true
        val isHlg = mmrTransfer == MediaFormat.COLOR_TRANSFER_HLG || probe?.isHlg == true
        val isHdrMeta = isPq || isHlg || probe?.isDolbyVision == true

        // 优先取 1s 处的缩放帧（避免黑场首帧并控制内存）
        val raw = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                retriever.getScaledFrameAtTime(1_000_000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 480, 480)
                    ?: retriever.getScaledFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 480, 480)
            } else {
                retriever.getFrameAtTime(1_000_000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            }
        }.getOrNull() ?: retriever.getFrameAtTime() ?: return null

        val rawCfg = raw.config
        val rawCs = raw.colorSpace?.name
        val csName = rawCs?.lowercase().orEmpty()
        val frameLooksHdr = rawCfg != Bitmap.Config.ARGB_8888 ||
            csName.contains("pq") || csName.contains("hlg") || csName.contains("2084") || csName.contains("2100")
        val isHdr = isHdrMeta || frameLooksHdr

        val colorInfo = if (isHdr) {
            val transfer = when {
                isPq -> ColorInfo.Transfer.PQ
                isHlg -> ColorInfo.Transfer.HLG
                csName.contains("hlg") -> ColorInfo.Transfer.HLG
                csName.contains("pq") || csName.contains("2084") -> ColorInfo.Transfer.PQ
                else -> ColorInfo.Transfer.HLG
            }
            val primaries = when {
                probe?.primaries == VideoHdrProbe.PRIMARIES_BT2020 -> ColorInfo.Primaries.BT2020
                probe?.primaries == VideoHdrProbe.PRIMARIES_DISPLAY_P3 -> ColorInfo.Primaries.DISPLAY_P3
                probe?.primaries == VideoHdrProbe.PRIMARIES_BT709 -> ColorInfo.Primaries.BT709
                csName.contains("2020") -> ColorInfo.Primaries.BT2020
                csName.contains("p3") -> ColorInfo.Primaries.DISPLAY_P3
                else -> ColorInfo.Primaries.BT2020
            }
            ColorInfo.Info(primaries = primaries, transfer = transfer, bitsPerChannel = 10, source = "video")
        } else null

        val finalBmp = if (frameLooksHdr) {
            // 仅当抽出来的帧本身仍带 PQ/HLG 或非 ARGB_8888 时做色调映射；
            // 若系统 MediaMetadataRetriever 已经把 HDR 视频帧内部映射成 sRGB ARGB_8888，则不要二次映射以免过曝！
            HdrToneMapper.toneMapBitmapToSdr(raw, colorInfo).also {
                if (it !== raw) runCatching { raw.recycle() }
            }
        } else {
            raw
        }

        val out = VideoThumbResult(finalBmp, isHdr = isHdr)
        if (localFile != null && memKey != null) {
            videoThumbCache[memKey] = out
            saveVideoCache(context, localFile, out)
        }
        Log.i(
            "YingCeThumb",
            "VID name=${localFile?.name ?: model} hdr=$isHdr mapped=$frameLooksHdr " +
                "mmrTransfer=$mmrTransfer probe=${VideoHdrProbe.protocolLabel(probe)} " +
                "rawCfg=$rawCfg rawCs=$rawCs out=${finalBmp.width}x${finalBmp.height}",
        )
        out
    } catch (e: Throwable) {
        Log.w("YingCeThumb", "VID thumb failed model=$model: ${e::class.java.simpleName}: ${e.message}")
        null
    } finally {
        runCatching { retriever.release() }
    }
}
