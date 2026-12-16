package com.opsdeck.app.ui.components

import com.opsdeck.app.model.AppContainer
import com.opsdeck.app.model.SshCommands
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CleaningServices
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.NetworkCheck
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.PublishedWithChanges
import androidx.compose.material.icons.filled.QrCode2
import androidx.compose.material.icons.filled.Radar
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.Thermostat
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.opsdeck.app.model.FleetNode
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.VpnKey
import com.opsdeck.app.model.IpTargetType
import com.opsdeck.app.model.MetricSample
import com.opsdeck.app.model.NodeCapabilities
import com.opsdeck.app.model.SshCommandCatalog
import com.opsdeck.app.ui.vpn.RealitySniTesterDialog
import com.opsdeck.app.vpn.RealitySniServerUpdater
import com.opsdeck.app.ui.theme.AppColors
import com.opsdeck.app.ui.theme.AppTextStyles
import com.opsdeck.app.ui.theme.Spacing
import java.util.Locale
import kotlinx.coroutines.CoroutineScope

private data class PendingMaintenance(val label: String, val command: String, val successMessage: String, val warning: String)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NodeDetailSheet(
    node: FleetNode?,
    onDismiss: () -> Unit,
    onCopyText: (String) -> Unit,
    onNodeUpdated: (FleetNode) -> Unit = {},
    onOpenSshTerminal: ((FleetNode) -> Unit)? = null,
    history: List<MetricSample> = emptyList(),
    onRemoveCustomNode: ((FleetNode) -> Unit)? = null,
    // Long-lived scope from the caller so refreshes and maintenance actions survive the sheet closing
    actionScope: CoroutineScope? = null,
    nodeDetailViewModel: NodeDetailViewModel = viewModel()
) {
    if (node == null) return

    val context = LocalContext.current
    val sheetScope = rememberCoroutineScope()
    val scope = actionScope ?: sheetScope
    val banner = rememberErrorBoundary()
    val scrollState = rememberScrollState()

    var showDiagnosticsSheet by rememberSaveable(node.hostname) { mutableStateOf(false) }
    var showProxyDialog by rememberSaveable(node.hostname) { mutableStateOf(false) }
    var showRealitySniDialog by rememberSaveable(node.hostname) { mutableStateOf(false) }
    var showSftpExplorer by rememberSaveable(node.hostname) { mutableStateOf(false) }
    var showSystemLogs by rememberSaveable(node.hostname) { mutableStateOf(false) }
    var showMigrateIpDialog by rememberSaveable(node.hostname) { mutableStateOf(false) }
    var initialIpTargetType by remember(node.hostname) { mutableStateOf(IpTargetType.PUBLIC_IP) }
    var pendingConfirm by remember(node.hostname) { mutableStateOf<PendingMaintenance?>(null) }
    var showRemoveHostConfirm by remember(node.hostname) { mutableStateOf(false) }
    val detailState by nodeDetailViewModel.uiState.collectAsStateWithLifecycle()
    val isCustomHost = remember(node.hostname) { nodeDetailViewModel.isCustomHost(node.hostname) }
    val activeMaintenanceTask = detailState.activeMaintenanceTask
    val isRefreshing = detailState.isRefreshing
    val refreshedInSheet = detailState.wasRefreshedInSheet(node.hostname)

    // Render child ModalBottomSheets exclusively to avoid stacking multiple ModalBottomSheets simultaneously
    if (showDiagnosticsSheet) {
        NetworkDiagnosticsSheet(
            initialNode = node,
            onDismiss = { showDiagnosticsSheet = false },
            onNodeUpdated = onNodeUpdated
        )
        return
    }
    if (showSftpExplorer) {
        SftpExplorerSheet(node = node, onDismiss = { showSftpExplorer = false })
        return
    }
    if (showSystemLogs) {
        SystemLogsSheet(node = node, onDismiss = { showSystemLogs = false })
        return
    }

    fun refreshNode() {
        nodeDetailViewModel.refreshNode(node = node, onNodeUpdated = onNodeUpdated)
    }

    fun executeMaintenanceAction(label: String, command: String, successMessage: String) {
        nodeDetailViewModel.executeMaintenanceAction(
            node = node,
            label = label,
            command = command,
            successMessage = successMessage,
            onClearBanner = { banner.clear() },
            onSuccess = { banner.reportSuccess(it) },
            onMessage = { banner.reportMessage(it) },
            onError = { banner.reportError(it) },
            onNodeUpdated = onNodeUpdated
        )
    }

    val level = node.healthLevel()
    val res = node.resources
    val caps = remember(node) { NodeCapabilities.forNode(node) }
    val recent = remember(history) { history.takeLast(60) }
    val cpuPoints = remember(recent) { recent.map { it.cpuPercent } }
    val memPoints = remember(recent) { recent.map { it.memPercent } }
    val beatLevels = remember(recent) { recent.map { it.level() } }
    val sshSession = remember(context) { AppContainer.get(context).sshSession }
    val sshRevision by sshSession.stateRevision.collectAsStateWithLifecycle()
    val (sshLiveLabel, sshLiveLevel) = remember(node, sshRevision) { node.liveSshSessionStatus(sshSession.connectionStatus(node)) }

    AppBottomSheet(onDismiss = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(scrollState)
                .padding(horizontal = Spacing.lg),
            verticalArrangement = Arrangement.spacedBy(Spacing.md)
        ) {
            // Header
            Row(verticalAlignment = Alignment.CenterVertically) {
                StatusDot(level = level, size = 14.dp)
                Spacer(Modifier.width(Spacing.md))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = node.hostname,
                        style = MaterialTheme.typography.headlineSmall.merge(AppTextStyles.metricLarge),
                        color = AppColors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "${node.regionDisplayName} · ${node.architecture} · ${node.roles.firstOrNull() ?: node.provider}",
                        style = MaterialTheme.typography.bodySmall,
                        color = AppColors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                IconButton(onClick = onDismiss) {
                    Icon(imageVector = Icons.Default.Close, contentDescription = "Close node details")
                }
            }
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
                verticalAlignment = Alignment.CenterVertically
            ) {
                StatusChip(text = node.healthLabel(), level = level)
                StatusChip(text = if (refreshedInSheet) "Fresh Data" else "Cached Data", level = if (refreshedInSheet) StatusLevel.OK else StatusLevel.UNKNOWN)
                StatusChip(text = sshLiveLabel, level = sshLiveLevel)
                val hasValidDetailPing = node.isOnline &&
                    node.networkSpeed.pingMs > 0 &&
                    com.opsdeck.app.model.RealNetworkProbeEngine.validatePingSanity(
                        node,
                        node.networkSpeed.pingMs.toLong(),
                        node.networkSpeed.lastMeasuredRoute
                    )
                if (hasValidDetailPing) {
                    val pingText = if (node.networkSpeed.hopCount > 0)
                        "${node.networkSpeed.pingMs} ms (${node.networkSpeed.hopCount}n) · ${node.networkSpeed.lastMeasuredRoute}"
                    else
                        "${node.networkSpeed.pingMs} ms · ${node.networkSpeed.lastMeasuredRoute}"
                    StatusChip(text = pingText, level = node.pingLevel())
                } else if (node.isOnline && node.networkSpeed.lastMeasuredRoute.contains("Suspicious", ignoreCase = true)) {
                    StatusChip(text = node.networkSpeed.lastMeasuredRoute, level = StatusLevel.WARNING)
                }
            }
            Text(
                text = formatLastUpdatedText(res.probedAtMs),
                style = MaterialTheme.typography.labelMedium,
                color = AppColors.textMuted
            )

            ErrorBoundaryBanner(controller = banner, onRetry = { refreshNode() })

            // Quick actions
            AppCard(contentPadding = PaddingValues(horizontal = Spacing.xs, vertical = Spacing.sm)) {
                val actions = buildList {
                    if (onOpenSshTerminal != null && caps.supportsSsh) {
                        add(Triple("Terminal", Icons.Default.Terminal) { onOpenSshTerminal(node) })
                    }
                    if (caps.supportsSsh) {
                        add(Triple("Files", Icons.Default.Folder) { showSftpExplorer = true })
                        add(Triple("Logs", Icons.Default.Description) { showSystemLogs = true })
                    }
                    if (caps.hasReIp) {
                        add(Triple("Re-IP", Icons.Default.PublishedWithChanges) {
                            initialIpTargetType = IpTargetType.PUBLIC_IP
                            showMigrateIpDialog = true
                        })
                    }
                    if (caps.hasXrayProxy) {
                        add(Triple("Proxy QR", Icons.Default.QrCode2) { showProxyDialog = true })
                    }
                    if (caps.hasRealityXray) {
                        add(Triple("REALITY SNI", Icons.Default.VpnKey) { showRealitySniDialog = true })
                    }
                    add(Triple("Diagnose", Icons.Default.Radar) { showDiagnosticsSheet = true })
                    add(Triple("Share", Icons.Default.Share) { ShareUtils.shareText(context, "${node.hostname} status", ShareUtils.nodeReport(node)) })
                    add(Triple(if (isRefreshing) "Refreshing" else "Refresh", Icons.Default.Refresh) { refreshNode() })
                }
                actions.chunked(4).forEach { row ->
                    Row(modifier = Modifier.fillMaxWidth()) {
                        row.forEach { (label, icon, action) ->
                            QuickActionButton(icon = icon, label = label, onClick = action, modifier = Modifier.weight(1f))
                        }
                        repeat(4 - row.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }

            // Live metrics
            Row(horizontalArrangement = Arrangement.spacedBy(Spacing.md)) {
                MetricTile(
                    label = "CPU",
                    value = formatPercent(res.cpuFraction),
                    unit = "%",
                    level = node.cpuLevel(),
                    icon = Icons.Default.Speed,
                    progress = res.cpuFraction ?: 0f,
                    caption = if (res.load >= 0) "Load ${res.load}${if (res.cpuCores > 0) " · ${res.cpuCores} cores" else ""}" else "Load --",
                    modifier = Modifier.weight(1f)
                )
                MetricTile(
                    label = "Memory",
                    value = formatPercent(res.memoryUsedFraction),
                    unit = "%",
                    level = node.memLevel(),
                    icon = Icons.Default.Memory,
                    progress = res.memoryUsedFraction ?: 0f,
                    caption = if (res.memoryAvailableMb >= 0) "${res.memoryAvailableMb} MB free" else "Free --",
                    modifier = Modifier.weight(1f)
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(Spacing.md)) {
                MetricTile(
                    label = "Disk /",
                    value = formatPercent(res.diskUsedFraction),
                    unit = "%",
                    level = node.diskLevel(),
                    icon = Icons.Default.Storage,
                    progress = res.diskUsedFraction ?: 0f,
                    caption = "${res.diskFree} free",
                    modifier = Modifier.weight(1f)
                )
                if (res.temperatureC > 0) {
                    MetricTile(
                        label = "Temperature",
                        value = String.format(Locale.US, "%.0f", res.temperatureC),
                        unit = "°C",
                        level = node.tempLevel(),
                        icon = Icons.Default.Thermostat,
                        caption = "Hottest sensor",
                        modifier = Modifier.weight(1f)
                    )
                } else {
                    val validTilePing = node.isOnline &&
                        node.networkSpeed.pingMs > 0 &&
                        com.opsdeck.app.model.RealNetworkProbeEngine.validatePingSanity(
                            node,
                            node.networkSpeed.pingMs.toLong(),
                            node.networkSpeed.lastMeasuredRoute
                        )
                    MetricTile(
                        label = "Latency",
                        value = if (validTilePing) "${node.networkSpeed.pingMs}" else "--",
                        unit = "ms",
                        level = node.pingLevel(),
                        icon = Icons.Default.NetworkCheck,
                        caption = if (node.networkSpeed.hopCount > 0) "${node.networkSpeed.hopCount}n · Route: ${node.networkSpeed.lastMeasuredRoute}" else "Route: ${node.networkSpeed.lastMeasuredRoute}",
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            // History
            AppCard {
                SectionHeader(title = "History", subtitle = if (recent.isEmpty()) "Builds up with each refresh" else "Last ${recent.size} checks")
                Spacer(Modifier.height(Spacing.md))
                TimeSeriesChart(
                    series = listOf(
                        ChartSeries("CPU", cpuPoints, AppColors.primary, cpuPoints.lastOrNull { it >= 0 }?.let { "${it.toInt()}%" }),
                        ChartSeries("Memory", memPoints, AppColors.accent, memPoints.lastOrNull { it >= 0 }?.let { "${it.toInt()}%" })
                    ),
                    description = "${node.hostname} CPU and memory over the last ${recent.size} checks",
                    fixedMax = 100f,
                    axisFormatter = { "${it.toInt()}%" },
                    height = 120.dp
                )
                Spacer(Modifier.height(Spacing.sm))
                HeartbeatBar(beats = beatLevels, modifier = Modifier.fillMaxWidth(), slots = 30)
            }

            // Maintenance
            AppCard(contentPadding = PaddingValues(vertical = Spacing.sm)) {
                SectionHeader(
                    title = "Maintenance",
                    modifier = Modifier.padding(horizontal = Spacing.lg, vertical = Spacing.xs),
                    action = {
                        if (activeMaintenanceTask != null) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                Text(text = activeMaintenanceTask.orEmpty(), style = MaterialTheme.typography.labelMedium, color = AppColors.primary)
                            }
                        }
                    }
                )
                if (caps.supportsSsh) {
                    MaintenanceRow(
                        icon = Icons.Default.CleaningServices,
                        title = "Clear page cache",
                        subtitle = "Frees cached RAM (sync + drop_caches)",
                        enabled = activeMaintenanceTask == null,
                        onClick = {
                            executeMaintenanceAction(
                                label = "Clear cache",
                                command = SshCommandCatalog.CLEAR_KERNEL_CACHE,
                                successMessage = "Page cache cleared on ${node.hostname}"
                            )
                        }
                    )
                }
                if (caps.hasXrayProxy) {
                    MaintenanceRow(
                        icon = Icons.Default.RestartAlt,
                        title = "Restart Xray",
                        subtitle = "Proxy users reconnect after a few seconds",
                        enabled = activeMaintenanceTask == null,
                        onClick = {
                            pendingConfirm = PendingMaintenance(
                                label = "Restart Xray",
                                command = SshCommandCatalog.RESTART_XRAY,
                                successMessage = "Xray restarted on ${node.hostname}",
                                warning = "Active proxy connections through ${node.hostname} will drop while Xray restarts."
                            )
                        }
                    )
                }
                if (caps.hasOllama) {
                    MaintenanceRow(
                        icon = Icons.Default.RestartAlt,
                        title = "Restart Ollama",
                        subtitle = "Restarts the local Ollama AI runtime",
                        enabled = activeMaintenanceTask == null,
                        onClick = {
                            pendingConfirm = PendingMaintenance(
                                label = "Restart Ollama",
                                command = SshCommandCatalog.RESTART_OLLAMA,
                                successMessage = "Ollama restarted on ${node.hostname}",
                                warning = "In-flight AI inference requests on ${node.hostname} will be interrupted."
                            )
                        }
                    )
                }
                if (caps.hasLiteLlm) {
                    MaintenanceRow(
                        icon = Icons.Default.RestartAlt,
                        title = "Restart LiteLLM",
                        subtitle = "Restarts the LiteLLM AI gateway proxy",
                        enabled = activeMaintenanceTask == null,
                        onClick = {
                            pendingConfirm = PendingMaintenance(
                                label = "Restart LiteLLM",
                                command = SshCommandCatalog.RESTART_LITELLM,
                                successMessage = "LiteLLM restarted on ${node.hostname}",
                                warning = "API clients routing through LiteLLM on ${node.hostname} will briefly disconnect."
                            )
                        }
                    )
                }
                if (caps.hasCertbot) {
                    MaintenanceRow(
                        icon = Icons.Default.Sync,
                        title = "Renew certificates",
                        subtitle = "Runs certbot renew",
                        enabled = activeMaintenanceTask == null,
                        onClick = {
                            executeMaintenanceAction(
                                label = "Renew certs",
                                command = SshCommandCatalog.RENEW_CERTS,
                                successMessage = "Certificate renewal ran on ${node.hostname}"
                            )
                        }
                    )
                }
                if (caps.hasUfwFirewall) {
                    MaintenanceRow(
                        icon = Icons.Default.Shield,
                        title = "Reload firewall",
                        subtitle = "ufw reload (verifies iptables if ufw is absent)",
                        enabled = activeMaintenanceTask == null,
                        onClick = {
                            // A bad ufw rule can cut SSH off, so this goes through the same confirm as restarts
                            pendingConfirm = PendingMaintenance(
                                label = "Reload firewall",
                                command = SshCommandCatalog.RELOAD_UFW,
                                successMessage = "Firewall rules reloaded on ${node.hostname}",
                                warning = "If a saved ufw rule blocks SSH, you can lose access to ${node.hostname}."
                            )
                        }
                    )
                }
                if (caps.supportsSsh) {
                    MaintenanceRow(
                        icon = Icons.Default.PowerSettingsNew,
                        title = "Reboot node",
                        subtitle = "Needs root or passwordless sudo",
                        tint = AppColors.danger,
                        enabled = activeMaintenanceTask == null,
                        showDivider = isCustomHost && onRemoveCustomNode != null,
                        onClick = {
                            pendingConfirm = PendingMaintenance(
                                label = "Rebooting",
                                command = SshCommands.SAFE_REBOOT_COMMAND,
                                successMessage = "Reboot scheduled on ${node.hostname}",
                                warning = "All SSH and active services on ${node.hostname} disconnect until it comes back online."
                            )
                        }
                    )
                }
                if (isCustomHost && onRemoveCustomNode != null) {
                    MaintenanceRow(
                        icon = Icons.Default.Delete,
                        title = "Remove custom host",
                        subtitle = "Deletes ${node.hostname} from local inventory",
                        tint = AppColors.danger,
                        enabled = activeMaintenanceTask == null,
                        showDivider = false,
                        onClick = { showRemoveHostConfirm = true }
                    )
                }
            }

            // Oracle Cloud VCN & VM Instance Metadata
            if (node.ociCloudInfo.isOci) {
                AppCard {
                    SectionHeader(
                        title = "Oracle Cloud (OCI) Instance",
                        subtitle = if (node.ociCloudInfo.freeTier) "Always Free Tier · ${node.ociCloudInfo.shape}" else node.ociCloudInfo.shape.ifBlank { "OCI Cloud VM" }
                    )
                    Spacer(Modifier.height(Spacing.sm))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(text = "Domain / Zone", style = MaterialTheme.typography.bodySmall, color = AppColors.textSecondary)
                        Text(text = node.ociCloudInfo.availabilityDomain.ifBlank { "OCI AD" }, style = AppTextStyles.mono, color = AppColors.textPrimary)
                    }
                    if (node.ociCloudInfo.bandwidthGbps > 0) {
                        Spacer(Modifier.height(4.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(text = "VCN Cap / Bandwidth", style = MaterialTheme.typography.bodySmall, color = AppColors.textSecondary)
                            Text(text = "${node.ociCloudInfo.bandwidthGbps} Gbps", style = AppTextStyles.mono, color = AppColors.accent)
                        }
                    }
                }
            }

            // Firewall & Security (UFW)
            if (res.ufwRules.isNotEmpty() || res.ufwStatus.equals("Active", ignoreCase = true)) {
                val parsedRules = remember(res.ufwRules) {
                    com.opsdeck.app.model.NodeTelemetryParser.parseUfwRulesForDisplay(res.ufwRules)
                }
                var showAllFirewallRules by remember(node.hostname) { mutableStateOf(false) }
                val visibleRules = if (showAllFirewallRules) parsedRules else parsedRules.take(6)
                val ufwActive = res.ufwStatus.equals("Active", ignoreCase = true)

                AppCard(contentPadding = PaddingValues(vertical = Spacing.sm)) {
                    SectionHeader(
                        title = "Firewall & Security",
                        subtitle = "UFW · ${parsedRules.size} rule${if (parsedRules.size == 1) "" else "s"}",
                        modifier = Modifier.padding(horizontal = Spacing.lg, vertical = Spacing.xs),
                        action = {
                            StatusChip(
                                text = res.ufwStatus,
                                level = if (ufwActive) StatusLevel.OK else StatusLevel.WARNING
                            )
                        }
                    )
                    if (visibleRules.isEmpty()) {
                        Text(
                            text = "Firewall is active with default policy (no explicit port rules).",
                            style = MaterialTheme.typography.bodySmall,
                            color = AppColors.textSecondary,
                            modifier = Modifier.padding(horizontal = Spacing.lg, vertical = Spacing.sm)
                        )
                    } else {
                        visibleRules.forEachIndexed { idx, rule ->
                            val actionLevel = when (rule.action) {
                                "ALLOW" -> StatusLevel.OK
                                "DENY", "REJECT" -> StatusLevel.CRITICAL
                                "LIMIT" -> StatusLevel.WARNING
                                else -> StatusLevel.UNKNOWN
                            }
                            val shieldTint = when (actionLevel) {
                                StatusLevel.OK -> AppColors.success
                                StatusLevel.CRITICAL -> AppColors.danger
                                StatusLevel.WARNING -> AppColors.warning
                                StatusLevel.UNKNOWN -> AppColors.textSecondary
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = Spacing.lg, vertical = Spacing.sm),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Shield,
                                    contentDescription = null,
                                    tint = shieldTint,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(Modifier.width(Spacing.md))
                                Column(modifier = Modifier.weight(1f)) {
                                    val titleText = if (rule.serviceHint.isNotBlank()) {
                                        "${rule.target} · ${rule.serviceHint}"
                                    } else {
                                        rule.target
                                    }
                                    Text(
                                        text = titleText,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = AppColors.textPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    val subText = buildString {
                                        append("From ${rule.source}")
                                        if (rule.direction.isNotBlank()) append(" (${rule.direction})")
                                        if (rule.ipVersionLabel.isNotBlank()) append(" · ${rule.ipVersionLabel}")
                                    }
                                    Text(
                                        text = subText,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = AppColors.textSecondary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Spacer(Modifier.width(Spacing.sm))
                                StatusChip(text = rule.action, level = actionLevel)
                            }
                            if (idx < visibleRules.lastIndex) {
                                HorizontalDivider(
                                    modifier = Modifier.padding(start = 48.dp),
                                    color = AppColors.outline.copy(alpha = 0.55f)
                                )
                            }
                        }
                        if (parsedRules.size > 6) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = Spacing.md),
                                horizontalArrangement = Arrangement.End
                            ) {
                                TextButton(onClick = { showAllFirewallRules = !showAllFirewallRules }) {
                                    Text(
                                        if (showAllFirewallRules) "Show less" else "Show all ${parsedRules.size} rules"
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Addresses
            AppCard(contentPadding = PaddingValues(start = Spacing.lg, end = Spacing.xs, top = Spacing.md, bottom = Spacing.sm)) {
                SectionHeader(title = "Addresses")
                CopyRow(
                    label = "Tailscale IP",
                    value = node.tailscaleIp,
                    onCopy = { onCopyText(node.tailscaleIp) },
                    actionIcon = Icons.Default.PublishedWithChanges,
                    actionContentDescription = "Migrate Tailscale IP",
                    onAction = {
                        initialIpTargetType = IpTargetType.TAILSCALE_IP
                        showMigrateIpDialog = true
                    }
                )
                CopyRow(
                    label = "Public IP",
                    value = node.publicIp,
                    onCopy = { onCopyText(node.publicIp) },
                    actionIcon = Icons.Default.PublishedWithChanges,
                    actionContentDescription = "Migrate Public IP",
                    onAction = {
                        initialIpTargetType = IpTargetType.PUBLIC_IP
                        showMigrateIpDialog = true
                    }
                )
                if (node.oraclePrivateIp.isNotBlank() && node.oraclePrivateIp != "--") {
                    CopyRow(label = "Private IP", value = node.oraclePrivateIp, onCopy = { onCopyText(node.oraclePrivateIp) })
                }
                CopyRow(label = "SSH command", value = node.formattedSshCommand, onCopy = { onCopyText(node.formattedSshCommand) })
            }

            // System facts
            LocalPortForwardCard(node = node)
                Spacer(Modifier.height(Spacing.md))
                DockerComposeCard(node = node)

            AppCard {
                SectionHeader(title = "System")
                Spacer(Modifier.height(Spacing.sm))
                FactRow("Uptime", res.uptime)
                FactRow("Swap", if (res.swapTotalMb > 0) "${res.swapUsedMb} / ${res.swapTotalMb} MB" else "None")
                if (caps.hasDocker) {
                    FactRow("Containers running", "${res.dockerContainers}")
                }
                if (caps.hasSystemd) {
                    FactRow("Failed systemd units", "${res.failedServicesCount}", if (res.failedServicesCount > 0) StatusLevel.WARNING else StatusLevel.OK)
                }
                FactRow("Failed SSH logins", "${res.failedSshLogins}", if (res.failedSshLogins > 20) StatusLevel.WARNING else StatusLevel.OK)
                FactRow("Kernel reboot", if (res.rebootRequired) "Pending" else "Not needed", if (res.rebootRequired) StatusLevel.WARNING else StatusLevel.OK)
                FactRow("Kernel", node.kernel)
            }

            Spacer(Modifier.height(Spacing.xl))
        }
    }

    if (showProxyDialog && caps.hasXrayProxy) {
        ProxyConfigDialog(node = node, onDismiss = { showProxyDialog = false }, onCopyText = onCopyText)
    }

    if (showRealitySniDialog && caps.hasRealityXray) {
        RealitySniTesterDialog(
            targetHostname = node.hostname,
            actionLabel = "Copy SNI",
            onApplyAppAndServer = { sni ->
                RealitySniServerUpdater.updateServerAndAppSni(context, node, sni).also { res ->
                    res.onSuccess { msg -> banner.reportSuccess(msg) }
                        .onFailure { err -> banner.reportMessage(err.localizedMessage ?: "SNI update failed") }
                }
            },
            onSelectDomain = { sni ->
                onCopyText(sni)
                showRealitySniDialog = false
            },
            onDismiss = { showRealitySniDialog = false }
        )
    }

    if (showMigrateIpDialog) {
        MigrateIpDialog(
            node = node,
            initialTargetType = initialIpTargetType,
            onDismiss = { showMigrateIpDialog = false },
            onNodeMigrated = { updatedNode ->
                onNodeUpdated(updatedNode)
            }
        )
    }

    if (showRemoveHostConfirm && onRemoveCustomNode != null) {
        ConfirmActionDialog(
            title = "Remove ${node.hostname}?",
            message = "This removes the custom host ${node.hostname} from your local device inventory. Your built-in fleet nodes are never removed.",
            confirmLabel = "Remove",
            onConfirm = {
                showRemoveHostConfirm = false
                onRemoveCustomNode(node)
            },
            onDismiss = { showRemoveHostConfirm = false }
        )
    }

    pendingConfirm?.let { pending ->
        ConfirmActionDialog(
            title = "${pending.label.replace("Rebooting", "Reboot")} on ${node.hostname}?",
            message = pending.warning,
            confirmLabel = when (pending.command) {
                SshCommands.SAFE_REBOOT_COMMAND -> "Reboot"
                SshCommandCatalog.RELOAD_UFW -> "Reload"
                else -> "Restart"
            },
            onConfirm = { executeMaintenanceAction(pending.label, pending.command, pending.successMessage) },
            onDismiss = { pendingConfirm = null }
        )
    }
}

@Composable
private fun MaintenanceRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    enabled: Boolean,
    onClick: () -> Unit,
    tint: Color = AppColors.textSecondary,
    showDivider: Boolean = true
) {
    Column {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
                .padding(horizontal = Spacing.lg, vertical = Spacing.sm),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(imageVector = icon, contentDescription = null, tint = if (enabled) tint else AppColors.textMuted)
            Spacer(Modifier.width(Spacing.lg))
            Column(modifier = Modifier.weight(1f)) {
                Text(text = title, style = MaterialTheme.typography.bodyLarge, color = if (tint == AppColors.danger) AppColors.danger else AppColors.textPrimary)
                Text(text = subtitle, style = MaterialTheme.typography.bodySmall, color = AppColors.textSecondary)
            }
        }
        if (showDivider) HorizontalDivider(modifier = Modifier.padding(start = 56.dp), color = AppColors.outline.copy(alpha = 0.6f))
    }
}

@Composable
private fun CopyRow(
    label: String,
    value: String,
    onCopy: () -> Unit,
    actionIcon: ImageVector? = null,
    actionContentDescription: String? = null,
    onAction: (() -> Unit)? = null
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = label, style = MaterialTheme.typography.labelMedium, color = AppColors.textMuted)
            Text(text = value, style = AppTextStyles.mono, color = AppColors.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (actionIcon != null && onAction != null) {
            IconButton(onClick = onAction) {
                Icon(imageVector = actionIcon, contentDescription = actionContentDescription, tint = AppColors.accent)
            }
        }
        IconButton(onClick = onCopy) {
            Icon(imageVector = Icons.Default.ContentCopy, contentDescription = "Copy $label", tint = AppColors.textSecondary)
        }
    }
}

@Composable
internal fun FactRow(label: String, value: String, level: StatusLevel? = null) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(text = label, style = MaterialTheme.typography.bodyMedium, color = AppColors.textSecondary, modifier = Modifier.weight(1f))
        if (level != null) {
            StatusDot(level = level, size = 8.dp)
            Spacer(Modifier.width(6.dp))
        }
        Text(text = value, style = AppTextStyles.mono, color = AppColors.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
