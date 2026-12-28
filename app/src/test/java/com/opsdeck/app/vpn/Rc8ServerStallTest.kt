package com.opsdeck.app.vpn

import android.content.Context
import android.os.PowerManager
import androidx.test.core.app.ApplicationProvider
import com.opsdeck.app.model.AppContainer
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/** 1.1.0-rc.8: a server that stops while the phone is used is noticed from the traffic, and working ones are left alone. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class Rc8ServerStallTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val stalls = mutableListOf<String>()
    private val answer = mapOf("proxy" to OutboundBytes(received = 500L, sent = 100L))
    private val request = mapOf("proxy" to OutboundBytes(sent = 2_000L))

    @Before
    fun setUp() {
        shadowOf(ctx.getSystemService(Context.POWER_SERVICE) as PowerManager).setIsInteractive(true)
        OutboundActivity.clear()
        OutboundActivity.onStall = { stalls += it }
    }

    @After
    fun tearDown() {
        OutboundActivity.onStall = null
        OutboundActivity.clear()
        XrayCoreBridge.stop()
        XrayCoreBridge.coreStarterOverride = null
        XrayCoreBridge.liveDelayProbeOverride = null
        XrayCoreBridge.outboundStatsOverride = null
        XrayCoreBridge.clearRecentProxyActivity()
    }

    @Test
    fun `apps without an answer are reported once, whether bytes or only connections were seen`() {
        OutboundActivity.onSample(answer, 1_000L)
        OutboundActivity.onSample(request, 6_000L)
        OutboundActivity.onSample(emptyMap(), 11_000L)
        assertTrue("a slow site is no failure yet", stalls.isEmpty())
        OutboundActivity.onSample(emptyMap(), 16_000L)
        assertEquals(listOf("proxy"), stalls)
        OutboundActivity.onSample(request, 21_000L)
        OutboundActivity.onSample(request, 60_000L)
        assertEquals("not again for a while", 1, stalls.size)
        OutboundActivity.onConnection("route-s-0000000a", nowMs = 60_000L)
        OutboundActivity.onSample(emptyMap(), 70_000L)
        assertEquals("a server that cannot be reached moves no byte", "route-s-0000000a", stalls.last())
    }

    @Test
    fun `answers, closed connections and a pause are no failure`() {
        OutboundActivity.onConnection("proxy", nowMs = 1_000L)
        OutboundActivity.onSample(answer, 5_000L)
        OutboundActivity.onSample(mapOf("proxy" to OutboundBytes(sent = 300L)), 10_000L)
        OutboundActivity.onSample(emptyMap(), 60_000L)
        OutboundActivity.onConnection("proxy", nowMs = 61_000L)
        OutboundActivity.onSamplesPaused()
        OutboundActivity.onSample(emptyMap(), 900_000L)
        assertTrue(stalls.isEmpty())
        assertTrue("unknown after a pause", OutboundActivity.needsTest("proxy", 600_000L, 900_000L))
    }

    @Test
    fun `a site that never answers makes the alarms rarer until a server really fails`() {
        fun alarmsIn(minutes: Int, works: Boolean, from: Long, sites: Int = 1): Int {
            stalls.clear()
            for (at in from until from + minutes * 60_000L step 5_000L) {
                repeat(sites) { OutboundActivity.onConnection("proxy", "tcp:site$it.example.net:443", at) }
                val before = stalls.size
                OutboundActivity.onSample(emptyMap(), at)
                if (stalls.size > before) OutboundActivity.onTested("proxy", works, at)
            }
            return stalls.size
        }
        assertTrue("${stalls.size}", alarmsIn(60, works = true, from = 10_000L) <= 6)
        val gaps = alarmsIn(16, works = true, from = 4_000_000L, sites = 5)
        assertTrue("several silent sites are not the one that is always silent: $gaps", gaps >= 5)
        assertTrue("whoever found the server down tests it again anyway", alarmsIn(60, works = false, from = 8_000_000L) <= 1)
        OutboundActivity.onSample(answer, 12_000_000L)
        assertEquals("it came back and stopped again", 1, alarmsIn(1, works = false, from = 12_100_000L))
    }

    @Test
    fun `a test of the app is no app that waits`() = runTest {
        OutboundActivity.testing("proxy") {
            OutboundActivity.onConnection("proxy", nowMs = 1_000L)
            OutboundActivity.onSample(emptyMap(), 30_000L)
        }
        OutboundActivity.onSample(emptyMap(), 60_000L)
        assertTrue(stalls.isEmpty())
        OutboundActivity.onConnection("proxy", nowMs = 61_000L)
        OutboundActivity.onSample(emptyMap(), 70_000L)
        assertEquals(listOf("proxy"), stalls)
    }

    @Test
    fun `an old connection that goes on does not hide a dead server for ever`() {
        OutboundActivity.onTested("proxy", works = true, nowMs = 1_000L)
        for (at in 5_000L until 600_000L step 5_000L) {
            OutboundActivity.onConnection("proxy", nowMs = at)
            OutboundActivity.onSample(answer, at)
            assertFalse(OutboundActivity.needsTest("proxy", 600_000L, at))
        }
        assertTrue(OutboundActivity.needsTest("proxy", 600_000L, 601_000L))
    }

    @Test
    fun `without servers the log says nothing about servers`() {
        val line = "2026/12/28 15:43:07 [Info] [1] app/dispatcher: default route for tcp:example.net:443\n"
        BlockedSiteLog.sessionLogPath(ctx, blocksAds = true, usesServers = false)
        BlockedSiteLog.read(line.byteInputStream())
        assertFalse(OutboundActivity.isAnyWaiting())
        BlockedSiteLog.sessionLogPath(ctx, blocksAds = true, usesServers = true)
        BlockedSiteLog.read(line.byteInputStream())
        assertTrue(OutboundActivity.isAnyWaiting())
    }

    @Test
    fun `a server needs no test while its traffic answers or nobody uses it`() {
        assertTrue("never seen", OutboundActivity.needsTest("proxy", 600_000L, 1_000L))
        OutboundActivity.onSample(answer, 500L)
        assertTrue("never tested", OutboundActivity.needsTest("proxy", 600_000L, 1_000L))
        OutboundActivity.onTested("proxy", works = true, nowMs = 1_000L)
        assertFalse(OutboundActivity.needsTest("proxy", 600_000L, 500_000L))
        assertTrue("too long ago", OutboundActivity.needsTest("proxy", 600_000L, 601_000L))
        OutboundActivity.onConnection("proxy", nowMs = 2_000L)
        assertTrue("an app waits", OutboundActivity.needsTest("proxy", 600_000L, 3_000L))
        OutboundActivity.onTested("proxy", works = true, nowMs = 4_000L)
        assertFalse(OutboundActivity.needsTest("proxy", 600_000L, 5_000L))
        OutboundActivity.onTested("proxy", works = false, nowMs = 6_000L)
        assertTrue(OutboundActivity.needsTest("proxy", 600_000L, 7_000L))
    }

    @Test
    fun `the log names the server of a connection`() {
        fun server(text: String) = BlockedSiteLog.serverOfConnection("2026/12/28 15:43:07.766262 [Info] [1979505934] app/dispatcher: $text")
        assertEquals("proxy", server("default route for tcp:example.net:443"))
        assertEquals("proxy", server("taking detour [proxy] for [tcp:example.net:443]"))
        assertEquals("route-s-60ea36ae", server("Hit route rule: [x] so taking detour [route-s-60ea36ae] for [tcp:example.net:443]"))
        listOf("taking detour [direct] for [tcp:a.example.net:443]", "taking detour [block] for [udp:a.example.net:443]", "taking detour [dns-out] for [udp:1.1.1.1:53]", "taking detour [proxy")
            .forEach { assertNull(it, server(it)) }
        assertNull(BlockedSiteLog.serverOfConnection("2026/12/28 15:43:07 [Info] proxy/http: request to Method [CONNECT]"))
    }

    @Test
    fun `the counters of the core are kept apart by server`() {
        val delta = XrayCoreBridge.parseOutboundStatsRaw("proxy,uplink,10;proxy,downlink,20;route-s-60ea36ae,downlink,7;direct,downlink,5")
        assertEquals(mapOf("proxy" to OutboundBytes(20L, 10L), "route-s-60ea36ae" to OutboundBytes(received = 7L)), delta.servers)
        assertEquals(27L, delta.proxyRxBytes)
    }

    @Test
    fun `routes that work cost no test, a silent one is tested`() = runTest {
        fun server(id: String, country: String) = VpnProfile(
            id = id, name = id, countryCode = country,
            vlessUri = "vless://11111111-2222-3333-4444-555555555555@$id.example.net:443?security=tls&type=ws&sni=$id.example.net"
        )
        val settings = VpnSettings(
            profiles = listOf(server("main", "FR"), server("jp1", "JP"), server("jp2", "JP"), server("hk1", "HK")), activeProfileId = "main", trafficRoutesEnabled = true,
            trafficRoutes = listOf(TrafficRoute(TrafficKind.AI, "JP"), TrafficRoute(TrafficKind.HONG_KONG, "HK"))
        )
        val jp1 = TrafficRouteTags.serverTag("jp1")
        val tested = mutableListOf<String>()
        val dead = mutableSetOf<String>()
        val unknown = mutableSetOf<String>()
        val requests = Channel<Boolean>(Channel.CONFLATED)
        val moves = mutableListOf<String?>()
        val shown = mutableListOf<RouteStatus>()
        var isOnline = true
        val checker = VpnRouteChecker(
            clock = { 1_700_000_000_000L + testScheduler.currentTime }, isScreenOn = { true }, isNetworkAvailable = { isOnline },
            readSettings = { settings }, saveDelays = {}, testServers = { list -> list.associate { it.id to 50L } },
            testOutbound = { tested += it; if (it in dead) RouteAnswer.NONE else RouteAnswer.OK }, useOutbound = { _, _ -> true },
            needsTest = { it in unknown }
        )
        backgroundScope.launch { checker.run("main", requests, { shown += it }, { moves += it.to?.server?.id }, { _, _, _ -> }) }
        advanceTimeBy(3_600_000L)
        assertEquals(emptyList<String>(), tested)
        requests.trySend(true)
        runCurrent()
        assertEquals("another network: everything is tested", 2, tested.size)
        dead += jp1
        unknown += jp1
        requests.trySend(false)
        advanceTimeBy(5_000L)
        assertEquals(listOf<String?>("jp2"), moves)
        dead += TrafficRouteTags.serverTag("jp2")
        unknown += TrafficRouteTags.serverTag("jp2")
        requests.trySend(false)
        advanceTimeBy(5_000L)
        assertEquals("another country stands in", listOf("jp2", "main") to 1, moves to shown.last().standIns.size)
        val rounds = shown.size
        isOnline = false
        requests.trySend(false)
        advanceTimeBy(5_000L)
        assertEquals("without a network nothing works again", rounds, shown.size)
    }

    private val switches = mutableListOf<String>()
    private var liveMs = 40L
    private var liveTests = 0

    private fun TestScope.loop(interval: VpnAutoCheckInterval) {
        XrayCoreBridge.coreStarterOverride = { _, _, _ -> Result.success({}) }
        assertTrue(XrayCoreBridge.start("{}", 0).isSuccess)
        XrayCoreBridge.liveDelayProbeOverride = { _, _ -> liveTests++; liveMs }
        val settings = VpnSettings(
            profiles = listOf("a", "b").map { VpnProfile(id = it, name = it, vlessUri = "vless://11111111-2222-3333-4444-555555555555@$it.example.net:443?security=tls&type=ws&sni=$it.example.net") },
            activeProfileId = "a", switchRule = VpnServerSwitchRule.MANUAL_FAILOVER, autoCheckIntervalMinutes = interval.minutes
        )
        AppContainer.get(ctx).securityPreferences.saveVpnSettings(settings)
        VpnAutoSwitchCoordinator(
            context = ctx, scope = backgroundScope, wakeSignal = Channel(Channel.CONFLATED), forceCheckRequested = AtomicBoolean(false),
            isNetworkDropDetected = { false }, clearNetworkDropDetected = {}, isUnderlyingNetworkAvailable = { true },
            currentSwitchRule = { settings.switchRule }, isLiveSession = { true }, updateSessionState = { _, _ -> true },
            applySessionHealth = { _, _ -> }, trackProbeEnter = {}, trackProbeExit = {}, onRequestImmediateCheck = {},
            onSwitchToProfile = { _, id, _ -> switches += id },
            clock = { 1_700_000_000_000L + testScheduler.currentTime }, loadSettings = { settings },
            probeProfiles = { list, _ -> list.associate { it.id to if (it.id == "b") 50L else VpnServerSwitchEngine.DELAY_UNREACHABLE } },
            testOutbound = { RouteAnswer.OK }
        ).launchAutoSwitchLoop("a", 1L, XrayCoreBridge.currentGeneration())
        advanceTimeBy(60_000L)
        runCurrent()
    }

    @Test
    fun `a server that dies while the phone is used is replaced in seconds with every interval`() {
        for (interval in VpnAutoCheckInterval.entries) runTest {
            switches.clear()
            loop(interval)
            liveMs = -1L
            OutboundActivity.onStall!!.invoke("proxy")
            advanceTimeBy(10_000L)
            runCurrent()
            assertEquals("$interval", listOf("b"), switches)
            liveMs = 40L
        }
    }

    @Test
    fun `a false alarm costs one test and changes nothing`() = runTest {
        loop(VpnAutoCheckInterval.THIRTY_MIN)
        liveTests = 0
        OutboundActivity.onStall!!.invoke("proxy")
        advanceTimeBy(10_000L)
        runCurrent()
        assertEquals(1, liveTests)
        assertTrue(switches.isEmpty())
    }
}
