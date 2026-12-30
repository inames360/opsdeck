package com.opsdeck.app.model

import com.opsdeck.app.vpn.OpsDeckVpnService
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.PushbackInputStream
import java.net.ConnectException
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.ConcurrentHashMap

/**
 * Opens the TCP connection of an SSH session. OpsDeck keeps its own traffic out of the VPN tunnel (the VPN would
 * otherwise carry itself), so while the VPN is on, SSH to a public address goes through Xray's local HTTP proxy.
 * That is what gets SSH past a firewall that blocks it on the direct way. If the VPN way does not work, the direct
 * one is tried.
 */
internal object SshVpnDialer {

    /** Xray's local proxy of one VPN session. */
    data class VpnRoute(
        val port: Int,
        val username: String,
        val password: String,
        val sessionId: Long,
        /** Other traffic goes direct now, so SSH tries that way first and the server only when it fails. */
        val prefersDirect: Boolean = false
    )

    /** [input] still holds the first byte of the server's greeting, which was read to check the connection. */
    class Dialed(val socket: Socket, val input: InputStream, val viaVpn: Boolean)

    private const val TAG = "SshVpnDialer"
    private const val MIN_VPN_TIMEOUT_MS = 5_000
    private const val MAX_VPN_TIMEOUT_MS = 8_000
    private const val MAX_PROXY_REPLY_BYTES = 8 * 1024

    @Volatile
    internal var routeProvider: () -> VpnRoute? = ::currentRoute

    /** Opens the direct connection; replaced in tests. */
    @Volatile
    internal var connectDirect: (Socket, InetSocketAddress, Int) -> Unit = ::connectSocket

    private fun connectSocket(socket: Socket, address: InetSocketAddress, timeoutMs: Int) = socket.connect(address, timeoutMs)

    private data class KnownWay(val sessionId: Long, val isDirect: Boolean)

    /** The way that worked after the usual one failed, for each server and only for the VPN session in which that was seen. */
    private val betterWays = ConcurrentHashMap<String, KnownWay>()

    private fun currentRoute(): VpnRoute? {
        val snapshot = OpsDeckVpnService.state.value
        if (!HttpTransport.isProxyTunnelConnected(snapshot)) return null
        val proxy = OpsDeckVpnService.activeLocalHttpProxy
        return VpnRoute(proxy.port, proxy.sshUsername, proxy.password, snapshot.sessionId, proxy.restDirect)
    }

    /** Home network, Tailscale and local names are not reachable from the VPN server. */
    internal fun canUseVpn(host: String): Boolean {
        val clean = host.trim().lowercase().removePrefix("[").removeSuffix("]").removeSuffix(".")
        val isName = clean.none { it == ':' } && clean.any { it.isLetter() }
        if (isName && ('.' !in clean || clean.endsWith(".local") || clean.endsWith(".lan") || clean.endsWith(".ts.net"))) return false
        return HttpTransport.isPublicHost(clean)
    }

    fun routeFor(host: String): VpnRoute? = if (canUseVpn(host)) routeProvider() else null

    /** [onSocket] gets each socket before it connects, so that another thread can close it. */
    fun dial(host: String, port: Int, timeoutMs: Int, onSocket: (Socket) -> Unit = {}): Dialed {
        val route = routeFor(host) ?: return direct(host, port, timeoutMs, onSocket)
        val key = keyOf(host, port)
        val directFirst = betterWays[key]?.takeIf { it.sessionId == route.sessionId }?.isDirect ?: route.prefersDirect
        val first = if (directFirst) ({ direct(host, port, timeoutMs, onSocket) }) else ({ throughVpn(route, host, port, timeoutMs, onSocket) })
        val second = if (directFirst) ({ throughVpn(route, host, port, timeoutMs, onSocket) }) else ({ direct(host, port, timeoutMs, onSocket) })
        val firstError = try {
            return first()
        } catch (e: IOException) {
            SafeLog.d(TAG, "${if (directFirst) "direct" else "vpn"} way failed: ${e.javaClass.simpleName}")
            e
        }
        val dialed = try {
            second()
        } catch (e: IOException) {
            val (vpn, direct) = if (directFirst) e to firstError else firstError to e
            throw ConnectException("${direct.message ?: "no answer"}. Through the VPN: ${vpn.message ?: "no answer"}").apply { initCause(e) }
        }
        betterWays[key] = KnownWay(route.sessionId, isDirect = !dialed.viaVpn)
        return dialed
    }

