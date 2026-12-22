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
    private val currentSwitchRule: () -> VpnServerSwitchRule,
    private val isLiveSession: (Long) -> Boolean,
    private val updateSessionState: (Long, (VpnRuntimeSnapshot) -> VpnRuntimeSnapshot) -> Boolean,
    private val applySessionHealth: (Long, (VpnRuntimeSnapshot) -> VpnRuntimeSnapshot) -> Unit,
    private val trackProbeEnter: () -> Unit,
    private val trackProbeExit: () -> Unit,
    private val onRequestImmediateCheck: () -> Unit,
    private val onSwitchToProfile: (sessionId: Long, targetProfileId: String, reason: String) -> Unit,
    private val onManualLockUnreachable: suspend (sessionId: Long, startId: Int, profileName: String, checkedAt: Long) -> Unit,
    /** Wall clock for interval bookkeeping (injectable so the loop can run on virtual time in tests). */
    private val clock: () -> Long = System::currentTimeMillis,
    /** Settings source; defaults to the app's SecurityPreferences. */
    private val loadSettings: (() -> VpnSettings)? = null
) {

    @Volatile
    internal var lastAutoSwitchAtMs: Long = 0L

    fun launchAutoSwitchLoop(
        activeProfileId: String,
        sessionId: Long,
        coreGeneration: Long
    ): Job {
        forceCheckRequested.set(false)
        if (VpnHealthPolicy.shouldSkipProxyFailover(activeProfileId)) {
            return kotlinx.coroutines.Job().apply { complete() }
        }
        return scope.launch {
            var consecutiveAllDown = 0
            val prefs by lazy { com.opsdeck.app.model.AppContainer.get(context).securityPreferences }
            val readSettings: () -> VpnSettings = loadSettings ?: { prefs.loadVpnSettings() }
            val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
            var lastCheckAtMs = clock()
            // All-servers-down backoff runs here, outside the probe tracker, so workers are not starved meanwhile
            var pendingBackoffMs = 0L
            // When a failover-rule live check fails inside the post-switch cooldown, re-run FULL once cooldown ends.
            var deferredFailoverDueAtMs = 0L

            while (isActive && isLiveSession(sessionId)) {
                if (pendingBackoffMs > 0L) {
                    val backoff = pendingBackoffMs
                    pendingBackoffMs = 0L
                    delay(backoff)
                    if (!isActive || !isLiveSession(sessionId)) break
                }
                // Pending forced check / network change / expired deferred failover: skip the interval wait
                val nowWait = clock()
                if (!forceCheckRequested.get() && !isNetworkDropDetected() &&
                    !(deferredFailoverDueAtMs > 0L && nowWait >= deferredFailoverDueAtMs)
                ) {
                    val snapSettings = readSettings()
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
                    val nextSleepMs = if (deferredFailoverDueAtMs > 0L) {
                        val rem = (deferredFailoverDueAtMs - nowWait).coerceAtLeast(1_000L)
                        if (baseSleepMs != null) minOf(baseSleepMs, rem) else rem
                    } else {
                        baseSleepMs
                    }
                    if (nextSleepMs == null) {
                        wakeSignal.receive()
                    } else {
                        withTimeoutOrNull(nextSleepMs) {
                            wakeSignal.receive()
                        }
                    }
                }
                if (isNetworkDropDetected()) {
                    // Brief settle delay after transport loss/regain before probing the replacement path
                    delay(2_000L)
                }
                if (!isActive || !isLiveSession(sessionId)) break

                val settings = readSettings()
                val checkMode = VpnAutoCheckInterval.fromMinutes(settings.autoCheckIntervalMinutes)
                val now = clock()
                val intervalMs = settings.autoCheckIntervalMinutes.coerceAtLeast(1) * 60_000L
                val dueDeferred = deferredFailoverDueAtMs > 0L && now >= deferredFailoverDueAtMs
                if (dueDeferred) deferredFailoverDueAtMs = 0L
                val forced = forceCheckRequested.getAndSet(false) || dueDeferred
                val gate = VpnHealthPolicy.gateAutoCheck(
                    rule = settings.switchRule,
                    mode = checkMode,
                    forced = forced,
                    networkChanged = isNetworkDropDetected(),
                    coreStopped = checkMode.isOnDisconnectOnly && !XrayCoreBridge.isRunning(),
                    nowMs = now,
                    lastCheckAtMs = lastCheckAtMs,
                    intervalMs = intervalMs,
                    lastAutoSwitchAtMs = lastAutoSwitchAtMs
                )
                if (gate == VpnHealthPolicy.AutoCheckGate.SKIP) {
                    if (currentSwitchRule() != settings.switchRule) {
                        updateSessionState(sessionId) { it.copy(switchRule = settings.switchRule) }
                    }
                    continue
                }
                clearNetworkDropDetected()
                val testUrl = settings.probeTestUrl.ifBlank { VpnServerSwitchEngine.DEFAULT_PROBE_URL }

                if (!isUnderlyingNetworkAvailable()) {
                    // No physical network (airplane mode, mid-handover): nothing can pass, but that says nothing about
                    // the servers. Don't probe or rewrite their cached latency; the regain callback re-checks.
                    applySessionHealth(sessionId) { it.copy(lastAutoCheckMs = now, health = VpnHealth.DEGRADED) }
                    // Counts as this interval's check: otherwise the loop re-wakes every floor interval until a network appears
                    lastCheckAtMs = now
                    continue
                }

                trackProbeEnter()
                try {
                    if (gate == VpnHealthPolicy.AutoCheckGate.LIVE_ONLY) {
                        // Manual Strict Lock or post-switch cooldown: verify the live tunnel only, never switch now
                        val liveMs = XrayCoreBridge.measureDelay(testUrl, expectedGeneration = coreGeneration)
                        if (liveMs > 0L) {
                            deferredFailoverDueAtMs = 0L
                        } else if (settings.switchRule.usesPeriodicCheck && lastAutoSwitchAtMs > 0L) {
                            val cooldownEnd = lastAutoSwitchAtMs + VpnHealthPolicy.SWITCH_COOLDOWN_MS
                            if (cooldownEnd > now) deferredFailoverDueAtMs = cooldownEnd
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
                        val aliveMs = XrayCoreBridge.measureDelay(testUrl, expectedGeneration = coreGeneration)
                        if (aliveMs > 0L) {
                            deferredFailoverDueAtMs = 0L
                            applySessionHealth(sessionId) {
                                it.copy(lastDelayMs = aliveMs, lastAutoCheckMs = now, health = VpnHealth.OK)
                            }
                            continue
                        }
                        quickFailedDelay = aliveMs
                    }
                    lastCheckAtMs = now

                    val liveDelay = quickFailedDelay ?: XrayCoreBridge.measureDelay(testUrl, expectedGeneration = coreGeneration)
                    val normalizedLive = if (liveDelay > 0L) liveDelay else VpnServerSwitchEngine.DELAY_UNREACHABLE
                    if (normalizedLive > 0L) deferredFailoverDueAtMs = 0L

                    // When screen is off and current tunnel is still healthy, avoid probing all servers to save battery
                    if (pm != null && !pm.isInteractive && normalizedLive > 0L) {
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

                    val measured = mutableMapOf<String, Long>(activeProfileId to normalizedLive)
                    val synced = settings.profiles.filter { VpnServerSwitchEngine.isSyncedProfile(it) }

                    val candidatesToProbe = when (settings.switchRule) {
                        VpnServerSwitchRule.MANUAL_FAILOVER -> {
                            if (normalizedLive > 0L) emptyList()
                            else synced.filter { it.id != activeProfileId }
                        }
                        VpnServerSwitchRule.COUNTRY_BEST -> {
                            val c = settings.preferredCountryCode.trim().uppercase()
                            synced.filter { it.id != activeProfileId && VpnServerSwitchEngine.inferCountryCode(it) == c }
                        }
                        else -> synced.filter { it.id != activeProfileId }
                    }

                    if (candidatesToProbe.isNotEmpty()) {
                        measured.putAll(
                            VpnServerSwitchEngine.probeProfilesRealDelay(
                                profiles = candidatesToProbe,
                                testUrl = testUrl
                            )
                        )
                    }

                    val decision = VpnServerSwitchEngine.evaluateSwitchRule(
                        settings = settings,
                        currentProfileId = activeProfileId,
                        measuredDelaysMs = measured
                    )

                    val checkedAt = clock()
                    if (measured.values.none { it > 0L }) {
                        // Every server failed at once: almost certainly our own connectivity, not the fleet. Keep cached
                        // latencies (and the current server) and back off before retrying.
                        consecutiveAllDown = (consecutiveAllDown + 1).coerceAtMost(10)
                        applySessionHealth(sessionId) {
                            it.copy(lastAutoCheckMs = checkedAt, switchRule = settings.switchRule, health = VpnHealth.DEGRADED)
                        }
                        pendingBackoffMs = VpnHealthPolicy.allDownBackoffMs(consecutiveAllDown - 1)
                        continue
                    }
                    consecutiveAllDown = 0
                    if (!isActive || !isLiveSession(sessionId)) break
                    VpnLatencyHistoryStore.recordBatch(context, measured, checkedAt)
                    val nextTarget = decision.targetProfile
                    if (decision.shouldSwitch && nextTarget != null && nextTarget.id != activeProfileId) {
                        prefs.updateVpnSettings { cur ->
                            cur.copy(
                                profiles = cur.profiles.map { p ->
                                    val d = measured[p.id]
                                    if (d != null) p.copy(lastRealDelayMs = d, lastDelayCheckedAtMs = checkedAt) else p
                                },
                                activeProfileId = if (cur.activeProfileId == activeProfileId) nextTarget.id else cur.activeProfileId
                            )
                        }
                        if (!isActive || !isLiveSession(sessionId)) break
                        deferredFailoverDueAtMs = 0L
                        lastAutoSwitchAtMs = checkedAt
                        SafeLog.i(TAG, "Auto-switching VPN server: ${decision.reason}")
                        onSwitchToProfile(sessionId, nextTarget.id, decision.reason)
                        break
                    } else {
                        prefs.updateVpnSettings { cur ->
                            cur.copy(
                                profiles = cur.profiles.map { p ->
                                    val d = measured[p.id]
                                    if (d != null) p.copy(lastRealDelayMs = d, lastDelayCheckedAtMs = checkedAt) else p
                                }
                            )
                        }
                        applySessionHealth(sessionId) {
                            it.copy(
                                lastDelayMs = if (normalizedLive > 0L) normalizedLive else it.lastDelayMs,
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
        if (VpnHealthPolicy.shouldSkipProxyFailover(profileId)) {
            applySessionHealth(sessionId) {
                it.copy(lastAutoCheckMs = System.currentTimeMillis(), health = VpnHealth.OK)
            }
            return@launch
        }
        trackProbeEnter()
        val delayMs = try {
            VpnServiceRuntimeSupport.probePostConnectDelay(testUrl, rule, coreGeneration) {
                isActive && isLiveSession(sessionId)
            }
        } finally {
            trackProbeExit()
        }
        if (!isActive || !isLiveSession(sessionId)) return@launch
        if (delayMs <= 0L && !isUnderlyingNetworkAvailable()) {
            // No physical network yet (boot / Always-on before Wi-Fi): the probe measured our own outage.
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
            VpnHealthPolicy.DegradedAction.STOP_WITH_ERROR -> {
                com.opsdeck.app.model.SafeLog.w(TAG, "Manual Lock reachability check failed for $profileName; marking ERROR")
                onManualLockUnreachable(sessionId, startId, profileName, checkedAt)
            }
        }
    }

    companion object {
        private const val TAG = "OpsDeckVpnService"
    }
}
