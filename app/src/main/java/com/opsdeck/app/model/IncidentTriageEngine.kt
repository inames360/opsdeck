package com.opsdeck.app.model

import com.google.gson.JsonParser
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Pure, synchronous, deterministic Predictive Incident Triage Engine (PROMO-AI-01).
 * Ranks active fleet alerts, rolling telemetry ring-buffer trends, and cached TLS certificate
 * expiries with zero SSH calls, zero coroutines, and zero I/O.
 */
object IncidentTriageEngine {

    const val SLOPE_THRESHOLD_PCT_PER_HOUR = 0.5

    /** Minimum history span before a trend is extrapolated into an exhaustion ETA (minutes of samples are noise). */
    const val MIN_TREND_SPAN_MS = 60 * 60 * 1000L

    /** Memory is volatile (page cache, short spikes): only project exhaustion once usage is already substantial. */
    const val MEM_TREND_MIN_PERCENT = 50.0

    /** Time covered by the samples the slope uses (the last 10, as in FleetMetricsHistory.slopePerHour). */
    internal fun trendSpanMs(samples: List<MetricSample>, window: Int = 10): Long {
        if (samples.size < 2) return 0L
        val tail = samples.takeLast(window)
        return (tail.last().timestampMs - tail.first().timestampMs).coerceAtLeast(0L)
    }

    internal fun trendSpanMsForMetric(samples: List<MetricSample>, metric: Metric, window: Int = 10): Long {
        // The same samples as the slope: after an outage only the few newest ones have values, however old the ones before are
        val tail = samples.takeLast(window)
        val valid = when (metric) {
            Metric.DISK -> tail.filter { it.diskPercent >= 0f }
            Metric.MEM -> tail.filter { it.memPercent >= 0f }
            Metric.CPU -> tail.filter { it.cpuPercent >= 0f }
            Metric.RX, Metric.TX, Metric.PING -> tail
        }
        return trendSpanMs(valid, window)
    }

    private fun hasTrendSpan(samples: List<MetricSample>, metric: Metric): Boolean =
        trendSpanMsForMetric(samples, metric) >= MIN_TREND_SPAN_MS
    private const val EPS = 1e-6
    private const val ONE_HOUR_MS = 3_600_000L
    const val DEFAULT_SNOOZE_DURATION_MS = 4 * ONE_HOUR_MS
    private val PERCENT_NUMBER_REGEX = Regex("""(\d+)%""")
    private val INTEGER_NUMBER_REGEX = Regex("""(\d+)""")

    private val REGION_ORDER: Map<String, Int>
        get() = com.opsdeck.app.config.AppCatalog.current.regionRules.triageOrder.mapIndexed { i, code -> code.uppercase() to i }.toMap()

    private val KNOWN_NODE_REGIONS: Map<String, String>
        get() = FleetDataRepository.getInitialNodes().associate { it.hostname.lowercase() to it.regionShortCode }

