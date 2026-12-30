package com.opsdeck.app.model

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

/** Bytes so far, and the size of the whole file or [UNKNOWN_SIZE]. */
typealias TransferProgress = (bytes: Long, total: Long) -> Unit

const val UNKNOWN_SIZE = -1L

/** A file on the phone. [open] is called again for each try, because an upload always starts at the beginning. */
class UploadSource(val name: String, val sizeBytes: Long = UNKNOWN_SIZE, val open: () -> InputStream)

/** Size and time of a remote file. When both are the same after a break, the bytes received before are still good. */
data class RemoteVersion(val sizeBytes: Long, val modifiedSeconds: Int)

/** A download that may go on after a break: [file] holds the first bytes of the remote file as it was at [version]. */
class PartialDownload(val file: File) {
    @Volatile
    var version: RemoteVersion? = null
}

/** The reason is written for the user. Trying again without a change would give the same result. */
class TransferException(message: String, cause: Throwable? = null) : IllegalStateException(message, cause)

/** The connection ended or stood still in the middle, so it is worth another try. */
class TransferCutException(message: String, cause: Throwable? = null) : IllegalStateException(message, cause)

/** There was no connection to begin with. */
class TransferConnectException(message: String, cause: Throwable? = null) : IllegalStateException(message, cause)

const val PIECE_BYTES = 32 * 1024

class NoDataException(limitMs: Long) : IOException("No data for ${limitMs / 1000} seconds.")

class ConnectionLostException(cause: Throwable? = null) : IOException("The connection was lost.", cause)

/** Remembers when the last data moved. */
class DataWatch {
    private val lastData = AtomicLong(System.nanoTime())

    val quietMs: Long get() = (System.nanoTime() - lastData.get()) / 1_000_000L

    fun onData() = lastData.set(System.nanoTime())

    /** All of it was given to the connection, but some MB can still be on the way and nothing shows how they move. */
    fun onLastPiece() = lastData.set(System.nanoTime() + LAST_PIECE_NANOS)
}

private const val LAST_PIECE_NANOS = 240_000_000_000L

/** Ends [block] when it does not report data for [limitMs]. The channel is closed then, which ends a waiting read or write. */
suspend fun <T> withDataWatch(limitMs: Long, block: suspend (DataWatch) -> T): T = coroutineScope {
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

/** Copies piece by piece from [start] on, tells [onProgress] after each one and stops at a cancel. */
suspend fun copyPieces(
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
inline fun <T> onPhone(verb: String, action: () -> T): T = try {
    action()
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    throw TransferException("Couldn't $verb the file on this phone: ${e.localizedMessage ?: e.javaClass.simpleName}", e)
}
