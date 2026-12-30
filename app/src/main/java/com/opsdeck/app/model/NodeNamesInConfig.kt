package com.opsdeck.app.model

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.opsdeck.app.config.AiEndpoint
import com.opsdeck.app.config.AiGatewaySectionData
import com.opsdeck.app.config.AppCatalog
import com.opsdeck.app.config.AppCatalogData
import com.opsdeck.app.config.CatalogFleet
import com.opsdeck.app.config.ConfigDeviceBridge
import com.opsdeck.app.config.ConfigExporter
import com.opsdeck.app.config.ConfigJson

/** The settings of a config file that name a node, such as the server of the AI gateway. */
internal object NodeNamesInConfig {

    fun rename(app: AppContainer, from: String, to: String) {
        fun newName(name: String) = if (name.equals(from, ignoreCase = true)) to else name
        fun moved(endpoint: AiEndpoint) = endpoint.copy(hostname = newName(endpoint.hostname))
        change(app, ::newName) { it.copy(liteLlm = moved(it.liteLlm), ollama = moved(it.ollama)) }
        renameKept(app.securityPreferences, "hostname:" + from.lowercase(), "hostname:" + to.lowercase())
        forgetOldId(app.securityPreferences, from)
    }

    fun remove(app: AppContainer, node: FleetNode) {
        val addresses = setOf(node.publicIp, node.tailscaleIp).filter { it.isNotBlank() }
        fun without(endpoint: AiEndpoint) =
            if (!endpoint.hostname.equals(node.hostname, ignoreCase = true)) endpoint
            else endpoint.copy(hostname = "", fallbackHosts = endpoint.fallbackHosts - addresses.toSet())
        change(app, { name -> name.takeUnless { it.equals(node.hostname, ignoreCase = true) } }) {
            it.copy(liteLlm = without(it.liteLlm), ollama = without(it.ollama))
        }
        renameKept(app.securityPreferences, "hostname:" + node.hostname.lowercase(), null)
        if (node.id.isNotEmpty()) renameKept(app.securityPreferences, "uuid:" + node.id, null)
        forgetOldId(app.securityPreferences, node.hostname)
    }

    fun changeId(prefs: SecurityPreferences, from: String, to: String) = renameKept(prefs, "uuid:$from", "uuid:$to")

    /** [newName] returns null for a name that goes away. */
    private fun change(app: AppContainer, newName: (String) -> String?, changeGateway: (AiGatewaySectionData) -> AiGatewaySectionData) {
        val before = AppCatalog.current
        val prefs = app.securityPreferences
        var isChanged = false
        fun <T> save(key: String, old: T, new: T, toSave: (T) -> Any? = { it }) {
            if (new == old) return
            prefs.putConfigValue(key, ConfigJson.compact.toJson(toSave(new)))
            isChanged = true
        }
        save(AppCatalog.KEY_AI_GATEWAY, before.aiGateway, changeGateway(before.aiGateway))
        save(AppCatalog.KEY_PORT_FORWARD, before.portForward, withNames(before, newName).portForward)
        save(AppCatalog.KEY_REGION_RULES, before.regionRules, withNames(before, newName).regionRules)
        save(AppCatalog.KEY_GCP, before.gcp, withNames(before, newName).gcp)
        save(AppCatalog.KEY_FLEET, before.nodes, withNames(before, newName).nodes) { CatalogFleet(it, before.baseDns.values.toList()) }
        if (isChanged) AppCatalog.reload(app.appContext)
    }

    private fun withNames(all: AppCatalogData, newName: (String) -> String?): AppCatalogData = all.copy(
        nodes = all.nodes.copy(
            tailscaleIpFixups = all.nodes.tailscaleIpFixups.mapNotNull { fixup -> newName(fixup.hostname)?.let { fixup.copy(hostname = it) } },
            tailscalePort22FallbackHosts = all.nodes.tailscalePort22FallbackHosts.mapNotNull(newName),
            routingProbeHostname = newName(all.nodes.routingProbeHostname).orEmpty()
        ),
        portForward = all.portForward.copy(rules = all.portForward.rules.map { it.copy(hostnames = it.hostnames.mapNotNull(newName)) }),
        regionRules = all.regionRules.copy(
            domainHostAliases = all.regionRules.domainHostAliases.mapNotNull { (prefix, host) -> newName(host)?.let { prefix to it } }.toMap()
        ),
        gcp = all.gcp.copy(nodeHostnames = all.gcp.nodeHostnames.mapNotNull(newName))
    )

    /** What a newer version wrote about a node into a file is kept for the next export, under this key. */
    private fun renameKept(prefs: SecurityPreferences, from: String, to: String?) {
        fun renamed(element: JsonElement): JsonElement = when (element) {
            is JsonObject -> JsonObject().also { out ->
                element.entrySet().forEach { (key, value) ->
                    if (key != from) out.add(key, renamed(value)) else if (to != null) out.add(to, value)
                }
            }
            is JsonArray -> JsonArray().also { out -> element.forEach { out.add(renamed(it)) } }
            else -> element
        }
        val all = prefs.getConfigValue(ConfigDeviceBridge.KEY_PASSTHROUGH)?.let { ConfigJson.compact.fromJson(it, JsonObject::class.java) } ?: return
        val before = all.get(ConfigExporter.PT_RESIDUE) ?: return
        val after = renamed(before)
        if (after == before) return
        all.add(ConfigExporter.PT_RESIDUE, after)
        prefs.putConfigValue(ConfigDeviceBridge.KEY_PASSTHROUGH, ConfigJson.compact.toJson(all))
    }

    /** Up to 1.1.0-rc.17 the ID that a file gave a node was noted under its name. */
    private fun forgetOldId(prefs: SecurityPreferences, name: String) {
        val key = "node:" + name.lowercase()
        val ids = prefs.getConfigValue(ConfigDeviceBridge.KEY_IDS)?.let { ConfigJson.compact.fromJson(it, JsonObject::class.java) } ?: return
        if (ids.remove(key) != null) prefs.putConfigValue(ConfigDeviceBridge.KEY_IDS, ConfigJson.compact.toJson(ids))
    }
}
