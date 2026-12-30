package com.opsdeck.app.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import com.opsdeck.app.model.AiGatewayStatus
import com.opsdeck.app.model.FleetAlert
import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.model.MetricSample
import com.opsdeck.app.model.SecurityPreferences
import com.opsdeck.app.model.SslCertificateInfo
import com.opsdeck.app.model.TriageIncident
import com.opsdeck.app.ui.components.AppBottomSheet
import com.opsdeck.app.ui.components.ChangePinDialog
import com.opsdeck.app.ui.components.ConfirmActionDialog
import com.opsdeck.app.ui.components.HealthAlertsSheet
import com.opsdeck.app.ui.components.NetworkDiagnosticsSheet
import com.opsdeck.app.ui.components.NocConsoleDialog
import com.opsdeck.app.ui.components.NodeDetailSheet
import com.opsdeck.app.ui.components.NodePickerSheet
import com.opsdeck.app.ui.components.ProxyConfigDialog
import com.opsdeck.app.ui.components.QuickFixState
import com.opsdeck.app.ui.components.SftpExplorerSheet
import com.opsdeck.app.ui.components.SslCertificateSheet
import com.opsdeck.app.ui.components.StatusLevel
import com.opsdeck.app.ui.components.SystemLogsSheet
import com.opsdeck.app.ui.screens.DashboardAction
import com.opsdeck.app.ui.screens.DnsScreen
import kotlinx.coroutines.CoroutineScope

/**
 * Renders all modal bottom sheets and confirmation dialogs hosted above [MainScreen].
 */
