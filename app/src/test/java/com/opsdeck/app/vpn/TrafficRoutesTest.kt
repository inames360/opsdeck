package com.opsdeck.app.vpn

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.opsdeck.app.model.FleetDataRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** AI, Hong Kong and China each take their own way out, behind the same ad blocking. */
class TrafficRoutesTest {
    private val self = "com.opsdeck.app"

    private fun server(id: String, country: String, delay: Long = 50L) = VpnProfile(
        id = id, name = id, countryCode = country, lastRealDelayMs = delay,
        vlessUri = "vless://11111111-2222-3333-4444-555555555555@$id.example.net:443?security=tls&type=ws&host=$id.example.net&path=/x"
    )

    private val main = server("sg", "SG")
    private val settings = VpnSettings(
        profiles = listOf(main, server("jp-slow", "JP", 90L), server("jp-dead", "JP", -2L), server("jp-fast", "JP", 40L), server("hk", "HK")),
        activeProfileId = "sg"
    ).withTrafficRoutes(on = true)
    private val appIds = mapOf("com.openai.chatgpt" to 10101, "com.google.android.gms" to 10007, "com.tencent.mm" to 10102, "com.example.bank" to 10103)

    private fun config(
        s: VpnSettings = settings,
        mode: VpnRoutingMode = VpnRoutingMode.GLOBAL_NO_ROUTING,
        tun: Boolean = true,
        allowed: List<String> = emptyList()
    ): JsonObject = JsonParser.parseString(
        XrayConfigBuilder.buildXrayConfigJson(
            vlessUri = main.vlessUri, routingMode = mode, adBlockEnabled = true, includeGeositeAds = true, enableTunInbound = tun,
            localSshProxyUser = "ssh", localHttpProxyUser = "app", localHttpProxyPassword = "pw", customAllowedDomains = allowed,
            aiAllowedDomains = setOf("openai.com"), cnAllowedDomains = setOf("qq.com"),
            trafficRoutes = s.trafficRouteRules(main, if (tun) appIds else emptyMap(), self)
        )
    ).asJsonObject

    private fun JsonObject.rules() = getAsJsonObject("routing").getAsJsonArray("rules").map { it.asJsonObject }
    private fun JsonObject.exit() = TrafficRouteTags.split((get("balancerTag") ?: get("outboundTag")).asString).second
    private fun JsonObject.has(field: String, value: String) = getAsJsonArray(field)?.any { it.asString == value } == true
    private fun JsonObject.exitOf(field: String, value: String) = rules().first { it.has(field, value) }.exit()

    @Test
    fun `turning it on suggests Japan for AI, Hong Kong for Hong Kong and direct for China`() {
        assertEquals(listOf("JP", "HK", TrafficRoute.DIRECT), settings.trafficRoutes!!.map { it.target })
        val withoutServers = VpnSettings(profiles = listOf(server("fr", "FR"))).withTrafficRoutes(on = true)
        assertEquals(listOf("", "", TrafficRoute.DIRECT), withoutServers.trafficRoutes!!.map { it.target })
        // Off and on again keeps the user's choice
        val changed = settings.withRoute(TrafficRoute(TrafficKind.AI, "SG"))
        assertEquals("SG", changed.withTrafficRoutes(false).withTrafficRoutes(true).routeOf(TrafficKind.AI).target)
    }

    /** Carries only the app's own test of a route, never the traffic of an app. */
    private fun JsonObject.isRouteCheck() = has("user") && getAsJsonArray("user").single().asString.startsWith(TrafficRouteTags.PREFIX)

    @Test
    fun `sites and apps take their own way out and ads are blocked before that`() {
        val config = config()
        assertEquals("route-ai", config.exitOf("domain", "geosite:category-ai-!cn"))
        assertEquals("route-hk", config.exitOf("domain", "domain:hk"))
        assertEquals("route-hk", config.exitOf("ip", "geoip:hk"))
        assertEquals("direct", config.exitOf("domain", "geosite:cn"))
        assertEquals("route-ai", config.exitOf("process", "10101"))
        assertEquals("direct", config.exitOf("process", "10102"))
        // Google Play services belongs to no AI app alone
        assertFalse(config.rules().any { it.has("process", "10007") })

        val rules = config.rules()
        val ads = rules.indexOfFirst { it.exit() == "block" && it.has("domain", "geosite:category-ads-all") }
        val firstRoute = rules.indexOfFirst { (it.exit().startsWith("route-") && !it.isRouteCheck()) || it.has("process", "10102") }
        assertTrue("$ads < $firstRoute", ads in 0 until firstRoute)
        assertTrue(rules.indexOfFirst { it.has("domain", "geosite:google") } < rules.indexOfFirst { it.has("ip", "geoip:hk") })
        assertTrue(rules.indexOfFirst { it.has("user", "ssh") } < firstRoute)
        assertEquals("IPIfNonMatch", config.getAsJsonObject("routing").get("domainStrategy").asString)
    }

