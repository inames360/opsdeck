package com.opsdeck.app.ui

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.WorkManagerTestInitHelper
import com.opsdeck.app.config.AppCatalog
import com.opsdeck.app.ops.AlertKind
import com.opsdeck.app.ops.AlertSeverity
import com.opsdeck.app.model.AppContainer
import com.opsdeck.app.model.FleetAlert
import com.opsdeck.app.model.IncidentTriageEngine
import com.opsdeck.app.ops.QuickFix
import com.opsdeck.app.ui.components.HealthAlertsSheet
import com.opsdeck.app.ui.components.alertSummary
import com.opsdeck.app.ui.config.ConfigViewModel
import com.opsdeck.app.ui.screens.CONFIG_SECTION_ALL
import com.opsdeck.app.ui.screens.CONFIG_SECTION_BACKUP
import com.opsdeck.app.ui.screens.ConfigScreen
import com.opsdeck.app.ui.theme.OpsDeckTheme
import com.opsdeck.app.work.FleetSyncWorker
import com.opsdeck.app.work.FleetWorkScheduler
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w400dp-h2400dp")
class Rc27SettingsAndAlertsTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val context get() = composeRule.activity.applicationContext

    @Before
    fun setUp() {
        AppCatalog.resetForTests()
        // Shared by all tests of the process: another class may have left settings behind
        AppContainer.resetForTests()
        WorkManagerTestInitHelper.initializeTestWorkManager(context)
    }

    /** Built here: the default factory keeps the Application, and so the settings, of the first test of the process. */
    private val configViewModel by lazy { ConfigViewModel(composeRule.activity.application) }

    private fun showSettings(section: String? = null) = composeRule.setContent {
        OpsDeckTheme {
            ConfigScreen(isLockEnabled = true, initialSection = section ?: CONFIG_SECTION_ALL, configViewModel = configViewModel)
        }
    }

    private fun row(title: String) = composeRule.onNode(hasText(title) and hasClickAction())

    private fun pressBack() {
        composeRule.runOnUiThread { composeRule.activity.onBackPressedDispatcher.onBackPressed() }
        composeRule.waitForIdle()
    }

    @Test
    fun theListSaysWhatIsSetAndEveryRowOpensItsPage() {
        showSettings()
        composeRule.onNodeWithText("Not set. Nodes cannot be checked without it.").assertExists()
        val pages = mapOf(
            "In the background" to "Check nodes in the background",
            "App lock" to "Lock the app",
            "SSH sign-in" to "Only connect to known hosts",
            "Connection" to "Tailscale first, then public IP",
            "Cloudflare DNS" to "API token",
            "Oracle and Google Cloud" to "With a cloud key",
            "Export and import" to "Save to a file",
            "App log" to "Tap one with a trace for details."
        )
        pages.forEach { (title, content) ->
            row(title).performClick()
            composeRule.onNodeWithText("Appearance").assertDoesNotExist()
            assertTrue("$title must show \"$content\"", composeRule.onAllNodesWithText(content, substring = true).fetchSemanticsNodes().isNotEmpty())
            pressBack()
            composeRule.onNodeWithText("Appearance").assertExists()
        }
    }

    @Test
    fun importOpensItsPageDirectlyAndBackShowsTheList() {
        showSettings(CONFIG_SECTION_BACKUP)
        row("Import from a file").assertExists()
        pressBack()
        composeRule.onNodeWithText("Appearance").assertExists()
    }

    @Test
    fun backgroundOptionsAppearOnlyWhenTheCheckIsOn() {
        showSettings()
        row("In the background").performClick()
        composeRule.onNodeWithText("How often").assertDoesNotExist()
        row("Check nodes in the background").performClick()
        composeRule.onNodeWithText("How often").assertExists()
        assertTrue(AppContainer.get(context).securityPreferences.periodicSyncEnabled)
        row("1 h").performClick()
        assertEquals(60, AppContainer.get(context).securityPreferences.periodicSyncIntervalMinutes)
        pressBack()
        composeRule.onNodeWithText("Every 60 min. About every 6 hours while the screen is off").assertExists()
    }

    @Test
    fun stoppingOneCheckKeepsTheBackgroundChecksOn() {
        FleetWorkScheduler.schedulePeriodicFleetSync(context, 30L)
        FleetWorkScheduler.stopRunningFleetSync(context)
        assertTrue(AppContainer.get(context).securityPreferences.periodicSyncEnabled)
        val states = WorkManager.getInstance(context).getWorkInfosForUniqueWork(FleetSyncWorker.UNIQUE_PERIODIC_WORK_NAME).get().map { it.state }
        assertTrue("$states", states.any { it == WorkInfo.State.ENQUEUED })
    }

    @Test
    fun anAlertIsInPlainWordsWithOneMainAction() {
        val opened = mutableListOf<QuickFix>()
        val snoozed = mutableListOf<String>()
        composeRule.setContent {
            OpsDeckTheme {
                HealthAlertsSheet(
                    healthScore = 60,
                    alerts = listOf(FleetAlert(AlertKind.DISK, "alpha", "Disk is 95% full.", AlertSeverity.CRITICAL)),
                    onDismiss = {},
                    onDismissAlert = { snoozed += it },
                    onMuteAlert = {},
                    onClearAllAlerts = {},
                    onExecuteQuickFix = { _, fix -> opened += fix; "done" }
                )
            }
        }
        composeRule.onNodeWithText("1 critical").assertExists()
        composeRule.onNodeWithText("Disk almost full").assertExists()
        composeRule.onNodeWithText("Disk is 95% full.").assertExists()
        row("Show disk usage").assertExists()
        composeRule.onNodeWithText("Open node").assertDoesNotExist()
        composeRule.onNodeWithContentDescription("More for Disk almost full on alpha").performClick()
        composeRule.onNodeWithText("Mute for good").assertExists()
        composeRule.onNodeWithText("Open node").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(QuickFix.OPEN_NODE), opened)
        row("Snooze 4 h").performClick()
        assertEquals(1, snoozed.size)
    }

    @Test
    fun alertTextsHaveNoFiller() {
        assertEquals("All nodes are fine", alertSummary(0, 0, 0))
        assertEquals("2 critical · 1 warning", alertSummary(2, 1, 0))
        val ranked = IncidentTriageEngine.rank(
            alerts = listOf(FleetAlert(AlertKind.CPU_USAGE, "alpha", "CPU is at 91%.", AlertSeverity.WARNING)),
            history = emptyMap(), certs = emptyList(), snoozedUntil = emptyMap(), nowMs = 1_000_000L
        )
        assertEquals("CPU is at 91%.", ranked.first().why)
        assertFalse(ranked.any { "baseline" in it.why })
    }
}
