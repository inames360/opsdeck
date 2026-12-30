package com.opsdeck.app.model

import java.util.concurrent.ConcurrentHashMap

/** SSH channel-open round trip per server, measured on the shared session instead of a separate TCP probe. */
internal class SshRoundTrips {
    private val latestMs = ConcurrentHashMap<String, Long>()

    val size: Int get() = latestMs.size

    /** Null before the first command on the session of [node]. */
    fun lastMs(node: FleetNode): Long? = latestMs[SshConnectionManager.keyFor(node)]

    fun record(node: FleetNode, ms: Long) {
        val key = SshConnectionManager.keyFor(node)
        if (latestMs.size >= MAX_ENTRIES && !latestMs.containsKey(key)) {
            val iterator = latestMs.keys.iterator()
            while (latestMs.size >= MAX_ENTRIES && iterator.hasNext()) {
                iterator.next()
                iterator.remove()
            }
        }
        latestMs[key] = ms
    }

    companion object {
        const val MAX_ENTRIES = 64
    }
}
