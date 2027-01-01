package com.opsdeck.app.vpn

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.os.Build
import android.os.ParcelFileDescriptor
import com.opsdeck.app.R
import com.opsdeck.app.model.AppContainer
import com.opsdeck.app.model.SafeLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/** What every start of [service] works with. */
internal class TunnelTools(
    val service: OpsDeckVpnService,
    val controller: TunnelController,
    val connection: TunnelConnection,
    val network: UnderlyingNetworkWatch,
    val requests: VpnStartRequestTracker,
    val hold: VpnTrafficHold,
    val checks: () -> VpnAutoSwitchCoordinator,
    /** Does what follows a failed start of a turn. */
    val retryOf: (turn: Long) -> VpnStartRetry,
    /** Shows the card of a running connection. */
    val promote: (VpnRuntimeSnapshot) -> Unit
)

/**
 * One start, step by step: choose the server, check it, prepare everything while the old connection still runs, replace
 * the interface, start the core. After every step that takes time it goes on only while [turn] is the latest wish.
 */
internal class TunnelStart(private val tools: TunnelTools, private val turn: Long, private val order: StartOrder) {

    /** The server of this start and the settings it was chosen with. */
    private class Choice(val settings: VpnSettings, val server: VpnProfile, val isAdBlockOnly: Boolean, val reason: String, val measuredMs: Long)

    private class Core(val prepared: PreparedSession, val tun: ParcelFileDescriptor?)

    private val service = tools.service
    private val controller = tools.controller
    private val connection = tools.connection
    private val context: Context = service.applicationContext

    suspend fun run() {
        val choice = chooseServer()
        if (choice == null) {
            val problem = VpnRuntimeSnapshot(
                state = VpnConnectionState.ERROR,
                statusMessage = service.getString(R.string.vpn_err_no_server),
                coreVersion = XrayCoreBridge.coreVersion()
            )
            return end(problem)
        }
        val refusal = VpnStartProblem.find(service, choice.server, choice.isAdBlockOnly)
        when {
            refusal != null -> refuse(choice, refusal)
            moveInCore(choice) -> Unit
            else -> connect(choice, TunnelRouter.plan(choice.settings, choice.server, choice.isAdBlockOnly))
        }
    }

    private fun chooseServer(): Choice? {
        val prefs = AppContainer.get(context).securityPreferences
        var settings = prefs.loadVpnSettings()
        VpnServiceRuntimeSupport.ensureGeoAssetsExtracted(context, service.filesDir)
        XrayCoreBridge.initCoreEnv(service.filesDir.absolutePath)

        // A start with no explicit profile (Always-on VPN / system restart via SERVICE_INTERFACE) keeps the saved mode.
        val isAdBlockOnly = TunnelRouter.isAdBlockOnlyStart(order.serverId, settings.adBlockOnlyMode)
        if (!isAdBlockOnly && settings.adBlockOnlyMode) {
            // Only an explicit profile start gets here: the user chose a VPN server, which leaves Block Ad Only.
            settings = prefs.updateVpnSettings { it.copy(adBlockOnlyMode = false) }
        }
        val found = VpnServiceRuntimeSupport.resolveInitialProfile(
            settings = settings,
            requestedProfileId = order.serverId,
            isAdBlockOnly = isAdBlockOnly,
            honorSwitchRule = order.honorsSwitchRule,
            switchReason = order.switchReason,
            experience = ServerMemory.experience(context)
        )
        found.persistActiveProfileId?.let { nextId -> settings = prefs.updateVpnSettings { it.copy(activeProfileId = nextId) } }
        return found.profile?.let { Choice(settings, it, isAdBlockOnly, found.switchReason, found.initialMeasuredDelay) }
    }

    // A server that cannot be used

    /** Known before anything of the running connection changed, so that one stays. */
    private suspend fun refuse(choice: Choice, refusal: VpnStartProblem) {
        if (keepRunningConnection(choice.server, refusal.log)) return
        VpnEventTimeline.record(VpnEventKind.ERROR, choice.server.name, refusal.log)
        end(VpnCoreLaunchSupport.profileErrorSnapshot(choice.server, refusal.text), canRetry = false)
    }

    /**
     * The running connection stays, also in the notification, and its message says why nothing changed.
     * Returns false when there is none.
     */
    private fun keepRunningConnection(refused: VpnProfile, reason: String): Boolean {
        val running = controller.lastConnected
        // Nobody knows which server its core uses after a request without an answer
        val isElsewhere = MainServerSwitch.loaded?.let { it.current != running?.activeProfileId } == true
        if (running == null || isElsewhere || !XrayCoreBridge.isRunning() || controller.send(TunnelEvent.ServerRefused(turn)) == null) return false
        SafeLog.w(TAG, "Kept ${running.activeProfileName}: ${refused.name} refused ($reason)")
        VpnEventTimeline.record(kind = VpnEventKind.ERROR, profileName = refused.name, detail = "$reason. Still connected to ${running.activeProfileName}")
        controller.update(running.sessionId) {
            it.copy(statusMessage = "Could not use ${refused.name}: $reason. Still connected to ${it.activeProfileName}.")
        }
        tools.promote(running)
        tools.requests.refresh()
        return true
    }

