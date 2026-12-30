package com.opsdeck.app.ui

import android.app.Application
import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.opsdeck.app.config.AppCatalog
import com.opsdeck.app.model.AppContainer
import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.model.NodeProbeScriptBuilder
import com.opsdeck.app.model.NodeService
import com.opsdeck.app.model.SshCommandCatalog
import com.opsdeck.app.model.SshCommandResult
import com.opsdeck.app.model.SshTransportGateway
import com.opsdeck.app.ops.ServerTask
import com.opsdeck.app.ui.components.summarizeFleet
import com.opsdeck.app.ui.screens.MaintenanceViewModel
import com.opsdeck.app.ui.screens.ServicesScreen
import com.opsdeck.app.ui.theme.OpsDeckTheme
import com.opsdeck.app.ui.vpn.VpnRecoverySheet
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/** The older findings of the audits, fixed in rc.30. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w400dp-h2400dp")
class Rc30FixesTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val nodes by lazy { SampleFleetData.nodes() }

    @Before
    fun setUp() {
        AppCatalog.resetForTests()
        AppContainer.resetForTests()
    }

    private fun withContainers(node: FleetNode, vararg statuses: String): FleetNode {
        val sample = nodes.flatMap { it.containers }.first()
        return node.copy(containers = statuses.mapIndexed { i, status -> sample.copy(id = "c$i", name = "box$i", status = status) })
    }

    @Test
    fun anOfflineNodeDoesNotListOldContainersAsRunning() {
        val up = withContainers(nodes.first { it.hostname == "alpha" }, "Up 2 days")
        val gone = withContainers(nodes.first { it.hostname == "bravo" }, "Up 3 days", "Exited (1) 2 hours ago")
            .copy(status = "offline", services = emptyList())
        composeRule.setContent { OpsDeckTheme { ServicesScreen(nodes = listOf(gone, up)) } }
        composeRule.onNodeWithText("Node is offline").assertExists()
        composeRule.onNodeWithText("2 containers at the last check").assertExists()
        assertEquals(0, composeRule.onAllNodesWithText("Running for 3 days").fetchSemanticsNodes().size)
        assertEquals("the old failure is no problem of now", 0, composeRule.onAllNodesWithText("Problems", substring = true).fetchSemanticsNodes().size)
    }

    @Test
    fun aCrashedSystemServiceIsAProblem() {
        val node = nodes.first { it.hostname == "alpha" }.copy(
            containers = emptyList(),
            services = listOf(NodeService("xray", "", "FAILED", 443, ""), NodeService("nginx", "", "ACTIVE", 443, ""))
        )
        composeRule.setContent { OpsDeckTheme { ServicesScreen(nodes = listOf(node)) } }
        composeRule.onNodeWithText("Problems 1").performClick()
        composeRule.onNodeWithText("xray").assertExists()
        composeRule.onNodeWithText("Failed").assertExists()
    }

    /** Runs a command with stand-ins for the programs of the server. */
    private fun run(command: String, vararg programs: Pair<String, String>): Pair<Int, String> {
        val bin = File.createTempFile("bin", "").apply { delete(); mkdirs() }
        try {
            (programs.toList() + ("sudo" to "[ \"\$1\" = -n ] && shift; exec \"\$@\"")).forEach { (name, body) ->
                File(bin, name).apply { writeText("#!/bin/sh\n$body\n"); setExecutable(true) }
            }
            val process = ProcessBuilder("sh", "-c", command).redirectErrorStream(true)
                .apply { environment()["PATH"] = "${bin.path}:${System.getenv("PATH")}" }.start()
            val text = process.inputStream.bufferedReader().readText()
            return process.waitFor() to text
        } finally {
            bin.deleteRecursively()
        }
    }

    @Test
    fun theNodeCheckReportsAServiceThatFailed() {
        val script = NodeProbeScriptBuilder.buildProbeScript(nodes.first(), null)
        val (_, out) = run(script, "systemctl" to "[ \"\$1\" = is-active ] && printf 'failed\\nactive\\ninactive\\ninactive\\ninactive\\ninactive\\n'")
        val services = out.lines().filter { it.startsWith("SERVICE|") }
        assertEquals(listOf("SERVICE|xray|FAILED", "SERVICE|tailscaled|ACTIVE"), services)
    }

    @Test
    fun aTaskThatFailedOnTheServerFails() {
        assertEquals(0, run(SshCommandCatalog.RENEW_CERTS, "certbot" to "exit 0").first)
        val (code, text) = run(SshCommandCatalog.RENEW_CERTS, "certbot" to "echo no; exit 1")
        assertTrue(code != 0 && "certbot renew failed" in text)

        assertEquals(0, run(SshCommandCatalog.RELOAD_UFW, "ufw" to "echo 'Firewall reloaded'").first)
        val off = run(SshCommandCatalog.RELOAD_UFW, "ufw" to "echo 'Firewall not enabled (skipping reload)'", "iptables" to "exit 0")
        assertTrue("ufw is off, nothing was reloaded", off.first != 0 && "not enabled" in off.second)
        assertTrue(run(SshCommandCatalog.RELOAD_UFW, "ufw" to "exit 1", "iptables" to "exit 0").first != 0)
    }

    @Test
    fun homeCountsContainersLikeTheServicesTab() {
        val node = withContainers(nodes.first { it.hostname == "alpha" }, "Up 2 days (unhealthy)", "Up 1 day", "Exited (0) 1 hour ago")
        val summary = summarizeFleet(listOf(node))
        assertEquals(1, summary.containersWithProblem)
        assertEquals(3, summary.containersTotal)
    }

    @Test
    fun aCancelledTaskDoesNotEndTheNextOne() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val answers = listOf(CompletableDeferred<SshCommandResult>(), CompletableDeferred())
        val slowToStop = CompletableDeferred<Unit>()
        var calls = 0
        val container = AppContainer(
            applicationContext = app,
            sshTransportGateway = object : SshTransportGateway {
                override suspend fun execute(node: FleetNode, command: String, timeoutMs: Long, context: Context?): SshCommandResult {
                    val call = calls++
                    try {
                        return answers[call].await()
                    } finally {
                        if (call == 0) kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { slowToStop.await() }
                    }
                }
            }
        )
        val vm = MaintenanceViewModel(app, container)
        fun start(task: ServerTask) {
            vm.runTask(nodes.first(), task, {}, {})
            ShadowLooper.idleMainLooper()
        }
        start(ServerTask.LOAD)
        vm.cancelActiveAction(nodes.first().hostname)
        start(ServerTask.CONTAINERS)
        slowToStop.complete(Unit)
        ShadowLooper.idleMainLooper()
        assertTrue(vm.uiState.value.isExecuting)
        assertEquals("Containers", vm.uiState.value.activeActionName)
        answers[1].complete(SshCommandResult(exitCode = 0, stdout = "done", stderr = ""))
        ShadowLooper.idleMainLooper()
        assertFalse(vm.uiState.value.isExecuting)
    }

    @Test
    @Config(sdk = [34], qualifiers = "b+zh+Hant-w400dp-h2400dp")
    fun theVpnRepairSheetIsInChinese() {
        composeRule.setContent { OpsDeckTheme { VpnRecoverySheet("JP", "https://example.com", {}, {}, {}, {}) } }
        listOf("修復 VPN", "測試連線", "重新連接", "測試下載速度 (1 MB)", "位址").forEach { text ->
            assertTrue(text, composeRule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty())
        }
    }
}
