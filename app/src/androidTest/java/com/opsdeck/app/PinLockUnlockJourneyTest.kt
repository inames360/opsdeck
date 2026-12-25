package com.opsdeck.app

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import com.opsdeck.app.ui.screens.SecurityLockScreen
import com.opsdeck.app.ui.theme.OpsDeckTheme
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * Instrumentation UI journey: PIN lock/unlock verification on [SecurityLockScreen].
 */
class PinLockUnlockJourneyTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun wrongPinStaysLockedAndValidPinUnlocks() {
        var unlocked = false
        composeRule.setContent {
            OpsDeckTheme {
                SecurityLockScreen(
                    expectedPinLength = 4,
                    onVerifyPin = { it == "1234" },
                    onUnlockSuccess = { unlocked = true }
                )
            }
        }

        // Wrong PIN should stay locked
        listOf("0", "0", "0", "0").forEach { digit ->
            composeRule.onNodeWithContentDescription(digit).performClick()
        }
        // The PIN is verified in the background and keys are ignored until that is done
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText("Incorrect PIN", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        assertFalse(unlocked)

        // Valid PIN should unlock
        listOf("1", "2", "3", "4").forEach { digit ->
            composeRule.onNodeWithContentDescription(digit).performClick()
        }
        composeRule.waitUntil(timeoutMillis = 5_000) { unlocked }
        assertTrue(unlocked)
    }
}
