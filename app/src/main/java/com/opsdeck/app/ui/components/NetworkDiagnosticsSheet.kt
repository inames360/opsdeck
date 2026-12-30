package com.opsdeck.app.ui.components

import com.opsdeck.app.model.AppContainer
import com.opsdeck.app.model.SafeLog
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Radar
import androidx.compose.material.icons.filled.Route
import androidx.compose.material.icons.filled.Router
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.model.IpAddressValidator
import com.opsdeck.app.model.RealNetworkProbeEngine
import com.opsdeck.app.ui.theme.AppColors
import com.opsdeck.app.ui.theme.AppTextStyles
import com.opsdeck.app.ui.theme.Spacing
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

data class TracerouteHop(
    val hopNumber: Int,
    val ip: String,
    val hostname: String,
    val rttMs: Int,
    val isTarget: Boolean = false
)

data class PortScanResult(
    val port: Int,
    val serviceName: String,
    val isOpen: Boolean,
    val rttMs: Long,
    val statusText: String
)

private val COMMON_PORTS = listOf(
    21 to "FTP File Transfer",
    22 to "SSH (Standard)",
    25 to "SMTP Mail",
    53 to "DNS Name Resolution",
    80 to "HTTP Ingress",
    110 to "POP3 Mail",
    143 to "IMAP Mail",
    443 to "HTTPS / Xray REALITY",
    465 to "SMTPS Secure Mail",
    587 to "SMTP Submission",
    993 to "IMAPS Secure Mail",
    995 to "POP3S Secure Mail",
    1194 to "OpenVPN Tunnel",
    2222 to "SSH (Managed / Alt)",
    2375 to "Docker Engine HTTP",
    2376 to "Docker Engine TLS",
    3000 to "Grafana Monitoring",
    3306 to "MySQL / MariaDB",
    3389 to "RDP Remote Desktop",
    4000 to "LiteLLM AI Gateway",
    5432 to "PostgreSQL Database",
    5900 to "VNC Remote Desktop",
    6379 to "Redis Key-Value Cache",
    6443 to "Kubernetes API Server",
    8080 to "HTTP Web Proxy / Alt",
    8443 to "HTTPS Alt / Cloudflare",
    9000 to "Portainer Management",
    9090 to "Prometheus Metrics",
    11434 to "Ollama Local LLM AI",
    27017 to "MongoDB Database",
    41641 to "Tailscale Peer",
    51820 to "WireGuard VPN"
)

