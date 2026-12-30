package com.opsdeck.app.config

import com.opsdeck.app.model.AppSettings
import com.opsdeck.app.model.PinState
import android.content.Context
import com.opsdeck.app.model.SecurityPreferences
import com.opsdeck.app.model.LockScope
import com.opsdeck.app.model.AppMode
import com.opsdeck.app.model.AppContainer
import com.opsdeck.app.model.NodeData
import com.opsdeck.app.model.SafeLog
import com.google.gson.JsonElement
import com.google.gson.JsonObject

enum class ImportMode { MERGE, REPLACE, SKIP }

enum class ImportSource { CONFIG_FILE, BUILT_IN_SEED }

/** A validated, migrated, decrypted import. Holds no reference to device state. */
class ImportPlan internal constructor(
    val source: ImportSource,
    val envelope: ConfigEnvelope,
    /** Decrypted secrets; null when the file has none or the user chose to import without them. */
    val secrets: ConfigSecretsPayload?,
    val hadSecretsBlock: Boolean,
    val warnings: List<String>,
    val migrations: List<String>,
    /** Known sections present in the file, with their validated `data`. */
    val sectionData: Map<ConfigSection, JsonElement>
) {
    val availableSections: List<ConfigSection> get() = ConfigSection.entries.filter { it in sectionData }

    fun defaultModes(): Map<ConfigSection, ImportMode> {
        val mode = ImportMode.MERGE
        return availableSections.associateWith { mode }
    }
}

data class SectionPreview(
    val section: ConfigSection,
    val mode: ImportMode,
    val added: List<String>,
    val removed: List<String>,
    val changed: List<String>,
    val unchangedCount: Int,
    val changedFields: List<String>,
    val updatesSecrets: Boolean,
    /** VPN servers that cannot be imported because neither the file nor this device has their link. */
    val skippedServers: List<String> = emptyList(),
    val warnings: List<String> = emptyList()
) {
    val hasChanges: Boolean get() = added.isNotEmpty() || removed.isNotEmpty() || changed.isNotEmpty() || changedFields.isNotEmpty() || updatesSecrets
}

data class ImportPreview(val sections: List<SectionPreview>, val warnings: List<String>)

data class ImportSummary(
    val applied: List<ConfigDeviceBridge.ApplyNote>,
    val skipped: List<ConfigSection>,
    val messages: List<String>,
    val sourceAppVersion: String
) {
    /** Something from the file did not make it to the device. */
    val isIncomplete: Boolean get() = applied.any { it.isIncomplete }

    fun describe(): String = buildString {
        append("Imported ${applied.size} section(s)")
        if (applied.isNotEmpty()) append(": " + applied.joinToString { "${it.section.title} (${it.count})" })
        if (messages.isNotEmpty()) append(". " + messages.joinToString(". "))
    }
}

class ImportFailedException(message: String, cause: Throwable?) : RuntimeException(message, cause)

class PasswordRequiredException :
    IllegalArgumentException("This file has encrypted secrets: enter the export password")

/**
 * Validate -> dry-run preview -> per-section Merge / Replace / Skip -> atomic apply with rollback -> summary.
 * Malformed input fails in [prepare] and never reaches the device.
 */
object ConfigImporter {

    private val applyLock = Any()

    /** Test hook: called after each applied section; throwing simulates a mid-import failure. */
    @Volatile
    internal var afterSectionHookForTests: ((ConfigSection) -> Unit)? = null

