package com.opsdeck.app.model

import com.jcraft.jsch.Session
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.sync.Mutex

/**
 * One pooled SSH server in [SshConnectionManager]: its session, route, backoff and login budget.
 * Split out of SshConnectionManager in 1.0.0-rc.6. Callers hold [mutex] or the manager's lock as before;
 * these helpers only group field updates that always went together.
 */
internal class SshPoolSlot {
    val mutex = Mutex()
    @Volatile var session: Session? = null
    @Volatile var endpoint: SshConnectionManager.Endpoint? = null
    @Volatile var state = SshConnectionManager.State.IDLE
    @Volatile var consecutiveFailures = 0
    @Volatile var authFailures = 0
    @Volatile var lastFailureKind: SshConnectionManager.FailureKind? = null
    @Volatile var lastError: String? = null
    @Volatile var retryAtNanos: Long? = null
    @Volatile var lastActivityNanos: Long = System.nanoTime()
    @Volatile var lastActivityEpochMs: Long = 0L
    @Volatile var reuseCount: Int = 0
    val activeChannels = AtomicInteger(0)
    // Guarded by mutex
    val loginStartsNanos = ArrayDeque<Long>()
    val recoveryStartsNanos = ArrayDeque<Long>()

    /** Marks the slot as used now, on both the monotonic and the wall clock. */
    fun touch(nowNanos: Long = System.nanoTime(), nowEpochMs: Long = System.currentTimeMillis()) {
        lastActivityNanos = nowNanos
        lastActivityEpochMs = nowEpochMs
    }

    /** Drops the cached session and route and returns the slot to IDLE; open channels are left counted. */
    fun forgetSession() {
        session = null
        endpoint = null
        state = SshConnectionManager.State.IDLE
        reuseCount = 0
    }

    /** Takes the session out of the slot for an explicit disconnect; backoff and login budgets stay as they are. */
    fun detach(): Session? {
        val existing = session ?: return null
        session = null
        endpoint = null
        if (state == SshConnectionManager.State.CONNECTED) state = SshConnectionManager.State.IDLE
        reuseCount = 0
        activeChannels.set(0)
        return existing
    }

    /** Records a successful login; the caller has already stored [session] and [endpoint]. */
    fun markConnected() {
        state = SshConnectionManager.State.CONNECTED
        consecutiveFailures = 0
        authFailures = 0
        lastFailureKind = null
        lastError = null
        retryAtNanos = null
        reuseCount = 0
        touch()
    }

    /** Clears network backoff only; returns true if the slot was backing off. Callers skip AUTH lockouts. */
    fun clearNetworkBackoff(): Boolean {
        val hadBackoff = retryAtNanos != null || state == SshConnectionManager.State.BACKOFF
        retryAtNanos = null
        if (state == SshConnectionManager.State.BACKOFF) state = SshConnectionManager.State.IDLE
        consecutiveFailures = 0
        return hadBackoff
    }

    /** Forgets auth lockout, backoff and login budgets after the user fixes credentials or asks for a reset. */
    fun resetLockout() {
        retryAtNanos = null
        lastFailureKind = null
        consecutiveFailures = 0
        loginStartsNanos.clear()
        recoveryStartsNanos.clear()
        lastError = null
        authFailures = 0
        if (state == SshConnectionManager.State.BACKOFF || state == SshConnectionManager.State.AUTH_LOCKED) {
            state = SshConnectionManager.State.IDLE
        }
    }

    /** No session, because the server refused the login. [key] is the name of this slot, `user@host:port`. */
    fun isRefusedLoginOf(key: String, hostname: String): Boolean =
        session == null && lastFailureKind == SshConnectionManager.FailureKind.AUTH &&
            key.substringAfter('@').substringBeforeLast(':').equals(hostname.trim(), ignoreCase = true)
}
