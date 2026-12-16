package com.opsdeck.app.ui.screens

import android.net.TrafficStats
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Hub
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.automirrored.filled.AltRoute
import androidx.compose.material.icons.filled.NetworkCheck
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.model.NodeBenchmarkResult
import com.opsdeck.app.ui.components.AppCard
import com.opsdeck.app.ui.components.BenchmarkHistorySheet
import com.opsdeck.app.ui.components.ChartSeries
import com.opsdeck.app.ui.components.ErrorBoundaryBanner
import com.opsdeck.app.ui.components.TrafficMatrixSheet
import com.opsdeck.app.ui.components.SectionHeader
import com.opsdeck.app.ui.components.StatusChip
import com.opsdeck.app.ui.components.StatusDot
import com.opsdeck.app.ui.components.StatusLevel
import com.opsdeck.app.ui.components.TimeSeriesChart
import com.opsdeck.app.ui.components.TracerouteHop
import com.opsdeck.app.ui.components.healthLevel
import com.opsdeck.app.ui.components.rememberErrorBoundary
import com.opsdeck.app.ui.theme.AppColors
import com.opsdeck.app.ui.theme.AppTextStyles
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

@Composable
fun MetricsScreen(
    nodes: List<FleetNode>,
    isBenchmarking: Boolean,
    testingHostName: String,
    benchmarkPhase: String,
    benchmarkVersion: Int,
    // A lambda so the twice-a-second speed updates recompose only the progress row, not the whole app shell
    liveSpeedMbps: () -> Float,
    liveSpeedResults: Map<String, NodeBenchmarkResult>,
    livePingMap: Map<String, Int>,
    onLivePingUpdated: (String, Int) -> Unit = { _, _ -> },
    modifier: Modifier = Modifier,
    onRunBenchmark: (Long, Long, FleetNode?) -> Unit = { _, _, _ -> },
    onCancelBenchmark: (() -> Unit)? = null,
    onRefreshFleet: () -> Unit = {},
    onNodeUpdated: (FleetNode) -> Unit = {},
    metricsViewModel: MetricsViewModel = viewModel()
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val errorBoundary = rememberErrorBoundary()

    val metricsState by metricsViewModel.uiState.collectAsStateWithLifecycle()
    val isPingingAll = metricsState.isPingingAll
    val isTracingAll = metricsState.isTracingAll
    val tracingHosts = metricsState.tracingHosts
    val liveHopMap = metricsState.liveHopMap
    val liveTraceDetailsMap = metricsState.liveTraceDetailsMap
    var selectedTraceHostname by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedHistoryHostname by rememberSaveable { mutableStateOf<String?>(null) }
    val selectedHistoryNode = remember(nodes, selectedHistoryHostname) {
        selectedHistoryHostname?.let { target -> nodes.find { it.hostname.equals(target, ignoreCase = true) } }
    }
    var showTrafficMatrixSheet by rememberSaveable { mutableStateOf(false) }
    var showCustomDialog by rememberSaveable { mutableStateOf(false) }

    var sortMode by rememberSaveable { mutableStateOf("upload") } // "upload", "download", "ping", "name"
    var isSortMenuExpanded by remember { mutableStateOf(false) }

    val sortOptions = remember {
        listOf(
            "upload" to "Upload",
            "download" to "Download",
            "ping" to "Latency",
            "hops" to "Hops",
            "name" to "Name"
        )
    }
    val currentSortLabel = remember(sortMode) {
        sortOptions.find { it.first == sortMode }?.second ?: "Upload"
    }

    // The result maps are immutable snapshots from FleetViewModel, so they are keys here: a new map re-ranks
    val rankedNodes by remember(nodes, benchmarkVersion, sortMode, liveHopMap, liveSpeedResults, livePingMap) {
        derivedStateOf {
            when (sortMode) {
                "upload" -> nodes.sortedByDescending { liveSpeedResults[it.hostname]?.appToServerMbps ?: -1.0 }
                "download" -> nodes.sortedByDescending { liveSpeedResults[it.hostname]?.serverToAppMbps ?: -1.0 }
                "ping" -> nodes.sortedBy {
                    val ping = livePingMap[it.hostname] ?: it.networkSpeed.pingMs
                    if (ping > 0 && metricsViewModel.validatePingSanity(it, ping.toLong(), it.networkSpeed.lastMeasuredRoute)) ping else 99999
                }
                "hops" -> nodes.sortedBy {
                    val h = liveHopMap[it.hostname] ?: it.networkSpeed.hopCount
                    if (h > 0) h else 999
                }
                "name" -> nodes.sortedBy { it.hostname }
                else -> nodes
            }
        }
    }

    // Probes can take tens of seconds: patch the node as it is NOW, so a fleet refresh that finished meanwhile is not reverted
    val latestNodes by rememberUpdatedState(nodes)
    fun patchLatestNode(hostname: String, patch: (FleetNode) -> FleetNode) {
        val current = latestNodes.firstOrNull { it.hostname.equals(hostname, ignoreCase = true) } ?: return
        val updated = patch(current)
        if (updated != current) onNodeUpdated(updated)
    }

    fun probeAllNodesRtt() {
        metricsViewModel.probeAllNodesRtt(
            nodes = nodes,
            onClearError = { errorBoundary.clear() },
            onError = { errorBoundary.reportError(it) },
            onLivePingUpdated = onLivePingUpdated,
            onPatchNode = { host, patch -> patchLatestNode(host, patch) }
        )
    }

    fun traceSingleNode(node: FleetNode) {
        metricsViewModel.traceSingleNode(
            node = node,
            currentNodes = nodes,
            onClearError = { errorBoundary.clear() },
            onError = { errorBoundary.reportError(it) },
            onPatchNode = { host, patch -> patchLatestNode(host, patch) }
        )
    }

    fun traceAllNodes() {
        metricsViewModel.traceAllNodes(
            nodes = nodes,
            onClearError = { errorBoundary.clear() },
            onError = { errorBoundary.reportError(it) },
            onPatchNode = { host, patch -> patchLatestNode(host, patch) }
        )
    }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item(key = "error_banner") {
            ErrorBoundaryBanner(
                controller = errorBoundary,
                onRetry = { probeAllNodesRtt() }
            )
        }

        item(key = "header") {
            SectionHeader(
                title = "Speed & latency",
                subtitle = "Cached benchmark history · run a test or refresh on demand",
                action = {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        IconButton(onClick = onRefreshFleet) {
                            Icon(imageVector = Icons.Default.Refresh, contentDescription = "Refresh fleet telemetry")
                        }
                        FilledTonalButton(onClick = { probeAllNodesRtt() }, enabled = !isPingingAll && nodes.isNotEmpty()) {
                            Icon(imageVector = Icons.Default.NetworkCheck, contentDescription = null, modifier = Modifier.size(18.dp))
                            Text(text = if (isPingingAll) "Pinging…" else "Ping all", modifier = Modifier.padding(start = 6.dp))
                        }
                    }
                }
            )
        }

        item(key = "traffic_totals_btn") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilledTonalButton(
                    onClick = { traceAllNodes() },
                    enabled = !isTracingAll && nodes.isNotEmpty(),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                ) {
                    Icon(imageVector = Icons.AutoMirrored.Filled.AltRoute, contentDescription = null, modifier = Modifier.size(18.dp))
                    Text(
                        text = if (isTracingAll) "Tracing…" else "Traceroute all",
                        modifier = Modifier.padding(start = 6.dp),
                        maxLines = 1
                    )
                }
                OutlinedButton(
                    onClick = { showTrafficMatrixSheet = true },
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                ) {
                    Icon(imageVector = Icons.Default.Hub, contentDescription = null, modifier = Modifier.size(18.dp))
                    Text(text = "Traffic (RX / TX)", modifier = Modifier.padding(start = 6.dp), maxLines = 1)
                }
            }
        }

        item(key = "live_device_traffic") {
            LiveDeviceTrafficCard()
        }

        item(key = "benchmark_controls") {
            AppCard(
                modifier = Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(0.dp)
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    // Top row: 3 Speed Test Buttons (20 MB, 100 MB, Custom) & Sort Select Dropdown
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            modifier = Modifier.weight(1f),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Button(
                                onClick = {
                                    if (isBenchmarking) return@Button
                                    onRunBenchmark(20_000_000L, 20_000L, null)
                                },
                                enabled = !isBenchmarking && nodes.isNotEmpty(),
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = AppColors.primary,
                                    contentColor = AppColors.onStatus
                                ),
                                shape = RoundedCornerShape(10.dp),
                                contentPadding = PaddingValues(vertical = 8.dp, horizontal = 2.dp)
                            ) {
                                Icon(imageVector = Icons.Default.Speed, contentDescription = null, modifier = Modifier.size(13.dp))
                                Text("20 MB", fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 2.dp))
                            }

                            Button(
                                onClick = {
                                    if (isBenchmarking) return@Button
                                    onRunBenchmark(100_000_000L, 60_000L, null)
                                },
                                enabled = !isBenchmarking && nodes.isNotEmpty(),
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp),
                                colors = ButtonDefaults.filledTonalButtonColors(),
                                shape = RoundedCornerShape(10.dp),
                                contentPadding = PaddingValues(vertical = 8.dp, horizontal = 2.dp)
                            ) {
                                Icon(imageVector = Icons.Default.Speed, contentDescription = null, modifier = Modifier.size(13.dp))
                                Text("100 MB", fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 2.dp))
                            }

                            Button(
                                onClick = {
                                    if (isBenchmarking) return@Button
                                    showCustomDialog = true
                                },
                                enabled = !isBenchmarking && nodes.isNotEmpty(),
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp),
                                colors = ButtonDefaults.filledTonalButtonColors(),
                                shape = RoundedCornerShape(10.dp),
                                contentPadding = PaddingValues(vertical = 8.dp, horizontal = 2.dp)
                            ) {
                                Icon(imageVector = Icons.Default.Tune, contentDescription = null, modifier = Modifier.size(13.dp))
                                Text("Custom", fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 2.dp))
                            }
                        }

                        Spacer(modifier = Modifier.width(8.dp))

                        // Sort menu button
                        Box {
                            TextButton(
                                onClick = { isSortMenuExpanded = true },
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Text("Sort: $currentSortLabel")
                                Icon(imageVector = Icons.Default.ArrowDropDown, contentDescription = null)
                            }

                            DropdownMenu(
                                expanded = isSortMenuExpanded,
                                onDismissRequest = { isSortMenuExpanded = false }
                            ) {
                                sortOptions.forEach { (mode, label) ->
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                text = label,
                                                color = if (sortMode == mode) AppColors.primary else AppColors.textPrimary,
                                                fontWeight = if (sortMode == mode) FontWeight.Bold else FontWeight.Normal
                                            )
                                        },
                                        onClick = {
                                            sortMode = mode
                                            isSortMenuExpanded = false
                                        }
                                    )
                                }
                            }
                        }
                    }

                    if (isBenchmarking) {
                        ActiveBenchmarkProgressBanner(
                            testingHostName = testingHostName,
                            benchmarkPhase = benchmarkPhase,
                            liveSpeedMbps = liveSpeedMbps,
                            onCancelBenchmark = onCancelBenchmark
                        )
                    }
                }
            }
        }

        items(rankedNodes, key = { it.hostname }, contentType = { "speed" }) { node ->
            val rawCandidatePing = livePingMap[node.hostname] ?: node.networkSpeed.pingMs
            val measuredPing = if (
                rawCandidatePing > 0 &&
                metricsViewModel.validatePingSanity(node, rawCandidatePing.toLong(), node.networkSpeed.lastMeasuredRoute)
            ) {
                rawCandidatePing
            } else {
                -1
            }
            val pingTimedOut = measuredPing < 0 && livePingMap.containsKey(node.hostname)
            val nodeResult = liveSpeedResults[node.hostname]
            val appSpeed = nodeResult?.appToServerMbps
            val serverOut = nodeResult?.serverToAppMbps
            val isTestingThis = isBenchmarking && testingHostName == node.hostname
            val isTracingThis = node.hostname in tracingHosts
            val measuredHops = liveHopMap[node.hostname] ?: node.networkSpeed.hopCount
            val hasTraceDetails = liveTraceDetailsMap[node.hostname]?.first?.isNotEmpty() == true
            val pingLevel = when {
                measuredPing < 0 -> if (pingTimedOut) StatusLevel.CRITICAL else StatusLevel.UNKNOWN
                measuredPing < 120 -> StatusLevel.OK
                measuredPing < 300 -> StatusLevel.WARNING
                else -> StatusLevel.CRITICAL
            }

            // Speed metric card: Server Name, Latency (ms), Upload, Download, and Hops
            AppCard(
                onClick = { selectedHistoryHostname = node.hostname },
                onClickLabel = "Show ${node.hostname} speed history",
                contentPadding = PaddingValues(start = 16.dp, end = 4.dp, top = 10.dp, bottom = 12.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    StatusDot(level = node.healthLevel())
                    Spacer(modifier = Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = node.hostname,
                            style = MaterialTheme.typography.titleSmall.merge(AppTextStyles.mono),
                            color = AppColors.textPrimary,
                            maxLines = 1
                        )
                        Text(text = node.regionDisplayName, style = MaterialTheme.typography.bodySmall, color = AppColors.textSecondary)
                    }
                    StatusChip(
                        text = when {
                            measuredPing >= 0 -> "$measuredPing ms"
                            pingTimedOut -> "Timeout"
                            else -> "-- ms"
                        },
                        level = pingLevel
                    )
                    IconButton(
                        onClick = { traceSingleNode(node) },
                        enabled = !isTracingThis
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.AltRoute,
                            contentDescription = "Run traceroute to ${node.hostname}",
                            tint = if (isTracingThis) AppColors.textMuted else AppColors.accent
                        )
                    }
                    IconButton(
                        onClick = { onRunBenchmark(metricsViewModel.defaultBenchmarkBytes(), 30_000L, node) },
                        enabled = !isBenchmarking
                    ) {
                        Icon(imageVector = Icons.Default.Speed, contentDescription = "Run speed test on ${node.hostname}", tint = AppColors.primary)
                    }
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp, end = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    SpeedFigure(label = "Upload", mbps = appSpeed, icon = Icons.Default.ArrowUpward, tint = AppColors.primary, modifier = Modifier.weight(1f))
                    SpeedFigure(label = "Download", mbps = serverOut, icon = Icons.Default.ArrowDownward, tint = AppColors.accent, modifier = Modifier.weight(1f))
                    HopsFigure(
                        hops = measuredHops,
                        isTracing = isTracingThis,
                        clickable = hasTraceDetails,
                        onClick = { selectedTraceHostname = node.hostname },
                        modifier = Modifier.weight(0.85f)
                    )
                }
                if (isTestingThis || isTracingThis) {
                    LinearProgressIndicator(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 10.dp, end = 12.dp),
                        strokeCap = StrokeCap.Round
                    )
                }
                nodeResult?.errors?.forEach { message ->
                    Text(
                        text = message,
                        style = MaterialTheme.typography.bodySmall,
                        color = AppColors.danger,
                        modifier = Modifier.padding(top = 6.dp, end = 12.dp)
                    )
                }
            }
        }
    }

    if (selectedHistoryNode != null) {
        // Read off the UI thread (encrypted prefs + JSON decode)
        val history by androidx.compose.runtime.produceState(
            initialValue = emptyList<com.opsdeck.app.model.BenchmarkRecord>(),
            selectedHistoryNode.hostname, benchmarkVersion
        ) {
            value = kotlinx.coroutines.withContext(Dispatchers.IO) {
                metricsViewModel.getBenchmarkHistory(selectedHistoryNode.hostname)
            }
        }
        BenchmarkHistorySheet(
            node = selectedHistoryNode,
            history = history,
            onDismiss = { selectedHistoryHostname = null }
        )
    }

    if (showTrafficMatrixSheet) {
        TrafficMatrixSheet(
            nodes = nodes,
            onDismiss = { showTrafficMatrixSheet = false }
        )
    }

    if (showCustomDialog) {
        CustomBenchmarkDialog(
            onDismiss = { showCustomDialog = false },
            onRunCustomBenchmark = { targetBytes, timeoutMs ->
                onRunBenchmark(targetBytes, timeoutMs, null)
            }
        )
    }

    selectedTraceHostname?.let { host ->
        val tracePair = liveTraceDetailsMap[host]
        if (tracePair != null) {
            TracerouteDetailsDialog(
                hostname = host,
                hops = tracePair.first,
                notice = tracePair.second,
                onDismiss = { selectedTraceHostname = null }
            )
        }
    }
}
