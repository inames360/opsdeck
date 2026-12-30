package com.opsdeck.app.model

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.opsdeck.app.ui.components.TracerouteHop
import com.google.gson.JsonParser
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

object RealNetworkProbeEngine {

    /**
     * Parses the GeoIP lookup payload (city, ISP) using [JsonParser].
     * Preserves `"Unknown City"` and `"Unknown ISP"` fallbacks on missing fields or malformed JSON.
     */
    internal fun parseLocalIpInfoJson(rawJson: String?): Pair<String, String> {
        if (rawJson.isNullOrBlank()) return Pair("Unknown City", "Unknown ISP")
        return try {
            val root = JsonParser.parseString(rawJson)
            if (!root.isJsonObject) return Pair("Unknown City", "Unknown ISP")
            val obj = root.asJsonObject
            val cityEl = obj.get("city")
            val connObj = obj.get("connection")?.takeIf { it.isJsonObject }?.asJsonObject
            val ispEl = obj.get("isp") ?: connObj?.get("isp")
            val city = if (cityEl != null && cityEl.isJsonPrimitive) cityEl.asString.trim().ifEmpty { "Unknown City" } else "Unknown City"
            val isp = if (ispEl != null && ispEl.isJsonPrimitive) ispEl.asString.trim().ifEmpty { "Unknown ISP" } else "Unknown ISP"
            Pair(city, isp)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            SafeLog.d("RealNetworkProbeEngine", "L46: ${e.javaClass.simpleName}")
            Pair("Unknown City", "Unknown ISP")
        }
    }

    private val IPV4_REGEX = Regex("""\d{1,3}\.\d{1,3}\.\d{1,3}\.\d{1,3}""")
    private val MAC_SPLIT_REGEX = Regex("[:\\-\\s]+")
    private val ICMP_TIME_REGEX = Regex("""time[=<]([\d.]+)\s*ms""", RegexOption.IGNORE_CASE)

    /**
     * Returns true ONLY for loopback (`127.0.0.0/8`, `localhost`, `::1`) or RFC1918 local LAN
     * (`192.168.0.0/16`, `10.0.0.0/8`, `172.16.0.0/12`).
     * Explicitly excludes Tailscale CGNAT (`100.64.0.0/10`, e.g. `100.x.y.z`), which is a WAN WireGuard overlay.
     */
    internal fun isLocalOrPrivateLanIp(host: String): Boolean {
        val clean = host.trim().lowercase()
        if (clean.isEmpty()) return false
        if (clean == "localhost" || clean == "::1" || clean.startsWith("127.")) return true
        if (clean.startsWith("192.168.") || clean.startsWith("10.")) return true
        if (clean.startsWith("172.")) {
            val secondOctet = clean.removePrefix("172.").substringBefore('.').toIntOrNull()
            if (secondOctet != null && secondOctet in 16..31) return true
        }
        return false
    }

    /**
     * Returns true when [host] belongs to the Tailscale / CGNAT range (`100.64.0.0/10`, including `100.x.y.z`).
     */
    internal fun isTailscaleCgnatIp(host: String): Boolean {
        val clean = host.trim()
        if (!clean.startsWith("100.")) return false
        val parts = clean.split('.')
        if (parts.size != 4) return false
        val secondOctet = parts[1].toIntOrNull() ?: return false
        return secondOctet in 64..127
    }

    /**
     * Computes the minimum physically realistic RTT (in milliseconds) for a [node] and route.
     *
     * Generic floors (no region tables):
     * - Same LAN (`127.x`, `192.168.x`, `10.x`, `172.16-31.x`): >= 1 ms
     * - Any remote host over the public internet: >= [MIN_REMOTE_RTT_MS]
     * - Over the Tailscale overlay (100.64.0.0/10): >= [MIN_TAILSCALE_RTT_MS]
     *
     * Any measurement below this floor (such as 2–5 ms to a remote VPS or over 100.x.y.z)
     * indicates local Android VPN/TUN userspace socket termination (`tun0` netstack SYN-ACK spoofing) rather than
     * true end-to-end physical network RTT.
     */
    fun minRealisticRttMs(node: FleetNode, routeType: String = "", resolvedIp: String = ""): Long {
        val checkIp = resolvedIp.trim().ifEmpty {
            if (routeType.contains("Tailscale", ignoreCase = true)) {
                node.tailscaleIp.ifBlank { node.publicIp }
            } else {
                node.knownPublicIp.ifBlank { node.publicIp }.ifBlank { node.tailscaleIp }
            }
        }
        if (isLocalOrPrivateLanIp(checkIp)) return 1L

        val isTailscale = routeType.contains("Tailscale", ignoreCase = true) || isTailscaleCgnatIp(checkIp)
        return if (isTailscale) MIN_TAILSCALE_RTT_MS else MIN_REMOTE_RTT_MS
    }

