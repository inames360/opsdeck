package com.opsdeck.app.model

import android.content.Context

/**
 * Clean, unit-testable SSH command execution abstraction decoupled from [SshEngine] singleton state.
 * Enables injecting fake SSH transports in unit tests and feature ViewModels.
 */
interface SshCommandRunner {
    suspend fun run(
        node: FleetNode,
        command: String,
        timeoutMs: Long = SshEngine.STRICT_TIMEOUT_MS.toLong(),
        context: Context? = null,
        idempotent: Boolean = false
    ): SshCommandResult
}

/** Default production implementation backed by [SshEngine.executeCommandTyped]. */
object SshEngineCommandRunner : SshCommandRunner {
    override suspend fun run(
        node: FleetNode,
        command: String,
        timeoutMs: Long,
        context: Context?,
        idempotent: Boolean
    ): SshCommandResult = SshEngine.executeCommandTyped(
        node = node,
        command = command,
        timeoutMs = timeoutMs,
        context = context,
        idempotent = idempotent
    )
}
