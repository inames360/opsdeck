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

internal fun scoreLevel(score: Int, hasData: Boolean): StatusLevel = when {
    !hasData -> StatusLevel.UNKNOWN
    score >= 90 -> StatusLevel.OK
    score >= 70 -> StatusLevel.WARNING
    else -> StatusLevel.CRITICAL
}

internal data class RegionRollup(val code: String, val online: Int, val total: Int, val level: StatusLevel)

@Composable
internal fun HealthHero(
    state: DashboardState,
    online: Int,
    total: Int,
    onRefresh: () -> Unit,
    onOpenAlerts: () -> Unit,
    onOpenRegion: (String) -> Unit
) {
    val hasData = remember(state.nodes) {
        state.nodes.any { it.resources.probedAtMs > 0L || !it.status.equals("unprobed", true) }
    }
    val level = scoreLevel(state.healthScore, hasData)
    val critical = state.incidentCritical ?: remember(state.alerts) { state.alerts.count { it.severity == AlertSeverity.CRITICAL } }
    val warnings = state.incidentWarning ?: remember(state.alerts) { state.alerts.count { it.severity == AlertSeverity.WARNING } }
    val catalogRevision by com.opsdeck.app.config.AppCatalog.revision.collectAsStateWithLifecycle()
    val regionRollups = remember(state.nodes, catalogRevision) {
        val orderedCodes = (com.opsdeck.app.config.AppCatalog.regionOrder() + state.nodes.map { it.regionShortCode }).distinct()
        orderedCodes.mapNotNull { code ->
            val group = state.nodes.filter { it.regionShortCode == code }
            if (group.isEmpty()) null else {
                val levels = group.map { n -> n.healthLevel() }
                RegionRollup(
                    code = code,
                    online = group.count { it.isOnline },
                    total = group.size,
                    level = StatusLevel.worstOf(levels)
                )
            }
        }
    }
    val headline = when (level) {
        StatusLevel.OK -> "All systems operational"
        StatusLevel.WARNING -> "Fleet degraded"
        StatusLevel.CRITICAL -> "Action needed"
        StatusLevel.UNKNOWN -> if (total == 0) "No fleet nodes configured" else "Cached inventory ready"
    }

    val heroContext = androidx.compose.ui.platform.LocalContext.current
    val sshSession = remember(heroContext) { AppContainer.get(heroContext).sshSession }
    val sshRevision by sshSession.stateRevision.collectAsStateWithLifecycle()
    val poolSummary = remember(sshRevision) { sshSession.poolSummary() }

    AppCard(contentPadding = PaddingValues(Spacing.lg)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            HealthGauge(score = state.healthScore, level = level)
            Spacer(Modifier.width(Spacing.lg))
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(text = headline, style = MaterialTheme.typography.titleMedium, color = AppColors.textPrimary)
                Text(
                    text = if (total == 0) "Import a config or add a server" else "$online of $total nodes online",
                    style = MaterialTheme.typography.bodyMedium,
                    color = AppColors.textSecondary
                )
                RefreshStatusLine(
                    lastRefreshMs = state.lastRefreshMs,
                    liveRefreshSeconds = state.liveRefreshSeconds,
                    isRefreshing = state.isRefreshing,
                    isLiveRefreshedThisSession = state.isLiveRefreshedThisSession,
                    poolSummary = poolSummary,
                    onRefresh = onRefresh
                )
            }
        }
        if (critical + warnings > 0 || regionRollups.isNotEmpty()) {
            Spacer(Modifier.height(Spacing.md))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (critical > 0) StatusChip(text = "$critical critical", level = StatusLevel.CRITICAL, onClickLabel = "Open alerts", onClick = onOpenAlerts)
                if (warnings > 0) {
                    StatusChip(
                        text = "$warnings warning${if (warnings == 1) "" else "s"}",
                        level = StatusLevel.WARNING,
                        onClickLabel = "Open alerts",
                        onClick = onOpenAlerts
                    )
                }
                regionRollups.forEach { reg ->
                    StatusChip(
                        text = "${reg.code} ${reg.online}/${reg.total}",
                        level = reg.level,
                        onClickLabel = "Show ${reg.code} nodes",
                        onClick = { onOpenRegion(reg.code) }
                    )
                }
            }
        }
    }
}

