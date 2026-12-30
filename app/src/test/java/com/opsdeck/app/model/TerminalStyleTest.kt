package com.opsdeck.app.model

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import com.opsdeck.app.ui.terminal.readable
import com.opsdeck.app.ui.terminal.toAnnotatedString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private const val ESC = "\u001B"

/** Colours and attributes, from the escape code to what is drawn. */
class TerminalStyleTest {

    private fun styleOf(codes: String): Long = TerminalEmulator(40, 2).run {
        append("$ESC[${codes}mx")
        frame()[0].styleAt(0)
    }

    private fun spanOf(codes: String): SpanStyle? = TerminalEmulator(40, 2).run {
        append("$ESC[${codes}mx")
        frame()[0].toAnnotatedString().spanStyles.firstOrNull()?.item
    }

    @Test
    fun `the three kinds of colour are told apart`() {
        assertEquals(1, TerminalStyle.tableIndex(TerminalStyle.foreground(styleOf("31"))))
        assertEquals(9, TerminalStyle.tableIndex(TerminalStyle.foreground(styleOf("91"))))
        assertEquals(208, TerminalStyle.tableIndex(TerminalStyle.foreground(styleOf("38;5;208"))))
        assertEquals(12, TerminalStyle.tableIndex(TerminalStyle.background(styleOf("104"))))
        assertEquals(0xFF8000, TerminalStyle.rgbValue(TerminalStyle.background(styleOf("48;2;255;128;0"))))
        assertEquals("black is a colour, not the default", 0, TerminalStyle.rgbValue(TerminalStyle.foreground(styleOf("38;2;0;0;0"))))
        assertEquals(TerminalStyle.DEFAULT_COLOR, TerminalStyle.foreground(styleOf("44")))
    }

    @Test
    fun `colons keep the parts of one colour together`() {
        assertEquals(styleOf("38;5;208"), styleOf("38:5:208"))
        assertEquals(styleOf("38;2;1;2;3"), styleOf("38:2:1:2:3"))
        assertEquals("with the empty place for a colour space", styleOf("38;2;1;2;3"), styleOf("38:2::1:2:3"))
        assertEquals("a wavy underline", styleOf("4;31"), styleOf("4:3;31"))
        assertEquals(styleOf("31"), styleOf("4;31;4:0"))
    }

    @Test
    fun `the operands of a colour are not read as styles`() {
        assertEquals("1, 4 and 7 are parts of the colour", styleOf("38;2;1;4;7"), styleOf("38;2;1;4;7") and (TerminalStyle.BOLD or TerminalStyle.UNDERLINE or TerminalStyle.INVERSE).inv())
        assertEquals("cut off", TerminalStyle.PLAIN, styleOf("38;5"))
        assertEquals("not in the table", TerminalStyle.PLAIN, styleOf("38;5;999"))
    }

    @Test
    fun `reset codes end what they name`() {
        assertEquals(TerminalStyle.PLAIN, styleOf("1;4;7;31;42;0"))
        assertEquals(TerminalStyle.PLAIN, styleOf("1;4;7;31;42;22;24;27;39;49"))
        assertEquals(styleOf("31"), styleOf("1;31;44;22;49"))
        val term = TerminalEmulator(20, 2)
        term.append("$ESC[1;31m$ESC[mx")
        assertEquals(TerminalStyle.PLAIN, term.frame()[0].styleAt(0))
    }

    @Test
    fun `keyboard settings are no style`() {
        val term = TerminalEmulator(20, 2)
        // vim: modifyOtherKeys
        term.append("$ESC[>4;2m$ESC[?4mx")
        assertEquals(TerminalStyle.PLAIN, term.frame()[0].styleAt(0))
    }

    @Test
    fun `inverse swaps text and background, also for the default colours`() {
        val plain = checkNotNull(spanOf("7"))
        assertEquals(Color(0xFF0F172A), plain.color)
        assertEquals(Color(0xFFE2E8F0), plain.background)
        val cyan = checkNotNull(spanOf("30;46"))
        val inverse = checkNotNull(spanOf("36;40;7"))
        assertEquals("the selected line of htop", Color(0xFF06B6D4), cyan.background)
        assertEquals(cyan.background, inverse.background)
        assertEquals(cyan.color, inverse.color)
    }

    @Test
    fun `bold and underline are drawn and plain text needs no span`() {
        val span = checkNotNull(spanOf("1;4"))
        assertEquals(FontWeight.Bold, span.fontWeight)
        assertEquals(TextDecoration.Underline, span.textDecoration)
        assertNull(spanOf("0"))
    }

    @Test
    fun `the table of 256 colours has its cube and its greys`() {
        assertEquals(Color(0xFFFF8700), spanOf("38;5;208")?.color)
        assertEquals(Color(0xFFFFFFFF), spanOf("38;5;231")?.color)
        assertEquals(Color(0xFFEEEEEE), spanOf("38;5;255")?.color)
        assertEquals(Color(0xFF262626), spanOf("48;5;235")?.background)
    }

    @Test
    fun `text never has almost the colour behind it`() {
        assertNotEquals("black on the dark terminal", Color(0xFF000000), spanOf("30")?.color)
        val onWhite = checkNotNull(spanOf("47"))
        assertNotEquals("default text on white", onWhite.background, onWhite.color)
        assertEquals(0xEF4444, readable(0xEF4444, 0x0F172A))
        assertTrue(readable(0xFFFFFF, 0xFFFFFF) < 0xFFFFFF)
        assertEquals("a picture keeps its colours", Color(0xFF101010), spanOf("38;2;16;16;16")?.color)
    }

    @Test
    fun `erasing fills with the background that is set`() {
        val term = TerminalEmulator(20, 2)
        term.append("$ESC[1;44mab$ESC[K")
        val line = term.frame()[0]
        assertEquals("the coloured cells are part of the line", 20, line.text.length)
        assertEquals(4, TerminalStyle.tableIndex(TerminalStyle.background(line.styleAt(19))))
        assertEquals("only the background", 0L, line.styleAt(19) and TerminalStyle.BOLD)
    }
}
