package com.opsdeck.app.ui.screens

import androidx.compose.material.icons.filled.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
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
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.model.NodeCapabilities
import com.opsdeck.app.model.SshCommandCatalog
import com.opsdeck.app.ui.components.AppCard
import com.opsdeck.app.ui.components.ConfirmActionDialog
import com.opsdeck.app.ui.components.ErrorBoundaryBanner
import com.opsdeck.app.ui.components.FeedbackLevel
import com.opsdeck.app.ui.components.LocalAppMessenger
import com.opsdeck.app.ui.components.SectionHeader
import com.opsdeck.app.ui.components.ShareUtils
import com.opsdeck.app.ui.components.StatusChip
import com.opsdeck.app.ui.components.StatusDot
import com.opsdeck.app.ui.components.StatusLevel
import com.opsdeck.app.ui.components.healthLevel
import com.opsdeck.app.ui.components.notify
import com.opsdeck.app.ui.components.rememberErrorBoundary
import com.opsdeck.app.ui.components.softTint
import com.opsdeck.app.ui.theme.AppColors
import com.opsdeck.app.ui.theme.AppTextStyles
import com.opsdeck.app.ui.theme.DarkAppPalette

@OptIn(ExperimentalMaterial3Api::class)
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
        com.opsdeck.app.ui.components.EmptyState(
            icon = androidx.compose.material.icons.Icons.Filled.Build,
            title = "No servers yet",
            message = "Add a host on the Nodes tab or import a configuration in Settings.",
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
    var isExpanded by remember { mutableStateOf(false) }
    var showUnavailableActions by rememberSaveable { mutableStateOf(false) }

    val isExecuting = uiState.isExecuting
    val activeActionName = uiState.activeActionName
    val maintenanceOutput = uiState.outputFor(selectedNode.hostname)
    val lastResult = uiState.lastResultFor(selectedNode.hostname)

    val outputScrollState = rememberScrollState()
    LaunchedEffect(maintenanceOutput) {
        outputScrollState.animateScrollTo(outputScrollState.maxValue)
    }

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

    val allCatalogActions = remember(caps) { buildMaintenanceCatalog(caps) }
    val supportedActions = remember(allCatalogActions) { allCatalogActions.filter { it.supported } }
    val unsupportedActions = remember(allCatalogActions) { allCatalogActions.filter { !it.supported } }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item(key = "error_banner") {
            ErrorBoundaryBanner(controller = errorBoundary)
        }

        // Target Server Selector Dropdown
        item(key = "server_selector") {
            AppCard {
                SectionHeader(
                    title = "Target server",
                    subtitle = "Commands run over SSH as ${selectedNode.sshUser} · ${selectedNode.roles.joinToString(", ").ifBlank { selectedNode.provider }}"
                )
                Spacer(Modifier.height(10.dp))
                ExposedDropdownMenuBox(
                    expanded = isExpanded,
                    // Locked while an action runs: switching server mid-run used to drop the result and keep the spinner
                    onExpandedChange = { if (!isExecuting) isExpanded = !isExpanded },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    OutlinedTextField(
                        value = "${selectedNode.hostname} · ${selectedNode.regionDisplayName}",
                        onValueChange = {},
                        readOnly = true,
                        singleLine = true,
                        label = { Text("Server") },
                        leadingIcon = { StatusDot(level = selectedNode.healthLevel()) },
                        trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = isExpanded) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable)
                    )
                    ExposedDropdownMenu(
                        expanded = isExpanded,
                        onDismissRequest = { isExpanded = false }
                    ) {
                        nodes.forEach { node ->
                            DropdownMenuItem(
                                text = { Text("${node.hostname} (${node.regionShortCode} · ${node.tailscaleIp})") },
                                leadingIcon = { StatusDot(level = node.healthLevel()) },
                                onClick = {
                                    selectedHostname = node.hostname
                                    isExpanded = false
                                }
                            )
                        }
                    }
                }
            }
        }

        item(key = "one_tap_actions") {
            AppCard {
                SectionHeader(
                    title = "One-tap actions",
                    subtitle = "${supportedActions.size} available on ${selectedNode.hostname}",
                    action = {
                        if (isExecuting) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                Text(text = activeActionName ?: "Running…", style = MaterialTheme.typography.labelMedium, color = AppColors.primary)
                            }
                        } else if (unsupportedActions.isNotEmpty()) {
                            TextButton(onClick = { showUnavailableActions = !showUnavailableActions }) {
                                Text(
                                    text = if (showUnavailableActions) "Hide N/A" else "${unsupportedActions.size} N/A",
                                    style = MaterialTheme.typography.labelMedium
                                )
                            }
                        }
                    }
                )
                Spacer(Modifier.height(10.dp))
                supportedActions.chunked(2).forEach { row ->
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        row.forEach { action ->
                            FilledTonalButton(
                                onClick = {
                                    val command = action.command
                                    when {
                                        command == null -> checkAiServicesStatus()
                                        action.disruptive -> pendingRestart = action.label to command
                                        else -> runMaintenanceCommand(action.label, command)
                                    }
                                },
                                enabled = !isExecuting,
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 52.dp),
                                colors = if (action.disruptive) {
                                    ButtonDefaults.filledTonalButtonColors(containerColor = AppColors.warning.softTint(), contentColor = AppColors.warning)
                                } else {
                                    ButtonDefaults.filledTonalButtonColors()
                                }
                            ) {
                                Icon(imageVector = action.icon, contentDescription = null, modifier = Modifier.size(18.dp))
                                Text(text = action.label, modifier = Modifier.padding(start = 6.dp), maxLines = 2, textAlign = TextAlign.Center)
                            }
                        }
                        if (row.size == 1) {
                            Spacer(modifier = Modifier.weight(1f))
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                }

                if (showUnavailableActions && unsupportedActions.isNotEmpty()) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "Not installed on ${selectedNode.hostname}",
                        style = MaterialTheme.typography.labelSmall,
                        color = AppColors.textMuted
                    )
                    Spacer(Modifier.height(6.dp))
                    unsupportedActions.chunked(2).forEach { row ->
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            row.forEach { action ->
                                OutlinedButton(
                                    onClick = {},
                                    enabled = false,
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 44.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Close,
                                        contentDescription = "Unavailable",
                                        modifier = Modifier.size(15.dp),
                                        tint = AppColors.textMuted
                                    )
                                    Text(
                                        text = action.label,
                                        modifier = Modifier.padding(start = 4.dp),
                                        maxLines = 1,
                                        textAlign = TextAlign.Center,
                                        color = AppColors.textMuted
                                    )
                                }
                            }
                            if (row.size == 1) {
                                Spacer(modifier = Modifier.weight(1f))
                            }
                        }
                        Spacer(Modifier.height(6.dp))
                    }
                }

                OutlinedButton(
                    onClick = { onOpenDiagnosticsForNode?.invoke(selectedNode) ?: onOpenDiagnostics() },
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                ) {
                    Icon(imageVector = Icons.Default.Radar, contentDescription = null, modifier = Modifier.size(18.dp))
                    Text(text = "Network diagnostics", modifier = Modifier.padding(start = 6.dp))
                }
            }
        }

        item(key = "fleet_snippets") {
            com.opsdeck.app.ui.components.FleetSnippetsCard(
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

        // Scrollable Terminal Output View
        item(key = "output_console") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(300.dp)
                    .background(AppColors.terminalBackground, MaterialTheme.shapes.large)
                    .padding(12.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = "Output",
                        style = MaterialTheme.typography.labelLarge,
                        color = DarkAppPalette.textSecondary,
                        modifier = Modifier.weight(1f)
                    )
                    if (isExecuting) {
                        TextButton(
                            onClick = {
                                maintenanceViewModel.cancelActiveAction(selectedNode.hostname)
                            }
                        ) {
                            Text("Cancel", color = AppColors.danger)
                        }
                    }
                    lastResult?.let { result ->
                        StatusChip(
                            text = if (result.isSuccess) "Exit 0" else "Failed",
                            level = if (result.isSuccess) StatusLevel.OK else StatusLevel.CRITICAL
                        )
                    }
                    IconButton(
                        onClick = {
                            ShareUtils.copyToClipboard(context, maintenanceOutput, "Maintenance Output", showLegacyToast = false)
                            messenger.notify(context, "Output copied", FeedbackLevel.SUCCESS)
                        },
                        enabled = maintenanceOutput.isNotEmpty()
                    ) {
                        Icon(imageVector = Icons.Default.ContentCopy, contentDescription = "Copy output", tint = DarkAppPalette.textSecondary)
                    }
                    IconButton(
                        onClick = {
                            maintenanceViewModel.clearOutput(selectedNode.hostname)
                        },
                        enabled = maintenanceOutput.isNotEmpty()
                    ) {
                        Icon(imageVector = Icons.Default.Clear, contentDescription = "Clear output", tint = DarkAppPalette.textSecondary)
                    }
                }
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(outputScrollState)
                ) {
                    Text(
                        text = maintenanceOutput.ifEmpty { "Pick a server and an action above to run a real SSH diagnostic." },
                        style = AppTextStyles.mono,
                        color = if (maintenanceOutput.isEmpty()) DarkAppPalette.textMuted else DarkAppPalette.terminalText
                    )
                }
            }
        }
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

