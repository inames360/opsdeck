package com.opsdeck.app.ui

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.opsdeck.app.model.AppContainer
import com.opsdeck.app.model.DefaultNetworkProbeGateway
import com.opsdeck.app.model.DispatcherProvider
import com.opsdeck.app.model.FleetInventoryStore
import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.model.NetworkProbeGateway
import com.opsdeck.app.model.SftpDirectoryEntry
import com.opsdeck.app.model.SftpGateway
import com.opsdeck.app.model.SftpResult
import com.opsdeck.app.model.SshRuntimeContext
import com.opsdeck.app.model.WorkSchedulerGateway
import com.opsdeck.app.ui.components.FeedbackLevel
import com.opsdeck.app.ui.components.SftpExplorerViewModel
import com.opsdeck.app.ui.components.SftpFileItem
import com.opsdeck.app.ui.config.ConfigViewModel
import java.io.File
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.shadows.ShadowLooper

/**
 * Deterministic tests for 1.0.0-pre.16 Phase 3.1 constructor-injected [AppContainer] gateways.
 * Exercises full [ConfigViewModel] and [SftpExplorerViewModel] workflows with zero real sockets or SSH servers.
 */
@RunWith(RobolectricTestRunner::class)
class Pre16Phase3DiAndGatewaysTest {

    private val immediateDispatchers = object : DispatcherProvider {
        override val main: CoroutineDispatcher = Dispatchers.Unconfined
        override val io: CoroutineDispatcher = Dispatchers.Unconfined
        override val default: CoroutineDispatcher = Dispatchers.Unconfined
    }

    private val testNode = FleetNode(
        hostname = "golf",
        provider = "Vultr",
        region = "Tokyo",
        publicIp = "203.0.113.10",
        tailscaleIp = "100.64.0.10",
        sshPort = 2222,
        sshUser = "root"
    )

    @After
    fun tearDown() {
        AppContainer.resetForTests()
        SshRuntimeContext.resetForTesting()
    }

    @Test
    fun configViewModel_switchRoutingModeUsesInjectedGatewaysAndReschedulesSync() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val scheduledCalls = mutableListOf<Pair<Long, Boolean>>()
        val probedEndpoints = mutableListOf<Pair<String, Int>>()

        val container = AppContainer(
            applicationContext = app,
            fleetInventoryStore = object : FleetInventoryStore {
                override fun loadNodes(context: Context): List<FleetNode> = listOf(testNode)
                override fun saveCache(context: Context, nodes: List<FleetNode>) {}
            },
            networkProbeGateway = object : NetworkProbeGateway by DefaultNetworkProbeGateway {
                override suspend fun probeTcpHandshake(host: String, port: Int, timeoutMs: Int): Triple<Boolean, Long, String> {
                    probedEndpoints.add(host to port)
                    return if (host == "203.0.113.10") Triple(true, 19L, "ok") else Triple(false, -1L, "timeout")
                }
            },
            workSchedulerGateway = object : WorkSchedulerGateway {
                override fun schedulePeriodicFleetSync(context: Context, intervalMinutes: Long, requireUnmeteredWifi: Boolean) {
                    scheduledCalls.add(intervalMinutes to requireUnmeteredWifi)
                }
            },
            dispatchers = immediateDispatchers
        )
        container.securityPreferences.periodicSyncEnabled = true
        container.securityPreferences.periodicSyncIntervalMinutes = 30
        container.securityPreferences.periodicSyncWifiOnly = true
        container.securityPreferences.routingMode = "dual"

        val vm = ConfigViewModel(app, container)
        val notifications = mutableListOf<Pair<String, FeedbackLevel>>()
        var credentialsSavedCount = 0

        vm.switchRoutingMode(
            newMode = "public",
            modeTitle = "Public IP Direct",
            onCredentialsSaved = { credentialsSavedCount++ },
            onNotify = { msg, lvl -> notifications.add(msg to lvl) }
        )
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()

