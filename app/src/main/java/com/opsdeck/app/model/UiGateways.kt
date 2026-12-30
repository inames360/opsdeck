package com.opsdeck.app.model

import android.content.Context
import com.google.gson.Gson
import java.lang.reflect.Type
import kotlinx.coroutines.flow.StateFlow

/**
 * Gateways the `ui/` layer uses instead of calling [SshEngine], [FleetDataRepository] or [SshConnectionManager]
 * directly (1.0.0-rc.5 architecture step 1). `Rc5UiEngineBoundaryTest` keeps `ui/` on this side of the line.
 * Both defaults only delegate, so behaviour is unchanged; tests swap them through [AppContainer].
 */

/** Pure SSH command helpers: no session, no state. */
object SshCommands {
    const val SAFE_REBOOT_COMMAND: String = SshEngine.SAFE_REBOOT_COMMAND
    const val MAX_TERMINAL_TABS: Int = SshEngine.MAX_TERMINAL_TABS
    fun shellQuote(raw: String): String = SshRoutingPolicy.shellQuote(raw)
}

/** Pure fleet-node helpers: the persisted JSON codec and the built-in node check. */
object FleetNodeSupport {
    val gson: Gson get() = FleetDataRepository.gson
    val FLEET_NODE_LIST_TYPE: Type get() = FleetDataRepository.FLEET_NODE_LIST_TYPE
    val STRING_LIST_TYPE: Type get() = FleetDataRepository.STRING_LIST_TYPE
    fun sanitizeDecodedNode(raw: FleetNode?): FleetNode? = FleetDataRepository.sanitizeDecodedNode(raw)
    fun isBuiltInNode(hostname: String?): Boolean = FleetDataRepository.isBuiltInNode(hostname)
}

/** Fleet inventory, telemetry refresh, caches and host onboarding (backed by [FleetDataRepository]). */
interface FleetRepositoryGateway {
    fun loadSavedNodes(context: Context?): List<FleetNode>
    fun saveNodesCache(context: Context?, nodes: List<FleetNode>?)
    fun saveCustomNode(context: Context?, newNode: FleetNode?)
    fun importNodes(context: Context, imported: List<FleetNode>)
    fun removeCustomNode(context: Context?, hostname: String?): List<FleetNode>
    fun moveNodeData(context: Context?, fromHostname: String, toHostname: String)
    fun isBuiltInNode(hostname: String?): Boolean
    suspend fun refreshNodeTelemetry(node: FleetNode): FleetNode
    /** [onChecked] gets each node as soon as its check is done. */
    suspend fun refreshAllNodesLive(nodes: List<FleetNode>, onChecked: (FleetNode) -> Unit = {}): List<FleetNode>
    fun mergeTelemetryIntoLatest(context: Context?, refreshed: List<FleetNode>): List<FleetNode>
    fun resolveRefreshState(previousRefreshMs: Long, updatedNodes: List<FleetNode>, wasFreshThisSession: Boolean): Pair<Long, Boolean>
    suspend fun verifyAndSyncDns(nodes: List<FleetNode>, allNodes: List<FleetNode> = nodes, onProblem: (String) -> Unit = {}): List<FleetNode>
    fun getAiGatewayCache(context: Context?): AiGatewayStatus
    fun saveAiGatewayCache(context: Context?, status: AiGatewayStatus?)
    fun getSslCertificatesCache(context: Context?): List<SslCertificateInfo>
    fun saveSslCertificatesCache(context: Context?, certs: List<SslCertificateInfo>?)
    fun getAllBenchmarkHistory(context: Context?): Map<String, List<BenchmarkRecord>>

    suspend fun probeAndDetectHost(
        hostInput: String?,
        customHostname: String? = null,
        sshPort: Int? = null,
        sshUser: String? = null,
        tailscaleIpOverride: String? = null,
        regionOverride: String? = null,
        providerOverride: String? = null,
        rolesOverride: List<String>? = null,
        dnsRecordOverride: String? = null,
        sshAuthMode: String = HostSshAuthMode.GLOBAL_DEFAULT.storageKey,
        notes: String = "",
        skipProbe: Boolean = false,
        isNameTaken: (String) -> Boolean = { false }
    ): FleetNode

    suspend fun migrateNodeIp(
        context: Context,
        node: FleetNode,
        newIpRaw: String,
        targetType: IpTargetType,
        updateCloudflareDns: Boolean = true,
        regenerateProxyConfig: Boolean = true,
        verifyRemoteConnectivity: Boolean = true,
        updateTailscaleDerpMap: Boolean = false,
        onStepProgress: (stepIndex: Int, stepName: String, success: Boolean, detail: String) -> Unit = { _, _, _, _ -> }
    ): NodeMigrationResult
}

