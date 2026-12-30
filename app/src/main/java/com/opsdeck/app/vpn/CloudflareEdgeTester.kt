package com.opsdeck.app.vpn

import com.opsdeck.app.model.SafeLog
import com.opsdeck.app.model.SshStreamExecutor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.net.InetSocketAddress
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import kotlin.math.roundToLong
import kotlin.random.Random

data class CloudflareEdgeResult(
    val ip: String,
    val port: Int,
    val rttMs: Long,
    val tlsProtocol: String = "",
    val reachable: Boolean
)

/**
 * Probes candidate Cloudflare Anycast edge IPs over real TCP + TLS handshakes from the phone's
 * current network so CDN-backed profiles (`*.example.com`) can dial the fastest clean edge IP/port.
 */
object CloudflareEdgeTester {

    val CLOUDFLARE_HTTPS_PORTS: List<Int> = listOf(443, 2053, 2083, 2087, 2096, 8443)

    // Proven high-hit-rate Cloudflare CDN Anycast prefixes (avoids Spectrum/Warp/reset-prone ranges like 172.65/104.22)
    private val CF_SUBNET_PREFIXES: List<String> = listOf(
        "104.16", "104.17", "104.18", "104.19", "104.21",
        "172.67",
        "162.159.135", "162.159.136", "162.159.137", "162.159.138",
        "104.24.0", "104.25.0", "104.26.0", "104.27.0"
    )

    fun sampleCandidateIps(count: Int = 18, rng: Random = Random.Default): List<String> {
        val target = count.coerceIn(4, 32)
        val out = LinkedHashSet<String>()
        val shuffled = CF_SUBNET_PREFIXES.shuffled(rng)
        var idx = 0
        while (out.size < target) {
            val prefix = shuffled[idx % shuffled.size]
            val dotCount = prefix.count { it == '.' }
            val candidate = if (dotCount == 2) {
                // /24 prefix (e.g. 162.159.135)
                "$prefix.${rng.nextInt(2, 250)}"
            } else {
                // /16 prefix (e.g. 104.16, 172.67)
                "$prefix.${rng.nextInt(1, 250)}.${rng.nextInt(2, 250)}"
            }
            out.add(candidate)
            idx++
        }
        return out.toList()
    }

    suspend fun probeEdgeIps(
        port: Int = 443,
        sniHost: String = "speed.cloudflare.com",
        extraCandidates: List<String> = emptyList(),
        sampleCount: Int = 18,
        timeoutMs: Int = 2_500
    ): List<CloudflareEdgeResult> = withContext(Dispatchers.IO) {
        val safePort = if (port in 1..65535) port else 443
        val safeTimeoutMs = timeoutMs.coerceIn(500, 10_000)
        val cleanSni = sniHost.trim().ifEmpty { "speed.cloudflare.com" }
        val candidates = (extraCandidates.map { it.trim() }.filter { it.isNotEmpty() } + sampleCandidateIps(sampleCount)).distinct()
        val gate = Semaphore(8)
        val results = coroutineScope {
            candidates.map { ip ->
                async(Dispatchers.IO) {
                    gate.withPermit {
                        currentCoroutineContext().ensureActive()
                        probeSingleEdge(ip, safePort, cleanSni, safeTimeoutMs)
                    }
                }
            }.awaitAll()
        }.sortedWith(
            compareByDescending<CloudflareEdgeResult> { it.reachable }
                .thenBy { if (it.rttMs > 0L) it.rttMs else Long.MAX_VALUE }
        )

        val reachableCount = results.count { it.reachable }
        val best = results.firstOrNull { it.reachable }
        if (best != null) {
            SafeLog.i("CfEdgeTester", "Edge scan port=$safePort: $reachableCount/${results.size} reachable (best ${best.ip} in ${best.rttMs}ms)")
        } else {
            SafeLog.w("CfEdgeTester", "Edge scan port=$safePort: 0/${results.size} reachable (network/port may be blocked)")
        }
        results
    }

    internal suspend fun probeSingleEdge(
        ip: String,
        port: Int,
        sniHost: String,
        timeoutMs: Int
    ): CloudflareEdgeResult {
        var sslSocket: SSLSocket? = null
        return try {
            val factory = (SSLSocketFactory.getDefault() as? SSLSocketFactory)
                ?: return CloudflareEdgeResult(ip = ip, port = port, rttMs = -1L, reachable = false)
            val startNs = System.nanoTime()
            val raw = (factory.createSocket() as? SSLSocket)
                ?: return CloudflareEdgeResult(ip = ip, port = port, rttMs = -1L, reachable = false)
            sslSocket = raw
            // Closing the socket is the only thing that ends a connect or handshake which waits for an answer
            SshStreamExecutor.runWithCancelCleanup(onCancel = { raw.close() }) {
                raw.soTimeout = timeoutMs
                raw.connect(InetSocketAddress(ip, port), timeoutMs)
                runCatching {
                    val params = raw.sslParameters
                    if (sniHost.isNotBlank() && !isIpLiteral(sniHost)) {
                        params.serverNames = listOf(SNIHostName(sniHost))
                    }
                    raw.sslParameters = params
                }
                raw.startHandshake()
            }
            val rttMs = ((System.nanoTime() - startNs) / 1_000_000.0).roundToLong().coerceAtLeast(1L)
            val proto = raw.session?.protocol.orEmpty()
            CloudflareEdgeResult(ip = ip, port = port, rttMs = rttMs, tlsProtocol = proto, reachable = true)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            com.opsdeck.app.model.SafeLog.d("CloudflareEdgeTester", "L131: ${e.javaClass.simpleName}")
            CloudflareEdgeResult(ip = ip, port = port, rttMs = -1L, reachable = false)
        } finally {
            runCatching { sslSocket?.close() }
        }
    }

    private fun isIpLiteral(host: String): Boolean {
        if (host.contains(":")) return true
        val parts = host.split('.')
        return parts.size == 4 && parts.all { it.toIntOrNull() in 0..255 }
    }
}