    /**
     * @param password export password (encrypted secrets); null = not provided.
     * @param importWithoutSecrets proceed when the file has encrypted secrets but no password is given.
     */
    fun prepare(
        raw: String,
        password: String?,
        importWithoutSecrets: Boolean = false,
        source: ImportSource = ImportSource.CONFIG_FILE,
        verifyChecksum: Boolean = true
    ): ImportPlan {
        val text = ConfigParser.stripBom(raw)
        if (text.length > ConfigFormat.MAX_FILE_BYTES || ConfigParser.utf8ByteLength(text) > ConfigFormat.MAX_FILE_BYTES) {
            throw ConfigFormatException("File is too large")
        }
        if (!ConfigParser.looksLikeConfig(text)) throw ConfigFormatException("Unrecognized file: expected an OpsDeck config (.json)")

        val parsed = ConfigParser.parse(text, verifyChecksum = verifyChecksum)
        val env = parsed.envelope
        val warnings = parsed.warnings.toMutableList()
        var secrets: ConfigSecretsPayload? = null
        val block = env.secrets
        if (block != null) {
            if (env.hasPlaintextSecrets && source != ImportSource.BUILT_IN_SEED) {
                warnings += "This file contains UNENCRYPTED credentials. Delete it after importing."
            }
            secrets = when {
                env.hasPlaintextSecrets -> SecretsCodec.decode(block, null, env.checksum.ifBlank { env.computeChecksum() })
                !password.isNullOrEmpty() -> SecretsCodec.decode(block, password, env.checksum)
                importWithoutSecrets -> {
                    warnings += "Encrypted credentials were not imported (no password given); existing credentials are kept."
                    null
                }
                else -> throw PasswordRequiredException()
            }
        }
        val migrated = ConfigMigrations.migrate(env)
        migrated.warnings.forEach { if (it !in warnings) warnings += it }
        return buildPlan(source, migrated.envelope, secrets, block != null, warnings, migrated.applied)
    }

    private fun buildPlan(
        source: ImportSource,
        env: ConfigEnvelope,
        secrets: ConfigSecretsPayload?,
        hadSecrets: Boolean,
        warnings: MutableList<String>,
        migrations: List<String>
    ): ImportPlan {
        val data = LinkedHashMap<ConfigSection, JsonElement>()
        ConfigSection.entries.forEach { section ->
            val d = env.sectionData(section.key) ?: return@forEach
            if (!d.isJsonObject) throw ConfigFormatException("Section '${section.key}' data must be an object")
            validateSection(section, d.asJsonObject)
            data[section] = d
        }
        if (data.isEmpty()) warnings += "The file contains no section this app can import."
        return ImportPlan(source, env, secrets?.let(ConfigImportPlanner::withoutBlankSecrets), hadSecrets, warnings, migrations, data)
    }

