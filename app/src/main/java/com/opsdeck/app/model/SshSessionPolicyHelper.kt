package com.opsdeck.app.model

import com.jcraft.jsch.Session
import com.jcraft.jsch.SocketFactory
import java.io.FilterInputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.Socket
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
            session.serverAliveInterval = SshPolicy.keepAliveIntervalMs(SshEngine.isAppInForeground)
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

    fun logEvent(tag: String, event: String, line: String) {
        when (event) {
            "SSH_CONNECT_FAILED", "SSH_RETRY", "SSH_THROTTLED", "SSH_BACKOFF_ACTIVE" -> SafeLog.w(tag, line)
            else -> SafeLog.i(tag, line)
        }
    }
}
