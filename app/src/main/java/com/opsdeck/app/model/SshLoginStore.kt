package com.opsdeck.app.model

/** How to sign in to the servers: one key and password for all, and other ones for single servers. */
internal class SshLoginStore(private val secrets: SecretTexts) {
    var privateKey: String by Secret("ssh_private_key")
    var password: String by Secret("ssh_password")
    var keyPassphrase: String by Secret("ssh_key_passphrase")

    private inner class Secret(private val key: String) {
        operator fun getValue(owner: Any?, property: kotlin.reflect.KProperty<*>): String = secrets[key]
        operator fun setValue(owner: Any?, property: kotlin.reflect.KProperty<*>, value: String) {
            secrets[key] = value
        }
    }

    /** Only the sign-in: the switch for known hosts is a safety setting of its own and stays as it is. */
    fun clear() = secrets.prefs.edit().remove("ssh_private_key").remove("ssh_password").remove("ssh_key_passphrase").apply()

    fun overrides(): Map<String, HostSshOverride> {
        val prefs = secrets.prefs
        remembered[prefs]?.let { return it }
        val raw = secrets[KEY_OVERRIDES]
        if (raw.isBlank()) return emptyMap<String, HostSshOverride>().also { if (!areOverridesUnreadable()) remembered[prefs] = it }
        return secrets.read<Map<String?, HostSshOverride?>>(KEY_OVERRIDES, raw, "SSH logins").value.orEmpty().entries
            .mapNotNull { (k, v) ->
                val host = k?.trim()?.lowercase().orEmpty()
                val clean = sanitize(v)
                if (host.isEmpty() || clean == null) null else host to clean
            }
            .toMap()
            .also { remembered[prefs] = it }
    }

    fun override(hostname: String?): HostSshOverride? {
        val key = hostname?.trim()?.lowercase().orEmpty()
        if (key.isEmpty()) return null
        return overrides()[key]?.takeIf { it.authMode != HostSshAuthMode.GLOBAL_DEFAULT }
    }

    /** The stored logins exist but the Keystore does not answer right now: they are not "none", so nothing may replace them. */
    fun areOverridesUnreadable(): Boolean = secrets.isUnreadable(KEY_OVERRIDES)

    /** Returns false when nothing was saved, because secure storage does not work right now. */
    @Synchronized
    fun saveOverride(hostname: String, override: HostSshOverride?): Boolean {
        val key = hostname.trim().lowercase()
        if (key.isEmpty()) return true
        val isRemoved = override == null || override.authMode == HostSshAuthMode.GLOBAL_DEFAULT
        val current = overrides()
        if (areOverridesUnreadable() || (SecureStorage.isWriteBlocked && !isRemoved)) return false
        store(if (override == null || isRemoved) current - key else current + (key to override))
        SshConnectionManager.disconnectHostname(key, reason = "host_ssh_override_saved", resetAuthLockout = true)
        return true
    }

    @Synchronized
    fun removeOverride(hostname: String?) {
        val key = hostname?.trim()?.lowercase().orEmpty()
        if (key.isEmpty()) return
        val current = overrides()
        if (key in current) store(current - key)
        SshConnectionManager.disconnectHostname(key, reason = "host_ssh_override_removed", resetAuthLockout = true)
    }

    @Synchronized
    fun clearOverrides() {
        remembered[secrets.prefs] = emptyMap()
        secrets.prefs.edit().remove(KEY_OVERRIDES).apply()
    }

    private fun store(all: Map<String, HostSshOverride>) {
        remembered[secrets.prefs] = all
        secrets[KEY_OVERRIDES] = FleetDataRepository.gson.toJson(all)
    }

    companion object {
        private const val KEY_OVERRIDES = "host_ssh_overrides_json"
        private val remembered = ReadOnce<Map<String, HostSshOverride>>()

        fun forget() = remembered.forget()

        @Suppress("USELESS_ELVIS", "SENSELESS_COMPARISON")
        fun sanitize(raw: HostSshOverride?): HostSshOverride? {
            if (raw == null) return null
            return HostSshOverride(
                authMode = (raw.authMode as HostSshAuthMode?) ?: HostSshAuthMode.GLOBAL_DEFAULT,
                password = (raw.password as String?) ?: "",
                privateKey = (raw.privateKey as String?) ?: "",
                keyPassphrase = (raw.keyPassphrase as String?) ?: ""
            )
        }
    }
}