@Composable
fun NetworkDiagnosticsSheet(
    initialNode: FleetNode? = null,
    onDismiss: () -> Unit,
    // Disabled by default (Invariant 1): opening the sheet never probes TCP/traceroute until the user taps Run test
    autoRun: Boolean = false,
    onNodeUpdated: ((FleetNode) -> Unit)? = null
) {
    val context = LocalContext.current
    val fleetRepo = remember(context) { AppContainer.get(context).fleetRepository }
    val scope = rememberCoroutineScope()
    val banner = rememberErrorBoundary()
    val scrollState = rememberScrollState()

    // Default to the node's Public IP instead of Tailscale IP for maximum reachability
    val nodeKey = initialNode?.hostname
    var targetHost by remember(nodeKey) { mutableStateOf(initialNode?.let { it.publicIp.ifBlank { it.tailscaleIp } }.orEmpty()) }
    var customPortInput by remember(nodeKey) { mutableStateOf((initialNode?.sshPort ?: com.opsdeck.app.config.AppCatalog.current.nodes.defaultSshPort).toString()) }
    val effectivePort = remember(customPortInput) { customPortInput.toIntOrNull()?.coerceIn(1, 65535) ?: com.opsdeck.app.config.AppCatalog.current.nodes.defaultSshPort }

    var isTesting by remember { mutableStateOf(false) }
    var isScanning by remember { mutableStateOf(false) }

    var tcpStatus by remember { mutableStateOf("Pending probe...") }
    var tcpOpen by remember { mutableStateOf<Boolean?>(null) }
    var dnsResolvedIp by remember(nodeKey) { mutableStateOf(targetHost.takeIf { IpAddressValidator.isValidIp(it) }.orEmpty()) }
    var tracerouteNotice by remember { mutableStateOf<String?>(null) }

    val tracerouteHops = remember { mutableStateListOf<TracerouteHop>() }
    val portScanResults = remember { mutableStateListOf<PortScanResult>() }

    fun runDiagnostics() {
        val cleanTarget = targetHost.trim()
        if (cleanTarget.isBlank() || isTesting) return
        scope.launch {
            isTesting = true
            tcpOpen = null // TCP card shows its own result as soon as the handshake finishes (before the slow traceroute)
            tracerouteHops.clear()
            tracerouteNotice = null
            banner.clear()
            try {
                // 1. Real Native DNS Resolution
                dnsResolvedIp = RealNetworkProbeEngine.resolveDns(cleanTarget)
                val isIpAddress = dnsResolvedIp.matches(IPV4_LITERAL_REGEX) || dnsResolvedIp.contains(":")
                val isHostDomain = !cleanTarget.matches(IPV4_LITERAL_REGEX) && !cleanTarget.contains(":")
                if (isHostDomain && !isIpAddress) {
                    tcpStatus = "UNRESOLVED 🔴 (DNS failed)"
                    tcpOpen = false
                    tracerouteNotice = "DNS resolution failed. Target is unreachable."
                    return@launch
                }

                // 2. Real TCP Handshake Probe
                val (isOpen, _, statusText) = RealNetworkProbeEngine.probeTcpHandshake(dnsResolvedIp, effectivePort, 3000)
                tcpStatus = statusText
                tcpOpen = isOpen

                // 3. Real ICMP / System Route Probe
                val (realHops, notice) = RealNetworkProbeEngine.probeTraceroute(dnsResolvedIp)
                tracerouteHops.addAll(realHops)
                tracerouteNotice = notice

                // The time and number of a router on the way say nothing about the server
                if (realHops.lastOrNull()?.isTarget == true) {
                    val savedNodes = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        fleetRepo.loadSavedNodes(context)
                    }
                    // Prefer the live in-memory node passed to the sheet so fresh telemetry isn't reverted to the disk copy
                    val matchedNode = initialNode?.takeIf {
                        cleanTarget.equals(it.publicIp, ignoreCase = true) ||
                            cleanTarget.equals(it.tailscaleIp, ignoreCase = true) ||
                            cleanTarget.equals(it.hostname, ignoreCase = true) ||
                            cleanTarget.equals(it.cloudflareDns.record, ignoreCase = true) ||
                            dnsResolvedIp.equals(it.publicIp, ignoreCase = true) ||
                            dnsResolvedIp.equals(it.tailscaleIp, ignoreCase = true)
                    } ?: savedNodes.find {
                        cleanTarget.equals(it.publicIp, ignoreCase = true) ||
                            cleanTarget.equals(it.tailscaleIp, ignoreCase = true) ||
                            cleanTarget.equals(it.hostname, ignoreCase = true) ||
                            cleanTarget.equals(it.cloudflareDns.record, ignoreCase = true) ||
                            dnsResolvedIp.equals(it.publicIp, ignoreCase = true) ||
                            dnsResolvedIp.equals(it.tailscaleIp, ignoreCase = true)
                    }?.let { diskNode ->
                        initialNode?.takeIf { it.hostname.equals(diskNode.hostname, ignoreCase = true) } ?: diskNode
                    }
                    if (matchedNode != null) {
                        val lastRtt = realHops.last().rttMs
                        val validPing = lastRtt > 0 &&
                            RealNetworkProbeEngine.validatePingSanity(
                                matchedNode,
                                lastRtt.toLong(),
                                matchedNode.networkSpeed.lastMeasuredRoute,
                                dnsResolvedIp
                            )
                        val updatedNode = matchedNode.copy(
                            networkSpeed = matchedNode.networkSpeed.copy(
                                hopCount = realHops.hopsToTarget() ?: matchedNode.networkSpeed.hopCount,
                                pingMs = if (validPing) lastRtt else matchedNode.networkSpeed.pingMs
                            )
                        )
                        onNodeUpdated?.invoke(updatedNode)
                        val updatedList = savedNodes.map {
                            if (it.hostname.equals(updatedNode.hostname, ignoreCase = true)) updatedNode else it
                        }
                        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                            fleetRepo.saveNodesCache(context, updatedList)
                        }
                    }
                }

            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                tcpOpen = false
                tcpStatus = "Probe failed: ${e.localizedMessage ?: e.javaClass.simpleName}"
            } finally {
                isTesting = false
            }
        }
    }

    fun runNmapScan() {
        val cleanTarget = targetHost.trim()
        if (cleanTarget.isBlank() || isScanning) return
        scope.launch {
            isScanning = true
            portScanResults.clear()
            banner.clear()
            try {
                dnsResolvedIp = RealNetworkProbeEngine.resolveDns(cleanTarget)
                val isIpAddress = dnsResolvedIp.matches(IPV4_LITERAL_REGEX) || dnsResolvedIp.contains(":")
                val isHostDomain = !cleanTarget.matches(IPV4_LITERAL_REGEX) && !cleanTarget.contains(":")
                if (isHostDomain && !isIpAddress) {
                    banner.reportMessage("DNS resolution failed for $cleanTarget. Target is unreachable.")
                    return@launch
                }

                try {
                    SafeLog.d("SbDiagnostics", "[PORTSCAN_START] [SCAN_START] target=$cleanTarget resolved=$dnsResolvedIp totalPorts=${COMMON_PORTS.size}")
                } catch (t: Throwable) { com.opsdeck.app.model.SafeLog.w("Diagnostics", "probe", t) }
                
                val semaphore = Semaphore(16)
                
                coroutineScope {
                    COMMON_PORTS.map { (port, service) ->
                        async(Dispatchers.IO) {
                            semaphore.withPermit {
                                try {
                                    val (isOpen, rtt, status) = RealNetworkProbeEngine.probeTcpHandshake(dnsResolvedIp, port, 1500)
                                    val res = PortScanResult(port, service, isOpen, rtt, status)
                                    try {
                                        val logTag = when {
                                            isOpen -> "SCAN_SUCCESS"
                                            status.contains("TIMEOUT") -> "SCAN_TIMEOUT"
                                            else -> "SCAN_FAILURE"
                                        }
                                        SafeLog.d("SbDiagnostics", "[$logTag] [PORTSCAN_RESULT] port=$port service=$service open=$isOpen rtt=${rtt}ms status=$status")
                                    } catch (t: Throwable) { com.opsdeck.app.model.SafeLog.w("Diagnostics", "probe", t) }
                                    withContext(Dispatchers.Main) {
                                        portScanResults.add(res)
                                    }
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    try { SafeLog.d("SbDiagnostics", "[SCAN_FAILURE] [PORTSCAN_ERROR] port=$port error=${e.localizedMessage}") } catch (t: Throwable) { com.opsdeck.app.model.SafeLog.w("Diagnostics", "probe", t) }
                                    val res = PortScanResult(port, service, false, -1L, "CLOSED 🔴 (Error)")
                                    withContext(Dispatchers.Main) {
                                        portScanResults.add(res)
                                    }
                                }
                            }
                        }
                    }.awaitAll()
                }
                try { SafeLog.d("SbDiagnostics", "[PORTSCAN_COMPLETE] target=$dnsResolvedIp openCount=${portScanResults.count { it.isOpen }}/${portScanResults.size}") } catch (t: Throwable) { com.opsdeck.app.model.SafeLog.w("Diagnostics", "probe", t) }

            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                banner.reportMessage("Port scan failed: ${e.localizedMessage ?: e.javaClass.simpleName}")
            } finally {
                isScanning = false
            }
        }
    }

    // Auto-run probe when sheet is opened
    LaunchedEffect(Unit) {
        if (autoRun) runDiagnostics()
    }

    val standardPorts = listOf(22, 2222, 443, 80, 41641, 8080)
    val isBusy = isTesting || isScanning
    val canCheck = !isBusy && targetHost.isNotBlank()

    AppBottomSheet(onDismiss = onDismiss) {
        SheetHeader(
            title = "Network diagnostics",
            subtitle = "Can this phone reach a server?",
            icon = Icons.Default.Radar,
            onClose = onDismiss
        )

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(scrollState)
                .padding(horizontal = Spacing.lg),
            verticalArrangement = Arrangement.spacedBy(Spacing.md)
        ) {
            // Target: host, port, presets and the two probe actions
            AppCard(modifier = Modifier.fillMaxWidth()) {
                SectionHeader(title = "Target", subtitle = "Address and port to check")
                Spacer(Modifier.height(Spacing.md))
                Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                    OutlinedTextField(
                        value = targetHost,
                        onValueChange = {
                            targetHost = it
                            tcpOpen = null
                            // All results below belong to the old address
                            dnsResolvedIp = ""
                            tracerouteHops.clear()
                            tracerouteNotice = null
                            portScanResults.clear()
                            banner.clear()
                        },
                        enabled = !isBusy,
                        modifier = Modifier.weight(2f),
                        label = { Text("Host or IP") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next)
                    )
                    OutlinedTextField(
                        value = customPortInput,
                        onValueChange = {
                            customPortInput = it.filter { c -> c.isDigit() }
                            tcpOpen = null
                        },
                        enabled = !isBusy,
                        modifier = Modifier.weight(1f),
                        label = { Text("Port") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done)
                    )
                }
                Spacer(Modifier.height(Spacing.md))
                Text(text = "Common ports", style = MaterialTheme.typography.labelMedium, color = AppColors.textSecondary)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
                ) {
                    standardPorts.forEach { port ->
                        val selected = effectivePort == port
                        FilterChip(
                            selected = selected,
                            onClick = {
                                customPortInput = "$port"
                                tcpOpen = null
                            },
                            enabled = !isBusy,
                            label = { Text("$port") },
                            leadingIcon = if (selected) {
                                {
                                    Icon(
                                        imageVector = Icons.Default.Check,
                                        contentDescription = null,
                                        modifier = Modifier.size(FilterChipDefaults.IconSize)
                                    )
                                }
                            } else {
                                null
                            }
                        )
                    }
                }
                Spacer(Modifier.height(Spacing.sm))
                Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                    Button(
                        onClick = { runDiagnostics() },
                        enabled = canCheck,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp),
                        contentPadding = PaddingValues(horizontal = Spacing.md, vertical = Spacing.sm)
                    ) {
                        if (isTesting) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(Spacing.sm))
                            Text(text = "Checking…", maxLines = 1, overflow = TextOverflow.Ellipsis)
                        } else {
                            Text(text = "Check port $effectivePort", maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    FilledTonalButton(
                        onClick = { runNmapScan() },
                        enabled = canCheck,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp),
                        contentPadding = PaddingValues(horizontal = Spacing.md, vertical = Spacing.sm)
                    ) {
                        if (isScanning) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(Spacing.sm))
                            Text(text = "Scanning…", maxLines = 1, overflow = TextOverflow.Ellipsis)
                        } else {
                            Text(text = "Scan ${COMMON_PORTS.size} ports", maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
                if (targetHost.isBlank()) {
                    Text(
                        text = "Enter an address first",
                        style = MaterialTheme.typography.bodySmall,
                        color = AppColors.textSecondary,
                        modifier = Modifier.padding(top = Spacing.xs)
                    )
                }
            }

            ErrorBoundaryBanner(controller = banner, onRetry = { runNmapScan() })

            // Summary: TCP handshake and DNS resolution side by side, equal height
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(IntrinsicSize.Min),
                horizontalArrangement = Arrangement.spacedBy(Spacing.md)
            ) {
                val tcpPending = tcpOpen == null
                ProbeSummaryCard(
                    icon = Icons.Default.Router,
                    label = "Port $effectivePort",
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                ) {
                    StatusChip(
                        text = when {
                            tcpPending -> "Pending"
                            tcpOpen == true -> "Open"
                            else -> "Closed"
                        },
                        level = when {
                            tcpPending -> StatusLevel.UNKNOWN
                            tcpOpen == true -> StatusLevel.OK
                            else -> StatusLevel.CRITICAL
                        }
                    )
                    Spacer(Modifier.height(Spacing.sm))
                    if (isTesting && tcpOpen == null) {
                        ShimmerBox(
                            Modifier
                                .fillMaxWidth(0.8f)
                                .height(12.dp)
                        )
                    } else {
                        Text(
                            text = if (tcpOpen == null) "Not checked yet" else probeStatusDetail(tcpStatus),
                            style = MaterialTheme.typography.bodySmall,
                            color = AppColors.textSecondary,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                ProbeSummaryCard(
                    icon = Icons.Default.Dns,
                    label = "DNS",
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                ) {
                    Text(
                        text = dnsResolvedIp.ifBlank { "--" },
                        style = MaterialTheme.typography.titleSmall.merge(AppTextStyles.mono),
                        color = AppColors.textPrimary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(Modifier.height(Spacing.xs))
                    Text(text = "Resolved address", style = MaterialTheme.typography.bodySmall, color = AppColors.textSecondary)
                }
            }

            // Port scan
            if (isScanning || portScanResults.isNotEmpty()) {
                AppCard(modifier = Modifier.fillMaxWidth()) {
                    SectionHeader(
                        title = "Port scan",
                        subtitle = if (isScanning) {
                            "Scanning ${COMMON_PORTS.size} common service ports… (${portScanResults.size}/${COMMON_PORTS.size})"
                        } else {
                            "${portScanResults.count { it.isOpen }} of ${portScanResults.size} open"
                        }
                    )
                    Spacer(Modifier.height(Spacing.sm))
                    if (isScanning && portScanResults.isEmpty()) {
                        DiagnosticsSkeletonRows(count = 4)
                    } else {
                        val sortedResults = portScanResults.sortedWith(compareByDescending<PortScanResult> { it.isOpen }.thenBy { it.port })
                        sortedResults.forEachIndexed { index, result ->
                            PortScanRow(result = result, showDivider = index < sortedResults.lastIndex)
                        }
                        if (isScanning) {
                            Spacer(Modifier.height(Spacing.sm))
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                                CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.dp, color = AppColors.primary)
                            }
                        }
                    }
                }
            }

            // Route
            AppCard(modifier = Modifier.fillMaxWidth()) {
                val hopCount = tracerouteHops.size
                SectionHeader(
                    title = "Route",
                    subtitle = when {
                        isTesting -> "Tracing route…"
                        hopCount == 0 -> null
                        else -> routeSummary(tracerouteHops, dnsResolvedIp)
                    }
                )
                // Fallback notice (non-root ICMP TTL probing is often restricted by Android)
                tracerouteNotice?.let { notice ->
                    Spacer(Modifier.height(Spacing.md))
                    RouteFallbackNotice(text = notice)
                }
                when {
                    isTesting && hopCount == 0 -> {
                        Spacer(Modifier.height(Spacing.md))
                        DiagnosticsSkeletonRows(count = 3)
                    }
                    // The notice above already says why there is no route
                    hopCount == 0 && tracerouteNotice != null -> Unit
                    hopCount == 0 -> EmptyState(
                        icon = Icons.Default.Route,
                        title = "No route yet",
                        message = "Check a port to see the route."
                    )
                    else -> {
                        Spacer(Modifier.height(Spacing.sm))
                        tracerouteHops.forEachIndexed { index, hop ->
                            RouteHopRow(hop = hop, showDivider = index < tracerouteHops.lastIndex)
                        }
                    }
                }
            }

            SafeLogWarningsCard()

            Spacer(Modifier.height(Spacing.xl))
        }
    }
}

