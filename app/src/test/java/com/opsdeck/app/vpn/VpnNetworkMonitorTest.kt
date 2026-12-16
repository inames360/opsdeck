package com.opsdeck.app.vpn

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VpnNetworkMonitorTest {

    @Test
    fun `evaluateNetworkLoss ignores untracked networks without falsely signaling outage`() {
        val tracked = linkedSetOf("wifi", "cell")
        val validated = hashSetOf("wifi")

        val (wasTracked, allLost) = VpnNetworkMonitor.evaluateNetworkLoss(tracked, validated, "vpn0")

        assertFalse(wasTracked)
        assertFalse(allLost)
        assertEquals(linkedSetOf("wifi", "cell"), tracked)
        assertEquals(hashSetOf("wifi"), validated)
    }

    @Test
    fun `evaluateNetworkLoss does not report allLost when a secondary transport drops`() {
        val tracked = linkedSetOf("wifi", "cell")
        val validated = hashSetOf("wifi", "cell")

        val (wasTracked, allLost) = VpnNetworkMonitor.evaluateNetworkLoss(tracked, validated, "cell")

        assertTrue(wasTracked)
        assertFalse(allLost)
        assertEquals(linkedSetOf("wifi"), tracked)
        assertEquals(hashSetOf("wifi"), validated)
    }

    @Test
    fun `evaluateNetworkLoss reports allLost only when the final tracked network drops`() {
        val tracked = linkedSetOf("wifi")
        val validated = hashSetOf("wifi")

        val (wasTracked, allLost) = VpnNetworkMonitor.evaluateNetworkLoss(tracked, validated, "wifi")

        assertTrue(wasTracked)
        assertTrue(allLost)
        assertTrue(tracked.isEmpty())
        assertTrue(validated.isEmpty())
    }

    @Test
    fun `computeOrderedNetworks prioritizes active network then validated then unvalidated`() {
        assertNull(VpnNetworkMonitor.computeOrderedNetworks(emptyList<String>(), null, emptySet()))

        val ordered = VpnNetworkMonitor.computeOrderedNetworks(
            tracked = listOf("unval", "val", "active"),
            activeNetwork = "active",
            validated = setOf("val")
        )
        assertEquals(listOf("active", "val", "unval"), ordered)
    }
}
