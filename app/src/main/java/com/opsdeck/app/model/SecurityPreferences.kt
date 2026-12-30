package com.opsdeck.app.model

import android.content.Context
import android.content.SharedPreferences
import com.opsdeck.app.vpn.VpnProfile
import com.opsdeck.app.vpn.VpnSettings
import kotlinx.coroutines.flow.StateFlow
import java.security.MessageDigest
import java.security.SecureRandom

class SecurityPreferences(context: Context) {
    // Shared process-wide: creating EncryptedSharedPreferences does keystore work, and the app used to build a new
    // instance on almost every repository call (including per node on the main thread at startup)
    private val appContext: Context = context.applicationContext ?: context
    private val prefs: SharedPreferences = sharedPrefs(context)
    private val telemetryCachePrefs: SharedPreferences = sharedTelemetryCachePrefs(context)
    internal val nonSecretStore: NonSecretSettingsStore = NonSecretSettingsStore.shared(context, prefs)

    init {
        // Installs from before rc.4 have a readable PIN hash but no custom-PIN marker. Write the marker once here,
        // not in the pinState getter, so reading the state never writes settings.
        syncCustomPinMarker()
    }

    private fun syncCustomPinMarker() {
        migrateLegacyPinIfNeeded()
        val hashReadable = !prefs.getString(KEY_PIN_HASH_V2, null).isNullOrBlank() &&
            !prefs.getString(KEY_PIN_SALT_V2, null).isNullOrBlank()
        if (hashReadable && !nonSecretStore.customPinSet) nonSecretStore.customPinSet = true
    }

    val pinLength: Int
        get() {
            migrateLegacyPinIfNeeded()
            val stored = prefs.getInt(KEY_PIN_LEN_V2, 0)
            return if (stored in 4..8) stored else 4
        }

    var userPin: String
        get() {
            migrateLegacyPinIfNeeded()
            return if (prefs.contains(KEY_PIN_HASH_V2)) "*".repeat(pinLength) else DEFAULT_PIN
        }
        set(value) {
            if (value.length in 4..8 && value.all { it in '0'..'9' }) {
                storePinHash(value)
            }
        }

    /** How the app lock can be unlocked right now. */
    enum class PinState {
        /** No custom PIN was ever set: the well-known default PIN still works (and the app asks for a new one). */
        DEFAULT_PIN,
        /** A custom PIN hash is readable. */
        CUSTOM_PIN,
        /** A custom PIN was set but its hash/length can't be read: fail closed, biometrics/device credential only. */
        UNAVAILABLE
    }

    val pinState: PinState
        get() {
            migrateLegacyPinIfNeeded()
            val hashReadable = !prefs.getString(KEY_PIN_HASH_V2, null).isNullOrBlank() &&
                !prefs.getString(KEY_PIN_SALT_V2, null).isNullOrBlank()
            val storedLength = prefs.getInt(KEY_PIN_LEN_V2, 0)
            if (hashReadable) {
                // Without the stored length the keypad cannot know how many digits to take
                return if (storedLength in 4..8) PinState.CUSTOM_PIN else PinState.UNAVAILABLE
            }
            // Never fall back to the default PIN once a custom one existed (Keystore fallback, quarantined entry);
            // a stored 5-8 digit length without its hash means the same and could never match the default anyway.
            return if (nonSecretStore.customPinSet || storedLength in 5..8) PinState.UNAVAILABLE else PinState.DEFAULT_PIN
        }

    fun verifyPin(candidate: String): Boolean {
        when (pinState) {
            PinState.UNAVAILABLE -> return false
            PinState.DEFAULT_PIN -> return MessageDigest.isEqual(
                candidate.toByteArray(Charsets.UTF_8),
                DEFAULT_PIN.toByteArray(Charsets.UTF_8)
            )
            PinState.CUSTOM_PIN -> Unit
        }
        val storedHashB64 = prefs.getString(KEY_PIN_HASH_V2, null) ?: return false
        val storedSaltB64 = prefs.getString(KEY_PIN_SALT_V2, null) ?: return false
        return try {
            val salt = Base64Compat.decode(storedSaltB64)
            val expectedHash = Base64Compat.decode(storedHashB64)
            val candidateHash = PinHash.compute(candidate, salt)
            MessageDigest.isEqual(expectedHash, candidateHash)
        } catch (e: Exception) {
            SafeLog.d("SecurityPreferences", "L53: ${e.javaClass.simpleName}")
            false
        }
    }

