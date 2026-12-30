package com.opsdeck.app.ui.components

import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Icon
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

/** The AI gateway as one row of a group; opened, it lists both endpoints and every model. */
@Composable
fun AiGatewayRow(status: AiGatewayStatus, isRefreshing: Boolean = false, onRefresh: () -> Unit = {}) {
    var isExpanded by rememberSaveable { mutableStateOf(false) }
    val isSetUp = status.liteLlmHost.isNotBlank() || status.ollamaHost.isNotBlank()
    if (!isSetUp) {
        NavRow(title = "AI gateway", hint = "Not set up", icon = Icons.Default.AutoAwesome, iconTint = AppColors.textMuted, enabled = false, showChevron = false, onClick = {})
        return
    }
    val checkedAt = remember(status.lastCheckTimestamp) {
        if (status.lastCheckTimestamp > 0) SimpleDateFormat("HH:mm", Locale.US).format(Date(status.lastCheckTimestamp)) else null
    }
    NavRow(
        title = "AI gateway",
        hint = when {
            checkedAt == null && status.models.isEmpty() -> "Not checked yet"
            status.models.isEmpty() -> "Checked $checkedAt"
            else -> status.modelSummary
        }.let { text ->
            val down = if (checkedAt == null) emptyList() else status.endpoints.filter { it.second == HealthStatus.UNAVAILABLE }.map { it.first }
            when (down.size) {
                0 -> text
                1 -> "${down.single()} does not answer · $text"
                else -> "${down.joinToString(" and ")} do not answer"
            }
        },
        icon = Icons.Default.AutoAwesome,
        iconTint = if (checkedAt == null) AppColors.textSecondary else status.overallStatus.level().color(),
        showChevron = false,
        trailing = {
            Icon(
                imageVector = if (isExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                contentDescription = if (isExpanded) "Hide the models" else "Show the models",
                tint = AppColors.textMuted
            )
        },
        onClick = { isExpanded = !isExpanded }
    )
    if (!isExpanded) return
    EndpointLine("LiteLLM", status.liteLlmHost, status.liteLlmStatus, status.liteLlmLatencyMs)
    EndpointLine("Ollama", status.ollamaHost, status.ollamaStatus, status.ollamaLatencyMs)
    status.models.forEach { model ->
        if (model.isUnknown) StateLine(model.name, model.provider, "Not known", StatusLevel.UNKNOWN)
        else StateLine(model.name, model.provider, if (model.isAvailable) latencyText(model.status, model.latencyMs) else "Offline", model.status.level())
    }
    NavRow(
        title = if (isRefreshing) "Checking…" else "Check again",
        hint = checkedAt?.let { "Last checked $it" }.orEmpty(),
        icon = Icons.Default.Refresh,
        enabled = !isRefreshing,
        showChevron = false,
        onClick = onRefresh
    )
}

@Composable
private fun EndpointLine(name: String, host: String, status: HealthStatus, latencyMs: Long) {
    // An endpoint without a host is not set up, never a red "Down"
    if (host.isBlank()) StateLine(name, "", "Not set up", StatusLevel.UNKNOWN)
    else StateLine(name, host, latencyText(status, latencyMs), status.level())
}

/** A name with its state in words, indented to line up with the text of a [NavRow] that has an icon. */
@Composable
internal fun StateLine(name: String, detail: String, state: String, level: StatusLevel, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .padding(start = 52.dp, end = Spacing.lg, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.md)
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.bodyMedium, color = AppColors.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (detail.isNotEmpty()) {
                Text(detail, style = MaterialTheme.typography.bodySmall, color = AppColors.textMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        Text(state, style = MaterialTheme.typography.bodySmall, color = if (level == StatusLevel.OK) AppColors.textSecondary else level.color())
        StatusDot(level = level, size = 8.dp)
    }
}
