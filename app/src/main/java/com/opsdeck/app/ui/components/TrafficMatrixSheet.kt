package com.opsdeck.app.ui.components

import androidx.compose.ui.platform.LocalContext
import com.opsdeck.app.model.AppContainer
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
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.ui.theme.AppColors
import com.opsdeck.app.ui.theme.AppTextStyles
import com.opsdeck.app.ui.theme.Spacing
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch

data class NodeTrafficAccounting(
    val hostname: String,
    val region: String,
    val rxGb: Double,
    val txGb: Double,
    val error: String? = null
)

@Composable
fun TrafficMatrixSheet(
    nodes: List<FleetNode>,
    onDismiss: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val errorBoundary = rememberErrorBoundary()
    val scrollState = rememberScrollState()
    val context = LocalContext.current
    val sshSession = remember(context) { AppContainer.get(context).sshSession }

    var isLoading by remember { mutableStateOf(false) }
    val accountingList = remember { mutableStateListOf<NodeTrafficAccounting>() }

    fun queryLiveProcNetDev() {
        // Set before launch so a tap during the opening query can't start a second fleet-wide fan-out
        if (isLoading) return
        isLoading = true
        scope.launch {
            errorBoundary.clear()
            accountingList.clear()
            try {
                // coroutineScope: a failing child is rethrown here (caught below) instead of crashing the app
                val results = kotlinx.coroutines.coroutineScope { nodes.map { node ->
                    async(Dispatchers.IO) {
                        // sed splits "eth0:123456" (no space once counters grow large) so awk field numbers stay valid
                        val cmd = "sed 's/:/ /' /proc/net/dev | awk 'NR>2 && \$1 != \"lo\" {rx+=\$2; tx+=\$10} END {printf \"%.2f|%.2f\", rx/1073741824, tx/1073741824}'"
                        val answer = sshSession.executeCommandTyped(node, cmd, 3000L)
                        val out = answer.asText()
                        if (!answer.isSuccess || !out.contains("|")) {
                            NodeTrafficAccounting(node.hostname, node.regionShortCode, 0.0, 0.0, if (answer.isSuccess) out else answer.problem)
                        } else {
                            val parts = out.split("|")
                            NodeTrafficAccounting(
                                hostname = node.hostname,
                                region = node.regionShortCode,
                                rxGb = parts.getOrNull(0)?.trim()?.toDoubleOrNull() ?: 0.0,
                                txGb = parts.getOrNull(1)?.trim()?.toDoubleOrNull() ?: 0.0
                            )
                        }
                    }
                }.awaitAll() }
                accountingList.addAll(results)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                errorBoundary.reportError(e)
            } finally {
                isLoading = false
            }
        }
    }

    // Invariant 1: No automatic SSH fan-out on sheet open; user explicitly taps Refresh to query /proc/net/dev.
    val reachable = accountingList.filter { it.error == null }
    val maxRxGb = reachable.maxOfOrNull { it.rxGb } ?: 0.0

    AppBottomSheet(onDismiss = onDismiss) {
        SheetHeader(
            title = "Node traffic",
            subtitle = "Received and sent since each node started",
            icon = Icons.Default.Hub,
            onClose = onDismiss,
            actions = {
                IconButton(onClick = { queryLiveProcNetDev() }, enabled = !isLoading) {
                    if (isLoading) {
                        CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(imageVector = Icons.Default.Refresh, contentDescription = "Refresh traffic")
                    }
                }
            }
        )

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(scrollState)
                .padding(horizontal = Spacing.lg),
            verticalArrangement = Arrangement.spacedBy(Spacing.md)
        ) {
            ErrorBoundaryBanner(controller = errorBoundary, onRetry = { queryLiveProcNetDev() })

            when {
                isLoading -> repeat(4) { SkeletonListCard() }
                accountingList.isEmpty() && errorBoundary.currentError == null -> {
                    if (nodes.isEmpty()) {
                        EmptyState(
                            icon = Icons.Default.Hub,
                            title = "No nodes yet",
                            message = "Add a node to see its traffic here."
                        )
                    } else {
                        EmptyState(
                            icon = Icons.Default.Hub,
                            title = "No traffic data",
                            message = "Refresh to read the counters of every node.",
                            actionLabel = "Refresh",
                            onAction = { queryLiveProcNetDev() }
                        )
                    }
                }
                accountingList.isNotEmpty() -> {
                    TrafficTotalsCard(
                        totalRxGb = reachable.sumOf { it.rxGb },
                        totalTxGb = reachable.sumOf { it.txGb },
                        reporting = reachable.size,
                        total = accountingList.size
                    )
                    accountingList.forEach { item ->
                        TrafficNodeCard(item = item, maxRxGb = maxRxGb)
                    }
                }
            }

            Spacer(Modifier.height(Spacing.xl))
        }
    }
}

/** Fleet-wide sum of the reachable servers' counters. */
@Composable
private fun TrafficTotalsCard(totalRxGb: Double, totalTxGb: Double, reporting: Int, total: Int) {
    AppCard(
        modifier = Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {},
        contentPadding = PaddingValues(horizontal = Spacing.lg, vertical = Spacing.md)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.md)
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(text = "All nodes", style = MaterialTheme.typography.titleSmall, color = AppColors.textPrimary)
                Text(
                    text = "$reporting of $total ${if (total == 1) "node" else "nodes"} answered",
                    style = MaterialTheme.typography.bodySmall,
                    color = AppColors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Column(horizontalAlignment = Alignment.End) {
                TrafficValue(label = "RX", gb = totalRxGb)
                TrafficValue(label = "TX", gb = totalTxGb)
            }
        }
    }
}

@Composable
private fun TrafficNodeCard(item: NodeTrafficAccounting, maxRxGb: Double) {
    AppCard(
        modifier = Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {},
        contentPadding = PaddingValues(horizontal = Spacing.lg, vertical = Spacing.md)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
            ) {
                Text(
                    text = item.hostname,
                    style = MaterialTheme.typography.titleSmall.merge(AppTextStyles.mono),
                    color = AppColors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                TagChip(text = item.region)
            }
            if (item.error != null) {
                Spacer(Modifier.width(Spacing.sm))
                StatusChip(text = "Unreachable", level = StatusLevel.CRITICAL)
            }
        }
        if (item.error == null) {
            Spacer(Modifier.height(Spacing.md))
            // RX relative to the busiest server in the list
            UsageBar(
                fraction = if (maxRxGb > 0) (item.rxGb / maxRxGb).toFloat() else 0f,
                level = StatusLevel.OK,
                height = 4.dp
            )
            Spacer(Modifier.height(Spacing.sm))
            Row(verticalAlignment = Alignment.CenterVertically) {
                TrafficValue(label = "RX", gb = item.rxGb)
                Spacer(Modifier.weight(1f))
                TrafficValue(label = "TX", gb = item.txGb)
            }
        } else {
            Spacer(Modifier.height(Spacing.xs))
            Text(
                text = item.error.trim().ifEmpty { "No response over SSH" },
                style = MaterialTheme.typography.bodySmall,
                color = AppColors.textSecondary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun TrafficValue(label: String, gb: Double) {
    Row {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = AppColors.textSecondary,
            modifier = Modifier.alignByBaseline()
        )
        Spacer(Modifier.width(Spacing.xs))
        Text(
            text = formatTrafficGb(gb),
            style = AppTextStyles.metricMedium,
            color = AppColors.textPrimary,
            modifier = Modifier.alignByBaseline()
        )
    }
}

private fun formatTrafficGb(gb: Double): String = "${String.format(Locale.US, "%.2f", gb)} GB"
