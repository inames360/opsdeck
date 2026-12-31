package com.opsdeck.app.vpn

import android.app.Application
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import com.opsdeck.app.config.VpnImportSignal
import com.opsdeck.app.model.AppContainer
import com.opsdeck.app.ui.components.FeedbackLevel
import com.opsdeck.app.ui.vpn.NodeSyncResult
import com.opsdeck.app.ui.vpn.VpnProfileEditorFields
import com.opsdeck.app.ui.vpn.VpnViewModel
import com.opsdeck.app.ui.vpn.adsOnlyStartOutcome
import com.opsdeck.app.ui.vpn.editorStatus
import com.opsdeck.app.ui.vpn.nodeSyncMessage
import com.opsdeck.app.ui.vpn.sourceNameRes
import com.opsdeck.app.ui.vpn.switchThatHappened
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Buttons and messages of the VPN pages that did not do or say what really happened. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class VpnFunctionFixesTest {

    private val app: Application = ApplicationProvider.getApplicationContext()
    private val prefs get() = AppContainer.get(app).securityPreferences
    private val id = "11111111-2222-3333-4444-555555555555"
    private fun link(host: String, name: String = host) = "vless://$id@$host:443?security=tls&type=ws&sni=$host#$name"
    private val adsOnly = OpsDeckVpnService.PROFILE_ID_ADBLOCK_ONLY

    @Suppress("UNCHECKED_CAST")
    private val live: MutableStateFlow<VpnRuntimeSnapshot>
        get() = OpsDeckVpnService::class.java.getDeclaredField("_state").apply { isAccessible = true }.get(null) as MutableStateFlow<VpnRuntimeSnapshot>

    private fun running(profileId: String, session: Long, state: VpnConnectionState = VpnConnectionState.CONNECTED) =
        VpnRuntimeSnapshot(state = state, activeProfileId = profileId, activeProfileName = profileId, sessionId = session, adBlockEnabled = true)

    @Before
    fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(app)
        reset()
    }

    @After
    fun tearDown() = reset()

    private fun reset() {
        OpsDeckVpnService.resetStateForTests()
        VpnImportSignal.clear()
    }

    @Test
    fun `a server without a flag is saved without a country`() {
        assertEquals("", VpnSubscriptionImporter.parseSubscriptionPayload(link("a.example.net", "Office")).single().countryCode)
        val japan = VpnSubscriptionImporter.parseSubscriptionPayload(link("b.example.net", "%F0%9F%87%AF%F0%9F%87%B5%20Tokyo")).single()
        assertEquals("JP", japan.countryCode)
        val savedEarlier = VpnProfile(id = "x", name = "Office", vlessUri = "", countryCode = VpnServerSwitchEngine.COUNTRY_UNKNOWN)
        assertEquals(VpnServerSwitchEngine.COUNTRY_UNKNOWN, VpnServerSwitchEngine.inferCountryCode(savedEarlier))
        assertEquals("", VpnServerSwitchEngine.countryCodeToSave(savedEarlier))
    }

    @Test
    fun `the editor says why a server cannot connect and what is missing`() {
        fun status(uri: String, hasName: Boolean = true, hasNode: Boolean = false) =
            editorStatus(XrayConfigBuilder.parseProxyUri(uri), isLinkBlank = uri.isBlank(), hasNode = hasNode, hasName = hasName)
        assertEquals(FeedbackLevel.SUCCESS, status(link("a.example.net")).second)
        val noKey = status("vless://$id@a.example.net:443?security=reality&type=tcp&sni=www.example.com#x")
        assertTrue(noKey.first, "public key" in noKey.first)
        assertEquals(FeedbackLevel.ERROR, noKey.second)
        assertEquals(FeedbackLevel.ERROR, status("vless://$id@a.example.net:443?security=none&type=tcp#x").second)
        val noName = status(link("a.example.net"), hasName = false)
        assertTrue(noName.first, "name" in noName.first)
        assertEquals(FeedbackLevel.WARNING, noName.second)
        assertEquals(FeedbackLevel.INFO, status("", hasNode = true).second)
        assertEquals(FeedbackLevel.ERROR, status("vless://broken").second)
    }

    @Test
    fun `a renamed Shadowsocks server keeps what the app cannot use`() {
        val user = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString("aes-256-gcm:secret".toByteArray())
        listOf("/?plugin=v2ray-plugin%3Btls", "/?type=ws&security=tls").forEach { query ->
            val uri = "ss://$user@a.example.net:8388$query#Old"
            val parsed = checkNotNull(XrayConfigBuilder.parseProxyUri(uri))
            assertNotNull(query, XrayConfigBuilder.validateProfileConfig(parsed))
            val renamed = checkNotNull(XrayConfigBuilder.parseProxyUri(VpnProfileEditorFields(parsed).buildUri("New")))
            assertEquals(parsed.copy(remark = "New"), renamed)
        }
        // Made from a VLESS server over WebSocket, whose hidden fields do not belong to Shadowsocks
        val fields = VpnProfileEditorFields(XrayConfigBuilder.parseProxyUri(link("a.example.net")))
        fields.protocol = "shadowsocks"
        fields.encryption = "aes-256-gcm"
        assertNull(XrayConfigBuilder.validateProfileConfig(checkNotNull(XrayConfigBuilder.parseProxyUri(fields.buildUri("x")))))
    }

    @Test
    fun `the editor knows whether something was typed`() {
        val fields = VpnProfileEditorFields(XrayConfigBuilder.parseProxyUri(link("a.example.net")))
        assertFalse(fields.hasChanges)
        fields.sni = "b.example.net"
        assertTrue(fields.hasChanges)
        val empty = VpnProfileEditorFields(null)
        empty.address = "a.example.net"
        assertTrue("half a server counts too", empty.hasChanges)
    }

    @Test
    fun `a speed test tells of a switch only when there was one`() {
        val backup = VpnServerSwitchEngine.SwitchDecision(VpnProfile("b", "B", ""), shouldSwitch = true, reason = "failed over to B")
        val own = VpnServerSwitchRule.MANUAL_FAILOVER
        assertNull("the VPN is off", switchThatHappened(backup, own, isAdsOnlyRunning = false, hasMoved = false))
        assertEquals(backup, switchThatHappened(backup, own, isAdsOnlyRunning = false, hasMoved = true))
        assertEquals("the choice was saved", backup, switchThatHappened(backup, VpnServerSwitchRule.AUTO_BEST_MS, isAdsOnlyRunning = false, hasMoved = false))
        assertNull(switchThatHappened(backup, VpnServerSwitchRule.AUTO_BEST_MS, isAdsOnlyRunning = true, hasMoved = false))
    }

    @Test
    fun `a failed test leaves the state of Ads only alone`() {
        val ads = running(adsOnly, 3L).copy(health = VpnHealth.OK)
        val (after, needsCheck) = VpnServiceRuntimeSupport.applyMeasuredDelaySnapshot(ads, VpnServerSwitchEngine.DELAY_UNREACHABLE)
        assertEquals(VpnHealth.OK, after.health)
        assertFalse(needsCheck)
        val (vpn, vpnNeedsCheck) = VpnServiceRuntimeSupport.applyMeasuredDelaySnapshot(running("a", 3L), VpnServerSwitchEngine.DELAY_UNREACHABLE)
        assertEquals(VpnHealth.DEGRADED, vpn.health)
        assertTrue(vpnNeedsCheck)
    }

    @Test
    fun `getting servers from the nodes says what went wrong`() {
        fun message(result: NodeSyncResult) = nodeSyncMessage(app, result)
        assertEquals("No VPN server found on your nodes" to FeedbackLevel.WARNING, message(NodeSyncResult()))
        val refused = message(NodeSyncResult(failed = 2, firstError = "ERROR: SSH login failed"))
        assertEquals("Nodes with a problem: 2. SSH login failed" to FeedbackLevel.ERROR, refused)
        assertEquals("From your nodes: 0 added, 1 updated" to FeedbackLevel.SUCCESS, message(NodeSyncResult(known = 1)))
        val partly = message(NodeSyncResult(updated = 1, linked = 2, failed = 1, firstError = "timeout"))
        assertTrue(partly.first, "1/2" in partly.first && "timeout" in partly.first)
        assertEquals(FeedbackLevel.WARNING, partly.second)
    }

    @Test
    fun `Ads only is announced once it runs`() {
        val off = VpnRuntimeSnapshot()
        assertNull(adsOnlyStartOutcome(off, off))
        assertNull(adsOnlyStartOutcome(off, running(adsOnly, 0L, VpnConnectionState.CONNECTING)))
        assertEquals(true, adsOnlyStartOutcome(off, running(adsOnly, 4L)))
        assertNull("the VPN that ran before", adsOnlyStartOutcome(running("a", 4L), running("a", 4L)))
        assertNull("still the old start", adsOnlyStartOutcome(running(adsOnly, 4L), running(adsOnly, 4L)))
        val failed = running(adsOnly, 0L, VpnConnectionState.ERROR)
        assertEquals(false, adsOnlyStartOutcome(off, failed))
        assertNull("the failure from before", adsOnlyStartOutcome(failed, failed))
    }

    @Test
    fun `a change that waits belongs to the running connection and outlives the screen`() {
        live.value = running("a", 7L)
        val first = VpnViewModel(app)
        first.persistSettings(first.uiState.value.settings.copy(strictAdBlockDnsGuard = !first.uiState.value.settings.strictAdBlockDnsGuard))
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(first.uiState.value.hasPendingConfigChanges)
        val reopened = VpnViewModel(app)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("the app was closed and opened again", reopened.uiState.value.hasPendingConfigChanges)
        live.value = running("b", 8L)
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse("the new connection has the change", reopened.uiState.value.hasPendingConfigChanges)
    }

    @Test
    fun `a change while it connects waits for that connection`() {
        live.value = running("a", 0L, VpnConnectionState.CONNECTING)
        assertTrue(VpnImportSignal.markChanged())
        val next = OpsDeckVpnService.sessionCounter.get() + 1L
        assertTrue(VpnImportSignal.isWaiting(VpnImportSignal.changedDuringSession.value, running("a", next)))
        assertFalse(VpnImportSignal.isWaiting(VpnImportSignal.changedDuringSession.value, running("a", next + 1L)))
        OpsDeckVpnService.resetStateForTests()
        assertFalse("nothing runs", VpnImportSignal.markChanged())
    }

    @Test
    fun `adding a saved server again leaves Ads only on`() {
        val saved = VpnProfile("b", "B", link("b.example.net"))
        prefs.saveVpnSettings(VpnSettings(profiles = listOf(VpnProfile("a", "A", link("a.example.net")), saved), activeProfileId = "a", adBlockOnlyMode = true))
        live.value = running(adsOnly, 7L)
        val vm = VpnViewModel(app)
        assertEquals("b", vm.quickImportVless(saved.vlessUri)?.id)
        assertTrue(vm.uiState.value.settings.adBlockOnlyMode)
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse("nothing to connect again for", vm.uiState.value.hasPendingConfigChanges)
        live.value = running("a", 8L)
        prefs.saveVpnSettings(prefs.loadVpnSettings().copy(activeProfileId = "a", adBlockOnlyMode = false))
        val connected = VpnViewModel(app)
        assertEquals("b", connected.quickImportVless(saved.vlessUri)?.id)
        assertEquals("the server in use stays the choice", "a", connected.uiState.value.settings.activeProfileId)
    }

    @Test
    fun `a push host the user blocks is blocked`() {
        val settings = VpnSettings(keepPushServices = true, customBlockedDomains = listOf("jpush.cn"), geositeAdsEnabled = false)
        assertFalse("jpush.cn" in settings.effectiveAllowedDomains)
        assertTrue("getui.com" in settings.effectiveAllowedDomains)
        assertEquals(AdBlockDomainVerdict.BLOCKED_CUSTOM, AdBlockDomainInspector.inspect(app, "jpush.cn", settings).verdict)
    }

    @Test
    fun `every fixed source has a name on the pages`() {
        listOf(
            AdBlockDomainInspector.SOURCE_OWN_SITES, AdBlockDomainInspector.SOURCE_DNS_GUARD, AdBlockDomainInspector.SOURCE_GEOSITE,
            AdBlockDomainInspector.SOURCE_GLOBAL, AdBlockDomainInspector.SOURCE_CN, AdBlockDomainInspector.REASON_SMS,
            AdBlockDomainInspector.REASON_NUMBER, AdBlockDomainInspector.REASON_EMAIL, AdBlockDomainInspector.REASON_EXCEPTION,
            AdBlockDomainInspector.REASON_WECHAT,
            AdBlockDomainInspector.AD_DNS_NOTE
        ).forEach { assertNotNull(it, sourceNameRes(it)) }
        assertNull("a downloaded list has its own name", sourceNameRes("EasyList"))
    }

    @Test
    fun `a list address needs a host`() {
        listOf("https://", "https://abc", "https:///list.txt", "http://.net/a", "https://example.").forEach {
            assertFalse(it, AdBlockListManager.isValidRemoteListUrl(it))
        }
        listOf("https://lists.example.net/ads.txt", "https://lists.example.net:8443?x=1", "http://203.0.113.20", "https://[2001:db8::1]/a.txt").forEach {
            assertTrue(it, AdBlockListManager.isValidRemoteListUrl(it))
        }
    }
}
