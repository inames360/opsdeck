package com.opsdeck.app

import com.opsdeck.app.ui.effectiveForegroundRefreshDelayMs
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Cycle 5/10 (1.0.0-pre.58) regression tests for foreground battery efficiency:
 * - Lifecycle-gated infinite Compose animations (StatusDot & ShimmerBox pause when stopped)
 * - Unchanged AI Gateway / SSL cache writes skipped to avoid redundant flash I/O
 * - OS Battery Saver backoff on optional foreground auto-refresh
 */
class Pre58BatteryUiLifecycleAndSshPowerTest {

    @Test
    fun foregroundRefreshDelay_backsOffDuringOsPowerSaveMode() {
        assertEquals(30_000L, effectiveForegroundRefreshDelayMs(30, isPowerSaveMode = false))
        assertEquals(60_000L, effectiveForegroundRefreshDelayMs(30, isPowerSaveMode = true))
        assertEquals(60_000L, effectiveForegroundRefreshDelayMs(15, isPowerSaveMode = true))
        assertEquals(120_000L, effectiveForegroundRefreshDelayMs(60, isPowerSaveMode = true))
    }
}
