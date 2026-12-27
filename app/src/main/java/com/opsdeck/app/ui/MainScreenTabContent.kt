package com.opsdeck.app.ui

import com.opsdeck.app.model.AppContainer
import androidx.compose.animation.Crossfade
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.ui.Modifier
import com.opsdeck.app.model.AiGatewayStatus
import com.opsdeck.app.model.FleetAlert
import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.model.NodeBenchmarkResult
import com.opsdeck.app.model.SslCertificateInfo
import com.opsdeck.app.model.TriageIncident
import com.opsdeck.app.model.FleetPoint
import com.opsdeck.app.ui.components.PhoneStatus
import com.opsdeck.app.ui.components.StatusLevel
import com.opsdeck.app.ui.screens.ActionsScreen
import com.opsdeck.app.ui.screens.DashboardAction
import com.opsdeck.app.ui.screens.DashboardScreen
import com.opsdeck.app.ui.screens.DashboardState
import com.opsdeck.app.ui.screens.FleetScreen
import com.opsdeck.app.ui.screens.MetricsScreen
import com.opsdeck.app.ui.screens.QuickMaintenanceScreen
import com.opsdeck.app.ui.screens.ServicesScreen
import com.opsdeck.app.ui.screens.ToolsScreen
import com.opsdeck.app.ui.screens.ToolsSegment
import com.opsdeck.app.ui.screens.VpnScreen
import kotlinx.coroutines.CoroutineScope
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Dashboard
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Widgets
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.Build
import androidx.compose.material.icons.outlined.Dashboard
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.Widgets
import androidx.compose.ui.graphics.vector.ImageVector
import com.opsdeck.app.model.SecurityPreferences
import com.opsdeck.app.ui.screens.ConfigScreen
import com.opsdeck.app.ui.screens.ServerToolsSettings
import com.opsdeck.app.ui.vpn.VpnPage
import com.opsdeck.app.ui.theme.ThemeMode
import com.opsdeck.app.work.FleetWorkUiState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Primary tab router extracted from [MainScreen] to keep the top-level scaffold concise.
 */
