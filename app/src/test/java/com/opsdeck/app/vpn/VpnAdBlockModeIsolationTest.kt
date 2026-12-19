package com.opsdeck.app.vpn

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Guards the three tunnel modes against each other:
 * VPN Only, Block Ad Only and VPN + AdBlock.
 */
class VpnAdBlockModeIsolationTest {

    private val adBlockId = OpsDeckVpnService.PROFILE_ID_ADBLOCK_ONLY

    @Test
    fun explicitAdBlockOnlyIdAlwaysStartsBlockAdOnly() {
        assertTrue(TunnelRouter.isAdBlockOnlyStart(adBlockId, adBlockOnlyMode = false))
        assertTrue(TunnelRouter.isAdBlockOnlyStart(adBlockId, adBlockOnlyMode = true))
    }

    @Test
    fun profileLessStartKeepsSavedBlockAdOnlyMode() {
        // Always-on VPN / system restart starts the service with no profile id.
        assertTrue(TunnelRouter.isAdBlockOnlyStart(null, adBlockOnlyMode = true))
        assertFalse(TunnelRouter.isAdBlockOnlyStart(null, adBlockOnlyMode = false))
    }

    @Test
    fun explicitProfileStartLeavesBlockAdOnly() {
        assertFalse(TunnelRouter.isAdBlockOnlyStart("profile-1", adBlockOnlyMode = true))
    }

    @Test
    fun blockAdOnlyKeepsListsWithoutTurningOnVpnAdBlock() {
        val adBlockOnly = VpnSettings(adBlockEnabled = false, adBlockOnlyMode = true)
        assertTrue(adBlockOnly.usesAdBlockLists())
        // VPN Only must stay VPN Only after Block Ad Only was used.
        assertFalse(adBlockOnly.effectiveAdBlock(null))
        assertFalse(VpnSettings(adBlockEnabled = false, adBlockOnlyMode = false).usesAdBlockLists())
    }

    @Test
    fun sourceGuards() {
        val root = File(System.getProperty("opsdeck.projectDir") ?: return)
        val sheet = File(root, "app/src/main/java/com/opsdeck/app/ui/components/VpnTunnelSheet.kt").readText()
        assertFalse(
            "Block Ad Only must not switch on the VPN's AdBlock setting",
            sheet.contains("adBlockOnlyMode = true, adBlockEnabled = true")
        )
        val home = File(root, "app/src/main/java/com/opsdeck/app/ui/dashboard/HomeFastVpnCard.kt").readText()
        assertTrue("Home Connect must honour Block Ad Only", home.contains("PROFILE_ID_ADBLOCK_ONLY"))
        val service = File(root, "app/src/main/java/com/opsdeck/app/vpn/OpsDeckVpnService.kt").readText()
        assertTrue("Reconnect must keep the old TUN until the new one is up", service.contains("stopCoreKeepTun()"))
    }

    @Test
    fun hasReadyStartTargetGuardsTileAndWidgetBeforePrepare() {
        val validUri = "vless://11111111-2222-3333-4444-555555555555@198.51.100.10:443?security=tls&sni=edge.example.net#Edge"
        val unsynced = VpnProfile(id = "p1", name = "Unsynced", vlessUri = "")
        val synced = VpnProfile(id = "p2", name = "Synced", vlessUri = validUri)

        assertFalse(TunnelRouter.hasReadyStartTarget(VpnSettings(profiles = emptyList(), adBlockOnlyMode = false)))
        assertTrue(TunnelRouter.hasReadyStartTarget(VpnSettings(profiles = emptyList(), adBlockOnlyMode = true)))

        assertFalse(
            "MANUAL_STRICT with an unsynced active profile must not steal VPN slot via prepare()",
            TunnelRouter.hasReadyStartTarget(
                VpnSettings(
                    profiles = listOf(unsynced, synced),
                    activeProfileId = "p1",
                    switchRule = VpnServerSwitchRule.MANUAL_STRICT
                )
            )
        )
        assertTrue(
            "Failover rule with a synced backup is ready to auto-pick",
            TunnelRouter.hasReadyStartTarget(
                VpnSettings(
                    profiles = listOf(unsynced, synced),
                    activeProfileId = "p1",
                    switchRule = VpnServerSwitchRule.MANUAL_FAILOVER
                )
            )
        )
        assertTrue(
            TunnelRouter.hasReadyStartTarget(
                VpnSettings(
                    profiles = listOf(unsynced, synced),
                    activeProfileId = "p2",
                    switchRule = VpnServerSwitchRule.MANUAL_STRICT
                )
            )
        )
    }
}
