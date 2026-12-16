package com.opsdeck.app.model

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.opsdeck.app.config.PersistedStoreRegistry
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Focused tests for 1.0.0-pre.28 [NonSecretSettingsStore] & [SecurityPreferences] isolation:
 * concurrent reads/writes, corrupted JSON recovery, strict secret vs non-secret isolation,
 * one-time non-destructive legacy migration, and fail-closed Keystore fallback behavior.
 */
@RunWith(RobolectricTestRunner::class)
class Pre28SettingsIsolationTest {

    @Test
    fun nonSecretStore_concurrentKnownHostMutations_remainConsistent() {
        val backing = InMemoryKeyValueStore()
        val store = NonSecretSettingsStore(backing)

        val pool = Executors.newFixedThreadPool(4)
        try {
            val tasks = (1..24).map { i ->
                Callable {
                    store.addKnownHostEntry("203.0.113.$i ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAITest$i")
                    store.getKnownHostEntries().size
                }
            }
            pool.invokeAll(tasks).forEach { it.get() }
        } finally {
            pool.shutdownNow()
        }

        assertEquals(24, store.getKnownHostEntries().size)
        store.invalidateCaches()
        assertEquals(24, store.getKnownHostEntries().size)
    }

    @Test
    fun nonSecretStore_recoversGracefullyFromCorruptedJson() {
        val backing = InMemoryKeyValueStore()
        backing.putString("ssh_known_hosts_json", "{not-valid-json[")
        val store = NonSecretSettingsStore(backing)

        assertEquals(emptyList<String>(), store.getKnownHostEntries())
        store.addKnownHostEntry("198.51.100.5 ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIRecovered")
        assertEquals(1, store.getKnownHostEntries().size)
    }

    @Test
    fun nonSecretStore_migratesLegacyEncryptedKeysOnceWithoutDestroyingLegacy() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val legacy = ctx.getSharedPreferences("pre28_legacy_migration_test", Context.MODE_PRIVATE)
        legacy.edit().clear()
            .putString("theme_mode", "DARK")
            .putInt("live_refresh_seconds", 600)
            .putBoolean("periodic_sync_enabled", true)
            .putString("ssh_password", "super-secret-do-not-migrate")
            .commit()

        val backing = InMemoryKeyValueStore()
        val store = NonSecretSettingsStore(backing, legacyPrefs = legacy)

        assertEquals("DARK", store.themeMode)
        assertEquals(600, store.liveRefreshSeconds)
        assertTrue(store.periodicSyncEnabled)

        // Values are now persisted in the non-secret store, and secrets were never copied over
        assertEquals("DARK", backing.getString("theme_mode"))
        assertFalse(backing.contains("ssh_password"))
        // Legacy store was not destructively wiped
        assertEquals("DARK", legacy.getString("theme_mode", null))

        // Subsequent updates write only to NonSecretSettingsStore
        store.themeMode = "LIGHT"
        assertEquals("LIGHT", store.themeMode)
        assertEquals("DARK", legacy.getString("theme_mode", null))
    }

    @Test
    fun securityPreferences_keepsSecretsStrictlyOutOfNonSecretStore() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val secPrefs = SecurityPreferences(ctx)
        secPrefs.sshPassword = "ssh-secret-password-28"
        secPrefs.cloudflareApiToken = "cf-secret-token-28"
        secPrefs.themeMode = "DARK"
        secPrefs.liveRefreshSeconds = 900

        val nonSecretRaw = ctx.getSharedPreferences(PersistedStoreRegistry.NON_SECRET_SETTINGS, Context.MODE_PRIVATE)
        assertEquals("DARK", nonSecretRaw.getString("theme_mode", null))
        assertEquals(900, nonSecretRaw.getInt("live_refresh_seconds", 0))
        assertNull(nonSecretRaw.getString("ssh_password", null))
        assertNull(nonSecretRaw.getString("cloudflare_api_token", null))
        assertEquals("ssh-secret-password-28", secPrefs.sshPassword)
        assertEquals("cf-secret-token-28", secPrefs.cloudflareApiToken)
    }

    @Test
    fun keystoreFailureOnRealDevice_remainsFailClosedWithSecretBlocking() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val blockedPrefs = SecurityPreferences.createPrefsWithRetry(
            context = ctx,
            isTestEnvironment = false,
            encryptedFactory = { throw IllegalStateException("Simulated Keystore failure") }
        )

        assertTrue(SecurityPreferences.isPlaintextFallbackActive)
        assertTrue(SecurityPreferences.isSecretWriteBlocked)
        assertTrue(blockedPrefs is SecretBlockingSharedPreferences)

        // Secret writes must be blocked fail-closed (never persisted in plaintext fallback)
        blockedPrefs.edit().putString("ssh_password", "must-not-be-written").apply()
        assertNull(blockedPrefs.getString("ssh_password", null))
    }
}
