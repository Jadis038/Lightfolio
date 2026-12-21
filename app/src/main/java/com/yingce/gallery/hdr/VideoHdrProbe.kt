package com.yingce.gallery.hdr

import java.io.File
import java.io.RandomAccessFile
import kotlin.math.roundToInt

/**
 * 轻量 MP4 / MOV 容器级 HDR 元数据探测器（纯 JVM，无 Android 依赖）。
 *
 * 通过顶层 box 跳跃定位 `moov`（兼容 fast-start 与相机尾置 moov），
 * 在 `moov` 内部解析 `stsd` 视频采样条目中的：
 * - `dvcC` / `dvvC`：Dolby Vision profile 与 bl_signal_compatibility_id（如 8.4=HLG 兼容、8.1=HDR10 兼容）
 * - `colr`（`nclx` / `nclc`）：color_primaries / transfer_characteristics / matrix_coefficients / full_range
 * - `clli`：MaxCLL / MaxFALL（nits）
 * - `mdcv`：母版显示器峰值亮度 / 最小亮度（nits）
 * - 采样条目 FourCC（如 `hvc1`/`hev1`/`dvh1`/`dvhe`/`av01`/`vp09`/`avc1`）
 */
object VideoHdrProbe {

    const val PRIMARIES_BT709 = 1
    const val PRIMARIES_BT2020 = 9
    const val PRIMARIES_DISPLAY_P3 = 12

    const val TRANSFER_BT709 = 1
    const val TRANSFER_SRGB = 13
    const val TRANSFER_PQ = 16
    const val TRANSFER_HLG = 18

    const val MATRIX_BT709 = 1
    const val MATRIX_BT2020_NCL = 9
    const val MATRIX_BT2020_CL = 10

    const val DV_BL_COMPAT_SDR = 2
    const val DV_BL_COMPAT_HDR10 = 1
    const val DV_BL_COMPAT_HLG = 4
    const val DV_BL_COMPAT_HDR10_BLURAY = 6

    private const val MAX_MOOV_BYTES = 16 * 1024 * 1024
    private const val FALLBACK_HEAD_BYTES = 2 * 1024 * 1024
    private const val FALLBACK_TAIL_BYTES = 4 * 1024 * 1024

    private val CONTAINER_BOXES = setOf(
        "moov", "trak", "mdia", "minf", "stbl", "udta", "edts", "dinf", "gmhd", "sinf", "schi",
    )

    private val VIDEO_SAMPLE_ENTRIES = setOf(
        "hvc1", "hev1", "dvh1", "dvhe", "av01", "vp09", "vp08", "avc1", "avc3", "h264",
        "apch", "apcn", "apcs", "apco", "ap4h", "ap4x", "mp4v", "encv",
    )

    data class Info(
        val codecFourCc: String? = null,
        val isDolbyVision: Boolean = false,
        val dvVersionMajor: Int = 0,
        val dvVersionMinor: Int = 0,
        val dvProfile: Int = -1,
        val dvLevel: Int = -1,
        val dvBlCompatId: Int = -1,
        val dvRpuPresent: Boolean = false,
        val dvElPresent: Boolean = false,
        val dvBlPresent: Boolean = false,
        val colorType: String? = null,
        val primaries: Int = -1,
        val transfer: Int = -1,
        val matrix: Int = -1,
        val fullRange: Boolean? = null,
        val maxCll: Int = -1,
        val maxFall: Int = -1,
        val masteringMaxNits: Float = -1f,
        val masteringMinNits: Float = -1f,
        val hasHdr10PlusTag: Boolean = false,
    ) {
        val isPq: Boolean get() = transfer == TRANSFER_PQ
        val isHlg: Boolean get() = transfer == TRANSFER_HLG
        val isHdr: Boolean get() = isDolbyVision || isPq || isHlg

        /** Dolby Vision 基础层是否直接兼容标准 HLG（如 Profile 8.4）。 */
        val isDvHlgCompatible: Boolean
            get() = isDolbyVision && (dvBlCompatId == DV_BL_COMPAT_HLG || (dvBlCompatId <= 0 && isHlg))

        /** Dolby Vision 基础层是否直接兼容 HDR10（如 Profile 8.1）。 */
        val isDvHdr10Compatible: Boolean
            get() = isDolbyVision && (dvBlCompatId == DV_BL_COMPAT_HDR10 || dvBlCompatId == DV_BL_COMPAT_HDR10_BLURAY || (dvBlCompatId <= 0 && isPq))

        fun dvProfileText(): String? {
            if (!isDolbyVision || dvProfile < 0) return null
            return if (dvBlCompatId >= 0) {
                "Profile $dvProfile.$dvBlCompatId"
            } else {
                "Profile $dvProfile"
            }
        }
    }

