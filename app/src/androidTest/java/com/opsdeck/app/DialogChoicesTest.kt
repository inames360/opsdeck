package com.opsdeck.app

import androidx.activity.ComponentActivity
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.opsdeck.app.model.AppContainer
import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.ui.components.ChangePinDialog
import com.opsdeck.app.ui.components.LocalAppMessenger
import com.opsdeck.app.ui.components.rememberAppMessenger
import com.opsdeck.app.ui.terminal.FreeSshQuickConnectDialog
import com.opsdeck.app.ui.theme.OpsDeckTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DialogChoicesTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val prefs get() = AppContainer.get(composeRule.activity).securityPreferences

    @After
    fun tearDown() = prefs.resetPinToDefault()

    private fun button(text: String) = composeRule.onNode(hasText(text) and hasClickAction())

    @Test
    fun clearingAllSavedHostsAsksFirst() {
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
    fun aNewPinIsSavedOnce() {
        val saved = mutableListOf<String>()
        composeRule.setContent {
            // As in the app. Without a messenger the dialog falls back to a toast, which the thread of a test cannot show
            CompositionLocalProvider(LocalAppMessenger provides rememberAppMessenger(remember { SnackbarHostState() })) {
                OpsDeckTheme { ChangePinDialog(prefs, onDismiss = {}, onPinChanged = { saved += it }, requireCurrentPin = false) }
            }
        }
        button("Save PIN").assertIsNotEnabled()
        composeRule.onNodeWithText("New PIN (4–8 digits)").performTextInput("2468")
        composeRule.onNodeWithText("Confirm new PIN").performTextInput("2468")
        button("Save PIN").performClick()
        composeRule.waitUntil(20_000L) { saved.isNotEmpty() }
        composeRule.waitForIdle()
        assertEquals(listOf("2468"), saved)
        assertTrue(prefs.verifyPin("2468"))
    }
}
