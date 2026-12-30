package com.opsdeck.app.vpn

/** One try to start the tunnel. [unattended]: nobody is looking, because Android or the app itself asked for it. */
data class VpnStartAttempt(
    val unattended: Boolean,
    val number: Int = 0,
    /** Why this start is not the one the user asked for; shown while connected. */
    val note: String = ""
)

/** What a start connects, and who asked for it. */
data class StartOrder(
    /** Null = the saved server and mode. */
    val serverId: String?,
    /** Android's number of the request to the service. An automatic start has the one of the latest request. */
    val requestId: Int,
    val honorsSwitchRule: Boolean = true,
    val isAutomatic: Boolean = false,
    val switchReason: String = "",
    val attempt: VpnStartAttempt = VpnStartAttempt(unattended = isAutomatic),
    /** The server that ran before another one was chosen. */
    val previousServerId: String? = null
) {
    /** The next try after a failure. A change of server that failed connects the one before again. */
    fun nextTry(): StartOrder = copy(
        serverId = previousServerId ?: serverId,
        switchReason = if (previousServerId != null) "" else switchReason,
        attempt = attempt.copy(number = attempt.number + 1),
        previousServerId = null
    )

    /** The server the user chose did not start, so the one before is connected again. */
    fun back(note: String = ""): StartOrder =
        StartOrder(previousServerId, requestId, honorsSwitchRule = false, attempt = VpnStartAttempt(unattended = false, note = note))
}

/** [requestId] null: the latest request to the service. */
data class StopOrder(val reason: String, val requestId: Int? = null)

/**
 * What the VPN does now. Only [TunnelMachine] says how one state follows another.
 *
 * [turn] counts the wishes: each start, stop or change of server gets the next number, and what work with an older
 * number reports changes nothing any more.
 */
sealed interface TunnelState {
    val turn: Long

    data class Off(override val turn: Long = 0L) : TunnelState

    /** On the way to a connection; no other one runs. */
    data class Starting(override val turn: Long, val order: StartOrder) : TunnelState

    /** A core runs for [session]. Without a network ([isOnline] false) it waits for the next one. */
    data class Running(override val turn: Long, val session: Long, val isOnline: Boolean = true) : TunnelState

    /**
     * On the way to another connection. [from] carries the traffic until the new one is ready, and is null after that.
     * [isAnnounced]: the new server can be used, so the status is about that one and nothing checks [from] any more.
     */
    data class ChangingServer(
        override val turn: Long,
        val order: StartOrder,
        val from: Running?,
        val isAnnounced: Boolean = false
    ) : TunnelState

    /** A start failed and is tried again after [waitMs]. */
    data class Waiting(override val turn: Long, val order: StartOrder, val waitMs: Long) : TunnelState

    data class Stopping(override val turn: Long) : TunnelState

    /** Off because of an error, which stays on the screen. */
    data class Failed(override val turn: Long) : TunnelState
}

/** The connection that carries the traffic now, also while the next one gets ready. */
val TunnelState.connection: TunnelState.Running?
    get() = when (this) {
        is TunnelState.Running -> this
        is TunnelState.ChangingServer -> from
        else -> null
    }

/** On the way to a connection. */
val TunnelState.isOnTheWay: Boolean
    get() = this is TunnelState.Starting || this is TunnelState.ChangingServer || this is TunnelState.Waiting

/** True while [session] is checked and may change the status. */
fun TunnelState.isLive(session: Long): Boolean =
    connection?.session == session && (this as? TunnelState.ChangingServer)?.isAnnounced != true

/** What happened. The first group are wishes and bring a new turn; the others tell how work goes on. */
sealed interface TunnelEvent {
    /** The user or Android wants a connection, whatever runs now. */
    data class StartAsked(val turn: Long, val order: StartOrder) : TunnelEvent

    /** The checks of [session] want another server, or the same one once more. */
    data class ServerChangeAsked(val turn: Long, val session: Long, val order: StartOrder) : TunnelEvent

    /** The core of [session] ended by itself. [order] starts it again; null = it stopped too often. */
    data class CoreStopped(val turn: Long, val session: Long, val order: StartOrder?) : TunnelEvent

    data class StopAsked(val turn: Long, val order: StopOrder) : TunnelEvent

    /** Android took the VPN away: another VPN app was started, or the user no longer allows this one. */
    data class Revoked(val turn: Long, val order: StopOrder) : TunnelEvent

    /** The start of [turn] can use its server. */
    data class ServerAccepted(val turn: Long) : TunnelEvent

    /** The start of [turn] cannot use its server, and the connection before still runs. */
    data class ServerRefused(val turn: Long) : TunnelEvent

    /** The running core sends the main traffic to the server of [turn] now, so no other connection is needed. */
    data class ServerMoved(val turn: Long, val session: Long) : TunnelEvent

    /** The new connection is ready, so the core of the one before was ended. */
    data class OldCoreEnded(val turn: Long) : TunnelEvent

    data class CoreStarted(val turn: Long, val session: Long, val isOnline: Boolean) : TunnelEvent

    /** [canRetry] false: another try cannot help, for example without the permission of Android. */
    data class StartFailed(val turn: Long, val canRetry: Boolean) : TunnelEvent
    data class RetryDue(val turn: Long) : TunnelEvent
    data class Stopped(val turn: Long) : TunnelEvent

    /** Work of [turn] ended with an error that nobody expected. */
    data class WorkBroke(val turn: Long) : TunnelEvent

    /** The connection of [session] carries no traffic. */
    data class CheckFailed(val session: Long) : TunnelEvent
    data object NetworkLost : TunnelEvent

    /** Another network, or one again after none. */
    data object NetworkChanged : TunnelEvent
}

/** What has to be done after an event. */
sealed interface TunnelEffect {
    data class Connect(val turn: Long, val order: StartOrder) : TunnelEffect
    data class EndConnection(val turn: Long, val order: StopOrder) : TunnelEffect

    /** The connection before stays, so everything beside it goes on. */
    data object ResumeChecks : TunnelEffect

    /** Test the connection now. [isForced]: whatever the interval and the mode of the checks are. */
    data class CheckNow(val isForced: Boolean) : TunnelEffect

    /** The core stopped too often: turn the VPN off and say so. */
    data class ReportStopped(val turn: Long) : TunnelEffect

    /** What follows a failed start. The start itself does it, because it knows what went wrong. */
    sealed interface AfterFailedStart : TunnelEffect
    data object GoBack : AfterFailedStart
    data class TryAgain(val waitMs: Long) : AfterFailedStart
    data object GiveUp : AfterFailedStart
}
