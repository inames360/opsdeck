package com.opsdeck.app.model

import com.opsdeck.app.ops.AlertSeverity
import com.opsdeck.app.ui.components.StatusLevel
import com.opsdeck.app.ui.components.healthLevel
import com.opsdeck.app.ui.components.isDown
import com.opsdeck.app.ui.components.problemLabels
import com.opsdeck.app.work.AlertNotice
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** An alert has to mean that something is wrong with the server. */
class HonestAlertsTest {

    private val minute = 60_000L
    private val now = 1_800_000_000_000L

    private fun sample(minutesAgo: Int, disk: Float = -1f, mem: Float = -1f) =
        MetricSample(now - minutesAgo * minute, true, -1, -1f, mem, disk, -1L, -1L, -1f)

    private fun node(name: String, status: String = "online") = FleetNode(hostname = name, status = status, tailscaleIp = "100.64.0.1")

    // ---- Trends

    @Test
    fun `one step of a rounded percent is never growth`() {
        for (every in listOf(5, 15, 30, 60)) for (count in 2..100) for (stepAt in 1 until minOf(count, 12)) {
            val samples = (0 until count).map { i -> sample((count - 1 - i) * every, disk = if (i >= count - stepAt) 86f else 85f) }
            assertNull("every $every min, $count samples, step $stepAt", UsageTrend.of(samples, Metric.DISK).hoursUntilFull)
        }
    }

    @Test
    fun `a disk that fills up is reported however often the node is checked`() {
        for (every in listOf(5, 15, 30, 60)) {
            // 5% per hour, reported in whole percents
            val samples = (180 / every downTo 0).map { sample(it * every, disk = (90 - it * every * 5 / 60).toFloat()) }
            val trend = UsageTrend.of(samples, Metric.DISK)
            assertNotNull("every $every min", trend.hoursUntilFull)
            assertEquals("every $every min", 2.0, trend.hoursUntilFull!!, 0.5)
        }
    }

    @Test
    fun `slow growth over a day counts too`() {
        val samples = (24 downTo 0).map { sample(it * 60, disk = (80 - it / 3).toFloat()) }
        val trend = UsageTrend.of(samples, Metric.DISK)
        assertEquals("a third of a percent per hour", 1.0 / 3, trend.perHour, 0.05)
        assertEquals(60.0, trend.hoursUntilFull!!, 10.0)
    }

    @Test
    fun `a cleaned disk has no forecast`() {
        val trend = UsageTrend.of((10 downTo 0).map { sample(it * 60, disk = if (it > 2) 90f else 60f) }, Metric.DISK)
        assertNull(trend.hoursUntilFull)
        assertTrue(trend.perHour <= 0.0)
        assertNull(UsageTrend.of(emptyList(), Metric.DISK).hoursUntilFull)
    }

    // ---- Old numbers

    @Test
    fun `numbers from before the last sample are not stored again`() {
        assertTrue(FleetMetricsHistory.hasNewValues(probedAtMs = now - 1_000, lastSampleMs = now - minute, nowMs = now))
        assertFalse("the login was refused since", FleetMetricsHistory.hasNewValues(now - 2 * minute, now - minute, now))
        assertTrue("the clock went back", FleetMetricsHistory.hasNewValues(now - 1_000, now + 60 * minute, now))
        assertFalse("and the numbers are old", FleetMetricsHistory.hasNewValues(now - 60 * minute, now + 60 * minute, now))
    }

    @Test
    fun `a node that is gone has one alert and not one for each old number`() {
        val full = node("a").copy(resources = NodeResources(cpuPercent = 99.0, diskUsedPercent = 95, failedServicesCount = 2, failedSshLogins = 500))
        assertEquals(4, FleetHealthMonitor.generateAlerts(listOf(full)).count { !it.id.startsWith("dns_") })
        val gone = FleetHealthMonitor.generateAlerts(listOf(full.copy(status = "offline"))).filterNot { it.id.startsWith("dns_") }
        assertEquals(listOf("offline_a"), gone.map { it.id })
    }

    // ---- Outages

    @Test
    fun `a node is down only when the second try fails too`() = runTest {
        val before = listOf(node("ok"), node("blip"), node("dead"), node("old", "offline"))
        val after = listOf(node("ok"), node("blip", "offline"), node("dead", "offline"), node("old", "offline"))
        val tried = mutableListOf<String>()
        val result = OutagePolicy.withSecondTry(before, after) {
            tried += it.hostname
            if (it.hostname == "blip") it.copy(status = "online") else it
        }
        assertEquals("only the ones that were fine before", listOf("blip", "dead"), tried.sorted())
        assertEquals(listOf("online", "online", "offline", "offline"), result.map { it.status })
        assertEquals(OutagePolicy.SECOND_TRY_AFTER_MS, testScheduler.currentTime)
    }

    @Test
    fun `no second try when nothing was lost`() = runTest {
        val nodes = listOf(node("a"), node("b", "offline"))
        assertEquals(nodes, OutagePolicy.withSecondTry(nodes, nodes) { error("not needed") })
        assertEquals(0L, testScheduler.currentTime)
    }

    @Test
    fun `without Tailscale a node behind it is out of reach and raises no alarm`() {
        assertTrue(OutagePolicy.isOutOfReach(listOf("100.64.0.1"), "100.64.0.1", hasTailscale = false))
        assertFalse("Tailscale is on, so it is the node", OutagePolicy.isOutOfReach(listOf("100.64.0.1"), "100.64.0.1", hasTailscale = true))
        assertFalse("there is a public way", OutagePolicy.isOutOfReach(listOf("100.64.0.1", "198.51.100.1"), "100.64.0.1", hasTailscale = false))
        val far = node("far", OutagePolicy.OUT_OF_REACH)
        assertTrue(FleetHealthMonitor.generateAlerts(listOf(far)).none { it.id.startsWith("offline_") })
        assertEquals(StatusLevel.UNKNOWN, far.healthLevel())
        assertTrue(far.problemLabels().isEmpty())
        assertFalse(far.isDown)
        assertTrue(node("dead", "offline").isDown)
    }

    @Test
    fun `when every node is gone the message says so once`() {
        val nodes = listOf(node("a", "offline"), node("b", "offline"))
        val alerts = FleetHealthMonitor.generateAlerts(nodes).filter { it.severity == AlertSeverity.CRITICAL }
        val text = AlertNotice.allGone(nodes, AlertNotice.of("", alerts)).orEmpty()
        assertTrue(text, text.startsWith("None of your 2 nodes"))
        assertNull("told before", AlertNotice.allGone(nodes, AlertNotice.of("offline_a,offline_b", alerts)))
        assertNull("one is fine", AlertNotice.allGone(nodes + node("c"), AlertNotice.of("", alerts)))
    }

    @Test
    fun `a website that worked before gets a second try`() = runTest {
        fun cert(domain: String, reachable: Boolean) = SslCertificateInfo(domain, "CA", 0L, 0L, 50L, isReachable = reachable)
        val result = AiGatewayProbeEngine.secondTryForLost(
            checked = listOf(cert("a.example", false), cert("never.example", false), cert("ok.example", true)),
            known = listOf(cert("A.example", true), cert("never.example", false)),
            fetch = { cert(it, true) }
        )
        assertEquals(listOf(true, false, true), result.map { it.isReachable })
    }
}
