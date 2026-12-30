package com.opsdeck.app.model

import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.google.gson.JsonParser
import com.opsdeck.app.ui.components.NodeDetailViewModel
import com.opsdeck.app.vpn.RouteExit
import com.opsdeck.app.vpn.RouteServer
import com.opsdeck.app.vpn.TrafficKind
import com.opsdeck.app.vpn.TrafficRouteRule
import com.opsdeck.app.vpn.VpnNotificationFactory
import com.opsdeck.app.vpn.VpnProfile
import com.opsdeck.app.vpn.VpnRoutingMode
import com.opsdeck.app.vpn.VpnSettings
import com.opsdeck.app.vpn.XrayConfigBuilder
import com.opsdeck.app.vpn.withNodeServers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/** 1.0.0-rc.38: the low findings of the audit of the whole app. */
@RunWith(RobolectricTestRunner::class)
class Rc38Test {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val id = "11111111-2222-3333-4444-555555555555"
    private fun reality(key: String) = "vless://$id@vpn.example.net:443?security=reality&type=tcp&sni=www.example.com&pbk=$key&sid=ab#x"

    @After
    fun tearDown() {
        GcpIpRotator.transportForTests = null
    }

    @Test
    fun `a reserved Google Cloud address is not changed`() = runBlocking {
        val pem = newTestKeyPem()
        val account = GcpCloudAccount(
            serviceAccountJson = """{"project_id":"p","client_email":"a@example.com","private_key":${FleetDataRepository.gson.toJson(pem)}}""",
            zone = "asia-east1-b", instanceName = "vm-a"
        )
        val sent = mutableListOf<String>()
        GcpIpRotator.transportForTests = { method, url, _ ->
            sent += "$method $url"
            200 to if ("/regions/asia-east1/addresses" in url) """{"items":[{"address":"192.0.2.1"}]}"""
            else """{"networkInterfaces":[{"name":"nic0","accessConfigs":[{"name":"nat","natIP":"192.0.2.1"}]}]}"""
        }
        val failure = GcpIpRotator.rotateEphemeralPublicIp(account, listOf("vm-a"), "192.0.2.1", PendingIpRotations(context)).exceptionOrNull()
        assertTrue(failure?.message.orEmpty(), "reserved static IP" in failure?.message.orEmpty())
        assertTrue(sent.toString(), sent.all { it.startsWith("GET") })
    }

    @Test
    fun `a node that is synchronised brings its current key`() {
        val settings = VpnSettings(profiles = listOf(VpnProfile(id = "a", name = "mine", vlessUri = reality("OLDKEY"))))
        val synced = settings.withNodeServers(mapOf("node-a" to reality("NEWKEY"))).profiles.single()
        assertEquals("a", synced.id)
        assertEquals("mine", synced.name)
        assertEquals("node-a", synced.nodeHostname)
        assertTrue(synced.vlessUri, "NEWKEY" in synced.vlessUri)
    }

    @Test
    fun `Chinese names are not asked in China when China has another exit`() {
        fun config(exit: RouteExit) = XrayConfigBuilder.buildXrayConfigJson(
            vlessUri = "vless://$id@192.0.2.7:443?security=tls&type=tcp", routingMode = VpnRoutingMode.BYPASS_LAN_AND_CN,
            hasGeoData = true, hasGeoIpData = true,
            trafficRoutes = listOf(TrafficRouteRule(TrafficKind.CHINA, exit))
        )
        assertTrue("dns.alidns.com/dns-query" in config(RouteExit.Direct))
        assertFalse("dns.alidns.com/dns-query" in config(RouteExit.Servers(listOf(RouteServer(reality("K"))))))
    }

    @Test
    fun `LAN sharing checks where a public name leads in every mode`() {
        for (share in listOf(true, false)) {
            val json = XrayConfigBuilder.buildXrayConfigJson(
                vlessUri = "vless://$id@192.0.2.7:443?security=tls&type=tcp", routingMode = VpnRoutingMode.GLOBAL_NO_ROUTING, allowLanProxy = share
            )
            val strategy = JsonParser.parseString(json).asJsonObject.getAsJsonObject("routing").get("domainStrategy").asString
            assertEquals(if (share) "IPIfNonMatch" else "AsIs", strategy)
        }
    }

    @Test
    fun `connect notifications go away when the VPN starts`() {
        val shown = shadowOf(context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
        VpnNotificationFactory.postConsentRequiredNotification(context)
        VpnNotificationFactory.postVpnStoppedNotification(context, "x")
        assertEquals(2, shown.size())
        VpnNotificationFactory.cancelConnectNotifications(context)
        assertEquals(0, shown.size())
    }

    @Test
    fun `long tasks get the time they need`() {
        val model = NodeDetailViewModel(ApplicationProvider.getApplicationContext())
        assertEquals(180_000L, model.maintenanceTimeoutMs(SshCommandCatalog.RENEW_CERTS))
        assertEquals(8_000L, model.maintenanceTimeoutMs(SshCommandCatalog.RELOAD_UFW))
        assertEquals(30_000L, model.maintenanceTimeoutMs(SshCommandCatalog.RESTART_XRAY))
    }

    @Test
    fun `firewall limits are read`() {
        assertTrue("LIMIT" in NodeProbeScriptBuilder.buildProbeScript(FleetNode(hostname = "a"), null))
        assertEquals("LIMIT", NodeTelemetryParser.parseUfwRulesForDisplay(listOf("22/tcp LIMIT Anywhere")).single().action)
    }
}
