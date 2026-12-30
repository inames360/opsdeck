package com.opsdeck.app.model

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

/** The editor would change every byte it cannot show, so such a file is not opened. */
class NotTextException : IllegalStateException("This file is not UTF-8 text, and saving it here would damage it. Use Download instead")

/** Rules for files on a server: their paths, the time they may take and the shell commands used where SFTP cannot do it. */
object RemoteFiles {
    fun decodeText(bytes: ByteArray): String = try {
        Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes)).toString()
    } catch (e: CharacterCodingException) {
        throw NotTextException().apply { initCause(e) }
    }

    private const val TRANSFER_BASE_TIMEOUT_MS = 10_000L
    /** About 0.25 Mbit/s. A connection that is dead ends earlier through the SSH keepalive. */
    private const val TRANSFER_BYTES_PER_EXTRA_SECOND = 32L * 1024L
    private const val TRANSFER_MAX_TIMEOUT_MS = 120L * 60_000L

    /** Transfer budget sized by payload: 10 s base + 1 s per 32 KB, capped at 2 hours. Excludes login. */
    fun transferTimeoutMs(bytes: Long): Long {
        val extraSeconds = bytes.coerceAtLeast(0L) / TRANSFER_BYTES_PER_EXTRA_SECOND
        return (TRANSFER_BASE_TIMEOUT_MS + extraSeconds * 1_000L).coerceAtMost(TRANSFER_MAX_TIMEOUT_MS)
    }

    /** Lines of "mode in hex, size, ./name" to the mode and size for each name. */
    fun parseLinkTargets(output: String): Map<String, Pair<Int, Long>> = output.lineSequence().mapNotNull { line ->
        val parts = line.split(' ', limit = 3)
        val mode = parts[0].toIntOrNull(16)
        val size = parts.getOrNull(1)?.toLongOrNull()
        if (parts.size < 3 || mode == null || size == null) null else parts[2].removePrefix("./") to (mode to size)
    }.toMap()

    enum class StagedCopy { DONE, FAILED, NO_SHELL }

    const val COPY_DONE = "od_copy_done"
    const val COPY_FAILED = "od_copy_failed"
    private const val DISK_FULL = "Not enough free space on the server. Nothing was saved."

    /**
     * `cat` writes into the existing file; `cp` with sudo is for files that only root may change. The source is opened
     * first: when it is already gone after a stalled connection, the shell must not have emptied the target yet.
     * A folder is refused, because `cp` would put the file into it. So is a file that does not fit on the disk: both
     * ways empty the old one first. File systems without a size, such as /sys, are not asked. A new file made with sudo
     * gets the usual mode, because the staged one can be read only by its owner.
     */
    fun stagedCopyCommand(tempPath: String, path: String): String {
        val source = SshRoutingPolicy.shellQuote(tempPath)
        val target = SshRoutingPolicy.shellQuote(path)
        val fits = "{ f=$target; [ -e $target ] || f=\$(dirname $target); " +
            "free=\$(df -Pk \"\$f\" 2>/dev/null | awk 'NR==2 && \$2>0 {print \$4}' 2>/dev/null); " +
            "new=\$(wc -c < $source); old=\$({ wc -c < $target; } 2>/dev/null || echo 0); " +
            "case \"\$free\" in ''|*[!0-9]*) true;; *) [ \$(((new - old) / 1024)) -lt \"\$free\" ] || { echo '$DISK_FULL' >&2; false; };; esac; }"
        val withSudo = "if sudo -n test -e $target 2>/dev/null; then sudo -n cp -- $source $target; " +
            "else sudo -n cp -- $source $target && { sudo -n chmod 644 $target 2>/dev/null || true; }; fi"
        return "if [ ! -d $target ] && [ -r $source ] && $fits && { { cat < $source > $target; } 2>/dev/null || $withSudo; }; then echo $COPY_DONE; else echo $COPY_FAILED; fi"
    }

    /** An account for file transfer only answers with neither word, sometimes even with exit code 0. */
    fun stagedCopyOutcome(result: SshResult): StagedCopy = when {
        result.stdout.contains(COPY_DONE) -> StagedCopy.DONE
        result.stdout.contains(COPY_FAILED) || result is SshResult.Failure -> StagedCopy.FAILED
        else -> StagedCopy.NO_SHELL
    }

    /**
     * JSch reads `*` and `?` in a path as wildcards, so deleting a file named `foo*` would delete `foo1` as well.
     * Use this for every path given to the SFTP channel of JSch except `mkdir`, which takes the name as it is.
     */
    fun literalPath(path: String): String = path.replace(WILDCARD_REGEX, "\\\\$0")

    private val WILDCARD_REGEX = Regex("[\\\\*?]")

    private val MULTI_SLASH_REGEX = Regex("/+")

    /**
     * Canonicalizes a remote POSIX path by collapsing duplicate slashes, rejecting NUL bytes,
     * and resolving `.` and `..` segments so traversal strings like `/tmp/..` or `/.` resolve
     * to `/` and are rejected by root-deletion guards.
     */
    fun normalizeSafeRemotePath(rawPath: String): String {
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

    const val NAME_TAKEN = "A file or folder with this name already exists"

    /** Shell condition: something is at the quoted path [path], also a link that leads nowhere. */
    private fun exists(path: String): String =
        "{ test -e $path || test -L $path || sudo -n test -e $path || sudo -n test -L $path; } 2>/dev/null"

    /** Runs [command], then once more with sudo. When both fail, the last run prints the reason. */
    private fun withSudoFallback(command: String): String =
        "$command 2>/dev/null || sudo -n $command 2>/dev/null || $command"

    /** Without `-p`, which calls a folder that is already there a success. */
    fun createFolderCommand(path: String): String {
        val folder = SshRoutingPolicy.shellQuote(path)
        return "if ${exists(folder)}; then echo '$NAME_TAKEN' >&2; exit 17; fi; ${withSudoFallback("mkdir -- $folder")}"
    }

    private const val NOT_FOUND =
        "Nothing was deleted, because the server has nothing with this name. If the name shows \uFFFD, the app cannot read it. Delete it in the terminal."

    /** `rm -f` calls it a success when nothing has this name, so that is checked first. */
    fun deleteCommand(path: String, isDirectory: Boolean): String {
        val target = SshRoutingPolicy.shellQuote(path)
        return "if ! ${exists(target)}; then echo '$NOT_FOUND' >&2; exit 18; fi; " +
            withSudoFallback(if (isDirectory) "rm -rf -- $target" else "rm -f -- $target")
    }

    /** Never replaces anything at [newPath], also not a link that leads nowhere. */
    fun renameCommand(oldPath: String, newPath: String): String {
        val old = SshRoutingPolicy.shellQuote(oldPath)
        val new = SshRoutingPolicy.shellQuote(newPath)
        return "if ${exists(new)}; " +
            "then echo '$NAME_TAKEN' >&2; exit 17; fi; " +
            "mv -n -- $old $new 2>/dev/null || sudo -n mv -n -- $old $new"
    }
}
