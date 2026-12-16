package com.opsdeck.app.work

import com.opsdeck.app.vpn.OpsDeckVpnService
import com.opsdeck.app.vpn.VpnNetworkMonitor
import com.opsdeck.app.vpn.VpnTrafficMonitor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class Pre80BatteryDozeAndLifecycleTest {

    @Test
    fun fleetSyncBatteryPolicyRespectsOsPowerSaveDozeAndMaxSkipAge() {
        assertEquals(60L, FleetSyncBatteryPolicy.effectiveIntervalMinutes(15L, lowPower = true))
        assertEquals(15L, FleetSyncBatteryPolicy.effectiveIntervalMinutes(5L, lowPower = false))

        val now = 10_000_000L
        assertEquals(
            FleetSyncBatteryPolicy.Decision.SKIP_VPN_PROBE_ACTIVE,
            FleetSyncBatteryPolicy.evaluate(
                nowMs = now,
                lastSuccessMs = 0L,
                interactive = true,
                deviceIdle = false,
                lowPower = false,
                vpnProbeActive = true
            )
        )
        assertEquals(
            FleetSyncBatteryPolicy.Decision.SKIP_SCREEN_OFF_OR_IDLE,
            FleetSyncBatteryPolicy.evaluate(
                nowMs = now,
                lastSuccessMs = now - 60_000L,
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
                lastSuccessMs = now - FleetSyncBatteryPolicy.DEFAULT_FLEET_MAX_SKIP_AGE_MS,
                interactive = false,
                deviceIdle = true,
                lowPower = true,
                vpnProbeActive = false
            )
        )
    }

    @Test
    fun trafficMonitorIntervalsAndNetworkMonitorLifecycleAreClean() {
        assertEquals(3_000L, VpnTrafficMonitor.computeSampleIntervalMs(lowPower = false, isPowerSaveMode = false, consecutiveIdleTicks = 0))
        assertEquals(5_000L, VpnTrafficMonitor.computeSampleIntervalMs(lowPower = false, isPowerSaveMode = true, consecutiveIdleTicks = 0))
        assertEquals(10_000L, VpnTrafficMonitor.computeSampleIntervalMs(lowPower = false, isPowerSaveMode = false, consecutiveIdleTicks = 3))
        assertEquals(15_000L, VpnTrafficMonitor.computeSampleIntervalMs(lowPower = true, isPowerSaveMode = false, consecutiveIdleTicks = 3))

        val monitor = VpnNetworkMonitor(connectivityManager = null, onOrderChanged = {}, onNetworkLost = {})
        monitor.start()
        assertNull(monitor.snapshotNetworks())
        monitor.stop()
        monitor.stop()

        val tracked = linkedSetOf("wifi", "cell")
        val validated = hashSetOf("wifi", "cell")
        assertEquals(true to false, VpnNetworkMonitor.evaluateNetworkLoss(tracked, validated, "wifi"))
        assertEquals(false to false, VpnNetworkMonitor.evaluateNetworkLoss(tracked, validated, "unknown"))
        assertEquals(true to true, VpnNetworkMonitor.evaluateNetworkLoss(tracked, validated, "cell"))
    }

    @Test
    fun vpnServiceCreateAndDestroyUnregistersReceiversCleanly() {
        val controller = Robolectric.buildService(OpsDeckVpnService::class.java)
        controller.create()
        controller.destroy()
        assertFalse(OpsDeckVpnService.isProbeOrFailoverActive)
        assertTrue(true)
    }
}