    @Test
    fun `every server that can stand in is ready, and the app switches between them`() {
        val config = config()
        val outbounds = config.getAsJsonArray("outbounds").map { it.asJsonObject }.associateBy { it.get("tag").asString }
        fun address(server: String, kind: TrafficKind) = outbounds.getValue(TrafficRouteTags.ofKind(kind, TrafficRouteTags.serverTag(server))).getAsJsonObject("settings").get("address").asString
        assertEquals("proxy", config.getAsJsonArray("outbounds")[0].asJsonObject.get("tag").asString)
        listOf("jp-fast", "jp-slow", "jp-dead").forEach { assertEquals("$it.example.net", address(it, TrafficKind.AI)) }
        assertEquals("hk.example.net", address("hk", TrafficKind.HONG_KONG))
        val fast = TrafficRouteTags.ofKind(TrafficKind.AI, TrafficRouteTags.serverTag("jp-fast"))
        val balancers = config.getAsJsonObject("routing").getAsJsonArray("balancers").map { it.asJsonObject }.associateBy { it.get("tag").asString }
        assertEquals(setOf("route-ai", "route-hk"), balancers.keys)
        assertEquals(fast, balancers.getValue("route-ai").getAsJsonArray("selector").single().asString)
        // The app tests the servers, so the core has no timer of its own
        assertFalse(config.has("observatory"))
        assertEquals("api", config.getAsJsonObject("api").get("tag").asString)
        val rules = config.rules()
        val control = rules.indexOfFirst { it.has("user", TrafficRouteTags.CONTROL_LOGIN) }
        assertEquals("only the app's own login reaches the control interface", 1, rules.count { it.exit() == "api" })
        assertTrue(control < rules.indexOfFirst { it.has("domain", "geosite:category-ads-all") })
        // The servers' own names are resolved outside the tunnel
        val bootstrap = config.getAsJsonObject("dns").getAsJsonArray("servers")[0].asJsonObject
        listOf("sg", "jp-fast", "jp-slow", "hk").forEach { assertTrue(it, bootstrap.has("domains", "full:$it.example.net")) }
    }

    @Test
    fun `a route over the server in use has nothing to switch`() {
        val strict = settings.copy(onlyChosenCountries = true)
        val config = config(strict.withRoute(TrafficRoute(TrafficKind.AI, "SG")).withRoute(TrafficRoute(TrafficKind.HONG_KONG, "")))
        assertEquals("proxy", config.exitOf("domain", "geosite:category-ai-!cn"))
        assertFalse("nothing to switch", config.has("api"))
    }

    private fun waysOf(s: VpnSettings, kind: TrafficKind) = s.routeWays(kind, main)!!.let { ways -> ways.options.map { "${it.server.id} ${it.rank}" } to ways.mayGoDirect }

    @Test
    fun `AI moves on to countries that accept it and never to Hong Kong, China or an unknown one`() {
        val s = settings.copy(profiles = settings.profiles + server("us", "US", 200L) + server("fr", "FR", 10L) + server("cn", "CN") + server("mystery", ""))
        assertEquals(listOf("jp-fast 0", "jp-slow 0", "jp-dead 0", "sg 1", "us 1", "fr 2") to false, waysOf(s, TrafficKind.AI))
        assertEquals("never direct, also where the rest is", false, waysOf(s.copy(restDirect = true), TrafficKind.AI).second)
        val lost = config(s.withRoute(TrafficRoute(TrafficKind.AI, "KR")))
        assertEquals("a country without a server uses the next one", "route-ai", lost.exitOf("domain", "geosite:category-ai-!cn"))
    }