    /**
     * Ranks incidents from cached [alerts], [history] ring buffers, [certs], and [snoozedUntil].
     *
     * Formula:
     * `priority = severityWeight + trendWeight + timeToImpactWeight + recencyWeight - snoozePenalty`
     * clamped to `[0, 100]`, sorted descending by priority, then by numeric ETA ascending when tied,
     * then by the configured region order, then by hostname ascending.
     */
    fun rank(
        alerts: List<ActiveAlert>,
        history: Map<String, List<MetricSample>>,
        certs: List<SslCertificateInfo>,
        snoozedUntil: Map<String, Long>,
        nowMs: Long = System.currentTimeMillis(),
        nodes: List<FleetNode> = FleetInventory.INITIAL_NODES
    ): List<TriageIncident> {
        val snoozes = lowercaseKeys(snoozedUntil)
        val normalizedHistory = history.entries.associate { (k, v) -> k.lowercase() to v }
        val scored = mutableListOf<ScoredIncident>()
        val coveredKeys = HashSet<String>()
        val emittedIncidentIds = HashSet<String>()

        fun claimIncidentId(baseId: String, fallbackSuffix: String = ""): String {
            if (emittedIncidentIds.add(baseId)) return baseId
            if (fallbackSuffix.isNotBlank()) {
                val candidate = "$baseId|$fallbackSuffix"
                if (emittedIncidentIds.add(candidate)) return candidate
            }
            var idx = 2
            while (!emittedIncidentIds.add("$baseId#$idx")) idx++
            return "$baseId#$idx"
        }

        // 1. Evaluate all active FleetHealthMonitor alerts enriched with history slopes & ETAs
        for (alert in alerts) {
            val hostKey = alert.hostname.trim().lowercase()
            val samples = normalizedHistory[hostKey].orEmpty()
            val category = alert.title.ifBlank { "Node Alert" }
            val baseId = "${alert.hostname}|$category"
            coveredKeys.add("${hostKey}|${category.lowercase()}")

            if (isSnoozed(baseId, alert.id, snoozes, nowMs)) {
                continue
            }
            val incidentId = claimIncidentId(baseId, alert.id)
            if (incidentId != baseId && isSnoozed(incidentId, alert.id, snoozes, nowMs)) {
                continue
            }

            val region = regionForHost(alert.hostname)
            val hasHistory = samples.isNotEmpty()
            val firstSeenMs = parseFirstSeenMs(alert, samples, nowMs)

            val (slope, etaHours, etaHuman, extraWhy) = evaluateTelemetryTrendAndEta(
                category = category,
                alert = alert,
                samples = samples
            )

            val effectiveSeverity = if (
                category.equals("Low Disk Space", ignoreCase = true) &&
                etaHours != null && etaHours < 24.0
            ) {
                "CRITICAL"
            } else {
                alert.severity.name
            }

            val priority = if (!hasHistory) {
                // If history for a node is empty: priority = severityWeight only (no trend/ETA)
                severityWeight(effectiveSeverity).coerceIn(0, 100)
            } else {
                computePriority(
                    severity = effectiveSeverity,
                    slope = slope,
                    etaHours = etaHours,
                    firstSeenMs = firstSeenMs,
                    nowMs = nowMs,
                    isSnoozed = false
                )
            }

            val whyText = buildString {
                val base = alert.description.trim()
                if (base.isNotEmpty()) append(base) else append("$category detected on ${alert.hostname}.")
                if (!extraWhy.isNullOrBlank()) {
                    if (!endsWith(".")) append(".")
                    append(" ")
                    append(extraWhy)
                }
            }

            scored.add(
                ScoredIncident(
                    incident = TriageIncident(
                        id = incidentId,
                        node = alert.hostname,
                        region = region,
                        category = category,
                        severity = effectiveSeverity,
                        priority = priority,
                        why = whyText,
                        etaHuman = if (hasHistory) etaHuman else null,
                        firstSeenMs = firstSeenMs,
                        actions = actionsForCategory(category)
                    ),
                    etaSortHours = if (hasHistory && etaHours != null) etaHours else Double.MAX_VALUE
                )
            )
        }

        // 2. Evaluate proactive Disk / Memory trend incidents directly from history when not already in alerts
        for ((hostKey, samples) in normalizedHistory) {
            if (samples.isEmpty()) continue
            val displayHost = hostKey
            val region = regionForHost(displayHost)
            val latest = samples.last()
            val firstSeenMs = latest.timestampMs.takeIf { it > 0L } ?: nowMs

            // Check Disk growth trend
            val diskCategory = "Low Disk Space"
            val diskKey = "$hostKey|${diskCategory.lowercase()}"
            if (diskKey !in coveredKeys && latest.diskPercent >= 0f) {
                val diskSlope = FleetMetricsHistory.slopePerHour(samples, Metric.DISK)
                val diskEtaHours = if (hasTrendSpan(samples, Metric.DISK)) {
                    computeExhaustionEtaHours(latest.diskPercent.toDouble(), diskSlope)
                } else {
                    null
                }
                if (latest.diskPercent >= FleetHealthMonitor.DISK_WARNING_PERCENT ||
                    (diskEtaHours != null && diskEtaHours < 72.0)
                ) {
                    val baseId = "$displayHost|$diskCategory"
                    coveredKeys.add(diskKey)
                    if (!isSnoozed(baseId, "disk_$hostKey", snoozes, nowMs)) {
                        val incidentId = claimIncidentId(baseId, "disk_$hostKey")
                        val isCrit = latest.diskPercent >= FleetHealthMonitor.DISK_CRITICAL_PERCENT ||
                            (diskEtaHours != null && diskEtaHours < 24.0)
                        val sev = if (isCrit) "CRITICAL" else "WARNING"
                        val etaHuman = formatEtaHours(diskEtaHours)
                        val priority = computePriority(
                            severity = sev,
                            slope = diskSlope,
                            etaHours = diskEtaHours,
                            firstSeenMs = firstSeenMs,
                            nowMs = nowMs,
                            isSnoozed = false
                        )
                        val why = if (diskEtaHours != null) {
                            "Disk is ${latest.diskPercent.roundToInt()}% full on $displayHost and growing at +${formatRate(diskSlope)}%/h (exhaustion in $etaHuman)."
                        } else {
                            "Disk is ${latest.diskPercent.roundToInt()}% full on $displayHost with stable usage."
                        }
                        scored.add(
                            ScoredIncident(
                                incident = TriageIncident(
                                    id = incidentId,
                                    node = displayHost,
                                    region = region,
                                    category = diskCategory,
                                    severity = sev,
                                    priority = priority,
                                    why = why,
                                    etaHuman = etaHuman,
                                    firstSeenMs = firstSeenMs,
                                    actions = actionsForCategory(diskCategory),
                                    isForecast = etaHuman != null && latest.diskPercent < FleetHealthMonitor.DISK_WARNING_PERCENT
                                ),
                                etaSortHours = diskEtaHours ?: Double.MAX_VALUE
                            )
                        )
                    }
                }
            }

            // Check Memory growth trend
            val memCategory = "Low Available Memory"
            val memKey = "$hostKey|${memCategory.lowercase()}"
            if (memKey !in coveredKeys && latest.memPercent >= 0f) {
                val memSlope = FleetMetricsHistory.slopePerHour(samples, Metric.MEM)
                val memEtaHours = if (hasTrendSpan(samples, Metric.MEM) && latest.memPercent >= MEM_TREND_MIN_PERCENT) {
                    computeExhaustionEtaHours(latest.memPercent.toDouble(), memSlope)
                } else {
                    null
                }
                if (latest.memPercent >= 85f || (memEtaHours != null && memEtaHours < 72.0)) {
                    val baseId = "$displayHost|$memCategory"
                    coveredKeys.add(memKey)
                    if (!isSnoozed(baseId, "mem_$hostKey", snoozes, nowMs)) {
                        val incidentId = claimIncidentId(baseId, "mem_$hostKey")
                        val isCrit = latest.memPercent >= 95f || (memEtaHours != null && memEtaHours < 12.0)
                        val sev = if (isCrit) "CRITICAL" else "WARNING"
                        val etaHuman = formatEtaHours(memEtaHours)
                        val priority = computePriority(
                            severity = sev,
                            slope = memSlope,
                            etaHours = memEtaHours,
                            firstSeenMs = firstSeenMs,
                            nowMs = nowMs,
                            isSnoozed = false
                        )
                        val why = if (memEtaHours != null) {
                            "Memory usage is ${latest.memPercent.roundToInt()}% on $displayHost and rising at +${formatRate(memSlope)}%/h (exhaustion in $etaHuman)."
                        } else {
                            "Memory usage is ${latest.memPercent.roundToInt()}% on $displayHost with slope below threshold."
                        }
                        scored.add(
                            ScoredIncident(
                                incident = TriageIncident(
                                    id = incidentId,
                                    node = displayHost,
                                    region = region,
                                    category = memCategory,
                                    severity = sev,
                                    priority = priority,
                                    why = why,
                                    etaHuman = etaHuman,
                                    firstSeenMs = firstSeenMs,
                                    actions = actionsForCategory(memCategory),
                                    isForecast = etaHuman != null && latest.memPercent < 85f
                                ),
                                etaSortHours = memEtaHours ?: Double.MAX_VALUE
                            )
                        )
                    }
                }
            }
        }

        // 3. Evaluate cached TLS certificate expiries and trust-chain validation
        for (cert in certs) {
            if (cert.isReachable && cert.isTrustedChain && cert.remainingDays > 30L) continue
            if (cert.maybeNoWebsite) continue
            val host = hostFromDomain(cert.domain)
            val category = certificateCategory(cert)
            // The whole domain: "www" alone is the same for every website
            val baseId = certificateIncidentId(cert)
            val domainKey = cert.domain.trim().lowercase()
            if (isSnoozed(baseId, "cert_$domainKey", snoozes, nowMs)) {
                continue
            }
            val incidentId = claimIncidentId(baseId, domainKey)
            if (incidentId != baseId && isSnoozed(incidentId, "cert_$domainKey", snoozes, nowMs)) {
                continue
            }
            val days = cert.remainingDays.coerceAtLeast(0L)
            val etaHours = if (cert.isReachable && cert.isTrustedChain) days * 24.0 else 0.0
            val etaHuman = if (cert.isReachable) {
                if (days == 1L) "1 day" else "$days days"
            } else {
                null
            }
            val sev = when {
                !cert.isReachable || !cert.isTrustedChain || days <= 2L -> "CRITICAL"
                else -> "WARNING"
            }
            val firstSeenMs = cert.validFromTimestamp.takeIf { it > 0L } ?: (nowMs - 2 * ONE_HOUR_MS)
            val priority = computePriority(
                severity = sev,
                slope = 0.0,
                etaHours = etaHours,
                firstSeenMs = firstSeenMs,
                nowMs = nowMs,
                isSnoozed = false
            )
            val why = when {
                !cert.isReachable ->
                    "TLS certificate endpoint for ${cert.domain} is unreachable (${cert.errorMessage ?: "handshake failed"})."
                !cert.isTrustedChain ->
                    "TLS certificate for ${cert.domain} failed trust validation (${cert.trustWarning ?: "untrusted chain or hostname mismatch"})."
                else ->
                    "TLS certificate for ${cert.domain} (issued by ${cert.issuer}) expires in $etaHuman."
            }
            scored.add(
                ScoredIncident(
                    incident = TriageIncident(
                        id = incidentId,
                        node = host,
                        region = regionForHost(host),
                        category = category,
                        severity = sev,
                        priority = priority,
                        why = why,
                        etaHuman = etaHuman,
                        firstSeenMs = firstSeenMs,
                        // A website has often no node of the same name
                        actions = actionsForCategory(category).filter { action ->
                            action.kind != TriageActionKind.OPEN_NODE_DETAIL || nodes.any { it.hostname.equals(host, ignoreCase = true) }
                        }
                    ),
                    etaSortHours = etaHours
                )
            )
        }

        // 4. Empty history rule: if history for a node is empty (or entire history map is empty with no incidents),
        // emit a single INFO incident with why="Not checked yet. Check this node once to see its state.", etaHuman=null, priority=severityWeight only.
        val emptyHistoryNodes = normalizedHistory.filter { it.value.isEmpty() }.keys
        if (emptyHistoryNodes.isNotEmpty()) {
            for (emptyHost in emptyHistoryNodes.sorted()) {
                val hasIncidentForNode = scored.any { it.incident.node.equals(emptyHost, ignoreCase = true) }
                if (!hasIncidentForNode) {
                    val category = "Baseline Probe"
                    val baseId = "$emptyHost|$category"
                    if (!isSnoozed(baseId, "baseline_$emptyHost", snoozes, nowMs)) {
                        val incidentId = claimIncidentId(baseId, "baseline_$emptyHost")
                        scored.add(
                            ScoredIncident(
                                incident = TriageIncident(
                                    id = incidentId,
                                    node = emptyHost,
                                    region = regionForHost(emptyHost),
                                    category = category,
                                    severity = "INFO",
                                    priority = severityWeight("INFO"),
                                    why = "Not checked yet. Check this node once to see its state.",
                                    etaHuman = null,
                                    firstSeenMs = nowMs,
                                    actions = actionsForCategory(category)
                                ),
                                etaSortHours = Double.MAX_VALUE
                            )
                        )
                    }
                }
            }
        } else if (normalizedHistory.isEmpty() && scored.isEmpty()) {
            val defaultHost = nodes.firstOrNull()?.hostname?.takeIf { it.isNotBlank() } ?: "fleet"
            val category = "Baseline Probe"
            val baseId = "$defaultHost|$category"
            if (!isSnoozed(baseId, "baseline_$defaultHost", snoozes, nowMs)) {
                val incidentId = claimIncidentId(baseId, "baseline_$defaultHost")
                scored.add(
                    ScoredIncident(
                        incident = TriageIncident(
                            id = incidentId,
                            node = defaultHost,
                            region = regionForHost(defaultHost),
                            category = category,
                            severity = "INFO",
                            priority = severityWeight("INFO"),
                            why = "Not checked yet. Check this node once to see its state.",
                            etaHuman = null,
                            firstSeenMs = nowMs,
                            actions = actionsForCategory(category)
                        ),
                        etaSortHours = Double.MAX_VALUE
                    )
                )
            }
        }

        return scored
            .sortedWith(
                compareByDescending<ScoredIncident> { it.incident.priority }
                    .thenBy { it.etaSortHours }
                    .thenBy { regionRank(it.incident.region) }
                    .thenBy { it.incident.node.lowercase() }
            )
            .map { it.incident }
    }

