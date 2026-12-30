package com.opsdeck.app.ui

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.opsdeck.app.model.AppContainer
import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.model.IpChange
import com.opsdeck.app.model.NodeMigrationResult
import com.opsdeck.app.model.PendingIpRotation
import com.opsdeck.app.model.PendingIpRotations
import com.opsdeck.app.ui.dashboard.UnfinishedIpChangeCards
import com.opsdeck.app.ui.dashboard.unfinishedIpChanges
import com.opsdeck.app.ui.theme.OpsDeckTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A cloud IP change that Android ended halfway leaves a server without a public IP, so Home has to say it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class UnfinishedIpChangeTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val context: Context get() = composeRule.activity
    private val bravo = FleetNode(hostname = "bravo", publicIp = "192.0.2.1")
    private val byDomain = FleetNode(hostname = "charlie", publicIp = "charlie.example.net")
    private val note = PendingIpRotation("192.0.2.1", "oci", "eu-frankfurt-1", "priv1")

    @After
    fun tearDown() {
        context.getSharedPreferences("opsdeck_pending_ip_rotation", Context.MODE_PRIVATE).edit().clear().commit()
        AppContainer.resetForTests()
    }

    @Test
    fun `a stopped change is found again after a restart, also for a node with a domain`() {
        val notes = PendingIpRotations(context)
        notes.of(byDomain).remember(note.copy(oldIp = "192.0.2.7"))
        notes.remember(note)
        val afterRestart = PendingIpRotations(context).open.value
        assertEquals(listOf("192.0.2.1", "192.0.2.7"), afterRestart.map { it.oldIp })
        assertEquals(listOf("bravo", "charlie"), unfinishedIpChanges(afterRestart, listOf(byDomain, bravo), null).map { it.first.hostname })
        assertEquals("the node was removed", listOf("bravo"), unfinishedIpChanges(afterRestart, listOf(bravo), null).map { it.first.hostname })
    }

    @Test
    fun `no card while the change runs`() {
        val running = IpChange("bravo", "192.0.2.1")
        assertEquals(0, unfinishedIpChanges(listOf(note), listOf(bravo), running).size)
        val failed = running.copy(result = NodeMigrationResult(false, bravo, emptyList(), "quota"))
        assertEquals(1, unfinishedIpChanges(listOf(note), listOf(bravo), failed).size)
    }

    @Test
    fun `the card opens the change of that node and can be dismissed`() {
        AppContainer.get(context).pendingIpRotations.remember(note)
        composeRule.setContent { OpsDeckTheme { UnfinishedIpChangeCards(listOf(bravo)) } }
        composeRule.onNodeWithText("The IP change of bravo is not finished").assertExists()
        composeRule.onNodeWithText("Finish now").performClick()
        composeRule.onNodeWithText("Change the IP of bravo").assertExists()
        composeRule.onNodeWithText("Cancel").performClick()
        composeRule.onNodeWithText("Dismiss").performClick()
        composeRule.onNodeWithText("Dismiss this IP change?").assertExists()
        AppContainer.get(context).pendingIpRotations.forget(note.oldIp)
        composeRule.waitForIdle()
        composeRule.onNodeWithText("The IP change of bravo is not finished").assertDoesNotExist()
        assertNull(AppContainer.get(context).pendingIpRotations.find(note.oldIp))
    }
}
