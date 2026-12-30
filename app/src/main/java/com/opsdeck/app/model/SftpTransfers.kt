package com.opsdeck.app.model

import android.content.Context
import com.jcraft.jsch.Channel
import com.jcraft.jsch.ChannelExec
import com.jcraft.jsch.ChannelSftp
import com.jcraft.jsch.Session
import com.jcraft.jsch.SftpATTRS
import com.jcraft.jsch.SftpException
import java.io.ByteArrayOutputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Moves files between the phone and a server piece by piece, whatever their size. Each call is one try on the shared SSH
 * session; [TransferManager] decides about more. Cancelling closes only the channel of this transfer. There is no limit
 * for the whole time, only for the time without a single byte.
 *
 * An upload goes to a temporary file beside the target and is renamed at the end, so the target is always whole.
 */
internal object SftpTransfers {
    private const val NO_DATA_LIMIT_MS = 60_000L
    private const val PIECE_BYTES = 32 * 1024
    private const val CHANNEL_CONNECT_MS = 10_000
    private const val SHORT_COMMAND_MS = 10_000L
    private const val CLEANUP_MS = 5_000L

    /** Sessions that stood still but still look connected. The next try must not get them again. */
    private val stalledSessions = ConcurrentHashMap<String, Session>()

    private class NoDataException(limitMs: Long) : IOException("No data for ${limitMs / 1000} seconds.")

    private class ConnectionLostException(cause: Throwable? = null) : IOException("The connection was lost.", cause)

    suspend fun download(
        node: FleetNode,
        remotePath: String,
        target: PartialDownload,
        context: Context? = null,
        noDataLimitMs: Long = NO_DATA_LIMIT_MS,
        onProgress: TransferProgress = { _, _ -> }
    ): Long = withContext(Dispatchers.IO) {
        val path = checkedPath(remotePath)
        inSession(node, context) { session ->
            val channel = session.openChannel("sftp") as ChannelSftp
            try {
                withDataWatch(noDataLimitMs) { watch ->
                    channel.untilCancelled {
                        channel.connect(CHANNEL_CONNECT_MS)
                        channel.untilLost {
                            val found = channel.versionOf(path)
                            val have = bytesToKeep(target, found)
                            target.version = found
                            // Files such as those in /proc have no size but do have content
                            val total = found?.sizeBytes?.takeIf { it > 0L } ?: UNKNOWN_SIZE
                            onProgress(have, total)
                            val bytes = channel.get(SftpClient.literalPath(path), null, have).use { input ->
                                target.file.parentFile?.mkdirs()
                                onPhone("save") { FileOutputStream(target.file, have > 0L) }.use { output ->
                                    pump(have, total, input::read, { buffer, count -> onPhone("save") { output.write(buffer, 0, count) } }) { sum, all ->
                                        watch.onData()
                                        SshConnectionManager.recordActivity(node)
                                        onProgress(sum, all)
                                    }
                                }
                            }
                            if (bytes < total && !channel.isConnected) throw ConnectionLostException()
                            bytes
                        }
                    }
                }
            } finally {
                close(channel)
            }
        }
    }

    suspend fun upload(
        node: FleetNode,
        remotePath: String,
        source: UploadSource,
        uploadId: String,
        context: Context? = null,
        noDataLimitMs: Long = NO_DATA_LIMIT_MS,
        onProgress: TransferProgress = { _, _ -> }
    ): Long = withContext(Dispatchers.IO) {
        val job = Upload(node, checkedPath(remotePath), source, uploadId, context, noDataLimitMs, onProgress)
        inSession(node, context) { session ->
            when (val answer = job.bySftp(session)) {
                is SftpAnswer.Sent -> answer.bytes
                is SftpAnswer.NotPossible -> job.byShell(session, answer.reason)
            }
        }
    }

    /** Runs [command] with [payload] on its standard input. */
    suspend fun sendToCommand(node: FleetNode, session: Session, command: String, payload: ByteArray): SshCommandResult {
        val source = UploadSource("", payload.size.toLong()) { payload.inputStream() }
        return try {
            Upload(node, "", source, "", null, NO_DATA_LIMIT_MS) { _, _ -> }.sendToCommand(session, command)
            SshCommandResult(0, "", "")
        } catch (e: TransferException) {
            SshCommandResult(-1, "", "", e.message)
        }
    }

    private sealed interface SftpAnswer {
        class Sent(val bytes: Long) : SftpAnswer
        /** Nothing was sent. The shell may be able to do it with sudo. */
        class NotPossible(val reason: String) : SftpAnswer
    }

