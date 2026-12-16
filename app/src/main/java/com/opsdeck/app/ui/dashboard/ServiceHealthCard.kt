package com.opsdeck.app.ui.dashboard

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material.icons.filled.ViewInAr
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.opsdeck.app.model.HealthStatus
import com.opsdeck.app.ui.components.AppCard
import com.opsdeck.app.ui.components.FleetSummary
import com.opsdeck.app.ui.components.SectionHeader
import com.opsdeck.app.ui.components.StatusChip
import com.opsdeck.app.ui.components.StatusLevel
import com.opsdeck.app.ui.screens.DashboardState
import com.opsdeck.app.ui.theme.AppColors
import com.opsdeck.app.ui.theme.Spacing
import java.util.Locale

private fun HealthStatus.toLevel(): StatusLevel = when (this) {
    HealthStatus.HEALTHY -> StatusLevel.OK
    HealthStatus.DEGRADED -> StatusLevel.WARNING
    HealthStatus.UNAVAILABLE -> StatusLevel.CRITICAL
}

@Composable
fun ServiceHealthCard(
    state: DashboardState,
    summary: FleetSummary,
    onOpenServices: () -> Unit,
    onOpenSsl: () -> Unit,
    onOpenDns: () -> Unit,
    onOpenAlerts: () -> Unit,
    modifier: Modifier = Modifier
) {
    val ai = state.aiStatus
    val aiGatewayCfg = remember { com.opsdeck.app.config.AppCatalog.current.aiGateway }
    val aiConfigured = aiGatewayCfg.liteLlm.hostname.isNotBlank() || aiGatewayCfg.liteLlm.fallbackHosts.isNotEmpty() ||
        aiGatewayCfg.ollama.hostname.isNotBlank() || aiGatewayCfg.ollama.fallbackHosts.isNotEmpty()
    val certs = state.sslCerts
    val expiringSoon = remember(certs) { certs.filter { it.isReachable && it.remainingDays < 14 } }
    val expiringMonth = remember(certs) { certs.filter { it.isReachable && it.remainingDays in 14..30 } }
    val unreachableCerts = remember(certs) { certs.count { !it.isReachable } }
    val nextExpiry = remember(certs) { certs.filter { it.isReachable }.minByOrNull { it.remainingDays } }

    AppCard(modifier = modifier, contentPadding = PaddingValues(vertical = Spacing.sm)) {
        SectionHeader(title = "Service health", modifier = Modifier.padding(horizontal = Spacing.lg, vertical = Spacing.sm))
        ServiceRow(
            icon = Icons.Default.AutoAwesome,
            name = "AI gateway",
            detail = if (!aiConfigured && ai.models.isEmpty() && ai.liteLlmLatencyMs < 0 && ai.ollamaLatencyMs < 0) {
                "No AI gateway configured"
            } else {
                buildString {
                    append("LiteLLM ${latencyLabel(ai.liteLlmLatencyMs, ai.liteLlmStatus)}")
                    append(" · Ollama ${latencyLabel(ai.ollamaLatencyMs, ai.ollamaStatus)}")
                    if (ai.models.isNotEmpty()) append(" · ${ai.activeModelCount}/${ai.models.size} models")
                }
            },
            level = if (ai.models.isEmpty() && ai.liteLlmLatencyMs < 0 && ai.ollamaLatencyMs < 0) StatusLevel.UNKNOWN else ai.overallStatus.toLevel(),
            onClick = onOpenServices
        )
        ServiceRow(
            icon = Icons.Default.Lock,
            name = "TLS certificates",
            detail = when {
                certs.isEmpty() -> "Not checked yet"
                expiringSoon.isNotEmpty() -> "${expiringSoon.size} expire within 14 days"
                else -> "${certs.size - unreachableCerts}/${certs.size} valid" + (nextExpiry?.let { " · next ${it.remainingDays}d (${it.domain.substringBefore('.')})" } ?: "")
            },
            level = when {
                certs.isEmpty() -> StatusLevel.UNKNOWN
                expiringSoon.isNotEmpty() -> StatusLevel.CRITICAL
                expiringMonth.isNotEmpty() || unreachableCerts > 0 -> StatusLevel.WARNING
                else -> StatusLevel.OK
            },
            onClick = onOpenSsl
        )
        ServiceRow(
            icon = Icons.Default.Dns,
            name = "Cloudflare DNS",
            detail = if (summary.dnsTotal == 0) "No DNS records configured" else "${summary.dnsMatched}/${summary.dnsTotal} records match",
            level = when {
                summary.dnsTotal == 0 -> StatusLevel.UNKNOWN
                summary.dnsMatched == summary.dnsTotal -> StatusLevel.OK
                else -> StatusLevel.WARNING
            },
            onClick = onOpenDns
        )
        ServiceRow(
            icon = Icons.Default.ViewInAr,
            name = "Containers",
            detail = if (summary.containersTotal == 0) "No containers reported" else "${summary.containersRunning}/${summary.containersTotal} running",
            level = when {
                summary.containersTotal == 0 -> StatusLevel.UNKNOWN
                summary.containersRunning < summary.containersTotal -> StatusLevel.WARNING
                else -> StatusLevel.OK
            },
            onClick = onOpenServices
        )
        ServiceRow(
            icon = Icons.Default.Warning,
            name = "Systemd units",
            detail = if (summary.failedUnits > 0) {
                val hosts = summary.failedUnitsHosts.take(3).joinToString(", ")
                val suffix = if (hosts.isNotBlank()) " ($hosts)" else ""
                "${summary.failedUnits} failed unit${if (summary.failedUnits == 1) "" else "s"}$suffix"
            } else {
                "No failed units"
            },
            level = if (summary.online == 0) StatusLevel.UNKNOWN else if (summary.failedUnits > 0) StatusLevel.WARNING else StatusLevel.OK,
            onClick = onOpenAlerts
        )
        ServiceRow(
            icon = Icons.Default.Security,
            name = "SSH security",
            detail = if (summary.maxFailedSshLogins > 20) "${summary.maxFailedSshLogins} failed logins on one node" else "No brute-force activity",
            level = if (summary.online == 0) StatusLevel.UNKNOWN else if (summary.maxFailedSshLogins > 20) StatusLevel.WARNING else StatusLevel.OK,
            onClick = onOpenAlerts
        )
        ServiceRow(
            icon = Icons.Default.SystemUpdate,
            name = "Kernel updates",
            detail = if (summary.rebootPending > 0) if (summary.rebootPending == 1) "1 node needs a reboot" else "${summary.rebootPending} nodes need a reboot" else "Up to date",
            level = if (summary.online == 0) StatusLevel.UNKNOWN else if (summary.rebootPending > 0) StatusLevel.WARNING else StatusLevel.OK,
            onClick = onOpenAlerts,
            showDivider = false
        )
    }
}

