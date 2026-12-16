package com.opsdeck.app.vpn

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.opsdeck.app.model.JsonCodecs
import com.opsdeck.app.model.MetricsHistoryDatabase
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Unit tests for 1.0.0-pre.15 Phase 2.4 SQLite migration of [VpnLatencyHistoryStore]
 * into [MetricsHistoryDatabase] (`opsdeck_metrics.db` v2).
 */
@RunWith(RobolectricTestRunner::class)
class Pre15SqliteHistoryMigrationTest {

    private lateinit var ctx: Context

    @Before
    fun setUp() {
        ctx = ApplicationProvider.getApplicationContext()
        VpnLatencyHistoryStore.clear(ctx)
        VpnLatencyHistoryStore.resetInMemoryForTesting()
    }

    @After
    fun tearDown() {
        VpnLatencyHistoryStore.clear(ctx)
        VpnLatencyHistoryStore.resetInMemoryForTesting()
    }

    @Test
    fun recordBatch_persistsToSqliteWithoutWritingPrefsJsonAndSurvivesRestart() {
        VpnLatencyHistoryStore.recordBatch(ctx, mapOf("golf" to 42L, "delta" to 120L), timestampMs = 1_000L)
        VpnLatencyHistoryStore.recordBatch(ctx, mapOf("golf" to 38L), timestampMs = 2_000L)

        // Verify legacy SharedPreferences JSON blob is NOT written
        val legacyPrefs = ctx.getSharedPreferences("opsdeck_vpn_latency_history", Context.MODE_PRIVATE)
        assertFalse(legacyPrefs.contains("history_map_json"))

        // Simulate cold process restart
        VpnLatencyHistoryStore.resetInMemoryForTesting()
        VpnLatencyHistoryStore.init(ctx)

        val reloaded = VpnLatencyHistoryStore.history.value
        assertEquals(listOf(42L, 38L), reloaded["golf"]?.map { it.delayMs })
        assertEquals(listOf(120L), reloaded["delta"]?.map { it.delayMs })
    }

    @Test
    fun recordBatch_enforcesRingBufferCapInSqlite() {
        for (i in 1..40) {
            VpnLatencyHistoryStore.recordBatch(ctx, mapOf("golf" to i.toLong()), timestampMs = i * 1_000L)
        }

        VpnLatencyHistoryStore.resetInMemoryForTesting()
        VpnLatencyHistoryStore.init(ctx)

        val samples = VpnLatencyHistoryStore.history.value["golf"].orEmpty()
        assertEquals(VpnLatencyHistoryStore.MAX_SAMPLES_PER_SERVER, samples.size)
        assertEquals(11L, samples.first().delayMs)
        assertEquals(40L, samples.last().delayMs)
    }

    @Test
    fun init_migratesLegacySharedPrefsJsonOnceAndRemovesLegacyKey() {
        val legacyMap = mapOf(
            "sg1" to listOf(
                VpnLatencySample(timestampMs = 5_000L, delayMs = 55L),
                VpnLatencySample(timestampMs = 6_000L, delayMs = 60L)
            )
        )
        val legacyPrefs = ctx.getSharedPreferences("opsdeck_vpn_latency_history", Context.MODE_PRIVATE)
        legacyPrefs.edit().putString("history_map_json", JsonCodecs.default.toJson(legacyMap)).commit()

        VpnLatencyHistoryStore.resetInMemoryForTesting()
        VpnLatencyHistoryStore.init(ctx)

        // Loaded into memory and legacy JSON removed
        assertEquals(listOf(55L, 60L), VpnLatencyHistoryStore.history.value["sg1"]?.map { it.delayMs })
        assertFalse(legacyPrefs.contains("history_map_json"))

        // Reload again from SQLite alone
        VpnLatencyHistoryStore.resetInMemoryForTesting()
        VpnLatencyHistoryStore.init(ctx)
        assertEquals(listOf(55L, 60L), VpnLatencyHistoryStore.history.value["sg1"]?.map { it.delayMs })
        assertTrue(MetricsHistoryDatabase.get(ctx).loadVpnLatencyHistory(30)["sg1"]?.size == 2)
    }

    @Test
    fun clear_removesAllRowsFromSqliteAndMemory() {
        VpnLatencyHistoryStore.recordBatch(ctx, mapOf("golf" to 50L), timestampMs = 1_000L)
        VpnLatencyHistoryStore.clear(ctx)

        assertTrue(VpnLatencyHistoryStore.history.value.isEmpty())
        assertTrue(MetricsHistoryDatabase.get(ctx).loadVpnLatencyHistory(30).isEmpty())
    }
}
