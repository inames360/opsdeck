package com.opsdeck.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.CleaningServices
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.Radar
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Router
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.ViewInAr
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.model.NodeCapabilities
import com.opsdeck.app.ops.ServerTask
import com.opsdeck.app.ui.components.AppCard
import com.opsdeck.app.ui.components.EmptyState
import com.opsdeck.app.ui.components.ErrorBoundaryBanner
import com.opsdeck.app.ui.components.FeedbackLevel
import com.opsdeck.app.ui.components.FleetSnippetsCard
import com.opsdeck.app.ui.components.LocalAppMessenger
import com.opsdeck.app.ui.components.NavRow
import com.opsdeck.app.ui.components.NodePickerSheet
import com.opsdeck.app.ui.components.ServerTaskQuestion
import com.opsdeck.app.ui.components.SettingsGroup
import com.opsdeck.app.ui.components.ShareUtils
import com.opsdeck.app.ui.components.StatusDot
import com.opsdeck.app.ui.components.healthLevel
import com.opsdeck.app.ui.components.notify
import com.opsdeck.app.ui.components.rememberErrorBoundary
import com.opsdeck.app.ui.theme.AppColors
import com.opsdeck.app.ui.theme.AppTextStyles
import com.opsdeck.app.ui.theme.DarkAppPalette

