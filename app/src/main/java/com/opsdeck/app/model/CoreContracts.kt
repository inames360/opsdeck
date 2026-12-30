package com.opsdeck.app.model

import android.content.Context
import com.opsdeck.app.vpn.XrayCoreBridge
import com.opsdeck.app.work.FleetWorkScheduler
import com.opsdeck.app.ui.components.TracerouteHop
import java.io.File
import kotlinx.coroutines.flow.StateFlow

/**
 * Android-bound gateway contracts backed by `:app` engines.
 * Pure-JVM contracts (`SftpResult`, `SftpDirectoryEntry`, `KeyValueStore`, `DispatcherProvider`, `AppClock`)
 * live in the `:core:common` module.
 */

/** Interface boundary for SFTP file operations (backed by [SshEngine] / [SftpClient]). */
interface SftpGateway {
    suspend fun listFiles(node: FleetNode, remotePath: String, context: Context): List<SftpDirectoryEntry>
    suspend fun readFile(node: FleetNode, remotePath: String, context: Context): String
    /** True when [directory] already has an entry called [name]. */
    suspend fun hasEntry(node: FleetNode, directory: String, name: String, context: Context): Boolean =
        listFiles(node, directory, context).any { it.filename == name }
    suspend fun writeFile(node: FleetNode, remotePath: String, content: String, context: Context): SftpResult
    suspend fun downloadFile(node: FleetNode, remotePath: String, destFile: File, context: Context): Long
    suspend fun uploadBytes(node: FleetNode, remotePath: String, bytes: ByteArray, context: Context): SftpResult
    suspend fun createDirectory(node: FleetNode, remotePath: String, context: Context): SftpResult
    suspend fun renamePath(node: FleetNode, oldPath: String, newPath: String, context: Context): SftpResult
    suspend fun deletePath(node: FleetNode, remotePath: String, isDirectory: Boolean, context: Context): SftpResult
}

internal object DefaultSftpGateway : SftpGateway {
    override suspend fun listFiles(node: FleetNode, remotePath: String, context: Context): List<SftpDirectoryEntry> =
        SshEngine.listFiles(node, remotePath, context).map { entry ->
            SftpDirectoryEntry(
                filename = entry.filename,
                isDirectory = entry.attrs.isDir || entry.attrs.isLink,
                sizeBytes = entry.attrs.size
            )
        }

    override suspend fun readFile(node: FleetNode, remotePath: String, context: Context): String =
        SshEngine.readFile(node, remotePath, context)

    override suspend fun writeFile(node: FleetNode, remotePath: String, content: String, context: Context): SftpResult =
        SftpClient.writeFileResult(node, remotePath, content, context)

    override suspend fun downloadFile(node: FleetNode, remotePath: String, destFile: File, context: Context): Long =
        SshEngine.downloadFileToLocal(node, remotePath, destFile, context)

    override suspend fun uploadBytes(node: FleetNode, remotePath: String, bytes: ByteArray, context: Context): SftpResult =
        SftpClient.uploadBytesResult(node, remotePath, bytes, context)

    override suspend fun createDirectory(node: FleetNode, remotePath: String, context: Context): SftpResult =
        SftpClient.createDirectoryResult(node, remotePath, context)

    override suspend fun renamePath(node: FleetNode, oldPath: String, newPath: String, context: Context): SftpResult =
        SftpClient.renamePathResult(node, oldPath, newPath, context)

    override suspend fun deletePath(node: FleetNode, remotePath: String, isDirectory: Boolean, context: Context): SftpResult =
        SftpClient.deletePathResult(node, remotePath, isDirectory, context)
}

/** Interface boundary for "does this port answer?" (backed by [RealNetworkProbeEngine]). */
interface NetworkProbeGateway {
    /** The SSH port, also through the VPN when it does not answer directly. */
    suspend fun probeTcpHandshake(host: String, port: Int, timeoutMs: Int): Triple<Boolean, Long, String>

    /** Any port, only directly. */
    suspend fun probePort(ip: String, port: Int, timeoutMs: Int): Triple<Boolean, Long, String>

