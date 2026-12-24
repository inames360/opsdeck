package com.opsdeck.app.ui

import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertTouchHeightIsEqualTo
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import com.opsdeck.app.ui.components.StatusChip
import com.opsdeck.app.ui.components.StatusLevel
import com.opsdeck.app.ui.config.ConfigInteractiveRow
import com.opsdeck.app.ui.screens.FleetScreen
import com.opsdeck.app.ui.screens.SecurityLockScreen
import com.opsdeck.app.ui.terminal.TerminalKeyboardOptions
import com.opsdeck.app.ui.theme.OpsDeckTheme
import com.opsdeck.app.ui.theme.ThemeMode
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowBiometricManager

/**
 * 1.0.0-rc.3 UI/UX audit regressions: empty states, honest controls, confirmations before
 * destructive taps, 48dp targets and TalkBack labels. No VPN/AdBlock behaviour is tested here
 * because none was changed.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w400dp-h860dp-xhdpi")
class Rc3UiUxAuditTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private fun uiSource(path: String): String {
        val cwd = File(System.getProperty("user.dir") ?: ".")
        val root = if (File(cwd, "app/build.gradle.kts").exists()) cwd else cwd.parentFile ?: cwd
        return File(root, "app/src/main/java/com/opsdeck/app/ui/$path").readText()
    }

    @Test
    fun fleetWithNoServersShowsAnEmptyStateWithAddServer() {
        composeRule.setContent {
            OpsDeckTheme(themeMode = ThemeMode.DARK) {
                FleetScreen(nodes = emptyList(), onNodeSelect = {}, onCopyIp = {}, onAddHost = {})
            }
        }
        composeRule.onNodeWithText("No servers yet").assertExists()
        assertTrue(composeRule.onAllNodesWithText("Add server").fetchSemanticsNodes().isNotEmpty())
    }

    @Test
    fun clickableStatusChipIsA48dpButtonWithStateForTalkBack() {
        composeRule.setContent {
            OpsDeckTheme(themeMode = ThemeMode.DARK) {
                StatusChip(text = "2 critical", level = StatusLevel.CRITICAL, onClickLabel = "Open alerts", onClick = {})
            }
        }
        // The chip draws at its own height; the touch target around it is 48dp
        composeRule.onNode(hasClickAction()).assertTouchHeightIsEqualTo(48.dp)
        composeRule.onNode(
            hasClickAction() and SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, StatusLevel.CRITICAL.label)
        ).assertExists()
    }

    @Test
    fun emptySecretRowSaysNotSetAndCannotBeCopied() {
        composeRule.setContent {
            OpsDeckTheme(themeMode = ThemeMode.DARK) {
                ConfigInteractiveRow(label = "API token", value = "", isMasked = true, onToggleMask = {}, onCopy = {})
            }
        }
        composeRule.onNodeWithText("Not set").assertExists()
        composeRule.onNodeWithContentDescription("Copy API token").assertIsNotEnabled()
        assertTrue(composeRule.onAllNodesWithContentDescription("Show API token").fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun lockScreenHidesTheFingerprintKeyWhenTheDeviceHasNoBiometrics() {
        val biometrics = composeRule.activity.getSystemService(android.hardware.biometrics.BiometricManager::class.java)
        Shadow.extract<ShadowBiometricManager>(biometrics).setCanAuthenticate(false)
        composeRule.setContent {
            OpsDeckTheme(themeMode = ThemeMode.DARK) {
                SecurityLockScreen(correctPin = "1234", onUnlockSuccess = {})
            }
        }
        composeRule.onNodeWithContentDescription("1").assertExists()
        assertTrue(composeRule.onAllNodesWithContentDescription("Unlock with fingerprint").fetchSemanticsNodes().isEmpty())
        assertTrue(composeRule.onAllNodesWithText("fingerprint", substring = true).fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun lockScreenOffersTheFingerprintKeyWhenBiometricsAreSetUp() {
        val biometrics = composeRule.activity.getSystemService(android.hardware.biometrics.BiometricManager::class.java)
        Shadow.extract<ShadowBiometricManager>(biometrics).setCanAuthenticate(true)
        composeRule.setContent {
            OpsDeckTheme(themeMode = ThemeMode.DARK) {
                SecurityLockScreen(correctPin = "1234", onUnlockSuccess = {})
            }
        }
        composeRule.onNodeWithContentDescription("Unlock with fingerprint").assertExists()
    }

    @Test
    fun terminalFieldsTurnOffAutocorrectAndAutoCapitals() {
        assertEquals(false, TerminalKeyboardOptions.autoCorrectEnabled)
        assertEquals(KeyboardCapitalization.None, TerminalKeyboardOptions.capitalization)
        val input = uiSource("terminal/TerminalInputAndStartupBar.kt")
        assertTrue(input.contains("keyboardOptions = TerminalKeyboardOptions.copy("))
        assertTrue(input.contains("enabled = isConnected || commandInput.isNotBlank()"))
        assertTrue(uiSource("terminal/TerminalQuickConnectAndMux.kt").contains("keyboardOptions = TerminalKeyboardOptions"))
    }

    @Test
    fun destructiveTapsAskFirst() {
        val expected = mapOf(
            "screens/ActionsScreen.kt" to listOf("Close terminal tab?", "Switch to "),
            "screens/DashboardScreen.kt" to listOf("Disconnect SSH?"),
            "terminal/TerminalQuickConnectAndMux.kt" to listOf("Clear all saved hosts?"),
            "config/ConfigSshCredentialsCard.kt" to listOf("Remove host key for"),
            "components/TailscaleAclSheet.kt" to listOf("Discard ACL changes?"),
            "components/NodeDetailSheet.kt" to listOf("SshCommandCatalog.RELOAD_UFW -> \"Reload\""),
            "vpn/VpnRoutingAndBatteryCard.kt" to listOf("R.string.vpn_lan_confirm_title"),
            "vpn/VpnLatencyHistoryCard.kt" to listOf("R.string.vpn_history_clear_title")
        )
        expected.forEach { (path, needles) ->
            val src = uiSource(path)
            assertTrue("$path must use ConfirmActionDialog", src.contains("ConfirmActionDialog("))
            needles.forEach { assertTrue("$path must contain \"$it\"", src.contains(it)) }
        }
        assertTrue(uiSource("vpn/VpnLatencyHistoryCard.kt").contains("onClick = { confirmClear = true }"))
    }

    @Test
    fun vpnSwitchRowsToggleFromTheWholeRow() {
        listOf("vpn/VpnAdBlockSection.kt", "vpn/VpnRoutingAndBatteryCard.kt").forEach { path ->
            val src = uiSource(path)
            val switchCalls = Regex("""\bSwitch\(([^()]|\([^()]*\))*\)""").findAll(src).map { it.value }.toList()
            assertTrue("$path should still have switches", switchCalls.isNotEmpty())
            switchCalls.forEach { call ->
                assertTrue("$path: row owns the toggle, so $call must pass onCheckedChange = null", call.contains("onCheckedChange = null"))
            }
            assertEquals(
                "$path: every switch row needs a Role.Switch toggleable",
                switchCalls.size,
                Regex("""role = Role\.Switch""").findAll(src).count()
            )
        }
        assertTrue(uiSource("vpn/VpnPerAppSection.kt").contains("No apps match the search."))
        assertTrue(uiSource("vpn/VpnPerAppSection.kt").contains("role = Role.Checkbox"))
    }

    @Test
    fun vpnConnectFeedbackIsHonest() {
        val home = uiSource("dashboard/HomeFastVpnCard.kt")
        assertTrue(home.contains("VPN permission denied. Tap Connect to ask again."))
        assertTrue(home.contains("isConnecting -> \"Cancel\""))
        assertTrue(home.contains("!isReady -> \"Tap Setup to finish the VPN profile\""))
        val hero = uiSource("vpn/VpnHeroPowerCard.kt")
        assertTrue(hero.contains("isConnecting -> stringResource(R.string.vpn_cancel_connecting)"))
    }

    @Test
    fun homeTitleMatchesItsTabAndQuickActionsNeedServers() {
        assertTrue(uiSource("MainScreenChrome.kt").contains("title = currentTab.title,"))
        val dash = uiSource("screens/DashboardScreen.kt")
        assertTrue(dash.contains("enabled = hasNodes || !action.needsNode"))
        assertTrue(uiSource("screens/FleetScreen.kt").contains("\"No servers yet\""))
    }
}
