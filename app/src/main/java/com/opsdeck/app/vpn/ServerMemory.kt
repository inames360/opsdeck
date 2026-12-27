package com.opsdeck.app.vpn

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.core.content.edit
import com.google.gson.JsonParseException
import com.google.gson.annotations.SerializedName
import com.google.gson.reflect.TypeToken
import com.opsdeck.app.model.JsonCodecs
import com.opsdeck.app.model.SafeLog
import java.util.Calendar
import kotlin.math.pow

/** What tests of one server showed in one [Situation]. Old results fade, so a repaired server is trusted again. */
data class ServerRecord(
    @SerializedName("ok") val ok: Double = 0.0,
    @SerializedName("failed") val failed: Double = 0.0,
    @SerializedName("avgMs") val avgMs: Double = 0.0,
    @SerializedName("atMs") val atMs: Long = 0L
) {
    val tests: Double get() = ok + failed

    /** The weight of the results at [nowMs]; half of it is gone after [HALF_LIFE_MS]. */
    fun fadedTo(nowMs: Long): ServerRecord {
        val factor = 0.5.pow((nowMs - atMs).coerceAtLeast(0L).toDouble() / HALF_LIFE_MS)
        return copy(ok = ok * factor, failed = failed * factor, atMs = maxOf(atMs, nowMs))
    }

    private companion object {
        const val HALF_LIFE_MS = 5 * 24 * 3_600_000.0
    }
}

/** A server can be good on Wi-Fi and bad on mobile data, or slow every evening. */
data class Situation(val isMobile: Boolean, /** Quarter of the day, 0 to 3. */ val dayPart: Int) {
    fun keyFor(serverId: String): String = "$serverId|${if (isMobile) "m" else "w"}$dayPart"
}

/** The experience with the servers as it counts in one situation. */
class ServerExperience(private val records: Map<String, ServerRecord> = emptyMap(), private val situation: Situation = Situation(false, 0), private val nowMs: Long = 0L) {
    /** Extra milliseconds that make an unreliable server lose against a slower steady one; 0 while little is known. */
    fun penaltyMs(serverId: String): Long {
        val here = record(situation, serverId)
        val onNetwork = (0..3).map { record(situation.copy(dayPart = it), serverId) }
        val tests = onNetwork.sumOf { it.tests }
        if (tests < MIN_TESTS) return 0L
        // This part of the day counts three times
        val share = (onNetwork.sumOf { it.failed } + 2 * here.failed) / (tests + 2 * here.tests + 1)
        return if (share < SMALL_SHARE) 0L else (share * FULL_PENALTY_MS).toLong()
    }

    /** The delay to expect here, or null when it was never measured in this situation. */
    fun typicalMs(serverId: String): Long? = record(situation, serverId).avgMs.toLong().takeIf { it > 0L }

    private fun record(at: Situation, serverId: String): ServerRecord = records[at.keyFor(serverId)]?.fadedTo(nowMs) ?: ServerRecord()

    private companion object {
        const val MIN_TESTS = 3.0
        const val SMALL_SHARE = 0.05
        const val FULL_PENALTY_MS = 2_000.0
    }
}

/**
 * Learns on the phone which servers are steady, per kind of network and part of the day. Nothing leaves the phone, and
 * no online service decides: it could not be reached just when every server is down.
 */
object ServerMemory {
    private const val PREFS_NAME = "opsdeck_vpn_server_memory"
    private const val KEY_RECORDS = "records"
    private const val MAX_RECORDS = 256

    /** Losing a server in use is worse than a failed test of an idle one. */
    private const val LOST_IN_USE_WEIGHT = 3.0
    private const val NEW_DELAY_SHARE = 0.3
    private val MAP_TYPE = object : TypeToken<Map<String, ServerRecord>>() {}.type
    private val lock = Any()
    private var records: Map<String, ServerRecord>? = null

    fun experience(context: Context, nowMs: Long = System.currentTimeMillis()): ServerExperience =
        ServerExperience(synchronized(lock) { load(context) }, situationNow(context, nowMs), nowMs)

