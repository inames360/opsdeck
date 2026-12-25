package com.opsdeck.app.ui.screens

import com.opsdeck.app.model.AppContainer
import com.opsdeck.app.ui.dashboard.HomeFastVpnCard
import com.opsdeck.app.ui.dashboard.HomeTailscaleCard
import com.opsdeck.app.ui.dashboard.PhoneStatusCard
import com.opsdeck.app.ui.dashboard.ServiceHealthCard

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.MonitorHeart
import androidx.compose.material.icons.filled.NetworkCheck
import androidx.compose.material.icons.filled.Radar
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Screenshot
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.Thermostat
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.opsdeck.app.model.AiGatewayStatus
import com.opsdeck.app.model.AlertSeverity
import com.opsdeck.app.model.FleetAlert
import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.model.FleetPoint
import com.opsdeck.app.model.SshConnectionManager
import com.opsdeck.app.model.SslCertificateInfo
import com.opsdeck.app.ui.components.AppCard
import com.opsdeck.app.ui.components.ChartSeries
import com.opsdeck.app.ui.components.ConfirmActionDialog
import com.opsdeck.app.ui.components.FleetSummary
import com.opsdeck.app.ui.components.HealthThresholds
import com.opsdeck.app.ui.components.HeartbeatBar
import com.opsdeck.app.ui.components.MetricTile
import com.opsdeck.app.ui.components.PhoneStatus
import com.opsdeck.app.ui.components.QuickActionButton
import com.opsdeck.app.ui.components.SectionHeader
import com.opsdeck.app.ui.components.StatusChip
import com.opsdeck.app.ui.components.StatusDot
import com.opsdeck.app.ui.components.StatusLevel
import com.opsdeck.app.ui.components.TimeSeriesChart
import com.opsdeck.app.ui.components.color
import com.opsdeck.app.ui.components.cpuLevel
import com.opsdeck.app.ui.components.formatBitRate
import com.opsdeck.app.ui.components.formatLastUpdatedText
import com.opsdeck.app.ui.components.healthLevel
import com.opsdeck.app.ui.components.isOnline
import com.opsdeck.app.ui.components.memLevel
import com.opsdeck.app.ui.components.shouldShowFirstProbeBanner
import com.opsdeck.app.ui.components.summarizeFleet
import com.opsdeck.app.ui.theme.AppColors
import com.opsdeck.app.ui.theme.AppTextStyles
import com.opsdeck.app.ui.theme.Spacing
import java.util.Locale
import kotlinx.coroutines.delay

/** Everything the dashboard renders; built by MainScreen so the screen itself stays stateless and previewable. */
@Immutable
data class DashboardState(
    val nodes: List<FleetNode>,
    val alerts: List<FleetAlert>,
    val healthScore: Int,
    val aiStatus: AiGatewayStatus,
    val sslCerts: List<SslCertificateInfo>,
    val fleetSeries: List<FleetPoint>,
    val nodeBeats: Map<String, List<StatusLevel>>,
    val phone: PhoneStatus,
    val routingMode: String,
    val isRefreshing: Boolean,
    val lastRefreshMs: Long,
    val liveRefreshSeconds: Int = 0,
    val isLiveRefreshedThisSession: Boolean = false,
    /** Triage-queue severity counts (include TLS incidents) so chips match the bell; null = count node alerts. */
    val incidentCritical: Int? = null,
    val incidentWarning: Int? = null
)

enum class DashboardAction(val label: String, val icon: ImageVector, val needsNode: Boolean = false) {
    REFRESH("Refresh", Icons.Default.Refresh),
    SSH("SSH", Icons.Default.Terminal, needsNode = true),
    FILES("Files", Icons.Default.Folder, needsNode = true),
    LOGS("Logs", Icons.Default.Description, needsNode = true),
    REBOOT("Reboot", Icons.Default.RestartAlt, needsNode = true),
    NOC("NOC Wall", Icons.Default.MonitorHeart),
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
    onOpenRegion: (String) -> Unit = { onOpenNodes() },
    onOpenTerminal: ((FleetNode) -> Unit)? = null,
    onOpenVpn: () -> Unit = {},
    onOpenConfigImport: (() -> Unit)? = null
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val secPrefs = remember(context) { com.opsdeck.app.model.AppContainer.get(context).securityPreferences }
    var importBannerDismissed by remember {
        androidx.compose.runtime.mutableStateOf(
            secPrefs.getConfigValue(com.opsdeck.app.config.ConfigDeviceBridge.KEY_IMPORT_BANNER_DISMISSED) == "true"
        )
    }
    val hasUserImported = remember(state.nodes.size) {
        secPrefs.getConfigValue(com.opsdeck.app.config.ConfigDeviceBridge.KEY_USER_IMPORT_DONE) == "true"
    }
    val showPublicImportBanner = shouldShowPublicImportOnboarding(
        isPrivateFlavor = com.opsdeck.app.BuildConfig.PRIVATE_DATA_FLAVOR,
        hasUserImported = hasUserImported,
        isDismissed = importBannerDismissed
    ) && onOpenConfigImport != null

