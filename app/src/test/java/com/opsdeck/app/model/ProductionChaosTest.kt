package com.opsdeck.app.model

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ProductionChaosTest {

    @Before
    fun setUp() {
        SshConnectionManager.resetForTests()
    }

    @Test
    fun `routingMode candidates respects dual tailscale and public settings`() {
        val node = FleetNode(
            hostname = "test-vps",
            tailscaleIp = "100.64.1.1",
            publicIp = "198.51.100.10",
            oraclePrivateIp = "10.0.0.1",
            region = "eu-frankfurt-1",
            architecture = "x86_64",
            kernel = "Linux",
            roles = listOf("node"),
            sshUser = "admin",
            sshPort = 2222,
            cloudflareDns = CloudflareDnsInfo("match", "test.example.net", "198.51.100.10", true)
        )

        SshEngine.routingMode = "dual"
        val dualHosts = SshEngine.candidateHostsForNode(node)
        assertEquals(listOf("100.64.1.1", "198.51.100.10"), dualHosts)

        SshEngine.routingMode = "tailscale"
        val tsHosts = SshEngine.candidateHostsForNode(node)
        assertEquals(listOf("100.64.1.1"), tsHosts)

        SshEngine.routingMode = "public"
        val pubHosts = SshEngine.candidateHostsForNode(node)
        assertEquals(listOf("198.51.100.10"), pubHosts)
    }

    @Test
    fun `probeTcpHandshake handles blank invalid IP or out of range ports gracefully`() = runBlocking {
        val (ok1, rtt1, status1) = RealNetworkProbeEngine.probeTcpHandshake("", 22)
        assertFalse(ok1)
        assertEquals(-1L, rtt1)
        assertTrue(status1.contains("Invalid Target"))

        val (ok2, rtt2, status2) = RealNetworkProbeEngine.probeTcpHandshake("127.0.0.1", 99999)
        assertFalse(ok2)
        assertEquals(-1L, rtt2)
        assertTrue(status2.contains("Invalid Target"))
    }

    @Test
    fun `resolveDns falls back cleanly to input string on invalid domain or DNS failure`() = runBlocking {
        val res = RealNetworkProbeEngine.resolveDns("invalid-domain-that-does-not-exist-12345.local")
        assertEquals("invalid-domain-that-does-not-exist-12345.local", res)
    }

    @Test
    fun `probeTraceroute returns real hops or says that nothing answered`() = runBlocking {
        val (hops, notice) = RealNetworkProbeEngine.probeTraceroute("127.0.0.1")
        // Without a ping command and with port 443 closed nothing answers, and no hop is made up for it
        if (hops.isEmpty()) {
            assertEquals(RealNetworkProbeEngine.NO_ROUTE_ANSWER, notice)
        } else {
            assertNotNull("First hop should have IP", hops[0].ip)
            assertTrue("First hop RTT should be non-negative", hops[0].rttMs >= 0)
        }
    }

    @Test
    fun `onTransportHandOff evicts idle pooled sessions without locking active connections`() {
        SshConnectionManager.onTransportHandOff("CELLULAR", false)
        val summary = SshConnectionManager.poolSummary()
        assertEquals(0, summary.connectedSessions)
    }

    fun `validatePingSanity rejects impossible 2ms 3ms 5ms remote and Tailscale TUN pings while allowing realistic RTTs`() {
        val initial = FleetDataRepository.getInitialNodes().associateBy { it.hostname }
        val remote = initial.getValue("alpha")
        val other = initial.getValue("golf")

        // Impossible < 1ms values are always rejected
        assertFalse(RealNetworkProbeEngine.validatePingSanity(remote, 0L, "Public IP"))
        assertFalse(RealNetworkProbeEngine.validatePingSanity(remote, -1L, "Public IP"))

        // Remote VPS: 2ms, 3ms, 5ms over Tailscale/WAN are implausible; tens of ms are valid
        assertFalse(RealNetworkProbeEngine.validatePingSanity(remote, 2L, "Tailscale", "100.64.1.1"))
        assertFalse(RealNetworkProbeEngine.validatePingSanity(remote, 3L, "Public IP", "198.51.100.10"))
        assertFalse(RealNetworkProbeEngine.validatePingSanity(remote, 5L, "Tailscale", "100.64.1.1"))
        assertTrue(RealNetworkProbeEngine.validatePingSanity(remote, 28L, "Tailscale", "100.64.1.1"))
        assertTrue(RealNetworkProbeEngine.validatePingSanity(remote, 138L, "Public IP", "198.51.100.10"))

        assertFalse(RealNetworkProbeEngine.validatePingSanity(other, 3L, "Public IP", "198.51.100.16"))
        assertTrue(RealNetworkProbeEngine.validatePingSanity(other, 14L, "Public IP", "198.51.100.16"))

        // Same LAN: a 2ms RTT is legitimate
        val lanNode = FleetNode(hostname = "node-a", publicIp = "192.168.50.10")
        assertTrue(RealNetworkProbeEngine.validatePingSanity(lanNode, 2L, "LAN", "192.168.50.10"))
    }


    fun `sanitizeDecodedNode scrubs poisoned 2ms 3ms 5ms cached pings while preserving valid cached pings`() {
        val base = FleetDataRepository.getInitialNodes().first { it.hostname == "golf" }
        val poisonedNode = base.copy(
            status = "online",
            networkSpeed = base.networkSpeed.copy(pingMs = 2, lastMeasuredRoute = "Tailscale")
        )
        val scrubbed = FleetDataRepository.sanitizeDecodedNode(poisonedNode)
        assertNotNull(scrubbed)
        assertEquals(-1, scrubbed!!.networkSpeed.pingMs)

        val validNode = base.copy(
            status = "online",
            networkSpeed = base.networkSpeed.copy(pingMs = 34, lastMeasuredRoute = "Public IP")
        )
        val preserved = FleetDataRepository.sanitizeDecodedNode(validNode)
        assertNotNull(preserved)
        assertEquals(34, preserved!!.networkSpeed.pingMs)
    }


    @Test
    fun `isDeadSessionError distinguishes real transport failures from non-fatal errors and PersistentTerminalSession preserves buffer`() {
        assertTrue(SshEngine.isDeadSessionError(java.io.IOException("Broken pipe")))
        assertTrue(SshEngine.isDeadSessionError(com.jcraft.jsch.JSchException("session is down")))
        assertTrue(SshEngine.isDeadSessionError(RuntimeException("Socket closed")))
        assertFalse(SshEngine.isDeadSessionError(IllegalArgumentException("bad argument")))

        val term = SshEngine.terminalSession
        term.clearScreen()
        term.appendOutput("root@charlie:~# uptime\n")
        assertTrue(term.terminalText.text.contains("root@charlie:~# uptime"))
        term.resizeGrid("100×30", 100, 30)
        assertEquals("100×30", term.selectedGridPreset)
        assertTrue(term.terminalText.text.contains("root@charlie:~# uptime"))
    }
}
