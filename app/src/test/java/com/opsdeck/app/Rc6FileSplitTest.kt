package com.opsdeck.app

import com.opsdeck.app.model.SshConnectionManager
import com.opsdeck.app.model.SshPoolSlot
import com.opsdeck.app.ui.vpn.VpnProfileEditorFields
import com.opsdeck.app.vpn.VpnConnectionState
import com.opsdeck.app.vpn.VpnCoreLaunchSupport
import com.opsdeck.app.vpn.VpnHealth
import com.opsdeck.app.vpn.VpnProfile
import com.opsdeck.app.vpn.VpnRoutingMode
import com.opsdeck.app.vpn.VpnServerSwitchRule
import com.opsdeck.app.vpn.XrayConfigBuilder
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * 1.0.0-rc.6 architecture step 2: the six files that were close to the 900-line gate are split, and the
 * pieces that moved out keep the behaviour they had inside the big files.
 */
@RunWith(RobolectricTestRunner::class)
class Rc6FileSplitTest {

    private val projectDir: File get() = File(System.getProperty("opsdeck.projectDir") ?: ".")
    private val mainDir: File get() = File(projectDir, "app/src/main/java/com/opsdeck/app")

    @Test
    fun splitFilesKeepHeadroomUnderTheLineGate() {
        val ceilings = mapOf(
            "vpn/OpsDeckVpnService.kt" to 830,
            "model/SshConnectionManager.kt" to 830,
            "ui/screens/ActionsScreen.kt" to 800,
            "ui/screens/MetricsScreen.kt" to 600,
            "ui/screens/DashboardScreen.kt" to 600,
            "ui/vpn/VpnProfileEditorDialog.kt" to 800
        )
        ceilings.forEach { (path, max) ->
            val lines = File(mainDir, path).readLines().size
            assertTrue("$path has $lines lines, ceiling $max", lines <= max)
        }
    }

    @Test
    fun connectedStatusMessageMatchesTheOldServiceText() {
        assertEquals(
            "Ads only · Direct internet (no VPN proxy)",
            VpnCoreLaunchSupport.connectedStatusMessage(true, false, VpnRoutingMode.GLOBAL_NO_ROUTING, true, true)
        )
        val mode = VpnRoutingMode.GLOBAL_NO_ROUTING
        assertEquals(
            "Connected · ${mode.label} · AdBlock ON · Low Power",
            VpnCoreLaunchSupport.connectedStatusMessage(false, false, mode, true, true)
        )
        assertEquals(
            "Proxy Only (:10808/:10809) · ${mode.label}",
            VpnCoreLaunchSupport.connectedStatusMessage(false, true, mode, false, false)
        )
    }

    @Test
    fun launchSnapshotsCarryTheSessionLabels() {
        val labels = VpnCoreLaunchSupport.SessionLabels(
            profileName = "Edge", profileId = "p1", routingMode = VpnRoutingMode.GLOBAL_NO_ROUTING,
            adBlockOn = true, adBlockDomainCount = 42, lowPower = false, perAppSummary = "All Apps"
        )
        val connecting = VpnCoreLaunchSupport.connectingSnapshot(labels)
        assertEquals(VpnConnectionState.CONNECTING, connecting.state)
        assertEquals("Starting Xray-core (Edge)…", connecting.statusMessage)
        assertEquals(42, connecting.adBlockDomainCount)

        val error = VpnCoreLaunchSupport.errorSnapshot(labels, "boom")
        assertEquals(VpnConnectionState.ERROR, error.state)
        assertEquals("p1", error.activeProfileId)
        assertTrue(error.adBlockEnabled)

        val connected = VpnCoreLaunchSupport.connectedSnapshot(
            labels, "Connected", nowMs = 1_000L, initialMeasuredDelay = -1L,
            switchRule = VpnServerSwitchRule.MANUAL_FAILOVER, switchReason = "", isAdBlockOnly = false, sessionId = 7L
        )
        assertEquals(VpnConnectionState.CONNECTED, connected.state)
        assertEquals(1_000L, connected.connectedSinceMs)
        assertEquals(-1L, connected.lastDelayMs)
        assertEquals(0L, connected.lastAutoCheckMs)
        assertEquals(VpnHealth.VERIFYING, connected.health)
        assertEquals(7L, connected.sessionId)

        val measured = VpnCoreLaunchSupport.connectedSnapshot(
            labels, "Connected", nowMs = 2_000L, initialMeasuredDelay = 85L,
            switchRule = VpnServerSwitchRule.MANUAL_FAILOVER, switchReason = "", isAdBlockOnly = true, sessionId = 8L
        )
        assertEquals(85L, measured.lastDelayMs)
        assertEquals(2_000L, measured.lastAutoCheckMs)
        assertEquals(VpnHealth.OK, measured.health)

        val profile = VpnProfile(id = "p2", name = "Bad", vlessUri = "")
        val bad = VpnCoreLaunchSupport.profileErrorSnapshot(profile, "needs a link")
        assertEquals("Bad", bad.activeProfileName)
        assertEquals("needs a link", bad.statusMessage)
        assertFalse(bad.adBlockEnabled)
    }

