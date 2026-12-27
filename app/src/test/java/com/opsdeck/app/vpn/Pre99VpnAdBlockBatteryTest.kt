package com.opsdeck.app.vpn

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 1.0.0-pre.99: VPN + AdBlock end-to-end config shape, Private DNS (DoT) fallback, and battery policy parity
 * between the VPN and AdBlock-only engines.
 */
class Pre99VpnAdBlockBatteryTest {

    private val realityUri =
        "vless://11111111-2222-3333-4444-555555555555@198.51.100.12:443" +
            "?type=tcp&security=reality&sni=www.example.net&fp=chrome" +
            "&sid=abcd1234&pbk=FakeRealityPublicKeyForUnitTestsOnly0000000&flow=xtls-rprx-vision#pre99"

    private fun rulesOf(root: JsonObject): List<JsonObject> =
        root.getAsJsonObject("routing").getAsJsonArray("rules").map { it.asJsonObject }

    private fun isDotFallback(rule: JsonObject): Boolean =
        rule.get("port")?.asString == "853" && rule.get("outboundTag")?.asString == "block" &&
            rule.getAsJsonArray("ip")?.map { it.asString } == XrayConfigBuilder.ADBLOCK_DNS_SERVERS

    private fun domainBlockIndex(rules: List<JsonObject>): Int =
        rules.indexOfFirst { it.get("outboundTag")?.asString == "block" && it.has("domain") }

    @Test
    fun `VPN plus AdBlock config proxies traffic, sinkholes ad DNS and blocks ad SNI`() {
        val root = JsonParser.parseString(
            XrayConfigBuilder.buildXrayConfigJson(
                vlessUri = realityUri,
                adBlockEnabled = true,
                useAdBlockDns = true,
                customBlockedDomains = listOf("ads.example.net")
            )
        ).asJsonObject

        val outboundTags = root.getAsJsonArray("outbounds").map { it.asJsonObject.get("tag").asString }
        assertEquals("proxy", outboundTags.first())
        assertTrue(outboundTags.containsAll(listOf("direct", "block", "dns-out")))
        assertTrue(root.getAsJsonArray("inbounds").any { it.asJsonObject.get("tag")?.asString == "tun-in" })

        val rules = rulesOf(root)
        assertEquals("dns-out", rules.first().get("outboundTag").asString)
        assertEquals("53", rules.first().get("port").asString)

        val blockIdx = domainBlockIndex(rules)
        assertTrue("domain block rule present", blockIdx >= 0)
        val blocked = rules[blockIdx].getAsJsonArray("domain").map { it.asString }
        assertTrue(blocked.contains("domain:ads.example.net"))

        val hosts = root.getAsJsonObject("dns").getAsJsonObject("hosts")
        assertEquals("0.0.0.0", hosts.get("domain:ads.example.net")?.asString)
    }

    @Test
    fun `VPN plus AdBlock blocks DoT to the ad-blocking resolvers right after the domain block rule`() {
        val root = JsonParser.parseString(
            XrayConfigBuilder.buildXrayConfigJson(vlessUri = realityUri, adBlockEnabled = true, useAdBlockDns = true)
        ).asJsonObject
        val rules = rulesOf(root)
        val dotIdx = rules.indexOfFirst(::isDotFallback)
        assertTrue("DoT fallback rule present", dotIdx >= 0)
        assertEquals(domainBlockIndex(rules) + 1, dotIdx)
        val firstBlock = rules.first { it.get("outboundTag")?.asString == "block" }
        assertTrue("domain rule stays the first block rule", firstBlock.has("domain"))
    }

    @Test
    fun `no DoT fallback rule when AdBlock DNS is off, AdBlock is off, or there is no TUN`() {
        listOf(
            XrayConfigBuilder.buildXrayConfigJson(vlessUri = realityUri, adBlockEnabled = true, useAdBlockDns = false),
            XrayConfigBuilder.buildXrayConfigJson(vlessUri = realityUri, adBlockEnabled = false, useAdBlockDns = true),
            XrayConfigBuilder.buildXrayConfigJson(vlessUri = realityUri, enableTunInbound = false),
            XrayConfigBuilder.buildAdBlockOnlyConfigJson(useAdBlockDns = false)
        ).forEach { json ->
            assertFalse(rulesOf(JsonParser.parseString(json).asJsonObject).any(::isDotFallback))
        }
    }

    @Test
    fun `AdBlock-only config blocks DoT fallback and keeps direct as the default outbound`() {
        val root = JsonParser.parseString(
            XrayConfigBuilder.buildAdBlockOnlyConfigJson(customBlockedDomains = listOf("ads.example.net"))
        ).asJsonObject
        assertEquals("direct", root.getAsJsonArray("outbounds")[0].asJsonObject.get("tag").asString)
        val rules = rulesOf(root)
        assertEquals("dns-out", rules.first().get("outboundTag").asString)
        val dotIdx = rules.indexOfFirst(::isDotFallback)
        assertEquals(domainBlockIndex(rules) + 1, dotIdx)
    }

    @Test
    fun `AdBlock-only config gets the same low-power level 8 policy as VPN mode`() {
        val abLevel = JsonParser.parseString(XrayConfigBuilder.buildAdBlockOnlyConfigJson(lowPowerMode = true))
            .asJsonObject.getAsJsonObject("policy").getAsJsonObject("levels")?.getAsJsonObject("8")
        val vpnLevel = JsonParser.parseString(XrayConfigBuilder.buildXrayConfigJson(vlessUri = realityUri, lowPowerMode = true))
            .asJsonObject.getAsJsonObject("policy").getAsJsonObject("levels")?.getAsJsonObject("8")
        assertNotNull(abLevel)
        assertEquals(vpnLevel, abLevel)
        assertEquals(XrayConfigBuilder.TUN_CONN_IDLE_SECONDS, abLevel!!.get("connIdle").asInt)

        val abFull = JsonParser.parseString(XrayConfigBuilder.buildAdBlockOnlyConfigJson(lowPowerMode = false))
            .asJsonObject.getAsJsonObject("policy").getAsJsonObject("levels").getAsJsonObject("8")
        assertEquals(XrayConfigBuilder.TUN_CONN_IDLE_SECONDS, abFull.get("connIdle").asInt)
        assertNull(abFull.get("bufferSize"))
    }

    @Test
    fun `TUN DNS servers come from one shared list`() {
        assertEquals(XrayConfigBuilder.ADBLOCK_DNS_SERVERS, XrayConfigBuilder.tunDnsServers(true, true))
        assertEquals(XrayConfigBuilder.PLAIN_DNS_SERVERS, XrayConfigBuilder.tunDnsServers(true, false))
        assertEquals(XrayConfigBuilder.PLAIN_DNS_SERVERS, XrayConfigBuilder.tunDnsServers(false, true))
        val dnsServers = JsonParser.parseString(XrayConfigBuilder.buildAdBlockOnlyConfigJson(useAdBlockDns = true))
            .asJsonObject.getAsJsonObject("dns").getAsJsonArray("servers")
            .map { if (it.isJsonObject) it.asJsonObject.get("address").asString else it.asString }
        assertEquals(XrayConfigBuilder.ADBLOCK_DNS_SERVERS + "tcp://1.1.1.1", dnsServers)
    }
}
