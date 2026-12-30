package com.opsdeck.app.vpn

import java.util.concurrent.CountDownLatch
import kotlin.concurrent.thread
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The single owner of the VPN state, without a service. */
class TunnelControllerTest {
    private val snapshots = MutableStateFlow(VpnRuntimeSnapshot())
    private val effects = mutableListOf<TunnelEffect>()
    private val controller = TunnelController(snapshots) { effects += it }
    private val order = StartOrder("alpha", requestId = 1)
    private val stop = StopOrder("Disconnected", requestId = 2)

    private fun connecting(name: String = "alpha") = VpnRuntimeSnapshot(state = VpnConnectionState.CONNECTING, activeProfileName = name)
    private fun connected(session: Long, name: String = "alpha") = VpnRuntimeSnapshot(state = VpnConnectionState.CONNECTED, activeProfileName = name, sessionId = session)
    private fun turn() = controller.state.turn

    private fun connect(session: Long, name: String = "alpha") {
        controller.start(order)
        controller.send(TunnelEvent.ServerAccepted(turn()))
        assertTrue(controller.show(connecting(name)))
        assertNotNull(controller.send(TunnelEvent.CoreStarted(turn(), session, isOnline = true)))
        assertTrue(controller.show(connected(session, name)))
    }

    @Test
    fun `late answers of an old session change nothing`() {
        connect(session = 1)
        val old = turn()
        connect(session = 2, name = "beta")
        assertFalse(controller.isLive(1))
        assertFalse(controller.update(1) { it.copy(lastDelayMs = 9L) })
        assertNull(controller.coreStopped(1, order))
        assertNull(controller.changeServer(1, order))
        assertNull(controller.startFailed(old, canRetry = true))
        assertNull(controller.send(TunnelEvent.CoreStarted(old, 1, isOnline = true)))
        assertEquals("beta", snapshots.value.activeProfileName)
        assertTrue(controller.update(2) { it.copy(lastDelayMs = 9L) })
        assertEquals(9L, snapshots.value.lastDelayMs)
        assertEquals("only the two starts did something", 2, effects.size)
    }

    @Test
    fun `what is shown always fits what the VPN does`() {
        connect(session = 1)
        assertFalse("nothing is on the way", controller.show(connecting()))
        controller.stop(stop)
        assertEquals(VpnPhase.STOPPING, snapshots.value.phase)
        assertEquals("the connection is still there", VpnConnectionState.CONNECTED, snapshots.value.state)
        assertFalse("no check writes any more", controller.isLive(1))
        assertFalse("a start that ends now is too late", controller.show(connected(2)))
        controller.send(TunnelEvent.Stopped(turn()))
        assertTrue(controller.show(VpnRuntimeSnapshot(statusMessage = "Disconnected")))
        assertEquals(VpnPhase.USUAL, snapshots.value.phase)
        assertFalse(controller.show(VpnRuntimeSnapshot(state = VpnConnectionState.ERROR)))
    }

    @Test
    fun `waiting for the next try is visible and a stop ends it`() {
        controller.start(order.copy(attempt = VpnStartAttempt(unattended = true)))
        val waiting = turn()
        assertEquals(TunnelEffect.TryAgain(5_000L), controller.startFailed(waiting, canRetry = true))
        controller.show(connecting())
        assertEquals(VpnPhase.WAITING, snapshots.value.phase)
        assertTrue(controller.isOnTheWay)
        controller.stop(stop)
        assertNull("the next try comes too late", controller.send(TunnelEvent.RetryDue(waiting)))
        assertFalse(controller.isCurrent(waiting))
    }

    @Test
    fun `a refused server brings the status of the running connection back`() {
        connect(session = 1)
        controller.start(order.copy(serverId = "beta"))
        controller.send(TunnelEvent.ServerAccepted(turn()))
        controller.show(connecting("beta"))
        controller.start(order.copy(serverId = "broken"))
        assertNotNull(controller.send(TunnelEvent.ServerRefused(turn())))
        assertEquals("alpha" to VpnConnectionState.CONNECTED, snapshots.value.let { it.activeProfileName to it.state })
        assertTrue(controller.isLive(1))
        assertEquals(TunnelEffect.ResumeChecks, effects.last())
    }

    @Test
    fun `after the service ended nothing changes any more`() {
        connect(session = 1)
        val turn = turn()
        controller.close()
        assertFalse(controller.isCurrent(turn))
        assertNull(controller.start(order))
        assertFalse(controller.update(1) { it.copy(lastDelayMs = 9L) })
        assertFalse(controller.show(connected(1)))
        controller.showEnd(VpnRuntimeSnapshot(statusMessage = "Disconnected"))
        assertEquals(VpnConnectionState.DISCONNECTED, snapshots.value.state)
    }

    @Test
    fun `a change of the network stays known until the checks have seen it`() {
        val epoch = controller.networkEpoch
        assertTrue(controller.isOnline)
        controller.onNetwork(TunnelEvent.NetworkLost)
        assertTrue("also without a connection, for the next one", controller.hasUnseenNetworkChange)
        controller.onNetworkChangeSeen()
        connect(session = 1)
        controller.onNetwork(TunnelEvent.NetworkLost)
        assertFalse(controller.isOnline)
        assertTrue(controller.hasUnseenNetworkChange)
        assertEquals(TunnelEffect.CheckNow(isForced = false), effects.last())
        controller.onNetwork(TunnelEvent.NetworkChanged)
        assertTrue(controller.isOnline)
        assertEquals(epoch + 3, controller.networkEpoch)
    }

    @Test
    fun `two starts at the same moment have one winner`() {
        repeat(200) {
            val ready = CountDownLatch(1)
            val wishes = (1..4).map { id -> thread { ready.await(); controller.start(order.copy(serverId = "s$id")) } }
            ready.countDown()
            wishes.forEach { it.join() }
            val winner = effects.last() as TunnelEffect.Connect
            assertTrue(controller.isCurrent(winner.turn))
            assertEquals(1, effects.takeLast(4).count { controller.isCurrent((it as TunnelEffect.Connect).turn) })
        }
    }
}
