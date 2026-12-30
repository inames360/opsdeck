package com.opsdeck.app.model

import android.content.SharedPreferences

/**
 * Fail-closed [SharedPreferences] wrapper used when Android Keystore fails to initialize on a real device.
 *
 * Allows non-secret UI/app preferences to continue functioning so the user can open Settings and recover,
 * while refusing to write sensitive credentials (SSH keys, passwords, passphrases, API tokens, and
 * credential-bearing JSON blobs) to plaintext storage.
 */
internal class SecretBlockingSharedPreferences(
    private val delegate: SharedPreferences,
    private val onBlockedWrite: (key: String) -> Unit = { key ->
        SafeLog.w("SecretBlockingPrefs", "Blocked plaintext write of sensitive key '$key' while Keystore is unavailable")
    }
) : SharedPreferences by delegate {

    override fun edit(): SharedPreferences.Editor = BlockingEditor(delegate.edit(), onBlockedWrite)

    private class BlockingEditor(
        private val delegate: SharedPreferences.Editor,
        private val onBlockedWrite: (key: String) -> Unit
    ) : SharedPreferences.Editor {

        private fun isBlocked(key: String?): Boolean {
            if (key != null && key in SENSITIVE_KEYS) {
                onBlockedWrite(key)
                return true
            }
            return false
        }

        override fun putString(key: String?, value: String?): SharedPreferences.Editor {
            if (!isBlocked(key)) delegate.putString(key, value)
            return this
        }

        override fun putStringSet(key: String?, values: MutableSet<String>?): SharedPreferences.Editor {
            if (!isBlocked(key)) delegate.putStringSet(key, values)
            return this
        }

        override fun putInt(key: String?, value: Int): SharedPreferences.Editor {
            if (!isBlocked(key)) delegate.putInt(key, value)
            return this
        }

        override fun putLong(key: String?, value: Long): SharedPreferences.Editor {
            if (!isBlocked(key)) delegate.putLong(key, value)
            return this
        }

        override fun putFloat(key: String?, value: Float): SharedPreferences.Editor {
            if (!isBlocked(key)) delegate.putFloat(key, value)
            return this
        }

        override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor {
            if (!isBlocked(key)) delegate.putBoolean(key, value)
            return this
        }

        override fun remove(key: String?): SharedPreferences.Editor {
            delegate.remove(key)
            return this
        }

        override fun clear(): SharedPreferences.Editor {
            delegate.clear()
            return this
        }

        override fun commit(): Boolean = delegate.commit()

        override fun apply() = delegate.apply()
    }

    companion object {
        val SENSITIVE_KEYS: Set<String> = setOf(
            "ssh_private_key",
            "ssh_password",
            "ssh_key_passphrase",
            "cloudflare_api_token",
            "tailscale_api_settings_json",
            "cloud_reip_settings_json",
            "host_ssh_overrides_json",
            "xray_vpn_settings_json",
            "tailscale_api_settings_json_broken",
            "cloud_reip_settings_json_broken",
            "host_ssh_overrides_json_broken",
            "xray_vpn_settings_json_broken",
            "user_pin",
            "user_pin_hash_v2",
            "user_pin_salt_v2"
        )
    }
}