    /**
     * [rank] for the [nodes] the app has. The history can still hold nodes that an import took away, and without any node
     * there is nothing to check yet.
     */
    fun rankForNodes(
        nodes: List<FleetNode>,
        alerts: List<ActiveAlert>,
        history: Map<String, List<MetricSample>>,
        certs: List<SslCertificateInfo>,
        snoozedUntil: Map<String, Long>,
        nowMs: Long = System.currentTimeMillis()
    ): List<TriageIncident> {
        val names = nodes.map { it.hostname.lowercase() }.toSet()
        val ranked = rank(alerts, history.filterKeys { it.lowercase() in names }, certs, snoozedUntil, nowMs, nodes)
        return if (nodes.isEmpty()) ranked.filterNot { it.category == "Baseline Probe" } else ranked
    }

    /** True while the user muted or snoozed [alert]. The background checks ask this before they notify. */
    fun isHiddenByUser(alert: ActiveAlert, snoozedUntil: Map<String, Long>, nowMs: Long): Boolean =
        isSnoozed("${alert.hostname}|${alert.title.ifBlank { "Node Alert" }}", alert.id, lowercaseKeys(snoozedUntil), nowMs)

    /** The same for the alert of a certificate. */
    fun isHiddenByUser(cert: SslCertificateInfo, snoozedUntil: Map<String, Long>, nowMs: Long): Boolean =
        isSnoozed(certificateIncidentId(cert), "cert_${cert.domain.trim().lowercase()}", lowercaseKeys(snoozedUntil), nowMs)

