package com.opsdeck.app.ui.components

import com.opsdeck.app.model.TracerouteHop
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Route
import androidx.compose.material.icons.filled.Router
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.opsdeck.app.ui.theme.AppColors
import com.opsdeck.app.ui.theme.AppTextStyles
import com.opsdeck.app.ui.theme.Spacing
import java.util.Locale

/** The port and the DNS answer side by side, equally high. */
@Composable
internal fun ProbeSummaryRow(port: Int, state: NetworkDiagnosticsUiState, resolvedIp: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min),
        horizontalArrangement = Arrangement.spacedBy(Spacing.md)
    ) {
        ProbeSummaryCard(
            icon = Icons.Default.Router,
            label = "Port $port",
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
        ) {
            StatusChip(
                text = when (state.tcpOpen) {
                    null -> "Pending"
                    true -> "Open"
                    false -> "Closed"
                },
                level = when (state.tcpOpen) {
                    null -> StatusLevel.UNKNOWN
                    true -> StatusLevel.OK
                    false -> StatusLevel.CRITICAL
                }
            )
            Spacer(Modifier.height(Spacing.sm))
            if (state.isTesting && state.tcpOpen == null) {
                ShimmerBox(
                    Modifier
                        .fillMaxWidth(0.8f)
                        .height(12.dp)
                )
            } else {
                Text(
                    text = if (state.tcpOpen == null) "Not checked yet" else probeStatusDetail(state.tcpStatus),
                    style = MaterialTheme.typography.bodySmall,
                    color = AppColors.textSecondary,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        ProbeSummaryCard(
            icon = Icons.Default.Dns,
            label = "DNS",
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
        ) {
            Text(
                text = resolvedIp.ifBlank { "--" },
                style = MaterialTheme.typography.titleSmall.merge(AppTextStyles.mono),
                color = AppColors.textPrimary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.height(Spacing.xs))
            Text(text = "Resolved address", style = MaterialTheme.typography.bodySmall, color = AppColors.textSecondary)
        }
    }
}

@Composable
internal fun PortScanCard(isScanning: Boolean, results: List<PortScanResult>) {
    AppCard(modifier = Modifier.fillMaxWidth()) {
        SectionHeader(
            title = "Port scan",
            subtitle = if (isScanning) {
                "Scanning ${COMMON_PORTS.size} common service ports… (${results.size}/${COMMON_PORTS.size})"
            } else {
                "${results.count { it.isOpen }} of ${results.size} open"
            }
        )
        Spacer(Modifier.height(Spacing.sm))
        if (isScanning && results.isEmpty()) {
            DiagnosticsSkeletonRows(count = 4)
        } else {
            val sortedResults = results.sortedWith(compareByDescending<PortScanResult> { it.isOpen }.thenBy { it.port })
            sortedResults.forEachIndexed { index, result ->
                PortScanRow(result = result, showDivider = index < sortedResults.lastIndex)
            }
            if (isScanning) {
                Spacer(Modifier.height(Spacing.sm))
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                    CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.dp, color = AppColors.primary)
                }
            }
        }
    }
}

@Composable
internal fun RouteCard(state: NetworkDiagnosticsUiState, resolvedIp: String) {
    val hops = state.hops
    AppCard(modifier = Modifier.fillMaxWidth()) {
        SectionHeader(
            title = "Route",
            subtitle = when {
                state.isTesting -> "Tracing route…"
                hops.isEmpty() -> null
                else -> routeSummary(hops, resolvedIp)
            }
        )
        // Without root, Android often does not allow a full trace
        state.routeNotice?.let { notice ->
            Spacer(Modifier.height(Spacing.md))
            RouteFallbackNotice(text = notice)
        }
        when {
            state.isTesting && hops.isEmpty() -> {
                Spacer(Modifier.height(Spacing.md))
                DiagnosticsSkeletonRows(count = 3)
            }
            // The notice above already says why there is no route
            hops.isEmpty() && state.routeNotice != null -> Unit
            hops.isEmpty() -> EmptyState(
                icon = Icons.Default.Route,
                title = "No route yet",
                message = "Check a port to see the route."
            )
            else -> {
                Spacer(Modifier.height(Spacing.sm))
                hops.forEachIndexed { index, hop ->
                    RouteHopRow(hop = hop, showDivider = index < hops.lastIndex)
                }
            }
        }
    }
}

/** Compact half-width result card: tinted icon + label, then the result itself. Read as one item by TalkBack. */
@Composable
private fun ProbeSummaryCard(
    icon: ImageVector,
    label: String,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    AppCard(
        modifier = modifier.semantics(mergeDescendants = true) {},
        contentPadding = PaddingValues(Spacing.md)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(imageVector = icon, contentDescription = null, tint = AppColors.primary, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = AppColors.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Spacer(Modifier.height(Spacing.sm))
        content()
    }
}

@Composable
private fun PortScanRow(result: PortScanResult, showDivider: Boolean) {
    Column {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .semantics(mergeDescendants = true) {},
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.md)
        ) {
            Text(
                text = "${result.port}",
                style = MaterialTheme.typography.labelLarge.merge(AppTextStyles.mono),
                color = AppColors.textPrimary,
                modifier = Modifier.width(44.dp)
            )
            Text(
                text = result.serviceName,
                style = MaterialTheme.typography.bodyMedium,
                color = AppColors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            if (result.isOpen && result.rttMs >= 0) {
                Text(text = "${result.rttMs} ms", style = AppTextStyles.mono, color = AppColors.textSecondary)
            }
            // A closed port is normal for services a host doesn't run, so it reads neutral rather than critical
            StatusChip(
                text = if (result.isOpen) "Open" else "Closed",
                level = if (result.isOpen) StatusLevel.OK else StatusLevel.UNKNOWN
            )
        }
        if (showDivider) HorizontalDivider(color = AppColors.outline.copy(alpha = 0.6f))
    }
}

