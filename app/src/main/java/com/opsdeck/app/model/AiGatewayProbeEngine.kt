package com.opsdeck.app.model

import android.content.Context
import com.google.gson.JsonParser
import java.security.cert.Certificate
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLSession
import javax.net.ssl.X509TrustManager
import kotlin.math.roundToLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

object AiGatewayProbeEngine {

    /**
     * Parses OpenAI / LiteLLM `/v1/models` JSON payloads (`{"data":[{"id":"..."}]}`) using [JsonParser].
     * Ignores nested `"id"` fields inside permission or metadata child objects and returns `emptyList()` on malformed JSON.
     */
    internal fun parseOpenAiModelIdsJson(rawJson: String?): List<String> {
        if (rawJson.isNullOrBlank()) return emptyList()
        return try {
            val root = JsonParser.parseString(rawJson)
            if (!root.isJsonObject) return emptyList()
            val dataArray = root.asJsonObject.get("data")
            if (dataArray == null || !dataArray.isJsonArray) return emptyList()
            val ids = mutableListOf<String>()
            for (element in dataArray.asJsonArray) {
                if (!element.isJsonObject) continue
                val idEl = element.asJsonObject.get("id")
                val id = if (idEl != null && idEl.isJsonPrimitive) idEl.asString.trim() else ""
                if (id.isNotEmpty()) {
                    ids.add(id)
                }
            }
            ids
        } catch (e: Exception) {
            SafeLog.d("AiGatewayProbeEngine", "L50: ${e.javaClass.simpleName}")
            emptyList()
        }
    }

    /** Null when [rawJson] is no list of models, for example the health page of the gateway. */
    internal fun modelIdsOrNull(rawJson: String?): List<String>? {
        val ids = parseOpenAiModelIdsJson(rawJson)
        return if (ids.isEmpty() && !rawJson.orEmpty().contains("\"data\"")) null else ids
    }

    /**
     * Parses Ollama `/api/tags` JSON payloads (`{"models":[{"name":"..."}]}`) using [JsonParser].
     * Safely handles nested details objects, escaped quotes, empty arrays, and malformed JSON.
     */
    internal fun parseOllamaModelNamesJson(rawJson: String?): List<String> {
        if (rawJson.isNullOrBlank()) return emptyList()
        return try {
            val root = JsonParser.parseString(rawJson)
            if (!root.isJsonObject) return emptyList()
            val modelsArray = root.asJsonObject.get("models")
            if (modelsArray == null || !modelsArray.isJsonArray) return emptyList()
            val names = mutableListOf<String>()
            for (element in modelsArray.asJsonArray) {
                if (!element.isJsonObject) continue
                val obj = element.asJsonObject
                val nameEl = obj.get("name") ?: obj.get("model")
                val name = if (nameEl != null && nameEl.isJsonPrimitive) nameEl.asString.trim() else ""
                if (name.isNotEmpty()) {
                    names.add(name)
                }
            }
            names
        } catch (e: Exception) {
            SafeLog.d("AiGatewayProbeEngine", "L77: ${e.javaClass.simpleName}")
            emptyList()
        }
    }

    internal fun evaluateServerTrust(
        certs: Array<Certificate>?,
        domain: String,
        session: SSLSession?,
        trustManager: X509TrustManager? = null,
        hostnameVerifier: HostnameVerifier = HttpsURLConnection.getDefaultHostnameVerifier()
    ): Pair<Boolean, String?> = if (trustManager != null) {
        TlsCertificateInspector.evaluateServerTrust(certs, domain, session, trustManager, hostnameVerifier)
    } else {
        TlsCertificateInspector.evaluateServerTrust(certs = certs, domain = domain, session = session, hostnameVerifier = hostnameVerifier)
    }

    internal val monitoredModelIds: List<String> get() = com.opsdeck.app.config.AppCatalog.current.aiGateway.monitoredModels

