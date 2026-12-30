package com.opsdeck.app.model

import com.jcraft.jsch.Session
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** What the shared session is wanted for. */
internal enum class SshPurpose {
    /** A command, files, a stream or a tunnel. */
    CHANNEL,
    SHELL,
    /** The shell was lost. It has a small login budget of its own. */
    SHELL_AGAIN
}

/** When a connection turns out to be dead, the work can be done once more on a new one. */
internal enum class SshRepeat { NEVER, BEFORE_START, ALWAYS }

/**
 * All SSH of the app: one session per server, shared by everything that needs one. [AppContainer] makes the pool the app
 * uses; a test can make its own.
 *
 * [use] is the only door to a session. It finds one or logs in, counts the use, keeps the time limit, ends at once when
 * the caller is cancelled and cleans up. The other classes here only say what to do with the session.
 */
class SshPool internal constructor(private val settings: () -> SecurityPreferences? = { null }) {
    /** For what must go on when its caller is gone, like a login others wait for and the closing of channels. */
    internal val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** False until the activity starts, so a process started only for background work counts as background. */
    internal val inForeground = MutableStateFlow(false)
    internal var isAppInForeground: Boolean
        get() = inForeground.value
        set(value) {
            inForeground.value = value
        }

    internal val sessions = SshConnectionManager(scope) { SshPolicy.keepAliveIntervalMs(isAppInForeground) }
    internal val identity = SshIdentity(settings)
    internal val roundTrips = SshRoundTrips()
    internal val commands = SshStreamExecutor(this)
    internal val files = SftpClient(this)
    internal val transfers = SftpTransfers(this)
    internal val speed = SshBandwidthProber(this)
    internal val shells = SshInteractiveShellController(this)
    internal val tabs by lazy { TerminalTabs(this) }
    val tunnels = SshPortForwardManager(this)

    init {
        identity.onReplaced = {
            shells.closeAll("credentials_changed")
            disconnectAll("credentials_changed")
        }
    }

    internal fun log(event: String, detail: String) = sessions.events.add(event, detail)

    /**
     * Runs [block] with the session of [node]. [limitMs] is for [block] alone, never for the login, which has limits of
     * its own; when it is over, the result is that of [onLimit]. [replacing] is a session that failed the caller before.
     */
    internal suspend fun <T> use(
        node: FleetNode,
        limitMs: Long? = null,
        onLimit: () -> T = { error("The server took too long") },
        repeat: SshRepeat = SshRepeat.NEVER,
        purpose: SshPurpose = SshPurpose.CHANNEL,
        replacing: Session? = null,
        block: suspend (SshLease) -> T
    ): T = withContext(Dispatchers.IO) { useAndRepeat(node, limitMs, onLimit, repeat, purpose, replacing, block) }

    private suspend fun <T> useAndRepeat(
        node: FleetNode,
        limitMs: Long?,
        onLimit: () -> T,
        repeat: SshRepeat,
        purpose: SshPurpose,
        replacing: Session?,
        block: suspend (SshLease) -> T
    ): T {
        var failed = replacing
        var isRepeated = repeat == SshRepeat.NEVER
        while (true) {
            val lease = hold(node, purpose, failed)
            try {
                return lease.runWithin(limitMs, onLimit, block)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val isDead = !lease.session.isConnected || isDeadSessionError(e)
                if (isRepeated || !isDead || (repeat == SshRepeat.BEFORE_START && lease.hasStarted)) throw e
                isRepeated = true
                failed = lease.session
                log("SSH_RETRY", "${SshConnectionManager.keyFor(node)} once after dead session: ${e.message}")
            } finally {
                // Before the next login, or this use would look like somebody else who still needs the session
                lease.release()
            }
        }
    }

    private class Done<T>(val result: T)

    private suspend fun <T> SshLease.runWithin(limitMs: Long?, onLimit: () -> T, block: suspend (SshLease) -> T): T {
        val lease = this
        val result = if (limitMs == null) {
            interruptible { block(lease) }
        } else {
            val done = withTimeoutOrNull(limitMs) { interruptible { Done(block(lease)) } } ?: return onLimit()
            done.result
        }
        sawTraffic()
        return result
    }

    /**
     * Like [use] for something that stays, such as a tunnel: the caller has to release the lease. Call it on an I/O
     * thread and do not switch threads around it, because a cancel there would lose the lease.
     */
    internal suspend fun hold(node: FleetNode, purpose: SshPurpose = SshPurpose.CHANNEL, replacing: Session? = null): SshLease {
        val lease = SshLease(node, scope, isCounted = purpose == SshPurpose.CHANNEL)
        try {
            sessions.acquire(targetOf(node), lease, replacing, isPtyRecovery = purpose == SshPurpose.SHELL_AGAIN)
            return lease
        } catch (e: Throwable) {
            lease.release()
            throw e
        }
    }

