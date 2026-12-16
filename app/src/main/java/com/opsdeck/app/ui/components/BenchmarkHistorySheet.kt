package com.opsdeck.app.ui.components

import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.opsdeck.app.model.BenchmarkRecord
import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.ui.theme.AppColors
import com.opsdeck.app.ui.theme.AppTextStyles
import com.opsdeck.app.ui.theme.Spacing
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun BenchmarkHistorySheet(
    node: FleetNode,
    history: List<BenchmarkRecord>,
    onDismiss: () -> Unit
) {
    val scrollState = rememberScrollState()
    val dateFormat = remember { SimpleDateFormat("MMM d, HH:mm", Locale.US) }

    AppBottomSheet(onDismiss = onDismiss) {
        SheetHeader(
            title = "Speed test history",
            subtitle = node.hostname,
            icon = Icons.Default.History,
            onClose = onDismiss
        )

        if (history.isEmpty()) {
            EmptyState(
                icon = Icons.Default.Speed,
                title = "No speed tests yet",
                message = "Run a speed test from Tools → Speed & ping to start a history."
            )
            Spacer(Modifier.height(Spacing.md))
        } else {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(scrollState)
                    .padding(horizontal = Spacing.lg),
                verticalArrangement = Arrangement.spacedBy(Spacing.md)
            ) {
                SpeedSummaryCard(history = history, dateFormat = dateFormat)
                SpeedTrendCard(history = history, hostname = node.hostname)
                SpeedRecordsCard(history = history, dateFormat = dateFormat)
                Spacer(Modifier.height(Spacing.xl))
            }
        }
    }
}

/** Latest upload / download as big figures, with the history averages as captions. */
@Composable
private fun SpeedSummaryCard(history: List<BenchmarkRecord>, dateFormat: SimpleDateFormat) {
    val latest = history.first()
    val avgUpload = history.map { it.appToServerMbps }.filter { it > 0 }.takeIf { it.isNotEmpty() }?.average()
    val avgDownload = history.map { it.serverToAppMbps }.filter { it > 0 }.takeIf { it.isNotEmpty() }?.average()
    AppCard(modifier = Modifier.fillMaxWidth()) {
        SectionHeader(
            title = "Latest result",
            subtitle = "${dateFormat.format(Date(latest.timestamp))} · ${latest.city}"
        )
        Spacer(Modifier.height(Spacing.md))
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.md)) {
            SpeedFigure(
                label = "Upload",
                value = formatSpeedMbps(latest.appToServerMbps),
                caption = "Average ${avgUpload?.let { "${formatSpeedMbps(it)} Mbps" } ?: "--"}",
                icon = Icons.Default.ArrowUpward,
                tint = AppColors.primary,
                modifier = Modifier.weight(1f)
            )
            SpeedFigure(
                label = "Download",
                value = formatSpeedMbps(latest.serverToAppMbps),
                caption = "Average ${avgDownload?.let { "${formatSpeedMbps(it)} Mbps" } ?: "--"}",
                icon = Icons.Default.ArrowDownward,
                tint = AppColors.accent,
                modifier = Modifier.weight(1f)
            )
        }
    }
}

