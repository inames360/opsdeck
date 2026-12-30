package com.opsdeck.app.vpn

import android.content.Context
import android.os.PowerManager
import com.opsdeck.app.model.SafeLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Coordinates periodic VPN health probing, 6-rule automatic server failover,
 * and post-connect end-to-end reachability verification.
 *
 * Extracted from [OpsDeckVpnService] so health/failover policy execution is isolated
 * from Android VpnService lifecycle and TUN interface management.
 */
internal class VpnAutoSwitchCoordinator(
    private val context: Context,
    private val scope: CoroutineScope,
    private val wakeSignal: Channel<Unit>,
    private val forceCheckRequested: AtomicBoolean,
    private val isNetworkDropDetected: () -> Boolean,
    private val clearNetworkDropDetected: () -> Unit,
    private val isUnderlyingNetworkAvailable: () -> Boolean,
    private val isUnderlyingNetworkValidated: () -> Boolean = { true },
    private val currentSwitchRule: () -> VpnServerSwitchRule,
    private val isLiveSession: (Long) -> Boolean,
    private val updateSessionState: (Long, (VpnRuntimeSnapshot) -> VpnRuntimeSnapshot) -> Boolean,
    private val applySessionHealth: (Long, (VpnRuntimeSnapshot) -> VpnRuntimeSnapshot) -> Unit,
    private val trackProbeEnter: () -> Unit,
    private val trackProbeExit: () -> Unit,
    private val onRequestImmediateCheck: () -> Unit,
    private val onSwitchToProfile: (sessionId: Long, targetProfileId: String, reason: String) -> Unit,
    private val onManualLockUnreachable: suspend (sessionId: Long, startId: Int, profileName: String, checkedAt: Long) -> Unit = { _, _, _, _ -> },
    /** Wall clock for interval bookkeeping (injectable so the loop can run on virtual time in tests). */
    private val clock: () -> Long = System::currentTimeMillis,
    /** Settings source; defaults to the app's SecurityPreferences. */
    private val loadSettings: (() -> VpnSettings)? = null,
    private val probeProfiles: suspend (List<VpnProfile>, String) -> Map<String, Long> = { list, url ->
        VpnServerSwitchEngine.probeProfilesRealDelay(profiles = list, testUrl = url, activeConnectedProfileId = null)
    },
    testOutbound: (suspend (String) -> RouteAnswer)? = null,
    /** Another value after each change of the network below the VPN: a test that ran meanwhile says nothing about a server. */
    private val networkEpoch: () -> Long = { 0L },
    probeUntilFirst: suspend (List<VpnProfile>, String) -> Map<String, Long> = probeProfiles
) {
    private val planner = ServerProbePlanner(clock, probeProfiles, probeUntilFirst)

    private val routeChecker: VpnRouteChecker = run {
        val prefs by lazy { com.opsdeck.app.model.AppContainer.get(context).securityPreferences }
        val read = loadSettings ?: { prefs.loadVpnSettings() }
        val saveDelays: (Map<String, Long>) -> Unit = { answers ->
            val at = clock()
            val measured = answers.realDelays()
            prefs.updateVpnSettings { cur ->
                cur.copy(profiles = cur.profiles.map { p -> measured[p.id]?.let { p.copy(lastRealDelayMs = it, lastDelayCheckedAtMs = at) } ?: p })
            }
            ServerMemory.learn(context, measured, at)
        }
        val testServers: suspend (List<VpnProfile>) -> Map<String, Long> = { list ->
            val epoch = networkEpoch()
            val answers = probeProfiles(list, read().probeTestUrl.ifBlank { VpnServerSwitchEngine.DEFAULT_PROBE_URL })
            if (networkEpoch() == epoch) answers else answers.filterValues { it > 0L }
        }
        val isScreenOn = { (context.getSystemService(Context.POWER_SERVICE) as? PowerManager)?.isInteractive ?: true }
        val learnLost: (String) -> Unit = { ServerMemory.learnLost(context, it, clock()) }
        val experience = { ServerMemory.experience(context, clock()) }
        // Nothing is sampled with the screen off
        val needsTest: (String) -> Boolean = { tag ->
            !isScreenOn() || OutboundActivity.needsTest(tag, if (BlockedSiteLog.seesConnections) QUIET_ROUTE_CHECK_MS else BLIND_ROUTE_CHECK_MS)
        }
        val screenOnCheckMs: () -> Long = {
            if (BlockedSiteLog.seesConnections) QUIET_ROUTE_CHECK_MS else VpnRouteChecker.SCREEN_ON_CHECK_MS
        }
        if (testOutbound == null) VpnRouteChecker(
            clock, isScreenOn, isUnderlyingNetworkAvailable, read, saveDelays, testServers, learnLost = learnLost, experience = experience,
            runningRoutes = { OpsDeckVpnService.runningRoutes }, needsTest = needsTest, onTested = OutboundActivity::onTested,
            screenOnCheckMs = screenOnCheckMs
        )
        else VpnRouteChecker(
            clock, isScreenOn, isUnderlyingNetworkAvailable, read, saveDelays, testServers, testOutbound, learnLost = learnLost, experience = experience,
            needsTest = needsTest, onTested = OutboundActivity::onTested,
            screenOnCheckMs = screenOnCheckMs
        )
    }

    private var shownRoutesDown: List<String> = emptyList()

    private suspend fun checkRoutes(activeProfileId: String, sessionId: Long, requests: Channel<Boolean>) = routeChecker.run(
        activeProfileId, requests,
        show = { (down, standIns) ->
            if (down != shownRoutesDown) VpnEventTimeline.record(
                kind = if (down.isEmpty()) VpnEventKind.CHECK else VpnEventKind.WATCHDOG,
                detail = if (down.isEmpty()) "All routes work again" else "No connection on the route to ${down.joinToString(", ")}"
            )
            shownRoutesDown = down
            updateSessionState(sessionId) {
                if (it.routesDown == down && it.standIns == standIns) it else it.copy(routesDown = down, standIns = standIns)
            }
        },
        onMoved = { move ->
            val way = move.to
            VpnEventTimeline.record(
                kind = VpnEventKind.FAILOVER,
                profileName = way?.server?.name.orEmpty(),
                detail = "${move.kind.label}: " + when {
                    way == null -> "${move.country} does not answer, going direct for now"
                    way.rank == 0 -> "using ${move.country} (${way.server.name})"
                    else -> "${move.country} does not answer, using this server for now"
                }
            )
        },
        restart = { server, country, delayMs ->
            VpnEventTimeline.record(
                kind = VpnEventKind.WATCHDOG,
                profileName = server.name,
                detail = "No traffic on the route to $country, but this server answers ($delayMs ms): connecting again"
            )
            onSwitchToProfile(sessionId, activeProfileId, "")
        }
    )

    /** Without the times that only say how fast a port opened. */
    private fun Map<String, Long>.realDelays() = filterKeys(VpnServerSwitchEngine::isRealDelay)

    @Volatile
    internal var lastAutoSwitchAtMs: Long = 0L

    /** What the user asked for. A change is acted on at once instead of at the next interval. */
    private data class Wish(val rule: VpnServerSwitchRule, val country: String, val skipHkCn: Boolean)

    /** Both the running tunnel and the settings send nothing to the VPN server in use, see [usesMainServer]. */
    private fun runsWithoutMainServer(settings: VpnSettings): Boolean =
        OpsDeckVpnService.activeLocalHttpProxy.restDirect && !settings.usesMainServer

    private fun VpnSettings.wish() = Wish(
        switchRule, if (switchRule.usesCountry) VpnServerSwitchEngine.normalizedPreferredCountry(this) else "", autoSwitchSkipHkCn
    )

    /** Wish behind a switch this loop started: a change made while the tunnel restarts is seen by the next loop. */
    private var wishAtSwitch: Wish? = null

    // Outlive a session, because a refresh starts a new one
    private var lastRefreshProfileId: String? = null
    private var lastRefreshAtMs = 0L
    private var refreshesWithoutTraffic = 0
    private val backupReturn = VpnBackupReturn(clock)

    /**
     * A tunnel that fails while its server answers is restarted once, and once more after the switch cooldown. If the
     * check still fails, restarting does not help (e.g. the user's own rules block the test site) and would only keep
     * cutting connections, so it stops until traffic was seen again. After that [isNewSituation] (another network, or
     * the phone was woken up) allows one more now and then, or the phone could stay offline until the user reconnects.
     */
    private fun mayRefreshTunnel(profileId: String, nowMs: Long, isNewSituation: Boolean): Boolean {
        if (lastRefreshProfileId != profileId) {
            lastRefreshProfileId = profileId
            refreshesWithoutTraffic = 0
        }
        if (refreshesWithoutTraffic >= MAX_REFRESHES_WITHOUT_TRAFFIC &&
            !(isNewSituation && nowMs - lastRefreshAtMs >= EXTRA_REFRESH_INTERVAL_MS)
        ) return false
        if (refreshesWithoutTraffic > 0 && nowMs - lastRefreshAtMs in 0L until VpnHealthPolicy.SWITCH_COOLDOWN_MS) return false
        refreshesWithoutTraffic++
        lastRefreshAtMs = nowMs
        return true
    }

    private fun onTrafficVerified() {
        refreshesWithoutTraffic = 0
    }

    private fun refreshTunnel(sessionId: Long, profile: VpnProfile, serverMs: Long) {
        VpnEventTimeline.record(
            kind = VpnEventKind.WATCHDOG,
            profileName = profile.name,
            detail = "No traffic, but the server answers ($serverMs ms): connecting again"
        )
        onSwitchToProfile(sessionId, profile.id, "")
    }

    /** Tests the user's own server while a backup runs, and goes back once it is reliable again. */
    private suspend fun returnToOwnServer(sessionId: Long, settings: VpnSettings): Boolean {
        val own = backupReturn.ownServer(settings)
        if (own == null || !isUnderlyingNetworkAvailable() || runsWithoutMainServer(settings)) {
            backupReturn.postpone()
            return false
        }
        val testUrl = settings.probeTestUrl.ifBlank { VpnServerSwitchEngine.DEFAULT_PROBE_URL }
        val epoch = networkEpoch()
        trackProbeEnter()
        val ms = try {
            probeProfiles(listOf(own), testUrl)[own.id] ?: VpnServerSwitchEngine.DELAY_UNREACHABLE
        } finally {
            trackProbeExit()
        }
        if (networkEpoch() != epoch) {
            backupReturn.postpone()
            return false
        }
        // A port that opens is no proof that traffic passes
        if (!backupReturn.onTested(ms > 0L && VpnServerSwitchEngine.isRealDelay(own.id))) return false
        // The user may have picked another server or mode during the test
        val latest = (loadSettings ?: { com.opsdeck.app.model.AppContainer.get(context).securityPreferences.loadVpnSettings() })()
        if (!isLiveSession(sessionId) || latest.wish() != settings.wish() || backupReturn.ownServer(latest)?.id != own.id) return false
        backupReturn.onReturn(own.id)
        wishAtSwitch = latest.wish()
        SafeLog.i(TAG, "Going back to the user's own server from the backup")
        onSwitchToProfile(sessionId, own.id, "Your server ${own.name} works again ($ms ms)")
        return true
    }

    fun launchAutoSwitchLoop(
        activeProfileId: String,
        sessionId: Long,
        coreGeneration: Long
    ): Job {
        forceCheckRequested.set(false)
        if (VpnHealthPolicy.shouldSkipProxyFailover(activeProfileId)) {
            return kotlinx.coroutines.Job().apply { complete() }
        }
        backupReturn.onSessionStart(activeProfileId)
        return scope.launch {
            val routeRequests = Channel<Boolean>(Channel.CONFLATED)
            val routeChecks = launch { checkRoutes(activeProfileId, sessionId, routeRequests) }
            var failedRounds = 0
            var hadNoTraffic = false
            // When the last check found no traffic; 0 = nothing to retry. Retries do not wait for the user's interval.
            var retryFromMs = 0L
            fun scheduleRetry() {
                failedRounds = (failedRounds + 1).coerceAtMost(10)
                retryFromMs = clock()
            }
            fun trafficVerified(isNewSituation: Boolean) {
                if (isNewSituation || (context.getSystemService(Context.POWER_SERVICE) as? PowerManager)?.isInteractive != false) {
                    routeRequests.trySend(isNewSituation)
                }
                failedRounds = 0
                retryFromMs = 0L
                onTrafficVerified()
            }
            val prefs by lazy { com.opsdeck.app.model.AppContainer.get(context).securityPreferences }
            val readSettings: () -> VpnSettings = loadSettings ?: { prefs.loadVpnSettings() }
            val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
            var lastCheckAtMs = clock()
            var checkedWish = wishAtSwitch ?: readSettings().wish()
            wishAtSwitch = null
            // When a failover-rule live check fails inside the post-switch cooldown, re-run FULL once cooldown ends.
            var deferredFailoverDueAtMs = 0L
            var lastLiveCheckAtMs = clock()
            val isStallReported = AtomicBoolean(false)
            val onStall: (String) -> Unit = { tag ->
                if (tag == TrafficRouteTags.MAIN && !runsWithoutMainServer(readSettings())) {
                    isStallReported.set(true)
                    wakeSignal.trySend(Unit)
                } else {
                    routeRequests.trySend(false)
                }
            }
            OutboundActivity.onStall = onStall
            val stopWatchingApps = NewRouteApps.watch(context, readSettings)
            coroutineContext.job.invokeOnCompletion {
                if (OutboundActivity.onStall === onStall) OutboundActivity.onStall = null
                stopWatchingApps()
            }

            while (isActive && isLiveSession(sessionId)) {
                // The wait is outside the probe tracker, so workers are not starved meanwhile
                fun retryDueAtMs(): Long = if (retryFromMs <= 0L) Long.MAX_VALUE
                else retryFromMs + VpnHealthPolicy.degradedRetryDelayMs(failedRounds, pm?.isInteractive ?: true)
                // Pending forced check / network change / expired deferred failover or retry: skip the interval wait
                val nowWait = clock()
                var isWakeCheck = false
                var pausedMs = 0L
                val snapSettings = readSettings()
                val eventDueAtMs = minOf(
                    if (deferredFailoverDueAtMs > 0L) deferredFailoverDueAtMs else Long.MAX_VALUE,
                    retryDueAtMs(),
                    backupReturn.nextTestAtMs(snapSettings, pm?.isInteractive != false && pm?.isPowerSaveMode != true)
                )
                if (!forceCheckRequested.get() && !isStallReported.get() && !isNetworkDropDetected() && nowWait < eventDueAtMs && snapSettings.wish() == checkedWish) {
                    val snapMode = VpnAutoCheckInterval.fromMinutes(snapSettings.autoCheckIntervalMinutes)
                    val isInteractive = pm?.isInteractive ?: true
                    val isPowerSaveOrDoze = (pm?.isPowerSaveMode == true) || (pm?.isDeviceIdleMode == true)
                    val baseSleepMs = VpnHealthPolicy.computeNextAutoSwitchSleepMs(
                        rule = snapSettings.switchRule,
                        mode = snapMode,
                        intervalMinutes = snapSettings.autoCheckIntervalMinutes,
                        nowMs = nowWait,
                        lastCheckAtMs = lastCheckAtMs,
                        isScreenInteractive = isInteractive,
                        isPowerSaveOrDoze = isPowerSaveOrDoze
                    )
                    val nextSleepMs = if (eventDueAtMs != Long.MAX_VALUE) {
                        val rem = (eventDueAtMs - nowWait).coerceAtLeast(1_000L)
                        if (baseSleepMs != null) minOf(baseSleepMs, rem) else rem
                    } else {
                        baseSleepMs
                    }
                    val wasWoken = if (nextSleepMs == null) {
                        wakeSignal.receive()
                        true
                    } else {
                        withTimeoutOrNull(nextSleepMs) { wakeSignal.receive() } != null
                    }
                    // Someone looks at the phone during an outage: check now instead of at the end of the wait
                    if (wasWoken && retryFromMs > 0L && (pm?.isInteractive ?: true) && clock() - retryFromMs >= WAKE_RECHECK_MIN_MS) {
                        forceCheckRequested.set(true)
                    }
                    // Nothing reports a server that stopped or a tunnel that broke while the phone slept, so look once
                    // when it is used again, whatever the interval is
                    pausedMs = clock() - lastLiveCheckAtMs
                    isWakeCheck = wasWoken && !isStallReported.get() && (pm?.isInteractive ?: true) && pausedMs >= WAKE_CHECK_AFTER_MS
                }
                val isStalled = isStallReported.getAndSet(false)
                var epoch = networkEpoch()
                fun hasNetworkMoved(): Boolean = networkEpoch() != epoch
                // The network changed during the tests, so they say nothing about the servers
                fun testAgain() = forceCheckRequested.set(true)
                val networkChanged = isNetworkDropDetected()
                if (networkChanged) {
                    clearNetworkDropDetected()
                    if (!isUnderlyingNetworkAvailable()) {
                        val downNow = clock()
                        applySessionHealth(sessionId) { it.copy(lastAutoCheckMs = downNow, health = VpnHealth.DEGRADED) }
                        lastCheckAtMs = downNow
                        continue
                    }
                    // Give the new transport (Wi-Fi <-> 4G/5G) time to settle and validate before probing
                    delay(2_500L)
                    if (isNetworkDropDetected()) {
                        clearNetworkDropDetected()
                        delay(2_000L)
                    }
                    epoch = networkEpoch()
                    var waitSteps = 0
                    while (waitSteps < 3 && isActive && isLiveSession(sessionId) &&
                        isUnderlyingNetworkAvailable() && !isUnderlyingNetworkValidated()
                    ) {
                        delay(500L)
                        waitSteps++
                    }
                    if (!isActive || !isLiveSession(sessionId)) break
                    if (!isUnderlyingNetworkAvailable()) {
                        val downNow = clock()
                        applySessionHealth(sessionId) { it.copy(lastAutoCheckMs = downNow, health = VpnHealth.DEGRADED) }
                        lastCheckAtMs = downNow
                        continue
                    }
                }
                if (!isActive || !isLiveSession(sessionId)) break

                val settings = readSettings()
                val checkMode = VpnAutoCheckInterval.fromMinutes(settings.autoCheckIntervalMinutes)
                val now = clock()
                val intervalMs = settings.autoCheckIntervalMinutes.coerceAtLeast(1) * 60_000L
                val dueDeferred = deferredFailoverDueAtMs > 0L && now >= deferredFailoverDueAtMs
                if (dueDeferred) deferredFailoverDueAtMs = 0L
                val dueRetry = now >= retryDueAtMs()
                // Re-armed by the check itself when there is still no traffic; without a network the regain callback re-checks
                if (dueRetry) retryFromMs = 0L
                val forced = forceCheckRequested.getAndSet(false) || dueDeferred || dueRetry
                val nativeCoreCrashed = coreGeneration > 0L &&
                    XrayCoreBridge.currentGeneration() == coreGeneration &&
                    !XrayCoreBridge.isRunning()
                if (nativeCoreCrashed && isUnderlyingNetworkAvailable()) {
                    val currentName = settings.profiles.find { it.id == activeProfileId }?.name ?: activeProfileId
                    VpnEventTimeline.record(
                        kind = VpnEventKind.WATCHDOG,
                        profileName = currentName,
                        detail = "Core stopped while idle — recovering current server"
                    )
                    onSwitchToProfile(sessionId, activeProfileId, "")
                    break
                }
                val isNewSituation = networkChanged || isWakeCheck
                val ruleChanged = settings.wish() != checkedWish
                checkedWish = settings.wish()
                val gate = VpnHealthPolicy.gateAutoCheck(
                    rule = settings.switchRule,
                    mode = checkMode,
                    forced = forced,
                    networkChanged = isNewSituation || isStalled,
                    coreStopped = nativeCoreCrashed || (checkMode.isOnDisconnectOnly && !XrayCoreBridge.isRunning()),
                    nowMs = now,
                    lastCheckAtMs = lastCheckAtMs,
                    intervalMs = intervalMs,
                    lastAutoSwitchAtMs = if (backupReturn.isOnTrial(activeProfileId)) 0L else lastAutoSwitchAtMs,
                    ruleChanged = ruleChanged
                )
                if (gate == VpnHealthPolicy.AutoCheckGate.SKIP) {
                    if (currentSwitchRule() != settings.switchRule) {
                        updateSessionState(sessionId) { it.copy(switchRule = settings.switchRule) }
                    }
                    if (now >= backupReturn.nextTestAtMs(settings, pm?.isInteractive != false && pm?.isPowerSaveMode != true) &&
                        returnToOwnServer(sessionId, settings)
                    ) break
                    continue
                }
                if (!networkChanged && !hasNetworkMoved()) clearNetworkDropDetected()
                val testUrl = settings.probeTestUrl.ifBlank { VpnServerSwitchEngine.DEFAULT_PROBE_URL }

                if (!isUnderlyingNetworkAvailable()) {
                    // No physical network (airplane mode, mid-handover): nothing can pass, but that says nothing about
                    // the servers. Don't probe or rewrite their cached latency; the regain callback re-checks.
                    applySessionHealth(sessionId) { it.copy(lastAutoCheckMs = now, health = VpnHealth.DEGRADED) }
                    // Counts as this interval's check: otherwise the loop re-wakes every floor interval until a network appears
                    lastCheckAtMs = now
                    continue
                }

                val why = when {
                    networkChanged -> "Network changed: "
                    isWakeCheck -> "Phone used again after ${pausedMs / 60_000L} min: "
                    else -> ""
                }

                if (runsWithoutMainServer(settings)) {
                    // Nothing depends on this server: the routes are checked on their own, and switching would only cut
                    // the traffic that goes direct
                    lastCheckAtMs = now
                    lastLiveCheckAtMs = now
                    val failedBefore = failedRounds
                    trafficVerified(isNewSituation)
                    // Only for the timeline, which otherwise says nothing after "Underlying transport lost". A route
                    // that fails has its own line.
                    if (isNewSituation || hadNoTraffic) {
                        val answer = routeChecker.testDirect()
                        if (!isActive || !isLiveSession(sessionId)) break
                        // The network changed again meanwhile: the next round tests the new one
                        if (isNetworkDropDetected()) {
                            if (hadNoTraffic) failedRounds = failedBefore
                            continue
                        }
                        if (answer == RouteAnswer.NOT_IN_TUNNEL) {
                            hadNoTraffic = false
                            applySessionHealth(sessionId) {
                                it.copy(lastAutoCheckMs = clock(), switchRule = settings.switchRule, health = VpnHealth.OK)
                            }
                            continue
                        }
                        val works = answer == RouteAnswer.OK
                        if (why.isNotEmpty() || works == hadNoTraffic) VpnEventTimeline.record(
                            kind = if (works) VpnEventKind.CHECK else VpnEventKind.WATCHDOG,
                            detail = why + if (works) "direct traffic works" else "no direct traffic"
                        )
                        hadNoTraffic = !works
                        applySessionHealth(sessionId) {
                            it.copy(
                                lastAutoCheckMs = clock(),
                                switchRule = settings.switchRule,
                                health = if (works) VpnHealth.OK else VpnHealth.DEGRADED
                            )
                        }
                        if (!works) {
                            failedRounds = failedBefore
                            scheduleRetry()
                        }
                    } else {
                        applySessionHealth(sessionId) { it.copy(lastAutoCheckMs = now, switchRule = settings.switchRule, health = VpnHealth.OK) }
                    }
                    continue
                }

                // Traffic arrived although the test did not get through: the server works, but nobody measured its delay
                var isDelayUnknown = false

                fun noteResult(ms: Long) {
                    if (!isActive || !isLiveSession(sessionId)) return
                    // The regular tests are only worth a line when the result changes
                    if (why.isNotEmpty() || (ms > 0L) == hadNoTraffic) VpnEventTimeline.record(
                        kind = if (ms > 0L) VpnEventKind.CHECK else VpnEventKind.WATCHDOG,
                        profileName = settings.profiles.find { it.id == activeProfileId }?.name.orEmpty(),
                        detail = why + if (isDelayUnknown) "the connection works" else if (ms > 0L) "the connection works ($ms ms)" else "no traffic"
                    )
                    hadNoTraffic = ms <= 0L
                }

                suspend fun testLive(): Long {
                    lastLiveCheckAtMs = clock()
                    val ms = OutboundActivity.testing(TrafficRouteTags.MAIN) {
                        VpnServiceRuntimeSupport.probeLiveTunnelDelay(
                            primaryUrl = testUrl,
                            coreGeneration = coreGeneration,
                            extraRetryOnPrimary = isNewSituation,
                            isStillLive = { isActive && isLiveSession(sessionId) }
                        )
                    }
                    val answered = ms > 0L || (!isNewSituation && XrayCoreBridge.hasRecentProxyDownlink())
                    if (!answered && hasNetworkMoved()) return -1L
                    OutboundActivity.onTested(TrafficRouteTags.MAIN, works = answered)
                    isDelayUnknown = ms <= 0L && answered
                    if (!isDelayUnknown) return if (ms > 0L) ms else -1L
                    return settings.profiles.find { it.id == activeProfileId }?.lastRealDelayMs?.takeIf { it > 0L } ?: ASSUMED_DELAY_MS
                }

                suspend fun measureLiveResilient(): Long = testLive().also {
                    if (it <= 0L && hasNetworkMoved()) return@also
                    noteResult(it)
                    // Another server may have gone down together with this one
                    if (it <= 0L) routeRequests.trySend(isNewSituation)
                }

                trackProbeEnter()
                try {
                    if (gate == VpnHealthPolicy.AutoCheckGate.LIVE_ONLY) {
                        // Manual Strict Lock or post-switch cooldown: verify the live tunnel only, never switch now
                        val liveMs = measureLiveResilient()
                        if (liveMs <= 0L && hasNetworkMoved()) {
                            testAgain()
                            continue
                        }
                        // Manual lock stays on its server, but a broken connection to it is made again
                        if (liveMs <= 0L && !settings.switchRule.usesPeriodicCheck) {
                            val locked = settings.profiles.find { it.id == activeProfileId && VpnServerSwitchEngine.isSyncedProfile(it) }
                            val answersMs = locked?.let { probeProfiles(listOf(it), testUrl)[it.id] } ?: VpnServerSwitchEngine.DELAY_UNREACHABLE
                            if (!isActive || !isLiveSession(sessionId)) break
                            if (locked != null && answersMs > 0L && !hasNetworkMoved() && mayRefreshTunnel(locked.id, now, isNewSituation)) {
                                refreshTunnel(sessionId, locked, answersMs)
                                break
                            }
                        }
                        val cooldownEnd = lastAutoSwitchAtMs + VpnHealthPolicy.SWITCH_COOLDOWN_MS
                        if (liveMs > 0L) {
                            deferredFailoverDueAtMs = 0L
                            trafficVerified(isNewSituation)
                        } else if (settings.switchRule.usesPeriodicCheck && lastAutoSwitchAtMs > 0L && cooldownEnd > now) {
                            deferredFailoverDueAtMs = cooldownEnd
                        } else {
                            scheduleRetry()
                        }
                        applySessionHealth(sessionId) {
                            it.copy(
                                lastDelayMs = if (liveMs > 0L) liveMs else it.lastDelayMs,
                                lastAutoCheckMs = now,
                                switchRule = settings.switchRule,
                                health = VpnHealthPolicy.healthForProbe(liveMs)
                            )
                        }
                        // Cooldown live checks also restart the interval instead of repeating every floor interval
                        lastCheckAtMs = now
                        continue
                    }

                    var quickFailedDelay: Long? = null
                    if (gate == VpnHealthPolicy.AutoCheckGate.QUICK_THEN_FULL) {
                        val aliveMs = measureLiveResilient()
                        if (aliveMs > 0L) {
                            deferredFailoverDueAtMs = 0L
                            trafficVerified(isNewSituation)
                            applySessionHealth(sessionId) {
                                it.copy(lastDelayMs = aliveMs, lastAutoCheckMs = now, health = VpnHealth.OK)
                            }
                            continue
                        }
                        quickFailedDelay = aliveMs
                        if (hasNetworkMoved()) {
                            testAgain()
                            continue
                        }
                    }
                    lastCheckAtMs = now

                    val liveDelay = quickFailedDelay ?: measureLiveResilient()
                    val normalizedLive = if (liveDelay > 0L) liveDelay else VpnServerSwitchEngine.DELAY_UNREACHABLE
                    if (normalizedLive > 0L) {
                        deferredFailoverDueAtMs = 0L
                        trafficVerified(isNewSituation)
                    } else if (hasNetworkMoved()) {
                        testAgain()
                        continue
                    }

                    // While the current tunnel is healthy, don't test all servers with the screen off or in battery saver
                    if (pm != null && (!pm.isInteractive || pm.isPowerSaveMode) && normalizedLive > 0L && !ruleChanged) {
                        applySessionHealth(sessionId) {
                            it.copy(
                                lastDelayMs = normalizedLive,
                                lastAutoCheckMs = now,
                                switchRule = settings.switchRule,
                                health = VpnHealth.OK
                            )
                        }
                        continue
                    }

                    val synced = settings.profiles.filter { VpnServerSwitchEngine.isSyncedProfile(it) }
                    val activeProfile = synced.find { it.id == activeProfileId }
                    var effectiveActiveDelay = normalizedLive
                    if (normalizedLive <= 0L && activeProfile != null) {
                        val freshActiveMs = probeProfiles(listOf(activeProfile), testUrl)[activeProfile.id]
                            ?: VpnServerSwitchEngine.DELAY_UNREACHABLE
                        if (hasNetworkMoved()) {
                            testAgain()
                            continue
                        }
                        if (freshActiveMs > 0L) {
                            // A port that opens does not outweigh a tunnel without traffic: once a restart did not help, a
                            // backup takes over
                            val isRealDelay = VpnServerSwitchEngine.isRealDelay(activeProfile.id)
                            if (isRealDelay && !backupReturn.isOnTrial(activeProfile.id)) effectiveActiveDelay = freshActiveMs
                            if (!backupReturn.isOnTrial(activeProfile.id) && (gate == VpnHealthPolicy.AutoCheckGate.QUICK_THEN_FULL ||
                                    settings.switchRule == VpnServerSwitchRule.MANUAL_FAILOVER) &&
                                mayRefreshTunnel(activeProfile.id, now, isNewSituation)
                            ) {
                                val refreshAt = clock()
                                if (!isActive || !isLiveSession(sessionId)) break
                                if (isRealDelay) prefs.updateVpnSettings { cur ->
                                    cur.copy(
                                        profiles = cur.profiles.map { p ->
                                            if (p.id == activeProfile.id) {
                                                p.copy(lastRealDelayMs = freshActiveMs, lastDelayCheckedAtMs = refreshAt)
                                            } else p
                                        }
                                    )
                                }
                                refreshTunnel(sessionId, activeProfile, freshActiveMs)
                                break
                            }
                        }
                    }

                    val experience = ServerMemory.experience(context, clock())
                    val measured = mapOf(activeProfileId to effectiveActiveDelay) + planner.measureOthers(
                        settings, activeProfileId, effectiveActiveDelay, testUrl, experience,
                        mayGoOn = { isActive && isLiveSession(sessionId) && !hasNetworkMoved() }
                    )
                    if (!isActive || !isLiveSession(sessionId)) break
                    if (hasNetworkMoved()) {
                        testAgain()
                        continue
                    }

                    val decision = VpnServerSwitchEngine.evaluateSwitchRule(
                        settings = settings,
                        currentProfileId = activeProfileId,
                        measuredDelaysMs = measured,
                        liveTunnelActive = true,
                        experience = experience
                    )

                    val checkedAt = clock()
                    if (measured.values.none { it > 0L }) {
                        // Every server failed at once: almost certainly our own connectivity, not the fleet. Keep cached
                        // latencies (and the current server) and back off before retrying.
                        if (failedRounds == 0) VpnEventTimeline.record(VpnEventKind.WATCHDOG, detail = "No server answers, trying again by itself")
                        applySessionHealth(sessionId) {
                            it.copy(
                                lastAutoCheckMs = checkedAt,
                                switchRule = settings.switchRule,
                                lastSwitchReason = decision.reason,
                                health = VpnHealth.DEGRADED
                            )
                        }
                        scheduleRetry()
                        continue
                    }
                    if (!isActive || !isLiveSession(sessionId)) break
                    val realDelays = measured.realDelays().filterKeys { !isDelayUnknown || it != activeProfileId }
                    VpnLatencyHistoryStore.recordBatch(context, realDelays, checkedAt)
                    val nextTarget = decision.targetProfile
                    if (decision.shouldSwitch && nextTarget != null && nextTarget.id != activeProfileId) {
                        prefs.updateVpnSettings { cur ->
                            val withDelays = cur.copy(
                                profiles = cur.profiles.map { p ->
                                    val d = realDelays[p.id]
                                    if (d != null) p.copy(lastRealDelayMs = d, lastDelayCheckedAtMs = checkedAt) else p
                                }
                            )
                            // Manual + Failover: the backup is temporary, the user's own choice stays selected
                            if (settings.switchRule == VpnServerSwitchRule.MANUAL_FAILOVER) withDelays
                            else withDelays.copy(
                                activeProfileId = if (cur.activeProfileId == activeProfileId) nextTarget.id else cur.activeProfileId
                            )
                        }
                        if (!isActive || !isLiveSession(sessionId)) break
                        deferredFailoverDueAtMs = 0L
                        lastAutoSwitchAtMs = checkedAt
                        wishAtSwitch = checkedWish
                        SafeLog.i(TAG, "Auto-switching VPN server: ${decision.reason}")
                        onSwitchToProfile(sessionId, nextTarget.id, decision.reason)
                        break
                    } else {
                        prefs.updateVpnSettings { cur ->
                            cur.copy(
                                profiles = cur.profiles.map { p ->
                                    val d = realDelays[p.id]
                                    if (d != null) p.copy(lastRealDelayMs = d, lastDelayCheckedAtMs = checkedAt) else p
                                }
                            )
                        }
                        if (normalizedLive <= 0L && effectiveActiveDelay > 0L && activeProfile != null &&
                            mayRefreshTunnel(activeProfile.id, now, isNewSituation)
                        ) {
                            refreshTunnel(sessionId, activeProfile, effectiveActiveDelay)
                            break
                        }
                        if (normalizedLive <= 0L) scheduleRetry()
                        applySessionHealth(sessionId) {
                            it.copy(
                                lastDelayMs = if (effectiveActiveDelay > 0L) effectiveActiveDelay else it.lastDelayMs,
                                lastAutoCheckMs = checkedAt,
                                switchRule = settings.switchRule,
                                lastSwitchReason = decision.reason,
                                health = VpnHealthPolicy.healthForProbe(normalizedLive)
                            )
                        }
                    }
                } finally {
                    trackProbeExit()
                }
            }
            routeChecks.cancel()
        }
    }

    /**
     * Post-connect end-to-end traffic verification through the live core, for EVERY switch rule.
     * CONNECTED is published with health=VERIFYING; this flips it to OK or DEGRADED.
     */
    fun launchPostConnectHealthCheck(
        sessionId: Long,
        startId: Int,
        profileId: String,
        profileName: String,
        testUrl: String,
        rule: VpnServerSwitchRule,
        coreGeneration: Long
    ): Job = scope.launch {
        val settingsAtStart = (loadSettings ?: { com.opsdeck.app.model.AppContainer.get(context).securityPreferences.loadVpnSettings() })()
        if (VpnHealthPolicy.shouldSkipProxyFailover(profileId) || runsWithoutMainServer(settingsAtStart)) {
            val isOnline = VpnHealthPolicy.shouldSkipProxyFailover(profileId) || isUnderlyingNetworkAvailable()
            applySessionHealth(sessionId) {
                it.copy(lastAutoCheckMs = System.currentTimeMillis(), health = if (isOnline) VpnHealth.OK else VpnHealth.DEGRADED)
            }
            return@launch
        }
        val epoch = networkEpoch()
        trackProbeEnter()
        val delayMs = try {
            OutboundActivity.testing(TrafficRouteTags.MAIN) {
                VpnServiceRuntimeSupport.probePostConnectDelay(testUrl, rule, coreGeneration) {
                    isActive && isLiveSession(sessionId)
                }
            }
        } finally {
            trackProbeExit()
        }
        if (!isActive || !isLiveSession(sessionId)) return@launch
        if (delayMs <= 0L && XrayCoreBridge.hasRecentProxyDownlink()) {
            // Works, but a full line kept the test out: nobody knows the delay, so none is saved
            onTrafficVerified()
            applySessionHealth(sessionId) { it.copy(lastAutoCheckMs = System.currentTimeMillis(), health = VpnHealth.OK) }
            return@launch
        }
        if (delayMs <= 0L && (!isUnderlyingNetworkAvailable() || networkEpoch() != epoch)) {
            // No physical network yet (boot / Always-on before Wi-Fi) or another one: the probe measured our own outage.
            // Stay up as DEGRADED; the network callback wakes the auto-switch loop when a transport appears.
            applySessionHealth(sessionId) { it.copy(lastAutoCheckMs = System.currentTimeMillis(), health = VpnHealth.DEGRADED) }
            return@launch
        }

        val prefs = com.opsdeck.app.model.AppContainer.get(context).securityPreferences
        val checkedAt = System.currentTimeMillis()
        val recorded = if (delayMs > 0L) delayMs else VpnServerSwitchEngine.DELAY_UNREACHABLE
        prefs.updateVpnSettings { cur ->
            cur.copy(
                profiles = cur.profiles.map { p ->
                    if (p.id == profileId) p.copy(lastRealDelayMs = recorded, lastDelayCheckedAtMs = checkedAt) else p
                }
            )
        }
        if (delayMs > 0L) {
            onTrafficVerified()
            applySessionHealth(sessionId) {
                it.copy(lastDelayMs = delayMs, lastAutoCheckMs = checkedAt, health = VpnHealth.OK)
            }
            return@launch
        }

        when (VpnHealthPolicy.actionOnDegraded(rule)) {
            VpnHealthPolicy.DegradedAction.FORCE_FAILOVER_CHECK -> {
                com.opsdeck.app.model.SafeLog.i(TAG, "Post-connect traffic check failed for $profileName; forcing immediate failover check")
                VpnEventTimeline.record(
                    kind = VpnEventKind.WATCHDOG,
                    profileName = profileName,
                    detail = "No traffic after connect — checking failover now"
                )
                applySessionHealth(sessionId) {
                    it.copy(lastAutoCheckMs = checkedAt, health = VpnHealth.DEGRADED)
                }
                onRequestImmediateCheck()
            }
            VpnHealthPolicy.DegradedAction.STAY_DEGRADED -> {
                com.opsdeck.app.model.SafeLog.w(TAG, "Manual Lock post-connect check timed out for $profileName; keeping tunnel active as DEGRADED")
                VpnEventTimeline.record(
                    kind = VpnEventKind.WATCHDOG,
                    profileName = profileName,
                    detail = "Manual Lock: probe timed out — keeping tunnel up"
                )
                applySessionHealth(sessionId) {
                    it.copy(lastAutoCheckMs = checkedAt, health = VpnHealth.DEGRADED)
                }
                // Never switches under Manual Lock; keeps re-checking until traffic is back so the status is true again
                onRequestImmediateCheck()
            }
        }
    }

    companion object {
        private const val TAG = "OpsDeckVpnService"
        /** Shortest time between a failed check and one that turning the screen on starts. */
        const val WAKE_RECHECK_MIN_MS = 5_000L
        /** Turning the screen on tests the tunnel when the last test is older than this. */
        const val WAKE_CHECK_AFTER_MS = 5 * 60_000L
        /** A route that nobody uses is tested this often. The first app that gets no answer asks for a test at once. */
        private const val QUIET_ROUTE_CHECK_MS = 10 * 60_000L
        /** The same without the log of the core, which shows new connections. */
        private const val BLIND_ROUTE_CHECK_MS = 90_000L
        private const val MAX_REFRESHES_WITHOUT_TRAFFIC = 2
        /** Stands for the delay of a server that works and was never measured. */
        private const val ASSUMED_DELAY_MS = 120L
        private const val EXTRA_REFRESH_INTERVAL_MS = 30 * 60_000L
    }
}