    // Another server in the running core

    /**
     * Sends the main traffic to another server that the running core has loaded, so that no connection is cut. False when
     * that is not possible or the core does not do it, and then the server gets a core of its own as usual.
     */
    private suspend fun moveInCore(choice: Choice): Boolean {
        val servers = MainServerSwitch.loaded ?: return false
        val running = connection.info ?: return false
        if (choice.isAdBlockOnly || controller.state.connection == null || !XrayCoreBridge.isRunning()) return false
        if (!servers.canMoveTo(choice.server, choice.settings)) return false
        // A request that was sent counts, whatever comes in meanwhile: what the app says and what the core does must agree
        return withContext(NonCancellable) {
            if (!controller.isCurrent(turn)) return@withContext true
            if (!useInCore(servers, choice.server.id)) return@withContext false
            if (!showMoved(choice, running) && controller.state.connection != null) useInCore(servers, running.server.id)
            true
        }
    }

    private suspend fun useInCore(servers: MainServers, serverId: String): Boolean {
        val isDone = XrayRouteControl.use(TrafficRouteTags.MAIN_SWITCH, TrafficRouteTags.serverTag(serverId))
        if (isDone) servers.onMoved(serverId) else servers.onNoAnswer()
        // Traffic from before belongs to the other server
        XrayCoreBridge.clearRecentProxyActivity()
        return isDone
    }

    /** False when newer work took over, which still counts on the server from before. */
    private fun showMoved(choice: Choice, running: ConnectionInfo): Boolean {
        val sessionId = OpsDeckVpnService.sessionCounter.incrementAndGet()
        if (controller.send(TunnelEvent.ServerMoved(turn, sessionId)) == null) return false
        val now = System.currentTimeMillis()
        val shown = running.shown.copy(
            activeProfileId = choice.server.id,
            activeProfileName = choice.server.name,
            connectedSinceMs = now,
            lastDelayMs = if (choice.measuredMs > 0L) choice.measuredMs else -1L,
            lastSwitchReason = choice.reason,
            lastAutoCheckMs = if (choice.measuredMs != -1L) now else 0L,
            sessionId = sessionId
        )
        showConnected(choice, shown, detail = listOf(choice.reason, "in the running core").filter { it.isNotBlank() }.joinToString(" · "))
        connection.startChecks(running.movedTo(choice.server, choice.settings, shown), isNewCore = false)
        return true
    }

    // The way to a connection

