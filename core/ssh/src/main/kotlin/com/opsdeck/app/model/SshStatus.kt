package com.opsdeck.app.model

enum class SshConnectionState { IDLE, CONNECTING, CONNECTED, BACKOFF, AUTH_LOCKED }

enum class SshFailureKind { NETWORK, AUTH, OTHER }

/** How the app stands with one server. */
data class SshServerStatus(
    val state: SshConnectionState,
    val endpoint: String?,
    val consecutiveFailures: Int,
    val lastFailureKind: SshFailureKind?,
    val lastError: String?,
    val retryInMs: Long,
    val reuseCount: Int = 0,
    val lastActivityEpochMs: Long = 0L
)

/** Snapshot of fleet-wide SSH pool state for UI status indicators ("SSH Connected", "SSH Reusing Session", "SSH Disconnected"). */
data class SshPoolSummary(
    val connectedSessions: Int,
    val reusedSessions: Int,
    val totalReuseCount: Int
) {
    val statusLabel: String
        get() = when {
            connectedSessions <= 0 -> "SSH Disconnected"
            totalReuseCount > 0 -> "SSH Reusing Session ($connectedSessions)"
            else -> "SSH Connected ($connectedSessions)"
        }
}

/** One route to a server (Tailscale or public address) and port. */
data class SshEndpoint(val host: String, val port: Int) {
    override fun toString() = "$host:$port"
}
