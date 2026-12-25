package com.opsdeck.app.vpn

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AdBlockFreshnessAndStabilityTest {

    @Test
    fun `isStale returns true when never updated or older than 7 days`() {
        val now = 1_800_000_000_000L
        assertTrue(AdBlockListManager.isStale(0L, now))
        assertTrue(AdBlockListManager.isStale(now - AdBlockListManager.STALE_THRESHOLD_MS - 1_000L, now))
        assertFalse(AdBlockListManager.isStale(now - 3_600_000L, now))
        assertFalse(AdBlockListManager.isStale(now - 6L * 24 * 3600_000L, now))
    }

    @Test
    fun `formatFreshnessLabel renders human-readable fresh and stale labels`() {
        val now = 1_800_000_000_000L
        assertEquals("Not downloaded yet", AdBlockListManager.formatFreshnessLabel(0L, now))
        assertEquals("Fresh · updated just now", AdBlockListManager.formatFreshnessLabel(now - 30_000L, now))
        assertEquals("Fresh · updated 3h ago", AdBlockListManager.formatFreshnessLabel(now - 3L * 3600_000L, now))
        assertEquals("Fresh · updated 2d ago", AdBlockListManager.formatFreshnessLabel(now - 2L * 24 * 3600_000L, now))
        assertEquals("Stale · 9d ago", AdBlockListManager.formatFreshnessLabel(now - 9L * 24 * 3600_000L, now))
    }

    @Test
    fun `lowPowerMode keeps high-throughput 512KB buffer and blocks QUIC UDP 443 in Global mode`() {
        val uri = "vless://00000000-0000-4000-8000-000000000305@198.51.100.12:443?type=tcp&security=reality&sni=www.example.com&pbk=FakeRealityPublicKeyForUnitTestsOnly0000000"
        val json = XrayConfigBuilder.buildXrayConfigJson(
            vlessUri = uri,
            routingMode = VpnRoutingMode.GLOBAL_NO_ROUTING,
            lowPowerMode = true,
            enableTunInbound = true
        )
        val root = com.google.gson.JsonParser.parseString(json).asJsonObject
        val lvl8 = root.getAsJsonObject("policy").getAsJsonObject("levels").getAsJsonObject("8")
        assertTrue(lvl8.get("bufferSize").asInt >= 512)
        assertTrue(lvl8.get("downlinkOnly").asInt >= 5)
        assertTrue(lvl8.get("uplinkOnly").asInt >= 2)
        val rules = root.getAsJsonObject("routing").getAsJsonArray("rules")
        val hasQuicBlock = rules.any { elem ->
            val r = elem.asJsonObject
            r.get("port")?.asString == "443" &&
                r.get("network")?.asString == "udp" &&
                r.get("outboundTag")?.asString == "block"
        }
        assertTrue("Expected UDP 443 QUIC block rule in GLOBAL_NO_ROUTING mode", hasQuicBlock)
        assertEquals(1400, VpnSettings().tunMtu)
    }
}
