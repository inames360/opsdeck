package com.opsdeck.app.vpn

import android.content.Context
import android.net.VpnService
import androidx.test.core.app.ApplicationProvider
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.opsdeck.app.model.HttpTransport
import com.opsdeck.app.model.LogRedactor
import com.opsdeck.app.model.TerminalTabLayoutStore
import com.opsdeck.app.model.TerminalTabs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** 1.0.0-rc.1: VPN restart, AdBlock coverage, terminal tab restore and log host masking. */
@RunWith(RobolectricTestRunner::class)
class Rc1StabilizationTest {

    private val realityUri =
        "vless://11111111-2222-3333-4444-555555555555@198.51.100.12:443" +
            "?type=tcp&security=reality&sni=www.example.net&fp=chrome" +
            "&sid=abcd1234&pbk=FakeRealityPublicKeyForUnitTestsOnly0000000&flow=xtls-rprx-vision#rc1"

    private fun rulesOf(json: String): List<JsonObject> =
        JsonParser.parseString(json).asJsonObject.getAsJsonObject("routing").getAsJsonArray("rules").map { it.asJsonObject }

    private fun hostsOf(json: String): JsonObject =
        JsonParser.parseString(json).asJsonObject.getAsJsonObject("dns").getAsJsonObject("hosts")

    private fun dotRuleIps(rules: List<JsonObject>): List<List<String>> = rules
        .filter { it.get("port")?.asString == "853" && it.get("outboundTag")?.asString == "block" }
        .map { rule -> rule.getAsJsonArray("ip").map { it.asString } }

    @Test
    fun `sticky restart reconnects only while the user still wants the VPN`() {
        assertEquals(VpnService.SERVICE_INTERFACE, VpnServiceRuntimeSupport.resolveStartAction(null, true, true))
        assertNull(VpnServiceRuntimeSupport.resolveStartAction(null, true, false))
        assertEquals("custom.ACTION", VpnServiceRuntimeSupport.resolveStartAction("custom.ACTION", false, false))
    }

