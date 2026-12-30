package com.opsdeck.app.model

import com.jcraft.jsch.Session
import java.util.Properties

/** What the app asks of a JSch session. It keeps nothing. */
internal object SshJsch {
    private const val TAG = "SshJsch"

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

    /** Reads the key, so a broken one fails here and not at the server. */
    fun createSession(
        user: String,
        host: String,
        port: Int,
        credentials: SshCredentials,
        isStrict: Boolean,
        server: SshKnownServer? = null,
        onHostKeyEvent: (event: String, detail: String) -> Unit = { _, _ -> },
        onTrustNewHost: (String) -> Unit
    ): Session {
        val client = credentials.createClient(
            strictChecking = isStrict,
            onTrustNewHost = onTrustNewHost
        )
        (client.hostKeyRepository as? TofuHostKeyRepository)?.let {
            it.server = server
            it.onEvent = onHostKeyEvent
        }
        return client.getSession(user, host, port)
    }

    /** Logs in. After a failure the session is closed. */
    fun connect(session: Session, credentials: SshCredentials, sockets: SshSocketFactory, timeoutMs: Int, keepAliveMs: Int) {
        try {
            session.setConfig(sessionConfig(credentials))
            if (credentials.password.isNotEmpty()) {
                session.setPassword(credentials.password.toByteArray(Charsets.UTF_8))
            }
            session.setSocketFactory(sockets)
            session.timeout = timeoutMs
            session.connect(timeoutMs)
            (session.hostKeyRepository as? TofuHostKeyRepository)?.onLoggedIn()
            session.timeout = 0
            session.serverAliveInterval = keepAliveMs
            session.serverAliveCountMax = 2
        } catch (e: Exception) {
            // A login that the app itself cancelled says nothing about the way to the server
            if (!sockets.isAborted) SshVpnDialer.forgetDirect(session.host, session.port)
            disconnect(session)
            throw e
        }
    }

    fun disconnect(session: Session) {
        try {
            session.disconnect()
        } catch (e: Exception) {
            SafeLog.w(TAG, "disconnect", e)
        }
    }

    /** False when the phone already knows that the connection is gone. */
    fun takesKeepAlive(session: Session): Boolean = try {
        session.sendKeepAliveMsg()
        true
    } catch (e: Exception) {
        SafeLog.d(TAG, "takesKeepAlive: ${e.javaClass.simpleName}")
        false
    }

    /** Why a login failed. JSch only says that a key changed, not that it was compared with the one of another address. */
    fun failureReason(session: Session, e: Exception): String {
        val previous = (session.hostKeyRepository as? TofuHostKeyRepository)?.differsFrom
            ?: return e.localizedMessage ?: e.javaClass.simpleName
        return "The server at this new address does not have the SSH key saved for $previous. If you moved or reinstalled " +
            "it, remove the key of $previous in Settings > SSH sign-in. If not, someone may be intercepting the connection"
    }

    /** JSch has more than one exception for it, so this asks who compared the keys. */
    fun isHostKeyChange(session: Session): Boolean = (session.hostKeyRepository as? TofuHostKeyRepository)?.hasSeenOtherKey == true
}
