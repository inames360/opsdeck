package com.opsdeck.app.vpn

import android.os.ParcelFileDescriptor
import com.opsdeck.app.model.SafeLog
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.Job

/** What the checks beside a connection need to know about it. */
internal class ConnectionInfo(
    val sessionId: Long,
    val server: VpnProfile,
    val settings: VpnSettings,
    val hasTun: Boolean,
    val isAdBlockOnly: Boolean,
    /** What is shown about it at the start. */
    val shown: VpnRuntimeSnapshot
) {
    /** The same core with another main server. */
    fun movedTo(next: VpnProfile, now: VpnSettings, snapshot: VpnRuntimeSnapshot) =
        ConnectionInfo(snapshot.sessionId, next, now, hasTun, isAdBlockOnly, snapshot)
}

/** The interface and the core of the connection, and everything that runs beside them. */
internal class TunnelConnection(
    private val controller: TunnelController,
    private val network: UnderlyingNetworkWatch,
    private val traffic: () -> VpnTrafficMonitor,
    private val checks: () -> VpnAutoSwitchCoordinator
) {
    val tun = AtomicReference<ParcelFileDescriptor?>(null)

    /** The local ports of the latest connection. */
    @Volatile
    var ports: Set<Int> = emptySet()

    @Volatile
    var info: ConnectionInfo? = null
        private set

    @Volatile
    private var metricsJob: Job? = null

    @Volatile
    private var checkJob: Job? = null

    @Volatile
    private var firstTestJob: Job? = null

    /** The core of [started] runs: watches its traffic, its network and its server. [isNewCore] false: only the server changed. */
    fun startChecks(started: ConnectionInfo, isNewCore: Boolean = true) {
        info = started
        if (isNewCore) network.start()
        startMetrics(started)
        if (started.isAdBlockOnly) return
        startCheckLoop(started)
        firstTestJob?.cancel()
        firstTestJob = checks().launchPostConnectHealthCheck(
            sessionId = started.sessionId,
            profileId = started.server.id,
            profileName = started.server.name,
            testUrl = started.settings.probeTestUrl.ifBlank { VpnServerSwitchEngine.DEFAULT_PROBE_URL },
            rule = started.settings.switchRule,
            coreGeneration = XrayCoreBridge.currentGeneration()
        )
    }

    /** Starts again what has ended although the connection stays. */
    fun resumeChecks() {
        val running = info ?: return
        if (!controller.isLive(running.sessionId)) return
        if (metricsJob?.isActive != true) startMetrics(running)
        if (!running.isAdBlockOnly && checkJob?.isActive != true) startCheckLoop(running)
    }

    private fun startMetrics(running: ConnectionInfo) {
        metricsJob?.cancel()
        metricsJob = traffic().start(
            sessionId = running.sessionId,
            profileId = running.server.id,
            profileName = running.server.name,
            lowPower = running.settings.lowPowerBatteryMode,
            updateNotification = running.settings.showLiveMetricsNotification,
            hasTunInterface = running.hasTun,
            routes = if (running.isAdBlockOnly) emptyList() else running.settings.routeTraffic()
        )
    }

    private fun startCheckLoop(running: ConnectionInfo) {
        checkJob?.cancel()
        checkJob = checks().launchAutoSwitchLoop(
            activeProfileId = running.server.id,
            sessionId = running.sessionId,
            coreGeneration = XrayCoreBridge.currentGeneration()
        )
    }

    /** Puts [next] in the place of the interface before, so there is no moment without one. */
    fun replaceTun(next: ParcelFileDescriptor) {
        val previous = tun.getAndSet(next)
        if (previous != null && previous !== next) close(previous)
    }

    /** [expected]: closes only this one, and leaves the interface of newer work alone. */
    fun closeTun(expected: ParcelFileDescriptor? = null) {
        val toClose = if (expected == null) tun.getAndSet(null) else expected.takeIf { tun.compareAndSet(it, null) }
        if (toClose != null) close(toClose)
    }

    private fun close(descriptor: ParcelFileDescriptor) {
        runCatching { descriptor.close() }.onFailure { SafeLog.w(TAG, "The interface was not closed", it) }
    }

    /** Ends the core and the checks. The interface stays: nobody reads it, so the traffic of the apps waits and does not leak. */
    fun endCore(async: Boolean = false) {
        network.stop()
        listOf(firstTestJob, checkJob, metricsJob).forEach { it?.cancel() }
        firstTestJob = null
        checkJob = null
        metricsJob = null
        if (async) XrayCoreBridge.stopAsync() else XrayCoreBridge.stop()
        OpsDeckVpnService.activeLocalHttpProxy = OpsDeckVpnService.LocalHttpProxyEndpoint(10809)
        MainServerSwitch.loaded = null
    }

    fun end(async: Boolean = false) {
        endCore(async)
        closeTun()
    }

    private companion object {
        const val TAG = "OpsDeckVpnService"
    }
}
