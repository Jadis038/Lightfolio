package com.yingce.gallery

import com.yingce.gallery.ui.ShareToWeChat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 分享计划：微信安卓端已取消 9 张限制，选多少发多少。 */
class SharePlanTest {

    @Test
    fun doesNotTruncateSelection() {
        val ids = (1L..30L).toList()
        val (kept, overflow) = ShareToWeChat.cap(ids)
        assertEquals(30, kept.size)
        assertEquals(0, overflow)
        assertTrue(kept.containsAll(ids))
    }

    @Test
    fun emptySelectionStaysEmpty() {
        val (kept, overflow) = ShareToWeChat.cap(emptyList())
        assertEquals(0, kept.size)
        assertEquals(0, overflow)
    }

    @Test
    fun largeSelectionIsKeptIntact() {
        val ids = (1L..500L).toList()
        val (kept, overflow) = ShareToWeChat.cap(ids)
        assertEquals(500, kept.size)
        assertEquals(0, overflow)
    }
}