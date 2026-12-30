package com.opsdeck.app.model

import android.content.Context
import com.jcraft.jsch.ChannelShell
import com.jcraft.jsch.JSchException
import com.jcraft.jsch.Session
import java.io.OutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Coordinates interactive SSH PTY shell lifecycles, non-blocking UI writes, dynamic window resizes,
 * foreground/background heartbeat throttling, and exponential auto-reconnect.
 *
 * Extracted from [SshEngine] to separate interactive terminal transport from non-interactive
 * session/credential management while preserving 100% API compatibility via [SshEngine] delegates.
 */
internal object SshInteractiveShellController {

    private const val PTY_OPEN_TIMEOUT_MS = 8_000
    private val OSC_SEQUENCE_REGEX = Regex("\u001b\\][^\u0007\u001b]*(?:\u0007|\u001b\\\\)")

    internal fun clampPtySize(columns: Int, rows: Int): Pair<Int, Int> =
        columns.coerceIn(40, 240) to rows.coerceIn(12, 80)

    internal fun reconnectBackoffMs(attempt: Int, disconnectReason: String): Long = when (attempt) {
        1 -> if (disconnectReason.contains("network") || disconnectReason.contains("transport")) 300L else 1_000L
        2 -> 2_000L
        3 -> 3_000L
        else -> 5_000L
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
            slot.networkChangePending.set(false)
            slot.foregroundHeartbeatPending.set(false)
            closeShellInternal(clearQueue = false, sessionId = sessionId)

            SshConnectionManager.acquirePtyShell(node)
            slot.activeShellNode = node
            var currentSession: Session? = null
            var ownedChannel: ChannelShell? = null
            var wasEverConnected = false
            var reconnectAttempt = 0

            SshConnectionManager.log(
                "PTY_CREATE",
                "host=${node.hostname} user=${SshConnectionManager.userFor(node)} port=${node.sshPort} cols=${slot.terminalCols} rows=${slot.terminalRows}"
            )

            try {
                while (isActive && !slot.manualShellDisconnect.get()) {
                    var disconnectReason = "unknown"
                    var authFailure = false
                    try {
                        val openStartNanos = System.nanoTime()
                        val isRecoveryAttempt = reconnectAttempt > 0
                        val session = SshEngine.getSession(
                            node = node,
                            context = context,
                            replacing = if (isRecoveryAttempt) currentSession else null,
                            isPtyRecovery = isRecoveryAttempt
                        )
                        currentSession = session
                        slot.activeShellSession = session

                        val (shellChannel, inStream, output) = withTimeoutOrNull(PTY_OPEN_TIMEOUT_MS.toLong() + 2_000L) {
                            val ch = session.openChannel("shell") as ChannelShell
                            ownedChannel = ch
                            ch.setPty(true)
                            ch.setPtyType("xterm-256color")
                            val (safeCols, safeRows) = clampPtySize(slot.terminalCols, slot.terminalRows)
                            ch.setPtySize(safeCols, safeRows, safeCols * 8, safeRows * 16)
                            val input = ch.inputStream
                            val out = ch.outputStream
                            ch.connect(PTY_OPEN_TIMEOUT_MS)
                            Triple(ch, input, out)
                        } ?: throw JSchException("PTY channel open timed out (${PTY_OPEN_TIMEOUT_MS}ms)")

                        synchronized(slot.lock) {
                            slot.activeShellChannel = shellChannel
                            slot.shellOutputStream = output
                        }

                        val endpointStr = SshConnectionManager.status(node)?.endpoint ?: "${node.publicIp}:${node.sshPort}"
                        val openRttMs = ((System.nanoTime() - openStartNanos) / 1_000_000L).coerceAtLeast(1L)
                        if (isRecoveryAttempt) {
                            SshConnectionManager.log(
                                "PTY_RECOVERED",
                                "host=${node.hostname} endpoint=$endpointStr attempt=$reconnectAttempt recovery_ms=$openRttMs"
                            )
                            withContext(Dispatchers.Main) {
                                onStatusChange("SSH Connected", false)
                                onStateChange(true)
                                onOutput("\r\n[Reconnected to ${node.hostname} via $endpointStr]\r\n")
                            }
                        } else {
                            SshConnectionManager.log(
                                "PTY_CONNECTED",
                                "host=${node.hostname} endpoint=$endpointStr rtt_ms=$openRttMs"
                            )
                            withContext(Dispatchers.Main) {
                                onStatusChange("SSH Connected", false)
                                onStateChange(true)
                            }
                        }

                        wasEverConnected = true
                        reconnectAttempt = 0

                        val buffer = ByteArray(4096)
                        val batchBuilder = StringBuilder()
                        val ptyUtf8 = SshEngine.StreamingUtf8Decoder()
                        var lastUiFlushMs = 0L
                        var idleDelayMs = 8L
                        var lastHeartbeatMs = monotonicNowMs()

                        while (isActive && !slot.manualShellDisconnect.get()) {
                            var wroteAny = false
                            while (true) {
                                val bytes = slot.shellWriteQueue.poll() ?: break
                                try {
                                    output.write(bytes)
                                    wroteAny = true
                                } catch (writeErr: Exception) {
                                    disconnectReason = "write_io_error(${writeErr.javaClass.simpleName})"
                                    throw writeErr
                                }
                            }
                            if (wroteAny) {
                                try {
                                    output.flush()
                                    SshConnectionManager.recordActivity(node)
                                    idleDelayMs = 8L
                                } catch (flushErr: Exception) {
                                    disconnectReason = "flush_io_error(${flushErr.javaClass.simpleName})"
                                    throw flushErr
                                }
                            }

                            slot.pendingPtyResize.getAndSet(null)?.let { (cols, rows) ->
                                if (shellChannel.isConnected && !shellChannel.isClosed) {
                                    runCatching { shellChannel.setPtySize(cols, rows, cols * 8, rows * 16) }
                                }
                            }

                            val netChanged = slot.networkChangePending.getAndSet(false)
                            val fgWakeup = slot.foregroundHeartbeatPending.getAndSet(false)
                            val nowMs = monotonicNowMs()
                            if (netChanged || fgWakeup || (SshEngine.isAppInForeground && (nowMs - lastHeartbeatMs) >= SshEngine.PTY_HEARTBEAT_INTERVAL_MS)) {
                                lastHeartbeatMs = nowMs
                                val candidateHosts = SshEngine.candidateHostsForNode(node)
                                val currentHost = endpointStr.substringBeforeLast(":")
                                val routeInvalidated = netChanged && currentHost.isNotEmpty() && candidateHosts.isNotEmpty() && currentHost !in candidateHosts
                                if (routeInvalidated) {
                                    disconnectReason = "network_route_changed(${slot.lastNetworkChangeDesc})"
                                    SshConnectionManager.log("PTY_HEARTBEAT", "host=${node.hostname} endpoint=$endpointStr status=failed reason=$disconnectReason")
                                    break
                                }
                                val hbOk = try {
                                    if (!session.isConnected) false else {
                                        session.sendKeepAliveMsg()
                                        true
                                    }
                                } catch (e: Exception) {
                                    SafeLog.d("SshInteractiveShellController", "heartbeat: ${e.javaClass.simpleName}")
                                    false
                                }
                                if (hbOk) {
                                    SshConnectionManager.recordActivity(node)
                                    SshConnectionManager.log("PTY_HEARTBEAT", "host=${node.hostname} endpoint=$endpointStr status=ok")
                                } else {
                                    disconnectReason = if (netChanged) "transport_handoff(${slot.lastNetworkChangeDesc})" else "heartbeat_timeout"
                                    SshConnectionManager.log("PTY_HEARTBEAT", "host=${node.hostname} endpoint=$endpointStr status=failed reason=$disconnectReason")
                                    break
                                }
                            }

                            val available = try {
                                inStream.available()
                            } catch (availErr: Exception) {
                                disconnectReason = "read_available_error(${availErr.javaClass.simpleName})"
                                break
                            }

                            if (available > 0) {
                                SshConnectionManager.recordActivity(node)
                                var eofReached = false
                                var availNow = available
                                while (availNow > 0) {
                                    val bytesRead = inStream.read(buffer, 0, minOf(buffer.size, availNow))
                                    if (bytesRead < 0) {
                                        eofReached = true
                                        break
                                    }
                                    if (bytesRead == 0) break
                                    batchBuilder.append(ptyUtf8.decode(buffer, 0, bytesRead))
                                    availNow = inStream.available()
                                }
                                val flushNowMs = monotonicNowMs()
                                val shouldFlushUi = batchBuilder.isNotEmpty() &&
                                    (eofReached || batchBuilder.length >= 8192 || (flushNowMs - lastUiFlushMs) >= 33L)
                                if (shouldFlushUi) {
                                    lastUiFlushMs = flushNowMs
                                    val rawText = batchBuilder.toString()
                                    batchBuilder.setLength(0)
                                    val sanitized = if (rawText.indexOf('\u001b') >= 0) {
                                        rawText.replace(OSC_SEQUENCE_REGEX, "")
                                    } else {
                                        rawText
                                    }
                                    onOutput(sanitized)
                                }
                                if (eofReached) {
                                    val tail = ptyUtf8.flush()
                                    if (tail.isNotEmpty()) onOutput(tail)
                                    disconnectReason = if (session.isConnected && shellChannel.exitStatus >= 0) "remote_exit_0" else "stream_eof"
                                    break
                                }
                                idleDelayMs = 8L
                            } else if (batchBuilder.isNotEmpty() && (monotonicNowMs() - lastUiFlushMs) >= 33L) {
                                lastUiFlushMs = monotonicNowMs()
                                val rawText = batchBuilder.toString()
                                batchBuilder.setLength(0)
                                val sanitized = if (rawText.indexOf('\u001b') >= 0) rawText.replace(OSC_SEQUENCE_REGEX, "") else rawText
                                onOutput(sanitized)
                            } else if (!session.isConnected) {
                                val tail = ptyUtf8.flush()
                                if (tail.isNotEmpty()) batchBuilder.append(tail)
                                if (batchBuilder.isNotEmpty()) {
                                    val rawText = batchBuilder.toString()
                                    batchBuilder.setLength(0)
                                    val sanitized = if (rawText.indexOf('\u001b') >= 0) rawText.replace(OSC_SEQUENCE_REGEX, "") else rawText
                                    onOutput(sanitized)
                                }
                                disconnectReason = "session_transport_lost"
                                break
                            } else if (shellChannel.isClosed || shellChannel.isEOF) {
                                val tail = ptyUtf8.flush()
                                if (tail.isNotEmpty()) batchBuilder.append(tail)
                                if (batchBuilder.isNotEmpty()) {
                                    val rawText = batchBuilder.toString()
                                    batchBuilder.setLength(0)
                                    val sanitized = if (rawText.indexOf('\u001b') >= 0) rawText.replace(OSC_SEQUENCE_REGEX, "") else rawText
                                    onOutput(sanitized)
                                }
                                // `exit` hands on the status of the last command, so 1 or 130 is no lost connection. Without a status it is -1
                                val exitCode = shellChannel.exitStatus
                                disconnectReason = if (session.isConnected && exitCode >= 0) "remote_exit_0" else "channel_closed(exit=$exitCode)"
                                break
                            } else {
                                val sinceInputMs = monotonicNowMs() - slot.lastShellWriteMs
                                if (sinceInputMs < 500L) {
                                    idleDelayMs = 8L
                                } else {
                                    val maxIdle = computeIdlePollCeilingMs(SshEngine.isAppInForeground)
                                    if (idleDelayMs < maxIdle) idleDelayMs = (idleDelayMs * 2).coerceAtMost(maxIdle)
                                }
                                withTimeoutOrNull(idleDelayMs) {
                                    slot.shellWakeupSignal.receive()
                                }
                            }
                        }
                    } catch (e: CancellationException) {
                        disconnectReason = "coroutine_cancelled"
                        SshConnectionManager.log("PTY_DISCONNECTED", "host=${node.hostname} reason=$disconnectReason exit_status=-1")
                        throw e
                    } catch (e: Exception) {
                        val kind = SshConnectionManager.classify(e)
                        if (kind == SshConnectionManager.FailureKind.AUTH) {
                            authFailure = true
                        }
                        if (disconnectReason == "unknown") {
                            disconnectReason = e.localizedMessage ?: e.javaClass.simpleName
                        }
                    } finally {
                        try { ownedChannel?.disconnect() } catch (e: Exception) { SafeLog.w("SshEngine", "catch", e) }
                        synchronized(slot.lock) {
                            if (slot.activeShellChannel === ownedChannel) {
                                slot.activeShellChannel = null
                                slot.shellOutputStream = null
                            }
                        }
                    }

                    val exitCode = ownedChannel?.exitStatus ?: -1
                    val endpointStr = SshConnectionManager.status(node)?.endpoint ?: "${node.publicIp}:${node.sshPort}"
                    SshConnectionManager.log(
                        "PTY_DISCONNECTED",
                        "host=${node.hostname} endpoint=$endpointStr reason=$disconnectReason exit_status=$exitCode"
                    )

                    val isCleanUserExit = disconnectReason == "remote_exit_0" || slot.manualShellDisconnect.get()
                    if (!isActive || isCleanUserExit || authFailure || !autoReconnect || !wasEverConnected) {
                        if (!isCleanUserExit && !wasEverConnected) {
                            SshConnectionManager.log("PTY_FAILURE", "host=${node.hostname} reason=$disconnectReason attempts=$reconnectAttempt")
                            withContext(Dispatchers.Main) {
                                onOutput("\r\n[SSH PTY ERROR: $disconnectReason]\r\n")
                            }
                        }
                        break
                    }

                    reconnectAttempt++
                    if (reconnectAttempt > SshEngine.MAX_PTY_RECONNECT_ATTEMPTS) {
                        SshConnectionManager.log(
                            "PTY_FAILURE",
                            "host=${node.hostname} reason=reconnect_exhausted($disconnectReason) attempts=${reconnectAttempt - 1}"
                        )
                        withContext(Dispatchers.Main) {
                            onStatusChange("Connection Lost", false)
                            onOutput("\r\n[PTY Failure: Connection lost ($disconnectReason). Reconnect exhausted after ${SshEngine.MAX_PTY_RECONNECT_ATTEMPTS} attempts.]\r\n")
                        }
                        break
                    }

                    val candidates = SshEngine.candidateHostsForNode(node).joinToString(",")
                    SshConnectionManager.log(
                        "PTY_RECONNECT",
                        "host=${node.hostname} attempt=$reconnectAttempt/${SshEngine.MAX_PTY_RECONNECT_ATTEMPTS} reason=$disconnectReason routes=$candidates"
                    )
                    withContext(Dispatchers.Main) {
                        if (reconnectAttempt == 1) {
                            onStatusChange("Connection Lost — Reconnecting…", true)
                            onOutput("\r\n[Connection Lost ($disconnectReason) — Reconnecting...]\r\n")
                        } else {
                            onStatusChange("Reconnecting… ($reconnectAttempt/${SshEngine.MAX_PTY_RECONNECT_ATTEMPTS})", true)
                        }
                    }

                    delay(reconnectBackoffMs(reconnectAttempt, disconnectReason))
                }
            } finally {
                try { ownedChannel?.disconnect() } catch (e: Exception) { SafeLog.w("SshEngine", "catch", e) }
                synchronized(slot.lock) {
                    if (slot.activeShellChannel === ownedChannel) {
                        slot.activeShellChannel = null
                        slot.shellOutputStream = null
                    }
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

    fun writeToShell(
        text: String,
        appendCarriageReturn: Boolean = true,
        sessionId: String = SshEngine.DEFAULT_SHELL_SESSION_ID
    ): Boolean {
        return try {
            val slot = SshEngine.slotFor(sessionId)
            val channel = slot.activeShellChannel
            val tab = SshEngine.terminalTabs.firstOrNull { it.sessionId == sessionId } ?: SshEngine.terminalSession
            val isReconnectingActive = tab.isReconnecting && slot.activeShellNode != null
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
