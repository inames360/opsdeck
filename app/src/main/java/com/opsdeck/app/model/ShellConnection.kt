package com.opsdeck.app.model

import com.jcraft.jsch.ChannelShell
import com.jcraft.jsch.JSchException
import com.jcraft.jsch.Session
import java.io.InputStream
import java.io.OutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Who hears about a shell: status and state on the main thread, output on the thread that reads it. */
internal class ShellListener(
    val onStatusChange: (statusText: String, isReconnecting: Boolean) -> Unit,
    val onStateChange: (Boolean) -> Unit,
    val onOutput: (String) -> Unit
)

/**
 * The shell of one terminal tab: opens it, passes data both ways and says why it ended. [ShellReconnect] calls [run]
 * again after a loss.
 */
internal class ShellConnection(
    private val ssh: SshPool,
    private val node: FleetNode,
    private val slot: ShellSessionSlot,
    private val listener: ShellListener
) {
    private class OpenShell(
        val lease: SshLease,
        val channel: ChannelShell,
        val input: InputStream,
        val output: OutputStream,
        val endpoint: String
    ) {
        val session: Session get() = lease.session
        val pulse = ServerPulse()
        var lastHeartbeatMs = SshPool.monotonicNowMs()
        /** What a missing answer to the last question means. */
        var questionReason = HEARTBEAT_TIMEOUT
    }

    /** Typed input could not be written. It is not sent again: it was meant for the shell that is gone. */
    private class InputLostException(val reason: String, cause: Exception) : Exception(reason, cause)

    private var lastSession: Session? = null
    private var channel: ChannelShell? = null

    suspend fun run(attempt: Int): ShellEnd {
        var wasConnected = false
        var isRefused = false
        var isInputLost = false
        var retryInMs = 0L
        val reason = try {
            val startNanos = System.nanoTime()
            ssh.use(
                node,
                purpose = if (attempt > 0) SshPurpose.SHELL_AGAIN else SshPurpose.SHELL,
                replacing = if (attempt > 0) lastSession else null
            ) { lease ->
                val shell = open(lease, attempt, startNanos)
                wasConnected = true
                pump(shell)
            }
        } catch (e: CancellationException) {
            ssh.log("PTY_DISCONNECTED", "host=${node.hostname} reason=coroutine_cancelled exit_status=-1")
            throw e
        } catch (e: InputLostException) {
            isInputLost = true
            e.reason
        } catch (e: Exception) {
            val failure = (e as? SshLoginException)?.failure
            retryInMs = (failure as? SshResult.LoginPaused)?.retryInMs ?: 0L
            isRefused = failure is SshResult.LoginRefused || (failure as? SshResult.LoginPaused)?.afterRefusal == true
            e.localizedMessage ?: e.javaClass.simpleName
        } finally {
            closeChannel()
        }
        ssh.log(
            "PTY_DISCONNECTED",
            "host=${node.hostname} endpoint=${currentEndpoint()} reason=$reason exit_status=${channel?.exitStatus ?: -1}"
        )
        val isFinal = reason == REMOTE_EXIT || isRefused
        if (wasConnected && !isFinal && (isInputLost || slot.shellWriteQueue.isNotEmpty())) dropTypedInput()
        return ShellEnd(reason, wasConnected, isFinal, retryInMs)
    }

    /** What was typed for the shell that is gone could do harm in a new one. */
    fun dropTypedInput() {
        slot.shellWriteQueue.clear()
        if (!slot.manualShellDisconnect.get()) listener.onOutput("\r\n[What was typed last was not sent.]\r\n")
    }

    fun closeChannel() {
        val own = channel
        try {
            own?.disconnect()
        } catch (e: Exception) { SafeLog.w(TAG, "closeChannel", e) }
        synchronized(slot.lock) {
            if (slot.activeShellChannel === own) {
                slot.activeShellChannel = null
                slot.shellOutputStream = null
            }
        }
    }

    private fun currentEndpoint(): String = ssh.connectionStatus(node)?.endpoint ?: "${node.publicIp}:${node.sshPort}"

    private suspend fun open(lease: SshLease, attempt: Int, startNanos: Long): OpenShell {
        lastSession = lease.session
        val (cols, rows) = SshInteractiveShellController.clampPtySize(slot.terminalCols, slot.terminalRows)
        val (input, output) = withTimeoutOrNull(OPEN_TIMEOUT_MS + 2_000L) {
            val opened = lease.openShell()
            channel = opened
            opened.setPty(true)
            opened.setPtyType("xterm-256color")
            opened.setPtySize(cols, rows, cols * 8, rows * 16)
            val streams = opened.inputStream to opened.outputStream
            lease.connect(opened, OPEN_TIMEOUT_MS)
            streams
        } ?: throw JSchException("PTY channel open timed out (${OPEN_TIMEOUT_MS}ms)")
        val opened = channel ?: throw JSchException("PTY channel is closed")
        synchronized(slot.lock) {
            slot.activeShellChannel = opened
            slot.shellOutputStream = output
        }
        val shell = OpenShell(lease, opened, input, output, currentEndpoint())
        val openMs = ((System.nanoTime() - startNanos) / 1_000_000L).coerceAtLeast(1L)
        val isRecovery = attempt > 0
        if (isRecovery) {
            ssh.log("PTY_RECOVERED", "host=${node.hostname} endpoint=${shell.endpoint} attempt=$attempt recovery_ms=$openMs")
        } else {
            ssh.log("PTY_CONNECTED", "host=${node.hostname} endpoint=${shell.endpoint} rtt_ms=$openMs")
        }
        withContext(Dispatchers.Main) {
            listener.onStatusChange("SSH Connected", false)
            listener.onStateChange(true)
            if (isRecovery) listener.onOutput("\r\n[Reconnected to ${node.hostname} via ${shell.endpoint}]\r\n")
        }
        return shell
    }

    /** Runs while the shell is open and returns why it ended. */
    private suspend fun pump(shell: OpenShell): String {
        val batch = OutputBatch(listener.onOutput)
        val buffer = ByteArray(4096)
        var idleDelayMs = SHORTEST_IDLE_MS
        while (!slot.manualShellDisconnect.get()) {
            currentCoroutineContext().ensureActive()
            if (sendTypedInput(shell)) idleDelayMs = SHORTEST_IDLE_MS
            slot.pendingPtyResize.getAndSet(null)?.let { (cols, rows) ->
                if (shell.channel.isConnected && !shell.channel.isClosed) {
                    runCatching { shell.channel.setPtySize(cols, rows, cols * 8, rows * 16) }
                }
            }
            whyNotAlive(shell)?.let { return it }

            val available = try {
                shell.input.available()
            } catch (e: Exception) {
                return "read_available_error(${e.javaClass.simpleName})"
            }
            if (available > 0) {
                shell.lease.sawTraffic()
                val isEnded = readAvailable(shell.input, available, buffer, batch)
                if (batch.isDue()) batch.flush()
                if (isEnded) {
                    batch.finish()
                    return if (shell.session.isConnected && shell.channel.exitStatus >= 0) REMOTE_EXIT else "stream_eof"
                }
                idleDelayMs = SHORTEST_IDLE_MS
            } else if (batch.isDue()) {
                batch.flush()
            } else if (!shell.session.isConnected) {
                batch.finish()
                return "session_transport_lost"
            } else if (shell.channel.isClosed || shell.channel.isEOF) {
                batch.finish()
                // `exit` hands on the status of the last command, so 1 or 130 is no lost connection. Without a status it is -1
                val exitCode = shell.channel.exitStatus
                return if (shell.session.isConnected && exitCode >= 0) REMOTE_EXIT else "channel_closed(exit=$exitCode)"
            } else {
                idleDelayMs = nextIdleDelayMs(idleDelayMs)
                withTimeoutOrNull(idleDelayMs) { slot.shellWakeupSignal.receive() }
            }
        }
        return "closed_by_app"
    }

    private fun nextIdleDelayMs(current: Long): Long {
        if (SshPool.monotonicNowMs() - slot.lastShellWriteMs < 500L) return SHORTEST_IDLE_MS
        val longest = SshInteractiveShellController.computeIdlePollCeilingMs(ssh.isAppInForeground)
        return if (current < longest) (current * 2).coerceAtMost(longest) else current
    }

    private fun sendTypedInput(shell: OpenShell): Boolean {
        var hasWritten = false
        while (true) {
            val bytes = slot.shellWriteQueue.poll() ?: break
            try {
                shell.output.write(bytes)
                hasWritten = true
            } catch (e: Exception) {
                throw InputLostException("write_io_error(${e.javaClass.simpleName})", e)
            }
        }
        if (hasWritten) {
            try {
                shell.output.flush()
                shell.lease.sawTraffic()
            } catch (e: Exception) {
                throw InputLostException("flush_io_error(${e.javaClass.simpleName})", e)
            }
        }
        return hasWritten
    }

    /** Reads what is there, but not without end: typed input has to get out between the parts of a fast output. */
    private fun readAvailable(input: InputStream, available: Int, buffer: ByteArray, batch: OutputBatch): Boolean {
        var left = available
        while (left > 0 && !batch.isFull) {
            val count = input.read(buffer, 0, minOf(buffer.size, left))
            if (count < 0) return true
            if (count == 0) return false
            batch.add(buffer, count)
            left = input.available()
        }
        return false
    }

    /**
     * Asks the server for a sign of life: every 45 seconds while the app is open, when it comes back to the front and
     * when the network changed. Returns why the connection counts as lost, or null.
     */
    private fun whyNotAlive(shell: OpenShell): String? {
        val nowMs = SshPool.monotonicNowMs()
        val received = shell.lease.receivedBytes
        when (shell.pulse.look(nowMs, received ?: 0L)) {
            ServerPulse.State.ANSWERED -> isAlive(shell)
            ServerPulse.State.LOST -> return isLost(shell, shell.questionReason)
            else -> Unit
        }

        val isNetworkNew = slot.networkChangePending.getAndSet(false)
        val isBackInFront = slot.foregroundHeartbeatPending.getAndSet(false)
        val isDue = ssh.isAppInForeground && nowMs - shell.lastHeartbeatMs >= SshInteractiveShellController.PTY_HEARTBEAT_INTERVAL_MS
        if (!isNetworkNew && !isBackInFront && !isDue) return null
        shell.lastHeartbeatMs = nowMs
        if (isNetworkNew) {
            val hosts = SshRoutes.hostsOf(node)
            val host = shell.endpoint.substringBeforeLast(":")
            if (host.isNotEmpty() && hosts.isNotEmpty() && host !in hosts) return isLost(shell, "network_route_changed(${slot.lastNetworkChangeDesc})")
        }
        shell.questionReason = if (isNetworkNew) "transport_handoff(${slot.lastNetworkChangeDesc})" else HEARTBEAT_TIMEOUT
        if (!shell.session.isConnected || !SshJsch.takesKeepAlive(shell.session)) return isLost(shell, shell.questionReason)
        if (received == null) isAlive(shell) else shell.pulse.asked(nowMs, received)
        return null
    }

    private fun isAlive(shell: OpenShell) {
        shell.lease.sawTraffic()
        ssh.log("PTY_HEARTBEAT", "host=${node.hostname} endpoint=${shell.endpoint} status=ok")
    }

    private fun isLost(shell: OpenShell, reason: String): String {
        ssh.log("PTY_HEARTBEAT", "host=${node.hostname} endpoint=${shell.endpoint} status=failed reason=$reason")
        return reason
    }

    /** Collects output for a moment, so that a fast stream is not drawn packet by packet. */
    private class OutputBatch(private val onOutput: (String) -> Unit) {
        private val decoder = StreamingUtf8Decoder()
        private val text = StringBuilder()
        private var lastFlushMs = 0L

        val isFull: Boolean get() = text.length >= FULL

        fun add(bytes: ByteArray, count: Int) {
            text.append(decoder.decode(bytes, 0, count))
        }

        fun isDue(): Boolean = text.isNotEmpty() && (isFull || SshPool.monotonicNowMs() - lastFlushMs >= INTERVAL_MS)

        fun flush() {
            lastFlushMs = SshPool.monotonicNowMs()
            val raw = text.toString()
            text.setLength(0)
            onOutput(if (raw.indexOf('\u001b') >= 0) raw.replace(OSC_SEQUENCE, "") else raw)
        }

        fun finish() {
            text.append(decoder.flush())
            if (text.isNotEmpty()) flush()
        }

        private companion object {
            const val FULL = 8192
            const val INTERVAL_MS = 33L
            val OSC_SEQUENCE = Regex("\u001b\\][^\u0007\u001b]*(?:\u0007|\u001b\\\\)")
        }
    }

    private companion object {
        const val TAG = "ShellConnection"
        const val OPEN_TIMEOUT_MS = 8_000
        const val SHORTEST_IDLE_MS = 8L
        const val REMOTE_EXIT = "remote_exit_0"
        const val HEARTBEAT_TIMEOUT = "heartbeat_timeout"
    }
}