/** Compact half-width result card: tinted icon + label, then the result itself. Read as one item by TalkBack. */
@Composable
private fun ProbeSummaryCard(
    icon: ImageVector,
    label: String,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    AppCard(
        modifier = modifier.semantics(mergeDescendants = true) {},
        contentPadding = PaddingValues(Spacing.md)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(imageVector = icon, contentDescription = null, tint = AppColors.primary, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = AppColors.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Spacer(Modifier.height(Spacing.sm))
        content()
    }
}

@Composable
private fun PortScanRow(result: PortScanResult, showDivider: Boolean) {
    Column {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .semantics(mergeDescendants = true) {},
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.md)
        ) {
            Text(
                text = "${result.port}",
                style = MaterialTheme.typography.labelLarge.merge(AppTextStyles.mono),
                color = AppColors.textPrimary,
                modifier = Modifier.width(44.dp)
            )
            Text(
                text = result.serviceName,
                style = MaterialTheme.typography.bodyMedium,
                color = AppColors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            if (result.isOpen && result.rttMs >= 0) {
                Text(text = "${result.rttMs} ms", style = AppTextStyles.mono, color = AppColors.textSecondary)
            }
            // A closed port is normal for services a host doesn't run, so it reads neutral rather than critical
            StatusChip(
                text = if (result.isOpen) "Open" else "Closed",
                level = if (result.isOpen) StatusLevel.OK else StatusLevel.UNKNOWN
            )
        }
        if (showDivider) HorizontalDivider(color = AppColors.outline.copy(alpha = 0.6f))
    }
}

