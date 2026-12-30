package com.opsdeck.app.model

import org.junit.Assert.assertEquals
import org.junit.Test

class TerminalEmulatorTest {

    @Test
    fun `application cursor mode follows DECCKM and nothing else`() {
        val term = TerminalEmulator(20, 2)
        assertEquals(false, term.applicationCursorKeys)
        term.append("\u001B[1h\u001B[?2004h\u001B[?25l")
        assertEquals(false, term.applicationCursorKeys)
        term.append("\u001B[?1")
        term.append("h")
        assertEquals(true, term.applicationCursorKeys)
        term.append("\u001B[1l\u001B[?25h")
        term.clear()
        assertEquals("clearing the local screen must not change the live program's key mode", true, term.applicationCursorKeys)
        term.append("\u001B[?1l")
        assertEquals(false, term.applicationCursorKeys)
        term.append("\u001B[?1;2004h")
        assertEquals(true, term.applicationCursorKeys)
        term.resetInputModes()
        assertEquals(false, term.applicationCursorKeys)
    }

    @Test
    fun `charset designation sequences are not printed`() {
        val term = TerminalEmulator(20, 2)

        // `tput sgr0` emits ESC ( B ESC [ m; the "B" used to leak into the output
        term.append("\u001B(B\u001B[mok")

        assertEquals("ok", term.render().text.lines().first().trimEnd())
    }

    @Test
    fun `plain text and colors still render`() {
        val term = TerminalEmulator(20, 2)

        term.append("\u001B[01;34mdir\u001B[0m file")

        assertEquals("dir file", term.render().text.lines().first().trimEnd())
    }

    @Test
    fun `resize dynamically scales grid dimensions to tablet 120x36 while preserving visible text`() {
        val term = TerminalEmulator(80, 24)
        term.append("hello world\r\nsecond row")

        term.resize(120, 36)
        assertEquals(120, term.columns)
        assertEquals(36, term.rows)
        val lines = term.render().text.lines()
        assertEquals(36, lines.size)
        assertEquals("hello world", lines[0].trimEnd())
        assertEquals("second row", lines[1].trimEnd())
    }

    @Test
    fun `a smaller screen keeps the newest lines and the line being typed`() {
        val term = TerminalEmulator(80, 36)
        term.append((1..35).joinToString("") { "line $it\r\n" } + "\u001B7$ ")
        term.resize(80, 24)
        assertEquals((13..35).map { "line $it" } + "$", term.lines())
        assertEquals(23, term.cursorRow)
        term.append("ls\u001B8>")
        assertEquals("the saved cursor moves with its line", "> ls", term.lines()[23])
    }

    @Test
    fun `empty lines below the cursor go before the lines above it`() {
        val term = TerminalEmulator(80, 36)
        term.append((1..5).joinToString("") { "line $it\r\n" } + "$ ")
        term.resize(80, 24)
        assertEquals((1..5).map { "line $it" } + "$", term.lines().take(6))
        assertEquals(5, term.cursorRow)
        term.resize(80, 3)
        assertEquals(listOf("line 4", "line 5", "$"), term.lines())
    }

    @Test
    fun `a full-screen program is known by the alternate screen`() {
        val term = TerminalEmulator(20, 4)
        assertEquals(false, term.isAlternateScreen)
        term.append("\u001B[1049h\u001B[?25l")
        assertEquals(false, term.isAlternateScreen)
        term.append("\u001B[?1049h")
        assertEquals(true, term.isAlternateScreen)
        term.clear()
        assertEquals("clearing the picture does not end the program", true, term.isAlternateScreen)
        term.append("\u001B[?1049l")
        assertEquals(false, term.isAlternateScreen)
        term.append("\u001B[?47h")
        term.resetInputModes()
        assertEquals(false, term.isAlternateScreen)
    }

    private fun TerminalEmulator.lines() = render().text.lines().map { it.trimEnd() }

    @Test
    fun `the line shows the command that enter runs after going through the history`() {
        val term = TerminalEmulator(40, 4)
        // What bash sends to an xterm for: echo rm -rf /tmp/old-build, then back to echo rm /tmp/old
        term.append("$ echo rm -rf /tmp/old-build")
        term.append("\r\u001B[10C\u001B[4P")
        assertEquals("$ echo rm /tmp/old-build", term.lines()[0])
        term.append("\r\u001B[18C\u001B[K")
        assertEquals("$ echo rm /tmp/old", term.lines()[0])
        // Typing in the middle of a line
        term.append("\r\u001B[7C\u001B[3@ls ")
        assertEquals("$ echo ls rm /tmp/old", term.lines()[0])
    }

    @Test
    fun `an editor scrolls only its own lines`() {
        val term = TerminalEmulator(20, 5)
        term.append("title\r\none\r\ntwo\r\nthree\r\nstatus")
        term.append("\u001B[2;4r\u001B[4;1H\nfour")
        assertEquals(listOf("title", "two", "three", "four", "status"), term.lines())
        term.append("\u001B[2;1H\u001BMtop")
        assertEquals(listOf("title", "top", "two", "three", "status"), term.lines())
        term.append("\u001B[3;1H\u001B[M")
        assertEquals(listOf("title", "top", "three", "", "status"), term.lines())
        term.append("\u001B[L\u001B[5;1Hdone\u001B[K\u001B[2d\u001B[4GX")
        assertEquals(listOf("title", "topX", "", "three", "done"), term.lines())
        term.append("\u001B[r\u001B[5;1H\r\nend")
        assertEquals(listOf("topX", "", "three", "done", "end"), term.lines())
    }

    @Test
    fun `a full line does not leave an empty one behind`() {
        val term = TerminalEmulator(20, 3)
        term.append("x".repeat(20) + "\r\nnext")
        assertEquals(listOf("x".repeat(20), "next", ""), term.lines())
        term.append("\u001B[3;1H" + "y".repeat(20))
        assertEquals("the last cell must not scroll the screen", "x".repeat(20), term.lines()[0])
        term.append("z")
        assertEquals(listOf("next", "y".repeat(20), "z"), term.lines())
    }

    @Test
    fun `odd sequences never leave the grid`() {
        val term = TerminalEmulator(20, 3)
        val finals = "ABCDEFGHJKLMPSTXZ@`bdfhlmrsu"
        val random = java.util.Random(7)
        repeat(20_000) {
            term.append(
                when (random.nextInt(6)) {
                    0 -> "ab\t"
                    1 -> "\r\n"
                    2 -> "\u001B" + "DEMc78"[random.nextInt(6)]
                    3 -> "\u001B[>4;1m\u001B[<u"
                    else -> "\u001B[${random.nextInt(12_000)};${random.nextInt(30)}" + finals[random.nextInt(finals.length)]
                }
            )
            if (it % 500 == 0) term.resize(20 + random.nextInt(60), 2 + random.nextInt(30))
        }
        assertEquals(term.rows, term.lines().size)
    }
}
