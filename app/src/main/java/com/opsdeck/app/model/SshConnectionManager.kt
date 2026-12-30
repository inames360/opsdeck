package com.opsdeck.app.model

import com.jcraft.jsch.Session
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The sessions of an [SshPool]: one per server, shared by screens, sheets and WorkManager workers. Concurrent requests
 * wait for a single login instead of starting their own ([SshLoginGate] says when one is allowed).
 *
 * Also implements the Idle Session Monitor: sessions are reused across maintenance operations (100 actions = 1 login)
 * and disconnected after [idleTimeoutMs] of inactivity (default 30 minutes; configurable to 15m, 30m, 60m, or Never).
 */
internal class SshConnectionManager(private val scope: CoroutineScope, keepAliveMs: () -> Int) {

    /** Inactivity timeout in milliseconds (0L = Never disconnect idle sessions; default = 30 minutes). */
    @Volatile
    var idleTimeoutMs: Long = DEFAULT_IDLE_TIMEOUT_MINUTES * 60_000L

    fun setIdleTimeoutMinutes(minutes: Int) {
        idleTimeoutMs = if (minutes <= 0) 0L else minutes.toLong() * 60_000L
    }

    private val acquireCallCounter = AtomicInteger(0)

    /** Test hook: gives out a session before any JSch session or network socket is created. */
    @Volatile
    internal var testAcquireInterceptor: ((FleetNode, List<SshEndpoint>) -> Session)? = null

    internal fun acquireCallCount(): Int = acquireCallCounter.get()

    val events = SshEventLog()
    private val slots = ConcurrentHashMap<String, SshPoolSlot>()

    /** PTY leases per server key. Only [whileShellIsOpen] changes them, so no session detach or [disconnectAll] can reset them. */
    private val ptyLeases = ConcurrentHashMap<String, AtomicInteger>()
    private fun ptyCount(key: String): Int = ptyLeases[key]?.get() ?: 0

    /** True while [slot] carries a short-lived channel or a live PTY lease. */
    private fun isBusy(key: String, slot: SshPoolSlot): Boolean = slot.uses.isNotEmpty() || ptyCount(key) > 0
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

    private val gate = SshLoginGate(scope, events, keepAliveMs, keep = { slot, target, link ->
        synchronized(this) {
            val isCurrent = generation == target.generation
            if (link != null && isCurrent) slot.store(link)
            isCurrent
        }
    }, onChange = ::bumpRevision)

    fun usesOf(node: FleetNode): Int = slots[keyFor(node)]?.uses?.size ?: 0

    /** Returns true if [node] currently has an active interactive PTY shell session. */
    fun hasActivePtyShell(node: FleetNode): Boolean = ptyCount(keyFor(node)) > 0

    /** Keeps the session of [node] for a terminal, also in the pauses while its shell is lost and comes back. */
    suspend fun <T> whileShellIsOpen(node: FleetNode, block: suspend () -> T): T {
        val key = keyFor(node)
        ptyLeases.compute(key) { _, count -> (count ?: AtomicInteger(0)).also { it.incrementAndGet() } }
        slots[key]?.touch()
        try {
            return block()
        } finally {
            ptyLeases.computeIfPresent(key) { _, count -> if (count.decrementAndGet() <= 0) null else count }
            slots[key]?.touch()
        }
    }

