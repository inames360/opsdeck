package com.opsdeck.app.ui.screens

import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Check
import com.opsdeck.app.ui.components.MoreMenuItem
import com.opsdeck.app.ui.components.MoreMenu
import android.net.TrafficStats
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Hub
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.automirrored.filled.AltRoute
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Tune
import com.opsdeck.app.ui.components.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import com.opsdeck.app.ui.components.ChartSeries
import com.opsdeck.app.ui.components.SectionHeader
import com.opsdeck.app.ui.components.StatusDot
import com.opsdeck.app.ui.components.TimeSeriesChart
import com.opsdeck.app.ui.components.TracerouteHop
import com.opsdeck.app.ui.components.routeSummary
import com.opsdeck.app.ui.components.healthLevel
import com.opsdeck.app.ui.theme.AppColors
import com.opsdeck.app.ui.theme.AppTextStyles
import java.util.Locale
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

/**
 * Isolated 1Hz OS TrafficStats sampler card so 1-second traffic ticks only recompose this chart,
 * completely preventing 1Hz recomposition of the 10-node benchmark list in [MetricsScreen].
 * Also pauses sampling immediately when the app goes to background (`Lifecycle.State.STARTED`).
 */
@Composable
internal fun LiveDeviceTrafficCard() {
    val lifecycleOwner = LocalLifecycleOwner.current
    val rxHistory = remember { mutableStateListOf<Float>() }
    val txHistory = remember { mutableStateListOf<Float>() }

    LaunchedEffect(lifecycleOwner) {
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            var prevRx = TrafficStats.getTotalRxBytes()
            var prevTx = TrafficStats.getTotalTxBytes()
            var prevTime = System.nanoTime()

            while (isActive) {
                delay(1000L)
                val nowRx = TrafficStats.getTotalRxBytes()
                val nowTx = TrafficStats.getTotalTxBytes()
                val nowTime = System.nanoTime()
                val dtSec = ((nowTime - prevTime).coerceAtLeast(1_000_000L)) / 1_000_000_000.0

                if (prevRx != TrafficStats.UNSUPPORTED.toLong() && nowRx >= prevRx) {
                    val rxMbps = (((nowRx - prevRx) * 8.0) / 1_000_000.0) / dtSec
                    val txMbps = (((nowTx - prevTx) * 8.0) / 1_000_000.0) / dtSec
                    if (rxHistory.size >= 30) rxHistory.removeAt(0)
                    if (txHistory.size >= 30) txHistory.removeAt(0)
                    rxHistory.add(rxMbps.toFloat())
                    txHistory.add(txMbps.toFloat())
                }
                prevRx = nowRx
                prevTx = nowTx
                prevTime = nowTime
            }
        }
    }

    val primary = AppColors.primary
    val accent = AppColors.accent
    val rxPoints = rxHistory.toList()
    val txPoints = txHistory.toList()

    AppCard {
        SectionHeader(title = "This phone's traffic", subtitle = "Live, sampled every second")
        Spacer(modifier = Modifier.height(12.dp))
        TimeSeriesChart(
            series = listOf(
                ChartSeries("Download", rxPoints, accent, rxPoints.lastOrNull()?.let { String.format(Locale.US, "%.1f Mbps", it) }),
                ChartSeries("Upload", txPoints, primary, txPoints.lastOrNull()?.let { String.format(Locale.US, "%.1f Mbps", it) })
            ),
            description = "This phone's download and upload throughput over the last 30 seconds",
            height = 96.dp,
            emptyMessage = "Measuring…"
        )
    }
}

/**
 * Isolated progress banner that reads [liveSpeedMbps] in its own composable scope so 500ms benchmark progress
 * ticks never recompose the parent [MetricsScreen] list.
 */
