package com.opsdeck.app.model

import android.content.Context
import com.jcraft.jsch.ChannelShell
import java.io.OutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Starts, resizes and ends the interactive SSH shells and queues what is typed. [ShellConnection] runs one shell,
 * [ShellReconnect] brings a lost one back.
 *
 * Extracted from [SshEngine] to separate interactive terminal transport from non-interactive
 * session/credential management while preserving 100% API compatibility via [SshEngine] delegates.
 */
internal object SshInteractiveShellController {

    /** Status of a lost shell while the phone has no network. */
    internal const val WAITING_FOR_NETWORK = "Waiting for a network…"

    /** Where the state of the network comes from; replaced in tests. */
    @Volatile
    internal var networkOf: (Context?) -> Flow<Boolean> = PhoneNetwork::isOnline

    internal fun clampPtySize(columns: Int, rows: Int): Pair<Int, Int> =
        columns.coerceIn(40, 240) to rows.coerceIn(12, 80)

    internal fun reconnectBackoffMs(attempt: Int, disconnectReason: String): Long = when (attempt) {
        1 -> if (disconnectReason.contains("network") || disconnectReason.contains("transport")) 300L else 1_000L
        2 -> 2_000L
        3 -> 3_000L
        4 -> 5_000L
        else -> 10_000L
    }

    suspend fun startInteractiveShell(
        node: FleetNode,
        context: Context? = null,
        autoReconnect: Boolean = true,
        onStatusChange: (statusText: String, isReconnecting: Boolean) -> Unit = { _, _ -> },
        onStateChange: (Boolean) -> Unit = {},
        onOutput: (String) -> Unit,
        sessionId: String = SshEngine.DEFAULT_SHELL_SESSION_ID
    ) {
        withContext(Dispatchers.IO) {
            val slot = SshEngine.slotFor(sessionId)
            slot.manualShellDisconnect.set(false)
            slot.isWaitingForNetwork = false
            slot.networkChangePending.set(false)
            slot.foregroundHeartbeatPending.set(false)
            closeShellInternal(clearQueue = false, sessionId = sessionId)

            SshConnectionManager.acquirePtyShell(node)
            slot.activeShellNode = node
            SshConnectionManager.log(
                "PTY_CREATE",
                "host=${node.hostname} user=${SshConnectionManager.userFor(node)} port=${node.sshPort} cols=${slot.terminalCols} rows=${slot.terminalRows}"
            )
            val listener = ShellListener(onStatusChange, onStateChange, onOutput)
            val connection = ShellConnection(node, context, slot, listener)
            var wasEverConnected = false
            try {
                val end = ShellReconnect(
                    isOnline = networkOf(context ?: SshEngine.appContext),
                    isInForeground = SshEngine.appInForeground,
                    isStopped = slot.manualShellDisconnect.isSet,
                    maxAttempts = SshEngine.MAX_PTY_RECONNECT_ATTEMPTS,
                    pauseMs = ::reconnectBackoffMs,
                    tell = { step -> tell(step, node, slot, connection, listener) },
                    runShell = { attempt ->
                        slot.isWaitingForNetwork = false
                        connection.run(attempt).also { if (it.wasConnected) wasEverConnected = true }
                    }
                ).run(isAutomatic = autoReconnect)
                if (!wasEverConnected && !slot.manualShellDisconnect.get()) {
                    SshConnectionManager.log("PTY_FAILURE", "host=${node.hostname} reason=${end.reason} attempts=0")
                    withContext(Dispatchers.Main) { onOutput("\r\n[SSH PTY ERROR: ${end.reason}]\r\n") }
                }
            } finally {
                connection.closeChannel()
                synchronized(slot.lock) {
                    slot.isWaitingForNetwork = false
                    if (slot.activeShellNode?.hostname?.equals(node.hostname, ignoreCase = true) == true) {
                        slot.shellWriteQueue.clear()
                        slot.activeShellNode = null
                        slot.activeShellSession = null
                    }
                }
                SshConnectionManager.releasePtyShell(node)
                withContext(NonCancellable + Dispatchers.Main) {
                    onStatusChange("SSH Disconnected", false)
                    onStateChange(false)
                    onOutput("\r\n[PTY Session Closed]\r\n")
                }
            }
        }
    }

    /** Tells the user and the log what happens to a lost shell. */
    private suspend fun tell(step: ShellStep, node: FleetNode, slot: SshEngine.ShellSessionSlot, connection: ShellConnection, listener: ShellListener) {
        val max = SshEngine.MAX_PTY_RECONNECT_ATTEMPTS
        val (status, output) = when (step) {
            is ShellStep.WaitsForNetwork -> {
                slot.isWaitingForNetwork = true
                if (slot.shellWriteQueue.isNotEmpty()) connection.dropTypedInput()
                SshConnectionManager.log("PTY_RECONNECT", "host=${node.hostname} waiting_for_network reason=${step.reason}")
                WAITING_FOR_NETWORK to "[Connection Lost (${step.reason}). It comes back when the phone has a network.]"
            }
            is ShellStep.TriesAgain -> {
                slot.isWaitingForNetwork = false
                val routes = SshEngine.candidateHostsForNode(node).joinToString(",")
                SshConnectionManager.log("PTY_RECONNECT", "host=${node.hostname} attempt=${step.attempt}/$max pause_ms=${step.pauseMs} reason=${step.reason} routes=$routes")
                val text = when {
                    step.isWaitingForBudget -> "Too many logins. Next try in ${SshSessionPolicyHelper.seconds(step.pauseMs)}"
                    step.attempt == 1 -> "Connection Lost — Reconnecting…"
                    else -> "Reconnecting… (${step.attempt}/$max)"
                }
                text to if (step.attempt == 1) "[Connection Lost (${step.reason}) — Reconnecting...]" else null
            }
            is ShellStep.GivesUp -> {
                SshConnectionManager.log("PTY_FAILURE", "host=${node.hostname} reason=reconnect_exhausted(${step.reason}) attempts=${step.attempts}")
                "Connection Lost" to "[PTY Failure: Connection lost (${step.reason}). Reconnect exhausted after ${step.attempts} attempts.]"
            }
        }
        withContext(Dispatchers.Main) {
            listener.onStatusChange(status, step !is ShellStep.GivesUp)
            output?.let { listener.onOutput("\r\n$it\r\n") }
        }
    }

