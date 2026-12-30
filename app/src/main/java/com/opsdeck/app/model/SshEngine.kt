package com.opsdeck.app.model

import android.content.Context
import com.jcraft.jsch.ChannelSftp
import com.jcraft.jsch.ChannelShell
import com.jcraft.jsch.Session
import java.io.File
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CodingErrorAction
import java.util.concurrent.atomic.AtomicReference
import java.io.OutputStream
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Typed SSH command execution result replacing string-prefix `"ERROR:"` parsing for new callers. */
data class SshCommandResult(
    val exitCode: Int,
    val stdout: String,
    val stderr: String,
    val error: String? = null
) {
    val isSuccess: Boolean get() = error == null && exitCode == 0

    fun toLegacyString(): String = when {
        error != null -> if (error.startsWith("ERROR:")) error else "ERROR: $error"
        exitCode != 0 -> {
            if (stdout.isNotEmpty() && stderr.isEmpty()) "ERROR: Remote command exited $exitCode: $stdout"
            else "ERROR: Remote command exited $exitCode: ${stderr.ifEmpty { stdout }}"
        }
        stdout.isNotEmpty() -> stdout
        stderr.isNotEmpty() -> stderr
        else -> ""
    }
}

object SshEngine {

    const val STRICT_TIMEOUT_MS = 3000

    /**
     * Reboot detached from the SSH channel: the session dies mid-reboot, so a foreground `reboot` reports
     * failure (and could be re-run by the dead-session retry). Pre-checks root / passwordless sudo instead.
     */
    /** Single-quotes [raw] for safe POSIX shell interpolation (`'` -> `'\''`). */
    fun shellQuote(raw: String): String = SshRoutingPolicy.shellQuote(raw)

    const val SAFE_REBOOT_COMMAND =
        "if [ \"\$(id -u)\" = \"0\" ]; then nohup sh -c 'sleep 1; reboot || shutdown -r now' >/dev/null 2>&1 & echo REBOOT_SCHEDULED; " +
            "elif sudo -n true 2>/dev/null; then nohup sh -c 'sleep 1; sudo -n reboot || sudo -n shutdown -r now' >/dev/null 2>&1 & echo REBOOT_SCHEDULED; " +
            "else echo 'Reboot requires root or passwordless sudo (sudo -n)' >&2; exit 1; fi"

    internal const val CONNECT_TIMEOUT_MS = 10_000

    /** Pre-compiled OSC window-title regex so interactive PTY output never recompiles Regex per chunk. */
    private val OSC_SEQUENCE_REGEX = Regex("\\x1B\\][^\\x07\\x1B]*(?:\\x07|\\x1B\\\\)")

    /** Shared read-only zeroed 128 KB payload buffer for upload speed tests to avoid per-test heap allocation. */

    internal const val MAX_RTT_ENTRIES = 64

    /** SSH channel-open round trip per server, measured on the shared session instead of a separate TCP probe. */
    private val channelRoundTripMs = ConcurrentHashMap<String, Long>()

    @Volatile
    private var credentials: SshCredentials? = null

    /** Extracted pure-JVM credential precedence & ephemeral ad-hoc password resolver. */
    internal val credentialResolver = SshCredentialResolver()

    /** Dedicated lock for fast in-memory credential swaps (never held across network/disk I/O). */
    private val credentialLock = Any()

    fun setAdHocPassword(hostname: String, password: String?) {
        val isNew = !password.isNullOrEmpty() && password != credentialResolver.getAdHocPassword(hostname)
        credentialResolver.setAdHocPassword(hostname, password)
        // The wait after a refused login was for the password before
        if (isNew) SshConnectionManager.forgetAuthLockout(hostname)
    }

    fun clearAdHocPassword(hostname: String?) =
        credentialResolver.clearAdHocPassword(hostname)

    fun clearAllAdHocPasswords() =
        credentialResolver.clearAllAdHocPasswords()

    var appContext: Context?
        get() = SshRuntimeContext.appContext
        set(value) {
            SshRuntimeContext.appContext = value
        }

    internal val ioCleanupScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    const val DEFAULT_SHELL_SESSION_ID = "tab-1"
    const val MAX_TERMINAL_TABS = 3

