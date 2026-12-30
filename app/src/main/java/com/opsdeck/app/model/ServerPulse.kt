package com.opsdeck.app.model

/**
 * Finds out whether the server still answers. A question that the phone could send says nothing: the socket of a dead
 * connection stays open for minutes. Only bytes that come back count.
 */
internal class ServerPulse(private val answerTimeoutMs: Long = 10_000L) {
    enum class State { QUIET, WAITING, ANSWERED, LOST }

    private var bytesWhenAsked: Long? = null
    private var waitedMs = 0L
    private var lastLookMs = 0L

    /** [receivedBytes] is what had come from the server before the question went out. */
    fun asked(nowMs: Long, receivedBytes: Long) {
        // An open question keeps its time, or asking often enough would keep a dead connection alive
        if (bytesWhenAsked != null) return
        bytesWhenAsked = receivedBytes
        waitedMs = 0L
        lastLookMs = nowMs
    }

    /** ANSWERED and LOST are told once. */
    fun look(nowMs: Long, receivedBytes: Long): State {
        val before = bytesWhenAsked ?: return State.QUIET
        // Android may have frozen the app in between. Its answer is then still unread, so a long gap counts little
        waitedMs += (nowMs - lastLookMs).coerceIn(0L, LONGEST_STEP_MS)
        lastLookMs = nowMs
        val state = when {
            receivedBytes > before -> State.ANSWERED
            waitedMs >= answerTimeoutMs -> State.LOST
            else -> State.WAITING
        }
        if (state != State.WAITING) bytesWhenAsked = null
        return state
    }

    private companion object {
        const val LONGEST_STEP_MS = 3_500L
    }
}
