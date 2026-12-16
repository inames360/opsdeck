package com.opsdeck.app.vpn

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.0.0-pre.98: transport handoff rules extracted from OpsDeckVpnService. */
class Pre98VpnHandoffTrackerTest {

    @Test
    fun `first network after registration does not trigger a verify`() {
        val t = VpnTransportHandoffTracker()
        assertFalse(t.onOrderChanged(101L, hasNetworks = true))
        assertFalse(t.onOrderChanged(101L, hasNetworks = true))
    }

    @Test
    fun `primary network change triggers one verify`() {
        val t = VpnTransportHandoffTracker()
        t.onOrderChanged(101L, true)
        assertTrue(t.onOrderChanged(202L, true))
        assertFalse(t.onOrderChanged(202L, true))
    }

    @Test
    fun `regain after total loss triggers a verify even on the same network`() {
        val t = VpnTransportHandoffTracker()
        t.onOrderChanged(101L, true)
        t.onAllNetworksLost()
        assertFalse(t.onOrderChanged(null, hasNetworks = false))
        assertTrue(t.isAwaitingRegain)
        assertTrue(t.onOrderChanged(101L, true))
        assertFalse(t.isAwaitingRegain)
    }

    @Test
    fun `reset forgets the previous primary and pending regain`() {
        val t = VpnTransportHandoffTracker()
        t.onOrderChanged(101L, true)
        t.onAllNetworksLost()
        t.reset()
        assertFalse(t.onOrderChanged(202L, true))
    }
}
