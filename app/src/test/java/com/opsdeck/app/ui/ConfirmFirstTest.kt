package com.opsdeck.app.ui

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import com.opsdeck.app.model.AppContainer
import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.ui.components.ChangePinDialog
import com.opsdeck.app.ui.components.ErrorBoundaryController
import com.opsdeck.app.ui.config.SshSignInPage
import com.opsdeck.app.ui.terminal.FreeSshQuickConnectDialog
import com.opsdeck.app.ui.theme.OpsDeckTheme
import com.opsdeck.app.ui.vpn.VpnEverydaySettingsCard
import com.opsdeck.app.vpn.VpnSettings
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What cannot be undone, or opens the phone to others, asks before it happens. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w400dp-h860dp-xhdpi")
class ConfirmFirstTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val prefs get() = AppContainer.get(composeRule.activity).securityPreferences

    @After
    fun tearDown() {
        prefs.resetPinToDefault()
        prefs.getKnownHostEntries().forEach(prefs::removeKnownHostEntry)
        AppContainer.resetForTests()
    }

    private fun button(text: String) = composeRule.onNode(hasText(text) and hasClickAction())

    @Test
    fun `clearing all saved hosts`() {
        var cleared = 0
        val hosts = listOf(FleetNode(hostname = "a", publicIp = "192.0.2.1"), FleetNode(hostname = "b", publicIp = "192.0.2.2"))
        composeRule.setContent {
            OpsDeckTheme { FreeSshQuickConnectDialog(hosts, onDismiss = {}, onConnect = { _, _, _ -> }, onClearRecent = { cleared++ }) }
        }
        button("Clear all").performClick()
        composeRule.onNodeWithText("Clear all saved hosts?").assertExists()
        assertEquals(0, cleared)
    }

    @Test
    fun `removing the key of a known host`() {
        prefs.addKnownHostEntry("[192.0.2.10]:22 ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA")
        composeRule.setContent {
            OpsDeckTheme { SshSignInPage(prefs, onCfTokenChange = {}, onCfZoneIdChange = {}, errorBoundary = ErrorBoundaryController(), onCredentialsSaved = {}) }
        }
        composeRule.onNodeWithContentDescription("Remove host key for", substring = true).performClick()
        composeRule.onNodeWithText("Remove host key for", substring = true).assertExists()
        assertEquals(1, prefs.getKnownHostEntries().size)
    }

    @Test
    fun `sharing the VPN with other devices`() {
        val saved = mutableListOf<VpnSettings>()
        composeRule.setContent { OpsDeckTheme { VpnEverydaySettingsCard(VpnSettings(), onPersistSettings = { s, _ -> saved += s }) } }
        composeRule.onNodeWithText("Share VPN over hotspot").performClick()
        composeRule.onNodeWithText("Share VPN without a password?").assertExists()
        assertTrue(saved.isEmpty())
        button("Share").performClick()
        composeRule.waitForIdle()
        assertTrue(saved.single().allowLanProxy)
    }

    @Test
    fun `a new PIN is saved once, also after two taps`() {
        val saved = mutableListOf<String>()
        composeRule.setContent {
            OpsDeckTheme { ChangePinDialog(prefs, onDismiss = {}, onPinChanged = { saved += it }, requireCurrentPin = false) }
        }
        button("Save PIN").assertIsNotEnabled()
        composeRule.onNodeWithText("New PIN (4–8 digits)").performTextInput("2468")
        composeRule.onNodeWithText("Confirm new PIN").performTextInput("2468")
        val save = button("Save PIN")
        save.performClick()
        runCatching { save.performClick() }
        composeRule.waitUntil(20_000L) { saved.isNotEmpty() }
        composeRule.waitForIdle()
        assertEquals(listOf("2468"), saved)
        assertTrue(prefs.verifyPin("2468"))
    }
}
