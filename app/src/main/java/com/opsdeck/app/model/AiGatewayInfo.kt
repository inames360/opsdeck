package com.opsdeck.app.model

import androidx.compose.runtime.Immutable

enum class HealthStatus {
    HEALTHY,    // Green: Online and latency < 1000ms
    DEGRADED,   // Yellow: Online but latency > 1000ms
    UNAVAILABLE // Red: Offline / Error
}

@Immutable
data class LlmModelStatus(
    val id: String,
    val name: String,
    val provider: String, // "LiteLLM" or "Ollama"
    val isAvailable: Boolean,
    val latencyMs: Long,
    val status: HealthStatus,
    /** The gateway answered but did not show its models (it asks for a key), so nobody knows whether this one is there. */
    val isUnknown: Boolean = false
)

@Immutable
data class AiGatewayStatus(
    val liteLlmStatus: HealthStatus = HealthStatus.UNAVAILABLE,
    val liteLlmLatencyMs: Long = -1L,
    val liteLlmHost: String = AiGatewayLabels.liteLlm(),
    val ollamaStatus: HealthStatus = HealthStatus.UNAVAILABLE,
    val ollamaLatencyMs: Long = -1L,
    val ollamaHost: String = AiGatewayLabels.ollama(),
    val models: List<LlmModelStatus> = emptyList(),
    /** 0 = never checked. */
    val lastCheckTimestamp: Long = 0L
) {
    /** The endpoints that are set up, by name. */
    val endpoints: List<Pair<String, HealthStatus>>
        get() = listOf(Triple("LiteLLM", liteLlmHost, liteLlmStatus), Triple("Ollama", ollamaHost, ollamaStatus))
            .filter { (_, host, _) -> host.isNotBlank() }.map { (name, _, status) -> name to status }

    val activeModelCount: Int
        get() = models.count { it.isAvailable }

    /** "3 of 5 models available", without calling a model missing that the gateway only did not list. */
    val modelSummary: String
        get() {
            val unknown = models.count { it.isUnknown }
            return when {
                unknown == 0 -> "$activeModelCount of ${models.size} models available"
                unknown == models.size -> "Models not known"
                else -> "$activeModelCount of ${models.size} models available, $unknown not known"
            }
        }

    /** Only the endpoints that are set up count: a gateway without Ollama is not half broken. */
    val overallStatus: HealthStatus
        get() {
            val states = endpoints.map { it.second }.ifEmpty { listOf(liteLlmStatus, ollamaStatus) }
            return when {
                states.all { it == HealthStatus.HEALTHY } -> HealthStatus.HEALTHY
                states.all { it == HealthStatus.UNAVAILABLE } -> HealthStatus.UNAVAILABLE
                else -> HealthStatus.DEGRADED
            }
        }
}

@Immutable
data class SslCertificateInfo(
    val domain: String,
    val issuer: String,
    val validFromTimestamp: Long,
    val expiryTimestamp: Long,
    val remainingDays: Long,
    val isReachable: Boolean = true,
    val errorMessage: String? = null,
    val isTrustedChain: Boolean = true,
    val trustWarning: String? = null,
    /** The check failed, the name is only that of a node, and no trusted certificate was ever seen there: no website, no alert. */
    val maybeNoWebsite: Boolean = false
) {
    val status: HealthStatus
        get() = when {
            !isReachable -> HealthStatus.UNAVAILABLE
            !isTrustedChain -> HealthStatus.UNAVAILABLE
            remainingDays < 14 -> HealthStatus.UNAVAILABLE  // Red badge (< 14 days)
            remainingDays <= 30 -> HealthStatus.DEGRADED    // Yellow badge (14 - 30 days)
            else -> HealthStatus.HEALTHY                   // Green badge (> 30 days)
        }

    val isExpiringSoon: Boolean
        get() = remainingDays < 14
}

data class QuickMaintenanceResult(
    val actionName: String,
    val commandExecuted: String,
    val output: String,
    val isSuccess: Boolean,
    val timestamp: Long = System.currentTimeMillis()
)

/** Default "host (ip:port)" labels of the configured AI gateway endpoints (config catalog `aiGateway`). */
object AiGatewayLabels {
    private fun label(e: com.opsdeck.app.config.AiEndpoint): String {
        val ip = e.fallbackHosts.firstOrNull().orEmpty()
        return when {
            e.hostname.isBlank() -> if (ip.isBlank()) "" else "$ip:${e.port}"
            ip.isBlank() -> "${e.hostname}:${e.port}"
            else -> "${e.hostname} ($ip:${e.port})"
        }
    }
    fun liteLlm(): String = label(com.opsdeck.app.config.AppCatalog.current.aiGateway.liteLlm)
    fun ollama(): String = label(com.opsdeck.app.config.AppCatalog.current.aiGateway.ollama)
}