    // Computed once per node list change and shared across Hero, ResourceGrid, and ServiceHealthCard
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
                                    text = "Get Started — Import Your Config",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = AppColors.textPrimary
                                )
                                Text(
                                    text = "No data is bundled with this build. Import an opsdeck-config.json in Settings › Backup, or add servers in Nodes.",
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
                                        Text("Dismiss")
                                    }
                                    Spacer(Modifier.width(Spacing.xs))
                                    Button(onClick = { onOpenConfigImport?.invoke() }) {
                                        Text("Import Config")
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
                            onClickLabel = "Run first probe",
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
                                    text = "Tap Refresh to run the first probe",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = AppColors.textPrimary
                                )
                            }
                        }
                    }
                }
                item(key = "home_fast_vpn") {
                    HomeFastVpnCard(onOpenVpn = onOpenVpn)
                }
                item(key = "home_tailscale") {
                    HomeTailscaleCard()
                }
                item(key = "hero") {
                    HealthHero(
                        state = state,
                        online = summary.online,
                        total = summary.total,
                        onRefresh = onRefresh,
                        onOpenAlerts = onOpenAlerts,
                        onOpenRegion = onOpenRegion
                    )
                }
                item(key = "resources") {
                    ResourceGrid(
                        nodes = state.nodes,
                        summary = summary,
                        firstProbePending = firstProbePending,
                        onOpenNodes = onOpenNodes
                    )
                }
                item(key = "actions") {
                    QuickActionsCard(hasNodes = state.nodes.isNotEmpty(), onAction = onAction)
                }
                item(key = "services_performance") {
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
                        PerformanceCard(series = state.fleetSeries, modifier = cardModifier)
                    }
                }
                item(key = "nodes_phone") {
                    PairedRow(wide = wide) { cardModifier ->
                        NodeStatusBoard(
                            state = state,
                            onOpenNode = onOpenNode,
                            onOpenNodes = onOpenNodes,
                            onOpenTerminal = onOpenTerminal,
                            modifier = cardModifier
                        )
                        PhoneStatusCard(phone = state.phone, routingMode = state.routingMode, modifier = cardModifier)
                    }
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

/**
 * Maintenance-first status line and indicators:
 * Shows "Last Updated: X minutes ago", "Cached Data" vs "Fresh Data", and "SSH Connected" / "SSH Reusing Session" / "SSH Disconnected".
 */
@Composable
internal fun RefreshStatusLine(
    lastRefreshMs: Long,
    liveRefreshSeconds: Int,
    isRefreshing: Boolean,
    isLiveRefreshedThisSession: Boolean,
    poolSummary: SshConnectionManager.PoolSummary,
    onRefresh: () -> Unit
) {
    val lineContext = androidx.compose.ui.platform.LocalContext.current
    val sshSession = remember(lineContext) { AppContainer.get(lineContext).sshSession }
    val lifecycleOwner = LocalLifecycleOwner.current
    val nowMs by produceState(
        initialValue = System.currentTimeMillis(),
        key1 = lastRefreshMs,
        key2 = lifecycleOwner
    ) {
        value = System.currentTimeMillis()
        if (lastRefreshMs <= 0L) return@produceState
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                val now = System.currentTimeMillis()
                value = now
                val ageMs = (now - lastRefreshMs).coerceAtLeast(0L)
                delay(if (ageMs < 60_000L) 10_000L else 60_000L)
            }
        }
    }

    val isFresh = isLiveRefreshedThisSession && lastRefreshMs > 0L && (nowMs - lastRefreshMs) < 5 * 60_000L
    val dataStateLabel = if (isFresh) "Fresh Data" else "Cached Data"
    val dataStateLevel = if (isFresh) StatusLevel.OK else StatusLevel.UNKNOWN

    val sshLabel = poolSummary.statusLabel
    val sshLevel = if (poolSummary.connectedSessions > 0) StatusLevel.OK else StatusLevel.UNKNOWN

    val autoRefreshText = when {
        liveRefreshSeconds <= 0 -> "auto-refresh off"
        liveRefreshSeconds >= 60 -> "auto every ${liveRefreshSeconds / 60}m"
        else -> "auto every ${liveRefreshSeconds}s"
    }

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (liveRefreshSeconds > 0) {
                // An endless pulse would redraw the screen all the time
                StatusDot(level = StatusLevel.OK, size = 8.dp, pulse = isRefreshing)
            }
            Text(
                text = buildString {
                    append(if (isRefreshing) "Refreshing over SSH…" else formatLastUpdatedText(lastRefreshMs, nowMs))
                    append(" · ")
                    append(autoRefreshText)
                },
                style = MaterialTheme.typography.bodySmall,
                color = AppColors.textMuted
            )
        }
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            StatusChip(
                text = dataStateLabel,
                level = dataStateLevel,
                onClickLabel = "Refresh now",
                onClick = if (!isRefreshing) onRefresh else null
            )
            StatusChip(
                text = sshLabel,
                level = sshLevel
            )
            if (poolSummary.connectedSessions > 0) {
                val disconnectScope = rememberCoroutineScope()
                var confirmDisconnect by remember { mutableStateOf(false) }
                StatusChip(
                    text = "Disconnect SSH",
                    level = StatusLevel.WARNING,
                    onClickLabel = "Disconnect all SSH sessions",
                    onClick = { confirmDisconnect = true }
                )
                if (confirmDisconnect) {
                    val count = poolSummary.connectedSessions
                    ConfirmActionDialog(
                        title = "Disconnect SSH?",
                        message = "This closes $count open SSH session${if (count == 1) "" else "s"}, " +
                            "including terminal tabs and file transfers.",
                        confirmLabel = "Disconnect",
                        onConfirm = {
                            disconnectScope.launch(Dispatchers.IO) {
                                sshSession.disconnectConnectedSessions("dashboard_manual_disconnect")
                            }
                        },
                        onDismiss = { confirmDisconnect = false }
                    )
                }
            }
        }
    }
}

