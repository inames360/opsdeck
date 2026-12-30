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
 * The public address, the Tailscale address and every port are kept apart, because each can lead to another SSH server.
 */
class SshServerAddresses(private val read: () -> String, private val write: (String) -> Unit) {

    @Synchronized
    fun previous(slot: String): String? = load()[slot]

    @Synchronized
    fun remember(slot: String, host: String) {
        val all = load()
        if (all[slot] == host) return
        all.remove(slot)
        all[slot] = host
        while (all.size > MAX_ENTRIES) all.remove(all.keys.first())
        save(all)
    }

    @Synchronized
    fun rename(from: String, to: String) {
        val all = load()
        val moved = all.filterKeys { nameOf(it) == from.trim().lowercase() }
        if (moved.isEmpty()) return
        all.keys.removeAll(moved.keys)
        moved.forEach { (slot, host) -> all[to.trim().lowercase() + slot.substring(nameOf(slot).length)] = host }
        save(all)
    }

    /** A server added later under the same name is another one. */
    @Synchronized
    fun forget(hostname: String) {
        val all = load()
        if (all.keys.removeAll { nameOf(it) == hostname.trim().lowercase() }) save(all)
    }

    private fun load(): LinkedHashMap<String, String> = runCatching {
        JsonCodecs.compact.fromJson<LinkedHashMap<String, String>>(read(), MAP_TYPE)
    }.getOrNull() ?: LinkedHashMap()

    private fun save(all: Map<String, String>) = write(JsonCodecs.compact.toJson(all))

    companion object {
        private const val MAX_ENTRIES = 300
        private val MAP_TYPE = object : com.google.gson.reflect.TypeToken<LinkedHashMap<String, String>>() {}.type

        fun slotOf(node: FleetNode, host: String, port: Int): String {
            val network = if (host.equals(node.tailscaleIp, ignoreCase = true)) "tailscale" else "public"
            return "${node.hostname.trim().lowercase()}|$network|$port"
        }

        private fun nameOf(slot: String): String = slot.substringBeforeLast('|').substringBeforeLast('|')

        internal fun knownServer(node: FleetNode, host: String, port: Int): SshKnownServer? {
            val context = SshRuntimeContext.appContext ?: return null
            val addresses = AppContainer.get(context).securityPreferences.sshServerAddresses
            val slot = slotOf(node, host, port)
            return SshKnownServer(addresses.previous(slot)) { addresses.remember(slot, it) }
        }
    }
}
