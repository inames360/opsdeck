package com.opsdeck.app.vpn

import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import com.opsdeck.app.model.AppContainer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.android.controller.ServiceController

/** Real OpsDeckVpnService in Proxy Only mode; only the native core is replaced. */
@RunWith(RobolectricTestRunner::class)
class VpnServiceRestartTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private var controller: ServiceController<OpsDeckVpnService>? = null
    private val running = AtomicInteger()
    private val started = java.util.Collections.synchronizedList(mutableListOf<String>())
    private fun server(id: String, extra: String = "security=tls&sni=$id.example.net&type=tcp") =
        VpnProfile(id = id, name = id, vlessUri = "vless://00000000-0000-4000-8000-000000000001@$id.example.net:443?encryption=none&$extra#$id")

    @Before
    fun setUp() {
        AppContainer.get(ctx).securityPreferences.saveVpnSettings(
            VpnSettings(
                profiles = listOf(server("alpha"), server("beta"), server("gamma"), server("plain", "security=none&type=ws&path=%2Fa")),
                activeProfileId = "alpha", adBlockEnabled = true, tunnelMode = VpnTunnelMode.PROXY_ONLY,
                switchRule = VpnServerSwitchRule.MANUAL_FAILOVER, autoCheckIntervalMinutes = VpnAutoCheckInterval.NEVER.minutes
            )
        )
        XrayCoreBridge.coreAvailableOverride = { true }
        XrayCoreBridge.coreStarterOverride = { json, _, _ ->
            val id = Regex(""""address":"(\w+)\.example\.net"""").find(json)!!.groupValues[1]
            started += id
            // What the real core 26.12.22 answers for this configuration
            if (id == "plain") Result.failure(IllegalStateException("vless without TLS or other encryption is prohibited unless the server address is a private IP or domain"))
            else { running.incrementAndGet(); Result.success({ running.decrementAndGet(); Unit }) }
        }
        OpsDeckVpnService.resetStateForTests()
        controller = Robolectric.buildService(OpsDeckVpnService::class.java).create()
    }

    @After
    fun tearDown() {
        runCatching { controller?.destroy() }
        XrayCoreBridge.coreStarterOverride = null
        XrayCoreBridge.coreAvailableOverride = null
        XrayCoreBridge.stop()
        VpnServiceRuntimeSupport.setUserWantsVpn(ctx, false)
        OpsDeckVpnService.resetStateForTests()
    }

    private var startId = 0
    private fun tap(id: String) {
        controller!!.get().onStartCommand(
            Intent(ctx, OpsDeckVpnService::class.java).setAction(OpsDeckVpnService.ACTION_START).putExtra(OpsDeckVpnService.EXTRA_PROFILE_ID, id).putExtra(OpsDeckVpnService.EXTRA_HONOR_SWITCH_RULE, false), 0, ++startId
        )
    }

    private fun await(ms: Long = 10_000L, ok: () -> Boolean): Boolean {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) { if (ok()) return true; Thread.sleep(20) }
        return false
    }
    private fun connectedTo(id: String) = OpsDeckVpnService.state.value.let { it.state == VpnConnectionState.CONNECTED && it.activeProfileId == id }

    @Suppress("UNCHECKED_CAST")
    private fun autoSwitchFinishes(session: Long, target: String) {
        val getter = OpsDeckVpnService::class.java.getDeclaredMethod("getAutoSwitchCoordinator").apply { isAccessible = true }
        val coordinator = getter.invoke(controller!!.get())
        val f = coordinator.javaClass.getDeclaredField("onSwitchToProfile").apply { isAccessible = true }
        (f.get(coordinator) as (Long, String, String) -> Unit)(session, target, "auto")
    }

    @Test
    fun `tapping a server while an automatic check is finishing still connects`() {
        tap("alpha")
        assertTrue(await { connectedTo("alpha") })
        val session = OpsDeckVpnService.state.value.sessionId
        val held = CountDownLatch(1)
        val release = CountDownLatch(1)
        // Stands for the time the start job needs to read the ad database
        Thread { synchronized(GeositeAdsReader) { held.countDown(); release.await() } }.start()
        held.await()
        tap("beta")
        Thread.sleep(500)
        autoSwitchFinishes(session, "gamma")
        Thread.sleep(200)
        release.countDown()
        val ok = await(5_000L) { connectedTo("beta") }
        assertTrue("user's choice must be connected, but: ${OpsDeckVpnService.state.value.state}, cores running: ${running.get()}, started: $started", ok)
    }

    @Test
    fun `a server the core refuses leaves the running connection alone`() {
        tap("alpha")
        assertTrue(await { connectedTo("alpha") })
        tap("plain")
        await(3_000L) { OpsDeckVpnService.state.value.state == VpnConnectionState.ERROR }
        val s = OpsDeckVpnService.state.value
        assertEquals("the running connection must not be stopped for a server that can never start (${s.statusMessage})", 1, running.get())
    }

    @Test
    fun `a chosen server that does not start brings the server before back`() {
        val prefs = AppContainer.get(ctx).securityPreferences
        XrayCoreBridge.coreStarterOverride = { json, _, _ ->
            val id = Regex(""""address":"(\w+)\.example\.net"""").find(json)!!.groupValues[1]
            started += id
            if (id == "beta") Result.failure(IllegalStateException("the core does not like it"))
            else { running.incrementAndGet(); Result.success({ running.decrementAndGet(); Unit }) }
        }
        tap("alpha")
        assertTrue(await { connectedTo("alpha") })
        val first = OpsDeckVpnService.state.value.sessionId
        prefs.updateVpnSettings { it.copy(activeProfileId = "beta") }
        tap("beta")
        assertTrue("${OpsDeckVpnService.state.value}", await { connectedTo("alpha") && OpsDeckVpnService.state.value.sessionId != first })
        assertEquals(listOf("alpha", "beta", "alpha"), started.toList())
        assertEquals("alpha", prefs.loadVpnSettings().activeProfileId)
        assertTrue(OpsDeckVpnService.state.value.statusMessage, "did not start" in OpsDeckVpnService.state.value.statusMessage)
        assertEquals(1, running.get())
    }

    @Test
    fun `the old connection carries the traffic until the new configuration is ready`() {
        tap("alpha")
        assertTrue(await { connectedTo("alpha") })
        val held = CountDownLatch(1)
        val release = CountDownLatch(1)
        Thread { synchronized(GeositeAdsReader) { held.countDown(); release.await() } }.start()
        held.await()
        try {
            tap("beta")
            Thread.sleep(700)
            assertEquals("the old core must still run while the lists are read", 1, running.get())
            assertTrue(XrayCoreBridge.isRunning())
        } finally {
            release.countDown()
        }
        assertTrue(await { connectedTo("beta") })
        assertEquals(1, running.get())
    }

    @Test
    fun `an unsupported server keeps the running connection`() {
        tap("alpha")
        assertTrue(await { connectedTo("alpha") })
        val p = AppContainer.get(ctx).securityPreferences
        p.updateVpnSettings { it.copy(profiles = it.profiles + server("quic", "security=tls&type=quic")) }
        tap("quic")
        Thread.sleep(2_000)
        val s = OpsDeckVpnService.state.value
        assertEquals(1, running.get())
        assertEquals("state must match the running core", VpnConnectionState.CONNECTED, s.state)
    }

    @Test
    fun `fast taps end on the last server with one core`() {
        listOf("alpha", "beta", "gamma", "alpha", "beta").forEach { tap(it); Thread.sleep(15) }
        assertTrue(await { connectedTo("beta") })
        Thread.sleep(300)
        assertEquals(1, running.get())
        assertTrue(connectedTo("beta"))
    }

    private fun coordinator() = OpsDeckVpnService::class.java.getDeclaredMethod("getAutoSwitchCoordinator")
        .apply { isAccessible = true }.invoke(controller!!.get()) as VpnAutoSwitchCoordinator

    @Test
    fun `two recoveries at the same time restart the connection once`() {
        tap("alpha")
        assertTrue(await { connectedTo("alpha") })
        val session = OpsDeckVpnService.state.value.sessionId
        // The watchdog and the check loop both notice a dead core when the screen turns on
        repeat(2) { autoSwitchFinishes(session, "alpha") }
        assertTrue(OpsDeckVpnService.state.value.toString(), await { connectedTo("alpha") && OpsDeckVpnService.state.value.sessionId != session })
        Thread.sleep(500)
        assertEquals(listOf("alpha", "alpha"), started.toList())
        assertEquals(1, running.get())
    }

    @Test
    fun `disconnect wins over an automatic switch`() {
        tap("alpha")
        assertTrue(await { connectedTo("alpha") })
        autoSwitchFinishes(OpsDeckVpnService.state.value.sessionId, "beta")
        controller!!.get().onStartCommand(Intent(ctx, OpsDeckVpnService::class.java).setAction(OpsDeckVpnService.ACTION_STOP), 0, ++startId)
        assertTrue(await { OpsDeckVpnService.state.value.state == VpnConnectionState.DISCONNECTED })
        Thread.sleep(800)
        assertEquals(VpnConnectionState.DISCONNECTED, OpsDeckVpnService.state.value.state)
        assertEquals(0, running.get())
    }

    @Test
    fun `choosing a server ends the pause that follows an automatic switch`() {
        tap("alpha")
        assertTrue(await { connectedTo("alpha") })
        autoSwitchFinishes(OpsDeckVpnService.state.value.sessionId, "beta")
        assertTrue(await { connectedTo("beta") })
        assertTrue(coordinator().lastAutoSwitchAtMs > 0L)
        tap("gamma")
        assertTrue(await { connectedTo("gamma") })
        assertEquals(0L, coordinator().lastAutoSwitchAtMs)
    }

    @Test
    fun `a connection started without a network is checked when the first network appears`() {
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
        val shadow = org.robolectric.Shadows.shadowOf(cm)
        val network = checkNotNull(cm.activeNetwork)
        val info = cm.activeNetworkInfo
        val caps = cm.getNetworkCapabilities(network)
        shadow.setActiveNetworkInfo(null)
        shadow.clearAllNetworks()
        XrayCoreBridge.liveDelayProbeOverride = { _, _ -> -1L }
        try {
            tap("alpha")
            assertTrue(await { connectedTo("alpha") && OpsDeckVpnService.state.value.health == VpnHealth.DEGRADED })
            XrayCoreBridge.liveDelayProbeOverride = { _, _ -> 40L }
            shadow.setActiveNetworkInfo(info)
            shadow.addNetwork(network, info)
            shadow.setNetworkCapabilities(network, caps)
            shadow.networkCallbacks.toList().forEach { it.onAvailable(network) }
            assertTrue("${OpsDeckVpnService.state.value.health}", await(15_000L) { OpsDeckVpnService.state.value.health == VpnHealth.OK })
        } finally {
            XrayCoreBridge.liveDelayProbeOverride = null
        }
    }

    @Test
    fun `a server of a route that Xray refuses is left out and the VPN connects`() {
        val prefs = AppContainer.get(ctx).securityPreferences
        prefs.updateVpnSettings { s ->
            s.copy(
                profiles = s.profiles.map { if (it.id == "beta" || it.id == "gamma") it.copy(countryCode = "JP") else it.copy(countryCode = "FR") },
                trafficRoutesEnabled = true, trafficRoutes = listOf(TrafficRoute(TrafficKind.AI, "JP"))
            )
        }
        val refused = TrafficRouteTags.serverTag("beta")
        val configs = java.util.Collections.synchronizedList(mutableListOf<String>())
        XrayCoreBridge.coreStarterOverride = { json, _, _ ->
            configs += json
            if (refused in json) Result.failure(IllegalStateException("infra/conf: failed to build outbound config with tag $refused > infra/conf: failed to build stream settings"))
            else Result.success({})
        }
        VpnEventTimeline.clear()
        tap("alpha")
        assertTrue("${OpsDeckVpnService.state.value}", await { connectedTo("alpha") })
        assertEquals(2, configs.size)
        assertTrue(TrafficRouteTags.serverTag("gamma") in configs.last())
        assertEquals("the checks must not send AI to it either", setOf(TrafficRouteTags.serverTag("gamma"), "proxy"), OpsDeckVpnService.runningRoutes?.serversOf(TrafficKind.AI))
        assertTrue(VpnEventTimeline.events.value.any { it.kind == VpnEventKind.ERROR && it.profileName == "beta" })
        VpnEventTimeline.clear()
    }

    @Test
    fun `a VPN that another VPN app replaced says so after the service ended`() {
        tap("alpha")
        assertTrue(await { connectedTo("alpha") })
        controller!!.get().onRevoke()
        controller!!.destroy()
        controller = null
        Thread.sleep(200)
        val end = OpsDeckVpnService.state.value
        assertEquals(VpnConnectionState.DISCONNECTED, end.state)
        assertTrue(end.statusMessage, "another VPN" in end.statusMessage)
    }

    @Test
    fun `starting at boot leaves a connection alone that is already there`() {
        assertEquals(false, OpsDeckVpnService.isOnOrStarting)
        tap("alpha")
        assertEquals("while it connects", true, OpsDeckVpnService.isOnOrStarting)
        assertTrue(await { connectedTo("alpha") })
        assertEquals(true, OpsDeckVpnService.isOnOrStarting)
    }

    @Test
    fun `a server added while connected does not turn the running one into a backup`() {
        androidx.work.testing.WorkManagerTestInitHelper.initializeTestWorkManager(ctx)
        val vm = com.opsdeck.app.ui.vpn.VpnViewModel(ctx as android.app.Application)
        fun chosen() = AppContainer.get(ctx).securityPreferences.loadVpnSettings().activeProfileId
        tap("alpha")
        assertTrue(await { connectedTo("alpha") })
        val link = { host: String -> server(host).vlessUri }
        assertTrue(vm.quickImportVless(link("one")) != null)
        assertEquals("alpha", chosen())
        assertEquals(1, vm.quickImportBulk(link("two")))
        assertEquals("alpha", chosen())
        OpsDeckVpnService.resetStateForTests()
        val third = vm.quickImportVless(link("three"))
        assertEquals("nothing is connected, so it is chosen", third?.id, chosen())
    }
}