        assertEquals("public", vm.uiState.value.selectedConnMode)
        assertEquals("public", SshRuntimeContext.routingMode)
        assertEquals(1, credentialsSavedCount)
        assertEquals(listOf(30L to true), scheduledCalls)
        assertEquals(listOf("203.0.113.10" to 2222), probedEndpoints)
        assertTrue(notifications.any { it.second == FeedbackLevel.SUCCESS && it.first.contains("19 ms") })
    }

    @Test
    fun sftpExplorerViewModel_listsEditsSavesAndMutatesViaInjectedSftpGateway() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val files = linkedMapOf("/etc/xray/config.json" to "{\"log\":{}}")
        val createdDirs = mutableListOf<String>()
        val renamed = mutableListOf<Pair<String, String>>()
        val deleted = mutableListOf<String>()

        val fakeGateway = object : SftpGateway {
            override suspend fun listFiles(node: FleetNode, remotePath: String, context: Context): List<SftpDirectoryEntry> =
                listOf(
                    SftpDirectoryEntry("config.json", isDirectory = false, sizeBytes = 128L),
                    SftpDirectoryEntry("certs", isDirectory = true, sizeBytes = 4096L)
                )

            override suspend fun readFile(node: FleetNode, remotePath: String, context: Context): String =
                files[remotePath] ?: ""

            override suspend fun writeFile(node: FleetNode, remotePath: String, content: String, context: Context): SftpResult {
                files[remotePath] = content
                return SftpResult.Success
            }

            override suspend fun downloadFile(node: FleetNode, remotePath: String, destFile: File, context: Context): Long = 128L
            override suspend fun uploadBytes(node: FleetNode, remotePath: String, bytes: ByteArray, context: Context): SftpResult = SftpResult.Success
            override suspend fun createDirectory(node: FleetNode, remotePath: String, context: Context): SftpResult {
                createdDirs.add(remotePath)
                return SftpResult.Success
            }

            override suspend fun renamePath(node: FleetNode, oldPath: String, newPath: String, context: Context): SftpResult {
                renamed.add(oldPath to newPath)
                return SftpResult.Success
            }

            override suspend fun deletePath(node: FleetNode, remotePath: String, isDirectory: Boolean, context: Context): SftpResult {
                deleted.add(remotePath)
                return SftpResult.Success
            }
        }

        val container = AppContainer(
            applicationContext = app,
            sftpGateway = fakeGateway,
            dispatchers = immediateDispatchers
        )
        val vm = SftpExplorerViewModel(app, container)

        vm.navigateTo(testNode, "/etc/xray", onError = {}, onClearError = {})
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()

        assertEquals("/etc/xray", vm.uiState.value.currentPath)
        // Parent entry + config.json + certs
        assertEquals(3, vm.uiState.value.fileItems.size)

        val cfgItem = vm.uiState.value.fileItems.first { it.name == "config.json" }
        vm.openFileForEdit(testNode, cfgItem, onError = {}, onMessage = {}, onClearError = {})
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()

        assertEquals("{\"log\":{}}", vm.uiState.value.fileContent)
        vm.updateFileContent("{\"log\":{\"loglevel\":\"error\"}}")
        assertTrue(vm.uiState.value.hasUnsavedEdits)

        var savedMsg = ""
        vm.saveActiveFile(testNode, onSuccess = { savedMsg = it }, onMessage = {}, onError = {}, onClearError = {})
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()

        assertEquals("Saved config.json", savedMsg)
        assertNull(vm.uiState.value.activeFileToEdit)
        assertFalse(vm.uiState.value.hasUnsavedEdits)
        assertEquals("{\"log\":{\"loglevel\":\"error\"}}", files["/etc/xray/config.json"])

        vm.createFolder(testNode, "backups", onSuccess = {}, onMessage = {}, onError = {}, onClearError = {})
        vm.renameItem(testNode, SftpFileItem("config.json", "/etc/xray/config.json", "128 B", false, 128L), "config.bak", onSuccess = {}, onMessage = {}, onError = {}, onClearError = {})
        vm.deleteItem(testNode, SftpFileItem("certs", "/etc/xray/certs", "DIR", true, 4096L), onSuccess = {}, onMessage = {}, onError = {}, onClearError = {})
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()

        assertEquals(listOf("/etc/xray/backups"), createdDirs)
        assertEquals(listOf("/etc/xray/config.json" to "/etc/xray/config.bak"), renamed)
        assertEquals(listOf("/etc/xray/certs"), deleted)
    }
}
