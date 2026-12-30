package com.opsdeck.app.ui

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import com.opsdeck.app.model.AiGatewayStatus
import com.opsdeck.app.model.SshPool
import com.opsdeck.app.ops.AlertKind
import com.opsdeck.app.ops.AlertSeverity
import com.opsdeck.app.model.AppContainer
import com.opsdeck.app.model.DefaultNodeTelemetryGateway
import com.opsdeck.app.model.FleetAlert
import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.model.NodeTelemetryGateway
import com.opsdeck.app.ui.components.NetworkDiagnosticsSheet
import com.opsdeck.app.ui.components.NocConsoleDialog
import com.opsdeck.app.ui.components.NodeDetailSheet
import com.opsdeck.app.ui.theme.OpsDeckTheme
import java.net.InetAddress
import java.net.ServerSocket
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The buttons of the windows about nodes: each one does what it says, on the node it stands at. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w420dp-h2400dp-xhdpi")
class NodeWindowsTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val refreshed = mutableListOf<String>()
    private val nodes = SampleFleetData.nodes()
    private val charlie = nodes.first { it.hostname == "charlie" }

    init {
        val checks = object : NodeTelemetryGateway by DefaultNodeTelemetryGateway(SshPool()) {
            override suspend fun refreshNodeTelemetry(node: FleetNode): FleetNode {
                refreshed += node.hostname
                if (node.hostname == "bravo") error("no route to host")
                return node.copy(notes = "checked")
            }
        }
        AppContainer.setForTests(AppContainer(ApplicationProvider.getApplicationContext<Application>(), nodeTelemetryGateway = checks))
    }

    @After
    fun tearDown() = AppContainer.resetForTests()

    private fun press(text: String) = composeRule.onNode(hasText(text) and hasClickAction()).performClick().also { composeRule.waitForIdle() }

    @Test
    fun `node page`() {
        val copied = mutableListOf<String>()
        val updated = mutableListOf<FleetNode>()
        var terminal: String? = null
        var removed: String? = null
        composeRule.setContent {
            OpsDeckTheme {
                NodeDetailSheet(
                    node = charlie, onDismiss = {}, onCopyText = { copied += it }, onNodeUpdated = { updated += it },
                    onOpenSshTerminal = { terminal = it.hostname }, onRemoveCustomNode = { removed = it.hostname }
                )
            }
        }
        press("Terminal")
        assertEquals("charlie", terminal)
        press("Refresh")
        composeRule.waitUntil(10_000L) { updated.isNotEmpty() }
        assertEquals(listOf("charlie"), refreshed)
        assertEquals("checked", updated.single().notes)
        composeRule.onNodeWithText("SSH command").performScrollTo()
        composeRule.onNode(hasContentDescription("Copy SSH command", substring = true)).performClick()
        assertEquals(listOf(charlie.formattedSshCommand), copied)
        assertEquals("only a node of the user can be removed", null, removed)
    }

    @Test
    fun `a node page survives a check that fails`() {
        composeRule.setContent { OpsDeckTheme { NodeDetailSheet(node = nodes.first { it.hostname == "bravo" }, onDismiss = {}, onCopyText = {}) } }
        press("Refresh")
        composeRule.waitUntil(10_000L) { refreshed.isNotEmpty() && composeRule.onAllNodesWithText("Refresh").fetchSemanticsNodes().isNotEmpty() }
        composeRule.onAllNodesWithText("bravo", substring = true).onFirst().assertExists()
    }

    @Test
    fun `network check`() {
        ServerSocket(0, 5, InetAddress.getByName("127.0.0.1")).use { server ->
            composeRule.setContent { OpsDeckTheme { NetworkDiagnosticsSheet(initialNode = null, onDismiss = {}) } }
            composeRule.onNodeWithText("Enter an address first").assertExists()
            composeRule.onNode(hasText("Check port", substring = true) and hasClickAction()).assertIsNotEnabled()
            composeRule.onNode(hasText("Host or IP") and hasSetTextAction()).performTextReplacement("127.0.0.1")
            composeRule.onNode(hasText("Port") and hasSetTextAction()).performTextReplacement("${server.localPort}")
            composeRule.onNodeWithText("Port ${server.localPort}").assertExists()
            press("Check port ${server.localPort}")
            composeRule.waitUntil(30_000L) { composeRule.onAllNodesWithText("Open", substring = true, ignoreCase = true).fetchSemanticsNodes().isNotEmpty() }
        }
    }

    @Test
    fun `wall view`() {
        val done = mutableListOf<String>()
        composeRule.setContent {
            OpsDeckTheme {
                NocConsoleDialog(
                    nodes = nodes, alerts = listOf(FleetAlert(kind = AlertKind.OFFLINE, hostname = "bravo", description = "", severity = AlertSeverity.CRITICAL)),
                    healthScore = 80, aiStatus = AiGatewayStatus(), sslCerts = emptyList(), nodeBeats = emptyMap(), isRefreshing = false,
                    onRefresh = { done += "refresh" }, onOpenNode = { done += "node ${it.hostname}" }, onOpenTerminal = { done += "ssh ${it.hostname}" },
                    onOpenAlerts = { done += "alerts" }, onOpenSsl = { done += "ssl" }, onOpenDns = { done += "dns" }, onOpenVpn = { done += "vpn" },
                    onDismiss = { done += "close" }
                )
            }
        }
        composeRule.onNodeWithText("Node Telemetry Wall (${nodes.size})").assertExists()
        press("Issues")
        composeRule.onNodeWithText("Node Telemetry Wall (${nodes.size})").assertDoesNotExist()
        press("All")
        composeRule.onNodeWithContentDescription("SSH charlie").performClick()
        press("Triage")
        assertEquals(listOf("ssh charlie", "alerts"), done.filter { it.startsWith("ssh") || it == "alerts" })
    }
}
