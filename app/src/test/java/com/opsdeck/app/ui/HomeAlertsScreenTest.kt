package com.opsdeck.app.ui

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.opsdeck.app.model.AlertSeverity
import com.opsdeck.app.model.AppContainer
import com.opsdeck.app.model.CloudflareDnsInfo
import com.opsdeck.app.model.DefaultFleetRepositoryGateway
import com.opsdeck.app.model.FleetAlert
import com.opsdeck.app.model.FleetMetricsHistory
import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.model.FleetRepositoryGateway
import com.opsdeck.app.ui.components.HealthAlertsSheet
import com.opsdeck.app.ui.components.QuickFixState
import com.opsdeck.app.ui.components.SslCertificateSheet
import com.opsdeck.app.ui.theme.OpsDeckTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The Alerts sheet and what its buttons do. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w400dp-h2400dp")
class HomeAlertsScreenTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val app: Application get() = composeRule.activity.application

    private val dnsAlert = FleetAlert("dns_edge-1", "edge-1", "Cloudflare DNS Misconfiguration", "Wrong", AlertSeverity.WARNING, quickFixAction = "Sync DNS")

    @Before
    fun setUp() = AppContainer.resetForTests()

    @After
    fun tearDown() = AppContainer.resetForTests()

    private fun node(host: String) = FleetNode(
        hostname = host,
        publicIp = "192.0.2.1",
        status = "online",
        cloudflareDns = CloudflareDnsInfo(status = "mismatch (192.0.2.9)", record = "$host.example.com")
    )

    @Test
    fun correctingTheDnsRecordAsksFirst() {
        val ran = mutableListOf<String>()
        composeRule.setContent {
            OpsDeckTheme {
                HealthAlertsSheet(
                    healthScore = 90, alerts = listOf(dnsAlert), onDismiss = {}, onDismissAlert = {}, onClearAllAlerts = {},
                    onExecuteQuickFix = { ran += it.quickFixAction; "done" }
                )
            }
        }
        composeRule.onNode(hasText("Correct DNS") and hasClickAction()).performClick()
        composeRule.onNodeWithText("Correct the DNS record of edge-1?").assertExists()
        assertTrue(ran.isEmpty())
        composeRule.onNodeWithText("Correct").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf("Sync DNS"), ran)
    }

    @Test
    fun aResultThatComesAfterTheSheetWasClosedIsToldElsewhere() {
        val end = CompletableDeferred<String>()
        val told = mutableListOf<String>()
        val state = QuickFixState()
        val scope = CoroutineScope(Dispatchers.Unconfined)
        var isOpen by mutableStateOf(true)
        composeRule.setContent {
            OpsDeckTheme {
                if (isOpen) HealthAlertsSheet(
                    healthScore = 90,
                    alerts = listOf(FleetAlert("a1", "edge-1", "Low Available Memory", "Full", AlertSeverity.WARNING, quickFixAction = "Clear Cache")),
                    onDismiss = {}, onDismissAlert = {}, onClearAllAlerts = {},
                    onExecuteQuickFix = { end.await() },
                    actionScope = scope,
                    quickFixState = state,
                    onResultWhenClosed = { told += it }
                )
            }
        }
        composeRule.onNode(hasText("Clear cache") and hasClickAction()).performClick()
        composeRule.waitForIdle()
        assertTrue(state.runningIncidentId != null)
        isOpen = false
        composeRule.waitForIdle()
        end.complete("Cleared")
        composeRule.waitForIdle()
        assertEquals(listOf("Cleared"), told)
        assertNull(state.runningIncidentId)
        assertNull(state.output)
    }

    @Test
    fun onlyTheNodeOfTheAlertGetsItsRecordCorrected() {
        val sent = mutableListOf<String>()
        val repo = object : FleetRepositoryGateway by DefaultFleetRepositoryGateway {
            override suspend fun verifyAndSyncDns(nodes: List<FleetNode>, allNodes: List<FleetNode>, onProblem: (String) -> Unit): List<FleetNode> {
                sent += nodes.map { it.hostname }
                assertEquals("a name of two nodes is only seen among all of them", listOf("edge-1", "edge-2"), allNodes.map { it.hostname })
                return nodes.map { it.copy(cloudflareDns = it.cloudflareDns.copy(status = "match")) }
            }
        }
        val container = AppContainer(app, fleetRepository = repo)
        AppContainer.setForTests(container)
        val nodes = listOf(node("edge-1"), node("edge-2"))
        container.fleetStore.update { nodes }
        runBlocking {
            IncidentQuickFixRunner.execute(
                alert = dnsAlert, target = nodes[0], context = app, currentNodes = { nodes },
                onOpenNode = {}, onOpenSsl = {}, onUpdateNode = {}, onDismissAlert = {}, onOpenTerminal = {}
            )
        }
        assertEquals(listOf("edge-1"), sent)
        assertEquals(listOf(true, false), container.fleetStore.current().map { it.cloudflareDns.isVerifiedMatch })
    }

    @Test
    fun aMutedAlertCountsOnce() {
        val holder = FleetConsoleStateHolder(AppContainer.get(app).securityPreferences)
        holder.muteIncidentPermanently("edge-1|Node Disconnected")
        holder.muteIncidentPermanently("offline_edge-1")
        assertEquals(1, holder.mutedIncidentCount)
        holder.unmuteAllPermanent()
        assertEquals(0, holder.mutedIncidentCount)
        assertTrue(holder.dismissedAlertIds.isEmpty())
    }

    @Test
    fun theHistoryOfASingleNodeIsShown() {
        FleetMetricsHistory.record(app, listOf(node("only-one")), nowMs = 7_777_000L)
        try {
            assertTrue(FleetMetricsHistory.fleetSeries(app, nodeCount = 1).any { it.timestampMs == 7_777_000L })
            assertTrue(FleetMetricsHistory.fleetSeries(app, nodeCount = 2).none { it.timestampMs == 7_777_000L })
        } finally {
            FleetMetricsHistory.removeHost(app, "only-one")
        }
    }

    @Test
    fun withoutADomainTheCertificatePageSaysWhatIsMissing() {
        composeRule.setContent { OpsDeckTheme { SslCertificateSheet(sslCerts = emptyList(), onDismiss = {}, hasDomains = false) } }
        composeRule.onNodeWithText("No domain to check").assertExists()
        composeRule.onNodeWithText("Check now").assertDoesNotExist()
    }
}
