package com.opsdeck.app

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.opsdeck.app.model.CoreLog
import com.opsdeck.app.vpn.ProxyUriCodec
import com.opsdeck.app.vpn.VpnRoutingMode
import com.opsdeck.app.vpn.XrayAdBlockConfigSupport
import com.opsdeck.app.vpn.XrayConfigBuilder
import com.opsdeck.app.vpn.buildAdBlockOnlyConfigJson
import com.opsdeck.app.vpn.buildXrayConfigJson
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
    fun `server names with an underscore or other letters are accepted`() {
        val id = "11111111-2222-3333-4444-555555555555"
        listOf("vless" to id, "trojan" to "p%40ss").forEach { (scheme, user) ->
            val named = checkNotNull(ProxyUriCodec.parseProxyUri("$scheme://$user@my_node.example.net:8443?security=tls&type=ws#A"))
            assertEquals(listOf("my_node.example.net", 8443, if (scheme == "vless") id else "p@ss"), listOf(named.address, named.port, named.uuid))
            assertEquals(443, ProxyUriCodec.parseProxyUri("$scheme://$user@my_node.example.net?type=ws")?.port)
            val chinese = checkNotNull(ProxyUriCodec.parseProxyUri("$scheme://$user@节点.example.net:443?security=tls&sni=节点.example.net"))
            assertEquals("xn--3hsw69n.example.net".length, chinese.address.length)
            assertTrue(chinese.address.startsWith("xn--") && chinese.sni == chinese.address)
            assertEquals("survives saving", chinese.address, ProxyUriCodec.parseProxyUri(ProxyUriCodec.buildProxyUri(chinese))?.address)
            listOf("my_node.example.net:0", "my_node.example.net:99999", "my_node.example.net:x", "_", "my node").forEach { bad ->
                assertNull(bad, ProxyUriCodec.parseProxyUri("$scheme://$user@$bad?type=ws"))
            }
        }
        assertNull("no user", ProxyUriCodec.parseProxyUri("vless://my_node.example.net:443?type=ws"))
        assertEquals("2001:db8::1", ProxyUriCodec.parseProxyUri("vless://$id@[2001:db8::1]:443")?.address)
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

    /** One rule without network, port or IP matches everything; without delay 0 Xray holds connections for 30-90 s. */
    private fun assertBlocksEverythingAtOnce(outbound: JsonObject) {
        assertEquals("freedom", outbound.get("protocol").asString)
        val rule = outbound.getAsJsonObject("settings").getAsJsonArray("firewall").single().asJsonObject
        assertEquals(setOf("action", "delay", "logLevel"), rule.keySet())
        assertEquals("block", rule.get("action").asString)
        assertEquals(0, rule.get("delay").asInt)
    }

    @Test
    fun `block outbound closes at once, Block Ad Only bypasses LAN before QUIC block, and allowlist overrides block and ControlD`() {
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
        val adOnlyBlock = adOnlyRoot.getAsJsonArray("outbounds")
            .map { it.asJsonObject }
            .first { it.get("tag")?.asString == "block" }
        assertBlocksEverythingAtOnce(adOnlyBlock)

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
        val vpnBlock = vpnRoot.getAsJsonArray("outbounds")
            .map { it.asJsonObject }
            .first { it.get("tag")?.asString == "block" }
        assertBlocksEverythingAtOnce(vpnBlock)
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
    fun `dns sinkhole budget is 20000, DoH canary is sinkholed, strict DNS guard is tun-in scoped, and geosite toggle works`() {
        assertEquals(20_000, XrayAdBlockConfigSupport.DNS_SINKHOLE_MAX_DOMAINS)
        val bulk1200 = (1..1200).map { "ad-$it.example.org" }
        val bulk21000 = (1..21_000).map { "bulk-$it.example.org" }

        val adOnlyJson = XrayConfigBuilder.buildAdBlockOnlyConfigJson(
            useAdBlockDns = true,
            filterListDomains = bulk1200,
            includeGeositeAds = false,
            includeDefaultDomains = false,
            strictAdBlockDnsGuard = true
        )
        val adOnlyRoot = JsonParser.parseString(adOnlyJson).asJsonObject
        val adOnlyHosts = adOnlyRoot.getAsJsonObject("dns").getAsJsonObject("hosts")
        assertTrue("All 1200 bulk domains should fit under the DNS sinkhole budget", adOnlyHosts.has("domain:ad-1200.example.org"))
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
            filterListDomains = bulk21000,
            includeDefaultDomains = false,
            includeGeositeAds = false,
            customAllowedDomains = listOf("use-application-dns.net"),
            strictAdBlockDnsGuard = true
        )
        val vpnRoot = JsonParser.parseString(vpnJson).asJsonObject
        val vpnHosts = vpnRoot.getAsJsonObject("dns").getAsJsonObject("hosts")
        assertFalse("Explicitly allowlisted DoH canary must not be sinkholed", vpnHosts.has("full:use-application-dns.net"))
        val domainHostCount = vpnHosts.keySet().count { it.startsWith("domain:") }
        assertEquals("DNS sinkhole must cap at 20000 domains", 20_000, domainHostCount)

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

    @Test
    fun `allowing a subdomain moves its blocked parent from the DNS sinkhole to the routing block`() {
        val configs = listOf(
            XrayConfigBuilder.buildAdBlockOnlyConfigJson(
                customBlockedDomains = listOf("blocked.example.com"),
                customAllowedDomains = listOf("app.adjust.com")
            ),
            XrayConfigBuilder.buildXrayConfigJson(
                vlessUri = uri,
                customBlockedDomains = listOf("blocked.example.com"),
                customAllowedDomains = listOf("app.adjust.com")
            )
        )
        configs.forEach { json ->
            val root = JsonParser.parseString(json).asJsonObject
            val hosts = root.getAsJsonObject("dns").getAsJsonObject("hosts")
            assertFalse("domain:adjust.com would also answer 0.0.0.0 for app.adjust.com", hosts.has("domain:adjust.com"))
            assertTrue(hosts.has("domain:blocked.example.com"))
            assertTrue(hosts.has("domain:appsflyer.com"))
            val rules = root.getAsJsonObject("routing").getAsJsonArray("rules").map { it.asJsonObject }
            fun domainsOf(i: Int) = rules[i].getAsJsonArray("domain").map { it.asString }
            val allowIdx = rules.indices.first { rules[it].has("domain") && "domain:app.adjust.com" in domainsOf(it) }
            val blockIdx = rules.indices.first { rules[it].has("domain") && "domain:adjust.com" in domainsOf(it) }
            assertEquals("block", rules[blockIdx].get("outboundTag").asString)
            assertTrue(allowIdx < blockIdx)
        }
    }

    @Test
    fun `allowed China and HK domains stay direct in bypass mode and use the proxy in global mode`() {
        fun build(mode: VpnRoutingMode) = JsonParser.parseString(
            XrayConfigBuilder.buildXrayConfigJson(
                vlessUri = uri,
                routingMode = mode,
                hasGeoData = true,
                customAllowedDomains = listOf("log.example.cn", "shop.example.hk", "branch.io"),
                cnAllowedDomains = setOf("log.example.cn")
            )
        ).asJsonObject
        fun outboundOf(root: com.google.gson.JsonObject, domain: String) = root.getAsJsonObject("routing").getAsJsonArray("rules")
            .map { it.asJsonObject }
            .first { r -> r.getAsJsonArray("domain")?.any { it.asString == "domain:$domain" } == true }
            .get("outboundTag").asString
        fun allowDns(root: com.google.gson.JsonObject) = root.getAsJsonObject("dns").getAsJsonArray("servers")
            .filter { it.isJsonObject && it.asJsonObject.get("address").asString == "1.1.1.1" }
            .flatMap { s -> s.asJsonObject.getAsJsonArray("domains").map { it.asString } }

        val bypass = build(VpnRoutingMode.BYPASS_LAN_CN_HK)
        assertEquals("direct", outboundOf(bypass, "log.example.cn"))
        assertEquals("direct", outboundOf(bypass, "shop.example.hk"))
        assertEquals("its address decides", "allowed-again", outboundOf(bypass, "branch.io"))
        assertEquals(setOf("domain:shop.example.hk", "domain:branch.io"), allowDns(bypass).toSet())

        val global = build(VpnRoutingMode.GLOBAL_NO_ROUTING)
        listOf("log.example.cn", "shop.example.hk", "branch.io").forEach { assertEquals("proxy", outboundOf(global, it)) }
        assertEquals(3, allowDns(global).size)
    }

    @Test
    fun `blockedRegexPatterns emit dns hosts and routing block rules with allowlist safety`() {
        val patterns = listOf(
            """^p[0-9]+-ad-sign\.(?:byteimg\.com|douyinpic\.com)$""",
            """^ads[0-9]+-normal(?:-[a-z0-9-]+)?\.zijieapi\.com$"""
        )

        val adOnlyJson = XrayConfigBuilder.buildAdBlockOnlyConfigJson(
            useAdBlockDns = true,
            includeDefaultDomains = false,
            includeGeositeAds = false,
            blockedRegexPatterns = patterns
        )
        val adOnlyRoot = JsonParser.parseString(adOnlyJson).asJsonObject
        val adOnlyHosts = adOnlyRoot.getAsJsonObject("dns").getAsJsonObject("hosts")
        assertEquals("0.0.0.0", adOnlyHosts.get("regexp:${patterns[0]}")?.asString)
        assertEquals("0.0.0.0", adOnlyHosts.get("regexp:${patterns[1]}")?.asString)
        val adOnlyBlockDomains = adOnlyRoot.getAsJsonObject("routing").getAsJsonArray("rules")
            .map { it.asJsonObject }
            .first { it.get("outboundTag")?.asString == "block" && it.has("domain") }
            .getAsJsonArray("domain").map { it.asString }
        assertTrue(adOnlyBlockDomains.contains("regexp:${patterns[0]}"))
        assertTrue(adOnlyBlockDomains.contains("regexp:${patterns[1]}"))

        // Exact subdomain allowlist omits overlapping regex from dns.hosts
        val exactAllowJson = XrayConfigBuilder.buildXrayConfigJson(
            vlessUri = uri,
            adBlockEnabled = true,
            includeDefaultDomains = false,
            includeGeositeAds = false,
            customAllowedDomains = listOf("p3-ad-sign.byteimg.com"),
            blockedRegexPatterns = patterns
        )
        val exactAllowRoot = JsonParser.parseString(exactAllowJson).asJsonObject
        val exactAllowHosts = exactAllowRoot.getAsJsonObject("dns").getAsJsonObject("hosts")
        assertFalse("Exact subdomain allowlist must suppress overlapping regex from dns.hosts", exactAllowHosts.has("regexp:${patterns[0]}"))
        assertEquals("0.0.0.0", exactAllowHosts.get("regexp:${patterns[1]}")?.asString)
        val exactAllowRules = exactAllowRoot.getAsJsonObject("routing").getAsJsonArray("rules").map { it.asJsonObject }
        val allowIdx = exactAllowRules.indexOfFirst { r ->
            r.get("outboundTag")?.asString == "proxy" &&
                r.getAsJsonArray("domain")?.any { it.asString == "domain:p3-ad-sign.byteimg.com" } == true
        }
        val blockIdx = exactAllowRules.indexOfFirst { r ->
            r.get("outboundTag")?.asString == "block" && r.has("domain")
        }
        assertTrue("Allow rule must precede regex block rule", allowIdx in 0 until blockIdx)

        // Parent domain allowlist also omits overlapping regex from dns.hosts
        val parentAllowJson = XrayConfigBuilder.buildAdBlockOnlyConfigJson(
            includeDefaultDomains = false,
            includeGeositeAds = false,
            customAllowedDomains = listOf("byteimg.com"),
            blockedRegexPatterns = patterns
        )
        val parentAllowHosts = JsonParser.parseString(parentAllowJson).asJsonObject
            .getAsJsonObject("dns").getAsJsonObject("hosts")
        assertFalse("Parent domain allowlist must suppress overlapping regex from dns.hosts", parentAllowHosts.has("regexp:${patterns[0]}"))
        assertEquals("0.0.0.0", parentAllowHosts.get("regexp:${patterns[1]}")?.asString)
    }

    @Test
    fun `strict DNS guard blocks direct-IP DoH and safe CN HTTPDNS without blocking WeChat or Alibaba core`() {
        val guardRules = XrayAdBlockConfigSupport.buildStrictDnsGuardRules()
        assertEquals(4, guardRules.size)
        assertTrue(guardRules.all { rule ->
            rule.get("outboundTag")?.asString == "block" &&
                rule.getAsJsonArray("inboundTag")?.map { it.asString } == listOf("tun-in")
        })

        val ipDohRule = guardRules.firstOrNull { r -> r.get("port")?.asString == "443" && r.has("ip") }
        assertNotNull("Expected direct-IP DoH guard rule", ipDohRule)
        val blockedIps = ipDohRule!!.getAsJsonArray("ip").map { it.asString }
        assertTrue(blockedIps.containsAll(listOf("8.8.8.8", "1.1.1.1", "223.5.5.5", "119.29.29.29")))

        val httpDnsRule = guardRules.firstOrNull { r -> r.get("port")?.asString == "80,443" && r.has("domain") }
        assertNotNull("Expected CN HTTPDNS guard rule", httpDnsRule)
        val blockedHttpDns = httpDnsRule!!.getAsJsonArray("domain").map { it.asString }
        assertTrue(blockedHttpDns.contains("domain:httpdns.volcengineapi.com"))
        assertTrue(blockedHttpDns.contains("domain:httpdns.bilivideo.com"))
        assertFalse("WeChat HTTPDNS must remain unblocked", blockedHttpDns.any { it.contains("weixin.qq.com") })
        assertFalse("Alibaba core HTTPDNS must remain unblocked", blockedHttpDns.any { it.contains("httpdns.alicdn.com") || it.contains("aliyuncs.com") })
    }

    @Test
    fun `CN bypass domain-backed proxy includes 1_0_0_1 DNS bootstrap fallback and http-in enables sniffing`() {
        val domainUri = "vless://11111111-2222-3333-4444-555555555555@node.example.net:443?security=tls&sni=node.example.net&type=xhttp&path=/xhttp#EdgeXhttp"
        val json = XrayConfigBuilder.buildXrayConfigJson(
            vlessUri = domainUri,
            routingMode = VpnRoutingMode.BYPASS_LAN_AND_CN,
            adBlockEnabled = false,
            hasGeoData = true,
            hasGeoIpData = true
        )
        val root = JsonParser.parseString(json).asJsonObject
        val dnsServers = root.getAsJsonObject("dns").getAsJsonArray("servers")
        val primaryBootstrap = dnsServers.firstOrNull { el ->
            el.isJsonObject &&
                el.asJsonObject.get("address")?.asString == "223.5.5.5" &&
                el.asJsonObject.getAsJsonArray("domains")?.any { it.asString == "full:node.example.net" } == true
        }?.asJsonObject
        assertNotNull("Expected 223.5.5.5 primary bootstrap in CN bypass", primaryBootstrap)
        assertEquals(true, primaryBootstrap?.get("skipFallback")?.asBoolean)

        val fallbackBootstrap = dnsServers.firstOrNull { el ->
            el.isJsonObject &&
                el.asJsonObject.get("address")?.asString == "1.0.0.1" &&
                el.asJsonObject.getAsJsonArray("domains")?.any { it.asString == "full:node.example.net" } == true
        }?.asJsonObject
        assertNotNull("Expected 1.0.0.1 fallback bootstrap in CN bypass", fallbackBootstrap)
        assertEquals(true, fallbackBootstrap?.get("skipFallback")?.asBoolean)

        val rules = root.getAsJsonObject("routing").getAsJsonArray("rules").map { it.asJsonObject }
        val directBootstrapIps = rules.first { r ->
            r.get("outboundTag")?.asString == "direct" &&
                r.getAsJsonArray("inboundTag")?.any { it.asString == "dns-internal" } == true &&
                r.has("ip")
        }.getAsJsonArray("ip").map { it.asString }
        assertTrue("1.0.0.1 fallback bootstrap must route direct in CN bypass", "1.0.0.1" in directBootstrapIps)

        val httpIn = root.getAsJsonArray("inbounds").map { it.asJsonObject }.first { it.get("tag")?.asString == "http-in" }
        val httpSniff = httpIn.getAsJsonObject("sniffing")
        assertNotNull("http-in must enable domain sniffing", httpSniff)
        assertEquals(true, httpSniff?.get("enabled")?.asBoolean)
        assertEquals(listOf("http", "tls", "quic"), httpSniff?.getAsJsonArray("destOverride")?.map { it.asString })
    }

    @Test
    fun `resolvers reached outside the tunnel are never asked about other sites`() {
        val uri = "trojan://pw@node.example.net:443?security=tls&sni=node.example.net&type=tcp#ByName"
        VpnRoutingMode.entries.forEach { mode ->
            listOf(true, false).forEach { adBlock ->
                val root = JsonParser.parseString(
                    XrayConfigBuilder.buildXrayConfigJson(
                        vlessUri = uri, routingMode = mode, adBlockEnabled = adBlock, hasGeoData = true, hasGeoIpData = true
                    )
                ).asJsonObject
                val directIps = root.getAsJsonObject("routing").getAsJsonArray("rules").map { it.asJsonObject }
                    .filter { it.get("outboundTag")?.asString == "direct" && it.has("ip") && it.has("inboundTag") }
                    .flatMap { rule -> rule.getAsJsonArray("ip").map { it.asString } }.toSet()
                assertTrue("$mode: server name must have a direct resolver", "223.5.5.5" in directIps)
                root.getAsJsonObject("dns").getAsJsonArray("servers").forEach { server ->
                    val address = if (server.isJsonObject) server.asJsonObject.get("address").asString else server.asString
                    if (address in directIps || address.contains("alidns")) {
                        assertTrue("$mode adBlock=$adBlock: $address must be limited to its own domains", server.isJsonObject)
                        assertTrue("$mode adBlock=$adBlock: $address must not be a fallback", server.asJsonObject.get("skipFallback").asBoolean)
                        assertTrue(server.asJsonObject.getAsJsonArray("domains").size() > 0)
                    }
                }
            }
        }
    }

    @Test
    fun `a connection that died while the phone slept is given up soon`() {
        fun sockopt(type: String) = JsonParser.parseString(
            XrayConfigBuilder.buildXrayConfigJson(
                vlessUri = "vless://11111111-2222-3333-4444-555555555555@node.example.net:443?security=tls&sni=node.example.net&type=$type&serviceName=g&path=%2Fp#T",
                adBlockEnabled = false
            )
        ).asJsonObject.getAsJsonArray("outbounds").map { it.asJsonObject }.first { it.get("tag").asString == "proxy" }
            .getAsJsonObject("streamSettings").getAsJsonObject("sockopt")
        assertEquals(10_000, sockopt("grpc")?.get("tcpUserTimeout")?.asInt)
        assertEquals(30_000, sockopt("xhttp")?.get("tcpUserTimeout")?.asInt)
        listOf("tcp", "ws", "httpupgrade").forEach { assertEquals(20_000, sockopt(it)?.get("tcpUserTimeout")?.asInt) }
    }

    @Test
    fun `sites still open when the ad blocking resolvers cannot be reached`() {
        val uri = "vless://11111111-2222-3333-4444-555555555555@192.0.2.10:443?security=tls&sni=node.example.net&type=tcp#T"
        val configs = listOf(VpnRoutingMode.GLOBAL_NO_ROUTING, VpnRoutingMode.BYPASS_LAN_AND_CN).map {
            XrayConfigBuilder.buildXrayConfigJson(vlessUri = uri, routingMode = it, adBlockEnabled = true, hasGeoData = true)
        } + XrayConfigBuilder.buildAdBlockOnlyConfigJson()
        configs.forEach { json ->
            val servers = JsonParser.parseString(json).asJsonObject.getAsJsonObject("dns").getAsJsonArray("servers").toList()
            assertEquals("another provider comes last", "tcp://1.1.1.1", servers.last().asString)
            val adResolvers = servers.dropLast(1).map { it.asJsonObject }.filter { it.get("address").asString in XrayConfigBuilder.ADBLOCK_DNS_SERVERS }
            assertEquals(XrayConfigBuilder.ADBLOCK_DNS_SERVERS, adResolvers.takeLast(2).map { it.get("address").asString })
            assertTrue("Android waits 5 seconds", adResolvers.sumOf { it.get("timeoutMs").asInt } < 5_000)
        }
    }

    @Test
    fun `idle connections are checked every 4 minutes on every transport, but direct ones cost no packet`() {
        fun outbounds(json: String) = JsonParser.parseString(json).asJsonObject.getAsJsonArray("outbounds")
            .map { it.asJsonObject }.associateBy { it.get("tag").asString }
        fun idleSeconds(outbound: com.google.gson.JsonObject?) = outbound?.getAsJsonObject("streamSettings")
            ?.getAsJsonObject("sockopt")?.get("tcpKeepAliveIdle")?.asInt
        fun vless(query: String) = "vless://11111111-2222-3333-4444-555555555555@node.example.net:443?security=tls&sni=node.example.net&path=%2Fp&$query#T"
        val links = listOf("tcp", "ws", "xhttp", "httpupgrade", "grpc&serviceName=g").map { vless("type=$it") } +
            "ss://YWVzLTI1Ni1nY206cGFzcw@node.example.net:8388#S"
        links.forEach { link ->
            val out = outbounds(XrayConfigBuilder.buildXrayConfigJson(vlessUri = link, adBlockEnabled = false))
            assertEquals(link, 240, idleSeconds(out["proxy"]))
            assertEquals(link, -1, idleSeconds(out["direct"]))
        }
        assertEquals(-1, idleSeconds(outbounds(XrayConfigBuilder.buildAdBlockOnlyConfigJson())["direct"]))

        fun reuse(query: String) = outbounds(XrayConfigBuilder.buildXrayConfigJson(vlessUri = vless(query), adBlockEnabled = false))["proxy"]
            ?.getAsJsonObject("streamSettings")?.getAsJsonObject("xhttpSettings")?.getAsJsonObject("xmux")
        // HTTP/2 keeps Xray's own 45 second ping, which finds shared connections that died while idle
        assertEquals(null, reuse("type=xhttp"))
        assertEquals(25, reuse("type=xhttp&alpn=h3")?.get("hKeepAlivePeriod")?.asInt)
        // Xray drops its own defaults when one value is set, so they must all be there
        assertEquals(3, reuse("type=xhttp&alpn=h3")?.get("maxConnections")?.asInt)
        assertEquals("600-900", reuse("type=xhttp&alpn=h3")?.get("hMaxRequestTimes")?.asString)
        assertEquals("1800-3000", reuse("type=xhttp&alpn=h3")?.get("hMaxReusableSecs")?.asString)
    }

    @Test
    fun `allowLanProxy exposes 0_0_0_0 listeners with loopback SSRF guard and defaults to loopback-only`() {
        val uri = "vless://11111111-2222-3333-4444-555555555555@node.example.net:443?security=tls&sni=node.example.net#LanTest"

        // Default allowLanProxy = false keeps every mode loopback-only with no LAN guard rule
        val defaultConfigs = listOf(
            XrayConfigBuilder.buildXrayConfigJson(vlessUri = uri, adBlockEnabled = false, enableTunInbound = true),
            XrayConfigBuilder.buildXrayConfigJson(vlessUri = uri, adBlockEnabled = false, enableTunInbound = false),
            XrayConfigBuilder.buildAdBlockOnlyConfigJson(includeDefaultDomains = false, includeGeositeAds = false)
        )
        defaultConfigs.forEach { cfg ->
            val root = JsonParser.parseString(cfg).asJsonObject
            val inbounds = root.getAsJsonArray("inbounds").map { it.asJsonObject }
            assertFalse("Default config must not bind 0.0.0.0", inbounds.any { it.get("listen")?.asString == "0.0.0.0" })
            assertFalse("Default config must not add lan-* inbounds", inbounds.any { it.get("tag")?.asString?.startsWith("lan-") == true })
        }

        // TUN_VPN with allowLanProxy = true isolates authenticated internal http-in on 127.0.0.1
        val tunLan = JsonParser.parseString(
            XrayConfigBuilder.buildXrayConfigJson(
                vlessUri = uri,
                adBlockEnabled = false,
                enableTunInbound = true,
                localHttpProxyPort = 43210,
                localHttpProxyUser = "sbx",
                localHttpProxyPassword = "test-password",
                allowLanProxy = true,
                lanSocksPort = 10808,
                lanHttpPort = 10809
            )
        ).asJsonObject
        val tunInbounds = tunLan.getAsJsonArray("inbounds").map { it.asJsonObject }
        val internalHttp = tunInbounds.first { it.get("tag")?.asString == "http-in" }
        assertEquals("127.0.0.1", internalHttp.get("listen")?.asString)
        assertEquals(43210, internalHttp.get("port")?.asInt)
        assertTrue(internalHttp.getAsJsonObject("settings").has("accounts"))
        val lanSocks = tunInbounds.first { it.get("tag")?.asString == "lan-socks-in" }
        assertEquals("0.0.0.0", lanSocks.get("listen")?.asString)
        assertEquals(10808, lanSocks.get("port")?.asInt)
        assertEquals("noauth", lanSocks.getAsJsonObject("settings").get("auth")?.asString)
        assertEquals(true, lanSocks.getAsJsonObject("settings").get("udp")?.asBoolean)
        val lanHttp = tunInbounds.first { it.get("tag")?.asString == "lan-http-in" }
        assertEquals("0.0.0.0", lanHttp.get("listen")?.asString)
        assertEquals(10809, lanHttp.get("port")?.asInt)
        assertFalse(lanHttp.has("settings"))
        val tunRules = tunLan.getAsJsonObject("routing").getAsJsonArray("rules").map { it.asJsonObject }
        val guardDomains = listOf("localhost", "domain:localhost", "full:ip6-localhost", "full:ip6-loopback", "regexp:(^|\\.)([0-9]+|0[xX][0-9a-fA-F]*)\\.?$")
        val guardIps = listOf(
            "127.0.0.0/8", "0.0.0.0/8", "::1/128", "::/128",
            "10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16", "100.64.0.0/10", "169.254.0.0/16", "fc00::/7", "fe80::/10"
        )
        val tunDomainGuard = tunRules.firstOrNull { r ->
            r.get("outboundTag")?.asString == "block" &&
                r.has("domain") &&
                r.getAsJsonArray("inboundTag")?.map { it.asString } == listOf("lan-socks-in", "lan-http-in")
        }
        val tunIpGuard = tunRules.firstOrNull { r ->
            r.get("outboundTag")?.asString == "block" &&
                r.has("ip") &&
                r.getAsJsonArray("inboundTag")?.map { it.asString } == listOf("lan-socks-in", "lan-http-in")
        }
        assertNotNull("Expected domain loopback SSRF guard for LAN inbounds in TUN mode", tunDomainGuard)
        assertNotNull("Expected IP loopback SSRF guard for LAN inbounds in TUN mode", tunIpGuard)
        assertEquals(guardDomains, tunDomainGuard!!.getAsJsonArray("domain").map { it.asString })
        assertEquals(guardIps, tunIpGuard!!.getAsJsonArray("ip").map { it.asString })
        // A public name can lead to 127.0.0.1, which the guard only sees once the name is resolved
        assertEquals("IPIfNonMatch", tunLan.getAsJsonObject("routing").get("domainStrategy")?.asString)

        val tunBypassLan = JsonParser.parseString(
            XrayConfigBuilder.buildXrayConfigJson(
                vlessUri = uri,
                routingMode = VpnRoutingMode.BYPASS_LAN_AND_PRIVATE,
                adBlockEnabled = false,
                enableTunInbound = true,
                allowLanProxy = true
            )
        ).asJsonObject
        assertEquals("IPIfNonMatch", tunBypassLan.getAsJsonObject("routing").get("domainStrategy")?.asString)

        // PROXY_ONLY with allowLanProxy = true exposes socks-in and http-in on 0.0.0.0 with SSRF guard
        val proxyLan = JsonParser.parseString(
            XrayConfigBuilder.buildXrayConfigJson(
                vlessUri = uri,
                adBlockEnabled = false,
                enableTunInbound = false,
                allowLanProxy = true
            )
        ).asJsonObject
        val proxyInbounds = proxyLan.getAsJsonArray("inbounds").map { it.asJsonObject }
        assertEquals("0.0.0.0", proxyInbounds.first { it.get("tag")?.asString == "socks-in" }.get("listen")?.asString)
        assertEquals("0.0.0.0", proxyInbounds.first { it.get("tag")?.asString == "http-in" }.get("listen")?.asString)
        assertFalse(proxyInbounds.any { it.get("tag")?.asString?.startsWith("lan-") == true })
        val proxyRules = proxyLan.getAsJsonObject("routing").getAsJsonArray("rules").map { it.asJsonObject }
        assertEquals(listOf("socks-in", "http-in"), proxyRules[0].getAsJsonArray("inboundTag").map { it.asString })
        assertEquals("block", proxyRules[0].get("outboundTag")?.asString)
        assertEquals(guardDomains, proxyRules[0].getAsJsonArray("domain").map { it.asString })
        assertEquals(listOf("socks-in", "http-in"), proxyRules[1].getAsJsonArray("inboundTag").map { it.asString })
        assertEquals("block", proxyRules[1].get("outboundTag")?.asString)
        assertEquals(guardIps, proxyRules[1].getAsJsonArray("ip").map { it.asString })
        assertEquals("IPIfNonMatch", proxyLan.getAsJsonObject("routing").get("domainStrategy")?.asString)

        // Block Ad Only with allowLanProxy = true appends LAN inbounds and places SSRF guard before private direct rule
        val adOnlyLan = JsonParser.parseString(
            XrayConfigBuilder.buildAdBlockOnlyConfigJson(
                includeDefaultDomains = false,
                includeGeositeAds = false,
                allowLanProxy = true,
                lanSocksPort = 10808,
                lanHttpPort = 10809
            )
        ).asJsonObject
        val adOnlyInbounds = adOnlyLan.getAsJsonArray("inbounds").map { it.asJsonObject }
        assertTrue(adOnlyInbounds.any { it.get("tag")?.asString == "lan-socks-in" && it.get("listen")?.asString == "0.0.0.0" })
        assertTrue(adOnlyInbounds.any { it.get("tag")?.asString == "lan-http-in" && it.get("listen")?.asString == "0.0.0.0" })
        val adOnlyRules = adOnlyLan.getAsJsonObject("routing").getAsJsonArray("rules").map { it.asJsonObject }
        val adOnlyGuardIdx = adOnlyRules.indexOfFirst { r ->
            r.get("outboundTag")?.asString == "block" &&
                r.has("ip") &&
                r.getAsJsonArray("inboundTag")?.map { it.asString } == listOf("lan-socks-in", "lan-http-in")
        }
        val adOnlyPrivateDirectIdx = adOnlyRules.indexOfFirst { r ->
            r.get("outboundTag")?.asString == "direct" &&
                r.getAsJsonArray("ip")?.any { it.asString == "127.0.0.0/8" } == true
        }
        assertTrue("SSRF guard must precede private direct rule", adOnlyGuardIdx in 0 until adOnlyPrivateDirectIdx)
        assertEquals("IPIfNonMatch", adOnlyLan.getAsJsonObject("routing").get("domainStrategy")?.asString)
    }

    @Test
    fun `shadowsocks uses URL-safe unpadded Base64, vmess preserves extended fields, and probe URL validator rejects local hosts`() {
        listOf("ab?c>", "abc?d>").forEach { pw ->
            val ssCfg = com.opsdeck.app.vpn.ParsedVlessConfig(
                uuid = pw, address = "198.51.100.10", port = 8388, network = "raw", security = "none",
                sni = "", fingerprint = "", publicKey = "", shortId = "", flow = "", path = "",
                hostHeader = "", serviceName = "", remark = "SS", protocol = "shadowsocks", method = "aes-256-gcm"
            )
            val ssUri = XrayConfigBuilder.buildProxyUri(ssCfg)
            val userInfo = ssUri.removePrefix("ss://").substringBefore("@")
            assertFalse("SIP002 userinfo must not contain '/': $ssUri", '/' in userInfo)
            assertFalse("SIP002 userinfo must not contain '+': $ssUri", '+' in userInfo)
            assertFalse("SIP002 userinfo must not contain '=': $ssUri", '=' in userInfo)
            val parsedSs = XrayConfigBuilder.parseProxyUri(ssUri)
            assertNotNull(parsedSs)
            assertEquals(pw, parsedSs?.uuid)
        }

        val vmessCfg = com.opsdeck.app.vpn.ParsedVlessConfig(
            uuid = "11111111-2222-3333-4444-555555555555", address = "198.51.100.10", port = 443,
            network = "grpc", security = "tls", sni = "vmess.example.net", fingerprint = "chrome",
            publicKey = "", shortId = "", flow = "", path = "", hostHeader = "", serviceName = "grpc-svc",
            remark = "VMess", protocol = "vmess", method = "auto", grpcMode = "multi",
            authority = "auth.example.net", allowInsecure = true, finalMaskJson = """{"udp":[]}"""
        )
        val parsedVmess = XrayConfigBuilder.parseProxyUri(XrayConfigBuilder.buildProxyUri(vmessCfg))
        assertNotNull(parsedVmess)
        assertEquals("grpc-svc", parsedVmess?.serviceName)
        assertEquals("", parsedVmess?.path)
        assertEquals("multi", parsedVmess?.grpcMode)
        assertEquals("auth.example.net", parsedVmess?.authority)
        assertEquals(true, parsedVmess?.allowInsecure)
        assertEquals("""{"udp":[]}""", parsedVmess?.finalMaskJson)

        val vmessXhttp = vmessCfg.copy(network = "xhttp", serviceName = "", path = "/xh", xhttpMode = "stream-up", grpcMode = "gun", authority = "")
        val parsedVmessXhttp = XrayConfigBuilder.parseProxyUri(XrayConfigBuilder.buildProxyUri(vmessXhttp))
        assertEquals("/xh", parsedVmessXhttp?.path)
        assertEquals("stream-up", parsedVmessXhttp?.xhttpMode)

        assertTrue(XrayConfigBuilder.isValidProbeTestUrl("https://cp.cloudflare.com/generate_204"))
        assertTrue(XrayConfigBuilder.isValidProbeTestUrl("http://198.51.100.10/generate_204"))
        listOf(
            "http://localhost/generate_204",
            "https://sub.localhost/generate_204",
            "http://nas.local/204",
            "http://127.0.0.1/204",
            "http://192.168.1.1/204",
            "http://10.0.0.1/204",
            "http://100.64.0.1/204",
            "http://[::1]/204",
            "http://[::ffff:127.0.0.1]/204",
            "file:///etc/passwd",
            "not-a-url"
        ).forEach { bad ->
            assertFalse("Expected probe URL to be rejected: $bad", XrayConfigBuilder.isValidProbeTestUrl(bad))
        }
    }

    @Test
    fun `devices that share the VPN never leave through the direct way of this phone`() {
        val uri = "vless://11111111-2222-3333-4444-555555555555@node.example.net:443?security=tls&sni=node.example.net#LanTest"
        val lan = listOf("lan-socks-in", "lan-http-in")
        fun vpn(share: Boolean, tun: Boolean, mode: VpnRoutingMode, restDirect: Boolean) = XrayConfigBuilder.buildXrayConfigJson(
            vlessUri = uri, routingMode = mode, hasGeoData = true, hasGeoIpData = true, includeGeositeAds = true, enableTunInbound = tun,
            allowLanProxy = share, customAllowedDomains = listOf("a.example.org", "shop.example.cn"), cnAllowedDomains = setOf("shop.example.cn"), restDirect = restDirect
        )
        fun adsOnly(share: Boolean) = XrayConfigBuilder.buildAdBlockOnlyConfigJson(allowLanProxy = share, customAllowedDomains = listOf("a.example.org"))
        val shared = VpnRoutingMode.entries.flatMap { mode -> listOf(true, false).flatMap { tun -> listOf(true, false).map { tun to vpn(true, tun, mode, it) } } } + (true to adsOnly(true))
        shared.forEach { (tun, json) ->
            val root = JsonParser.parseString(json).asJsonObject
            val outbounds = root.getAsJsonArray("outbounds").map { it.asJsonObject }
            fun closed(tag: String) = outbounds.single { it.get("tag").asString == tag }.toString()
            listOf("100.64.0.0/10", "192.168.0.0/16", "10.0.0.0/8", "fc00::/7", "127.0.0.0/8").forEach { assertTrue(it, it in closed("direct-lan")) }
            assertFalse("this phone keeps its own networks", "100.64.0.0/10" in closed("direct"))
            val others = if (tun) lan else listOf("socks-in", "http-in")
            // Rules are tried in order, so what a device in the network meets first decides
            val taken = mutableSetOf<String>()
            root.getAsJsonObject("routing").getAsJsonArray("rules").map { it.asJsonObject }.forEach { rule ->
                val match = rule.deepCopy().apply { listOf("inboundTag", "outboundTag", "ruleTag").forEach { remove(it) } }.toString()
                val from = rule.getAsJsonArray("inboundTag")?.map { it.asString } ?: others
                when (rule.get("outboundTag")?.asString) {
                    "direct-lan" -> taken += match
                    "direct" -> if (from.any { it in others }) assertTrue("open to others: $rule", match in taken)
                }
            }
        }
        val ads = JsonParser.parseString(adsOnly(true)).asJsonObject.getAsJsonObject("routing").getAsJsonArray("rules").last().asJsonObject
        assertEquals("the rest of Ads only", "direct-lan", ads.get("outboundTag").asString)
        listOf(vpn(false, true, VpnRoutingMode.BYPASS_LAN_AND_CN, true), adsOnly(false)).forEach { assertFalse("direct-lan" in it) }
    }

    @Test
    fun proxyOutboundsUseFlatSettingsRequiredByXray2612() {
        val ssCreds = java.util.Base64.getEncoder().encodeToString("aes-256-gcm:ssPass123".toByteArray())
        val vmess = java.util.Base64.getEncoder().encodeToString(
            """{"v":"2","ps":"n","add":"vm.example.net","port":"8443","id":"$FLAT_TEST_ID","scy":"auto","net":"ws","path":"/ws","tls":"tls"}"""
                .toByteArray()
        )
        val expected = mapOf(
            "vless://$FLAT_TEST_ID@vl.example.net:443?encryption=none&security=reality&sni=a.example.net&pbk=FakeRealityPublicKeyForUnitTestsOnly0000000&sid=01&type=tcp&flow=xtls-rprx-vision#n" to
                mapOf("address" to "vl.example.net", "port" to "443", "id" to FLAT_TEST_ID, "encryption" to "none", "flow" to "xtls-rprx-vision"),
            "vmess://$vmess" to
                mapOf("address" to "vm.example.net", "port" to "8443", "id" to FLAT_TEST_ID, "security" to "auto"),
            "trojan://pass@tr.example.net:443?security=tls&sni=tr.example.net&type=tcp#n" to
                mapOf("address" to "tr.example.net", "port" to "443", "password" to "pass"),
            "ss://$ssCreds@ss.example.net:8388#n" to
                mapOf("address" to "ss.example.net", "port" to "8388", "method" to "aes-256-gcm", "password" to "ssPass123")
        )
        expected.forEach { (uri, fields) ->
            listOf(
                XrayConfigBuilder.buildXrayConfigJson(vlessUri = uri),
                XrayConfigBuilder.buildProbeConfigJson(uri, resolvedAddressOverride = "104.21.10.20").orEmpty()
            ).forEachIndexed { index, json ->
                val proxy = JsonParser.parseString(json).asJsonObject.getAsJsonArray("outbounds")[0].asJsonObject
                val settings = proxy.getAsJsonObject("settings").entrySet().associate { it.key to it.value.asString }
                // The probe config dials a resolved IP, so only compare the rest there.
                if (index == 0) assertEquals(fields, settings) else assertEquals(fields - "address", settings - "address")
                assertFalse(proxy.has("mux"))
            }
        }
    }

    private companion object {
        const val FLAT_TEST_ID = "11111111-2222-3333-4444-555555555555"
    }
}

/** Profiles that Xray 26.x rejects at startup, or that current REALITY servers drop. */
class XrayRemovedFeatureTest {
    private val id = "11111111-2222-3333-4444-555555555555"
    private val pin = "ab".repeat(32)

    private fun proxy(uri: String) = com.google.gson.JsonParser.parseString(
        com.opsdeck.app.vpn.XrayConfigBuilder.buildXrayConfigJson(uri)
    ).asJsonObject.getAsJsonArray("outbounds").map { it.asJsonObject }.first { it.get("tag").asString == "proxy" }

    private fun tls(uri: String, key: String = "tlsSettings") = proxy(uri).getAsJsonObject("streamSettings").getAsJsonObject(key)

    private fun error(uri: String) =
        runCatching { com.opsdeck.app.vpn.XrayConfigBuilder.buildXrayConfigJson(uri) }.exceptionOrNull()?.message.orEmpty()

    @org.junit.Test
    fun `certificate pins replace allowInsecure and survive a round trip`() {
        val link = "vless://$id@a.example.net:443?security=tls&type=ws&allowInsecure=1&pcs=$pin&vcn=b.example.net#x"
        val settings = tls(link)
        org.junit.Assert.assertFalse(settings.has("allowInsecure"))
        org.junit.Assert.assertEquals(pin, settings.get("pinnedPeerCertSha256").asString)
        org.junit.Assert.assertEquals("b.example.net", settings.get("verifyPeerCertByName").asString)
        for (proto in listOf("vless", "trojan", "vmess")) {
            val cfg = com.opsdeck.app.vpn.ProxyUriCodec.parseProxyUri(link)!!.copy(protocol = proto)
            val back = com.opsdeck.app.vpn.ProxyUriCodec.parseProxyUri(com.opsdeck.app.vpn.ProxyUriCodec.buildProxyUri(cfg))!!
            org.junit.Assert.assertEquals(proto, pin to "b.example.net", back.pinnedCertSha256 to back.verifyCertName)
        }
        org.junit.Assert.assertTrue(error(link.replace(pin, "abcd")).contains("pcs"))
    }

    @org.junit.Test
    fun `fingerprints that REALITY servers drop fall back to chrome while TLS keeps them`() {
        fun fp(name: String, sec: String, key: String) =
            tls("vless://$id@a.example.net:443?security=$sec&type=tcp&pbk=FakeRealityPublicKeyForUnitTestsOnly0000%2B%2F0%3D&spx=abc&fp=$name", key).get("fingerprint").asString
        for (name in listOf("edge", "android", "ios", "360", "qq", "randomized", "unsafe", "bogus")) {
            org.junit.Assert.assertEquals(name, "chrome", fp(name, "reality", "realitySettings"))
        }
        org.junit.Assert.assertEquals("safari", fp("Safari", "reality", "realitySettings"))
        org.junit.Assert.assertEquals("ios", fp("ios", "tls", "tlsSettings"))
        org.junit.Assert.assertEquals("chrome", fp("bogus", "tls", "tlsSettings"))
        val reality = tls("vless://$id@a.example.net:443?security=reality&type=tcp&pbk=FakeRealityPublicKeyForUnitTestsOnly0000%2B%2F0%3D&spx=abc", "realitySettings")
        org.junit.Assert.assertEquals("FakeRealityPublicKeyForUnitTestsOnly0000-_0", reality.get("publicKey").asString)
        org.junit.Assert.assertEquals("/abc", reality.get("spiderX").asString)
    }

    @org.junit.Test
    fun `flow none is dropped and unsupported settings are explained before start`() {
        fun link(q: String) = "vless://$id@a.example.net:443?$q"
        org.junit.Assert.assertFalse(proxy(link("security=tls&type=ws&flow=none")).getAsJsonObject("settings").has("flow"))
        org.junit.Assert.assertEquals(
            "xtls-rprx-vision",
            proxy(link("security=tls&type=tcp&flow=XTLS-RPRX-VISION")).getAsJsonObject("settings").get("flow").asString
        )
        org.junit.Assert.assertTrue(error(link("security=tls&type=tcp&flow=xtls-rprx-direct")).contains("xtls-rprx-vision"))
        org.junit.Assert.assertTrue(error(link("security=xtls&type=tcp")).contains("Unsupported security"))
        org.junit.Assert.assertTrue(error(link("security=reality&type=ws&pbk=FakeRealityPublicKeyForUnitTestsOnly0000000")).contains("REALITY works only"))
        val rc4 = com.opsdeck.app.model.Base64Compat.encodeUrlSafeNoPadding("rc4-md5:pw".toByteArray())
        org.junit.Assert.assertTrue(error("ss://$rc4@a.example.net:8388").contains("rc4-md5"))
    }

    @Test
    fun allowingOneSiteLeavesEveryOtherNameToTheAdBlockingResolver() {
        val json = XrayConfigBuilder.buildAdBlockOnlyConfigJson(
            useAdBlockDns = true, customAllowedDomains = listOf("allowed.example.net")
        )
        val servers = com.google.gson.JsonParser.parseString(json).asJsonObject
            .getAsJsonObject("dns").getAsJsonArray("servers").filter { it.isJsonObject }.map { it.asJsonObject }
        val forAllowed = servers.filter { s -> s.getAsJsonArray("domains")?.any { "allowed.example.net" in it.asString } == true }
        assertTrue(forAllowed.isNotEmpty())
        assertTrue(forAllowed.all { it.get("skipFallback").asBoolean })
    }
}
