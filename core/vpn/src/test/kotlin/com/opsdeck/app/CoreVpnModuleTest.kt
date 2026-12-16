package com.opsdeck.app

import com.google.gson.JsonParser
import com.opsdeck.app.model.CoreLog
import com.opsdeck.app.vpn.ProxyUriCodec
import com.opsdeck.app.vpn.VpnRoutingMode
import com.opsdeck.app.vpn.XrayConfigBuilder
import org.junit.After
import org.junit.Assert.assertEquals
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
            listOf("GLOBAL_NO_ROUTING", "BYPASS_LAN_AND_PRIVATE", "BYPASS_LAN_AND_CN"),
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
}
