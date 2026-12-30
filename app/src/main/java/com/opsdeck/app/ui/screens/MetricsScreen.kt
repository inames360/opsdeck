package com.opsdeck.app.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.Speed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.model.NodeBenchmarkResult
import com.opsdeck.app.ui.components.BenchmarkHistorySheet
import com.opsdeck.app.ui.components.EmptyState
import com.opsdeck.app.ui.components.ErrorBoundaryBanner
import com.opsdeck.app.ui.components.NavRow
import com.opsdeck.app.ui.components.SectionTitle
import com.opsdeck.app.ui.components.SettingsGroup
import com.opsdeck.app.ui.components.TrafficMatrixSheet
import com.opsdeck.app.ui.components.rememberErrorBoundary
import kotlinx.coroutines.Dispatchers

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
    val sortOptions = remember {
        listOf("upload" to "Upload", "download" to "Download", "ping" to "Latency", "hops" to "Hops", "name" to "Name")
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

    // Above the list, so a failure is seen wherever the list is scrolled to
    Column(modifier = modifier.fillMaxSize()) {
        ErrorBoundaryBanner(controller = errorBoundary, modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp), onRetry = { probeAllNodesRtt() })
        LazyColumn(
            modifier = Modifier.fillMaxWidth().weight(1f),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            if (nodes.isEmpty()) {
                item(key = "empty_state") {
                    EmptyState(
                        icon = Icons.Default.Speed,
                        title = "No nodes yet",
                        message = "Add a node on the Nodes tab to measure how fast this phone reaches it."
                    )
                }
            } else {
                item(key = "speed_test") {
                    SpeedTestCard(
                        isBenchmarking = isBenchmarking,
                        isPingingAll = isPingingAll,
                        isTracingAll = isTracingAll,
                        onTest = { bytes, timeoutMs -> onRunBenchmark(bytes, timeoutMs, null) },
                        onCustomTest = { showCustomDialog = true },
                        onCheckLatency = ::probeAllNodesRtt,
                        onTraceAll = ::traceAllNodes
                    ) {
                        ActiveBenchmarkProgressBanner(
                            testingHostName = testingHostName,
                            benchmarkPhase = benchmarkPhase,
                            liveSpeedMbps = liveSpeedMbps,
                            onCancelBenchmark = onCancelBenchmark
                        )
                    }
                }
                item(key = "nodes_heading") {
                    SectionTitle("Nodes") { SortByMenu(options = sortOptions, selected = sortMode, onSelect = { sortMode = it }) }
                }
            }

            items(rankedNodes, key = { "node_${it.hostname}" }, contentType = { "speed" }) { node ->
                val rawPing = livePingMap[node.hostname] ?: node.networkSpeed.pingMs
                val isSane = rawPing > 0 && metricsViewModel.validatePingSanity(node, rawPing.toLong(), node.networkSpeed.lastMeasuredRoute)
                NodeSpeedCard(
                    node = node,
                    pingMs = if (isSane) rawPing else -1,
                    noAnswer = !isSane && livePingMap.containsKey(node.hostname),
                    result = liveSpeedResults[node.hostname],
                    hops = liveHopMap[node.hostname] ?: node.networkSpeed.hopCount,
                    hasRoute = liveTraceDetailsMap[node.hostname]?.first?.isNotEmpty() == true,
                    isTesting = isBenchmarking && testingHostName == node.hostname,
                    isTracing = node.hostname in tracingHosts,
                    canTest = !isBenchmarking,
                    onTest = { onRunBenchmark(metricsViewModel.defaultBenchmarkBytes(), 30_000L, node) },
                    onTrace = { traceSingleNode(node) },
                    onShowRoute = { selectedTraceHostname = node.hostname },
                    onShowHistory = { selectedHistoryHostname = node.hostname }
                )
            }

            item(key = "traffic") {
                SettingsGroup(title = "Traffic") {
                    NavRow(
                        title = "Traffic of your nodes",
                        hint = "How much each node received and sent",
                        icon = Icons.Default.Hub,
                        onClick = { showTrafficMatrixSheet = true }
                    )
                }
            }
            item(key = "live_device_traffic") {
                LiveDeviceTrafficCard()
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
