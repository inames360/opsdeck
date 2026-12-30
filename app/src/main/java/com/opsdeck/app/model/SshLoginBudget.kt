package com.opsdeck.app.model

/**
 * How many logins one server gets in a while, so that neither a wrong password nor a line that keeps breaking turns
 * into a storm that the server answers with a ban.
 *
 * A login whose session worked and was closed by the app itself does not count towards the strict limit. Otherwise
 * leaving the app a few times would use it up. The high limit counts all of them.
 */
internal class SshLoginBudget {
    private val strict = ArrayDeque<Long>()
    private val recovery = ArrayDeque<Long>()
    private val all = ArrayDeque<Long>()
    private var last: Long? = null

    class Refusal(val limit: Int, val waitMs: Long)

    /** Null when a login may start now. A shell that comes back after a break has a small budget of its own. */
    @Synchronized
    fun refusal(isPtyRecovery: Boolean, nowNanos: Long): Refusal? {
        fun check(starts: ArrayDeque<Long>, limit: Int) =
            SshSessionPolicyHelper.budgetWaitMs(starts, nowNanos, WINDOW_MS * 1_000_000, limit)?.let { Refusal(limit, it) }
        return if (isPtyRecovery) check(recovery, RECOVERY_LIMIT) else check(strict, STRICT_LIMIT) ?: check(all, LIMIT)
    }

    @Synchronized
    fun loginStarts(isPtyRecovery: Boolean, nowNanos: Long) {
        if (isPtyRecovery) {
            recovery.addLast(nowNanos)
            last = null
        } else {
            strict.addLast(nowNanos)
            all.addLast(nowNanos)
            last = nowNanos
        }
    }

    @Synchronized
    fun sessionEndedWell() {
        last?.let { strict.remove(it) }
        last = null
    }

    /** No SSH server answered at all, so it saw no login either. */
    @Synchronized
    fun serverNotReached() {
        last?.let { strict.remove(it); all.remove(it) }
        last = null
    }

    @Synchronized
    fun clear() {
        strict.clear()
        recovery.clear()
        all.clear()
        last = null
    }

    companion object {
        const val WINDOW_MS = 5 * 60_000L
        private const val STRICT_LIMIT = 5
        private const val LIMIT = 20
        private const val RECOVERY_LIMIT = 6
    }
}
