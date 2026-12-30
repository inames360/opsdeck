package com.opsdeck.app.model

import com.google.gson.JsonParser
import com.opsdeck.app.ops.AlertKind
import com.opsdeck.app.ops.AlertSeverity
import com.opsdeck.app.ops.AlertTrend
import com.opsdeck.app.ops.HealthLimits
import com.opsdeck.app.ops.Limit
import com.opsdeck.app.ops.QuickFix
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Pure, synchronous, deterministic Predictive Incident Triage Engine (PROMO-AI-01).
 * Ranks active fleet alerts, rolling telemetry ring-buffer trends, and cached TLS certificate
 * expiries with zero SSH calls, zero coroutines, and zero I/O.
 */
object IncidentTriageEngine {

    const val SLOPE_THRESHOLD_PCT_PER_HOUR = 0.5

    /** Memory is volatile (page cache, short spikes): only project exhaustion once usage is already substantial. */
    const val MEM_TREND_MIN_PERCENT = 50.0

    /** A disk or memory that is full within this time is shown before it reaches its limit. */
    private const val FORECAST_HOURS = 72.0

    private const val CERTIFICATE_DAYS = 30L

    private const val ONE_HOUR_MS = 3_600_000L
    const val DEFAULT_SNOOZE_DURATION_MS = 4 * ONE_HOUR_MS
    private val INTEGER_NUMBER_REGEX = Regex("""(\d+)""")

    /** Made once per catalog: ranking asks for them for each alert and in each comparison. */
    private class Regions(val of: com.opsdeck.app.config.AppCatalogData) {
        val order: Map<String, Int> = of.regionRules.triageOrder.mapIndexed { i, code -> code.uppercase() to i }.toMap()
        val byHost: Map<String, String> = FleetDataRepository.getInitialNodes().associate { it.hostname.lowercase() to it.regionShortCode }
    }

    @Volatile
    private var lastRegions: Regions? = null

    private fun regions(): Regions {
        val catalog = com.opsdeck.app.config.AppCatalog.current
        return lastRegions?.takeIf { it.of === catalog } ?: Regions(catalog).also { lastRegions = it }
    }

    /**
     * Ranks incidents from cached [alerts], [history] ring buffers, [certs], and [snoozedUntil].
     *
     * Formula:
     * `priority = severityWeight + trendWeight + timeToImpactWeight + recencyWeight - snoozePenalty`
     * clamped to `[0, 100]`, sorted descending by priority, then by numeric ETA ascending when tied,
     * then by the configured region order, then by hostname ascending.
     */
    fun rank(
        alerts: List<FleetAlert>,
        history: Map<String, List<MetricSample>>,
        certs: List<SslCertificateInfo>,
        snoozedUntil: Map<String, Long>,
        nowMs: Long = System.currentTimeMillis(),
        nodes: List<FleetNode> = FleetInventory.INITIAL_NODES
    ): List<TriageIncident> {
        val samplesOf = history.entries.associate { (host, samples) -> host.lowercase() to samples }
        val ranking = Ranking(lowercaseKeys(snoozedUntil), nowMs)
        alerts.forEach { ranking.addAlert(it, samplesOf[it.hostname.trim().lowercase()].orEmpty()) }
        samplesOf.forEach { (host, samples) ->
            ranking.addForecast(DISK_FORECAST, host, samples)
            ranking.addForecast(MEMORY_FORECAST, host, samples)
        }
        certs.forEach { ranking.addCertificate(it, nodes) }
        val unchecked = samplesOf.filterValues { it.isEmpty() }.keys
        when {
            unchecked.isNotEmpty() -> unchecked.sorted().filterNot(ranking::isAbout).forEach(ranking::addNotChecked)
            samplesOf.isEmpty() && ranking.found.isEmpty() ->
                ranking.addNotChecked(nodes.firstOrNull()?.hostname?.takeIf { it.isNotBlank() } ?: "fleet")
        }
        return ranking.found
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
        alerts: List<FleetAlert>,
        history: Map<String, List<MetricSample>>,
        certs: List<SslCertificateInfo>,
        snoozedUntil: Map<String, Long>,
        nowMs: Long = System.currentTimeMillis()
    ): List<TriageIncident> {
        val names = nodes.map { it.hostname.lowercase() }.toSet()
        val ranked = rank(alerts, history.filterKeys { it.lowercase() in names }, certs, snoozedUntil, nowMs, nodes)
        return if (nodes.isEmpty()) ranked.filterNot { it.kind == AlertKind.NOT_CHECKED } else ranked
    }