    private fun migrateLegacyPinIfNeeded() {
        val legacy = prefs.getString("user_pin", null) ?: return
        if (!prefs.contains(KEY_PIN_HASH_V2) && legacy.length in 4..8 && legacy.all { it in '0'..'9' }) {
            // Kept while it cannot be stored, or the lock would fall back to the default PIN
            if (!storePinHash(legacy)) return
        }
        prefs.edit().remove("user_pin").apply()
    }

    /** False when the secure storage did not take the PIN; then nothing says that one is set. */
    private fun storePinHash(pin: String): Boolean {
        if (isSecretWriteBlocked) return false
        // An entry that could not be read a moment ago refuses a write. Reading all three first keeps a new salt from
        // ending up next to the old hash, which no PIN would match.
        prefs.getString(KEY_PIN_HASH_V2, null)
        prefs.getString(KEY_PIN_SALT_V2, null)
        prefs.getInt(KEY_PIN_LEN_V2, 0)
        val salt = ByteArray(16).apply { SecureRandom().nextBytes(this) }
        val hash = Base64Compat.encodeToString(PinHash.compute(pin, salt))
        val isWritten = try {
            prefs.edit()
                .putString(KEY_PIN_HASH_V2, hash)
                .putString(KEY_PIN_SALT_V2, Base64Compat.encodeToString(salt))
                .putInt(KEY_PIN_LEN_V2, pin.length.coerceIn(4, 8))
                .remove("user_pin")
                .commit()
        } catch (e: Exception) {
            // Encrypting throws when the Keystore does not answer
            SafeLog.w("SecurityPreferences", "Could not save the PIN", e)
            false
        }
        if (!isWritten || prefs.getString(KEY_PIN_HASH_V2, null) != hash) return false
        nonSecretStore.customPinSet = true
        return true
    }

    var isLockEnabled: Boolean
        get() = nonSecretStore.isLockEnabled
        set(value) { nonSecretStore.isLockEnabled = value }

    var autoLockTimeoutSeconds: Int
        get() = nonSecretStore.autoLockTimeoutSeconds
        set(value) { nonSecretStore.autoLockTimeoutSeconds = value }

    var showServerTools: Boolean by nonSecretStore::showServerTools
    var keepServerChecks: Boolean by nonSecretStore::keepServerChecks
    var lockScope: LockScope by nonSecretStore::lockScope
    var isVpnSetupDone: Boolean by nonSecretStore::isVpnSetupDone

    var routingMode: String
        get() = nonSecretStore.routingMode
        set(value) { nonSecretStore.routingMode = value }

    var sshPrivateKey: String
        get() = prefs.getString("ssh_private_key", DEFAULT_SSH_PRIVATE_KEY) ?: DEFAULT_SSH_PRIVATE_KEY
        set(value) = prefs.edit().putString("ssh_private_key", value).apply()

    var sshPassword: String
        get() = prefs.getString("ssh_password", DEFAULT_SSH_PASSWORD) ?: DEFAULT_SSH_PASSWORD
        set(value) = prefs.edit().putString("ssh_password", value).apply()

    var sshKeyPassphrase: String
        get() = prefs.getString("ssh_key_passphrase", "") ?: ""
        set(value) = prefs.edit().putString("ssh_key_passphrase", value).apply()

    var customNodesJson: String
        get() = nonSecretStore.customNodesJson
        set(value) { nonSecretStore.customNodesJson = value }

    var adHocSshBookmarksJson: String
        get() = nonSecretStore.adHocSshBookmarksJson
        set(value) { nonSecretStore.adHocSshBookmarksJson = value }

