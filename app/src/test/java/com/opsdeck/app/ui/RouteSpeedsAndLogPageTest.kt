package com.opsdeck.app.ui

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import com.opsdeck.app.model.AppContainer
import com.opsdeck.app.ui.screens.VpnScreen
import com.opsdeck.app.ui.theme.OpsDeckTheme
import com.opsdeck.app.ui.theme.ThemeMode
import com.opsdeck.app.vpn.BackgroundLimits
import com.opsdeck.app.vpn.ConnectionLog
import com.opsdeck.app.vpn.OpsDeckVpnService
import com.opsdeck.app.vpn.RouteLane
import com.opsdeck.app.vpn.RouteStandIn
import com.opsdeck.app.vpn.TrafficKind
import com.opsdeck.app.vpn.VpnConnectionState
import com.opsdeck.app.vpn.VpnPlace
import com.opsdeck.app.vpn.VpnProfile
import com.opsdeck.app.vpn.VpnReport
import com.opsdeck.app.vpn.VpnRuntimeSnapshot
import com.opsdeck.app.vpn.VpnSettings
import com.opsdeck.app.vpn.routeTraffic
import com.opsdeck.app.vpn.withPlace
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The speed of every route on the VPN page, and the log of the connections with its switch. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w400dp-h860dp-xhdpi")
class RouteSpeedsAndLogPageTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val context get() = composeRule.activity.applicationContext
    private val settings = VpnSettings(
        profiles = listOf("Osaka" to "JP", "Kowloon" to "HK").mapIndexed { i, (name, country) ->
            VpnProfile(id = "p$i", name = name, countryCode = country, vlessUri = "vless://11111111-2222-3333-4444-555555555555@node-$i.example.net:443?security=tls&type=ws")
        },
        activeProfileId = "p0"
    ).withPlace(VpnPlace.MAINLAND)

    @Before
    fun setUp() {
        androidx.work.testing.WorkManagerTestInitHelper.initializeTestWorkManager(context)
        OpsDeckVpnService.resetStateForTests()
        ConnectionLog.resetForTests()
    }

    @After
    fun tearDown() {
        OpsDeckVpnService.resetStateForTests()
        ConnectionLog.setOn(context, false)
        ConnectionLog.resetForTests()
    }

    private fun show(s: VpnSettings = settings) {
        AppContainer.get(context).securityPreferences.saveVpnSettings(s)
        composeRule.setContent { OpsDeckTheme(themeMode = ThemeMode.DARK) { VpnScreen(nodes = emptyList()) } }
    }

    private fun list() = composeRule.onAllNodes(hasScrollToNodeAction()).onFirst()
    private fun count(text: String) = composeRule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().size

    private fun connected(standIns: List<RouteStandIn> = emptyList()) {
        val routes = settings.routeTraffic().map { route ->
            when (route.lane) {
                RouteLane.AI -> route.copy(rxBytesPerSec = 2_048L, txBytesPerSec = 512L, totalBytes = 3_145_728L)
                RouteLane.SERVER -> route.copy(rxBytesPerSec = 10_240L, totalBytes = 1_048_576L)
                else -> route
            }
        }
        fakeVpnSession(VpnRuntimeSnapshot(state = VpnConnectionState.CONNECTED, activeProfileId = "p0", activeProfileName = "Osaka", standIns = standIns, routeTraffic = routes))
    }

    @Test
    fun everyRouteHasItsOwnSpeed() {
        connected()
        show()
        listOf(
            "AI, Japan, ↓ 2 KB/s, ↑ 512 B/s, 3.0 MB total", "Hong Kong, Hong Kong, ↓ 0 B/s, ↑ 0 B/s, 0 B total",
            "China, No VPN, ↓ 0 B/s, ↑ 0 B/s, 0 B total", "Everything else, Main server, ↓ 10 KB/s, ↑ 0 B/s, 1.0 MB total"
        ).forEach { composeRule.onNodeWithContentDescription(it).assertExists() }
        assertEquals("nothing went past the routes yet", 0, count("Home network, other"))
        assertEquals("the routes say it", 0, count("Without VPN:"))
    }

    @Test
    fun aRouteThatUsesAnotherServerForNowSaysSo() {
        connected(listOf(RouteStandIn(TrafficKind.AI, "JP", "SG")))
        show()
        composeRule.onNode(hasContentDescription("AI, Singapore (for now)", substring = true)).assertExists()
    }

    @Test
    fun withoutRoutesTheTwoSpeedsStay() {
        fakeVpnSession(VpnRuntimeSnapshot(state = VpnConnectionState.CONNECTED, activeProfileId = "p0", activeProfileName = "Osaka", directTotalRxBytes = 1_048_576L))
        show(settings.copy(trafficRoutesEnabled = false))
        assertEquals(1, count("Without VPN:"))
    }

    @Test
    fun theSwitchOnTheFirstPageTurnsTheLogOnAndOff() {
        show()
        val switch = hasContentDescription("Connection log") and isToggleable()
        list().performScrollToNode(switch)
        composeRule.onNode(switch).assertIsOff().performClick()
        assertTrue(ConnectionLog.isOn.value)
        composeRule.onNode(switch).assertIsOn().performClick()
        assertFalse(ConnectionLog.isOn.value)
    }

    @Test
    fun theLogShowsEveryConnectionAndOnlyProblemsOnRequest() {
        show()
        ConnectionLog.setOn(context, true)
        val row = hasText("Connection log") and hasClickAction()
        list().performScrollToNode(row)
        composeRule.onNode(row).performClick()
        composeRule.waitForIdle()
        assertEquals(1, count("Nothing yet."))
        assertEquals(1, count("The VPN is off, so nothing is logged now."))

        listOf("route-ai.proxy", "route-cn.direct").forEachIndexed { i, outbound ->
            ConnectionLog.onLine("x [Info] [$i] proxy/tun: processing from tcp:172.19.0.1:${40_000 + i} to tcp:198.51.100.$i:443")
            ConnectionLog.onLine("x [Info] [$i] app/dispatcher: taking detour [$outbound] for [tcp:198.51.100.$i:443]")
        }
        ConnectionLog.onLine("x [Info] [1] proxy/freedom: failed to open connection to tcp:198.51.100.1:443 > connect: no route to host")
        composeRule.waitUntil(10_000) { count("198.51.100.0:443") == 1 }
        list().performScrollToNode(hasText("China · No VPN · failed: connect: no route to host"))

        composeRule.onNode(hasText("Problems 1") and hasClickAction()).performClick()
        composeRule.waitForIdle()
        assertEquals(0, count("198.51.100.0:443"))
        assertEquals(1, count("198.51.100.1:443"))

        val report = VpnReport.build(context, settings, BackgroundLimits.read(context))
        assertTrue(report, report.contains("tcp 198.51.100.1:443 -> Chinese sites, no VPN, failed: connect: no route to host"))

        composeRule.onNode(hasText("Clear") and hasClickAction()).performClick()
        composeRule.waitForIdle()
        assertTrue(ConnectionLog.connections().isEmpty())
        assertFalse(VpnReport.build(context, settings, BackgroundLimits.read(context)).contains("Connection log"))
    }
}
