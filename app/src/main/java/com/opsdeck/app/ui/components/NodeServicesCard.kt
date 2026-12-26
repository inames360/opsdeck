package com.opsdeck.app.ui.components

import com.opsdeck.app.ui.theme.Spacing
import com.opsdeck.app.model.NodeService
import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.model.DockerContainer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.material3.TextButton
import androidx.compose.material3.Text
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Icon
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.ViewInAr
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.Icons
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.runtime.Composable
import com.opsdeck.app.ui.theme.AppColors

/** What `docker ps` reported, in words. */
internal data class ContainerState(val text: String, val level: StatusLevel, val isRunning: Boolean) {
    /** Stopped on purpose is neither good nor bad, so it is no problem. */
    val isProblem: Boolean get() = level == StatusLevel.WARNING || level == StatusLevel.CRITICAL
}

/** Exit codes of a container that was stopped on purpose or was done: a clean exit and SIGTERM. */
private val NORMAL_EXIT_CODES = setOf("0", "143")

/** SIGKILL: out of memory, or it did not stop in time. */
private const val KILLED_EXIT_CODE = "137"

internal fun containerState(status: String): ContainerState {
    val text = status.trim()
    val lower = text.lowercase()
    val since = text.substringBefore(" (").drop(2).trim()
    return when {
        // Set by the app itself until the next check
        lower.startsWith("up ·") -> ContainerState(text.substringAfter("· ").replaceFirstChar { it.uppercase() } + "…", StatusLevel.OK, true)
        lower.startsWith("restarting") -> ContainerState("Keeps restarting", StatusLevel.CRITICAL, true)
        lower.contains("(unhealthy)") -> ContainerState("Not healthy", StatusLevel.CRITICAL, true)
        lower.contains("(paused)") -> ContainerState("Paused", StatusLevel.WARNING, true)
        lower.startsWith("up") -> ContainerState(if (since.isEmpty()) "Running" else "Running for ${since.replaceFirstChar { it.lowercase() }}", StatusLevel.OK, true)
        lower.contains("running") -> ContainerState("Running", StatusLevel.OK, true)
        lower.startsWith("created") -> ContainerState("Never started", StatusLevel.WARNING, false)
        lower.startsWith("exited") -> {
            val code = text.substringAfter('(', "").substringBefore(')')
            val ago = text.substringAfter(')', "").trim()
            val isNormal = code in NORMAL_EXIT_CODES
            ContainerState(
                text = listOf(if (code == KILLED_EXIT_CODE) "Killed" else "Stopped", ago).filter { it.isNotEmpty() }.joinToString(" ") +
                    if (code.isEmpty() || isNormal || code == KILLED_EXIT_CODE) "" else " with error $code",
                level = if (isNormal) StatusLevel.UNKNOWN else StatusLevel.WARNING,
                isRunning = false
            )
        }
        else -> ContainerState("Stopped", StatusLevel.WARNING, false)
    }
}

internal val NodeService.isActive: Boolean get() = status.equals("ACTIVE", ignoreCase = true)

/** Not reachable now. What ran on it at the last check says nothing about what runs now. */
internal val FleetNode.isGone: Boolean get() = !isOnline && !isUnprobed

/** Stands in for the services of a node that is offline. */
@Composable
internal fun OfflineServicesCard(node: FleetNode, modifier: Modifier = Modifier) {
    val seen = listOf(node.containers.size to "container", node.services.size to "system service")
        .filter { it.first > 0 }
        .joinToString(" and ") { (count, noun) -> "$count $noun${if (count == 1) "" else "s"}" }
    SettingsGroup(title = node.hostname, modifier = modifier) {
        StateLine(name = "Node is offline", detail = "$seen at the last check", state = "Unknown", level = StatusLevel.UNKNOWN)
    }
}

