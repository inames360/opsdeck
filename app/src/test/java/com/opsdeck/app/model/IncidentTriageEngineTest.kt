package com.opsdeck.app.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure JUnit4 test suite for PROMO-AI-01 Predictive Incident Triage Engine
 * (no Robolectric, no network, no MINA SSHD).
 */
class IncidentTriageEngineTest {

    private val baseNowMs = 1_762_000_000_000L
    private val oneHourMs = 3_600_000L

    private fun sample(
        timestampMs: Long,
        cpu: Float = 20f,
        mem: Float = 45f,
        disk: Float = 50f,
        rx: Long = 1_000L,
        tx: Long = 1_000L,
        ping: Int = 35
    ) = MetricSample(
        timestampMs = timestampMs,
        online = true,
        pingMs = ping,
        cpuPercent = cpu,
        memPercent = mem,
        diskPercent = disk,
        rxBytesPerSec = rx,
        txBytesPerSec = tx,
        temperatureC = 42f
    )

    // 1. disk growing fast -> CRITICAL first, etaHuman startsWith "~"
    @Test
    fun `1 disk growing fast ranks CRITICAL first and etaHuman startsWith tilde`() {
        val alerts = listOf(
            FleetAlert(
                id = "cpu_echo",
                hostname = "echo",
                title = "High CPU Usage",
                description = "CPU is at 78% on echo.",
                severity = AlertSeverity.WARNING
            ),
            FleetAlert(
                id = "disk_charlie",
                hostname = "charlie",
                title = "Low Disk Space",
                description = "Root filesystem is 86% full on charlie.",
                severity = AlertSeverity.WARNING
            )
        )
        // charlie disk grows from 84% to 86% over 2 hours (+1.0%/h) -> remaining 14% / 1.0%/h = ~14h
        val history = mapOf(
            "charlie" to listOf(
                sample(timestampMs = baseNowMs - 2 * oneHourMs, disk = 84f),
                sample(timestampMs = baseNowMs - oneHourMs, disk = 85f),
                sample(timestampMs = baseNowMs, disk = 86f)
            ),
            "echo" to listOf(
                sample(timestampMs = baseNowMs - oneHourMs, cpu = 78f),
                sample(timestampMs = baseNowMs, cpu = 78f)
            )
        )

        val ranked = IncidentTriageEngine.rank(
            alerts = alerts,
            history = history,
            certs = emptyList(),
            snoozedUntil = emptyMap(),
            nowMs = baseNowMs
        )

        assertTrue(ranked.isNotEmpty())
        val first = ranked.first()
        assertEquals("charlie", first.node)
        assertEquals("CRITICAL", first.severity)
        assertNotNull(first.etaHuman)
        assertTrue("Expected etaHuman to start with '~', got ${first.etaHuman}", first.etaHuman!!.startsWith("~"))
        assertEquals("~14h", first.etaHuman)
    }

    // 2. cert expiring in 6 days -> WARNING, etaHuman contains "day"
    @Test
    fun `2 cert expiring in 6 days emits WARNING incident with etaHuman containing day`() {
        val cert = SslCertificateInfo(
            domain = "golf.example.net",
            issuer = "Let's Encrypt",
            validFromTimestamp = baseNowMs - 84 * 24 * oneHourMs,
            expiryTimestamp = baseNowMs + 6 * 24 * oneHourMs,
            remainingDays = 6L,
            isReachable = true
        )

        val ranked = IncidentTriageEngine.rank(
            alerts = emptyList(),
            history = mapOf("golf" to listOf(sample(baseNowMs - oneHourMs), sample(baseNowMs))),
            certs = listOf(cert),
            snoozedUntil = emptyMap(),
            nowMs = baseNowMs
        )

        assertEquals(1, ranked.size)
        val incident = ranked.single()
        assertEquals("golf", incident.node)
        assertEquals("WARNING", incident.severity)
        assertNotNull(incident.etaHuman)
        assertTrue(incident.etaHuman!!.contains("day"))
        assertEquals("6 days", incident.etaHuman)
    }

