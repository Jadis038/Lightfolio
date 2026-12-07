package com.yingce.gallery.data

import android.content.Context
import com.yingce.gallery.exif.ExifReader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 一次性"拍摄时间归位"（V1.59 逻辑）。
 *
 * 背景：早期版本导入时，若文件没有 EXIF 拍摄时间，`taken_at` 会退化成导入时间，
 * 于是总相册里一堆照片时间相同，看起来"排序乱了"。
 *
 * 重新推导顺序：
 *   1. EXIF DateTimeOriginal（图片）
 *   2. 文件名里的日期（[DateHeuristics]，如 IMG_20230616_151734 / 2025.7.2xxx）
 *   3. 都没有 → 标记为 UNKNOWN，**排到列表最后**（不按"拷贝时间"冒充拍摄时间）
 */
object DateRepair {

    private const val PREF = "yingce_repair"
    private const val KEY_DONE = "date_repair_v2"

    fun isDone(context: Context): Boolean =
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE).getBoolean(KEY_DONE, false)

    fun markDone(context: Context) {
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_DONE, true).apply()
    }

    /** @return 实际修改的条数 */
    suspend fun repairAll(context: Context, dao: PhotoDao, progress: (Int, Int) -> Unit = { _, _ -> }): Int =
        withContext(Dispatchers.IO) {
            val all = dao.getAll()
            var changed = 0
            var index = 0
            for (photo in all) {
                index++
                if (index % 20 == 0) progress(index, all.size)

                val file = localFile(context, photo)
                val isVideo = MediaTypes.isVideoByName(photo.displayName)

                // 1) EXIF
                val fromExif = if (!isVideo && file != null) {
                    runCatching { ExifReader.read(file).takenAtEpochMs }.getOrNull()
                } else null

                if (fromExif != null && fromExif > 0) {
                    if (fromExif != photo.takenAt || photo.takenAtSource != TakenAtSource.EXIF.name) {
                        dao.updateTakenAt(photo.id, fromExif, TakenAtSource.EXIF.name)
                        changed++
                    }
                    continue
                }

                // 2) 文件名日期
                val fromName = DateHeuristics.parseFromName(photo.displayName)
                if (fromName != null) {
                    if (fromName != photo.takenAt || photo.takenAtSource != TakenAtSource.NAME.name) {
                        dao.updateTakenAt(photo.id, fromName, TakenAtSource.NAME.name)
                        changed++
                    }
                    continue
                }

                // 3) 未知：保留一个时间值（文件时间）用于展示，但标记 UNKNOWN 以排到最后
                val fallback = file?.lastModified()?.takeIf { it > 0 } ?: photo.takenAt
                if (photo.takenAtSource != TakenAtSource.UNKNOWN.name || fallback != photo.takenAt) {
                    dao.updateTakenAt(photo.id, fallback, TakenAtSource.UNKNOWN.name)
                    changed++
                }
            }
            changed
        }

    private fun localFile(context: Context, photo: Photo): File? {
        val name = photo.storedName ?: return null
        val file = File(context.filesDir, "photos/$name")
        return if (file.exists()) file else null
    }
}
