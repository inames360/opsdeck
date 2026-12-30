package com.opsdeck.app.ui

import android.content.Context
import com.opsdeck.app.model.AppContainer
import com.opsdeck.app.model.FleetAlert
import com.opsdeck.app.model.FleetMetricsHistory
import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.model.SshResult
import com.opsdeck.app.ops.QuickFix
import com.opsdeck.app.ops.ServerTask
import com.opsdeck.app.ui.components.OUT_OF_REACH_TEXT
import com.opsdeck.app.ui.components.isOutOfReach
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Does what the button of an alert says, and tells in a few words what came out. */
internal object IncidentQuickFixRunner {

    suspend fun execute(
        alert: FleetAlert,
        fix: QuickFix,
        target: FleetNode,
        context: Context,
        currentNodes: () -> List<FleetNode>,
        onOpenNode: (FleetNode) -> Unit,
        onUpdateNode: (FleetNode) -> Unit,
        onDismissAlert: (String) -> Unit
    ): String {
        val gateways = AppContainer.get(context)
        suspend fun run(task: ServerTask): SshResult =
            gateways.sshTransportGateway.execute(target, task.command, task.timeoutMs, context)
        suspend fun checkAgain(): FleetNode = gateways.fleetRepository.refreshNodeTelemetry(target).also(onUpdateNode)
        val name = target.hostname
        return when (fix) {
            QuickFix.OPEN_NODE -> {
                onOpenNode(target)
                "Opened node details for $name."
            }
            // The page opens the list of certificates itself, because a website often has no node of its name
            QuickFix.SHOW_CERTIFICATE -> "Opened TLS certificate inspector for $name."
            QuickFix.CHECK_AGAIN -> {
                gateways.sshSession.clearNetworkBackoff(target)
                val refreshed = checkAgain()
                if (refreshed.status.equals("online", ignoreCase = true)) "Re-probed $name: ONLINE (${refreshed.networkSpeed.pingMs} ms)"
                else if (refreshed.isOutOfReach) "$name: $OUT_OF_REACH_TEXT"
                else "Re-probed $name: Still offline (${refreshed.networkSpeed.vpnStatus})"
            }
            QuickFix.CLEAR_CACHE -> {
                val answer = run(ServerTask.CLEAR_CACHE)
                val refreshed = checkAgain()
                // An alert can also come from the history, which would still end with the full memory
                if (refreshed.resources.probedAtMs > target.resources.probedAtMs) {
                    withContext(Dispatchers.IO) { FleetMetricsHistory.record(context, listOf(refreshed)) }
                }
                if (!answer.isSuccess) "${fix.label} on $name: ${answer.asText()}"
                else "${ServerTask.CLEAR_CACHE.doneText(name)}. Free RAM: ${refreshed.resources.memoryAvailableMb} MB"
            }
            QuickFix.SHOW_PROCESSES -> "Top CPU Processes on $name:\n${run(ServerTask.BUSY_PROCESSES).asText()}"
            QuickFix.SHOW_FAILED_SERVICES -> "Failed Systemd Units on $name:\n${run(ServerTask.FAILED_SERVICES).asText()}"
            QuickFix.SHOW_DISK_USAGE -> "Disk usage on $name:\n${run(ServerTask.DISK_USAGE).asText()}"
            QuickFix.REBOOT -> {
                val answer = run(ServerTask.REBOOT)
                if (!answer.isSuccess) {
                    "Reboot failed on $name: ${answer.asText()}"
                } else {
                    gateways.sshSession.disconnectNode(target, "quickfix_reboot")
                    gateways.fleetStore.updateNode(name) { it.copy(status = "offline", resources = it.resources.copy(rebootRequired = false)) }
                    "${ServerTask.REBOOT.doneText(name)}."
                }
            }
            QuickFix.RELOAD_FIREWALL -> {
                val answer = run(ServerTask.RELOAD_FIREWALL)
                checkAgain()
                if (!answer.isSuccess) {
                    "${fix.label} on $name: ${answer.asText()}"
                } else {
                    // The count of failed logins stays, so only the snooze says that this was looked at
                    onDismissAlert(alert.id)
                    "${ServerTask.RELOAD_FIREWALL.doneText(name)}."
                }
            }
            QuickFix.CORRECT_DNS -> {
                // Only the node of this alert: a check with a token also writes the record
                var problem: String? = null
                val checked = gateways.fleetRepository.verifyAndSyncDns(listOf(target), allNodes = currentNodes()) { problem = it }
                gateways.fleetStore.update { FleetStateReducer.withDnsResults(it, checked) }
                val dns = checked.firstOrNull()?.cloudflareDns
                problem ?: "Resolved ${target.cloudflareDns.record} ➔ ${dns?.dnsIp ?: "Unresolved"} (${dns?.status ?: "missing"})"
            }
        }
    }
}