    internal class ShellSessionSlot(val sessionId: String) {
        val lock = Any()
        @Volatile var activeShellChannel: ChannelShell? = null
        @Volatile var shellOutputStream: OutputStream? = null
        @Volatile var lastShellWriteMs: Long = 0L
        @Volatile var activeShellNode: FleetNode? = null
        @Volatile var activeShellSession: Session? = null
        val pendingPtyResize = AtomicReference<Pair<Int, Int>?>(null)
        @Volatile var terminalCols: Int = 80
        @Volatile var terminalRows: Int = 24
        val shellWriteQueue = ConcurrentLinkedQueue<ByteArray>()
        val shellWakeupSignal = Channel<Unit>(Channel.CONFLATED)
        val manualShellDisconnect = AtomicBoolean(false)
        val networkChangePending = AtomicBoolean(false)
        @Volatile var lastNetworkChangeDesc: String = ""
        val foregroundHeartbeatPending = AtomicBoolean(false)
    }

    internal val shellSlots = ConcurrentHashMap<String, ShellSessionSlot>()

    internal fun slotFor(sessionId: String = DEFAULT_SHELL_SESSION_ID): ShellSessionSlot =
        shellSlots.computeIfAbsent(sessionId) { ShellSessionSlot(it) }

    var routingMode: String
        get() = SshRuntimeContext.routingMode
        set(value) {
            SshRuntimeContext.routingMode = value
        }

    fun loadIdentity(context: Context? = appContext) {
        val ctx = context ?: throw IllegalStateException("SSH credential storage is not initialized.")
        val prefs = com.opsdeck.app.model.AppContainer.get(ctx).securityPreferences
        routingMode = prefs.routingMode
        SshConnectionManager.setIdleTimeoutMinutes(prefs.sshIdleTimeoutMinutes)
        configureCredentials(
            privateKey = prefs.sshPrivateKey,
            password = prefs.sshPassword,
            passphrase = prefs.sshKeyPassphrase,
            knownHostsLines = prefs.getKnownHostEntries()
        )
    }

    fun saveCredentials(context: Context, privateKey: String, password: String, passphrase: String) {
        val prefs = com.opsdeck.app.model.AppContainer.get(context).securityPreferences
        val knownHosts = prefs.getKnownHostEntries()
        SshCredentials(privateKey, password, passphrase, knownHosts).createClient()
        prefs.sshPrivateKey = privateKey
        prefs.sshPassword = password
        prefs.sshKeyPassphrase = passphrase
        configureCredentials(
            privateKey = privateKey,
            password = password,
            passphrase = passphrase,
            knownHostsLines = knownHosts
        )
    }

    internal fun configureCredentials(
        privateKey: String,
        password: String,
        passphrase: String,
        knownHostsLines: List<String> = emptyList()
    ) {
        val updated = SshCredentials(privateKey, password, passphrase, knownHostsLines)
        val shouldApply = synchronized(credentialLock) {
            val current = credentials
            when {
                updated == current -> false
                // Only trusted host keys changed (a background reload racing recordTrustedHostKey, or a new TOFU entry):
                // the identity is the same, so swap in place and keep every live PTY and pooled session.
                current != null && SshCredentials.sameIdentity(current, updated) -> {
                    credentials = updated
                    false
                }
                else -> true
            }
        }
        if (!shouldApply) return
        // Validate and tear down outside credentialLock to avoid holding monitors across I/O. The new identity comes first:
        // a login that starts during the teardown would otherwise still use the old one and stay in the pool.
        updated.createClient()
        synchronized(credentialLock) {
            credentials = updated
        }
        closeAllShells("credentials_changed")
        SshConnectionManager.disconnectAll("credentials_changed")
    }

    internal fun recordTrustedHostKey(line: String) {
        val ctx = appContext ?: return
        val updatedHosts = runCatching {
            AppContainer.get(ctx).securityPreferences.addKnownHostEntry(line)
        }.getOrNull() ?: return
        synchronized(credentialLock) {
            credentials?.let { current ->
                if (current.knownHostsLines != updatedHosts) {
                    credentials = current.copy(knownHostsLines = updatedHosts)
                }
            }
        }
    }

    internal fun resolveCredentialsForNode(
        globalCredentials: SshCredentials?,
        override: HostSshOverride?,
        knownHostsFallback: List<String> = emptyList()
    ): SshCredentials = credentialResolver.resolve(
        nodeHostname = null,
        globalCredentials = globalCredentials,
        hostOverride = override,
        knownHostsFallback = knownHostsFallback
    )

