package com.opsdeck.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.opsdeck.app.model.AiGatewayProbeEngine
import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.model.SecurityPreferences
import com.opsdeck.app.ops.ServerTask
import com.opsdeck.app.ui.components.AppBottomSheet
import com.opsdeck.app.ui.components.ChangePinDialog
import com.opsdeck.app.ui.components.HealthAlertsSheet
import com.opsdeck.app.ui.components.NetworkDiagnosticsSheet
import com.opsdeck.app.ui.components.NocConsoleDialog
import com.opsdeck.app.ui.components.NodeDetailSheet
import com.opsdeck.app.ui.components.NodePickerSheet
import com.opsdeck.app.ui.components.ProxyConfigDialog
import com.opsdeck.app.ui.components.QuickFixState
import com.opsdeck.app.ui.components.ServerTaskQuestion
import com.opsdeck.app.ui.components.SftpExplorerSheet
import com.opsdeck.app.ui.components.SslCertificateSheet
import com.opsdeck.app.ui.components.SystemLogsSheet
import com.opsdeck.app.ui.screens.DashboardAction
import com.opsdeck.app.ui.screens.DnsScreen
import kotlinx.coroutines.CoroutineScope

/** Draws the open sheets of [MainScreen], the oldest one first. Behind the lock none of them is on the screen. */
@Composable
internal fun MainSheets(
    sheets: OpenSheets,
    fleet: FleetUiState,
    overview: FleetOverview,
    viewModel: FleetViewModel,
    console: FleetConsoleStateHolder,
    actions: MainActions,
    lock: AppLockState,
    prefs: SecurityPreferences,
    scope: CoroutineScope,
    quickFixState: QuickFixState
) {
    if (lock.needsUnlock) return
    sheets.visible(fleet.nodes).forEach { sheet ->
        // By its name, so that it finds its saved state again, also in a new process
        key(sheet.toText().substringBefore(' ')) {
            val close = { sheets.close(sheet) }
            when (sheet) {
                Sheet.Alerts -> AlertsOfMain(overview, console, actions, viewModel, scope, quickFixState, close)
                Sheet.NocWall -> NocOfMain(sheets, fleet, overview, viewModel, actions, close)
                Sheet.Certificates -> {
                    val isRefreshing by viewModel.isRefreshingSsl.collectAsStateWithLifecycle()
                    SslCertificateSheet(
                        sslCerts = fleet.sslCerts,
                        isRefreshing = isRefreshing,
                        onRefresh = { actions.checkCertificates() },
                        onDismiss = close,
                        hasDomains = AiGatewayProbeEngine.hasDomainsToCheck(fleet.nodes),
                        isCheckedInBackground = remember { prefs.periodicSyncEnabled }
                    )
                }
                Sheet.Dns -> AppBottomSheet(onDismiss = close) {
                    val isSyncing by viewModel.isSyncingDns.collectAsStateWithLifecycle()
                    DnsScreen(nodes = fleet.nodes, isSyncing = isSyncing, onVerifyDns = { actions.checkDns() }, onClose = close)
                }
                Sheet.ChangePin -> ChangePinDialog(securityPrefs = prefs, onDismiss = close, onPinChanged = { lock.onPinChanged() })
                is Sheet.SetUpPin -> AppLockPinSetupDialog(
                    securityPrefs = prefs,
                    reason = sheet.reason,
                    onDismiss = close,
                    onPinSet = {
                        AppLockSetupFlow.onPinSet(prefs, sheet.reason)
                        lock.onPinChanged()
                        close()
                    }
                )
                is Sheet.Diagnostics -> NetworkDiagnosticsSheet(
                    initialNode = fleet.nodeByKey(sheet.nodeKey) ?: sheets.all.filterIsInstance<Sheet.Node>().firstOrNull()?.let { fleet.nodeByKey(it.nodeKey) },
                    onDismiss = close
                )
                is Sheet.PickNode -> NodePickerSheet(
                    title = when (sheet.action) {
                        DashboardAction.SSH -> "Open SSH terminal"
                        DashboardAction.FILES -> "Browse files (SFTP)"
                        DashboardAction.LOGS -> "Stream system logs"
                        DashboardAction.REBOOT -> "Reboot a node"
                        else -> sheet.action.label
                    },
                    subtitle = "Choose a node",
                    nodes = fleet.nodes,
                    onDismiss = close,
                    onPick = { node -> actions.run(sheet.action, node) }
                )
                is Sheet.OfNode -> fleet.nodeByKey(sheet.nodeKey)?.let { NodeSheet(sheet, it, overview, viewModel, actions, close) }
            }
        }
    }
}

