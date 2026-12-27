package com.opsdeck.app.ui.components

import com.opsdeck.app.model.AppContainer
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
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
import com.opsdeck.app.ui.theme.AppColors
import com.opsdeck.app.ui.theme.Spacing
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** A change to a running stack that waits for the user to confirm it. */
private class ComposeAction(val stack: ComposeStackInfo, val label: String, val command: String, val effect: String)

/**
 * Interactive Docker Compose stack controller mounted inside [NodeDetailSheet].
 * Discovers Compose projects via `docker compose ls` and provides 1-tap Pull & Up,
 * Restart, and Live Logs streaming without opening a terminal.
 */
@Composable
fun DockerComposeCard(
    node: FleetNode,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val sshSession = remember(context) { AppContainer.get(context).sshSession }
    val scope = rememberCoroutineScope()
    val messenger = LocalAppMessenger.current
    var stacks by remember(node.hostname) { mutableStateOf<List<ComposeStackInfo>>(emptyList()) }
    var hasScanned by remember(node.hostname) { mutableStateOf(false) }
    var isScanning by remember(node.hostname) { mutableStateOf(false) }
    var busyStackName by remember(node.hostname) { mutableStateOf<String?>(null) }
    var pendingAction by remember(node.hostname) { mutableStateOf<ComposeAction?>(null) }
    var logStack by remember(node.hostname) { mutableStateOf<ComposeStackInfo?>(null) }

    fun scanStacks() {
        if (isScanning) return
        isScanning = true
        scope.launch {
            try {
                val out = sshSession.executeCommand(
                    node = node,
                    command = DockerComposeCommandBuilder.LIST_STACKS_COMMAND,
                    timeoutMs = 10_000L,
                    context = context.applicationContext ?: context
                )
                if (out.trimStart().startsWith("ERROR:", ignoreCase = true)) {
                    // SSH/command failure: say so instead of claiming there are no projects
                    messenger.notify(context, "Compose scan failed: ${out.trim().removePrefix("ERROR:").trim().take(160)}", FeedbackLevel.ERROR)
                } else {
                    stacks = DockerComposeCommandBuilder.parseStacks(out)
                    hasScanned = true
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                messenger.notify(context, "Compose scan failed: ${e.localizedMessage ?: "SSH error"}", FeedbackLevel.ERROR)
            } finally {
                isScanning = false
            }
        }
    }

    fun runStackAction(stack: ComposeStackInfo, actionLabel: String, command: String) {
        if (busyStackName != null) return
        busyStackName = stack.name
        scope.launch {
            try {
                val res = sshSession.executeCommandTyped(
                    node = node,
                    command = command,
                    timeoutMs = 600_000L,
                    context = context.applicationContext ?: context
                )
                if (res.isSuccess) {
                    messenger.notify(context, "$actionLabel completed for ${stack.name}", FeedbackLevel.SUCCESS)
                    scanStacks()
                } else {
                    messenger.notify(
                        context,
                        "$actionLabel failed (${stack.name}): ${(res.error ?: res.stderr.ifBlank { res.stdout }).take(100)}",
                        FeedbackLevel.ERROR
                    )
                }
            } finally {
                busyStackName = null
            }
        }
    }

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
                onClick = { scanStacks() },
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
                                pendingAction = ComposeAction(stack, "Pull & Up", DockerComposeCommandBuilder.buildPullAndUpCommand(stack), "Downloads newer images and starts the containers again with them. Keep this page open until it is done.")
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
                runStackAction(action.stack, action.label, action.command)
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
