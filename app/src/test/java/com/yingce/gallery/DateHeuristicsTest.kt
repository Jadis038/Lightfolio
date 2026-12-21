package com.yingce.gallery

import com.yingce.gallery.data.DateHeuristics
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

/** 文件名日期解析：总相册排序质量完全依赖它。 */
class DateHeuristicsTest {

    private fun ymd(ts: Long): String {
        val c = Calendar.getInstance().apply { timeInMillis = ts }
        return "%04d-%02d-%02d".format(
            c.get(Calendar.YEAR), c.get(Calendar.MONTH) + 1, c.get(Calendar.DAY_OF_MONTH),
        )
    }

    @Test
    fun parsesCameraStyleNames() {
        assertEquals("2023-06-16", ymd(DateHeuristics.parseFromName("IMG_20230616_151734.jpg")!!))
        assertEquals("2025-10-30", ymd(DateHeuristics.parseFromName("2025.10.30航拍瑞泉（下午）.mov")!!))
        assertEquals("2025-07-02", ymd(DateHeuristics.parseFromName("2025.7.2延时2.mov")!!))
        assertEquals("2022-01-01", ymd(DateHeuristics.parseFromName("VID_20220101_090000.mp4")!!))
        assertEquals("2024-03-05", ymd(DateHeuristics.parseFromName("PXL_20240305_101010123.jpg")!!))
    }

    @Test
    fun parsesSeparatedDates() {
        assertEquals("2023-12-31", ymd(DateHeuristics.parseFromName("photo-2023-12-31-23-59.jpg")!!))
        assertEquals("2024-05-06", ymd(DateHeuristics.parseFromName("20240506_china.png")!!))
        assertEquals("2021-08-09", ymd(DateHeuristics.parseFromName("2021年08月09日 游记.heic")!!))
    }

    @Test
    fun ignoresNamesWithoutDates() {
        assertNull(DateHeuristics.parseFromName("DSC_6070 拷贝.mp4"))
        assertNull(DateHeuristics.parseFromName("序列 01.mp4"))
        assertNull(DateHeuristics.parseFromName("IMG_1234.jpg"))
    }

    @Test
    fun rejectsAbsurdYears() {
        assertNull(DateHeuristics.parseFromName("0001_0001_000000.jpg"))
        val future = DateHeuristics.parseFromName("IMG_29991231_235959.jpg")
        assertTrue("未来时间应被拒绝", future == null)
    }
}