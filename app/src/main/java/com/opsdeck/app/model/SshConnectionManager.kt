package com.opsdeck.app.model

import com.jcraft.jsch.JSchChangedHostKeyException
import com.jcraft.jsch.Session
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.coroutineContext
import kotlin.random.Random
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * The only code in the app that opens SSH connections. Screens, sheets and WorkManager workers all share one
 * authenticated session per server; concurrent requests wait for a single in-flight login instead of starting their
 * own, and failed logins back off exponentially. No caller can make the app look like a brute-force client to sshd,
 * fail2ban or CrowdSec, whatever it does.
 *
 * Also implements the Idle Session Monitor: pooled sessions are reused across maintenance operations (100 actions = 1 login)
 * and automatically disconnected after [idleTimeoutMs] of inactivity (default 30 minutes; configurable to 15m, 30m, 60m, or Never).
 */
object SshConnectionManager {

    enum class State { IDLE, CONNECTING, CONNECTED, BACKOFF, AUTH_LOCKED }

    enum class FailureKind { NETWORK, AUTH, OTHER }

    /** Thrown without any network traffic while a server is cooling down or has used up its login budget. */
    class SshBackoffException(message: String, val kind: FailureKind?, val retryInMs: Long) :
        SshLoginException(SshResult.LoginPaused(message, retryInMs, afterRefusal = kind == FailureKind.AUTH))

    data class ServerStatus(
        val state: State,
        val endpoint: String?,
        val consecutiveFailures: Int,
        val lastFailureKind: FailureKind?,
        val lastError: String?,
        val retryInMs: Long,
        val reuseCount: Int = 0,
        val lastActivityEpochMs: Long = 0L
    )

    /** Snapshot of fleet-wide SSH pool state for UI status indicators ("SSH Connected", "SSH Reusing Session", "SSH Disconnected"). */
    data class PoolSummary(
        val connectedSessions: Int,
        val reusedSessions: Int,
        val totalReuseCount: Int
    ) {
        val statusLabel: String
            get() = when {
                connectedSessions <= 0 -> "SSH Disconnected"
                totalReuseCount > 0 -> "SSH Reusing Session ($connectedSessions)"
                else -> "SSH Connected ($connectedSessions)"
            }
    }

    /** One route to a server (Tailscale or public address) and port. */
    data class Endpoint(val host: String, val port: Int) {
        override fun toString() = "$host:$port"
    }

    const val DEFAULT_IDLE_TIMEOUT_MINUTES = 30
    const val SERVER_SIDE_KEEPALIVE_COMMAND =
        "printf 'ClientAliveInterval 60\\nClientAliveCountMax 3\\n' | sudo tee /etc/ssh/sshd_config.d/99-opsdeck-keepalive.conf >/dev/null && (sudo sshd -t || { sudo rm -f /etc/ssh/sshd_config.d/99-opsdeck-keepalive.conf; exit 1; }) && (sudo systemctl reload sshd 2>/dev/null || sudo systemctl reload ssh)"
    private const val TAG = "SshConn"
    private const val CONNECT_TIMEOUT_MS = 10_000
    /** Bounds only the TCP connect of a route that has a fallback; the SSH handshake always gets [CONNECT_TIMEOUT_MS]. */
    private const val FALLBACK_TCP_TIMEOUT_MS = 3_000
    private const val NETWORK_BACKOFF_BASE_MS = 5_000L
    private const val NETWORK_BACKOFF_MAX_MS = 2 * 60_000L
    private const val AUTH_BACKOFF_BASE_MS = 10 * 60_000L
    private const val AUTH_BACKOFF_MAX_MS = 2 * 60 * 60_000L
    private const val BUSY_CHANNEL_OPEN_MS = 10_000L
    private const val MAX_EVENTS = 200

    /** Inactivity timeout in milliseconds (0L = Never disconnect idle sessions; default = 30 minutes). */
    @Volatile
    var idleTimeoutMs: Long = DEFAULT_IDLE_TIMEOUT_MINUTES * 60_000L

    fun setIdleTimeoutMinutes(minutes: Int) {
        idleTimeoutMs = if (minutes <= 0) 0L else minutes.toLong() * 60_000L
    }

    private val acquireCallCounter = AtomicInteger(0)

    /**
     * Test-only hook for fake SshConnectionManager verification (e.g., MainScreenZeroSshTest):
     * intercepts [acquire] before any JSch session or network socket is created.
     */
    @Volatile
    internal var testAcquireInterceptor: ((FleetNode, List<Endpoint>) -> Session)? = null

    internal fun acquireCallCount(): Int = acquireCallCounter.get()

