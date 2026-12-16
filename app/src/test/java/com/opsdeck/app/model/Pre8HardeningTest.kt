package com.opsdeck.app.model

import com.opsdeck.app.vpn.GeositeAdsSet
import com.opsdeck.app.vpn.OpsDeckVpnService
import com.opsdeck.app.vpn.VpnLatencyHistoryStore
import com.opsdeck.app.vpn.VpnLatencySample
import com.opsdeck.app.vpn.VpnSubscriptionImporter
import com.opsdeck.app.vpn.XrayConfigBuilder
import com.opsdeck.app.vpn.XrayCoreBridge
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Pre8HardeningTest {

    @After
    fun tearDown() {
        XrayCoreBridge.coreStarterOverride = null
        XrayCoreBridge.stop()
    }

    @Test
    fun `XrayCoreBridge suppresses warnings and skips measureDelay for superseded generation`() {
        XrayCoreBridge.coreStarterOverride = { _, _, _ -> Result.success {} }
        assertTrue(XrayCoreBridge.start("{}", 0).isSuccess)
        val gen1 = XrayCoreBridge.currentGeneration()
        assertTrue(XrayCoreBridge.start("{}", 0).isSuccess)
        val gen2 = XrayCoreBridge.currentGeneration()
        assertTrue(gen2 > gen1)

        // Probe belonging to gen1 while gen2 is active must be suppressed and short-circuited
        assertTrue(XrayCoreBridge.shouldSuppressMeasureDelayWarning(genBefore = gen1, expectedGeneration = gen1))
        assertFalse(
            XrayCoreBridge.shouldSuppressMeasureDelayWarning(
                genBefore = gen2,
                expectedGeneration = gen2,
                nowMs = System.currentTimeMillis() + XrayCoreBridge.POST_SWITCH_QUIET_WINDOW_MS + 1_000L
            )
        )
        assertEquals(-1L, XrayCoreBridge.measureDelay(expectedGeneration = gen1))
    }

    @Test
    fun `OpsDeckVpnService promotes ACTION_STOP only when not already foreground`() {
        assertTrue(OpsDeckVpnService.shouldPromoteForStop(isForegroundActive = false))
        assertFalse(OpsDeckVpnService.shouldPromoteForStop(isForegroundActive = true))
    }

    @Test
    fun `GeositeAdsSet matchesSubtree ignores full-only entries to preserve EasyList subdomain blocking`() {
        val set = GeositeAdsSet(
            rootDomains = setOf("doubleclick.net"),
            fullDomains = setOf("ads.exact.example")
        )
        assertTrue(set.matches("ads.exact.example"))
        assertFalse("full: entry does not cover subdomains", set.matchesSubtree("ads.exact.example"))
        assertTrue("root entry covers exact and subdomains", set.matchesSubtree("doubleclick.net"))
        assertTrue("root entry covers subdomains", set.matchesSubtree("sub.doubleclick.net"))
    }

    @Test
    fun `updateXrayRealitySni uses mktemp and includes backup rollback on write or restart failure`() {
        val script = SshCommandCatalog.updateXrayRealitySni("www.example.org")
        assertNotNull(script)
        assertTrue(script!!.contains("mktemp /tmp/xray_sni_update_XXXXXX.json"))
        assertTrue(script.contains("restore_backup()"))
        assertTrue(script.contains("restored backup"))
    }

    @Test
    fun `VpnSubscriptionImporter caps hostile oversized subscriptions at MAX_IMPORT_PROFILES`() {
        val payload = (1..350).joinToString("\n") { idx ->
            "vless://11111111-1111-1111-1111-111111111111@198.51.100.${(idx % 250) + 1}:${1000 + idx}?encryption=none&security=none#Node$idx"
        }
        val profiles = VpnSubscriptionImporter.parseSubscriptionPayload(payload)
        assertEquals(VpnSubscriptionImporter.MAX_IMPORT_PROFILES, profiles.size)
    }

    @Test
    fun `ProxyUriCodec parses Shadowsocks passwords containing at-sign and bracketed IPv6 hosts`() {
        // Legacy base64: method:p@ss@word@[2001:db8::1]:8388
        val raw = "aes-256-gcm:p@ss@word@[2001:db8::1]:8388"
        val encoded = Base64Compat.encodeToString(raw.toByteArray(Charsets.UTF_8))
        val parsed = XrayConfigBuilder.parseProxyUri("ss://$encoded#IPv6Node")
        assertNotNull(parsed)
        assertEquals("shadowsocks", parsed!!.protocol)
        assertEquals("aes-256-gcm", parsed.method)
        assertEquals("p@ss@word", parsed.uuid)
        assertEquals("2001:db8::1", parsed.address)
        assertEquals(8388, parsed.port)
        assertEquals("IPv6Node", parsed.remark)
    }

    @Test
    fun `VpnLatencyHistoryStore trimHistoryMap bounds profile keys and keeps newest entries`() {
        val oversized = (1..100).associate { idx ->
            "profile_$idx" to listOf(VpnLatencySample(timestampMs = idx.toLong() * 1000L, delayMs = 50L))
        }
        val trimmed = VpnLatencyHistoryStore.trimHistoryMap(oversized, maxProfiles = 64)
        assertEquals(64, trimmed.size)
        assertTrue("Newest profile must be retained", "profile_100" in trimmed)
        assertFalse("Oldest profile must be evicted", "profile_1" in trimmed)
    }
}
