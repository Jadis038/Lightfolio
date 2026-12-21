package com.yingce.gallery.format

import java.io.File
import java.io.RandomAccessFile

/**
 * EXR 颜色信息探测：直接读文件头部的属性表。
 *
 * EXR 头部结构：magic(4) + version(4)，随后是若干属性：
 *   name\0 type\0 size(int32) data...  直到 name 为空。
 *
 * 关心两件事：
 *  - `chromaticities`（16 个 float）：原色与白点的 CIE xy → 判色域
 *  - 像素类型（HALF/FLOAT/UINT）：估位深
 *
 * 检测不到就返回 null，界面显示「未知」。
 */
object ExrColorProbe {

    fun read(file: File): ColorInfo.Info? = runCatching {
        RandomAccessFile(file, "r").use { raf ->
            val magic = ByteArray(4)
            if (raf.read(magic) < 4) return null
            // 0x76 0x2f 0x31 0x01
            if ((magic[0].toInt() and 0xFF) != 0x76) return null
            raf.skipBytes(4) // version

            var chromaticities: FloatArray? = null
            var pixelType: String? = null
            var interopId: String? = null

            val buf = ByteArray(4)
            var guard = 0
            while (guard++ < 512 && raf.filePointer < raf.length() - 2) {
                val name = readCString(raf) ?: break
                if (name.isEmpty()) break
                val type = readCString(raf) ?: break
                val sizeBytes = ByteArray(4)
                if (raf.read(sizeBytes) < 4) break
                // EXR 的属性长度是**小端** int32
                val size = (sizeBytes[0].toInt() and 0xFF) or
                    ((sizeBytes[1].toInt() and 0xFF) shl 8) or
                    ((sizeBytes[2].toInt() and 0xFF) shl 16) or
                    ((sizeBytes[3].toInt() and 0xFF) shl 24)
                if (size < 0 || raf.filePointer + size > raf.length()) break

                when (name) {
                    "chromaticities" -> if (size >= 32) {
                        val data = ByteArray(size)
                        raf.readFully(data)
                        val f = FloatArray(8)
                        for (i in 0 until 8) {
                            f[i] = readFloatLe(data, i * 4)
                        }
                        chromaticities = f
                    } else {
                        raf.skipBytes(size)
                    }
                    "channels" -> {
                        // chlist：先看第一个通道的 pixel type（0=UINT,1=HALF,2=FLOAT）
                        val data = ByteArray(size)
                        raf.readFully(data)
                        var pos = 0
                        // 第一个通道名到 \0
                        while (pos < data.size && data[pos] != 0.toByte()) pos++
                        pos += 1 // skip \0
                        if (pos + 4 <= data.size) {
                            val pt = (data[pos].toInt() and 0xFF) or
                                ((data[pos + 1].toInt() and 0xFF) shl 8) or
                                ((data[pos + 2].toInt() and 0xFF) shl 16) or
                                ((data[pos + 3].toInt() and 0xFF) shl 24)
                            pixelType = when (pt) {
                                0 -> "uint"
                                1 -> "half"
                                2 -> "float"
                                else -> null
                            }
                        }
                    }
                    "colorInteropID" -> {
                        val data = ByteArray(size)
                        raf.readFully(data)
                        val id = String(data, Charsets.ISO_8859_1).trim('\u0000')
                        interopId = id
                    }
                    else -> raf.skipBytes(size)
                }
            }

            android.util.Log.d("YingCeExrProbe", "file=${file.name} chrom=${chromaticities != null} ptype=$pixelType")
            if (chromaticities == null && pixelType == null) return null

            val bits = when (pixelType) {
                "half" -> 16
                "float" -> 32
                "uint" -> 32
                else -> null
            }

            val primaries: ColorInfo.Primaries? = chromaticities?.let { c ->
                // c = redX, redY, greenX, greenY, blueX, blueY, whiteX, whiteY
                nearestGamut(c[0].toDouble(), c[1].toDouble(), c[2].toDouble(), c[3].toDouble(), c[4].toDouble(), c[5].toDouble())
            }

            // EXR 是线性光
            val idLower = interopId?.lowercase()
            val primariesFromId: ColorInfo.Primaries? = when {
                idLower == null -> null
                idLower.contains("2020") -> ColorInfo.Primaries.BT2020
                idLower.contains("p3") || idLower.contains("displayp3") -> ColorInfo.Primaries.DISPLAY_P3
                idLower.contains("adobe") -> ColorInfo.Primaries.ADOBE_RGB
                idLower.contains("709") || idLower.contains("srgb") -> ColorInfo.Primaries.SRGB
                else -> null
            }

            ColorInfo.Info(
                primaries = primaries ?: primariesFromId,
                transfer = ColorInfo.Transfer.LINEAR,
                bitsPerChannel = bits,
                source = if (chromaticities != null) "EXR 色度坐标" else "EXR 通道",
            )
        }
    }.onFailure { e -> android.util.Log.w("YingCeExrProbe", "probe failed: ${e::class.java.simpleName}: ${e.message}") }.getOrNull()

    private fun nearestGamut(
        rx: Double, ry: Double,
        gx: Double, gy: Double,
        bx: Double, by: Double,
    ): ColorInfo.Primaries? {
        data class G(val p: ColorInfo.Primaries, val rx: Double, val ry: Double, val gx: Double, val gy: Double, val bx: Double, val by: Double)
        val list = listOf(
            G(ColorInfo.Primaries.SRGB, 0.64, 0.33, 0.30, 0.60, 0.15, 0.06),
            G(ColorInfo.Primaries.DISPLAY_P3, 0.68, 0.32, 0.265, 0.69, 0.15, 0.06),
            G(ColorInfo.Primaries.ADOBE_RGB, 0.64, 0.33, 0.21, 0.71, 0.15, 0.06),
            G(ColorInfo.Primaries.BT2020, 0.708, 0.292, 0.170, 0.797, 0.131, 0.046),
            G(ColorInfo.Primaries.PROPHOTO, 0.7347, 0.2653, 0.1596, 0.8404, 0.0366, 0.0001),
        )
        var best: ColorInfo.Primaries? = null
        var bestD = Double.MAX_VALUE
        for (g in list) {
            val d = sq(rx - g.rx) + sq(ry - g.ry) + sq(gx - g.gx) + sq(gy - g.gy) + sq(bx - g.bx) + sq(by - g.by)
            if (d < bestD) { bestD = d; best = g.p }
        }
        return if (bestD <= 0.0015) best else null
    }

    private fun sq(v: Double) = v * v

    private fun readCString(raf: RandomAccessFile): String? {
        val sb = StringBuilder()
        var guard = 0
        while (guard++ < 512) {
            val b = raf.read()
            if (b == -1) return null
            if (b == 0) return sb.toString()
            sb.append(b.toChar())
        }
        return null
    }

    private fun readFloatLe(b: ByteArray, off: Int): Float {
        val bits = ((b[off].toInt() and 0xFF)) or
            ((b[off + 1].toInt() and 0xFF) shl 8) or
            ((b[off + 2].toInt() and 0xFF) shl 16) or
            ((b[off + 3].toInt() and 0xFF) shl 24)
        return Float.fromBits(bits)
    }
}