@Composable
internal fun HealthGauge(score: Int, level: StatusLevel) {
    val color = level.color()
    val track = AppColors.surfaceVariant
    val sweep = animateFloatAsState(targetValue = score.coerceIn(0, 100) / 100f, animationSpec = tween(700), label = "healthSweep")
    Box(
        modifier = Modifier
            .size(76.dp)
            .semantics { contentDescription = if (level == StatusLevel.UNKNOWN) "Fleet health not measured yet" else "Fleet health $score percent, ${level.label}" },
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val stroke = 8.dp.toPx()
            val arcW = size.width - stroke
            val arcH = size.height - stroke
            if (arcW <= 0f || arcH <= 0f) return@Canvas
            val inset = stroke / 2
            val arcSize = Size(arcW, arcH)
            drawArc(track, startAngle = 135f, sweepAngle = 270f, useCenter = false, topLeft = Offset(inset, inset), size = arcSize, style = Stroke(stroke, cap = StrokeCap.Round))
            if (level != StatusLevel.UNKNOWN) {
                drawArc(color, startAngle = 135f, sweepAngle = 270f * sweep.value, useCenter = false, topLeft = Offset(inset, inset), size = arcSize, style = Stroke(stroke, cap = StrokeCap.Round))
            }
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(text = if (level == StatusLevel.UNKNOWN) "--" else "$score", style = AppTextStyles.metricLarge, color = AppColors.textPrimary)
            Text(text = "health", style = MaterialTheme.typography.labelSmall, color = AppColors.textMuted)
        }
    }
}

