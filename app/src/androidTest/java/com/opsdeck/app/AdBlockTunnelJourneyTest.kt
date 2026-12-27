package com.opsdeck.app

import android.content.Context
import android.net.VpnService
import android.os.ParcelFileDescriptor
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.platform.app.InstrumentationRegistry
import com.opsdeck.app.model.AppContainer
import com.opsdeck.app.vpn.BlockedSiteLog
import com.opsdeck.app.vpn.OpsDeckVpnService
import com.opsdeck.app.vpn.VpnConnectionState
import com.opsdeck.app.vpn.XrayCoreBridge
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/**
 * Starts the real Xray core and tunnel in Block Ad Only mode, which needs no VPN server, and checks from another
 * app (the shell) that a blocked domain is answered with 0.0.0.0 and counted.
 */
class AdBlockTunnelJourneyTest {

    @get:Rule
    val activity = ActivityScenarioRule(MainActivity::class.java)

    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val blocked = "ads.opsdeck-test.example.com"

    @Before
    fun setUp() {
        // Same as the user accepting Android's VPN dialog; prepare() then makes the app the active VPN, as the UI does
        shell("appops set ${context.packageName} ACTIVATE_VPN allow")
        assertNull("VPN permission was not granted", VpnService.prepare(context))
        AppContainer.get(context).securityPreferences.updateVpnSettings {
            // LAN sharing adds listeners and guard rules, and Xray refuses to start if it dislikes any rule
            it.copy(adBlockEnabled = true, adBlockOnlyMode = true, allowLanProxy = true, customBlockedDomains = listOf(blocked))
        }
    }

    @After
    fun tearDown() {
        OpsDeckVpnService.stopVpn(context)
        AppContainer.get(context).securityPreferences.updateVpnSettings {
            it.copy(adBlockOnlyMode = false, allowLanProxy = false, customBlockedDomains = emptyList())
        }
    }

    @Test
    fun tunnelBlocksADomainCountsItAndStops() {
        OpsDeckVpnService.startVpn(context, OpsDeckVpnService.PROFILE_ID_ADBLOCK_ONLY, honorSwitchRule = false)
        waitFor("tunnel connected") { state() == VpnConnectionState.CONNECTED }

        var answer = ""
        waitFor("blocked domain answered with 0.0.0.0", { answer }) {
            answer = shell("ping -c 1 -W 1 $blocked")
            answer.contains(SINKHOLED)
        }
        // This name does not exist either, so only the block above can explain an answer
        assertFalse(shell("ping -c 1 -W 1 not-blocked.opsdeck-test.example.com").contains(SINKHOLED))

        waitFor("block counted", { BlockedSiteLog.state.value.toString() }) {
            shell("ping -c 1 -W 1 $blocked")
            BlockedSiteLog.state.value.sites.any { it.domain == blocked }
        }
        assertTrue(BlockedSiteLog.state.value.count > 0)

        // A server test starts a second core in this process, which takes the log output away from the tunnel
        XrayCoreBridge.measureOutboundRealDelay(
            """{"log":{"loglevel":"error"},"inbounds":[],"outbounds":[{"protocol":"freedom"}]}""", "http://127.0.0.1:1/"
        )
        val before = BlockedSiteLog.state.value.count
        waitFor("blocks still counted after a server test", { BlockedSiteLog.state.value.toString() }) {
            shell("ping -c 1 -W 1 again.$blocked")
            BlockedSiteLog.state.value.count > before
        }

        OpsDeckVpnService.stopVpn(context)
        waitFor("tunnel stopped") { state() == VpnConnectionState.DISCONNECTED }
    }

    private fun state(): VpnConnectionState = OpsDeckVpnService.state.value.state

    private fun waitFor(what: String, detail: () -> String = { "" }, condition: () -> Boolean) {
        val endsAt = System.currentTimeMillis() + TIMEOUT_MS
        var done = condition()
        while (!done && System.currentTimeMillis() < endsAt) {
            Thread.sleep(500)
            done = condition()
        }
        assertTrue("Timed out: $what. ${detail()} Tunnel: ${OpsDeckVpnService.state.value}", done)
    }

    private fun shell(command: String): String {
        val output = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command)
        return ParcelFileDescriptor.AutoCloseInputStream(output).bufferedReader().use { it.readText() }
    }

    private companion object {
        const val TIMEOUT_MS = 45_000L

        /** ping connects to 0.0.0.0, which Linux treats as this device, and prints the address it ended up with. */
        const val SINKHOLED = "(127.0.0.1)"
    }
}
