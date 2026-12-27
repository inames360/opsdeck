package com.opsdeck.app.vpn

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.net.URLEncoder

/** 1.0.0-rc.37: links keep all settings, HTTP/3 servers count, and a VPN that cannot run does not look connected. */
@RunWith(RobolectricTestRunner::class)
class Rc37VpnTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val id = "11111111-2222-3333-4444-555555555555"
    private val extra = """{"xPaddingBytes":"100-1000","downloadSettings":{"address":"down.example.net","port":443,"network":"xhttp","security":"tls"}}"""
    private fun enc(text: String) = URLEncoder.encode(text, "UTF-8").replace("+", "%20")
    private fun link(more: String) = "vless://$id@up.example.net:443?type=xhttp&security=tls&sni=up.example.net&path=%2Fx$more#x"

    private fun config(uri: String, mode: VpnRoutingMode = VpnRoutingMode.GLOBAL_NO_ROUTING): JsonObject =
        JsonParser.parseString(XrayConfigBuilder.buildXrayConfigJson(vlessUri = uri, routingMode = mode)).asJsonObject

    private fun stream(root: JsonObject) = root.getAsJsonArray("outbounds").map { it.asJsonObject }
        .first { it.get("tag").asString == "proxy" }.getAsJsonObject("streamSettings")

    @Test
    fun `XHTTP extra and ECH reach Xray and survive saving the server`() {
        val uri = link("&extra=${enc(extra)}&ech=${enc("AEX+DQ==")}")
        val saved = XrayConfigBuilder.buildProxyUri(XrayConfigBuilder.parseProxyUri(uri)!!)
        for (each in listOf(uri, saved, com.opsdeck.app.ui.vpn.VpnProfileEditorFields(XrayConfigBuilder.parseProxyUri(uri)).buildUri("x"))) {
            val root = config(each)
            assertEquals(JsonParser.parseString(extra), stream(root).getAsJsonObject("xhttpSettings").get("extra"))
            assertEquals("AEX+DQ==", stream(root).getAsJsonObject("tlsSettings").get("echConfigList").asString)
            assertTrue("The second address is resolved outside the tunnel", "full:down.example.net" in root.getAsJsonObject("dns").toString())
        }
        val h3 = stream(config(link("&alpn=h3&extra=${enc("""{"xPaddingBytes":"1-2"}""")}"))).getAsJsonObject("xhttpSettings")
        assertNotNull(h3.getAsJsonObject("extra").get("xmux"))
        assertNull(h3.get("xmux"))
        assertNotNull(VpnServerSwitchEngine.unsupportedReason(VpnProfile(id = "a", name = "a", vlessUri = link("&extra=%5B1%5D"))))
    }

    @Test
    fun `a LAN device is reached directly by name too, unless everything uses the VPN`() {
        fun excluded(mode: VpnRoutingMode) = config(link(""), mode).getAsJsonArray("inbounds").map { it.asJsonObject }
            .first { it.get("tag").asString == "tun-in" }.getAsJsonObject("sniffing").getAsJsonArray("ipsExcluded")?.map { it.asString }
        assertTrue("192.168.0.0/16" in excluded(VpnRoutingMode.BYPASS_LAN_AND_PRIVATE).orEmpty())
        assertNull(excluded(VpnRoutingMode.GLOBAL_NO_ROUTING))
    }

    @Test
    fun `an HTTP 3 server is not called offline because TCP does not answer`() {
        fun only3(more: String) = XrayOutboundBuilder.usesOnlyHttp3(XrayConfigBuilder.parseProxyUri(link(more))!!)
        assertTrue(only3("&alpn=h3"))
        assertFalse(only3("&alpn=h3%2Ch2"))
        assertFalse(only3(""))
    }

    @Test
    fun `a backup outside the country stays while it is about as fast`() {
        fun server(id: String, country: String) = VpnProfile(id = id, name = id, countryCode = country, vlessUri = link(""))
        val settings = VpnSettings(
            profiles = listOf(server("jp", "JP"), server("us", "US"), server("sg", "SG")), activeProfileId = "jp",
            switchRule = VpnServerSwitchRule.COUNTRY_FALLBACK_GLOBAL, preferredCountryCode = "JP"
        )
        fun target(us: Long, sg: Long, live: Boolean = true) =
            VpnServerSwitchEngine.evaluateSwitchRule(settings, "us", mapOf("jp" to -2L, "us" to us, "sg" to sg), live).targetProfile?.id
        assertEquals("us", target(us = 200, sg = 190))
        assertEquals("sg", target(us = 200, sg = 60))
        assertEquals("sg", target(us = -2, sg = 190))
        assertEquals("sg", target(us = 200, sg = 190, live = false))
    }

    @Test
    fun `a core that keeps stopping ends the VPN with a notification`() {
        val steps = (0..3).map { VpnTrafficMonitor.coreDownStep(it, isCooldownOver = true).name }
        assertEquals(listOf("RECOVER", "RECOVER", "RECOVER", "GIVE_UP"), steps)
        assertEquals("Stops hours apart do not add up", 0, VpnTrafficMonitor.countedRecoveries(3, sessionMs = 3_600_000L))
        assertEquals(3, VpnTrafficMonitor.countedRecoveries(3, sessionMs = 60_000L))
        assertEquals("WAIT", VpnTrafficMonitor.coreDownStep(1, isCooldownOver = false).name)

        val events = mutableListOf<String>()
        val tracker = VpnStartRequestTracker(
            publish = { events += "${it.state} ${it.activeProfileName}" }, syncSurfaces = {}, stopForegroundAndRemove = {}, stopSelfResult = {},
            setUserWantsVpn = { events += "wanted $it" }
        )
        VpnStartRetry(tracker, { true }, { events += "notified" }, {}, { events += "release" }, { _, _ -> })
            .giveUp("The VPN engine kept stopping.", VpnRuntimeSnapshot(state = VpnConnectionState.CONNECTED, activeProfileName = "jp"))
        assertEquals(listOf("release", "wanted false", "ERROR jp", "notified"), events)
    }

    @Test
    fun `an old list that cannot be downloaded is not tried on every start`() {
        val url = "https://lists.example.net/rc37.txt"
        val listId = AdBlockListManager.customListId(url)
        val file = AdBlockListManager.cacheFileForId(context, listId)
        file.writeText("# old\nads.example.com\n")
        assertEquals(listOf(listId), AdBlockListManager.outdatedRemoteListIds(context, emptyList(), listOf(url)))
        AdBlockListAttempts.record(context, mapOf(listId to false))
        assertFalse(AdBlockListManager.hasOutdatedCacheFormat(context, emptyList(), listOf(url)))
        val later = System.currentTimeMillis() + AdBlockListAttempts.FAILURE_QUIET_MS + 1
        assertEquals(listOf(listId), AdBlockListManager.outdatedRemoteListIds(context, emptyList(), listOf(url), nowMs = later))
        file.delete()
    }
}
