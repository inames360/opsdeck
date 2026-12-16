package com.opsdeck.app

import androidx.compose.ui.test.junit4.createAndroidComposeRule
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test

/**
 * Instrumentation smoke test (Phase 4.2): verifies MainActivity launches, initializes
 * AppContainer/FleetInventory/Compose UI without ClassFormatError or startup crashes,
 * and remains alive on device/emulator.
 */
class MainActivitySmokeTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun mainActivityLaunchesAndRendersWithoutCrashing() {
        composeRule.waitForIdle()
        assertFalse(composeRule.activity.isFinishing)
        assertFalse(composeRule.activity.isDestroyed)
    }
}
