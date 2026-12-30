package com.opsdeck.app.model

import com.jcraft.jsch.Session
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** One server and how to log in to it. */
internal class SshTarget(
    val node: FleetNode,
    val user: String,
    val endpoints: List<SshEndpoint>,
    val credentials: SshCredentials,
    /** Counts the changes of the credentials. A login with old ones must not open a session. */
    val generation: Long = 0L,
    /** Only servers whose key is saved. */
    val isStrict: Boolean = false,
    val knownServer: (SshEndpoint) -> SshKnownServer? = { null },
    val onTrustNewHost: (String) -> Unit = {}
)

/** A session that is logged in, and the way it took. */
internal class SshLink(val session: Session, val endpoint: SshEndpoint, val sockets: SshSocketFactory)

/**
 * One login: tries the addresses of the server one after the other. Cancelling [run] closes the socket at once, so
 * nobody has to wait for a server that does not answer.
 */
internal class SshLogin(
    private val target: SshTarget,
    private val key: String,
    private val keepAliveMs: Int,
    private val log: (event: String, detail: String) -> Unit
) {
    private val failures = mutableListOf<String>()
    private var isRefused = false
    private var isKeyChanged = false
    private var isOnlyNetwork = true

    /** False when no SSH server answered at all, so it saw no login either. */
    var hasReachedServer = false
        private set

    val problems: String get() = failures.joinToString("; ")

    val failureKind: SshFailureKind
        get() = when {
            isRefused -> SshFailureKind.AUTH
            isOnlyNetwork -> SshFailureKind.NETWORK
            else -> SshFailureKind.OTHER
        }

    /** Null when no address let the app in; [failure] then says why. */
    suspend fun run(): SshLink? {
        for ((index, endpoint) in target.endpoints.withIndex()) {
            currentCoroutineContext().ensureActive()
            if (index == 0) {
                log("SSH_ROUTE_PRIMARY", "$key attempting primary endpoint $endpoint")
            } else {
                log("SSH_ROUTE_FALLBACK", "$key falling back to endpoint $endpoint")
            }
            connect(endpoint, hasFallback = index < target.endpoints.lastIndex)?.let { return it }
            // Every route reaches the same sshd with the same credentials; trying the next would be one more failed login
            if (isRefused) return null
        }
        return null
    }

    fun failure(retryInMs: Long): SshResult.Failure {
        val text = "SSH login failed for ${target.user}@${target.node.hostname}. $problems. " +
            "Next attempt allowed in ${SshPolicy.seconds(retryInMs)}."
        return when {
            isRefused -> SshResult.LoginRefused(text)
            isKeyChanged -> SshResult.HostKeyChanged(text)
            isOnlyNetwork -> SshResult.NoRoute(text)
            else -> SshResult.Failed(text)
        }
    }

    private suspend fun connect(endpoint: SshEndpoint, hasFallback: Boolean): SshLink? {
        val startedNanos = System.nanoTime()
        val session = SshJsch.createSession(
            target.user, endpoint.host, endpoint.port, target.credentials, target.isStrict,
            target.knownServer(endpoint), onHostKeyEvent = log, onTrustNewHost = target.onTrustNewHost
        )
        val sockets = SshSocketFactory(if (hasFallback) FALLBACK_TCP_TIMEOUT_MS else CONNECT_TIMEOUT_MS)
        try {
            runWithCancelCleanup(onCancel = sockets::abort) {
                SshJsch.connect(session, target.credentials, sockets, CONNECT_TIMEOUT_MS, keepAliveMs)
            }
        } catch (e: CancellationException) {
            if (sockets.hasConnected) hasReachedServer = true
            SshJsch.disconnect(session)
            throw e
        } catch (e: Exception) {
            remember(e, session, endpoint, startedNanos)
            return null
        }
        hasReachedServer = true
        if (sockets.viaVpn) log("SSH_VIA_VPN", "${session.host}:${session.port} goes through the VPN")
        log("SSH_CONNECT_SUCCESS", "$key via $endpoint in ${SshPolicy.elapsedMs(startedNanos)}ms")
        return SshLink(session, endpoint, sockets)
    }

    private fun remember(e: Exception, session: Session, endpoint: SshEndpoint, startedNanos: Long) {
        val kind = SshPolicy.classify(e)
        val reason = SshJsch.failureReason(session, e)
        failures += "$endpoint: $reason"
        log("SSH_CONNECT_FAILED", "$key via $endpoint kind=$kind after ${SshPolicy.elapsedMs(startedNanos)}ms: $reason")
        if (kind == SshFailureKind.AUTH) isRefused = true
        if (kind != SshFailureKind.NETWORK) isOnlyNetwork = false
        if (SshJsch.isHostKeyChange(session)) isKeyChanged = true
        if (!SshPolicy.neverReachedServer(e)) hasReachedServer = true
    }

    private companion object {
        const val CONNECT_TIMEOUT_MS = 10_000
        /** Bounds only the TCP connect of a route that has a fallback; the SSH handshake always gets [CONNECT_TIMEOUT_MS]. */
        const val FALLBACK_TCP_TIMEOUT_MS = 3_000
    }
}
