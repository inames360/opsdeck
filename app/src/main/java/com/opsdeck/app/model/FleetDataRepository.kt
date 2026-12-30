package com.opsdeck.app.model

import com.google.gson.Gson
import com.opsdeck.app.domain.HostStartupCommandPolicy
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import com.google.gson.reflect.TypeToken
import java.lang.reflect.Type
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

object FleetDataRepository {

    // Shared thread-safe Gson instance and TypeTokens to avoid reflection/adapter allocation on every 30s refresh
    internal val gson = JsonCodecs.default
    internal val FLEET_NODE_LIST_TYPE: Type = object : TypeToken<List<FleetNode?>>() {}.type
    internal val BENCHMARK_HISTORY_MAP_TYPE: Type = object : TypeToken<Map<String, List<BenchmarkRecord>>>() {}.type
    internal val SSL_CERT_LIST_TYPE: Type = object : TypeToken<List<SslCertificateInfo>>() {}.type
    internal val STRING_LIST_TYPE: Type = object : TypeToken<List<String>>() {}.type

    internal const val MAX_CONCURRENT_FOREGROUND_PROBES = 8
    private val foregroundProbeSemaphore = Semaphore(MAX_CONCURRENT_FOREGROUND_PROBES)

    // Pre-compiled Regex patterns reused across telemetry and DNS probes
    private val IPV4_REGEX = Regex("""\d{1,3}\.\d{1,3}\.\d{1,3}\.\d{1,3}""")
    private val STRICT_IPV4_REGEX = Regex("""\d+\.\d+\.\d+\.\d+""")
    private val WHITESPACE_REGEX = Regex("\\s+")
    private val SERVER_NAME_REGEX = Regex("""[A-Za-z0-9]([A-Za-z0-9._-]*[A-Za-z0-9])?""")

    fun calculateKpi(nodes: List<FleetNode>?): FleetKpi {
        val safeNodes = nodes.orEmpty()
        if (safeNodes.isEmpty()) return FleetKpi()

        var online = 0
        var totalRamMb = 0
        var proxyEdges = 0
        var dnsMatched = 0
        var loadSum = 0.0
        var loadCount = 0

        for (node in safeNodes) {
            val isOnline = node.status.equals("online", ignoreCase = true)
            if (isOnline) {
                online++
                if (node.roles.any { role ->
                        role.contains("xray", ignoreCase = true) || role.contains("vless", ignoreCase = true)
                    }
                ) {
                    proxyEdges++
                }
            }
            totalRamMb += node.resources.memoryAvailableMb.coerceAtLeast(0)
            if (node.cloudflareDns.isVerifiedMatch) dnsMatched++
            val load = node.resources.load
            if (load.isFinite() && load >= 0.0) {
                loadSum += load
                loadCount++
            }
        }

        val avgLoad = if (loadCount > 0) {
            kotlin.math.round((loadSum / loadCount) * 100.0) / 100.0
        } else {
            0.0
        }
        return FleetKpi(
            totalNodes = safeNodes.size,
            onlineNodes = online,
            totalAvailableMemoryGb = kotlin.math.round((totalRamMb / 1024.0) * 10.0) / 10.0,
            activeProxyEdges = proxyEdges,
            dnsMatches = dnsMatched,
            averageCpuLoad = avgLoad
        )
    }

