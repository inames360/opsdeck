package com.opsdeck.app.ui.components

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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CleaningServices
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.PublishedWithChanges
import androidx.compose.material.icons.filled.QrCode2
import androidx.compose.material.icons.filled.Radar
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.VpnKey
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.model.IpTargetType
import com.opsdeck.app.model.MetricSample
import com.opsdeck.app.model.NodeCapabilities
import com.opsdeck.app.ops.ServerTask
import com.opsdeck.app.ui.theme.AppColors
import com.opsdeck.app.ui.theme.AppTextStyles
import com.opsdeck.app.ui.theme.Spacing

@Composable
internal fun NodeDetailHeader(node: FleetNode, onDismiss: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        StatusDot(level = node.healthLevel(), size = 14.dp)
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
}

/** Everyday actions; the rest has its own list with explanations further down. */
@Composable
internal fun NodeQuickActions(
    windows: NodeDetailWindows,
    supportsSsh: Boolean,
    isRefreshing: Boolean,
    onOpenTerminal: (() -> Unit)?,
    onRefresh: () -> Unit
) {
    AppCard(contentPadding = PaddingValues(horizontal = Spacing.xs, vertical = Spacing.sm)) {
        Row(modifier = Modifier.fillMaxWidth()) {
            if (supportsSsh) {
                if (onOpenTerminal != null) {
                    QuickActionButton(Icons.Default.Terminal, "Terminal", onOpenTerminal, Modifier.weight(1f))
                }
                QuickActionButton(Icons.Default.Folder, "Files", { windows.isFilesOpen = true }, Modifier.weight(1f))
                QuickActionButton(Icons.Default.Description, "Logs", { windows.isLogsOpen = true }, Modifier.weight(1f))
            }
            QuickActionButton(
                icon = Icons.Default.Refresh,
                label = if (isRefreshing) "Checking…" else "Refresh",
                onClick = onRefresh,
                enabled = !isRefreshing,
                modifier = Modifier.weight(1f)
            )
        }
    }
}

@Composable
internal fun NodeHistoryCard(hostname: String, history: List<MetricSample>) {
    val recent = remember(history) { history.takeLast(60) }
    val cpuPoints = remember(recent) { recent.map { it.cpuPercent } }
    val memPoints = remember(recent) { recent.map { it.memPercent } }
    val beatLevels = remember(recent) { recent.map { it.level() } }
    AppCard {
        SectionHeader(title = "History", subtitle = if (recent.isEmpty()) "Builds up each time the node is checked" else "Last ${recent.size} checks")
        Spacer(Modifier.height(Spacing.md))
        TimeSeriesChart(
            series = listOf(
                ChartSeries("CPU", cpuPoints, AppColors.primary, cpuPoints.lastOrNull { it >= 0 }?.let { "${it.toInt()}%" }),
                ChartSeries("Memory", memPoints, AppColors.accent, memPoints.lastOrNull { it >= 0 }?.let { "${it.toInt()}%" })
            ),
            description = "$hostname CPU and memory over the last ${recent.size} checks",
            fixedMax = 100f,
            axisFormatter = { "${it.toInt()}%" },
            height = 120.dp
        )
        Spacer(Modifier.height(Spacing.sm))
        HeartbeatBar(beats = beatLevels, modifier = Modifier.fillMaxWidth(), slots = 30)
    }
}

@Composable
internal fun NodeToolsGroup(node: FleetNode, caps: NodeCapabilities, windows: NodeDetailWindows) {
    val context = LocalContext.current
    SettingsGroup(title = "Tools") {
        NavRow(
            title = "Network check",
            hint = "Ports, DNS and the route to this node",
            icon = Icons.Default.Radar,
            onClick = { windows.isDiagnosticsOpen = true }
        )
        if (caps.hasXrayProxy) {
            NavRow(title = "Proxy link", hint = "QR code and link for proxy apps", icon = Icons.Default.QrCode2, onClick = { windows.isProxyLinkOpen = true })
        }
        if (caps.hasRealityXray) {
            NavRow(
                title = "REALITY server name",
                hint = "Find a server name (SNI) that works",
                icon = Icons.Default.VpnKey,
                onClick = { windows.isRealityNameOpen = true }
            )
        }
        if (caps.hasReIp) {
            NavRow(
                title = "Change IP address",
                hint = "Move this node to a new address",
                icon = Icons.Default.PublishedWithChanges,
                onClick = { windows.openIpChange(IpTargetType.PUBLIC_IP) }
            )
        }
        NavRow(
            title = "Share status",
            hint = "Send a text report of this node",
            icon = Icons.Default.Share,
            onClick = { ShareUtils.shareText(context, "${node.hostname} status", ShareUtils.nodeReport(node)) }
        )
    }
}