@Composable
private fun NodeSheet(
    sheet: Sheet.OfNode,
    node: FleetNode,
    overview: FleetOverview,
    viewModel: FleetViewModel,
    actions: MainActions,
    close: () -> Unit
) = when (sheet) {
    is Sheet.Node -> NodeDetailSheet(
        node = node,
        history = overview.historyOf(node.hostname),
        onDismiss = close,
        onCopyText = { actions.copy(it, "Node Detail") },
        onNodeUpdated = { viewModel.updateNodeTelemetry(it) },
        onOpenSshTerminal = { actions.openTerminal(it) },
        onRemoveCustomNode = { actions.removeNode(it) }
    )
    is Sheet.VpnLink -> ProxyConfigDialog(
        node = node,
        onDismiss = close,
        onCopyText = { actions.copy(it, "VLESS Link") },
        autoLoad = true,
        onVpnConnected = { actions.openVpn() }
    )
    is Sheet.Files -> SftpExplorerSheet(node = node, onDismiss = close)
    is Sheet.Logs -> SystemLogsSheet(node = node, onDismiss = close)
    is Sheet.Reboot -> ServerTaskQuestion(ServerTask.REBOOT, node.hostname, onConfirm = { viewModel.rebootNode(node) }, onDismiss = close)
}

@Composable
private fun AlertsOfMain(
    overview: FleetOverview,
    console: FleetConsoleStateHolder,
    actions: MainActions,
    viewModel: FleetViewModel,
    scope: CoroutineScope,
    quickFixState: QuickFixState,
    close: () -> Unit
) {
    val alerts = overview.activeAlerts
    HealthAlertsSheet(
        healthScore = overview.healthScore,
        alerts = alerts,
        incidents = overview.incidents,
        onDismiss = close,
        onDismissAlert = { actions.snooze(it, alerts) },
        onMuteAlert = { actions.mute(it, alerts) },
        mutedCount = console.mutedIncidentCount,
        snoozedCount = console.snoozedIncidentCount,
        onUnmuteAll = { console.unmuteAllPermanent() },
        onClearAllAlerts = {
            (overview.incidents.map { it.id } + alerts.map { it.id }).forEach { console.snoozeIncidentForFourHours(it) }
            close()
        },
        onExecuteQuickFix = { alert, fix -> actions.fix(alert, fix) },
        actionScope = scope,
        quickFixState = quickFixState,
        onResultWhenClosed = { viewModel.reportQuickFixResult(it) }
    )
}

@Composable
private fun NocOfMain(
    sheets: OpenSheets,
    fleet: FleetUiState,
    overview: FleetOverview,
    viewModel: FleetViewModel,
    actions: MainActions,
    close: () -> Unit
) {
    val isRefreshing by viewModel.isRefreshingFleet.collectAsStateWithLifecycle()
    NocConsoleDialog(
        nodes = fleet.nodes,
        alerts = overview.activeAlerts,
        healthScore = overview.healthScore,
        aiStatus = fleet.aiGatewayStatus,
        sslCerts = fleet.sslCerts,
        nodeBeats = overview.beats,
        isRefreshing = isRefreshing,
        onRefresh = { actions.checkAll() },
        incidentTotal = overview.incidents.size,
        incidentCritical = overview.criticalCount,
        incidentWarning = overview.warningCount,
        onOpenNode = { actions.openNode(it) },
        onOpenTerminal = { actions.openTerminal(it) },
        onOpenAlerts = { sheets.open(Sheet.Alerts) },
        onOpenSsl = { sheets.open(Sheet.Certificates) },
        onOpenDns = { sheets.open(Sheet.Dns) },
        onOpenVpn = { actions.openVpn() },
        onDismiss = close
    )
}
