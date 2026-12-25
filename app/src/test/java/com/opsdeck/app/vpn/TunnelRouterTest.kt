package com.opsdeck.app.vpn

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TunnelRouterTest {

    private val uri =
        "vless://11111111-2222-3333-4444-555555555555@198.51.100.13:443?type=tcp&security=reality&sni=www.example.net&fp=chrome&pbk=FakeRealityPublicKeyForUnitTestsOnly0000000&sid=abcd#test"
    private val profile = VpnProfile(id = "p1", name = "Test", vlessUri = uri)
    private val adBlockPlaceholder = VpnProfile(id = OpsDeckVpnService.PROFILE_ID_ADBLOCK_ONLY, name = "Ads only", vlessUri = "")

    private fun settings(
        adBlockEnabled: Boolean = false,
        adBlockOnlyMode: Boolean = false,
        tunnelMode: VpnTunnelMode = VpnTunnelMode.TUN_VPN,
        perAppMode: PerAppProxyMode = PerAppProxyMode.ALL_APPS,
        apps: List<String> = emptyList()
    ) = VpnSettings(
        profiles = listOf(profile),
        activeProfileId = profile.id,
        adBlockEnabled = adBlockEnabled,
        adBlockOnlyMode = adBlockOnlyMode,
        tunnelMode = tunnelMode,
        perAppMode = perAppMode,
        selectedAppPackages = apps
    )

    @Test
    fun vpnOnlyRunsVpnEngineWithoutAdBlockEngine() {
        val plan = TunnelRouter.plan(settings(adBlockEnabled = false), profile, isAdBlockOnly = false)
        assertEquals(TunnelTrafficMode.VPN_ONLY, plan.mode)
        assertEquals(profile, plan.vpn?.profile)
        assertNull(plan.adBlock)
        assertFalse(plan.adBlockOn)
    }

    @Test
    fun vpnPlusAdBlockRunsBothEngines() {
        val plan = TunnelRouter.plan(settings(adBlockEnabled = true), profile, isAdBlockOnly = false)
        assertEquals(TunnelTrafficMode.VPN_ADBLOCK, plan.mode)
        assertEquals(profile, plan.vpn?.profile)
        assertTrue(plan.adBlockOn)
    }

    @Test
    fun profileOverrideDecidesVpnAdBlock() {
        val off = profile.copy(adBlockOverride = false)
        val plan = TunnelRouter.plan(settings(adBlockEnabled = true), off, isAdBlockOnly = false)
        assertEquals(TunnelTrafficMode.VPN_ONLY, plan.mode)
    }

    @Test
    fun adBlockOnlyHasNoVpnEngineAndAlwaysUsesTunWithLanBypass() {
        val plan = TunnelRouter.plan(
            settings(adBlockEnabled = false, adBlockOnlyMode = true, tunnelMode = VpnTunnelMode.PROXY_ONLY),
            adBlockPlaceholder,
            isAdBlockOnly = true
        )
        assertEquals(TunnelTrafficMode.ADBLOCK_ONLY, plan.mode)
        assertNull(plan.vpn)
        assertTrue(plan.adBlockOn)
        assertFalse(plan.routing.isProxyOnly)
        assertEquals(VpnRoutingMode.BYPASS_LAN_AND_PRIVATE, plan.routing.routingMode)
    }

    @Test
    fun perAppRulesAndPresetsCarryIntoEveryMode() {
        val apps = AI_ONLY_SELECTED_PRESET_PACKAGES.take(3)
        val s = settings(adBlockEnabled = true, perAppMode = PerAppProxyMode.ONLY_SELECTED, apps = apps)
        listOf(
            TunnelRouter.plan(s, profile, isAdBlockOnly = false),
            TunnelRouter.plan(s.copy(adBlockEnabled = false), profile, isAdBlockOnly = false),
            TunnelRouter.plan(s.copy(adBlockOnlyMode = true, adBlockOnlyAllApps = false), adBlockPlaceholder, isAdBlockOnly = true)
        ).forEach { plan ->
            assertEquals(PerAppProxyMode.ONLY_SELECTED, plan.apps.mode)
            assertEquals(apps, plan.apps.packages)
            assertEquals("Only 3 app(s)", plan.apps.summary)
        }
        // Default (null or true): Block Ad Only filters all apps independently of the VPN's Per-App list.
        listOf(null, true).forEach { flag ->
            val plan = TunnelRouter.plan(s.copy(adBlockOnlyMode = true, adBlockOnlyAllApps = flag), adBlockPlaceholder, isAdBlockOnly = true)
            assertEquals(PerAppProxyMode.ALL_APPS, plan.apps.mode)
            assertTrue(plan.apps.packages.isEmpty())
            assertEquals("All Apps", plan.apps.summary)
        }
    }

    @Test
    fun everyEntryPointRestoresTheSavedMode() {
        val adOnly = TunnelRouter.startRequest(settings(adBlockOnlyMode = true, tunnelMode = VpnTunnelMode.PROXY_ONLY))
        assertTrue(adOnly.isAdBlockOnly)
        assertFalse(adOnly.honorSwitchRule)
        assertTrue(adOnly.needsTun)

        val vpn = TunnelRouter.startRequest(settings(adBlockEnabled = true))
        assertEquals(profile.id, vpn.profileId)
        assertTrue(vpn.honorSwitchRule)
        assertTrue(vpn.needsTun)

        val proxyOnly = TunnelRouter.startRequest(settings(tunnelMode = VpnTunnelMode.PROXY_ONLY))
        assertFalse(proxyOnly.needsTun)
        assertTrue(TunnelRouter.needsTun(null))
    }

    @Test
    fun savedModeReflectsTheThreeModes() {
        assertEquals(TunnelTrafficMode.VPN_ONLY, TunnelRouter.savedMode(settings(adBlockEnabled = false)))
        assertEquals(TunnelTrafficMode.VPN_ADBLOCK, TunnelRouter.savedMode(settings(adBlockEnabled = true)))
        assertEquals(TunnelTrafficMode.ADBLOCK_ONLY, TunnelRouter.savedMode(settings(adBlockEnabled = false, adBlockOnlyMode = true)))
    }
}