    /** A number that grows towards 100%. It becomes an incident before it reaches the limit. */
    private class Forecast(
        val kind: AlertKind,
        val metric: Metric,
        val limit: Limit,
        /** Below this nothing is projected. */
        val leastPercent: Double,
        /** So few hours until it is full are critical. */
        val criticalHours: Double,
        val percentOf: (MetricSample) -> Float,
        val why: (host: String, percent: Int, perHour: String, eta: String?) -> String
    )

    private val DISK_FORECAST = Forecast(
        AlertKind.DISK, Metric.DISK, HealthLimits.DISK_PERCENT, leastPercent = 0.0, criticalHours = 24.0, percentOf = { it.diskPercent },
        why = { host, percent, perHour, eta ->
            if (eta != null) "Disk is $percent% full on $host and growing at +$perHour%/h (exhaustion in $eta)."
            else "Disk is $percent% full on $host with stable usage."
        }
    )

    private val MEMORY_FORECAST = Forecast(
        AlertKind.MEMORY, Metric.MEM, HealthLimits.MEMORY_PERCENT, leastPercent = MEM_TREND_MIN_PERCENT, criticalHours = 12.0, percentOf = { it.memPercent },
        why = { host, percent, perHour, eta ->
            if (eta != null) "Memory usage is $percent% on $host and rising at +$perHour%/h (exhaustion in $eta)."
            else "Memory usage is $percent% on $host with slope below threshold."
        }
    )

    /** Collects the incidents of one round. What the user put off is left out, and nothing is listed twice. */
    private class Ranking(private val snoozes: Map<String, Long>, private val nowMs: Long) {
        val found = mutableListOf<ScoredIncident>()
        private val covered = HashSet<Pair<String, AlertKind>>()
        private val usedIds = HashSet<String>()

        fun isAbout(host: String): Boolean = found.any { it.incident.node.equals(host, ignoreCase = true) }

        /** Null when the user put it off. [otherId] is the id of the alert behind it, which can be put off as well. */
        private fun claimId(id: String, otherId: String): String? {
            if (isSnoozed(id, otherId, snoozes, nowMs)) return null
            if (usedIds.add(id)) return id
            val second = generateSequence(2) { it + 1 }.map { "$id#$it" }.let { sequenceOf("$id|$otherId") + it }.first(usedIds::add)
            return second.takeUnless { isSnoozed(it, otherId, snoozes, nowMs) }
        }

        fun addAlert(alert: FleetAlert, samples: List<MetricSample>) {
            covered.add(alert.hostname.trim().lowercase() to alert.kind)
            val id = claimId(alert.incidentId, alert.id) ?: return
            val trend = trendOf(alert, samples)
            val firstSeenMs = firstSeenMs(alert, samples, nowMs)
            val isFullToday = alert.kind == AlertKind.DISK && trend.etaHours != null && trend.etaHours < DISK_FORECAST.criticalHours
            val severity = if (isFullToday) AlertSeverity.CRITICAL else alert.severity
            add(
                TriageIncident(
                    id = id,
                    node = alert.hostname,
                    region = regionForHost(alert.hostname),
                    kind = alert.kind,
                    severity = severity,
                    // Without a history there is no trend, so only the severity counts
                    priority = if (samples.isEmpty()) severityWeight(severity) else computePriority(severity, trend.perHour, trend.etaHours, firstSeenMs, nowMs),
                    why = whyText(alert, trend.detail),
                    etaHuman = formatEtaHours(trend.etaHours),
                    firstSeenMs = firstSeenMs,
                    actions = actionsFor(alert.kind)
                ),
                trend.etaHours
            )
        }

        private fun whyText(alert: FleetAlert, detail: String?): String {
            val base = alert.description.trim().ifEmpty { "${alert.kind.label} on ${alert.hostname}." }
            return if (detail.isNullOrBlank()) base else base + (if (base.endsWith(".")) " " else ". ") + detail
        }

