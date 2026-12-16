package com.opsdeck.app.work

/**
 * Pure decision logic for battery-aware background worker execution.
 *
 * Tied to the existing `VpnSettings.lowPowerBatteryMode` setting:
 * when `lowPower == false`, periodic intervals and screen-off behavior match pre.9 verbatim.
 */
object FleetSyncBatteryPolicy {

    const val MIN_WORKMANAGER_INTERVAL_MINUTES = 15L
    const val LOW_POWER_MIN_INTERVAL_MINUTES = 60L
    const val DEFAULT_FLEET_MAX_SKIP_AGE_MS = 6L * 3_600_000L
    const val DEFAULT_AI_SSL_MAX_SKIP_AGE_MS = 24L * 3_600_000L

    enum class Decision {
        RUN,
        SKIP_VPN_PROBE_ACTIVE,
        SKIP_SCREEN_OFF_OR_IDLE
    }

    /**
     * Returns the effective periodic WorkManager interval in minutes.
     * The user's stored preference is preserved; when [lowPower] is ON, intervals below 60 min
     * are raised to 60 min.
     */
    fun effectiveIntervalMinutes(userIntervalMinutes: Long, lowPower: Boolean): Long {
        val safeUser = userIntervalMinutes.coerceAtLeast(MIN_WORKMANAGER_INTERVAL_MINUTES)
        return if (lowPower) maxOf(safeUser, LOW_POWER_MIN_INTERVAL_MINUTES) else safeUser
    }

    /**
     * Evaluates whether a periodic background worker round should execute right now.
     *
     * Rules:
     * 1. If [vpnProbeActive] is true, defer so background fleet/SSL probing never competes with a
     *    live VPN auto-check or failover probe.
     * 2. If [lowPower] is false, always run (identical to pre.9 behavior).
     * 3. If the screen is on and the device is not in Doze ([interactive] && ![deviceIdle]), run.
     * 4. Otherwise (screen off or Doze while [lowPower] is ON), skip unless no prior successful
     *    round is recorded (`lastSuccessMs <= 0L`) or the last successful round is at least
     *    [maxSkipAgeMs] old.
     */
    fun evaluate(
        nowMs: Long,
        lastSuccessMs: Long,
        interactive: Boolean,
        deviceIdle: Boolean,
        lowPower: Boolean,
        vpnProbeActive: Boolean,
        maxSkipAgeMs: Long = DEFAULT_FLEET_MAX_SKIP_AGE_MS,
        osPowerSaveMode: Boolean = false
    ): Decision {
        if (vpnProbeActive) return Decision.SKIP_VPN_PROBE_ACTIVE
        if (!lowPower && !osPowerSaveMode) return Decision.RUN
        if (interactive && !deviceIdle) return Decision.RUN
        val ageMs = if (lastSuccessMs > 0L) nowMs - lastSuccessMs else Long.MAX_VALUE
        return if (ageMs >= maxSkipAgeMs) Decision.RUN else Decision.SKIP_SCREEN_OFF_OR_IDLE
    }

    /**
     * Boolean convenience wrapper for callers that only need run/skip.
     */
    fun shouldRun(
        nowMs: Long,
        lastSuccessMs: Long,
        interactive: Boolean,
        deviceIdle: Boolean,
        lowPower: Boolean,
        vpnProbeActive: Boolean,
        maxSkipAgeMs: Long = DEFAULT_FLEET_MAX_SKIP_AGE_MS,
        osPowerSaveMode: Boolean = false
    ): Boolean = evaluate(
        nowMs = nowMs,
        lastSuccessMs = lastSuccessMs,
        interactive = interactive,
        deviceIdle = deviceIdle,
        lowPower = lowPower,
        vpnProbeActive = vpnProbeActive,
        maxSkipAgeMs = maxSkipAgeMs,
        osPowerSaveMode = osPowerSaveMode
    ) == Decision.RUN
}
