package com.opsdeck.app.vpn

import android.content.Context
import android.os.PowerManager
import androidx.test.core.app.ApplicationProvider
import com.google.gson.Gson
import com.opsdeck.app.model.AppContainer
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/** 1.0.0-rc.28: fixes from the audit of the VPN tab. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class Rc28VpnAuditFixesTest {

    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val prefs get() = AppContainer.get(ctx).securityPreferences
    private fun link(host: String) = "vless://11111111-2222-3333-4444-555555555555@$host:443?security=tls&type=ws&sni=$host"
    private fun server(id: String, country: String) =
        VpnProfile(id = id, name = id, vlessUri = link("$id.example.net"), countryCode = country)

    @Test
    fun `each app mode keeps its own list`() {
        val only = VpnSettings(perAppMode = PerAppProxyMode.ONLY_SELECTED, selectedAppPackages = listOf("ai"))
        val bypass = only.withPerAppMode(PerAppProxyMode.BYPASS_SELECTED)
        assertEquals("apps chosen for the VPN must not go around it", emptyList<String>(), bypass.selectedAppPackages)
        val filled = bypass.copy(selectedAppPackages = listOf("cn"))
        assertEquals(listOf("ai"), filled.withPerAppMode(PerAppProxyMode.ONLY_SELECTED).selectedAppPackages)
        val all = filled.withPerAppMode(PerAppProxyMode.ALL_APPS)
        assertEquals(listOf("ai"), all.withPerAppMode(PerAppProxyMode.ONLY_SELECTED).selectedAppPackages)
        assertEquals(listOf("cn"), all.withPerAppMode(PerAppProxyMode.BYPASS_SELECTED).selectedAppPackages)
        assertSame(only, only.withPerAppMode(PerAppProxyMode.ONLY_SELECTED))
    }

    @Test
    fun `a list from an older version is not lost, and a saved list keeps the one in use`() {
        val old = VpnSettings(perAppMode = PerAppProxyMode.ALL_APPS, selectedAppPackages = listOf("ai"))
        assertEquals(listOf("ai"), old.withPerAppMode(PerAppProxyMode.ONLY_SELECTED).selectedAppPackages)
        val saved = CustomPerAppPreset("1", "Direct", PerAppProxyMode.BYPASS_SELECTED, listOf("cn"))
        val used = VpnSettings(perAppMode = PerAppProxyMode.ONLY_SELECTED, selectedAppPackages = listOf("ai"))
            .withSavedAppList(saved, setOf("cn", "ai"), "self", replace = true)!!
        assertEquals(listOf("cn"), used.selectedAppPackages)
        assertEquals(listOf("ai"), used.withPerAppMode(PerAppProxyMode.ONLY_SELECTED).selectedAppPackages)
    }

    @Test
    fun `the switch of each choice is remembered and stored`() {
        val strict = VpnSettings(profiles = listOf(server("a", "DE")), switchRule = VpnServerSwitchRule.MANUAL_STRICT)
        val fastest = strict.withChooser(VpnServerChooser.FASTEST)
        assertEquals(VpnServerSwitchRule.SMART_STICKY, fastest.switchRule)
        prefs.saveVpnSettings(fastest)
        val reloaded = prefs.sanitizeDecodedVpnSettings(Gson().fromJson(Gson().toJson(prefs.loadVpnSettings()), VpnSettings::class.java))
        assertEquals(VpnServerSwitchRule.MANUAL_STRICT, reloaded.withChooser(VpnServerChooser.USER).switchRule)
        assertEquals(VpnServerSwitchRule.MANUAL_STRICT, reloaded.withPickedServer("a").switchRule)
        val on = strict.copy(switchRule = VpnServerSwitchRule.MANUAL_FAILOVER, chooserSwitchesOff = listOf("USER"))
        assertNull("turned on again by the user", on.withChooser(VpnServerChooser.FASTEST).chooserSwitchesOff)
    }

    @Test
    fun `servers on nodes are added once and known ones are linked`() {
        val before = VpnSettings(profiles = listOf(server("a", "DE")), activeProfileId = "a")
        val after = before.withNodeServers(mapOf("node-a" to link("a.example.net"), "node-b" to link("b.example.net"), "node-c" to "no link"))
        assertEquals(listOf("node-a", "node-b"), after.profiles.map { it.nodeHostname })
        assertEquals("a", after.activeProfileId)
        assertSame(after, after.withNodeServers(mapOf("node-b" to link("b.example.net"))))
        val fresh = VpnSettings().withNodeServers(mapOf("node-b" to link("b.example.net")))
        assertEquals(fresh.profiles.single().id, fresh.activeProfileId)
    }

    @Test
    fun `another country is used at once, also right after a switch`() = runTest {
        shadowOf(ctx.getSystemService(Context.POWER_SERVICE) as PowerManager).setIsInteractive(true)
        val servers = listOf(server("de", "DE"), server("jp", "JP"), server("us", "US"))
        var settings = VpnSettings(
            profiles = servers, activeProfileId = "de", switchRule = VpnServerSwitchRule.COUNTRY_BEST,
            preferredCountryCode = "DE", autoCheckIntervalMinutes = VpnAutoCheckInterval.NEVER.minutes
        )
        prefs.saveVpnSettings(settings)
        val wake = Channel<Unit>(Channel.CONFLATED)
        val switches = mutableListOf<String>()
        val coordinator = VpnAutoSwitchCoordinator(
            context = ctx, scope = backgroundScope, wakeSignal = wake, forceCheckRequested = AtomicBoolean(false),
            isNetworkDropDetected = { false }, clearNetworkDropDetected = {}, isUnderlyingNetworkAvailable = { true },
            currentSwitchRule = { settings.switchRule }, isLiveSession = { true }, updateSessionState = { _, _ -> true },
            applySessionHealth = { _, _ -> }, trackProbeEnter = {}, trackProbeExit = {}, onRequestImmediateCheck = {},
            onSwitchToProfile = { _, id, _ -> switches += id },
            clock = { 1_700_000_000_000L + testScheduler.currentTime }, loadSettings = { settings },
            probeProfiles = { list, _ -> list.associate { it.id to 50L } }
        )
        coordinator.launchAutoSwitchLoop("de", 1L, -1L)
        wake.trySend(Unit)
        advanceTimeBy(60_000L)
        assertTrue("nothing changed, so nothing is tested", switches.isEmpty())

        settings = settings.copy(preferredCountryCode = "JP")
        wake.trySend(Unit)
        runCurrent()
        assertEquals(listOf("jp"), switches)

        // Changed again while the tunnel restarts: the next session notices
        settings = settings.copy(preferredCountryCode = "US")
        coordinator.launchAutoSwitchLoop("jp", 2L, -1L)
        runCurrent()
        assertEquals(listOf("jp", "us"), switches)
    }
}