@Composable
fun QuickMaintenanceScreen(
    nodes: List<FleetNode>,
    modifier: Modifier = Modifier,
    onOpenDiagnostics: () -> Unit = {},
    onOpenDiagnosticsForNode: ((FleetNode) -> Unit)? = null,
    maintenanceViewModel: MaintenanceViewModel = viewModel()
) {
    val context = LocalContext.current
    val errorBoundary = rememberErrorBoundary()
    val messenger = LocalAppMessenger.current
    val uiState by maintenanceViewModel.uiState.collectAsStateWithLifecycle()
    var pendingQuestion by remember { mutableStateOf<ServerTask?>(null) }

    val fallbackNode = remember(nodes) { maintenanceViewModel.initialFallbackNode(nodes) }
    if (fallbackNode == null) {
        // Empty fleet (fresh public install without nodes, or a Replace import): nothing to maintain yet
        EmptyState(
            icon = Icons.Default.Build,
            title = "No nodes yet",
            message = "Add a node on the Nodes tab, or import a configuration in Settings.",
            modifier = modifier
        )
        return
    }
    var selectedHostname by rememberSaveable {
        mutableStateOf((nodes.firstOrNull() ?: fallbackNode).hostname)
    }
    val selectedNode = remember(nodes, selectedHostname) {
        nodes.find { it.hostname.equals(selectedHostname, ignoreCase = true) }
            ?: nodes.firstOrNull()
            ?: fallbackNode
    }
    val caps = remember(selectedNode) { NodeCapabilities.forNode(selectedNode) }
    var isPickingNode by rememberSaveable { mutableStateOf(false) }

    val isExecuting = uiState.isExecuting
    val activeActionName = uiState.activeActionName
    val maintenanceOutput = uiState.outputFor(selectedNode.hostname)
    val lastResult = uiState.lastResultFor(selectedNode.hostname)

    fun runTask(task: ServerTask) {
        maintenanceViewModel.runTask(
            node = selectedNode,
            task = task,
            onClearError = { errorBoundary.clear() },
            onError = { errorBoundary.reportError(it) }
        )
    }

    fun checkAiServicesStatus() {
        maintenanceViewModel.checkAiServicesStatus(
            node = selectedNode,
            caps = caps,
            onClearError = { errorBoundary.clear() },
            onError = { errorBoundary.reportError(it) }
        )
    }

    val catalog = remember(caps) { buildMaintenanceCatalog(caps) }
    // "Check" always shows: network diagnostics work without any task
    val groups = remember(catalog) {
        (mapOf(TaskGroup.CHECK to emptyList<MaintenanceAction>()) + catalog.filter { it.supported }.groupBy { it.group }).toSortedMap()
    }
    val unsupported = remember(catalog) { catalog.filter { !it.supported }.map { it.label }.distinct() }
    val listState = rememberLazyListState()
    // The result shows at the top, so that is where to look as soon as a task starts
    var seenTasks by remember { mutableStateOf(uiState.startedTasks) }
    LaunchedEffect(uiState.startedTasks) {
        if (uiState.startedTasks != seenTasks) {
            seenTasks = uiState.startedTasks
            listState.animateScrollToItem(0)
        }
    }

    fun run(action: MaintenanceAction) {
        val task = action.task
        when {
            task == null -> checkAiServicesStatus()
            task.question != null -> pendingQuestion = task
            else -> runTask(task)
        }
    }

    // Above the list, so a failure is seen wherever the list is scrolled to
    Column(modifier = modifier.fillMaxSize()) {
        ErrorBoundaryBanner(controller = errorBoundary, modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp))
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxWidth().weight(1f),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item(key = "node") {
                AppCard(modifier = Modifier.fillMaxWidth(), contentPadding = PaddingValues(vertical = 4.dp)) {
                    NavRow(
                        title = "Node",
                        value = "${selectedNode.hostname} · ${selectedNode.regionDisplayName}",
                        leading = { StatusDot(level = selectedNode.healthLevel(), size = 12.dp) },
                        // Locked while a task runs: switching node then used to drop the result and keep the spinner
                        enabled = !isExecuting,
                        onClick = { isPickingNode = true }
                    )
                }
            }

            if (isExecuting || maintenanceOutput.isNotEmpty()) {
                item(key = "result") {
                    TaskResultCard(
                        title = activeActionName ?: lastResult?.actionName ?: "Result",
                        output = maintenanceOutput,
                        isRunning = isExecuting,
                        isSuccess = lastResult?.isSuccess,
                        onCancel = { maintenanceViewModel.cancelActiveAction(selectedNode.hostname) },
                        onCopy = {
                            ShareUtils.copyToClipboard(context, maintenanceOutput, "Maintenance Output", showLegacyToast = false)
                            messenger.notify(context, "Result copied", FeedbackLevel.SUCCESS)
                        },
                        onClose = { maintenanceViewModel.clearOutput(selectedNode.hostname) }
                    )
                }
            }

            groups.forEach { (group, actions) ->
                item(key = group.name) {
                    SettingsGroup(title = group.label) {
                        actions.forEach { action ->
                            NavRow(
                                title = action.label,
                                hint = action.hint,
                                icon = action.icon,
                                iconTint = if (action.task?.question != null) AppColors.warning else AppColors.primary,
                                showChevron = false,
                                enabled = !isExecuting,
                                onClick = { run(action) }
                            )
                        }
                        if (group == TaskGroup.CHECK) {
                            NavRow(
                                title = "Network diagnostics",
                                hint = "Find out why a connection to this node fails",
                                icon = Icons.Default.Radar,
                                onClick = { onOpenDiagnosticsForNode?.invoke(selectedNode) ?: onOpenDiagnostics() }
                            )
                        }
                    }
                }
            }

            if (unsupported.isNotEmpty()) {
                item(key = "unsupported") {
                    Text(
                        text = "Not available on this node: ${unsupported.joinToString(", ")}",
                        style = MaterialTheme.typography.bodySmall,
                        color = AppColors.textMuted,
                        modifier = Modifier.padding(horizontal = 4.dp)
                    )
                }
            }

            item(key = "fleet_snippets") {
                FleetSnippetsCard(
                    selectedNode = selectedNode,
                    allNodes = nodes,
                    isBusy = isExecuting,
                    onRunSnippet = { targets, snippet ->
                        maintenanceViewModel.runSnippet(
                            displayHost = selectedNode.hostname,
                            targets = targets,
                            snippet = snippet,
                            onClearError = { errorBoundary.clear() },
                            onError = { errorBoundary.reportError(it) }
                        )
                    }
                )
            }
        }
    }

    if (isPickingNode) {
        NodePickerSheet(
            title = "Which node?",
            nodes = nodes,
            onPick = {
                selectedHostname = it.hostname
                isPickingNode = false
            },
            onDismiss = { isPickingNode = false }
        )
    }

    pendingQuestion?.let { task ->
        ServerTaskQuestion(task, selectedNode.hostname, onConfirm = { runTask(task) }, onDismiss = { pendingQuestion = null })
    }
}

/** Sections of the task list, in the order they are shown. */
internal enum class TaskGroup(val label: String) {
    CHECK("Check"), PROXY("VPN server"), AI("AI"), CERTS("Certificates"), REPAIR("Clean up")
}

/** What a task printed. It follows the end of the text while the task runs. */
@Composable
internal fun TaskResultCard(
    title: String,
    output: String,
    isRunning: Boolean,
    isSuccess: Boolean?,
    onCancel: () -> Unit,
    onCopy: () -> Unit,
    onClose: () -> Unit
) {
    val scrollState = rememberScrollState()
    LaunchedEffect(output) { scrollState.animateScrollTo(scrollState.maxValue) }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(AppColors.terminalBackground, MaterialTheme.shapes.large)
            .padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = DarkAppPalette.textPrimary, modifier = Modifier.weight(1f))
            if (isRunning) {
                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = DarkAppPalette.primary)
                TextButton(onClick = onCancel) { Text("Cancel", color = DarkAppPalette.danger) }
            } else {
                if (isSuccess == false) Text("Failed", style = MaterialTheme.typography.labelLarge, color = DarkAppPalette.danger)
                IconButton(onClick = onCopy) {
                    Icon(Icons.Default.ContentCopy, contentDescription = "Copy the result", tint = DarkAppPalette.textSecondary, modifier = Modifier.size(20.dp))
                }
                IconButton(onClick = onClose) {
                    Icon(Icons.Default.Close, contentDescription = "Close the result", tint = DarkAppPalette.textSecondary, modifier = Modifier.size(20.dp))
                }
            }
        }
        Text(
            text = output,
            style = AppTextStyles.mono,
            color = DarkAppPalette.terminalText,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 320.dp)
                .verticalScroll(scrollState)
                .padding(end = 12.dp)
        )
    }
}

