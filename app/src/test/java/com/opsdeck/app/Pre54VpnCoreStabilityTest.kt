package com.opsdeck.app

import com.opsdeck.app.vpn.VpnAutoCheckInterval
import com.opsdeck.app.vpn.VpnHealthPolicy
import com.opsdeck.app.vpn.VpnNetworkMonitor
import com.opsdeck.app.vpn.VpnServerSwitchRule
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Cycle 1/10 (1.0.0-pre.54) regression tests for VPN core stability, TUN/Xray lifecycle,
 * captive-portal underlying-network ordering, stale-probe session guards, and clock-step resilience.
 */
class Pre54VpnCoreStabilityTest {

    @Test
    fun networkMonitor_demotesCaptivePortalBehindValidatedCellular() {
        val ordered = VpnNetworkMonitor.computeOrderedNetworks(
            tracked = listOf("wifi-captive", "cell-5g", "wifi-unvalidated"),
            activeNetwork = "wifi-captive",
            validated = setOf("cell-5g"),
            captivePortals = setOf("wifi-captive")
        )
        assertEquals(listOf("cell-5g", "wifi-unvalidated", "wifi-captive"), ordered)
    }

    @Test
    fun healthPolicy_gateAutoCheckRecoversFromBackwardWallClockStep() {
        val gate = VpnHealthPolicy.gateAutoCheck(
            rule = VpnServerSwitchRule.AUTO_BEST_MS,
            mode = VpnAutoCheckInterval.TEN_MIN,
            forced = false,
            networkChanged = false,
            coreStopped = false,
            nowMs = 100_000L,
            lastCheckAtMs = 500_000L, // clock stepped backward
            intervalMs = 15 * 60_000L,
            lastAutoSwitchAtMs = 0L
        )
        assertEquals(VpnHealthPolicy.AutoCheckGate.FULL, gate)
    }
}
