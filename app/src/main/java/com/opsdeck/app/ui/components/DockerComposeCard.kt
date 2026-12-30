package com.opsdeck.app.ui.components

import android.content.Context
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
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.opsdeck.app.domain.ComposeStackInfo
import com.opsdeck.app.domain.DockerComposeCommandBuilder
import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.model.RestartCheck
import com.opsdeck.app.model.SshCommandResult
import com.opsdeck.app.model.SshSessionGateway
import com.opsdeck.app.ui.theme.AppColors
import com.opsdeck.app.ui.theme.Spacing
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** A change to a running stack that waits for the user to confirm it. */
private class ComposeAction(val stack: ComposeStackInfo, val label: String, val command: String, val effect: String)

/**
 * The Compose stacks of one node and what runs on them. It lives longer than the card: an update can take minutes, and it
 * goes on while another page is open. [report] tells how it ended wherever the user is then.
 */
@Stable
class DockerComposeState internal constructor(
    private val sshSession: SshSessionGateway,
    private val scope: CoroutineScope,
    private val appContext: Context
) {
    var stacks by mutableStateOf<List<ComposeStackInfo>>(emptyList())
        private set
    var hasScanned by mutableStateOf(false)
        private set
    var isScanning by mutableStateOf(false)
        private set
    var busyStackName by mutableStateOf<String?>(null)
        private set

    fun scanStacks(node: FleetNode, report: (String, FeedbackLevel) -> Unit) {
        if (isScanning) return
        isScanning = true
        scope.launch {
            try {
                val out = sshSession.executeCommand(
                    node = node,
                    command = DockerComposeCommandBuilder.LIST_STACKS_COMMAND,
                    timeoutMs = 10_000L,
                    context = appContext
                )
                if (out.trimStart().startsWith("ERROR:", ignoreCase = true)) {
                    // SSH/command failure: say so instead of claiming there are no projects
                    report("Compose scan failed: ${out.trim().removePrefix("ERROR:").trim().take(160)}", FeedbackLevel.ERROR)
                } else {
                    stacks = DockerComposeCommandBuilder.parseStacks(out)
                    hasScanned = true
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                report("Compose scan failed: ${e.localizedMessage ?: "SSH error"}", FeedbackLevel.ERROR)
            } finally {
                isScanning = false
            }
        }
    }

    fun runStackAction(node: FleetNode, stack: ComposeStackInfo, actionLabel: String, command: String, report: (String, FeedbackLevel) -> Unit) {
        if (busyStackName != null) return
        busyStackName = stack.name
        scope.launch {
            try {
                val res = sshSession.executeCommandTyped(
                    node = node,
                    command = command,
                    timeoutMs = 600_000L,
                    context = appContext
                )
                if (res.isSuccess) {
                    report("$actionLabel completed for ${stack.name} on ${node.hostname}", FeedbackLevel.SUCCESS)
                    scanStacks(node, report)
                } else {
                    report("$actionLabel failed (${stack.name} on ${node.hostname}): ${composeFailureReason(res)}", FeedbackLevel.ERROR)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                report("$actionLabel failed (${stack.name} on ${node.hostname}): ${e.localizedMessage ?: "SSH error"}", FeedbackLevel.ERROR)
            } finally {
                busyStackName = null
            }
        }
    }
}

private val COMPOSE_ERROR_WORDS = Regex("error|denied|failed|cannot|can't|no such|not found|no space", RegexOption.IGNORE_CASE)

/** Why a Compose command failed. The output starts with the refused sudo try and the download progress; the reason comes last. */
internal fun composeFailureReason(result: SshCommandResult): String {
    if (result.exitCode == -1) return RestartCheck.failureText(result)
    val lines = (result.stderr.lines() + result.stdout.lines())
        .map { it.trim() }
        .filter { it.isNotEmpty() && !it.startsWith("sudo:") }
        .distinct()
    val telling = lines.filter { COMPOSE_ERROR_WORDS.containsMatchIn(it) }.ifEmpty { lines }
    return telling.takeLast(3).joinToString(" ").takeLast(300).ifEmpty { "exit code ${result.exitCode}" }
}

/**
 * Interactive Docker Compose stack controller mounted inside [NodeDetailSheet].
 * Discovers Compose projects via `docker compose ls` and provides 1-tap Pull & Up,
 * Restart, and Live Logs streaming without opening a terminal.
 */
@Composable
fun DockerComposeCard(
    node: FleetNode,
    state: DockerComposeState,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val messenger = LocalAppMessenger.current
    val stacks = state.stacks
    val hasScanned = state.hasScanned
    val isScanning = state.isScanning
    val busyStackName = state.busyStackName
    var pendingAction by remember(node.hostname) { mutableStateOf<ComposeAction?>(null) }
    var logStack by remember(node.hostname) { mutableStateOf<ComposeStackInfo?>(null) }

    fun report(message: String, level: FeedbackLevel) = messenger.notify(context, message, level, waitsForUnlock = true)

    AppCard(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(Icons.Default.Layers, contentDescription = null, tint = AppColors.primary, modifier = Modifier.size(18.dp))
                Text("Docker Compose Stacks", style = MaterialTheme.typography.titleMedium, color = AppColors.textPrimary)
            }
            OutlinedButton(
                onClick = { state.scanStacks(node, ::report) },
                enabled = !isScanning,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
            ) {
                if (isScanning) {
                    CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(6.dp))
                    Text("Scanning…", fontSize = 12.sp)
                } else {
                    Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(14.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(if (hasScanned) "Refresh" else "Scan Stacks", fontSize = 12.sp)
                }
            }
        }

        if (!hasScanned && !isScanning) {
            Spacer(Modifier.height(6.dp))
            Text(
                text = "Tap Scan Stacks to inspect Compose projects and run Pull, Restart, or Live Logs.",
                style = MaterialTheme.typography.bodySmall,
                color = AppColors.textSecondary
            )
        } else if (hasScanned && stacks.isEmpty()) {
            Spacer(Modifier.height(6.dp))
            Text(
                text = "No active Docker Compose projects reported on ${node.hostname}.",
                style = MaterialTheme.typography.bodySmall,
                color = AppColors.textMuted
            )
        } else {
            stacks.forEachIndexed { idx, stack ->
                if (idx > 0) {
                    Spacer(Modifier.height(Spacing.sm))
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                }
                Spacer(Modifier.height(Spacing.sm))
                val isBusy = busyStackName == stack.name
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stack.name,
                                style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace, fontWeight = FontWeight.SemiBold),
                                color = AppColors.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = stack.status,
                                style = MaterialTheme.typography.labelSmall,
                                color = if (stack.status.contains("running", ignoreCase = true)) AppColors.success else AppColors.warning
                            )
                        }
                        if (isBusy) {
                            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        OutlinedButton(
                            onClick = {
                                pendingAction = ComposeAction(stack, "Pull & Up", DockerComposeCommandBuilder.buildPullAndUpCommand(stack), "Downloads newer images and starts the containers again with them. It goes on when you close this page, but keep the app open until it is done.")
                            },
                            enabled = busyStackName == null,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Default.CloudDownload, contentDescription = null, modifier = Modifier.size(14.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Pull+Up", fontSize = 12.sp, maxLines = 1)
                        }
                        OutlinedButton(
                            onClick = {
                                pendingAction = ComposeAction(stack, "Restart", DockerComposeCommandBuilder.buildRestartCommand(stack), "Restarts all its containers.")
                            },
                            enabled = busyStackName == null,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Default.RestartAlt, contentDescription = null, modifier = Modifier.size(14.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Restart", fontSize = 12.sp, maxLines = 1)
                        }
                        OutlinedButton(
                            onClick = { logStack = stack },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Default.Description, contentDescription = null, modifier = Modifier.size(14.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Logs", fontSize = 12.sp, maxLines = 1)
                        }
                    }
                }
            }
        }
    }

    pendingAction?.let { action ->
        ConfirmActionDialog(
            title = "${action.label} ${action.stack.name}?",
            message = "${action.effect} Its services on ${node.hostname} are not available meanwhile.",
            confirmLabel = action.label,
            onConfirm = {
                pendingAction = null
                state.runStackAction(node, action.stack, action.label, action.command, ::report)
            },
            onDismiss = { pendingAction = null }
        )
    }

    logStack?.let { activeStack ->
        LiveLogSheet(
            node = node,
            title = "Compose · ${activeStack.name}",
            subtitle = "${node.hostname} · docker compose logs -f",
            command = DockerComposeCommandBuilder.buildLogsCommand(activeStack),
            onDismiss = { logStack = null }
        )
    }
}
