package com.opsdeck.app.vpn

import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/** The one build function for the VPN and for Ads only. */
class XrayConfigRequestTest {

    private val trojan = RouteServer("trojan://not-a-password@198.51.100.20:443?security=tls&sni=t.example.net&type=tcp#T", isMain = true)

    private fun outbounds(request: XrayConfigRequest): List<String> =
        JsonParser.parseString(XrayConfigBuilder.build(request)).asJsonObject.getAsJsonArray("outbounds").map { it.asJsonObject.get("tag").asString }

    @Test
    fun `without a server all traffic goes direct`() {
        assertEquals(listOf("direct", "block", "dns-out"), outbounds(XrayConfigRequest(server = null)))
        assertEquals(listOf("proxy", "direct", "block", "dns-out"), outbounds(XrayConfigRequest(trojan)))
    }

    @Test
    fun `Ads only does not use the routing of the VPN`() {
        val routing = RoutingInput(
            VpnRoutingMode.BYPASS_LAN_CN_HK, listOf("jp"), hasGeoData = true, restDirect = true,
            trafficRoutes = listOf(TrafficRouteRule(TrafficKind.AI, RouteExit.Servers(listOf(trojan.copy(isMain = false, tag = "route-s-1")))))
        )
        assertEquals(XrayConfigBuilder.build(XrayConfigRequest(server = null)), XrayConfigBuilder.build(XrayConfigRequest(server = null, routing = routing)))
    }

    @Test
    fun `a server that Xray would refuse is refused with a reason`() {
        assertThrows(IllegalArgumentException::class.java) { XrayConfigBuilder.build(XrayConfigRequest(RouteServer("https://example.org"))) }
        assertThrows(IllegalArgumentException::class.java) {
            XrayConfigBuilder.build(XrayConfigRequest(RouteServer("vless://11111111-2222-3333-4444-555555555555@198.51.100.20:443?security=none&type=tcp")))
        }
    }
}
