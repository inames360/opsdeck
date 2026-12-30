package com.opsdeck.app.ui.components

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.opsdeck.app.model.AppContainer
import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.model.RealNetworkProbeEngine
import com.opsdeck.app.model.SafeLog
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

data class TracerouteHop(
    val hopNumber: Int,
    val ip: String,
    val hostname: String,
    val rttMs: Int,
    val isTarget: Boolean = false
)

data class PortScanResult(
    val port: Int,
    val serviceName: String,
    val isOpen: Boolean,
    val rttMs: Long,
    val statusText: String
)

/** What a port scan looks at. */
internal val COMMON_PORTS = listOf(
    21 to "FTP File Transfer",
    22 to "SSH (Standard)",
    25 to "SMTP Mail",
    53 to "DNS Name Resolution",
    80 to "HTTP Ingress",
    110 to "POP3 Mail",
    143 to "IMAP Mail",
    443 to "HTTPS / Xray REALITY",
    465 to "SMTPS Secure Mail",
    587 to "SMTP Submission",
    993 to "IMAPS Secure Mail",
    995 to "POP3S Secure Mail",
    1194 to "OpenVPN Tunnel",
    2222 to "SSH (Managed / Alt)",
    2375 to "Docker Engine HTTP",
    2376 to "Docker Engine TLS",
    3000 to "Grafana Monitoring",
    3306 to "MySQL / MariaDB",
    3389 to "RDP Remote Desktop",
    4000 to "LiteLLM AI Gateway",
    5432 to "PostgreSQL Database",
    5900 to "VNC Remote Desktop",
    6379 to "Redis Key-Value Cache",
    6443 to "Kubernetes API Server",
    8080 to "HTTP Web Proxy / Alt",
    8443 to "HTTPS Alt / Cloudflare",
    9000 to "Portainer Management",
    9090 to "Prometheus Metrics",
    11434 to "Ollama Local LLM AI",
    27017 to "MongoDB Database",
    41641 to "Tailscale Peer",
    51820 to "WireGuard VPN"
)

/** An address that DNS gave while the sheet was about [hostname]; it can change to another node while it is open. */
data class ResolvedAddress(val hostname: String?, val ip: String)

@Immutable
data class NetworkDiagnosticsUiState(
    val isTesting: Boolean = false,
    val isScanning: Boolean = false,
    /** Null until the port was checked. */
    val tcpOpen: Boolean? = null,
    val tcpStatus: String = "",
    val resolved: ResolvedAddress? = null,
    val hops: List<TracerouteHop> = emptyList(),
    /** Why there is no full route. */
    val routeNotice: String? = null,
    val ports: List<PortScanResult> = emptyList()
) {
    val isBusy: Boolean get() = isTesting || isScanning
}

/** The checks of [NetworkDiagnosticsSheet]. It lives as long as the sheet: closing it stops what still runs. */
class NetworkDiagnosticsViewModel(private val container: AppContainer) : ViewModel() {

    private val _uiState = MutableStateFlow(NetworkDiagnosticsUiState())
    val uiState: StateFlow<NetworkDiagnosticsUiState> = _uiState.asStateFlow()

    /** The user typed another address, and all results belong to the old one. */
    fun forgetResults(node: FleetNode?) = _uiState.update {
        it.copy(tcpOpen = null, resolved = ResolvedAddress(node?.hostname, ""), hops = emptyList(), routeNotice = null, ports = emptyList())
    }

    fun forgetPortResult() = _uiState.update { it.copy(tcpOpen = null) }

