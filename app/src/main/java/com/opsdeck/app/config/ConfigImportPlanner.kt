package com.opsdeck.app.config

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.opsdeck.app.domain.HostStartupCommandPolicy
import com.opsdeck.app.model.LockScope
import com.opsdeck.app.model.NodeImportPlan
import com.opsdeck.app.vpn.VpnSubscriptionImporter

/**
 * Works out what a section becomes for the chosen mode. Preview and apply both use the result, so the preview shows
 * exactly what will be written. Pure functions, no device access.
 */
internal object ConfigImportPlanner {

    /** @property secrets the file's secrets, with VPN servers renamed to the ids this device already uses for them. */
    class Outcome(val data: JsonElement, val secrets: ConfigSecretsPayload?)

    /** VPN lists the user builds entry by entry: Merge keeps both sides. Every other list is one choice, the file's. */
    private val UNION_LISTS = listOf("customBlockedDomains", "customAllowedDomains", "customAdBlockListUrls")
    private const val PRESETS = "customPerAppPresets"

    fun resolve(
        section: ConfigSection,
        current: JsonElement,
        incoming: JsonElement,
        mode: ImportMode,
        secrets: ConfigSecretsPayload?,
        deviceVpnUris: Map<String, String>
    ): Outcome {
        if (section == ConfigSection.FLEET_NODES) return Outcome(nodes(current.asJsonObject, incoming.asJsonObject, mode), secrets)
        if (section != ConfigSection.VPN) {
            val data = if (mode == ImportMode.REPLACE) incoming.deepCopy() else ConfigJsonMerge.merge(current, incoming)
            return Outcome(data, secrets)
        }
        val deviceSettings = current.asJsonObject.obj("settings")
        if (mode == ImportMode.REPLACE) {
            val data = incoming.deepCopy().asJsonObject
            // A setting the file does not know keeps the device's value
            data.add("settings", overlay(deviceSettings, data.obj("settings")))
            return Outcome(data, secrets)
        }
        val renamed = renameKnownServers(current.asJsonObject, incoming.asJsonObject, secrets, deviceVpnUris)
        val merged = ConfigJsonMerge.merge(current, renamed.data).asJsonObject
        merged.add("settings", mergeVpnSettings(deviceSettings, renamed.data.asJsonObject.obj("settings")))
        return Outcome(merged, renamed.secrets)
    }

    /** Each node of the file takes the place of the one that it is here. Every item gets the `uuid` that is its ID from now on. */
    private fun nodes(current: JsonObject, incoming: JsonObject, mode: ImportMode): JsonObject {
        val isReplaced = mode == ImportMode.REPLACE
        if (!incoming.has("items")) return (if (isReplaced) incoming.deepCopy() else ConfigJsonMerge.merge(current, incoming)).asJsonObject
        fun known(item: JsonObject) = NodeImportPlan.Known(
            item.string("uuid").orEmpty(), item.string("hostname").orEmpty(), isBuiltIn = item.get("builtIn")?.takeIf { it.isJsonPrimitive }?.asBoolean == true
        )
        val here = current.items("items")
        val file = incoming.items("items")
        val plan = NodeImportPlan.of(here.map(::known), file.map(::known))
        val arrivals = file.mapIndexed { i, item ->
            item.deepCopy().apply {
                addProperty("uuid", plan.arrivals[i].id)
                addProperty("hostname", plan.arrivals[i].name)
            }
        }
        fun withoutItems(data: JsonObject) = data.deepCopy().apply { remove("items") }
        val out = if (isReplaced) withoutItems(incoming) else ConfigJsonMerge.merge(withoutItems(current), withoutItems(incoming)).asJsonObject
        val placeInFile = plan.arrivals.withIndex().filter { it.value.known != null }.associate { it.value.known to it.index }
        out.add("items", JsonArray().apply {
            if (!isReplaced) {
                here.forEachIndexed { i, item ->
                    val arrival = placeInFile[i]?.let(arrivals::get)
                    add(arrival ?: item.deepCopy().also { copy -> plan.moved[i]?.let { copy.addProperty("hostname", it) } })
                }
            }
            arrivals.forEachIndexed { i, item -> if (isReplaced || plan.arrivals[i].known == null) add(item) }
        })
        return out
    }

    private fun overlay(base: JsonObject, over: JsonObject): JsonObject = base.deepCopy().also { out ->
        over.entrySet().forEach { (k, v) -> out.add(k, v.deepCopy()) }
    }

