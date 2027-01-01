package com.opsdeck.app.vpn

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Pictures and videos in WeChat load while ads are blocked, whatever the filter lists say about their servers. */
@RunWith(RobolectricTestRunner::class)
class WeChatMediaTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val url = "https://lists.example.net/wechat.txt"
    private val cacheFile get() = AdBlockListManager.cacheFileForListId(ctx, AdBlockListManager.customListId(url))

    private val media = listOf(
        "wxsnsdy.wxs.qq.com", "wxsnsdythumb.wxs.qq.com", "wxsnsdy.tc.qq.com", "wxsnsdy.video.qq.com", "gvideo.qpic.cn", "dns.weixin.qq.com.cn",
        // In no list by themselves, only below wxs.qq.com
        "sns-video-hw.wxs.qq.com", "sns-video-bj.wxs.qq.com",
        // In no list
        "szmmsns.qpic.cn", "mmbiz.qpic.cn", "vweixinf.tc.qq.com"
    )
    private val ads = listOf("wxsnsad.tc.qq.com", "wxa.wxs.qq.com", "wximg.wxs.qq.com", "wxsmw.wxs.qq.com", "v.gdt.qq.com")

    private val settings = VpnSettings(customAdBlockListUrls = listOf(url), geositeAdsEnabled = false, trafficRoutesEnabled = true)

    /** What AWAvenue and anti-AD said on Dec 31, 2026, as a phone has them from before this version. */
    @Before
    fun setUp() {
        cacheFile.parentFile?.mkdirs()
        cacheFile.writeText(
            (listOf("# format_v=2", "# geosite_deduped=0", "wxs.qq.com") + media.take(6) + ads).joinToString("\n")
        )
        AdBlockListManager.invalidateDomainCache()
    }

    @After
    fun tearDown() {
        cacheFile.delete()
        AdBlockListManager.invalidateDomainCache()
    }

    private fun config(s: VpnSettings): JsonObject {
        val china = s.effectiveAllowedDomains.filter { it.endsWith(".qq.com") || it.endsWith(".cn") }.toSet()
        val lists = VpnServiceRuntimeSupport.resolveAdBlockRuntimeInputs(ctx, s, adBlockOn = true).copy(allowedByKind = mapOf(TrafficKind.CHINA to china))
        return JsonParser.parseString(
            VpnCoreLaunchSupport.buildCoreConfigJson(
                isAdBlockOnly = false, isProxyOnly = false, settings = s, routingMode = VpnRoutingMode.BYPASS_LAN_AND_PRIVATE,
                profile = VpnProfile(id = "p", name = "P", vlessUri = "trojan://not-a-password@198.51.100.20:443?security=tls&sni=t.example.net&type=tcp#T"),
                adBlockOn = true, hasGeositeDat = true, adBlock = lists,
                localProxy = OpsDeckVpnService.LocalHttpProxyEndpoint(20809, "app", "not-a-password", "app-ssh"), localSocksPort = 20808,
                trafficRoutes = listOf(TrafficRouteRule(TrafficKind.CHINA, RouteExit.Direct, appIds = listOf(10_102)))
            )
        ).asJsonObject
    }

    private fun covers(rule: String, host: String) = rule.startsWith("domain:") && rule.removePrefix("domain:").let { host == it || host.endsWith(".$it") }

    private fun JsonObject.isAnsweredWithNothing(host: String) = getAsJsonObject("dns").getAsJsonObject("hosts").keySet().any { covers(it, host) }

    /** The way out of the first rule that names [host], for an app that no route knows. */
    private fun JsonObject.exitOf(host: String): String? = getAsJsonObject("routing").getAsJsonArray("rules").map { it.asJsonObject }
        .filterNot { it.has("process") }
        .firstOrNull { rule -> rule.getAsJsonArray("domain")?.any { covers(it.asString, host) } == true }?.get("outboundTag")?.asString?.let { TrafficRouteTags.split(it).second }

    private fun resolversOf(s: VpnSettings) = config(s).getAsJsonObject("dns").getAsJsonArray("servers").map { server ->
        if (server.isJsonObject) server.asJsonObject.let { it.get("address").asString to it.getAsJsonArray("domains")?.map { d -> d.asString } } else server.asString to null
    }

    /** rc.23: one missing answer of AliDNS, and the ad-blocking resolver decided about WeChat's servers. */
    @Test
    fun `without an answer from AliDNS a Chinese name does not go to the ad-blocking resolver`() {
        val china = resolversOf(settings).filter { (_, domains) -> domains != null && "geosite:cn" in domains }.map { it.first }
        assertEquals(listOf("https://dns.alidns.com/dns-query", "https://cloudflare-dns.com/dns-query"), china)
        val rest = resolversOf(settings).filter { it.second == null }.map { it.first }
        assertEquals("other names still go there", XrayConfigBuilder.ADBLOCK_DNS_SERVERS, rest.take(2))
        // Without it the next resolver is an ordinary one anyway
        val plain = resolversOf(settings.copy(useAdBlockDns = false))
        assertEquals(1, plain.count { (_, domains) -> domains != null && "geosite:cn" in domains })
        assertEquals("https://cloudflare-dns.com/dns-query", plain.first { it.second == null }.first)
    }

    @Test
    fun `pictures and videos go direct and ads stay blocked`() {
        val config = config(settings)
        media.forEach { host ->
            assertFalse("$host has an address", config.isAnsweredWithNothing(host))
            assertTrue("$host: ${config.exitOf(host)}", config.exitOf(host) in listOf("direct", null))
        }
        media.take(6).forEach { assertEquals(it, "direct", config.exitOf(it)) }
        ads.forEach { host ->
            assertTrue(host, config.isAnsweredWithNothing(host))
            assertEquals(host, "block", config.exitOf(host))
        }
    }

    @Test
    fun `the lists in the app alone block the ads and nothing else of WeChat`() {
        val config = config(settings.copy(customAdBlockListUrls = emptyList()))
        media.forEach { assertFalse(it, config.isAnsweredWithNothing(it)) }
        ads.forEach { assertTrue(it, config.isAnsweredWithNothing(it)) }
    }

    @Test
    fun `the site check says why, and a site the user blocks stays blocked`() {
        val seen = AdBlockDomainInspector.inspect(ctx, "wxsnsdythumb.wxs.qq.com", settings)
        assertEquals(AdBlockDomainVerdict.NOT_BLOCKED to listOf(AdBlockDomainInspector.REASON_WECHAT), seen.verdict to seen.matchedSources)
        assertEquals(AdBlockDomainVerdict.NOT_BLOCKED, AdBlockDomainInspector.inspect(ctx, "sns-video-hw.wxs.qq.com", settings).verdict)
        assertEquals(AdBlockDomainVerdict.BLOCKED_FILTER, AdBlockDomainInspector.inspect(ctx, "wxsnsad.tc.qq.com", settings).verdict)

        val own = settings.copy(customBlockedDomains = listOf("wxsnsdy.wxs.qq.com"))
        assertEquals(AdBlockDomainVerdict.BLOCKED_CUSTOM, AdBlockDomainInspector.inspect(ctx, "wxsnsdy.wxs.qq.com", own).verdict)
        assertEquals("block", config(own).exitOf("wxsnsdy.wxs.qq.com"))
    }
}
