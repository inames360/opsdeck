package com.opsdeck.app.ui

import android.app.Application
import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ApplicationProvider
import com.opsdeck.app.domain.ComposeStackInfo
import com.opsdeck.app.model.AiGatewayProbeEngine
import com.opsdeck.app.model.AiGatewayStatus
import com.opsdeck.app.model.AppContainer
import com.opsdeck.app.model.DefaultSshSessionGateway
import com.opsdeck.app.model.DispatcherProvider
import com.opsdeck.app.model.FleetMetricsHistory
import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.model.NodeNetworkSpeed
import com.opsdeck.app.model.NodeTelemetryGateway
import com.opsdeck.app.model.RestartCheck
import com.opsdeck.app.model.SshCommandCatalog
import com.opsdeck.app.model.SshCommandResult
import com.opsdeck.app.model.SshConnectionManager
import com.opsdeck.app.model.SshSessionGateway
import com.opsdeck.app.model.SshTransportGateway
import com.opsdeck.app.ui.components.AlertDialog
import com.opsdeck.app.ui.components.AppMessenger
import com.opsdeck.app.ui.components.AppSnackbarHost
import com.opsdeck.app.ui.components.ErrorBoundaryController
import com.opsdeck.app.ui.components.FeedbackLevel
import com.opsdeck.app.ui.components.LocalAppMessenger
import com.opsdeck.app.ui.components.NodeDetailViewModel
import com.opsdeck.app.ui.components.StatusLevel
import com.opsdeck.app.ui.components.checkFailure
import com.opsdeck.app.ui.components.composeFailureReason
import com.opsdeck.app.ui.components.containerState
import com.opsdeck.app.ui.components.emptyLogText
import com.opsdeck.app.ui.components.rememberAppMessenger
import com.opsdeck.app.ui.screens.FleetScreen
import com.opsdeck.app.ui.screens.MaintenanceViewModel
import com.opsdeck.app.ui.screens.QuickMaintenanceScreen
import com.opsdeck.app.ui.theme.OpsDeckTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/** What a button on a node, a container or a stack says when it is done, and where that is seen. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NodeActionFeedbackTest {

    @get:Rule
    val rule = createComposeRule()

    private val app: Application get() = ApplicationProvider.getApplicationContext()
    private val node = FleetNode(hostname = "Feedback-1", status = "online")

    private val directDispatchers = object : DispatcherProvider {
        override val main: CoroutineDispatcher = Dispatchers.Unconfined
        override val io: CoroutineDispatcher = Dispatchers.Unconfined
        override val default: CoroutineDispatcher = Dispatchers.Unconfined
    }

    private val telemetry = object : NodeTelemetryGateway {
        override fun getInitialNodes(): List<FleetNode> = emptyList()
        override fun isBuiltInNode(hostname: String?): Boolean = false
        override suspend fun refreshNodeTelemetry(node: FleetNode): FleetNode = node.copy(status = "online")
        override fun clearNetworkBackoff(node: FleetNode) = Unit
        override fun disconnectNode(node: FleetNode, reason: String) = Unit
    }

    /** [answer] is what the server says to a command over the shared session. */
    private fun container(
        runCommand: suspend (String) -> SshCommandResult = { SshCommandResult(0, "ok", "") },
        answer: suspend (String) -> SshCommandResult = { SshCommandResult(0, "", "") }
    ): AppContainer = AppContainer(
        applicationContext = app,
        sshTransportGateway = object : SshTransportGateway {
            override suspend fun execute(node: FleetNode, command: String, timeoutMs: Long, context: Context?): SshCommandResult = runCommand(command)
        },
        nodeTelemetryGateway = telemetry,
        dispatchers = directDispatchers,
        sshSession = object : SshSessionGateway by DefaultSshSessionGateway {
            override fun clearNetworkBackoff(node: FleetNode) = Unit
            override suspend fun executeCommand(node: FleetNode, command: String, timeoutMs: Long, context: Context?, idempotent: Boolean, trim: Boolean): String =
                answer(command).toLegacyString()
            override suspend fun executeCommandTyped(node: FleetNode, command: String, timeoutMs: Long, context: Context?, idempotent: Boolean, trim: Boolean): SshCommandResult =
                answer(command)
        }
    )

    private fun SnackbarHostState.text(): String? = currentSnackbarData?.visuals?.message

    @Test
    fun `a message shows in the window that is on top and moves down when it closes`() = runBlocking {
        val scope = CoroutineScope(coroutineContext + Job())
        val page = SnackbarHostState()
        val sheet = SnackbarHostState()
        val messenger = AppMessenger(page, scope)
        suspend fun settle() = repeat(20) { yield() }

        messenger.openWindow(sheet)
        messenger.show("Tunnel failed", FeedbackLevel.ERROR)
        settle()
        assertEquals("Tunnel failed", sheet.text())
        assertNull(page.text())

        messenger.closeWindow(sheet)
        settle()
        assertEquals("Tunnel failed", page.text())

        // The lock closes the sheets, and the page behind it may be the VPN page that is open to everybody
        page.currentSnackbarData?.dismiss()
        messenger.openWindow(sheet)
        messenger.show("Deleted /srv/a")
        settle()
        messenger.setLocked(true)
        messenger.closeWindow(sheet)
        messenger.show("Restart failed", waitsForUnlock = true)
        settle()
        assertNull(page.text())
        messenger.setLocked(false)
        settle()
        assertEquals("Restart failed", page.text())
        scope.cancel()
    }

    @Test
    fun `an open dialog shows the messages of what is in it`() {
        var isOpen by mutableStateOf(true)
        var messenger: AppMessenger? = null
        rule.setContent {
            OpsDeckTheme {
                val pageHost = remember { SnackbarHostState() }
                val appMessenger = rememberAppMessenger(pageHost)
                messenger = appMessenger
                CompositionLocalProvider(LocalAppMessenger provides appMessenger) {
                    Column { AppSnackbarHost(pageHost) }
                    if (isOpen) AlertDialog(onDismissRequest = {}, confirmButton = {}, text = { Text("Add node") })
                }
            }
        }
        rule.waitForIdle()
        assertTrue(messenger?.isPageCovered == true)
        rule.runOnIdle { messenger?.show("web1 already exists", FeedbackLevel.WARNING) }
        rule.waitForIdle()
        rule.onAllNodesWithText("web1 already exists").assertCountEquals(1)
        rule.onAllNodesWithText("Add node").assertCountEquals(1)
        isOpen = false
        rule.waitForIdle()
        assertFalse(messenger?.isPageCovered == true)
        rule.onAllNodesWithText("web1 already exists").assertCountEquals(1)
    }

    @Test
    fun `a task that ends at once still brings its result into view`() {
        val model = MaintenanceViewModel(app, container(runCommand = { SshCommandResult(-1, "", "", "ERROR: No SSH key") }))
        rule.setContent { OpsDeckTheme { QuickMaintenanceScreen(nodes = listOf(node.copy(publicIp = "192.0.2.5")), maintenanceViewModel = model) } }
        rule.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Clear memory cache"))
        rule.onNodeWithContentDescription("Close the result").assertDoesNotExist()
        rule.onNodeWithText("Clear memory cache").performClick()
        rule.waitForIdle()
        rule.onNodeWithContentDescription("Close the result").assertIsDisplayed()
    }

    @Test
    fun `the button that adds a node has a name for screen readers`() {
        rule.setContent { OpsDeckTheme { FleetScreen(nodes = listOf(node), onNodeSelect = {}, onCopyIp = {}, onAddHost = {}) } }
        rule.onNodeWithContentDescription("Add node").assertIsDisplayed()
    }

    @Test
    fun `a result whose banner is gone goes to the message bar`() = runBlocking {
        val scope = CoroutineScope(coroutineContext + Job())
        val page = SnackbarHostState()
        val messenger = AppMessenger(page, scope)
        val banner = ErrorBoundaryController()

        banner.isBannerShown = true
        banner.reportSuccess("seen on the page")
        banner.passOnIfHidden(messenger, app)
        assertEquals("seen on the page", banner.currentError)

        banner.isBannerShown = false
        banner.reportMessage("Reload firewall failed")
        banner.passOnIfHidden(messenger, app)
        repeat(10) { yield() }
        assertNull(banner.currentError)
        assertEquals("Reload firewall failed", page.text())
        scope.cancel()
    }

    @Test
    fun `a restart that cuts its own connection is asked about before it counts as failed`() {
        fun restartXray(status: String): Pair<String?, String?> {
            var success: String? = null
            var failure: String? = null
            val model = NodeDetailViewModel(app, container(
                runCommand = { SshCommandResult(-1, "", "") },
                answer = { SshCommandResult(0, status, "") }
            ))
            model.executeMaintenanceAction(
                node = node,
                label = "Restart Xray",
                command = SshCommandCatalog.RESTART_XRAY,
                successMessage = "Xray restarted",
                onClearBanner = {},
                onSuccess = { success = it },
                onMessage = { failure = it },
                onError = { failure = it.message },
                onNodeUpdated = {}
            )
            // Each question to the server is posted by the one before
            repeat(5) { ShadowLooper.runUiThreadTasksIncludingDelayedTasks() }
            return success to failure
        }
        assertEquals("Xray restarted" to null, restartXray("Up 4 seconds"))
        val (success, failure) = restartXray("Up 3 weeks")
        assertNull(success)
        assertTrue(failure.orEmpty(), failure.orEmpty().contains("connection ended before an answer came"))

        fun fromTasks(status: String): Boolean? {
            val model = MaintenanceViewModel(app, container(
                runCommand = { SshCommandResult(-1, "", "") },
                answer = { SshCommandResult(0, status, "") }
            ))
            model.runMaintenanceCommand(node, "Restart Xray", SshCommandCatalog.RESTART_XRAY, onClearError = {}, onError = { throw it })
            repeat(5) { ShadowLooper.runUiThreadTasksIncludingDelayedTasks() }
            return model.uiState.value.lastResultFor(node.hostname)?.isSuccess
        }
        assertEquals("the Tasks page", true, fromTasks("Up 4 seconds"))
        assertEquals("the Tasks page", false, fromTasks("Up 3 weeks"))
        FleetMetricsHistory.removeHost(app, node.hostname)
    }

    @Test
    fun `docker and systemd words for a fresh start are understood`() {
        listOf("Up Less than a second", "Up 1 second", "Up 12 seconds (health: starting)", "Up About a minute").forEach { assertTrue(it, RestartCheck.hasJustStarted(it)) }
        listOf("", "Up 7200 seconds", "Up 6 days", "Exited (1) 2 seconds ago", "Restarting (1) 1 second ago").forEach { assertFalse(it, RestartCheck.hasJustStarted(it)) }
        assertTrue(RestartCheck.isAnswerLost(SshCommandResult(-1, "", "", "ERROR: Command timed out after 30000ms")))
        assertFalse(RestartCheck.isAnswerLost(SshCommandResult(-1, "", "", "ERROR: SSH login failed for root@web1")))
        assertFalse(RestartCheck.isAnswerLost(SshCommandResult(1, "", "no")))
    }

    @Test
    fun `what runs on one node does not show on another`() {
        val gate = CompletableDeferred<Unit>()
        val model = NodeDetailViewModel(app, container(runCommand = {
            gate.await()
            SshCommandResult(0, "ok", "")
        }))
        model.executeMaintenanceAction(node, "Clear cache", SshCommandCatalog.CLEAR_KERNEL_CACHE, "done", {}, {}, {}, {}, {})
        ShadowLooper.idleMainLooper()
        assertEquals("Clear cache", model.uiState.value.maintenanceTaskOn("feedback-1"))
        assertNull(model.uiState.value.maintenanceTaskOn("other"))
        gate.complete(Unit)
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        assertNull(model.uiState.value.maintenanceTaskOn("Feedback-1"))
        FleetMetricsHistory.removeHost(app, node.hostname)
    }

    @Test
    fun `a check of one node adds to its history`() {
        FleetMetricsHistory.removeHost(app, node.hostname)
        val model = NodeDetailViewModel(app, container())
        model.refreshNode(node) {}
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        assertEquals(1, FleetMetricsHistory.nodeSamples(app, node.hostname).size)
        FleetMetricsHistory.removeHost(app, node.hostname)
    }

    @Test
    fun `a stack update goes on without its card and says how it ended`() {
        val gate = CompletableDeferred<Unit>()
        val model = NodeDetailViewModel(app, container(answer = { command ->
            if (command == "update") gate.await()
            SshCommandResult(0, """[{"Name":"web","Status":"running(2)","ConfigFiles":"/srv/web/compose.yml"}]""", "")
        }))
        val reports = mutableListOf<Pair<String, FeedbackLevel>>()
        model.composeState("Feedback-1").runStackAction(node, ComposeStackInfo("web", "running(1)", ""), "Pull & Up", "update") { text, level -> reports += text to level }
        ShadowLooper.idleMainLooper()
        // A card that opens again meanwhile gets the same state
        assertEquals("web", model.composeState("feedback-1").busyStackName)
        gate.complete(Unit)
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        assertNull(model.composeState("feedback-1").busyStackName)
        assertEquals(listOf("Pull & Up completed for web on Feedback-1" to FeedbackLevel.SUCCESS), reports)
        assertEquals("running(2)", model.composeState("feedback-1").stacks.single().status)
    }

    @Test
    fun `a compose failure gives the reason and not the refused sudo try`() {
        val portInUse = SshCommandResult(
            exitCode = 1,
            stdout = "Container web Starting\nError response from daemon: port is already allocated",
            stderr = "sudo: a password is required\nweb Pulling\nweb Pulled"
        )
        assertEquals("Error response from daemon: port is already allocated", composeFailureReason(portInUse))
        assertEquals("exit code 1", composeFailureReason(SshCommandResult(1, "", "sudo: a password is required")))
    }

    @Test
    fun `a container that was stopped here is no problem`() {
        val stopped = containerState("Exited (0)")
        assertEquals("Stopped", stopped.text)
        assertEquals(StatusLevel.UNKNOWN, stopped.level)
        assertFalse(stopped.isProblem || stopped.isRunning)
    }

    @Test
    fun `models of a gateway that hides its list are not called offline`() {
        val hidden = AiGatewayProbeEngine.modelStatuses(listOf("gpt-4o", "llama3.2"), null, 20L, listOf("llama3.2:latest"), 30L)
        assertEquals(listOf(true, false), hidden.map { it.isUnknown })
        assertEquals("1 of 2 models available, 1 not known", AiGatewayStatus(models = hidden).modelSummary)
        val listed = AiGatewayProbeEngine.modelStatuses(listOf("gpt-4o", "llama3.2"), emptyList(), 20L, emptyList(), 30L)
        assertEquals("0 of 2 models available", AiGatewayStatus(models = listed).modelSummary)
        assertNull(AiGatewayProbeEngine.modelIdsOrNull("\"I'm alive!\""))
        assertEquals(emptyList<String>(), AiGatewayProbeEngine.modelIdsOrNull("""{"data":[]}"""))
        assertEquals(listOf("gpt-4o"), AiGatewayProbeEngine.modelIdsOrNull("""{"data":[{"id":"gpt-4o"}]}"""))
    }

    @Test
    fun `a failed check says why`() {
        fun reasonOf(status: String, saved: String, ssh: SshConnectionManager.ServerStatus? = null) =
            node.copy(status = status, networkSpeed = NodeNetworkSpeed(vpnStatus = saved)).checkFailure(ssh)
        assertEquals("No route to host", reasonOf("offline", "Cached (No route to host)"))
        assertEquals("Command timed out after 6000ms", reasonOf("online", "TCP :22 Open (Command timed out after 6000ms)"))
        assertNull(reasonOf("online", "SSH Telemetry Verified"))
        assertNull(reasonOf("unprobed", "Saved (Unprobed)"))
        val refused = SshConnectionManager.ServerStatus(
            state = SshConnectionManager.State.AUTH_LOCKED,
            endpoint = null,
            consecutiveFailures = 1,
            lastFailureKind = SshConnectionManager.FailureKind.AUTH,
            lastError = "Auth fail",
            retryInMs = 0L
        )
        assertTrue(reasonOf("online", "TCP :22 Open (x)", refused).orEmpty().contains("login was refused"))
    }

    @Test
    fun `a quiet log is not a connection that is still being made`() {
        assertEquals("Connecting over SSH…", emptyLogText(hasLines = false, isStreaming = true, isConnected = false))
        assertEquals("Waiting for new lines…", emptyLogText(hasLines = false, isStreaming = true, isConnected = true))
        assertEquals("No output.", emptyLogText(hasLines = false, isStreaming = false, isConnected = true))
        assertEquals("No line matches.", emptyLogText(hasLines = true, isStreaming = true, isConnected = true))
    }
}
