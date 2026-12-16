package com.opsdeck.app.ui

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.work.testing.WorkManagerTestInitHelper
import com.opsdeck.app.config.AppCatalog
import com.opsdeck.app.config.BuiltInSeed
import com.opsdeck.app.config.PersistedStoreRegistry
import com.opsdeck.app.model.AppContainer
import com.opsdeck.app.model.SecurityPreferences
import com.opsdeck.app.model.SecurityPreferences.PinState
import com.opsdeck.app.model.SshConnectionManager
import com.opsdeck.app.ui.screens.SecurityLockScreen
import com.opsdeck.app.ui.theme.OpsDeckTheme
import java.util.concurrent.atomic.AtomicInteger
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

/** 1.0.0-rc.4 S3/S4: the app lock fails closed and is never guarded by the default PIN. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w400dp-h860dp-xhdpi")
class Rc4AppLockTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val ctx: Context get() = composeRule.activity.applicationContext
    private val prefs: SecurityPreferences get() = AppContainer.get(ctx).securityPreferences

    private var savedFixtureProperty: String? = null

    @Before
    fun setUp() {
        // Same empty fresh install as EmptyFreshInstallTest, so state from other tests in this JVM can't leak in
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
        prefs.isLockEnabled = true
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
    fun `unreadable custom PIN never falls back to the default PIN`() {
        assertEquals(PinState.DEFAULT_PIN, prefs.pinState)
        assertTrue(prefs.verifyPin("1234"))
        assertTrue(prefs.setNewPin("2468"))
        assertEquals(PinState.CUSTOM_PIN, prefs.pinState)
        assertTrue(prefs.verifyPin("2468"))

        // Keystore fallback / quarantined entry: hash gone, lock still enabled
        removeStoredHash()
        assertEquals(PinState.UNAVAILABLE, prefs.pinState)
        assertFalse("must fail closed, not accept 1234", prefs.verifyPin("1234"))
        assertFalse(prefs.verifyPin("2468"))
    }

    @Test
    fun `stored six digit length without its hash offers the device unlock path`() {
        assertTrue(prefs.setNewPin("135790"))
        removeStoredHash()
        // Upgrade from rc.3: the custom-PIN marker was never written, only the length survived
        prefs.nonSecretStore.customPinSet = false
        assertEquals(6, prefs.pinLength)
        assertEquals(PinState.UNAVAILABLE, prefs.pinState)
        assertFalse(prefs.verifyPin("1234"))
    }

    @Test
    fun `default PIN is never accepted as a new PIN`() {
        assertFalse(prefs.setNewPin("1234"))
        assertFalse(prefs.updatePin("1234", "1234"))
        assertEquals(PinState.DEFAULT_PIN, prefs.pinState)
        assertTrue(SecurityPreferences.isAcceptableNewPin("2468"))
        assertFalse(SecurityPreferences.isAcceptableNewPin("1234"))
    }

    @Test
    fun `lock screen with unreadable PIN data disables the keypad and explains recovery`() {
        assertTrue(prefs.setNewPin("2468"))
        removeStoredHash()
        val verifyCalls = AtomicInteger(0)
        composeRule.setContent {
            OpsDeckTheme {
                SecurityLockScreen(
                    expectedPinLength = 4,
                    onVerifyPin = { verifyCalls.incrementAndGet(); prefs.verifyPin(it) },
                    onUnlockSuccess = {}
                )
            }
        }
        composeRule.waitForIdle()
        assertTrue(composeRule.onAllNodesWithText("PIN data unavailable", substring = true).fetchSemanticsNodes().isNotEmpty())
        listOf("1", "2", "3", "4").forEach { composeRule.onNodeWithContentDescription(it).performClick() }
        composeRule.waitForIdle()
        assertEquals(0, verifyCalls.get())
    }

    @Test
    fun `turning the lock on asks for a new PIN first and cancel keeps it off`() {
        prefs.isLockEnabled = false
        val reason = AppLockSetupFlow.onToggleRequested(prefs, enable = true)
        assertEquals(PinSetupReason.ENABLE_LOCK, reason)
        assertFalse("the lock stays off until a new PIN is saved", prefs.isLockEnabled)
        // Cancel = the dialog is dismissed without onPinSet: nothing changes
        assertFalse(prefs.isLockEnabled)

        // The dialog refuses the default PIN, so onPinSet can't run for it
        assertFalse(prefs.setNewPin("1234"))
        assertFalse(AppLockSetupFlow.onPinSet(prefs, PinSetupReason.ENABLE_LOCK))
        assertFalse(prefs.isLockEnabled)

        assertTrue(prefs.setNewPin("2468"))
        assertTrue(AppLockSetupFlow.onPinSet(prefs, PinSetupReason.ENABLE_LOCK))
        assertTrue(prefs.isLockEnabled)

        assertEquals(null, AppLockSetupFlow.onToggleRequested(prefs, enable = false))
        assertFalse(prefs.isLockEnabled)
    }

    @Test
    fun `unlock with the default or unreadable PIN asks for a new one`() {
        assertEquals(PinSetupReason.AFTER_UNLOCK, AppLockSetupFlow.afterUnlock(prefs))
        assertTrue(prefs.setNewPin("2468"))
        assertEquals(null, AppLockSetupFlow.afterUnlock(prefs))
        removeStoredHash()
        assertEquals(PinSetupReason.AFTER_UNLOCK, AppLockSetupFlow.afterUnlock(prefs))
        // A new PIN set after the device-credential unlock makes the lock usable again
        assertTrue(prefs.setNewPin("1357"))
        assertEquals(PinState.CUSTOM_PIN, prefs.pinState)
        assertTrue(prefs.verifyPin("1357"))
    }
}
