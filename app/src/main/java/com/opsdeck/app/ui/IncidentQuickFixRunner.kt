package com.opsdeck.app.ui

import com.opsdeck.app.model.SshCommands
import android.content.Context
import com.opsdeck.app.model.AppContainer
import com.opsdeck.app.model.FleetAlert
import com.opsdeck.app.model.FleetMetricsHistory
import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.model.SshCommandCatalog
import com.opsdeck.app.ui.components.OUT_OF_REACH_TEXT
import com.opsdeck.app.ui.components.isOutOfReach
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Executes Incident Triage Quick-Fix actions extracted out of [MainScreen] to keep Compose UI lean.
 */
internal object IncidentQuickFixRunner {

    suspend fun execute(
        alert: FleetAlert,
        target: FleetNode,
        context: Context,
        currentNodes: () -> List<FleetNode>,
        onOpenNode: (FleetNode) -> Unit,
        onOpenSsl: () -> Unit,
        onUpdateNode: (FleetNode) -> Unit,
        onReplaceNodes: (List<FleetNode>) -> Unit,
        onDismissAlert: (String) -> Unit,
        onOpenTerminal: (FleetNode) -> Unit
    ): String {
        val gateways = AppContainer.get(context)
        return when (alert.quickFixAction) {
            "Open Terminal", "Check Node" -> {
                onOpenTerminal(target)
                "Opened SSH terminal for ${target.hostname}."
            }
            "Open Node" -> {
                onOpenNode(target)
                "Opened node details for ${target.hostname}."
            }
            "Preview Renew" -> {
                onOpenSsl()
                "Opened TLS certificate inspector for ${target.hostname}."
            }
            "Ping Node" -> {
                gateways.sshSession.clearNetworkBackoff(target)
                val refreshed = gateways.fleetRepository.refreshNodeTelemetry(target)
                onUpdateNode(refreshed)
                if (refreshed.status.equals("online", ignoreCase = true)) {
                    "Re-probed ${target.hostname}: ONLINE (${refreshed.networkSpeed.pingMs} ms)"
                } else if (refreshed.isOutOfReach) {
                    "${target.hostname}: $OUT_OF_REACH_TEXT"
                } else {
                    "Re-probed ${target.hostname}: Still offline (${refreshed.networkSpeed.vpnStatus})"
                }
            }
            "Clear Cache" -> {
                val res = gateways.sshTransportGateway.execute(
                    target,
                    SshCommandCatalog.CLEAR_KERNEL_CACHE,
                    6000L,
                    context
                ).toLegacyString()
                val refreshed = gateways.fleetRepository.refreshNodeTelemetry(target)
                onUpdateNode(refreshed)
                // An alert can also come from the history, which would still end with the full memory
                if (refreshed.resources.probedAtMs > target.resources.probedAtMs) {
                    withContext(Dispatchers.IO) { FleetMetricsHistory.record(context, listOf(refreshed)) }
                }
                if (!res.startsWith("ERROR:")) {
                    "Cleared kernel pagecache on ${target.hostname}. Free RAM: ${refreshed.resources.memoryAvailableMb} MB"
                } else {
                    "Clear Cache on ${target.hostname}: $res"
                }
            }
            "View Processes" -> {
                val cmd = SshCommandCatalog.processesOrFailedUnits(alert.id.startsWith("failed_svc_"))
                val psOut = gateways.sshTransportGateway.execute(target, cmd, 5000L, context).toLegacyString()
                if (alert.id.startsWith("failed_svc_")) {
                    "Failed Systemd Units on ${target.hostname}:\n$psOut"
                } else {
                    "Top CPU Processes on ${target.hostname}:\n$psOut"
                }
            }
            "Disk Usage" -> {
                val duOut = gateways.sshTransportGateway.execute(target, SshCommandCatalog.DISK_USAGE, 45_000L, context).toLegacyString()
                "Disk usage on ${target.hostname}:\n$duOut"
            }
            "Reboot Node" -> {
                val res = gateways.sshTransportGateway.execute(target, SshCommands.SAFE_REBOOT_COMMAND, 6000L, context).toLegacyString()
                if (!res.startsWith("ERROR:")) {
                    gateways.sshSession.disconnectNode(target, "quickfix_reboot")
                    val offlineNode = target.copy(
                        status = "offline",
                        resources = target.resources.copy(rebootRequired = false)
                    )
                    onUpdateNode(offlineNode)
                    withContext(Dispatchers.IO) {
                        val merged = gateways.fleetInventoryStore.loadNodes(context).map { n ->
                            if (n.hostname.equals(target.hostname, ignoreCase = true)) offlineNode else n
                        }
                        gateways.fleetInventoryStore.saveCache(context, merged)
                    }
                    "Triggered kernel reboot on ${target.hostname}."
                } else {
                    "Reboot failed on ${target.hostname}: $res"
                }
            }
            "Sync UFW" -> {
                val res = gateways.sshTransportGateway.execute(target, SshCommandCatalog.RELOAD_UFW, 6000L, context).toLegacyString()
                val refreshed = gateways.fleetRepository.refreshNodeTelemetry(target)
                onUpdateNode(refreshed)
                if (!res.startsWith("ERROR:")) {
                    // The count of failed logins stays, so only the snooze says that this was looked at
                    onDismissAlert(alert.id)
                    "Reloaded firewall rules on ${target.hostname}."
                } else {
                    "Sync UFW on ${target.hostname}: $res"
                }
            }
            "Sync DNS" -> {
                // Only the node of this alert: a check with a token also writes the record
                var problem: String? = null
                val checked = gateways.fleetRepository.verifyAndSyncDns(listOf(target), allNodes = currentNodes()) { problem = it }
                val merged = FleetStateReducer.withDnsResults(currentNodes(), checked)
                onReplaceNodes(merged)
                withContext(Dispatchers.IO) { gateways.fleetInventoryStore.saveCache(context, merged) }
                val updatedTarget = checked.firstOrNull()
                problem
                    ?: "Resolved ${target.cloudflareDns.record} ➔ ${updatedTarget?.cloudflareDns?.dnsIp ?: "Unresolved"} (${updatedTarget?.cloudflareDns?.status ?: "missing"})"
            }
            else -> {
                val refreshed = gateways.fleetRepository.refreshNodeTelemetry(target)
                onUpdateNode(refreshed)
                "Refreshed ${target.hostname} (${refreshed.status})"
            }
        }
    }
}
