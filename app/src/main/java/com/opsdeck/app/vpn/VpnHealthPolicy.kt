package com.opsdeck.app.vpn

/**
 * Pure-JVM policy helpers for VPN traffic health, post-connect verification and auto-check gating.
 * Kept free of Android types so it can be unit tested directly.
 */
internal object VpnHealthPolicy {

    /** What the service does when the post-connect probe through the live core fails. */
    enum class DegradedAction {
        /** Manual Strict Lock: never switch and never drop TUN/core; mark DEGRADED and recover automatically. */
        STAY_DEGRADED,
        /** Failover-capable rules: mark DEGRADED and run the evaluate/switch path immediately. */
        FORCE_FAILOVER_CHECK
    }

    /** What one iteration of the auto-switch loop should do. */
    enum class AutoCheckGate {
        /** Nothing due. */
        SKIP,
        /** Probe the active tunnel only and update health; never switch (Manual Strict Lock). */
        LIVE_ONLY,
        /** Probe the active tunnel; run the full evaluate/switch path only if it is unreachable. */
        QUICK_THEN_FULL,
        /** Run the full evaluate/switch path now. */
        FULL
    }

    fun healthForProbe(delayMs: Long): VpnHealth =
        if (delayMs > 0L) VpnHealth.OK else VpnHealth.DEGRADED

    fun actionOnDegraded(rule: VpnServerSwitchRule): DegradedAction =
        if (rule == VpnServerSwitchRule.MANUAL_STRICT) DegradedAction.STAY_DEGRADED
        else DegradedAction.FORCE_FAILOVER_CHECK

    /** Give underlying network binding a brief settle window before post-connect verification. */
    fun postConnectProbeDelayMs(rule: VpnServerSwitchRule): Long =
        if (rule == VpnServerSwitchRule.MANUAL_STRICT) 1_500L else 2_000L

    /**
     * After an automatic server switch, event-driven checks (failed probe/ping, network change) only verify the live
     * tunnel for this long instead of switching again, so a probe that fails for a structural reason (e.g. a probe
     * URL the core routes to block) can't make the service hop between servers every few seconds.
     */
    const val SWITCH_COOLDOWN_MS = 120_000L

    /**
     * Decides whether the auto-switch loop runs a check now.
     * - [forced] (failed post-connect probe / failed manual Ping) and [networkChanged]
     *   (underlying transport lost or regained) bypass the interval and the check mode.
     * - [ruleChanged] (the user asked for another kind of server) checks at once, also right after a switch.
     * - Otherwise the user's interval / On-Drop / Never setting applies.
     */
    fun gateAutoCheck(
        rule: VpnServerSwitchRule,
        mode: VpnAutoCheckInterval,
        forced: Boolean,
        networkChanged: Boolean,
        coreStopped: Boolean,
        nowMs: Long,
        lastCheckAtMs: Long,
        intervalMs: Long,
        lastAutoSwitchAtMs: Long = 0L,
        ruleChanged: Boolean = false
    ): AutoCheckGate {
        if (!rule.usesPeriodicCheck) {
            return if (forced || networkChanged) AutoCheckGate.LIVE_ONLY else AutoCheckGate.SKIP
        }
        if (ruleChanged) return AutoCheckGate.FULL
        val inSwitchCooldown = lastAutoSwitchAtMs > 0L && nowMs - lastAutoSwitchAtMs in 0L until SWITCH_COOLDOWN_MS
        if (inSwitchCooldown && !coreStopped) {
            return if (forced || networkChanged || (!mode.isNever && !mode.isOnDisconnectOnly && (nowMs < lastCheckAtMs || nowMs - lastCheckAtMs >= intervalMs))) {
                AutoCheckGate.LIVE_ONLY
            } else {
                AutoCheckGate.SKIP
            }
        }
        if (forced) return AutoCheckGate.FULL
        if (networkChanged) return AutoCheckGate.QUICK_THEN_FULL
        if (mode.isNever) return AutoCheckGate.SKIP
        if (mode.isOnDisconnectOnly) return if (coreStopped) AutoCheckGate.FULL else AutoCheckGate.SKIP
        return if (nowMs < lastCheckAtMs || nowMs - lastCheckAtMs >= intervalMs) AutoCheckGate.FULL else AutoCheckGate.SKIP
    }

