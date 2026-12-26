package com.opsdeck.app.ui

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import com.opsdeck.app.model.AppContainer
import com.opsdeck.app.ui.screens.VpnScreen
import com.opsdeck.app.ui.theme.OpsDeckTheme
import com.opsdeck.app.ui.theme.ThemeMode
import com.opsdeck.app.ui.vpn.appGroupTitleRes
import com.opsdeck.app.ui.vpn.appTagRes
import com.opsdeck.app.vpn.AdBlockListManager
import com.opsdeck.app.vpn.CustomPerAppPreset
import com.opsdeck.app.vpn.OpsDeckVpnService
import com.opsdeck.app.vpn.PerAppPresets
import com.opsdeck.app.vpn.PerAppProxyMode
import com.opsdeck.app.vpn.VpnProfile
import com.opsdeck.app.vpn.VpnSettings
import com.opsdeck.app.vpn.appGroups
import com.opsdeck.app.vpn.withAppGroup
import com.opsdeck.app.vpn.withAppsSavedAs
import com.opsdeck.app.vpn.withSavedAppList
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The Apps page and the three pages about ad blocking of 1.0.0-rc.24. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w400dp-h1400dp-xhdpi")
class Rc24VpnAppsAndAdsPagesTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val self = "com.opsdeck.app"
    private val claude = "com.anthropic.claude"
    private val chatGpt = "com.openai.chatgpt"
    private val weChat = "com.tencent.mm"
    private val notes = "com.example.notes"
    private val installed = setOf(claude, chatGpt, weChat, notes)
    private val prefs get() = AppContainer.get(composeRule.activity.applicationContext).securityPreferences
    private val base = VpnSettings(
        profiles = listOf(VpnProfile(id = "p0", name = "Tokyo", vlessUri = "vless://11111111-2222-3333-4444-555555555555@node-0.example.net:443?security=tls&type=ws")),
        activeProfileId = "p0"
    )
    private val only = base.copy(perAppMode = PerAppProxyMode.ONLY_SELECTED)

    @Before
    fun setUp() {
        val context = composeRule.activity.applicationContext
        androidx.work.testing.WorkManagerTestInitHelper.initializeTestWorkManager(context)
        OpsDeckVpnService.resetStateForTests()
        installApps(context, claude to "Claude", chatGpt to "ChatGPT", weChat to "WeChat", notes to "Field notes")
    }

    @After
    fun tearDown() = OpsDeckVpnService.resetStateForTests()

    private fun show(settings: VpnSettings, vararg pages: String) {
        prefs.saveVpnSettings(settings)
        composeRule.setContent { OpsDeckTheme(themeMode = ThemeMode.DARK) { VpnScreen(nodes = emptyList()) } }
        pages.forEach(::tap)
    }

    private fun tap(label: String) = tap(hasText(label) and hasClickAction())
    private fun tap(matcher: SemanticsMatcher) {
        composeRule.onAllNodes(hasScrollToNodeAction()).onFirst().performScrollToNode(matcher)
        composeRule.onNode(matcher).performClick()
        composeRule.waitForIdle()
    }

    private fun waitForText(text: String) = composeRule.waitUntil(5_000) { composeRule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    private fun waitForSaved(check: (VpnSettings) -> Boolean) = composeRule.waitUntil(5_000) { check(prefs.loadVpnSettings()) }

    @Test
    fun aGroupAddsAndRemovesOnlyItsOwnApps() {
        val start = only.copy(selectedAppPackages = listOf(notes, claude))
        val on = start.withAppGroup(PerAppPresets.AI_APPS, installed, self, on = true)
        assertEquals(setOf(notes, claude, chatGpt), on.selectedAppPackages.toSet())
        assertEquals(listOf(notes), on.withAppGroup(PerAppPresets.AI_APPS, installed, self, on = false).selectedAppPackages)
        val direct = base.copy(perAppMode = PerAppProxyMode.BYPASS_SELECTED).withAppGroup(PerAppPresets.BROWSERS, setOf("com.android.chrome"), self, on = true)
        assertEquals("a group never changes the mode", PerAppProxyMode.BYPASS_SELECTED, direct.perAppMode)
    }

    @Test
    fun everyGroupAndTagHasATranslatedName() {
        PerAppPresets.ALL_BUILT_IN.forEach { assertNotNull(it.id, appGroupTitleRes(it.id)) }
        PerAppPresets.ALL_BUILT_IN.flatMap { it.exactPackages }.mapNotNull(PerAppPresets::categoryTagFor).toSet().forEach { assertNotNull(it, appTagRes(it)) }
        assertTrue(PerAppProxyMode.ALL_APPS.appGroups().isEmpty())
        val offered = PerAppProxyMode.entries.flatMap { it.appGroups() }.toSet()
        assertEquals("every group is offered somewhere", PerAppPresets.ALL_BUILT_IN.toSet(), offered)
    }

    @Test
    fun savedListsNeverMixTheTwoModes() {
        val list = CustomPerAppPreset("c", "Direct", PerAppProxyMode.BYPASS_SELECTED, listOf(weChat, "com.example.gone"))
        val fromOther = checkNotNull(only.copy(selectedAppPackages = listOf(claude)).withSavedAppList(list, installed, self, replace = false))
        assertEquals(PerAppProxyMode.BYPASS_SELECTED, fromOther.perAppMode)
        assertEquals(listOf(weChat), fromOther.selectedAppPackages)
        val sameMode = base.copy(perAppMode = PerAppProxyMode.BYPASS_SELECTED, selectedAppPackages = listOf(notes))
        assertEquals(listOf(notes, weChat), sameMode.withSavedAppList(list, installed, self, replace = false)?.selectedAppPackages)
        assertEquals(listOf(weChat), sameMode.withSavedAppList(list, installed, self, replace = true)?.selectedAppPackages)
        assertNull(sameMode.withSavedAppList(list.copy(packages = listOf("com.example.gone")), installed, self, replace = true))
    }

    @Test
    fun savingAListKeepsTheModeAndLeavesOutThisApp() {
        val saved = only.copy(selectedAppPackages = listOf(claude, self, claude)).withAppsSavedAs(" Work ", self).customPerAppPresets.single()
        assertEquals("Work", saved.name)
        assertEquals(PerAppProxyMode.ONLY_SELECTED, saved.mode)
        assertEquals(listOf(claude), saved.packages)
        assertSame(only, only.withAppsSavedAs("Empty", self))
    }

    @Test
    fun appsPageChoosesModeGroupAndSingleApps() {
        show(base, "Apps")
        assertTrue("no list while all apps are used", composeRule.onAllNodesWithText("Search apps").fetchSemanticsNodes().isEmpty())
        tap("Only chosen apps")
        composeRule.onNodeWithText("Choose at least one app, or the VPN cannot start.").assertIsDisplayed()
        waitForText("AI · 2")
        tap("AI · 2")
        waitForSaved { it.selectedAppPackages.toSet() == setOf(claude, chatGpt) && it.perAppMode == PerAppProxyMode.ONLY_SELECTED }
        composeRule.onNodeWithText("2 chosen").assertIsDisplayed()
        composeRule.onNode(hasText("Claude") and isToggleable()).assertIsOn().performClick()
        waitForSaved { it.selectedAppPackages == listOf(chatGpt) }
        composeRule.onNodeWithText("AI · 1/2").assertIsDisplayed()
    }

    @Test
    fun groupsWithoutInstalledAppsLeaveWhenTheAppListArrives() {
        // Crashed when a group in the middle went away
        installApps(composeRule.activity.applicationContext, "com.google.android.gm" to "Gmail", "org.telegram.messenger" to "Telegram", "com.android.chrome" to "Chrome", "com.spotify.music" to "Spotify")
        show(only.copy(selectedAppPackages = listOf(claude, "com.android.chrome")), "Apps")
        waitForText("AI · 1/2")
        composeRule.onNodeWithText("Media · 1").assertIsDisplayed()
        assertTrue(composeRule.onAllNodes(hasText("Work and cloud", substring = true)).fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun aTappedAppStaysWhereItIs() {
        show(only, "Apps")
        waitForText("WeChat")
        val row = composeRule.onNode(hasText("WeChat") and isToggleable())
        val before = row.getBoundsInRoot().top - composeRule.onNode(hasText("ChatGPT") and isToggleable()).getBoundsInRoot().top
        row.performClick()
        waitForSaved { it.selectedAppPackages == listOf(weChat) }
        composeRule.waitForIdle()
        row.assertIsOn()
        assertEquals(before, row.getBoundsInRoot().top - composeRule.onNode(hasText("ChatGPT") and isToggleable()).getBoundsInRoot().top)
    }

    @Test
    fun aSavedListIsUsedAndRemoved() {
        val work = CustomPerAppPreset("c", "Work", PerAppProxyMode.ONLY_SELECTED, listOf(claude))
        show(only.copy(selectedAppPackages = listOf(notes), customPerAppPresets = listOf(work)), "Apps")
        waitForText("Claude")
        tap("Clear")
        composeRule.onNodeWithText("Clear chosen apps?").assertIsDisplayed()
        composeRule.onAllNodesWithText("Clear").fetchSemanticsNodes().let { assertEquals(2, it.size) }
        composeRule.onAllNodesWithText("Clear")[1].performClick()
        waitForSaved { it.selectedAppPackages.isEmpty() }
        tap("Work")
        waitForSaved { it.selectedAppPackages == listOf(claude) }
        composeRule.onNodeWithContentDescription("More actions for Work").performClick()
        composeRule.onNodeWithText("Remove").performClick()
        composeRule.onNodeWithText("Remove Work?").assertIsDisplayed()
        composeRule.onNodeWithText("Remove").performClick()
        waitForSaved { it.customPerAppPresets.isEmpty() && it.selectedAppPackages == listOf(claude) }
    }

    @Test
    fun blockAdsIsSwitchedInTheTitleBarAndEachSettingIsSaved() {
        show(base.copy(adBlockEnabled = false), "Block ads")
        composeRule.onNodeWithText("Ads are not blocked").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Block ads").assertIsOff().performClick()
        waitForSaved { it.adBlockEnabled }
        val before = prefs.loadVpnSettings()
        listOf(
            "International ads", "Ads in Chinese apps", "Large ad database", "Ad-blocking DNS",
            "Stop apps from going around it", "Keep notifications in Chinese apps", "Ads only in all apps"
        ).forEach(::tap)
        waitForSaved { it.effectiveAdBlockOnlyAllApps != before.effectiveAdBlockOnlyAllApps }
        val after = prefs.loadVpnSettings()
        listOf(AdBlockListManager.LIST_GLOBAL_AD_FREE, AdBlockListManager.LIST_CN_AD_FREE).forEach {
            assertEquals(it, it !in before.enabledAdBlockListIds, it in after.enabledAdBlockListIds)
        }
        assertEquals(!before.effectiveGeositeAdsEnabled, after.effectiveGeositeAdsEnabled)
        assertEquals(!before.useAdBlockDns, after.useAdBlockDns)
        assertEquals(!before.strictAdBlockDnsGuard, after.strictAdBlockDnsGuard)
        assertEquals(!before.keepPushServices, after.keepPushServices)
    }

    @Test
    fun adsOnlyHasNoSwitchThatDoesNothing() {
        show(base.copy(adBlockOnlyMode = true, adBlockEnabled = false), "Block ads")
        assertTrue(composeRule.onAllNodes(androidx.compose.ui.test.hasContentDescription("Block ads")).fetchSemanticsNodes().isEmpty())
        composeRule.onNodeWithText("What to block").assertIsDisplayed()
    }

    @Test
    fun filterListsAreChosenAndAddedOnTheirPage() {
        show(base, "Block ads", "Filter lists")
        val isOn = AdBlockListManager.LIST_EASYPRIVACY in prefs.loadVpnSettings().enabledAdBlockListIds
        tap("EasyPrivacy")
        waitForSaved { (AdBlockListManager.LIST_EASYPRIVACY in it.enabledAdBlockListIds) == !isOn }
        composeRule.onNode(hasSetTextAction()).performTextInput("https://lists.example.net/ads.txt")
        tap("Add")
        waitForSaved { it.customAdBlockListUrls == listOf("https://lists.example.net/ads.txt") }
        composeRule.onNodeWithContentDescription("Remove list").performClick()
        waitForSaved { it.customAdBlockListUrls.isEmpty() }
        tap("Use new lists automatically")
        waitForSaved { it.adBlockAutoApplyRefresh != base.adBlockAutoApplyRefresh }
        composeRule.onNodeWithContentDescription("Back").performClick()
        composeRule.onNodeWithText("What to block").assertIsDisplayed()
    }

    @Test
    fun ownSitesAreInOnlyOneOfTheTwoLists() {
        show(base.copy(customBlockedDomains = listOf("shop.example.com")), "Block ads", "Site or app not working?")
        composeRule.onAllNodes(hasSetTextAction())[1].performTextInput("shop.example.com")
        tap("Always allow")
        waitForSaved { it.customAllowedDomains == listOf("shop.example.com") && it.customBlockedDomains.isEmpty() }
        composeRule.onNodeWithText("Always allowed").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Remove shop.example.com").performClick()
        waitForSaved { it.customAllowedDomains.isEmpty() }
    }

    @Test
    fun aLimitedChoiceOfAppsIsExplainedOnTheAdsPage() {
        show(only.copy(selectedAppPackages = listOf(claude)), "Block ads")
        composeRule.onNodeWithText("With the VPN, ads are blocked in only 1 chosen apps. Ads only covers all apps.").assertIsDisplayed()
        tap("Use all apps")
        waitForSaved { it.perAppMode == PerAppProxyMode.ALL_APPS }
    }
}
