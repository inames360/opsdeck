package com.opsdeck.app.ui

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import com.opsdeck.app.model.AppContainer
import com.opsdeck.app.ui.screens.VpnScreen
import com.opsdeck.app.ui.theme.OpsDeckTheme
import com.opsdeck.app.ui.theme.ThemeMode
import com.opsdeck.app.ui.vpn.adBlockFreshnessText
import com.opsdeck.app.ui.vpn.routesValue
import com.opsdeck.app.ui.vpn.sessionTotal
import com.opsdeck.app.vpn.OpsDeckVpnService
import com.opsdeck.app.vpn.TrafficKind
import com.opsdeck.app.vpn.TrafficRoute
import com.opsdeck.app.vpn.VpnConnectionState
import com.opsdeck.app.vpn.VpnHealth
import com.opsdeck.app.vpn.VpnProfile
import com.opsdeck.app.vpn.VpnRuntimeSnapshot
import com.opsdeck.app.vpn.VpnSettings
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What 1.1.0-rc.9 made easier on the VPN pages. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w400dp-h860dp-xhdpi")
class Rc9UxTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val prefs get() = AppContainer.get(composeRule.activity.applicationContext).securityPreferences
    private val servers = listOf("Tokyo" to "JP", "Singapore" to "SG").mapIndexed { i, (name, country) ->
        VpnProfile(
            id = "p$i", name = name, countryCode = country,
            vlessUri = "vless://11111111-2222-3333-4444-555555555555@node-$i.example.net:443?security=tls&type=ws&host=node-$i.example.net&path=/x"
        )
    }
    private val base = VpnSettings(profiles = servers, activeProfileId = "p0")

    @Before
    fun setUp() {
        androidx.work.testing.WorkManagerTestInitHelper.initializeTestWorkManager(composeRule.activity.applicationContext)
        OpsDeckVpnService.resetStateForTests()
    }

    @After
    fun tearDown() = OpsDeckVpnService.resetStateForTests()

    private fun show(settings: VpnSettings) {
        prefs.saveVpnSettings(settings)
        composeRule.setContent { OpsDeckTheme(themeMode = ThemeMode.DARK) { VpnScreen(nodes = emptyList()) } }
    }

    private fun tap(label: String) {
        composeRule.onNode(hasText(label) and hasClickAction()).performClick()
        composeRule.waitForIdle()
    }

    private fun list() = composeRule.onAllNodes(hasScrollToNodeAction()).onFirst()

    @Test
    fun aServerWithoutTrafficOffersTheOtherOnes() {
        fakeVpnSession(VpnRuntimeSnapshot(state = VpnConnectionState.CONNECTED, health = VpnHealth.DEGRADED, activeProfileId = "p0", activeProfileName = "Tokyo"))
        show(base)
        composeRule.onNodeWithText("Fix it").assertIsDisplayed()
        tap("Other server")
        composeRule.onNodeWithText("Who chooses the main server").assertIsDisplayed()
        composeRule.onNodeWithText("Singapore").assertIsDisplayed()
    }

    @Test
    fun theOnlyServerOffersNoOtherOne() {
        fakeVpnSession(VpnRuntimeSnapshot(state = VpnConnectionState.ERROR, activeProfileId = "p0", activeProfileName = "Tokyo", statusMessage = "It failed"))
        show(base.copy(profiles = servers.take(1)))
        composeRule.onNodeWithText("Fix it").assertIsDisplayed()
        composeRule.onNodeWithText("Other server").assertDoesNotExist()
    }

    @Test
    fun theServersAreOnTheFirstScreen() {
        show(base)
        tap("Main server")
        composeRule.onNodeWithText("Singapore").assertIsDisplayed()
    }

    private fun openAdBlock() {
        list().performScrollToNode(hasText("Block ads"))
        tap("Block ads")
    }

    @Test
    fun blockingStartsWhereItIsMissed() {
        show(base)
        openAdBlock()
        composeRule.onNodeWithText("Not connected, so no ads are blocked now").assertIsDisplayed()
        composeRule.onNode(hasText("Connect VPN") and hasClickAction()).assertIsDisplayed()
    }

    @Test
    fun withoutAServerBlockingStartsWithoutTheVpn() {
        prefs.isVpnSetupDone = true
        show(VpnSettings(profiles = emptyList(), adBlockOnlyMode = false))
        openAdBlock()
        composeRule.onNode(hasText("Start ad blocking without VPN") and hasClickAction()).assertIsDisplayed()
    }

    @Test
    fun aRunningTunnelOffersNoSecondStart() {
        fakeVpnSession(VpnRuntimeSnapshot(state = VpnConnectionState.CONNECTED, activeProfileId = "p0", activeProfileName = "Tokyo", adBlockEnabled = true))
        show(base)
        openAdBlock()
        composeRule.onNodeWithText("Not connected, so no ads are blocked now").assertDoesNotExist()
        composeRule.onNode(hasText("Connect VPN") and hasClickAction()).assertDoesNotExist()
    }

    @Test
    fun withBlockAdsOffNothingOffersToStartIt() {
        show(base.copy(adBlockEnabled = false))
        openAdBlock()
        composeRule.onNode(hasText("Connect VPN") and hasClickAction()).assertDoesNotExist()
    }

    @Test
    fun whatLeavesTheSameWaySharesALine() {
        val routes = listOf(TrafficRoute(TrafficKind.AI, "JP"), TrafficRoute(TrafficKind.HONG_KONG, TrafficRoute.DIRECT), TrafficRoute(TrafficKind.CHINA, TrafficRoute.DIRECT))
        val chosen = base.copy(trafficRoutesEnabled = true, trafficRoutes = routes)
        var lines = emptyList<String>()
        composeRule.setContent { lines = listOf(routesValue(chosen), routesValue(chosen.copy(restDirect = true))) }
        composeRule.waitForIdle()
        assertEquals(listOf("AI → Japan\nHong Kong / China → No VPN", "AI → Japan\nEverything else → No VPN"), lines)
    }

    @Test
    fun timesAreWrittenTheWayPeopleSayThem() {
        val texts = mutableListOf<String>()
        val now = 1_700_000_000_000L
        val day = 86_400_000L
        composeRule.setContent {
            texts.clear()
            listOf(0L, 5 * 60_000L, 192 * 60_000L, 26 * 3_600_000L).forEach { texts += sessionTotal("1 MB", it, isTimed = true) }
            texts += sessionTotal("1 MB", 9_000_000L, isTimed = false)
            texts += adBlockFreshnessText(now - day, now)
            texts += adBlockFreshnessText(now - 2 * day, now)
        }
        composeRule.waitForIdle()
        assertEquals(
            listOf("1 MB total", "1 MB in 5 min", "1 MB in 3 h 12 min", "1 MB in 1 d 2 h", "1 MB total", "Updated 1 day ago", "Updated 2 days ago"), texts
        )
    }
}