@Composable
internal fun ResourceGrid(
    nodes: List<FleetNode>,
    summary: FleetSummary,
    firstProbePending: Boolean,
    onOpenNodes: () -> Unit
) {
    val online = remember(nodes) { nodes.filter { it.isOnline } }
    val peakCpu = remember(online) {
        online.maxByOrNull { it.resources.cpuFraction ?: -1f }?.takeIf { it.resources.cpuFraction != null }
    }
    val peakMem = remember(online) {
        online.maxByOrNull { it.resources.memoryUsedFraction ?: -1f }?.takeIf { it.resources.memoryUsedFraction != null }
    }

    val cpuLevel = remember(online) { StatusLevel.worstOf(online.map { it.cpuLevel() }) }
    val memLevel = remember(online) { StatusLevel.worstOf(online.map { it.memLevel() }) }
    val diskLevel = StatusLevel.forValue((summary.maxDiskFraction ?: -1f) * 100.0, HealthThresholds.DISK_WARN, HealthThresholds.DISK_CRIT)
        .let { if (summary.maxDiskFraction == null) StatusLevel.UNKNOWN else it }
    val tempLevel = StatusLevel.forValue(summary.maxTempC ?: -1.0, HealthThresholds.TEMP_WARN, HealthThresholds.TEMP_CRIT)
    val pingLevel = StatusLevel.forValue((summary.avgPingMs ?: -1).toDouble(), HealthThresholds.PING_WARN, HealthThresholds.PING_CRIT)
    val sshLevel = when {
        summary.total == 0 || summary.unprobed == summary.total -> StatusLevel.UNKNOWN
        summary.sshConnected == summary.total -> StatusLevel.OK
        summary.offline > 0 -> StatusLevel.CRITICAL
        else -> StatusLevel.WARNING
    }

    val tiles: List<@Composable (Modifier) -> Unit> = listOf(
        { m ->
            MetricTile(
                label = "CPU", icon = Icons.Default.Speed, level = cpuLevel, modifier = m,
                value = summary.avgCpuFraction?.let { "${(it * 100).toInt()}" } ?: "--", unit = "%",
                progress = summary.avgCpuFraction ?: 0f,
                progressLevel = StatusLevel.forValue((summary.avgCpuFraction ?: -1f) * 100.0, HealthThresholds.CPU_WARN, HealthThresholds.CPU_CRIT),
                caption = peakCpu?.let { "Peak ${it.hostname} ${((it.resources.cpuFraction ?: 0f) * 100).toInt()}%" } ?: "Fleet average",
                loading = firstProbePending, onClick = onOpenNodes
            )
        },
        { m ->
            MetricTile(
                label = "Memory", icon = Icons.Default.Memory, level = memLevel, modifier = m,
                value = summary.avgMemFraction?.let { "${(it * 100).toInt()}" } ?: "--", unit = "%",
                progress = summary.avgMemFraction ?: 0f,
                progressLevel = StatusLevel.forValue((summary.avgMemFraction ?: -1f) * 100.0, HealthThresholds.MEM_WARN, HealthThresholds.MEM_CRIT),
                caption = peakMem?.let { "Peak ${it.hostname} ${((it.resources.memoryUsedFraction ?: 0f) * 100).toInt()}%" } ?: "Fleet average",
                loading = firstProbePending, onClick = onOpenNodes
            )
        },
        { m ->
            MetricTile(
                label = "Storage", icon = Icons.Default.Storage, level = diskLevel, modifier = m,
                value = summary.maxDiskFraction?.let { "${(it * 100).toInt()}" } ?: "--", unit = "%",
                progress = summary.maxDiskFraction ?: 0f,
                caption = summary.maxDiskHost?.let { "Fullest: $it" } ?: "Root filesystem",
                loading = firstProbePending, onClick = onOpenNodes
            )
        },
        { m ->
            MetricTile(
                label = "Network", icon = Icons.Default.NetworkCheck,
                level = if (summary.rxBytesPerSec == null) StatusLevel.UNKNOWN else StatusLevel.OK, modifier = m,
                value = summary.rxBytesPerSec?.let { formatBitRate(it).substringBefore(' ') } ?: "--",
                unit = summary.rxBytesPerSec?.let { "${formatBitRate(it).substringAfter(' ')} ↓" },
                caption = summary.txBytesPerSec?.let { "↑ ${formatBitRate(it)} upload" } ?: "Throughput, all nodes",
                loading = firstProbePending, onClick = onOpenNodes
            )
        },
        { m ->
            // When cloud VMs report no thermal sensors, show live fleet latency instead of a blank "-- °C" tile
            if (summary.maxTempC != null) {
                MetricTile(
                    label = "Temperature", icon = Icons.Default.Thermostat, level = tempLevel, modifier = m,
                    value = String.format(Locale.US, "%.0f", summary.maxTempC), unit = "°C",
                    caption = summary.maxTempHost?.let { "Hottest: $it" } ?: "Thermal sensor",
                    loading = firstProbePending, onClick = onOpenNodes
                )
            } else {
                MetricTile(
                    label = "Latency", icon = Icons.Default.NetworkCheck, level = pingLevel, modifier = m,
                    value = summary.avgPingMs?.toString() ?: "--", unit = "ms",
                    caption = summary.minPingHost?.let { "Fastest: $it (${summary.minPingMs} ms)" } ?: "Average round trip",
                    loading = firstProbePending, onClick = onOpenNodes
                )
            }
        },
        { m ->
            MetricTile(
                label = "SSH", icon = Icons.Default.Key, level = sshLevel, modifier = m,
                value = "${summary.sshConnected}/${summary.total}",
                caption = when {
                    summary.offline > 0 -> "${summary.offline} unreachable"
                    summary.sshConnected < summary.total -> "${summary.total - summary.sshConnected} standby"
                    else -> "All sessions verified"
                },
                loading = firstProbePending, onClick = onOpenNodes
            )
        }
    )

    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        val columns = when {
            maxWidth >= 840.dp -> 6
            maxWidth >= 560.dp -> 3
            else -> 2
        }
        Column(verticalArrangement = Arrangement.spacedBy(Spacing.md)) {
            tiles.chunked(columns).forEach { row ->
                Row(modifier = Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(Spacing.md)) {
                    row.forEach { tile -> tile(Modifier.weight(1f).fillMaxHeight()) }
                    repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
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
            title = "Performance",
            subtitle = if (series.isEmpty()) "Fleet averages from each refresh" else "Fleet averages · last ${series.size} refreshes"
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
        Text(text = "Network throughput (Mbps)", style = MaterialTheme.typography.labelLarge, color = AppColors.textSecondary)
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
