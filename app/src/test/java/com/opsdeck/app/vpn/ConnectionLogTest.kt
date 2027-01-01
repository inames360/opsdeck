package com.opsdeck.app.vpn

import androidx.test.core.app.ApplicationProvider
import com.opsdeck.app.ui.vpn.ConnectionFilter
import com.opsdeck.app.vpn.LoggedConnection.Way
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Where the connections of all apps go. The lines are those of the real core of this version. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ConnectionLogTest {
    private val now = 1_800_000_000_000L
    private val jp = TrafficRouteTags.serverTag("jp")
    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()

    /** The port that the app uses tells whose connection it is. */
    @Before
    fun setUp() = ConnectionLog.beginForTests(
        app = { _, source, port, _, _ ->
            assertEquals("172.19.0.1", source)
            listOf("com.tencent.mm", "com.openai.chatgpt", "com.example.bank").getOrNull(port - 1)
        },
        server = { tag -> mapOf(TrafficRouteTags.MAIN to "Osaka", jp to "Tokyo")[tag] }
    )

    @After
    fun tearDown() {
        ConnectionLog.resetForTests()
        BlockedSiteLog.sessionLogPath(context, blocksAds = false)
        context.getSharedPreferences("opsdeck_connection_log", 0).edit().clear().commit()
        ConnectionLog.resetForTests()
    }

    private fun core(id: Long, text: String, atMs: Long = 0L) = ConnectionLog.onLine("2027/01/01 04:08:51.443089 [Info] [$id] $text", now + atMs)

    private fun starts(id: Long, app: Int, target: String = "198.51.100.11:443", network: String = "tcp", atMs: Long = 0L) =
        core(id, "proxy/tun: processing from $network:172.19.0.1:$app to $network:$target", atMs)

    private fun goes(id: Long, outbound: String) = core(id, "app/dispatcher: taking detour [$outbound] for [tcp:example.com:443]")

    private fun only() = ConnectionLog.connections().single()

    private fun report(atMs: Long = 0L, cleanName: (String) -> String = { it }) =
        ConnectionLog.report(nowMs = now + atMs, cleanName = cleanName).map { it.substringAfter(' ').substringAfter(' ') }

    @Test
    fun `a connection is followed from the app to its end`() {
        starts(7, app = 1, target = "192.0.2.5:80")
        core(7, "app/dispatcher: sniffed domain: c2c.wechat.com")
        goes(7, "route-cn.direct")
        core(7, "proxy/freedom: connection opened to tcp:c2c.wechat.com:80, local endpoint 10.0.0.2:60128, remote endpoint 192.0.2.9:80", 40)
        starts(8, app = 1, target = "192.0.2.6:443", atMs = 2_000)
        goes(8, "route-cn.direct")
        core(
            8, "app/proxyman/outbound: app/proxyman/outbound: failed to process outbound traffic > proxy/freedom: failed to open connection to " +
                "tcp:192.0.2.6:443 > common/retry: [transport/internet/raw: failed to dial to dest > dial tcp 192.0.2.6:443: connect: no route to host] > " +
                "common/retry: all retry attempts failed"
        )
        assertEquals(
            listOf(
                "com.tencent.mm tcp 192.0.2.5:80 as c2c.wechat.com -> Chinese sites, no VPN, open after 40 ms",
                "com.tencent.mm tcp 192.0.2.6:443 -> Chinese sites, no VPN, failed: dial tcp 192.0.2.6:443: connect: no route to host"
            ),
            report()
        )
    }

    @Test
    fun `every app and every route is there`() {
        listOf("route-ai.$jp", "route-hk.proxy", "route-cn.direct", "proxy", "direct", "direct-lan", "block").forEachIndexed { i, outbound ->
            starts(i + 1L, app = 1 + i % 4)
            goes(i + 1L, outbound)
        }
        assertEquals(
            listOf(
                Triple(RouteLane.AI, Way.SERVER, "Tokyo"), Triple(RouteLane.HONG_KONG, Way.SERVER, "Osaka"), Triple(RouteLane.CHINA, Way.DIRECT, null),
                Triple(RouteLane.SERVER, Way.SERVER, "Osaka"), Triple(RouteLane.DIRECT, Way.DIRECT, null), Triple(RouteLane.DIRECT, Way.DIRECT, null),
                Triple(null, Way.REFUSED, null)
            ),
            ConnectionLog.connections().map { Triple(it.lane, it.way, it.server) }
        )
        assertEquals(listOf("com.tencent.mm", "com.openai.chatgpt", "com.example.bank", null), ConnectionLog.connections().take(4).map { it.app })
        fun count(filter: ConnectionFilter) = ConnectionLog.connections().count { filter.accepts(it, now) }
        assertEquals(listOf(7, 1, 1, 1, 1, 3), ConnectionFilter.entries.map { count(it) })
    }

    @Test
    fun `an allowed site goes through the rules twice, and the second time counts`() {
        starts(1, app = 3)
        goes(1, "allowed-again")
        assertNull(only().way)
        goes(1, "route-ai.$jp")
        assertEquals(RouteLane.AI, only().lane)
    }

    @Test
    fun `what no rule names goes to the server, and with Ads only straight to the internet`() {
        fun wayOf(id: Long, usesServers: Boolean): LoggedConnection {
            BlockedSiteLog.sessionLogPath(context, blocksAds = true, usesServers = usesServers)
            // The session reads the saved switch, which is off here
            setUp()
            starts(id, app = 3)
            core(id, "app/dispatcher: default route for tcp:198.51.100.11:443")
            return only()
        }
        assertEquals(Way.SERVER to "Osaka", wayOf(1, usesServers = true).let { it.way to it.server })
        assertEquals(Way.DIRECT to null, wayOf(2, usesServers = false).let { it.way to it.server })
    }

    @Test
    fun `a problem is an error, a refusal or no answer, but not HTTP3`() {
        starts(1, app = 1)
        goes(1, "route-cn.direct")
        assertFalse("it may still come", only().isProblem(now + 1_000))
        assertTrue(only().isProblem(now + 60_000))
        assertEquals("com.tencent.mm tcp 198.51.100.11:443 -> Chinese sites, no VPN, no answer", report(atMs = 60_000).single())
        core(1, "proxy/freedom: connection opened to tcp:198.51.100.11:443, local endpoint 10.0.0.2:1, remote endpoint 198.51.100.11:443", 50)
        assertFalse(only().isProblem(now + 60_000))

        ConnectionLog.clear()
        starts(2, app = 1, network = "udp")
        goes(2, "block")
        assertFalse("the app tries TCP next", only().isProblem(now + 60_000))
        ConnectionLog.clear()
        starts(3, app = 1)
        goes(3, "block")
        assertTrue(only().isProblem(now))
        ConnectionLog.clear()
        starts(4, app = 2)
        goes(4, "route-ai.$jp")
        assertFalse("the core does not say when a server answers", only().isProblem(now + 60_000))
    }

    @Test
    fun `an error on the way to the server does not name its address, and a name that holds one is cleaned`() {
        starts(1, app = 2)
        goes(1, "proxy")
        core(1, "app/proxyman/outbound: failed to process outbound traffic > dial tcp 203.0.113.9:443: i/o timeout")
        assertFalse(report().single().contains("203.0.113.9"))
        assertTrue(report { "[server]" }.single(), report { "[server]" }.single().contains("VPN server ([server])"))
    }

    @Test
    fun `questions for names and lines without a start are left out`() {
        starts(1, app = 1, target = "76.76.2.2:53", network = "udp")
        goes(99, "proxy")
        ConnectionLog.onLine("no number")
        assertTrue(ConnectionLog.connections().isEmpty())
    }

    @Test
    fun `only the latest are kept, and a number that comes again is a new connection`() {
        repeat(ConnectionLog.MAX_CONNECTIONS + 5) { starts(it + 10L, app = 1) }
        assertEquals(ConnectionLog.MAX_CONNECTIONS, ConnectionLog.connections().size)
        assertEquals("15", ConnectionLog.connections().first().id)
        starts(15, app = 2)
        assertEquals("com.openai.chatgpt", ConnectionLog.connections().last().app)
        assertEquals(ConnectionLog.MAX_CONNECTIONS, ConnectionLog.connections().size)
    }

    @Test
    fun `off logs nothing and keeps what is there, and the switch is remembered`() {
        starts(1, app = 1)
        ConnectionLog.setOn(context, false)
        starts(2, app = 1)
        assertEquals(1, ConnectionLog.connections().size)
        val before = ConnectionLog.changes.value
        ConnectionLog.clear()
        assertTrue(ConnectionLog.connections().isEmpty() && ConnectionLog.changes.value > before)

        ConnectionLog.setOn(context, true)
        ConnectionLog.resetForTests()
        assertFalse(ConnectionLog.isOn.value)
        // A tunnel that starts after the app was ended reads it
        BlockedSiteLog.sessionLogPath(context, blocksAds = false)
        assertTrue(ConnectionLog.isOn.value)
    }
}