/** MetricTile-style figure (label row, large value + unit, caption) without the tile's status dot. */
@Composable
private fun SpeedFigure(
    label: String,
    value: String,
    caption: String,
    icon: ImageVector,
    tint: Color,
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier.semantics(mergeDescendants = true) {}) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(imageVector = icon, contentDescription = null, tint = tint, modifier = Modifier.size(18.dp))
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
        Row(verticalAlignment = Alignment.Bottom) {
            Text(text = value, style = AppTextStyles.metricLarge, color = AppColors.textPrimary, maxLines = 1)
            if (value != "--") {
                Text(
                    text = " Mbps",
                    style = MaterialTheme.typography.labelMedium,
                    color = AppColors.textSecondary,
                    modifier = Modifier.padding(bottom = 4.dp)
                )
            }
        }
        Spacer(Modifier.height(Spacing.xs))
        Text(
            text = caption,
            style = MaterialTheme.typography.bodySmall,
            color = AppColors.textMuted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun SpeedTrendCard(history: List<BenchmarkRecord>, hostname: String) {
    // History is stored newest-first; the chart reads oldest (left) to newest (right)
    val chronological = remember(history) { history.reversed() }
    AppCard(modifier = Modifier.fillMaxWidth()) {
        SectionHeader(
            title = "Trend",
            subtitle = "Mbps over the last ${history.size} ${if (history.size == 1) "test" else "tests"}"
        )
        Spacer(Modifier.height(Spacing.md))
        TimeSeriesChart(
            series = listOf(
                ChartSeries(label = "Upload", points = chronological.map { it.appToServerMbps.toSpeedChartPoint() }, color = AppColors.primary),
                ChartSeries(label = "Download", points = chronological.map { it.serverToAppMbps.toSpeedChartPoint() }, color = AppColors.accent)
            ),
            description = "Upload and download speed for $hostname over the last ${history.size} speed tests",
            emptyMessage = "Run another speed test to see a trend"
        )
    }
}

@Composable
private fun SpeedRecordsCard(history: List<BenchmarkRecord>, dateFormat: SimpleDateFormat) {
    AppCard(modifier = Modifier.fillMaxWidth(), contentPadding = PaddingValues(vertical = Spacing.sm)) {
        SectionHeader(
            title = "All tests",
            subtitle = "Newest first",
            modifier = Modifier.padding(horizontal = Spacing.lg, vertical = Spacing.xs)
        )
        history.forEachIndexed { index, record ->
            SpeedTestRow(
                record = record,
                date = dateFormat.format(Date(record.timestamp)),
                showDivider = index < history.lastIndex
            )
        }
    }
}

@Composable
private fun SpeedTestRow(record: BenchmarkRecord, date: String, showDivider: Boolean) {
    val upload = formatSpeedMbps(record.appToServerMbps)
    val download = formatSpeedMbps(record.serverToAppMbps)
    val ping = if (record.pingMs > 0) "${record.pingMs} ms" else "--"
    // Arrow glyphs pick up the chart's series colours; read the theme colours here, outside the string builder
    val uploadColor = AppColors.primary
    val downloadColor = AppColors.accent
    val spoken = "$date, ${record.city}. " +
        "Upload ${if (upload == "--") "not measured" else "$upload Mbps"}, " +
        "download ${if (download == "--") "not measured" else "$download Mbps"}, " +
        "ping ${if (record.pingMs > 0) ping else "not measured"}"
    Column {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .clearAndSetSemantics { contentDescription = spoken }
                .padding(horizontal = Spacing.lg, vertical = Spacing.sm),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = date,
                    style = MaterialTheme.typography.bodyMedium,
                    color = AppColors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = record.city,
                    style = MaterialTheme.typography.bodySmall,
                    color = AppColors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(Modifier.width(Spacing.md))
            Column(horizontalAlignment = Alignment.End) {
                Text(
                    text = buildAnnotatedString {
                        withStyle(SpanStyle(color = uploadColor)) { append("↑ ") }
                        append(upload)
                        append("  ")
                        withStyle(SpanStyle(color = downloadColor)) { append("↓ ") }
                        append(download)
                        append(" Mbps")
                    },
                    style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
                    color = AppColors.textPrimary,
                    maxLines = 1
                )
                Text(text = "Ping $ping", style = MaterialTheme.typography.bodySmall, color = AppColors.textSecondary)
            }
        }
        if (showDivider) {
            HorizontalDivider(
                modifier = Modifier.padding(horizontal = Spacing.lg),
                color = AppColors.outline.copy(alpha = 0.6f)
            )
        }
    }
}

/** One decimal Mbps; a direction that failed is saved as 0 and shown as "--". */
private fun formatSpeedMbps(mbps: Double): String = if (mbps > 0) String.format(Locale.US, "%.1f", mbps) else "--"

/** Failed directions are saved as 0 Mbps; chart them as gaps rather than drops to zero. */
private fun Double.toSpeedChartPoint(): Float = if (this > 0) toFloat() else -1f