@Composable
private fun RouteHopRow(hop: TracerouteHop, showDivider: Boolean) {
    val badgeColor = if (hop.isTarget) StatusLevel.OK.color() else AppColors.primary
    val hostIsIp = hop.hostname == hop.ip
    Column {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .padding(vertical = Spacing.xs)
                .semantics(mergeDescendants = true) {},
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.md)
        ) {
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .background(badgeColor.softTint(), CircleShape)
                    .clearAndSetSemantics { contentDescription = if (hop.hopNumber > 0) "Hop ${hop.hopNumber}" else "Direct answer" },
                contentAlignment = Alignment.Center
            ) {
                Text(text = if (hop.hopNumber > 0) "${hop.hopNumber}" else "–", style = MaterialTheme.typography.labelMedium, color = badgeColor)
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = hop.hostname,
                    style = if (hostIsIp) {
                        MaterialTheme.typography.bodyMedium.merge(AppTextStyles.mono)
                    } else {
                        MaterialTheme.typography.bodyMedium
                    },
                    color = AppColors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (!hostIsIp) {
                    Text(
                        text = hop.ip,
                        style = AppTextStyles.mono,
                        color = AppColors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            if (hop.isTarget) StatusChip(text = "Target", level = StatusLevel.OK)
            Text(text = "${hop.rttMs} ms", style = AppTextStyles.mono, color = AppColors.textSecondary)
        }
        if (showDivider) HorizontalDivider(color = AppColors.outline.copy(alpha = 0.6f))
    }
}

/** Info-style inline notice, matching the banner's info tint. */
@Composable
private fun RouteFallbackNotice(text: String) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = AppColors.primary.softTint(),
        contentColor = AppColors.textPrimary
    ) {
        Row(
            modifier = Modifier.padding(horizontal = Spacing.md, vertical = Spacing.sm),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
        ) {
            Icon(imageVector = Icons.Default.Info, contentDescription = null, tint = AppColors.primary, modifier = Modifier.size(20.dp))
            Text(text = text, style = MaterialTheme.typography.bodySmall, color = AppColors.textPrimary)
        }
    }
}

/** Shimmer placeholders shaped like port / hop rows while a scan or trace is in flight. */
@Composable
private fun DiagnosticsSkeletonRows(count: Int) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .semantics { contentDescription = "Loading" },
        verticalArrangement = Arrangement.spacedBy(Spacing.md)
    ) {
        repeat(count) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Spacing.md)
            ) {
                ShimmerBox(Modifier.size(28.dp), CircleShape)
                ShimmerBox(
                    Modifier
                        .weight(1f)
                        .height(14.dp)
                )
                ShimmerBox(
                    Modifier
                        .width(56.dp)
                        .height(22.dp),
                    CircleShape
                )
            }
        }
    }
}

private val probeStatusCodes = listOf("OPEN", "CLOSED", "TIMEOUT", "UNREACHABLE", "UNRESOLVED")
private val socketTimeoutSuffix = Regex("""after (\d+)\s*ms$""")

/**
 * RealNetworkProbeEngine reports "OPEN 🟢 (12 ms)", "CLOSED 🔴 (reason)" or "TIMEOUT 🟡 (No SYN-ACK)". The chip already
 * says open or closed, so only the detail is shown, in sentence case; any other text ("Probe failed: …") is kept as is.
 */
private fun probeStatusDetail(statusText: String): String {
    val code = probeStatusCodes.firstOrNull { statusText.startsWith(it) } ?: return statusText
    var detail = statusText.substringAfter('(', "").removeSuffix(")").trim()
    // Android socket errors end with a readable reason: "… isConnected failed: ECONNREFUSED (Connection refused)"
    if (detail.endsWith(")") && '(' in detail) detail = detail.substringAfterLast('(').removeSuffix(")").trim()
    socketTimeoutSuffix.find(detail)?.let { return "No response after ${it.groupValues[1]} ms" }
    return when {
        code == "OPEN" -> if (detail.isEmpty()) "Handshake completed" else "Handshake in $detail"
        code == "TIMEOUT" -> "Timed out, no SYN-ACK"
        code == "UNREACHABLE" -> "No route to host"
        code == "UNRESOLVED" -> "DNS resolution failed"
        detail.isEmpty() -> "Connection refused"
        ' ' in detail -> detail.replaceFirstChar { it.titlecase(Locale.US) }
        else -> detail
    }
}
