package com.opsdeck.app.ui

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.opsdeck.app.model.AlertSeverity
import com.opsdeck.app.model.AppContainer
import com.opsdeck.app.model.DefaultFleetRepositoryGateway
import com.opsdeck.app.model.DefaultSshSessionGateway
import com.opsdeck.app.model.FleetAlert
import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.model.FleetNodeSupport
import com.opsdeck.app.model.FleetRepositoryGateway
import com.opsdeck.app.model.NodeNetworkSpeed
import com.opsdeck.app.model.SshCommands
import com.opsdeck.app.model.SshEngine
import com.opsdeck.app.model.SshSessionGateway
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * 1.0.0-rc.5 architecture step 1: `ui/` reaches SSH and fleet data only through the [AppContainer] gateways
 * ([FleetRepositoryGateway], [SshSessionGateway]) or the pure helpers ([SshCommands], [FleetNodeSupport]).
 */
@RunWith(RobolectricTestRunner::class)
class Rc5UiEngineBoundaryTest {

    private val projectDir: File get() = File(System.getProperty("opsdeck.projectDir") ?: ".")
    private val uiDir: File get() = File(projectDir, "app/src/main/java/com/opsdeck/app/ui")

    private val node = FleetNode(
        hostname = "edge-1",
        provider = "Lab",
        region = "Tokyo",
        publicIp = "203.0.113.20",
        tailscaleIp = "100.64.0.20",
        sshPort = 22,
        sshUser = "root",
        roles = emptyList()
    )

    @After
    fun tearDown() {
        AppContainer.resetForTests()
    }

    /** Code only: comments and KDoc may still name the engines. */
    private fun codeOf(file: File): String =
        file.readText().replace(Regex("""/\*[\s\S]*?\*/"""), "").replace(Regex("""//[^\n]*"""), "")

    @Test
    fun uiLayer_neverCallsSshOrFleetEnginesDirectly() {
        val engineCall = Regex("""\b(SshEngine|FleetDataRepository)\.|\bSshConnectionManager\.[a-z]""")
        assertTrue("ui source folder not found at ${uiDir.absolutePath}", uiDir.isDirectory)
        val offenders = uiDir.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .flatMap { file ->
                codeOf(file).lines().mapIndexedNotNull { i, line ->
                    if (engineCall.containsMatchIn(line)) "${file.name}:${i + 1}: ${line.trim()}" else null
                }
            }
            .toList()
        assertEquals("ui/ must use AppContainer gateways, SshCommands or FleetNodeSupport", emptyList<String>(), offenders)
    }

    @Test
    fun pureHelpers_matchTheEngines() {
        assertEquals(SshEngine.SAFE_REBOOT_COMMAND, SshCommands.SAFE_REBOOT_COMMAND)
        assertEquals(SshEngine.MAX_TERMINAL_TABS, SshCommands.MAX_TERMINAL_TABS)
        assertEquals("'it'\\''s'", SshCommands.shellQuote("it's"))
        assertTrue(!FleetNodeSupport.isBuiltInNode(null))
        assertTrue(!FleetNodeSupport.isBuiltInNode("custom-lab-1"))
    }

    @Test
    fun defaultContainer_usesTheDelegatingGateways() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val container = AppContainer(app)
        assertSame(DefaultFleetRepositoryGateway, container.fleetRepository)
        assertSame(DefaultSshSessionGateway, container.sshSession)
    }

    @Test
    fun incidentQuickFix_pingGoesThroughInjectedGateways() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val calls = mutableListOf<String>()
        val fakeRepo = object : FleetRepositoryGateway by DefaultFleetRepositoryGateway {
            override suspend fun refreshNodeTelemetry(node: FleetNode): FleetNode {
                calls += "refresh:${node.hostname}"
                return node.copy(status = "online", networkSpeed = NodeNetworkSpeed(pingMs = 42))
            }
        }
        val fakeSsh = object : SshSessionGateway by DefaultSshSessionGateway {
            override fun clearNetworkBackoff(node: FleetNode) {
                calls += "clearBackoff:${node.hostname}"
            }
        }
        AppContainer.setForTests(AppContainer(app, fleetRepository = fakeRepo, sshSession = fakeSsh))

        val updated = mutableListOf<FleetNode>()
        val dismissed = mutableListOf<String>()
        val message = runBlocking {
            IncidentQuickFixRunner.execute(
                alert = FleetAlert(
                    id = "a1",
                    hostname = node.hostname,
                    title = "Offline",
                    description = "No reply",
                    severity = AlertSeverity.WARNING,
                    quickFixAction = "Ping Node"
                ),
                target = node,
                context = app,
                currentNodes = { listOf(node) },
                onOpenNode = {},
                onOpenSsl = {},
                onUpdateNode = { updated += it },
                onReplaceNodes = {},
                onDismissAlert = { dismissed += it },
                onOpenTerminal = {}
            )
        }

        assertEquals(listOf("clearBackoff:edge-1", "refresh:edge-1"), calls)
        assertEquals("online", updated.single().status)
        assertEquals("an outage right after the ping must be shown again", emptyList<String>(), dismissed)
        assertTrue(message, message.contains("ONLINE (42 ms)"))
    }
}
