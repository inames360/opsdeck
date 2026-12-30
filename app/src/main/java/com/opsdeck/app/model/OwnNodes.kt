package com.opsdeck.app.model

import android.content.Context

/** Adding, renaming and removing nodes: the saved list of the user, the live list of [FleetStore] and what belongs to a node. */
internal object OwnNodes {

    /** The nodes as they are on the disk: those of the catalog and those of the user, each with its last numbers. */
    fun readSaved(context: Context): List<FleetNode> {
        val catalog = com.opsdeck.app.config.AppCatalog.current
        val prefs = AppContainer.get(context).securityPreferences
        val own = CustomNodeStore.load(prefs)
        val catalogNodes = FleetInventory.INITIAL_NODES
        val ownIndex = NodeIndex(own)
        val all = NodeIndex(catalogNodes + own)
        val cached = NodeIndex(readCached(prefs))
        fun withLastNumbers(node: FleetNode) = FleetTelemetryMerger.overlayCustomConfig(cached.findLoosely(node, all), node)

        val builtIn = catalogNodes.map { base ->
            val node = withLastNumbers(ownIndex.find(base) ?: base)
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
            .map(::withLastNumbers)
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

    /**
     * Adds [node], or gives the node that it is these settings. Its numbers stay. Returns the node as it is called now:
     * it can have a new name since [node] was read.
     */
    fun put(context: Context, node: FleetNode): FleetNode {
        if (node.hostname.isBlank()) return node
        val app = AppContainer.get(context)
        val nodes = app.fleetStore.load()
        val known = nodes.firstOrNull { it.id.isNotEmpty() && it.id == node.id }
            ?: nodes.firstOrNull { it.hostname.equals(node.hostname, ignoreCase = true) }
        val saved = when {
            known == null -> node.copy(id = node.id.ifEmpty { NodeIds.create() })
            known.hostname.equals(node.hostname, ignoreCase = true) -> node.copy(id = known.id)
            else -> node.copy(hostname = known.hostname)
        }
        CustomNodeStore.put(app.securityPreferences, saved)
        app.fleetStore.update { current ->
            if (current.none(saved::isSameNode)) current + saved
            else current.map { if (it.isSameNode(saved)) FleetTelemetryMerger.overlayCustomConfig(it, saved) else it }
        }
        return saved
    }

    /** Nodes from a file: one that is known by its ID, or else by its name, gets the values of the file. The others are added. */
    fun importAll(context: Context, imported: List<FleetNode>) {
        val app = AppContainer.get(context)
        val here = app.fleetStore.load()
        val plan = NodeImportPlan.of(
            phone = here.map { NodeImportPlan.Known(it.id, it.hostname, FleetDataRepository.isBuiltInNode(it.hostname)) },
            file = imported.map { NodeImportPlan.Known(it.id, it.hostname) },
            keepsBuiltIn = true
        )
        val arrivals = plan.arrivals.mapIndexed { i, arrival -> imported[i].copy(id = arrival.id, hostname = arrival.name) }
        // By the ID that the node had here
        val changed = plan.arrivals.withIndex().mapNotNull { (i, arrival) -> arrival.known?.let { here[it].id to arrivals[i] } }.toMap() +
            plan.moved.map { (place, name) -> here[place].id to here[place].copy(hostname = name) }
        val new = arrivals.filterIndexed { i, _ -> plan.arrivals[i].known == null }
        val afterwards = (changed.values + new).associateBy { it.id }
        fun merge(nodes: List<FleetNode>): List<FleetNode> {
            val merged = nodes.map { changed[it.id] ?: afterwards[it.id] ?: it }
            val ids = merged.map { it.id }.toSet()
            return merged + afterwards.values.filter { it.id !in ids }
        }
        CustomNodeStore.update(app.securityPreferences, change = ::merge)
        changed.forEach { (id, node) -> NodeData.changeId(context, id, node.id) }
        val names = changed.mapNotNull { (id, node) ->
            here.first { it.id == id }.hostname.takeIf { !it.equals(node.hostname, ignoreCase = true) }?.let { it to node.hostname }
        }
        NodeData.change(context, NodeData.Changes(names))
        app.fleetStore.update(::merge)
        app.fleetStore.save()
    }

    /** [prior] becomes [renamed], with everything this phone keeps under its name. */
    fun rename(context: Context, prior: FleetNode, renamed: FleetNode) {
        val app = AppContainer.get(context)
        val saved = renamed.copy(id = prior.id.ifEmpty { app.fleetStore.load().firstOrNull(prior::isSameNode)?.id ?: NodeIds.create() })
        fun isOneOfThem(node: FleetNode) = node.isSameNode(saved) ||
            node.hostname.equals(prior.hostname, ignoreCase = true) || node.hostname.equals(saved.hostname, ignoreCase = true)
        CustomNodeStore.update(app.securityPreferences) { nodes -> nodes.filterNot(::isOneOfThem) + saved }
        app.fleetStore.update { nodes ->
            val known = nodes.firstOrNull { it.hostname.equals(saved.hostname, ignoreCase = true) }
            val at = nodes.indexOfFirst(::isOneOfThem)
            val rest = nodes.filterNot(::isOneOfThem)
            val node = known?.let { FleetTelemetryMerger.overlayCustomConfig(it, saved) } ?: saved
            if (at < 0) rest + node else rest.toMutableList().apply { add(at, node) }
        }
        app.fleetStore.save()
        if (prior.hostname.equals(renamed.hostname, ignoreCase = true)) return
        NodeData.rename(context, prior.hostname, renamed.hostname)
    }

    /**
     * Removes a node of the user with everything this phone keeps for it, and ends its SSH session. One of the
     * catalog only gets the settings of the catalog back.
     */
    fun remove(context: Context, hostname: String): List<FleetNode> {
        val name = hostname.trim()
        val app = AppContainer.get(context)
        val listed = app.fleetStore.load().firstOrNull { it.hostname.equals(name, ignoreCase = true) }
        var saved: FleetNode? = null
        CustomNodeStore.update(app.securityPreferences) { nodes ->
            saved = nodes.find { it.hostname.equals(name, ignoreCase = true) }
            nodes.filterNot { it.hostname.equals(name, ignoreCase = true) }
        }
        val node = listed ?: saved ?: FleetNode(hostname = name)
        if (FleetDataRepository.isBuiltInNode(name)) {
            app.securityPreferences.removeHostSshOverride(name)
            app.securityPreferences.sshServerAddresses.forget(node)
            app.fleetStore.reload()
        } else {
            app.fleetStore.update { nodes -> nodes.filterNot { it.hostname.equals(name, ignoreCase = true) } }
            app.fleetStore.save()
            NodeData.remove(context, node)
        }
        saved?.let { app.ssh.disconnectNode(it, "custom_node_removed") }
        return app.fleetStore.load()
    }
}
