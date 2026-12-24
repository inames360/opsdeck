package com.opsdeck.app.ui

import android.content.res.Configuration
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.opsdeck.app.R
import com.opsdeck.app.ui.terminal.TerminalAccessoryAndCommandBar
import com.opsdeck.app.ui.terminal.isSecretPrompt
import com.opsdeck.app.ui.theme.OpsDeckTheme
import com.opsdeck.app.ui.theme.ThemeMode
import com.opsdeck.app.ui.vpn.VpnBlockedSitesCard
import com.opsdeck.app.ui.vpn.VpnRoutingAndBatteryCard
import com.opsdeck.app.ui.vpn.filterListDescriptionRes
import com.opsdeck.app.ui.vpn.latencyAge
import com.opsdeck.app.ui.vpn.shortRes
import com.opsdeck.app.ui.vpn.subtitleRes
import com.opsdeck.app.ui.vpn.titleRes
import com.opsdeck.app.ui.vpn.labelRes
import com.opsdeck.app.ui.vpn.vpnTitleRes
import com.opsdeck.app.vpn.AdBlockListManager
import com.opsdeck.app.vpn.BlockedSite
import com.opsdeck.app.vpn.BlockedSiteRecorder
import com.opsdeck.app.vpn.BlockedSiteRecording
import com.opsdeck.app.vpn.LanInterfaceKind
import com.opsdeck.app.vpn.VpnAutoCheckInterval
import com.opsdeck.app.vpn.VpnConnectionState
import com.opsdeck.app.vpn.VpnHealth
import com.opsdeck.app.vpn.VpnHealthPolicy
import com.opsdeck.app.vpn.VpnRoutingMode
import com.opsdeck.app.vpn.VpnServerSwitchRule
import com.opsdeck.app.vpn.VpnSettings
import com.opsdeck.app.vpn.VpnStatusWidgetProvider
import com.opsdeck.app.vpn.VpnTunnelMode
import com.opsdeck.app.vpn.XrayConfigBuilder
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w400dp-h860dp-xhdpi")
class Rc14UxFixesTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun recorderKeepsOnlyBlockedDomainsFromTheCoreLog() {
        // Lines as written by Xray 26.12.22
        fun parse(line: String) = BlockedSiteRecorder.blockedDomain("2026/12/24 23:34:50.458410 [Info] [4268767953] $line")
        assertEquals("x.ads.example.net", parse("app/dns: returning 1 IP(s) for domain x.ads.example.net -> [0.0.0.0]"))
        assertEquals("api.track.example.org", parse("app/dispatcher: taking detour [block] for [tcp:api.track.example.org:443]"))
        assertNull("allowed site", parse("app/dispatcher: taking detour [proxy] for [tcp:www.example.com:443]"))
        assertNull("QUIC is refused everywhere", parse("app/dispatcher: taking detour [block] for [udp:www.example.com:443]"))
        assertNull("static host that is not a block", parse("app/dns: returning 1 IP(s) for domain dns.example.com -> [203.0.113.9]"))
        assertNull("an IP address cannot be allowlisted", parse("app/dispatcher: taking detour [block] for [tcp:203.0.113.9:853]"))
        assertNull("browser DoH canary", parse("app/dns: returning 1 IP(s) for domain use-application-dns.net -> [0.0.0.0]"))

