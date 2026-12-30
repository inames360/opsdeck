package com.opsdeck.app.ops

enum class AlertSeverity { CRITICAL, WARNING, INFO }

/** Which chart of a server tells how an alert develops. */
enum class AlertTrend { CPU, MEMORY, DISK, LOGINS }

/** What the button of an alert does. */
enum class QuickFix(
    val label: String,
    /** What runs on the server; null when the app does something itself. */
    val task: ServerTask? = null
) {
    CHECK_AGAIN("Ping node"),
    CLEAR_CACHE("Clear cache", ServerTask.CLEAR_CACHE),
    SHOW_PROCESSES("View processes", ServerTask.BUSY_PROCESSES),
    SHOW_FAILED_SERVICES("Show failed services", ServerTask.FAILED_SERVICES),
    SHOW_DISK_USAGE("Show disk usage", ServerTask.DISK_USAGE),
    RELOAD_FIREWALL("Reload firewall", ServerTask.RELOAD_FIREWALL),
    REBOOT("Reboot node", ServerTask.REBOOT),
    CORRECT_DNS("Correct DNS"),
    SHOW_CERTIFICATE("Show certificate"),
    OPEN_NODE("Open node")
}

/**
 * Every kind of alert: its words, its button and the chart behind it. A new kind is one entry here, and the place that
 * finds it.
 */
enum class AlertKind(
    /** Part of the saved list of muted alerts, so it never changes, not even when the words do. */
    val savedName: String,
    /** The same for the ids of alerts, which also say what the user was already told about. */
    val idPrefix: String,
    /** What the user reads. */
    val label: String,
    val fix: QuickFix,
    val trend: AlertTrend? = null
) {
    OFFLINE("Node Disconnected", "offline_", "Offline", QuickFix.CHECK_AGAIN),
    CPU_USAGE("High CPU Usage", "cpu_", "CPU is busy", QuickFix.SHOW_PROCESSES, AlertTrend.CPU),

    /** The older kind of the same: this server says only how many programs wait. */
    CPU_LOAD("High CPU Load", "cpu_", "CPU is busy", QuickFix.SHOW_PROCESSES, AlertTrend.CPU),
    DISK("Low Disk Space", "disk_", "Disk almost full", QuickFix.SHOW_DISK_USAGE, AlertTrend.DISK),
    TEMPERATURE("High Temperature", "temp_", "Too hot", QuickFix.SHOW_PROCESSES),
    MEMORY("Low Available Memory", "mem_", "Low on memory", QuickFix.CLEAR_CACHE, AlertTrend.MEMORY),
    SWAP("High Swap Memory Usage", "swap_", "Swap almost full", QuickFix.CLEAR_CACHE, AlertTrend.MEMORY),
    DNS("Cloudflare DNS Misconfiguration", "dns_", "DNS record is wrong", QuickFix.CORRECT_DNS),
    REBOOT("Kernel Reboot Required", "reboot_", "Reboot needed", QuickFix.REBOOT),
    FAILED_SERVICES("Failed Systemd Services", "failed_svc_", "Failed services", QuickFix.SHOW_FAILED_SERVICES),
    FAILED_LOGINS("SSH Brute Force Attempts", "ssh_brute_", "Many failed SSH logins", QuickFix.RELOAD_FIREWALL, AlertTrend.LOGINS),
    CERTIFICATE_EXPIRY("TLS Certificate Expiry", "cert_", "Certificate expires", QuickFix.SHOW_CERTIFICATE),
    CERTIFICATE_TRUST("TLS Certificate Trust", "cert_", "Certificate is not trusted", QuickFix.SHOW_CERTIFICATE),
    NOT_CHECKED("Baseline Probe", "baseline_", "Not checked yet", QuickFix.OPEN_NODE);

    /** The id of the alert itself, such as "disk_web1". */
    fun alertId(host: String): String = idPrefix + host

    /** The name under which it stands in the list of alerts, and under which it is muted, such as "web1|Low Disk Space". */
    fun incidentId(host: String): String = "$host|$savedName"
}
