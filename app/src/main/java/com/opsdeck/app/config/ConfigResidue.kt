package com.opsdeck.app.config

import com.opsdeck.app.model.AppSettings
import com.opsdeck.app.vpn.VpnSettings
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.annotations.SerializedName
import java.lang.reflect.Field
import java.lang.reflect.ParameterizedType
import java.lang.reflect.WildcardType

/**
 * Forward compatibility: extracts the parts of a section's `data` that this build does not understand
 * ("residue") so they can be stored and merged back, untouched, on the next export.
 *
 * Residue shape (recursive): `{"unknown": {k: v}, "fields": {knownField: residue}, "items": {identity: residue}}`.
 * Known fields are derived from the `@SerializedName` fields of the section's data class; list items are matched
 * by identity (`uuid`, `id`, `hostname`, `key`, `code`, `label`), never by position. Map-valued fields are data,
 * so their entries never count as unknown.
 */
object ConfigResidue {

    private const val UNKNOWN = "unknown"
    private const val FIELDS = "fields"
    private const val ITEMS = "items"
    private val IDENTITY_KEYS = listOf("uuid", "id", "hostname", "key", "code", "label", "prefix", "region")

    /** Known keys of the free-form `vpn.data.settings` object = VpnSettings' serialized fields. */
    private val VPN_SETTINGS_KNOWN: Set<String> by lazy { serializedNames(VpnSettings::class.java) }

    /** Null for the sections that hold plain settings, see [AppSettings]. */
    fun dataClassFor(section: ConfigSection): Class<*>? = when (section) {
        ConfigSection.FLEET_NODES -> NodesSectionData::class.java
        ConfigSection.FLEET_DNS -> DnsSectionData::class.java
        ConfigSection.AI_GATEWAY -> AiGatewaySectionData::class.java
        ConfigSection.PORT_FORWARD_PRESETS -> PortForwardSectionData::class.java
        ConfigSection.REGION_RULES -> RegionRulesSectionData::class.java
        ConfigSection.SSH_SETTINGS -> SshSettingsSectionData::class.java
        ConfigSection.SSH_SNIPPETS -> SnippetsSectionData::class.java
        ConfigSection.SSH_BOOKMARKS -> BookmarksSectionData::class.java
        ConfigSection.SSH_STARTUP_COMMANDS -> StartupCommandsSectionData::class.java
        ConfigSection.SSH_HOST_OVERRIDES -> HostOverridesSectionData::class.java
        ConfigSection.SSH_KNOWN_HOSTS -> KnownHostsSectionData::class.java
        ConfigSection.VPN -> VpnSectionData::class.java
        ConfigSection.CLOUD_RE_IP -> CloudReIpConfigData::class.java
        ConfigSection.TAILSCALE -> TailscaleSectionData::class.java
        ConfigSection.SECURITY, ConfigSection.SYNC, ConfigSection.UI -> null
    }

    /** Returns the residue of [data] for [section], or null when everything is understood. */
    fun extract(section: ConfigSection, data: JsonElement?): JsonObject? {
        if (data == null || !data.isJsonObject) return null
        val type = dataClassFor(section) ?: return unknownSettings(section, data.asJsonObject)
        return extractObject(type, data.asJsonObject, section)
    }

    private fun unknownSettings(section: ConfigSection, data: JsonObject): JsonObject? {
        val known = AppSettings.inFile(section).map { it.file?.name }
        val unknown = JsonObject()
        data.entrySet().filter { it.key !in known }.forEach { unknown.add(it.key, it.value.deepCopy()) }
        return if (unknown.size() == 0) null else JsonObject().apply { add(UNKNOWN, unknown) }
    }

    /** Deep-merges [residue] into [exported] (in place) and returns it. Known exported values always win. */
    fun restore(exported: JsonElement, residue: JsonObject?): JsonElement {
        if (residue == null || !exported.isJsonObject) return exported
        restoreObject(exported.asJsonObject, residue)
        return exported
    }

    /** Merges two residues of the same section (newer wins on conflicts). */
    fun mergeResidue(older: JsonObject?, newer: JsonObject?): JsonObject? {
        if (older == null) return newer
        if (newer == null) return older
        val out = older.deepCopy()
        newer.entrySet().forEach { (k, v) ->
            val o = out.get(k)
            if (o != null && o.isJsonObject && v.isJsonObject && k != UNKNOWN) {
                out.add(k, mergeResidue(o.asJsonObject, v.asJsonObject) ?: JsonObject())
            } else if (k == UNKNOWN && o != null && o.isJsonObject && v.isJsonObject) {
                val merged = o.asJsonObject.deepCopy()
                v.asJsonObject.entrySet().forEach { (uk, uv) -> merged.add(uk, uv.deepCopy()) }
                out.add(k, merged)
            } else {
                out.add(k, v.deepCopy())
            }
        }
        return out
    }

