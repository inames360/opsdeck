package com.opsdeck.app.vpn

import android.content.Context
import android.os.PowerManager
import com.opsdeck.app.model.AppContainer
import com.opsdeck.app.model.SafeLog
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Checks one connection until it ends. Each round waits for a reason to look, tests the tunnel, and then stays, connects
 * again or moves to another server. What outlives a connection is in [owner].
 *
 * The steps return false when the loop is over, because the connection ended or another one was asked for.
 */
internal class VpnCheckLoop(
    private val owner: VpnAutoSwitchCoordinator,
    private val serverId: String,
    private val sessionId: Long,
    private val coreGeneration: Long
) {
    /** One look at the connection. */
    private inner class Round(
        val settings: VpnSettings,
        val now: Long,
        val networkEpoch: Long,
        val gate: VpnHealthPolicy.AutoCheckGate,
        /** The phone has another network or was woken up. */
        val isNewSituation: Boolean,
        val ruleChanged: Boolean,
        /** Why it looks, for the timeline; empty for the regular checks. */
        val why: String
    ) {
        val testUrl = settings.probeTestUrl.ifBlank { VpnServerSwitchEngine.DEFAULT_PROBE_URL }

        /** Traffic arrived although the test did not get through: the server works, but nobody measured its delay. */
        var isDelayUnknown = false

        /** The network changed during the tests, so they say nothing about the servers. */
        fun hasNetworkMoved() = owner.networkEpoch() != networkEpoch
    }

    /** What ended the wait. [isWakeCheck]: the phone is used again after a longer pause. */
    private class Wake(val isWakeCheck: Boolean = false, val pausedMs: Long = 0L)

    private lateinit var work: Job
    private val prefs by lazy { AppContainer.get(owner.context).securityPreferences }
    private val power = owner.context.getSystemService(Context.POWER_SERVICE) as? PowerManager
    private val isScreenOn: Boolean get() = power?.isInteractive ?: true
    private val isSavingPower: Boolean get() = power?.isPowerSaveMode == true
    private val routeRequests = Channel<Boolean>(Channel.CONFLATED)
    private val isStallReported = AtomicBoolean(false)

    private var failedRounds = 0
    private var hadNoTraffic = false

    /** When the last check found no traffic; 0 = nothing to retry. Retries do not wait for the user's interval. */
    private var retryFromMs = 0L
    private var lastCheckAtMs = owner.clock()
    private var lastLiveCheckAtMs = owner.clock()

    /** When a failover-rule live check fails inside the post-switch cooldown, re-run FULL once cooldown ends. */
    private var deferredFailoverDueAtMs = 0L
    private var checkedWish = owner.wishAtSwitch ?: owner.wishOf(owner.readSettings())

    private fun isCurrent(): Boolean = work.isActive && owner.isLiveSession(sessionId)

    suspend fun run() = coroutineScope {
        work = coroutineContext.job
        owner.wishAtSwitch = null
        val routeChecks = launch { owner.checkRoutes(serverId, sessionId, routeRequests) }
        val onStall: (String) -> Unit = { tag ->
            if (tag == TrafficRouteTags.MAIN && !owner.runsWithoutMainServer(owner.readSettings())) {
                isStallReported.set(true)
                owner.wakeSignal.trySend(Unit)
            } else {
                routeRequests.trySend(false)
            }
        }
        OutboundActivity.onStall = onStall
        val stopWatchingApps = NewRouteApps.watch(owner.context, owner::readSettings)
        try {
            while (isCurrent() && checkOnce()) Unit
        } finally {
            if (OutboundActivity.onStall === onStall) OutboundActivity.onStall = null
            stopWatchingApps()
            routeChecks.cancel()
        }
    }

    private suspend fun checkOnce(): Boolean {
        // The wait is outside the probe tracker, so workers are not starved meanwhile
        val wake = waitForReason()
        val isStalled = isStallReported.getAndSet(false)
        var epoch = owner.networkEpoch()
        val networkChanged = owner.isNetworkDropDetected()
        if (networkChanged) {
            owner.clearNetworkDropDetected()
            if (!owner.isUnderlyingNetworkAvailable()) return showOffline(owner.clock())
            epoch = letNetworkSettle()
            if (!isCurrent()) return false
            if (!owner.isUnderlyingNetworkAvailable()) return showOffline(owner.clock())
        }
        if (!isCurrent()) return false

        val settings = owner.readSettings()
        val now = owner.clock()
        val isForced = takeForced(now)
        val isCoreGone = coreGeneration > 0L && XrayCoreBridge.currentGeneration() == coreGeneration && !XrayCoreBridge.isRunning()
        if (isCoreGone && owner.isUnderlyingNetworkAvailable()) return recoverCore(settings)
        val isNewSituation = networkChanged || wake.isWakeCheck
        val wish = owner.wishOf(settings)
        val ruleChanged = wish != checkedWish
        checkedWish = wish
        val round = Round(
            settings = settings,
            now = now,
            networkEpoch = epoch,
            gate = gateOf(settings, now, isForced, hasEvent = isNewSituation || isStalled, isCoreGone, ruleChanged),
            isNewSituation = isNewSituation,
            ruleChanged = ruleChanged,
            why = when {
                networkChanged -> "Network changed: "
                wake.isWakeCheck -> "Phone used again after ${wake.pausedMs / 60_000L} min: "
                else -> ""
            }
        )
        if (round.gate == VpnHealthPolicy.AutoCheckGate.SKIP) return useQuietTime(round)
        if (!networkChanged && !round.hasNetworkMoved()) owner.clearNetworkDropDetected()
        return when {
            // No physical network (airplane mode, mid-handover): nothing can pass, but that says nothing about the servers.
            // Don't probe or rewrite their cached latency; the regain callback re-checks.
            !owner.isUnderlyingNetworkAvailable() -> showOffline(now)
            owner.runsWithoutMainServer(settings) -> checkWithoutMainServer(round)
            else -> checkMainServer(round)
        }
    }

    // Waiting

    private fun retryDueAtMs(): Long =
        if (retryFromMs <= 0L) Long.MAX_VALUE else retryFromMs + VpnHealthPolicy.degradedRetryDelayMs(failedRounds, isScreenOn)

    private fun ownServerTestAtMs(settings: VpnSettings): Long = owner.backupReturn.nextTestAtMs(settings, isScreenOn && !isSavingPower)

    /** Returns at once for a forced check, a network change, a new wish, or a retry that is due; else after the interval. */
    private suspend fun waitForReason(): Wake {
        val now = owner.clock()
        val settings = owner.readSettings()
        val eventDueAtMs = minOf(
            if (deferredFailoverDueAtMs > 0L) deferredFailoverDueAtMs else Long.MAX_VALUE,
            retryDueAtMs(),
            ownServerTestAtMs(settings)
        )
        val hasReason = owner.forceCheckRequested.get() || isStallReported.get() || owner.isNetworkDropDetected() ||
            now >= eventDueAtMs || owner.wishOf(settings) != checkedWish
        if (hasReason) return Wake()

        val baseSleepMs = VpnHealthPolicy.computeNextAutoSwitchSleepMs(
            rule = settings.switchRule,
            mode = VpnAutoCheckInterval.fromMinutes(settings.autoCheckIntervalMinutes),
            intervalMinutes = settings.autoCheckIntervalMinutes,
            nowMs = now,
            lastCheckAtMs = lastCheckAtMs,
            isScreenInteractive = isScreenOn,
            isPowerSaveOrDoze = isSavingPower || power?.isDeviceIdleMode == true
        )
        val sleepMs = if (eventDueAtMs == Long.MAX_VALUE) baseSleepMs
        else (eventDueAtMs - now).coerceAtLeast(1_000L).let { if (baseSleepMs == null) it else minOf(baseSleepMs, it) }
        val wasWoken = if (sleepMs == null) {
            owner.wakeSignal.receive()
            true
        } else {
            withTimeoutOrNull(sleepMs) { owner.wakeSignal.receive() } != null
        }
        // Someone looks at the phone during an outage: check now instead of at the end of the wait
        if (wasWoken && retryFromMs > 0L && isScreenOn && owner.clock() - retryFromMs >= VpnAutoSwitchCoordinator.WAKE_RECHECK_MIN_MS) testAgain()
        // Nothing reports a server that stopped or a tunnel that broke while the phone slept, so look once when it is
        // used again, whatever the interval is
        val pausedMs = owner.clock() - lastLiveCheckAtMs
        val isWakeCheck = wasWoken && !isStallReported.get() && isScreenOn && pausedMs >= VpnAutoSwitchCoordinator.WAKE_CHECK_AFTER_MS
        return Wake(isWakeCheck, pausedMs)
    }

    /** Gives the new transport (Wi-Fi <-> 4G/5G) time to settle and validate before a test. Returns its number. */
    private suspend fun letNetworkSettle(): Long {
        delay(2_500L)
        if (owner.isNetworkDropDetected()) {
            owner.clearNetworkDropDetected()
            delay(2_000L)
        }
        val epoch = owner.networkEpoch()
        var waitSteps = 0
        while (waitSteps < 3 && isCurrent() && owner.isUnderlyingNetworkAvailable() && !owner.isUnderlyingNetworkValidated()) {
            delay(500L)
            waitSteps++
        }
        return epoch
    }

    // What to do in this round

    /** Someone asked for a check now, or one that was put off is due. */
    private fun takeForced(now: Long): Boolean {
        val isDeferredDue = deferredFailoverDueAtMs > 0L && now >= deferredFailoverDueAtMs
        if (isDeferredDue) deferredFailoverDueAtMs = 0L
        val isRetryDue = now >= retryDueAtMs()
        // Re-armed by the check itself when there is still no traffic; without a network the regain callback re-checks
        if (isRetryDue) retryFromMs = 0L
        return owner.forceCheckRequested.getAndSet(false) || isDeferredDue || isRetryDue
    }

    private fun gateOf(
        settings: VpnSettings,
        now: Long,
        isForced: Boolean,
        hasEvent: Boolean,
        isCoreGone: Boolean,
        ruleChanged: Boolean
    ): VpnHealthPolicy.AutoCheckGate {
        val mode = VpnAutoCheckInterval.fromMinutes(settings.autoCheckIntervalMinutes)
        return VpnHealthPolicy.gateAutoCheck(
            rule = settings.switchRule,
            mode = mode,
            forced = isForced,
            networkChanged = hasEvent,
            coreStopped = isCoreGone || (mode.isOnDisconnectOnly && !XrayCoreBridge.isRunning()),
            nowMs = now,
            lastCheckAtMs = lastCheckAtMs,
            intervalMs = settings.autoCheckIntervalMinutes.coerceAtLeast(1) * 60_000L,
            lastAutoSwitchAtMs = if (owner.backupReturn.isOnTrial(serverId)) 0L else owner.lastAutoSwitchAtMs,
            ruleChanged = ruleChanged
        )
    }

    private fun recoverCore(settings: VpnSettings): Boolean {
        VpnEventTimeline.record(
            kind = VpnEventKind.WATCHDOG,
            profileName = settings.profiles.find { it.id == serverId }?.name ?: serverId,
            detail = "Core stopped while idle — recovering current server"
        )
        owner.onSwitchToProfile(sessionId, serverId, "")
        return false
    }

    /** Nothing to test now. The user's own server may be due for one, while a backup runs. */
    private suspend fun useQuietTime(round: Round): Boolean {
        val settings = round.settings
        if (owner.currentSwitchRule() != settings.switchRule) owner.updateSessionState(sessionId) { it.copy(switchRule = settings.switchRule) }
        return round.now < ownServerTestAtMs(settings) || !owner.returnToOwnServer(sessionId, settings)
    }

    private fun showOffline(atMs: Long): Boolean {
        owner.applySessionHealth(sessionId) { it.copy(lastAutoCheckMs = atMs, health = VpnHealth.DEGRADED) }
        // Counts as this interval's check: otherwise the loop re-wakes every floor interval until a network appears
        lastCheckAtMs = atMs
        return true
    }

    // What a test found

    private fun testAgain(): Boolean {
        owner.forceCheckRequested.set(true)
        return true
    }

    private fun scheduleRetry() {
        failedRounds = (failedRounds + 1).coerceAtMost(10)
        retryFromMs = owner.clock()
    }

    private fun trafficVerified(isNewSituation: Boolean) {
        if (isNewSituation || isScreenOn) routeRequests.trySend(isNewSituation)
        failedRounds = 0
        retryFromMs = 0L
        owner.onTrafficVerified()
    }

    private fun showHealth(settings: VpnSettings, atMs: Long, health: VpnHealth) =
        owner.applySessionHealth(sessionId) { it.copy(lastAutoCheckMs = atMs, switchRule = settings.switchRule, health = health) }

    /**
     * Nothing depends on this server: the routes are checked on their own, and switching would only cut the traffic that
     * goes direct. So this only finds out for the timeline whether the phone is online.
     */
    private suspend fun checkWithoutMainServer(round: Round): Boolean {
        val settings = round.settings
        lastCheckAtMs = round.now
        lastLiveCheckAtMs = round.now
        val failedBefore = failedRounds
        trafficVerified(round.isNewSituation)
        // The timeline otherwise says nothing after "Underlying transport lost". A route that fails has its own line.
        if (!round.isNewSituation && !hadNoTraffic) {
            showHealth(settings, round.now, VpnHealth.OK)
            return true
        }
        val answer = owner.routeChecker.testDirect()
        if (!isCurrent()) return false
        // The network changed again meanwhile: the next round tests the new one
        if (owner.isNetworkDropDetected()) {
            if (hadNoTraffic) failedRounds = failedBefore
            return true
        }
        if (answer == RouteAnswer.NOT_IN_TUNNEL) {
            hadNoTraffic = false
            showHealth(settings, owner.clock(), VpnHealth.OK)
            return true
        }
        val works = answer == RouteAnswer.OK
        if (round.why.isNotEmpty() || works == hadNoTraffic) VpnEventTimeline.record(
            kind = if (works) VpnEventKind.CHECK else VpnEventKind.WATCHDOG,
            detail = round.why + if (works) "direct traffic works" else "no direct traffic"
        )
        hadNoTraffic = !works
        showHealth(settings, owner.clock(), if (works) VpnHealth.OK else VpnHealth.DEGRADED)
        if (!works) {
            failedRounds = failedBefore
            scheduleRetry()
        }
        return true
    }

    private suspend fun checkMainServer(round: Round): Boolean {
        owner.trackProbeEnter()
        try {
            return if (round.gate == VpnHealthPolicy.AutoCheckGate.LIVE_ONLY) checkLiveOnly(round) else checkFully(round)
        } finally {
            owner.trackProbeExit()
        }
    }

    /** The delay through the running tunnel, or -1 when nothing gets through. */
    private suspend fun testLive(round: Round): Long {
        lastLiveCheckAtMs = owner.clock()
        val ms = OutboundActivity.testing(TrafficRouteTags.MAIN) {
            VpnServiceRuntimeSupport.probeLiveTunnelDelay(
                primaryUrl = round.testUrl,
                coreGeneration = coreGeneration,
                extraRetryOnPrimary = round.isNewSituation,
                isStillLive = ::isCurrent
            )
        }
        val answered = ms > 0L || (!round.isNewSituation && XrayCoreBridge.hasRecentProxyDownlink())
        if (!answered && round.hasNetworkMoved()) return -1L
        OutboundActivity.onTested(TrafficRouteTags.MAIN, works = answered)
        round.isDelayUnknown = ms <= 0L && answered
        val delayMs = when {
            ms > 0L -> ms
            answered -> round.settings.profiles.find { it.id == serverId }?.lastRealDelayMs?.takeIf { it > 0L } ?: VpnAutoSwitchCoordinator.ASSUMED_DELAY_MS
            else -> -1L
        }
        noteResult(round, delayMs)
        // Another server may have gone down together with this one
        if (delayMs <= 0L) routeRequests.trySend(round.isNewSituation)
        return delayMs
    }

    private fun noteResult(round: Round, ms: Long) {
        if (!isCurrent()) return
        // The regular tests are only worth a line when the result changes
        if (round.why.isNotEmpty() || (ms > 0L) == hadNoTraffic) VpnEventTimeline.record(
            kind = if (ms > 0L) VpnEventKind.CHECK else VpnEventKind.WATCHDOG,
            profileName = round.settings.profiles.find { it.id == serverId }?.name.orEmpty(),
            detail = round.why + if (round.isDelayUnknown) "the connection works" else if (ms > 0L) "the connection works ($ms ms)" else "no traffic"
        )
        hadNoTraffic = ms <= 0L
    }

    /** Manual Strict Lock or post-switch cooldown: verifies the live tunnel only, never switches now. */
    private suspend fun checkLiveOnly(round: Round): Boolean {
        val settings = round.settings
        val liveMs = testLive(round)
        if (liveMs <= 0L && round.hasNetworkMoved()) return testAgain()
        // Manual lock stays on its server, but a broken connection to it is made again
        if (liveMs <= 0L && !settings.switchRule.usesPeriodicCheck) {
            val locked = settings.profiles.find { it.id == serverId && VpnServerSwitchEngine.isSyncedProfile(it) }
            val answersMs = locked?.let { owner.probeProfiles(listOf(it), round.testUrl)[it.id] } ?: VpnServerSwitchEngine.DELAY_UNREACHABLE
            if (!isCurrent()) return false
            if (locked != null && answersMs > 0L && !round.hasNetworkMoved() && owner.mayRefreshTunnel(locked.id, round.now, round.isNewSituation)) {
                owner.refreshTunnel(sessionId, locked, answersMs)
                return false
            }
        }
        val cooldownEnd = owner.lastAutoSwitchAtMs + VpnHealthPolicy.SWITCH_COOLDOWN_MS
        when {
            liveMs > 0L -> {
                deferredFailoverDueAtMs = 0L
                trafficVerified(round.isNewSituation)
            }
            settings.switchRule.usesPeriodicCheck && owner.lastAutoSwitchAtMs > 0L && cooldownEnd > round.now -> deferredFailoverDueAtMs = cooldownEnd
            else -> scheduleRetry()
        }
        owner.applySessionHealth(sessionId) {
            it.copy(
                lastDelayMs = if (liveMs > 0L) liveMs else it.lastDelayMs,
                lastAutoCheckMs = round.now,
                switchRule = settings.switchRule,
                health = VpnHealthPolicy.healthForProbe(liveMs)
            )
        }
        // Cooldown live checks also restart the interval instead of repeating every floor interval
        lastCheckAtMs = round.now
        return true
    }

    /** Tests the tunnel, then the other servers where the rule or a failure asks for it. */
    private suspend fun checkFully(round: Round): Boolean {
        val settings = round.settings
        val isQuick = round.gate == VpnHealthPolicy.AutoCheckGate.QUICK_THEN_FULL
        if (!isQuick) lastCheckAtMs = round.now
        val liveMs = testLive(round)
        val works = liveMs > 0L
        if (works) {
            deferredFailoverDueAtMs = 0L
            trafficVerified(round.isNewSituation)
        } else if (round.hasNetworkMoved()) {
            return testAgain()
        }
        if (works && isQuick) {
            owner.applySessionHealth(sessionId) { it.copy(lastDelayMs = liveMs, lastAutoCheckMs = round.now, health = VpnHealth.OK) }
            return true
        }
        lastCheckAtMs = round.now
        // While the current tunnel is healthy, don't test all servers with the screen off or in battery saver
        if (works && (!isScreenOn || isSavingPower) && !round.ruleChanged) {
            owner.applySessionHealth(sessionId) {
                it.copy(lastDelayMs = liveMs, lastAutoCheckMs = round.now, switchRule = settings.switchRule, health = VpnHealth.OK)
            }
            return true
        }
        val active = settings.profiles.find { it.id == serverId && VpnServerSwitchEngine.isSyncedProfile(it) }
        val freshMs = if (works || active == null) 0L
        else owner.probeProfiles(listOf(active), round.testUrl)[active.id] ?: VpnServerSwitchEngine.DELAY_UNREACHABLE
        if (!works && active != null && round.hasNetworkMoved()) return testAgain()
        if (active == null || freshMs <= 0L) return compareServers(round, active, liveMs, if (works) liveMs else VpnServerSwitchEngine.DELAY_UNREACHABLE)

        // A port that opens does not outweigh a tunnel without traffic: once a restart did not help, a backup takes over
        val isRealDelay = VpnServerSwitchEngine.isRealDelay(active.id)
        val isOnTrial = owner.backupReturn.isOnTrial(active.id)
        if (!isOnTrial && (isQuick || settings.switchRule == VpnServerSwitchRule.MANUAL_FAILOVER) &&
            owner.mayRefreshTunnel(active.id, round.now, round.isNewSituation)
        ) {
            val measuredAt = owner.clock()
            if (!isCurrent()) return false
            if (isRealDelay) prefs.updateVpnSettings { it.withDelays(mapOf(active.id to freshMs), measuredAt) }
            owner.refreshTunnel(sessionId, active, freshMs)
            return false
        }
        return compareServers(round, active, liveMs, if (isRealDelay && !isOnTrial) freshMs else VpnServerSwitchEngine.DELAY_UNREACHABLE)
    }

    /** [liveMs]: through the running tunnel. [activeMs]: what counts for the server in use when it is compared. */
    private suspend fun compareServers(round: Round, active: VpnProfile?, liveMs: Long, activeMs: Long): Boolean {
        val settings = round.settings
        val experience = ServerMemory.experience(owner.context, owner.clock())
        val measured = mapOf(serverId to activeMs) + owner.planner.measureOthers(
            settings, serverId, activeMs, round.testUrl, experience,
            mayGoOn = { isCurrent() && !round.hasNetworkMoved() }
        )
        if (!isCurrent()) return false
        if (round.hasNetworkMoved()) return testAgain()
        val decision = VpnServerSwitchEngine.evaluateSwitchRule(
            settings = settings,
            currentProfileId = serverId,
            measuredDelaysMs = measured,
            liveTunnelActive = true,
            experience = experience
        )
        val checkedAt = owner.clock()
        if (measured.values.none { it > 0L }) {
            // Every server failed at once: almost certainly our own connectivity, not the fleet. Keep cached latencies (and
            // the current server) and back off before retrying.
            if (failedRounds == 0) VpnEventTimeline.record(VpnEventKind.WATCHDOG, detail = "No server answers, trying again by itself")
            owner.applySessionHealth(sessionId) {
                it.copy(lastAutoCheckMs = checkedAt, switchRule = settings.switchRule, lastSwitchReason = decision.reason, health = VpnHealth.DEGRADED)
            }
            scheduleRetry()
            return true
        }
        val realDelays = owner.realDelays(measured).filterKeys { !round.isDelayUnknown || it != serverId }
        VpnLatencyHistoryStore.recordBatch(owner.context, realDelays, checkedAt)
        val target = decision.targetProfile
        if (decision.shouldSwitch && target != null && target.id != serverId) return moveTo(target, decision.reason, realDelays, checkedAt, settings)

        prefs.updateVpnSettings { it.withDelays(realDelays, checkedAt) }
        if (liveMs <= 0L && activeMs > 0L && active != null && owner.mayRefreshTunnel(active.id, round.now, round.isNewSituation)) {
            owner.refreshTunnel(sessionId, active, activeMs)
            return false
        }
        if (liveMs <= 0L) scheduleRetry()
        owner.applySessionHealth(sessionId) {
            it.copy(
                lastDelayMs = if (activeMs > 0L) activeMs else it.lastDelayMs,
                lastAutoCheckMs = checkedAt,
                switchRule = settings.switchRule,
                lastSwitchReason = decision.reason,
                health = VpnHealthPolicy.healthForProbe(liveMs)
            )
        }
        return true
    }

    private fun moveTo(target: VpnProfile, reason: String, delays: Map<String, Long>, checkedAt: Long, settings: VpnSettings): Boolean {
        prefs.updateVpnSettings { cur ->
            val updated = cur.withDelays(delays, checkedAt)
            // Manual + Failover: the backup is temporary, the user's own choice stays selected
            if (settings.switchRule == VpnServerSwitchRule.MANUAL_FAILOVER || cur.activeProfileId != serverId) updated
            else updated.copy(activeProfileId = target.id)
        }
        if (!isCurrent()) return false
        deferredFailoverDueAtMs = 0L
        owner.lastAutoSwitchAtMs = checkedAt
        owner.wishAtSwitch = checkedWish
        SafeLog.i(TAG, "Auto-switching VPN server: $reason")
        owner.onSwitchToProfile(sessionId, target.id, reason)
        return false
    }

    private fun VpnSettings.withDelays(delays: Map<String, Long>, atMs: Long): VpnSettings = copy(
        profiles = profiles.map { server -> delays[server.id]?.let { server.copy(lastRealDelayMs = it, lastDelayCheckedAtMs = atMs) } ?: server }
    )

    private companion object {
        const val TAG = "OpsDeckVpnService"
    }
}
