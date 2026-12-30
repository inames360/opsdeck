package com.opsdeck.app.model

/** What happened to the connections lately, for diagnostics and tests. Never contains credentials. */
internal class SshEventLog {
    private val events = ArrayDeque<String>()

    fun add(event: String, detail: String) {
        val line = "$event $detail"
        synchronized(events) {
            events.addLast("${System.currentTimeMillis()} $line")
            while (events.size > MAX_EVENTS) events.removeFirst()
        }
        when (event) {
            "SSH_CONNECT_FAILED", "SSH_RETRY", "SSH_THROTTLED", "SSH_BACKOFF_ACTIVE" -> SafeLog.w(TAG, line)
            else -> SafeLog.i(TAG, line)
        }
    }

    /** Oldest first. */
    fun recent(): List<String> = synchronized(events) { events.toList() }

    private companion object {
        const val TAG = "SshConn"
        const val MAX_EVENTS = 200
    }
}
