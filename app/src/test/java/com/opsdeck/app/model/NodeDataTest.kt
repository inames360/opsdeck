package com.opsdeck.app.model

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.opsdeck.app.config.AppCatalog
import com.opsdeck.app.domain.HostStartupCommandPolicy
import com.opsdeck.app.ui.FleetStateReducer
import com.opsdeck.app.ui.FleetUiState
import com.opsdeck.app.ui.FleetViewModel
import com.opsdeck.app.ui.benchmarkMessage
import com.opsdeck.app.ui.components.FeedbackLevel
import com.opsdeck.app.ui.components.TracerouteHop
import com.opsdeck.app.ui.components.hopsToTarget
import com.opsdeck.app.ui.components.routeSummary
import com.opsdeck.app.vpn.VpnProfile
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Adding, renaming and removing a node, its DNS record, its speed tests and its route. */
@RunWith(RobolectricTestRunner::class)
class NodeDataTest {

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val prefs get() = AppContainer.get(context).securityPreferences
    private val record = BenchmarkRecord(1L, 10.0, 20.0, 12, 3, "Test")

    @After
    fun tearDown() {
        prefs.rawPrefs().edit().clear().commit()
        prefs.invalidateCaches()
        AppContainer.resetForTests()
    }

    @Test
    fun `a rename takes charts, speed tests, startup command and VPN servers along`() {
        FleetMetricsHistory.record(context, listOf(FleetNode(hostname = "OldBox", status = "online")), forcePersist = true)
        FleetDataRepository.saveBenchmarkRecord(context, "OldBox", record)
        prefs.hostStartupCommandsJson = HostStartupCommandPolicy.encode(mapOf("oldbox" to "htop", "other" to "top"))
        val server = VpnProfile(id = "nd-1", name = "nd-1", nodeHostname = "oldbox", vlessUri = "vless://u@192.0.2.1:443?type=tcp#x")
        prefs.updateVpnSettings { it.copy(profiles = it.profiles + server) }

        OwnNodes.rename(context, FleetNode(hostname = "OldBox"), FleetNode(hostname = "NewBox"))

        assertEquals(1, FleetMetricsHistory.nodeSamples(context, "newbox").size)
        assertTrue(FleetMetricsHistory.nodeSamples(context, "oldbox").isEmpty())
        assertEquals(1, FleetDataRepository.getBenchmarkHistory(context, "NewBox").size)
        assertTrue(FleetDataRepository.getBenchmarkHistory(context, "OldBox").isEmpty())
        assertEquals(mapOf("newbox" to "htop", "other" to "top"), HostStartupCommandPolicy.decode(prefs.hostStartupCommandsJson))
        assertEquals("NewBox", prefs.loadVpnSettings().profiles.single { it.id == "nd-1" }.nodeHostname)
    }

    @Test
    fun `removing a node removes everything kept under its name`() {
        prefs.benchmarkHistoryJson = "{}"
        FleetDataRepository.saveBenchmarkRecord(context, "Gone", record)
        FleetDataRepository.saveBenchmarkRecord(context, "Stays", record)
        prefs.hostStartupCommandsJson = HostStartupCommandPolicy.encode(mapOf("gone" to "htop", "stays" to "top"))
        val server = VpnProfile(id = "nd-2", name = "nd-2", nodeHostname = "Gone", vlessUri = "vless://u@192.0.2.1:443?type=tcp#x")
        prefs.updateVpnSettings { it.copy(profiles = it.profiles + server) }
        FleetDataRepository.saveCustomNode(context, FleetNode(hostname = "Gone", publicIp = "192.0.2.1"))

        FleetDataRepository.removeCustomNode(context, "gone")
        assertEquals(setOf("stays"), FleetDataRepository.getAllBenchmarkHistory(context).keys)
        assertEquals("a new server with this name must not run it", mapOf("stays" to "top"), HostStartupCommandPolicy.decode(prefs.hostStartupCommandsJson))
        assertEquals("", prefs.loadVpnSettings().profiles.single { it.id == "nd-2" }.nodeHostname)
        assertTrue(FleetDataRepository.loadSavedNodes(context).none { it.hostname == "Gone" })
    }

    @Test
    fun `the AI gateway follows a rename`() {
        prefs.putConfigValue(AppCatalog.KEY_AI_GATEWAY, """{"liteLlm":{"hostname":"ai-old","port":4000},"ollama":{"hostname":"other","port":1}}""")
        AppCatalog.reload(context)
        NodeData.rename(context, "AI-old", "ai-new")
        assertEquals("ai-new" to "other", AppCatalog.current.aiGateway.let { it.liteLlm.hostname to it.ollama.hostname })
        prefs.putConfigValue(AppCatalog.KEY_AI_GATEWAY, "")
        AppCatalog.reload(context)
    }

    @Test
    fun `muted alerts follow the name of their node`() {
        assertEquals("offline_new", NodeAlertIds.renamed("offline_web", "web", "new"))
        assertEquals("new|Low Disk Space@99", NodeAlertIds.renamed("Web|Low Disk Space@99", "web", "new"))
        assertEquals("new|X|disk_new@99", NodeAlertIds.renamed("web|X|disk_web@99", "web", "new"))
        assertEquals("offline_web2@99", NodeAlertIds.renamed("offline_web2@99", "web", "new"))
    }