    private fun credentialsForConnection(context: Context?, node: FleetNode? = null): SshCredentials {
        val ctx = context ?: appContext
        val hostOverride = if (node != null && ctx != null) {
            runCatching { AppContainer.get(ctx).securityPreferences.getHostSshOverride(node.hostname) }.getOrNull()
        } else {
            null
        }
        if (credentials == null && ctx != null) {
            if (hostOverride?.hasCustomAuth == true) {
                runCatching { loadIdentity(ctx) }
            } else {
                loadIdentity(ctx)
            }
        }
        val knownHostsFallback = if (credentials == null && ctx != null) {
            runCatching { AppContainer.get(ctx).securityPreferences.getKnownHostEntries() }.getOrDefault(emptyList())
        } else {
            emptyList()
        }
        return credentialResolver.resolve(
            nodeHostname = node?.hostname,
            globalCredentials = credentials,
            hostOverride = hostOverride,
            knownHostsFallback = knownHostsFallback,
            isTypedHost = node?.provider == SshQuickConnectTarget.AD_HOC_PROVIDER
        )
    }

    internal fun candidateHostsForNode(
        node: FleetNode,
        appVpnConnected: Boolean = runCatching {
            com.opsdeck.app.vpn.OpsDeckVpnService.state.value.state ==
                com.opsdeck.app.vpn.VpnConnectionState.CONNECTED
        }.getOrDefault(false)
    ): List<String> = SshRoutingPolicy.candidateHostsForNode(
        node = node,
        routingMode = routingMode,
        appVpnConnected = appVpnConnected
    )

    internal fun candidatePortsForNode(node: FleetNode, host: String): List<Int> =
        SshRoutingPolicy.candidatePortsForNode(
            node = node,
            host = host,
            tailscalePort22FallbackHosts = com.opsdeck.app.config.AppCatalog.current.nodes.tailscalePort22FallbackHosts
        )

    /** Connection state, backoff and last failure for [node]'s server; null if the app has not tried it yet. */
    fun connectionStatus(node: FleetNode): SshConnectionManager.ServerStatus? = SshConnectionManager.status(node)

    /** Latest SSH channel-open round trip to [node], or null before the first command on its session. */
    fun lastRoundTripMs(node: FleetNode): Long? = channelRoundTripMs[SshConnectionManager.keyFor(node)]

    internal fun roundTripCacheSize(): Int = channelRoundTripMs.size

    internal fun clearRoundTripCache() {
        channelRoundTripMs.clear()
    }

    internal fun recordChannelRoundTrip(node: FleetNode, ms: Long) {
        val key = SshConnectionManager.keyFor(node)
        if (channelRoundTripMs.size >= MAX_RTT_ENTRIES && !channelRoundTripMs.containsKey(key)) {
            val iterator = channelRoundTripMs.keys.iterator()
            while (channelRoundTripMs.size >= MAX_RTT_ENTRIES && iterator.hasNext()) {
                iterator.next()
                iterator.remove()
            }
        }
        channelRoundTripMs[key] = ms
    }

    private const val PTY_OPEN_TIMEOUT_MS = 8_000
    internal const val PTY_HEARTBEAT_INTERVAL_MS = 45_000L
    internal const val MAX_PTY_RECONNECT_ATTEMPTS = 5

    /**
     * True only for SSH transport failures that mean the shared pooled session is gone. Local errors (a local
     * FileOutputStream failing, FileNotFoundException, editor size limits, ...) must NOT tear down the shared session.
     * Callers that hold the session should also check `!session.isConnected`, which is the authoritative signal.
     */
    internal fun isDeadSessionError(e: Throwable): Boolean = SshRoutingPolicy.isDeadSessionError(e)

    /**
     * The shared session for [node], via [SshConnectionManager]. Pass the session that just failed as [replacing] to
     * reconnect; it is only replaced if no other caller already did so.
     */
    suspend fun getSession(
        node: FleetNode,
        context: Context? = null,
        replacing: Session? = null,
        isPtyRecovery: Boolean = false
    ): Session = withContext(Dispatchers.IO) {
        if (context != null && appContext == null) {
            appContext = context.applicationContext ?: context
        }
        // Read together so a login can never be cached under credentials that changed meanwhile
        val (saved, generation) = synchronized(this@SshEngine) {
            credentialsForConnection(context, node) to SshConnectionManager.generation
        }
        val endpoints = candidateHostsForNode(node).flatMap { host ->
            candidatePortsForNode(node, host).map { port -> SshConnectionManager.Endpoint(host, port) }
        }
        if (endpoints.isEmpty()) {
            throw IllegalStateException("No candidate host IP configured for ${node.hostname}")
        }
        SshConnectionManager.acquire(node, endpoints, saved, generation, replacing, isPtyRecovery)
    }

