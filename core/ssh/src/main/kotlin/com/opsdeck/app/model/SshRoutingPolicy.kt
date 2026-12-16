package com.opsdeck.app.model

import java.io.EOFException
import java.io.FileNotFoundException
import java.net.SocketException

/**
 * Pure SSH routing, port fallback, shell-quoting, and dead-session classification policy.
 *
 * Extracted from SshEngine so routing and failure-classification rules are stateless,
 * pure-JVM, and independently testable without JSch or Android Context dependencies.
 */
object SshRoutingPolicy {

    /** POSIX single-quote escaping safe for remote shell arguments. */
    fun shellQuote(raw: String): String = "'" + raw.replace("'", "'\\''") + "'"

    /**
     * Orders a node's candidate host addresses based on [routingMode] and whether
     * OpsDeck's own VpnService is currently connected (which revokes Tailscale TUN on Android).
     */
    fun candidateHosts(
        tailscaleIp: String,
        publicIp: String,
        routingMode: String,
        appVpnConnected: Boolean
    ): List<String> = when (routingMode) {
        "tailscale" -> listOf(tailscaleIp).filter { it.isNotBlank() }
            .ifEmpty { listOf(publicIp).filter { it.isNotBlank() } }
        "public" -> listOf(publicIp).filter { it.isNotBlank() }
            .ifEmpty { listOf(tailscaleIp).filter { it.isNotBlank() } }
        else -> if (appVpnConnected) {
            listOf(publicIp, tailscaleIp).filter { it.isNotBlank() }.distinct()
        } else {
            listOf(tailscaleIp, publicIp).filter { it.isNotBlank() }.distinct()
        }
    }

    /**
     * Returns a node's candidate SSH ports on [host], adding port 22 fallback only on
     * Tailscale IPs for hosts configured in [tailscalePort22FallbackHosts].
     */
    fun candidatePorts(
        hostname: String,
        tailscaleIp: String,
        sshPort: Int,
        host: String,
        tailscalePort22FallbackHosts: Collection<String>
    ): List<Int> {
        return if (tailscalePort22FallbackHosts.any { it.equals(hostname, ignoreCase = true) } &&
            host == tailscaleIp
        ) {
            listOf(sshPort, 22).distinct()
        } else {
            listOf(sshPort)
        }
    }

    /**
     * True only for SSH transport failures that mean the shared pooled session is gone.
     * Local file-system errors (e.g. [FileNotFoundException]) must never tear down the shared session.
     */
    fun isDeadSessionError(e: Throwable): Boolean {
        val chain = generateSequence(e) { it.cause }.take(8).toList()
        if (chain.first() is FileNotFoundException) return false
        if (chain.any { it is SocketException || it is EOFException }) return true
        return chain.any { t ->
            val msg = (t.message ?: t.localizedMessage ?: "").lowercase()
            msg.contains("session is down") ||
                msg.contains("socket closed") ||
                msg.contains("socket is closed") ||
                msg.contains("broken pipe") ||
                msg.contains("connection reset") ||
                msg.contains("connection closed") ||
                msg.contains("inputstream is closed") ||
                msg.contains("timeout: socket is not established") ||
                msg.contains("ssh_msg_disconnect") ||
                msg.contains("channel is not opened") ||
                msg.contains("end of io stream read") ||
                msg.contains("session is not connected") ||
                msg.contains("packet corrupt")
        }
    }
}
