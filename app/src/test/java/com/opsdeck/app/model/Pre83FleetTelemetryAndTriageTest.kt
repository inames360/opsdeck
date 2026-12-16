package com.opsdeck.app.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Pre83FleetTelemetryAndTriageTest {

    @Test
    fun nodeTelemetryParserHandlesCommaDecimalsAndExtremeValues() {
        assertEquals(1.25, NodeTelemetryParser.parseLocaleDouble("1,25")!!, 0.001)
        assertEquals(42.5, NodeTelemetryParser.parseLocaleDouble(" 42.5 ")!!, 0.001)
        assertNull(NodeTelemetryParser.parseLocaleDouble("NaN"))
        assertNull(NodeTelemetryParser.parseLocaleDouble("Infinity"))
        assertNull(NodeTelemetryParser.parseLocaleDouble(""))

        assertEquals(42.5, NodeTelemetryParser.parseThermalCelsius("42,5")!!, 0.001)
        assertEquals(42.5, NodeTelemetryParser.parseThermalCelsius("42500")!!, 0.001)
        assertNull(NodeTelemetryParser.parseThermalCelsius("-5,0"))
        assertNull(NodeTelemetryParser.parseThermalCelsius("250.0"))

        assertEquals(100.0, NodeTelemetryParser.clampPercent(145.0), 0.001)
        assertEquals(-1.0, NodeTelemetryParser.clampPercent(Double.NaN), 0.001)
        assertEquals(-1.0, NodeTelemetryParser.clampPercent(-2.0), 0.001)
        assertEquals(55.5, NodeTelemetryParser.clampPercent(55.5), 0.001)
    }

    @Test
    fun fleetTelemetryMergerRejectsStaleOverwriteAndSanitizesOutOfRangeMetrics() {
        val latest = FleetNode(
            hostname = "n1",
            publicIp = "198.51.100.10",
            status = "online",
            resources = NodeResources(probedAtMs = 2_000L, cpuPercent = 25.0)
        )
        val staleRefreshed = latest.copy(
            resources = NodeResources(probedAtMs = 1_000L, cpuPercent = 99.0)
        )
        val mergedStale = FleetTelemetryMerger.mergeTelemetry(listOf(latest), listOf(staleRefreshed))
        assertEquals(25.0, mergedStale.first().resources.cpuPercent, 0.001)
        assertEquals(2_000L, mergedStale.first().resources.probedAtMs)

        val newerRefreshed = latest.copy(
            resources = NodeResources(probedAtMs = 3_000L, cpuPercent = 40.0)
        )
        val mergedNew = FleetTelemetryMerger.mergeTelemetry(listOf(latest), listOf(newerRefreshed))
        assertEquals(40.0, mergedNew.first().resources.cpuPercent, 0.001)

        val corrupted = FleetNode(
            hostname = "n2",
            resources = NodeResources(
                cpuPercent = 250.0,
                diskUsedPercent = 130,
                memoryTotalMb = 4096,
                memoryAvailableMb = 8000
            )
        )
        val sanitized = FleetTelemetryMerger.sanitizeDecodedNode(corrupted)!!
        assertEquals(100.0, sanitized.resources.cpuPercent, 0.001)
        assertEquals(100, sanitized.resources.diskUsedPercent)
        assertEquals(4096, sanitized.resources.memoryAvailableMb)
    }
}
