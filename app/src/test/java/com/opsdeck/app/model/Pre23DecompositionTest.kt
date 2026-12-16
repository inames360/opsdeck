package com.opsdeck.app.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM unit tests for 1.0.0-pre.23 extractions:
 * [FleetTelemetryMerger] and [SshInteractiveShellController].
 */
class Pre23DecompositionTest {

    private fun node(
        hostname: String,
        publicIp: String = "203.0.113.10",
        tailscaleIp: String = "100.64.0.10",
        status: String = "online",
        probedAtMs: Long = 1_000L,
        cpuPercent: Double = 25.0
    ) = FleetNode(
        hostname = hostname,
        provider = "Vultr",
        region = "Tokyo",
        publicIp = publicIp,
        tailscaleIp = tailscaleIp,
        sshPort = 2222,
        sshUser = "root",
        status = status,
        resources = NodeResources(cpuPercent = cpuPercent, probedAtMs = probedAtMs)
    )

    @Test
    fun fleetTelemetryMerger_resolveRefreshStateAdvancesOnlyOnNewerProbe() {
        val stale = listOf(node("node-tokyo-1", probedAtMs = 1_000L))
        assertEquals(2_000L to false, FleetTelemetryMerger.resolveRefreshState(2_000L, stale, wasFreshThisSession = false))

        val fresh = listOf(node("node-tokyo-1", probedAtMs = 3_000L))
        assertEquals(3_000L to true, FleetTelemetryMerger.resolveRefreshState(2_000L, fresh, wasFreshThisSession = false))

        assertEquals(
            2_000L to false,
            FleetTelemetryMerger.resolveSingleNodeRefreshState(
                previousNodeProbedAtMs = 1_000L,
                updatedNodeProbedAtMs = 1_000L,
                previousFleetRefreshMs = 2_000L,
                wasFreshThisSession = false
            )
        )
        assertEquals(
            2_500L to true,
            FleetTelemetryMerger.resolveSingleNodeRefreshState(
                previousNodeProbedAtMs = 1_000L,
                updatedNodeProbedAtMs = 2_500L,
                previousFleetRefreshMs = 2_000L,
                wasFreshThisSession = false
            )
        )
    }

    @Test
    fun fleetTelemetryMerger_overlayCustomConfigPreservesTelemetryWhileApplyingUserEdits() {
        val cached = node("node-tokyo-1", publicIp = "203.0.113.20", cpuPercent = 42.0, probedAtMs = 9_000L)
        val custom = node("node-tokyo-1", publicIp = "203.0.113.21", status = "unprobed", cpuPercent = 0.0, probedAtMs = 0L)
            .copy(notes = "edited", sshPort = 2022)

        val merged = FleetTelemetryMerger.overlayCustomConfig(cached, custom)
        assertEquals("203.0.113.21", merged.publicIp)
        assertEquals(2022, merged.sshPort)
        assertEquals("edited", merged.notes)
        assertEquals(42.0, merged.resources.cpuPercent, 0.01)
        assertEquals(9_000L, merged.resources.probedAtMs)
    }

    @Test
    fun fleetTelemetryMerger_mergeTelemetrySkipsReIpNodesAndAppliesMatchingNodes() {
        val latest = listOf(
            node("node-tokyo-1", publicIp = "203.0.113.10", cpuPercent = 10.0),
            node("node-north-1", publicIp = "198.51.100.99", cpuPercent = 5.0) // Re-IP'd while probe ran
        )
        val refreshed = listOf(
            node("node-tokyo-1", publicIp = "203.0.113.10", cpuPercent = 77.0, probedAtMs = 5_000L),
            node("node-north-1", publicIp = "198.51.100.1", cpuPercent = 88.0, probedAtMs = 5_000L),
            node("deleted-node", publicIp = "192.0.2.1")
        )

        val merged = FleetTelemetryMerger.mergeTelemetry(latest, refreshed)
        assertEquals(2, merged.size)
        assertEquals(77.0, merged[0].resources.cpuPercent, 0.01)
        // Re-IP'd node keeps latest untouched instead of applying stale-IP telemetry
        assertEquals("198.51.100.99", merged[1].publicIp)
        assertEquals(5.0, merged[1].resources.cpuPercent, 0.01)
    }

    @Test
    fun fleetTelemetryMerger_sanitizeDecodedNodeDropsBlankHostAndClampsPort() {
        assertNull(FleetTelemetryMerger.sanitizeDecodedNode(null))
        assertNull(FleetTelemetryMerger.sanitizeDecodedNode(node("   ")))
        val repaired = FleetTelemetryMerger.sanitizeDecodedNode(node("node-tokyo-1").copy(sshPort = 99999))
        assertTrue(repaired != null && repaired.sshPort in 1..65535)
    }

    @Test
    fun sshInteractiveShellController_clampsPtySizeAndComputesBackoff() {
        assertEquals(40 to 12, SshInteractiveShellController.clampPtySize(10, 4))
        assertEquals(240 to 80, SshInteractiveShellController.clampPtySize(500, 200))
        assertEquals(120 to 40, SshInteractiveShellController.clampPtySize(120, 40))

        assertEquals(300L, SshInteractiveShellController.reconnectBackoffMs(1, "transport_handoff(wifi->5g)"))
        assertEquals(1_000L, SshInteractiveShellController.reconnectBackoffMs(1, "heartbeat_timeout"))
        assertEquals(2_000L, SshInteractiveShellController.reconnectBackoffMs(2, "heartbeat_timeout"))
        assertEquals(3_000L, SshInteractiveShellController.reconnectBackoffMs(3, "heartbeat_timeout"))
        assertEquals(5_000L, SshInteractiveShellController.reconnectBackoffMs(4, "heartbeat_timeout"))
        assertFalse(SshInteractiveShellController.reconnectBackoffMs(1, "network_route_changed") >= 1_000L)
    }
}
