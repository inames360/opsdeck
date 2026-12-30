package com.opsdeck.app.model

import android.content.Context
import com.opsdeck.app.vpn.OpsDeckVpnService
import com.opsdeck.app.vpn.VpnRuntimeSnapshot
import com.opsdeck.app.vpn.VpnSettings
import com.opsdeck.app.vpn.XrayConfigBuilder
import com.opsdeck.app.vpn.usesTrafficRoutes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class IpChangeOptions(
    val updateCloudflareDns: Boolean,
    val syncVpnProfiles: Boolean,
    val verifyRemoteConnectivity: Boolean,
    val updateTailscaleDerpMap: Boolean
)

/** The running or last IP change. [result] is null while it runs. */
data class IpChange(
    val hostname: String,
    val fromIp: String,
    val isRequestingCloudIp: Boolean = false,
    val steps: List<MigrationStepResult> = emptyList(),
    val result: NodeMigrationResult? = null,
    /** Blank until a cloud provider has given it. */
    val newIp: String = ""
) {
    val isRunning: Boolean get() = result == null
}

/**
 * Changes the IP of a node, one at a time, independent of any screen. A cloud change releases the old IP before it gets
 * the new one, so closing the dialog, the app lock or a rotated phone must not end it in between.
 */
class IpChangeRunner internal constructor(
    private val context: Context,
    private val fleetRepository: FleetRepositoryGateway,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
) {
    private val _state = MutableStateFlow<IpChange?>(null)
    val state: StateFlow<IpChange?> = _state.asStateFlow()

    private val _changedNodes = MutableSharedFlow<FleetNode>(extraBufferCapacity = 8, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    /** Nodes with their new IP, for whoever holds a list of nodes in memory. */
    val changedNodes: SharedFlow<FleetNode> = _changedNodes.asSharedFlow()

    /** The user has seen the result. */
    fun forget(hostname: String) = _state.update { cur -> cur?.takeIf { it.isRunning || !it.hostname.equals(hostname, ignoreCase = true) } }

    fun migrate(node: FleetNode, newIp: String, targetType: IpTargetType, options: IpChangeOptions): Boolean {
        val fromIp = if (targetType == IpTargetType.PUBLIC_IP) node.publicIp else node.tailscaleIp
        return start(node, IpChange(node.hostname, fromIp, newIp = newIp.trim())) {
            // The VPN that runs through this node died with the old IP, and a DNS change is not sent a second time without it
            if (targetType == IpTargetType.PUBLIC_IP && runsVpnThrough(node)) HttpTransport.withoutVpnProxy { migrateNode(node, newIp, targetType, options) }
            else migrateNode(node, newIp, targetType, options)
        }
    }

    /** Gets a new public IP from the cloud provider, then does everything [migrate] does. */
    fun rotate(node: FleetNode, oci: OciRegionAccount?, gcp: GcpCloudAccount?, options: IpChangeOptions): Boolean {
        val pending = AppContainer.get(context).pendingIpRotations.of(node)
        return rotate(node, options, runsVpnThrough(node)) {
            // The provider knows the server by its IP, not by a domain
            val oldIp = node.currentPublicIp().ifBlank { node.publicIp }
            _state.update { it?.copy(fromIp = oldIp) }
            when {
                oci != null -> OciIpRotator.rotateEphemeralPublicIp(oci, oldIp, pending)
                gcp != null -> GcpIpRotator.rotateEphemeralPublicIp(gcp, listOf(gcp.instanceName, node.hostname), oldIp, pending)
                else -> Result.failure(IllegalStateException("No cloud API credentials configured"))
            }
        }
    }

    internal fun rotate(
        node: FleetNode,
        options: IpChangeOptions,
        vpnRunsThroughNode: Boolean,
        requestNewIp: suspend () -> Result<CloudIpRotationResult>
    ): Boolean = start(node, IpChange(node.hostname, node.publicIp, isRequestingCloudIp = true)) {
        // The VPN dies with the old IP. Going direct from the start also proves that the provider can be reached without it.
        if (vpnRunsThroughNode) HttpTransport.withoutVpnProxy { rotateAndMigrate(node, options, true, requestNewIp) }
        else rotateAndMigrate(node, options, false, requestNewIp)
    }

    private suspend fun rotateAndMigrate(
        node: FleetNode,
        options: IpChangeOptions,
        vpnRunsThroughNode: Boolean,
        requestNewIp: suspend () -> Result<CloudIpRotationResult>
    ): NodeMigrationResult {
        val rotated = requestNewIp().getOrElse { err ->
            val unreachable = vpnRunsThroughNode && err !is CloudIpPartialFailureException && err.isNetworkFailure()
            val reason = if (unreachable) {
                "Your VPN runs through ${node.hostname} and the cloud provider cannot be reached without it. Nothing was changed. Connect to another server first."
            } else {
                err.localizedMessage ?: "Cloud IP rotation failed"
            }
            val failed = MigrationStepResult(1, CLOUD_STEP, false, reason)
            addStep(failed)
            return NodeMigrationResult(false, node, listOf(failed), "Cloud IP rotation failed: $reason")
        }
        val cloudStep = MigrationStepResult(1, CLOUD_STEP, true, rotated.detail)
        addStep(cloudStep)
        _state.update { it?.copy(isRequestingCloudIp = false, newIp = rotated.newPublicIp) }

        val result = migrateNode(node, rotated.newPublicIp, IpTargetType.PUBLIC_IP, options, stepOffset = 1)
        val change = "${node.publicIp} -> ${rotated.newPublicIp}"
        return result.copy(
            steps = listOf(cloudStep) + result.steps.map { it.copy(stepIndex = it.stepIndex + 1) },
            summaryMessage = if (result.success) {
                "Auto-rotated via ${rotated.providerLabel} & synced ($change)."
            } else {
                val detail = result.steps.firstOrNull { !it.success }?.detail ?: "One or more follow-up steps failed"
                "Cloud IP rotated via ${rotated.providerLabel} ($change), but sync reported an issue: $detail"
            }
        )
    }

    private suspend fun migrateNode(
        node: FleetNode,
        newIp: String,
        targetType: IpTargetType,
        options: IpChangeOptions,
        stepOffset: Int = 0
    ): NodeMigrationResult = fleetRepository.migrateNodeIp(
        context = context,
        node = node,
        newIpRaw = newIp,
        targetType = targetType,
        updateCloudflareDns = options.updateCloudflareDns,
        regenerateProxyConfig = options.syncVpnProfiles,
        verifyRemoteConnectivity = options.verifyRemoteConnectivity,
        updateTailscaleDerpMap = options.updateTailscaleDerpMap,
        onStepProgress = { idx, name, ok, detail -> addStep(MigrationStepResult(idx + stepOffset, name, ok, detail)) }
    )

    private fun start(node: FleetNode, initial: IpChange, work: suspend () -> NodeMigrationResult): Boolean {
        while (true) {
            val current = _state.value
            if (current?.isRunning == true) return false
            if (_state.compareAndSet(current, initial)) break
        }
        scope.launch {
            val result = try {
                work()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                SafeLog.w(TAG, "IP change of ${node.hostname}", e)
                NodeMigrationResult(
                    success = false,
                    updatedNode = node,
                    steps = _state.value?.steps.orEmpty(),
                    summaryMessage = "Could not change the IP: ${e.localizedMessage ?: e.javaClass.simpleName}"
                )
            }
            if (result.success || result.updatedNode != node) {
                if (result.updatedNode.publicIp != node.publicIp) {
                    // The noted IP is that of the server, which a node added by a domain does not hold
                    val oldIps = setOfNotNull(node.publicIp, _state.value?.fromIp)
                    oldIps.forEach { AppContainer.get(context).pendingIpRotations.forget(it) }
                }
                _changedNodes.emit(result.updatedNode)
            }
            _state.update { it?.copy(isRequestingCloudIp = false, result = result) }
        }
        return true
    }

    private fun addStep(step: MigrationStepResult) = _state.update { it?.copy(steps = it.steps + step) }

    private fun runsVpnThrough(node: FleetNode): Boolean =
        vpnRunsThrough(node, AppContainer.get(context).securityPreferences.loadVpnSettings(), OpsDeckVpnService.state.value)

    companion object {
        private const val TAG = "IpChangeRunner"
        private const val CLOUD_STEP = "Cloud Public IP Rotation"

        /** With routes by traffic kind any saved server may carry the request, so each of them counts. */
        internal fun vpnRunsThrough(node: FleetNode, settings: VpnSettings, runtime: VpnRuntimeSnapshot): Boolean {
            if (!HttpTransport.isProxyTunnelConnected(runtime)) return false
            val addresses = listOf(node.publicIp, node.knownPublicIp, node.cloudflareDns.record).map { it.trim().lowercase() }.filter { it.isNotEmpty() }
            return settings.profiles.any { profile ->
                (profile.id == runtime.activeProfileId || settings.usesTrafficRoutes) && (
                    profile.nodeHostname.equals(node.hostname, ignoreCase = true) ||
                        XrayConfigBuilder.parseProxyUri(profile.vlessUri)?.address?.lowercase() in addresses
                    )
            }
        }

        private fun Throwable.isNetworkFailure(): Boolean = generateSequence(this) { it.cause }.take(5).any { it is java.io.IOException }
    }
}
