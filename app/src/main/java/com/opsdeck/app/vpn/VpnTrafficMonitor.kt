package com.opsdeck.app.vpn

import android.app.NotificationManager
import android.content.Context
import android.net.TrafficStats
import android.os.PowerManager
import android.os.Process
import com.opsdeck.app.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Coordinates live VPN traffic sampling, screen-off zero-CPU suspension,
 * Xray-core unexpected-exit watchdog recovery, and rate-limited SystemUI notification updates.
 *
 * Extracted from [OpsDeckVpnService] to keep the Android VpnService focused on TUN lifecycle.
 */
internal class VpnTrafficMonitor(
    context: Context,
    private val scope: CoroutineScope,
    private val screenInteractiveFlow: MutableStateFlow<Boolean>,
    private val hasScreenStateReceiver: () -> Boolean,
    private val isLiveSession: (Long) -> Boolean,
    private val updateSessionState: (Long, (VpnRuntimeSnapshot) -> VpnRuntimeSnapshot) -> Boolean,
    private val onWatchdogRecover: (profileId: String) -> Unit,
    /** The core stops again and again: the VPN must not look connected any longer. */
    private val onWatchdogGiveUp: (sessionId: Long) -> Unit = {}
) {
    private val appContext: Context = context.applicationContext ?: context

    @Volatile
    private var coreWatchdogRecoveries: Int = 0

    @Volatile
    private var lastCoreWatchdogRecoveryMs: Long = 0L

    fun resetWatchdogCounters() {
        coreWatchdogRecoveries = 0
        lastCoreWatchdogRecoveryMs = 0L
    }

    /** Returns true when this session ends here, because it is started again or given up. */
    private fun handleCoreDown(sessionId: Long, startedMonoMs: Long, profileId: String, profileName: String, how: String): Boolean {
        val nowMs = monotonicNowMs()
        coreWatchdogRecoveries = countedRecoveries(coreWatchdogRecoveries, sessionMs = nowMs - startedMonoMs)
        val detail = when (coreDownStep(coreWatchdogRecoveries, isCooldownElapsed(lastCoreWatchdogRecoveryMs, nowMs, 60_000L))) {
            CoreDownStep.WAIT -> return false
            CoreDownStep.GIVE_UP -> {
                onWatchdogGiveUp(sessionId)
                "Core stopped$how again after $MAX_CORE_RECOVERIES recoveries. The VPN is off"
            }
            CoreDownStep.RECOVER -> {
                coreWatchdogRecoveries++
                lastCoreWatchdogRecoveryMs = nowMs
                onWatchdogRecover(profileId)
                "Core stopped$how — auto-recovering ($coreWatchdogRecoveries/$MAX_CORE_RECOVERIES)"
            }
        }
        com.opsdeck.app.model.SafeLog.w(TAG, "$detail ($profileName)")
        VpnEventTimeline.record(kind = VpnEventKind.WATCHDOG, profileName = profileName, detail = detail)
        return true
    }

    fun start(
        sessionId: Long,
        profileId: String,
        profileName: String,
        adBlockOn: Boolean,
        lowPower: Boolean,
        updateNotification: Boolean = true,
        hasTunInterface: Boolean = true
    ): Job = scope.launch {
        val uid = Process.myUid()
        val pm = appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val nm = appContext.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        val tracker = VpnTrafficTracker(
            initialUidRx = TrafficStats.getUidRxBytes(uid),
            initialUidTx = TrafficStats.getUidTxBytes(uid),
            initialTotRx = TrafficStats.getTotalRxBytes(),
            initialTotTx = TrafficStats.getTotalTxBytes(),
            initialTimeMs = monotonicNowMs(),
            hasTunInterface = hasTunInterface
        )
        var lastNotifLine = ""
        var lastNotifPushMs = 0L
        // The card of the start shows the routes as chosen
        var lastRouteLines = OpsDeckVpnService.state.value.copy(standIns = emptyList()).runningRouteLines(appContext)
        var consecutiveCoreDownTicks = 0
        var consecutiveIdleTicks = 0
        var lastHadNonZeroRates = true
        var isSpeedInNotification = false
        val sessionStartedMonoMs = monotonicNowMs()
        var sawCoreRunning = XrayCoreBridge.isRunning()

        while (isActive && isLiveSession(sessionId)) {
            // Truly suspend with 0 CPU wakeups while screen is off (resumes immediately on ACTION_SCREEN_ON)
            if (pm != null && !pm.isInteractive) {
                if (hasScreenStateReceiver()) {
                    screenInteractiveFlow.value = false
                    // Re-check after setting false to close any race window with ACTION_SCREEN_ON
                    if (!pm.isInteractive) {
                        screenInteractiveFlow.first { it }
                    } else {
                        screenInteractiveFlow.value = true
                    }
                } else {
                    delay(10_000L)
                }
                if (!isActive || !isLiveSession(sessionId)) break
                if (sawCoreRunning && !XrayCoreBridge.isRunning()) {
                    if (handleCoreDown(sessionId, sessionStartedMonoMs, profileId, profileName, " while screen was off")) break
                }
                consecutiveIdleTicks = 0
                // Drain Xray's reset-on-read counters into the totals (not the rate) before the next sample
                val pending = XrayCoreBridge.queryOutboundTrafficStats(isRecent = false)
                tracker.absorbIntoTotalsOnly(
                    proxyRxDelta = pending.proxyRxBytes,
                    proxyTxDelta = pending.proxyTxBytes,
                    directRxDelta = pending.directRxBytes,
                    directTxDelta = pending.directTxBytes
                )
                tracker.resetBaseline(
                    uidRx = TrafficStats.getUidRxBytes(uid),
                    uidTx = TrafficStats.getUidTxBytes(uid),
                    totRx = TrafficStats.getTotalRxBytes(),
                    totTx = TrafficStats.getTotalTxBytes(),
                    nowMs = monotonicNowMs()
                )
                continue
            }

            val sampleIntervalMs = computeSampleIntervalMs(
                lowPower = lowPower,
                isPowerSaveMode = pm?.isPowerSaveMode == true,
                consecutiveIdleTicks = consecutiveIdleTicks
            )
            delay(sampleIntervalMs)
            if (!isActive || !isLiveSession(sessionId)) break

            // Dead Xray-core watchdog (zero extra wakeups): auto-recover if core stopped unexpectedly
            if (!XrayCoreBridge.isRunning()) {
                consecutiveCoreDownTicks++
                if (consecutiveCoreDownTicks >= 2 && handleCoreDown(sessionId, sessionStartedMonoMs, profileId, profileName, " unexpectedly")) break
            } else {
                sawCoreRunning = true
                consecutiveCoreDownTicks = 0
            }

            val xrayStats = XrayCoreBridge.queryOutboundTrafficStats()
            val sample = tracker.recordSample(
                nowUidRx = TrafficStats.getUidRxBytes(uid),
                nowUidTx = TrafficStats.getUidTxBytes(uid),
                nowTotRx = TrafficStats.getTotalRxBytes(),
                nowTotTx = TrafficStats.getTotalTxBytes(),
                xrayProxyRxDelta = xrayStats.proxyRxBytes,
                xrayProxyTxDelta = xrayStats.proxyTxBytes,
                xrayDirectRxDelta = xrayStats.directRxBytes,
                xrayDirectTxDelta = xrayStats.directTxBytes,
                nowMs = monotonicNowMs()
            )

            val hasTraffic = sample.proxyRxBytesPerSec > 0L || sample.proxyTxBytesPerSec > 0L ||
                sample.directRxBytesPerSec > 0L || sample.directTxBytesPerSec > 0L
            // An app that waits for a server moves no bytes, and that is when the next sample must not be late
            if (hasTraffic || OutboundActivity.isAnyWaiting()) {
                consecutiveIdleTicks = 0
            } else {
                consecutiveIdleTicks = (consecutiveIdleTicks + 1).coerceAtMost(100)
            }
            val live = OpsDeckVpnService.state.value
            val routeLines = live.runningRouteLines(appContext)
            // Another server stands in, or the chosen one is back: shown at once, also without the speed
            val routesChanged = routeLines != lastRouteLines
            // Skip redundant StateFlow snapshot allocation and NotificationManager payload work on steady 0 B/s ticks
            if (!hasTraffic && !lastHadNonZeroRates && !routesChanged && (!updateNotification || lastNotifLine.isNotEmpty())) {
                continue
            }
            // A notification that still shows a speed needs one more update once its time limit is over
            lastHadNonZeroRates = hasTraffic || isSpeedInNotification

            val applied = updateSessionState(sessionId) {
                it.copy(
                    proxyRxBytesPerSec = sample.proxyRxBytesPerSec,
                    proxyTxBytesPerSec = sample.proxyTxBytesPerSec,
                    directRxBytesPerSec = sample.directRxBytesPerSec,
                    directTxBytesPerSec = sample.directTxBytesPerSec,
                    proxyTotalRxBytes = sample.proxyTotalRxBytes,
                    proxyTotalTxBytes = sample.proxyTotalTxBytes,
                    directTotalRxBytes = sample.directTotalRxBytes,
                    directTotalTxBytes = sample.directTotalTxBytes
                )
            }
            if (!applied) break

            val payload = VpnServiceRuntimeSupport.buildTrafficNotificationPayload(
                sample = sample,
                withoutVpn = appContext.getString(R.string.vpn_route_direct)
            )
            val nowNotifMs = monotonicNowMs()
            // Each update redraws the notification shade; the in-app numbers stay live
            val notifIntervalMs = notificationIntervalMs(pm?.isPowerSaveMode == true)
            val isSpeedDue = updateNotification && payload.notifKey != lastNotifLine && isCooldownElapsed(lastNotifPushMs, nowNotifMs, notifIntervalMs)
            if (nm != null && (isSpeedDue || routesChanged)) {
                lastRouteLines = routeLines
                lastNotifLine = payload.notifKey
                lastNotifPushMs = nowNotifMs
                isSpeedInNotification = updateNotification && hasTraffic
                runCatching {
                    nm.notify(
                        VpnNotificationFactory.NOTIFICATION_ID,
                        VpnNotificationFactory.buildForegroundNotification(
                            context = appContext,
                            profileName = profileName,
                            adBlockOn = adBlockOn,
                            carriesOnly = live.carriesOnly,
                            routeLines = routeLines,
                            speed = payload.takeIf { updateNotification }
                        )
                    )
                }
            }
        }
    }

    companion object {
        private const val TAG = "OpsDeckVpnService"
        private const val MAX_CORE_RECOVERIES = 3

        private const val STABLE_SESSION_MS = 300_000L

        /** Only stops soon after each other count: a few in one night, each after hours, are repaired every time. */
        internal fun countedRecoveries(recoveries: Int, sessionMs: Long): Int = if (sessionMs >= STABLE_SESSION_MS) 0 else recoveries

        internal enum class CoreDownStep { WAIT, RECOVER, GIVE_UP }

        internal fun coreDownStep(recoveries: Int, isCooldownOver: Boolean): CoreDownStep = when {
            recoveries >= MAX_CORE_RECOVERIES -> CoreDownStep.GIVE_UP
            isCooldownOver -> CoreDownStep.RECOVER
            else -> CoreDownStep.WAIT
        }

        internal fun monotonicNowMs(): Long = System.nanoTime() / 1_000_000L

        internal fun isCooldownElapsed(lastMonoMs: Long, nowMonoMs: Long, cooldownMs: Long): Boolean =
            lastMonoMs <= 0L || (nowMonoMs - lastMonoMs) >= cooldownMs

        internal fun notificationIntervalMs(isPowerSaveMode: Boolean): Long = if (isPowerSaveMode) 30_000L else 10_000L

        internal fun computeSampleIntervalMs(
            lowPower: Boolean,
            isPowerSaveMode: Boolean,
            consecutiveIdleTicks: Int
        ): Long {
            val eco = lowPower || isPowerSaveMode
            return if (consecutiveIdleTicks >= 3) {
                if (eco) 15_000L else 10_000L
            } else {
                if (eco) 5_000L else 3_000L
            }
        }
    }
}
