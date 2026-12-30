package com.opsdeck.app.model

import com.jcraft.jsch.ChannelSftp
import com.jcraft.jsch.Session
import java.io.FileOutputStream
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal const val CHANNEL_CONNECT_MS = 10_000

/**
 * Moves files between the phone and a server piece by piece, whatever their size. Each call is one try on the shared SSH
 * session; [TransferManager] decides about more. Cancelling closes only the channel of this transfer. There is no limit
 * for the whole time, only for the time without a single byte.
 *
 * An upload goes to a temporary file beside the target and is renamed at the end, so the target is always whole.
 */
internal class SftpTransfers(private val ssh: SshPool) {

    /** Sessions that stood still but still look connected. The next try must not get them again. */
    private val stalledSessions = ConcurrentHashMap<String, Session>()

    suspend fun download(
        node: FleetNode,
        remotePath: String,
        target: PartialDownload,
        noDataLimitMs: Long = NO_DATA_LIMIT_MS,
        onProgress: TransferProgress = { _, _ -> }
    ): Long = withContext(Dispatchers.IO) {
        val path = checkedPath(remotePath)
        inSession(node) { lease ->
            val channel = lease.openSftp()
            withDataWatch(noDataLimitMs) { watch ->
                lease.interruptible {
                    lease.connect(channel, CHANNEL_CONNECT_MS)
                    channel.untilLost {
                        channel.saveTo(target, path) { sum, all ->
                            watch.onData()
                            lease.sawTraffic()
                            onProgress(sum, all)
                        }
                    }
                }
            }
        }
    }

    private suspend fun ChannelSftp.saveTo(target: PartialDownload, path: String, onProgress: TransferProgress): Long {
        val found = versionOf(path)
        val have = bytesToKeep(target, found)
        target.version = found
        // Files such as those in /proc have no size but do have content
        val total = found?.sizeBytes?.takeIf { it > 0L } ?: UNKNOWN_SIZE
        onProgress(have, total)
        val bytes = get(RemoteFiles.literalPath(path), null, have).use { input ->
            target.file.parentFile?.mkdirs()
            onPhone("save") { FileOutputStream(target.file, have > 0L) }.use { output ->
                copyPieces(have, total, input::read, { buffer, count -> onPhone("save") { output.write(buffer, 0, count) } }, onProgress)
            }
        }
        if (bytes < total && !isConnected) throw ConnectionLostException()
        return bytes
    }

    private fun bytesToKeep(target: PartialDownload, found: RemoteVersion?): Long {
        val have = target.file.length()
        return if (found != null && found == target.version && have <= found.sizeBytes) have else 0L
    }

    suspend fun upload(
        node: FleetNode,
        remotePath: String,
        source: UploadSource,
        uploadId: String,
        noDataLimitMs: Long = NO_DATA_LIMIT_MS,
        onProgress: TransferProgress = { _, _ -> }
    ): Long = withContext(Dispatchers.IO) {
        val path = checkedPath(remotePath)
        inSession(node) { lease ->
            val upload = SftpUpload(ssh, lease, path, source, uploadId, noDataLimitMs, onProgress)
            when (val answer = upload.bySftp()) {
                is SftpAnswer.Sent -> answer.bytes
                is SftpAnswer.NotPossible -> upload.byShell(answer.reason)
            }
        }
    }

    /** Runs [command] with [payload] on its standard input. */
    suspend fun sendToCommand(lease: SshLease, command: String, payload: ByteArray): SshResult {
        val source = UploadSource("", payload.size.toLong()) { payload.inputStream() }
        return try {
            SftpUpload(ssh, lease, "", source, "", NO_DATA_LIMIT_MS).sendToCommand(command)
            SshResult.Output("")
        } catch (e: TransferException) {
            SshResult.Failed(e.message.orEmpty())
        }
    }

    private fun checkedPath(remotePath: String): String {
        val path = RemoteFiles.normalizeSafeRemotePath(remotePath)
        require(path.isNotEmpty() && path != "/") { "Invalid file path" }
        return path
    }

    /** One try on the shared session. A connection that breaks is told apart from other failures. */
    private suspend fun <T> inSession(node: FleetNode, block: suspend (SshLease) -> T): T {
        val key = SshConnectionManager.keyFor(node)
        var used: Session? = null
        try {
            return ssh.use(node, replacing = stalledSessions.remove(key)) { lease ->
                used = lease.session
                block(lease)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: TransferException) {
            throw e
        } catch (e: Exception) {
            val session = used ?: throw noConnection(node, e)
            val isCut = e is NoDataException || e is ConnectionLostException || !session.isConnected || SshPool.isDeadSessionError(e)
            if (!isCut) throw e
            stalledSessions[key] = session
            val reason = (if (e is NoDataException) e else ConnectionLostException()).message.orEmpty()
            throw TransferCutException(reason, e)
        }
    }

    private fun noConnection(node: FleetNode, cause: Exception): Exception {
        val isRefused = ssh.connectionStatus(node)?.lastFailureKind == SshFailureKind.AUTH
        val reason = cause.localizedMessage ?: "No connection to ${node.hostname}"
        return if (isRefused) TransferException(reason, cause) else TransferConnectException(reason, cause)
    }

    private companion object {
        const val NO_DATA_LIMIT_MS = 60_000L
    }
}
