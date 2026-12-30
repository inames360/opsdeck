package com.opsdeck.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.opsdeck.app.model.AppContainer
import com.opsdeck.app.model.FleetAlert
import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.model.FleetPoint
import com.opsdeck.app.model.TriageIncident
import com.opsdeck.app.ui.components.AppCard
import com.opsdeck.app.ui.components.ChartSeries
import com.opsdeck.app.ui.components.ConfirmActionDialog
import com.opsdeck.app.ui.components.FleetSummary
import com.opsdeck.app.ui.components.HealthThresholds
import com.opsdeck.app.ui.components.HeartbeatBar
import com.opsdeck.app.ui.components.NavRow
import com.opsdeck.app.ui.components.SectionHeader
import com.opsdeck.app.ui.components.SettingsGroup
import com.opsdeck.app.ui.components.StatusDot
import com.opsdeck.app.ui.components.StatusLevel
import com.opsdeck.app.ui.components.TimeSeriesChart
import com.opsdeck.app.ui.components.UsageBar
import com.opsdeck.app.ui.components.color
import com.opsdeck.app.ui.components.cpuLevel
import com.opsdeck.app.ui.components.diskLevel
import com.opsdeck.app.ui.components.formatBitRate
import com.opsdeck.app.ui.components.formatRelativeTime
import com.opsdeck.app.ui.components.hasValidPing
import com.opsdeck.app.ui.components.healthLevel
import com.opsdeck.app.ui.components.healthRank
import com.opsdeck.app.ui.components.isDown
import com.opsdeck.app.ui.components.isOnline
import com.opsdeck.app.ui.components.isOutOfReach
import com.opsdeck.app.ui.components.isUnprobed
import com.opsdeck.app.ui.components.memLevel
import com.opsdeck.app.ui.components.plainProblem
import com.opsdeck.app.ui.components.problemLabel
import com.opsdeck.app.ui.components.problemsWithoutAlert
import com.opsdeck.app.ui.components.softTint
import com.opsdeck.app.ui.theme.AppColors
import com.opsdeck.app.ui.theme.Spacing
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** One node (or certificate domain) with everything that is wrong with it. */
internal data class HomeProblem(val name: String, val level: StatusLevel, val labels: List<String>)

/**
 * Problems grouped by node, worst first. The triage queue is preferred because it includes certificates; a node can also
 * be in trouble without an alert, and then it is listed too, so this never says "fine" above a red node.
 */
internal fun homeProblems(incidents: List<TriageIncident>?, alerts: List<FleetAlert>, nodes: List<FleetNode>): List<HomeProblem> {
    val nodeByName = nodes.associateBy { it.hostname.lowercase() }
    val raised = incidents?.map { Triple(it.node, it.severity.uppercase(), it.plainProblem()) }
        ?: alerts.map { Triple(it.hostname, it.severity.name, problemLabel(it.title)) }
    val found = raised.mapNotNull { (name, severity, label) ->
        val level = when (severity) {
            "CRITICAL" -> StatusLevel.CRITICAL
            "WARNING" -> StatusLevel.WARNING
            else -> return@mapNotNull null
        }
        HomeProblem(name, level, listOf(label))
    } + nodes.mapNotNull { node ->
        node.problemsWithoutAlert().takeIf { it.isNotEmpty() }?.let { labels ->
            HomeProblem(node.hostname, if (node.memLevel() == StatusLevel.CRITICAL) StatusLevel.CRITICAL else StatusLevel.WARNING, labels)
        }
    }
    // The history knows a node by its lower-case name, so names are compared without case
    return found.groupBy { it.name.lowercase() }
        .map { (key, parts) ->
            val node = nodeByName[key]
            val labels = parts.flatMap { it.labels }.distinct()
            HomeProblem(
                name = node?.hostname ?: parts.first().name,
                level = StatusLevel.worstOf(parts.map { it.level }),
                // The other numbers are from before it went away
                labels = if (node != null && node.isDown && "Offline" in labels) listOf("Offline") else labels
            )
        }
        .sortedBy { healthRank(it.level) }
}

