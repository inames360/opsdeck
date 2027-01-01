package com.opsdeck.app.vpn

import com.opsdeck.app.vpn.ConnectionRecorder.Owner
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 1.1.0-rc.23: where the connections of Chinese apps go. The lines are those of the real core of this version. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ConnectionRecorderTest {
    private val now = 1_800_000_000_000L

    @After
    fun tearDown() = ConnectionRecorder.begin(0L) { _, _, _, _, _ -> Owner.Unknown }

    private fun core(id: Long, text: String, atMs: Long = 0L) = ConnectionRecorder.onLine("2027/01/01 04:08:51.443089 [Info] [$id] $text", now + atMs)

    /** The port that the app uses tells whose connection it is. */
    private fun record(usesServers: Boolean = true) = ConnectionRecorder.begin(now, usesServers) { _, source, port, _, _ ->
        assertEquals("172.19.0.1", source)
        when (port) {
            1 -> Owner.Recorded("com.tencent.mm")
            2 -> Owner.Other
            else -> Owner.Unknown
        }
    }

    @Test
    fun `a connection is followed from the app to its end`() {
        record()
        core(7, "proxy/tun: processing from tcp:172.19.0.1:1 to tcp:129.226.10.5:80", 1_000)
        core(7, "app/dispatcher: sniffed domain: c2c.wechat.com")
        core(7, "app/dispatcher: taking detour [direct] for [tcp:c2c.wechat.com:80]")
        core(7, "proxy/freedom: connection opened to tcp:c2c.wechat.com:80, local endpoint 10.0.0.2:60128, remote endpoint 129.226.10.9:80", 1_040)
        core(8, "proxy/tun: processing from tcp:172.19.0.1:1 to tcp:129.226.10.6:443", 2_000)
        core(8, "app/dispatcher: taking detour [direct] for [tcp:129.226.10.6:443]")
        core(
            8, "app/proxyman/outbound: app/proxyman/outbound: failed to process outbound traffic > proxy/freedom: failed to open connection to " +
                "tcp:129.226.10.6:443 > common/retry: [transport/internet/raw: failed to dial to dest > dial tcp 129.226.10.6:443: connect: no route to host] > " +
                "common/retry: all retry attempts failed"
        )
        assertEquals(
            listOf(
                "+1.0s com.tencent.mm tcp 129.226.10.5:80 as c2c.wechat.com -> no VPN, open after 40 ms",
                "+2.0s com.tencent.mm tcp 129.226.10.6:443 -> no VPN, failed: dial tcp 129.226.10.6:443: connect: no route to host"
            ),
            ConnectionRecorder.report()
        )
    }

    @Test
    fun `refused, through the server and without a known app are told apart, other apps are only counted`() {
        record()
        core(1, "proxy/tun: processing from udp:172.19.0.1:1 to udp:43.129.2.11:443")
        core(1, "app/dispatcher: taking detour [block] for [udp:43.129.2.11:443]")
        core(2, "proxy/tun: processing from tcp:172.19.0.1:3 to tcp:43.129.2.11:8080")
        core(2, "app/dispatcher: default route for tcp:43.129.2.11:8080")
        core(3, "proxy/tun: processing from tcp:172.19.0.1:2 to tcp:198.51.100.7:443")
        core(3, "app/dispatcher: sniffed domain: private-site.example")
        core(4, "proxy/tun: processing from udp:172.19.0.1:1 to udp:76.76.2.2:53")
        assertEquals(
            listOf(
                "+0.0s com.tencent.mm udp 43.129.2.11:443 -> refused",
                "+0.0s app not known tcp 43.129.2.11:8080 -> VPN server"
            ),
            ConnectionRecorder.report()
        )
        assertEquals(1, ConnectionRecorder.state.value.others)
    }

    @Test
    fun `an error on the way to the server does not name it`() {
        record()
        core(1, "proxy/tun: processing from tcp:172.19.0.1:1 to tcp:43.129.2.11:80")
        core(1, "app/dispatcher: default route for tcp:43.129.2.11:80")
        core(1, "app/proxyman/outbound: failed to process outbound traffic > dial tcp 203.0.113.9:443: i/o timeout")
        assertFalse(ConnectionRecorder.report().single().contains("203.0.113.9"))
    }

    @Test
    fun `with Ads only everything goes straight to the internet`() {
        record(usesServers = false)
        core(1, "proxy/tun: processing from tcp:172.19.0.1:1 to tcp:43.129.2.11:80")
        core(1, "app/dispatcher: default route for tcp:43.129.2.11:80")
        assertEquals(RecordedConnection.Way.DIRECT, ConnectionRecorder.state.value.connections.single().way)
    }

    @Test
    fun `nothing is recorded before the start, after the end or beyond the limit`() {
        ConnectionRecorder.begin(0L) { _, _, _, _, _ -> Owner.Recorded("a") }
        core(1, "proxy/tun: processing from tcp:172.19.0.1:1 to tcp:43.129.2.11:80")
        assertTrue(ConnectionRecorder.state.value.connections.isEmpty())
        record()
        repeat(ConnectionRecorder.MAX_CONNECTIONS + 5) { core(it + 10L, "proxy/tun: processing from tcp:172.19.0.1:1 to tcp:43.129.2.11:80") }
        ConnectionRecorder.stop(now + 10)
        core(9_999, "proxy/tun: processing from tcp:172.19.0.1:1 to tcp:43.129.2.11:80", 20)
        val kept = ConnectionRecorder.state.value.connections
        assertEquals(ConnectionRecorder.MAX_CONNECTIONS, kept.size)
        assertEquals("15", kept.first().id)
    }
}
