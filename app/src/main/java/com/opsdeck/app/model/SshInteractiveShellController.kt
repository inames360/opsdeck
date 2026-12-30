package com.opsdeck.app.model

import android.content.Context
import com.jcraft.jsch.ChannelShell
import java.io.OutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext

/** The state of the shell in one terminal tab. */
internal class ShellSessionSlot(val sessionId: String) {
    val lock = Any()
    @Volatile var activeShellChannel: ChannelShell? = null
    @Volatile var shellOutputStream: OutputStream? = null
    @Volatile var lastShellWriteMs: Long = 0L
    @Volatile var activeShellNode: FleetNode? = null
    val pendingPtyResize = AtomicReference<Pair<Int, Int>?>(null)
    @Volatile var terminalCols: Int = 80
    @Volatile var terminalRows: Int = 24
    val shellWriteQueue = ConcurrentLinkedQueue<ByteArray>()
    val shellWakeupSignal = Channel<Unit>(Channel.CONFLATED)
    val manualShellDisconnect = ShellStop()
    /** No network: what is typed now would run at an unknown time later, so it is refused. */
    @Volatile var isWaitingForNetwork = false
    val networkChangePending = AtomicBoolean(false)
    @Volatile var lastNetworkChangeDesc: String = ""
    val foregroundHeartbeatPending = AtomicBoolean(false)
}

/**
 * Starts, resizes and ends the interactive shells of an [SshPool] and queues what is typed. [ShellConnection] runs one
 * shell, [ShellReconnect] brings a lost one back.
 */
internal class SshInteractiveShellController(private val ssh: SshPool) {
    private val slots = ConcurrentHashMap<String, ShellSessionSlot>()

    fun slotFor(sessionId: String): ShellSessionSlot = slots.computeIfAbsent(sessionId) { ShellSessionSlot(it) }

    /** The tab is closed for good. */
    fun forget(sessionId: String) {
        slots.remove(sessionId)
    }

    /** Where the state of the network comes from; replaced in tests. */
    @Volatile
    var networkOf: (Context?) -> Flow<Boolean> = PhoneNetwork::isOnline

    suspend fun start(
        node: FleetNode,
        context: Context? = null,
        autoReconnect: Boolean = true,
        onStatusChange: (statusText: String, isReconnecting: Boolean) -> Unit = { _, _ -> },
        onStateChange: (Boolean) -> Unit = {},
        onOutput: (String) -> Unit,
        sessionId: String = TerminalTabs.DEFAULT_SHELL_SESSION_ID
    ) {
        withContext(Dispatchers.IO) {
            val slot = slotFor(sessionId)
            slot.manualShellDisconnect.set(false)
            slot.isWaitingForNetwork = false
            slot.networkChangePending.set(false)
            slot.foregroundHeartbeatPending.set(false)
            detach(clearQueue = false, sessionId = sessionId)

            slot.activeShellNode = node
            ssh.log(
                "PTY_CREATE",
                "host=${node.hostname} user=${SshConnectionManager.userFor(node)} port=${node.sshPort} cols=${slot.terminalCols} rows=${slot.terminalRows}"
            )
            val listener = ShellListener(onStatusChange, onStateChange, onOutput)
            try {
                ssh.sessions.whileShellIsOpen(node) {
                    keepOpen(node, slot, listener, isOnline = networkOf(context ?: SshRuntimeContext.appContext), autoReconnect)
                }
            } finally {
                withContext(NonCancellable + Dispatchers.Main) {
                    onStatusChange("SSH Disconnected", false)
                    onStateChange(false)
                    onOutput("\r\n[PTY Session Closed]\r\n")
                }
            }
        }
    }

