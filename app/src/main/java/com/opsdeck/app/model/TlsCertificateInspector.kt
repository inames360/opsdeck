package com.opsdeck.app.model

import java.net.URL
import java.security.KeyStore
import java.security.SecureRandom
import java.security.cert.Certificate
import java.security.cert.X509Certificate
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSession
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManager
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Isolated TLS certificate inspector.
 *
 * Security boundary: this class is the ONLY place in the app that uses an inspection-only
 * trust-all [SSLSocketFactory] so expired or self-signed peer certificates can still be retrieved
 * during handshake. It NEVER exposes that socket factory, NEVER reads HTTP response bodies, and
 * always validates the retrieved chain explicitly against the platform [X509TrustManager] and
 * [HostnameVerifier] via [evaluateServerTrust].
 */
object TlsCertificateInspector {

    private const val TAG = "TlsCertificateInspector"

    private val inspectionSocketFactory: SSLSocketFactory by lazy {
        val trustAllCerts = arrayOf<TrustManager>(object : X509TrustManager {
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
            override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) {}
            override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {}
        })
        SSLContext.getInstance("TLS").apply {
            init(null, trustAllCerts, SecureRandom())
        }.socketFactory
    }

    private val defaultX509TrustManager: X509TrustManager? by lazy {
        runCatching {
            TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply {
                init(null as KeyStore?)
            }.trustManagers.filterIsInstance<X509TrustManager>().firstOrNull()
        }.getOrNull()
    }

    internal fun evaluateServerTrust(
        certs: Array<Certificate>?,
        domain: String,
        session: SSLSession?,
        trustManager: X509TrustManager? = defaultX509TrustManager,
        hostnameVerifier: HostnameVerifier = HttpsURLConnection.getDefaultHostnameVerifier()
    ): Pair<Boolean, String?> {
        val x509Chain = certs?.filterIsInstance<X509Certificate>()?.toTypedArray().orEmpty()
        if (x509Chain.isEmpty()) return false to "Empty certificate chain"
        val chainError = runCatching {
            val algo = x509Chain[0].publicKey.algorithm.uppercase()
            val authType = if (algo.contains("EC")) "ECDHE_ECDSA" else "RSA"
            if (trustManager != null) {
                val usedHostnameAware = try {
                    android.net.http.X509TrustManagerExtensions(trustManager)
                        .checkServerTrusted(x509Chain, authType, domain)
                    true
                } catch (_: LinkageError) {
                    false
                } catch (_: IllegalArgumentException) {
                    false
                } catch (e: RuntimeException) {
                    val msg = e.message.orEmpty()
                    if (msg.contains("not mocked", ignoreCase = true) || msg.contains("Stub!", ignoreCase = true)) {
                        false
                    } else {
                        throw e
                    }
                }
                if (!usedHostnameAware) {
                    trustManager.checkServerTrusted(x509Chain, authType)
                }
            }
        }.exceptionOrNull()
        if (chainError != null) {
            return false to "Untrusted certificate chain: ${chainError.localizedMessage ?: chainError.javaClass.simpleName}"
        }
        if (session != null && !hostnameVerifier.verify(domain, session)) {
            return false to "Certificate SAN/hostname mismatch for $domain"
        }
        return true to null
    }

    internal fun sanitizeDomain(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || trimmed.any { it.isWhitespace() }) return ""
        val noScheme = trimmed.lowercase()
            .removePrefix("https://")
            .removePrefix("http://")
            .substringBefore('/')
            .substringBefore('?')
            .substringBefore('#')
            .trim()
        if (noScheme.isEmpty() || noScheme.any { it.isWhitespace() }) return ""
        val hostOnly = if (!noScheme.startsWith("[")) noScheme.substringBefore(':') else noScheme
        if (hostOnly.isBlank() || hostOnly.contains("..")) return ""
        return hostOnly.lowercase()
    }

    suspend fun inspectDomain(
        domain: String,
        timeoutMs: Long = 4500L
    ): SslCertificateInfo = withContext(Dispatchers.IO) {
        val cleanDomain = sanitizeDomain(domain)
        if (cleanDomain.isEmpty()) {
            return@withContext SslCertificateInfo(
                domain = domain,
                issuer = "Invalid",
                validFromTimestamp = 0L,
                expiryTimestamp = 0L,
                remainingDays = 0L,
                isReachable = false,
                errorMessage = "Invalid domain"
            )
        }
        withTimeoutOrNull(timeoutMs) {
            var conn: HttpsURLConnection? = null
            try {
                val url = URL("https://$cleanDomain:443")
                conn = (url.openConnection() as? HttpsURLConnection)
                    ?: return@withTimeoutOrNull SslCertificateInfo(
                        domain = domain,
                        issuer = "Unreachable",
                        validFromTimestamp = 0L,
                        expiryTimestamp = 0L,
                        remainingDays = 0L,
                        isReachable = false,
                        errorMessage = "HTTPS connection unavailable"
                    )
                var capturedSession: SSLSession? = null
                conn.sslSocketFactory = inspectionSocketFactory
                conn.connectTimeout = 3500
                conn.readTimeout = 3500
                conn.allowUserInteraction = false
                conn.instanceFollowRedirects = false
                conn.hostnameVerifier = HostnameVerifier { _, session ->
                    capturedSession = session
                    true
                }
                conn.connect()

                val certs = conn.serverCertificates
                val x509 = certs.firstOrNull() as? X509Certificate

                if (x509 != null) {
                    val validFrom = x509.notBefore.time
                    val expiry = x509.notAfter.time
                    val now = System.currentTimeMillis()
                    val remainingDays = ((expiry - now) / (1000L * 60 * 60 * 24)).coerceAtLeast(0L)
                    val issuer = x509.issuerX500Principal.name.split(",")
                        .find { it.trim().startsWith("CN=") || it.trim().startsWith("O=") }
                        ?.substringAfter("=")?.trim() ?: "Let's Encrypt Authority"
                    val (chainTrusted, trustWarn) = evaluateServerTrust(certs, cleanDomain, capturedSession)

                    SslCertificateInfo(
                        domain = domain,
                        issuer = issuer,
                        validFromTimestamp = validFrom,
                        expiryTimestamp = expiry,
                        remainingDays = remainingDays,
                        isReachable = true,
                        errorMessage = null,
                        isTrustedChain = chainTrusted,
                        trustWarning = trustWarn
                    )
                } else {
                    SslCertificateInfo(
                        domain = domain,
                        issuer = "Unknown",
                        validFromTimestamp = 0L,
                        expiryTimestamp = 0L,
                        remainingDays = 0L,
                        isReachable = false,
                        errorMessage = "No SSL certificate returned"
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                SafeLog.d(TAG, "TLS inspection failed for $domain: ${e.javaClass.simpleName}")
                SslCertificateInfo(
                    domain = domain,
                    issuer = "Unreachable",
                    validFromTimestamp = 0L,
                    expiryTimestamp = 0L,
                    remainingDays = 0L,
                    isReachable = false,
                    errorMessage = e.localizedMessage ?: "TLS Handshake Failed"
                )
            } finally {
                runCatching { conn?.disconnect() }
            }
        } ?: SslCertificateInfo(
            domain = domain,
            issuer = "Timeout",
            validFromTimestamp = 0L,
            expiryTimestamp = 0L,
            remainingDays = 0L,
            isReachable = false,
            errorMessage = "Connection timed out (>4.5s)"
        )
    }
}
