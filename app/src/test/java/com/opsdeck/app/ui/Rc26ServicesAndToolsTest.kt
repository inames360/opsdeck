package com.opsdeck.app.ui

import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import com.opsdeck.app.config.AppCatalog
import com.opsdeck.app.model.AiGatewayStatus
import com.opsdeck.app.model.DockerContainer
import com.opsdeck.app.model.HealthStatus
import com.opsdeck.app.model.NodeBenchmarkResult
import com.opsdeck.app.model.NodeCapabilities
import com.opsdeck.app.ui.components.AiGatewayRow
import com.opsdeck.app.ui.components.ContainerState
import com.opsdeck.app.ui.components.NodeServicesCard
import com.opsdeck.app.ui.components.StatusLevel
import com.opsdeck.app.ui.components.containerState
import com.opsdeck.app.ui.screens.NodeSpeedCard
import com.opsdeck.app.ui.screens.ServicesScreen
import com.opsdeck.app.ui.screens.SpeedTestCard
import com.opsdeck.app.ui.screens.buildMaintenanceCatalog
import com.opsdeck.app.ui.theme.OpsDeckTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w400dp-h2000dp")
class Rc26ServicesAndToolsTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val nodes by lazy { SampleFleetData.nodes() }

    @Before
    fun resetCatalog() = AppCatalog.resetForTests()

    @Test
    fun containerStatesAreInWords() {
        assertEquals(ContainerState("Running for 6 days", StatusLevel.OK, true), containerState("Up 6 days"))
        assertEquals(ContainerState("Running for about an hour", StatusLevel.OK, true), containerState("Up About an hour (healthy)"))
        assertEquals(ContainerState("Not healthy", StatusLevel.CRITICAL, true), containerState("Up 2 days (unhealthy)"))
        assertEquals(ContainerState("Keeps restarting", StatusLevel.CRITICAL, true), containerState("Restarting (1) 5 seconds ago"))
        assertEquals(ContainerState("Restarting…", StatusLevel.OK, true), containerState("Up · restarting"))
        assertEquals(ContainerState("Stopped 2 hours ago with error 1", StatusLevel.WARNING, false), containerState("Exited (1) 2 hours ago"))
        // 137 is what `docker stop` leaves behind, not a failure
        assertEquals(ContainerState("Killed 3 days ago", StatusLevel.WARNING, false), containerState("Exited (137) 3 days ago"))
        assertEquals(ContainerState("Never started", StatusLevel.WARNING, false), containerState("Created"))
        assertEquals(ContainerState("Paused", StatusLevel.WARNING, true), containerState("Up 1 hour (Paused)"))
        assertEquals(ContainerState("Stopped", StatusLevel.WARNING, false), containerState(""))
    }

    @Test
    fun aGatewayWithOnlyOneEndpointIsNotHalfBroken() {
        val onlyLiteLlm = AiGatewayStatus(liteLlmStatus = HealthStatus.HEALTHY, liteLlmHost = "192.0.2.10:4000", ollamaHost = "")
        assertEquals(HealthStatus.HEALTHY, onlyLiteLlm.overallStatus)
        assertEquals(HealthStatus.DEGRADED, onlyLiteLlm.copy(ollamaHost = "192.0.2.11:11434").overallStatus)
        assertEquals(HealthStatus.UNAVAILABLE, AiGatewayStatus(liteLlmHost = "", ollamaHost = "").overallStatus)
    }

    @Test
    fun aGatewayThatIsNotSetUpSaysSo() {
        composeRule.setContent { OpsDeckTheme { AiGatewayRow(AiGatewayStatus(liteLlmHost = "", ollamaHost = "")) } }
        composeRule.onNodeWithText("Not set up").assertExists()
        composeRule.onNodeWithText("AI gateway").assertIsNotEnabled()
    }

    @Test
    fun brokenServicesCanBeListedAlone() {
        composeRule.setContent { OpsDeckTheme { ServicesScreen(nodes = nodes) } }
        assertEquals(4, composeRule.onAllNodesWithText("grafana").fetchSemanticsNodes().size)
        composeRule.onNodeWithText("Problems 1").performClick()
        assertEquals(1, composeRule.onAllNodesWithText("grafana").fetchSemanticsNodes().size)
        composeRule.onNodeWithText("Stopped 2 hours ago with error 1").assertExists()
        composeRule.onNodeWithText("Start").assertExists()
    }

    @Test
    fun searchLooksInsideTheFoldedSystemServices() {
        composeRule.setContent { OpsDeckTheme { ServicesScreen(nodes = nodes) } }
        assertEquals(0, composeRule.onAllNodesWithText("tailscaled").fetchSemanticsNodes().size)
        composeRule.onNodeWithText("Search services").performTextInput("tailscaled")
        assertEquals(4, composeRule.onAllNodesWithText("tailscaled").fetchSemanticsNodes().size - 1)
    }

    @Test
    fun aContainerIsStoppedFromItsMenu() {
        var stopped: DockerContainer? = null
        val node = nodes.first { it.hostname == "alpha" }
        composeRule.setContent {
            OpsDeckTheme {
                NodeServicesCard(
                    node = node, containers = node.containers, services = node.services, statusOf = { it.status }, isBusy = { false },
                    showAllServices = false, onOpenLogs = {}, onStart = {}, onRestart = {}, onStop = { stopped = it }
                )
            }
        }
        composeRule.onNodeWithContentDescription("More for grafana").performClick()
        composeRule.onNodeWithText("Stop").performClick()
        assertEquals("grafana", stopped?.name)
    }

    @Test
    fun everyTaskExplainsItself() {
        val tasks = nodes.flatMap { buildMaintenanceCatalog(NodeCapabilities.forNode(it)) }
        assertTrue(tasks.isNotEmpty())
        assertEquals(emptyList<String>(), tasks.filter { it.hint.isBlank() }.map { it.label })
    }

    @Test
    fun theSpeedCardStartsTheEverydayTestAndTheLargeOne() {
        val started = mutableListOf<Long>()
        composeRule.setContent {
            OpsDeckTheme { SpeedTestCard(false, false, false, { bytes, _ -> started += bytes }, {}, {}, {}) {} }
        }
        composeRule.onNodeWithText("Test speed").performClick()
        composeRule.onNodeWithContentDescription("More tests").performClick()
        composeRule.onNodeWithText("Large test, up to 200 MB per node").performClick()
        assertEquals(listOf(20_000_000L, 100_000_000L), started)
    }

    @Test
    fun aNodeWithoutATestShowsNoEmptyNumbers() {
        composeRule.setContent {
            OpsDeckTheme {
                androidx.compose.foundation.layout.Column {
                    listOf(null, NodeBenchmarkResult(412.0, 388.5, emptyList())).forEach { result ->
                        NodeSpeedCard(
                            node = nodes.first(), pingMs = -1, noAnswer = result == null, result = result, hops = 0, hasRoute = false,
                            isTesting = false, isTracing = false, canTest = true, onTest = {}, onTrace = {}, onShowRoute = {}, onShowHistory = {}
                        )
                    }
                }
            }
        }
        composeRule.onNodeWithText("Not tested").assertExists()
        composeRule.onNodeWithText("No answer", substring = true).assertExists()
        composeRule.onNodeWithText("412.0 Mbps").assertExists()
        assertEquals(0, composeRule.onAllNodesWithText("--", substring = true).fetchSemanticsNodes().size)
    }
}