    internal val targetDomains: List<String> get() = com.opsdeck.app.config.AppCatalog.current.aiGateway.sslTargetDomains

    private val liteLlmPort: Int
        get() = com.opsdeck.app.config.AppCatalog.current.aiGateway.liteLlm.port.takeIf { it in 1..65535 } ?: 4000

    private val ollamaPort: Int
        get() = com.opsdeck.app.config.AppCatalog.current.aiGateway.ollama.port.takeIf { it in 1..65535 } ?: 11434

    suspend fun probeAiGatewayHealth(
        nodes: List<FleetNode>,
        context: Context? = null
    ): AiGatewayStatus = withContext(Dispatchers.IO) {
        val gateway = com.opsdeck.app.config.AppCatalog.current.aiGateway
        val liteLlmNode = nodes.find { gateway.liteLlm.hostname.isNotBlank() && it.hostname.equals(gateway.liteLlm.hostname, ignoreCase = true) }
        val ollamaNode = nodes.find { gateway.ollama.hostname.isNotBlank() && it.hostname.equals(gateway.ollama.hostname, ignoreCase = true) }

        val liteLlmCandidates = if (liteLlmNode != null) {
            SshEngine.candidateHostsForNode(liteLlmNode)
        } else {
            gateway.liteLlm.fallbackHosts
        }
        val ollamaCandidates = if (ollamaNode != null) {
            SshEngine.candidateHostsForNode(ollamaNode)
        } else {
            gateway.ollama.fallbackHosts
        }

        // Probe LiteLLM and Ollama concurrently in parallel instead of sequentially (2x faster)
        val (liteLlmRes, ollamaRes) = coroutineScope {
            val liteDeferred = async(Dispatchers.IO) {
                probeLiteLlmWithFallback(candidates = liteLlmCandidates, node = liteLlmNode, context = context)
            }
            val ollamaDeferred = async(Dispatchers.IO) {
                probeOllamaWithFallback(candidates = ollamaCandidates, node = ollamaNode, context = context)
            }
            liteDeferred.await() to ollamaDeferred.await()
        }

        val (liteLlmOk, liteLlmLatency, liteLlmModels, liteLlmHostUsed) = liteLlmRes
        val (ollamaOk, ollamaLatency, ollamaModels, ollamaHostUsed) = ollamaRes

        AiGatewayStatus(
            liteLlmStatus = when {
                !liteLlmOk -> HealthStatus.UNAVAILABLE
                liteLlmLatency > 1000 -> HealthStatus.DEGRADED
                else -> HealthStatus.HEALTHY
            },
            liteLlmLatencyMs = liteLlmLatency,
            // Set up for a node that is gone: that is a failure, not "not set up"
            liteLlmHost = if (liteLlmHostUsed.isBlank()) gateway.liteLlm.hostname else "$liteLlmHostUsed:$liteLlmPort",
            ollamaStatus = when {
                !ollamaOk -> HealthStatus.UNAVAILABLE
                ollamaLatency > 1000 -> HealthStatus.DEGRADED
                else -> HealthStatus.HEALTHY
            },
            ollamaLatencyMs = ollamaLatency,
            ollamaHost = if (ollamaHostUsed.isBlank()) gateway.ollama.hostname else "$ollamaHostUsed:$ollamaPort",
            models = modelStatuses(monitoredModelIds, liteLlmModels, liteLlmLatency, ollamaModels.orEmpty(), ollamaLatency),
            lastCheckTimestamp = System.currentTimeMillis()
        )
    }

