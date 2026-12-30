package com.opsdeck.app.model

import android.content.Context
import android.content.SharedPreferences
import com.opsdeck.app.config.AppCatalog
import com.opsdeck.app.config.BuiltInSeed
import com.opsdeck.app.vpn.VpnProfile
import com.opsdeck.app.vpn.VpnSettings
import kotlinx.coroutines.flow.StateFlow

/**
 * The one door to everything the app saves about itself. Behind it, each part has a store of its own: [AppSettings] in the
 * [NonSecretSettingsStore], the PIN in the [PinStore], logins in the [SshLoginStore], accounts in the [CloudAccountStore]
 * and the VPN in the [VpnSettingsStore].
 */
class SecurityPreferences(context: Context) {
    private val appContext: Context = context.applicationContext ?: context

    @Volatile
    private var prefs: SharedPreferences = SecureStorage.open(appContext)

    /** The storage that works now: one that did not open at the start is replaced as soon as it does. */
    private fun secure(): SharedPreferences {
        if (prefs is SecretBlockingSharedPreferences) prefs = SecureStorage.open(appContext)
        return prefs
    }

    internal val nonSecretStore: NonSecretSettingsStore = NonSecretSettingsStore.shared(appContext)
    private val secrets = SecretTexts(::secure)
    private val pins = PinStore(::secure, nonSecretStore)
    private val pinLockout = PinLockoutStore(appContext, ::secure)
    private val logins = SshLoginStore(secrets)
    private val accounts = CloudAccountStore(secrets)
    private val measurements: SharedPreferences = appContext.getSharedPreferences("opsdeck_telemetry_cache", Context.MODE_PRIVATE)
    private val vpnSettings = VpnSettingsStore(
        prefs = ::secure,
        delays = VpnDelayStore(nonSecretStore),
        readSaved = { raw -> secrets.read(VpnSettingsStore.KEY, raw, "VPN settings") },
        isUnreadable = { secrets.isUnreadable(VpnSettingsStore.KEY) }
    )

    init {
        pins.markCustomPin()
    }

    // ---------- plain settings, by name. A new one needs no name here: prefs[AppSettings.NAME] ----------

    operator fun <T : Any> get(setting: Setting<T>): T = nonSecretStore[setting]

    operator fun <T : Any> set(setting: Setting<T>, value: T) {
        nonSecretStore[setting] = value
    }

    var isLockEnabled: Boolean by nonSecretStore::isLockEnabled
    var autoLockTimeoutSeconds: Int by nonSecretStore::autoLockTimeoutSeconds
    var showServerTools: Boolean by nonSecretStore::showServerTools
    var keepServerChecks: Boolean by nonSecretStore::keepServerChecks
    var lockScope: LockScope by nonSecretStore::lockScope
    var isVpnSetupDone: Boolean by nonSecretStore::isVpnSetupDone
    var routingMode: String by nonSecretStore::routingMode
    var customNodesJson: String by nonSecretStore::customNodesJson
    var adHocSshBookmarksJson: String by nonSecretStore::adHocSshBookmarksJson
    var hostStartupCommandsJson: String by nonSecretStore::hostStartupCommandsJson
    var dismissedAlertsJson: String by nonSecretStore::dismissedAlertsJson
    var lastCriticalAlertFingerprint: String by nonSecretStore::lastCriticalAlertFingerprint
    var periodicSyncEnabled: Boolean by nonSecretStore::periodicSyncEnabled
    var periodicSyncIntervalMinutes: Int by nonSecretStore::periodicSyncIntervalMinutes
    var periodicSyncWifiOnly: Boolean by nonSecretStore::periodicSyncWifiOnly
    var backgroundNotificationsEnabled: Boolean by nonSecretStore::backgroundNotificationsEnabled
    var lastWorkSyncTimestamp: Long by nonSecretStore::lastWorkSyncTimestamp
    var lastWorkSyncSummary: String by nonSecretStore::lastWorkSyncSummary
    var themeMode: String by nonSecretStore::themeMode
    var liveRefreshSeconds: Int by nonSecretStore::liveRefreshSeconds
    var terminalFontSizeSp: Int by nonSecretStore::terminalFontSizeSp
    var savedAppVersion: String by nonSecretStore::savedAppVersion
    var sshIdleTimeoutMinutes: Int by nonSecretStore::sshIdleTimeoutMinutes
    var strictHostKeyChecking: Boolean by nonSecretStore::strictHostKeyChecking
    var knownHostsJson: String by nonSecretStore::knownHostsJson
    val sshServerAddresses: SshServerAddresses get() = nonSecretStore.sshServerAddresses

    fun getKnownHostEntries(): List<String> = nonSecretStore.getKnownHostEntries()
    fun addKnownHostEntry(entry: String): List<String> = nonSecretStore.addKnownHostEntry(entry)
    fun removeKnownHostEntry(entry: String): List<String> = nonSecretStore.removeKnownHostEntry(entry)
    fun clearKnownHostEntries() = nonSecretStore.clearKnownHostEntries()

    // ---------- app lock ----------

    val pinState: PinState get() = pins.state
    val pinLength: Int get() = pins.length
    fun verifyPin(candidate: String): Boolean = pins.verify(candidate)
    fun updatePin(oldPin: String, newPin: String): Boolean = pins.change(oldPin, newPin)

    /** See [PinStore.setNew]: only for a user who already proved who they are. */
    fun setNewPin(newPin: String): Boolean = pins.setNew(newPin)
    internal fun resetPinToDefault() = pins.reset()
    internal fun exportPinMaterial(): Triple<String, String, Int>? = pins.export()
    internal fun importPinMaterial(hash: String, salt: String, length: Int) = pins.import(hash, salt, length)