/** Nodes with a problem whose alerts are all snoozed or muted. */
internal fun hiddenProblemCount(nodes: List<FleetNode>, problems: List<HomeProblem>): Int {
    val listed = problems.map { it.name.lowercase() }.toSet()
    return nodes.count { it.healthLevel() in setOf(StatusLevel.WARNING, StatusLevel.CRITICAL) && it.hostname.lowercase() !in listed }
}

internal fun homeHeadline(total: Int, isChecked: Boolean, problems: List<HomeProblem>, hidden: Int = 0): String = when {
    total == 0 -> "No nodes yet"
    problems.isNotEmpty() -> if (problems.size == 1) "1 needs attention" else "${problems.size} need attention"
    !isChecked -> "Not checked yet"
    hidden > 0 -> "No new alerts"
    else -> "Everything is fine"
}

private const val MAX_HOME_PROBLEMS = 3
private const val MAX_HOME_NODES = 6

/** What is wrong right now, and the way to it. */
@Composable
internal fun HomeStatusCard(
    state: DashboardState,
    online: Int,
    onOpenAlerts: () -> Unit,
    onOpenNodes: () -> Unit,
    onOpenNode: (FleetNode) -> Unit
) {
    val problems = remember(state.incidents, state.alerts, state.nodes) { homeProblems(state.incidents, state.alerts, state.nodes) }
    val hidden = remember(problems, state.nodes) { hiddenProblemCount(state.nodes, problems) }
    val total = state.nodes.size
    val isChecked = remember(state.nodes) { state.nodes.any { it.resources.probedAtMs > 0L || !it.isUnprobed } }
    val level = when {
        problems.isNotEmpty() -> problems.first().level
        total == 0 || !isChecked || hidden > 0 -> StatusLevel.UNKNOWN
        else -> StatusLevel.OK
    }
    AppCard(modifier = Modifier.fillMaxWidth(), contentPadding = PaddingValues(vertical = Spacing.xs)) {
        Row(
            modifier = Modifier.padding(horizontal = Spacing.lg, vertical = Spacing.md),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Box(Modifier.size(48.dp).background(level.color().softTint(), CircleShape), contentAlignment = Alignment.Center) {
                Icon(level.icon, contentDescription = null, tint = level.color(), modifier = Modifier.size(26.dp))
            }
            Column(modifier = Modifier.weight(1f)) {
                // Only the headline is announced: the age below changes all the time
                Text(
                    text = homeHeadline(total, isChecked, problems, hidden),
                    style = MaterialTheme.typography.titleLarge,
                    color = AppColors.textPrimary,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                )
                Text(
                    text = if (total == 0) "Add a node, or import your config in Settings" else buildString {
                        append("$online of $total nodes online · ")
                        if (hidden > 0) append("$hidden snoozed or muted · ")
                        append(lastCheckedText(state))
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = AppColors.textSecondary
                )
            }
        }
        problems.take(MAX_HOME_PROBLEMS).forEach { problem ->
            RowDivider(start = 46.dp)
            NavRow(
                title = problem.name,
                hint = problem.labels.joinToString(" · "),
                leading = { StatusDot(level = problem.level, modifier = Modifier.padding(horizontal = 4.dp)) },
                onClick = {
                    val node = state.nodes.find { it.hostname.equals(problem.name, ignoreCase = true) }
                    if (node != null) onOpenNode(node) else onOpenAlerts()
                }
            )
        }
        val more = problems.size - MAX_HOME_PROBLEMS
        if (more > 0) {
            RowDivider(start = 46.dp)
            NavRow(title = "$more more", onClick = onOpenNodes, modifier = Modifier.padding(start = 32.dp))
        }
        // Some problems have no alert and are only fixed on the node itself
        if (state.incidents?.isNotEmpty() ?: state.alerts.isNotEmpty()) {
            RowDivider(start = 46.dp)
            TextButton(onClick = onOpenAlerts, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(if (problems.isEmpty()) "Show alerts" else "Show details and fix") }
        }
        OpenSshSessionsRow()
    }
}

@Composable
internal fun RowDivider(start: Dp = Spacing.lg) {
    HorizontalDivider(modifier = Modifier.padding(start = start, end = Spacing.lg), color = AppColors.outline.copy(alpha = 0.6f))
}

/** "checked 5m ago"; ticks by itself while the screen is visible. */
@Composable
private fun lastCheckedText(state: DashboardState): String {
    val lifecycleOwner = LocalLifecycleOwner.current
    val nowMs by produceState(initialValue = System.currentTimeMillis(), key1 = state.lastRefreshMs, key2 = lifecycleOwner) {
        value = System.currentTimeMillis()
        if (state.lastRefreshMs <= 0L) return@produceState
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                val now = System.currentTimeMillis()
                value = now
                delay(if (now - state.lastRefreshMs < 60_000L) 10_000L else 60_000L)
            }
        }
    }
    return when {
        state.isRefreshing -> "checking now…"
        state.lastRefreshMs <= 0L -> "not checked yet"
        else -> "checked ${formatRelativeTime(state.lastRefreshMs, nowMs)}"
    }
}

