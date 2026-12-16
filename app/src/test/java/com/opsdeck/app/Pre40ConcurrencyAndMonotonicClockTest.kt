package com.opsdeck.app

import com.opsdeck.app.model.SshInteractiveShellController
import com.opsdeck.app.vpn.VpnTrafficMonitor
import com.opsdeck.app.vpn.XrayCoreBridge
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM regression tests for Cycle 2/10 (1.0.0-pre.40) monotonic-clock & cooldown safety.
 */
class Pre40ConcurrencyAndMonotonicClockTest {

    @Test
    fun vpnTrafficMonitor_cooldownHelperHandlesFirstTickAndElapsedIntervals() {
        assertTrue("First tick (lastMonoMs == 0) must allow immediate action", VpnTrafficMonitor.isCooldownElapsed(0L, 1_000L, 10_000L))
        assertFalse("Before cooldown expires must return false", VpnTrafficMonitor.isCooldownElapsed(5_000L, 14_999L, 10_000L))
        assertTrue("At exact cooldown boundary must return true", VpnTrafficMonitor.isCooldownElapsed(5_000L, 15_000L, 10_000L))
        assertTrue("After cooldown boundary must return true", VpnTrafficMonitor.isCooldownElapsed(5_000L, 65_000L, 60_000L))
    }

    @Test
    fun xrayCoreBridge_monotonicQuietWindowSuppressesImmediatelyAfterStart() {
        val prevOverride = XrayCoreBridge.coreStarterOverride
        try {
            XrayCoreBridge.coreStarterOverride = { _, _, _ -> Result.success {} }
            assertTrue(XrayCoreBridge.start("{}", 0).isSuccess)
            val gen = XrayCoreBridge.currentGeneration()
            assertTrue(
                "Production monotonic quiet-window check must suppress warnings immediately after switch",
                XrayCoreBridge.shouldSuppressMeasureDelayWarning(genBefore = gen, expectedGeneration = gen)
            )
        } finally {
            XrayCoreBridge.stop()
            XrayCoreBridge.coreStarterOverride = prevOverride
        }
    }

    @Test
    fun monotonicHelpers_areNonDecreasing() {
        val a1 = VpnTrafficMonitor.monotonicNowMs()
        val a2 = VpnTrafficMonitor.monotonicNowMs()
        assertTrue("VpnTrafficMonitor.monotonicNowMs must be non-decreasing", a2 >= a1)

        val b1 = SshInteractiveShellController.monotonicNowMs()
        val b2 = SshInteractiveShellController.monotonicNowMs()
        assertTrue("SshInteractiveShellController.monotonicNowMs must be non-decreasing", b2 >= b1)
    }
}