    var pinFailedAttempts: Int by pinLockout::failedAttempts
    var pinLockoutUntilMs: Long by pinLockout::untilMs
    fun countPinTry(atLeast: Int = 0): Int = pinLockout.countTry(atLeast)
    fun resetPinLockout() = pinLockout.reset()

    // ---------- SSH logins ----------

    var sshPrivateKey: String by logins::privateKey
    var sshPassword: String by logins::password
    var sshKeyPassphrase: String by logins::keyPassphrase
    fun clearCredentials() = logins.clear()

    /** The key or the password still is the one the app came with. */
    val hasDefaultCredentials: Boolean
        get() = BuiltInSeed.defaultCredentials().let { d ->
            (d.sshPrivateKey.isNotBlank() && sshPrivateKey == d.sshPrivateKey) || (d.sshPassword.isNotEmpty() && sshPassword == d.sshPassword)
        }

    fun loadHostSshOverrides(): Map<String, HostSshOverride> = logins.overrides()
    fun getHostSshOverride(hostname: String?): HostSshOverride? = logins.override(hostname)
    fun areHostSshOverridesUnreadable(): Boolean = logins.areOverridesUnreadable()

    /** Returns false when nothing was saved, because secure storage does not work right now. */
    fun saveHostSshOverride(hostname: String, override: HostSshOverride?): Boolean = logins.saveOverride(hostname, override)
    fun removeHostSshOverride(hostname: String?) = logins.removeOverride(hostname)
    fun renameHostSshOverride(from: String, to: String) = logins.renameOverride(from, to)
    fun clearHostSshOverrides() = logins.clearOverrides()

    // ---------- accounts ----------

    var cloudflareApiToken: String by accounts::cloudflareToken
    var cloudflareZoneId: String by accounts::cloudflareZoneId
    fun loadCloudReIpSettings(): CloudReIpSettings = accounts.reIp()
    fun saveCloudReIpSettings(settings: CloudReIpSettings) = accounts.saveReIp(settings)
    fun loadTailscaleApiSettings(): TailscaleApiSettings = accounts.tailscale()
    fun saveTailscaleApiSettings(settings: TailscaleApiSettings) = accounts.saveTailscale(settings)

    // ---------- VPN ----------

    fun loadVpnSettings(): VpnSettings = vpnSettings.load()

    /** Atomic read-modify-write so UI, workers, and OpsDeckVpnService never clobber concurrent edits. */
    fun updateVpnSettings(transform: (VpnSettings) -> VpnSettings): VpnSettings = vpnSettings.update(transform)

    /** The user changed [base] to [changed] on the screen. What the service or a worker saved meanwhile stays. */
    fun changeVpnSettings(base: VpnSettings, changed: VpnSettings): VpnSettings = vpnSettings.change(base, changed)
    fun saveVpnSettings(settings: VpnSettings) = vpnSettings.save(settings)
    fun sanitizeDecodedVpnSettings(decoded: VpnSettings?, overrideProfiles: List<VpnProfile>? = null): VpnSettings =
        VpnSettingsStore.sanitize(decoded, overrideProfiles)

    // ---------- measurements ----------

    var cachedNodesJson: String
        get() = readMeasurement("cached_nodes_json", "[]")
        set(value) = measurements.edit().putString("cached_nodes_json", value).apply()

    var benchmarkHistoryJson: String
        get() = readMeasurement("benchmark_history", "{}")
        set(value) = measurements.edit().putString("benchmark_history", value).apply()

    /** Old versions kept these encrypted. They are moved the first time they are read. */
    private fun readMeasurement(key: String, default: String): String {
        measurements.getString(key, null)?.let { return it }
        val old = secure().getString(key, null) ?: return default
        measurements.edit().putString(key, old).apply()
        secure().edit().remove(key).apply()
        return old
    }

    // ---------- export and import ----------

    /** Some saved secret exists but cannot be read at the moment. */
    fun areSecretsUnreadable(): Boolean = secrets.isAnyUnreadable()

    /** Raw access for the config importer's snapshot/rollback (values come back decrypted). */
    internal fun rawPrefs(): SharedPreferences {
        VpnSettingsStore.finishWriting()
        return secure()
    }

    /** What the config engine keeps under [key]. The lists of the catalog are no secrets and are not encrypted. */
    internal fun getConfigValue(key: String): String? =
        if (key in AppCatalog.ALL_KEYS) nonSecretStore.engineText(key) else secure().getString(key, null)

    internal fun putConfigValue(key: String, value: String) {
        if (key in AppCatalog.ALL_KEYS) nonSecretStore.putEngineText(key, value) else secrets[key] = value
    }

    /** Drops in-memory caches after the config importer wrote or rolled back raw values. */
    internal fun invalidateCaches() {
        VpnSettingsStore.finishWriting()
        VpnSettingsStore.forget()
        SshLoginStore.forget()
        CloudAccountStore.forget()
        nonSecretStore.invalidateCaches()
        VpnSettingsStore.onChanged()
    }

    companion object {
        /** The Keystore does not answer: secrets are refused, and what is saved now is not encrypted. See [SecureStorage]. */
        val isSecretWriteBlocked: Boolean get() = SecureStorage.isWriteBlocked
        val isPlaintextFallbackActive: Boolean get() = SecureStorage.isFallbackActive

        val vpnSettingsVersion: StateFlow<Long> get() = VpnSettingsStore.version
    }
}
