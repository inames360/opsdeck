package com.opsdeck.app.vpn

import com.google.gson.JsonParser
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Which servers are loaded together, and what their outbounds are called in the app and in the core. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class MainServersTest {

    private fun server(id: String, country: String = "", delay: Long = 0L, uri: String = "security=tls&type=ws&sni=$id.example.net") = VpnProfile(
        id = id, name = id, countryCode = country, lastRealDelayMs = delay,
        vlessUri = "vless://11111111-2222-3333-4444-555555555555@$id.example.net:443?$uri"
    )

    private val servers = listOf(
        server("jp1", "JP", 300L), server("jp2", "JP", 100L), server("us1", "US", 50L), server("de1", "DE", 200L), server("hk1", "HK", 10L),
        server("odd", "JP", 5L).copy(routingModeOverride = VpnRoutingMode.BYPASS_LAN_AND_CN), server("broken", "JP", 1L, uri = "security=tls&type=quic")
    )

    private fun settings(rule: VpnServerSwitchRule, active: String = "jp1") =
        VpnSettings(profiles = servers, activeProfileId = active, switchRule = rule, preferredCountryCode = "JP")

    private fun backups(settings: VpnSettings, main: String = "jp1"): List<String> {
        val planner = ServerProbePlanner({ 1_000L }, { _, _ -> emptyMap() })
        return MainServerSwitch.backupsFor(settings, servers.first { it.id == main }) { planner.likelyNext(settings, main, ServerExperience()) }.map { it.id }
    }

    private fun tag(id: String) = TrafficRouteTags.serverTag(id)

    @Before
    fun setUp() {
        MainServerSwitch.isOnOverride = true
    }

    @After
    fun tearDown() {
        MainServerSwitch.isOnOverride = null
        MainServerSwitch.loaded = null
    }

    @Test
    fun `the backups are the servers that the automatic change would try`() {
        assertEquals("three, the quickest first", listOf("hk1", "us1", "jp2"), backups(settings(VpnServerSwitchRule.MANUAL_FAILOVER)))
        assertEquals("without Hong Kong and China", listOf("us1", "jp2", "de1"), backups(settings(VpnServerSwitchRule.MANUAL_FAILOVER).copy(autoSwitchSkipHkCn = true)))
        assertEquals("only the chosen country", listOf("jp2"), backups(settings(VpnServerSwitchRule.COUNTRY_BEST)))
        assertEquals("the chosen country first", listOf("jp2", "hk1", "us1"), backups(settings(VpnServerSwitchRule.COUNTRY_FALLBACK_GLOBAL)))
        assertEquals("never leaves its server", emptyList<String>(), backups(settings(VpnServerSwitchRule.MANUAL_STRICT)))
    }

    @Test
    fun `the user's own server is loaded first while a backup runs`() {
        assertEquals(listOf("jp1", "hk1", "us1"), backups(settings(VpnServerSwitchRule.MANUAL_FAILOVER), main = "jp2"))
        assertEquals(listOf("jp1"), backups(settings(VpnServerSwitchRule.MANUAL_STRICT), main = "jp2"))
    }

    @Test
    fun `no backups while the switch is off or nothing uses the main server`() {
        assertEquals(emptyList<String>(), backups(settings(VpnServerSwitchRule.MANUAL_FAILOVER).copy(trafficRoutesEnabled = true, restDirect = true)))
        MainServerSwitch.isOnOverride = false
        assertEquals(emptyList<String>(), backups(settings(VpnServerSwitchRule.MANUAL_FAILOVER)))
    }

    @Test
    fun `a move needs a loaded server and the settings of the start`() {
        val start = settings(VpnServerSwitchRule.MANUAL_FAILOVER)
        val loaded = MainServers(start, "jp1", setOf("jp2", "us1"))
        fun mayMove(id: String, now: VpnSettings = start) = loaded.canMoveTo(servers.first { it.id == id }, now)
        assertTrue(mayMove("jp2"))
        assertFalse("in use, so this asks for a new connection", mayMove("jp1"))
        assertFalse("not loaded", mayMove("de1"))
        val results = start.copy(activeProfileId = "us1", profiles = servers.map { it.copy(lastRealDelayMs = 77L, lastDelayCheckedAtMs = 9L) })
        assertTrue("only the choice and the results changed", mayMove("jp2", results))
        listOf(
            start.copy(customBlockedDomains = listOf("bad.example.com")),
            start.copy(adBlockLastUpdatedMs = 5L),
            start.copy(perAppMode = PerAppProxyMode.ONLY_SELECTED),
            start.copy(profiles = servers.map { if (it.id == "jp2") it.copy(vlessUri = servers[2].vlessUri) else it })
        ).forEach { assertFalse(mayMove("jp2", it)) }
        loaded.onMoved("jp2")
        assertTrue("back to the first one", mayMove("jp1"))
        assertFalse(mayMove("jp2"))
    }

    @Test
    fun `proxy is always the main server in use`() {
        val loaded = MainServers(VpnSettings(), "jp1", setOf("jp2"))
        fun names() = listOf("proxy", tag("jp1"), tag("jp2"), "direct").map { loaded.tagInCore(it) to loaded.tagInApp(it) }
        assertEquals(listOf("proxy" to "proxy", "proxy" to tag("jp1"), tag("jp2") to tag("jp2"), "direct" to "direct"), names())
        loaded.onMoved("jp2")
        assertEquals(listOf(tag("jp2") to tag("jp1"), "proxy" to tag("jp1"), tag("jp2") to "proxy", "direct" to "direct"), names())
        loaded.onMoved("jp1")
        assertEquals("proxy" to "proxy", loaded.tagInCore("proxy") to loaded.tagInApp("proxy"))
    }

    @Test
    fun `after a move the counters and the log are about the new server`() {
        MainServerSwitch.loaded = MainServers(VpnSettings(), "jp1", setOf("jp2")).apply { onMoved("jp2") }
        val stats = XrayCoreBridge.parseOutboundStatsRaw("proxy,downlink,100;${tag("jp2")},downlink,30;${tag("jp2")},uplink,4;direct,downlink,1")
        assertEquals("both used the VPN", 130L, stats.proxyRxBytes)
        assertEquals("the server from before no longer proves that the main one works", 100L, stats.routedRxBytes)
        assertEquals(mapOf(tag("jp1") to OutboundBytes(received = 100L), "proxy" to OutboundBytes(received = 30L, sent = 4L)), stats.servers)
        fun serverOf(tag: String) = BlockedSiteLog.serverOfConnection("[Info] [1] app/dispatcher: taking detour [$tag] for [tcp:a.example.net:443]")
        assertEquals("proxy", serverOf(tag("jp2")))
        assertEquals(tag("jp1"), serverOf("proxy"))
        assertEquals(null, serverOf("direct"))
    }

    @Test
    fun `a backup that the core refuses is left out`() = runTest {
        val texts = mutableListOf<Int>()
        val (result, servers) = VpnCoreLaunchSupport.startWithoutRefusedServers(LoadedServers(emptyList(), servers.take(3)), servers) { now ->
            texts += now.backups.size
            if (now.backups.size < 3) Result.success(Unit)
            else Result.failure(IllegalStateException("failed to build outbound config with tag ${tag("jp2")} > bad key"))
        }
        assertTrue(result.isSuccess)
        assertEquals(listOf(3, 2), texts)
        assertEquals(listOf("jp1", "us1"), servers.backups.map { it.id })
        VpnEventTimeline.clear()
    }

    @Test
    fun `the routes are set again after a move and never lead to a server that is not loaded`() {
        val start = VpnSettings(
            profiles = servers.take(5), activeProfileId = "jp1", trafficRoutesEnabled = true,
            trafficRoutes = listOf(TrafficRoute(TrafficKind.AI, "JP"), TrafficRoute(TrafficKind.HONG_KONG, "HK"), TrafficRoute(TrafficKind.CHINA, TrafficRoute.DIRECT))
        )
        val rules = start.trafficRouteRules(servers.first(), emptyMap(), "")
        val main = MainServers(start, "jp1", setOf("us1"))
        MainServerSwitch.loaded = main
        fun switchesFor(mainId: String): List<String> {
            val told = mutableListOf<String>()
            runTest {
                val checker = VpnRouteChecker(
                    clock = { testScheduler.currentTime }, isScreenOn = { true }, isNetworkAvailable = { true }, readSettings = { start }, saveDelays = {},
                    testServers = { emptyMap() }, testOutbound = { if (it == tag("hk1")) RouteAnswer.NONE else RouteAnswer.OK },
                    useOutbound = { switch, outbound -> told += "$switch ${MainServerSwitch.tagInCore(outbound)}"; true },
                    runningRoutes = { RunningRoutes(start, rules, main) }
                )
                backgroundScope.launch { checker.run(mainId, Channel(Channel.CONFLATED), {}, {}, { _, _, _ -> }) }
                advanceTimeBy(60_000L)
                runCurrent()
            }
            return told
        }
        assertEquals("Hong Kong moves to the main server", "route-hk proxy", switchesFor("jp1").last())
        main.onMoved("us1")
        val after = switchesFor("us1")
        assertEquals("and to the new main server after a move", "route-hk ${tag("us1")}", after.last())
        val outbounds = JsonParser.parseString(
            XrayConfigBuilder.build(XrayConfigRequest(
                RouteServer(servers.first().vlessUri, isMain = true), AdBlockInput(enabled = false), TunnelInput(localUser = "app"),
                RoutingInput(trafficRoutes = rules), listOf(servers[2].asStandby())
            ))
        ).asJsonObject.getAsJsonArray("outbounds").map { it.asJsonObject.get("tag").asString }
        assertTrue("$after in $outbounds", outbounds.containsAll(after.map { it.substringAfter(' ') }))
    }
}
