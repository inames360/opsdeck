package com.opsdeck.app.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Switch
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.opsdeck.app.R
import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.ui.theme.AppColors
import com.opsdeck.app.ui.theme.Spacing
import com.opsdeck.app.ui.vpn.VpnApplyButton
import com.opsdeck.app.ui.vpn.FollowConnectionLog
import com.opsdeck.app.ui.vpn.VpnEverydaySettingsCard
import com.opsdeck.app.ui.vpn.VpnExpertCard
import com.opsdeck.app.ui.vpn.VpnHeroPowerCard
import com.opsdeck.app.ui.vpn.VpnHomeCard
import com.opsdeck.app.ui.vpn.VpnLatencyHistoryCard
import com.opsdeck.app.ui.vpn.VpnPage
import com.opsdeck.app.ui.vpn.VpnPageHeader
import com.opsdeck.app.ui.vpn.VpnServerPageState
import com.opsdeck.app.ui.vpn.VpnServerTestsCard
import com.opsdeck.app.ui.vpn.VpnSetupCard
import com.opsdeck.app.ui.vpn.VpnSetupState
import com.opsdeck.app.ui.vpn.kindTitle
import com.opsdeck.app.ui.vpn.rememberVpnSetup
import com.opsdeck.app.ui.vpn.routeTroubleText
import com.opsdeck.app.ui.vpn.runLatencyTest
import com.opsdeck.app.ui.vpn.vpnAdBlockPageItems
import com.opsdeck.app.ui.vpn.vpnAppsPageItems
import com.opsdeck.app.ui.vpn.vpnBrokenSitePageItems
import com.opsdeck.app.ui.vpn.vpnConnectionLogPageItems
import com.opsdeck.app.ui.vpn.vpnFilterListsPageItems
import com.opsdeck.app.ui.vpn.vpnRouteEditPageItems
import com.opsdeck.app.ui.vpn.vpnRoutesPageItems
import com.opsdeck.app.ui.vpn.vpnServerPageItems
import com.opsdeck.app.ui.vpn.vpnSiteRoutePageItems
import com.opsdeck.app.vpn.ParsedVlessConfig
import com.opsdeck.app.vpn.XrayConfigBuilder
import com.opsdeck.app.vpn.appsOf
import com.opsdeck.app.vpn.withAutomaticRoutes
import com.opsdeck.app.vpn.withPlace

/** The page that is open, with its header and the button that applies changes to the running tunnel. */
@Composable
internal fun VpnPanelPages(panel: VpnPanel, onOpenAdBlock: (() -> Unit)?) {
    val haptics = LocalHapticFeedback.current
    val vibrate = { haptics.performHapticFeedback(HapticFeedbackType.LongPress) }
    LoadAppsOfPage(panel)
    if (panel.pages.current == VpnPage.CONNECTIONS) FollowConnectionLog(panel.state.connectionLog)
    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
        if (panel.pages.current != panel.pages.root) VpnPanelHeader(panel)
        if (panel.status.isConnected && panel.status.uiState.hasPendingConfigChanges) {
            VpnApplyButton {
                vibrate()
                panel.tunnel.applyChanges()
            }
        }
        VpnPageList(panel, vibrate, onOpenAdBlock, Modifier.fillMaxWidth().weight(1f))
    }
}

/** The lists with apps need the installed ones, and show the chosen ones on top. */
@Composable
private fun LoadAppsOfPage(panel: VpnPanel) {
    val page = panel.pages.current
    val state = panel.state
    val installedApps = panel.status.uiState.installedApps
    LaunchedEffect(page) {
        if (page == VpnPage.APPS) {
            state.appsPage.onTop = panel.settings.selectedAppPackages.toSet()
            panel.viewModel.ensureInstalledAppsLoaded()
        }
        // The log names them
        if (page == VpnPage.CONNECTIONS) panel.viewModel.ensureInstalledAppsLoaded()
    }
    // Chosen apps on top once the list is there; not on each tap, so a row never moves away under the finger
    LaunchedEffect(page, state.editedRoute, installedApps.isEmpty()) {
        if (page == VpnPage.ROUTE_EDIT) {
            panel.viewModel.ensureInstalledAppsLoaded()
            val installed = installedApps.mapTo(HashSet()) { it.packageName }
            state.routeAppsPage.onTop = state.editedRoute?.let { panel.settings.appsOf(it, installed, panel.messages.context.packageName) }.orEmpty()
        }
    }
}

