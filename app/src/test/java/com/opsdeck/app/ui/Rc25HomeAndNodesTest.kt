package com.opsdeck.app.ui

import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import com.opsdeck.app.config.AppCatalog
import com.opsdeck.app.model.FleetAlert
import com.opsdeck.app.model.FleetHealthMonitor
import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.model.TriageIncident
import com.opsdeck.app.ui.components.NodeCard
import com.opsdeck.app.ui.components.StatusLevel
import com.opsdeck.app.ui.components.nodeFacts
import com.opsdeck.app.ui.components.problemLabel
import com.opsdeck.app.ui.components.problemLabels
import com.opsdeck.app.ui.screens.DashboardScreen
import com.opsdeck.app.ui.screens.DashboardState
import com.opsdeck.app.ui.screens.FleetScreen
import com.opsdeck.app.ui.screens.homeHeadline
import com.opsdeck.app.ui.screens.homeProblems
import com.opsdeck.app.ui.theme.OpsDeckTheme
import com.opsdeck.app.ui.theme.ThemeMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The redesigned Home and Nodes tabs: problems in plain words, and one place for each action. */
@RunWith(RobolectricTestRunner::class)
class Rc25HomeAndNodesTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val nodes by lazy { SampleFleetData.nodes() }
    private val alerts by lazy { FleetHealthMonitor.generateAlerts(nodes) }
    private val healthy by lazy { nodes.first { it.hostname == "alpha" } }

    /** The sample nodes come from the catalog, which another test class may have replaced. */
    @Before
    fun resetCatalog() = AppCatalog.resetForTests()

    private fun incident(node: String, category: String, severity: String) =
        TriageIncident("$node|$category", node, "DE", category, severity, 50, "because", null, 0L, emptyList())

    private fun state(nodes: List<FleetNode>, alerts: List<FleetAlert>, incidents: List<TriageIncident>? = null) = DashboardState(
        nodes = nodes, alerts = alerts, aiStatus = SampleFleetData.aiStatus(), sslCerts = SampleFleetData.sslCerts(),
        fleetSeries = emptyList(), nodeBeats = emptyMap(), phone = SampleFleetData.phone(), routingMode = "dual",
        isRefreshing = false, lastRefreshMs = System.currentTimeMillis(), incidents = incidents
    )

    @Test
    fun problemsAreGroupedByNodeWorstFirst() {
        val problems = homeProblems(
            listOf(
                incident("web", "Failed Systemd Services", "WARNING"),
                incident("db", "Low Disk Space", "WARNING"),
                incident("db", "Node Disconnected", "CRITICAL"),
                incident("db", "Something new", "INFO")
            ),
            emptyList(), emptyList()
        )
        assertEquals(listOf("db", "web"), problems.map { it.name })
        assertEquals(StatusLevel.CRITICAL, problems.first().level)
        assertEquals(listOf("Disk almost full", "Offline"), problems.first().labels)
    }

    @Test
    fun aRedNodeWithoutAnAlertIsListedToo() {
        // charlie is out of memory, but its only alert is about logins
        val charlie = homeProblems(emptyList(), emptyList(), nodes).single { it.name == "charlie" }
        assertEquals(listOf("Low on memory"), charlie.labels)
        assertEquals(StatusLevel.CRITICAL, charlie.level)
    }

    @Test
    fun theHeadlineSaysWhatMatters() {
        val problems = homeProblems(null, alerts, nodes)
        assertEquals("${problems.size} need attention", homeHeadline(5, true, problems))
        assertEquals("1 needs attention", homeHeadline(5, true, problems.take(1)))
        assertEquals("Everything is fine", homeHeadline(5, true, emptyList()))
        assertEquals("Not checked yet", homeHeadline(5, false, emptyList()))
        assertEquals("No nodes yet", homeHeadline(0, false, emptyList()))
    }

    @Test
    fun everyAlertTitleHasPlainWords() {
        val titles = alerts.map { it.title }.distinct()
        assertTrue(titles.isNotEmpty())
        titles.forEach { assertTrue("$it has no plain label", problemLabel(it) != it) }
        assertEquals("TLS certificate", problemLabel("TLS certificate"))
    }

    @Test
    fun aHealthyNodeHasNoProblemsAndAnOfflineOneNoNumbers() {
        assertEquals(emptyList<String>(), healthy.problemLabels())
        val offline = nodes.first { it.hostname == "bravo" }
        assertEquals(listOf("Offline"), offline.problemLabels())
        assertEquals(emptyList<String>(), nodeFacts(offline))
    }

    @Test
    fun aProblemOnHomeOpensItsNode() {
        var opened: String? = null
        composeRule.setContent {
            OpsDeckTheme(themeMode = ThemeMode.DARK) {
                DashboardScreen(
                    state = state(nodes, alerts), onRefresh = {}, onOpenAlerts = {}, onOpenNode = { opened = it.hostname },
                    onOpenNodes = {}, onOpenServices = {}, onOpenSsl = {}, onOpenDns = {}, onAction = {}
                )
            }
        }
        composeRule.onNodeWithText("Offline").performSemanticsAction(SemanticsActions.OnClick)
        assertEquals("bravo", opened)
    }

    @Test
    fun servicesThatWorkStayFoldedUntilTheyAreOpened() {
        composeRule.setContent {
            OpsDeckTheme(themeMode = ThemeMode.DARK) {
                DashboardScreen(
                    state = state(listOf(healthy), emptyList()), onRefresh = {}, onOpenAlerts = {}, onOpenNode = {},
                    onOpenNodes = {}, onOpenServices = {}, onOpenSsl = {}, onOpenDns = {}, onAction = {}
                )
            }
        }
        composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("fine", substring = true) and hasText("Everything is fine").not())
        assertTrue(composeRule.onAllNodesWithText("Kernel updates").fetchSemanticsNodes().isEmpty())
        composeRule.onNode(hasText("fine", substring = true) and hasText("Everything is fine").not()).performSemanticsAction(SemanticsActions.OnClick)
        composeRule.onNodeWithText("Kernel updates").assertExists()
    }

    @Test
    fun theNodeMenuCopiesTheAddress() {
        var copied: String? = null
        composeRule.setContent {
            OpsDeckTheme(themeMode = ThemeMode.DARK) { NodeCard(node = healthy, onClick = {}, onCopyIp = { copied = it }, onEditHost = {}) }
        }
        composeRule.onNodeWithContentDescription("More for alpha").performClick()
        composeRule.onNodeWithText("Edit node").assertIsDisplayed()
        composeRule.onNodeWithText("Copy public IP").performClick()
        assertEquals(healthy.publicIp, copied)
    }

    @Test
    fun regionsAreOnlyOfferedWhenThereIsAChoice() {
        composeRule.setContent {
            OpsDeckTheme(themeMode = ThemeMode.DARK) { FleetScreen(nodes = listOf(healthy), onNodeSelect = {}, onCopyIp = {}, onAddHost = {}) }
        }
        composeRule.onNodeWithText("alpha").assertExists()
        assertTrue(composeRule.onAllNodesWithText("All regions").fetchSemanticsNodes().isEmpty())
    }
}
