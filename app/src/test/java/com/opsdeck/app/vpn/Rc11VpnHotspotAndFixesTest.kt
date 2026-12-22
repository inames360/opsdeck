package com.opsdeck.app.vpn

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.google.gson.Gson
import com.opsdeck.app.config.SectionMappers
import com.opsdeck.app.model.AppContainer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class Rc11VpnHotspotAndFixesTest {

    private val ctx: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun classifyAndSortAddressesFiltersExcludedAndOrdersHotspotFirst() {
        val raw = listOf(
            RawInterfaceAddress("lo", "127.0.0.1", isUp = true, isLoopback = true),
            RawInterfaceAddress("tun0", "10.0.0.2", isUp = true),
            RawInterfaceAddress("xray0", "10.0.0.3", isUp = true),
            RawInterfaceAddress("wg0", "10.0.0.4", isUp = true),
            RawInterfaceAddress("tailscale0", "10.0.0.5", isUp = true),
            RawInterfaceAddress("rmnet_data0", "10.0.0.6", isUp = true),
            RawInterfaceAddress("v4-rmnet0", "10.0.0.7", isUp = true),
            RawInterfaceAddress("ccmni0", "10.0.0.8", isUp = true),
            RawInterfaceAddress("pdp0", "10.0.0.9", isUp = true),
            RawInterfaceAddress("wwan0", "10.0.0.10", isUp = true),
            RawInterfaceAddress("clat4", "10.0.0.11", isUp = true),
            RawInterfaceAddress("dummy0", "10.0.0.12", isUp = true),
            RawInterfaceAddress("ap0", "192.168.43.1", isUp = false),
            RawInterfaceAddress("wlan0", "203.0.113.10", isUp = true),
            RawInterfaceAddress("eth0", "198.51.100.1", isUp = true),
            RawInterfaceAddress("wlan0", "169.254.1.1", isUp = true),
            RawInterfaceAddress("wlan0", "192.168.1.25", isUp = true),
            RawInterfaceAddress("eth0", "172.16.0.10", isUp = true),
            RawInterfaceAddress("rndis0", "192.168.42.129", isUp = true),
            RawInterfaceAddress("wlan1", "192.168.43.1", isUp = true),
            RawInterfaceAddress("ap0", "192.168.43.1", isUp = true)
        )

        val result = VpnLanShareHelper.classifyAndSortAddresses(raw)
        assertEquals(
            listOf(
                LanShareAddress("192.168.43.1", "ap0", LanInterfaceKind.HOTSPOT),
                LanShareAddress("192.168.42.129", "rndis0", LanInterfaceKind.USB_TETHER),
                LanShareAddress("172.16.0.10", "eth0", LanInterfaceKind.ETHERNET),
                LanShareAddress("192.168.1.25", "wlan0", LanInterfaceKind.WIFI_LAN)
            ),
            result
        )
        assertTrue(VpnLanShareHelper.isRfc1918Ipv4("10.20.30.40"))
        assertTrue(VpnLanShareHelper.isRfc1918Ipv4("172.31.255.1"))
        assertFalse(VpnLanShareHelper.isRfc1918Ipv4("192.0.2.1"))
        assertFalse(VpnLanShareHelper.isRfc1918Ipv4("192.168.1.999"))
        assertFalse(VpnLanShareHelper.isRfc1918Ipv4("not-an-ip"))
    }

    @Test
    fun sectionMappersRoundTripsAllowLanProxyAndDefaultsOmittedKeyToFalse() {
        val prefs = AppContainer.get(ctx).securityPreferences
        val (enabledData, enabledSecret) = SectionMappers.vpnToSection(VpnSettings(allowLanProxy = true))
        val restoredEnabled = SectionMappers.sectionToVpn(
            data = enabledData,
            secret = enabledSecret,
            existing = VpnSettings(),
            sanitize = prefs::sanitizeDecodedVpnSettings
        ).settings
        assertTrue(restoredEnabled.allowLanProxy)

        val (disabledData, disabledSecret) = SectionMappers.vpnToSection(VpnSettings(allowLanProxy = false))
        val restoredDisabled = SectionMappers.sectionToVpn(
            data = disabledData,
            secret = disabledSecret,
            existing = VpnSettings(allowLanProxy = true),
            sanitize = prefs::sanitizeDecodedVpnSettings
        ).settings
        assertFalse(restoredDisabled.allowLanProxy)

        val legacy = Gson().fromJson("""{"adBlockEnabled":true}""", VpnSettings::class.java)
        assertFalse(prefs.sanitizeDecodedVpnSettings(legacy).allowLanProxy)
        assertFalse(VpnSettings().allowLanProxy)
    }

    @Test
    fun connectedStatusMessageIncludesLanPortOnlyWhenActive() {
        val tunNoLan = VpnCoreLaunchSupport.connectedStatusMessage(
            isAdBlockOnly = false,
            isProxyOnly = false,
            routingMode = VpnRoutingMode.GLOBAL_NO_ROUTING,
            adBlockOn = true,
            lowPower = false
        )
        assertFalse(tunNoLan.contains("LAN :"))

        val tunWithLan = VpnCoreLaunchSupport.connectedStatusMessage(
            isAdBlockOnly = false,
            isProxyOnly = false,
            routingMode = VpnRoutingMode.GLOBAL_NO_ROUTING,
            adBlockOn = true,
            lowPower = false,
            lanHttpPort = 10809
        )
        assertTrue(tunWithLan.endsWith(" · LAN :10809"))

        val proxyWithLan = VpnCoreLaunchSupport.connectedStatusMessage(
            isAdBlockOnly = false,
            isProxyOnly = true,
            routingMode = VpnRoutingMode.BYPASS_LAN_AND_CN,
            adBlockOn = false,
            lowPower = true,
            lanHttpPort = 10809
        )
        assertTrue(proxyWithLan.startsWith("Proxy Only (:10808/:10809) · "))
        assertTrue(proxyWithLan.endsWith(" · LAN :10809"))

        val adOnlyWithLan = VpnCoreLaunchSupport.connectedStatusMessage(
            isAdBlockOnly = true,
            isProxyOnly = false,
            routingMode = VpnRoutingMode.GLOBAL_NO_ROUTING,
            adBlockOn = true,
            lowPower = true,
            lanHttpPort = 10809
        )
        assertEquals("Block Ad Only · Direct internet (no VPN proxy) · LAN :10809", adOnlyWithLan)
    }

    @Test
    fun proxyOnlyTrafficTrackerDoesNotDoubleSubtractProxyBytes() {
        val tracker = VpnTrafficTracker(0L, 0L, 0L, 0L, 0L, hasTunInterface = false)
        // Without tun0, 2000B proxy traffic counts once in UID and once in total TrafficStats; 500B is bypassed direct.
        val sample = tracker.recordSample(
            nowUidRx = 2000L,
            nowUidTx = 0L,
            nowTotRx = 2500L,
            nowTotTx = 0L,
            xrayProxyRxDelta = 2000L,
            xrayProxyTxDelta = 0L,
            xrayDirectRxDelta = 0L,
            xrayDirectTxDelta = 0L,
            nowMs = 1_000L
        )
        assertEquals(2000L, sample.proxyRxBytesPerSec)
        assertEquals(500L, sample.directRxBytesPerSec)
        assertEquals(500L, sample.directTotalRxBytes)
    }

    @Test
    fun canonicalProfileKeyDistinguishesCdnPathsAndSniWhileIgnoringRemarks() {
        val base = "vless://11111111-2222-3333-4444-555555555555@198.51.100.10:443?type=ws&security=tls&sni=a.example.net&host=a.example.net&path=%2Falpha#One"
        val renamed = "vless://11111111-2222-3333-4444-555555555555@198.51.100.10:443?type=ws&security=tls&sni=a.example.net&host=a.example.net&path=%2Falpha#Two"
        val otherPath = "vless://11111111-2222-3333-4444-555555555555@198.51.100.10:443?type=ws&security=tls&sni=a.example.net&host=a.example.net&path=%2Fbeta#Beta"
        val otherSni = "vless://11111111-2222-3333-4444-555555555555@198.51.100.10:443?type=ws&security=tls&sni=b.example.net&host=a.example.net&path=%2Falpha#B"

        assertEquals(VpnSubscriptionImporter.canonicalProfileKey(base), VpnSubscriptionImporter.canonicalProfileKey(renamed))
        assertTrue(VpnSubscriptionImporter.canonicalProfileKey(base) != VpnSubscriptionImporter.canonicalProfileKey(otherPath))
        assertTrue(VpnSubscriptionImporter.canonicalProfileKey(base) != VpnSubscriptionImporter.canonicalProfileKey(otherSni))
    }

    @Test
    fun widgetAndTunnelPlanDistinguishAdBlockOnlyAndProxyOnlyModes() {
        val adBlockSnap = VpnRuntimeSnapshot(
            state = VpnConnectionState.CONNECTED,
            activeProfileId = OpsDeckVpnService.PROFILE_ID_ADBLOCK_ONLY,
            activeProfileName = "Block Ad Only",
            health = VpnHealth.OK
        )
        assertEquals(
            "AdBlock Active" to "Direct internet (no VPN)",
            VpnStatusWidgetProvider.formatWidgetStatus(adBlockSnap, "")
        )

        val proxyProfile = VpnProfile(
            id = "p1",
            name = "Proxy",
            vlessUri = "vless://11111111-2222-3333-4444-555555555555@198.51.100.10:443?security=tls#Proxy"
        )
        val proxyPlan = TunnelRouter.plan(
            VpnSettings(profiles = listOf(proxyProfile), activeProfileId = "p1", tunnelMode = VpnTunnelMode.PROXY_ONLY, perAppMode = PerAppProxyMode.ONLY_SELECTED, selectedAppPackages = listOf("com.example.app")),
            proxyProfile,
            isAdBlockOnly = false
        )
        assertEquals("Local Proxy", proxyPlan.scopeSummary)

        val tunPlan = TunnelRouter.plan(
            VpnSettings(profiles = listOf(proxyProfile), activeProfileId = "p1", tunnelMode = VpnTunnelMode.TUN_VPN, perAppMode = PerAppProxyMode.ONLY_SELECTED, selectedAppPackages = listOf("com.example.app")),
            proxyProfile,
            isAdBlockOnly = false
        )
        assertEquals("Only 1 app(s)", tunPlan.scopeSummary)
    }

    @Test
    fun sanitizeDecodedVpnSettingsRejectsLoopbackAndPrivateProbeUrls() {
        val prefs = AppContainer.get(ctx).securityPreferences
        listOf(
            """{"probeTestUrl":"http://localhost/generate_204"}""",
            """{"probeTestUrl":"http://192.168.1.1/generate_204"}""",
            """{"probeTestUrl":"file:///etc/passwd"}"""
        ).forEach { json ->
            val decoded = Gson().fromJson(json, VpnSettings::class.java)
            assertEquals(VpnServerSwitchEngine.DEFAULT_PROBE_URL, prefs.sanitizeDecodedVpnSettings(decoded).probeTestUrl)
        }
        val valid = Gson().fromJson("""{"probeTestUrl":"https://connectivitycheck.gstatic.com/generate_204"}""", VpnSettings::class.java)
        assertEquals("https://connectivitycheck.gstatic.com/generate_204", prefs.sanitizeDecodedVpnSettings(valid).probeTestUrl)
    }
}
