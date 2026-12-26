package com.opsdeck.app

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.opsdeck.app.model.SafeLog
import com.opsdeck.app.ui.components.SafeLogWarningsCard
import com.opsdeck.app.ui.theme.OpsDeckTheme
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/**
 * Instrumentation UI journey: Settings / Diagnostics error log card displays recorded events
 * and supports 1-tap structured JSON export.
 */
class SettingsDiagnosticsJourneyTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Before
    fun setUp() {
        SafeLog.clearForTests()
        SafeLog.i("DiagnosticsTest", "Synthetic diagnostic entry")
    }

    @After
    fun tearDown() {
        SafeLog.clearForTests()
    }

    @Test
    fun safeLogWarningsCard_displaysRecordedLogAndJsonExportButton() {
        composeRule.setContent {
            OpsDeckTheme {
                SafeLogWarningsCard()
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithText("App log").assertIsDisplayed()
        composeRule.onNodeWithText("Copy").assertIsDisplayed().assertIsEnabled()
        composeRule.onNodeWithContentDescription("More log actions").performClick()
        composeRule.onNodeWithText("Copy as JSON").assertIsDisplayed().performClick()
    }
}