    internal fun resetTestHooks() {
        acquireCallCounter.set(0)
        testAcquireInterceptor = null
    }

    /** Returns true when [node] is currently paused by anti-lockout network or auth backoff. */
    fun isHostInBackoff(node: FleetNode): Boolean {
        val st = status(node) ?: return false
        return (st.state == State.BACKOFF || st.state == State.AUTH_LOCKED) && st.retryInMs > 0L
    }

    private val slots = ConcurrentHashMap<String, SshPoolSlot>()

    /** PTY leases per server key. Only the PTY loop changes them, so no session detach or [disconnectAll] can reset them. */
    private val ptyLeases = ConcurrentHashMap<String, AtomicInteger>()
    private fun ptyCount(key: String): Int = ptyLeases[key]?.get() ?: 0

    /** True while [slot] carries a short-lived channel or a live PTY lease. */
    private fun isBusy(key: String, slot: SshPoolSlot): Boolean = slot.activeChannels.get() > 0 || ptyCount(key) > 0
    private val events = ArrayDeque<String>()
    private val revisionCounter = AtomicLong(0L)
    private val _stateRevision = MutableStateFlow(0L)

    /** Emits whenever a session connects, is reused, or disconnects so Compose UI indicators update without polling. */
    val stateRevision: StateFlow<Long> = _stateRevision.asStateFlow()

    private fun bumpRevision() {
        _stateRevision.value = revisionCounter.incrementAndGet()
    }

    /** Bumped on every credential change, so a login that raced the change is never cached. */
    @Volatile
    var generation = 0L
        private set

    fun userFor(node: FleetNode) = node.sshUser.ifBlank { com.opsdeck.app.config.AppCatalog.current.nodes.defaultSshUser.ifBlank { "root" } }

    /** One logical server, whichever route reaches it, so changing the routing mode cannot leave a second session behind. */
    fun keyFor(node: FleetNode) = "${userFor(node)}@${node.hostname.lowercase()}:${node.sshPort}"

    /** Marks [node]'s pooled session as active now so the Idle Session Monitor keeps it alive during ongoing maintenance. */
    fun recordActivity(node: FleetNode) {
        val slot = slots[keyFor(node)] ?: return
        slot.lastTrafficNanos = System.nanoTime()
        slot.touch()
    }

    /** While something else uses the line, the answer to a new channel waits behind its data. */
    fun channelOpenTimeoutMs(node: FleetNode): Long =
        if ((slots[keyFor(node)]?.activeChannels?.get() ?: 0) > 1) BUSY_CHANNEL_OPEN_MS else SshEngine.STRICT_TIMEOUT_MS.toLong()

    /** Marks a channel (PTY shell, live log stream, benchmark, or SFTP transfer) as open on [node]'s session. */
    fun acquireChannel(node: FleetNode) {
        val slot = slots.getOrPut(keyFor(node)) { SshPoolSlot() }
        slot.activeChannels.incrementAndGet()
        slot.touch()
    }

    /** Releases an active channel on [node]'s session and refreshes its last-activity timestamp. */
    fun releaseChannel(node: FleetNode) {
        val slot = slots[keyFor(node)] ?: return
        slot.activeChannels.updateAndGet { count -> (count - 1).coerceAtLeast(0) }
        slot.touch()
    }

    /** Marks a dedicated interactive PTY shell as active on [node]'s session for its full lifetime. */
    fun acquirePtyShell(node: FleetNode) {
        val key = keyFor(node)
        ptyLeases.computeIfAbsent(key) { AtomicInteger(0) }.incrementAndGet()
        val slot = slots.getOrPut(key) { SshPoolSlot() }
        slot.touch()
    }

    /** Releases an interactive PTY shell on [node]'s session when the shell closes. */
    fun releasePtyShell(node: FleetNode) {
        val key = keyFor(node)
        ptyLeases.computeIfPresent(key) { _, count -> if (count.decrementAndGet() <= 0) null else count }
        val slot = slots[key] ?: return
        slot.touch()
    }

    /** Returns true if [node] currently has an active interactive PTY shell session. */
    fun hasActivePtyShell(node: FleetNode): Boolean =
        ptyCount(keyFor(node)) > 0

    /** Marks any currently connected session as active (used by interactive shell writes). */
    fun recordActiveShellWrite() {
        val nowNanos = System.nanoTime()
        val nowMs = System.currentTimeMillis()
        slots.values.forEach { slot ->
            if (slot.session?.isConnected == true) {
                slot.touch(nowNanos, nowMs)
            }
        }
    }

