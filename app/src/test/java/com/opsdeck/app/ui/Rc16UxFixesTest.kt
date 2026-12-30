package com.opsdeck.app.ui

import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import com.opsdeck.app.model.AppContainer
import com.opsdeck.app.ui.components.StatusLevel
import com.opsdeck.app.ui.components.color
import com.opsdeck.app.ui.components.softTint
import com.opsdeck.app.ui.components.textOnTint
import com.opsdeck.app.ui.screens.VpnScreen
import com.opsdeck.app.ui.theme.AppColors
import com.opsdeck.app.ui.theme.OpsDeckTheme
import com.opsdeck.app.ui.theme.ThemeMode
import com.opsdeck.app.vpn.OpsDeckVpnService
import com.opsdeck.app.vpn.VpnConnectionState
import com.opsdeck.app.vpn.VpnProfile
import com.opsdeck.app.vpn.VpnRoutingMode
import com.opsdeck.app.vpn.VpnRuntimeSnapshot
import com.opsdeck.app.vpn.VpnSettings
import kotlinx.coroutines.flow.MutableStateFlow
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
import kotlin.math.max
import kotlin.math.min

/** Shows the VPN screen as if a session were running; no service or core is started. */
internal fun fakeVpnSession(snapshot: VpnRuntimeSnapshot) {
    val field = OpsDeckVpnService::class.java.getDeclaredField("_state").apply { isAccessible = true }
    @Suppress("UNCHECKED_CAST")
    (field.get(null) as MutableStateFlow<VpnRuntimeSnapshot>).value =
        // The service counts its connections from 1
        if (snapshot.state == VpnConnectionState.CONNECTED && snapshot.sessionId == 0L) snapshot.copy(sessionId = 1L) else snapshot
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w400dp-h860dp-xhdpi")
class Rc16UxFixesTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val prefs get() = AppContainer.get(composeRule.activity.applicationContext).securityPreferences
    private val profiles = listOf("Tokyo", "Frankfurt").mapIndexed { i, name ->
        VpnProfile(id = "p$i", name = name, vlessUri = "vless://11111111-2222-3333-4444-555555555555@node-$i.example.net:443?security=tls&type=ws")
    }

    @Before
    fun setUp() {
        androidx.work.testing.WorkManagerTestInitHelper.initializeTestWorkManager(composeRule.activity.applicationContext)
        OpsDeckVpnService.resetStateForTests()
    }

    @After
    fun tearDown() = OpsDeckVpnService.resetStateForTests()

    private fun showVpn(settings: VpnSettings = VpnSettings(profiles = profiles, activeProfileId = "p0")) {
        prefs.saveVpnSettings(settings)
        composeRule.setContent { OpsDeckTheme(themeMode = ThemeMode.DARK) { VpnScreen(nodes = emptyList()) } }
    }

    private fun openPage(label: String) {
        list().performScrollToNode(hasText(label))
        composeRule.onNode(hasText(label) and hasClickAction()).performClick()
        composeRule.waitForIdle()
    }

    private fun goBack() {
        composeRule.onNodeWithContentDescription("Back").performClick()
        composeRule.waitForIdle()
    }

    private fun list() = composeRule.onAllNodes(hasScrollToNodeAction()).onFirst()
    private fun startedServices() = generateSequence { shadowOf(composeRule.activity.application).nextStartedService }.toList()

    @Test
    fun adsOnlyAsksBeforeItReplacesARunningVpn() {
        showVpn()
        fakeVpnSession(VpnRuntimeSnapshot(state = VpnConnectionState.CONNECTED, activeProfileId = "p0", activeProfileName = "Tokyo"))
        openPage("Block ads")
        startedServices()
        list().performScrollToNode(hasText("Start"))
        composeRule.onNodeWithText("Start").performClick()
        composeRule.onNodeWithText("Switch to Ads only?").assertIsDisplayed()
        composeRule.onNodeWithText("Tokyo", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("Cancel").performClick()
        composeRule.waitForIdle()
        assertTrue("cancel must leave the VPN alone", startedServices().isEmpty())
        assertFalse(prefs.loadVpnSettings().adBlockOnlyMode)
    }

    @Test
    fun choosingAServerInServersLeavesAdsOnlyMode() {
        showVpn(VpnSettings(profiles = profiles, activeProfileId = "p0", adBlockOnlyMode = true))
        openPage("Main server")
        list().performScrollToNode(hasText("Frankfurt"))
        composeRule.onNode(hasText("Frankfurt") and isSelectable()).performClick()
        composeRule.waitForIdle()
        composeRule.onNode(hasText("Frankfurt") and isSelectable()).assertIsSelected()
        goBack()
        composeRule.onNodeWithText("Tap to connect to Frankfurt").assertIsDisplayed()
        composeRule.onNode(hasText("VPN") and isSelectable()).assertIsSelected()
    }

    @Test
    fun everySectionKeepsItsOwnScrollPosition() {
        showVpn()
        openPage("More settings")
        list().performScrollToNode(hasText("REALITY site test"))
        goBack()
        openPage("Block ads")
        composeRule.onNodeWithText("Site or app not working?").assertIsDisplayed()
        goBack()
        openPage("More settings")
        composeRule.onNodeWithText("REALITY site test").assertIsDisplayed()
    }

    @Test
    fun routingOfAServerIsPickedFromANamedMenu() {
        showVpn()
        openPage("Main server")
        list().performScrollToNode(hasText("Tokyo"))
        assertNull(prefs.loadVpnSettings().profiles.first().routingModeOverride)
        composeRule.onNodeWithContentDescription("More actions for Tokyo").performClick()
        composeRule.onNodeWithText("Traffic through the VPN").performClick()
        composeRule.onNodeWithText("All except local network and China").performClick()
        composeRule.onNodeWithText("Own traffic setting", substring = true).assertIsDisplayed()
        composeRule.waitUntil(5_000) { prefs.loadVpnSettings().profiles.first().routingModeOverride == VpnRoutingMode.BYPASS_LAN_AND_CN }
        assertNull("other servers keep theirs", prefs.loadVpnSettings().profiles[1].routingModeOverride)
    }

    @Test
    fun tappingTheTextOfASettingTogglesIt() {
        showVpn()
        assertFalse(prefs.loadVpnSettings().autoConnectOnBoot)
        openPage("More settings")
        list().performScrollToNode(hasText("Connect when the phone starts"))
        composeRule.onNodeWithText("Connect when the phone starts").performClick()
        composeRule.waitUntil(5_000) { prefs.loadVpnSettings().autoConnectOnBoot }
    }

    @Test
    fun skippingHongKongAndChinaIsSavedAndNamesServersWithoutACountry() {
        showVpn(VpnSettings(profiles = profiles.mapIndexed { i, p -> if (i == 0) p else p.copy(countryCode = "JP") }, activeProfileId = "p0"))
        openPage("Main server")
        val warning = hasText("No country set, so these are not skipped: ${profiles[0].name}.", substring = true)
        assertTrue(composeRule.onAllNodes(warning).fetchSemanticsNodes().isEmpty())
        composeRule.onNodeWithText("Skip Hong Kong and China").performClick()
        composeRule.waitUntil(5_000) { prefs.loadVpnSettings().autoSwitchSkipHkCn }
        composeRule.waitUntil(5_000) { composeRule.onAllNodes(warning).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun contrast(a: Color, b: Color): Float =
        (max(a.luminance(), b.luminance()) + 0.05f) / (min(a.luminance(), b.luminance()) + 0.05f)

    @Test
    fun controlsAndStatusChipsMeetContrastInBothThemes() {
        var mode by androidx.compose.runtime.mutableStateOf(ThemeMode.DARK)
        val failures = mutableListOf<String>()
        var checked = 0
        composeRule.setContent {
            OpsDeckTheme(themeMode = mode) {
                val edge = MaterialTheme.colorScheme.outline
                listOf(AppColors.surface, AppColors.surfaceVariant).forEach {
                    checked++
                    if (contrast(edge, it) < 3f) failures += "$mode control edge ${contrast(edge, it)}"
                }
                StatusLevel.entries.forEach { level ->
                    listOf(AppColors.surface, AppColors.background).forEach { behind ->
                        checked++
                        val ratio = contrast(level.textOnTint(), level.color().softTint().compositeOver(behind))
                        if (ratio < 4.5f) failures += "$mode $level $ratio"
                    }
                }
            }
        }
        composeRule.waitForIdle()
        mode = ThemeMode.LIGHT
        composeRule.waitForIdle()
        assertTrue("both themes must be measured", checked >= 20)
        assertEquals(emptyList<String>(), failures)
    }
}
