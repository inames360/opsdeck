package com.opsdeck.app.model

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.security.UnrecoverableKeyException
import javax.crypto.KeyGenerator

/** 1.0.0-rc.33: a Keystore that does not answer for a moment must not cost the user the stored servers. */
@RunWith(RobolectricTestRunner::class)
class Rc33KeystoreTest {
    private val good = SoftwareAesGcmBackend(KeyGenerator.getInstance("AES").apply { init(256) }.generateKey())
    private var busy = false
    private val backend = object : PrefsCipherBackend {
        override fun encrypt(plaintext: String) = good.encrypt(plaintext)
        override fun decrypt(stored: String): String? = if (busy) throw UnrecoverableKeyException("busy") else good.decrypt(stored)
    }
    private val backing = ApplicationProvider.getApplicationContext<Context>().getSharedPreferences("rc33_keystore", Context.MODE_PRIVATE)
    private fun newProcess() = KeystoreEncryptedPrefs(backing, backend)

    @Test
    fun `a read that fails for a moment keeps the entry`() {
        newProcess().edit().putString("servers", "three").commit()
        val prefs = newProcess()
        busy = true
        assertNull(prefs.getString("servers", null))
        assertTrue(prefs.isUnreadableNow("servers"))
        busy = false
        assertEquals("three", prefs.getString("servers", null))
        assertFalse(prefs.isUnreadableNow("servers"))
        assertEquals(0, prefs.quarantinedEntryCount())
    }

    @Test
    fun `defaults written after a failed read do not replace the entry`() {
        newProcess().edit().putString("servers", "three").commit()
        val prefs = newProcess()
        busy = true
        prefs.getString("servers", null)
        busy = false
        prefs.edit().putString("servers", "none").commit()
        assertEquals("three", prefs.getString("servers", null))
        prefs.edit().putString("servers", "four").commit()
        assertEquals("four", newProcess().getString("servers", null))
    }

    @Test
    fun `an entry that stays unreadable can be replaced`() {
        newProcess().edit().putString("servers", "three").commit()
        val prefs = newProcess()
        busy = true
        prefs.getString("servers", null)
        prefs.edit().putString("servers", "new").commit()
        busy = false
        assertEquals("new", newProcess().getString("servers", null))
    }
}