    /**
     * Returns how many milliseconds until the next connected idle session is due for eviction
     * (bounded between 1_000ms and 30_000ms), so the Idle Session Monitor can sleep efficiently
     * even when the Activity is stopped in the background.
     */
    fun nextIdleCheckDelayMs(
        maxIdleMs: Long = idleTimeoutMs,
        nowNanos: Long = System.nanoTime(),
        nowEpochMs: Long = System.currentTimeMillis()
    ): Long {
        val activePairs = slots.values
            .filter { it.session?.isConnected == true }
            .map { it.lastActivityNanos to it.lastActivityEpochMs }
        return SshSessionPolicyHelper.computeNextIdleCheckDelayMs(activePairs, maxIdleMs, nowNanos, nowEpochMs)
    }

    /**
     * Idle Session Monitor: disconnects any pooled SSH session that has had no activity for >= [maxIdleMs]
     * (measured across both monotonic [nowNanos] and wall-clock [nowEpochMs] so deep Android Doze suspension
     * never delays session eviction after wakeup).
     */
    fun evictIdleSessions(
        maxIdleMs: Long = idleTimeoutMs,
        nowNanos: Long = System.nanoTime(),
        nowEpochMs: Long = System.currentTimeMillis()
    ): Int {
        if (maxIdleMs <= 0L) return 0
        val maxIdleNanos = maxIdleMs * 1_000_000L
        var evicted = 0
        slots.forEach { (key, slot) ->
            // Skip any session that currently has an in-flight command/SFTP channel
            // or whose mutex is currently held by an in-flight acquire() call.
            if (isBusy(key, slot) || slot.mutex.isLocked) {
                return@forEach
            }
            if (!slot.mutex.tryLock()) return@forEach
            try {
                val existing = slot.session
                if (existing != null && !isBusy(key, slot)) {
                    val idleNanos = nowNanos - slot.lastActivityNanos
                    val wallIdleMs = if (slot.lastActivityEpochMs > 0L) {
                        (nowEpochMs - slot.lastActivityEpochMs).coerceAtLeast(0L)
                    } else {
                        0L
                    }
                    if (!existing.isConnected || idleNanos >= maxIdleNanos || wallIdleMs >= maxIdleMs) {
                        slot.forgetSession(endedWell = existing.isConnected)
                        evicted++
                        val effectiveIdleMs = maxOf(idleNanos / 1_000_000L, wallIdleMs)
                        val reason = if (!existing.isConnected) "connection_lost" else "idle_timeout"
                        log("SSH_DISCONNECT", "$key reason=$reason idle_ms=$effectiveIdleMs")
                        SshSessionPolicyHelper.disconnectSessionSafely(existing)
                    }
                }
            } finally {
                slot.mutex.unlock()
            }
        }
        if (evicted > 0) bumpRevision()
        return evicted
    }

    /** Returns an instantaneous summary of all pooled SSH sessions across the fleet. */
    fun poolSummary(): PoolSummary {
        var connected = 0
        var reusedSessions = 0
        var totalReuses = 0
        slots.values.forEach { slot ->
            val session = slot.session
            if (slot.state == State.CONNECTED && session?.isConnected == true) {
                connected++
                if (slot.reuseCount > 0) {
                    reusedSessions++
                    totalReuses += slot.reuseCount
                }
            }
        }
        return PoolSummary(
            connectedSessions = connected,
            reusedSessions = reusedSessions,
            totalReuseCount = totalReuses
        )
    }

