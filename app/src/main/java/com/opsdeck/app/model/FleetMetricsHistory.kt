package com.opsdeck.app.model

import androidx.core.content.edit
import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

/** Telemetry metric dimension for linear slope-per-hour trend calculation. */
enum class Metric {
    CPU,
    MEM,
    DISK,
    RX,
    TX,
    PING
}

/** One probe result for one node. Percentages are 0..100 and -1 means "not reported". */
data class MetricSample(
    val timestampMs: Long,
    val online: Boolean,
    val pingMs: Int,
    val cpuPercent: Float,
    val memPercent: Float,
    val diskPercent: Float,
    val rxBytesPerSec: Long,
    val txBytesPerSec: Long,
    val temperatureC: Float
)

/** Fleet-wide aggregate of one probe round (all nodes share the round's timestamp). */
data class FleetPoint(
    val timestampMs: Long,
    val onlineCount: Int,
    val totalCount: Int,
    val avgCpuPercent: Float,
    val avgMemPercent: Float,
    val rxBytesPerSec: Long,
    val txBytesPerSec: Long
)

/**
 * Rolling per-node metric history that feeds dashboard charts and heartbeat bars.
 * Stored as compact CSV in plain SharedPreferences (metrics only, no credentials); disk writes are throttled
 * because live refresh can probe every 30 s.
 */
object FleetMetricsHistory {

    const val MAX_SAMPLES_PER_NODE = 120
    private const val MAX_PENDING_SAMPLES = 10_000
    private const val PREFS_NAME = "fleet_metrics_history"
    private const val KEY_PREFIX = "node_"
    private const val PERSIST_INTERVAL_MS = 3 * 60_000L

    private val lock = Any()
    @Volatile
    private var cache: MutableMap<String, ArrayDeque<MetricSample>>? = null
    private val pendingSamples = ArrayList<Pair<String, MetricSample>>()
    private var lastPersistMs = 0L

    private val _revision = MutableStateFlow(0)

    /** Increments whenever samples change, so UI can re-read derived series. */
    val revision: StateFlow<Int> = _revision

    /** Lock-free: called from first composition, must not wait for an in-progress SQLite load on IO. */
    fun isLoadedInMemory(): Boolean = cache != null

    fun removeHost(context: Context, hostname: String) {
        val key = hostname.trim().lowercase()
        if (key.isEmpty()) return
        var removed = false
        synchronized(lock) {
            val map = loadLocked(context)
            if (map.remove(key) != null) {
                removed = true
            }
            pendingSamples.removeAll { it.first == key }
            val appCtx = context.applicationContext ?: context
            runCatching { MetricsHistoryDatabase.get(appCtx).deleteHost(key) }
            runCatching {
                appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit { remove(KEY_PREFIX + key) }
            }
        }
        if (removed) {
            _revision.update { it + 1 }
        }
    }

    /** The samples of a node that was renamed. Those of a former node with the new name go. */
    fun renameHost(context: Context, fromHostname: String, toHostname: String) {
        val oldKey = fromHostname.trim().lowercase()
        val newKey = toHostname.trim().lowercase()
        if (oldKey.isEmpty() || newKey.isEmpty() || oldKey == newKey) return
        synchronized(lock) {
            val map = loadLocked(context)
            val samples = map.remove(oldKey) ?: return
            map[newKey] = samples
            pendingSamples.removeAll { it.first == newKey }
            for (i in pendingSamples.indices) {
                val (host, sample) = pendingSamples[i]
                if (host == oldKey) pendingSamples[i] = Pair(newKey, sample)
            }
            val appCtx = context.applicationContext ?: context
            runCatching { MetricsHistoryDatabase.get(appCtx).renameHost(oldKey, newKey) }
                .onFailure { SafeLog.w("FleetMetricsHistory", "renameHost", it) }
            runCatching {
                val prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                val saved = prefs.getString(KEY_PREFIX + oldKey, null)
                if (saved != null) prefs.edit { putString(KEY_PREFIX + newKey, saved); remove(KEY_PREFIX + oldKey) }
            }
        }
        _revision.update { it + 1 }
    }

    fun record(context: Context, nodes: List<FleetNode>, forcePersist: Boolean = false, nowMs: Long = System.currentTimeMillis()) {
        if (nodes.isEmpty()) return
        synchronized(lock) {
            val map = loadLocked(context)
            nodes.forEach { node ->
                // Nothing was learned about it
                if (node.status == OutagePolicy.OUT_OF_REACH) return@forEach
                val hostKey = node.hostname.lowercase()
                val queue = map.getOrPut(hostKey) { ArrayDeque(MAX_SAMPLES_PER_NODE) }
                val lastTs = queue.lastOrNull()?.timestampMs ?: 0L
                val monotonicTs = nowMs.coerceAtLeast(lastTs)
                val sample = node.toSample(monotonicTs, hasNewValues(node.resources.probedAtMs, lastTs, nowMs))
                queue.addLast(sample)
                while (queue.size > MAX_SAMPLES_PER_NODE) queue.removeFirst()
                pendingSamples.add(hostKey to sample)
            }
            if (pendingSamples.size > MAX_PENDING_SAMPLES) {
                pendingSamples.subList(0, pendingSamples.size - MAX_PENDING_SAMPLES).clear()
            }
            if (forcePersist || nowMs < lastPersistMs || nowMs - lastPersistMs >= PERSIST_INTERVAL_MS) {
                persistLocked(context, map)
                lastPersistMs = nowMs
            }
        }
        _revision.update { it + 1 }
    }

