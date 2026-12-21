package com.yingce.gallery

import com.yingce.gallery.format.TiffDecoder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import java.io.ByteArrayOutputStream

class TiffLzwDecoderTest {

    /** Minimal TIFF 6.0 MSB-first LZW encoder (early-change = 1) for unit test verification. */
    private fun encodeTiffLzw(input: ByteArray): ByteArray {
        val CLEAR = 256
        val EOI = 257
        val out = ByteArrayOutputStream()
        var bitBuf = 0
        var bitsInBuf = 0

        fun emit(code: Int, codeSize: Int) {
            bitBuf = (bitBuf shl codeSize) or code
            bitsInBuf += codeSize
            while (bitsInBuf >= 8) {
                bitsInBuf -= 8
                out.write((bitBuf ushr bitsInBuf) and 0xFF)
            }
        }

        val dict = HashMap<String, Int>()
        fun reset() {
            dict.clear()
            for (i in 0..255) dict[i.toChar().toString()] = i
        }
        reset()
        var codeSize = 9
        var nextCode = 258
        emit(CLEAR, codeSize)

        var w = ""
        for (b in input) {
            val c = (b.toInt() and 0xFF).toChar()
            val wc = w + c
            if (dict.containsKey(wc)) {
                w = wc
            } else {
                if (w.isNotEmpty()) emit(dict.getValue(w), codeSize)
                if (nextCode < 4094) {
                    dict[wc] = nextCode++
                    when (nextCode) {
                        512 -> codeSize = 10
                        1024 -> codeSize = 11
                        2048 -> codeSize = 12
                    }
                } else {
                    emit(CLEAR, codeSize)
                    reset()
                    codeSize = 9
                    nextCode = 258
                }
                w = c.toString()
            }
        }
        if (w.isNotEmpty()) emit(dict.getValue(w), codeSize)
        emit(EOI, codeSize)
        if (bitsInBuf > 0) {
            out.write((bitBuf shl (8 - bitsInBuf)) and 0xFF)
        }
        return out.toByteArray()
    }

    @Test
    fun lzwDecodeRoundTripsRepeatedAndExpandingPatterns() {
        val src = ByteArray(4096) { i ->
            when {
                i < 1000 -> (i % 4).toByte()
                i < 2500 -> ((i / 3) % 256).toByte()
                else -> ((i * 17) % 256).toByte()
            }
        }
        val compressed = encodeTiffLzw(src)
        val decoded = TiffDecoder.lzwDecode(compressed, src.size)
        assertNotNull(decoded)
        assertArrayEquals(src, decoded)
    }

    @Test
    fun undoHorizontalPredictor8BitRestoresPixels() {
        // 1 row, width 3, RGB (spp=3, bps=1)
        // Original: [10,20,30], [15,25,35], [13,30,40]
        // Diffed:   [10,20,30], [5,5,5], [-2,5,5]
        val data = byteArrayOf(10, 20, 30, 5, 5, 5, (-2).toByte(), 5, 5)
        TiffDecoder.undoHorizontalPredictor(data, rows = 1, width = 3, samplesPerPixel = 3, bytesPerSample = 1, little = false)
        assertArrayEquals(byteArrayOf(10, 20, 30, 15, 25, 35, 13, 30, 40), data)
    }

    @Test
    fun undoHorizontalPredictor16BitLittleEndianRestoresPixels() {
        // 1 row, width 2, grayscale (spp=1, bps=2, little=true)
        // Original: 0x0100, 0x0105 -> Diffed: 0x0100, 0x0005
        val data = byteArrayOf(0x00, 0x01, 0x05, 0x00)
        TiffDecoder.undoHorizontalPredictor(data, rows = 1, width = 2, samplesPerPixel = 1, bytesPerSample = 2, little = true)
        assertArrayEquals(byteArrayOf(0x00, 0x01, 0x05, 0x01), data)
    }
}