    /** [liteLlmModels] is null when the gateway answered but did not list them. */
    internal fun modelStatuses(
        modelIds: List<String>,
        liteLlmModels: List<String>?,
        liteLlmLatency: Long,
        ollamaModels: List<String>,
        ollamaLatency: Long
    ): List<LlmModelStatus> =
        modelIds.map { modelId ->
            val baseModelName = modelId.substringBefore(":")
            val inLiteLlm = liteLlmModels.orEmpty().any {
                it.contains(modelId, ignoreCase = true) || it.contains(baseModelName, ignoreCase = true)
            }
            val inOllama = ollamaModels.any {
                it.contains(modelId, ignoreCase = true) || it.contains(baseModelName, ignoreCase = true)
            }
            val isAvailable = inLiteLlm || inOllama
            val provider = when {
                inLiteLlm && inOllama -> "LiteLLM & Ollama"
                inLiteLlm -> "LiteLLM"
                inOllama -> "Ollama"
                modelId.contains("gpt") || modelId.contains("claude") -> "LiteLLM"
                else -> "Ollama"
            }
            val latency = when {
                inLiteLlm && liteLlmLatency > 0 -> liteLlmLatency
                inOllama && ollamaLatency > 0 -> ollamaLatency
                else -> -1L
            }
            val status = when {
                !isAvailable -> HealthStatus.UNAVAILABLE
                latency > 1000 -> HealthStatus.DEGRADED
                else -> HealthStatus.HEALTHY
            }

            LlmModelStatus(
                id = modelId,
                name = modelId,
                provider = provider,
                isAvailable = isAvailable,
                latencyMs = latency,
                status = status,
                isUnknown = !isAvailable && liteLlmModels == null
            )
        }

    private data class GatewayProbeResult(
        val ok: Boolean,
        val latencyMs: Long,
        /** Null when it answered without a list of its models. */
        val models: List<String>?,
        val hostUsed: String
    )

    private suspend fun probeLiteLlmWithFallback(
        candidates: List<String>,
        node: FleetNode?,
        context: Context?
    ): GatewayProbeResult = withContext(Dispatchers.IO) {
        val defaultHost = candidates.firstOrNull() ?: com.opsdeck.app.config.AppCatalog.current.aiGateway.liteLlm.fallbackHosts.firstOrNull().orEmpty()
        for (host in candidates) {
            val (ok, latency, models) = probeLiteLlmHttp(host)
            if (ok) {
                return@withContext GatewayProbeResult(true, latency, models, host)
            }
        }
        // Fallback: if LiteLLM is bound to 127.0.0.1 on its host, probe via SSH curl
        if (node != null) {
            val command = "curl -fsS --max-time 3 http://127.0.0.1:$liteLlmPort/v1/models 2>/dev/null || " +
                "curl -fsS --max-time 3 http://localhost:$liteLlmPort/health/liveliness 2>/dev/null"
            askOverSsh(node, command, context)?.let { (output, elapsedMs) ->
                return@withContext GatewayProbeResult(true, elapsedMs, modelIdsOrNull(output), defaultHost)
            }
        }
        GatewayProbeResult(false, -1L, emptyList(), defaultHost)
    }

    private suspend fun probeOllamaWithFallback(
        candidates: List<String>,
        node: FleetNode?,
        context: Context?
    ): GatewayProbeResult = withContext(Dispatchers.IO) {
        val defaultHost = candidates.firstOrNull() ?: com.opsdeck.app.config.AppCatalog.current.aiGateway.ollama.fallbackHosts.firstOrNull().orEmpty()
        for (host in candidates) {
            val (ok, latency, models) = probeOllamaHttp(host)
            if (ok) {
                return@withContext GatewayProbeResult(true, latency, models, host)
            }
        }
        // Fallback: if Ollama is bound to 127.0.0.1 on its host, probe via SSH curl
        if (node != null) {
            val command = "curl -fsS --max-time 3 http://127.0.0.1:$ollamaPort/api/tags 2>/dev/null"
            askOverSsh(node, command, context)?.let { (output, elapsedMs) ->
                return@withContext GatewayProbeResult(true, elapsedMs, parseOllamaModelNamesJson(output), defaultHost)
            }
        }
        GatewayProbeResult(false, -1L, emptyList(), defaultHost)
    }

