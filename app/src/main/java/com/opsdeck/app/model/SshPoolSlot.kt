package com.opsdeck.app.model

import com.jcraft.jsch.Session
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Job
import kotlinx.coroutines.sync.Mutex

/**
 * One pooled SSH server in [SshConnectionManager]: its session, route, backoff and login budget.
 * Callers hold [mutex] or the manager's lock; these helpers only group field updates that always go together.
 */
internal class SshPoolSlot {
    val mutex = Mutex()
    @Volatile var session: Session? = null
    @Volatile var endpoint: SshEndpoint? = null
    @Volatile var state = SshConnectionState.IDLE
    @Volatile var consecutiveFailures = 0
    @Volatile var authFailures = 0
    @Volatile var lastFailureKind: SshFailureKind? = null
    @Volatile var lastError: String? = null
    @Volatile var retryAtNanos: Long? = null
    @Volatile var lastActivityNanos: Long = System.nanoTime()
    @Volatile var lastActivityEpochMs: Long = 0L
    @Volatile var reuseCount: Int = 0

    /** Who works on [session] now. The shells of the terminal are counted apart, see [SshConnectionManager.whileShellIsOpen]. */
    val uses: MutableSet<SshLease> = ConcurrentHashMap.newKeySet()
    val loginBudget = SshLoginBudget()

    @Volatile var sockets: SshSocketFactory? = null

    /** The login that runs now. It holds [mutex] and is of use only while somebody is [waiting] for it. */
    @Volatile var login: Job? = null
    val waiting = AtomicInteger(0)

    /** When the server last sent or took data. Unlike [lastActivityNanos] it does not move when a channel is only opened. */
    @Volatile var lastTrafficNanos: Long? = null

    val wasRefused: Boolean get() = lastFailureKind == SshFailureKind.AUTH

    /** Another transfer or tunnel works on this session, so one slow channel must not end it. */
    fun carriesTraffic(nowNanos: Long): Boolean =
        uses.isNotEmpty() && lastTrafficNanos.let { it != null && nowNanos - it < ALIVE_AFTER_TRAFFIC_NANOS }

    /** Marks the slot as used now, on both the monotonic and the wall clock. */
    fun touch(nowNanos: Long = System.nanoTime(), nowEpochMs: Long = System.currentTimeMillis()) {
        lastActivityNanos = nowNanos
        lastActivityEpochMs = nowEpochMs
    }

    fun store(link: SshLink) {
        session = link.session
        endpoint = link.endpoint
        sockets = link.sockets
    }

    /** Drops the cached session and route and returns the slot to IDLE; whoever still uses it stays counted. */
    fun forgetSession(endedWell: Boolean = false) {
        if (endedWell) loginBudget.sessionEndedWell()
        session = null
        endpoint = null
        state = SshConnectionState.IDLE
        reuseCount = 0
    }

    /** Takes the session out of the slot for an explicit disconnect; backoff and login budgets stay as they are. */
    fun detach(): Session? {
        val existing = session ?: return null
        if (existing.isConnected) loginBudget.sessionEndedWell()
        session = null
        endpoint = null
        if (state == SshConnectionState.CONNECTED) state = SshConnectionState.IDLE
        reuseCount = 0
        uses.clear()
        return existing
    }

    /** Records a successful login; the caller has already stored [session] and [endpoint]. */
    fun markConnected() {
        state = SshConnectionState.CONNECTED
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
        val hadBackoff = retryAtNanos != null || state == SshConnectionState.BACKOFF
        retryAtNanos = null
        if (state == SshConnectionState.BACKOFF) state = SshConnectionState.IDLE
        consecutiveFailures = 0
        return hadBackoff
    }

    /** Forgets auth lockout, backoff and login budgets after the user fixes credentials or asks for a reset. */
    fun resetLockout() {
        retryAtNanos = null
        lastFailureKind = null
        consecutiveFailures = 0
        loginBudget.clear()
        lastError = null
        authFailures = 0
        if (state == SshConnectionState.BACKOFF || state == SshConnectionState.AUTH_LOCKED) {
            state = SshConnectionState.IDLE
        }
    }

    /** No session, because the server refused the login. [key] is the name of this slot, `user@host:port`. */
    fun isRefusedLoginOf(key: String, hostname: String): Boolean =
        session == null && wasRefused &&
            key.substringAfter('@').substringBeforeLast(':').equals(hostname.trim(), ignoreCase = true)

    private companion object {
        const val ALIVE_AFTER_TRAFFIC_NANOS = 15_000_000_000L
    }
}
