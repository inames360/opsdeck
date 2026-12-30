package com.opsdeck.app.ui.components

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
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.model.NodeResources
import com.opsdeck.app.model.NodeTelemetryParser
import com.opsdeck.app.model.OciCloudInfo
import com.opsdeck.app.model.ParsedUfwRule
import com.opsdeck.app.model.SshFailureKind
import com.opsdeck.app.model.SshServerStatus
import com.opsdeck.app.ui.theme.AppColors
import com.opsdeck.app.ui.theme.AppTextStyles
import com.opsdeck.app.ui.theme.Spacing
import java.util.Locale
import kotlinx.coroutines.delay

/** What is wrong with the node, and how old that information is. */
@Composable
internal fun NodeStateLines(node: FleetNode, isRefreshing: Boolean, sshSession: Pair<String, StatusLevel>, checkFailure: String? = null) {
    val problems = remember(node) { node.problemLabels() }
    val level = node.healthLevel()
    // The sheet can stay open for long, so the age keeps counting
    val nowMs by produceState(System.currentTimeMillis(), node.resources.probedAtMs) {
        while (true) {
            value = System.currentTimeMillis()
            delay(if (value - node.resources.probedAtMs < 60_000L) 5_000L else 30_000L)
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = when {
                problems.isNotEmpty() -> problems.joinToString(" · ")
                node.isOutOfReach -> OUT_OF_REACH_TEXT
                level == StatusLevel.UNKNOWN -> "Not checked yet"
                else -> "Everything is fine"
            },
            style = MaterialTheme.typography.titleMedium,
            color = level.textOnTint()
        )
        Text(
            text = buildList {
                when {
                    isRefreshing -> add("Checking now…")
                    node.resources.probedAtMs > 0L -> add("Checked ${formatRelativeTime(node.resources.probedAtMs, nowMs)}")
                    // "Offline · Never checked" would contradict itself
                    node.isUnprobed || node.isOnline -> add("Never checked")
                }
                when {
                    node.hasValidPing -> {
                        val hops = node.networkSpeed.hopCount
                        add("${node.networkSpeed.pingMs} ms (${node.networkSpeed.lastMeasuredRoute}${if (hops > 0) ", $hops hops" else ""})")
                    }
                    node.isOnline && node.networkSpeed.lastMeasuredRoute.contains("Suspicious", ignoreCase = true) ->
                        add(node.networkSpeed.lastMeasuredRoute)
                }
                // No open session is the normal case and needs no mention
                if (sshSession.second != StatusLevel.UNKNOWN) add(sshSession.first)
            }.joinToString(" · "),
            style = MaterialTheme.typography.bodySmall,
            color = AppColors.textSecondary
        )
        if (checkFailure != null && !isRefreshing) {
            Text(
                text = "The last check failed: $checkFailure",
                style = MaterialTheme.typography.bodySmall,
                color = AppColors.textSecondary,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/** The reason inside the state that a failed check leaves behind, for example "Cached (Command timed out after 6000ms)". */
private val FAILED_CHECK_REASON = Regex("^(?:(?:TCP :\\d+ Open|Cached) \\((.+)\\)|(?:Offline /|Probe Error:) (.+))$")

/** The saved state has room for this many characters of the reason. */
private const val SAVED_REASON_CHARS = 36

/** Why the last check brought no data over SSH, or null when it did or there was none. */
internal fun FleetNode.checkFailure(ssh: SshServerStatus?): String? {
    if (isUnprobed || isOutOfReach || sshState() == SshState.CONNECTED) return null
    // The connection pool knows the whole reason, but only until the app restarts
    if (ssh?.lastFailureKind == SshFailureKind.AUTH) return "the SSH login was refused. Check the user, key or password"
    ssh?.lastError?.takeIf { it.isNotBlank() }?.let { return it }
    val saved = networkSpeed.vpnStatus.trim()
    val match = FAILED_CHECK_REASON.find(saved) ?: return null
    val reason = match.groupValues[1].ifEmpty { match.groupValues[2] }.trim()
    return if (reason.length < SAVED_REASON_CHARS || saved.startsWith("Probe Error:")) reason else "$reason…"
}

@Composable
internal fun NodeLoadCard(node: FleetNode) {
    val res = node.resources
    AppCard {
        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
            NodeLoadRow(
                label = "CPU",
                fraction = res.cpuFraction,
                level = node.cpuLevel(),
                detail = buildList {
                    if (res.load >= 0) add("load ${res.load}")
                    if (res.cpuCores > 0) add("${res.cpuCores} core${if (res.cpuCores == 1) "" else "s"}")
                }.joinToString(" · ")
            )
            NodeLoadRow("Memory", res.memoryUsedFraction, node.memLevel(), if (res.memoryAvailableMb >= 0) "${res.memoryAvailableMb} MB free" else "")
            NodeLoadRow("Disk", res.diskUsedFraction, node.diskLevel(), if (res.diskFree.isBlank() || res.diskFree == "--") "" else "${res.diskFree} free")
            if (res.temperatureC > 0) {
                Row {
                    Text("Temperature", style = MaterialTheme.typography.bodyMedium, color = AppColors.textPrimary, modifier = Modifier.weight(1f))
                    val level = node.tempLevel()
                    Text(
                        text = String.format(Locale.US, "%.0f °C", res.temperatureC),
                        style = MaterialTheme.typography.titleSmall,
                        color = if (level == StatusLevel.OK) AppColors.textPrimary else level.textOnTint()
                    )
                }
            }
        }
    }
}

@Composable
private fun NodeLoadRow(label: String, fraction: Float?, level: StatusLevel, detail: String) {
    Column(modifier = Modifier.semantics(mergeDescendants = true) {}, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
            Text(label, style = MaterialTheme.typography.bodyMedium, color = AppColors.textPrimary)
            Spacer(Modifier.width(Spacing.sm))
            Text(
                text = detail,
                style = MaterialTheme.typography.bodySmall,
                color = AppColors.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = fraction?.let { "${(it * 100).toInt()}%" } ?: "--",
                style = MaterialTheme.typography.titleSmall,
                color = if (level == StatusLevel.WARNING || level == StatusLevel.CRITICAL) level.textOnTint() else AppColors.textPrimary
            )
        }
        UsageBar(fraction = fraction ?: 0f, level = if (fraction == null) StatusLevel.UNKNOWN else level)
    }
}

/** What the Oracle Cloud says about this server. */
@Composable
internal fun NodeOracleCloudCard(info: OciCloudInfo) {
    AppCard {
        SectionHeader(
            title = "Oracle Cloud",
            subtitle = if (info.freeTier) "Always Free Tier · ${info.shape}" else info.shape.ifBlank { "OCI Cloud VM" }
        )
        Spacer(Modifier.height(Spacing.sm))
        OracleCloudFact("Zone", info.availabilityDomain.ifBlank { "OCI AD" }, AppColors.textPrimary)
        if (info.bandwidthGbps > 0) {
            Spacer(Modifier.height(4.dp))
            OracleCloudFact("Bandwidth", "${info.bandwidthGbps} Gbps", AppColors.accent)
        }
    }
}

@Composable
private fun OracleCloudFact(label: String, value: String, valueColor: Color) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(text = label, style = MaterialTheme.typography.bodySmall, color = AppColors.textSecondary)
        Text(text = value, style = AppTextStyles.mono, color = valueColor)
    }
}