    /**
     * Genuine host probe with full null safety and input validation:
     * resolves DNS, tests TCP ports 22 / 2222 / 443 (plus a custom SSH port) with strict 3000ms timeout,
     * and if SSH is accessible, queries real kernel, architecture, RAM, disk, and Docker containers.
     */
    suspend fun probeAndDetectHost(
        hostInput: String?,
        customHostname: String? = null,
        sshPort: Int? = null,
        sshUser: String? = null,
        tailscaleIpOverride: String? = null,
        regionOverride: String? = null,
        providerOverride: String? = null,
        rolesOverride: List<String>? = null,
        dnsRecordOverride: String? = null,
        sshAuthMode: String = HostSshAuthMode.GLOBAL_DEFAULT.storageKey,
        notes: String = "",
        skipProbe: Boolean = false,
        isNameTaken: (String) -> Boolean = { false }
    ): FleetNode = withContext(Dispatchers.IO) {
        val cleanHost = hostInput?.trim().orEmpty()
        require(cleanHost.isNotEmpty()) { "Host IP or domain cannot be empty." }

        val isIpLiteral = cleanHost.matches(STRICT_IPV4_REGEX) || cleanHost.contains(":")
        val resolvedIp = if (skipProbe) cleanHost else RealNetworkProbeEngine.resolveDns(cleanHost)
        val dnsFailed = !skipProbe && !isIpLiteral && resolvedIp == cleanHost

        val customPort = if (sshPort != null && sshPort !in listOf(22, 2222, 443)) sshPort else null
        val candidatePorts = listOfNotNull(customPort, 22, 2222, 443).distinct()
        val portResults: Map<Int, Triple<Boolean, Long, String>> = if (skipProbe || dnsFailed) {
            emptyMap()
        } else {
            coroutineScope {
                candidatePorts.associateWith { port ->
                    async(Dispatchers.IO) {
                        if (port == 443) {
                            RealNetworkProbeEngine.probeTcpHandshake(resolvedIp, port, 3000)
                        } else {
                            RealNetworkProbeEngine.probeSshPort(resolvedIp, port, 3000)
                        }
                    }
                }.mapValues { it.value.await() }
            }
        }
        val (portCustomOpen, _, _) = customPort?.let { portResults[it] } ?: Triple(false, -1L, "")
        val (port2222Open, _, _) = portResults[2222] ?: Triple(false, -1L, "")
        val (port22Open, _, _) = portResults[22] ?: Triple(false, -1L, "")
        val (port443Open, _, _) = portResults[443] ?: Triple(false, -1L, "")

        val finalSshPort = sshPort ?: when {
            port22Open -> 22
            port2222Open -> 2222
            else -> 22
        }
        val rawMeasuredPing = portResults.values.filterNot { it.third.endsWith(RealNetworkProbeEngine.VIA_VPN) }
            .map { it.second }.filter { it > 0 }.minOrNull()?.toInt() ?: -1
        val isReachable = portCustomOpen || port2222Open || port22Open || port443Open

        val inferredHostname = customHostname?.takeIf { it.isNotBlank() } ?: if (cleanHost.contains(".") && !cleanHost.matches(STRICT_IPV4_REGEX)) {
            cleanHost.substringBefore(".").ifBlank { cleanHost }
        } else {
            cleanHost
        }

        val regionRules = com.opsdeck.app.config.AppCatalog.current.regionRules
        val detectedRegion = regionRules.detect.firstOrNull { rule ->
            rule.ipPrefixes.any { it.isNotBlank() && cleanHost.startsWith(it) } ||
                rule.nameContains.any { it.isNotBlank() && cleanHost.contains(it, ignoreCase = true) }
        }?.region ?: regionRules.defaultRegion.ifBlank { "custom-region" }

        val probedRouteLabel = if (resolvedIp.startsWith("100.")) "Tailscale" else "Public IP"
        val tempProbeNode = FleetNode(
            hostname = inferredHostname,
            tailscaleIp = if (resolvedIp.startsWith("100.")) resolvedIp else cleanHost,
            publicIp = resolvedIp,
            oraclePrivateIp = "--",
            region = detectedRegion,
            architecture = "--",
            kernel = "--",
            roles = listOf("probed-host"),
            cloudflareDns = CloudflareDnsInfo(status = "direct-ip", record = cleanHost, dnsIp = resolvedIp)
        )
        val measuredPing = if (
            rawMeasuredPing > 0 &&
            RealNetworkProbeEngine.validatePingSanity(tempProbeNode, rawMeasuredPing.toLong(), probedRouteLabel, resolvedIp)
        ) {
            rawMeasuredPing
        } else {
            -1
        }

        val explicitTs = tailscaleIpOverride?.trim().orEmpty()
        val resolvedTsIp = when {
            explicitTs.isNotEmpty() -> explicitTs
            resolvedIp.startsWith("100.") -> resolvedIp
            else -> ""
        }
        val finalRegion = regionOverride?.trim()?.takeIf { it.isNotEmpty() } ?: detectedRegion
        val finalProvider = providerOverride?.trim()?.takeIf { it.isNotEmpty() } ?: "custom"
        val finalRoles = rolesOverride?.map { it.trim() }?.filter { it.isNotEmpty() }?.takeIf { it.isNotEmpty() }
            ?: listOf("custom-vps")
        val finalDnsRecord = dnsRecordOverride?.trim()?.takeIf { it.isNotEmpty() }
            ?: if (!isIpLiteral) cleanHost else ""
        // The check above says something about the record only when the record is the domain that was looked up
        val isRecordResolved = resolvedIp != cleanHost && finalDnsRecord.equals(cleanHost, ignoreCase = true)

        val baseNode = FleetNode(
            hostname = inferredHostname,
            tailscaleIp = resolvedTsIp,
            // A domain stays the address: the IP behind it can change
            publicIp = if (isIpLiteral) resolvedIp else cleanHost,
            oraclePrivateIp = "--",
            region = finalRegion,
            architecture = "--",
            kernel = "--",
            roles = finalRoles,
            provider = finalProvider,
            sshUser = sshUser?.takeIf { it.isNotBlank() } ?: com.opsdeck.app.config.AppCatalog.current.nodes.defaultSshUser.ifBlank { "root" },
            sshPort = finalSshPort,
            resources = NodeResources(load = -1.0, memoryAvailableMb = -1, diskFree = "--", dockerContainers = 0),
            networkSpeed = NodeNetworkSpeed(
                uploadSpeedMbS = 0.0,
                downloadSpeedMbS = 0.0,
                pingMs = measuredPing,
                vpnStatus = when {
                    skipProbe -> "Saved (Unprobed)"
                    isReachable -> "TCP Handshake Verified"
                    else -> "Unreachable (Timeout)"
                },
                proxyMode = if (port443Open) "TCP 443 Open" else "SSH Port $finalSshPort",
                lastMeasuredRoute = probedRouteLabel
            ),
            containers = emptyList(),
            services = emptyList(),
            cloudflareDns = CloudflareDnsInfo(
                status = if (isRecordResolved) "match" else "unverified",
                record = finalDnsRecord,
                dnsIp = if (isRecordResolved) resolvedIp else "",
                proxied = false
            ),
            status = when {
                skipProbe -> "unprobed"
                isReachable -> "online"
                else -> "offline"
            },
            sshAuthMode = sshAuthMode,
            notes = notes.trim()
        )

        if (!skipProbe && (portCustomOpen || port2222Open || port22Open)) {
            var serverName = ""
            val checked = refreshNodeTelemetry(baseNode) { serverName = it }
            if (customHostname.isNullOrBlank() && isUsableServerName(serverName) && !isNameTaken(serverName)) {
                checked.copy(hostname = serverName)
            } else {
                checked
            }
        } else {
            baseNode
        }
    }

