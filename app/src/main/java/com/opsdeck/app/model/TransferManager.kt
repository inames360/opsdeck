package com.opsdeck.app.model

import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class TransferDirection { UPLOAD, DOWNLOAD }

enum class TransferState { WAITING, RUNNING, DONE, FAILED, CANCELLED }

data class Transfer(
    val id: Long,
    val node: FleetNode,
    val name: String,
    val remotePath: String,
    val direction: TransferDirection,
    val bytes: Long = 0L,
    /** [UNKNOWN_SIZE] while nobody knows. */
    val total: Long = UNKNOWN_SIZE,
    val state: TransferState = TransferState.WAITING,
    /** Why it failed, or why a running one starts again. */
    val reason: String? = null,
    /** Where a download is on the phone. Complete only when the state is DONE. */
    val file: File? = null
) {
    val isActive: Boolean get() = state == TransferState.WAITING || state == TransferState.RUNNING
}

/**
 * Owns every upload and download, independent of any screen: they go on when the sheet or the page closes, and when the
 * user leaves the app, for as long as Android keeps the process. A foreground service that asks Android to keep it only
 * has to watch [transfers] and run while one of them is active.
 */
class TransferManager(
    private val gateway: TransferGateway,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    /** The waits before each new try after a cut connection. Longer than the pause of the app after one failed login. */
    private val retryDelaysMs: List<Long> = listOf(3_000L, 10_000L)
) {
    private sealed interface Work {
        class Upload(val source: UploadSource, val uploadId: String) : Work
        class Download(val part: PartialDownload, val file: File) : Work
    }

    private val lock = Any()
    private var lastId = 0L
    private val works = HashMap<Long, Work>()

    private class Running(val host: String, val job: Job)

    /** Also those that were cancelled and still clean up. They use the connection until they end. */
    private val running = HashMap<Long, Running>()

    private val _transfers = MutableStateFlow<List<Transfer>>(emptyList())

    /** In the order they were added. */
    val transfers: StateFlow<List<Transfer>> = _transfers.asStateFlow()

    private val ended = Channel<Transfer>(capacity = 16, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** Each transfer that is done or has failed, once. They wait here while no screen listens. For one listener. */
    val endings: Flow<Transfer> = ended.receiveAsFlow()

    fun upload(node: FleetNode, remotePath: String, source: UploadSource): Long =
        add(Work.Upload(source, java.util.UUID.randomUUID().toString().take(8))) { id ->
            Transfer(id, node, source.name, remotePath, TransferDirection.UPLOAD, total = source.sizeBytes)
        }

    /** [file] appears when all of it has arrived. */
    fun download(node: FleetNode, remotePath: String, name: String, file: File, sizeBytes: Long = UNKNOWN_SIZE): Long =
        add(Work.Download(PartialDownload(File("${file.path}.part")), file)) { id ->
            Transfer(id, node, name, remotePath, TransferDirection.DOWNLOAD, total = sizeBytes, file = file)
        }

    fun cancel(id: Long) {
        val (job, work) = synchronized(lock) {
            if (_transfers.value.none { it.id == id && it.isActive }) return
            change(id) { it.copy(state = TransferState.CANCELLED, reason = null) }
            running[id]?.job to works[id]
        }
        if (job != null) job.cancel() else dropPart(id, work)
    }

    /** Only for a failed one. A download goes on with the bytes it has, an upload starts again. */
    fun retry(id: Long) {
        synchronized(lock) {
            change(id) { if (it.state == TransferState.FAILED) it.copy(state = TransferState.WAITING, reason = null) else it }
        }
        startWaiting()
    }

    /** Takes one that ended off the list. The downloaded file stays. */
    fun clear(id: Long) = clearWhere { it.id == id }

    /** All that ended, except downloads that are done: the user can still save or share those. */
    fun clearFinished() = clearWhere { it.direction == TransferDirection.UPLOAD || it.state != TransferState.DONE }

    /** Files on the phone that a download in the list has or will have. */
    fun filesInUse(): Set<File> = synchronized(lock) {
        works.values.filterIsInstance<Work.Download>().flatMap { listOf(it.file, it.part.file) }.toSet()
    }

    private fun clearWhere(isMeant: (Transfer) -> Boolean) {
        val gone = synchronized(lock) {
            val cleared = _transfers.value.filter { !it.isActive && isMeant(it) }.map { it.id }
            _transfers.update { list -> list.filterNot { it.id in cleared } }
            // The job of a cancelled one still needs its work, and removes it at the end
            cleared.filter { it !in running }.map { it to works.remove(it) }
        }
        gone.forEach { (id, work) -> dropPart(id, work) }
    }

    private fun add(work: Work, create: (Long) -> Transfer): Long {
        val id = synchronized(lock) {
            val next = ++lastId
            works[next] = work
            _transfers.update { it + create(next) }
            next
        }
        startWaiting()
        return id
    }

    private fun startWaiting() {
        val ready = synchronized(lock) {
            _transfers.value.filter { it.state == TransferState.WAITING && it.id !in running }.mapNotNull { next ->
                val host = next.node.hostname.lowercase()
                val work = works[next.id]
                if (work == null || running.size >= MAX_RUNNING || running.values.count { it.host == host } >= MAX_RUNNING_PER_SERVER) return@mapNotNull null
                val job = scope.launch(start = CoroutineStart.LAZY) { run(next, work) }
                running[next.id] = Running(host, job)
                change(next.id) { it.copy(state = TransferState.RUNNING) }
                next.id to job
            }
        }
        // Outside the lock, because a job may start and end right here
        ready.forEach { (id, job) ->
            job.invokeOnCompletion { onJobEnded(id) }
            job.start()
        }
    }

    private fun onJobEnded(id: Long) {
        val unused = synchronized(lock) {
            running.remove(id)
            val state = _transfers.value.find { it.id == id }?.state
            if (state == null || state == TransferState.CANCELLED) works.remove(id) else null
        }
        dropPart(id, unused)
        startWaiting()
    }

    private suspend fun run(transfer: Transfer, work: Work) {
        var tries = 0
        while (true) {
            try {
                val bytes = moveOnce(transfer, work)
                end(transfer.id) { it.copy(state = TransferState.DONE, bytes = bytes, total = bytes, reason = null) }
                return
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                SafeLog.d("TransferManager", "try ${tries + 1}: ${e.javaClass.simpleName}")
                val reason = e.localizedMessage ?: e.javaClass.simpleName
                // Without a connection at the start the user has to look first. After a cut the next one may need a moment
                val isWorthATry = e is TransferCutException || (e is TransferConnectException && tries > 0)
                if (!isWorthATry || tries >= retryDelaysMs.size) {
                    end(transfer.id) { it.copy(state = TransferState.FAILED, reason = reason) }
                    return
                }
                change(transfer.id) { if (it.state == TransferState.RUNNING) it.copy(reason = "$reason Trying again.") else it }
                delay(retryDelaysMs[tries])
                tries++
            }
        }
    }

    private suspend fun moveOnce(transfer: Transfer, work: Work): Long {
        val progress = progressOf(transfer.id)
        return when (work) {
            is Work.Upload -> gateway.upload(transfer.node, transfer.remotePath, work.source, work.uploadId, progress)
            is Work.Download -> {
                val bytes = gateway.download(transfer.node, transfer.remotePath, work.part, progress)
                moveInPlace(work)
                bytes
            }
        }
    }

    private fun moveInPlace(work: Work.Download) {
        if (!work.part.file.renameTo(work.file)) {
            work.part.file.copyTo(work.file, overwrite = true)
            work.part.file.delete()
        }
    }

    /** The list changes at most ten times a second, not with each piece. */
    private fun progressOf(id: Long): TransferProgress {
        var shownAt: Long? = null
        return { bytes, total ->
            val now = System.nanoTime()
            val last = shownAt
            if (last == null || now - last >= PROGRESS_INTERVAL_NANOS || bytes == total) {
                shownAt = now
                change(id) { if (it.state == TransferState.RUNNING) it.copy(bytes = bytes, total = total, reason = null) else it }
            }
        }
    }

    /** Nothing happens when the user has cancelled it meanwhile. */
    private fun end(id: Long, result: (Transfer) -> Transfer) {
        val ending = synchronized(lock) {
            val current = _transfers.value.find { it.id == id && it.state == TransferState.RUNNING } ?: return
            result(current).also { next -> change(id) { next } }
        }
        ended.trySend(ending)
    }

    private fun change(id: Long, transform: (Transfer) -> Transfer) =
        _transfers.update { list -> list.map { if (it.id == id) transform(it) else it } }

    private fun dropPart(id: Long, work: Work?) {
        val part = (work as? Work.Download)?.part ?: return
        if (part.file.exists() && !part.file.delete()) SafeLog.d("TransferManager", "part of $id stays")
    }

    private companion object {
        const val MAX_RUNNING = 3
        const val MAX_RUNNING_PER_SERVER = 2
        const val PROGRESS_INTERVAL_NANOS = 100_000_000L
    }
}
