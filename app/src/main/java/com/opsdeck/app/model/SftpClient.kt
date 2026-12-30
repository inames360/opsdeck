package com.opsdeck.app.model

import android.content.Context
import com.jcraft.jsch.ChannelExec
import com.jcraft.jsch.ChannelSftp
import com.jcraft.jsch.SftpException
import com.jcraft.jsch.Session
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

/**
 * Single-responsibility SFTP file browser, editor, and downloader extracted from [SshEngine].
 * Shares [SshEngine.withSessionRetryTimeout] and [SshConnectionManager] pooled sessions.
 *
 * Time budgets never include the SSH login (which has its own connect timeouts), and every blocking SFTP call runs
 * under [cancellable] so a timeout/cancel disconnects the channel and actually stops the operation.
 */
object SftpClient {
    private val MULTI_SLASH_REGEX = Regex("/+")

    const val MAX_READ_FILE_BYTES = 1_048_576

    /**
     * Local editor limit, deliberately NOT an [IOException]: it must never be mistaken for a dead SSH transport
     * (which would tear down the shared pooled session and retry the read).
     */
    private class FileTooLargeForEditorException(message: String) : IllegalStateException(message)

    /** The editor would change every byte it cannot show, so such a file is not opened. */
    private class NotTextException : IllegalStateException("This file is not UTF-8 text, and saving it here would damage it. Use Download instead")

