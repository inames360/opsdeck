package com.opsdeck.app.vpn

import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.os.PowerManager
import androidx.test.core.app.ApplicationProvider
import com.google.gson.JsonParser
import com.opsdeck.app.model.AppContainer
import com.opsdeck.app.work.AdBlockRefreshWorker
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class Rc12VerificationTest {

    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val power = ctx.getSystemService(Context.POWER_SERVICE) as PowerManager
    private val baseMs = 1_700_000_000_000L

    private fun server(id: String, country: String, delayMs: Long = -1L) = VpnProfile(
        id = id,
        name = id,
        countryCode = country,
        lastRealDelayMs = delayMs,
        lastDelayCheckedAtMs = if (delayMs != -1L) baseMs else 0L,
        vlessUri = "vless://11111111-2222-3333-4444-555555555555@$id.example.net:443?security=tls&type=ws&sni=$id.example.net"
    )

    @Before
    fun setUp() {
        shadowOf(power).setIsInteractive(true)
        OutboundActivity.clear()
        OutboundActivity.onStall = null
        XrayCoreBridge.clearRecentProxyActivity()
        OpsDeckVpnService.activeLocalHttpProxy = OpsDeckVpnService.LocalHttpProxyEndpoint(10809)
        OpsDeckVpnService.resetStateForTests()
        AdBlockRefreshWorker.waitingSessionId = 0L
        VpnEventTimeline.clear()
    }

    @After
    fun tearDown() {
        OutboundActivity.onStall = null
        OutboundActivity.clear()
        XrayCoreBridge.stop()
        XrayCoreBridge.coreStarterOverride = null
        XrayCoreBridge.liveDelayProbeOverride = null
        XrayCoreBridge.outboundStatsOverride = null
        XrayCoreBridge.clearRecentProxyActivity()
        OpsDeckVpnService.activeLocalHttpProxy = OpsDeckVpnService.LocalHttpProxyEndpoint(10809)
        OpsDeckVpnService.resetStateForTests()
        AdBlockRefreshWorker.waitingSessionId = 0L
    }

    @Test
    fun `standingInRouteChecksEveryTwoMinutesWhileFineRoutesSleepTenMinutes`() = runTest {
        val main = server("main", "FR")
        val settings = VpnSettings(
            profiles = listOf(main, server("jp1", "JP"), server("jp2", "JP"), server("sg1", "SG"), server("hk1", "HK")),
            activeProfileId = "main",
            trafficRoutesEnabled = true,
            trafficRoutes = listOf(
                TrafficRoute(TrafficKind.AI, "JP"),
                TrafficRoute(TrafficKind.HONG_KONG, "HK"),
                TrafficRoute(TrafficKind.CHINA, TrafficRoute.DIRECT)
            )
        )
        val names = settings.profiles.associate { (if (it.id == "main") "proxy" else TrafficRouteTags.serverTag(it.id)) to it.id }
        val dead = mutableSetOf<String>()
        val moves = mutableListOf<String>()
        val requests = Channel<Boolean>(Channel.CONFLATED)
        var networkTests = 0
        var wakeRounds = 0
        var skipFineTests = true
        val checker = VpnRouteChecker(
            clock = { baseMs + testScheduler.currentTime },
            isScreenOn = { true },
            isNetworkAvailable = { true },
            readSettings = { settings },
            saveDelays = {},
            testServers = { list -> list.associate { it.id to if (it.id in dead) VpnServerSwitchEngine.DELAY_UNREACHABLE else 50L } },
            testOutbound = { tag ->
                networkTests++
                if (names[tag] in dead) RouteAnswer.NONE else RouteAnswer.OK
            },
            useOutbound = { _, _ -> true },
            needsTest = { tag ->
                if (names[tag] == "jp1") wakeRounds++
                !skipFineTests
            },
            screenOnCheckMs = { 10 * 60_000L }
        )
        backgroundScope.launch {
            checker.run("main", requests, {}, { moves += "${it.kind} ${it.to?.server?.id ?: "direct"}" }, { _, _, _ -> })
        }
        advanceTimeBy(10_000L)
        runCurrent()
        wakeRounds = 0
        networkTests = 0
        advanceTimeBy(3_600_000L)
        runCurrent()
        assertEquals("FINE routes wake 6 times/hr with 10-min interval", 6, wakeRounds)
        assertEquals("FINE routes with live traffic need 0 network tests", 0, networkTests)

        // Now force AI onto SG stand-in, then recover jp1 and expect return within 5 minutes (2m + 1m + 1m)
        skipFineTests = false
        dead += listOf("jp1", "jp2")
        requests.trySend(false)
        advanceTimeBy(10_000L)
        runCurrent()
        assertEquals(listOf("AI sg1"), moves)

        dead -= "jp1"
        advanceTimeBy(300_000L)
        runCurrent()
        assertEquals("Recovered preferred server should be restored within 5 minutes while standing in", "AI jp1", moves.last())
    }

    @Test
    fun `screenOnAfterPauseFindsDeadRouteQuickly`() = runTest {
        val main = server("main", "FR")
        val settings = VpnSettings(
            profiles = listOf(main, server("jp1", "JP"), server("jp2", "JP"), server("hk1", "HK")),
            activeProfileId = "main",
            trafficRoutesEnabled = true,
            trafficRoutes = listOf(TrafficRoute(TrafficKind.AI, "JP"), TrafficRoute(TrafficKind.HONG_KONG, "HK"))
        )
        val jp1Tag = TrafficRouteTags.serverTag("jp1")
        val dead = mutableSetOf<String>()
        val moves = mutableListOf<String>()
        val requests = Channel<Boolean>(Channel.CONFLATED)
        val onStall: (String) -> Unit = { requests.trySend(false) }
        OutboundActivity.onStall = onStall
        OutboundActivity.onTested(jp1Tag, works = true, nowMs = 1_000L)
        assertFalse(OutboundActivity.needsTest(jp1Tag, 10 * 60_000L, 10_000L))

        val checker = VpnRouteChecker(
            clock = { baseMs + testScheduler.currentTime },
            isScreenOn = { true },
            isNetworkAvailable = { true },
            readSettings = { settings },
            saveDelays = {},
            testServers = { list -> list.associate { it.id to 50L } },
            testOutbound = { tag -> if (tag in dead) RouteAnswer.NONE else RouteAnswer.OK },
            useOutbound = { _, _ -> true },
            needsTest = { tag -> OutboundActivity.needsTest(tag, 10 * 60_000L, 20_000L) },
            onTested = { tag, works -> OutboundActivity.onTested(tag, works, 20_000L) },
            screenOnCheckMs = { 10 * 60_000L }
        )
        backgroundScope.launch {
            checker.run("main", requests, {}, { moves += "${it.kind} ${it.to?.server?.id ?: "direct"}" }, { _, _, _ -> })
        }
        advanceTimeBy(10_000L)
        runCurrent()

        // Simulate short screen-off pause clearing lastAnswerMs
        OutboundActivity.onSamplesPaused()
        assertTrue("onSamplesPaused must force needsTest=true immediately", OutboundActivity.needsTest(jp1Tag, 10 * 60_000L, 20_000L))
        dead += jp1Tag
        OutboundActivity.onConnection(jp1Tag, "tcp:claude.ai:443", nowMs = 20_000L)
        OutboundActivity.onSample(emptyMap(), nowMs = 28_000L)
        advanceTimeBy(10_000L)
        runCurrent()
        assertEquals(listOf("AI jp2"), moves)
    }

    @Test
    fun `directTrafficHealthTransitionsAndNotInTunnelRecovery`() = runTest {
        XrayCoreBridge.coreStarterOverride = { _, _, _ -> Result.success({}) }
        assertTrue(XrayCoreBridge.start("{}", 0).isSuccess)
        val main = server("main", "HK")
        val settings = VpnSettings(
            profiles = listOf(main, server("jp1", "JP")),
            activeProfileId = "main",
            switchRule = VpnServerSwitchRule.MANUAL_FAILOVER,
            autoCheckIntervalMinutes = VpnAutoCheckInterval.NEVER.minutes,
            trafficRoutesEnabled = true,
            restDirect = true,
            trafficRoutes = listOf(
                TrafficRoute(TrafficKind.AI, "JP"),
                TrafficRoute(TrafficKind.HONG_KONG, TrafficRoute.DIRECT),
                TrafficRoute(TrafficKind.CHINA, TrafficRoute.DIRECT)
            )
        )
        AppContainer.get(ctx).securityPreferences.saveVpnSettings(settings)
        OpsDeckVpnService.activeLocalHttpProxy = OpsDeckVpnService.LocalHttpProxyEndpoint(10809, "sbx", "pw", restDirect = true)

        val wake = Channel<Unit>(Channel.CONFLATED)
        var networkChanged = false
        var networkAvailable = true
        var health: VpnHealth? = null
        var directAnswer = RouteAnswer.OK
        var dropDuringDirectTest = false
        var nextDirectAnswer: RouteAnswer? = null
        val coordinator = VpnAutoSwitchCoordinator(
            context = ctx,
            scope = backgroundScope,
            wakeSignal = wake,
            forceCheckRequested = AtomicBoolean(false),
            isNetworkDropDetected = { networkChanged },
            clearNetworkDropDetected = { networkChanged = false },
            isUnderlyingNetworkAvailable = { networkAvailable },
            currentSwitchRule = { settings.switchRule },
            isLiveSession = { true },
            updateSessionState = { _, _ -> true },
            applySessionHealth = { _, fn -> health = fn(VpnRuntimeSnapshot(health = health ?: VpnHealth.UNKNOWN)).health },
            trackProbeEnter = {},
            trackProbeExit = {},
            onRequestImmediateCheck = {},
            onSwitchToProfile = { _, _, _ -> },
            clock = { baseMs + testScheduler.currentTime },
            loadSettings = { settings },
            probeProfiles = { list, _ -> list.associate { it.id to 40L } },
            testOutbound = {
                if (dropDuringDirectTest) {
                    dropDuringDirectTest = false
                    networkChanged = true
                    RouteAnswer.NONE
                } else {
                    val ans = directAnswer
                    nextDirectAnswer?.let { directAnswer = it; nextDirectAnswer = null }
                    ans
                }
            }
        )
        coordinator.launchAutoSwitchLoop("main", 1L, XrayCoreBridge.currentGeneration())
        runCurrent()

        // Case 1: direct works -> OK
        directAnswer = RouteAnswer.OK
        networkChanged = true
        wake.trySend(Unit)
        advanceTimeBy(5_000L)
        runCurrent()
        assertEquals("Case 1: direct works", VpnHealth.OK, health)

        // Case 2: direct fails -> DEGRADED
        directAnswer = RouteAnswer.NONE
        networkChanged = true
        wake.trySend(Unit)
        advanceTimeBy(5_000L)
        runCurrent()
        assertEquals("Case 2: direct fails", VpnHealth.DEGRADED, health)

        // Case 3: direct recovers on retry -> OK
        directAnswer = RouteAnswer.OK
        advanceTimeBy(30_000L)
        runCurrent()
        assertEquals("Case 3: direct recovers", VpnHealth.OK, health)

        // Case 4: airplane mode -> DEGRADED, then network back with NOT_IN_TUNNEL -> OK
        networkAvailable = false
        networkChanged = true
        wake.trySend(Unit)
        advanceTimeBy(5_000L)
        runCurrent()
        assertEquals("Case 4a: airplane mode", VpnHealth.DEGRADED, health)

        networkAvailable = true
        directAnswer = RouteAnswer.NOT_IN_TUNNEL
        networkChanged = true
        wake.trySend(Unit)
        advanceTimeBy(5_000L)
        runCurrent()
        assertEquals("Case 4b: NOT_IN_TUNNEL after DEGRADED must clear to OK", VpnHealth.OK, health)

        // Case 5: network changes during testDirect() returning stale NONE -> no false "no direct traffic", next round -> OK
        VpnEventTimeline.clear()
        dropDuringDirectTest = true
        directAnswer = RouteAnswer.OK
        networkChanged = true
        wake.trySend(Unit)
        advanceTimeBy(10_000L)
        runCurrent()
        assertEquals("Case 5: re-verified on new network", VpnHealth.OK, health)
        assertTrue(
            "Case 5: stale NONE during handoff must not log 'no direct traffic'",
            VpnEventTimeline.events.value.none { it.detail.contains("no direct traffic") }
        )
    }

    @Test
    fun `currentOfHandlesServerRemovedFromWaysMidSession`() = runTest {
        val main = server("main", "FR")
        var settings = VpnSettings(
            profiles = listOf(main, server("jp1", "JP"), server("sg1", "SG")),
            activeProfileId = "main",
            trafficRoutesEnabled = true,
            trafficRoutes = listOf(TrafficRoute(TrafficKind.AI, "JP"))
        )
        val requests = Channel<Boolean>(Channel.CONFLATED)
        val checker = VpnRouteChecker(
            clock = { baseMs + testScheduler.currentTime },
            isScreenOn = { true },
            isNetworkAvailable = { true },
            readSettings = { settings },
            saveDelays = {},
            testServers = { list -> list.associate { it.id to 50L } },
            testOutbound = { RouteAnswer.OK },
            useOutbound = { _, _ -> true }
        )
        backgroundScope.launch { checker.run("main", requests, {}, {}, { _, _, _ -> }) }
        advanceTimeBy(10_000L)
        runCurrent()
        // Remove jp1 from settings while checker holds Choice("JP", "jp1")
        settings = settings.copy(profiles = listOf(main, server("sg1", "SG")))
        requests.trySend(true)
        advanceTimeBy(5_000L)
        runCurrent()
    }

    @Test
    fun `threeLetterPreferredCountryAndSkippedInitialProfile`() {
        val hk = server("hk1", "HK")
        val jp = server("jp1", "JP")
        val settings3 = VpnSettings(
            profiles = listOf(hk, jp),
            activeProfileId = "hk1",
            switchRule = VpnServerSwitchRule.COUNTRY_BEST,
            preferredCountryCode = "HKG",
            autoSwitchSkipHkCn = true
        )
        assertFalse("HKG preferred must allow HK server", VpnServerSwitchEngine.isSkippedByAutoSwitch(settings3, hk))
        val decision = VpnServerSwitchEngine.evaluateSwitchRule(settings3, "jp1", mapOf("hk1" to 30L, "jp1" to 50L))
        assertEquals("HKG preferred must pick HK", "hk1", decision.targetProfile?.id)

        val settingsJpn = settings3.copy(preferredCountryCode = "JPN", autoSwitchSkipHkCn = false)
        val initial = VpnServiceRuntimeSupport.resolveInitialProfile(
            settings = settingsJpn,
            requestedProfileId = "hk1",
            isAdBlockOnly = false,
            honorSwitchRule = true,
            switchReason = "",
            nowMs = baseMs
        )
        assertEquals("JPN preferred must pick JP even without cached delays", "jp1", initial.profile?.id)

        val chooserSettings = VpnSettings(
            profiles = listOf(hk, jp),
            activeProfileId = "hk1",
            switchRule = VpnServerSwitchRule.MANUAL_FAILOVER,
            preferredCountryCode = "JPN"
        ).withChooser(VpnServerChooser.COUNTRY)
        assertEquals("JPN should be recognised as valid country in chooser", "JPN", chooserSettings.preferredCountryCode)

        val skipSettings = VpnSettings(
            profiles = listOf(hk, jp),
            activeProfileId = "hk1",
            switchRule = VpnServerSwitchRule.AUTO_BEST_MS,
            autoSwitchSkipHkCn = true
        )
        val skipInitial = VpnServiceRuntimeSupport.resolveInitialProfile(
            settings = skipSettings,
            requestedProfileId = "hk1",
            isAdBlockOnly = false,
            honorSwitchRule = true,
            switchReason = "",
            nowMs = baseMs
        )
        assertEquals("Untested skipped HK server must not be picked initially", "jp1", skipInitial.profile?.id)
    }

    @Test
    fun `proxiedNamesInChinaListCoversAiAndDotHkSites`() {
        val main = server("main", "US")
        val jp = server("jp1", "JP")
        val hk = server("hk1", "HK")
        val settings = VpnSettings(
            profiles = listOf(main, jp, hk),
            activeProfileId = "main",
            defaultRoutingMode = VpnRoutingMode.BYPASS_LAN_AND_CN,
            trafficRoutesEnabled = true,
            trafficRoutes = listOf(
                TrafficRoute(TrafficKind.AI, "JP"),
                TrafficRoute(TrafficKind.HONG_KONG, "HK"),
                TrafficRoute(TrafficKind.CHINA, TrafficRoute.DIRECT)
            )
        )
        val json = XrayConfigBuilder.buildXrayConfigJson(
            vlessUri = main.vlessUri,
            routingMode = settings.defaultRoutingMode,
            hasGeoData = true,
            trafficRoutes = settings.trafficRouteRules(main, emptyMap(), "com.opsdeck.app")
        )
        val servers = JsonParser.parseString(json).asJsonObject
            .getAsJsonObject("dns").getAsJsonArray("servers")
        val aliIdx = servers.indexOfFirst { it.isJsonObject && it.asJsonObject.get("address")?.asString == "https://dns.alidns.com/dns-query" }
        assertTrue("AliDNS server must exist in CN bypass config", aliIdx >= 0)
        val beforeAliDomains = servers.take(aliIdx)
            .filter { it.isJsonObject && it.asJsonObject.has("domains") }
            .flatMap { it.asJsonObject.getAsJsonArray("domains").map { d -> d.asString } }
            .toSet()
        assertTrue("geosite:category-ai-!cn must precede AliDNS", "geosite:category-ai-!cn" in beforeAliDomains)
        assertTrue("domain:klingai.com must precede AliDNS", "domain:klingai.com" in beforeAliDomains)
        assertTrue("domain:hk must precede AliDNS", "domain:hk" in beforeAliDomains)
    }

    @Test
    fun `adBlockRefreshWaitingSessionPreservedWhenBackgroundStartThrows`() {
        shadowOf(power).setIsInteractive(false)
        val settings = VpnSettings(adBlockEnabled = true, adBlockAutoApplyRefresh = true)
        AppContainer.get(ctx).securityPreferences.saveVpnSettings(settings)
        val sessionId = OpsDeckVpnService.state.value.sessionId + 1L
        OpsDeckVpnService.resetStateForTests()
        val liveStateField = OpsDeckVpnService::class.java.getDeclaredField("_state").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val liveFlow = liveStateField.get(null) as kotlinx.coroutines.flow.MutableStateFlow<VpnRuntimeSnapshot>
        val previous = liveFlow.value
        liveFlow.value = VpnRuntimeSnapshot(
            state = VpnConnectionState.CONNECTED,
            activeProfileId = "p1",
            adBlockEnabled = true,
            sessionId = sessionId
        )
        try {
            var shouldThrow = true
            val wrapped = object : ContextWrapper(ctx) {
                override fun getApplicationContext(): Context = this
                override fun startForegroundService(service: Intent?): ComponentName? {
                    if (shouldThrow) throw RuntimeException("background start denied")
                    return ComponentName(ctx, OpsDeckVpnService::class.java)
                }
                override fun startService(service: Intent?): ComponentName? {
                    if (shouldThrow) throw RuntimeException("background start denied")
                    return ComponentName(ctx, OpsDeckVpnService::class.java)
                }
            }
            AdBlockRefreshWorker.waitingSessionId = sessionId
            AdBlockRefreshWorker.applyWaiting(wrapped)
            assertEquals("Failed start must keep waitingSessionId for next screen-off retry", sessionId, AdBlockRefreshWorker.waitingSessionId)

            shouldThrow = false
            AdBlockRefreshWorker.applyWaiting(wrapped)
            assertEquals("Successful start must clear waitingSessionId", 0L, AdBlockRefreshWorker.waitingSessionId)
        } finally {
            liveFlow.value = previous
        }
    }

    @Test
    fun `emailLinkSafetyIncludesOpenAiAndBankAlertDomains`() {
        val allowed = VpnSettings().effectiveAllowedDomains
        listOf("r.openai.com", "links.emails.international.lloydsbank.com", "email.alerts.deutsche-bank.de").forEach { host ->
            assertTrue("$host should be in effectiveAllowedDomains", host in allowed)
            assertEquals(
                "$host should be NOT_BLOCKED",
                AdBlockDomainVerdict.NOT_BLOCKED,
                AdBlockDomainInspector.inspect(ctx, host, VpnSettings()).verdict
            )
        }
    }
}