@Composable
private fun RouteHopRow(hop: TracerouteHop, showDivider: Boolean) {
    val badgeColor = if (hop.isTarget) StatusLevel.OK.color() else AppColors.primary
    val hostIsIp = hop.hostname == hop.ip
    Column {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .padding(vertical = Spacing.xs)
                .semantics(mergeDescendants = true) {},
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.md)
        ) {
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .background(badgeColor.softTint(), CircleShape)
                    .clearAndSetSemantics { contentDescription = if (hop.hopNumber > 0) "Hop ${hop.hopNumber}" else "Direct answer" },
                contentAlignment = Alignment.Center
            ) {
                Text(text = if (hop.hopNumber > 0) "${hop.hopNumber}" else "–", style = MaterialTheme.typography.labelMedium, color = badgeColor)
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = hop.hostname,
                    style = if (hostIsIp) {
                        MaterialTheme.typography.bodyMedium.merge(AppTextStyles.mono)
                    } else {
                        MaterialTheme.typography.bodyMedium
                    },
                    color = AppColors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (!hostIsIp) {
                    Text(
                        text = hop.ip,
                        style = AppTextStyles.mono,
                        color = AppColors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            if (hop.isTarget) StatusChip(text = "Target", level = StatusLevel.OK)
            Text(text = "${hop.rttMs} ms", style = AppTextStyles.mono, color = AppColors.textSecondary)
        }
        if (showDivider) HorizontalDivider(color = AppColors.outline.copy(alpha = 0.6f))
    }
}

