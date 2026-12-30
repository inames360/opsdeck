package com.opsdeck.app.ui

import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.model.NodeBenchmarkResult
import com.opsdeck.app.model.NodeNetworkSpeed
import com.opsdeck.app.model.NodeResources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.0.0-pre.98: fleet state is owned by FleetViewModel; MainScreen only renders it. */
class Pre98FleetStateOwnershipTest {

    private fun node(host: String, probedAt: Long = 0L, ping: Int = -1) = FleetNode(
        hostname = host,
        tailscaleIp = "100.64.0.10",
        resources = NodeResources(probedAtMs = probedAt),
        networkSpeed = NodeNetworkSpeed(pingMs = ping)
    )

    @Test
    fun `only new numbers of this session make the fleet fresh`() {
        val nodes = listOf(node("a.example.net", 100L), node("b.example.net", 200L))
        val state = FleetUiState(nodes = nodes, lastFleetRefreshMs = 100L)
        val background = FleetStateReducer.withNodes(state, nodes)
        assertEquals(200L to false, background.lastFleetRefreshMs to background.isLiveRefreshedThisSession)
        val live = FleetStateReducer.withNodes(state, nodes, isLive = true)
        assertEquals(200L to true, live.lastFleetRefreshMs to live.isLiveRefreshedThisSession)
        val later = FleetStateReducer.withNodes(live, listOf(node("a.example.net", 100L)))
        assertEquals("the newest node went away", 200L to true, later.lastFleetRefreshMs to later.isLiveRefreshedThisSession)
    }

    @Test
    fun `upsert adds new host on top and replaces existing in place`() {
        val nodes = listOf(node("a.example.net"), node("b.example.net"))
        assertEquals("c.example.net", FleetStateReducer.withUpsertedNode(nodes, node("c.example.net")).first().hostname)
        val replaced = FleetStateReducer.withUpsertedNode(nodes, node("B.example.net", ping = 9))
        assertEquals(2, replaced.size)
        assertEquals(9, replaced[1].networkSpeed.pingMs)
    }

    @Test
    fun `rename onto an existing host drops the old entry`() {
        val nodes = listOf(node("a.example.net"), node("b.example.net"))
        val out = FleetStateReducer.withRenamedNode(nodes, nodes[0], node("b.example.net", ping = 7))
        assertEquals(listOf("b.example.net"), out.map { it.hostname })
        assertEquals(7, out[0].networkSpeed.pingMs)
        val simple = FleetStateReducer.withRenamedNode(nodes, nodes[0], node("c.example.net"))
        assertEquals(listOf("c.example.net", "b.example.net"), simple.map { it.hostname })
    }

    @Test
    fun `benchmark result updates ping map and bumps version`() {
        val result = NodeBenchmarkResult(appToServerMbps = 10.0, serverToAppMbps = 20.0, errors = emptyList())
        val state = FleetUiState(nodes = listOf(node("a.example.net")), livePingMap = mapOf("a.example.net" to 50))
        val ok = FleetStateReducer.withBenchmarkResult(state, "a.example.net", result, 12)
        assertEquals(12, ok.livePingMap["a.example.net"])
        assertEquals(result, ok.liveSpeedResults["a.example.net"])
        assertEquals(1, ok.benchmarkVersion)
        val failed = FleetStateReducer.withBenchmarkResult(state, "a.example.net", result, -1)
        assertNull(failed.livePingMap["a.example.net"])
    }
}
