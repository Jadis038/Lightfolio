package com.yingce.gallery.ui

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import com.yingce.gallery.data.Photo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * 相册分享的另外两种形态：ZIP 打包原图、保存原图到系统相册。
 *
 * 为什么需要这两条路（微信的限制）：
 *  - 通过系统分享把图片交给微信时，**是否压缩由微信决定**，第三方应用无法强制"原图"
 *  - 微信把多张图是否显示成一条消息也由它自己决定，我们只能一次传多张
 *  - 想把"原图 + 一个整体"稳定地送到对方手里，**打包成 ZIP 作为文件发送**是最可靠的
 *  - 或者先保存原图到系统相册，再由用户在微信里选图并勾选"原图"
 */
object AlbumShare {

    /** 把照片打包成一个 ZIP（原样字节，不转码）。返回文件，全部读不到时返回 null。 */
    suspend fun zipOriginal(
        context: Context,
        photos: List<Photo>,
        albumName: String,
    ): Pair<File?, Int> = withContext(Dispatchers.IO) {
        val dir = File(context.cacheDir, "share").apply { mkdirs() }
        runCatching { dir.listFiles()?.filter { it.extension == "zip" }?.forEach { it.delete() } }

        val safeAlbum = albumName.replace(Regex("""[\\/:*?"<>|]"""), "_").ifBlank { "相册" }
        val out = File(dir, "影册_${safeAlbum}_${photos.size}张.zip")
        var added = 0

        val zip = runCatching {
            ZipOutputStream(FileOutputStream(out).buffered()).use { zos ->
                val usedNames = HashSet<String>()
                for (photo in photos) {
                    val source = readableFile(context, photo, dir) ?: continue
                    var entryName = photo.displayName
                    var n = 1
                    while (!usedNames.add(entryName)) {
                        val dot = photo.displayName.lastIndexOf('.')
                        entryName = if (dot > 0) {
                            "${photo.displayName.substring(0, dot)}(${n})${photo.displayName.substring(dot)}"
                        } else {
                            "${photo.displayName}(${n})"
                        }
                        n++
                    }
                    zos.putNextEntry(ZipEntry(entryName))
                    source.inputStream().use { input -> input.copyTo(zos, 128 * 1024) }
                    zos.closeEntry()
                    added++
                }
            }
        }

        if (zip.isFailure || added == 0) {
            runCatching { out.delete() }
            return@withContext null to added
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

    /** 拿到可读的原始文件；仅引用模式先落一份原始字节到缓存。 */
    private fun readableFile(context: Context, photo: Photo, cacheDir: File): File? {
        val local = PhotoSource.fileOf(context, photo)
        if (local != null && local.exists() && local.length() > 0) return local

        val raw = photo.sourceUri ?: return null
        val uri = runCatching { Uri.parse(raw) }.getOrNull() ?: return null
        val dst = File(cacheDir, "s${photo.id}_${photo.displayName}")
        val ok = runCatching {
            context.contentResolver.openInputStream(uri)?.use { input ->
                dst.outputStream().use { out -> input.copyTo(out, 128 * 1024) }
            }
            dst.exists() && dst.length() > 0
        }.getOrDefault(false)
        return if (ok) dst else null
    }

    fun mimeOf(name: String): String = when (name.substringAfterLast('.', "").lowercase()) {
        "png" -> "image/png"
        "webp" -> "image/webp"
        "heic", "heif" -> "image/heic"
        "avif" -> "image/avif"
        "tif", "tiff" -> "image/tiff"
        else -> "image/jpeg"
    }

    /** 分享一个文件（ZIP）：优先微信，失败回退系统选择器。 */
    fun sendFile(context: Context, file: File, mime: String): Boolean {
        val uri = runCatching {
            androidx.core.content.FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                file,
            )
        }.getOrNull() ?: return false

        val base = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
            type = mime
            putExtra(android.content.Intent.EXTRA_STREAM, uri)
            addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
            runCatching {
                clipData = android.content.ClipData.newRawUri("file", uri)
            }
        }
        val wechat = android.content.Intent(base).apply { setPackage(ShareToWeChat.PACKAGE) }
        if (wechat.resolveActivity(context.packageManager) != null) {
            return runCatching { context.startActivity(wechat); true }.getOrDefault(false)
        }
        return runCatching {
            context.startActivity(android.content.Intent.createChooser(base, "分享压缩包"))
            true
        }.getOrDefault(false)
    }
}