/** Info-style inline notice, matching the banner's info tint. */
@Composable
private fun RouteFallbackNotice(text: String) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = AppColors.primary.softTint(),
        contentColor = AppColors.textPrimary
    ) {
        Row(
            modifier = Modifier.padding(horizontal = Spacing.md, vertical = Spacing.sm),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
        ) {
            Icon(imageVector = Icons.Default.Info, contentDescription = null, tint = AppColors.primary, modifier = Modifier.size(20.dp))
            Text(text = text, style = MaterialTheme.typography.bodySmall, color = AppColors.textPrimary)
        }
    }
}

/** Shimmer placeholders shaped like port / hop rows while a scan or trace is in flight. */
@Composable
private fun DiagnosticsSkeletonRows(count: Int) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .semantics { contentDescription = "Loading" },
        verticalArrangement = Arrangement.spacedBy(Spacing.md)
    ) {
        repeat(count) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Spacing.md)
            ) {
                ShimmerBox(Modifier.size(28.dp), CircleShape)
                ShimmerBox(
                    Modifier
                        .weight(1f)
                        .height(14.dp)
                )
                ShimmerBox(
                    Modifier
                        .width(56.dp)
                        .height(22.dp),
                    CircleShape
                )
            }
        }
    }
}

private val probeStatusCodes = listOf("OPEN", "CLOSED", "TIMEOUT", "UNREACHABLE", "UNRESOLVED")
private val IPV4_LITERAL_REGEX = Regex("""\d{1,3}\.\d{1,3}\.\d{1,3}\.\d{1,3}""")
private val socketTimeoutSuffix = Regex("""after (\d+)\s*ms$""")