    private fun certificateCategory(cert: SslCertificateInfo): String =
        if (cert.isReachable && !cert.isTrustedChain) "TLS Certificate Trust" else "TLS Certificate Expiry"

    private fun certificateIncidentId(cert: SslCertificateInfo): String =
        "${cert.domain.trim().lowercase()}|${certificateCategory(cert)}"

    internal fun severityWeight(severity: String): Int = when (severity.uppercase()) {
        "CRITICAL" -> 50
        "WARNING" -> 25
        else -> 10
    }

    internal fun trendWeight(slope: Double): Int =
        if (slope > SLOPE_THRESHOLD_PCT_PER_HOUR) 20 else 0

    internal fun timeToImpactWeight(etaHours: Double?): Int = when {
        etaHours == null || etaHours < 0.0 || !etaHours.isFinite() -> 0
        etaHours < 6.0 -> 25
        etaHours < 24.0 -> 15
        etaHours < 72.0 -> 5
        else -> 0
    }

    internal fun recencyWeight(firstSeenMs: Long, nowMs: Long): Int =
        if (firstSeenMs > 0L && (nowMs - firstSeenMs) in 0L until ONE_HOUR_MS) 10 else 0

    internal fun computePriority(
        severity: String,
        slope: Double,
        etaHours: Double?,
        firstSeenMs: Long,
        nowMs: Long,
        isSnoozed: Boolean
    ): Int {
        val raw = severityWeight(severity) +
            trendWeight(slope) +
            timeToImpactWeight(etaHours) +
            recencyWeight(firstSeenMs, nowMs) -
            (if (isSnoozed) 100 else 0)
        return raw.coerceIn(0, 100)
    }