/** [runningTask] is the name of the task that runs on this node; until it ends no other one can start. */
@Composable
internal fun NodeMaintenanceGroup(
    caps: NodeCapabilities,
    runningTask: String?,
    onStart: (ServerTask) -> Unit,
    onRemove: (() -> Unit)?
) {
    val isIdle = runningTask == null
    SettingsGroup(
        title = "Maintenance",
        action = {
            if (runningTask != null) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    Text(text = runningTask, style = MaterialTheme.typography.labelMedium, color = AppColors.primary)
                }
            }
        }
    ) {
        if (caps.supportsSsh) {
            MaintenanceRow(Icons.Default.CleaningServices, "Free up memory", "Clears the page cache", isIdle, { onStart(ServerTask.CLEAR_CACHE) })
        }
        if (caps.hasXrayProxy) {
            MaintenanceRow(Icons.Default.RestartAlt, "Restart Xray", "Proxy users reconnect after a few seconds", isIdle, { onStart(ServerTask.RESTART_XRAY) })
        }
        if (caps.hasOllama) {
            MaintenanceRow(Icons.Default.RestartAlt, "Restart Ollama", "Running AI requests stop", isIdle, { onStart(ServerTask.RESTART_OLLAMA) })
        }
        if (caps.hasLiteLlm) {
            MaintenanceRow(Icons.Default.RestartAlt, "Restart LiteLLM", "AI apps reconnect after a few seconds", isIdle, { onStart(ServerTask.RESTART_LITELLM) })
        }
        if (caps.hasCertbot) {
            MaintenanceRow(Icons.Default.Sync, "Renew certificates", "Renews those that expire soon (certbot)", isIdle, { onStart(ServerTask.RENEW_CERTIFICATES) })
        }
        if (caps.hasUfwFirewall) {
            MaintenanceRow(Icons.Default.Shield, "Reload firewall", "Loads the saved ufw rules again", isIdle, { onStart(ServerTask.RELOAD_FIREWALL) })
        }
        if (caps.supportsSsh) {
            MaintenanceRow(
                icon = Icons.Default.PowerSettingsNew,
                title = "Reboot node",
                subtitle = "Needs root or passwordless sudo",
                enabled = isIdle,
                onClick = { onStart(ServerTask.REBOOT) },
                tint = AppColors.danger
            )
        }
        if (onRemove != null) {
            MaintenanceRow(
                icon = Icons.Default.Delete,
                title = "Remove node",
                subtitle = "Only from this phone, the server is not touched",
                enabled = isIdle,
                onClick = onRemove,
                tint = AppColors.danger
            )
        }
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
internal fun NodeAddressesCard(node: FleetNode, windows: NodeDetailWindows, onCopyText: (String) -> Unit) {
    AppCard(contentPadding = PaddingValues(start = Spacing.lg, end = Spacing.xs, top = Spacing.md, bottom = Spacing.sm)) {
        SectionHeader(title = "Addresses")
        CopyRow("Tailscale IP", node.tailscaleIp, onCopyText, changeLabel = "Change Tailscale IP", onChange = { windows.openIpChange(IpTargetType.TAILSCALE_IP) })
        CopyRow("Public IP", node.publicIp, onCopyText, changeLabel = "Change public IP", onChange = { windows.openIpChange(IpTargetType.PUBLIC_IP) })
        if (node.oraclePrivateIp.isNotBlank() && node.oraclePrivateIp != "--") {
            CopyRow("Private IP", node.oraclePrivateIp, onCopyText)
        }
        CopyRow("SSH command", node.formattedSshCommand, onCopyText)
    }
}

@Composable
private fun CopyRow(
    label: String,
    value: String,
    onCopy: (String) -> Unit,
    changeLabel: String? = null,
    onChange: (() -> Unit)? = null
) {
    val isEmpty = value.isBlank() || value == "--"
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = label, style = MaterialTheme.typography.labelMedium, color = AppColors.textMuted)
            Text(text = if (isEmpty) "None" else value, style = AppTextStyles.mono, color = AppColors.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (onChange != null) {
            IconButton(onClick = onChange) {
                Icon(imageVector = Icons.Default.PublishedWithChanges, contentDescription = changeLabel, tint = AppColors.accent)
            }
        }
        if (!isEmpty) {
            IconButton(onClick = { onCopy(value) }) {
                Icon(imageVector = Icons.Default.ContentCopy, contentDescription = "Copy $label", tint = AppColors.textSecondary)
            }
        }
    }
}

@Composable
internal fun NodeSystemCard(node: FleetNode, caps: NodeCapabilities) {
    val res = node.resources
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
}

@Composable
private fun FactRow(label: String, value: String, level: StatusLevel? = null) {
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
