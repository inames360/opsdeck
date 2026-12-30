package com.opsdeck.app.ui.screens

import android.app.Application
import androidx.compose.runtime.Immutable
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.opsdeck.app.model.AppContainer
import com.opsdeck.app.model.BenchmarkRecord
import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.ui.components.TracerouteHop
import com.opsdeck.app.ui.components.hopsToTarget
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

@Immutable
data class MetricsUiState(
    val isPingingAll: Boolean = false,
    val isTracingAll: Boolean = false,
    val livePingMap: Map<String, Int> = emptyMap(),
    val liveHopMap: Map<String, Int> = emptyMap(),
    val liveTraceDetailsMap: Map<String, Pair<List<TracerouteHop>, String?>> = emptyMap(),
    val tracingHosts: Set<String> = emptySet()
)

/**
 * Feature ViewModel for [MetricsScreen], running concurrent RTT route probes, traceroute sweeps,
 * and benchmark history queries via constructor-injected [AppContainer] gateways.
 */
class MetricsViewModel(
    application: Application,
    private val container: AppContainer
) : AndroidViewModel(application) {

    constructor(application: Application) : this(application, AppContainer.get(application.applicationContext))

    private val appContext = application.applicationContext
    private val _uiState = MutableStateFlow(MetricsUiState())
    val uiState: StateFlow<MetricsUiState> = _uiState.asStateFlow()

    fun validatePingSanity(node: FleetNode, rttMs: Long, routeLabel: String): Boolean =
        container.metricsProbeGateway.validatePingSanity(node, rttMs, routeLabel)

    fun defaultBenchmarkBytes(): Long =
        container.metricsProbeGateway.defaultBenchmarkBytes(appContext)

    fun getBenchmarkHistory(hostname: String): List<BenchmarkRecord> =
        container.metricsProbeGateway.getBenchmarkHistory(appContext, hostname)

    fun probeAllNodesRtt(
        nodes: List<FleetNode>,
        onClearError: () -> Unit,
        onError: (Throwable) -> Unit,
        onLivePingUpdated: (hostname: String, rttMs: Int) -> Unit = { _, _ -> },
        onPatchNode: (hostname: String, patch: (FleetNode) -> FleetNode) -> Unit
    ) {
        if (_uiState.value.isPingingAll) return
        _uiState.update { it.copy(isPingingAll = true) }
        val originalNodes = nodes.toList()
        viewModelScope.launch {
            onClearError()
            try {
                val updatedNodes = coroutineScope {
                    originalNodes.map { node ->
                        async(container.dispatchers.io) {
                            val (open, rtt, routeLabel) = container.metricsProbeGateway.probeBestRoute(node, 2500)
                            val sane = open && rtt > 0 && container.metricsProbeGateway.validatePingSanity(node, rtt, routeLabel)
                            val finalRtt = if (sane) rtt.toInt() else -1
                            _uiState.update { cur ->
                                cur.copy(livePingMap = cur.livePingMap + (node.hostname to finalRtt))
                            }
                            withContext(container.dispatchers.main) {
                                onLivePingUpdated(node.hostname, finalRtt)
                            }
                            val nextRoute = if (open && routeLabel.isNotBlank()) {
                                if (sane) routeLabel else "$routeLabel (Suspicious RTT)"
                            } else {
                                node.networkSpeed.lastMeasuredRoute
                            }
                            val reachable = open && routeLabel.isNotBlank()
                            Triple(node.hostname, finalRtt, Pair(nextRoute, reachable))
                        }
                    }.awaitAll()
                }
                updatedNodes.forEach { (hostname, finalRtt, routeAndReachable) ->
                    val (nextRoute, reachable) = routeAndReachable
                    // The status stays: a ping does not try SSH, so it cannot say that a node was checked
                    onPatchNode(hostname) { current ->
                        current.copy(
                            networkSpeed = current.networkSpeed.copy(
                                pingMs = finalRtt,
                                lastMeasuredRoute = if (reachable) nextRoute else current.networkSpeed.lastMeasuredRoute
                            )
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onError(e)
            } finally {
                _uiState.update { it.copy(isPingingAll = false) }
            }
        }
    }

    fun traceSingleNode(
        node: FleetNode,
        currentNodes: List<FleetNode>,
        onClearError: () -> Unit,
        onError: (Throwable) -> Unit,
        onPatchNode: (hostname: String, patch: (FleetNode) -> FleetNode) -> Unit
    ) {
        if (node.hostname in _uiState.value.tracingHosts) return
        viewModelScope.launch {
            _uiState.update { it.copy(tracingHosts = it.tracingHosts + node.hostname) }
            onClearError()
            try {
                val targetHost = node.publicIp.ifBlank { node.tailscaleIp }
                val (hops, notice) = container.metricsProbeGateway.probeTraceroute(targetHost)
                val hopCount = hops.hopsToTarget() ?: -1
                _uiState.update { cur ->
                    cur.copy(
                        liveHopMap = cur.liveHopMap + (node.hostname to hopCount),
                        liveTraceDetailsMap = cur.liveTraceDetailsMap + (node.hostname to Pair(hops, notice))
                    )
                }
                onPatchNode(node.hostname) { it.copy(networkSpeed = it.networkSpeed.copy(hopCount = hopCount)) }
                withContext(container.dispatchers.io) {
                    val saved = container.fleetInventoryStore.loadNodes(appContext).ifEmpty { currentNodes }
                    val merged = saved.map { n ->
                        if (n.hostname.equals(node.hostname, ignoreCase = true)) {
                            n.copy(networkSpeed = n.networkSpeed.copy(hopCount = hopCount))
                        } else {
                            n
                        }
                    }
                    container.fleetInventoryStore.saveCache(appContext, merged)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onError(e)
            } finally {
                _uiState.update { it.copy(tracingHosts = it.tracingHosts - node.hostname) }
            }
        }
    }

    fun traceAllNodes(
        nodes: List<FleetNode>,
        onClearError: () -> Unit,
        onError: (Throwable) -> Unit,
        onPatchNode: (hostname: String, patch: (FleetNode) -> FleetNode) -> Unit
    ) {
        if (_uiState.value.isTracingAll || nodes.isEmpty()) return
        viewModelScope.launch {
            _uiState.update { it.copy(isTracingAll = true) }
            onClearError()
            val gate = Semaphore(3)
            try {
                val measuredHops = ConcurrentHashMap<String, Int>()
                coroutineScope {
                    nodes.map { node ->
                        async(container.dispatchers.io) {
                            gate.withPermit {
                                _uiState.update { it.copy(tracingHosts = it.tracingHosts + node.hostname) }
                                try {
                                    val targetHost = node.publicIp.ifBlank { node.tailscaleIp }
                                    val (hops, notice) = container.metricsProbeGateway.probeTraceroute(targetHost)
                                    val hopCount = hops.hopsToTarget() ?: -1
                                    measuredHops[node.hostname.lowercase()] = hopCount
                                    _uiState.update { cur ->
                                        cur.copy(
                                            liveHopMap = cur.liveHopMap + (node.hostname to hopCount),
                                            liveTraceDetailsMap = cur.liveTraceDetailsMap + (node.hostname to Pair(hops, notice))
                                        )
                                    }
                                    withContext(container.dispatchers.main) {
                                        onPatchNode(node.hostname) { it.copy(networkSpeed = it.networkSpeed.copy(hopCount = hopCount)) }
                                    }
                                } finally {
                                    _uiState.update { it.copy(tracingHosts = it.tracingHosts - node.hostname) }
                                }
                            }
                        }
                    }.awaitAll()
                }
                if (measuredHops.isNotEmpty()) {
                    withContext(container.dispatchers.io) {
                        val saved = container.fleetInventoryStore.loadNodes(appContext).ifEmpty { nodes }
                        val merged = saved.map { n ->
                            val h = measuredHops[n.hostname.lowercase()]
                            if (h != null) n.copy(networkSpeed = n.networkSpeed.copy(hopCount = h)) else n
                        }
                        container.fleetInventoryStore.saveCache(appContext, merged)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onError(e)
            } finally {
                _uiState.update { it.copy(isTracingAll = false) }
            }
        }
    }
}