    fun protocolLabel(info: Info?): String {
        if (info == null) return "未知"
        return when {
            info.isDolbyVision && info.dvProfile >= 0 && info.dvBlCompatId == DV_BL_COMPAT_HLG ->
                "Dolby Vision Profile ${info.dvProfile}.4 (HLG 兼容)"
            info.isDolbyVision && info.dvProfile >= 0 && info.dvBlCompatId == DV_BL_COMPAT_HDR10 ->
                "Dolby Vision Profile ${info.dvProfile}.1 (HDR10 兼容)"
            info.isDolbyVision && info.dvProfile >= 0 && info.dvBlCompatId == DV_BL_COMPAT_SDR ->
                "Dolby Vision Profile ${info.dvProfile}.2 (SDR 兼容)"
            info.isDolbyVision && info.dvProfile >= 0 ->
                "Dolby Vision Profile ${info.dvProfile}"
            info.isDolbyVision -> "Dolby Vision"
            info.isPq && info.hasHdr10PlusTag -> "HDR10+ (PQ)"
            info.isPq -> "HDR10 (PQ)"
            info.isHlg -> "HLG"
            else -> "SDR"
        }
    }

    /** 简短角标文字（视频右上角展示）。 */
    fun badgeLabel(info: Info?, isDolbyVisionTrack: Boolean = false, transferIsPq: Boolean = false, transferIsHlg: Boolean = false, dvFallbackAsHlg: Boolean = false): String {
        if (info != null) {
            return when {
                info.isDolbyVision && dvFallbackAsHlg && info.isDvHlgCompatible -> "HLG"
                info.isDolbyVision && dvFallbackAsHlg && info.isDvHdr10Compatible -> "HDR10"
                info.isDolbyVision -> "Dolby Vision"
                info.isPq && info.hasHdr10PlusTag -> "HDR10+"
                info.isPq -> "HDR10"
                info.isHlg -> "HLG"
                else -> if (transferIsPq) "HDR10" else if (transferIsHlg) "HLG" else "HDR"
            }
        }
        return when {
            isDolbyVisionTrack && !dvFallbackAsHlg -> "Dolby Vision"
            transferIsPq -> "HDR10"
            transferIsHlg -> "HLG"
            else -> "HDR"
        }
    }

    fun primariesName(code: Int): String? = when (code) {
        PRIMARIES_BT709 -> "BT.709"
        5 -> "BT.601 PAL"
        6 -> "BT.601 NTSC"
        PRIMARIES_BT2020 -> "BT.2020"
        11 -> "DCI-P3"
        PRIMARIES_DISPLAY_P3 -> "Display P3"
        else -> null
    }

    fun transferName(code: Int): String? = when (code) {
        TRANSFER_BT709 -> "BT.709"
        6 -> "BT.601"
        TRANSFER_SRGB -> "sRGB"
        TRANSFER_PQ -> "ST.2084 (PQ)"
        TRANSFER_HLG -> "HLG"
        else -> null
    }

    fun matrixName(code: Int): String? = when (code) {
        0 -> "Identity (RGB)"
        MATRIX_BT709 -> "BT.709"
        5, 6 -> "BT.601"
        MATRIX_BT2020_NCL -> "BT.2020 NCL"
        MATRIX_BT2020_CL -> "BT.2020 CL"
        else -> null
    }

