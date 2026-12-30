package com.opsdeck.app.vpn

import com.google.gson.GsonBuilder
import com.google.gson.JsonParser
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The whole configuration that the core gets, for the usual settings. A change here is wanted or a mistake: look at the
 * difference. When it is wanted, copy the new files from `app/build/vpn-config/` to `src/test/resources/vpn-config/`.
 */
class VpnConfigSnapshotTest {

    private val reality = "vless://11111111-2222-3333-4444-555555555555@198.51.100.10:443?encryption=none&security=reality" +
        "&sni=www.example.org&fp=chrome&pbk=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA&sid=0123abcd&type=tcp&flow=xtls-rprx-vision#R"
    private val webSocket = "vless://11111111-2222-3333-4444-555555555555@edge.example.net:443?encryption=none&security=tls" +
        "&sni=edge.example.net&type=ws&host=edge.example.net&path=%2Fws#W"
    private val trojan = "trojan://not-a-password@198.51.100.20:443?security=tls&sni=t.example.net&type=tcp#T"

    private val lists = VpnServiceRuntimeSupport.AdBlockRuntimeInputs(
        cachedFilterDomains = listOf("ads.example.com", "track.example.com"), hkAdFreeEnabled = false, includeGeositeAds = true,
        totalDomainCount = 2, blockedRegexPatterns = listOf("^ad[0-9]+\\.example\\.com$")
    )
    private val noAds = VpnServiceRuntimeSupport.AdBlockRuntimeInputs(emptyList(), false, false, 0)

    private fun config(
        uri: String = reality,
        settings: VpnSettings = VpnSettings(),
        mode: VpnRoutingMode = VpnRoutingMode.GLOBAL_NO_ROUTING,
        adBlockOn: Boolean = false,
        isAdBlockOnly: Boolean = false,
        isProxyOnly: Boolean = false,
        profile: VpnProfile = VpnProfile(id = "p", name = "P", vlessUri = uri),
        lanPorts: VpnServiceRuntimeSupport.LanProxyPorts = VpnServiceRuntimeSupport.LanProxyPorts(),
        routes: List<TrafficRouteRule> = emptyList(),
        standby: List<RouteServer> = emptyList()
    ) = VpnCoreLaunchSupport.buildCoreConfigJson(
        isAdBlockOnly = isAdBlockOnly, isProxyOnly = isProxyOnly, profile = profile, settings = settings, routingMode = mode,
        adBlockOn = adBlockOn, hasGeositeDat = true, adBlock = if (adBlockOn || isAdBlockOnly) lists else noAds,
        localProxy = OpsDeckVpnService.LocalHttpProxyEndpoint(20809, "app", "not-a-password", "app-ssh"),
        lanPorts = lanPorts, localSocksPort = 20808, trafficRoutes = routes, standby = standby
    )

    private val byKind = listOf(
        TrafficRouteRule(TrafficKind.AI, RouteExit.Servers(listOf(RouteServer(webSocket), RouteServer(trojan))), appIds = listOf(10_101), sites = listOf("ai.example.com")),
        TrafficRouteRule(TrafficKind.HONG_KONG, RouteExit.Servers(listOf(RouteServer(reality, isMain = true)), mayGoDirect = true)),
        TrafficRouteRule(TrafficKind.CHINA, RouteExit.Direct, sites = listOf("cn.example.com"))
    )

    /** Loaded next to the main server, to move to while the core runs. */
    private val backups = listOf(RouteServer(webSocket), RouteServer(trojan))

    private val cases: Map<String, () -> String> = mapOf(
        "all-through-the-server" to { config() },
        "with-ad-blocking" to { config(adBlockOn = true, settings = VpnSettings(customBlockedDomains = listOf("bad.example.com"), customAllowedDomains = listOf("good.example.com"))) },
        "strict-dns-and-full-power" to { config(adBlockOn = true, settings = VpnSettings(strictAdBlockDnsGuard = true, lowPowerBatteryMode = false, tunMtu = 1500)) },
        "home-network-direct" to { config(mode = VpnRoutingMode.BYPASS_LAN_AND_PRIVATE) },
        "china-direct" to { config(mode = VpnRoutingMode.BYPASS_LAN_AND_CN, adBlockOn = true) },
        "china-and-hong-kong-direct" to { config(mode = VpnRoutingMode.BYPASS_LAN_CN_HK, settings = VpnSettings(bypassGeoIpCountries = listOf("de", "jp"))) },
        "ads-only" to { config(isAdBlockOnly = true) },
        "proxy-only" to { config(isProxyOnly = true) },
        "shared-over-the-hotspot" to { config(lanPorts = VpnServiceRuntimeSupport.LanProxyPorts(10808, 10809), settings = VpnSettings(allowLanProxy = true)) },
        "websocket-over-a-cloudflare-address" to {
            config(profile = VpnProfile(id = "p", name = "P", vlessUri = webSocket, cdnAddressOverride = "192.0.2.50", cdnPortOverride = 8443))
        },
        "different-routes" to { config(routes = byKind, adBlockOn = true, settings = VpnSettings(trafficRoutesEnabled = true)) },
        "only-the-routes-use-servers" to { config(routes = byKind, settings = VpnSettings(trafficRoutesEnabled = true, restDirect = true)) },
        "trojan" to { config(uri = trojan) },
        "several-servers" to { config(standby = backups, adBlockOn = true) },
        "several-servers-and-china-direct" to { config(standby = backups, mode = VpnRoutingMode.BYPASS_LAN_AND_CN) },
        "several-servers-and-different-routes" to { config(standby = backups, routes = byKind, settings = VpnSettings(trafficRoutesEnabled = true)) },
        "several-servers-and-only-the-routes" to {
            config(standby = backups, routes = byKind.drop(1) + TrafficRouteRule(TrafficKind.AI, RouteExit.MainServer), settings = VpnSettings(trafficRoutesEnabled = true, restDirect = true))
        }
    )

    @Test
    fun `the configuration for the usual settings stays the same`() {
        val json = GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create()
        val out = File(System.getProperty("opsdeck.projectDir") ?: ".", "app/build/vpn-config").apply { mkdirs() }
        val changed = cases.filter { (name, build) ->
            val now = json.toJson(JsonParser.parseString(build())) + "\n"
            File(out, "$name.json").writeText(now)
            now != javaClass.classLoader?.getResource("vpn-config/$name.json")?.readText()?.replace("\r\n", "\n")
        }.keys
        assertEquals("Compare app/build/vpn-config/ with src/test/resources/vpn-config/", emptySet<String>(), changed)
    }

    @Test
    fun `the same settings always give the same text`() = cases.forEach { (name, build) ->
        assertEquals(name, build(), build())
        assertTrue(name, build().length > 500)
    }
}
