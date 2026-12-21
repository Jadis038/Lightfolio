package com.yingce.gallery.ui

import android.content.ClipData
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import com.yingce.gallery.data.Photo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * 相册分享扩展能力：无压缩原图 ZIP 打包发送（分享后自动删除）、保存原图到系统相册。
 */
object AlbumShare {

    /** 临时压缩包存放目录（位于 app cacheDir 下）。 */
    const val SHARE_ZIP_DIR = "share_zip"

    /** 清理所有残留的临时压缩包文件。 */
    fun cleanupShareZips(context: Context) {
        cleanupShareZips(File(context.cacheDir, SHARE_ZIP_DIR))
    }

    /** 清理指定目录里的临时压缩包与临时副本。 */
    internal fun cleanupShareZips(dir: File) {
        runCatching {
            if (!dir.exists()) return
            dir.listFiles()?.forEach { f ->
                if (f.isDirectory) f.deleteRecursively() else f.delete()
            }
        }
    }

    /** 把相册名转为安全的 ZIP 文件名（不含扩展名）。 */
    internal fun safeZipBaseName(albumName: String): String =
        albumName.replace(Regex("""[\\/:*?"<>|]"""), "_").trim().ifBlank { "相册" }

    /**
     * 把一组文件无压缩（STORED）、无密码打包进指定目录中的 `<albumName>.zip`。
     * 抽取为纯 JVM 可测函数。
     */
    internal fun writeStoredZip(
        targetZip: File,
        entries: List<Pair<String, File>>,
        onProgress: (Int, Int) -> Unit = { _, _ -> },
    ): Int {
        var added = 0
        val total = entries.size
        val usedNames = HashSet<String>()
        val buf = ByteArray(128 * 1024)

        ZipOutputStream(FileOutputStream(targetZip).buffered(128 * 1024)).use { zos ->
            zos.setMethod(ZipOutputStream.STORED)
            zos.setLevel(0)
            for ((rawName, source) in entries) {
                if (!source.exists() || !source.isFile) continue
                val baseName = rawName.replace(Regex("""[\\/]"""), "_").ifBlank { source.name }
                var entryName = baseName
                var n = 1
                while (!usedNames.add(entryName)) {
                    val dot = baseName.lastIndexOf('.')
                    entryName = if (dot > 0) {
                        "${baseName.substring(0, dot)}(${n})${baseName.substring(dot)}"
                    } else {
                        "${baseName}(${n})"
                    }
                    n++
                }
                val fileSize = source.length()
                val crcValue = crc32Of(source, buf)
                val entry = ZipEntry(entryName).apply {
                    method = ZipEntry.STORED
                    size = fileSize
                    compressedSize = fileSize
                    crc = crcValue
                }
                zos.putNextEntry(entry)
                source.inputStream().use { input ->
                    while (true) {
                        val read = input.read(buf)
                        if (read <= 0) break
                        zos.write(buf, 0, read)
                    }
                }
                zos.closeEntry()
                added++
                onProgress(added, total)
            }
        }
        return added
    }

    private fun crc32Of(file: File, buf: ByteArray): Long {
        val crc = CRC32()
        file.inputStream().use { input ->
            while (true) {
                val read = input.read(buf)
                if (read <= 0) break
                crc.update(buf, 0, read)
            }
        }
        return crc.value
    }

    /**
     * 把相册所有照片原图打包成一个「不压缩（STORED）、无密码」的 `<相册名>.zip`。
     * 返回 (zipFile, 成功打包张数)；全部读不到或失败时返回 (null, 0)。
     */
    suspend fun zipOriginal(
        context: Context,
        photos: List<Photo>,
        albumName: String,
        onProgress: (Int, Int) -> Unit = { _, _ -> },
    ): Pair<File?, Int> = withContext(Dispatchers.IO) {
        val dir = File(context.cacheDir, SHARE_ZIP_DIR).apply { mkdirs() }
        cleanupShareZips(dir)

        val safeAlbum = safeZipBaseName(albumName)
        val out = File(dir, "$safeAlbum.zip")
        val total = photos.size
        var added = 0
        val tempCopies = ArrayList<File>()

        val result = runCatching {
            val usedNames = HashSet<String>()
            val buf = ByteArray(128 * 1024)
            ZipOutputStream(FileOutputStream(out).buffered(128 * 1024)).use { zos ->
                zos.setMethod(ZipOutputStream.STORED)
                zos.setLevel(0)
                for (photo in photos) {
                    val local = PhotoSource.fileOf(context, photo)
                        ?.takeIf { it.exists() && it.length() > 0 }
                    val source: File
                    val isTemp: Boolean
                    if (local != null) {
                        source = local
                        isTemp = false
                    } else {
                        val copied = copyReferenceToTemp(context, photo, dir) ?: continue
                        source = copied
                        tempCopies.add(copied)
                        isTemp = true
                    }

                    try {
                        val baseName = photo.displayName.replace(Regex("""[\\/]"""), "_").ifBlank { source.name }
                        var entryName = baseName
                        var n = 1
                        while (!usedNames.add(entryName)) {
                            val dot = baseName.lastIndexOf('.')
                            entryName = if (dot > 0) {
                                "${baseName.substring(0, dot)}(${n})${baseName.substring(dot)}"
                            } else {
                                "${baseName}(${n})"
                            }
                            n++
                        }
                        val fileSize = source.length()
                        val crcValue = crc32Of(source, buf)
                        val entry = ZipEntry(entryName).apply {
                            method = ZipEntry.STORED
                            size = fileSize
                            compressedSize = fileSize
                            crc = crcValue
                        }
                        zos.putNextEntry(entry)
                        source.inputStream().use { input ->
                            while (true) {
                                val read = input.read(buf)
                                if (read <= 0) break
                                zos.write(buf, 0, read)
                            }
                        }
                        zos.closeEntry()
                        added++
                        onProgress(added, total)
                    } finally {
                        if (isTemp) {
                            runCatching { source.delete() }
                        }
                    }
                }
            }
        }

        // 确保临时副本全部删光
        tempCopies.forEach { runCatching { it.delete() } }

        if (result.isFailure || added == 0) {
            runCatching { out.delete() }
            return@withContext null to 0
        }
        out to added
    }

