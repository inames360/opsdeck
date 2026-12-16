package com.opsdeck.app.vpn

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.test.core.app.ApplicationProvider
import com.opsdeck.app.model.AppContainer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController

/**
 * 1.0.0-rc.4 V1/V2: start-request bookkeeping of the real [OpsDeckVpnService] (Proxy Only, so no TUN is needed)
 * with the Xray core replaced by [XrayCoreBridge.coreStarterOverride].
 */
@RunWith(RobolectricTestRunner::class)
class Rc4VpnServiceLifecycleTest {

    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private var controller: ServiceController<OpsDeckVpnService>? = null

    private val profile = VpnProfile(
        id = "alpha",
        name = "alpha",
        vlessUri = "vless://00000000-0000-4000-8000-000000000001@203.0.113.10:443" +
            "?encryption=none&security=tls&sni=alpha.example.net&type=tcp#alpha"
    )

    @Before
    fun setUp() {
        val prefs = AppContainer.get(ctx).securityPreferences
        prefs.saveVpnSettings(
            VpnSettings(
                profiles = listOf(profile),
                activeProfileId = profile.id,
                adBlockEnabled = false,
                tunnelMode = VpnTunnelMode.PROXY_ONLY,
                switchRule = VpnServerSwitchRule.MANUAL_FAILOVER,
                autoCheckIntervalMinutes = VpnAutoCheckInterval.NEVER.minutes
            )
        )
        XrayCoreBridge.coreAvailableOverride = { true }
        OpsDeckVpnService.resetStateForTests()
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

    private fun startService(): OpsDeckVpnService {
        val c = Robolectric.buildService(OpsDeckVpnService::class.java).create()
        controller = c
        val service = c.get()
        val intent = Intent(ctx, OpsDeckVpnService::class.java)
            .setAction(OpsDeckVpnService.ACTION_START)
            .putExtra(OpsDeckVpnService.EXTRA_PROFILE_ID, profile.id)
        service.onStartCommand(intent, 0, 1)
        return service
    }

    private fun awaitState(vararg states: VpnConnectionState): VpnRuntimeSnapshot {
        val deadline = System.currentTimeMillis() + 15_000L
        while (System.currentTimeMillis() < deadline) {
            val s = OpsDeckVpnService.state.value
            if (s.state in states) return s
            Thread.sleep(20)
        }
        throw AssertionError("VPN state never reached ${states.toList()}: ${OpsDeckVpnService.state.value}")
    }

    @Test
    fun `successful Proxy Only start stays a started foreground service`() {
        XrayCoreBridge.coreStarterOverride = { _, _, _ -> Result.success({}) }
        val service = startService()
        val snap = awaitState(VpnConnectionState.CONNECTED, VpnConnectionState.ERROR)
        assertEquals(snap.statusMessage, VpnConnectionState.CONNECTED, snap.state)
        // Give the start coroutine time to run anything after the CONNECTED publish
        Thread.sleep(300)
        val shadow = shadowOf(service)
        assertFalse("a successful start must not stop the service", shadow.isStoppedBySelf)
        assertFalse("a successful start must keep the foreground notification", shadow.isForegroundStopped)
        assertNotNull(shadow.lastForegroundNotification)
        assertTrue(VpnServiceRuntimeSupport.userWantsVpn(ctx))
    }

    @Test
    fun `Xray core start failure releases the start request and stops the sticky retry`() {
        XrayCoreBridge.coreStarterOverride = { _, _, _ -> Result.failure(IllegalStateException("core refused config")) }
        val service = startService()
        val snap = awaitState(VpnConnectionState.ERROR, VpnConnectionState.CONNECTED)
        assertEquals(VpnConnectionState.ERROR, snap.state)
        val deadline = System.currentTimeMillis() + 5_000L
        val shadow = shadowOf(service)
        while (!shadow.isStoppedBySelf && System.currentTimeMillis() < deadline) Thread.sleep(20)
        assertTrue("core failure must release the start request", shadow.isStoppedBySelf)
        assertTrue("core failure must drop the foreground notification", shadow.isForegroundStopped)
        assertFalse("START_STICKY must not re-run a failing start", VpnServiceRuntimeSupport.userWantsVpn(ctx))
    }

    @Test
    fun `stopping the tunnel cancels the live metrics notification`() {
        XrayCoreBridge.coreStarterOverride = { _, _, _ -> Result.success({}) }
        val service = startService()
        assertEquals(VpnConnectionState.CONNECTED, awaitState(VpnConnectionState.CONNECTED, VpnConnectionState.ERROR).state)
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        VpnNotificationFactory.ensureChannel(ctx)
        val card: Notification = NotificationCompat.Builder(ctx, VpnNotificationFactory.CHANNEL_ID)
            .setContentTitle("alpha")
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .build()
        nm.notify(VpnNotificationFactory.NOTIFICATION_ID, card)
        assertNotNull(shadowOf(nm).getNotification(VpnNotificationFactory.NOTIFICATION_ID))

        service.onStartCommand(Intent(ctx, OpsDeckVpnService::class.java).setAction(OpsDeckVpnService.ACTION_STOP), 0, 2)
        awaitState(VpnConnectionState.DISCONNECTED)
        val deadline = System.currentTimeMillis() + 5_000L
        while (shadowOf(nm).getNotification(VpnNotificationFactory.NOTIFICATION_ID) != null &&
            System.currentTimeMillis() < deadline
        ) Thread.sleep(20)
        assertNull(shadowOf(nm).getNotification(VpnNotificationFactory.NOTIFICATION_ID))
    }

    @Test
    fun `destroying the service cancels the live metrics notification`() {
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        VpnNotificationFactory.ensureChannel(ctx)
        val c = Robolectric.buildService(OpsDeckVpnService::class.java).create()
        nm.notify(
            VpnNotificationFactory.NOTIFICATION_ID,
            NotificationCompat.Builder(ctx, VpnNotificationFactory.CHANNEL_ID)
                .setContentTitle("alpha")
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .build()
        )
        c.destroy()
        assertNull(shadowOf(nm).getNotification(VpnNotificationFactory.NOTIFICATION_ID))
    }

    @Test
    fun `tracker keeps a connected start and releases only terminal failures`() {
        val calls = mutableListOf<String>()
        var wantsVpn = true
        val tracker = VpnStartRequestTracker(
            publish = { calls += "publish:${it.state}" },
            syncSurfaces = { calls += "sync" },
            stopForegroundAndRemove = { calls += "stopForeground" },
            stopSelfResult = { calls += "stopSelf:$it" },
            setUserWantsVpn = { wantsVpn = it }
        )
        tracker.onStartCommand(3)
        tracker.onPromotedToForeground()
        tracker.connected(VpnRuntimeSnapshot(state = VpnConnectionState.CONNECTED))
        assertEquals(listOf("publish:CONNECTED", "sync"), calls)
        assertTrue(tracker.isForegroundActive)
        assertTrue(wantsVpn)

        calls.clear()
        tracker.coreStartFailed(3, VpnRuntimeSnapshot(state = VpnConnectionState.ERROR))
        assertEquals(listOf("publish:ERROR", "sync", "stopForeground", "stopSelf:3"), calls)
        assertFalse(tracker.isForegroundActive)
        assertFalse(wantsVpn)

        // An older start request never removes the foreground of a newer one
        calls.clear()
        tracker.onStartCommand(5)
        tracker.onPromotedToForeground()
        tracker.fail(4, VpnRuntimeSnapshot(state = VpnConnectionState.ERROR))
        assertEquals(listOf("publish:ERROR", "sync", "stopSelf:4"), calls)
        assertTrue(tracker.isForegroundActive)
    }
}
