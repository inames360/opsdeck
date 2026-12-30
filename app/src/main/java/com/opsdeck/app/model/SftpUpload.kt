package com.opsdeck.app.model

import com.jcraft.jsch.ChannelExec
import com.jcraft.jsch.ChannelSftp
import com.jcraft.jsch.SftpException
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** What came of an upload by SFTP. */
internal sealed interface SftpAnswer {
    class Sent(val bytes: Long) : SftpAnswer
    /** Nothing was sent. The shell may be able to do it with sudo. */
    class NotPossible(val reason: String) : SftpAnswer
}

/** One try to bring [source] to [path], by SFTP or through a shell. */
internal class SftpUpload(
    private val ssh: SshPool,
    private val lease: SshLease,
    private val path: String,
    private val source: UploadSource,
    private val uploadId: String,
    private val noDataLimitMs: Long,
    private val onProgress: TransferProgress = { _, _ -> }
) {
    private val total: Long = if (source.sizeBytes >= 0L) source.sizeBytes else UNKNOWN_SIZE

    suspend fun bySftp(): SftpAnswer {
        val channel = lease.openSftp()
        // Set while the server holds a file that is not complete
        val leftover = AtomicReference<String?>(null)
        try {
            return withDataWatch(noDataLimitMs) { watch ->
                lease.interruptible {
                    try {
                        lease.connect(channel, CHANNEL_CONNECT_MS)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        if (!lease.session.isConnected) throw e
                        SafeLog.d("SftpUpload", "noSftp: ${e.javaClass.simpleName}")
                        return@interruptible SftpAnswer.NotPossible("The server offers this login neither SFTP nor a shell.")
                    }
                    channel.untilLost { sendWith(channel, leftover, watch) }
                }
            }
        } finally {
            lease.close(channel)
            leftover.get()?.let { removeBySftp(it) }
        }
    }

    private suspend fun sendWith(channel: ChannelSftp, leftover: AtomicReference<String?>, watch: DataWatch): SftpAnswer {
        val old = channel.attributesOf(path)
        if (old?.isDir == true) throw TransferException(UploadCommands.IS_FOLDER)
        val target = channel.behindLink(path)
        val folder = target.substringBeforeLast('/').ifEmpty { "/" }
        val temp = "${folder.trimEnd('/')}/${UploadCommands.tempName(uploadId)}"
        if (total > 0L && channel.freeBytes(folder).let { it != null && it < total }) throw TransferException(UploadCommands.DISK_FULL)
        // From a try that was cut. The old server process may still write into it, so it must not be used again
        channel.removeIfThere(temp)
        val stream = try {
            channel.put(RemoteFiles.literalPath(temp), ChannelSftp.OVERWRITE)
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
            if (isFull(folder)) throw TransferException(UploadCommands.DISK_FULL, e)
            throw TransferException("The server did not take the data: ${e.message?.substringAfter(": ") ?: "no reason given"}", e)
        }
        val arrived = channel.versionOf(temp)?.sizeBytes
        if (arrived != null && arrived != sent) throw TransferException(UploadCommands.INCOMPLETE)
        channel.putInPlaceOf(temp, target)
        leftover.set(null)
        return SftpAnswer.Sent(sent)
    }

    /** [refusal] is what to tell the user when the login has no shell either. */
    suspend fun byShell(refusal: String): Long {
        val answer = ssh.commands.run(lease.node, UploadCommands.prepare(path, uploadId, total), SHORT_COMMAND_MS, trim = false)
        stopIfCut(answer)
        val place = UploadCommands.placeOf(answer.stdout)
            ?: throw TransferException(if (UploadCommands.wasRefused(answer.stdout)) reasonOf(answer) else (answer as? SshResult.Failure)?.reason?.trim() ?: refusal)
        var isFinished = false
        try {
            val sent = sendToCommand(UploadCommands.receive(place))
            // A copy on the server takes as long as its disks need
            val finishMs = 60_000L + sent / 10_000L
            val finished = ssh.commands.run(lease.node, UploadCommands.finish(place, sent), finishMs)
            stopIfCut(finished)
            if (RemoteFiles.stagedCopyOutcome(finished) != RemoteFiles.StagedCopy.DONE) throw TransferException(reasonOf(finished))
            isFinished = true
            return sent
        } finally {
            if (!isFinished && lease.session.isConnected) withContext(NonCancellable) {
                ssh.commands.run(lease.node, UploadCommands.remove(place.temp), CLEANUP_MS)
            }
        }
    }

    suspend fun sendToCommand(command: String): Long {
        val channel = lease.openExec(command)
        val errors = ByteArrayOutputStream()
        try {
            channel.setErrStream(errors)
            val input = channel.outputStream
            return withDataWatch(noDataLimitMs) { watch ->
                lease.interruptible {
                    lease.connect(channel, CHANNEL_CONNECT_MS)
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
            lease.close(channel)
        }
    }

    private suspend fun send(output: OutputStream, watch: DataWatch): Long {
        onProgress(0L, total)
        return onPhone("read") { source.open() }.use { input ->
            runWithCancelCleanup(onCancel = { input.close() }) {
                copyPieces(0L, total, { buffer -> onPhone("read") { input.read(buffer) } }, { buffer, count -> output.write(buffer, 0, count) }) { sum, all ->
                    watch.onData()
                    lease.sawTraffic()
                    onProgress(sum, all)
                }.also { watch.onLastPiece() }
            }
        }
    }

    /** A dead connection comes back as the text of a result. As an exception it leads to a new try. */
    private fun stopIfCut(result: SshResult) {
        if (result is SshResult.Failure && !lease.session.isConnected) throw ConnectionLostException()
    }

    private fun reasonOf(result: SshResult): String =
        readable(result.complaint.trim())

    private fun commandError(errors: ByteArrayOutputStream): String = readable(errors.toString("UTF-8").trim())

    private fun readable(reason: String): String = when {
        "No space left" in reason -> UploadCommands.DISK_FULL
        "Permission denied" in reason && path.isNotEmpty() -> "This login may not write to ${path.substringBeforeLast('/').ifEmpty { "/" }}."
        ("No such file" in reason || "nonexistent" in reason) && path.isNotEmpty() -> "The folder ${path.substringBeforeLast('/')} is not on the server."
        else -> reason.ifEmpty { "The server did not take the file." }
    }

    /** For use after a failure, when the first channel is closed or still waits for answers. */
    private suspend fun <T> withNewChannel(action: (ChannelSftp) -> T): T {
        val channel = lease.openSftp()
        try {
            lease.connect(channel, CLEANUP_MS.toInt())
            return action(channel)
        } finally {
            lease.close(channel)
        }
    }

    private suspend fun isFull(folder: String): Boolean = try {
        withNewChannel { it.freeBytes(folder) }.let { it != null && it < PIECE_BYTES }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        SafeLog.d("SftpUpload", "isFull: ${e.javaClass.simpleName}")
        false
    }

    /** The user does not wait long for a server that does not answer. */
    private suspend fun removeBySftp(path: String) {
        if (!lease.session.isConnected) return
        withContext(NonCancellable) {
            try {
                withTimeoutOrNull(CLEANUP_MS) { lease.interruptible { withNewChannel { it.removeIfThere(path) } } }
            } catch (e: Exception) {
                SafeLog.w("SftpUpload", "removeLeftover", e)
            }
        }
    }

    private suspend fun waitForEnd(channel: ChannelExec) {
        withTimeoutOrNull(1_000L) { while (!channel.isClosed) delay(20) }
    }

    private companion object {
        const val SHORT_COMMAND_MS = 10_000L
        const val CLEANUP_MS = 5_000L
    }
}
