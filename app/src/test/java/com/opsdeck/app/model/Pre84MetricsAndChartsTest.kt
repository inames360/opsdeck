package com.opsdeck.app.model

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.opsdeck.app.ui.components.formatAxisValue
import com.opsdeck.app.ui.components.niceAxis
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class Pre84MetricsAndChartsTest {

    @Test
    fun metricsHistoryDatabaseSanitizesFloatsAndPrunesHosts() {
        assertEquals(-1f, MetricsHistoryDatabase.sanitizeMetricFloat(Float.NaN), 0.001f)
        assertEquals(-1f, MetricsHistoryDatabase.sanitizeMetricFloat(Float.POSITIVE_INFINITY), 0.001f)
        assertEquals(42.5f, MetricsHistoryDatabase.sanitizeMetricFloat(42.5f), 0.001f)

        val ctx: Context = ApplicationProvider.getApplicationContext()
        val db = MetricsHistoryDatabase.get(ctx)
        val batch = (1..70).map { i ->
            "host-$i" to MetricSample(
                timestampMs = 1_000_000L + i,
                online = true,
                pingMs = 20,
                cpuPercent = if (i == 1) Float.NaN else 10f,
                memPercent = 30f,
                diskPercent = 40f,
                rxBytesPerSec = 100L,
                txBytesPerSec = 50L,
                temperatureC = 45f
            )
        }
        db.appendBatchAndPrune(batch, maxPerNode = 10)
        val loaded = db.loadAll(maxPerNode = 10)
        assertEquals("a big fleet keeps the charts of all its nodes", 70, loaded.size)

        val later = MetricSample(1_000_000L + 31L * 24 * 60 * 60_000L, true, 20, 10f, 30f, 40f, 100L, 50L, 45f)
        db.appendBatchAndPrune(listOf("host-1" to later), maxPerNode = 10)
        assertEquals("what is older than 30 days goes", mapOf("host-1" to 1), db.loadAll(maxPerNode = 10).mapValues { it.value.size })
    }

    @Test
    fun fleetMetricsHistoryMaintainsMonotonicTimestampsUnderClockSkew() {
        val ctx: Context = ApplicationProvider.getApplicationContext()
        val node = FleetNode(
            hostname = "skew-host",
            status = "online",
            resources = NodeResources(cpuPercent = 20.0, memoryTotalMb = 1000, memoryAvailableMb = 500)
        )
        FleetMetricsHistory.removeHost(ctx, "skew-host")
        FleetMetricsHistory.record(ctx, listOf(node), nowMs = 5_000_000L)
        FleetMetricsHistory.record(ctx, listOf(node), nowMs = 4_000_000L)
        val samples = FleetMetricsHistory.nodeSamples(ctx, "skew-host")
        assertTrue(samples.size >= 2)
        assertTrue(samples.last().timestampMs >= samples[samples.size - 2].timestampMs)
        assertEquals(0.0, FleetMetricsHistory.slopePerHour(samples, Metric.CPU), 0.001)
    }

    @Test
    fun benchmarkProtocolAndChartHelpersHandleEdgeCases() {
        assertTrue(BenchmarkProtocol.remoteCommand(1_000_000L).startsWith("LC_ALL=C curl"))
        val mbps = BenchmarkProtocol.parseRemoteResult("SB_BENCH|200|1000000|125000,5", expectedBytes = 1_000_000L)
        assertEquals(1.000004, mbps, 0.0001)

        val bogusErr = runCatching {
            BenchmarkProtocol.parseRemoteResult("SB_BENCH|200|1000000|1e15", expectedBytes = 1_000_000L)
        }.exceptionOrNull()
        assertTrue(bogusErr is IllegalStateException)

        val (zeroMax, _) = niceAxis(0f)
        assertTrue(zeroMax >= 1f)
        val (nanMax, _) = niceAxis(Float.NaN)
        assertTrue(nanMax >= 1f)
        assertEquals("0", formatAxisValue(Float.NaN))
        assertEquals("150", formatAxisValue(150f))
        assertEquals("1.5", formatAxisValue(1.5f))
    }
}
