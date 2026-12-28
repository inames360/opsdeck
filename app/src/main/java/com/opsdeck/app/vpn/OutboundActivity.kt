package com.opsdeck.app.vpn

/** Bytes of one outbound since the last sample. */
data class OutboundBytes(val received: Long = 0L, val sent: Long = 0L)

/**
 * What the traffic of the apps says about the servers of the running core. A server that just answered need not be
 * tested, and one that leaves the apps without an answer is tested now instead of at the next interval.
 *
 * The bytes come from the samples that show the speed and new connections from the log that is read for the blocked
 * sites, so this costs no timer and no packet. Both are needed: while a server cannot be reached at all, the core counts
 * no bytes, and a connection that breaks later sends bytes without a new connection.
 */
internal object OutboundActivity {
    private class Track {
        /** Since when the apps wait for an answer; 0 = nothing is open. */
        var waitingSinceMs = 0L
        var unanswered = 0L
        var lastAnswerMs = 0L
        var lastAlarmMs = 0L
        var isAlarmOpen = false
        var falseAlarms = 0
    }

    private val tracks = HashMap<String, Track>()

    /** Called with the outbound that leaves the apps without an answer, on the thread of the sample. */
    @Volatile
    var onStall: ((tag: String) -> Unit)? = null

    private fun nowMs() = XrayCoreBridge.monotonicNowMs()

    /** Another core or another network: what was seen before says nothing any more. */
    @Synchronized
    fun clear() = tracks.clear()

    /** An app opened a connection through [tag]. */
    @Synchronized
    fun onConnection(tag: String, nowMs: Long = nowMs()) {
        val track = tracks.getOrPut(tag) { Track() }
        if (track.waitingSinceMs == 0L) track.waitingSinceMs = nowMs
    }

    /** [bytes] of a few seconds. Outbounds that are missing had none. */
    fun onSample(bytes: Map<String, OutboundBytes>, nowMs: Long = nowMs()) {
        val stalled = synchronized(this) {
            bytes.forEach { (tag, count) ->
                if (count.received <= 0L && count.sent <= 0L) return@forEach
                val track = tracks.getOrPut(tag) { Track() }
                if (count.received > 0L) {
                    answered(track, nowMs)
                } else {
                    track.unanswered += count.sent
                    // Closing an idle connection sends a few bytes too, and those get no answer
                    if (track.unanswered >= MIN_REQUEST_BYTES && track.waitingSinceMs == 0L) track.waitingSinceMs = nowMs
                }
            }
            tracks.filterValues { isStalled(it, nowMs) }.onEach { (_, track) ->
                track.lastAlarmMs = nowMs
                track.isAlarmOpen = true
                forget(track)
            }.keys.toList()
        }
        stalled.forEach { onStall?.invoke(it) }
    }

    /** The samples stopped for a while, for example with the screen off: nobody knows what happened meanwhile. */
    @Synchronized
    fun onSamplesPaused() = tracks.values.forEach { forget(it) }

    /** The result of a real test through [tag]. */
    @Synchronized
    fun onTested(tag: String, works: Boolean, nowMs: Long = nowMs()) {
        val track = tracks.getOrPut(tag) { Track() }
        if (track.isAlarmOpen) track.falseAlarms = if (works) track.falseAlarms + 1 else 0
        track.isAlarmOpen = false
        // The test itself was an open connection, so a failed one must not count as an app that waits
        if (works) answered(track, nowMs) else forget(track)
    }

    /** False while the traffic itself shows that [tag] works, or nobody used it since it last did. */
    @Synchronized
    fun needsTest(tag: String, maxAgeMs: Long, nowMs: Long = nowMs()): Boolean {
        val track = tracks[tag] ?: return true
        return track.lastAnswerMs == 0L || track.waitingSinceMs > 0L || nowMs - track.lastAnswerMs >= maxAgeMs
    }

    /** True while an app waits, so the samples do not slow down although no byte moves. */
    @Synchronized
    fun isAnyWaiting(): Boolean = tracks.values.any { it.waitingSinceMs > 0L }

    private fun answered(track: Track, nowMs: Long) {
        forget(track)
        track.lastAnswerMs = nowMs
    }

    private fun forget(track: Track) {
        track.waitingSinceMs = 0L
        track.unanswered = 0L
        track.lastAnswerMs = 0L
    }

    /** A site that never answers looks like a server that does not, so false alarms make the next one wait longer. */
    private fun isStalled(track: Track, nowMs: Long): Boolean =
        track.waitingSinceMs > 0L && nowMs - track.waitingSinceMs >= STALL_MS &&
            (track.lastAlarmMs == 0L || nowMs - track.lastAlarmMs >= (ALARM_GAP_MS shl track.falseAlarms.coerceAtMost(MAX_GAP_DOUBLINGS)))

    internal const val STALL_MS = 8_000L
    internal const val ALARM_GAP_MS = 2 * 60_000L
    private const val MAX_GAP_DOUBLINGS = 3
    internal const val MIN_REQUEST_BYTES = 1_000L
}
