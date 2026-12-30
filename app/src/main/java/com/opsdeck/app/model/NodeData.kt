package com.opsdeck.app.model

import android.content.Context
import androidx.core.content.edit
import com.opsdeck.app.config.AiEndpoint
import com.opsdeck.app.config.AppCatalog
import com.opsdeck.app.config.ConfigJson
import com.opsdeck.app.domain.HostStartupCommandPolicy

/**
 * What this phone keeps under the name of a node, one entry for each place. A rename takes all of it along, and a removal
 * leaves nothing, or a new server with the same name would get it. The nodes themselves are in [FleetStore]; muted
 * alerts are with the alerts, and the SSH login is saved by the dialog that changes the node.
 */
internal object NodeData {

    private class Place(
        val name: String,
        val rename: (app: AppContainer, from: String, to: String) -> Unit,
        val remove: (app: AppContainer, name: String) -> Unit
    )

    private val places = listOf(
        Place(
            "charts",
            rename = { app, from, to -> FleetMetricsHistory.renameHost(app.appContext, from, to) },
            remove = { app, name -> FleetMetricsHistory.removeHost(app.appContext, name) }
        ),
        Place(
            "speed tests",
            rename = { app, from, to -> FleetCacheAndHistoryStore.renameBenchmarkHistory(app.appContext, from, to) },
            remove = { app, name -> FleetCacheAndHistoryStore.removeBenchmarkHistory(app.appContext, name) }
        ),
        Place(
            "startup command",
            rename = { app, from, to ->
                editStartupCommands(app) { commands ->
                    val command = commands[from.lowercase()]
                    if (command == null) commands else HostStartupCommandPolicy.updateForHost(commands - from.lowercase(), to, command)
                }
            },
            // Else a new server with this name would run it by itself
            remove = { app, name -> editStartupCommands(app) { it - name.lowercase() } }
        ),
        Place(
            "where the server was last logged in to",
            rename = { app, from, to -> app.securityPreferences.sshServerAddresses.rename(from, to) },
            remove = { app, name -> app.securityPreferences.sshServerAddresses.forget(name) }
        ),
        Place(
            "VPN servers that run on it",
            rename = { app, from, to -> linkVpnServers(app, from, to) },
            remove = { app, name -> linkVpnServers(app, name, "") }
        ),
        Place(
            "AI gateway",
            rename = ::renameInAiGateway,
            remove = { _, _ -> }
        )
    )

    fun rename(context: Context, from: String, to: String) {
        val oldName = from.trim()
        val newName = to.trim()
        if (oldName.isEmpty() || newName.isEmpty() || oldName.equals(newName, ignoreCase = true)) return
        eachPlace("rename") { it.rename(AppContainer.get(context), oldName, newName) }
    }

    fun remove(context: Context, name: String) = eachPlace("remove") { it.remove(AppContainer.get(context), name.trim()) }

    /** One place that fails must not keep the others from being done. */
    private fun eachPlace(what: String, action: (Place) -> Unit) = places.forEach { place ->
        runCatching { action(place) }.onFailure { SafeLog.w("NodeData", "$what: ${place.name}", it) }
    }

    private fun editStartupCommands(app: AppContainer, change: (Map<String, String>) -> Map<String, String>) {
        val prefs = app.securityPreferences
        val before = HostStartupCommandPolicy.decode(prefs.hostStartupCommandsJson)
        val after = change(before)
        if (after != before) prefs.hostStartupCommandsJson = HostStartupCommandPolicy.encode(after)
    }

    private fun linkVpnServers(app: AppContainer, from: String, to: String) {
        fun isOnIt(server: com.opsdeck.app.vpn.VpnProfile) = server.nodeHostname.equals(from, ignoreCase = true)
        val prefs = app.securityPreferences
        if (prefs.loadVpnSettings().profiles.none(::isOnIt)) return
        prefs.updateVpnSettings { all -> all.copy(profiles = all.profiles.map { if (isOnIt(it)) it.copy(nodeHostname = to) else it }) }
    }

    private fun renameInAiGateway(app: AppContainer, from: String, to: String) {
        fun moved(endpoint: AiEndpoint) = if (endpoint.hostname.equals(from, ignoreCase = true)) endpoint.copy(hostname = to) else endpoint
        val gateway = AppCatalog.current.aiGateway
        val renamed = gateway.copy(liteLlm = moved(gateway.liteLlm), ollama = moved(gateway.ollama))
        if (renamed == gateway) return
        app.securityPreferences.rawPrefs().edit { putString(AppCatalog.KEY_AI_GATEWAY, ConfigJson.compact.toJson(renamed)) }
        AppCatalog.reload(app.appContext)
    }
}
