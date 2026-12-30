package com.opsdeck.app.model

import com.opsdeck.app.config.StableIds
import java.util.UUID

/** The IDs of the nodes. A name can change and can be given to another server later, an ID never. */
internal object NodeIds {
    private const val MAX_LENGTH = 100

    fun create(): String = UUID.randomUUID().toString()

    /** Blank for a text that cannot be an ID. */
    fun clean(id: String?): String =
        id.orEmpty().trim().lowercase().takeIf { text -> text.length <= MAX_LENGTH && text.none { it.isISOControl() } }.orEmpty()

    /** The ID that a file gives a node, or blank. Versions up to 1.1.0-rc.17 made it from the name, so it said nothing more. */
    fun fromFile(id: String?, hostname: String): String = clean(id).takeIf { it != StableIds.forNode(hostname) }.orEmpty()

    /** The built-in nodes. Theirs come from the catalog, so the next version of the app still knows them. */
    fun forCatalog(nodes: List<FleetNode>): List<FleetNode> {
        val taken = HashSet<String>()
        return nodes.map { node ->
            val own = clean(node.id).takeIf { it.isNotEmpty() && taken.add(it) }
            node.copy(id = own ?: StableIds.forNode(node.hostname).also { taken.add(it) })
        }
    }

    /**
     * Gives an ID to each of [nodes] that has none. No two of them share one: the first keeps it and the next gets a new
     * one. A node of the catalog has the ID of [builtIn]. [remembered] is where older versions noted the ID of a name.
     */
    fun complete(nodes: List<FleetNode>, builtIn: List<FleetNode>, remembered: (hostname: String) -> String?): List<FleetNode> {
        val fixed = builtIn.associate { it.hostname.trim().lowercase() to it.id }
        val taken = fixed.values.toHashSet()
        // All that have one first, or a node without could take the ID of one further down
        val kept = nodes.map { node -> fixed[node.hostname.trim().lowercase()] ?: clean(node.id).takeIf { it.isNotEmpty() && taken.add(it) } }
        return nodes.mapIndexed { index, node ->
            val id = kept[index] ?: clean(remembered(node.hostname)).takeIf { it.isNotEmpty() && taken.add(it) } ?: create()
            if (id == node.id) node else node.copy(id = id)
        }
    }
}

/** By what a list, a sheet or a result knows this node. */
internal val FleetNode.key: String get() = id.ifEmpty { hostname.trim().lowercase() }

/** The same server in another list. The name counts only while one of the two has no ID. */
internal fun FleetNode.isSameNode(other: FleetNode): Boolean =
    if (id.isNotEmpty() && other.id.isNotEmpty()) id == other.id else hostname.equals(other.hostname, ignoreCase = true)

/** [isSameNode] for a whole list. */
internal class NodeIndex(nodes: List<FleetNode>) {
    private val byId = nodes.filter { it.id.isNotEmpty() }.associateBy { it.id }
    private val byName = nodes.associateBy { it.hostname.lowercase() }

    fun find(node: FleetNode): FleetNode? =
        byId[node.id] ?: byName[node.hostname.lowercase()]?.takeIf { it.id.isEmpty() || node.id.isEmpty() }

    /** Like [find], but a node with this name counts too when its ID belongs to none of [others]. */
    fun findLoosely(node: FleetNode, others: NodeIndex): FleetNode? =
        find(node) ?: byName[node.hostname.lowercase()]?.takeIf { it.id !in others.byId }
}
