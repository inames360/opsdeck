package com.opsdeck.app.vpn

import android.content.Context
import android.os.PowerManager
import androidx.test.core.app.ApplicationProvider
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/** 1.0.0-rc.4 V4/V5/V6: auto-switch loop and traffic monitor battery behaviour on virtual time. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class Rc4VpnBatteryLoopTest {

    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val base = 1_700_000_000_000L

    @Before
    fun screenOn() {
        val pm = ctx.getSystemService(Context.POWER_SERVICE) as PowerManager
        shadowOf(pm).setIsInteractive(true)
        shadowOf(pm).setIsPowerSaveMode(false)
    }

    @After
    fun tearDown() {
        XrayCoreBridge.outboundStatsOverride = null
    }

    /** A profile without a usable URI is never probed through the native core, so the round stays on the JVM. */
    private fun settings(intervalMinutes: Int) = VpnSettings(
        profiles = listOf(VpnProfile(id = "alpha", name = "alpha", vlessUri = "")),
        activeProfileId = "alpha",
        switchRule = VpnServerSwitchRule.AUTO_BEST_MS,
        autoCheckIntervalMinutes = intervalMinutes
    )

    private class Harness(
        val coordinator: VpnAutoSwitchCoordinator,
        val force: AtomicBoolean,
        val activeProbes: AtomicInteger,
        val healthWrites: AtomicInteger
    )

    private fun TestScope.harness(settings: VpnSettings, networkAvailable: Boolean): Harness {
        val force = AtomicBoolean(false)
        val probes = AtomicInteger(0)
        val health = AtomicInteger(0)
        val coordinator = VpnAutoSwitchCoordinator(
            context = ctx,
            scope = backgroundScope,
            wakeSignal = Channel(Channel.CONFLATED),
            forceCheckRequested = force,
            isNetworkDropDetected = { false },
            clearNetworkDropDetected = {},
            isUnderlyingNetworkAvailable = { networkAvailable },
            currentSwitchRule = { settings.switchRule },
            isLiveSession = { true },
            updateSessionState = { _, _ -> true },
            applySessionHealth = { _, _ -> health.incrementAndGet() },
            trackProbeEnter = { probes.incrementAndGet() },
            trackProbeExit = { probes.decrementAndGet() },
            onRequestImmediateCheck = {},
            onSwitchToProfile = { _, _, _ -> },
            onManualLockUnreachable = { _, _, _, _ -> },
            clock = { base + testScheduler.currentTime },
            loadSettings = { settings }
        )
        return Harness(coordinator, force, probes, health)
    }

    @Test
    fun `all servers down backoff does not count as an active probe`() = runTest {
        val h = harness(settings(10), networkAvailable = true)
        // Generation -1 never matches, so the live probe fails at once: every server is "down"
        val job = h.coordinator.launchAutoSwitchLoop("alpha", sessionId = 1L, coreGeneration = -1L)
        h.force.set(true)
        runCurrent()
        assertEquals("one all-down round ran", 1, h.healthWrites.get())
        assertEquals("backoff must not hold the probe tracker (starves FleetSync/AI workers)", 0, h.activeProbes.get())
        advanceTimeBy(10_000L)
        assertEquals(0, h.activeProbes.get())
        job.cancel()
    }

    @Test
    fun `no underlying network waits a full interval instead of every floor interval`() = runTest {
        val h = harness(settings(10), networkAvailable = false)
        val job = h.coordinator.launchAutoSwitchLoop("alpha", sessionId = 1L, coreGeneration = -1L)
        advanceTimeBy(60L * 60_000L + 1_000L)
        val wakes = h.healthWrites.get()
        assertTrue("expected ~6 wakes in an hour with a 10-minute interval, got $wakes", wakes in 5..7)
        job.cancel()
    }

    @Test
    fun `cooldown live checks advance the interval`() = runTest {
        val h = harness(settings(1), networkAvailable = true)
        h.coordinator.lastAutoSwitchAtMs = base
        val job = h.coordinator.launchAutoSwitchLoop("alpha", sessionId = 1L, coreGeneration = -1L)
        // Switch cooldown is 120 s; a 1-minute interval makes one live-only check at 60 s, the next at 120 s
        advanceTimeBy(119_000L)
        assertEquals(1, h.healthWrites.get())
        job.cancel()
    }

    @Test
    fun `screen on drains Xray counters into totals but not into the rate`() = runTest {
        val pm = ctx.getSystemService(Context.POWER_SERVICE) as PowerManager
        shadowOf(pm).setIsInteractive(false)
        val screen = MutableStateFlow(false)
        val pendingWhileOff = XrayCoreBridge.OutboundStatsDelta(proxyRxBytes = 300_000_000L, proxyTxBytes = 9_000_000L)
        val queries = AtomicInteger(0)
        XrayCoreBridge.outboundStatsOverride = {
            if (queries.getAndIncrement() == 0) pendingWhileOff else XrayCoreBridge.OutboundStatsDelta()
        }
        var published: VpnRuntimeSnapshot? = null
        val monitor = VpnTrafficMonitor(
            context = ctx,
            scope = backgroundScope,
            screenInteractiveFlow = screen,
            hasScreenStateReceiver = { true },
            isLiveSession = { true },
            updateSessionState = { _, transform ->
                published = transform(VpnRuntimeSnapshot(state = VpnConnectionState.CONNECTED))
                true
            },
            onWatchdogRecover = {}
        )
        val job = monitor.start(
            sessionId = 1L,
            profileId = "alpha",
            profileName = "alpha",
            routingMode = VpnRoutingMode.GLOBAL_NO_ROUTING,
            adBlockOn = false,
            perAppSummary = "",
            lowPower = false,
            updateNotification = false
        )
        runCurrent()
        shadowOf(pm).setIsInteractive(true)
        screen.value = true
        runCurrent()
        advanceTimeBy(3_500L)
        runCurrent()
        val snap = published ?: throw AssertionError("no sample published after screen on")
        assertEquals("bytes counted while the screen was off are not a speed", 0L, snap.proxyRxBytesPerSec)
        assertEquals(0L, snap.proxyTxBytesPerSec)
        assertEquals(300_000_000L, snap.proxyTotalRxBytes)
        assertEquals(9_000_000L, snap.proxyTotalTxBytes)
        job.cancel()
    }

    @Test
    fun `idle zero-rate ticks skip redundant snapshot allocations even when live notifications are off`() = runTest {
        XrayCoreBridge.outboundStatsOverride = { XrayCoreBridge.OutboundStatsDelta() }
        val writes = AtomicInteger(0)
        val monitor = VpnTrafficMonitor(
            context = ctx,
            scope = backgroundScope,
            screenInteractiveFlow = MutableStateFlow(true),
            hasScreenStateReceiver = { true },
            isLiveSession = { true },
            updateSessionState = { _, _ ->
                writes.incrementAndGet()
                true
            },
            onWatchdogRecover = {}
        )
        val job = monitor.start(
            sessionId = 1L,
            profileId = "alpha",
            profileName = "alpha",
            routingMode = VpnRoutingMode.GLOBAL_NO_ROUTING,
            adBlockOn = false,
            perAppSummary = "",
            lowPower = false,
            updateNotification = false
        )
        advanceTimeBy(35_000L)
        runCurrent()
        assertEquals("Only the initial transition to 0 B/s should write a snapshot", 1, writes.get())
        job.cancel()
    }

    @Test
    fun `failed forced check during switch cooldown defers full failover until cooldown expires`() = runTest {
        val onDropSettings = settings(VpnAutoCheckInterval.ON_DISCONNECT_ONLY.minutes).copy(
            switchRule = VpnServerSwitchRule.MANUAL_FAILOVER
        )
        val h = harness(onDropSettings, networkAvailable = true)
        h.coordinator.lastAutoSwitchAtMs = base
        h.force.set(true)
        val job = h.coordinator.launchAutoSwitchLoop("alpha", sessionId = 1L, coreGeneration = -1L)
        runCurrent()
        assertEquals("forced check inside cooldown runs live-only verification first", 1, h.healthWrites.get())
        advanceTimeBy(119_000L)
        runCurrent()
        assertEquals("must wait out switch cooldown before retrying full failover", 1, h.healthWrites.get())
        advanceTimeBy(2_000L)
        runCurrent()
        assertEquals("deferred full failover check must run once cooldown expires even in On Drop mode", 2, h.healthWrites.get())
        job.cancel()
    }
}
