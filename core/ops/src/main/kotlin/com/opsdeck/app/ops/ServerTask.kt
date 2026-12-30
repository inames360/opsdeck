package com.opsdeck.app.ops

import com.opsdeck.app.model.SshCommandCatalog

/** What to ask before a task that interrupts something. */
class TaskQuestion(val warning: (host: String) -> String, val confirmLabel: String)

/**
 * Everything the app does on a server with one tap: the command, how long it may take, and the question before it. Every
 * page starts a task from here, so it is the same task everywhere. A new one is one entry.
 */
enum class ServerTask(
    val label: String,
    val command: String,
    val timeoutMs: Long = CHECK_MS,
    /** What to say when it worked. Empty for a task that is run for its output. */
    private val done: (host: String) -> String = { "" },
    /** Null when it can run at once. */
    val question: TaskQuestion? = null
) {
    // ---------- only look ----------
    LOAD(
        "Load",
        "(top -b -n 1 2>/dev/null | head -n 12 || uptime); echo ''; (free -m 2>/dev/null || true); echo ''; df -h /"
    ),
    BUSY_PROCESSES("Busy processes", SshCommandCatalog.processesOrFailedUnits(false)),
    FAILED_SERVICES("Failed services", SshCommandCatalog.processesOrFailedUnits(true)),
    DISK_USAGE("Disk usage", SshCommandCatalog.DISK_USAGE),
    OPEN_PORTS(
        "Open ports",
        "sudo -n ss -tulpn 2>/dev/null || ss -tulpn 2>/dev/null || sudo -n netstat -tulpn 2>/dev/null || netstat -tulpn 2>/dev/null"
    ),
    FIREWALL_STATUS("Firewall", SshCommandCatalog.UFW_STATUS),
    TAILSCALE_STATUS("Tailscale", SshCommandCatalog.TAILSCALE_STATUS),
    TAILSCALE_RELAY("Tailscale relay", SshCommandCatalog.TAILSCALE_RELAY_STATUS),
    CONTAINERS(
        "Containers",
        "sudo -n docker ps -a 2>/dev/null || docker ps -a 2>/dev/null || sudo -n /usr/local/bin/docker ps -a 2>/dev/null || /usr/local/bin/docker ps -a"
    ),
    VPN_SERVER_STATE("Server state", VPN_SERVER_STATE_COMMAND),
    XRAY_LOG("Xray log", SshCommandCatalog.XRAY_LOGS),
    LITELLM_LOG("LiteLLM log", SshCommandCatalog.LITELLM_LOGS),
    OLLAMA_MODELS("Ollama models", SshCommandCatalog.OLLAMA_MODELS),
    CERTIFICATES("Certificates", SshCommandCatalog.CERT_STATUS),

    // ---------- change something ----------
    CLEAR_CACHE(
        "Clear memory cache", SshCommandCatalog.CLEAR_KERNEL_CACHE,
        // It writes everything to the disk first, and that can take a while on a busy server
        timeoutMs = 30_000L,
        done = { "Page cache cleared on $it" }
    ),
    RENEW_CERTIFICATES(
        "Renew certificates", SshCommandCatalog.RENEW_CERTS,
        // Certbot asks its servers about every certificate. Stopping it halfway looks like a failure and can leave a lock
        timeoutMs = 180_000L,
        done = { "Certificate renewal ran on $it" }
    ),
    RELOAD_FIREWALL(
        "Reload firewall", SshCommandCatalog.RELOAD_UFW,
        timeoutMs = 15_000L,
        done = { "Firewall rules reloaded on $it" },
        question = TaskQuestion({ "If a saved ufw rule blocks SSH, you can lose access to $it." }, "Reload")
    ),
    RESTART_XRAY(
        "Restart Xray", SshCommandCatalog.RESTART_XRAY,
        timeoutMs = RESTART_MS,
        done = { "Xray restarted on $it" },
        question = TaskQuestion({ "Active proxy connections through $it will drop while Xray restarts." }, "Restart")
    ),
    RESTART_OLLAMA(
        "Restart Ollama", SshCommandCatalog.RESTART_OLLAMA,
        timeoutMs = RESTART_MS,
        done = { "Ollama restarted on $it" },
        question = TaskQuestion({ "AI requests that are running on $it are cut off." }, "Restart")
    ),
    RESTART_LITELLM(
        "Restart LiteLLM", SshCommandCatalog.RESTART_LITELLM,
        timeoutMs = RESTART_MS,
        done = { "LiteLLM restarted on $it" },
        question = TaskQuestion({ "Apps that use LiteLLM on $it are cut off for a moment." }, "Restart")
    ),
    REBOOT(
        "Reboot", SshCommandCatalog.SAFE_REBOOT,
        timeoutMs = 10_000L,
        done = { "Reboot scheduled on $it" },
        question = TaskQuestion({ "All SSH and proxy sessions and services on $it stop until it is back online." }, "Reboot")
    );

    fun doneText(host: String): String = done(host)

    /** The title of the window with the [question]. */
    fun questionTitle(host: String): String = if (this == REBOOT) "Reboot $host?" else "$label on $host?"
}

private const val CHECK_MS = 45_000L
private const val RESTART_MS = 30_000L

private const val VPN_SERVER_STATE_COMMAND =
    "echo '=== OS & BBR ==='; (. /etc/os-release 2>/dev/null && echo \"\$PRETTY_NAME\") || uname -a; " +
        "sysctl -n net.ipv4.tcp_congestion_control net.core.default_qdisc 2>/dev/null; " +
        "echo '=== NTP ==='; timedatectl status 2>/dev/null | grep -E 'System clock|NTP service' || true; " +
        "echo '=== XRAY (SYSTEMD / DOCKER) ==='; systemctl is-active xray 2>/dev/null || true; " +
        "(sudo -n docker ps --filter name=xray --format 'DOCKER: {{.Names}} {{.Status}} ({{.Ports}})' 2>/dev/null || " +
        "docker ps --filter name=xray --format 'DOCKER: {{.Names}} {{.Status}} ({{.Ports}})' 2>/dev/null || true); " +
        "echo '=== TRAFFIC / VNSTAT ==='; (vnstat -m 2>/dev/null | tail -n 6 || true)"