    internal fun computeExhaustionEtaHours(currentPercent: Double, growthPctPerHour: Double): Double? {
        if (growthPctPerHour <= SLOPE_THRESHOLD_PCT_PER_HOUR) return null
        val remainingPct = (100.0 - currentPercent.coerceIn(0.0, 100.0))
        return remainingPct / max(growthPctPerHour, EPS)
    }

    internal fun formatEtaHours(etaHours: Double?): String? {
        if (etaHours == null || !etaHours.isFinite() || etaHours < 0.0) return null
        return if (etaHours < 48.0) {
            "~${etaHours.roundToInt().coerceAtLeast(1)}h"
        } else {
            "~${(etaHours / 24.0).roundToInt().coerceAtLeast(2)} days"
        }
    }

    private fun evaluateTelemetryTrendAndEta(
        category: String,
        alert: ActiveAlert,
        samples: List<MetricSample>
    ): Quad<Double, Double?, String?, String?> {
        if (samples.size < 2) return Quad(0.0, null, null, null)
        val latest = samples.last()
        return when {
            category.contains("Disk", ignoreCase = true) -> {
                val slope = FleetMetricsHistory.slopePerHour(samples, Metric.DISK)
                val currentDisk = if (latest.diskPercent >= 0f) {
                    latest.diskPercent.toDouble()
                } else {
                    PERCENT_NUMBER_REGEX.find(alert.description)?.groupValues?.getOrNull(1)?.toDoubleOrNull() ?: 80.0
                }
                val etaHours = if (hasTrendSpan(samples, Metric.DISK)) computeExhaustionEtaHours(currentDisk, slope) else null
                val etaHuman = formatEtaHours(etaHours)
                val detail = if (etaHuman != null) {
                    "Disk growing at +${formatRate(slope)}%/h (full in $etaHuman)"
                } else if (slope < -SLOPE_THRESHOLD_PCT_PER_HOUR) {
                    "Disk usage declining (${formatRate(slope)}%/h)"
                } else {
                    null
                }
                Quad(slope, etaHours, etaHuman, detail)
            }
            category.contains("Memory", ignoreCase = true) || category.contains("Swap", ignoreCase = true) -> {
                val slope = FleetMetricsHistory.slopePerHour(samples, Metric.MEM)
                val currentMem = if (latest.memPercent >= 0f) latest.memPercent.toDouble() else 85.0
                val etaHours = if (hasTrendSpan(samples, Metric.MEM) && currentMem >= MEM_TREND_MIN_PERCENT) {
                    computeExhaustionEtaHours(currentMem, slope)
                } else {
                    null
                }
                val etaHuman = formatEtaHours(etaHours)
                val detail = if (etaHuman != null) {
                    "Memory rising at +${formatRate(slope)}%/h (exhaustion in $etaHuman)"
                } else {
                    null
                }
                Quad(slope, etaHours, etaHuman, detail)
            }
            category.contains("CPU", ignoreCase = true) -> {
                val slope = FleetMetricsHistory.slopePerHour(samples, Metric.CPU)
                val detail = if (slope > SLOPE_THRESHOLD_PCT_PER_HOUR) {
                    "CPU trending up at +${formatRate(slope)}%/h"
                } else {
                    null
                }
                Quad(slope, null, null, detail)
            }
            category.contains("Brute", ignoreCase = true) -> {
                val rxSlope = FleetMetricsHistory.slopePerHour(samples, Metric.RX)
                val count = INTEGER_NUMBER_REGEX.find(alert.description)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 21
                val deltaVsBaseline = (count - 20).coerceAtLeast(1)
                val detail = "Failed login delta +$deltaVsBaseline above baseline threshold"
                Quad(if (rxSlope > SLOPE_THRESHOLD_PCT_PER_HOUR) rxSlope else 0.0, null, null, detail)
            }
            else -> Quad(0.0, null, null, null)
        }
    }

