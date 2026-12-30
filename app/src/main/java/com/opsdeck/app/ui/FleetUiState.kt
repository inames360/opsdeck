package com.opsdeck.app.ui

import com.opsdeck.app.model.AiGatewayStatus
import com.opsdeck.app.model.FleetInventory
import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.model.NodeBenchmarkResult
import com.opsdeck.app.model.SslCertificateInfo
import com.opsdeck.app.ui.components.FeedbackLevel

/**
 * Fleet state owned by [FleetViewModel]. [MainScreen] only renders it.
 *
 * Every field is rebuilt from the on-disk caches when the ViewModel is created, so rotation keeps it (same
 * ViewModel) and process death restores it ("Cached Data") without any SSH traffic.
 */
data class FleetUiState(
    val nodes: List<FleetNode> = FleetInventory.INITIAL_NODES,
    /** True once the saved node cache has been read; alert pruning waits for it. */
    val savedNodesLoaded: Boolean = false,
    val lastFleetRefreshMs: Long = 0L,
    /** In-memory only on purpose: after process death the UI shows cached data until the user refreshes. */
    val isLiveRefreshedThisSession: Boolean = false,
    val aiGatewayStatus: AiGatewayStatus = AiGatewayStatus(),
    val sslCerts: List<SslCertificateInfo> = emptyList(),
    val liveSpeedResults: Map<String, NodeBenchmarkResult> = emptyMap(),
    val livePingMap: Map<String, Int> = emptyMap(),
    /** Bumped whenever benchmark results change, so rankings recompute. */
    val benchmarkVersion: Int = 0
) {
    fun nodeByHost(hostname: String?): FleetNode? =
        hostname?.let { h -> nodes.find { it.hostname.equals(h, ignoreCase = true) } }
}

/** One-shot results for the UI. Buffered while the screen is stopped and delivered when it starts again. */
sealed interface FleetEvent {
    data class Feedback(val message: String, val level: FeedbackLevel) : FleetEvent
    /** [check] is what failed and can be tried again, or null. */
    data class Failure(val error: Throwable, val check: FleetCheck? = null) : FleetEvent
}

enum class FleetCheck { NODES, DNS, AI_GATEWAY, CERTIFICATES }

/** Pure state transitions for [FleetUiState], kept free of Android so they run in plain JVM tests. */
internal object FleetStateReducer {

    /** Replaces [updatedNode] by hostname and resolves the "last refreshed" stamp the way a single-node probe should. */
    fun withUpdatedNode(state: FleetUiState, updatedNode: FleetNode): FleetUiState {
        val idx = state.nodes.indexOfFirst { it.hostname.equals(updatedNode.hostname, ignoreCase = true) }
        val previousProbedAtMs = if (idx >= 0) state.nodes[idx].resources.probedAtMs else 0L
        val nodes = if (idx >= 0) state.nodes.toMutableList().also { it[idx] = updatedNode } else state.nodes
        val (refreshMs, fresh) = com.opsdeck.app.model.FleetTelemetryMerger.resolveSingleNodeRefreshState(
            previousProbedAtMs,
            updatedNode.resources.probedAtMs,
            state.lastFleetRefreshMs,
            state.isLiveRefreshedThisSession
        )
        return state.copy(nodes = nodes, lastFleetRefreshMs = refreshMs, isLiveRefreshedThisSession = fresh)
    }

    /**
     * What a check of one node found, put onto the node as it is now. The check can take minutes, and meanwhile the node
     * may have got a new IP or newer values.
     */
    fun withNodeTelemetry(state: FleetUiState, refreshed: FleetNode): FleetUiState {
        val current = state.nodeByHost(refreshed.hostname) ?: return state
        val merged = com.opsdeck.app.model.FleetTelemetryMerger.mergeTelemetry(listOf(current), listOf(refreshed)).first()
        return if (merged === current) state else withUpdatedNode(state, merged)
    }

    /**
     * What a DNS check found, put onto the nodes as they are now. The check can take a while, and meanwhile a node may
     * have been removed or changed.
     */
    fun withDnsResults(latest: List<FleetNode>, checked: List<FleetNode>): List<FleetNode> {
        val dnsByHost = checked.associateBy { it.hostname.lowercase() }
        return latest.map { current ->
            val updatedDns = dnsByHost[current.hostname.lowercase()]?.cloudflareDns
            if (updatedDns != null &&
                (current.cloudflareDns.record.isBlank() ||
                    updatedDns.record.equals(current.cloudflareDns.record, ignoreCase = true))
            ) {
                current.copy(cloudflareDns = updatedDns)
            } else {
                current
            }
        }
    }

    /** Adds [node] at the top, or replaces the node with the same hostname in place. */
    fun withUpsertedNode(nodes: List<FleetNode>, node: FleetNode): List<FleetNode> {
        val idx = nodes.indexOfFirst { it.hostname.equals(node.hostname, ignoreCase = true) }
        return if (idx >= 0) nodes.toMutableList().also { it[idx] = node } else listOf(node) + nodes
    }

    /** Moves [prior] to [renamed]; if [renamed]'s hostname already exists elsewhere, that entry wins and [prior] goes. */
    fun withRenamedNode(nodes: List<FleetNode>, prior: FleetNode, renamed: FleetNode): List<FleetNode> {
        val out = nodes.toMutableList()
        val priorIdx = out.indexOfFirst { it.hostname.equals(prior.hostname, ignoreCase = true) }
        val existingIdx = out.indexOfFirst { it.hostname.equals(renamed.hostname, ignoreCase = true) }
        when {
            existingIdx >= 0 && existingIdx != priorIdx -> {
                out[existingIdx] = renamed
                if (priorIdx >= 0) out.removeAt(priorIdx)
            }
            priorIdx >= 0 -> out[priorIdx] = renamed
            else -> out.add(0, renamed)
        }
        return out
    }

    /** Speed and ping results are kept by name: they go to [toHostname], or away when it is null. */
    fun withMovedResults(state: FleetUiState, fromHostname: String, toHostname: String?): FleetUiState {
        fun <T> Map<String, T>.moved(): Map<String, T> {
            val value = this[fromHostname] ?: return this
            val rest = this - fromHostname
            return if (toHostname == null) rest else rest + Pair(toHostname, value)
        }
        return state.copy(
            liveSpeedResults = state.liveSpeedResults.moved(),
            livePingMap = state.livePingMap.moved(),
            benchmarkVersion = state.benchmarkVersion + 1
        )
    }

    /** Speed results are saved under lower-case names, the screens look them up by the name of the node. */
    fun <T> byNodeName(results: Map<String, T>, nodes: List<FleetNode>): Map<String, T> {
        val names = nodes.associate { it.hostname.trim().lowercase() to it.hostname }
        return results.mapKeys { (host, _) -> names[host.trim().lowercase()] ?: host }
    }

    /** Records one finished benchmark node: result, live ping (or its removal) and the node's ping field. */
    fun withBenchmarkResult(state: FleetUiState, hostname: String, result: NodeBenchmarkResult, pingMs: Int): FleetUiState {
        val nodes = if (pingMs > 0) {
            state.nodes.map { if (it.hostname == hostname) it.copy(networkSpeed = it.networkSpeed.copy(pingMs = pingMs)) else it }
        } else {
            state.nodes
        }
        return state.copy(
            nodes = nodes,
            liveSpeedResults = state.liveSpeedResults + (hostname to result),
            livePingMap = if (pingMs > 0) state.livePingMap + (hostname to pingMs) else state.livePingMap - hostname,
            benchmarkVersion = state.benchmarkVersion + 1
        )
    }
}