@Composable
private fun QuickActionsCard(hasNodes: Boolean, onAction: (DashboardAction) -> Unit) {
    AppCard(contentPadding = PaddingValues(horizontal = Spacing.sm, vertical = Spacing.md)) {
        SectionHeader(title = "Quick actions", modifier = Modifier.padding(horizontal = Spacing.sm))
        Spacer(Modifier.height(Spacing.sm))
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

@Composable
private fun NodeStatusBoard(
    state: DashboardState,
    onOpenNode: (FleetNode) -> Unit,
    onOpenNodes: () -> Unit,
    modifier: Modifier = Modifier,
    onOpenTerminal: ((FleetNode) -> Unit)? = null
) {
    val ordered = remember(state.nodes) {
        state.nodes.sortedWith(
            compareBy<FleetNode>(
                {
                    when (it.healthLevel()) {
                        StatusLevel.CRITICAL -> 0
                        StatusLevel.WARNING -> 1
                        StatusLevel.OK -> 2
                        StatusLevel.UNKNOWN -> 3
                    }
                },
                { it.hostname }
            )
        )
    }
    AppCard(modifier = modifier, contentPadding = PaddingValues(vertical = Spacing.sm)) {
        SectionHeader(
            title = "Node status",
            subtitle = "Recent checks per node",
            modifier = Modifier.padding(start = Spacing.lg, end = Spacing.sm, top = Spacing.xs),
            action = { TextButton(onClick = onOpenNodes) { Text("All nodes") } }
        )
        if (ordered.isEmpty()) {
            Text(
                text = "No fleet nodes configured yet — tap All nodes to add a server or import a config.",
                style = MaterialTheme.typography.bodySmall,
                color = AppColors.textSecondary,
                modifier = Modifier.padding(horizontal = Spacing.lg, vertical = Spacing.md)
            )
        }
        ordered.forEach { node ->
            val level = node.healthLevel()
            val beats = state.nodeBeats[node.hostname.lowercase()].orEmpty()
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 52.dp)
                    .clickable(onClickLabel = "Open ${node.hostname}", role = Role.Button) { onOpenNode(node) }
                    .padding(start = Spacing.lg, end = if (onOpenTerminal != null) Spacing.xs else Spacing.lg, top = 6.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                StatusDot(level = level)
                Spacer(Modifier.width(10.dp))
                Column(modifier = Modifier.weight(0.38f)) {
                    Text(text = node.hostname, style = AppTextStyles.metricMedium, color = AppColors.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(text = node.regionShortCode, style = MaterialTheme.typography.labelSmall, color = AppColors.textMuted)
                }
                HeartbeatBar(beats = beats, modifier = Modifier.weight(0.62f))
                Spacer(Modifier.width(Spacing.sm))
                val hasValidNodePing = node.isOnline &&
                    node.networkSpeed.pingMs > 0 &&
                    com.opsdeck.app.model.RealNetworkProbeEngine.validatePingSanity(
                        node,
                        node.networkSpeed.pingMs.toLong(),
                        node.networkSpeed.lastMeasuredRoute
                    )
                Text(
                    text = when {
                        !node.isOnline -> "down"
                        // Route and hop detail live in the node sheet; the row keeps room for the heartbeat bar
                        hasValidNodePing -> "${node.networkSpeed.pingMs} ms"
                        node.networkSpeed.lastMeasuredRoute.contains("Suspicious", ignoreCase = true) -> "suspicious"
                        else -> "--"
                    },
                    modifier = Modifier.widthIn(max = 96.dp),
                    style = AppTextStyles.mono,
                    color = if (node.isOnline) AppColors.textSecondary else AppColors.danger,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (onOpenTerminal != null) {
                    IconButton(onClick = { onOpenTerminal(node) }) {
                        Icon(
                            imageVector = Icons.Default.Terminal,
                            contentDescription = "Open SSH terminal on ${node.hostname}",
                            tint = AppColors.primary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }
        }
    }
}

internal fun shouldShowPublicImportOnboarding(
    isPrivateFlavor: Boolean,
    hasUserImported: Boolean,
    isDismissed: Boolean
): Boolean = !isPrivateFlavor && !hasUserImported && !isDismissed