    private fun parseFirstSeenMs(alert: ActiveAlert, samples: List<MetricSample>, nowMs: Long): Long {
        val ts = alert.timestamp.trim()
        ts.toLongOrNull()?.let { return it }
        if (samples.isNotEmpty() && samples.last().timestampMs > 0L) {
            return samples.last().timestampMs
        }
        return nowMs - 2 * ONE_HOUR_MS
    }

    /** An alert names its node as the user wrote it, the history in lower case. A snooze counts for both. */
    private fun lowercaseKeys(snoozedUntil: Map<String, Long>): Map<String, Long> {
        val result = HashMap<String, Long>()
        for ((id, until) in snoozedUntil) {
            val key = id.lowercase()
            result[key] = max(until, result[key] ?: 0L)
        }
        return result
    }

    /** [snoozes] has its keys in lower case. */
    private fun isSnoozed(
        incidentId: String,
        rawAlertId: String,
        snoozes: Map<String, Long>,
        nowMs: Long
    ): Boolean = max(snoozes[incidentId.lowercase()] ?: 0L, snoozes[rawAlertId.lowercase()] ?: 0L) > nowMs

    internal fun regionForHost(hostname: String): String {
        val clean = hostname.trim().lowercase()
        KNOWN_NODE_REGIONS[clean]?.let { return it }
        val rules = com.opsdeck.app.config.AppCatalog.current.regionRules
        return rules.triagePrefixes.firstOrNull { it.prefix.isNotBlank() && clean.startsWith(it.prefix.lowercase()) }?.shortCode
            ?: rules.triageDefaultShortCode
    }

