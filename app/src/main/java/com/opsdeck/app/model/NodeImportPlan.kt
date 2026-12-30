package com.opsdeck.app.model

import com.opsdeck.app.config.StableIds

/**
 * Which node of this phone each node of a file is: the one with its ID, else the one with its name, else a new one. It
 * also settles the ID and the name of each, so that no two nodes have the same afterwards.
 */
internal class NodeImportPlan private constructor(
    /** One for each node of the file, in its order. */
    val arrivals: List<Arrival>,
    /**
     * Nodes of this phone that the file does not have, but whose name it gives to another node, with the name they get
     * instead. The rest of the file means its own node by that name.
     */
    val moved: Map<Int, String>
) {
    class Known(val id: String, val name: String, val isBuiltIn: Boolean = false)

    /** [known] is the place of the node on this phone, or null for a new one. */
    class Arrival(val known: Int?, val id: String, val name: String)

    companion object {
        /** [keepsBuiltIn]: the file does not change the catalog, so its nodes keep their name and their ID. */
        fun of(phone: List<Known>, file: List<Known>, keepsBuiltIn: Boolean = false): NodeImportPlan {
            val idsInFile = file.map { NodeIds.fromFile(it.id, it.name) }
            val known = whichIsWhich(phone, file, idsInFile)
            val left = phone.indices - known.filterNotNull().toSet()
            fun isKept(place: Int?) = keepsBuiltIn && place != null && phone[place].isBuiltIn

            val takenIds = left.map { phone[it].id }.toHashSet()
            val ids = file.indices.map { i ->
                val own = known[i]?.let { phone[it].id }.orEmpty()
                val fixed = if (file[i].isBuiltIn) StableIds.forNode(file[i].name) else ""
                val inOrder = if (isKept(known[i])) listOf(own) else listOf(idsInFile[i], own, fixed)
                inOrder.firstOrNull { it.isNotEmpty() && takenIds.add(it) } ?: NodeIds.create()
            }

            val allNames = (phone + file).map { keyOf(it.name) }.toSet()
            val takenNames = phone.indices.filter(::isKept).map { keyOf(phone[it].name) }.toHashSet()
            fun freeName(name: String) =
                generateSequence(2) { it + 1 }.map { "$name-$it" }.first { keyOf(it) !in allNames && takenNames.add(keyOf(it)) }

            val names = file.indices.map { i ->
                val place = known[i]
                when {
                    place != null && isKept(place) -> phone[place].name
                    takenNames.add(keyOf(file[i].name)) -> file[i].name
                    else -> freeName(file[i].name)
                }
            }
            return NodeImportPlan(
                arrivals = file.indices.map { Arrival(known[it], ids[it], names[it]) },
                moved = left.filter { !isKept(it) && !takenNames.add(keyOf(phone[it].name)) }.associateWith { freeName(phone[it].name) }
            )
        }

        /** The IDs of all come first, because a name can have gone from one node to another. */
        private fun whichIsWhich(phone: List<Known>, file: List<Known>, idsInFile: List<String>): List<Int?> {
            val byId = phone.indices.filter { phone[it].id.isNotEmpty() }.associateBy { phone[it].id }
            val byName = phone.indices.associateBy { keyOf(phone[it].name) }
            val claimed = HashSet<Int>()
            val sameId = idsInFile.map { id -> byId[id]?.takeIf(claimed::add) }
            return file.mapIndexed { i, node -> sameId[i] ?: byName[keyOf(node.name)]?.takeIf(claimed::add) }
        }

        private fun keyOf(name: String): String = name.trim().lowercase()
    }
}
