package com.opsdeck.app.model

import android.content.Context
import androidx.core.content.edit
import android.content.SharedPreferences
import com.opsdeck.app.config.PersistedStoreRegistry

/**
 * Android [SharedPreferences] adapter implementing the DataStore-ready [KeyValueStore] seam.
 */
class SharedPreferencesKeyValueStore(
    private val prefs: SharedPreferences
) : KeyValueStore {
    private fun isBlockedSecretKey(key: String): Boolean {
        if (key in SecretBlockingSharedPreferences.SENSITIVE_KEYS) {
            SafeLog.w("NonSecretSettingsStore", "Blocked write of sensitive key '$key' to non-secret store")
            return true
        }
        return false
    }

    override fun contains(key: String): Boolean = prefs.contains(key)
    override fun getString(key: String, default: String): String = prefs.getString(key, default) ?: default
    override fun putString(key: String, value: String) {
        if (!isBlockedSecretKey(key)) prefs.edit { putString(key, value) }
    }
    override fun getBoolean(key: String, default: Boolean): Boolean = prefs.getBoolean(key, default)
    override fun putBoolean(key: String, value: Boolean) {
        if (!isBlockedSecretKey(key)) prefs.edit { putBoolean(key, value) }
    }
    override fun getInt(key: String, default: Int): Int = prefs.getInt(key, default)
    override fun putInt(key: String, value: Int) {
        if (!isBlockedSecretKey(key)) prefs.edit { putInt(key, value) }
    }
    override fun getLong(key: String, default: Long): Long = prefs.getLong(key, default)
    override fun putLong(key: String, value: Long) {
        if (!isBlockedSecretKey(key)) prefs.edit { putLong(key, value) }
    }
    override fun remove(key: String) = prefs.edit { remove(key) }
    override fun clear() { prefs.edit { clear() } }
    override fun snapshot(): Map<String, Any?> = HashMap(prefs.all)

    override fun restore(values: Map<String, Any?>) {
        prefs.edit {
            clear()
            values.forEach { (k, v) ->
                if (isBlockedSecretKey(k)) return@forEach
                when (v) {
                    is String -> putString(k, v)
                    is Int -> putInt(k, v)
                    is Long -> putLong(k, v)
                    is Boolean -> putBoolean(k, v)
                    is Float -> putFloat(k, v)
                }
            }
        }
    }

    fun flushSync(): Boolean = prefs.edit().commit()
}

/**
 * Typed, DataStore-ready store for all non-secret UI, fleet sync, and operational preferences.
 * Decoupled from Keystore-backed [SecurityPreferences] so non-sensitive flags and cached JSON
 * lists never contend with hardware Keystore I/O, while performing one-time non-destructive
 * migration from legacy [EncryptedSharedPreferences] entries on first read.
 */