    private suspend fun keepOpen(node: FleetNode, slot: ShellSessionSlot, listener: ShellListener, isOnline: Flow<Boolean>, autoReconnect: Boolean) {
        val connection = ShellConnection(ssh, node, slot, listener)
        var wasEverConnected = false
        try {
            val end = ShellReconnect(
                isOnline = isOnline,
                isInForeground = ssh.inForeground,
                isStopped = slot.manualShellDisconnect.isSet,
                maxAttempts = MAX_PTY_RECONNECT_ATTEMPTS,
                pauseMs = ::reconnectBackoffMs,
                tell = { step -> tell(step, node, slot, connection, listener) },
                runShell = { attempt ->
                    slot.isWaitingForNetwork = false
                    connection.run(attempt).also { if (it.wasConnected) wasEverConnected = true }
                }
            ).run(isAutomatic = autoReconnect)
            if (!wasEverConnected && !slot.manualShellDisconnect.get()) {
                ssh.log("PTY_FAILURE", "host=${node.hostname} reason=${end.reason} attempts=0")
                withContext(Dispatchers.Main) { listener.onOutput("\r\n[SSH PTY ERROR: ${end.reason}]\r\n") }
            }
        } finally {
            connection.closeChannel()
            synchronized(slot.lock) {
                slot.isWaitingForNetwork = false
                if (slot.activeShellNode?.hostname?.equals(node.hostname, ignoreCase = true) == true) {
                    slot.shellWriteQueue.clear()
                    slot.activeShellNode = null
                }
            }
        }
    }

    /** Tells the user and the log what happens to a lost shell. */
    private suspend fun tell(step: ShellStep, node: FleetNode, slot: ShellSessionSlot, connection: ShellConnection, listener: ShellListener) {
        val max = MAX_PTY_RECONNECT_ATTEMPTS
        val (status, output) = when (step) {
            is ShellStep.WaitsForNetwork -> {
                slot.isWaitingForNetwork = true
                if (slot.shellWriteQueue.isNotEmpty()) connection.dropTypedInput()
                ssh.log("PTY_RECONNECT", "host=${node.hostname} waiting_for_network reason=${step.reason}")
                WAITING_FOR_NETWORK to "[Connection Lost (${step.reason}). It comes back when the phone has a network.]"
            }
            is ShellStep.TriesAgain -> {
                slot.isWaitingForNetwork = false
                val routes = SshRoutes.hostsOf(node).joinToString(",")
                ssh.log("PTY_RECONNECT", "host=${node.hostname} attempt=${step.attempt}/$max pause_ms=${step.pauseMs} reason=${step.reason} routes=$routes")
                val text = when {
                    step.isWaitingForBudget -> "Too many logins. Next try in ${SshPolicy.seconds(step.pauseMs)}"
                    step.attempt == 1 -> "Connection Lost — Reconnecting…"
                    else -> "Reconnecting… (${step.attempt}/$max)"
                }
                text to if (step.attempt == 1) "[Connection Lost (${step.reason}) — Reconnecting...]" else null
            }
            is ShellStep.GivesUp -> {
                ssh.log("PTY_FAILURE", "host=${node.hostname} reason=reconnect_exhausted(${step.reason}) attempts=${step.attempts}")
                "Connection Lost" to "[PTY Failure: Connection lost (${step.reason}). Reconnect exhausted after ${step.attempts} attempts.]"
            }
        }
        withContext(Dispatchers.Main) {
            listener.onStatusChange(status, step !is ShellStep.GivesUp)
            output?.let { listener.onOutput("\r\n$it\r\n") }
        }
    }

    fun write(
        text: String,
        appendCarriageReturn: Boolean = true,
        sessionId: String = TerminalTabs.DEFAULT_SHELL_SESSION_ID
    ): Boolean {
        return try {
            val slot = slotFor(sessionId)
            val channel = slot.activeShellChannel
            val tab = ssh.tabs.all.firstOrNull { it.sessionId == sessionId } ?: ssh.tabs.first
            val isReconnectingActive = tab.isReconnecting && slot.activeShellNode != null && !slot.isWaitingForNetwork
            if ((channel == null || !channel.isConnected || channel.isClosed) && !isReconnectingActive) {
                return false
            }
            slot.lastShellWriteMs = SshPool.monotonicNowMs()
            ssh.sessions.recordActiveShellWrite()
            val payload = if (appendCarriageReturn) "$text\r" else text
            slot.shellWriteQueue.offer(payload.toByteArray(Charsets.UTF_8))
            slot.shellWakeupSignal.trySend(Unit)
            true
        } catch (e: Exception) {
            SafeLog.e(TAG, "Failed queueing write to active PTY shell", e)
            false
        }
    }

    fun resize(
        columns: Int,
        rows: Int,
        sessionId: String = TerminalTabs.DEFAULT_SHELL_SESSION_ID
    ): Boolean {
        val slot = slotFor(sessionId)
        val (safeCols, safeRows) = clampPtySize(columns, rows)
        slot.terminalCols = safeCols
        slot.terminalRows = safeRows
        val ch = slot.activeShellChannel ?: return false
        if (!ch.isConnected || ch.isClosed) return false
        slot.pendingPtyResize.set(safeCols to safeRows)
        slot.shellWakeupSignal.trySend(Unit)
        return true
    }