    /** A name that a server gives itself. "localhost" says nothing about which server it is. */
    internal fun isUsableServerName(name: String): Boolean =
        name.length <= 64 && SERVER_NAME_REGEX.matches(name) && !name.substringBefore('.').equals("localhost", ignoreCase = true)

    /**
     * Queries live system metrics, Docker containers (including stopped), and active systemd services over SSH.
     * Optimized for 8+ hour continuous operation:
     * - Caps auth.log / secure inspection to the latest 2,000 lines (avoiding multi-hundred-MB full-file scans every 30s)
     * - Batches all 9 systemd service checks into a single `systemctl is-active` invocation (1 D-Bus call instead of 9).
     *
     * [onServerName] gets the host name that the server gives itself.
     */
    suspend fun refreshNodeTelemetry(node: FleetNode, onServerName: (String) -> Unit = {}): FleetNode = withContext(Dispatchers.IO) {
        try {
            val probeStartedMonoMs = NodeProbeScriptBuilder.monotonicNowMs()
            val warmSnapshot = NodeProbeScriptBuilder.getFreshSnapshot(node.hostname, probeStartedMonoMs)
            val probeScript = NodeProbeScriptBuilder.buildProbeScript(node, warmSnapshot)

            val output = SshEngine.executeCommand(node, probeScript, 6000L)
            val probeFinishedMonoMs = NodeProbeScriptBuilder.monotonicNowMs()
            if (output.startsWith("ERROR:") || output.isBlank()) {
                val reason = output.removePrefix("ERROR:").trim().ifEmpty { "SSH Unreachable" }
                // Invariant 2 & 3: Never open a raw out-of-pool TCP socket to sshd during refreshNodeTelemetry.
                // Rely strictly on SshConnectionManager's verdict so AUTH_LOCKED / BACKOFF hosts receive zero packets.
                val sshStatus = SshEngine.connectionStatus(node)
                val hasCachedTelemetry = node.resources.probedAtMs > 0L
                val cachedPingValid = hasCachedTelemetry &&
                    node.networkSpeed.pingMs > 0 &&
                    RealNetworkProbeEngine.validatePingSanity(
                        node,
                        node.networkSpeed.pingMs.toLong(),
                        node.networkSpeed.lastMeasuredRoute
                    )
                val isPortReachableFromSsh = when (sshStatus?.lastFailureKind) {
                    SshConnectionManager.FailureKind.AUTH, SshConnectionManager.FailureKind.OTHER -> true
                    SshConnectionManager.FailureKind.NETWORK -> false
                    null -> sshStatus?.state == SshConnectionManager.State.CONNECTED
                }
                // The app itself holds back the login. That says nothing about the server, so the last known state stays
                val isPausedByApp = sshStatus?.state == SshConnectionManager.State.BACKOFF && sshStatus.lastFailureKind == null
                return@withContext node.copy(
                    status = when {
                        isPortReachableFromSsh -> "online"
                        isPausedByApp -> node.status
                        isOutOfReach(node) -> OutagePolicy.OUT_OF_REACH
                        else -> "offline"
                    },
                    networkSpeed = node.networkSpeed.copy(
                        pingMs = if (cachedPingValid) node.networkSpeed.pingMs else -1,
                        vpnStatus = if (isPortReachableFromSsh) {
                            "TCP :${node.sshPort} Open (${reason.take(36)})"
                        } else if (hasCachedTelemetry) {
                            "Cached (${reason.take(36)})"
                        } else {
                            "Offline / ${reason.take(36)}"
                        }
                    )
                )
            }

            var arch = node.architecture
            var kernel = node.kernel
            var load = node.resources.load
            var memMb = node.resources.memoryAvailableMb
            var diskFree = node.resources.diskFree
            var uptime = node.resources.uptime
            var swapUsedMb = node.resources.swapUsedMb
            var swapTotalMb = node.resources.swapTotalMb
            var failedServicesCount = node.resources.failedServicesCount
            var failedSshLogins = node.resources.failedSshLogins
            var rebootRequired = node.resources.rebootRequired
            var ufwStatus = node.resources.ufwStatus
            var hasUfwAnswer = false
            val ufwRules = mutableListOf<String>()
            var ociInfo = node.ociCloudInfo
            var cpuPercent = -1.0
            var cpuCores = node.resources.cpuCores
            var memoryTotalMb = node.resources.memoryTotalMb
            var diskUsedPercent = node.resources.diskUsedPercent
            var temperatureC = -1.0
            var netRxBps = -1L
            var netTxBps = -1L
            val containers = mutableListOf<DockerContainer>()
            val services = mutableListOf<NodeService>()

            output.lineSequence().forEach { rawLine ->
                val line = rawLine.trim()
                if (line.isEmpty()) return@forEach
                val parts = line.split("|")
                when (parts.firstOrNull()) {
                    "META" -> {
                        if (parts.size >= 7) {
                            parts.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() }?.let(onServerName)
                            arch = parts.getOrNull(2)?.trim()?.takeIf { it.isNotEmpty() } ?: arch
                            kernel = parts.getOrNull(3)?.trim()?.takeIf { it.isNotEmpty() } ?: kernel
                            load = NodeTelemetryParser.parseLocaleDouble(parts.getOrNull(4)) ?: load
                            memMb = parts.getOrNull(5)?.trim()?.toIntOrNull() ?: memMb
                            diskFree = parts.getOrNull(6)?.trim()?.takeIf { it.isNotEmpty() } ?: diskFree
                            uptime = parts.getOrNull(7)?.trim()?.takeIf { it.isNotEmpty() } ?: uptime
                            swapUsedMb = parts.getOrNull(8)?.trim()?.toIntOrNull() ?: swapUsedMb
                            swapTotalMb = parts.getOrNull(9)?.trim()?.toIntOrNull() ?: swapTotalMb
                            failedServicesCount = parts.getOrNull(10)?.trim()?.toIntOrNull() ?: failedServicesCount
                            failedSshLogins = parts.getOrNull(11)?.trim()?.toIntOrNull() ?: failedSshLogins
                            rebootRequired = parts.getOrNull(12)?.trim().equals("YES", ignoreCase = true)
                        }
                    }
                    "EXTRA" -> {
                        cpuCores = parts.getOrNull(1)?.trim()?.toIntOrNull()?.takeIf { it > 0 } ?: cpuCores
                        memoryTotalMb = parts.getOrNull(2)?.trim()?.toIntOrNull()?.takeIf { it > 0 } ?: memoryTotalMb
                        diskUsedPercent = parts.getOrNull(3)?.trim()?.toIntOrNull()?.takeIf { it in 0..100 } ?: diskUsedPercent
                        temperatureC = parseTemperatureC(parts.getOrNull(4)) ?: -1.0
                    }
                    "SAMPLE" -> {
                        val intervalMs = parts.getOrNull(1)?.trim()?.toLongOrNull() ?: 500L
                        val c1 = parts.getOrNull(2)
                        val c2 = parts.getOrNull(3)
                        val net1 = parts.getOrNull(4)?.trim()?.split(" ")?.mapNotNull { it.toLongOrNull() }
                        val net2 = parts.getOrNull(5)?.trim()?.split(" ")?.mapNotNull { it.toLongOrNull() }
                        if (intervalMs == 0L && warmSnapshot != null) {
                            val elapsedMs = (probeFinishedMonoMs - warmSnapshot.capturedAtMs).coerceAtLeast(1L)
                            cpuPercent = cpuPercentBetween(warmSnapshot.cpuStatLine, c2) ?: -1.0
                            if (net2?.size == 2) {
                                netRxBps = NodeProbeScriptBuilder.computeNetRateBps(warmSnapshot.netRxBytes, net2[0], elapsedMs)
                                netTxBps = NodeProbeScriptBuilder.computeNetRateBps(warmSnapshot.netTxBytes, net2[1], elapsedMs)
                            }
                        } else if (intervalMs > 0L) {
                            cpuPercent = cpuPercentBetween(c1, c2) ?: -1.0
                            if (net1?.size == 2 && net2?.size == 2) {
                                netRxBps = (net2[0] - net1[0]).coerceAtLeast(0L) * 1000L / intervalMs
                                netTxBps = (net2[1] - net1[1]).coerceAtLeast(0L) * 1000L / intervalMs
                            }
                        }
                        if (!c2.isNullOrBlank() && net2?.size == 2) {
                            NodeProbeScriptBuilder.recordSnapshot(
                                hostname = node.hostname,
                                cpuStatLine = c2,
                                netRxBytes = net2[0],
                                netTxBytes = net2[1],
                                nowMs = probeFinishedMonoMs
                            )
                        }
                    }
                    "CONTAINER" -> {
                        if (parts.size >= 6) {
                            val id = parts.getOrNull(1)?.trim().orEmpty()
                            val name = parts.getOrNull(2)?.trim().orEmpty()
                            if (id.isNotEmpty() && name.isNotEmpty()) {
                                containers.add(
                                    DockerContainer(
                                        id = id,
                                        name = name,
                                        image = parts.getOrNull(3)?.trim().orEmpty().ifEmpty { "unknown" },
                                        status = parts.getOrNull(4)?.trim().orEmpty().ifEmpty { "unknown" },
                                        ports = parts.getOrNull(5)?.trim().orEmpty().ifEmpty { "host" },
                                        cpuUsage = "--",
                                        memUsage = "--"
                                    )
                                )
                            }
                        }
                    }
                    "SERVICE" -> {
                        if (parts.size >= 3) {
                            val svcName = parts.getOrNull(1)?.trim().orEmpty()
                            if (svcName.isNotEmpty()) {
                                val port = when (svcName) {
                                    "xray", "nginx" -> 443
                                    "tailscaled" -> 41641
                                    "litellm" -> 4000
                                    "ollama" -> 11434
                                    else -> 0
                                }
                                services.add(
                                    NodeService(
                                        name = svcName,
                                        category = "Systemd Daemon",
                                        status = parts.getOrNull(2)?.trim().orEmpty().ifEmpty { "ACTIVE" },
                                        port = port,
                                        details = "Verified via systemctl is-active"
                                    )
                                )
                            }
                        }
                    }
                    "UFW" -> {
                        NodeTelemetryParser.parseUfwStatus(line.substringAfter("UFW|", ""))?.let { (st, rules) ->
                            ufwStatus = st
                            hasUfwAnswer = true
                            ufwRules.addAll(rules)
                        }
                    }
                    "OCI_META" -> {
                        val jsonStr = line.substringAfter("OCI_META|", "").trim()
                        if (jsonStr.isNotEmpty()) {
                            ociInfo = parseOciMeta(jsonStr)
                        }
                    }
                }
            }

            node.copy(
                architecture = arch,
                kernel = kernel,
                status = "online",
                resources = NodeResources(
                    load = load,
                    memoryAvailableMb = if (memoryTotalMb > 0 && memMb >= 0) memMb.coerceAtMost(memoryTotalMb) else memMb,
                    diskFree = diskFree,
                    dockerContainers = containers.count {
                        it.status.contains("Up", ignoreCase = true) || it.status.contains("RUNNING", ignoreCase = true)
                    },
                    uptime = uptime,
                    swapUsedMb = swapUsedMb,
                    swapTotalMb = swapTotalMb,
                    failedServicesCount = failedServicesCount,
                    failedSshLogins = failedSshLogins,
                    rebootRequired = rebootRequired,
                    cpuPercent = NodeTelemetryParser.clampPercent(cpuPercent),
                    cpuCores = cpuCores,
                    memoryTotalMb = memoryTotalMb,
                    diskUsedPercent = if (diskUsedPercent >= 0) diskUsedPercent.coerceIn(0, 100) else -1,
                    temperatureC = temperatureC,
                    netRxBytesPerSec = netRxBps,
                    netTxBytesPerSec = netTxBps,
                    probedAtMs = System.currentTimeMillis(),
                    ufwStatus = ufwStatus,
                    ufwRules = if (hasUfwAnswer) ufwRules else node.resources.ufwRules
                ),
                networkSpeed = run {
                    val ping = NodePing.measure(node)
                    node.networkSpeed.copy(
                        pingMs = ping.ms,
                        lastMeasuredRoute = ping.route ?: node.networkSpeed.lastMeasuredRoute.ifBlank { "Auto" },
                        vpnStatus = "SSH Telemetry Verified",
                        proxyMode = node.roles.firstOrNull() ?: "Node"
                    )
                },
                containers = containers,
                services = services,
                ociCloudInfo = if (ociInfo.isOci) ociInfo else node.ociCloudInfo
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: SshConnectionManager.SshBackoffException) {
            val (tcpOpen, tcpPingMs, routeLabel) = RealNetworkProbeEngine.probeBestRoute(node, 2000)
            node.copy(
                status = if (tcpOpen) "online" else "offline",
                networkSpeed = node.networkSpeed.copy(
                    pingMs = if (tcpOpen && tcpPingMs > 0) tcpPingMs.toInt() else node.networkSpeed.pingMs,
                    lastMeasuredRoute = if (tcpOpen) routeLabel else node.networkSpeed.lastMeasuredRoute,
                    vpnStatus = if (tcpOpen) "Online (SSH cooldown)" else "Probe Error: ${e.localizedMessage ?: e.javaClass.simpleName}"
                )
            )
        } catch (e: Exception) {
            node.copy(
                status = "offline",
                networkSpeed = node.networkSpeed.copy(
                    vpnStatus = "Probe Error: ${e.localizedMessage ?: e.javaClass.simpleName}"
                )
            )
        }
    }