    fun nodeSamples(context: Context, hostname: String): List<MetricSample> = synchronized(lock) {
        loadLocked(context)[hostname.lowercase()]?.toList().orEmpty()
    }

    fun allNodeSamples(context: Context): Map<String, List<MetricSample>> = synchronized(lock) {
        loadLocked(context).mapValues { it.value.toList() }
    }

    /**
     * Computes the linear trend slope per hour for [node] on [metric] across the last [window] samples
     * currently in the in-memory ring buffer. Returns `0.0` if fewer than 2 valid samples exist; O(window).
     */
    fun slopePerHour(node: String, metric: com.opsdeck.app.model.Metric, window: Int = 10): Double {
        val samples = synchronized(lock) {
            cache?.get(node.trim().lowercase())?.toList().orEmpty()
        }
        return slopePerHour(samples, metric, window)
    }

    /**
     * Pure O(window) least-squares slope-per-hour calculator over the last [window] valid samples in [samples].
     * Returns `0.0` if fewer than 2 valid samples exist or if all timestamps are identical.
     */
    fun slopePerHour(
        samples: List<MetricSample>,
        metric: com.opsdeck.app.model.Metric,
        window: Int = 10
    ): Double {
        if (window < 2 || samples.size < 2) return 0.0
        val tail = if (samples.size > window) samples.subList(samples.size - window, samples.size) else samples
        val valid = ArrayList<Pair<Long, Double>>(tail.size)
        for (s in tail) {
            val v = when (metric) {
                com.opsdeck.app.model.Metric.CPU -> s.cpuPercent.toDouble()
                com.opsdeck.app.model.Metric.MEM -> s.memPercent.toDouble()
                com.opsdeck.app.model.Metric.DISK -> s.diskPercent.toDouble()
                com.opsdeck.app.model.Metric.RX -> s.rxBytesPerSec.toDouble()
                com.opsdeck.app.model.Metric.TX -> s.txBytesPerSec.toDouble()
                com.opsdeck.app.model.Metric.PING -> s.pingMs.toDouble()
            }
            if (v >= 0.0 && v.isFinite()) {
                valid.add(s.timestampMs to v)
            }
        }
        if (valid.size < 2) return 0.0
        val t0 = valid.first().first
        var sumX = 0.0
        var sumY = 0.0
        for ((ts, y) in valid) {
            sumX += (ts - t0) / 3_600_000.0
            sumY += y
        }
        val n = valid.size.toDouble()
        val meanX = sumX / n
        val meanY = sumY / n
        var num = 0.0
        var den = 0.0
        for ((ts, y) in valid) {
            val dx = ((ts - t0) / 3_600_000.0) - meanX
            val dy = y - meanY
            num += dx * dy
            den += dx * dx
        }
        return if (den <= 1e-12) 0.0 else (num / den).takeIf { it.isFinite() } ?: 0.0
    }

    /**
     * Groups samples by probe round directly from the in-memory ring buffers without allocating
     * intermediate per-node list copies; rounds where only a single node was refreshed are skipped, unless the
     * fleet has only that one ([nodeCount]).
     */
    fun fleetSeries(context: Context, nodeCount: Int, maxPoints: Int = 60): List<FleetPoint> = synchronized(lock) {
        val rounds = HashMap<Long, ArrayList<MetricSample>>()
        loadLocked(context).values.forEach { queue ->
            queue.forEach { sample ->
                rounds.getOrPut(sample.timestampMs) { ArrayList(10) }.add(sample)
            }
        }
        rounds.entries
            .filter { it.value.size > 1 || nodeCount == 1 }
            .sortedBy { it.key }
            .takeLast(maxPoints)
            .map { (timestamp, samples) ->
                val online = samples.filter { it.online }
                FleetPoint(
                    timestampMs = timestamp,
                    onlineCount = online.size,
                    totalCount = samples.size,
                    avgCpuPercent = online.map { it.cpuPercent }.filter { it >= 0 }.averageOrUnknown(),
                    avgMemPercent = online.map { it.memPercent }.filter { it >= 0 }.averageOrUnknown(),
                    rxBytesPerSec = online.map { it.rxBytesPerSec }.filter { it >= 0 }.sum(),
                    txBytesPerSec = online.map { it.txBytesPerSec }.filter { it >= 0 }.sum()
                )
            }
    }