    fun writeToShell(
        text: String,
        appendCarriageReturn: Boolean = true,
        sessionId: String = SshEngine.DEFAULT_SHELL_SESSION_ID
    ): Boolean {
        return try {
            val slot = SshEngine.slotFor(sessionId)
            val channel = slot.activeShellChannel
            val tab = SshEngine.terminalTabs.firstOrNull { it.sessionId == sessionId } ?: SshEngine.terminalSession
            val isReconnectingActive = tab.isReconnecting && slot.activeShellNode != null && !slot.isWaitingForNetwork
            if ((channel == null || !channel.isConnected || channel.isClosed) && !isReconnectingActive) {
                return false
            }
            slot.lastShellWriteMs = monotonicNowMs()
            SshConnectionManager.recordActiveShellWrite()
            val payload = if (appendCarriageReturn) "$text\r" else text
            slot.shellWriteQueue.offer(payload.toByteArray(Charsets.UTF_8))
            slot.shellWakeupSignal.trySend(Unit)
            true
        } catch (e: Exception) {
            SafeLog.e("SshEngine", "Failed queueing write to active PTY shell", e)
            false
        }
    }

    fun resizePty(
        columns: Int,
        rows: Int,
        sessionId: String = SshEngine.DEFAULT_SHELL_SESSION_ID
    ): Boolean {
        val slot = SshEngine.slotFor(sessionId)
        val (safeCols, safeRows) = clampPtySize(columns, rows)
        slot.terminalCols = safeCols
        slot.terminalRows = safeRows
        val ch = slot.activeShellChannel ?: return false
        if (!ch.isConnected || ch.isClosed) return false
        slot.pendingPtyResize.set(safeCols to safeRows)
        slot.shellWakeupSignal.trySend(Unit)
        return true
    }

    private fun detachShellHandles(slot: SshEngine.ShellSessionSlot, clearQueue: Boolean): Pair<OutputStream?, ChannelShell?> =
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
        } catch (e: Exception) { SafeLog.w("SshEngine", "closeShellOut", e) }
        try {
            ch?.disconnect()
        } catch (e: Exception) { SafeLog.w("SshEngine", "closeShellChannel", e) }
    }

    fun closeShellInternal(clearQueue: Boolean, sessionId: String = SshEngine.DEFAULT_SHELL_SESSION_ID) {
        val slot = SshEngine.slotFor(sessionId)
        val (out, ch) = detachShellHandles(slot, clearQueue)
        val isMainThread = runCatching {
            val mainLooper = android.os.Looper.getMainLooper()
            mainLooper != null && android.os.Looper.myLooper() == mainLooper
        }.getOrDefault(false)
        if (isMainThread) {
            SshEngine.ioCleanupScope.launch { closeDetachedHandles(out, ch) }
        } else {
            closeDetachedHandles(out, ch)
        }
    }

    fun closeShellForNode(node: FleetNode, reason: String = "disconnect_node") {
        SshEngine.shellSlots.values.forEach { slot ->
            val current = slot.activeShellNode
            if (current != null && current.hostname.equals(node.hostname, ignoreCase = true)) {
                closeShell(reason, slot.sessionId)
            }
        }
    }

    fun closeAllShells(reason: String = "manual_close") {
        val ids = (SshEngine.shellSlots.keys + SshEngine.terminalTabs.map { it.sessionId }).distinct()
        ids.forEach { id -> closeShell(reason, id) }
    }

    fun closeShell(reason: String = "manual_close", sessionId: String = SshEngine.DEFAULT_SHELL_SESSION_ID) {
        val slot = SshEngine.slotFor(sessionId)
        slot.manualShellDisconnect.set(true)
        val current = slot.activeShellNode
        if (current != null) {
            SshConnectionManager.log("PTY_DISCONNECTED", "tab=$sessionId host=${current.hostname} reason=$reason exit_status=0")
        }
        val tab = SshEngine.terminalTabs.firstOrNull { it.sessionId == sessionId }
        tab?.markDisconnectedOnUi()
        val (out, ch) = detachShellHandles(slot, clearQueue = true)
        slot.shellWakeupSignal.trySend(Unit)
        val isMainThread = runCatching {
            val mainLooper = android.os.Looper.getMainLooper()
            mainLooper != null && android.os.Looper.myLooper() == mainLooper
        }.getOrDefault(false)
        if (isMainThread) {
            SshEngine.ioCleanupScope.launch { closeDetachedHandles(out, ch) }
        } else {
            closeDetachedHandles(out, ch)
        }
    }

    internal fun monotonicNowMs(): Long = System.nanoTime() / 1_000_000L

    internal fun computeIdlePollCeilingMs(isAppInForeground: Boolean): Long =
        if (isAppInForeground) 80L else 3_000L
}
