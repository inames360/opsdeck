package com.opsdeck.app.ui.screens

import com.opsdeck.app.model.FleetNodeSupport
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.Radar
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SearchOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.opsdeck.app.model.AppContainer
import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.model.HostSshAuthMode
import com.opsdeck.app.model.HostSshOverride
import com.opsdeck.app.ui.components.AppCard
import com.opsdeck.app.ui.components.EmptyState
import com.opsdeck.app.ui.components.FeedbackLevel
import com.opsdeck.app.ui.components.LocalAppMessenger
import com.opsdeck.app.ui.components.NodeCard
import com.opsdeck.app.ui.components.SkeletonListCard
import com.opsdeck.app.ui.components.shouldShowFirstProbeBanner
import com.opsdeck.app.ui.components.StatusChip
import com.opsdeck.app.ui.components.StatusLevel
import com.opsdeck.app.ui.components.healthLevel
import com.opsdeck.app.ui.components.isOnline
import com.opsdeck.app.ui.components.isUnprobed
import com.opsdeck.app.ui.components.notify
import com.opsdeck.app.ui.theme.AppColors
import com.opsdeck.app.ui.theme.Spacing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class NodeStatusFilter(val label: String) { ALL("All"), ISSUES("Issues"), OFFLINE("Offline") }

private enum class NodeSort(val label: String) { HEALTH("Health"), NAME("Name"), CPU("CPU"), MEMORY("Memory"), PING("Latency") }


