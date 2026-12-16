package com.opsdeck.app.ui.screens

import com.opsdeck.app.model.AppContainer
import com.opsdeck.app.model.SshCommands
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Lan
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SearchOff
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.ViewInAr
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import com.opsdeck.app.model.AiGatewayStatus
import com.opsdeck.app.model.DockerContainer
import com.opsdeck.app.model.FleetNode
import androidx.compose.material.icons.filled.Shield
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.opsdeck.app.vpn.OpsDeckVpnService
import com.opsdeck.app.vpn.VpnConnectionState
import com.opsdeck.app.model.SslCertificateInfo
import com.opsdeck.app.ui.components.AiGatewayCard
import com.opsdeck.app.ui.components.AppCard
import com.opsdeck.app.ui.components.ConfirmActionDialog
import com.opsdeck.app.ui.components.ContainerLogsSheet
import com.opsdeck.app.ui.components.EmptyState
import com.opsdeck.app.ui.components.ErrorBoundaryBanner
import com.opsdeck.app.ui.components.FeedbackLevel
import com.opsdeck.app.ui.components.InfoLine
import com.opsdeck.app.ui.components.LocalAppMessenger
import com.opsdeck.app.ui.components.MetricTile
import com.opsdeck.app.ui.components.SectionHeader
import com.opsdeck.app.ui.components.SkeletonListCard
import com.opsdeck.app.ui.components.StatusChip
import com.opsdeck.app.ui.components.StatusLevel
import com.opsdeck.app.ui.components.notify
import com.opsdeck.app.ui.components.rememberErrorBoundary
import com.opsdeck.app.ui.theme.AppColors
import com.opsdeck.app.ui.theme.AppTextStyles
import kotlinx.coroutines.launch

