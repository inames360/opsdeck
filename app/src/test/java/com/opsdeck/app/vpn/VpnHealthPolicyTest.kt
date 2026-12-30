package com.opsdeck.app.vpn

import com.opsdeck.app.vpn.VpnHealthPolicy.AutoCheckGate
import com.opsdeck.app.vpn.VpnHealthPolicy.DegradedAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VpnHealthPolicyTest {

    private val thirtyMinMs = 30 * 60_000L

    private fun gate(
        rule: VpnServerSwitchRule = VpnServerSwitchRule.MANUAL_FAILOVER,
        mode: VpnAutoCheckInterval = VpnAutoCheckInterval.THIRTY_MIN,
        forced: Boolean = false,
        networkChanged: Boolean = false,
        coreStopped: Boolean = false,
        nowMs: Long = 1_000L,
        lastCheckAtMs: Long = 0L,
        intervalMs: Long = thirtyMinMs
    ) = VpnHealthPolicy.gateAutoCheck(rule, mode, forced, networkChanged, coreStopped, nowMs, lastCheckAtMs, intervalMs)

    @Test
    fun healthForProbe_mapsDelayToOkOrDegraded() {
        assertEquals(VpnHealth.OK, VpnHealthPolicy.healthForProbe(120L))
        assertEquals(VpnHealth.DEGRADED, VpnHealthPolicy.healthForProbe(0L))
        assertEquals(VpnHealth.DEGRADED, VpnHealthPolicy.healthForProbe(-1L))
        assertEquals(VpnHealth.DEGRADED, VpnHealthPolicy.healthForProbe(VpnServerSwitchEngine.DELAY_UNREACHABLE))
    }

    @Test
    fun degradedAction_strictStaysDegradedAllOtherRulesFailOverImmediately() {
        assertEquals(DegradedAction.STAY_DEGRADED, VpnHealthPolicy.actionOnDegraded(VpnServerSwitchRule.MANUAL_STRICT))
        VpnServerSwitchRule.entries.filter { it != VpnServerSwitchRule.MANUAL_STRICT }.forEach { rule ->
            assertEquals(rule.name, DegradedAction.FORCE_FAILOVER_CHECK, VpnHealthPolicy.actionOnDegraded(rule))
        }
    }

    @Test
    fun gate_forcedCheckBypassesIntervalAndCheckMode() {
        // Interval not yet due, but a failed post-connect probe / failed Ping must check now
        assertEquals(AutoCheckGate.FULL, gate(forced = true, nowMs = 1_000L, lastCheckAtMs = 0L))
        assertEquals(AutoCheckGate.FULL, gate(forced = true, mode = VpnAutoCheckInterval.NEVER))
        assertEquals(AutoCheckGate.FULL, gate(forced = true, mode = VpnAutoCheckInterval.ON_DISCONNECT_ONLY))
    }

    @Test
    fun gate_networkChangeForcesQuickCheckInEveryMode() {
        VpnAutoCheckInterval.entries.forEach { mode ->
            assertEquals(mode.name, AutoCheckGate.QUICK_THEN_FULL, gate(mode = mode, networkChanged = true))
        }
    }

    @Test
    fun gate_manualStrictOnlyVerifiesLiveTunnelAndNeverSwitches() {
        val strict = VpnServerSwitchRule.MANUAL_STRICT
        assertEquals(AutoCheckGate.SKIP, gate(rule = strict, nowMs = thirtyMinMs * 10))
        assertEquals(AutoCheckGate.LIVE_ONLY, gate(rule = strict, forced = true))
        assertEquals(AutoCheckGate.LIVE_ONLY, gate(rule = strict, networkChanged = true))
    }

    @Test
    fun gate_periodicRespectsIntervalWhenNothingHappened() {
        assertEquals(AutoCheckGate.SKIP, gate(nowMs = thirtyMinMs - 1, lastCheckAtMs = 0L))
        assertEquals(AutoCheckGate.FULL, gate(nowMs = thirtyMinMs, lastCheckAtMs = 0L))
        assertEquals(AutoCheckGate.SKIP, gate(mode = VpnAutoCheckInterval.NEVER, nowMs = thirtyMinMs * 10))
        assertEquals(AutoCheckGate.SKIP, gate(mode = VpnAutoCheckInterval.ON_DISCONNECT_ONLY, nowMs = thirtyMinMs * 10))
        assertEquals(AutoCheckGate.FULL, gate(mode = VpnAutoCheckInterval.ON_DISCONNECT_ONLY, coreStopped = true))
    }

    @Test
    fun postConnectProbeDelay_givesStrictAndOthersSettleTime() {
        assertEquals(1_500L, VpnHealthPolicy.postConnectProbeDelayMs(VpnServerSwitchRule.MANUAL_STRICT))
        assertTrue(VpnHealthPolicy.postConnectProbeDelayMs(VpnServerSwitchRule.AUTO_BEST_MS) in 1_000L..5_000L)
    }

    @Test
    fun sessionGuard_onlyAcceptsWritesForTheSameConnectedSession() {
        val live = VpnRuntimeSnapshot(state = VpnConnectionState.CONNECTED, sessionId = 7L)
        assertTrue(VpnHealthPolicy.isSameLiveSession(live, 7L))
        assertFalse("stale loop from a previous session", VpnHealthPolicy.isSameLiveSession(live, 6L))
        assertFalse(VpnHealthPolicy.isSameLiveSession(live.copy(state = VpnConnectionState.DISCONNECTED), 7L))
        assertFalse(VpnHealthPolicy.isSameLiveSession(live.copy(state = VpnConnectionState.ERROR), 7L))
        assertFalse(VpnHealthPolicy.isSameLiveSession(live.copy(state = VpnConnectionState.CONNECTING), 7L))
    }

    @Test
    fun snapshotDefaults_healthUnknownAndSessionZero() {
        val snap = VpnRuntimeSnapshot()
        assertEquals(VpnHealth.UNKNOWN, snap.health)
        assertEquals(0L, snap.sessionId)
    }

    @Test
    fun heroTitle_onlySaysProtectedOnceTrafficIsVerified() {
        val c = VpnConnectionState.CONNECTED
        assertEquals("Protected", VpnHealthPolicy.heroTitle(c, VpnHealth.OK))
        assertEquals("Ads only · No VPN", VpnHealthPolicy.heroTitle(c, VpnHealth.OK, isAdBlockOnly = true))
        assertEquals("Checking…", VpnHealthPolicy.heroTitle(c, VpnHealth.VERIFYING))
        assertEquals("Connected, but no internet", VpnHealthPolicy.heroTitle(c, VpnHealth.DEGRADED))
        assertEquals("Connected", VpnHealthPolicy.heroTitle(c, VpnHealth.UNKNOWN))
        assertEquals("Something went wrong", VpnHealthPolicy.heroTitle(VpnConnectionState.ERROR, VpnHealth.DEGRADED))
        assertEquals("Not connected", VpnHealthPolicy.heroTitle(VpnConnectionState.DISCONNECTED, VpnHealth.OK))
    }

    @Test
    fun widgetAndTile_renderDegradedHealth() {
        val degraded = VpnRuntimeSnapshot(
            state = VpnConnectionState.CONNECTED,
            activeProfileName = "🇩🇪 NL Amsterdam · delta (REALITY)",
            lastDelayMs = 112L,
            health = VpnHealth.DEGRADED
        )
        assertEquals(
            "VPN on, but no internet" to "delta (REALITY) · 112ms",
            VpnStatusWidgetProvider.formatWidgetStatus(degraded, "")
        )
        assertEquals("delta (REALITY) · No internet", VpnQuickSettingsTileService.formatTileSubtitle(degraded, ""))

        val ok = degraded.copy(health = VpnHealth.OK)
        assertEquals("VPN Protected", VpnStatusWidgetProvider.formatWidgetStatus(ok, "").first)
        assertEquals("delta (REALITY) · 112ms", VpnQuickSettingsTileService.formatTileSubtitle(ok, ""))
        assertNull(VpnHealthPolicy.connectedHealthSuffix(VpnHealth.OK))
    }

    @Test
    fun `event-driven checks only verify the live tunnel during the post-switch cooldown`() {
        val now = 10_000_000L
        val justSwitched = now - 30_000L
        fun gateAt(forced: Boolean, networkChanged: Boolean, lastSwitch: Long) = VpnHealthPolicy.gateAutoCheck(
            rule = VpnServerSwitchRule.MANUAL_FAILOVER,
            mode = VpnAutoCheckInterval.THIRTY_MIN,
            forced = forced,
            networkChanged = networkChanged,
            coreStopped = false,
            nowMs = now,
            lastCheckAtMs = now,
            intervalMs = 30 * 60_000L,
            lastAutoSwitchAtMs = lastSwitch
        )
        assertEquals(AutoCheckGate.LIVE_ONLY, gateAt(forced = true, networkChanged = false, lastSwitch = justSwitched))
        assertEquals(AutoCheckGate.LIVE_ONLY, gateAt(forced = false, networkChanged = true, lastSwitch = justSwitched))
        val longAgo = now - VpnHealthPolicy.SWITCH_COOLDOWN_MS - 1
        assertEquals(AutoCheckGate.FULL, gateAt(forced = true, networkChanged = false, lastSwitch = longAgo))
        assertEquals(AutoCheckGate.QUICK_THEN_FULL, gateAt(forced = false, networkChanged = true, lastSwitch = longAgo))
        assertEquals(AutoCheckGate.FULL, gateAt(forced = true, networkChanged = false, lastSwitch = 0L))
    }
}