/** Only there while SSH sessions are open, so they can be closed from here. */
@Composable
private fun OpenSshSessionsRow() {
    val context = LocalContext.current
    val sshSession = remember(context) { AppContainer.get(context).sshSession }
    val revision by sshSession.stateRevision.collectAsStateWithLifecycle()
    val count = remember(revision) { sshSession.poolSummary().connectedSessions }
    if (count <= 0) return
    val scope = rememberCoroutineScope()
    var confirm by remember { mutableStateOf(false) }
    val sessions = "$count open SSH session${if (count == 1) "" else "s"}"
    RowDivider()
    Row(
        modifier = Modifier.fillMaxWidth().padding(start = Spacing.lg, end = Spacing.sm),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(sessions, style = MaterialTheme.typography.bodyMedium, color = AppColors.textSecondary, modifier = Modifier.weight(1f))
        TextButton(onClick = { confirm = true }) { Text("Disconnect") }
    }
    if (confirm) {
        ConfirmActionDialog(
            title = "Disconnect SSH?",
            message = "This closes $sessions, including terminal tabs and file transfers.",
            confirmLabel = "Disconnect",
            onConfirm = { scope.launch(Dispatchers.IO) { sshSession.disconnectConnectedSessions("dashboard_manual_disconnect") } },
            onDismiss = { confirm = false }
        )
    }
}

/** Every node on one line: state, recent checks, latency and a terminal. */
@Composable
internal fun HomeNodesCard(
    state: DashboardState,
    onOpenNode: (FleetNode) -> Unit,
    onOpenNodes: () -> Unit,
    onOpenTerminal: ((FleetNode) -> Unit)?,
    modifier: Modifier = Modifier
) {
    val ordered = remember(state.nodes) { state.nodes.sortedWith(compareBy({ healthRank(it.healthLevel()) }, { it.hostname })) }
    SettingsGroup(
        title = "Nodes",
        modifier = modifier,
        action = { TextButton(onClick = onOpenNodes) { Text(if (ordered.isEmpty()) "Add node" else "All ${ordered.size}") } }
    ) {
        if (ordered.isEmpty()) {
            Text(
                text = "No nodes yet. Your servers show up here.",
                style = MaterialTheme.typography.bodyMedium,
                color = AppColors.textSecondary,
                modifier = Modifier.padding(horizontal = Spacing.lg, vertical = Spacing.md)
            )
        }
        ordered.take(MAX_HOME_NODES).forEach { node ->
            HomeNodeRow(node, state.nodeBeats[node.hostname.lowercase()].orEmpty(), { onOpenNode(node) }, onOpenTerminal?.let { open -> { open(node) } })
        }
    }
}

