package com.opsdeck.app.config

import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

/**
 * Fails when the app persists anything the config engine does not know about.
 * Scans main sources for SharedPreferences files, SQLite databases, filesDir/cacheDir sub-folders and every key
 * written to the secure store, and checks each against [PersistedStoreRegistry].
 */
class PersistedStoreRegistryTest {
    /** Everything that writes into the secure storage. The plain settings are registered from their own table. */
    private val SECRET_STORES = setOf(
        "SecurityPreferences.kt", "PinStore.kt", "PinLockoutStore.kt", "SshLoginStore.kt", "CloudAccountStore.kt", "VpnSettingsStore.kt"
    )

    private val mainDir: File = generateSequence(File("").absoluteFile) { it.parentFile }
        .map { File(it, "app/src/main/java") }.firstOrNull { it.isDirectory }
        ?: generateSequence(File("").absoluteFile) { it.parentFile }.map { File(it, "src/main/java") }.first { it.isDirectory }

    private val sources: Map<File, String> by lazy {
        mainDir.walkTopDown().filter { it.isFile && it.extension == "kt" }.associateWith { it.readText() }
    }

    @Test
    fun everyPreferencesFileAndDatabaseIsRegistered() {
        val found = mutableSetOf<String>()
        val patterns = listOf(
            Regex("""getSharedPreferences\(\s*"([^"]+)""""),
            Regex("""(?:PREFS_NAME|DB_NAME)\s*=\s*"([^"]+)""""),
            Regex("""KeystoreEncryptedPrefs\.create\([^,]+,\s*"([^"]+)""""),
            Regex("""const val (?:SECURE|SECURE_FALLBACK|TELEMETRY|SNIPPETS|NON_SECRET_SETTINGS) = "([^"]+)"""")
        )
        sources.values.forEach { text -> patterns.forEach { p -> p.findAll(text).forEach { found += it.groupValues[1] } } }
        assertTrue("scan found nothing - scanner broken", found.size >= 8)
        val registered = PersistedStoreRegistry.entries.map { it.store }.toSet() + PersistedStoreRegistry.storeAliases.keys
        val missing = found - registered
        if (missing.isNotEmpty()) fail("Unregistered persisted stores: $missing — add them to PersistedStoreRegistry")
    }

    @Test
    fun everySecureStoreKeyIsRegistered() {
        val secPrefs = sources.entries.filter { it.key.name in SECRET_STORES }.joinToString("\n") { it.value }
        val keys = mutableSetOf<String>()
        Regex("""(?:prefs|telemetryCachePrefs)\.(?:get\w+|contains)\(\s*"([a-z0-9_]+)"""").findAll(secPrefs).forEach { keys += it.groupValues[1] }
        Regex("""\.(?:put\w+|remove)\(\s*"([a-z0-9_]+)"""").findAll(secPrefs).forEach { keys += it.groupValues[1] }
        Regex("""(?:readMeasurement|Secret)\(\s*"([a-z0-9_]+)"""").findAll(secPrefs).forEach { keys += it.groupValues[1] }
        Regex("""secrets\[\s*"([a-z0-9_]+)"""").findAll(secPrefs).forEach { keys += it.groupValues[1] }
        Regex("""const val KEY(?:_\w+)? = "([a-z0-9_]+)"""").findAll(secPrefs).forEach { keys += it.groupValues[1] }
        assertTrue("scan found too few keys - scanner broken", keys.size >= 18)
        // Engine-owned keys written through getConfigValue / putConfig
        val engineKeys = AppCatalog.ALL_KEYS + listOf(
            ConfigDeviceBridge.KEY_IDS, ConfigDeviceBridge.KEY_PASSTHROUGH, ConfigDeviceBridge.KEY_LAST_IMPORT, ConfigDeviceBridge.KEY_SEED_VERSION
        )
        val telemetryKeys = setOf("cached_nodes_json", "benchmark_history")
        val missing = (keys + engineKeys).filter { key ->
            PersistedStoreRegistry.entry(PersistedStoreRegistry.SECURE, key) == null &&
                !(key in telemetryKeys && PersistedStoreRegistry.entry(PersistedStoreRegistry.TELEMETRY, key) != null)
        }
        if (missing.isNotEmpty()) fail("Secure-store keys not in PersistedStoreRegistry: $missing")
    }

    /** A key made up outside of the table would be missing in the export file without anybody noticing. */
    @Test
    fun plainSettingsAreOnlySavedThroughTheirTable() {
        val store = sources.entries.single { it.key.name == "NonSecretSettingsStore.kt" }.value.substringAfter("class NonSecretSettingsStore(")
        val direct = Regex("""store\.(?:put|get)\w+\(\s*"([^"]+)"""").findAll(store).map { it.groupValues[1] }.toList()
        assertTrue("saved past AppSettings: $direct", direct.isEmpty())
    }

    @Test
    fun everyFilesDirFolderIsRegistered() {
        val dirs = mutableSetOf<String>()
        Regex("""File\(\s*\w+\.(filesDir|cacheDir)\s*,\s*"([^"/]+)""").findAll(sources.values.joinToString("\n")).forEach {
            dirs += (if (it.groupValues[1] == "filesDir") "files:" else "cache:") + it.groupValues[2]
        }
        Regex("""File\(\s*(?:context\.|activity\.)?cacheDir\s*,\s*(SHARED_DIR|"shared)""").findAll(sources.values.joinToString("\n")).forEach { dirs += "cache:shared" }
        if (sources.values.any { it.contains("fun cacheDir(context: Context): File") }) dirs += "files:adblock_cache"
        val registered = PersistedStoreRegistry.entries.map { it.store }.toSet()
        val missing = dirs.filter { it !in registered }
        if (missing.isNotEmpty()) fail("Unregistered file stores: $missing")
    }

    @Test
    fun everySectionHasAtLeastOneStoreAndEveryEntryIsValid() {
        ConfigSection.entries.forEach { s ->
            assertTrue("section ${s.key} maps to no store", PersistedStoreRegistry.keysFor(s).isNotEmpty())
        }
        val dup = PersistedStoreRegistry.entries.groupingBy { it.store to it.key }.eachCount().filterValues { it > 1 }
        assertTrue("duplicate registry entries: $dup", dup.isEmpty())
    }
}