    internal suspend fun <T> withSessionRetry(
        node: FleetNode,
        context: Context?,
        block: suspend (Session) -> T
    ): T {
        val firstSession = getSession(node, context)
        SshConnectionManager.acquireChannel(node)
        return try {
            block(firstSession).also { SshConnectionManager.recordActivity(node) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!firstSession.isConnected || isDeadSessionError(e)) {
                SshConnectionManager.log("SSH_RETRY", "${SshConnectionManager.keyFor(node)} once after dead session: ${e.message}")
                block(replaceSession(node, context, firstSession)).also { SshConnectionManager.recordActivity(node) }
            } else {
                throw e
            }
        } finally {
            SshConnectionManager.releaseChannel(node)
        }
    }

    /** The caller holds a channel of its own, which must not look like someone else who still uses the session. */
    private suspend fun replaceSession(node: FleetNode, context: Context?, failed: Session): Session {
        SshConnectionManager.releaseChannel(node)
        return try {
            getSession(node, context, replacing = failed)
        } finally {
            SshConnectionManager.acquireChannel(node)
        }
    }

    /**
     * Like [withSessionRetry], but [timeoutMs] bounds only the work in [block], never the SSH login: logins have their
     * own connect timeouts, so a cold connect can no longer eat the transfer budget. Returns null if [block] timed out.
     * [block] must react to cancellation (e.g. via [SshStreamExecutor.runWithCancelCleanup]) for the timeout to bite.
     */
    internal suspend fun <T : Any> withSessionRetryTimeout(
        node: FleetNode,
        context: Context?,
        timeoutMs: Long,
        block: suspend (Session) -> T
    ): T? {
        val firstSession = getSession(node, context)
        SshConnectionManager.acquireChannel(node)
        return try {
            withTimeoutOrNull(timeoutMs) { block(firstSession) }?.also { SshConnectionManager.recordActivity(node) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!firstSession.isConnected || isDeadSessionError(e)) {
                SshConnectionManager.log("SSH_RETRY", "${SshConnectionManager.keyFor(node)} once after dead session: ${e.message}")
                val retrySession = replaceSession(node, context, firstSession)
                withTimeoutOrNull(timeoutMs) { block(retrySession) }?.also { SshConnectionManager.recordActivity(node) }
            } else {
                throw e
            }
        } finally {
            SshConnectionManager.releaseChannel(node)
        }
    }

    /**
     * Process-wide persistent state for the interactive PTY terminal so that:
     * - Switching bottom navigation tabs (Home, Nodes, Services, Tools <-> Terminal)
     * - Opening/closing Settings (ConfigScreen)
     * - Rotating the screen, resizing split-screen, or folding/unfolding on Android 17
     * - Locking/unlocking the app or briefly minimizing to background
     * NEVER destroys the active PTY session or wipes the terminal screen buffer.
     */
    val terminalSession = PersistentTerminalSession(sessionId = DEFAULT_SHELL_SESSION_ID)
    val terminalTabs = mutableStateListOf(terminalSession)
    var activeTerminalTabId by mutableStateOf(DEFAULT_SHELL_SESSION_ID)
    private var nextTerminalTabSeq = 2

    fun activeTerminalSession(): PersistentTerminalSession =
        terminalTabs.firstOrNull { it.sessionId == activeTerminalTabId } ?: terminalTabs.first()

    fun openNewTerminalTab(): PersistentTerminalSession {
        if (terminalTabs.size >= MAX_TERMINAL_TABS) return activeTerminalSession()
        val id = "tab-${nextTerminalTabSeq++}"
        val session = PersistentTerminalSession(sessionId = id)
        terminalTabs.add(session)
        activeTerminalTabId = id
        return session
    }

    /** Host each restored tab pointed at before the process was killed, for the terminal screen to pick up. */
    val restoredTabHosts = java.util.concurrent.ConcurrentHashMap<String, TerminalTabLayoutStore.SavedTab>()
    private var tabLayoutRestored = false