    // 3. flat history -> trendWeight 0, base severity only
    @Test
    fun `3 flat history yields zero trendWeight and base severity priority only`() {
        val olderSampleTs = baseNowMs - 3 * oneHourMs
        val prevSampleTs = baseNowMs - 2 * oneHourMs
        val alert = FleetAlert(
            id = "cpu_alpha",
            hostname = "alpha",
            title = "High CPU Usage",
            description = "CPU is at 80% on alpha.",
            severity = AlertSeverity.WARNING,
            timestamp = prevSampleTs.toString()
        )
        val history = mapOf(
            "alpha" to listOf(
                sample(timestampMs = olderSampleTs, cpu = 80f),
                sample(timestampMs = prevSampleTs, cpu = 80f)
            )
        )

        assertEquals(0.0, FleetMetricsHistory.slopePerHour(history.getValue("alpha"), Metric.CPU), 1e-6)
        val ranked = IncidentTriageEngine.rank(
            alerts = listOf(alert),
            history = history,
            certs = emptyList(),
            snoozedUntil = emptyMap(),
            nowMs = baseNowMs
        )

        assertEquals(1, ranked.size)
        assertEquals(25, ranked.single().priority) // WARNING base severityWeight = 25, trend = 0, ETA = 0, recency = 0
    }

    // 4. empty history -> INFO "first probe" incident, no crash
    @Test
    fun `4 empty history emits single INFO first probe incident without crashing`() {
        val rankedFromEmptyMap = IncidentTriageEngine.rank(
            alerts = emptyList(),
            history = emptyMap(),
            certs = emptyList(),
            snoozedUntil = emptyMap(),
            nowMs = baseNowMs
        )
        assertEquals(1, rankedFromEmptyMap.size)
        val infoIncident = rankedFromEmptyMap.single()
        assertEquals("INFO", infoIncident.severity)
        assertEquals(10, infoIncident.priority)
        assertEquals("Not checked yet. Check this node once to see its state.", infoIncident.why)
        assertNull(infoIncident.etaHuman)
    }

    // 5. snoozed incident -> excluded
    @Test
    fun `5 snoozed incident is excluded while snooze window is active`() {
        val alert = FleetAlert(
            id = "disk_charlie",
            hostname = "charlie",
            title = "Low Disk Space",
            description = "Root filesystem is 85% full on charlie.",
            severity = AlertSeverity.WARNING
        )
        val history = mapOf(
            "charlie" to listOf(
                sample(baseNowMs - oneHourMs, disk = 84f),
                sample(baseNowMs, disk = 85f)
            )
        )
        val snoozed = mapOf("charlie|Low Disk Space" to (baseNowMs + 4 * oneHourMs))

        val ranked = IncidentTriageEngine.rank(
            alerts = listOf(alert),
            history = history,
            certs = emptyList(),
            snoozedUntil = snoozed,
            nowMs = baseNowMs
        )

        assertTrue("Snoozed incident must be excluded", ranked.isEmpty())
    }

    // 6. snooze expired -> reappears
    @Test
    fun `6 expired snooze allows incident to reappear`() {
        val alert = FleetAlert(
            id = "disk_charlie",
            hostname = "charlie",
            title = "Low Disk Space",
            description = "Root filesystem is 85% full on charlie.",
            severity = AlertSeverity.WARNING
        )
        val history = mapOf(
            "charlie" to listOf(
                sample(baseNowMs - oneHourMs, disk = 84f),
                sample(baseNowMs, disk = 85f)
            )
        )
        val expiredSnooze = mapOf("charlie|Low Disk Space" to (baseNowMs - 1_000L))

        val ranked = IncidentTriageEngine.rank(
            alerts = listOf(alert),
            history = history,
            certs = emptyList(),
            snoozedUntil = expiredSnooze,
            nowMs = baseNowMs
        )

        assertEquals(1, ranked.size)
        assertEquals("charlie|Low Disk Space", ranked.single().id)
    }