private fun latencyLabel(latencyMs: Long, status: HealthStatus): String = when {
    status == HealthStatus.UNAVAILABLE -> "down"
    latencyMs < 0 -> "--"
    latencyMs >= 1000 -> String.format(Locale.US, "%.1f s", latencyMs / 1000.0)
    else -> "$latencyMs ms"
}

@Composable
private fun ServiceRow(
    icon: ImageVector,
    name: String,
    detail: String,
    level: StatusLevel,
    onClick: () -> Unit,
    showDivider: Boolean = true
) {
    Column {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .clickable(onClickLabel = "Open $name", role = Role.Button, onClick = onClick)
                .padding(horizontal = Spacing.lg, vertical = Spacing.sm),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(imageVector = icon, contentDescription = null, tint = AppColors.textSecondary, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(Spacing.md))
            Column(modifier = Modifier.weight(1f)) {
                Text(text = name, style = MaterialTheme.typography.bodyLarge, color = AppColors.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(text = detail, style = MaterialTheme.typography.bodySmall, color = AppColors.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Spacer(Modifier.width(Spacing.sm))
            StatusChip(text = level.label, level = level)
            Icon(imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = AppColors.textMuted)
        }
        if (showDivider) HorizontalDivider(modifier = Modifier.padding(start = 48.dp), color = AppColors.outline.copy(alpha = 0.6f))
    }
}