    private class Upload(
        val node: FleetNode,
        val path: String,
        val source: UploadSource,
        val uploadId: String,
        val context: Context?,
        val noDataLimitMs: Long,
        val onProgress: TransferProgress
    ) {
        val total: Long = if (source.sizeBytes >= 0L) source.sizeBytes else UNKNOWN_SIZE

        suspend fun bySftp(session: Session): SftpAnswer {
            val channel = session.openChannel("sftp") as ChannelSftp
            // Set while the server holds a file that is not complete
            val leftover = AtomicReference<String?>(null)
            try {
                return withDataWatch(noDataLimitMs) { watch ->
                    channel.untilCancelled {
                        try {
                            channel.connect(CHANNEL_CONNECT_MS)
                        } catch (e: Exception) {
                            if (!session.isConnected) throw e
                            SafeLog.d("SftpTransfers", "noSftp: ${e.javaClass.simpleName}")
                            return@untilCancelled SftpAnswer.NotPossible("The server offers this login neither SFTP nor a shell.")
                        }
                        channel.untilLost { sendWith(session, channel, leftover, watch) }
                    }
                }
            } finally {
                close(channel)
                leftover.get()?.let { removeBySftp(session, it) }
            }
        }

        private suspend fun sendWith(session: Session, channel: ChannelSftp, leftover: AtomicReference<String?>, watch: DataWatch): SftpAnswer {
            val old = channel.attributesOf(path)
            if (old?.isDir == true) throw TransferException(UploadCommands.IS_FOLDER)
            val target = channel.behindLink(path)
            val folder = target.substringBeforeLast('/').ifEmpty { "/" }
            val temp = "${folder.trimEnd('/')}/${UploadCommands.tempName(uploadId)}"
            if (total > 0L && channel.freeBytes(folder).let { it != null && it < total }) throw TransferException(UploadCommands.DISK_FULL)
            // From a try that was cut. The old server process may still write into it, so it must not be used again
            channel.removeIfThere(temp)
            val stream = try {
                channel.put(SftpClient.literalPath(temp), ChannelSftp.OVERWRITE)
            } catch (e: SftpException) {
                if (e.id == ChannelSftp.SSH_FX_NO_SUCH_FILE) throw TransferException("The folder $folder is not on the server.", e)
                if (e.id != ChannelSftp.SSH_FX_PERMISSION_DENIED) throw e
                return SftpAnswer.NotPossible("This login may not write to $folder.")
            }
            leftover.set(temp)
            if (old != null && !channel.takesOver(temp, old)) {
                stream.close()
                channel.removeIfThere(temp)
                leftover.set(null)
                return SftpAnswer.NotPossible("This login can't keep the owner of the file. Delete the old file first, then upload again.")
            }
            val sent = try {
                stream.use { send(it, watch) }
            } catch (e: IOException) {
                // Servers only answer "Failure" when the disk is full
                if (!channel.isConnected) throw e
                if (isFull(session, folder)) throw TransferException(UploadCommands.DISK_FULL, e)
                throw TransferException("The server did not take the data: ${e.message?.substringAfter(": ") ?: "no reason given"}", e)
            }
            val arrived = channel.versionOf(temp)?.sizeBytes
            if (arrived != null && arrived != sent) throw TransferException(UploadCommands.INCOMPLETE)
            channel.replace(temp, target)
            leftover.set(null)
            return SftpAnswer.Sent(sent)
        }

        /** [refusal] is what to tell the user when the login has no shell either. */
        suspend fun byShell(session: Session, refusal: String): Long {
            val answer = SshEngine.executeCommandTyped(node, UploadCommands.prepare(path, uploadId, total), SHORT_COMMAND_MS, context, trim = false)
            stopIfCut(session, answer)
            val place = UploadCommands.placeOf(answer.stdout)
                ?: throw TransferException(if (UploadCommands.wasRefused(answer.stdout)) reasonOf(answer) else answer.error?.removePrefix("ERROR:")?.trim() ?: refusal)
            var isFinished = false
            try {
                val sent = sendToCommand(session, UploadCommands.receive(place))
                // A copy on the server takes as long as its disks need
                val finishMs = 60_000L + sent / 10_000L
                val finished = SshEngine.executeCommandTyped(node, UploadCommands.finish(place, sent), finishMs, context)
                stopIfCut(session, finished)
                if (SftpClient.stagedCopyOutcome(finished) != SftpClient.StagedCopy.DONE) throw TransferException(reasonOf(finished))
                isFinished = true
                return sent
            } finally {
                if (!isFinished && session.isConnected) withContext(NonCancellable) {
                    SshEngine.executeCommandTyped(node, UploadCommands.remove(place.temp), CLEANUP_MS, context)
                }
            }
        }

        suspend fun sendToCommand(session: Session, command: String): Long {
            val channel = session.openChannel("exec") as ChannelExec
            val errors = ByteArrayOutputStream()
            try {
                channel.setCommand(command)
                channel.setErrStream(errors)
                val input = channel.outputStream
                return withDataWatch(noDataLimitMs) { watch ->
                    channel.untilCancelled {
                        channel.connect(CHANNEL_CONNECT_MS)
                        val sent = try {
                            input.use { send(it, watch) }
                        } catch (e: IOException) {
                            // The command ended before all data was there, and says why
                            waitForEnd(channel)
                            if (channel.exitStatus > 0) throw TransferException(commandError(errors), e)
                            throw if (channel.isConnected) e else ConnectionLostException(e)
                        }
                        while (!channel.isClosed) delay(20)
                        when (channel.exitStatus) {
                            0 -> sent
                            -1 -> throw ConnectionLostException()
                            else -> throw TransferException(commandError(errors))
                        }
                    }
                }
            } finally {
                close(channel)
            }
        }

        private suspend fun send(output: OutputStream, watch: DataWatch): Long {
            onProgress(0L, total)
            return onPhone("read") { source.open() }.use { input ->
                SshStreamExecutor.runWithCancelCleanup(onCancel = { input.close() }) {
                    pump(0L, total, { buffer -> onPhone("read") { input.read(buffer) } }, { buffer, count -> output.write(buffer, 0, count) }) { sum, all ->
                        watch.onData()
                        SshConnectionManager.recordActivity(node)
                        onProgress(sum, all)
                    }.also { watch.onLastPiece() }
                }
            }
        }

        /** A dead connection comes back as the text of a result. As an exception it leads to a new try. */
        private fun stopIfCut(session: Session, result: SshCommandResult) {
            if (result.error != null && !session.isConnected) throw ConnectionLostException()
        }

        private fun reasonOf(result: SshCommandResult): String =
            readable((result.error ?: result.stderr).removePrefix("ERROR:").trim())

        private fun commandError(errors: ByteArrayOutputStream): String = readable(errors.toString("UTF-8").trim())

        private fun readable(reason: String): String = when {
            "No space left" in reason -> UploadCommands.DISK_FULL
            "Permission denied" in reason && path.isNotEmpty() -> "This login may not write to ${path.substringBeforeLast('/').ifEmpty { "/" }}."
            ("No such file" in reason || "nonexistent" in reason) && path.isNotEmpty() -> "The folder ${path.substringBeforeLast('/')} is not on the server."
            else -> reason.ifEmpty { "The server did not take the file." }
        }
    }

