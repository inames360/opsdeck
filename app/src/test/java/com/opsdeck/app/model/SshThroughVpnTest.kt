package com.opsdeck.app.model

import com.google.gson.JsonParser
import com.jcraft.jsch.JSch
import com.opsdeck.app.vpn.VpnConnectionState
import com.opsdeck.app.vpn.VpnRoutingMode
import com.opsdeck.app.vpn.VpnRuntimeSnapshot
import com.opsdeck.app.vpn.XrayConfigBuilder
import com.opsdeck.app.vpn.buildXrayConfigJson
import com.opsdeck.app.vpn.OpsDeckVpnService
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import org.apache.sshd.mina.MinaServiceFactoryFactory
import org.apache.sshd.server.SshServer
import org.apache.sshd.server.keyprovider.SimpleGeneratorHostKeyProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** SSH takes the VPN's local proxy while the VPN is on. The proxy here answers like Xray: "200" before it has dialled. */
class SshThroughVpnTest {
    @get:Rule
    val folder = TemporaryFolder()

    private lateinit var sshServer: SshServer
    private lateinit var proxy: ServerSocket
    private val requests = CopyOnWriteArrayList<String>()
    private val directDials = CopyOnWriteArrayList<String>()

    @Volatile
    private var proxyReachesServer = true

    @Volatile
    private var directWorks = false

    private val host = "192.0.2.10"

    @Before
    fun start() {
        SshVpnDialer.resetForTests()
        SshCredentials("", "", "").createClient()
        sshServer = SshServer.setUpDefaultServer().apply {
            ioServiceFactoryFactory = MinaServiceFactoryFactory()
            this.host = "127.0.0.1"
            port = 0
            keyPairProvider = SimpleGeneratorHostKeyProvider(folder.newFolder().toPath().resolve("k")).apply { algorithm = "RSA" }
            setPasswordAuthenticator { user, password, _ -> user == "u" && password == "p" }
            start()
        }
        proxy = ServerSocket(0)
        thread(isDaemon = true) {
            while (!proxy.isClosed) {
                val client = runCatching { proxy.accept() }.getOrNull() ?: break
                thread(isDaemon = true) { serve(client) }
            }
        }
        SshVpnDialer.connectDirect = { socket, address, timeout ->
            directDials.add("${address.hostString}:${address.port}")
            if (!directWorks) throw java.net.SocketTimeoutException("connect timed out")
            socket.connect(InetSocketAddress("127.0.0.1", sshServer.port), timeout)
        }
        useVpn(sessionId = 1)
    }

    private fun useVpn(sessionId: Long, prefersDirect: Boolean = false) {
        val route = SshVpnDialer.VpnRoute(proxy.localPort, "sbx-ssh", "secret", sessionId, prefersDirect)
        SshVpnDialer.routeProvider = { route }
    }

    private fun serve(client: Socket) {
        client.use {
            val head = StringBuilder()
            while (!head.endsWith("\r\n\r\n")) head.append(client.getInputStream().read().toChar())
            requests.add(head.toString())
            client.getOutputStream().write("HTTP/1.1 200 Connection established\r\n\r\n".toByteArray())
            if (!proxyReachesServer) return
            Socket("127.0.0.1", sshServer.port).use { upstream ->
                val up = thread(isDaemon = true) { runCatching { client.getInputStream().copyTo(upstream.getOutputStream()) } }
                runCatching { upstream.getInputStream().copyTo(client.getOutputStream()) }
                up.interrupt()
            }
        }
    }

    @After
    fun stop() {
        SshVpnDialer.resetForTests()
        proxy.close()
        sshServer.stop(true)
    }

    private fun login(password: String = "p") = SshSessionPolicyHelper.connectPreparedSession(
        session = JSch().getSession("u", host, 22),
        credentials = SshCredentials("", password, ""),
        tcpConnectTimeoutMs = 3_000,
        sessionConnectTimeoutMs = 10_000
    )

    private fun loginAnyHost(password: String = "p") = JSch().getSession("u", host, 22).let { session ->
        session.setConfig("StrictHostKeyChecking", "no")
        session.setPassword(password)
        val sockets = SshSessionPolicyHelper.TcpSocketFactory(3_000)
        session.setSocketFactory(sockets)
        session.connect(10_000)
        session to sockets
    }

    @Test
    fun `a real SSH login goes through the VPN with its own proxy login`() {
        val (session, sockets) = loginAnyHost()
        assertTrue(session.isConnected)
        assertTrue(sockets.viaVpn)
        session.disconnect()
        assertTrue(directDials.isEmpty())
        assertTrue(requests.single().startsWith("CONNECT $host:22 HTTP/1.1\r\n"))
        assertTrue(requests.single().contains("Proxy-Authorization: " + okhttp3.Credentials.basic("sbx-ssh", "secret")))
    }

    @Test
    fun `a 200 from the proxy without an SSH greeting falls back to the direct way and remembers it`() {
        proxyReachesServer = false
        directWorks = true
        val (session, sockets) = loginAnyHost()
        assertFalse(sockets.viaVpn)
        session.disconnect()
        loginAnyHost().first.disconnect()
        assertEquals("the second login does not try the VPN first", 1, requests.size)

        useVpn(sessionId = 2)
        loginAnyHost().first.disconnect()
        assertEquals("another VPN session starts over", 2, requests.size)
    }

