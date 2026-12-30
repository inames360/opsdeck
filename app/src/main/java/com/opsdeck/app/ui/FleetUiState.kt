package com.opsdeck.app.ui

import com.opsdeck.app.model.AiGatewayStatus
import com.opsdeck.app.model.FleetInventory
import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.model.NodeBenchmarkResult
import com.opsdeck.app.model.NodeIndex
import com.opsdeck.app.model.SslCertificateInfo
import com.opsdeck.app.model.isSameNode
import com.opsdeck.app.model.key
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

    /** The node that an open sheet is about. */
    internal fun nodeByKey(key: String?): FleetNode? = key?.let { k -> nodes.find { it.key == k } }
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

    /** [nodes] as they are now. [isLive]: a check of this session found new numbers, not the background or the disk. */
    fun withNodes(state: FleetUiState, nodes: List<FleetNode>, isLive: Boolean = false): FleetUiState = withMovedResults(state, nodes).copy(
        nodes = nodes,
        lastFleetRefreshMs = maxOf(state.lastFleetRefreshMs, newestProbeMs(nodes)),
        isLiveRefreshedThisSession = state.isLiveRefreshedThisSession || isLive
    )

    /** The results are kept by name. Those of a node with a new name, for example from a file, go along. */
    private fun withMovedResults(state: FleetUiState, nodes: List<FleetNode>): FleetUiState {
        val names = nodes.filter { it.id.isNotEmpty() }.associate { it.id to it.hostname }
        val renamed = state.nodes.mapNotNull { old -> names[old.id]?.takeIf { it != old.hostname }?.let { old.hostname to it } }.toMap()
        if (renamed.isEmpty()) return state
        // All at once, because two nodes can have changed names with each other
        fun <T> Map<String, T>.moved(): Map<String, T> {
            val (movedOnes, others) = entries.partition { it.key in renamed }
            return others.filter { it.key !in renamed.values }.associate { it.key to it.value } + movedOnes.associate { renamed.getValue(it.key) to it.value }
        }
        return state.copy(
            liveSpeedResults = state.liveSpeedResults.moved(),
            livePingMap = state.livePingMap.moved(),
            benchmarkVersion = state.benchmarkVersion + 1
        )
    }

    fun newestProbeMs(nodes: List<FleetNode>): Long = nodes.maxOfOrNull { it.resources.probedAtMs } ?: 0L

    /**
     * What a DNS check found, put onto the nodes as they are now. The check can take a while, and meanwhile a node may
     * have been removed or changed.
     */
    fun withDnsResults(latest: List<FleetNode>, checked: List<FleetNode>): List<FleetNode> {
        val index = NodeIndex(checked)
        return latest.map { current ->
            val updatedDns = index.find(current)?.cloudflareDns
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
        val priorIdx = out.indexOfFirst(prior::isSameNode)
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

    /** Its node was removed. */
    fun withoutResultsOf(state: FleetUiState, hostname: String): FleetUiState = state.copy(
        liveSpeedResults = state.liveSpeedResults - hostname,
        livePingMap = state.livePingMap - hostname,
        benchmarkVersion = state.benchmarkVersion + 1
    )

    /** Speed results are saved under lower-case names, the screens look them up by the name of the node. */
    fun <T> byNodeName(results: Map<String, T>, nodes: List<FleetNode>): Map<String, T> {
        val names = nodes.associate { it.hostname.trim().lowercase() to it.hostname }
        return results.mapKeys { (host, _) -> names[host.trim().lowercase()] ?: host }
    }

    /** Records one finished benchmark node: its result, and its live ping or that there is none. */
    fun withBenchmarkResult(state: FleetUiState, hostname: String, result: NodeBenchmarkResult, pingMs: Int): FleetUiState = state.copy(
        liveSpeedResults = state.liveSpeedResults + (hostname to result),
        livePingMap = if (pingMs > 0) state.livePingMap + (hostname to pingMs) else state.livePingMap - hostname,
        benchmarkVersion = state.benchmarkVersion + 1
    )
}