internal object DefaultFleetRepositoryGateway : FleetRepositoryGateway {
    override fun loadSavedNodes(context: Context?): List<FleetNode> = FleetDataRepository.loadSavedNodes(context)
    override fun saveNodesCache(context: Context?, nodes: List<FleetNode>?) {
        FleetDataRepository.saveNodesCache(context, nodes)
    }
    override fun importNodes(context: Context, imported: List<FleetNode>) = FleetDataRepository.importNodes(context, imported)
    override fun saveCustomNode(context: Context?, newNode: FleetNode?) {
        FleetDataRepository.saveCustomNode(context, newNode)
    }
    override fun removeCustomNode(context: Context?, hostname: String?): List<FleetNode> =
        FleetDataRepository.removeCustomNode(context, hostname)
    override fun moveNodeData(context: Context?, fromHostname: String, toHostname: String) =
        FleetDataRepository.moveNodeData(context, fromHostname, toHostname)
    override fun isBuiltInNode(hostname: String?): Boolean = FleetDataRepository.isBuiltInNode(hostname)
    override suspend fun refreshNodeTelemetry(node: FleetNode): FleetNode = FleetDataRepository.refreshNodeTelemetry(node)
    override suspend fun refreshAllNodesLive(nodes: List<FleetNode>, onChecked: (FleetNode) -> Unit): List<FleetNode> =
        FleetDataRepository.refreshAllNodesLive(nodes, onChecked)
    override fun mergeTelemetryIntoLatest(context: Context?, refreshed: List<FleetNode>): List<FleetNode> =
        FleetDataRepository.mergeTelemetryIntoLatest(context, refreshed)
    override fun resolveRefreshState(
        previousRefreshMs: Long,
        updatedNodes: List<FleetNode>,
        wasFreshThisSession: Boolean
    ): Pair<Long, Boolean> = FleetDataRepository.resolveRefreshState(previousRefreshMs, updatedNodes, wasFreshThisSession)
    override suspend fun verifyAndSyncDns(nodes: List<FleetNode>, allNodes: List<FleetNode>, onProblem: (String) -> Unit): List<FleetNode> =
        FleetDataRepository.verifyAndSyncDns(nodes, allNodes, onProblem)
    override fun getAiGatewayCache(context: Context?): AiGatewayStatus = FleetDataRepository.getAiGatewayCache(context)
    override fun saveAiGatewayCache(context: Context?, status: AiGatewayStatus?) {
        FleetDataRepository.saveAiGatewayCache(context, status)
    }
    override fun getSslCertificatesCache(context: Context?): List<SslCertificateInfo> =
        FleetDataRepository.getSslCertificatesCache(context)
    override fun saveSslCertificatesCache(context: Context?, certs: List<SslCertificateInfo>?) {
        FleetDataRepository.saveSslCertificatesCache(context, certs)
    }
    override fun getAllBenchmarkHistory(context: Context?): Map<String, List<BenchmarkRecord>> =
        FleetDataRepository.getAllBenchmarkHistory(context)

    override suspend fun probeAndDetectHost(
        hostInput: String?,
        customHostname: String?,
        sshPort: Int?,
        sshUser: String?,
        tailscaleIpOverride: String?,
        regionOverride: String?,
        providerOverride: String?,
        rolesOverride: List<String>?,
        dnsRecordOverride: String?,
        sshAuthMode: String,
        notes: String,
        skipProbe: Boolean,
        isNameTaken: (String) -> Boolean
    ): FleetNode = FleetDataRepository.probeAndDetectHost(
        hostInput = hostInput,
        customHostname = customHostname,
        sshPort = sshPort,
        sshUser = sshUser,
        tailscaleIpOverride = tailscaleIpOverride,
        regionOverride = regionOverride,
        providerOverride = providerOverride,
        rolesOverride = rolesOverride,
        dnsRecordOverride = dnsRecordOverride,
        sshAuthMode = sshAuthMode,
        notes = notes,
        skipProbe = skipProbe,
        isNameTaken = isNameTaken
    )

    override suspend fun migrateNodeIp(
        context: Context,
        node: FleetNode,
        newIpRaw: String,
        targetType: IpTargetType,
        updateCloudflareDns: Boolean,
        regenerateProxyConfig: Boolean,
        verifyRemoteConnectivity: Boolean,
        updateTailscaleDerpMap: Boolean,
        onStepProgress: (stepIndex: Int, stepName: String, success: Boolean, detail: String) -> Unit
    ): NodeMigrationResult = FleetDataRepository.migrateNodeIp(
        context = context,
        node = node,
        newIpRaw = newIpRaw,
        targetType = targetType,
        updateCloudflareDns = updateCloudflareDns,
        regenerateProxyConfig = regenerateProxyConfig,
        verifyRemoteConnectivity = verifyRemoteConnectivity,
        updateTailscaleDerpMap = updateTailscaleDerpMap,
        onStepProgress = onStepProgress
    )
}

