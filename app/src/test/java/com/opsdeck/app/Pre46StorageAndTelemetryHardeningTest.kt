package com.opsdeck.app

import com.opsdeck.app.model.FleetMetricsHistory
import com.opsdeck.app.model.Metric
import com.opsdeck.app.model.MetricSample
import com.opsdeck.app.model.MetricsHistoryDatabase
import com.opsdeck.app.model.NodeProbeScriptBuilder
import com.opsdeck.app.model.NodeTelemetryParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM regression tests for Cycle 8/10 (1.0.0-pre.46) storage & telemetry counter hardening:
 * - [MetricsHistoryDatabase.sanitizeMetricFloat] replaces NaN/Infinity with safe fallback.
 * - [NodeTelemetryParser.parseOciMeta] rejects NaN/Infinity/negative bandwidthGbps.
 * - [NodeProbeScriptBuilder.computeNetRateBps] returns 0 on counter wrap (server reboot) or zero elapsed time.
 * - [FleetMetricsHistory.slopePerHour] returns finite 0.0 on identical timestamps or non-finite samples.
 */
class Pre46StorageAndTelemetryHardeningTest {

    @Test
    fun metricsHistoryDatabase_sanitizeMetricFloat_guardsNonFiniteValues() {
        assertEquals(-1f, MetricsHistoryDatabase.sanitizeMetricFloat(Float.NaN), 0f)
        assertEquals(-1f, MetricsHistoryDatabase.sanitizeMetricFloat(Float.POSITIVE_INFINITY), 0f)
        assertEquals(-1f, MetricsHistoryDatabase.sanitizeMetricFloat(Float.NEGATIVE_INFINITY), 0f)
        assertEquals(42.5f, MetricsHistoryDatabase.sanitizeMetricFloat(42.5f), 0.001f)
    }

    @Test
    fun nodeTelemetryParser_parseOciMeta_rejectsNonFiniteAndNegativeBandwidth() {
        val nanJson = """{"shape":"VM.Standard.A1.Flex","shapeConfig":{"networkingBandwidthInGbps":"NaN"}}"""
        assertEquals(-1.0, NodeTelemetryParser.parseOciMeta(nanJson).bandwidthGbps, 0.0)

        val negJson = """{"shape":"VM.Standard.A1.Flex","shapeConfig":{"networkingBandwidthInGbps":-4.0}}"""
        assertEquals(-1.0, NodeTelemetryParser.parseOciMeta(negJson).bandwidthGbps, 0.0)

        val validJson = """{"shape":"VM.Standard.A1.Flex","shapeConfig":{"networkingBandwidthInGbps":2.0}}"""
        assertEquals(2.0, NodeTelemetryParser.parseOciMeta(validJson).bandwidthGbps, 0.001)
    }

    @Test
    fun counterWrapAndDegenerateSlopes_neverProduceNegativeOrNonFiniteMetrics() {
        // Server reboot causes byte counter reset (currentBytes < prevBytes)
        assertEquals(0L, NodeProbeScriptBuilder.computeNetRateBps(prevBytes = 9_000_000L, currentBytes = 12_000L, elapsedMs = 5_000L))
        // Zero or negative elapsed interval
        assertEquals(0L, NodeProbeScriptBuilder.computeNetRateBps(prevBytes = 1_000L, currentBytes = 5_000L, elapsedMs = 0L))
        assertEquals(0L, NodeProbeScriptBuilder.computeNetRateBps(prevBytes = 1_000L, currentBytes = 5_000L, elapsedMs = -100L))

        // Identical timestamps & NaN metrics in slopePerHour
        val samples = listOf(
            MetricSample(timestampMs = 10_000L, online = true, pingMs = 20, cpuPercent = Float.NaN, memPercent = 50f, diskPercent = 60f, rxBytesPerSec = 0L, txBytesPerSec = 0L, temperatureC = 40f),
            MetricSample(timestampMs = 10_000L, online = true, pingMs = 22, cpuPercent = 30f, memPercent = 50f, diskPercent = 60f, rxBytesPerSec = 0L, txBytesPerSec = 0L, temperatureC = 41f)
        )
        val slopeMem = FleetMetricsHistory.slopePerHour(samples, Metric.MEM)
        val slopeCpu = FleetMetricsHistory.slopePerHour(samples, Metric.CPU)
        assertTrue("Slope must be finite", slopeMem.isFinite() && slopeCpu.isFinite())
        assertEquals(0.0, slopeMem, 0.0)
        assertEquals(0.0, slopeCpu, 0.0)
    }
}
