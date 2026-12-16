package com.opsdeck.app.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.NetworkCheck
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.ViewInAr
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.model.RealNetworkProbeEngine
import com.opsdeck.app.ui.theme.AppColors
import com.opsdeck.app.ui.theme.AppTextStyles
import com.opsdeck.app.ui.theme.Spacing

/**
 * Inventory card: status + identity on top, CPU/RAM/disk bars in the middle, latency/uptime/containers below.
 * Includes a 1-tap SSH terminal launch button so operators can open a shell in 1 tap instead of 3.
 */
@Composable
fun NodeCard(
    node: FleetNode,
    onClick: () -> Unit,
    onCopyIp: (String) -> Unit,
    modifier: Modifier = Modifier,
    beats: List<StatusLevel> = emptyList(),
    onOpenTerminal: ((FleetNode) -> Unit)? = null,
    onEditHost: ((FleetNode) -> Unit)? = null
) {
    val level = node.healthLevel()
    val res = node.resources
    val hasValidPing = node.isOnline &&
        node.networkSpeed.pingMs > 0 &&
        RealNetworkProbeEngine.validatePingSanity(node, node.networkSpeed.pingMs.toLong(), node.networkSpeed.lastMeasuredRoute)
    AppCard(
        modifier = modifier.fillMaxWidth(),
        onClick = onClick,
        onClickLabel = "Open ${node.hostname} details",
        contentPadding = PaddingValues(start = Spacing.lg, top = Spacing.md, end = Spacing.xs, bottom = Spacing.md)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            StatusDot(level = level, size = 12.dp)
            Spacer(Modifier.width(Spacing.md))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = node.hostname,
                    style = MaterialTheme.typography.titleMedium.merge(AppTextStyles.metricMedium),
                    color = AppColors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "${node.regionDisplayName} · ${node.publicIp}",
                    style = MaterialTheme.typography.bodySmall,
                    color = AppColors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            StatusChip(text = node.healthLabel(), level = level)
            if (onOpenTerminal != null) {
                IconButton(onClick = { onOpenTerminal(node) }) {
                    Icon(
                        imageVector = Icons.Default.Terminal,
                        contentDescription = "Open SSH terminal on ${node.hostname}",
                        tint = AppColors.primary
                    )
                }
            }
            if (onEditHost != null) {
                IconButton(onClick = { onEditHost(node) }) {
                    Icon(
                        imageVector = Icons.Default.Edit,
                        contentDescription = "Edit ${node.hostname}",
                        tint = AppColors.textMuted
                    )
                }
            }
            IconButton(onClick = { onCopyIp(node.publicIp) }) {
                Icon(imageVector = Icons.Default.ContentCopy, contentDescription = "Copy ${node.hostname} public IP", tint = AppColors.textMuted)
            }
        }
        Spacer(Modifier.height(Spacing.sm))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(end = Spacing.md),
            horizontalArrangement = Arrangement.spacedBy(Spacing.md)
        ) {
            MiniMetric("CPU", res.cpuFraction, node.cpuLevel(), Modifier.weight(1f))
            MiniMetric("RAM", res.memoryUsedFraction, node.memLevel(), Modifier.weight(1f))
            MiniMetric("Disk", res.diskUsedFraction, node.diskLevel(), Modifier.weight(1f))
        }
        Spacer(Modifier.height(Spacing.sm))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(end = Spacing.md),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.md)
        ) {
            InfoLine(
                icon = Icons.Default.NetworkCheck,
                text = when {
                    !node.isOnline -> "--"
                    hasValidPing && node.networkSpeed.hopCount > 0 ->
                        "${node.networkSpeed.pingMs} ms (${node.networkSpeed.hopCount}n) · ${node.networkSpeed.lastMeasuredRoute}"
                    hasValidPing ->
                        "${node.networkSpeed.pingMs} ms · ${node.networkSpeed.lastMeasuredRoute}"
                    node.networkSpeed.lastMeasuredRoute.contains("Suspicious", ignoreCase = true) ->
                        node.networkSpeed.lastMeasuredRoute
                    else -> "--"
                },
                tint = if (node.isOnline) node.pingLevel().color() else AppColors.textMuted
            )
            InfoLine(
                icon = Icons.Default.Schedule,
                text = res.uptime.takeIf { it.isNotBlank() && it != "--" }?.let { "up ${compactUptime(it)}" } ?: "uptime --"
            )
            InfoLine(icon = Icons.Default.ViewInAr, text = "${res.dockerContainers}")
            // The role tag takes what is left and ellipsizes, instead of squeezing the uptime down to "…"
            Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
                TagChip(text = node.roles.firstOrNull() ?: node.provider)
            }
        }
        if (beats.isNotEmpty()) {
            Spacer(Modifier.height(Spacing.sm))
            HeartbeatBar(
                beats = beats,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(end = Spacing.md)
            )
        }
    }
}

@Composable
private fun MiniMetric(label: String, fraction: Float?, level: StatusLevel, modifier: Modifier = Modifier) {
    Column(modifier = modifier) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(text = label, style = MaterialTheme.typography.labelSmall, color = AppColors.textMuted, modifier = Modifier.weight(1f))
            Text(
                text = fraction?.let { "${(it * 100).toInt()}%" } ?: "--",
                style = MaterialTheme.typography.labelMedium.merge(AppTextStyles.mono),
                color = AppColors.textPrimary
            )
        }
        Spacer(Modifier.height(4.dp))
        UsageBar(fraction = fraction ?: 0f, level = if (fraction == null) StatusLevel.UNKNOWN else level, height = 5.dp)
    }
}
