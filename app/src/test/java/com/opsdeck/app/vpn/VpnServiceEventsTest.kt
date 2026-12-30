package com.opsdeck.app.vpn

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import androidx.test.core.app.ApplicationProvider
import com.opsdeck.app.model.AppContainer
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController

/** What comes in while the service is busy. The real service in Proxy only mode; only the native core is replaced. */
@RunWith(RobolectricTestRunner::class)
class VpnServiceEventsTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private var controller: ServiceController<OpsDeckVpnService>? = null
    private val running = AtomicInteger()
    private val started = Collections.synchronizedList(mutableListOf<String>())
    private var startId = 0

    /** What a start of the core does before it is up; may wait. */
    @Volatile
    private var onStart: (server: String) -> Result<Unit> = { Result.success(Unit) }

    private fun server(id: String, extra: String = "security=tls&sni=$id.example.net&type=tcp") =
        VpnProfile(id = id, name = id, vlessUri = "vless://00000000-0000-4000-8000-000000000001@$id.example.net:443?encryption=none&$extra#$id")

    @Before
    fun setUp() {
        AppContainer.get(ctx).securityPreferences.saveVpnSettings(
            VpnSettings(
                profiles = listOf(server("alpha"), server("beta"), server("gamma"), server("broken", "security=tls&type=quic")), activeProfileId = "alpha",
                adBlockEnabled = false, tunnelMode = VpnTunnelMode.PROXY_ONLY, switchRule = VpnServerSwitchRule.MANUAL_FAILOVER,
                autoCheckIntervalMinutes = VpnAutoCheckInterval.NEVER.minutes
            )
        )
        XrayCoreBridge.coreAvailableOverride = { true }
        XrayCoreBridge.liveDelayProbeOverride = { _, _ -> 40L }
        XrayCoreBridge.coreStarterOverride = { json, _, _ ->
            val id = Regex(""""address":"(\w+)\.example\.net"""").find(json)?.groupValues?.get(1).orEmpty()
            started += id
            onStart(id).map {
                running.incrementAndGet();
                { running.decrementAndGet(); Unit }
            }
        }
        OpsDeckVpnService.resetStateForTests()
        controller = Robolectric.buildService(OpsDeckVpnService::class.java).create()
    }

    @After
    fun tearDown() {
        runCatching { controller?.destroy() }
        XrayCoreBridge.coreStarterOverride = null
        XrayCoreBridge.coreAvailableOverride = null
        XrayCoreBridge.liveDelayProbeOverride = null
        XrayCoreBridge.stop()
        VpnServiceRuntimeSupport.setUserWantsVpn(ctx, false)
        OpsDeckVpnService.resetStateForTests()
        VpnEventTimeline.clear()
    }

    private fun send(intent: Intent) = checkNotNull(controller).get().onStartCommand(intent, 0, ++startId)

    private fun tap(id: String, unattended: Boolean = false) = send(
        Intent(ctx, OpsDeckVpnService::class.java).setAction(OpsDeckVpnService.ACTION_START).putExtra(OpsDeckVpnService.EXTRA_PROFILE_ID, id)
            .putExtra(OpsDeckVpnService.EXTRA_HONOR_SWITCH_RULE, false).putExtra(OpsDeckVpnService.EXTRA_UNATTENDED, unattended)
    )

    private fun tapStop() = send(Intent(ctx, OpsDeckVpnService::class.java).setAction(OpsDeckVpnService.ACTION_STOP))

    private val now: VpnRuntimeSnapshot get() = OpsDeckVpnService.state.value
    private fun isConnectedTo(id: String) = now.state == VpnConnectionState.CONNECTED && now.activeProfileId == id

    private fun await(what: String, ms: Long = 10_000L, ok: () -> Boolean) {
        val end = System.currentTimeMillis() + ms
        while (!ok()) {
            if (System.currentTimeMillis() > end) throw AssertionError("$what: $now, cores: ${running.get()}, started: $started")
            Thread.sleep(10)
        }
    }

    private fun connectTo(id: String): Long {
        tap(id)
        await("connected to $id") { isConnectedTo(id) }
        return now.sessionId
    }

    @Test
    fun `a stop during a start wins and is visible until the core has ended`() {
        val inStart = CountDownLatch(1)
        val release = CountDownLatch(1)
        onStart = {
            inStart.countDown()
            release.await(10, TimeUnit.SECONDS)
            Result.success(Unit)
        }
        tap("alpha")
        assertTrue(inStart.await(10, TimeUnit.SECONDS))
        assertEquals(VpnConnectionState.CONNECTING, now.state)
        tapStop()
        assertEquals("at once", VpnPhase.STOPPING, now.phase)
        await("off") { now.state == VpnConnectionState.DISCONNECTED }
        // The core comes up after all
        release.countDown()
        await("no core") { running.get() == 0 && !XrayCoreBridge.isRunning() }
        Thread.sleep(300)
        assertEquals(VpnConnectionState.DISCONNECTED, now.state)
        assertEquals(VpnPhase.USUAL, now.phase)
        assertFalse(OpsDeckVpnService.isOnOrStarting)
    }

    @Test
    fun `two starts in a row end on the second one with one core`() {
        val release = CountDownLatch(1)
        onStart = {
            if (it == "alpha") release.await(10, TimeUnit.SECONDS)
            Result.success(Unit)
        }
        tap("alpha")
        await("the first start reaches the core") { "alpha" in started }
        tap("beta")
        release.countDown()
        await("connected") { isConnectedTo("beta") }
        await("the late core ended") { running.get() == 1 }
        Thread.sleep(300)
        assertTrue(isConnectedTo("beta"))
    }

    @Test
    fun `turning on again while it turns off connects`() {
        connectTo("alpha")
        repeat(5) {
            tapStop()
            tap("beta")
        }
        await("connected") { isConnectedTo("beta") }
        assertEquals(1, running.get())
        assertEquals(VpnPhase.USUAL, now.phase)
        assertTrue(VpnServiceRuntimeSupport.userWantsVpn(ctx))
    }

    @Test
    fun `an unattended start waits visibly and a stop ends the wait`() {
        onStart = { Result.failure(IllegalStateException("not now")) }
        tap("alpha", unattended = true)
        await("waiting") { now.phase == VpnPhase.WAITING }
        assertEquals(VpnConnectionState.CONNECTING, now.state)
        assertTrue(OpsDeckVpnService.isOnOrStarting)
        tapStop()
        await("off") { now.state == VpnConnectionState.DISCONNECTED }
        onStart = { Result.success(Unit) }
        // The next try would come after 5 s
        Thread.sleep(5_500)
        assertEquals(listOf("alpha"), started.toList())
        assertEquals(VpnConnectionState.DISCONNECTED, now.state)
    }

    @Test
    fun `an unattended start connects at the next try`() {
        var failures = 1
        onStart = { if (failures-- > 0) Result.failure(IllegalStateException("not now")) else Result.success(Unit) }
        tap("alpha", unattended = true)
        await("waiting") { now.phase == VpnPhase.WAITING }
        await("connected") { isConnectedTo("alpha") }
        assertEquals(VpnPhase.USUAL, now.phase)
    }

    @Test
    fun `the VPN that another app takes while it waits stays off`() {
        onStart = { Result.failure(IllegalStateException("not now")) }
        tap("alpha", unattended = true)
        await("waiting") { now.phase == VpnPhase.WAITING }
        checkNotNull(controller).get().onRevoke()
        assertEquals("said at once", VpnConnectionState.DISCONNECTED, now.state)
        assertTrue(now.statusMessage, "another VPN" in now.statusMessage)
        Thread.sleep(500)
        assertTrue(now.statusMessage, "another VPN" in now.statusMessage)
        assertFalse(OpsDeckVpnService.isOnOrStarting)
    }

    @Test
    fun `a server that cannot be used after fast taps gives the running connection back`() {
        val session = connectTo("alpha")
        val held = CountDownLatch(1)
        val release = CountDownLatch(1)
        AppContainer.get(ctx).securityPreferences.updateVpnSettings { it.copy(adBlockEnabled = true) }
        // The start of beta waits for the ad lists
        Thread { synchronized(GeositeAdsReader) { held.countDown(); release.await(10, TimeUnit.SECONDS) } }.start()
        held.await()
        tap("beta")
        Thread.sleep(300)
        tap("broken")
        release.countDown()
        await("still connected") { isConnectedTo("alpha") && "Could not use broken" in now.statusMessage }
        assertEquals("the same connection", session, now.sessionId)
        assertEquals(1, running.get())
        assertEquals(listOf("alpha"), started.toList())
    }

    @Test
    fun `a network that is lost during a change of server is noticed by the new connection`() {
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val network = checkNotNull(cm.activeNetwork)
        val callbacks = { shadowOf(cm).networkCallbacks.toList() }
        connectTo("alpha")
        callbacks().forEach { it.onAvailable(network) }
        await("checked") { now.health == VpnHealth.OK }
        val inStart = CountDownLatch(1)
        val release = CountDownLatch(1)
        onStart = {
            inStart.countDown()
            release.await(10, TimeUnit.SECONDS)
            Result.success(Unit)
        }
        val old = callbacks()
        tap("beta")
        assertTrue(inStart.await(10, TimeUnit.SECONDS))
        // Late reports of the watch that belonged to the old connection
        old.forEach { it.onLost(network) }
        release.countDown()
        await("connected") { isConnectedTo("beta") }
        // Reports of the new one
        callbacks().forEach { it.onAvailable(network) }
        callbacks().forEach { it.onLost(network) }
        await("no network") { now.health == VpnHealth.DEGRADED }
        assertEquals("a lost network is no reason for another server", listOf("alpha", "beta"), started.toList())
        callbacks().forEach { it.onAvailable(network) }
        await("back", ms = 15_000L) { now.health == VpnHealth.OK }
        assertTrue(isConnectedTo("beta"))
    }

    @Test
    fun `the end of the service during a start leaves no core behind`() {
        val inStart = CountDownLatch(1)
        val release = CountDownLatch(1)
        onStart = {
            inStart.countDown()
            release.await(10, TimeUnit.SECONDS)
            Result.success(Unit)
        }
        tap("alpha")
        assertTrue(inStart.await(10, TimeUnit.SECONDS))
        checkNotNull(controller).destroy()
        controller = null
        assertEquals(VpnConnectionState.DISCONNECTED, now.state)
        assertFalse("a start that ended with the service is not on the way any more", OpsDeckVpnService.isOnOrStarting)
        release.countDown()
        Thread.sleep(500)
        await("no core") { running.get() == 0 }
        assertEquals(VpnConnectionState.DISCONNECTED, now.state)
    }
}
