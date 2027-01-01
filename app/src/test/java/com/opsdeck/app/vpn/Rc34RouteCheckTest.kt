package com.opsdeck.app.vpn

import com.google.gson.JsonParser
import com.opsdeck.app.vpn.VpnRouteChecker.Companion.checkedWays
import java.net.ServerSocket
import kotlin.concurrent.thread
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The servers of "Different routes" are checked, and another one stands in for a server that fails. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class Rc34RouteCheckTest {
    private fun server(id: String, country: String) = VpnProfile(
        id = id, name = id, countryCode = country, vlessUri = "vless://11111111-2222-3333-4444-555555555555@$id.example.net:443?security=tls&type=ws&sni=$id.example.net"
    )
    private val main = server("main", "FR")
    private var settings = VpnSettings(
        profiles = listOf(main, server("jp1", "JP"), server("jp2", "JP"), server("sg1", "SG"), server("hk1", "HK")), activeProfileId = "main", trafficRoutesEnabled = true,
        trafficRoutes = listOf(TrafficRoute(TrafficKind.AI, "JP"), TrafficRoute(TrafficKind.HONG_KONG, "HK"), TrafficRoute(TrafficKind.CHINA, TrafficRoute.DIRECT))
    )

    /** Outbounds of the running core that carry no traffic. */
    private val dead = mutableSetOf<String>()
    /** Servers that answer a fresh connection. */
    private var fresh = setOf<String>()
    private var network = true
    private var canSwitch = true
    private var inTunnel = true
    private var tests = 0
    private val lost = mutableListOf<String>()
    private val restarts = mutableListOf<String>()
    private val moves = mutableListOf<String>()
    private val told = mutableListOf<String>()
    private var status = RouteStatus()
    private val requests = Channel<Boolean>(Channel.CONFLATED)
    private val names = settings.profiles.associate { (if (it.id == "main") "proxy" else TrafficRouteTags.serverTag(it.id)) to it.id }
    private fun nameOf(tag: String) = names[tag] ?: tag

    private fun TestScope.checker() = VpnRouteChecker(
        clock = { 1_700_000_000_000L + testScheduler.currentTime }, isScreenOn = { true }, isNetworkAvailable = { network },
        readSettings = { settings }, saveDelays = {},
        testServers = { list -> list.associate { it.id to if (it.id in fresh) 50L else VpnServerSwitchEngine.DELAY_UNREACHABLE } },
        testOutbound = { tests++; if (!inTunnel) RouteAnswer.NOT_IN_TUNNEL else if (nameOf(it) in dead) RouteAnswer.NONE else RouteAnswer.OK },
        useOutbound = { switch, tag -> if (canSwitch) told += "$switch ${nameOf(tag)}"; canSwitch },
        learnLost = { lost += it }
    )

    private fun TestScope.session(checker: VpnRouteChecker) = backgroundScope.launch {
        checker.run("main", requests, { status = it }, { moves += "${it.kind} ${it.to?.server?.id ?: "direct"}" }, { server, country, _ -> restarts += "$country ${server.id}" })
    }.also { pass(20_000L) }

    private fun TestScope.pass(ms: Long) {
        advanceTimeBy(ms)
        runCurrent()
    }

    @Test
    fun `working routes stay where they are`() = runTest {
        session(checker())
        assertEquals("the core is told its first servers, whatever order it started with", listOf("route-ai jp1", "route-hk hk1"), told)
        pass(3_600_000L)
        assertTrue(restarts.isEmpty() && moves.isEmpty())
        assertEquals(RouteStatus(), status)
        assertTrue("$tests", tests in 50..70)
    }

    @Test
    fun `AI goes to the next server, then to another country, and comes back when the first is steady`() = runTest {
        session(checker())
        dead += "jp1"
        pass(130_000L)
        assertEquals(listOf("AI jp2"), moves)
        assertEquals("the same country is no stand-in", emptyList<RouteStandIn>(), status.standIns)
        dead += "jp2"
        pass(130_000L)
        assertEquals("AI sg1", moves.last())
        assertEquals(listOf(RouteStandIn(TrafficKind.AI, "JP", "SG")), status.standIns)
        assertEquals(listOf("jp1", "jp2"), lost)
        dead -= "jp1"
        pass(125_000L)
        assertEquals("one good test is not steady", "AI sg1", moves.last())
        dead += "jp1"
        pass(60_000L)
        dead -= "jp1"
        pass(400_000L)
        assertEquals("AI jp1", moves.last())
        assertEquals(3, moves.size)
        assertEquals(RouteStatus(), status)
        assertTrue("the tunnel never restarted", restarts.isEmpty())
    }

    @Test
    fun `Hong Kong with its only server down uses the main server in the mainland and goes direct elsewhere`() = runTest {
        dead += "hk1"
        val inMainland = session(checker())
        assertEquals(listOf(RouteStandIn(TrafficKind.HONG_KONG, "HK", TrafficRoute.MAIN_SERVER)), status.standIns)
        inMainland.cancel()
        settings = settings.copy(restDirect = true)
        session(checker())
        assertEquals(listOf(RouteStandIn(TrafficKind.HONG_KONG, "HK", TrafficRoute.DIRECT)), status.standIns)
        assertEquals("route-hk direct", told.last())
        dead -= "hk1"
        pass(400_000L)
        assertEquals("HONG_KONG hk1", moves.last())
    }

    @Test
    fun `only the chosen countries stays strict, and with every server down AI is never sent direct`() = runTest {
        settings = settings.copy(onlyChosenCountries = true, restDirect = true)
        dead += listOf("jp1", "jp2", "hk1")
        val strict = session(checker())
        assertEquals(RouteStatus(down = listOf("JP", "HK")), status)
        assertTrue(moves.isEmpty() && restarts.isEmpty())
        strict.cancel()
        settings = settings.copy(onlyChosenCountries = false)
        dead += listOf("sg1", "main")
        session(checker())
        assertEquals(listOf("JP"), status.down)
        assertEquals(listOf("HONG_KONG direct"), moves)
        dead.clear()
        pass(600_000L)
        assertEquals("everything recovers by itself", RouteStatus(), status)
    }

    @Test
    fun `a phone without internet changes nothing`() = runTest {
        settings = settings.copy(restDirect = true)
        dead += names.values + "direct"
        val checker = checker()
        session(checker)
        assertTrue("Hong Kong does not go direct when direct fails too", moves.isEmpty() && lost.isEmpty())
        network = false
        requests.trySend(true)
        pass(20_000L)
        assertTrue(moves.isEmpty() && restarts.isEmpty())
        network = true
        inTunnel = false
        requests.trySend(true)
        pass(20_000L)
        assertEquals("routes the tunnel does not have yet are no failure", RouteStatus(), status)
    }

    @Test
    fun `a new tunnel starts on the way that worked last`() = runTest {
        val checker = checker()
        val first = session(checker)
        dead += listOf("jp1", "jp2")
        pass(130_000L)
        first.cancel()
        told.clear()
        val second = session(checker)
        assertEquals("route-ai sg1", told[0])
        second.cancel()
        dead.clear()
        session(checker)
        assertEquals("and goes back at once, because nothing is cut", "AI jp1", moves.last())
    }

    @Test
    fun `a new tunnel starts on a server that answered last time and returns after one good test`() = runTest {
        val gone = settings.profiles.map { if (it.countryCode == "JP") it.copy(lastRealDelayMs = VpnServerSwitchEngine.DELAY_UNREACHABLE) else it }
        settings = settings.copy(profiles = gone)
        val started = settings.trafficRouteRules(main, emptyMap(), "x").first().exit as RouteExit.Servers
        assertEquals("the core starts there without being told", "sg1", nameOf(started.servers[0].tag))
        session(checker())
        assertEquals("route-ai sg1", told[0])
        assertEquals(listOf("AI jp1"), moves)
    }

    @Test
    fun `the tunnel restarts only when nothing gets through but a server answers, and not forever`() = runTest {
        dead += names.values
        fresh = setOf("sg1")
        val checker = checker()
        repeat(6) {
            session(checker).cancel()
            pass(VpnHealthPolicy.SWITCH_COOLDOWN_MS)
        }
        assertEquals(listOf("JP sg1", "JP sg1"), restarts)
        assertEquals(listOf("JP", "HK"), status.down)
    }

    @Test
    fun `without the control interface a working stand-in is reached by a restart`() = runTest {
        canSwitch = false
        dead += listOf("jp1", "jp2")
        fresh = setOf("sg1")
        session(checker())
        assertEquals(listOf("JP sg1"), restarts)
    }

    @Test
    fun `a route that only has the main server is checked with the tunnel`() {
        val strict = settings.copy(onlyChosenCountries = true)
        assertEquals(listOf("JP", "HK"), strict.checkedWays(main).map { it.country })
        assertEquals(listOf("JP"), strict.checkedWays(settings.profiles[4]).map { it.country })
        assertEquals("nobody else checks it while the rest goes direct", 2, strict.copy(restDirect = true).checkedWays(settings.profiles[4]).size)
        assertTrue(settings.copy(trafficRoutesEnabled = false).checkedWays(main).isEmpty())
        assertTrue(settings.usesMainServer && !settings.copy(restDirect = true).usesMainServer)
        assertTrue(settings.copy(restDirect = true).withRoute(TrafficRoute(TrafficKind.AI, TrafficRoute.MAIN_SERVER)).usesMainServer)
    }

    @Test
    fun `the core sends each test through its own server before any other rule`() {
        fun json(user: String) = XrayConfigBuilder.buildXrayConfigJson(
            vlessUri = main.vlessUri, localHttpProxyUser = user, localHttpProxyPassword = "pw", hasGeoData = true,
            trafficRoutes = settings.copy(restDirect = true).trafficRouteRules(main, emptyMap(), "x"), restDirect = true
        )
        val rules = JsonParser.parseString(json("sbx")).asJsonObject.getAsJsonObject("routing").getAsJsonArray("rules").map { it.asJsonObject }
        listOf("jp1", "jp2", "sg1", "hk1").map(TrafficRouteTags::serverTag).plus(listOf("proxy", "direct")).forEach { tag ->
            val login = rules.indexOfFirst { it.has("user") && it.getAsJsonArray("user")[0].asString == TrafficRouteTags.loginFor(tag) }
            assertTrue("$tag before the ad rules", login >= 0 && login < rules.indexOfFirst { it.has("domain") })
            assertEquals(tag, TrafficRouteTags.split(rules[login].get("outboundTag").asString).second)
        }
    }

    @Test
    fun `the control message has the fields the core expects`() {
        assertEquals("000000000a0a02616912046a702d31", XrayRouteControl.grpcMessage("ai", "jp-1").joinToString("") { "%02x".format(it) })
        assertFalse("no core runs", XrayRouteControl.use(OpsDeckVpnService.LocalHttpProxyEndpoint(1, "sbx", "pw"), "route-ai", "direct"))
    }

    @Test
    fun `the answer of the local proxy is read`() {
        fun answerTo(reply: String): RouteAnswer = ServerSocket(0).use { listener ->
            thread {
                listener.accept().use {
                    it.getInputStream().read(ByteArray(2_000))
                    it.getOutputStream().write(reply.toByteArray())
                }
            }
            VpnRouteChecker.testOnce(OpsDeckVpnService.LocalHttpProxyEndpoint(listener.localPort, "sbx", "pw"), "route-s-1", "http://www.example.com/")
        }
        assertEquals(RouteAnswer.OK, answerTo("HTTP/1.1 204 No Content\r\n\r\n"))
        assertEquals(RouteAnswer.NONE, answerTo("HTTP/1.1 503 Service Unavailable\r\n\r\n"))
        assertEquals(RouteAnswer.NOT_IN_TUNNEL, answerTo("HTTP/1.1 407 Proxy Authentication Required\r\n\r\n"))
        assertEquals(RouteAnswer.NONE, answerTo(""))
    }
}
