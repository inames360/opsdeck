package com.opsdeck.app.vpn

import android.os.Build
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.net.InetSocketAddress
import java.security.cert.X509Certificate
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import kotlin.math.roundToLong

data class RealitySniProbeResult(
    val domain: String,
    val reachable: Boolean,
    val rttMs: Long,
    val tlsProtocol: String,
    val alpnProtocol: String,
    val certIssuer: String = "",
    val error: String = ""
) {
    val isTls13: Boolean
        get() = tlsProtocol.equals("TLSv1.3", ignoreCase = true)

    val isHttp2: Boolean
        get() = alpnProtocol.equals("h2", ignoreCase = true)

    /** REALITY requires TLS 1.3 and strongly prefers HTTP/2 (ALPN h2) when ALPN is available (API 29+). */
    val isRecommended: Boolean
        get() = reachable && isTls13 && (alpnProtocol.isBlank() || isHttp2)
}

/**
 * Pure Android-native REALITY borrowed-SNI health tester.
 * Probes user-supplied candidate domains on :443 from the phone's active network and verifies TLS 1.3,
 * HTTP/2 ALPN (`h2`), handshake latency, and certificate issuer.
 */
object RealitySniTester {

    suspend fun probeCandidates(
        domains: List<String>,
        timeoutMs: Int = 3_000
    ): List<RealitySniProbeResult> = withContext(Dispatchers.IO) {
        val clean = domains.map { it.trim().lowercase().removePrefix("https://").removePrefix("http://").substringBefore("/") }
            .filter { it.isNotEmpty() && it.contains('.') }
            .distinct()
        val safeTimeoutMs = timeoutMs.coerceIn(500, 10_000)
        val gate = Semaphore(6)
        coroutineScope {
            clean.map { domain ->
                async(Dispatchers.IO) {
                    gate.withPermit {
                        currentCoroutineContext().ensureActive()
                        probeSingle(domain, 443, safeTimeoutMs, currentCoroutineContext().job)
                    }
                }
            }.awaitAll()
        }.sortedWith(
            compareByDescending<RealitySniProbeResult> { it.isRecommended }
                .thenByDescending { it.reachable }
                .thenBy { if (it.rttMs > 0L) it.rttMs else Long.MAX_VALUE }
        )
    }

    fun probeSingle(
        domain: String,
        port: Int = 443,
        timeoutMs: Int = 3_000,
        parentJob: kotlinx.coroutines.Job? = null
    ): RealitySniProbeResult {
        var sslSocket: SSLSocket? = null
        var cancelHandle: kotlinx.coroutines.DisposableHandle? = null
        return try {
            val factory = (SSLSocketFactory.getDefault() as? SSLSocketFactory)
                ?: throw IllegalStateException("Default SSLSocketFactory unavailable")
            val startNs = System.nanoTime()
            val raw = (factory.createSocket() as? SSLSocket)
                ?: throw IllegalStateException("SSLSocket creation unavailable")
            sslSocket = raw
            cancelHandle = parentJob?.invokeOnCompletion { if (it != null) runCatching { raw.close() } }
            raw.soTimeout = timeoutMs
            raw.connect(InetSocketAddress(domain, port), timeoutMs)
            runCatching {
                val params = raw.sslParameters
                params.serverNames = listOf(SNIHostName(domain))
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    params.applicationProtocols = arrayOf("h2", "http/1.1")
                }
                raw.sslParameters = params
            }
            raw.startHandshake()
            val rttMs = ((System.nanoTime() - startNs) / 1_000_000.0).roundToLong().coerceAtLeast(1L)
            val tlsProto = raw.session?.protocol.orEmpty()
            val alpn = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                runCatching { raw.applicationProtocol.orEmpty() }.getOrDefault("")
            } else {
                ""
            }
            val issuer = runCatching {
                val cert = raw.session?.peerCertificates?.firstOrNull() as? X509Certificate
                cert?.issuerX500Principal?.name
                    ?.split(",")
                    ?.firstOrNull { it.trim().startsWith("O=", ignoreCase = true) || it.trim().startsWith("CN=", ignoreCase = true) }
                    ?.substringAfter("=")
                    ?.trim()
                    .orEmpty()
            }.getOrDefault("")

            RealitySniProbeResult(
                domain = domain,
                reachable = true,
                rttMs = rttMs,
                tlsProtocol = tlsProto,
                alpnProtocol = alpn,
                certIssuer = issuer
            )
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            RealitySniProbeResult(
                domain = domain,
                reachable = false,
                rttMs = -1L,
                tlsProtocol = "",
                alpnProtocol = "",
                error = t.message?.take(70) ?: t.javaClass.simpleName
            )
        } finally {
            cancelHandle?.dispose()
            runCatching { sslSocket?.close() }
        }
    }
}
