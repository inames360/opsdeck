package com.opsdeck.app.vpn

import com.opsdeck.app.vpn.TunnelEffect.AfterFailedStart
import com.opsdeck.app.vpn.TunnelState.ChangingServer
import com.opsdeck.app.vpn.TunnelState.Failed
import com.opsdeck.app.vpn.TunnelState.Off
import com.opsdeck.app.vpn.TunnelState.Running
import com.opsdeck.app.vpn.TunnelState.Starting
import com.opsdeck.app.vpn.TunnelState.Stopping
import com.opsdeck.app.vpn.TunnelState.Waiting

/** The state after an event, and what has to be done now. */
data class TunnelStep(val state: TunnelState, val effects: List<TunnelEffect> = emptyList()) {
    constructor(state: TunnelState, effect: TunnelEffect) : this(state, listOf(effect))
}

/** The rules of the VPN: which state follows which. It does nothing itself, so every rule can be read and tested here. */
object TunnelMachine {

    /** How long an unattended start waits before each further try. */
    val RETRY_DELAYS_MS = listOf(5_000L, 30_000L, 120_000L)

    /** Null when [event] changes nothing: it is late, or does not fit what the VPN does now. */
    fun next(state: TunnelState, event: TunnelEvent): TunnelStep? = when (event) {
        // Wishes of the user and of Android always count
        is TunnelEvent.StartAsked -> started(state, event)
        is TunnelEvent.StopAsked -> TunnelStep(Stopping(event.turn), TunnelEffect.EndConnection(event.turn, event.order))
        is TunnelEvent.Revoked -> TunnelStep(Stopping(event.turn), TunnelEffect.EndConnection(event.turn, event.order))
        // Those of the app itself never replace anything that is on the way
        is TunnelEvent.ServerChangeAsked -> running(state, event.session)?.let {
            TunnelStep(ChangingServer(event.turn, event.order, from = it), TunnelEffect.Connect(event.turn, event.order))
        }
        is TunnelEvent.CoreStopped -> running(state, event.session)?.let { coreStopped(event) }
        is TunnelEvent.CheckFailed -> running(state, event.session)?.let { TunnelStep(it, TunnelEffect.CheckNow(isForced = true)) }
        TunnelEvent.NetworkLost -> networkChanged(state, isOnline = false)
        TunnelEvent.NetworkChanged -> networkChanged(state, isOnline = true)

        is TunnelEvent.ServerAccepted -> starting(state, event.turn)?.let { TunnelStep(if (it is ChangingServer) it.copy(isAnnounced = true) else it) }
        is TunnelEvent.ServerRefused -> starting(state, event.turn)?.connection?.let { TunnelStep(it.copy(turn = event.turn), TunnelEffect.ResumeChecks) }
        is TunnelEvent.ServerMoved -> starting(state, event.turn)?.connection?.let { TunnelStep(it.copy(turn = event.turn, session = event.session)) }
        is TunnelEvent.OldCoreEnded -> starting(state, event.turn)?.let { TunnelStep(if (it is ChangingServer) it.copy(from = null) else it) }
        is TunnelEvent.CoreStarted -> starting(state, event.turn)?.let { TunnelStep(Running(event.turn, event.session, event.isOnline)) }
        is TunnelEvent.StartFailed -> startFailed(state, event)
        is TunnelEvent.RetryDue -> (state as? Waiting)?.takeIf { it.turn == event.turn }?.let { TunnelStep(Starting(it.turn, it.order)) }
        is TunnelEvent.Stopped -> state.takeIf { it is Stopping && it.turn == event.turn }?.let { TunnelStep(Off(it.turn)) }
        is TunnelEvent.WorkBroke -> state.takeIf { it.turn == event.turn }?.let { TunnelStep(Failed(it.turn)) }
    }

    private fun started(state: TunnelState, event: TunnelEvent.StartAsked): TunnelStep {
        val connection = state.connection
        val next = if (connection == null) Starting(event.turn, event.order)
        // A start that this one replaces may have taken over the status already
        else ChangingServer(event.turn, event.order, connection, isAnnounced = (state as? ChangingServer)?.isAnnounced == true)
        return TunnelStep(next, TunnelEffect.Connect(event.turn, event.order))
    }

    private fun coreStopped(event: TunnelEvent.CoreStopped): TunnelStep {
        val order = event.order ?: return TunnelStep(Failed(event.turn), TunnelEffect.ReportStopped(event.turn))
        return TunnelStep(Starting(event.turn, order), TunnelEffect.Connect(event.turn, order))
    }

    private fun networkChanged(state: TunnelState, isOnline: Boolean): TunnelStep? {
        val connection = state.connection?.copy(isOnline = isOnline) ?: return null
        val next = if (state is ChangingServer) state.copy(from = connection) else connection
        return TunnelStep(next, TunnelEffect.CheckNow(isForced = false))
    }

    private fun startFailed(state: TunnelState, event: TunnelEvent.StartFailed): TunnelStep? {
        val order = when (state) {
            is Starting -> state.order
            is ChangingServer -> state.order
            is Waiting -> state.order
            else -> null
        }
        if (order == null || state.turn != event.turn) return null
        val effect = afterFailedStart(order.attempt, canGoBack = order.previousServerId != null, canRetry = event.canRetry)
        val next = when (effect) {
            TunnelEffect.GoBack -> ChangingServer(event.turn, order.back(), from = null, isAnnounced = true)
            is TunnelEffect.TryAgain -> Waiting(event.turn, order.nextTry(), effect.waitMs)
            TunnelEffect.GiveUp -> Failed(event.turn)
        }
        return TunnelStep(next, effect)
    }

    /**
     * A start by the user ends with the error on the screen, or on the server that ran before when there was one. One
     * that nobody looks at is tried again a few times.
     */
    fun afterFailedStart(attempt: VpnStartAttempt, canGoBack: Boolean, canRetry: Boolean): AfterFailedStart {
        val waitMs = RETRY_DELAYS_MS.getOrNull(attempt.number)
        return when {
            !canRetry -> TunnelEffect.GiveUp
            !attempt.unattended -> if (canGoBack) TunnelEffect.GoBack else TunnelEffect.GiveUp
            waitMs != null -> TunnelEffect.TryAgain(waitMs)
            else -> TunnelEffect.GiveUp
        }
    }

    private fun running(state: TunnelState, session: Long): Running? = (state as? Running)?.takeIf { it.session == session }

    private fun starting(state: TunnelState, turn: Long): TunnelState? =
        state.takeIf { (it is Starting || it is ChangingServer) && it.turn == turn }
}
