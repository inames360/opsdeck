package com.opsdeck.app.ui.screens

import android.app.Application
import androidx.compose.runtime.Immutable
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.opsdeck.app.model.AppContainer
import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.model.NodeCapabilities
import com.opsdeck.app.model.QuickMaintenanceResult
import com.opsdeck.app.model.RestartCheck
import com.opsdeck.app.model.SshCommandCatalog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

@Immutable
data class MaintenanceUiState(
    val isExecuting: Boolean = false,
    /** Grows with each task. One that fails at once is over before a screen has seen [isExecuting]. */
    val startedTasks: Int = 0,
    val activeActionName: String? = null,
    val outputByHost: Map<String, String> = emptyMap(),
    val lastResultByHost: Map<String, QuickMaintenanceResult> = emptyMap()
) {
    fun outputFor(hostname: String): String = outputByHost[hostname.lowercase()].orEmpty()
    fun lastResultFor(hostname: String): QuickMaintenanceResult? = lastResultByHost[hostname.lowercase()]
}

/**
 * Feature ViewModel for [QuickMaintenanceScreen], executing SSH maintenance commands and AI service
 * status probes inside [viewModelScope] via constructor-injected [AppContainer] gateways.
 */
class MaintenanceViewModel(
    application: Application,
    private val container: AppContainer
) : AndroidViewModel(application) {

    constructor(application: Application) : this(application, AppContainer.get(application.applicationContext))

    private val appContext = application.applicationContext
    private val _uiState = MutableStateFlow(MaintenanceUiState())
    val uiState: StateFlow<MaintenanceUiState> = _uiState.asStateFlow()

    private var activeActionJob: Job? = null

    /** Number of the newest task. A cancelled one ends later and must not touch what the next one shows. */
    private var latestRun = 0

    private fun finish(run: Int) {
        if (run != latestRun) return
        _uiState.update { it.copy(isExecuting = false, activeActionName = null) }
        activeActionJob = null
    }

    fun initialFallbackNode(nodes: List<FleetNode>): FleetNode? =
        nodes.firstOrNull() ?: container.nodeTelemetryGateway.getInitialNodes().firstOrNull()

    fun cancelActiveAction(hostname: String? = null) {
        latestRun++
        activeActionJob?.cancel()
        activeActionJob = null
        _uiState.update { cur ->
            val updatedOutputs = if (hostname != null) {
                val key = hostname.lowercase()
                val next = ((cur.outputFor(hostname)) + "\n[Stopped waiting. The command may still run on the server.]").takeLast(MAX_OUTPUT_CHARS)
                cur.outputByHost + (key to next)
            } else {
                cur.outputByHost
            }
            cur.copy(isExecuting = false, activeActionName = null, outputByHost = updatedOutputs)
        }
    }

    internal fun timeoutMs(command: String): Long =
        if (command == SshCommandCatalog.RENEW_CERTS) 180_000L else 45_000L

    fun runSnippet(
        displayHost: String,
        targets: List<FleetNode>,
        snippet: com.opsdeck.app.model.SshSnippet,
        onClearError: () -> Unit,
        onError: (Throwable) -> Unit
    ) {
        if (_uiState.value.isExecuting) return
        val hostKey = displayHost.lowercase()
        val run = ++latestRun
        activeActionJob = viewModelScope.launch {
            onClearError()
            val header = "Running '${snippet.name}' on ${targets.joinToString(", ") { it.hostname }}…"
            _uiState.update {
                it.copy(
                    isExecuting = true,
                    startedTasks = it.startedTasks + 1,
                    activeActionName = snippet.name,
                    outputByHost = it.outputByHost + (hostKey to header),
                    lastResultByHost = it.lastResultByHost - hostKey
                )
            }
            try {
                val results = com.opsdeck.app.model.SshSnippetStore.runOnNodes(appContext, targets, snippet)
                val formatted = results.joinToString("\n\n") { r ->
                    val badge = if (r.isSuccess) "[OK]" else "[EXIT ${r.exitCode}]"
                    "=== ${r.hostname} $badge ===\n${r.output}"
                }.takeLast(MAX_OUTPUT_CHARS)
                _uiState.update { it.copy(outputByHost = it.outputByHost + (hostKey to formatted)) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onError(e)
                val errText = ((_uiState.value.outputFor(displayHost)) + "\n[ERROR: ${e.localizedMessage ?: "Snippet failed"}]").takeLast(MAX_OUTPUT_CHARS)
                _uiState.update { it.copy(outputByHost = it.outputByHost + (hostKey to errText)) }
            } finally {
                finish(run)
            }
        }
    }

    fun clearOutput(hostname: String) {
        val key = hostname.lowercase()
        _uiState.update {
            it.copy(
                outputByHost = it.outputByHost - key,
                lastResultByHost = it.lastResultByHost - key
            )
        }
    }

    fun runMaintenanceCommand(
        node: FleetNode,
        actionName: String,
        command: String,
        onClearError: () -> Unit,
        onError: (Throwable) -> Unit
    ) {
        if (_uiState.value.isExecuting) return
        val hostKey = node.hostname.lowercase()
        val run = ++latestRun
        activeActionJob = viewModelScope.launch {
            onClearError()
            val header = "[Executing Maintenance Action: $actionName on ${node.hostname}...]\n$ $command\n".takeLast(MAX_OUTPUT_CHARS)
            _uiState.update {
                it.copy(
                    isExecuting = true,
                    startedTasks = it.startedTasks + 1,
                    activeActionName = actionName,
                    outputByHost = it.outputByHost + (hostKey to header),
                    lastResultByHost = it.lastResultByHost - hostKey
                )
            }
            try {
                val res = container.sshTransportGateway.execute(node, command, timeoutMs(command), appContext)
                val out = res.toLegacyString()
                // SSH may run through this Xray, and then the restart also cuts off its own answer
                val isConfirmed = command == SshCommandCatalog.RESTART_XRAY && RestartCheck.isAnswerLost(res) &&
                    RestartCheck.confirm(container.sshSession, node, RestartCheck.XRAY_STATUS, appContext, RestartCheck::hasJustStarted)
                val isOk = isConfirmed || res.isSuccess && !out.startsWith("ERROR:")
                val finalOutput = if (isConfirmed) {
                    "[OK - The restart ended this connection. Asked again: Xray has just started]"
                } else if (isOk) {
                    out.ifEmpty { "[OK - Command executed successfully with exit status 0]" }
                } else {
                    out
                }
                val combined = ((_uiState.value.outputFor(node.hostname)) + "\n$finalOutput").takeLast(MAX_OUTPUT_CHARS)
                val result = QuickMaintenanceResult(
                    actionName = actionName,
                    commandExecuted = command,
                    output = finalOutput,
                    isSuccess = isOk
                )
                _uiState.update {
                    it.copy(
                        outputByHost = it.outputByHost + (hostKey to combined),
                        lastResultByHost = it.lastResultByHost + (hostKey to result)
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onError(e)
                val errText = ((_uiState.value.outputFor(node.hostname)) + "\n[ERROR: ${e.localizedMessage ?: "Execution failed"}]").takeLast(MAX_OUTPUT_CHARS)
                _uiState.update { it.copy(outputByHost = it.outputByHost + (hostKey to errText)) }
            } finally {
                finish(run)
            }
        }
    }

    fun checkAiServicesStatus(
        node: FleetNode,
        caps: NodeCapabilities,
        onClearError: () -> Unit,
        onError: (Throwable) -> Unit
    ) {
        if (_uiState.value.isExecuting) return
        val hostKey = node.hostname.lowercase()
        val run = ++latestRun
        activeActionJob = viewModelScope.launch {
            onClearError()
            val targetLabel = when {
                caps.hasLiteLlm && caps.hasOllama -> "LiteLLM & Ollama"
                caps.hasLiteLlm -> "LiteLLM"
                else -> "Ollama"
            }
            val header = "[Checking AI Services ($targetLabel) on ${node.hostname}...]\n"
            _uiState.update {
                it.copy(
                    isExecuting = true,
                    startedTasks = it.startedTasks + 1,
                    activeActionName = "Check AI Services",
                    outputByHost = it.outputByHost + (hostKey to header),
                    lastResultByHost = it.lastResultByHost - hostKey
                )
            }
            try {
                val res = container.sshTransportGateway.execute(node, AI_CHECK_SCRIPT, 15_000L, appContext)
                val out = res.toLegacyString()
                val sb = StringBuilder(header).append('\n').append(out).append('\n')
                val isOk = res.isSuccess && !out.startsWith("ERROR:")
                if (!isOk) {
                    sb.append("\nPROBE FAILED: Could not determine AI status over SSH\n")
                } else {
                    sb.append("\nVERIFIED STATUS SUMMARY:\n")
                    if (caps.hasLiteLlm) {
                        sb.append("• LiteLLM Service: ${aiStateText(out, "LiteLLM")}\n")
                    }
                    if (caps.hasOllama) {
                        sb.append("• Ollama Backend: ${aiStateText(out, "Ollama")}\n")
                    }
                }
                val finalOutput = sb.toString().takeLast(MAX_OUTPUT_CHARS)
                val result = QuickMaintenanceResult(
                    actionName = "Check AI Services",
                    commandExecuted = "check_ai_status",
                    output = finalOutput,
                    isSuccess = isOk
                )
                _uiState.update {
                    it.copy(
                        outputByHost = it.outputByHost + (hostKey to finalOutput),
                        lastResultByHost = it.lastResultByHost + (hostKey to result)
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onError(e)
                val errText = ((_uiState.value.outputFor(node.hostname)) + "\n[ERROR: ${e.localizedMessage ?: "Probe failed"}]").takeLast(MAX_OUTPUT_CHARS)
                _uiState.update { it.copy(outputByHost = it.outputByHost + (hostKey to errText)) }
            } finally {
                finish(run)
            }
        }
    }

    companion object {
        private const val MAX_OUTPUT_CHARS = 20_000

        internal const val AI_CHECK_SCRIPT = SshCommandCatalog.AI_STATUS

        /** The line of the summary for [service], from the `AI_STATUS|service|state` lines in [out]. */
        internal fun aiStateText(out: String, service: String): String = when {
            out.contains("$service|active", ignoreCase = true) || out.contains("$service|running", ignoreCase = true) -> "RUNNING 🟢"
            out.contains("$service|unknown", ignoreCase = true) -> "UNKNOWN ⚪ (Docker did not answer, this login may not be allowed to use it)"
            else -> "STOPPED 🔴"
        }
    }
}