    /** [plan]: VPN engine, AdBlock engine, packet routing and app scope are decided once per connection, there only. */
    private suspend fun connect(choice: Choice, plan: TunnelPlan) {
        var adLists: VpnServiceRuntimeSupport.AdBlockRuntimeInputs? =
            VpnServiceRuntimeSupport.resolveAdBlockRuntimeInputs(context, choice.settings, plan.adBlockOn)
        val labels = VpnCoreLaunchSupport.SessionLabels(
            profileName = choice.server.name,
            profileId = choice.server.id,
            routingMode = plan.routing.routingMode,
            adBlockOn = plan.adBlockOn,
            adBlockDomainCount = adLists?.totalDomainCount ?: 0,
            lowPower = choice.settings.lowPowerBatteryMode,
            perAppSummary = plan.scopeSummary
        )
        if (controller.send(TunnelEvent.ServerAccepted(turn)) == null) return
        controller.show(VpnCoreLaunchSupport.connectingSnapshot(labels))

        // "Block connections without VPN" cuts off every app outside a tunnel, so the local proxy alone would leave the phone offline
        val isLockedDown = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && service.isLockdownEnabled
        val isProxyOnly = plan.routing.isProxyOnly && !isLockedDown
        val openTun = {
            val builder = service.Builder()
            VpnTunBuilder.configureTunBuilder(
                builder, service.packageName, choice.server.name, choice.settings, plan.adBlockOn, plan.routing.routingMode, plan.apps
            )
            builder.establish()
        }
        tools.hold.open = openTun.takeUnless { isProxyOnly || choice.isAdBlockOnly }
        val session = VpnSessionPlan(
            context, choice.settings, choice.server, plan.routing.routingMode, plan.adBlockOn, choice.isAdBlockOnly, isProxyOnly,
            backups = if (choice.isAdBlockOnly) emptyList() else tools.checks().backupsFor(choice.settings, choice.server)
        )
        try {
            // Everything slow comes first, while the running connection still carries the traffic of the apps
            val ready = session.prepare(adLists ?: session.readAdBlock(), ownPorts = connection.ports)
            // Release cached filter-list references before Go allocates its domain matcher.
            adLists = null
            // A newer request ends the running connection itself, when its own preparation is done
            if (!controller.isCurrent(turn)) return
            val core = replaceConnection(session, ready, openTun.takeUnless { isProxyOnly }) ?: return
            val (result, servers) = startCore(session, core, choice.settings)
            when {
                !controller.isCurrent(turn) -> endLateCore()
                result.isSuccess -> onConnected(choice, plan, labels, core.prepared, servers, isProxyOnly, isLockedDown)
                else -> onCoreRefused(labels, result.exceptionOrNull())
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            SafeLog.e(TAG, "Failed to establish VPN tunnel (${choice.server.name})", e)
            connection.endCore()
            val problem = VpnStartProblem.of(service, e)
            VpnEventTimeline.record(VpnEventKind.ERROR, choice.server.name, problem.log)
            end(VpnCoreLaunchSupport.profileErrorSnapshot(choice.server, problem.text), canRetry = e !is VpnConsentRequiredException)
        }
    }

    /**
     * Ends the old core and opens the new interface. The old interface stays until the new one is there: nobody reads it,
     * so packets are dropped and never leak. Null when newer work took over. [openTun] null: only the local proxies.
     */
    private fun replaceConnection(session: VpnSessionPlan, ready: PreparedSession, openTun: (() -> ParcelFileDescriptor?)?): Core? {
        val networksBefore = tools.network.snapshotNetworks()
        connection.endCore()
        controller.send(TunnelEvent.OldCoreEnded(turn))
        val prepared = session.withFreePorts(ready)
        connection.ports = prepared.endpoints.allPorts
        OpsDeckVpnService.activeLocalHttpProxy = prepared.localProxy
        if (openTun == null) {
            connection.closeTun()
            return Core(prepared, tun = null)
        }
        val tun = openTun() ?: run {
            VpnNotificationFactory.postConsentRequiredNotification(context)
            throw VpnConsentRequiredException()
        }
        connection.replaceTun(tun)
        if (controller.isClosed) connection.closeTun(expected = tun)
        // A newer request replaces the interface itself; without one until then, apps would use the normal network
        if (!controller.isCurrent(turn)) return null
        useNetworks(networksBefore)
        return Core(prepared, tun)
    }

    private fun useNetworks(before: Array<Network>?) {
        val manager = service.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val networks = VpnNetworkMonitor.resolveCurrentPrimaryNetworks(manager, before)
        runCatching { service.setUnderlyingNetworks(networks) }
    }

    /** Also returns the servers that the core runs with, because it may refuse one of a route or a backup. */
    private suspend fun startCore(session: VpnSessionPlan, core: Core, settings: VpnSettings): Pair<Result<Unit>, LoadedServers> {
        XrayCoreBridge.initCoreEnv(service.filesDir.absolutePath)
        return VpnCoreLaunchSupport.startWithoutRefusedServers(core.prepared.servers, settings.profiles) { servers ->
            XrayCoreBridge.startWithTimeout(
                configJson = session.configWith(core.prepared, servers),
                tunFd = core.tun?.fd ?: 0,
                timeoutMs = CORE_START_TIMEOUT_MS,
                appFinder = ConnectionApps.finderFor(servers.routes, context),
                // Only the interface of this start, never the one of a newer reconnect
                onTimedOut = { if (core.tun != null) connection.closeTun(expected = core.tun) },
                onStatus = { _, msg -> if (msg.isNotBlank()) SafeLog.i(TAG, "Xray status: $msg") }
            )
        }
    }

    // How it ended

    /** The core started for a wish that is no longer the latest one. */
    private fun endLateCore() {
        if (controller.isClosed) connection.end() else connection.endCore()
    }

    private fun onConnected(
        choice: Choice,
        plan: TunnelPlan,
        labels: VpnCoreLaunchSupport.SessionLabels,
        prepared: PreparedSession,
        servers: LoadedServers,
        isProxyOnly: Boolean,
        isLockedDown: Boolean
    ) {
        val settings = choice.settings
        val sessionId = OpsDeckVpnService.sessionCounter.incrementAndGet()
        if (controller.send(TunnelEvent.CoreStarted(turn, sessionId, tools.network.hasNetworkNow())) == null) return endLateCore()
        val main = if (servers.backups.isEmpty()) null else MainServers(settings, choice.server, servers.backups)
        MainServerSwitch.loaded = main
        OpsDeckVpnService.runningRoutes = RunningRoutes(settings, servers.routes, main)
        val localProxy = prepared.localProxy
        val vpnOnlyFor = if (localProxy.restDirect) kindsOnServers(servers.routes) else null
        val lanPorts = prepared.endpoints.lanPorts
        val shown = VpnCoreLaunchSupport.connectedSnapshot(
            labels = labels.copy(lanSocksPort = lanPorts.socksPort, lanHttpPort = lanPorts.httpPort),
            statusMessage = VpnCoreLaunchSupport.connectedStatusMessage(
                choice.isAdBlockOnly, isProxyOnly, plan.routing.routingMode, plan.adBlockOn, settings.lowPowerBatteryMode,
                lanPorts.httpPort, prepared.endpoints.localSocksPort, localProxy.port, localProxy.restDirect
            ) + VpnCoreLaunchSupport.lockdownNote(isLockedDown, settings),
            nowMs = System.currentTimeMillis(),
            initialMeasuredDelay = choice.measuredMs,
            switchRule = settings.switchRule,
            switchReason = choice.reason,
            isAdBlockOnly = choice.isAdBlockOnly,
            sessionId = sessionId
        ).copy(vpnOnlyFor = vpnOnlyFor, isMainServerIdle = localProxy.restDirect && !settings.usesMainServer,
            routeTraffic = if (choice.isAdBlockOnly) emptyList() else settings.routeTraffic())
        showConnected(choice, shown, detail = choice.reason.ifBlank { plan.routing.routingMode.label })
        connection.startChecks(
            ConnectionInfo(sessionId, choice.server, settings, hasTun = !isProxyOnly, isAdBlockOnly = choice.isAdBlockOnly, shown = shown)
        )
        // The service ended while they started, and has nobody else who would end them
        if (controller.isClosed) endLateCore()
    }

    /** [detail]: for the timeline. */
    private fun showConnected(choice: Choice, shown: VpnRuntimeSnapshot, detail: String) {
        tools.promote(shown)
        val isSwitch = order.switchReason.isNotBlank()
        // Only an automatic switch starts the cooldown. After a normal start a dead server must fail over at once.
        if (isSwitch) tools.checks().lastAutoSwitchAtMs = System.currentTimeMillis()
        else if (!order.isAutomatic) tools.checks().lastAutoSwitchAtMs = 0L
        // Success keeps the started foreground service alive (Proxy Only has no TUN bind to keep it up)
        tools.requests.connected(shown.copy(statusMessage = order.attempt.note + shown.statusMessage))
        VpnEventTimeline.record(
            kind = if (isSwitch) VpnEventKind.FAILOVER else VpnEventKind.CONNECTED,
            profileName = choice.server.name,
            detail = detail
        )
    }

    private suspend fun onCoreRefused(labels: VpnCoreLaunchSupport.SessionLabels, error: Throwable?) {
        SafeLog.e(TAG, "Xray start failed (${labels.profileName})", error)
        val problem = VpnStartProblem.of(service, error)
        VpnEventTimeline.record(VpnEventKind.ERROR, labels.profileName, problem.log)
        connection.endCore()
        // Terminal: release the start request (no "Connected" FGS left behind) and stop the sticky retry loop
        end(VpnCoreLaunchSupport.errorSnapshot(labels, problem.text), coreFailed = true)
    }

    private suspend fun end(problem: VpnRuntimeSnapshot, canRetry: Boolean = true, coreFailed: Boolean = false) {
        val previousId = order.previousServerId
        val goBack: (suspend () -> Unit)? = if (previousId == null) null else suspend { goBackTo(previousId, problem) }
        tools.retryOf(turn).onFailed(order.requestId, problem, order.attempt, canRetry, coreFailed, goBack) {
            if (controller.send(TunnelEvent.RetryDue(turn)) != null) {
                // An automatic switch that failed goes back to the server that ran before, and waits before it switches again
                if (previousId != null) tools.checks().lastAutoSwitchAtMs = System.currentTimeMillis()
                TunnelStart(tools, turn, order.nextTry()).run()
            }
        }
    }

    /** The server the user chose did not start: the one that ran before is chosen and connected again. */
    private suspend fun goBackTo(previousId: String, problem: VpnRuntimeSnapshot) {
        AppContainer.get(context).securityPreferences
            .updateVpnSettings { if (it.activeProfileId == problem.activeProfileId) it.copy(activeProfileId = previousId) else it }
        TunnelStart(tools, turn, order.back(note = service.getString(R.string.vpn_went_back, problem.activeProfileName) + " · ")).run()
    }

    private companion object {
        const val TAG = "OpsDeckVpnService"
        const val CORE_START_TIMEOUT_MS = 25_000L
    }
}
