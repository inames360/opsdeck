package com.opsdeck.app.model

import com.opsdeck.app.config.AppCatalog

/**
 * Pure, stateless telemetry merge, refresh-state resolution, and JSON-decoded node sanitization
 * extracted from [FleetDataRepository].
 */
object FleetTelemetryMerger {

    /**
     * Resolves updated fleet refresh state (`lastFleetRefreshMs` and `isLiveRefreshedThisSession`).
     * Only a probe that actually refreshed at least one node advances the timestamp; a failed or
     * offline refresh preserves [previousRefreshMs] and keeps data marked as Cached (`false`).
     */
    fun resolveRefreshState(
        previousRefreshMs: Long,
        updatedNodes: List<FleetNode>,
        wasFreshThisSession: Boolean
    ): Pair<Long, Boolean> {
        val newestProbeMs = updatedNodes.maxOfOrNull { it.resources.probedAtMs } ?: 0L
        return if (newestProbeMs > previousRefreshMs) {
            newestProbeMs to true
        } else {
            previousRefreshMs to wasFreshThisSession
        }
    }

    /**
     * Resolves single-node refresh state (`lastFleetRefreshMs` and `isLiveRefreshedThisSession`)
     * so a failed single-node refresh never falsely promotes `"Cached Data"` to `"Fresh Data"`.
     */
    fun resolveSingleNodeRefreshState(
        previousNodeProbedAtMs: Long,
        updatedNodeProbedAtMs: Long,
        previousFleetRefreshMs: Long,
        wasFreshThisSession: Boolean
    ): Pair<Long, Boolean> {
        return if (updatedNodeProbedAtMs > previousNodeProbedAtMs && updatedNodeProbedAtMs >= previousFleetRefreshMs) {
            updatedNodeProbedAtMs to true
        } else {
            previousFleetRefreshMs to wasFreshThisSession
        }
    }

    /**
     * Custom entries hold the user-owned connection config (IPs, port, user, roles, region, provider),
     * while the nodes cache holds the latest telemetry. Merge both so custom hosts keep refreshed
     * telemetry across restarts and background syncs, while config edits (add/edit/Re-IP) still win.
     */
    fun overlayCustomConfig(cached: FleetNode?, custom: FleetNode): FleetNode {
        if (cached == null) return custom
        return cached.copy(
            hostname = custom.hostname,
            tailscaleIp = custom.tailscaleIp,
            publicIp = custom.publicIp,
            oraclePrivateIp = custom.oraclePrivateIp,
            sshPort = custom.sshPort,
            sshUser = custom.sshUser,
            sshAuthMode = custom.sshAuthMode,
            notes = custom.notes,
            wakeOnLanMac = custom.wakeOnLanMac,
            cloudflareDns = if (custom.cloudflareDns.record.isNotBlank()) {
                cached.cloudflareDns.copy(
                    record = custom.cloudflareDns.record,
                    proxied = custom.cloudflareDns.proxied
                )
            } else {
                cached.cloudflareDns
            },
            roles = custom.roles,
            region = custom.region,
            provider = custom.provider
        )
    }

    /**
     * Copies probe telemetry from [refreshed] onto [latest] (matched by hostname), so a long
     * background/foreground probe never writes back a stale snapshot over edits made while it ran
     * (Re-IP, add/edit). Nodes removed meanwhile stay removed; nodes added meanwhile are kept untouched.
     */
    fun mergeTelemetry(latest: List<FleetNode>, refreshed: List<FleetNode>): List<FleetNode> {
        if (latest.isEmpty()) return refreshed
        val byHost = refreshed.associateBy { it.hostname.lowercase() }
        return latest.map { current ->
            val fresh = byHost[current.hostname.lowercase()] ?: return@map current
            if (!current.publicIp.equals(fresh.publicIp, ignoreCase = true) ||
                !current.tailscaleIp.equals(fresh.tailscaleIp, ignoreCase = true)
            ) {
                return@map current
            }
            if (current.resources.probedAtMs > 0L && fresh.resources.probedAtMs in 1L until current.resources.probedAtMs) {
                return@map current
            }
            val mergedDns = if (current.cloudflareDns.record.isBlank() ||
                fresh.cloudflareDns.record.equals(current.cloudflareDns.record, ignoreCase = true)
            ) {
                fresh.cloudflareDns
            } else {
                current.cloudflareDns
            }
            current.copy(
                architecture = fresh.architecture,
                kernel = fresh.kernel,
                resources = fresh.resources,
                networkSpeed = fresh.networkSpeed,
                containers = fresh.containers,
                services = fresh.services,
                cloudflareDns = mergedDns,
                status = fresh.status,
                ociCloudInfo = fresh.ociCloudInfo
            )
        }
    }

