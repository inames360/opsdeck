package com.opsdeck.app.ui.screens

import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import com.opsdeck.app.model.AppContainer
import com.opsdeck.app.ui.dashboard.HomeFastVpnCard
import com.opsdeck.app.ui.dashboard.HomeTailscaleCard
import com.opsdeck.app.ui.dashboard.PhoneStatusCard
import com.opsdeck.app.ui.dashboard.ServiceHealthCard
import com.opsdeck.app.ui.dashboard.UnfinishedIpChangeCards

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.MonitorHeart
import androidx.compose.material.icons.filled.Radar
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Screenshot
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import com.opsdeck.app.model.AiGatewayStatus
import com.opsdeck.app.model.FleetAlert
import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.model.FleetPoint
import com.opsdeck.app.model.TriageIncident
import com.opsdeck.app.model.SslCertificateInfo
import com.opsdeck.app.ui.components.AppCard
import com.opsdeck.app.ui.components.PhoneStatus
import com.opsdeck.app.ui.components.QuickActionButton
import com.opsdeck.app.ui.components.StatusLevel
import com.opsdeck.app.ui.components.color
import com.opsdeck.app.ui.components.shouldShowFirstProbeBanner
import com.opsdeck.app.ui.components.summarizeFleet
import com.opsdeck.app.ui.theme.AppColors
import com.opsdeck.app.ui.theme.Spacing

/** Everything the dashboard renders; built by MainScreen so the screen itself stays stateless and previewable. */
@Immutable
data class DashboardState(
    val nodes: List<FleetNode>,
    val alerts: List<FleetAlert>,
    val aiStatus: AiGatewayStatus,
    val sslCerts: List<SslCertificateInfo>,
    val fleetSeries: List<FleetPoint>,
    val nodeBeats: Map<String, List<StatusLevel>>,
    val phone: PhoneStatus,
    val routingMode: String,
    val isRefreshing: Boolean,
    val lastRefreshMs: Long,
    /** The triage queue (it includes certificates), so Home and the bell agree; null = use [alerts]. */
    val incidents: List<TriageIncident>? = null
)

