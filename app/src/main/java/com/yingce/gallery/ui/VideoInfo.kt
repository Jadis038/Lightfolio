package com.yingce.gallery.ui

import android.content.Context
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import com.yingce.gallery.hdr.VideoHdrProbe
import java.io.File

/**
 * 视频的附加信息（时长/编码/码率/帧率/旋转/色彩/HDR 协议/亮度元数据/音轨等）。
 * 来自 MediaMetadataRetriever + MP4/MOV 容器级 VideoHdrProbe，读不到的就省略，不编造。
 */
object VideoInfo {

    fun load(context: Context, model: Any): List<Pair<String, String>> {
        val localFile = resolveLocalFile(model)
        val probe = localFile?.let { VideoHdrProbe.probe(it) }

        val retriever = MediaMetadataRetriever()
        return try {
            when (model) {
                is Uri -> retriever.setDataSource(context, model)
                is File -> retriever.setDataSource(model.absolutePath)
                is String -> retriever.setDataSource(model)
                else -> return emptyList()
            }
            val out = ArrayList<Pair<String, String>>()
            fun add(label: String, key: Int, format: (String) -> String = { it }) {
                val v = retriever.extractMetadata(key)
                if (!v.isNullOrBlank()) out += label to format(v)
            }

            add("时长", MediaMetadataRetriever.METADATA_KEY_DURATION) { ms ->
                val total = (ms.toLongOrNull() ?: 0L) / 1000
                String.format(java.util.Locale.US, "%d:%02d:%02d", total / 3600, (total % 3600) / 60, total % 60)
            }
            add("容器", MediaMetadataRetriever.METADATA_KEY_MIMETYPE)
            probe?.codecFourCc?.let { cc ->
                out += "视频编码" to codecFourCcName(cc)
            }
            add("分辨率", MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH) { w ->
                val h = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT) ?: "?"
                "$w×$h"
            }
            add("码率", MediaMetadataRetriever.METADATA_KEY_BITRATE) { b ->
                val kbps = (b.toLongOrNull() ?: 0L) / 1000
                if (kbps >= 1000) String.format(java.util.Locale.US, "%.1f Mbps", kbps / 1000.0) else "$kbps kbps"
            }
            add("帧率", MediaMetadataRetriever.METADATA_KEY_CAPTURE_FRAMERATE) { f ->
                val d = f.toDoubleOrNull() ?: 0.0
                if (d > 0) String.format(java.util.Locale.US, "%.2f fps", d) else "未记录"
            }
            add("旋转", MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION) { "$it°" }

            // HDR 协议与容器级元数据
            val mmrTransfer = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_COLOR_TRANSFER)?.toIntOrNull()
            val protocol = when {
                probe != null -> VideoHdrProbe.protocolLabel(probe)
                mmrTransfer == MediaFormat.COLOR_TRANSFER_ST2084 -> "HDR10 (PQ)"
                mmrTransfer == MediaFormat.COLOR_TRANSFER_HLG -> "HLG"
                mmrTransfer != null -> "SDR"
                else -> null
            }
            if (!protocol.isNullOrBlank()) out += "HDR 协议" to protocol

            probe?.dvProfileText()?.let { dvText ->
                val flags = buildList {
                    if (probe.dvBlPresent) add("BL")
                    if (probe.dvElPresent) add("EL")
                    if (probe.dvRpuPresent) add("RPU")
                }.joinToString("+")
                out += "杜比视界配置" to if (flags.isNotEmpty()) "$dvText ($flags)" else dvText
            }
            if (probe != null && (probe.maxCll > 0 || probe.maxFall > 0)) {
                val cll = if (probe.maxCll > 0) "${probe.maxCll}" else "-"
                val fall = if (probe.maxFall > 0) "${probe.maxFall}" else "-"
                out += "MaxCLL / MaxFALL" to "$cll / $fall nits"
            }
            if (probe != null && probe.masteringMaxNits > 0f) {
                val maxStr = VideoHdrProbe.formatNits(probe.masteringMaxNits)
                val minStr = if (probe.masteringMinNits > 0f) VideoHdrProbe.formatNits(probe.masteringMinNits) else ""
                out += "母版峰值亮度" to if (minStr.isNotEmpty()) "$maxStr（暗部 $minStr）" else maxStr
            }

