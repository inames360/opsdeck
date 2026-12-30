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
import com.opsdeck.app.ui.vpn.BlockedSitesContent
import com.opsdeck.app.ui.vpn.VpnEverydaySettingsCard
import com.opsdeck.app.ui.vpn.filterListDescriptionRes
import com.opsdeck.app.ui.vpn.latencyAge
import com.opsdeck.app.ui.vpn.shortRes
import com.opsdeck.app.ui.vpn.subtitleRes
import com.opsdeck.app.ui.vpn.titleRes
import com.opsdeck.app.ui.vpn.labelRes
import com.opsdeck.app.ui.vpn.vpnTitleRes
import com.opsdeck.app.vpn.AdBlockListManager
import com.opsdeck.app.vpn.BlockedSite
import com.opsdeck.app.vpn.BlockedSiteLog
import com.opsdeck.app.vpn.BlockedSites
import com.opsdeck.app.vpn.LanInterfaceKind
import com.opsdeck.app.vpn.VpnAutoCheckInterval
import com.opsdeck.app.vpn.VpnConnectionState
import com.opsdeck.app.vpn.VpnHealth
import com.opsdeck.app.vpn.VpnHealthPolicy
import com.opsdeck.app.vpn.VpnSettings
import com.opsdeck.app.vpn.VpnStatusWidgetProvider
import com.opsdeck.app.vpn.VpnTunnelMode
import com.opsdeck.app.vpn.XrayConfigBuilder
import com.opsdeck.app.vpn.buildAdBlockOnlyConfigJson
import com.opsdeck.app.vpn.buildXrayConfigJson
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
    fun onlyBlockedDomainsAreTakenFromTheCoreLog() {
        // Lines as written by Xray 26.12.22
        fun parse(line: String) = BlockedSiteLog.blockedDomain("2026/12/24 23:34:50.458410 [Info] [4268767953] $line")
        assertEquals("x.ads.example.net", parse("app/dns: returning 1 IP(s) for domain x.ads.example.net -> [0.0.0.0]"))
        assertEquals("api.track.example.org", parse("app/dispatcher: taking detour [block] for [tcp:api.track.example.org:443]"))
        assertNull("allowed site", parse("app/dispatcher: taking detour [proxy] for [tcp:www.example.com:443]"))
        assertNull("QUIC is refused everywhere", parse("app/dispatcher: taking detour [block] for [udp:www.example.com:443]"))
        assertNull("static host that is not a block", parse("app/dns: returning 1 IP(s) for domain dns.example.com -> [203.0.113.9]"))
        assertNull("an IP address cannot be allowlisted", parse("app/dispatcher: taking detour [block] for [tcp:203.0.113.9:853]"))
        assertNull("browser DoH canary", parse("app/dns: returning 1 IP(s) for domain use-application-dns.net -> [0.0.0.0]"))
    }

    @Test
    fun coreLogsSitesOnlyForTheBlockCount() {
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
            assertEquals("connections never reach the system log", "none", it.get("access").asString)
        }
        val context = composeRule.activity
        val leftover = java.io.File(context.cacheDir, "blocked_sites.log").apply { writeText("old") }
        assertNull(BlockedSiteLog.sessionLogPath(context, blocksAds = false))
        assertFalse("a leftover log is removed", leftover.exists())
    }

    @Test
    fun blockedSiteIsAllowedInOneTap() {
        val allowed = mutableListOf<String>()
        val today = BlockedSiteLog.localDay(System.currentTimeMillis())
        composeRule.setContent {
            OpsDeckTheme(themeMode = ThemeMode.DARK) {
                BlockedSitesContent(
                    blocked = BlockedSites(today, 1234, listOf(BlockedSite("cdn.example.net", 1L, 3), BlockedSite("ok.example.net", 1L, 1))),
                    settings = VpnSettings(customAllowedDomains = listOf("ok.example.net")),
                    isBlocking = true, counting = com.opsdeck.app.vpn.BlockedSiteLog.Counting.ON, onAllow = { allowed.add(it) }
                )
            }
        }
        composeRule.onNodeWithText("1,234").assertExists()
        composeRule.onNodeWithText("cdn.example.net ×3").assertExists()
        composeRule.onNodeWithText("Allowed").assertIsNotEnabled()
        composeRule.onNodeWithText("Allow").performClick()
        assertEquals(listOf("cdn.example.net"), allowed)
    }

    @Test
    fun aCountWithoutSitesSaysWhyAndYesterdaysSitesAreGone() {
        val today = BlockedSiteLog.localDay(System.currentTimeMillis())
        var blocked by androidx.compose.runtime.mutableStateOf(BlockedSites(today, 120))
        composeRule.setContent {
            OpsDeckTheme(themeMode = ThemeMode.DARK) { BlockedSitesContent(blocked, VpnSettings(), isBlocking = true, counting = com.opsdeck.app.vpn.BlockedSiteLog.Counting.ON, onAllow = {}) }
        }
        composeRule.onNodeWithText("Nothing yet").assertDoesNotExist()
        composeRule.onNodeWithText("Sites blocked from now on are listed here.").assertExists()
        blocked = BlockedSites(today - 1, 9, listOf(BlockedSite("old.example.net", 1L, 9)))
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Nothing yet").assertExists()
        composeRule.onNodeWithText("old.example.net ×9").assertDoesNotExist()
    }

    @Test
    fun lanSharingWarnsBeforeItOpens() {
        val saved = mutableListOf<VpnSettings>()
        composeRule.setContent {
            OpsDeckTheme(themeMode = ThemeMode.DARK) {
                androidx.compose.foundation.lazy.LazyColumn {
                    item { VpnEverydaySettingsCard(settings = VpnSettings(), onPersistSettings = { s, _ -> saved.add(s) }) }
                }
            }
        }
        composeRule.onNodeWithText("Share VPN over hotspot").performScrollTo().performClick()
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
        VpnAutoCheckInterval.entries.forEach { assertEquals(it.shortLabel, text(it.shortRes)) }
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