/** Containers and system services of one node: what is broken first, working system services folded into one row. */
@Composable
internal fun NodeServicesCard(
    node: FleetNode,
    containers: List<DockerContainer>,
    services: List<NodeService>,
    statusOf: (DockerContainer) -> String,
    isBusy: (DockerContainer) -> Boolean,
    showAllServices: Boolean,
    onOpenLogs: (DockerContainer) -> Unit,
    onStart: (DockerContainer) -> Unit,
    onRestart: (DockerContainer) -> Unit,
    onStop: (DockerContainer) -> Unit,
    modifier: Modifier = Modifier
) {
    var isOpen by rememberSaveable(node.hostname) { mutableStateOf(false) }
    val (active, broken) = services.partition { it.isActive }
    SettingsGroup(title = node.hostname, modifier = modifier) {
        broken.forEach { ServiceLine(it) }
        containers.sortedBy { !containerState(statusOf(it)).isProblem }.forEach { container ->
            key(container.id) {
                ContainerRow(
                    container = container,
                    state = containerState(statusOf(container)),
                    isBusy = isBusy(container),
                    onOpenLogs = { onOpenLogs(container) },
                    onStart = { onStart(container) },
                    onRestart = { onRestart(container) },
                    onStop = { onStop(container) }
                )
            }
        }
        if (active.isNotEmpty() && showAllServices) {
            active.forEach { ServiceLine(it) }
        } else if (active.isNotEmpty()) {
            NavRow(
                title = if (active.size == 1) "1 system service running" else "${active.size} system services running",
                hint = if (isOpen) "" else active.joinToString(", ") { it.name },
                icon = Icons.Default.CheckCircle,
                iconTint = AppColors.success,
                showChevron = false,
                trailing = {
                    Icon(
                        imageVector = if (isOpen) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                        contentDescription = if (isOpen) "Show less" else "Show all",
                        tint = AppColors.textMuted
                    )
                },
                onClick = { isOpen = !isOpen }
            )
            if (isOpen) active.forEach { ServiceLine(it) }
        }
    }
}

@Composable
private fun ServiceLine(service: NodeService) {
    StateLine(
        name = service.name,
        detail = if (service.port > 0) "Port ${service.port}" else "",
        state = if (service.isActive) "Running" else service.status.lowercase().replaceFirstChar { it.uppercase() },
        level = if (service.isActive) StatusLevel.OK else StatusLevel.WARNING
    )
}

@Composable
private fun ContainerRow(
    container: DockerContainer,
    state: ContainerState,
    isBusy: Boolean,
    onOpenLogs: () -> Unit,
    onStart: () -> Unit,
    onRestart: () -> Unit,
    onStop: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 60.dp)
            .clickable(onClickLabel = "Show the log", role = Role.Button, onClick = onOpenLogs)
            .padding(start = Spacing.lg, end = 4.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(Icons.Default.ViewInAr, contentDescription = null, tint = state.level.color(), modifier = Modifier.size(22.dp))
        Column(modifier = Modifier.weight(1f).padding(start = 14.dp)) {
            Text(container.name, style = MaterialTheme.typography.titleSmall, color = AppColors.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                text = state.text,
                style = MaterialTheme.typography.bodySmall,
                color = if (state.isProblem) state.level.color() else AppColors.textSecondary
            )
        }
        if (isBusy) {
            CircularProgressIndicator(modifier = Modifier.padding(horizontal = 14.dp).size(20.dp), strokeWidth = 2.dp)
        } else {
            if (!state.isRunning) TextButton(onClick = onStart) { Text("Start") }
            MoreMenu(label = "More for ${container.name}") { close ->
                Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp).widthIn(max = 260.dp)) {
                    Text(container.image, style = MaterialTheme.typography.bodySmall, color = AppColors.textMuted)
                    if (container.ports.isNotBlank()) {
                        Text("Ports: ${container.ports}", style = MaterialTheme.typography.bodySmall, color = AppColors.textMuted)
                    }
                }
                MoreMenuItem("Show the log", Icons.Default.Description, onClick = { close(); onOpenLogs() })
                if (state.isRunning) {
                    MoreMenuItem("Restart", Icons.Default.RestartAlt, onClick = { close(); onRestart() })
                    MoreMenuItem("Stop", Icons.Default.Stop, color = AppColors.danger, onClick = { close(); onStop() })
                }
            }
        }
    }
}
