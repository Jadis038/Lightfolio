package com.yingce.gallery

import com.yingce.gallery.ui.GlassPerformance
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class GlassPerformanceTest {

    @Before
    fun setUp() {
        GlassPerformance.resetForTest()
    }

    @After
    fun tearDown() {
        GlassPerformance.resetForTest()
    }

    @Test
    fun nestedHeavyDecodesKeepGuardActiveUntilAllFinish() {
        assertFalse(GlassPerformance.isHeavyDecodeActive)
        assertEquals(0, GlassPerformance.activeDecodeCount)

        GlassPerformance.beginHeavyDecode()
        assertTrue(GlassPerformance.isHeavyDecodeActive)
        assertEquals(1, GlassPerformance.activeDecodeCount)

        GlassPerformance.beginHeavyDecode()
        assertTrue(GlassPerformance.isHeavyDecodeActive)
        assertEquals(2, GlassPerformance.activeDecodeCount)

        GlassPerformance.endHeavyDecode()
        assertTrue(GlassPerformance.isHeavyDecodeActive)
        assertEquals(1, GlassPerformance.activeDecodeCount)

        GlassPerformance.endHeavyDecode()
        assertFalse(GlassPerformance.isHeavyDecodeActive)
        assertEquals(0, GlassPerformance.activeDecodeCount)
    }

    @Test
    fun withHeavyDecodeReleasesEvenOnException() {
        var threw = false
        try {
            GlassPerformance.withHeavyDecode {
                assertTrue(GlassPerformance.isHeavyDecodeActive)
                throw IllegalStateException("simulated decode failure")
            }
        } catch (_: IllegalStateException) {
            threw = true
        }
        assertTrue(threw)
        assertFalse(GlassPerformance.isHeavyDecodeActive)
        assertEquals(0, GlassPerformance.activeDecodeCount)
    }

    @Test
    fun endHeavyDecodeNeverGoesNegative() {
        GlassPerformance.endHeavyDecode()
        GlassPerformance.endHeavyDecode()
        assertEquals(0, GlassPerformance.activeDecodeCount)
        assertFalse(GlassPerformance.isHeavyDecodeActive)
    }
}