@Composable
internal fun ActiveBenchmarkProgressBanner(
    testingHostName: String,
    benchmarkPhase: String,
    liveSpeedMbps: () -> Float,
    onCancelBenchmark: (() -> Unit)? = null
) {
    val speed = liveSpeedMbps()
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Testing $testingHostName",
                style = MaterialTheme.typography.bodySmall,
                color = AppColors.primary,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = if (speed > 0f) {
                    "$benchmarkPhase • ${String.format(Locale.US, "%.1f", speed)} Mbps"
                } else {
                    benchmarkPhase
                },
                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold),
                color = AppColors.success
            )
            if (onCancelBenchmark != null) {
                Spacer(modifier = Modifier.width(8.dp))
                TextButton(onClick = onCancelBenchmark) {
                    Text("Stop", color = AppColors.danger, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
        LinearProgressIndicator(
            modifier = Modifier.fillMaxWidth(),
            color = AppColors.primary,
            trackColor = AppColors.surfaceVariant,
            strokeCap = StrokeCap.Round
        )
    }
}

internal const val MAX_CUSTOM_BENCHMARK_MB = com.opsdeck.app.model.BenchmarkProtocol.MAX_CUSTOM_BYTES / 1_000_000L
internal const val MAX_CUSTOM_BENCHMARK_SECONDS = 600L

@Composable
fun CustomBenchmarkDialog(
    onDismiss: () -> Unit,
    onRunCustomBenchmark: (Long, Long) -> Unit
) {
    val context = LocalContext.current
    val isMetered = remember(context) {
        val cm = context.getSystemService(android.content.Context.CONNECTIVITY_SERVICE) as? android.net.ConnectivityManager
        runCatching { cm?.isActiveNetworkMetered == true }.getOrDefault(false)
    }
    var mbText by rememberSaveable { mutableStateOf("20") }
    var secondsText by rememberSaveable { mutableStateOf("30") }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = AppColors.surface,
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(imageVector = Icons.Default.Tune, contentDescription = null, tint = AppColors.primary)
                Text("Custom test", color = AppColors.textPrimary, fontWeight = FontWeight.Bold, fontSize = 16.sp)
            }
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = "The amount is sent once in each direction. Up to $MAX_CUSTOM_BENCHMARK_MB MB per node and $MAX_CUSTOM_BENCHMARK_SECONDS seconds.",
                    style = MaterialTheme.typography.bodySmall,
                    color = AppColors.textSecondary
                )
                if (isMetered) {
                    Text(
                        text = "You are on mobile data. The test counts against your plan, once per node.",
                        style = MaterialTheme.typography.bodySmall,
                        color = AppColors.warning
                    )
                }

                OutlinedTextField(
                    value = mbText,
                    onValueChange = { mbText = it.filter { c -> c.isDigit() } },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Data per node and direction (MB)", color = AppColors.textMuted) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    shape = RoundedCornerShape(10.dp)
                )

                OutlinedTextField(
                    value = secondsText,
                    onValueChange = { secondsText = it.filter { c -> c.isDigit() } },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Time limit (seconds)", color = AppColors.textMuted) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    shape = RoundedCornerShape(10.dp)
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val mb = mbText.toLongOrNull()?.coerceIn(1L, MAX_CUSTOM_BENCHMARK_MB) ?: 10L
                    val sec = secondsText.toLongOrNull()?.coerceIn(1L, MAX_CUSTOM_BENCHMARK_SECONDS) ?: 30L
                    val targetBytes = mb * 1_000_000L
                    val timeoutMs = sec * 1_000L
                    onRunCustomBenchmark(targetBytes, timeoutMs)
                    onDismiss()
                },
                colors = ButtonDefaults.buttonColors(containerColor = AppColors.primary, contentColor = AppColors.onStatus),
                shape = RoundedCornerShape(8.dp)
            ) {
                Text("Test", fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            OutlinedButton(
                onClick = onDismiss,
                shape = RoundedCornerShape(8.dp),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = AppColors.textMuted)
            ) {
                Text("Cancel")
            }
        }
    )
}

/** The one place to start tests: two buttons for every day, the rest behind the menu. */
@Composable
internal fun SpeedTestCard(
    isBenchmarking: Boolean,
    isPingingAll: Boolean,
    isTracingAll: Boolean,
    onTest: (bytes: Long, timeoutMs: Long) -> Unit,
    onCustomTest: () -> Unit,
    onCheckLatency: () -> Unit,
    onTraceAll: () -> Unit,
    progress: @Composable () -> Unit
) {
    AppCard(modifier = Modifier.fillMaxWidth(), contentPadding = PaddingValues(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text("Speed to your nodes", style = MaterialTheme.typography.titleMedium, color = AppColors.textPrimary)
                Text(
                    text = if (isTracingAll) "Tracing the routes…" else "Testing all uses up to 40 MB per node. A single node on Wi-Fi uses up to 200 MB.",
                    style = MaterialTheme.typography.bodySmall,
                    color = AppColors.textSecondary
                )
            }
            MoreMenu(label = "More tests") { close ->
                MoreMenuItem("Large test, up to 200 MB per node", Icons.Default.Speed, enabled = !isBenchmarking, onClick = { close(); onTest(100_000_000L, 60_000L) })
                MoreMenuItem("Custom test…", Icons.Default.Tune, enabled = !isBenchmarking, onClick = { close(); onCustomTest() })
                MoreMenuItem("Trace the route to all nodes", Icons.AutoMirrored.Filled.AltRoute, enabled = !isTracingAll, onClick = { close(); onTraceAll() })
            }
        }
        Spacer(Modifier.height(10.dp))
        Column(modifier = Modifier.padding(end = 12.dp)) {
            if (isBenchmarking) {
                progress()
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { onTest(20_000_000L, 20_000L) }, modifier = Modifier.weight(1f).heightIn(min = 48.dp)) {
                        Text("Test speed", maxLines = 1)
                    }
                    FilledTonalButton(onClick = onCheckLatency, enabled = !isPingingAll, modifier = Modifier.weight(1f).heightIn(min = 48.dp)) {
                        Text(if (isPingingAll) "Checking…" else "Latency", maxLines = 1)
                    }
                }
            }
        }
    }
}

