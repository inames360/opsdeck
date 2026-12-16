package com.opsdeck.app.model

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class Pre90LintAndModernizationTest {

    @Test
    fun sharedPreferencesKeyValueStore_ktxClearAndRestoreBlockSecretKeys() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val store = SharedPreferencesKeyValueStore(
            ctx.getSharedPreferences("pre90_ktx_test", Context.MODE_PRIVATE)
        )
        store.restore(
            mapOf(
                "routing_mode" to "dual",
                "ssh_password" to "must-be-blocked",
                "ssh_private_key" to "must-be-blocked"
            )
        )
        assertEquals("dual", store.getString("routing_mode", ""))
        assertEquals("", store.getString("ssh_password", ""))
        assertFalse(store.snapshot().containsKey("ssh_private_key"))

        store.clear()
        store.flushSync()
        assertTrue(store.snapshot().isEmpty())
    }
}