    /**
     * CPU busy % between two `/proc/stat` "cpu" lines (user nice system idle iowait irq softirq steal ...).
     * Idle time includes iowait. Returns null for malformed input or a zero-length interval.
     */
    internal fun cpuPercentBetween(first: String?, second: String?): Double? {
        fun parse(line: String?): LongArray? {
            val fields = line?.trim()?.split(WHITESPACE_REGEX) ?: return null
            if (fields.firstOrNull() != "cpu" || fields.size < 5) return null
            val limit = minOf(fields.size - 1, 8)
            val result = LongArray(limit)
            for (i in 0 until limit) {
                result[i] = fields[i + 1].toLongOrNull() ?: return null
            }
            return result
        }
        val a = parse(first) ?: return null
        val b = parse(second) ?: return null
        if (a.size != b.size) return null
        val idleA = a[3] + (if (a.size > 4) a[4] else 0L)
        val idleB = b[3] + (if (b.size > 4) b[4] else 0L)
        val totalDelta = b.sum() - a.sum()
        if (totalDelta <= 0) return null
        val busy = 1.0 - (idleB - idleA).toDouble() / totalDelta
        return (busy * 100.0).coerceIn(0.0, 100.0)
    }

    /** Sysfs reports millidegrees (45000); some drivers report whole degrees (45). */
    internal fun parseTemperatureC(raw: String?): Double? =
        NodeTelemetryParser.parseThermalCelsius(raw)