    /**
     * Returns the live session for [node], logging in only when there is none. [replacing] is the session a caller just
     * saw fail: it is dropped only if it is still the cached one, so callers that hit the same dead session together
     * trigger one reconnect between them, not one each.
     */
    internal suspend fun acquire(
        node: FleetNode,
        endpoints: List<Endpoint>,
        credentials: SshCredentials,
        credentialGeneration: Long,
        replacing: Session? = null,
        isPtyRecovery: Boolean = false
    ): Session = withContext(Dispatchers.IO) {
        acquireCallCounter.incrementAndGet()
        testAcquireInterceptor?.let { interceptor ->
            return@withContext interceptor(node, endpoints)
        }
        require(endpoints.isNotEmpty()) { "No candidate host IP configured for ${node.hostname}" }
        val key = keyFor(node)
        log("SSH_ACQUIRE", "$key endpoints=${endpoints.joinToString(",")}")
        val slot = slots.getOrPut(key) { SshPoolSlot() }
        slot.mutex.withLock {
            val now = System.nanoTime()
            val existing = slot.session
            if (existing != null) {
                val connectedVia = slot.endpoint
                val maxIdleNanos = idleTimeoutMs * 1_000_000L
                val nowEpochMs = System.currentTimeMillis()
                val wallIdleExpired = idleTimeoutMs > 0L && slot.lastActivityEpochMs > 0L &&
                    (nowEpochMs - slot.lastActivityEpochMs) >= idleTimeoutMs
                // Never expire a session for idle timeout while a PTY shell or channel is actively open
                val isIdleExpired = idleTimeoutMs > 0L && !isBusy(key, slot) &&
                    ((now - slot.lastActivityNanos) >= maxIdleNanos || wallIdleExpired)

                // If a background/telemetry caller reports `replacing = existing` while an interactive PTY shell is open,
                // verify whether the underlying SSH transport is actually dead before tearing down the user's PTY session.
                // A download or a tunnel gets the same care: a slow line answers late, and that is no reason to end it.
                val isReportedButAlive = existing === replacing && !isPtyRecovery && existing.isConnected &&
                    (ptyCount(key) > 0 || slot.carriesTraffic(now)) && SshSessionPolicyHelper.takesKeepAlive(existing)

                val dropReason = when {
                    isReportedButAlive -> null
                    existing === replacing -> "reported_failed"
                    !existing.isConnected -> "connection_lost"
                    isIdleExpired -> "idle_timeout"
                    connectedVia == null || (!isBusy(key, slot) && connectedVia !in endpoints) -> "route_changed"
                    else -> null
                }
                if (dropReason == null) {
                    slot.reuseCount++
                    slot.touch(now)
                    log("SSH_REUSE_EXISTING_SESSION", "$key via ${slot.endpoint} reuse_count=${slot.reuseCount}")
                    bumpRevision()
                    return@withLock existing
                }
                slot.forgetSession(endedWell = dropReason == "idle_timeout" || dropReason == "route_changed")
                log("SSH_DISCONNECT", "$key reason=$dropReason")
                bumpRevision()
                try { existing.disconnect() } catch (e: Exception) { com.opsdeck.app.model.SafeLog.w("SshConnectionManager", "catch", e) }
            }

            if (isPtyRecovery && slot.lastFailureKind != FailureKind.AUTH) {
                slot.retryAtNanos = null
                if (slot.state == State.BACKOFF) {
                    slot.state = State.IDLE
                }
            }

            val retryAt = slot.retryAtNanos
            if (retryAt != null && retryAt - now > 0) {
                val waitMs = (retryAt - now) / 1_000_000
                log("SSH_BACKOFF_ACTIVE", "$key kind=${slot.lastFailureKind} retry_in=${waitMs}ms (no network attempt)")
                throw SshBackoffException(backoffMessage(node, slot, waitMs), slot.lastFailureKind, waitMs)
            }
            // PTY recovery has its own small budget, so a flapping link cannot turn reconnects into a login storm.
            slot.loginBudget.refusal(isPtyRecovery, now)?.let { refusal ->
                if (!isPtyRecovery) {
                    slot.retryAtNanos = now + refusal.waitMs * 1_000_000
                    slot.state = State.BACKOFF
                }
                log("SSH_THROTTLED", "$key logins_in_window=${refusal.limit} pty_recovery=$isPtyRecovery retry_in=${refusal.waitMs}ms")
                throw SshBackoffException(
                    "SSH to ${userFor(node)}@${node.hostname} paused: ${refusal.limit} logins in " +
                        "${SshLoginBudget.WINDOW_MS / 60_000} min. Retrying in ${SshSessionPolicyHelper.seconds(refusal.waitMs)}.",
                    slot.lastFailureKind,
                    refusal.waitMs
                )
            }
            slot.loginBudget.loginStarts(isPtyRecovery, now)
            try {
                login(node, key, slot, endpoints, credentials, credentialGeneration)
            } catch (e: CancellationException) {
                if (slot.session == null) slot.state = State.IDLE
                throw e
            }
        }
    }

