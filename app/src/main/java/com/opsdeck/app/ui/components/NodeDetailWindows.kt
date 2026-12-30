package com.opsdeck.app.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.model.IpTargetType
import com.opsdeck.app.model.NodeCapabilities
import com.opsdeck.app.ops.ServerTask
import com.opsdeck.app.ui.vpn.RealitySniTesterDialog

/** Which sheets and dialogs of the node page are open. */
@Stable
internal class NodeDetailWindows(
    diagnostics: MutableState<Boolean>,
    files: MutableState<Boolean>,
    logs: MutableState<Boolean>,
    proxyLink: MutableState<Boolean>,
    realityName: MutableState<Boolean>,
    ipChange: MutableState<Boolean>,
    ipChangeTarget: MutableState<IpTargetType>
) {
    var isDiagnosticsOpen by diagnostics
    var isFilesOpen by files
    var isLogsOpen by logs
    var isProxyLinkOpen by proxyLink
    var isRealityNameOpen by realityName
    var isIpChangeOpen by ipChange
    var ipToChange by ipChangeTarget
        private set
    var taskToConfirm by mutableStateOf<ServerTask?>(null)
    var isRemovalAsked by mutableStateOf(false)

    val hasChildSheet: Boolean get() = isDiagnosticsOpen || isFilesOpen || isLogsOpen

    fun openIpChange(target: IpTargetType) {
        ipToChange = target
        isIpChangeOpen = true
    }
}

/** An open window comes back when Android closed the app meanwhile; a question that waits for an answer does not. */
@Composable
internal fun rememberNodeDetailWindows(hostname: String, isChangingIp: () -> Boolean): NodeDetailWindows {
    val diagnostics = rememberSaveable(hostname) { mutableStateOf(false) }
    val proxyLink = rememberSaveable(hostname) { mutableStateOf(false) }
    val realityName = rememberSaveable(hostname) { mutableStateOf(false) }
    val files = rememberSaveable(hostname) { mutableStateOf(false) }
    val logs = rememberSaveable(hostname) { mutableStateOf(false) }
    // Shows again after the app lock closed this sheet during an IP change, so its result is not missed
    val ipChange = rememberSaveable(hostname) { mutableStateOf(isChangingIp()) }
    val ipChangeTarget = rememberSaveable(hostname) { mutableStateOf(IpTargetType.PUBLIC_IP) }
    return remember(hostname) { NodeDetailWindows(diagnostics, files, logs, proxyLink, realityName, ipChange, ipChangeTarget) }
}

/** The sheet that is open in place of the node page: two bottom sheets at once would lie on top of each other. */
@Composable
internal fun NodeChildSheet(node: FleetNode, windows: NodeDetailWindows) {
    when {
        windows.isDiagnosticsOpen -> NetworkDiagnosticsSheet(initialNode = node, onDismiss = { windows.isDiagnosticsOpen = false })
        windows.isFilesOpen -> SftpExplorerSheet(node = node, onDismiss = { windows.isFilesOpen = false })
        windows.isLogsOpen -> SystemLogsSheet(node = node, onDismiss = { windows.isLogsOpen = false })
    }
}

/** The dialogs above the node page. */
@Composable
internal fun NodeDetailDialogs(
    node: FleetNode,
    caps: NodeCapabilities,
    windows: NodeDetailWindows,
    onCopyText: (String) -> Unit,
    onApplyRealityName: suspend (String) -> Result<String>,
    onRunTask: (ServerTask) -> Unit,
    onRemoveCustomNode: ((FleetNode) -> Unit)?
) {
    if (windows.isProxyLinkOpen && caps.hasXrayProxy) {
        ProxyConfigDialog(node = node, onDismiss = { windows.isProxyLinkOpen = false }, onCopyText = onCopyText)
    }
    if (windows.isRealityNameOpen && caps.hasRealityXray) {
        RealitySniTesterDialog(
            targetHostname = node.hostname,
            actionLabel = "copy its name",
            onApplyAppAndServer = onApplyRealityName,
            onSelectDomain = { sni ->
                onCopyText(sni)
                windows.isRealityNameOpen = false
            },
            onDismiss = { windows.isRealityNameOpen = false }
        )
    }
    if (windows.isIpChangeOpen) {
        MigrateIpDialog(node = node, initialTargetType = windows.ipToChange, onDismiss = { windows.isIpChangeOpen = false })
    }
    if (windows.isRemovalAsked && onRemoveCustomNode != null) {
        ConfirmActionDialog(
            title = "Remove ${node.hostname}?",
            message = "Removes ${node.hostname}, its saved SSH login and its history from this phone. The server itself is not touched.",
            confirmLabel = "Remove",
            onConfirm = {
                windows.isRemovalAsked = false
                onRemoveCustomNode(node)
            },
            onDismiss = { windows.isRemovalAsked = false }
        )
    }
    windows.taskToConfirm?.let { task ->
        ServerTaskQuestion(task, node.hostname, onConfirm = { onRunTask(task) }, onDismiss = { windows.taskToConfirm = null })
    }
}