    // 7. tie-break: same priority -> configured region order (test catalog: DE < NL < UK), then hostname
    @Test
    fun `7 tie break with identical priority orders by configured region order then hostname`() {
        val hosts = listOf("golf", "delta", "charlie", "alpha")
        val alerts = hosts.map { host ->
            FleetAlert(
                id = "failed_svc_$host",
                hostname = host,
                title = "Failed Systemd Services",
                description = "$host has 1 failed systemd service.",
                severity = AlertSeverity.WARNING,
                timestamp = (baseNowMs - 2 * oneHourMs).toString()
            )
        }
        val history = hosts.associateWith {
            listOf(
                sample(baseNowMs - 3 * oneHourMs),
                sample(baseNowMs - 2 * oneHourMs)
            )
        }

        val ranked = IncidentTriageEngine.rank(
            alerts = alerts,
            history = history,
            certs = emptyList(),
            snoozedUntil = emptyMap(),
            nowMs = baseNowMs
        )

        assertEquals(listOf("DE", "DE", "NL", "UK"), ranked.map { it.region })
        assertEquals(listOf("alpha", "charlie", "delta", "golf"), ranked.map { it.node })
    }

    // 8. negative disk slope -> no false "full" ETA
    @Test
    fun `8 negative disk slope produces null etaHuman and no false full ETA`() {
        val alert = FleetAlert(
            id = "disk_alpha",
            hostname = "alpha",
            title = "Low Disk Space",
            description = "Root filesystem is 82% full on alpha.",
            severity = AlertSeverity.WARNING
        )
        // Disk usage decreased from 88% to 82% (-6%/h after log cleanup)
        val history = mapOf(
            "alpha" to listOf(
                sample(baseNowMs - oneHourMs, disk = 88f),
                sample(baseNowMs, disk = 82f)
            )
        )

        val ranked = IncidentTriageEngine.rank(
            alerts = listOf(alert),
            history = history,
            certs = emptyList(),
            snoozedUntil = emptyMap(),
            nowMs = baseNowMs
        )

        assertEquals(1, ranked.size)
        assertNull("Negative disk slope must not emit a full ETA", ranked.single().etaHuman)
    }

    // 9. mem slope below threshold -> etaHuman null
    @Test
    fun `9 memory slope below threshold leaves etaHuman null`() {
        val alert = FleetAlert(
            id = "mem_echo",
            hostname = "echo",
            title = "Low Available Memory",
            description = "echo has only 320 MB free RAM remaining.",
            severity = AlertSeverity.WARNING
        )
        // Memory rose from 85.0% to 85.2% over 1 hour (+0.2%/h <= 0.5%/h threshold)
        val history = mapOf(
            "echo" to listOf(
                sample(baseNowMs - oneHourMs, mem = 85.0f),
                sample(baseNowMs, mem = 85.2f)
            )
        )

        val ranked = IncidentTriageEngine.rank(
            alerts = listOf(alert),
            history = history,
            certs = emptyList(),
            snoozedUntil = emptyMap(),
            nowMs = baseNowMs
        )

        assertEquals(1, ranked.size)
        assertNull(ranked.single().etaHuman)
    }

    // QA regression: delta at 35% memory, rising over a few minutes of refreshes, was ranked CRITICAL "exhaustion in ~8h"
    @Test
    fun `short-window memory rise at moderate usage raises no incident`() {
        val minute = 60_000L
        val history = mapOf(
            "delta" to listOf(
                sample(baseNowMs - 10 * minute, mem = 33f),
                sample(baseNowMs - 5 * minute, mem = 34f),
                sample(baseNowMs, mem = 35f)
            )
        )

        val ranked = IncidentTriageEngine.rank(
            alerts = emptyList(),
            history = history,
            certs = emptyList(),
            snoozedUntil = emptyMap(),
            nowMs = baseNowMs
        )

        assertTrue(ranked.none { it.category == "Low Available Memory" })
    }

