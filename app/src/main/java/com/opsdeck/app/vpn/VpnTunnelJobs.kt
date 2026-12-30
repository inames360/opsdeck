package com.opsdeck.app.vpn

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Orders the jobs of [OpsDeckVpnService] that start, restart or stop the tunnel, so that one of them always finishes.
 * A request of the user replaces whatever runs. An automatic restart never replaces a start.
 */
internal class VpnTunnelJobs(
    private val scope: CoroutineScope,
    private val lock: Any,
    private val isDestroyed: () -> Boolean,
    private val isLiveSession: (Long) -> Boolean,
    /** An error that a start or stop did not handle itself. Without this the app would end, or connect forever. */
    private val onError: suspend (Exception) -> Unit = { throw it }
) {
    private var userJob: Job? = null
    private var automaticJob: Job? = null

    /**
     * A start or stop the user (or Android) asked for: cancels what is running, then runs [block].
     * [isStillWanted] is asked under the lock, so that a retry cannot replace a request that came in just before it.
     */
    fun launch(isStillWanted: () -> Boolean = { true }, block: suspend CoroutineScope.() -> Unit) {
        synchronized(lock) {
            if (isDestroyed() || !isStillWanted()) return
            val previous = listOfNotNull(userJob, automaticJob)
            automaticJob = null
            // Here and not in the new job: a third request could cancel that one before it ran a single line
            previous.forEach { it.cancel() }
            userJob = scope.launch {
                previous.forEach { it.join() }
                if (!isActive || isDestroyed()) return@launch
                guarded(block)
            }
        }
    }

    private suspend fun CoroutineScope.guarded(block: suspend CoroutineScope.() -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            onError(e)
        }
    }

    /**
     * Restarts session [sessionId] for the watchdog or the automatic switch. It lets a start that is already running
     * finish first and gives up when that start replaced the session: cancelling it would leave nothing connected.
     */
    fun launchAutomaticRestart(sessionId: Long, block: suspend CoroutineScope.() -> Unit) {
        synchronized(lock) {
            if (isDestroyed() || automaticJob?.isActive == true) return
            val runningStart = userJob
            automaticJob = scope.launch {
                runningStart?.join()
                if (isLiveSession(sessionId)) guarded(block)
            }
        }
    }

    /** Call while holding the lock, when the service ends. */
    fun cancel() {
        userJob?.cancel()
        automaticJob?.cancel()
        userJob = null
        automaticJob = null
    }
}
