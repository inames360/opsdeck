package com.opsdeck.app.config

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import java.util.UUID

/**
 * Stable identities for list items. Items are matched by `uuid` (never by list position).
 * New items get a deterministic name-based UUID from their natural key, so the same node exported from two
 * devices (or migrated from a v1 file twice) gets the same id; an id adopted from an import is kept.
 */
object StableIds {
    fun forNode(hostname: String): String = nameUuid("node:" + hostname.trim().lowercase())
    fun forBookmark(user: String, host: String, port: Int): String =
        nameUuid("bookmark:" + "${user.trim()}@${host.trim()}:$port".lowercase())
    fun forSnippet(id: String): String = asUuidOrNull(id) ?: nameUuid("snippet:" + id.trim())
    fun forVpnProfile(id: String): String = asUuidOrNull(id) ?: nameUuid("vpnprofile:" + id.trim())

    fun isUuid(value: String): Boolean = asUuidOrNull(value) != null

    private fun asUuidOrNull(value: String): String? =
        runCatching { UUID.fromString(value.trim()).toString() }.getOrNull()?.takeIf { it.equals(value.trim(), ignoreCase = true) }

    private fun nameUuid(key: String): String = UUID.nameUUIDFromBytes(("opsdeck:" + key).toByteArray(Charsets.UTF_8)).toString()
}

/**
 * Envelope migration chain. Each step upgrades `sections` by exactly one schema version; steps run in order
 * (v1 -> v2 -> ...). Unknown sections and unknown fields are carried through untouched.
 *
 * NOTE: the secrets block is authenticated against the ORIGINAL checksum, so callers decode secrets before
 * migrating and recompute the checksum afterwards.
 */
object ConfigMigrations {

    private class Step(val from: Int, val to: Int, val apply: (JsonObject) -> JsonObject)

    private val steps: List<Step> = listOf(
        Step(1, 2, ::v1ToV2)
    )

    data class Result(
        val envelope: ConfigEnvelope,
        val applied: List<String>,
        val warnings: List<String> = emptyList()
    )

    fun migrate(envelope: ConfigEnvelope): Result {
        var current = envelope
        val applied = mutableListOf<String>()
        val warnings = mutableListOf<String>()
        while (current.schemaVersion < ConfigFormat.SCHEMA_VERSION) {
            val step = steps.firstOrNull { it.from == current.schemaVersion }
                ?: throw ConfigFormatException("No migration from schema v${current.schemaVersion}")
            val migrated = step.apply(current.sections.deepCopy())
            current = current.copy(
                schemaVersion = step.to,
                minReaderVersion = maxOf(current.minReaderVersion, ConfigFormat.MIN_READER_VERSION),
                sections = migrated,
                checksum = ""
            )
            applied += "v${step.from} -> v${step.to}"
        }

        // Run per-section migrations & legacy alias/enum normalization
        val updatedSections = current.sections.deepCopy()
        var sectionsChanged = false
        updatedSections.entrySet().toList().forEach { (key, wrapper) ->
            if (!wrapper.isJsonObject) return@forEach
            val w = wrapper.asJsonObject
            val dataEl = w.get(ConfigFormat.KEY_SECTION_DATA) ?: return@forEach
            if (!dataEl.isJsonObject) return@forEach
            val fromVer = w.get(ConfigFormat.KEY_SECTION_VERSION)?.asIntOrNull() ?: 1
            val outcome = SectionMigrations.migrate(key, fromVer, dataEl.asJsonObject)
            if (outcome.applied.isNotEmpty() || outcome.changed) {
                w.addProperty(ConfigFormat.KEY_SECTION_VERSION, outcome.version)
                w.add(ConfigFormat.KEY_SECTION_DATA, outcome.data)
                sectionsChanged = true
            }
            applied += outcome.applied
            warnings += outcome.warnings
        }
        if (sectionsChanged) {
            current = current.copy(sections = updatedSections, checksum = "")
        }
        if (applied.isNotEmpty() || sectionsChanged) {
            current = current.copy(checksum = current.computeChecksum())
        }
        return Result(current, applied, warnings)
    }

