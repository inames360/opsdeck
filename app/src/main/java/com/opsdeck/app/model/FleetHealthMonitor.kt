package com.opsdeck.app.model

enum class AlertSeverity {
    CRITICAL,
    WARNING,
    INFO
}

data class FleetAlert(
    val id: String,
    val hostname: String,
    val title: String,
    val description: String,
    val severity: AlertSeverity,
    val timestamp: String = "Just now",
    val quickFixAction: String = "Check Node"
)

object FleetHealthMonitor {

    const val CPU_WARNING_PERCENT = 75.0
    const val CPU_CRITICAL_PERCENT = 90.0
    const val DISK_WARNING_PERCENT = 80
    const val DISK_CRITICAL_PERCENT = 90
    const val TEMP_WARNING_C = 75.0
    const val TEMP_CRITICAL_C = 85.0
    const val LOW_MEMORY_AVAILABLE_MB = 100


    fun generateAlerts(nodes: List<FleetNode>): List<FleetAlert> {
        val alerts = mutableListOf<FleetAlert>()

        nodes.forEach { node ->
            val isOnline = node.status.equals("online", ignoreCase = true)
            val isGone = node.status.equals("offline", ignoreCase = true) || node.status == OutagePolicy.OUT_OF_REACH

            // 1. Offline or Disconnected Check
            if (node.status.equals("offline", ignoreCase = true)) {
                alerts.add(
                    FleetAlert(
                        id = "offline_${node.hostname}",
                        hostname = node.hostname,
                        title = "Node Disconnected",
                        description = "VPS ${node.hostname} (${node.tailscaleIp}) is offline or unreachable via Tailscale.",
                        severity = AlertSeverity.CRITICAL,
                        quickFixAction = "Ping Node"
                    )
                )
            }

            // The numbers of a node that is gone are from before that
            if (!isGone) {
                // 2. High CPU Check: measured CPU% when the host reports it, else the legacy raw load-average rule
                val measuredCpu = node.resources.cpuPercent
                if (measuredCpu >= 0) {
                    if (measuredCpu >= CPU_WARNING_PERCENT) {
                        alerts.add(
                            FleetAlert(
                                id = "cpu_${node.hostname}",
                                hostname = node.hostname,
                                title = "High CPU Usage",
                                description = "CPU is at ${measuredCpu.toInt()}% on ${node.hostname} (${node.regionDisplayName}).",
                                severity = if (measuredCpu >= CPU_CRITICAL_PERCENT) AlertSeverity.CRITICAL else AlertSeverity.WARNING,
                                quickFixAction = "View Processes"
                            )
                        )
                    }
                } else if (node.resources.load > 0.0) {
                    val cores = node.resources.cpuCores.coerceAtLeast(1)
                    val warnThreshold = cores * 0.85
                    val critThreshold = cores * 1.50
                    if (node.resources.load > warnThreshold) {
                        alerts.add(
                            FleetAlert(
                                id = "cpu_${node.hostname}",
                                hostname = node.hostname,
                                title = "High CPU Load",
                                description = "CPU load is ${node.resources.load} (${cores}c) on ${node.hostname} (${node.regionDisplayName}).",
                                severity = if (node.resources.load > critThreshold) AlertSeverity.CRITICAL else AlertSeverity.WARNING,
                                quickFixAction = "View Processes"
                            )
                        )
                    }
                }

                // 2b. Disk Space Check
                val diskPct = node.resources.diskUsedPercent
                if (diskPct >= DISK_WARNING_PERCENT) {
                    alerts.add(
                        FleetAlert(
                            id = "disk_${node.hostname}",
                            hostname = node.hostname,
                            title = "Low Disk Space",
                            description = "Root filesystem is $diskPct% full on ${node.hostname} (${node.resources.diskFree} free).",
                            severity = if (diskPct >= DISK_CRITICAL_PERCENT) AlertSeverity.CRITICAL else AlertSeverity.WARNING,
                            quickFixAction = "Disk Usage"
                        )
                    )
                }

                // 2c. Temperature Check (only hosts that expose thermal sensors)
                val tempC = node.resources.temperatureC
                if (tempC >= TEMP_WARNING_C) {
                    alerts.add(
                        FleetAlert(
                            id = "temp_${node.hostname}",
                            hostname = node.hostname,
                            title = "High Temperature",
                            description = "${node.hostname} is running at ${tempC.toInt()}°C.",
                            severity = if (tempC >= TEMP_CRITICAL_C) AlertSeverity.CRITICAL else AlertSeverity.WARNING,
                            quickFixAction = "View Processes"
                        )
                    )
                }

                // 3. Low Memory Check: one generic threshold for every node (small VPS idle at a few hundred MB free)
                if (node.resources.memoryAvailableMb in 0 until LOW_MEMORY_AVAILABLE_MB) {
                    alerts.add(
                        FleetAlert(
                            id = "mem_${node.hostname}",
                            hostname = node.hostname,
                            title = "Low Available Memory",
                            description = "${node.hostname} has only ${node.resources.memoryAvailableMb} MB free RAM remaining.",
                            severity = AlertSeverity.WARNING,
                            quickFixAction = "Clear Cache"
                        )
                    )
                }
            }

            // 4. DNS Record Check
            if (node.cloudflareDns.isWrong) {
                alerts.add(
                    FleetAlert(
                        id = "dns_${node.hostname}",
                        hostname = node.hostname,
                        title = "Cloudflare DNS Misconfiguration",
                        description = if (node.cloudflareDns.isMismatch) {
                            "Zone record ${node.cloudflareDns.record} points to ${node.cloudflareDns.dnsIp.ifBlank { "another IP" }}, expected ${node.publicIp}."
                        } else {
                            "Zone record ${node.cloudflareDns.record} is missing or API Token invalid."
                        },
                        severity = AlertSeverity.WARNING,
                        quickFixAction = "Sync DNS"
                    )
                )
            }

            // 5. Pending Kernel Reboot (only alert while online — never nag to reboot an offline/rebooting node)
            if (isOnline && node.resources.rebootRequired) {
                alerts.add(
                    FleetAlert(
                        id = "reboot_${node.hostname}",
                        hostname = node.hostname,
                        title = "Kernel Reboot Required",
                        description = "System updates on ${node.hostname} require a kernel reboot.",
                        severity = AlertSeverity.INFO,
                        quickFixAction = "Reboot Node"
                    )
                )
            }

            if (!isGone) {
                // 6. Systemd Failed Services
                if (node.resources.failedServicesCount > 0) {
                    alerts.add(
                        FleetAlert(
                            id = "failed_svc_${node.hostname}",
                            hostname = node.hostname,
                            title = "Failed Systemd Services",
                            description = "${node.hostname} has ${node.resources.failedServicesCount} failed systemd service(s).",
                            severity = AlertSeverity.WARNING,
                            quickFixAction = "View Processes"
                        )
                    )
                }

                // 7. High Swap Usage
                if (node.resources.swapTotalMb > 0 && (node.resources.swapUsedMb.toDouble() / node.resources.swapTotalMb) > 0.80) {
                    alerts.add(
                        FleetAlert(
                            id = "swap_${node.hostname}",
                            hostname = node.hostname,
                            title = "High Swap Memory Usage",
                            description = "Swap memory is ${node.resources.swapUsedMb} / ${node.resources.swapTotalMb} MB on ${node.hostname}.",
                            severity = AlertSeverity.WARNING,
                            quickFixAction = "Clear Cache"
                        )
                    )
                }

                // 8. SSH Brute Force Attacks
                if (node.resources.failedSshLogins > 20) {
                    alerts.add(
                        FleetAlert(
                            id = "ssh_brute_${node.hostname}",
                            hostname = node.hostname,
                            title = "SSH Brute Force Attempts",
                            description = "${node.resources.failedSshLogins} failed SSH login attempts detected on ${node.hostname}.",
                            severity = AlertSeverity.WARNING,
                            quickFixAction = "Sync UFW"
                        )
                    )
                }
            }
        }

        return alerts
    }

    fun calculateHealthScore(nodes: List<FleetNode>, alerts: List<FleetAlert>): Int {
        if (nodes.isEmpty()) return 100
        val criticalCount = alerts.count { it.severity == AlertSeverity.CRITICAL }
        val warningCount = alerts.count { it.severity == AlertSeverity.WARNING }
        val score = 100 - (criticalCount * 25) - (warningCount * 8)
        return score.coerceIn(0, 100)
    }
}
