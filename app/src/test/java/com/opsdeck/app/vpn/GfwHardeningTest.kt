package com.opsdeck.app.vpn

import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.model.HttpTransport
import com.opsdeck.app.model.SshEngine
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import com.opsdeck.app.model.SshRoutes
import com.opsdeck.app.model.SshRuntimeContext

class GfwHardeningTest {

    private val sampleUri =
        "vless://11111111-1111-1111-1111-111111111111@203.0.113.4:443?security=reality&sni=www.example.org&pbk=FakeRealityPublicKeyForUnitTestsOnly0000000&sid=1234#Test"

    @Test
    fun `Xray config routes AliDNS direct and forces foreign DNS through proxy`() {
        val json = XrayConfigBuilder.buildXrayConfigJson(
            vlessUri = sampleUri,
            routingMode = VpnRoutingMode.BYPASS_LAN_AND_CN,
            adBlockEnabled = true,
            useAdBlockDns = true,
            lowPowerMode = true
        )
        val root = JsonParser.parseString(json).asJsonObject
        assertEquals("dns-internal", root.getAsJsonObject("dns").get("tag")?.asString)

        val rules = root.getAsJsonObject("routing").getAsJsonArray("rules").map { it.asJsonObject }
        val dnsDirectRule = rules.firstOrNull { r ->
            r.get("outboundTag")?.asString == "direct" &&
                r.getAsJsonArray("inboundTag")?.any { it.asString == "dns-internal" } == true &&
                r.getAsJsonArray("ip")?.any { it.asString == "223.5.5.5" } == true
        }
        val dnsProxyRule = rules.firstOrNull { r ->
            r.get("outboundTag")?.asString == "proxy" &&
                r.getAsJsonArray("inboundTag")?.any { it.asString == "dns-internal" } == true
        }
        assertTrue("AliDNS 223.5.5.5 must route direct", dnsDirectRule != null)
        assertTrue("Foreign DNS must route through proxy to prevent GFW poisoning", dnsProxyRule != null)
    }

    @Test
    fun `HttpTransport proxies external APIs through local Xray proxy when VPN connected and skips private hosts`() {
        assertTrue(HttpTransport.shouldRouteThroughLocalVpnProxy("https://oauth2.googleapis.com/token", vpnConnected = true))
        assertTrue(HttpTransport.shouldRouteThroughLocalVpnProxy("https://raw.githubusercontent.com/TG-Twilight/AWAvenue-Ads-Rule/main/AWAvenue-Ads-Rule.txt", vpnConnected = true))
        assertTrue(HttpTransport.shouldRouteThroughLocalVpnProxy("https://api.tailscale.com/api/v2/tailnet/-/acl", vpnConnected = true))
        assertFalse(HttpTransport.shouldRouteThroughLocalVpnProxy("https://oauth2.googleapis.com/token", vpnConnected = false))
        assertFalse(HttpTransport.shouldRouteThroughLocalVpnProxy("http://127.0.0.1:4000/v1/models", vpnConnected = true))
        assertFalse(HttpTransport.shouldRouteThroughLocalVpnProxy("http://100.64.1.9:4000/v1/models", vpnConnected = true))
        assertFalse(HttpTransport.shouldRouteThroughLocalVpnProxy("http://192.168.1.10/status", vpnConnected = true))
    }

    @Test
    fun `SshEngine prioritizes publicIp ahead of revoked Tailscale IP in dual mode while OpsDeck VPN is active`() {
        val node = FleetNode(hostname = "golf", tailscaleIp = "100.64.3.1", publicIp = "203.0.113.120")
        val prevMode = SshRuntimeContext.routingMode
        try {
            SshRuntimeContext.routingMode = "dual"
            assertEquals(listOf("100.64.3.1", "203.0.113.120"), SshRoutes.hostsOf(node, appVpnConnected = false))
            assertEquals(listOf("203.0.113.120", "100.64.3.1"), SshRoutes.hostsOf(node, appVpnConnected = true))
        } finally {
            SshRuntimeContext.routingMode = prevMode
        }
    }

    @Test
    fun `domain-backed VPN server adds direct AliDNS bootstrap rule to prevent DNS deadlock`() {
        val domainUri =
            "vless://11111111-1111-1111-1111-111111111111@alpha.example.net:443?security=tls&type=xhttp&sni=alpha.example.net#alpha"
        val json = XrayConfigBuilder.buildXrayConfigJson(
            vlessUri = domainUri,
            routingMode = VpnRoutingMode.GLOBAL_NO_ROUTING,
            adBlockEnabled = true,
            useAdBlockDns = true,
            lowPowerMode = true
        )
        val root = JsonParser.parseString(json).asJsonObject
        val servers = root.getAsJsonObject("dns").getAsJsonArray("servers")
        val hasBootstrap = servers.any { el ->
            el.isJsonObject &&
                el.asJsonObject.get("address")?.asString == "223.5.5.5" &&
                el.asJsonObject.getAsJsonArray("domains")?.any { it.asString == "full:alpha.example.net" } == true
        }
        assertTrue("Domain-backed VPN server must bootstrap via direct 223.5.5.5 DNS", hasBootstrap)

        val rules = root.getAsJsonObject("routing").getAsJsonArray("rules").map { it.asJsonObject }
        val hasDirectDnsIp = rules.any { r ->
            r.get("outboundTag")?.asString == "direct" &&
                r.getAsJsonArray("inboundTag")?.any { it.asString == "dns-internal" } == true &&
                r.getAsJsonArray("ip")?.any { it.asString == "223.5.5.5" } == true
        }
        assertTrue("dns-internal to 223.5.5.5 must route direct so proxy server domain resolves", hasDirectDnsIp)
    }

    @Test
    fun `bypass LAN and private mode also blocks QUIC UDP 443 to prevent HTTP3 stalls`() {
        val json = XrayConfigBuilder.buildXrayConfigJson(
            vlessUri = sampleUri,
            routingMode = VpnRoutingMode.BYPASS_LAN_AND_PRIVATE,
            adBlockEnabled = false
        )
        val root = JsonParser.parseString(json).asJsonObject
        val rules = root.getAsJsonObject("routing").getAsJsonArray("rules").map { it.asJsonObject }
        val hasQuicBlock = rules.any { r ->
            r.get("outboundTag")?.asString == "block" &&
                r.get("port")?.asString == "443" &&
                r.get("network")?.asString == "udp"
        }
        assertTrue("QUIC UDP 443 should be blocked in BYPASS_LAN_AND_PRIVATE mode", hasQuicBlock)
    }
}
