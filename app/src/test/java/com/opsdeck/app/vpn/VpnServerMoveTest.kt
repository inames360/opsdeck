package com.opsdeck.app.vpn

import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import com.opsdeck.app.model.AppContainer
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.android.controller.ServiceController

/** A change of server inside the running core, with the real service. Only the native core is replaced. */
@RunWith(RobolectricTestRunner::class)
class VpnServerMoveTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private var controller: ServiceController<OpsDeckVpnService>? = null
    private val started = Collections.synchronizedList(mutableListOf<String>())
    private val asked = Collections.synchronizedList(mutableListOf<String>())
    private var startId = 0

    /** What the core says to a request to use another server. */
    @Volatile
    private var onAsked: (outbound: String) -> Boolean = { true }

    private fun server(id: String) = VpnProfile(
        id = id, name = id, vlessUri = "vless://00000000-0000-4000-8000-000000000001@$id.example.net:443?encryption=none&security=tls&sni=$id.example.net&type=tcp#$id"
    )

    private val prefs get() = AppContainer.get(ctx).securityPreferences

    @Before
    fun setUp() {
        prefs.saveVpnSettings(
            VpnSettings(
                profiles = listOf(server("alpha"), server("beta"), server("gamma")), activeProfileId = "alpha", adBlockEnabled = false,
                tunnelMode = VpnTunnelMode.PROXY_ONLY, switchRule = VpnServerSwitchRule.MANUAL_FAILOVER,
                autoCheckIntervalMinutes = VpnAutoCheckInterval.NEVER.minutes
            )
        )
        XrayCoreBridge.coreAvailableOverride = { true }
        XrayCoreBridge.liveDelayProbeOverride = { _, _ -> 40L }
        XrayCoreBridge.coreStarterOverride = { json, _, _ ->
            started += Regex(""""address":"(\w+)\.example\.net"""").find(json)?.groupValues?.get(1).orEmpty()
            Result.success({ })
        }
        XrayRouteControl.useOverride = { switch, outbound ->
            asked += "$switch $outbound"
            onAsked(outbound)
        }
        OpsDeckVpnService.resetStateForTests()
        controller = Robolectric.buildService(OpsDeckVpnService::class.java).create()
        tap("alpha")
        await("connected") { isConnectedTo("alpha") }
        // Without an interface the app has no login for the core, so the backups are named here
        MainServerSwitch.loaded = MainServers(prefs.loadVpnSettings(), "alpha", setOf("beta"))
    }

    @After
    fun tearDown() {
        runCatching { controller?.destroy() }
        XrayRouteControl.useOverride = null
        XrayCoreBridge.coreStarterOverride = null
        XrayCoreBridge.coreAvailableOverride = null
        XrayCoreBridge.liveDelayProbeOverride = null
        XrayCoreBridge.stop()
        MainServerSwitch.loaded = null
        VpnServiceRuntimeSupport.setUserWantsVpn(ctx, false)
        OpsDeckVpnService.resetStateForTests()
        VpnEventTimeline.clear()
    }

    private fun send(intent: Intent) = checkNotNull(controller).get().onStartCommand(intent, 0, ++startId)

    private fun tap(id: String) = send(
        Intent(ctx, OpsDeckVpnService::class.java).setAction(OpsDeckVpnService.ACTION_START)
            .putExtra(OpsDeckVpnService.EXTRA_PROFILE_ID, id).putExtra(OpsDeckVpnService.EXTRA_HONOR_SWITCH_RULE, false)
    )

    private val now: VpnRuntimeSnapshot get() = OpsDeckVpnService.state.value
    private fun isConnectedTo(id: String) = now.state == VpnConnectionState.CONNECTED && now.activeProfileId == id
    private fun inCore(id: String) = "route-main ${if (id == "alpha") "proxy" else TrafficRouteTags.serverTag(id)}"

    private fun await(what: String, ok: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000L
        while (!ok()) {
            if (System.currentTimeMillis() > end) throw AssertionError("$what: $now, started: $started, asked: $asked")
            Thread.sleep(10)
        }
    }

    @Test
    fun `a loaded server is used without a new core and the way back too`() {
        val first = now.sessionId
        val seen = Collections.synchronizedSet(mutableSetOf<VpnConnectionState>())
        val watch = kotlin.concurrent.thread { while (!Thread.currentThread().isInterrupted) seen += now.state }
        tap("beta")
        await("on beta") { isConnectedTo("beta") }
        assertTrue("the checks begin again for the new server", now.sessionId > first)
        await("tested") { now.health == VpnHealth.OK }
        tap("alpha")
        await("on alpha") { isConnectedTo("alpha") }
        watch.interrupt()
        watch.join()
        assertEquals(listOf(inCore("beta"), inCore("alpha")), asked)
        assertEquals("one core for all of it", listOf("alpha"), started)
        assertEquals("never without a connection", setOf(VpnConnectionState.CONNECTED), seen.toSet())
    }

    @Test
    fun `the automatic change uses it too`() {
        val coordinator = OpsDeckVpnService::class.java.getDeclaredMethod("getAutoSwitchCoordinator").apply { isAccessible = true }.invoke(controller?.get())
            as VpnAutoSwitchCoordinator
        val before = now.sessionId
        coordinator.onSwitchToProfile(before, "beta", "alpha does not answer")
        await("on beta") { isConnectedTo("beta") }
        assertEquals("alpha does not answer", now.lastSwitchReason)
        assertTrue("a cooldown as after every automatic change", coordinator.lastAutoSwitchAtMs > 0L)
        // A late wish of the checks from before
        coordinator.onSwitchToProfile(before, "gamma", "late")
        Thread.sleep(200)
        assertTrue(isConnectedTo("beta"))
        assertEquals(listOf("alpha"), started)
    }

    @Test
    fun `the server gets a core of its own when the core refuses the move`() {
        onAsked = { false }
        tap("beta")
        await("on beta") { isConnectedTo("beta") }
        assertEquals(listOf("alpha", "beta"), started)
        assertNull("the new core has other servers", MainServerSwitch.loaded)
    }

    @Test
    fun `other servers and other settings need a new core`() {
        tap("gamma")
        await("on gamma") { isConnectedTo("gamma") }
        assertEquals(listOf("alpha", "gamma"), started)
        MainServerSwitch.loaded = MainServers(prefs.loadVpnSettings(), "gamma", setOf("beta"))
        prefs.updateVpnSettings { it.copy(customAllowedDomains = listOf("good.example.com")) }
        tap("beta")
        await("on beta") { isConnectedTo("beta") }
        assertEquals(listOf("alpha", "gamma", "beta"), started)
        assertEquals(emptyList<String>(), asked)
    }

    @Test
    fun `the same server again makes a new connection`() {
        tap("alpha")
        await("a second core") { started.size == 2 && isConnectedTo("alpha") }
        assertEquals(emptyList<String>(), asked)
    }

    @Test
    fun `a stop during the move wins`() {
        val inMove = CountDownLatch(1)
        val release = CountDownLatch(1)
        onAsked = {
            inMove.countDown()
            release.await(10, TimeUnit.SECONDS)
        }
        tap("beta")
        assertTrue(inMove.await(10, TimeUnit.SECONDS))
        send(Intent(ctx, OpsDeckVpnService::class.java).setAction(OpsDeckVpnService.ACTION_STOP))
        release.countDown()
        await("off") { now.state == VpnConnectionState.DISCONNECTED && !XrayCoreBridge.isRunning() }
        Thread.sleep(200)
        assertEquals(VpnConnectionState.DISCONNECTED, now.state)
        assertFalse(OpsDeckVpnService.isOnOrStarting)
        assertNull(MainServerSwitch.loaded)
    }

    @Test
    fun `another choice during the move ends on the last one`() {
        val inMove = CountDownLatch(1)
        val release = CountDownLatch(1)
        onAsked = {
            inMove.countDown()
            release.await(10, TimeUnit.SECONDS)
        }
        tap("beta")
        assertTrue(inMove.await(10, TimeUnit.SECONDS))
        tap("alpha")
        tap("gamma")
        release.countDown()
        await("on gamma") { isConnectedTo("gamma") }
        Thread.sleep(200)
        assertTrue(isConnectedTo("gamma"))
        assertEquals(listOf("alpha", "gamma"), started)
    }

    @Test
    fun `a server that cannot be used leaves what runs, on the server it says`() {
        prefs.updateVpnSettings { it.copy(profiles = it.profiles + server("broken").copy(vlessUri = "vless://00000000-0000-4000-8000-000000000001@broken.example.net:443?security=tls&type=quic")) }
        MainServerSwitch.loaded = MainServers(prefs.loadVpnSettings(), "alpha", setOf("beta"))
        val inMove = CountDownLatch(1)
        val release = CountDownLatch(1)
        onAsked = {
            inMove.countDown()
            release.await(10, TimeUnit.SECONDS)
        }
        tap("beta")
        assertTrue(inMove.await(10, TimeUnit.SECONDS))
        tap("broken")
        release.countDown()
        await("the core is told to go back") { asked.size == 2 }
        await("still connected") { isConnectedTo("alpha") && now.statusMessage.contains("broken") }
        assertEquals(listOf(inCore("beta"), inCore("alpha")), asked)
        assertEquals(listOf("alpha"), started)
    }

    @Test
    fun `backups are only loaded where the app can reach the core`() {
        val settings = prefs.loadVpnSettings()
        val lists = VpnServiceRuntimeSupport.AdBlockRuntimeInputs(emptyList(), false, false, 0)
        fun plan(isProxyOnly: Boolean, backups: List<VpnProfile>) = VpnSessionPlan(
            ctx, settings, server("alpha"), VpnRoutingMode.GLOBAL_NO_ROUTING, adBlockOn = false, isAdBlockOnly = false, isProxyOnly = isProxyOnly, backups = backups
        ).prepare(lists, emptySet())
        assertEquals(listOf("beta"), plan(isProxyOnly = false, listOf(server("beta"))).servers.backups.map { it.id })
        assertTrue(plan(isProxyOnly = false, listOf(server("beta"))).config.contains(TrafficRouteTags.MAIN_SWITCH))
        assertEquals(emptyList<VpnProfile>(), plan(isProxyOnly = true, listOf(server("beta"))).servers.backups)
        assertFalse(plan(isProxyOnly = false, emptyList()).config.contains(TrafficRouteTags.MAIN_SWITCH))
    }
}
