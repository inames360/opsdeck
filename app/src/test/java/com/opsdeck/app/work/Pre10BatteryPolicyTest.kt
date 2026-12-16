package com.opsdeck.app.work

import com.opsdeck.app.vpn.OpsDeckVpnService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM unit tests for 1.0.0-pre.10 battery-aware background sync policy.
 */
class Pre10BatteryPolicyTest {

    private val baseNowMs = 1_800_000_000_000L
    private val oneHourMs = 3_600_000L

    @Test
    fun effectiveIntervalMinutes_matchesUserSettingWhenLowPowerOff() {
        assertEquals(15L, FleetSyncBatteryPolicy.effectiveIntervalMinutes(5L, lowPower = false))
        assertEquals(15L, FleetSyncBatteryPolicy.effectiveIntervalMinutes(15L, lowPower = false))
        assertEquals(30L, FleetSyncBatteryPolicy.effectiveIntervalMinutes(30L, lowPower = false))
        assertEquals(60L, FleetSyncBatteryPolicy.effectiveIntervalMinutes(60L, lowPower = false))
        assertEquals(120L, FleetSyncBatteryPolicy.effectiveIntervalMinutes(120L, lowPower = false))
    }

    @Test
    fun effectiveIntervalMinutes_raisesSubHourlyTo60WhenLowPowerOn() {
        assertEquals(60L, FleetSyncBatteryPolicy.effectiveIntervalMinutes(5L, lowPower = true))
        assertEquals(60L, FleetSyncBatteryPolicy.effectiveIntervalMinutes(15L, lowPower = true))
        assertEquals(60L, FleetSyncBatteryPolicy.effectiveIntervalMinutes(30L, lowPower = true))
        assertEquals(60L, FleetSyncBatteryPolicy.effectiveIntervalMinutes(60L, lowPower = true))
        assertEquals(120L, FleetSyncBatteryPolicy.effectiveIntervalMinutes(120L, lowPower = true))
    }

    @Test
    fun shouldRun_whenLowPowerOff_runsEvenWithScreenOffOrDoze() {
        assertTrue(
            FleetSyncBatteryPolicy.shouldRun(
                nowMs = baseNowMs,
                lastSuccessMs = baseNowMs - 60_000L,
                interactive = false,
                deviceIdle = true,
                lowPower = false,
                vpnProbeActive = false
            )
        )
    }

    @Test
    fun shouldRun_alwaysDefersWhenVpnProbeOrFailoverIsActive() {
        assertEquals(
            FleetSyncBatteryPolicy.Decision.SKIP_VPN_PROBE_ACTIVE,
            FleetSyncBatteryPolicy.evaluate(
                nowMs = baseNowMs,
                lastSuccessMs = 0L,
                interactive = true,
                deviceIdle = false,
                lowPower = false,
                vpnProbeActive = true
            )
        )
        assertFalse(
            FleetSyncBatteryPolicy.shouldRun(
                nowMs = baseNowMs,
                lastSuccessMs = baseNowMs - (12L * oneHourMs),
                interactive = false,
                deviceIdle = true,
                lowPower = true,
                vpnProbeActive = true
            )
        )
    }

    @Test
    fun shouldRun_lowPowerOn_runsWhenInteractiveAndNotIdle() {
        assertTrue(
            FleetSyncBatteryPolicy.shouldRun(
                nowMs = baseNowMs,
                lastSuccessMs = baseNowMs - 60_000L,
                interactive = true,
                deviceIdle = false,
                lowPower = true,
                vpnProbeActive = false
            )
        )
    }

    @Test
    fun shouldRun_lowPowerOn_skipsWhenScreenOffUntil6HourStalenessCap() {
        assertEquals(
            FleetSyncBatteryPolicy.Decision.SKIP_SCREEN_OFF_OR_IDLE,
            FleetSyncBatteryPolicy.evaluate(
                nowMs = baseNowMs,
                lastSuccessMs = baseNowMs - oneHourMs,
                interactive = false,
                deviceIdle = false,
                lowPower = true,
                vpnProbeActive = false
            )
        )
        assertFalse(
            FleetSyncBatteryPolicy.shouldRun(
                nowMs = baseNowMs,
                lastSuccessMs = baseNowMs - (6L * oneHourMs - 1_000L),
                interactive = false,
                deviceIdle = false,
                lowPower = true,
                vpnProbeActive = false
            )
        )
        assertTrue(
            FleetSyncBatteryPolicy.shouldRun(
                nowMs = baseNowMs,
                lastSuccessMs = baseNowMs - (6L * oneHourMs),
                interactive = false,
                deviceIdle = false,
                lowPower = true,
                vpnProbeActive = false
            )
        )
        assertTrue(
            FleetSyncBatteryPolicy.shouldRun(
                nowMs = baseNowMs,
                lastSuccessMs = baseNowMs - (7L * oneHourMs),
                interactive = false,
                deviceIdle = true,
                lowPower = true,
                vpnProbeActive = false
            )
        )
    }

    @Test
    fun shouldRun_lowPowerOn_skipsDuringDeviceIdleEvenIfInteractiveFlagIsTrue() {
        assertFalse(
            FleetSyncBatteryPolicy.shouldRun(
                nowMs = baseNowMs,
                lastSuccessMs = baseNowMs - (2L * oneHourMs),
                interactive = true,
                deviceIdle = true,
                lowPower = true,
                vpnProbeActive = false
            )
        )
    }

    @Test
    fun shouldRun_lowPowerOn_runsFirstTimeWhenNoPriorSuccessRecorded() {
        assertTrue(
            FleetSyncBatteryPolicy.shouldRun(
                nowMs = baseNowMs,
                lastSuccessMs = 0L,
                interactive = false,
                deviceIdle = true,
                lowPower = true,
                vpnProbeActive = false
            )
        )
    }

    @Test
    fun shouldRun_lowPowerOn_handlesBackwardClockSkewGracefully() {
        assertFalse(
            FleetSyncBatteryPolicy.shouldRun(
                nowMs = baseNowMs,
                lastSuccessMs = baseNowMs + oneHourMs,
                interactive = false,
                deviceIdle = false,
                lowPower = true,
                vpnProbeActive = false
            )
        )
    }

    @Test
    fun shouldRun_aiSslWorkerUses24HourStalenessCap() {
        assertFalse(
            FleetSyncBatteryPolicy.shouldRun(
                nowMs = baseNowMs,
                lastSuccessMs = baseNowMs - (23L * oneHourMs + 3_540_000L),
                interactive = false,
                deviceIdle = true,
                lowPower = true,
                vpnProbeActive = false,
                maxSkipAgeMs = FleetSyncBatteryPolicy.DEFAULT_AI_SSL_MAX_SKIP_AGE_MS
            )
        )
        assertTrue(
            FleetSyncBatteryPolicy.shouldRun(
                nowMs = baseNowMs,
                lastSuccessMs = baseNowMs - (24L * oneHourMs),
                interactive = false,
                deviceIdle = true,
                lowPower = true,
                vpnProbeActive = false,
                maxSkipAgeMs = FleetSyncBatteryPolicy.DEFAULT_AI_SSL_MAX_SKIP_AGE_MS
            )
        )
    }

    @Test
    fun vpnProbeFlag_defaultsFalseAtRest() {
        assertFalse(OpsDeckVpnService.isProbeOrFailoverActive)
    }
}
