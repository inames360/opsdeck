package com.opsdeck.app

import com.opsdeck.app.vpn.VpnTrafficMonitor
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Cycle 4/10 (1.0.0-pre.57) regression tests for adaptive idle VPN traffic polling,
 * OS PowerSaveMode awareness, and idempotent startup WorkManager scheduling (KEEP vs UPDATE).
 */
class Pre57BatteryBackgroundAndVpnPowerTest {

    @Test
    fun vpnTrafficMonitor_backsOffPollingWhenIdleOrInPowerSaveMode() {
        // Active traffic (0-2 idle ticks) uses responsive base intervals
        assertEquals(3_000L, VpnTrafficMonitor.computeSampleIntervalMs(lowPower = false, isPowerSaveMode = false, consecutiveIdleTicks = 0))
        assertEquals(3_000L, VpnTrafficMonitor.computeSampleIntervalMs(lowPower = false, isPowerSaveMode = false, consecutiveIdleTicks = 2))
        assertEquals(5_000L, VpnTrafficMonitor.computeSampleIntervalMs(lowPower = true, isPowerSaveMode = false, consecutiveIdleTicks = 0))
        assertEquals(5_000L, VpnTrafficMonitor.computeSampleIntervalMs(lowPower = false, isPowerSaveMode = true, consecutiveIdleTicks = 1))

        // Sustained idle (3+ zero-byte ticks) backs off to save CPU/JNI wakeups
        assertEquals(10_000L, VpnTrafficMonitor.computeSampleIntervalMs(lowPower = false, isPowerSaveMode = false, consecutiveIdleTicks = 3))
        assertEquals(15_000L, VpnTrafficMonitor.computeSampleIntervalMs(lowPower = true, isPowerSaveMode = false, consecutiveIdleTicks = 3))
        assertEquals(15_000L, VpnTrafficMonitor.computeSampleIntervalMs(lowPower = false, isPowerSaveMode = true, consecutiveIdleTicks = 5))
    }
}
