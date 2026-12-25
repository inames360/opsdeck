package com.opsdeck.app.ui.vpn

import com.opsdeck.app.R
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Timeline
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.opsdeck.app.ui.components.AppCard
import com.opsdeck.app.ui.components.ConfirmActionDialog
import com.opsdeck.app.ui.components.StatusChip
import com.opsdeck.app.ui.components.StatusLevel
import com.opsdeck.app.ui.theme.AppColors
import com.opsdeck.app.ui.theme.AppTextStyles
import com.opsdeck.app.vpn.VpnLatencyHistoryStore
import com.opsdeck.app.vpn.VpnProfile

/**
 * Compact per-server real-ms latency sparkline & uptime reliability card on the VPN Connect tab.
 */
@Composable
fun VpnLatencyHistoryCard(profiles: List<VpnProfile>) {
    val context = LocalContext.current
    val historyMap by VpnLatencyHistoryStore.history.collectAsStateWithLifecycle()
    var confirmClear by remember { mutableStateOf(false) }

    val rankedRows = remember(profiles, historyMap) {
        profiles.mapNotNull { profile ->
            val stats = VpnLatencyHistoryStore.computeStats(historyMap[profile.id].orEmpty())
                ?: return@mapNotNull null
            profile to stats
        }.sortedWith(
            compareByDescending<Pair<VpnProfile, com.opsdeck.app.vpn.VpnServerReliabilityStats>> { it.second.uptimePercent }
                .thenBy { if (it.second.avgMs > 0L) it.second.avgMs else Long.MAX_VALUE }
        )
    }

    if (confirmClear) {
        ConfirmActionDialog(
            title = stringResource(R.string.vpn_history_clear_title),
            message = stringResource(R.string.vpn_history_clear_body),
            confirmLabel = stringResource(R.string.vpn_clear),
            onConfirm = { VpnLatencyHistoryStore.clear(context) },
            onDismiss = { confirmClear = false }
        )
    }

    AppCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.weight(1f)
            ) {
                Icon(
                    Icons.Default.Timeline,
                    contentDescription = null,
                    tint = AppColors.primary,
                    modifier = Modifier.size(18.dp)
                )
                Column {
                    Text(
                        text = stringResource(R.string.vpn_history_title),
                        style = MaterialTheme.typography.titleMedium,
                        color = AppColors.textPrimary
                    )
                    Text(
                        text = if (rankedRows.isEmpty()) stringResource(R.string.vpn_history_empty) else stringResource(R.string.vpn_history_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = AppColors.textSecondary
                    )
                }
            }
            if (rankedRows.isNotEmpty()) {
                TextButton(
                    onClick = { confirmClear = true },
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                ) {
                    Icon(Icons.Default.DeleteSweep, contentDescription = null, tint = AppColors.textMuted, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(3.dp))
                    Text(stringResource(R.string.vpn_clear), fontSize = 12.sp, color = AppColors.textMuted)
                }
            }
        }

        if (rankedRows.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            rankedRows.forEachIndexed { idx, (profile, stats) ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = profile.name,
                            style = MaterialTheme.typography.bodyMedium,
                            color = AppColors.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        val metricsText = if (stats.avgMs > 0L) {
                            stringResource(R.string.vpn_history_row, stats.avgMs, stats.bestMs, stats.sampleCount)
                        } else {
                            stringResource(R.string.vpn_history_offline, stats.sampleCount)
                        }
                        Text(
                            text = metricsText,
                            style = AppTextStyles.mono,
                            fontSize = 12.sp,
                            color = AppColors.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    MiniLatencySparkline(delaysMs = stats.recentDelaysMs)
                    StatusChip(
                        text = "${stats.uptimePercent}%",
                        level = when {
                            stats.uptimePercent >= 90 -> StatusLevel.OK
                            stats.uptimePercent >= 60 -> StatusLevel.WARNING
                            else -> StatusLevel.CRITICAL
                        }
                    )
                }
                if (idx < rankedRows.lastIndex) {
                    Spacer(Modifier.height(6.dp))
                    HorizontalDivider(color = AppColors.outline.copy(alpha = 0.45f))
                    Spacer(Modifier.height(6.dp))
                }
            }
        }
    }
}

internal fun sliceRecentLatencySamples(delaysMs: List<Long>, maxSlots: Int = 12): List<Long> =
    delaysMs.takeLast(maxSlots.coerceAtLeast(1))

@Composable
private fun MiniLatencySparkline(delaysMs: List<Long>) {
    val okColor = AppColors.success
    val warnColor = AppColors.warning
    val errColor = AppColors.danger
    val visible = remember(delaysMs) { sliceRecentLatencySamples(delaysMs, 12) }
    val maxDelay = remember(visible) {
        visible.filter { it > 0L }.maxOrNull()?.coerceAtLeast(250L) ?: 250L
    }
    Canvas(
        modifier = Modifier
            .width(58.dp)
            .height(20.dp)
    ) {
        if (visible.isEmpty() || size.width <= 0f || size.height <= 0f) return@Canvas
        val slots = 12
        val gap = 1.5.dp.toPx()
        val barW = ((size.width - gap * (slots - 1)) / slots).coerceAtLeast(2f)
        val offset = (slots - visible.size).coerceAtLeast(0)
        visible.forEachIndexed { i, ms ->
            val x = (offset + i) * (barW + gap)
            val isFail = ms <= 0L
            val ratio = if (isFail) 0.25f else (ms.toFloat() / maxDelay.toFloat()).coerceIn(0.18f, 1f)
            val barH = size.height * ratio
            val color = when {
                isFail -> errColor
                ms < 180L -> okColor
                ms < 350L -> warnColor
                else -> errColor
            }
            drawRoundRect(
                color = color,
                topLeft = Offset(x, size.height - barH),
                size = Size(barW, barH),
                cornerRadius = CornerRadius(2f, 2f)
            )
        }
    }
}
