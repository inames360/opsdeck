package com.opsdeck.app.model

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicInteger

/** The screen sizes of the terminal menu: label to columns and rows. The first one is the default. */
internal val TERMINAL_GRID_SIZES = listOf("80×24" to (80 to 24), "100×30" to (100 to 30), "120×36" to (120 to 36))

/** Same user, host and port. Two users on one host are two targets. */
internal fun FleetNode.isSameSshTarget(other: FleetNode): Boolean =
    hostname.equals(other.hostname, ignoreCase = true) &&
        sshUser.equals(other.sshUser, ignoreCase = true) &&
        sshPort == other.sshPort

/**
 * Interactive PTY terminal session controller.
 *
 * Each instance binds to an independent [sessionId] in its [SshPool] so up to 3 concurrent
 * live PTY terminal tabs can stay connected simultaneously without interrupting each other.
 * All Compose snapshot mutations are dispatched onto [mainDispatcher] while ANSI buffer
 * updates stay guarded by [emulatorLock] on [ioDispatcher].
 */
class PersistentTerminalSession(
    private val ssh: SshPool,
    val sessionId: String = TerminalTabs.DEFAULT_SHELL_SESSION_ID,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val mainDispatcher: CoroutineDispatcher = Dispatchers.Main.immediate
) {
    private val scope = CoroutineScope(SupervisorJob() + ioDispatcher)
    private val uiScope = CoroutineScope(SupervisorJob() + mainDispatcher)
    private val emulatorLock = Any()

    val emulator = TerminalEmulator(80, 24)
    /** What the terminal shows now. */
    var frame by mutableStateOf(TerminalFrame.EMPTY)
        private set
    /** Number of the line at the top of the view while the user reads older output, or null while the view follows the output. */
    var readingLine by mutableStateOf<Long?>(null)
        internal set
    var isConnected by mutableStateOf(false)
        internal set
    var isConnecting by mutableStateOf(false)
        internal set
    var isReconnecting by mutableStateOf(false)
        internal set
    var statusText by mutableStateOf("SSH Disconnected")
        internal set
    var connectedHostname by mutableStateOf<String?>(null)
        internal set
    /** Active target node (including ad-hoc SSH servers not in the saved fleet list). */
    var activeTargetNode by mutableStateOf<FleetNode?>(null)
        internal set
    /** Reconnecting, but the phone has no network. Until it is back, nothing that is typed can be sent or waits to be sent. */
    val isWaitingForNetwork: Boolean get() = isReconnecting && statusText == SshInteractiveShellController.WAITING_FOR_NETWORK
    /** True while this tab has a connection, or is getting one or getting it back. */
    val isLive: Boolean get() = isConnected || isConnecting || isReconnecting
    var selectedGridPreset by mutableStateOf("80×24")
    val commandHistory = mutableStateListOf<String>()
    val recentAdHocNodes = mutableStateListOf<FleetNode>()

    @Volatile
    private var activeJob: Job? = null
    private val sessionGen = AtomicInteger(0)
    @Volatile
    private var lastFramePublishNs: Long = 0L
    private var trailingFrameJob: Job? = null
    /** Sent once when the connection asked for by [connect] is up. Kept here, so it also runs when the terminal page was left. */
    @Volatile
    private var waitingStartupCommand: String? = null

    /** Marks the tab disconnected on the main thread (Compose state must not be written from IO threads). */
    internal fun markDisconnectedOnUi() {
        val apply = {
            isConnected = false
            isConnecting = false
            isReconnecting = false
            statusText = "SSH Disconnected"
        }
        val onMain = runCatching { android.os.Looper.myLooper() == android.os.Looper.getMainLooper() }.getOrDefault(false)
        if (onMain) apply() else runOnUi(apply)
    }

    private fun runOnUi(block: () -> Unit) {
        // Plain unit tests have no main thread. A launch there fails in the background, and the next test gets the blame.
        val hasMainThread = runCatching { mainDispatcher.isDispatchNeeded(EmptyCoroutineContext) }.isSuccess
        if (hasMainThread) uiScope.launch { block() } else block()
    }

    private fun publishFrameLocked(resetCoalesceWindow: Boolean = false) {
        trailingFrameJob?.cancel()
        trailingFrameJob = null
        lastFramePublishNs = if (resetCoalesceWindow) 0L else System.nanoTime()
        val next = emulator.frame()
        runOnUi {
            readingLine = readingLine?.let(next::placeOf)
            frame = next
        }
    }

    fun hydrateAdHocBookmarks(bookmarks: List<FleetNode>) {
        if (bookmarks.isEmpty()) return
        runOnUi {
            bookmarks.forEach { node ->
                val exists = recentAdHocNodes.any {
                    it.hostname.equals(node.hostname, ignoreCase = true) &&
                        it.sshUser.equals(node.sshUser, ignoreCase = true) &&
                        it.sshPort == node.sshPort
                }
                if (!exists && recentAdHocNodes.size < MAX_RECENT_AD_HOC) {
                    recentAdHocNodes.add(node)
                }
            }
        }
    }

    fun rememberAdHocTarget(node: FleetNode) {
        if (node.provider != SshQuickConnectTarget.AD_HOC_PROVIDER) return
        runOnUi {
            recentAdHocNodes.removeAll {
                it.hostname.equals(node.hostname, ignoreCase = true) &&
                    it.sshUser.equals(node.sshUser, ignoreCase = true) &&
                    it.sshPort == node.sshPort
            }
            recentAdHocNodes.add(0, node)
            while (recentAdHocNodes.size > MAX_RECENT_AD_HOC) {
                recentAdHocNodes.removeAt(recentAdHocNodes.lastIndex)
            }
        }
    }

    fun removeAdHocTarget(node: FleetNode) {
        val isActiveTarget = activeTargetNode?.isSameSshTarget(node) == true

        // The password is kept per host name, so another user's session on this host may still need it to reconnect
        val isHostUsedByOther = ssh.tabs.all.any { tab ->
            tab.isLive && tab.activeTargetNode?.let { it.hostname.equals(node.hostname, ignoreCase = true) && !it.isSameSshTarget(node) } == true
        }
        if (!isHostUsedByOther) ssh.identity.resolver.clearAdHocPassword(node.hostname)
        if (isActiveTarget) {
            disconnect("ad_hoc_host_removed")
        }
        runOnUi {
            recentAdHocNodes.removeAll {
                it.hostname.equals(node.hostname, ignoreCase = true) &&
                    it.sshUser.equals(node.sshUser, ignoreCase = true) &&
                    it.sshPort == node.sshPort
            }
            if (isActiveTarget) {
                activeTargetNode = null
                connectedHostname = null
            }
        }
    }

    /** The node of this tab has a new name, or was removed. A session that still runs keeps the server it runs on. */
    internal fun renameTarget(from: String, to: String?) {
        if (!connectedHostname.equals(from, ignoreCase = true) || activeTargetNode?.provider == SshQuickConnectTarget.AD_HOC_PROVIDER) return
        runOnUi {
            if (to == null && isLive) return@runOnUi
            connectedHostname = to
            activeTargetNode = if (to == null) null else activeTargetNode?.copy(hostname = to)
        }
    }

    fun clearAdHocTargets() {
        val currentAdHoc = recentAdHocNodes.toList()
        val activeIsAdHoc = activeTargetNode?.provider == SshQuickConnectTarget.AD_HOC_PROVIDER
        currentAdHoc.forEach { ssh.identity.resolver.clearAdHocPassword(it.hostname) }
        if (activeIsAdHoc) {
            disconnect("ad_hoc_hosts_cleared")
        }
        runOnUi {
            recentAdHocNodes.clear()
            if (activeIsAdHoc) {
                activeTargetNode = null
                connectedHostname = null
            }
        }
    }

    fun appendOutput(chunk: String) {
        if (chunk.isEmpty()) return
        synchronized(emulatorLock) {
            emulator.append(chunk)
            val nowNs = System.nanoTime()
            val elapsedNs = nowNs - lastFramePublishNs
            if (lastFramePublishNs == 0L || elapsedNs >= FRAME_INTERVAL_NS) {
                publishFrameLocked(resetCoalesceWindow = false)
            } else if (trailingFrameJob?.isActive != true) {
                val remainingMs = ((FRAME_INTERVAL_NS - elapsedNs) / 1_000_000L).coerceIn(1L, 16L)
                trailingFrameJob = scope.launch {
                    kotlinx.coroutines.delay(remainingMs)
                    synchronized(emulatorLock) {
                        publishFrameLocked(resetCoalesceWindow = false)
                    }
                }
            }
        }
    }

    /** The view goes back to the newest output and stays there. */
    fun followOutput() = runOnUi { readingLine = null }

    fun clearScreen() {
        synchronized(emulatorLock) {
            emulator.clear()
            followOutput()
            publishFrameLocked(resetCoalesceWindow = true)
        }
    }

    fun resizeGrid(presetLabel: String, cols: Int, rows: Int) {
        runOnUi { selectedGridPreset = presetLabel }
        synchronized(emulatorLock) {
            emulator.resize(cols, rows)
            publishFrameLocked(resetCoalesceWindow = true)
        }
        scope.launch {
            ssh.shells.resize(cols, rows, sessionId)
        }
    }

    /** A tab that was never used starts with the screen size chosen last. */
    fun useSavedGridSize(label: String) {
        if (activeTargetNode != null || label == selectedGridPreset) return
        TERMINAL_GRID_SIZES.firstOrNull { it.first == label }?.let { (name, size) -> resizeGrid(name, size.first, size.second) }
    }

    /** A command typed while connecting runs instead of the startup command. */
    fun dropStartupCommand() {
        waitingStartupCommand = null
    }

    /** Returns the startup command once, so an automatic reconnect does not run it again. */
    internal fun takeStartupCommand(): String? = waitingStartupCommand?.takeIf { it.isNotBlank() }.also { waitingStartupCommand = null }

    fun connect(target: FleetNode, context: Context?, clearBuffer: Boolean = false, startupCommand: String? = null) {
        val appCtx = context?.applicationContext ?: context
        val previous = activeJob
        val previousHost = connectedHostname
        val isSwitchingHost = previousHost != null && !previousHost.equals(target.hostname, ignoreCase = true)
        if (isSwitchingHost) {
            ssh.log("PTY_DISCONNECTED", "tab=$sessionId host=$previousHost reason=server_switched_to_${target.hostname}")
        }
        ssh.tabs.restoredHosts.remove(sessionId)
        ssh.shells.slotFor(sessionId).manualShellDisconnect.set(true)
        previous?.cancel()
        ssh.shells.detach(clearQueue = isSwitchingHost, sessionId = sessionId)
        val gen = sessionGen.incrementAndGet()
        waitingStartupCommand = startupCommand
        runOnUi {
            connectedHostname = target.hostname
            activeTargetNode = target
            isConnected = false
            isConnecting = true
            isReconnecting = false
            statusText = "SSH Connecting…"
        }
        rememberAdHocTarget(target)
        synchronized(emulatorLock) {
            emulator.resetInputModes()
            if (clearBuffer || isSwitchingHost || frame.isBlank) {
                emulator.clear()
            }
            emulator.append("[Opening PTY SSH channel to ${target.hostname} (${target.formattedSshCommand})...]\r\n")
            publishFrameLocked()
        }

        activeJob = scope.launch {
            previous?.join()
            if (gen != sessionGen.get()) return@launch
            ssh.shells.start(
                node = target,
                context = appCtx,
                autoReconnect = true,
                onStatusChange = { status, reconnecting ->
                    if (gen == sessionGen.get()) {
                        if (reconnecting) emulator.resetInputModes()
                        runOnUi {
                            if (gen == sessionGen.get()) {
                                statusText = status
                                isReconnecting = reconnecting
                                if (reconnecting) {
                                    isConnected = false
                                    isConnecting = false
                                }
                            }
                        }
                    }
                },
                onStateChange = { connected ->
                    if (gen == sessionGen.get()) {
                        runOnUi {
                            if (gen == sessionGen.get()) {
                                isConnected = connected
                                isConnecting = false
                                if (connected) {
                                    isReconnecting = false
                                    statusText = "SSH Connected"
                                    takeStartupCommand()?.let { ssh.shells.write(it, appendCarriageReturn = true, sessionId = sessionId) }
                                } else if (!isReconnecting) {
                                    statusText = "SSH Disconnected"
                                }
                            }
                        }
                    }
                },
                onOutput = { chunk ->
                    if (gen == sessionGen.get() && chunk.isNotEmpty()) {
                        appendOutput(chunk)
                    }
                },
                sessionId = sessionId
            )
        }
    }

    fun disconnect(reason: String = "user_disconnect") {
        // The in-memory ad-hoc password is kept so Connect / reconnect works again; it is dropped when the tab closes
        // (and no other tab uses that host) or when the host is removed from the recent list.
        sessionGen.incrementAndGet()
        waitingStartupCommand = null
        ssh.tabs.restoredHosts.remove(sessionId)
        ssh.shells.slotFor(sessionId).manualShellDisconnect.set(true)
        synchronized(emulatorLock) {
            trailingFrameJob?.cancel()
            trailingFrameJob = null
        }
        // Kept, so the next connect waits until this one has cleaned up; otherwise that would clear the new shell's state
        activeJob?.cancel()
        ssh.shells.close(reason, sessionId)
        runOnUi {
            isConnected = false
            isConnecting = false
            isReconnecting = false
            statusText = "SSH Disconnected"
        }
    }

    /** Permanently tears down this terminal tab and cancels its IO and UI coroutine scopes. */
    fun close(reason: String = "tab_closed") {
        val host = connectedHostname ?: activeTargetNode?.hostname
        disconnect(reason)
        if (host != null && ssh.tabs.all.none { other ->
                other !== this && (other.connectedHostname.equals(host, ignoreCase = true) ||
                    other.activeTargetNode?.hostname.equals(host, ignoreCase = true))
            }
        ) {
            ssh.identity.resolver.clearAdHocPassword(host)
        }
        scope.cancel()
        uiScope.cancel()
    }

    private companion object {
        const val FRAME_INTERVAL_NS = 16_000_000L // ~60fps frame coalescing
        const val MAX_RECENT_AD_HOC = 12
    }
}