    /** Typed decoding + semantic checks. Throws [ConfigFormatException] naming the section. */
    @Suppress("USELESS_ELVIS", "SENSELESS_COMPARISON")
    internal fun validateSection(section: ConfigSection, data: JsonObject) {
        val type = ConfigResidue.dataClassFor(section)
        val decoded: Any = try {
            if (type == null) AppSettings.findMistake(section, data)?.let { throw ConfigFormatException("Section '${section.key}': $it") }
            (if (type == null) data else ConfigJson.compact.fromJson(data, type))
                ?: throw ConfigFormatException("Section '${section.key}' is empty")
        } catch (e: ConfigFormatException) {
            throw e
        } catch (e: Exception) {
            throw ConfigFormatException("Section '${section.key}' has invalid data: ${e.message?.take(160)}", e)
        }
        fun fail(msg: String): Nothing = throw ConfigFormatException("Section '${section.key}': $msg")
        fun checkPort(p: Int, what: String) { if (p !in 1..65535) fail("$what port $p is out of range") }
        fun <T> checkUnique(items: List<T>, what: String, key: (T) -> String?) {
            val keys = items.mapNotNull { key(it)?.trim()?.lowercase()?.takeIf { k -> k.isNotEmpty() } }
            val dup = keys.groupingBy { it }.eachCount().filterValues { it > 1 }.keys.firstOrNull()
            if (dup != null) fail("duplicate $what '$dup'")
        }
        when (decoded) {
            is NodesSectionData -> {
                val items = (decoded.items ?: emptyList()).filterNotNull()
                items.forEach {
                    val host = it.hostname.orEmpty()
                    if (host.isBlank()) fail("a node has no hostname")
                    if (host.any { ch -> ch == '\u0000' || ch.isISOControl() }) fail("node hostname contains control characters")
                    checkPort(it.sshPort, "SSH")
                }
                checkUnique(items, "hostname") { it.hostname }
                checkUnique(items, "uuid") { it.uuid }
            }
            is SnippetsSectionData -> {
                val items = (decoded.items ?: emptyList()).filterNotNull()
                items.forEach { if (it.name.isNullOrBlank() || it.command.isNullOrBlank()) fail("a snippet needs a name and a command") }
                checkUnique(items, "snippet id") { (it.id ?: "").ifBlank { it.uuid } }
            }
            is BookmarksSectionData -> {
                (decoded.items ?: emptyList()).filterNotNull().forEach {
                    val h = it.host.orEmpty()
                    if (h.isBlank()) fail("a bookmark has no host")
                    if (h.any { ch -> ch == '\u0000' || ch.isISOControl() }) fail("bookmark host contains control characters")
                    checkPort(it.port, "bookmark")
                }
            }
            is VpnSectionData -> {
                val items = (decoded.profiles ?: emptyList()).filterNotNull()
                items.forEach { if ((it.id ?: "").isBlank() && (it.uuid ?: "").isBlank()) fail("a VPN profile has no id") }
                checkUnique(items, "VPN profile id") { (it.id ?: "").ifBlank { it.uuid } }
                // A value of the wrong type would otherwise drop every VPN setting in the file without a word
                decoded.settings?.entrySet()?.forEach { (name, value) ->
                    try {
                        val single = JsonObject().apply { add(name, value) }
                        ConfigJson.compact.fromJson(single, com.opsdeck.app.vpn.VpnSettings::class.java)
                    } catch (e: Exception) {
                        fail("VPN setting '$name' has an invalid value: ${(e.cause ?: e).message?.take(120)}")
                    }
                }
            }
            is PortForwardSectionData -> (decoded.rules ?: emptyList()).filterNotNull().forEach { checkPort(it.remotePort, "preset '${it.label}'") }
            is HostOverridesSectionData -> checkUnique((decoded.items ?: emptyList()).filterNotNull(), "host") { it.hostname }
            is CloudReIpConfigData -> checkUnique((decoded.ociAccounts ?: emptyList()).filterNotNull(), "OCI account key") { it.key }
            else -> Unit
        }
    }

    /** Dry run: computes what each selected section would become and diffs it against the device. No writes. */
    fun preview(context: Context, plan: ImportPlan, modes: Map<ConfigSection, ImportMode>): ImportPreview {
        val bridge = ConfigDeviceBridge(context)
        val vpnUris = if (ConfigSection.VPN in plan.sectionData) bridge.vpnUris() else emptyMap()
        val previews = plan.availableSections.map { section ->
            val mode = modes[section] ?: ImportMode.SKIP
            val current = ConfigExporter.sectionTree(bridge.exportSection(section))
            if (mode == ImportMode.SKIP) {
                SectionPreview(section, mode, emptyList(), emptyList(), emptyList(), 0, emptyList(), false)
            } else {
                val incoming = plan.sectionData.getValue(section)
                val outcome = ConfigImportPlanner.resolve(section, current, incoming, mode, plan.secrets, vpnUris)
                val isVpn = section == ConfigSection.VPN
                val skipped = if (isVpn) {
                    ConfigImportPlanner.removeServersWithoutLink(outcome.data, outcome.secrets, vpnUris, current)
                } else emptyList()
                val diff = diff(section, mode, current, outcome.data, secretsFor(section, plan.secrets) != null)
                diff.copy(
                    changedFields = if (isVpn) {
                        diff.changedFields - "settings" + ConfigImportPlanner.changedVpnSettings(current, outcome.data)
                    } else diff.changedFields,
                    skippedServers = skipped,
                    warnings = ConfigImportPlanner.protectionWarnings(section, current, outcome.data) +
                        ConfigImportPlanner.pinWarnings(section, outcome.secrets)
                )
            }
        }
        return ImportPreview(previews, plan.warnings + plan.migrations.map { "Migrated $it" })
    }

