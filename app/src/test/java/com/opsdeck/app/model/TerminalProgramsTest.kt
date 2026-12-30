package com.opsdeck.app.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

private const val ESC = "\u001B"

/** What real programs send to an xterm-256color, shortened. */
class TerminalProgramsTest {

    private val shell = "ops@edge:~$ "

    private fun started(columns: Int = 40, rows: Int = 8) = TerminalEmulator(columns, rows).apply {
        append((1..10).joinToString("") { "old $it\r\n" } + shell)
    }

    private fun TerminalEmulator.lineWith(text: String): TerminalLine = frame().let { frame ->
        (0 until frame.size).map { frame[it] }.first { text in it.text }
    }

    private fun TerminalLine.isInverseAt(text: String) = styleAt(this.text.indexOf(text)) and TerminalStyle.INVERSE != 0L

    private fun TerminalEmulator.assertShellIsBack(command: String) {
        assertFalse(isAlternateScreen)
        assertEquals((1..10).map { "old $it" } + (shell + command), (savedLines() + screenLines()).filter { it.isNotEmpty() })
    }

    @Test
    fun `vim edits a file and gives the shell back`() {
        val term = started()
        term.append("vim a.txt\r\n")
        term.append("$ESC[?1049h$ESC[>4;2m$ESC[?1h$ESC=$ESC[?2004h$ESC[1;8r$ESC[?12h$ESC[?12l$ESC[22;2t$ESC[22;1t")
        term.append("$ESC[27m$ESC[23m$ESC[29m$ESC[m$ESC[H$ESC[2J$ESC[?25l$ESC[8;1H\"a.txt\" 3L, 12B")
        term.append("$ESC[1;1H$ESC[38;5;130m  1 $ESC[m$ESC[1mone$ESC[m\r\n$ESC[38;5;130m  2 $ESC[mtwo\r\n$ESC[38;5;130m  3 $ESC[mthree")
        term.append("$ESC[94m$ESC[4;1H~$ESC[4;2H$ESC[K$ESC[5;1H~$ESC[6;1H~$ESC[7;1H~$ESC[m$ESC[8;23H1,1$ESC[10CAll$ESC[1;5H$ESC[?25h")
        assertTrue(term.applicationCursorKeys)
        assertEquals(listOf("  1 one", "  2 two", "  3 three", "~", "~", "~", "~", "\"a.txt\" 3L, 12B       1,1          All"), term.screenLines())
        assertTrue(term.lineWith("one").styleAt(4) and TerminalStyle.BOLD != 0L)
        assertEquals(130, TerminalStyle.tableIndex(TerminalStyle.foreground(term.lineWith("two").styleAt(2))))
        // Scrolls by one line, then a new line at the end
        term.append("$ESC[?25l$ESC[1;7r$ESC[7;1H\r\n$ESC[1;8r$ESC[7;1H$ESC[94m~$ESC[m$ESC[1;5H$ESC[?25h")
        assertEquals("  2 two", term.screenLines()[0])
        term.append("$ESC[?2004l$ESC[>4;m$ESC[23;2t$ESC[23;1t$ESC[8;1H$ESC[K$ESC[8;1H$ESC[?2004l$ESC[?1l$ESC>$ESC[?1049l$ESC[?25h")
        term.assertShellIsBack("vim a.txt")
        assertFalse(term.applicationCursorKeys)
    }

    @Test
    fun `htop shows its selected line and its keys`() {
        val term = started()
        term.append("htop\r\n$ESC[?1049h$ESC[22;0;0t$ESC[1;8r$ESC(B$ESC[m$ESC[4l$ESC[?7h$ESC[?1h$ESC=$ESC[?25l$ESC[39;49m$ESC[?1000h$ESC[39;49m$ESC(B$ESC[m$ESC[H$ESC[2J")
        term.append("$ESC[2d  $ESC[36m0$ESC[39m$ESC(B$ESC[0;1m[$ESC[32m|||$ESC[25C$ESC[30m2.6%$ESC[39m]$ESC(B$ESC[m")
        term.append("\r$ESC[4d$ESC[30m$ESC[42m    PID USER      CPU% MEM% Command$ESC[K")
        term.append("$ESC[5;1H$ESC[30m$ESC[46m      1 root       0.0  0.3 /sbin/init$ESC[K")
        term.append("$ESC[6;1H$ESC[39;49m$ESC(B$ESC[m    812 $ESC[1m$ESC[30mops        $ESC(B$ESC[m0.7  1.1 sshd$ESC[K")
        term.append("\r$ESC[8d$ESC(B$ESC[mF1$ESC[30m$ESC[46mHelp  $ESC[39;49m$ESC(B$ESC[mF10$ESC[30m$ESC[46mQuit$ESC[39;49m$ESC(B$ESC[m$ESC[K")
        val selected = term.lineWith("/sbin/init")
        assertEquals("the bar goes to the edge of the screen", 40, selected.text.length)
        assertEquals(6, TerminalStyle.tableIndex(TerminalStyle.background(selected.styleAt(39))))
        assertEquals(2, TerminalStyle.tableIndex(TerminalStyle.background(term.lineWith("PID").styleAt(0))))
        assertEquals("F1Help  F10Quit", term.screenLines().last())
        // The next line is selected
        term.append("$ESC[5;1H$ESC[39;49m$ESC(B$ESC[m      1 root       0.0  0.3 /sbin/init$ESC[K$ESC[6;1H$ESC[30m$ESC[46m    812 ops        0.7  1.1 sshd$ESC[K")
        assertEquals(TerminalStyle.PLAIN, term.lineWith("/sbin/init").styleAt(0))
        assertEquals(6, TerminalStyle.tableIndex(TerminalStyle.background(term.lineWith("sshd").styleAt(0))))
        term.append("$ESC[?1000l$ESC[39;49m$ESC(B$ESC[m$ESC[8;1H$ESC[?1049l$ESC[23;0;0t\r$ESC[?1l$ESC>$ESC[?25h")
        term.assertShellIsBack("htop")
    }

