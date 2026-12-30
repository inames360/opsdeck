package com.opsdeck.app.model

import com.jcraft.jsch.HostKeyRepository
import com.jcraft.jsch.JSch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.FileNotFoundException
import java.net.SocketException
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets

class Pre86SshCoreAndPortForwardTest {

    private fun fakeEd25519HostKey(seedByte: Byte): ByteArray {
        val algo = "ssh-ed25519".toByteArray(StandardCharsets.US_ASCII)
        val pub = ByteArray(32) { seedByte }
        val buf = ByteBuffer.allocate(4 + algo.size + 4 + pub.size)
        buf.putInt(algo.size)
        buf.put(algo)
        buf.putInt(pub.size)
        buf.put(pub)
        return buf.array()
    }

    @Test
    fun tofuHostKeyRepository_pinsFirstUseAndBlocksMismatch() {
        val pinned = mutableListOf<String>()
        val repo = TofuHostKeyRepository(
            jsch = JSch(),
            knownHostsLines = emptyList(),
            strictChecking = false,
            onTrustNewHost = { pinned.add(it) }
        )

        assertEquals(HostKeyRepository.NOT_INCLUDED, repo.check("10.0.0.1", ByteArray(0)))
        assertTrue(pinned.isEmpty())

        val key1 = fakeEd25519HostKey(0x11)
        assertEquals(HostKeyRepository.OK, repo.check("10.0.0.1", key1))
        assertEquals(1, pinned.size)
        assertEquals(HostKeyRepository.OK, repo.check("10.0.0.1", key1))

        val key2 = fakeEd25519HostKey(0x22)
        assertEquals(HostKeyRepository.CHANGED, repo.check("10.0.0.1", key2))
        assertEquals(1, pinned.size)
    }

    @Test
    fun tofuHostKeyRepository_strictModeRejectsUnknownHosts() {
        val pinned = mutableListOf<String>()
        val repo = TofuHostKeyRepository(
            jsch = JSch(),
            knownHostsLines = emptyList(),
            strictChecking = true,
            onTrustNewHost = { pinned.add(it) }
        )
        assertEquals(HostKeyRepository.NOT_INCLUDED, repo.check("10.0.0.2", fakeEd25519HostKey(0x33)))
        assertTrue(pinned.isEmpty())
    }

    @Test
    fun portForwardManager_validatesHostAndPortBounds() {
        assertNull(SshPortForwardManager.validateForwardRequest("127.0.0.1", 8080, 0))
        assertNull(SshPortForwardManager.validateForwardRequest("127.0.0.1", 443, 8443))

        assertNotNull(SshPortForwardManager.validateForwardRequest("   ", 8080, 0))
        assertNotNull(SshPortForwardManager.validateForwardRequest("127.0.0.1", 0, 0))
        assertNotNull(SshPortForwardManager.validateForwardRequest("127.0.0.1", 65536, 0))
        assertNotNull(SshPortForwardManager.validateForwardRequest("127.0.0.1", 8080, -1))
        assertNotNull(SshPortForwardManager.validateForwardRequest("127.0.0.1", 8080, 65536))
    }

    @Test
    fun sshRoutingPolicy_ordersDualRoutesAndClassifiesDeadSessions() {
        val node = FleetNode(
            hostname = "edge-1",
            publicIp = "203.0.113.10",
            tailscaleIp = "100.64.0.10",
            sshPort = 2222
        )
        assertEquals(
            listOf("100.64.0.10", "203.0.113.10"),
            SshRoutingPolicy.candidateHostsForNode(node, "dual", appVpnConnected = false)
        )
        assertEquals(
            listOf("203.0.113.10", "100.64.0.10"),
            SshRoutingPolicy.candidateHostsForNode(node, "dual", appVpnConnected = true)
        )
        assertFalse(SshRoutingPolicy.isDeadSessionError(FileNotFoundException("missing local file")))
        assertTrue(SshRoutingPolicy.isDeadSessionError(SocketException("Broken pipe")))
    }

    @Test
    fun sshConnectionManager_activeChannelRefcountIsBalancedAndSafe() {
        val node = FleetNode(
            hostname = "pool-test",
            publicIp = "203.0.113.20",
            tailscaleIp = "100.64.0.20",
            sshPort = 22
        )
        val pool = SshPool()
        pool.identity.configure("", "example", "")
        pool.sessions.testAcquireInterceptor = { _, _ -> JSch().getSession("ops", node.publicIp, 22) }
        val lease = runBlocking { pool.hold(node) }
        assertEquals(1, pool.sessions.usesOf(node))
        assertEquals(0, pool.sessions.evictIdleSessions(maxIdleMs = 1L))
        lease.release()
        assertEquals(0, pool.sessions.usesOf(node))
        assertEquals(0, pool.sessions.evictIdleSessions(maxIdleMs = 1L))
    }
}
