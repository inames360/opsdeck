package com.opsdeck.app.ui

import com.opsdeck.app.model.AiGatewayStatus
import com.opsdeck.app.model.BenchmarkRecord
import com.opsdeck.app.model.DockerContainer
import com.opsdeck.app.model.FleetDataRepository
import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.model.FleetPoint
import com.opsdeck.app.model.HealthStatus
import com.opsdeck.app.model.LlmModelStatus
import com.opsdeck.app.model.NodeResources
import com.opsdeck.app.model.NodeService
import com.opsdeck.app.model.SslCertificateInfo
import com.opsdeck.app.ui.components.PhoneStatus
import com.opsdeck.app.ui.components.StatusLevel
import kotlin.math.sin

/** Deterministic, offline fleet used only to render screens for review. */
object SampleFleetData {

    private const val NOW = 1_761_700_000_000L

    fun nodes(): List<FleetNode> = FleetDataRepository.getInitialNodes().mapIndexed { index, base ->
        val offline = base.hostname == "bravo"
        val stressed = base.hostname == "delta"
        val isNas = base.hostname == "charlie"
        base.copy(
            status = if (offline) "offline" else "online",
            resources = if (offline) base.resources else NodeResources(
                load = if (stressed) 1.62 else 0.08 + index * 0.04,
                memoryAvailableMb = if (stressed) 310 else 640 + index * 220,
                diskFree = "${18 + index * 3}G",
                dockerContainers = if (base.roles.first().contains("xray")) 4 else 1,
                uptime = "${3 + index} days",
                swapUsedMb = 120,
                swapTotalMb = 2048,
                failedServicesCount = if (stressed) 1 else 0,
                failedSshLogins = if (index == 2) 37 else 0,
                rebootRequired = index == 5,
                cpuPercent = if (stressed) 91.0 else 6.0 + index * 4.5,
                cpuCores = if (base.architecture == "aarch64") 4 else 2,
                memoryTotalMb = if (base.architecture == "aarch64") 24_000 else 1_000,
                diskUsedPercent = if (index == 3) 84 else 30 + index * 4,
                temperatureC = if (isNas) 47.0 else -1.0,
                netRxBytesPerSec = 180_000L + index * 95_000L,
                netTxBytesPerSec = 60_000L + index * 30_000L,
                probedAtMs = NOW
            ),
            networkSpeed = base.networkSpeed.copy(
                pingMs = if (offline) -1 else 38 + index * 17,
                vpnStatus = if (offline) "Offline / Timeout" else "SSH Telemetry Verified",
                proxyMode = base.roles.first()
            ),
            containers = if (offline) emptyList() else listOf(
                DockerContainer("a1b2c3$index", "xray-${base.hostname}", "teddysun/xray:1.8.24", "Up 6 days", "0.0.0.0:443->443/tcp", "--", "--"),
                DockerContainer("d4e5f6$index", "grafana", "grafana/grafana:11", if (index == 4) "Exited (1) 2 hours ago" else "Up 12 days", "3000/tcp", "--", "--")
            ),
            services = if (offline) emptyList() else listOf(
                NodeService("tailscaled", "Systemd Daemon", "ACTIVE", 41641, "Verified via systemctl is-active"),
                NodeService("docker", "Systemd Daemon", "ACTIVE", base.sshPort, "Verified via systemctl is-active")
            )
        )
    }

    fun aiStatus(): AiGatewayStatus = AiGatewayStatus(
        liteLlmStatus = HealthStatus.HEALTHY,
        liteLlmLatencyMs = 182,
        ollamaStatus = HealthStatus.DEGRADED,
        ollamaLatencyMs = 1430,
        models = listOf(
            LlmModelStatus("gpt-4o", "gpt-4o", "LiteLLM", true, 182, HealthStatus.HEALTHY),
            LlmModelStatus("claude-3-5-sonnet", "claude-3-5-sonnet", "LiteLLM", true, 190, HealthStatus.HEALTHY),
            LlmModelStatus("qwen2.5:14b", "qwen2.5:14b", "Ollama", true, 1430, HealthStatus.DEGRADED),
            LlmModelStatus("llama3.2", "llama3.2", "Ollama", false, -1, HealthStatus.UNAVAILABLE)
        ),
        lastCheckTimestamp = NOW
    )

    fun sslCerts(): List<SslCertificateInfo> = listOf("alpha", "charlie", "golf", "juliet", "kilo").mapIndexed { i, host ->
        SslCertificateInfo(
            domain = "$host.example.net",
            issuer = "Let's Encrypt R11",
            validFromTimestamp = NOW - 40L * 86_400_000L,
            expiryTimestamp = NOW + (21L + i * 9) * 86_400_000L,
            remainingDays = 21L + i * 9
        )
    }

    fun fleetSeries(): List<FleetPoint> = (0 until 36).map { i ->
        val wave = sin(i / 4.0).toFloat()
        FleetPoint(
            timestampMs = NOW - (36 - i) * 60_000L,
            onlineCount = 9,
            totalCount = 10,
            avgCpuPercent = 24f + wave * 9f + (if (i in 22..25) 18f else 0f),
            avgMemPercent = 58f + wave * 4f,
            rxBytesPerSec = (1_400_000 + wave * 500_000).toLong(),
            txBytesPerSec = (520_000 + wave * 160_000).toLong()
        )
    }

    fun nodeBeats(nodes: List<FleetNode>): Map<String, List<StatusLevel>> = nodes.associate { node ->
        node.hostname.lowercase() to List(24) { i ->
            when {
                node.hostname == "bravo" && i >= 18 -> StatusLevel.CRITICAL
                node.hostname == "delta" && i % 5 == 0 -> StatusLevel.WARNING
                node.hostname == "charlie" && i == 7 -> StatusLevel.CRITICAL
                else -> StatusLevel.OK
            }
        }
    }

    fun nodeHistory(): List<com.opsdeck.app.model.MetricSample> = (0 until 40).map { i ->
        val wave = sin(i / 3.0).toFloat()
        com.opsdeck.app.model.MetricSample(
            timestampMs = NOW - (40 - i) * 60_000L,
            online = i != 12,
            pingMs = 80,
            cpuPercent = if (i == 12) -1f else 55f + wave * 25f + (if (i > 33) 20f else 0f),
            memPercent = if (i == 12) -1f else 66f + wave * 3f,
            diskPercent = 84f,
            rxBytesPerSec = 400_000L,
            txBytesPerSec = 120_000L,
            temperatureC = -1f
        )
    }

    /** Newest first, like FleetDataRepository.saveBenchmarkRecord; index 5 is a failed upload (saved as 0). */
    fun benchmarkHistory(): List<BenchmarkRecord> = (0 until 8).map { i ->
        BenchmarkRecord(
            timestamp = NOW - i * 6 * 3_600_000L,
            appToServerMbps = if (i == 5) 0.0 else 38.0 + (i % 3) * 6.5,
            serverToAppMbps = 92.0 + sin(i.toDouble()) * 18.0,
            pingMs = 62 + (i % 4) * 7,
            hopCount = 9 + i % 2,
            city = "Paris"
        )
    }

    fun phone(): PhoneStatus = PhoneStatus(
        batteryPercent = 78,
        isCharging = false,
        batteryTempC = 31f,
        networkType = "Wi-Fi",
        isOnline = true,
        isVpnActive = true,
        isMetered = false
    )
}
