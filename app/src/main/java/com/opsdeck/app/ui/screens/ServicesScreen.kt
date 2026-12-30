package com.opsdeck.app.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SearchOff
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.ViewInAr
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.opsdeck.app.model.AiGatewayProbeEngine
import com.opsdeck.app.model.AiGatewayStatus
import com.opsdeck.app.model.AppContainer
import com.opsdeck.app.model.DockerContainer
import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.model.NodeService
import com.opsdeck.app.model.RestartCheck
import com.opsdeck.app.model.SafeLog
import com.opsdeck.app.model.SshCommands
import com.opsdeck.app.model.SslCertificateInfo
import com.opsdeck.app.ui.components.AiGatewayRow
import com.opsdeck.app.ui.components.AppCard
import com.opsdeck.app.ui.components.ConfirmActionDialog
import com.opsdeck.app.ui.components.ContainerLogsSheet
import com.opsdeck.app.ui.components.EmptyState
import com.opsdeck.app.ui.components.ErrorBoundaryBanner
import com.opsdeck.app.ui.components.FeedbackLevel
import com.opsdeck.app.ui.components.LocalAppMessenger
import com.opsdeck.app.ui.components.NavRow
import com.opsdeck.app.ui.components.NodeServicesCard
import com.opsdeck.app.ui.components.OfflineServicesCard
import com.opsdeck.app.ui.components.SettingsGroup
import com.opsdeck.app.ui.components.SkeletonListCard
import com.opsdeck.app.ui.components.StatusLevel
import com.opsdeck.app.ui.components.color
import com.opsdeck.app.ui.components.containerState
import com.opsdeck.app.ui.components.dnsSummary
import com.opsdeck.app.ui.components.isActive
import com.opsdeck.app.ui.components.isGone
import com.opsdeck.app.ui.components.notify
import com.opsdeck.app.ui.components.rememberErrorBoundary
import com.opsdeck.app.ui.components.summarizeFleet
import com.opsdeck.app.ui.theme.AppColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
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
    onNodeUpdated: (FleetNode) -> Unit = {},
    actionScope: CoroutineScope = rememberCoroutineScope()
) {
    val messenger = LocalAppMessenger.current
    var pendingContainerAction by remember { mutableStateOf<Triple<FleetNode, DockerContainer, String>?>(null) }
    val context = LocalContext.current
    val gateways = remember(context) { AppContainer.get(context) }
    val scope = actionScope
    val errorBoundary = rememberErrorBoundary()

    var searchQuery by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableStateOf(ServiceFilter.ALL) }
    var activeLogsTarget by remember { mutableStateOf<Pair<FleetNode, DockerContainer>?>(null) }

    val allContainers = remember(nodes) {
        nodes.flatMap { node ->
            node.containers.map { container -> Pair(node, container) }
        }
    }
    // Optimistic statuses only bridge the gap until the next probe; re-keying drops them once real `docker ps` data lands
    val containerStatusMap = remember(allContainers) { mutableStateMapOf<String, String>() }
    val busyContainerKeys = remember { mutableStateListOf<String>() }
    val latestNodes by rememberUpdatedState(nodes)
    val followUpChecks = remember { mutableMapOf<String, Job>() }

    // Replaces the assumed state with the real one, also when the automatic refresh is off
    fun checkSoon(node: FleetNode) {
        followUpChecks[node.hostname]?.cancel()
        followUpChecks[node.hostname] = scope.launch {
            delay(FOLLOW_UP_CHECK_MS)
            val latest = latestNodes.find { it.hostname == node.hostname } ?: node
            try {
                gateways.nodeTelemetryGateway.clearNetworkBackoff(latest)
                onNodeUpdated(gateways.nodeTelemetryGateway.refreshNodeTelemetry(latest))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                SafeLog.w("ServicesScreen", "Check after an action failed for ${node.hostname}", e)
            }
        }
    }

    fun runContainerAction(node: FleetNode, container: DockerContainer, verb: String, pastTense: String, optimisticStatus: String) {
        val key = "${node.hostname}_${container.id}"
        if (key in busyContainerKeys) return
        busyContainerKeys.add(key)
        // A check that is still to come would read the state before this action
        followUpChecks[node.hostname]?.cancel()
        scope.launch {
            try {
                val cmd = buildDockerContainerActionCommand(verb, container.name)
                val result = gateways.sshSession.executeCommandTyped(node, cmd, RestartCheck.TIMEOUT_MS, context)
                // SSH may run through this container, and then the action also cuts off its own answer
                val isDone = result.isSuccess || RestartCheck.isAnswerLost(result) &&
                    RestartCheck.confirm(
                        gateways.sshSession,
                        node,
                        RestartCheck.containerStatus(container.name),
                        context,
                        if (verb == "stop") RestartCheck::hasStopped else RestartCheck::hasJustStarted
                    )
                if (isDone) {
                    containerStatusMap[key] = optimisticStatus
                    // Re-read the node at completion so telemetry that arrived during the action isn't reverted
                    val base = latestNodes.find { it.hostname == node.hostname } ?: node
                    val updatedContainers = base.containers.map { c ->
                        if (c.id == container.id || c.name == container.name) c.copy(status = optimisticStatus) else c
                    }
                    val runningCount = updatedContainers.count { containerState(it.status).isRunning }
                    onNodeUpdated(
                        base.copy(
                            containers = updatedContainers,
                            resources = base.resources.copy(dockerContainers = runningCount)
                        )
                    )
                    messenger.notify(context, "$pastTense ${container.name} on ${node.hostname}", FeedbackLevel.SUCCESS, waitsForUnlock = true)
                } else {
                    errorBoundary.reportMessage("Could not $verb ${container.name} on ${node.hostname}: ${RestartCheck.failureText(result)}")
                    errorBoundary.passOnIfHidden(messenger, context)
                }
                if (isDone || RestartCheck.isAnswerLost(result)) checkSoon(node)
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

    // The name of a node without a website is no problem. The certificate page still shows it
    val websites = remember(sslCerts) { sslCerts.filterNot { it.maybeNoWebsite } }
    val expiring = remember(websites) { websites.count { it.isReachable && it.remainingDays < 14 } }
    val expiringMonth = remember(websites) { websites.count { it.isReachable && it.remainingDays in 14..30 } }
    val reachableCertsCount = remember(websites) { websites.count { it.isReachable } }
    val untrusted = remember(websites) { websites.count { it.isReachable && !it.isTrustedChain } }
    val certLevel = remember(websites, expiring, untrusted) {
        when {
            websites.isEmpty() -> StatusLevel.UNKNOWN
            expiring > 0 || untrusted > 0 -> StatusLevel.CRITICAL
            websites.any { !it.isReachable || it.remainingDays <= 30 } -> StatusLevel.WARNING
            else -> StatusLevel.OK
        }
    }
    val dns = remember(nodes) { summarizeFleet(nodes).let { dnsSummary(it.dnsTotal, it.dnsMatched, it.dnsWrong) } }
    fun statusOf(node: FleetNode, container: DockerContainer) = containerStatusMap["${node.hostname}_${container.id}"] ?: container.status
    val isEmpty = allContainers.isEmpty() && allServices.isEmpty()
    val problemCount = allContainers.count { (node, container) -> !node.isGone && containerState(statusOf(node, container)).isProblem } +
        allServices.count { (node, service) -> !node.isGone && !service.isActive }
    val effectiveFilter = if (filter == ServiceFilter.PROBLEMS && problemCount == 0) ServiceFilter.ALL else filter
    val query = searchQuery.trim()
    val visible = nodes.filter { !it.isGone || effectiveFilter != ServiceFilter.PROBLEMS }.map { node ->
        NodeServices(
            node = node,
            containers = node.containers.filter {
                effectiveFilter != ServiceFilter.SYSTEM &&
                    (effectiveFilter != ServiceFilter.PROBLEMS || containerState(statusOf(node, it)).isProblem) &&
                    matches(query, node.hostname, it.name, it.image, it.ports)
            },
            services = node.services.filter {
                effectiveFilter != ServiceFilter.CONTAINERS &&
                    (effectiveFilter != ServiceFilter.PROBLEMS || !it.isActive) &&
                    matches(query, node.hostname, it.name, it.port.toString())
            }
        )
    }.filter { it.containers.isNotEmpty() || it.services.isNotEmpty() }
        // Nodes with something broken come first; the order is otherwise that of the Nodes tab
        .sortedBy { entry ->
            entry.node.isGone ||
                (entry.containers.none { containerState(statusOf(entry.node, it)).isProblem } && entry.services.all { it.isActive })
        }

    // Above the list, so a failure is seen wherever the list is scrolled to
    Column(modifier = modifier.fillMaxSize()) {
        ErrorBoundaryBanner(controller = errorBoundary, modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp), onRetry = onRefreshFleet)
        LazyColumn(
            modifier = Modifier.fillMaxWidth().weight(1f),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            item(key = "checks") {
                SettingsGroup(title = "Checks") {
                    AiGatewayRow(status = aiGatewayStatus, isRefreshing = isRefreshingAi, onRefresh = onRefreshAi)
                    NavRow(
                        title = "Certificates",
                        hint = when {
                            sslCerts.isEmpty() && !AiGatewayProbeEngine.hasDomainsToCheck(nodes) -> "No domain to check. Add a DNS name to a node."
                            sslCerts.isEmpty() -> "Not checked yet"
                            websites.isEmpty() -> "No website found on your nodes"
                            untrusted > 0 -> "$untrusted of ${websites.size} not trusted"
                            expiring > 0 -> "$expiring expire${if (expiring == 1) "s" else ""} within 14 days"
                            reachableCertsCount < websites.size -> "${websites.size - reachableCertsCount} of ${websites.size} could not be checked"
                            expiringMonth > 0 -> "$expiringMonth expire${if (expiringMonth == 1) "s" else ""} within 30 days"
                            else -> "All ${websites.size} are valid"
                        },
                        icon = Icons.Default.Lock,
                        iconTint = if (certLevel == StatusLevel.UNKNOWN) AppColors.textSecondary else certLevel.color(),
                        onClick = onOpenSsl
                    )
                    NavRow(
                        title = "Cloudflare DNS",
                        hint = dns.first,
                    icon = Icons.Default.Dns,
                    iconTint = if (dns.second == StatusLevel.UNKNOWN) AppColors.textSecondary else dns.second.color(),
                    onClick = onOpenDns
                    )
                }
            }

            if (isEmpty && isRefreshingFleet) {
                items(3, key = { "service_skeleton_$it" }) { SkeletonListCard() }
            } else if (isEmpty) {
                item(key = "empty_state") {
                    AppCard(modifier = Modifier.fillMaxWidth()) {
                        EmptyState(
                            icon = Icons.Default.ViewInAr,
                            title = if (nodes.isEmpty()) "No nodes yet" else "No services seen yet",
                            message = if (nodes.isEmpty()) "Add a node on the Nodes tab. Its containers and system services are listed here."
                            else "Check your nodes to list their Docker containers and system services.",
                            actionLabel = if (nodes.isEmpty()) null else "Check now",
                            onAction = if (nodes.isEmpty()) null else onRefreshFleet
                        )
                    }
                }
            }
            if (isEmpty) return@LazyColumn

            item(key = "search_bar") {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text("Search services") },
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

            item(key = "filters") {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(ServiceFilter.entries.filter { it != ServiceFilter.PROBLEMS || problemCount > 0 }, key = { it.name }) { option ->
                        FilterChip(
                            selected = effectiveFilter == option,
                            onClick = { filter = option },
                            label = { Text(if (option == ServiceFilter.PROBLEMS) "${option.label} $problemCount" else option.label) }
                        )
                    }
                }
            }

            if (visible.isEmpty()) {
                item(key = "no_match") {
                    AppCard(modifier = Modifier.fillMaxWidth()) {
                        EmptyState(
                            icon = Icons.Default.SearchOff,
                            title = "Nothing found",
                            message = if (query.isEmpty()) "Nothing here with this filter." else "Nothing here is called \"$query\".",
                            actionLabel = "Show all",
                            onAction = {
                                searchQuery = ""
                                filter = ServiceFilter.ALL
                            }
                        )
                    }
                }
            }

            items(visible, key = { "node_${it.node.hostname}" }) { (node, containers, services) ->
                if (node.isGone) {
                    OfflineServicesCard(node)
                    return@items
                }
                NodeServicesCard(
                    node = node,
                    containers = containers,
                    services = services,
                    statusOf = { statusOf(node, it) },
                    isBusy = { "${node.hostname}_${it.id}" in busyContainerKeys },
                    showAllServices = query.isNotEmpty() || effectiveFilter == ServiceFilter.SYSTEM,
                    onOpenLogs = { activeLogsTarget = node to it },
                    onStart = { runContainerAction(node, it, "start", "Started", "Up · starting") },
                    onRestart = { pendingContainerAction = Triple(node, it, "restart") },
                    onStop = { pendingContainerAction = Triple(node, it, "stop") }
                )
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
                    runContainerAction(node, container, "stop", "Stopped", "Exited (0)")
                } else {
                    runContainerAction(node, container, "restart", "Restarted", "Up · restarting")
                }
            },
            onDismiss = { pendingContainerAction = null }
        )
    }
}

/** Long enough for a container to come up or to fail again. */
private const val FOLLOW_UP_CHECK_MS = 5_000L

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

private enum class ServiceFilter(val label: String) { ALL("All"), PROBLEMS("Problems"), CONTAINERS("Containers"), SYSTEM("System") }

private data class NodeServices(val node: FleetNode, val containers: List<DockerContainer>, val services: List<NodeService>)

private fun matches(query: String, vararg fields: String): Boolean =
    query.isEmpty() || fields.any { it.contains(query, ignoreCase = true) }