        fun addForecast(rule: Forecast, host: String, samples: List<MetricSample>) {
            val latest = samples.lastOrNull() ?: return
            val percent = rule.percentOf(latest)
            if (percent < 0f || host to rule.kind in covered) return
            val trend = UsageTrend.of(samples, rule.metric)
            val etaHours = trend.hoursUntilFull.takeIf { percent >= rule.leastPercent }
            val isOverLimit = percent >= rule.limit.warning
            if (!isOverLimit && (etaHours == null || etaHours >= FORECAST_HOURS)) return
            covered.add(host to rule.kind)
            val id = claimId(rule.kind.incidentId(host), rule.kind.alertId(host)) ?: return
            val isCritical = percent >= rule.limit.critical || (etaHours != null && etaHours < rule.criticalHours)
            val severity = if (isCritical) AlertSeverity.CRITICAL else AlertSeverity.WARNING
            val firstSeenMs = latest.timestampMs.takeIf { it > 0L } ?: nowMs
            val eta = formatEtaHours(etaHours)
            add(
                TriageIncident(
                    id = id,
                    node = host,
                    region = regionForHost(host),
                    kind = rule.kind,
                    severity = severity,
                    priority = computePriority(severity, trend.perHour, etaHours, firstSeenMs, nowMs),
                    why = rule.why(host, percent.roundToInt(), formatRate(trend.perHour), eta),
                    etaHuman = eta,
                    firstSeenMs = firstSeenMs,
                    actions = actionsFor(rule.kind),
                    isForecast = eta != null && !isOverLimit
                ),
                etaHours
            )
        }

        fun addCertificate(cert: SslCertificateInfo, nodes: List<FleetNode>) {
            val isGood = cert.isReachable && cert.isTrustedChain
            if (cert.maybeNoWebsite || (isGood && cert.remainingDays > CERTIFICATE_DAYS)) return
            val host = hostFromDomain(cert.domain)
            val kind = certificateKind(cert)
            val domain = cert.domain.trim().lowercase()
            // The whole domain: "www" alone is the same for every website
            val id = claimId(kind.incidentId(domain), kind.alertId(domain)) ?: return
            val days = cert.remainingDays.coerceAtLeast(0L)
            val eta = if (!cert.isReachable) null else if (days == 1L) "1 day" else "$days days"
            val etaHours = if (isGood) days * 24.0 else 0.0
            val severity = if (!isGood || days <= 2L) AlertSeverity.CRITICAL else AlertSeverity.WARNING
            val firstSeenMs = cert.validFromTimestamp.takeIf { it > 0L } ?: (nowMs - 2 * ONE_HOUR_MS)
            add(
                TriageIncident(
                    id = id,
                    node = host,
                    region = regionForHost(host),
                    kind = kind,
                    severity = severity,
                    priority = computePriority(severity, 0.0, etaHours, firstSeenMs, nowMs),
                    why = when {
                        !cert.isReachable -> "TLS certificate endpoint for ${cert.domain} is unreachable (${cert.errorMessage ?: "handshake failed"})."
                        !cert.isTrustedChain ->
                            "TLS certificate for ${cert.domain} failed trust validation (${cert.trustWarning ?: "untrusted chain or hostname mismatch"})."
                        else -> "TLS certificate for ${cert.domain} (issued by ${cert.issuer}) expires in $eta."
                    },
                    etaHuman = eta,
                    firstSeenMs = firstSeenMs,
                    // A website has often no node of the same name
                    actions = actionsFor(kind).filter { it != QuickFix.OPEN_NODE || nodes.any { node -> node.hostname.equals(host, ignoreCase = true) } }
                ),
                etaHours
            )
        }

        fun addNotChecked(host: String) {
            val kind = AlertKind.NOT_CHECKED
            val id = claimId(kind.incidentId(host), kind.alertId(host)) ?: return
            add(
                TriageIncident(
                    id = id,
                    node = host,
                    region = regionForHost(host),
                    kind = kind,
                    severity = AlertSeverity.INFO,
                    priority = severityWeight(AlertSeverity.INFO),
                    why = "Not checked yet. Check this node once to see its state.",
                    etaHuman = null,
                    firstSeenMs = nowMs,
                    actions = actionsFor(kind)
                ),
                null
            )
        }

        private fun add(incident: TriageIncident, etaHours: Double?) {
            found.add(ScoredIncident(incident, etaHours ?: Double.MAX_VALUE))
        }
    }

    /** True while the user muted or snoozed [alert]. The background checks ask this before they notify. */
    fun isHiddenByUser(alert: FleetAlert, snoozedUntil: Map<String, Long>, nowMs: Long): Boolean =
        isSnoozed(alert.incidentId, alert.id, lowercaseKeys(snoozedUntil), nowMs)

    /** The same for the alert of a certificate. */
    fun isHiddenByUser(cert: SslCertificateInfo, snoozedUntil: Map<String, Long>, nowMs: Long): Boolean {
        val domain = cert.domain.trim().lowercase()
        return certificateKind(cert).let { isSnoozed(it.incidentId(domain), it.alertId(domain), lowercaseKeys(snoozedUntil), nowMs) }
    }

