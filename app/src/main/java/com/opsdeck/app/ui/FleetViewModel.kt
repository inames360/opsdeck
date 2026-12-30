package com.opsdeck.app.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.opsdeck.app.model.AiGatewayProbeEngine
import com.opsdeck.app.model.AppContainer
import com.opsdeck.app.model.AiGatewayStatus
import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.model.SshCommands
import com.opsdeck.app.model.SslCertificateInfo
import com.opsdeck.app.ui.components.FeedbackLevel
import com.opsdeck.app.model.FleetBenchmarkRunner
import com.opsdeck.app.model.FleetMetricsHistory
import com.opsdeck.app.model.NodeBenchmarkResult
import kotlinx.coroutines.Job
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Long enough for a pull indicator to see the refresh begin and end. */
private const val SKIPPED_REFRESH_MS = 300L
private const val SAVE_CHECKED_EVERY_MS = 3_000L

/**
 * Owns the fleet: nodes, AI gateway and TLS status, benchmark results and every operation that changes them
 * (live refresh, DNS sync, probes, benchmarks, reboots, custom host edits, off-main-thread cache writes).
 *
 * [MainScreen] renders [fleetState] and calls intents; it owns no fleet data and passes no result callbacks.
 * The state is rebuilt from the disk caches in `init`, so it survives rotation (same ViewModel) and process
 * death (new ViewModel, cached data) with zero SSH traffic. One-shot messages go through [events].
 * Inventory persistence and SSH commands go through the [AppContainer] gateways so tests can inject fakes.
 */
