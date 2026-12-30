package com.opsdeck.app.ui.components

import com.opsdeck.app.model.SshCommandCatalog
import com.opsdeck.app.model.SshCommands
import android.app.Application
import androidx.compose.runtime.Immutable
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.opsdeck.app.model.AppContainer
import com.opsdeck.app.model.FleetNode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

@Immutable
data class NodeDetailUiState(
    val isRefreshing: Boolean = false,
    val activeMaintenanceTask: String? = null
)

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

    fun isCustomHost(hostname: String): Boolean = !container.nodeTelemetryGateway.isBuiltInNode(hostname)

    fun refreshNode(
        node: FleetNode,
        onNodeUpdated: (FleetNode) -> Unit
    ) {
        if (_uiState.value.isRefreshing) return
        viewModelScope.launch {
            _uiState.update { it.copy(isRefreshing = true) }
            try {
                container.nodeTelemetryGateway.clearNetworkBackoff(node)
                onNodeUpdated(container.nodeTelemetryGateway.refreshNodeTelemetry(node))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                com.opsdeck.app.model.SafeLog.w("NodeDetailViewModel", "refreshNode failed for ${node.hostname}", e)
            } finally {
                _uiState.update { it.copy(isRefreshing = false) }
            }
        }
    }

    /** Certbot asks its servers about every certificate. Stopping it halfway looks like a failure and can leave a lock. */
    internal fun maintenanceTimeoutMs(command: String): Long = when (command) {
        SshCommandCatalog.RENEW_CERTS -> 180_000L
        // Docker gives a container 10 seconds to stop before it ends it
        SshCommandCatalog.RESTART_XRAY, SshCommandCatalog.RESTART_LITELLM, SshCommandCatalog.RESTART_OLLAMA -> 45_000L
        else -> 8_000L
    }

    fun executeMaintenanceAction(
        node: FleetNode,
        label: String,
        command: String,
        successMessage: String,
        onClearBanner: () -> Unit,
        onSuccess: (String) -> Unit,
        onMessage: (String) -> Unit,
        onError: (Throwable) -> Unit,
        onNodeUpdated: (FleetNode) -> Unit
    ) {
        if (_uiState.value.activeMaintenanceTask != null) return
        viewModelScope.launch {
            _uiState.update { it.copy(activeMaintenanceTask = label) }
            onClearBanner()
            try {
                val cmdResult = container.sshTransportGateway.execute(node, command, maintenanceTimeoutMs(command), appContext)
                val res = cmdResult.toLegacyString()
                if (!cmdResult.isSuccess || res.startsWith("ERROR:")) {
                    onMessage("$label failed on ${node.hostname}: ${res.removePrefix("ERROR: ")}")
                } else {
                    onSuccess(successMessage)
                    if (command == SshCommands.SAFE_REBOOT_COMMAND) {
                        container.nodeTelemetryGateway.disconnectNode(node, "reboot")
                        onNodeUpdated(
                            node.copy(
                                status = "offline",
                                resources = node.resources.copy(rebootRequired = false)
                            )
                        )
                    } else {
                        container.nodeTelemetryGateway.clearNetworkBackoff(node)
                        onNodeUpdated(container.nodeTelemetryGateway.refreshNodeTelemetry(node))
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onError(e)
            } finally {
                _uiState.update { it.copy(activeMaintenanceTask = null) }
            }
        }
    }
}