    private fun mergeVpnSettings(device: JsonObject, file: JsonObject): JsonObject {
        val out = overlay(device, file)
        UNION_LISTS.forEach { key ->
            val ours = device.strings(key)
            val theirs = file.strings(key)
            if (ours != null && theirs != null) out.add(key, array((ours + theirs).distinct()))
        }
        // A site the file blocks may be allowed here, or the other way round: the file's newer decision wins
        fun dropConflicts(key: String, decidedByFile: String) {
            val decided = file.strings(decidedByFile).orEmpty().toSet()
            val own = file.strings(key).orEmpty().toSet()
            out.strings(key)?.let { all -> out.add(key, array(all.filter { it in own || it !in decided })) }
        }
        dropConflicts("customAllowedDomains", decidedByFile = "customBlockedDomains")
        dropConflicts("customBlockedDomains", decidedByFile = "customAllowedDomains")

        val presets = file.get(PRESETS)?.takeIf { it.isJsonArray }?.asJsonArray
        if (presets != null) {
            val replaced = presets.mapNotNull { it.presetId() }.toSet()
            out.add(PRESETS, JsonArray().apply {
                device.get(PRESETS)?.takeIf { it.isJsonArray }?.asJsonArray
                    ?.filter { it.presetId() !in replaced }?.forEach { add(it.deepCopy()) }
                presets.forEach { add(it.deepCopy()) }
            })
        }
        return out
    }

    /**
     * Each phone gives a server its own random id, so the same server from another phone would be added twice. A
     * server with the same connection details as a saved one takes over the saved id.
     */
    private fun renameKnownServers(
        current: JsonObject,
        incoming: JsonObject,
        secrets: ConfigSecretsPayload?,
        deviceUris: Map<String, String>
    ): Outcome {
        val fileUris = secrets?.vpn?.profileUris.orEmpty()
        val data = incoming.deepCopy()
        val items = data.items("profiles")
        val fileIds = items.map { it.serverId() }.toSet()
        val deviceIds = current.items("profiles").map { it.serverId() }.toSet()
        val idByServer = HashMap<String, String>()
        deviceUris.forEach { (id, uri) ->
            if (id in deviceIds && id !in fileIds) idByServer.putIfAbsent(VpnSubscriptionImporter.canonicalProfileKey(uri), id)
        }
        val renames = HashMap<String, String>()
        items.forEach { item ->
            val id = item.serverId()
            val uri = fileUris[id]?.takeIf { it.isNotBlank() } ?: return@forEach
            if (id in deviceIds) return@forEach
            // Each saved server is matched once; a file that lists the server twice keeps its second entry
            val known = idByServer.remove(VpnSubscriptionImporter.canonicalProfileKey(uri)) ?: return@forEach
            renames[id] = known
            item.addProperty("id", known)
            item.addProperty("uuid", StableIds.forVpnProfile(known))
        }
        if (renames.isEmpty()) return Outcome(data, secrets)
        data.string("activeProfileId")?.let { active -> renames[active]?.let { data.addProperty("activeProfileId", it) } }
        return Outcome(
            data,
            secrets?.copy(vpn = secrets.vpn?.copy(profileUris = fileUris.mapKeys { (id, _) -> renames[id] ?: id }))
        )
    }

    /**
     * Removes the servers that have no link in the file or on the device and returns their names. When none is left,
     * the servers in [current] stay, as in [SectionMappers.sectionToVpn].
     */
    fun removeServersWithoutLink(
        data: JsonElement,
        secrets: ConfigSecretsPayload?,
        deviceUris: Map<String, String>,
        current: JsonElement
    ): List<String> {
        val profiles = data.asJsonObject.get("profiles")?.takeIf { it.isJsonArray }?.asJsonArray ?: return emptyList()
        val fileUris = secrets?.vpn?.profileUris.orEmpty()
        val without = profiles.filter { it.isJsonObject }.map { it.asJsonObject }.filter { item ->
            val id = item.serverId()
            fileUris[id].isNullOrBlank() && deviceUris[id].isNullOrBlank()
        }
        without.forEach { profiles.remove(it) }
        if (profiles.isEmpty && without.isNotEmpty()) {
            current.asJsonObject.get("profiles")?.takeIf { it.isJsonArray }?.asJsonArray?.forEach { profiles.add(it.deepCopy()) }
        }
        return without.map { it.string("name") ?: it.serverId() }
    }

