package com.opsdeck.app.ui.components

import com.opsdeck.app.model.AlertSeverity
import com.opsdeck.app.model.FleetHealthMonitor
import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.model.MetricSample
import com.opsdeck.app.model.OutagePolicy
import com.opsdeck.app.model.RealNetworkProbeEngine
import com.opsdeck.app.model.SshConnectionManager
import com.opsdeck.app.model.TriageIncident
import java.util.Locale

/** Health thresholds shared by tiles, cards and beats (alerts use the same values in FleetHealthMonitor). */
object HealthThresholds {
    const val CPU_WARN = FleetHealthMonitor.CPU_WARNING_PERCENT
    const val CPU_CRIT = FleetHealthMonitor.CPU_CRITICAL_PERCENT
    const val MEM_WARN = 85.0
    const val MEM_CRIT = 95.0
    const val DISK_WARN = FleetHealthMonitor.DISK_WARNING_PERCENT.toDouble()
    const val DISK_CRIT = FleetHealthMonitor.DISK_CRITICAL_PERCENT.toDouble()
    const val TEMP_WARN = FleetHealthMonitor.TEMP_WARNING_C
    const val TEMP_CRIT = FleetHealthMonitor.TEMP_CRITICAL_C
    const val PING_WARN = 150.0
    const val PING_CRIT = 400.0
}

private val UPTIME_UNITS = mapOf(
    "year" to "y",
    "month" to "mo",
    "week" to "w",
    "day" to "d",
    "hour" to "h",
    "minute" to "m"
)
private val UPTIME_PART_REGEX = Regex("""(\d+)\s*(year|month|week|day|hour|minute)s?""")

enum class SshState(val label: String, val level: StatusLevel) {
    CONNECTED("SSH OK", StatusLevel.OK),
    TCP_ONLY("No data over SSH", StatusLevel.WARNING),
    OFFLINE("Unreachable", StatusLevel.CRITICAL),
    UNPROBED("Not probed", StatusLevel.UNKNOWN)
}

/** Live pooled SSH session state for a single node ("SSH Connected", "SSH Reusing Session", "SSH Disconnected"). */
fun FleetNode.liveSshSessionStatus(st: SshConnectionManager.ServerStatus?): Pair<String, StatusLevel> {
    return when {
        st?.state == SshConnectionManager.State.CONNECTED && st.reuseCount > 0 ->
            "SSH Reusing Session (${st.reuseCount}×)" to StatusLevel.OK
        st?.state == SshConnectionManager.State.CONNECTED ->
            "SSH Connected" to StatusLevel.OK
        st?.state == SshConnectionManager.State.AUTH_LOCKED ->
            "SSH Auth Paused" to StatusLevel.CRITICAL
        st?.state == SshConnectionManager.State.BACKOFF ->
            "SSH Backoff" to StatusLevel.WARNING
        else ->
            "SSH Disconnected" to StatusLevel.UNKNOWN
    }
}

val FleetNode.isOnline: Boolean get() = status.equals("online", ignoreCase = true)
val FleetNode.isUnprobed: Boolean get() = status.equals("unprobed", ignoreCase = true)

/** Only reachable through Tailscale, and this phone is not in it now. That says nothing about the node. */
val FleetNode.isOutOfReach: Boolean get() = status == OutagePolicy.OUT_OF_REACH

/** It was checked, and it did not answer. */
val FleetNode.isDown: Boolean get() = !isOnline && !isUnprobed && !isOutOfReach

/** Returns true only when [nodes] is non-empty and every node has `status == "unprobed"`. */
fun shouldShowFirstProbeBanner(nodes: List<FleetNode>): Boolean =
    nodes.isNotEmpty() && nodes.all { it.isUnprobed }

fun FleetNode.sshState(): SshState = when {
    isUnprobed -> SshState.UNPROBED
    !isOnline -> SshState.OFFLINE
    networkSpeed.vpnStatus.contains("SSH Telemetry Verified", ignoreCase = true) -> SshState.CONNECTED
    else -> SshState.TCP_ONLY
}

private fun Float?.percentOrUnknown(): Double = this?.let { it * 100.0 } ?: -1.0

fun FleetNode.cpuLevel(): StatusLevel =
    StatusLevel.forValue(resources.cpuFraction.percentOrUnknown(), HealthThresholds.CPU_WARN, HealthThresholds.CPU_CRIT)

