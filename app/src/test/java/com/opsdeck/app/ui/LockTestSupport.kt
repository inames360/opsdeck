package com.opsdeck.app.ui

import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import com.opsdeck.app.model.AppContainer

/**
 * Shared MainScreen unlock steps for Robolectric UI tests. Since rc.4 an unlock with the default PIN opens the
 * set-a-PIN dialog, and Robolectric never reports Compose idle while a dialog with a text field is shown, so these
 * tests unlock with a custom PIN instead (the dialog flow itself is covered by Rc4AppLockTest).
 */
internal object LockTestSupport {
    const val TEST_PIN = "2468"

    fun useCustomPin(rule: AndroidComposeTestRule<*, *>) {
        check(AppContainer.get(rule.activity.applicationContext).securityPreferences.setNewPin(TEST_PIN))
    }

    /** Types [TEST_PIN] on the lock screen and waits until it closes (the PIN is verified off the main thread). */
    fun unlock(rule: AndroidComposeTestRule<*, *>) {
        TEST_PIN.forEach { digit ->
            rule.mainClock.autoAdvance = true
            rule.waitForIdle()
            rule.mainClock.autoAdvance = false
            rule.onNodeWithContentDescription(digit.toString()).performClick()
            rule.mainClock.advanceTimeBy(200)
        }
        rule.mainClock.advanceTimeBy(1_500)
        rule.mainClock.autoAdvance = true
        rule.waitUntil(timeoutMillis = 10_000) {
            rule.onAllNodesWithText("is locked", substring = true).fetchSemanticsNodes().isEmpty()
        }
        rule.waitForIdle()
        rule.mainClock.autoAdvance = false
    }
}
