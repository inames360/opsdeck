package com.opsdeck.app.model

/** What became of one command on a server. */
sealed class SshResult {

    /**
     * The command ran. An [exitCode] of -1 says that the connection ended before the server told how it went. What a
     * command prints never decides that: a log line may well start with "ERROR".
     */
    data class Output(
        override val stdout: String,
        override val stderr: String = "",
        override val exitCode: Int = 0
    ) : SshResult()

    /** The command did not run, or nobody knows how it went on. [reason] is written for the user. */
    sealed class Failure : SshResult() {
        abstract val reason: String
        override val stdout: String get() = ""
        override val stderr: String get() = ""
        override val exitCode: Int get() = -1
    }

    /** The server answered and did not accept the user, the key or the password. */
    data class LoginRefused(override val reason: String) : Failure()

    /** The app itself waits before it logs in again. [afterRefusal] when the server refused the last login. */
    data class LoginPaused(override val reason: String, val retryInMs: Long, val afterRefusal: Boolean) : Failure()

    /** The server does not show the key that is saved for it. */
    data class HostKeyChanged(override val reason: String) : Failure()

    /** No address of the server answered. */
    data class NoRoute(override val reason: String) : Failure()

    /** The command was sent, but its time ran out. */
    data class TimedOut(override val reason: String) : Failure()

    data class Failed(override val reason: String) : Failure()

    abstract val stdout: String
    abstract val stderr: String
    abstract val exitCode: Int

    val isSuccess: Boolean get() = this is Output && exitCode == 0

    /** Why it did not work, for the user. Empty after a success. */
    val problem: String
        get() = when (this) {
            is Failure -> reason
            is Output -> if (exitCode == 0) "" else "Remote command exited $exitCode: ${stderr.ifEmpty { stdout }}"
        }

    /** What the command itself complained about, or why it did not run. */
    val complaint: String get() = if (this is Failure) reason else stderr

    /** For places that only show the result. Ask [isSuccess] whether it worked, not this text. */
    fun asText(): String = if (isSuccess) stdout.ifEmpty { stderr } else "ERROR: $problem"
}

/** Thrown when there is no session to a server. [failure] says why. */
open class SshLoginException(val failure: SshResult.Failure, cause: Throwable? = null) : IllegalStateException(failure.reason, cause)

/** [fallback] is for exceptions without a text. */
fun Throwable.asSshFailure(fallback: String): SshResult.Failure =
    (this as? SshLoginException)?.failure ?: SshResult.Failed(localizedMessage ?: fallback)
