package com.opsdeck.app.vpn

import androidx.core.content.edit
import android.content.Context
import androidx.compose.runtime.Immutable
import com.opsdeck.app.model.JsonCodecs
import com.opsdeck.app.model.MetricsHistoryDatabase
import com.opsdeck.app.model.SafeLog
import com.google.gson.annotations.SerializedName
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

@Immutable
data class VpnLatencySample(
    @SerializedName("timestampMs") val timestampMs: Long = 0L,
    @SerializedName("delayMs") val delayMs: Long = -1L
)

@Immutable
data class VpnServerReliabilityStats(
    val sampleCount: Int,
    val successCount: Int,
    val uptimePercent: Int,
    val avgMs: Long,
    val bestMs: Long,
    val latestMs: Long,
    val recentDelaysMs: List<Long>
)

/**
 * Persisted ring-buffer store tracking per-server real-ms probe history and uptime reliability
 * (up to [MAX_SAMPLES_PER_SERVER] recent samples per VPN profile).
 *
 * Backed by indexed SQLite (`opsdeck_metrics.db` / `vpn_latency_samples`) with automatic
 * one-time migration from the legacy `opsdeck_vpn_latency_history` SharedPreferences JSON blob.
 */
object VpnLatencyHistoryStore {

    private const val PREFS_NAME = "opsdeck_vpn_latency_history"
    private const val KEY_JSON = "history_map_json"
    internal const val MAX_SAMPLES_PER_SERVER = 30
    internal const val MAX_TRACKED_PROFILES = 64

    internal fun trimHistoryMap(
        map: Map<String, List<VpnLatencySample>>,
        maxProfiles: Int = MAX_TRACKED_PROFILES
    ): Map<String, List<VpnLatencySample>> {
        if (map.size <= maxProfiles) return map
        return map.entries
            .sortedByDescending { (_, samples) -> samples.maxOfOrNull { it.timestampMs } ?: 0L }
            .take(maxProfiles)
            .associate { (k, v) -> k to v }
    }

    private val MAP_TYPE = object : TypeToken<Map<String, List<VpnLatencySample>>>() {}.type
    private val lock = Any()

    @Volatile
    private var initialized = false

    private val _history = MutableStateFlow<Map<String, List<VpnLatencySample>>>(emptyMap())
    val history: StateFlow<Map<String, List<VpnLatencySample>>> = _history.asStateFlow()

    fun init(context: Context) {
        if (initialized) return
        synchronized(lock) {
            if (initialized) return
            initialized = true
            val appCtx = context.applicationContext ?: context
            val db = MetricsHistoryDatabase.get(appCtx)

            val fromSqlite = runCatching {
                trimHistoryMap(db.loadVpnLatencyHistory(MAX_SAMPLES_PER_SERVER))
            }.onFailure { err ->
                SafeLog.w("VpnLatencyHistory", "sqlite_load", err)
            }.getOrDefault(emptyMap())

            if (fromSqlite.isNotEmpty()) {
                _history.value = fromSqlite
                return
            }

            // One-time transparent migration from legacy SharedPreferences JSON blob
            runCatching {
                val legacyPrefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                val raw = legacyPrefs.getString(KEY_JSON, null)
                if (!raw.isNullOrBlank()) {
                    val decoded: Map<String, List<VpnLatencySample>>? =
                        JsonCodecs.default.fromJson(raw, MAP_TYPE)
                    if (decoded != null) {
                        @Suppress("SENSELESS_COMPARISON")
                        val clean = trimHistoryMap(
                            decoded.mapValues { (_, list) ->
                                (list ?: emptyList()).filterNotNull().takeLast(MAX_SAMPLES_PER_SERVER)
                            }
                        )
                        _history.value = clean
                        runCatching { db.replaceAllVpnLatency(clean) }
                            .onSuccess { legacyPrefs.edit { remove(KEY_JSON) } }
                            .onFailure { err -> SafeLog.w("VpnLatencyHistory", "migrate_sqlite", err) }
                    }
                }
            }.onFailure { err ->
                SafeLog.w("VpnLatencyHistory", "init_legacy", err)
            }
        }
    }

    fun recordBatch(
        context: Context,
        measuredDelaysMs: Map<String, Long>,
        timestampMs: Long = System.currentTimeMillis()
    ) {
        if (measuredDelaysMs.isEmpty()) return
        init(context)
        val appCtx = context.applicationContext ?: context
        val validBatch = measuredDelaysMs.filter { (id, d) -> id.isNotBlank() && (d > 0L || d == VpnServerSwitchEngine.DELAY_UNREACHABLE) }
        if (validBatch.isEmpty()) return
        ServerMemory.learn(appCtx, validBatch, timestampMs)

        synchronized(lock) {
            val next = _history.value.toMutableMap()
            validBatch.forEach { (profileId, delayMs) ->
                val existing = next[profileId].orEmpty()
                val updated = (existing + VpnLatencySample(timestampMs = timestampMs, delayMs = delayMs))
                    .takeLast(MAX_SAMPLES_PER_SERVER)
                next[profileId] = updated
            }
            val bounded = trimHistoryMap(next)
            _history.value = bounded
            runCatching {
                MetricsHistoryDatabase.get(appCtx).appendVpnLatencyBatchAndPrune(
                    batch = validBatch,
                    timestampMs = timestampMs,
                    maxPerProfile = MAX_SAMPLES_PER_SERVER,
                    maxProfiles = MAX_TRACKED_PROFILES
                )
            }.onFailure { err ->
                SafeLog.w("VpnLatencyHistory", "save_sqlite", err)
            }
        }
    }

    fun clear(context: Context) {
        val appCtx = context.applicationContext ?: context
        synchronized(lock) {
            _history.value = emptyMap()
            runCatching { MetricsHistoryDatabase.get(appCtx).clearVpnLatency() }
                .onFailure { err -> SafeLog.w("VpnLatencyHistory", "clear_sqlite", err) }
            runCatching {
                appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .edit()
                    .remove(KEY_JSON)
                    .apply()
            }
        }
    }

    internal fun resetInMemoryForTesting() {
        synchronized(lock) {
            initialized = false
            _history.value = emptyMap()
        }
    }

    fun computeStats(samples: List<VpnLatencySample>): VpnServerReliabilityStats? {
        val valid = samples.filter { it.delayMs > 0L || it.delayMs == VpnServerSwitchEngine.DELAY_UNREACHABLE }
        if (valid.isEmpty()) return null
        val reachable = valid.map { it.delayMs }.filter { it > 0L }
        val total = valid.size
        val ok = reachable.size
        val uptimePct = ((ok * 100.0) / total).toInt().coerceIn(0, 100)
        val avg = if (reachable.isNotEmpty()) reachable.sum() / reachable.size else -1L
        val best = reachable.minOrNull() ?: -1L
        val latest = valid.last().delayMs
        return VpnServerReliabilityStats(
            sampleCount = total,
            successCount = ok,
            uptimePercent = uptimePct,
            avgMs = avg,
            bestMs = best,
            latestMs = latest,
            recentDelaysMs = valid.takeLast(12).map { it.delayMs }
        )
    }
}