    internal fun parseOciMeta(jsonStr: String): OciCloudInfo =
        NodeTelemetryParser.parseOciMeta(jsonStr)

    /** Checks all [nodes]. [onChecked] gets each one as soon as it is known; one that seems gone gets a second try first. */
    suspend fun refreshAllNodesLive(nodes: List<FleetNode>, onChecked: (FleetNode) -> Unit = {}): List<FleetNode> =
        checkAll(nodes, isConnected = { SshEngine.connectionStatus(it)?.state == SshConnectionManager.State.CONNECTED }, onChecked = onChecked) {
            refreshNodeTelemetry(it)
        }

    internal suspend fun checkAll(
        nodes: List<FleetNode>,
        isConnected: (FleetNode) -> Boolean,
        onChecked: (FleetNode) -> Unit,
        waitMs: Long = OutagePolicy.SECOND_TRY_AFTER_MS,
        checkOne: suspend (FleetNode) -> FleetNode
    ): List<FleetNode> {
        suspend fun check(node: FleetNode) = foregroundProbeSemaphore.withPermit { withContext(Dispatchers.IO) { checkOne(node) } }
        // The quick answers first: open sessions, then nodes that were there last time. A dead one takes up to 13 seconds
        val inOrder = nodes.sortedBy { if (isConnected(it)) 0 else if (it.status.equals("online", ignoreCase = true)) 1 else 2 }
        val checked = coroutineScope {
            inOrder.map { node ->
                async(start = CoroutineStart.UNDISPATCHED) {
                    check(node).also { if (!OutagePolicy.needsSecondTry(node, it)) onChecked(it) }
                }
            }.awaitAll()
        }.associateBy { it.hostname.lowercase() }
        return OutagePolicy.withSecondTry(nodes, nodes.map { checked[it.hostname.lowercase()] ?: it }, waitMs) { node -> check(node).also(onChecked) }
    }