    /** Atomic apply. Either every selected section is written, or the device is restored to its prior state. */
    fun apply(context: Context, plan: ImportPlan, modes: Map<ConfigSection, ImportMode>): ImportSummary = synchronized(applyLock) {
        val appCtx = context.applicationContext ?: context
        val bridge = ConfigDeviceBridge(appCtx)
        val selected = plan.availableSections.filter { (modes[it] ?: ImportMode.SKIP) != ImportMode.SKIP }
        if (com.opsdeck.app.model.SecurityPreferences.isSecretWriteBlocked &&
            selected.any { it in CREDENTIAL_SECTIONS || secretsFor(it, plan.secrets) != null }
        ) {
            throw ImportFailedException(
                "Cannot import credentials while Android Keystore is unavailable — unlock the phone and try again in a minute, or skip the VPN and credential sections",
                null
            )
        }
        val vpnBefore = runCatching { AppContainer.get(appCtx).securityPreferences.loadVpnSettings() }.getOrNull()
        val lowPowerBefore = vpnBefore?.lowPowerBatteryMode
        val snapshot = bridge.snapshot()
        val wasLocked = AppContainer.get(appCtx).securityPreferences.isLockEnabled
        val notes = mutableListOf<ConfigDeviceBridge.ApplyNote>()
        var appliedNodes: JsonElement? = null
        try {
            selected.forEach { section ->
                val current = ConfigExporter.sectionTree(bridge.exportSection(section))
                val outcome = ConfigImportPlanner.resolve(
                    section, current, plan.sectionData.getValue(section), modes.getValue(section), plan.secrets,
                    if (section == ConfigSection.VPN) bridge.vpnUris() else emptyMap()
                )
                notes += bridge.applySection(section, outcome.data, outcome.secrets)
                if (section == ConfigSection.FLEET_NODES) appliedNodes = outcome.data
                // Catalog-backed sections are read back by later sections (e.g. DNS after nodes)
                AppCatalog.reload(appCtx)
                afterSectionHookForTests?.invoke(section)
            }
            storePassthrough(bridge, plan, selected, modes, appliedNodes)
            if (plan.source != ImportSource.BUILT_IN_SEED) {
                AppContainer.get(appCtx).securityPreferences.rawPrefs().edit()
                    .putString(ConfigDeviceBridge.KEY_USER_IMPORT_DONE, "true")
                    .apply()
            }
            if (!bridge.flush(ConfigEnvelope.utcNowIso())) throw IllegalStateException("Storage write failed")
        } catch (t: Throwable) {
            runCatching { bridge.restore(snapshot) }.onFailure { SafeLog.e("ConfigImport", "rollback failed", it) }
            AppCatalog.reload(appCtx)
            SafeLog.w("ConfigImport", "import rolled back", t)
            throw ImportFailedException("Import failed and was rolled back: ${t.message ?: t.javaClass.simpleName}", t)
        }
        NodeData.applyTheRest(appCtx, bridge.nodeChanges)
        val lockNote = settleAppMode(appCtx, plan, selected, wasLocked)
        postApply(appCtx, selected, lowPowerBefore)
        val needsReconnect = ConfigSection.VPN in selected &&
            AppContainer.get(appCtx).securityPreferences.loadVpnSettings() != vpnBefore &&
            VpnImportSignal.markChanged()
        ImportSummary(
            applied = notes,
            skipped = plan.availableSections - selected.toSet(),
            messages = notes.flatMap { it.messages } + plan.warnings + listOfNotNull(lockNote) +
                listOfNotNull("Reconnect the VPN to use the imported settings".takeIf { needsReconnect }),
            sourceAppVersion = plan.envelope.appVersion.ifBlank { "unknown" }
        )
    }

    private val SERVER_SECTIONS = setOf(
        ConfigSection.FLEET_NODES, ConfigSection.FLEET_DNS, ConfigSection.AI_GATEWAY, ConfigSection.SSH_SETTINGS, ConfigSection.SSH_BOOKMARKS,
        ConfigSection.SSH_HOST_OVERRIDES, ConfigSection.CLOUD_RE_IP, ConfigSection.TAILSCALE, ConfigSection.SYNC
    )

