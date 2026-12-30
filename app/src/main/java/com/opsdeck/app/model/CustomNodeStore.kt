package com.opsdeck.app.model

import com.google.gson.reflect.TypeToken
import com.opsdeck.app.config.ConfigDeviceBridge
import com.opsdeck.app.config.StableIds
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/** The nodes the user added or changed. Every change goes through [update], so two at the same time both count. */
internal object CustomNodeStore {
    private const val WHAT = "nodes"
    private val OLD_IDS_TYPE = object : TypeToken<Map<String, String?>>() {}.type
    private val lock = ReentrantLock()

    /**
     * When the list itself is lost, the nodes of the last refresh take its place. Nodes saved by a version up to
     * 1.1.0-rc.19 get their ID here, once. It is only added to them, so that version can still read the list.
     */
    fun load(prefs: SecurityPreferences): List<FleetNode> = lock.withLock {
        val raw = prefs.customNodesJson
        val saved = SavedJson.read<List<FleetNode?>>(raw, FleetDataRepository.FLEET_NODE_LIST_TYPE, WHAT) {
            prefs.nonSecretStore.keepBrokenNodes(it)
        }
        val entries = saved.value ?: if (saved.isDamaged) loadCached(prefs) else emptyList()
        val nodes = entries.mapNotNull { FleetDataRepository.sanitizeDecodedNode(it) }
        val withIds = withIds(prefs, nodes, FleetInventory.INITIAL_NODES, saved.isDamaged)
        // A text that cannot be read completely stays until the user changes something
        if (withIds != nodes && !saved.isDamaged) {
            if (nodes.size < entries.size) prefs.nonSecretStore.keepBrokenNodes(raw)
            save(prefs, withIds)
        }
        withIds
    }

    private fun loadCached(prefs: SecurityPreferences): List<FleetNode?> = try {
        FleetDataRepository.gson.fromJson<List<FleetNode?>>(prefs.cachedNodesJson, FleetDataRepository.FLEET_NODE_LIST_TYPE).orEmpty()
    } catch (e: Exception) {
        SafeLog.w("CustomNodeStore", "No nodes from the last refresh", e)
        emptyList()
    }

    /** While the list is damaged nothing is saved, so the IDs come from the names then: they have to be the same next time. */
    private fun withIds(prefs: SecurityPreferences, nodes: List<FleetNode>, builtIn: List<FleetNode>, isDamaged: Boolean): List<FleetNode> {
        val oldIds by lazy { oldIds(prefs) }
        return NodeIds.complete(nodes, builtIn) { name ->
            oldIds["node:" + name.lowercase()] ?: if (isDamaged) StableIds.forNode(name) else null
        }
    }

    /** The IDs that nodes had in the last import, by name. */
    private fun oldIds(prefs: SecurityPreferences): Map<String, String?> = try {
        FleetDataRepository.gson.fromJson<Map<String, String?>>(prefs.getConfigValue(ConfigDeviceBridge.KEY_IDS), OLD_IDS_TYPE).orEmpty()
    } catch (e: com.google.gson.JsonParseException) {
        SafeLog.w("CustomNodeStore", "No IDs from earlier imports", e)
        emptyMap()
    }

    private fun save(prefs: SecurityPreferences, nodes: List<FleetNode>) {
        prefs.customNodesJson = FleetDataRepository.gson.toJson(nodes)
    }

    /** [builtIn] are the nodes of the catalog that counts afterwards. */
    fun update(
        prefs: SecurityPreferences,
        builtIn: List<FleetNode> = FleetInventory.INITIAL_NODES,
        change: (List<FleetNode>) -> List<FleetNode>
    ) = lock.withLock {
        save(prefs, withIds(prefs, change(load(prefs)), builtIn, isDamaged = false))
    }

    /** Adds [node], or puts it in the place of the one that it is. */
    fun put(prefs: SecurityPreferences, node: FleetNode) =
        update(prefs) { nodes -> nodes.filterNot { it.isSameNode(node) || it.hostname.equals(node.hostname, ignoreCase = true) } + node }
}
