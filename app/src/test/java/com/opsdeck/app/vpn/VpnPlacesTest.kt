package com.opsdeck.app.vpn

import android.content.Context
import android.telephony.TelephonyManager
import androidx.test.core.app.ApplicationProvider
import com.google.gson.Gson
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.opsdeck.app.config.SectionMappers
import com.opsdeck.app.model.SecurityPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Mainland, Hong Kong and abroad: one choice sets every route, and the user's changes stay with their place. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class VpnPlacesTest {
    private val u = "11111111-2222-4333-8444-555555555555"
    private fun server(id: String, country: String) =
        VpnProfile(id = id, name = id, countryCode = country, vlessUri = "vless://$u@$id.example.net:443?security=tls&type=ws&host=$id.example.net&path=/x")

    private val main = server("sg", "SG")
    private val base = VpnSettings(profiles = listOf(main, server("jp", "JP"), server("hk", "HK")), activeProfileId = "sg")
    private fun VpnSettings.targets() = TrafficKind.entries.map { routeOf(it).target } + if (sendsRestDirect) "DIRECT" else ""

    private fun config(settings: VpnSettings, adBlock: Boolean = true, allowed: List<String> = emptyList(), mode: VpnRoutingMode = settings.defaultRoutingMode, geoIp: Boolean = true, lan: Boolean = false, tun: Boolean = true): JsonObject =
        JsonParser.parseString(
            XrayConfigBuilder.buildXrayConfigJson(
                vlessUri = main.vlessUri, routingMode = mode, adBlockEnabled = adBlock, includeGeositeAds = adBlock, hasGeoData = true, hasGeoIpData = geoIp, allowLanProxy = lan, enableTunInbound = tun,
                localSshProxyUser = "ssh", localHttpProxyUser = "app", localHttpProxyPassword = "pw", customAllowedDomains = allowed,
                trafficRoutes = settings.trafficRouteRules(main, mapOf("com.openai.chatgpt" to 10101), "self"), restDirect = settings.sendsRestDirect, restSites = settings.restSitesInUse
            )
        ).asJsonObject

    private fun JsonObject.rules() = getAsJsonObject("routing").getAsJsonArray("rules").map { it.asJsonObject }
    private fun JsonObject.exit() = TrafficRouteTags.split((get("balancerTag") ?: get("outboundTag")).asString).second
    private fun JsonObject.has(field: String, value: String) = getAsJsonArray(field)?.any { it.asString == value } == true
    private fun JsonObject.exitOf(field: String, value: String) = rules().first { it.has(field, value) }.exit()

    @Test
    fun `each place gets its usual routes and always blocks ads`() {
        val off = base.copy(adBlockEnabled = false)
        assertEquals(listOf("JP", "HK", "DIRECT", ""), off.withPlace(VpnPlace.MAINLAND).targets())
        assertEquals(listOf("JP", "DIRECT", "DIRECT", "DIRECT"), off.withPlace(VpnPlace.HONG_KONG).targets())
        assertEquals(listOf("JP", "HK", "HK", "DIRECT"), off.withPlace(VpnPlace.ABROAD).targets())
        VpnPlace.entries.forEach { place ->
            val chosen = off.withPlace(place)
            assertTrue(chosen.adBlockEnabled && chosen.usesTrafficRoutes)
            assertEquals(place, chosen.activePlace)
            assertTrue(chosen.hasUsualRoutes(place))
        }
    }

    @Test
    fun `without a fitting server AI in Hong Kong still leaves through a server`() {
        val french = VpnSettings(profiles = listOf(server("hk", "HK"), server("fr", "FR")))
        assertEquals("FR", french.withPlace(VpnPlace.HONG_KONG).routeOf(TrafficKind.AI).target)
        val untagged = VpnSettings(profiles = listOf(main.copy(countryCode = "", name = "x"))).copy(activeProfileId = "sg")
        val chosen = untagged.withPlace(VpnPlace.HONG_KONG)
        assertEquals(TrafficRoute.MAIN_SERVER, chosen.routeOf(TrafficKind.AI).target)
        assertEquals("proxy", config(chosen).exitOf("domain", "geosite:category-ai-!cn"))
        assertNull(chosen.routeOf(TrafficKind.AI).country)
    }

    @Test
    fun `each place keeps the user's own changes`() {
        val mine = base.withPlace(VpnPlace.HONG_KONG).let { it.withRoute(it.routeOf(TrafficKind.AI).copy(target = "SG", sites = listOf("ai.example.com"))) }
        assertFalse(mine.hasUsualRoutes(VpnPlace.HONG_KONG))
        val away = mine.withPlace(VpnPlace.ABROAD)
        assertEquals(listOf("JP", "HK", "HK", "DIRECT"), away.targets())
        assertEquals("own sites belong to the kind, not to the place", listOf("ai.example.com"), away.routeOf(TrafficKind.AI).sites)
        val back = away.withPlace(VpnPlace.MAINLAND).withPlace(VpnPlace.HONG_KONG)
        assertEquals(listOf("SG", "DIRECT", "DIRECT", "DIRECT"), back.targets())
        assertEquals("choosing the place again changes nothing", back.targets(), back.copy(trafficRoutesEnabled = false).withPlace(VpnPlace.HONG_KONG).targets())
        // Unchanged routes are not kept, so a server added later joins by itself
        val noHk = base.copy(profiles = listOf(main)).withPlace(VpnPlace.ABROAD).withPlace(VpnPlace.HONG_KONG)
        assertEquals("HK", noHk.copy(profiles = base.profiles).withPlace(VpnPlace.ABROAD).routeOf(TrafficKind.HONG_KONG).target)
    }

    @Test
    fun `routes from before there were places become the ones for the mainland`() {
        val old = base.withTrafficRoutes(true).withRoute(TrafficRoute(TrafficKind.AI, "SG"))
        assertNull(old.activePlace)
        assertEquals("SG", old.withPlace(VpnPlace.MAINLAND).routeOf(TrafficKind.AI).target)
        assertEquals(listOf("SG", "HK", "DIRECT", ""), old.withPlace(VpnPlace.HONG_KONG).withPlace(VpnPlace.MAINLAND).targets())
    }

    @Test
    fun `in Hong Kong only AI uses a server and everything else goes direct`() {
        val config = config(base.withPlace(VpnPlace.HONG_KONG), allowed = listOf("allowed.example.org"))
        val rules = config.rules()
        assertEquals("route-ai", config.exitOf("domain", "geosite:category-ai-!cn"))
        assertEquals("route-ai", config.exitOf("process", "10101"))
        listOf("geosite:google" to "direct", "domain:hk" to "direct", "geosite:cn" to "direct")
            .forEach { (name, exit) -> assertEquals(name, exit, config.exitOf("domain", name)) }
        // The AI app keeps its way out on an allowed site, all others go direct
        assertEquals("allowed-again", rules.first { it.has("domain", "domain:allowed.example.org") && !it.has("process", "10101") }.exit())
        assertEquals("direct", rules.last { it.has("inboundTag", "allowed-in") }.exit())
        assertEquals("direct", rules.last().exit())
        assertTrue(rules.last().has("ip", "0.0.0.0/0"))
        // Names are asked where the traffic leaves
        assertEquals("direct", rules.last { it.has("inboundTag", "dns-internal") }.exit())
        assertEquals("IPIfNonMatch", config.getAsJsonObject("routing").get("domainStrategy").asString)
        val ads = rules.indexOfFirst { it.exit() == "block" && it.has("domain", "geosite:category-ads-all") }
        assertTrue(ads in 0 until rules.indexOfFirst { it.has("domain", "geosite:google") })
    }

    @Test
    fun `the core's own server test never takes a direct rule`() {
        listOf(VpnPlace.HONG_KONG, VpnPlace.ABROAD).forEach { place ->
            VpnRoutingMode.entries.forEach { mode ->
                val config = config(base.withPlace(place), mode = mode)
                assertTrue("$place $mode", config.rules().all { it.has("inboundTag", "dns-internal") || it.getAsJsonArray("inboundTag").size() > 0 })
                assertEquals("proxy", config.getAsJsonArray("outbounds")[0].asJsonObject.get("tag").asString)
            }
        }
        // SSH of the app may still use the server when the direct way fails, and the speed test measures the server
        val config = config(base.withPlace(VpnPlace.HONG_KONG))
        assertEquals("proxy", config.rules().last { it.has("user", "ssh") }.exit())
        assertEquals("proxy", config.exitOf("domain", "full:speed.cloudflare.com"))
    }

    @Test
    fun `abroad AI, Hong Kong and China use a server, and Google does not follow Hong Kong addresses`() {
        val config = config(base.withPlace(VpnPlace.ABROAD), adBlock = false)
        assertEquals("route-cn", config.exitOf("domain", "geosite:cn"))
        assertEquals("route-cn", config.exitOf("ip", "geoip:cn"))
        assertEquals("route-hk", config.exitOf("domain", "domain:hk"))
        assertEquals("route-hk", config.exitOf("ip", "geoip:hk"))
        val rules = config.rules()
        assertEquals("route-ai", config.exitOf("domain", "geosite:category-ai-!cn"))
        assertTrue(rules.indexOfFirst { it.has("domain", "geosite:google") && it.exit() == "direct" } < rules.indexOfFirst { it.has("ip", "geoip:hk") })
    }

    @Test
    fun `the mainland keeps the configuration of before`() {
        val settings = base.withPlace(VpnPlace.MAINLAND)
        assertEquals(config(base.withTrafficRoutes(true)), config(settings))
        assertTrue(config(settings).rules().none { it.has("ip", "0.0.0.0/0") })
    }

    @Test
    fun `a new place is offered once and never while no place is chosen`() {
        assertNull(base.placeToOffer(VpnPlace.HONG_KONG))
        val mainland = base.withPlace(VpnPlace.MAINLAND)
        assertNull(mainland.placeToOffer(null))
        assertNull(mainland.placeToOffer(VpnPlace.MAINLAND))
        assertEquals(VpnPlace.HONG_KONG, mainland.placeToOffer(VpnPlace.HONG_KONG))
        val stays = mainland.copy(placeKept = VpnPlace.HONG_KONG)
        assertNull(stays.placeToOffer(VpnPlace.HONG_KONG))
        assertEquals(VpnPlace.ABROAD, stays.placeToOffer(VpnPlace.ABROAD))
        assertNull(stays.withPlace(VpnPlace.ABROAD).placeKept)
        assertNull(mainland.copy(trafficRoutesEnabled = false).placeToOffer(VpnPlace.HONG_KONG))
    }

    @Test
    fun `the mobile network tells the place and Wi-Fi alone tells nothing`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val phone = shadowOf(context.getSystemService(TelephonyManager::class.java))
        phone.setNetworkCountryIso("")
        assertNull(PlaceFinder.find(context))
        listOf("cn" to VpnPlace.MAINLAND, "HK" to VpnPlace.HONG_KONG, "sg" to VpnPlace.ABROAD, "mo" to VpnPlace.ABROAD).forEach { (iso, place) ->
            phone.setNetworkCountryIso(iso)
            assertEquals(place, PlaceFinder.find(context)?.place)
        }
    }

    @Test
    fun `places survive saving, and bad values from a file do no harm`() {
        val prefs = SecurityPreferences(ApplicationProvider.getApplicationContext())
        val mine = base.withPlace(VpnPlace.ABROAD).let { it.withRoute(it.routeOf(TrafficKind.AI).copy(target = "JP")) }.withPlace(VpnPlace.HONG_KONG)
        prefs.saveVpnSettings(mine.withRoutedSite(null, "foreign.example.com"))
        val loaded = prefs.loadVpnSettings()
        assertEquals(listOf("foreign.example.com"), loaded.restSites)
        assertEquals(mine.placeRoutes, loaded.placeRoutes)
        assertEquals(mine.targets(), loaded.targets())

        val bad = """{"place":"MOON","placeRoutes":[null,{"place":"MOON","ai":"JP"},{"place":"ABROAD","ai":"../x"}]}"""
        val read = Gson().fromJson(bad, VpnSettings::class.java)
        assertNull(read.place)
        assertEquals(listOf(PlaceRoutes(VpnPlace.ABROAD)), cleanPlaceRoutes(read.placeRoutes))
        assertTrue("placeKept" in SectionMappers.VPN_RUNTIME_SETTINGS_FIELDS)
    }

    @Test
    fun `a place chosen before the first server gets its routes when servers arrive`() {
        val empty = VpnSettings()
        fun arrive(place: VpnPlace, vararg servers: VpnProfile): VpnSettings {
            val chosen = empty.withPlace(place)
            return chosen.copy(profiles = servers.toList(), activeProfileId = servers.first().id).withRoutesForNewServers(chosen)
        }
        val hk = server("hk", "HK")
        assertEquals(listOf("DIRECT", "HK", "HK", "DIRECT"), arrive(VpnPlace.ABROAD, hk).targets())
        assertEquals(listOf("JP", "DIRECT", "DIRECT", "DIRECT"), arrive(VpnPlace.HONG_KONG, hk, server("jp", "JP")).targets())
        val mainland = arrive(VpnPlace.MAINLAND, hk, server("jp", "JP"))
        assertEquals(listOf("JP", "HK", "DIRECT", ""), mainland.targets())
        assertTrue("not a change of the user", mainland.hasUsualRoutes(VpnPlace.MAINLAND))
    }

    @Test
    fun `automatic routes follow the servers and the user's own never do`() {
        val us = VpnSettings(profiles = listOf(server("us", "US")), activeProfileId = "us").withPlace(VpnPlace.MAINLAND)
        assertEquals("US", us.routeOf(TrafficKind.AI).target)
        assertEquals("the United States stay first", "US", us.copy(profiles = us.profiles + server("jp", "JP")).withRoutesForNewServers(us).routeOf(TrafficKind.AI).target)
        val own = us.withRoute(TrafficRoute(TrafficKind.HONG_KONG, TrafficRoute.DIRECT))
        assertEquals(TrafficRoute.DIRECT, own.copy(profiles = own.profiles + server("hk", "HK")).withRoutesForNewServers(own).routeOf(TrafficKind.HONG_KONG).target)
        // Its only server does not say where it is, and AI works through it
        val unknown = VpnSettings(profiles = listOf(server("x", "")), activeProfileId = "x").withPlace(VpnPlace.HONG_KONG)
        assertEquals(TrafficRoute.MAIN_SERVER, unknown.routeOf(TrafficKind.AI).target)
        assertEquals("a server that suits AI for sure", "JP", unknown.copy(profiles = unknown.profiles + server("jp", "JP")).withRoutesForNewServers(unknown).routeOf(TrafficKind.AI).target)
        // The first one in the United States takes over, and without it the next country does
        val asia = base.withPlace(VpnPlace.MAINLAND)
        val withUs = asia.copy(profiles = asia.profiles + server("us", "US")).withRoutesForNewServers(asia)
        assertEquals("US", withUs.routeOf(TrafficKind.AI).target)
        assertTrue(withUs.hasUsualRoutes(VpnPlace.MAINLAND))
        assertEquals("JP", withUs.copy(profiles = asia.profiles).withRoutesForNewServers(withUs).routeOf(TrafficKind.AI).target)
        val singapore = asia.withChosenRoute(TrafficKind.AI, "SG")
        assertEquals("SG", singapore.copy(profiles = asia.profiles + server("us", "US")).withRoutesForNewServers(singapore).routeOf(TrafficKind.AI).target)
        val strict = asia.copy(onlyChosenCountries = true)
        assertEquals("never another country", "JP", strict.copy(profiles = asia.profiles + server("us", "US")).withRoutesForNewServers(strict).routeOf(TrafficKind.AI).target)
        // AI services refuse Hong Kong, so there was no way out for them
        val onlyHk = VpnSettings(profiles = listOf(server("hk", "HK")), activeProfileId = "hk").withPlace(VpnPlace.HONG_KONG)
        assertEquals("JP", onlyHk.copy(profiles = onlyHk.profiles + server("jp", "JP")).withRoutesForNewServers(onlyHk).routeOf(TrafficKind.AI).target)
        val off = VpnSettings(activeProfileId = "x")
        assertEquals(null, off.copy(profiles = listOf(server("hk", "HK"))).withRoutesForNewServers(off).trafficRoutes)
    }

    @Test
    fun `allowing a site only undoes the ad block and leaves its way out to its address`() {
        val config = config(base.withPlace(VpnPlace.MAINLAND), allowed = listOf("allowed.example.org", "shop.com.hk"), mode = VpnRoutingMode.BYPASS_LAN_AND_CN)
        val rules = config.rules()
        val again = rules.single { it.exit() == "allowed-again" }
        assertEquals("sites with a known way out keep it", listOf("domain:allowed.example.org"), again.getAsJsonArray("domain").map { it.asString })
        assertEquals("only once, or it would go round for ever", listOf("tun-in", "socks-in", "http-in"), again.getAsJsonArray("inboundTag").map { it.asString })
        val loop = config.getAsJsonArray("outbounds").map { it.asJsonObject }.single { it.get("tag").asString == "allowed-again" }
        assertEquals("allowed-in", loop.getAsJsonObject("settings").get("inboundTag").asString)
        assertEquals("the server stays the default", "proxy", config.getAsJsonArray("outbounds")[0].asJsonObject.get("tag").asString)

        // What the second pass can meet
        val second = rules.filter { !it.has("inboundTag") || it.has("inboundTag", "allowed-in") }
        assertTrue("no filter and no loop", second.none { it.exit() == "allowed-again" || (it.exit() == "block" && !it.has("ruleTag")) })
        assertEquals("direct", second.first { it.has("ip", "geoip:cn") }.exit())
        assertTrue(second.none { it.has("domain", "domain:allowed.example.org") })
        // Everybody else still meets the filters
        listOf("tun-in", "socks-in", "http-in").forEach { inbound ->
            assertTrue(inbound, rules.any { it.has("domain", "geosite:category-ads-all") && it.exit() == "block" && it.has("inboundTag", inbound) })
        }
    }

    @Test
    fun `an allowed site needs no second pass when nothing leaves another way`() {
        listOf(config(base, allowed = listOf("a.example.org"), mode = VpnRoutingMode.GLOBAL_NO_ROUTING), config(base, allowed = listOf("a.example.org"), mode = VpnRoutingMode.BYPASS_LAN_AND_CN, geoIp = false)).forEach { config ->
            assertTrue(config.rules().none { it.exit() == "allowed-again" })
            assertTrue(config.getAsJsonArray("outbounds").none { it.asJsonObject.get("protocol").asString == "loopback" })
        }
    }

    @Test
    fun `devices in the LAN keep the rules that protect this phone`() {
        val config = config(base.withPlace(VpnPlace.ABROAD), allowed = listOf("a.example.org"), lan = true)
        val allowed = config.rules().filter { it.has("domain", "domain:a.example.org") && !it.has("process") }
        assertEquals(listOf("allowed-again" to "tun-in", "allowed-lan-again" to "lan-socks-in"), allowed.map { it.exit() to it.getAsJsonArray("inboundTag")[0].asString })
        val proxyOnly = config(base.withPlace(VpnPlace.ABROAD), allowed = listOf("a.example.org"), lan = true, tun = false)
        assertEquals("everybody can reach these", "allowed-lan-again", proxyOnly.rules().single { it.has("domain", "domain:a.example.org") && it.has("inboundTag", "http-in") }.exit())
        val hongKong = config(base.withPlace(VpnPlace.HONG_KONG), allowed = listOf("a.example.org"), lan = true)
        listOf(config, proxyOnly, hongKong).forEach { shared ->
            val second = shared.rules().filter { !it.has("inboundTag") || it.has("inboundTag", "allowed-lan-in") }
            assertEquals("this phone first", listOf("domain:localhost" to "block", "127.0.0.0/8" to "block"), listOf(second[0].has("domain", "domain:localhost"), second[1].has("ip", "127.0.0.0/8")).zip(second).map { (has, rule) -> (if (!has) "-" else if (rule.has("domain")) "domain:localhost" else "127.0.0.0/8") to rule.exit() })
            assertTrue("no filter and no loop", second.none { it.exit().startsWith("allowed-") || it.has("domain", "geosite:category-ads-all") })
            val china = second.first { it.has("ip", "geoip:cn") && !it.has("user") }.exit()
            assertEquals("not the direct way of this phone itself", if (shared === hongKong) "direct-lan" else "route-cn", china)
        }
        assertTrue("AI below an allowed name", config(base.withPlace(VpnPlace.HONG_KONG), allowed = listOf("a.example.org")).rules().any { it.exit().startsWith("allowed-") })
    }

    @Test
    fun `where other traffic goes direct the app can test that way, also when no route may use it`() {
        for (place in listOf(VpnPlace.HONG_KONG, VpnPlace.ABROAD)) {
            val config = config(base.withPlace(place))
            val login = TrafficRouteTags.loginFor(TrafficRouteTags.DIRECT)
            val accounts = config.getAsJsonArray("inbounds").map { it.asJsonObject }.first { it.get("tag").asString == "http-in" }
                .getAsJsonObject("settings").getAsJsonArray("accounts").map { it.asJsonObject.get("user").asString }
            assertEquals("$place", 1, accounts.count { it == login })
            val rules = config.rules()
            val rule = rules.indexOfFirst { it.has("user") && it.getAsJsonArray("user")[0].asString == login }
            assertTrue("$place: before the ad rules", rule >= 0 && rule < rules.indexOfFirst { it.has("domain") })
            assertEquals("direct", rules[rule].exit())
        }
    }

    private val american = base.copy(profiles = base.profiles + server("us", "US") + server("kr", "KR"))

    @Test
    fun `AI uses the United States in every place, then other countries and never Hong Kong`() {
        VpnPlace.entries.forEach { place ->
            val settings = american.copy(activeProfileId = "hk").withPlace(place)
            assertEquals("$place", "US", settings.routeOf(TrafficKind.AI).target)
            val ways = settings.routeWays(TrafficKind.AI, settings.profiles.first { it.id == "hk" })
            assertEquals("$place", "us", ways?.options?.first()?.server?.id)
            assertEquals("$place", setOf("us", "jp", "kr", "sg"), ways?.options?.map { it.server.id }?.toSet())
            assertEquals("$place: never without a server", false, ways?.mayGoDirect)
        }
    }

    @Test
    fun `abroad China shares the Hong Kong server and goes direct while there is none or it fails`() {
        val abroad = american.withPlace(VpnPlace.ABROAD)
        val ways = abroad.routeWays(TrafficKind.CHINA, main)
        assertEquals(listOf("hk"), ways?.options?.map { it.server.id })
        assertEquals("like Hong Kong, when the server does not answer", true, ways?.mayGoDirect)
        val without = VpnSettings(profiles = listOf(main), activeProfileId = "sg").withPlace(VpnPlace.ABROAD)
        assertEquals(listOf("SG", "", "DIRECT", "DIRECT"), without.targets())
        assertEquals("direct", config(without).exitOf("domain", "geosite:cn"))
    }

    @Test
    fun `the ad-blocking DNS never answers for Chinese apps, also where they use a server`() {
        val servers = config(abroadWithAdDns()).getAsJsonObject("dns").getAsJsonArray("servers").map { it }
        val china = servers.indexOfFirst { it.isJsonObject && it.asJsonObject.has("domains", "geosite:cn") }
        val adBlocking = servers.indexOfFirst { it.isJsonObject && it.asJsonObject.get("address").asString in XrayConfigBuilder.ADBLOCK_DNS_SERVERS }
        assertTrue("$china < $adBlocking", china in 0 until adBlocking)
        assertFalse(servers[china].asJsonObject.get("address").asString in XrayConfigBuilder.ADBLOCK_DNS_SERVERS)
    }

    private fun abroadWithAdDns() = base.withPlace(VpnPlace.ABROAD).copy(useAdBlockDns = true)

    @Test
    fun `what the user chose is marked, and one tap makes everything automatic again`() {
        val auto = american.withPlace(VpnPlace.ABROAD)
        assertTrue(TrafficKind.entries.none { auto.isChangedByUser(it) } && !auto.isChangedByUser(null))
        val mine = auto.withChosenRoute(TrafficKind.AI, TrafficRoute.DIRECT).withChosenRoute(null, TrafficRoute.MAIN_SERVER).withRoutedSite(TrafficKind.AI, "ai.example.com")
        assertTrue(mine.isChangedByUser(TrafficKind.AI) && mine.isChangedByUser(null) && !mine.isChangedByUser(TrafficKind.HONG_KONG))
        assertFalse(mine.hasUsualRoutes(VpnPlace.ABROAD))
        assertEquals("kept for the next trip", mine.targets(), mine.withPlace(VpnPlace.HONG_KONG).withPlace(VpnPlace.ABROAD).targets())
        val back = mine.copy(onlyChosenCountries = true).withAutomaticRoutes()
        assertEquals(auto.targets(), back.targets())
        assertTrue(back.hasUsualRoutes(VpnPlace.ABROAD))
        assertEquals("own sites stay", listOf("ai.example.com"), back.routeOf(TrafficKind.AI).sites)
        assertTrue("choosing the automatic way is automatic", mine.withChosenRoute(TrafficKind.AI, "US").withChosenRoute(null, TrafficRoute.DIRECT).hasUsualRoutes(VpnPlace.ABROAD))
        // Without a Hong Kong server it goes with everything else, and the page shows where that is
        val noHk = VpnSettings(profiles = listOf(main), activeProfileId = "sg").withPlace(VpnPlace.MAINLAND)
        assertEquals(TrafficRoute.MAIN_SERVER, noHk.chosenTarget(TrafficKind.HONG_KONG))
        assertTrue(noHk.withChosenRoute(TrafficKind.HONG_KONG, TrafficRoute.DIRECT).withChosenRoute(TrafficKind.HONG_KONG, TrafficRoute.MAIN_SERVER).hasUsualRoutes(VpnPlace.MAINLAND))
        val restDirect = noHk.withChosenRoute(null, TrafficRoute.DIRECT).withChosenRoute(TrafficKind.HONG_KONG, TrafficRoute.MAIN_SERVER)
        assertEquals("what was tapped is what counts", TrafficRoute.MAIN_SERVER, restDirect.chosenTarget(TrafficKind.HONG_KONG))
    }

    @Test
    fun `the choices for a kind start with the automatic one and leave out countries that refuse it`() {
        val mainland = american.withPlace(VpnPlace.MAINLAND)
        assertEquals(listOf("US", "JP", "KR", "SG", TrafficRoute.MAIN_SERVER, TrafficRoute.DIRECT), mainland.routeChoices(TrafficKind.AI))
        assertEquals("the main server is in Hong Kong", listOf("US", "JP", "KR", "SG", TrafficRoute.DIRECT), mainland.copy(activeProfileId = "hk").routeChoices(TrafficKind.AI))
        assertEquals("HK", mainland.routeChoices(TrafficKind.HONG_KONG).first())
        assertEquals(TrafficRoute.DIRECT, mainland.routeChoices(TrafficKind.CHINA).first())
        assertEquals("a choice without a server is still shown", "GB", mainland.withRoute(TrafficRoute(TrafficKind.AI, "GB")).routeChoices(TrafficKind.AI).first())
    }

    @Test
    fun `saved automatic routes of an older version become the present ones and own choices stay`() {
        fun load(settings: VpnSettings, version: Int = 2): VpnSettings {
            val prefs = SecurityPreferences(ApplicationProvider.getApplicationContext())
            prefs.saveVpnSettings(settings.copy(schemaVersion = version))
            prefs.invalidateCaches()
            return SecurityPreferences(ApplicationProvider.getApplicationContext()).loadVpnSettings()
        }
        fun old(place: VpnPlace, ai: String, hk: String, cn: String) = american.withPlace(place).withRoute(TrafficRoute(TrafficKind.AI, ai, sites = listOf("ai.example.com")))
            .withRoute(TrafficRoute(TrafficKind.HONG_KONG, hk)).withRoute(TrafficRoute(TrafficKind.CHINA, cn))
        val mainland = load(old(VpnPlace.MAINLAND, "JP", "HK", "DIRECT"))
        assertEquals(listOf("US", "HK", "DIRECT", ""), mainland.targets())
        assertEquals(listOf("ai.example.com"), mainland.routeOf(TrafficKind.AI).sites)
        assertEquals(listOf("US", "HK", "HK", "DIRECT"), load(old(VpnPlace.ABROAD, "JP", "HK", "DIRECT")).targets())
        assertEquals("AI was switched to direct abroad", listOf("DIRECT", "HK", "HK", "DIRECT"), load(old(VpnPlace.ABROAD, "DIRECT", "HK", "DIRECT")).targets())
        assertEquals("another country than the automatic one", "KR", load(old(VpnPlace.MAINLAND, "KR", "HK", "DIRECT")).routeOf(TrafficKind.AI).target)
        assertEquals("only once", "JP", load(old(VpnPlace.MAINLAND, "JP", "HK", "DIRECT"), version = 3).routeOf(TrafficKind.AI).target)
        // The place the user is not in now
        val trip = load(old(VpnPlace.MAINLAND, "JP", "HK", "DIRECT").copy(placeRoutes = listOf(PlaceRoutes(VpnPlace.ABROAD, ai = "DIRECT", hongKong = "HK", china = "DIRECT", restDirect = true))))
        assertEquals(listOf("DIRECT", "HK", "HK", "DIRECT"), trip.withPlace(VpnPlace.ABROAD).targets())
    }

    @Test
    fun `an older settings file brings its automatic routes up to date once its servers are in`() {
        val old = american.withPlace(VpnPlace.MAINLAND).withRoute(TrafficRoute(TrafficKind.AI, "JP")).copy(schemaVersion = 2)
        val (section, secret) = SectionMappers.vpnToSection(old)
        val prefs = SecurityPreferences(ApplicationProvider.getApplicationContext())
        val read = SectionMappers.sectionToVpn(section, secret, VpnSettings()) { prefs.sanitizeDecodedVpnSettings(it) }.settings
        assertEquals(listOf("US", "HK", "DIRECT", ""), read.targets())
    }

    private fun JsonObject.resolverOf(site: String) = getAsJsonObject("dns").getAsJsonArray("servers").first { it.isJsonObject && it.asJsonObject.has("domains", site) }
        .asJsonObject.get("address").asString

    /** The way of the first rule that fits the name, for a connection of WeChat. */
    private fun JsonObject.wayOf(site: String) = exitOf("domain", "domain:$site")

    @Test
    fun `the user's word on a site counts more than lists, apps and addresses, in every place`() {
        val everywhere = base.withPlace(VpnPlace.MAINLAND).withRoutedSite(null, "foreign.example.com").withRoutedSite(TrafficKind.CHINA, "chinese.example.com")
            .withRoutedSite(TrafficKind.HONG_KONG, "bank.example.com").withRoutedSite(TrafficKind.AI, "model.example.com")
        val ways = mapOf(
            VpnPlace.MAINLAND to listOf("proxy", "direct", "route-hk", "route-ai"),
            VpnPlace.HONG_KONG to listOf("direct", "direct", "direct", "route-ai"),
            VpnPlace.ABROAD to listOf("direct", "route-cn", "route-hk", "route-ai")
        )
        ways.forEach { (place, expected) ->
            val config = config(everywhere.withPlace(place))
            assertEquals("$place", expected, listOf("foreign", "chinese", "bank", "model").map { config.wayOf("$it.example.com") })
            val rules = config.rules()
            val own = rules.indexOfLast { rule -> rule.getAsJsonArray("domain")?.any { it.asString.endsWith("chinese.example.com") || it.asString.endsWith("foreign.example.com") } == true }
            // A rule for a user is about the SSH connections of this app
            val lists = rules.indexOfFirst { !it.has("user") && (it.has("process", "10101") || it.has("domain", "geosite:cn") || it.has("ip", "geoip:cn")) }
            assertTrue("$place: before the apps and the lists", own < lists)
        }
    }

    @Test
    fun `a name is looked up where the user sends the site`() {
        val config = config(base.withPlace(VpnPlace.MAINLAND).withRoutedSite(null, "foreign.example.com").withRoutedSite(TrafficKind.CHINA, "chinese.example.com"))
        assertEquals("https://dns.alidns.com/dns-query", config.resolverOf("domain:chinese.example.com"))
        assertEquals(XrayConfigBuilder.ADBLOCK_DNS_SERVERS.first(), config.resolverOf("domain:foreign.example.com"))
        val servers = config.getAsJsonObject("dns").getAsJsonArray("servers").filter { it.isJsonObject }.map { it.asJsonObject }
        assertTrue("before the lists", servers.indexOfFirst { it.has("domains", "domain:foreign.example.com") } < servers.indexOfFirst { it.has("domains", "geosite:cn") })
    }

    @Test
    fun `the exact site wins over the one above it, and a site has one way only`() {
        val nested = base.withPlace(VpnPlace.MAINLAND).withRoutedSite(TrafficKind.CHINA, "example.com").withRoutedSite(null, "api.example.com")
        val rules = config(nested).rules()
        assertTrue(rules.indexOfFirst { it.has("domain", "domain:api.example.com") } < rules.indexOfFirst { it.has("domain", "domain:example.com") })
        assertEquals("proxy", config(nested).wayOf("api.example.com"))
        val moved = nested.withRoutedSite(null, "example.com")
        assertEquals(listOf("api.example.com" to null, "example.com" to null), moved.routedSites)
        assertEquals(emptyList<Pair<String, TrafficKind?>>(), moved.withoutRoutedSite("example.com").withoutRoutedSite("api.example.com").routedSites)
        // Without a Hong Kong server that kind goes with everything else, so its own sites must not fall back to a list
        val noHk = base.copy(profiles = listOf(main)).withPlace(VpnPlace.MAINLAND).withRoutedSite(TrafficKind.HONG_KONG, "bank.example.com")
        assertEquals(listOf("bank.example.com"), noHk.restSitesInUse)
        assertEquals("proxy", config(noHk).wayOf("bank.example.com"))
        assertEquals("nothing without routes", emptyList<String>(), moved.copy(trafficRoutesEnabled = false).restSitesInUse)
    }

    @Test
    fun `a site that is allowed past the ad block still goes the way the user chose`() {
        val settings = base.withPlace(VpnPlace.MAINLAND).withRoutedSite(null, "foreign.example.com")
        val rules = config(settings, allowed = listOf("foreign.example.com")).rules()
        val first = rules.first { it.has("domain", "domain:foreign.example.com") }
        assertEquals("only past the filters", "allowed-again", first.exit())
        assertEquals("proxy", rules.last { it.has("domain", "domain:foreign.example.com") }.exit())
        assertTrue("no app takes it elsewhere", rules.none { it.has("domain", "domain:foreign.example.com") && it.has("process") })
    }

    @Test
    fun `abroad AI goes direct only while no server fits`() {
        val onlyHk = VpnSettings(profiles = listOf(server("hk", "HK")), activeProfileId = "hk").withPlace(VpnPlace.ABROAD)
        assertEquals("AI refuses Hong Kong too", TrafficRoute.DIRECT, onlyHk.routeOf(TrafficKind.AI).target)
        assertEquals("JP", onlyHk.copy(profiles = onlyHk.profiles + server("jp", "JP")).withRoutesForNewServers(onlyHk).routeOf(TrafficKind.AI).target)
        val untagged = VpnSettings(profiles = listOf(server("x", "")), activeProfileId = "x").withPlace(VpnPlace.ABROAD)
        assertEquals("nobody knows where it is", TrafficRoute.DIRECT, untagged.routeOf(TrafficKind.AI).target)
        val chosen = base.withPlace(VpnPlace.ABROAD).withChosenRoute(TrafficKind.AI, TrafficRoute.DIRECT)
        assertEquals("a new server does not undo the choice", TrafficRoute.DIRECT, chosen.copy(profiles = chosen.profiles + server("us", "US")).withRoutesForNewServers(chosen).routeOf(TrafficKind.AI).target)
    }
}