    var hostStartupCommandsJson: String
        get() = nonSecretStore.hostStartupCommandsJson
        set(value) { nonSecretStore.hostStartupCommandsJson = value }

    var cloudReIpSettingsJson: String
        get() = prefs.getString("cloud_reip_settings_json", "") ?: ""
        set(value) = prefs.edit().putString("cloud_reip_settings_json", value).apply()

    fun loadCloudReIpSettings(): CloudReIpSettings {
        val stored = if (cloudReIpSettingsJson.isBlank()) {
            CloudReIpSettings()
        } else {
            sanitizeCloudReIpSettings(readSaved<CloudReIpSettings>("cloud_reip_settings_json", cloudReIpSettingsJson, "cloud accounts").value)
        }
        return stored
    }

    fun saveCloudReIpSettings(settings: CloudReIpSettings) {
        cloudReIpSettingsJson = FleetDataRepository.gson.toJson(sanitizeCloudReIpSettings(settings))
    }

    var tailscaleApiSettingsJson: String
        get() = prefs.getString("tailscale_api_settings_json", "") ?: ""
        set(value) {
            cachedTailscaleApiSettings = null
            prefs.edit().putString("tailscale_api_settings_json", value).apply()
        }

    fun loadTailscaleApiSettings(): TailscaleApiSettings {
        cachedTailscaleApiSettings?.let { return it }
        val raw = tailscaleApiSettingsJson
        if (raw.isBlank()) return TailscaleApiSettings().also { if (!isUnreadable("tailscale_api_settings_json")) cachedTailscaleApiSettings = it }
        return sanitizeTailscaleApiSettings(readSaved<TailscaleApiSettings>("tailscale_api_settings_json", raw, "Tailscale settings").value)
            .also { cachedTailscaleApiSettings = it }
    }

    /** What cannot be read is copied to a key of its own, because the next save replaces the text. */
    private inline fun <reified T> readSaved(key: String, raw: String, what: String): SavedJson.Saved<T> =
        SavedJson.read(raw, object : com.google.gson.reflect.TypeToken<T>() {}.type, what) { broken ->
            if (prefs.getString(key + "_broken", null) != broken) prefs.edit().putString(key + "_broken", broken).apply()
        }

    fun loadHostSshOverrides(): Map<String, HostSshOverride> {
        cachedHostSshOverrides?.let { return it }
        val raw = prefs.getString("host_ssh_overrides_json", null)
        if (raw.isNullOrBlank()) return emptyMap<String, HostSshOverride>().also { if (!areHostSshOverridesUnreadable()) cachedHostSshOverrides = it }
        return readSaved<Map<String?, HostSshOverride?>>("host_ssh_overrides_json", raw, "SSH logins").value.orEmpty().entries
            .mapNotNull { (k, v) ->
                val host = k?.trim()?.lowercase().orEmpty()
                val clean = sanitizeHostSshOverride(v)
                if (host.isEmpty() || clean == null) null else host to clean
            }
            .toMap()
            .also { cachedHostSshOverrides = it }
    }

    fun getHostSshOverride(hostname: String?): HostSshOverride? {
        val key = hostname?.trim()?.lowercase().orEmpty()
        if (key.isEmpty()) return null
        return loadHostSshOverrides()[key]?.takeIf { it.authMode != HostSshAuthMode.GLOBAL_DEFAULT }
    }

    /** The stored logins exist but the Keystore does not answer right now: they are not "none", so nothing may replace them. */
    fun areHostSshOverridesUnreadable(): Boolean = isUnreadable("host_ssh_overrides_json")

    /** Some saved secret exists but cannot be read at the moment. */
    fun areSecretsUnreadable(): Boolean =
        // Reading everything finds out what cannot be read; the result has only the rest
        isSecretWriteBlocked || (prefs as? KeystoreEncryptedPrefs)?.apply { all }?.unreadableKeys().orEmpty().isNotEmpty()

    private fun isUnreadable(key: String): Boolean = prefs.contains(key) && (prefs as? KeystoreEncryptedPrefs)?.isUnreadableNow(key) == true

