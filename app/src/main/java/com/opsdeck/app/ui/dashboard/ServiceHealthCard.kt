package com.opsdeck.app.ui.dashboard

import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import com.opsdeck.app.ui.components.color
import com.opsdeck.app.ui.components.SettingsGroup
import com.opsdeck.app.ui.components.NavRow
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.HourglassEmpty
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Settings
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material.icons.filled.ViewInAr
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.opsdeck.app.model.HealthStatus
import com.opsdeck.app.ui.components.FleetSummary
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

    val services = listOf(
        ServiceState(
            icon = Icons.Default.AutoAwesome,
            name = "AI gateway",
            detail = if (!aiConfigured && ai.models.isEmpty() && ai.liteLlmLatencyMs < 0 && ai.ollamaLatencyMs < 0) {
                "No AI gateway configured"
            } else {
                buildString {
                    append("LiteLLM ${latencyLabel(ai.liteLlmLatencyMs, ai.liteLlmStatus)}")
                    append(" · Ollama ${latencyLabel(ai.ollamaLatencyMs, ai.ollamaStatus)}")
                    if (ai.models.isNotEmpty()) append(" · ${ai.activeModelCount} of ${ai.models.size} models")
                }
            },
            level = if (ai.models.isEmpty() && ai.liteLlmLatencyMs < 0 && ai.ollamaLatencyMs < 0) StatusLevel.UNKNOWN else ai.overallStatus.toLevel(),
            onClick = onOpenServices
        ),
        ServiceState(
            icon = Icons.Default.Lock,
            name = "Certificates",
            detail = when {
                certs.isEmpty() -> "Not checked yet"
                expiringSoon.isNotEmpty() -> "${expiringSoon.size} expire within 14 days"
                unreachableCerts > 0 -> "$unreachableCerts could not be checked"
                else -> "All valid" + (nextExpiry?.let { " · next expires in ${it.remainingDays} days" } ?: "")
            },
            level = when {
                certs.isEmpty() -> StatusLevel.UNKNOWN
                expiringSoon.isNotEmpty() -> StatusLevel.CRITICAL
                expiringMonth.isNotEmpty() || unreachableCerts > 0 -> StatusLevel.WARNING
                else -> StatusLevel.OK
            },
            onClick = onOpenSsl
        ),
        ServiceState(
            icon = Icons.Default.Dns,
            name = "Cloudflare DNS",
            detail = when {
                summary.dnsTotal == 0 -> "No DNS records configured"
                summary.dnsMatched == summary.dnsTotal -> "All ${summary.dnsTotal} records are right"
                else -> "${summary.dnsTotal - summary.dnsMatched} of ${summary.dnsTotal} records do not match"
            },
            level = when {
                summary.dnsTotal == 0 -> StatusLevel.UNKNOWN
                summary.dnsMatched == summary.dnsTotal -> StatusLevel.OK
                else -> StatusLevel.WARNING
            },
            onClick = onOpenDns
        ),
        ServiceState(
            icon = Icons.Default.ViewInAr,
            name = "Containers",
            detail = if (summary.containersTotal == 0) "No containers found" else "${summary.containersRunning} of ${summary.containersTotal} running",
            level = when {
                summary.containersTotal == 0 -> StatusLevel.UNKNOWN
                summary.containersRunning < summary.containersTotal -> StatusLevel.WARNING
                else -> StatusLevel.OK
            },
            onClick = onOpenServices
        ),
        ServiceState(
            icon = Icons.Default.Settings,
            name = "System services",
            detail = if (summary.failedUnits > 0) {
                val hosts = summary.failedUnitsHosts.take(3).joinToString(", ")
                "${summary.failedUnits} failed" + if (hosts.isNotBlank()) " on $hosts" else ""
            } else {
                "None failed"
            },
            level = if (summary.online == 0) StatusLevel.UNKNOWN else if (summary.failedUnits > 0) StatusLevel.WARNING else StatusLevel.OK,
            onClick = onOpenAlerts
        ),
        ServiceState(
            icon = Icons.Default.Security,
            name = "SSH logins",
            detail = if (summary.maxFailedSshLogins > 20) "${summary.maxFailedSshLogins} failed logins on one node" else "No attack seen",
            level = if (summary.online == 0) StatusLevel.UNKNOWN else if (summary.maxFailedSshLogins > 20) StatusLevel.WARNING else StatusLevel.OK,
            onClick = onOpenAlerts
        ),
        ServiceState(
            icon = Icons.Default.SystemUpdate,
            name = "Kernel updates",
            detail = when (summary.rebootPending) {
                0 -> "Up to date"
                1 -> "1 node needs a reboot"
                else -> "${summary.rebootPending} nodes need a reboot"
            },
            level = if (summary.online == 0) StatusLevel.UNKNOWN else if (summary.rebootPending > 0) StatusLevel.WARNING else StatusLevel.OK,
            onClick = onOpenAlerts
        )
    )
    val (broken, fine) = services.partition { it.level == StatusLevel.WARNING || it.level == StatusLevel.CRITICAL }
    val good = fine.count { it.level == StatusLevel.OK }
    var showFine by rememberSaveable { mutableStateOf(false) }
    SettingsGroup(title = "Services", modifier = modifier) {
        broken.forEach { ServiceRow(it) }
        // What works needs no attention, so it takes one line until it is opened
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .clickable(onClickLabel = if (showFine) "Show less" else "Show all", role = Role.Button) { showFine = !showFine }
                .padding(horizontal = Spacing.lg, vertical = Spacing.sm),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Icon(
                imageVector = if (good > 0) Icons.Default.CheckCircle else Icons.Default.HourglassEmpty,
                contentDescription = null,
                tint = if (good > 0) AppColors.success else AppColors.neutral,
                modifier = Modifier.size(22.dp)
            )
            Text(
                text = when {
                    good == 0 -> "Not checked yet"
                    broken.isEmpty() && good == services.size -> "All $good are fine"
                    else -> "$good fine" + if (fine.size > good) " · ${fine.size - good} not checked" else ""
                },
                style = MaterialTheme.typography.titleSmall,
                color = AppColors.textPrimary,
                modifier = Modifier.weight(1f)
            )
            Icon(if (showFine) Icons.Default.ExpandLess else Icons.Default.ExpandMore, contentDescription = null, tint = AppColors.textMuted)
        }
        if (showFine) fine.forEach { ServiceRow(it) }
    }
}

private class ServiceState(val icon: ImageVector, val name: String, val detail: String, val level: StatusLevel, val onClick: () -> Unit)

@Composable
private fun ServiceRow(service: ServiceState) {
    val needsAttention = service.level == StatusLevel.WARNING || service.level == StatusLevel.CRITICAL
    NavRow(
        title = service.name,
        hint = service.detail,
        icon = service.icon,
        iconTint = if (needsAttention) service.level.color() else AppColors.textSecondary,
        onClick = service.onClick,
        modifier = Modifier.semantics { stateDescription = service.level.label }
    )
}

private fun latencyLabel(latencyMs: Long, status: HealthStatus): String = when {
    status == HealthStatus.UNAVAILABLE -> "down"
    latencyMs < 0 -> "--"
    latencyMs >= 1000 -> String.format(Locale.US, "%.1f s", latencyMs / 1000.0)
    else -> "$latencyMs ms"
}