    /** 读取本地 MP4/MOV 文件的 HDR 容器元数据。读取失败或非 ISO BMFF 返回 null。 */
    fun probe(file: File): Info? {
        if (!file.exists() || !file.isFile || file.length() < 16) return null
        return runCatching {
            RandomAccessFile(file, "r").use { raf ->
                val fileLen = raf.length()
                val header = ByteArray(16)
                var pos = 0L
                var sawFtypOrMoov = false

                // 1) 按顶层 box 跳跃定位 moov，避免扫读巨型 mdat
                var hops = 0
                while (pos + 8 <= fileLen && hops < 128) {
                    hops++
                    raf.seek(pos)
                    val toRead = minOf(16L, fileLen - pos).toInt()
                    val n = raf.read(header, 0, toRead)
                    if (n < 8) break

                    val size32 = readU32(header, 0)
                    val type = readFourCc(header, 4)
                    val (boxSize, headerLen) = when {
                        size32 == 1L && n >= 16 -> readU64(header, 8) to 16
                        size32 == 0L -> (fileLen - pos) to 8
                        else -> size32 to 8
                    }
                    if (boxSize < headerLen || pos + boxSize > fileLen) break

                    if (type == "ftyp") sawFtypOrMoov = true
                    if (type == "moov") {
                        sawFtypOrMoov = true
                        val payloadLen = (boxSize - headerLen).toInt().coerceAtLeast(0)
                        if (payloadLen in 1..MAX_MOOV_BYTES) {
                            val moov = ByteArray(payloadLen)
                            raf.seek(pos + headerLen)
                            raf.readFully(moov)
                            return@use parseBoxes(moov)
                        } else {
                            break
                        }
                    }
                    pos += boxSize
                }

                // 2) 回退：扫描头 2MB 与尾 4MB（防止异常顶层 box 长度导致未命中）
                if (!sawFtypOrMoov && fileLen > 0) {
                    val headLen = minOf(fileLen, FALLBACK_HEAD_BYTES.toLong()).toInt()
                    val head = ByteArray(headLen)
                    raf.seek(0)
                    raf.readFully(head)
                    findMoovAndParse(head)?.let { return@use it }
                    if (fileLen > headLen) {
                        val tailLen = minOf(fileLen - headLen, FALLBACK_TAIL_BYTES.toLong()).toInt()
                        val tail = ByteArray(tailLen)
                        raf.seek(fileLen - tailLen)
                        raf.readFully(tail)
                        findMoovAndParse(tail)?.let { return@use it }
                    }
                }
                null
            }
        }.getOrNull()
    }

    private fun findMoovAndParse(buf: ByteArray): Info? {
        var i = 0
        while (i + 8 <= buf.size) {
            if (buf[i + 4] == 'm'.code.toByte() &&
                buf[i + 5] == 'o'.code.toByte() &&
                buf[i + 6] == 'o'.code.toByte() &&
                buf[i + 7] == 'v'.code.toByte()
            ) {
                val sz = readU32(buf, i)
                val end = if (sz in 8..(buf.size - i).toLong()) i + sz.toInt() else buf.size
                return parseBoxes(buf, i + 8, end)
            }
            i++
        }
        return null
    }

    /** 解析 MP4/MOV box 字节区间（纯 JVM，供单元测试直接调用）。 */
    fun parseBoxes(data: ByteArray, start: Int = 0, end: Int = data.size): Info? {
        val acc = Accumulator()
        walkBoxes(data, start, end.coerceAtMost(data.size), acc, depth = 0)
        return acc.toInfo()
    }

    private class Accumulator {
        var codecFourCc: String? = null
        var isDolbyVision = false
        var dvVersionMajor = 0
        var dvVersionMinor = 0
        var dvProfile = -1
        var dvLevel = -1
        var dvBlCompatId = -1
        var dvRpuPresent = false
        var dvElPresent = false
        var dvBlPresent = false
        var colorType: String? = null
        var primaries = -1
        var transfer = -1
        var matrix = -1
        var fullRange: Boolean? = null
        var maxCll = -1
        var maxFall = -1
        var masteringMaxNits = -1f
        var masteringMinNits = -1f
        var hasHdr10PlusTag = false
        var sawAnything = false

