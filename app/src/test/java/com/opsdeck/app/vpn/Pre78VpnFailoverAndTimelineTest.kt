package com.opsdeck.app.vpn

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class Pre78VpnFailoverAndTimelineTest {

    @Before
    fun setUp() {
        VpnEventTimeline.clear()
    }

    @After
    fun tearDown() {
        VpnEventTimeline.clear()
    }

    @Test
    fun healthPolicyGatesPeriodicSwitchDuringCooldownAndSkipsAdBlockOnlyFailover() {
        val switchAt = 1_000_000L
        val withinCooldown = switchAt + 30_000L
        val afterCooldown = switchAt + VpnHealthPolicy.SWITCH_COOLDOWN_MS + 1_000L

        assertEquals(
            VpnHealthPolicy.AutoCheckGate.LIVE_ONLY,
            VpnHealthPolicy.gateAutoCheck(
                rule = VpnServerSwitchRule.AUTO_BEST_MS,
                mode = VpnAutoCheckInterval.TEN_MIN,
                forced = false,
                networkChanged = false,
                coreStopped = false,
                nowMs = withinCooldown,
                lastCheckAtMs = 0L,
                intervalMs = 600_000L,
                lastAutoSwitchAtMs = switchAt
            )
        )
        assertEquals(
            VpnHealthPolicy.AutoCheckGate.FULL,
            VpnHealthPolicy.gateAutoCheck(
                rule = VpnServerSwitchRule.AUTO_BEST_MS,
                mode = VpnAutoCheckInterval.TEN_MIN,
                forced = false,
                networkChanged = false,
                coreStopped = false,
                nowMs = afterCooldown,
                lastCheckAtMs = 0L,
                intervalMs = 600_000L,
                lastAutoSwitchAtMs = switchAt
            )
        )

        assertTrue(VpnHealthPolicy.shouldSkipProxyFailover(OpsDeckVpnService.PROFILE_ID_ADBLOCK_ONLY))
        assertTrue(VpnHealthPolicy.shouldSkipProxyFailover("node_delta", isAdBlockOnly = true))
        assertFalse(VpnHealthPolicy.shouldSkipProxyFailover("node_delta", isAdBlockOnly = false))
        assertEquals(240_000L, VpnHealthPolicy.allDownBackoffMs(99))
    }

    @Test
    fun switchEngineRespectsSingleProfileAndSmartStickyHysteresis() {
        val single = VpnProfile(
            id = "only",
            name = "Only Node",
            vlessUri = "vless://11111111-2222-3333-4444-555555555555@198.51.100.10:443?security=tls#Only",
            countryCode = "DE"
        )
        val singleSettings = VpnSettings(
            profiles = listOf(single),
            activeProfileId = "only",
            switchRule = VpnServerSwitchRule.MANUAL_FAILOVER
        )
        val singleDecision = VpnServerSwitchEngine.evaluateSwitchRule(
            singleSettings,
            "only",
            mapOf("only" to VpnServerSwitchEngine.DELAY_UNREACHABLE)
        )
        assertFalse(singleDecision.shouldSwitch)

        val second = single.copy(id = "second", name = "Second Node")
        val stickySettings = VpnSettings(
            profiles = listOf(single, second),
            activeProfileId = "only",
            switchRule = VpnServerSwitchRule.SMART_STICKY,
            hysteresisMarginMs = 40
        )
        val jitterDecision = VpnServerSwitchEngine.evaluateSwitchRule(
            stickySettings,
            "only",
            mapOf("only" to 120L, "second" to 95L)
        )
        assertFalse("25ms diff within 40ms hysteresis must not ping-pong", jitterDecision.shouldSwitch)
    }

    @Test
    fun eventTimelineEnforcesCapAssignsUniqueSeqAndRedactsSecrets() {
        repeat(VpnEventTimeline.MAX_EVENTS + 15) { idx ->
            VpnEventTimeline.record(
                kind = VpnEventKind.WATCHDOG,
                profileName = "Node-$idx",
                detail = "probe vless://11111111-2222-3333-4444-555555555555@198.51.100.10:443?token=secret$idx",
                timestampMs = 1_700_000_000_000L
            )
        }
        val events = VpnEventTimeline.events.value
        assertEquals(VpnEventTimeline.MAX_EVENTS, events.size)
        assertEquals(events.size, events.map { it.seq }.distinct().size)
        events.forEach { ev ->
            assertFalse(ev.detail.contains("11111111-2222-3333-4444-555555555555"))
            assertFalse(ev.detail.contains("secret"))
        }
    }

    @Test
    fun latencyHistoryComputeStatsFiltersInvalidSentinels() {
        assertNull(
            VpnLatencyHistoryStore.computeStats(
                listOf(
                    VpnLatencySample(1L, VpnServerSwitchEngine.DELAY_UNTESTED),
                    VpnLatencySample(2L, 0L),
                    VpnLatencySample(3L, -99L)
                )
            )
        )

        val stats = VpnLatencyHistoryStore.computeStats(
            listOf(
                VpnLatencySample(1L, 100L),
                VpnLatencySample(2L, VpnServerSwitchEngine.DELAY_UNTESTED),
                VpnLatencySample(3L, 0L),
                VpnLatencySample(4L, VpnServerSwitchEngine.DELAY_UNREACHABLE),
                VpnLatencySample(5L, 200L)
            )
        )!!
        assertEquals(3, stats.sampleCount)
        assertEquals(2, stats.successCount)
        assertEquals(66, stats.uptimePercent)
        assertEquals(150L, stats.avgMs)
        assertEquals(100L, stats.bestMs)
        assertEquals(200L, stats.latestMs)
    }
}
