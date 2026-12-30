package com.opsdeck.app.model

import java.util.concurrent.ConcurrentHashMap

internal data class HostCounterSnapshot(
    val cpuStatLine: String,
    val netRxBytes: Long,
    val netTxBytes: Long,
    val capturedAtMs: Long
)

/**
 * Builds remote SSH telemetry probe scripts and caches per-host `/proc/stat` and `/proc/net/dev`
 * baseline counters for zero-sleep single-pass CPU and bandwidth deltas on warm refreshes.
 */
internal object NodeProbeScriptBuilder {
    const val WARM_SNAPSHOT_MAX_AGE_MS = 10 * 60_000L
    internal const val MAX_CACHED_HOSTS = 64
    private val lastCounters = ConcurrentHashMap<String, HostCounterSnapshot>()

    internal fun cachedHostCount(): Int = lastCounters.size

    fun getFreshSnapshot(
        hostname: String,
        nowMs: Long = monotonicNowMs(),
        maxAgeMs: Long = WARM_SNAPSHOT_MAX_AGE_MS
    ): HostCounterSnapshot? {
        val snap = lastCounters[hostname.trim().lowercase()] ?: return null
        val age = nowMs - snap.capturedAtMs
        return if (age in 50L..maxAgeMs) snap else null
    }

    fun recordSnapshot(
        hostname: String,
        cpuStatLine: String,
        netRxBytes: Long,
        netTxBytes: Long,
        nowMs: Long = monotonicNowMs()
    ) {
        val key = hostname.trim().lowercase()
        if (key.isEmpty() || cpuStatLine.isBlank()) return
        if (lastCounters.size >= MAX_CACHED_HOSTS && !lastCounters.containsKey(key)) {
            lastCounters.entries.removeIf { (_, snap) -> nowMs - snap.capturedAtMs > WARM_SNAPSHOT_MAX_AGE_MS }
            while (lastCounters.size >= MAX_CACHED_HOSTS) {
                val oldestKey = lastCounters.entries.minByOrNull { it.value.capturedAtMs }?.key ?: break
                lastCounters.remove(oldestKey)
            }
        }
        lastCounters[key] = HostCounterSnapshot(
            cpuStatLine = cpuStatLine,
            netRxBytes = netRxBytes,
            netTxBytes = netTxBytes,
            capturedAtMs = nowMs
        )
    }

    fun computeNetRateBps(prevBytes: Long, currentBytes: Long, elapsedMs: Long): Long {
        if (elapsedMs <= 0L || currentBytes < prevBytes) return 0L
        return ((currentBytes - prevBytes) * 1000L) / elapsedMs
    }

    fun monotonicNowMs(): Long = System.nanoTime() / 1_000_000L

    fun clearHost(hostname: String) {
        lastCounters.remove(hostname.trim().lowercase())
    }

    fun clearAll() {
        lastCounters.clear()
    }