            // 色彩标准 / 传递 / 范围（映射为人类可读名称）
            add("色彩标准", MediaMetadataRetriever.METADATA_KEY_COLOR_STANDARD) { raw ->
                colorStandardName(raw.toIntOrNull())
                    ?: probe?.let { VideoHdrProbe.primariesName(it.primaries) }
                    ?: "未识别 ($raw)"
            }
            add("色彩传递", MediaMetadataRetriever.METADATA_KEY_COLOR_TRANSFER) { raw ->
                colorTransferName(raw.toIntOrNull())
                    ?: probe?.let { VideoHdrProbe.transferName(it.transfer) }
                    ?: "未识别 ($raw)"
            }
            add("色彩范围", MediaMetadataRetriever.METADATA_KEY_COLOR_RANGE) { raw ->
                colorRangeName(raw.toIntOrNull())
                    ?: probe?.fullRange?.let { if (it) "Full (0–255)" else "Limited / TV (16–235)" }
                    ?: "未识别 ($raw)"
            }

            add("拍摄时间", MediaMetadataRetriever.METADATA_KEY_DATE)
            add("音轨", MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) { if (it == "yes") "有" else "无" }
            add("帧数", MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT)

            val lat = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_LOCATION)
            if (!lat.isNullOrBlank()) out += "位置元数据" to lat
            out
        } catch (_: Throwable) {
            emptyList()
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun resolveLocalFile(model: Any): File? = when (model) {
        is File -> model.takeIf { it.exists() }
        is String -> File(model).takeIf { it.exists() }
        is Uri -> if (model.scheme == "file") model.path?.let { File(it) }?.takeIf { it.exists() } else null
        else -> null
    }

    internal fun colorStandardName(code: Int?): String? = when (code) {
        MediaFormat.COLOR_STANDARD_BT709 -> "BT.709 (Rec.709)"
        MediaFormat.COLOR_STANDARD_BT601_PAL -> "BT.601 PAL"
        MediaFormat.COLOR_STANDARD_BT601_NTSC -> "BT.601 NTSC"
        MediaFormat.COLOR_STANDARD_BT2020 -> "BT.2020 (Rec.2020)"
        else -> null
    }

    internal fun colorTransferName(code: Int?): String? = when (code) {
        MediaFormat.COLOR_TRANSFER_LINEAR -> "Linear"
        MediaFormat.COLOR_TRANSFER_SDR_VIDEO -> "SDR (BT.1886)"
        MediaFormat.COLOR_TRANSFER_ST2084 -> "ST.2084 (PQ)"
        MediaFormat.COLOR_TRANSFER_HLG -> "HLG"
        else -> null
    }

    internal fun colorRangeName(code: Int?): String? = when (code) {
        MediaFormat.COLOR_RANGE_FULL -> "Full (全范围)"
        MediaFormat.COLOR_RANGE_LIMITED -> "Limited (TV 范围)"
        else -> null
    }

    private fun codecFourCcName(fourCc: String): String = when (fourCc.lowercase()) {
        "hvc1", "hev1" -> "H.265 / HEVC ($fourCc)"
        "dvh1", "dvhe" -> "Dolby Vision HEVC ($fourCc)"
        "av01" -> "AV1"
        "vp09" -> "VP9"
        "vp08" -> "VP8"
        "avc1", "avc3", "h264" -> "H.264 / AVC"
        "apch", "apcn", "apcs", "apco", "ap4h", "ap4x" -> "Apple ProRes ($fourCc)"
        else -> fourCc
    }
}