    /** The address of [host], or [host] itself when DNS does not know it. */
    suspend fun resolveDns(host: String): String
}

internal object DefaultNetworkProbeGateway : NetworkProbeGateway {
    override suspend fun probeTcpHandshake(host: String, port: Int, timeoutMs: Int): Triple<Boolean, Long, String> =
        RealNetworkProbeEngine.probeSshPort(host, port, timeoutMs)
    override suspend fun probePort(ip: String, port: Int, timeoutMs: Int): Triple<Boolean, Long, String> =
        RealNetworkProbeEngine.probeTcpHandshake(ip, port, timeoutMs)
    override suspend fun resolveDns(host: String): String = RealNetworkProbeEngine.resolveDns(host)
}

/** Interface boundary for WorkManager scheduling (backed by [FleetWorkScheduler]). */
interface WorkSchedulerGateway {
    fun schedulePeriodicFleetSync(context: Context, intervalMinutes: Long, requireUnmeteredWifi: Boolean)
}

internal object DefaultWorkSchedulerGateway : WorkSchedulerGateway {
    override fun schedulePeriodicFleetSync(context: Context, intervalMinutes: Long, requireUnmeteredWifi: Boolean) {
        FleetWorkScheduler.schedulePeriodicFleetSync(
            context = context,
            intervalMinutes = intervalMinutes,
            requireUnmeteredWifi = requireUnmeteredWifi
        )
    }
}

/** Where [FleetStore] reads and writes the nodes. Everything else goes through that store. */
interface FleetInventoryStore {
    fun loadNodes(context: Context): List<FleetNode>
    fun saveCache(context: Context, nodes: List<FleetNode>)
}

/** Interface boundary for SSH execution (backed by [SshEngine]). */
interface SshTransportGateway {
    suspend fun execute(
        node: FleetNode,
        command: String,
        timeoutMs: Long = SshEngine.STRICT_TIMEOUT_MS.toLong(),
        context: Context? = null
    ): SshCommandResult
}

/** Interface boundary for Xray-core VPN bridge queries (backed by [XrayCoreBridge]). */
interface VpnEngineGateway {
    fun isRunning(): Boolean
    fun coreVersion(): String
    fun measureLiveDelay(testUrl: String = XrayCoreBridge.DEFAULT_DELAY_TEST_URL): Long
}

internal object DefaultFleetInventoryStore : FleetInventoryStore {
    override fun loadNodes(context: Context): List<FleetNode> = OwnNodes.readSaved(context)
    override fun saveCache(context: Context, nodes: List<FleetNode>) = OwnNodes.writeCache(context, nodes)
}

internal object DefaultSshTransportGateway : SshTransportGateway {
    override suspend fun execute(
        node: FleetNode,
        command: String,
        timeoutMs: Long,
        context: Context?
    ): SshCommandResult = SshEngine.executeCommandTyped(node, command, timeoutMs, context)
}

internal object DefaultVpnEngineGateway : VpnEngineGateway {
    override fun isRunning(): Boolean = XrayCoreBridge.isRunning()
    override fun coreVersion(): String = XrayCoreBridge.coreVersion()
    override fun measureLiveDelay(testUrl: String): Long = XrayCoreBridge.measureDelay(testUrl)
}

/** Interface boundary for AdBlock freshness and cached domain loading (backed by [AdBlockListManager]). */
interface AdBlockGateway {
    fun isStale(lastUpdatedMs: Long, nowMs: Long = System.currentTimeMillis()): Boolean
    fun formatFreshnessLabel(lastUpdatedMs: Long, nowMs: Long = System.currentTimeMillis()): String
    fun loadCachedDomains(context: Context, enabledListIds: List<String>, customUrls: List<String> = emptyList()): List<String>
}