    /** v1 (pre-release draft) had no `uuid` on list items. */
    private fun v1ToV2(sections: JsonObject): JsonObject {
        fun items(sectionKey: String, listKey: String): JsonArray? =
            sections.getAsJsonObject(sectionKey)?.getAsJsonObject(ConfigFormat.KEY_SECTION_DATA)?.get(listKey)
                ?.takeIf { it.isJsonArray }?.asJsonArray

        fun JsonArray.assignUuids(idFor: (JsonObject) -> String?) {
            forEach { el ->
                if (!el.isJsonObject) return@forEach
                val o = el.asJsonObject
                val existing = o.get("uuid")?.asStringOrNull()
                if (existing.isNullOrBlank()) idFor(o)?.let { o.addProperty("uuid", it) }
            }
        }

        items(ConfigSection.FLEET_NODES.key, "items")?.assignUuids { o ->
            o.get("hostname")?.asStringOrNull()?.takeIf { it.isNotBlank() }?.let(StableIds::forNode)
        }
        items(ConfigSection.SSH_SNIPPETS.key, "items")?.assignUuids { o ->
            o.get("id")?.asStringOrNull()?.takeIf { it.isNotBlank() }?.let(StableIds::forSnippet)
        }
        items(ConfigSection.SSH_BOOKMARKS.key, "items")?.assignUuids { o ->
            val user = o.get("user")?.asStringOrNull().orEmpty()
            val host = o.get("host")?.asStringOrNull().orEmpty()
            val port = o.get("port")?.asIntOrNull() ?: 22
            if (host.isBlank()) null else StableIds.forBookmark(user, host, port)
        }
        items(ConfigSection.VPN.key, "profiles")?.assignUuids { o ->
            o.get("id")?.asStringOrNull()?.takeIf { it.isNotBlank() }?.let(StableIds::forVpnProfile)
        }
        return sections
    }
}

/**
 * Per-section schema migration & legacy field/enum normalization registry.
 *
 * Upgrades sections with `version < ConfigSection.version` step-by-step and normalizes legacy
 * aliases / enum spellings without failing on missing optional sub-objects or future versions.
 */
object SectionMigrations {

    data class Step(
        val sectionKey: String,
        val from: Int,
        val to: Int,
        val apply: (JsonObject) -> JsonObject
    )

    data class Outcome(
        val version: Int,
        val data: JsonObject,
        val applied: List<String>,
        val warnings: List<String>,
        val changed: Boolean
    )

    private val steps: List<Step> = emptyList()

    fun migrate(
        sectionKey: String,
        fromVersion: Int,
        data: JsonObject,
        targetVersion: Int? = ConfigSection.fromKey(sectionKey)?.version,
        customSteps: List<Step> = steps
    ): Outcome {
        if (targetVersion == null) {
            return Outcome(fromVersion, data, emptyList(), emptyList(), changed = false)
        }
        val originalCanonical = CanonicalJson.write(data)
        val working = data.deepCopy()
        val applied = mutableListOf<String>()
        val warnings = mutableListOf<String>()
        var ver = fromVersion

        if (ver > targetVersion) {
            // Parser already emits a future-section warning; keep data compatible for known fields
            val normalized = normalizeSectionData(sectionKey, working, warnings)
            val changed = CanonicalJson.write(normalized) != originalCanonical
            return Outcome(fromVersion, normalized, emptyList(), warnings, changed = changed)
        }

        while (ver < targetVersion) {
            val step = customSteps.firstOrNull { it.sectionKey == sectionKey && it.from == ver }
            if (step != null) {
                val upgraded = step.apply(working)
                applied += "$sectionKey:v${step.from}->v${step.to}"
                ver = step.to
                if (upgraded !== working) {
                    working.entrySet().toList().forEach { working.remove(it.key) }
                    upgraded.entrySet().forEach { (k, v) -> working.add(k, v) }
                }
            } else if (ver == 0) {
                applied += "$sectionKey:v0->v1"
                ver = 1
            } else {
                throw ConfigFormatException("No migration for section '$sectionKey' from v$ver")
            }
        }

        val normalized = normalizeSectionData(sectionKey, working, warnings)
        val changed = ver != fromVersion || CanonicalJson.write(normalized) != originalCanonical
        return Outcome(ver, normalized, applied, warnings, changed = changed)
    }

    /**
     * Enum names of the app's VPN settings fields (`VpnTunnelMode`, `VpnRoutingMode`, `PerAppProxyMode`,
     * `VpnServerSwitchRule`) with the default each falls back to. The app module asserts these match its enums.
     */
    val VPN_SETTINGS_ENUMS: Map<String, Pair<List<String>, String>> = linkedMapOf(
        "tunnelMode" to (listOf("TUN_VPN", "PROXY_ONLY") to "TUN_VPN"),
        "defaultRoutingMode" to (
            listOf("GLOBAL_NO_ROUTING", "BYPASS_LAN_AND_PRIVATE", "BYPASS_LAN_AND_CN", "BYPASS_LAN_CN_HK") to "GLOBAL_NO_ROUTING"
            ),
        "perAppMode" to (listOf("ALL_APPS", "BYPASS_SELECTED", "ONLY_SELECTED") to "ALL_APPS"),
        "switchRule" to (
            listOf("AUTO_BEST_MS", "COUNTRY_BEST", "MANUAL_FAILOVER", "MANUAL_STRICT", "COUNTRY_FALLBACK_GLOBAL", "SMART_STICKY") to
                "MANUAL_FAILOVER"
            )
    )

    /** `proxy_only`, `Proxy-Only` and ` PROXY ONLY ` all become `PROXY_ONLY`; unknown values warn instead of vanishing. */
    private fun normalizeVpnSettingsEnums(settings: JsonObject, warnings: MutableList<String>) {
        VPN_SETTINGS_ENUMS.forEach { (field, spec) ->
            val (names, default) = spec
            val raw = settings.get(field)?.asStringOrNull() ?: return@forEach
            val key = raw.trim().uppercase().replace('-', '_').replace(' ', '_')
            val match = names.firstOrNull { it == key }
            if (match != null) {
                settings.addProperty(field, match)
            } else {
                warnings += "VPN setting $field \"$raw\" is not recognized; $default will be used"
            }
        }
    }

