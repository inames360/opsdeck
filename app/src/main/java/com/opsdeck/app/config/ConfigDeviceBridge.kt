package com.opsdeck.app.config

import android.content.Context
import androidx.core.content.edit
import android.content.SharedPreferences
import com.opsdeck.app.domain.HostStartupCommandPolicy
import com.opsdeck.app.model.AppContainer
import com.opsdeck.app.model.FleetDataRepository
import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.model.SecurityPreferences
import com.opsdeck.app.model.SshAdHocBookmarkStore
import com.opsdeck.app.model.SshSnippetStore
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.reflect.TypeToken

/**
 * The only place where the config engine touches device storage. One export + one apply per [ConfigSection].
 * Exports use EFFECTIVE values (what the app actually uses, including built-in defaults that were never saved),
 * so an export always captures 100% of the working configuration.
 */
class ConfigDeviceBridge internal constructor(context: Context) {
    private val appContext: Context = context.applicationContext ?: context
    private val prefs: SecurityPreferences = AppContainer.get(appContext).securityPreferences
    private val catalog: AppCatalogData get() = AppCatalog.current

    // ---------- stable ids ----------
    private val idType = object : TypeToken<Map<String, String>>() {}.type
    private fun ids(): MutableMap<String, String> =
        prefs.getConfigValue(KEY_IDS)?.let { raw -> runCatching { ConfigJson.compact.fromJson<Map<String, String>>(raw, idType) }.getOrNull() }
            .orEmpty().toMutableMap()

    private fun nodeUuid(ids: Map<String, String>, host: String) = ids["node:" + host.lowercase()] ?: StableIds.forNode(host)
    private fun bookmarkKey(user: String, host: String, port: Int) = "bookmark:" + "$user@$host:$port".lowercase()

    // ---------- export ----------
    fun exportSection(section: ConfigSection): Any {
        val ids = ids()
        return when (section) {
            ConfigSection.FLEET_NODES -> {
                val nodes = FleetDataRepository.loadSavedNodes(appContext)
                catalog.nodes.copy(
                    items = nodes.map { SectionMappers.nodeToItem(it, nodeUuid(ids, it.hostname), FleetDataRepository.isBuiltInNode(it.hostname)) }
                )
            }
            ConfigSection.FLEET_DNS -> DnsSectionData(
                domain = catalog.dnsDomain,
                zoneId = prefs.cloudflareZoneId,
                records = FleetDataRepository.loadSavedNodes(appContext).map(SectionMappers::nodeToDnsRecord)
            )
            ConfigSection.AI_GATEWAY -> catalog.aiGateway
            ConfigSection.PORT_FORWARD_PRESETS -> catalog.portForward
            ConfigSection.REGION_RULES -> catalog.regionRules
            ConfigSection.SSH_SETTINGS -> SshSettingsSectionData(
                routingMode = prefs.routingMode,
                idleTimeoutMinutes = prefs.sshIdleTimeoutMinutes,
                hasGlobalPrivateKey = prefs.sshPrivateKey.isNotBlank(),
                hasGlobalPassword = prefs.sshPassword.isNotEmpty()
            )
            ConfigSection.SSH_SNIPPETS -> {
                // Older builds could create two snippets with the same id; keep both by suffixing the duplicate
                val seen = HashSet<String>()
                val snippets = SshSnippetStore.loadCustom(appContext).map { sn ->
                    val id = generateSequence(1) { it + 1 }.map { n -> if (n == 1) sn.id else "${sn.id}_$n" }.first { seen.add(it) }
                    if (id == sn.id) sn else sn.copy(id = id)
                }
                SnippetsSectionData(snippets.map(SectionMappers::snippetToItem))
            }
            ConfigSection.SSH_BOOKMARKS -> BookmarksSectionData(
                items = SshAdHocBookmarkStore.decode(prefs.adHocSshBookmarksJson).map { t ->
                    SectionMappers.bookmarkToItem(t, ids[bookmarkKey(t.user, t.host, t.port)] ?: StableIds.forBookmark(t.user, t.host, t.port))
                }
            )
            ConfigSection.SSH_STARTUP_COMMANDS -> StartupCommandsSectionData(
                commands = HostStartupCommandPolicy.decode(prefs.hostStartupCommandsJson).toSortedMap()
            )
            ConfigSection.SSH_HOST_OVERRIDES -> SectionMappers.overridesToSection(prefs.loadHostSshOverrides()).first
            ConfigSection.SSH_KNOWN_HOSTS -> KnownHostsSectionData(prefs.strictHostKeyChecking, prefs.getKnownHostEntries())
            ConfigSection.VPN -> SectionMappers.vpnToSection(prefs.loadVpnSettings()).first
            ConfigSection.CLOUD_RE_IP -> SectionMappers.cloudToSection(
                prefs.loadCloudReIpSettings(), catalog.gcp.nodeHostnames, catalog.gcp.nodeRegions
            ).first
            ConfigSection.TAILSCALE -> SectionMappers.tailscaleToSection(prefs.loadTailscaleApiSettings()).first
            ConfigSection.SECURITY -> SecuritySectionData(prefs.isLockEnabled, prefs.autoLockTimeoutSeconds, prefs.lockScope.name)
            ConfigSection.SYNC -> SyncSectionData(
                prefs.periodicSyncEnabled, prefs.periodicSyncIntervalMinutes, prefs.periodicSyncWifiOnly, prefs.backgroundNotificationsEnabled
            )
            ConfigSection.UI -> UiSectionData(
                prefs.themeMode, prefs.liveRefreshSeconds, prefs.terminalFontSizeSp, prefs.showServerTools, prefs.keepServerChecks
            )
        }
    }

