package com.opsdeck.app.model

import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

/** When the app may log in to a server again, what a failed login means, and how long an unused connection stays. */
object SshPolicy {

    fun exponential(baseMs: Long, failures: Int, maxMs: Long): Long =
        (baseMs shl (failures - 1).coerceIn(0, 20)).coerceAtMost(maxMs)

    fun backoffMessage(
        target: String,
        isAuthFailure: Boolean,
        consecutiveFailures: Int,
        lastError: String?,
        waitMs: Long
    ): String = if (isAuthFailure) {
        "SSH login rejected for $target; retries paused for ${seconds(waitMs)} to avoid tripping the server's " +
            "brute-force protection. Save corrected credentials in Settings > SSH sign-in to retry now. Last error: $lastError"
    } else {
        "SSH to $target paused after $consecutiveFailures failed attempt(s); retrying in ${seconds(waitMs)}. " +
            "Last error: $lastError"
    }

    fun classify(e: Throwable): SshFailureKind {
        val chain = generateSequence(e) { it.cause }.take(8).toList()
        val text = chain.mapNotNull { it.message }.joinToString(" ").lowercase()
        return when {
            text.contains("auth fail") || text.contains("auth cancel") -> SshFailureKind.AUTH
            chain.any {
                it is ConnectException || it is SocketTimeoutException || it is UnknownHostException || it is NoRouteToHostException
            } || text.contains("connection refused") || text.contains("timed out") || text.contains("timeout") ||
                text.contains("network is unreachable") -> SshFailureKind.NETWORK
            else -> SshFailureKind.OTHER
        }
    }

    /** The connection itself was refused or had no way there. A time-out does not tell, so it counts as reached. */
    fun neverReachedServer(e: Throwable): Boolean = generateSequence(e) { it.cause }.take(8).any {
        it is ConnectException || it is UnknownHostException || it is NoRouteToHostException
    }

    fun elapsedMs(startedNanos: Long): Long = (System.nanoTime() - startedNanos) / 1_000_000

    /**
     * Sliding-window login budget: drops starts older than [windowNanos], then returns how many ms to wait before
     * another login fits under [limit], or null when one fits now. The caller records the new start itself.
     */
    fun budgetWaitMs(starts: ArrayDeque<Long>, nowNanos: Long, windowNanos: Long, limit: Int): Long? {
        while (starts.isNotEmpty() && nowNanos - starts.first() >= windowNanos) starts.removeFirst()
        if (starts.size < limit) return null
        return ((starts.first() + windowNanos - nowNanos) / 1_000_000).coerceAtLeast(1L)
    }

    fun seconds(ms: Long): String = if (ms >= 120_000L) "${ms / 60_000} min" else "${(ms + 999) / 1000}s"

    /**
     * Each keepalive wakes the radio. In the background only a session that is in use stays open, and four minutes is
     * still inside the usual five-minute NAT timeout.
     */
    fun keepAliveIntervalMs(isAppInForeground: Boolean): Int = if (isAppInForeground) 45_000 else 240_000

    fun computeNextIdleCheckDelayMs(
        activeActivityPairs: List<Pair<Long, Long>>,
        maxIdleMs: Long,
        nowNanos: Long,
        nowEpochMs: Long
    ): Long {
        if (maxIdleMs <= 0L || activeActivityPairs.isEmpty()) return 300_000L
        var earliestRemainingMs = 30_000L
        activeActivityPairs.forEach { (lastNanos, lastEpochMs) ->
            val elapsedNanosMs = ((nowNanos - lastNanos).coerceAtLeast(0L)) / 1_000_000L
            val elapsedWallMs = if (lastEpochMs > 0L) (nowEpochMs - lastEpochMs).coerceAtLeast(0L) else 0L
            val effectiveElapsedMs = maxOf(elapsedNanosMs, elapsedWallMs)
            val remainingMs = (maxIdleMs - effectiveElapsedMs).coerceAtLeast(1_000L)
            if (remainingMs < earliestRemainingMs) {
                earliestRemainingMs = remainingMs
            }
        }
        return earliestRemainingMs
    }
}
