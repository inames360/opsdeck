package com.opsdeck.app.model

import org.junit.Assert.assertEquals
import org.junit.Test

class TerminalEmulatorTest {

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
}
