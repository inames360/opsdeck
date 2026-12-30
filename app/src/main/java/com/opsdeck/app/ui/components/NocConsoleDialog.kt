package com.opsdeck.app.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MonitorHeart
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import com.opsdeck.app.model.AiGatewayStatus
import com.opsdeck.app.model.AlertSeverity
import com.opsdeck.app.model.FleetAlert
import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.model.HealthStatus
import com.opsdeck.app.model.SslCertificateInfo
import com.opsdeck.app.ui.theme.AppColors
import com.opsdeck.app.ui.theme.AppTextStyles
import com.opsdeck.app.vpn.OpsDeckVpnService
import com.opsdeck.app.vpn.VpnConnectionState
import kotlin.math.roundToInt

private enum class NocSortMode(val label: String) {
    HEALTH("Health"),
    PING("Ping"),
    CPU("CPU"),
    RAM("RAM")
}

/**
 * Native Live NOC Command Wall.
 * Surfaces real-time fleet health, regional rollups, active VPN speed/delay, AI Gateway status,
 * SSL/DNS watch, and sortable node telemetry cards with 1-tap Inspect/SSH.
 */
@Composable
fun NocConsoleDialog(
    nodes: List<FleetNode>,
    alerts: List<FleetAlert>,
    healthScore: Int,
    aiStatus: AiGatewayStatus,
    sslCerts: List<SslCertificateInfo>,
    nodeBeats: Map<String, List<StatusLevel>>,
    isRefreshing: Boolean,
    onRefresh: () -> Unit,
    onOpenNode: (FleetNode) -> Unit,
    onOpenTerminal: (FleetNode) -> Unit,
    onOpenAlerts: () -> Unit,
    onOpenSsl: () -> Unit,
    onOpenDns: () -> Unit,
    onOpenVpn: () -> Unit,
    onDismiss: () -> Unit,
    /** Triage-queue counts (include TLS incidents) so NOC matches the bell and the triage sheet; null = node alerts. */
    incidentTotal: Int? = null,
    incidentCritical: Int? = null,
    incidentWarning: Int? = null
) {
    var filterKey by rememberSaveable { mutableStateOf("All") }
    var sortModeName by rememberSaveable { mutableStateOf(NocSortMode.HEALTH.name) }
    val sortMode = NocSortMode.entries.find { it.name == sortModeName } ?: NocSortMode.HEALTH

    val vpnState by OpsDeckVpnService.state.collectAsStateWithLifecycle()
    val summary = remember(nodes) { summarizeFleet(nodes) }
    val criticalCount = incidentCritical ?: remember(alerts) { alerts.count { it.severity == AlertSeverity.CRITICAL } }
    val warningCount = incidentWarning ?: remember(alerts) { alerts.count { it.severity == AlertSeverity.WARNING } }
    val activeCount = incidentTotal ?: alerts.size

    val catalogRevision by com.opsdeck.app.config.AppCatalog.revision.collectAsStateWithLifecycle()
    val regionCodes = remember(nodes, catalogRevision) {
        (com.opsdeck.app.config.AppCatalog.regionOrder() + nodes.map { it.regionShortCode }).distinct()
    }
    val filteredSortedNodes = remember(nodes, filterKey, sortMode, regionCodes) {
        val filtered = when (filterKey) {
            "Online" -> nodes.filter { it.isOnline }
            "Issues" -> nodes.filter { !it.isOnline || it.healthLevel() != StatusLevel.OK }
            in regionCodes -> nodes.filter { it.regionShortCode == filterKey }
            else -> nodes
        }
        when (sortMode) {
            NocSortMode.HEALTH -> filtered.sortedWith(
                compareBy<FleetNode> {
                    when (it.healthLevel()) {
                        StatusLevel.CRITICAL -> 0
                        StatusLevel.WARNING -> 1
                        StatusLevel.UNKNOWN -> 2
                        StatusLevel.OK -> 3
                    }
                }.thenBy { it.hostname }
            )
            NocSortMode.PING -> filtered.sortedBy { if (it.networkSpeed.pingMs > 0) it.networkSpeed.pingMs else Int.MAX_VALUE }
            NocSortMode.CPU -> filtered.sortedByDescending { it.resources.cpuFraction ?: -1f }
            NocSortMode.RAM -> filtered.sortedByDescending { it.resources.memoryUsedFraction ?: -1f }
        }
    }

    val regions = remember(nodes, regionCodes) {
        regionCodes.mapNotNull { code ->
            val group = nodes.filter { it.regionShortCode == code }
            if (group.isEmpty()) null else {
                val online = group.count { it.isOnline }
                val pings = group.mapNotNull { it.networkSpeed.pingMs.takeIf { p -> p > 0 } }
                val avgPing = if (pings.isNotEmpty()) pings.average().roundToInt() else -1
                val level = StatusLevel.worstOf(group.map { it.healthLevel() })
                NocRegionSummary(code, online, group.size, avgPing, level)
            }
        }
    }

    val dnsMatched = remember(nodes) { nodes.count { it.cloudflareDns.isVerifiedMatch } }
    val dnsTracked = remember(nodes) { nodes.count { it.cloudflareDns.record.isNotBlank() } }
    val minSslDays = remember(sslCerts) { sslCerts.filter { it.isReachable && !it.maybeNoWebsite }.minOfOrNull { it.remainingDays } }
    val unreachableSsl = remember(sslCerts) { sslCerts.count { !it.isReachable && !it.maybeNoWebsite } }
    val untrustedSsl = remember(sslCerts) { sslCerts.count { it.isReachable && !it.isTrustedChain && !it.maybeNoWebsite } }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = AppColors.background
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                // NOC Top Header
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(AppColors.surface)
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(
                            imageVector = Icons.Default.MonitorHeart,
                            contentDescription = null,
                            tint = AppColors.primary,
                            modifier = Modifier.size(22.dp)
                        )
                        Column {
                            Text(
                                text = "NOC Command Wall",
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                                color = AppColors.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "${summary.online}/${summary.total} online · Health $healthScore%",
                                style = MaterialTheme.typography.labelSmall,
                                color = AppColors.textSecondary
                            )
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = onRefresh, enabled = !isRefreshing) {
                            if (isRefreshing) {
                                CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                            } else {
                                Icon(Icons.Default.Refresh, contentDescription = "Refresh fleet", tint = AppColors.primary)
                            }
                        }
                        IconButton(onClick = onDismiss) {
                            Icon(Icons.Default.Close, contentDescription = "Close NOC", tint = AppColors.textPrimary)
                        }
                    }
                }

                LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(14.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        // Row 1: 2x2 Global NOC KPI Cards
                        item(key = "noc_kpis") {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    NocKpiTile(
                                        label = "Fleet Health",
                                        value = "$healthScore%",
                                        sub = "${summary.online}/${summary.total} nodes online",
                                        accent = when {
                                            healthScore >= 90 -> AppColors.success
                                            healthScore >= 70 -> AppColors.warning
                                            else -> AppColors.danger
                                        },
                                        modifier = Modifier.weight(1f)
                                    )
                                    NocKpiTile(
                                        label = "Xray VPN",
                                        value = when (vpnState.state) {
                                            VpnConnectionState.CONNECTED -> if (vpnState.lastDelayMs > 0L) "ON · ${vpnState.lastDelayMs}ms" else "ON"
                                            VpnConnectionState.CONNECTING -> "Connecting…"
                                            VpnConnectionState.ERROR -> "Error"
                                            VpnConnectionState.DISCONNECTED -> "OFF"
                                        },
                                        sub = if (vpnState.state == VpnConnectionState.CONNECTED) {
                                            "${vpnState.activeProfileName.substringAfter("·").trim().take(16)} · ↓${OpsDeckVpnService.formatCompactRate(vpnState.proxyRxBytesPerSec)}"
                                        } else {
                                            "Tap to open VPN"
                                        },
                                        accent = when (vpnState.state) {
                                            VpnConnectionState.CONNECTED -> AppColors.success
                                            VpnConnectionState.CONNECTING -> AppColors.warning
                                            VpnConnectionState.ERROR -> AppColors.danger
                                            VpnConnectionState.DISCONNECTED -> AppColors.textSecondary
                                        },
                                        onClick = {
                                            onDismiss()
                                            onOpenVpn()
                                        },
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    NocKpiTile(
                                        label = "AI Gateways",
                                        value = when {
                                            aiStatus.endpoints.isEmpty() -> "Not set up"
                                            aiStatus.lastCheckTimestamp <= 0L -> "Not checked"
                                            else -> "${aiStatus.endpoints.count { it.second != HealthStatus.UNAVAILABLE }}/${aiStatus.endpoints.size} Online"
                                        },
                                        sub = aiStatus.endpoints.joinToString(" · ") { (name, _) ->
                                            val ms = if (name == "Ollama") aiStatus.ollamaLatencyMs else aiStatus.liteLlmLatencyMs
                                            "$name ${if (ms > 0) "${ms}ms" else "--"}"
                                        },
                                        accent = when {
                                            aiStatus.endpoints.isEmpty() || aiStatus.lastCheckTimestamp <= 0L -> AppColors.neutral
                                            aiStatus.overallStatus == HealthStatus.HEALTHY -> AppColors.success
                                            aiStatus.overallStatus == HealthStatus.DEGRADED -> AppColors.warning
                                            else -> AppColors.danger
                                        },
                                        modifier = Modifier.weight(1f)
                                    )
                                    NocKpiTile(
                                        label = "Incidents",
                                        value = "$activeCount Active",
                                        sub = if (activeCount == 0) "All clear" else "$criticalCount crit · $warningCount warn",
                                        accent = when {
                                            criticalCount > 0 -> AppColors.danger
                                            warningCount > 0 -> AppColors.warning
                                            else -> AppColors.success
                                        },
                                        onClick = {
                                            onDismiss()
                                            onOpenAlerts()
                                        },
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                            }
                        }

                        // Row 2: Regional Strip (tappable to filter)
                        if (regions.isNotEmpty()) {
                            item(key = "noc_regions") {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    regions.forEach { reg ->
                                        val isSelected = filterKey == reg.code
                                        Surface(
                                            modifier = Modifier
                                                .weight(1f)
                                                .clickable { filterKey = if (isSelected) "All" else reg.code },
                                            shape = RoundedCornerShape(12.dp),
                                            color = if (isSelected) AppColors.primary.softTint() else AppColors.surface,
                                            border = BorderStroke(
                                                width = if (isSelected) 1.5.dp else 1.dp,
                                                color = if (isSelected) AppColors.primary else AppColors.outline
                                            )
                                        ) {
                                            Column(
                                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp),
                                                horizontalAlignment = Alignment.CenterHorizontally,
                                                verticalArrangement = Arrangement.spacedBy(2.dp)
                                            ) {
                                                Row(
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                                ) {
                                                    StatusDot(level = reg.level, size = 7.dp)
                                                    Text(
                                                        text = reg.code,
                                                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                                        color = AppColors.textPrimary
                                                    )
                                                }
                                                Text(
                                                    text = "${reg.online}/${reg.total}",
                                                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                                                    color = AppColors.textPrimary
                                                )
                                                Text(
                                                    text = if (reg.avgPingMs > 0) "${reg.avgPingMs}ms" else "--",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = AppColors.textMuted
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        // Row 3: SSL & DNS Watch Strip
                        item(key = "noc_ssl_dns") {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Surface(
                                    modifier = Modifier
                                        .weight(1f)
                                        .clickable {
                                            onDismiss()
                                            onOpenSsl()
                                        },
                                    shape = RoundedCornerShape(12.dp),
                                    color = AppColors.surface,
                                    border = BorderStroke(1.dp, AppColors.outline)
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Icon(Icons.Default.Lock, contentDescription = null, tint = AppColors.primary, modifier = Modifier.size(16.dp))
                                        Column {
                                            Text("SSL Watch", style = MaterialTheme.typography.labelSmall, color = AppColors.textSecondary)
                                            Text(
                                                text = when {
                                                    untrustedSsl > 0 -> "$untrustedSsl not trusted"
                                                    unreachableSsl > 0 -> "$unreachableSsl unreachable"
                                                    minSslDays == null -> "${sslCerts.size} certs"
                                                    minSslDays < 14 -> "Expiring: ${minSslDays}d"
                                                    else -> "Min ${minSslDays}d left"
                                                },
                                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                                color = if (untrustedSsl > 0 || unreachableSsl > 0 || (minSslDays != null && minSslDays < 14)) AppColors.danger else AppColors.textPrimary
                                            )
                                        }
                                    }
                                }
                                Surface(
                                    modifier = Modifier
                                        .weight(1f)
                                        .clickable {
                                            onDismiss()
                                            onOpenDns()
                                        },
                                    shape = RoundedCornerShape(12.dp),
                                    color = AppColors.surface,
                                    border = BorderStroke(1.dp, AppColors.outline)
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Icon(Icons.Default.Dns, contentDescription = null, tint = AppColors.accent, modifier = Modifier.size(16.dp))
                                        Column {
                                            Text("Cloudflare DNS", style = MaterialTheme.typography.labelSmall, color = AppColors.textSecondary)
                                            Text(
                                                text = if (dnsTracked > 0) "$dnsMatched/$dnsTracked synced" else "Inspect DNS",
                                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                                color = if (dnsTracked > 0 && dnsMatched < dnsTracked) AppColors.warning else AppColors.textPrimary
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        // Active Incident Banner (top 3 alerts)
                        if (alerts.isNotEmpty()) {
                            item(key = "noc_incidents") {
                                AppCard(contentPadding = PaddingValues(12.dp)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                            Icon(Icons.Default.Warning, contentDescription = null, tint = AppColors.danger, modifier = Modifier.size(16.dp))
                                            Text("Node Alerts (${alerts.size})", style = MaterialTheme.typography.titleSmall, color = AppColors.textPrimary)
                                        }
                                        TextButton(
                                            onClick = {
                                                onDismiss()
                                                onOpenAlerts()
                                            },
                                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                                        ) {
                                            Text("Triage", fontSize = 12.sp)
                                        }
                                    }
                                    Spacer(Modifier.height(4.dp))
                                    alerts.take(3).forEach { alert ->
                                        Text(
                                            text = "• ${alert.hostname}: ${alert.title}",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = if (alert.severity == AlertSeverity.CRITICAL) AppColors.danger else AppColors.warning,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                        }

                        // Filter & Sort Strip
                        item(key = "noc_filters") {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    (listOf("All", "Online", "Issues") + regionCodes).forEach { key ->
                                        FilterChip(
                                            selected = filterKey == key,
                                            onClick = { filterKey = key },
                                            label = { Text(key, fontSize = 12.sp) }
                                        )
                                    }
                                }
                                // Title above the sort chips: side by side, the last chip was squeezed into a vertical "R A M"
                                Column(modifier = Modifier.fillMaxWidth()) {
                                    Text(
                                        text = "Node Telemetry Wall (${filteredSortedNodes.size})",
                                        style = MaterialTheme.typography.titleSmall,
                                        color = AppColors.textPrimary
                                    )
                                    Row(
                                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        NocSortMode.entries.forEach { mode ->
                                            FilterChip(
                                                selected = sortMode == mode,
                                                onClick = { sortModeName = mode.name },
                                                label = { Text(mode.label, fontSize = 12.sp) }
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        // Node Telemetry Cards
                        items(items = filteredSortedNodes, key = { "noc_node_${it.hostname}" }) { node ->
                            NocNodeRowCard(
                                node = node,
                                beats = nodeBeats[node.hostname.lowercase()].orEmpty(),
                                onInspect = {
                                    onDismiss()
                                    onOpenNode(node)
                                },
                                onSsh = {
                                    onDismiss()
                                    onOpenTerminal(node)
                                }
                            )
                        }
                    }
                }
            }
        }
    }

private data class NocRegionSummary(
    val code: String,
    val online: Int,
    val total: Int,
    val avgPingMs: Int,
    val level: StatusLevel
)

@Composable
private fun NocKpiTile(
    label: String,
    value: String,
    sub: String,
    accent: Color,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null
) {
    Surface(
        modifier = modifier.let { if (onClick != null) it.clickable(onClick = onClick) else it },
        shape = RoundedCornerShape(14.dp),
        color = AppColors.surface,
        border = BorderStroke(1.dp, AppColors.outline)
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(text = label, style = MaterialTheme.typography.labelSmall, color = AppColors.textSecondary)
            Text(
                text = value,
                style = AppTextStyles.metricMedium,
                color = accent,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = sub,
                style = MaterialTheme.typography.labelSmall,
                color = AppColors.textMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun NocNodeRowCard(
    node: FleetNode,
    beats: List<StatusLevel>,
    onInspect: () -> Unit,
    onSsh: () -> Unit
) {
    val level = node.healthLevel()
    val cpuFrac = node.resources.cpuFraction
    val memFrac = node.resources.memoryUsedFraction
    val diskFrac = node.resources.diskUsedFraction

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onInspect),
        shape = RoundedCornerShape(14.dp),
        color = AppColors.surface,
        border = BorderStroke(1.dp, AppColors.outline)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    StatusDot(level = level, size = 9.dp)
                    Column {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = node.hostname,
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                                color = AppColors.textPrimary
                            )
                            Text(
                                text = node.regionShortCode,
                                style = MaterialTheme.typography.labelSmall,
                                color = AppColors.primary
                            )
                            if (node.ociCloudInfo.freeTier) {
                                Text("OCI Free", style = MaterialTheme.typography.labelSmall, color = AppColors.success)
                            }
                        }
                        Text(
                            text = buildString {
                                append(node.tailscaleIp.ifBlank { node.publicIp })
                                if (node.resources.uptime != "--" && node.resources.uptime.isNotBlank()) {
                                    append(" · up ")
                                    append(compactUptime(node.resources.uptime)) // "2d 10h" instead of a raw string cut mid-word
                                }
                                if (node.resources.dockerContainers > 0) {
                                    append(" · ${node.resources.dockerContainers} ctr")
                                }
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = AppColors.textMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    StatusChip(
                        text = if (node.networkSpeed.pingMs > 0) "${node.networkSpeed.pingMs}ms" else if (node.isOnline) "OK" else "OFF",
                        level = when {
                            node.isOutOfReach -> StatusLevel.UNKNOWN
                            !node.isOnline -> StatusLevel.CRITICAL
                            node.networkSpeed.pingMs in 1..160 -> StatusLevel.OK
                            node.networkSpeed.pingMs > 160 -> StatusLevel.WARNING
                            else -> StatusLevel.OK
                        }
                    )
                    OutlinedButton(
                        onClick = onSsh,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Icon(Icons.Default.Terminal, contentDescription = "SSH ${node.hostname}", modifier = Modifier.size(13.dp))
                        Spacer(Modifier.width(3.dp))
                        Text("SSH", fontSize = 12.sp)
                    }
                }
            }

            // 3 compact resource bars: CPU / RAM / Disk
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                NocMiniMeter(
                    label = "CPU",
                    fraction = cpuFrac,
                    color = node.cpuLevel().color(),
                    modifier = Modifier.weight(1f)
                )
                NocMiniMeter(
                    label = "RAM",
                    fraction = memFrac,
                    color = node.memLevel().color(),
                    modifier = Modifier.weight(1f)
                )
                NocMiniMeter(
                    label = "Disk",
                    fraction = diskFrac,
                    color = when {
                        diskFrac == null -> AppColors.textMuted
                        diskFrac >= 0.85f -> AppColors.danger
                        diskFrac >= 0.70f -> AppColors.warning
                        else -> AppColors.success
                    },
                    modifier = Modifier.weight(1f)
                )
            }

            if (beats.isNotEmpty()) {
                HeartbeatBar(beats = beats, modifier = Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
private fun NocMiniMeter(
    label: String,
    fraction: Float?,
    color: Color,
    modifier: Modifier = Modifier
) {
    val safeFraction = fraction?.takeIf { it.isFinite() }?.coerceIn(0f, 1f)
    val pctText = safeFraction?.let { "${(it * 100f).roundToInt()}%" } ?: "--"
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(label, style = MaterialTheme.typography.labelSmall, color = AppColors.textSecondary)
            Text(pctText, style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold), color = AppColors.textPrimary)
        }
        LinearProgressIndicator(
            progress = { safeFraction ?: 0f },
            modifier = Modifier
                .fillMaxWidth()
                .height(4.dp)
                .clip(RoundedCornerShape(999.dp)),
            color = color,
            trackColor = AppColors.surfaceVariant
        )
    }
}
