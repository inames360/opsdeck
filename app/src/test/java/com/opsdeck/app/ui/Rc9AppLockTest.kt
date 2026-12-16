package com.opsdeck.app.ui

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.work.testing.WorkManagerTestInitHelper
import com.opsdeck.app.config.AppCatalog
import com.opsdeck.app.config.BuiltInSeed
import com.opsdeck.app.config.PersistedStoreRegistry
import com.opsdeck.app.model.AppContainer
import com.opsdeck.app.model.SecurityPreferences
import com.opsdeck.app.model.SecurityPreferences.PinState
import com.opsdeck.app.model.SshConnectionManager
import com.opsdeck.app.ui.screens.OPEN_SCREEN_LOCK_SETTINGS_LABEL
import com.opsdeck.app.ui.screens.SecurityLockScreen
import com.opsdeck.app.ui.theme.OpsDeckTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 1.0.0-rc.9: the three app lock leftovers from the rc.4 review. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w400dp-h860dp-xhdpi")
class Rc9AppLockTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val ctx: Context get() = composeRule.activity.applicationContext
    private val prefs: SecurityPreferences get() = AppContainer.get(ctx).securityPreferences

    private var savedFixtureProperty: String? = null

    @Before
    fun setUp() {
        savedFixtureProperty = System.getProperty(AppCatalog.TEST_CATALOG_PROPERTY)
        System.clearProperty(AppCatalog.TEST_CATALOG_PROPERTY)
        WorkManagerTestInitHelper.initializeTestWorkManager(ctx)
        AppContainer.resetForTests()
        AppCatalog.resetForTests()
        BuiltInSeed.resetForTests()
        prefs.rawPrefs().edit().clear().commit()
        ctx.getSharedPreferences(PersistedStoreRegistry.NON_SECRET_SETTINGS, Context.MODE_PRIVATE).edit().clear().commit()
        prefs.invalidateCaches()
        AppCatalog.attach(ctx)
        SshConnectionManager.resetTestHooks()
        prefs.resetPinToDefault()
        prefs.isLockEnabled = false
    }

    @After
    fun tearDown() {
        prefs.resetPinToDefault()
        prefs.isLockEnabled = true
        SshConnectionManager.resetTestHooks()
        AppContainer.resetForTests()
        savedFixtureProperty?.let { System.setProperty(AppCatalog.TEST_CATALOG_PROPERTY, it) }
        AppCatalog.resetForTests()
        BuiltInSeed.resetForTests()
    }

    private fun removeStoredHash() {
        prefs.rawPrefs().edit().remove("user_pin_hash_v2").remove("user_pin_salt_v2").commit()
    }

    @Test
    fun `turning the lock on with a saved custom PIN applies at once`() {
        assertTrue(prefs.setNewPin("2468"))
        assertEquals(null, AppLockSetupFlow.onToggleRequested(prefs, enable = true))
        assertTrue(prefs.isLockEnabled)
        assertTrue("the saved PIN still works", prefs.verifyPin("2468"))
    }

    @Test
    fun `turning the lock on with the default or unreadable PIN still asks for a new PIN`() {
        assertEquals(PinSetupReason.ENABLE_LOCK, AppLockSetupFlow.onToggleRequested(prefs, enable = true))
        assertFalse(prefs.isLockEnabled)
        assertTrue(prefs.setNewPin("2468"))
        removeStoredHash()
        assertEquals(PinSetupReason.ENABLE_LOCK, AppLockSetupFlow.onToggleRequested(prefs, enable = true))
        assertFalse(prefs.isLockEnabled)
    }

    @Test
    fun `reading the PIN state never writes the custom PIN marker`() {
        assertTrue(prefs.setNewPin("2468"))
        prefs.nonSecretStore.customPinSet = false
        assertEquals(PinState.CUSTOM_PIN, prefs.pinState)
        assertFalse("pinState must be read-only", prefs.nonSecretStore.customPinSet)
    }

    @Test
    fun `the custom PIN marker for older installs is written once at start`() {
        assertTrue(prefs.setNewPin("2468"))
        prefs.nonSecretStore.customPinSet = false
        // A new instance is what the app builds at start
        val fresh = SecurityPreferences(ctx)
        assertTrue(fresh.nonSecretStore.customPinSet)
        removeStoredHash()
        assertEquals("never falls back to the default PIN", PinState.UNAVAILABLE, fresh.pinState)
    }

    private fun showLockWithUnreadablePin(deviceAuthAvailable: Boolean) {
        assertTrue(prefs.setNewPin("2468"))
        removeStoredHash()
        composeRule.setContent {
            OpsDeckTheme {
                SecurityLockScreen(
                    expectedPinLength = 4,
                    onVerifyPin = { prefs.verifyPin(it) },
                    deviceAuthAvailableOverride = deviceAuthAvailable,
                    onUnlockSuccess = {}
                )
            }
        }
        composeRule.waitForIdle()
        assertTrue(composeRule.onAllNodesWithText("PIN data unavailable", substring = true).fetchSemanticsNodes().isNotEmpty())
    }

    @Test
    fun `unreadable PIN with no screen lock offers a way to set one up`() {
        showLockWithUnreadablePin(deviceAuthAvailable = false)
        assertTrue(composeRule.onAllNodesWithText(OPEN_SCREEN_LOCK_SETTINGS_LABEL).fetchSemanticsNodes().isNotEmpty())
    }

    @Test
    fun `unreadable PIN with a screen lock needs no setup button`() {
        showLockWithUnreadablePin(deviceAuthAvailable = true)
        assertTrue(composeRule.onAllNodesWithText(OPEN_SCREEN_LOCK_SETTINGS_LABEL).fetchSemanticsNodes().isEmpty())
    }
}