    /** What a file from before 1.1.0-rc.3 does not say: which tools to show and what its lock covers. Returns a note for the user. */
    private fun settleAppMode(context: Context, plan: ImportPlan, selected: List<ConfigSection>, wasLocked: Boolean): String? {
        fun says(section: ConfigSection, key: String) = section in selected && (plan.sectionData[section] as? JsonObject)?.has(key) == true
        val prefs = AppContainer.get(context).securityPreferences
        // Imported servers must not stay invisible
        if (selected.any { it in SERVER_SECTIONS } && !says(ConfigSection.UI, "showServerTools") && AppMode.managesServers(context, prefs)) {
            prefs.showServerTools = true
        }
        if (ConfigSection.SECURITY !in selected || wasLocked || !prefs.isLockEnabled) return null
        if (prefs.pinState == PinState.DEFAULT_PIN) {
            // Nobody chose a PIN here, so the user would stand in front of a lock without knowing the number
            prefs.isLockEnabled = false
            return "The app lock stays off: the file has no PIN. Turn it on in Settings > App lock"
        }
        // Its lock covered the whole app
        if (!says(ConfigSection.SECURITY, "lockScope")) prefs.lockScope = LockScope.APP
        return null
    }

    /** Writing one of these rewrites stored credentials, also when the file itself has none. */
    private val CREDENTIAL_SECTIONS =
        setOf(ConfigSection.VPN, ConfigSection.TAILSCALE, ConfigSection.CLOUD_RE_IP, ConfigSection.SSH_HOST_OVERRIDES)

    private fun JsonObject.objOrNull(key: String): JsonObject? =
        get(key)?.takeIf { it.isJsonObject }?.asJsonObject

    /** [appliedNodes] have the IDs that the next export gives them; what the file has is kept under those. */
    private fun storePassthrough(
        bridge: ConfigDeviceBridge,
        plan: ImportPlan,
        applied: List<ConfigSection>,
        modes: Map<ConfigSection, ImportMode>,
        appliedNodes: JsonElement?
    ) {
        val pt = bridge.readPassthrough()
        val residues = pt.objOrNull(ConfigExporter.PT_RESIDUE)?.deepCopy() ?: JsonObject()
        val wrappers = pt.objOrNull(ConfigExporter.PT_SECTION_WRAPPERS)?.deepCopy() ?: JsonObject()
        applied.forEach { section ->
            val data = appliedNodes.takeIf { section == ConfigSection.FLEET_NODES } ?: plan.sectionData.getValue(section)
            val incoming = ConfigResidue.extract(section, data)
            val merged = if (modes[section] == ImportMode.REPLACE) incoming else ConfigResidue.mergeResidue(residues.objOrNull(section.key), incoming)
            if (merged == null) residues.remove(section.key) else residues.add(section.key, merged)

            val rawWrapper = plan.envelope.sections.objOrNull(section.key)
            val futureVer = rawWrapper?.get(ConfigFormat.KEY_SECTION_VERSION)?.asIntOrNull()?.takeIf { it > section.version }
            val extraMeta = JsonObject().apply {
                rawWrapper?.entrySet()?.forEach { (wk, wv) ->
                    if (wk != ConfigFormat.KEY_SECTION_VERSION && wk != ConfigFormat.KEY_SECTION_DATA) {
                        add(wk, wv.deepCopy())
                    }
                }
            }
            if (futureVer == null && extraMeta.size() == 0) {
                if (modes[section] == ImportMode.REPLACE) wrappers.remove(section.key)
            } else {
                val base = if (modes[section] == ImportMode.REPLACE) JsonObject() else wrappers.objOrNull(section.key)?.deepCopy() ?: JsonObject()
                if (futureVer != null) {
                    val prevVer = base.get(ConfigFormat.KEY_SECTION_VERSION)?.asIntOrNull() ?: section.version
                    base.addProperty(ConfigFormat.KEY_SECTION_VERSION, maxOf(prevVer, futureVer))
                }
                extraMeta.entrySet().forEach { (wk, wv) -> base.add(wk, wv) }
                wrappers.add(section.key, base)
            }
        }
        val unknown = pt.objOrNull(ConfigExporter.PT_UNKNOWN_SECTIONS)?.deepCopy() ?: JsonObject()
        plan.envelope.sections.entrySet().forEach { (k, v) -> if (ConfigSection.fromKey(k) == null) unknown.add(k, v.deepCopy()) }
        val ext = pt.objOrNull(ConfigExporter.PT_EXTENSIONS)?.deepCopy() ?: JsonObject()
        plan.envelope.extensions.entrySet().forEach { (k, v) -> ext.add(k, v.deepCopy()) }
        val env = pt.objOrNull(ConfigExporter.PT_ENVELOPE)?.deepCopy() ?: JsonObject()
        plan.envelope.unknownEnvelopeFields.entrySet().forEach { (k, v) -> env.add(k, v.deepCopy()) }
        bridge.writePassthrough(JsonObject().apply {
            add(ConfigExporter.PT_RESIDUE, residues)
            if (wrappers.size() > 0) add(ConfigExporter.PT_SECTION_WRAPPERS, wrappers)
            add(ConfigExporter.PT_UNKNOWN_SECTIONS, unknown)
            add(ConfigExporter.PT_EXTENSIONS, ext)
            add(ConfigExporter.PT_ENVELOPE, env)
        })
    }

