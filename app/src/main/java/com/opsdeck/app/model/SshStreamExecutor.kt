package com.opsdeck.app.model

import android.content.Context
import com.jcraft.jsch.ChannelExec
import com.jcraft.jsch.Session
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Primary JSch `"exec"` runner extracted from [SshEngine] using blocking `Dispatchers.IO` stream reads
 * instead of `InputStream.available()` busy-polling loops.
 */
internal object SshStreamExecutor {
    /**
     * Reading holds a thread until the command ends. These threads come on top of the ones of [Dispatchers.IO], so many
     * servers at once cannot leave the rest of the app without any.
     */
    private val readers = Dispatchers.IO.limitedParallelism(64)

    internal const val MAX_EXEC_OUTPUT_CHARS = 2 * 1024 * 1024
    internal const val MAX_STREAM_LINE_CHARS = 8192

    /**
     * Runs [block] and, if the calling coroutine is cancelled (or times out) before [block] finishes, invokes
     * [onCancel] right away so blocking JSch reads can be unblocked (close streams / disconnect the channel).
     *
     * `Job.invokeOnCompletion` is not enough: it only fires once the job COMPLETES, which a job stuck in a blocking
     * `read()` never does. A watchdog child is cancelled as soon as the scope is, so its `finally` runs immediately.
     * On normal completion [onCancel] is NOT invoked; the caller's own `finally` keeps sole ownership of cleanup.
     */
    internal suspend fun <T> runWithCancelCleanup(
        onCancel: () -> Unit,
        block: suspend CoroutineScope.() -> T
    ): T = coroutineScope {
        val finished = AtomicBoolean(false)
        // Not on the I/O threads: when all of them wait in a read, this is what ends the read
        val watchdog = launch(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) {
            try {
                awaitCancellation()
            } finally {
                if (!finished.get()) {
                    runCatching { onCancel() }.onFailure { SafeLog.w("SshStreamExecutor", "cancelCleanup", it) }
                }
            }
        }
        val result = try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // A read failing because the watchdog closed its stream is a cancellation, not an I/O error to report
            if (!isActive) throw CancellationException("Cancelled during blocking SSH I/O").apply { initCause(e) }
            // Genuine failure while still active: the caller owns cleanup (it may e.g. reuse the channel for a
            // fallback), so the watchdog must not disconnect anything
            finished.set(true)
            throw e
        }
        finished.set(true)
        watchdog.cancel()
        result
    }

    internal fun readStreamBounded(
        stream: InputStream,
        maxChars: Int = MAX_EXEC_OUTPUT_CHARS,
        isActiveCheck: () -> Boolean = { true },
        onActivity: () -> Unit = {}
    ): String {
        val sb = StringBuilder()
        val decoder = SshEngine.StreamingUtf8Decoder()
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

    private fun readStreamToUtf8(
        stream: InputStream,
        node: FleetNode,
        scope: CoroutineScope
    ): String = readStreamBounded(
        stream = stream,
        maxChars = MAX_EXEC_OUTPUT_CHARS,
        isActiveCheck = { scope.isActive },
        onActivity = { SshConnectionManager.recordActivity(node) }
    )

    suspend fun executeCommandTyped(
        node: FleetNode,
        command: String,
        timeoutMs: Long = SshEngine.STRICT_TIMEOUT_MS.toLong(),
        context: Context? = null,
        idempotent: Boolean = false,
        trim: Boolean = true
    ): SshCommandResult = withContext(Dispatchers.IO) {
        var deadSession: Session? = null
        for (attempt in 0..1) {
            val session = try {
                SshEngine.getSession(node, context, replacing = deadSession)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                return@withContext SshCommandResult(
                    exitCode = -1,
                    stdout = "",
                    stderr = "",
                    error = "ERROR: ${e.localizedMessage ?: "SSH login failed"}"
                )
            }

            var shouldRetryDeadSession = false
            val commandResult = withTimeoutOrNull(timeoutMs) {
                var channel: ChannelExec? = null
                var inStream: InputStream? = null
                var errStream: InputStream? = null
                var channelConnected = false
                SshConnectionManager.acquireChannel(node)
                try {
                    SshConnectionManager.log("SSH_COMMAND", "${node.hostname}: ${CommandLogFingerprint.of(command)}")
                    channel = session.openChannel("exec") as ChannelExec
                    channel.setCommand("export PATH=\$PATH:/usr/local/bin:/usr/sbin:/sbin; $command")
                    channel.inputStream = null
                    val inS = channel.inputStream
                    val errS = channel.errStream
                    inStream = inS
                    errStream = errS
                    val connectTimeout = minOf(SshConnectionManager.channelOpenTimeoutMs(node), timeoutMs).toInt().coerceAtLeast(100)
                    val openStartedNanos = System.nanoTime()
                    channel.connect(connectTimeout)
                    channelConnected = true
                    SshEngine.recordChannelRoundTrip(
                        node,
                        kotlin.math.round((System.nanoTime() - openStartedNanos) / 1_000_000.0).toLong().coerceAtLeast(1L)
                    )
                    SshConnectionManager.recordActivity(node)

                    val activeChannel: ChannelExec = channel
                    val (rawStdout, rawStderr) = runWithCancelCleanup(
                        onCancel = {
                            // Timeout/cancel: unblock the blocked reads so withTimeoutOrNull can actually return
                            runCatching { inS.close() }
                            runCatching { errS.close() }
                            SshEngine.ioCleanupScope.launch {
                                runCatching { activeChannel.disconnect() }
                            }
                        }
                    ) {
                        val outDeferred = async(readers) { readStreamToUtf8(inS, node, this) }
                        val errDeferred = async(readers) { readStreamToUtf8(errS, node, this) }
                        outDeferred.await() to errDeferred.await()
                    }
                    // Allow JSch Session thread to deliver SSH_MSG_CHANNEL_REQUEST "exit-status" after EOF
                    var settledMs = 0
                    while (!channel.isClosed && settledMs < 1_000 && isActive) {
                        delay(5)
                        settledMs += 5
                    }
                    SshConnectionManager.recordActivity(node)
                    val stdout = if (trim) rawStdout.trim() else rawStdout
                    val stderr = if (trim) rawStderr.trim() else rawStderr
                    val exitCode = channel.exitStatus
                    SshCommandResult(
                        exitCode = exitCode,
                        stdout = stdout,
                        stderr = stderr,
                        error = null
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (attempt == 0 && (!channelConnected || idempotent) && (!session.isConnected || SshEngine.isDeadSessionError(e))) {
                        shouldRetryDeadSession = true
                        null
                    } else {
                        SshCommandResult(
                            exitCode = -1,
                            stdout = "",
                            stderr = "",
                            error = "ERROR: ${e.localizedMessage ?: "SSH command failed"}"
                        )
                    }
                } finally {
                    SshConnectionManager.releaseChannel(node)
                    try { inStream?.close() } catch (e: Exception) { SafeLog.w("SshEngine", "catch", e) }
                    try { errStream?.close() } catch (e: Exception) { SafeLog.w("SshEngine", "catch", e) }
                    try { channel?.disconnect() } catch (e: Exception) { SafeLog.w("SshEngine", "catch", e) }
                }
            }

            if (shouldRetryDeadSession) {
                SshConnectionManager.log("SSH_RETRY", "${SshConnectionManager.keyFor(node)} command once after dead session")
                deadSession = session
                continue
            }

            if (commandResult == null) {
                return@withContext SshCommandResult(
                    exitCode = -1,
                    stdout = "",
                    stderr = "",
                    error = "ERROR: Command timed out after ${timeoutMs}ms"
                )
            }

            return@withContext commandResult
        }
        SshCommandResult(
            exitCode = -1,
            stdout = "",
            stderr = "",
            error = "ERROR: SSH command failed after reconnect retry"
        )
    }

    suspend fun streamCommandOutput(
        node: FleetNode,
        command: String,
        context: Context? = null,
        onLine: (String) -> Unit
    ) = withContext(Dispatchers.IO) {
        try {
            SshEngine.withSessionRetry(node, context) { session ->
                SshConnectionManager.acquireChannel(node)
                var channel: ChannelExec? = null
                var inStream: InputStream? = null
                var errStream: InputStream? = null
                try {
                    val execChannel = (session.openChannel("exec") as ChannelExec).also { ch ->
                        ch.setPty(true)
                        ch.setCommand("export PATH=\$PATH:/usr/local/bin:/usr/sbin:/sbin; $command")
                    }
                    channel = execChannel
                    val inS = execChannel.inputStream
                    val errS = execChannel.errStream
                    inStream = inS
                    errStream = errS
                    execChannel.connect(SshConnectionManager.channelOpenTimeoutMs(node).toInt())
                    runWithCancelCleanup(
                        onCancel = {
                            // Closing a quiet log stream must not leave reads blocked and the channel leaked
                            runCatching { inS.close() }
                            runCatching { errS.close() }
                            SshEngine.ioCleanupScope.launch {
                                runCatching { execChannel.disconnect() }
                            }
                        }
                    ) {
                        val outJob = async(readers) {
                            val buf = ByteArray(4096)
                            val decoder = SshEngine.StreamingUtf8Decoder()
                            var remainder = ""
                            while (isActive) {
                                val n = try { inS.read(buf, 0, buf.size) } catch (_: IOException) { -1 }
                                if (n < 0) break
                                if (n > 0) {
                                    SshConnectionManager.recordActivity(node)
                                    val chunk = remainder + decoder.decode(buf, 0, n)
                                    val lines = chunk.split("\n")
                                    if (lines.size > 1) {
                                        val readyLines = lines.subList(0, lines.size - 1).map { it.trimEnd('\r') }
                                        withContext(Dispatchers.Main) {
                                            readyLines.forEach { clean -> onLine(clean) }
                                        }
                                        remainder = lines.last()
                                    } else if (chunk.length >= MAX_STREAM_LINE_CHARS) {
                                        val flushed = chunk.take(MAX_STREAM_LINE_CHARS).trimEnd('\r')
                                        withContext(Dispatchers.Main) { onLine(flushed) }
                                        remainder = chunk.substring(MAX_STREAM_LINE_CHARS)
                                    } else {
                                        remainder = chunk
                                    }
                                }
                            }
                            val tail = remainder + decoder.flush()
                            if (tail.isNotBlank()) {
                                val cleanTail = tail.trimEnd('\r', '\n')
                                if (cleanTail.isNotBlank()) {
                                    withContext(Dispatchers.Main) { onLine(cleanTail) }
                                }
                            }
                        }
                        val errJob = async(readers) {
                            val buf = ByteArray(4096)
                            val decoder = SshEngine.StreamingUtf8Decoder()
                            var remainder = ""
                            while (isActive) {
                                val n = try { errS.read(buf, 0, buf.size) } catch (_: IOException) { -1 }
                                if (n < 0) break
                                if (n > 0) {
                                    SshConnectionManager.recordActivity(node)
                                    val chunk = remainder + decoder.decode(buf, 0, n)
                                    val lines = chunk.split("\n")
                                    if (lines.size > 1) {
                                        val ready = lines.subList(0, lines.size - 1).map { it.trimEnd('\r') }.filter { it.isNotBlank() }
                                        if (ready.isNotEmpty()) {
                                            withContext(Dispatchers.Main) {
                                                ready.forEach { clean -> onLine("[STDERR] $clean") }
                                            }
                                        }
                                        remainder = lines.last()
                                    } else if (chunk.length >= MAX_STREAM_LINE_CHARS) {
                                        val flushed = chunk.take(MAX_STREAM_LINE_CHARS).trim()
                                        if (flushed.isNotEmpty()) {
                                            withContext(Dispatchers.Main) { onLine("[STDERR] $flushed") }
                                        }
                                        remainder = chunk.substring(MAX_STREAM_LINE_CHARS)
                                    } else {
                                        remainder = chunk
                                    }
                                }
                            }
                            val tail = (remainder + decoder.flush()).trim()
                            if (tail.isNotEmpty()) {
                                withContext(Dispatchers.Main) { onLine("[STDERR] $tail") }
                            }
                        }
                        outJob.await()
                        errJob.await()
                    }
                } finally {
                    SshConnectionManager.releaseChannel(node)
                    try { inStream?.close() } catch (e: Exception) { SafeLog.w("SshEngine", "catch", e) }
                    try { errStream?.close() } catch (e: Exception) { SafeLog.w("SshEngine", "catch", e) }
                    try { channel?.disconnect() } catch (e: Exception) { SafeLog.w("SshEngine", "catch", e) }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            withContext(Dispatchers.Main) {
                onLine("[STREAM ERROR: ${e.localizedMessage ?: "Disconnected"}]")
            }
        }
    }
}
