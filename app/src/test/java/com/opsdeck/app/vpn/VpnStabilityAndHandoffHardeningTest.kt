package com.opsdeck.app.vpn

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.os.PowerManager
import androidx.test.core.app.ApplicationProvider
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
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

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class VpnStabilityAndHandoffHardeningTest {

    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val base = 1_700_000_000_000L
    private val vlessA = "vless://11111111-1111-1111-1111-111111111111@198.51.100.10:443?encryption=none&security=tls&sni=a.example.net&type=tcp#Alpha"
    private val vlessB = "vless://22222222-2222-2222-2222-222222222222@198.51.100.20:443?encryption=none&security=tls&sni=b.example.net&type=tcp#Beta"

    private val alpha = VpnProfile(id = "alpha", name = "🇩🇪 Alpha", vlessUri = vlessA, countryCode = "DE")
    private val beta = VpnProfile(id = "beta", name = "🇩🇪 Beta", vlessUri = vlessB, countryCode = "DE")

    @Before
    fun setUp() {
        val pm = ctx.getSystemService(Context.POWER_SERVICE) as PowerManager
        shadowOf(pm).setIsInteractive(true)
        shadowOf(pm).setIsPowerSaveMode(false)
        XrayCoreBridge.coreStarterOverride = null
        XrayCoreBridge.liveDelayProbeOverride = null
        XrayCoreBridge.clearRecentProxyActivity()
        VpnEventTimeline.clear()
    }

    @After
    fun tearDown() {
        XrayCoreBridge.coreStarterOverride = null
        XrayCoreBridge.liveDelayProbeOverride = null
        XrayCoreBridge.stop()
        XrayCoreBridge.clearRecentProxyActivity()
        VpnEventTimeline.clear()
    }

    private fun settings(
        rule: VpnServerSwitchRule = VpnServerSwitchRule.AUTO_BEST_MS,
        interval: Int = VpnAutoCheckInterval.NEVER.minutes,
        profiles: List<VpnProfile> = listOf(alpha, beta),
        activeId: String = "alpha",
        preferredCountry: String = "DE"
    ) = VpnSettings(
        profiles = profiles,
        activeProfileId = activeId,
        switchRule = rule,
        preferredCountryCode = preferredCountry,
        autoCheckIntervalMinutes = interval
    )

    private fun TestScope.coordinator(
        cfg: VpnSettings,
        wake: Channel<Unit>,
        force: AtomicBoolean,
        netDrop: AtomicBoolean,
        netAvail: AtomicBoolean,
        netValidated: AtomicBoolean = AtomicBoolean(true),
        switched: AtomicReference<Pair<String, String>?> = AtomicReference(null),
        healthUpdates: MutableList<VpnHealth> = mutableListOf(),
        probeProfiles: suspend (List<VpnProfile>, String) -> Map<String, Long> = { _, _ -> emptyMap() }
    ) = VpnAutoSwitchCoordinator(
        context = ctx,
        scope = backgroundScope,
        wakeSignal = wake,
        forceCheckRequested = force,
        isNetworkDropDetected = { netDrop.get() },
        clearNetworkDropDetected = { netDrop.set(false) },
        isUnderlyingNetworkAvailable = { netAvail.get() },
        isUnderlyingNetworkValidated = { netValidated.get() },
        currentSwitchRule = { cfg.switchRule },
        isLiveSession = { true },
        updateSessionState = { _, _ -> true },
        applySessionHealth = { _, transform ->
            healthUpdates += transform(VpnRuntimeSnapshot(state = VpnConnectionState.CONNECTED)).health
        },
        trackProbeEnter = {},
        trackProbeExit = {},
        onRequestImmediateCheck = {},
        onSwitchToProfile = { _, targetId, reason -> switched.set(targetId to reason) },
        clock = { base + testScheduler.currentTime },
        loadSettings = { cfg },
        probeProfiles = probeProfiles
    )

    @Test
    fun `network drop marks degraded immediately and settles across delayed regain and bounce`() = runTest {
        val wake = Channel<Unit>(Channel.CONFLATED)
        val force = AtomicBoolean(false)
        val netDrop = AtomicBoolean(false)
        val netAvail = AtomicBoolean(false)
        val netValidated = AtomicBoolean(false)
        val probeCalls = AtomicInteger(0)
        val healths = mutableListOf<VpnHealth>()
        val switched = AtomicReference<Pair<String, String>?>(null)

        XrayCoreBridge.coreStarterOverride = { _, _, _ -> Result.success({}) }
        XrayCoreBridge.start("{}", 0)
        XrayCoreBridge.liveDelayProbeOverride = { _, _ ->
            probeCalls.incrementAndGet()
            88L
        }

        val c = coordinator(settings(), wake, force, netDrop, netAvail, netValidated, switched, healths)
        val job = c.launchAutoSwitchLoop("alpha", sessionId = 1L, coreGeneration = XrayCoreBridge.currentGeneration())
        runCurrent()

        // Drop event while offline marks DEGRADED immediately without probing
        netDrop.set(true)
        wake.trySend(Unit)
        runCurrent()
        assertEquals(0, probeCalls.get())
        assertEquals(VpnHealth.DEGRADED, healths.last())

        // Delayed 5G regain followed by mid-settle 4G->5G bounce waits before probing
        netAvail.set(true)
        netDrop.set(true)
        wake.trySend(Unit)
        advanceTimeBy(1_000L)
        runCurrent()
        assertEquals("must settle before probing after regain", 0, probeCalls.get())
        netDrop.set(true) // mid-settle bounce
        advanceTimeBy(1_600L)
        runCurrent()
        assertEquals("mid-settle bounce adds second settle window", 0, probeCalls.get())
        netValidated.set(true)
        advanceTimeBy(2_000L)
        runCurrent()
        assertEquals(1, probeCalls.get())
        assertEquals(VpnHealth.OK, healths.last())
        assertNull(switched.get())
        job.cancel()
    }

    @Test
    fun `handoff with wedged live socket refreshes active server in place when fresh probe succeeds`() = runTest {
        val wake = Channel<Unit>(Channel.CONFLATED)
        val force = AtomicBoolean(false)
        val netDrop = AtomicBoolean(false)
        val netAvail = AtomicBoolean(true)
        val switched = AtomicReference<Pair<String, String>?>(null)
        val probedBatches = mutableListOf<List<String>>()

        XrayCoreBridge.coreStarterOverride = { _, _, _ -> Result.success({}) }
        XrayCoreBridge.start("{}", 0)
        XrayCoreBridge.liveDelayProbeOverride = { _, _ -> -1L }

        val c = coordinator(
            cfg = settings(rule = VpnServerSwitchRule.AUTO_BEST_MS),
            wake = wake,
            force = force,
            netDrop = netDrop,
            netAvail = netAvail,
            switched = switched,
            probeProfiles = { list, _ ->
                probedBatches += list.map { it.id }
                list.associate { it.id to if (it.id == "alpha") 110L else 60L }
            }
        )
        val job = c.launchAutoSwitchLoop("alpha", sessionId = 1L, coreGeneration = XrayCoreBridge.currentGeneration())
        runCurrent()

        netDrop.set(true)
        wake.trySend(Unit)
        advanceTimeBy(10_000L)
        runCurrent()

        assertEquals("must refresh active server in place without switching away", "alpha" to "", switched.get())
        assertEquals("should probe active server alone before considering backups", listOf(listOf("alpha")), probedBatches)
        job.cancel()
    }

    @Test
    fun `handoff fails over to backup when both live and fresh active probes fail`() = runTest {
        val wake = Channel<Unit>(Channel.CONFLATED)
        val force = AtomicBoolean(false)
        val netDrop = AtomicBoolean(false)
        val netAvail = AtomicBoolean(true)
        val switched = AtomicReference<Pair<String, String>?>(null)

        XrayCoreBridge.coreStarterOverride = { _, _, _ -> Result.success({}) }
        XrayCoreBridge.start("{}", 0)
        XrayCoreBridge.liveDelayProbeOverride = { _, _ -> -1L }

        val c = coordinator(
            cfg = settings(rule = VpnServerSwitchRule.MANUAL_FAILOVER),
            wake = wake,
            force = force,
            netDrop = netDrop,
            netAvail = netAvail,
            switched = switched,
            probeProfiles = { list, _ ->
                list.associate { it.id to if (it.id == "alpha") VpnServerSwitchEngine.DELAY_UNREACHABLE else 140L }
            }
        )
        val job = c.launchAutoSwitchLoop("alpha", sessionId = 1L, coreGeneration = XrayCoreBridge.currentGeneration())
        runCurrent()

        netDrop.set(true)
        wake.trySend(Unit)
        advanceTimeBy(10_000L)
        runCurrent()

        assertEquals("beta", switched.get()?.first)
        assertTrue(switched.get()?.second.orEmpty().contains("failed over"))
        job.cancel()
    }

    @Test
    fun `probeLiveTunnelDelay falls back and downlink proof of life respects clear`() = runTest {
        XrayCoreBridge.coreStarterOverride = { _, _, _ -> Result.success({}) }
        XrayCoreBridge.start("{}", 0)
        val urls = mutableListOf<String>()
        XrayCoreBridge.liveDelayProbeOverride = { url, _ ->
            urls += url
            if (url == VpnServerSwitchEngine.FALLBACK_PROBE_URL) 92L else -1L
        }
        val ms = VpnServiceRuntimeSupport.probeLiveTunnelDelay(
            primaryUrl = VpnServerSwitchEngine.DEFAULT_PROBE_URL,
            coreGeneration = XrayCoreBridge.currentGeneration(),
            retrySettleMs = 50L
        )
        assertEquals(92L, ms)
        assertEquals(listOf(VpnServerSwitchEngine.DEFAULT_PROBE_URL, VpnServerSwitchEngine.FALLBACK_PROBE_URL), urls)

        XrayCoreBridge.recordProxyDownlinkActivity(nowMonoMs = 1_000L)
        assertTrue(XrayCoreBridge.hasRecentProxyDownlink(withinMs = 8_000L, nowMonoMs = 5_000L))
        assertFalse(XrayCoreBridge.hasRecentProxyDownlink(withinMs = 8_000L, nowMonoMs = 10_000L))
        XrayCoreBridge.clearRecentProxyActivity()
        assertFalse(XrayCoreBridge.hasRecentProxyDownlink(withinMs = 8_000L, nowMonoMs = 5_000L))
    }

    @Test
    fun `evaluateSwitchRule applies live anti-jitter margin only while tunnel is active`() {
        val delays = mapOf("alpha" to 100L, "beta" to 88L) // 12ms gain < 20ms min margin
        listOf(
            VpnServerSwitchRule.AUTO_BEST_MS,
            VpnServerSwitchRule.COUNTRY_BEST,
            VpnServerSwitchRule.COUNTRY_FALLBACK_GLOBAL
        ).forEach { rule ->
            val cfg = settings(rule = rule)
            val cold = VpnServerSwitchEngine.evaluateSwitchRule(cfg, "alpha", delays, liveTunnelActive = false)
            assertTrue("$rule cold start picks lower ms", cold.shouldSwitch)
            assertEquals("beta", cold.targetProfile?.id)

            val live = VpnServerSwitchEngine.evaluateSwitchRule(cfg, "alpha", delays, liveTunnelActive = true)
            assertFalse("$rule live tunnel must ignore minor jitter", live.shouldSwitch)
            assertEquals("alpha", live.targetProfile?.id)
        }
        val bigGain = VpnServerSwitchEngine.evaluateSwitchRule(
            settings(rule = VpnServerSwitchRule.AUTO_BEST_MS),
            "alpha",
            mapOf("alpha" to 200L, "beta" to 170L), // 30ms >= max(20, 24)
            liveTunnelActive = true
        )
        assertTrue(bigGain.shouldSwitch)
        assertEquals("beta", bigGain.targetProfile?.id)
    }

    @Test
    fun `resolveInitialProfile ignores stale negative cache for manual failover and smart sticky`() {
        val now = 1_000_000L
        val staleBadAlpha = alpha.copy(lastRealDelayMs = VpnServerSwitchEngine.DELAY_UNREACHABLE, lastDelayCheckedAtMs = now - 120_000L)
        val recentBadAlpha = alpha.copy(lastRealDelayMs = VpnServerSwitchEngine.DELAY_UNREACHABLE, lastDelayCheckedAtMs = now - 10_000L)
        val goodBeta = beta.copy(lastRealDelayMs = 80L, lastDelayCheckedAtMs = now - 10_000L)

        val manual = VpnServiceRuntimeSupport.resolveInitialProfile(
            settings = settings(rule = VpnServerSwitchRule.MANUAL_FAILOVER, profiles = listOf(recentBadAlpha, goodBeta), activeId = "alpha"),
            requestedProfileId = "alpha",
            isAdBlockOnly = false,
            honorSwitchRule = true,
            switchReason = "",
            nowMs = now
        )
        assertEquals("MANUAL_FAILOVER should still try the selected server live first", "alpha", manual.profile?.id)

        val stickyStale = VpnServiceRuntimeSupport.resolveInitialProfile(
            settings = settings(rule = VpnServerSwitchRule.SMART_STICKY, profiles = listOf(staleBadAlpha, goodBeta), activeId = "alpha"),
            requestedProfileId = "alpha",
            isAdBlockOnly = false,
            honorSwitchRule = true,
            switchReason = "",
            nowMs = now
        )
        assertEquals("SMART_STICKY should ignore >90s negative cache", "alpha", stickyStale.profile?.id)

        val stickyFreshFail = VpnServiceRuntimeSupport.resolveInitialProfile(
            settings = settings(rule = VpnServerSwitchRule.SMART_STICKY, profiles = listOf(recentBadAlpha, goodBeta), activeId = "alpha"),
            requestedProfileId = "alpha",
            isAdBlockOnly = false,
            honorSwitchRule = true,
            switchReason = "",
            nowMs = now
        )
        assertEquals("SMART_STICKY can still avoid a freshly failed server", "beta", stickyFreshFail.profile?.id)
    }

    @Test
    fun `networkMonitor snapshotNetworks returns only the single primary ordered network`() {
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val monitor = VpnNetworkMonitor(cm, onOrderChanged = {}, onNetworkLost = {})
        assertNull(monitor.snapshotNetworks())
        assertTrue(monitor.isPrimaryValidated())

        val field = VpnNetworkMonitor::class.java.getDeclaredField("lastAppliedOrder").apply { isAccessible = true }
        val primary: Network? = cm.activeNetwork
        if (primary != null) {
            field.set(monitor, listOf(primary, primary))
            val snap = monitor.snapshotNetworks()
            assertEquals(1, snap?.size)
            assertEquals(primary, snap?.firstOrNull())
        }
    }
}
