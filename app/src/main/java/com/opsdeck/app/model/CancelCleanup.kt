package com.opsdeck.app.model

import android.os.Looper
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Runs [block] and, if the calling coroutine is cancelled (or times out) before [block] finishes, invokes
 * [onCancel] right away so blocking reads can be unblocked (close the socket, the streams or the channel).
 *
 * `Job.invokeOnCompletion` is not enough: it only fires once the job COMPLETES, which a job stuck in a blocking
 * `read()` never does. A watchdog child is cancelled as soon as the scope is, so its `finally` runs immediately.
 * On normal completion [onCancel] is NOT invoked; the caller's own `finally` keeps sole ownership of cleanup.
 */
internal suspend fun <T> runWithCancelCleanup(
    onCancel: () -> Unit,
    block: suspend CoroutineScope.() -> T
): T = coroutineScope {
    val finished = AtomicBoolean(false)
    // Not on the I/O threads: when all of them wait in a read, this is what ends the read
    val watchdog = launch(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) {
        try {
            awaitCancellation()
        } finally {
            if (!finished.get()) {
                runCatching { onCancel() }.onFailure { SafeLog.w("CancelCleanup", "cancelCleanup", it) }
            }
        }
    }
    val result = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        // A read failing because the watchdog closed its stream is a cancellation, not an I/O error to report
        if (!isActive) throw CancellationException("Cancelled during blocking I/O").apply { initCause(e) }
        // Genuine failure while still active: the caller owns cleanup (it may e.g. reuse the channel for a
        // fallback), so the watchdog must not disconnect anything
        finished.set(true)
        throw e
    }
    finished.set(true)
    watchdog.cancel()
    result
}

/** Runs [action] here, or on a thread of this scope when this is the main thread, which must not touch the network. */
internal fun CoroutineScope.runOffMain(action: () -> Unit) {
    val isMainThread = runCatching {
        val mainLooper = Looper.getMainLooper()
        mainLooper != null && Looper.myLooper() == mainLooper
    }.getOrDefault(false)
    if (isMainThread) launch { action() } else action()
}
