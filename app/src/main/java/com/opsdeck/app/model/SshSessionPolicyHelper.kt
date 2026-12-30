package com.opsdeck.app.model

import com.jcraft.jsch.Session
import com.jcraft.jsch.SocketFactory
import java.io.FilterInputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.Collections
import java.util.Properties
import java.util.WeakHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.launch

/**
 * Pure SSH failure classification, exponential backoff, JSch session configuration,
 * TCP connect-timeout socket factory, and main-thread-safe disconnect helpers
 * extracted from [SshConnectionManager].
 */
internal object SshSessionPolicyHelper {

    fun exponential(baseMs: Long, failures: Int, maxMs: Long): Long =
        (baseMs shl (failures - 1).coerceIn(0, 20)).coerceAtMost(maxMs)

    fun backoffMessage(
        target: String,
        isAuthFailure: Boolean,
        consecutiveFailures: Int,
        lastError: String?,
        waitMs: Long
    ): String = if (isAuthFailure) {
        "SSH login rejected for $target; retries paused for ${seconds(waitMs)} to avoid tripping the server's " +
            "brute-force protection. Save corrected credentials in Settings > SSH sign-in to retry now. Last error: $lastError"
    } else {
        "SSH to $target paused after $consecutiveFailures failed attempt(s); retrying in ${seconds(waitMs)}. " +
            "Last error: $lastError"
    }

    fun classify(e: Throwable): SshConnectionManager.FailureKind {
        val chain = generateSequence(e) { it.cause }.take(8).toList()
        val text = chain.mapNotNull { it.message }.joinToString(" ").lowercase()
        return when {
            text.contains("auth fail") || text.contains("auth cancel") -> SshConnectionManager.FailureKind.AUTH
            chain.any {
                it is ConnectException || it is SocketTimeoutException || it is UnknownHostException || it is NoRouteToHostException
            } || text.contains("connection refused") || text.contains("timed out") || text.contains("timeout") ||
                text.contains("network is unreachable") -> SshConnectionManager.FailureKind.NETWORK
            else -> SshConnectionManager.FailureKind.OTHER
        }
    }

    /** The connection itself was refused or had no way there. A time-out does not tell, so it counts as reached. */
    fun neverReachedServer(e: Throwable): Boolean = generateSequence(e) { it.cause }.take(8).any {
        it is ConnectException || it is UnknownHostException || it is NoRouteToHostException
    }

    /** False when the phone already knows that the connection is gone. */
    fun takesKeepAlive(session: Session): Boolean = try {
        session.sendKeepAliveMsg()
        true
    } catch (e: Exception) {
        SafeLog.d("SshSessionPolicyHelper", "takesKeepAlive: ${e.javaClass.simpleName}")
        false
    }

    fun sessionConfig(credentials: SshCredentials): Properties = Properties().apply {
        put("StrictHostKeyChecking", "yes")
        val hasKey = credentials.privateKey.isNotBlank()
        val hasPassword = credentials.password.isNotEmpty()
        put(
            "PreferredAuthentications",
            when {
                hasKey && hasPassword -> "publickey,password,keyboard-interactive"
                hasKey -> "publickey"
                else -> "password,keyboard-interactive"
            }
        )
        put("MaxAuthTries", "1")
    }

    fun disconnectSessionSafely(session: Session) {
        val isMainThread = runCatching {
            val mainLooper = android.os.Looper.getMainLooper()
            mainLooper != null && android.os.Looper.myLooper() == mainLooper
        }.getOrDefault(false)
        if (isMainThread) {
            SshEngine.ioCleanupScope.launch {
                try {
                    session.disconnect()
                } catch (e: Exception) {
                    SafeLog.w("SshConnectionManager", "catch", e)
                }
            }
        } else {
            try {
                session.disconnect()
            } catch (e: Exception) {
                SafeLog.w("SshConnectionManager", "catch", e)
            }
        }
    }

    fun elapsedMs(startedNanos: Long): Long = (System.nanoTime() - startedNanos) / 1_000_000

    /**
     * Sliding-window login budget: drops starts older than [windowNanos], then returns how many ms to wait before
     * another login fits under [limit], or null when one fits now. The caller records the new start itself.
     */
    fun budgetWaitMs(starts: ArrayDeque<Long>, nowNanos: Long, windowNanos: Long, limit: Int): Long? {
        while (starts.isNotEmpty() && nowNanos - starts.first() >= windowNanos) starts.removeFirst()
        if (starts.size < limit) return null
        return ((starts.first() + windowNanos - nowNanos) / 1_000_000).coerceAtLeast(1L)
    }

    fun seconds(ms: Long): String = if (ms >= 120_000L) "${ms / 60_000} min" else "${(ms + 999) / 1000}s"

    /**
     * Bounds TCP connect only so an unreachable route falls back fast while slow handshakes still finish.
     * One per session: [SshVpnDialer] may have read ahead, so the session has to use its stream.
     */
    class TcpSocketFactory(private val connectTimeoutMs: Int) : SocketFactory {
        @Volatile
        private var dialed: SshVpnDialer.Dialed? = null

        val viaVpn: Boolean get() = dialed?.viaVpn == true

        private val received = AtomicLong()
        /** Bytes that came from the server so far. Only an answer makes this grow; an open socket does not. */
        val receivedBytes: Long get() = received.get()