    private fun checkedPath(remotePath: String): String {
        val path = SftpClient.normalizeSafeRemotePath(remotePath)
        require(path.isNotEmpty() && path != "/") { "Invalid file path" }
        return path
    }

    /** One try on the shared session, which counts as in use meanwhile. A connection that breaks is told apart from other failures. */
    private suspend fun <T> inSession(node: FleetNode, context: Context?, block: suspend (Session) -> T): T {
        val key = SshConnectionManager.keyFor(node)
        val session = try {
            SshEngine.getSession(node, context, replacing = stalledSessions.remove(key))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val isRefused = SshConnectionManager.status(node)?.lastFailureKind == SshConnectionManager.FailureKind.AUTH
            val reason = e.localizedMessage ?: "No connection to ${node.hostname}"
            throw if (isRefused) TransferException(reason, e) else TransferConnectException(reason, e)
        }
        SshConnectionManager.acquireChannel(node)
        try {
            return block(session)
        } catch (e: CancellationException) {
            throw e
        } catch (e: TransferException) {
            throw e
        } catch (e: Exception) {
            val isCut = e is NoDataException || e is ConnectionLostException || !session.isConnected || SshEngine.isDeadSessionError(e)
            if (!isCut) throw e
            stalledSessions[key] = session
            val reason = (if (e is NoDataException) e else ConnectionLostException()).message.orEmpty()
            throw TransferCutException(reason, e)
        } finally {
            SshConnectionManager.releaseChannel(node)
        }
    }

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

    private suspend fun <T> Channel.untilCancelled(block: suspend () -> T): T {
        val channel = this
        return SshStreamExecutor.runWithCancelCleanup(
            onCancel = { SshEngine.ioCleanupScope.launch { runCatching { channel.disconnect() } } }
        ) { block() }
    }

    /** JSch has many texts for a channel that closed in the middle. [action] starts with a connected one. */
    private inline fun <T> ChannelSftp.untilLost(action: () -> T): T = try {
        action()
    } catch (e: CancellationException) {
        throw e
    } catch (e: TransferException) {
        throw e
    } catch (e: Exception) {
        throw if (isConnected) e else ConnectionLostException(e)
    }

