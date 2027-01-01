package com.opsdeck.app.vpn

import android.app.Application
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.opsdeck.app.model.AppContainer
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowLooper

/** 1.0.0-rc.33: the VPN comes back by itself after an app update or a failed start at night, or says that it is off. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class Rc33UnattendedStartTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val published = mutableListOf<VpnConnectionState>()
    private val stopped = mutableListOf<String>()
    private var wantsVpn = true
    private var serviceStops = 0
    private val tracker = VpnStartRequestTracker(
        publish = { published += it.state }, syncSurfaces = {}, stopForegroundAndRemove = { serviceStops++ },
        stopSelfResult = {}, setUserWantsVpn = { wantsVpn = it }
    )

    @After
    fun tearDown() {
        VpnServiceRuntimeSupport.setUserWantsVpn(app, false)
        AppContainer.resetForTests()
    }

    private fun TestScope.failing(unattended: Boolean, canRetry: Boolean = true, failures: Int = Int.MAX_VALUE): () -> Int {
        var starts = 0
        val retry = VpnStartRetry(tracker, { wantsVpn }, { stopped += it }, launch = { _, block -> launch { block() } })
        tracker.onStartCommand(1)
        suspend fun start(attempt: VpnStartAttempt) {
            starts++
            if (starts > failures) return
            retry.onFailed(1, VpnRuntimeSnapshot(state = VpnConnectionState.ERROR, statusMessage = "no core"), attempt, canRetry, coreFailed = true) { start(it) }
        }
        launch { start(VpnStartAttempt(unattended)) }
        return { starts }
    }

    @Test
    fun `an unattended start is tried again and then succeeds`() = runTest {
        val starts = failing(unattended = true, failures = 2)
        advanceUntilIdle()
        assertEquals(3, starts())
        assertEquals("the service must stay alive meanwhile", 0, serviceStops)
        assertTrue(wantsVpn)
        assertTrue(stopped.isEmpty())
        assertTrue(published.all { it == VpnConnectionState.CONNECTING })
    }

    @Test
    fun `an unattended start that keeps failing ends with a notification`() = runTest {
        val starts = failing(unattended = true)
        advanceUntilIdle()
        assertEquals(1 + VpnStartRetry.RETRY_DELAYS_MS.size, starts())
        assertEquals(listOf("no core"), stopped)
        assertEquals(VpnConnectionState.ERROR, published.last())
        assertEquals(1, serviceStops)
    }

    @Test
    fun `a start by the user fails at once and a refused one is not repeated`() = runTest {
        val byUser = failing(unattended = false)
        advanceUntilIdle()
        assertEquals(1, byUser())
        assertTrue(stopped.isEmpty())
        val refused = failing(unattended = true, canRetry = false)
        advanceUntilIdle()
        assertEquals(1, refused())
        assertEquals(1, stopped.size)
    }

    @Test
    fun `no retry after the user turned the VPN off`() = runTest {
        val starts = failing(unattended = true)
        testScheduler.advanceTimeBy(1_000)
        wantsVpn = false
        advanceUntilIdle()
        assertEquals(1, starts())
        assertEquals(1, serviceStops)
    }

    private fun startedAfterUpdate(): Intent? {
        app.sendBroadcast(Intent(Intent.ACTION_MY_PACKAGE_REPLACED).setPackage(app.packageName))
        repeat(40) {
            ShadowLooper.idleMainLooper()
            shadowOf(app).nextStartedService?.let { return it }
            Thread.sleep(25)
        }
        return null
    }

    @Test
    fun `an app update brings the VPN back only if it was on`() {
        AppContainer.get(app).securityPreferences.saveVpnSettings(
            VpnSettings(profiles = listOf(server("a", 50)), activeProfileId = "a", tunnelMode = VpnTunnelMode.PROXY_ONLY, autoConnectOnBoot = false)
        )
        VpnServiceRuntimeSupport.setUserWantsVpn(app, false)
        assertNull(startedAfterUpdate())
        VpnServiceRuntimeSupport.setUserWantsVpn(app, true)
        val intent = startedAfterUpdate()
        assertNotNull(intent)
        assertEquals(OpsDeckVpnService.ACTION_START, intent?.action)
        assertTrue(intent?.getBooleanExtra(OpsDeckVpnService.EXTRA_UNATTENDED, false) == true)
    }

    @Test
    fun `the notification goes away when the VPN is used again`() {
        VpnNotificationFactory.postVpnStoppedNotification(app, "Android stopped it.")
        val nm = shadowOf(app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
        assertNotNull(nm.getNotification(VpnNotificationFactory.STOPPED_NOTIFICATION_ID))
        VpnNotificationFactory.cancelConnectNotifications(app)
        assertNull(nm.getNotification(VpnNotificationFactory.STOPPED_NOTIFICATION_ID))
    }

    private val uri = "vless://11111111-2222-3333-4444-555555555555@192.0.2.10:443?security=tls&sni=node.example.net&type=tcp#T"
    private fun server(id: String, delayMs: Long) =
        VpnProfile(id = id, name = "JP $id", vlessUri = uri.replace("192.0.2.10", "192.0.2.${10 + id.length}"), countryCode = "JP", lastRealDelayMs = delayMs)

    @Test
    fun `a backup that did not answer comes last`() {
        val main = VpnProfile(id = "main", name = "HK", vlessUri = uri, countryCode = "HK")
        fun order(delayMs: Long): List<String> {
            val settings = VpnSettings(
                profiles = listOf(main, server("a", 50), server("bb", delayMs)),
                trafficRoutesEnabled = true, trafficRoutes = listOf(TrafficRoute(TrafficKind.AI, "JP"))
            )
            return (settings.trafficRouteRules(main, emptyMap(), "x").single().exit as RouteExit.Servers).servers.map { it.tag }
        }
        assertEquals(listOf("bb", "a").map(TrafficRouteTags::serverTag), order(20))
        assertEquals(listOf("a", "bb").map(TrafficRouteTags::serverTag), order(VpnServerSwitchEngine.DELAY_UNREACHABLE))
    }

    private fun config(adBlock: Boolean, china: Boolean): JsonObject = JsonParser.parseString(
        XrayConfigBuilder.buildXrayConfigJson(
            vlessUri = uri, adBlockEnabled = adBlock, useAdBlockDns = adBlock, hasGeoData = true,
            trafficRoutes = if (china) {
                listOf(
                    TrafficRouteRule(TrafficKind.HONG_KONG, RouteExit.Servers(listOf(RouteServer(uri, isMain = true)))),
                    TrafficRouteRule(TrafficKind.CHINA, RouteExit.Direct, sites = listOf("corp.example.com"))
                )
            } else {
                emptyList()
            }
        )
    ).asJsonObject

    @Test
    fun `each name is asked where its connection leaves`() {
        for (adBlock in listOf(true, false)) {
            val servers = config(adBlock, china = true).getAsJsonObject("dns").getAsJsonArray("servers").filter { it.isJsonObject }.map { it.asJsonObject }
            fun indexOf(domain: String) = servers.indexOfFirst { s -> s.has("domains") && s.getAsJsonArray("domains").any { it.asString == domain } }
            val china = indexOf("geosite:cn")
            fun resolverOf(domain: String) = servers[indexOf(domain)].get("address").asString
            assertTrue(indexOf("geosite:google") in 0 until china)
            // The user's own sites come before the lists
            assertTrue(indexOf("domain:corp.example.com") in 0 until indexOf("geosite:google"))
            assertEquals(resolverOf("geosite:cn"), resolverOf("domain:corp.example.com"))
            assertEquals(indexOf("geosite:google"), indexOf("domain:openrice.com"))
            assertFalse(resolverOf("geosite:google").contains("alidns"))
        }
    }

    @Test
    fun `private DNS cannot skip the Chinese resolver without ad blocking`() {
        fun blocksDot(root: JsonObject) = root.getAsJsonObject("routing").getAsJsonArray("rules").map { it.asJsonObject }
            .any { it.get("port")?.asString == "853" && it.get("outboundTag")?.asString == "block" }
        assertTrue(blocksDot(config(adBlock = false, china = true)))
        assertFalse(blocksDot(config(adBlock = false, china = false)))
    }
}
