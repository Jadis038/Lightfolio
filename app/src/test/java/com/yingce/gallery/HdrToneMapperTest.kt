package com.yingce.gallery

import com.yingce.gallery.exif.ExifReader
import com.yingce.gallery.format.HdrToneMapper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class HdrToneMapperTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun pqRoundTripPreservesReferenceWhiteAndHighlights() {
        for (lin in floatArrayOf(0.0f, 0.18f, 1.0f, 4.0f, 12.0f, 40.0f)) {
            val pq = HdrToneMapper.linearToPq(lin)
            val back = HdrToneMapper.pqToLinear(pq)
            assertEquals("linear=$lin", lin, back, (lin * 0.01f).coerceAtLeast(0.001f))
        }
        // 203 nits reference white (1.0f) should sit around ~0.58 PQ code
        val refPq = HdrToneMapper.linearToPq(1.0f)
        assertTrue("refPq=$refPq", refPq in 0.57f..0.59f)
    }

    @Test
    fun hlgToLinearPlacesDiffuseWhiteNearOne() {
        val white = HdrToneMapper.hlgToLinear(0.75f)
        assertTrue("hlg white=$white", white in 0.9f..1.1f)
    }

    @Test
    fun luminancePreservingToneMapKeepsMidtonesAndNeverClips() {
        val out = FloatArray(3)
        // Below knee (0.75): exact identity (no graying!)
        HdrToneMapper.toneMapLuminancePreserving(0.18f, 0.18f, 0.18f, out)
        assertEquals(0.18f, out[0], 1e-4f)
        assertEquals(0.18f, out[1], 1e-4f)
        assertEquals(0.18f, out[2], 1e-4f)

        // Bright HDR highlights: strictly < 1.0 and monotonic
        HdrToneMapper.toneMapLuminancePreserving(2.0f, 2.0f, 2.0f, out)
        val midHi = out[0]
        HdrToneMapper.toneMapLuminancePreserving(10.0f, 10.0f, 10.0f, out)
        val veryHi = out[0]
        assertTrue("midHi=$midHi", midHi in 0.8f..0.99f)
        assertTrue("veryHi=$veryHi", veryHi in midHi..1.0f)
    }

    @Test
    fun exifReaderUsesOverrideNameAndLabelsJxlExr() {
        val tmp = File(tempFolder.root, ".detail_1.tmp").apply { writeBytes(ByteArray(16)) }
        val jxl = ExifReader.read(tmp, overrideName = "最大兼容 Rec.2020 HDR.jxl")
        assertEquals("JPEG XL", jxl.formatLabel)
        assertEquals("最大兼容 Rec.2020 HDR.jxl", jxl.fileName)

        val exr = ExifReader.read(tmp, overrideName = "test.exr")
        assertEquals("OpenEXR", exr.formatLabel)
    }
}