        val first = BlockedSiteRecorder.merge(emptyList(), listOf("a.example.net", "b.example.net", "a.example.net"), 1L)
        val merged = BlockedSiteRecorder.merge(first, listOf("b.example.net"), 2L)
        assertEquals(listOf(BlockedSite("b.example.net", 2L, 2), BlockedSite("a.example.net", 1L, 2)), merged)
        assertEquals(50, BlockedSiteRecorder.merge(emptyList(), (1..80).map { "h$it.example.net" }, 1L).size)
    }

    @Test
    fun coreLogsSitesOnlyWhileRecording() {
        fun log(json: String) = JsonParser.parseString(json).asJsonObject.getAsJsonObject("log")
        val uri = "vless://11111111-2222-3333-4444-555555555555@a.example.net:443?security=tls&type=ws"
        for (lowPower in listOf(true, false)) {
            val normal = listOf(
                log(XrayConfigBuilder.buildAdBlockOnlyConfigJson(lowPowerMode = lowPower)),
                log(XrayConfigBuilder.buildXrayConfigJson(uri, lowPowerMode = lowPower))
            )
            normal.forEach {
                assertFalse(it.has("error"))
                assertEquals(if (lowPower) "error" else "warning", it.get("loglevel").asString)
            }
        }
        listOf(
            log(XrayConfigBuilder.buildAdBlockOnlyConfigJson(blockedSitesLogPath = "/x.log")),
            log(XrayConfigBuilder.buildXrayConfigJson(uri, blockedSitesLogPath = "/x.log"))
        ).forEach {
            assertEquals("info", it.get("loglevel").asString)
            assertEquals("/x.log", it.get("error").asString)
        }
        val context = composeRule.activity
        val leftover = java.io.File(context.cacheDir, "blocked_sites.log").apply { writeText("old") }
        assertNull(BlockedSiteRecorder.sessionLogPath(context))
        assertFalse("a leftover log is removed", leftover.exists())
    }

    @Test
    fun blockedSiteIsAllowedInOneTapAndRecordingAsksFirst() {
        val allowed = mutableListOf<String>()
        var started = false
        composeRule.setContent {
            OpsDeckTheme(themeMode = ThemeMode.DARK) {
                VpnBlockedSitesCard(
                    domainCheckInput = "", onDomainCheckInputChange = {}, domainInspection = null, isInspectingDomain = false,
                    onCheckDomainClick = {}, onAllow = { allowed.add(it) }, onBlock = {},
                    recording = BlockedSiteRecording(sites = listOf(BlockedSite("cdn.example.net", 1L, 3), BlockedSite("ok.example.net", 1L, 1))),
                    canRecord = true, allowedDomains = listOf("ok.example.net"),
                    onStartRecording = { started = true }, onStopRecording = {}
                )
            }
        }
        composeRule.onNodeWithText("cdn.example.net ×3").assertExists()
        composeRule.onNodeWithText("Allowed").assertIsNotEnabled()
        composeRule.onNodeWithText("Allow").performClick()
        assertEquals(listOf("cdn.example.net"), allowed)
        composeRule.onNodeWithText("Record").performClick()
        composeRule.onNodeWithText("Record blocked sites?").assertExists()
        assertFalse(started)
    }

    @Test
    fun lanSharingWarnsBeforeItOpens() {
        val saved = mutableListOf<VpnSettings>()
        composeRule.setContent {
            OpsDeckTheme(themeMode = ThemeMode.DARK) {
                androidx.compose.foundation.lazy.LazyColumn {
                    item { VpnRoutingAndBatteryCard(settings = VpnSettings(), onPersistSettings = { s, _ -> saved.add(s) }) }
                }
            }
        }
        composeRule.onNodeWithText("Share VPN to Hotspot / LAN").performScrollTo().performClick()
        composeRule.onNodeWithText("Share VPN without a password?").assertExists()
        assertTrue(saved.isEmpty())
        composeRule.onNodeWithText("Share").performClick()
        assertTrue(saved.single().allowLanProxy)
    }

    @Test
    fun passwordPromptsAreRecognised() {
        listOf("[sudo] password for ops:", "ops@alpha's password: ", "Enter passphrase for key '/home/ops/.ssh/id':", "Password:", "[sudo] ops 的密碼：")
            .forEach { assertTrue(it, isSecretPrompt(it)) }
        listOf("ops@alpha:~$", "ops@alpha:~$ cat password:x", "password updated successfully", "")
            .forEach { assertFalse(it, isSecretPrompt(it)) }
    }

    @Test
    fun passwordIsMaskedAndNeverSentAsACommand() {
        var secret by mutableStateOf<String?>("hunter2")
        val commands = mutableListOf<String>()
        var secretsSent = 0
        composeRule.setContent {
            OpsDeckTheme(themeMode = ThemeMode.DARK) {
                TerminalAccessoryAndCommandBar(
                    isImeVisible = false, isConnected = true, commandInput = "",
                    onCommandInputChange = {}, onSpecialKey = {}, onExecuteCommand = { commands.add(it) },
                    secretInput = secret, onToggleSecret = { secret = null }, onSendSecret = { secretsSent++ }
                )
            }
        }
        val field = composeRule.onNode(hasSetTextAction()).fetchSemanticsNode().config
        assertTrue(field.contains(SemanticsProperties.Password))
        assertFalse(field.getOrNull(SemanticsProperties.EditableText)?.text.orEmpty().contains("hunter2"))
        composeRule.onNodeWithText("Send").performClick()
        assertEquals(1, secretsSent)
        assertTrue(commands.isEmpty())
        composeRule.onNodeWithContentDescription("Back to command input").performClick()
        composeRule.onNodeWithContentDescription("Type a password").assertExists()
    }

    @Test
    fun latencyShowsItsAge() {
        val minute = 60_000L
        val now = 10_000L * minute
        assertNull(latencyAge(0L, now))
        assertNull(latencyAge(now - 30_000L, now))
        assertEquals("5m", latencyAge(now - 5 * minute, now))
        assertEquals("3h", latencyAge(now - 200 * minute, now))
        assertEquals("2d", latencyAge(now - 3000 * minute, now))
    }

    /** The resources repeat the English text of these types, so a change in one place must fail here. */
    @Test
    fun englishResourcesMatchTheTypes() {
        val text: (Int) -> String = { composeRule.activity.getString(it) }
        VpnServerSwitchRule.entries.forEach {
            assertEquals(listOf(it.shortLabel, it.title, it.subtitle), listOf(text(it.shortRes), text(it.titleRes), text(it.subtitleRes)))
        }
        VpnAutoCheckInterval.entries.forEach { assertEquals(it.shortLabel, text(it.shortRes)) }
        VpnRoutingMode.entries.forEach { assertEquals(it.shortLabel to it.subtitle, text(it.shortRes) to text(it.subtitleRes)) }
        VpnTunnelMode.entries.forEach { assertEquals(it.shortLabel to it.subtitle, text(it.shortRes) to text(it.subtitleRes)) }
        LanInterfaceKind.entries.forEach { assertEquals(it.label, text(it.labelRes)) }
        AdBlockListManager.BUILTIN_LISTS.filter { it.url.isNotBlank() }.forEach { list ->
            assertEquals(list.description, filterListDescriptionRes(list.id)?.let(text))
        }
        for (state in VpnConnectionState.entries) for (health in VpnHealth.entries) for (adOnly in listOf(true, false)) {
            assertEquals(VpnHealthPolicy.heroTitle(state, health, adOnly), text(vpnTitleRes(state, health, adOnly)))
        }
        VpnStatusWidgetProvider.WIDGET_TEXTS.forEach { (english, res) -> assertEquals(english, text(res)) }
    }

    @Test
    fun traditionalChinesePhonesGetChineseText() {
        fun connect(tag: String): String {
            val config = Configuration(composeRule.activity.resources.configuration).apply { setLocale(Locale.forLanguageTag(tag)) }
            return composeRule.activity.createConfigurationContext(config).getString(R.string.vpn_connect)
        }
        for (tag in listOf("zh-Hant-HK", "zh-Hant-TW", "zh-HK", "zh-TW")) assertEquals(tag, "連接 VPN", connect(tag))
        assertEquals("Connect VPN", connect("en-SG"))
    }
}