    private fun isOutOfReach(node: FleetNode): Boolean {
        val context = SshRuntimeContext.appContext ?: return false
        val addresses = SshEngine.candidateHostsForNode(node)
        return OutagePolicy.isOutOfReach(addresses, node.tailscaleIp, hasTailscale = false) && !OutagePolicy.hasTailscale(context)
    }

    /**
     * Computes the post-refresh timestamp and freshness state after a fleet refresh completes.
     * Advances [previousRefreshMs] and marks data as fresh (`true`) ONLY if at least one node
     * actually recorded a newer [NodeResources.probedAtMs] during this refresh; a completely failed
     * offline refresh preserves [previousRefreshMs] and keeps data marked as Cached (`false`).
     */
    fun resolveRefreshState(
        previousRefreshMs: Long,
        updatedNodes: List<FleetNode>,
        wasFreshThisSession: Boolean
    ): Pair<Long, Boolean> = FleetTelemetryMerger.resolveRefreshState(previousRefreshMs, updatedNodes, wasFreshThisSession)

    fun resolveSingleNodeRefreshState(
        previousNodeProbedAtMs: Long,
        updatedNodeProbedAtMs: Long,
        previousFleetRefreshMs: Long,
        wasFreshThisSession: Boolean
    ): Pair<Long, Boolean> = FleetTelemetryMerger.resolveSingleNodeRefreshState(
        previousNodeProbedAtMs, updatedNodeProbedAtMs, previousFleetRefreshMs, wasFreshThisSession
    )

    /**
     * Live Cloudflare DNS verification & auto-upsert across all nodes:
     * 1. Queries Cloudflare Zone API (if reachable) to inspect/upsert missing A records.
     * 2. Performs native DNS resolution fallback and updates each node's CloudflareDnsInfo.
     */
    suspend fun verifyDnsReadOnly(nodes: List<FleetNode>): List<FleetNode> =
        CloudflareDnsClient.verifyDnsReadOnly(nodes)

    suspend fun verifyAndSyncDns(nodes: List<FleetNode>, allNodes: List<FleetNode> = nodes, onProblem: (String) -> Unit = {}): List<FleetNode> =
        CloudflareDnsClient.verifyAndSyncDns(nodes, allNodes, onProblem)

    internal fun parseCloudflareDnsRecordsJson(rawJson: String?): Map<String, String> =
        CloudflareDnsClient.parseDnsRecordsJson(rawJson)

    /**
     * Loads saved nodes merging the built-in catalog nodes (if any), any cached telemetry, and any custom/updated nodes.
     */
    fun loadSavedNodes(context: android.content.Context?): List<FleetNode> {
        val baseNodes = INITIAL_NODES
        if (context == null) return baseNodes

        val prefs = com.opsdeck.app.model.AppContainer.get(context).securityPreferences

        val cachedMap = try {
            val list: List<FleetNode?> = gson.fromJson(prefs.cachedNodesJson, FLEET_NODE_LIST_TYPE) ?: emptyList()
            list.mapNotNull { sanitizeDecodedNode(it) }.associateBy { it.hostname.lowercase() }
        } catch (e: Exception) {
            SafeLog.d("FleetDataRepository", "L603: ${e.javaClass.simpleName}")
            emptyMap()
        }

        val customList = CustomNodeStore.load(prefs)
        val customMap = customList.associateBy { it.hostname.lowercase() }

        val mergedBase = baseNodes.map { base ->
            val key = base.hostname.lowercase()
            val node = customMap[key]?.let { overlayCustomConfig(cachedMap[key], it) } ?: cachedMap[key] ?: base
            val fixup = com.opsdeck.app.config.AppCatalog.current.nodes.tailscaleIpFixups.firstOrNull { f ->
                f.hostname.equals(node.hostname, ignoreCase = true) && f.replacementIp.isNotBlank() &&
                    f.staleIps.any { stale -> stale == node.tailscaleIp || (stale.isBlank() && node.tailscaleIp.isBlank()) }
            }
            if (fixup != null) node.copy(tailscaleIp = fixup.replacementIp) else node
        }
        val baseKeys = BASE_HOSTNAME_KEYS
        val extraCustom = customList
            .filter { it.hostname.lowercase() !in baseKeys }
            .distinctBy { it.hostname.lowercase() }
            .map { custom -> overlayCustomConfig(cachedMap[custom.hostname.lowercase()], custom) }
        return mergedBase + extraCustom
    }