    @Test
    fun `user wants VPN flag round-trips`() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        VpnServiceRuntimeSupport.setUserWantsVpn(ctx, true)
        assertTrue(VpnServiceRuntimeSupport.userWantsVpn(ctx))
        VpnServiceRuntimeSupport.setUserWantsVpn(ctx, false)
        assertFalse(VpnServiceRuntimeSupport.userWantsVpn(ctx))
    }

    @Test
    fun `proxy-only mode keeps the documented SOCKS port and the config honours the chosen port`() {
        assertEquals(10808, VpnServiceRuntimeSupport.selectLocalSocksPort(isProxyOnly = true))
        val port = VpnServiceRuntimeSupport.selectLocalSocksPort(isProxyOnly = false)
        assertTrue(port in 1024..65535)
        fun socksPort(requested: Int): Int = JsonParser.parseString(
            XrayConfigBuilder.buildXrayConfigJson(vlessUri = realityUri, enableTunInbound = false, localSocksProxyPort = requested)
        ).asJsonObject.getAsJsonArray("inbounds").map { it.asJsonObject }
            .first { it.get("tag")?.asString == "socks-in" }.get("port").asInt
        assertEquals(20808, socksPort(20808))
        assertEquals(1024, socksPort(80))
    }

    @Test
    fun `a profile with AdBlock forced on needs the filter lists even with the global switch off`() {
        val profile = VpnProfile(id = "p1", name = "Primary", vlessUri = realityUri, adBlockOverride = true)
        assertTrue(VpnSettings(adBlockEnabled = false, profiles = listOf(profile)).usesAdBlockLists())
        assertFalse(VpnSettings(adBlockEnabled = false, profiles = listOf(profile.copy(adBlockOverride = null))).usesAdBlockLists())
    }

    @Test
    fun `Private DNS to the plain resolvers is blocked when AdBlock runs without AdBlock DNS`() {
        val vpnRules = rulesOf(XrayConfigBuilder.buildXrayConfigJson(vlessUri = realityUri, adBlockEnabled = true, useAdBlockDns = false))
        assertTrue(dotRuleIps(vpnRules).contains(XrayConfigBuilder.PLAIN_DNS_SERVERS))
        val onlyRules = rulesOf(XrayConfigBuilder.buildAdBlockOnlyConfigJson(useAdBlockDns = false))
        assertTrue(dotRuleIps(onlyRules).contains(XrayConfigBuilder.PLAIN_DNS_SERVERS))
        val offRules = rulesOf(XrayConfigBuilder.buildXrayConfigJson(vlessUri = realityUri, adBlockEnabled = false))
        assertTrue(dotRuleIps(offRules).isEmpty())
    }

    @Test
    fun `TUN idle timeout outlasts Google FCM heartbeats in every mode`() {
        listOf(true, false).forEach { lowPower ->
            val level = JsonParser.parseString(
                XrayConfigBuilder.buildXrayConfigJson(vlessUri = realityUri, lowPowerMode = lowPower)
            ).asJsonObject.getAsJsonObject("policy").getAsJsonObject("levels").getAsJsonObject("8")
            assertTrue(level.get("connIdle").asInt >= 28 * 60)
        }
    }

    @Test
    fun `AdBlock Only blocks QUIC so the ad domain is read over TCP`() {
        val rules = rulesOf(XrayConfigBuilder.buildAdBlockOnlyConfigJson())
        assertTrue(rules.any {
            it.get("network")?.asString == "udp" && it.get("port")?.asString == "443" && it.get("outboundTag")?.asString == "block"
        })
    }

    @Test
    fun `geosite ads also go into the DNS sinkhole when geo data is present`() {
        val key = "geosite:category-ads-all"
        assertEquals("0.0.0.0", hostsOf(XrayConfigBuilder.buildAdBlockOnlyConfigJson(includeGeositeAds = true)).get(key)?.asString)
        assertNull(hostsOf(XrayConfigBuilder.buildAdBlockOnlyConfigJson(includeGeositeAds = false)).get(key))
        val vpn = XrayConfigBuilder.buildXrayConfigJson(vlessUri = realityUri, adBlockEnabled = true, includeGeositeAds = true)
        assertEquals("0.0.0.0", hostsOf(vpn).get(key)?.asString)
    }

    @Test
    fun `hosts files written with the IPv6 any-address are parsed`() {
        val domains = AdBlockListManager.parseFilterListDomains(":: tracker.example.net\n0.0.0.0 ads.example.net\n")
        assertTrue(domains.contains("tracker.example.net"))
        assertTrue(domains.contains("ads.example.net"))
    }

    @Test
    fun `a custom list that was never downloaded counts as missing`() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        assertTrue(AdBlockListManager.hasMissingRemoteCache(ctx, emptyList(), listOf("https://lists.example.net/rc1-never.txt")))
        assertFalse(AdBlockListManager.hasMissingRemoteCache(ctx, emptyList(), emptyList()))
    }

    @Test
    fun `responses are not truncated unless the reader says so`() {
        assertFalse(HttpTransport.HttpResponse(200, "ok").truncated)
        assertTrue(HttpTransport.HttpResponse(200, "ok", truncated = true).truncated)
    }

    @Test
    fun `terminal tab layout survives a round trip and rejects junk`() {
        val layout = TerminalTabLayoutStore.Layout(
            activeId = "tab-3",
            tabs = listOf(
                TerminalTabLayoutStore.SavedTab(TerminalTabs.DEFAULT_SHELL_SESSION_ID, "node-a", true),
                TerminalTabLayoutStore.SavedTab("tab-3", "lab.example.net", false)
            )
        )
        assertEquals(layout, TerminalTabLayoutStore.decode(TerminalTabLayoutStore.encode(layout)))
        assertNull(TerminalTabLayoutStore.decode("not json"))
        assertNull(TerminalTabLayoutStore.decode("""{"active":"x","tabs":[{"id":"../evil"}]}"""))
        val tooMany = TerminalTabLayoutStore.Layout(
            activeId = "missing",
            tabs = (2..9).map { TerminalTabLayoutStore.SavedTab("tab-$it", null, false) }
        )
        val decoded = TerminalTabLayoutStore.decode(TerminalTabLayoutStore.encode(tooMany))!!
        assertEquals(TerminalTabs.MAX_TERMINAL_TABS, decoded.tabs.size)
        assertEquals(decoded.tabs.first().id, decoded.activeId)
    }

    @Test
    fun `logs mask server host names but keep code and documentation names`() {
        val raw = "connect node-a.corp-lab.io:22 failed"
        val out = LogRedactor.redactForLog(raw)
        assertFalse(out.contains("corp-lab"))
        assertTrue(out.contains(".io:22"))
        assertEquals(out, LogRedactor.redactForLog(out))
        assertNotEquals(LogRedactor.maskHostnames("a.corp-lab.io"), LogRedactor.maskHostnames("b.corp-lab.io"))
        val keep = "at com.opsdeck.app.vpn.OpsDeckVpnService.run(OpsDeckVpnService.kt:12) sni www.example.net pkg com.opsdeck.app v1.0.0"
        assertEquals(keep, LogRedactor.maskHostnames(keep))
    }
}