@Composable
private fun HomeNodeRow(node: FleetNode, beats: List<StatusLevel>, onOpen: () -> Unit, onOpenTerminal: (() -> Unit)?) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .clickable(onClickLabel = "Open ${node.hostname}", role = Role.Button, onClick = onOpen)
            .padding(start = Spacing.lg, end = if (onOpenTerminal != null) Spacing.xs else Spacing.lg, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        StatusDot(level = node.healthLevel())
        Spacer(Modifier.width(Spacing.md))
        Column(modifier = Modifier.weight(0.4f)) {
            Text(node.hostname, style = MaterialTheme.typography.titleSmall, color = AppColors.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(node.regionShortCode, style = MaterialTheme.typography.bodySmall, color = AppColors.textMuted, maxLines = 1)
        }
        HeartbeatBar(beats = beats, modifier = Modifier.weight(0.6f))
        Spacer(Modifier.width(Spacing.sm))
        Text(
            text = when {
                node.isUnprobed || node.isOutOfReach -> "--"
                !node.isOnline -> "offline"
                node.hasValidPing -> "${node.networkSpeed.pingMs} ms"
                else -> "--"
            },
            modifier = Modifier.widthIn(min = 48.dp, max = 96.dp),
            textAlign = TextAlign.End,
            style = MaterialTheme.typography.bodySmall,
            color = if (!node.isDown) AppColors.textSecondary else AppColors.danger,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        if (onOpenTerminal != null) {
            IconButton(onClick = onOpenTerminal) {
                Icon(
                    imageVector = Icons.Default.Terminal,
                    contentDescription = "Open SSH terminal on ${node.hostname}",
                    tint = AppColors.primary,
                    modifier = Modifier.size(20.dp)
                )
            }
        }
    }
}

/** How busy the nodes are: the average as a bar, and the node that is closest to its limit. */
@Composable
internal fun HomeLoadCard(nodes: List<FleetNode>, summary: FleetSummary, loading: Boolean, onOpenNodes: () -> Unit, modifier: Modifier = Modifier) {
    val online = remember(nodes) { nodes.filter { it.isOnline } }
    val peakCpu = remember(online) { online.filter { it.resources.cpuFraction != null }.maxByOrNull { it.resources.cpuFraction ?: 0f } }
    val peakMem = remember(online) { online.filter { it.resources.memoryUsedFraction != null }.maxByOrNull { it.resources.memoryUsedFraction ?: 0f } }
    val fullest = remember(online) { online.find { it.hostname == summary.maxDiskHost } }
    SettingsGroup(title = "Load", modifier = modifier) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClickLabel = "Open nodes", role = Role.Button, onClick = onOpenNodes)
                .padding(horizontal = Spacing.lg, vertical = Spacing.md),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            LoadRow("CPU", summary.avgCpuFraction, "highest", peakCpu, peakCpu?.resources?.cpuFraction, peakCpu?.cpuLevel(), loading)
            LoadRow("Memory", summary.avgMemFraction, "highest", peakMem, peakMem?.resources?.memoryUsedFraction, peakMem?.memLevel(), loading)
            LoadRow("Disk", online.mapNotNull { it.resources.diskUsedFraction }.takeIf { it.isNotEmpty() }?.average()?.toFloat(), "fullest", fullest, summary.maxDiskFraction, fullest?.diskLevel(), loading)
            Row(horizontalArrangement = Arrangement.spacedBy(Spacing.md)) {
                LoadFact("Download", summary.rxBytesPerSec?.let { formatBitRate(it) } ?: "--", Modifier.weight(1f))
                LoadFact("Upload", summary.txBytesPerSec?.let { formatBitRate(it) } ?: "--", Modifier.weight(1f))
                if (summary.maxTempC != null) {
                    LoadFact(if (nodes.size > 1 && summary.maxTempHost != null) "Hottest: ${summary.maxTempHost}" else "Hottest", String.format(Locale.US, "%.0f °C", summary.maxTempC), Modifier.weight(1f), tempLevel(summary.maxTempC))
                } else {
                    LoadFact("Latency", summary.avgPingMs?.let { "$it ms" } ?: "--", Modifier.weight(1f))
                }
            }
        }
    }
}