    /** One round of tests, `serverId -> ms`. When no server answered, the phone itself was offline, so nothing is learned. */
    fun learn(context: Context, delaysMs: Map<String, Long>, nowMs: Long = System.currentTimeMillis()) {
        if (delaysMs.values.none { it > 0L }) return
        update(context) { withTests(it, situationNow(context, nowMs), delaysMs, nowMs) }
    }

    /** The server stopped carrying traffic while another one worked. */
    fun learnLost(context: Context, serverId: String, nowMs: Long = System.currentTimeMillis()) =
        update(context) { withLoss(it, situationNow(context, nowMs), serverId, nowMs) }

    internal fun withTests(all: Map<String, ServerRecord>, at: Situation, delaysMs: Map<String, Long>, nowMs: Long): Map<String, ServerRecord> =
        all + delaysMs.filterKeys { it.isNotBlank() }.map { (id, ms) ->
            val old = (all[at.keyFor(id)] ?: ServerRecord(atMs = nowMs)).fadedTo(nowMs)
            at.keyFor(id) to when {
                ms <= 0L -> old.copy(failed = old.failed + 1)
                old.avgMs <= 0.0 -> old.copy(ok = old.ok + 1, avgMs = ms.toDouble())
                else -> old.copy(ok = old.ok + 1, avgMs = old.avgMs + (ms - old.avgMs) * NEW_DELAY_SHARE)
            }
        }

    internal fun withLoss(all: Map<String, ServerRecord>, at: Situation, serverId: String, nowMs: Long): Map<String, ServerRecord> {
        val old = (all[at.keyFor(serverId)] ?: ServerRecord(atMs = nowMs)).fadedTo(nowMs)
        return all + (at.keyFor(serverId) to old.copy(failed = old.failed + LOST_IN_USE_WEIGHT))
    }

    private fun update(context: Context, change: (Map<String, ServerRecord>) -> Map<String, ServerRecord>) = synchronized(lock) {
        val next = change(load(context)).entries.sortedByDescending { it.value.atMs }.take(MAX_RECORDS).associate { it.key to it.value }
        records = next
        prefs(context).edit { putString(KEY_RECORDS, JsonCodecs.default.toJson(next, MAP_TYPE)) }
    }

    @Suppress("UNNECESSARY_SAFE_CALL", "USELESS_ELVIS")
    private fun load(context: Context): Map<String, ServerRecord> = records ?: try {
        val saved: Map<String, ServerRecord?>? = JsonCodecs.default.fromJson(prefs(context).getString(KEY_RECORDS, null), MAP_TYPE)
        saved.orEmpty().mapNotNull { (key, record) -> record?.let { key to it } }.toMap()
    } catch (e: JsonParseException) {
        SafeLog.w("ServerMemory", "Starting again: ${e.javaClass.simpleName}")
        emptyMap()
    }.also { records = it }

    private fun prefs(context: Context) = (context.applicationContext ?: context).getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private fun situationNow(context: Context, nowMs: Long): Situation =
        Situation(isOnMobileData(context), Calendar.getInstance().apply { timeInMillis = nowMs }.get(Calendar.HOUR_OF_DAY) / 6)

    /** Looks below the VPN, which hides the real network from [ConnectivityManager.getActiveNetwork]. */
    @Suppress("DEPRECATION")
    private fun isOnMobileData(context: Context): Boolean {
        val manager = context.getSystemService(ConnectivityManager::class.java) ?: return false
        // Some phones refuse to describe a network that is just going away
        val real = manager.allNetworks.mapNotNull { runCatching { manager.getNetworkCapabilities(it) }.getOrNull() }
            .filter { it.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) && !it.hasTransport(NetworkCapabilities.TRANSPORT_VPN) }
        return real.any { it.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) } &&
            real.none { it.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || it.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) }
    }

    internal fun resetInMemoryForTesting() = synchronized(lock) { records = null }
}
