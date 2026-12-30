package com.opsdeck.app.vpn

import android.content.Context
import android.content.res.Configuration
import androidx.test.core.app.ApplicationProvider
import com.opsdeck.app.R
import com.opsdeck.app.ui.vpn.vpnTitleRes
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The status and the server row say what the VPN is really used for. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class VpnUseTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    private fun server(country: String) = VpnProfile(
        id = country.lowercase(), name = country, countryCode = country, lastRealDelayMs = 80L,
        vlessUri = "vless://11111111-2222-3333-4444-555555555555@${country.lowercase()}.example.net:443?security=tls&type=ws"
    )

    private fun settings(vararg routes: TrafficRoute, restDirect: Boolean = true, countries: List<String> = listOf("JP", "US", "HK")) = VpnSettings(
        profiles = countries.map { server(it) }, activeProfileId = countries.first().lowercase(),
        trafficRoutesEnabled = true, trafficRoutes = routes.toList(), restDirect = restDirect
    )

    private fun VpnSettings.use() = mainServerUse(profiles.first())

    @Test
    fun `the main server is used for everything until everything else goes without VPN`() {
        assertEquals(MainServerUse.Everything, settings(TrafficRoute(TrafficKind.AI, "US"), restDirect = false).use())
        assertEquals("the routes are off", MainServerUse.Everything, settings(TrafficRoute(TrafficKind.AI, "US")).copy(trafficRoutesEnabled = false).use())
    }

    @Test
    fun `a main server in another country is only a backup for AI`() {
        assertEquals(MainServerUse.BackupForAi, settings(TrafficRoute(TrafficKind.AI, "US")).use())
        val strict = settings(TrafficRoute(TrafficKind.AI, "US")).copy(onlyChosenCountries = true)
        assertEquals("no other country may be used", MainServerUse.Unused, strict.use())
        val hongKong = settings(TrafficRoute(TrafficKind.AI, "US"), countries = listOf("HK", "US"))
        assertEquals("AI refuses Hong Kong", MainServerUse.Unused, hongKong.use())
    }

    @Test
    fun `a main server that carries something is not called a backup`() {
        assertEquals("same country", MainServerUse.Only(listOf(TrafficKind.AI)), settings(TrafficRoute(TrafficKind.AI, "JP")).use())
        assertEquals("chosen as main server", MainServerUse.Only(listOf(TrafficKind.CHINA)), settings(TrafficRoute(TrafficKind.CHINA, TrafficRoute.MAIN_SERVER)).use())
        val lost = settings(TrafficRoute(TrafficKind.AI, "US"), countries = listOf("JP", "HK"))
        assertEquals("the chosen country has no server", MainServerUse.Only(listOf(TrafficKind.AI)), lost.use())
    }

    @Test
    fun `without any choice the main server is not used`() {
        assertEquals(MainServerUse.Unused, settings().use())
        assertEquals(MainServerUse.Unused, settings(TrafficRoute(TrafficKind.AI, TrafficRoute.DIRECT), TrafficRoute(TrafficKind.HONG_KONG, "HK")).use())
    }

    @Test
    fun `only traffic with a server counts as using the VPN`() {
        val chosen = settings(TrafficRoute(TrafficKind.AI, "US"), TrafficRoute(TrafficKind.HONG_KONG, "HK"), TrafficRoute(TrafficKind.CHINA, TrafficRoute.DIRECT))
        assertEquals(listOf(TrafficKind.AI, TrafficKind.HONG_KONG), kindsOnServers(chosen.trafficRouteRules(chosen.profiles.first(), emptyMap(), "")))
        val lost = settings(TrafficRoute(TrafficKind.HONG_KONG, "HK"), countries = listOf("JP"))
        assertEquals(emptyList<TrafficKind>(), kindsOnServers(lost.trafficRouteRules(lost.profiles.first(), emptyMap(), "")))
    }

    private val running = VpnRuntimeSnapshot(
        state = VpnConnectionState.CONNECTED, health = VpnHealth.OK, activeProfileId = "jp", activeProfileName = "JP", lastDelayMs = 48L,
        vpnOnlyFor = listOf(TrafficKind.AI, TrafficKind.HONG_KONG)
    )

    private fun title(snapshot: VpnRuntimeSnapshot) =
        context.getString(vpnTitleRes(snapshot.state, snapshot.health, isAdBlockOnly = false, carriesOnly = snapshot.carriesOnly))

    @Test
    fun `the title names what uses the VPN, and only while that is true`() {
        assertEquals("Only AI and Hong Kong use the VPN", title(running))
        val hongKongDown = running.copy(standIns = listOf(RouteStandIn(TrafficKind.HONG_KONG, "HK", TrafficRoute.DIRECT)))
        assertEquals("Only AI uses the VPN", title(hongKongDown))
        val aiElsewhere = running.copy(standIns = listOf(RouteStandIn(TrafficKind.AI, "US", "JP")))
        assertEquals("another server is still the VPN", "Only AI and Hong Kong use the VPN", title(aiElsewhere))
        assertEquals("Nothing uses the VPN now", title(running.copy(vpnOnlyFor = emptyList())))
        assertEquals("Protected", title(running.copy(vpnOnlyFor = null)))
        assertEquals("Checking…", title(running.copy(health = VpnHealth.VERIFYING)))
        assertEquals("Connected, but no internet", title(running.copy(health = VpnHealth.DEGRADED)))
    }

    @Test
    fun `every mix of traffic has its own title in both languages`() {
        val mixes = (0..7).map { bits -> TrafficKind.entries.filterIndexed { i, _ -> bits shr i and 1 == 1 } }
        val chinese = context.createConfigurationContext(Configuration(context.resources.configuration).apply { setLocale(Locale.forLanguageTag("zh-Hant-HK")) })
        assertEquals(8, mixes.map { context.getString(onlyTitleRes(it)) }.toSet().size)
        assertEquals(8, mixes.map { chinese.getString(onlyTitleRes(it)) }.toSet().size)
        assertEquals("只有 AI 使用 VPN", chinese.getString(onlyTitleRes(listOf(TrafficKind.AI))))
    }

    @Test
    fun `the widget, the tile and the notification say the same`() {
        assertEquals("Only AI and Hong Kong use the VPN" to "Everything else goes without VPN", running.onlyTexts(context))
        assertNull(running.copy(vpnOnlyFor = null).onlyTexts(context))
        assertNull("the usual text says that there is no internet", running.copy(health = VpnHealth.DEGRADED).onlyTexts(context))
        assertNull(running.copy(state = VpnConnectionState.DISCONNECTED).onlyTexts(context))
        val shown = VpnNotificationFactory.buildForegroundNotification(
            context, "JP", adBlockOn = true, carriesOnly = listOf(TrafficKind.AI), routeLines = listOf("AI → United States", "Everything else → No VPN")
        )
        assertEquals("Only AI uses the VPN", shown.extras.getString("android.title"))
        assertEquals("Everything else goes without VPN", shown.extras.getString("android.text"))
        assertEquals(listOf("AI → United States", "Everything else → No VPN"), shown.extras.getCharSequenceArray("android.textLines")?.map { it.toString() })
    }

    @Test
    fun `the notification has a line for every way the traffic goes now`() {
        val abroad = settings(TrafficRoute(TrafficKind.AI, "US"), TrafficRoute(TrafficKind.HONG_KONG, "HK"))
        assertEquals(listOf("AI → United States", "Hong Kong sites and apps → Hong Kong", "Chinese sites and apps / Everything else → No VPN"), routeLines(context, abroad, emptyList()))
        val standIns = listOf(RouteStandIn(TrafficKind.AI, "US", "JP"), RouteStandIn(TrafficKind.HONG_KONG, "HK", TrafficRoute.DIRECT))
        assertEquals(
            listOf("AI → Japan (for now)", "Hong Kong sites and apps → No VPN (for now)", "Chinese sites and apps / Everything else → No VPN"), routeLines(context, abroad, standIns)
        )
        val mainland = settings(TrafficRoute(TrafficKind.AI, "US"), TrafficRoute(TrafficKind.CHINA, TrafficRoute.DIRECT), restDirect = false)
        assertEquals(listOf("AI → United States", "Hong Kong sites and apps / Everything else → Main server", "Chinese sites and apps → No VPN"), routeLines(context, mainland, emptyList()))
        assertEquals("no routes, no lines", emptyList<String>(), routeLines(context, mainland.copy(trafficRoutesEnabled = false), emptyList()))
    }

    @Test
    fun `no internet blames the server only when it carries the traffic`() {
        assertEquals(R.string.vpn_no_traffic_hint, running.noTrafficHintRes())
        assertEquals(R.string.vpn_only_no_internet_hint, running.copy(isMainServerIdle = true).noTrafficHintRes())
    }

    @Test
    fun `a start that fails says what to do and keeps the exact reason for the events`() {
        fun find(uri: String) = requireNotNull(VpnStartProblem.find(context, VpnProfile(id = "a", name = "Tokyo", vlessUri = uri), isAdBlockOnly = false))
        assertEquals("Tokyo has no link yet. Open Main server, then edit it or choose another one.", find("").text)
        assertEquals("The link of Tokyo is broken. Open Main server, then edit it or choose another one.", find("nonsense").text)
        val unsupported = find("vless://11111111-2222-3333-4444-555555555555@a.example.net:443?security=reality&type=tcp")
        assertTrue(unsupported.text, unsupported.text.startsWith("Tokyo does not work with its settings now.") && unsupported.log in unsupported.text)

        val failed = VpnStartProblem.of(context, IllegalStateException("proxy/vless: bad thing"))
        assertEquals("proxy/vless: bad thing", failed.log)
        assertFalse("no technical words on the screen", "vless" in failed.text)
        assertEquals("Android has to allow the VPN first. Tap Connect, then OK.", VpnStartProblem.of(context, VpnConsentRequiredException()).text)
    }
}