/** SSH credentials, ad-hoc commands, app lifecycle and the session pool (backed by [SshEngine] & [SshConnectionManager]). */
interface SshSessionGateway {
    var routingMode: String
    fun loadIdentity(context: Context?)
    fun saveCredentials(context: Context, privateKey: String, password: String, passphrase: String)

    suspend fun executeCommand(
        node: FleetNode,
        command: String,
        timeoutMs: Long = SshEngine.STRICT_TIMEOUT_MS.toLong(),
        context: Context? = null,
        idempotent: Boolean = false,
        trim: Boolean = true
    ): String

    suspend fun executeCommandTyped(
        node: FleetNode,
        command: String,
        timeoutMs: Long = SshEngine.STRICT_TIMEOUT_MS.toLong(),
        context: Context? = null,
        idempotent: Boolean = false,
        trim: Boolean = true
    ): SshCommandResult

    suspend fun streamCommandOutput(node: FleetNode, command: String, context: Context? = null, onLine: (String) -> Unit)

    fun connectionStatus(node: FleetNode): SshConnectionManager.ServerStatus?
    fun onAppForegrounded()
    fun onAppBackgrounded()

    val stateRevision: StateFlow<Long>
    fun poolSummary(): SshConnectionManager.PoolSummary
    fun nextIdleCheckDelayMs(): Long
    fun evictIdleSessions(): Int
    fun disconnectIdleBackgroundSessions(): Int
    fun disconnectConnectedSessions(reason: String): Int
    fun disconnectNode(node: FleetNode, reason: String, resetAuthLockout: Boolean = false): Boolean
    fun disconnectAll(reason: String)
    fun setIdleTimeoutMinutes(minutes: Int)
    fun clearNetworkBackoff(node: FleetNode)
    fun clearAllNetworkBackoffs()
    fun onTransportHandOff(networkType: String, isVpnActive: Boolean): Int
}

internal object DefaultSshSessionGateway : SshSessionGateway {
    override var routingMode: String
        get() = SshEngine.routingMode
        set(value) {
            SshEngine.routingMode = value
        }
    override fun loadIdentity(context: Context?) = SshEngine.loadIdentity(context)
    override fun saveCredentials(context: Context, privateKey: String, password: String, passphrase: String) =
        SshEngine.saveCredentials(context, privateKey, password, passphrase)

    override suspend fun executeCommand(
        node: FleetNode,
        command: String,
        timeoutMs: Long,
        context: Context?,
        idempotent: Boolean,
        trim: Boolean
    ): String = SshEngine.executeCommand(node, command, timeoutMs, context, idempotent, trim)

    override suspend fun executeCommandTyped(
        node: FleetNode,
        command: String,
        timeoutMs: Long,
        context: Context?,
        idempotent: Boolean,
        trim: Boolean
    ): SshCommandResult = SshEngine.executeCommandTyped(node, command, timeoutMs, context, idempotent, trim)

    override suspend fun streamCommandOutput(node: FleetNode, command: String, context: Context?, onLine: (String) -> Unit) {
        SshEngine.streamCommandOutput(node, command, context, onLine)
    }

    override fun connectionStatus(node: FleetNode): SshConnectionManager.ServerStatus? = SshEngine.connectionStatus(node)
    override fun onAppForegrounded() = SshEngine.onAppForegrounded()
    override fun onAppBackgrounded() = SshEngine.onAppBackgrounded()

    override val stateRevision: StateFlow<Long> get() = SshConnectionManager.stateRevision
    override fun poolSummary(): SshConnectionManager.PoolSummary = SshConnectionManager.poolSummary()
    override fun nextIdleCheckDelayMs(): Long = SshConnectionManager.nextIdleCheckDelayMs()
    override fun evictIdleSessions(): Int = SshConnectionManager.evictIdleSessions()
    override fun disconnectIdleBackgroundSessions(): Int = SshConnectionManager.disconnectIdleBackgroundSessions()
    override fun disconnectConnectedSessions(reason: String): Int = SshConnectionManager.disconnectConnectedSessions(reason)
    override fun disconnectNode(node: FleetNode, reason: String, resetAuthLockout: Boolean): Boolean =
        SshConnectionManager.disconnectNode(node, reason, resetAuthLockout)
    override fun disconnectAll(reason: String) = SshConnectionManager.disconnectAll(reason)
    override fun setIdleTimeoutMinutes(minutes: Int) = SshConnectionManager.setIdleTimeoutMinutes(minutes)
    override fun clearNetworkBackoff(node: FleetNode) = SshConnectionManager.clearNetworkBackoff(node)
    override fun clearAllNetworkBackoffs() = SshConnectionManager.clearAllNetworkBackoffs()
    override fun onTransportHandOff(networkType: String, isVpnActive: Boolean): Int =
        SshConnectionManager.onTransportHandOff(networkType, isVpnActive)
}
