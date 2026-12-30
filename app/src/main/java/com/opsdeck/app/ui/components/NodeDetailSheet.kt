package com.opsdeck.app.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.model.MetricSample
import com.opsdeck.app.model.NodeCapabilities
import com.opsdeck.app.ops.ServerTask
import com.opsdeck.app.ui.theme.Spacing
import com.opsdeck.app.vpn.RealitySniServerUpdater

@Composable
fun NodeDetailSheet(
    node: FleetNode?,
    onDismiss: () -> Unit,
    onCopyText: (String) -> Unit,
    onNodeUpdated: (FleetNode) -> Unit = {},
    onOpenSshTerminal: ((FleetNode) -> Unit)? = null,
    history: List<MetricSample> = emptyList(),
    onRemoveCustomNode: ((FleetNode) -> Unit)? = null,
    nodeDetailViewModel: NodeDetailViewModel = viewModel()
) {
    if (node == null) return

    val context = LocalContext.current
    val banner = rememberErrorBoundary()
    val messenger = LocalAppMessenger.current
    val scrollState = rememberScrollState()
    val windows = rememberNodeDetailWindows(node.hostname) { nodeDetailViewModel.isChangingIp(node.hostname) }
    val detailState by nodeDetailViewModel.uiState.collectAsStateWithLifecycle()
    val isCustomHost = remember(node.hostname) { nodeDetailViewModel.isCustomHost(node.hostname) }

    if (windows.hasChildSheet) {
        NodeChildSheet(node, windows)
        return
    }

    fun report(tell: ErrorBoundaryController.() -> Unit) {
        banner.tell()
        banner.passOnIfHidden(messenger, context)
    }

    fun refreshNode() = nodeDetailViewModel.refreshNode(node = node, onNodeUpdated = onNodeUpdated)

    fun runTask(task: ServerTask) = nodeDetailViewModel.runTask(
        node = node,
        task = task,
        onClearBanner = { banner.clear() },
        onSuccess = { text -> report { reportSuccess(text) } },
        onMessage = { text -> report { reportMessage(text) } },
        onError = { error -> report { reportError(error) } },
        onNodeUpdated = onNodeUpdated
    )

    fun start(task: ServerTask) {
        if (task.question == null) runTask(task) else windows.taskToConfirm = task
    }

    val isRefreshing = detailState.isRefreshing(node.hostname)
    val caps = remember(node) { NodeCapabilities.forNode(node) }
    val sshRevision by nodeDetailViewModel.sshStateRevision.collectAsStateWithLifecycle()
    val sshSession = remember(node, sshRevision) { node.liveSshSessionStatus(nodeDetailViewModel.sshStatus(node)) }
    val checkFailure = remember(node, sshRevision) { node.checkFailure(nodeDetailViewModel.sshStatus(node)) }

    AppBottomSheet(onDismiss = onDismiss) {
        // Above the scrolling part, so a result is seen wherever the page is scrolled to
        ErrorBoundaryBanner(
            controller = banner,
            onRetry = { refreshNode() },
            modifier = Modifier.padding(start = Spacing.lg, end = Spacing.lg, bottom = Spacing.md)
        )
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(scrollState)
                .padding(horizontal = Spacing.lg),
            verticalArrangement = Arrangement.spacedBy(Spacing.md)
        ) {
            NodeDetailHeader(node, onDismiss)
            NodeStateLines(node, isRefreshing = isRefreshing, sshSession = sshSession, checkFailure = checkFailure)
            NodeQuickActions(
                windows = windows,
                supportsSsh = caps.supportsSsh,
                isRefreshing = isRefreshing,
                onOpenTerminal = onOpenSshTerminal?.let { open -> { open(node) } },
                onRefresh = { refreshNode() }
            )
            NodeLoadCard(node)
            NodeHistoryCard(node.hostname, history)
            NodeToolsGroup(node, caps, windows)
            NodeMaintenanceGroup(
                caps = caps,
                runningTask = detailState.maintenanceTaskOn(node.hostname),
                onStart = { task -> start(task) },
                onRemove = if (isCustomHost && onRemoveCustomNode != null) ({ windows.isRemovalAsked = true }) else null
            )
            if (node.ociCloudInfo.isOci) NodeOracleCloudCard(node.ociCloudInfo)
            NodeFirewallCard(node.hostname, node.resources)
            NodeAddressesCard(node, windows, onCopyText)
            LocalPortForwardCard(node = node)
            DockerComposeCard(node = node, state = remember(node.hostname) { nodeDetailViewModel.composeState(node.hostname) })
            NodeSystemCard(node, caps)
            Spacer(Modifier.height(Spacing.xl))
        }
    }

    NodeDetailDialogs(
        node = node,
        caps = caps,
        windows = windows,
        onCopyText = onCopyText,
        onApplyRealityName = { sni ->
            RealitySniServerUpdater.updateServerAndAppSni(context, node, sni).also { result ->
                report {
                    result.onSuccess { text -> reportSuccess(text) }
                        .onFailure { error -> reportMessage(error.localizedMessage ?: "SNI update failed") }
                }
            }
        },
        onRunTask = { task -> runTask(task) },
        onRemoveCustomNode = onRemoveCustomNode
    )
}
