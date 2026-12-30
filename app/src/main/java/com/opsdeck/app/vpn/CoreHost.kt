package com.opsdeck.app.vpn

import com.opsdeck.app.model.SafeLog
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Lets the native starts and stops of Xray-core run one after the other, in the order they were asked for. Two cores
 * at the same time would share one DNS and one log, and the older one could end the interface of the newer one.
 *
 * A native call that never returns cannot block the VPN for good: the next one goes ahead [maxCallMs] after it began.
 */
internal class CoreHost(private val maxCallMs: Long = MAX_CALL_MS) {

    private val last = AtomicReference<Turn?>(null)

    /** Takes the next place in the queue. The caller must [Turn.run] it, on any thread. */
    fun nextTurn(what: String): Turn {
        val turn = Turn(what)
        turn.previous = last.getAndSet(turn)
        return turn
    }

    inner class Turn internal constructor(private val what: String) {
        @Volatile
        internal var previous: Turn? = null

        @Volatile
        private var beganAtNanos = 0L
        private val began = CountDownLatch(1)
        private val done = CountDownLatch(1)

        fun <T> run(block: () -> T): T {
            try {
                previous?.awaitEnd(what)
            } finally {
                previous = null
                beganAtNanos = System.nanoTime()
                began.countDown()
            }
            try {
                return block()
            } finally {
                done.countDown()
            }
        }

        /** Waits until this call ended, at most [maxCallMs] from its beginning. Returns false when it still runs then. */
        fun awaitEnd(next: String): Boolean {
            began.await()
            val left = maxCallMs - TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - beganAtNanos)
            if (done.await(left.coerceAtLeast(0L), TimeUnit.MILLISECONDS)) return true
            SafeLog.w(TAG, "Xray $what still runs after ${maxCallMs / 1000L}s, going on with: $next")
            return false
        }
    }

    companion object {
        private const val TAG = "CoreHost"
        const val MAX_CALL_MS = 5_000L
    }
}
