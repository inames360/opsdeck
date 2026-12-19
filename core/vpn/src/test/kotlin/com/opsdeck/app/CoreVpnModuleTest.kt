package com.opsdeck.app

import com.google.gson.JsonParser
import com.opsdeck.app.model.CoreLog
import com.opsdeck.app.vpn.ProxyUriCodec
import com.opsdeck.app.vpn.VpnRoutingMode
import com.opsdeck.app.vpn.XrayAdBlockConfigSupport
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

    @Test
    fun `blackhole uses none response, Block Ad Only bypasses LAN before QUIC block, and allowlist overrides block and ControlD`() {
        val adOnlyJson = XrayConfigBuilder.buildAdBlockOnlyConfigJson(
            useAdBlockDns = true,
            customBlockedDomains = listOf("blocked.example.com", "appsflyer.com"),
            filterListDomains = listOf("sub.appsflyer.com", "tracker.example.net"),
            includeGeositeAds = true,
            includeDefaultDomains = true,
            customAllowedDomains = listOf("appsflyer.com"),
            sinkholeGeositeAds = false
        )
        val adOnlyRoot = JsonParser.parseString(adOnlyJson).asJsonObject
        val adOnlyBlackhole = adOnlyRoot.getAsJsonArray("outbounds")
            .map { it.asJsonObject }
            .first { it.get("tag")?.asString == "block" }
        assertEquals(
            "none",
            adOnlyBlackhole.getAsJsonObject("settings").getAsJsonObject("response").get("type").asString
        )

        val adOnlyHosts = adOnlyRoot.getAsJsonObject("dns").getAsJsonObject("hosts")
        assertFalse("geosite sinkhole omitted when sinkholeGeositeAds=false", adOnlyHosts.has("geosite:category-ads-all"))
        assertFalse("allowlisted domain excluded from dns.hosts", adOnlyHosts.has("domain:appsflyer.com"))
        assertFalse("allowlisted subdomain excluded from dns.hosts", adOnlyHosts.has("domain:sub.appsflyer.com"))
        assertTrue("non-allowlisted custom block stays in dns.hosts", adOnlyHosts.has("domain:blocked.example.com"))

        val adOnlyDnsServers = adOnlyRoot.getAsJsonObject("dns").getAsJsonArray("servers")
        val hasPlainAllowDns = adOnlyDnsServers.any { el ->
            el.isJsonObject &&
                el.asJsonObject.get("address")?.asString == "1.1.1.1" &&
                el.asJsonObject.getAsJsonArray("domains")?.any { it.asString == "domain:appsflyer.com" } == true
        }
        assertTrue("Allowlisted domain must bypass ControlD DNS via 1.1.1.1", hasPlainAllowDns)

        val adOnlyRules = adOnlyRoot.getAsJsonObject("routing").getAsJsonArray("rules").map { it.asJsonObject }
        val allowIdx = adOnlyRules.indexOfFirst { r ->
            r.get("outboundTag")?.asString == "direct" &&
                r.getAsJsonArray("domain")?.any { it.asString == "domain:appsflyer.com" } == true
        }
        val blockIdx = adOnlyRules.indexOfFirst { r ->
            r.get("outboundTag")?.asString == "block" && r.has("domain")
        }
        val lanDirectIdx = adOnlyRules.indexOfFirst { r ->
            r.get("outboundTag")?.asString == "direct" &&
                r.getAsJsonArray("ip")?.any { it.asString == "192.168.0.0/16" } == true
        }
        val quicBlockIdx = adOnlyRules.indexOfFirst { r ->
            r.get("outboundTag")?.asString == "block" &&
                r.get("port")?.asString == "443" &&
                r.get("network")?.asString == "udp"
        }
        assertTrue("Allow rule must precede block rule", allowIdx in 0 until blockIdx)
        assertTrue("LAN direct rule must precede UDP 443 QUIC block in Block Ad Only", lanDirectIdx in 0 until quicBlockIdx)
        val blockedDomains = adOnlyRules[blockIdx].getAsJsonArray("domain").map { it.asString }
        assertFalse(blockedDomains.contains("domain:appsflyer.com"))
        assertFalse(blockedDomains.contains("domain:sub.appsflyer.com"))
        assertTrue(blockedDomains.contains("domain:blocked.example.com"))
        assertTrue(blockedDomains.contains("geosite:category-ads-all"))

        val domainUri = "vless://11111111-2222-3333-4444-555555555555@node.example.net:443?security=tls&sni=node.example.net#Domain"
        val vpnJson = XrayConfigBuilder.buildXrayConfigJson(
            vlessUri = domainUri,
            routingMode = VpnRoutingMode.GLOBAL_NO_ROUTING,
            adBlockEnabled = true,
            useAdBlockDns = true,
            customAllowedDomains = listOf("branch.io"),
            includeGeositeAds = true
        )
        val vpnRoot = JsonParser.parseString(vpnJson).asJsonObject
        val vpnBlackhole = vpnRoot.getAsJsonArray("outbounds")
            .map { it.asJsonObject }
            .first { it.get("tag")?.asString == "block" }
        assertEquals(
            "none",
            vpnBlackhole.getAsJsonObject("settings").getAsJsonObject("response").get("type").asString
        )
        val vpnDnsServers = vpnRoot.getAsJsonObject("dns").getAsJsonArray("servers")
        val hasFallbackBootstrap = vpnDnsServers.any { el ->
            el.isJsonObject &&
                el.asJsonObject.get("address")?.asString == "1.0.0.1" &&
                el.asJsonObject.getAsJsonArray("domains")?.any { it.asString == "full:node.example.net" } == true
        }
        assertTrue("Non-CN domain bootstrap must include 1.0.0.1 fallback", hasFallbackBootstrap)
        val vpnRules = vpnRoot.getAsJsonObject("routing").getAsJsonArray("rules").map { it.asJsonObject }
        val vpnAllowIdx = vpnRules.indexOfFirst { r ->
            r.get("outboundTag")?.asString == "proxy" &&
                r.getAsJsonArray("domain")?.any { it.asString == "domain:branch.io" } == true
        }
        val vpnBlockIdx = vpnRules.indexOfFirst { r ->
            r.get("outboundTag")?.asString == "block" && r.has("domain")
        }
        assertTrue("VPN allow rule must precede block rule", vpnAllowIdx in 0 until vpnBlockIdx)
        val directBootstrapIps = vpnRules.first { r ->
            r.get("outboundTag")?.asString == "direct" &&
                r.getAsJsonArray("inboundTag")?.any { it.asString == "dns-internal" } == true &&
                r.has("ip")
        }.getAsJsonArray("ip").map { it.asString }
        assertTrue("1.0.0.1 fallback bootstrap must route direct", "1.0.0.1" in directBootstrapIps)
    }

    @Test
    fun `dns sinkhole budget is 2500, DoH canary is sinkholed, strict DNS guard is tun-in scoped, and geosite toggle works`() {
        assertEquals(2_500, XrayAdBlockConfigSupport.DNS_SINKHOLE_MAX_DOMAINS)
        val bulk1200 = (1..1200).map { "ad-$it.example.org" }
        val bulk3000 = (1..3000).map { "bulk-$it.example.org" }

        val adOnlyJson = XrayConfigBuilder.buildAdBlockOnlyConfigJson(
            useAdBlockDns = true,
            filterListDomains = bulk1200,
            includeGeositeAds = false,
            includeDefaultDomains = false,
            strictAdBlockDnsGuard = true
        )
        val adOnlyRoot = JsonParser.parseString(adOnlyJson).asJsonObject
        val adOnlyHosts = adOnlyRoot.getAsJsonObject("dns").getAsJsonObject("hosts")
        assertTrue("All 1200 bulk domains should fit under 2500 DNS sinkhole budget", adOnlyHosts.has("domain:ad-1200.example.org"))
        assertEquals("0.0.0.0", adOnlyHosts.get("full:use-application-dns.net")?.asString)
        assertFalse("geosite ads omitted when includeGeositeAds=false", adOnlyHosts.has("geosite:category-ads-all"))

        val adOnlyRules = adOnlyRoot.getAsJsonObject("routing").getAsJsonArray("rules").map { it.asJsonObject }
        val lanDirectIdx = adOnlyRules.indexOfFirst { r ->
            r.get("outboundTag")?.asString == "direct" &&
                r.getAsJsonArray("ip")?.any { it.asString == "192.168.0.0/16" } == true
        }
        val dotGuardIdx = adOnlyRules.indexOfFirst { r ->
            r.get("outboundTag")?.asString == "block" &&
                r.get("port")?.asString == "853" &&
                r.getAsJsonArray("inboundTag")?.any { it.asString == "tun-in" } == true
        }
        val dohGuardIdx = adOnlyRules.indexOfFirst { r ->
            r.get("outboundTag")?.asString == "block" &&
                r.get("port")?.asString == "443" &&
                r.getAsJsonArray("inboundTag")?.any { it.asString == "tun-in" } == true &&
                r.getAsJsonArray("domain")?.any { it.asString == "domain:dns.google" } == true
        }
        assertTrue("Strict DoT guard must follow LAN direct bypass", lanDirectIdx in 0 until dotGuardIdx)
        assertTrue("Strict DoH guard must follow LAN direct bypass", lanDirectIdx in 0 until dohGuardIdx)
        assertFalse("geosite routing rule omitted when includeGeositeAds=false", adOnlyJson.contains("geosite:category-ads-all"))

        val vpnJson = XrayConfigBuilder.buildXrayConfigJson(
            vlessUri = uri,
            routingMode = VpnRoutingMode.BYPASS_LAN_AND_PRIVATE,
            adBlockEnabled = true,
            useAdBlockDns = true,
            filterListDomains = bulk3000,
            includeDefaultDomains = false,
            includeGeositeAds = false,
            customAllowedDomains = listOf("use-application-dns.net"),
            strictAdBlockDnsGuard = true
        )
        val vpnRoot = JsonParser.parseString(vpnJson).asJsonObject
        val vpnHosts = vpnRoot.getAsJsonObject("dns").getAsJsonObject("hosts")
        assertFalse("Explicitly allowlisted DoH canary must not be sinkholed", vpnHosts.has("full:use-application-dns.net"))
        val domainHostCount = vpnHosts.keySet().count { it.startsWith("domain:") }
        assertEquals("DNS sinkhole must cap at 2500 domains", 2_500, domainHostCount)

        val vpnRules = vpnRoot.getAsJsonObject("routing").getAsJsonArray("rules").map { it.asJsonObject }
        val vpnLanIdx = vpnRules.indexOfFirst { r ->
            r.get("outboundTag")?.asString == "direct" &&
                r.getAsJsonArray("ip")?.any { it.asString == "192.168.0.0/16" } == true
        }
        val vpnDotGuardIdx = vpnRules.indexOfFirst { r ->
            r.get("outboundTag")?.asString == "block" &&
                r.get("port")?.asString == "853" &&
                r.getAsJsonArray("inboundTag")?.any { it.asString == "tun-in" } == true
        }
        val vpnDohGuard = vpnRules.firstOrNull { r ->
            r.get("outboundTag")?.asString == "block" &&
                r.get("port")?.asString == "443" &&
                r.getAsJsonArray("inboundTag")?.any { it.asString == "tun-in" } == true &&
                r.getAsJsonArray("domain")?.any { it.asString == "domain:cloudflare-dns.com" } == true
        }
        assertTrue("VPN strict DoT guard must follow LAN direct bypass", vpnLanIdx in 0 until vpnDotGuardIdx)
        assertNotNull("VPN strict DoH guard must be scoped to tun-in", vpnDohGuard)
        assertFalse("VPN strict DoH guard must never match dns-internal", vpnDohGuard!!.getAsJsonArray("inboundTag").any { it.asString == "dns-internal" })
    }
}
