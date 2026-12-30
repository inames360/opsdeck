package com.opsdeck.app.model

import android.content.Context
import com.opsdeck.app.vpn.usesTrafficRoutes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * Cohesive use case for migrating a [FleetNode]'s Public or Tailscale IP address:
 * validates format, evicts stale SSH sessions, persists to both cache and custom inventory,
 * updates Cloudflare A-records, probes connectivity, syncs linked VPN profiles (and reconnects
 * if active), and optionally syncs Tailscale `derpMap` IPv4 for DERP relays.
 */
object NodeIpMigrationUseCase {

    data class VpnIpSyncOutcome(
        val uriUpdatedCount: Int = 0,
        val latencyResetCount: Int = 0,
        val reconnectedActiveTunnel: Boolean = false
    )

    suspend fun execute(
        context: Context,
        node: FleetNode,
        newIpRaw: String,
        targetType: IpTargetType,
        updateCloudflareDns: Boolean = true,
        regenerateProxyConfig: Boolean = true,
        verifyRemoteConnectivity: Boolean = true,
        updateTailscaleDerpMap: Boolean = false,
        onStepProgress: (stepIndex: Int, stepName: String, success: Boolean, detail: String) -> Unit = { _, _, _, _ -> }
    ): NodeMigrationResult = withContext(Dispatchers.IO) {
        val steps = mutableListOf<MigrationStepResult>()
        fun recordStep(name: String, ok: Boolean, detail: String): MigrationStepResult {
            val res = MigrationStepResult(steps.size + 1, name, ok, detail)
            steps.add(res)
            onStepProgress(res.stepIndex, name, ok, detail)
            return res
        }

        val newIp = newIpRaw.trim()

        // 1. IP Format Validation
        if (!IpAddressValidator.isValidIp(newIp)) {
            recordStep("IP Format Validation", false, "Invalid IPv4/IPv6 address format: '$newIp'")
            return@withContext NodeMigrationResult(
                success = false,
                updatedNode = node,
                steps = steps,
                summaryMessage = "Migration aborted: Invalid IP format."
            )
        }

        val oldIp = if (targetType == IpTargetType.PUBLIC_IP) node.publicIp else node.tailscaleIp
        if (oldIp.equals(newIp, ignoreCase = true)) {
            recordStep("IP Change Check", false, "New IP is identical to current ${targetType.label} ($oldIp).")
            return@withContext NodeMigrationResult(
                success = false,
                updatedNode = node,
                steps = steps,
                summaryMessage = "Migration aborted: IP address unchanged."
            )
        }
        recordStep("IP Validation", true, "Validated $newIp (${targetType.label}). Previous: $oldIp")
        // DNS, VPN servers and the relay map hold the IP, also when the node was added by its domain. Ask before DNS changes.
        val oldServerIp = if (targetType == IpTargetType.PUBLIC_IP) node.currentPublicIp().ifBlank { oldIp } else oldIp
        var isOldDomainUpdated = false

        // 2. SSH Session Eviction & State Update
        SshConnectionManager.disconnectNode(node, "ip_migration_from_$oldIp")

        val resetNetworkSpeed = node.networkSpeed.copy(
            pingMs = -1,
            vpnStatus = "Unverified"
        )
        var updatedNode = if (targetType == IpTargetType.PUBLIC_IP) {
            val updatedDns = if (node.cloudflareDns.record.isNotBlank() &&
                !node.cloudflareDns.dnsIp.equals(newIp, ignoreCase = true)
            ) {
                node.cloudflareDns.copy(status = "mismatch")
            } else {
                node.cloudflareDns
            }
            node.copy(
                publicIp = newIp,
                cloudflareDns = updatedDns,
                networkSpeed = resetNetworkSpeed,
                status = "unprobed"
            )
        } else {
            node.copy(
                tailscaleIp = newIp,
                networkSpeed = resetNetworkSpeed,
                status = "unprobed"
            )
        }
        recordStep("SSH Session Eviction & State Update", true, "Evicted old SSH session for $oldIp. Node IP updated locally.")

        ensureActive()

        // 3. Persistence (update both cachedNodesJson and customNodesJson if present so restart never reverts)
        val currentNodes = FleetDataRepository.loadSavedNodes(context)
        var updatedNodesList = currentNodes.map {
            if (it.hostname.equals(node.hostname, ignoreCase = true)) updatedNode else it
        }
        persistMigratedNode(context, updatedNode, updatedNodesList)
        recordStep("Persistence", true, "Persisted updated node inventory to local cache.")

        // 4. Optional Cloudflare DNS Propagation
        ensureActive()
        if (updateCloudflareDns && targetType == IpTargetType.PUBLIC_IP && node.cloudflareDns.record.isNotBlank()) {
            val cfRecordName = node.cloudflareDns.record.trim()
            val upsertRes = CloudflareDnsClient.upsertARecord(
                recordName = cfRecordName,
                ipAddress = newIp,
                proxied = node.cloudflareDns.proxied,
                previousIp = oldServerIp
            )
            if (upsertRes is CloudflareDnsClient.DnsUpsertResult.Success) {
                isOldDomainUpdated = cfRecordName.equals(oldIp.trim(), ignoreCase = true)
                updatedNode = updatedNode.copy(
                    cloudflareDns = updatedNode.cloudflareDns.copy(
                        status = "match",
                        dnsIp = newIp
                    )
                )
                updatedNodesList = updatedNodesList.map {
                    if (it.hostname.equals(updatedNode.hostname, ignoreCase = true)) updatedNode else it
                }
                persistMigratedNode(context, updatedNode, updatedNodesList)
                val dupNote = if (upsertRes.duplicateCount > 0) {
                    " Note: ${upsertRes.duplicateCount} other record(s) for '$cfRecordName' exist and were left untouched. Check them in Cloudflare."
                } else {
                    ""
                }
                val verb = if (upsertRes.created) "Created" else "Updated"
                recordStep("Cloudflare DNS Propagation", true, "$verb A-record '$cfRecordName' -> $newIp via Cloudflare API v4 and synced local DNS status.$dupNote")
            } else {
                val reason = (upsertRes as? CloudflareDnsClient.DnsUpsertResult.Failed)?.reason.orEmpty()
                recordStep("Cloudflare DNS Propagation", false, "Failed updating Cloudflare A-record '$cfRecordName': ${reason.ifBlank { "unknown error" }}")
            }
        } else if (updateCloudflareDns) {
            recordStep("Cloudflare DNS Propagation", true, "Cloudflare DNS update skipped (no record configured or Tailscale IP migration).")
        }

        // 5. Optional Remote Verification
        ensureActive()
        var finalNode = updatedNode
        if (verifyRemoteConnectivity) {
            try {
                val refreshed = FleetDataRepository.refreshNodeTelemetry(updatedNode)
                finalNode = refreshed
                if (sshDataArrived(updatedNode, refreshed)) {
                    recordStep("Remote Probe & SSH Handshake", true, "SSH connected on $newIp:${refreshed.sshPort}. Ping: ${refreshed.networkSpeed.pingMs} ms")
                } else if (refreshed.status.equals("online", ignoreCase = true)) {
                    // "Online" also means that the port is open and the login was refused, as on somebody else's server
                    recordStep("Remote Probe & SSH Handshake", false, "Saved, but the SSH login did not work on $newIp:${refreshed.sshPort} (${refreshed.networkSpeed.vpnStatus}). Check that this is the right address.")
                } else {
                    recordStep("Remote Probe & SSH Handshake", false, "Host unprobed or unreachable on new IP $newIp (${refreshed.networkSpeed.vpnStatus})")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                recordStep("Remote Probe & SSH Handshake", false, "SSH/Ping probe failed: ${e.localizedMessage}")
            }
        } else {
            recordStep("Remote Verification", true, "Skipped live remote probe per request.")
        }

        ensureActive()
        val finalNodesList = updatedNodesList.map {
            if (it.hostname.equals(finalNode.hostname, ignoreCase = true)) finalNode else it
        }
        persistMigratedNode(context, finalNode, finalNodesList)
        FleetMetricsHistory.record(context, listOf(finalNode), forcePersist = true)

        // 6. Sync Saved VPN Profiles & Active Tunnel on Public IP Change
        ensureActive()
        if (regenerateProxyConfig && targetType == IpTargetType.PUBLIC_IP) {
            val syncOutcome = syncVpnProfilesForIpMigration(
                context = context,
                nodeHostname = node.hostname,
                oldIp = oldServerIp,
                newIp = newIp,
                // Servers that use the domain keep it when its record leads to the new IP now
                oldDomain = oldIp.takeUnless { isOldDomainUpdated }.orEmpty()
            )
            val detail = when {
                syncOutcome.uriUpdatedCount > 0 && syncOutcome.reconnectedActiveTunnel ->
                    "Updated ${syncOutcome.uriUpdatedCount} VPN profile URI(s) ($oldIp -> $newIp) and reconnected active VPN tunnel."
                syncOutcome.uriUpdatedCount > 0 ->
                    "Updated ${syncOutcome.uriUpdatedCount} VPN profile URI(s) ($oldIp -> $newIp) and cleared stale latency."
                syncOutcome.latencyResetCount > 0 ->
                    "Cleared stale latency on ${syncOutcome.latencyResetCount} domain-backed VPN profile(s) for ${node.hostname}."
                else ->
                    "No saved VPN profiles dialed $oldServerIp directly."
            }
            recordStep("VPN Profile & Proxy Sync", true, detail)
        }

        // 7. Optional Tailscale DERP Map IPv4 Sync (for DERP relay nodes)
        ensureActive()
        if (targetType == IpTargetType.PUBLIC_IP && TailscaleAclClient.isDerpNode(node)) {
            if (updateTailscaleDerpMap) {
                val tsSettings = AppContainer.get(context).securityPreferences.loadTailscaleApiSettings()
                val tsRes = TailscaleAclClient.autoUpdateDerpMapIp(
                    settings = tsSettings,
                    node = node,
                    oldIp = oldServerIp,
                    newIp = newIp
                )
                tsRes.onSuccess { msg ->
                    recordStep("Tailscale derpMap Sync", true, msg)
                }.onFailure { err ->
                    recordStep(
                        "Tailscale derpMap Sync",
                        false,
                        "Auto-update failed: ${err.localizedMessage ?: "Unknown error"} — update derpMap IPv4 manually to $newIp."
                    )
                }
            } else {
                recordStep(
                    "Tailscale derpMap Reminder",
                    true,
                    "Manual action needed: update ${node.hostname} IPv4 in Tailscale Admin derpMap to $newIp."
                )
            }
        }

        val aiHosts = com.opsdeck.app.config.AppCatalog.current.aiGateway.let { listOf(it.liteLlm.hostname, it.ollama.hostname) }.filter { it.isNotBlank() }
        if (aiHosts.any { node.hostname.equals(it, ignoreCase = true) }) {
            try {
                val newAiStatus = AiGatewayProbeEngine.probeAiGatewayHealth(finalNodesList, context)
                FleetDataRepository.saveAiGatewayCache(context, newAiStatus)
                recordStep("AI Gateway Refresh", true, "Refreshed AI Gateway cache for ${node.hostname}.")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                SafeLog.w("NodeIpMigrationUseCase", "aiGatewayRefresh", e)
            }
        }

        NodeMigrationResult(
            success = steps.all { it.success },
            updatedNode = finalNode,
            steps = steps,
            summaryMessage = "Re-IP completed for ${finalNode.hostname} ($oldIp -> $newIp)."
        )
    }

    /** Only an answer over SSH sets a new time; an open port alone does not. */
    internal fun sshDataArrived(before: FleetNode, after: FleetNode): Boolean =
        after.status.equals("online", ignoreCase = true) && after.resources.probedAtMs > before.resources.probedAtMs

    private fun persistMigratedNode(
        context: Context,
        migratedNode: FleetNode,
        allNodes: List<FleetNode>
    ) {
        FleetDataRepository.saveNodesCache(context, allNodes)
        val prefs = AppContainer.get(context).securityPreferences
        val existingCustom = try {
            FleetDataRepository.gson.fromJson<List<FleetNode?>>(prefs.customNodesJson, FleetDataRepository.FLEET_NODE_LIST_TYPE)
                .orEmpty()
                .mapNotNull { FleetDataRepository.sanitizeDecodedNode(it) }
        } catch (e: Exception) {
            SafeLog.d("NodeIpMigrationUseCase", "L253: ${e.javaClass.simpleName}")
            emptyList()
        }
        val updatedCustom = existingCustom.filter {
            !it.hostname.equals(migratedNode.hostname, ignoreCase = true)
        } + migratedNode
        prefs.customNodesJson = FleetDataRepository.gson.toJson(updatedCustom)
    }

    internal fun replaceHostInProxyUri(rawUri: String, oldIp: String, newIp: String): String? {
        val cleanOld = oldIp.trim()
        val cleanNew = newIp.trim()
        if (cleanOld.isEmpty() || cleanNew.isEmpty() || cleanOld.equals(cleanNew, ignoreCase = true)) return null
        val parsed = com.opsdeck.app.vpn.XrayConfigBuilder.parseProxyUri(rawUri) ?: return null
        if (!parsed.address.trim().equals(cleanOld, ignoreCase = true)) return null
        return com.opsdeck.app.vpn.XrayConfigBuilder.buildProxyUri(parsed.copy(address = cleanNew))
    }

    internal fun syncVpnProfilesForIpMigration(
        context: Context,
        nodeHostname: String,
        oldIp: String,
        newIp: String,
        oldDomain: String = ""
    ): VpnIpSyncOutcome {
        val cleanOld = oldIp.trim()
        val cleanNew = newIp.trim()
        if (cleanOld.isEmpty() || cleanNew.isEmpty()) return VpnIpSyncOutcome()

        val prefs = AppContainer.get(context).securityPreferences
        var uriUpdated = 0
        var latencyReset = 0
        val updatedProfileIds = mutableSetOf<String>()

        prefs.updateVpnSettings { settings ->
            val nextProfiles = settings.profiles.map { profile ->
                val replacedUri = replaceHostInProxyUri(profile.vlessUri, cleanOld, cleanNew)
                    ?: replaceHostInProxyUri(profile.vlessUri, oldDomain, cleanNew)
                val cdnMatchesOld = profile.cdnAddressOverride.trim().equals(cleanOld, ignoreCase = true)
                val hostLinked = profile.nodeHostname.equals(nodeHostname, ignoreCase = true)

                when {
                    replacedUri != null || cdnMatchesOld -> {
                        uriUpdated++
                        updatedProfileIds.add(profile.id)
                        profile.copy(
                            vlessUri = replacedUri ?: profile.vlessUri,
                            cdnAddressOverride = if (cdnMatchesOld) cleanNew else profile.cdnAddressOverride,
                            lastRealDelayMs = com.opsdeck.app.vpn.VpnServerSwitchEngine.DELAY_UNTESTED,
                            lastDelayCheckedAtMs = 0L
                        )
                    }
                    hostLinked -> {
                        latencyReset++
                        profile.copy(
                            lastRealDelayMs = com.opsdeck.app.vpn.VpnServerSwitchEngine.DELAY_UNTESTED,
                            lastDelayCheckedAtMs = 0L
                        )
                    }
                    else -> profile
                }
            }
            if (uriUpdated > 0 || latencyReset > 0) {
                settings.copy(profiles = nextProfiles)
            } else {
                settings
            }
        }

        var reconnected = false
        if (updatedProfileIds.isNotEmpty()) {
            val vpnSnap = com.opsdeck.app.vpn.OpsDeckVpnService.state.value
            val activeId = vpnSnap.activeProfileId
            val isRunning = vpnSnap.state == com.opsdeck.app.vpn.VpnConnectionState.CONNECTED ||
                vpnSnap.state == com.opsdeck.app.vpn.VpnConnectionState.CONNECTING
            // With different routes the running core also holds the old address of servers that only a route uses
            val isInUse = activeId in updatedProfileIds ||
                (prefs.loadVpnSettings().usesTrafficRoutes && activeId != com.opsdeck.app.vpn.OpsDeckVpnService.PROFILE_ID_ADBLOCK_ONLY)
            if (isRunning && activeId != null && isInUse) {
                try {
                    com.opsdeck.app.vpn.OpsDeckVpnService.startVpn(
                        context = context,
                        profileId = activeId,
                        honorSwitchRule = false
                    )
                    reconnected = true
                } catch (e: Exception) {
                    SafeLog.w("NodeIpMigrationUseCase", "VPN reconnect after Re-IP failed", e)
                }
            }
        }

        return VpnIpSyncOutcome(
            uriUpdatedCount = uriUpdated,
            latencyResetCount = latencyReset,
            reconnectedActiveTunnel = reconnected
        )
    }
}

object IpAddressValidator {
    private val IPV4_REGEX = Regex(
        "^(?:(?:25[0-5]|2[0-4][0-9]|[01]?[0-9][0-9]?)\\.){3}(?:25[0-5]|2[0-4][0-9]|[01]?[0-9][0-9]?)$"
    )

