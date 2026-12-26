package com.opsdeck.app.ui

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import com.opsdeck.app.model.AlertSeverity
import com.opsdeck.app.model.FleetAlert
import com.opsdeck.app.ui.components.HealthAlertsSheet
import com.opsdeck.app.ui.components.autoRotateConfirmMessage
import com.opsdeck.app.ui.screens.CONFIG_SECTION_BACKUP
import com.opsdeck.app.ui.screens.ConfigScreen
import com.opsdeck.app.ui.terminal.arrowsGoToShell
import com.opsdeck.app.ui.terminal.terminalArrowSequence
import com.opsdeck.app.ui.theme.OpsDeckTheme
import com.opsdeck.app.ui.theme.ThemeMode
import com.opsdeck.app.ui.vpn.VpnHeroPowerCard
import com.opsdeck.app.vpn.VpnProfile
import com.opsdeck.app.vpn.VpnSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w400dp-h860dp-xhdpi")
class Rc13UxFixesTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private fun uiSource(path: String): String {
        val cwd = File(System.getProperty("user.dir") ?: ".")
        val root = if (File(cwd, "app/build.gradle.kts").exists()) cwd else cwd.parentFile ?: cwd
        return File(root, "app/src/main/java/com/opsdeck/app/ui/$path").readText()
    }

    private val profile = VpnProfile(id = "p1", name = "Primary Server", vlessUri = "")

    private fun showHero(adBlockOnly: Boolean, onSelect: (Boolean) -> Unit = {}) {
        composeRule.setContent {
            OpsDeckTheme(themeMode = ThemeMode.DARK) {
                VpnHeroPowerCard(
                    settings = VpnSettings(profiles = listOf(profile), activeProfileId = "p1", adBlockOnlyMode = adBlockOnly),
                    onToggleConnect = {},
                    onSelectAdBlockOnly = onSelect
                )
            }
        }
    }

    @Test
    fun savedBlockAdOnlyModeIsShownOnTheVpnCardInsteadOfAServerName() {
        var picked: Boolean? = null
        showHero(adBlockOnly = true) { picked = it }
        composeRule.onNodeWithText("Tap to block ads without a VPN").assertExists()
        composeRule.onNodeWithContentDescription("Start ad blocking without VPN").assertExists()
        assertTrue(composeRule.onAllNodesWithText("Primary Server", substring = true).fetchSemanticsNodes().isEmpty())
        composeRule.onNodeWithText("Ads only").assertIsSelected()
        composeRule.onNodeWithText("VPN").performClick()
        assertEquals(false, picked)
    }

    @Test
    fun vpnModeShowsTheServerThatWillConnect() {
        showHero(adBlockOnly = false)
        composeRule.onNodeWithText("Tap to connect to Primary Server").assertExists()
        composeRule.onNodeWithContentDescription("Connect VPN").assertExists()
        composeRule.onNodeWithText("VPN").assertIsSelected()
    }

    @Test
    fun syncUfwFromAlertsAsksBeforeReloadingTheFirewall() {
        val ran = mutableListOf<String>()
        composeRule.setContent {
            OpsDeckTheme(themeMode = ThemeMode.DARK) {
                HealthAlertsSheet(
                    healthScore = 60,
                    alerts = listOf(
                        FleetAlert("a1", "alpha", "SSH Brute Force", "Many failed logins", AlertSeverity.WARNING, quickFixAction = "Sync UFW")
                    ),
                    onDismiss = {},
                    onDismissAlert = {},
                    onClearAllAlerts = {},
                    onExecuteQuickFix = { ran.add(it.quickFixAction); "done" }
                )
            }
        }
        composeRule.onNode(hasText("Sync UFW") and hasClickAction()).performClick()
        composeRule.onNodeWithText("Reload firewall on alpha?").assertExists()
        assertTrue("nothing may run before the user confirms", ran.isEmpty())
        composeRule.onNodeWithText("Reload").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf("Sync UFW"), ran)
    }

    @Test
    fun cloudIpRotationAsksFirstAndSaysWhatChanges() {
        val dialog = uiSource("components/MigrateIpDialog.kt")
        assertTrue(dialog.contains("onClick = { confirmAutoRotate = true }"))
        assertEquals("only the confirm button may start a rotation", 1, Regex("""\{ startAutoRotateAndMigrate\(\) }""").findAll(dialog).count())
        assertTrue(dialog.indexOf("checked = verifyRemoteConnectivity") < dialog.indexOf("confirmAutoRotate = true"))

        val full = autoRotateConfirmMessage("203.0.113.5", "Oracle Cloud (test)", "a.example.net", syncVpnProfiles = true)
        assertTrue(full.contains("releases 203.0.113.5"))
        assertTrue(full.contains("DNS: a.example.net is updated."))
        assertTrue(full.contains("linked profiles are updated"))
        val none = autoRotateConfirmMessage("203.0.113.5", "Google Cloud", "", syncVpnProfiles = false)
        assertTrue(none.contains("DNS: not updated."))
        assertTrue(none.contains("VPN profiles: not updated."))
    }

    @Test
    fun importConfigOpensTheBackupSectionOfSettings() {
        androidx.work.testing.WorkManagerTestInitHelper.initializeTestWorkManager(composeRule.activity.applicationContext)
        composeRule.setContent {
            OpsDeckTheme(themeMode = ThemeMode.DARK) { ConfigScreen(initialSection = CONFIG_SECTION_BACKUP) }
        }
        composeRule.onNode(hasText("Backup") and hasClickAction()).performScrollTo().assertIsSelected()
        assertTrue(composeRule.onAllNodesWithText("Import", substring = true).fetchSemanticsNodes().isNotEmpty())
        val main = uiSource("MainScreen.kt")
        assertTrue(Regex("""onOpenConfigImport = \{\s+settingsSection = CONFIG_SECTION_BACKUP\s+showSettings = true""").containsMatchIn(main))
        assertFalse(uiSource("MainScreenTabContent.kt").contains("onOpenConfigImport = { onSelectTab"))
    }

    @Test
    fun arrowKeysReachTheServerInBothCursorModes() {
        assertEquals(listOf("\u001B[A", "\u001B[B", "\u001B[C", "\u001B[D"), listOf("↑", "↓", "→", "←").map { terminalArrowSequence(it, false) })
        assertEquals(listOf("\u001BOA", "\u001BOB", "\u001BOC", "\u001BOD"), listOf("↑", "↓", "→", "←").map { terminalArrowSequence(it, true) })
        assertNull(terminalArrowSequence("TAB", false))
        assertTrue(arrowsGoToShell(isConnected = true, commandInput = ""))
        assertFalse("↑/↓ keep browsing app history while a command is typed", arrowsGoToShell(isConnected = true, commandInput = "ls"))
        assertFalse(arrowsGoToShell(isConnected = false, commandInput = ""))
    }

    @Test
    fun sidewaysArrowsAreDimmedWhenTheyWouldDoNothing() {
        var typed by mutableStateOf("")
        composeRule.setContent {
            OpsDeckTheme(themeMode = ThemeMode.DARK) {
                com.opsdeck.app.ui.terminal.TerminalAccessoryAndCommandBar(
                    isImeVisible = true, isConnected = true, commandInput = typed,
                    onCommandInputChange = {}, onSpecialKey = {}, onExecuteCommand = {}
                )
            }
        }
        composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("←"))
        composeRule.onNodeWithText("←").assertIsEnabled()
        typed = "ls"
        composeRule.waitForIdle()
        composeRule.onNodeWithText("←").assertIsNotEnabled()
    }
}
