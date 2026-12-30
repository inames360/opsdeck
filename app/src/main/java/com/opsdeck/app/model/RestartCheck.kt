package com.opsdeck.app.model

import android.content.Context
import com.opsdeck.app.ops.ServerTask
import kotlinx.coroutines.delay

/**
 * A restart can cut the SSH connection that waits for its answer: SSH may run through the very Xray that restarts. So a
 * lost answer is no failure yet; the server is asked again over a new connection.
 */
internal object RestartCheck {
    /** Docker alone waits up to 10 seconds for a container to stop. */
    val TIMEOUT_MS: Long = ServerTask.RESTART_XRAY.timeoutMs

    private const val WAIT_MS = 3_000L
    private const val TRIES = 3

    /** A start longer ago than this was not ours. */
    private const val JUST_NOW_SECONDS = 120L

    private val UP_SECONDS = Regex("^Up (\\d+) seconds?\\b")

    /** The state of the Xray that a restart picks, in the words of `docker ps`, also when it is a system service. */
    const val XRAY_STATUS: String =
        "S=$( (sudo -n docker ps --filter name=xray --format '{{.Status}}' 2>/dev/null || docker ps --filter name=xray --format '{{.Status}}' 2>/dev/null) | head -n1); " +
            "if [ -n \"\$S\" ]; then echo \"\$S\"; elif systemctl is-active --quiet xray; then " +
            "T=$(TZ=UTC LC_ALL=C systemctl show -p ActiveEnterTimestamp xray | cut -d= -f2-); " +
            "echo \"Up $(( $(date +%s) - $(date -d \"\$T\" +%s) )) seconds\"; fi"

    fun containerStatus(containerName: String): String {
        val filter = SshCommands.shellQuote("name=^/?${containerName.trim().replace(".", "\\.")}$")
        return "sudo -n docker ps -a --filter $filter --format '{{.Status}}' 2>/dev/null || docker ps -a --filter $filter --format '{{.Status}}'"
    }

    /** The command was sent, but the connection ended or the time ran out before its exit code came. */
    fun isAnswerLost(result: SshCommandResult): Boolean =
        result.exitCode == -1 && (result.error == null || result.error.startsWith("ERROR: Command timed out"))

    fun hasJustStarted(status: String): Boolean {
        val text = status.trim()
        if (text.startsWith("Up Less than a second") || text.startsWith("Up About a minute")) return true
        val seconds = UP_SECONDS.find(text)?.groupValues?.get(1)?.toLongOrNull() ?: return false
        return seconds <= JUST_NOW_SECONDS
    }

    fun hasStopped(status: String): Boolean = status.trim().startsWith("Exited")

    /** What to tell the user when the answer was lost and the server did not confirm either. */
    fun failureText(result: SshCommandResult): String =
        if (result.exitCode == -1 && result.error == null) "The connection ended before an answer came. Check the node before you try again"
        else result.toLegacyString().removePrefix("ERROR:").trim()

    /** Asks for [statusCommand] until [isDone] or the tries run out. */
    suspend fun confirm(
        ssh: SshSessionGateway,
        node: FleetNode,
        statusCommand: String,
        context: Context,
        isDone: (String) -> Boolean
    ): Boolean {
        repeat(TRIES) {
            delay(WAIT_MS)
            ssh.clearNetworkBackoff(node)
            val answer = ssh.executeCommandTyped(node, statusCommand, 10_000L, context, idempotent = true)
            if (answer.isSuccess && isDone(answer.stdout)) return true
        }
        return false
    }
}
