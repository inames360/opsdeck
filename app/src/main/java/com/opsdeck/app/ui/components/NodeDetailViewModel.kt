package com.opsdeck.app.ui.components

import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import androidx.compose.runtime.Immutable
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.opsdeck.app.model.AppContainer
import com.opsdeck.app.model.FleetMetricsHistory
import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.model.RestartCheck
import com.opsdeck.app.model.SshConnectionManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.opsdeck.app.ops.ServerTask

@Immutable
data class NodeDetailUiState(
    /** One view model serves the sheets of all nodes, so what runs is kept by node (lower-case name). */
    val refreshingHosts: Set<String> = emptySet(),
    val maintenanceTasks: Map<String, String> = emptyMap()
) {
    fun isRefreshing(hostname: String): Boolean = hostname.lowercase() in refreshingHosts
    fun maintenanceTaskOn(hostname: String): String? = maintenanceTasks[hostname.lowercase()]
}

/**
 * Feature ViewModel for [NodeDetailSheet], owning per-node telemetry refresh and service/reboot
 * maintenance actions inside [viewModelScope] via constructor-injected [AppContainer] gateways.
 */
class NodeDetailViewModel(
    application: Application,
    private val container: AppContainer
) : AndroidViewModel(application) {

    constructor(application: Application) : this(application, AppContainer.get(application.applicationContext))

    private val appContext = application.applicationContext
    private val _uiState = MutableStateFlow(NodeDetailUiState())
    val uiState: StateFlow<NodeDetailUiState> = _uiState.asStateFlow()

    private val composeStates = mutableMapOf<String, DockerComposeState>()

    /** Kept here, because an update of a stack goes on while its card is not on the screen. */
    fun composeState(hostname: String): DockerComposeState =
        composeStates.getOrPut(hostname.lowercase()) { DockerComposeState(container.sshSession, viewModelScope, appContext) }

    fun isCustomHost(hostname: String): Boolean = !container.nodeTelemetryGateway.isBuiltInNode(hostname)

    /** Also true for a change that has ended while its result was not seen yet. */
    fun isChangingIp(hostname: String): Boolean = container.ipChanges.state.value?.hostname.equals(hostname, ignoreCase = true)

    /** Changes each time [sshStatus] may have a new answer. */
    val sshStateRevision: StateFlow<Long> get() = container.sshSession.stateRevision

    fun sshStatus(node: FleetNode): SshConnectionManager.ServerStatus? = container.sshSession.connectionStatus(node)

    fun refreshNode(
        node: FleetNode,
        onNodeUpdated: (FleetNode) -> Unit
    ) {
        val key = node.hostname.lowercase()
        if (key in _uiState.value.refreshingHosts) return
        _uiState.update { it.copy(refreshingHosts = it.refreshingHosts + key) }
        viewModelScope.launch {
            try {
                checkNode(node, onNodeUpdated)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                com.opsdeck.app.model.SafeLog.w("NodeDetailViewModel", "refreshNode failed for ${node.hostname}", e)
            } finally {
                _uiState.update { it.copy(refreshingHosts = it.refreshingHosts - key) }
            }
        }
    }

    private suspend fun checkNode(node: FleetNode, onNodeUpdated: (FleetNode) -> Unit) {
        container.nodeTelemetryGateway.clearNetworkBackoff(node)
        val checked = container.nodeTelemetryGateway.refreshNodeTelemetry(node)
        onNodeUpdated(checked)
        // Without a network on the phone a failed check says nothing about the node
        if (checked.isOnline || hasNetwork()) {
            withContext(container.dispatchers.io) { FleetMetricsHistory.record(appContext, listOf(checked)) }
        }
    }

    private fun hasNetwork(): Boolean =
        (appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager)?.activeNetwork != null

    fun runTask(
        node: FleetNode,
        task: ServerTask,
        onClearBanner: () -> Unit,
        onSuccess: (String) -> Unit,
        onMessage: (String) -> Unit,
        onError: (Throwable) -> Unit,
        onNodeUpdated: (FleetNode) -> Unit
    ) {
        val key = node.hostname.lowercase()
        if (key in _uiState.value.maintenanceTasks) return
        _uiState.update { it.copy(maintenanceTasks = it.maintenanceTasks + (key to task.label)) }
        viewModelScope.launch {
            onClearBanner()
            try {
                val cmdResult = container.sshTransportGateway.execute(node, task.command, task.timeoutMs, appContext)
                // SSH may run through this Xray, and then the restart also cuts off its own answer
                val hasRestarted = task == ServerTask.RESTART_XRAY && RestartCheck.isAnswerLost(cmdResult) &&
                    RestartCheck.confirm(container.sshSession, node, RestartCheck.XRAY_STATUS, appContext, RestartCheck::hasJustStarted)
                if (!hasRestarted && (!cmdResult.isSuccess || cmdResult.toLegacyString().startsWith("ERROR:"))) {
                    onMessage("${task.label} failed on ${node.hostname}: ${RestartCheck.failureText(cmdResult)}")
                } else {
                    onSuccess(task.doneText(node.hostname))
                    if (task == ServerTask.REBOOT) {
                        container.nodeTelemetryGateway.disconnectNode(node, "reboot")
                        onNodeUpdated(
                            node.copy(
                                status = "offline",
                                resources = node.resources.copy(rebootRequired = false)
                            )
                        )
                    } else {
                        checkNode(node, onNodeUpdated)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onError(e)
            } finally {
                _uiState.update { it.copy(maintenanceTasks = it.maintenanceTasks - key) }
            }
        }
    }
}
