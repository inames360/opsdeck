package com.opsdeck.app

import android.app.ActivityManager
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.RouteInfo
import android.net.VpnService
import android.os.ParcelFileDescriptor
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.platform.app.InstrumentationRegistry
import com.opsdeck.app.model.AppContainer
import com.opsdeck.app.vpn.BlockedSiteLog
import com.opsdeck.app.vpn.OpsDeckVpnService
import com.opsdeck.app.vpn.VpnConnectionState
import com.opsdeck.app.vpn.XrayCoreBridge
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread

/**
 * Starts the real Xray core and tunnel in Block Ad Only mode, which needs no VPN server, and checks from another
 * app (the shell) that a blocked domain is answered with 0.0.0.0 and counted.
 */
class AdBlockTunnelJourneyTest {

    @get:Rule
    val activity = ActivityScenarioRule(MainActivity::class.java)

    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val blocked = "ads.opsdeck-test.example.com"

    @Before
    fun setUp() {
        // Same as the user accepting Android's VPN dialog; prepare() then makes the app the active VPN, as the UI does
        shell("appops set ${context.packageName} ACTIVATE_VPN allow")
        assertNull("VPN permission was not granted", VpnService.prepare(context))
        AppContainer.get(context).securityPreferences.updateVpnSettings {
            // LAN sharing adds listeners and guard rules, and Xray refuses to start if it dislikes any rule
            it.copy(adBlockEnabled = true, adBlockOnlyMode = true, allowLanProxy = true, customBlockedDomains = listOf(blocked))
        }
    }

    @After
    fun tearDown() {
        OpsDeckVpnService.stopVpn(context)
        AppContainer.get(context).securityPreferences.updateVpnSettings {
            it.copy(adBlockOnlyMode = false, allowLanProxy = false, customBlockedDomains = emptyList())
        }
    }

    @Test
    fun tunnelBlocksADomainCountsItAndStops() {
        OpsDeckVpnService.startVpn(context, OpsDeckVpnService.PROFILE_ID_ADBLOCK_ONLY, honorSwitchRule = false)
        waitFor("tunnel connected") { state() == VpnConnectionState.CONNECTED }

        appsGetIpv4Only()

        var answer = ""
        waitFor("blocked domain answered with 0.0.0.0", { answer }) {
            answer = shell("ping -c 1 -W 1 $blocked")
            answer.contains(SINKHOLED)
        }
        // This name does not exist either, so only the block above can explain an answer
        assertFalse(shell("ping -c 1 -W 1 not-blocked.opsdeck-test.example.com").contains(SINKHOLED))

        waitFor("block counted", { BlockedSiteLog.state.value.toString() }) {
            shell("ping -c 1 -W 1 $blocked")
            BlockedSiteLog.state.value.sites.any { it.domain == blocked }
        }
        assertTrue(BlockedSiteLog.state.value.count > 0)

        // A server test starts a second core. In this process it would take the DNS and the log output from the tunnel
        assertTrue("server answered through the test process", testLocalServer() > 0L)
        assertTrue("in a process of its own", processes().any { it.endsWith(":servertest") })
        assertEquals(BlockedSiteLog.Counting.ON, BlockedSiteLog.counting.value)
        val before = BlockedSiteLog.state.value.count
        waitFor("blocks still counted after a server test", { BlockedSiteLog.state.value.toString() }) {
            shell("ping -c 1 -W 1 again.$blocked")
            BlockedSiteLog.state.value.count > before
        }

        OpsDeckVpnService.stopVpn(context)
        waitFor("tunnel stopped") { state() == VpnConnectionState.DISCONNECTED }
    }

    /**
     * IPv6 is refused at once, so apps use IPv4 like on a line without IPv6. It must be refused and not only missing, or
     * it would leave outside the VPN.
     */
    private fun appsGetIpv4Only() {
        val connections = context.getSystemService(ConnectivityManager::class.java)
        @Suppress("DEPRECATION")
        val vpn = connections.allNetworks.mapNotNull { network ->
            connections.getLinkProperties(network)
                ?.takeIf { connections.getNetworkCapabilities(network)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true }
        }.single()
        assertTrue("${vpn.linkAddresses}", vpn.linkAddresses.isNotEmpty() && vpn.linkAddresses.all { it.address is Inet4Address })
        val allIpv6 = vpn.routes.filter { it.destination.address is Inet6Address && it.destination.prefixLength == 0 }
        assertEquals("${vpn.routes}", listOf(RouteInfo.RTN_UNREACHABLE), allIpv6.map { it.type })
    }

    /** The whole way with the real core: another process, a core with one outbound, and a request through it. */
    private fun testLocalServer(): Long = ServerSocket(0, 5, InetAddress.getByName("127.0.0.1")).use { server ->
        thread(isDaemon = true) {
            runCatching {
                while (true) server.accept().use {
                    it.getInputStream().read(ByteArray(2_048))
                    Thread.sleep(50)
                    it.getOutputStream().write("HTTP/1.1 204 No Content\r\nConnection: close\r\n\r\n".toByteArray())
                }
            }
        }
        val (delayMs, error) = XrayCoreBridge.measureOutboundRealDelayDetailed(
            """{"log":{"loglevel":"error"},"inbounds":[],"outbounds":[{"protocol":"freedom","settings":{"finalRules":[{"action":"allow"}]}}]}""",
            "http://127.0.0.1:${server.localPort}/"
        )
        assertNull("server test failed", error)
        delayMs
    }

    private fun processes(): List<String> =
        (context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).runningAppProcesses.map { it.processName }

    private fun state(): VpnConnectionState = OpsDeckVpnService.state.value.state

    private fun waitFor(what: String, detail: () -> String = { "" }, condition: () -> Boolean) {
        val endsAt = System.currentTimeMillis() + TIMEOUT_MS
        var done = condition()
        while (!done && System.currentTimeMillis() < endsAt) {
            Thread.sleep(500)
            done = condition()
        }
        assertTrue("Timed out: $what. ${detail()} Tunnel: ${OpsDeckVpnService.state.value}", done)
    }

    private fun shell(command: String): String {
        val output = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command)
        return ParcelFileDescriptor.AutoCloseInputStream(output).bufferedReader().use { it.readText() }
    }

    private companion object {
        const val TIMEOUT_MS = 45_000L

        /** ping connects to 0.0.0.0, which Linux treats as this device, and prints the address it ended up with. */
        const val SINKHOLED = "(127.0.0.1)"
    }
}
