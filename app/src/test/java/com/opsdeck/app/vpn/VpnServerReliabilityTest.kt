package com.opsdeck.app.vpn

import android.content.Context
import android.os.PowerManager
import androidx.test.core.app.ApplicationProvider
import com.opsdeck.app.model.AppContainer
import com.google.gson.JsonParser
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/** 1.0.0-rc.20: failover, retry, server import and link parsing. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class VpnServerReliabilityTest {

    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val base = 1_700_000_000_000L
    private val uuid = "11111111-2222-3333-4444-555555555555"
    private fun link(host: String) = "vless://$uuid@$host:443?security=tls&type=ws&sni=$host"
    private fun server(id: String, country: String = "DE") =
        VpnProfile(id = id, name = id, vlessUri = link("$id.example.net"), countryCode = country)

    @Before
    fun screenOn() {
        val pm = ctx.getSystemService(Context.POWER_SERVICE) as PowerManager
        shadowOf(pm).setIsInteractive(true)
        shadowOf(pm).setIsPowerSaveMode(false)
    }

    private class Run(
        val coordinator: VpnAutoSwitchCoordinator,
        val force: AtomicBoolean,
        val probes: MutableList<List<String>>,
        val switches: MutableList<Pair<String, String>>,
        val health: MutableList<VpnHealth>,
        val wake: Channel<Unit>
    )

    /** The live tunnel never answers (generation -1); [answers] says which servers answer a direct test. */
    private fun TestScope.run(settings: VpnSettings, answers: () -> Map<String, Long>): Run {
        AppContainer.get(ctx).securityPreferences.saveVpnSettings(settings)
        val force = AtomicBoolean(false)
        val probes = mutableListOf<List<String>>()
        val switches = mutableListOf<Pair<String, String>>()
        val health = mutableListOf<VpnHealth>()
        val wake = Channel<Unit>(Channel.CONFLATED)
        val coordinator = VpnAutoSwitchCoordinator(
            context = ctx, scope = backgroundScope, wakeSignal = wake, forceCheckRequested = force,
            isNetworkDropDetected = { false }, clearNetworkDropDetected = {}, isUnderlyingNetworkAvailable = { true },
            currentSwitchRule = { settings.switchRule }, isLiveSession = { true }, updateSessionState = { _, _ -> true },
            applySessionHealth = { _, t -> health += t(VpnRuntimeSnapshot()).health },
            trackProbeEnter = {}, trackProbeExit = {}, onRequestImmediateCheck = {},
            onSwitchToProfile = { _, id, reason -> switches += id to reason },
            clock = { base + testScheduler.currentTime }, loadSettings = { settings },
            probeProfiles = { list, _ ->
                probes += list.map { it.id }
                list.associate { it.id to (answers()[it.id] ?: VpnServerSwitchEngine.DELAY_UNREACHABLE) }
            }
        )
        return Run(coordinator, force, probes, switches, health, wake)
    }

    @Test
    fun `an outage of every server is checked again within seconds, then fails over`() = runTest {
        val settings = VpnSettings(
            profiles = listOf(server("a"), server("b")), activeProfileId = "a", switchRule = VpnServerSwitchRule.MANUAL_FAILOVER
        )
        var up = emptyMap<String, Long>()
        val r = run(settings) { up }
        r.coordinator.launchAutoSwitchLoop("a", 1L, -1L)
        r.force.set(true)
        runCurrent()
        assertTrue(r.switches.isEmpty())
        up = mapOf("b" to 80L)
        advanceTimeBy(16_000L)
        runCurrent()
        assertEquals("b", r.switches.single().first)
        assertEquals(
            "the backup is temporary, the user's choice stays selected", "a",
            AppContainer.get(ctx).securityPreferences.loadVpnSettings().activeProfileId
        )
    }

    @Test
    fun `turning the screen on during an outage checks at once`() = runTest {
        val pm = ApplicationProvider.getApplicationContext<Context>().getSystemService(Context.POWER_SERVICE) as android.os.PowerManager
        org.robolectric.Shadows.shadowOf(pm).setIsInteractive(false)
        var answers = emptyMap<String, Long>()
        val r = run(VpnSettings(profiles = listOf(server("a"), server("b")), activeProfileId = "a", switchRule = VpnServerSwitchRule.MANUAL_FAILOVER)) { answers }
        r.coordinator.launchAutoSwitchLoop("a", 1L, -1L)
        r.force.set(true)
        advanceTimeBy(15_000L + 30_000L + 60_000L + 120_000L + 240_000L + 10_000L)
        answers = mapOf("b" to 50L)
        org.robolectric.Shadows.shadowOf(pm).setIsInteractive(true)
        r.wake.trySend(Unit)
        advanceTimeBy(5_000L)
        assertEquals(listOf("b"), r.switches.map { it.first })
    }

    @Test
    fun `a long outage is retried less and less often`() = runTest {
        val settings = VpnSettings(
            profiles = listOf(server("a"), server("b")), activeProfileId = "a", switchRule = VpnServerSwitchRule.MANUAL_FAILOVER,
            autoCheckIntervalMinutes = 360
        )
        val r = run(settings) { emptyMap() }
        r.coordinator.launchAutoSwitchLoop("a", 1L, -1L)
        r.force.set(true)
        advanceTimeBy(3_600_000L)
        // 15+30+60+120 s, then every 240 s
        assertTrue("rounds in an hour: ${r.health.size}", r.health.size in 15..20)
        assertEquals(240_000L, VpnHealthPolicy.degradedRetryDelayMs(9, isScreenInteractive = true))
        assertEquals(900_000L, VpnHealthPolicy.degradedRetryDelayMs(6, isScreenInteractive = false))
        assertEquals(15_000L, VpnHealthPolicy.degradedRetryDelayMs(1, isScreenInteractive = false))
    }

    @Test
    fun `manual lock keeps checking without traffic but never switches`() = runTest {
        val settings = VpnSettings(
            profiles = listOf(server("a"), server("b")), activeProfileId = "a", switchRule = VpnServerSwitchRule.MANUAL_STRICT
        )
        val r = run(settings) { mapOf("b" to 50L) }
        r.coordinator.launchAutoSwitchLoop("a", 1L, -1L)
        r.force.set(true)
        advanceTimeBy(60_000L)
        assertTrue(r.health.size >= 3)
        assertTrue("only its own server is asked", r.switches.isEmpty() && r.probes.all { it == listOf("a") })
    }

    @Test
    fun `a tunnel that keeps failing while its server answers is not restarted forever`() = runTest {
        val settings = VpnSettings(
            profiles = listOf(server("a"), server("b")), activeProfileId = "a", switchRule = VpnServerSwitchRule.MANUAL_FAILOVER
        )
        val r = run(settings) { mapOf("a" to 60L) }
        repeat(30) {
            val job = r.coordinator.launchAutoSwitchLoop("a", 1L, -1L)
            r.force.set(true)
            advanceTimeBy(20_000L)
            job.cancel()
            runCurrent()
        }
        assertEquals(listOf("a", "a"), r.switches.map { it.first })
        assertEquals(VpnHealth.DEGRADED, r.health.last())
    }

    @Test
    fun `country with fallback tests other countries only when the chosen one is down`() = runTest {
        val settings = VpnSettings(
            profiles = listOf(server("a", "DE"), server("b", "DE"), server("c", "SG")), activeProfileId = "a",
            switchRule = VpnServerSwitchRule.COUNTRY_FALLBACK_GLOBAL, preferredCountryCode = "DE"
        )
        val r = run(settings) { mapOf("b" to 70L, "c" to 20L) }
        r.coordinator.launchAutoSwitchLoop("a", 1L, -1L)
        r.force.set(true)
        advanceTimeBy(1_000L)
        assertEquals("b", r.switches.single().first)
        assertTrue(r.probes.none { "c" in it })

        val down = run(settings) { mapOf("c" to 20L) }
        down.coordinator.launchAutoSwitchLoop("a", 1L, -1L)
        down.force.set(true)
        advanceTimeBy(1_000L)
        assertEquals("c", down.switches.single().first)
    }

    @Test
    fun `importing a saved server again repairs its keys and keeps the user's settings`() {
        fun reality(pbk: String, name: String, fp: String = "chrome") =
            "vless://$uuid@192.0.2.7:443?security=reality&type=tcp&sni=www.example.com&fp=$fp&pbk=$pbk&sid=ab#$name"
        val mine = VpnProfile(
            id = "mine", name = "My name", vlessUri = reality("oldKey", "Old"), countryCode = "SG",
            routingModeOverride = VpnRoutingMode.BYPASS_LAN_AND_CN, lastRealDelayMs = -2L, lastDelayCheckedAtMs = 5L
        )
        val merge = VpnSubscriptionImporter.mergeImported(
            listOf(mine), VpnSubscriptionImporter.parseSubscriptionPayload(reality("newKey", "New") + "\n" + link("x.example.net"))
        )
        assertEquals(setOf("mine"), merge.updatedIds)
        assertEquals(1, merge.added.size)
        assertEquals(mine.copy(vlessUri = reality("newKey", "New"), lastRealDelayMs = -1L, lastDelayCheckedAtMs = 0L), merge.profiles.first())

        val same = VpnSubscriptionImporter.mergeImported(
            listOf(mine), VpnSubscriptionImporter.parseSubscriptionPayload(reality("oldKey", "Renamed", fp = "firefox"))
        )
        assertTrue(same.updatedIds.isEmpty() && same.added.isEmpty())
        assertEquals(listOf(mine), same.profiles)
    }

    @Test
    fun `shadowsocks links with a slash before the query are read and plugins are named`() {
        val outline = XrayConfigBuilder.parseProxyUri("ss://Y2hhY2hhMjAtaWV0Zi1wb2x5MTMwNTpwdw@192.0.2.9:8388/?outline=1#Out")
        assertEquals(8388, outline?.port)
        assertNull(outline?.let { XrayConfigBuilder.validateProfileConfig(it) })
        val uri = "ss://YWVzLTI1Ni1nY206cHc@192.0.2.9:8388/?plugin=obfs-local%3Bobfs%3Dhttp#P"
        val plugin = VpnProfile(id = "p", name = "p", vlessUri = uri)
        assertTrue(VpnServerSwitchEngine.unsupportedReason(plugin).orEmpty().contains("obfs-local"))
        assertEquals(false, VpnServerSwitchEngine.isSyncedProfile(plugin))
        val parsed = XrayConfigBuilder.parseProxyUri(uri)
        assertNotNull(parsed)
        assertEquals(parsed, parsed?.let { XrayConfigBuilder.parseProxyUri(XrayConfigBuilder.buildProxyUri(it)) })
    }

    @Test
    fun `the latency test asks for the same TLS name as the tunnel`() {
        fun name(json: String?) = JsonParser.parseString(json).asJsonObject.getAsJsonArray("outbounds")[0].asJsonObject
            .getAsJsonObject("streamSettings").getAsJsonObject("tlsSettings").get("serverName").asString
        val uri = "vless://$uuid@front.example.net:443?security=tls&type=ws&host=my.example.org&path=%2Fx"
        assertEquals("my.example.org", name(XrayConfigBuilder.buildXrayConfigJson(uri, VpnRoutingMode.GLOBAL_NO_ROUTING)))
        assertEquals("my.example.org", name(XrayConfigBuilder.buildProbeConfigJson(uri, resolvedAddressOverride = "192.0.2.1")))
        assertEquals("my.example.org", name(XrayConfigBuilder.buildProbeConfigJson(uri, "192.0.2.1", cdnAddressOverride = "192.0.2.2")))
    }
}