@Composable
internal fun MainModalSheetsHost(
    isLocked: Boolean,
    scope: CoroutineScope,
    securityPrefs: SecurityPreferences,
    nodeList: List<FleetNode>,
    historySamples: Map<String, List<MetricSample>>,
    healthScore: Int,
    activeAlerts: List<FleetAlert>,
    incidents: List<TriageIncident>,
    incidentCritical: Int,
    incidentWarning: Int,
    aiGatewayStatus: AiGatewayStatus,
    sslCerts: List<SslCertificateInfo>,
    nodeBeats: Map<String, List<StatusLevel>>,
    isRefreshingFleet: Boolean,
    isRefreshingSsl: Boolean,
    isSyncingDns: Boolean,
    selectedNode: FleetNode?,
    diagnosticsTargetNode: FleetNode?,
    vpnProxyFetchNode: FleetNode?,
    pendingNodeAction: DashboardAction?,
    sftpNode: FleetNode?,
    systemLogsNode: FleetNode?,
    rebootCandidate: FleetNode?,
    showHealthAlertsSheet: Boolean,
    showDiagnosticsSheet: Boolean,
    showSslSheet: Boolean,
    showDnsSheet: Boolean,
    showNocConsole: Boolean,
    showChangePinDialog: Boolean,
    onDismissSelectedNode: () -> Unit,
    onOpenSelectedNode: (FleetNode) -> Unit,
    onUpdateNode: (FleetNode) -> Unit,
    onLaunchTerminal: (FleetNode) -> Unit,
    onRemoveCustomHost: (FleetNode) -> Unit,
    onCopyText: (String, String) -> Unit,
    onDismissHealthAlerts: () -> Unit,
    onOpenHealthAlerts: () -> Unit,
    onSnoozeIncident: (String) -> Unit,
    onMuteIncident: (String) -> Unit = {},
    mutedIncidentCount: Int = 0,
    snoozedIncidentCount: Int = 0,
    onUnmuteAllIncidents: () -> Unit = {},
    onExecuteAlertQuickFix: suspend (FleetAlert) -> String,
    quickFixState: QuickFixState,
    onQuickFixResultWhenClosed: (String) -> Unit,
    onDismissDiagnostics: () -> Unit,
    onRefreshSsl: () -> Unit,
    onDismissSsl: () -> Unit,
    onOpenSsl: () -> Unit,
    onVerifyDns: () -> Unit,
    onDismissDns: () -> Unit,
    onOpenDns: () -> Unit,
    onDismissVpnProxyFetch: () -> Unit,
    onNavigateToVpn: () -> Unit,
    onDismissPendingAction: () -> Unit,
    onOpenSftp: (FleetNode) -> Unit,
    onDismissSftp: () -> Unit,
    onOpenSystemLogs: (FleetNode) -> Unit,
    onDismissSystemLogs: () -> Unit,
    onSetRebootCandidate: (FleetNode) -> Unit,
    onConfirmReboot: (FleetNode) -> Unit,
    onDismissReboot: () -> Unit,
    onRefreshAll: () -> Unit,
    onDismissNoc: () -> Unit,
    onDismissChangePin: () -> Unit,
    onPinChanged: () -> Unit
) {
    if (!isLocked && selectedNode != null) {
        val nodeHistory = remember(historySamples, selectedNode.hostname) {
            historySamples[selectedNode.hostname.lowercase()].orEmpty()
        }
        NodeDetailSheet(
            node = selectedNode,
            history = nodeHistory,
            onDismiss = onDismissSelectedNode,
            onCopyText = { onCopyText(it, "Node Detail") },
            onNodeUpdated = onUpdateNode,
            onOpenSshTerminal = onLaunchTerminal,
            onRemoveCustomNode = onRemoveCustomHost,
            actionScope = scope
        )
    }

    if (!isLocked && showHealthAlertsSheet) {
        HealthAlertsSheet(
            healthScore = healthScore,
            alerts = activeAlerts,
            incidents = incidents,
            onDismiss = onDismissHealthAlerts,
            onDismissAlert = { incidentOrAlertId ->
                onSnoozeIncident(incidentOrAlertId)
                // Incident ids are "host|category" (IncidentTriageEngine); activeAlerts filter on alert.id
                activeAlerts
                    .filter { "${it.hostname}|${it.title.ifBlank { "Node Alert" }}" == incidentOrAlertId && it.id != incidentOrAlertId }
                    .forEach { onSnoozeIncident(it.id) }
            },
            onMuteAlert = { incidentOrAlertId ->
                onMuteIncident(incidentOrAlertId)
                activeAlerts
                    .filter { "${it.hostname}|${it.title.ifBlank { "Node Alert" }}" == incidentOrAlertId && it.id != incidentOrAlertId }
                    .forEach { onMuteIncident(it.id) }
            },
            mutedCount = mutedIncidentCount,
            snoozedCount = snoozedIncidentCount,
            onUnmuteAll = onUnmuteAllIncidents,
            onClearAllAlerts = {
                incidents.forEach { onSnoozeIncident(it.id) }
                activeAlerts.forEach { onSnoozeIncident(it.id) }
                onDismissHealthAlerts()
            },
            onExecuteQuickFix = onExecuteAlertQuickFix,
            actionScope = scope,
            quickFixState = quickFixState,
            onResultWhenClosed = onQuickFixResultWhenClosed
        )
    }

    if (!isLocked && showDiagnosticsSheet) {
        NetworkDiagnosticsSheet(
            initialNode = diagnosticsTargetNode ?: selectedNode,
            onDismiss = onDismissDiagnostics,
            onNodeUpdated = onUpdateNode
        )
    }

    if (!isLocked && showSslSheet) {
        SslCertificateSheet(
            sslCerts = sslCerts,
            isRefreshing = isRefreshingSsl,
            onRefresh = onRefreshSsl,
            onDismiss = onDismissSsl,
            hasDomains = com.opsdeck.app.model.AiGatewayProbeEngine.hasDomainsToCheck(nodeList),
            isCheckedInBackground = remember { securityPrefs.periodicSyncEnabled }
        )
    }

    if (!isLocked && showDnsSheet) {
        AppBottomSheet(onDismiss = onDismissDns) {
            DnsScreen(
                nodes = nodeList,
                isSyncing = isSyncingDns,
                onVerifyDns = onVerifyDns,
                onClose = onDismissDns
            )
        }
    }

    if (!isLocked) {
        vpnProxyFetchNode?.let { target ->
            ProxyConfigDialog(
                node = target,
                onDismiss = onDismissVpnProxyFetch,
                onCopyText = { onCopyText(it, "VLESS Link") },
                autoLoad = true,
                onVpnConnected = onNavigateToVpn
            )
        }

        pendingNodeAction?.let { action ->
            NodePickerSheet(
                title = when (action) {
                    DashboardAction.SSH -> "Open SSH terminal"
                    DashboardAction.FILES -> "Browse files (SFTP)"
                    DashboardAction.LOGS -> "Stream system logs"
                    DashboardAction.REBOOT -> "Reboot a node"
                    else -> action.label
                },
                subtitle = "Choose a node",
                nodes = nodeList,
                onDismiss = onDismissPendingAction,
                onPick = { node ->
                    onDismissPendingAction()
                    when (action) {
                        DashboardAction.SSH -> onLaunchTerminal(node)
                        DashboardAction.FILES -> onOpenSftp(node)
                        DashboardAction.LOGS -> onOpenSystemLogs(node)
                        DashboardAction.REBOOT -> onSetRebootCandidate(node)
                        else -> Unit
                    }
                }
            )
        }

        if (showNocConsole) {
            NocConsoleDialog(
                nodes = nodeList,
                alerts = activeAlerts,
                healthScore = healthScore,
                aiStatus = aiGatewayStatus,
                sslCerts = sslCerts,
                nodeBeats = nodeBeats,
                isRefreshing = isRefreshingFleet,
                onRefresh = onRefreshAll,
                incidentTotal = incidents.size,
                incidentCritical = incidentCritical,
                incidentWarning = incidentWarning,
                onOpenNode = onOpenSelectedNode,
                onOpenTerminal = onLaunchTerminal,
                onOpenAlerts = onOpenHealthAlerts,
                onOpenSsl = onOpenSsl,
                onOpenDns = onOpenDns,
                onOpenVpn = onNavigateToVpn,
                onDismiss = onDismissNoc
            )
        }

        sftpNode?.let { node ->
            SftpExplorerSheet(node = node, onDismiss = onDismissSftp)
        }

        systemLogsNode?.let { node ->
            SystemLogsSheet(node = node, onDismiss = onDismissSystemLogs)
        }

        rebootCandidate?.let { node ->
            ConfirmActionDialog(
                title = "Reboot ${node.hostname}?",
                message = "Active SSH and proxy sessions on ${node.hostname} will drop until it comes back online.",
                confirmLabel = "Reboot",
                icon = Icons.Default.RestartAlt,
                onConfirm = { onConfirmReboot(node) },
                onDismiss = onDismissReboot
            )
        }

        if (showChangePinDialog) {
            ChangePinDialog(
                securityPrefs = securityPrefs,
                onDismiss = onDismissChangePin,
                onPinChanged = { onPinChanged() }
            )
        }
    }
}