    /** Checks one port and then the route. [node] is the one the sheet is about; [target] can be something else. */
    fun checkPort(node: FleetNode?, target: String, port: Int, onClearBanner: () -> Unit) {
        val host = target.trim()
        if (host.isBlank() || _uiState.value.isTesting) return
        _uiState.update { it.copy(isTesting = true, tcpOpen = null, hops = emptyList(), routeNotice = null) }
        onClearBanner()
        viewModelScope.launch {
            try {
                val ip = resolve(node, host)
                if (isUnresolved(host, ip)) {
                    _uiState.update {
                        it.copy(tcpStatus = "UNRESOLVED 🔴 (DNS failed)", tcpOpen = false, routeNotice = "DNS resolution failed. Target is unreachable.")
                    }
                } else {
                    // The port shows its result at once, because the trace is slow
                    val (isOpen, _, statusText) = container.networkProbeGateway.probePort(ip, port, CHECK_TIMEOUT_MS)
                    _uiState.update { it.copy(tcpStatus = statusText, tcpOpen = isOpen) }
                    val (hops, notice) = container.metricsProbeGateway.probeTraceroute(ip)
                    _uiState.update { it.copy(hops = hops, routeNotice = notice) }
                    saveRoute(node, host, ip, hops)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val reason = e.localizedMessage ?: e.javaClass.simpleName
                // The port may have answered before the trace failed
                _uiState.update { if (it.tcpOpen == null) it.copy(tcpOpen = false, tcpStatus = "Probe failed: $reason") else it.copy(routeNotice = "The route could not be read: $reason") }
            } finally {
                _uiState.update { it.copy(isTesting = false) }
            }
        }
    }

    fun scanPorts(node: FleetNode?, target: String, onClearBanner: () -> Unit, onMessage: (String) -> Unit) {
        val host = target.trim()
        if (host.isBlank() || _uiState.value.isScanning) return
        _uiState.update { it.copy(isScanning = true, ports = emptyList()) }
        onClearBanner()
        viewModelScope.launch {
            try {
                val ip = resolve(node, host)
                if (isUnresolved(host, ip)) {
                    onMessage("DNS resolution failed for $host. Target is unreachable.")
                } else {
                    SafeLog.d(LOG_TAG, "[PORTSCAN_START] [SCAN_START] target=$host resolved=$ip totalPorts=${COMMON_PORTS.size}")
                    scanCommonPorts(ip)
                    val ports = _uiState.value.ports
                    SafeLog.d(LOG_TAG, "[PORTSCAN_COMPLETE] target=$ip openCount=${ports.count { it.isOpen }}/${ports.size}")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onMessage("Port scan failed: ${e.localizedMessage ?: e.javaClass.simpleName}")
            } finally {
                _uiState.update { it.copy(isScanning = false) }
            }
        }
    }

    private suspend fun scanCommonPorts(ip: String) = coroutineScope {
        val gate = Semaphore(PORTS_AT_ONCE)
        COMMON_PORTS.map { (port, service) ->
            async(container.dispatchers.io) {
                gate.withPermit {
                    val result = scanPort(ip, port, service)
                    _uiState.update { it.copy(ports = it.ports + result) }
                }
            }
        }.awaitAll()
    }

    private suspend fun scanPort(ip: String, port: Int, service: String): PortScanResult = try {
        val (isOpen, rttMs, status) = container.networkProbeGateway.probePort(ip, port, SCAN_TIMEOUT_MS)
        val logTag = when {
            isOpen -> "SCAN_SUCCESS"
            status.contains("TIMEOUT") -> "SCAN_TIMEOUT"
            else -> "SCAN_FAILURE"
        }
        SafeLog.d(LOG_TAG, "[$logTag] [PORTSCAN_RESULT] port=$port service=$service open=$isOpen rtt=${rttMs}ms status=$status")
        PortScanResult(port, service, isOpen, rttMs, status)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        SafeLog.d(LOG_TAG, "[SCAN_FAILURE] [PORTSCAN_ERROR] port=$port error=${e.localizedMessage}")
        PortScanResult(port, service, false, -1L, "CLOSED 🔴 (Error)")
    }

    private suspend fun resolve(node: FleetNode?, host: String): String {
        val ip = container.networkProbeGateway.resolveDns(host)
        _uiState.update { it.copy(resolved = ResolvedAddress(node?.hostname, ip)) }
        return ip
    }

    /** Keeps the hops and the ping of the node that was checked. A router on the way says nothing about the server. */
    private suspend fun saveRoute(shown: FleetNode?, host: String, ip: String, hops: List<TracerouteHop>) {
        val last = hops.lastOrNull()?.takeIf { it.isTarget } ?: return
        val store = container.fleetStore
        val node = shown?.takeIf { it.isAt(host, ip) }
            ?: withContext(container.dispatchers.io) { store.load() }.find { it.isAt(host, ip) }
            ?: return
        val isRealPing = last.rttMs > 0 &&
            RealNetworkProbeEngine.validatePingSanity(node, last.rttMs.toLong(), node.networkSpeed.lastMeasuredRoute, ip)
        store.updateNode(node.hostname) { saved ->
            saved.copy(
                networkSpeed = saved.networkSpeed.copy(
                    hopCount = hops.hopsToTarget() ?: saved.networkSpeed.hopCount,
                    pingMs = if (isRealPing) last.rttMs else saved.networkSpeed.pingMs
                )
            )
        }
    }

    private companion object {
        const val LOG_TAG = "SbDiagnostics"
        const val CHECK_TIMEOUT_MS = 3000
        const val SCAN_TIMEOUT_MS = 1500
        const val PORTS_AT_ONCE = 16
    }
}

private fun FleetNode.isAt(host: String, ip: String): Boolean =
    listOf(publicIp, tailscaleIp, hostname, cloudflareDns.record).any { host.equals(it, ignoreCase = true) } ||
        listOf(publicIp, tailscaleIp).any { ip.equals(it, ignoreCase = true) }

private val IPV4_LITERAL_REGEX = Regex("""\d{1,3}\.\d{1,3}\.\d{1,3}\.\d{1,3}""")

private fun isIpLiteral(text: String): Boolean = text.matches(IPV4_LITERAL_REGEX) || text.contains(":")

/** DNS gives the name back when it does not know it. */
private fun isUnresolved(host: String, ip: String): Boolean = !isIpLiteral(host) && !isIpLiteral(ip)
