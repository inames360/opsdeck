package com.opsdeck.app.model

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.opsdeck.app.ui.components.ErrorBoundaryController
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import javax.crypto.KeyGenerator

@RunWith(RobolectricTestRunner::class)
class Pre89SecurityLockAndKeystoreTest {

    @Test
    fun keystoreEncryptedPrefs_quarantinesCorruptEncryptedEntryWithoutWipingValidEntries() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val backing = ctx.getSharedPreferences("pre89_quarantine_test", Context.MODE_PRIVATE)
        backing.edit().clear().commit()

        val keyGen = KeyGenerator.getInstance("AES").apply { init(256) }
        val prefs = KeystoreEncryptedPrefs(backing, SoftwareAesGcmBackend(keyGen.generateKey()))

        prefs.edit().putString("valid_key", "secret-value").commit()
        backing.edit().putString("corrupt_key", "${AesGcmWireFormat.PREFIX}AAAA_bad_ciphertext").commit()

        assertEquals("secret-value", prefs.getString("valid_key", null))
        assertNull(prefs.getString("corrupt_key", null))
        assertEquals(1, prefs.quarantinedEntryCount())
        assertFalse(backing.contains("corrupt_key"))
        assertEquals("secret-value", prefs.getString("valid_key", null))
    }

    @Test
    fun securityPreferences_computesExponentialPinLockoutAndClampsClockSkew() {
        assertEquals(0L, PinLockoutStore.lockoutMs(0))
        assertEquals(0L, PinLockoutStore.lockoutMs(4))
        assertEquals(30_000L, PinLockoutStore.lockoutMs(5))
        assertEquals(60_000L, PinLockoutStore.lockoutMs(7))
        assertEquals(120_000L, PinLockoutStore.lockoutMs(9))
        assertEquals(240_000L, PinLockoutStore.lockoutMs(11))

        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val secPrefs = AppContainer.get(ctx).securityPreferences
        secPrefs.pinLockoutUntilMs = Long.MAX_VALUE
        val maxAllowed = System.currentTimeMillis() + PinLockoutStore.MAX_LOCKOUT_MS + 1_000L
        assertTrue(secPrefs.pinLockoutUntilMs <= maxAllowed)
        secPrefs.resetPinLockout()
        assertEquals(0L, secPrefs.pinLockoutUntilMs)
    }

    @Test
    fun errorBoundaryController_redactsTokensAndBoundsLongMessages() {
        val controller = ErrorBoundaryController()
        controller.reportError(IllegalStateException("GET https://example.com/api?token=supersecret123 failed"))
        val msg = controller.currentError.orEmpty()
        assertFalse(msg.contains("supersecret123"))

        controller.reportMessage("A".repeat(1500))
        assertTrue((controller.currentError?.length ?: 0) <= 1001)
    }
}
