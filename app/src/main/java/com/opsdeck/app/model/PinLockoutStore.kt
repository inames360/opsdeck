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
            val left = if (value <= now) 0L else (value - now).coerceAtMost(SecurityPreferences.MAX_PIN_LOCKOUT_MS)
            write {
                putLong("pin_lockout_until_ms", if (left > 0L) now + left else 0L)
                putLong("pin_lockout_elapsed_until", SystemClock.elapsedRealtime() + left)
                putInt("pin_lockout_boot", bootCount())
            }
        }

    fun reset() = write { putInt("pin_failed_attempts", 0).putLong("pin_lockout_until_ms", 0L) }

    /** The secure storage can stop answering. The lock screen counts on by itself then, so this must not end the app. */
    private fun write(change: SharedPreferences.Editor.() -> Unit) {
        try {
            prefs.edit().apply(change).apply()
        } catch (e: Exception) {
            SafeLog.w("PinLockoutStore", "Could not save the PIN lockout", e)
        }
    }

    private fun bootCount(): Int =
        runCatching { Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, 0) }.getOrDefault(0)

    companion object {
        private const val UNKNOWN_BOOT = -1

        internal fun remainingMs(leftOnClock: Long, leftSinceBoot: Long, isSameBoot: Boolean): Long =
            (if (isSameBoot) leftSinceBoot else leftOnClock).coerceIn(0L, SecurityPreferences.MAX_PIN_LOCKOUT_MS)
    }
}
