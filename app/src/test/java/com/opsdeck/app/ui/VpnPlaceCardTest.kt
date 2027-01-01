package com.opsdeck.app.ui

import android.telephony.TelephonyManager
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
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

    private fun tap(label: String, isPart: Boolean = false) {
        reach(label, isPart)
        composeRule.onAllNodes(hasText(label, substring = isPart) and hasClickAction()).onFirst().performClick()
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
        reach("Everything else goes without VPN.", isPart = true)
        reach("Only what has a VPN route")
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
    fun everyPlaceSaysThatItIsAutomaticAndHasNothingElseToChoose() {
        network("")
        show(withAmerica.withPlace(VpnPlace.ABROAD))
        reach("Fully automatic")
        reach("AI uses the United States first. If that fails, it changes by itself (Japan, Singapore), never to Hong Kong.", isPart = true)
        reach("Hong Kong and Chinese sites and apps use a Hong Kong server.", isPart = true)
        composeRule.onNode(hasText("Use the VPN for AI")).assertDoesNotExist()
        composeRule.onNode(hasText("Back to automatic")).assertDoesNotExist()
        reach("Automatic now, nothing to do", isPart = true)
    }

    @Test
    fun aRouteChosenByHandIsMarkedAndOneTapMakesItAutomaticAgain() {
        network("")
        fakeVpnSession(VpnRuntimeSnapshot(state = VpnConnectionState.CONNECTED, activeProfileId = "sg", activeProfileName = "sg"))
        org.robolectric.shadows.ShadowVpnService.setPrepareResult(null)
        show(withAmerica.withPlace(VpnPlace.MAINLAND))
        tap("Choose routes manually", isPart = true)
        reach("Fully automatic")
        tap("AI", isPart = true)
        composeRule.onNode(hasText("Which way for AI?")).assertExists()
        composeRule.onNode(hasText("United States") and hasClickAction()).assertIsSelected()
        composeRule.onNode(hasText("Hong Kong") and hasClickAction()).assertDoesNotExist()
        startedServices()
        tap("Japan", isPart = true)
        assertEquals("JP", aiTarget())
        composeRule.onNode(hasContentDescription("Back")).performClick()
        reach("Changed by you")
        reach("Your choice", isPart = true)
        assertTrue("several changes need one new start", startedServices().none { it.action == OpsDeckVpnService.ACTION_START })
        tap("Back to automatic")
        assertEquals("US", aiTarget())
        reach("Fully automatic")
        assertEquals("works at once", 1, startedServices().count { it.action == OpsDeckVpnService.ACTION_START })
    }

    private val withAmerica = base.copy(
        profiles = base.profiles + VpnProfile(id = "us", name = "us", countryCode = "US", vlessUri = "vless://$u@us.example.net:443?security=tls&type=ws")
    )

    private fun aiTarget() = prefs.loadVpnSettings().routeOf(com.opsdeck.app.vpn.TrafficKind.AI).target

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
        tap("Choose routes manually", isPart = true)
        tap("Everything else", isPart = true)
        reach("Which way for Everything else?")
        tap("No VPN", isPart = true)
        composeRule.waitForIdle()
        assertTrue(prefs.loadVpnSettings().sendsRestDirect)
        reach("because everything else goes without VPN.", isPart = true)
    }

    @Test
    fun aSiteOnTheWrongWayIsNamedAndSentElsewhere() {
        network("")
        show(withAmerica.withPlace(VpnPlace.MAINLAND))
        tap("Choose routes manually", isPart = true)
        tap("Site goes the wrong way?", isPart = true)
        composeRule.onNode(hasSetTextAction()).performTextInput("https://www.foreign.example.com/page?x=1")
        tap("Everything else", isPart = true)
        assertEquals(listOf("foreign.example.com"), prefs.loadVpnSettings().restSites)
        reach("Now: Everything else → Main server, your choice")
        reach("Sites you chose a way for")
        tap("China", isPart = true)
        assertEquals(emptyList<String>(), prefs.loadVpnSettings().restSites)
        assertEquals(listOf("foreign.example.com"), prefs.loadVpnSettings().routeOf(com.opsdeck.app.vpn.TrafficKind.CHINA).sites)
        composeRule.onNode(hasContentDescription("Remove foreign.example.com")).performClick()
        composeRule.onNode(hasText("Sites you chose a way for")).assertDoesNotExist()
    }
}