fun FleetNode.memLevel(): StatusLevel =
    StatusLevel.forValue(resources.memoryUsedFraction.percentOrUnknown(), HealthThresholds.MEM_WARN, HealthThresholds.MEM_CRIT)

fun FleetNode.diskLevel(): StatusLevel =
    StatusLevel.forValue(resources.diskUsedFraction.percentOrUnknown(), HealthThresholds.DISK_WARN, HealthThresholds.DISK_CRIT)

fun FleetNode.tempLevel(): StatusLevel =
    StatusLevel.forValue(resources.temperatureC, HealthThresholds.TEMP_WARN, HealthThresholds.TEMP_CRIT)

/** True when the last latency is a plausible measurement and can be shown. */
val FleetNode.hasValidPing: Boolean
    get() = isOnline && networkSpeed.pingMs > 0 &&
        RealNetworkProbeEngine.validatePingSanity(this, networkSpeed.pingMs.toLong(), networkSpeed.lastMeasuredRoute)

/** Worst first, unknown last. */
fun healthRank(level: StatusLevel): Int = when (level) {
    StatusLevel.CRITICAL -> 0
    StatusLevel.WARNING -> 1
    StatusLevel.OK -> 2
    StatusLevel.UNKNOWN -> 3
}

/** A few plain words for an alert category of [FleetHealthMonitor]. */
fun problemLabel(category: String): String = when (category) {
    "Node Disconnected" -> "Offline"
    "High CPU Usage", "High CPU Load" -> "CPU is busy"
    "Low Disk Space" -> "Disk almost full"
    "High Temperature" -> "Too hot"
    "Low Available Memory" -> "Low on memory"
    "Cloudflare DNS Misconfiguration" -> "DNS record is wrong"
    "Kernel Reboot Required" -> "Reboot needed"
    "Failed Systemd Services" -> "Failed services"
    "High Swap Memory Usage" -> "Swap almost full"
    "SSH Brute Force Attempts" -> "Many failed SSH logins"
    "Baseline Probe" -> "Not checked yet"
    else -> category
}

/** Like [problemLabel], but says when something is only expected, and what is wrong with a certificate. */
fun TriageIncident.plainProblem(): String = when {
    isForecast && category == "Low Disk Space" -> "Disk full in $etaHuman"
    isForecast && category == "Low Available Memory" -> "Memory full in $etaHuman"
    category == "TLS Certificate Trust" -> "Certificate is not trusted"
    category == "TLS Certificate Expiry" -> when (etaHuman) {
        null -> "Certificate could not be checked"
        "0 days" -> "Certificate expires today"
        else -> "Certificate expires in $etaHuman"
    }
    else -> problemLabel(category)
}

/** Problems that colour the node but that [FleetHealthMonitor] raises no alert for. */
fun FleetNode.problemsWithoutAlert(): List<String> = buildList {
    if (!isOnline) return@buildList
    if (memLevel() == StatusLevel.WARNING || memLevel() == StatusLevel.CRITICAL) add("Low on memory")
    if (sshState() == SshState.TCP_ONLY) add("No data over SSH")
}

/** What is wrong with this node in plain words; empty when it is healthy or was never checked. */
fun FleetNode.problemLabels(): List<String> {
    if (isUnprobed || isOutOfReach) return emptyList()
    // The other numbers are from before it went away
    if (!isOnline) return listOf("Offline")
    val alerts = FleetHealthMonitor.generateAlerts(listOf(this)).filter { it.severity != AlertSeverity.INFO }
    val labels = (alerts.map { problemLabel(it.title) } + problemsWithoutAlert()).distinct()
    return if (labels.isEmpty() && healthLevel() != StatusLevel.OK) listOf(healthLabel()) else labels
}

/** Overall node health: offline is critical; otherwise the worst of its signals and alerts, so it agrees with [problemLabels]. */
fun FleetNode.healthLevel(): StatusLevel {
    if (isUnprobed || isOutOfReach) return StatusLevel.UNKNOWN
    if (!isOnline) return StatusLevel.CRITICAL
    return StatusLevel.worstOf(
        listOf(
            StatusLevel.OK,
            cpuLevel(),
            memLevel(),
            diskLevel(),
            tempLevel(),
            if (sshState() == SshState.TCP_ONLY) StatusLevel.WARNING else StatusLevel.OK,
            if (resources.failedServicesCount > 0) StatusLevel.WARNING else StatusLevel.OK
        ) + FleetHealthMonitor.generateAlerts(listOf(this)).map { alert ->
            when (alert.severity) {
                AlertSeverity.CRITICAL -> StatusLevel.CRITICAL
                AlertSeverity.WARNING -> StatusLevel.WARNING
                AlertSeverity.INFO -> StatusLevel.OK
            }
        }
    )
}