internal data class MaintenanceAction(
    val label: String,
    val icon: ImageVector,
    val command: String?,
    val supported: Boolean = true,
    val disruptive: Boolean = false
)

internal fun buildMaintenanceCatalog(caps: NodeCapabilities): List<MaintenanceAction> = listOf(
    // Universal system diagnostics
    MaintenanceAction(
        label = "Open ports",
        icon = Icons.Default.Router,
        command = "sudo -n ss -tulpn 2>/dev/null || ss -tulpn 2>/dev/null || sudo -n netstat -tulpn 2>/dev/null || netstat -tulpn 2>/dev/null",
        supported = caps.supportsSsh
    ),
    MaintenanceAction(
        label = "CPU / RAM / disk",
        icon = Icons.Default.Speed,
        command = "(top -b -n 1 2>/dev/null | head -n 12 || uptime); echo ''; (free -m 2>/dev/null || true); echo ''; df -h /",
        supported = caps.supportsSsh
    ),
    MaintenanceAction(
        label = "Disk breakdown",
        icon = Icons.Default.Storage,
        command = SshCommandCatalog.DISK_USAGE,
        supported = caps.supportsSsh
    ),
    MaintenanceAction(
        label = "Failed units",
        icon = Icons.Default.Warning,
        command = SshCommandCatalog.processesOrFailedUnits(true),
        supported = caps.hasSystemd
    ),
    MaintenanceAction(
        label = "Tailscale status",
        icon = Icons.Default.Hub,
        command = SshCommandCatalog.TAILSCALE_STATUS,
        supported = caps.hasTailscale
    ),
    MaintenanceAction(
        label = "Firewall (UFW)",
        icon = Icons.Default.Shield,
        command = SshCommandCatalog.UFW_STATUS,
        supported = caps.hasUfwFirewall
    ),
    MaintenanceAction(
        label = "Clear RAM cache",
        icon = Icons.Default.CleaningServices,
        command = SshCommandCatalog.CLEAR_KERNEL_CACHE,
        supported = caps.supportsSsh
    ),
    // Docker
    MaintenanceAction(
        label = "Containers",
        icon = Icons.Default.ViewInAr,
        command = "sudo -n docker ps -a 2>/dev/null || docker ps -a 2>/dev/null || sudo -n /usr/local/bin/docker ps -a 2>/dev/null || /usr/local/bin/docker ps -a",
        supported = caps.hasDocker
    ),
    // Xray / VLESS Proxy
    MaintenanceAction(
        label = "VLESS / Egress",
        icon = Icons.Default.Radar,
        command = "echo '=== OS & BBR ==='; (. /etc/os-release 2>/dev/null && echo \"\$PRETTY_NAME\") || uname -a; sysctl -n net.ipv4.tcp_congestion_control net.core.default_qdisc 2>/dev/null; echo '=== NTP ==='; timedatectl status 2>/dev/null | grep -E 'System clock|NTP service' || true; echo '=== XRAY (SYSTEMD / DOCKER) ==='; sudo -n systemctl is-active xray 2>/dev/null || true; (sudo -n docker ps --filter name=xray --format 'DOCKER: {{.Names}} {{.Status}} ({{.Ports}})' 2>/dev/null || docker ps --filter name=xray --format 'DOCKER: {{.Names}} {{.Status}} ({{.Ports}})' 2>/dev/null || true); echo '=== TRAFFIC / VNSTAT ==='; (vnstat -m 2>/dev/null | tail -n 6 || true)",
        supported = caps.hasXrayProxy
    ),
    MaintenanceAction(
        label = "Xray logs",
        icon = Icons.Default.Description,
        command = SshCommandCatalog.XRAY_LOGS,
        supported = caps.hasXrayProxy
    ),
    MaintenanceAction(
        label = "Restart Xray",
        icon = Icons.Default.RestartAlt,
        command = SshCommandCatalog.RESTART_XRAY,
        supported = caps.hasXrayProxy,
        disruptive = true
    ),
    // AI Services (Ollama / LiteLLM hosts)
    MaintenanceAction(
        label = "AI health",
        icon = Icons.Default.AutoAwesome,
        command = null,
        supported = caps.hasAiServices
    ),
    MaintenanceAction(
        label = "Ollama models",
        icon = Icons.Default.AutoAwesome,
        command = SshCommandCatalog.OLLAMA_MODELS,
        supported = caps.hasOllama
    ),
    MaintenanceAction(
        label = "Restart Ollama",
        icon = Icons.Default.RestartAlt,
        command = SshCommandCatalog.RESTART_OLLAMA,
        supported = caps.hasOllama,
        disruptive = true
    ),
    MaintenanceAction(
        label = "LiteLLM logs",
        icon = Icons.Default.Description,
        command = SshCommandCatalog.LITELLM_LOGS,
        supported = caps.hasLiteLlm
    ),
    MaintenanceAction(
        label = "Restart LiteLLM",
        icon = Icons.Default.RestartAlt,
        command = SshCommandCatalog.RESTART_LITELLM,
        supported = caps.hasLiteLlm,
        disruptive = true
    ),
    // TLS certificates (certbot)
    MaintenanceAction(
        label = "Certificates",
        icon = Icons.Default.Security,
        command = SshCommandCatalog.CERT_STATUS,
        supported = caps.hasCertbot
    ),
    MaintenanceAction(
        label = "Renew certs",
        icon = Icons.Default.Sync,
        command = SshCommandCatalog.RENEW_CERTS,
        supported = caps.hasCertbot
    ),
    // Tailscale Relay / DERP / Exit Node
    MaintenanceAction(
        label = "Relay / DERP",
        icon = Icons.Default.Hub,
        command = SshCommandCatalog.TAILSCALE_RELAY_STATUS,
        supported = caps.hasTailscaleRelayOrDerp
    )
)