    private suspend fun login(
        node: FleetNode,
        key: String,
        slot: SshPoolSlot,
        endpoints: List<Endpoint>,
        credentials: SshCredentials,
        credentialGeneration: Long
    ): Session {
        val user = userFor(node)
        slot.state = State.CONNECTING
        log("SSH_CONNECT_REQUEST", "$key routes=${endpoints.joinToString(",")} prior_failures=${slot.consecutiveFailures}")
        val failures = mutableListOf<String>()
        var authFailed = false
        var allNetwork = true
        var isReached = false
        var isKeyChanged = false
        for ((index, endpoint) in endpoints.withIndex()) {
            coroutineContext.ensureActive()
            if (index == 0) {
                log("SSH_ROUTE_PRIMARY", "$key attempting primary endpoint $endpoint")
            } else {
                log("SSH_ROUTE_FALLBACK", "$key falling back to endpoint $endpoint")
            }
            val hasFallback = index < endpoints.lastIndex
            val startedNanos = System.nanoTime()
            val isStrict = SshRuntimeContext.appContext?.let {
                AppContainer.get(it).securityPreferences.strictHostKeyChecking
            } == true
            val prepared = try {
                SshSessionPolicyHelper.createSession(user, endpoint.host, endpoint.port, credentials, isStrict, SshServerAddresses.knownServer(node, endpoint.host, endpoint.port)) { SshEngine.recordTrustedHostKey(it) }
            } catch (e: Exception) {
                slot.state = State.IDLE
                slot.lastError = e.message
                throw e
            }
            val session = try {
                SshSessionPolicyHelper.connectPreparedSession(
                    prepared, credentials, if (hasFallback) FALLBACK_TCP_TIMEOUT_MS else CONNECT_TIMEOUT_MS, CONNECT_TIMEOUT_MS
                )
            } catch (e: CancellationException) {
                slot.state = State.IDLE
                throw e
            } catch (e: Exception) {
                val kind = classify(e)
                val reason = SshSessionPolicyHelper.failureReason(prepared, e)
                failures += "$endpoint: $reason"
                log("SSH_CONNECT_FAILED", "$key via $endpoint kind=$kind after ${SshSessionPolicyHelper.elapsedMs(startedNanos)}ms: $reason")
                if (kind == FailureKind.AUTH) {
                    // Every route reaches the same sshd with the same credentials; trying the next would be one more failed login
                    authFailed = true
                    break
                }
                if (kind != FailureKind.NETWORK) allNetwork = false
                if (generateSequence<Throwable>(e) { it.cause }.any { it is JSchChangedHostKeyException }) isKeyChanged = true
                if (!SshSessionPolicyHelper.neverReachedServer(e)) isReached = true
                continue
            }

            // A login that finished after its caller was cancelled is still a good session: keep it for the next caller
            val current = synchronized(this) {
                if (generation == credentialGeneration) {
                    slot.session = session
                    slot.endpoint = endpoint
                    true
                } else {
                    false
                }
            }
            if (!current) {
                session.disconnect()
                slot.state = State.IDLE
                log("SSH_DISCONNECT", "$key reason=credentials_changed_while_connecting")
                throw IllegalStateException("SSH credentials changed while connecting. Retry the connection.")
            }
            slot.markConnected()
            log("SSH_CONNECT_SUCCESS", "$key via $endpoint in ${SshSessionPolicyHelper.elapsedMs(startedNanos)}ms")
            bumpRevision()
            return session
        }

        // Credentials were changed (e.g. the user fixed the password) while this login used the old ones:
        // don't turn that stale failure into a new lockout
        if (synchronized(this) { generation != credentialGeneration }) {
            slot.state = State.IDLE
            log("SSH_DISCONNECT", "$key reason=credentials_changed_while_connecting")
            throw IllegalStateException("SSH credentials changed while connecting. Retry the connection.")
        }
        val kind = when {
            authFailed -> FailureKind.AUTH
            allNetwork -> FailureKind.NETWORK
            else -> FailureKind.OTHER
        }
        if (!authFailed && !isReached) slot.loginBudget.serverNotReached()
        val retryInMs = scheduleRetry(slot, kind)
        slot.lastError = failures.joinToString("; ")
        log("SSH_RETRY", "$key kind=$kind consecutive_failures=${slot.consecutiveFailures} next_attempt_in=${retryInMs}ms")
        bumpRevision()
        val text = "SSH login failed for $user@${node.hostname}. ${failures.joinToString("; ")}. " +
            "Next attempt allowed in ${SshSessionPolicyHelper.seconds(retryInMs)}."
        throw SshLoginException(
            when {
                authFailed -> SshResult.LoginRefused(text)
                isKeyChanged -> SshResult.HostKeyChanged(text)
                allNetwork -> SshResult.NoRoute(text)
                else -> SshResult.Failed(text)
            }
        )
    }

