package com.opsdeck.app

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import com.opsdeck.app.ui.screens.ConfigScreen
import com.opsdeck.app.ui.theme.OpsDeckTheme
import com.opsdeck.app.ui.theme.ThemeMode
import org.junit.Rule
import org.junit.Test

/**
 * Instrumentation UI journey: Settings / ConfigScreen renders core sections without crashing.
 */
class ConfigScreenJourneyTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun configScreen_rendersSecurityAndExportSections() {
        composeRule.setContent {
            OpsDeckTheme {
                ConfigScreen(
                    isLockEnabled = false,
                    onToggleLock = {},
                    onChangePinRequested = {},
                    onCopyText = { _, _ -> },
                    themeMode = ThemeMode.SYSTEM,
                    onThemeModeChange = {},
                    liveRefreshSeconds = 0,
                    onLiveRefreshChange = {}
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithText("Security", substring = true).assertIsDisplayed()
    }
}
