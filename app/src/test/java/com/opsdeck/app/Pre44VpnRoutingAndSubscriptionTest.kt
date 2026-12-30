package com.opsdeck.app

import com.opsdeck.app.vpn.AdBlockListManager
import com.opsdeck.app.vpn.VpnRoutingMode
import com.opsdeck.app.vpn.VpnSubscriptionImporter
import com.opsdeck.app.vpn.XrayConfigBuilder
import com.opsdeck.app.vpn.buildXrayConfigJson
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM regression tests for Cycle 6/10 (1.0.0-pre.44) VPN routing, AdBlock exceptions,
 * and subscription canonical deduplication. Uses RFC 5737 synthetic IPs only.
 */
class Pre44VpnRoutingAndSubscriptionTest {

    @Test
    fun xrayConfigBuilder_placesLanAndTailscaleDirectRuleBeforeQuicUdp443Block() {
        val uri = "vless://11111111-2222-3333-4444-555555555555@203.0.113.10:443?security=tls&type=ws&sni=edge.example.com#edge"
        val json = XrayConfigBuilder.buildXrayConfigJson(
            vlessUri = uri,
            routingMode = VpnRoutingMode.BYPASS_LAN_AND_PRIVATE,
            adBlockEnabled = false,
            enableTunInbound = true
        )
        val rules = JsonParser.parseString(json).asJsonObject
            .getAsJsonObject("routing")
            .getAsJsonArray("rules")

        var privateDirectIdx = -1
        var quicBlockIdx = -1
        for (i in 0 until rules.size()) {
            val r = rules[i].asJsonObject
            val tag = r.get("outboundTag")?.asString
            if (tag == "direct" && r.has("ip") && r.getAsJsonArray("ip").toString().contains("100.64.0.0/10")) {
                privateDirectIdx = i
            }
            if (tag == "block" && r.get("port")?.asString == "443" && r.get("network")?.asString == "udp") {
                quicBlockIdx = i
            }
        }
        assertTrue("Private/Tailscale direct rule must exist", privateDirectIdx >= 0)
        assertTrue("External QUIC UDP 443 block rule must exist", quicBlockIdx >= 0)
        assertTrue("LAN/Tailscale direct rule ($privateDirectIdx) must precede QUIC UDP 443 block ($quicBlockIdx)", privateDirectIdx < quicBlockIdx)
    }

    @Test
    fun adBlockListManager_honorsGlobalAllowlistExceptionRules() {
        val raw = """
            ! EasyList sample
            ||ads.example.com^
            ||cdn.example.com^
            ||tracker.example.com^${'$'}third-party
            @@||cdn.example.com^
        """.trimIndent()
        val parsed = AdBlockListManager.parseFilterListDomains(raw)
        assertTrue("Blocked ad domain must remain", "ads.example.com" in parsed)
        assertTrue("Blocked tracker must remain", "tracker.example.com" in parsed)
        assertFalse("Explicitly allowlisted domain (@@||cdn.example.com^) must be excluded", "cdn.example.com" in parsed)
    }

    @Test
    fun vpnSubscriptionImporter_deduplicatesByCanonicalEndpointIgnoringVolatileRemark() {
        val u1 = "vless://11111111-2222-3333-4444-555555555555@203.0.113.10:443?security=tls&type=ws&sni=edge.example.com#JP-01%2042GB"
        val u2 = "vless://11111111-2222-3333-4444-555555555555@203.0.113.10:443?type=ws&security=tls&sni=edge.example.com#JP-01%2038GB"
        val u3 = "vless://11111111-2222-3333-4444-555555555555@203.0.113.11:443?security=tls&type=ws&sni=edge2.example.com#US-01"

        assertEquals(
            VpnSubscriptionImporter.canonicalProfileKey(u1),
            VpnSubscriptionImporter.canonicalProfileKey(u2)
        )
        val imported = VpnSubscriptionImporter.parseSubscriptionPayload("$u1\n$u2\n$u3")
        assertEquals("Duplicate endpoint with updated remark must collapse to 1 profile", 2, imported.size)
    }
}