        fun toInfo(): Info? {
            if (!sawAnything) return null
            return Info(
                codecFourCc = codecFourCc,
                isDolbyVision = isDolbyVision,
                dvVersionMajor = dvVersionMajor,
                dvVersionMinor = dvVersionMinor,
                dvProfile = dvProfile,
                dvLevel = dvLevel,
                dvBlCompatId = dvBlCompatId,
                dvRpuPresent = dvRpuPresent,
                dvElPresent = dvElPresent,
                dvBlPresent = dvBlPresent,
                colorType = colorType,
                primaries = primaries,
                transfer = transfer,
                matrix = matrix,
                fullRange = fullRange,
                maxCll = maxCll,
                maxFall = maxFall,
                masteringMaxNits = masteringMaxNits,
                masteringMinNits = masteringMinNits,
                hasHdr10PlusTag = hasHdr10PlusTag,
            )
        }
    }

    private fun walkBoxes(data: ByteArray, start: Int, end: Int, acc: Accumulator, depth: Int) {
        if (depth > 10) return
        var pos = start
        while (pos + 8 <= end) {
            val size32 = readU32(data, pos)
            val type = readFourCc(data, pos + 4)
            val (boxSize, headerLen) = when {
                size32 == 1L && pos + 16 <= end -> readU64(data, pos + 8) to 16
                size32 == 0L -> (end - pos).toLong() to 8
                else -> size32 to 8
            }
            if (boxSize < headerLen || pos + boxSize > end) break
            val payloadStart = pos + headerLen
            val payloadEnd = (pos + boxSize).toInt()

            when (type) {
                in CONTAINER_BOXES -> walkBoxes(data, payloadStart, payloadEnd, acc, depth + 1)
                "meta" -> {
                    // ISO BMFF meta 为 FullBox（4 字节 version/flags），QuickTime 部分实现无此 4 字节
                    val nextOffset = if (payloadStart + 12 <= payloadEnd && isPrintableFourCc(data, payloadStart + 8)) {
                        payloadStart + 4
                    } else {
                        payloadStart
                    }
                    walkBoxes(data, nextOffset, payloadEnd, acc, depth + 1)
                }
                "stsd" -> {
                    // FullBox: 4 字节 version/flags + 4 字节 entry_count
                    if (payloadStart + 8 <= payloadEnd) {
                        walkBoxes(data, payloadStart + 8, payloadEnd, acc, depth + 1)
                    }
                }
                in VIDEO_SAMPLE_ENTRIES -> {
                    if (acc.codecFourCc == null) {
                        acc.codecFourCc = type
                        acc.sawAnything = true
                    }
                    if (type == "dvh1" || type == "dvhe") {
                        acc.isDolbyVision = true
                        acc.sawAnything = true
                    }
                    // VisualSampleEntry 固定头部为 78 字节
                    val childStart = payloadStart + 78
                    if (childStart < payloadEnd) {
                        walkBoxes(data, childStart, payloadEnd, acc, depth + 1)
                    }
                }
                "dvcC", "dvvC" -> parseDvConfig(data, payloadStart, payloadEnd, acc)
                "colr" -> parseColr(data, payloadStart, payloadEnd, acc)
                "clli" -> parseClli(data, payloadStart, payloadEnd, acc)
                "mdcv" -> parseMdcv(data, payloadStart, payloadEnd, acc)
                "sthd", "hdtv" -> {
                    // 保留占位
                }
            }
            pos = payloadEnd
        }
    }