internal object DefaultAdBlockGateway : AdBlockGateway {
    override fun isStale(lastUpdatedMs: Long, nowMs: Long): Boolean =
        com.opsdeck.app.vpn.AdBlockListManager.isStale(lastUpdatedMs, nowMs)
    override fun formatFreshnessLabel(lastUpdatedMs: Long, nowMs: Long): String =
        com.opsdeck.app.vpn.AdBlockListManager.formatFreshnessLabel(lastUpdatedMs, nowMs)
    override fun loadCachedDomains(context: Context, enabledListIds: List<String>, customUrls: List<String>): List<String> =
        com.opsdeck.app.vpn.AdBlockListManager.loadCachedDomains(context, enabledListIds, customUrls)
}

/** Interface boundary for node-level telemetry refresh, built-in checks, and SSH backoff/disconnect. */
interface NodeTelemetryGateway {
    fun getInitialNodes(): List<FleetNode>
    fun isBuiltInNode(hostname: String?): Boolean
    suspend fun refreshNodeTelemetry(node: FleetNode): FleetNode
    fun clearNetworkBackoff(node: FleetNode)
    fun disconnectNode(node: FleetNode, reason: String)
}

internal object DefaultNodeTelemetryGateway : NodeTelemetryGateway {
    override fun getInitialNodes(): List<FleetNode> = FleetDataRepository.getInitialNodes()
    override fun isBuiltInNode(hostname: String?): Boolean = FleetDataRepository.isBuiltInNode(hostname)
    override suspend fun refreshNodeTelemetry(node: FleetNode): FleetNode = FleetDataRepository.refreshNodeTelemetry(node)
    override fun clearNetworkBackoff(node: FleetNode) = SshConnectionManager.clearNetworkBackoff(node)
    override fun disconnectNode(node: FleetNode, reason: String) {
        SshConnectionManager.disconnectNode(node, reason)
    }
}

/** Interface boundary for Tailscale ACL API operations (backed by [TailscaleAclClient]). */
interface TailscaleAclGateway {
    val adminAclsUrl: String
    suspend fun fetchPolicy(settings: TailscaleApiSettings): Result<TailscaleAclDocument>
    suspend fun validatePolicy(settings: TailscaleApiSettings, hujson: String): Result<TailscaleAclValidationResult>
    suspend fun savePolicy(settings: TailscaleApiSettings, hujson: String, etag: String?): Result<TailscaleAclDocument>
    fun parseDerpEntries(hujson: String): List<TailscaleDerpEntry>
    /** Device counts for the Home Tailscale card; needs an API token or OAuth `devices:core:read`. */
    suspend fun fetchPeerSummary(settings: TailscaleApiSettings): Result<TailscalePeerSummary> =
        Result.failure(UnsupportedOperationException("Peer counts are not available from this gateway."))
}

internal object DefaultTailscaleAclGateway : TailscaleAclGateway {
    override val adminAclsUrl: String get() = TailscaleAclClient.ADMIN_ACLS_URL
    override suspend fun fetchPolicy(settings: TailscaleApiSettings): Result<TailscaleAclDocument> =
        TailscaleAclClient.fetchPolicy(settings)
    override suspend fun validatePolicy(settings: TailscaleApiSettings, hujson: String): Result<TailscaleAclValidationResult> =
        TailscaleAclClient.validatePolicy(settings, hujson)
    override suspend fun savePolicy(settings: TailscaleApiSettings, hujson: String, etag: String?): Result<TailscaleAclDocument> =
        TailscaleAclClient.savePolicy(settings, hujson, etag)
    override fun parseDerpEntries(hujson: String): List<TailscaleDerpEntry> =
        TailscaleAclClient.parseDerpEntries(hujson)
    override suspend fun fetchPeerSummary(settings: TailscaleApiSettings): Result<TailscalePeerSummary> =
        TailscaleAclClient.fetchPeerSummary(settings)
}

/** Interface boundary for latency/route probes, traceroute, and benchmark history (backed by [RealNetworkProbeEngine] & [FleetDataRepository]). */
interface MetricsProbeGateway {
    suspend fun probeBestRoute(node: FleetNode, timeoutMs: Int = 2500): Triple<Boolean, Long, String>
    fun validatePingSanity(node: FleetNode, rttMs: Long, routeLabel: String): Boolean
    suspend fun probeTraceroute(targetHost: String): Pair<List<TracerouteHop>, String?>
    fun defaultBenchmarkBytes(context: Context): Long
    fun getBenchmarkHistory(context: Context, hostname: String): List<BenchmarkRecord>
}

