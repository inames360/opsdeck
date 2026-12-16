package com.opsdeck.app

import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.model.SshConnectionManager
import com.opsdeck.app.ui.components.SftpPathHelper
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Pure-JVM regression tests for Cycle 4 (1.0.0-pre.36) concurrency, SSH channel accounting,
 * and SFTP path-traversal hardening. Uses RFC 5737 synthetic IPs only.
 */
class Pre36ConcurrencyAndSftpReliabilityTest {

    @Test
    fun sftpPathHelper_resolvesDotSegmentsAndBlocksTraversalFileNames() {
        assertEquals("/etc/xray", SftpPathHelper.normalizePath("/etc/nginx/../xray/./"))
        assertEquals("/etc", SftpPathHelper.normalizePath("/../../etc"))
        assertEquals("/", SftpPathHelper.normalizePath("/a/b/../.."))
        assertEquals("upload", SftpPathHelper.sanitizeFileName(".."))
        assertEquals("upload", SftpPathHelper.sanitizeFileName("."))
        assertEquals("upload", SftpPathHelper.sanitizeFileName("../.."))
        assertEquals("safe.txt", SftpPathHelper.sanitizeFileName("dir/safe\u0000\n.txt"))
    }

    @Test
    fun sshConnectionManager_channelAcquireAndReleaseBalancesCleanly() {
        val node = FleetNode(
            hostname = "bench-edge-1",
            publicIp = "203.0.113.42",
            tailscaleIp = "100.64.0.42",
            sshUser = "ops",
            sshPort = 22
        )
        // Acquire + release must be balanced and non-negative even if release is called extra times
        SshConnectionManager.acquireChannel(node)
        SshConnectionManager.releaseChannel(node)
        SshConnectionManager.releaseChannel(node)
        assertEquals(0, SshConnectionManager.evictIdleSessions(maxIdleMs = 1L))
    }
}
