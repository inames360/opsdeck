package com.opsdeck.app

import com.google.gson.JsonParser
import com.opsdeck.app.model.CoreLog
import com.opsdeck.app.vpn.ProxyUriCodec
import com.opsdeck.app.vpn.VpnRoutingMode
import com.opsdeck.app.vpn.XrayConfigBuilder
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.0.0-rc.8: `:core:vpn` holds the pure Xray config and proxy URI code, testable with no Android or app types. */
class CoreVpnModuleTest {

    private val uri =
        "vless://11111111-2222-3333-4444-555555555555@198.51.100.10:8443?security=tls&sni=edge.example.net&type=grpc&serviceName=svc#Edge"

    @After
    fun tearDown() {
        CoreLog.debugSink = null
    }

    @Test
    fun `routing mode names stay stable because settings store them by name`() {
        assertEquals(
            listOf("GLOBAL_NO_ROUTING", "BYPASS_LAN_AND_PRIVATE", "BYPASS_LAN_AND_CN", "BYPASS_LAN_CN_HK"),
            VpnRoutingMode.entries.map { it.name }
        )
    }

    @Test
    fun `proxy uri parses and round trips`() {
        val parsed = ProxyUriCodec.parseProxyUri(uri)
        assertNotNull(parsed)
        val cfg = requireNotNull(parsed)
        assertEquals("198.51.100.10", cfg.address)
        assertEquals(8443, cfg.port)
        assertEquals("grpc", cfg.network)
        assertEquals("svc", cfg.serviceName)
        val again = ProxyUriCodec.parseProxyUri(ProxyUriCodec.buildProxyUri(cfg))
        assertEquals(cfg.address, again?.address)
        assertEquals(cfg.uuid, again?.uuid)
        assertNull(ProxyUriCodec.parseProxyUri("not a uri"))
    }

    @Test
    fun `xray config json has a proxy outbound for the parsed server`() {
        val json = XrayConfigBuilder.buildXrayConfigJson(uri, routingMode = VpnRoutingMode.BYPASS_LAN_AND_PRIVATE)
        val root = JsonParser.parseString(json).asJsonObject
        assertTrue(root.has("outbounds"))
        assertTrue(json.contains("198.51.100.10"))
    }

    @Test
    fun `tun dns servers follow the adblock switch`() {
        assertEquals(XrayConfigBuilder.ADBLOCK_DNS_SERVERS, XrayConfigBuilder.tunDnsServers(adBlockOn = true, useAdBlockDns = true))
        assertEquals(XrayConfigBuilder.PLAIN_DNS_SERVERS, XrayConfigBuilder.tunDnsServers(adBlockOn = true, useAdBlockDns = false))
    }

    @Test
    fun `core log forwards to the sink the app sets and drops messages without one`() {
        CoreLog.d("t", "dropped")
        val seen = mutableListOf<String>()
        CoreLog.debugSink = { tag, message -> seen.add("$tag:$message") }
        CoreLog.d("XrayOutboundBuilder", "resolve: UnknownHostException")
        assertEquals(listOf("XrayOutboundBuilder:resolve: UnknownHostException"), seen)
    }