    /** The connection opened but the login did not get through, which is how a firewall stops SSH: use the VPN for this server. */
    fun forgetDirect(host: String, port: Int) {
        val route = routeFor(host)
        if (route?.prefersDirect == true) betterWays[keyOf(host, port)] = KnownWay(route.sessionId, isDirect = false)
        else betterWays.remove(keyOf(host, port))
    }

    internal fun resetForTests() {
        routeProvider = ::currentRoute
        connectDirect = ::connectSocket
        betterWays.clear()
    }

    private fun keyOf(host: String, port: Int) = "${host.trim().lowercase()}:$port"

    private fun direct(host: String, port: Int, timeoutMs: Int, onSocket: (Socket) -> Unit): Dialed = open(onSocket) { socket ->
        connectDirect(socket, InetSocketAddress(host, port), timeoutMs)
        Dialed(socket, socket.getInputStream(), viaVpn = false)
    }

    /**
     * Xray answers "200" before it has reached the server, so only the server's own greeting shows that the way works.
     * An SSH server always speaks first.
     */
    fun throughVpn(route: VpnRoute, host: String, port: Int, timeoutMs: Int, onSocket: (Socket) -> Unit = {}): Dialed = open(onSocket) { socket ->
        val limitMs = timeoutMs.coerceIn(MIN_VPN_TIMEOUT_MS, MAX_VPN_TIMEOUT_MS)
        val deadline = System.nanoTime() + limitMs * 1_000_000L
        socket.connect(InetSocketAddress("127.0.0.1", route.port), limitMs)
        val bare = host.trim().removePrefix("[").removeSuffix("]")
        val target = if (':' in bare) "[$bare]:$port" else "$bare:$port"
        val request = buildString {
            append("CONNECT $target HTTP/1.1\r\nHost: $target\r\n")
            if (route.username.isNotEmpty()) {
                append("Proxy-Authorization: ${okhttp3.Credentials.basic(route.username, route.password)}\r\n")
            }
            append("\r\n")
        }
        socket.getOutputStream().apply {
            write(request.toByteArray(Charsets.US_ASCII))
            flush()
        }
        val input = PushbackInputStream(socket.getInputStream(), 1)
        fun readByte(): Int {
            val leftMs = (deadline - System.nanoTime()) / 1_000_000L
            if (leftMs <= 0) throw SocketTimeoutException("timed out")
            socket.soTimeout = leftMs.toInt().coerceAtLeast(1)
            val byte = try {
                input.read()
            } catch (e: SocketTimeoutException) {
                throw SocketTimeoutException("timed out").apply { initCause(e) }
            }
            if (byte < 0) throw EOFException("no connection to the server")
            return byte
        }

        val reply = StringBuilder()
        while (!reply.endsWith("\r\n\r\n")) {
            if (reply.length >= MAX_PROXY_REPLY_BYTES) throw IOException("unexpected proxy reply")
            reply.append(readByte().toChar())
        }
        val status = reply.lineSequence().first().split(' ').getOrNull(1)
        if (status != "200") throw IOException("proxy refused ($status)")
        input.unread(readByte())
        socket.soTimeout = 0
        Dialed(socket, input, viaVpn = true)
    }

    private inline fun open(onSocket: (Socket) -> Unit, block: (Socket) -> Dialed): Dialed {
        val socket = Socket()
        try {
            onSocket(socket)
            socket.keepAlive = true
            socket.tcpNoDelay = true
            return block(socket)
        } catch (e: Exception) {
            try {
                socket.close()
            } catch (closeErr: Exception) {
                SafeLog.w(TAG, "closeSocket", closeErr)
            }
            throw e
        }
    }
}
