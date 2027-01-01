package com.opsdeck.app.vpn

import com.opsdeck.app.ui.vpn.MIN_OTHER_BYTES
import com.opsdeck.app.ui.vpn.shown
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Every route has its own speed, also where two of them use the same server. */
class RouteTrafficTest {
    private fun server(id: String, country: String) =
        VpnProfile(id = id, name = id, vlessUri = "trojan://not-a-password@$id.example.net:443?security=tls&type=tcp", countryCode = country)

    private val base = VpnSettings(profiles = listOf(server("jp", "JP"), server("hk", "HK")), activeProfileId = "jp")
    private val hk = TrafficRouteTags.serverTag("hk")

    @After
    fun tearDown() {
        MainServerSwitch.loaded = null
    }

    @Test
    fun `each place shows its own routes and where everything else goes`() {
        fun routes(s: VpnSettings) = s.routeTraffic().map { Triple(it.lane, it.target, it.isRest) }
        assertEquals(
            listOf(
                Triple(RouteLane.AI, "JP", false), Triple(RouteLane.HONG_KONG, "HK", false), Triple(RouteLane.CHINA, "DIRECT", false),
                Triple(RouteLane.SERVER, "VPN", true), Triple(RouteLane.DIRECT, "DIRECT", false)
            ),
            routes(base.withPlace(VpnPlace.MAINLAND))
        )
        val atHome = base.withPlace(VpnPlace.HONG_KONG)
        assertEquals(listOf(false, false, false, false, true), atHome.routeTraffic().map { it.isRest })
        assertEquals("what belongs to no route is hidden while there is none", listOf(RouteLane.AI, RouteLane.HONG_KONG, RouteLane.CHINA, RouteLane.DIRECT), atHome.routeTraffic().shown().map { it.lane })
        fun withOther(bytes: Long) = atHome.routeTraffic().map { if (it.lane == RouteLane.SERVER) it.copy(totalBytes = bytes) else it }.shown().size
        assertEquals("the tests of the servers are not worth a line", listOf(4, 5), listOf(withOther(MIN_OTHER_BYTES - 1L), withOther(MIN_OTHER_BYTES)))
        assertEquals("a kind that goes like everything else has no line", listOf(RouteLane.HONG_KONG, RouteLane.CHINA, RouteLane.SERVER),
            base.withPlace(VpnPlace.MAINLAND).withRoute(TrafficRoute(TrafficKind.AI)).routeTraffic().shown().map { it.lane })
        assertTrue(base.routeTraffic().isEmpty())
        assertTrue(atHome.copy(trafficRoutesEnabled = false).routeTraffic().isEmpty())
    }

    @Test
    fun `the counters of the core are told apart by route, and the checks of the servers see what they saw before`() {
        val delta = XrayCoreBridge.parseOutboundStatsRaw(
            "proxy,downlink,100;proxy,uplink,10;route-ai.proxy,downlink,200;route-ai.proxy,uplink,20;route-hk.$hk,downlink,300;" +
                "route-hk.direct,downlink,5;route-cn.direct,downlink,400;route-cn.direct,uplink,40;direct,downlink,7;direct-lan,downlink,3;block,downlink,9;"
        )
        assertEquals(
            mapOf(
                RouteLane.SERVER to OutboundBytes(100L, 10L), RouteLane.AI to OutboundBytes(200L, 20L), RouteLane.HONG_KONG to OutboundBytes(305L, 0L),
                RouteLane.CHINA to OutboundBytes(400L, 40L), RouteLane.DIRECT to OutboundBytes(10L, 0L)
            ),
            delta.lanes
        )
        assertEquals(600L to 415L, delta.proxyRxBytes to delta.directRxBytes)
        assertEquals(mapOf("proxy" to OutboundBytes(300L, 30L), hk to OutboundBytes(300L, 0L)), delta.servers)
        assertEquals("only other servers", 300L, delta.routedRxBytes)
    }

    @Test
    fun `speed and data are counted for each route and add up to the whole`() {
        val tracker = VpnTrafficTracker(0L, 0L, 0L, 0L, initialTimeMs = 0L, routes = base.withPlace(VpnPlace.MAINLAND).routeTraffic())
        tracker.absorbIntoTotalsOnly(1_000L, 0L, 0L, 0L, lanes = mapOf(RouteLane.AI to OutboundBytes(1_000L, 0L)))
        // 500 bytes went past the core: apps that are left out of the VPN
        val sample = tracker.recordSample(
            nowUidRx = 7_000L, nowUidTx = 0L, nowTotRx = 14_500L, nowTotTx = 0L, xrayProxyRxDelta = 6_000L, xrayProxyTxDelta = 0L,
            xrayDirectRxDelta = 1_000L, xrayDirectTxDelta = 0L, nowMs = 2_000L,
            xrayLanes = mapOf(RouteLane.AI to OutboundBytes(4_000L, 0L), RouteLane.SERVER to OutboundBytes(2_000L, 0L), RouteLane.CHINA to OutboundBytes(1_000L, 0L))
        )
        assertEquals(
            mapOf(RouteLane.AI to 2_000L, RouteLane.HONG_KONG to 0L, RouteLane.CHINA to 500L, RouteLane.SERVER to 1_000L, RouteLane.DIRECT to 250L),
            sample.routes.associate { it.lane to it.rxBytesPerSec }
        )
        assertEquals("the night counts for the data and not for the speed", 5_000L, sample.routes.first { it.lane == RouteLane.AI }.totalBytes)
        assertEquals(sample.proxyRxBytesPerSec + sample.directRxBytesPerSec, sample.routes.sumOf { it.rxBytesPerSec })
        assertEquals(sample.proxyTotalRxBytes + sample.directTotalRxBytes, sample.routes.sumOf { it.totalBytes })
    }

    @Test
    fun `a switch is sent to the outbound of its own kind, and the log of the core is understood`() {
        assertEquals("route-hk.$hk", XrayRouteControl.tagInCore("route-hk", hk))
        assertEquals("route-hk.direct", XrayRouteControl.tagInCore("route-hk", "direct"))
        fun serverOf(tag: String) = BlockedSiteLog.serverOfConnection("[Info] [1] app/dispatcher: taking detour [$tag] for [tcp:a.example.net:443]")
        assertEquals(listOf("proxy", hk, null, null), listOf("route-ai.proxy", "route-hk.$hk", "route-cn.direct", "allowed-again").map { serverOf(it) })
        // With servers that can take over from the main one, all kinds share their outbounds
        MainServerSwitch.loaded = MainServers(base, "jp", setOf("hk"))
        assertEquals(hk, XrayRouteControl.tagInCore("route-hk", hk))
        assertEquals("the server it was started with", "proxy", XrayRouteControl.tagInCore("route-ai", TrafficRouteTags.serverTag("jp")))
    }

    @Test
    fun `a server that the core refuses for a route is found by its own name`() {
        val rules = listOf(TrafficRouteRule(TrafficKind.HONG_KONG, RouteExit.Servers(listOf(RouteServer(server("hk", "HK").vlessUri, tag = hk)))))
        val error = IllegalStateException("failed to build outbound config with tag route-hk.$hk > bad key")
        assertEquals(hk, VpnCoreLaunchSupport.refusedRouteServer(rules, error))
    }

    @Test
    fun `a page without speed numbers does not hear of the routes`() {
        val moving = VpnRuntimeSnapshot(routeTraffic = base.withPlace(VpnPlace.MAINLAND).routeTraffic())
        assertEquals(VpnRuntimeSnapshot(), moving.withoutTraffic())
    }
}