    /**
     * The output of [command] on [node] and how long it took, or null when it failed. The login comes first and does not
     * count: a new SSH login alone can take longer than a second, and the gateway was then reported as slow.
     */
    private suspend fun askOverSsh(node: FleetNode, command: String, context: Context?): Pair<String, Long>? {
        val login = SshEngine.executeCommandTyped(node = node, command = "echo ok", timeoutMs = 4500L, context = context)
        if (!login.isSuccess) return null
        val startNs = System.nanoTime()
        val answer = SshEngine.executeCommandTyped(node = node, command = command, timeoutMs = 4500L, context = context)
        val output = answer.asText()
        if (!answer.isSuccess || output.isBlank()) return null
        return output to ((System.nanoTime() - startNs) / 1_000_000.0).roundToLong()
    }

    /**
     * Restricts cleartext HTTP AI gateway probes to private RFC1918, Tailscale CGNAT (100.64.0.0/10),
     * loopback, or link-local/ULA IPv6 hosts so model/API traffic never traverses a public IP unencrypted.
     */
    internal fun isPrivateOrTailscaleHost(host: String): Boolean {
        val clean = host.trim().lowercase().removePrefix("[").removeSuffix("]")
        if (clean.isEmpty()) return false
        if (clean == "localhost" || clean == "::1") return true
        // Only an IPv6 address has a colon: a name such as fd.example.com is public
        if (':' in clean) return clean.startsWith("fc") || clean.startsWith("fd") || clean.startsWith("fe80:")
        val parts = clean.split(".")
        if (parts.size != 4) return false
        val octets = parts.map { it.toIntOrNull() ?: return false }
        if (octets.any { it !in 0..255 }) return false
        val (a, b, _, _) = octets
        return when {
            a == 10 -> true                           // 10.0.0.0/8 (RFC1918)
            a == 127 -> true                          // 127.0.0.0/8 (Loopback)
            a == 100 && b in 64..127 -> true          // 100.64.0.0/10 (Tailscale CGNAT)
            a == 172 && b in 16..31 -> true           // 172.16.0.0/12 (RFC1918)
            a == 192 && b == 168 -> true              // 192.168.0.0/16 (RFC1918)
            else -> false
        }
    }