    private suspend fun pump(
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
    private inline fun <T> onPhone(verb: String, action: () -> T): T = try {
        action()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        throw TransferException("Couldn't $verb the file on this phone: ${e.localizedMessage ?: e.javaClass.simpleName}", e)
    }

    private fun bytesToKeep(target: PartialDownload, found: RemoteVersion?): Long {
        val have = target.file.length()
        return if (found != null && found == target.version && have <= found.sizeBytes) have else 0L
    }

    private fun ChannelSftp.attributesOf(path: String): SftpATTRS? = try {
        stat(SftpClient.literalPath(path))
    } catch (e: SftpException) {
        SafeLog.d("SftpTransfers", "stat: ${e.id}")
        null
    }

    private fun ChannelSftp.versionOf(path: String): RemoteVersion? = attributesOf(path)?.let { RemoteVersion(it.size, it.mTime) }

    /** The rename must not replace a link with a file. Not every server follows links in `realpath`. */
    private fun ChannelSftp.behindLink(path: String): String {
        var target = path
        try {
            var steps = 0
            while (steps++ < MAX_LINKS && lstat(SftpClient.literalPath(target)).isLink) {
                val next = readlink(SftpClient.literalPath(target))
                target = if (next.startsWith("/")) next else "${target.substringBeforeLast('/')}/$next"
            }
        } catch (e: SftpException) {
            // A new file, or a link to one
            SafeLog.d("SftpTransfers", "lstat: ${e.id}")
        }
        return target
    }

    private const val MAX_LINKS = 8

    /** Null when the server does not tell. */
    private fun ChannelSftp.freeBytes(folder: String): Long? = try {
        statVFS(SftpClient.literalPath(folder)).let { if (it.blocks > 0L) it.availBlocks * it.fragmentSize else null }
    } catch (e: SftpException) {
        SafeLog.d("SftpTransfers", "statVFS: ${e.id}")
        null
    }

    /** Gives [temp] the owner and the mode of the file it will replace. False when this login may not do that. */
    private fun ChannelSftp.takesOver(temp: String, old: SftpATTRS): Boolean = try {
        val path = SftpClient.literalPath(temp)
        val mine = stat(path)
        if (mine.uId != old.uId) chown(old.uId, path)
        if (mine.gId != old.gId) chgrp(old.gId, path)
        chmod(old.permissions and PERMISSION_BITS, path)
        true
    } catch (e: SftpException) {
        SafeLog.d("SftpTransfers", "takeOver: ${e.id}")
        false
    }

    private const val PERMISSION_BITS = 0x1FF

    private fun ChannelSftp.removeIfThere(path: String) {
        try {
            rm(SftpClient.literalPath(path))
        } catch (e: SftpException) {
            if (e.id != ChannelSftp.SSH_FX_NO_SUCH_FILE) SafeLog.d("SftpTransfers", "rm: ${e.id}")
        }
    }

    /** Old servers refuse to rename over a file. There the old file steps aside, and comes back when the rename fails. */
    private fun ChannelSftp.replace(temp: String, target: String) {
        val from = SftpClient.literalPath(temp)
        val to = SftpClient.literalPath(target)
        try {
            rename(from, to)
        } catch (e: SftpException) {
            if (attributesOf(target) == null) throw e
            val aside = SftpClient.literalPath("$temp.old")
            rename(to, aside)
            try {
                rename(from, to)
            } catch (second: SftpException) {
                rename(aside, to)
                throw second
            }
            removeIfThere("$temp.old")
        }
    }

    /** For use after a failure, when the first channel is closed or still waits for answers. */
    private fun <T> withNewChannel(session: Session, action: (ChannelSftp) -> T): T {
        val channel = session.openChannel("sftp") as ChannelSftp
        try {
            channel.connect(CLEANUP_MS.toInt())
            return action(channel)
        } finally {
            channel.disconnect()
        }
    }

    private fun isFull(session: Session, folder: String): Boolean = try {
        withNewChannel(session) { it.freeBytes(folder) }.let { it != null && it < PIECE_BYTES }
    } catch (e: Exception) {
        SafeLog.d("SftpTransfers", "isFull: ${e.javaClass.simpleName}")
        false
    }

    /** The user does not wait long for a server that does not answer. */
    private suspend fun removeBySftp(session: Session, path: String) {
        if (!session.isConnected) return
        val removal = SshEngine.ioCleanupScope.launch {
            try {
                withNewChannel(session) { it.removeIfThere(path) }
            } catch (e: Exception) {
                SafeLog.w("SftpTransfers", "removeLeftover", e)
            }
        }
        withContext(NonCancellable) { withTimeoutOrNull(CLEANUP_MS) { removal.join() } }
    }

    private suspend fun waitForEnd(channel: ChannelExec) {
        withTimeoutOrNull(1_000L) { while (!channel.isClosed) delay(20) }
    }

    private fun close(channel: Channel) {
        try { channel.disconnect() } catch (e: Exception) { SafeLog.w("SftpTransfers", "disconnect", e) }
    }
}
