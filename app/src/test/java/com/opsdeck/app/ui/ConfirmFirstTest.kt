package com.opsdeck.app.ui

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.opsdeck.app.model.AppContainer
import com.opsdeck.app.ui.components.ErrorBoundaryController
import com.opsdeck.app.ui.config.SshSignInPage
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

/**
 * What cannot be undone, or opens the phone to others, asks before it happens. The dialogs with a text field are in
 * `DialogChoicesTest` on the emulator, because Robolectric never finds them idle.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w400dp-h860dp-xhdpi")
class ConfirmFirstTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val prefs get() = AppContainer.get(composeRule.activity).securityPreferences

    @After
    fun tearDown() {
        prefs.getKnownHostEntries().forEach(prefs::removeKnownHostEntry)
        AppContainer.resetForTests()
    }

    private fun button(text: String) = composeRule.onNode(hasText(text) and hasClickAction())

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
}
