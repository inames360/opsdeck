package com.opsdeck.app.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

private const val ESC = "\u001B"

/** Lines that leave the top of the terminal stay readable. */
class TerminalScrollBackTest {

    private fun numbered(range: IntRange) = range.joinToString("") { "line $it\r\n" }

    private fun TerminalEmulator.all() = savedLines() + screenLines()

    @Test
    fun `lines that leave the top are kept in order`() {
        val term = TerminalEmulator(20, 4)
        term.append(numbered(1..10) + "$ ")
        assertEquals((1..7).map { "line $it" }, term.savedLines())
        assertEquals(listOf("line 8", "line 9", "line 10", "$"), term.screenLines())
    }

    @Test
    fun `a line keeps its number and its object while it moves out`() {
        val term = TerminalEmulator(20, 3)
        term.append("first\r\nsecond\r\n")
        val before = term.frame()
        term.append("third\r\nfourth\r\n")
        val after = term.frame()
        assertEquals(before.firstLine, after.firstLine)
        assertSame("not drawn again", before[0], after[0])
        assertSame(before[1], after[1])
        assertEquals(listOf("first", "second"), term.savedLines())
    }

    @Test
    fun `only the last lines are kept and the numbers go on`() {
        val limit = TerminalEmulator.MAX_SAVED_LINES
        val term = TerminalEmulator(20, 2)
        term.append(numbered(1..limit + 50))
        val frame = term.frame()
        assertEquals(limit, frame.screenStart)
        assertEquals("line 50", frame[0].text)
        assertEquals("49 lines were dropped before it", 49L, frame.firstLine)
        assertEquals("a dropped line leaves its reader at the oldest one", 49L, frame.placeOf(3L))
        assertEquals(700L, frame.placeOf(700L))
    }

    @Test
    fun `plain lines take a text and nothing else`() {
        val term = TerminalEmulator(120, 2)
        term.append("plain   \r\n$ESC[31mred$ESC[0m\r\n\r\n\r\n")
        val frame = term.frame()
        assertEquals("plain", frame[0].text)
        assertEquals(TerminalStyle.PLAIN, frame[0].styleAt(0))
        assertEquals("red", frame[1].text)
        assertNotEquals(TerminalStyle.PLAIN, frame[1].styleAt(2))
        assertSame(TerminalLine.EMPTY, frame[2])
    }

    @Test
    fun `lines that scroll below the top of the screen are not kept`() {
        val term = TerminalEmulator(20, 5)
        term.append("title\r\none\r\ntwo\r\nthree\r\nstatus$ESC[2;4r$ESC[4;1H\nfour\nfive")
        assertEquals(emptyList<String>(), term.savedLines())
        // The top of the screen scrolls, the last line stands still: apt shows its progress like this
        term.append("$ESC[1;4r$ESC[4;1H\nsix")
        assertEquals(listOf("title"), term.savedLines())
        assertEquals("status", term.screenLines().last())
        term.append("$ESC[r$ESC[H$ESC[M")
        assertEquals("deleted, not scrolled out", listOf("title"), term.savedLines())
    }

    @Test
    fun `the alternate screen is not kept and gives the normal one back`() {
        val term = TerminalEmulator(20, 4)
        term.append(numbered(1..5) + "$ less log")
        val before = term.all()
        term.append("$ESC[?1049h$ESC[H" + (1..30).joinToString("\r\n") { "page $it" })
        val frame = term.frame()
        assertTrue(frame.isAlternateScreen)
        assertEquals("only the program is shown", 4, frame.size)
        assertNull("a line read before is not on it", frame.placeOf(1L))
        term.append("$ESC[?1049l")
        assertEquals(before, term.all())
        assertEquals("the cursor is back too", "$ less log", term.cursorLineText())
    }

    @Test
    fun `a connection lost inside a program keeps its last picture and all lines before it`() {
        val term = TerminalEmulator(20, 4)
        term.append(numbered(1..5) + "$ tmux")
        term.append("$ESC[?1049h$ESC[H$ESC[7mpane")
        term.resetInputModes()
        term.append("\r\n[Lost]")
        assertEquals((1..5).map { "line $it" } + "$ tmux", term.savedLines())
        assertEquals(listOf("pane", "[Lost]", "", ""), term.screenLines())
        assertEquals("the colours of the program end with it", TerminalStyle.PLAIN, term.frame().let { it[it.screenStart + 1].styleAt(0) })
    }

    @Test
    fun `clear with erase saved lines empties everything`() {
        val term = TerminalEmulator(20, 3)
        term.append(numbered(1..9))
        // What the command clear sends
        term.append("$ESC[H$ESC[2J$ESC[3J$ ")
        assertEquals(emptyList<String>(), term.savedLines())
        assertEquals(listOf("$", "", ""), term.screenLines())
        assertNull("nothing older to stay at", term.frame().placeOf(0L))
        term.append("\r\n" + numbered(1..4))
        assertEquals(listOf("$", "line 1", "line 2"), term.savedLines())
    }

    @Test
    fun `erasing the screen alone keeps the saved lines`() {
        val term = TerminalEmulator(20, 3)
        term.append(numbered(1..5) + "$ESC[H$ESC[2J")
        assertEquals((1..3).map { "line $it" }, term.savedLines())
        term.clear()
        assertEquals(emptyList<String>(), term.savedLines())
    }

    @Test
    fun `resizing neither loses nor repeats a line`() {
        val term = TerminalEmulator(80, 24)
        val lines = (1..40).map { "line $it" }
        term.append(lines.joinToString("\r\n"))
        listOf(100 to 30, 120 to 36, 80 to 24, 80 to 10, 120 to 36, 40 to 12).forEach { (columns, rows) ->
            term.resize(columns, rows)
            assertEquals("$columns x $rows", lines, term.all().filter { it.isNotEmpty() })
        }
        assertEquals("line 40", term.cursorLineText())
    }

    @Test
    fun `resizing keeps lines below the cursor too`() {
        val term = TerminalEmulator(40, 10)
        term.append((1..10).joinToString("\r\n") { "line $it" } + "$ESC[6;1H")
        term.resize(40, 6)
        assertEquals((1..10).map { "line $it" }, term.all())
        assertEquals("line 6", term.cursorLineText())
    }

    @Test
    fun `resizing while a program fills the screen keeps the lines behind it`() {
        val term = TerminalEmulator(80, 24)
        val lines = (1..30).map { "line $it" }
        term.append(lines.joinToString("\r\n") + "$ESC[?1049h$ESC[Hvim")
        term.resize(120, 36)
        term.resize(80, 12)
        assertEquals("vim", term.screenLines().first())
        term.append("$ESC[?1049l")
        assertEquals(lines, term.all().filter { it.isNotEmpty() })
        assertEquals("line 30", term.cursorLineText())
    }

    @Test
    fun `saved lines keep their full width on a narrower screen`() {
        val term = TerminalEmulator(120, 4)
        term.append("x".repeat(110) + "\r\n" + numbered(1..6))
        term.resize(80, 4)
        val frame = term.frame()
        assertEquals(110, frame[0].text.length)
        assertEquals("the view has to be this wide", 110, frame.columns)
    }

    @Test
    fun `chinese text counts as two cells for the width of the view`() {
        val term = TerminalEmulator(20, 2)
        term.append("中".repeat(20))
        assertEquals("中".repeat(20), term.screenLines().first())
        assertEquals(40, term.frame().columns)
    }
}
