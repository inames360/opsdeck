package com.opsdeck.app

import com.opsdeck.app.model.CommandLogFingerprint
import com.opsdeck.app.model.SshCommandCatalog
import com.opsdeck.app.model.SshRoutingPolicy
import java.io.EOFException
import java.io.FileNotFoundException
import java.net.SocketException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.0.0-rc.8: `:core:ssh` holds the pure SSH policy and command text, testable with no app types. */
class CoreSshModuleTest {

    @Test
    fun `candidate hosts follow the routing mode`() {
        val ts = "100.64.0.20"
        val pub = "203.0.113.50"
        assertEquals(listOf(ts), SshRoutingPolicy.candidateHosts(ts, pub, "tailscale", appVpnConnected = true))
        assertEquals(listOf(pub), SshRoutingPolicy.candidateHosts("", pub, "tailscale", appVpnConnected = false))
        assertEquals(listOf(pub), SshRoutingPolicy.candidateHosts(ts, pub, "public", appVpnConnected = false))
        assertEquals(listOf(ts, pub), SshRoutingPolicy.candidateHosts(ts, pub, "auto", appVpnConnected = false))
        assertEquals(listOf(pub, ts), SshRoutingPolicy.candidateHosts(ts, pub, "auto", appVpnConnected = true))
    }

    @Test
    fun `port 22 fallback only applies on the tailscale address of a listed host`() {
        val ts = "100.64.0.20"
        assertEquals(listOf(2022, 22), SshRoutingPolicy.candidatePorts("Edge-A", ts, 2022, ts, listOf("edge-a")))
        assertEquals(listOf(2022), SshRoutingPolicy.candidatePorts("Edge-A", ts, 2022, "203.0.113.50", listOf("edge-a")))
        assertEquals(listOf(2022), SshRoutingPolicy.candidatePorts("Edge-A", ts, 2022, ts, emptyList()))
    }

    @Test
    fun `dead session classification ignores local file errors`() {
        assertTrue(SshRoutingPolicy.isDeadSessionError(SocketException("reset")))
        assertTrue(SshRoutingPolicy.isDeadSessionError(RuntimeException("wrap", EOFException())))
        assertTrue(SshRoutingPolicy.isDeadSessionError(IllegalStateException("Session is down")))
        assertFalse(SshRoutingPolicy.isDeadSessionError(FileNotFoundException("/tmp/x")))
        assertFalse(SshRoutingPolicy.isDeadSessionError(IllegalArgumentException("bad input")))
    }

    @Test
    fun `vless extraction command uses the given dns domain and quotes its inputs`() {
        val cmd = SshCommandCatalog.extractXrayVlessUri("edge-a", "198.51.100.13", "example.net")
        assertTrue(cmd.contains("edge-a"))
        assertTrue(cmd.contains("198.51.100.13"))
        assertTrue(cmd.contains("DNS_DOMAIN='example.net'"))
        assertEquals("'it'\\''s'", SshCommandCatalog.shellQuote("it's"))

        val blankDomainCmd = SshCommandCatalog.extractXrayVlessUri("edge-v6", "2001:db8::1", "  ")
        assertTrue(blankDomainCmd.contains("DNS_DOMAIN=''"))
        assertTrue(blankDomainCmd.contains("DIAL_IP=\"[\$NODE_IP]\""))
        assertFalse(blankDomainCmd.contains("\$NODE_HOST.:443"))

        val unsafeDomainCmd = SshCommandCatalog.extractXrayVlessUri("edge-a", "198.51.100.13", "example.net;id")
        assertTrue(unsafeDomainCmd.contains("DNS_DOMAIN='example.net;id'"))
        assertTrue(cmd.contains("PORT=\$(printf '%s' \"\$CONTENT\" | grep -oE"))
        assertTrue(cmd.contains("NET=\$(printf '%s' \"\$CONTENT\" | grep -oE"))
        assertTrue(cmd.contains("WS_PATH="))
        assertTrue(cmd.contains("GRPC_SVC="))
        assertTrue(cmd.contains("EFF_NET=\"\${NET:-xhttp}\""))
    }

    @Test
    fun `command fingerprint never contains the command text`() {
        val secret = "echo hunter2-placeholder | sudo -S true"
        val fp = CommandLogFingerprint.of(secret)
        assertFalse(fp.contains("hunter2-placeholder"))
    }
}