    @Test
    fun `bypass LAN CN HK routes CN and HK direct while pinning Google and AI to proxy`() {
        val json = XrayConfigBuilder.buildXrayConfigJson(
            vlessUri = uri,
            routingMode = VpnRoutingMode.BYPASS_LAN_CN_HK,
            adBlockEnabled = false,
            hasGeoData = true,
            hasGeoIpData = true
        )
        assertFalse("geosite:hk does not exist in bundled geosite.dat", json.contains("geosite:hk"))
        val root = JsonParser.parseString(json).asJsonObject
        val routing = root.getAsJsonObject("routing")
        assertEquals("IPIfNonMatch", routing.get("domainStrategy").asString)

        val rules = routing.getAsJsonArray("rules").map { it.asJsonObject }
        val aiGoogleProxyIdx = rules.indexOfFirst { r ->
            r.get("outboundTag")?.asString == "proxy" &&
                r.getAsJsonArray("domain")?.let { d ->
                    d.any { it.asString == "geosite:google" } && d.any { it.asString == "geosite:category-ai-!cn" }
                } == true
        }
        val geoIpDirectIdx = rules.indexOfFirst { r ->
            r.get("outboundTag")?.asString == "direct" &&
                r.getAsJsonArray("ip")?.let { ips ->
                    ips.any { it.asString == "geoip:private" } &&
                        ips.any { it.asString == "geoip:cn" } &&
                        ips.any { it.asString == "geoip:hk" }
                } == true
        }
        val domainDirectIdx = rules.indexOfFirst { r ->
            r.get("outboundTag")?.asString == "direct" &&
                r.getAsJsonArray("domain")?.let { d ->
                    d.any { it.asString == "geosite:private" } &&
                        d.any { it.asString == "geosite:cn" } &&
                        d.any { it.asString == "domain:hk" }
                } == true
        }
        val alidnsDirect = rules.any { r ->
            r.get("outboundTag")?.asString == "direct" &&
                r.getAsJsonArray("inboundTag")?.any { it.asString == "dns-internal" } == true &&
                r.getAsJsonArray("ip")?.any { it.asString == "223.5.5.5" } == true
        }

        assertTrue(aiGoogleProxyIdx >= 0)
        assertTrue(geoIpDirectIdx > aiGoogleProxyIdx)
        assertTrue(domainDirectIdx > aiGoogleProxyIdx)
        assertTrue(alidnsDirect)
    }

    @Test
    fun `custom bypassGeoIpCountries normalizes, routes in split mode, and is ignored in global mode`() {
        assertEquals(
            listOf("HK", "JP", "TW"),
            XrayConfigBuilder.normalizeGeoIpBypassCountries(listOf(" hk ", "jp", "invalid", "TW", "HK"))
        )

        val splitJson = XrayConfigBuilder.buildXrayConfigJson(
            vlessUri = uri,
            routingMode = VpnRoutingMode.BYPASS_LAN_AND_PRIVATE,
            adBlockEnabled = false,
            hasGeoData = true,
            hasGeoIpData = true,
            bypassGeoIpCountries = listOf("hk", "jp", "invalid", "TW")
        )
        val splitRoot = JsonParser.parseString(splitJson).asJsonObject
        val splitRouting = splitRoot.getAsJsonObject("routing")
        assertEquals("IPIfNonMatch", splitRouting.get("domainStrategy").asString)
        val splitRules = splitRouting.getAsJsonArray("rules").map { it.asJsonObject }
        val geoRule = splitRules.firstOrNull { r ->
            r.get("outboundTag")?.asString == "direct" &&
                r.getAsJsonArray("ip")?.any { it.asString == "geoip:hk" } == true
        }
        assertNotNull(geoRule)
        val geoIps = geoRule?.getAsJsonArray("ip")?.map { it.asString }.orEmpty()
        assertTrue(geoIps.containsAll(listOf("geoip:private", "geoip:hk", "geoip:jp", "geoip:tw")))
        assertTrue(splitJson.contains("domain:hk"))

        val globalJson = XrayConfigBuilder.buildXrayConfigJson(
            vlessUri = uri,
            routingMode = VpnRoutingMode.GLOBAL_NO_ROUTING,
            adBlockEnabled = false,
            hasGeoData = true,
            hasGeoIpData = true,
            bypassGeoIpCountries = listOf("HK", "JP")
        )
        val globalRoot = JsonParser.parseString(globalJson).asJsonObject
        assertEquals("AsIs", globalRoot.getAsJsonObject("routing").get("domainStrategy").asString)
        assertFalse(globalJson.contains("geoip:hk"))
        assertFalse(globalJson.contains("geoip:jp"))

        val noGeoIpJson = XrayConfigBuilder.buildXrayConfigJson(
            vlessUri = uri,
            routingMode = VpnRoutingMode.BYPASS_LAN_CN_HK,
            adBlockEnabled = false,
            hasGeoData = true,
            hasGeoIpData = false
        )
        assertFalse(noGeoIpJson.contains("geoip:hk"))
        assertTrue(noGeoIpJson.contains("domain:hk"))
    }
}
