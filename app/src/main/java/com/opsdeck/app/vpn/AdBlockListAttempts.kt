package com.opsdeck.app.vpn

import android.content.Context
import java.io.File
import java.util.Properties

/**
 * Per-list download attempt memory for remote AdBlock lists (last attempt time + consecutive failure count), kept in
 * `files/adblock_cache`. A list that keeps failing (404, too large, unreachable) is not "missing" again until
 * [FAILURE_QUIET_MS] has passed, so it can no longer re-trigger a download of every list on each app launch.
 */
internal object AdBlockListAttempts {
    /** A failed list is not treated as missing again for this long. */
    const val FAILURE_QUIET_MS = 12L * 3600_000L
    private const val FILE_NAME = "list_attempts.properties"

    data class Attempt(val lastAttemptMs: Long, val failureCount: Int)

    private fun file(context: Context): File = File(File(context.filesDir, "adblock_cache").apply { mkdirs() }, FILE_NAME)

    @Synchronized
    fun read(context: Context): Map<String, Attempt> {
        val f = file(context)
        if (!f.exists()) return emptyMap()
        val props = Properties()
        runCatching { f.inputStream().use { props.load(it) } }
        val out = HashMap<String, Attempt>()
        props.stringPropertyNames().forEach { key ->
            val parts = props.getProperty(key).orEmpty().split(',')
            val at = parts.getOrNull(0)?.toLongOrNull() ?: return@forEach
            val fails = parts.getOrNull(1)?.toIntOrNull() ?: 0
            out[key] = Attempt(at, fails.coerceAtLeast(0))
        }
        return out
    }

    /** Records one download outcome per list id: success clears the failure count, failure increments it. */
    @Synchronized
    fun record(context: Context, outcomes: Map<String, Boolean>, nowMs: Long = System.currentTimeMillis()) {
        if (outcomes.isEmpty()) return
        val current = read(context).toMutableMap()
        outcomes.forEach { (id, ok) ->
            val prev = current[id]
            current[id] = Attempt(nowMs, if (ok) 0 else (prev?.failureCount ?: 0) + 1)
        }
        val props = Properties()
        current.forEach { (id, a) -> props.setProperty(id, "${a.lastAttemptMs},${a.failureCount}") }
        val target = file(context)
        val tmp = File(target.parentFile, "$FILE_NAME.tmp")
        runCatching {
            tmp.outputStream().use { props.store(it, null) }
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
        }
    }

    /** Never tried yet (fresh install, newly ticked, new custom URL). */
    fun isNeverAttempted(attempt: Attempt?): Boolean = attempt == null || attempt.lastAttemptMs <= 0L

    /** Recently failed: inside the quiet window. A clock set backwards does not hold back retries for months. */
    fun failedRecently(attempt: Attempt?, nowMs: Long): Boolean =
        attempt != null && attempt.failureCount > 0 && (nowMs - attempt.lastAttemptMs) in 0L until FAILURE_QUIET_MS
}
