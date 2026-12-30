package com.opsdeck.app.ui

import android.app.Application
import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.core.app.ApplicationProvider
import com.opsdeck.app.model.AppContainer
import com.opsdeck.app.model.CloudflareDnsInfo
import com.opsdeck.app.model.DefaultSftpGateway
import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.model.NodeResources
import com.opsdeck.app.model.NodeService
import com.opsdeck.app.model.SftpDirectoryEntry
import com.opsdeck.app.model.SftpGateway
import com.opsdeck.app.model.SslCertificateInfo
import com.opsdeck.app.ui.components.SftpExplorerSheet
import com.opsdeck.app.ui.components.SftpExplorerViewModel
import com.opsdeck.app.ui.components.SftpFileItem
import com.opsdeck.app.ui.screens.FleetScreen
import com.opsdeck.app.ui.screens.ServicesScreen
import com.opsdeck.app.ui.screens.isNodeNameTaken
import com.opsdeck.app.ui.theme.OpsDeckTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Names that clash, and results that arrive after something else has changed. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp")
class NamesAndSheetsTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val node = FleetNode(hostname = "web", tailscaleIp = "100.64.0.10", publicIp = "192.0.2.10", status = "online")

    private fun filesOf(vararg names: String) = object : SftpGateway by DefaultSftpGateway {
        override suspend fun listFiles(node: FleetNode, remotePath: String, context: Context) = names.map { SftpDirectoryEntry(it, false, 1) }
        override suspend fun readFile(node: FleetNode, remotePath: String, context: Context) = "port=80"
    }

    private fun sftpModel(vararg names: String): SftpExplorerViewModel {
        val app = ApplicationProvider.getApplicationContext<Application>()
        return SftpExplorerViewModel(app, AppContainer(app, sftpGateway = filesOf(*names)))
    }

    @Test
    fun aNodeCanHaveTheNameOfAPartOfThePage() {
        val nodes = listOf("search", "filters").map { node.copy(hostname = it) }
        composeRule.setContent { OpsDeckTheme { FleetScreen(nodes = nodes, onNodeSelect = {}, onCopyIp = {}, onAddHost = {}) } }
        composeRule.onNodeWithText("search").assertExists()
        composeRule.onNodeWithText("filters").assertExists()
    }

    @Test
    fun theServicesPageShowsAnUntrustedCertificate() {
        val nodes = listOf(node.copy(hostname = "checks", services = listOf(NodeService("xray", "", "ACTIVE", 443, ""))))
        val certs = listOf(true, false).mapIndexed { i, trusted -> SslCertificateInfo("$i.example.com", "CA", 0L, 0L, remainingDays = 80, isTrustedChain = trusted) }
        composeRule.setContent { OpsDeckTheme { ServicesScreen(nodes = nodes, sslCerts = certs) } }
        composeRule.onNodeWithText("1 of 2 not trusted").assertExists()
        composeRule.onNodeWithText("checks").assertExists()
    }

    @Test
    fun filesWhoseNamesDecodeToTheSameTextAreListed() {
        val model = sftpModel("\uFFFD\uFFFD.txt", "\uFFFD\uFFFD.txt")
        composeRule.setContent { OpsDeckTheme { SftpExplorerSheet(node = node, onDismiss = {}, sftpViewModel = model) } }
        composeRule.waitForIdle()
        assertEquals(2, composeRule.onAllNodesWithText("\uFFFD\uFFFD.txt").fetchSemanticsNodes().size)
    }

    @Test
    fun keepingTheEditsBringsTheSheetBack() {
        val model = sftpModel("app.conf")
        composeRule.setContent { OpsDeckTheme { SftpExplorerSheet(node = node, onDismiss = {}, sftpViewModel = model) } }
        composeRule.waitForIdle()
        composeRule.runOnUiThread { model.openFileForEdit(node, SftpFileItem("app.conf", "/app.conf", "1 B", false, 1), {}, {}, {}) }
        composeRule.waitForIdle()
        composeRule.runOnUiThread { model.updateFileContent("port=81") }
        composeRule.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.Dismiss)).onFirst().performSemanticsAction(SemanticsActions.Dismiss)
        composeRule.onNodeWithText("Discard unsaved edits?").assertExists()
        composeRule.onAllNodesWithText("Cancel").onLast().performClick()
        composeRule.waitForIdle()
        assertTrue(composeRule.onAllNodesWithText("Discard unsaved edits?").fetchSemanticsNodes().isEmpty())
        assertEquals("port=81", model.uiState.value.fileContent)
        composeRule.onNodeWithText("Edit file").assertIsDisplayed()
    }

    @Test
    fun aNameInUseIsRefused() {
        val names = listOf("web", "db")
        assertTrue(isNodeNameTaken("WEB", null, names))
        assertTrue(isNodeNameTaken("db", "web", names))
        assertFalse("its own name", isNodeNameTaken("Web", "web", names))
        assertFalse(isNodeNameTaken("cache", "web", names))
    }

    @Test
    fun aLateCheckDoesNotBringBackTheOldAddress() {
        val moved = node.copy(publicIp = "192.0.2.99", resources = NodeResources(probedAtMs = 50L))
        val state = FleetUiState(nodes = listOf(moved))
        val late = node.copy(resources = NodeResources(probedAtMs = 100L))
        assertSame(state, FleetStateReducer.withNodeTelemetry(state, late))
        val fresh = moved.copy(status = "offline", notes = "old note", resources = NodeResources(probedAtMs = 100L))
        val after = FleetStateReducer.withNodeTelemetry(FleetUiState(nodes = listOf(moved.copy(notes = "new note"))), fresh).nodes.single()
        assertEquals("offline" to "new note", after.status to after.notes)
        assertEquals(100L, after.resources.probedAtMs)
        assertSame(state, FleetStateReducer.withNodeTelemetry(state, node.copy(hostname = "gone")))
    }

    @Test
    fun aChangedDnsRecordIsSavedWithoutACheck() {
        val model = FleetViewModel(ApplicationProvider.getApplicationContext())
        val saved = node.copy(cloudflareDns = CloudflareDnsInfo("match", "a.example.com", "192.0.2.10"))
        fun edited(record: String) = model.mergePreservedTelemetry(saved, node.copy(status = "unprobed", cloudflareDns = CloudflareDnsInfo("direct-ip", record))).cloudflareDns
        assertEquals("b.example.com", edited("b.example.com").record)
        assertEquals("match", edited("A.example.com").status)
    }
}