enum class DashboardAction(val label: String, val icon: ImageVector, val needsNode: Boolean = false) {
    SSH("Terminal", Icons.Default.Terminal, needsNode = true),
    FILES("Files", Icons.Default.Folder, needsNode = true),
    LOGS("Logs", Icons.Default.Description, needsNode = true),
    REBOOT("Reboot", Icons.Default.RestartAlt, needsNode = true),
    NOC("NOC wall", Icons.Default.MonitorHeart),
    DIAGNOSE("Diagnose", Icons.Default.Radar),
    SPEED_TEST("Speed test", Icons.Default.Speed),
    SCREENSHOT("Screenshot", Icons.Default.Screenshot)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DashboardScreen(
    state: DashboardState,
    onRefresh: () -> Unit,
    onOpenAlerts: () -> Unit,
    onOpenNode: (FleetNode) -> Unit,
    onOpenNodes: () -> Unit,
    onOpenServices: () -> Unit,
    onOpenSsl: () -> Unit,
    onOpenDns: () -> Unit,
    onAction: (DashboardAction) -> Unit,
    modifier: Modifier = Modifier,
    onOpenTerminal: ((FleetNode) -> Unit)? = null,
    onOpenVpn: () -> Unit = {},
    onOpenConfigImport: (() -> Unit)? = null
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val secPrefs = remember(context) { com.opsdeck.app.model.AppContainer.get(context).securityPreferences }
    var importBannerDismissed by remember {
        androidx.compose.runtime.mutableStateOf(
            secPrefs.rawPrefs().contains(com.opsdeck.app.config.ConfigDeviceBridge.KEY_IMPORT_BANNER_DISMISSED)
        )
    }
    val hasUserImported = remember(state.nodes.size) {
        secPrefs.rawPrefs().contains(com.opsdeck.app.config.ConfigDeviceBridge.KEY_USER_IMPORT_DONE)
    }
    val showPublicImportBanner = shouldShowPublicImportOnboarding(
        isPrivateFlavor = com.opsdeck.app.BuildConfig.PRIVATE_DATA_FLAVOR,
        hasUserImported = hasUserImported,
        isDismissed = importBannerDismissed
    ) && onOpenConfigImport != null

    // Computed once per node list change and shared by the cards below
    val summary = remember(state.nodes) { summarizeFleet(state.nodes) }
    val firstProbePending = summary.lastProbeMs == 0L && state.isRefreshing
    val showFirstProbeBanner = remember(state.nodes) { shouldShowFirstProbeBanner(state.nodes) }

    PullToRefreshBox(
        isRefreshing = state.isRefreshing,
        onRefresh = onRefresh,
        modifier = modifier.fillMaxSize()
    ) {
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            // Content width (the navigation rail is already excluded); two cards of ~340 dp each, like a phone's
            val wide = maxWidth >= 720.dp
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = Spacing.lg, end = Spacing.lg, top = Spacing.sm, bottom = Spacing.xl),
                verticalArrangement = Arrangement.spacedBy(Spacing.md)
            ) {
                if (showPublicImportBanner) {
                    item(key = "public_import_onboarding_banner") {
                        AppCard(contentPadding = PaddingValues(horizontal = Spacing.md, vertical = Spacing.sm)) {
                            Column(verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                                Text(
                                    text = "Bring your setup",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = AppColors.textPrimary
                                )
                                Text(
                                    text = "Import your opsdeck-config.json, or add your servers one by one in Nodes.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = AppColors.textSecondary
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.End,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    TextButton(onClick = {
                                        importBannerDismissed = true
                                        secPrefs.rawPrefs().edit()
                                            .putString(com.opsdeck.app.config.ConfigDeviceBridge.KEY_IMPORT_BANNER_DISMISSED, "true")
                                            .apply()
                                    }) {
                                        Text("Not now")
                                    }
                                    Spacer(Modifier.width(Spacing.xs))
                                    Button(onClick = { onOpenConfigImport?.invoke() }) {
                                        Text("Import config")
                                    }
                                }
                            }
                        }
                    }
                }
                if (showFirstProbeBanner) {
                    item(key = "first_probe_banner") {
                        AppCard(
                            onClick = onRefresh,
                            onClickLabel = "Check all nodes",
                            contentPadding = PaddingValues(horizontal = Spacing.md, vertical = Spacing.sm)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Refresh,
                                    contentDescription = null,
                                    tint = AppColors.primary,
                                    modifier = Modifier.size(18.dp)
                                )
                                Text(
                                    text = "Check your nodes for the first time",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = AppColors.textPrimary
                                )
                            }
                        }
                    }
                }
                item(key = "status") {
                    Column(verticalArrangement = Arrangement.spacedBy(Spacing.md)) {
                        UnfinishedIpChangeCards(state.nodes)
                        HomeStatusCard(state = state, online = summary.online, onOpenAlerts = onOpenAlerts, onOpenNodes = onOpenNodes, onOpenNode = onOpenNode)
                    }
                }
                item(key = "home_fast_vpn") {
                    PairedRow(wide = wide) { cardModifier ->
                        HomeFastVpnCard(onOpenVpn = onOpenVpn, modifier = cardModifier)
                        HomeTailscaleCard(modifier = cardModifier)
                    }
                }
                item(key = "actions") {
                    QuickActionsCard(hasNodes = state.nodes.isNotEmpty(), onAction = onAction)
                }
                item(key = "nodes_load") {
                    PairedRow(wide = wide) { cardModifier ->
                        HomeNodesCard(state, onOpenNode, onOpenNodes, onOpenTerminal, cardModifier)
                        HomeLoadCard(state.nodes, summary, firstProbePending, onOpenNodes, cardModifier)
                    }
                }
                item(key = "services_phone") {
                    PairedRow(wide = wide) { cardModifier ->
                        ServiceHealthCard(
                            state = state,
                            summary = summary,
                            onOpenServices = onOpenServices,
                            onOpenSsl = onOpenSsl,
                            onOpenDns = onOpenDns,
                            onOpenAlerts = onOpenAlerts,
                            modifier = cardModifier
                        )
                        PhoneStatusCard(phone = state.phone, routingMode = state.routingMode, modifier = cardModifier)
                    }
                }
                item(key = "performance") {
                    PerformanceCard(series = state.fleetSeries, modifier = Modifier.fillMaxWidth())
                }
            }
        }
    }
}

/** Two cards side by side on wide screens, stacked on phones. */
@Composable
private fun PairedRow(wide: Boolean, content: @Composable (Modifier) -> Unit) {
    if (wide) {
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.md), verticalAlignment = Alignment.Top) {
            content(Modifier.weight(1f))
        }
    } else {
        Column(verticalArrangement = Arrangement.spacedBy(Spacing.md)) {
            content(Modifier.fillMaxWidth())
        }
    }
}

@Composable
private fun QuickActionsCard(hasNodes: Boolean, onAction: (DashboardAction) -> Unit) {
    AppCard(contentPadding = PaddingValues(horizontal = Spacing.sm, vertical = Spacing.sm)) {
        DashboardAction.entries.chunked(4).forEach { row ->
            Row(modifier = Modifier.fillMaxWidth()) {
                row.forEach { action ->
                    QuickActionButton(
                        icon = action.icon,
                        label = action.label,
                        onClick = { onAction(action) },
                        tint = if (action == DashboardAction.REBOOT) AppColors.danger else AppColors.primary,
                        // Node actions open a node picker; with no servers that picker would be empty
                        enabled = hasNodes || !action.needsNode,
                        modifier = Modifier.weight(1f)
                    )
                }
                repeat(4 - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

internal fun shouldShowPublicImportOnboarding(
    isPrivateFlavor: Boolean,
    hasUserImported: Boolean,
    isDismissed: Boolean
): Boolean = !isPrivateFlavor && !hasUserImported && !isDismissed
