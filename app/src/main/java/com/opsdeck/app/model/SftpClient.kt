package com.opsdeck.app.model

import com.jcraft.jsch.ChannelSftp
import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The file browser and editor of an [SshPool]. [SftpFileWriter] saves an edited file, [SftpTransfers] moves whole files.
 * Each operation has a time limit, which never includes the SSH login.
 */
internal class SftpClient(private val ssh: SshPool) {

    /**
     * Local editor limit, deliberately NOT an [IOException]: it must never be mistaken for a dead SSH transport
     * (which would tear down the shared pooled session and retry the read).
     */
    private class FileTooLargeForEditorException : IllegalStateException("File exceeds 1 MB text editor limit — use Download instead")

    private class NameTakenException : IllegalStateException(RemoteFiles.NAME_TAKEN)

    suspend fun listFiles(node: FleetNode, path: String): List<ChannelSftp.LsEntry> = withContext(Dispatchers.IO) {
        val folder = path.ifBlank { "/" }
        val entries = ssh.use(
            node,
            limitMs = SFTP_OP_TIMEOUT_MS,
            onLimit = { throw RuntimeException("SFTP readdir('$folder') timed out after ${SFTP_OP_TIMEOUT_MS}ms") },
            repeat = SshRepeat.ALWAYS
        ) { lease ->
            val channel = lease.openSftp()
            lease.connect(channel, CHANNEL_CONNECT_MS)
            channel.entriesOf(folder)
        }
        if (entries.count { it.attrs.isLink } > MAX_SINGLE_LINK_LOOKUPS) lookUpLinks(node, folder, entries)
        entries.sortedWith(compareBy<ChannelSftp.LsEntry> { !it.attrs.isDir && !it.attrs.isLink }.thenBy { it.filename })
    }

    private fun ChannelSftp.entriesOf(folder: String): List<ChannelSftp.LsEntry> {
        val entries = ls(RemoteFiles.literalPath(folder)).filterIsInstance<ChannelSftp.LsEntry>()
            .filter { it.filename != "." && it.filename != ".." }
        val links = entries.filter { it.attrs.isLink }
        if (links.size <= MAX_SINGLE_LINK_LOOKUPS) {
            links.forEach { link ->
                val full = "${folder.trimEnd('/')}/${link.filename}"
                runCatching { stat(RemoteFiles.literalPath(full)) }.getOrNull()?.let { link.pointsTo(it.permissions, it.size) }
            }
        }
        return entries
    }

    /**
     * Gives links the type and size of their target, so a link to a FILE can be opened / downloaded / edited. All of
     * them with one command. Broken links, and links that could not be looked up, keep the link type.
     */
    private suspend fun lookUpLinks(node: FleetNode, folder: String, entries: List<ChannelSftp.LsEntry>) {
        val answer = ssh.commands.run(
            node, "cd ${SshRoutingPolicy.shellQuote(folder)} && find . -maxdepth 1 -type l -exec stat -L -c '%f %s %n' {} + 2>/dev/null",
            LINK_LOOKUP_TIMEOUT_MS, idempotent = true
        )
        val byName = entries.filter { it.attrs.isLink }.associateBy { it.filename }
        RemoteFiles.parseLinkTargets(answer.stdout).forEach { (name, target) -> byName[name]?.pointsTo(target.first, target.second) }
    }

    private fun ChannelSftp.LsEntry.pointsTo(permissions: Int, size: Long) {
        attrs.setPERMISSIONS(permissions)
        attrs.setSIZE(size)
    }

    suspend fun readFile(node: FleetNode, path: String): String {
        val cleanPath = RemoteFiles.normalizeSafeRemotePath(path)
        require(cleanPath.isNotEmpty() && cleanPath != "/") { "Invalid SFTP file path" }
        // The editor reads at most MAX_READ_FILE_BYTES, so size the budget for that payload
        val limitMs = RemoteFiles.transferTimeoutMs(MAX_READ_FILE_BYTES.toLong())
        return ssh.use(
            node,
            limitMs = limitMs,
            onLimit = { throw RuntimeException("SFTP read('$path') timed out after ${limitMs}ms") },
            repeat = SshRepeat.ALWAYS
        ) { lease ->
            try {
                val channel = lease.openSftp()
                lease.interruptible {
                    lease.connect(channel, CHANNEL_CONNECT_MS)
                    RemoteFiles.decodeText(channel.bytesOf(cleanPath))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: FileTooLargeForEditorException) {
                throw e
            } catch (e: NotTextException) {
                throw e
            } catch (e: Exception) {
                readByShell(node, cleanPath) ?: throw e
            }
        }
    }

    private suspend fun ChannelSftp.bytesOf(path: String): ByteArray = get(RemoteFiles.literalPath(path)).use { input ->
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            currentCoroutineContext().ensureActive()
            val count = input.read(buffer, 0, minOf(buffer.size, MAX_READ_FILE_BYTES + 1 - out.size()))
            if (count < 0) break
            out.write(buffer, 0, count)
            if (out.size() > MAX_READ_FILE_BYTES) throw FileTooLargeForEditorException()
        }
        currentCoroutineContext().ensureActive()
        out.toByteArray()
    }