    /** Returns false when nothing was saved, because secure storage does not work right now. */
    @Synchronized
    fun saveHostSshOverride(hostname: String, override: HostSshOverride?): Boolean {
        val key = hostname.trim().lowercase()
        if (key.isEmpty()) return true
        val current = loadHostSshOverrides().toMutableMap()
        if (areHostSshOverridesUnreadable()) return false
        if (isSecretWriteBlocked && override != null && override.authMode != HostSshAuthMode.GLOBAL_DEFAULT) return false
        if (override == null || override.authMode == HostSshAuthMode.GLOBAL_DEFAULT) {
            current.remove(key)
        } else {
            current[key] = override
        }
        cachedHostSshOverrides = current.toMap()
        prefs.edit().putString("host_ssh_overrides_json", FleetDataRepository.gson.toJson(current)).apply()
        SshConnectionManager.disconnectHostname(key, reason = "host_ssh_override_saved", resetAuthLockout = true)
        return true
    }

    @Synchronized
    fun removeHostSshOverride(hostname: String?) {
        val key = hostname?.trim()?.lowercase().orEmpty()
        if (key.isEmpty()) return
        val current = loadHostSshOverrides().toMutableMap()
        if (current.remove(key) != null) {
            cachedHostSshOverrides = current.toMap()
        prefs.edit().putString("host_ssh_overrides_json", FleetDataRepository.gson.toJson(current)).apply()
        }
        SshConnectionManager.disconnectHostname(key, reason = "host_ssh_override_removed", resetAuthLockout = true)
    }

    @Synchronized
    fun clearHostSshOverrides() {
        cachedHostSshOverrides = emptyMap()
        prefs.edit().remove("host_ssh_overrides_json").apply()
    }

    fun saveTailscaleApiSettings(settings: TailscaleApiSettings) {
        tailscaleApiSettingsJson = FleetDataRepository.gson.toJson(sanitizeTailscaleApiSettings(settings))
        TailscaleAclClient.clearTokenCache()
    }

    var cachedNodesJson: String
        get() = readTelemetryCache("cached_nodes_json", "[]")
        set(value) = telemetryCachePrefs.edit().putString("cached_nodes_json", value).apply()

    var dismissedAlertsJson: String
        get() = nonSecretStore.dismissedAlertsJson
        set(value) { nonSecretStore.dismissedAlertsJson = value }

    var benchmarkHistoryJson: String
        get() = readTelemetryCache("benchmark_history", "{}")
        set(value) = telemetryCachePrefs.edit().putString("benchmark_history", value).apply()

    /**
     * Reads non-secret telemetry cache from unencrypted private SharedPreferences,
     * transparently migrating any legacy value stored in EncryptedSharedPreferences once.
     */
    private fun readTelemetryCache(key: String, defaultValue: String): String {
        val cached = telemetryCachePrefs.getString(key, null)
        if (cached != null) return cached
        val legacy = prefs.getString(key, null)
        if (legacy != null) {
            telemetryCachePrefs.edit().putString(key, legacy).apply()
            prefs.edit().remove(key).apply()
            return legacy
        }
        return defaultValue
    }

    // WorkManager & Background Sync Preferences (delegated to NonSecretSettingsStore)
    var periodicSyncEnabled: Boolean
        get() = nonSecretStore.periodicSyncEnabled
        set(value) { nonSecretStore.periodicSyncEnabled = value }

    var periodicSyncIntervalMinutes: Int
        get() = nonSecretStore.periodicSyncIntervalMinutes
        set(value) { nonSecretStore.periodicSyncIntervalMinutes = value }

    var periodicSyncWifiOnly: Boolean
        get() = nonSecretStore.periodicSyncWifiOnly
        set(value) { nonSecretStore.periodicSyncWifiOnly = value }

    var backgroundNotificationsEnabled: Boolean
        get() = nonSecretStore.backgroundNotificationsEnabled
        set(value) { nonSecretStore.backgroundNotificationsEnabled = value }