    private fun regionRank(region: String): Int =
        REGION_ORDER[region.trim().uppercase()] ?: REGION_ORDER.size

    private fun hostFromDomain(domain: String): String {
        val prefix = domain.trim().lowercase().substringBefore(".")
        return com.opsdeck.app.config.AppCatalog.current.regionRules.domainHostAliases[prefix] ?: prefix.ifBlank { domain }
    }

    private fun actionsForCategory(category: String): List<TriageAction> {
        val primary = when {
            category.contains("Disk", ignoreCase = true) ->
                TriageAction("Show disk usage", TriageActionKind.PRUNE_LOGS)
            category.contains("Certificate", ignoreCase = true) || category.contains("SSL", ignoreCase = true) || category.contains("TLS", ignoreCase = true) ->
                TriageAction("Preview renew", TriageActionKind.PREVIEW_RENEW)
            category.contains("DNS", ignoreCase = true) ->
                TriageAction("Correct DNS", TriageActionKind.DNS_CHECK)
            category.contains("Baseline", ignoreCase = true) ->
                TriageAction("Open node", TriageActionKind.OPEN_NODE_DETAIL)
            category.contains("Disconnected", ignoreCase = true) || category.contains("Offline", ignoreCase = true) ->
                TriageAction("Ping node", TriageActionKind.SSH_TERMINAL)
            category.contains("Memory", ignoreCase = true) || category.contains("Swap", ignoreCase = true) ->
                TriageAction("Clear cache", TriageActionKind.SSH_TERMINAL)
            category.contains("CPU", ignoreCase = true) || category.contains("Temperature", ignoreCase = true) || category.contains("Systemd", ignoreCase = true) ->
                TriageAction("View processes", TriageActionKind.SSH_TERMINAL)
            category.contains("Reboot", ignoreCase = true) ->
                TriageAction("Reboot node", TriageActionKind.SSH_TERMINAL)
            category.contains("Brute", ignoreCase = true) ->
                TriageAction("Sync UFW", TriageActionKind.SSH_TERMINAL)
            else ->
                TriageAction("SSH terminal", TriageActionKind.SSH_TERMINAL)
        }
        return listOf(
            primary,
            TriageAction("Open node", TriageActionKind.OPEN_NODE_DETAIL),
            TriageAction("Snooze 4h", TriageActionKind.SNOOZE)
        ).distinctBy { it.kind }
    }