    /** A blank value in the file means "none saved there", never "delete the one here". */
    fun withoutBlankSecrets(s: ConfigSecretsPayload): ConfigSecretsPayload = s.copy(
        sshCredentials = s.sshCredentials?.takeIf { it.isUsable() },
        hostOverrides = s.hostOverrides?.filterValues { it.isUsable() }?.takeIf { it.isNotEmpty() },
        dns = s.dns?.takeIf { !it.cloudflareApiToken.isNullOrBlank() },
        vpn = s.vpn?.let { v ->
            VpnSecret(
                v.profileUris.orEmpty().filterValues { !it.isNullOrBlank() },
                v.adBlockListUrls?.filter { !it.isNullOrBlank() }?.ifEmpty { null }
            )
        }?.takeIf { it.profileUris.isNotEmpty() || it.adBlockListUrls != null },
        cloudReIp = s.cloudReIp?.let { c ->
            CloudReIpCredentials(c.ociPrivateKeys.orEmpty().filterValues { !it.isNullOrBlank() }, c.gcpServiceAccountJson.orEmpty())
        }?.takeIf { it.ociPrivateKeys.isNotEmpty() || it.gcpServiceAccountJson.isNotBlank() },
        tailscale = s.tailscale?.takeIf { !it.oauthClientSecret.isNullOrBlank() || !it.apiKey.isNullOrBlank() }
    )

    @Suppress("SENSELESS_COMPARISON")
    private fun SshCredentialSecret?.isUsable(): Boolean =
        this != null && (!privateKey.isNullOrBlank() || !password.isNullOrEmpty())

    /** After such an import the PIN of the user opens the app no more. */
    fun pinWarnings(section: ConfigSection, secrets: ConfigSecretsPayload?): List<String> {
        val pin = secrets?.security?.takeIf { section == ConfigSection.SECURITY } ?: return emptyList()
        val isUsed = ConfigDeviceBridge.isValidPinMaterial(pin.pinHash, pin.pinSalt, pin.pinLength)
        return if (isUsed) listOf("Replaces your app PIN with the one in the file. After this only the PIN of the file opens the app") else emptyList()
    }

