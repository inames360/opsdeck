package com.opsdeck.app.ui

import com.opsdeck.app.model.AppContainer
import androidx.compose.animation.Crossfade
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.opsdeck.app.model.SecurityPreferences
import com.opsdeck.app.model.key
import com.opsdeck.app.ui.components.PhoneStatus
import com.opsdeck.app.ui.screens.ActionsScreen
import com.opsdeck.app.ui.screens.CONFIG_SECTION_BACKUP
import com.opsdeck.app.ui.screens.DashboardScreen
import com.opsdeck.app.ui.screens.DashboardState
import com.opsdeck.app.ui.screens.FleetScreen
import com.opsdeck.app.ui.screens.MetricsScreen
import com.opsdeck.app.ui.screens.QuickMaintenanceScreen
import com.opsdeck.app.ui.screens.ServicesScreen
import com.opsdeck.app.ui.screens.ToolsScreen
import com.opsdeck.app.ui.screens.VpnScreen
import kotlinx.coroutines.CoroutineScope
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
import com.opsdeck.app.ui.screens.ConfigScreen
import com.opsdeck.app.ui.screens.ServerToolsSettings
import com.opsdeck.app.ui.vpn.VpnPage
import com.opsdeck.app.ui.theme.ThemeMode
import com.opsdeck.app.work.FleetWorkUiState

/** The page of the tab that is open. */
@Composable
internal fun MainScreenTabContent(
    currentTab: NavTab,
    /** The lock covers the server tabs and they were not open before, so there is nothing to draw. */
    hidesServerTabs: Boolean,
    /** Nothing about the servers is shown, also on the pages that are open to everybody. */
    isLocked: Boolean,
    tabStateHolder: SaveableStateHolder,
    fleet: FleetUiState,
    overview: FleetOverview,
    viewModel: FleetViewModel,
    nav: MainNavigation,
    sheets: OpenSheets,
    actions: MainActions,
    settings: MainSettings,
    phoneStatus: PhoneStatus,
    isTerminalFullScreen: Boolean,
    scope: CoroutineScope
) {
    val nodes = fleet.nodes
    val vpnNodes = if (settings.showServerTools && !isLocked) nodes else emptyList()
    val isRefreshingFleet by viewModel.isRefreshingFleet.collectAsStateWithLifecycle()
    Crossfade(
        targetState = currentTab,
        label = "TabTransition",
        modifier = Modifier.fillMaxSize()
    ) { tab ->
        if (!hidesServerTabs || tab == NavTab.VPN || tab == NavTab.ADBLOCK) tabStateHolder.SaveableStateProvider(tab.name) {
            when (tab) {
                NavTab.DASHBOARD -> DashboardScreen(
                    state = DashboardState(
                        nodes = nodes,
                        alerts = overview.activeAlerts,
                        aiStatus = fleet.aiGatewayStatus,
                        sslCerts = fleet.sslCerts,
                        fleetSeries = overview.series,
                        nodeBeats = overview.beats,
                        phone = phoneStatus,
                        routingMode = settings.routingMode,
                        isRefreshing = isRefreshingFleet,
                        lastRefreshMs = fleet.lastFleetRefreshMs,
                        incidents = overview.incidents
                    ),
                    onRefresh = { actions.checkAll() },
                    onOpenAlerts = { sheets.open(Sheet.Alerts) },
                    onOpenNode = { actions.openNode(it) },
                    onOpenNodes = { nav.showNodesOf("All") },
                    onOpenServices = { nav.show(NavTab.SERVICES) },
                    onOpenSsl = { sheets.open(Sheet.Certificates) },
                    onOpenDns = { sheets.open(Sheet.Dns) },
                    onAction = { actions.run(it) },
                    onOpenTerminal = { actions.openTerminal(it) },
                    onOpenVpn = { nav.show(NavTab.VPN) },
                    onOpenConfigImport = { nav.openSettings(CONFIG_SECTION_BACKUP) }
                )
                NavTab.NODES -> FleetScreen(
                    nodes = nodes,
                    onNodeSelect = { actions.openNode(it) },
                    onCopyIp = { actions.copy(it, "IP") },
                    onAddHost = { viewModel.addOrUpdateCustomHost(it) },
                    isRefreshing = isRefreshingFleet,
                    onRefresh = { actions.checkNodes() },
                    nodeBeats = overview.beats,
                    initialRegionFilter = nav.region,
                    onOpenTerminal = { actions.openTerminal(it) },
                    onRemoveCustomHost = { actions.removeNode(it) },
                    onRenameCustomHost = { prior, changed -> actions.renameNode(prior, changed) }
                )
                NavTab.SERVICES -> {
                    val isRefreshingAi by viewModel.isRefreshingAi.collectAsStateWithLifecycle()
                    ServicesScreen(
                        nodes = nodes,
                        aiGatewayStatus = fleet.aiGatewayStatus,
                        isRefreshingAi = isRefreshingAi,
                        onRefreshAi = { actions.checkAiGateway() },
                        onRefreshFleet = { actions.checkNodes() },
                        isRefreshingFleet = isRefreshingFleet,
                        sslCerts = fleet.sslCerts,
                        onOpenSsl = { sheets.open(Sheet.Certificates) },
                        onOpenDns = { sheets.open(Sheet.Dns) },
                        onNodeUpdated = { viewModel.updateNodeTelemetry(it) },
                        actionScope = scope
                    )
                }
                NavTab.VPN -> VpnScreen(
                    nodes = vpnNodes,
                    onOpenProxyDialogForNode = { sheets.open(Sheet.VpnLink(it.key)) },
                    // Set when AdBlock has its own tab
                    onOpenAdBlock = if (settings.showServerTools) null else ({ nav.show(NavTab.ADBLOCK) })
                )
                NavTab.ADBLOCK -> VpnScreen(nodes = vpnNodes, rootPage = VpnPage.ADBLOCK)
                NavTab.SETTINGS -> Unit
                NavTab.TOOLS -> ToolsScreen(
                    segment = nav.tools,
                    onSegmentChange = { nav.changeTools(it) },
                    hideSegmentBar = isTerminalFullScreen,
                    maintenanceContent = {
                        QuickMaintenanceScreen(
                            nodes = nodes,
                            onOpenDiagnostics = { sheets.open(Sheet.Diagnostics(null)) },
                            onOpenDiagnosticsForNode = { sheets.open(Sheet.Diagnostics(it.key)) }
                        )
                    },
                    performanceContent = { SpeedPage(fleet, viewModel, actions) },
                    terminalContent = {
                        ActionsScreen(
                            nodes = nodes,
                            initialTargetNode = fleet.nodeByHost(nav.terminalHost),
                            isFullScreen = isTerminalFullScreen,
                            onToggleFullScreen = { nav.toggleTerminalSize() },
                            onTargetNodeConsumed = { nav.onTerminalHostTaken() },
                            onCopyText = { actions.copy(it, "SSH Command") }
                        )
                    }
                )
            }
        }
    }
}