class FleetViewModel(
    application: Application,
    private val container: AppContainer
) : AndroidViewModel(application) {

    constructor(application: Application) : this(application, AppContainer.get(application.applicationContext))

    private val appContext = application.applicationContext
    private val fleetRepo get() = container.fleetRepository
    private val sshSession get() = container.sshSession

    private val _fleetState = MutableStateFlow(FleetUiState())
    val fleetState: StateFlow<FleetUiState> = _fleetState.asStateFlow()

    private val _events = Channel<FleetEvent>(Channel.BUFFERED)
    /** Feedback and errors, buffered while no screen collects them. */
    val events: Flow<FleetEvent> = _events.receiveAsFlow()

    private fun emit(event: FleetEvent) {
        _events.trySend(event)
    }

    private fun feedback(message: String, level: FeedbackLevel) = emit(FleetEvent.Feedback(message, level))

    /** The result of an alert's button when the alerts are closed by then. Like every message it waits behind the lock. */
    fun reportQuickFixResult(result: String) = feedback(result.take(300), FeedbackLevel.INFO)

    private class DiskSnapshot(
        val nodes: List<FleetNode>,
        val ai: AiGatewayStatus,
        val ssl: List<SslCertificateInfo>,
        val benchmarks: Map<String, NodeBenchmarkResult>
    )

    /** Reads every fleet cache from disk (no network). Runs at creation, which covers process-death restore. */
    private suspend fun restoreFromDisk() {
        val disk = withContext(Dispatchers.IO) {
            DiskSnapshot(
                nodes = container.fleetInventoryStore.loadNodes(appContext),
                ai = fleetRepo.getAiGatewayCache(appContext),
                ssl = fleetRepo.getSslCertificatesCache(appContext),
                benchmarks = fleetRepo.getAllBenchmarkHistory(appContext).mapNotNull { (host, records) ->
                    val latest = records.firstOrNull() ?: return@mapNotNull null
                    if (latest.appToServerMbps <= 0 && latest.serverToAppMbps <= 0) return@mapNotNull null
                    host to NodeBenchmarkResult(
                        appToServerMbps = latest.appToServerMbps.takeIf { it > 0 },
                        serverToAppMbps = latest.serverToAppMbps.takeIf { it > 0 },
                        errors = emptyList()
                    )
                }.toMap()
            )
        }
        _fleetState.update { cur ->
            // A live refresh that finished before the disk read is newer than the cache
            val hasSaved = disk.nodes.isNotEmpty() && !cur.isLiveRefreshedThisSession
            cur.copy(
                nodes = if (hasSaved) disk.nodes else cur.nodes,
                lastFleetRefreshMs = if (hasSaved) disk.nodes.maxOfOrNull { it.resources.probedAtMs } ?: 0L else cur.lastFleetRefreshMs,
                savedNodesLoaded = true,
                aiGatewayStatus = disk.ai,
                sslCerts = disk.ssl,
                // A result that arrived while the disk was being read wins over the older cached one
                liveSpeedResults = FleetStateReducer.byNodeName(disk.benchmarks, disk.nodes.ifEmpty { cur.nodes }) + cur.liveSpeedResults,
                benchmarkVersion = cur.benchmarkVersion + 1
            )
        }
    }

    /** A background fleet sync finished: adopt its saved nodes unless a foreground refresh is writing them now. */
    fun onBackgroundFleetSyncFinished() {
        if (_isRefreshingFleet.value) return
        viewModelScope.launch {
            val cached = withContext(Dispatchers.IO) { container.fleetInventoryStore.loadNodes(appContext) }
            if (cached.isEmpty()) return@launch
            _fleetState.update {
                it.copy(
                    nodes = cached,
                    lastFleetRefreshMs = maxOf(it.lastFleetRefreshMs, cached.maxOfOrNull { n -> n.resources.probedAtMs } ?: 0L)
                )
            }
        }
    }

    /** A background AI gateway / TLS run finished: adopt its cached results. */
    fun onBackgroundAiSslFinished() {
        viewModelScope.launch {
            val (ai, certs) = withContext(Dispatchers.IO) {
                fleetRepo.getAiGatewayCache(appContext) to fleetRepo.getSslCertificatesCache(appContext)
            }
            _fleetState.update { it.copy(aiGatewayStatus = ai, sslCerts = if (certs.isNotEmpty()) certs else it.sslCerts) }
        }
    }

    /** Replaces the node list (inventory reload, quick-fix results). The caller's source already persisted it. */
    fun replaceNodes(updated: List<FleetNode>) {
        _fleetState.update { it.copy(nodes = updated) }
    }

    /** One node changed (detail sheet, quick fix, single probe): update it, its refresh stamp, and the cache. */
    fun updateNode(updatedNode: FleetNode) {
        _fleetState.update { FleetStateReducer.withUpdatedNode(it, updatedNode) }
        persistNodesCacheAsync(_fleetState.value.nodes)
    }

    /** The result of a check or an action on one node, see [FleetStateReducer.withNodeTelemetry]. */
    fun updateNodeTelemetry(refreshed: FleetNode) {
        _fleetState.update { FleetStateReducer.withNodeTelemetry(it, refreshed) }
        persistNodesCacheAsync(_fleetState.value.nodes)
    }

    /** The latest node list, for work that must read it at call time rather than at composition. */
    fun currentNodes(): List<FleetNode> = _fleetState.value.nodes

    /** Live ping measured on the Performance tab. */
    fun recordLivePing(hostname: String, rttMs: Int) {
        _fleetState.update { it.copy(livePingMap = it.livePingMap + (hostname to rttMs)) }
    }

    private val _isSyncingDns = MutableStateFlow(false)
    val isSyncingDns: StateFlow<Boolean> = _isSyncingDns.asStateFlow()

    private val _isRefreshingAi = MutableStateFlow(false)
    val isRefreshingAi: StateFlow<Boolean> = _isRefreshingAi.asStateFlow()

    private val _isRefreshingSsl = MutableStateFlow(false)
    val isRefreshingSsl: StateFlow<Boolean> = _isRefreshingSsl.asStateFlow()

    private val _isRefreshingFleet = MutableStateFlow(false)
    val isRefreshingFleet: StateFlow<Boolean> = _isRefreshingFleet.asStateFlow()

    private val _isBenchmarking = MutableStateFlow(false)
    val isBenchmarking: StateFlow<Boolean> = _isBenchmarking.asStateFlow()

    private val _testingHostName = MutableStateFlow("")
    val testingHostName: StateFlow<String> = _testingHostName.asStateFlow()

    private val _benchmarkPhase = MutableStateFlow("Download")
    val benchmarkPhase: StateFlow<String> = _benchmarkPhase.asStateFlow()

    private val _liveAppToServerMbps = MutableStateFlow(0f)
    val liveAppToServerMbps: StateFlow<Float> = _liveAppToServerMbps.asStateFlow()

    private var benchmarkJob: Job? = null

    /** The checks that connect to servers. They end when the server tools are hidden. */
    private val serverChecks = SupervisorJob(viewModelScope.coroutineContext.job)
    private val serverCheckScope = CoroutineScope(viewModelScope.coroutineContext + serverChecks)

    // Single lane: saves are applied in call order, so an older snapshot can never overwrite a newer one
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private val persistDispatcher = Dispatchers.IO.limitedParallelism(1)

    init {
        viewModelScope.launch { restoreFromDisk() }
        // The dialog may be closed by the app lock when the new IP arrives; an old address in this list would be saved again
        viewModelScope.launch { container.ipChanges.changedNodes.collect { updateNode(it) } }
    }

    private fun persistNodesCacheAsync(snapshot: List<FleetNode>) {
        viewModelScope.launch(persistDispatcher) {
            container.fleetInventoryStore.saveCache(appContext, snapshot)
        }
    }

    fun verifyAndSyncDns() {
        if (_isSyncingDns.value) return
        _isSyncingDns.value = true
        viewModelScope.launch {
            try {
                var problem = ""
                val synced = fleetRepo.verifyAndSyncDns(_fleetState.value.nodes) { problem = it }
                val merged = withContext(Dispatchers.IO) {
                    val latest = container.fleetInventoryStore.loadNodes(appContext)
                    val out = if (latest.isEmpty()) synced else FleetStateReducer.withDnsResults(latest, synced)
                    container.fleetInventoryStore.saveCache(appContext, out)
                    out
                }
                replaceNodes(merged)
                val dnsTotal = merged.count { it.cloudflareDns.record.isNotBlank() }
                val matches = merged.count { it.cloudflareDns.record.isNotBlank() && it.cloudflareDns.isVerifiedMatch }
                val allMatch = dnsTotal > 0 && matches == dnsTotal
                feedback(
                    "Cloudflare DNS: $matches of $dnsTotal records match" + if (allMatch || problem.isBlank()) "" else ". $problem",
                    if (allMatch) FeedbackLevel.SUCCESS else FeedbackLevel.WARNING
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                emit(FleetEvent.Failure(e, FleetCheck.DNS))
            } finally {
                _isSyncingDns.value = false
            }
        }
    }

    fun probeAiGateway() {
        if (_isRefreshingAi.value) return
        _isRefreshingAi.value = true
        serverCheckScope.launch {
            try {
                val status = AiGatewayProbeEngine.probeAiGatewayHealth(_fleetState.value.nodes, appContext)
                withContext(Dispatchers.IO) {
                    fleetRepo.saveAiGatewayCache(appContext, status)
                }
                _fleetState.update { it.copy(aiGatewayStatus = status) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                emit(FleetEvent.Failure(e, FleetCheck.AI_GATEWAY))
            } finally {
                _isRefreshingAi.value = false
            }
        }
    }

    private fun currentGateway() = com.opsdeck.app.config.AppCatalog.current.aiGateway.copy(sslTargetDomains = emptyList())

    private var lastKnownGateway = currentGateway()

    /**
     * A config was imported. The status names the gateway of the last check, so one that was set up, changed or taken away
     * by the import starts again as not checked.
     */
    fun onConfigImported() {
        val gateway = currentGateway()
        if (gateway == lastKnownGateway) return
        lastKnownGateway = gateway
        val unchecked = AiGatewayStatus()
        _fleetState.update { it.copy(aiGatewayStatus = unchecked) }
        viewModelScope.launch(Dispatchers.IO) { fleetRepo.saveAiGatewayCache(appContext, unchecked) }
    }

    fun removeCustomHost(hostname: String) {
        viewModelScope.launch {
            val updated = withContext(Dispatchers.IO) {
                fleetRepo.removeCustomNode(appContext, hostname)
            }
            _fleetState.update { FleetStateReducer.withMovedResults(it.copy(nodes = updated), hostname, null) }
            feedback("Removed custom host $hostname", FeedbackLevel.INFO)
        }
    }

    fun rebootNode(node: FleetNode) {
        viewModelScope.launch {
            feedback("Rebooting ${node.hostname}…", FeedbackLevel.INFO)
            val res = container.sshTransportGateway.execute(node, SshCommands.SAFE_REBOOT_COMMAND, 8_000L, appContext).toLegacyString()
            if (res.startsWith("ERROR:")) {
                feedback(
                    "Reboot failed on ${node.hostname}: ${res.removePrefix("ERROR:").trim()}",
                    FeedbackLevel.ERROR
                )
            } else {
                sshSession.disconnectNode(node, "reboot")
                updateNode(
                    node.copy(
                        status = "offline",
                        resources = node.resources.copy(rebootRequired = false)
                    )
                )
                feedback(
                    "Reboot scheduled on ${node.hostname}; it should be back within a few minutes",
                    FeedbackLevel.SUCCESS
                )
            }
        }
    }

    fun probeSslCertificates() {
        if (_isRefreshingSsl.value) return
        _isRefreshingSsl.value = true
        serverCheckScope.launch {
            try {
                val known = withContext(Dispatchers.IO) { fleetRepo.getSslCertificatesCache(appContext) }
                val certs = AiGatewayProbeEngine.fetchSslCertificates(AiGatewayProbeEngine.nodeDomains(_fleetState.value.nodes), known)
                withContext(Dispatchers.IO) {
                    fleetRepo.saveSslCertificatesCache(appContext, certs)
                }
                _fleetState.update { it.copy(sslCerts = certs) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                emit(FleetEvent.Failure(e, FleetCheck.CERTIFICATES))
            } finally {
                _isRefreshingSsl.value = false
            }
        }
    }

    /**
     * The phone has no internet, so nothing is checked. The indicator of a pull goes away only when a refresh ends, so the
     * refresh shows for a moment.
     */
    fun skipRefresh() {
        if (_isRefreshingFleet.value) return
        _isRefreshingFleet.value = true
        viewModelScope.launch {
            try {
                delay(SKIPPED_REFRESH_MS)
            } finally {
                _isRefreshingFleet.value = false
            }
        }
    }

    /** Each node shows as soon as it was checked. [isAutomatic]: the timer asks, so servers that were gone keep their pause. */
    fun refreshFleetLive(isAutomatic: Boolean = false) {
        if (_isRefreshingFleet.value) return
        _isRefreshingFleet.value = true
        serverCheckScope.launch {
            try {
                if (!isAutomatic) sshSession.clearAllNetworkBackoffs()
                val refreshed = refreshAndShowEach(_fleetState.value.nodes)
                // Apply telemetry onto the latest saved list so edits made during the probe (Re-IP, add/edit) survive
                val updated = withContext(Dispatchers.IO) {
                    val merged = fleetRepo.mergeTelemetryIntoLatest(appContext, refreshed)
                    container.fleetInventoryStore.saveCache(appContext, merged)
                    FleetMetricsHistory.record(appContext, merged)
                    merged
                }
                _fleetState.update { cur ->
                    val (refreshMs, fresh) = fleetRepo.resolveRefreshState(
                        previousRefreshMs = cur.lastFleetRefreshMs,
                        updatedNodes = updated,
                        wasFreshThisSession = cur.isLiveRefreshedThisSession
                    )
                    cur.copy(nodes = updated, lastFleetRefreshMs = refreshMs, isLiveRefreshedThisSession = fresh)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                emit(FleetEvent.Failure(e, FleetCheck.NODES))
            } finally {
                _isRefreshingFleet.value = false
            }
        }
    }

    /** Also saves what is known every few seconds: the user may leave before the last node answers. */
    private suspend fun refreshAndShowEach(nodes: List<FleetNode>): List<FleetNode> = coroutineScope {
        val done = java.util.concurrent.ConcurrentLinkedQueue<FleetNode>()
        val saving = launch(Dispatchers.IO) {
            var saved = 0
            while (true) {
                delay(SAVE_CHECKED_EVERY_MS)
                val known = done.toList()
                if (known.size == saved) continue
                saved = known.size
                container.fleetInventoryStore.saveCache(appContext, fleetRepo.mergeTelemetryIntoLatest(appContext, known))
            }
        }
        try {
            fleetRepo.refreshAllNodesLive(nodes) { node ->
                done += node
                _fleetState.update { FleetStateReducer.withNodeTelemetry(it, node) }
            }
        } finally {
            saving.cancelAndJoin()
        }
    }

    fun runBenchmark(targetBytes: Long, timeoutMs: Long, singleNode: FleetNode? = null) {
        if (_isBenchmarking.value) return
        benchmarkJob?.cancel()
        _isBenchmarking.value = true
        val allNodes = _fleetState.value.nodes
        val existingPings = _fleetState.value.livePingMap

        // LAZY start so benchmarkJob is assigned before the body can reach its finally block
        val job = viewModelScope.launch(Dispatchers.IO, start = kotlinx.coroutines.CoroutineStart.LAZY) {
            val thisJob = coroutineContext[Job]
            val completedResults = java.util.concurrent.ConcurrentHashMap<String, NodeBenchmarkResult>()
            try {
                val targets = if (singleNode != null) listOf(singleNode) else allNodes
                FleetBenchmarkRunner.runSuite(
                    context = appContext,
                    targets = targets,
                    allNodesSnapshot = allNodes,
                    targetBytes = targetBytes,
                    timeoutMs = timeoutMs,
                    existingPings = existingPings,
                    onNodeStart = { host ->
                        _testingHostName.value = host
                        _liveAppToServerMbps.value = 0f
                    },
                    onProgress = { instantMbps ->
                        _liveAppToServerMbps.value = instantMbps
                    },
                    onPhaseChange = { phase ->
                        _benchmarkPhase.value = phase
                    },
                    onNodeCompleted = { node, benchResult, pingMsRes ->
                        completedResults[node.hostname] = benchResult
                        _fleetState.update { FleetStateReducer.withBenchmarkResult(it, node.hostname, benchResult, pingMsRes) }
                    }
                )
                val winnerHostname = completedResults.entries
                    .filter { it.value.appToServerMbps != null || it.value.serverToAppMbps != null }
                    .maxByOrNull { maxOf(it.value.appToServerMbps ?: -1.0, it.value.serverToAppMbps ?: -1.0) }
                    ?.key
                persistNodesCacheAsync(_fleetState.value.nodes)
                val (msg, level) = benchmarkMessage(singleNode?.hostname, winnerHostname)
                feedback(msg, level)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                emit(FleetEvent.Failure(e))
            } finally {
                withContext(NonCancellable) {
                    // A newer benchmark may have replaced this one; don't clobber its state
                    if (benchmarkJob === thisJob) {
                        _isBenchmarking.value = false
                        _testingHostName.value = ""
                        _liveAppToServerMbps.value = 0f
                    }
                }
            }
        }
        benchmarkJob = job
        job.start()
    }

    fun cancelBenchmark() {
        benchmarkJob?.cancel()
        benchmarkJob = null
        _isBenchmarking.value = false
        _testingHostName.value = ""
        _liveAppToServerMbps.value = 0f
        persistNodesCacheAsync(_fleetState.value.nodes)
    }

    fun isBuiltInNode(hostname: String?): Boolean = fleetRepo.isBuiltInNode(hostname)

    fun bootstrapSshSession(routingMode: String, idleTimeoutMinutes: Int) {
        viewModelScope.launch(Dispatchers.IO) {
            sshSession.routingMode = routingMode
            sshSession.setIdleTimeoutMinutes(idleTimeoutMinutes)
            sshSession.loadIdentity(appContext)
        }
    }

    /** After the server tools were shown or hidden: starts the periodic checks, or ends every check and open session. */
    fun applyServerToolsChange() {
        val ending = mutableListOf<Job>()
        if (!container.securityPreferences.showServerTools) {
            benchmarkJob?.let { ending += it }
            if (_isBenchmarking.value) cancelBenchmark()
            ending += serverChecks.children
            ending.forEach { it.cancel() }
        }
        fun closeSessionsIfHidden() {
            if (!container.securityPreferences.showServerTools) sshSession.disconnectConnectedSessions("server_tools_hidden")
        }
        viewModelScope.launch(Dispatchers.IO) {
            com.opsdeck.app.work.FleetWorkScheduler.applyServerChecks(appContext)
            closeSessionsIfHidden()
            if (ending.isEmpty()) return@launch
            // A login cannot be interrupted, so one that was under way still opens its session
            ending.joinAll()
            closeSessionsIfHidden()
        }
    }

    /** Adds a custom host, or updates one with the same hostname while keeping its last telemetry. */
    fun addOrUpdateCustomHost(newNode: FleetNode) {
        if (isBuiltInNode(newNode.hostname)) {
            feedback("${newNode.hostname} is a built-in node — use Refresh", FeedbackLevel.WARNING)
            return
        }
        val existing = _fleetState.value.nodeByHost(newNode.hostname)
        val nodeToSave = if (existing != null) mergePreservedTelemetry(existing, newNode) else newNode
        _fleetState.update { cur ->
            val next = cur.copy(nodes = FleetStateReducer.withUpsertedNode(cur.nodes, nodeToSave))
            // Only upper or lower case changed
            if (existing == null || existing.hostname == nodeToSave.hostname) next
            else FleetStateReducer.withMovedResults(next, existing.hostname, nodeToSave.hostname)
        }
        persistCustomHost(nodeToSave, _fleetState.value.nodes)
    }

    /** Renames a custom host. Returns the saved hostname, or null when the rename was refused. */
    fun renameCustomHost(prior: FleetNode, newNode: FleetNode): String? {
        if (isBuiltInNode(prior.hostname) || isBuiltInNode(newNode.hostname)) {
            feedback("Built-in hostnames cannot be renamed", FeedbackLevel.WARNING)
            return null
        }
        val nodeToSave = mergePreservedTelemetry(prior, newNode)
        _fleetState.update {
            FleetStateReducer.withMovedResults(
                it.copy(nodes = FleetStateReducer.withRenamedNode(it.nodes, prior, nodeToSave)), prior.hostname, nodeToSave.hostname
            )
        }
        persistRenamedCustomHost(prior, nodeToSave, _fleetState.value.nodes)
        return nodeToSave.hostname
    }

    private fun persistCustomHost(nodeToSave: FleetNode, snapshot: List<FleetNode>) {
        viewModelScope.launch(persistDispatcher) {
            sshSession.disconnectNode(nodeToSave, "host_config_updated", resetAuthLockout = true)
            fleetRepo.saveCustomNode(appContext, nodeToSave)
            container.fleetInventoryStore.saveCache(appContext, snapshot)
        }
    }

    private fun persistRenamedCustomHost(prior: FleetNode, nodeToSave: FleetNode, snapshot: List<FleetNode>) {
        viewModelScope.launch(persistDispatcher) {
            sshSession.disconnectNode(prior, "host_renamed", resetAuthLockout = true)
            sshSession.disconnectNode(nodeToSave, "host_config_updated", resetAuthLockout = true)
            fleetRepo.moveNodeData(appContext, prior.hostname, nodeToSave.hostname)
            fleetRepo.removeCustomNode(appContext, prior.hostname)
            fleetRepo.saveCustomNode(appContext, nodeToSave)
            container.fleetInventoryStore.saveCache(appContext, snapshot)
        }
    }

    fun mergePreservedTelemetry(existing: FleetNode, incoming: FleetNode): FleetNode {
        val merged = if (incoming.status == "unprobed") {
            incoming.copy(
                status = existing.status,
                resources = existing.resources,
                networkSpeed = existing.networkSpeed,
                containers = existing.containers,
                services = existing.services,
                architecture = existing.architecture,
                kernel = existing.kernel,
                ociCloudInfo = existing.ociCloudInfo,
                // The status belongs to the record, so a changed record starts without one
                cloudflareDns = if (existing.cloudflareDns.record.equals(incoming.cloudflareDns.record, ignoreCase = true)) existing.cloudflareDns
                else incoming.cloudflareDns
            )
        } else {
            incoming
        }
        // The edit form does not show these two, so a node built from it lacks them
        return merged.copy(
            oraclePrivateIp = merged.oraclePrivateIp.takeUnless { it.isBlank() || it == "--" } ?: existing.oraclePrivateIp,
            wakeOnLanMac = merged.wakeOnLanMac.ifBlank { existing.wakeOnLanMac }
        )
    }
}

/** [winner] is the fastest node, or null when no direction of any test could be measured. */
internal fun benchmarkMessage(singleHost: String?, winner: String?): Pair<String, FeedbackLevel> = when {
    winner == null && singleHost != null -> "Speed test failed for $singleHost" to FeedbackLevel.WARNING
    winner == null -> "Speed test failed. No node could be measured" to FeedbackLevel.WARNING
    singleHost != null -> "Speed test finished for $singleHost" to FeedbackLevel.SUCCESS
    else -> "Benchmark finished. Fastest node: $winner" to FeedbackLevel.SUCCESS
}
