package com.opsdeck.app.vpn

import com.opsdeck.app.model.SafeLog
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

/**
 * The only one that changes what the VPN does and what is shown about it. It takes the events one by one, asks
 * [TunnelMachine] what follows, and hands the effects on. The service, the tile, the widget, the notification and the
 * pages read [snapshots].
 *
 * Work asks one question before it changes something: [isCurrent] for a start or a stop, [isLive] for what runs beside
 * a connection.
 */
internal class TunnelController(
    private val snapshots: MutableStateFlow<VpnRuntimeSnapshot>,
    private val onShown: (VpnRuntimeSnapshot) -> Unit = {},
    /** Called while the events are locked, so it must only start the work and not wait for it. */
    private val carryOut: (TunnelEffect) -> Unit
) {
    /** Also held by the jobs, so that nothing new begins between an event and the work for it. */
    val lock = Any()

    @Volatile
    var state: TunnelState = TunnelState.Off()
        private set

    /** The service has ended. Nothing changes any more. */
    @Volatile
    var isClosed = false
        private set

    /** What was shown last about the connection of [TunnelState.connection]. */
    @Volatile
    var lastConnected: VpnRuntimeSnapshot? = null
        private set

    private val networkChanges = AtomicLong(0L)

    @Volatile
    private var seenNetworkChanges = 0L

    // Events

    fun start(order: StartOrder) = send(TunnelEvent.StartAsked(newTurn(), order))

    fun stop(order: StopOrder) = send(TunnelEvent.StopAsked(newTurn(), order))

    fun revoked(order: StopOrder) = send(TunnelEvent.Revoked(newTurn(), order))

    fun changeServer(session: Long, order: StartOrder) = send(TunnelEvent.ServerChangeAsked(newTurn(), session, order))

    fun coreStopped(session: Long, order: StartOrder?) = send(TunnelEvent.CoreStopped(newTurn(), session, order))

    /** What follows the failed start of [turn]; null when newer work took over. */
    fun startFailed(turn: Long, canRetry: Boolean): TunnelEffect.AfterFailedStart? =
        send(TunnelEvent.StartFailed(turn, canRetry))?.effects?.filterIsInstance<TunnelEffect.AfterFailedStart>()?.firstOrNull()

    /** Returns null when [event] changes nothing, because it is late. */
    fun send(event: TunnelEvent): TunnelStep? = synchronized(lock) {
        val step = if (isClosed) null else TunnelMachine.next(state, event)
        if (step == null) {
            SafeLog.d(TAG, "${event.javaClass.simpleName} changes nothing (${state.javaClass.simpleName})")
            return null
        }
        state = step.state
        showConnectionAgain()
        showPhase()
        step.effects.forEach(carryOut)
        step
    }

    /** The service ends: whatever still runs is late from now on. */
    fun close() = synchronized(lock) {
        isClosed = true
        state = TunnelState.Off()
    }

    // Questions

    /** True while [turn] is the latest wish and the service lives. */
    fun isCurrent(turn: Long): Boolean = !isClosed && state.turn == turn

    fun isLive(session: Long): Boolean = !isClosed && state.isLive(session) && VpnHealthPolicy.isSameLiveSession(snapshots.value, session)

    val isOnTheWay: Boolean get() = state.isOnTheWay

    // The network below the VPN

    val isOnline: Boolean get() = state.connection?.isOnline ?: true

    /** Another value after each change: what a test found out before is about another network. */
    val networkEpoch: Long get() = networkChanges.get()

    /** True from a change until the checks took it up. It outlives a connection, because the next one has to look too. */
    val hasUnseenNetworkChange: Boolean get() = networkChanges.get() != seenNetworkChanges

    fun onNetworkChangeSeen() {
        seenNetworkChanges = networkChanges.get()
    }

    fun onNetwork(event: TunnelEvent) {
        networkChanges.incrementAndGet()
        send(event)
    }

    // What is shown

    /** Shows [snapshot] if it is about what the VPN does now; the last words of older work are dropped. */
    fun show(snapshot: VpnRuntimeSnapshot): Boolean = synchronized(lock) {
        val isFitting = !isClosed && snapshot.state == shownAs(state)
        if (isFitting) put(snapshot.copy(phase = phaseOf(state))) else SafeLog.d(TAG, "${snapshot.state} not shown (${state.javaClass.simpleName})")
        isFitting
    }

    /** Changes what is shown about the connection of [session]. False, and nothing changes, when that has ended. */
    fun update(session: Long, transform: (VpnRuntimeSnapshot) -> VpnRuntimeSnapshot): Boolean = synchronized(lock) {
        if (!isLive(session)) return false
        snapshots.update { transform(it) }
        lastConnected = snapshots.value
        true
    }

    /** The last words of a service that has ended. */
    fun showEnd(snapshot: VpnRuntimeSnapshot) = synchronized(lock) { put(snapshot) }

    private fun put(snapshot: VpnRuntimeSnapshot) {
        if (snapshot.state == VpnConnectionState.CONNECTED) lastConnected = snapshot
        snapshots.value = snapshot
        onShown(snapshot)
    }

    /** Another start had taken the status over, but the connection before stays. */
    private fun showConnectionAgain() {
        val session = (state as? TunnelState.Running)?.session
        val before = lastConnected
        if (before != null && before.sessionId == session && snapshots.value.state != VpnConnectionState.CONNECTED) put(before)
    }

    private fun showPhase() {
        val phase = phaseOf(state)
        snapshots.update {
            val isOn = it.state == VpnConnectionState.CONNECTED || it.state == VpnConnectionState.CONNECTING
            if (isOn && it.phase != phase) it.copy(phase = phase) else it
        }
    }

    companion object {
        private const val TAG = "TunnelController"

        /** Counted for the whole process, so that work of a service that ended never fits the next one. */
        private val turns = AtomicLong(0L)

        private fun newTurn(): Long = turns.incrementAndGet()

        private fun phaseOf(state: TunnelState): VpnPhase = when (state) {
            is TunnelState.Waiting -> VpnPhase.WAITING
            is TunnelState.Stopping -> VpnPhase.STOPPING
            else -> VpnPhase.USUAL
        }

        private fun shownAs(state: TunnelState): VpnConnectionState = when (state) {
            is TunnelState.Off, is TunnelState.Stopping -> VpnConnectionState.DISCONNECTED
            is TunnelState.Starting, is TunnelState.ChangingServer, is TunnelState.Waiting -> VpnConnectionState.CONNECTING
            is TunnelState.Running -> VpnConnectionState.CONNECTED
            is TunnelState.Failed -> VpnConnectionState.ERROR
        }
    }
}