    /** 把原图保存到系统相册（Pictures/影册）。返回保存成功的张数。 */
    suspend fun saveToGallery(context: Context, photos: List<Photo>): Int = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        val dir = File(context.cacheDir, "share").apply { mkdirs() }
        var saved = 0

        for (photo in photos) {
            val source = readableFile(context, photo, dir) ?: continue
            val mime = mimeOf(photo.displayName)
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, photo.displayName)
                put(MediaStore.Images.Media.MIME_TYPE, mime)
                put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/影册")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            val uri = runCatching {
                resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            }.getOrNull() ?: continue

            val ok = runCatching {
                resolver.openOutputStream(uri)?.use { output ->
                    source.inputStream().use { input -> input.copyTo(output, 128 * 1024) }
                }
                val done = ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }
                resolver.update(uri, done, null, null)
                true
            }.getOrDefault(false)

            if (ok) saved++ else runCatching { resolver.delete(uri, null, null) }
        }
        saved
    }

    private fun copyReferenceToTemp(context: Context, photo: Photo, cacheDir: File): File? {
        val raw = photo.sourceUri ?: return null
        val uri = runCatching { Uri.parse(raw) }.getOrNull() ?: return null
        val dst = File(cacheDir, ".tmp_${photo.id}_${safeZipBaseName(photo.displayName)}")
        val ok = runCatching {
            context.contentResolver.openInputStream(uri)?.use { input ->
                dst.outputStream().use { out -> input.copyTo(out, 128 * 1024) }
            }
            dst.exists() && dst.length() > 0
        }.getOrDefault(false)
        if (!ok) runCatching { dst.delete() }
        return if (ok) dst else null
    }

    /** 拿到可读的原始文件；仅引用模式先落一份原始字节到缓存。 */
    private fun readableFile(context: Context, photo: Photo, cacheDir: File): File? {
        val local = PhotoSource.fileOf(context, photo)
        if (local != null && local.exists() && local.length() > 0) return local
        return copyReferenceToTemp(context, photo, cacheDir)
    }

    fun mimeOf(name: String): String = when (name.substringAfterLast('.', "").lowercase()) {
        "png" -> "image/png"
        "webp" -> "image/webp"
        "heic", "heif" -> "image/heic"
        "avif" -> "image/avif"
        "tif", "tiff" -> "image/tiff"
        "mp4", "m4v" -> "video/mp4"
        "mov" -> "video/quicktime"
        "mkv" -> "video/x-matroska"
        "webm" -> "video/webm"
        "3gp" -> "video/3gpp"
        "avi" -> "video/x-msvideo"
        else -> "image/jpeg"
    }

    /** 构造分享 ZIP 文件的 Intent：优先直连微信好友，找不到微信时回退系统选择器。 */
    fun buildSendFileIntent(
        context: Context,
        file: File,
        mime: String = "application/zip",
    ): Intent? {
        val uri = runCatching {
            FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                file,
            )
        }.getOrNull() ?: return null

        val base = Intent(Intent.ACTION_SEND).apply {
            type = mime
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_TITLE, file.name)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            runCatching {
                clipData = ClipData.newRawUri(file.name, uri)
            }
        }
        val wechat = Intent(base).apply { setPackage(ShareToWeChat.PACKAGE) }
        return if (wechat.resolveActivity(context.packageManager) != null) {
            wechat
        } else {
            Intent.createChooser(base, "分享压缩包")
        }
    }

    /** 分享一个文件（ZIP）：优先微信，失败回退系统选择器。 */
    fun sendFile(context: Context, file: File, mime: String = "application/zip"): Boolean {
        val intent = buildSendFileIntent(context, file, mime) ?: return false
        return runCatching {
            context.startActivity(intent)
            true
        }.getOrDefault(false)
    }
}