fun FleetNode.healthLabel(): String = when (healthLevel()) {
    StatusLevel.OK -> "Healthy"
    StatusLevel.WARNING -> "Degraded"
    StatusLevel.CRITICAL -> if (!isOnline) "Offline" else "Critical"
    StatusLevel.UNKNOWN -> if (isOutOfReach) OUT_OF_REACH_TEXT else "Not probed"
}

internal const val OUT_OF_REACH_TEXT = "Needs Tailscale, which is off on this phone"

fun MetricSample.level(): StatusLevel {
    if (!online) return StatusLevel.CRITICAL
    return StatusLevel.worstOf(
        listOf(
            StatusLevel.OK,
            StatusLevel.forValue(cpuPercent.toDouble(), HealthThresholds.CPU_WARN, HealthThresholds.CPU_CRIT),
            StatusLevel.forValue(memPercent.toDouble(), HealthThresholds.MEM_WARN, HealthThresholds.MEM_CRIT),
            StatusLevel.forValue(diskPercent.toDouble(), HealthThresholds.DISK_WARN, HealthThresholds.DISK_CRIT)
        )
    )
}

/** Bytes/s to a human bit-rate ("12.4 Mbps"), the unit operators compare against link speeds. */
fun formatBitRate(bytesPerSec: Long): String {
    if (bytesPerSec < 0) return "--"
    val bits = bytesPerSec * 8.0
    return when {
        bits >= 1_000_000_000 -> String.format(Locale.US, "%.2f Gbps", bits / 1_000_000_000)
        bits >= 1_000_000 -> String.format(Locale.US, "%.1f Mbps", bits / 1_000_000)
        bits >= 1_000 -> String.format(Locale.US, "%.0f kbps", bits / 1_000)
        else -> String.format(Locale.US, "%.0f bps", bits)
    }
}

fun formatPercent(fraction: Float?): String = fraction?.let { "${(it * 100).toInt()}" } ?: "--"

/** "3 weeks, 2 days, 4 hours" -> "3w 2d"; keeps the two most significant units so it fits in a card row. */
fun compactUptime(uptime: String): String {
    val parts = UPTIME_PART_REGEX.findAll(uptime).map { match ->
        val (value, unit) = match.destructured
        value + (UPTIME_UNITS[unit] ?: unit)
    }.take(2).toList()
    return if (parts.isEmpty()) uptime else parts.joinToString(" ")
}

fun formatRelativeTime(timestampMs: Long, nowMs: Long = System.currentTimeMillis()): String {
    if (timestampMs <= 0L) return "never"
    val seconds = ((nowMs - timestampMs) / 1000).coerceAtLeast(0)
    return when {
        seconds < 5 -> "just now"
        seconds < 60 -> "${seconds}s ago"
        seconds < 3600 -> "${seconds / 60}m ago"
        seconds < 86_400 -> "${seconds / 3600}h ago"
        else -> "${seconds / 86_400}d ago"
    }
}

/** "All 5 records are right", "1 of 5 records do not match" or how many still need a check. */
fun dnsSummary(total: Int, matched: Int, wrong: Int): Pair<String, StatusLevel> = when {
    total == 0 -> "No DNS records configured" to StatusLevel.UNKNOWN
    wrong > 0 -> "$wrong of $total record${if (total == 1) "" else "s"} do${if (wrong == 1) "es" else ""} not match" to StatusLevel.WARNING
    matched == total -> "All $total records are right" to StatusLevel.OK
    matched == 0 -> "Not checked yet" to StatusLevel.UNKNOWN
    else -> "$matched right · ${total - matched} not checked" to StatusLevel.UNKNOWN
}

