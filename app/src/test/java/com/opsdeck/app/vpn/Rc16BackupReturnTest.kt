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
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/** 1.1.0-rc.16: a backup is only used until the user's own server works again. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class Rc16BackupReturnTest {

    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val base = 1_700_000_000_000L
    private val minute = 60_000L
    private val pm get() = ctx.getSystemService(Context.POWER_SERVICE) as PowerManager
    private fun server(id: String) = VpnProfile(
        id = id, name = id, countryCode = "DE",
        vlessUri = "vless://11111111-2222-3333-4444-555555555555@$id.example.net:443?security=tls&type=ws&sni=$id.example.net"
    )

    /** "own" is the user's server. The checks of the running tunnel are far away, so only the way back is seen. */
    private val settings = VpnSettings(
        profiles = listOf(server("own"), server("backup")), activeProfileId = "own",
        switchRule = VpnServerSwitchRule.MANUAL_FAILOVER, autoCheckIntervalMinutes = VpnAutoCheckInterval.NEVER.minutes
    )

    @Before
    fun screenOn() {
        shadowOf(pm).setIsInteractive(true)
        shadowOf(pm).setIsPowerSaveMode(false)
    }

    private inner class Run(val scope: TestScope, var settings: VpnSettings) {
        var answers = mapOf("backup" to 80L)
        var isOnline = true
        val force = AtomicBoolean(false)
        val probes = mutableListOf<Pair<Long, List<String>>>()
        val switches = mutableListOf<Pair<Long, String>>()
        val reasons = mutableListOf<String>()
        val now get() = scope.testScheduler.currentTime
        val coordinator = VpnAutoSwitchCoordinator(
            context = ctx, scope = scope.backgroundScope, wakeSignal = Channel(Channel.CONFLATED), forceCheckRequested = force,
            isNetworkDropDetected = { false }, clearNetworkDropDetected = {}, isUnderlyingNetworkAvailable = { isOnline },
            currentSwitchRule = { settings.switchRule }, isLiveSession = { true }, updateSessionState = { _, _ -> true },
            applySessionHealth = { _, _ -> }, trackProbeEnter = {}, trackProbeExit = {}, onRequestImmediateCheck = {},
            onSwitchToProfile = { _, id, reason ->
                switches += now / minute to id
                reasons += reason
            },
            clock = { base + now }, loadSettings = { settings },
            probeProfiles = { list, _ ->
                probes += now / minute to list.map { it.id }
                list.associate { it.id to (answers[it.id] ?: VpnServerSwitchEngine.DELAY_UNREACHABLE) }
            }
        )

        fun start(profileId: String) = coordinator.launchAutoSwitchLoop(profileId, 1L, -1L)
    }

    private fun TestScope.run(settings: VpnSettings = this@Rc16BackupReturnTest.settings): Run {
        AppContainer.get(ctx).securityPreferences.saveVpnSettings(settings)
        return Run(this, settings)
    }

    @Test
    fun `the VPN goes back once the own server answered three times`() = runTest {
        val r = run()
        r.start("backup")
        advanceTimeBy(11 * minute)
        assertEquals("only the own server is asked", listOf(5L to listOf("own"), 10L to listOf("own")), r.probes)
        r.answers = mapOf("own" to 60L, "backup" to 80L)
        advanceTimeBy(5 * minute)
        assertTrue("not after one answer", r.switches.isEmpty())
        advanceTimeBy(2 * minute)
        assertEquals(listOf(17L to "own"), r.switches)
        assertTrue(r.reasons.single(), r.reasons.single().startsWith("Your server own works again"))
    }

    @Test
    fun `a server that comes and goes does not move the VPN`() = runTest {
        val r = run()
        r.start("backup")
        repeat(40) {
            r.answers = if (it % 3 == 2) emptyMap() else mapOf("own" to 60L)
            val before = r.probes.size
            while (r.probes.size == before) advanceTimeBy(1_000L)
        }
        assertTrue(r.switches.isEmpty())
    }

    @Test
    fun `with the backup turned off the VPN still goes back to the own server`() = runTest {
        val r = run(settings.copy(switchRule = VpnServerSwitchRule.MANUAL_STRICT))
        r.answers = mapOf("own" to 60L)
        r.start("backup")
        advanceTimeBy(8 * minute)
        assertEquals(listOf("own"), r.switches.map { it.second })
    }

    @Test
    fun `other choices and other states test nothing`() = runTest {
        val away = listOf(
            settings.copy(switchRule = VpnServerSwitchRule.SMART_STICKY),
            settings.copy(activeProfileId = "backup"),
            settings.copy(activeProfileId = "gone")
        ).map { s -> run(s).also { it.answers = mapOf("own" to 60L); it.start("backup") } }
        val offline = run().also { it.isOnline = false; it.answers = mapOf("own" to 60L); it.start("backup") }
        advanceTimeBy(60 * minute)
        (away + offline).forEach { assertTrue("${it.settings.switchRule} ${it.probes}", it.probes.isEmpty() && it.switches.isEmpty()) }
        offline.isOnline = true
        advanceTimeBy(8 * minute)
        assertEquals(listOf("own"), offline.switches.map { it.second })
    }

    @Test
    fun `with the screen off the own server is tested less often`() = runTest {
        shadowOf(pm).setIsInteractive(false)
        val r = run()
        r.start("backup")
        advanceTimeBy(61 * minute)
        assertEquals(listOf(15L, 30L, 45L, 60L), r.probes.map { it.first })
    }

    @Test
    fun `an own server that answers but carries no traffic gives way to the backup at once`() = runTest {
        val r = run()
        r.answers = mapOf("own" to 60L, "backup" to 80L)
        val onBackup = r.start("backup")
        advanceTimeBy(8 * minute)
        assertEquals(listOf("own"), r.switches.map { it.second })
        onBackup.cancel()
        // As in the service, which notes every switch with a reason
        r.coordinator.lastAutoSwitchAtMs = base + r.now
        val onOwn = r.start("own")
        r.force.set(true)
        advanceTimeBy(5_000L)
        assertEquals("the live tunnel of a test never answers", listOf("own", "backup"), r.switches.map { it.second })
        onOwn.cancel()

        // The next try waits twice as long
        val again = r.now
        r.probes.clear()
        r.start("backup")
        advanceTimeBy(30 * minute)
        assertEquals(10L, r.probes.first().first - again / minute)
    }

    @Test
    fun `the wait grows with every setback and starts over once a return held`() {
        var now = base
        val back = VpnBackupReturn { now }
        fun waitOnBackup(): Long {
            back.onSessionStart("backup")
            return (back.nextTestAtMs(settings, isScreenOn = true) - now) / minute
        }
        val waits = mutableListOf(waitOnBackup())
        repeat(5) {
            back.onReturn("own")
            back.onSessionStart("own")
            assertTrue(back.isOnTrial("own"))
            assertEquals(Long.MAX_VALUE, back.nextTestAtMs(settings, isScreenOn = true))
            now += 10 * minute
            assertFalse(back.isOnTrial("own"))
            waits += waitOnBackup()
        }
        assertEquals(listOf(5L, 10L, 20L, 40L, 60L, 60L), waits)
        back.onReturn("own")
        back.onSessionStart("own")
        now += 31 * minute
        assertEquals(5L, waitOnBackup())
    }
}
