package com.opsdeck.app.ui

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import com.opsdeck.app.model.AppContainer
import com.opsdeck.app.ui.screens.VpnScreen
import com.opsdeck.app.ui.theme.OpsDeckTheme
import com.opsdeck.app.ui.theme.ThemeMode
import com.opsdeck.app.ui.vpn.VpnPage
import com.opsdeck.app.ui.vpn.VpnPageStack
import com.opsdeck.app.vpn.OpsDeckVpnService
import com.opsdeck.app.vpn.VpnConnectionState
import com.opsdeck.app.vpn.VpnProfile
import com.opsdeck.app.vpn.VpnRoutingMode
import com.opsdeck.app.vpn.VpnRuntimeSnapshot
import com.opsdeck.app.vpn.VpnServerChooser
import com.opsdeck.app.vpn.VpnServerSwitchRule
import com.opsdeck.app.vpn.VpnSettings
import com.opsdeck.app.vpn.withChooser
import com.opsdeck.app.vpn.withPickedServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w400dp-h860dp-xhdpi")
class Rc23VpnPagesTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val prefs get() = AppContainer.get(composeRule.activity.applicationContext).securityPreferences
    private val profiles = listOf("Tokyo" to "JP", "Osaka" to "JP", "Frankfurt" to "DE").mapIndexed { i, (name, country) ->
        VpnProfile(id = "p$i", name = name, countryCode = country, vlessUri = "vless://11111111-2222-3333-4444-555555555555@node-$i.example.net:443?security=tls&type=ws")
    }
    private val base = VpnSettings(profiles = profiles, activeProfileId = "p0")

    @Before
    fun setUp() {
        androidx.work.testing.WorkManagerTestInitHelper.initializeTestWorkManager(composeRule.activity.applicationContext)
        OpsDeckVpnService.resetStateForTests()
    }

    @After
    fun tearDown() = OpsDeckVpnService.resetStateForTests()

    private fun showVpn(settings: VpnSettings = base, nodes: List<com.opsdeck.app.model.FleetNode> = emptyList()) {
        prefs.saveVpnSettings(settings)
        composeRule.setContent { OpsDeckTheme(themeMode = ThemeMode.DARK) { VpnScreen(nodes = nodes) } }
    }

    private fun list() = composeRule.onAllNodes(hasScrollToNodeAction()).onFirst()
    private fun tap(label: String) {
        composeRule.onNode(hasText(label) and hasClickAction()).performClick()
        composeRule.waitForIdle()
    }

    private fun systemBack() {
        composeRule.runOnUiThread { composeRule.activity.onBackPressedDispatcher.onBackPressed() }
        composeRule.waitForIdle()
    }

    private fun startedServices() = generateSequence { shadowOf(composeRule.activity.application).nextStartedService }.toList()

    private fun connectedTo(id: String, name: String) =
        fakeVpnSession(VpnRuntimeSnapshot(state = VpnConnectionState.CONNECTED, activeProfileId = id, activeProfileName = name))

    @Test
    fun aRouteWithoutConnectionIsShownOnTheVpnTab() {
        fakeVpnSession(VpnRuntimeSnapshot(state = VpnConnectionState.CONNECTED, activeProfileId = "p0", activeProfileName = "p0", routesDown = listOf("JP")))
        showVpn()
        list().performScrollToNode(hasText("No connection to Japan right now", substring = true))
        composeRule.onNode(hasText("No connection to Japan right now", substring = true)).assertExists()
    }

    @Test
    fun whatStandsInForACountryIsShownOnTheVpnTab() {
        val standIns = listOf(
            com.opsdeck.app.vpn.RouteStandIn(com.opsdeck.app.vpn.TrafficKind.AI, "JP", "SG"),
            com.opsdeck.app.vpn.RouteStandIn(com.opsdeck.app.vpn.TrafficKind.HONG_KONG, "HK", com.opsdeck.app.vpn.TrafficRoute.DIRECT)
        )
        fakeVpnSession(VpnRuntimeSnapshot(state = VpnConnectionState.CONNECTED, activeProfileId = "p0", activeProfileName = "p0", standIns = standIns))
        showVpn(
            base.copy(
                trafficRoutesEnabled = true,
                trafficRoutes = listOf(com.opsdeck.app.vpn.TrafficRoute(com.opsdeck.app.vpn.TrafficKind.AI, "JP"), com.opsdeck.app.vpn.TrafficRoute(com.opsdeck.app.vpn.TrafficKind.HONG_KONG, "HK"))
            )
        )
        list().performScrollToNode(hasText("AI → Singapore (for now)\nHong Kong → No VPN (for now)"))
        composeRule.onNode(hasText("AI → Singapore (for now)\nHong Kong → No VPN (for now)")).performClick()
        list().performScrollToNode(hasText("No server in Japan answers. For now this uses Singapore: AI.", substring = true))
        composeRule.onNode(hasText("For now this goes without VPN: Hong Kong sites and apps.", substring = true)).assertExists()
    }

    @Test
    fun everyStoredRuleIsOneChoiceAndOneSwitch() {
        VpnServerSwitchRule.entries.forEach { rule ->
            assertEquals(rule, VpnServerChooser.of(rule).rule(VpnServerChooser.isSwitchOn(rule)))
        }
        val shown = VpnServerChooser.entries.flatMap { listOf(it.rule(true), it.rule(false)) }
        assertEquals("each rule must appear exactly once", VpnServerSwitchRule.entries.sorted(), shown.sorted())
    }

    @Test
    fun pickingAServerEndsAutomaticChoiceButKeepsTheLock() {
        VpnServerSwitchRule.entries.forEach { rule ->
            val expected = if (rule == VpnServerSwitchRule.MANUAL_STRICT) rule else VpnServerSwitchRule.MANUAL_FAILOVER
            val picked = base.copy(switchRule = rule, adBlockOnlyMode = true).withPickedServer("p2")
            assertEquals(expected, picked.switchRule)
            assertEquals("p2", picked.activeProfileId)
            assertEquals(false, picked.adBlockOnlyMode)
        }
    }

    @Test
    fun theCountryChoiceStartsWithACountryThatHasServers() {
        assertEquals("JP", base.withChooser(VpnServerChooser.COUNTRY).preferredCountryCode)
        assertEquals("DE", base.copy(preferredCountryCode = "DE").withChooser(VpnServerChooser.COUNTRY).preferredCountryCode)
        assertEquals("JP", base.copy(preferredCountryCode = "US").withChooser(VpnServerChooser.COUNTRY).preferredCountryCode)
        val untagged = base.copy(profiles = profiles.map { it.copy(countryCode = "") })
        assertEquals("", untagged.withChooser(VpnServerChooser.COUNTRY).preferredCountryCode)
        val strict = base.copy(switchRule = VpnServerSwitchRule.MANUAL_STRICT)
        assertSame("tapping the current choice changes nothing", strict, strict.withChooser(VpnServerChooser.USER))
    }

    @Test
    fun backGoesThroughTheOpenedPages() {
        val stack = VpnPageStack()
        stack.open(VpnPage.ADBLOCK)
        stack.open(VpnPage.APPS)
        stack.open(VpnPage.APPS)
        stack.back()
        assertEquals(VpnPage.ADBLOCK, stack.current)
        stack.back()
        stack.back()
        assertEquals(VpnPage.HOME, stack.current)
    }

    @Test
    fun theSystemBackKeyReturnsToTheHub() {
        showVpn()
        tap("Main server")
        composeRule.onNodeWithText("Who chooses the main server").assertIsDisplayed()
        systemBack()
        composeRule.onNodeWithText("Tap to connect to Tokyo").assertIsDisplayed()
    }

    @Test
    fun tappingAServerUnderFastestMakesItTheUsersChoice() {
        showVpn(base.copy(switchRule = VpnServerSwitchRule.SMART_STICKY))
        composeRule.onNodeWithText("Fastest server").assertIsDisplayed()
        tap("Main server")
        list().performScrollToNode(hasText("Frankfurt"))
        composeRule.onNode(hasText("Frankfurt") and isSelectable()).performClick()
        composeRule.waitForIdle()
        assertEquals(VpnServerSwitchRule.MANUAL_FAILOVER, prefs.loadVpnSettings().switchRule)
        assertEquals("p2", prefs.loadVpnSettings().activeProfileId)
        composeRule.onNode(hasText("Frankfurt") and isSelectable()).assertIsSelected()
        list().performScrollToNode(hasText("I choose"))
        composeRule.onNode(hasText("I choose") and isSelectable()).assertIsSelected()
    }

    @Test
    fun thePowerButtonKeepsTheAutomaticRule() {
        showVpn(base.copy(switchRule = VpnServerSwitchRule.COUNTRY_BEST, preferredCountryCode = "JP"))
        composeRule.onNodeWithContentDescription("Connect VPN").performClick()
        composeRule.waitForIdle()
        assertEquals(VpnServerSwitchRule.COUNTRY_BEST, prefs.loadVpnSettings().switchRule)
    }

    @Test
    fun tappingTheServerInUseDoesNotRestartTheTunnel() {
        showVpn(base.copy(switchRule = VpnServerSwitchRule.AUTO_BEST_MS))
        connectedTo("p0", "Tokyo")
        tap("Main server")
        startedServices()
        list().performScrollToNode(hasText("Tokyo"))
        composeRule.onNode(hasText("Tokyo") and isSelectable()).performClick()
        composeRule.waitForIdle()
        assertEquals(VpnServerSwitchRule.MANUAL_FAILOVER, prefs.loadVpnSettings().switchRule)
        assertTrue("the connection stays up", startedServices().isEmpty())
    }

    @Test
    fun theSwitchBelongsToTheChoice() {
        showVpn()
        tap("Main server")
        composeRule.onNode(hasText("Switch to a backup if it fails") and isToggleable()).assertIsOn().performClick()
        composeRule.waitForIdle()
        assertEquals(VpnServerSwitchRule.MANUAL_STRICT, prefs.loadVpnSettings().switchRule)
        composeRule.onNode(hasText("Switch to a backup if it fails") and isToggleable()).assertIsOff()
        tap("One country")
        assertEquals(VpnServerSwitchRule.COUNTRY_FALLBACK_GLOBAL, prefs.loadVpnSettings().switchRule)
        tap("Germany")
        assertEquals("DE", prefs.loadVpnSettings().preferredCountryCode)
    }

    @Test
    fun aTrafficChangeWhileConnectedIsAppliedFromTheSheet() {
        showVpn(base.copy(defaultRoutingMode = VpnRoutingMode.BYPASS_LAN_AND_PRIVATE))
        connectedTo("p0", "Tokyo")
        tap("Traffic through the VPN")
        composeRule.onNodeWithText("Done").assertExists()
        composeRule.onNode(hasText("Everything") and isSelectable()).performClick()
        composeRule.waitForIdle()
        assertEquals(VpnRoutingMode.GLOBAL_NO_ROUTING, prefs.loadVpnSettings().defaultRoutingMode)
        assertTrue("the home page and the sheet both offer it", composeRule.onAllNodes(hasText("Apply and reconnect")).fetchSemanticsNodes().isNotEmpty())
        assertTrue(composeRule.onAllNodes(hasText("Done")).fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun everyWayToAddAServerIsInTheSheet() {
        showVpn(VpnSettings(profiles = emptyList()), SampleFleetData.nodes())
        tap("Main server")
        composeRule.onNode(hasText("Add a server") and hasClickAction()).performClick()
        composeRule.waitForIdle()
        listOf("Scan QR code", "QR code from a picture", "Paste a link", "Subscription", "Get from my nodes", "Enter by hand")
            .forEach { composeRule.onNode(hasText(it) and hasClickAction()).performScrollTo().assertIsDisplayed() }
    }

    @Test
    fun aBackupInUseDoesNotReplaceTheUsersChoice() {
        showVpn(base.copy(activeProfileId = "p0", switchRule = VpnServerSwitchRule.MANUAL_FAILOVER, tunnelMode = com.opsdeck.app.vpn.VpnTunnelMode.PROXY_ONLY))
        connectedTo("p2", "Frankfurt")
        composeRule.waitForIdle()
        tap("Main server")
        list().performScrollToNode(hasText("Your choice", substring = true))
        composeRule.onNode(hasText("Tokyo") and hasText("Your choice", substring = true)).assertExists()
        list().performScrollToNode(hasText("Backup in use", substring = true))
        composeRule.onNode(hasText("Frankfurt") and hasText("Backup in use", substring = true)).assertExists()
        systemBack()
        startedServices()
        composeRule.onNodeWithContentDescription("Block ads").performClick()
        composeRule.waitForIdle()
        composeRule.onNode(hasText("Apply and reconnect") and hasClickAction()).performClick()
        composeRule.waitForIdle()
        assertEquals("p2", startedServices().last().getStringExtra(OpsDeckVpnService.EXTRA_PROFILE_ID))
        assertEquals("p0", prefs.loadVpnSettings().activeProfileId)
    }

    @Test
    fun theAdSwitchOnTheHubDoesNotOpenThePage() {
        showVpn(base.copy(adBlockEnabled = true))
        composeRule.onNodeWithContentDescription("Block ads").performClick()
        composeRule.waitForIdle()
        assertEquals(false, prefs.loadVpnSettings().adBlockEnabled)
        composeRule.onNodeWithText("Tap to connect to Tokyo").assertIsDisplayed()
    }
}
