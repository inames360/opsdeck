package com.opsdeck.app.model

import android.content.Context

/**
 * Clean, unit-testable SSH command execution abstraction.
 * Enables injecting fake SSH transports in unit tests and feature ViewModels.
 */
interface SshCommandRunner {
    suspend fun run(
        node: FleetNode,
        command: String,
        timeoutMs: Long = SshPool.STRICT_TIMEOUT_MS.toLong(),
        context: Context? = null,
        idempotent: Boolean = false
    ): SshResult
}

/** Runs the commands with an [SshPool]. */
internal class PooledCommandRunner(private val ssh: SshPool) : SshCommandRunner {
    override suspend fun run(
        node: FleetNode,
        command: String,
        timeoutMs: Long,
        context: Context?,
        idempotent: Boolean
    ): SshResult = ssh.commands.run(node, command, timeoutMs, idempotent)
}
