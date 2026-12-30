package com.opsdeck.app.ui

import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertTouchHeightIsEqualTo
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
import com.opsdeck.app.ui.screens.FleetScreen
import com.opsdeck.app.ui.screens.SecurityLockScreen
import com.opsdeck.app.ui.terminal.TerminalKeyboardOptions
import com.opsdeck.app.ui.theme.OpsDeckTheme
import com.opsdeck.app.ui.theme.ThemeMode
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

    @Test
    fun fleetWithNoNodesShowsAnEmptyStateWithAddNode() {
        composeRule.setContent {
            OpsDeckTheme(themeMode = ThemeMode.DARK) {
                FleetScreen(nodes = emptyList(), onNodeSelect = {}, onCopyIp = {}, onAddHost = {})
            }
        }
        composeRule.onNodeWithText("No nodes yet").assertExists()
        assertTrue(composeRule.onAllNodesWithText("Add node").fetchSemanticsNodes().isNotEmpty())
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
    }
}
