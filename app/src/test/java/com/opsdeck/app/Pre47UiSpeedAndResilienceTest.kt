package com.opsdeck.app

import com.opsdeck.app.ui.components.clampHeartbeatSlots
import com.opsdeck.app.ui.components.formatAxisValue
import com.opsdeck.app.ui.components.niceAxis
import com.opsdeck.app.ui.vpn.sliceRecentLatencySamples
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Cycle 9/10 (1.0.0-pre.47) regression tests for chart axis resilience, sparkline bounds,
 * and UI helper edge cases (NaN/Infinity, zero/negative slots, and >12-sample overflow).
 */
class Pre47UiSpeedAndResilienceTest {

    @Test
    fun niceAxisAndFormatAxisValue_handleNonFiniteNegativeAndHugeValuesWithoutCrashOrHang() {
        val degenerateInputs = listOf(
            Float.NaN,
            Float.POSITIVE_INFINITY,
            Float.NEGATIVE_INFINITY,
            -50f,
            0f,
            Float.MAX_VALUE,
            0.0001f
        )
        for (value in degenerateInputs) {
            val (top, steps) = niceAxis(value)
            assertTrue("Expected finite positive yMax for $value, got $top", top.isFinite() && top > 0f)
            assertTrue("Expected 3 or 4 grid steps for $value, got $steps", steps == 3 || steps == 4)
        }

        // Standard ranges keep clean round steps
        val (top120, steps120) = niceAxis(120f)
        assertEquals(150f, top120, 0.001f)
        assertEquals(3, steps120)

        assertEquals("0", formatAxisValue(Float.NaN))
        assertEquals("0", formatAxisValue(Float.POSITIVE_INFINITY))
        assertEquals("150", formatAxisValue(150f))
        assertEquals("1.5", formatAxisValue(1.5f))
    }

    @Test
    fun clampHeartbeatSlots_preventsDivideByZeroAndNegativeTakeLast() {
        assertEquals(1, clampHeartbeatSlots(0))
        assertEquals(1, clampHeartbeatSlots(-10))
        assertEquals(1, clampHeartbeatSlots(1))
        assertEquals(24, clampHeartbeatSlots(24))
    }

    @Test
    fun sliceRecentLatencySamples_capsToVisibleSlotWindowWithoutOverflow() {
        val thirtySamples = (1L..30L).map { it * 10L }
        val sliced = sliceRecentLatencySamples(thirtySamples, maxSlots = 12)
        assertEquals(12, sliced.size)
        assertEquals(190L, sliced.first())
        assertEquals(300L, sliced.last())

        assertTrue(sliceRecentLatencySamples(emptyList(), maxSlots = 12).isEmpty())
        assertEquals(listOf(300L), sliceRecentLatencySamples(thirtySamples, maxSlots = 0))
    }
}
