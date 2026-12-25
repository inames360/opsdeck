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
                text = "Testing: $testingHostName",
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
                Text("Custom Speed Test", color = AppColors.textPrimary, fontWeight = FontWeight.Bold, fontSize = 16.sp)
            }
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = "Configure custom payload size in Megabytes (1–$MAX_CUSTOM_BENCHMARK_MB MB) and duration limit in seconds (1–$MAX_CUSTOM_BENCHMARK_SECONDS s).",
                    style = MaterialTheme.typography.bodySmall,
                    color = AppColors.textSecondary
                )
                if (isMetered) {
                    Text(
                        text = "Metered connection detected: large payloads count against your mobile data plan per server.",
                        style = MaterialTheme.typography.bodySmall,
                        color = AppColors.warning
                    )
                }

                OutlinedTextField(
                    value = mbText,
                    onValueChange = { mbText = it.filter { c -> c.isDigit() } },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Payload Size (MB)", color = AppColors.textMuted) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    shape = RoundedCornerShape(10.dp)
                )

                OutlinedTextField(
                    value = secondsText,
                    onValueChange = { secondsText = it.filter { c -> c.isDigit() } },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Duration / Timeout (Seconds)", color = AppColors.textMuted) },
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
                Text("Run Test", fontWeight = FontWeight.Bold)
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

@Composable
internal fun SpeedFigure(label: String, mbps: Double?, icon: ImageVector, tint: Color, modifier: Modifier = Modifier) {
    Row(modifier = modifier, verticalAlignment = Alignment.CenterVertically) {
        Icon(imageVector = icon, contentDescription = null, tint = tint, modifier = Modifier.size(18.dp))
        Spacer(modifier = Modifier.width(6.dp))
        Column {
            Text(text = label, style = MaterialTheme.typography.labelSmall, color = AppColors.textMuted)
            Text(
                text = mbps?.let { String.format(Locale.US, "%.1f Mbps", it) } ?: "-- Mbps",
                style = AppTextStyles.metricMedium,
                color = AppColors.textPrimary
            )
        }
    }
}

@Composable
internal fun HopsFigure(
    hops: Int,
    isTracing: Boolean,
    clickable: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier.let { if (clickable) it.clickable(onClick = onClick) else it },
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = Icons.AutoMirrored.Filled.AltRoute,
            contentDescription = null,
            tint = if (hops > 0) AppColors.success else AppColors.textMuted,
            modifier = Modifier.size(18.dp)
        )
        Spacer(modifier = Modifier.width(6.dp))
        Column {
            Text(text = "Hops", style = MaterialTheme.typography.labelSmall, color = AppColors.textMuted)
            Text(
                text = when {
                    isTracing -> "Tracing…"
                    hops > 0 -> "$hops"
                    else -> "--"
                },
                style = AppTextStyles.metricMedium,
                color = if (clickable) AppColors.primary else AppColors.textPrimary
            )
        }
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
                text = "Traceroute · $hostname (${hops.size} ${if (hops.size == 1) "hop" else "hops"})",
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
                                text = "${hop.hopNumber}. ${hop.hostname}",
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