    private fun formatRate(value: Double): String =
        ((value * 10.0).roundToInt() / 10.0).toString()

    /**
     * Parses snoozed alert timestamps from `dismissed_alerts_json` entries without requiring a new SharedPreferences key.
     * Supports both `"<id>@<untilEpochMs>"` entries in the existing JSON string list and JSON object maps `{"<id>": <untilMs>}`.
     */
    fun parseSnoozedMap(entries: Iterable<String>): Map<String, Long> {
        val result = mutableMapOf<String, Long>()
        for (raw in entries) {
            val trimmed = raw.trim()
            val atIdx = trimmed.lastIndexOf('@')
            if (atIdx > 0 && atIdx < trimmed.lastIndex) {
                val id = trimmed.substring(0, atIdx)
                val until = trimmed.substring(atIdx + 1).toLongOrNull()
                if (id.isNotEmpty() && until != null) {
                    result[id] = until
                }
            }
        }
        return result
    }

    fun parseSnoozedJson(rawJson: String?): Map<String, Long> {
        if (rawJson.isNullOrBlank()) return emptyMap()
        return try {
            val root = JsonParser.parseString(rawJson)
            when {
                root.isJsonArray -> {
                    val list = root.asJsonArray.mapNotNull { el ->
                        if (el.isJsonPrimitive) el.asString else null
                    }
                    parseSnoozedMap(list)
                }
                root.isJsonObject -> {
                    val map = mutableMapOf<String, Long>()
                    for ((k, v) in root.asJsonObject.entrySet()) {
                        if (v.isJsonPrimitive) {
                            v.asString.toLongOrNull()?.let { map[k] = it }
                        }
                    }
                    map
                }
                else -> emptyMap()
            }
        } catch (e: Exception) {
            SafeLog.d("IncidentTriageEngine", "L650: ${e.javaClass.simpleName}")
            emptyMap()
        }
    }

    fun encodeSnoozeEntry(id: String, untilMs: Long): String = "$id@$untilMs"

    private data class ScoredIncident(
        val incident: TriageIncident,
        val etaSortHours: Double
    )

    private data class Quad<A, B, C, D>(
        val first: A,
        val second: B,
        val third: C,
        val fourth: D
    )
}
