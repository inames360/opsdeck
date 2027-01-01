package com.opsdeck.app.vpn

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.net.ServerSocket
import kotlin.concurrent.thread
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** 1.1.0-rc.7: what the audit of the VPN and the ad block found. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class Rc7AuditFixesTest {
    private val u = "11111111-2222-4333-8444-555555555555"
    private val pbk = "Z84J2IelR9ch3k8VtlVhhs5ycBUlXA7wHBWcBrjqnAw"
    private fun server(id: String, country: String, delay: Long = 0L) = VpnProfile(
        id = id, name = id, countryCode = country, lastRealDelayMs = delay, vlessUri = "vless://$u@$id.example.net:443?security=tls&type=ws&sni=$id.example.net"
    )
    private val main = server("main", "FR")
    private val started = VpnSettings(
        profiles = listOf(main) + (1..5).map { server("jp$it", "JP", 100L * it) } + server("hk1", "HK"), activeProfileId = "main", trafficRoutesEnabled = true,
        trafficRoutes = listOf(TrafficRoute(TrafficKind.AI, "JP"), TrafficRoute(TrafficKind.HONG_KONG, TrafficRoute.DIRECT), TrafficRoute(TrafficKind.CHINA, TrafficRoute.DIRECT))
    )

    private fun rulesOf(settings: VpnSettings) = settings.trafficRouteRules(main, emptyMap(), "")
    private fun aiServers(rules: List<TrafficRouteRule>) = (rules.first { it.kind == TrafficKind.AI }.exit as RouteExit.Servers).servers.map { it.tag }

    @Test
    fun `AI is only sent to servers the running core has, whatever changed since`() {
        val rules = rulesOf(started)
        val loaded = aiServers(rules).toSet()
        val reordered = started.copy(profiles = started.profiles.map { p -> if (p.countryCode == "JP") p.copy(lastRealDelayMs = 700L - p.lastRealDelayMs) else p })
        val changes = mapOf(
            "newer results put other servers first" to reordered,
            "another country was chosen, not applied yet" to reordered.withRoute(TrafficRoute(TrafficKind.AI, "HK")),
            "its servers were deleted" to started.copy(profiles = listOf(main, server("new", "JP", 1L)))
        )
        assertFalse("the test needs a different order", loaded.containsAll(aiServers(rulesOf(reordered))))
        changes.forEach { (name, now) ->
            runTest {
                val told = mutableListOf<String>()
                val dead = mutableSetOf<String>()
                val checker = VpnRouteChecker(
                    clock = { 1_700_000_000_000L + testScheduler.currentTime }, isScreenOn = { true }, isNetworkAvailable = { true },
                    readSettings = { now }, saveDelays = {}, testServers = { list -> list.associate { it.id to 50L } },
                    testOutbound = { if (it in dead) RouteAnswer.NONE else RouteAnswer.OK },
                    useOutbound = { switch, tag -> told += "$switch $tag"; true },
                    runningRoutes = { RunningRoutes(started, rules) }
                )
                backgroundScope.launch { checker.run("main", Channel(Channel.CONFLATED), {}, {}, { _, _, _ -> }) }
                advanceTimeBy(20_000L)
                runCurrent()
                assertTrue(name, told.isNotEmpty())
                dead += told.last().substringAfter(' ')
                advanceTimeBy(300_000L)
                runCurrent()
                assertTrue("$name: moved on after a failure: $told", told.size > 1)
                val ai = told.filter { it.startsWith("route-ai ") }.map { it.substringAfter(' ') }
                assertTrue("$name: $ai is not all in $loaded", (loaded + "proxy").containsAll(ai))
            }
        }
    }

    @Test
    fun `newer results of the servers are used, newer servers are not`() {
        val now = RunningRoutes(started, rulesOf(started)).settingsWith(listOf(server("jp1", "HK", 900L), server("new", "JP", 1L)))
        assertEquals(started.profiles.map { it.id to it.countryCode }, now.profiles.map { it.id to it.countryCode })
        assertEquals(900L, now.profiles.first { it.id == "jp1" }.lastRealDelayMs)
        assertEquals(200L, now.profiles.first { it.id == "jp2" }.lastRealDelayMs)
    }

    @Test
    fun `only the exact answer of the test page counts`() {
        fun answer(status: String): RouteAnswer = ServerSocket(0).use { page ->
            thread(isDaemon = true) {
                page.accept().use { client ->
                    val request = client.getInputStream().bufferedReader()
                    while (!request.readLine().isNullOrEmpty()) Unit
                    client.getOutputStream().apply { write("HTTP/1.1 $status\r\nContent-Length: 0\r\n\r\n".toByteArray()); flush() }
                }
            }
            VpnRouteChecker.testOnce(OpsDeckVpnService.LocalHttpProxyEndpoint(page.localPort), "x", "http://cp.example.net/generate_204")
        }
        assertEquals(RouteAnswer.OK, answer("204 No Content"))
        listOf("200 OK", "302 Found", "511 Network Authentication Required", "503 Service Unavailable").forEach { assertEquals("a Wi-Fi login page: $it", RouteAnswer.NONE, answer(it)) }
    }

    @Test
    fun `a server in a country without AI never stands in, in either spelling`() {
        listOf("HK", "HKG", "CN", "CHN", "MO", "MAC", "RU", "RUS", "BY", "IR", "KP", "SY", "CU").forEach { assertFalse(it, TrafficKind.AI.accepts(it)) }
        listOf("JP", "JPN", "US", "SG", "TW").forEach { assertTrue(it, TrafficKind.AI.accepts(it)) }
        val russian = VpnSettings(profiles = listOf(server("ru", "RU"), server("de", "DE")), activeProfileId = "ru")
        assertEquals("DE", russian.withPlace(VpnPlace.HONG_KONG).routeOf(TrafficKind.AI).target)
    }

    // Servers

    private fun xhttp(extra: String, mode: String = "auto") =
        "vless://$u@a.example.net:443?security=tls&type=xhttp&mode=$mode&extra=" + java.net.URLEncoder.encode(extra, "UTF-8")
    private fun masked(json: String) = "vless://$u@a.example.net:443?security=tls&type=tcp&fm=" + java.net.URLEncoder.encode(json, "UTF-8")
    private fun reasonOf(link: String) = VpnServerSwitchEngine.unsupportedReason(VpnProfile(id = "x", name = "x", vlessUri = link))

    @Test
    fun `damaged XHTTP and disguise settings are found before the core refuses everything`() {
        val refused = listOf(
            xhttp("""{"xmux":{"maxConnections":2,"maxConcurrency":3}}"""),
            xhttp("""{"XMUX":{"MaxConnections":"2-4","maxConcurrency":"8"}}"""),
            xhttp("""{"scMaxBufferedPosts":"30"}"""),
            xhttp("""{"xmux":{"hKeepAlivePeriod":"30"}}"""),
            xhttp("""{"noGRPCHeader":"true"}"""),
            xhttp("""{"headers":{"X-A":1}}"""),
            xhttp("""{"xPaddingBytes":"abc"}"""),
            xhttp("""{"xPaddingPlacement":"body"}"""),
            xhttp("""{"xPaddingMethod":"zero"}"""),
            xhttp("""{"uplinkHTTPMethod":"GET"}"""),
            xhttp("""{"uplinkDataPlacement":"cookie"}""", mode = "stream-up"),
            xhttp("""{"seqPlacement":"body"}"""),
            xhttp("""{"serverMaxHeaderBytes":-1}"""),
            xhttp("""{"downloadSettings":{"address":"b.example.net","port":443,"network":"xhttp","security":"tls"}}""", mode = "stream-one"),
            xhttp("""{"downloadSettings":{"address":"b.example.net","port":443,"network":"xhttp","security":"reality","realitySettings":{"publicKey":"abc"}}}"""),
            xhttp("""{"downloadSettings":{"address":"b.example.net","port":443,"network":"xhttp","security":"reality","realitySettings":{"publicKey":"$pbk","spiderX":"/%zz"}}}"""),
            masked("""{"tcp":[{"type":"unknown"}]}"""),
            masked("""{"udp":[{}]}""")
        )
        assertEquals("accepted by the app, refused by the core", emptyList<String>(), refused.filter { reasonOf(it) == null }.map { java.net.URLDecoder.decode(it, "UTF-8") })
        val taken = listOf(
            xhttp("""{"xmux":{"maxConcurrency":"16-32","maxConnections":0,"cMaxReuseTimes":"64-128","hMaxRequestTimes":600,"hKeepAlivePeriod":30}}"""),
            xhttp("""{"scMaxEachPostBytes":"500000-1000000","scMinPostsIntervalMs":30,"scMaxBufferedPosts":30,"xPaddingBytes":"100-1000","noSSEHeader":false,"headers":{"X-A":"1"}}"""),
            xhttp("""{"uplinkHTTPMethod":"GET","uplinkDataPlacement":"header"}""", mode = "packet-up"),
            xhttp("""{"downloadSettings":{"address":"b.example.net","port":443,"network":"xhttp","security":"reality","realitySettings":{"publicKey":"$pbk","shortId":"ab","spiderX":"/a"}}}"""),
            xhttp("""{"unknownField":1}"""),
            masked("""{"tcp":[{"type":"fragment","settings":{"packets":"tlshello","length":"100-200","delay":"10-20"}}]}""")
        )
        assertEquals("refused by the app, taken by the core", emptyList<String?>(), taken.mapNotNull(::reasonOf))
    }

    @Test
    fun `a page address that would end the process becomes the front page`() {
        fun spider(raw: String): String = JsonParser.parseString(
            XrayConfigBuilder.buildXrayConfigJson(vlessUri = "vless://$u@a.example.net:443?security=reality&pbk=$pbk&sid=ab&sni=a.example.net&spx=$raw")
        ).asJsonObject.getAsJsonArray("outbounds").map { it.asJsonObject }.first { it.get("tag").asString == "proxy" }
            .getAsJsonObject("streamSettings").getAsJsonObject("realitySettings").get("spiderX").asString
        assertEquals("/", spider("%2F%25zz"))
        assertEquals("/", spider("%2F%2Fb%20c%5B"))
        assertEquals("/", spider("%2Fa%0Ab"))
        assertEquals("/a?b=1", spider("%2Fa%3Fb%3D1"))
        assertEquals("/a%20b", spider("%2Fa%2520b"))
    }

    @Test
    fun `the server of a route that the core names is left out, any other error is not touched`() {
        val rules = rulesOf(started)
        val bad = aiServers(rules)[1]
        val error = IllegalStateException("failed to build outbound config with tag $bad > invalid value")
        assertEquals(bad, VpnCoreLaunchSupport.refusedRouteServer(rules, error))
        assertEquals(aiServers(rules) - bad, aiServers(VpnCoreLaunchSupport.withoutServer(rules, bad)))
        assertNull("gone already, so this cannot repeat forever", VpnCoreLaunchSupport.refusedRouteServer(VpnCoreLaunchSupport.withoutServer(rules, bad), error))
        listOf(null, IllegalStateException(), IllegalStateException("outbound config with tag proxy")).forEach { assertNull(VpnCoreLaunchSupport.refusedRouteServer(rules, it)) }
    }

    // Traffic rules

    private fun config(settings: VpnSettings, allowed: List<String> = emptyList(), blocked: List<String> = emptyList(), lan: Boolean = false): JsonObject = JsonParser.parseString(
        XrayConfigBuilder.buildXrayConfigJson(
            vlessUri = main.vlessUri, routingMode = settings.defaultRoutingMode, adBlockEnabled = true, includeGeositeAds = true, hasGeoData = true, hasGeoIpData = true,
            allowLanProxy = lan, enableTunInbound = true, customAllowedDomains = allowed, customBlockedDomains = blocked,
            trafficRoutes = rulesOf(settings), restDirect = settings.sendsRestDirect
        )
    ).asJsonObject
    private fun JsonObject.rules() = getAsJsonObject("routing").getAsJsonArray("rules").map { it.asJsonObject }
    private fun JsonObject.has(field: String, value: String) = getAsJsonArray(field)?.any { it.asString == value } == true
    private fun JsonObject.exit() = TrafficRouteTags.split((get("balancerTag") ?: get("outboundTag")).asString).second

    @Test
    fun `devices on the network cannot reach this phone through direct traffic`() {
        fun firewall(lan: Boolean) = config(started.withPlace(VpnPlace.HONG_KONG), lan = lan).getAsJsonArray("outbounds").map { it.asJsonObject }
            .filter { TrafficRouteTags.split(it.get("tag").asString).second == "direct" }.also { assertEquals("one for Hong Kong and one for China too", 3, it.size) }
            .map { it.apply { remove("tag") }.toString() }.distinct().single()
        assertTrue("a name that leads to this phone is only known when it was looked up", listOf("127.0.0.0/8", "::1/128", "0.0.0.0/8").all { it in firewall(lan = true) })
        assertFalse("127.0.0.0/8" in firewall(lan = false))
        val guard = config(started, lan = true).rules().first { it.has("domain", "domain:localhost") }
        val numeric = guard.getAsJsonArray("domain").map { it.asString }.first { it.startsWith("regexp:") }.removePrefix("regexp:").let(::Regex)
        listOf("127.1", "2130706433", "0x7f000001", "0177.1").forEach { assertTrue(it, numeric.containsMatchIn(it)) }
        listOf("example.com", "1.example.com", "a1.b2", "xn--p1ai", "163.com").forEach { assertFalse(it, numeric.containsMatchIn(it)) }
    }

    @Test
    fun `an AI site below an allowed name keeps its route`() {
        val hongKong = config(started.withPlace(VpnPlace.HONG_KONG), allowed = listOf("example.org")).rules()
        assertTrue(hongKong.any { it.exit().startsWith("allowed-") })
        val nothingElse = started.withPlace(VpnPlace.HONG_KONG).withRoute(TrafficRoute(TrafficKind.AI, TrafficRoute.DIRECT))
        assertTrue("nothing leaves another way", config(nothingElse, allowed = listOf("example.org")).rules().none { it.exit().startsWith("allowed-") })
    }

    @Test
    fun `lists against private DNS do not cut the resolvers of the app`() {
        val rules = config(started, blocked = listOf("dns.alidns.com")).rules()
        val resolver = rules.indexOfFirst { it.has("inboundTag", "dns-internal") }
        val ads = rules.indexOfFirst { it.has("domain", "domain:dns.alidns.com") && it.exit() == "block" }
        assertTrue("$resolver $ads", resolver in 0 until ads)
    }

    // Filter lists

    @Test
    fun `sites and mail links that lists only block inside other sites stay reachable`() {
        listOf("simplyhired.com", "jango.com", "urldefense.com", "t.co").forEach { assertTrue(it, AdBlockListSafety.isUnsafeListRule(it)) }
        listOf("ads.jango.com", "tanx.com", "alimama.com").forEach { assertFalse("ad hosts stay blocked: $it", AdBlockListSafety.isUnsafeListRule(it)) }
        val kept = VpnSettings().keptEmailLinkDomains
        assertTrue("$kept", kept.containsAll(listOf("rs6.net", "e.customeriomail.com", "intercom-clicks.com", "click.icptrack.com")))
    }

    @Test
    fun `AdGuard exceptions and plain names with a comment are read`() {
        val list = "||ads.example.com^\n||good.example.com^\n@@||good.example.com^|\nplain.example.net # a comment\nother.example.net"
        assertEquals(setOf("ads.example.com", "plain.example.net", "other.example.net"), AdBlockListManager.parseFilterListDomains(list).toSet())
    }

    @Test
    fun `the site check names the protection against going around the ad block`() {
        val ctx = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val on = VpnSettings(adBlockEnabled = true, strictAdBlockDnsGuard = true)
        val found = AdBlockDomainInspector.inspect(ctx, "dns.google", on)
        assertTrue("$found", "Stop apps from going around it" in found.matchedSources)
        assertFalse("Stop apps from going around it" in AdBlockDomainInspector.inspect(ctx, "dns.google", on.copy(strictAdBlockDnsGuard = false)).matchedSources)
    }
}
