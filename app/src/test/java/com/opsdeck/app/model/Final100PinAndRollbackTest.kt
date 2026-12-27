package com.opsdeck.app.model

import android.content.Context
import android.content.SharedPreferences
import androidx.test.core.app.ApplicationProvider
import com.opsdeck.app.config.ConfigDeviceBridge
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.IOException

/** 1.0.0: the secure storage does not answer for a moment. */
@RunWith(RobolectricTestRunner::class)
class Final100PinAndRollbackTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val field = SecurityPreferences::class.java.getDeclaredField("prefs").apply { isAccessible = true }
    private val backing: SharedPreferences = context.getSharedPreferences("final100", Context.MODE_PRIVATE)
    private var isBusy = false
    private val backend = object : PrefsCipherBackend {
        override fun encrypt(plaintext: String) = AesGcmWireFormat.PREFIX + plaintext.reversed()
        override fun decrypt(stored: String): String? {
            if (isBusy) throw IOException("busy")
            return stored.removePrefix(AesGcmWireFormat.PREFIX).reversed()
        }
    }

    /** A new process: nothing decoded is remembered. */
    private fun restarted() = SecurityPreferences(context).also { field.set(it, KeystoreEncryptedPrefs(backing, backend)) }

    @Before
    fun setUp() {
        AppContainer.resetForTests()
        backing.edit().clear().commit()
    }

    @After
    fun tearDown() {
        isBusy = false
        restarted().resetPinToDefault()
        AppContainer.resetForTests()
    }

    @Test
    fun `a new PIN is written completely after the old one could not be read`() {
        assertTrue(restarted().setNewPin("2468"))
        isBusy = true
        val prefs = restarted()
        assertEquals(SecurityPreferences.PinState.UNAVAILABLE, prefs.pinState)
        isBusy = false
        assertTrue(prefs.setNewPin("13579"))
        assertTrue(restarted().verifyPin("13579"))
    }

    @Test
    fun `Android 7 computes the same PIN hash`() {
        val salt = ByteArray(16) { it.toByte() }
        assertArrayEquals(PinHash.compute("2468", salt), PinHash.computePortable("2468", salt))
    }

    @Test
    fun `undoing an import keeps what could not be read`() {
        KeystoreEncryptedPrefs(backing, backend).edit().putString("login", "secret").commit()
        val shared = AppContainer.get(context).securityPreferences
        field.set(shared, KeystoreEncryptedPrefs(backing, backend))
        val bridge = ConfigDeviceBridge(context)
        isBusy = true
        val snapshot = bridge.snapshot()
        isBusy = false
        shared.rawPrefs().edit().putString("added", "x").commit()
        bridge.restore(snapshot)
        assertEquals("secret", shared.rawPrefs().getString("login", null))
        assertEquals(null, shared.rawPrefs().getString("added", null))
    }
}