    /**
     * Recreates the tabs saved by [TerminalTabLayoutStore] after Android killed the process.
     * Runs once per process, and only while the terminal is still in its fresh single-tab state.
     */
    fun restoreTerminalTabs(layout: TerminalTabLayoutStore.Layout?): Boolean {
        if (tabLayoutRestored) return false
        tabLayoutRestored = true
        if (layout == null || terminalTabs.size != 1 || terminalSession.activeTargetNode != null) return false
        layout.tabs.forEach { saved ->
            if (saved.id != DEFAULT_SHELL_SESSION_ID) terminalTabs.add(PersistentTerminalSession(sessionId = saved.id))
            restoredTabHosts[saved.id] = saved
        }
        val maxSeq = layout.tabs.mapNotNull { it.id.removePrefix("tab-").toIntOrNull() }.maxOrNull() ?: 1
        nextTerminalTabSeq = maxOf(nextTerminalTabSeq, maxSeq + 1)
        activeTerminalTabId = layout.activeId
        return true
    }

    fun currentTabLayout(): TerminalTabLayoutStore.Layout = TerminalTabLayoutStore.Layout(
        activeId = activeTerminalTabId,
        tabs = terminalTabs.map { tab ->
            TerminalTabLayoutStore.SavedTab(
                id = tab.sessionId,
                host = tab.connectedHostname ?: restoredTabHosts[tab.sessionId]?.host,
                wantsConnection = tab.isConnected || tab.isConnecting || tab.isReconnecting ||
                    restoredTabHosts[tab.sessionId]?.wantsConnection == true
            )
        }
    )

    fun closeTerminalTab(sessionId: String) {
        if (terminalTabs.size <= 1) return
        val idx = terminalTabs.indexOfFirst { it.sessionId == sessionId }
        if (idx < 0) return
        val tab = terminalTabs[idx]
        tab.close("tab_closed")
        shellSlots.remove(sessionId)
        restoredTabHosts.remove(sessionId)
        terminalTabs.removeAt(idx)
        if (activeTerminalTabId == sessionId) {
            activeTerminalTabId = terminalTabs[(idx - 1).coerceAtLeast(0)].sessionId
        }
    }

    /**
     * Stateful streaming UTF-8 decoder that carries incomplete trailing multi-byte sequences
     * (CJK, emoji, box-drawing characters) across TCP read boundaries without garbling.
     */
    internal class StreamingUtf8Decoder {
        private val decoder = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPLACE)
            .onUnmappableCharacter(CodingErrorAction.REPLACE)
        private var pending = ByteArray(0)

        fun decode(bytes: ByteArray, offset: Int, length: Int, endOfInput: Boolean = false): String {
            if (length <= 0 && pending.isEmpty() && !endOfInput) return ""
            val combined = if (pending.isEmpty()) {
                ByteBuffer.wrap(bytes, offset, length.coerceAtLeast(0))
            } else {
                val merged = ByteArray(pending.size + length.coerceAtLeast(0))
                System.arraycopy(pending, 0, merged, 0, pending.size)
                if (length > 0) System.arraycopy(bytes, offset, merged, pending.size, length)
                ByteBuffer.wrap(merged)
            }
            val out = CharBuffer.allocate((combined.remaining() * 2).coerceAtLeast(16))
            val sb = StringBuilder()
            while (true) {
                out.clear()
                val res = decoder.decode(combined, out, endOfInput)
                out.flip()
                if (out.hasRemaining()) sb.append(out)
                if (res.isOverflow) continue
                break
            }
            if (endOfInput) {
                out.clear()
                decoder.flush(out)
                out.flip()
                if (out.hasRemaining()) sb.append(out)
                decoder.reset()
                pending = ByteArray(0)
            } else if (combined.hasRemaining()) {
                pending = ByteArray(combined.remaining())
                combined.get(pending)
            } else {
                pending = ByteArray(0)
            }
            return sb.toString()
        }

        fun flush(): String = decode(ByteArray(0), 0, 0, endOfInput = true)

