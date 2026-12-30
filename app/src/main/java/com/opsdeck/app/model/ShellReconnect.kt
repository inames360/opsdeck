package com.opsdeck.app.model

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/** Set when the app ends a shell on purpose. Everything that waits for a new connection sees it at once. */
internal class ShellStop {
    private val state = MutableStateFlow(false)
    val isSet: StateFlow<Boolean> get() = state
    fun get(): Boolean = state.value
    fun set(value: Boolean) {
        state.value = value
    }
}

/** How one shell ended. */
internal class ShellEnd(
    val reason: String,
    /** The shell was open before it ended. */
    val wasConnected: Boolean,
    /** The user left the shell, or the server refused the login: do not come back. */
    val isFinal: Boolean = false,
    /** The login budget of the server allows no login before that. */
    val retryInMs: Long = 0L
)

internal sealed interface ShellStep {
    class WaitsForNetwork(val reason: String) : ShellStep
    class TriesAgain(val attempt: Int, val pauseMs: Long, val isWaitingForBudget: Boolean, val reason: String) : ShellStep
    class GivesUp(val attempts: Int, val reason: String) : ShellStep
}

/**
 * Brings a lost shell back. Without a network it waits until there is one, however long that takes, and tries nothing.
 * With a network it tries [maxAttempts] times with growing pauses and then stops.
 */
internal class ShellReconnect(
    private val isOnline: Flow<Boolean>,
    /** After a time without network a login waits until the user looks: in the background nobody needs the shell. */
    private val isInForeground: Flow<Boolean>,
    private val isStopped: StateFlow<Boolean>,
    private val maxAttempts: Int,
    private val pauseMs: (attempt: Int, reason: String) -> Long,
    private val tell: suspend (ShellStep) -> Unit,
    /** Opens a shell and returns when it ended. Attempt 0 is not a new try after a loss. */
    private val runShell: suspend (attempt: Int) -> ShellEnd
) {
    /** Returns when the shell ended for good. Only a shell that was open once is brought back. */
    suspend fun run(isAutomatic: Boolean = true): ShellEnd {
        var wasEverConnected = false
        var attempt = 0
        while (true) {
            val end = runShell(attempt)
            if (end.wasConnected) {
                wasEverConnected = true
                attempt = 0
            }
            if (end.isFinal || isStopped.value || !isAutomatic || !wasEverConnected) return end
            attempt = nextAttempt(attempt + 1, end) ?: return end
        }
    }

    /** Waits until the next try may start and returns its number, or null when there is none. */
    private suspend fun nextAttempt(first: Int, end: ShellEnd): Int? {
        var attempt = first
        var reason = end.reason
        var retryInMs = end.retryInMs
        while (true) {
            if (!isOnline.first()) {
                tell(ShellStep.WaitsForNetwork(reason))
                combine(isOnline, isInForeground, isStopped) { online, foreground, stopped -> stopped || (online && foreground) }.first { it }
                if (isStopped.value) return null
                attempt = 1
                reason = NETWORK_BACK
                retryInMs = 0L
            }
            if (attempt > maxAttempts) {
                tell(ShellStep.GivesUp(attempt - 1, reason))
                return null
            }
            val pause = maxOf(pauseMs(attempt, reason), retryInMs)
            tell(ShellStep.TriesAgain(attempt, pause, isWaitingForBudget = pause == retryInMs, reason))
            if (withTimeoutOrNull(pause) { isStopped.first { it } } != null) return null
            if (isOnline.first()) return attempt
        }
    }

    private companion object {
        const val NETWORK_BACK = "network is back"
    }
}