    /**
     * Gson bypasses Kotlin null-safety, so JSON cached by an older build can leave "non-null" fields null.
     * Repairs those fields (or drops the entry) so later `.map` / `.lowercase()` calls can't NPE on launch.
     */
    fun sanitizeDecodedNode(raw: FleetNode?): FleetNode? {
        val hostname = raw?.hostname.orDefault("")
        if (raw == null || hostname.isBlank()) return null
        val resources = raw.resources.orDefault(NodeResources())
        val speed = raw.networkSpeed.orDefault(NodeNetworkSpeed())
        val dns = raw.cloudflareDns.orDefault(CloudflareDnsInfo(status = "missing", record = hostname))
        val sanitizedRoute = speed.lastMeasuredRoute.orDefault("Auto")
        val repaired = raw.copy(
            tailscaleIp = raw.tailscaleIp.orDefault(""),
            publicIp = raw.publicIp.orDefault(""),
            oraclePrivateIp = raw.oraclePrivateIp.orDefault("--"),
            region = raw.region.orDefault("custom-region"),
            architecture = raw.architecture.orDefault("--"),
            kernel = raw.kernel.orDefault("--"),
            roles = raw.roles.orDefault(emptyList()).filterNotNull(),
            sshPort = if (raw.sshPort in 1..65535) raw.sshPort else AppCatalog.current.nodes.defaultSshPort,
            sshUser = raw.sshUser.orDefault(AppCatalog.current.nodes.defaultSshUser),
            resources = resources.copy(
                diskFree = resources.diskFree.orDefault("--"),
                uptime = resources.uptime.orDefault("--"),
                ufwStatus = resources.ufwStatus.orDefault("Inactive"),
                ufwRules = resources.ufwRules.orDefault(emptyList()).filterNotNull(),
                cpuPercent = NodeTelemetryParser.clampPercent(resources.cpuPercent),
                diskUsedPercent = if (resources.diskUsedPercent >= 0) resources.diskUsedPercent.coerceIn(0, 100) else -1,
                memoryAvailableMb = if (resources.memoryTotalMb > 0 && resources.memoryAvailableMb >= 0) {
                    resources.memoryAvailableMb.coerceAtMost(resources.memoryTotalMb)
                } else {
                    resources.memoryAvailableMb
                }
            ),
            networkSpeed = speed.copy(
                vpnStatus = speed.vpnStatus.orDefault("Unverified"),
                proxyMode = speed.proxyMode.orDefault("Unverified"),
                lastMeasuredRoute = sanitizedRoute
            ),
            containers = raw.containers.orDefault(emptyList()).filterNotNull().map { c ->
                @Suppress("USELESS_ELVIS")
                DockerContainer(
                    id = c.id ?: "",
                    name = c.name ?: "",
                    image = c.image ?: "",
                    status = c.status ?: "",
                    ports = c.ports ?: "",
                    cpuUsage = c.cpuUsage ?: "",
                    memUsage = c.memUsage ?: ""
                )
            },
            services = raw.services.orDefault(emptyList()).filterNotNull().map { s ->
                @Suppress("USELESS_ELVIS")
                NodeService(
                    name = s.name ?: "",
                    category = s.category ?: "",
                    status = s.status ?: "",
                    port = s.port,
                    details = s.details ?: ""
                )
            },
            cloudflareDns = dns.copy(
                status = dns.status.orDefault("missing"),
                record = dns.record.orDefault(hostname),
                dnsIp = dns.dnsIp.orDefault("")
            ),
            status = raw.status.orDefault("unprobed"),
            provider = raw.provider.orDefault("custom"),
            ociCloudInfo = raw.ociCloudInfo.orDefault(OciCloudInfo()).let { oci ->
                oci.copy(
                    shape = oci.shape.orDefault(""),
                    availabilityDomain = oci.availabilityDomain.orDefault("")
                )
            },
            sshAuthMode = raw.sshAuthMode.orDefault(HostSshAuthMode.GLOBAL_DEFAULT.storageKey),
            notes = raw.notes.orDefault(""),
            wakeOnLanMac = raw.wakeOnLanMac.orDefault("")
        )
        val isCachedPingValid = repaired.networkSpeed.pingMs > 0 &&
            RealNetworkProbeEngine.validatePingSanity(
                repaired,
                repaired.networkSpeed.pingMs.toLong(),
                sanitizedRoute
            )
        return if (isCachedPingValid || repaired.networkSpeed.pingMs == -1) {
            repaired
        } else {
            repaired.copy(networkSpeed = repaired.networkSpeed.copy(pingMs = -1))
        }
    }

    private fun <T : Any> T?.orDefault(default: T): T = this ?: default
}
