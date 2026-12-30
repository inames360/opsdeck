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
 * - Serializes concurrent start requests via [VpnTunnelJobs] so `ParcelFileDescriptor` is never leaked.
 * - Excludes OpsDeck (`addDisallowedApplication(packageName)`) in ALL/BYPASS modes (and never adds it
 *   in ONLY_SELECTED mode) so Xray's own outbound sockets bypass `tun0` with zero routing loops.
 */
class OpsDeckVpnService : VpnService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val tunnelMutex = Mutex()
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
    private val tunnelJobs: VpnTunnelJobs by lazy { VpnTunnelJobs(serviceScope, callbackLock, { isServiceDestroyed }, ::isLiveSession) }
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
                tunnelJobs.launchAutomaticRestart(watchdogSession) {
                    startTunnel(
                        requestedProfileId = profileId,
                        startId = restartStartId,
                        honorSwitchRule = false,
                        isAutomatic = true,
                        switchReason = "Xray core watchdog auto-recovery"
                    )
                }
            },
            onWatchdogGiveUp = { sessionId ->
                tunnelJobs.launchAutomaticRestart(sessionId) { tunnelMutex.withLock { startRetry.giveUp("The VPN engine kept stopping.", _state.value) } }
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
            isUnderlyingNetworkValidated = { networkMonitor?.isPrimaryValidated() ?: true },
            currentSwitchRule = { _state.value.switchRule },
            isLiveSession = ::isLiveSession,
            updateSessionState = ::updateSessionState,
            applySessionHealth = ::applySessionHealth,
            trackProbeEnter = { activeProbeCount.incrementAndGet() },
            trackProbeExit = { activeProbeCount.decrementAndGet() },
            onRequestImmediateCheck = { requestImmediateCheck() },
            onSwitchToProfile = { sessionId, targetProfileId, reason ->
                val restartStartId = latestStartId
                val previousId = _state.value.activeProfileId
                tunnelJobs.launchAutomaticRestart(sessionId) {
                    startTunnel(
                        requestedProfileId = targetProfileId,
                        startId = restartStartId,
                        honorSwitchRule = false,
                        isAutomatic = true,
                        switchReason = reason,
                        previousProfileId = previousId
                    )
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

    private val trafficHold = VpnTrafficHold(tunInterfaceRef)
    private val startRetry = VpnStartRetry(
        requests = startRequests,
        userWantsVpn = { VpnServiceRuntimeSupport.userWantsVpn(applicationContext) },
        notifyStopped = { VpnNotificationFactory.postVpnStoppedNotification(applicationContext, it) },
        holdTraffic = {
            val status = if (trafficHold.hold()) "Apps wait until the VPN is back" else "Apps use the normal network until then"
            promoteWithoutConnection("Trying again soon", "Not connected. $status")
        },
        releaseTraffic = { stopCoreAndTunOnly() },
        launch = { startId, block -> tunnelJobs.launch({ startId == startRequests.latestStartId }) { block() } }
    )

    private fun syncStatusSurfaces() {
        VpnQuickSettingsTileService.requestTileSync(applicationContext)
        VpnStatusWidgetProvider.requestWidgetUpdate(applicationContext)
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
                tunnelJobs.launch {
                    tunnelMutex.withLock {
                        stopTunnel("Disconnected", startId)
                    }
                }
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
                    VpnNotificationFactory.postVpnStoppedNotification(applicationContext, "Android stopped it.")
                    // Also closes an interface that is still open, or apps would stay offline behind it
                    tunnelJobs.launch { tunnelMutex.withLock { stopTunnel("VPN stopped by Android. Tap Connect to resume.", startId) } }
                    return START_NOT_STICKY
                }
                VpnServiceRuntimeSupport.setUserWantsVpn(applicationContext, true)
                pendingStart.set(true)
                val profileId = intent?.getStringExtra(EXTRA_PROFILE_ID)
                val honorSwitchRule = intent?.getBooleanExtra(EXTRA_HONOR_SWITCH_RULE, true) ?: true
                val attempt = VpnStartAttempt(unattended = intent?.action != ACTION_START || intent.getBooleanExtra(EXTRA_UNATTENDED, false))
                tunnelJobs.launch { startTunnel(profileId, startId = startId, honorSwitchRule = honorSwitchRule, attempt = attempt) }
                return START_STICKY
            }
            else -> {
                stopSelfResult(startId)
                return START_NOT_STICKY
            }
        }
    }

    private suspend fun startTunnel(
        requestedProfileId: String?,
        startId: Int,
        honorSwitchRule: Boolean = true,
        isAutomatic: Boolean = false,
        switchReason: String = "",
        attempt: VpnStartAttempt = VpnStartAttempt(unattended = isAutomatic),
        previousProfileId: String? = null
    ): Unit = tunnelMutex.withLock {
        suspend fun endStart(snapshot: VpnRuntimeSnapshot, canRetry: Boolean = true, coreFailed: Boolean = false) =
            startRetry.onFailed(startId, snapshot, attempt, canRetry, coreFailed) { next ->
                // An automatic switch that failed goes back to the server that ran before, and waits before it switches again
                if (previousProfileId != null) autoSwitchCoordinator.lastAutoSwitchAtMs = System.currentTimeMillis()
                startTunnel(previousProfileId ?: requestedProfileId, startId, honorSwitchRule, isAutomatic, if (previousProfileId != null) "" else switchReason, next)
            }

        val prefs = com.opsdeck.app.model.AppContainer.get(applicationContext).securityPreferences
        var settings = prefs.loadVpnSettings()
        VpnServiceRuntimeSupport.ensureGeoAssetsExtracted(applicationContext, filesDir)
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
            switchReason = switchReason,
            experience = ServerMemory.experience(applicationContext)
        )
        resolution.persistActiveProfileId?.let { nextId ->
            settings = prefs.updateVpnSettings { it.copy(activeProfileId = nextId) }
        }
        val profile = resolution.profile
        val resolvedReason = resolution.switchReason
        val initialMeasuredDelay = resolution.initialMeasuredDelay
        if (profile == null) {
            endStart(VpnRuntimeSnapshot(
                state = VpnConnectionState.ERROR,
                statusMessage = "No VPN profile selected. Import a vless:// link or fetch one from a server.",
                coreVersion = XrayCoreBridge.coreVersion()
            ))
            return@withLock
        }

        // Checked before anything of the running connection changes
        val refusal = when {
            !isAdBlockOnly && profile.vlessUri.isBlank() -> "${profile.name} needs a vless:// link — open VPN > Server to sync or edit it."
            !isAdBlockOnly && XrayConfigBuilder.parseProxyUri(profile.vlessUri) == null -> "Invalid VLESS/proxy config URI"
            !isAdBlockOnly -> VpnServerSwitchEngine.unsupportedReason(profile)
            else -> null
        } ?: if (XrayCoreBridge.isCoreAvailable()) null else "Xray-core library unavailable (${XrayCoreBridge.coreVersion()})"
        if (refusal != null) {
            if (!keepRunningConnection(profile, refusal)) {
                endStart(VpnCoreLaunchSupport.profileErrorSnapshot(profile, refusal), canRetry = false)
            }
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

        // "Block connections without VPN" cuts off every app outside a tunnel, so the local proxy alone would leave the phone offline
        val isLockedDown = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && isLockdownEnabled
        val isProxyOnly = plan.routing.isProxyOnly && !isLockedDown
        val openTun = {
            val builder = Builder()
            VpnTunBuilder.configureTunBuilder(builder, packageName, profile.name, settings, adBlockOn, routingMode, plan.apps)
            builder.establish()
        }
        trafficHold.open = openTun.takeUnless { isProxyOnly || isAdBlockOnly }
        try {
            val prevNets = networkMonitor?.snapshotNetworks()
            // Make-before-break: keep the old TUN up (no reader -> packets drop, never leak) until the new one is established.
            stopCoreKeepTun()
            val endpoints = VpnServiceRuntimeSupport.allocateSessionProxyEndpoints(settings.allowLanProxy, isAdBlockOnly, isProxyOnly)
            val lanPorts = endpoints.lanPorts
            val localProxy = endpoints.localHttp.copy(restDirect = !isAdBlockOnly && settings.sendsRestDirect)
            activeLocalHttpProxy = localProxy

            val trafficRoutes = if (isAdBlockOnly) emptyList() else settings.trafficRouteRules(applicationContext, profile, hasTun = !isProxyOnly)
            fun configJson(adBlock: VpnServiceRuntimeSupport.AdBlockRuntimeInputs, routes: List<TrafficRouteRule> = trafficRoutes) = VpnCoreLaunchSupport.buildCoreConfigJson(
                isAdBlockOnly = isAdBlockOnly,
                isProxyOnly = isProxyOnly,
                profile = profile,
                settings = settings,
                routingMode = routingMode,
                adBlockOn = adBlockOn,
                hasGeositeDat = hasGeositeDat,
                adBlock = adBlock,
                localProxy = localProxy,
                hasGeoipDat = hasGeoipDat,
                lanPorts = lanPorts,
                localSocksPort = endpoints.localSocksPort,
                blockedSitesLogPath = BlockedSiteLog.sessionLogPath(applicationContext, blocksAds = isAdBlockOnly || adBlockOn, usesServers = !isAdBlockOnly),
                trafficRoutes = routes
            )
            var config = configJson(abInputs ?: VpnServiceRuntimeSupport.AdBlockRuntimeInputs(emptyList(), false, false, 0))
            // Release cached filter-list references before Go allocates its domain matcher.
            abInputs = null

            var establishedPfd: ParcelFileDescriptor? = null
            val tunFdValue = if (isProxyOnly) {
                closeTunInterface()
                0
            } else {
                val pfd = openTun() ?: run {
                    VpnNotificationFactory.postConsentRequiredNotification(applicationContext)
                    throw VpnConsentRequiredException()
                }
                establishedPfd = pfd
                val previousPfd = tunInterfaceRef.getAndSet(pfd)
                if (previousPfd != null && previousPfd !== pfd) {
                    runCatching { previousPfd.close() }
                }
                if (isServiceDestroyed) closeTunInterface(expected = pfd)
                // A newer request replaces the interface itself; without one until then, apps would use the normal network
                if (isServiceDestroyed || !currentCoroutineContext().isActive) return@withLock
                val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                val initialNets = VpnNetworkMonitor.resolveCurrentPrimaryNetworks(cm, prevNets)
                runCatching { setUnderlyingNetworks(initialNets) }
                pfd.fd
            }

            XrayCoreBridge.initCoreEnv(filesDir.absolutePath)
            val (result, runningRules) = VpnCoreLaunchSupport.startWithoutRefusedServers(trafficRoutes, settings.profiles) { routes ->
                // Only a second try has to read the lists again
                if (routes !== trafficRoutes) config = configJson(VpnServiceRuntimeSupport.resolveAdBlockRuntimeInputs(applicationContext, settings, adBlockOn), routes)
                XrayCoreBridge.startWithTimeout(
                    configJson = config,
                    tunFd = tunFdValue,
                    timeoutMs = CORE_START_TIMEOUT_MS,
                    appFinder = ConnectionApps.finderFor(routes, applicationContext),
                    // Close only the PFD created by this start attempt so a newer reconnect's TUN is never closed.
                    onTimedOut = { closeTunInterface(expected = establishedPfd) },
                    onStatus = { _, msg -> if (msg.isNotBlank()) SafeLog.i(TAG, "Xray status: $msg") }
                )
            }

            if (isServiceDestroyed || !currentCoroutineContext().isActive) {
                // Destroyed/cancelled while the core was starting: never write CONNECTED for a dead service
                if (isServiceDestroyed) stopCoreAndTunOnly() else stopCoreKeepTun()
                return@withLock
            }

            if (result.isSuccess) {
                runningRoutes = RunningRoutes(settings, runningRules)
                promoteToForeground(profile.name, routingMode, adBlockOn, settings.lowPowerBatteryMode)
                // Only an automatic switch starts the cooldown. After a normal start a dead server must fail over at once.
                if (switchReason.isNotBlank()) {
                    autoSwitchCoordinator.lastAutoSwitchAtMs = System.currentTimeMillis()
                } else if (!isAutomatic) {
                    autoSwitchCoordinator.lastAutoSwitchAtMs = 0L
                }
                val sessionId = sessionCounter.incrementAndGet()
                // Success keeps the started foreground service alive (Proxy Only has no TUN bind to keep it up)
                startRequests.connected(VpnCoreLaunchSupport.connectedSnapshot(
                    labels = labels.copy(lanSocksPort = lanPorts.socksPort, lanHttpPort = lanPorts.httpPort),
                    statusMessage = VpnCoreLaunchSupport.connectedStatusMessage(
                        isAdBlockOnly, isProxyOnly, routingMode, adBlockOn, settings.lowPowerBatteryMode,
                        lanPorts.httpPort, endpoints.localSocksPort, localProxy.port, localProxy.restDirect
                    ) + VpnCoreLaunchSupport.lockdownNote(isLockedDown, settings),
                    nowMs = System.currentTimeMillis(),
                    initialMeasuredDelay = initialMeasuredDelay,
                    switchRule = settings.switchRule,
                    switchReason = resolvedReason,
                    isAdBlockOnly = isAdBlockOnly,
                    sessionId = sessionId
                ))
                VpnEventTimeline.record(
                    kind = if (switchReason.isNotBlank()) VpnEventKind.FAILOVER else VpnEventKind.CONNECTED,
                    profileName = profile.name,
                    detail = resolvedReason.ifBlank { routingMode.label }
                )
                registerUnderlyingNetworkCallback()
                metricsJob?.cancel()
                metricsJob = trafficMonitor.start(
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
                stopCoreKeepTun()
                // Terminal: release the start request (no "Connected" FGS left behind) and stop the sticky retry loop
                endStart(VpnCoreLaunchSupport.errorSnapshot(
                    labels, "Xray start failed: ${result.exceptionOrNull()?.localizedMessage ?: "Unknown error"}"
                ), coreFailed = true)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            SafeLog.e(TAG, "Failed to establish VPN tunnel (${profile.name})", e)
            stopCoreKeepTun()
            endStart(VpnCoreLaunchSupport.profileErrorSnapshot(profile, e.localizedMessage ?: "VPN tunnel error"), canRetry = e !is VpnConsentRequiredException)
        }
    }

    /**
     * A server was refused while a connection runs: that connection stays, with its own name in the notification,
     * and its message says why nothing changed. Returns false when there is no running connection.
     */
    private fun keepRunningConnection(refused: VpnProfile, reason: String): Boolean {
        val running = _state.value
        if (!isLiveSession(running.sessionId) || !XrayCoreBridge.isRunning()) return false
        pendingStart.set(false)
        SafeLog.w(TAG, "Kept ${running.activeProfileName}: ${refused.name} refused ($reason)")
        VpnEventTimeline.record(kind = VpnEventKind.ERROR, profileName = refused.name, detail = "$reason. Still connected to ${running.activeProfileName}")
        updateSessionState(running.sessionId) {
            it.copy(statusMessage = "Could not use ${refused.name}: $reason. Still connected to ${it.activeProfileName}.")
        }
        promoteToForeground(running.activeProfileName, running.routingMode, running.adBlockEnabled, running.lowPowerBatteryMode)
        // An automatic restart ends the check loop before it asks for the restart
        val activeId = running.activeProfileId
        if (activeId != null && activeId != PROFILE_ID_ADBLOCK_ONLY && autoSwitchJob?.isActive != true) {
            startAutoSwitchLoop(activeId, running.sessionId, XrayCoreBridge.currentGeneration())
        }
        syncStatusSurfaces()
        return true
    }

    private fun promoteToForeground(profileName: String, routingMode: VpnRoutingMode, adBlockOn: Boolean, lowPower: Boolean) {
        VpnServiceRuntimeSupport.promoteToForeground(this, profileName, routingMode, adBlockOn, lowPower)
        startRequests.onPromotedToForeground()
    }

    private fun promoteWithoutConnection(title: String, status: String) {
        VpnServiceRuntimeSupport.promoteWithoutConnection(this, title, status)
        startRequests.onPromotedToForeground()
    }

    private fun registerUnderlyingNetworkCallback() {
        unregisterUnderlyingNetworkCallback()
        if (isServiceDestroyed) return
        handoffTracker.reset()
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        underlyingNetworkAvailable = runCatching { cm.activeNetwork != null }.getOrDefault(true)
        // Started without a network (boot, airplane mode): the first one that appears must be checked like a regained one
        if (!underlyingNetworkAvailable) handoffTracker.onAllNetworksLost()
        val monitor = VpnNetworkMonitor(
            connectivityManager = cm,
            onOrderChanged = { nets ->
                if (tunInterfaceRef.get() != null) {
                    runCatching { setUnderlyingNetworks(nets) }
                }
                val hasNetworks = !nets.isNullOrEmpty()
                if (hasNetworks) underlyingNetworkAvailable = true
                if (handoffTracker.onOrderChanged(nets?.firstOrNull()?.networkHandle, hasNetworks)) {
                    // Transport regained or handed off (e.g. Wi-Fi <-> 5G): clear pre-handoff proof-of-life and re-verify
                    XrayCoreBridge.clearRecentProxyActivity()
                    networkDropDetected = true
                    autoSwitchWakeSignal.trySend(Unit)
                }
            },
            onNetworkLost = {
                XrayCoreBridge.clearRecentProxyActivity()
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
        val reason = "Disconnected (VPN permission revoked or another VPN such as Tailscale started)"
        tunnelJobs.launch { tunnelMutex.withLock { stopTunnel(reason, revokeStartId) } }
        // Now, because Android ends the service right away and the reason would be lost
        publishState(VpnServiceRuntimeSupport.disconnectedSnapshot(reason))
        super.onRevoke()
    }

    override fun onDestroy() {
        // Flag first (under the same lock publishState/updateSessionState use) so an in-flight
        // startTunnel can never write CONNECTED or keep a TUN/core alive after this point.
        synchronized(callbackLock) {
            isServiceDestroyed = true
            tunnelJobs.cancel()
        }
        unregisterScreenStateReceiver()
        stopCoreAndTunOnly(asyncCoreStop = true)
        serviceScope.cancel()
        VpnNotificationFactory.cancelLiveMetricsNotification(applicationContext)
        val endState = _state.value.state // keep ERROR so UI/widget/tile can show why the start failed
        if (endState != VpnConnectionState.DISCONNECTED && endState != VpnConnectionState.ERROR) {
            updateState(VpnServiceRuntimeSupport.disconnectedSnapshot("Disconnected"))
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
        const val EXTRA_UNATTENDED = "unattended"
        const val PROFILE_ID_ADBLOCK_ONLY = "__adblock_only__"

        /** Already on or on the way, so nothing has to start it. */
        val isOnOrStarting: Boolean
            get() = pendingStart.get() || _state.value.state.let { it == VpnConnectionState.CONNECTING || it == VpnConnectionState.CONNECTED }

        /** The routes of the tunnel that was started last. */
        @Volatile
        internal var runningRoutes: RunningRoutes? = null
            private set

        @Volatile
        var activeLocalHttpProxy: LocalHttpProxyEndpoint = LocalHttpProxyEndpoint(10809)
            internal set

        private val _state = MutableStateFlow(
            VpnRuntimeSnapshot(coreVersion = XrayCoreBridge.coreVersion())
        )
        val state: StateFlow<VpnRuntimeSnapshot> = _state.asStateFlow()

        private fun updateState(snapshot: VpnRuntimeSnapshot) {
            _state.value = snapshot.also { VpnEventTimeline.onState(it) }
        }

        internal fun resetStateForTests() = updateState(VpnServiceRuntimeSupport.disconnectedSnapshot("Disconnected"))

        /** [unattended]: the app asks for it by itself, so a failure is retried and then shown as a notification. */
        fun startVpn(context: Context, profileId: String? = null, honorSwitchRule: Boolean = true, unattended: Boolean = false) =
            VpnServiceRuntimeSupport.launchStartVpn(context, profileId, honorSwitchRule, unattended)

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