    /**
     * Computes how long [VpnAutoSwitchCoordinator] should wait on `wakeSignal` before the next
     * periodic health check, or `null` to wait purely event-driven (zero timer wakeups) when
     * periodic checks are disabled (Manual Lock or Auto-Check = Never).
     *
     * Never affects forced checks or network-drop failover, which bypass this wait entirely.
     */
    fun computeNextAutoSwitchSleepMs(
        rule: VpnServerSwitchRule,
        mode: VpnAutoCheckInterval,
        intervalMinutes: Int,
        nowMs: Long,
        lastCheckAtMs: Long,
        isScreenInteractive: Boolean,
        isPowerSaveOrDoze: Boolean = false
    ): Long? {
        if (!rule.usesPeriodicCheck || mode.isNever) return null
        if (mode.isOnDisconnectOnly) {
            return if (isScreenInteractive) 90_000L else 300_000L
        }
        val intervalMs = intervalMinutes.coerceAtLeast(1) * 60_000L
        val remaining = (lastCheckAtMs + intervalMs) - nowMs
        val floorMs = when {
            !isScreenInteractive && isPowerSaveOrDoze -> 300_000L
            !isScreenInteractive -> 120_000L
            else -> 30_000L
        }
        return remaining.coerceIn(floorMs, maxOf(floorMs, intervalMs))
    }

    /** AdBlock-only mode has no proxy outbound, so proxy failover probes are skipped. */
    fun shouldSkipProxyFailover(profileId: String?, isAdBlockOnly: Boolean = false): Boolean =
        isAdBlockOnly || profileId == OpsDeckVpnService.PROFILE_ID_ADBLOCK_ONLY

    /** Backoff delay (capped at 5 min) after consecutive all-servers-unreachable probe rounds. */
    fun allDownBackoffMs(consecutiveAllDown: Int): Long =
        (15_000L shl consecutiveAllDown.coerceIn(0, 4)).coerceAtMost(300_000L)

    /**
     * Wait before checking a tunnel without traffic again, after [failedRounds] failures in a row. Not tied to the
     * user's interval: a short outage must not leave the phone offline for 30 minutes. An outage that lasts through
     * five rounds is checked only every 15 minutes while the screen is off.
     */
    fun degradedRetryDelayMs(failedRounds: Int, isScreenInteractive: Boolean): Long =
        if (!isScreenInteractive && failedRounds > 5) 900_000L else allDownBackoffMs(failedRounds - 1)

    /** True when a loop/job started for [sessionId] may still write into [current]. */
    fun isSameLiveSession(current: VpnRuntimeSnapshot, sessionId: Long): Boolean =
        current.state == VpnConnectionState.CONNECTED && current.sessionId == sessionId

    /** In-app hero title for a given state/health. */
    fun heroTitle(state: VpnConnectionState, health: VpnHealth, isAdBlockOnly: Boolean = false): String = when (state) {
        // Block Ad Only has no VPN server, so it must never read as "Protected"
        VpnConnectionState.CONNECTED -> if (isAdBlockOnly) "Ads only · No VPN" else when (health) {
            VpnHealth.DEGRADED -> "Connected, but no internet"
            VpnHealth.VERIFYING -> "Checking…"
            VpnHealth.OK -> "Protected"
            VpnHealth.UNKNOWN -> "Connected"
        }
        VpnConnectionState.CONNECTING -> "Connecting…"
        VpnConnectionState.ERROR -> "Something went wrong"
        VpnConnectionState.DISCONNECTED -> "Not connected"
    }

    /** Home-screen widget title while CONNECTED. */
    fun widgetConnectedTitle(health: VpnHealth): String = when (health) {
        VpnHealth.DEGRADED -> "VPN on, but no internet"
        VpnHealth.VERIFYING -> "VPN checking…"
        VpnHealth.OK, VpnHealth.UNKNOWN -> "VPN Protected"
    }

    /** Optional suffix appended to compact CONNECTED subtitles (QS tile). */
    fun connectedHealthSuffix(health: VpnHealth): String? = when (health) {
        VpnHealth.DEGRADED -> "No internet"
        VpnHealth.VERIFYING -> "Checking…"
        VpnHealth.OK, VpnHealth.UNKNOWN -> null
    }
}
