package com.opsdeck.app.vpn

import com.google.gson.JsonParser
import com.opsdeck.app.vpn.VpnRouteChecker.Companion.checkedCountries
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

/** 1.0.0-rc.34: the servers of "Different routes" are checked and repaired like the main one. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class Rc34RouteCheckTest {
    private fun server(id: String, country: String) = VpnProfile(
        id = id, name = id, countryCode = country, vlessUri = "vless://11111111-2222-3333-4444-555555555555@$id.example.net:443?security=tls&type=ws&sni=$id.example.net"
    )
    private val main = server("main", "SG")
    private val settings = VpnSettings(
        profiles = listOf(main, server("jp1", "JP"), server("jp2", "JP"), server("hk1", "HK")), activeProfileId = "main", trafficRoutesEnabled = true,
        trafficRoutes = listOf(TrafficRoute(TrafficKind.AI, "JP"), TrafficRoute(TrafficKind.HONG_KONG, "HK"), TrafficRoute(TrafficKind.CHINA, TrafficRoute.DIRECT))
    )

    private val answers = mutableMapOf("JP" to RouteAnswer.OK, "HK" to RouteAnswer.OK)
    private var serverMs = mapOf("jp1" to 50L, "jp2" to 80L, "hk1" to 30L)
    private var network = true
    private var tests = 0
    private val saved = mutableMapOf<String, Long>()
    private val restarts = mutableListOf<String>()
    private var down = listOf<String>()
    private val requests = Channel<Boolean>(Channel.CONFLATED)

    private fun TestScope.checker() = VpnRouteChecker(
        clock = { 1_700_000_000_000L + testScheduler.currentTime }, isScreenOn = { true }, isNetworkAvailable = { network },
        readSettings = { settings }, saveDelays = { saved += it },
        testServers = { list -> list.associate { it.id to (serverMs[it.id] ?: VpnServerSwitchEngine.DELAY_UNREACHABLE) } },
        testRoute = { tests++; answers[it] ?: RouteAnswer.NONE }
    )

    private fun TestScope.session(checker: VpnRouteChecker) {
        backgroundScope.launch { checker.run("main", requests, { down = it }, { server, country, _ -> restarts += "$country ${server.id}" }) }
        advanceTimeBy(15_000L)
        runCurrent()
    }

    @Test
    fun `working routes are tested once per request and nothing restarts`() = runTest {
        session(checker())
        assertEquals(2, tests)
        advanceTimeBy(3_600_000L)
        assertEquals("no timer of its own", 2, tests)
        requests.trySend(true)
        runCurrent()
        assertEquals(4, tests)
        assertTrue(restarts.isEmpty() && down.isEmpty())
    }

    @Test
    fun `a dead connection to a server that answers is made again`() = runTest {
        session(checker())
        answers["JP"] = RouteAnswer.NONE
        requests.trySend(true)
        advanceTimeBy(5_000L)
        assertEquals(listOf("JP jp1"), restarts)
        assertEquals("the other server moves up by itself when the first is down", 80L, saved["jp2"])
    }

    @Test
    fun `a route without any server is shown and recovers by itself`() = runTest {
        answers["HK"] = RouteAnswer.NONE
        serverMs = serverMs - "hk1"
        session(checker())
        assertEquals(listOf("HK"), down)
        assertTrue(restarts.isEmpty())
        answers["HK"] = RouteAnswer.OK
        advanceTimeBy(120_000L)
        runCurrent()
        assertTrue(down.isEmpty())
    }

    @Test
    fun `restarting stops when it does not help`() = runTest {
        answers["JP"] = RouteAnswer.NONE
        val checker = checker()
        repeat(6) {
            session(checker)
            advanceTimeBy(VpnHealthPolicy.SWITCH_COOLDOWN_MS)
        }
        assertEquals(2, restarts.size)
        assertEquals(listOf("JP"), down)
    }

    @Test
    fun `an outage of the phone and a route the tunnel does not have are no failures`() = runTest {
        answers["JP"] = RouteAnswer.NOT_IN_TUNNEL
        session(checker())
        assertTrue(restarts.isEmpty() && down.isEmpty())
        answers["JP"] = RouteAnswer.NONE
        network = false
        requests.trySend(true)
        advanceTimeBy(5_000L)
        assertTrue(restarts.isEmpty() && down.isEmpty())
    }

    @Test
    fun `only routes with a server of their own are tested`() {
        assertEquals(listOf("JP", "HK"), settings.checkedCountries(main))
        assertEquals(listOf("HK"), settings.checkedCountries(settings.profiles[1]))
        assertTrue(settings.copy(trafficRoutesEnabled = false).checkedCountries(main).isEmpty())
    }

    @Test
    fun `the core sends the login of a route through that route before any other rule`() {
        fun json(user: String) = XrayConfigBuilder.buildXrayConfigJson(
            vlessUri = main.vlessUri, localHttpProxyUser = user, localHttpProxyPassword = "pw", hasGeoData = true,
            trafficRoutes = settings.trafficRouteRules(main, emptyMap(), "x")
        )
        val root = JsonParser.parseString(json("sbx")).asJsonObject
        val rules = root.getAsJsonObject("routing").getAsJsonArray("rules").map { it.asJsonObject }
        val login = rules.indexOfFirst { it.has("user") && it.getAsJsonArray("user")[0].asString == TrafficRouteTags.loginFor("JP") }
        assertTrue("before the ad rules", login >= 0 && login < rules.indexOfFirst { it.has("domain") })
        assertEquals("route-jp", rules[login].get("balancerTag").asString)
        assertTrue(root.toString().contains("\"user\":\"route-hk\""))
        assertFalse("no open proxy gets logins", JsonParser.parseString(json("")).asJsonObject.getAsJsonArray("inbounds").toString().contains("route-jp"))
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
            VpnRouteChecker.testOnce(OpsDeckVpnService.LocalHttpProxyEndpoint(listener.localPort, "sbx", "pw"), "route-jp", "http://www.example.com/")
        }
        assertEquals(RouteAnswer.OK, answerTo("HTTP/1.1 204 No Content\r\n\r\n"))
        assertEquals(RouteAnswer.NONE, answerTo("HTTP/1.1 503 Service Unavailable\r\n\r\n"))
        assertEquals(RouteAnswer.NOT_IN_TUNNEL, answerTo("HTTP/1.1 407 Proxy Authentication Required\r\n\r\n"))
        assertEquals(RouteAnswer.NONE, answerTo(""))
    }
}