/**
 * RealNetworkProbeEngine reports "OPEN 🟢 (12 ms)", "CLOSED 🔴 (reason)" or "TIMEOUT 🟡 (No SYN-ACK)". The chip already
 * says open or closed, so only the detail is shown, in sentence case; any other text ("Probe failed: …") is kept as is.
 */
private fun probeStatusDetail(statusText: String): String {
    val code = probeStatusCodes.firstOrNull { statusText.startsWith(it) } ?: return statusText
    var detail = statusText.substringAfter('(', "").removeSuffix(")").trim()
    // Android socket errors end with a readable reason: "… isConnected failed: ECONNREFUSED (Connection refused)"
    if (detail.endsWith(")") && '(' in detail) detail = detail.substringAfterLast('(').removeSuffix(")").trim()
    socketTimeoutSuffix.find(detail)?.let { return "No response after ${it.groupValues[1]} ms" }
    return when {
        code == "OPEN" -> if (detail.isEmpty()) "Handshake completed" else "Handshake in $detail"
        code == "TIMEOUT" -> "Timed out, no SYN-ACK"
        code == "UNREACHABLE" -> "No route to host"
        code == "UNRESOLVED" -> "DNS resolution failed"
        detail.isEmpty() -> "Connection refused"
        ' ' in detail -> detail.replaceFirstChar { it.titlecase(Locale.US) }
        else -> detail
    }
}
