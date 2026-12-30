package com.opsdeck.app.ui.dashboard

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.HourglassEmpty
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material.icons.filled.ViewInAr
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.opsdeck.app.model.AiGatewayProbeEngine
import com.opsdeck.app.model.HealthStatus
import com.opsdeck.app.ui.components.FleetSummary
import com.opsdeck.app.ui.components.NavRow
import com.opsdeck.app.ui.components.SettingsGroup
import com.opsdeck.app.ui.components.StatusLevel
import com.opsdeck.app.ui.components.color
import com.opsdeck.app.ui.components.dnsSummary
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
    val aiEndpoints = ai.endpoints
    val aiChecked = ai.lastCheckTimestamp > 0L || ai.models.isNotEmpty()
    // The name of a node without a website is no problem. The certificate page still shows it
    val certs = remember(state.sslCerts) { state.sslCerts.filterNot { it.maybeNoWebsite } }
    val hasCertificates = certs.isNotEmpty() || (state.sslCerts.isEmpty() && AiGatewayProbeEngine.hasDomainsToCheck(state.nodes))
    val expiringSoon = remember(certs) { certs.filter { it.isReachable && it.remainingDays < 14 } }
    val expiringMonth = remember(certs) { certs.filter { it.isReachable && it.remainingDays in 14..30 } }
    val untrusted = remember(certs) { certs.filter { it.isReachable && !it.isTrustedChain } }
    val unreachableCerts = remember(certs) { certs.count { !it.isReachable } }
    val nextExpiry = remember(certs) { certs.filter { it.isReachable }.minByOrNull { it.remainingDays } }

    val dns = dnsSummary(summary.dnsTotal, summary.dnsMatched, summary.dnsWrong)

    val services = listOf(
        ServiceState(
            icon = Icons.Default.AutoAwesome,
            name = "AI gateway",
            detail = when {
                aiEndpoints.isEmpty() -> "No AI gateway configured"
                !aiChecked -> "Not checked yet"
                else -> (
                    aiEndpoints.map { (name, status) ->
                        "$name ${latencyLabel(if (name == "Ollama") ai.ollamaLatencyMs else ai.liteLlmLatencyMs, status)}"
                    } + listOfNotNull(
                        when {
                            ai.models.isEmpty() -> null
                            ai.models.any { it.isUnknown } -> ai.modelSummary.replaceFirstChar { it.lowercase() }
                            else -> "${ai.activeModelCount} of ${ai.models.size} models"
                        }
                    )
                    ).joinToString(" · ")
            },
            level = if (aiEndpoints.isEmpty() || !aiChecked) StatusLevel.UNKNOWN else ai.overallStatus.toLevel(),
            isSetUp = aiEndpoints.isNotEmpty(),
            onClick = onOpenServices
        ),
        ServiceState(
            icon = Icons.Default.Lock,
            name = "Certificates",
            detail = when {
                state.sslCerts.isEmpty() && !hasCertificates -> "No domain to check"
                state.sslCerts.isEmpty() -> "Not checked yet"
                certs.isEmpty() -> "No website found on your nodes"
                untrusted.size == 1 -> "${untrusted.single().domain} is not trusted"
                untrusted.isNotEmpty() -> "${untrusted.size} are not trusted"
                expiringSoon.size == 1 -> expiringSoon.single().let { "${it.domain} expires in ${it.remainingDays} days" }
                expiringSoon.isNotEmpty() -> "${expiringSoon.size} expire within 14 days"
                else -> listOfNotNull(
                    if (unreachableCerts > 0) "$unreachableCerts could not be checked" else "All valid",
                    nextExpiry?.let { "${it.domain} expires in ${it.remainingDays} days" }
                ).joinToString(" · ")
            },
            level = when {
                certs.isEmpty() -> StatusLevel.UNKNOWN
                untrusted.isNotEmpty() || expiringSoon.isNotEmpty() -> StatusLevel.CRITICAL
                expiringMonth.isNotEmpty() || unreachableCerts > 0 -> StatusLevel.WARNING
                else -> StatusLevel.OK
            },
            isSetUp = hasCertificates,
            onClick = onOpenSsl
        ),
        ServiceState(
            icon = Icons.Default.Dns,
            name = "Cloudflare DNS",
            detail = dns.first,
            level = dns.second,
            isSetUp = summary.dnsTotal > 0,
            onClick = onOpenDns
        ),
        ServiceState(
            icon = Icons.Default.ViewInAr,
            name = "Containers",
            detail = when {
                summary.containersTotal == 0 -> "No containers found"
                summary.containersWithProblem > 0 ->
                    "${summary.containersWithProblem} of ${summary.containersTotal} ${if (summary.containersWithProblem == 1) "has" else "have"} a problem"
                else -> "${summary.containersRunning} of ${summary.containersTotal} running"
            },
            level = when {
                summary.containersTotal == 0 -> StatusLevel.UNKNOWN
                summary.containersWithProblem > 0 -> StatusLevel.WARNING
                else -> StatusLevel.OK
            },
            onClick = onOpenServices,
            isSetUp = summary.containersTotal > 0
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
    // What is not set up needs no check
    val unchecked = fine.count { it.level == StatusLevel.UNKNOWN && it.isSetUp }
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
                    broken.isEmpty() && unchecked == 0 -> "All $good are fine"
                    else -> "$good fine" + if (unchecked > 0) " · $unchecked not checked" else ""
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

private class ServiceState(val icon: ImageVector, val name: String, val detail: String, val level: StatusLevel, val onClick: () -> Unit, val isSetUp: Boolean = true)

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
