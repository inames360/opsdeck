package com.opsdeck.app.model

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.opsdeck.app.vpn.VpnLatencySample

/**
 * Native indexed SQLite storage (WAL mode) for rolling time-series data:
 * - `metric_samples`: per-node fleet telemetry rows ([FleetMetricsHistory])
 * - `vpn_latency_samples`: per-profile real-ms VPN latency history ([com.opsdeck.app.vpn.VpnLatencyHistoryStore])
 *
 * Replaces monolithic JSON/CSV SharedPreferences blobs without KSP/Room build overhead.
 */
internal class MetricsHistoryDatabase(context: Context) :
    SQLiteOpenHelper(context.applicationContext ?: context, DB_NAME, null, DB_VERSION) {

    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        if (!db.isReadOnly) {
            runCatching { db.enableWriteAheadLogging() }
        }
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_SAMPLES (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                hostname TEXT NOT NULL,
                timestamp_ms INTEGER NOT NULL,
                online INTEGER NOT NULL,
                ping_ms INTEGER NOT NULL,
                cpu_pct REAL NOT NULL,
                mem_pct REAL NOT NULL,
                disk_pct REAL NOT NULL,
                rx_bps INTEGER NOT NULL,
                tx_bps INTEGER NOT NULL,
                temp_c REAL NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS idx_metric_samples_host_ts ON $TABLE_SAMPLES(hostname, timestamp_ms)"
        )
        createVpnLatency(db)
    }

    /** Each version adds its own step, so a new column reaches phones that already have the tables. */
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = upgrade(db, oldVersion, newVersion, STEPS)

    override fun onDowngrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        db.execSQL("DROP TABLE IF EXISTS $TABLE_SAMPLES")
        db.execSQL("DROP TABLE IF EXISTS $TABLE_VPN_LATENCY")
        onCreate(db)
    }

    fun loadAll(maxPerNode: Int): MutableMap<String, ArrayDeque<MetricSample>> {
        val cap = maxPerNode.coerceAtLeast(1)
        val result = mutableMapOf<String, ArrayDeque<MetricSample>>()
        val db = readableDatabase
        db.query(
            TABLE_SAMPLES,
            arrayOf(
                "hostname", "timestamp_ms", "online", "ping_ms",
                "cpu_pct", "mem_pct", "disk_pct", "rx_bps", "tx_bps", "temp_c"
            ),
            null,
            null,
            null,
            null,
            "hostname ASC, timestamp_ms ASC"
        ).use { cursor ->
            while (cursor.moveToNext()) {
                if (cursor.isNull(0)) continue
                val host = cursor.getString(0)?.trim().orEmpty()
                if (host.isEmpty()) continue
                val sample = MetricSample(
                    timestampMs = cursor.getLong(1).coerceAtLeast(0L),
                    online = cursor.getInt(2) == 1,
                    pingMs = cursor.getInt(3).coerceAtLeast(-1),
                    cpuPercent = sanitizeMetricFloat(cursor.getFloat(4), -1f),
                    memPercent = sanitizeMetricFloat(cursor.getFloat(5), -1f),
                    diskPercent = sanitizeMetricFloat(cursor.getFloat(6), -1f),
                    rxBytesPerSec = cursor.getLong(7).coerceAtLeast(0L),
                    txBytesPerSec = cursor.getLong(8).coerceAtLeast(0L),
                    temperatureC = sanitizeMetricFloat(cursor.getFloat(9), -1f)
                )
                val queue = result.getOrPut(host) { ArrayDeque(cap) }
                queue.addLast(sample)
                while (queue.size > cap) queue.removeFirst()
            }
        }
        return result
    }

    fun replaceAll(map: Map<String, ArrayDeque<MetricSample>>) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.delete(TABLE_SAMPLES, null, null)
            val cv = ContentValues(10)
            map.forEach { (host, samples) ->
                samples.forEach { s ->
                    cv.clear()
                    cv.put("hostname", host)
                    cv.put("timestamp_ms", s.timestampMs)
                    cv.put("online", if (s.online) 1 else 0)
                    cv.put("ping_ms", s.pingMs)
                    cv.put("cpu_pct", s.cpuPercent)
                    cv.put("mem_pct", s.memPercent)
                    cv.put("disk_pct", s.diskPercent)
                    cv.put("rx_bps", s.rxBytesPerSec)
                    cv.put("tx_bps", s.txBytesPerSec)
                    cv.put("temp_c", s.temperatureC)
                    db.insert(TABLE_SAMPLES, null, cv)
                }
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun appendBatchAndPrune(batch: List<Pair<String, MetricSample>>, maxPerNode: Int) {
        if (batch.isEmpty()) return
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.compileStatement(
                "INSERT INTO $TABLE_SAMPLES " +
                    "(hostname, timestamp_ms, online, ping_ms, cpu_pct, mem_pct, disk_pct, rx_bps, tx_bps, temp_c) " +
                    "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)"
            ).use { stmt ->
                for ((host, s) in batch) {
                    stmt.clearBindings()
                    stmt.bindString(1, host)
                    stmt.bindLong(2, s.timestampMs.coerceAtLeast(0L))
                    stmt.bindLong(3, if (s.online) 1L else 0L)
                    stmt.bindLong(4, s.pingMs.toLong())
                    stmt.bindDouble(5, sanitizeMetricFloat(s.cpuPercent, -1f).toDouble())
                    stmt.bindDouble(6, sanitizeMetricFloat(s.memPercent, -1f).toDouble())
                    stmt.bindDouble(7, sanitizeMetricFloat(s.diskPercent, -1f).toDouble())
                    stmt.bindLong(8, s.rxBytesPerSec.coerceAtLeast(0L))
                    stmt.bindLong(9, s.txBytesPerSec.coerceAtLeast(0L))
                    stmt.bindDouble(10, sanitizeMetricFloat(s.temperatureC, -1f).toDouble())
                    stmt.executeInsert()
                }
            }
            val limitStr = maxPerNode.coerceAtLeast(1).toString()
            batch.asSequence().map { it.first }.distinct().forEach { host ->
                db.execSQL(
                    "DELETE FROM $TABLE_SAMPLES WHERE hostname = ? AND id NOT IN " +
                        "(SELECT id FROM $TABLE_SAMPLES WHERE hostname = ? ORDER BY timestamp_ms DESC, id DESC LIMIT ?)",
                    arrayOf(host, host, limitStr)
                )
            }
            val oldest = batch.maxOf { it.second.timestampMs } - KEEP_MS
            db.delete(TABLE_SAMPLES, "timestamp_ms < ?", arrayOf(oldest.toString()))
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun deleteHost(hostname: String) {
        writableDatabase.delete(TABLE_SAMPLES, "hostname = ?", arrayOf(hostname))
    }

    fun renameHost(from: String, to: String) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.delete(TABLE_SAMPLES, "hostname = ?", arrayOf(to))
            db.update(TABLE_SAMPLES, ContentValues(1).apply { put("hostname", to) }, "hostname = ?", arrayOf(from))
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    // --- VPN Latency History ---

    fun loadVpnLatencyHistory(maxPerProfile: Int): Map<String, List<VpnLatencySample>> {
        val grouped = linkedMapOf<String, ArrayDeque<VpnLatencySample>>()
        val db = readableDatabase
        db.query(
            TABLE_VPN_LATENCY,
            arrayOf("profile_id", "timestamp_ms", "delay_ms"),
            null,
            null,
            null,
            null,
            "profile_id ASC, timestamp_ms ASC, id ASC"
        ).use { cursor ->
            val cap = maxPerProfile.coerceAtLeast(1)
            while (cursor.moveToNext()) {
                if (cursor.isNull(0)) continue
                val profileId = cursor.getString(0)?.trim().orEmpty()
                if (profileId.isEmpty()) continue
                val sample = VpnLatencySample(
                    timestampMs = cursor.getLong(1).coerceAtLeast(0L),
                    delayMs = cursor.getLong(2)
                )
                val q = grouped.getOrPut(profileId) { ArrayDeque(cap) }
                q.addLast(sample)
                while (q.size > cap) q.removeFirst()
            }
        }
        return grouped.mapValues { (_, q) -> q.toList() }
    }

    fun replaceAllVpnLatency(map: Map<String, List<VpnLatencySample>>) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.delete(TABLE_VPN_LATENCY, null, null)
            db.compileStatement(
                "INSERT INTO $TABLE_VPN_LATENCY (profile_id, timestamp_ms, delay_ms) VALUES (?, ?, ?)"
            ).use { stmt ->
                map.forEach { (profileId, samples) ->
                    samples.forEach { s ->
                        stmt.clearBindings()
                        stmt.bindString(1, profileId)
                        stmt.bindLong(2, s.timestampMs)
                        stmt.bindLong(3, s.delayMs)
                        stmt.executeInsert()
                    }
                }
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun appendVpnLatencyBatchAndPrune(
        batch: Map<String, Long>,
        timestampMs: Long,
        maxPerProfile: Int,
        maxProfiles: Int
    ) {
        if (batch.isEmpty()) return
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.compileStatement(
                "INSERT INTO $TABLE_VPN_LATENCY (profile_id, timestamp_ms, delay_ms) VALUES (?, ?, ?)"
            ).use { stmt ->
                batch.forEach { (profileId, delayMs) ->
                    stmt.clearBindings()
                    stmt.bindString(1, profileId)
                    stmt.bindLong(2, timestampMs)
                    stmt.bindLong(3, delayMs)
                    stmt.executeInsert()
                }
            }
            val perProfileLimit = maxPerProfile.coerceAtLeast(1).toString()
            batch.keys.forEach { profileId ->
                db.execSQL(
                    "DELETE FROM $TABLE_VPN_LATENCY WHERE profile_id = ? AND id NOT IN " +
                        "(SELECT id FROM $TABLE_VPN_LATENCY WHERE profile_id = ? ORDER BY timestamp_ms DESC, id DESC LIMIT ?)",
                    arrayOf(profileId, profileId, perProfileLimit)
                )
            }
            val profileCap = maxProfiles.coerceAtLeast(1).toString()
            db.execSQL(
                "DELETE FROM $TABLE_VPN_LATENCY WHERE profile_id NOT IN " +
                    "(SELECT profile_id FROM $TABLE_VPN_LATENCY GROUP BY profile_id ORDER BY MAX(timestamp_ms) DESC LIMIT ?)",
                arrayOf(profileCap)
            )
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun clearVpnLatency() {
        writableDatabase.delete(TABLE_VPN_LATENCY, null, null)
    }

    companion object {
        internal fun sanitizeMetricFloat(value: Float, fallback: Float = -1f): Float =
            if (value.isFinite()) value else fallback

        private const val DB_NAME = "opsdeck_metrics.db"
        private const val DB_VERSION = 2
        /** By age and not by the number of nodes, or a big fleet would lose the charts of some of them. */
        private const val KEEP_MS = 30L * 24 * 60 * 60_000L
        private const val TABLE_SAMPLES = "metric_samples"
        private const val TABLE_VPN_LATENCY = "vpn_latency_samples"

        private fun createVpnLatency(db: SQLiteDatabase) {
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS $TABLE_VPN_LATENCY (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    profile_id TEXT NOT NULL,
                    timestamp_ms INTEGER NOT NULL,
                    delay_ms INTEGER NOT NULL
                )
                """.trimIndent()
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS idx_vpn_latency_profile_ts ON $TABLE_VPN_LATENCY(profile_id, timestamp_ms)"
            )
        }

        /** What leads to each version. Never change a step that was released; a new table or column is a new version. */
        private val STEPS: Map<Int, (SQLiteDatabase) -> Unit> = mapOf(2 to ::createVpnLatency)

        internal fun upgrade(db: SQLiteDatabase, from: Int, to: Int, steps: Map<Int, (SQLiteDatabase) -> Unit>) {
            for (version in from + 1..to) steps.getValue(version)(db)
        }

        @Volatile
        private var instance: MetricsHistoryDatabase? = null

        @Volatile
        private var boundAppIdentityHash: Int = 0

        fun get(context: Context): MetricsHistoryDatabase {
            val appCtx = context.applicationContext ?: context
            val identityHash = System.identityHashCode(appCtx)
            val existing = instance
            if (existing != null && boundAppIdentityHash == identityHash) return existing
            return synchronized(this) {
                val again = instance
                if (again != null && boundAppIdentityHash == identityHash) {
                    again
                } else {
                    runCatching { again?.close() }
                    MetricsHistoryDatabase(appCtx).also {
                        instance = it
                        boundAppIdentityHash = identityHash
                    }
                }
            }
        }
    }
}