        fun reset() {
            decoder.reset()
            pending = ByteArray(0)
        }
    }

    internal val manualShellDisconnect: AtomicBoolean
        get() = slotFor(DEFAULT_SHELL_SESSION_ID).manualShellDisconnect

    /** Notifies all active PTY shells that the device's physical/VPN network changed so they probe/reconnect immediately. */
    fun notifyPtyNetworkChange(transitionDesc: String) {
        shellSlots.values.forEach { slot ->
            val node = slot.activeShellNode ?: return@forEach
            slot.lastNetworkChangeDesc = transitionDesc
            slot.networkChangePending.set(true)
            SshConnectionManager.log("PTY_NETWORK_CHANGE", "tab=${slot.sessionId} host=${node.hostname} transition=$transitionDesc action=probe_and_recover")
            slot.shellWakeupSignal.trySend(Unit)
        }
    }

    /** False until the activity starts, so a process started only for background work counts as background. */
    @Volatile
    internal var isAppInForeground: Boolean = false

    /** Called when the app moves to background (ON_STOP) so idle PTY tabs stop waking the radio with heartbeats. */
    fun onAppBackgrounded() {
        isAppInForeground = false
        SshConnectionManager.applyKeepAliveInterval(isAppInForeground = false)
        backgroundedAtMs = monotonicMs()
        idleSessionsJob?.cancel()
        idleSessionsJob = ioCleanupScope.launch {
            delay(IDLE_SESSIONS_GRACE_MS)
            SshConnectionManager.disconnectIdleBackgroundSessions()
        }
    }

    /** The file picker and a look at another app take less than this, and each new login costs time and budget. */
    internal const val IDLE_SESSIONS_GRACE_MS = 90_000L
    private var idleSessionsJob: Job? = null
    private var backgroundedAtMs = 0L

    private fun monotonicMs(): Long = System.nanoTime() / 1_000_000

    /** Android may have frozen the app meanwhile. Sessions that old are likely dead, and finding out takes a while. */
    private fun endGraceForIdleSessions() {
        idleSessionsJob?.cancel()
        idleSessionsJob = null
        val awayMs = if (backgroundedAtMs > 0L) monotonicMs() - backgroundedAtMs else 0L
        backgroundedAtMs = 0L
        if (awayMs >= IDLE_SESSIONS_GRACE_MS) SshConnectionManager.disconnectIdleBackgroundSessions("back_after_a_while")
    }

    /** Called when the app returns to the foreground (ON_START) to immediately verify PTY liveness after Doze. */
    fun onAppForegrounded() {
        isAppInForeground = true
        endGraceForIdleSessions()
        SshConnectionManager.applyKeepAliveInterval(isAppInForeground = true)
        shellSlots.values.forEach { slot ->
            if (slot.activeShellChannel != null || slot.activeShellNode != null) {
                slot.foregroundHeartbeatPending.set(true)
                slot.shellWakeupSignal.trySend(Unit)
            }
        }
    }

    suspend fun startInteractiveShell(
        node: FleetNode,
        context: Context? = null,
        onStateChange: (Boolean) -> Unit = {},
        onOutput: (String) -> Unit
    ) {
        startInteractiveShell(
            node = node,
            context = context,
            autoReconnect = true,
            onStatusChange = { _, _ -> },
            onStateChange = onStateChange,
            onOutput = onOutput
        )
    }

    suspend fun startInteractiveShell(
        node: FleetNode,
        context: Context? = null,
        autoReconnect: Boolean = true,
        onStatusChange: (statusText: String, isReconnecting: Boolean) -> Unit = { _, _ -> },
        onStateChange: (Boolean) -> Unit = {},
        onOutput: (String) -> Unit,
        sessionId: String = DEFAULT_SHELL_SESSION_ID
    ) = SshInteractiveShellController.startInteractiveShell(
        node = node,
        context = context,
        autoReconnect = autoReconnect,
        onStatusChange = onStatusChange,
        onStateChange = onStateChange,
        onOutput = onOutput,
        sessionId = sessionId
    )

    /**
     * Enqueues [text] to be written to the active PTY shell on [Dispatchers.IO].
     * Never performs blocking Socket I/O on the calling thread (preventing Android NetworkOnMainThreadException).
     */
    fun writeToShell(
        text: String,
        appendCarriageReturn: Boolean = true,
        sessionId: String = DEFAULT_SHELL_SESSION_ID
    ): Boolean = SshInteractiveShellController.writeToShell(text, appendCarriageReturn, sessionId)

    /** Dynamically queues a PTY window resize for execution on the PTY IO loop (zero UI-thread I/O). */
    fun resizePty(
        columns: Int,
        rows: Int,
        sessionId: String = DEFAULT_SHELL_SESSION_ID
    ): Boolean = SshInteractiveShellController.resizePty(columns, rows, sessionId)

    internal fun closeShellInternal(clearQueue: Boolean, sessionId: String = DEFAULT_SHELL_SESSION_ID) =
        SshInteractiveShellController.closeShellInternal(clearQueue, sessionId)

    fun closeShellForNode(node: FleetNode, reason: String = "disconnect_node") =
        SshInteractiveShellController.closeShellForNode(node, reason)

    fun closeAllShells(reason: String = "manual_close") =
        SshInteractiveShellController.closeAllShells(reason)

    fun closeShell(reason: String = "manual_close", sessionId: String = DEFAULT_SHELL_SESSION_ID) =
        SshInteractiveShellController.closeShell(reason, sessionId)

    /** Primary typed SSH command executor returning exit code, stdout, stderr, and transport error cleanly. */
    suspend fun executeCommandTyped(
        node: FleetNode,
        command: String,
        timeoutMs: Long = STRICT_TIMEOUT_MS.toLong(),
        context: Context? = null,
        idempotent: Boolean = false,
        trim: Boolean = true
    ): SshCommandResult = SshStreamExecutor.executeCommandTyped(
        node = node,
        command = command,
        timeoutMs = timeoutMs,
        context = context,
        idempotent = idempotent,
        trim = trim
    )

    suspend fun executeCommand(
        node: FleetNode,
        command: String,
        timeoutMs: Long = STRICT_TIMEOUT_MS.toLong(),
        context: Context? = null,
        idempotent: Boolean = false,
        trim: Boolean = true
    ): String = executeCommandTyped(
        node = node,
        command = command,
        timeoutMs = timeoutMs,
        context = context,
        idempotent = idempotent,
        trim = trim
    ).toLegacyString()

    suspend fun measureDownload(
        node: FleetNode,
        targetBytes: Long,
        timeoutMs: Long = 30_000L,
        context: Context? = null,
        onProgress: (Float) -> Unit = {}
    ): Double = SshBandwidthProber.measureDownload(node, targetBytes, timeoutMs, context, onProgress)

    suspend fun measureUpload(
        node: FleetNode,
        targetBytes: Long,
        timeoutMs: Long = 30_000L,
        context: Context? = null,
        onProgress: (Float) -> Unit = {}
    ): Double = SshBandwidthProber.measureUpload(node, targetBytes, timeoutMs, context, onProgress)

    suspend fun streamCommandOutput(
        node: FleetNode,
        command: String,
        context: Context? = null,
        onLine: (String) -> Unit
    ) = SshStreamExecutor.streamCommandOutput(node, command, context, onLine)

    suspend fun listFiles(
        node: FleetNode,
        path: String,
        context: Context? = null
    ): List<ChannelSftp.LsEntry> = SftpClient.listFiles(node, path, context)

    suspend fun readFile(
        node: FleetNode,
        path: String,
        context: Context? = null
    ): String = SftpClient.readFile(node, path, context)

    suspend fun writeFile(
        node: FleetNode,
        path: String,
        content: String,
        context: Context? = null
    ): Boolean = SftpClient.writeFile(node, path, content, context)

    suspend fun uploadBytes(
        node: FleetNode,
        remotePath: String,
        bytes: ByteArray,
        context: Context? = null
    ): Boolean = SftpClient.uploadBytes(node, remotePath, bytes, context)

    suspend fun createDirectory(
        node: FleetNode,
        dirPath: String,
        context: Context? = null
    ): Boolean = SftpClient.createDirectory(node, dirPath, context)

    suspend fun renamePath(
        node: FleetNode,
        oldPath: String,
        newPath: String,
        context: Context? = null
    ): Boolean = SftpClient.renamePath(node, oldPath, newPath, context)

    suspend fun deletePath(
        node: FleetNode,
        targetPath: String,
        isDirectory: Boolean,
        context: Context? = null
    ): Boolean = SftpClient.deletePath(node, targetPath, isDirectory, context)

    suspend fun downloadFileToLocal(
        node: FleetNode,
        remotePath: String,
        destFile: File,
        context: Context? = null
    ): Long = SftpClient.downloadFileToLocal(node, remotePath, destFile, context)
}