        override fun createSocket(host: String, port: Int): Socket =
            SshVpnDialer.dial(host, port, connectTimeoutMs).also { dialed = it }.socket

        override fun getInputStream(socket: Socket): InputStream =
            CountingInput(dialed?.takeIf { it.socket === socket }?.input ?: socket.getInputStream(), received)
        override fun getOutputStream(socket: Socket): OutputStream = socket.getOutputStream()
    }

    private class CountingInput(input: InputStream, private val count: AtomicLong) : FilterInputStream(input) {
        override fun read(): Int = super.read().also { if (it >= 0) count.incrementAndGet() }
        override fun read(b: ByteArray, off: Int, len: Int): Int =
            super.read(b, off, len).also { if (it > 0) count.addAndGet(it.toLong()) }
    }

    /** The sockets of the sessions opened here. The keys are weak, so a closed session does not stay in memory. */
    private val socketsOf = Collections.synchronizedMap(WeakHashMap<Session, TcpSocketFactory>())

    /** Bytes [session] has got from its server, or null when it was not opened here. */
    fun receivedBytes(session: Session): Long? = socketsOf[session]?.receivedBytes

    fun createSession(
        user: String,
        host: String,
        port: Int,
        credentials: SshCredentials,
        isStrict: Boolean,
        server: SshKnownServer? = null,
        onTrustNewHost: (String) -> Unit
    ): Session {
        val client = credentials.createClient(
            strictChecking = isStrict,
            onTrustNewHost = onTrustNewHost
        )
        (client.hostKeyRepository as? TofuHostKeyRepository)?.server = server
        return client.getSession(user, host, port)
    }

    /** Why a login failed. JSch only says that a key changed, not that it was compared with the one of another address. */
    fun failureReason(session: Session, e: Exception): String {
        val previous = (session.hostKeyRepository as? TofuHostKeyRepository)?.differsFrom
            ?: return e.localizedMessage ?: e.javaClass.simpleName
        return "The server at this new address does not have the SSH key saved for $previous. If you moved or reinstalled " +
            "it, remove the key of $previous in Settings > SSH sign-in. If not, someone may be intercepting the connection"
    }

    fun connectPreparedSession(
        session: Session,
        credentials: SshCredentials,
        tcpConnectTimeoutMs: Int,
        sessionConnectTimeoutMs: Int
    ): Session {
        try {
            session.setConfig(sessionConfig(credentials))
            if (credentials.password.isNotEmpty()) {
                session.setPassword(credentials.password.toByteArray(Charsets.UTF_8))
            }
            val sockets = TcpSocketFactory(tcpConnectTimeoutMs)
            session.setSocketFactory(sockets)
            socketsOf[session] = sockets
            session.timeout = sessionConnectTimeoutMs
            session.connect(sessionConnectTimeoutMs)
            (session.hostKeyRepository as? TofuHostKeyRepository)?.onLoggedIn()
            session.timeout = 0
            session.serverAliveInterval = keepAliveIntervalMs(SshEngine.isAppInForeground)
            session.serverAliveCountMax = 2
            if (sockets.viaVpn) SshConnectionManager.log("SSH_VIA_VPN", "${session.host}:${session.port} goes through the VPN")
            return session
        } catch (e: Exception) {
            SshVpnDialer.forgetDirect(session.host, session.port)
            try {
                session.disconnect()
            } catch (closeErr: Exception) {
                SafeLog.w("SshSessionPolicyHelper", "disconnectFailedSession", closeErr)
            }
            throw e
        }
    }

    /**
     * Each keepalive wakes the radio. In the background only a session that is in use stays open, and four minutes is
     * still inside the usual five-minute NAT timeout.
     */
    internal fun keepAliveIntervalMs(isAppInForeground: Boolean): Int = if (isAppInForeground) 45_000 else 240_000

    fun computeNextIdleCheckDelayMs(
        activeActivityPairs: List<Pair<Long, Long>>,
        maxIdleMs: Long,
        nowNanos: Long,
        nowEpochMs: Long
    ): Long {
        if (maxIdleMs <= 0L || activeActivityPairs.isEmpty()) return 300_000L
        var earliestRemainingMs = 30_000L
        activeActivityPairs.forEach { (lastNanos, lastEpochMs) ->
            val elapsedNanosMs = ((nowNanos - lastNanos).coerceAtLeast(0L)) / 1_000_000L
            val elapsedWallMs = if (lastEpochMs > 0L) (nowEpochMs - lastEpochMs).coerceAtLeast(0L) else 0L
            val effectiveElapsedMs = maxOf(elapsedNanosMs, elapsedWallMs)
            val remainingMs = (maxIdleMs - effectiveElapsedMs).coerceAtLeast(1_000L)
            if (remainingMs < earliestRemainingMs) {
                earliestRemainingMs = remainingMs
            }
        }
        return earliestRemainingMs
    }

    fun logEvent(tag: String, event: String, line: String) {
        when (event) {
            "SSH_CONNECT_FAILED", "SSH_RETRY", "SSH_THROTTLED", "SSH_BACKOFF_ACTIVE" -> SafeLog.w(tag, line)
            else -> SafeLog.i(tag, line)
        }
    }
}