    var lastWorkSyncTimestamp: Long
        get() = nonSecretStore.lastWorkSyncTimestamp
        set(value) { nonSecretStore.lastWorkSyncTimestamp = value }

    var lastWorkSyncSummary: String
        get() = nonSecretStore.lastWorkSyncSummary
        set(value) { nonSecretStore.lastWorkSyncSummary = value }

    var themeMode: String
        get() = nonSecretStore.themeMode
        set(value) { nonSecretStore.themeMode = value }

    var liveRefreshSeconds: Int
        get() = nonSecretStore.liveRefreshSeconds
        set(value) { nonSecretStore.liveRefreshSeconds = value }

    var sshIdleTimeoutMinutes: Int
        get() = nonSecretStore.sshIdleTimeoutMinutes
        set(value) { nonSecretStore.sshIdleTimeoutMinutes = value }

    var strictHostKeyChecking: Boolean
        get() = nonSecretStore.strictHostKeyChecking
        set(value) { nonSecretStore.strictHostKeyChecking = value }

    var knownHostsJson: String
        get() = nonSecretStore.knownHostsJson
        set(value) { nonSecretStore.knownHostsJson = value }

    val sshServerAddresses: SshServerAddresses get() = nonSecretStore.sshServerAddresses

    fun getKnownHostEntries(): List<String> = nonSecretStore.getKnownHostEntries()

    fun addKnownHostEntry(entry: String): List<String> = nonSecretStore.addKnownHostEntry(entry)

    fun removeKnownHostEntry(entry: String): List<String> = nonSecretStore.removeKnownHostEntry(entry)

    fun clearKnownHostEntries() = nonSecretStore.clearKnownHostEntries()

    var cloudflareApiToken: String
        get() = prefs.getString("cloudflare_api_token", DEFAULT_CF_TOKEN) ?: DEFAULT_CF_TOKEN
        set(value) = prefs.edit().putString("cloudflare_api_token", value.trim()).apply()

    var cloudflareZoneId: String
        get() = prefs.getString("cloudflare_zone_id", DEFAULT_CF_ZONE_ID) ?: DEFAULT_CF_ZONE_ID
        set(value) = prefs.edit().putString("cloudflare_zone_id", value.trim()).apply()

    var terminalFontSizeSp: Int
        get() = nonSecretStore.terminalFontSizeSp
        set(value) { nonSecretStore.terminalFontSizeSp = value }

    var savedAppVersion: String
        get() = nonSecretStore.savedAppVersion
        set(value) { nonSecretStore.savedAppVersion = value }

    /** Servers, rules and everything else about the VPN, see [VpnSettingsStore]. */
    private val vpnSettings = VpnSettingsStore(
        prefs = { prefs },
        delays = VpnDelayStore(nonSecretStore),
        readSaved = { raw -> readSaved(VpnSettingsStore.KEY, raw, "VPN settings") },
        isUnreadable = { isUnreadable(VpnSettingsStore.KEY) }
    )

    fun loadVpnSettings(): VpnSettings = vpnSettings.load()

    /** Atomic read-modify-write so UI, workers, and OpsDeckVpnService never clobber concurrent edits. */
    fun updateVpnSettings(transform: (VpnSettings) -> VpnSettings): VpnSettings = vpnSettings.update(transform)

    /** The user changed [base] to [changed] on the screen. What the service or a worker saved meanwhile stays. */
    fun changeVpnSettings(base: VpnSettings, changed: VpnSettings): VpnSettings = vpnSettings.change(base, changed)

    fun saveVpnSettings(settings: VpnSettings) = vpnSettings.save(settings)

    fun sanitizeDecodedVpnSettings(decoded: VpnSettings?, overrideProfiles: List<VpnProfile>? = null): VpnSettings =
        VpnSettingsStore.sanitize(decoded, overrideProfiles)

    val hasDefaultCredentials: Boolean
        get() = com.opsdeck.app.config.BuiltInSeed.defaultCredentials().let { d ->
            (d.sshPrivateKey.isNotBlank() && sshPrivateKey == d.sshPrivateKey) || (d.sshPassword.isNotEmpty() && sshPassword == d.sshPassword)
        }

