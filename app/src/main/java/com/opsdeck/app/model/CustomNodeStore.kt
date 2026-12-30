package com.opsdeck.app.model

import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/** The nodes the user added or changed. Every change goes through [update], so two at the same time both count. */
internal object CustomNodeStore {
    private const val WHAT = "nodes"
    private val lock = ReentrantLock()

    /** When the list itself is lost, the nodes of the last refresh take its place. */
    fun load(prefs: SecurityPreferences): List<FleetNode> {
        val saved = SavedJson.read<List<FleetNode?>>(prefs.customNodesJson, FleetDataRepository.FLEET_NODE_LIST_TYPE, WHAT) {
            prefs.nonSecretStore.keepBrokenNodes(it)
        }
        val nodes = saved.value ?: if (saved.isDamaged) loadCached(prefs) else emptyList()
        return nodes.mapNotNull { FleetDataRepository.sanitizeDecodedNode(it) }
    }

    private fun loadCached(prefs: SecurityPreferences): List<FleetNode?> = try {
        FleetDataRepository.gson.fromJson<List<FleetNode?>>(prefs.cachedNodesJson, FleetDataRepository.FLEET_NODE_LIST_TYPE).orEmpty()
    } catch (e: Exception) {
        SafeLog.w("CustomNodeStore", "No nodes from the last refresh", e)
        emptyList()
    }

    fun update(prefs: SecurityPreferences, change: (List<FleetNode>) -> List<FleetNode>) = lock.withLock {
        prefs.customNodesJson = FleetDataRepository.gson.toJson(change(load(prefs)))
    }

    /** Adds [node], or puts it in the place of the one with its name. */
    fun put(prefs: SecurityPreferences, node: FleetNode) =
        update(prefs) { nodes -> nodes.filterNot { it.hostname.equals(node.hostname, ignoreCase = true) } + node }
}
