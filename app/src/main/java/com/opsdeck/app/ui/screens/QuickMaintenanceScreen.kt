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
import androidx.compose.material.icons.filled.Clear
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
import com.opsdeck.app.model.SshCommandCatalog
import com.opsdeck.app.ui.components.AppCard
import com.opsdeck.app.ui.components.ConfirmActionDialog
import com.opsdeck.app.ui.components.EmptyState
import com.opsdeck.app.ui.components.ErrorBoundaryBanner
import com.opsdeck.app.ui.components.FeedbackLevel
import com.opsdeck.app.ui.components.FleetSnippetsCard
import com.opsdeck.app.ui.components.LocalAppMessenger
import com.opsdeck.app.ui.components.NavRow
import com.opsdeck.app.ui.components.NodePickerSheet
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
    var pendingRestart by remember { mutableStateOf<Pair<String, String>?>(null) }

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

    fun runMaintenanceCommand(actionName: String, command: String) {
        maintenanceViewModel.runMaintenanceCommand(
            node = selectedNode,
            actionName = actionName,
            command = command,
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
        val command = action.command
        when {
            command == null -> checkAiServicesStatus()
            action.disruptive -> pendingRestart = action.label to command
            else -> runMaintenanceCommand(action.label, command)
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
                                iconTint = if (action.disruptive) AppColors.warning else AppColors.primary,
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

    pendingRestart?.let { (label, command) ->
        ConfirmActionDialog(
            title = "$label on ${selectedNode.hostname}?",
            message = "Requests going through this service will fail while it restarts (usually a few seconds).",
            confirmLabel = "Restart",
            destructive = false,
            onConfirm = { runMaintenanceCommand(label, command) },
            onDismiss = { pendingRestart = null }
        )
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

internal data class MaintenanceAction(
    val label: String,
    val icon: ImageVector,
    val command: String?,
    val group: TaskGroup,
    val hint: String = "",
    val supported: Boolean = true,
    val disruptive: Boolean = false
)

internal fun buildMaintenanceCatalog(caps: NodeCapabilities): List<MaintenanceAction> = listOf(
    // Universal system diagnostics
    MaintenanceAction(
        label = "Open ports",
        group = TaskGroup.CHECK,
        hint = "What listens on the network",
        icon = Icons.Default.Router,
        command = "sudo -n ss -tulpn 2>/dev/null || ss -tulpn 2>/dev/null || sudo -n netstat -tulpn 2>/dev/null || netstat -tulpn 2>/dev/null",
        supported = caps.supportsSsh
    ),
    MaintenanceAction(
        label = "Load",
        group = TaskGroup.CHECK,
        hint = "CPU, memory and disk right now",
        icon = Icons.Default.Speed,
        command = "(top -b -n 1 2>/dev/null | head -n 12 || uptime); echo ''; (free -m 2>/dev/null || true); echo ''; df -h /",
        supported = caps.supportsSsh
    ),
    MaintenanceAction(
        label = "Disk usage",
        group = TaskGroup.CHECK,
        hint = "What takes up the space",
        icon = Icons.Default.Storage,
        command = SshCommandCatalog.DISK_USAGE,
        supported = caps.supportsSsh
    ),
    MaintenanceAction(
        label = "Failed services",
        group = TaskGroup.CHECK,
        hint = "System services that crashed",
        icon = Icons.Default.Warning,
        command = SshCommandCatalog.processesOrFailedUnits(true),
        supported = caps.hasSystemd
    ),
    MaintenanceAction(
        label = "Tailscale",
        group = TaskGroup.CHECK,
        hint = "Which devices this node can reach",
        icon = Icons.Default.Hub,
        command = SshCommandCatalog.TAILSCALE_STATUS,
        supported = caps.hasTailscale
    ),
    MaintenanceAction(
        label = "Firewall",
        group = TaskGroup.CHECK,
        hint = "Status and rules of UFW",
        icon = Icons.Default.Shield,
        command = SshCommandCatalog.UFW_STATUS,
        supported = caps.hasUfwFirewall
    ),
    MaintenanceAction(
        label = "Clear memory cache",
        group = TaskGroup.REPAIR,
        hint = "Frees cached memory; programs keep running",
        icon = Icons.Default.CleaningServices,
        command = SshCommandCatalog.CLEAR_KERNEL_CACHE,
        supported = caps.supportsSsh
    ),
    // Docker
    MaintenanceAction(
        label = "Containers",
        group = TaskGroup.CHECK,
        hint = "All Docker containers and their state",
        icon = Icons.Default.ViewInAr,
        command = "sudo -n docker ps -a 2>/dev/null || docker ps -a 2>/dev/null || sudo -n /usr/local/bin/docker ps -a 2>/dev/null || /usr/local/bin/docker ps -a",
        supported = caps.hasDocker
    ),
    // Xray / VLESS Proxy
    MaintenanceAction(
        label = "Server state",
        group = TaskGroup.PROXY,
        hint = "System, clock, Xray and traffic used",
        icon = Icons.Default.Radar,
        command = "echo '=== OS & BBR ==='; (. /etc/os-release 2>/dev/null && echo \"\$PRETTY_NAME\") || uname -a; sysctl -n net.ipv4.tcp_congestion_control net.core.default_qdisc 2>/dev/null; echo '=== NTP ==='; timedatectl status 2>/dev/null | grep -E 'System clock|NTP service' || true; echo '=== XRAY (SYSTEMD / DOCKER) ==='; systemctl is-active xray 2>/dev/null || true; (sudo -n docker ps --filter name=xray --format 'DOCKER: {{.Names}} {{.Status}} ({{.Ports}})' 2>/dev/null || docker ps --filter name=xray --format 'DOCKER: {{.Names}} {{.Status}} ({{.Ports}})' 2>/dev/null || true); echo '=== TRAFFIC / VNSTAT ==='; (vnstat -m 2>/dev/null | tail -n 6 || true)",
        supported = caps.hasXrayProxy
    ),
    MaintenanceAction(
        label = "Xray log",
        group = TaskGroup.PROXY,
        hint = "The latest lines",
        icon = Icons.Default.Description,
        command = SshCommandCatalog.XRAY_LOGS,
        supported = caps.hasXrayProxy
    ),
    MaintenanceAction(
        label = "Restart Xray",
        group = TaskGroup.PROXY,
        hint = "Connected VPN clients drop for a moment",
        icon = Icons.Default.RestartAlt,
        command = SshCommandCatalog.RESTART_XRAY,
        supported = caps.hasXrayProxy,
        disruptive = true
    ),
    // AI Services (Ollama / LiteLLM hosts)
    MaintenanceAction(
        label = "AI services",
        group = TaskGroup.AI,
        hint = "Is LiteLLM or Ollama running?",
        icon = Icons.Default.AutoAwesome,
        command = null,
        supported = caps.hasAiServices
    ),
    MaintenanceAction(
        label = "Ollama models",
        group = TaskGroup.AI,
        hint = "Models installed on this node",
        icon = Icons.Default.AutoAwesome,
        command = SshCommandCatalog.OLLAMA_MODELS,
        supported = caps.hasOllama
    ),
    MaintenanceAction(
        label = "Restart Ollama",
        group = TaskGroup.AI,
        hint = "Running requests are cut off",
        icon = Icons.Default.RestartAlt,
        command = SshCommandCatalog.RESTART_OLLAMA,
        supported = caps.hasOllama,
        disruptive = true
    ),
    MaintenanceAction(
        label = "LiteLLM log",
        group = TaskGroup.AI,
        hint = "The latest lines",
        icon = Icons.Default.Description,
        command = SshCommandCatalog.LITELLM_LOGS,
        supported = caps.hasLiteLlm
    ),
    MaintenanceAction(
        label = "Restart LiteLLM",
        group = TaskGroup.AI,
        hint = "Running requests are cut off",
        icon = Icons.Default.RestartAlt,
        command = SshCommandCatalog.RESTART_LITELLM,
        supported = caps.hasLiteLlm,
        disruptive = true
    ),
    // TLS certificates (certbot)
    MaintenanceAction(
        label = "Certificates",
        group = TaskGroup.CERTS,
        hint = "What is installed and when it expires",
        icon = Icons.Default.Security,
        command = SshCommandCatalog.CERT_STATUS,
        supported = caps.hasCertbot
    ),
    MaintenanceAction(
        label = "Renew certificates",
        group = TaskGroup.CERTS,
        hint = "Renews those that expire soon",
        icon = Icons.Default.Sync,
        command = SshCommandCatalog.RENEW_CERTS,
        supported = caps.hasCertbot
    ),
    // Tailscale Relay / DERP / Exit Node
    MaintenanceAction(
        label = "Tailscale relay",
        group = TaskGroup.CHECK,
        hint = "Relay and exit node state",
        icon = Icons.Default.Hub,
        command = SshCommandCatalog.TAILSCALE_RELAY_STATUS,
        supported = caps.hasTailscaleRelayOrDerp
    )
)
