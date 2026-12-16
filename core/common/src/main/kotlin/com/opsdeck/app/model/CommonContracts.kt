package com.opsdeck.app.model

import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers

/**
 * Pure-JVM core contracts with zero Android SDK dependencies, shared across modules.
 */

/**
 * Typed result returned by SFTP mutating operations so callers never depend on
 * shared mutable error strings across concurrent coroutines.
 */
sealed class SftpResult {
    data object Success : SftpResult()
    data class Failure(val message: String) : SftpResult()

    val isSuccess: Boolean get() = this is Success
    val errorOrNull: String? get() = (this as? Failure)?.message
}

/** Lightweight SFTP directory entry independent of JSch or Android types. */
data class SftpDirectoryEntry(
    val filename: String,
    val isDirectory: Boolean,
    val sizeBytes: Long
)

/**
 * Minimal key-value storage abstraction enabling pure-JVM unit tests (no Robolectric)
 * and clean future migration from SharedPreferences to DataStore/Room.
 */
interface KeyValueStore {
    fun contains(key: String): Boolean
    fun getString(key: String, default: String = ""): String
    fun putString(key: String, value: String)
    fun getBoolean(key: String, default: Boolean = false): Boolean
    fun putBoolean(key: String, value: Boolean)
    fun getInt(key: String, default: Int = 0): Int
    fun putInt(key: String, value: Int)
    fun getLong(key: String, default: Long = 0L): Long
    fun putLong(key: String, value: Long)
    fun remove(key: String)
    fun clear()
    fun snapshot(): Map<String, Any?>
    fun restore(values: Map<String, Any?>)
}

/** Pure-JVM thread-safe in-memory [KeyValueStore] for fast, Robolectric-free domain tests. */
class InMemoryKeyValueStore : KeyValueStore {
    private val map = ConcurrentHashMap<String, Any>()
    override fun contains(key: String): Boolean = map.containsKey(key)
    override fun getString(key: String, default: String): String = (map[key] as? String) ?: default
    override fun putString(key: String, value: String) { map[key] = value }
    override fun getBoolean(key: String, default: Boolean): Boolean = (map[key] as? Boolean) ?: default
    override fun putBoolean(key: String, value: Boolean) { map[key] = value }
    override fun getInt(key: String, default: Int): Int = (map[key] as? Int) ?: default
    override fun putInt(key: String, value: Int) { map[key] = value }
    override fun getLong(key: String, default: Long): Long = (map[key] as? Long) ?: default
    override fun putLong(key: String, value: Long) { map[key] = value }
    override fun remove(key: String) { map.remove(key) }
    override fun clear() { map.clear() }
    override fun snapshot(): Map<String, Any?> = HashMap(map)
    override fun restore(values: Map<String, Any?>) {
        map.clear()
        values.forEach { (k, v) -> if (v != null) map[k] = v }
    }
}

/** Injectable coroutine dispatcher bundle for deterministic ViewModel and repository tests. */
interface DispatcherProvider {
    val main: CoroutineDispatcher
    val io: CoroutineDispatcher
    val default: CoroutineDispatcher
}

object DefaultDispatcherProvider : DispatcherProvider {
    override val main: CoroutineDispatcher = Dispatchers.Main
    override val io: CoroutineDispatcher = Dispatchers.IO
    override val default: CoroutineDispatcher = Dispatchers.Default
}

/**
 * Injectable monotonic & wall-clock provider enabling instant, deterministic pure-JVM unit tests
 * for SSH backoff, VPN watchdog cooldowns, and AdBlock staleness without Thread.sleep/delay.
 */
interface AppClock {
    fun epochMs(): Long
    fun elapsedNanos(): Long
}

object SystemAppClock : AppClock {
    override fun epochMs(): Long = System.currentTimeMillis()
    override fun elapsedNanos(): Long = System.nanoTime()
}

class FakeAppClock(
    initialEpochMs: Long = 1_700_000_000_000L,
    initialNanos: Long = 0L
) : AppClock {
    @Volatile private var nowEpochMs: Long = initialEpochMs
    @Volatile private var nowNanos: Long = initialNanos

    override fun epochMs(): Long = nowEpochMs
    override fun elapsedNanos(): Long = nowNanos

    fun advanceMs(deltaMs: Long) {
        nowEpochMs += deltaMs
        nowNanos += deltaMs * 1_000_000L
    }
}