    fun flush(context: Context) = synchronized(lock) {
        cache?.let { persistLocked(context, it) }
        lastPersistMs = System.currentTimeMillis()
    }

    private fun List<Float>.averageOrUnknown(): Float = if (isEmpty()) -1f else average().toFloat()

    /**
     * When a login is refused or a check takes too long, the node keeps the numbers of the last good check. They must
     * not be stored as if they were measured now.
     */
    internal fun hasNewValues(probedAtMs: Long, lastSampleMs: Long, nowMs: Long): Boolean = when {
        probedAtMs <= 0L -> true
        // The clock of the phone went back
        lastSampleMs > nowMs -> nowMs - probedAtMs in 0L..NEW_VALUES_MS
        else -> probedAtMs > lastSampleMs
    }

    private const val NEW_VALUES_MS = 10 * 60_000L

    private fun FleetNode.toSample(nowMs: Long, hasNewValues: Boolean): MetricSample {
        val res = if (hasNewValues) resources else NodeResources()
        val online = status.equals("online", ignoreCase = true)
        val validatedPing = if (
            online &&
            networkSpeed.pingMs > 0 &&
            RealNetworkProbeEngine.validatePingSanity(this, networkSpeed.pingMs.toLong(), networkSpeed.lastMeasuredRoute)
        ) {
            networkSpeed.pingMs
        } else {
            -1
        }
        return MetricSample(
            timestampMs = nowMs,
            online = online,
            pingMs = validatedPing,
            cpuPercent = if (online) res.cpuFraction?.times(100f) ?: -1f else -1f,
            memPercent = if (online) res.memoryUsedFraction?.times(100f) ?: -1f else -1f,
            diskPercent = if (online) res.diskUsedFraction?.times(100f) ?: -1f else -1f,
            rxBytesPerSec = if (online) res.netRxBytesPerSec else -1L,
            txBytesPerSec = if (online) res.netTxBytesPerSec else -1L,
            temperatureC = if (online) res.temperatureC.toFloat() else -1f
        )
    }

    private fun loadLocked(context: Context): MutableMap<String, ArrayDeque<MetricSample>> {
        cache?.let { return it }
        val appCtx = context.applicationContext ?: context
        val dbLoaded = runCatching {
            MetricsHistoryDatabase.get(appCtx).loadAll(MAX_SAMPLES_PER_NODE)
        }.getOrNull()

        if (dbLoaded != null && dbLoaded.isNotEmpty()) {
            cache = dbLoaded
            return dbLoaded
        }

        // Transparent one-time migration from legacy SharedPreferences CSV store
        val prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val loaded = mutableMapOf<String, ArrayDeque<MetricSample>>()
        prefs.all.forEach { (key, value) ->
            if (!key.startsWith(KEY_PREFIX) || value !is String) return@forEach
            val samples = value.split('\n').mapNotNull { decode(it) }
            loaded[key.removePrefix(KEY_PREFIX)] = ArrayDeque(samples.takeLast(MAX_SAMPLES_PER_NODE))
        }
        if (loaded.isNotEmpty() && dbLoaded != null) {
            runCatching {
                MetricsHistoryDatabase.get(appCtx).replaceAll(loaded)
                prefs.edit { clear() }
            }
        }
        cache = loaded
        return loaded
    }

    private fun persistLocked(context: Context, map: Map<String, ArrayDeque<MetricSample>>) {
        val appCtx = context.applicationContext ?: context
        if (pendingSamples.isEmpty()) return
        val batchSnapshot = ArrayList(pendingSamples)
        val savedToDb = runCatching {
            MetricsHistoryDatabase.get(appCtx).appendBatchAndPrune(batchSnapshot, MAX_SAMPLES_PER_NODE)
            true
        }.getOrDefault(false)
        if (savedToDb) {
            pendingSamples.clear()
        } else {
            val editor = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            map.forEach { (host, samples) -> editor.putString(KEY_PREFIX + host, samples.joinToString("\n") { encode(it) }) }
            editor.apply()
        }
    }

    internal fun encode(s: MetricSample): String =
        "${s.timestampMs},${if (s.online) 1 else 0},${s.pingMs},${s.cpuPercent},${s.memPercent},${s.diskPercent},${s.rxBytesPerSec},${s.txBytesPerSec},${s.temperatureC}"

    internal fun decode(line: String): MetricSample? {
        val p = line.split(',')
        if (p.size < 9) return null
        return try {
            MetricSample(
                timestampMs = p[0].toLong(),
                online = p[1] == "1",
                pingMs = p[2].toInt(),
                cpuPercent = p[3].toFloat(),
                memPercent = p[4].toFloat(),
                diskPercent = p[5].toFloat(),
                rxBytesPerSec = p[6].toLong(),
                txBytesPerSec = p[7].toLong(),
                temperatureC = p[8].toFloat()
            )
        } catch (_: NumberFormatException) {
            null
        }
    }
}