    private fun scheduleRetry(slot: SshPoolSlot, kind: FailureKind): Long {
        slot.consecutiveFailures++
        val baseMs = if (kind == FailureKind.AUTH) {
            slot.authFailures++
            exponential(AUTH_BACKOFF_BASE_MS, slot.authFailures, AUTH_BACKOFF_MAX_MS)
        } else {
            exponential(NETWORK_BACKOFF_BASE_MS, slot.consecutiveFailures, NETWORK_BACKOFF_MAX_MS)
        }
        // Up to +20% jitter so a fleet of failing servers does not retry in lockstep
        val delayMs = baseMs + Random.nextLong(baseMs / 5 + 1)
        slot.lastFailureKind = kind
        slot.retryAtNanos = System.nanoTime() + delayMs * 1_000_000
        slot.state = if (kind == FailureKind.AUTH) State.AUTH_LOCKED else State.BACKOFF
        return delayMs
    }

    private fun exponential(baseMs: Long, failures: Int, maxMs: Long): Long =
        SshSessionPolicyHelper.exponential(baseMs, failures, maxMs)

    private fun backoffMessage(node: FleetNode, slot: SshPoolSlot, waitMs: Long): String =
        SshSessionPolicyHelper.backoffMessage(
            target = "${userFor(node)}@${node.hostname}",
            isAuthFailure = slot.lastFailureKind == FailureKind.AUTH,
            consecutiveFailures = slot.consecutiveFailures,
            lastError = slot.lastError,
            waitMs = waitMs
        )

    internal fun classify(e: Throwable): FailureKind = SshSessionPolicyHelper.classify(e)

    /**
     * Disconnects a single [node]'s pooled SSH session on user demand while preserving
     * anti-lockout login budgets and backoff state (Invariant 3).
     */
    fun disconnectNode(
        node: FleetNode,
        reason: String = "manual_disconnect",
        resetAuthLockout: Boolean = false
    ): Boolean {
        val key = keyFor(node)
        val slot = synchronized(this) { slots[key] } ?: return false
        val locked = slot.mutex.tryLock()
        try {
            val session = synchronized(this) {
                if (resetAuthLockout) slot.resetLockout()
                slot.detach()
            }
            if (session == null) {
                if (resetAuthLockout) {
                    log("SSH_LOCKOUT_RESET", "$key reason=$reason")
                    bumpRevision()
                    return true
                }
                return false
            }
            log("SSH_DISCONNECT", "$key reason=$reason")
            runCatching { SshEngine.closeShellForNode(node, reason) }
            runCatching { SshPortForwardManager.stopForHost(node.hostname) }
            SshSessionPolicyHelper.disconnectSessionSafely(session)
            bumpRevision()
            return true
        } finally {
            if (locked) slot.mutex.unlock()
        }
    }

    /** Closes any pooled slot matching [hostname] and optionally clears its auth lockout & bumps generation. */
    fun disconnectHostname(
        hostname: String,
        reason: String = "host_credentials_changed",
        resetAuthLockout: Boolean = true
    ): Boolean {
        val clean = hostname.trim().lowercase()
        if (clean.isEmpty()) return false
        val matching = synchronized(this) {
            if (resetAuthLockout) generation++
            slots.entries
                .filter { (key, _) -> key.substringAfter('@').substringBeforeLast(':').equals(clean, ignoreCase = true) }
                .map { it.key to it.value }
        }
        if (matching.isEmpty()) return false
        runCatching { SshPortForwardManager.stopForHost(clean) }
        var changed = false
        matching.forEach { (key, slot) ->
            val locked = slot.mutex.tryLock()
            try {
                val session = synchronized(this) {
                    if (resetAuthLockout) {
                        slot.resetLockout()
                        changed = true
                    }
                    slot.detach()?.also { changed = true }
                }
                if (session != null) {
                    log("SSH_DISCONNECT", "$key reason=$reason")
                    SshSessionPolicyHelper.disconnectSessionSafely(session)
                } else if (resetAuthLockout) {
                    log("SSH_LOCKOUT_RESET", "$key reason=$reason")
                }
            } finally {
                if (locked) slot.mutex.unlock()
            }
        }
        if (changed) bumpRevision()
        return changed
    }

    fun applyKeepAliveInterval(isAppInForeground: Boolean) {
        val intervalMs = SshSessionPolicyHelper.keepAliveIntervalMs(isAppInForeground)
        slots.values.forEach { slot ->
            // Throws when the socket was closed meanwhile; such a session is replaced on its next use
            slot.session?.let { session -> runCatching { session.serverAliveInterval = intervalMs } }
        }
    }

