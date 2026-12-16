package com.opsdeck.app.model

import com.opsdeck.app.ui.dashboard.TailscaleCardState
import com.opsdeck.app.ui.dashboard.tailscaleFacts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TailscaleStatusParserTest {

    private val tsLink = VpnLinkSnapshot(
        addresses = listOf("100.64.1.20", "fd7a:115c:a1e0::1234"),
        routes = listOf("100.64.0.0/10", "fd7a:115c:a1e0::/48"),
        domains = "example.ts.net"
    )

    @Test
    fun recognisesTailscaleAddressRanges() {
        assertTrue(TailscaleStatusParser.isTailscaleIpv4("100.64.0.1"))
        assertTrue(TailscaleStatusParser.isTailscaleIpv4("100.127.255.254"))
        assertFalse(TailscaleStatusParser.isTailscaleIpv4("100.128.0.1"))
        assertFalse(TailscaleStatusParser.isTailscaleIpv4("10.0.0.2"))
        assertTrue(TailscaleStatusParser.isTailscaleIpv6("fd7a:115c:a1e0::1234"))
        assertTrue(TailscaleStatusParser.isTailscaleIpv6("fd7a:115c:a1e0:ab12::1%tun0"))
        assertFalse(TailscaleStatusParser.isTailscaleIpv6("fd00:10::2"))
        assertFalse(TailscaleStatusParser.isTailscaleIpv6("example.net"))
    }

    @Test
    fun connectedTailscaleShowsAddressesTailnetAndNoExitNode() {
        val s = TailscaleStatusParser.evaluate(installed = true, vpnLinks = listOf(tsLink), opsDeckVpnActive = false)
        assertEquals(TailscaleConnState.CONNECTED, s.state)
        assertEquals("100.64.1.20", s.ipv4)
        assertEquals("fd7a:115c:a1e0::1234", s.ipv6)
        assertEquals("example.ts.net", s.tailnetDnsName)
        assertFalse(s.exitNodeInUse)
    }

    @Test
    fun defaultOrSplitDefaultRoutesMeanExitNodeInUse() {
        val full = tsLink.copy(routes = tsLink.routes + "0.0.0.0/0")
        val split = tsLink.copy(routes = tsLink.routes + listOf("0.0.0.0/1", "224.0.0.0/3"))
        assertTrue(TailscaleStatusParser.evaluate(true, listOf(full), false).exitNodeInUse)
        assertTrue(TailscaleStatusParser.evaluate(true, listOf(split), false).exitNodeInUse)
    }

    @Test
    fun opsDeckVpnOrNoVpnIsReportedHonestly() {
        val ours = VpnLinkSnapshot(listOf("10.0.0.2", "fd00:10::2"), listOf("0.0.0.0/0"), null)
        assertEquals(TailscaleConnState.OTHER_VPN_ACTIVE, TailscaleStatusParser.evaluate(true, listOf(ours), true).state)
        assertEquals(TailscaleConnState.STOPPED, TailscaleStatusParser.evaluate(true, emptyList(), false).state)
        assertEquals(TailscaleConnState.NOT_INSTALLED, TailscaleStatusParser.evaluate(false, emptyList(), false).state)
        // A visible Tailscale address wins even if the package was not visible.
        assertEquals(TailscaleConnState.CONNECTED, TailscaleStatusParser.evaluate(false, listOf(tsLink), false).state)
    }

    @Test
    fun summarizesDevicesFromApiBody() {
        val now = TailscaleStatusParser.parseIsoUtcMs("2026-01-02T03:10:00Z")
        assertNotNull(now)
        val body = """
            {"devices":[
              {"name":"alpha.example.ts.net","connectedToControl":true,"lastSeen":"2026-01-01T00:00:00Z"},
              {"name":"bravo.example.ts.net","lastSeen":"2026-01-02T03:08:30.123Z"},
              {"name":"charlie.example.ts.net","lastSeen":"2026-01-01T00:00:00Z"},
              {"name":"delta.example.ts.net","connectedToControl":false}
            ]}
        """.trimIndent()
        val summary = TailscaleStatusParser.summarizeDevices(body, now ?: 0L)
        assertEquals(2, summary.online)
        assertEquals(4, summary.total)
        assertEquals("example.ts.net", summary.tailnetDnsName)
        assertEquals(0, TailscaleStatusParser.summarizeDevices("not json", 0L).total)
    }

    @Test
    fun cardFactsMatchRequestedLayout() {
        val local = TailscaleStatusParser.evaluate(true, listOf(tsLink), false)
        val facts = tailscaleFacts(
            TailscaleCardState(local = local, peers = TailscalePeerSummary(3, 5, "example.ts.net"), loaded = true)
        ).toMap()
        assertEquals("example.ts.net", facts["Tailnet"])
        assertEquals("100.64.1.20", facts["IPv4"])
        assertEquals("Disabled", facts["Exit Node"])
        assertEquals("3/5", facts["Peers Online"])
    }
}
