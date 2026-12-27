package com.opsdeck.app.config

import android.content.Context
import androidx.core.content.edit
import com.opsdeck.app.model.AppContainer
import com.opsdeck.app.model.SafeLog

/**
 * Optional first-launch data. A build flavor MAY ship `assets/seed-config.json` (an `opsdeck-config` document); the
 * public build ships none and starts empty ([Outcome.NoSeedBundled]). When a seed is bundled, the first launch of a
 * FRESH install imports it through the normal [ConfigImporter] (REPLACE on every section).
 *
 * An existing install (any saved configuration) is never overwritten: it is only marked as seeded.
 */
object BuiltInSeed {
    const val ASSET_NAME = "seed-config.json"

    sealed class Outcome {
        data class Applied(val summary: ImportSummary) : Outcome()
        object AlreadySeeded : Outcome()
        object ExistingInstallKept : Outcome()
        object NoSeedBundled : Outcome()
        data class Failed(val error: Throwable) : Outcome()
    }

    /** Keys whose presence means the user already has a configuration on this device. */
    private val USER_DATA_KEYS = listOf(
        "custom_nodes_json", "xray_vpn_settings_json", "ssh_private_key", "ssh_password", "cloud_reip_settings_json",
        "tailscale_api_settings_json", "host_ssh_overrides_json", "ssh_known_hosts_json", "ad_hoc_ssh_bookmarks_json",
        "cloudflare_api_token", "user_pin_hash_v2", "app_version_current", ConfigDeviceBridge.KEY_LAST_IMPORT
    )

    fun isBundled(context: Context): Boolean = readSeed(context) != null

    /** Set once the asset was found missing: the public build ships no seed, so look only once per process. */
    @Volatile
    private var seedAssetAbsent = false

    /** Asset open attempts that found no seed (test visibility: must stay at most 1 per process). */
    internal val missingSeedLookups = java.util.concurrent.atomic.AtomicInteger(0)

    fun readSeed(context: Context): String? {
        if (seedAssetAbsent) return null
        return try {
            context.assets.open(ASSET_NAME).bufferedReader(Charsets.UTF_8).use { it.readText() }
        } catch (e: java.io.IOException) {
            // FileNotFoundException in the public build; an unreadable bundled asset won't heal within this process
            missingSeedLookups.incrementAndGet()
            seedAssetAbsent = true
            null
        }
    }

    /** Seed text for code without a Context: the attached app context, or the JVM-test fixture file. */
    private fun readSeedAnywhere(): String? =
        // JVM unit tests: the test fixture (never set on a device)
        System.getProperty(AppCatalog.TEST_CATALOG_PROPERTY)?.let { path -> runCatching { java.io.File(path).readText() }.getOrNull() }
            ?: AppCatalog.appContextOrNull()?.let { readSeed(it) }

    @Volatile
    private var cachedParsed: Pair<ImportPlan, Unit>? = null

    /** Test hook: forget the parsed seed so the next access re-reads it. */
    internal fun resetForTests() {
        cachedParsed = null
        seedAssetAbsent = false
        missingSeedLookups.set(0)
    }

    private fun seedPlan(): ImportPlan? = cachedParsed?.first ?: runCatching {
        ConfigImporter.prepare(readSeedAnywhere() ?: return null, password = null, source = ImportSource.BUILT_IN_SEED)
    }.getOrNull()?.also { cachedParsed = it to Unit }

    /** VPN profiles bundled in this build's seed, with their URIs (empty when the seed has none). */
    fun vpnProfiles(): List<com.opsdeck.app.vpn.VpnProfile> {
        val plan = seedPlan() ?: return emptyList()
        val data = plan.sectionData[ConfigSection.VPN] ?: return emptyList()
        val section = runCatching { ConfigJson.compact.fromJson(data, VpnSectionData::class.java) }.getOrNull() ?: return emptyList()
        return SectionMappers.sectionToVpn(section, plan.secrets?.vpn, com.opsdeck.app.vpn.VpnSettings()).settings.profiles
    }