    /**
     * Proactively closes idle pooled SSH sockets (no open channel and no PTY lease)
     * when the app enters background so mobile radios don't wake for SSH keepalives while keeping
     * any active interactive PTY terminal or in-flight SFTP transfer untouched.
     */
    fun disconnectIdleBackgroundSessions(reason: String = "app_background_battery_save"): Int {
        val toClose = mutableListOf<Pair<String, Session>>()
        slots.forEach { (key, slot) ->
            val locked = slot.mutex.tryLock()
            if (!locked) return@forEach
            try {
                val existing = slot.session
                if (existing != null && !isBusy(key, slot)) {
                    if (existing.isConnected) slot.loginBudget.sessionEndedWell()
                    slot.session = null
                    slot.endpoint = null
                    slot.reuseCount = 0
                    if (slot.state == State.CONNECTED) {
                        slot.state = State.IDLE
                    }
                    toClose.add(key to existing)
                }
            } finally {
                slot.mutex.unlock()
            }
        }
        toClose.forEach { (key, session) ->
            log("SSH_DISCONNECT", "$key reason=$reason")
            SshSessionPolicyHelper.disconnectSessionSafely(session)
        }
        if (toClose.isNotEmpty()) bumpRevision()
        return toClose.size
    }

    /**
     * Disconnects all currently connected pooled SSH sessions on user demand while preserving
     * per-host anti-lockout login budgets ([SshLoginBudget]) and backoff timers (Invariant 3).
     */
    fun disconnectConnectedSessions(reason: String = "manual_disconnect"): Int {
        var count = 0
        try { SshEngine.closeAllShells(reason) } catch (e: Exception) { com.opsdeck.app.model.SafeLog.w("SshConnectionManager", "catch", e) }
        runCatching { SshPortForwardManager.stopAll() }
        slots.forEach { (key, slot) ->
            val locked = slot.mutex.tryLock()
            try {
                val session = slot.detach() ?: return@forEach
                count++
                log("SSH_DISCONNECT", "$key reason=$reason")
                SshSessionPolicyHelper.disconnectSessionSafely(session)
            } finally {
                if (locked) slot.mutex.unlock()
            }
        }
        if (count > 0) bumpRevision()
        return count
    }

    /**
     * Clears transient [FailureKind.NETWORK] backoff for [node] so a manual user Refresh/Ping
     * immediately retries a server that just came back online after a reboot or blip.
     * Deliberately NEVER clears [FailureKind.AUTH] lockouts (fail2ban protection stays intact).
     */
    fun clearNetworkBackoff(node: FleetNode) {
        val key = keyFor(node)
        val cleared = synchronized(this) {
            val slot = slots[key] ?: return@synchronized false
            if (slot.lastFailureKind == FailureKind.AUTH) return@synchronized false
            slot.clearNetworkBackoff()
        }
        if (cleared) {
            log("SSH_BACKOFF_CLEARED", "$key reason=manual_refresh")
            bumpRevision()
        }
    }

    /** A new password for [hostname] was entered. Open sessions stay as they are. */
    fun forgetAuthLockout(hostname: String) {
        val reset = synchronized(this) {
            slots.filter { (key, slot) -> slot.isRefusedLoginOf(key, hostname) }.onEach { it.value.resetLockout() }.keys
        }
        reset.forEach { log("SSH_LOCKOUT_RESET", "$it reason=new_password") }
        if (reset.isNotEmpty()) bumpRevision()
    }

    /** Clears transient [FailureKind.NETWORK] backoffs across all nodes on manual fleet refresh. */
    fun clearAllNetworkBackoffs() {
        var clearedAny = false
        synchronized(this) {
            slots.values.forEach { slot ->
                if (slot.lastFailureKind != FailureKind.AUTH && (slot.retryAtNanos != null || slot.state == State.BACKOFF)) {
                    slot.clearNetworkBackoff()
                    clearedAny = true
                }
            }
        }
        if (clearedAny) {
            log("SSH_BACKOFF_CLEARED_ALL", "reason=manual_fleet_refresh")
            bumpRevision()
        }
    }

    /** Closes every session and forgets all backoff state; used when credentials change. */
    fun disconnectAll(reason: String) {
        runCatching { SshPortForwardManager.stopAll() }
        val dropped = synchronized(this) {
            generation++
            val snapshot = slots.toMap()
            slots.clear()
            snapshot
        }
        dropped.forEach { (key, slot) ->
            val session = slot.session ?: return@forEach
            slot.forgetSession()
            log("SSH_DISCONNECT", "$key reason=$reason")
            SshSessionPolicyHelper.disconnectSessionSafely(session)
        }
        bumpRevision()
    }

    /**
     * A new network (Wi-Fi/cellular switch, Tailscale up) is worth an early retry for servers that were unreachable.
     * Auth lockouts and the login budget still apply.
     */
    @Volatile
    private var lastObservedNetworkType: String? = null
    @Volatile
    private var lastObservedVpnActive: Boolean? = null

