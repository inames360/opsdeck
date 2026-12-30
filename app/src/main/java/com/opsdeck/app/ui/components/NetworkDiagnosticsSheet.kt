package com.opsdeck.app.ui.components

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Radar
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.opsdeck.app.config.AppCatalog
import com.opsdeck.app.model.AppContainer
import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.model.IpAddressValidator
import com.opsdeck.app.ui.theme.AppColors
import com.opsdeck.app.ui.theme.Spacing

private val QUICK_PORTS = listOf(22, 2222, 443, 80, 41641, 8080)

/** What is typed into the two fields. It starts with the public IP, which most phones can reach, and not the Tailscale IP. */
@Stable
private class DiagnosticsTarget(node: FleetNode?) {
    var host by mutableStateOf(node?.let { it.publicIp.ifBlank { it.tailscaleIp } }.orEmpty())
    var portText by mutableStateOf((node?.sshPort ?: AppCatalog.current.nodes.defaultSshPort).toString())

    val port: Int get() = portText.toIntOrNull()?.coerceIn(1, 65535) ?: AppCatalog.current.nodes.defaultSshPort

    /** Stands in the DNS card before the first check. */
    val firstIp: String = host.takeIf { IpAddressValidator.isValidIp(it) }.orEmpty()
}

@Composable
fun NetworkDiagnosticsSheet(
    initialNode: FleetNode? = null,
    onDismiss: () -> Unit,
    // Disabled by default (Invariant 1): opening the sheet never probes TCP/traceroute until the user taps Run test
    autoRun: Boolean = false
) {
    val model = sheetOwnedDiagnosticsModel()
    val state by model.uiState.collectAsStateWithLifecycle()
    val banner = rememberErrorBoundary()
    val scrollState = rememberScrollState()
    val nodeKey = initialNode?.hostname
    val target = remember(nodeKey) { DiagnosticsTarget(initialNode) }
    val resolvedIp = state.resolved?.takeIf { it.hostname == nodeKey }?.ip ?: target.firstIp

    fun checkPort() = model.checkPort(initialNode, target.host, target.port, onClearBanner = { banner.clear() })

    fun scanPorts() = model.scanPorts(
        node = initialNode,
        target = target.host,
        onClearBanner = { banner.clear() },
        onMessage = { banner.reportMessage(it) }
    )

    LaunchedEffect(Unit) {
        if (autoRun) checkPort()
    }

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
            AppCard(modifier = Modifier.fillMaxWidth()) {
                SectionHeader(title = "Target", subtitle = "Address and port to check")
                Spacer(Modifier.height(Spacing.md))
                TargetFields(
                    target = target,
                    enabled = !state.isBusy,
                    onHostChange = {
                        model.forgetResults(initialNode)
                        banner.clear()
                    },
                    onPortChange = { model.forgetPortResult() }
                )
                Spacer(Modifier.height(Spacing.sm))
                ProbeButtons(target = target, state = state, onCheckPort = { checkPort() }, onScanPorts = { scanPorts() })
            }
            ErrorBoundaryBanner(controller = banner, onRetry = { scanPorts() })
            ProbeSummaryRow(port = target.port, state = state, resolvedIp = resolvedIp)
            if (state.isScanning || state.ports.isNotEmpty()) {
                PortScanCard(isScanning = state.isScanning, results = state.ports)
            }
            RouteCard(state = state, resolvedIp = resolvedIp)
            SafeLogWarningsCard()
            Spacer(Modifier.height(Spacing.xl))
        }
    }
}

/** The view model goes with the sheet and not with the activity, so that a closed sheet stops its checks. */
@Composable
private fun sheetOwnedDiagnosticsModel(): NetworkDiagnosticsViewModel {
    val container = AppContainer.get(LocalContext.current)
    val owner = remember { SheetModelOwner() }
    DisposableEffect(owner) {
        onDispose { owner.viewModelStore.clear() }
    }
    return viewModel(viewModelStoreOwner = owner) { NetworkDiagnosticsViewModel(container) }
}

private class SheetModelOwner : ViewModelStoreOwner {
    override val viewModelStore: ViewModelStore = ViewModelStore()
}

@Composable
private fun TargetFields(target: DiagnosticsTarget, enabled: Boolean, onHostChange: () -> Unit, onPortChange: () -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
        OutlinedTextField(
            value = target.host,
            onValueChange = {
                target.host = it
                onHostChange()
            },
            enabled = enabled,
            modifier = Modifier.weight(2f),
            label = { Text("Host or IP") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next)
        )
        OutlinedTextField(
            value = target.portText,
            onValueChange = {
                target.portText = it.filter { c -> c.isDigit() }
                onPortChange()
            },
            enabled = enabled,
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
        QUICK_PORTS.forEach { port ->
            QuickPortChip(
                port = port,
                selected = target.port == port,
                enabled = enabled,
                onClick = {
                    target.portText = "$port"
                    onPortChange()
                }
            )
        }
    }
}

@Composable
private fun QuickPortChip(port: Int, selected: Boolean, enabled: Boolean, onClick: () -> Unit) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        enabled = enabled,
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

@Composable
private fun ProbeButtons(target: DiagnosticsTarget, state: NetworkDiagnosticsUiState, onCheckPort: () -> Unit, onScanPorts: () -> Unit) {
    val canCheck = !state.isBusy && target.host.isNotBlank()
    val padding = PaddingValues(horizontal = Spacing.md, vertical = Spacing.sm)
    Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
        val half = Modifier
            .weight(1f)
            .heightIn(min = 48.dp)
        Button(onClick = onCheckPort, enabled = canCheck, modifier = half, contentPadding = padding) {
            ProbeButtonLabel(isRunning = state.isTesting, text = if (state.isTesting) "Checking…" else "Check port ${target.port}")
        }
        FilledTonalButton(onClick = onScanPorts, enabled = canCheck, modifier = half, contentPadding = padding) {
            ProbeButtonLabel(isRunning = state.isScanning, text = if (state.isScanning) "Scanning…" else "Scan ${COMMON_PORTS.size} ports")
        }
    }
    if (target.host.isBlank()) {
        Text(
            text = "Enter an address first",
            style = MaterialTheme.typography.bodySmall,
            color = AppColors.textSecondary,
            modifier = Modifier.padding(top = Spacing.xs)
        )
    }
}

@Composable
private fun ProbeButtonLabel(isRunning: Boolean, text: String) {
    if (isRunning) {
        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
        Spacer(Modifier.width(Spacing.sm))
    }
    Text(text = text, maxLines = 1, overflow = TextOverflow.Ellipsis)
}
