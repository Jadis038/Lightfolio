package com.yingce.gallery.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import com.yingce.gallery.data.Photo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 「分享到微信」：一次把多张原图作为**一条合并消息**交给微信。
 *
 * 能做到什么：
 *  - 直接拉起微信的图片发送界面（不经过系统分享面板）
 *  - 多图用 ACTION_SEND_MULTIPLE 一次性传入，微信里显示为一条消息里的多张
 *  - 交给微信的是**原始文件字节**，不重新编码、不压缩
 *
 * 做不到什么（微信的限制，不是本应用的问题）：
 *  - **无法预设收件人**：微信没有提供任何允许第三方指定联系人的接口，
 *    用户仍需在微信界面里点一次联系人。
 */
object ShareToWeChat {

    const val PACKAGE = "com.tencent.mm"

    /**
     * 不限制张数：微信安卓端已取消单次 9 张的限制，用户选多少就发多少。
     * 保留这个常量只是为了代码里有个"软上限"的语义位置（当前不生效）。
     */
    const val MAX_IMAGES = Int.MAX_VALUE

    data class Prepared(
        /** 可分享的 content:// URI，按选择顺序 */
        val uris: List<Uri>,
        /** 因为源文件不可读而跳过的张数 */
        val skipped: Int,
        /** 因为超过 [MAX_IMAGES] 而没有包含的张数 */
        val overflow: Int,
    ) {
        val sendable: Boolean get() = uris.isNotEmpty()
    }

    /** 保留全部（不再截断）；第二个返回值恒为 0，保留是为了兼容调用方。 */
    fun cap(selected: List<Long>, max: Int = MAX_IMAGES): Pair<List<Long>, Int> = selected to 0

    /**
     * 把照片准备成可分享的 URI。
     * 复制模式的照片直接用私有目录里的原件；仅引用模式的先落一份原始字节到缓存再分享。
     */
    suspend fun prepare(context: Context, photos: List<Photo>): Prepared = withContext(Dispatchers.IO) {
        val dir = File(context.cacheDir, "share").apply { mkdirs() }
        // 清理上一批，避免缓存堆积
        runCatching { dir.listFiles()?.forEach { it.delete() } }

        val uris = ArrayList<Uri>()
        var skipped = 0
        var overflow = 0

        for (photo in photos) {
            if (uris.size >= MAX_IMAGES) {
                overflow++
                continue
            }
            val file = resolveReadableFile(context, photo, dir)
            if (file == null) {
                skipped++
                continue
            }
            val uri = runCatching {
                FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            }.getOrNull()
            if (uri == null) skipped++ else uris.add(uri)
        }
        Prepared(uris, skipped, overflow)
    }

    private fun resolveReadableFile(context: Context, photo: Photo, cacheDir: File): File? {
        val local = PhotoSource.fileOf(context, photo)
        if (local != null && local.exists() && local.length() > 0) return local

        // 仅引用模式：复制原始字节到缓存（不做任何转码，保证是原图）
        val raw = photo.sourceUri ?: return null
        val uri = runCatching { Uri.parse(raw) }.getOrNull() ?: return null
        val dst = File(cacheDir, "s${photo.id}_${photo.displayName}")
        val ok = runCatching {
            context.contentResolver.openInputStream(uri)?.use { input ->
                dst.outputStream().use { out -> input.copyTo(out, 64 * 1024) }
            }
            dst.exists() && dst.length() > 0
        }.getOrDefault(false)
        return if (ok) dst else null
    }

    /** 调起发送。返回 false 表示没有任何应用可接收。 */
    fun send(context: Context, uris: List<Uri>): Boolean {
        if (uris.isEmpty()) return false
        val base = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            type = "image/*"
            putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            // ClipData 是 uri 权限传播最可靠的方式（部分国产 ROM 只认它）
            runCatching {
                val clip = android.content.ClipData.newRawUri("images", uris.first())
                uris.drop(1).forEach { clip.addItem(android.content.ClipData.Item(it)) }
                clipData = clip
            }
        }

        // 1) 直连微信（微信注册了 image/* 的 ACTION_SEND_MULTIPLE）
        val wechat = Intent(base).apply { setPackage(PACKAGE) }
        if (wechat.resolveActivity(context.packageManager) != null) {
            return runCatching { context.startActivity(wechat); true }.getOrDefault(false)
        }

        // 2) 没装微信/不响应：回退到系统分享面板
        return runCatching {
            context.startActivity(Intent.createChooser(base, "分享图片"))
            true
        }.getOrDefault(false)
    }

    fun isWechatInstalled(context: Context): Boolean = runCatching {
        context.packageManager.getPackageInfo(PACKAGE, 0)
        true
    }.getOrDefault(false)
}
