package com.opsdeck.app.vpn

import android.app.ApplicationExitInfo
import android.content.Context
import android.os.PowerManager
import androidx.test.core.app.ApplicationProvider
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** 1.0.0-rc.35: what happened to the VPN at night can still be read, and shared, in the morning. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class Rc35NightReportTest {
    @get:Rule
    val folder = TemporaryFolder()
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val file by lazy { File(folder.root, "logs/vpn_events.txt") }
    private val now = 1_700_000_000_000L
    private val hour = 3_600_000L
    private val events get() = VpnEventTimeline.events.value

    private fun connected() = VpnEventTimeline.onState(VpnRuntimeSnapshot(state = VpnConnectionState.CONNECTED, activeProfileName = "Tokyo"))
    private fun off(state: VpnConnectionState, message: String) = VpnEventTimeline.onState(VpnRuntimeSnapshot(state = state, statusMessage = message))
    private fun newProcess(at: Long = now, exit: AppExit? = null) = VpnEventTimeline.restartForTests(file, at) { exit }

    @Before
    fun setUp() = newProcess()

    @After
    fun tearDown() = VpnEventTimeline.restartForTests(null)

    @Test
    fun `events are still there after the app ended, for seven days`() {
        VpnEventTimeline.record(VpnEventKind.CONNECTED, "Tokyo", "line one\nline two", now)
        VpnEventTimeline.record(VpnEventKind.WATCHDOG, "Tokyo", "no traffic", now + hour)
        newProcess(now + 2 * hour)
        assertEquals(listOf("no traffic", "line one line two"), events.map { it.detail })
        assertEquals("Tokyo", events[0].profileName)
        newProcess(now + VpnEventTimeline.KEEP_MS + hour / 2)
        assertEquals(listOf("no traffic"), events.map { it.detail })
        assertFalse(file.readText().contains("line one"))
    }

    @Test
    fun `a damaged line does not lose the others`() {
        VpnEventTimeline.record(VpnEventKind.CONNECTED, "Tokyo", "good", now)
        VpnEventTimeline.awaitDiskForTests()
        file.appendText("17000\u001FCONN\n\n#on\u001Fx\n1700")
        newProcess()
        assertEquals(listOf("good"), events.map { it.detail })
    }

    @Test
    fun `android ending the app with the VPN on is noted once`() {
        connected()
        val exit = AppExit(now + 3 * hour, "memory was low", isBySystem = true)
        newProcess(now + 8 * hour, exit)
        assertEquals(listOf(VpnEventKind.APP_ENDED to now + 3 * hour), events.map { it.kind to it.timestampMs })
        newProcess(now + 9 * hour, exit)
        assertEquals(1, events.size)
        // The VPN is on again and the same old end is not taken for a new one
        connected()
        newProcess(now + 10 * hour, exit)
        assertEquals(1, events.count { it.kind == VpnEventKind.APP_ENDED })
        assertEquals("The VPN was on when the phone or the app stopped", events.first().detail)
    }

    @Test
    fun `an end that is not androids fault, or with the VPN off, is no warning`() {
        connected()
        newProcess(now + hour, AppExit(now + hour / 2, "it was updated", isBySystem = false))
        assertEquals(VpnEventKind.DISCONNECTED, events.single().kind)
        connected()
        off(VpnConnectionState.DISCONNECTED, "Disconnected")
        newProcess(now + 3 * hour, AppExit(now + 2 * hour, "memory was low", isBySystem = true))
        assertTrue(events.none { it.kind == VpnEventKind.APP_ENDED })
    }

    @Test
    fun `clearing removes the events for good but not what is known about the end`() {
        connected()
        VpnEventTimeline.record(VpnEventKind.CONNECTED, "Tokyo", "old", now)
        VpnEventTimeline.clear()
        newProcess(now + 2 * hour, AppExit(now + hour, "memory was low", isBySystem = true))
        assertEquals(listOf(VpnEventKind.APP_ENDED), events.map { it.kind })
    }

    @Test
    fun `a disconnect and a failed start are events, a known error is not repeated`() {
        off(VpnConnectionState.DISCONNECTED, "Disconnected")
        assertTrue(events.isEmpty())
        connected()
        off(VpnConnectionState.DISCONNECTED, "Disconnected (another VPN started)")
        assertEquals("Disconnected (another VPN started)", events.single().detail)
        VpnEventTimeline.record(VpnEventKind.ERROR, "Tokyo", "core refused")
        off(VpnConnectionState.ERROR, "Xray start failed: core refused")
        assertEquals(2, events.size)
    }

    @Test
    fun `the notice shows a recent end until it is hidden`() {
        val end = VpnEvent(now, VpnEventKind.APP_ENDED, "", "memory was low")
        assertNotNull(BackgroundLimits.recentEnd(listOf(end), 0L, now + hour))
        assertNull(BackgroundLimits.recentEnd(listOf(end), now + 1, now + hour))
        assertNull(BackgroundLimits.recentEnd(listOf(end), 0L, now + 4 * 24 * hour))
        VpnEventTimeline.hideEndedNotice(now + 5)
        newProcess(now + hour)
        assertEquals(now + 5, VpnEventTimeline.noticeHiddenAtMs.value)
    }

    @Test
    fun `reasons of android are told apart`() {
        listOf(ApplicationExitInfo.REASON_LOW_MEMORY, ApplicationExitInfo.REASON_SIGNALED, ApplicationExitInfo.REASON_FREEZER, ApplicationExitInfo.REASON_OTHER)
            .forEach { assertTrue("$it", AppExit.of(1L, it, "").isBySystem) }
        listOf(ApplicationExitInfo.REASON_USER_REQUESTED, ApplicationExitInfo.REASON_PACKAGE_UPDATED, ApplicationExitInfo.REASON_CRASH, ApplicationExitInfo.REASON_EXIT_SELF)
            .forEach { assertFalse("$it", AppExit.of(1L, it, "").isBySystem) }
        assertEquals("it crashed (boom)", AppExit.of(1L, ApplicationExitInfo.REASON_CRASH, "boom").reason)
    }

    @Test
    fun `battery limits are read from the phone`() {
        val power = shadowOf(ctx.getSystemService(Context.POWER_SERVICE) as PowerManager)
        assertTrue(BackgroundLimits.read(ctx).isBatteryLimited)
        power.setIgnoringBatteryOptimizations(ctx.packageName, true)
        assertFalse(BackgroundLimits.read(ctx).isBatteryLimited)
    }

    @Test
    fun `the report has the events and no server address or password`() {
        val settings = VpnSettings(
            profiles = listOf(
                VpnProfile("a", "Tokyo", "vless://11111111-2222-3333-4444-555555555555@tokyo.my-servers.zone:443?security=tls&type=ws&sni=front.my-servers.zone"),
                VpnProfile("b", "Osaka", "vless://11111111-2222-3333-4444-555555555555@[2001:db8::7]:443?security=tls&type=ws&sni=x.example.net")
            ),
            customBlockedDomains = listOf("private-site.example")
        )
        VpnEventTimeline.record(VpnEventKind.ERROR, "Tokyo", "dial tokyo.my-servers.zone and FRONT.my-servers.zone, 198.51.100.7, 2001:db8::9 failed", now)
        val report = VpnReport.build(ctx, settings, BackgroundLimits(isBatteryLimited = true), now)
        assertTrue(report, report.contains("[Error] Tokyo dial [server] and [server]"))
        assertTrue(report.contains("Battery limits apply: true"))
        listOf("my-servers", "198.51.100.7", "2001:db8", "11111111-2222", "private-site").forEach { assertFalse(it, report.contains(it, ignoreCase = true)) }
        assertTrue("times stay readable", Regex("""\d\d-\d\d \d\d:\d\d:\d\d \[Error]""").containsMatchIn(report))
    }

    @Test
    fun `the report hides the names of the user's own servers, but not words that only contain them`() {
        com.opsdeck.app.model.AppContainer.get(ctx).securityPreferences.adHocSshBookmarksJson = """[{"user":"root","host":"backup-box","port":22}]"""
        com.opsdeck.app.model.SafeLog.w("SSH", "backup-box did not answer")
        val report = VpnReport.build(ctx, VpnSettings(), BackgroundLimits())
        assertEquals(false, report.contains("backup-box"))
        val text = VpnReport.hideAddresses("SSH edge-1 closed, edge-10 stays, hk ok, HKT mobile", VpnSettings(), listOf("edge-1", "HK", ""))
        assertEquals("SSH [host] closed, edge-10 stays, [host] ok, HKT mobile", text)
    }

    @Test
    fun `the report hides a server host in other letters, which is also the name of a server without one`() {
        val link = "vless://11111111-2222-3333-4444-555555555555@节点.example.net:443?security=tls&type=ws"
        val name = checkNotNull(XrayConfigBuilder.parseProxyUri(link)).remark
        val text = VpnReport.hideAddresses("$name failed: dial ${java.net.IDN.toASCII("节点")}.example.net", VpnSettings(profiles = listOf(VpnProfile(id = "a", name = name, vlessUri = link))))
        assertFalse(text, text.contains("节点"))
        assertFalse(text, text.contains("xn--"))
    }
}
