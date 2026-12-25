package com.opsdeck.app

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import com.opsdeck.app.ui.theme.OpsDeckTheme
import com.opsdeck.app.ui.vpn.VpnProfileEditorDialog
import com.opsdeck.app.vpn.VpnProfile
import org.junit.Rule
import org.junit.Test

/**
 * Instrumentation UI journey: VPN profile editor mounts with an RFC 5737 VLESS URI
 * and renders structured validation controls cleanly.
 */
class VpnProfileImportJourneyTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun vpnProfileEditorDialog_rendersPrePopulatedVlessProfile() {
        val sampleProfile = VpnProfile(
            id = "test-vpn-1",
            name = "Tokyo Test Node",
            vlessUri = "vless://00000000-0000-4000-8000-000000000001@203.0.113.10:443?encryption=none&security=reality&sni=example.com&fp=chrome&pbk=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA&sid=01020304&type=tcp#Tokyo"
        )

        composeRule.setContent {
            OpsDeckTheme {
                VpnProfileEditorDialog(
                    initial = sampleProfile,
                    fleetNodes = emptyList(),
                    onDismiss = {},
                    onSave = {}
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithText("Tokyo Test Node", substring = true).assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Save VPN Config").assertIsDisplayed()
    }
}