    fun isValidIpv4(ip: String): Boolean = ip.trim().matches(IPV4_REGEX)

    private fun isValidIpv4Tuple(candidate: String): Boolean {
        val parts = candidate.split('.')
        if (parts.size != 4) return false
        return parts.all { part ->
            if (part.isEmpty() || !part.all(Char::isDigit)) return@all false
            if (part.length > 1 && part.startsWith('0')) return@all false
            (part.toIntOrNull() ?: -1) in 0..255
        }
    }

    private fun isValidHextet(group: String): Boolean =
        group.length in 1..4 && group.all { ch ->
            ch in '0'..'9' || ch in 'a'..'f' || ch in 'A'..'F'
        }

    fun isValidIpv6(ip: String): Boolean {
        val clean = ip.trim()
        if (clean.isBlank()) return false
        if (clean.any { it.isWhitespace() } || clean.contains('%') || clean.contains('[') || clean.contains(']')) {
            return false
        }
        if (clean.contains(":::")) return false
        val doubleColonIndex = clean.indexOf("::")
        if (doubleColonIndex >= 0) {
            if (clean.indexOf("::", doubleColonIndex + 2) >= 0) return false
            val left = clean.substring(0, doubleColonIndex)
            val right = clean.substring(doubleColonIndex + 2)
            if (left.startsWith(':') || left.endsWith(':') || right.startsWith(':') || right.endsWith(':')) {
                return false
            }
            val leftGroups = if (left.isEmpty()) emptyList() else left.split(':')
            val rightGroups = if (right.isEmpty()) emptyList() else right.split(':')
            if (!leftGroups.all(::isValidHextet)) return false
            val hasIpv4Suffix = rightGroups.isNotEmpty() && rightGroups.last().contains('.')
            val rightHexGroups = if (hasIpv4Suffix) rightGroups.dropLast(1) else rightGroups
            if (!rightHexGroups.all(::isValidHextet)) return false
            if (hasIpv4Suffix && !isValidIpv4Tuple(rightGroups.last())) return false
            val totalSlots = leftGroups.size + rightHexGroups.size + if (hasIpv4Suffix) 2 else 0
            return totalSlots <= 7
        }
        if (clean.startsWith(':') || clean.endsWith(':')) return false
        val groups = clean.split(':')
        val hasIpv4Suffix = groups.last().contains('.')
        val hexGroups = if (hasIpv4Suffix) groups.dropLast(1) else groups
        if (!hexGroups.all(::isValidHextet)) return false
        if (hasIpv4Suffix && !isValidIpv4Tuple(groups.last())) return false
        val totalSlots = hexGroups.size + if (hasIpv4Suffix) 2 else 0
        return totalSlots == 8
    }

    fun isValidIp(ip: String): Boolean = isValidIpv4(ip) || isValidIpv6(ip)
}

enum class IpTargetType(val label: String) {
    PUBLIC_IP("Public IP"),
    TAILSCALE_IP("Tailscale IP")
}

data class MigrationStepResult(
    val stepIndex: Int,
    val stepName: String,
    val success: Boolean,
    val detail: String
)

data class NodeMigrationResult(
    val success: Boolean,
    val updatedNode: FleetNode,
    val steps: List<MigrationStepResult>,
    val summaryMessage: String
)