    @Test
    fun poolSlotHelpersGroupTheSameFieldUpdates() {
        val slot = SshPoolSlot()
        slot.state = SshConnectionManager.State.CONNECTED
        slot.reuseCount = 3
        slot.endpoint = SshConnectionManager.Endpoint("203.0.113.30", 22)
        slot.activeChannels.set(2)
        assertNull("detach of an empty slot returns nothing", slot.detach())
        assertEquals(2, slot.activeChannels.get())

        slot.forgetSession()
        assertEquals(SshConnectionManager.State.IDLE, slot.state)
        assertEquals(0, slot.reuseCount)
        assertNull(slot.endpoint)
        assertEquals("forgetSession leaves open channels counted", 2, slot.activeChannels.get())

        slot.state = SshConnectionManager.State.BACKOFF
        slot.retryAtNanos = 123L
        slot.consecutiveFailures = 4
        assertTrue(slot.clearNetworkBackoff())
        assertEquals(SshConnectionManager.State.IDLE, slot.state)
        assertNull(slot.retryAtNanos)
        assertEquals(0, slot.consecutiveFailures)
        assertFalse(slot.clearNetworkBackoff())

        slot.state = SshConnectionManager.State.AUTH_LOCKED
        slot.authFailures = 2
        slot.lastFailureKind = SshConnectionManager.FailureKind.AUTH
        repeat(5) { slot.loginBudget.loginStarts(isPtyRecovery = false, nowNanos = 1L) }
        assertNotNull(slot.loginBudget.refusal(isPtyRecovery = false, nowNanos = 2L))
        slot.resetLockout()
        assertEquals(SshConnectionManager.State.IDLE, slot.state)
        assertEquals(0, slot.authFailures)
        assertNull(slot.lastFailureKind)
        assertNull(slot.loginBudget.refusal(isPtyRecovery = false, nowNanos = 2L))

        slot.lastError = "x"
        slot.markConnected()
        assertEquals(SshConnectionManager.State.CONNECTED, slot.state)
        assertNull(slot.lastError)
        assertTrue(slot.lastActivityEpochMs > 0L)
    }

    @Test
    fun editorFieldsRoundTripAShareLink() {
        val uri = "vless://11111111-2222-3333-4444-555555555555@198.51.100.10:8443" +
            "?security=tls&sni=edge.example.net&alpn=h2%2Chttp%2F1.1&allowInsecure=1" +
            "&type=grpc&serviceName=svc&mode=multi&authority=auth.example.net#Edge"
        val parsed = XrayConfigBuilder.parseProxyUri(uri)
        assertNotNull(parsed)
        val fields = VpnProfileEditorFields(parsed)
        assertEquals("198.51.100.10", fields.address)
        assertEquals("8443", fields.portText)
        assertEquals("grpc", fields.network)
        assertEquals("gRPC service name is edited in the path field", "svc", fields.path)

        val rebuilt = XrayConfigBuilder.parseProxyUri(fields.buildUri("Edge"))
        assertNotNull(rebuilt)
        assertEquals(parsed?.address, rebuilt?.address)
        assertEquals(parsed?.port, rebuilt?.port)
        assertEquals(parsed?.uuid, rebuilt?.uuid)
        assertEquals(parsed?.sni, rebuilt?.sni)
        assertEquals(parsed?.serviceName, rebuilt?.serviceName)
        assertEquals("h2,http/1.1", rebuilt?.alpn)
        assertEquals("multi", rebuilt?.grpcMode)
        assertEquals("auth.example.net", rebuilt?.authority)
        assertEquals(true, rebuilt?.allowInsecure)

        val xhttpUri = "vless://11111111-2222-3333-4444-555555555555@198.51.100.10:443" +
            "?security=tls&sni=edge.example.net&type=xhttp&path=%2Fxhttp&mode=stream-up#EdgeX"
        val parsedXhttp = requireNotNull(XrayConfigBuilder.parseProxyUri(xhttpUri))
        val empty = VpnProfileEditorFields(null)
        assertEquals("vless", empty.protocol)
        assertEquals("tcp", empty.network)
        assertEquals("No link until address and UUID are set", "", empty.buildUri("x"))
        empty.applyParsed(parsedXhttp)
        assertEquals("198.51.100.10", empty.address)
        assertEquals("/xhttp", empty.path)
        assertEquals("stream-up", XrayConfigBuilder.parseProxyUri(empty.buildUri("EdgeX"))?.xhttpMode)
    }
}
