package com.opsdeck.app.model

import android.content.Context
import com.opsdeck.app.domain.HostStartupCommandPolicy

/**
 * What this phone keeps for each node, one entry for each place. The nodes themselves are in [FleetStore].
 *
 * Only the addresses of the SSH host key go by the ID of the node, see [SshServerAddresses]. The other places keep the
 * name as their key, because export files and versions up to 1.1.0-rc.17 know them by it. So a new name is written
 * into all of them here, and a removal leaves nothing, or a new server with the same name would get it.
 */
internal object NodeData {

    private class Place(
        val name: String,
        /** An import that fails puts this back. What it cannot put back only follows once the import has worked. */
        val isPutBack: Boolean = false,
        val rename: (app: AppContainer, from: String, to: String) -> Unit,
        val remove: (app: AppContainer, node: FleetNode) -> Unit
    )

    private val places = listOf(
        Place(
            "charts",
            rename = { app, from, to -> FleetMetricsHistory.renameHost(app.appContext, from, to) },
            remove = { app, node -> FleetMetricsHistory.removeHost(app.appContext, node.hostname) }
        ),
        Place(
            "speed tests",
            rename = { app, from, to -> FleetCacheAndHistoryStore.renameBenchmarkHistory(app.appContext, from, to) },
            remove = { app, node -> FleetCacheAndHistoryStore.removeBenchmarkHistory(app.appContext, node.hostname) }
        ),
        Place(
            "startup command",
            isPutBack = true,
            rename = { app, from, to ->
                editStartupCommands(app) { commands ->
                    val command = commands[from.lowercase()]
                    if (command == null) commands else HostStartupCommandPolicy.updateForHost(commands - from.lowercase(), to, command)
                }
            },
            // Else a new server with this name would run it by itself
            remove = { app, node -> editStartupCommands(app) { it - node.hostname.lowercase() } }
        ),
        Place(
            "SSH login",
            isPutBack = true,
            rename = { app, from, to -> app.securityPreferences.renameHostSshOverride(from, to) },
            remove = { app, node -> app.securityPreferences.removeHostSshOverride(node.hostname) }
        ),
        Place(
            "where the server was last logged in to",
            isPutBack = true,
            // Its own entry is under the ID. This one is for a login before the node had one
            rename = { app, from, to -> app.securityPreferences.sshServerAddresses.move(from, to) },
            remove = { app, node -> app.securityPreferences.sshServerAddresses.forget(node) }
        ),
        Place(
            "VPN servers that run on it",
            isPutBack = true,
            rename = { app, from, to -> linkVpnServers(app, from, to) },
            remove = { app, node -> linkVpnServers(app, node.hostname, "") }
        ),
        Place(
            "muted alerts",
            isPutBack = true,
            rename = { app, from, to -> NodeAlertIds.editSaved(app.securityPreferences) { NodeAlertIds.renamed(it, from, to) } },
            remove = { app, node ->
                NodeAlertIds.editSaved(app.securityPreferences) { id -> id.takeUnless { NodeAlertIds.isAbout(it, node.hostname) } }
            }
        ),
        Place(
            "AI gateway and other settings that name it",
            isPutBack = true,
            rename = { app, from, to -> NodeNamesInConfig.rename(app, from, to) },
            remove = { app, node -> NodeNamesInConfig.remove(app, node) }
        ),
        Place(
            "result of the AI gateway check",
            rename = { app, from, to -> FleetCacheAndHistoryStore.renameInAiGatewayCache(app.appContext, from, to) },
            remove = { app, node -> FleetCacheAndHistoryStore.removeFromAiGatewayCache(app.appContext, node.hostname) }
        ),
        Place(
            "IP change that is not finished",
            rename = { app, from, to -> app.pendingIpRotations.renameNode(from, to) },
            remove = { app, node -> app.pendingIpRotations.forgetNode(node) }
        ),
        Place(
            "terminal tabs",
            rename = { app, from, to -> TerminalTabLayoutStore.renameHost(app.appContext, from, to) },
            remove = { app, node -> TerminalTabLayoutStore.renameHost(app.appContext, node.hostname, null) }
        ),
        Place(
            "last counters and typed password",
            rename = { _, from, _ -> forgetInMemory(from) },
            remove = { _, node -> forgetInMemory(node.hostname) }
        )
    )

    /** [names] are old and new names. The nodes in [gone] are removed first, because others have their names now. */
    class Changes(val names: List<Pair<String, String>> = emptyList(), val gone: List<FleetNode> = emptyList())

    fun rename(context: Context, from: String, to: String) = change(context, Changes(listOf(from to to)))

    fun remove(context: Context, node: FleetNode) = change(context, Changes(gone = listOf(node)))

    fun change(context: Context, changes: Changes) = change(context, changes, places)

    /** What a file changed about the nodes. This part comes at once, so that its other sections find the new names. */
    fun applyWhatIsPutBack(context: Context, changes: Changes) = change(context, changes, places.filter { it.isPutBack })

    /** The other part, once the import has worked. */
    fun applyTheRest(context: Context, changes: Changes) = change(context, changes, places.filterNot { it.isPutBack })

    private fun change(context: Context, changes: Changes, places: List<Place>) {
        val app = AppContainer.get(context)
        changes.gone.map { it.copy(hostname = it.hostname.trim()) }.filter { it.hostname.isNotEmpty() }
            .forEach { node -> eachPlace(places, "remove") { it.remove(app, node) } }
        val names = changes.names.map { (from, to) -> from.trim() to to.trim() }
            .filter { (from, to) -> from.isNotEmpty() && to.isNotEmpty() && !from.equals(to, ignoreCase = true) }
        oneAfterTheOther(names).forEach { (from, to) -> eachPlace(places, "rename") { it.rename(app, from, to) } }
    }

    /** Nodes that change names with each other go through a name that no node has. */
    internal fun oneAfterTheOther(names: List<Pair<String, String>>): List<Pair<String, String>> {
        val old = names.map { it.first.lowercase() }.toSet()
        if (names.none { it.second.lowercase() in old }) return names
        val between = names.map { (_, to) -> "$to ${NodeIds.create()}" }
        return names.mapIndexed { i, (from, _) -> from to between[i] } + names.mapIndexed { i, (_, to) -> between[i] to to }
    }

    /** A file gave the node another ID, the one it has on the other phone. */
    fun changeId(context: Context, from: String, to: String) {
        if (from.isEmpty() || to.isEmpty() || from == to) return
        val prefs = AppContainer.get(context).securityPreferences
        prefs.sshServerAddresses.move(from, to)
        NodeNamesInConfig.changeId(prefs, from, to)
    }

    /** One place that fails must not keep the others from being done. */
    private fun eachPlace(places: List<Place>, what: String, action: (Place) -> Unit) = places.forEach { place ->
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

    /** Another server that gets this name must not be compared with it, and must not get its password. */
    private fun forgetInMemory(name: String) {
        NodeProbeScriptBuilder.clearHost(name)
        SshEngine.pool.identity.resolver.clearAdHocPassword(name)
    }
}