    private fun overlayCustomConfig(cached: FleetNode?, custom: FleetNode): FleetNode =
        FleetTelemetryMerger.overlayCustomConfig(cached, custom)

    internal fun sanitizeDecodedNode(raw: FleetNode?): FleetNode? =
        FleetTelemetryMerger.sanitizeDecodedNode(raw)

    private fun <T : Any> T?.orDefault(default: T): T = this ?: default

    private val persistLock = ReentrantLock()
    private val persistMutex = Mutex()

    fun saveNodesCache(context: android.content.Context?, nodes: List<FleetNode>?) {
        if (context == null || nodes == null) return
        try {
            val serialized = gson.toJson(nodes)
            val prefs = com.opsdeck.app.model.AppContainer.get(context).securityPreferences
            persistLock.withLock {
                prefs.cachedNodesJson = serialized
            }
        } catch (e: Exception) { SafeLog.w("FleetDataRepository", "catch", e) }
    }

    /** Coroutine-friendly non-blocking cache persistence guarded by [persistMutex]. */
    suspend fun saveNodesCacheAsync(context: android.content.Context?, nodes: List<FleetNode>?) {
        if (context == null || nodes == null) return
        withContext(Dispatchers.IO) {
            val serialized = gson.toJson(nodes)
            val prefs = com.opsdeck.app.model.AppContainer.get(context).securityPreferences
            persistMutex.withLock {
                persistLock.withLock {
                    prefs.cachedNodesJson = serialized
                }
            }
        }
    }

    /** Returns true if [hostname] is one of the protected built-in catalog nodes (imported from a seed/config file). */
    fun isBuiltInNode(hostname: String?): Boolean =
        !hostname.isNullOrBlank() && hostname.trim().lowercase() in BASE_HOSTNAME_KEYS

    /**
     * Copies probe telemetry from [refreshed] onto the latest persisted node list (matched by hostname), so a long
     * background/foreground probe never writes back a stale snapshot over edits made while it ran (Re-IP, add/edit).
     * Nodes removed meanwhile stay removed; nodes added meanwhile are kept untouched.
     */
    fun mergeTelemetryIntoLatest(context: android.content.Context?, refreshed: List<FleetNode>): List<FleetNode> {
        if (context == null) return refreshed
        return FleetTelemetryMerger.mergeTelemetry(loadSavedNodes(context), refreshed)
    }

    fun saveCustomNode(context: android.content.Context?, newNode: FleetNode?) {
        if (context == null || newNode == null || newNode.hostname.isBlank()) return
        val prefs = com.opsdeck.app.model.AppContainer.get(context).securityPreferences
        CustomNodeStore.put(prefs, newNode)
    }

    /** Nodes from a file: one that is known gets the values of the file, the others are added. */
    fun importNodes(context: android.content.Context, imported: List<FleetNode>) {
        fun merge(current: List<FleetNode>, added: List<FleetNode>): List<FleetNode> {
            val byName = imported.associateBy { it.hostname.lowercase() }
            val names = current.map { it.hostname.lowercase() }.toSet()
            return current.map { byName[it.hostname.lowercase()] ?: it } + added.filter { it.hostname.lowercase() !in names }
        }
        val prefs = com.opsdeck.app.model.AppContainer.get(context).securityPreferences
        val all = merge(loadSavedNodes(context), imported)
        CustomNodeStore.update(prefs) { nodes -> merge(nodes, imported.filterNot { isBuiltInNode(it.hostname) }) }
        saveNodesCache(context, all)
    }

    /**
     * Removes a user-added custom host from `custom_nodes_json` (and `cached_nodes_json` if it is not one of the
     * built-in (protected) nodes), closes any pooled SSH session to it, and returns the updated node inventory.
     */
    fun removeCustomNode(context: android.content.Context?, hostname: String?): List<FleetNode> {
        if (context == null || hostname.isNullOrBlank()) return loadSavedNodes(context)
        val cleanHost = hostname.trim()
        val prefs = com.opsdeck.app.model.AppContainer.get(context).securityPreferences
        val targetNode = persistLock.withLock {
            var found: FleetNode? = null
            CustomNodeStore.update(prefs) { nodes ->
                found = nodes.find { it.hostname.equals(cleanHost, ignoreCase = true) }
                nodes.filterNot { it.hostname.equals(cleanHost, ignoreCase = true) }
            }
            prefs.removeHostSshOverride(cleanHost)
            prefs.sshServerAddresses.forget(cleanHost)
            if (!isBuiltInNode(cleanHost)) {
                val existingCached = try {
                    gson.fromJson<List<FleetNode?>>(prefs.cachedNodesJson, FLEET_NODE_LIST_TYPE).orEmpty().mapNotNull { sanitizeDecodedNode(it) }
                } catch (e: Exception) {
                    SafeLog.d("FleetDataRepository", "L856: ${e.javaClass.simpleName}")
                    emptyList()
                }
                prefs.cachedNodesJson = gson.toJson(existingCached.filter { !it.hostname.equals(cleanHost, ignoreCase = true) })
                FleetMetricsHistory.removeHost(context, cleanHost)
                FleetCacheAndHistoryStore.removeBenchmarkHistory(context, cleanHost, persistLock)
            }
            found
        }
        // Tear down pooled SSH session outside persistLock so network I/O never stalls repository writes.
        if (targetNode != null) {
            SshConnectionManager.disconnectNode(targetNode, "custom_node_removed")
        }
        return loadSavedNodes(context)
    }