/** So many firewall rules show before "Show all". */
private const val FIRST_FIREWALL_RULES = 6

/** The rules of ufw. Shows nothing for a node without them. */
@Composable
internal fun NodeFirewallCard(hostname: String, res: NodeResources) {
    val isActive = res.ufwStatus.equals("Active", ignoreCase = true)
    if (res.ufwRules.isEmpty() && !isActive) return
    val rules = remember(res.ufwRules) { NodeTelemetryParser.parseUfwRulesForDisplay(res.ufwRules) }
    var isShowingAll by remember(hostname) { mutableStateOf(false) }
    val visibleRules = if (isShowingAll) rules else rules.take(FIRST_FIREWALL_RULES)

    AppCard(contentPadding = PaddingValues(vertical = Spacing.sm)) {
        SectionHeader(
            title = "Firewall",
            subtitle = "UFW · ${rules.size} rule${if (rules.size == 1) "" else "s"}",
            modifier = Modifier.padding(horizontal = Spacing.lg, vertical = Spacing.xs),
            action = { StatusChip(text = res.ufwStatus, level = if (isActive) StatusLevel.OK else StatusLevel.WARNING) }
        )
        if (visibleRules.isEmpty()) {
            Text(
                text = "On, without rules for single ports.",
                style = MaterialTheme.typography.bodySmall,
                color = AppColors.textSecondary,
                modifier = Modifier.padding(horizontal = Spacing.lg, vertical = Spacing.sm)
            )
        } else {
            visibleRules.forEachIndexed { index, rule ->
                FirewallRuleRow(rule)
                if (index < visibleRules.lastIndex) {
                    HorizontalDivider(
                        modifier = Modifier.padding(start = 48.dp),
                        color = AppColors.outline.copy(alpha = 0.55f)
                    )
                }
            }
            if (rules.size > FIRST_FIREWALL_RULES) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = Spacing.md),
                    horizontalArrangement = Arrangement.End
                ) {
                    TextButton(onClick = { isShowingAll = !isShowingAll }) {
                        Text(if (isShowingAll) "Show less" else "Show all ${rules.size} rules")
                    }
                }
            }
        }
    }
}

@Composable
private fun FirewallRuleRow(rule: ParsedUfwRule) {
    val level = when (rule.action) {
        "ALLOW" -> StatusLevel.OK
        "DENY", "REJECT" -> StatusLevel.CRITICAL
        "LIMIT" -> StatusLevel.WARNING
        else -> StatusLevel.UNKNOWN
    }
    val shieldTint = when (level) {
        StatusLevel.OK -> AppColors.success
        StatusLevel.CRITICAL -> AppColors.danger
        StatusLevel.WARNING -> AppColors.warning
        StatusLevel.UNKNOWN -> AppColors.textSecondary
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = Spacing.lg, vertical = Spacing.sm),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = Icons.Default.Shield,
            contentDescription = null,
            tint = shieldTint,
            modifier = Modifier.size(18.dp)
        )
        Spacer(Modifier.width(Spacing.md))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = if (rule.serviceHint.isNotBlank()) "${rule.target} · ${rule.serviceHint}" else rule.target,
                style = MaterialTheme.typography.bodyMedium,
                color = AppColors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = buildString {
                    append("From ${rule.source}")
                    if (rule.direction.isNotBlank()) append(" (${rule.direction})")
                    if (rule.ipVersionLabel.isNotBlank()) append(" · ${rule.ipVersionLabel}")
                },
                style = MaterialTheme.typography.bodySmall,
                color = AppColors.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Spacer(Modifier.width(Spacing.sm))
        StatusChip(text = rule.action, level = level)
    }
}