    @Test
    fun `Hong Kong falls back to what all other traffic uses`() {
        assertEquals(listOf("hk 0", "sg 1") to false, waysOf(settings, TrafficKind.HONG_KONG))
        assertEquals(listOf("hk 0") to true, waysOf(settings.copy(restDirect = true), TrafficKind.HONG_KONG))
    }

    @Test
    fun `only the chosen countries means that the traffic is refused and never leaves elsewhere`() {
        val strict = settings.copy(onlyChosenCountries = true)
        assertEquals(listOf("jp-fast 0", "jp-slow 0", "jp-dead 0") to false, waysOf(strict, TrafficKind.AI))
        assertEquals(listOf("hk 0") to false, waysOf(strict.copy(restDirect = true), TrafficKind.HONG_KONG))
        assertEquals("block", config(strict.withRoute(TrafficRoute(TrafficKind.AI, "US"))).exitOf("domain", "geosite:category-ai-!cn"))
        val refused = config(strict.withRoute(TrafficRoute(TrafficKind.AI, "US"))).rules().filter { it.exit() == "block" }
        val tags = refused.mapNotNull { it.get("ruleTag")?.asString }
        assertTrue("the core tells them from ads", tags.isNotEmpty() && tags.all { it.startsWith("refused-") })
        assertEquals("the core refuses a tag that comes twice", tags.distinct(), tags)
        assertFalse("ads have none", refused.first { it.has("domain", "geosite:category-ads-all") }.has("ruleTag"))
        assertFalse("old files allow the backups", FleetDataRepository.gson.fromJson("{}", VpnSettings::class.java).onlyChosenCountries)
    }

    @Test
    fun `a server that often failed here comes after a slower steady one`() {
        val at = Situation(isMobile = false, dayPart = 0)
        var records = emptyMap<String, ServerRecord>()
        repeat(6) { records = ServerMemory.withTests(records, at, mapOf("jp-fast" to if (it % 2 == 0) 40L else -2L, "jp-slow" to 90L), nowMs = 1_000L) }
        fun first(situation: Situation) = settings.routeWays(TrafficKind.AI, main, ServerExperience(records, situation, 1_000L))!!.options[0].server.id
        assertEquals("jp-slow", first(at))
        assertEquals("nothing is known about mobile data", "jp-fast", first(at.copy(isMobile = true)))
    }

    @Test
    fun `without a control login the core itself falls back to the second server`() {
        val root = JsonParser.parseString(
            XrayConfigBuilder.buildXrayConfigJson(vlessUri = main.vlessUri, trafficRoutes = settings.trafficRouteRules(main, emptyMap(), self))
        ).asJsonObject
        assertFalse(root.has("api"))
        assertTrue(root.has("observatory"))
        val ai = root.getAsJsonObject("routing").getAsJsonArray("balancers")[0].asJsonObject
        assertEquals(TrafficRouteTags.ofKind(TrafficKind.AI, TrafficRouteTags.serverTag("jp-slow")), ai.get("fallbackTag").asString)
        assertFalse("no open proxy gets logins", root.getAsJsonArray("inbounds").toString().contains("route-"))
    }

    @Test
    fun `an allowed site keeps the way out of its kind`() {
        val config = config(allowed = listOf("openai.com", "shop.com.hk", "qq.com", "example.org"))
        fun exit(domain: String) = config.rules().first { it.has("domain", "domain:$domain") && !it.has("process") }.exit()
        assertEquals("route-ai", exit("openai.com"))
        assertEquals("route-hk", exit("shop.com.hk"))
        assertEquals("direct", exit("qq.com"))
        assertEquals("its address decides", "allowed-again", exit("example.org"))
        // An app keeps its route on every allowed site
        assertEquals("route-ai", config.rules().first { it.has("domain", "domain:example.org") && it.has("process", "10101") }.exit())
    }

    @Test
    fun `own sites come before everything known about a site`() {
        val s = settings.withRoutedSite(TrafficKind.CHINA, "example.hk").withRoutedSite(TrafficKind.AI, "example.hk")
        assertEquals(emptyList<String>(), s.routeOf(TrafficKind.CHINA).sites)
        val rules = config(s).rules()
        val own = rules.indexOfFirst { it.has("domain", "domain:example.hk") }
        assertEquals("route-ai", rules[own].exit())
        assertTrue(own < rules.indexOfFirst { it.has("domain", "domain:hk") })
    }