    /**
     * What this phone keeps under the name of a node goes to its new name: charts, speed tests, the startup command and
     * the VPN servers that run on it. Call it before the old name is removed.
     */
    fun moveNodeData(context: android.content.Context?, fromHostname: String, toHostname: String) {
        val oldName = fromHostname.trim()
        val newName = toHostname.trim()
        if (context == null || oldName.isEmpty() || newName.isEmpty() || oldName.equals(newName, ignoreCase = true)) return
        FleetMetricsHistory.renameHost(context, oldName, newName)
        FleetCacheAndHistoryStore.renameBenchmarkHistory(context, oldName, newName, persistLock)
        val prefs = com.opsdeck.app.model.AppContainer.get(context).securityPreferences
        prefs.sshServerAddresses.rename(oldName, newName)
        val commands = HostStartupCommandPolicy.decode(prefs.hostStartupCommandsJson)
        commands[oldName.lowercase()]?.let { command ->
            val moved = HostStartupCommandPolicy.updateForHost(commands - oldName.lowercase(), newName, command)
            prefs.hostStartupCommandsJson = HostStartupCommandPolicy.encode(moved)
        }
        if (prefs.loadVpnSettings().profiles.any { it.nodeHostname.equals(oldName, ignoreCase = true) }) {
            prefs.updateVpnSettings { settings ->
                settings.copy(
                    profiles = settings.profiles.map { if (it.nodeHostname.equals(oldName, ignoreCase = true)) it.copy(nodeHostname = newName) else it }
                )
            }
        }
    }

    fun getBenchmarkHistory(context: android.content.Context?, hostname: String?): List<BenchmarkRecord> =
        FleetCacheAndHistoryStore.getBenchmarkHistory(context, hostname)

    /** All hosts' benchmark history from a single JSON parse (startup used to re-parse it once per node). */
    fun getAllBenchmarkHistory(context: android.content.Context?): Map<String, List<BenchmarkRecord>> =
        FleetCacheAndHistoryStore.getAllBenchmarkHistory(context)

    fun saveBenchmarkRecord(context: android.content.Context?, hostname: String?, record: BenchmarkRecord?) =
        FleetCacheAndHistoryStore.saveBenchmarkRecord(context, hostname, record, persistLock)

    fun saveAiGatewayCache(context: android.content.Context?, status: AiGatewayStatus?) =
        FleetCacheAndHistoryStore.saveAiGatewayCache(context, status)

    internal fun sanitizeAiGatewayStatus(raw: AiGatewayStatus?): AiGatewayStatus =
        FleetCacheAndHistoryStore.sanitizeAiGatewayStatus(raw)

    internal fun sanitizeSslCertInfo(raw: SslCertificateInfo?): SslCertificateInfo? =
        FleetCacheAndHistoryStore.sanitizeSslCertInfo(raw)

    fun getAiGatewayCache(context: android.content.Context?): AiGatewayStatus =
        FleetCacheAndHistoryStore.getAiGatewayCache(context)

    fun saveSslCertificatesCache(context: android.content.Context?, certs: List<SslCertificateInfo>?) =
        FleetCacheAndHistoryStore.saveSslCertificatesCache(context, certs)

    fun getSslCertificatesCache(context: android.content.Context?): List<SslCertificateInfo> =
        FleetCacheAndHistoryStore.getSslCertificatesCache(context)

    private val INITIAL_NODES: List<FleetNode> get() = FleetInventory.INITIAL_NODES
    private val BASE_HOSTNAME_KEYS: Set<String> get() = FleetInventory.BASE_HOSTNAME_KEYS

    fun getInitialNodes(): List<FleetNode> = INITIAL_NODES

    suspend fun migrateNodeIp(
        context: android.content.Context,
        node: FleetNode,
        newIpRaw: String,
        targetType: IpTargetType,
        updateCloudflareDns: Boolean = true,
        regenerateProxyConfig: Boolean = true,
        verifyRemoteConnectivity: Boolean = true,
        updateTailscaleDerpMap: Boolean = false,
        onStepProgress: (stepIndex: Int, stepName: String, success: Boolean, detail: String) -> Unit = { _, _, _, _ -> }
    ): NodeMigrationResult = NodeIpMigrationUseCase.execute(
        context = context,
        node = node,
        newIpRaw = newIpRaw,
        targetType = targetType,
        updateCloudflareDns = updateCloudflareDns,
        regenerateProxyConfig = regenerateProxyConfig,
        verifyRemoteConnectivity = verifyRemoteConnectivity,
        updateTailscaleDerpMap = updateTailscaleDerpMap,
        onStepProgress = onStepProgress
    )

    internal fun replaceHostInProxyUri(rawUri: String, oldIp: String, newIp: String): String? =
        NodeIpMigrationUseCase.replaceHostInProxyUri(rawUri, oldIp, newIp)

    internal fun syncVpnProfilesForIpMigration(
        context: android.content.Context,
        nodeHostname: String,
        oldIp: String,
        newIp: String
    ): NodeIpMigrationUseCase.VpnIpSyncOutcome =
        NodeIpMigrationUseCase.syncVpnProfilesForIpMigration(context, nodeHostname, oldIp, newIp)
}
