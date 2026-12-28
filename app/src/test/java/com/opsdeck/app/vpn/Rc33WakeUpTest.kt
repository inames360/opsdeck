package com.opsdeck.app.vpn

import android.content.Context
import android.os.PowerManager
import androidx.test.core.app.ApplicationProvider
import com.opsdeck.app.model.AppContainer
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/** 1.0.0-rc.33: after a night of sleep the tunnel is tested when the phone is used again. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class Rc33WakeUpTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val power = ctx.getSystemService(Context.POWER_SERVICE) as PowerManager
    private val base = 1_700_000_000_000L
    private val night = 8 * 3_600_000L

    /** The processor is stopped during sleep: only the wall clock moves on, timers do not. */
    private var slept = 0L
    private var liveMs = 40L
    private var liveTests = 0
    private var answers = mapOf("a" to 60L)
    private val switches = mutableListOf<String>()
    private val wake = Channel<Unit>(Channel.CONFLATED)

    private fun server(id: String) = VpnProfile(
        id = id, name = id, countryCode = "DE",
        vlessUri = "vless://11111111-2222-3333-4444-555555555555@$id.example.net:443?security=tls&type=ws&sni=$id.example.net"
    )

    @Before
    fun setUp() {
        shadowOf(power).setIsInteractive(true)
        XrayCoreBridge.clearRecentProxyActivity()
        XrayCoreBridge.coreStarterOverride = { _, _, _ -> Result.success({}) }
        assertTrue(XrayCoreBridge.start("{}", 0).isSuccess)
        XrayCoreBridge.liveDelayProbeOverride = { _, _ -> liveTests++; liveMs }
    }

    @After
    fun tearDown() {
        XrayCoreBridge.stop()
        XrayCoreBridge.coreStarterOverride = null
        XrayCoreBridge.liveDelayProbeOverride = null
        XrayCoreBridge.outboundStatsOverride = null
        XrayCoreBridge.clearRecentProxyActivity()
    }

    private var health: VpnHealth? = null
    private var routes: VpnSettings.() -> VpnSettings = { this }
    private var networkChanged = false
    private var direct = RouteAnswer.OK

    private fun TestScope.coordinator(rule: VpnServerSwitchRule, interval: VpnAutoCheckInterval): VpnAutoSwitchCoordinator {
        val settings = VpnSettings(
            profiles = listOf(server("a"), server("b")), activeProfileId = "a", switchRule = rule, autoCheckIntervalMinutes = interval.minutes
        ).routes()
        AppContainer.get(ctx).securityPreferences.saveVpnSettings(settings)
        return VpnAutoSwitchCoordinator(
            context = ctx, scope = backgroundScope, wakeSignal = wake, forceCheckRequested = AtomicBoolean(false),
            isNetworkDropDetected = { networkChanged }, clearNetworkDropDetected = { networkChanged = false }, isUnderlyingNetworkAvailable = { true },
            currentSwitchRule = { rule }, isLiveSession = { true }, updateSessionState = { _, _ -> true },
            applySessionHealth = { _, change -> health = change(VpnRuntimeSnapshot()).health }, trackProbeEnter = {}, trackProbeExit = {}, onRequestImmediateCheck = {},
            onSwitchToProfile = { _, id, _ -> switches += id },
            clock = { base + slept + testScheduler.currentTime }, loadSettings = { settings },
            probeProfiles = { list, _ -> list.associate { it.id to (answers[it.id] ?: VpnServerSwitchEngine.DELAY_UNREACHABLE) } },
            testOutbound = { if (it == TrafficRouteTags.DIRECT) direct else RouteAnswer.OK }
        )
    }

    private fun TestScope.sleepAndTurnScreenOn(ms: Long) {
        shadowOf(power).setIsInteractive(false)
        runCurrent()
        slept += ms
        shadowOf(power).setIsInteractive(true)
        wake.trySend(Unit)
        advanceTimeBy(10_000L)
        runCurrent()
    }

    @Test
    fun `a tunnel that broke overnight is made again whatever the settings are`() {
        val rules = listOf(VpnServerSwitchRule.MANUAL_FAILOVER, VpnServerSwitchRule.MANUAL_STRICT, VpnServerSwitchRule.SMART_STICKY)
        val intervals = listOf(VpnAutoCheckInterval.NEVER, VpnAutoCheckInterval.ON_DISCONNECT_ONLY, VpnAutoCheckInterval.THIRTY_MIN)
        for (rule in rules) for (interval in intervals) runTest {
            switches.clear()
            coordinator(rule, interval).launchAutoSwitchLoop("a", 1L, XrayCoreBridge.currentGeneration())
            runCurrent()
            liveMs = -1L
            sleepAndTurnScreenOn(night)
            assertEquals("$rule $interval", listOf("a"), switches)
        }
    }

    @Test
    fun `a dead main server is left alone while only the routes use servers`() {
        fun switchesWith(target: String) = runTest {
            switches.clear()
            health = null
            answers = mapOf("b" to 50L)
            liveMs = -1L
            routes = { copy(trafficRoutesEnabled = true, restDirect = true, trafficRoutes = listOf(TrafficRoute(TrafficKind.AI, target))) }
            coordinator(VpnServerSwitchRule.MANUAL_FAILOVER, VpnAutoCheckInterval.THIRTY_MIN).launchAutoSwitchLoop("a", 1L, XrayCoreBridge.currentGeneration())
            runCurrent()
            sleepAndTurnScreenOn(night)
        }
        try {
            OpsDeckVpnService.activeLocalHttpProxy = OpsDeckVpnService.LocalHttpProxyEndpoint(10809, restDirect = true)
            switchesWith("JP")
            assertEquals(emptyList<String>(), switches)
            assertEquals(VpnHealth.OK, health)
            switchesWith(TrafficRoute.MAIN_SERVER)
            assertEquals("AI depends on it here", listOf("b"), switches)
            OpsDeckVpnService.activeLocalHttpProxy = OpsDeckVpnService.LocalHttpProxyEndpoint(10809)
            switchesWith("JP")
            assertEquals("the running tunnel still sends everything there", listOf("b"), switches)
        } finally {
            OpsDeckVpnService.activeLocalHttpProxy = OpsDeckVpnService.LocalHttpProxyEndpoint(10809)
        }
    }

    @Test
    fun `a server that stopped overnight is replaced, but not with manual lock`() {
        answers = mapOf("b" to 50L)
        liveMs = -1L
        mapOf(VpnServerSwitchRule.MANUAL_FAILOVER to listOf("b"), VpnServerSwitchRule.MANUAL_STRICT to emptyList()).forEach { (rule, expected) ->
            runTest {
                switches.clear()
                coordinator(rule, VpnAutoCheckInterval.NEVER).launchAutoSwitchLoop("a", 1L, XrayCoreBridge.currentGeneration())
                runCurrent()
                sleepAndTurnScreenOn(night)
                assertEquals("$rule", expected, switches)
            }
        }
    }

    @Test
    fun `a working tunnel is tested once and looking at the phone again soon tests nothing`() = runTest {
        coordinator(VpnServerSwitchRule.MANUAL_FAILOVER, VpnAutoCheckInterval.NEVER).launchAutoSwitchLoop("a", 1L, XrayCoreBridge.currentGeneration())
        runCurrent()
        sleepAndTurnScreenOn(60_000L)
        assertEquals(0, liveTests)
        sleepAndTurnScreenOn(night)
        assertEquals(1, liveTests)
        repeat(3) { sleepAndTurnScreenOn(60_000L) }
        assertEquals(1, liveTests)
        assertTrue(switches.isEmpty())
    }

    @Test
    fun `after the restart limit waking up allows one more, at most every 30 minutes`() = runTest {
        val coordinator = coordinator(VpnServerSwitchRule.MANUAL_STRICT, VpnAutoCheckInterval.NEVER)
        liveMs = -1L
        // The service starts a new loop after every restart
        fun wakeUp(ms: Long) {
            val job = coordinator.launchAutoSwitchLoop("a", 1L, XrayCoreBridge.currentGeneration())
            runCurrent()
            sleepAndTurnScreenOn(ms)
            job.cancel()
            runCurrent()
        }
        repeat(4) { wakeUp(600_000L) }
        assertEquals("two, then one after 30 minutes at the earliest", 2, switches.size)
        wakeUp(night)
        assertEquals(3, switches.size)
        wakeUp(600_000L)
        assertEquals(3, switches.size)
    }

    @Test
    fun `bytes counted overnight do not prove that the tunnel works now`() {
        XrayCoreBridge.outboundStatsOverride = { XrayCoreBridge.OutboundStatsDelta(proxyRxBytes = 5_000_000L) }
        assertEquals(5_000_000L, XrayCoreBridge.queryOutboundTrafficStats(isRecent = false).proxyRxBytes)
        assertFalse(XrayCoreBridge.hasRecentProxyDownlink())
        XrayCoreBridge.queryOutboundTrafficStats()
        assertTrue(XrayCoreBridge.hasRecentProxyDownlink())
    }

    @Test
    fun `the timeline says how the test after the night went`() = runTest {
        VpnEventTimeline.clear()
        coordinator(VpnServerSwitchRule.MANUAL_STRICT, VpnAutoCheckInterval.NEVER).launchAutoSwitchLoop("a", 1L, XrayCoreBridge.currentGeneration())
        runCurrent()
        sleepAndTurnScreenOn(night)
        assertEquals("Phone used again after 480 min: the connection works (40 ms)", VpnEventTimeline.events.value.single().detail)
        liveMs = -1L
        sleepAndTurnScreenOn(night)
        val details = VpnEventTimeline.events.value.map { it.detail }
        assertTrue("$details", details.any { it.endsWith("min: no traffic") } && details.any { it.contains("connecting again") })
        VpnEventTimeline.clear()
    }

    @Test
    fun `the timeline says how a new network works while only the routes use servers`() = runTest {
        VpnEventTimeline.clear()
        routes = { copy(trafficRoutesEnabled = true, restDirect = true, trafficRoutes = listOf(TrafficRoute(TrafficKind.AI, "JP"))) }
        fun details() = VpnEventTimeline.events.value.map { it.detail }.reversed()
        fun changeNetwork() {
            networkChanged = true
            wake.trySend(Unit)
            advanceTimeBy(10_000L)
            runCurrent()
        }
        try {
            OpsDeckVpnService.activeLocalHttpProxy = OpsDeckVpnService.LocalHttpProxyEndpoint(10809, restDirect = true)
            coordinator(VpnServerSwitchRule.MANUAL_FAILOVER, VpnAutoCheckInterval.THIRTY_MIN).launchAutoSwitchLoop("a", 1L, XrayCoreBridge.currentGeneration())
            runCurrent()
            changeNetwork()
            val expected = mutableListOf("Network changed: direct traffic works")
            assertEquals(expected, details())

            direct = RouteAnswer.NONE
            changeNetwork()
            expected += "Network changed: no direct traffic"
            assertEquals(expected, details())

            direct = RouteAnswer.OK
            advanceTimeBy(65 * 60_000L)
            runCurrent()
            expected += "direct traffic works"
            assertEquals("the regular checks only say that it came back", expected, details())

            direct = RouteAnswer.NOT_IN_TUNNEL
            changeNetwork()
            assertEquals("nothing was tested", expected, details())
            assertEquals(emptyList<String>(), switches)
        } finally {
            OpsDeckVpnService.activeLocalHttpProxy = OpsDeckVpnService.LocalHttpProxyEndpoint(10809)
            VpnEventTimeline.clear()
        }
    }

    @Test
    fun `an open port does not hide that the tunnel carries nothing`() = runTest {
        answers = mapOf("a" to 60L, "b" to 50L)
        liveMs = -1L
        VpnServerSwitchEngine.onlyConnected += "a"
        try {
            val coordinator = coordinator(VpnServerSwitchRule.MANUAL_FAILOVER, VpnAutoCheckInterval.THIRTY_MIN)
            repeat(5) {
                val job = coordinator.launchAutoSwitchLoop("a", 1L, XrayCoreBridge.currentGeneration())
                runCurrent()
                advanceTimeBy(35 * 60_000L)
                runCurrent()
                job.cancel()
                runCurrent()
            }
            assertEquals("made again first, then the backup", listOf("a", "b"), switches.distinct())
            assertTrue("the time to open the port is no delay of the server", AppContainer.get(ctx).securityPreferences.loadVpnSettings().profiles.first { it.id == "a" }.lastRealDelayMs <= 0L)
        } finally {
            VpnServerSwitchEngine.onlyConnected.clear()
        }
    }

    @Test
    fun `without direct traffic after a change of the network it is tested again soon`() = runTest {
        VpnEventTimeline.clear()
        routes = { copy(trafficRoutesEnabled = true, restDirect = true, trafficRoutes = listOf(TrafficRoute(TrafficKind.AI, "JP"))) }
        try {
            OpsDeckVpnService.activeLocalHttpProxy = OpsDeckVpnService.LocalHttpProxyEndpoint(10809, restDirect = true)
            coordinator(VpnServerSwitchRule.MANUAL_FAILOVER, VpnAutoCheckInterval.THIRTY_MIN).launchAutoSwitchLoop("a", 1L, XrayCoreBridge.currentGeneration())
            runCurrent()
            direct = RouteAnswer.NONE
            networkChanged = true
            wake.trySend(Unit)
            advanceTimeBy(10_000L)
            runCurrent()
            direct = RouteAnswer.OK
            advanceTimeBy(5 * 60_000L)
            runCurrent()
            assertEquals("direct traffic works", VpnEventTimeline.events.value.first().detail)
        } finally {
            OpsDeckVpnService.activeLocalHttpProxy = OpsDeckVpnService.LocalHttpProxyEndpoint(10809)
            VpnEventTimeline.clear()
        }
    }
}