    /** Lowest believable RTT to a remote (non-LAN) host; anything faster is local TUN/VPN termination. */
    const val MIN_REMOTE_RTT_MS = 6L

    /** Lowest believable RTT over the Tailscale overlay (WireGuard encapsulation adds latency). */
    const val MIN_TAILSCALE_RTT_MS = 8L

    /**
     * Determines benchmark payload size based on active transport:
     * 100 MB on Wi-Fi / Ethernet, 20 MB on Mobile Cellular data.
     */
    fun defaultBenchmarkBytes(context: Context): Long {
        return try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            val net = cm?.activeNetwork
            val caps = if (net != null) cm.getNetworkCapabilities(net) else null
            when {
                caps == null -> BenchmarkProtocol.CELLULAR_DEFAULT_BYTES
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> BenchmarkProtocol.WIFI_DEFAULT_BYTES
                else -> BenchmarkProtocol.CELLULAR_DEFAULT_BYTES
            }
        } catch (e: Exception) {
            SafeLog.d("RealNetworkProbeEngine", "L134: ${e.javaClass.simpleName}")
            BenchmarkProtocol.CELLULAR_DEFAULT_BYTES
        }
    }

    /**
     * Validates whether a measured ping (ms) is physically realistic for the node's region and route.
     * Flags physically impossible values (e.g. < 1ms, or 2–5 ms to a remote VPS
     * caused by local Tailscale/VPN TUN SYN-ACK interception).
     */
    fun validatePingSanity(
        node: FleetNode,
        pingMs: Long,
        routeType: String,
        resolvedIp: String = ""
    ): Boolean {
        if (pingMs < 1L || pingMs > 10_000L) return false
        val minExpected = minRealisticRttMs(node, routeType, resolvedIp)
        return pingMs >= minExpected
    }

    /**
     * Probes TCP handshake respecting the active routingMode ("dual", "public", "tailscale")
     * and candidate ports (the node's SSH port plus common fallbacks).
     *
     * Implements Phase 7 & 8 Defensive Validation and Structured Forensic Logging:
     * - Emits PING_START, PING_ROUTE, PING_DNS, PING_CONNECT, PING_SUCCESS, PING_FAILURE, PING_RESULT
     * - If a TCP connect completes in an impossibly low time (e.g. 2ms–5ms over Tailscale 100.x.y.z or VPN TUN),
     *   flags the measurement with PING_SUSPICIOUS and triggers a wire-level re-test (ICMP + remote SSH/protocol
     *   banner read) and falls back to Public IP verification if Tailscale TUN continues spoofing local SYN-ACKs.
     */
    suspend fun probeBestRoute(
        node: FleetNode,
        timeoutMs: Int = 3000
    ): Triple<Boolean, Long, String> = withContext(Dispatchers.IO) {
        if (SshEngine.pool.sessions.isHostInBackoff(node)) {
            safeLogD(
                "SbDiagnostics",
                "[PING_FAILURE] host=${node.hostname} route=BACKOFF ip=none rtt=-1ms reason=ssh_anti_lockout_backoff"
            )
            safeLogD(
                "SbDiagnostics",
                "[PING_RESULT] host=${node.hostname} route=PAUSED ip=none rtt=-1ms status=PAUSED ⏸ (SSH anti-lockout backoff)"
            )
            return@withContext Triple(false, -1L, "PAUSED ⏸ (SSH anti-lockout backoff)")
        }

        val primaryCandidates = SshRoutes.hostsOf(node)
        // If Tailscale is the only primary candidate (or first in dual mode) and spoofs a 2ms local TUN handshake,
        // ensure Public IP is available as a fallback verification route.
        val allCandidates = if (node.publicIp.isNotBlank() && node.publicIp !in primaryCandidates) {
            primaryCandidates + node.publicIp
        } else {
            primaryCandidates
        }

        var lastResult = Triple(false, -1L, "Unreachable")
        var suspiciousReachableRoute: String? = null
        var suspiciousReachableIp: String = node.publicIp.ifBlank { node.tailscaleIp }

        safeLogD(
            "SbDiagnostics",
            "[PING_START] host=${node.hostname} route=${SshRuntimeContext.routingMode} ip=${primaryCandidates.joinToString(",")} rtt=pending"
        )

        for ((index, host) in allCandidates.withIndex()) {
            val isFallbackVerification = index >= primaryCandidates.size
            val routeLabel = if (host == node.tailscaleIp || isTailscaleCgnatIp(host)) "Tailscale" else "Public IP"
            safeLogD(
                "SbDiagnostics",
                "[PING_ROUTE] host=${node.hostname} route=$routeLabel ip=$host rtt=probing"
            )

            val dnsStartNs = System.nanoTime()
            val resolved = resolveDns(host).ifBlank { host }
            val dnsElapsedMs = ((System.nanoTime() - dnsStartNs) / 1_000_000.0).roundToLong()
            safeLogD(
                "SbDiagnostics",
                "[PING_DNS] host=${node.hostname} route=$routeLabel ip=$resolved target=$host dnsMs=${dnsElapsedMs}ms rtt=pending"
            )

            val portsToTry = SshRoutes.portsOf(node, host)
            for (port in portsToTry) {
                safeLogD(
                    "SbDiagnostics",
                    "[PING_CONNECT] host=${node.hostname} route=$routeLabel ip=$resolved:$port rtt=connecting"
                )
                val res = probeTcpHandshake(resolved, port, timeoutMs)
                if (res.first) {
                    var pingMs = res.second
                    var isSanityValid = validatePingSanity(node, pingMs, routeLabel, resolved)

                    if (!isSanityValid) {
                        val minExpected = minRealisticRttMs(node, routeLabel, resolved)
                        safeLogD(
                            "SbDiagnostics",
                            "[PING_SUSPICIOUS] host=${node.hostname} route=$routeLabel ip=$resolved:$port rtt=${pingMs}ms minExpected=${minExpected}ms region=${node.region}"
                        )
                        val retestedRtt = retestSuspiciousPing(
                            node = node,
                            resolvedIp = resolved,
                            port = port,
                            routeLabel = routeLabel,
                            timeoutMs = timeoutMs
                        )
                        if (retestedRtt > 0L && validatePingSanity(node, retestedRtt, routeLabel, resolved)) {
                            pingMs = retestedRtt
                            isSanityValid = true
                        }
                    }

                    if (isSanityValid) {
                        safeLogD(
                            "SbDiagnostics",
                            "[PING_SUCCESS] host=${node.hostname} route=$routeLabel ip=$resolved:$port rtt=${pingMs}ms"
                        )
                        safeLogD(
                            "SbDiagnostics",
                            "[PING_RESULT] host=${node.hostname} route=$routeLabel ip=$resolved:$port rtt=${pingMs}ms status=${res.third}"
                        )
                        return@withContext Triple(true, pingMs, routeLabel)
                    } else {
                        suspiciousReachableRoute = routeLabel
                        suspiciousReachableIp = "$resolved:$port"
                        safeLogD(
                            "SbDiagnostics",
                            "[PING_FAILURE] host=${node.hostname} route=$routeLabel ip=$resolved:$port rtt=${pingMs}ms reason=suspicious_rtt_rejected"
                        )
                    }
                } else {
                    safeLogD(
                        "SbDiagnostics",
                        "[PING_FAILURE] host=${node.hostname} route=$routeLabel ip=$resolved:$port rtt=-1ms reason=${res.third}"
                    )
                    if (!isFallbackVerification) {
                        lastResult = res
                    }
                }
            }
        }

        if (suspiciousReachableRoute != null) {
            safeLogD(
                "SbDiagnostics",
                "[PING_RESULT] host=${node.hostname} route=$suspiciousReachableRoute ip=$suspiciousReachableIp rtt=-1ms status=SUSPICIOUS_REJECTED"
            )
            return@withContext Triple(true, -1L, "$suspiciousReachableRoute (Suspicious RTT)")
        }

        safeLogD(
            "SbDiagnostics",
            "[PING_RESULT] host=${node.hostname} route=NONE ip=${node.publicIp} rtt=-1ms status=UNREACHABLE"
        )
        lastResult
    }

    /**
     * Re-tests a host when the initial TCP `socket.connect()` RTT was flagged as suspiciously low
     * (e.g. 2ms–5ms due to local Tailscale/VPN `tun0` userspace SYN-ACK termination).
     *
     * 1. Attempts an OS ICMP Echo probe (`ping -c 1`) and parses the exact `time=XX.X ms` kernel report.
     * 2. Attempts an application-layer wire RTT probe (`probeWireBannerRtt`) that waits for the remote daemon
     *    (e.g. `sshd` on port 22/2222) to transmit its first protocol byte across the physical network.
     */
    internal suspend fun retestSuspiciousPing(
        node: FleetNode,
        resolvedIp: String,
        port: Int,
        routeLabel: String,
        timeoutMs: Int
    ): Long = withContext(Dispatchers.IO) {
        val icmpRtt = probeIcmpRtt(resolvedIp, timeoutMs.coerceIn(1000, 3000))
        if (icmpRtt > 0L && validatePingSanity(node, icmpRtt, routeLabel, resolvedIp)) {
            safeLogD(
                "SbDiagnostics",
                "[PING_RETEST] host=${node.hostname} route=$routeLabel ip=$resolvedIp:$port method=ICMP rtt=${icmpRtt}ms status=RECOVERED"
            )
            return@withContext icmpRtt
        }

        val wireRtt = probeWireBannerRtt(node, resolvedIp, port, routeLabel, timeoutMs)
        if (wireRtt > 0L && validatePingSanity(node, wireRtt, routeLabel, resolvedIp)) {
            safeLogD(
                "SbDiagnostics",
                "[PING_RETEST] host=${node.hostname} route=$routeLabel ip=$resolvedIp:$port method=WIRE_BANNER rtt=${wireRtt}ms status=RECOVERED"
            )
            return@withContext wireRtt
        }

        safeLogD(
            "SbDiagnostics",
            "[PING_RETEST] host=${node.hostname} route=$routeLabel ip=$resolvedIp:$port method=ALL rtt=${wireRtt}ms status=STILL_SUSPICIOUS"
        )
        -1L
    }

    /**
     * Executes a single ICMP Echo Request via system `ping` and parses the exact `time=XX.X ms` value
     * reported by the kernel (avoiding process creation overhead). Returns -1L if unavailable or blocked.
     */
    internal suspend fun probeIcmpRtt(resolvedIp: String, timeoutMs: Int = 2000): Long = withContext(Dispatchers.IO) {
        val cleanIp = resolvedIp.trim()
        if (cleanIp.isBlank()) return@withContext -1L
        val waitSec = ((timeoutMs + 999) / 1000).coerceIn(1, 5).toString()
        withTimeoutOrNull(timeoutMs.toLong() + 500L) {
            var process: Process? = null
            try {
                process = try {
                    Runtime.getRuntime().exec(arrayOf("ping", "-c", "1", "-w", waitSec, cleanIp))
                } catch (e: Exception) {
                    SafeLog.d("RealNetworkProbeEngine", "L343: ${e.javaClass.simpleName}")
                    Runtime.getRuntime().exec(arrayOf("/system/bin/ping", "-c", "1", "-w", waitSec, cleanIp))
                }
                val stdout = process.inputStream.bufferedReader().use { it.readText() }
                try { process.errorStream.close() } catch (e: Exception) { SafeLog.w("NetworkProbe", "catch", e) }
                try { process.outputStream.close() } catch (e: Exception) { SafeLog.w("NetworkProbe", "catch", e) }
                process.waitFor()
                val match = ICMP_TIME_REGEX.find(stdout)
                val parsedMs = match?.groupValues?.getOrNull(1)?.toDoubleOrNull()
                if (parsedMs != null && parsedMs.isFinite() && parsedMs > 0.0) {
                    parsedMs.roundToLong().coerceAtLeast(1L)
                } else {
                    -1L
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                SafeLog.d("RealNetworkProbeEngine", "L359: ${e.javaClass.simpleName}")
                -1L
            } finally {
                try { process?.destroy() } catch (e: Exception) { SafeLog.w("NetworkProbe", "catch", e) }
            }
        } ?: -1L
    }

    /**
     * Measures true end-to-end wire RTT when local VPN/Tailscale `tun0` spoofs an instant TCP `SYN-ACK`.
     * Waits for the first protocol byte from the remote server (`SSH-2.0-...` on SSH ports, or HTTP response
     * after a minimal probe on non-SSH ports) so local `tun0` buffering cannot fake a 2ms completion.
     */
    internal suspend fun probeWireBannerRtt(
        node: FleetNode,
        resolvedIp: String,
        port: Int,
        routeLabel: String,
        timeoutMs: Int = 2500
    ): Long = withContext(Dispatchers.IO) {
        val cleanIp = resolvedIp.trim()
        if (cleanIp.isBlank() || port !in 1..65535) return@withContext -1L
        val minExpected = minRealisticRttMs(node, routeLabel, cleanIp)
        withTimeoutOrNull(timeoutMs.toLong() + 500L) {
            val socket = Socket()
            try {
                val inetAddr = InetAddress.getByName(cleanIp)
                val socketAddress = InetSocketAddress(inetAddr, port)
                socket.tcpNoDelay = true
                socket.soTimeout = timeoutMs

                val startNs = System.nanoTime()
                socket.connect(socketAddress, timeoutMs)
                val connectNs = System.nanoTime()

                val isSshPort = port == 22 || port == 2222 || port == node.sshPort
                if (!isSshPort) {
                    val probeBytes = "HEAD / HTTP/1.0\r\nHost: $cleanIp\r\nConnection: close\r\n\r\n".toByteArray(Charsets.US_ASCII)
                    socket.getOutputStream().write(probeBytes)
                    socket.getOutputStream().flush()
                }

                val firstByte = socket.getInputStream().read()
                if (firstByte < 0) return@withTimeoutOrNull -1L
                val firstByteNs = System.nanoTime()

                val connectMs = ((connectNs - startNs) / 1_000_000.0).roundToLong().coerceAtLeast(1L)
                val postConnectMs = ((firstByteNs - connectNs) / 1_000_000.0).roundToLong().coerceAtLeast(1L)
                val totalMs = ((firstByteNs - startNs) / 1_000_000.0).roundToLong().coerceAtLeast(1L)

                // If socket.connect() was locally terminated by tun0 (< minExpected), the upstream establishment
                // and server banner flight happened during postConnectMs.
                if (connectMs < minExpected) {
                    postConnectMs
                } else {
                    minOf(connectMs, (totalMs / 2L).coerceAtLeast(1L))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                SafeLog.d("RealNetworkProbeEngine", "L418: ${e.javaClass.simpleName}")
                -1L
            } finally {
                try {
                    if (!socket.isClosed) socket.close()
                } catch (e: Exception) { SafeLog.w("NetworkProbe", "catch", e) }
            }
        } ?: -1L
    }

    suspend fun getLocalIpInfo(): Pair<String, String> = withContext(Dispatchers.IO) {
        try {
            val resp = HttpTransport.executeSuspend(
                method = "GET",
                url = "https://ipwho.is/",
                connectTimeoutMs = 3000,
                readTimeoutMs = 3000
            )
            if (!resp.isSuccessful) {
                return@withContext Pair("Unknown City", "Unknown ISP")
            }
            parseLocalIpInfoJson(resp.body)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            SafeLog.d("RealNetworkProbeEngine", "L442: ${e.javaClass.simpleName}")
            Pair("Unknown City", "Unknown ISP")
        }
    }

    // Bounded daemon executor for blocking libc getaddrinfo() calls so DNS timeouts return promptly in 3s
    // instead of blocking a coroutine inside withTimeoutOrNull() for 15–30s on a blackholed resolver.
    private val dnsExecutor = java.util.concurrent.ThreadPoolExecutor(
        4,
        4,
        30L,
        java.util.concurrent.TimeUnit.SECONDS,
        java.util.concurrent.LinkedBlockingQueue(32)
    ) { r ->
        Thread(r, "sb-dns-resolve").apply { isDaemon = true }
    }.apply { allowCoreThreadTimeOut(true) }

    suspend fun resolveDns(targetHost: String): String = withContext(Dispatchers.IO) {
        val clean = targetHost.trim()
        if (clean.isEmpty() || clean.matches(IPV4_REGEX)) return@withContext clean
        // Basic IPv6 check
        if (clean.contains(":") && !clean.contains(".")) return@withContext clean
        var future: java.util.concurrent.Future<String>? = null
        try {
            future = dnsExecutor.submit<String> {
                InetAddress.getAllByName(clean).firstOrNull()?.hostAddress ?: clean
            }
            future.get(3_000L, java.util.concurrent.TimeUnit.MILLISECONDS)
        } catch (e: CancellationException) {
            future?.cancel(true)
            throw e
        } catch (_: java.util.concurrent.TimeoutException) {
            future?.cancel(true)
            safeLogD("SbDiagnostics", "[DNS_FAILURE] host=$clean error=timeout")
            clean
        } catch (e: Exception) {
            val root = (e as? java.util.concurrent.ExecutionException)?.cause ?: e
            safeLogD("SbDiagnostics", "[DNS_FAILURE] host=$clean error=${root.localizedMessage}")
            clean
        }
    }

    /** Ends the text of a [probeSshPort] result that came through the VPN; its time is no ping. */
    const val VIA_VPN = "through the VPN"

    /** Like [probeTcpHandshake], but a port that does not answer directly is also tried the way SSH goes while the VPN is on. */
    suspend fun probeSshPort(resolvedIp: String, port: Int, timeoutMs: Int = 3000): Triple<Boolean, Long, String> {
        val direct = probeTcpHandshake(resolvedIp, port, timeoutMs)
        if (direct.first || port !in 1..65535) return direct
        val route = SshVpnDialer.routeFor(resolvedIp) ?: return direct
        return withContext(Dispatchers.IO) {
            val startNs = System.nanoTime()
            try {
                SshVpnDialer.throughVpn(route, resolvedIp, port, timeoutMs).socket.close()
                val elapsedMs = ((System.nanoTime() - startNs) / 1_000_000.0).roundToLong().coerceAtLeast(1L)
                Triple(true, elapsedMs, "OPEN 🟢 $VIA_VPN")
            } catch (e: java.io.IOException) {
                SafeLog.d("RealNetworkProbeEngine", "probeSshPort: ${e.javaClass.simpleName}")
                direct
            }
        }
    }

    suspend fun probeTcpHandshake(
        resolvedIp: String,
        port: Int,
        timeoutMs: Int = 3000
    ): Triple<Boolean, Long, String> = withContext(Dispatchers.IO) {
        val cleanIp = resolvedIp.trim()
        if (cleanIp.isBlank() || port !in 1..65535) {
            return@withContext Triple(false, -1L, "CLOSED 🔴 (Invalid Target)")
        }
        withTimeoutOrNull(timeoutMs.toLong() + 500L) {
            val socket = Socket()
            try {
                // Resolve InetAddress before starting the monotonic timer so DNS lookup is never mixed into TCP RTT
                val targetAddress = InetAddress.getByName(cleanIp)
                val socketAddress = InetSocketAddress(targetAddress, port)
                socket.tcpNoDelay = true
                val startTime = System.nanoTime()
                socket.connect(socketAddress, timeoutMs)
                val elapsedMs = ((System.nanoTime() - startTime) / 1_000_000.0).roundToLong().coerceAtLeast(1L)
                Triple(true, elapsedMs, "OPEN 🟢 (${elapsedMs} ms)")
            } catch (e: java.net.SocketTimeoutException) {
                Triple(false, -1L, "TIMEOUT 🟡 (No SYN-ACK)")
            } catch (e: java.net.ConnectException) {
                Triple(false, -1L, "CLOSED 🔴 (Connection refused)")
            } catch (e: java.net.NoRouteToHostException) {
                Triple(false, -1L, "UNREACHABLE 🔴 (No route to host)")
            } catch (e: java.net.UnknownHostException) {
                Triple(false, -1L, "UNRESOLVED 🔴 (DNS failed)")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val msg = e.localizedMessage ?: e.javaClass.simpleName
                if (msg.contains("ETIMEDOUT") || msg.contains("timeout", ignoreCase = true)) {
                    Triple(false, -1L, "TIMEOUT 🟡 (No SYN-ACK)")
                } else if (msg.contains("ECONNREFUSED") || msg.contains("Connection refused", ignoreCase = true)) {
                    Triple(false, -1L, "CLOSED 🔴 (Connection refused)")
                } else if (msg.contains("EHOSTUNREACH") || msg.contains("No route to host", ignoreCase = true)) {
                    Triple(false, -1L, "UNREACHABLE 🔴 (No route to host)")
                } else {
                    Triple(false, -1L, "CLOSED 🔴 ($msg)")
                }
            } finally {
                try {
                    if (!socket.isClosed) socket.close()
                } catch (e: Exception) { SafeLog.w("NetworkProbe", "catch", e) }
            }
        } ?: Triple(false, -1L, "TIMEOUT 🟡 (Coroutine Cancelled)")
    }

    private fun safeLogD(tag: String, message: String) {
        try {
            SafeLog.d(tag, message)
        } catch (t: Throwable) { com.opsdeck.app.model.SafeLog.w("NetProbe", "probe", t) }
    }

    private suspend fun waitForProcessBounded(process: Process, timeoutMs: Long) {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            process.waitFor(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS)
        } else {
            val deadlineNs = System.nanoTime() + timeoutMs.coerceAtLeast(1L) * 1_000_000L
            while (System.nanoTime() < deadlineNs) {
                val exited = try {
                    process.exitValue()
                    true
                } catch (_: IllegalThreadStateException) {
                    false
                }
                if (exited) return
                kotlinx.coroutines.delay(25L)
            }
        }
    }

    private fun destroyProcessCompat(process: Process?) {
        if (process == null) return
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            runCatching { process.destroyForcibly() }
        } else {
            runCatching { process.destroy() }
        }
    }

    private suspend fun probeSingleTracerouteHop(
        resolvedTarget: String,
        cleanTarget: String,
        ttl: Int
    ): TracerouteHop? = withContext(Dispatchers.IO) {
        val ttlCmds = listOf(
            listOf("ping", "-c", "1", "-W", "1", "-t", ttl.toString(), resolvedTarget),
            listOf("/system/bin/ping", "-c", "1", "-W", "1", "-t", ttl.toString(), resolvedTarget)
        )
        var hopIp: String? = null
        var parsedHopRttMs: Int? = null
        var targetReached = false
        var measuredCmdElapsedMs = 1

        for (cmd in ttlCmds) {
            if (hopIp != null) break
            var process: Process? = null
            val cmdStartNs = System.nanoTime()
            try {
                withTimeoutOrNull(2000L) {
                    val startedProcess = ProcessBuilder(cmd).redirectErrorStream(true).start()
                    process = startedProcess
                    BufferedReader(InputStreamReader(startedProcess.inputStream)).use { reader ->
                        var line: String?
                        while (reader.readLine().also { line = it } != null) {
                            val currentLine = line ?: continue
                            if (currentLine.contains("From ") || currentLine.contains("bytes from") || currentLine.contains("Time to live exceeded")) {
                                val timeMatch = ICMP_TIME_REGEX.find(currentLine)
                                val timeVal = timeMatch?.groupValues?.getOrNull(1)?.toDoubleOrNull()
                                if (timeVal != null && timeVal.isFinite() && timeVal > 0.0) {
                                    parsedHopRttMs = timeVal.roundToInt().coerceAtLeast(1)
                                }
                                for (part in currentLine.split(" ")) {
                                    val cleanPart = part.replace(":", "").replace("(", "").replace(")", "").trim()
                                    if (cleanPart.matches(IPV4_REGEX)) {
                                        hopIp = cleanPart
                                        break
                                    }
                                }
                                if (currentLine.contains("bytes from") || currentLine.contains(resolvedTarget)) {
                                    targetReached = true
                                }
                            }
                        }
                    }
                    waitForProcessBounded(startedProcess, 1800L)
                    measuredCmdElapsedMs = ((System.nanoTime() - cmdStartNs) / 1_000_000.0).roundToInt().coerceAtLeast(1)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                SafeLog.w("NetworkProbe", "catch", e)
            } finally {
                runCatching { process?.inputStream?.close() }
                runCatching { process?.errorStream?.close() }
                runCatching { process?.outputStream?.close() }
                destroyProcessCompat(process)
            }
        }

        val resolvedIp = hopIp ?: run {
            safeLogD("SbDiagnostics", "[TRACE_TIMEOUT] hop=$ttl timeout")
            return@withContext null
        }
        val rttMs = parsedHopRttMs ?: measuredCmdElapsedMs
        val isTarget = resolvedIp == resolvedTarget || targetReached
        // Avoid slow reverse DNS lookups on intermediate carrier routers
        val hostname = if (isTarget) cleanTarget else resolvedIp
        safeLogD("SbDiagnostics", "[TRACE_HOP] hop=$ttl ip=$resolvedIp host=$hostname rtt=${rttMs}ms target=$isTarget")
        TracerouteHop(
            hopNumber = ttl,
            ip = resolvedIp,
            hostname = hostname,
            rttMs = rttMs,
            isTarget = isTarget
        )
    }

    internal const val NO_ROUTE_ANSWER = "No answer on the way to this address."

    /**
     * The only stop when no router answered but the server itself did over TCP. How many routers lie in between is
     * unknown, so it has the number 0. Null when the server did not answer either.
     */
    internal fun directTcpHop(target: String, resolvedIp: String, isOpen: Boolean, rttMs: Long): TracerouteHop? =
        if (isOpen) TracerouteHop(hopNumber = 0, ip = resolvedIp, hostname = target, rttMs = rttMs.coerceAtLeast(0L).toInt(), isTarget = true) else null

    suspend fun probeTraceroute(targetIp: String): Pair<List<TracerouteHop>, String?> = withContext(Dispatchers.IO) {
        val cleanTarget = targetIp.trim()
        if (cleanTarget.isBlank()) return@withContext Pair(emptyList(), "Invalid target host")

        val hops = mutableListOf<TracerouteHop>()
        var fallbackNotice: String? = null
        val resolvedTarget = resolveDns(cleanTarget).ifBlank { cleanTarget }
        safeLogD("SbDiagnostics", "[TRACE_START] target=$cleanTarget resolved=$resolvedTarget")

        try {
            var targetReached = false
            for (window in (1..15).chunked(4)) {
                if (targetReached) break
                val windowResults = coroutineScope {
                    window.map { ttl ->
                        async(Dispatchers.IO) { probeSingleTracerouteHop(resolvedTarget, cleanTarget, ttl) }
                    }.awaitAll()
                }
                for (hop in windowResults) {
                    if (hop == null) continue
                    hops.add(hop)
                    if (hop.isTarget) {
                        targetReached = true
                        break
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            safeLogD("SbDiagnostics", "[TRACE_FAILURE] target=$cleanTarget error=${e.localizedMessage}")
            fallbackNotice = "ICMP TTL probe unavailable (${e.localizedMessage})."
        }

        if (hops.isEmpty()) {
            val (isOpen, tcpRtt, _) = probeTcpHandshake(resolvedTarget, 443, 2000)
            val directHop = directTcpHop(cleanTarget, resolvedTarget, isOpen, tcpRtt)
            if (directHop == null) {
                fallbackNotice = NO_ROUTE_ANSWER
            } else {
                hops.add(directHop)
                if (fallbackNotice == null) {
                    fallbackNotice = "Raw ICMP TTL probing restricted on Android SDK 34+. Displaying direct TCP handshake route."
                }
            }
        }

        safeLogD("SbDiagnostics", "[TRACE_COMPLETE] target=$cleanTarget resolved=$resolvedTarget hops=${hops.size} fallbackNotice=${fallbackNotice ?: "none"}")
        Pair(hops, fallbackNotice)
    }

    suspend fun executeRealBenchmark(
        context: Context,
        node: FleetNode,
        targetBytes: Long,
        timeoutMs: Long,
        onProgress: (Float) -> Unit,
        onPhaseChange: (String) -> Unit = {}
    ): NodeBenchmarkResult = withContext(Dispatchers.IO) {
        val speed = AppContainer.get(context).ssh.speed
        val errors = mutableListOf<String>()

        // 1. Download
        withContext(Dispatchers.Main) { onPhaseChange("Download") }
        val nodeToAppMbps = try {
            speed.measureDownload(node, targetBytes, timeoutMs, onProgress)
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            errors.add("Download: ${e.localizedMessage ?: e.javaClass.simpleName}")
            null
        }

        withContext(Dispatchers.Main) {
            onProgress(0f)
            onPhaseChange("Upload")
        }

        // 2. Upload
        val appToNodeMbps = try {
            speed.measureUpload(node, targetBytes, timeoutMs, onProgress)
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            errors.add("Upload: ${e.localizedMessage ?: e.javaClass.simpleName}")
            null
        }

        NodeBenchmarkResult(appToNodeMbps, nodeToAppMbps, errors)
    }

    suspend fun sendWakeOnLanMagicPacket(macStr: String, broadcastIp: String = "255.255.255.255"): Boolean = withContext(Dispatchers.IO) {
        try {
            val macBytes = getMacBytes(macStr) ?: return@withContext false
            val bytes = ByteArray(6 + 16 * macBytes.size)
            for (i in 0..5) bytes[i] = 0xff.toByte()
            for (i in 6 until bytes.size step macBytes.size) {
                System.arraycopy(macBytes, 0, bytes, i, macBytes.size)
            }
            val address = InetAddress.getByName(broadcastIp)
            val packet = java.net.DatagramPacket(bytes, bytes.size, address, 9)
            java.net.DatagramSocket().use { socket ->
                socket.broadcast = true
                socket.send(packet)
            }
            true
        } catch (e: Exception) {
            SafeLog.d("RealNetworkProbeEngine", "L752: ${e.javaClass.simpleName}")
            false
        }
    }

    private fun getMacBytes(macStr: String): ByteArray? {
        val bytes = ByteArray(6)
        val hex = macStr.trim().split(MAC_SPLIT_REGEX)
        if (hex.size != 6) return null
        try {
            for (i in 0..5) {
                bytes[i] = hex[i].toInt(16).toByte()
            }
        } catch (_: NumberFormatException) {
            return null
        }
        return bytes
    }
}