    // 10. two nodes same category -> both present, ranked by ETA
    @Test
    fun `10 two nodes in the same category are both present and ranked by sooner ETA`() {
        val alerts = listOf(
            FleetAlert(
                id = "disk_alpha",
                hostname = "alpha",
                title = "Low Disk Space",
                description = "Root filesystem is 84% full on alpha.",
                severity = AlertSeverity.WARNING
            ),
            FleetAlert(
                id = "disk_hotel",
                hostname = "hotel",
                title = "Low Disk Space",
                description = "Root filesystem is 92% full on hotel.",
                severity = AlertSeverity.CRITICAL
            )
        )
        // alpha: 84% growing at +1%/h -> ETA 16h; hotel: 92% growing at +2%/h -> ETA 4h
        val history = mapOf(
            "alpha" to listOf(
                sample(baseNowMs - oneHourMs, disk = 83f),
                sample(baseNowMs, disk = 84f)
            ),
            "hotel" to listOf(
                sample(baseNowMs - oneHourMs, disk = 90f),
                sample(baseNowMs, disk = 92f)
            )
        )

        val ranked = IncidentTriageEngine.rank(
            alerts = alerts,
            history = history,
            certs = emptyList(),
            snoozedUntil = emptyMap(),
            nowMs = baseNowMs
        )

        assertEquals(2, ranked.size)
        assertEquals("hotel", ranked[0].node)
        assertEquals("~4h", ranked[0].etaHuman)
        assertEquals("alpha", ranked[1].node)
        assertEquals("~16h", ranked[1].etaHuman)
    }

    // 11. priority clamped to [0,100]
    @Test
    fun `11 priority is strictly clamped to 0 through 100`() {
        // Maximum possible raw score: CRITICAL (50) + trend (20) + ETA <6h (25) + recency <1h (10) = 105 -> clamped to 100
        val maxClamped = IncidentTriageEngine.computePriority(
            severity = "CRITICAL",
            slope = 5.0,
            etaHours = 2.0,
            firstSeenMs = baseNowMs - 60_000L,
            nowMs = baseNowMs,
            isSnoozed = false
        )
        assertEquals(100, maxClamped)

        // Minimum possible raw score: INFO (10) + snoozed (-100) = -90 -> clamped to 0
        val minClamped = IncidentTriageEngine.computePriority(
            severity = "INFO",
            slope = 0.0,
            etaHours = null,
            firstSeenMs = baseNowMs - 5 * oneHourMs,
            nowMs = baseNowMs,
            isSnoozed = true
        )
        assertEquals(0, minClamped)
    }

    // 12. why is non-empty for every incident
    @Test
    fun `12 why sentence is non-empty for every emitted incident across alerts certs and empty baselines`() {
        val alerts = listOf(
            FleetAlert(
                id = "blank_desc_charlie",
                hostname = "charlie",
                title = "High CPU Usage",
                description = "",
                severity = AlertSeverity.WARNING
            )
        )
        val certs = listOf(
            SslCertificateInfo(
                domain = "india.example.net",
                issuer = "Let's Encrypt",
                validFromTimestamp = baseNowMs - 80 * 24 * oneHourMs,
                expiryTimestamp = baseNowMs + 10 * 24 * oneHourMs,
                remainingDays = 10L,
                isReachable = true
            )
        )
        val history = mapOf(
            "charlie" to listOf(sample(baseNowMs - oneHourMs, cpu = 82f), sample(baseNowMs, cpu = 86f)),
            "foxtrot" to emptyList()
        )

        val ranked = IncidentTriageEngine.rank(
            alerts = alerts,
            history = history,
            certs = certs,
            snoozedUntil = emptyMap(),
            nowMs = baseNowMs
        )

        assertEquals(3, ranked.size)
        ranked.forEach { incident ->
            assertFalse("Incident ${incident.id} must have a non-empty why explanation", incident.why.isBlank())
        }
    }
}