    private suspend fun probeLiteLlmHttp(hostIp: String): Triple<Boolean, Long, List<String>?> = withContext(Dispatchers.IO) {
        if (!isPrivateOrTailscaleHost(hostIp)) {
            SafeLog.w("AiGatewayProbe", "Blocked cleartext HTTP LiteLLM probe to non-private host $hostIp (use Tailscale or SSH tunnel)")
            return@withContext Triple(false, -1L, emptyList())
        }
        val startTime = System.nanoTime()
        withTimeoutOrNull(3500L) {
            try {
                val resp = PrivateHttpProbe.get(hostIp, liteLlmPort, "/v1/models", timeoutMs = 2500)
                val elapsedMs = ((System.nanoTime() - startTime) / 1_000_000.0).roundToLong()
                if (resp.code in 200..399) {
                    Triple(true, elapsedMs, modelIdsOrNull(resp.body))
                } else if (resp.code == 401 || resp.code == 403) {
                    // The gateway answered, it just needs an API key: it is up, model list unknown
                    SafeLog.w("AiGatewayProbe", "LiteLLM auth required (HTTP ${resp.code}) on $hostIp:$liteLlmPort")
                    Triple(true, elapsedMs, null)
                } else {
                    Triple(false, elapsedMs, emptyList())
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                SafeLog.d("AiGatewayProbeEngine", "L306: ${e.javaClass.simpleName}")
                Triple(false, -1L, emptyList())
            }
        } ?: Triple(false, -1L, emptyList())
    }

    private suspend fun probeOllamaHttp(hostIp: String): Triple<Boolean, Long, List<String>> = withContext(Dispatchers.IO) {
        if (!isPrivateOrTailscaleHost(hostIp)) {
            SafeLog.w("AiGatewayProbe", "Blocked cleartext HTTP Ollama probe to non-private host $hostIp (use Tailscale or SSH tunnel)")
            return@withContext Triple(false, -1L, emptyList())
        }
        val startTime = System.nanoTime()
        withTimeoutOrNull(3500L) {
            try {
                val resp = PrivateHttpProbe.get(hostIp, ollamaPort, "/api/tags", timeoutMs = 2500)
                val elapsedMs = ((System.nanoTime() - startTime) / 1_000_000.0).roundToLong()
                if (resp.code in 200..399) {
                    Triple(true, elapsedMs, parseOllamaModelNamesJson(resp.body))
                } else {
                    Triple(false, elapsedMs, emptyList())
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                SafeLog.d("AiGatewayProbeEngine", "L334: ${e.javaClass.simpleName}")
                Triple(false, -1L, emptyList())
            }
        } ?: Triple(false, -1L, emptyList())
    }

    /** The DNS names of [nodes]. A node may have no website under its name. */
    internal fun nodeDomains(nodes: List<FleetNode>): List<String> = nodes.mapNotNull { n ->
        n.cloudflareDns.record.takeIf { it.isNotBlank() && it.contains(".") && !it.all { c -> c.isDigit() || c == '.' } }
            ?: n.publicIp.takeIf { it.isNotBlank() && it.any { c -> c.isLetter() } && it.contains(".") }
    }.distinct()

    /** False when there is no name whose certificate could be checked: neither of a node nor in the settings. */
    internal fun hasDomainsToCheck(nodes: List<FleetNode>): Boolean = targetDomains.isNotEmpty() || nodeDomains(nodes).isNotEmpty()

    /** [known] are the results of the last check. They tell under which names there was a website before. */
    suspend fun fetchSslCertificates(
        customDomains: List<String> = emptyList(),
        known: List<SslCertificateInfo> = emptyList()
    ): List<SslCertificateInfo> = coroutineScope {
        val domainsToInspect = if (customDomains.isEmpty()) targetDomains else (customDomains + targetDomains).distinct()
        val checked = domainsToInspect.map { domain ->
            async(Dispatchers.IO) {
                fetchSingleSslCertificate(domain)
            }
        }.awaitAll()
        markNamesWithoutWebsite(secondTryForLost(checked, known), known)
    }

    /** One failed connection says little about a website that worked at the last check. */
    internal suspend fun secondTryForLost(
        checked: List<SslCertificateInfo>,
        known: List<SslCertificateInfo>,
        waitMs: Long = 5_000L,
        fetch: suspend (String) -> SslCertificateInfo = ::fetchSingleSslCertificate
    ): List<SslCertificateInfo> {
        val worked = known.filter { it.isReachable }.map { it.domain.lowercase() }.toSet()
        if (checked.none { !it.isReachable && it.domain.lowercase() in worked }) return checked
        delay(waitMs)
        return checked.map { if (!it.isReachable && it.domain.lowercase() in worked) fetch(it.domain) else it }
    }

    /** Sets [SslCertificateInfo.maybeNoWebsite]. The domains in the settings are websites because the user said so. */
    internal fun markNamesWithoutWebsite(
        certs: List<SslCertificateInfo>,
        known: List<SslCertificateInfo>,
        websites: List<String> = targetDomains
    ): List<SslCertificateInfo> {
        val seen = (websites + known.filterNot { it.maybeNoWebsite }.map { it.domain }).map { it.trim().lowercase() }.toSet()
        return certs.map { cert ->
            val failed = !cert.isReachable || !cert.isTrustedChain
            cert.copy(maybeNoWebsite = failed && cert.domain.trim().lowercase() !in seen)
        }
    }

    private suspend fun fetchSingleSslCertificate(domain: String): SslCertificateInfo =
        TlsCertificateInspector.inspectDomain(domain)
}
