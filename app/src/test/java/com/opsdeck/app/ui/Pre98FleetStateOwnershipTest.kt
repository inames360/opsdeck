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
import java.io.File

/** 1.0.0-pre.98: fleet state is owned by FleetViewModel; MainScreen only renders it. */
class Pre98FleetStateOwnershipTest {

    private fun node(host: String, probedAt: Long = 0L, ping: Int = -1) = FleetNode(
        hostname = host,
        tailscaleIp = "100.64.0.10",
        resources = NodeResources(probedAtMs = probedAt),
        networkSpeed = NodeNetworkSpeed(pingMs = ping)
    )

    @Test
    fun `single node update with newer probe marks fleet fresh`() {
        val state = FleetUiState(nodes = listOf(node("a.example.net", 100L), node("b.example.net", 100L)), lastFleetRefreshMs = 100L)
        val out = FleetStateReducer.withUpdatedNode(state, node("a.example.net", 200L))
        assertEquals(200L, out.lastFleetRefreshMs)
        assertTrue(out.isLiveRefreshedThisSession)
        assertEquals(200L, out.nodeByHost("A.EXAMPLE.NET")?.resources?.probedAtMs)
    }

    @Test
    fun `failed single node probe never promotes cached data to fresh`() {
        val state = FleetUiState(nodes = listOf(node("a.example.net", 100L)), lastFleetRefreshMs = 100L)
        val out = FleetStateReducer.withUpdatedNode(state, node("a.example.net", 100L))
        assertEquals(100L, out.lastFleetRefreshMs)
        assertFalse(out.isLiveRefreshedThisSession)
    }

    @Test
    fun `update for unknown host leaves the list unchanged`() {
        val state = FleetUiState(nodes = listOf(node("a.example.net")))
        assertEquals(state.nodes, FleetStateReducer.withUpdatedNode(state, node("z.example.net", 5L)).nodes)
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
        assertEquals(12, ok.nodes[0].networkSpeed.pingMs)
        assertEquals(result, ok.liveSpeedResults["a.example.net"])
        assertEquals(1, ok.benchmarkVersion)
        val failed = FleetStateReducer.withBenchmarkResult(state, "a.example.net", result, -1)
        assertNull(failed.livePingMap["a.example.net"])
        assertEquals(-1, failed.nodes[0].networkSpeed.pingMs)
    }

    @Test
    fun `MainScreen renders fleet state instead of owning it`() {
        val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "settings.gradle.kts").exists() }
        val src = File(root, "app/src/main/java/com/opsdeck/app/ui/MainScreen.kt").readText()
        assertTrue(src.contains("fleetViewModel.fleetState.collectAsStateWithLifecycle()"))
        listOf("mutableStateListOf<FleetNode>", "replaceNodesDiff", "updateSingleNodeInState", "mutableStateMapOf").forEach {
            assertFalse("MainScreen must not own fleet state: $it", src.contains(it))
        }
    }
}