@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FleetScreen(
    nodes: List<FleetNode>,
    onNodeSelect: (FleetNode) -> Unit,
    onCopyIp: (String) -> Unit,
    onAddHost: (FleetNode) -> Unit,
    modifier: Modifier = Modifier,
    isRefreshing: Boolean = false,
    onRefresh: () -> Unit = {},
    nodeBeats: Map<String, List<StatusLevel>> = emptyMap(),
    initialRegionFilter: String? = null,
    onOpenTerminal: ((FleetNode) -> Unit)? = null,
    onRemoveCustomHost: ((FleetNode) -> Unit)? = null,
    onRenameCustomHost: ((FleetNode, FleetNode) -> Unit)? = null
) {
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var statusFilter by rememberSaveable { mutableStateOf(NodeStatusFilter.ALL) }
    var regionFilter by rememberSaveable { mutableStateOf(initialRegionFilter ?: "All") }
    var sort by rememberSaveable { mutableStateOf(NodeSort.HEALTH) }
    var isSortMenuOpen by remember { mutableStateOf(false) }
    var showAddHostDialog by rememberSaveable { mutableStateOf(false) }
    var editingNode by remember { mutableStateOf<FleetNode?>(null) }

    LaunchedEffect(initialRegionFilter) {
        if (!initialRegionFilter.isNullOrBlank()) {
            regionFilter = initialRegionFilter
        }
    }

    val catalogRevision by com.opsdeck.app.config.AppCatalog.revision.collectAsStateWithLifecycle()
    val knownRegionCodes = remember(catalogRevision) { com.opsdeck.app.config.AppCatalog.regionOrder() }
    val regionOptions = remember(nodes, regionFilter, knownRegionCodes) {
        val hasCustomRegion = nodes.any { it.regionShortCode !in knownRegionCodes }
        buildList {
            add("All")
            addAll(knownRegionCodes)
            if (regionFilter != "All" && regionFilter != "Custom" && regionFilter !in knownRegionCodes) {
                add(regionFilter)
            }
            if (hasCustomRegion) add("Custom")
        }
    }

    val visibleNodes = remember(nodes, searchQuery, statusFilter, regionFilter, sort, knownRegionCodes) {
        nodes.filter { node ->
            val matchesStatus = when (statusFilter) {
                NodeStatusFilter.ALL -> true
                NodeStatusFilter.ISSUES -> node.healthLevel() == StatusLevel.WARNING || node.healthLevel() == StatusLevel.CRITICAL
                NodeStatusFilter.OFFLINE -> !node.isOnline && !node.isUnprobed
            }
            val matchesRegion = when (regionFilter) {
                "All" -> true
                "Custom" -> node.regionShortCode !in knownRegionCodes
                else -> node.regionShortCode == regionFilter
            }
            val q = searchQuery.trim()
            val matchesSearch = q.isEmpty() ||
                node.hostname.contains(q, ignoreCase = true) ||
                node.tailscaleIp.contains(q) ||
                node.publicIp.contains(q, ignoreCase = true) ||
                node.roles.any { it.contains(q, ignoreCase = true) } ||
                node.regionDisplayName.contains(q, ignoreCase = true)
            matchesStatus && matchesRegion && matchesSearch
        }.let { filtered ->
            when (sort) {
                NodeSort.HEALTH -> filtered.sortedWith(compareBy({ healthRank(it.healthLevel()) }, { it.hostname }))
                NodeSort.NAME -> filtered.sortedBy { it.hostname }
                NodeSort.CPU -> filtered.sortedByDescending { it.resources.cpuFraction ?: -1f }
                NodeSort.MEMORY -> filtered.sortedByDescending { it.resources.memoryUsedFraction ?: -1f }
                NodeSort.PING -> filtered.sortedBy {
                    if (
                        it.isOnline &&
                        it.networkSpeed.pingMs > 0 &&
                        com.opsdeck.app.model.RealNetworkProbeEngine.validatePingSanity(
                            it,
                            it.networkSpeed.pingMs.toLong(),
                            it.networkSpeed.lastMeasuredRoute
                        )
                    ) {
                        it.networkSpeed.pingMs
                    } else {
                        Int.MAX_VALUE
                    }
                }
            }
        }
    }
    val issues = remember(nodes) { nodes.count { it.healthLevel() == StatusLevel.WARNING || it.healthLevel() == StatusLevel.CRITICAL } }
    val offline = remember(nodes) { nodes.count { !it.isOnline && !it.isUnprobed } }
    val showSkeleton = remember(isRefreshing, nodes) { isRefreshing && nodes.isNotEmpty() && nodes.all { it.isUnprobed } }
    val showFirstProbeBanner = remember(nodes) { shouldShowFirstProbeBanner(nodes) }

    Box(modifier = modifier.fillMaxSize()) {
        PullToRefreshBox(isRefreshing = isRefreshing, onRefresh = onRefresh, modifier = Modifier.fillMaxSize()) {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = Spacing.lg, end = Spacing.lg, top = Spacing.sm, bottom = 96.dp),
                verticalArrangement = Arrangement.spacedBy(Spacing.md)
            ) {
                if (showFirstProbeBanner) {
                    item(key = "first_probe_banner") {
                        AppCard(contentPadding = PaddingValues(horizontal = Spacing.md, vertical = Spacing.sm)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Refresh,
                                    contentDescription = null,
                                    tint = AppColors.primary,
                                    modifier = Modifier.size(18.dp)
                                )
                                Text(
                                    text = "Tap Refresh to run the first probe",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = AppColors.textPrimary
                                )
                            }
                        }
                    }
                }
                item(key = "search") {
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        modifier = Modifier.fillMaxWidth(),
                        placeholder = { Text("Search host, IP, role or region") },
                        leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                        trailingIcon = {
                            if (searchQuery.isNotEmpty()) {
                                IconButton(onClick = { searchQuery = "" }) {
                                    Icon(Icons.Default.Clear, contentDescription = "Clear search")
                                }
                            }
                        },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        shape = MaterialTheme.shapes.extraLarge
                    )
                }
                item(key = "filters") {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        LazyRow(
                            modifier = Modifier.weight(1f),
                            horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            items(NodeStatusFilter.entries, key = { "status_${it.name}" }) { filter ->
                                val count = when (filter) {
                                    NodeStatusFilter.ALL -> nodes.size
                                    NodeStatusFilter.ISSUES -> issues
                                    NodeStatusFilter.OFFLINE -> offline
                                }
                                FilterChip(
                                    selected = statusFilter == filter,
                                    onClick = { statusFilter = filter },
                                    label = { Text("${filter.label} $count") }
                                )
                            }
                            item(key = "divider") {
                                VerticalDivider(modifier = Modifier.height(24.dp).padding(horizontal = Spacing.xs), color = AppColors.outline)
                            }
                            items(regionOptions, key = { "region_$it" }) { region ->
                                FilterChip(
                                    selected = regionFilter == region,
                                    onClick = { regionFilter = region },
                                    label = { Text(region) }
                                )
                            }
                        }
                        IconButton(onClick = onRefresh, enabled = !isRefreshing) {
                            if (isRefreshing) {
                                CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                            } else {
                                Icon(Icons.Default.Refresh, contentDescription = "Refresh fleet over SSH")
                            }
                        }
                        Box {
                            IconButton(onClick = { isSortMenuOpen = true }) {
                                Icon(Icons.AutoMirrored.Filled.Sort, contentDescription = "Sort nodes, currently by ${sort.label}")
                            }
                            DropdownMenu(expanded = isSortMenuOpen, onDismissRequest = { isSortMenuOpen = false }) {
                                NodeSort.entries.forEach { option ->
                                    DropdownMenuItem(
                                        text = { Text("Sort by ${option.label}") },
                                        onClick = {
                                            sort = option
                                            isSortMenuOpen = false
                                        },
                                        trailingIcon = if (option == sort) {
                                            { StatusChip(text = "Active", level = StatusLevel.OK) }
                                        } else null
                                    )
                                }
                            }
                        }
                    }
                }

                when {
                    showSkeleton -> items(4, key = { "skeleton_$it" }) { SkeletonListCard() }
                    nodes.isEmpty() -> item(key = "empty_fleet") {
                        // A fresh install has no servers: point at adding one instead of "no match"
                        EmptyState(
                            icon = Icons.Default.Dns,
                            title = "No servers yet",
                            message = "Add a server to start monitoring it, or import a config in Settings.",
                            actionLabel = "Add server",
                            onAction = { showAddHostDialog = true }
                        )
                    }
                    visibleNodes.isEmpty() -> item(key = "empty") {
                        EmptyState(
                            icon = Icons.Default.SearchOff,
                            title = "No nodes match",
                            message = "Try a different search term or clear the filters.",
                            actionLabel = "Clear filters",
                            onAction = {
                                searchQuery = ""
                                statusFilter = NodeStatusFilter.ALL
                                regionFilter = "All"
                            }
                        )
                    }
                    else -> items(visibleNodes, key = { it.hostname }, contentType = { "node" }) { node ->
                        NodeCard(
                            node = node,
                            onClick = { onNodeSelect(node) },
                            onCopyIp = onCopyIp,
                            beats = nodeBeats[node.hostname.lowercase()].orEmpty(),
                            onOpenTerminal = onOpenTerminal,
                            onEditHost = if (!FleetNodeSupport.isBuiltInNode(node.hostname)) {
                                { target -> editingNode = target }
                            } else null
                        )
                    }
                }
            }
        }

        ExtendedFloatingActionButton(
            onClick = { showAddHostDialog = true },
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(Spacing.lg),
            icon = { Icon(Icons.Default.Add, contentDescription = null) },
            text = { Text("Add server") },
            containerColor = AppColors.primary,
            contentColor = AppColors.onStatus
        )
    }

    if (showAddHostDialog || editingNode != null) {
        AddHostDialog(
            initialNode = editingNode,
            onDismiss = {
                showAddHostDialog = false
                editingNode = null
            },
            onAddHost = { newNode ->
                val prior = editingNode
                if (prior != null &&
                    !prior.hostname.equals(newNode.hostname, ignoreCase = true) &&
                    !FleetNodeSupport.isBuiltInNode(prior.hostname) &&
                    !FleetNodeSupport.isBuiltInNode(newNode.hostname)
                ) {
                    if (onRenameCustomHost != null) {
                        onRenameCustomHost.invoke(prior, newNode)
                    } else {
                        onAddHost(newNode)
                        onRemoveCustomHost?.invoke(prior)
                    }
                } else {
                    onAddHost(newNode)
                }
                showAddHostDialog = false
                editingNode = null
            },
            onRemoveCustomHost = editingNode?.takeIf { !FleetNodeSupport.isBuiltInNode(it.hostname) }?.let { target ->
                {
                    onRemoveCustomHost?.invoke(target)
                    showAddHostDialog = false
                    editingNode = null
                }
            }
        )
    }
}

