package com.opsdeck.app.ui

import android.telephony.TelephonyManager
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import com.opsdeck.app.model.AppContainer
import com.opsdeck.app.ui.screens.VpnScreen
import com.opsdeck.app.ui.theme.OpsDeckTheme
import com.opsdeck.app.ui.theme.ThemeMode
import com.opsdeck.app.vpn.OpsDeckVpnService
import com.opsdeck.app.vpn.VpnConnectionState
import com.opsdeck.app.vpn.VpnPlace
import com.opsdeck.app.vpn.VpnProfile
import com.opsdeck.app.vpn.VpnRuntimeSnapshot
import com.opsdeck.app.vpn.VpnSettings
import com.opsdeck.app.vpn.activePlace
import com.opsdeck.app.vpn.routeOf
import com.opsdeck.app.vpn.sendsRestDirect
import com.opsdeck.app.vpn.withPlace
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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
class VpnPlaceCardTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val u = "11111111-2222-4333-8444-555555555555"
    private val prefs get() = AppContainer.get(composeRule.activity.applicationContext).securityPreferences
    private val base = VpnSettings(
        profiles = listOf("sg" to "SG", "jp" to "JP", "hk" to "HK").map { (id, country) ->
            VpnProfile(id = id, name = id, countryCode = country, vlessUri = "vless://$u@$id.example.net:443?security=tls&type=ws")
        },
        activeProfileId = "sg"
    )

    @Before
    fun setUp() {
        androidx.work.testing.WorkManagerTestInitHelper.initializeTestWorkManager(composeRule.activity.applicationContext)
        OpsDeckVpnService.resetStateForTests()
    }

    @After
    fun tearDown() = OpsDeckVpnService.resetStateForTests()

    private fun network(country: String) =
        shadowOf(composeRule.activity.getSystemService(TelephonyManager::class.java)).setNetworkCountryIso(country)

    private fun show(settings: VpnSettings) {
        prefs.saveVpnSettings(settings)
        composeRule.setContent { OpsDeckTheme(themeMode = ThemeMode.DARK) { VpnScreen(nodes = emptyList()) } }
    }

    private fun reach(text: String, isPart: Boolean = false) {
        composeRule.onAllNodes(hasScrollToNodeAction()).onFirst().performScrollToNode(hasText(text, substring = isPart))
    }

    private fun tap(label: String) {
        reach(label)
        composeRule.onNode(hasText(label) and hasClickAction()).performClick()
        composeRule.waitForIdle()
    }

    private fun startedServices() = generateSequence { shadowOf(composeRule.activity.application).nextStartedService }.toList()

    @Test
    fun oneTapSetsThePlaceWithoutStartingAnything() {
        network("")
        show(base)
        startedServices()
        tap("Hong Kong")
        assertEquals(VpnPlace.HONG_KONG, prefs.loadVpnSettings().activePlace)
        assertTrue(prefs.loadVpnSettings().sendsRestDirect)
        composeRule.onNode(hasText("Hong Kong") and hasClickAction()).assertIsSelected()
        reach("Only AI uses the VPN. Everything else goes without it.")
        reach("Only what you chose in Different routes")
        assertTrue("a VPN that is off stays off", startedServices().none { it.action == OpsDeckVpnService.ACTION_START })
    }

    @Test
    fun aRunningVpnTakesTheNewPlaceAtOnce() {
        network("")
        fakeVpnSession(VpnRuntimeSnapshot(state = VpnConnectionState.CONNECTED, activeProfileId = "sg", activeProfileName = "sg"))
        shadowOf(composeRule.activity.application)
        org.robolectric.shadows.ShadowVpnService.setPrepareResult(null)
        show(base.withPlace(VpnPlace.MAINLAND))
        startedServices()
        tap("Abroad")
        val start = startedServices().single { it.action == OpsDeckVpnService.ACTION_START }
        assertEquals("sg", start.getStringExtra(OpsDeckVpnService.EXTRA_PROFILE_ID))
    }

    @Test
    fun abroadOneSwitchSendsAiDirect() {
        network("")
        fakeVpnSession(VpnRuntimeSnapshot(state = VpnConnectionState.CONNECTED, activeProfileId = "sg", activeProfileName = "sg"))
        org.robolectric.shadows.ShadowVpnService.setPrepareResult(null)
        show(base.withPlace(VpnPlace.ABROAD))
        reach("AI and Hong Kong sites and apps use the VPN. Everything else goes without it.")
        startedServices()
        tap("Use the VPN for AI")
        assertEquals("DIRECT", prefs.loadVpnSettings().routeOf(com.opsdeck.app.vpn.TrafficKind.AI).target)
        reach("Only Hong Kong sites and apps use the VPN. Everything else goes without it.")
        assertEquals("a running VPN uses it at once", 1, startedServices().count { it.action == OpsDeckVpnService.ACTION_START })
    }

    @Test
    fun inHongKongAiAlwaysNeedsAServerSoThereIsNoSwitch() {
        network("")
        show(base.withPlace(VpnPlace.HONG_KONG))
        reach("Only AI uses the VPN. Everything else goes without it.")
        composeRule.onNode(hasText("Use the VPN for AI")).assertDoesNotExist()
    }

    @Test
    fun aNewPlaceIsOfferedAndNeverTakenByItself() {
        network("cn")
        show(base.withPlace(VpnPlace.HONG_KONG))
        reach("Your mobile network is now here: Mainland")
        assertEquals(VpnPlace.HONG_KONG, prefs.loadVpnSettings().activePlace)
        tap("Stay")
        assertEquals(VpnPlace.MAINLAND, prefs.loadVpnSettings().placeKept)
        composeRule.onNode(hasText("Switch to Mainland")).assertDoesNotExist()
        assertEquals(VpnPlace.HONG_KONG, prefs.loadVpnSettings().activePlace)
    }

    @Test
    fun backWhereTheRoutesFitTheNextTripIsOfferedAgain() {
        network("hk")
        show(base.withPlace(VpnPlace.HONG_KONG).copy(placeKept = VpnPlace.MAINLAND))
        composeRule.waitForIdle()
        assertNull(prefs.loadVpnSettings().placeKept)
    }

    @Test
    fun switchingFromTheOfferSetsTheRoutes() {
        network("cn")
        show(base.withPlace(VpnPlace.HONG_KONG))
        tap("Switch to Mainland")
        assertEquals(VpnPlace.MAINLAND, prefs.loadVpnSettings().activePlace)
        assertFalse(prefs.loadVpnSettings().sendsRestDirect)
    }

    @Test
    fun everythingElseCanBeSentDirectOnTheRoutesPage() {
        network("")
        show(base.withPlace(VpnPlace.MAINLAND))
        tap("Different routes")
        reach("Everything else")
        reach("Goes through your main server.")
        // The card for everything else is the first one with choices
        composeRule.onAllNodes(hasText("No VPN") and hasClickAction()).onFirst().performClick()
        composeRule.waitForIdle()
        assertTrue(prefs.loadVpnSettings().sendsRestDirect)
        reach("because everything else goes without VPN.", isPart = true)
    }
}