    /** Sections whose import changes who/where SSH logs in; only these tear down live SSH sessions. */
    internal val SSH_RESET_SECTIONS = setOf(
        ConfigSection.SSH_SETTINGS, ConfigSection.SSH_HOST_OVERRIDES, ConfigSection.SSH_KNOWN_HOSTS, ConfigSection.FLEET_NODES
    )

    private fun postApply(context: Context, sections: List<ConfigSection>, lowPowerBefore: Boolean?) {
        val container = AppContainer.get(context)
        val prefs = container.securityPreferences
        prefs.invalidateCaches()
        AppCatalog.reload(context)
        com.opsdeck.app.model.SshRuntimeContext.routingMode = prefs.routingMode
        container.ssh.sessions.setIdleTimeoutMinutes(prefs.sshIdleTimeoutMinutes)
        if (sections.any { it in SSH_RESET_SECTIONS }) {
            runCatching { container.ssh.loadIdentity() }.onFailure { SafeLog.w("ConfigImport", "reloadIdentity", it) }
            runCatching { container.ssh.disconnectAll("config_imported") }
        }
        if (ConfigSection.VPN in sections) {
            runCatching {
                com.opsdeck.app.vpn.OpsDeckVpnService.notifyAutoSwitchSettingsChanged()
                com.opsdeck.app.vpn.VpnQuickSettingsTileService.requestTileSync(context)
                com.opsdeck.app.vpn.VpnStatusWidgetProvider.requestWidgetUpdate(context)
                com.opsdeck.app.work.FleetWorkScheduler.scheduleAdBlockRefresh(context, prefs.loadVpnSettings().usesAdBlockLists())
            }.onFailure { SafeLog.w("ConfigImport", "vpnPostApply", it) }
        }
        // Low-power mode stretches the periodic fleet sync (15 -> 60 min): re-apply it when the import changed it
        val lowPowerChanged = lowPowerBefore != null &&
            runCatching { prefs.loadVpnSettings().lowPowerBatteryMode }.getOrNull()?.let { it != lowPowerBefore } == true
        if (sections.any { it == ConfigSection.SYNC || it == ConfigSection.UI || it == ConfigSection.FLEET_NODES }) {
            runCatching {
                com.opsdeck.app.work.FleetWorkScheduler.applyServerChecks(context)
            }.onFailure { SafeLog.w("ConfigImport", "reschedule", it) }
        } else if (lowPowerChanged && prefs.periodicSyncEnabled) {
            runCatching {
                com.opsdeck.app.work.FleetWorkScheduler.schedulePeriodicFleetSync(
                    context = context,
                    intervalMinutes = prefs.periodicSyncIntervalMinutes.toLong(),
                    requireUnmeteredWifi = prefs.periodicSyncWifiOnly,
                    replaceIfExists = true
                )
            }.onFailure { SafeLog.w("ConfigImport", "rescheduleLowPower", it) }
        }
    }

