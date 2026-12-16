package com.opsdeck.app.model

import java.io.EOFException
import java.io.FileNotFoundException
import java.net.SocketException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM unit tests for 1.0.0-pre.12 Phase 2.1 extractions ([SshRoutingPolicy]).
 */
class Pre12Phase2DecompositionTest {

    private val sampleNode = FleetNode(
        hostname = "golf",
        provider = "Vultr",
        region = "Tokyo",
        publicIp = "203.0.113.10",
        tailscaleIp = "100.64.0.10",
        sshPort = 2222,
        sshUser = "root"
    )

    @Test
    fun shellQuote_escapesSingleQuotesSafely() {
        assertEquals("'simple'", SshRoutingPolicy.shellQuote("simple"))
        assertEquals("'it'\\''s safe'", SshRoutingPolicy.shellQuote("it's safe"))
        assertEquals("''", SshRoutingPolicy.shellQuote(""))
    }

    @Test
    fun candidateHostsForNode_respectsRoutingModeAndVpnState() {
        assertEquals(
            listOf("100.64.0.10"),
            SshRoutingPolicy.candidateHostsForNode(sampleNode, "tailscale", appVpnConnected = true)
        )
        assertEquals(
            listOf("203.0.113.10"),
            SshRoutingPolicy.candidateHostsForNode(sampleNode, "public", appVpnConnected = false)
        )
        // Auto mode with VPN disconnected prefers Tailscale first
        assertEquals(
            listOf("100.64.0.10", "203.0.113.10"),
            SshRoutingPolicy.candidateHostsForNode(sampleNode, "auto", appVpnConnected = false)
        )
        // Auto mode with VPN connected prefers Public IP first (Tailscale TUN is revoked on Android)
        assertEquals(
            listOf("203.0.113.10", "100.64.0.10"),
            SshRoutingPolicy.candidateHostsForNode(sampleNode, "auto", appVpnConnected = true)
        )
    }

    @Test
    fun candidatePortsForNode_addsPort22FallbackOnlyOnTailscaleForListedHosts() {
        assertEquals(
            listOf(2222, 22),
            SshRoutingPolicy.candidatePortsForNode(sampleNode, "100.64.0.10", listOf("GOLF"))
        )
        assertEquals(
            listOf(2222),
            SshRoutingPolicy.candidatePortsForNode(sampleNode, "203.0.113.10", listOf("golf"))
        )
        assertEquals(
            listOf(2222),
            SshRoutingPolicy.candidatePortsForNode(sampleNode, "100.64.0.10", emptyList())
        )
    }

    @Test
    fun isDeadSessionError_distinguishesLocalFsErrorsFromTransportDrops() {
        assertFalse(SshRoutingPolicy.isDeadSessionError(FileNotFoundException("socket closed in filename")))
        assertFalse(SshRoutingPolicy.isDeadSessionError(IllegalArgumentException("bad argument")))
        assertTrue(SshRoutingPolicy.isDeadSessionError(SocketException("reset")))
        assertTrue(SshRoutingPolicy.isDeadSessionError(EOFException("eof")))
        assertTrue(SshRoutingPolicy.isDeadSessionError(RuntimeException("wrapper", IllegalStateException("Session is down"))))
        assertTrue(SshRoutingPolicy.isDeadSessionError(RuntimeException("SSH_MSG_DISCONNECT: 11")))
    }
}