    /** OCI account bundled in this build's seed for [regionKey] (incl. its key), or null. */
    fun ociAccount(regionKey: String): com.opsdeck.app.model.OciRegionAccount? {
        val plan = seedPlan() ?: return null
        val data = plan.sectionData[ConfigSection.CLOUD_RE_IP]
            ?.let { runCatching { ConfigJson.compact.fromJson(it, CloudReIpConfigData::class.java) }.getOrNull() } ?: return null
        return SectionMappers.sectionToCloud(data, plan.secrets?.cloudReIp, com.opsdeck.app.model.CloudReIpSettings())
            .ociAccounts[regionKey.trim().lowercase()]
    }

    data class DefaultCredentials(val sshPrivateKey: String, val sshPassword: String, val cloudflareToken: String, val cloudflareZoneId: String) {
        val hasAny: Boolean get() = sshPrivateKey.isNotBlank() || sshPassword.isNotEmpty() || cloudflareToken.isNotBlank()
    }

    /** Credentials bundled in this build's seed (blank when no seed is bundled). */
    fun defaultCredentials(): DefaultCredentials {
        val plan = seedPlan() ?: return DefaultCredentials("", "", "", "")
        val zone = plan.sectionData[ConfigSection.FLEET_DNS]
            ?.let { runCatching { ConfigJson.compact.fromJson(it, DnsSectionData::class.java) }.getOrNull() }?.zoneId.orEmpty()
        val s = plan.secrets
        return DefaultCredentials(
            sshPrivateKey = s?.sshCredentials?.privateKey.orEmpty(),
            sshPassword = s?.sshCredentials?.password.orEmpty(),
            cloudflareToken = s?.dns?.cloudflareApiToken.orEmpty(),
            cloudflareZoneId = zone
        )
    }

    /** Nothing was ever set up here. */
    fun isFreshInstall(context: Context): Boolean {
        val prefs = AppContainer.get(context).securityPreferences
        val raw = prefs.rawPrefs()
        return prefs.getConfigValue(ConfigDeviceBridge.KEY_SEED_VERSION) == null &&
            USER_DATA_KEYS.none { raw.contains(it) || prefs.nonSecretStore.contains(it) }
    }

    /** Call once at app start, before any screen reads data. Fast no-op after the first launch. */
    @Synchronized
    fun ensureApplied(context: Context): Outcome {
        val appCtx = context.applicationContext ?: context
        val prefs = AppContainer.get(appCtx).securityPreferences
        if (prefs.getConfigValue(ConfigDeviceBridge.KEY_SEED_VERSION) != null) return Outcome.AlreadySeeded
        val raw0 = prefs.rawPrefs()
        if (USER_DATA_KEYS.any { raw0.contains(it) || prefs.nonSecretStore.contains(it) }) {
            // Never overwrite an existing installation with seed data
            raw0.edit { putString(ConfigDeviceBridge.KEY_SEED_VERSION, "existing-install") }
            AppCatalog.reload(appCtx)
            return Outcome.ExistingInstallKept
        }
        val raw = readSeed(appCtx) ?: return Outcome.NoSeedBundled
        return applySeed(appCtx, raw)
    }

    /** "Reset to built-in data": replaces every section with the bundled seed. */
    fun resetToBuiltIn(context: Context): Outcome {
        val appCtx = context.applicationContext ?: context
        val raw = readSeed(appCtx) ?: return Outcome.NoSeedBundled
        return applySeed(appCtx, raw)
    }

    private fun applySeed(context: Context, raw: String): Outcome = try {
        val plan = ConfigImporter.prepare(raw, password = null, source = ImportSource.BUILT_IN_SEED)
        val summary = ConfigImporter.apply(context, plan, plan.availableSections.associateWith { ImportMode.REPLACE })
        AppContainer.get(context).securityPreferences.rawPrefs().edit {
            putString(ConfigDeviceBridge.KEY_SEED_VERSION, plan.envelope.checksum.ifBlank { "seeded" })
        }
        Outcome.Applied(summary)
    } catch (t: Throwable) {
        SafeLog.e("BuiltInSeed", "seed import failed", t)
        Outcome.Failed(t)
    }
}