class NonSecretSettingsStore(
    private val store: KeyValueStore,
    private val legacyPrefs: SharedPreferences? = null
) {
    private val knownHostsLock = Any()

    @Volatile
    private var cachedKnownHosts: List<String>? = null

    private fun readString(key: String, default: String): String {
        if (store.contains(key)) return store.getString(key, default)
        val legacy = legacyPrefs?.takeIf { it.contains(key) }?.getString(key, null)
        if (legacy != null) {
            store.putString(key, legacy)
            return legacy
        }
        return default
    }

    private fun readBoolean(key: String, default: Boolean): Boolean {
        if (store.contains(key)) return store.getBoolean(key, default)
        val legacy = legacyPrefs?.takeIf { it.contains(key) }?.getBoolean(key, default)
        if (legacy != null) {
            store.putBoolean(key, legacy)
            return legacy
        }
        return default
    }

    private fun readInt(key: String, default: Int): Int {
        if (store.contains(key)) return store.getInt(key, default)
        val legacy = legacyPrefs?.takeIf { it.contains(key) }?.getInt(key, default)
        if (legacy != null) {
            store.putInt(key, legacy)
            return legacy
        }
        return default
    }

    private fun readLong(key: String, default: Long): Long {
        if (store.contains(key)) return store.getLong(key, default)
        val legacy = legacyPrefs?.takeIf { it.contains(key) }?.getLong(key, default)
        if (legacy != null) {
            store.putLong(key, legacy)
            return legacy
        }
        return default
    }

    var isLockEnabled: Boolean
        get() = readBoolean("lock_enabled", true)
        set(value) = store.putBoolean("lock_enabled", value)

    /** Non-secret marker that a custom PIN exists, so an unreadable hash can never fall back to the default PIN. */
    var customPinSet: Boolean
        get() = store.getBoolean("custom_pin_set", false)
        set(value) = store.putBoolean("custom_pin_set", value)

    var autoLockTimeoutSeconds: Int
        get() = readInt("auto_lock_timeout", 120).coerceIn(0, 3600)
        set(value) = store.putInt("auto_lock_timeout", value.coerceIn(0, 3600))

    var routingMode: String
        get() = SshRuntimeContext.normalizeRoutingMode(readString("routing_mode", "dual"))
        set(value) = store.putString("routing_mode", SshRuntimeContext.normalizeRoutingMode(value))

    var customNodesJson: String
        get() = readString("custom_nodes_json", "[]")
        set(value) = store.putString("custom_nodes_json", value)

    /** The text of a node list that could not be read, before a new list is saved over it. */
    internal fun keepBrokenNodes(raw: String) {
        if (store.getString("custom_nodes_json_broken", "") != raw) store.putString("custom_nodes_json_broken", raw)
    }

    var adHocSshBookmarksJson: String
        get() = readString("ad_hoc_ssh_bookmarks_json", "[]")
        set(value) = store.putString("ad_hoc_ssh_bookmarks_json", value)

    var hostStartupCommandsJson: String
        get() = readString("host_startup_commands_json", "{}")
        set(value) = store.putString("host_startup_commands_json", value)

    var dismissedAlertsJson: String
        get() = readString("dismissed_alerts_json", "[]")
        set(value) = store.putString("dismissed_alerts_json", value)

    var periodicSyncEnabled: Boolean
        get() = readBoolean("periodic_sync_enabled", false)
        set(value) = store.putBoolean("periodic_sync_enabled", value)

    var periodicSyncIntervalMinutes: Int
        get() = readInt("periodic_sync_interval_min", 15).coerceIn(15, 1440)
        set(value) = store.putInt("periodic_sync_interval_min", value.coerceIn(15, 1440))

    var periodicSyncWifiOnly: Boolean
        get() = readBoolean("periodic_sync_wifi_only", false)
        set(value) = store.putBoolean("periodic_sync_wifi_only", value)

    var backgroundNotificationsEnabled: Boolean
        get() = readBoolean("bg_notifications_enabled", true)
        set(value) = store.putBoolean("bg_notifications_enabled", value)

    var lastWorkSyncTimestamp: Long
        get() = readLong("last_work_sync_ts", 0L)
        set(value) = store.putLong("last_work_sync_ts", value)

    var lastWorkSyncSummary: String
        get() = readString("last_work_sync_summary", "Not checked in the background yet")
        set(value) = store.putString("last_work_sync_summary", value)

    var themeMode: String
        get() = readString("theme_mode", "SYSTEM")
        set(value) = store.putString("theme_mode", value)

    var liveRefreshSeconds: Int
        get() = readInt("live_refresh_seconds", 0).let { if (it <= 0) 0 else it.coerceIn(5, 3600) }
        set(value) = store.putInt("live_refresh_seconds", if (value <= 0) 0 else value.coerceIn(5, 3600))

    var sshIdleTimeoutMinutes: Int
        get() = readInt("ssh_idle_timeout_min", 30).let { if (it <= 0) 0 else it.coerceIn(1, 240) }
        set(value) = store.putInt("ssh_idle_timeout_min", if (value <= 0) 0 else value.coerceIn(1, 240))

    var strictHostKeyChecking: Boolean
        get() = readBoolean("strict_host_key_checking", false)
        set(value) = store.putBoolean("strict_host_key_checking", value)

    var knownHostsJson: String
        get() = readString("ssh_known_hosts_json", "[]")
        set(value) {
            synchronized(knownHostsLock) {
                store.putString("ssh_known_hosts_json", value)
                cachedKnownHosts = null
            }
        }

    val sshServerAddresses = SshServerAddresses(
        read = { store.getString("ssh_server_addresses_json", "{}") },
        write = { store.putString("ssh_server_addresses_json", it) }
    )

    /** See [VpnDelayStore]. */
    var vpnServerDelaysJson: String
        get() = store.getString("vpn_server_delays_json", "{}")
        set(value) = store.putString("vpn_server_delays_json", value)

    fun getKnownHostEntries(): List<String> {
        cachedKnownHosts?.let { return it }
        return synchronized(knownHostsLock) {
            cachedKnownHosts?.let { return@synchronized it }
            val parsed = try {
                JsonCodecs.compact.fromJson<List<String>>(knownHostsJson, FleetDataRepository.STRING_LIST_TYPE)
                    .orEmpty()
                    .map { it.trim() }
                    .filter { it.isNotEmpty() && !it.startsWith("#") }
            } catch (e: Exception) {
                SafeLog.d("NonSecretSettingsStore", "getKnownHostEntries: ${e.javaClass.simpleName}")
                emptyList()
            }
            cachedKnownHosts = parsed
            parsed
        }
    }

    fun addKnownHostEntry(entry: String): List<String> = synchronized(knownHostsLock) {
        val clean = entry.trim()
        if (clean.isEmpty()) return@synchronized getKnownHostEntries()
        val updated = getKnownHostEntries().filterNot { it.equals(clean, ignoreCase = true) } + clean
        store.putString("ssh_known_hosts_json", JsonCodecs.compact.toJson(updated))
        cachedKnownHosts = updated
        updated
    }

    fun removeKnownHostEntry(entry: String): List<String> = synchronized(knownHostsLock) {
        val clean = entry.trim()
        val updated = getKnownHostEntries().filterNot { it == clean }
        store.putString("ssh_known_hosts_json", JsonCodecs.compact.toJson(updated))
        cachedKnownHosts = updated
        updated
    }

    fun clearKnownHostEntries() = synchronized(knownHostsLock) {
        store.putString("ssh_known_hosts_json", "[]")
        cachedKnownHosts = emptyList()
    }

    var terminalFontSizeSp: Int
        get() = readInt("terminal_font_size_sp", 12).coerceIn(9, 18)
        set(value) = store.putInt("terminal_font_size_sp", value.coerceIn(9, 18))

    /** Label of the terminal screen size chosen last, one of [TERMINAL_GRID_SIZES]. New tabs start with it. */
    var terminalGridSize: String
        get() = readString("terminal_grid_size", TERMINAL_GRID_SIZES.first().first)
        set(value) = store.putString("terminal_grid_size", value)

    var savedAppVersion: String
        get() = readString("app_version_current", AppVersion.BUILD_VERSION)
        set(value) = store.putString("app_version_current", value)

    var lastCriticalAlertFingerprint: String
        get() = readString("last_critical_alert_fp", "")
        set(value) = store.putString("last_critical_alert_fp", value)

    /** Home, Nodes, Services and Tools. True until [AppMode.setUp] has decided. */
    var showServerTools: Boolean
        get() = store.getBoolean(KEY_SHOW_SERVER_TOOLS, true)
        set(value) = store.putBoolean(KEY_SHOW_SERVER_TOOLS, value)

    /** Checks the servers in the background although their tools are hidden. */
    var keepServerChecks: Boolean
        get() = store.getBoolean("keep_server_checks", false)
        set(value) = store.putBoolean("keep_server_checks", value)

    var lockScope: LockScope
        get() = LockScope.entries.find { it.name == store.getString("lock_scope", LockScope.APP.name) } ?: LockScope.APP
        set(value) = store.putString("lock_scope", value.name)

    var isVpnSetupDone: Boolean
        get() = store.getBoolean("vpn_setup_done", true)
        set(value) = store.putBoolean("vpn_setup_done", value)

    fun invalidateCaches() {
        synchronized(knownHostsLock) {
            cachedKnownHosts = null
        }
    }

    fun contains(key: String): Boolean = store.contains(key)

    fun snapshot(): Map<String, Any?> = store.snapshot()

    fun restore(values: Map<String, Any?>) {
        store.restore(values)
        invalidateCaches()
    }

    fun flushSync(): Boolean = (store as? SharedPreferencesKeyValueStore)?.flushSync() ?: true

    companion object {
        internal const val KEY_SHOW_SERVER_TOOLS = "show_server_tools"
        @Volatile
        private var cachedStore: NonSecretSettingsStore? = null

        @Volatile
        private var cachedAppHash: Int = 0

        fun shared(context: Context, legacyPrefs: SharedPreferences? = null): NonSecretSettingsStore {
            val appCtx = context.applicationContext ?: context
            val hash = System.identityHashCode(appCtx)
            val existing = cachedStore
            if (existing != null && cachedAppHash == hash) return existing
            return synchronized(this) {
                val again = cachedStore
                if (again != null && cachedAppHash == hash) {
                    again
                } else {
                    val sp = appCtx.getSharedPreferences(PersistedStoreRegistry.NON_SECRET_SETTINGS, Context.MODE_PRIVATE)
                    NonSecretSettingsStore(SharedPreferencesKeyValueStore(sp), legacyPrefs).also {
                        cachedStore = it
                        cachedAppHash = hash
                    }
                }
            }
        }
    }
}