private fun tempLevel(tempC: Double) = StatusLevel.forValue(tempC, HealthThresholds.TEMP_WARN, HealthThresholds.TEMP_CRIT)

@Composable
private fun LoadRow(label: String, average: Float?, peakWord: String, peakNode: FleetNode?, peak: Float?, peakLevel: StatusLevel?, loading: Boolean) {
    Column(modifier = Modifier.semantics(mergeDescendants = true) {}, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.Bottom) {
            Text(label, style = MaterialTheme.typography.bodyMedium, color = AppColors.textPrimary)
            Spacer(Modifier.width(Spacing.sm))
            Text(
                text = when {
                    loading -> "checking…"
                    average == null -> "no data yet"
                    else -> "${(average * 100).toInt()}% average"
                },
                style = MaterialTheme.typography.bodySmall,
                color = AppColors.textSecondary,
                maxLines = 1,
                modifier = Modifier.weight(1f)
            )
            if (peakNode != null && peak != null) {
                Text(
                    text = "$peakWord ${peakNode.hostname} ${(peak * 100).toInt()}%",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (peakLevel == StatusLevel.WARNING || peakLevel == StatusLevel.CRITICAL) peakLevel.color() else AppColors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        UsageBar(fraction = average ?: 0f, level = if (average == null) StatusLevel.UNKNOWN else StatusLevel.OK)
    }
}

@Composable
private fun LoadFact(label: String, value: String, modifier: Modifier = Modifier, level: StatusLevel = StatusLevel.OK) {
    Column(modifier = modifier.semantics(mergeDescendants = true) {}) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = AppColors.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(
            text = value,
            style = MaterialTheme.typography.titleSmall,
            color = if (level == StatusLevel.WARNING || level == StatusLevel.CRITICAL) level.color() else AppColors.textPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
internal fun PerformanceCard(series: List<FleetPoint>, modifier: Modifier = Modifier) {
    val cpu = remember(series) { series.map { it.avgCpuPercent } }
    val mem = remember(series) { series.map { it.avgMemPercent } }
    val rx = remember(series) { series.map { if (it.rxBytesPerSec >= 0) it.rxBytesPerSec * 8f / 1_000_000f else -1f } }
    val tx = remember(series) { series.map { if (it.txBytesPerSec >= 0) it.txBytesPerSec * 8f / 1_000_000f else -1f } }
    val primary = AppColors.primary
    val accent = AppColors.accent

    AppCard(modifier = modifier) {
        SectionHeader(
            title = "History",
            subtitle = if (series.isEmpty()) "Average of all nodes, builds up with each refresh" else "Average of all nodes · last ${series.size} refreshes"
        )
        Spacer(Modifier.height(Spacing.md))
        TimeSeriesChart(
            series = listOf(
                ChartSeries("CPU", cpu, primary, cpu.lastOrNull { it >= 0 }?.let { "${it.toInt()}%" }),
                ChartSeries("Memory", mem, accent, mem.lastOrNull { it >= 0 }?.let { "${it.toInt()}%" })
            ),
            description = "Fleet CPU and memory usage over the last ${series.size} refreshes",
            fixedMax = 100f,
            axisFormatter = { "${it.toInt()}%" }
        )
        Spacer(Modifier.height(Spacing.lg))
        Text(text = "Network (Mbps)", style = MaterialTheme.typography.labelLarge, color = AppColors.textSecondary)
        Spacer(Modifier.height(Spacing.sm))
        TimeSeriesChart(
            series = listOf(
                ChartSeries("Download", rx, primary, rx.lastOrNull { it >= 0 }?.let { String.format(Locale.US, "%.1f", it) }),
                ChartSeries("Upload", tx, accent, tx.lastOrNull { it >= 0 }?.let { String.format(Locale.US, "%.1f", it) })
            ),
            description = "Fleet network throughput over the last ${series.size} refreshes",
            height = 110.dp
        )
    }
}
