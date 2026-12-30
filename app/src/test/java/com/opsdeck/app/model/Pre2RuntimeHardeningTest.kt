package com.opsdeck.app.model

import com.opsdeck.app.vpn.OpsDeckVpnService
import com.opsdeck.app.vpn.VpnConnectionState
import com.opsdeck.app.vpn.VpnRuntimeSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Pre2RuntimeHardeningTest {
    private val pool = SshPool()

    @Test
    fun `isProxyTunnelConnected returns false for Block Ad Only and non-connected states`() {
        val normalConnected = VpnRuntimeSnapshot(
            state = VpnConnectionState.CONNECTED,
            activeProfileId = "demo-profile"
        )
        val adBlockOnlyConnected = VpnRuntimeSnapshot(
            state = VpnConnectionState.CONNECTED,
            activeProfileId = OpsDeckVpnService.PROFILE_ID_ADBLOCK_ONLY
        )
        val connecting = VpnRuntimeSnapshot(
            state = VpnConnectionState.CONNECTING,
            activeProfileId = "demo-profile"
        )
        val disconnected = VpnRuntimeSnapshot(
            state = VpnConnectionState.DISCONNECTED,
            activeProfileId = "demo-profile"
        )

        assertTrue(HttpTransport.isProxyTunnelConnected(normalConnected))
        assertFalse(HttpTransport.isProxyTunnelConnected(adBlockOnlyConnected))
        assertFalse(HttpTransport.isProxyTunnelConnected(connecting))
        assertFalse(HttpTransport.isProxyTunnelConnected(disconnected))
    }

    @Test
    fun `closeAllShells disconnects every open terminal tab slot`() {
        val tab1 = pool.tabs.first
        val tab2 = pool.tabs.openNew()
        try {
            tab1.isConnected = true
            tab2.isConnected = true
            pool.shells.slotFor(tab1.sessionId).manualShellDisconnect.set(false)
            pool.shells.slotFor(tab2.sessionId).manualShellDisconnect.set(false)

            pool.shells.closeAll("credentials_changed")

            assertTrue(pool.shells.slotFor(tab1.sessionId).manualShellDisconnect.get())
            assertTrue(pool.shells.slotFor(tab2.sessionId).manualShellDisconnect.get())
            assertFalse(tab1.isConnected)
            assertFalse(tab2.isConnected)
        } finally {
            pool.tabs.close(tab2.sessionId)
        }
    }

    @Test
    fun `shellQuote safely escapes single quotes and preserves leading-dash paths`() {
        assertEquals("'-rf'", SshRoutingPolicy.shellQuote("-rf"))
        assertEquals("'/tmp/a'\\''b'", SshRoutingPolicy.shellQuote("/tmp/a'b"))
    }
}
