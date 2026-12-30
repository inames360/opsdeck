package com.opsdeck.app.ui

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.opsdeck.app.model.AppContainer
import com.opsdeck.app.model.BenchmarkRecord
import com.opsdeck.app.model.DispatcherProvider
import com.opsdeck.app.model.FleetInventoryStore
import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.model.MetricsProbeGateway
import com.opsdeck.app.model.NodeTelemetryGateway
import com.opsdeck.app.model.PersistentTerminalSession
import com.opsdeck.app.model.SshConnectionManager
import com.opsdeck.app.model.TailscaleAclDocument
import com.opsdeck.app.model.TailscaleAclGateway
import com.opsdeck.app.model.TailscaleAclValidationResult
import com.opsdeck.app.model.TailscaleApiSettings
import com.opsdeck.app.model.TailscaleDerpEntry
import com.opsdeck.app.model.TerminalSessionGateway
import com.opsdeck.app.ui.components.TracerouteHop
import com.opsdeck.app.ui.components.TailscaleAclViewModel
import com.opsdeck.app.ui.screens.ActionsViewModel
import com.opsdeck.app.ui.screens.MetricsViewModel
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.shadows.ShadowLooper

/**
 * Deterministic unit tests for 1.0.0-pre.25 ViewModels ([TailscaleAclViewModel], [MetricsViewModel],
 * [ActionsViewModel]) using constructor-injected fake [AppContainer] gateways (zero real network/SSH I/O).
 */
@RunWith(RobolectricTestRunner::class)
class Pre25RemainingViewModelsTest {

    private val immediateDispatchers = object : DispatcherProvider {
        override val main: CoroutineDispatcher = Dispatchers.Unconfined
        override val io: CoroutineDispatcher = Dispatchers.Unconfined
        override val default: CoroutineDispatcher = Dispatchers.Unconfined
    }

    private val sampleNode = FleetNode(
        hostname = "edge-tyo-1",
        provider = "Vultr",
        region = "Tokyo",
        publicIp = "203.0.113.42",
        tailscaleIp = "100.64.0.42",
        status = "unprobed"
    )

    private val configuredTailscale = TailscaleApiSettings(
        tailnet = "example.ts.net",
        apiKey = "tskey-api-test-only"
    )

    @After
    fun tearDown() {
        AppContainer.resetForTests()
    }

    @Test
    fun tailscaleAclViewModel_loadValidateAndSave_handlesValidAndBlockedFlows() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        var validationShouldPass = false
        var savedCalls = 0
        val fakeAcl = object : TailscaleAclGateway {
            override val adminAclsUrl: String = "https://login.tailscale.com/admin/acls/file"
            override suspend fun fetchPolicy(settings: TailscaleApiSettings): Result<TailscaleAclDocument> =
                Result.success(
                    TailscaleAclDocument(
                        hujson = """{"acls":[]}""",
                        etag = "etag-v1",
                        derpEntries = listOf(TailscaleDerpEntry("derp-1", "edge.example", "203.0.113.42", "443"))
                    )
                )

            override suspend fun validatePolicy(settings: TailscaleApiSettings, hujson: String): Result<TailscaleAclValidationResult> =
                Result.success(
                    if (validationShouldPass) {
                        TailscaleAclValidationResult(true, "Policy syntax and ACL tests passed.")
                    } else {
                        TailscaleAclValidationResult(false, "Syntax error on line 1")
                    }
                )

            override suspend fun savePolicy(settings: TailscaleApiSettings, hujson: String, etag: String?): Result<TailscaleAclDocument> {
                savedCalls++
                return Result.success(TailscaleAclDocument(hujson = hujson, etag = "etag-v2"))
            }

            override fun parseDerpEntries(hujson: String): List<TailscaleDerpEntry> =
                listOf(TailscaleDerpEntry("derp-1", "edge.example", "203.0.113.42", "443"))
        }

        val container = AppContainer(app, tailscaleAclGateway = fakeAcl, dispatchers = immediateDispatchers)
        val vm = TailscaleAclViewModel(app, container)

        vm.loadPolicy(configuredTailscale)
        ShadowLooper.idleMainLooper()
        assertEquals("""{"acls":[]}""", vm.uiState.value.policyText)
        assertEquals("etag-v1", vm.uiState.value.currentEtag)
        assertFalse(vm.uiState.value.hasUnsavedChanges)

        // Modify policy and attempt save while validation fails -> must block save
        vm.updatePolicyText("""{"acls":[{"action":"accept"}]}""")
        assertTrue(vm.uiState.value.hasUnsavedChanges)
        vm.saveCurrentPolicy(configuredTailscale)
        ShadowLooper.idleMainLooper()
        assertEquals(0, savedCalls)
        assertEquals(false, vm.uiState.value.statusBanner?.first)
        assertTrue(vm.uiState.value.statusBanner?.second?.contains("Blocked save") == true)