    private fun secretsFor(section: ConfigSection, s: ConfigSecretsPayload?): Any? = when (section) {
        ConfigSection.SSH_SETTINGS -> s?.sshCredentials
        ConfigSection.SSH_HOST_OVERRIDES -> s?.hostOverrides?.takeIf { it.isNotEmpty() }
        ConfigSection.FLEET_DNS -> s?.dns?.takeIf { it.cloudflareApiToken.isNotBlank() }
        ConfigSection.VPN -> s?.vpn?.takeIf { it.profileUris.isNotEmpty() }
        ConfigSection.CLOUD_RE_IP -> s?.cloudReIp
        ConfigSection.TAILSCALE -> s?.tailscale
        ConfigSection.SECURITY -> s?.security
        else -> null
    }

    // ---------- diff ----------
    private val LIST_KEYS = listOf("items", "records", "rules", "profiles", "ociAccounts", "entries")

    internal fun diff(section: ConfigSection, mode: ImportMode, current: JsonElement, final: JsonElement, secrets: Boolean): SectionPreview {
        val cur = current.takeIf { it.isJsonObject }?.asJsonObject ?: JsonObject()
        val fin = final.takeIf { it.isJsonObject }?.asJsonObject ?: JsonObject()
        val added = mutableListOf<String>()
        val removed = mutableListOf<String>()
        val changed = mutableListOf<String>()
        var unchanged = 0
        val fieldChanges = mutableListOf<String>()
        (cur.keySet() + fin.keySet()).forEach { key ->
            val a = cur.get(key)
            val b = fin.get(key)
            if (key in LIST_KEYS && (a == null || a.isJsonArray) && (b == null || b.isJsonArray)) {
                val before = a?.asJsonArray?.toList().orEmpty()
                val after = b?.asJsonArray?.toList().orEmpty()
                fun label(e: JsonElement): String = if (e.isJsonObject) itemLabel(e.asJsonObject) else e.asStringOrNull()?.take(60) ?: e.toString().take(60)
                val isNodes = section == ConfigSection.FLEET_NODES
                // The ID of a node is not a setting: the same server can have another one on another phone
                fun content(e: JsonElement): String =
                    CanonicalJson.write(if (isNodes && e.isJsonObject) e.asJsonObject.deepCopy().apply { remove("uuid") } else e)
                fun match(x: JsonElement, ys: List<JsonElement>): JsonElement? =
                    if (isNodes) {
                        textOf(x, "uuid")?.let { id -> ys.firstOrNull { textOf(it, "uuid").equals(id, ignoreCase = true) } }
                            ?: textOf(x, "hostname")?.let { name -> ys.firstOrNull { textOf(it, "hostname").equals(name, ignoreCase = true) } }
                    } else if (x.isJsonObject) {
                        val ids = ConfigJsonMerge.identities(x.asJsonObject)
                        ys.firstOrNull { y -> y.isJsonObject && ConfigJsonMerge.identities(y.asJsonObject).any { it in ids } }
                    } else ys.firstOrNull { it == x }
                after.forEach { x ->
                    val m = match(x, before)
                    when {
                        m == null -> added += label(x)
                        content(m) == content(x) -> unchanged++
                        else -> changed += label(x)
                    }
                }
                before.forEach { x -> if (match(x, after) == null) removed += label(x) }
            } else if (CanonicalJson.write(a) != CanonicalJson.write(b)) {
                fieldChanges += key
            }
        }
        return SectionPreview(section, mode, added, removed, changed, unchanged, fieldChanges, secrets)
    }

    private fun textOf(item: JsonElement, key: String): String? = (item as? JsonObject)?.get(key)?.asStringOrNull()?.trim()?.takeIf { it.isNotEmpty() }

    private fun itemLabel(o: JsonObject): String {
        listOf("hostname", "name", "label", "key", "code").forEach { k -> o.get(k)?.asStringOrNull()?.takeIf { it.isNotBlank() }?.let { return it } }
        val host = o.get("host")?.asStringOrNull()
        if (!host.isNullOrBlank()) return "${o.get("user")?.asStringOrNull().orEmpty()}@$host"
        return o.get("id")?.asStringOrNull() ?: o.get("uuid")?.asStringOrNull() ?: "item"
    }
}
