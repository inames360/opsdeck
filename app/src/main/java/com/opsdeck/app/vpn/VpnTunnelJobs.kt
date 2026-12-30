package com.opsdeck.app.vpn

import com.opsdeck.app.model.SafeLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Runs the starts and stops of the tunnel one after the other. New work cancels what runs and begins once that has
 * really ended, so two of them never touch the interface or the core at the same time.
 */
internal class VpnTunnelJobs(
    private val scope: CoroutineScope,
    private val lock: Any,
    private val isDestroyed: () -> Boolean,
    /** Whether the work of this turn is still wanted, see [TunnelController.isCurrent]. */
    private val isCurrent: (turn: Long) -> Boolean,
    /** An error that a start or stop did not handle itself. Without this the app would end, or connect forever. */
    private val onError: suspend (Exception) -> Unit = { throw it }
) {
    private var unfinished: List<Job> = emptyList()

    fun launch(turn: Long, block: suspend CoroutineScope.() -> Unit) = launch({ isCurrent(turn) }, block)

    /** [isStillWanted] is asked under the lock, so that a retry cannot replace a request that came in just before it. */
    fun launch(isStillWanted: () -> Boolean = { true }, block: suspend CoroutineScope.() -> Unit) {
        synchronized(lock) {
            if (isDestroyed() || !isStillWanted()) return
            // All of them: one that is cancelled before it ran a single line waits for nobody
            val previous = unfinished.filterNot { it.isCompleted }
            previous.forEach { it.cancel() }
            unfinished = previous + scope.launch {
                previous.forEach { it.join() }
                if (isActive && !isDestroyed()) guarded(block)
            }
        }
    }

    private suspend fun CoroutineScope.guarded(block: suspend CoroutineScope.() -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (isActive) onError(e) else SafeLog.w(TAG, "Work that nobody waits for ended with an error", e)
        }
    }

    /** Call while holding the lock, when the service ends. */
    fun cancel() {
        unfinished.forEach { it.cancel() }
        unfinished = emptyList()
    }

    private companion object {
        const val TAG = "VpnTunnelJobs"
    }
}