    private fun certificateKind(cert: SslCertificateInfo): AlertKind =
        if (cert.isReachable && !cert.isTrustedChain) AlertKind.CERTIFICATE_TRUST else AlertKind.CERTIFICATE_EXPIRY

    internal fun severityWeight(severity: AlertSeverity): Int = when (severity) {
        AlertSeverity.CRITICAL -> 50
        AlertSeverity.WARNING -> 25
        AlertSeverity.INFO -> 10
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

    internal fun computePriority(severity: AlertSeverity, slope: Double, etaHours: Double?, firstSeenMs: Long, nowMs: Long): Int =
        (severityWeight(severity) + trendWeight(slope) + timeToImpactWeight(etaHours) + recencyWeight(firstSeenMs, nowMs)).coerceIn(0, 100)

    internal fun formatEtaHours(etaHours: Double?): String? {
        if (etaHours == null || !etaHours.isFinite() || etaHours < 0.0) return null
        return if (etaHours < 48.0) {
            "~${etaHours.roundToInt().coerceAtLeast(1)}h"
        } else {
            "~${(etaHours / 24.0).roundToInt().coerceAtLeast(2)} days"
        }
    }

    /** How the number behind an alert develops. */
    private class AlertTrendNow(val perHour: Double = 0.0, val etaHours: Double? = null, val detail: String? = null)

    private fun trendOf(alert: FleetAlert, samples: List<MetricSample>): AlertTrendNow {
        if (samples.size < 2) return AlertTrendNow()
        return when (alert.kind.trend) {
            AlertTrend.DISK -> {
                val (slope, etaHours) = UsageTrend.of(samples, Metric.DISK)
                val eta = formatEtaHours(etaHours)
                AlertTrendNow(
                    slope, etaHours,
                    if (eta != null) "Disk growing at +${formatRate(slope)}%/h (full in $eta)"
                    else if (slope < -SLOPE_THRESHOLD_PCT_PER_HOUR) "Disk usage declining (${formatRate(slope)}%/h)"
                    else null
                )
            }
            AlertTrend.MEMORY -> {
                val trend = UsageTrend.of(samples, Metric.MEM)
                val percent = samples.last().memPercent
                val etaHours = trend.hoursUntilFull.takeIf { percent < 0f || percent >= MEM_TREND_MIN_PERCENT }
                val eta = formatEtaHours(etaHours)
                AlertTrendNow(trend.perHour, etaHours, eta?.let { "Memory rising at +${formatRate(trend.perHour)}%/h (exhaustion in $it)" })
            }
            AlertTrend.CPU -> {
                val slope = FleetMetricsHistory.slopePerHour(samples, Metric.CPU)
                AlertTrendNow(slope, detail = if (slope > SLOPE_THRESHOLD_PCT_PER_HOUR) "CPU trending up at +${formatRate(slope)}%/h" else null)
            }
            AlertTrend.LOGINS -> {
                val rxSlope = FleetMetricsHistory.slopePerHour(samples, Metric.RX)
                val limit = HealthLimits.MANY_FAILED_LOGINS
                val count = INTEGER_NUMBER_REGEX.find(alert.description)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: (limit + 1)
                AlertTrendNow(
                    if (rxSlope > SLOPE_THRESHOLD_PCT_PER_HOUR) rxSlope else 0.0,
                    detail = "Failed login delta +${(count - limit).coerceAtLeast(1)} above baseline threshold"
                )
            }
            null -> AlertTrendNow()
        }
    }

    private fun firstSeenMs(alert: FleetAlert, samples: List<MetricSample>, nowMs: Long): Long {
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
        regions().byHost[clean]?.let { return it }
        val rules = com.opsdeck.app.config.AppCatalog.current.regionRules
        return rules.triagePrefixes.firstOrNull { it.prefix.isNotBlank() && clean.startsWith(it.prefix.lowercase()) }?.shortCode
            ?: rules.triageDefaultShortCode
    }

    private fun regionRank(region: String): Int =
        regions().order.let { it[region.trim().uppercase()] ?: it.size }

    private fun hostFromDomain(domain: String): String {
        val prefix = domain.trim().lowercase().substringBefore(".")
        return com.opsdeck.app.config.AppCatalog.current.regionRules.domainHostAliases[prefix] ?: prefix.ifBlank { domain }
    }

    /** The button of the alert first, then the way to its node. */
    private fun actionsFor(kind: AlertKind): List<QuickFix> = listOf(kind.fix, QuickFix.OPEN_NODE).distinct()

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
}
