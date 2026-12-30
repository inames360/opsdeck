package com.opsdeck.app.model

import com.opsdeck.app.ui.vpn.withoutTraffic
import com.opsdeck.app.vpn.ProxyUriCodec
import com.opsdeck.app.vpn.VpnConnectionState
import com.opsdeck.app.vpn.VpnRuntimeSnapshot
import java.util.Collections
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** The app shows what it knows at once, and does not do the same work twice. */
class SpeedWorkTest {

    private fun node(name: String, status: String = "online") = FleetNode(hostname = name, status = status)

    @Test
    fun `a page without speed numbers hears nothing of a new speed`() = runBlocking {
        val connected = VpnRuntimeSnapshot(state = VpnConnectionState.CONNECTED)
        val seen = flowOf(
            connected, connected.copy(proxyRxBytesPerSec = 10L), connected.copy(proxyRxBytesPerSec = 900L, proxyTotalRxBytes = 5_000L),
            connected.copy(state = VpnConnectionState.DISCONNECTED, directTxBytesPerSec = 3L)
        ).withoutTraffic().toList()
        assertEquals(listOf(VpnConnectionState.CONNECTED, VpnConnectionState.DISCONNECTED), seen.map { it.state })
    }

    @Test
    fun `quick servers are shown while a slow one is still being checked`() = runBlocking {
        val slow = CompletableDeferred<Unit>()
        val quickOnesShown = CompletableDeferred<Unit>()
        val shown = Collections.synchronizedList(mutableListOf<String>())
        val nodes = listOf(node("slow"), node("a"), node("b"))
        val all = async {
            FleetDataRepository.checkAll(nodes, isConnected = { false }, onChecked = {
                shown += it.hostname
                if (shown.containsAll(listOf("a", "b"))) quickOnesShown.complete(Unit)
            }) { if (it.hostname == "slow") slow.await(); it }
        }
        withTimeout(10_000L) { quickOnesShown.await() }
        assertTrue("slow" !in shown)
        slow.complete(Unit)
        assertEquals("in the order of the list", listOf("slow", "a", "b"), withTimeout(10_000L) { all.await() }.map { it.hostname })
        assertEquals("slow", shown.last())
    }

    @Test
    fun `open sessions are checked first and servers that were gone last`() = runBlocking {
        val started = Collections.synchronizedList(mutableListOf<String>())
        val go = CompletableDeferred<Unit>()
        val nodes = List(8) { node("gone$it", "offline") } + List(4) { node("on$it") } + List(4) { node("open$it") }
        val all = async {
            FleetDataRepository.checkAll(nodes, isConnected = { it.hostname.startsWith("open") }, onChecked = {}) {
                started += it.hostname
                if (started.size >= 8) go.complete(Unit)
                go.await()
                it
            }
        }
        withTimeout(10_000L) { go.await() }
        val first = started.take(8)
        assertTrue(first.toString(), first.none { it.startsWith("gone") })
        assertEquals(16, withTimeout(10_000L) { all.await() }.size)
    }

    @Test
    fun `a server that seems gone is only shown after its second try`() = runBlocking {
        val shown = Collections.synchronizedList(mutableListOf<String>())
        var tries = 0
        val result = FleetDataRepository.checkAll(listOf(node("a")), isConnected = { false }, onChecked = { shown += it.status }, waitMs = 0L) {
            tries++
            if (tries == 1) it.copy(status = "offline") else it.copy(status = "online")
        }
        assertEquals(listOf("online"), shown)
        assertEquals("online", result.single().status)
        assertEquals(2, tries)
    }

    @Test
    fun `the same link is read once`() {
        val link = "vless://11111111-2222-3333-4444-555555555555@speed.example.net:443?security=tls&type=ws&sni=speed.example.net#S"
        val first = ProxyUriCodec.parseProxyUri(link)
        assertEquals("speed.example.net", first?.address)
        assertSame(first, ProxyUriCodec.parseProxyUri(link))
        repeat(600) { ProxyUriCodec.parseProxyUri(link.replace("#S", "#$it")) }
        assertEquals("old ones leave the memory, and are read again", first, ProxyUriCodec.parseProxyUri(link))
    }
}