    internal fun normalizeSectionData(
        sectionKey: String,
        obj: JsonObject,
        warnings: MutableList<String> = mutableListOf()
    ): JsonObject {
        when (sectionKey) {
            ConfigSection.SSH_SETTINGS.key -> {
                aliasField(obj, "routingMode", "connMode", "connectionMode")
                obj.get("routingMode")?.asStringOrNull()?.let { raw ->
                    val norm = when (raw.trim().lowercase()) {
                        "auto", "dual_auto", "dual" -> "dual"
                        "public" -> "public"
                        "tailscale" -> "tailscale"
                        else -> raw.trim().lowercase()
                    }
                    obj.addProperty("routingMode", norm)
                }
                aliasField(obj, "idleTimeoutMinutes", "sshIdleTimeoutMinutes")
            }
            ConfigSection.UI.key -> {
                obj.get("themeMode")?.asStringOrNull()?.let { raw ->
                    val norm = when (raw.trim().uppercase()) {
                        "LIGHT", "DARK", "SYSTEM" -> raw.trim().uppercase()
                        else -> "SYSTEM"
                    }
                    obj.addProperty("themeMode", norm)
                }
                aliasField(obj, "terminalFontSizeSp", "fontSize", "fontSizeSp")
            }
            ConfigSection.SYNC.key -> {
                aliasField(obj, "intervalMinutes", "periodicSyncIntervalMinutes")
                aliasField(obj, "wifiOnly", "periodicSyncWifiOnly")
            }
            ConfigSection.VPN.key -> {
                val settingsEl = obj.get("settings")
                if (settingsEl == null || settingsEl.isJsonNull) {
                    obj.add("settings", JsonObject())
                } else if (settingsEl.isJsonObject) {
                    normalizeVpnSettingsEnums(settingsEl.asJsonObject, warnings)
                }
                obj.get("profiles")?.takeIf { it.isJsonArray }?.asJsonArray?.forEach { el ->
                    if (!el.isJsonObject) return@forEach
                    val p = el.asJsonObject
                    p.get("routingModeOverride")?.asStringOrNull()?.let { raw ->
                        val norm = when (raw.trim().uppercase()) {
                            "GLOBAL_NO_ROUTING", "GLOBAL" -> "GLOBAL_NO_ROUTING"
                            "BYPASS_LAN", "LAN_BYPASS" -> "BYPASS_LAN_AND_PRIVATE"
                            else -> raw.trim().uppercase()
                        }
                        if (norm !in VPN_SETTINGS_ENUMS.getValue("defaultRoutingMode").first && norm.isNotEmpty()) {
                            warnings += "Unknown routing mode '${raw.take(40)}' of a VPN server was ignored; it uses the default routing"
                        }
                        p.addProperty("routingModeOverride", norm)
                    }
                }
            }
            ConfigSection.SSH_HOST_OVERRIDES.key -> {
                obj.get("items")?.takeIf { it.isJsonArray }?.asJsonArray?.forEach { el ->
                    if (!el.isJsonObject) return@forEach
                    val item = el.asJsonObject
                    item.get("authMode")?.asStringOrNull()?.let { raw ->
                        item.addProperty("authMode", normalizeAuthModeKey(raw))
                    }
                }
            }
            ConfigSection.FLEET_NODES.key -> {
                obj.get("items")?.takeIf { it.isJsonArray }?.asJsonArray?.forEach { el ->
                    if (!el.isJsonObject) return@forEach
                    val item = el.asJsonObject
                    val oci = item.get("oci")
                    if (oci == null || oci.isJsonNull) {
                        item.add("oci", JsonObject())
                    }
                    item.get("sshAuthMode")?.asStringOrNull()?.let { raw ->
                        item.addProperty("sshAuthMode", normalizeAuthModeKey(raw))
                    }
                }
            }
        }
        return obj
    }

    private fun aliasField(obj: JsonObject, target: String, vararg aliases: String) {
        var resolved = obj.get(target)?.takeUnless { it.isJsonNull }
        for (alias in aliases) {
            val v = obj.remove(alias)
            if (resolved == null && v != null && !v.isJsonNull) {
                resolved = v.deepCopy()
            }
        }
        if (resolved != null && (!obj.has(target) || obj.get(target).isJsonNull)) {
            obj.add(target, resolved)
        }
    }

    private fun normalizeAuthModeKey(raw: String): String = when (raw.trim().lowercase()) {
        "global", "global_default" -> "global"
        "password", "password_only" -> "password"
        "key", "key_only" -> "key"
        "key_and_password", "key+password" -> "key_and_password"
        else -> raw.trim().lowercase()
    }
}