@Composable
internal fun MainScreenTabContent(
    currentTab: NavTab,
    /** The lock covers the server tabs and they were not open before, so there is nothing to draw. */
    hidesServerTabs: Boolean,
    tabStateHolder: SaveableStateHolder,
    nodeList: List<FleetNode>,
    /** Nodes the VPN tab may show: none while the server tools are hidden or locked. */
    vpnNodes: List<FleetNode>,
    /** Set when AdBlock has its own tab. */
    onOpenAdBlockTab: (() -> Unit)?,
    activeAlerts: List<FleetAlert>,
    aiGatewayStatus: AiGatewayStatus,
    sslCerts: List<SslCertificateInfo>,
    fleetSeries: List<FleetPoint>,
    nodeBeats: Map<String, List<StatusLevel>>,
    phoneStatus: PhoneStatus,
    routingMode: String,
    isRefreshingFleet: Boolean,
    isRefreshingAi: Boolean,
    lastFleetRefreshMs: Long,
    incidents: List<TriageIncident>,
    fleetRegionFilter: String?,
    toolsSegmentName: String,
    terminalFullScreenActive: Boolean,
    sshTargetNode: FleetNode?,
    isBenchmarking: Boolean,
    testingHostName: String,
    benchmarkPhase: String,
    benchmarkVersion: Int,
    liveAppToServerMbps: () -> Float,
    liveSpeedResults: Map<String, NodeBenchmarkResult>,
    livePingMap: Map<String, Int>,
    onLivePingUpdated: (String, Int) -> Unit,
    scope: CoroutineScope,
    onRefreshAll: () -> Unit,
    onRefreshFleet: () -> Unit,
    onRefreshAi: () -> Unit,
    onOpenAlerts: () -> Unit,
    onOpenNode: (FleetNode) -> Unit,
    onOpenNodesWithFilter: (String?) -> Unit,
    onSelectTab: (NavTab) -> Unit,
    onOpenConfigImport: () -> Unit,
    onOpenSsl: () -> Unit,
    onOpenDns: () -> Unit,
    onDashboardAction: (DashboardAction) -> Unit,
    onOpenTerminal: (FleetNode) -> Unit,
    onCopyText: (String, String) -> Unit,
    onAddHost: (FleetNode) -> Unit,
    onRemoveCustomHost: (FleetNode) -> Unit,
    onRenameCustomHost: (FleetNode, FleetNode) -> Unit,
    onNodeUpdated: (FleetNode) -> Unit,
    onOpenVpnProxyFetch: (FleetNode) -> Unit,
    onToolsSegmentChange: (ToolsSegment) -> Unit,
    onOpenDiagnostics: (String?) -> Unit,
    onRunBenchmark: (Long, Long, FleetNode?) -> Unit,
    onCancelBenchmark: () -> Unit,
    onToggleTerminalFullScreen: () -> Unit,
    onTerminalTargetConsumed: () -> Unit
) {
    Crossfade(
        targetState = currentTab,
        label = "TabTransition",
        modifier = Modifier.fillMaxSize()
    ) { tab ->
        if (!hidesServerTabs || tab == NavTab.VPN || tab == NavTab.ADBLOCK) tabStateHolder.SaveableStateProvider(tab.name) {
            when (tab) {
                NavTab.DASHBOARD -> DashboardScreen(
                    state = DashboardState(
                        nodes = nodeList,
                        alerts = activeAlerts,
                        aiStatus = aiGatewayStatus,
                        sslCerts = sslCerts,
                        fleetSeries = fleetSeries,
                        nodeBeats = nodeBeats,
                        phone = phoneStatus,
                        routingMode = routingMode,
                        isRefreshing = isRefreshingFleet,
                        lastRefreshMs = lastFleetRefreshMs,
                        incidents = incidents
                    ),
                    onRefresh = onRefreshAll,
                    onOpenAlerts = onOpenAlerts,
                    onOpenNode = onOpenNode,
                    onOpenNodes = { onOpenNodesWithFilter("All") },
                    onOpenServices = { onSelectTab(NavTab.SERVICES) },
                    onOpenSsl = onOpenSsl,
                    onOpenDns = onOpenDns,
                    onAction = onDashboardAction,
                    onOpenTerminal = onOpenTerminal,
                    onOpenVpn = { onSelectTab(NavTab.VPN) },
                    onOpenConfigImport = onOpenConfigImport
                )
                NavTab.NODES -> FleetScreen(
                    nodes = nodeList,
                    onNodeSelect = onOpenNode,
                    onCopyIp = { onCopyText(it, "IP") },
                    onAddHost = onAddHost,
                    isRefreshing = isRefreshingFleet,
                    onRefresh = onRefreshFleet,
                    nodeBeats = nodeBeats,
                    initialRegionFilter = fleetRegionFilter,
                    onOpenTerminal = onOpenTerminal,
                    onRemoveCustomHost = onRemoveCustomHost,
                    onRenameCustomHost = onRenameCustomHost
                )
                NavTab.SERVICES -> ServicesScreen(
                    nodes = nodeList,
                    aiGatewayStatus = aiGatewayStatus,
                    isRefreshingAi = isRefreshingAi,
                    onRefreshAi = onRefreshAi,
                    onRefreshFleet = onRefreshFleet,
                    isRefreshingFleet = isRefreshingFleet,
                    sslCerts = sslCerts,
                    onOpenSsl = onOpenSsl,
                    onOpenDns = onOpenDns,
                    onNodeUpdated = onNodeUpdated,
                    actionScope = scope
                )
                NavTab.VPN -> VpnScreen(
                    nodes = vpnNodes,
                    onOpenProxyDialogForNode = onOpenVpnProxyFetch,
                    onOpenAdBlock = onOpenAdBlockTab
                )
                NavTab.ADBLOCK -> VpnScreen(nodes = vpnNodes, rootPage = VpnPage.ADBLOCK)
                NavTab.SETTINGS -> Unit
                NavTab.TOOLS -> ToolsScreen(
                    segment = ToolsSegment.entries.find { it.name == toolsSegmentName } ?: ToolsSegment.MAINTENANCE,
                    onSegmentChange = onToolsSegmentChange,
                    hideSegmentBar = terminalFullScreenActive,
                    maintenanceContent = {
                        QuickMaintenanceScreen(
                            nodes = nodeList,
                            onOpenDiagnostics = { onOpenDiagnostics(null) },
                            onOpenDiagnosticsForNode = { target -> onOpenDiagnostics(target.hostname) }
                        )
                    },
                    performanceContent = {
                        MetricsScreen(
                            nodes = nodeList,
                            isBenchmarking = isBenchmarking,
                            testingHostName = testingHostName,
                            benchmarkPhase = benchmarkPhase,
                            benchmarkVersion = benchmarkVersion,
                            liveSpeedMbps = liveAppToServerMbps,
                            liveSpeedResults = liveSpeedResults,
                            livePingMap = livePingMap,
                            onLivePingUpdated = onLivePingUpdated,
                            onRunBenchmark = onRunBenchmark,
                            onCancelBenchmark = onCancelBenchmark,
                            onNodeUpdated = onNodeUpdated
                        )
                    },
                    terminalContent = {
                        ActionsScreen(
                            nodes = nodeList,
                            initialTargetNode = sshTargetNode,
                            isFullScreen = terminalFullScreenActive,
                            onToggleFullScreen = onToggleTerminalFullScreen,
                            onTargetNodeConsumed = onTerminalTargetConsumed,
                            onCopyText = { onCopyText(it, "SSH Command") }
                        )
                    }
                )
            }
        }
    }
}