    fun vpnUris(): Map<String, String> =
        prefs.loadVpnSettings().profiles.filter { it.vlessUri.isNotBlank() }.associate { it.id to it.vlessUri }

    /** Credentials that are not set are left out, so a file never says "erase the key" to the device that reads it. */
    fun exportSecrets(): ConfigSecretsPayload {
        val pin = prefs.exportPinMaterial()
        val cloud = SectionMappers.cloudToSection(prefs.loadCloudReIpSettings(), emptyList(), emptyList()).second
        val ts = SectionMappers.tailscaleToSection(prefs.loadTailscaleApiSettings()).second
        return ConfigImportPlanner.withoutBlankSecrets(ConfigSecretsPayload(
            sshCredentials = SshCredentialSecret(prefs.sshPrivateKey, prefs.sshPassword, prefs.sshKeyPassphrase),
            hostOverrides = SectionMappers.overridesToSection(prefs.loadHostSshOverrides()).second,
            dns = DnsSecret(prefs.cloudflareApiToken),
            vpn = SectionMappers.vpnToSection(prefs.loadVpnSettings()).second,
            cloudReIp = cloud,
            tailscale = ts,
            security = pin?.let { SecuritySecret(it.first, it.second, it.third) }
        ))
    }

    // ---------- apply ----------
    data class ApplyNote(
        val section: ConfigSection,
        val count: Int,
        val messages: List<String> = emptyList(),
        val isIncomplete: Boolean = false
    )

