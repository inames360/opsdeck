package com.opsdeck.app.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.model.SshConnectionManager
import com.opsdeck.app.ui.theme.AppColors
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
internal fun FleetNode.checkFailure(ssh: SshConnectionManager.ServerStatus?): String? {
    if (isUnprobed || isOutOfReach || sshState() == SshState.CONNECTED) return null
    // The connection pool knows the whole reason, but only until the app restarts
    if (ssh?.lastFailureKind == SshConnectionManager.FailureKind.AUTH) return "the SSH login was refused. Check the user, key or password"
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
