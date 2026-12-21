package com.yingce.gallery

import com.yingce.gallery.hdr.VideoHdrProbe
import com.yingce.gallery.ui.AlbumShare
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream

class VideoHdrProbeTest {

    private fun box(type: String, payload: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        val size = 8 + payload.size
        out.write((size ushr 24) and 0xFF)
        out.write((size ushr 16) and 0xFF)
        out.write((size ushr 8) and 0xFF)
        out.write(size and 0xFF)
        out.write(type.toByteArray(Charsets.US_ASCII))
        out.write(payload)
        return out.toByteArray()
    }

    private fun concat(vararg chunks: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        for (c in chunks) out.write(c)
        return out.toByteArray()
    }

    private fun buildStsdWithChildren(codec: String, vararg children: ByteArray): ByteArray {
        val fixedSampleEntryHeader = ByteArray(78)
        val sampleEntry = box(codec, concat(fixedSampleEntryHeader, *children))
        val fullBoxHeader = byteArrayOf(0, 0, 0, 0, 0, 0, 0, 1) // version/flags + entry_count=1
        return box("stsd", concat(fullBoxHeader, sampleEntry))
    }

    private fun buildColr(colorType: String, primaries: Int, transfer: Int, matrix: Int, fullRange: Boolean? = null): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(colorType.toByteArray(Charsets.US_ASCII))
        out.write(byteArrayOf((primaries ushr 8).toByte(), primaries.toByte()))
        out.write(byteArrayOf((transfer ushr 8).toByte(), transfer.toByte()))
        out.write(byteArrayOf((matrix ushr 8).toByte(), matrix.toByte()))
        if (fullRange != null) {
            out.write(if (fullRange) 0x80 else 0x00)
        }
        return box("colr", out.toByteArray())
    }

    private fun buildDvBox(type: String, profile: Int, level: Int, rpu: Boolean, el: Boolean, bl: Boolean, blCompat: Int): ByteArray {
        val payload = ByteArray(24)
        payload[0] = 1 // major
        payload[1] = 0 // minor
        payload[2] = (((profile and 0x7F) shl 1) or ((level ushr 5) and 0x01)).toByte()
        payload[3] = (((level and 0x1F) shl 3) or (if (rpu) 4 else 0) or (if (el) 2 else 0) or (if (bl) 1 else 0)).toByte()
        payload[4] = ((blCompat and 0x0F) shl 4).toByte()
        return box(type, payload)
    }

    private fun buildClli(maxCll: Int, maxFall: Int): ByteArray = box(
        "clli",
        byteArrayOf(
            (maxCll ushr 8).toByte(), maxCll.toByte(),
            (maxFall ushr 8).toByte(), maxFall.toByte(),
        ),
    )

    private fun buildMdcv(maxNits: Int, minNitsTimes10000: Int): ByteArray {
        val payload = ByteArray(24)
        val maxRaw = maxNits.toLong() * 10000L
        payload[16] = (maxRaw ushr 24).toByte()
        payload[17] = (maxRaw ushr 16).toByte()
        payload[18] = (maxRaw ushr 8).toByte()
        payload[19] = maxRaw.toByte()
        payload[20] = (minNitsTimes10000 ushr 24).toByte()
        payload[21] = (minNitsTimes10000 ushr 16).toByte()
        payload[22] = (minNitsTimes10000 ushr 8).toByte()
        payload[23] = minNitsTimes10000.toByte()
        return box("mdcv", payload)
    }

    @Test
    fun parsesDolbyVisionProfile84WithHlgCompat() {
        val stsd = buildStsdWithChildren(
            "hvc1",
            buildDvBox("dvvC", profile = 8, level = 6, rpu = true, el = false, bl = true, blCompat = 4),
            buildColr("nclx", primaries = 9, transfer = 18, matrix = 9, fullRange = false),
        )
        val moov = box("moov", box("trak", box("mdia", box("minf", box("stbl", stsd)))))
        val info = VideoHdrProbe.parseBoxes(moov)
        assertNotNull(info)
        info!!
        assertEquals("hvc1", info.codecFourCc)
        assertTrue(info.isDolbyVision)
        assertEquals(8, info.dvProfile)
        assertEquals(4, info.dvBlCompatId)
        assertTrue(info.dvRpuPresent)
        assertFalse(info.dvElPresent)
        assertTrue(info.dvBlPresent)
        assertTrue(info.isDvHlgCompatible)
        assertTrue(info.isHlg)
        assertEquals(false, info.fullRange)
        assertEquals("Dolby Vision Profile 8.4 (HLG 兼容)", VideoHdrProbe.protocolLabel(info))
        assertEquals("Dolby Vision", VideoHdrProbe.badgeLabel(info, dvFallbackAsHlg = false))
        assertEquals("HLG", VideoHdrProbe.badgeLabel(info, dvFallbackAsHlg = true))
    }

    @Test
    fun parsesDolbyVisionProfile81WithHdr10Compat() {
        val stsd = buildStsdWithChildren(
            "dvh1",
            buildDvBox("dvcC", profile = 8, level = 9, rpu = true, el = false, bl = true, blCompat = 1),
            buildColr("nclx", primaries = 9, transfer = 16, matrix = 9, fullRange = false),
        )
        val info = VideoHdrProbe.parseBoxes(stsd)
        assertNotNull(info)
        info!!
        assertTrue(info.isDolbyVision)
        assertTrue(info.isDvHdr10Compatible)
        assertTrue(info.isPq)
        assertEquals("Dolby Vision Profile 8.1 (HDR10 兼容)", VideoHdrProbe.protocolLabel(info))
        assertEquals("HDR10", VideoHdrProbe.badgeLabel(info, dvFallbackAsHlg = true))
    }

    @Test
    fun parsesHlgMovNclcAndPqWithClliMdcv() {
        val hlgStsd = buildStsdWithChildren(
            "hvc1",
            buildColr("nclc", primaries = 9, transfer = 18, matrix = 9),
        )
        val hlg = VideoHdrProbe.parseBoxes(hlgStsd)
        assertNotNull(hlg)
        assertTrue(hlg!!.isHlg)
        assertFalse(hlg.isDolbyVision)
        assertEquals("HLG", VideoHdrProbe.protocolLabel(hlg))

        val pqStsd = buildStsdWithChildren(
            "hvc1",
            buildColr("nclx", primaries = 9, transfer = 16, matrix = 9, fullRange = false),
            buildClli(maxCll = 1000, maxFall = 400),
            buildMdcv(maxNits = 1000, minNitsTimes10000 = 50),
        )
        val pq = VideoHdrProbe.parseBoxes(pqStsd)
        assertNotNull(pq)
        pq!!
        assertTrue(pq.isPq)
        assertEquals(1000, pq.maxCll)
        assertEquals(400, pq.maxFall)
        assertEquals(1000f, pq.masteringMaxNits, 0.01f)
        assertEquals(0.005f, pq.masteringMinNits, 0.0001f)
        assertEquals("HDR10 (PQ)", VideoHdrProbe.protocolLabel(pq))
    }

    @Test
    fun probesTailMoovByJumpingOverMdat() {
        val tmp = File.createTempFile("yingce_probe_", ".mp4")
        try {
            val ftyp = box("ftyp", "isom\u0000\u0000\u0002\u0000isom".toByteArray(Charsets.US_ASCII))
            val mdat = box("mdat", ByteArray(64 * 1024))
            val moov = box(
                "moov",
                box(
                    "trak",
                    box(
                        "mdia",
                        box(
                            "minf",
                            box(
                                "stbl",
                                buildStsdWithChildren(
                                    "hvc1",
                                    buildColr("nclx", primaries = 9, transfer = 16, matrix = 9),
                                ),
                            ),
                        ),
                    ),
                ),
            )
            FileOutputStream(tmp).use { it.write(concat(ftyp, mdat, moov)) }
            val info = VideoHdrProbe.probe(tmp)
            assertNotNull(info)
            assertTrue(info!!.isPq)
            assertEquals("HDR10 (PQ)", VideoHdrProbe.protocolLabel(info))
        } finally {
            tmp.delete()
        }
    }

    @Test
    fun albumShareMimeMapsVideoExtensions() {
        assertEquals("video/mp4", AlbumShare.mimeOf("clip.mp4"))
        assertEquals("video/mp4", AlbumShare.mimeOf("CLIP.M4V"))
        assertEquals("video/quicktime", AlbumShare.mimeOf("hdr.MOV"))
        assertEquals("video/x-matroska", AlbumShare.mimeOf("movie.mkv"))
        assertEquals("video/webm", AlbumShare.mimeOf("sample.webm"))
        assertEquals("image/jpeg", AlbumShare.mimeOf("photo.jpg"))
    }
}