internal object DefaultMetricsProbeGateway : MetricsProbeGateway {
    override suspend fun probeBestRoute(node: FleetNode, timeoutMs: Int): Triple<Boolean, Long, String> =
        RealNetworkProbeEngine.probeBestRoute(node, timeoutMs)
    override fun validatePingSanity(node: FleetNode, rttMs: Long, routeLabel: String): Boolean =
        RealNetworkProbeEngine.validatePingSanity(node, rttMs, routeLabel)
    override suspend fun probeTraceroute(targetHost: String): Pair<List<TracerouteHop>, String?> =
        RealNetworkProbeEngine.probeTraceroute(targetHost)
    override fun defaultBenchmarkBytes(context: Context): Long =
        RealNetworkProbeEngine.defaultBenchmarkBytes(context)
    override fun getBenchmarkHistory(context: Context, hostname: String): List<BenchmarkRecord> =
        FleetDataRepository.getBenchmarkHistory(context, hostname)
}

/** Interface boundary for interactive SSH terminal tabs, status, and shell I/O (backed by [SshEngine] & [SshConnectionManager]). */
interface TerminalSessionGateway {
    val terminalTabs: List<PersistentTerminalSession>
    var activeTerminalTabId: String
    val connectionStateRevision: StateFlow<Long>
    fun connectionStatus(node: FleetNode): SshConnectionManager.ServerStatus?
    fun setAdHocPassword(hostname: String, password: String?)
    fun writeToShell(data: String, appendCarriageReturn: Boolean, sessionId: String): Boolean
    fun openNewTerminalTab(): PersistentTerminalSession
    fun closeTerminalTab(tabId: String)
    /** Recreates the tabs saved before Android killed the process; no-op by default. */
    fun restoreTabLayout(context: Context) {}
    fun currentTabLayout(): TerminalTabLayoutStore.Layout? = null
    fun saveTabLayout(context: Context, layout: TerminalTabLayoutStore.Layout) {}
    fun restoredTab(tabId: String): TerminalTabLayoutStore.SavedTab? = null
    fun forgetRestoredTab(tabId: String) {}
}

internal object DefaultTerminalSessionGateway : TerminalSessionGateway {
    override val terminalTabs: List<PersistentTerminalSession> get() = SshEngine.terminalTabs
    override var activeTerminalTabId: String
        get() = SshEngine.activeTerminalTabId
        set(value) {
            SshEngine.activeTerminalTabId = value
        }
    override val connectionStateRevision: StateFlow<Long> get() = SshConnectionManager.stateRevision
    override fun connectionStatus(node: FleetNode): SshConnectionManager.ServerStatus? = SshEngine.connectionStatus(node)
    override fun setAdHocPassword(hostname: String, password: String?) = SshEngine.setAdHocPassword(hostname, password)
    override fun writeToShell(data: String, appendCarriageReturn: Boolean, sessionId: String): Boolean =
        SshEngine.writeToShell(data, appendCarriageReturn = appendCarriageReturn, sessionId = sessionId)
    override fun openNewTerminalTab(): PersistentTerminalSession = SshEngine.openNewTerminalTab()
    override fun closeTerminalTab(tabId: String) = SshEngine.closeTerminalTab(tabId)
    override fun restoreTabLayout(context: Context) {
        SshEngine.restoreTerminalTabs(TerminalTabLayoutStore.load(context))
    }
    override fun currentTabLayout(): TerminalTabLayoutStore.Layout = SshEngine.currentTabLayout()
    override fun saveTabLayout(context: Context, layout: TerminalTabLayoutStore.Layout) =
        TerminalTabLayoutStore.save(context, layout)
    override fun restoredTab(tabId: String): TerminalTabLayoutStore.SavedTab? = SshEngine.restoredTabHosts[tabId]
    override fun forgetRestoredTab(tabId: String) {
        SshEngine.restoredTabHosts.remove(tabId)
    }
}