@Composable
internal fun SortByMenu(options: List<Pair<String, String>>, selected: String, onSelect: (String) -> Unit) {
    var isOpen by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { isOpen = true }) {
            Text("Sort: ${options.firstOrNull { it.first == selected }?.second.orEmpty()}")
            Icon(Icons.Default.ArrowDropDown, contentDescription = null)
        }
        DropdownMenu(expanded = isOpen, onDismissRequest = { isOpen = false }) {
            options.forEach { (mode, label) ->
                DropdownMenuItem(
                    text = { Text(label) },
                    onClick = {
                        onSelect(mode)
                        isOpen = false
                    },
                    trailingIcon = if (mode == selected) {
                        { Icon(Icons.Default.Check, contentDescription = "Selected") }
                    } else null
                )
            }
        }
    }
}

/** One node: latency and hops under the name, the last speed test on the right. Tapping opens the history. */
@Composable
internal fun NodeSpeedCard(
    node: FleetNode,
    pingMs: Int,
    noAnswer: Boolean,
    result: NodeBenchmarkResult?,
    hops: Int,
    hasRoute: Boolean,
    isTesting: Boolean,
    isTracing: Boolean,
    canTest: Boolean,
    onTest: () -> Unit,
    onTrace: () -> Unit,
    onShowRoute: () -> Unit,
    onShowHistory: () -> Unit
) {
    val upload = result?.appToServerMbps
    val download = result?.serverToAppMbps
    AppCard(
        onClick = onShowHistory,
        onClickLabel = "Show ${node.hostname} speed history",
        contentPadding = PaddingValues(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 8.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            StatusDot(level = node.healthLevel())
            Column(modifier = Modifier.weight(1f).padding(horizontal = 12.dp)) {
                Text(node.hostname, style = MaterialTheme.typography.titleSmall, color = AppColors.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    text = listOfNotNull(
                        when {
                            pingMs >= 0 -> "$pingMs ms"
                            noAnswer -> "No answer"
                            else -> null
                        },
                        when {
                            isTracing -> "tracing…"
                            hops == 1 -> "1 hop"
                            hops > 1 -> "$hops hops"
                            hasRoute -> "hops unknown"
                            else -> null
                        },
                        node.regionDisplayName
                    ).joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    color = when {
                        noAnswer || pingMs >= 300 -> AppColors.danger
                        pingMs >= 120 -> AppColors.warning
                        else -> AppColors.textSecondary
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (upload == null && download == null) {
                Text(if (isTesting) "Testing…" else "Not tested", style = MaterialTheme.typography.bodySmall, color = AppColors.textMuted)
            } else {
                Column(horizontalAlignment = Alignment.End) {
                    SpeedLine("Upload", upload, Icons.Default.ArrowUpward, AppColors.primary)
                    SpeedLine("Download", download, Icons.Default.ArrowDownward, AppColors.accent)
                }
            }
            MoreMenu(label = "More for ${node.hostname}") { close ->
                MoreMenuItem("Test speed", Icons.Default.Speed, enabled = canTest, onClick = { close(); onTest() })
                MoreMenuItem("Trace the route", Icons.AutoMirrored.Filled.AltRoute, enabled = !isTracing, onClick = { close(); onTrace() })
                if (hasRoute) MoreMenuItem("Show the route", Icons.Default.Hub, onClick = { close(); onShowRoute() })
                MoreMenuItem("Speed history", Icons.Default.History, onClick = { close(); onShowHistory() })
            }
        }
        if (isTesting || isTracing) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth().padding(top = 8.dp, end = 12.dp), strokeCap = StrokeCap.Round)
        }
        result?.errors?.forEach { message ->
            Text(message, style = MaterialTheme.typography.bodySmall, color = AppColors.danger, modifier = Modifier.padding(top = 6.dp, end = 12.dp))
        }
    }
}

@Composable
private fun SpeedLine(label: String, mbps: Double?, icon: ImageVector, tint: Color) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Icon(icon, contentDescription = label, tint = tint, modifier = Modifier.size(14.dp))
        Text(
            text = mbps?.let { String.format(Locale.US, "%.1f Mbps", it) } ?: "--",
            style = MaterialTheme.typography.bodySmall,
            color = AppColors.textPrimary
        )
    }
}

@Composable
internal fun TracerouteDetailsDialog(
    hostname: String,
    hops: List<TracerouteHop>,
    notice: String?,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = AppColors.surface,
        title = {
            Text(
                text = "Route: " + routeSummary(hops, hostname),
                style = MaterialTheme.typography.titleMedium,
                color = AppColors.textPrimary
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (!notice.isNullOrBlank()) {
                    Text(
                        text = notice,
                        style = MaterialTheme.typography.bodySmall,
                        color = AppColors.warning
                    )
                }
                hops.forEach { hop ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = if (hop.hopNumber > 0) "${hop.hopNumber}. ${hop.hostname}" else hop.hostname,
                                style = AppTextStyles.mono,
                                color = if (hop.isTarget) AppColors.success else AppColors.textPrimary,
                                maxLines = 1
                            )
                            if (hop.ip != hop.hostname) {
                                Text(
                                    text = hop.ip,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = AppColors.textMuted
                                )
                            }
                        }
                        Text(
                            text = if (hop.rttMs > 0) "${hop.rttMs} ms" else "--",
                            style = AppTextStyles.mono,
                            color = AppColors.textSecondary
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Close")
            }
        }
    )
}