    /** Only the sign-in: the switch for known hosts is a safety setting of its own and stays as it is. */
    fun clearCredentials() {
        prefs.edit()
            .remove("ssh_private_key")
            .remove("ssh_password")
            .remove("ssh_key_passphrase")
            .apply()
    }

    var lastCriticalAlertFingerprint: String
        get() = nonSecretStore.lastCriticalAlertFingerprint
        set(value) { nonSecretStore.lastCriticalAlertFingerprint = value }

    private val pinLockout = PinLockoutStore(appContext) { prefs }
    var pinFailedAttempts: Int by pinLockout::failedAttempts
    var pinLockoutUntilMs: Long by pinLockout::untilMs

    fun countPinTry(atLeast: Int = 0): Int = pinLockout.countTry(atLeast)
    fun resetPinLockout() = pinLockout.reset()

    internal fun resetPinToDefault() {
        prefs.edit()
            .remove(KEY_PIN_HASH_V2)
            .remove(KEY_PIN_SALT_V2)
            .remove(KEY_PIN_LEN_V2)
            .remove("user_pin")
            .putInt("pin_failed_attempts", 0)
            .putLong("pin_lockout_until_ms", 0L)
            .apply()
        nonSecretStore.customPinSet = false
    }

    // ---------- opsdeck-config engine support ----------

    /** Raw access for the config importer's snapshot/rollback (values come back decrypted). */
    internal fun rawPrefs(): SharedPreferences {
        VpnSettingsStore.finishWriting()
        return prefs
    }

    internal fun getConfigValue(key: String): String? = prefs.getString(key, null)

    /** PIN hash material exactly as stored, or null when the default PIN is in use. */
    internal fun exportPinMaterial(): Triple<String, String, Int>? {
        migrateLegacyPinIfNeeded()
        val hash = prefs.getString(KEY_PIN_HASH_V2, null) ?: return null
        val salt = prefs.getString(KEY_PIN_SALT_V2, null) ?: return null
        return Triple(hash, salt, pinLength)
    }

    internal fun importPinMaterial(editor: SharedPreferences.Editor, hash: String, salt: String, length: Int) {
        editor.putString(KEY_PIN_HASH_V2, hash)
            .putString(KEY_PIN_SALT_V2, salt)
            .putInt(KEY_PIN_LEN_V2, length.coerceIn(4, 8))
            .remove("user_pin")
    }

    /** Drops in-memory caches after the config importer wrote or rolled back raw values. */
    internal fun invalidateCaches() {
        VpnSettingsStore.finishWriting()
        VpnSettingsStore.forget()
        cachedHostSshOverrides = null
        cachedTailscaleApiSettings = null
        nonSecretStore.invalidateCaches()
        VpnSettingsStore.onChanged()
    }

    fun updatePin(oldPin: String, newPin: String): Boolean {
        if (verifyPin(oldPin) && isAcceptableNewPin(newPin)) {
            return storePinHash(newPin)
        }
        return false
    }

    /**
     * Sets a new PIN without the current one. Only for flows that already proved the user (unlocked app enabling the
     * lock, or the set-a-PIN prompt right after an unlock). Rejects the default PIN.
     */
    fun setNewPin(newPin: String): Boolean {
        if (!isAcceptableNewPin(newPin)) return false
        return storePinHash(newPin)
    }