    /** Changes that lower the protection of this device, spelled out in the preview. */
    fun protectionWarnings(section: ConfigSection, current: JsonElement, final: JsonElement): List<String> {
        fun JsonElement.flag(key: String): Boolean? {
            val holder = if (section == ConfigSection.VPN) asJsonObject.obj("settings") else asJsonObject
            return holder.get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean }?.asBoolean
        }
        fun JsonElement.text(key: String): String? = asJsonObject.get(key)?.takeIf { it.isJsonPrimitive }?.asString
        fun turnsOff(key: String) = current.flag(key) == true && final.flag(key) == false
        return when (section) {
            ConfigSection.VPN ->
                if (current.flag("allowLanProxy") != true && final.flag("allowLanProxy") == true) {
                    listOf("Turns on sharing the VPN with the hotspot / LAN")
                } else emptyList()
            ConfigSection.SECURITY -> when {
                turnsOff("lockEnabled") -> listOf("Turns off the app lock")
                current.text("lockScope") == LockScope.APP.name && final.text("lockScope") == LockScope.SERVER_TOOLS.name ->
                    listOf("VPN and ad blocking open without the app lock")
                else -> emptyList()
            }
            ConfigSection.UI ->
                if (!turnsOff("showServerTools")) emptyList()
                else if (final.flag("keepServerChecks") == true) listOf("Hides the server tools")
                else listOf("Hides the server tools and stops the checks and alerts of your servers")
            ConfigSection.SSH_KNOWN_HOSTS ->
                if (turnsOff("strictHostKeyChecking")) listOf("Turns off strict SSH host key checking") else emptyList()
            ConfigSection.SSH_STARTUP_COMMANDS -> startupCommandWarnings(current, final)
            else -> emptyList()
        }
    }

    /** A startup command runs without a question when the terminal of its server opens, so each new one is shown. */
    private fun startupCommandWarnings(current: JsonElement, final: JsonElement): List<String> {
        val before = startupCommands(current)
        val new = startupCommands(final).filter { (host, command) -> before[host] != command }
        val shown = new.entries.take(MAX_SHOWN_COMMANDS).map { (host, command) ->
            "Runs on ${visible(host)} each time its terminal opens: ${visible(command)}"
        }
        val hidden = new.size - shown.size
        return if (hidden > 0) shown + "Adds or changes $hidden more startup commands" else shown
    }

    /** The commands as the import saves them, by server. */
    private fun startupCommands(data: JsonElement): Map<String, String> =
        data.asJsonObject.obj("commands").entrySet().mapNotNull { (host, value) ->
            val name = host.trim().lowercase()
            val command = HostStartupCommandPolicy.sanitizeCommand(value.asStringOrNull())
            if (name.isEmpty() || command.isEmpty() || command == HostStartupCommandPolicy.DISABLED_SENTINEL) null else name to command
        }.toMap()

    /** Text from a file as the user has to see it: no gaps that push the end away, no characters that hide or turn text. */
    private fun visible(text: String): String {
        val plain = text.replace(WHITESPACE, " ").map { ch ->
            if (ch.category in HIDING_CATEGORIES) "\\u%04x".format(java.util.Locale.US, ch.code) else ch.toString()
        }.joinToString("")
        val rest = plain.length - MAX_SHOWN_CHARS
        return if (rest > 0) "${plain.take(MAX_SHOWN_CHARS)}… ($rest more characters)" else plain
    }

    private const val MAX_SHOWN_COMMANDS = 10
    private const val MAX_SHOWN_CHARS = 300
    private val WHITESPACE = Regex("\\s+")
    private val HIDING_CATEGORIES = setOf(
        CharCategory.CONTROL, CharCategory.FORMAT, CharCategory.LINE_SEPARATOR, CharCategory.PARAGRAPH_SEPARATOR,
        CharCategory.SURROGATE
    )

    private val VPN_LABELS = mapOf(
        "adBlockEnabled" to "AdBlock",
        "enabledAdBlockListIds" to "AdBlock lists",
        "customAdBlockListUrls" to "custom AdBlock lists",
        "customBlockedDomains" to "blocked sites",
        "customAllowedDomains" to "allowed sites",
        "perAppMode" to "per-app mode",
        "selectedAppPackages" to "selected apps",
        PRESETS to "app presets",
        "defaultRoutingMode" to "routing mode",
        "bypassGeoIpCountries" to "direct regions",
        "trafficRoutesEnabled" to "different routes",
        "trafficRoutes" to "routes for AI, Hong Kong and China",
        "restDirect" to "other traffic direct",
        "restSites" to "sites with other traffic",
        "onlyChosenCountries" to "only the chosen countries",
        "place" to "where you are",
        "placeRoutes" to "routes of other places",
        "switchRule" to "server switching",
        "allowLanProxy" to "LAN sharing",
        "lowPowerBatteryMode" to "low-power mode",
        "autoConnectOnBoot" to "connect on boot"
    )

    /** The VPN settings that change, by name. */
    fun changedVpnSettings(current: JsonElement, final: JsonElement): List<String> {
        val before = current.asJsonObject.obj("settings")
        val after = final.asJsonObject.obj("settings")
        return after.keySet().filter { CanonicalJson.write(before.get(it)) != CanonicalJson.write(after.get(it)) }
            .map { key -> VPN_LABELS[key] ?: key.replace(Regex("([A-Z])")) { " " + it.value.lowercase() } }
    }

    private fun JsonObject.obj(key: String): JsonObject = get(key)?.takeIf { it.isJsonObject }?.asJsonObject ?: JsonObject()

    private fun JsonObject.items(key: String): List<JsonObject> =
        get(key)?.takeIf { it.isJsonArray }?.asJsonArray?.filter { it.isJsonObject }?.map { it.asJsonObject }.orEmpty()

    private fun JsonObject.string(key: String): String? = get(key)?.asStringOrNull()?.takeIf { it.isNotBlank() }

    private fun JsonObject.serverId(): String = string("id") ?: string("uuid").orEmpty()

    private fun JsonElement.presetId(): String? = takeIf { it.isJsonObject }?.asJsonObject?.string("id")

    private fun JsonObject.strings(key: String): List<String>? =
        get(key)?.takeIf { it.isJsonArray }?.asJsonArray?.mapNotNull { it.asStringOrNull()?.trim()?.takeIf { s -> s.isNotEmpty() } }

    private fun array(values: List<String>): JsonArray = JsonArray().apply { values.forEach { add(it) } }
}