    @Test
    fun `an app has one way out, and one taken out stays out`() {
        val installed = appIds.keys
        val moved = settings.withRoutedApp(TrafficKind.HONG_KONG, "com.openai.chatgpt", on = true)
        assertEquals(setOf("com.openai.chatgpt"), moved.appsOf(TrafficKind.HONG_KONG, installed, self))
        assertEquals(emptySet<String>(), moved.appsOf(TrafficKind.AI, installed, self))
        val back = moved.withRoutedApp(TrafficKind.AI, "com.openai.chatgpt", on = true)
        assertEquals(emptySet<String>(), back.appsOf(TrafficKind.HONG_KONG, installed, self))
        assertEquals(setOf("com.openai.chatgpt"), back.appsOf(TrafficKind.AI, installed, self))
        val out = settings.withRoutedApp(TrafficKind.CHINA, "com.tencent.mm", on = false)
        assertEquals(emptySet<String>(), out.appsOf(TrafficKind.CHINA, installed, self))
        // An AI app installed later joins
        assertTrue("com.anthropic.claude" in out.appsOf(TrafficKind.AI, installed + "com.anthropic.claude", self))
    }

    @Test
    fun `Hong Kong apps are found, and one moved by the user leaves the list`() {
        val installed = setOf("com.hangseng.rbmobile", "hk.alipay.wallet", "hk.gov.some.new.app", "com.tencent.mm", "com.deepseek.chat", "ai.replika.app", self)
        val settings = VpnSettings()
        assertEquals(setOf("com.hangseng.rbmobile", "hk.alipay.wallet", "hk.gov.some.new.app"), settings.appsOf(TrafficKind.HONG_KONG, installed, self))
        assertEquals(setOf("com.tencent.mm", "com.deepseek.chat"), settings.appsOf(TrafficKind.CHINA, installed, self))
        assertEquals(setOf("ai.replika.app"), settings.appsOf(TrafficKind.AI, installed, self))
        val moved = settings.withRoutedApp(TrafficKind.CHINA, "hk.alipay.wallet", on = true)
        assertEquals(setOf("com.hangseng.rbmobile", "hk.gov.some.new.app"), moved.appsOf(TrafficKind.HONG_KONG, installed, self))
    }

    @Test
    fun `nothing changes while it is off, and a local proxy has no rules for apps`() {
        val off = config(settings.withTrafficRoutes(false))
        assertFalse(off.toString().contains("route-") || off.toString().contains("process"))
        val proxy = config(tun = false)
        assertFalse(proxy.toString().contains("process"))
        assertEquals("route-hk", proxy.exitOf("domain", "domain:hk"))
    }

    @Test
    fun `settings survive saving, and old files have it off`() {
        val gson = FleetDataRepository.gson
        assertEquals(settings, gson.fromJson(gson.toJson(settings), VpnSettings::class.java))
        val old = gson.fromJson("{}", VpnSettings::class.java)
        assertFalse(old.trafficRoutesEnabled)
        assertNull(old.trafficRoutes)
    }

    @Test
    fun `traffic of a route counts as VPN traffic but does not prove that the main server works`() {
        val stats = XrayCoreBridge.parseOutboundStatsRaw("route-jp-1,downlink,70;route-jp-1,uplink,5;proxy,downlink,30;direct,downlink,9")
        assertEquals(100L, stats.proxyRxBytes)
        assertEquals(5L, stats.proxyTxBytes)
        assertEquals(70L, stats.routedRxBytes)
        assertEquals(9L, stats.directRxBytes)
        try {
            XrayCoreBridge.clearRecentProxyActivity()
            XrayCoreBridge.outboundStatsOverride = { XrayCoreBridge.OutboundStatsDelta(proxyRxBytes = 70L, routedRxBytes = 70L) }
            XrayCoreBridge.queryOutboundTrafficStats()
            assertFalse(XrayCoreBridge.hasRecentProxyDownlink())
        } finally {
            XrayCoreBridge.outboundStatsOverride = null
            XrayCoreBridge.clearRecentProxyActivity()
        }
    }
}
