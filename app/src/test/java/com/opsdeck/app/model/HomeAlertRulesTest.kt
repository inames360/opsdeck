package com.opsdeck.app.model

import com.opsdeck.app.ops.AlertKind
import com.opsdeck.app.ops.AlertSeverity
import com.opsdeck.app.ops.QuickFix
import com.opsdeck.app.ui.FleetStateReducer
import com.opsdeck.app.ui.config.backgroundCheckText
import com.opsdeck.app.ui.dashboard.lacksTailscale
import com.opsdeck.app.ui.dashboard.peersNoteFor
import com.opsdeck.app.work.AlertNotice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which alerts there are, which of them are told, and what the checks behind them say. */
class HomeAlertRulesTest {

    private val now = 1_762_000_000_000L
    private val later = now + 60_000L

    private fun sample(disk: Float) = MetricSample(now, true, 20, 5f, 30f, disk, 0L, 0L, -1f)

    private fun node(host: String, dns: String = "", publicIp: String = "") =
        FleetNode(hostname = host, tailscaleIp = "", publicIp = publicIp, cloudflareDns = CloudflareDnsInfo(status = "missing", record = dns))

    private fun cert(domain: String, days: Long = 5L, reachable: Boolean = true, trusted: Boolean = true, maybeNoWebsite: Boolean = false) =
        SslCertificateInfo(domain, "CA", 0L, 0L, days, isReachable = reachable, isTrustedChain = trusted, maybeNoWebsite = maybeNoWebsite)

    private fun offline(host: String) = FleetAlert(AlertKind.OFFLINE, host, "", AlertSeverity.CRITICAL)

    private fun rank(
        nodes: List<FleetNode>,
        history: Map<String, List<MetricSample>> = emptyMap(),
        certs: List<SslCertificateInfo> = emptyList(),
        snoozed: Map<String, Long> = emptyMap()
    ) = IncidentTriageEngine.rankForNodes(nodes, emptyList(), history, certs, snoozed, now)

    @Test
    fun `a snooze counts for a node with capital letters`() {
        val nodes = listOf(node("Web1"))
        val history = mapOf("web1" to listOf(sample(disk = 85f)))
        assertEquals(1, rank(nodes, history).size)
        assertTrue(rank(nodes, history, snoozed = mapOf("Web1|Low Disk Space" to later)).isEmpty())
        assertTrue(rank(nodes, history, snoozed = mapOf("disk_Web1" to later)).isEmpty())
        assertEquals("a snooze that is over", 1, rank(nodes, history, snoozed = mapOf("Web1|Low Disk Space" to now)).size)
    }

    @Test
    fun `muting one certificate leaves the other one with the same first name`() {
        val certs = listOf(cert("www.a.example"), cert("www.b.example"))
        val nodes = listOf(node("edge"))
        val all = rank(nodes, certs = certs)
        assertEquals(2, all.size)
        val left = rank(nodes, certs = certs, snoozed = mapOf(all.first { "www.a.example" in it.why }.id to later))
        assertTrue("www.b.example" in left.single().why)
    }

    @Test
    fun `without nodes there is nothing to check yet`() {
        assertTrue(rank(emptyList()).isEmpty())
        assertEquals("mine", rank(listOf(node("mine"))).single().node)
    }

    @Test
    fun `a node that an import took away leaves no alert`() {
        val history = mapOf("gone" to listOf(sample(disk = 95f)), "here" to listOf(sample(disk = 95f)))
        assertEquals(listOf("here"), rank(listOf(node("here")), history).map { it.node })
    }

    @Test
    fun `a certificate offers its node only when there is one`() {
        fun offersNode(nodes: List<FleetNode>) =
            rank(nodes, certs = listOf(cert("www.example.com"))).single().actions.contains(QuickFix.OPEN_NODE)
        assertFalse(offersNode(listOf(node("edge"))))
        assertTrue(offersNode(listOf(node("WWW"))))
    }

    @Test
    fun `the button that writes the record says so`() {
        val wrong = FleetAlert(AlertKind.DNS, "a", "", AlertSeverity.WARNING)
        val incident = IncidentTriageEngine.rankForNodes(listOf(node("a")), listOf(wrong), emptyMap(), emptyList(), emptyMap(), now).single()
        assertEquals("Correct DNS", incident.actions.first().label)
    }

