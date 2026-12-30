package com.opsdeck.app.model

import android.content.Context

/** Adding, renaming and removing nodes: the saved list of the user, the live list of [FleetStore] and what belongs to a node. */
internal object OwnNodes {

    /** The nodes as they are on the disk: those of the catalog and those of the user, each with its last numbers. */
    fun readSaved(context: Context): List<FleetNode> {
        val catalog = com.opsdeck.app.config.AppCatalog.current
        val prefs = AppContainer.get(context).securityPreferences
        val cached = readCached(prefs).associateBy { it.hostname.lowercase() }
        val own = CustomNodeStore.load(prefs)
        val ownByName = own.associateBy { it.hostname.lowercase() }

        val builtIn = FleetInventory.INITIAL_NODES.map { base ->
            val key = base.hostname.lowercase()
            val node = ownByName[key]?.let { FleetTelemetryMerger.overlayCustomConfig(cached[key], it) } ?: cached[key] ?: base
            val fixup = catalog.nodes.tailscaleIpFixups.firstOrNull { f ->
                f.hostname.equals(node.hostname, ignoreCase = true) && f.replacementIp.isNotBlank() &&
                    f.staleIps.any { stale -> stale == node.tailscaleIp || (stale.isBlank() && node.tailscaleIp.isBlank()) }
            }
            if (fixup != null) node.copy(tailscaleIp = fixup.replacementIp) else node
        }
        val builtInKeys = FleetInventory.BASE_HOSTNAME_KEYS
        return builtIn + own
            .filter { it.hostname.lowercase() !in builtInKeys }
            .distinctBy { it.hostname.lowercase() }
            .map { FleetTelemetryMerger.overlayCustomConfig(cached[it.hostname.lowercase()], it) }
    }

    private fun readCached(prefs: SecurityPreferences): List<FleetNode> = try {
        JsonCodecs.default.fromJson<List<FleetNode?>>(prefs.cachedNodesJson, FleetDataRepository.FLEET_NODE_LIST_TYPE).orEmpty()
            .mapNotNull { FleetTelemetryMerger.sanitizeDecodedNode(it) }
    } catch (e: Exception) {
        SafeLog.w("OwnNodes", "No numbers from the last check", e)
        emptyList()
    }

    fun writeCache(context: Context, nodes: List<FleetNode>) = try {
        AppContainer.get(context).securityPreferences.cachedNodesJson = JsonCodecs.default.toJson(nodes)
    } catch (e: Exception) {
        SafeLog.w("OwnNodes", "Could not save the numbers of the nodes", e)
    }

    /** Adds [node], or gives the one with its name these settings. Its numbers stay. */
    fun put(context: Context, node: FleetNode) {
        if (node.hostname.isBlank()) return
        val app = AppContainer.get(context)
        CustomNodeStore.put(app.securityPreferences, node)
        app.fleetStore.update { nodes ->
            if (nodes.none { it.hostname.equals(node.hostname, ignoreCase = true) }) nodes + node
            else nodes.map { if (it.hostname.equals(node.hostname, ignoreCase = true)) FleetTelemetryMerger.overlayCustomConfig(it, node) else it }
        }
    }

    /** Nodes from a file: one that is known gets the values of the file, the others are added. */
    fun importAll(context: Context, imported: List<FleetNode>) {
        fun merge(current: List<FleetNode>, added: List<FleetNode>): List<FleetNode> {
            val byName = imported.associateBy { it.hostname.lowercase() }
            val names = current.map { it.hostname.lowercase() }.toSet()
            return current.map { byName[it.hostname.lowercase()] ?: it } + added.filter { it.hostname.lowercase() !in names }
        }
        val app = AppContainer.get(context)
        CustomNodeStore.update(app.securityPreferences) { nodes ->
            merge(nodes, imported.filterNot { FleetDataRepository.isBuiltInNode(it.hostname) })
        }
        app.fleetStore.update { merge(it, imported) }
        app.fleetStore.save()
    }

    /** [prior] becomes [renamed], with everything this phone keeps under its name. */
    fun rename(context: Context, prior: FleetNode, renamed: FleetNode) {
        val app = AppContainer.get(context)
        fun isOneOfThem(node: FleetNode) =
            node.hostname.equals(prior.hostname, ignoreCase = true) || node.hostname.equals(renamed.hostname, ignoreCase = true)
        CustomNodeStore.update(app.securityPreferences) { nodes -> nodes.filterNot(::isOneOfThem) + renamed }
        app.fleetStore.update { nodes ->
            val known = nodes.firstOrNull { it.hostname.equals(renamed.hostname, ignoreCase = true) }
            val at = nodes.indexOfFirst(::isOneOfThem)
            val rest = nodes.filterNot(::isOneOfThem)
            val node = known?.let { FleetTelemetryMerger.overlayCustomConfig(it, renamed) } ?: renamed
            if (at < 0) rest + node else rest.toMutableList().apply { add(at, node) }
        }
        app.fleetStore.save()
        if (prior.hostname.equals(renamed.hostname, ignoreCase = true)) return
        NodeData.rename(context, prior.hostname, renamed.hostname)
        app.securityPreferences.removeHostSshOverride(prior.hostname)
    }

    /**
     * Removes a node of the user with everything this phone keeps under its name, and ends its SSH session. One of the
     * catalog only gets the settings of the catalog back.
     */
    fun remove(context: Context, hostname: String): List<FleetNode> {
        val name = hostname.trim()
        val app = AppContainer.get(context)
        var removed: FleetNode? = null
        CustomNodeStore.update(app.securityPreferences) { nodes ->
            removed = nodes.find { it.hostname.equals(name, ignoreCase = true) }
            nodes.filterNot { it.hostname.equals(name, ignoreCase = true) }
        }
        app.securityPreferences.removeHostSshOverride(name)
        if (FleetDataRepository.isBuiltInNode(name)) {
            app.securityPreferences.sshServerAddresses.forget(name)
            app.fleetStore.reload()
        } else {
            app.fleetStore.update { nodes -> nodes.filterNot { it.hostname.equals(name, ignoreCase = true) } }
            app.fleetStore.save()
            NodeData.remove(context, name)
        }
        removed?.let { SshConnectionManager.disconnectNode(it, "custom_node_removed") }
        return app.fleetStore.load()
    }
}