    /** Marks any currently connected session as active (used by interactive shell writes). */
    fun recordActiveShellWrite() {
        val nowNanos = System.nanoTime()
        val nowMs = System.currentTimeMillis()
        slots.values.forEach { slot ->
            if (slot.session?.isConnected == true) slot.touch(nowNanos, nowMs)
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
        return SshPolicy.computeNextIdleCheckDelayMs(activePairs, maxIdleMs, nowNanos, nowEpochMs)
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
        return dropUnused { slot, session ->
            val idleMs = (nowNanos - slot.lastActivityNanos) / 1_000_000L
            val wallIdleMs = if (slot.lastActivityEpochMs > 0L) (nowEpochMs - slot.lastActivityEpochMs).coerceAtLeast(0L) else 0L
            val effectiveIdleMs = maxOf(idleMs, wallIdleMs)
            when {
                !session.isConnected -> "connection_lost idle_ms=$effectiveIdleMs"
                effectiveIdleMs >= maxIdleMs -> "idle_timeout idle_ms=$effectiveIdleMs"
                else -> null
            }
        }
    }

    /**
     * Proactively closes idle pooled SSH sockets (no open channel and no PTY lease)
     * when the app enters background so mobile radios don't wake for SSH keepalives while keeping
     * any active interactive PTY terminal or in-flight SFTP transfer untouched.
     */
    fun disconnectIdleBackgroundSessions(reason: String = "app_background_battery_save"): Int = dropUnused { _, _ -> reason }

    /** Closes the sessions nobody uses for which [reasonOf] gives a reason. A server with a login under way is left alone. */
    private fun dropUnused(endsWell: Boolean = true, reasonOf: (SshPoolSlot, Session) -> String?): Int {
        var dropped = 0
        slots.forEach { (key, slot) ->
            if (isBusy(key, slot) || !slot.mutex.tryLock()) return@forEach
            try {
                val session = slot.session ?: return@forEach
                if (isBusy(key, slot)) return@forEach
                val reason = reasonOf(slot, session) ?: return@forEach
                slot.forgetSession(endedWell = endsWell && session.isConnected)
                dropped++
                events.add("SSH_DISCONNECT", "$key reason=$reason")
                closeSession(session)
            } finally {
                slot.mutex.unlock()
            }
        }
        if (dropped > 0) bumpRevision()
        return dropped
    }

    /** Returns an instantaneous summary of all pooled SSH sessions across the fleet. */
    fun poolSummary(): SshPoolSummary {
        val connected = slots.values.filter { it.state == SshConnectionState.CONNECTED && it.session?.isConnected == true }
        return SshPoolSummary(
            connectedSessions = connected.size,
            reusedSessions = connected.count { it.reuseCount > 0 },
            totalReuseCount = connected.sumOf { it.reuseCount }
        )
    }

    /**
     * Gives [lease] the live session for the server of [target], logging in only when there is none. [replacing] is the
     * session a caller just saw fail: it is dropped only if it is still the cached one, so callers that hit the same dead
     * session together trigger one reconnect between them, not one each.
     *
     * Callers that come while a login runs wait for it. It is cancelled as soon as none of them waits any more.
     */
    suspend fun acquire(target: SshTarget, lease: SshLease, replacing: Session? = null, isPtyRecovery: Boolean = false) {
        acquireCallCounter.incrementAndGet()
        val key = keyFor(target.node)
        val slot = slots.getOrPut(key) { SshPoolSlot() }
        testAcquireInterceptor?.let {
            lease.attach(slot, it(target.node, target.endpoints))
            return
        }
        require(target.endpoints.isNotEmpty()) { "No candidate host IP configured for ${target.node.hostname}" }
        events.add("SSH_ACQUIRE", "$key endpoints=${target.endpoints.joinToString(",")}")
        slot.waiting.incrementAndGet()
        try {
            slot.mutex.lock()
            var isLoginRunning = false
            val login = try {
                val existing = reusableSession(slot, key, target, replacing, isPtyRecovery)
                if (existing != null) {
                    lease.attach(slot, existing)
                    return
                }
                val now = System.nanoTime()
                gate.refuseIfPaused(target, key, slot, isPtyRecovery, now)
                slot.loginBudget.loginStarts(isPtyRecovery, now)
                gate.start(slot, key, target).also { isLoginRunning = true }
            } finally {
                if (!isLoginRunning) slot.mutex.unlock()
            }
            lease.attach(slot, login.await().getOrThrow())
        } finally {
            if (slot.waiting.decrementAndGet() == 0) slot.login?.cancel()
        }
    }

    /** The session that is there, or null after a dead or unwanted one was dropped. */
    private fun reusableSession(slot: SshPoolSlot, key: String, target: SshTarget, replacing: Session?, isPtyRecovery: Boolean): Session? {
        val existing = slot.session ?: return null
        val now = System.nanoTime()
        val connectedVia = slot.endpoint
        val wallIdleExpired = idleTimeoutMs > 0L && slot.lastActivityEpochMs > 0L &&
            (System.currentTimeMillis() - slot.lastActivityEpochMs) >= idleTimeoutMs
        // Never expire a session for idle timeout while a PTY shell or channel is actively open
        val isIdleExpired = idleTimeoutMs > 0L && !isBusy(key, slot) &&
            ((now - slot.lastActivityNanos) >= idleTimeoutMs * 1_000_000L || wallIdleExpired)

        // If a background/telemetry caller reports `replacing = existing` while an interactive PTY shell is open,
        // verify whether the underlying SSH transport is actually dead before tearing down the user's PTY session.
        // A download or a tunnel gets the same care: a slow line answers late, and that is no reason to end it.
        val isReportedButAlive = existing === replacing && !isPtyRecovery && existing.isConnected &&
            (ptyCount(key) > 0 || slot.carriesTraffic(now)) && SshJsch.takesKeepAlive(existing)

        val dropReason = when {
            isReportedButAlive -> null
            existing === replacing -> "reported_failed"
            !existing.isConnected -> "connection_lost"
            isIdleExpired -> "idle_timeout"
            connectedVia == null || (!isBusy(key, slot) && connectedVia !in target.endpoints) -> "route_changed"
            else -> null
        }
        if (dropReason == null) {
            slot.reuseCount++
            slot.touch(now)
            events.add("SSH_REUSE_EXISTING_SESSION", "$key via ${slot.endpoint} reuse_count=${slot.reuseCount}")
            bumpRevision()
            return existing
        }
        slot.forgetSession(endedWell = dropReason == "idle_timeout" || dropReason == "route_changed")
        events.add("SSH_DISCONNECT", "$key reason=$dropReason")
        bumpRevision()
        SshJsch.disconnect(existing)
        return null
    }

    /** Closing talks to the server, which the main thread may not do. */
    private fun closeSession(session: Session) = scope.runOffMain { SshJsch.disconnect(session) }

    private inline fun <T> SshPoolSlot.lockedIfFree(action: () -> T): T {
        val isLocked = mutex.tryLock()
        try {
            return action()
        } finally {
            if (isLocked) mutex.unlock()
        }
    }

    /**
     * Disconnects a single [node]'s pooled SSH session on user demand while preserving
     * anti-lockout login budgets and backoff state (Invariant 3). [beforeClose] ends the shells and tunnels on it.
     */
    fun disconnectNode(node: FleetNode, reason: String, resetAuthLockout: Boolean = false, beforeClose: () -> Unit = {}): Boolean {
        val key = keyFor(node)
        val slot = synchronized(this) { slots[key] } ?: return false
        return slot.lockedIfFree {
            val session = synchronized(this) {
                if (resetAuthLockout) slot.resetLockout()
                slot.detach()
            }
            if (session != null) {
                events.add("SSH_DISCONNECT", "$key reason=$reason")
                beforeClose()
                closeSession(session)
            } else if (resetAuthLockout) {
                events.add("SSH_LOCKOUT_RESET", "$key reason=$reason")
            }
            val hasChanged = session != null || resetAuthLockout
            if (hasChanged) bumpRevision()
            hasChanged
        }
    }

    /** Closes any pooled slot matching [hostname] and optionally clears its auth lockout & bumps generation. */
    fun disconnectHostname(hostname: String, reason: String, resetAuthLockout: Boolean = true, beforeClose: () -> Unit = {}): Boolean {
        val clean = hostname.trim().lowercase()
        if (clean.isEmpty()) return false
        val matching = synchronized(this) {
            if (resetAuthLockout) generation++
            slots.filterKeys { hostnameOf(it).equals(clean, ignoreCase = true) }
        }
        if (matching.isEmpty()) return false
        beforeClose()
        var changed = false
        matching.forEach { (key, slot) ->
            slot.lockedIfFree {
                val session = synchronized(this) {
                    if (resetAuthLockout) slot.resetLockout()
                    slot.detach()
                }
                if (session != null || resetAuthLockout) changed = true
                if (session != null) {
                    events.add("SSH_DISCONNECT", "$key reason=$reason")
                    closeSession(session)
                } else if (resetAuthLockout) {
                    events.add("SSH_LOCKOUT_RESET", "$key reason=$reason")
                }
            }
        }
        if (changed) bumpRevision()
        return changed
    }

    /**
     * Disconnects all currently connected pooled SSH sessions on user demand while preserving
     * per-host anti-lockout login budgets ([SshLoginBudget]) and backoff timers (Invariant 3).
     */
    fun disconnectConnectedSessions(reason: String): Int {
        var count = 0
        slots.forEach { (key, slot) ->
            slot.lockedIfFree {
                val session = slot.detach() ?: return@lockedIfFree
                count++
                events.add("SSH_DISCONNECT", "$key reason=$reason")
                closeSession(session)
            }
        }
        if (count > 0) bumpRevision()
        return count
    }

    /** Closes every session and forgets all backoff state; used when credentials change. */
    fun disconnectAll(reason: String) {
        val dropped = synchronized(this) {
            generation++
            val snapshot = slots.toMap()
            slots.clear()
            snapshot
        }
        dropped.forEach { (key, slot) ->
            val session = slot.session ?: return@forEach
            slot.forgetSession()
            events.add("SSH_DISCONNECT", "$key reason=$reason")
            closeSession(session)
        }
        bumpRevision()
    }

    fun applyKeepAliveInterval(intervalMs: Int) {
        slots.values.forEach { slot ->
            // Throws when the socket was closed meanwhile; such a session is replaced on its next use
            slot.session?.let { session -> runCatching { session.serverAliveInterval = intervalMs } }
        }
    }

    /** Returns true when [node] is currently paused by anti-lockout network or auth backoff. */
    fun isHostInBackoff(node: FleetNode): Boolean {
        val st = status(node) ?: return false
        return (st.state == SshConnectionState.BACKOFF || st.state == SshConnectionState.AUTH_LOCKED) && st.retryInMs > 0L
    }

    /**
     * Clears transient [SshFailureKind.NETWORK] backoff for [node] so a manual user Refresh/Ping
     * immediately retries a server that just came back online after a reboot or blip.
     * Deliberately NEVER clears [SshFailureKind.AUTH] lockouts (fail2ban protection stays intact).
     */
    fun clearNetworkBackoff(node: FleetNode) {
        val key = keyFor(node)
        val cleared = synchronized(this) {
            val slot = slots[key] ?: return@synchronized false
            if (slot.lastFailureKind == SshFailureKind.AUTH) return@synchronized false
            slot.clearNetworkBackoff()
        }
        if (cleared) {
            events.add("SSH_BACKOFF_CLEARED", "$key reason=manual_refresh")
            bumpRevision()
        }
    }

    /** Clears transient [SshFailureKind.NETWORK] backoffs across all nodes on manual fleet refresh. */
    fun clearAllNetworkBackoffs() {
        val cleared = synchronized(this) {
            slots.values.filter { it.lastFailureKind != SshFailureKind.AUTH }.count { it.clearNetworkBackoff() }
        }
        if (cleared > 0) {
            events.add("SSH_BACKOFF_CLEARED_ALL", "reason=manual_fleet_refresh")
            bumpRevision()
        }
    }

    /** A new password for [hostname] was entered. Open sessions stay as they are. */
    fun forgetAuthLockout(hostname: String) {
        val reset = synchronized(this) {
            slots.filter { (key, slot) -> slot.isRefusedLoginOf(key, hostname) }.onEach { it.value.resetLockout() }.keys
        }
        reset.forEach { events.add("SSH_LOCKOUT_RESET", "$it reason=new_password") }
        if (reset.isNotEmpty()) bumpRevision()
    }

    @Volatile
    private var lastObservedNetworkType: String? = null
    @Volatile
    private var lastObservedVpnActive: Boolean? = null

    /**
     * A new network (Wi-Fi/cellular switch, Tailscale up) is worth an early retry for servers that were unreachable.
     * Auth lockouts and the login budget still apply.
     */
    private fun onNetworkChanged() {
        slots.forEach { (key, slot) ->
            if (slot.lastFailureKind != SshFailureKind.AUTH && slot.retryAtNanos != null && slot.session == null) {
                slot.retryAtNanos = null
                slot.state = SshConnectionState.IDLE
                events.add("SSH_BACKOFF_CLEARED", "$key reason=network_changed")
            }
        }
    }

    /**
     * When the device switches physical/VPN transports (e.g., Wi-Fi <-> 5G or Tailscale VPN toggle), clears network
     * backoff and drops the sessions nobody uses, which were bound to the previous interface, so the next maintenance
     * command connects cleanly without waiting for a dead-socket timeout. [tellShells] gets the change.
     */
    fun onTransportHandOff(networkType: String, isVpnActive: Boolean, tellShells: (String) -> Unit = {}): Int {
        onNetworkChanged()
        val prevNet = lastObservedNetworkType
        val prevVpn = lastObservedVpnActive
        lastObservedNetworkType = networkType
        lastObservedVpnActive = isVpnActive
        if (prevNet == null || prevVpn == null) return 0
        if (prevNet == networkType && prevVpn == isVpnActive) return 0

        if (prevNet != networkType) {
            events.add("NETWORK_CHANGE", "net=${prevNet}->${networkType}")
        }
        if (prevVpn != isVpnActive) {
            events.add("VPN_CHANGE", "vpn=${prevVpn}->${isVpnActive}")
            events.add("TAILSCALE_CHANGE", "vpn_active=$isVpnActive")
        }
        val transitionDesc = "${prevNet}->${networkType},vpn=${prevVpn}->${isVpnActive}"
        slots.keys.filter { ptyCount(it) > 0 }.forEach { key ->
            events.add("PTY_NETWORK_CHANGE", "$key transition=$transitionDesc action=verify_or_reconnect")
        }
        val dropped = dropUnused(endsWell = false) { _, _ -> "transport_handoff($transitionDesc)" }
        tellShells(transitionDesc)
        return dropped
    }

    fun status(node: FleetNode): SshServerStatus? {
        val slot = slots[keyFor(node)] ?: return null
        val retryInMs = slot.retryAtNanos?.let { ((it - System.nanoTime()) / 1_000_000).coerceAtLeast(0L) } ?: 0L
        val isActuallyConnected = slot.state == SshConnectionState.CONNECTED && slot.session?.isConnected == true
        return SshServerStatus(
            state = if (slot.state == SshConnectionState.CONNECTED && !isActuallyConnected) SshConnectionState.IDLE else slot.state,
            endpoint = if (isActuallyConnected) slot.endpoint?.toString() else null,
            consecutiveFailures = slot.consecutiveFailures,
            lastFailureKind = slot.lastFailureKind,
            lastError = slot.lastError,
            retryInMs = retryInMs,
            reuseCount = if (isActuallyConnected) slot.reuseCount else 0,
            lastActivityEpochMs = slot.lastActivityEpochMs
        )
    }

    companion object {
        const val DEFAULT_IDLE_TIMEOUT_MINUTES = 30

        fun userFor(node: FleetNode) = node.sshUser.ifBlank { com.opsdeck.app.config.AppCatalog.current.nodes.defaultSshUser.ifBlank { "root" } }

        /** One logical server, whichever route reaches it, so changing the routing mode cannot leave a second session behind. */
        fun keyFor(node: FleetNode) = "${userFor(node)}@${node.hostname.lowercase()}:${node.sshPort}"

        /** The other way round, from the key of a slot. */
        fun hostnameOf(key: String) = key.substringAfter('@').substringBeforeLast(':')
    }
}
