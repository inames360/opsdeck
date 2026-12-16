package com.opsdeck.app

import android.content.SharedPreferences
import com.opsdeck.app.config.ConfigResidue
import com.opsdeck.app.model.KeyValueStore
import com.opsdeck.app.model.KeystoreEncryptedPrefs
import com.opsdeck.app.model.NonSecretSettingsStore
import com.opsdeck.app.model.SecretBlockingSharedPreferences
import com.opsdeck.app.model.SharedPreferencesKeyValueStore
import com.opsdeck.app.model.SoftwareAesGcmBackend
import com.opsdeck.app.model.TailscaleApiSettings
import com.opsdeck.app.ui.config.validateTailscaleSettingsInput
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import javax.crypto.KeyGenerator

/**
 * Pure-JVM regression tests for 1.0.0-pre.60 (Cycle 7/10):
 * Config Integrity, Input Validation & Reactive Settings Persistence.
 */
class Pre60ConfigIntegrityAndValidationTest {

    @Test
    fun nonSecretStore_blocksSensitiveKeys_andNormalizesRoutingAndIntervals() {
        val rawPrefs = InMemorySharedPreferences()
        val kv = SharedPreferencesKeyValueStore(rawPrefs)

        for (secretKey in SecretBlockingSharedPreferences.SENSITIVE_KEYS) {
            kv.putString(secretKey, "super-secret-value")
            assertFalse("Sensitive key $secretKey must never enter non-secret store", rawPrefs.contains(secretKey))
        }

        kv.restore(
            mapOf(
                "theme_mode" to "DARK",
                "ssh_private_key" to "-----BEGIN OPENSSH PRIVATE KEY-----",
                "cloudflare_api_token" to "tok_123"
            )
        )
        assertEquals("DARK", rawPrefs.getString("theme_mode", null))
        assertFalse(rawPrefs.contains("ssh_private_key"))
        assertFalse(rawPrefs.contains("cloudflare_api_token"))

        val store = NonSecretSettingsStore(kv)
        store.routingMode = "  PUBLIC "
        assertEquals("public", store.routingMode)
        store.routingMode = "auto"
        assertEquals("dual", store.routingMode)
        store.routingMode = "garbage_mode"
        assertEquals("dual", store.routingMode)

        store.periodicSyncIntervalMinutes = 1
        assertEquals(15, store.periodicSyncIntervalMinutes)
        store.periodicSyncIntervalMinutes = 99_999
        assertEquals(1440, store.periodicSyncIntervalMinutes)
    }

    @Test
    fun configResidueRestore_ignoresMalformedNonObjectContainersWithoutThrowing() {
        val exported = JsonParser.parseString("""{"themeMode":"DARK","items":[{"id":"n1"}]}""")
        val malformedResidue = JsonParser.parseString(
            """{"unknown":"not_an_object","fields":["bad"],"items":123}"""
        ).asJsonObject

        val restored = ConfigResidue.restore(exported, malformedResidue).asJsonObject
        assertEquals("DARK", restored.get("themeMode").asString)

        val malformedNested = JsonParser.parseString(
            """{"fields":{"items":{"items":"not_an_object"}}}"""
        ).asJsonObject
        val restoredNested = ConfigResidue.restore(exported, malformedNested).asJsonObject
        assertEquals(1, restoredNested.getAsJsonArray("items").size())
    }

    @Test
    fun keystoreEncryptedPrefs_getAll_omitsCorruptedEntriesWithoutNullValues() {
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val rawBacking = InMemorySharedPreferences()
        val encPrefs = KeystoreEncryptedPrefs(rawBacking, SoftwareAesGcmBackend(key))

        encPrefs.edit().putString("good_key", "hello").commit()
        rawBacking.edit().putString("corrupted_key", "enc_v1:not-valid-ciphertext").commit()

        val all = encPrefs.all
        assertEquals("hello", all["good_key"])
        assertFalse("Corrupted entry must be omitted from getAll()", all.containsKey("corrupted_key"))
        assertEquals("fallback", encPrefs.getString("corrupted_key", "fallback"))
    }

    @Test
    fun validateTailscaleSettingsInput_rejectsWhitespaceTailnetAndPartialOAuth() {
        assertNotNull(
            validateTailscaleSettingsInput(
                TailscaleApiSettings(tailnet = "my org.ts.net"),
                useOAuthTab = true
            )
        )
        assertNotNull(
            validateTailscaleSettingsInput(
                TailscaleApiSettings(tailnet = "-", oauthClientId = "cid-only", oauthClientSecret = ""),
                useOAuthTab = true
            )
        )
        assertNotNull(
            validateTailscaleSettingsInput(
                TailscaleApiSettings(tailnet = "-", oauthClientId = "", oauthClientSecret = "secret-only"),
                useOAuthTab = true
            )
        )
        assertNull(
            validateTailscaleSettingsInput(
                TailscaleApiSettings(tailnet = "-", oauthClientId = "cid", oauthClientSecret = "csec"),
                useOAuthTab = true
            )
        )
        assertNull(
            validateTailscaleSettingsInput(
                TailscaleApiSettings(tailnet = "-", apiKey = "tskey-api-sample"),
                useOAuthTab = false
            )
        )
    }

    private class InMemorySharedPreferences : SharedPreferences {
        private val map = LinkedHashMap<String, Any?>()

        override fun getAll(): MutableMap<String, *> = LinkedHashMap(map)
        override fun getString(key: String?, defValue: String?): String? = (map[key] as? String) ?: defValue
        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
            (map[key] as? Set<String>)?.toMutableSet() ?: defValues
        override fun getInt(key: String?, defValue: Int): Int = (map[key] as? Int) ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = (map[key] as? Long) ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = (map[key] as? Float) ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = (map[key] as? Boolean) ?: defValue
        override fun contains(key: String?): Boolean = map.containsKey(key)
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit

        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val staged = LinkedHashMap<String, Any?>()
            private val removed = LinkedHashSet<String>()
            private var cleared = false

            override fun putString(key: String?, value: String?) = apply { if (key != null) { staged[key] = value; removed.remove(key) } }
            override fun putStringSet(key: String?, values: MutableSet<String>?) = apply { if (key != null) { staged[key] = values?.toSet(); removed.remove(key) } }
            override fun putInt(key: String?, value: Int) = apply { if (key != null) { staged[key] = value; removed.remove(key) } }
            override fun putLong(key: String?, value: Long) = apply { if (key != null) { staged[key] = value; removed.remove(key) } }
            override fun putFloat(key: String?, value: Float) = apply { if (key != null) { staged[key] = value; removed.remove(key) } }
            override fun putBoolean(key: String?, value: Boolean) = apply { if (key != null) { staged[key] = value; removed.remove(key) } }
            override fun remove(key: String?) = apply { if (key != null) { staged.remove(key); removed.add(key) } }
            override fun clear() = apply { cleared = true; staged.clear(); removed.clear() }
            override fun commit(): Boolean { apply(); return true }
            override fun apply() {
                if (cleared) map.clear()
                removed.forEach { map.remove(it) }
                staged.forEach { (k, v) -> if (v == null) map.remove(k) else map[k] = v }
            }
        }
    }
}
