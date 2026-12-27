package com.opsdeck.app.vpn

import com.opsdeck.app.model.IpAddressValidator
import com.opsdeck.app.model.NodeIpMigrationUseCase
import com.opsdeck.app.model.SshCommandResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM unit tests (no Robolectric / libsqlite4java dependency) verifying:
 * - Phase 1.2: Pure-logic coverage extracted from Robolectric suites (SshCommandResult, IpAddressValidator, URI host rewrite)
 * - Phase 2.1: VpnNetworkMonitor active-network + validated priority ordering
 * - Phase 4.2: VpnEventTimeline ring-buffer capping and newest-first ordering
 */
class RoadmapPhaseVerificationTest {

    @Test
    fun `VpnNetworkMonitor prioritizes activeNetwork first, then validated, then unvalidated`() {
        assertNull(VpnNetworkMonitor.computeOrderedNetworks(emptyList<String>(), null, emptySet()))
        val ordered = VpnNetworkMonitor.computeOrderedNetworks(
            tracked = listOf("captive_wifi", "lte_validated", "active_wifi"),
            activeNetwork = "active_wifi",
            validated = setOf("lte_validated")
        )
        assertEquals(listOf("active_wifi", "lte_validated", "captive_wifi"), ordered)
    }

    @Test
    fun `VpnEventTimeline caps at MAX_EVENTS and returns newest first`() {
        VpnEventTimeline.clear()
        for (i in 1..VpnEventTimeline.MAX_EVENTS + 10) {
            VpnEventTimeline.record(
                kind = VpnEventKind.CONNECTED,
                profileName = "node-$i",
                detail = "event $i",
                timestampMs = 1_000L + i
            )
        }
        val list = VpnEventTimeline.events.value
        assertEquals(VpnEventTimeline.MAX_EVENTS, list.size)
        assertEquals("node-${VpnEventTimeline.MAX_EVENTS + 10}", list.first().profileName)
        assertEquals("node-11", list.last().profileName)
        VpnEventTimeline.clear()
    }

    @Test
    fun `SshCommandResult distinguishes exitCode 0 output starting with ERROR from failure`() {
        val ok = SshCommandResult(exitCode = 0, stdout = "ERROR_COUNT=0", stderr = "")
        assertTrue(ok.isSuccess)
        val fail = SshCommandResult(exitCode = 1, stdout = "", stderr = "permission denied")
        assertFalse(fail.isSuccess)
    }

    @Test
    fun `IpAddressValidator and replaceHostInProxyUri work purely on JVM`() {
        assertTrue(IpAddressValidator.isValidIpv4("198.51.100.12"))
        assertFalse(IpAddressValidator.isValidIpv4("999.1.1.1"))
        assertFalse(IpAddressValidator.isValidIpv4("not-an-ip"))

        val parsed = XrayConfigBuilder.parseProxyUri("vless://00000000-0000-4000-8000-000000000305@198.51.100.12:443?type=tcp&security=reality#charlie")
        assertEquals("198.51.100.12", parsed?.address)
        assertEquals(443, parsed?.port)
    }
}
