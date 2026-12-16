package com.opsdeck.app

import com.opsdeck.app.vpn.VpnAutoCheckInterval
import com.opsdeck.app.vpn.VpnHealthPolicy
import com.opsdeck.app.vpn.VpnNetworkMonitor
import com.opsdeck.app.vpn.VpnServerSwitchRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Cycle 1/10 (1.0.0-pre.54) regression tests for VPN core stability, TUN/Xray lifecycle,
 * captive-portal underlying-network ordering, stale-probe session guards, and clock-step resilience.
 */
class Pre54VpnCoreStabilityTest {

    private fun projectRoot(): File {
        val cwd = File(System.getProperty("user.dir") ?: ".")
        return if (File(cwd, "app/build.gradle.kts").exists()) cwd else cwd.parentFile ?: cwd
    }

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

    @Test
    fun vpnCore_usesAtomicTunOwnershipAndChecksSessionBeforePersistingSwitch() {
        val root = projectRoot()
        val svcSrc = File(root, "app/src/main/java/com/opsdeck/app/vpn/OpsDeckVpnService.kt").readText()
        assertTrue(
            "OpsDeckVpnService must own TUN PFD via AtomicReference",
            svcSrc.contains("private val tunInterfaceRef = java.util.concurrent.atomic.AtomicReference<ParcelFileDescriptor?>(null)")
        )
        assertTrue(
            "onTimedOut must only close the specific PFD it created",
            svcSrc.contains("closeTunInterface(expected = establishedPfd)")
        )

        val coordSrc = File(root, "app/src/main/java/com/opsdeck/app/vpn/VpnAutoSwitchCoordinator.kt").readText()
        val checkIdx = coordSrc.indexOf("if (!isActive || !isLiveSession(sessionId)) break")
        val persistIdx = coordSrc.indexOf("activeProfileId = if (cur.activeProfileId == activeProfileId) nextTarget.id else cur.activeProfileId")
        assertTrue("Stale-session break must exist before persisting switch target", checkIdx in 1 until persistIdx)
    }
}
