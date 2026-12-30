package com.opsdeck.app.vpn

import android.content.Context
import android.os.PowerManager
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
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

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class VpnFailoverSpeedTest {

    private val ctx: Context = ApplicationProvider.getApplicationContext()

    @Before
    fun setUp() {
        val pm = ctx.getSystemService(Context.POWER_SERVICE) as PowerManager
        shadowOf(pm).setIsInteractive(true)
        shadowOf(pm).setIsPowerSaveMode(false)
        XrayCoreBridge.clearRecentProxyActivity()
        VpnEventTimeline.clear()
        // The process for server tests does not exist here, and waiting for its start takes seconds
        XrayCoreBridge.serverTests = null
    }

    @After
    fun tearDown() {
        XrayCoreBridge.serverTests = realServerTests
        XrayCoreBridge.coreStarterOverride = null
        XrayCoreBridge.liveDelayProbeOverride = null
        XrayCoreBridge.stop()
        XrayCoreBridge.host = CoreHost()
        VpnEventTimeline.clear()
    }

    private val realServerTests = XrayCoreBridge.serverTests

    private fun server(i: Int, country: String = "DE") = VpnProfile(
        id = "s$i", name = "S$i", countryCode = country,
        vlessUri = "vless://11111111-1111-1111-1111-111111111111@s$i.example.net:443?encryption=none&security=tls&sni=s$i.example.net&type=tcp#S$i"
    )

    private fun settings(profiles: List<VpnProfile>, rule: VpnServerSwitchRule = VpnServerSwitchRule.AUTO_BEST_MS, country: String = "DE") =
        VpnSettings(profiles = profiles, activeProfileId = "s0", switchRule = rule, preferredCountryCode = country, autoCheckIntervalMinutes = VpnAutoCheckInterval.NEVER.minutes)

    // One core

    @Test
    fun `native starts and stops never overlap`() {
        val inside = AtomicInteger(0)
        val most = AtomicInteger(0)
        fun native(ms: Long) {
            most.accumulateAndGet(inside.incrementAndGet(), ::maxOf)
            Thread.sleep(ms)
            inside.decrementAndGet()
        }
        XrayCoreBridge.coreStarterOverride = { _, _, _ ->
            native(200)
            Result.success({ native(100) })
        }
        val taps = (1..5).map { thread { XrayCoreBridge.start("{}", it) }.also { Thread.sleep(40) } }
        taps.forEach { it.join(10_000) }
        assertEquals(1, most.get())
        assertTrue("the last one runs", XrayCoreBridge.isRunning())
    }

    @Test
    fun `a start that was replaced while it waited does not reach the core`() {
        val started = Collections.synchronizedList(mutableListOf<Int>())
        val release = CountDownLatch(1)
        XrayCoreBridge.coreStarterOverride = { _, fd, _ ->
            started += fd
            if (fd == 1) release.await(5, TimeUnit.SECONDS)
            Result.success({})
        }
        val taps = (1..4).map { fd -> thread { XrayCoreBridge.start("{}", fd) }.also { Thread.sleep(60) } }
        release.countDown()
        taps.forEach { it.join(10_000) }
        assertEquals(listOf(1, 4), started.toList())
    }

    @Test
    fun `a core that never ends does not hold up the disconnect or the next start`() {
        XrayCoreBridge.host = CoreHost(maxCallMs = 300)
        val never = CountDownLatch(1)
        XrayCoreBridge.coreStarterOverride = { _, fd, _ -> Result.success({ if (fd == 1) never.await(20, TimeUnit.SECONDS) }) }
        try {
            XrayCoreBridge.start("{}", 1)
            val from = System.nanoTime()
            XrayCoreBridge.stop()
            assertFalse(XrayCoreBridge.isRunning())
            assertTrue(XrayCoreBridge.start("{}", 2).isSuccess)
            assertTrue("${(System.nanoTime() - from) / 1_000_000} ms", System.nanoTime() - from < 5_000_000_000L)
        } finally {
            never.countDown()
        }
    }

    // Which servers are tested

    private class FakeServers(val works: Set<String>, val answerMs: Long = 100L, val timeoutMs: Long = 2_500L) {
        val tested = mutableListOf<List<String>>()
        suspend fun probe(list: List<VpnProfile>): Map<String, Long> {
            tested += list.map { it.id }
            delay(if (list.any { it.id in works }) answerMs else timeoutMs)
            return list.associate { it.id to if (it.id in works) answerMs else VpnServerSwitchEngine.DELAY_UNREACHABLE }
        }
    }

    @Test
    fun `without a connection the search ends with the first server that answers`() = runTest {
        val all = (0..99).map { server(it) }.map { if (it.id == "s77") it.copy(lastRealDelayMs = 60L, lastDelayCheckedAtMs = 1L) else it }
        val servers = FakeServers(works = setOf("s77", "s90"))
        val planner = ServerProbePlanner({ testScheduler.currentTime }, { _, _ -> error("not all") }, { list, _ -> servers.probe(list) })
        val found = planner.measureOthers(settings(all), "s0", VpnServerSwitchEngine.DELAY_UNREACHABLE, "u", ServerExperience()) { true }
        assertEquals("the one that worked before goes first", 1, servers.tested.size)
        assertEquals(100L, found["s77"])
        assertEquals(4, found.size)
    }

    @Test
    fun `a search has an end and the next one goes on with other servers`() = runTest {
        val all = (0..99).map { server(it) }
        val servers = FakeServers(works = setOf("s60"))
        val planner = ServerProbePlanner({ 1_000_000L + testScheduler.currentTime }, { _, _ -> emptyMap() }, { list, _ -> servers.probe(list) })
        suspend fun search() = planner.measureOthers(settings(all), "s0", VpnServerSwitchEngine.DELAY_UNREACHABLE, "u", ServerExperience()) { true }
        search()
        assertTrue("${testScheduler.currentTime}", testScheduler.currentTime in ServerProbePlanner.SEARCH_MS..ServerProbePlanner.SEARCH_MS + 2_500L)
        val first = servers.tested.flatten()
        servers.tested.clear()
        assertEquals(100L, search()["s60"])
        assertTrue("no server is asked twice before all had a turn", servers.tested.flatten().none { it in first })
    }

    @Test
    fun `the chosen country is searched first and leaves time for the others`() = runTest {
        val all = listOf(server(0)) + (1..40).map { server(it, "DE") } + (41..80).map { server(it, "FR") }
        val servers = FakeServers(works = setOf("s50"))
        val planner = ServerProbePlanner({ testScheduler.currentTime }, { _, _ -> emptyMap() }, { list, _ -> servers.probe(list) })
        val found = planner.measureOthers(settings(all, VpnServerSwitchRule.COUNTRY_FALLBACK_GLOBAL), "s0", -2L, "u", ServerExperience()) { true }
        assertEquals("s1", servers.tested.first().first())
        assertEquals(100L, found["s50"])
        val strict = FakeServers(works = setOf("s50"))
        val other = ServerProbePlanner({ testScheduler.currentTime }, { _, _ -> emptyMap() }, { list, _ -> strict.probe(list) })
        other.measureOthers(settings(all, VpnServerSwitchRule.COUNTRY_BEST), "s0", -2L, "u", ServerExperience()) { true }
        assertTrue(strict.tested.flatten().all { it.drop(1).toInt() <= 40 })
    }

    @Test
    fun `a working connection compares a few servers and every one gets its turn`() = runTest {
        var all = (0..99).map { server(it).copy(lastRealDelayMs = 100L + it, lastDelayCheckedAtMs = 1L) }
        val seen = mutableSetOf<String>()
        repeat(23) { round ->
            val planner = ServerProbePlanner({ 1_000L * round }, { list, _ -> list.associate { it.id to 100L } })
            val tested = planner.measureOthers(settings(all), "s0", 80L, "u", ServerExperience()) { true }.keys
            assertEquals(12, tested.size)
            assertTrue("the best ones are always there", tested.containsAll((1..8).map { "s$it" }))
            seen += tested
            all = all.map { if (it.id in tested) it.copy(lastDelayCheckedAtMs = 1_000L * round + 2) else it }
        }
        assertEquals(99, seen.size)
        val short = (0..5).map { server(it) }
        val planner = ServerProbePlanner({ 0L }, { list, _ -> list.associate { it.id to 100L } })
        assertEquals(5, planner.measureOthers(settings(short), "s0", 80L, "u", ServerExperience()) { true }.size)
    }

    @Test
    fun `the first answer of a group does not wait for servers that hang`() {
        val release = CountDownLatch(1)
        try {
            val from = System.nanoTime()
            val answers = runBlocking {
                ServerProbePlanner.untilFirst((1..4).map { server(it) }, "u") { if (it.id == "s2") 45L else { release.await(15, TimeUnit.SECONDS); -1L } }
            }
            assertTrue(System.nanoTime() - from < 8_000_000_000L)
            assertEquals("the others are not known to be down", mapOf("s2" to 45L), answers)
        } finally {
            release.countDown()
        }
        val none = runBlocking { ServerProbePlanner.untilFirst((1..3).map { server(it) }, "u") { error("refused") } }
        assertEquals(setOf(VpnServerSwitchEngine.DELAY_UNREACHABLE), none.values.toSet())
        assertEquals(3, none.size)
    }

    // The network changes during the tests

    @Test
    fun `failures found while the network changed are thrown away and the tests start again`() = runTest {
        val base = 1_700_000_000_000L
        val epoch = AtomicLong(0L)
        var cfg = settings((0..2).map { server(it).copy(lastRealDelayMs = 50L, lastDelayCheckedAtMs = 5L) })
        val switches = mutableListOf<String>()
        val rounds = AtomicInteger(0)
        val force = AtomicBoolean(true)
        val wake = Channel<Unit>(Channel.CONFLATED)
        XrayCoreBridge.coreStarterOverride = { _, _, _ -> Result.success({}) }
        XrayCoreBridge.start("{}", 0)
        XrayCoreBridge.liveDelayProbeOverride = { _, _ -> -1L }
        VpnAutoSwitchCoordinator(
            context = ctx, scope = backgroundScope, wakeSignal = wake, forceCheckRequested = force,
            isNetworkDropDetected = { false }, clearNetworkDropDetected = {}, isUnderlyingNetworkAvailable = { true },
            currentSwitchRule = { cfg.switchRule }, isLiveSession = { true }, updateSessionState = { _, _ -> true },
            applySessionHealth = { _, _ -> }, trackProbeEnter = {}, trackProbeExit = {}, onRequestImmediateCheck = {},
            onSwitchToProfile = { _, id, _ -> switches += id },
            clock = { base + testScheduler.currentTime }, loadSettings = { cfg },
            probeProfiles = { list, _ ->
                delay(1_000L)
                // Wi-Fi ends in the middle of the first search: the last one of the group answered just before
                if (list.size > 1 && rounds.incrementAndGet() == 1) {
                    epoch.incrementAndGet()
                    list.associate { it.id to if (it.id == "s2") 90L else VpnServerSwitchEngine.DELAY_UNREACHABLE }
                } else list.associate { it.id to if (it.id == "s1") 40L else VpnServerSwitchEngine.DELAY_UNREACHABLE }
            },
            testOutbound = { RouteAnswer.OK },
            networkEpoch = epoch::get
        ).launchAutoSwitchLoop("s0", 1L, XrayCoreBridge.currentGeneration())
        runCurrent()
        force.set(true)
        wake.trySend(Unit)
        advanceTimeBy(30_000L)
        runCurrent()
        assertEquals("a second search on the new network", 2, rounds.get())
        assertEquals("s1", switches.first())
    }

    // Remembered answers

    @Test
    fun `the sites of China are looked up once`() {
        val dat = File(ctx.filesDir, "geosite.dat")
        val domains = setOf("a.example.net", "b.example.net")
        dat.writeBytes(ByteArray(64) { 1 })
        val state = File(File(ctx.filesDir, "adblock_cache"), "geosite_names_cn.state")
        state.delete()
        assertEquals(emptySet<String>(), GeositeAdsReader.findDomainsOf(TrafficKind.CHINA, ctx, domains))
        assertTrue(state.exists())
        // The answer now comes from the file, not from another scan
        state.writeText(state.readLines().let { listOf(it.first(), "a.example.net", it.last()) }.joinToString("\n"))
        assertEquals(setOf("a.example.net"), GeositeAdsReader.findDomainsOf(TrafficKind.CHINA, ctx, domains))
        // Half a file, and another list of sites, mean a new scan
        state.writeText(state.readLines().dropLast(1).joinToString("\n"))
        assertEquals(emptySet<String>(), GeositeAdsReader.findDomainsOf(TrafficKind.CHINA, ctx, domains))
        dat.delete()
    }

    // Errors nobody expected

    @Test
    fun `an unexpected error of a start is reported and the next request still runs`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val errors = Collections.synchronizedList(mutableListOf<String>())
        val jobs = VpnTunnelJobs(scope, Any(), { false }, { true }) { errors += it.message.orEmpty() }
        val reported = CountDownLatch(1)
        jobs.launch { try { error("broken settings") } finally { reported.countDown() } }
        assertTrue(reported.await(5, TimeUnit.SECONDS))
        val ran = CountDownLatch(1)
        Thread.sleep(200)
        jobs.launch { ran.countDown() }
        assertTrue(ran.await(5, TimeUnit.SECONDS))
        assertEquals(listOf("broken settings"), errors.toList())
    }
}