    @Test
    fun `a direct connection whose login fails is not preferred any longer`() {
        proxyReachesServer = false
        directWorks = true
        SshVpnDialer.dial(host, 22, 3_000).socket.close()
        // The host key is unknown, so this login fails after the direct connection was made
        assertThrows(Exception::class.java) { login() }
        SshVpnDialer.dial(host, 22, 3_000).socket.close()
        assertEquals(2, requests.size)
    }

    @Test
    fun `where other traffic goes direct SSH does too and uses the VPN only when that fails`() {
        directWorks = true
        useVpn(sessionId = 3, prefersDirect = true)
        assertFalse(SshVpnDialer.dial(host, 22, 3_000).also { it.socket.close() }.viaVpn)
        assertTrue(requests.isEmpty())

        // A firewall lets the connection open and stops the login
        SshVpnDialer.forgetDirect(host, 22)
        assertTrue(SshVpnDialer.dial(host, 22, 3_000).also { it.socket.close() }.viaVpn)

        useVpn(sessionId = 4, prefersDirect = true)
        directWorks = false
        val before = directDials.size
        repeat(2) { assertTrue(SshVpnDialer.dial(host, 22, 3_000).also { it.socket.close() }.viaVpn) }
        assertEquals("the way that worked is remembered", before + 1, directDials.size)
    }

    @Test
    fun `when both ways fail the error names both and counts as a network failure`() {
        proxyReachesServer = false
        val error = assertThrows(java.net.ConnectException::class.java) { SshVpnDialer.dial(host, 22, 3_000) }
        assertTrue(error.message.orEmpty(), error.message.orEmpty().contains("Through the VPN: no connection to the server"))
        assertEquals(SshConnectionManager.FailureKind.NETWORK, SshSessionPolicyHelper.classify(error))
    }

    @Test
    fun `home, Tailscale and local names stay direct`() {
        listOf("192.168.1.5", "10.0.0.2", "100.100.1.1", "127.0.0.1", "nas", "nas.local", "box.example.ts.net", "fd00::1", "[fe80::1]")
            .forEach { assertFalse(it, SshVpnDialer.canUseVpn(it)) }
        listOf("192.0.2.10", "node.example.com", "2001:db8::1", "198.51.100.7").forEach { assertTrue(it, SshVpnDialer.canUseVpn(it)) }
    }

    @Test
    fun `without a VPN server in use there is no VPN way`() {
        assertFalse(HttpTransport.isProxyTunnelConnected(VpnRuntimeSnapshot(state = VpnConnectionState.DISCONNECTED)))
        assertFalse(
            HttpTransport.isProxyTunnelConnected(
                VpnRuntimeSnapshot(state = VpnConnectionState.CONNECTED, activeProfileId = OpsDeckVpnService.PROFILE_ID_ADBLOCK_ONLY)
            )
        )
        SshVpnDialer.routeProvider = { null }
        directWorks = true
        assertFalse(SshVpnDialer.dial(host, 22, 3_000).also { it.socket.close() }.viaVpn)
        assertTrue(requests.isEmpty())
    }

    @Test
    fun `a node that answers only through the VPN counts as reachable`() = runBlocking {
        val (open, _, text) = RealNetworkProbeEngine.probeSshPort(host, 22, 300)
        assertTrue(open)
        assertTrue(text.endsWith(RealNetworkProbeEngine.VIA_VPN))
        proxyReachesServer = false
        assertFalse(RealNetworkProbeEngine.probeSshPort(host, 22, 300).first)
    }

    private fun rules(mode: VpnRoutingMode, sshUser: String) = JsonParser.parseString(
        XrayConfigBuilder.buildXrayConfigJson(
            vlessUri = "vless://11111111-1111-1111-1111-111111111111@vpn.example.net:443?security=tls&sni=vpn.example.net#t",
            routingMode = mode,
            adBlockEnabled = false,
            hasGeoData = true,
            localHttpProxyUser = "sbx",
            localHttpProxyPassword = "secret",
            localSshProxyUser = sshUser
        )
    ).asJsonObject

    @Test
    fun `SSH takes the server where Hong Kong goes direct, and servers in China stay direct`() {
        val config = rules(VpnRoutingMode.BYPASS_LAN_CN_HK, "sbx-ssh")
        val all = config.getAsJsonObject("routing").getAsJsonArray("rules").map { it.asJsonObject }
        val ssh = all.filter { it.has("user") }
        assertEquals(listOf("direct", "proxy"), ssh.map { it["outboundTag"].asString })
        assertEquals("geoip:cn", ssh.first().getAsJsonArray("ip").single().asString)
        assertNull(ssh.last()["ip"])
        val hongKong = all.indexOfFirst { rule -> rule.getAsJsonArray("ip")?.any { it.asString == "geoip:hk" } == true }
        assertTrue(all.indexOf(ssh.last()) < hongKong)
        val http = config.getAsJsonArray("inbounds").map { it.asJsonObject }.single { it["tag"].asString == "http-in" }
        assertEquals(listOf("sbx", "sbx-ssh"), http.getAsJsonObject("settings").getAsJsonArray("accounts").map { it.asJsonObject["user"].asString })
        assertTrue(rules(VpnRoutingMode.BYPASS_LAN_CN_HK, "").toString().contains("\"user\"").let { hasField ->
            hasField && rules(VpnRoutingMode.BYPASS_LAN_CN_HK, "").getAsJsonObject("routing").getAsJsonArray("rules").none { it.asJsonObject.has("user") }
        })
    }
}
