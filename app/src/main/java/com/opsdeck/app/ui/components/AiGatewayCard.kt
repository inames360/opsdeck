package com.opsdeck.app.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.opsdeck.app.model.AiGatewayStatus
import com.opsdeck.app.model.HealthStatus
import com.opsdeck.app.ui.theme.AppColors
import com.opsdeck.app.ui.theme.AppTextStyles
import com.opsdeck.app.ui.theme.Spacing
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private fun HealthStatus.level(): StatusLevel = when (this) {
    HealthStatus.HEALTHY -> StatusLevel.OK
    HealthStatus.DEGRADED -> StatusLevel.WARNING
    HealthStatus.UNAVAILABLE -> StatusLevel.CRITICAL
}

private fun latencyText(status: HealthStatus, latencyMs: Long): String = when {
    status == HealthStatus.UNAVAILABLE -> "Down"
    latencyMs < 0 -> "Online"
    latencyMs >= 1000 -> String.format(Locale.US, "%.1f s", latencyMs / 1000.0)
    else -> "$latencyMs ms"
}

@Composable
fun AiGatewayCard(
    status: AiGatewayStatus,
    modifier: Modifier = Modifier,
    isRefreshing: Boolean = false,
    onRefresh: () -> Unit = {}
) {
    var isExpanded by rememberSaveable { mutableStateOf(false) }
    val timeFormatter = remember { SimpleDateFormat("HH:mm", Locale.US) }
    val lastCheck = remember(status.lastCheckTimestamp) {
        if (status.lastCheckTimestamp > 0) timeFormatter.format(Date(status.lastCheckTimestamp)) else null
    }

    AppCard(
        modifier = modifier.fillMaxWidth(),
        onClick = { isExpanded = !isExpanded },
        onClickLabel = if (isExpanded) "Hide model list" else "Show model list",
        contentPadding = PaddingValues(start = Spacing.lg, end = Spacing.xs, top = Spacing.sm, bottom = Spacing.lg)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(imageVector = Icons.Default.AutoAwesome, contentDescription = null, tint = AppColors.accent)
            Spacer(Modifier.width(Spacing.md))
            SectionHeader(
                title = "AI gateway",
                subtitle = buildString {
                    append(if (status.models.isEmpty()) "No models checked yet" else "${status.activeModelCount}/${status.models.size} models available")
                    if (lastCheck != null) append(" · checked $lastCheck")
                },
                modifier = Modifier.weight(1f)
            )
            IconButton(onClick = onRefresh, enabled = !isRefreshing) {
                if (isRefreshing) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                } else {
                    Icon(imageVector = Icons.Default.Refresh, contentDescription = "Refresh AI gateway", tint = AppColors.primary)
                }
            }
            Icon(
                imageVector = if (isExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                contentDescription = if (isExpanded) "Collapse AI gateway" else "Expand AI gateway",
                tint = AppColors.textMuted,
                modifier = Modifier.padding(end = Spacing.sm)
            )
        }
        Spacer(Modifier.height(Spacing.sm))
        Row(modifier = Modifier.padding(end = Spacing.md), horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            GatewayTile("LiteLLM", status.liteLlmHost, status.liteLlmStatus, status.liteLlmLatencyMs, Modifier.weight(1f))
            GatewayTile("Ollama", status.ollamaHost, status.ollamaStatus, status.ollamaLatencyMs, Modifier.weight(1f))
        }

        AnimatedVisibility(visible = isExpanded) {
            Column(
                modifier = Modifier.padding(top = Spacing.md, end = Spacing.md),
                verticalArrangement = Arrangement.spacedBy(Spacing.xs)
            ) {
                Text(text = "Monitored models", style = MaterialTheme.typography.labelLarge, color = AppColors.textSecondary)
                status.models.forEach { model ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        StatusDot(level = model.status.level(), size = 8.dp)
                        Spacer(Modifier.width(Spacing.md))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(text = model.name, style = AppTextStyles.mono, color = AppColors.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(text = model.provider, style = MaterialTheme.typography.labelSmall, color = AppColors.textMuted)
                        }
                        StatusChip(
                            text = if (model.isAvailable) latencyText(model.status, model.latencyMs) else "Offline",
                            level = model.status.level()
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun GatewayTile(name: String, host: String, status: HealthStatus, latencyMs: Long, modifier: Modifier = Modifier) {
    // An endpoint with no configured host is "Not configured", never a red "Down".
    val configured = host.isNotBlank()
    val level = if (configured) status.level() else StatusLevel.UNKNOWN
    Column(
        modifier = modifier
            .background(AppColors.surfaceVariant.copy(alpha = 0.6f), MaterialTheme.shapes.medium)
            .padding(horizontal = Spacing.md, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(text = name, style = MaterialTheme.typography.labelLarge, color = AppColors.textPrimary, modifier = Modifier.weight(1f))
            StatusDot(level = level, size = 8.dp)
        }
        Text(text = if (configured) latencyText(status, latencyMs) else "Not configured", style = AppTextStyles.metricMedium, color = level.color())
        Text(text = host.ifBlank { "Add an endpoint in Config" }, style = MaterialTheme.typography.labelSmall, color = AppColors.textMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
