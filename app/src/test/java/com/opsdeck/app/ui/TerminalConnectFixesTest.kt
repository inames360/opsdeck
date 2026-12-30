package com.opsdeck.app.ui

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import com.opsdeck.app.model.AppContainer
import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.model.NodeTelemetryGateway
import com.opsdeck.app.model.PersistentTerminalSession
import com.opsdeck.app.model.SshConnectionManager
import com.opsdeck.app.model.SshEngine
import com.opsdeck.app.model.SshInteractiveShellController
import com.opsdeck.app.model.SshQuickConnectTarget
import com.opsdeck.app.model.TERMINAL_GRID_SIZES
import com.opsdeck.app.model.TerminalSessionGateway
import com.opsdeck.app.ui.screens.ActionsScreen
import com.opsdeck.app.ui.screens.ActionsViewModel
import com.opsdeck.app.ui.terminal.TerminalMuxBar
import com.opsdeck.app.ui.terminal.TerminalOpenStep
import com.opsdeck.app.ui.terminal.terminalOpenStep
import com.opsdeck.app.ui.theme.OpsDeckTheme
import com.opsdeck.app.ui.theme.ThemeMode
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Which tab a server opens in, and what happens to a command, a password or a saved host around a connection. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w400dp-h860dp-xhdpi")
class TerminalConnectFixesTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    /** Never runs anything, so no test opens a real connection. */
    private object NoWork : CoroutineDispatcher() {
        override fun dispatch(context: CoroutineContext, block: Runnable) = Unit
    }

    private val nodeA = FleetNode(hostname = "edge-a", publicIp = "192.0.2.1")
    private val nodeB = FleetNode(hostname = "edge-b", publicIp = "192.0.2.2")
    private val asRoot = SshQuickConnectTarget("root", "203.0.113.4").toAdHocNode()
    private val asOps = SshQuickConnectTarget("ops", "203.0.113.4").toAdHocNode()

    private fun tab(id: String, liveOn: FleetNode? = null) = PersistentTerminalSession(id, NoWork, Dispatchers.Unconfined).apply {
        if (liveOn != null) {
            activeTargetNode = liveOn
            connectedHostname = liveOn.hostname
            isConnected = true
        }
    }

    private class FakeTerminal(override val terminalTabs: List<PersistentTerminalSession>) : TerminalSessionGateway {
        val written = mutableListOf<Pair<String, Boolean>>()
        override var activeTerminalTabId: String = terminalTabs.first().sessionId
        override val connectionStateRevision: StateFlow<Long> = MutableStateFlow(0L)
        override fun connectionStatus(node: FleetNode): SshConnectionManager.ServerStatus? = null
        override fun setAdHocPassword(hostname: String, password: String?) = Unit
        override fun writeToShell(data: String, appendCarriageReturn: Boolean, sessionId: String): Boolean = written.add(data to appendCarriageReturn)
        override fun openNewTerminalTab(): PersistentTerminalSession = terminalTabs.last()
        override fun closeTerminalTab(tabId: String) = Unit
    }

    private val waitsCleared = mutableListOf<String>()
    private val telemetry = object : NodeTelemetryGateway {
        override fun getInitialNodes(): List<FleetNode> = emptyList()
        override fun isBuiltInNode(hostname: String?): Boolean = false
        override suspend fun refreshNodeTelemetry(node: FleetNode): FleetNode = node
        override fun clearNetworkBackoff(node: FleetNode) {
            waitsCleared += node.hostname
        }
        override fun disconnectNode(node: FleetNode, reason: String) = Unit
    }

    private val app: Application get() = composeRule.activity.application
    private fun viewModel(terminal: FakeTerminal) =
        ActionsViewModel(app, AppContainer(app, nodeTelemetryGateway = telemetry, terminalSessionGateway = terminal))

    private fun show(terminal: FakeTerminal, nodes: List<FleetNode>, open: FleetNode? = null) {
        val model = viewModel(terminal)
        composeRule.setContent {
            OpsDeckTheme(themeMode = ThemeMode.DARK) {
                ActionsScreen(nodes = nodes, initialTargetNode = open, actionsViewModel = model)
            }
        }
        composeRule.waitForIdle()
    }

    private fun send(text: String) {
        composeRule.onAllNodes(hasSetTextAction()).onLast().performTextInput(text)
        composeRule.onNodeWithText("Send").performClick()
        composeRule.waitForIdle()
    }

    @After
    fun tearDown() {
        AppContainer(app).securityPreferences.nonSecretStore.terminalGridSize = TERMINAL_GRID_SIZES.first().first
        AppContainer.resetForTests()
    }

    @Test
    fun aServerOpensInItsOwnTabOrAsksBeforeASessionEnds() {
        val onA = tab("t1", nodeA)
        val onB = tab("t2", nodeB)
        val free = tab("t3")
        assertEquals(TerminalOpenStep.Stay, terminalOpenStep(nodeA, onA, listOf(onA, onB, free)))
        assertEquals(TerminalOpenStep.SelectTab("t2"), terminalOpenStep(nodeB, onA, listOf(onA, onB, free)))
        assertEquals(TerminalOpenStep.SelectTab("t2"), terminalOpenStep(nodeB, free, listOf(onA, onB, free)))
        assertEquals(TerminalOpenStep.AskToSwitch, terminalOpenStep(nodeB, onA, listOf(onA, free)))
        assertEquals(TerminalOpenStep.Connect, terminalOpenStep(nodeB, free, listOf(onA, free)))

        val onRoot = tab("t4", asRoot)
        assertEquals(TerminalOpenStep.Stay, terminalOpenStep(asRoot, onRoot, listOf(onRoot)))
        assertEquals("another user is another session", TerminalOpenStep.AskToSwitch, terminalOpenStep(asOps, onRoot, listOf(onRoot)))

        onRoot.isConnected = false
        assertEquals("a tab that lost its server is free", TerminalOpenStep.Connect, terminalOpenStep(nodeA, onRoot, listOf(onRoot)))
        onRoot.isReconnecting = true
        assertEquals("connects at once instead of waiting", TerminalOpenStep.Connect, terminalOpenStep(asRoot, onRoot, listOf(onRoot)))
        assertEquals(TerminalOpenStep.AskToSwitch, terminalOpenStep(nodeA, onRoot, listOf(onRoot)))
    }

    @Test
    fun openingAnotherServerDoesNotEndTheSessionUnasked() {
        val live = tab("t1", nodeA)
        show(FakeTerminal(listOf(live)), listOf(nodeA, nodeB), open = nodeB)
        composeRule.onNodeWithText("Switch to edge-b?").assertExists()
        assertTrue(live.isConnected)
        assertEquals("edge-a", live.connectedHostname)
        composeRule.onNodeWithText("Cancel").performClick()
        composeRule.waitForIdle()
        assertTrue(live.isConnected)
        composeRule.onNodeWithText("Disconnect").assertExists()
        assertEquals(emptyList<String>(), waitsCleared)
    }

    @Test
    fun aTapOnConnectDoesNotWaitAfterNetworkFailures() {
        val free = tab("t1")
        show(FakeTerminal(listOf(free)), listOf(nodeA))
        composeRule.onNodeWithText("Connect").performClick()
        assertEquals(listOf("edge-a"), waitsCleared)
        assertTrue(free.isConnecting)
        free.disconnect()
    }

    @Test
    fun theStartupCommandWaitsInTheTabAndRunsOnce() {
        val tab = tab("t1")
        tab.connect(nodeA, null, startupCommand = "tmux new -A -s main")
        assertEquals("tmux new -A -s main", tab.takeStartupCommand())
        assertNull("not again after an automatic reconnect", tab.takeStartupCommand())
        tab.connect(nodeA, null, startupCommand = "htop")
        tab.dropStartupCommand()
        assertNull(tab.takeStartupCommand())
        tab.connect(nodeA, null, startupCommand = "htop")
        tab.disconnect()
        assertNull(tab.takeStartupCommand())
    }

    @Test
    fun removingOneUserKeepsTheSessionOfAnotherOnTheSameHost() {
        val onOps = tab("t1", asOps)
        SshEngine.terminalTabs.add(onOps)
        try {
            SshEngine.setAdHocPassword(asOps.hostname, "example")
            onOps.removeAdHocTarget(asRoot)
            assertTrue(onOps.isConnected)
            assertEquals("example", SshEngine.credentialResolver.getAdHocPassword(asOps.hostname))
            onOps.removeAdHocTarget(asOps)
            assertFalse(onOps.isConnected)
            assertNull(SshEngine.credentialResolver.getAdHocPassword(asOps.hostname))
        } finally {
            SshEngine.terminalTabs.remove(onOps)
            SshEngine.clearAdHocPassword(asOps.hostname)
        }
    }

    @Test
    fun aNewTabStartsWithTheScreenSizeChosenLast() {
        AppContainer(app).securityPreferences.nonSecretStore.terminalGridSize = "120×36"
        val used = tab("t1", nodeA)
        val fresh = tab("t2")
        viewModel(FakeTerminal(listOf(used, fresh))).openNewTab()
        assertEquals("120×36", fresh.selectedGridPreset)
        assertEquals(120 to 36, fresh.emulator.columns to fresh.emulator.rows)
        assertEquals("a tab in use keeps its size", "80×24", used.selectedGridPreset)
    }

    @Test
    fun tmuxKeysNeedAConnection() {
        composeRule.setContent { OpsDeckTheme(themeMode = ThemeMode.DARK) { TerminalMuxBar(isConnected = false, onShortcutClick = {}) } }
        composeRule.onNodeWithText("tmux attach").assertIsEnabled()
        composeRule.onNodeWithText("^B").assertIsNotEnabled()
        composeRule.onNodeWithText("New Win").assertIsNotEnabled()
    }

    @Test
    fun theHiddenPasswordFieldClosesWhenTheConnectionDrops() {
        val live = tab("t1", nodeA)
        show(FakeTerminal(listOf(live)), listOf(nodeA))
        composeRule.onNodeWithContentDescription("Type a password").performClick()
        composeRule.onNodeWithContentDescription("Back to command input").assertExists()
        live.isConnected = false
        composeRule.waitForIdle()
        live.isConnected = true
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("Type a password").assertExists()
    }

    @Test
    fun clearAsksTheShellForItsPromptAgain() {
        val live = tab("t1", nodeA)
        val terminal = FakeTerminal(listOf(live))
        show(terminal, listOf(nodeA))
        send("clear")
        assertEquals(listOf("\u000C" to false), terminal.written)
        live.appendOutput("\u001B[?1049h")
        send("clear")
        assertEquals("a full-screen program gets the line itself", "clear" to true, terminal.written.last())
    }

    @Test
    fun aCommandTypedWithoutNetworkIsNotKeptForLater() {
        val waiting = tab("t1", nodeA).apply {
            isConnected = false
            isReconnecting = true
            statusText = SshInteractiveShellController.WAITING_FOR_NETWORK
        }
        val terminal = FakeTerminal(listOf(waiting))
        show(terminal, listOf(nodeA))
        composeRule.onNodeWithText("Waiting for a network…", substring = true).assertExists()
        send("sudo reboot")
        assertEquals(emptyList<Pair<String, Boolean>>(), terminal.written)
        composeRule.onNodeWithText("No network, so this was not sent: sudo reboot").assertExists()
        composeRule.onNode(hasSetTextAction() and hasText("sudo reboot")).assertExists()
    }
}