/** A [task] as this page shows it. Without one it is the check of the AI services, which asks more than one thing. */
internal class MaintenanceAction(
    val task: ServerTask?,
    val icon: ImageVector,
    val group: TaskGroup,
    val hint: String,
    val supported: Boolean,
    val label: String = task?.label.orEmpty()
)

internal fun buildMaintenanceCatalog(caps: NodeCapabilities): List<MaintenanceAction> = listOf(
    // Every server
    MaintenanceAction(ServerTask.OPEN_PORTS, Icons.Default.Router, TaskGroup.CHECK, "What listens on the network", caps.supportsSsh),
    MaintenanceAction(ServerTask.LOAD, Icons.Default.Speed, TaskGroup.CHECK, "CPU, memory and disk right now", caps.supportsSsh),
    MaintenanceAction(ServerTask.DISK_USAGE, Icons.Default.Storage, TaskGroup.CHECK, "What takes up the space", caps.supportsSsh),
    MaintenanceAction(ServerTask.FAILED_SERVICES, Icons.Default.Warning, TaskGroup.CHECK, "System services that crashed", caps.hasSystemd),
    MaintenanceAction(ServerTask.TAILSCALE_STATUS, Icons.Default.Hub, TaskGroup.CHECK, "Which devices this node can reach", caps.hasTailscale),
    MaintenanceAction(ServerTask.FIREWALL_STATUS, Icons.Default.Shield, TaskGroup.CHECK, "Status and rules of UFW", caps.hasUfwFirewall),
    MaintenanceAction(ServerTask.CLEAR_CACHE, Icons.Default.CleaningServices, TaskGroup.REPAIR, "Frees cached memory; programs keep running", caps.supportsSsh),
    MaintenanceAction(ServerTask.CONTAINERS, Icons.Default.ViewInAr, TaskGroup.CHECK, "All Docker containers and their state", caps.hasDocker),
    // VPN servers
    MaintenanceAction(ServerTask.VPN_SERVER_STATE, Icons.Default.Radar, TaskGroup.PROXY, "System, clock, Xray and traffic used", caps.hasXrayProxy),
    MaintenanceAction(ServerTask.XRAY_LOG, Icons.Default.Description, TaskGroup.PROXY, "The latest lines", caps.hasXrayProxy),
    MaintenanceAction(ServerTask.RESTART_XRAY, Icons.Default.RestartAlt, TaskGroup.PROXY, "Connected VPN clients drop for a moment", caps.hasXrayProxy),
    // AI
    MaintenanceAction(null, Icons.Default.AutoAwesome, TaskGroup.AI, "Is LiteLLM or Ollama running?", caps.hasAiServices, label = "AI services"),
    MaintenanceAction(ServerTask.OLLAMA_MODELS, Icons.Default.AutoAwesome, TaskGroup.AI, "Models installed on this node", caps.hasOllama),
    MaintenanceAction(ServerTask.RESTART_OLLAMA, Icons.Default.RestartAlt, TaskGroup.AI, "Running requests are cut off", caps.hasOllama),
    MaintenanceAction(ServerTask.LITELLM_LOG, Icons.Default.Description, TaskGroup.AI, "The latest lines", caps.hasLiteLlm),
    MaintenanceAction(ServerTask.RESTART_LITELLM, Icons.Default.RestartAlt, TaskGroup.AI, "Running requests are cut off", caps.hasLiteLlm),
    // Certificates (certbot)
    MaintenanceAction(ServerTask.CERTIFICATES, Icons.Default.Security, TaskGroup.CERTS, "What is installed and when it expires", caps.hasCertbot),
    MaintenanceAction(ServerTask.RENEW_CERTIFICATES, Icons.Default.Sync, TaskGroup.CERTS, "Renews those that expire soon", caps.hasCertbot),
    MaintenanceAction(ServerTask.TAILSCALE_RELAY, Icons.Default.Hub, TaskGroup.CHECK, "Relay and exit node state", caps.hasTailscaleRelayOrDerp)
)