    @Suppress("USELESS_ELVIS", "SENSELESS_COMPARISON")
    fun applySection(section: ConfigSection, data: JsonElement, secrets: ConfigSecretsPayload?): ApplyNote {
        val gson = ConfigJson.compact
        fun <T> decode(type: Class<T>): T = gson.fromJson(data, type) ?: throw ConfigFormatException("Section ${section.key} is empty")
        // Fields a file may legitimately omit (e.g. converted legacy backups): leave the device value untouched
        fun has(key: String): Boolean = data.isJsonObject && data.asJsonObject.has(key) && !data.asJsonObject.get(key).isJsonNull
        return when (section) {
            ConfigSection.FLEET_NODES -> {
                val d = decode(NodesSectionData::class.java)
                val current = FleetDataRepository.loadSavedNodes(appContext).associateBy { it.hostname.lowercase() }
                val items = (d.items ?: emptyList())
                    .filterNotNull()
                    .filter { !it.hostname.isNullOrBlank() }
                    .asReversed()
                    .distinctBy { it.hostname.trim().lowercase() }
                    .asReversed()
                val nodes = items.map { item ->
                    val dns = current[item.hostname.lowercase()]?.let(SectionMappers::nodeToDnsRecord)
                    SectionMappers.itemToNode(item, dns, existing = null)
                }
                prefs.customNodesJson = FleetDataRepository.gson.toJson(nodes)
                val builtIn = items.filter { it.builtIn }
                val builtInHosts = builtIn.map { it.hostname.lowercase() }.toSet()
                writeCatalogFleet(
                    CatalogFleet(
                        nodes = d.copy(items = builtIn),
                        dnsRecords = nodes.filter { it.hostname.lowercase() in builtInHosts }.map(SectionMappers::nodeToDnsRecord)
                    )
                )
                val idMap = ids()
                items.forEach { item ->
                    val key = "node:" + item.hostname.lowercase()
                    if (!item.uuid.isNullOrBlank() && item.uuid != StableIds.forNode(item.hostname)) idMap[key] = item.uuid else idMap.remove(key)
                }
                putConfig(KEY_IDS, gson.toJson(idMap))
                ApplyNote(section, items.size)
            }
            ConfigSection.FLEET_DNS -> {
                val d = decode(DnsSectionData::class.java)
                if (has("zoneId")) prefs.cloudflareZoneId = d.zoneId ?: ""
                if (has("domain")) putConfig(AppCatalog.KEY_DNS_DOMAIN, d.domain ?: "")
                secrets?.dns?.cloudflareApiToken?.takeIf { it.isNotBlank() }?.let { prefs.cloudflareApiToken = it }
                val byHost = (d.records ?: emptyList()).filterNotNull().filter { !it.hostname.isNullOrBlank() }.associateBy { it.hostname.lowercase() }
                val nodes = FleetDataRepository.loadSavedNodes(appContext).map { n ->
                    val clean = SectionMappers.itemToNode(SectionMappers.nodeToItem(n, "", false), SectionMappers.nodeToDnsRecord(n), null)
                    byHost[n.hostname.lowercase()]?.let { r -> SectionMappers.itemToNode(SectionMappers.nodeToItem(n, "", false), r, null) } ?: clean
                }
                prefs.customNodesJson = FleetDataRepository.gson.toJson(nodes)
                val fleet = readCatalogFleet()
                val builtInHosts = fleet.nodes.items.map { it.hostname.lowercase() }.toSet()
                writeCatalogFleet(fleet.copy(dnsRecords = nodes.filter { it.hostname.lowercase() in builtInHosts }.map(SectionMappers::nodeToDnsRecord)))
                ApplyNote(section, byHost.size)
            }
            ConfigSection.AI_GATEWAY -> {
                putConfig(AppCatalog.KEY_AI_GATEWAY, gson.toJson(decode(AiGatewaySectionData::class.java)))
                ApplyNote(section, 1)
            }
            ConfigSection.PORT_FORWARD_PRESETS -> {
                val d = decode(PortForwardSectionData::class.java)
                putConfig(AppCatalog.KEY_PORT_FORWARD, gson.toJson(d))
                ApplyNote(section, d.rules?.size ?: 0)
            }
            ConfigSection.REGION_RULES -> {
                putConfig(AppCatalog.KEY_REGION_RULES, gson.toJson(decode(RegionRulesSectionData::class.java)))
                ApplyNote(section, 1)
            }
            ConfigSection.SSH_SETTINGS -> {
                val d = decode(SshSettingsSectionData::class.java)
                prefs.routingMode = (d.routingMode ?: "dual").takeIf { it in setOf("dual", "public", "tailscale") } ?: "dual"
                prefs.sshIdleTimeoutMinutes = d.idleTimeoutMinutes
                val msgs = mutableListOf<String>()
                secrets?.sshCredentials?.let { c ->
                    if (!c.privateKey.isNullOrBlank() || !c.password.isNullOrEmpty()) {
                        // Reject an unusable key (corrupt, or encrypted without its passphrase) -> whole import rolls back
                        try {
                            com.opsdeck.app.model.SshCredentials(
                                c.privateKey ?: "", c.password ?: "", c.keyPassphrase ?: "", prefs.getKnownHostEntries()
                            ).createClient()
                        } catch (e: Exception) {
                            throw ConfigFormatException("The global SSH key in this file cannot be used: ${e.message ?: "invalid key"}", e)
                        }
                    }
                    // The passphrase belongs to its key, so the two move together
                    if (!c.privateKey.isNullOrBlank()) {
                        prefs.sshPrivateKey = c.privateKey
                        prefs.sshKeyPassphrase = c.keyPassphrase ?: ""
                    }
                    if (!c.password.isNullOrEmpty()) prefs.sshPassword = c.password
                    msgs += "Global SSH credentials updated"
                }
                ApplyNote(section, 1, msgs)
            }
            ConfigSection.SSH_SNIPPETS -> {
                val d = decode(SnippetsSectionData::class.java)
                val snippets = (d.items ?: emptyList())
                    .filterNotNull()
                    .map(SectionMappers::itemToSnippet)
                    .filter { it.id.isNotBlank() }
                    .asReversed()
                    .distinctBy { it.id.trim().lowercase() }
                    .asReversed()
                snippetPrefs().edit { putString(SNIPPETS_KEY, SNIPPET_GSON.toJson(snippets.filter { it.name.isNotBlank() && it.command.isNotBlank() })) }
                ApplyNote(section, snippets.size)
            }
            ConfigSection.SSH_BOOKMARKS -> {
                val d = decode(BookmarksSectionData::class.java)
                val rawBookmarks = (d.items ?: emptyList()).filterNotNull()
                val targets = rawBookmarks
                    .map(SectionMappers::itemToBookmark)
                    .filter { it.host.isNotBlank() && it.user.isNotBlank() }
                    .asReversed()
                    .distinctBy { "${it.user.trim().lowercase()}@${it.host.trim().lowercase()}:${it.port}" }
                    .asReversed()
                prefs.adHocSshBookmarksJson = SshAdHocBookmarkStore.encode(targets)
                val idMap = ids()
                rawBookmarks.forEach { b ->
                    val key = bookmarkKey(b.user ?: "", b.host ?: "", b.port)
                    if (!b.uuid.isNullOrBlank() && b.uuid != StableIds.forBookmark(b.user ?: "", b.host ?: "", b.port)) idMap[key] = b.uuid else idMap.remove(key)
                }
                putConfig(KEY_IDS, gson.toJson(idMap))
                val msgs = if (targets.size > SshAdHocBookmarkStore.MAX_BOOKMARKS) {
                    listOf("Only the first ${SshAdHocBookmarkStore.MAX_BOOKMARKS} bookmarks are kept")
                } else emptyList()
                ApplyNote(section, targets.size, msgs)
            }
            ConfigSection.SSH_STARTUP_COMMANDS -> {
                val d = decode(StartupCommandsSectionData::class.java)
                val cmds = (d.commands ?: emptyMap()).mapKeys { it.key.trim().lowercase() }.filter { it.key.isNotEmpty() && !it.value.isNullOrBlank() }
                prefs.hostStartupCommandsJson = HostStartupCommandPolicy.encode(cmds)
                ApplyNote(section, cmds.size)
            }
            ConfigSection.SSH_HOST_OVERRIDES -> {
                val d = decode(HostOverridesSectionData::class.java)
                val existing = prefs.loadHostSshOverrides()
                check(!prefs.areHostSshOverridesUnreadable()) { "Secure storage is busy, so the saved SSH logins cannot be read. Try again." }
                val merged = SectionMappers.sectionToOverrides(d, secrets?.hostOverrides, existing)
                prefs.clearHostSshOverrides()
                merged.forEach { (host, o) -> prefs.saveHostSshOverride(host, o) }
                ApplyNote(section, merged.size)
            }
            ConfigSection.SSH_KNOWN_HOSTS -> {
                val d = decode(KnownHostsSectionData::class.java)
                prefs.strictHostKeyChecking = d.strictHostKeyChecking
                val entries = (d.entries ?: emptyList()).filterNotNull().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }.distinct()
                prefs.knownHostsJson = FleetDataRepository.gson.toJson(entries)
                ApplyNote(section, entries.size)
            }
            ConfigSection.VPN -> {
                val d = decode(VpnSectionData::class.java)
                val res = SectionMappers.sectionToVpn(d, secrets?.vpn, prefs.loadVpnSettings()) { prefs.sanitizeDecodedVpnSettings(it) }
                // The profile list is now explicitly managed: stop the one-time built-in preset backfill from re-adding entries
                prefs.rawPrefs().edit { putBoolean(VPN_PRESETS_SEEDED_KEY, true) }
                prefs.saveVpnSettings(prefs.sanitizeDecodedVpnSettings(res.settings, overrideProfiles = res.settings.profiles))
                val msgs = res.skippedProfileNames.takeIf { it.isNotEmpty() }?.let { names ->
                    listOf(
                        "${names.size} VPN server(s) skipped (${names.take(3).joinToString()}): " +
                            "the file has no link for them. Export again with VPN servers and passwords included"
                    )
                }.orEmpty()
                ApplyNote(section, res.settings.profiles.size, msgs, isIncomplete = msgs.isNotEmpty())
            }
            ConfigSection.CLOUD_RE_IP -> {
                val d = decode(CloudReIpConfigData::class.java)
                prefs.saveCloudReIpSettings(SectionMappers.sectionToCloud(d, secrets?.cloudReIp, prefs.loadCloudReIpSettings()))
                val g = d.gcp ?: GcpItem()
                val gcpObj = data.asJsonObject.getAsJsonObject("gcp")
                if (gcpObj != null && (gcpObj.has("nodeHostnames") || gcpObj.has("nodeRegions"))) {
                    putConfig(AppCatalog.KEY_GCP, gson.toJson(GcpNodeMapping(g.nodeHostnames ?: emptyList(), g.nodeRegions ?: emptyList())))
                }
                ApplyNote(section, d.ociAccounts?.size ?: 0)
            }
            ConfigSection.TAILSCALE -> {
                val d = decode(TailscaleSectionData::class.java)
                prefs.saveTailscaleApiSettings(SectionMappers.sectionToTailscale(d, secrets?.tailscale, prefs.loadTailscaleApiSettings()))
                ApplyNote(section, 1)
            }
            ConfigSection.SECURITY -> {
                val d = decode(SecuritySectionData::class.java)
                prefs.isLockEnabled = d.lockEnabled
                prefs.autoLockTimeoutSeconds = d.autoLockTimeoutSeconds
                com.opsdeck.app.model.LockScope.entries.find { it.name == d.lockScope }?.let { prefs.lockScope = it }
                val msgs = mutableListOf<String>()
                secrets?.security?.let { s ->
                    if (isValidPinMaterial(s.pinHash, s.pinSalt, s.pinLength)) {
                        val editor = prefs.rawPrefs().edit()
                        prefs.importPinMaterial(editor, s.pinHash, s.pinSalt, s.pinLength)
                        editor.apply()
                        // Without this the default PIN would open the app when the hash cannot be read at the next start
                        prefs.nonSecretStore.customPinSet = true
                        msgs += "App PIN restored"
                    } else if (!s.pinHash.isNullOrBlank() || !s.pinSalt.isNullOrBlank()) {
                        msgs += "Skipped malformed PIN material in secrets"
                    }
                }
                ApplyNote(section, 1, msgs)
            }
            ConfigSection.SYNC -> {
                val d = decode(SyncSectionData::class.java)
                prefs.periodicSyncEnabled = d.periodicSyncEnabled
                prefs.periodicSyncIntervalMinutes = d.intervalMinutes
                prefs.periodicSyncWifiOnly = d.wifiOnly
                prefs.backgroundNotificationsEnabled = d.backgroundNotificationsEnabled
                ApplyNote(section, 1)
            }
            ConfigSection.UI -> {
                val d = decode(UiSectionData::class.java)
                prefs.themeMode = (d.themeMode ?: "SYSTEM").uppercase().takeIf { it in setOf("SYSTEM", "LIGHT", "DARK") } ?: "SYSTEM"
                prefs.liveRefreshSeconds = d.liveRefreshSeconds
                prefs.terminalFontSizeSp = d.terminalFontSizeSp
                d.showServerTools?.let { prefs.showServerTools = it }
                d.keepServerChecks?.let { prefs.keepServerChecks = it }
                ApplyNote(section, 1)
            }
        }
    }

    // ---------- passthrough (forward compat) ----------
    fun readPassthrough(): JsonObject =
        prefs.getConfigValue(KEY_PASSTHROUGH)?.let { runCatching { ConfigJson.compact.fromJson(it, JsonObject::class.java) }.getOrNull() }
            ?: JsonObject()

    fun writePassthrough(obj: JsonObject) = putConfig(KEY_PASSTHROUGH, ConfigJson.compact.toJson(obj))

    // ---------- snapshot / rollback ----------
    class Snapshot internal constructor(
        val secure: Map<String, Any?>,
        val snippets: Map<String, Any?>,
        val nonSecret: Map<String, Any?>,
        /** Stored, but not readable at the moment of the snapshot. */
        val unreadable: Set<String> = emptySet()
    )

    fun snapshot(): Snapshot {
        val secure = HashMap(prefs.rawPrefs().all)
        return Snapshot(
            secure,
            HashMap(snippetPrefs().all),
            prefs.nonSecretStore.snapshot(),
            (prefs.rawPrefs() as? com.opsdeck.app.model.KeystoreEncryptedPrefs)?.unreadableKeys().orEmpty()
        )
    }

    fun restore(s: Snapshot) {
        restoreInto(prefs.rawPrefs(), s.secure, s.unreadable)
        restoreInto(snippetPrefs(), s.snippets)
        prefs.nonSecretStore.restore(s.nonSecret)
        prefs.invalidateCaches()
    }

    /** Forces every pending write of all config stores to disk synchronously. Returns false on I/O failure. */
    fun flush(marker: String): Boolean {
        val a = prefs.rawPrefs().edit().putString(KEY_LAST_IMPORT, marker).commit()
        val b = snippetPrefs().edit().commit()
        val c = prefs.nonSecretStore.flushSync()
        return a && b && c
    }

    private fun restoreInto(target: SharedPreferences, values: Map<String, Any?>, unreadable: Set<String> = emptySet()) {
        // Not clear(): an entry the Keystore cannot read now is in neither map, and must stay
        val e = target.edit()
        (target.all.keys - values.keys - unreadable).forEach { e.remove(it) }
        values.forEach { (k, v) ->
            when (v) {
                is String -> e.putString(k, v)
                is Int -> e.putInt(k, v)
                is Long -> e.putLong(k, v)
                is Float -> e.putFloat(k, v)
                is Boolean -> e.putBoolean(k, v)
                is Set<*> -> e.putStringSet(k, v.filterIsInstance<String>().toSet())
            }
        }
        e.commit()
    }

    private fun snippetPrefs(): SharedPreferences = appContext.getSharedPreferences(SshSnippetStore.PREFS_NAME, Context.MODE_PRIVATE)

    private fun putConfig(key: String, value: String) {
        prefs.rawPrefs().edit { putString(key, value) }
    }

    private fun readCatalogFleet(): CatalogFleet =
        prefs.getConfigValue(AppCatalog.KEY_FLEET)?.let { runCatching { ConfigJson.compact.fromJson(it, CatalogFleet::class.java) }.getOrNull() }
            ?: CatalogFleet(catalog.nodes, catalog.baseDns.values.toList())

    private fun writeCatalogFleet(f: CatalogFleet) = putConfig(AppCatalog.KEY_FLEET, ConfigJson.compact.toJson(f))

    /** Exposed for the coverage test: every node exported must come back identical after import. */
    internal fun effectiveNodes(): List<FleetNode> = FleetDataRepository.loadSavedNodes(appContext)

    companion object {
        const val KEY_IDS = "config_ids_json"
        const val KEY_PASSTHROUGH = "config_passthrough_json"
        const val KEY_LAST_IMPORT = "config_last_import"
        const val KEY_SEED_VERSION = "config_seed_applied"
        const val KEY_USER_IMPORT_DONE = "config_user_import_done"
        const val KEY_IMPORT_BANNER_DISMISSED = "config_import_banner_dismissed"
        const val VPN_PRESETS_SEEDED_KEY = "vpn_builtin_9_seeded"
        private val SNIPPETS_KEY get() = SshSnippetStore.KEY_CUSTOM_SNIPPETS
        private val SNIPPET_GSON = com.opsdeck.app.model.JsonCodecs.default

        /** Validates PBKDF2-HMAC-SHA256 PIN material (32-byte hash, 16-byte salt, 4..8 digits) so malformed backups cannot lock out the app. */
        internal fun isValidPinMaterial(pinHash: String?, pinSalt: String?, pinLength: Int): Boolean {
            if (pinHash.isNullOrBlank() || pinSalt.isNullOrBlank() || pinLength !in 4..8) return false
            val hashBytes = runCatching { com.opsdeck.app.model.Base64Compat.decode(pinHash) }.getOrNull() ?: return false
            val saltBytes = runCatching { com.opsdeck.app.model.Base64Compat.decode(pinSalt) }.getOrNull() ?: return false
            return hashBytes.size == 32 && saltBytes.size == 16
        }
    }
}
