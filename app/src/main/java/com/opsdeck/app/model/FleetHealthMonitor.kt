package com.opsdeck.app.model

import com.opsdeck.app.ops.AlertKind
import com.opsdeck.app.ops.AlertSeverity
import com.opsdeck.app.ops.HealthLimits

data class FleetAlert(
    val kind: AlertKind,
    val hostname: String,
    val description: String = "",
    val severity: AlertSeverity = AlertSeverity.WARNING,
    val timestamp: String = "Just now",
    val id: String = kind.alertId(hostname)
) {
    val incidentId: String get() = kind.incidentId(hostname)
}

/** Finds what is wrong with a node in the numbers of its last check. */
object FleetHealthMonitor {

    fun generateAlerts(nodes: List<FleetNode>): List<FleetAlert> = nodes.flatMap { node ->
        val isOnline = node.status.equals("online", ignoreCase = true)
        val isDown = node.status.equals("offline", ignoreCase = true)
        val isGone = isDown || node.status == OutagePolicy.OUT_OF_REACH
        buildList {
            if (isDown) {
                add(FleetAlert(AlertKind.OFFLINE, node.hostname, "VPS ${node.hostname} (${node.tailscaleIp}) is offline or unreachable via Tailscale.", AlertSeverity.CRITICAL))
            }
            // The numbers of a node that is gone are from before that
            if (!isGone) addAll(listOfNotNull(cpu(node), disk(node), temperature(node), memory(node)))
            dns(node)?.let(::add)
            // Never nag to reboot a node that is offline or rebooting already
            if (isOnline && node.resources.rebootRequired) {
                add(FleetAlert(AlertKind.REBOOT, node.hostname, "System updates on ${node.hostname} require a kernel reboot.", AlertSeverity.INFO))
            }
            if (!isGone) addAll(listOfNotNull(failedServices(node), swap(node), failedLogins(node)))
        }
    }

    /** The measured CPU when the host reports it, else how many programs wait for a core. */
    private fun cpu(node: FleetNode): FleetAlert? {
        val measured = node.resources.cpuPercent
        if (measured >= 0) {
            val severity = HealthLimits.CPU_PERCENT.severityOf(measured) ?: return null
            return FleetAlert(AlertKind.CPU_USAGE, node.hostname, "CPU is at ${measured.toInt()}% on ${node.hostname} (${node.regionDisplayName}).", severity)
        }
        val load = node.resources.load
        val cores = node.resources.cpuCores.coerceAtLeast(1)
        if (load <= cores * HealthLimits.LOAD_PER_CORE.warning) return null
        return FleetAlert(
            AlertKind.CPU_LOAD, node.hostname, "CPU load is $load (${cores}c) on ${node.hostname} (${node.regionDisplayName}).",
            if (load > cores * HealthLimits.LOAD_PER_CORE.critical) AlertSeverity.CRITICAL else AlertSeverity.WARNING
        )
    }

    private fun disk(node: FleetNode): FleetAlert? {
        val percent = node.resources.diskUsedPercent
        val severity = HealthLimits.DISK_PERCENT.severityOf(percent.toDouble()) ?: return null
        return FleetAlert(AlertKind.DISK, node.hostname, "Root filesystem is $percent% full on ${node.hostname} (${node.resources.diskFree} free).", severity)
    }

    /** Only hosts that have a sensor report one. */
    private fun temperature(node: FleetNode): FleetAlert? {
        val degrees = node.resources.temperatureC
        val severity = HealthLimits.TEMPERATURE_C.severityOf(degrees) ?: return null
        return FleetAlert(AlertKind.TEMPERATURE, node.hostname, "${node.hostname} is running at ${degrees.toInt()}°C.", severity)
    }

    private fun memory(node: FleetNode): FleetAlert? {
        val freeMb = node.resources.memoryAvailableMb
        if (freeMb !in 0 until HealthLimits.LOW_MEMORY_MB) return null
        return FleetAlert(AlertKind.MEMORY, node.hostname, "${node.hostname} has only $freeMb MB free RAM remaining.")
    }

    private fun dns(node: FleetNode): FleetAlert? {
        val dns = node.cloudflareDns
        if (!dns.isWrong) return null
        return FleetAlert(
            AlertKind.DNS, node.hostname,
            if (dns.isMismatch) "Zone record ${dns.record} points to ${dns.dnsIp.ifBlank { "another IP" }}, expected ${node.publicIp}."
            else "Zone record ${dns.record} is missing or API Token invalid."
        )
    }

    private fun failedServices(node: FleetNode): FleetAlert? {
        val count = node.resources.failedServicesCount
        return if (count > 0) FleetAlert(AlertKind.FAILED_SERVICES, node.hostname, "${node.hostname} has $count failed systemd service(s).") else null
    }

    private fun swap(node: FleetNode): FleetAlert? {
        val used = node.resources.swapUsedMb
        val total = node.resources.swapTotalMb
        if (total <= 0 || used.toDouble() / total <= HealthLimits.HIGH_SWAP_SHARE) return null
        return FleetAlert(AlertKind.SWAP, node.hostname, "Swap memory is $used / $total MB on ${node.hostname}.")
    }

    private fun failedLogins(node: FleetNode): FleetAlert? {
        val count = node.resources.failedSshLogins
        if (count <= HealthLimits.MANY_FAILED_LOGINS) return null
        return FleetAlert(AlertKind.FAILED_LOGINS, node.hostname, "$count failed SSH login attempts detected on ${node.hostname}.")
    }

    fun calculateHealthScore(nodes: List<FleetNode>, alerts: List<FleetAlert>): Int {
        if (nodes.isEmpty()) return 100
        val criticalCount = alerts.count { it.severity == AlertSeverity.CRITICAL }
        val warningCount = alerts.count { it.severity == AlertSeverity.WARNING }
        return (100 - criticalCount * 25 - warningCount * 8).coerceIn(0, 100)
    }
}
