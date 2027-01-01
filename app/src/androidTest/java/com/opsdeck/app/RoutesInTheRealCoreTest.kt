package com.opsdeck.app

import android.content.Context
import android.net.VpnService
import android.os.ParcelFileDescriptor
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.platform.app.InstrumentationRegistry
import com.opsdeck.app.model.AppContainer
import com.opsdeck.app.vpn.ConnectionLog
import com.opsdeck.app.vpn.OpsDeckVpnService
import com.opsdeck.app.vpn.RouteLane
import com.opsdeck.app.vpn.VpnConnectionState
import com.opsdeck.app.vpn.VpnPlace
import com.opsdeck.app.vpn.VpnProfile
import com.opsdeck.app.vpn.VpnSettings
import com.opsdeck.app.vpn.withPlace
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * The real core with a route for AI, Hong Kong and China. The server is a socket of this test that gives every
 * request the same answer: AI and everything else both use it, and the core has to count them apart.
 */
class RoutesInTheRealCoreTest {

    /** Nothing here may keep the other device tests waiting, not even a screen that never gets idle. */
    @get:Rule(order = 0)
    val limit: Timeout = Timeout.builder().withTimeout(4, TimeUnit.MINUTES).withLookingForStuckThread(true).build()

    @get:Rule(order = 1)
    val activity = ActivityScenarioRule(MainActivity::class.java)

    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val preferences get() = AppContainer.get(context).securityPreferences
    private val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    private lateinit var before: VpnSettings

    @Before
    fun setUp() {
        shell("appops set ${context.packageName} ACTIVATE_VPN allow")
        assertNull("VPN permission was not granted", VpnService.prepare(context))
        thread(isDaemon = true) {
            runCatching {
                while (true) {
                    val connection = server.accept()
                    thread(isDaemon = true) { runCatching { connection.use(::answer) } }
                }
            }
        }
        before = preferences.loadVpnSettings()
        val profile = VpnProfile(
            id = "here", name = "Here", countryCode = "JP",
            vlessUri = "vless://11111111-2222-3333-4444-555555555555@127.0.0.1:${server.localPort}?encryption=none&security=none&type=tcp#Here"
        )
        preferences.updateVpnSettings { VpnSettings(profiles = listOf(profile), activeProfileId = "here").withPlace(VpnPlace.MAINLAND).copy(adBlockEnabled = false) }
        ConnectionLog.setOn(context, true)
        ConnectionLog.clear()
    }

    @After
    fun tearDown() {
        ConnectionLog.setOn(context, false)
        ConnectionLog.clear()
        OpsDeckVpnService.stopVpn(context)
        preferences.updateVpnSettings { before }
        server.close()
    }

    @Test
    fun eachRouteIsCountedAndLoggedApart() {
        OpsDeckVpnService.startVpn(context, "here", honorSwitchRule = false)
        waitFor("tunnel connected") { OpsDeckVpnService.state.value.state == VpnConnectionState.CONNECTED }

        // The addresses are for documentation, and the name in the request decides about the route
        waitFor("AI, China and everything else in the log") {
            open("chatgpt.com", "198.51.100.7")
            open("www.qq.com", "198.51.100.8")
            open(null, "198.51.100.9")
            open("example.com", "198.51.100.10")
            listOf(RouteLane.AI, RouteLane.CHINA, RouteLane.SERVER).all { lane -> ConnectionLog.connections().any { it.lane == lane } }
        }
        val log = ConnectionLog.connections()
        val ai = log.first { it.lane == RouteLane.AI }
        assertEquals("$ai", listOf("198.51.100.7:80", "chatgpt.com", "Here"), listOf(ai.target, ai.name, ai.server))
        assertTrue("$ai", ai.app.orEmpty().contains("shell"))
        assertEquals("no VPN", log.first { it.lane == RouteLane.CHINA }.way?.label)

        waitFor("speed of AI and of everything else") {
            open("chatgpt.com", "198.51.100.7")
            open(null, "198.51.100.9")
            listOf(RouteLane.AI, RouteLane.SERVER).all { lane -> routes().first { it.lane == lane }.totalBytes > 0L }
        }
        val status = OpsDeckVpnService.state.value
        assertEquals(
            "the routes add up to the whole",
            status.proxyTotalRxBytes + status.proxyTotalTxBytes + status.directTotalRxBytes + status.directTotalTxBytes, status.routeTraffic.sumOf { it.totalBytes }
        )
    }

    /** What a VLESS server sends to any request: version 0, nothing added, and then the page. */
    private fun answer(connection: Socket) {
        connection.getInputStream().read(ByteArray(4_096))
        connection.getOutputStream().write(byteArrayOf(0, 0) + "HTTP/1.1 204 No Content\r\n\r\n".toByteArray())
        while (connection.getInputStream().read(ByteArray(4_096)) >= 0) Unit
    }

    private fun routes() = OpsDeckVpnService.state.value.routeTraffic

    /**
     * Another app (the shell) asks [address]: a web request for [name], or a line without any name. The
     * core looks up a name that it has no route for, which takes longer here than the app waits.
     */
    private fun open(name: String?, address: String) {
        val request = if (name != null) "GET / HTTP/1.1\r\nHost: $name\r\n\r\n" else "hello\r\n"
        val (output, input) = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommandRw("timeout 2 nc $address 80")
        // Android ends the output only after the input has ended
        ParcelFileDescriptor.AutoCloseOutputStream(input).use { it.write(request.toByteArray()) }
        ParcelFileDescriptor.AutoCloseInputStream(output).use { it.readBytes() }
    }

    private fun waitFor(what: String, condition: () -> Boolean) {
        val endsAt = System.currentTimeMillis() + TIMEOUT_MS
        var done = condition()
        while (!done && System.currentTimeMillis() < endsAt) {
            Thread.sleep(500)
            done = condition()
            routes().forEach { android.util.Log.i("DIAGX", "$what $it") }
        }
        assertTrue("Timed out: $what. ${routes()} ${ConnectionLog.report().takeLast(20)} ${OpsDeckVpnService.state.value}", done)
    }

    private fun shell(command: String): String {
        val output = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command)
        return ParcelFileDescriptor.AutoCloseInputStream(output).bufferedReader().use { it.readText() }
    }

    private companion object {
        const val TIMEOUT_MS = 60_000L
    }
}
