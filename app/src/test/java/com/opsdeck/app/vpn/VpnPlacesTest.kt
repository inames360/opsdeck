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
                trafficRoutes = settings.trafficRouteRules(main, mapOf("com.openai.chatgpt" to 10101), "self"), restDirect = settings.sendsRestDirect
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
        assertEquals(listOf("JP", "HK", "DIRECT", "DIRECT"), off.withPlace(VpnPlace.ABROAD).targets())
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
        assertEquals(listOf("JP", "HK", "DIRECT", "DIRECT"), away.targets())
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
    fun `abroad AI and Hong Kong use a server, and Google does not follow Hong Kong addresses`() {
        val config = config(base.withPlace(VpnPlace.ABROAD), adBlock = false)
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
        prefs.saveVpnSettings(mine)
        val loaded = prefs.loadVpnSettings()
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
        assertEquals(listOf("DIRECT", "HK", "DIRECT", "DIRECT"), arrive(VpnPlace.ABROAD, hk).targets())
        assertEquals(listOf("JP", "DIRECT", "DIRECT", "DIRECT"), arrive(VpnPlace.HONG_KONG, hk, server("jp", "JP")).targets())
        val mainland = arrive(VpnPlace.MAINLAND, hk, server("jp", "JP"))
        assertEquals(listOf("JP", "HK", "DIRECT", ""), mainland.targets())
        assertTrue("not a change of the user", mainland.hasUsualRoutes(VpnPlace.MAINLAND))
    }

    @Test
    fun `new servers never move traffic that already has a way out or that the user sent elsewhere`() {
        val us = VpnSettings(profiles = listOf(server("us", "US")), activeProfileId = "us").withPlace(VpnPlace.MAINLAND)
        assertEquals("US", us.routeOf(TrafficKind.AI).target)
        assertEquals("an account must not change its country by itself", "US", us.copy(profiles = us.profiles + server("jp", "JP")).withRoutesForNewServers(us).routeOf(TrafficKind.AI).target)
        val own = us.withRoute(TrafficRoute(TrafficKind.HONG_KONG, TrafficRoute.DIRECT))
        assertEquals(TrafficRoute.DIRECT, own.copy(profiles = own.profiles + server("hk", "HK")).withRoutesForNewServers(own).routeOf(TrafficKind.HONG_KONG).target)
        // Its only server does not say where it is, and AI works through it
        val unknown = VpnSettings(profiles = listOf(server("x", "")), activeProfileId = "x").withPlace(VpnPlace.HONG_KONG)
        assertEquals(TrafficRoute.MAIN_SERVER, unknown.routeOf(TrafficKind.AI).target)
        assertEquals(TrafficRoute.MAIN_SERVER, unknown.copy(profiles = unknown.profiles + server("jp", "JP")).withRoutesForNewServers(unknown).routeOf(TrafficKind.AI).target)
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
            assertEquals("not the direct way of this phone itself", "direct-lan", second.first { it.has("ip", "geoip:cn") && !it.has("user") }.exit())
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

    @Test
    fun `abroad AI uses a server because some countries refuse it, and the user can send it direct`() {
        val abroad = base.withPlace(VpnPlace.ABROAD)
        assertTrue(abroad.sendsAiThroughServer)
        assertEquals("route-ai", config(abroad).exitOf("domain", "geosite:category-ai-!cn"))
        assertEquals("direct", config(abroad).rules().last().exit())

        val direct = abroad.withAiThroughServer(false)
        assertEquals(listOf("DIRECT", "HK", "DIRECT", "DIRECT"), direct.targets())
        assertFalse(direct.sendsAiThroughServer)
        assertEquals("direct", config(direct).exitOf("domain", "geosite:category-ai-!cn"))
        assertTrue("the switch is not an own route", direct.hasUsualRoutes(VpnPlace.ABROAD))
        assertFalse(abroad.withRoute(TrafficRoute(TrafficKind.AI, "SG")).hasUsualRoutes(VpnPlace.ABROAD))

        val nextTrip = direct.withPlace(VpnPlace.HONG_KONG)
        assertEquals("Hong Kong always needs a server for AI", "JP", nextTrip.routeOf(TrafficKind.AI).target)
        assertEquals("kept for the next trip", direct.targets(), nextTrip.withPlace(VpnPlace.ABROAD).targets())
        assertEquals(abroad.targets(), direct.withAiThroughServer(true).targets())
    }

    @Test
    fun `abroad AI goes direct only while no server fits`() {
        val onlyHk = VpnSettings(profiles = listOf(server("hk", "HK")), activeProfileId = "hk").withPlace(VpnPlace.ABROAD)
        assertEquals(TrafficRoute.DIRECT, onlyHk.routeOf(TrafficKind.AI).target)
        assertNull("AI refuses Hong Kong too, so there is nothing to switch on", onlyHk.aiServerAbroad())
        assertEquals("JP", onlyHk.copy(profiles = onlyHk.profiles + server("jp", "JP")).withRoutesForNewServers(onlyHk).routeOf(TrafficKind.AI).target)

        val untagged = VpnSettings(profiles = listOf(server("x", "")), activeProfileId = "x").withPlace(VpnPlace.ABROAD)
        assertEquals("nobody knows where it is", TrafficRoute.DIRECT, untagged.routeOf(TrafficKind.AI).target)
        assertEquals("but the user may", TrafficRoute.MAIN_SERVER, untagged.withAiThroughServer(true).routeOf(TrafficKind.AI).target)

        val chosen = base.withPlace(VpnPlace.ABROAD).withAiThroughServer(false)
        assertEquals("a new server does not undo the choice", TrafficRoute.DIRECT, chosen.copy(profiles = chosen.profiles + server("us", "US")).withRoutesForNewServers(chosen).routeOf(TrafficKind.AI).target)
    }
}
