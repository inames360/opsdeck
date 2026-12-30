package com.opsdeck.app.ui.components

import com.opsdeck.app.model.AppContainer
import com.opsdeck.app.model.SshCommands
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.PublishedWithChanges
import androidx.compose.material.icons.filled.QrCode2
import androidx.compose.material.icons.filled.Radar
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Terminal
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
    val messenger = LocalAppMessenger.current
    val scrollState = rememberScrollState()

    var showDiagnosticsSheet by rememberSaveable(node.hostname) { mutableStateOf(false) }
    var showProxyDialog by rememberSaveable(node.hostname) { mutableStateOf(false) }
    var showRealitySniDialog by rememberSaveable(node.hostname) { mutableStateOf(false) }
    var showSftpExplorer by rememberSaveable(node.hostname) { mutableStateOf(false) }
    var showSystemLogs by rememberSaveable(node.hostname) { mutableStateOf(false) }
    // Shows again after the app lock closed this sheet during an IP change, so its result is not missed
    var showMigrateIpDialog by rememberSaveable(node.hostname) {
        mutableStateOf(AppContainer.get(context).ipChanges.state.value?.hostname.equals(node.hostname, ignoreCase = true))
    }
    var initialIpTargetType by rememberSaveable(node.hostname) { mutableStateOf(IpTargetType.PUBLIC_IP) }
    var pendingConfirm by remember(node.hostname) { mutableStateOf<PendingMaintenance?>(null) }
    var showRemoveHostConfirm by remember(node.hostname) { mutableStateOf(false) }
    val detailState by nodeDetailViewModel.uiState.collectAsStateWithLifecycle()
    val isCustomHost = remember(node.hostname) { nodeDetailViewModel.isCustomHost(node.hostname) }
    val activeMaintenanceTask = detailState.maintenanceTaskOn(node.hostname)
    val isRefreshing = detailState.isRefreshing(node.hostname)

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
            onSuccess = {
                banner.reportSuccess(it)
                banner.passOnIfHidden(messenger, context)
            },
            onMessage = {
                banner.reportMessage(it)
                banner.passOnIfHidden(messenger, context)
            },
            onError = {
                banner.reportError(it)
                banner.passOnIfHidden(messenger, context)
            },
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
    val checkFailure = remember(node, sshRevision) { node.checkFailure(sshSession.connectionStatus(node)) }

    AppBottomSheet(onDismiss = onDismiss) {
        // Above the scrolling part, so a result is seen wherever the page is scrolled to
        ErrorBoundaryBanner(
            controller = banner,
            onRetry = { refreshNode() },
            modifier = Modifier.padding(start = Spacing.lg, end = Spacing.lg, bottom = Spacing.md)
        )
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
            NodeStateLines(node, isRefreshing = isRefreshing, sshSession = sshLiveLabel to sshLiveLevel, checkFailure = checkFailure)

            // Everyday actions; the rest has its own list with explanations further down
            AppCard(contentPadding = PaddingValues(horizontal = Spacing.xs, vertical = Spacing.sm)) {
                Row(modifier = Modifier.fillMaxWidth()) {
                    if (caps.supportsSsh) {
                        if (onOpenSshTerminal != null) {
                            QuickActionButton(Icons.Default.Terminal, "Terminal", { onOpenSshTerminal(node) }, Modifier.weight(1f))
                        }
                        QuickActionButton(Icons.Default.Folder, "Files", { showSftpExplorer = true }, Modifier.weight(1f))
                        QuickActionButton(Icons.Default.Description, "Logs", { showSystemLogs = true }, Modifier.weight(1f))
                    }
                    QuickActionButton(
                        icon = Icons.Default.Refresh,
                        label = if (isRefreshing) "Checking…" else "Refresh",
                        onClick = { refreshNode() },
                        enabled = !isRefreshing,
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            NodeLoadCard(node)

            // History
            AppCard {
                SectionHeader(title = "History", subtitle = if (recent.isEmpty()) "Builds up each time the node is checked" else "Last ${recent.size} checks")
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

            SettingsGroup(title = "Tools") {
                NavRow(title = "Network check", hint = "Ports, DNS and the route to this node", icon = Icons.Default.Radar, onClick = { showDiagnosticsSheet = true })
                if (caps.hasXrayProxy) {
                    NavRow(title = "Proxy link", hint = "QR code and link for proxy apps", icon = Icons.Default.QrCode2, onClick = { showProxyDialog = true })
                }
                if (caps.hasRealityXray) {
                    NavRow(title = "REALITY server name", hint = "Find a server name (SNI) that works", icon = Icons.Default.VpnKey, onClick = { showRealitySniDialog = true })
                }
                if (caps.hasReIp) {
                    NavRow(
                        title = "Change IP address",
                        hint = "Move this node to a new address",
                        icon = Icons.Default.PublishedWithChanges,
                        onClick = {
                            initialIpTargetType = IpTargetType.PUBLIC_IP
                            showMigrateIpDialog = true
                        }
                    )
                }
                NavRow(
                    title = "Share status",
                    hint = "Send a text report of this node",
                    icon = Icons.Default.Share,
                    onClick = { ShareUtils.shareText(context, "${node.hostname} status", ShareUtils.nodeReport(node)) }
                )
            }

            SettingsGroup(
                title = "Maintenance",
                action = {
                    if (activeMaintenanceTask != null) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                            Text(text = activeMaintenanceTask.orEmpty(), style = MaterialTheme.typography.labelMedium, color = AppColors.primary)
                        }
                    }
                }
            ) {
                if (caps.supportsSsh) {
                    MaintenanceRow(
                        icon = Icons.Default.CleaningServices,
                        title = "Free up memory",
                        subtitle = "Clears the page cache",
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
                        subtitle = "Running AI requests stop",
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
                        subtitle = "AI apps reconnect after a few seconds",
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
                        subtitle = "Renews those that expire soon (certbot)",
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
                        subtitle = "Loads the saved ufw rules again",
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
                        title = "Remove node",
                        subtitle = "Only from this phone, the server is not touched",
                        tint = AppColors.danger,
                        enabled = activeMaintenanceTask == null,
                        onClick = { showRemoveHostConfirm = true }
                    )
                }
            }

            // Oracle Cloud VCN & VM Instance Metadata
            if (node.ociCloudInfo.isOci) {
                AppCard {
                    SectionHeader(
                        title = "Oracle Cloud",
                        subtitle = if (node.ociCloudInfo.freeTier) "Always Free Tier · ${node.ociCloudInfo.shape}" else node.ociCloudInfo.shape.ifBlank { "OCI Cloud VM" }
                    )
                    Spacer(Modifier.height(Spacing.sm))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(text = "Zone", style = MaterialTheme.typography.bodySmall, color = AppColors.textSecondary)
                        Text(text = node.ociCloudInfo.availabilityDomain.ifBlank { "OCI AD" }, style = AppTextStyles.mono, color = AppColors.textPrimary)
                    }
                    if (node.ociCloudInfo.bandwidthGbps > 0) {
                        Spacer(Modifier.height(4.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(text = "Bandwidth", style = MaterialTheme.typography.bodySmall, color = AppColors.textSecondary)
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
                        title = "Firewall",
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
                            text = "On, without rules for single ports.",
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
                    actionContentDescription = "Change Tailscale IP",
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
                    actionContentDescription = "Change public IP",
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

            LocalPortForwardCard(node = node)
            DockerComposeCard(node = node, state = remember(node.hostname) { nodeDetailViewModel.composeState(node.hostname) })

            AppCard {
                SectionHeader(title = "System")
                Spacer(Modifier.height(Spacing.sm))
                FactRow("Uptime", res.uptime)
                FactRow("Swap", if (res.swapTotalMb > 0) "${res.swapUsedMb} / ${res.swapTotalMb} MB" else "None")
                if (caps.hasDocker) {
                    FactRow("Containers running", "${res.dockerContainers}")
                }
                if (caps.hasSystemd) {
                    FactRow("Failed services", "${res.failedServicesCount}", if (res.failedServicesCount > 0) StatusLevel.WARNING else StatusLevel.OK)
                }
                FactRow("Failed SSH logins", "${res.failedSshLogins}", if (res.failedSshLogins > 20) StatusLevel.WARNING else StatusLevel.OK)
                FactRow("Reboot", if (res.rebootRequired) "Needed" else "Not needed", if (res.rebootRequired) StatusLevel.WARNING else StatusLevel.OK)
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
            actionLabel = "copy its name",
            onApplyAppAndServer = { sni ->
                RealitySniServerUpdater.updateServerAndAppSni(context, node, sni).also { res ->
                    res.onSuccess { msg -> banner.reportSuccess(msg) }
                        .onFailure { err -> banner.reportMessage(err.localizedMessage ?: "SNI update failed") }
                    banner.passOnIfHidden(messenger, context)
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
            onDismiss = { showMigrateIpDialog = false }
        )
    }

    if (showRemoveHostConfirm && onRemoveCustomNode != null) {
        ConfirmActionDialog(
            title = "Remove ${node.hostname}?",
            message = "Removes ${node.hostname}, its saved SSH login and its history from this phone. The server itself is not touched.",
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
    tint: Color = AppColors.textSecondary
) {
    NavRow(
        title = title,
        hint = subtitle,
        icon = icon,
        iconTint = if (enabled) tint else AppColors.textMuted,
        titleColor = if (tint == AppColors.danger) AppColors.danger else AppColors.textPrimary,
        enabled = enabled,
        showChevron = false,
        onClick = onClick
    )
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
    val isEmpty = value.isBlank() || value == "--"
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = label, style = MaterialTheme.typography.labelMedium, color = AppColors.textMuted)
            Text(text = if (isEmpty) "None" else value, style = AppTextStyles.mono, color = AppColors.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (actionIcon != null && onAction != null) {
            IconButton(onClick = onAction) {
                Icon(imageVector = actionIcon, contentDescription = actionContentDescription, tint = AppColors.accent)
            }
        }
        if (!isEmpty) {
            IconButton(onClick = onCopy) {
                Icon(imageVector = Icons.Default.ContentCopy, contentDescription = "Copy $label", tint = AppColors.textSecondary)
            }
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
