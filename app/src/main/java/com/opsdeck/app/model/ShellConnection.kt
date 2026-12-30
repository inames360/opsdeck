package com.opsdeck.app.model

import android.content.Context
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
    private val node: FleetNode,
    private val context: Context?,
    private val slot: SshEngine.ShellSessionSlot,
    private val listener: ShellListener
) {
    private class OpenShell(
        val session: Session,
        val channel: ChannelShell,
        val input: InputStream,
        val output: OutputStream,
        val endpoint: String
    ) {
        val pulse = ServerPulse()
        var lastHeartbeatMs = SshInteractiveShellController.monotonicNowMs()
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
            val shell = open(attempt)
            wasConnected = true
            pump(shell)
        } catch (e: CancellationException) {
            SshConnectionManager.log("PTY_DISCONNECTED", "host=${node.hostname} reason=coroutine_cancelled exit_status=-1")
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
        SshConnectionManager.log(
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

    private fun currentEndpoint(): String = SshConnectionManager.status(node)?.endpoint ?: "${node.publicIp}:${node.sshPort}"

    private suspend fun open(attempt: Int): OpenShell {
        val startNanos = System.nanoTime()
        val isRecovery = attempt > 0
        val session = SshEngine.getSession(
            node = node,
            context = context,
            replacing = if (isRecovery) lastSession else null,
            isPtyRecovery = isRecovery
        )
        lastSession = session
        slot.activeShellSession = session
        val (cols, rows) = SshInteractiveShellController.clampPtySize(slot.terminalCols, slot.terminalRows)
        val (input, output) = withTimeoutOrNull(OPEN_TIMEOUT_MS + 2_000L) {
            val opened = session.openChannel("shell") as ChannelShell
            channel = opened
            opened.setPty(true)
            opened.setPtyType("xterm-256color")
            opened.setPtySize(cols, rows, cols * 8, rows * 16)
            val streams = opened.inputStream to opened.outputStream
            opened.connect(OPEN_TIMEOUT_MS)
            streams
        } ?: throw JSchException("PTY channel open timed out (${OPEN_TIMEOUT_MS}ms)")
        val opened = channel ?: throw JSchException("PTY channel is closed")
        synchronized(slot.lock) {
            slot.activeShellChannel = opened
            slot.shellOutputStream = output
        }
        val shell = OpenShell(session, opened, input, output, currentEndpoint())
        val openMs = ((System.nanoTime() - startNanos) / 1_000_000L).coerceAtLeast(1L)
        if (isRecovery) {
            SshConnectionManager.log("PTY_RECOVERED", "host=${node.hostname} endpoint=${shell.endpoint} attempt=$attempt recovery_ms=$openMs")
        } else {
            SshConnectionManager.log("PTY_CONNECTED", "host=${node.hostname} endpoint=${shell.endpoint} rtt_ms=$openMs")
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
            if (sendTypedInput(shell.output)) idleDelayMs = SHORTEST_IDLE_MS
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
                SshConnectionManager.recordActivity(node)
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
        if (SshInteractiveShellController.monotonicNowMs() - slot.lastShellWriteMs < 500L) return SHORTEST_IDLE_MS
        val longest = SshInteractiveShellController.computeIdlePollCeilingMs(SshEngine.isAppInForeground)
        return if (current < longest) (current * 2).coerceAtMost(longest) else current
    }

    private fun sendTypedInput(output: OutputStream): Boolean {
        var hasWritten = false
        while (true) {
            val bytes = slot.shellWriteQueue.poll() ?: break
            try {
                output.write(bytes)
                hasWritten = true
            } catch (e: Exception) {
                throw InputLostException("write_io_error(${e.javaClass.simpleName})", e)
            }
        }
        if (hasWritten) {
            try {
                output.flush()
                SshConnectionManager.recordActivity(node)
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
        val nowMs = SshInteractiveShellController.monotonicNowMs()
        val received = SshSessionPolicyHelper.receivedBytes(shell.session)
        when (shell.pulse.look(nowMs, received ?: 0L)) {
            ServerPulse.State.ANSWERED -> isAlive(shell)
            ServerPulse.State.LOST -> return isLost(shell, shell.questionReason)
            else -> Unit
        }

        val isNetworkNew = slot.networkChangePending.getAndSet(false)
        val isBackInFront = slot.foregroundHeartbeatPending.getAndSet(false)
        val isDue = SshEngine.isAppInForeground && nowMs - shell.lastHeartbeatMs >= SshEngine.PTY_HEARTBEAT_INTERVAL_MS
        if (!isNetworkNew && !isBackInFront && !isDue) return null
        shell.lastHeartbeatMs = nowMs
        if (isNetworkNew) {
            val hosts = SshEngine.candidateHostsForNode(node)
            val host = shell.endpoint.substringBeforeLast(":")
            if (host.isNotEmpty() && hosts.isNotEmpty() && host !in hosts) return isLost(shell, "network_route_changed(${slot.lastNetworkChangeDesc})")
        }
        shell.questionReason = if (isNetworkNew) "transport_handoff(${slot.lastNetworkChangeDesc})" else HEARTBEAT_TIMEOUT
        if (!shell.session.isConnected || !SshSessionPolicyHelper.takesKeepAlive(shell.session)) return isLost(shell, shell.questionReason)
        if (received == null) isAlive(shell) else shell.pulse.asked(nowMs, received)
        return null
    }

    private fun isAlive(shell: OpenShell) {
        SshConnectionManager.recordActivity(node)
        SshConnectionManager.log("PTY_HEARTBEAT", "host=${node.hostname} endpoint=${shell.endpoint} status=ok")
    }

    private fun isLost(shell: OpenShell, reason: String): String {
        SshConnectionManager.log("PTY_HEARTBEAT", "host=${node.hostname} endpoint=${shell.endpoint} status=failed reason=$reason")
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

        fun isDue(): Boolean = text.isNotEmpty() && (isFull || SshInteractiveShellController.monotonicNowMs() - lastFlushMs >= INTERVAL_MS)

        fun flush() {
            lastFlushMs = SshInteractiveShellController.monotonicNowMs()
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
