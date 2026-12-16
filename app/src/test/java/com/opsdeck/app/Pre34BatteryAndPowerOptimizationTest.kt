package com.opsdeck.app

import com.opsdeck.app.model.SshInteractiveShellController
import com.opsdeck.app.vpn.VpnAutoCheckInterval
import com.opsdeck.app.vpn.VpnHealthPolicy
import com.opsdeck.app.vpn.VpnServerSwitchRule
import com.opsdeck.app.work.FleetSyncBatteryPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM regression tests for Cycle 2 (1.0.0-pre.34) battery, wakeup & background power optimizations:
 * - [VpnHealthPolicy.computeNextAutoSwitchSleepMs] returns null (zero timer wakeups) for Manual Lock / Never
 *   and stretches screen-off / power-save sleep intervals without affecting forced/network-drop failover.
 * - [FleetSyncBatteryPolicy.evaluate] honors Android OS PowerSaveMode (Battery Saver) during screen-off/Doze.
 * - [SshInteractiveShellController.computeIdlePollCeilingMs] keeps foreground responsive (80ms) while reducing
 *   background idle polling wakeups (3_000ms).
 */
class Pre34BatteryAndPowerOptimizationTest {

    @Test
    fun vpnAutoSwitchSleep_isPurelyEventDrivenForManualLockAndNever() {
        val now = 1_000_000L
        assertNull(
            "Manual Strict Lock should suspend indefinitely on wakeSignal (0 timer wakeups)",
            VpnHealthPolicy.computeNextAutoSwitchSleepMs(
                rule = VpnServerSwitchRule.MANUAL_STRICT,
                mode = VpnAutoCheckInterval.TEN_MIN,
                intervalMinutes = 5,
                nowMs = now,
                lastCheckAtMs = now,
                isScreenInteractive = true
            )
        )
        assertNull(
            "Auto-Check = NEVER should suspend indefinitely on wakeSignal (0 timer wakeups)",
            VpnHealthPolicy.computeNextAutoSwitchSleepMs(
                rule = VpnServerSwitchRule.AUTO_BEST_MS,
                mode = VpnAutoCheckInterval.NEVER,
                intervalMinutes = 0,
                nowMs = now,
                lastCheckAtMs = now,
                isScreenInteractive = false
            )
        )
    }

    @Test
    fun vpnAutoSwitchSleep_stretchesScreenOffAndPowerSaveIntervals() {
        val now = 1_000_000L
        assertEquals(
            90_000L,
            VpnHealthPolicy.computeNextAutoSwitchSleepMs(
                rule = VpnServerSwitchRule.AUTO_BEST_MS,
                mode = VpnAutoCheckInterval.ON_DISCONNECT_ONLY,
                intervalMinutes = -1,
                nowMs = now,
                lastCheckAtMs = now,
                isScreenInteractive = true
            )
        )
        assertEquals(
            300_000L,
            VpnHealthPolicy.computeNextAutoSwitchSleepMs(
                rule = VpnServerSwitchRule.AUTO_BEST_MS,
                mode = VpnAutoCheckInterval.ON_DISCONNECT_ONLY,
                intervalMinutes = -1,
                nowMs = now,
                lastCheckAtMs = now,
                isScreenInteractive = false
            )
        )
        val powerSaveSleep = VpnHealthPolicy.computeNextAutoSwitchSleepMs(
            rule = VpnServerSwitchRule.AUTO_BEST_MS,
            mode = VpnAutoCheckInterval.TEN_MIN,
            intervalMinutes = 1,
            nowMs = now,
            lastCheckAtMs = now,
            isScreenInteractive = false,
            isPowerSaveOrDoze = true
        )
        assertEquals(300_000L, powerSaveSleep)
    }

    @Test
    fun fleetSyncBatteryPolicy_honorsOsPowerSaveModeWhenScreenOff() {
        val now = 10_000_000L
        val recentSuccess = now - 30 * 60_000L
        assertEquals(
            FleetSyncBatteryPolicy.Decision.SKIP_SCREEN_OFF_OR_IDLE,
            FleetSyncBatteryPolicy.evaluate(
                nowMs = now,
                lastSuccessMs = recentSuccess,
                interactive = false,
                deviceIdle = false,
                lowPower = false,
                vpnProbeActive = false,
                osPowerSaveMode = true
            )
        )
        assertEquals(
            FleetSyncBatteryPolicy.Decision.RUN,
            FleetSyncBatteryPolicy.evaluate(
                nowMs = now,
                lastSuccessMs = recentSuccess,
                interactive = true,
                deviceIdle = false,
                lowPower = false,
                vpnProbeActive = false,
                osPowerSaveMode = true
            )
        )
    }

    @Test
    fun sshInteractiveShell_pollCeilingIsResponsiveInForegroundAndThrottledInBackground() {
        assertEquals(80L, SshInteractiveShellController.computeIdlePollCeilingMs(isAppInForeground = true))
        val bgCeiling = SshInteractiveShellController.computeIdlePollCeilingMs(isAppInForeground = false)
        assertTrue("Background PTY poll ceiling should be >= 3000ms", bgCeiling >= 3_000L)
    }
}
