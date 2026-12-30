package com.opsdeck.app.model

import com.jcraft.jsch.ChannelSftp
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

internal const val PIECE_BYTES = 32 * 1024

internal class NoDataException(limitMs: Long) : IOException("No data for ${limitMs / 1000} seconds.")

internal class ConnectionLostException(cause: Throwable? = null) : IOException("The connection was lost.", cause)

/** Remembers when the last data moved. */
internal class DataWatch {
    private val lastData = AtomicLong(System.nanoTime())

    val quietMs: Long get() = (System.nanoTime() - lastData.get()) / 1_000_000L

    fun onData() = lastData.set(System.nanoTime())

    /** All of it was given to the connection, but some MB can still be on the way and nothing shows how they move. */
    fun onLastPiece() = lastData.set(System.nanoTime() + LAST_PIECE_NANOS)
}

private const val LAST_PIECE_NANOS = 240_000_000_000L

/** Ends [block] when it does not report data for [limitMs]. The channel is closed then, which ends a waiting read or write. */
internal suspend fun <T> withDataWatch(limitMs: Long, block: suspend (DataWatch) -> T): T = coroutineScope {
    val watch = DataWatch()
    val guard = launch(Dispatchers.Default) {
        while (true) {
            val quietMs = watch.quietMs
            if (quietMs >= limitMs) throw NoDataException(limitMs)
            delay(limitMs - quietMs)
        }
    }
    val result = block(watch)
    guard.cancel()
    result
}

/** JSch has many texts for a channel that closed in the middle. [action] starts with a connected one. */
internal inline fun <T> ChannelSftp.untilLost(action: () -> T): T = try {
    action()
} catch (e: CancellationException) {
    throw e
} catch (e: TransferException) {
    throw e
} catch (e: Exception) {
    throw if (isConnected) e else ConnectionLostException(e)
}

internal suspend fun pump(
    start: Long,
    total: Long,
    read: (ByteArray) -> Int,
    write: (ByteArray, Int) -> Unit,
    onProgress: TransferProgress
): Long {
    val buffer = ByteArray(PIECE_BYTES)
    var sum = start
    while (true) {
        currentCoroutineContext().ensureActive()
        val count = read(buffer)
        if (count < 0) break
        if (count == 0) continue
        write(buffer, count)
        sum += count
        onProgress(sum, total)
    }
    // A read ended by the cancel must not look like the end of the file
    currentCoroutineContext().ensureActive()
    return sum
}

/** A failure of the phone's own files is no reason to connect again. */
internal inline fun <T> onPhone(verb: String, action: () -> T): T = try {
    action()
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    throw TransferException("Couldn't $verb the file on this phone: ${e.localizedMessage ?: e.javaClass.simpleName}", e)
}