    @Test
    fun `nano has an inverse title and key names`() {
        val term = started()
        term.append("nano b.txt\r\n$ESC[?2004h$ESC[?1049h$ESC[22;0;0t$ESC[1;8r$ESC(B$ESC[m$ESC[4l$ESC[?7h$ESC[39;49m$ESC[?1h$ESC=$ESC[?1h$ESC=$ESC[?25l$ESC[39;49m$ESC(B$ESC[m$ESC[H$ESC[2J")
        term.append("$ESC[6;12H$ESC(B$ESC[0;7m[ Read 2 lines ]$ESC(B$ESC[m")
        term.append("$ESC[H$ESC(B$ESC[0;7m  GNU nano 7.2        b.txt             \r$ESC(B$ESC[m$ESC[2dalpha\r$ESC[3dbeta")
        term.append("$ESC[7d$ESC(B$ESC[0;7m^G$ESC(B$ESC[m Help   $ESC(B$ESC[0;7m^O$ESC(B$ESC[m Write Out\r$ESC[8d$ESC(B$ESC[0;7m^X$ESC(B$ESC[m Exit\r$ESC[2d$ESC[?12l$ESC[?25h")
        val title = term.lineWith("GNU nano")
        assertTrue(title.isInverseAt("GNU nano"))
        assertTrue("also where it is empty", title.styleAt(35) and TerminalStyle.INVERSE != 0L)
        val keys = term.lineWith("^G")
        assertTrue(keys.isInverseAt("^G"))
        assertFalse(keys.isInverseAt("Help"))
        assertEquals("alpha", term.cursorLineText())
        term.append("$ESC[8d$ESC[J$ESC[8;1H$ESC[?1049l$ESC[23;0;0t\r$ESC[?1l$ESC>$ESC[?2004l")
        term.assertShellIsBack("nano b.txt")
    }

    @Test
    fun `tmux scrolls its pane above the status line`() {
        val term = started()
        term.append("tmux\r\n$ESC[?1049h$ESC[22;0;0t$ESC(B$ESC[m$ESC[?1l$ESC>$ESC[H$ESC[2J$ESC[?12l$ESC[?25h$ESC[?1000l$ESC[c$ESC[>c$ESC]10;?\u0007")
        term.append("$ESC[1;7r$ESC[H$shell\r\n$ESC[1;8r$ESC[8;1H$ESC[30m$ESC[42m[0] 0:bash*                \"edge\" 23:57 $ESC(B$ESC[m$ESC[1;13H")
        // seq 9 in the pane
        term.append("$ESC[1;7r$ESC[1;1H$shell" + "seq 9" + (1..9).joinToString("") { "\r\n$it" } + "\r\n$shell$ESC[1;8r$ESC[7;13H")
        assertEquals((4..9).map { "$it" } + shell.trimEnd(), term.screenLines().take(7))
        val status = term.lineWith("0:bash*")
        assertEquals(2, TerminalStyle.tableIndex(TerminalStyle.background(status.styleAt(0))))
        assertEquals("the status line stands still", status.text, term.frame().let { it[it.size - 1].text })
        term.append("$ESC[1;8r$ESC[8;1H$ESC[30m$ESC[42m$ESC[K$ESC(B$ESC[m$ESC[?12l$ESC[?25h$ESC[?1049l$ESC[23;0;0t[detached (from session 0)]\r\n")
        assertFalse(term.isAlternateScreen)
        assertEquals("nothing of the pane", (1..10).map { "old $it" }, term.savedLines() + term.screenLines().filter { it.startsWith("old") })
        assertTrue(term.screenLines().contains("[detached (from session 0)]"))
    }

    @Test
    fun `ls shows its colours`() {
        val term = TerminalEmulator(60, 6)
        term.append("${shell}ls\r\n$ESC[0m$ESC[01;34mbin$ESC[0m  $ESC[01;32mrun.sh$ESC[0m  $ESC[30;42mshared$ESC[0m  $ESC[01;36mlink$ESC[0m  notes\r\n$shell")
        val line = term.lineWith("notes")
        assertEquals("bin  run.sh  shared  link  notes", line.text)
        val parts = buildList { line.forEachPart { start, end, style -> if (style != TerminalStyle.PLAIN) add(line.text.substring(start, end)) } }
        assertEquals(listOf("bin", "run.sh", "shared", "link"), parts)
        val bin = line.styleAt(0)
        assertEquals(4, TerminalStyle.tableIndex(TerminalStyle.foreground(bin)))
        assertTrue(bin and TerminalStyle.BOLD != 0L)
        assertEquals(TerminalStyle.PLAIN, line.styleAt(line.text.indexOf("notes")))
    }
}