    @Test
    fun `the name of a node is a website only once a trusted certificate was seen`() {
        val down = cert("ssh.example.com", reachable = false)
        val borrowed = cert("reality.example.com", trusted = false)
        val configured = cert("shop.example.com", reachable = false)
        fun mark(certs: List<SslCertificateInfo>, known: List<SslCertificateInfo> = emptyList()) =
            AiGatewayProbeEngine.markNamesWithoutWebsite(certs, known, websites = listOf("Shop.example.com")).map { it.maybeNoWebsite }

        assertEquals(listOf(true, true, false), mark(listOf(down, borrowed, configured)))
        val first = AiGatewayProbeEngine.markNamesWithoutWebsite(listOf(down), emptyList(), emptyList())
        assertEquals("still never seen", listOf(true), mark(listOf(down), known = first))
        val seen = listOf(cert("SSH.example.com", days = 80L))
        assertEquals(listOf(false), mark(listOf(down), known = seen))
        val second = AiGatewayProbeEngine.markNamesWithoutWebsite(listOf(down), seen, emptyList())
        assertEquals("an outage goes on", listOf(false), mark(listOf(down), known = second))

        assertTrue(rank(listOf(node("edge")), mapOf("edge" to listOf(sample(10f))), first).isEmpty())
        assertEquals(AlertSeverity.CRITICAL, rank(listOf(node("edge")), mapOf("edge" to listOf(sample(10f))), second).single().severity)
    }

    @Test
    fun `an address is no name to check`() {
        val nodes = listOf(node("a", publicIp = "192.0.2.1"), node("b", dns = "b.example.com"), node("c", publicIp = "c.example.com"), node("d", dns = "b.example.com"))
        assertEquals(listOf("b.example.com", "c.example.com"), AiGatewayProbeEngine.nodeDomains(nodes))
    }

    @Test
    fun `muted alerts are not told in the background`() {
        val muted = IncidentTriageEngine.parseSnoozedJson("""["Node-A|Node Disconnected@$later","www.a.example|TLS Certificate Expiry@$later"]""")
        assertTrue(IncidentTriageEngine.isHiddenByUser(offline("node-a"), muted, now))
        assertFalse(IncidentTriageEngine.isHiddenByUser(offline("node-b"), muted, now))
        assertFalse("the snooze is over", IncidentTriageEngine.isHiddenByUser(offline("node-a"), muted, later))
        assertTrue(IncidentTriageEngine.isHiddenByUser(cert("www.a.example", reachable = false), muted, now))
        assertFalse(IncidentTriageEngine.isHiddenByUser(cert("www.b.example", reachable = false), muted, now))
    }

    @Test
    fun `only new alerts are told and the notification goes when none is left`() {
        val both = AlertNotice.of("", listOf(offline("b"), offline("a")))
        assertEquals(2, both.fresh.size)
        assertEquals("nothing is kept while it could not be shown", "", both.toldBefore)

        val oneBack = AlertNotice.of(both.toldNow, listOf(offline("b")))
        assertTrue(oneBack.fresh.isEmpty())
        assertFalse(oneBack.clearsOld)

        val again = AlertNotice.of(oneBack.toldBefore, listOf(offline("a"), offline("b")))
        assertEquals(listOf("a"), again.fresh.map { it.hostname })
        assertEquals("a: Offline · Since before: b: Offline", again.summary)

        val allBack = AlertNotice.of(again.toldNow, emptyList())
        assertTrue(allBack.clearsOld)
        assertEquals("", allBack.toldBefore)
        assertFalse(AlertNotice.of("", emptyList()).clearsOld)
    }

    @Test
    fun `the result of a DNS check goes onto the nodes as they are now`() {
        val before = node("a", dns = "a.example.com", publicIp = "192.0.2.1")
        val checked = before.copy(cloudflareDns = before.cloudflareDns.copy(status = "match"))
        val latest = listOf(before.copy(publicIp = "192.0.2.9"), node("b", dns = "b.example.com"))
        val merged = FleetStateReducer.withDnsResults(latest, listOf(checked, node("removed")))
        assertEquals(listOf("a", "b"), merged.map { it.hostname })
        assertEquals("192.0.2.9", merged[0].publicIp)
        assertEquals("match", merged[0].cloudflareDns.status)
        assertEquals(latest[1], merged[1])
    }

    @Test
    fun `the settings say how often the nodes are checked`() {
        assertEquals("Every 15 min", backgroundCheckText(15, savesBattery = false))
        assertEquals("Every 60 min. About every 6 hours while the screen is off", backgroundCheckText(15, savesBattery = true))
        assertEquals("Every 120 min. About every 6 hours while the screen is off", backgroundCheckText(120, savesBattery = true))
    }

    @Test
    fun `the Tailscale hints name the real cause`() {
        assertTrue("device read access" in peersNoteFor(java.io.IOException("Tailscale GET /devices failed (HTTP 403): no")))
        assertTrue("does not accept" in peersNoteFor(java.io.IOException("Tailscale GET /devices failed (HTTP 401): no")))
        assertEquals("Peers could not be loaded", peersNoteFor(java.net.UnknownHostException("api.tailscale.com")))

        assertTrue(lacksTailscale("tailscale", isVpnActive = true, isOwnVpnOn = true))
        assertTrue(lacksTailscale("tailscale", isVpnActive = false, isOwnVpnOn = false))
        assertFalse(lacksTailscale("tailscale", isVpnActive = true, isOwnVpnOn = false))
        assertFalse(lacksTailscale("dual", isVpnActive = false, isOwnVpnOn = true))
    }
}