    fun onNetworkChanged() {
        slots.forEach { (key, slot) ->
            if (slot.lastFailureKind != FailureKind.AUTH && slot.retryAtNanos != null && slot.session == null) {
                slot.retryAtNanos = null
                slot.state = State.IDLE
                log("SSH_BACKOFF_CLEARED", "$key reason=network_changed")
            }
        }
    }

    /**
     * ISSUE-03 resolution: when the device switches physical/VPN transports (e.g., Wi-Fi <-> 5G or Tailscale VPN toggle),
     * clears network backoff and proactively drops idle pooled sockets (`activeChannels == 0`) that were bound to the
     * previous interface so the next maintenance command connects cleanly without waiting for a dead-socket timeout.
     */
    fun onTransportHandOff(networkType: String, isVpnActive: Boolean): Int {
        onNetworkChanged()
        val prevNet = lastObservedNetworkType
        val prevVpn = lastObservedVpnActive
        lastObservedNetworkType = networkType
        lastObservedVpnActive = isVpnActive
        if (prevNet == null || prevVpn == null) return 0
        if (prevNet == networkType && prevVpn == isVpnActive) return 0

        if (prevNet != networkType) {
            log("NETWORK_CHANGE", "net=${prevNet}->${networkType}")
        }
        if (prevVpn != isVpnActive) {
            log("VPN_CHANGE", "vpn=${prevVpn}->${isVpnActive}")
            log("TAILSCALE_CHANGE", "vpn_active=$isVpnActive")
        }

        var dropped = 0
        val transitionDesc = "${prevNet}->${networkType},vpn=${prevVpn}->${isVpnActive}"
        slots.forEach { (key, slot) ->
            if (ptyCount(key) > 0) {
                log("PTY_NETWORK_CHANGE", "$key transition=$transitionDesc action=verify_or_reconnect")
            }
            if (isBusy(key, slot) || slot.mutex.isLocked) return@forEach
            if (!slot.mutex.tryLock()) return@forEach
            try {
                val existing = slot.session
                if (existing != null && !isBusy(key, slot)) {
                    slot.forgetSession()
                    dropped++
                    log("SSH_DISCONNECT", "$key reason=transport_handoff($transitionDesc)")
                    SshSessionPolicyHelper.disconnectSessionSafely(existing)
                }
            } finally {
                slot.mutex.unlock()
            }
        }
        try {
            SshEngine.notifyPtyNetworkChange(transitionDesc)
        } catch (e: Exception) { com.opsdeck.app.model.SafeLog.w("SshConnectionManager", "catch", e) }
        if (dropped > 0) bumpRevision()
        return dropped
    }

    fun status(node: FleetNode): ServerStatus? {
        val slot = slots[keyFor(node)] ?: return null
        val retryInMs = slot.retryAtNanos?.let { ((it - System.nanoTime()) / 1_000_000).coerceAtLeast(0L) } ?: 0L
        val session = slot.session
        val isActuallyConnected = slot.state == State.CONNECTED && session?.isConnected == true
        return ServerStatus(
            state = if (slot.state == State.CONNECTED && !isActuallyConnected) State.IDLE else slot.state,
            endpoint = if (isActuallyConnected) slot.endpoint?.toString() else null,
            consecutiveFailures = slot.consecutiveFailures,
            lastFailureKind = slot.lastFailureKind,
            lastError = slot.lastError,
            retryInMs = retryInMs,
            reuseCount = if (isActuallyConnected) slot.reuseCount else 0,
            lastActivityEpochMs = slot.lastActivityEpochMs
        )
    }

    /** Recent connection events, oldest first, for diagnostics and tests. Never contains credentials. */
    fun recentEvents(): List<String> = synchronized(events) { events.toList() }

    fun resetForTests() {
        synchronized(this) {
            generation++
            slots.values.forEach { slot ->
                slot.session?.let { try { it.disconnect() } catch (e: Exception) { com.opsdeck.app.model.SafeLog.w("SshConnectionManager", "catch", e) } }
            }
            slots.clear()
            ptyLeases.clear()
            events.clear()
            lastObservedNetworkType = null
            lastObservedVpnActive = null
        }
        bumpRevision()
    }

    internal fun log(event: String, detail: String) {
        val line = "$event $detail"
        synchronized(events) {
            events.addLast("${System.currentTimeMillis()} $line")
            while (events.size > MAX_EVENTS) events.removeFirst()
        }
        SshSessionPolicyHelper.logEvent(TAG, event, line)
    }

}