enum class NavTab(val title: String, val icon: ImageVector, val selectedIcon: ImageVector) {
    DASHBOARD("Home", Icons.Outlined.Dashboard, Icons.Filled.Dashboard),
    NODES("Nodes", Icons.Outlined.Dns, Icons.Filled.Dns),
    SERVICES("Services", Icons.Outlined.Widgets, Icons.Filled.Widgets),
    VPN("VPN", Icons.Outlined.Shield, Icons.Filled.Shield),
    TOOLS("Tools", Icons.Outlined.Build, Icons.Filled.Build),
    ADBLOCK("AdBlock", Icons.Outlined.Block, Icons.Filled.Block),

    /** Only in the bar: opening it shows the settings above the tab that was open. */
    SETTINGS("Settings", Icons.Outlined.Settings, Icons.Filled.Settings);

    companion object {
        val WITH_SERVER_TOOLS = listOf(DASHBOARD, NODES, SERVICES, VPN, TOOLS)
        val VPN_ONLY = listOf(VPN, ADBLOCK, SETTINGS)
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}


@Composable
internal fun MainScreenSettingsContent(
    context: Context,
    scope: CoroutineScope,
    securityPrefs: SecurityPreferences,
    isLockEnabled: Boolean,
    themeMode: ThemeMode,
    liveRefreshSeconds: Int,
    workUiState: FleetWorkUiState,
    onToggleLock: (Boolean) -> Unit,
    onChangePinRequested: () -> Unit,
    onCopyText: (String, String) -> Unit,
    onRoutingModeSync: (String) -> Unit,
    onBackupRestored: () -> Unit,
    onFleetInventoryReloaded: (List<FleetNode>) -> Unit,
    onThemeModeChange: (ThemeMode) -> Unit,
    onLiveRefreshChange: (Int) -> Unit,
    serverTools: ServerToolsSettings,
    onInnerPageChange: (Boolean) -> Unit,
    initialSection: String
) {
    ConfigScreen(
        initialSection = initialSection,
        isLockEnabled = isLockEnabled,
        onToggleLock = onToggleLock,
        onChangePinRequested = onChangePinRequested,
        onCopyText = onCopyText,
        onCredentialsSaved = { onRoutingModeSync(AppContainer.get(context).sshSession.routingMode) },
        onBackupRestored = onBackupRestored,
        onFleetInventoryChanged = {
            scope.launch {
                val reloaded = withContext(Dispatchers.IO) { AppContainer.get(context).fleetRepository.loadSavedNodes(context) }
                onFleetInventoryReloaded(reloaded)
            }
        },
        themeMode = themeMode,
        onThemeModeChange = onThemeModeChange,
        liveRefreshSeconds = liveRefreshSeconds,
        onLiveRefreshChange = onLiveRefreshChange,
        serverTools = serverTools,
        onInnerPageChange = onInnerPageChange,
        sharedWorkUiState = workUiState
    )
}

internal fun dispatchDashboardAction(
    action: DashboardAction,
    context: Context,
    scope: CoroutineScope,
    messenger: com.opsdeck.app.ui.components.AppMessenger,
    onPendingNodeAction: (String) -> Unit,
    onOpenNoc: () -> Unit,
    onOpenDiagnostics: () -> Unit,
    onOpenSpeedTest: () -> Unit
) {
    when (action) {
        DashboardAction.SSH, DashboardAction.FILES, DashboardAction.LOGS, DashboardAction.REBOOT -> onPendingNodeAction(action.name)
        DashboardAction.NOC -> onOpenNoc()
        DashboardAction.DIAGNOSE -> onOpenDiagnostics()
        DashboardAction.SPEED_TEST -> onOpenSpeedTest()
        DashboardAction.SCREENSHOT -> scope.launch {
            val activity = context.findActivity()
            val shared = activity != null && try {
                com.opsdeck.app.ui.components.ShareUtils.shareScreenshot(activity)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                com.opsdeck.app.model.SafeLog.d("MainScreen", "screenshot: ${e.javaClass.simpleName}")
                false
            }
            if (!shared) messenger.show("Couldn't capture the screen", com.opsdeck.app.ui.components.FeedbackLevel.ERROR)
        }
    }
}
