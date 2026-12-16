package com.opsdeck.app.ui

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.opsdeck.app.model.AppContainer
import com.opsdeck.app.model.DispatcherProvider
import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.model.NodeCapabilities
import com.opsdeck.app.model.NodeResources
import com.opsdeck.app.model.NodeTelemetryGateway
import com.opsdeck.app.model.SshCommandResult
import com.opsdeck.app.model.SshEngine
import com.opsdeck.app.model.SshTransportGateway
import com.opsdeck.app.ui.components.NodeDetailViewModel
import com.opsdeck.app.ui.screens.MaintenanceViewModel
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.shadows.ShadowLooper

/**
 * Deterministic unit tests for 1.0.0-pre.24 ViewModels ([MaintenanceViewModel], [NodeDetailViewModel])
 * using constructor-injected fake [AppContainer] gateways (zero real SSH or network I/O).
 */
@RunWith(RobolectricTestRunner::class)
class Pre24ViewModelsTest {

    private val immediateDispatchers = object : DispatcherProvider {
        override val main: CoroutineDispatcher = Dispatchers.Unconfined
        override val io: CoroutineDispatcher = Dispatchers.Unconfined
        override val default: CoroutineDispatcher = Dispatchers.Unconfined
    }

    private val sampleNode = FleetNode(
        hostname = "node-tokyo-1",
        provider = "Vultr",
        region = "Tokyo",
        publicIp = "203.0.113.10",
        tailscaleIp = "100.64.0.10",
        sshPort = 2222,
        sshUser = "root",
        roles = listOf("litellm", "ollama"),
        resources = NodeResources(probedAtMs = 1_000L)
    )

    @After
    fun tearDown() {
        AppContainer.resetForTests()
    }

    @Test
    fun maintenanceViewModel_runsCommandsAndAiProbeViaInjectedGateway() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val executedCommands = mutableListOf<String>()

        val container = AppContainer(
            applicationContext = app,
            sshTransportGateway = object : SshTransportGateway {
                override suspend fun execute(
                    node: FleetNode,
                    command: String,
                    timeoutMs: Long,
                    context: Context?
                ): SshCommandResult {
                    executedCommands.add(command)
                    return if (command == MaintenanceViewModel.AI_CHECK_SCRIPT) {
                        SshCommandResult(exitCode = 0, stdout = "AI_STATUS|LiteLLM|active\nAI_STATUS|Ollama|stopped", stderr = "")
                    } else {
                        SshCommandResult(exitCode = 0, stdout = "Filesystem 10G free", stderr = "")
                    }
                }
            },
            nodeTelemetryGateway = object : NodeTelemetryGateway {
                override fun getInitialNodes(): List<FleetNode> = listOf(sampleNode)
                override fun isBuiltInNode(hostname: String?): Boolean = false
                override suspend fun refreshNodeTelemetry(node: FleetNode): FleetNode = node
                override fun clearNetworkBackoff(node: FleetNode) {}
                override fun disconnectNode(node: FleetNode, reason: String) {}
            },
            dispatchers = immediateDispatchers
        )

        val vm = MaintenanceViewModel(app, container)
        assertEquals("node-tokyo-1", vm.initialFallbackNode(emptyList())?.hostname)

        vm.runMaintenanceCommand(sampleNode, "Disk Check", "df -h", onClearError = {}, onError = {})
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()

        val diskResult = vm.uiState.value.lastResultFor("node-tokyo-1")
        assertNotNull(diskResult)
        assertTrue(diskResult?.isSuccess == true)
        assertTrue(vm.uiState.value.outputFor("node-tokyo-1").contains("Filesystem 10G free"))

        val caps = NodeCapabilities.forNode(sampleNode)
        vm.checkAiServicesStatus(sampleNode, caps, onClearError = {}, onError = {})
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()

        val aiOut = vm.uiState.value.outputFor("node-tokyo-1")
        assertTrue(aiOut.contains("VERIFIED STATUS SUMMARY"))
        assertTrue(aiOut.contains("LiteLLM Service: RUNNING"))
        assertEquals(2, executedCommands.size)

        vm.clearOutput("node-tokyo-1")
        assertEquals("", vm.uiState.value.outputFor("node-tokyo-1"))
    }

    @Test
    fun nodeDetailViewModel_refreshesAndHandlesRebootAndServiceRestartViaGateways() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val backoffCleared = mutableListOf<String>()
        val disconnected = mutableListOf<Pair<String, String>>()

        val container = AppContainer(
            applicationContext = app,
            sshTransportGateway = object : SshTransportGateway {
                override suspend fun execute(
                    node: FleetNode,
                    command: String,
                    timeoutMs: Long,
                    context: Context?
                ): SshCommandResult = SshCommandResult(exitCode = 0, stdout = "ok", stderr = "")
            },
            nodeTelemetryGateway = object : NodeTelemetryGateway {
                override fun getInitialNodes(): List<FleetNode> = listOf(sampleNode)
                override fun isBuiltInNode(hostname: String?): Boolean = hostname == "builtin-node"
                override suspend fun refreshNodeTelemetry(node: FleetNode): FleetNode =
                    node.copy(status = "online", resources = node.resources.copy(probedAtMs = 5_000L))
                override fun clearNetworkBackoff(node: FleetNode) { backoffCleared.add(node.hostname) }
                override fun disconnectNode(node: FleetNode, reason: String) { disconnected.add(node.hostname to reason) }
            },
            dispatchers = immediateDispatchers
        )

        val vm = NodeDetailViewModel(app, container)
        assertTrue(vm.isCustomHost("node-tokyo-1"))
        assertFalse(vm.isCustomHost("builtin-node"))

        var latestNode: FleetNode? = null
        vm.refreshNode(sampleNode) { latestNode = it }
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()

        assertEquals(5_000L, latestNode?.resources?.probedAtMs)
        assertTrue(vm.uiState.value.wasRefreshedInSheet("node-tokyo-1"))
        assertEquals(listOf("node-tokyo-1"), backoffCleared)

        // Reboot path disconnects node and marks offline
        var successMsg = ""
        vm.executeMaintenanceAction(
            node = sampleNode,
            label = "Reboot",
            command = SshEngine.SAFE_REBOOT_COMMAND,
            successMessage = "Reboot sent",
            onClearBanner = {},
            onSuccess = { successMsg = it },
            onMessage = {},
            onError = {},
            onNodeUpdated = { latestNode = it }
        )
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()

        assertEquals("Reboot sent", successMsg)
        assertEquals("offline", latestNode?.status)
        assertEquals(listOf("node-tokyo-1" to "reboot"), disconnected)
    }
}
