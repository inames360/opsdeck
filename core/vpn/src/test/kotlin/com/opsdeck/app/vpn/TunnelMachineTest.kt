package com.opsdeck.app.vpn

import com.opsdeck.app.vpn.TunnelState.ChangingServer
import com.opsdeck.app.vpn.TunnelState.Failed
import com.opsdeck.app.vpn.TunnelState.Off
import com.opsdeck.app.vpn.TunnelState.Running
import com.opsdeck.app.vpn.TunnelState.Starting
import com.opsdeck.app.vpn.TunnelState.Stopping
import com.opsdeck.app.vpn.TunnelState.Waiting
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TunnelMachineTest {

    private val byUser = StartOrder("alpha", requestId = 1)
    private val toBeta = StartOrder("beta", requestId = 2, previousServerId = "alpha")
    private val unattended = StartOrder(null, requestId = 1, attempt = VpnStartAttempt(unattended = true))
    private val stop = StopOrder("Disconnected", requestId = 3)
    private val connection = Running(turn = 4, session = 7)

    /** Each state in turn 5, the connection before in turn 4. */
    private val states: Map<String, TunnelState> = linkedMapOf(
        "off" to Off(5),
        "starting" to Starting(5, byUser),
        "running" to Running(5, session = 7),
        "changing" to ChangingServer(5, byUser, from = connection),
        "announced" to ChangingServer(5, byUser, from = connection, isAnnounced = true),
        "replaced" to ChangingServer(5, byUser, from = null, isAnnounced = true),
        "waiting" to Waiting(5, unattended, waitMs = 5_000L),
        "stopping" to Stopping(5),
        "failed" to Failed(5)
    )

    private fun nameOf(state: TunnelState?): String = when (state) {
        null -> "-"
        is Off -> "off"
        is Starting -> "starting"
        is Running -> if (state.isOnline) "running" else "offline"
        is ChangingServer -> when {
            state.from == null -> "replaced"
            state.from?.isOnline == false -> "changing offline"
            state.isAnnounced -> "announced"
            else -> "changing"
        }
        is Waiting -> "waiting"
        is Stopping -> "stopping"
        is Failed -> "failed"
    }

    /** What follows in each state: "-" = the event changes nothing. */
    private val table: List<Pair<TunnelEvent, Map<String, String>>> = listOf(
        TunnelEvent.StartAsked(6, byUser) to row("starting", "running" to "changing", "changing" to "changing", "announced" to "announced"),
        TunnelEvent.StopAsked(6, stop) to row("stopping"),
        TunnelEvent.Revoked(6, stop) to row("stopping"),
        TunnelEvent.ServerChangeAsked(6, 7, toBeta) to row("-", "running" to "changing"),
        TunnelEvent.CoreStopped(6, 7, unattended) to row("-", "running" to "starting"),
        TunnelEvent.CoreStopped(6, 7, order = null) to row("-", "running" to "failed"),
        TunnelEvent.ServerAccepted(5) to row("-", "starting" to "starting", "changing" to "announced", "announced" to "announced", "replaced" to "replaced"),
        TunnelEvent.ServerRefused(5) to row("-", "changing" to "running", "announced" to "running"),
        TunnelEvent.ServerMoved(5, 8) to row("-", "changing" to "running", "announced" to "running"),
        TunnelEvent.OldCoreEnded(5) to row("-", "starting" to "starting", "changing" to "replaced", "announced" to "replaced", "replaced" to "replaced"),
        TunnelEvent.CoreStarted(5, 8, isOnline = true) to row("-", "starting" to "running", "changing" to "running", "announced" to "running", "replaced" to "running"),
        TunnelEvent.CoreStarted(5, 8, isOnline = false) to row("-", "starting" to "offline", "changing" to "offline", "announced" to "offline", "replaced" to "offline"),
        TunnelEvent.StartFailed(5, canRetry = true) to row("-", "starting" to "failed", "changing" to "failed", "announced" to "failed", "replaced" to "failed", "waiting" to "waiting"),
        TunnelEvent.StartFailed(5, canRetry = false) to row("-", "starting" to "failed", "changing" to "failed", "announced" to "failed", "replaced" to "failed", "waiting" to "failed"),
        TunnelEvent.RetryDue(5) to row("-", "waiting" to "starting"),
        TunnelEvent.Stopped(5) to row("-", "stopping" to "off"),
        TunnelEvent.WorkBroke(5) to row("failed"),
        TunnelEvent.CheckFailed(7) to row("-", "running" to "running"),
        TunnelEvent.NetworkLost to row("-", "running" to "offline", "changing" to "changing offline", "announced" to "changing offline"),
        TunnelEvent.NetworkChanged to row("-", "running" to "running", "changing" to "changing", "announced" to "announced")
    )

    private fun row(others: String, vararg exceptions: Pair<String, String>): Map<String, String> =
        states.keys.associateWith { others } + exceptions

    @Test
    fun `a move in the running core gives the connection a new number and keeps what is known about the network`() {
        val offline = ChangingServer(5, toBeta, from = connection.copy(isOnline = false))
        assertEquals(TunnelStep(Running(5, session = 8, isOnline = false)), TunnelMachine.next(offline, TunnelEvent.ServerMoved(5, 8)))
        assertNull("a newer wish came in", TunnelMachine.next(offline.copy(turn = 6), TunnelEvent.ServerMoved(5, 8)))
        assertNull("the core has ended", TunnelMachine.next(offline.copy(from = null), TunnelEvent.ServerMoved(5, 8)))
    }

    @Test
    fun `every event in every state`() {
        for ((event, expected) in table) for ((name, state) in states) {
            assertEquals("$event while $name", expected.getValue(name), nameOf(TunnelMachine.next(state, event)?.state))
        }
        assertEquals("every kind of event has a row", TunnelEvent::class.java.permittedKinds(), table.map { it.first.javaClass }.toSet())
    }

    /** The events that are declared in the interface. */
    private fun Class<TunnelEvent>.permittedKinds(): Set<Class<*>> = declaredClasses.filter { TunnelEvent::class.java.isAssignableFrom(it) }.toSet()

    @Test
    fun `answers of older work change nothing`() {
        val late = listOf(
            TunnelEvent.ServerAccepted(3), TunnelEvent.ServerRefused(3), TunnelEvent.OldCoreEnded(3), TunnelEvent.CoreStarted(3, 9, isOnline = true),
            TunnelEvent.StartFailed(3, canRetry = true), TunnelEvent.RetryDue(3), TunnelEvent.Stopped(3), TunnelEvent.WorkBroke(3),
            // An older connection
            TunnelEvent.ServerChangeAsked(6, 1, toBeta), TunnelEvent.CoreStopped(6, 1, unattended), TunnelEvent.CoreStopped(6, 1, null), TunnelEvent.CheckFailed(1)
        )
        for (event in late) for ((name, state) in states) assertNull("$event while $name", TunnelMachine.next(state, event))
    }

    /** Sends [events] one after the other; one that changes nothing must not be among them. */
    private fun run(vararg events: TunnelEvent, from: TunnelState = Off()): Pair<TunnelState, List<TunnelEffect>> {
        var state = from
        val effects = mutableListOf<TunnelEffect>()
        events.forEach { event ->
            val step = checkNotNull(TunnelMachine.next(state, event)) { "$event while $state" }
            state = step.state
            effects += step.effects
        }
        return state to effects
    }

    @Test
    fun `a start and a stop`() {
        val (running, effects) = run(
            TunnelEvent.StartAsked(1, byUser), TunnelEvent.ServerAccepted(1), TunnelEvent.OldCoreEnded(1), TunnelEvent.CoreStarted(1, 1, isOnline = true)
        )
        assertEquals(Running(1, session = 1), running)
        assertEquals(listOf(TunnelEffect.Connect(1, byUser)), effects)
        val (off, ending) = run(TunnelEvent.StopAsked(2, stop), TunnelEvent.Stopped(2), from = running)
        assertEquals(Off(2), off)
        assertEquals(listOf(TunnelEffect.EndConnection(2, stop)), ending)
    }

    @Test
    fun `the old connection stays when the new server cannot be used`() {
        val before = Running(1, session = 1)
        val changing = run(TunnelEvent.StartAsked(2, toBeta), from = before).first
        assertTrue("it still carries the traffic and is checked", changing.isLive(1))
        val (state, effects) = run(TunnelEvent.ServerRefused(2), from = changing)
        assertEquals(Running(2, session = 1), state)
        assertEquals(listOf(TunnelEffect.ResumeChecks), effects)
        // Also when another start had taken the status over already
        val twice = run(TunnelEvent.ServerAccepted(2), TunnelEvent.StartAsked(3, toBeta), from = changing).first
        assertFalse(twice.isLive(1))
        assertEquals(1L, twice.connection?.session)
        assertTrue(run(TunnelEvent.ServerRefused(3), from = twice).first.isLive(1))
    }

    @Test
    fun `a network that goes away during a change of server is known to the connection that stays`() {
        val changing = run(TunnelEvent.StartAsked(2, toBeta), from = Running(1, session = 1)).first
        val (offline, effects) = run(TunnelEvent.NetworkLost, from = changing)
        assertEquals(TunnelEffect.CheckNow(isForced = false), effects.single())
        assertEquals(Running(2, session = 1, isOnline = false), run(TunnelEvent.ServerRefused(2), from = offline).first)
        assertEquals(
            "the new one looks for itself", Running(2, session = 2, isOnline = false),
            run(TunnelEvent.OldCoreEnded(2), TunnelEvent.CoreStarted(2, 2, isOnline = false), from = offline).first
        )
    }

    @Test
    fun `an unattended start is tried again a few times`() {
        var state = run(TunnelEvent.StartAsked(1, unattended)).first
        TunnelMachine.RETRY_DELAYS_MS.forEachIndexed { i, waitMs ->
            val failed = checkNotNull(TunnelMachine.next(state, TunnelEvent.StartFailed(1, canRetry = true)))
            assertEquals(listOf(TunnelEffect.TryAgain(waitMs)), failed.effects)
            assertEquals(i + 1, (failed.state as Waiting).order.attempt.number)
            state = run(TunnelEvent.RetryDue(1), from = failed.state).first
        }
        assertEquals(Failed(1) to listOf(TunnelEffect.GiveUp), run(TunnelEvent.StartFailed(1, canRetry = true), from = state))
    }

    @Test
    fun `without the permission of Android nothing is tried again`() {
        listOf(byUser, unattended, toBeta).forEach { order ->
            val (state, effects) = run(TunnelEvent.StartAsked(1, order), TunnelEvent.StartFailed(1, canRetry = false))
            assertEquals(Failed(1), state)
            assertEquals(TunnelEffect.GiveUp, effects.last())
        }
    }

    @Test
    fun `a chosen server that does not start brings the one before back`() {
        val (state, effects) = run(TunnelEvent.StartAsked(1, toBeta), TunnelEvent.StartFailed(1, canRetry = true))
        assertEquals(TunnelEffect.GoBack, effects.last())
        assertEquals("alpha", (state as ChangingServer).order.serverId)
        assertEquals("and only once", Failed(1), run(TunnelEvent.StartFailed(1, canRetry = true), from = state).first)
    }

    @Test
    fun `an automatic change of server that failed connects the one before at the next try`() {
        val order = StartOrder("beta", 1, honorsSwitchRule = false, isAutomatic = true, switchReason = "faster", previousServerId = "alpha")
        assertTrue(order.attempt.unattended)
        val next = (run(TunnelEvent.StartAsked(1, order), TunnelEvent.StartFailed(1, canRetry = true)).first as Waiting).order
        assertEquals("alpha", next.serverId)
        assertEquals("", next.switchReason)
        assertNull(next.previousServerId)
        assertEquals("the same server again keeps its reason", "faster", order.copy(previousServerId = null).nextTry().switchReason)
    }

    @Test
    fun `two recoveries at once are one`() {
        val (state, _) = run(TunnelEvent.CoreStopped(2, 1, unattended), from = Running(1, session = 1))
        assertNull(TunnelMachine.next(state, TunnelEvent.ServerChangeAsked(3, 1, unattended)))
        assertNull(TunnelMachine.next(state, TunnelEvent.CoreStopped(3, 1, unattended)))
    }
}
