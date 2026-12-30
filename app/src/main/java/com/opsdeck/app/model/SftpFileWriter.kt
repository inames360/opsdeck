package com.opsdeck.app.model

import com.jcraft.jsch.ChannelSftp
import com.jcraft.jsch.SftpException
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * Saves [payload] as the file [path]: to a file in /tmp first, which is then copied on the server, so a lost connection
 * never leaves half a file there. The copy keeps the owner, the mode and a symlink of an existing file. A server without
 * /tmp or without a shell gets the file directly.
 */
internal class SftpFileWriter(private val ssh: SshPool, private val node: FleetNode, private val path: String, private val payload: ByteArray) {
    private val tempPath = "/tmp/.od_stage_${System.currentTimeMillis()}_${UUID.randomUUID().toString().replace("-", "").take(8)}"
    private val fallbackError = "SFTP write failed for $path"

    /** Why the file was not saved, as far as it is known yet. */
    private var error: String? = null

    suspend fun run(): SftpResult = try {
        // The limit is sized by the payload. The short commands that follow fit into its base of 10 s
        val isSaved = ssh.use(
            node,
            limitMs = RemoteFiles.transferTimeoutMs(payload.size.toLong()),
            onLimit = {
                if (error == null) error = "SFTP write timed out for $path"
                false
            },
            repeat = SshRepeat.ALWAYS
        ) { lease -> save(lease) }
        if (isSaved) SftpResult.Success else SftpResult.Failure(error ?: fallbackError)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        SftpResult.Failure(e.localizedMessage ?: fallbackError)
    }

    private suspend fun save(lease: SshLease): Boolean {
        val channel = lease.openSftp()
        try {
            when (stageBySftp(lease, channel)) {
                Stage.DONE -> Unit
                Stage.NO_TMP -> return putDirectly(lease, channel)
                Stage.FAILED -> return false
                Stage.NO_SFTP -> if (!stageByShell(lease)) return false
            }
            val answer = ssh.commands.run(node, RemoteFiles.stagedCopyCommand(tempPath, path), STAGED_COPY_TIMEOUT_MS)
            when (RemoteFiles.stagedCopyOutcome(answer)) {
                RemoteFiles.StagedCopy.DONE -> {
                    error = null
                    return true
                }
                RemoteFiles.StagedCopy.NO_SHELL -> {
                    if (channel.isConnected) return putDirectly(lease, channel)
                    error = answer.problem.trim().ifEmpty { fallbackError }
                }
                RemoteFiles.StagedCopy.FAILED -> error = answer.complaint.trim().ifEmpty { fallbackError }
            }
            return false
        } finally {
            withContext(NonCancellable) { removeStage(lease, channel) }
        }
    }

    private enum class Stage { DONE, FAILED, NO_TMP, NO_SFTP }

    private suspend fun stageBySftp(lease: SshLease, channel: ChannelSftp): Stage = try {
        lease.interruptible {
            lease.connect(channel, SshPool.STRICT_TIMEOUT_MS)
            channel.put(tempPath, ChannelSftp.OVERWRITE).use { stream ->
                try { channel.chmod(OWNER_ONLY, tempPath) } catch (e: Exception) { SafeLog.w("SftpFileWriter", "chmod", e) }
                stream.write(payload)
                stream.flush()
            }
        }
        Stage.DONE
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        SafeLog.d("SftpFileWriter", "stage: ${e.javaClass.simpleName}")
        // The session is gone: the pool connects again and repeats the whole upload
        if (!lease.session.isConnected) throw e
        // With a full disk a direct write would destroy the file that is there
        val hasNoTmp = (e as? SftpException)?.id in setOf(ChannelSftp.SSH_FX_NO_SUCH_FILE, ChannelSftp.SSH_FX_PERMISSION_DENIED)
        when {
            !channel.isConnected -> Stage.NO_SFTP
            hasNoTmp -> Stage.NO_TMP
            else -> {
                error = "Couldn't write to /tmp on the server (${e.message ?: "unknown reason"}). Is the disk full? The file was not changed."
                Stage.FAILED
            }
        }
    }

    private suspend fun stageByShell(lease: SshLease): Boolean {
        val answer = if (payload.size > MAX_INLINE_BYTES) {
            ssh.transfers.sendToCommand(lease, "umask 077 && cat > '$tempPath'", payload)
        } else {
            val b64 = Base64Compat.encodeToString(payload)
            ssh.commands.run(node, "umask 077 && printf '%s' '$b64' | base64 -d > '$tempPath'", 4000L)
        }
        if (!answer.isSuccess) error = answer.problem.trim().ifEmpty { "Failed to stage temporary file in /tmp" }
        return answer.isSuccess
    }

    private suspend fun putDirectly(lease: SshLease, channel: ChannelSftp): Boolean {
        lease.interruptible {
            channel.put(RemoteFiles.literalPath(path), ChannelSftp.OVERWRITE).use { stream ->
                stream.write(payload)
                stream.flush()
            }
        }
        error = null
        return true
    }

    /** Also removes what earlier saves had to leave there. */
    private suspend fun removeStage(lease: SshLease, channel: ChannelSftp) {
        // Here, because an account for file transfer only cannot run the command below
        if (channel.isConnected) {
            try { channel.rm(tempPath) } catch (e: Exception) { SafeLog.d("SftpFileWriter", "rmStage: ${e.javaClass.simpleName}") }
        }
        lease.close(channel)
        if (!lease.session.isConnected) return
        try {
            val rm = lease.openExec(
                "rm -f '$tempPath' 2>/dev/null; " +
                    "find /tmp -maxdepth 1 -name '.od_stage_*' -user \"\$(id -un)\" -mmin +10 -delete 2>/dev/null || true"
            )
            lease.connect(rm, 1_500)
            var waitedMs = 0
            while (!rm.isClosed && waitedMs < 1_500) {
                delay(25)
                waitedMs += 25
            }
        } catch (e: Exception) {
            SafeLog.w("SftpFileWriter", "removeStage", e)
        }
    }

    private companion object {
        /** Linux takes no argument of a command above 128 KB, and base64 needs a third more than the file. */
        const val MAX_INLINE_BYTES = 64 * 1024
        const val STAGED_COPY_TIMEOUT_MS = 8_000L

        /** 0600 */
        const val OWNER_ONLY = 384
    }
}