private fun healthRank(level: StatusLevel): Int = when (level) {
    StatusLevel.CRITICAL -> 0
    StatusLevel.WARNING -> 1
    StatusLevel.OK -> 2
    StatusLevel.UNKNOWN -> 3
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AddHostDialog(
    onDismiss: () -> Unit,
    onAddHost: (FleetNode) -> Unit,
    initialNode: FleetNode? = null,
    onRemoveCustomHost: (() -> Unit)? = null
) {
    var confirmRemoveHost by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val gateways = remember(context) { AppContainer.get(context) }
    val scope = rememberCoroutineScope()
    val messenger = LocalAppMessenger.current
    val existingOverride = remember(initialNode?.hostname) {
        initialNode?.hostname?.let {
            runCatching { AppContainer.get(context).securityPreferences.getHostSshOverride(it) }.getOrNull()
        }
    }

    var ipAddress by rememberSaveable(initialNode?.hostname) {
        mutableStateOf(initialNode?.publicIp?.ifBlank { initialNode.tailscaleIp } ?: "")
    }
    var hostname by rememberSaveable(initialNode?.hostname) {
        mutableStateOf(initialNode?.hostname ?: "")
    }
    var sshUser by rememberSaveable(initialNode?.hostname) {
        mutableStateOf(initialNode?.sshUser ?: com.opsdeck.app.config.AppCatalog.current.nodes.defaultSshUser)
    }
    var sshPort by rememberSaveable(initialNode?.hostname) {
        mutableStateOf((initialNode?.sshPort ?: com.opsdeck.app.config.AppCatalog.current.nodes.defaultSshPort).toString())
    }

    // Extra settings (expandable)
    var showExtraSettings by rememberSaveable(initialNode?.hostname) {
        mutableStateOf(
            existingOverride?.hasCustomAuth == true ||
                !initialNode?.tailscaleIp.isNullOrBlank() ||
                !initialNode?.notes.isNullOrBlank()
        )
    }
    var authModeKey by rememberSaveable(initialNode?.hostname) {
        mutableStateOf(
            existingOverride?.authMode?.storageKey
                ?: initialNode?.sshAuthMode
                ?: HostSshAuthMode.GLOBAL_DEFAULT.storageKey
        )
    }
    val authMode = HostSshAuthMode.fromKey(authModeKey)
    var sshPassword by remember(initialNode?.hostname) { mutableStateOf(existingOverride?.password.orEmpty()) }
    var sshPrivateKey by remember(initialNode?.hostname) { mutableStateOf(existingOverride?.privateKey.orEmpty()) }
    var sshKeyPassphrase by remember(initialNode?.hostname) { mutableStateOf(existingOverride?.keyPassphrase.orEmpty()) }
    var showPassword by remember { mutableStateOf(false) }

    var tailscaleIp by rememberSaveable(initialNode?.hostname) {
        mutableStateOf(initialNode?.tailscaleIp.orEmpty())
    }
    var dnsRecord by rememberSaveable(initialNode?.hostname) {
        mutableStateOf(initialNode?.cloudflareDns?.record.orEmpty())
    }
    var region by rememberSaveable(initialNode?.hostname) {
        mutableStateOf(initialNode?.region.orEmpty())
    }
    var provider by rememberSaveable(initialNode?.hostname) {
        mutableStateOf(initialNode?.provider?.takeIf { it != "custom" }.orEmpty())
    }
    var rolesInput by rememberSaveable(initialNode?.hostname) {
        mutableStateOf(initialNode?.roles?.joinToString(", ").orEmpty())
    }
    var notes by rememberSaveable(initialNode?.hostname) {
        mutableStateOf(initialNode?.notes.orEmpty())
    }

    var isDetecting by remember { mutableStateOf(false) }

    val authValid = when (authMode) {
        HostSshAuthMode.GLOBAL_DEFAULT -> true
        HostSshAuthMode.PASSWORD_ONLY -> sshPassword.isNotEmpty()
        HostSshAuthMode.KEY_ONLY -> sshPrivateKey.isNotBlank()
        HostSshAuthMode.KEY_AND_PASSWORD -> sshPrivateKey.isNotBlank() || sshPassword.isNotEmpty()
    }
    val canSubmit = (ipAddress.isNotBlank() || tailscaleIp.isNotBlank()) && authValid && !isDetecting

    fun saveHost(skipProbe: Boolean) {
        val cleanPrimary = ipAddress.trim().ifBlank { tailscaleIp.trim() }
        if (cleanPrimary.isEmpty() || isDetecting) return
        val trimmedPort = sshPort.trim()
        val parsedPort = trimmedPort.toIntOrNull()
        if (trimmedPort.isNotEmpty() && (parsedPort == null || parsedPort !in 1..65535)) {
            messenger.notify(context, "SSH port must be between 1 and 65535", FeedbackLevel.WARNING)
            return
        }
        val portNum = parsedPort ?: com.opsdeck.app.config.AppCatalog.current.nodes.defaultSshPort
        val cleanUser = sshUser.trim().ifEmpty { com.opsdeck.app.config.AppCatalog.current.nodes.defaultSshUser.ifBlank { "root" } }
        val parsedRoles = rolesInput.split(",").map { it.trim() }.filter { it.isNotEmpty() }
        val inferredKeyHost = hostname.trim().ifBlank {
            if (cleanPrimary.contains(".") && !IPV4_LITERAL_REGEX.matches(cleanPrimary)) {
                cleanPrimary.substringBefore(".").ifBlank { cleanPrimary }
            } else {
                cleanPrimary
            }
        }
        if (initialNode == null && FleetNodeSupport.isBuiltInNode(inferredKeyHost)) {
            messenger.notify(context, "$inferredKeyHost is a built-in node", FeedbackLevel.WARNING)
            return
        }
        val overrideToSave = if (authMode == HostSshAuthMode.GLOBAL_DEFAULT) {
            null
        } else {
            HostSshOverride(
                authMode = authMode,
                password = if (authMode == HostSshAuthMode.PASSWORD_ONLY || authMode == HostSshAuthMode.KEY_AND_PASSWORD) sshPassword else "",
                privateKey = if (authMode == HostSshAuthMode.KEY_ONLY || authMode == HostSshAuthMode.KEY_AND_PASSWORD) sshPrivateKey.trim() else "",
                keyPassphrase = if (authMode == HostSshAuthMode.KEY_ONLY || authMode == HostSshAuthMode.KEY_AND_PASSWORD) sshKeyPassphrase else ""
            )
        }

        scope.launch {
            isDetecting = true
            try {
                withContext(Dispatchers.IO) {
                    val prefs = AppContainer.get(context).securityPreferences
                    prefs.saveHostSshOverride(inferredKeyHost, overrideToSave)
                    if (initialNode != null && !initialNode.hostname.equals(inferredKeyHost, ignoreCase = true)) {
                        prefs.removeHostSshOverride(initialNode.hostname)
                        gateways.sshSession.disconnectNode(initialNode, "host_renamed")
                    }
                }

                val detected = gateways.fleetRepository.probeAndDetectHost(
                    hostInput = cleanPrimary,
                    customHostname = hostname.trim(),
                    sshPort = portNum,
                    sshUser = cleanUser,
                    tailscaleIpOverride = tailscaleIp.trim().takeIf { it.isNotEmpty() },
                    regionOverride = region.trim().takeIf { it.isNotEmpty() },
                    providerOverride = provider.trim().takeIf { it.isNotEmpty() },
                    rolesOverride = parsedRoles.takeIf { it.isNotEmpty() },
                    dnsRecordOverride = dnsRecord.trim().takeIf { it.isNotEmpty() },
                    sshAuthMode = authMode.storageKey,
                    notes = notes.trim(),
                    skipProbe = skipProbe
                )
                // Never let a probe that resolves to a protected built-in node silently replace that node's SSH login
                val hitsOtherBuiltIn = FleetNodeSupport.isBuiltInNode(detected.hostname) &&
                    initialNode?.hostname?.equals(detected.hostname, ignoreCase = true) != true
                if (!detected.hostname.equals(inferredKeyHost, ignoreCase = true) && overrideToSave != null && !hitsOtherBuiltIn) {
                    withContext(Dispatchers.IO) {
                        AppContainer.get(context).securityPreferences.saveHostSshOverride(detected.hostname, overrideToSave)
                    }
                }
                val ok = detected.status == "online"
                messenger.notify(
                    context,
                    when {
                        skipProbe -> "Saved ${detected.hostname} (${authMode.label} SSH) — synced across Fleet, Services & Terminal"
                        ok -> "Added ${detected.hostname} (${detected.architecture}, ${detected.containers.size} containers)"
                        else -> "Added ${detected.hostname} (offline — will retry on next refresh)"
                    },
                    if (ok || skipProbe) FeedbackLevel.SUCCESS else FeedbackLevel.WARNING
                )
                onAddHost(detected)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                messenger.notify(context, "Probe failed: ${e.message}", FeedbackLevel.ERROR)
            } finally {
                isDetecting = false
            }
        }
    }

    AlertDialog(
        onDismissRequest = { if (!isDetecting) onDismiss() },
        containerColor = AppColors.surface,
        title = { Text(if (initialNode != null) "Edit server · ${initialNode.hostname}" else "Add server") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(Spacing.sm)
            ) {
                Text(
                    text = "Standard setup uses global SSH credentials. Expand Extra settings for per-host password/key login, Tailscale IP, DNS, or roles.",
                    style = MaterialTheme.typography.bodySmall,
                    color = AppColors.textSecondary
                )
                OutlinedTextField(
                    value = ipAddress,
                    onValueChange = { ipAddress = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("IP address or domain") },
                    placeholder = { Text("100.64.1.9 or node.example.com") },
                    singleLine = true
                )
                OutlinedTextField(
                    value = hostname,
                    onValueChange = { hostname = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Name (optional)") },
                    placeholder = { Text("Detected from the server if blank") },
                    singleLine = true
                )
                Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                    OutlinedTextField(
                        value = sshUser,
                        onValueChange = { sshUser = it },
                        modifier = Modifier.weight(1f),
                        label = { Text("SSH user") },
                        singleLine = true
                    )
                    OutlinedTextField(
                        value = sshPort,
                        onValueChange = { sshPort = it.filter { c -> c.isDigit() }.take(5) },
                        modifier = Modifier.width(108.dp),
                        label = { Text("Port") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
                    )
                }

                TextButton(
                    onClick = { showExtraSettings = !showExtraSettings },
                    modifier = Modifier.fillMaxWidth(),
                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 2.dp)
                ) {
                    Icon(
                        imageVector = if (showExtraSettings) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(Spacing.xs))
                    Text(
                        text = if (showExtraSettings) "Hide extra settings" else "Extra settings (Auth, Tailscale, DNS, Roles)",
                        style = MaterialTheme.typography.labelLarge
                    )
                }

                AnimatedVisibility(visible = showExtraSettings) {
                    Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                        Text(
                            text = "SSH login method",
                            style = MaterialTheme.typography.labelMedium,
                            color = AppColors.textPrimary
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            HostSshAuthMode.entries.forEach { mode ->
                                FilterChip(
                                    selected = authMode == mode,
                                    onClick = { authModeKey = mode.storageKey },
                                    label = { Text(mode.label, style = MaterialTheme.typography.labelSmall) }
                                )
                            }
                        }

                        if (authMode == HostSshAuthMode.PASSWORD_ONLY || authMode == HostSshAuthMode.KEY_AND_PASSWORD) {
                            OutlinedTextField(
                                value = sshPassword,
                                onValueChange = { sshPassword = it },
                                modifier = Modifier.fillMaxWidth(),
                                label = { Text("SSH password (encrypted)") },
                                singleLine = true,
                                visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                                trailingIcon = {
                                    IconButton(onClick = { showPassword = !showPassword }) {
                                        Icon(
                                            imageVector = if (showPassword) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                            contentDescription = "Toggle password visibility"
                                        )
                                    }
                                }
                            )
                        }

                        if (authMode == HostSshAuthMode.KEY_ONLY || authMode == HostSshAuthMode.KEY_AND_PASSWORD) {
                            OutlinedTextField(
                                value = sshPrivateKey,
                                onValueChange = { sshPrivateKey = it },
                                modifier = Modifier.fillMaxWidth(),
                                label = { Text("SSH private key (PEM / OpenSSH)") },
                                placeholder = { Text("-----BEGIN OPENSSH PRIVATE KEY-----") },
                                minLines = 3,
                                maxLines = 5
                            )
                            OutlinedTextField(
                                value = sshKeyPassphrase,
                                onValueChange = { sshKeyPassphrase = it },
                                modifier = Modifier.fillMaxWidth(),
                                label = { Text("Key passphrase (optional)") },
                                singleLine = true,
                                visualTransformation = PasswordVisualTransformation()
                            )
                        }

                        OutlinedTextField(
                            value = tailscaleIp,
                            onValueChange = { tailscaleIp = it },
                            modifier = Modifier.fillMaxWidth(),
                            label = { Text("Tailscale IP (optional)") },
                            placeholder = { Text("100.x.x.x") },
                            singleLine = true
                        )
                        OutlinedTextField(
                            value = dnsRecord,
                            onValueChange = { dnsRecord = it },
                            modifier = Modifier.fillMaxWidth(),
                            label = { Text("DNS domain / record (optional)") },
                            placeholder = { Text("mybox.example.com") },
                            singleLine = true
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                            OutlinedTextField(
                                value = region,
                                onValueChange = { region = it },
                                modifier = Modifier.weight(1f),
                                label = { Text("Region") },
                                placeholder = { Text("custom-region") },
                                singleLine = true
                            )
                            OutlinedTextField(
                                value = provider,
                                onValueChange = { provider = it },
                                modifier = Modifier.weight(1f),
                                label = { Text("Provider") },
                                placeholder = { Text("custom / aws") },
                                singleLine = true
                            )
                        }
                        OutlinedTextField(
                            value = rolesInput,
                            onValueChange = { rolesInput = it },
                            modifier = Modifier.fillMaxWidth(),
                            label = { Text("Roles (comma-separated)") },
                            placeholder = { Text("docker, proxy, storage") },
                            singleLine = true
                        )
                        OutlinedTextField(
                            value = notes,
                            onValueChange = { notes = it },
                            modifier = Modifier.fillMaxWidth(),
                            label = { Text("Notes (optional)") },
                            singleLine = true
                        )
                    }
                }
            }
        },
        confirmButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                TextButton(
                    onClick = { saveHost(skipProbe = true) },
                    enabled = canSubmit
                ) {
                    Text("Save only")
                }
                Button(
                    onClick = { saveHost(skipProbe = false) },
                    enabled = canSubmit
                ) {
                    if (isDetecting) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = AppColors.onStatus)
                        Spacer(Modifier.width(Spacing.sm))
                        Text("Probing…")
                    } else {
                        Icon(Icons.Default.Radar, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(Spacing.xs))
                        Text(if (initialNode != null) "Probe & save" else "Probe & add")
                    }
                }
            }
        },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                if (onRemoveCustomHost != null) {
                    TextButton(onClick = { confirmRemoveHost = true }, enabled = !isDetecting) {
                        Text("Remove", color = AppColors.danger)
                    }
                }
                TextButton(onClick = onDismiss, enabled = !isDetecting) { Text("Cancel") }
            }
        }
    )
    if (confirmRemoveHost && onRemoveCustomHost != null) {
        AlertDialog(
            onDismissRequest = { confirmRemoveHost = false },
            title = { Text("Remove ${initialNode?.hostname ?: "host"}?") },
            text = { Text("Removes this custom host, its saved SSH login and its cached metrics from this device.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmRemoveHost = false
                    onRemoveCustomHost()
                }) { Text("Remove", color = AppColors.danger) }
            },
            dismissButton = { TextButton(onClick = { confirmRemoveHost = false }) { Text("Cancel") } }
        )
    }
}

private val IPV4_LITERAL_REGEX = Regex("""^\d+\.\d+\.\d+\.\d+$""")
