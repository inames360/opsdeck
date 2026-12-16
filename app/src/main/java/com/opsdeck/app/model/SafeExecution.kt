package com.opsdeck.app.model

import kotlinx.coroutines.CancellationException

/**
 * Cancellation-safe equivalent of [runCatching] for suspending code paths.
 * Always rethrows [CancellationException] so structured concurrency is never broken,
 * and logs unexpected failures at DEBUG level via [SafeLog] when [tag] is provided.
 */
inline fun <T> runSuspendCatching(
    tag: String? = null,
    context: String = "",
    block: () -> T
): Result<T> {
    return try {
        Result.success(block())
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        if (tag != null) {
            val detail = if (context.isNotEmpty()) "$context failed: ${e.javaClass.simpleName}" else e.javaClass.simpleName
            SafeLog.d(tag, detail)
        }
        Result.failure(e)
    }
}
