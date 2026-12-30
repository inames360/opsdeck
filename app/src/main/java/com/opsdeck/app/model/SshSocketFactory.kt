package com.opsdeck.app.model

import com.jcraft.jsch.SocketFactory
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.Socket
import java.net.SocketException
import java.util.concurrent.atomic.AtomicLong

/**
 * Bounds TCP connect only so an unreachable route falls back fast while slow handshakes still finish.
 * One per session: [SshVpnDialer] may have read ahead, so the session has to use its stream.
 */
internal class SshSocketFactory(private val connectTimeoutMs: Int) : SocketFactory {
    @Volatile
    private var dialed: SshVpnDialer.Dialed? = null
    private var current: Socket? = null

    @Volatile
    var isAborted = false
        private set

    val viaVpn: Boolean get() = dialed?.viaVpn == true

    /** Something at the address of the server took the connection. */
    val hasConnected: Boolean get() = dialed != null

    private val received = AtomicLong()
    /** Bytes that came from the server so far. Only an answer makes this grow; an open socket does not. */
    val receivedBytes: Long get() = received.get()

    override fun createSocket(host: String, port: Int): Socket =
        SshVpnDialer.dial(host, port, connectTimeoutMs, ::watch).also { dialed = it }.socket

    @Synchronized
    private fun watch(socket: Socket) {
        if (isAborted) throw SocketException("The login was cancelled")
        current = socket
    }

    /** Ends a connection that is still being made, and one that is made. May be called on any thread. */
    @Synchronized
    fun abort() {
        isAborted = true
        try {
            current?.close()
        } catch (e: IOException) {
            SafeLog.w("SshSocketFactory", "abort", e)
        }
    }

    override fun getInputStream(socket: Socket): InputStream =
        CountingInput(dialed?.takeIf { it.socket === socket }?.input ?: socket.getInputStream(), received)
    override fun getOutputStream(socket: Socket): OutputStream = socket.getOutputStream()

    private class CountingInput(input: InputStream, private val count: AtomicLong) : FilterInputStream(input) {
        override fun read(): Int = super.read().also { if (it >= 0) count.incrementAndGet() }
        override fun read(b: ByteArray, off: Int, len: Int): Int =
            super.read(b, off, len).also { if (it > 0) count.addAndGet(it.toLong()) }
    }
}
