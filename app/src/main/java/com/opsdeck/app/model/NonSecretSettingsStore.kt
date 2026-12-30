package com.opsdeck.app.model

import android.content.Context
import androidx.core.content.edit
import android.content.SharedPreferences
import com.google.gson.JsonObject
import com.opsdeck.app.config.ConfigSection
import com.opsdeck.app.config.PersistedStoreRegistry
import kotlin.reflect.KProperty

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
 * Every setting that is not a secret, see [AppSettings] for the list. It is a plain file, so reading a switch never waits
 * for the Android Keystore. Old versions kept all of this encrypted; a value is copied from there when it is first read.
 */
class NonSecretSettingsStore(
    private val store: KeyValueStore,
    private val oldPrefs: () -> SharedPreferences? = { null }
) {
    private val knownHostsLock = Any()

    @Volatile
    private var cachedKnownHosts: List<String>? = null

    operator fun <T : Any> get(setting: Setting<T>): T = setting.read(store, oldPrefs())

    operator fun <T : Any> set(setting: Setting<T>, value: T) = setting.write(store, value)

    private operator fun <T : Any> Setting<T>.getValue(owner: NonSecretSettingsStore, property: KProperty<*>): T = this@NonSecretSettingsStore[this]

    private operator fun <T : Any> Setting<T>.setValue(owner: NonSecretSettingsStore, property: KProperty<*>, value: T) = this@NonSecretSettingsStore.set(this, value)

    // The names the rest of the app knows. A new setting does not need one: read it as store[AppSettings.NAME]
    var isLockEnabled by AppSettings.LOCK_ENABLED
    var customPinSet by AppSettings.CUSTOM_PIN_SET
    var autoLockTimeoutSeconds by AppSettings.AUTO_LOCK_SECONDS
    var lockScope by AppSettings.LOCK_SCOPE
    var routingMode by AppSettings.ROUTING_MODE
    var sshIdleTimeoutMinutes by AppSettings.SSH_IDLE_MINUTES
    var strictHostKeyChecking by AppSettings.STRICT_HOST_KEYS
    var customNodesJson by AppSettings.CUSTOM_NODES
    var adHocSshBookmarksJson by AppSettings.BOOKMARKS
    var hostStartupCommandsJson by AppSettings.STARTUP_COMMANDS
    var dismissedAlertsJson by AppSettings.DISMISSED_ALERTS
    var lastCriticalAlertFingerprint by AppSettings.LAST_CRITICAL_ALERT
    var periodicSyncEnabled by AppSettings.SYNC_ENABLED
    var periodicSyncIntervalMinutes by AppSettings.SYNC_MINUTES
    var periodicSyncWifiOnly by AppSettings.SYNC_WIFI_ONLY
    var backgroundNotificationsEnabled by AppSettings.NOTIFICATIONS
    var lastWorkSyncTimestamp by AppSettings.LAST_SYNC_TIME
    var lastWorkSyncSummary by AppSettings.LAST_SYNC_SUMMARY
    var themeMode by AppSettings.THEME
    var liveRefreshSeconds by AppSettings.LIVE_REFRESH_SECONDS
    var terminalFontSizeSp by AppSettings.TERMINAL_FONT_SP
    var terminalGridSize by AppSettings.TERMINAL_GRID
    var savedAppVersion by AppSettings.APP_VERSION
    var showServerTools by AppSettings.SHOW_SERVER_TOOLS
    var keepServerChecks by AppSettings.KEEP_SERVER_CHECKS
    var isVpnSetupDone by AppSettings.VPN_SETUP_DONE

    /** See [VpnDelayStore]. */
    var vpnServerDelaysJson by AppSettings.VPN_DELAYS

    /** The text of a node list that could not be read, before a new list is saved over it. */
    internal fun keepBrokenNodes(raw: String) {
        if (this[AppSettings.BROKEN_NODES] != raw) this[AppSettings.BROKEN_NODES] = raw
    }

    var knownHostsJson: String
        get() = this[AppSettings.KNOWN_HOSTS]
        set(value) {
            synchronized(knownHostsLock) {
                this[AppSettings.KNOWN_HOSTS] = value
                cachedKnownHosts = null
            }
        }

    val sshServerAddresses = SshServerAddresses(
        read = { this[AppSettings.SERVER_ADDRESSES] },
        write = { this[AppSettings.SERVER_ADDRESSES] = it }
    )

    /** The settings of [section] as they stand in an export file. */
    internal fun toFile(section: ConfigSection): JsonObject = JsonObject().apply {
        fun <T : Any> put(setting: Setting<T>) = add(setting.file?.name, setting.toJson(this@NonSecretSettingsStore[setting]))
        AppSettings.inFile(section).forEach { put(it) }
    }

    /** Takes the settings of [section] from a file. What it does not say goes back to the default, unless the table keeps it. */
    internal fun takeFromFile(section: ConfigSection, data: JsonObject) {
        fun <T : Any> take(setting: Setting<T>) {
            val value = setting.fromFile(data)
            if (value == null && setting.file?.isKeptWhenMissing == true) return
            this[setting] = value ?: setting.default
        }
        AppSettings.inFile(section).forEach { take(it) }
    }

    /** A text of the config engine that is no secret. Null when it was never saved, which is not the same as empty. */
    internal fun engineText(key: String): String? {
        if (store.contains(key)) return store.getString(key)
        return oldPrefs()?.getString(key, null)?.also { store.putString(key, it) }
    }

    internal fun putEngineText(key: String, value: String) = store.putString(key, value)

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
        this[AppSettings.KNOWN_HOSTS] = JsonCodecs.compact.toJson(updated)
        cachedKnownHosts = updated
        updated
    }

    fun removeKnownHostEntry(entry: String): List<String> = synchronized(knownHostsLock) {
        val clean = entry.trim()
        val updated = getKnownHostEntries().filterNot { it == clean }
        this[AppSettings.KNOWN_HOSTS] = JsonCodecs.compact.toJson(updated)
        cachedKnownHosts = updated
        updated
    }

    fun clearKnownHostEntries() = synchronized(knownHostsLock) {
        this[AppSettings.KNOWN_HOSTS] = "[]"
        cachedKnownHosts = emptyList()
    }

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
        @Volatile
        private var cachedStore: NonSecretSettingsStore? = null

        @Volatile
        private var cachedAppHash: Int = 0

        fun shared(context: Context): NonSecretSettingsStore {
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
                    NonSecretSettingsStore(SharedPreferencesKeyValueStore(sp)) { SecureStorage.open(appCtx) }.also {
                        cachedStore = it
                        cachedAppHash = hash
                    }
                }
            }
        }
    }
}