    private fun targetOf(node: FleetNode): SshTarget {
        identity.loadIfMissing(node, ::loadIdentity)
        // Read before the credentials, so a login can never be kept under credentials that changed meanwhile
        val generation = sessions.generation
        val credentials = identity.credentialsFor(node)
        val endpoints = SshRoutes.endpointsOf(node)
        check(endpoints.isNotEmpty()) { "No candidate host IP configured for ${node.hostname}" }
        val prefs = settings()
        return SshTarget(
            node = node,
            user = SshConnectionManager.userFor(node),
            endpoints = endpoints,
            credentials = credentials,
            generation = generation,
            isStrict = prefs?.strictHostKeyChecking == true,
            knownServer = { prefs?.sshServerAddresses?.knownServer(node, it.host, it.port) },
            onTrustNewHost = identity::trustHostKey
        )
    }

    /** Reads the saved sign-in, the routing mode and the idle time again. */
    internal fun loadIdentity() {
        val prefs = identity.load()
        SshRuntimeContext.routingMode = prefs.routingMode
        sessions.setIdleTimeoutMinutes(prefs.sshIdleTimeoutMinutes)
    }

    internal fun setAdHocPassword(hostname: String, password: String?) {
        val isNew = !password.isNullOrEmpty() && password != identity.resolver.getAdHocPassword(hostname)
        identity.resolver.setAdHocPassword(hostname, password)
        // The wait after a refused login was for the password before
        if (isNew) sessions.forgetAuthLockout(hostname)
    }

    /** Connection state, backoff and last failure for [node]'s server; null if the app has not tried it yet. */
    internal fun connectionStatus(node: FleetNode): SshServerStatus? = sessions.status(node)

    /** Ends the session of [node] with its shells and tunnels. False when there was none. */
    internal fun disconnectNode(node: FleetNode, reason: String = "manual_disconnect", resetAuthLockout: Boolean = false): Boolean =
        sessions.disconnectNode(node, reason, resetAuthLockout) {
            shells.closeForNode(node, reason)
            tunnels.stopForHost(node.hostname)
        }

    /** After a change of the sign-in for [hostname]: its sessions end, and it may be tried again at once. */
    internal fun disconnectHostname(hostname: String, reason: String): Boolean =
        sessions.disconnectHostname(hostname, reason) { tunnels.stopForHost(hostname) }

    internal fun disconnectConnectedSessions(reason: String = "manual_disconnect"): Int {
        shells.closeAll(reason)
        tunnels.stopAll()
        return sessions.disconnectConnectedSessions(reason)
    }

    internal fun disconnectAll(reason: String) {
        tunnels.stopAll()
        sessions.disconnectAll(reason)
    }

    internal fun onTransportHandOff(networkType: String, isVpnActive: Boolean): Int =
        sessions.onTransportHandOff(networkType, isVpnActive, shells::onNetworkChange)

    private var idleSessionsJob: Job? = null
    private var backgroundedAtMs = 0L

    /** Called when the app moves to background (ON_STOP) so idle PTY tabs stop waking the radio with heartbeats. */
    internal fun onAppBackgrounded() {
        isAppInForeground = false
        sessions.applyKeepAliveInterval(SshPolicy.keepAliveIntervalMs(false))
        backgroundedAtMs = monotonicNowMs()
        idleSessionsJob?.cancel()
        idleSessionsJob = scope.launch {
            delay(IDLE_SESSIONS_GRACE_MS)
            sessions.disconnectIdleBackgroundSessions()
        }
    }

    /** Called when the app returns to the foreground (ON_START) to immediately verify PTY liveness after Doze. */
    internal fun onAppForegrounded() {
        isAppInForeground = true
        endGraceForIdleSessions()
        sessions.applyKeepAliveInterval(SshPolicy.keepAliveIntervalMs(true))
        shells.checkAll()
    }

    /** Android may have frozen the app meanwhile. Sessions that old are likely dead, and finding out takes a while. */
    private fun endGraceForIdleSessions() {
        idleSessionsJob?.cancel()
        idleSessionsJob = null
        val awayMs = if (backgroundedAtMs > 0L) monotonicNowMs() - backgroundedAtMs else 0L
        backgroundedAtMs = 0L
        if (awayMs >= IDLE_SESSIONS_GRACE_MS) sessions.disconnectIdleBackgroundSessions("back_after_a_while")
    }

    companion object {
        const val STRICT_TIMEOUT_MS = 3000

        /** The file picker and a look at another app take less than this, and each new login costs time and budget. */
        internal const val IDLE_SESSIONS_GRACE_MS = 90_000L

        internal fun monotonicNowMs(): Long = System.nanoTime() / 1_000_000L

        /**
         * True only for SSH transport failures that mean the shared pooled session is gone. Local errors (a local
         * FileOutputStream failing, FileNotFoundException, editor size limits, ...) must NOT tear down the shared session.
         * Callers that hold the session should also check `!session.isConnected`, which is the authoritative signal.
         */
        internal fun isDeadSessionError(e: Throwable): Boolean = SshRoutingPolicy.isDeadSessionError(e)
    }
}
