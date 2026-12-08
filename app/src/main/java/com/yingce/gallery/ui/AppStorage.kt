package com.yingce.gallery.ui

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.documentfile.provider.DocumentFile
import com.yingce.gallery.data.ImportItem
import com.yingce.gallery.data.SourceKind
import com.yingce.gallery.data.UriMeta
import java.io.File

/**
 * 「打开 App 存储目录」与「从文件夹批量导入」。
 *
 * 现实约束（必须说清）：
 *  - App 私有目录 `/data/data/<pkg>/files` **任何文件管理器都打不开**（这是 Android 的设计）
 *  - 外部专属目录 `/sdcard/Android/data/<pkg>/files` 在 Android 11+ 也被系统限制，
 *    普通文件管理器与 MTP 都会看不到
 *
 * 所以这里给两条路：
 *  1. 尽力打开外部专属目录（Android 10 及以下可用；11+ 会失败，此时提示路径）
 *  2. **真正可靠的路**：用 SAF 让用户选任意文件夹，App 递归读取其中的图片并导入
 *     —— 用户可以先在电脑/文件管理器里把大量照片拷进那个文件夹，再一次性导入
 */
object AppStorage {

    /** 外部专属目录下的照片目录（计划中的可访问位置）。 */
    fun externalPhotosDir(context: Context): File =
        File(context.getExternalFilesDir(null) ?: context.filesDir, "photos")

    /** 隐私私有目录（当前实际存储位置）。 */
    fun privatePhotosDir(context: Context): File = File(context.filesDir, "photos")

    /** 给用户看的路径文本：这是**实际**存放照片的位置。 */
    fun displayPath(context: Context): String = privatePhotosDir(context).absolutePath

    /**
     * 尝试用系统文件管理器打开外部专属目录。
     * 返回 true 表示已成功唤起；false 表示系统不允许（Android 11+ 常见）。
     */
    fun openExternalDir(context: Context): Boolean {
        val ext = context.getExternalFilesDir(null) ?: return false
        val rel = ext.absolutePath
            .replace("/storage/emulated/0/", "")
            .replace("/", "%2F")
        val docUri = Uri.parse("content://com.android.externalstorage.documents/document/primary%3A$rel")
        return runCatching {
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(docUri, DocumentsContract.Document.MIME_TYPE_DIR)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(intent)
            true
        }.getOrDefault(false)
    }

    /** 打开系统文件管理器的根目录（作为兜底）。 */
    fun openFileManagerRoot(context: Context): Boolean = runCatching {
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(
                Uri.parse("content://com.android.externalstorage.documents/root/primary"),
                DocumentsContract.Document.MIME_TYPE_DIR,
            )
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
        true
    }.getOrDefault(false)

    /**
     * 递归遍历用户选中的文件夹（SAF），把所有可识别的图片/视频转成导入项。
     * 只读取、不修改；最多 [maxFiles] 个文件，避免误选整个存储卡时卡死。
     */
    fun collectFromTree(
        context: Context,
        treeUri: Uri,
        maxFiles: Int = 2000,
    ): List<ImportItem> {
        val root = runCatching { DocumentFile.fromTreeUri(context, treeUri) }.getOrNull() ?: return emptyList()
        val resolver: ContentResolver = context.contentResolver
        val out = ArrayList<ImportItem>()
        val visitedDirs = HashSet<String>()

        fun walk(dir: DocumentFile) {
            if (out.size >= maxFiles) return
            if (!visitedDirs.add(dir.uri.toString())) return
            val children = runCatching { dir.listFiles() }.getOrDefault(emptyArray())
            for (child in children) {
                if (out.size >= maxFiles) return
                if (child.isDirectory) {
                    walk(child)
                } else {
                    val name = child.name ?: continue
                    val mime = child.type ?: resolver.getType(child.uri)
                    if (!isSupported(name, mime)) continue
                    val item = runCatching { UriMeta.toItem(context, child.uri, SourceKind.SAF) }.getOrNull() ?: continue
                    out.add(item)
                }
            }
        }

        walk(root)
        return out
    }

    private fun isSupported(name: String, mime: String?): Boolean {
        // macOS 的 AppleDouble（._xxx）/ .DS_Store、Windows 的 Thumbs.db 不是作品
        if (com.yingce.gallery.data.MediaTypes.isJunkName(name)) return false
        if (mime != null && (mime.startsWith("image/") || mime.startsWith("video/"))) return true
        val ext = name.substringAfterLast('.', "").lowercase()
        return ext in setOf(
            "jpg", "jpeg", "png", "webp", "heic", "heif", "avif", "tif", "tiff", "gif", "bmp",
            "dng", "cr2", "cr3", "nef", "arw", "raf", "orf", "rw2", "pef", "srw", "x3f", "raw",
            "jxl", "exr",
            "mp4", "mov", "mkv", "avi", "m4v", "3gp", "webm",
        )
    }
}