    @Test
    fun `speed results are found under the name as written`() {
        val nodes = listOf(FleetNode(hostname = "MyBox"))
        assertEquals(mapOf("MyBox" to 1, "gone" to 2), FleetStateReducer.byNodeName(mapOf("mybox" to 1, "gone" to 2), nodes))
        val state = FleetUiState(livePingMap = mapOf("MyBox" to 5, "b" to 6))
        val shown = state.copy(nodes = listOf(FleetNode(id = "1", hostname = "MyBox"), FleetNode(id = "2", hostname = "b")))
        val renamed = FleetStateReducer.withNodes(shown, shown.nodes.map { if (it.id == "1") it.copy(hostname = "Box") else it })
        assertEquals(mapOf("b" to 6, "Box" to 5), renamed.livePingMap)
        assertEquals(mapOf("b" to 6), FleetStateReducer.withoutResultsOf(state, "MyBox").livePingMap)
    }

    @Test
    fun `a speed test without a result is no success`() {
        assertEquals("Speed test failed for web" to FeedbackLevel.WARNING, benchmarkMessage("web", null))
        assertEquals(FeedbackLevel.WARNING, benchmarkMessage(null, null).second)
        assertEquals("Speed test finished for web" to FeedbackLevel.SUCCESS, benchmarkMessage("web", "web"))
    }

    @Test
    fun `an edit keeps the imported private IP and Wake-on-LAN address`() {
        val saved = FleetNode(hostname = "web", oraclePrivateIp = "10.0.0.5", wakeOnLanMac = "02:00:00:00:00:01")
        val model = FleetViewModel(context)
        listOf("unprobed", "online").forEach { status ->
            val edited = model.mergePreservedTelemetry(saved, FleetNode(hostname = "web", oraclePrivateIp = "--", status = status, notes = "new"))
            assertEquals("10.0.0.5", edited.oraclePrivateIp)
            assertEquals("02:00:00:00:00:01", edited.wakeOnLanMac)
            assertEquals("new", edited.notes)
        }
    }

    @Test
    fun `a typed domain stays the address and another record is not called right`() = runBlocking {
        val node = FleetDataRepository.probeAndDetectHost("node.example.com", dnsRecordOverride = "other.example.com", skipProbe = true)
        assertEquals("node.example.com", node.publicIp)
        assertEquals("unverified", node.cloudflareDns.status)
        assertEquals("", node.cloudflareDns.dnsIp)
        val literal = FleetDataRepository.probeAndDetectHost("192.0.2.7", skipProbe = true)
        assertEquals("192.0.2.7", literal.publicIp)
    }

    @Test
    fun `the IP behind a domain is taken from its own record only`() {
        val node = FleetNode(hostname = "a", publicIp = "node.example.com", cloudflareDns = CloudflareDnsInfo("match", "node.example.com", "192.0.2.1"))
        assertTrue(node.hasDomainAddress)
        assertEquals("192.0.2.1", node.knownPublicIp)
        assertEquals("", node.copy(cloudflareDns = CloudflareDnsInfo("match", "b.example.com", "192.0.2.1")).knownPublicIp)
        assertEquals("192.0.2.9", node.copy(publicIp = "192.0.2.9").knownPublicIp)
    }

    @Test
    fun `only a useful server name becomes the name of the node`() {
        listOf("web1", "web1.example.com", "a", "my_box-2").forEach { assertTrue(it, FleetDataRepository.isUsableServerName(it)) }
        listOf("", "localhost", "localhost.localdomain", "-x", "a b", "x|y", "a".repeat(65)).forEach { assertFalse(it, FleetDataRepository.isUsableServerName(it)) }
    }

    @Test
    fun `an open port is not a login`() {
        val before = FleetNode(hostname = "a", resources = NodeResources(probedAtMs = 5L))
        assertFalse(NodeIpMigrationUseCase.sshDataArrived(before, before.copy(status = "online")))
        assertTrue(NodeIpMigrationUseCase.sshDataArrived(before, before.copy(status = "online", resources = NodeResources(probedAtMs = 6L))))
    }

    @Test
    fun `a DNS name of two servers is not moved between them`() {
        fun node(name: String, ip: String, record: String) = FleetNode(hostname = name, publicIp = ip, cloudflareDns = CloudflareDnsInfo("match", record))
        val nodes = listOf(node("a", "192.0.2.1", "x.example.com"), node("b", "192.0.2.2", "X.example.com"), node("c", "192.0.2.3", "y.example.com"))
        assertEquals(setOf("x.example.com"), CloudflareDnsClient.sharedRecordNames(nodes))
    }

    @Test
    fun `a refused Cloudflare key is named as the reason`() {
        val message = CloudflareDnsClient.zoneRefusedMessage(403, """{"success":false,"errors":[{"code":10000,"message":"Authentication error"}]}""")
        assertEquals("Cloudflare did not list the records (HTTP 403: Authentication error). Check the token and Zone ID in Settings", message)
        assertFalse(CloudflareDnsClient.zoneRefusedMessage(500, "").contains("Settings"))
    }

    @Test
    fun `the length of a route is the number of its last stop, and only when the server answered`() {
        fun hop(number: Int, isTarget: Boolean = false) = TracerouteHop(number, "192.0.2.$number", "h$number", 9, isTarget)
        assertEquals(12, listOf(hop(1), hop(4), hop(12, isTarget = true)).hopsToTarget())
        assertNull(listOf(hop(1), hop(8)).hopsToTarget())
        assertEquals("12 hops to web", routeSummary(listOf(hop(1), hop(12, isTarget = true)), "web"))
        assertEquals("Reached hop 8. web did not answer", routeSummary(listOf(hop(8)), "web"))
        assertEquals("web did not answer", routeSummary(emptyList(), "web"))
        assertNull(RealNetworkProbeEngine.directTcpHop("web", "192.0.2.1", isOpen = false, rttMs = -1L))
        val direct = RealNetworkProbeEngine.directTcpHop("web", "192.0.2.1", isOpen = true, rttMs = 7L)
        assertEquals("web answered, hops unknown", routeSummary(listOfNotNull(direct), "web"))
    }
}