        // Allow validation -> save succeeds and clears unsaved diff
        validationShouldPass = true
        var callbackFired = false
        vm.saveCurrentPolicy(configuredTailscale) { callbackFired = true }
        ShadowLooper.idleMainLooper()
        assertEquals(1, savedCalls)
        assertTrue(callbackFired)
        assertEquals("etag-v2", vm.uiState.value.currentEtag)
        assertFalse(vm.uiState.value.hasUnsavedChanges)
        assertEquals(true, vm.uiState.value.statusBanner?.first)
    }

    @Test
    fun metricsViewModel_probeRttAndTrace_updatesStateAndPersistsCache() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        var savedCache: List<FleetNode> = emptyList()
        val fakeStore = object : FleetInventoryStore {
            override fun loadNodes(context: Context): List<FleetNode> = listOf(sampleNode)
            override fun saveCache(context: Context, nodes: List<FleetNode>) {
                savedCache = nodes
            }
        }
        val fakeProbe = object : MetricsProbeGateway {
            override suspend fun probeBestRoute(node: FleetNode, timeoutMs: Int): Triple<Boolean, Long, String> =
                Triple(true, 34L, "Direct IP")

            override fun validatePingSanity(node: FleetNode, rttMs: Long, routeLabel: String): Boolean = rttMs in 1..2000

            override suspend fun probeTraceroute(targetHost: String): Pair<List<TracerouteHop>, String?> =
                Pair(
                    listOf(
                        TracerouteHop(1, "198.51.100.1", "gw.example", 4, false),
                        TracerouteHop(2, "203.0.113.42", "edge-tyo-1", 34, true)
                    ),
                    null
                )

            override fun defaultBenchmarkBytes(context: Context): Long = 2_097_152L

            override fun getBenchmarkHistory(context: Context, hostname: String): List<BenchmarkRecord> =
                listOf(BenchmarkRecord(1_700_000_000_000L, 120.5, 240.0, 34, 2, "Tokyo"))
        }

        val container = AppContainer(
            app,
            fleetInventoryStore = fakeStore,
            metricsProbeGateway = fakeProbe,
            dispatchers = immediateDispatchers
        )
        val vm = MetricsViewModel(app, container)

        assertEquals(2_097_152L, vm.defaultBenchmarkBytes())
        assertEquals(1, vm.getBenchmarkHistory(sampleNode.hostname).size)

        var currentNode = sampleNode
        val livePings = mutableMapOf<String, Int>()
        vm.probeAllNodesRtt(
            nodes = listOf(sampleNode),
            onClearError = {},
            onError = { throw AssertionError("Unexpected error", it) },
            onLivePingUpdated = { host, rtt -> livePings[host] = rtt },
            onPatchNode = { _, patch -> currentNode = patch(currentNode) }
        )
        ShadowLooper.idleMainLooper()

        assertEquals(34, livePings[sampleNode.hostname])
        assertEquals(34, vm.uiState.value.livePingMap[sampleNode.hostname])
        // A ping does not try SSH, so the node still waits for its first check
        assertEquals("unprobed", currentNode.status)
        assertEquals("Direct IP", currentNode.networkSpeed.lastMeasuredRoute)

        vm.traceSingleNode(
            node = currentNode,
            currentNodes = listOf(currentNode),
            onClearError = {},
            onError = { throw AssertionError("Unexpected error", it) },
            onPatchNode = { _, patch -> currentNode = patch(currentNode) }
        )
        ShadowLooper.idleMainLooper()

        assertEquals(2, vm.uiState.value.liveHopMap[sampleNode.hostname])
        assertEquals(2, currentNode.networkSpeed.hopCount)
        assertEquals(1, savedCache.size)
        assertEquals(2, savedCache.first().networkSpeed.hopCount)
    }

    @Test
    fun actionsViewModel_delegatesTerminalTabsWritesAndPasswordsToGateway() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val revFlow = MutableStateFlow(7L)
        val written = mutableListOf<Triple<String, Boolean, String>>()
        val passwords = mutableMapOf<String, String?>()
        var closedTabId: String? = null
        val tab1 = PersistentTerminalSession("tab-1")
        val tab2 = PersistentTerminalSession("tab-2")

        val fakeTerminal = object : TerminalSessionGateway {
            override val terminalTabs: List<PersistentTerminalSession> = listOf(tab1, tab2)
            override var activeTerminalTabId: String = "tab-1"
            override val connectionStateRevision: StateFlow<Long> = revFlow
            override fun connectionStatus(node: FleetNode): SshConnectionManager.ServerStatus? = null
            override fun setAdHocPassword(hostname: String, password: String?) {
                passwords[hostname] = password
            }

            override fun writeToShell(data: String, appendCarriageReturn: Boolean, sessionId: String): Boolean {
                written += Triple(data, appendCarriageReturn, sessionId)
                return true
            }

            override fun openNewTerminalTab(): PersistentTerminalSession = tab2
            override fun closeTerminalTab(tabId: String) {
                closedTabId = tabId
            }
        }
        val fakeTelemetry = object : NodeTelemetryGateway {
            override fun getInitialNodes(): List<FleetNode> = listOf(sampleNode)
            override fun isBuiltInNode(hostname: String?): Boolean = false
            override suspend fun refreshNodeTelemetry(node: FleetNode): FleetNode = node
            override fun clearNetworkBackoff(node: FleetNode) {}
            override fun disconnectNode(node: FleetNode, reason: String) {}
        }

        val container = AppContainer(
            app,
            nodeTelemetryGateway = fakeTelemetry,
            terminalSessionGateway = fakeTerminal,
            dispatchers = immediateDispatchers
        )
        val vm = ActionsViewModel(app, container)

        assertEquals("edge-tyo-1", vm.initialFallbackNode(emptyList()).hostname)
        assertEquals(7L, vm.connectionStateRevision.value)

        vm.setAdHocPassword("edge-tyo-1", "secret-pass")
        assertEquals("secret-pass", passwords["edge-tyo-1"])

        assertTrue(vm.writeToShell("uptime", appendCarriageReturn = true, sessionId = "tab-1"))
        assertEquals(listOf(Triple("uptime", true, "tab-1")), written)

        vm.selectTab("tab-2")
        assertEquals("tab-2", vm.activeTerminalTabId)
        assertEquals("tab-2", vm.openNewTab().sessionId)

        vm.closeTab("tab-2")
        assertEquals("tab-2", closedTabId)
    }
}
