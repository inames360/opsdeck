package com.opsdeck.app.model

/** What is known about the server behind a new connection. Its SSH key is compared with the one saved for [previousHost]. */
internal class SshKnownServer(
    /** The known_hosts name under which this server was logged in to last, or null. */
    val previousHost: String?,
    /** Called with the known_hosts name once a login worked. */
    val onLoggedIn: (String) -> Unit
)

/**
 * The address each server was last logged in to. Saved keys belong to an address, so without this a server that moves
 * to a new IP would be trusted there without a look at its key.
 *
 * It is kept for the server, by the ID of its node, so a new name or a new address changes nothing. A second entry under the
 * name serves a node that has no ID yet, and versions up to 1.1.0-rc.19. The public address, the Tailscale address and
 * every port are kept apart, because each can lead to another SSH server.
 */
class SshServerAddresses(private val read: () -> String, private val write: (String) -> Unit) {

    /** [slots] of one server, the first one that is known counts. */
    @Synchronized
    fun previous(slots: List<String>): String? = load().let { all -> slots.firstNotNullOfOrNull { all[it] } }

    @Synchronized
    fun remember(slots: List<String>, host: String) {
        val all = load()
        if (slots.all { all[it] == host }) return
        slots.forEach { slot ->
            all.remove(slot)
            all[slot] = host
        }
        while (all.size > MAX_ENTRIES) all.remove(all.keys.first())
        save(all)
    }

    /** The entries of a name or an ID go to another one. */
    @Synchronized
    fun move(from: String, to: String) {
        val all = load()
        val moved = all.filterKeys { ownerOf(it) == from.trim().lowercase() }
        if (moved.isEmpty()) return
        all.keys.removeAll(moved.keys)
        moved.forEach { (slot, host) -> all[to.trim().lowercase() + slot.substring(ownerOf(slot).length)] = host }
        save(all)
    }

    /** A server added later under the same name is another one. */
    @Synchronized
    fun forget(node: FleetNode) {
        val owners = setOf(node.id, node.hostname.trim().lowercase())
        val all = load()
        if (all.keys.removeAll { ownerOf(it) in owners }) save(all)
    }

    internal fun knownServer(node: FleetNode, host: String, port: Int): SshKnownServer {
        val slots = slotsOf(node, host, port)
        return SshKnownServer(previous(slots)) { remember(slots, it) }
    }

    private fun load(): LinkedHashMap<String, String> = runCatching {
        JsonCodecs.compact.fromJson<LinkedHashMap<String, String>>(read(), MAP_TYPE)
    }.getOrNull() ?: LinkedHashMap()

    private fun save(all: Map<String, String>) = write(JsonCodecs.compact.toJson(all))

    companion object {
        private const val MAX_ENTRIES = 600
        private val MAP_TYPE = object : com.google.gson.reflect.TypeToken<LinkedHashMap<String, String>>() {}.type

        fun slotsOf(node: FleetNode, host: String, port: Int): List<String> {
            val network = if (host.equals(node.tailscaleIp, ignoreCase = true)) "tailscale" else "public"
            return listOf(node.id, node.hostname.trim().lowercase()).filter { it.isNotEmpty() }.map { "$it|$network|$port" }
        }

        private fun ownerOf(slot: String): String = slot.substringBeforeLast('|').substringBeforeLast('|')
    }
}
