package com.opsdeck.app.vpn

import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class XrayConfigBuilderTest {

    private val edgeRealityUri =
        "vless://11111111-2222-3333-4444-555555555555@198.51.100.13:443" +
            "?type=tcp&security=reality&sni=www.example.com&fp=chrome" +
            "&sid=abcd1234&pbk=FakeRealityPublicKeyForUnitTestsOnly0000000&flow=xtls-rprx-vision#delta-reality"

    private val ociXhttpUri =
        "vless://aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee@golf.example.net:443" +
            "?type=xhttp&security=tls&sni=golf.example.net&host=golf.example.net&path=/xhttp#golf-xhttp"

    @Test
    fun `parses delta VLESS-REALITY URI with xtls-rprx-vision and fp=chrome`() {
        val parsed = XrayConfigBuilder.parseVlessUri(edgeRealityUri)
        assertNotNull(parsed)
        assertEquals("11111111-2222-3333-4444-555555555555", parsed!!.uuid)
        assertEquals("198.51.100.13", parsed.address)
        assertEquals(443, parsed.port)
        assertEquals("raw", parsed.network)
        assertEquals("reality", parsed.security)
        assertEquals("www.example.com", parsed.sni)
        assertEquals("chrome", parsed.fingerprint)
        assertEquals("FakeRealityPublicKeyForUnitTestsOnly0000000", parsed.publicKey)
        assertEquals("abcd1234", parsed.shortId)
        assertEquals("xtls-rprx-vision", parsed.flow)
        assertEquals("delta-reality", parsed.remark)
    }

    @Test
    fun `global no-routing mode uses valid Xray TUN schema, routes only TUN port-53 DNS, and applies low-power tuning`() {
        val json = XrayConfigBuilder.buildXrayConfigJson(
            vlessUri = edgeRealityUri,
            routingMode = VpnRoutingMode.GLOBAL_NO_ROUTING,
            adBlockEnabled = false,
            useAdBlockDns = false,
            lowPowerMode = true
        )
        val root = JsonParser.parseString(json).asJsonObject
        assertEquals("error", root.getAsJsonObject("log").get("loglevel").asString)
        assertTrue("Expected stats block present for outbound traffic accounting", root.has("stats"))
        assertTrue("Expected lean policy block in low-power mode", root.has("policy"))

        val inbounds = root.getAsJsonArray("inbounds")
        assertEquals(2, inbounds.size())
        val tunIn = inbounds[0].asJsonObject
        assertEquals("tun", tunIn.get("protocol").asString)
        assertEquals(0, tunIn.get("port").asInt)
        assertEquals(1500, tunIn.getAsJsonObject("settings").get("mtu").asInt)

        val rules = root.getAsJsonObject("routing").getAsJsonArray("rules")
        assertEquals("Only TUN port-53 DNS, dns-internal proxy, and QUIC UDP-443 block rules should exist in No-Routing mode", 3, rules.size())
        assertEquals("dns-out", rules[0].asJsonObject.get("outboundTag").asString)

        val dnsServers = root.getAsJsonObject("dns").getAsJsonArray("servers")
        assertEquals("1.1.1.1", dnsServers[0].asString)
        val proxyOutbound = root.getAsJsonArray("outbounds")[0].asJsonObject
        assertEquals("vless", proxyOutbound.get("protocol").asString)
        assertEquals("reality", proxyOutbound.getAsJsonObject("streamSettings").get("security").asString)
    }

    @Test
    fun `adblock enabled merges EasyList filter domains, geosite ads, custom domains, and ad-blocking DNS`() {
        val json = XrayConfigBuilder.buildXrayConfigJson(
            vlessUri = ociXhttpUri,
            routingMode = VpnRoutingMode.GLOBAL_NO_ROUTING,
            adBlockEnabled = true,
            useAdBlockDns = true,
            customBlockedDomains = listOf("tracker.example.com"),
            filterListDomains = listOf("easylist-ad.example.net", "china-ad.example.cn"),
            includeGeositeAds = true
        )
        val root = JsonParser.parseString(json).asJsonObject
        val dnsServers = root.getAsJsonObject("dns").getAsJsonArray("servers")
        assertTrue(dnsServers.any { it.isJsonObject && it.asJsonObject.get("address").asString == "76.76.2.2" })

        val rules = root.getAsJsonObject("routing").getAsJsonArray("rules")
        val blockRule = rules.map { it.asJsonObject }.first { it.get("outboundTag").asString == "block" }
        val domains = blockRule.getAsJsonArray("domain").map { it.asString }
        assertTrue(domains.contains("geosite:category-ads-all"))
        assertTrue(domains.contains("domain:doubleclick.net"))
        assertTrue(domains.contains("domain:easylist-ad.example.net"))
        assertTrue(domains.contains("domain:china-ad.example.cn"))
        assertTrue(domains.contains("domain:tracker.example.com"))
    }

    @Test
    fun `bypass LAN and Tailscale mode adds direct CIDR routing rule`() {
        val json = XrayConfigBuilder.buildXrayConfigJson(
            vlessUri = edgeRealityUri,
            routingMode = VpnRoutingMode.BYPASS_LAN_AND_PRIVATE,
            adBlockEnabled = false
        )
        val root = JsonParser.parseString(json).asJsonObject
        val rules = root.getAsJsonObject("routing").getAsJsonArray("rules")
        val directRule = rules.map { it.asJsonObject }.first { it.get("outboundTag").asString == "direct" }
        val ips = directRule.getAsJsonArray("ip").map { it.asString }
        assertTrue(ips.contains("192.168.0.0/16"))
        assertTrue(ips.contains("100.64.0.0/10"))
    }

    @Test
    fun `per-profile routing override takes precedence over global default`() {
        val directProxy = VpnProfile(
            id = "p1",
            name = "delta-direct",
            vlessUri = edgeRealityUri,
            routingModeOverride = VpnRoutingMode.GLOBAL_NO_ROUTING
        )
        val inheritedProxy = VpnProfile(
            id = "p2",
            name = "golf-split",
            vlessUri = ociXhttpUri,
            routingModeOverride = null
        )
        val settings = VpnSettings(
            profiles = listOf(directProxy, inheritedProxy),
            defaultRoutingMode = VpnRoutingMode.BYPASS_LAN_AND_PRIVATE
        )
        assertEquals(VpnRoutingMode.GLOBAL_NO_ROUTING, settings.effectiveRoutingMode(directProxy))
        assertEquals(VpnRoutingMode.BYPASS_LAN_AND_PRIVATE, settings.effectiveRoutingMode(inheritedProxy))
        assertNull(XrayConfigBuilder.parseVlessUri("http://not-vless"))
    }

    @Test
    fun `CN-only adblock sinks CN ad domains at DNS hosts layer without blocking global defaults`() {
        val json = XrayConfigBuilder.buildXrayConfigJson(
            vlessUri = edgeRealityUri,
            routingMode = VpnRoutingMode.BYPASS_LAN_AND_CN,
            adBlockEnabled = true,
            useAdBlockDns = false,
            filterListDomains = AdBlockListManager.BUILTIN_CN_AD_DOMAINS,
            includeGeositeAds = false,
            includeDefaultDomains = false
        )
        val root = JsonParser.parseString(json).asJsonObject
        val hosts = root.getAsJsonObject("dns").getAsJsonObject("hosts")
        assertEquals("0.0.0.0", hosts.get("domain:ads5-normal-hl.zijieapi.com")?.asString)
        assertEquals("0.0.0.0", hosts.get("domain:mobads.baidu.com")?.asString)
        assertEquals(null, hosts.get("domain:doubleclick.net"))

        val rules = root.getAsJsonObject("routing").getAsJsonArray("rules")
        val blockRule = rules.map { it.asJsonObject }.first { it.get("outboundTag").asString == "block" }
        val domains = blockRule.getAsJsonArray("domain").map { it.asString }
        assertTrue(domains.contains("domain:ads5-normal-hl.zijieapi.com"))
        assertFalse(domains.contains("domain:doubleclick.net"))
    }
}
