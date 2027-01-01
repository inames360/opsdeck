package com.opsdeck.app.vpn

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.opsdeck.app.model.SecurityPreferences
import com.opsdeck.app.vpn.NewRouteApps.hasRouteFor
import com.opsdeck.app.work.AdBlockRefreshWorker
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 1.1.0-rc.8: what the audits of the VPN, the ad block and the routes found. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class Rc8AuditFixesTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private fun server(id: String, country: String) = VpnProfile(
        id = id, name = id, countryCode = country,
        vlessUri = "vless://11111111-2222-3333-4444-555555555555@$id.example.net:443?security=tls&type=ws&host=$id.example.net&path=/x"
    )

    private val main = server("us", "US")
    private val base = VpnSettings(profiles = listOf(main, server("jp", "JP"), server("hk", "HK")), activeProfileId = "us")
    private val appIds = mapOf("com.openai.chatgpt" to 10101, "com.tencent.mm" to 10102, "com.lihkg.app" to 10103)

    private fun config(
        settings: VpnSettings,
        allowed: List<String> = emptyList(),
        blocked: List<String> = emptyList(),
        listed: List<String> = emptyList(),
        lan: Boolean = false
    ): JsonObject = JsonParser.parseString(
        XrayConfigBuilder.buildXrayConfigJson(
            vlessUri = main.vlessUri, hasGeoData = true, hasGeoIpData = true, localHttpProxyUser = "app", localHttpProxyPassword = "pw",
            customAllowedDomains = allowed, aiAllowedDomains = allowed.toSet(), customBlockedDomains = blocked, filterListDomains = listed, allowLanProxy = lan,
            trafficRoutes = settings.trafficRouteRules(main, appIds, "self"), restDirect = settings.sendsRestDirect
        )
    ).asJsonObject

    private fun JsonObject.rules() = getAsJsonObject("routing").getAsJsonArray("rules").map { it.asJsonObject }
    private fun JsonObject.has(field: String, value: String) = getAsJsonArray(field)?.any { it.asString == value } == true
    private fun JsonObject.exit() = TrafficRouteTags.split((get("balancerTag") ?: get("outboundTag")).asString).second

    // Routes

    @Test
    fun `an AI site opened inside a Chinese or Hong Kong app takes the AI route`() {
        for (place in listOf(VpnPlace.MAINLAND, VpnPlace.HONG_KONG)) {
            val settings = base.withPlace(place).let { it.withRoute(it.routeOf(TrafficKind.CHINA).copy(addedApps = listOf("com.tencent.mm"))) }
            assertTrue("com.tencent.mm" in settings.appsOf(TrafficKind.CHINA, appIds.keys, "self"))
            for (allowed in listOf(emptyList(), listOf("chatgpt.com"))) {
                val rules = config(settings, allowed).rules()
                fun first(field: String, value: String) = rules.indexOfFirst { it.has(field, value) }
                assertEquals("route-ai", rules[first("domain", "geosite:category-ai-!cn")].exit())
                // The first rule that fits the app and the site at once
                val hit = rules.first { rule ->
                    val fitsSite = rule.get("domain") == null || rule.has("domain", "domain:chatgpt.com") || rule.has("domain", "geosite:category-ai-!cn")
                    val fitsApp = rule.get("process") == null || rule.has("process", "10102")
                    val saysSomething = rule.get("domain") != null || rule.get("process") != null
                    val fromApp = rule.get("inboundTag") == null || rule.has("inboundTag", "tun-in")
                    fitsSite && fitsApp && saysSomething && fromApp && rule.get("user") == null && rule.get("port") == null
                }
                assertEquals("$place $allowed", "route-ai", hit.exit())
                assertTrue("AI apps still come first", first("process", "10101") < first("process", "10102"))
            }
        }
    }

    @Test
    fun `the mainland uses any server that AI accepts instead of Hong Kong`() {
        val settings = VpnSettings(profiles = listOf(server("hk", "HK"), server("fr", "FR")), activeProfileId = "hk")
        assertEquals("FR", settings.withPlace(VpnPlace.MAINLAND).routeOf(TrafficKind.AI).target)
        assertEquals("", VpnSettings(profiles = listOf(server("hk", "HK"))).withPlace(VpnPlace.MAINLAND).routeOf(TrafficKind.AI).target)
    }

    @Test
    fun `devices at home are reached directly in every place, but not without places`() {
        VpnPlace.entries.forEach { place ->
            val config = config(base.withPlace(place))
            assertEquals("$place", "direct", config.rules().first { it.has("ip", "192.168.0.0/16") && it.has("ip", "10.0.0.0/8") }.exit())
        }
        assertTrue(config(base).rules().none { it.has("ip", "192.168.0.0/16") && it.exit() == "direct" })
    }

    @Test
    fun `three letters name the same country as two`() {
        assertEquals(listOf("HK", "JP", "US", "OTHER"), listOf("HKG", "JPN", "US", "").map { VpnServerSwitchEngine.inferCountryCode(server("x", it)) })
        assertEquals("XYZ", VpnServerSwitchEngine.inferCountryCode(server("x", "xyz")))
        val settings = VpnSettings(profiles = listOf(server("hk", "HKG"), server("jp", "JPN")), activeProfileId = "hk", preferredCountryCode = "JPN")
        assertEquals("JP", settings.withPlace(VpnPlace.MAINLAND).routeOf(TrafficKind.AI).target)
        assertEquals("HK", settings.withPlace(VpnPlace.MAINLAND).routeOf(TrafficKind.HONG_KONG).target)
        assertEquals("JP", TrafficRoute.cleanTarget("jpn"))
        val prefs = SecurityPreferences(ctx)
        prefs.saveVpnSettings(settings)
        prefs.invalidateCaches()
        assertEquals("JP", SecurityPreferences(ctx).loadVpnSettings().preferredCountryCode)
    }

    @Test
    fun `the running servers include those of the routes`() {
        val settings = base.copy(profiles = base.profiles + server("de", "DE")).withPlace(VpnPlace.HONG_KONG).copy(onlyChosenCountries = true)
            .withRoute(TrafficRoute(TrafficKind.AI, "JP"))
        assertEquals(setOf("jp"), RunningRoutes(settings, settings.trafficRouteRules(main, emptyMap(), "self")).serverIds)
    }

    @Test
    fun `a new app matters only when a route is for it`() {
        val settings = base.withPlace(VpnPlace.HONG_KONG)
        assertTrue(settings.hasRouteFor("com.openai.chatgpt", "self"))
        assertFalse(settings.hasRouteFor("org.example.notes", "self"))
        assertFalse(base.hasRouteFor("com.openai.chatgpt", "self"))
    }

    // Ad block

    @Test
    fun `rules that change a page do not block the site`() {
        val rules = """
            youtube.com#%#//scriptlet('set-constant', 'x', 'true')
            a.example.net#${'$'}#body { overflow: auto !important; }
            b.example.net#${'$'}?#div:contains(ad) { display: none; }
            c.example.net#@${'$'}#body { overflow: auto; }
            d.example.net#@%#//scriptlet('x')
            e.example.net##.ad
            0.0.0.0 ads1.example.net # comment
            ads2.example.net # comment
            ||ads3.example.net^
        """.trimIndent()
        assertEquals(listOf("ads1.example.net", "ads2.example.net", "ads3.example.net"), AdBlockListManager.parseFilterListDomains(rules))
    }

    @Test
    fun `a list cannot take away the addresses that the app itself needs`() {
        val config = config(base.withPlace(VpnPlace.MAINLAND), listed = listOf("dns.alidns.com", "alidns.com", "us.example.net", "jp.example.net", "ads.example.net"), blocked = listOf("dns.google"))
        val hosts = config.getAsJsonObject("dns").getAsJsonObject("hosts")
        assertEquals("0.0.0.0", hosts.get("domain:ads.example.net").asString)
        listOf("dns.alidns.com", "alidns.com", "us.example.net", "jp.example.net", "dns.google").forEach { assertNull(it, hosts.get("domain:$it")) }
        val block = config.rules().first { it.has("domain", "domain:alidns.com") }
        assertEquals("apps are still refused", "block", block.exit())
    }

    @Test
    fun `links in e-mails and sign-in by phone number work, ads in the same style stay blocked`() {
        val allowed = VpnSettings().effectiveAllowedDomains
        assertTrue(allowed.containsAll(listOf("click.uber.com", "clicks.eventbrite.com", "id6.me", "enrichgw.10010.com")))
        listOf("click.aliexpress.com", "click.adpile.net", "10010.com", "cmpassport.com", "log1.cmpassport.com").forEach { assertFalse(it, it in allowed) }
        assertFalse("id6.me" in VpnSettings(customBlockedDomains = listOf("id6.me")).effectiveAllowedDomains)
        val seen = AdBlockDomainInspector.inspect(ctx, "id6.me", VpnSettings())
        assertEquals(AdBlockDomainVerdict.NOT_BLOCKED to listOf("Signs in with the phone number"), seen.verdict to seen.matchedSources)
    }

    @Test
    fun `the site check follows the tunnel where an allowed site is below a blocked one`() {
        val settings = VpnSettings(customAllowedDomains = listOf("example.com", "ok.ads.example.com"), customBlockedDomains = listOf("ads.example.com", "pop.example.com"), geositeAdsEnabled = false)
        assertEquals(AdBlockDomainVerdict.ALLOWED_BY_USER, AdBlockDomainInspector.inspect(ctx, "foo.ads.example.com", settings).verdict)
        assertEquals(AdBlockDomainVerdict.BLOCKED_CUSTOM, AdBlockDomainInspector.inspect(ctx, "a.pop.example.com", settings).verdict)
    }

    @Test
    fun `new lists wait for the connection they were loaded in`() {
        AdBlockRefreshWorker.waitingSessionId = OpsDeckVpnService.state.value.sessionId + 7L
        AdBlockRefreshWorker.applyWaiting(ctx)
        assertEquals("another connection has them already", 0L, AdBlockRefreshWorker.waitingSessionId)
    }

    // Service

    @Test
    fun `a waiting retry ends with the first of two quick requests`() = runTest {
        val jobs = VpnTunnelJobs(backgroundScope, Any(), { false }, { true })
        val ended = CompletableDeferred<Unit>()
        jobs.launch { try { awaitCancellation() } finally { ended.complete(Unit) } }
        runCurrent()
        val ran = mutableListOf<Int>()
        jobs.launch { ran += 1 }
        jobs.launch { ran += 2 }
        runCurrent()
        assertTrue(ended.isCompleted)
        assertEquals(listOf(2), ran)
    }

    @Test
    fun `an old start that fails does not cancel the wish behind a newer one`() {
        val wishes = mutableListOf<Boolean>()
        val requests = VpnStartRequestTracker(publish = {}, syncSurfaces = {}, stopForegroundAndRemove = {}, stopSelfResult = {}, setUserWantsVpn = { wishes += it })
        requests.onStartCommand(1)
        requests.onStartCommand(2)
        requests.coreStartFailed(1, VpnRuntimeSnapshot())
        assertTrue(wishes.isEmpty())
        requests.coreStartFailed(2, VpnRuntimeSnapshot())
        assertEquals(listOf(false), wishes)
    }
}