    private fun detachShellHandles(slot: ShellSessionSlot, clearQueue: Boolean): Pair<OutputStream?, ChannelShell?> =
        synchronized(slot.lock) {
            if (clearQueue) {
                slot.shellWriteQueue.clear()
            }
            val out = slot.shellOutputStream
            val ch = slot.activeShellChannel
            slot.shellOutputStream = null
            slot.activeShellChannel = null
            out to ch
        }

    private fun closeDetachedHandles(out: OutputStream?, ch: ChannelShell?) {
        try {
            out?.close()
        } catch (e: Exception) { SafeLog.w(TAG, "closeShellOut", e) }
        try {
            ch?.disconnect()
        } catch (e: Exception) { SafeLog.w(TAG, "closeShellChannel", e) }
    }

    fun detach(clearQueue: Boolean, sessionId: String = TerminalTabs.DEFAULT_SHELL_SESSION_ID) {
        val slot = slotFor(sessionId)
        val (out, ch) = detachShellHandles(slot, clearQueue)
        ssh.scope.runOffMain { closeDetachedHandles(out, ch) }
    }

    fun closeForNode(node: FleetNode, reason: String = "disconnect_node") {
        slots.values.forEach { slot ->
            val current = slot.activeShellNode
            if (current != null && current.hostname.equals(node.hostname, ignoreCase = true)) {
                close(reason, slot.sessionId)
            }
        }
    }

    fun closeAll(reason: String = "manual_close") {
        val ids = (slots.keys + ssh.tabs.all.map { it.sessionId }).distinct()
        ids.forEach { id -> close(reason, id) }
    }

    fun close(reason: String = "manual_close", sessionId: String = TerminalTabs.DEFAULT_SHELL_SESSION_ID) {
        val slot = slotFor(sessionId)
        slot.manualShellDisconnect.set(true)
        val current = slot.activeShellNode
        if (current != null) {
            ssh.log("PTY_DISCONNECTED", "tab=$sessionId host=${current.hostname} reason=$reason exit_status=0")
        }
        val tab = ssh.tabs.all.firstOrNull { it.sessionId == sessionId }
        tab?.markDisconnectedOnUi()
        val (out, ch) = detachShellHandles(slot, clearQueue = true)
        slot.shellWakeupSignal.trySend(Unit)
        ssh.scope.runOffMain { closeDetachedHandles(out, ch) }
    }

    /** The network of the phone changed, so every shell has to find out at once whether it is still alive. */
    fun onNetworkChange(transitionDesc: String) {
        slots.values.forEach { slot ->
            val node = slot.activeShellNode ?: return@forEach
            slot.lastNetworkChangeDesc = transitionDesc
            slot.networkChangePending.set(true)
            ssh.log("PTY_NETWORK_CHANGE", "tab=${slot.sessionId} host=${node.hostname} transition=$transitionDesc action=probe_and_recover")
            slot.shellWakeupSignal.trySend(Unit)
        }
    }

    /** The app is back in front. */
    fun checkAll() {
        slots.values.forEach { slot ->
            if (slot.activeShellChannel != null || slot.activeShellNode != null) {
                slot.foregroundHeartbeatPending.set(true)
                slot.shellWakeupSignal.trySend(Unit)
            }
        }
    }

    companion object {
        private const val TAG = "SshShells"
        const val PTY_HEARTBEAT_INTERVAL_MS = 45_000L
        const val MAX_PTY_RECONNECT_ATTEMPTS = 5

        /** Status of a lost shell while the phone has no network. */
        const val WAITING_FOR_NETWORK = "Waiting for a network…"

        fun clampPtySize(columns: Int, rows: Int): Pair<Int, Int> =
            columns.coerceIn(40, 240) to rows.coerceIn(12, 80)

        fun reconnectBackoffMs(attempt: Int, disconnectReason: String): Long = when (attempt) {
            1 -> if (disconnectReason.contains("network") || disconnectReason.contains("transport")) 300L else 1_000L
            2 -> 2_000L
            3 -> 3_000L
            4 -> 5_000L
            else -> 10_000L
        }

        fun computeIdlePollCeilingMs(isAppInForeground: Boolean): Long =
            if (isAppInForeground) 80L else 3_000L
    }
}
