package com.opsdeck.app.model

import android.content.Context
import com.jcraft.jsch.ChannelExec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicLong

/**
 * Single-responsibility SSH throughput benchmark prober extracted from [SshEngine].
 */
object SshBandwidthProber {

    private val UPLOAD_ZERO_CHUNK = ByteArray(32 * 1024)

    suspend fun measureDownload(
        node: FleetNode,
        targetBytes: Long,
        timeoutMs: Long = 30_000L,
        context: Context? = null,
        onProgress: (Float) -> Unit = {}
    ): Double = withContext(Dispatchers.IO) {
        SshEngine.withSessionRetry(node, context) { session ->
            SshConnectionManager.acquireChannel(node)
            val channel = try {
                session.openChannel("exec") as ChannelExec
            } catch (e: Throwable) {
                SshConnectionManager.releaseChannel(node)
                throw e
            }
            try {
                val expectedBytes = targetBytes.coerceAtLeast(1L)
                val (blockSize, blockCount) = if (expectedBytes >= 1_000_000L) {
                    1_000_000L to ((expectedBytes + 999_999L) / 1_000_000L).coerceAtLeast(1L)
                } else {
                    val bs = 65_536L
                    bs to ((expectedBytes + bs - 1L) / bs).coerceAtLeast(1L)
                }
                channel.setCommand("dd if=/dev/zero bs=$blockSize count=$blockCount 2>/dev/null")
                channel.inputStream = null
                val received = AtomicLong()
                channel.setOutputStream(object : OutputStream() {
                    override fun write(value: Int) { received.incrementAndGet() }
                    override fun write(bytes: ByteArray, offset: Int, length: Int) {
                        received.addAndGet(length.toLong())
                    }
                })

                channel.connect(SshEngine.CONNECT_TIMEOUT_MS)
                val started = System.nanoTime()
                var lastProgress = started
                var lastBytes = 0L
                val deadlineNanos = started + (timeoutMs * 1_000_000L)

                while (isActive && !channel.isClosed && System.nanoTime() < deadlineNanos) {
                    val bytesRead = received.get()
                    val now = System.nanoTime()
                    if (now - lastProgress >= 500_000_000L) {
                        SshConnectionManager.recordActivity(node)
                        val deltaBytes = bytesRead - lastBytes
                        val deltaNanos = now - lastProgress
                        if (deltaNanos > 0) {
                            val mbps = (deltaBytes * 8_000.0) / deltaNanos
                            withContext(Dispatchers.Main) { onProgress(mbps.toFloat()) }
                        }
                        lastProgress = now
                        lastBytes = bytesRead
                    }
                    if (bytesRead >= expectedBytes) break
                    delay(25)
                }

                if (received.get() < expectedBytes) {
                    delay(20)
                }
                coroutineContext.ensureActive()
                val totalNanos = (System.nanoTime() - started).coerceAtLeast(1L)
                val bytesRead = received.get()
                if (channel.isClosed && bytesRead < expectedBytes) {
                    error("Incomplete SSH download: received $bytesRead of $expectedBytes bytes")
                }
                check(bytesRead > 0) {
                    "SSH download failed: 0 bytes received"
                }
                val mbps = (bytesRead * 8_000.0) / totalNanos
                withContext(Dispatchers.Main) { onProgress(mbps.toFloat()) }
                mbps
            } finally {
                try { channel.disconnect() } catch (e: Exception) { SafeLog.w("SshBandwidthProber", "dlDisconnect", e) }
                SshConnectionManager.releaseChannel(node)
            }
        }
    }

    suspend fun measureUpload(
        node: FleetNode,
        targetBytes: Long,
        timeoutMs: Long = 30_000L,
        context: Context? = null,
        onProgress: (Float) -> Unit = {}
    ): Double = withContext(Dispatchers.IO) {
        SshEngine.withSessionRetry(node, context) { session ->
            SshConnectionManager.acquireChannel(node)
            val channel = try {
                session.openChannel("exec") as ChannelExec
            } catch (e: Throwable) {
                SshConnectionManager.releaseChannel(node)
                throw e
            }
            try {
                channel.setCommand("cat > /dev/null")
                val outputStream = channel.outputStream
                channel.connect(SshEngine.CONNECT_TIMEOUT_MS)

                val chunk = UPLOAD_ZERO_CHUNK
                var bytesWritten = 0L
                val started = System.nanoTime()
                var lastProgress = started
                var lastBytes = 0L
                val deadlineNanos = started + (timeoutMs * 1_000_000L)

                while (isActive && !channel.isClosed && System.nanoTime() < deadlineNanos && bytesWritten < targetBytes) {
                    coroutineContext.ensureActive()
                    val toWrite = minOf(chunk.size.toLong(), targetBytes - bytesWritten).toInt()
                    outputStream.write(chunk, 0, toWrite)
                    outputStream.flush()
                    bytesWritten += toWrite

                    val now = System.nanoTime()
                    if (now - lastProgress >= 500_000_000L) {
                        SshConnectionManager.recordActivity(node)
                        val deltaBytes = bytesWritten - lastBytes
                        val deltaNanos = now - lastProgress
                        if (deltaNanos > 0) {
                            val mbps = (deltaBytes * 8_000.0) / deltaNanos
                            withContext(Dispatchers.Main) { onProgress(mbps.toFloat()) }
                        }
                        lastProgress = now
                        lastBytes = bytesWritten
                    }
                }
                try { outputStream.close() } catch (e: Exception) { SafeLog.w("SshBandwidthProber", "ulClose", e) }
                // Wait briefly for remote cat to drain EOF and close channel so socket buffers aren't counted as delivered
                while (isActive && !channel.isClosed && System.nanoTime() < deadlineNanos) {
                    delay(15)
                }

                coroutineContext.ensureActive()
                val totalNanos = (System.nanoTime() - started).coerceAtLeast(1L)
                if (channel.isClosed && bytesWritten < targetBytes) {
                    error("Incomplete SSH upload: sent $bytesWritten of $targetBytes bytes")
                }
                check(bytesWritten > 0) {
                    "SSH upload failed: 0 bytes sent"
                }
                val mbps = (bytesWritten * 8_000.0) / totalNanos
                withContext(Dispatchers.Main) { onProgress(mbps.toFloat()) }
                mbps
            } finally {
                try { channel.disconnect() } catch (e: Exception) { SafeLog.w("SshBandwidthProber", "ulDisconnect", e) }
                SshConnectionManager.releaseChannel(node)
            }
        }
    }
}