    companion object {
        /** Well-known factory PIN; never accepted as a new PIN. */
        const val DEFAULT_PIN = "1234"

        fun isAcceptableNewPin(pin: String): Boolean =
            pin.length in 4..8 && pin.all { it in '0'..'9' } && pin != DEFAULT_PIN

        @Suppress("USELESS_ELVIS", "SENSELESS_COMPARISON")
        internal fun sanitizeCloudReIpSettings(raw: CloudReIpSettings?): CloudReIpSettings {
            if (raw == null) return CloudReIpSettings()
            val safeOci = LinkedHashMap<String, OciRegionAccount>()
            (raw.ociAccounts ?: emptyMap<String?, OciRegionAccount?>()).forEach { (k, v) ->
                val key = (k as String?)?.trim().orEmpty()
                if (key.isNotEmpty() && v != null) {
                    safeOci[key] = OciRegionAccount(
                        region = (v.region as String?) ?: "",
                        tenancyOcid = (v.tenancyOcid as String?) ?: "",
                        userOcid = (v.userOcid as String?) ?: "",
                        fingerprint = (v.fingerprint as String?) ?: "",
                        privateKeyPem = (v.privateKeyPem as String?) ?: "",
                        compartmentOcid = (v.compartmentOcid as String?) ?: ""
                    )
                }
            }
            val gcpRaw = raw.gcpAccount as GcpCloudAccount?
            val safeGcp = if (gcpRaw == null) {
                GcpCloudAccount()
            } else {
                GcpCloudAccount(
                    serviceAccountJson = (gcpRaw.serviceAccountJson as String?) ?: "",
                    zone = (gcpRaw.zone as String?) ?: "",
                    instanceName = (gcpRaw.instanceName as String?) ?: "",
                    accessConfigName = ((gcpRaw.accessConfigName as String?) ?: "").ifBlank { "External NAT" }
                )
            }
            return CloudReIpSettings(ociAccounts = safeOci, gcpAccount = safeGcp)
        }

        @Suppress("USELESS_ELVIS", "SENSELESS_COMPARISON")
        internal fun sanitizeTailscaleApiSettings(raw: TailscaleApiSettings?): TailscaleApiSettings {
            if (raw == null) return TailscaleApiSettings()
            return TailscaleApiSettings(
                tailnet = ((raw.tailnet as String?) ?: "").ifBlank { "-" },
                oauthClientId = (raw.oauthClientId as String?) ?: "",
                oauthClientSecret = (raw.oauthClientSecret as String?) ?: "",
                apiKey = (raw.apiKey as String?) ?: ""
            )
        }

        @Suppress("USELESS_ELVIS", "SENSELESS_COMPARISON")
        internal fun sanitizeHostSshOverride(raw: HostSshOverride?): HostSshOverride? {
            if (raw == null) return null
            return HostSshOverride(
                authMode = (raw.authMode as HostSshAuthMode?) ?: HostSshAuthMode.GLOBAL_DEFAULT,
                password = (raw.password as String?) ?: "",
                privateKey = (raw.privateKey as String?) ?: "",
                keyPassphrase = (raw.keyPassphrase as String?) ?: ""
            )
        }

        private const val KEY_PIN_HASH_V2 = "user_pin_hash_v2"
        private const val KEY_PIN_SALT_V2 = "user_pin_salt_v2"
        private const val KEY_PIN_LEN_V2 = "user_pin_len_v2"

        const val MAX_PIN_LOCKOUT_MS = 300_000L

        fun computePinLockoutDurationMs(failedAttempts: Int): Long {
            if (failedAttempts < 5) return 0L
            val exponent = ((failedAttempts - 5) / 2).coerceAtMost(3)
            return (30_000L * (1L shl exponent)).coerceAtMost(MAX_PIN_LOCKOUT_MS)
        }

        @Volatile
        var isPlaintextFallbackActive: Boolean = false
            private set

        @Volatile
        var isSecretWriteBlocked: Boolean = false
            private set

        val vpnSettingsVersion: StateFlow<Long> get() = VpnSettingsStore.version

        @Volatile
        private var cachedHostSshOverrides: Map<String, HostSshOverride>? = null

        @Volatile
        private var cachedTailscaleApiSettings: TailscaleApiSettings? = null

        @Volatile
        private var cachedPrefs: SharedPreferences? = null

        @Volatile
        private var cachedPrefsAppHash: Int = 0

        @Volatile
        private var cachedTelemetryPrefs: SharedPreferences? = null

        @Volatile
        private var cachedTelemetryAppHash: Int = 0

        private fun sharedPrefs(context: Context): SharedPreferences {
            val appCtx = context.applicationContext ?: context
            val hash = System.identityHashCode(appCtx)
            val existing = cachedPrefs
            if (existing != null && cachedPrefsAppHash == hash) return existing
            return synchronized(this) {
                val again = cachedPrefs
                if (again != null && cachedPrefsAppHash == hash) {
                    again
                } else {
                    createPrefs(appCtx).also {
                        cachedPrefs = it
                        cachedPrefsAppHash = hash
                        VpnSettingsStore.forget()
                        cachedHostSshOverrides = null
                        cachedTailscaleApiSettings = null
                    }
                }
            }
        }

        private fun sharedTelemetryCachePrefs(context: Context): SharedPreferences {
            val appCtx = context.applicationContext ?: context
            val hash = System.identityHashCode(appCtx)
            val existing = cachedTelemetryPrefs
            if (existing != null && cachedTelemetryAppHash == hash) return existing
            return synchronized(this) {
                val again = cachedTelemetryPrefs
                if (again != null && cachedTelemetryAppHash == hash) {
                    again
                } else {
                    appCtx.getSharedPreferences("opsdeck_telemetry_cache", Context.MODE_PRIVATE).also {
                        cachedTelemetryPrefs = it
                        cachedTelemetryAppHash = hash
                    }
                }
            }
        }

        private fun createPrefs(context: Context): SharedPreferences = createPrefsWithRetry(
            context = context,
            isTestEnvironment = android.os.Build.FINGERPRINT.equals("robolectric", ignoreCase = true)
        )

        internal fun createPrefsWithRetry(
            context: Context,
            isTestEnvironment: Boolean,
            encryptedFactory: () -> SharedPreferences = {
                KeystoreEncryptedPrefs.create(context, "opsdeck_keystore_sec")
            }
        ): SharedPreferences {
            var lastError: Exception? = null
            repeat(2) { attempt ->
                try {
                    val encrypted = encryptedFactory()
                    isPlaintextFallbackActive = false
                    isSecretWriteBlocked = false
                    return encrypted
                } catch (e: Exception) {
                    lastError = e
                    if (attempt == 0) {
                        Thread.sleep(300)
                        SafeLog.w("SecurityPreferences", "KeystoreEncryptedPrefs init attempt 1 failed; retrying once", e)
                    }
                }
            }
            SafeLog.e("SecurityPreferences", "KeystoreEncryptedPrefs failed after retry; entering fail-closed fallback", lastError)
            isPlaintextFallbackActive = true
            val fallback = context.getSharedPreferences("opsdeck_sec_fallback", Context.MODE_PRIVATE)
            return if (isTestEnvironment) {
                isSecretWriteBlocked = false
                fallback
            } else {
                isSecretWriteBlocked = true
                SecretBlockingSharedPreferences(fallback)
            }
        }

        /** Attempts to re-initialize Keystore-backed storage after a transient failure. */
        fun tryRecoverEncryptedStore(context: Context): Boolean {
            val appCtx = context.applicationContext ?: context
            return synchronized(this) {
                try {
                    val encrypted = KeystoreEncryptedPrefs.create(appCtx, "opsdeck_keystore_sec")
                    cachedPrefs = encrypted
                    cachedPrefsAppHash = System.identityHashCode(appCtx)
                    VpnSettingsStore.forget()
                    cachedHostSshOverrides = null
                    cachedTailscaleApiSettings = null
                    isPlaintextFallbackActive = false
                    isSecretWriteBlocked = false
                    true
                } catch (e: Exception) {
                    SafeLog.w("SecurityPreferences", "Keystore recovery attempt failed", e)
                    false
                }
            }
        }

        /** Credentials are never compiled in: they come from the first-launch seed or a config import. */
        const val DEFAULT_CF_TOKEN = ""
        const val DEFAULT_CF_ZONE_ID = ""
        const val DEFAULT_SSH_PRIVATE_KEY = ""
        private const val DEFAULT_SSH_PASSWORD = ""
    }
}
