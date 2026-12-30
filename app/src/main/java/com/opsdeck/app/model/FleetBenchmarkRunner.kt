package com.opsdeck.app.model

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/**
 * Reusable fleet speed-benchmark orchestrator extracted from [com.opsdeck.app.ui.MainScreen].
 */
object FleetBenchmarkRunner {

    suspend fun runSuite(
        context: Context,
        targets: List<FleetNode>,
        targetBytes: Long,
        timeoutMs: Long,
        existingPings: Map<String, Int>,
        onNodeStart: suspend (hostname: String) -> Unit,
        onProgress: (Float) -> Unit,
        onPhaseChange: (String) -> Unit,
        onNodeCompleted: suspend (node: FleetNode, result: NodeBenchmarkResult, pingMs: Int) -> Unit
    ) = withContext(Dispatchers.IO) {
        if (targets.isEmpty()) return@withContext
        val localIpInfo = RealNetworkProbeEngine.getLocalIpInfo()
        val cityIsp = "${localIpInfo.first} (${localIpInfo.second})"

        // Bandwidth tests run one at a time so concurrent transfers don't skew each other's throughput
        val gate = Semaphore(1)
        coroutineScope {
            targets.map { node ->
                async(Dispatchers.IO) {
                    gate.withPermit {
                        try {
                            onNodeStart(node.hostname)

                            val benchResult = RealNetworkProbeEngine.executeRealBenchmark(
                                context = context,
                                node = node,
                                targetBytes = targetBytes,
                                timeoutMs = timeoutMs,
                                onProgress = onProgress,
                                onPhaseChange = onPhaseChange
                            )

                            val cachedSshRtt = AppContainer.get(context).ssh.roundTrips.lastMs(node)
                            val isCachedSshRttValid = cachedSshRtt != null &&
                                cachedSshRtt > 0L &&
                                RealNetworkProbeEngine.validatePingSanity(node, cachedSshRtt, node.networkSpeed.lastMeasuredRoute)
                            val pingMsRes = if (isCachedSshRttValid) {
                                cachedSshRtt.toInt()
                            } else {
                                val (open, rtt, routeLabel) = RealNetworkProbeEngine.probeBestRoute(node, 2000)
                                if (open && rtt > 0L && RealNetworkProbeEngine.validatePingSanity(node, rtt, routeLabel)) {
                                    rtt.toInt()
                                } else {
                                    val fallback = existingPings[node.hostname] ?: node.networkSpeed.pingMs
                                    if (fallback > 0 && RealNetworkProbeEngine.validatePingSanity(node, fallback.toLong(), node.networkSpeed.lastMeasuredRoute)) {
                                        fallback
                                    } else {
                                        -1
                                    }
                                }
                            }

                            val store = AppContainer.get(context).fleetStore
                            if (pingMsRes > 0) {
                                store.updateNode(node) { it.copy(networkSpeed = it.networkSpeed.copy(pingMs = pingMsRes)) }
                            }

                            // A test takes a while. Meanwhile the node can have got another name, or be gone
                            val name = store.currentName(node) ?: return@withPermit
                            if (benchResult.appToServerMbps != null || benchResult.serverToAppMbps != null) {
                                val record = BenchmarkRecord(
                                    timestamp = System.currentTimeMillis(),
                                    appToServerMbps = benchResult.appToServerMbps?.takeIf { it.isFinite() && it >= 0.0 } ?: 0.0,
                                    serverToAppMbps = benchResult.serverToAppMbps?.takeIf { it.isFinite() && it >= 0.0 } ?: 0.0,
                                    pingMs = pingMsRes,
                                    hopCount = node.networkSpeed.hopCount.takeIf { it > 0 } ?: -1,
                                    city = cityIsp
                                )
                                FleetDataRepository.saveBenchmarkRecord(context, name, record)
                            }
                            onNodeCompleted(node.copy(hostname = name), benchResult, pingMsRes)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (t: Throwable) {
                            SafeLog.w("Benchmark", "Benchmark failed for ${node.hostname}", t)
                        }
                    }
                }
            }.awaitAll()
        }
    }
}