    private fun parseDvConfig(data: ByteArray, start: Int, end: Int, acc: Accumulator) {
        if (end - start < 5) return
        acc.isDolbyVision = true
        acc.sawAnything = true
        acc.dvVersionMajor = data[start].toInt() and 0xFF
        acc.dvVersionMinor = data[start + 1].toInt() and 0xFF
        val b2 = data[start + 2].toInt() and 0xFF
        val b3 = data[start + 3].toInt() and 0xFF
        val b4 = data[start + 4].toInt() and 0xFF
        acc.dvProfile = (b2 ushr 1) and 0x7F
        acc.dvLevel = ((b2 and 0x01) shl 5) or ((b3 ushr 3) and 0x1F)
        acc.dvRpuPresent = ((b3 ushr 2) and 0x01) == 1
        acc.dvElPresent = ((b3 ushr 1) and 0x01) == 1
        acc.dvBlPresent = (b3 and 0x01) == 1
        acc.dvBlCompatId = (b4 ushr 4) and 0x0F
    }

    private fun parseColr(data: ByteArray, start: Int, end: Int, acc: Accumulator) {
        if (end - start < 10) return
        val colorType = readFourCc(data, start)
        if (colorType != "nclx" && colorType != "nclc") return
        val p = readU16(data, start + 4)
        val t = readU16(data, start + 6)
        val m = readU16(data, start + 8)
        // 避免音频或其他非视频轨的无效 colr 覆盖已识别的 HDR colr
        val existingIsHdr = acc.transfer == TRANSFER_PQ || acc.transfer == TRANSFER_HLG
        val newIsHdr = t == TRANSFER_PQ || t == TRANSFER_HLG
        if (!existingIsHdr || newIsHdr) {
            acc.colorType = colorType
            acc.primaries = p
            acc.transfer = t
            acc.matrix = m
            if (colorType == "nclx" && end - start >= 11) {
                acc.fullRange = ((data[start + 10].toInt() and 0x80) != 0)
            }
            acc.sawAnything = true
        }
    }

    private fun parseClli(data: ByteArray, start: Int, end: Int, acc: Accumulator) {
        if (end - start < 4) return
        val maxCll = readU16(data, start)
        val maxFall = readU16(data, start + 2)
        if (maxCll > 0) acc.maxCll = maxCll
        if (maxFall > 0) acc.maxFall = maxFall
        acc.sawAnything = true
    }

    private fun parseMdcv(data: ByteArray, start: Int, end: Int, acc: Accumulator) {
        if (end - start < 24) return
        val maxLum = readU32(data, start + 16)
        val minLum = readU32(data, start + 20)
        if (maxLum > 0) acc.masteringMaxNits = (maxLum.toDouble() / 10000.0).toFloat()
        if (minLum >= 0 && maxLum > 0) acc.masteringMinNits = (minLum.toDouble() / 10000.0).toFloat()
        acc.sawAnything = true
    }

    fun formatNits(nits: Float): String {
        if (nits <= 0f) return ""
        return if (nits >= 10f) "${nits.roundToInt()} nits" else String.format(java.util.Locale.US, "%.4f nits", nits)
    }

    private fun readU16(data: ByteArray, offset: Int): Int =
        ((data[offset].toInt() and 0xFF) shl 8) or (data[offset + 1].toInt() and 0xFF)

    private fun readU32(data: ByteArray, offset: Int): Long =
        ((data[offset].toLong() and 0xFF) shl 24) or
            ((data[offset + 1].toLong() and 0xFF) shl 16) or
            ((data[offset + 2].toLong() and 0xFF) shl 8) or
            (data[offset + 3].toLong() and 0xFF)

    private fun readU64(data: ByteArray, offset: Int): Long =
        (readU32(data, offset) shl 32) or readU32(data, offset + 4)

    private fun readFourCc(data: ByteArray, offset: Int): String {
        val chars = CharArray(4) { i -> (data[offset + i].toInt() and 0xFF).toChar() }
        return String(chars)
    }

    private fun isPrintableFourCc(data: ByteArray, offset: Int): Boolean {
        for (i in 0 until 4) {
            val c = data[offset + i].toInt() and 0xFF
            if (c !in 0x20..0x7E) return false
        }
        return true
    }
}
