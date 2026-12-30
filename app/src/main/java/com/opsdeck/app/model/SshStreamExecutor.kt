package com.opsdeck.app.model

import java.io.IOException
import java.io.InputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Runs commands on the servers of an [SshPool]: with one answer at the end, or line by line while they run. */
internal class SshStreamExecutor(private val ssh: SshPool) {
    /**
     * Reading holds a thread until the command ends. These threads come on top of the ones of [Dispatchers.IO], so many
     * servers at once cannot leave the rest of the app without any.
     */
    private val readers = Dispatchers.IO.limitedParallelism(64)

    /**
     * Never throws for a server that does not answer or a command that fails; the result says which. When the connection
     * is lost, an [idempotent] command runs a second time, any other only if it had not started.
     */
    suspend fun run(
        node: FleetNode,
        command: String,
        timeoutMs: Long = SshPool.STRICT_TIMEOUT_MS.toLong(),
        idempotent: Boolean = false,
        trim: Boolean = true
    ): SshResult {
        var unnamedFailure = "SSH login failed"
        return try {
            ssh.use<SshResult>(
                node = node,
                limitMs = timeoutMs,
                onLimit = { SshResult.TimedOut("Command timed out after ${timeoutMs}ms") },
                repeat = if (idempotent) SshRepeat.ALWAYS else SshRepeat.BEFORE_START
            ) { lease ->
                unnamedFailure = "SSH command failed"
                runOn(lease, command, timeoutMs, trim)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            e.asSshFailure(unnamedFailure)
        }
    }

    private suspend fun runOn(lease: SshLease, command: String, timeoutMs: Long, trim: Boolean): SshResult = coroutineScope {
        ssh.log("SSH_COMMAND", "${lease.node.hostname}: ${CommandLogFingerprint.of(command)}")
        val channel = lease.openExec(PATH_PREFIX + command)
        channel.inputStream = null
        val output = lease.closeAtEnd(channel.inputStream)
        val errors = lease.closeAtEnd(channel.errStream)
        val openStartedNanos = System.nanoTime()
        lease.connect(channel, minOf(lease.openTimeoutMs.toLong(), timeoutMs).toInt().coerceAtLeast(100))
        ssh.roundTrips.record(lease.node, Math.round((System.nanoTime() - openStartedNanos) / 1_000_000.0).coerceAtLeast(1L))

        val allOutput = async(readers) { readStreamBounded(output, isActiveCheck = { isActive }, onActivity = lease::sawTraffic) }
        val allErrors = async(readers) { readStreamBounded(errors, isActiveCheck = { isActive }, onActivity = lease::sawTraffic) }
        val stdout = allOutput.await()
        val stderr = allErrors.await()
        // The exit status comes after the end of the output
        var settledMs = 0
        while (!channel.isClosed && settledMs < 1_000) {
            delay(5)
            settledMs += 5
        }
        SshResult.Output(if (trim) stdout.trim() else stdout, if (trim) stderr.trim() else stderr, channel.exitStatus)
    }

    /** Gives each line to [onLine] on the main thread until the command ends or the caller is cancelled. */
    suspend fun stream(node: FleetNode, command: String, onLine: (String) -> Unit) {
        try {
            ssh.use(node, repeat = SshRepeat.ALWAYS) { lease ->
                val channel = lease.openExec(PATH_PREFIX + command)
                channel.setPty(true)
                val output = lease.closeAtEnd(channel.inputStream)
                val errors = lease.closeAtEnd(channel.errStream)
                lease.connect(channel, SshLease.BUSY_OPEN_MS)
                coroutineScope {
                    launch(readers) { passLines(output, lease, isError = false, onLine) }
                    launch(readers) { passLines(errors, lease, isError = true, onLine) }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            withContext(Dispatchers.Main) { onLine("[STREAM ERROR: ${e.localizedMessage ?: "Disconnected"}]") }
        }
    }

    private suspend fun passLines(input: InputStream, lease: SshLease, isError: Boolean, onLine: (String) -> Unit) {
        val buffer = ByteArray(4096)
        val decoder = StreamingUtf8Decoder()
        var rest = ""
        while (currentCoroutineContext().isActive) {
            val count = try { input.read(buffer, 0, buffer.size) } catch (_: IOException) { -1 }
            if (count < 0) break
            if (count == 0) continue
            lease.sawTraffic()
            val text = rest + decoder.decode(buffer, 0, count)
            val lines = text.split("\n")
            if (lines.size > 1) {
                pass(lines.dropLast(1).map { it.trimEnd('\r') }, isError, onLine)
                rest = lines.last()
            } else if (text.length >= MAX_STREAM_LINE_CHARS) {
                val part = text.take(MAX_STREAM_LINE_CHARS)
                pass(listOf(if (isError) part.trim() else part.trimEnd('\r')), isError, onLine)
                rest = text.substring(MAX_STREAM_LINE_CHARS)
            } else {
                rest = text
            }
        }
        val tail = rest + decoder.flush()
        if (tail.isNotBlank()) pass(listOf(if (isError) tail.trim() else tail.trimEnd('\r', '\n')), isError, onLine)
    }

    private suspend fun pass(lines: List<String>, isError: Boolean, onLine: (String) -> Unit) {
        val shown = if (isError) lines.filter { it.isNotBlank() }.map { "[STDERR] $it" } else lines
        if (shown.isNotEmpty()) withContext(Dispatchers.Main) { shown.forEach(onLine) }
    }

    companion object {
        private const val PATH_PREFIX = "export PATH=\$PATH:/usr/local/bin:/usr/sbin:/sbin; "
        internal const val MAX_EXEC_OUTPUT_CHARS = 2 * 1024 * 1024
        internal const val MAX_STREAM_LINE_CHARS = 8192

        internal fun readStreamBounded(
            stream: InputStream,
            maxChars: Int = MAX_EXEC_OUTPUT_CHARS,
            isActiveCheck: () -> Boolean = { true },
            onActivity: () -> Unit = {}
        ): String {
            val sb = StringBuilder()
            val decoder = StreamingUtf8Decoder()
            val buf = ByteArray(4096)
            var truncated = false
            try {
                while (isActiveCheck()) {
                    val n = stream.read(buf, 0, buf.size)
                    if (n < 0) break
                    if (n > 0) {
                        onActivity()
                        // Read on to the end: JSch would otherwise wait for room and hold up every channel of the session
                        if (truncated) continue
                        val decoded = decoder.decode(buf, 0, n)
                        val remaining = maxChars - sb.length
                        if (remaining > 0) {
                            if (decoded.length <= remaining) {
                                sb.append(decoded)
                            } else {
                                sb.append(decoded, 0, remaining)
                                truncated = true
                            }
                        } else {
                            truncated = true
                        }
                    }
                }
            } catch (e: IOException) {
                if (isActiveCheck()) {
                    // Pipe closure on timeout/channel disconnect is expected; avoid swallowing while active only if closed
                    SafeLog.w("SshStreamExecutor", "readStreamToUtf8", e)
                }
            }
            if (!truncated) {
                val tail = decoder.flush()
                val remaining = maxChars - sb.length
                if (remaining > 0 && tail.isNotEmpty()) {
                    sb.append(tail, 0, minOf(tail.length, remaining))
                }
            } else {
                sb.append("\n[Output truncated]")
            }
            return sb.toString()
        }
    }
}
