package com.opsdeck.app.ui

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.work.testing.WorkManagerTestInitHelper
import com.opsdeck.app.config.AppCatalog
import com.opsdeck.app.model.AiGatewayStatus
import com.opsdeck.app.model.AppContainer
import com.opsdeck.app.model.FleetHealthMonitor
import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.model.HealthStatus
import com.opsdeck.app.model.TriageIncident
import com.opsdeck.app.ops.AlertKind
import com.opsdeck.app.ops.AlertSeverity
import com.opsdeck.app.ui.components.StatusLevel
import com.opsdeck.app.ui.components.containerState
import com.opsdeck.app.ui.components.dnsSummary
import com.opsdeck.app.ui.components.healthLevel
import com.opsdeck.app.ui.components.isUnprobed
import com.opsdeck.app.ui.components.hiddenAlertsText
import com.opsdeck.app.ui.components.plainProblem
import com.opsdeck.app.ui.components.problemLabels
import com.opsdeck.app.ui.config.ConfigViewModel
import com.opsdeck.app.ui.screens.ConfigScreen
import com.opsdeck.app.ui.screens.hiddenProblemCount
import com.opsdeck.app.ui.screens.homeHeadline
import com.opsdeck.app.ui.screens.homeProblems
import com.opsdeck.app.ui.theme.OpsDeckTheme
import com.opsdeck.app.work.FleetWorkScheduler
import com.opsdeck.app.work.FleetWorkUiState
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What the audit of rc.24 to rc.27 found outside the VPN tab. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w400dp-h2400dp")
class Rc29AuditFixesTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val context: Context get() = composeRule.activity.applicationContext
    private val nodes by lazy { SampleFleetData.nodes() }
    private val bad = setOf(StatusLevel.WARNING, StatusLevel.CRITICAL)

    @Before
    fun setUp() {
        AppCatalog.resetForTests()
        // Shared by all tests of the process: another class may have left settings behind
        AppContainer.resetForTests()
        WorkManagerTestInitHelper.initializeTestWorkManager(context)
    }

    private fun incident(node: String, kind: AlertKind, severity: AlertSeverity, eta: String? = null, forecast: Boolean = false) =
        TriageIncident(kind.incidentId(node), node, "DE", kind, severity, 50, "because", eta, 0L, emptyList(), forecast)

    private fun node(name: String): FleetNode = nodes.first { it.hostname == name }

    // ---- Home and Nodes

    @Test
    fun everyNodeWithAProblemHasTheColourOfOne() {
        val variants = nodes + node("alpha").let { alpha ->
            listOf(
                alpha.copy(resources = alpha.resources.copy(rebootRequired = true)),
                alpha.copy(resources = alpha.resources.copy(failedSshLogins = 500)),
                alpha.copy(cloudflareDns = alpha.cloudflareDns.copy(record = "a.example.com", status = "mismatch"))
            )
        }
        variants.filter { !it.isUnprobed }.forEach { node ->
            val worst = FleetHealthMonitor.generateAlerts(listOf(node)).map { it.severity.name }
            if ("WARNING" in worst || "CRITICAL" in worst) {
                assertTrue("${node.hostname} ${node.problemLabels()}", node.healthLevel() in bad)
            }
            if (node.healthLevel() in bad) assertTrue("${node.hostname} is coloured without a reason", node.problemLabels().isNotEmpty())
        }
    }

    @Test
    fun anOfflineNodeShowsOnlyThat() {
        val gone = node("delta").copy(status = "offline")
        assertEquals(listOf("Offline"), gone.problemLabels())
        val home = homeProblems(listOf(incident("delta", AlertKind.OFFLINE, AlertSeverity.CRITICAL), incident("delta", AlertKind.DISK, AlertSeverity.WARNING)), emptyList(), listOf(gone))
        assertEquals(listOf("Offline"), home.single().labels)
    }

    @Test
    fun aForecastIsNotShownAsAFactOfNow() {
        assertEquals("Disk full in ~50h", incident("db", AlertKind.DISK, AlertSeverity.WARNING, "~50h", forecast = true).plainProblem())
        assertEquals("Memory full in ~3 days", incident("db", AlertKind.MEMORY, AlertSeverity.WARNING, "~3 days", forecast = true).plainProblem())
        assertEquals("Disk almost full", incident("db", AlertKind.DISK, AlertSeverity.WARNING, "~50h").plainProblem())
    }

    @Test
    fun aNodeIsListedOnceWithItsOwnName() {
        val mixed = node("alpha").copy(hostname = "Web-One")
        val problems = homeProblems(
            listOf(incident("Web-One", AlertKind.FAILED_SERVICES, AlertSeverity.WARNING), incident("web-one", AlertKind.DISK, AlertSeverity.WARNING, "~5h", true)),
            emptyList(), listOf(mixed)
        )
        assertEquals("Web-One", problems.single().name)
        assertEquals(2, problems.single().labels.size)
    }

    @Test
    fun homeDoesNotClaimAllIsFineWhenAlertsAreSnoozed() {
        val offline = listOf(node("bravo"))
        val shown = homeProblems(emptyList(), emptyList(), offline)
        val hidden = hiddenProblemCount(offline, shown)
        assertEquals(1, hidden + shown.size)
        assertFalse(homeHeadline(1, true, shown, hidden) == "Everything is fine")
        assertEquals("No new alerts", homeHeadline(1, true, emptyList(), 1))
        assertEquals("2 snoozed · 1 muted", hiddenAlertsText(2, 1))
        assertEquals("Nothing needs your attention.", hiddenAlertsText(0, 0))
    }

    @Test
    fun dnsTellsWrongFromUnchecked() {
        val alpha = node("alpha")
        val noRecord = alpha.copy(cloudflareDns = alpha.cloudflareDns.copy(record = "", status = "missing"))
        assertTrue(FleetHealthMonitor.generateAlerts(listOf(noRecord)).none { it.id.startsWith("dns_") })
        assertEquals("1 of 5 records does not match" to StatusLevel.WARNING, dnsSummary(5, 3, 1))
        assertEquals("3 right · 2 not checked" to StatusLevel.UNKNOWN, dnsSummary(5, 3, 0))
        assertEquals("All 5 records are right" to StatusLevel.OK, dnsSummary(5, 5, 0))
    }

    // ---- Services

    @Test
    fun aiCountsOnlyWhatIsSetUp() {
        val one = AiGatewayStatus(liteLlmStatus = HealthStatus.HEALTHY, liteLlmHost = "192.0.2.4:4000", ollamaHost = "")
        assertEquals(listOf("LiteLLM" to HealthStatus.HEALTHY), one.endpoints)
        assertEquals(HealthStatus.HEALTHY, one.overallStatus)
        assertEquals("a gateway that was never asked has no time", 0L, AiGatewayStatus().lastCheckTimestamp)
    }

    @Test
    fun aContainerThatFinishedIsNoProblemAndAKilledOneIs() {
        assertFalse(containerState("Exited (0) 2 hours ago").isProblem)
        assertFalse(containerState("Exited (143) 2 hours ago").isProblem)
        assertTrue(containerState("Exited (137) 2 hours ago").isProblem)
        assertTrue(containerState("Exited (1) 2 hours ago").isProblem)
    }

    // ---- Settings

    /** Built here: the default factory keeps the Application, and so the settings, of the first test of the process. */
    private val configViewModel by lazy { ConfigViewModel(composeRule.activity.application) }

    private fun showSettings(work: FleetWorkUiState? = null) = composeRule.setContent {
        OpsDeckTheme { ConfigScreen(isLockEnabled = true, sharedWorkUiState = work, configViewModel = configViewModel) }
    }

    private fun row(title: String) = composeRule.onNode(hasText(title) and hasClickAction())

    @Test
    fun aCheckThatWaitsIsShownAndCanBeStopped() {
        showSettings(FleetWorkUiState(isWaiting = true))
        row("In the background").performClick()
        composeRule.onNodeWithText("Waiting for a network connection").assertExists()
        row("Stop this check").assertExists()
        // Notifications also come from a check started by hand
        row("Notify me").assertExists()
        composeRule.onNodeWithText("How often").assertDoesNotExist()
    }

    @Test
    fun aQueuedCheckIsReportedAsWaiting() {
        FleetWorkScheduler.triggerImmediateFleetSync(context, verifyDns = true)
        val state = runBlocking { FleetWorkScheduler.observeFleetWorkStatus(context).first() }
        assertTrue(state.toString(), state.isWaiting)
        assertFalse(state.isRunning)
    }

    @Test
    fun cloudflareWithoutAZoneSaysSo() {
        val prefs = AppContainer.get(context).securityPreferences
        prefs.cloudflareApiToken = "example-token"
        prefs.cloudflareZoneId = ""
        showSettings()
        composeRule.onNodeWithText("Zone ID is missing").assertExists()
    }

    @Test
    fun backAsksBeforeItDropsWhatWasTyped() {
        fun back() {
            composeRule.waitForIdle()
            composeRule.runOnUiThread { composeRule.activity.onBackPressedDispatcher.onBackPressed() }
            composeRule.waitForIdle()
        }
        showSettings()
        listOf("Cloudflare DNS" to "Zone ID", "Tailscale" to "Client ID", "SSH sign-in" to "Password (if you use no key)").forEach { (page, field) ->
            row(page).performClick()
            composeRule.onNode(hasText(field) and hasSetTextAction()).performTextInput("typed")
            back()
            assertEquals(page, 1, composeRule.onAllNodesWithText("Discard changes?").fetchSemanticsNodes().size)
            composeRule.onNodeWithText("Cancel").performClick()
            composeRule.onNodeWithText("Appearance").assertDoesNotExist()
            back()
            composeRule.onNodeWithText("Discard").performClick()
            composeRule.onNodeWithText("Appearance").assertExists()
            // The dropped text is gone, so an untouched page closes at once
            row(page).performClick()
            back()
            composeRule.onNodeWithText("Appearance").assertExists()
        }
        assertEquals("", AppContainer.get(context).securityPreferences.sshPassword)
    }
}
