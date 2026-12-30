package com.opsdeck.app.model

import com.google.gson.JsonParser
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asContextElement
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.Credentials
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URI
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Shared HTTP/2-capable transport backed by a single pooled [OkHttpClient].
 *
 * All callers share the same connection pool and dispatcher via [OkHttpClient.newBuilder],
 * unifying timeouts, fixed-length byte streaming, header handling, ETag extraction, and
 * structured JSON error parsing across OCI, GCP, Cloudflare, and Tailscale API clients.
 */
object HttpTransport {
    const val DEFAULT_CONNECT_TIMEOUT_MS = 10_000
    const val DEFAULT_READ_TIMEOUT_MS = 15_000

    internal const val LOCAL_VPN_HTTP_PROXY_PORT = 10809

    private val sharedClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            // executeSuspend() uses enqueue(), which the default dispatcher caps at 5 per host; parallel Cloudflare
            // upserts would queue and burn their own timeouts. Blocking execute() was never subject to this cap.
            .dispatcher(Dispatcher().apply { maxRequests = 64; maxRequestsPerHost = 16 })
            .connectionPool(ConnectionPool(5, 5, TimeUnit.MINUTES))
            .connectTimeout(DEFAULT_CONNECT_TIMEOUT_MS.toLong(), TimeUnit.MILLISECONDS)
            .readTimeout(DEFAULT_READ_TIMEOUT_MS.toLong(), TimeUnit.MILLISECONDS)
            .writeTimeout(DEFAULT_READ_TIMEOUT_MS.toLong(), TimeUnit.MILLISECONDS)
            .retryOnConnectionFailure(false)
            .build()
    }

    private data class ClientCacheKey(
        val useProxy: Boolean,
        val proxyPort: Int,
        val proxyUser: String,
        val proxyPass: String,
        val connectTimeoutMs: Int,
        val readTimeoutMs: Int
    )

    private val clientCache = ConcurrentHashMap<ClientCacheKey, OkHttpClient>()

    private fun resolveClient(
        useProxy: Boolean,
        proxyPort: Int,
        proxyUser: String,
        proxyPass: String,
        connectTimeoutMs: Int,
        readTimeoutMs: Int
    ): OkHttpClient {
        if (!useProxy && connectTimeoutMs == DEFAULT_CONNECT_TIMEOUT_MS && readTimeoutMs == DEFAULT_READ_TIMEOUT_MS) {
            return sharedClient
        }
        val key = ClientCacheKey(useProxy, proxyPort, proxyUser, proxyPass, connectTimeoutMs, readTimeoutMs)
        clientCache[key]?.let { return it }
        val built = sharedClient.newBuilder().apply {
            if (useProxy) {
                proxy(Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", proxyPort)))
                if (proxyUser.isNotBlank() && proxyPass.isNotBlank()) {
                    proxyAuthenticator { _, response ->
                        if (response.request.header("Proxy-Authorization") != null) {
                            null
                        } else {
                            response.request.newBuilder()
                                .header("Proxy-Authorization", Credentials.basic(proxyUser, proxyPass))
                                .build()
                        }
                    }
                }
            }
            if (connectTimeoutMs != DEFAULT_CONNECT_TIMEOUT_MS || readTimeoutMs != DEFAULT_READ_TIMEOUT_MS) {
                connectTimeout(connectTimeoutMs.toLong(), TimeUnit.MILLISECONDS)
                readTimeout(readTimeoutMs.toLong(), TimeUnit.MILLISECONDS)
                writeTimeout(readTimeoutMs.toLong(), TimeUnit.MILLISECONDS)
            }
        }.build()
        if (clientCache.size > 16) clientCache.clear()
        return clientCache.putIfAbsent(key, built) ?: built
    }

    /**
     * Returns true when the app's own Xray VPN is connected and [url] targets a public external host
     * (so GFW-blocked APIs like googleapis.com, raw.githubusercontent.com, api.tailscale.com, and
     * api.cloudflare.com tunnel cleanly through the local loopback HTTP proxy even though the app bypasses Android TUN).
     */
    internal fun shouldRouteThroughLocalVpnProxy(url: String, vpnConnected: Boolean): Boolean {
        if (!vpnConnected) return false
        val host = runCatching { URI(url).host?.lowercase()?.trim()?.removePrefix("[")?.removeSuffix("]") }.getOrNull().orEmpty()
        if (host.isEmpty()) return false
        return isPublicHost(host)
    }

    /** False for this phone, the home network, link-local and Tailscale addresses. Names count as public. */
    internal fun isPublicHost(host: String): Boolean {
        if (host == "localhost" || host == "::1" || host.startsWith("127.")) return false
        if (host.startsWith("fe80:") || host.startsWith("fc") && host.contains(":") || host.startsWith("fd") && host.contains(":")) return false
        if (host.startsWith("10.") || host.startsWith("192.168.") || host.startsWith("169.254.")) return false
        if (host.startsWith("100.")) {
            val second = host.split(".").getOrNull(1)?.toIntOrNull()
            if (second != null && second in 64..127) return false
        }
        if (host.startsWith("172.")) {
            val second = host.split(".").getOrNull(1)?.toIntOrNull()
            if (second != null && second in 16..31) return false
        }
        return true
    }

    data class HttpResponse(
        val code: Int,
        val body: String,
        val etag: String = "",
        /** True when the body was cut at the caller's size limit (more bytes were available). */
        val truncated: Boolean = false
    ) {
        val isSuccessful: Boolean get() = code in 200..299
    }

    /** GET/HEAD/OPTIONS: safe to re-send because the server state cannot change. */
    internal fun isIdempotentMethod(method: String): Boolean =
        method.trim().uppercase() in IDEMPOTENT_METHODS

    private val IDEMPOTENT_METHODS = setOf("GET", "HEAD", "OPTIONS")

    /**
     * True when [error] proves the request never left the device: the TCP connect to the local proxy
     * failed / timed out, or the proxy refused the CONNECT tunnel (502/407/auth). Read timeouts,
     * resets after write, and call-timeouts are NOT connect-phase: the request may already be applied.
     */
    internal fun isConnectPhaseFailure(error: Throwable): Boolean {
        var cur: Throwable? = error
        var depth = 0
        while (cur != null && depth < 5) {
            val msg = cur.message.orEmpty().lowercase()
            when (cur) {
                is java.net.ConnectException, is java.net.NoRouteToHostException -> return true
                is java.net.SocketTimeoutException -> if (msg.contains("connect timed out")) return true
            }
            if (cur is IOException && (
                    msg.contains("failed to connect") ||
                        msg.contains("unexpected response code for connect") ||
                        msg.contains("failed to authenticate with proxy") ||
                        msg.contains("too many tunnel connections attempted")
                    )
            ) {
                return true
            }
            val next = cur.cause
            if (next === cur) break
            cur = next
            depth++
        }
        return false
    }

    /**
     * Decides whether a failed VPN-proxy attempt may be re-sent directly (bypassing the VPN).
     * Never re-sends POST/PUT/PATCH/DELETE unless the failure happened before the request was sent.
     */
    internal fun shouldFallbackDirect(method: String, error: Throwable, allowDirectFallback: Boolean = true): Boolean {
        if (!allowDirectFallback) return false
        if (error is kotlinx.coroutines.CancellationException) return false
        if (error !is IOException) return false
        if (error.message.orEmpty().equals("canceled", ignoreCase = true)) return false
        return isConnectPhaseFailure(error) || isIdempotentMethod(method)
    }

    /** Responses up to this size get a hard overall call timeout; bigger downloads only get per-read timeouts. */
    private const val BOUNDED_CALL_MAX_BYTES = 1 shl 20
    /** Safety ceiling for callers that omit maxResponseBytes (API JSON calls) to prevent OOM on runaway bodies. */
    private const val DEFAULT_MAX_RESPONSE_BYTES = 4 * 1024 * 1024
    /** Hard upper ceiling for any single in-memory HTTP response body (16 MiB). */
    internal const val MAX_ALLOWED_RESPONSE_BYTES = 16 * 1024 * 1024

    internal fun isValidHttpUrl(url: String): Boolean {
        val trimmed = url.trim()
        if (trimmed.isEmpty() || trimmed.any { it.isWhitespace() }) return false
        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return false
        val scheme = uri.scheme?.lowercase() ?: return false
        return (scheme == "http" || scheme == "https") && !uri.host.isNullOrBlank()
    }

    /** Hard overall bound for one call (connect + write + read + slack), so a slow-drip server can't hang forever. */
    internal fun callTimeoutMsFor(connectTimeoutMs: Int, readTimeoutMs: Int): Long =
        (connectTimeoutMs.toLong() + readTimeoutMs.toLong() * 3L).coerceIn(5_000L, 120_000L)

    private val withoutVpn = ThreadLocal<Boolean>()

    /**
     * Every request in [block] goes out directly, not through the VPN. For work on the server the VPN runs through:
     * its connection ends halfway, and a request that is lost then may or may not have been carried out.
     */
    suspend fun <T> withoutVpnProxy(block: suspend CoroutineScope.() -> T): T = withContext(withoutVpn.asContextElement(true), block)

    private class PreparedCall(
        val request: Request,
        val client: OkHttpClient,
        val useVpnProxy: Boolean,
        val connectTimeoutMs: Int,
        val readTimeoutMs: Int,
        val boundedResponse: Boolean
    ) {
        fun newCall(c: OkHttpClient): Call = c.newCall(request).also {
            // Hard overall bound only for API-sized responses; large downloads (ad-block lists, subscriptions)
            // rely on the per-read timeout so a slow but progressing link isn't cut off.
            if (boundedResponse) {
                it.timeout().timeout(callTimeoutMsFor(connectTimeoutMs, readTimeoutMs), TimeUnit.MILLISECONDS)
            }
        }

        fun directClient(): OkHttpClient = resolveClient(
            useProxy = false,
            proxyPort = 0,
            proxyUser = "",
            proxyPass = "",
            connectTimeoutMs = connectTimeoutMs,
            readTimeoutMs = readTimeoutMs
        )
    }

    /**
     * True only when Xray-core is running a remote-proxy tunnel that binds the local loopback
     * `http-in` proxy. `Block Ad Only` mode runs TUN-only direct routing with no `http-in` inbound.
     */
    internal fun isProxyTunnelConnected(snapshot: com.opsdeck.app.vpn.VpnRuntimeSnapshot): Boolean =
        snapshot.state == com.opsdeck.app.vpn.VpnConnectionState.CONNECTED &&
            snapshot.activeProfileId != com.opsdeck.app.vpn.OpsDeckVpnService.PROFILE_ID_ADBLOCK_ONLY

    private fun prepare(
        method: String,
        url: String,
        headers: Map<String, String>,
        body: ByteArray?,
        contentType: String?,
        connectTimeoutMs: Int,
        readTimeoutMs: Int,
        maxResponseBytes: Int
    ): PreparedCall {
        val cleanUrl = url.trim()
        require(isValidHttpUrl(cleanUrl)) { "Invalid HTTP(S) URL" }
        val vpnConnected = runCatching {
            isProxyTunnelConnected(com.opsdeck.app.vpn.OpsDeckVpnService.state.value)
        }.getOrDefault(false)
        val useVpnProxy = withoutVpn.get() != true && shouldRouteThroughLocalVpnProxy(cleanUrl, vpnConnected)
        val proxyEndpoint = if (useVpnProxy) {
            runCatching { com.opsdeck.app.vpn.OpsDeckVpnService.activeLocalHttpProxy }
                .getOrDefault(com.opsdeck.app.vpn.OpsDeckVpnService.LocalHttpProxyEndpoint(LOCAL_VPN_HTTP_PROXY_PORT))
        } else {
            com.opsdeck.app.vpn.OpsDeckVpnService.LocalHttpProxyEndpoint(LOCAL_VPN_HTTP_PROXY_PORT)
        }
        val client = resolveClient(
            useProxy = useVpnProxy,
            proxyPort = proxyEndpoint.port,
            proxyUser = proxyEndpoint.username,
            proxyPass = proxyEndpoint.password,
            connectTimeoutMs = connectTimeoutMs,
            readTimeoutMs = readTimeoutMs
        )

        val reqBuilder = Request.Builder().url(cleanUrl)
        headers.forEach { (k, v) ->
            if (k.isNotBlank() && v.isNotBlank() &&
                !k.equals("host", ignoreCase = true) &&
                !k.equals("content-length", ignoreCase = true)
            ) {
                reqBuilder.header(k, v)
            }
        }

        val upperMethod = method.uppercase()
        val requestBody = when {
            body != null -> body.toRequestBody(contentType?.toMediaTypeOrNull())
            upperMethod == "POST" || upperMethod == "PUT" || upperMethod == "PATCH" ->
                ByteArray(0).toRequestBody(contentType?.toMediaTypeOrNull())
            else -> null
        }
        if (requestBody == null && !contentType.isNullOrBlank()) {
            reqBuilder.header("Content-Type", contentType)
        }
        reqBuilder.method(upperMethod, requestBody)
        return PreparedCall(
            reqBuilder.build(), client, useVpnProxy, connectTimeoutMs, readTimeoutMs,
            // Default (unspecified) size = an API call; only explicitly large download caps opt out
            boundedResponse = maxResponseBytes == Int.MAX_VALUE || maxResponseBytes <= BOUNDED_CALL_MAX_BYTES
        )
    }

    /**
     * Blocking request. When routed via the local VPN proxy, a failure is retried directly only if
     * [shouldFallbackDirect] allows it (connect-phase failure, or idempotent method). Prefer
     * [executeSuspend] from coroutines so cancellation aborts the in-flight call.
     */
    fun execute(
        method: String,
        url: String,
        headers: Map<String, String> = emptyMap(),
        body: ByteArray? = null,
        contentType: String? = null,
        connectTimeoutMs: Int = DEFAULT_CONNECT_TIMEOUT_MS,
        readTimeoutMs: Int = DEFAULT_READ_TIMEOUT_MS,
        maxResponseBytes: Int = Int.MAX_VALUE,
        allowDirectFallback: Boolean = true
    ): HttpResponse {
        val prepared = prepare(method, url, headers, body, contentType, connectTimeoutMs, readTimeoutMs, maxResponseBytes)
        val callResp = try {
            prepared.newCall(prepared.client).execute()
        } catch (proxyErr: IOException) {
            if (!prepared.useVpnProxy || !shouldFallbackDirect(method, proxyErr, allowDirectFallback)) throw proxyErr
            SafeLog.w("HttpTransport", "Local VPN proxy failed for ${prepared.request.url.host} (${proxyErr.message}); falling back to direct")
            prepared.newCall(prepared.directClient()).execute()
        }
        return readResponse(callResp, maxResponseBytes)
    }

    /**
     * Coroutine-friendly variant of [execute]: the OkHttp call is cancelled when the calling coroutine
     * is cancelled (e.g. by `withTimeoutOrNull`), so no orphaned request keeps running in the background.
     */
    suspend fun executeSuspend(
        method: String,
        url: String,
        headers: Map<String, String> = emptyMap(),
        body: ByteArray? = null,
        contentType: String? = null,
        connectTimeoutMs: Int = DEFAULT_CONNECT_TIMEOUT_MS,
        readTimeoutMs: Int = DEFAULT_READ_TIMEOUT_MS,
        maxResponseBytes: Int = Int.MAX_VALUE,
        allowDirectFallback: Boolean = true
    ): HttpResponse {
        val prepared = prepare(method, url, headers, body, contentType, connectTimeoutMs, readTimeoutMs, maxResponseBytes)
        val callResp = try {
            prepared.newCall(prepared.client).await()
        } catch (proxyErr: IOException) {
            if (!prepared.useVpnProxy || !shouldFallbackDirect(method, proxyErr, allowDirectFallback)) throw proxyErr
            SafeLog.w("HttpTransport", "Local VPN proxy failed for ${prepared.request.url.host} (${proxyErr.message}); falling back to direct")
            prepared.newCall(prepared.directClient()).await()
        }
        return try {
            withContext(Dispatchers.IO) { readResponse(callResp, maxResponseBytes) }
        } catch (e: kotlinx.coroutines.CancellationException) {
            runCatching { callResp.close() }
            throw e
        }
    }

    private suspend fun Call.await(): Response = suspendCancellableCoroutine { cont ->
        cont.invokeOnCancellation { runCatching { cancel() } }
        enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (cont.isActive) cont.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                // The onCancellation handler closes a response that arrives just as the caller is cancelled
                cont.resume(response) { _, _, _ -> response.close() }
            }
        })
    }

    private fun readResponse(callResp: Response, maxResponseBytes: Int): HttpResponse {
        val effectiveLimit = if (maxResponseBytes == Int.MAX_VALUE) {
            DEFAULT_MAX_RESPONSE_BYTES
        } else {
            maxResponseBytes.coerceIn(1, MAX_ALLOWED_RESPONSE_BYTES)
        }
        callResp.use { resp ->
            var truncated = false
            val respBody = resp.body?.byteStream()?.use { input ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(8192)
                var total = 0
                while (total < effectiveLimit) {
                    val toRead = minOf(buf.size, effectiveLimit - total)
                    val n = input.read(buf, 0, toRead)
                    if (n <= 0) break
                    out.write(buf, 0, n)
                    total += n
                }
                if (total >= effectiveLimit) truncated = input.read() != -1
                out.toString("UTF-8")
            }.orEmpty()
            val etag = resp.header("ETag")?.trim().orEmpty()
            return HttpResponse(code = resp.code, body = respBody, etag = etag, truncated = truncated)
        }
    }

    fun encodePathSegment(segment: String): String =
        URLEncoder.encode(segment, "UTF-8").replace("+", "%20")

    internal fun com.google.gson.JsonObject.safeString(key: String): String =
        get(key)?.takeIf { it.isJsonPrimitive }?.asString?.trim().orEmpty()

    internal fun com.google.gson.JsonObject.safeLong(key: String): Long? =
        get(key)?.takeIf { it.isJsonPrimitive }?.let { runCatching { it.asLong }.getOrNull() }

    fun extractJsonError(body: String, maxLen: Int = 220): String {
        if (body.isBlank()) return "Empty response"
        return try {
            val elem = JsonParser.parseString(body)
            if (elem.isJsonObject) {
                val obj = elem.asJsonObject
                val direct = obj.safeString("message").takeIf { it.isNotBlank() }
                    ?: obj.safeString("error_description").takeIf { it.isNotBlank() }
                if (direct != null) return direct.take(maxLen)
                val nestedErr = obj.get("error")
                if (nestedErr != null && !nestedErr.isJsonNull) {
                    if (nestedErr.isJsonPrimitive) {
                        val s = nestedErr.asString
                        if (s.isNotBlank()) return s.take(maxLen)
                    } else if (nestedErr.isJsonObject) {
                        val msg = nestedErr.asJsonObject.safeString("message")
                        if (msg.isNotBlank()) return msg.take(maxLen)
                    }
                }
            }
            body.take(maxLen)
        } catch (e: Exception) {
            SafeLog.d("HttpTransport", "L406: ${e.javaClass.simpleName}")
            body.take(maxLen)
        }
    }

    data class SpeedProbeResult(
        val kbps: Long,
        val bytesRead: Long,
        val elapsedMs: Long
    ) {
        fun formatSpeed(): String = when {
            kbps >= 1024L -> String.format(java.util.Locale.US, "%.2f MB/s", kbps / 1024.0)
            else -> "$kbps KB/s"
        }
    }

    /**
     * Streams up to [maxBytes] (default 1 MB) from [url] through the active local Xray VPN loopback
     * proxy (when connected) to detect ISP/GFW bandwidth throttling that RTT ping misses.
     */
    suspend fun probeDownloadSpeedKbps(
        url: String = "https://speed.cloudflare.com/__down?bytes=1000000",
        maxBytes: Int = 1_000_000,
        timeoutMs: Int = 15_000
    ): Result<SpeedProbeResult> = withContext(Dispatchers.IO) {
        try {
            val startNs = System.nanoTime()
            val resp = execute(
                method = "GET",
                url = url,
                headers = mapOf("User-Agent" to "OpsDeck-SpeedProbe/1.0"),
                connectTimeoutMs = 8_000,
                readTimeoutMs = timeoutMs,
                maxResponseBytes = maxBytes
            )
            if (!resp.isSuccessful) {
                return@withContext Result.failure(IllegalStateException("HTTP ${resp.code}"))
            }
            val elapsedMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)
            val bytes = resp.body.toByteArray(Charsets.ISO_8859_1).size.toLong()
            val kbps = ((bytes * 1000L) / elapsedMs) / 1024L
            Result.success(SpeedProbeResult(kbps = kbps, bytesRead = bytes, elapsedMs = elapsedMs))
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
}