@Composable
fun ServicesScreen(
    nodes: List<FleetNode>,
    modifier: Modifier = Modifier,
    aiGatewayStatus: AiGatewayStatus = AiGatewayStatus(),
    isRefreshingAi: Boolean = false,
    onRefreshAi: () -> Unit = {},
    onRefreshFleet: () -> Unit = {},
    isRefreshingFleet: Boolean = false,
    sslCerts: List<SslCertificateInfo> = emptyList(),
    onOpenSsl: () -> Unit = {},
    onOpenDns: () -> Unit = {},
    onOpenVpn: () -> Unit = {},
    onNodeUpdated: (FleetNode) -> Unit = {},
    actionScope: CoroutineScope = rememberCoroutineScope()
) {
    val messenger = LocalAppMessenger.current
    var pendingContainerAction by remember { mutableStateOf<Triple<FleetNode, DockerContainer, String>?>(null) }
    val context = LocalContext.current
    val sshSession = remember(context) { AppContainer.get(context).sshSession }
    val scope = actionScope
    val errorBoundary = rememberErrorBoundary()

    var searchQuery by rememberSaveable { mutableStateOf("") }
    var selectedCategory by rememberSaveable { mutableStateOf("All") }
    var activeLogsTarget by remember { mutableStateOf<Pair<FleetNode, DockerContainer>?>(null) }

    val categories = remember { listOf("All", "Docker", "Proxy", "AI & Relays", "Monitoring") }

    val allContainers = remember(nodes) {
        nodes.flatMap { node ->
            node.containers.map { container -> Pair(node, container) }
        }
    }
    // Optimistic statuses only bridge the gap until the next probe; re-keying drops them once real `docker ps` data lands
    val containerStatusMap = remember(allContainers) { mutableStateMapOf<String, String>() }
    val busyContainerKeys = remember { mutableStateListOf<String>() }
    val latestNodes by rememberUpdatedState(nodes)

    fun runContainerAction(node: FleetNode, container: DockerContainer, verb: String, pastTense: String, optimisticStatus: String) {
        val key = "${node.hostname}_${container.id}"
        if (key in busyContainerKeys) return
        busyContainerKeys.add(key)
        scope.launch {
            try {
                val cmd = buildDockerContainerActionCommand(verb, container.name)
                val result = sshSession.executeCommand(node, cmd, 15_000L, context)
                if (!result.startsWith("ERROR:")) {
                    containerStatusMap[key] = optimisticStatus
                    // Re-read the node at completion so telemetry that arrived during the action isn't reverted
                    val base = latestNodes.find { it.hostname == node.hostname } ?: node
                    val updatedContainers = base.containers.map { c ->
                        if (c.id == container.id || c.name == container.name) c.copy(status = optimisticStatus) else c
                    }
                    val runningCount = updatedContainers.count { c ->
                        c.status.contains("running", ignoreCase = true) || c.status.startsWith("Up", ignoreCase = true)
                    }
                    onNodeUpdated(
                        base.copy(
                            containers = updatedContainers,
                            resources = base.resources.copy(dockerContainers = runningCount)
                        )
                    )
                    messenger.notify(context, "$pastTense ${container.name} on ${node.hostname}", FeedbackLevel.SUCCESS)
                } else {
                    errorBoundary.reportMessage("Docker $verb failed on ${node.hostname}: $result")
                }
            } finally {
                busyContainerKeys.remove(key)
            }
        }
    }

    val allServices = remember(nodes) {
        nodes.flatMap { node ->
            node.services.map { service -> Pair(node, service) }
        }
    }

    val filteredContainers = remember(allContainers, selectedCategory, searchQuery) {
        allContainers.filter { (node, container) ->
            val matchesCategory = when (selectedCategory) {
                "All", "Docker" -> true
                "Proxy" -> container.name.contains("xray", ignoreCase = true) ||
                    container.name.contains("vless", ignoreCase = true) ||
                    container.name.contains("nginx", ignoreCase = true) ||
                    container.name.contains("derp", ignoreCase = true) ||
                    container.name.contains("tailscale", ignoreCase = true)
                "AI & Relays" -> container.name.contains("litellm", ignoreCase = true) ||
                    container.name.contains("ollama", ignoreCase = true) ||
                    container.name.contains("derp", ignoreCase = true) ||
                    container.name.contains("tailscale", ignoreCase = true)
                "Monitoring" -> MONITORING_TOKENS.any { container.name.contains(it, ignoreCase = true) }
                else -> true
            }
            val matchesSearch = searchQuery.isBlank() ||
                container.name.contains(searchQuery, ignoreCase = true) ||
                container.image.contains(searchQuery, ignoreCase = true) ||
                node.hostname.contains(searchQuery, ignoreCase = true) ||
                container.ports.contains(searchQuery, ignoreCase = true)

            matchesCategory && matchesSearch
        }
    }

    val filteredServices = remember(allServices, selectedCategory, searchQuery) {
        allServices.filter { (node, service) ->
            val matchesCategory = when (selectedCategory) {
                "All" -> true
                "Docker" -> false // Hide systemd daemons when specifically filtering by Docker containers
                "Proxy" -> service.name.contains("xray", ignoreCase = true) ||
                    service.name.contains("vless", ignoreCase = true) ||
                    service.name.contains("nginx", ignoreCase = true) ||
                    service.name.contains("derp", ignoreCase = true) ||
                    service.name.contains("tailscaled", ignoreCase = true)
                "AI & Relays" -> service.name.contains("litellm", ignoreCase = true) ||
                    service.name.contains("ollama", ignoreCase = true) ||
                    service.name.contains("derp", ignoreCase = true) ||
                    service.name.contains("tailscaled", ignoreCase = true)
                "Monitoring" -> MONITORING_TOKENS.any { service.name.contains(it, ignoreCase = true) }
                else -> true
            }
            val matchesSearch = searchQuery.isBlank() ||
                service.name.contains(searchQuery, ignoreCase = true) ||
                node.hostname.contains(searchQuery, ignoreCase = true) ||
                "${service.port}".contains(searchQuery)

            matchesCategory && matchesSearch
        }
    }

    val expiring = remember(sslCerts) { sslCerts.count { it.isReachable && it.remainingDays < 14 } }
    val reachableCertsCount = remember(sslCerts) { sslCerts.count { it.isReachable } }
    val certLevel = remember(sslCerts, expiring) {
        when {
            sslCerts.isEmpty() -> StatusLevel.UNKNOWN
            expiring > 0 -> StatusLevel.CRITICAL
            sslCerts.any { !it.isReachable || it.remainingDays <= 30 } -> StatusLevel.WARNING
            else -> StatusLevel.OK
        }
    }
    val dnsTotal = remember(nodes) { nodes.count { it.cloudflareDns.record.isNotBlank() } }
    val dnsMatched = remember(nodes) { nodes.count { it.cloudflareDns.record.isNotBlank() && it.cloudflareDns.isVerifiedMatch } }
    val showInitialSkeleton = isRefreshingFleet && allContainers.isEmpty() && allServices.isEmpty()

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item(key = "error_banner") {
            ErrorBoundaryBanner(
                controller = errorBoundary,
                onRetry = onRefreshFleet
            )
        }

        item(key = "xray_vpn_card") {
            val vpnState by OpsDeckVpnService.state.collectAsStateWithLifecycle()
            val vpnLevel = when (vpnState.state) {
                VpnConnectionState.CONNECTED -> StatusLevel.OK
                VpnConnectionState.CONNECTING -> StatusLevel.WARNING
                VpnConnectionState.ERROR -> StatusLevel.CRITICAL
                VpnConnectionState.DISCONNECTED -> StatusLevel.UNKNOWN
            }
            AppCard(
                onClick = onOpenVpn,
                onClickLabel = "Open Xray-core VPN controls"
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Shield,
                            contentDescription = null,
                            tint = if (vpnState.state == VpnConnectionState.CONNECTED) AppColors.success else AppColors.primary,
                            modifier = Modifier.size(22.dp)
                        )
                        Column {
                            Text(
                                text = if (vpnState.state == VpnConnectionState.CONNECTED) {
                                    "Xray VPN · ${vpnState.activeProfileName}"
                                } else {
                                    "Built-in Xray-core VPN"
                                },
                                style = MaterialTheme.typography.titleSmall,
                                color = AppColors.textPrimary
                            )
                            Text(
                                text = if (vpnState.state == VpnConnectionState.CONNECTED) {
                                    "${vpnState.routingMode.label} · ${vpnState.perAppSummary}${if (vpnState.adBlockEnabled) " · AdBlock" else ""}"
                                } else {
                                    "Per-App Proxy · No-Routing Direct Mode · Built-in AdBlock"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = AppColors.textSecondary
                            )
                        }
                    }
                    StatusChip(
                        text = when (vpnState.state) {
                            VpnConnectionState.CONNECTED -> "ON"
                            VpnConnectionState.CONNECTING -> "…"
                            VpnConnectionState.ERROR -> "Error"
                            VpnConnectionState.DISCONNECTED -> "Open"
                        },
                        level = vpnLevel
                    )
                }
            }
        }

        item(key = "ai_gateway") {
            AiGatewayCard(
                status = aiGatewayStatus,
                isRefreshing = isRefreshingAi,
                onRefresh = onRefreshAi
            )
        }

        item(key = "cert_dns_tiles") {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                MetricTile(
                    label = "Certificates",
                    value = if (sslCerts.isEmpty()) "--" else "$reachableCertsCount/${sslCerts.size}",
                    level = certLevel,
                    icon = Icons.Default.Lock,
                    caption = when {
                        sslCerts.isEmpty() -> "Not checked yet"
                        expiring > 0 -> "$expiring expire in < 14 days"
                        else -> "Valid · tap for expiry dates"
                    },
                    onClick = onOpenSsl,
                    modifier = Modifier.weight(1f)
                )
                MetricTile(
                    label = "Cloudflare DNS",
                    value = "$dnsMatched/$dnsTotal",
                    level = if (dnsTotal == 0) StatusLevel.UNKNOWN else if (dnsMatched == dnsTotal) StatusLevel.OK else StatusLevel.WARNING,
                    icon = Icons.Default.Dns,
                    caption = if (dnsTotal > 0 && dnsMatched == dnsTotal) "All records match" else "Tap to verify & sync",
                    onClick = onOpenDns,
                    modifier = Modifier.weight(1f)
                )
            }
        }

        item(key = "services_header") {
            SectionHeader(
                title = "Docker & system services",
                subtitle = "${allContainers.size} containers · ${allServices.size} active daemons",
                action = {
                    IconButton(onClick = onRefreshFleet, enabled = !isRefreshingFleet) {
                        if (isRefreshingFleet) {
                            CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                        } else {
                            Icon(imageVector = Icons.Default.Refresh, contentDescription = "Re-probe services over SSH")
                        }
                    }
                }
            )
        }

        item(key = "search_bar") {
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                modifier = Modifier.fillMaxWidth(),
                placeholder = { Text("Search container, daemon, node, port...") },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                trailingIcon = {
                    if (searchQuery.isNotEmpty()) {
                        IconButton(onClick = { searchQuery = "" }) {
                            Icon(Icons.Default.Clear, contentDescription = "Clear search")
                        }
                    }
                },
                singleLine = true,
                shape = MaterialTheme.shapes.extraLarge
            )
        }

        item(key = "category_chips") {
            LazyRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(categories, key = { it }) { category ->
                    FilterChip(
                        selected = selectedCategory == category,
                        onClick = { selectedCategory = category },
                        label = { Text(category) }
                    )
                }
            }
        }

        if (showInitialSkeleton) {
            items(3, key = { "service_skeleton_$it" }) {
                SkeletonListCard()
            }
        } else if (filteredContainers.isEmpty() && filteredServices.isEmpty()) {
            item(key = "empty_state") {
                val noDataYet = allContainers.isEmpty() && allServices.isEmpty()
                AppCard(modifier = Modifier.fillMaxWidth()) {
                    EmptyState(
                        icon = if (noDataYet) Icons.Default.ViewInAr else Icons.Default.SearchOff,
                        title = if (noDataYet) "No live containers or daemons discovered yet" else "No matching containers or services",
                        message = if (noDataYet) {
                            "Probe your fleet over SSH to query live docker ps -a and systemctl state across all nodes."
                        } else {
                            "No items found matching '$searchQuery' in category '$selectedCategory'."
                        },
                        actionLabel = if (noDataYet) "Probe fleet via SSH" else "Reset filters",
                        onAction = {
                            if (noDataYet) {
                                onRefreshFleet()
                            } else {
                                searchQuery = ""
                                selectedCategory = "All"
                            }
                        }
                    )
                }
            }
        }

        if (filteredContainers.isNotEmpty()) {
            item(key = "containers_heading") {
                Text(
                    text = "Containers (${filteredContainers.size})",
                    style = MaterialTheme.typography.titleSmall,
                    color = AppColors.textSecondary,
                    modifier = Modifier
                        .padding(top = 4.dp)
                        .semantics { heading() }
                )
            }

            items(filteredContainers, key = { "${it.first.hostname}_${it.second.id}" }, contentType = { "container" }) { (node, container) ->
                val containerKey = "${node.hostname}_${container.id}"
                val currentStatus = containerStatusMap[containerKey] ?: container.status
                val isActionRunning = containerKey in busyContainerKeys
                val isRunning = currentStatus.contains("running", true) || currentStatus.startsWith("Up", true) || currentStatus.contains("Restarting", true)
                val statusLabel = if (isRunning) {
                    currentStatus.substringBefore(" (").ifBlank { "Running" }
                } else {
                    currentStatus.substringBefore(")").let { if (it.contains("(")) "$it)" else it }.ifBlank { "Stopped" }
                }
                AppCard(
                    onClick = { activeLogsTarget = Pair(node, container) },
                    onClickLabel = "Show ${container.name} logs",
                    contentPadding = PaddingValues(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 4.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Default.ViewInAr,
                            contentDescription = null,
                            tint = if (isRunning) AppColors.success else AppColors.textMuted
                        )
                        Spacer(Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = container.name,
                                style = MaterialTheme.typography.titleSmall.merge(AppTextStyles.mono),
                                color = AppColors.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "${node.hostname} · ${container.image}",
                                style = MaterialTheme.typography.bodySmall,
                                color = AppColors.textSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        StatusChip(text = statusLabel, level = if (isRunning) StatusLevel.OK else StatusLevel.WARNING)
                    }
                    if (container.ports.isNotBlank() && container.ports != "host") {
                        Spacer(Modifier.height(6.dp))
                        InfoLine(icon = Icons.Default.Lan, text = container.ports, modifier = Modifier.padding(start = 36.dp))
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (isActionRunning) {
                            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(8.dp))
                        }
                        TextButton(onClick = { activeLogsTarget = Pair(node, container) }) {
                            Icon(imageVector = Icons.Default.Terminal, contentDescription = null, modifier = Modifier.size(18.dp))
                            Text("Logs", modifier = Modifier.padding(start = 6.dp))
                        }
                        if (isRunning) {
                            TextButton(
                                onClick = { pendingContainerAction = Triple(node, container, "restart") },
                                enabled = !isActionRunning
                            ) {
                                Icon(imageVector = Icons.Default.RestartAlt, contentDescription = null, modifier = Modifier.size(18.dp))
                                Text("Restart", modifier = Modifier.padding(start = 6.dp))
                            }
                            TextButton(
                                onClick = { pendingContainerAction = Triple(node, container, "stop") },
                                enabled = !isActionRunning,
                                colors = ButtonDefaults.textButtonColors(contentColor = AppColors.danger)
                            ) {
                                Icon(imageVector = Icons.Default.Stop, contentDescription = null, modifier = Modifier.size(18.dp))
                                Text("Stop", modifier = Modifier.padding(start = 6.dp))
                            }
                        } else {
                            TextButton(
                                onClick = { runContainerAction(node, container, "start", "Started", "Up · starting") },
                                enabled = !isActionRunning,
                                colors = ButtonDefaults.textButtonColors(contentColor = AppColors.success)
                            ) {
                                Icon(imageVector = Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                                Text("Start", modifier = Modifier.padding(start = 6.dp))
                            }
                        }
                    }
                }
            }
        }

        if (filteredServices.isNotEmpty()) {
            item(key = "services_heading") {
                Text(
                    text = "System services (${filteredServices.size})",
                    style = MaterialTheme.typography.titleSmall,
                    color = AppColors.textSecondary,
                    modifier = Modifier
                        .padding(top = 8.dp)
                        .semantics { heading() }
                )
            }

            items(filteredServices, key = { "${it.first.hostname}_${it.second.name}" }, contentType = { "service" }) { (node, service) ->
                AppCard(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(imageVector = Icons.Default.Apps, contentDescription = null, tint = AppColors.accent)
                        Spacer(Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(text = service.name, style = MaterialTheme.typography.titleSmall, color = AppColors.textPrimary)
                            Text(
                                text = if (service.port > 0) {
                                    "${node.hostname} (${node.regionShortCode}) · port ${service.port}"
                                } else {
                                    "${node.hostname} (${node.regionShortCode}) · ${service.category}"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = AppColors.textSecondary
                            )
                        }
                        StatusChip(
                            text = service.status.lowercase().replaceFirstChar { it.uppercase() },
                            level = if (service.status.equals("ACTIVE", ignoreCase = true)) StatusLevel.OK else StatusLevel.WARNING
                        )
                    }
                }
            }
        }
    }

    activeLogsTarget?.let { (targetNode, targetContainer) ->
        ContainerLogsSheet(
            node = targetNode,
            container = targetContainer,
            onDismiss = { activeLogsTarget = null }
        )
    }

    pendingContainerAction?.let { (node, container, verb) ->
        val stopping = verb == "stop"
        ConfirmActionDialog(
            title = if (stopping) "Stop ${container.name}?" else "Restart ${container.name}?",
            message = if (stopping) {
                "Everything served by this container on ${node.hostname} stays unavailable until you start it again."
            } else {
                "Connections to this container on ${node.hostname} drop while it restarts."
            },
            confirmLabel = if (stopping) "Stop" else "Restart",
            destructive = stopping,
            onConfirm = {
                if (stopping) {
                    runContainerAction(node, container, "stop", "Stopped", "Stopped")
                } else {
                    runContainerAction(node, container, "restart", "Restarted", "Up · restarting")
                }
            },
            onDismiss = { pendingContainerAction = null }
        )
    }
}

private val ALLOWED_DOCKER_VERBS = setOf("start", "stop", "restart")

/** Builds a shell-safe Docker lifecycle command with allowlisted verb and single-quoted container name. */
internal fun buildDockerContainerActionCommand(verb: String, containerName: String): String {
    val safeVerb = verb.trim().lowercase()
    require(safeVerb in ALLOWED_DOCKER_VERBS) { "Unsupported Docker action verb: $verb" }
    val cleanName = containerName.trim()
    require(cleanName.isNotEmpty()) { "Container name must not be blank" }
    val quotedName = SshCommands.shellQuote(cleanName)
    return "sudo -n docker $safeVerb $quotedName || docker $safeVerb $quotedName"
}

private val MONITORING_TOKENS = listOf("grafana", "prometheus", "node-exporter", "netdata")
