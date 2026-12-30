package com.opsdeck.app.ui

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.opsdeck.app.model.AppContainer
import com.opsdeck.app.model.DefaultMetricsProbeGateway
import com.opsdeck.app.model.DispatcherProvider
import com.opsdeck.app.model.FleetInventoryStore
import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.model.MetricsProbeGateway
import com.opsdeck.app.model.NetworkProbeGateway
import com.opsdeck.app.ui.components.NetworkDiagnosticsViewModel
import com.opsdeck.app.ui.components.TracerouteHop
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.shadows.ShadowLooper

/** What the network check finds and what it keeps of it, without a real network. */
@RunWith(RobolectricTestRunner::class)
class NetworkDiagnosticsViewModelTest {

    private val node = FleetNode(hostname = "edge-1", publicIp = "203.0.113.42", tailscaleIp = "100.64.0.42")
    private val router = TracerouteHop(1, "198.51.100.1", "gw.example", 4)
    private val server = TracerouteHop(2, "203.0.113.42", "edge-1.example", 34, isTarget = true)

    private val directDispatchers = object : DispatcherProvider {
        override val main: CoroutineDispatcher = Dispatchers.Unconfined
        override val io: CoroutineDispatcher = Dispatchers.Unconfined
        override val default: CoroutineDispatcher = Dispatchers.Unconfined
    }

    private fun containerWith(hops: List<TracerouteHop> = emptyList()) = AppContainer(
        applicationContext = ApplicationProvider.getApplicationContext<Application>(),
        fleetInventoryStore = object : FleetInventoryStore {
            override fun loadNodes(context: Context): List<FleetNode> = listOf(node)
            override fun saveCache(context: Context, nodes: List<FleetNode>) = Unit
        },
        networkProbeGateway = object : NetworkProbeGateway {
            override suspend fun probeTcpHandshake(host: String, port: Int, timeoutMs: Int): Triple<Boolean, Long, String> = error("only for the SSH port")
            override suspend fun probePort(ip: String, port: Int, timeoutMs: Int): Triple<Boolean, Long, String> = when (port) {
                22 -> Triple(true, 30L, "OPEN 🟢 (30 ms)")
                25 -> error("socket closed")
                else -> Triple(false, -1L, "TIMEOUT 🟡 (No SYN-ACK)")
            }
            override suspend fun resolveDns(host: String): String = if (host == "edge.example") "203.0.113.42" else host
        },
        metricsProbeGateway = object : MetricsProbeGateway by DefaultMetricsProbeGateway {
            override suspend fun probeTraceroute(targetHost: String): Pair<List<TracerouteHop>, String?> = hops to null
        },
        dispatchers = directDispatchers
    )

    @Test
    fun `a route that reached the server is kept for its node`() {
        val container = containerWith(hops = listOf(router, server))
        val model = NetworkDiagnosticsViewModel(container)
        model.checkPort(node = null, target = " edge.example ", port = 22, onClearBanner = {})
        ShadowLooper.idleMainLooper()

        val state = model.uiState.value
        assertEquals(true, state.tcpOpen)
        assertEquals("203.0.113.42", state.resolved?.ip)
        assertEquals(listOf(router, server), state.hops)
        assertFalse(state.isBusy)
        val saved = container.fleetStore.current().single().networkSpeed
        assertEquals(2 to 34, saved.hopCount to saved.pingMs)
    }

    @Test
    fun `a route that ended on the way changes nothing`() {
        val container = containerWith(hops = listOf(router))
        val model = NetworkDiagnosticsViewModel(container)
        model.checkPort(node, target = node.publicIp, port = 22, onClearBanner = {})
        ShadowLooper.idleMainLooper()

        assertEquals(listOf(router), model.uiState.value.hops)
        assertEquals(node, container.fleetStore.load().single())
    }

    @Test
    fun `a name without an address is not checked`() {
        val model = NetworkDiagnosticsViewModel(containerWith())
        val messages = mutableListOf<String>()
        model.checkPort(node, target = "nowhere.example", port = 22, onClearBanner = {})
        model.scanPorts(node, target = "nowhere.example", onClearBanner = {}, onMessage = { messages += it })
        ShadowLooper.idleMainLooper()

        val state = model.uiState.value
        assertEquals(false, state.tcpOpen)
        assertEquals("DNS resolution failed. Target is unreachable.", state.routeNotice)
        assertEquals(listOf("DNS resolution failed for nowhere.example. Target is unreachable."), messages)
        assertFalse(state.isBusy)
    }

    @Test
    fun `a scan has a result for every port, also when a check breaks`() {
        val model = NetworkDiagnosticsViewModel(containerWith())
        model.scanPorts(node, target = node.publicIp, onClearBanner = {}, onMessage = { throw AssertionError(it) })
        ShadowLooper.idleMainLooper()

        val ports = model.uiState.value.ports
        assertEquals(32, ports.size)
        assertEquals(listOf(22), ports.filter { it.isOpen }.map { it.port })
        assertEquals("CLOSED 🔴 (Error)", ports.first { it.port == 25 }.statusText)

        model.forgetResults(node)
        assertEquals(emptyList<Any>(), model.uiState.value.ports)
        assertNull(model.uiState.value.tcpOpen)
        assertEquals("", model.uiState.value.resolved?.ip)
    }
}