/** Fleet-wide roll-up for the dashboard; values are null when no node has reported that metric yet. */
data class FleetSummary(
    val total: Int,
    val online: Int,
    val offline: Int,
    val unprobed: Int,
    val avgCpuFraction: Float?,
    val avgMemFraction: Float?,
    val maxDiskFraction: Float?,
    val maxDiskHost: String?,
    val rxBytesPerSec: Long?,
    val txBytesPerSec: Long?,
    val maxTempC: Double?,
    val maxTempHost: String?,
    val avgPingMs: Int?,
    val minPingHost: String?,
    val minPingMs: Int?,
    val sshConnected: Int,
    val containersRunning: Int,
    val containersTotal: Int,
    /** Crashed, unhealthy or paused, as the Services tab counts them. */
    val containersWithProblem: Int = 0,
    val failedUnits: Int,
    val failedUnitsHosts: List<String> = emptyList(),
    val maxFailedSshLogins: Int,
    val rebootPending: Int,
    val dnsMatched: Int,
    val dnsTotal: Int = 0,
    /** Records known to be wrong or missing; the rest of the difference to [dnsTotal] was not checked. */
    val dnsWrong: Int = 0,
    val lastProbeMs: Long
)

fun summarizeFleet(nodes: List<FleetNode>): FleetSummary {
    val online = nodes.filter { it.isOnline }
    val cpu = online.mapNotNull { it.resources.cpuFraction }
    val mem = online.mapNotNull { it.resources.memoryUsedFraction }
    val disk = online.mapNotNull { node -> node.resources.diskUsedFraction?.let { node to it } }.maxByOrNull { it.second }
    val temp = online.filter { it.resources.temperatureC > 0 }.maxByOrNull { it.resources.temperatureC }
    val pingNodes = online.filter {
        it.networkSpeed.pingMs > 0 &&
            RealNetworkProbeEngine.validatePingSanity(it, it.networkSpeed.pingMs.toLong(), it.networkSpeed.lastMeasuredRoute)
    }
    val fastestPingNode = pingNodes.minByOrNull { it.networkSpeed.pingMs }
    val rx = online.map { it.resources.netRxBytesPerSec }.filter { it >= 0 }
    val tx = online.map { it.resources.netTxBytesPerSec }.filter { it >= 0 }
    val containerStates = online.flatMap { it.containers }.map { containerState(it.status) }
    return FleetSummary(
        total = nodes.size,
        online = online.size,
        offline = nodes.count { it.isDown },
        unprobed = nodes.count { it.isUnprobed },
        avgCpuFraction = cpu.takeIf { it.isNotEmpty() }?.average()?.toFloat(),
        avgMemFraction = mem.takeIf { it.isNotEmpty() }?.average()?.toFloat(),
        maxDiskFraction = disk?.second,
        maxDiskHost = disk?.first?.hostname,
        rxBytesPerSec = rx.takeIf { it.isNotEmpty() }?.sum(),
        txBytesPerSec = tx.takeIf { it.isNotEmpty() }?.sum(),
        maxTempC = temp?.resources?.temperatureC,
        maxTempHost = temp?.hostname,
        avgPingMs = pingNodes.takeIf { it.isNotEmpty() }?.map { it.networkSpeed.pingMs }?.average()?.toInt(),
        minPingHost = fastestPingNode?.hostname,
        minPingMs = fastestPingNode?.networkSpeed?.pingMs,
        sshConnected = nodes.count { it.sshState() == SshState.CONNECTED },
        containersRunning = containerStates.count { it.isRunning },
        containersTotal = containerStates.size,
        containersWithProblem = containerStates.count { it.isProblem },
        // A node that reports failed units runs systemd, whatever its capability profile says;
        // matches FleetHealthMonitor so this card and the triage queue agree
        failedUnits = online.sumOf { it.resources.failedServicesCount.coerceAtLeast(0) },
        failedUnitsHosts = online
            .filter { it.resources.failedServicesCount > 0 }
            .map { it.hostname },
        maxFailedSshLogins = online.maxOfOrNull { it.resources.failedSshLogins } ?: 0,
        rebootPending = online.count { it.resources.rebootRequired },
        dnsMatched = nodes.count { it.cloudflareDns.record.isNotBlank() && it.cloudflareDns.isVerifiedMatch },
        dnsTotal = nodes.count { it.cloudflareDns.record.isNotBlank() },
        dnsWrong = nodes.count { it.cloudflareDns.isWrong },
        lastProbeMs = nodes.maxOfOrNull { it.resources.probedAtMs } ?: 0L
    )
}
