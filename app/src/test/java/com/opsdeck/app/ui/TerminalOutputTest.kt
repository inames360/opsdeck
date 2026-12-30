package com.opsdeck.app.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.unit.dp
import com.opsdeck.app.model.PersistentTerminalSession
import com.opsdeck.app.model.SshPool
import com.opsdeck.app.model.TerminalEmulator
import com.opsdeck.app.ui.terminal.TerminalOutput
import com.opsdeck.app.ui.terminal.followPositionPx
import com.opsdeck.app.ui.terminal.readingLineAt
import com.opsdeck.app.ui.theme.OpsDeckTheme
import com.opsdeck.app.ui.theme.ThemeMode
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Runnable
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

private const val ESC = "\u001B"

/** The view of the terminal follows the output, or stays where the user reads. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w400dp-h860dp-xhdpi")
class TerminalOutputTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private object NoWork : CoroutineDispatcher() {
        override fun dispatch(context: CoroutineContext, block: Runnable) = Unit
    }

    private val session = PersistentTerminalSession(SshPool(), "t1", NoWork, Dispatchers.Unconfined)

    private fun print(range: IntRange) {
        // Output that comes faster than one frame is drawn later, by a job that this test does not run
        Thread.sleep(20)
        session.appendOutput(range.joinToString("") { "line $it\r\n" })
        composeRule.waitForIdle()
    }

    private fun show() {
        composeRule.setContent {
            OpsDeckTheme(themeMode = ThemeMode.DARK) {
                TerminalOutput(session, fontSizeSp = 12, modifier = Modifier.fillMaxWidth().height(300.dp))
            }
        }
        composeRule.waitForIdle()
    }

    @Test
    fun theUserReadsOldLinesWhileNewOnesArrive() {
        session.appendOutput((1..200).joinToString("") { "line $it\r\n" })
        show()
        composeRule.onNodeWithText("line 200").assertIsDisplayed()
        composeRule.onNodeWithText("line 100").assertDoesNotExist()
        composeRule.onNodeWithText("Jump to end").assertDoesNotExist()

        composeRule.onRoot().performTouchInput { swipeDown() }
        composeRule.waitForIdle()
        val place = session.readingLine
        assertNotNull(place)
        composeRule.onNodeWithText("line 200").assertDoesNotExist()
        print(201..260)
        assertEquals("new output does not move the view", place, session.readingLine)
        composeRule.onNodeWithText("line ${checkNotNull(place) + 2}").assertIsDisplayed()

        composeRule.onNodeWithText("Jump to end").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("line 260").assertIsDisplayed()
        composeRule.onNodeWithText("Jump to end").assertDoesNotExist()
        print(261..262)
        composeRule.onNodeWithText("line 262").assertIsDisplayed()
    }

    @Test
    fun aProgramThatOpensEndsTheReading() {
        session.appendOutput((1..200).joinToString("") { "line $it\r\n" })
        show()
        composeRule.onRoot().performTouchInput { swipeDown() }
        composeRule.waitForIdle()
        Thread.sleep(20)
        session.appendOutput("$ESC[?1049h$ESC[Hfrom vim")
        composeRule.waitForIdle()
        assertNull(session.readingLine)
        composeRule.onNodeWithText("from vim").assertIsDisplayed()
    }

    @Test
    fun theLineWithTheCursorIsTheLastOneThatShows() {
        val term = TerminalEmulator(80, 24)
        term.append("$ ")
        assertEquals("a new terminal starts at the top", 0, followPositionPx(term.frame(), viewportPx = 200, lineHeightPx = 20))
        term.append("\r\n".repeat(14))
        assertEquals("15 lines, 10 fit", 100, followPositionPx(term.frame(), viewportPx = 200, lineHeightPx = 20))
        term.append("\r\n".repeat(50))
        assertEquals("65 lines", 55 * 20, followPositionPx(term.frame(), viewportPx = 200, lineHeightPx = 20))
        term.append("$ESC[H$ESC[2J$ ")
        assertEquals("a cleared screen shows from its top", term.frame().screenStart * 20, followPositionPx(term.frame(), viewportPx = 200, lineHeightPx = 20))
        assertEquals("everything fits", 0, followPositionPx(term.frame(), viewportPx = 9_000, lineHeightPx = 20))
    }

    @Test
    fun scrollingBackToTheEndFollowsAgain() {
        val term = TerminalEmulator(80, 24)
        term.append((1..100).joinToString("\r\n"))
        val end = 90 * 20
        assertNull(readingLineAt(term.frame(), end, viewportPx = 200, lineHeightPx = 20))
        assertNull("a few pixels are no scrolling", readingLineAt(term.frame(), end - 8, viewportPx = 200, lineHeightPx = 20))
        assertEquals(50L, readingLineAt(term.frame(), 50 * 20 + 7, viewportPx = 200, lineHeightPx = 20))

        val program = TerminalEmulator(80, 24)
        program.append("$ESC[?1049h$ESC[24;1Hkeys$ESC[3;1H")
        assertNull("at the cursor", readingLineAt(program.frame(), 0, viewportPx = 200, lineHeightPx = 20))
        val atKeys = readingLineAt(program.frame(), 14 * 20, viewportPx = 200, lineHeightPx = 20)
        assertEquals("the end of a program is a place of its own", TerminalEmulator.ALTERNATE_SCREEN_LINE + 14, atKeys)
    }
}
