package com.yingce.gallery

import com.yingce.gallery.ui.AlbumShare
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

class AlbumShareZipTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun safeZipBaseNameSanitizesInvalidCharacters() {
        assertEquals("旅行_2026_精选_", AlbumShare.safeZipBaseName("旅行/2026:精选?"))
        assertEquals("相册", AlbumShare.safeZipBaseName("   "))
        assertEquals("测试1", AlbumShare.safeZipBaseName("测试1"))
    }

    @Test
    fun writeStoredZipCreatesUncompressedUnencryptedArchiveWithExactBytes() {
        val srcDir = tempFolder.newFolder("src")
        val f1 = File(srcDir, "a.jpg").apply { writeBytes(ByteArray(4096) { (it % 251).toByte() }) }
        val f2 = File(srcDir, "b.png").apply { writeBytes(ByteArray(2048) { (it * 7 % 256).toByte() }) }
        val fDup = File(srcDir, "a.jpg_dup").apply { writeBytes(ByteArray(123) { 0x42 }) }

        val zipDir = tempFolder.newFolder("share_zip")
        val zipFile = File(zipDir, "${AlbumShare.safeZipBaseName("测试1")}.zip")

        val progressEvents = mutableListOf<Pair<Int, Int>>()
        val count = AlbumShare.writeStoredZip(
            targetZip = zipFile,
            entries = listOf(
                "a.jpg" to f1,
                "b.png" to f2,
                "a.jpg" to fDup,
            ),
            onProgress = { done, total -> progressEvents.add(done to total) },
        )

        assertEquals(3, count)
        assertTrue(zipFile.exists())
        assertEquals("测试1.zip", zipFile.name)
        assertEquals(listOf(1 to 3, 2 to 3, 3 to 3), progressEvents)

        ZipFile(zipFile).use { zf ->
            val entries = zf.entries().toList().associateBy { it.name }
            assertEquals(setOf("a.jpg", "b.png", "a(1).jpg"), entries.keys)

            val e1 = entries.getValue("a.jpg")
            assertEquals(ZipEntry.STORED, e1.method)
            assertEquals(f1.length(), e1.size)
            assertEquals(e1.size, e1.compressedSize)
            assertArrayEquals(f1.readBytes(), zf.getInputStream(e1).readBytes())

            val e2 = entries.getValue("b.png")
            assertEquals(ZipEntry.STORED, e2.method)
            assertEquals(f2.length(), e2.size)
            assertEquals(e2.size, e2.compressedSize)
            assertArrayEquals(f2.readBytes(), zf.getInputStream(e2).readBytes())

            val e3 = entries.getValue("a(1).jpg")
            assertEquals(ZipEntry.STORED, e3.method)
            assertEquals(fDup.length(), e3.size)
            assertEquals(e3.size, e3.compressedSize)
            assertArrayEquals(fDup.readBytes(), zf.getInputStream(e3).readBytes())
        }

        // 清理后临时压缩包应不存在
        AlbumShare.cleanupShareZips(zipDir)
        assertFalse(zipFile.exists())
        assertTrue(zipDir.listFiles().isNullOrEmpty())
    }
}
