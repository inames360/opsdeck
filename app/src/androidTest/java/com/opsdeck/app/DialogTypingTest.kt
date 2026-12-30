package com.opsdeck.app

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.model.SshSnippetStore
import com.opsdeck.app.ui.components.FleetSnippetsCard
import com.opsdeck.app.ui.screens.ActionsScreen
import com.opsdeck.app.ui.theme.OpsDeckTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

/** Dialogs with a text field: only a real Android gets idle while one is open. */
class DialogTypingTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private fun removeOwnCommands() {
        val context = composeRule.activity
        SshSnippetStore.loadCustom(context).filter { it.name == "My task" }.forEach { SshSnippetStore.deleteCustom(context, it.id) }
    }

    @After
    fun tearDown() = removeOwnCommands()

    @Test
    fun anOwnCommandCanBeTypedAndAsksBeforeItRuns() {
        removeOwnCommands()
        val node = FleetNode(hostname = "edge-1", status = "online")
        val ran = mutableListOf<String>()
        composeRule.setContent {
            OpsDeckTheme { FleetSnippetsCard(selectedNode = node, allNodes = listOf(node), isBusy = false, onRunSnippet = { _, s -> ran += s.command }) }
        }
        composeRule.onNodeWithText("Add command").performClick()
        composeRule.onNodeWithText("Add").assertIsNotEnabled()
        composeRule.onNode(hasText("Name") and hasSetTextAction()).performTextInput("My task")
        composeRule.onNode(hasText("Command") and hasSetTextAction()).performTextInput("rm notes")
        composeRule.onNodeWithText("Add").performClick()
        composeRule.onNodeWithText("My task").performClick()
        assertEquals("asks first", emptyList<String>(), ran)
        composeRule.onNodeWithText("Run").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf("rm notes"), ran)
    }

    @Test
    fun withoutANodeConnectAsksForAHost() {
        composeRule.setContent { OpsDeckTheme { ActionsScreen(nodes = emptyList()) } }
        composeRule.onNodeWithText("Connect").performClick()
        composeRule.onNodeWithText("Connect to another host").assertExists()
    }
}
