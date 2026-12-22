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
import com.opsdeck.app.model.SafeLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Built-in Android VpnService powered by Xray-core (`libv2ray.aar`).
 *
 * Key reliability guarantees:
 * - Extracts bundled `geoip.dat` & `geosite.dat` from APK assets into `filesDir` once before calling
 *   `Libv2ray.initCoreEnv(filesDir)` so `geosite:category-ads-all` never fails with ENOENT.
 * - Promotes to foreground synchronously in `onStartCommand(ACTION_START)` to satisfy Android 8+ 5s rule.
 * - Serializes concurrent start requests via `tunnelJob` so `ParcelFileDescriptor` is never leaked.
 * - Excludes OpsDeck (`addDisallowedApplication(packageName)`) in ALL/BYPASS modes (and never adds it
 *   in ONLY_SELECTED mode) so Xray's own outbound sockets bypass `tun0` with zero routing loops.
 */
class OpsDeckVpnService : VpnService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val tunnelMutex = Mutex()
    @Volatile
    private var tunnelJob: Job? = null
    @Volatile
    private var metricsJob: Job? = null
    @Volatile
    private var autoSwitchJob: Job? = null
    @Volatile
    private var reachabilityVerifyJob: Job? = null
    @Volatile
    private var networkDropDetected: Boolean = false
    private val tunInterfaceRef = java.util.concurrent.atomic.AtomicReference<ParcelFileDescriptor?>(null)
    @Volatile
    private var isServiceDestroyed: Boolean = false
    private val callbackLock = Any()
    private val screenInteractiveFlow = MutableStateFlow(true)
    private var screenStateReceiver: BroadcastReceiver? = null
    @Volatile
    private var networkMonitor: VpnNetworkMonitor? = null
    /** Regain and Wi-Fi/cellular handoff detection; decides when the tunnel is re-verified. */
    private val handoffTracker = VpnTransportHandoffTracker()

    /** False while no underlying (non-VPN) network exists: probes would only measure our own outage. */
    @Volatile
    private var underlyingNetworkAvailable: Boolean = true

    private val trafficMonitor: VpnTrafficMonitor by lazy {
        VpnTrafficMonitor(
            context = applicationContext,
            scope = serviceScope,
            screenInteractiveFlow = screenInteractiveFlow,
            hasScreenStateReceiver = { screenStateReceiver != null },
            isLiveSession = ::isLiveSession,
            updateSessionState = ::updateSessionState,
            onWatchdogRecover = { profileId ->
                val restartStartId = latestStartId
                val watchdogSession = _state.value.sessionId
                launchTunnelJob {
                    if (!isLiveSession(watchdogSession)) return@launchTunnelJob
                    startTunnel(
                        requestedProfileId = profileId,
                        startId = restartStartId,
                        honorSwitchRule = false,
                        switchReason = "Xray core watchdog auto-recovery"
                    )
                }
            }
        )
    }

    private val autoSwitchCoordinator: VpnAutoSwitchCoordinator by lazy {
        VpnAutoSwitchCoordinator(
            context = applicationContext,
            scope = serviceScope,
            wakeSignal = autoSwitchWakeSignal,
            forceCheckRequested = forceCheckRequested,
            isNetworkDropDetected = { networkDropDetected },
            clearNetworkDropDetected = { networkDropDetected = false },
            isUnderlyingNetworkAvailable = { underlyingNetworkAvailable },
            currentSwitchRule = { _state.value.switchRule },
            isLiveSession = ::isLiveSession,
            updateSessionState = ::updateSessionState,
            applySessionHealth = ::applySessionHealth,
            trackProbeEnter = { activeProbeCount.incrementAndGet() },
            trackProbeExit = { activeProbeCount.decrementAndGet() },
            onRequestImmediateCheck = { requestImmediateCheck() },
            onSwitchToProfile = { sessionId, targetProfileId, reason ->
                val restartStartId = latestStartId
                launchTunnelJob {
                    if (!isLiveSession(sessionId)) return@launchTunnelJob
                    startTunnel(
                        requestedProfileId = targetProfileId,
                        startId = restartStartId,
                        honorSwitchRule = false,
                        switchReason = reason
                    )
                }
            },
            onManualLockUnreachable = { sessionId, startId, profileName, checkedAt ->
                tunnelMutex.withLock {
                    if (!isLiveSession(sessionId)) return@withLock
                    val snap = _state.value
                    stopCoreAndTunOnly()
                    VpnEventTimeline.record(VpnEventKind.ERROR, profileName, "Manual Lock: server unreachable after connect")
                    startRequests.coreStartFailed(
                        startId,
                        snap.copy(
                            state = VpnConnectionState.ERROR,
                            lastDelayMs = VpnServerSwitchEngine.DELAY_UNREACHABLE,
                            lastAutoCheckMs = checkedAt,
                            proxyRxBytesPerSec = 0L,
                            proxyTxBytesPerSec = 0L,
                            directRxBytesPerSec = 0L,
                            directTxBytesPerSec = 0L,
                            health = VpnHealth.DEGRADED,
                            statusMessage = "Manual Lock: $profileName unreachable — switch server or tap to retry"
                        )
                    )
                    VpnNotificationFactory.cancelLiveMetricsNotification(applicationContext)
                }
            }
        )
    }
    /** Start-request / foreground bookkeeping (latest startId, foreground flag, success vs. terminal failure). */
    private val startRequests = VpnStartRequestTracker(
        publish = ::publishState,
        syncSurfaces = ::syncStatusSurfaces,
        stopForegroundAndRemove = { stopForeground(STOP_FOREGROUND_REMOVE) },
        stopSelfResult = { stopSelfResult(it) },
        setUserWantsVpn = { VpnServiceRuntimeSupport.setUserWantsVpn(applicationContext, it) }
    )
    private val latestStartId: Int get() = startRequests.latestStartId

    /** Publishes a full snapshot unless the service is already destroyed (onDestroy writes DISCONNECTED itself). */
    private fun publishState(snapshot: VpnRuntimeSnapshot) {
        synchronized(callbackLock) {
            if (isServiceDestroyed) return
            pendingStart.set(false)
            updateState(snapshot)
        }
    }

    /**
     * Atomic read-modify-write restricted to the still-live CONNECTED session [sessionId].
     * Returns false (and writes nothing) if the service was destroyed or the session ended/changed.
     */
    private fun updateSessionState(
        sessionId: Long,
        transform: (VpnRuntimeSnapshot) -> VpnRuntimeSnapshot
    ): Boolean {
        synchronized(callbackLock) {
            if (isServiceDestroyed) return false
            var applied = false
            _state.update { cur ->
                if (VpnHealthPolicy.isSameLiveSession(cur, sessionId)) {
                    applied = true
                    transform(cur)
                } else {
                    applied = false
                    cur
                }
            }
            return applied
        }
    }

    private fun isLiveSession(sessionId: Long): Boolean =
        !isServiceDestroyed && VpnHealthPolicy.isSameLiveSession(_state.value, sessionId)

    /** Stops the service only if [startId] is still the most recent start request (never kills a newer START). */
    private fun finishStartRequest(startId: Int) = startRequests.finish(startId)

    /** Publishes a terminal start failure and releases this start request. */
    private fun failStart(startId: Int, snapshot: VpnRuntimeSnapshot) = startRequests.fail(startId, snapshot)

    private fun syncStatusSurfaces() {
        VpnQuickSettingsTileService.requestTileSync(applicationContext)
        VpnStatusWidgetProvider.requestWidgetUpdate(applicationContext)
    }

    private fun launchTunnelJob(block: suspend CoroutineScope.() -> Unit) {
        synchronized(callbackLock) {
            if (isServiceDestroyed) return
            val previousJob = tunnelJob
            tunnelJob = serviceScope.launch {
                previousJob?.cancel()
                previousJob?.join()
                if (!isActive || isServiceDestroyed) return@launch
                block()
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        com.opsdeck.app.model.SafeLog.init(applicationContext)
        VpnLatencyHistoryStore.init(applicationContext)
        val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
        screenInteractiveFlow.value = pm?.isInteractive ?: true
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                when (intent?.action) {
                    Intent.ACTION_SCREEN_OFF -> screenInteractiveFlow.value = false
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
        val wantsVpn = VpnServiceRuntimeSupport.userWantsVpn(applicationContext)
        when (VpnServiceRuntimeSupport.resolveStartAction(intent?.action, intent == null, wantsVpn)) {
            ACTION_STOP -> {
                VpnServiceRuntimeSupport.setUserWantsVpn(applicationContext, false)
                // Hardening: if ACTION_STOP is ever delivered via startForegroundService() while not yet
                // foreground, briefly promote so Android never throws ForegroundServiceDidNotStartInTimeException.
                if (shouldPromoteForStop(startRequests.isForegroundActive)) {
                    promoteToForeground("Disconnecting…", VpnRoutingMode.GLOBAL_NO_ROUTING, adBlockOn = false, lowPower = true)
                }
                launchTunnelJob {
                    tunnelMutex.withLock {
                        stopTunnel("Disconnected", startId)
                    }
                }
                return START_NOT_STICKY
            }
            ACTION_START, SERVICE_INTERFACE -> {
                trafficMonitor.resetWatchdogCounters()
                val promoted = runCatching {
                    promoteToForeground("Connecting…", VpnRoutingMode.GLOBAL_NO_ROUTING, adBlockOn = false, lowPower = true)
                }
                if (promoted.isFailure) {
                    // Android can refuse a background restart; never crash, show why and let the user reconnect.
                    SafeLog.w(TAG, "Foreground start refused: ${promoted.exceptionOrNull()?.message}")
                    publishState(VpnServiceRuntimeSupport.disconnectedSnapshot("VPN stopped by Android. Tap Connect to resume."))
                    syncStatusSurfaces()
                    stopSelfResult(startId)
                    return START_NOT_STICKY
                }
                VpnServiceRuntimeSupport.setUserWantsVpn(applicationContext, true)
                pendingStart.set(true)
                val profileId = intent?.getStringExtra(EXTRA_PROFILE_ID)
                val honorSwitchRule = intent?.getBooleanExtra(EXTRA_HONOR_SWITCH_RULE, true) ?: true
                launchTunnelJob {
                    startTunnel(profileId, startId = startId, honorSwitchRule = honorSwitchRule)
                }
                return START_STICKY
            }
            else -> {
                stopSelfResult(startId)
                return START_NOT_STICKY
            }
        }
    }

    /**
     * Copies bundled `geoip.dat` and `geosite.dat` from `libv2ray.aar` APK assets into `filesDir` once
     * so Xray-core always finds them at `xray.location.asset` without relying on `mobasset`.
     */
    private fun ensureGeoAssetsExtracted() {
        VpnServiceRuntimeSupport.ensureGeoAssetsExtracted(applicationContext, filesDir)
    }

    private suspend fun startTunnel(
        requestedProfileId: String?,
        startId: Int,
        honorSwitchRule: Boolean = true,
        switchReason: String = ""
    ) = tunnelMutex.withLock {
        val prefs = com.opsdeck.app.model.AppContainer.get(applicationContext).securityPreferences
        var settings = prefs.loadVpnSettings()
        ensureGeoAssetsExtracted()
        XrayCoreBridge.initCoreEnv(filesDir.absolutePath)

        // A start with no explicit profile (Always-on VPN / system restart via SERVICE_INTERFACE) keeps the saved mode.
        val isAdBlockOnly = TunnelRouter.isAdBlockOnlyStart(requestedProfileId, settings.adBlockOnlyMode)
        if (!isAdBlockOnly && settings.adBlockOnlyMode) {
            // Only an explicit profile start gets here: the user chose a VPN server, which leaves Block Ad Only.
            settings = prefs.updateVpnSettings { it.copy(adBlockOnlyMode = false) }
        }
        val resolution = VpnServiceRuntimeSupport.resolveInitialProfile(
            settings = settings,
            requestedProfileId = requestedProfileId,
            isAdBlockOnly = isAdBlockOnly,
            honorSwitchRule = honorSwitchRule,
            switchReason = switchReason
        )
        resolution.persistActiveProfileId?.let { nextId ->
            settings = prefs.updateVpnSettings { it.copy(activeProfileId = nextId) }
        }
        val profile = resolution.profile
        val resolvedReason = resolution.switchReason
        val initialMeasuredDelay = resolution.initialMeasuredDelay
        if (profile == null) {
            failStart(startId, VpnRuntimeSnapshot(
                state = VpnConnectionState.ERROR,
                statusMessage = "No VPN profile selected. Import a vless:// link or fetch one from a server.",
                coreVersion = XrayCoreBridge.coreVersion()
            ))
            return@withLock
        }

        // One plan per connection: VPN engine, AdBlock engine, packet routing and app scope are decided here only.
        val plan = TunnelRouter.plan(settings, profile, isAdBlockOnly)
        val routingMode = plan.routing.routingMode
        val adBlockOn = plan.adBlockOn

        val hasGeositeDat = File(filesDir, "geosite.dat").let { it.exists() && it.length() > 0L }
        val hasGeoipDat = File(filesDir, "geoip.dat").let { it.exists() && it.length() > 0L }

        var abInputs: VpnServiceRuntimeSupport.AdBlockRuntimeInputs? =
            VpnServiceRuntimeSupport.resolveAdBlockRuntimeInputs(applicationContext, settings, adBlockOn)
        val labels = VpnCoreLaunchSupport.SessionLabels(
            profileName = profile.name,
            profileId = profile.id,
            routingMode = routingMode,
            adBlockOn = adBlockOn,
            adBlockDomainCount = abInputs?.totalDomainCount ?: 0,
            lowPower = settings.lowPowerBatteryMode,
            perAppSummary = plan.scopeSummary
        )
        publishState(VpnCoreLaunchSupport.connectingSnapshot(labels))

        val isProxyOnly = plan.routing.isProxyOnly
        if (!isAdBlockOnly && (profile.vlessUri.isBlank() || XrayConfigBuilder.parseProxyUri(profile.vlessUri) == null)) {
            failStart(startId, VpnCoreLaunchSupport.profileErrorSnapshot(
                profile,
                if (profile.vlessUri.isBlank()) "${profile.name} needs a vless:// link — open VPN Config and tap Sync SSH or Edit." else "Invalid VLESS/proxy config URI"
            ))
            return@withLock
        }

        if (!XrayCoreBridge.isCoreAvailable()) {
            failStart(startId, VpnCoreLaunchSupport.errorSnapshot(labels, "Xray-core library unavailable (${XrayCoreBridge.coreVersion()})"))
            return@withLock
        }

        try {
            val prevNets = networkMonitor?.snapshotNetworks()
            // Make-before-break: keep the old TUN up (no reader -> packets drop, never leak) until the new one is established.
            stopCoreKeepTun()
            val endpoints = VpnServiceRuntimeSupport.allocateSessionProxyEndpoints(settings.allowLanProxy, isAdBlockOnly, isProxyOnly)
            val lanPorts = endpoints.lanPorts
            val localProxy = endpoints.localHttp
            activeLocalHttpProxy = localProxy

            val resolvedAb = abInputs ?: VpnServiceRuntimeSupport.AdBlockRuntimeInputs(emptyList(), false, false, 0)
            val configJson = VpnCoreLaunchSupport.buildCoreConfigJson(
                isAdBlockOnly = isAdBlockOnly,
                isProxyOnly = isProxyOnly,
                profile = profile,
                settings = settings,
                routingMode = routingMode,
                adBlockOn = adBlockOn,
                hasGeositeDat = hasGeositeDat,
                adBlock = resolvedAb,
                localProxy = localProxy,
                hasGeoipDat = hasGeoipDat,
                lanPorts = lanPorts,
                localSocksPort = endpoints.localSocksPort
            )
            // Release cached filter-list references before Go allocates its domain matcher.
            abInputs = null

            var establishedPfd: ParcelFileDescriptor? = null
            val tunFdValue = if (isProxyOnly) {
                closeTunInterface()
                0
            } else {
                val builder = Builder()
                VpnTunBuilder.configureTunBuilder(
                    builder = builder,
                    packageName = packageName,
                    profileName = profile.name,
                    settings = settings,
                    adBlockOn = adBlockOn,
                    effectiveRoutingMode = routingMode,
                    appScope = plan.apps
                )

                val pfd = builder.establish() ?: run {
                    VpnNotificationFactory.postConsentRequiredNotification(applicationContext)
                    throw IllegalStateException("VPN consent required — tap notification, tile, or widget to grant VPN permission")
                }
                establishedPfd = pfd
                val previousPfd = tunInterfaceRef.getAndSet(pfd)
                if (previousPfd != null && previousPfd !== pfd) {
                    runCatching { previousPfd.close() }
                }
                if (isServiceDestroyed || !currentCoroutineContext().isActive) {
                    closeTunInterface(expected = pfd)
                    return@withLock
                }
                if (prevNets != null) runCatching { setUnderlyingNetworks(prevNets) }
                pfd.fd
            }

            promoteToForeground(profile.name, routingMode, adBlockOn, settings.lowPowerBatteryMode)

            XrayCoreBridge.initCoreEnv(filesDir.absolutePath)
            val result = XrayCoreBridge.startWithTimeout(
                configJson = configJson,
                tunFd = tunFdValue,
                timeoutMs = CORE_START_TIMEOUT_MS,
                onTimedOut = {
                    // Close only the PFD created by this start attempt so a newer reconnect's TUN is never closed.
                    closeTunInterface(expected = establishedPfd)
                },
                onStatus = { _, msg ->
                    if (msg.isNotBlank()) {
                        SafeLog.i(TAG, "Xray status: $msg")
                    }
                }
            )

            if (isServiceDestroyed || !currentCoroutineContext().isActive) {
                // Destroyed/cancelled while the core was starting: never write CONNECTED for a dead service
                stopCoreAndTunOnly()
                return@withLock
            }

            if (result.isSuccess) {
                val sessionId = sessionCounter.incrementAndGet()
                // Success keeps the started foreground service alive (Proxy Only has no TUN bind to keep it up)
                startRequests.connected(VpnCoreLaunchSupport.connectedSnapshot(
                    labels = labels.copy(lanSocksPort = lanPorts.socksPort, lanHttpPort = lanPorts.httpPort),
                    statusMessage = VpnCoreLaunchSupport.connectedStatusMessage(
                        isAdBlockOnly, isProxyOnly, routingMode, adBlockOn, settings.lowPowerBatteryMode,
                        lanPorts.httpPort, endpoints.localSocksPort, localProxy.port
                    ),
                    nowMs = System.currentTimeMillis(),
                    initialMeasuredDelay = initialMeasuredDelay,
                    switchRule = settings.switchRule,
                    switchReason = resolvedReason,
                    isAdBlockOnly = isAdBlockOnly,
                    sessionId = sessionId
                ))
                VpnEventTimeline.record(
                    kind = if (resolvedReason.isNotBlank()) VpnEventKind.FAILOVER else VpnEventKind.CONNECTED,
                    profileName = profile.name,
                    detail = resolvedReason.ifBlank { routingMode.label }
                )
                registerUnderlyingNetworkCallback()
                startLiveMetricsLoop(
                    sessionId = sessionId,
                    profileId = profile.id,
                    profileName = profile.name,
                    routingMode = routingMode,
                    adBlockOn = adBlockOn,
                    perAppSummary = labels.perAppSummary,
                    lowPower = settings.lowPowerBatteryMode,
                    updateNotification = settings.showLiveMetricsNotification,
                    hasTunInterface = !isProxyOnly
                )
                if (!isAdBlockOnly) {
                    val coreGen = XrayCoreBridge.currentGeneration()
                    startAutoSwitchLoop(activeProfileId = profile.id, sessionId = sessionId, coreGeneration = coreGen)
                    val verifyUrl = settings.probeTestUrl.ifBlank { VpnServerSwitchEngine.DEFAULT_PROBE_URL }
                    startPostConnectHealthCheck(
                        sessionId = sessionId,
                        startId = startId,
                        profileId = profile.id,
                        profileName = profile.name,
                        testUrl = verifyUrl,
                        rule = settings.switchRule,
                        coreGeneration = coreGen
                    )
                }
            } else {
                com.opsdeck.app.model.SafeLog.e(TAG, "Xray start failed (${profile.name})", result.exceptionOrNull())
                VpnEventTimeline.record(
                    kind = VpnEventKind.ERROR,
                    profileName = profile.name,
                    detail = result.exceptionOrNull()?.localizedMessage ?: "Xray start failed"
                )
                stopCoreAndTunOnly()
                // Terminal: release the start request (no "Connected" FGS left behind) and stop the sticky retry loop
                startRequests.coreStartFailed(startId, VpnCoreLaunchSupport.errorSnapshot(
                    labels, "Xray start failed: ${result.exceptionOrNull()?.localizedMessage ?: "Unknown error"}"
                ))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            SafeLog.e(TAG, "Failed to establish VPN tunnel (${profile.name})", e)
            stopCoreAndTunOnly()
            failStart(startId, VpnCoreLaunchSupport.profileErrorSnapshot(profile, e.localizedMessage ?: "VPN tunnel error"))
        }
    }

    private fun promoteToForeground(profileName: String, routingMode: VpnRoutingMode, adBlockOn: Boolean, lowPower: Boolean) {
        VpnServiceRuntimeSupport.promoteToForeground(this, profileName, routingMode, adBlockOn, lowPower)
        startRequests.onPromotedToForeground()
    }

    private fun startLiveMetricsLoop(
        sessionId: Long,
        profileId: String,
        profileName: String,
        routingMode: VpnRoutingMode,
        adBlockOn: Boolean,
        perAppSummary: String,
        lowPower: Boolean,
        updateNotification: Boolean = true,
        hasTunInterface: Boolean = true
    ) {
        metricsJob?.cancel()
        metricsJob = trafficMonitor.start(
            sessionId = sessionId,
            profileId = profileId,
            profileName = profileName,
            routingMode = routingMode,
            adBlockOn = adBlockOn,
            perAppSummary = perAppSummary,
            lowPower = lowPower,
            updateNotification = updateNotification,
            hasTunInterface = hasTunInterface
        )
    }

    private fun registerUnderlyingNetworkCallback() {
        unregisterUnderlyingNetworkCallback()
        if (isServiceDestroyed) return
        handoffTracker.reset()
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        underlyingNetworkAvailable = runCatching { cm.activeNetwork != null }.getOrDefault(true)
        val monitor = VpnNetworkMonitor(
            connectivityManager = cm,
            onOrderChanged = { nets ->
                if (tunInterfaceRef.get() != null) {
                    runCatching { setUnderlyingNetworks(nets) }
                }
                val hasNetworks = !nets.isNullOrEmpty()
                if (hasNetworks) underlyingNetworkAvailable = true
                if (handoffTracker.onOrderChanged(nets?.firstOrNull()?.networkHandle, hasNetworks)) {
                    // Transport regained or handed off (e.g. Wi-Fi <-> 5G): verify tunnel immediately
                    networkDropDetected = true
                    autoSwitchWakeSignal.trySend(Unit)
                }
            },
            onNetworkLost = {
                underlyingNetworkAvailable = false
                networkDropDetected = true
                handoffTracker.onAllNetworksLost()
                autoSwitchWakeSignal.trySend(Unit)
                VpnEventTimeline.record(
                    kind = VpnEventKind.NETWORK_DROP,
                    profileName = _state.value.activeProfileName,
                    detail = "Underlying transport lost"
                )
            }
        )
        networkMonitor = monitor
        monitor.start()
    }

    private fun unregisterUnderlyingNetworkCallback() {
        networkMonitor?.stop()
        networkMonitor = null
    }

    private fun startAutoSwitchLoop(activeProfileId: String, sessionId: Long, coreGeneration: Long) {
        autoSwitchJob?.cancel()
        autoSwitchJob = autoSwitchCoordinator.launchAutoSwitchLoop(
            activeProfileId = activeProfileId,
            sessionId = sessionId,
            coreGeneration = coreGeneration
        )
    }

    /** Session-guarded state write that also refreshes tile/widget when the health value changed. */
    private fun applySessionHealth(
        sessionId: Long,
        transform: (VpnRuntimeSnapshot) -> VpnRuntimeSnapshot
    ) {
        val before = _state.value.health
        if (updateSessionState(sessionId, transform) && _state.value.health != before) {
            syncStatusSurfaces()
        }
    }

    private fun startPostConnectHealthCheck(
        sessionId: Long,
        startId: Int,
        profileId: String,
        profileName: String,
        testUrl: String,
        rule: VpnServerSwitchRule,
        coreGeneration: Long
    ) {
        reachabilityVerifyJob?.cancel()
        reachabilityVerifyJob = autoSwitchCoordinator.launchPostConnectHealthCheck(
            sessionId = sessionId,
            startId = startId,
            profileId = profileId,
            profileName = profileName,
            testUrl = testUrl,
            rule = rule,
            coreGeneration = coreGeneration
        )
    }

    private fun closeTunInterface(expected: ParcelFileDescriptor? = null) {
        val toClose = if (expected != null) {
            if (tunInterfaceRef.compareAndSet(expected, null)) expected else null
        } else {
            tunInterfaceRef.getAndSet(null)
        }
        if (toClose != null) {
            runCatching { toClose.close() }
                .onFailure { com.opsdeck.app.model.SafeLog.w(TAG, "closeTunInterface", it) }
        }
    }

    private fun unregisterScreenStateReceiver() {
        val r = screenStateReceiver ?: return
        screenStateReceiver = null
        runCatching { unregisterReceiver(r) }
    }

    private fun stopCoreAndTunOnly(asyncCoreStop: Boolean = false) {
        stopCoreKeepTun(asyncCoreStop)
        closeTunInterface()
    }

    private fun stopCoreKeepTun(asyncCoreStop: Boolean = false) {
        unregisterUnderlyingNetworkCallback()
        reachabilityVerifyJob?.cancel()
        reachabilityVerifyJob = null
        autoSwitchJob?.cancel()
        autoSwitchJob = null
        metricsJob?.cancel()
        metricsJob = null
        if (asyncCoreStop) XrayCoreBridge.stopAsync() else XrayCoreBridge.stop()
        activeLocalHttpProxy = LocalHttpProxyEndpoint(10809)
    }

    private fun stopTunnel(reason: String, startId: Int) {
        stopCoreAndTunOnly()
        publishState(VpnServiceRuntimeSupport.disconnectedSnapshot(reason))
        syncStatusSurfaces()
        finishStartRequest(startId)
        // The live-metrics loop re-posts the same id with nm.notify; never leave a stale "Connected" card behind
        VpnNotificationFactory.cancelLiveMetricsNotification(applicationContext)
    }

    override fun onRevoke() {
        VpnServiceRuntimeSupport.setUserWantsVpn(applicationContext, false)
        val revokeStartId = latestStartId
        launchTunnelJob {
            tunnelMutex.withLock {
                stopTunnel("Disconnected (VPN permission revoked or another VPN such as Tailscale started)", revokeStartId)
            }
        }
        super.onRevoke()
    }

    override fun onDestroy() {
        // Flag first (under the same lock publishState/updateSessionState use) so an in-flight
        // startTunnel can never write CONNECTED or keep a TUN/core alive after this point.
        synchronized(callbackLock) {
            isServiceDestroyed = true
            tunnelJob?.cancel()
            tunnelJob = null
        }
        unregisterScreenStateReceiver()
        stopCoreAndTunOnly(asyncCoreStop = true)
        serviceScope.cancel()
        VpnNotificationFactory.cancelLiveMetricsNotification(applicationContext)
        val endState = _state.value.state // keep ERROR so UI/widget/tile can show why the start failed
        if (endState != VpnConnectionState.DISCONNECTED && endState != VpnConnectionState.ERROR) {
            updateState(
                VpnRuntimeSnapshot(
                    state = VpnConnectionState.DISCONNECTED,
                    statusMessage = "Disconnected",
                    coreVersion = XrayCoreBridge.coreVersion()
                )
            )
        }
        VpnQuickSettingsTileService.requestTileSync(applicationContext)
        VpnStatusWidgetProvider.requestWidgetUpdate(applicationContext)
        super.onDestroy()
    }

    data class LocalHttpProxyEndpoint(
        val port: Int,
        val username: String = "",
        val password: String = ""
    )

    companion object {
        /** Conflated so a wake sent while the loop is busy probing is not lost (SharedFlow without subscribers drops it). */
        private val autoSwitchWakeSignal = Channel<Unit>(Channel.CONFLATED)
        /** Set by a failed post-connect probe or failed manual Ping: the loop runs the evaluate/switch path now. */
        private val forceCheckRequested = AtomicBoolean(false)
        /** Source of [VpnRuntimeSnapshot.sessionId]; incremented per successful tunnel start. */
        private val sessionCounter = AtomicLong(0L)
        private val activeProbeCount = java.util.concurrent.atomic.AtomicInteger(0)
        /** True from a start request until its first published state, so a quick Disconnect is never dropped. */
        private val pendingStart = AtomicBoolean(false)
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
        private const val CORE_START_TIMEOUT_MS = 25_000L

        internal fun shouldPromoteForStop(isForegroundActive: Boolean): Boolean = !isForegroundActive

        const val ACTION_START = "com.opsdeck.app.vpn.START"
        const val ACTION_STOP = "com.opsdeck.app.vpn.STOP"
        const val EXTRA_PROFILE_ID = "profile_id"
        const val EXTRA_HONOR_SWITCH_RULE = "honor_switch_rule"
        const val PROFILE_ID_ADBLOCK_ONLY = "__adblock_only__"

        @Volatile
        var activeLocalHttpProxy: LocalHttpProxyEndpoint = LocalHttpProxyEndpoint(10809)
            internal set

        private val _state = MutableStateFlow(
            VpnRuntimeSnapshot(coreVersion = XrayCoreBridge.coreVersion())
        )
        val state: StateFlow<VpnRuntimeSnapshot> = _state.asStateFlow()

        private fun updateState(snapshot: VpnRuntimeSnapshot) {
            _state.value = snapshot
        }

        internal fun resetStateForTests() = updateState(VpnServiceRuntimeSupport.disconnectedSnapshot("Disconnected"))

        fun startVpn(context: Context, profileId: String? = null, honorSwitchRule: Boolean = true) =
            VpnServiceRuntimeSupport.launchStartVpn(context, profileId, honorSwitchRule)

        fun stopVpn(context: Context) {
            if (_state.value.state == VpnConnectionState.DISCONNECTED && !pendingStart.get()) return
            VpnServiceRuntimeSupport.launchStopVpn(context) {
                updateState(VpnServiceRuntimeSupport.disconnectedSnapshot("Disconnected"))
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
