package com.opsdeck.app.vpn

import com.opsdeck.app.model.SafeLog
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketAddress
import java.util.concurrent.TimeUnit
import javax.net.SocketFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Credentials
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * Moves one kind of traffic to another way out while the core keeps running, so no other connection is cut. The core's
 * control interface has no port of its own: it is reached through the local proxy with a login that only the app knows.
 */
internal object XrayRouteControl {
    private const val TAG = "XrayRouteControl"
    private const val TIMEOUT_MS = 4_000
    private const val METHOD = "http://127.0.0.1/xray.app.router.command.RoutingService/OverrideBalancerTarget"

    /** Test-only hook replacing the request to the core. Gets the name that the outbound has there. */
    @Volatile
    internal var useOverride: ((balancerTag: String, outboundTag: String) -> Boolean)? = null

    /** The name of [outboundTag] in the core for the switch [balancerTag]: each kind of traffic has outbounds of its own. */
    internal fun tagInCore(balancerTag: String, outboundTag: String): String {
        if (MainServerSwitch.loaded != null) return MainServerSwitch.tagInCore(outboundTag)
        val kind = TrafficKind.entries.find { TrafficRouteTags.balancerTag(it) == balancerTag } ?: return outboundTag
        return TrafficRouteTags.ofKind(kind, outboundTag)
    }

    /** Sends the traffic of the switch [balancerTag] to [outboundTag]. False when the core did not take it. */
    suspend fun use(balancerTag: String, outboundTag: String): Boolean = withContext(Dispatchers.IO) {
        val proxy = OpsDeckVpnService.activeLocalHttpProxy
        val target = tagInCore(balancerTag, outboundTag)
        useOverride?.invoke(balancerTag, target) ?: (proxy.username.isNotEmpty() && use(proxy, balancerTag, target))
    }

    internal fun use(proxy: OpsDeckVpnService.LocalHttpProxyEndpoint, balancerTag: String, outboundTag: String): Boolean {
        val client = OkHttpClient.Builder()
            .protocols(listOf(Protocol.H2_PRIOR_KNOWLEDGE))
            .proxy(java.net.Proxy.NO_PROXY)
            .socketFactory(TunnelSockets(proxy))
            .callTimeout(TIMEOUT_MS.toLong(), TimeUnit.MILLISECONDS)
            .retryOnConnectionFailure(false)
            .build()
        val request = Request.Builder().url(METHOD)
            .header("te", "trailers")
            .post(grpcMessage(balancerTag, outboundTag).toRequestBody("application/grpc".toMediaType()))
            .build()
        return try {
            client.newCall(request).execute().use { response ->
                // gRPC reports the result after the body, or in the headers when there is no body
                response.body?.bytes()
                val status = response.header("grpc-status") ?: response.trailers()["grpc-status"]
                if (status != "0") SafeLog.w(TAG, "$balancerTag -> $outboundTag refused: HTTP ${response.code}, status $status")
                status == "0"
            }
        } catch (e: IOException) {
            SafeLog.w(TAG, "$balancerTag -> $outboundTag failed: ${e.javaClass.simpleName}")
            false
        } finally {
            client.connectionPool.evictAll()
            client.dispatcher.executorService.shutdown()
        }
    }

    /** `OverrideBalancerTargetRequest { string balancerTag = 1; string target = 2; }`, uncompressed. */
    internal fun grpcMessage(balancerTag: String, target: String): ByteArray {
        val body = ByteArrayOutputStream()
        listOf(balancerTag, target).forEachIndexed { index, value ->
            val bytes = value.toByteArray(Charsets.UTF_8)
            require(bytes.size < 128) { "Longer tags need a longer length field" }
            body.write(((index + 1) shl 3) or 2)
            body.write(bytes.size)
            body.write(bytes)
        }
        val framed = ByteArrayOutputStream()
        DataOutputStream(framed).apply {
            writeByte(0)
            writeInt(body.size())
            write(body.toByteArray())
        }
        return framed.toByteArray()
    }

    private class TunnelSockets(private val proxy: OpsDeckVpnService.LocalHttpProxyEndpoint) : SocketFactory() {
        override fun createSocket(): Socket = TunnelSocket(proxy)
        override fun createSocket(host: String, port: Int): Socket = throw IOException("Only unconnected sockets")
        override fun createSocket(host: String, port: Int, localHost: InetAddress, localPort: Int): Socket = createSocket(host, port)
        override fun createSocket(host: InetAddress, port: Int): Socket = throw IOException("Only unconnected sockets")
        override fun createSocket(address: InetAddress, port: Int, localAddress: InetAddress, localPort: Int): Socket = createSocket(address, port)
    }

    /** Connects to the local proxy instead of [connect]'s address and opens the tunnel to the control interface. */
    private class TunnelSocket(private val proxy: OpsDeckVpnService.LocalHttpProxyEndpoint) : Socket() {
        override fun connect(endpoint: SocketAddress?, timeout: Int) {
            super.connect(InetSocketAddress("127.0.0.1", proxy.port), TIMEOUT_MS)
            soTimeout = TIMEOUT_MS
            val login = Credentials.basic(TrafficRouteTags.CONTROL_LOGIN, proxy.password)
            getOutputStream().apply {
                write("CONNECT 127.0.0.1:1 HTTP/1.1\r\nHost: 127.0.0.1:1\r\nProxy-Authorization: $login\r\n\r\n".toByteArray(Charsets.US_ASCII))
                flush()
            }
            // Byte by byte, because what follows the empty line already belongs to the tunnel
            val answer = StringBuilder()
            while (!answer.endsWith("\r\n\r\n")) {
                val next = getInputStream().read()
                if (next < 0 || answer.length > 4_000) throw IOException("The local proxy closed the connection")
                answer.append(next.toChar())
            }
            if (answer.split(' ').getOrNull(1) != "200") throw IOException("The local proxy refused the login")
        }
    }
}