    internal fun decodeText(bytes: ByteArray): String = try {
        Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes)).toString()
    } catch (e: CharacterCodingException) {
        throw NotTextException().apply { initCause(e) }
    }

    /** Budget for SFTP operations without a known payload size (listing, mkdir, rename, delete). Excludes login. */
    private const val SFTP_OP_TIMEOUT_MS = 9_000L
    /** A folder with many files, such as node_modules, takes the server minutes to delete. */
    private const val DELETE_FOLDER_TIMEOUT_MS = 10L * 60_000L
    private const val TRANSFER_BASE_TIMEOUT_MS = 10_000L
    /** About 0.25 Mbit/s. A connection that is dead ends earlier through the SSH keepalive. */
    private const val TRANSFER_BYTES_PER_EXTRA_SECOND = 32L * 1024L
    private const val TRANSFER_MAX_TIMEOUT_MS = 120L * 60_000L
    /** Download budget when the remote size cannot be stat'ed up front. */
    private const val UNKNOWN_SIZE_DOWNLOAD_TIMEOUT_MS = 120_000L

    /** Transfer budget sized by payload: 10 s base + 1 s per 32 KB, capped at 2 hours. Excludes login. */
    internal fun transferTimeoutMs(bytes: Long): Long {
        val extraSeconds = bytes.coerceAtLeast(0L) / TRANSFER_BYTES_PER_EXTRA_SECOND
        return (TRANSFER_BASE_TIMEOUT_MS + extraSeconds * 1_000L).coerceAtMost(TRANSFER_MAX_TIMEOUT_MS)
    }

    /**
     * Runs blocking SFTP work on this channel; if the coroutine is cancelled or times out meanwhile, the channel is
     * disconnected so blocked reads/writes return and the caller's `finally` can release it.
     */
    private suspend fun <T> ChannelSftp.cancellable(block: suspend CoroutineScope.() -> T): T {
        val ch = this
        return SshStreamExecutor.runWithCancelCleanup(
            onCancel = { SshEngine.ioCleanupScope.launch { runCatching { ch.disconnect() } } },
            block = block
        )
    }

    suspend fun listFiles(
        node: FleetNode,
        path: String,
        context: Context? = null
    ): List<ChannelSftp.LsEntry> = withContext(Dispatchers.IO) {
        val normalizedPath = path.ifBlank { "/" }
        val overallTimeoutMs = SFTP_OP_TIMEOUT_MS
        val channelConnectMs = 6_000
        val result = SshEngine.withSessionRetryTimeout(node, context, overallTimeoutMs) { session ->
            SshConnectionManager.acquireChannel(node)
            var channel: ChannelSftp? = null
            try {
                val ch = session.openChannel("sftp") as ChannelSftp
                channel = ch
                ch.cancellable {
                    ch.connect(channelConnectMs)
                    val list = mutableListOf<ChannelSftp.LsEntry>()
                    val vector = ch.ls(literalPath(normalizedPath))
                    for (i in 0 until vector.size) {
                        val entry = vector[i] as? ChannelSftp.LsEntry ?: continue
                        if (entry.filename != "." && entry.filename != "..") {
                            list.add(entry)
                        }
                    }
                    val links = list.filter { it.attrs.isLink }
                    if (links.size <= MAX_SINGLE_LINK_LOOKUPS) {
                        links.forEach { link ->
                            val full = "${normalizedPath.trimEnd('/')}/${link.filename}"
                            runCatching { ch.stat(literalPath(full)) }.getOrNull()?.let { link.pointsTo(it.permissions, it.size) }
                        }
                    }
                    list
                }
            } finally {
                try { channel?.disconnect() } catch (e: Exception) { SafeLog.w("SftpClient", "lsDisconnect", e) }
                SshConnectionManager.releaseChannel(node)
            }
        }
        val entries = result ?: throw RuntimeException("SFTP readdir('$normalizedPath') timed out after ${overallTimeoutMs}ms")
        if (entries.count { it.attrs.isLink } > MAX_SINGLE_LINK_LOOKUPS) lookUpLinks(node, normalizedPath, entries, context)
        entries.sortedWith(compareBy<ChannelSftp.LsEntry> { !it.attrs.isDir && !it.attrs.isLink }.thenBy { it.filename })
    }

    /** Each lookup is a trip to the server and back. Folders such as /etc/ssl/certs have hundreds of links. */
    private const val MAX_SINGLE_LINK_LOOKUPS = 8
    private const val LINK_LOOKUP_TIMEOUT_MS = 5_000L

    /**
     * Gives links the type and size of their target, so a link to a FILE can be opened / downloaded / edited. All of
     * them with one command. Broken links, and links that could not be looked up, keep the link type.
     */
    private suspend fun lookUpLinks(node: FleetNode, folder: String, entries: List<ChannelSftp.LsEntry>, context: Context?) {
        val answer = SshEngine.executeCommandTyped(
            node, "cd ${shellQuote(folder)} && find . -maxdepth 1 -type l -exec stat -L -c '%f %s %n' {} + 2>/dev/null",
            LINK_LOOKUP_TIMEOUT_MS, context, idempotent = true
        )
        val byName = entries.filter { it.attrs.isLink }.associateBy { it.filename }
        parseLinkTargets(answer.stdout).forEach { (name, target) -> byName[name]?.pointsTo(target.first, target.second) }
    }

    /** Lines of "mode in hex, size, ./name" to the mode and size for each name. */
    internal fun parseLinkTargets(output: String): Map<String, Pair<Int, Long>> = output.lineSequence().mapNotNull { line ->
        val parts = line.split(' ', limit = 3)
        val mode = parts[0].toIntOrNull(16)
        val size = parts.getOrNull(1)?.toLongOrNull()
        if (parts.size < 3 || mode == null || size == null) null else parts[2].removePrefix("./") to (mode to size)
    }.toMap()

    private fun ChannelSftp.LsEntry.pointsTo(permissions: Int, size: Long) {
        attrs.setPERMISSIONS(permissions)
        attrs.setSIZE(size)
    }

    suspend fun readFile(
        node: FleetNode,
        path: String,
        context: Context? = null
    ): String = withContext(Dispatchers.IO) {
        val cleanPath = normalizeSafeRemotePath(path)
        require(cleanPath.isNotEmpty() && cleanPath != "/") { "Invalid SFTP file path" }
        // The editor reads at most MAX_READ_FILE_BYTES, so size the budget for that payload
        val overallTimeoutMs = transferTimeoutMs(MAX_READ_FILE_BYTES.toLong())
        val channelConnectMs = 6_000
        val result = SshEngine.withSessionRetryTimeout(node, context, overallTimeoutMs) { session ->
            SshConnectionManager.acquireChannel(node)
            var channel: ChannelSftp? = null
            try {
                val ch = session.openChannel("sftp") as ChannelSftp
                channel = ch
                ch.cancellable {
                    ch.connect(channelConnectMs)
                    ch.get(literalPath(cleanPath)).use { input ->
                        val out = ByteArrayOutputStream()
                        val buf = ByteArray(8192)
                        while (true) {
                            ensureActive()
                            val remainingCap = (MAX_READ_FILE_BYTES + 1) - out.size()
                            if (remainingCap <= 0) {
                                throw FileTooLargeForEditorException("File exceeds 1 MB text editor limit — use Download instead")
                            }
                            val n = input.read(buf, 0, minOf(buf.size, remainingCap))
                            if (n < 0) break
                            if (n > 0) {
                                out.write(buf, 0, n)
                                if (out.size() > MAX_READ_FILE_BYTES) {
                                    throw FileTooLargeForEditorException("File exceeds 1 MB text editor limit — use Download instead")
                                }
                            }
                        }
                        ensureActive()
                        decodeText(out.toByteArray())
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: FileTooLargeForEditorException) {
                throw e
            } catch (e: NotTextException) {
                throw e
            } catch (sftpErr: Exception) {
                val quotedPath = shellQuote(cleanPath)
                val headLimit = MAX_READ_FILE_BYTES + 1
                val fallback = SshEngine.executeCommandTyped(
                    node,
                    // Base64, because the text of a command result cannot show whether the file was UTF-8
                    "{ sudo -n test -r $quotedPath || test -r $quotedPath; } && " +
                        "{ sudo -n head -c $headLimit -- $quotedPath || head -c $headLimit -- $quotedPath; } | base64",
                    4000L,
                    context,
                    trim = false
                )
                if (!fallback.isSuccess) throw sftpErr
                val bytes = Base64Compat.decode(fallback.stdout)
                if (bytes.size > MAX_READ_FILE_BYTES) {
                    throw FileTooLargeForEditorException("File exceeds 1 MB text editor limit — use Download instead")
                }
                decodeText(bytes)
            } finally {
                try { channel?.disconnect() } catch (e: Exception) { SafeLog.w("SftpClient", "readDisconnect", e) }
                SshConnectionManager.releaseChannel(node)
            }
        }
        result ?: throw RuntimeException("SFTP read('$path') timed out after ${overallTimeoutMs}ms")
    }

    internal fun shellQuote(path: String): String = "'" + path.replace("'", "'\\''") + "'"

    /** Strips the legacy "ERROR:" prefix from a failed command result, falling back to [fallback] when empty. */
    private fun SshCommandResult.failureReason(fallback: String): String =
        toLegacyString().removePrefix("ERROR:").trim().ifEmpty { fallback }

    suspend fun writeFileResult(
        node: FleetNode,
        path: String,
        content: String,
        context: Context? = null
    ): SftpResult = writeBytesInternal(node, path, content.toByteArray(Charsets.UTF_8), context, "SFTP write failed for $path")

    suspend fun uploadBytesResult(
        node: FleetNode,
        remotePath: String,
        bytes: ByteArray,
        context: Context? = null
    ): SftpResult = writeBytesInternal(node, remotePath, bytes, context, "SFTP upload failed for $remotePath")

    suspend fun writeFile(
        node: FleetNode,
        path: String,
        content: String,
        context: Context? = null
    ): Boolean = writeFileResult(node, path, content, context).isSuccess

    suspend fun uploadBytes(
        node: FleetNode,
        remotePath: String,
        bytes: ByteArray,
        context: Context? = null
    ): Boolean = uploadBytesResult(node, remotePath, bytes, context).isSuccess

    /**
     * Uploads [payload] to a file in /tmp first and copies it to [path] on the server, so a lost connection never
     * leaves half a file there. The copy keeps the owner, the mode and a symlink of an existing file. A server
     * without /tmp or without a shell gets the file directly. The failure reason is returned with this call only.
     */
    private suspend fun writeBytesInternal(
        node: FleetNode,
        path: String,
        payload: ByteArray,
        context: Context?,
        fallbackError: String
    ): SftpResult = withContext(Dispatchers.IO) {
        val uniqueSuffix = java.util.UUID.randomUUID().toString().replace("-", "").take(8)
        val tempPath = "/tmp/.od_stage_${System.currentTimeMillis()}_$uniqueSuffix"
        var staged = false
        var activeSession: Session? = null
        var error: String? = null
        // Login is excluded from the budget; the transfer itself is sized by payload (staging fallback adds a few
        // short remote commands, covered by the 10 s base)
        val transferTimeoutMs = transferTimeoutMs(payload.size.toLong())
        try {
            val ok = SshEngine.withSessionRetryTimeout(node, context, transferTimeoutMs) { session ->
                activeSession = session
                SshConnectionManager.acquireChannel(node)
                val channel = try {
                    session.openChannel("sftp") as ChannelSftp
                } catch (e: Throwable) {
                    // The release below only covers code after a successful open
                    SshConnectionManager.releaseChannel(node)
                    throw e
                }
                suspend fun putDirectly(): Boolean {
                    channel.cancellable {
                        channel.put(literalPath(path), ChannelSftp.OVERWRITE).use { stream ->
                            stream.write(payload)
                            stream.flush()
                        }
                    }
                    SshConnectionManager.recordActivity(node)
                    error = null
                    return true
                }
                try {
                    staged = true
                    var mayWriteDirectly = false
                    val isStagedBySftp = try {
                        channel.cancellable {
                            channel.connect(SshEngine.STRICT_TIMEOUT_MS)
                            channel.put(tempPath, ChannelSftp.OVERWRITE).use { stream ->
                                try { channel.chmod(384, tempPath) } catch (e: Exception) { SafeLog.w("SftpClient", "chmod", e) }
                                stream.write(payload)
                                stream.flush()
                            }
                        }
                        true
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        SafeLog.d("SftpClient", "stage: ${e.javaClass.simpleName}")
                        // The session is gone: the caller connects again and repeats the whole upload
                        if (!session.isConnected) throw e
                        // With a full disk a direct write would destroy the file that is there
                        mayWriteDirectly = (e as? SftpException)?.id in setOf(ChannelSftp.SSH_FX_NO_SUCH_FILE, ChannelSftp.SSH_FX_PERMISSION_DENIED)
                        if (channel.isConnected && !mayWriteDirectly) {
                            error = "Couldn't write to /tmp on the server (${e.message ?: "unknown reason"}). Is the disk full? The file was not changed."
                        }
                        false
                    }
                    if (!isStagedBySftp) {
                        if (channel.isConnected) return@withSessionRetryTimeout if (mayWriteDirectly) putDirectly() else false
                        val stageRes = if (payload.size > MAX_INLINE_BYTES) {
                            SftpTransfers.sendToCommand(node, session, "umask 077 && cat > '$tempPath'", payload)
                        } else {
                            val b64 = Base64Compat.encodeToString(payload)
                            SshEngine.executeCommandTyped(
                                node = node,
                                command = "umask 077 && printf '%s' '$b64' | base64 -d > '$tempPath'",
                                timeoutMs = 4000L,
                                context = context
                            )
                        }
                        if (!stageRes.isSuccess) {
                            error = stageRes.failureReason("Failed to stage temporary file in /tmp")
                            return@withSessionRetryTimeout false
                        }
                    }
                    val copyRes = SshEngine.executeCommandTyped(
                        node = node,
                        command = stagedCopyCommand(tempPath, path),
                        timeoutMs = STAGED_COPY_TIMEOUT_MS,
                        context = context
                    )
                    when (stagedCopyOutcome(copyRes)) {
                        StagedCopy.DONE -> {
                            SshConnectionManager.recordActivity(node)
                            error = null
                            true
                        }
                        StagedCopy.NO_SHELL -> if (channel.isConnected) putDirectly() else {
                            error = copyRes.failureReason(fallbackError)
                            false
                        }
                        StagedCopy.FAILED -> {
                            error = (copyRes.error ?: copyRes.stderr).removePrefix("ERROR:").trim().ifEmpty { fallbackError }
                            false
                        }
                    }
                } finally {
                    // Here, because an account for file transfer only cannot run the rm command below
                    if (channel.isConnected) {
                        try { channel.rm(tempPath) } catch (e: Exception) { SafeLog.d("SftpClient", "rmStage: ${e.javaClass.simpleName}") }
                    }
                    try { channel.disconnect() } catch (e: Exception) { SafeLog.w("SftpClient", "disconnect", e) }
                    SshConnectionManager.releaseChannel(node)
                }
            } ?: run {
                if (error == null) error = "SFTP write timed out for $path"
                false
            }
            if (ok) SftpResult.Success else SftpResult.Failure(error ?: fallbackError)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            SftpResult.Failure(e.localizedMessage ?: fallbackError)
        } finally {
            if (staged) {
                withContext(NonCancellable) {
                    try {
                        val session = activeSession
                        if (session != null && session.isConnected) {
                            val rmChannel = session.openChannel("exec") as ChannelExec
                            try {
                                rmChannel.setCommand(
                                    "rm -f '$tempPath' 2>/dev/null; " +
                                        "find /tmp -maxdepth 1 -name '.od_stage_*' -user \"\$(id -un)\" -mmin +10 -delete 2>/dev/null || true"
                                )
                                rmChannel.connect(1_500)
                                var waitedMs = 0
                                while (!rmChannel.isClosed && waitedMs < 1_500) {
                                    delay(25)
                                    waitedMs += 25
                                }
                            } finally {
                                try { rmChannel.disconnect() } catch (e: Exception) { SafeLog.w("SftpClient", "rmDisconnect", e) }
                            }
                        }
                    } catch (e: Exception) {
                        SafeLog.w("SftpClient", "cleanupStage", e)
                    }
                }
            }
        }
    }

    /** Linux takes no argument of a command above 128 KB, and base64 needs a third more than the file. */
    private const val MAX_INLINE_BYTES = 64 * 1024

    internal enum class StagedCopy { DONE, FAILED, NO_SHELL }

    private const val STAGED_COPY_TIMEOUT_MS = 8_000L
    internal const val COPY_DONE = "od_copy_done"
    internal const val COPY_FAILED = "od_copy_failed"
    private const val DISK_FULL = "Not enough free space on the server. Nothing was saved."

    /**
     * `cat` writes into the existing file; `cp` with sudo is for files that only root may change. The source is opened
     * first: when it is already gone after a stalled connection, the shell must not have emptied the target yet.
     * A folder is refused, because `cp` would put the file into it. So is a file that does not fit on the disk: both
     * ways empty the old one first. File systems without a size, such as /sys, are not asked. A new file made with sudo
     * gets the usual mode, because the staged one can be read only by its owner.
     */
    internal fun stagedCopyCommand(tempPath: String, path: String): String {
        val source = shellQuote(tempPath)
        val target = shellQuote(path)
        val fits = "{ f=$target; [ -e $target ] || f=\$(dirname $target); " +
            "free=\$(df -Pk \"\$f\" 2>/dev/null | awk 'NR==2 && \$2>0 {print \$4}' 2>/dev/null); " +
            "new=\$(wc -c < $source); old=\$({ wc -c < $target; } 2>/dev/null || echo 0); " +
            "case \"\$free\" in ''|*[!0-9]*) true;; *) [ \$(((new - old) / 1024)) -lt \"\$free\" ] || { echo '$DISK_FULL' >&2; false; };; esac; }"
        val withSudo = "if sudo -n test -e $target 2>/dev/null; then sudo -n cp -- $source $target; " +
            "else sudo -n cp -- $source $target && { sudo -n chmod 644 $target 2>/dev/null || true; }; fi"
        return "if [ ! -d $target ] && [ -r $source ] && $fits && { { cat < $source > $target; } 2>/dev/null || $withSudo; }; then echo $COPY_DONE; else echo $COPY_FAILED; fi"
    }

    /** An account for file transfer only answers with neither word, sometimes even with exit code 0. */
    internal fun stagedCopyOutcome(result: SshCommandResult): StagedCopy = when {
        result.stdout.contains(COPY_DONE) -> StagedCopy.DONE
        result.stdout.contains(COPY_FAILED) || result.error != null -> StagedCopy.FAILED
        else -> StagedCopy.NO_SHELL
    }

    /**
     * JSch reads `*` and `?` in a path as wildcards, so deleting a file named `foo*` would delete `foo1` as well.
     * Use this for every path given to [ChannelSftp] except `mkdir`, which takes the name as it is.
     */
    internal fun literalPath(path: String): String = path.replace(WILDCARD_REGEX, "\\\\$0")

    private val WILDCARD_REGEX = Regex("[\\\\*?]")

    /**
     * Canonicalizes a remote POSIX path by collapsing duplicate slashes, rejecting NUL bytes,
     * and resolving `.` and `..` segments so traversal strings like `/tmp/..` or `/.` resolve
     * to `/` and are rejected by root-deletion guards.
     */
    internal fun normalizeSafeRemotePath(rawPath: String): String {
        // An absolute path comes from a listing, where a space at the end belongs to the name
        val trimmed = if (rawPath.startsWith("/")) rawPath else rawPath.trim()
        if (trimmed.isEmpty() || trimmed.indexOf('\u0000') >= 0) return ""
        val collapsed = trimmed.replace(MULTI_SLASH_REGEX, "/")
        val stack = ArrayDeque<String>()
        collapsed.split('/').forEach { seg ->
            when {
                seg.isEmpty() || seg == "." -> Unit
                seg == ".." -> if (stack.isNotEmpty()) stack.removeLast()
                else -> stack.addLast(seg)
            }
        }
        return if (stack.isEmpty()) "/" else "/" + stack.joinToString("/")
    }

    suspend fun createDirectoryResult(
        node: FleetNode,
        dirPath: String,
        context: Context? = null
    ): SftpResult = withContext(Dispatchers.IO) {
        val normalized = normalizeSafeRemotePath(dirPath)
        if (normalized.isEmpty() || normalized == "/") {
            return@withContext SftpResult.Failure("Invalid folder path")
        }
        var error: String? = null
        val ok = SshEngine.withSessionRetryTimeout(node, context, SFTP_OP_TIMEOUT_MS) { session ->
            SshConnectionManager.acquireChannel(node)
            var channel: ChannelSftp? = null
            try {
                val ch = session.openChannel("sftp") as ChannelSftp
                channel = ch
                ch.cancellable {
                    ch.connect(6_000)
                    ch.mkdir(normalized)
                }
                SshConnectionManager.recordActivity(node)
                true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                SafeLog.d("SftpClient", "L396: ${e.javaClass.simpleName}")
                val res = SshEngine.executeCommandTyped(
                    node = node,
                    command = createFolderCommand(normalized),
                    timeoutMs = 5_000L,
                    context = context
                )
                if (!res.isSuccess) {
                    error = res.stderr.trim().ifEmpty { res.failureReason("") }
                } else {
                    SshConnectionManager.recordActivity(node)
                }
                res.isSuccess
            } finally {
                try { channel?.disconnect() } catch (e: Exception) { SafeLog.w("SftpClient", "mkdirDisconnect", e) }
                SshConnectionManager.releaseChannel(node)
            }
        } ?: run {
            if (error == null) error = "SFTP mkdir timed out for $normalized"
            false
        }
        if (ok) SftpResult.Success else SftpResult.Failure(error?.takeIf { it.isNotEmpty() } ?: "Couldn't create $dirPath")
    }

    suspend fun createDirectory(
        node: FleetNode,
        dirPath: String,
        context: Context? = null
    ): Boolean = createDirectoryResult(node, dirPath, context).isSuccess

    private const val NAME_TAKEN = "A file or folder with this name already exists"

    /** Shell condition: something is at the quoted path [path], also a link that leads nowhere. */
    private fun exists(path: String): String =
        "{ test -e $path || test -L $path || sudo -n test -e $path || sudo -n test -L $path; } 2>/dev/null"

    /** Runs [command], then once more with sudo. When both fail, the last run prints the reason. */
    private fun withSudoFallback(command: String): String =
        "$command 2>/dev/null || sudo -n $command 2>/dev/null || $command"

    /** Without `-p`, which calls a folder that is already there a success. */
    internal fun createFolderCommand(path: String): String {
        val folder = shellQuote(path)
        return "if ${exists(folder)}; then echo '$NAME_TAKEN' >&2; exit 17; fi; ${withSudoFallback("mkdir -- $folder")}"
    }

    private const val NOT_FOUND =
        "Nothing was deleted, because the server has nothing with this name. If the name shows \uFFFD, the app cannot read it. Delete it in the terminal."

    /** `rm -f` calls it a success when nothing has this name, so that is checked first. */
    internal fun deleteCommand(path: String, isDirectory: Boolean): String {
        val target = shellQuote(path)
        return "if ! ${exists(target)}; then echo '$NOT_FOUND' >&2; exit 18; fi; " +
            withSudoFallback(if (isDirectory) "rm -rf -- $target" else "rm -f -- $target")
    }

    /** Never replaces anything at [newPath], also not a link that leads nowhere. */
    internal fun renameCommand(oldPath: String, newPath: String): String {
        val old = shellQuote(oldPath)
        val new = shellQuote(newPath)
        return "if ${exists(new)}; " +
            "then echo '$NAME_TAKEN' >&2; exit 17; fi; " +
            "mv -n -- $old $new 2>/dev/null || sudo -n mv -n -- $old $new"
    }

    private class NameTakenException : IllegalStateException(NAME_TAKEN)

    suspend fun renamePathResult(
        node: FleetNode,
        oldPath: String,
        newPath: String,
        context: Context? = null
    ): SftpResult = withContext(Dispatchers.IO) {
        val cleanOld = normalizeSafeRemotePath(oldPath)
        val cleanNew = normalizeSafeRemotePath(newPath)
        if (cleanOld.isEmpty() || cleanOld == "/" || cleanNew.isEmpty() || cleanNew == "/") {
            return@withContext SftpResult.Failure("Invalid rename path")
        }
        var error: String? = null
        val ok = SshEngine.withSessionRetryTimeout(node, context, SFTP_OP_TIMEOUT_MS) { session ->
            SshConnectionManager.acquireChannel(node)
            var channel: ChannelSftp? = null
            try {
                val ch = session.openChannel("sftp") as ChannelSftp
                channel = ch
                ch.cancellable {
                    ch.connect(6_000)
                    if (runCatching { ch.lstat(literalPath(cleanNew)) }.isSuccess) throw NameTakenException()
                    ch.rename(literalPath(cleanOld), literalPath(cleanNew))
                }
                SshConnectionManager.recordActivity(node)
                true
            } catch (e: CancellationException) {
                throw e
            } catch (e: NameTakenException) {
                error = NAME_TAKEN
                false
            } catch (e: Exception) {
                SafeLog.d("SftpClient", "L447: ${e.javaClass.simpleName}")
                val res = SshEngine.executeCommandTyped(
                    node = node,
                    command = renameCommand(cleanOld, cleanNew),
                    timeoutMs = 5_000L,
                    context = context
                )
                if (!res.isSuccess) {
                    error = res.failureReason("")
                } else {
                    SshConnectionManager.recordActivity(node)
                }
                res.isSuccess
            } finally {
                try { channel?.disconnect() } catch (e: Exception) { SafeLog.w("SftpClient", "renameDisconnect", e) }
                SshConnectionManager.releaseChannel(node)
            }
        } ?: run {
            if (error == null) error = "SFTP rename timed out for $cleanOld"
            false
        }
        if (ok) SftpResult.Success else SftpResult.Failure(error?.takeIf { it.isNotEmpty() } ?: "Rename failed for $oldPath")
    }

    suspend fun renamePath(
        node: FleetNode,
        oldPath: String,
        newPath: String,
        context: Context? = null
    ): Boolean = renamePathResult(node, oldPath, newPath, context).isSuccess

    suspend fun deletePathResult(
        node: FleetNode,
        targetPath: String,
        isDirectory: Boolean,
        context: Context? = null
    ): SftpResult = withContext(Dispatchers.IO) {
        val cleanTarget = normalizeSafeRemotePath(targetPath)
        require(cleanTarget.isNotEmpty() && cleanTarget != "/") { "Refusing to delete root path" }
        var error: String? = null
        val timeoutMs = if (isDirectory) DELETE_FOLDER_TIMEOUT_MS else SFTP_OP_TIMEOUT_MS
        val ok = SshEngine.withSessionRetryTimeout(node, context, timeoutMs) { session ->
            SshConnectionManager.acquireChannel(node)
            var channel: ChannelSftp? = null
            try {
                val ch = session.openChannel("sftp") as ChannelSftp
                channel = ch
                withTimeoutOrNull(SFTP_OP_TIMEOUT_MS) {
                    ch.cancellable {
                        ch.connect(6_000)
                        if (isDirectory) {
                            ch.rmdir(literalPath(cleanTarget))
                        } else {
                            ch.rm(literalPath(cleanTarget))
                        }
                    }
                } ?: throw IOException("SFTP delete timed out")
                SshConnectionManager.recordActivity(node)
                true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                SafeLog.d("SftpClient", "L499: ${e.javaClass.simpleName}")
                val res = SshEngine.executeCommandTyped(
                    node = node,
                    command = deleteCommand(cleanTarget, isDirectory),
                    timeoutMs = if (isDirectory) DELETE_FOLDER_TIMEOUT_MS else 5_000L,
                    context = context
                )
                if (!res.isSuccess) {
                    error = res.stderr.trim().ifEmpty { res.failureReason("") }
                } else {
                    SshConnectionManager.recordActivity(node)
                }
                res.isSuccess
            } finally {
                try { channel?.disconnect() } catch (e: Exception) { SafeLog.w("SftpClient", "deleteDisconnect", e) }
                SshConnectionManager.releaseChannel(node)
            }
        } ?: run {
            if (error == null) error = "Deleting $cleanTarget takes too long, so the app stopped waiting. The server may still be deleting it."
            false
        }
        if (ok) SftpResult.Success else SftpResult.Failure(error?.takeIf { it.isNotEmpty() } ?: "Delete failed for $targetPath")
    }

    suspend fun deletePath(
        node: FleetNode,
        targetPath: String,
        isDirectory: Boolean,
        context: Context? = null
    ): Boolean = deletePathResult(node, targetPath, isDirectory, context).isSuccess

    suspend fun downloadFileToLocal(
        node: FleetNode,
        remotePath: String,
        destFile: File,
        context: Context? = null
    ): Long = withContext(Dispatchers.IO) {
        val cleanRemotePath = normalizeSafeRemotePath(remotePath)
        require(cleanRemotePath.isNotEmpty() && cleanRemotePath != "/") { "Invalid SFTP download path" }
        // Outer cap is only a safety net; the copy below gets a budget sized from the remote file's length
        val bytesCopied = SshEngine.withSessionRetryTimeout(node, context, TRANSFER_MAX_TIMEOUT_MS) { session ->
            SshConnectionManager.acquireChannel(node)
            var channel: ChannelSftp? = null
            try {
                val sftpCh = session.openChannel("sftp") as ChannelSftp
                channel = sftpCh
                val remoteSize = withTimeoutOrNull(SFTP_OP_TIMEOUT_MS) {
                    sftpCh.cancellable {
                        sftpCh.connect(SshEngine.STRICT_TIMEOUT_MS)
                        // -1 = size unknown (stat refused); the copy then falls back to a fixed budget
                        runCatching { sftpCh.stat(literalPath(cleanRemotePath)).size }.getOrNull() ?: -1L
                    }
                } ?: throw RuntimeException("SFTP download timed out for $remotePath while opening the channel")
                val copyTimeoutMs = if (remoteSize >= 0) transferTimeoutMs(remoteSize) else UNKNOWN_SIZE_DOWNLOAD_TIMEOUT_MS
                destFile.parentFile?.mkdirs()
                val safePrefix = "sftp_${destFile.name.take(24).ifBlank { "dl" }}_"
                val partFile = File.createTempFile(safePrefix, ".part", destFile.parentFile)
                try {
                    val downloadedBytes = withTimeoutOrNull(copyTimeoutMs) {
                        sftpCh.cancellable {
                            sftpCh.get(literalPath(cleanRemotePath)).use { input ->
                                FileOutputStream(partFile).use { output ->
                                    val buf = ByteArray(8192)
                                    var total = 0L
                                    while (true) {
                                        ensureActive()
                                        val read = input.read(buf)
                                        if (read < 0) break
                                        if (read == 0) continue
                                        output.write(buf, 0, read)
                                        total += read
                                        SshConnectionManager.recordActivity(node)
                                    }
                                    // A read ended by the cancel watchdog must not be reported as a complete download
                                    ensureActive()
                                    output.flush()
                                    total
                                }
                            }
                        }
                    } ?: throw RuntimeException("SFTP download timed out for $remotePath after ${copyTimeoutMs}ms")
                    if (!partFile.renameTo(destFile)) {
                        partFile.copyTo(destFile, overwrite = true)
                    }
                    downloadedBytes
                } finally {
                    if (partFile.exists()) partFile.delete()
                }
            } finally {
                try { channel?.disconnect() } catch (e: Exception) { SafeLog.w("SftpClient", "downloadDisconnect", e) }
                SshConnectionManager.releaseChannel(node)
            }
        }
        bytesCopied ?: throw RuntimeException("SFTP download timed out for $remotePath")
    }
}
