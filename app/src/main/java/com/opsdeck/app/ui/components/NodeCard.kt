package com.opsdeck.app.ui.components

import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.DropdownMenu
import androidx.compose.material.icons.filled.MoreVert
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
import androidx.compose.material.icons.filled.Terminal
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
import com.opsdeck.app.ui.theme.AppColors
import com.opsdeck.app.ui.theme.AppTextStyles
import com.opsdeck.app.ui.theme.Spacing

/**
 * One node of the inventory: what it is, what is wrong with it, and how busy it is. A tap opens it, the terminal is one
 * tap away, everything else is in its menu.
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
    val problems = remember(node) { node.problemLabels() }
    AppCard(
        modifier = modifier.fillMaxWidth(),
        onClick = onClick,
        onClickLabel = "Open ${node.hostname} details",
        contentPadding = PaddingValues(start = Spacing.lg, top = Spacing.sm, end = Spacing.xs, bottom = Spacing.md)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            StatusDot(level = level, size = 12.dp)
            Spacer(Modifier.width(Spacing.md))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = node.hostname,
                    style = MaterialTheme.typography.titleMedium,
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
            if (onOpenTerminal != null) {
                IconButton(onClick = { onOpenTerminal(node) }) {
                    Icon(
                        imageVector = Icons.Default.Terminal,
                        contentDescription = "Open SSH terminal on ${node.hostname}",
                        tint = AppColors.primary
                    )
                }
            }
            NodeMenu(node, onCopyIp, onEditHost)
        }
        if (problems.isNotEmpty()) {
            Text(
                text = problems.joinToString(" · "),
                style = MaterialTheme.typography.bodyMedium,
                color = level.textOnTint(),
                modifier = Modifier.padding(start = 24.dp, end = Spacing.md, top = 2.dp)
            )
        }
        // An unreachable node has no current numbers, so it shows none
        if (node.isOnline) {
            Spacer(Modifier.height(Spacing.md))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(end = Spacing.md),
                horizontalArrangement = Arrangement.spacedBy(Spacing.lg)
            ) {
                MiniMetric("CPU", res.cpuFraction, node.cpuLevel(), Modifier.weight(1f))
                MiniMetric("Memory", res.memoryUsedFraction, node.memLevel(), Modifier.weight(1f))
                MiniMetric("Disk", res.diskUsedFraction, node.diskLevel(), Modifier.weight(1f))
            }
        }
        if (beats.isNotEmpty()) {
            Spacer(Modifier.height(Spacing.md))
            HeartbeatBar(
                beats = beats,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(end = Spacing.md)
            )
        }
        val facts = nodeFacts(node)
        if (facts.isNotEmpty()) {
            Spacer(Modifier.height(Spacing.sm))
            Text(
                text = facts.joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = AppColors.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(end = Spacing.md)
            )
        }
    }
}

/** Latency, uptime and containers; only what is known. */
internal fun nodeFacts(node: FleetNode): List<String> = buildList {
    if (node.isUnprobed) add("Not checked yet")
    if (node.isOutOfReach) add(OUT_OF_REACH_TEXT)
    if (!node.isOnline) return@buildList
    when {
        node.hasValidPing -> add("${node.networkSpeed.pingMs} ms")
        node.networkSpeed.lastMeasuredRoute.contains("Suspicious", ignoreCase = true) -> add(node.networkSpeed.lastMeasuredRoute)
    }
    node.resources.uptime.takeIf { it.isNotBlank() && it != "--" }?.let { add("up ${compactUptime(it)}") }
    val containers = node.resources.dockerContainers
    if (containers > 0) add("$containers container${if (containers == 1) "" else "s"}")
}

@Composable
private fun NodeMenu(node: FleetNode, onCopyIp: (String) -> Unit, onEditHost: ((FleetNode) -> Unit)?) {
    var isOpen by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { isOpen = true }) {
            Icon(Icons.Default.MoreVert, contentDescription = "More for ${node.hostname}", tint = AppColors.textSecondary)
        }
        DropdownMenu(expanded = isOpen, onDismissRequest = { isOpen = false }) {
            DropdownMenuItem(
                text = { Text("Copy public IP") },
                leadingIcon = { Icon(Icons.Default.ContentCopy, contentDescription = null) },
                onClick = {
                    isOpen = false
                    onCopyIp(node.publicIp)
                }
            )
            if (onEditHost != null) {
                DropdownMenuItem(
                    text = { Text("Edit node") },
                    leadingIcon = { Icon(Icons.Default.Edit, contentDescription = null) },
                    onClick = {
                        isOpen = false
                        onEditHost(node)
                    }
                )
            }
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
