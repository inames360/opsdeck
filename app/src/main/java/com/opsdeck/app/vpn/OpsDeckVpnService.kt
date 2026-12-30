package com.opsdeck.app.vpn

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import com.opsdeck.app.R
import com.opsdeck.app.model.SafeLog
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Built-in Android VpnService powered by Xray-core (`libv2ray.aar`).
 *
 * Key reliability guarantees:
 * - Extracts bundled `geoip.dat` & `geosite.dat` from APK assets into `filesDir` once before calling
 *   `Libv2ray.initCoreEnv(filesDir)` so `geosite:category-ads-all` never fails with ENOENT.
 * - Promotes to foreground synchronously in `onStartCommand(ACTION_START)` to satisfy Android 8+ 5s rule.
 * - [TunnelController] decides what every request, answer and network change leads to, and [VpnTunnelJobs] runs starts
 *   and stops one after the other, so `ParcelFileDescriptor` is never leaked.
 * - Excludes OpsDeck (`addDisallowedApplication(packageName)`) in ALL/BYPASS modes (and never adds it
 *   in ONLY_SELECTED mode) so Xray's own outbound sockets bypass `tun0` with zero routing loops.
 */
class OpsDeckVpnService : VpnService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, e -> onHelperFailed(e) })
    private val controller = TunnelController(_state, VpnEventTimeline::onState, ::carryOut)
    private val tunnelJobs: VpnTunnelJobs by lazy {
        VpnTunnelJobs(serviceScope, controller.lock, { controller.isClosed }, controller::isCurrent, ::onWorkFailed)
    }
    private val screenInteractiveFlow = MutableStateFlow(true)
    private var screenStateReceiver: BroadcastReceiver? = null
    private val network: UnderlyingNetworkWatch = UnderlyingNetworkWatch(
        connectivityManager = { getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager },
        applyNetworks = { nets -> if (connection.tun.get() != null) runCatching { setUnderlyingNetworks(nets) } },
        isOnline = { controller.isOnline },
        onEvent = controller::onNetwork
    )

    private val connection = TunnelConnection(controller, network, traffic = { trafficMonitor }, checks = { autoSwitchCoordinator })

    private val trafficMonitor: VpnTrafficMonitor by lazy {
        VpnTrafficMonitor(
            context = applicationContext,
            scope = serviceScope,
            screenInteractiveFlow = screenInteractiveFlow,
            hasScreenStateReceiver = { screenStateReceiver != null },
            isLiveSession = controller::isLive,
            updateSessionState = controller::update,
            onWatchdogRecover = { profileId ->
                controller.coreStopped(
                    session = _state.value.sessionId,
                    order = StartOrder(profileId, latestStartId, honorsSwitchRule = false, isAutomatic = true, switchReason = "Xray core watchdog auto-recovery")
                )
            },
            onWatchdogGiveUp = { sessionId -> controller.coreStopped(sessionId, order = null) }
        )
    }

    private val autoSwitchCoordinator: VpnAutoSwitchCoordinator by lazy {
        VpnAutoSwitchCoordinator(
            context = applicationContext,
            scope = serviceScope,
            wakeSignal = autoSwitchWakeSignal,
            forceCheckRequested = forceCheckRequested,
            isNetworkDropDetected = { controller.hasUnseenNetworkChange },
            clearNetworkDropDetected = controller::onNetworkChangeSeen,
            isUnderlyingNetworkAvailable = { controller.isOnline },
            isUnderlyingNetworkValidated = network::isPrimaryValidated,
            currentSwitchRule = { _state.value.switchRule },
            isLiveSession = controller::isLive,
            updateSessionState = controller::update,
            applySessionHealth = ::applySessionHealth,
            trackProbeEnter = { activeProbeCount.incrementAndGet() },
            trackProbeExit = { activeProbeCount.decrementAndGet() },
            onRequestImmediateCheck = { requestImmediateCheck() },
            onSwitchToProfile = { sessionId, targetProfileId, reason ->
                controller.changeServer(sessionId, StartOrder(
                    serverId = targetProfileId,
                    requestId = latestStartId,
                    honorsSwitchRule = false,
                    isAutomatic = true,
                    switchReason = reason,
                    previousServerId = _state.value.activeProfileId
                ))
            },
            networkEpoch = { controller.networkEpoch },
            probeUntilFirst = { servers, url -> ServerProbePlanner.untilFirst(servers, url) }
        )
    }
    /** Start-request / foreground bookkeeping (latest startId, foreground flag, success vs. terminal failure). */
    private val startRequests = VpnStartRequestTracker(
        publish = { controller.show(it) },
        syncSurfaces = ::syncStatusSurfaces,
        stopForegroundAndRemove = { stopForeground(STOP_FOREGROUND_REMOVE) },
        stopSelfResult = { stopSelfResult(it) },
        setUserWantsVpn = { VpnServiceRuntimeSupport.setUserWantsVpn(applicationContext, it) }
    )
    private val latestStartId: Int get() = startRequests.latestStartId

    private val trafficHold = VpnTrafficHold(connection.tun)

    private val tools: TunnelTools by lazy {
        TunnelTools(this, controller, connection, network, startRequests, trafficHold, { autoSwitchCoordinator }, ::retryOf, ::promoteToForeground)
    }

    /** Does what follows a failed start of [turn]. */
    private fun retryOf(turn: Long) = VpnStartRetry(
        requests = startRequests,
        userWantsVpn = { VpnServiceRuntimeSupport.userWantsVpn(applicationContext) },
        notifyStopped = { VpnNotificationFactory.postVpnStoppedNotification(applicationContext, it) },
        holdTraffic = {
            val status = if (trafficHold.hold()) "Apps wait until the VPN is back" else "Apps use the normal network until then"
            promoteWithoutConnection("Trying again soon", "Not connected. $status")
        },
        releaseTraffic = { connection.end() },
        launch = { _, block -> tunnelJobs.launch(turn) { block() } },
        decide = { _, _, _, canRetry -> controller.startFailed(turn, canRetry) }
    )

    /** Starts what [controller] decided. */
    private fun carryOut(effect: TunnelEffect) {
        when (effect) {
            is TunnelEffect.Connect -> tunnelJobs.launch(effect.turn) { TunnelStart(tools, effect.turn, effect.order).run() }
            is TunnelEffect.EndConnection -> tunnelJobs.launch(effect.turn) { stopTunnel(effect.turn, effect.order) }
            is TunnelEffect.ReportStopped -> tunnelJobs.launch(effect.turn) {
                retryOf(effect.turn).giveUp(getString(R.string.vpn_err_kept_stopping), _state.value)
            }
            TunnelEffect.ResumeChecks -> connection.resumeChecks()
            is TunnelEffect.CheckNow -> if (effect.isForced) requestImmediateCheck() else autoSwitchWakeSignal.trySend(Unit)
            // The start does this itself, see [retryOf]
            is TunnelEffect.AfterFailedStart -> Unit
        }
    }

    /** A start or a stop ended with an error that nobody expected. Without this the VPN would connect forever. */
    private fun onWorkFailed(error: Exception) {
        SafeLog.e(TAG, "A VPN start or stop ended with an error", error)
        val turn = controller.state.turn
        if (controller.send(TunnelEvent.WorkBroke(turn)) != null) retryOf(turn).giveUp(getString(R.string.vpn_err_start), _state.value)
    }

    private fun syncStatusSurfaces() {
        VpnQuickSettingsTileService.requestTileSync(applicationContext)
        VpnStatusWidgetProvider.requestWidgetUpdate(applicationContext)
    }

    override fun onCreate() {
        super.onCreate()
        current = controller
        com.opsdeck.app.model.SafeLog.init(applicationContext)
        serviceScope.launch { VpnLatencyHistoryStore.init(applicationContext) }
        val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
        screenInteractiveFlow.value = pm?.isInteractive ?: true
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                when (intent?.action) {
                    Intent.ACTION_SCREEN_OFF -> {
                        screenInteractiveFlow.value = false
                        com.opsdeck.app.work.AdBlockRefreshWorker.applyWaiting(applicationContext)
                    }
                    Intent.ACTION_SCREEN_ON -> {
                        screenInteractiveFlow.value = true
                        autoSwitchWakeSignal.trySend(Unit)
                    }
                    PowerManager.ACTION_POWER_SAVE_MODE_CHANGED -> autoSwitchWakeSignal.trySend(Unit)
                }
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
        }
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                registerReceiver(receiver, filter)
            }
            screenStateReceiver = receiver
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startRequests.onStartCommand(startId)
        VpnNotificationFactory.cancelConnectNotifications(applicationContext)
        val wantsVpn = VpnServiceRuntimeSupport.userWantsVpn(applicationContext)
        when (VpnServiceRuntimeSupport.resolveStartAction(intent?.action, intent == null, wantsVpn)) {
            ACTION_STOP -> {
                VpnServiceRuntimeSupport.setUserWantsVpn(applicationContext, false)
                // Hardening: if ACTION_STOP is ever delivered via startForegroundService() while not yet
                // foreground, briefly promote so Android never throws ForegroundServiceDidNotStartInTimeException.
                if (shouldPromoteForStop(startRequests.isForegroundActive)) {
                    promoteWithoutConnection("Disconnecting…", "Turning the VPN off")
                }
                controller.stop(StopOrder("Disconnected", startId))
                return START_NOT_STICKY
            }
            ACTION_START, SERVICE_INTERFACE -> {
                trafficMonitor.resetWatchdogCounters()
                val promoted = runCatching {
                    promoteWithoutConnection("Connecting…", "Not connected yet")
                }
                if (promoted.isFailure) {
                    // Android can refuse a background restart; never crash, show why and let the user reconnect.
                    SafeLog.w(TAG, "Foreground start refused: ${promoted.exceptionOrNull()?.message}")
                    VpnNotificationFactory.postVpnStoppedNotification(applicationContext, getString(R.string.vpn_err_android_stopped))
                    // Also closes an interface that is still open, or apps would stay offline behind it
                    controller.stop(StopOrder("VPN stopped by Android. Tap Connect to resume.", startId))
                    return START_NOT_STICKY
                }
                VpnServiceRuntimeSupport.setUserWantsVpn(applicationContext, true)
                val profileId = intent?.getStringExtra(EXTRA_PROFILE_ID)
                val honorSwitchRule = intent?.getBooleanExtra(EXTRA_HONOR_SWITCH_RULE, true) ?: true
                val attempt = VpnStartAttempt(unattended = intent?.action != ACTION_START || intent.getBooleanExtra(EXTRA_UNATTENDED, false))
                val isOtherServer = profileId != null && profileId != PROFILE_ID_ADBLOCK_ONLY
                val previousId = _state.value.takeIf { isOtherServer && controller.isLive(it.sessionId) }?.activeProfileId
                    ?.takeIf { it != profileId && it != PROFILE_ID_ADBLOCK_ONLY }
                controller.start(StartOrder(profileId, startId, honorSwitchRule, attempt = attempt, previousServerId = previousId))
                return START_STICKY
            }
            else -> {
                stopSelfResult(startId)
                return START_NOT_STICKY
            }
        }
    }

    /** One of the checks beside the connection ended with an error. That must neither end the app nor stay so. */
    private fun onHelperFailed(error: Throwable) {
        SafeLog.e(TAG, "A check of the VPN ended with an error", error)
        if (controller.isClosed) return
        VpnEventTimeline.record(VpnEventKind.WATCHDOG, detail = "A check ended with an error and starts again (${error.javaClass.simpleName})")
        serviceScope.launch {
            delay(HELPER_RESTART_MS)
            connection.resumeChecks()
        }
    }

    private fun promoteToForeground(tunnel: VpnRuntimeSnapshot) {
        VpnServiceRuntimeSupport.promoteToForeground(this, tunnel.activeProfileName, tunnel.adBlockEnabled, tunnel.carriesOnly, tunnel.runningRouteLines(this))
        startRequests.onPromotedToForeground()
    }

    private fun promoteWithoutConnection(title: String, status: String) {
        VpnServiceRuntimeSupport.promoteWithoutConnection(this, title, status)
        startRequests.onPromotedToForeground()
    }

    /** Session-guarded state write that also refreshes tile/widget when the health value changed. */
    private fun applySessionHealth(
        sessionId: Long,
        transform: (VpnRuntimeSnapshot) -> VpnRuntimeSnapshot
    ) {
        val before = _state.value.health
        if (controller.update(sessionId, transform) && _state.value.health != before) {
            syncStatusSurfaces()
        }
    }

    private fun unregisterScreenStateReceiver() {
        val r = screenStateReceiver ?: return
        screenStateReceiver = null
        runCatching { unregisterReceiver(r) }
    }

    private fun stopTunnel(turn: Long, order: StopOrder) {
        // The core may need seconds, and until then the tile and the widget say what goes on
        syncStatusSurfaces()
        connection.end()
        if (controller.send(TunnelEvent.Stopped(turn)) != null) controller.show(VpnServiceRuntimeSupport.disconnectedSnapshot(order.reason))
        // Turned on again meanwhile
        else controller.show(_state.value.copy(state = VpnConnectionState.CONNECTING))
        syncStatusSurfaces()
        startRequests.finish(order.requestId ?: latestStartId)
        // The live-metrics loop re-posts the same id with nm.notify; never leave a stale "Connected" card behind
        VpnNotificationFactory.cancelLiveMetricsNotification(applicationContext)
    }

    override fun onRevoke() {
        VpnServiceRuntimeSupport.setUserWantsVpn(applicationContext, false)
        val reason = "Disconnected (VPN permission revoked or another VPN such as Tailscale started)"
        controller.revoked(StopOrder(reason, latestStartId))
        // Now, because Android ends the service right away and the reason would be lost
        controller.show(VpnServiceRuntimeSupport.disconnectedSnapshot(reason))
        super.onRevoke()
    }

    override fun onDestroy() {
        // First, so that a start that still runs can never show CONNECTED or keep an interface or a core after this point
        synchronized(controller.lock) {
            controller.close()
            tunnelJobs.cancel()
        }
        if (current === controller) current = null
        unregisterScreenStateReceiver()
        connection.end(async = true)
        serviceScope.cancel()
        VpnNotificationFactory.cancelLiveMetricsNotification(applicationContext)
        val endState = _state.value.state // keep ERROR so UI/widget/tile can show why the start failed
        if (endState != VpnConnectionState.DISCONNECTED && endState != VpnConnectionState.ERROR) {
            controller.showEnd(VpnServiceRuntimeSupport.disconnectedSnapshot("Disconnected"))
        }
        VpnQuickSettingsTileService.requestTileSync(applicationContext)
        VpnStatusWidgetProvider.requestWidgetUpdate(applicationContext)
        super.onDestroy()
    }

    data class LocalHttpProxyEndpoint(
        val port: Int,
        val username: String = "",
        val password: String = "",
        /** Second login of the same proxy, so routing can tell SSH from the app's other requests. */
        val sshUsername: String = "",
        /** Only traffic with a route of its own uses a server now. */
        val restDirect: Boolean = false
    )

    companion object {
        /** Conflated so a wake sent while the loop is busy probing is not lost (SharedFlow without subscribers drops it). */
        private val autoSwitchWakeSignal = Channel<Unit>(Channel.CONFLATED)
        /** Set by a failed post-connect probe or failed manual Ping: the loop runs the evaluate/switch path now. */
        private val forceCheckRequested = AtomicBoolean(false)
        /** Source of [VpnRuntimeSnapshot.sessionId]; incremented per successful tunnel start. */
        internal val sessionCounter = AtomicLong(0L)
        private val activeProbeCount = java.util.concurrent.atomic.AtomicInteger(0)

        /** The controller of the service that lives now. */
        @Volatile
        private var current: TunnelController? = null

        /** True while an auto-switch, failover, or post-connect VPN probe is running. */
        val isProbeOrFailoverActive: Boolean get() = activeProbeCount.get() > 0

        /** Wakes the active auto-switch monitor immediately when VPN settings change. */
        fun notifyAutoSwitchSettingsChanged() {
            autoSwitchWakeSignal.trySend(Unit)
        }

        /** Requests an immediate health/failover check from the running auto-switch loop (ignores interval & mode). */
        fun requestImmediateCheck() {
            forceCheckRequested.set(true)
            autoSwitchWakeSignal.trySend(Unit)
        }
        private const val TAG = "OpsDeckVpnService"
        private const val HELPER_RESTART_MS = 10_000L

        internal fun shouldPromoteForStop(isForegroundActive: Boolean): Boolean = !isForegroundActive

        const val ACTION_START = "com.opsdeck.app.vpn.START"
        const val ACTION_STOP = "com.opsdeck.app.vpn.STOP"
        const val EXTRA_PROFILE_ID = "profile_id"
        const val EXTRA_HONOR_SWITCH_RULE = "honor_switch_rule"
        const val EXTRA_UNATTENDED = "unattended"
        const val PROFILE_ID_ADBLOCK_ONLY = "__adblock_only__"

        /** Already on or on the way, so nothing has to start it. */
        val isOnOrStarting: Boolean
            get() = current?.isOnTheWay == true || _state.value.state.let { it == VpnConnectionState.CONNECTING || it == VpnConnectionState.CONNECTED }

        /** The routes of the tunnel that was started last. */
        @Volatile
        internal var runningRoutes: RunningRoutes? = null

        @Volatile
        var activeLocalHttpProxy: LocalHttpProxyEndpoint = LocalHttpProxyEndpoint(10809)
            internal set

        // Without the version of the core: asking for it loads the whole library, and every start of the app comes by here
        private val _state = MutableStateFlow(VpnRuntimeSnapshot())
        val state: StateFlow<VpnRuntimeSnapshot> = _state.asStateFlow()

        private fun updateState(snapshot: VpnRuntimeSnapshot) {
            _state.value = snapshot.also { VpnEventTimeline.onState(it) }
        }

        internal fun resetStateForTests() = updateState(VpnServiceRuntimeSupport.disconnectedSnapshot("Disconnected"))

        /** [unattended]: the app asks for it by itself, so a failure is retried and then shown as a notification. */
        fun startVpn(context: Context, profileId: String? = null, honorSwitchRule: Boolean = true, unattended: Boolean = false) =
            VpnServiceRuntimeSupport.launchStartVpn(context, profileId, honorSwitchRule, unattended)

        fun stopVpn(context: Context) {
            if (!isOnOrStarting && _state.value.state == VpnConnectionState.DISCONNECTED) return
            VpnServiceRuntimeSupport.launchStopVpn(context) {
                VpnServiceRuntimeSupport.setUserWantsVpn(context, false)
                current?.stop(StopOrder("Disconnected")) ?: updateState(VpnServiceRuntimeSupport.disconnectedSnapshot("Disconnected"))
            }
        }

        fun updateMeasuredDelay(delayMs: Long, context: Context? = null, sessionId: Long? = null) {
            var applied = false
            var degradedWhileConnected = false
            _state.update { cur ->
                if (sessionId != null && cur.sessionId != sessionId) {
                    applied = false
                    degradedWhileConnected = false
                    cur
                } else {
                    val (updated, degraded) = VpnServiceRuntimeSupport.applyMeasuredDelaySnapshot(cur, delayMs)
                    applied = true
                    degradedWhileConnected = degraded
                    updated
                }
            }
            if (!applied) return
            if (degradedWhileConnected) requestImmediateCheck()
            if (context != null) {
                VpnQuickSettingsTileService.requestTileSync(context)
                VpnStatusWidgetProvider.requestWidgetUpdate(context)
            }
        }

        fun formatRate(bytesPerSec: Long): String = VpnServiceRuntimeSupport.formatRate(bytesPerSec)
        fun formatCompactRate(bytesPerSec: Long): String = VpnServiceRuntimeSupport.formatCompactRate(bytesPerSec)
        fun formatCompactBytes(bytes: Long): String = VpnServiceRuntimeSupport.formatCompactBytes(bytes)
        fun formatBytes(bytes: Long): String = VpnServiceRuntimeSupport.formatBytes(bytes)
    }
}
