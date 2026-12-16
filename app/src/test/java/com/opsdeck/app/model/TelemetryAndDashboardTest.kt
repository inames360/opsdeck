package com.opsdeck.app.model

import com.opsdeck.app.ui.components.StatusLevel
import com.opsdeck.app.ui.components.compactUptime
import com.opsdeck.app.ui.components.formatAxisValue
import com.opsdeck.app.ui.components.formatBitRate
import com.opsdeck.app.ui.components.formatLastUpdatedText
import com.opsdeck.app.ui.components.healthLevel
import com.opsdeck.app.ui.components.niceAxis
import com.opsdeck.app.ui.components.shouldShowFirstProbeBanner
import com.opsdeck.app.ui.components.splitBannerMessage
import com.opsdeck.app.ui.components.summarizeFleet
import com.opsdeck.app.ui.screens.shouldAutoConnectTerminal
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TelemetryAndDashboardTest {

    @Test
    fun `cpu percent is computed from two proc stat samples with iowait counted as idle`() {
        // user nice system idle iowait irq softirq steal
        val first = "cpu  1000 0 500 8000 500 0 0 0"
        val second = "cpu  1300 0 600 8500 600 0 0 0"
        // total delta 1000, idle delta 600 -> 40% busy
        assertEquals(40.0, FleetDataRepository.cpuPercentBetween(first, second)!!, 0.001)
    }

    @Test
    fun `malformed or zero-interval proc stat samples are rejected`() {
        assertNull(FleetDataRepository.cpuPercentBetween("cpu0 1 2 3 4", "cpu0 1 2 3 4"))
        assertNull(FleetDataRepository.cpuPercentBetween("cpu  1 1 1 1 1", "cpu  1 1 1 1 1"))
        assertNull(FleetDataRepository.cpuPercentBetween(null, "cpu  1 1 1 1"))
    }

    @Test
    fun `temperature accepts millidegrees and whole degrees and rejects nonsense`() {
        assertEquals(45.5, FleetDataRepository.parseTemperatureC("45500")!!, 0.001)
        assertEquals(52.0, FleetDataRepository.parseTemperatureC("52")!!, 0.001)
        assertNull(FleetDataRepository.parseTemperatureC(""))
        assertNull(FleetDataRepository.parseTemperatureC("0"))
    }

    @Test
    fun `derived resource fractions use totals and fall back to load per core`() {
        val res = NodeResources(load = 1.0, cpuCores = 4, memoryAvailableMb = 250, memoryTotalMb = 1000, diskUsedPercent = 84)
        assertEquals(0.25f, res.cpuFraction!!, 0.001f)
        assertEquals(0.75f, res.memoryUsedFraction!!, 0.001f)
        assertEquals(0.84f, res.diskUsedFraction!!, 0.001f)
        assertNull(NodeResources().cpuFraction)
        assertNull(NodeResources().memoryUsedFraction)
    }

    @Test
    fun `metric samples survive the compact csv round trip`() {
        val sample = MetricSample(1_700_000_000_000L, true, 42, 12.5f, 60f, 33f, 123_456L, 7_890L, 47f)
        assertEquals(sample, FleetMetricsHistory.decode(FleetMetricsHistory.encode(sample)))
        assertNull(FleetMetricsHistory.decode("garbage"))
    }

    @Test
    fun `measured cpu above threshold raises a cpu alert and disk and temperature alerts fire`() {
        val node = FleetDataRepository.getInitialNodes().first().copy(
            status = "online",
            resources = NodeResources(cpuPercent = 93.0, diskUsedPercent = 91, temperatureC = 80.0)
        )
        val alerts = FleetHealthMonitor.generateAlerts(listOf(node))
        assertEquals(AlertSeverity.CRITICAL, alerts.first { it.id.startsWith("cpu_") }.severity)
        assertEquals(AlertSeverity.CRITICAL, alerts.first { it.id.startsWith("disk_") }.severity)
        assertEquals(AlertSeverity.WARNING, alerts.first { it.id.startsWith("temp_") }.severity)
    }

    @Test
    fun `node health is offline-critical, worst-of resources when online, unknown when unprobed`() {
        val base = FleetDataRepository.getInitialNodes().first()
        assertEquals(StatusLevel.UNKNOWN, base.healthLevel())
        assertEquals(StatusLevel.CRITICAL, base.copy(status = "offline").healthLevel())
        val healthy = base.copy(
            status = "online",
            networkSpeed = base.networkSpeed.copy(vpnStatus = "SSH Telemetry Verified"),
            resources = NodeResources(cpuPercent = 10.0, memoryAvailableMb = 800, memoryTotalMb = 1000, diskUsedPercent = 40)
        )
        assertEquals(StatusLevel.OK, healthy.healthLevel())
        assertEquals(StatusLevel.WARNING, healthy.copy(resources = healthy.resources.copy(diskUsedPercent = 85)).healthLevel())
    }

    @Test
    fun `fleet summary aggregates only online nodes`() {
        val nodes = FleetDataRepository.getInitialNodes().take(3).mapIndexed { i, n ->
            n.copy(
                status = if (i == 2) "offline" else "online",
                resources = NodeResources(cpuPercent = 20.0 + i * 20, netRxBytesPerSec = 1000L, diskUsedPercent = 50 + i * 10)
            )
        }
        val summary = summarizeFleet(nodes)
        assertEquals(2, summary.online)
        assertEquals(1, summary.offline)
        assertEquals(0.3f, summary.avgCpuFraction!!, 0.001f)
        assertEquals(2000L, summary.rxBytesPerSec)
        assertEquals(0.6f, summary.maxDiskFraction!!, 0.001f)
    }

    @Test
    fun `worst status wins and unknown never masks real data`() {
        assertEquals(StatusLevel.CRITICAL, StatusLevel.worstOf(listOf(StatusLevel.OK, StatusLevel.CRITICAL, StatusLevel.WARNING)))
        assertEquals(StatusLevel.OK, StatusLevel.worstOf(listOf(StatusLevel.UNKNOWN, StatusLevel.OK)))
        assertEquals(StatusLevel.UNKNOWN, StatusLevel.worstOf(emptyList()))
    }

    @Test
    fun `display helpers format compactly`() {
        assertEquals("3w 2d", compactUptime("3 weeks, 2 days, 4 hours"))
        assertEquals("6d", compactUptime("6 days"))
        assertEquals("4:10", compactUptime("4:10"))
        assertEquals("8.0 Mbps", formatBitRate(1_000_000))
        assertEquals("--", formatBitRate(-1))
        assertEquals("Last Updated: never", formatLastUpdatedText(0L, 1_000_000L))
        assertEquals("Last Updated: just now", formatLastUpdatedText(995_000L, 1_000_000L))
        assertEquals("Last Updated: 5 minutes ago", formatLastUpdatedText(700_000L, 1_000_000L))
        assertEquals("SSH Disconnected", SshConnectionManager.PoolSummary(0, 0, 0).statusLabel)
        assertEquals("SSH Connected (2)", SshConnectionManager.PoolSummary(2, 0, 0).statusLabel)
        assertEquals("SSH Reusing Session (2)", SshConnectionManager.PoolSummary(2, 1, 5).statusLabel)
    }

    @Test
    fun `chart axis uses round steps`() {
        // Top of the axis and number of steps: 0/25/50/75/100, 0/50/100/150, 0/2/4/6/8, 0/0.5/1/1.5
        assertEquals(100f to 4, niceAxis(87f))
        assertEquals(150f to 3, niceAxis(108.4f))
        assertEquals(8f to 4, niceAxis(7.3f))
        assertEquals(1.5f to 3, niceAxis(0f))
        assertEquals("150", formatAxisValue(150f))
        assertEquals("1.5", formatAxisValue(1.5f))
        assertEquals("0", formatAxisValue(0f))
    }

    @Test
    fun `long ssh errors become a headline plus one line per address`() {
        val (headline, details) = splitBannerMessage(
            "ERROR: SSH login failed for admin@lima. 100.64.0.8:22: java.net.SocketTimeoutException: Connect timed out; " +
                "100.64.0.8:2022: java.net.SocketTimeoutException: Connect timed out; kilo.example.net:2022: java.net.ConnectException: Connection refused"
        )
        assertEquals("SSH login failed for admin@lima.", headline)
        assertEquals("kilo.example.net:2022: java.net.ConnectException: Connection refused", details?.lines()?.last())
        assertEquals(3, details?.lines()?.size)
        assertEquals("Port scan failed: timeout" to null, splitBannerMessage("ERROR: Port scan failed: timeout"))
    }

    @Test
    fun `terminal tab switch does not auto-connect unless an explicit target node was requested`() {
        assertFalse(shouldAutoConnectTerminal(initialTargetHostname = null, lastAutoConnectedHost = null))
        assertFalse(shouldAutoConnectTerminal(initialTargetHostname = "", lastAutoConnectedHost = null))
        assertTrue(shouldAutoConnectTerminal(initialTargetHostname = "charlie", lastAutoConnectedHost = null))
        assertFalse(shouldAutoConnectTerminal(initialTargetHostname = "charlie", lastAutoConnectedHost = "charlie"))
        assertTrue(shouldAutoConnectTerminal(initialTargetHostname = "golf", lastAutoConnectedHost = "charlie"))
    }

    @Test
    fun `failed refresh preserves cached timestamp and does not mark data as Fresh Data`() {
        val base = FleetDataRepository.getInitialNodes().first()
        val cachedNode = base.copy(
            status = "online",
            resources = NodeResources(probedAtMs = 1_700_000_000_000L)
        )
        // Simulate a failed refresh where probedAtMs did not advance
        val (tsAfterFail, freshAfterFail) = FleetDataRepository.resolveRefreshState(
            previousRefreshMs = 1_700_000_000_000L,
            updatedNodes = listOf(cachedNode),
            wasFreshThisSession = false
        )
        assertEquals(1_700_000_000_000L, tsAfterFail)
        assertFalse(freshAfterFail)

        // Simulate a successful refresh where at least one node recorded a newer probedAtMs
        val refreshedNode = cachedNode.copy(
            resources = cachedNode.resources.copy(probedAtMs = 1_700_000_060_000L)
        )
        val (tsAfterSuccess, freshAfterSuccess) = FleetDataRepository.resolveRefreshState(
            previousRefreshMs = 1_700_000_000_000L,
            updatedNodes = listOf(refreshedNode),
            wasFreshThisSession = false
        )
        assertEquals(1_700_000_060_000L, tsAfterSuccess)
        assertTrue(freshAfterSuccess)
    }

    @Test
    fun `consuming initialTargetNode clears one-tap target so subsequent Terminal tab switches do not auto-connect`() {
        var sshTargetHostname: String? = "charlie"
        var lastAutoConnectedHost: String? = null

        // 1-tap Terminal shortcut on charlie triggers auto-connect once and consumes sshTargetHostname
        assertTrue(shouldAutoConnectTerminal(sshTargetHostname, lastAutoConnectedHost))
        lastAutoConnectedHost = sshTargetHostname
        sshTargetHostname = null // onTargetNodeConsumed()

        // User leaves Terminal tab (composition resets lastAutoConnectedHost) and later taps bottom-bar Terminal tab
        lastAutoConnectedHost = null
        assertFalse(shouldAutoConnectTerminal(sshTargetHostname, lastAutoConnectedHost))

        // Tapping the 1-tap Terminal shortcut on charlie a second time works cleanly
        sshTargetHostname = "charlie"
        assertTrue(shouldAutoConnectTerminal(sshTargetHostname, lastAutoConnectedHost))
    }

    @Test
    fun `resolveSingleNodeRefreshState only marks Fresh Data when single node probe timestamp advances`() {
        // Failed single-node refresh (probedAtMs unchanged) preserves Cached Data
        val (tsAfterFail, freshAfterFail) = FleetDataRepository.resolveSingleNodeRefreshState(
            previousNodeProbedAtMs = 1_700_000_000_000L,
            updatedNodeProbedAtMs = 1_700_000_000_000L,
            previousFleetRefreshMs = 1_699_999_000_000L,
            wasFreshThisSession = false
        )
        assertEquals(1_699_999_000_000L, tsAfterFail)
        assertFalse(freshAfterFail)

        // Successful single-node refresh (probedAtMs advanced) promotes to Fresh Data
        val (tsAfterSuccess, freshAfterSuccess) = FleetDataRepository.resolveSingleNodeRefreshState(
            previousNodeProbedAtMs = 1_700_000_000_000L,
            updatedNodeProbedAtMs = 1_700_000_090_000L,
            previousFleetRefreshMs = 1_700_000_000_000L,
            wasFreshThisSession = false
        )
        assertEquals(1_700_000_090_000L, tsAfterSuccess)
        assertTrue(freshAfterSuccess)
    }

    @Test
    fun `shouldShowFirstProbeBanner is true only when every node is unprobed`() {
        val initialNodes = FleetDataRepository.getInitialNodes()
        assertTrue(shouldShowFirstProbeBanner(initialNodes))
        assertFalse(shouldShowFirstProbeBanner(emptyList()))

        val partiallyProbed = initialNodes.mapIndexed { idx, node ->
            if (idx == 0) node.copy(status = "online") else node
        }
        assertFalse(shouldShowFirstProbeBanner(partiallyProbed))
    }
}