/** The speed test goes on while another tab is open: its state is in the view model. */
@Composable
private fun SpeedPage(fleet: FleetUiState, viewModel: FleetViewModel, actions: MainActions) {
    val isBenchmarking by viewModel.isBenchmarking.collectAsStateWithLifecycle()
    val testingHostName by viewModel.testingHostName.collectAsStateWithLifecycle()
    val benchmarkPhase by viewModel.benchmarkPhase.collectAsStateWithLifecycle()
    val liveSpeedMbps by viewModel.liveAppToServerMbps.collectAsStateWithLifecycle()
    MetricsScreen(
        nodes = fleet.nodes,
        isBenchmarking = isBenchmarking,
        testingHostName = testingHostName,
        benchmarkPhase = benchmarkPhase,
        benchmarkVersion = fleet.benchmarkVersion,
        liveSpeedMbps = { liveSpeedMbps },
        liveSpeedResults = fleet.liveSpeedResults,
        livePingMap = fleet.livePingMap,
        onLivePingUpdated = { host, rtt -> viewModel.recordLivePing(host, rtt) },
        onRunBenchmark = { targetBytes, timeoutMs, node -> actions.runBenchmark(targetBytes, timeoutMs, node) },
        onCancelBenchmark = { viewModel.cancelBenchmark() }
    )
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

/** The settings above the tab that was open. What changes there goes into the state of [MainScreen] at once. */
@Composable
internal fun MainScreenSettings(
    prefs: SecurityPreferences,
    nav: MainNavigation,
    sheets: OpenSheets,
    actions: MainActions,
    settings: MainSettings,
    lock: AppLockState,
    viewModel: FleetViewModel,
    themeMode: ThemeMode,
    onThemeModeChange: (ThemeMode) -> Unit,
    workUiState: FleetWorkUiState
) {
    val sshSession = AppContainer.get(LocalContext.current).sshSession
    ConfigScreen(
        initialSection = nav.settingsSection,
        isLockEnabled = lock.isEnabled,
        onToggleLock = {
            // Never guard the lock with the default PIN: with a saved custom PIN it turns on now, else after a new PIN is saved
            actions.askForPin(AppLockSetupFlow.onToggleRequested(prefs, it))
            lock.adoptSetting()
        },
        onChangePinRequested = { sheets.open(Sheet.ChangePin) },
        onCopyText = { value, label -> actions.copy(value, label) },
        onCredentialsSaved = { settings.routingMode = sshSession.routingMode },
        onBackupRestored = {
            val hadServerTools = settings.showServerTools
            lock.onImported()
            viewModel.onConfigImported()
            settings.reload()
            if (settings.showServerTools != hadServerTools) actions.onServerToolsChanged()
            settings.routingMode = sshSession.routingMode
        },
        themeMode = themeMode,
        onThemeModeChange = onThemeModeChange,
        liveRefreshSeconds = settings.liveRefreshSeconds,
        onLiveRefreshChange = { settings.liveRefreshSeconds = it },
        serverTools = ServerToolsSettings(
            isShown = settings.showServerTools,
            onShow = {
                settings.showServerTools = it
                actions.onServerToolsChanged()
            },
            keepChecks = settings.keepServerChecks,
            onKeepChecks = {
                settings.keepServerChecks = it
                viewModel.applyServerToolsChange()
            },
            lockScope = lock.scope,
            onLockScope = { lock.changeScope(it) }
        ),
        onInnerPageChange = { nav.isSettingsPageOpen = it },
        sharedWorkUiState = workUiState
    )
}
