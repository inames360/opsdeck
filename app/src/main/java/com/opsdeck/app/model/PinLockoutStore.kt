package com.opsdeck.app.model

import android.content.Context
import android.content.SharedPreferences
import android.os.SystemClock
import android.provider.Settings

/**
 * How long wrong PINs still block a new try. Until the phone restarts, the wait runs on the time since the start of the
 * phone, because anyone who holds the phone can move its clock forward.
 */
internal class PinLockoutStore(private val context: Context, private val currentPrefs: () -> SharedPreferences) {
    private val prefs: SharedPreferences get() = currentPrefs()

    var failedAttempts: Int
        get() = prefs.getInt("pin_failed_attempts", 0)
        set(value) = write { putInt("pin_failed_attempts", value.coerceAtLeast(0)) }

    /** On the phone's clock as it is now; 0 without a lockout. */
    var untilMs: Long
        get() {
            val savedUntil = prefs.getLong("pin_lockout_until_ms", 0L)
            if (savedUntil <= 0L) return 0L
            val now = System.currentTimeMillis()
            val isSameBoot = prefs.getInt("pin_lockout_boot", UNKNOWN_BOOT) == bootCount()
            val left = remainingMs(savedUntil - now, prefs.getLong("pin_lockout_elapsed_until", 0L) - SystemClock.elapsedRealtime(), isSameBoot)
            return if (left > 0L) now + left else 0L
        }
        set(value) {
            val now = System.currentTimeMillis()
            val left = if (value <= now) 0L else (value - now).coerceAtMost(MAX_LOCKOUT_MS)
            write { putLockout(left) }
        }

    private fun SharedPreferences.Editor.putLockout(left: Long) {
        putLong("pin_lockout_until_ms", if (left > 0L) System.currentTimeMillis() + left else 0L)
        putLong("pin_lockout_elapsed_until", SystemClock.elapsedRealtime() + left)
        putInt("pin_lockout_boot", bootCount())
    }

    /**
     * Counts a try before the PIN is checked, and waits until that is on disk: ending the app during the check gives no
     * free try. [atLeast] is what the page counted, for the time when the secure storage does not answer.
     * Returns the number of tries since the last right PIN; after a right one, call [reset].
     */
    fun countTry(atLeast: Int): Int {
        val tries = maxOf(failedAttempts, atLeast) + 1
        val waitMs = lockoutMs(tries)
        write(isWaiting = true) {
            putInt("pin_failed_attempts", tries)
            if (waitMs > 0L) putLockout(waitMs)
        }
        return tries
    }

    fun reset() = write { putInt("pin_failed_attempts", 0).putLong("pin_lockout_until_ms", 0L) }

    /** The secure storage can stop answering. The lock screen counts on by itself then, so this must not end the app. */
    private fun write(isWaiting: Boolean = false, change: SharedPreferences.Editor.() -> Unit) {
        try {
            val editor = prefs.edit().apply(change)
            if (isWaiting) editor.commit() else editor.apply()
        } catch (e: Exception) {
            SafeLog.w("PinLockoutStore", "Could not save the PIN lockout", e)
        }
    }

    private fun bootCount(): Int =
        runCatching { Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, 0) }.getOrDefault(0)

    companion object {
        private const val UNKNOWN_BOOT = -1
        const val MAX_LOCKOUT_MS = 300_000L

        /** How long to wait after so many wrong PINs in a row. */
        fun lockoutMs(failedAttempts: Int): Long {
            if (failedAttempts < 5) return 0L
            val exponent = ((failedAttempts - 5) / 2).coerceAtMost(3)
            return (30_000L * (1L shl exponent)).coerceAtMost(MAX_LOCKOUT_MS)
        }

        internal fun remainingMs(leftOnClock: Long, leftSinceBoot: Long, isSameBoot: Boolean): Long =
            (if (isSameBoot) leftSinceBoot else leftOnClock).coerceIn(0L, MAX_LOCKOUT_MS)
    }
}