    /** For a file this login may only read with sudo. Null when that does not work either. */
    private suspend fun readByShell(node: FleetNode, path: String): String? {
        val quotedPath = SshRoutingPolicy.shellQuote(path)
        val headLimit = MAX_READ_FILE_BYTES + 1
        val answer = ssh.commands.run(
            node,
            // Base64, because the text of a command result cannot show whether the file was UTF-8
            "{ sudo -n test -r $quotedPath || test -r $quotedPath; } && " +
                "{ sudo -n head -c $headLimit -- $quotedPath || head -c $headLimit -- $quotedPath; } | base64",
            4000L,
            trim = false
        )
        if (!answer.isSuccess) return null
        val bytes = Base64Compat.decode(answer.stdout)
        if (bytes.size > MAX_READ_FILE_BYTES) throw FileTooLargeForEditorException()
        return RemoteFiles.decodeText(bytes)
    }

    suspend fun writeFile(node: FleetNode, path: String, content: String): SftpResult =
        SftpFileWriter(ssh, node, path, content.toByteArray(Charsets.UTF_8)).run()

    suspend fun createDirectory(node: FleetNode, dirPath: String): SftpResult {
        val folder = RemoteFiles.normalizeSafeRemotePath(dirPath)
        if (folder.isEmpty() || folder == "/") return SftpResult.Failure("Invalid folder path")
        return change(
            node,
            timedOut = "SFTP mkdir timed out for $folder",
            fallbackError = "Couldn't create $dirPath",
            bySftp = { it.mkdir(folder) },
            byShell = {
                val answer = ssh.commands.run(node, RemoteFiles.createFolderCommand(folder), SHELL_OP_TIMEOUT_MS)
                if (answer.isSuccess) null else answer.stderr.trim().ifEmpty { answer.problem.trim() }
            }
        )
    }

    suspend fun renamePath(node: FleetNode, oldPath: String, newPath: String): SftpResult {
        val from = RemoteFiles.normalizeSafeRemotePath(oldPath)
        val to = RemoteFiles.normalizeSafeRemotePath(newPath)
        if (from.isEmpty() || from == "/" || to.isEmpty() || to == "/") return SftpResult.Failure("Invalid rename path")
        return change(
            node,
            timedOut = "SFTP rename timed out for $from",
            fallbackError = "Rename failed for $oldPath",
            bySftp = { channel ->
                if (runCatching { channel.lstat(RemoteFiles.literalPath(to)) }.isSuccess) throw NameTakenException()
                channel.rename(RemoteFiles.literalPath(from), RemoteFiles.literalPath(to))
            },
            byShell = {
                val answer = ssh.commands.run(node, RemoteFiles.renameCommand(from, to), SHELL_OP_TIMEOUT_MS)
                if (answer.isSuccess) null else answer.problem.trim()
            }
        )
    }

    suspend fun deletePath(node: FleetNode, targetPath: String, isDirectory: Boolean): SftpResult {
        val target = RemoteFiles.normalizeSafeRemotePath(targetPath)
        require(target.isNotEmpty() && target != "/") { "Refusing to delete root path" }
        return change(
            node,
            limitMs = if (isDirectory) DELETE_FOLDER_TIMEOUT_MS else SFTP_OP_TIMEOUT_MS,
            timedOut = "Deleting $target takes too long, so the app stopped waiting. The server may still be deleting it.",
            fallbackError = "Delete failed for $targetPath",
            bySftp = { if (isDirectory) it.rmdir(RemoteFiles.literalPath(target)) else it.rm(RemoteFiles.literalPath(target)) },
            byShell = {
                val limitMs = if (isDirectory) DELETE_FOLDER_TIMEOUT_MS else SHELL_OP_TIMEOUT_MS
                val answer = ssh.commands.run(node, RemoteFiles.deleteCommand(target, isDirectory), limitMs)
                if (answer.isSuccess) null else answer.stderr.trim().ifEmpty { answer.problem.trim() }
            }
        )
    }

    /**
     * One change of the remote files. SFTP first, and when that fails [byShell], which can use sudo and returns null or
     * the reason why it failed too.
     */
    private suspend fun change(
        node: FleetNode,
        limitMs: Long = SFTP_OP_TIMEOUT_MS,
        timedOut: String,
        fallbackError: String,
        bySftp: (ChannelSftp) -> Unit,
        byShell: suspend () -> String?
    ): SftpResult {
        val problem = ssh.use(node, limitMs = limitMs, onLimit = { timedOut }, repeat = SshRepeat.ALWAYS) { lease ->
            try {
                val channel = lease.openSftp()
                withTimeoutOrNull(SFTP_OP_TIMEOUT_MS) {
                    lease.interruptible {
                        lease.connect(channel, CHANNEL_CONNECT_MS)
                        bySftp(channel)
                    }
                } ?: throw IOException("SFTP took too long")
                null
            } catch (e: CancellationException) {
                throw e
            } catch (e: NameTakenException) {
                e.message
            } catch (e: Exception) {
                SafeLog.d("SftpClient", "change: ${e.javaClass.simpleName}")
                byShell()
            }
        }
        return if (problem == null) SftpResult.Success else SftpResult.Failure(problem.ifEmpty { fallbackError })
    }

    companion object {
        const val MAX_READ_FILE_BYTES = 1_048_576
        private const val CHANNEL_CONNECT_MS = 6_000

        /** Budget for SFTP operations without a known payload size (listing, mkdir, rename, delete). Excludes login. */
        private const val SFTP_OP_TIMEOUT_MS = 9_000L
        private const val SHELL_OP_TIMEOUT_MS = 5_000L

        /** A folder with many files, such as node_modules, takes the server minutes to delete. */
        private const val DELETE_FOLDER_TIMEOUT_MS = 10L * 60_000L

        /** Each lookup is a trip to the server and back. Folders such as /etc/ssl/certs have hundreds of links. */
        private const val MAX_SINGLE_LINK_LOOKUPS = 8
        private const val LINK_LOOKUP_TIMEOUT_MS = 5_000L
    }
}