@Composable
private fun VpnPanelHeader(panel: VpnPanel) {
    val page = panel.pages.current
    val settings = panel.settings
    VpnPageHeader(
        title = if (page == VpnPage.ROUTE_EDIT) kindTitle(panel.state.editedRoute) else stringResource(page.titleRes),
        onBack = panel.pages::back
    ) {
        if (page == VpnPage.SERVER) {
            IconButton(onClick = { panel.addServer.open() }) {
                Icon(Icons.Default.Add, contentDescription = stringResource(R.string.vpn_add_server), tint = AppColors.primary)
            }
        }
        // Ads only always blocks, so there is nothing to switch
        if (page == VpnPage.ADBLOCK && !panel.status.isAdsOnly) {
            val label = stringResource(R.string.vpn_page_adblock)
            Switch(
                checked = settings.adBlockEnabled,
                onCheckedChange = { panel.save(settings.copy(adBlockEnabled = it)) },
                modifier = Modifier.semantics { contentDescription = label }
            )
        }
    }
}

@Composable
private fun VpnPageList(panel: VpnPanel, vibrate: () -> Unit, onOpenAdBlock: (() -> Unit)?, modifier: Modifier) {
    val page = panel.pages.current
    val status = panel.status
    val settings = panel.settings
    val setup = rememberVpnSetup(status.connection)
    val nodesByHostname = remember(panel.nodes) { panel.nodes.associateBy { it.hostname.lowercase() } }
    val parsedUrisById = remember(settings.profiles) { settings.profiles.associate { it.id to XrayConfigBuilder.parseVlessUri(it.vlessUri) } }
    val routeTrouble = if (status.isConnected) routeTroubleText(status.runtime) else null
    // Each page keeps its own scroll position
    val listStates = VpnPage.entries.associateWith { rememberLazyListState() }
    val hasRowsOfOneCard = page == VpnPage.SERVER || page == VpnPage.APPS || page == VpnPage.ROUTE_EDIT || page == VpnPage.CONNECTIONS
    LazyColumn(
        state = listStates.getValue(page),
        modifier = modifier,
        contentPadding = PaddingValues(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(if (hasRowsOfOneCard) 1.dp else Spacing.md)
    ) {
        when (page) {
            VpnPage.HOME -> if (setup.isShown(status.connection)) setupItem(panel, setup) else homeItems(panel, vibrate, onOpenAdBlock)
            VpnPage.SERVER -> serverItems(panel, parsedUrisById, nodesByHostname)
            VpnPage.ADBLOCK -> adBlockItems(panel)
            VpnPage.FILTER_LISTS -> vpnFilterListsPageItems(status.uiState, panel.state.adBlock, panel.adBlock)
            VpnPage.BROKEN_SITE -> vpnBrokenSitePageItems(
                status.uiState, panel.state.adBlock, status.isBlocking, status.adServer, panel.adBlockStart, panel.adBlock
            )
            VpnPage.APPS -> vpnAppsPageItems(
                status.uiState, panel.state.appsPage, status.isAdsOnly, { panel.save(it) }, panel.messages.context, panel.messages.messenger
            )
            VpnPage.ROUTES -> routesItems(panel, routeTrouble)
            VpnPage.ROUTE_EDIT -> vpnRouteEditPageItems(
                status.uiState, panel.state.editedRoute, panel.state.routeAppsPage, panel.messages.context.packageName, status.mainUse
            ) { panel.save(it) }
            VpnPage.SITE_ROUTE -> vpnSiteRoutePageItems(settings) { panel.save(it) }
            VpnPage.MORE -> moreItems(panel)
            VpnPage.CONNECTIONS -> vpnConnectionLogPageItems(settings, panel.state.connectionLog, status.isConnected, status.uiState.installedApps)
        }
    }
}

private fun LazyListScope.setupItem(panel: VpnPanel, setup: VpnSetupState) {
    val settings = panel.settings
    item(key = "vpn_setup") {
        VpnSetupCard(
            settings = settings,
            onAddServer = panel.addServer::open,
            onChoosePlace = { panel.save(settings.withPlace(it)) },
            onConnect = { panel.tunnel.connect(settings.activeProfile?.id) },
            onBlockAdsOnly = { panel.tunnel.startAdsOnly() },
            onSkip = setup::finish
        )
    }
}

private fun LazyListScope.homeItems(panel: VpnPanel, vibrate: () -> Unit, onOpenAdBlock: (() -> Unit)?) {
    val settings = panel.settings
    val status = panel.status
    item(key = "vpn_hero", contentType = "hero") {
        VpnHeroPowerCard(
            settings = settings,
            onToggleConnect = { currentlyActive ->
                vibrate()
                if (currentlyActive) panel.tunnel.stop()
                else if (settings.adBlockOnlyMode) panel.tunnel.startAdsOnly()
                else panel.tunnel.connect(settings.activeProfile?.id)
            },
            onOpenRecovery = { panel.open(VpnDialog.Recovery) },
            onOpenServers = { panel.pages.open(VpnPage.SERVER) },
            onSelectAdBlockOnly = { panel.save(settings.copy(adBlockOnlyMode = it), needsReconnect = false) }
        )
    }
    item(key = "vpn_home") {
        VpnHomeCard(
            settings = settings,
            server = status.server,
            isAdsOnly = status.isAdsOnly,
            isConnected = status.isConnected,
            routesDown = status.runtime.routesDown,
            standIns = status.runtime.standIns,
            activeRuleCount = if (status.isBlocking) status.runtime.adBlockDomainCount else 0,
            onOpenTraffic = { panel.open(VpnDialog.Traffic) },
            onOpen = { target -> if (target == VpnPage.ADBLOCK && onOpenAdBlock != null) onOpenAdBlock() else panel.pages.open(target) },
            onToggleAdBlock = { panel.save(settings.copy(adBlockEnabled = it)) },
            onChoosePlace = { panel.tunnel.changeNow(settings.withPlace(it)) },
            onKeepPlace = { panel.save(settings.copy(placeKept = it), needsReconnect = false) },
            onAutomaticRoutes = { panel.tunnel.changeNow(settings.withAutomaticRoutes()) }
        )
    }
}

private fun LazyListScope.serverItems(panel: VpnPanel, parsedUrisById: Map<String, ParsedVlessConfig?>, nodesByHostname: Map<String, FleetNode>) {
    val status = panel.status
    vpnServerPageItems(
        settings = panel.settings,
        state = VpnServerPageState(
            parsedUrisById = parsedUrisById,
            syncingProfileIds = status.uiState.syncingProfileIds,
            isTestingSpeed = status.uiState.isProbingDelays,
            runningProfileId = if (status.isConnected) status.runtime.activeProfileId else null,
            lastSwitchReason = if (status.isConnected) status.lastSwitchReason else "",
            mainUse = status.mainUse
        ),
        findLinkedNode = { server -> server.nodeHostname.takeIf { it.isNotBlank() }?.let { nodesByHostname[it.lowercase()] } },
        actions = panel.serverActions(),
        onChangeRule = { panel.save(it, needsReconnect = false) },
        onTestSpeed = { runLatencyTest(panel.viewModel, panel.messages.context, panel.messages.messenger) },
        onAddServer = panel.addServer::open,
        onOpenRoutes = { panel.pages.open(VpnPage.ROUTES) }
    )
}

private fun LazyListScope.adBlockItems(panel: VpnPanel) {
    val status = panel.status
    vpnAdBlockPageItems(
        settings = panel.settings,
        showsMainSwitch = panel.pages.root == VpnPage.ADBLOCK && !status.isAdsOnly,
        isBlocking = status.isBlocking,
        adServer = status.adServer,
        geositeRuleCount = status.uiState.geositeAdsCount,
        isAdsOnlyRunning = status.isAdsOnlyRunning,
        start = panel.adBlockStart,
        actions = panel.adBlock,
        onToggleAdsOnly = { isOn ->
            when {
                !isOn -> panel.tunnel.leaveAdsOnly()
                // Leaving a VPN sends traffic direct, so that needs a yes
                status.isTunnelActive && !status.isAdsOnlyRunning -> panel.open(VpnDialog.LeaveVpn)
                else -> panel.tunnel.startAdsOnly()
            }
        },
        onOpen = panel.pages::open
    )
}

private fun LazyListScope.routesItems(panel: VpnPanel, trouble: String?) {
    vpnRoutesPageItems(
        settings = panel.settings,
        trouble = trouble,
        standIns = if (panel.status.isConnected) panel.status.runtime.standIns else emptyList(),
        onChange = { panel.save(it) },
        // Like a tap on the place, so it also works at once
        onAutomatic = { panel.tunnel.changeNow(panel.settings.withAutomaticRoutes()) },
        onEdit = { kind ->
            panel.state.editedRoute = kind
            panel.state.routeAppsPage.query = ""
            panel.pages.open(VpnPage.ROUTE_EDIT)
        },
        onWrongSite = { panel.pages.open(VpnPage.SITE_ROUTE) }
    )
}

private fun LazyListScope.moreItems(panel: VpnPanel) {
    val settings = panel.settings
    val messages = panel.messages
    item(key = "vpn_more_everyday") {
        VpnEverydaySettingsCard(
            settings = settings,
            lanHttpPort = panel.status.runtime.lanHttpPort,
            lanSocksPort = panel.status.runtime.lanSocksPort,
            onCopyProxyAddress = { address ->
                ShareUtils.copyToClipboard(messages.context, address, "LAN Proxy", showLegacyToast = false)
                messages.show(messages.text(R.string.vpn_copied, address), FeedbackLevel.SUCCESS)
            },
            onPersistSettings = { updated, needsReconnect -> panel.save(updated, needsReconnect) }
        )
    }
    item(key = "vpn_more_tests") {
        SectionTitle(stringResource(R.string.vpn_tests_title), Modifier.padding(bottom = 4.dp))
        VpnServerTestsCard(
            settings = settings,
            onSelectInterval = { panel.save(settings.copy(autoCheckIntervalMinutes = it.minutes), needsReconnect = false) },
            onSelectProbeUrl = { url ->
                panel.save(settings.copy(probeTestUrl = url), needsReconnect = false)
                messages.show(messages.text(R.string.vpn_latency_address_set, url.removePrefix("https://").removePrefix("http://")), FeedbackLevel.INFO)
            }
        )
    }
    item(key = "vpn_more_events") {
        AppCard(contentPadding = PaddingValues(0.dp)) {
            NavRow(
                title = stringResource(R.string.vpn_report_row),
                hint = stringResource(R.string.vpn_report_row_hint),
                onClick = { panel.open(VpnDialog.Recovery) }
            )
        }
    }
    item(key = "vpn_latency_history") { VpnLatencyHistoryCard(profiles = settings.profiles) }
    item(key = "vpn_more_expert") {
        SectionTitle(stringResource(R.string.vpn_expert_title), Modifier.padding(bottom = 4.dp))
        VpnExpertCard(settings, onPersistSettings = { panel.save(it) }, onOpenSniTester = { panel.open(VpnDialog.SniTester) })
    }
}