    fun buildProbeScript(node: FleetNode, warmSnapshot: HostCounterSnapshot?): String {
        val ociProbeSnippet = if (node.provider.contains("oracle", ignoreCase = true) && !node.ociCloudInfo.isOci) {
            """OCI_RAW=$(curl -fs -m 1 -H 'Authorization: Bearer Oracle' http://169.254.169.254/opc/v2/instance/ 2>/dev/null | tr -d '\n\r'); [ -n "${'$'}OCI_RAW" ] && echo "OCI_META|${'$'}OCI_RAW""""
        } else {
            ""
        }
        val safeHostFallback = node.hostname.replace(Regex("[^a-zA-Z0-9._-]"), "")
        val safeArchFallback = node.architecture.replace(Regex("[^a-zA-Z0-9._+-]"), "")
        val safeKernFallback = node.kernel.replace(Regex("[^a-zA-Z0-9._+-]"), "")
        val sampleSnippet = if (warmSnapshot != null) {
            """
            C2=$(head -n1 /proc/stat 2>/dev/null)
            N2=$(sed 's/:/ /' /proc/net/dev 2>/dev/null | awk 'NR>2 && $1 != "lo" {rx+=$2; tx+=$10} END {printf "%.0f %.0f", rx, tx}')
            echo "SAMPLE|0||${'$'}C2||${'$'}N2"
            """.trimIndent()
        } else {
            """
            C1=$(head -n1 /proc/stat 2>/dev/null)
            N1=$(sed 's/:/ /' /proc/net/dev 2>/dev/null | awk 'NR>2 && $1 != "lo" {rx+=$2; tx+=$10} END {printf "%.0f %.0f", rx, tx}')
            if sleep 0.25 2>/dev/null; then IV=250; else sleep 1; IV=1000; fi
            C2=$(head -n1 /proc/stat 2>/dev/null)
            N2=$(sed 's/:/ /' /proc/net/dev 2>/dev/null | awk 'NR>2 && $1 != "lo" {rx+=$2; tx+=$10} END {printf "%.0f %.0f", rx, tx}')
            echo "SAMPLE|${'$'}IV|${'$'}C1|${'$'}C2|${'$'}N1|${'$'}N2"
            """.trimIndent()
        }
        return """
            export LC_ALL=C LANG=C
            HOSTN=$(hostname 2>/dev/null | head -n1 | tr -d '\r\n' || echo "$safeHostFallback")
            ARCH=$(uname -m 2>/dev/null | head -n1 | tr -d '\r\n' || echo "$safeArchFallback")
            KERN=$(uname -r 2>/dev/null | head -n1 | tr -d '\r\n' || echo "$safeKernFallback")
            LOAD=$(awk '{print $1}' /proc/loadavg 2>/dev/null | head -n1 | tr -d '\r\n')
            [ -z "${'$'}LOAD" ] && LOAD="-1"
            MEM=$(awk '/^MemAvailable:/{a=$2} /^MemFree:/{f=$2} /^Buffers:/{b=$2} /^Cached:/{c=$2} END{v=(a>0?a:(f+b+c)); if(v>0) printf "%.0f", v/1024; else print -1}' /proc/meminfo 2>/dev/null || free -m 2>/dev/null | awk '/^Mem:/{print $7}' | head -n1 | tr -d '\r\n')
            [ -z "${'$'}MEM" ] && MEM="-1"
            DISK_MNT="/"
            DISK=$(df -P -h "${'$'}DISK_MNT" 2>/dev/null | awk 'NR==2 {print $4}' | head -n1 | tr -d '\r\n')
            [ -z "${'$'}DISK" ] && DISK="--"
            UPTIME=$(uptime -p 2>/dev/null | sed 's/^up //' | head -n1 | tr -d '\r\n')
            if [ -z "${'$'}UPTIME" ]; then
                UPTIME=$(uptime 2>/dev/null | awk -F'up ' '{print $2}' | awk -F',' '{print $1}' | head -n1 | tr -d '\r\n')
            fi
            [ -z "${'$'}UPTIME" ] && UPTIME="--"
            SWAP_USED=$(free -m 2>/dev/null | awk '/^Swap:/{print $3}' | head -n1 | tr -d '\r\n')
            [ -z "${'$'}SWAP_USED" ] && SWAP_USED="0"
            SWAP_TOTAL=$(free -m 2>/dev/null | awk '/^Swap:/{print $2}' | head -n1 | tr -d '\r\n')
            [ -z "${'$'}SWAP_TOTAL" ] && SWAP_TOTAL="0"
            FAILED_SVC=$(systemctl --failed --no-legend --no-pager 2>/dev/null | grep -c "\.service" 2>/dev/null || true)
            FAILED_SVC=$(printf '%s' "${'$'}FAILED_SVC" | tail -n1 | tr -cd '0-9')
            [ -z "${'$'}FAILED_SVC" ] && FAILED_SVC="0"
            FAILED_SSH=$(sudo -n tail -n 2000 /var/log/auth.log /var/log/secure 2>/dev/null | grep -c "Failed password" 2>/dev/null || tail -n 2000 /var/log/auth.log /var/log/secure 2>/dev/null | grep -c "Failed password" 2>/dev/null || true)
            FAILED_SSH=$(printf '%s' "${'$'}FAILED_SSH" | tail -n1 | tr -cd '0-9')
            [ -z "${'$'}FAILED_SSH" ] && FAILED_SSH="0"
            REBOOT_REQ=$([ -f /var/run/reboot-required ] && [ /var/run/reboot-required -nt /proc/1 ] && echo "YES" || echo "NO")
            echo "META|${'$'}HOSTN|${'$'}ARCH|${'$'}KERN|${'$'}LOAD|${'$'}MEM|${'$'}DISK|${'$'}UPTIME|${'$'}SWAP_USED|${'$'}SWAP_TOTAL|${'$'}FAILED_SVC|${'$'}FAILED_SSH|${'$'}REBOOT_REQ"
            NPROC=$(nproc 2>/dev/null || grep -c ^processor /proc/cpuinfo 2>/dev/null)
            MEM_TOTAL=$(awk '/^MemTotal:/{printf "%.0f", $2/1024}' /proc/meminfo 2>/dev/null || free -m 2>/dev/null | awk '/^Mem:/{print $2}' | head -n1)
            DISK_PCT=$(df -P "${'$'}DISK_MNT" 2>/dev/null | awk 'NR==2 {gsub("%","",$5); print $5}')
            TEMP_RAW=$(cat /sys/class/thermal/thermal_zone*/temp /sys/class/hwmon/hwmon*/temp1_input 2>/dev/null | sort -n | tail -n1)
            echo "EXTRA|${'$'}NPROC|${'$'}MEM_TOTAL|${'$'}DISK_PCT|${'$'}TEMP_RAW"
            $sampleSnippet
            for DOCK_BIN in docker /usr/local/bin/docker; do
                if [ -x "${'$'}DOCK_BIN" ] || command -v "${'$'}DOCK_BIN" >/dev/null 2>&1; then
                    sudo -n "${'$'}DOCK_BIN" ps -a --format "CONTAINER|{{.ID}}|{{.Names}}|{{.Image}}|{{.Status}}|{{.Ports}}" 2>/dev/null || "${'$'}DOCK_BIN" ps -a --format "CONTAINER|{{.ID}}|{{.Names}}|{{.Image}}|{{.Status}}|{{.Ports}}" 2>/dev/null || true
                    break
                fi
            done
            if command -v systemctl >/dev/null 2>&1; then
                SVCS="xray tailscaled docker nginx litellm ollama"
                STATES=$(systemctl is-active ${'$'}SVCS 2>/dev/null || true)
                if [ -n "${'$'}STATES" ]; then
                    set -- ${'$'}SVCS
                    for st in ${'$'}STATES; do
                        [ "${'$'}st" = "active" ] && echo "SERVICE|${'$'}1|ACTIVE"
                        [ "${'$'}st" = "failed" ] && echo "SERVICE|${'$'}1|FAILED"
                        shift
                    done
                fi
            fi
            if command -v ufw >/dev/null 2>&1; then
                UFW_RAW=$({ sudo -n ufw status 2>/dev/null || ufw status 2>/dev/null; } | grep -E "Status:|ALLOW|DENY|REJECT|LIMIT" | tr '\n' ';' | tr -s ' ')
                [ -n "${'$'}UFW_RAW" ] && echo "UFW|${'$'}UFW_RAW"
            fi
            $ociProbeSnippet
            true
        """.trimIndent()
    }
}