    private fun extractObject(type: Class<*>, obj: JsonObject, section: ConfigSection?): JsonObject? {
        val fields = serializedFields(type)
        val unknown = JsonObject()
        val nested = JsonObject()
        obj.entrySet().forEach { (key, value) ->
            val field = fields[key]
            if (field == null) {
                unknown.add(key, value.deepCopy())
                return@forEach
            }
            val sub = when {
                section == ConfigSection.VPN && key == "settings" && value.isJsonObject -> {
                    val settingsUnknown = JsonObject()
                    value.asJsonObject.entrySet().forEach { (sk, sv) ->
                        if (sk !in VPN_SETTINGS_KNOWN) settingsUnknown.add(sk, sv.deepCopy())
                    }
                    if (settingsUnknown.size() > 0) JsonObject().apply { add(UNKNOWN, settingsUnknown) } else null
                }
                value.isJsonObject && isConfigDto(field.type) -> extractObject(field.type, value.asJsonObject, null)
                value.isJsonArray && listElementDto(field) != null -> {
                    val elemType = listElementDto(field) ?: return@forEach
                    val items = JsonObject()
                    value.asJsonArray.forEach { el ->
                        if (!el.isJsonObject) return@forEach
                        val id = identityOf(el.asJsonObject) ?: return@forEach
                        extractObject(elemType, el.asJsonObject, null)?.let { items.add(id, it) }
                    }
                    if (items.size() > 0) JsonObject().apply { add(ITEMS, items) } else null
                }
                else -> null
            }
            if (sub != null) nested.add(key, sub)
        }
        if (unknown.size() == 0 && nested.size() == 0) return null
        return JsonObject().apply {
            if (unknown.size() > 0) add(UNKNOWN, unknown)
            if (nested.size() > 0) add(FIELDS, nested)
        }
    }

    private fun restoreObject(target: JsonObject, residue: JsonObject) {
        residue.get(UNKNOWN)?.takeIf { it.isJsonObject }?.asJsonObject?.entrySet()?.forEach { (k, v) ->
            if (!target.has(k)) target.add(k, v.deepCopy())
        }
        residue.get(FIELDS)?.takeIf { it.isJsonObject }?.asJsonObject?.entrySet()?.forEach { (fieldName, sub) ->
            if (!sub.isJsonObject) return@forEach
            val subObj = sub.asJsonObject
            val value = target.get(fieldName) ?: return@forEach
            when {
                value.isJsonObject -> restoreObject(value.asJsonObject, subObj)
                value.isJsonArray -> {
                    val items = subObj.get(ITEMS)?.takeIf { it.isJsonObject }?.asJsonObject ?: return@forEach
                    value.asJsonArray.forEach { el ->
                        if (!el.isJsonObject) return@forEach
                        val itemObj = el.asJsonObject
                        val matched = findItemResidue(items, itemObj) ?: return@forEach
                        restoreObject(itemObj, matched)
                    }
                }
            }
        }
    }

    private fun identityOf(o: JsonObject): String? {
        for (k in IDENTITY_KEYS) {
            val v = o.get(k)?.asStringOrNull()?.trim()
            if (!v.isNullOrBlank()) return "$k:${v.lowercase()}"
        }
        val host = o.get("host")?.asStringOrNull()?.trim()
        if (!host.isNullOrBlank()) {
            val user = o.get("user")?.asStringOrNull()?.trim().orEmpty()
            val port = o.get("port")?.asIntOrNull() ?: 22
            return "bm:${user.lowercase()}@${host.lowercase()}:$port"
        }
        return null
    }

    private fun findItemResidue(items: JsonObject, itemObj: JsonObject): JsonObject? {
        val primary = identityOf(itemObj)
        if (primary != null) {
            items.get(primary)?.takeIf { it.isJsonObject }?.asJsonObject?.let { return it }
        }
        val tokens = ConfigJsonMerge.identities(itemObj)
        if (tokens.isEmpty()) return null
        for ((storedKey, storedVal) in items.entrySet()) {
            if (!storedVal.isJsonObject) continue
            if (storedKey.lowercase() in tokens) return storedVal.asJsonObject
        }
        return null
    }

    private fun isConfigDto(type: Class<*>): Boolean = type.name.startsWith(ConfigSections_PACKAGE) && !type.isEnum

    private fun listElementDto(field: Field): Class<*>? {
        if (!List::class.java.isAssignableFrom(field.type)) return null
        val generic = field.genericType as? ParameterizedType ?: return null
        val arg = generic.actualTypeArguments.firstOrNull() ?: return null
        val cls = when (arg) {
            is Class<*> -> arg
            is WildcardType -> arg.upperBounds.firstOrNull() as? Class<*>
            else -> null
        } ?: return null
        return cls.takeIf { isConfigDto(it) }
    }

    private val fieldCache = java.util.concurrent.ConcurrentHashMap<Class<*>, Map<String, Field>>()

    private fun serializedFields(type: Class<*>): Map<String, Field> = fieldCache.getOrPut(type) {
        type.declaredFields
            .filter { !java.lang.reflect.Modifier.isStatic(it.modifiers) }
            .mapNotNull { f -> f.getAnnotation(SerializedName::class.java)?.value?.let { it to f } }
            .toMap()
    }

    private fun serializedNames(type: Class<*>): Set<String> = serializedFields(type).keys

    private const val ConfigSections_PACKAGE = "com.opsdeck.app.config."
}
