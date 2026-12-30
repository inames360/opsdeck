package com.opsdeck.app.vpn

import android.content.Context
import android.os.PowerManager
import com.opsdeck.app.model.SafeLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Coordinates periodic VPN health probing, 6-rule automatic server failover,
 * and post-connect end-to-end reachability verification.
 *
 * Extracted from [OpsDeckVpnService] so health/failover policy execution is isolated
 * from Android VpnService lifecycle and TUN interface management.
 */
internal class VpnAutoSwitchCoordinator(
    internal val context: Context,
    private val scope: CoroutineScope,
    internal val wakeSignal: Channel<Unit>,
    internal val forceCheckRequested: AtomicBoolean,
    internal val isNetworkDropDetected: () -> Boolean,
    internal val clearNetworkDropDetected: () -> Unit,
    internal val isUnderlyingNetworkAvailable: () -> Boolean,
    internal val isUnderlyingNetworkValidated: () -> Boolean = { true },
    internal val currentSwitchRule: () -> VpnServerSwitchRule,
    internal val isLiveSession: (Long) -> Boolean,
    internal val updateSessionState: (Long, (VpnRuntimeSnapshot) -> VpnRuntimeSnapshot) -> Boolean,
    internal val applySessionHealth: (Long, (VpnRuntimeSnapshot) -> VpnRuntimeSnapshot) -> Unit,
    internal val trackProbeEnter: () -> Unit,
    internal val trackProbeExit: () -> Unit,
    private val onRequestImmediateCheck: () -> Unit,
    internal val onSwitchToProfile: (sessionId: Long, targetProfileId: String, reason: String) -> Unit,
    /** Wall clock for interval bookkeeping (injectable so the loop can run on virtual time in tests). */
    internal val clock: () -> Long = System::currentTimeMillis,
    /** Settings source; defaults to the app's SecurityPreferences. */
    private val loadSettings: (() -> VpnSettings)? = null,
    internal val probeProfiles: suspend (List<VpnProfile>, String) -> Map<String, Long> = { list, url ->
        VpnServerSwitchEngine.probeProfilesRealDelay(profiles = list, testUrl = url, activeConnectedProfileId = null)
    },
    testOutbound: (suspend (String) -> RouteAnswer)? = null,
    /** Another value after each change of the network below the VPN: a test that ran meanwhile says nothing about a server. */
    internal val networkEpoch: () -> Long = { 0L },
    probeUntilFirst: suspend (List<VpnProfile>, String) -> Map<String, Long> = probeProfiles
) {
    internal val planner = ServerProbePlanner(clock, probeProfiles, probeUntilFirst)

    private val prefs by lazy { com.opsdeck.app.model.AppContainer.get(context).securityPreferences }

    internal fun readSettings(): VpnSettings = loadSettings?.invoke() ?: prefs.loadVpnSettings()

    internal val routeChecker: VpnRouteChecker = run {
        val saveDelays: (Map<String, Long>) -> Unit = { answers ->
            val at = clock()
            val measured = realDelays(answers)
            prefs.updateVpnSettings { cur ->
                cur.copy(profiles = cur.profiles.map { p -> measured[p.id]?.let { p.copy(lastRealDelayMs = it, lastDelayCheckedAtMs = at) } ?: p })
            }
            ServerMemory.learn(context, measured, at)
        }
        val testServers: suspend (List<VpnProfile>) -> Map<String, Long> = { list ->
            val epoch = networkEpoch()
            val answers = probeProfiles(list, readSettings().probeTestUrl.ifBlank { VpnServerSwitchEngine.DEFAULT_PROBE_URL })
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
            clock, isScreenOn, isUnderlyingNetworkAvailable, ::readSettings, saveDelays, testServers, learnLost = learnLost, experience = experience,
            runningRoutes = { OpsDeckVpnService.runningRoutes }, needsTest = needsTest, onTested = OutboundActivity::onTested,
            screenOnCheckMs = screenOnCheckMs
        )
        else VpnRouteChecker(
            clock, isScreenOn, isUnderlyingNetworkAvailable, ::readSettings, saveDelays, testServers, testOutbound, learnLost = learnLost, experience = experience,
            needsTest = needsTest, onTested = OutboundActivity::onTested,
            screenOnCheckMs = screenOnCheckMs
        )
    }

    private var shownRoutesDown: List<String> = emptyList()

    internal suspend fun checkRoutes(activeProfileId: String, sessionId: Long, requests: Channel<Boolean>) = routeChecker.run(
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

    /** The servers to load next to [main], so that a change to one of them needs no new core. */
    internal fun backupsFor(settings: VpnSettings, main: VpnProfile): List<VpnProfile> =
        MainServerSwitch.backupsFor(settings, main) { planner.likelyNext(settings, main.id, ServerMemory.experience(context, clock())) }

    /** Without the times that only say how fast a port opened. */
    internal fun realDelays(answers: Map<String, Long>) = answers.filterKeys(VpnServerSwitchEngine::isRealDelay)

    @Volatile
    internal var lastAutoSwitchAtMs: Long = 0L

    /** What the user asked for. A change is acted on at once instead of at the next interval. */
    internal data class Wish(val rule: VpnServerSwitchRule, val country: String, val skipHkCn: Boolean)

    /** Both the running tunnel and the settings send nothing to the VPN server in use, see [usesMainServer]. */
    internal fun runsWithoutMainServer(settings: VpnSettings): Boolean =
        OpsDeckVpnService.activeLocalHttpProxy.restDirect && !settings.usesMainServer

    internal fun wishOf(settings: VpnSettings) = Wish(
        rule = settings.switchRule,
        country = if (settings.switchRule.usesCountry) VpnServerSwitchEngine.normalizedPreferredCountry(settings) else "",
        skipHkCn = settings.autoSwitchSkipHkCn
    )

    /** Wish behind a switch this loop started: a change made while the tunnel restarts is seen by the next loop. */
    internal var wishAtSwitch: Wish? = null

    // Outlive a session, because a refresh starts a new one
    private var lastRefreshProfileId: String? = null
    private var lastRefreshAtMs = 0L
    private var refreshesWithoutTraffic = 0
    internal val backupReturn = VpnBackupReturn(clock)

    /**
     * A tunnel that fails while its server answers is restarted once, and once more after the switch cooldown. If the
     * check still fails, restarting does not help (e.g. the user's own rules block the test site) and would only keep
     * cutting connections, so it stops until traffic was seen again. After that [isNewSituation] (another network, or
     * the phone was woken up) allows one more now and then, or the phone could stay offline until the user reconnects.
     */
    internal fun mayRefreshTunnel(profileId: String, nowMs: Long, isNewSituation: Boolean): Boolean {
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

    internal fun onTrafficVerified() {
        refreshesWithoutTraffic = 0
    }

    internal fun refreshTunnel(sessionId: Long, profile: VpnProfile, serverMs: Long) {
        VpnEventTimeline.record(
            kind = VpnEventKind.WATCHDOG,
            profileName = profile.name,
            detail = "No traffic, but the server answers ($serverMs ms): connecting again"
        )
        onSwitchToProfile(sessionId, profile.id, "")
    }

    /** Tests the user's own server while a backup runs, and goes back once it is reliable again. */
    internal suspend fun returnToOwnServer(sessionId: Long, settings: VpnSettings): Boolean {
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
        val latest = readSettings()
        if (!isLiveSession(sessionId) || wishOf(latest) != wishOf(settings) || backupReturn.ownServer(latest)?.id != own.id) return false
        backupReturn.onReturn(own.id)
        wishAtSwitch = wishOf(latest)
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
        return scope.launch { VpnCheckLoop(this@VpnAutoSwitchCoordinator, activeProfileId, sessionId, coreGeneration).run() }
    }

    /**
     * Post-connect end-to-end traffic verification through the live core, for EVERY switch rule.
     * CONNECTED is published with health=VERIFYING; this flips it to OK or DEGRADED.
     */
    fun launchPostConnectHealthCheck(
        sessionId: Long,
        profileId: String,
        profileName: String,
        testUrl: String,
        rule: VpnServerSwitchRule,
        coreGeneration: Long
    ): Job = scope.launch {
        if (VpnHealthPolicy.shouldSkipProxyFailover(profileId) || runsWithoutMainServer(readSettings())) {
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
        const val ASSUMED_DELAY_MS = 120L
        private const val EXTRA_REFRESH_INTERVAL_MS = 30 * 60_000L
    }
}
