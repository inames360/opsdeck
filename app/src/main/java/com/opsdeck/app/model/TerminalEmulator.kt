package com.opsdeck.app.model

/**
 * A lightweight VT100/ANSI terminal. Keeps the screen as cells and follows the escape sequences for cursor, colours and
 * editing, so that interactive programs (nano, htop, vim, bash prompts) look right.
 *
 * Lines that leave the top of the normal screen are kept, [MAX_SAVED_LINES] at most. Programs that fill the whole
 * screen draw on a second one (the alternate screen), from which nothing is kept.
 */
class TerminalEmulator(columns: Int = 80, rows: Int = 24) {
    var columns: Int = columns.coerceIn(20, 240)
        private set
    var rows: Int = rows.coerceIn(2, 120)
        private set

    private class Row(columns: Int) {
        val chars = CharArray(columns) { ' ' }
        val styles = LongArray(columns)
        /** Null after a change, until the next frame needs it. */
        private var drawn: TerminalLine? = null

        fun changed() {
            drawn = null
        }

        fun line(): TerminalLine = drawn ?: TerminalLine.of(chars, styles).also { drawn = it }

        fun blank(from: Int, until: Int, style: Long) {
            chars.fill(' ', from, until)
            styles.fill(style, from, until)
            changed()
        }

        fun resized(columns: Int): Row = Row(columns).also { copy ->
            val count = minOf(columns, chars.size)
            chars.copyInto(copy.chars, endIndex = count)
            styles.copyInto(copy.styles, endIndex = count)
        }
    }

    private class Cursor(val x: Int, val y: Int, val style: Long)

    /** The normal screen, put aside while a program uses the alternate one. */
    private class Aside(val grid: Array<Row>, val cursor: Cursor, val savedCursor: Cursor)

    private var cursorX = 0
    @Volatile
    private var cursorY = 0

    /** The last column was written; the next character goes to the next line, but nothing moves until it comes. */
    private var wrapPending = false
    /** Lines that scroll (`ESC [ top ; bottom r`), both included. nano, vim and tmux keep their status line outside. */
    private var scrollTop = 0
    private var scrollBottom = this.rows - 1
    /** `ESC 7`. */
    private var savedCursor = Cursor(0, 0, TerminalStyle.PLAIN)
    private var style = TerminalStyle.PLAIN
    private var lastPrinted = ' '

    /** Row of the screen with the cursor. */
    val cursorRow: Int get() = cursorY

    private var grid = blankGrid()
    @Volatile
    private var aside: Aside? = null

    private val saved = ArrayDeque<TerminalLine>()
    /** A copy for the frames; null after a change. */
    private var savedCopy: List<TerminalLine>? = null
    private var savedWidth = 0
    /** Number of the first line of the screen. Only grows, so no two lines ever have the same number. */
    private var screenLine = 0L

    private var state = State.NORMAL
    private val params = ArrayList<Int>(8)
    /** Bit n is set when parameter n ended with a colon, which ties the next one to it: `38:5:208`. */
    private var colons = 0
    private var currentParam = 0
    private var hasDigitInParam = false
    private var oscLength = 0
    private var csiLength = 0
    private var isDecPrivate = false
    /** `ESC [ > ...` and the like mean something else than the same letter without the extra byte. */
    private var hasCsiPrefix = false

    /** DECCKM (`ESC [ ? 1 h`): full-screen programs turn this on and then expect `ESC O A` arrow keys. */
    @Volatile
    var applicationCursorKeys = false
        private set

    /** The alternate screen (`ESC [ ? 1049 h`): vim, less, htop and tmux turn this on while they fill the whole screen. */
    val isAlternateScreen: Boolean get() = aside != null

    enum class State { NORMAL, ESCAPE, CSI, OSC, CHARSET }

    private fun blankGrid(): Array<Row> = Array(rows) { Row(columns) }

    /**
     * Changes the size of the screen, for example from 80x24 to 120x36. When the lines no longer fit, empty ones below
     * the text go first, then the oldest at the top, which are kept like lines that scrolled out.
     */
    @Synchronized
    fun resize(newColumns: Int, newRows: Int) {
        val targetCols = newColumns.coerceIn(20, 240)
        val targetRows = newRows.coerceIn(2, 120)
        if (targetCols == columns && targetRows == rows) return

        aside?.let { normal ->
            val dropped = linesToDrop(normal.grid, normal.cursor.y, targetRows)
            keepLines(normal.grid, dropped)
            aside = Aside(resized(normal.grid, dropped, targetCols, targetRows), normal.cursor.movedUp(dropped), normal.savedCursor.movedUp(dropped))
        }
        val dropped = linesToDrop(grid, cursorY, targetRows)
        if (aside == null) keepLines(grid, dropped)
        grid = resized(grid, dropped, targetCols, targetRows)
        columns = targetCols
        rows = targetRows
        moveTo(cursorY - dropped, cursorX)
        savedCursor = savedCursor.movedUp(dropped)
        resetMargins()
    }

    private fun Cursor.movedUp(lines: Int) = Cursor(x, maxOf(0, y - lines), style)

    /** The line with the cursor always stays. */
    private fun linesToDrop(from: Array<Row>, cursorRow: Int, targetRows: Int): Int {
        val lastUsed = maxOf(cursorRow, from.indexOfLast { it.line().text.isNotEmpty() })
        return (lastUsed - (targetRows - 1)).coerceIn(0, cursorRow)
    }

    private fun resized(from: Array<Row>, dropped: Int, targetCols: Int, targetRows: Int): Array<Row> = Array(targetRows) { r ->
        val row = from.getOrNull(r + dropped)
        when {
            row == null -> Row(targetCols)
            row.chars.size == targetCols -> row
            else -> row.resized(targetCols)
        }
    }

    private fun keepLines(from: Array<Row>, count: Int) {
        for (r in 0 until count) keepLine(from[r])
    }

    private fun keepLine(row: Row) {
        saved.addLast(row.line())
        if (saved.size > MAX_SAVED_LINES) saved.removeFirst()
        savedCopy = null
        screenLine++
    }

    private fun forgetSavedLines() {
        saved.clear()
        savedCopy = null
    }

    private fun resetMargins() {
        scrollTop = 0
        scrollBottom = rows - 1
    }

    /**
     * A new shell always starts with normal cursor keys and scrolls the whole screen. When the connection ended inside
     * vim or tmux, its last picture stays and the lines before it join the saved ones.
     */
    @Synchronized
    fun resetInputModes() {
        applicationCursorKeys = false
        wrapPending = false
        style = TerminalStyle.PLAIN
        state = State.NORMAL
        resetMargins()
        aside?.let { normal ->
            aside = null
            keepLines(normal.grid, maxOf(normal.cursor.y, normal.grid.indexOfLast { it.line().text.isNotEmpty() }) + 1)
        }
    }

    private fun enterAlternateScreen() {
        if (aside != null) return
        aside = Aside(grid, Cursor(cursorX, cursorY, style), savedCursor)
        grid = blankGrid()
        wrapPending = false
        resetMargins()
    }

    private fun leaveAlternateScreen() {
        val normal = aside ?: return
        aside = null
        grid = normal.grid
        savedCursor = normal.savedCursor
        moveTo(normal.cursor.y, normal.cursor.x)
        style = normal.cursor.style
        resetMargins()
    }

    @Synchronized
    fun append(text: String) {
        for (c in text) {
            when (state) {
                State.NORMAL -> control(c)
                State.ESCAPE -> escape(c)
                // The byte that names the character set must not be printed
                State.CHARSET -> state = State.NORMAL
                State.OSC -> osc(c)
                State.CSI -> csi(c)
            }
        }
    }

    private fun control(c: Char) {
        when (c) {
            '\u001B' -> state = State.ESCAPE
            '\r' -> moveTo(cursorY, 0)
            '\n' -> lineFeed()
            '\b' -> moveTo(cursorY, cursorX - 1)
            '\t' -> moveTo(cursorY, (cursorX + 8) / 8 * 8)
            else -> if (c.code >= 32) printChar(c)
        }
    }

    private fun escape(c: Char) {
        when (c) {
            '[' -> {
                state = State.CSI
                params.clear()
                colons = 0
                currentParam = 0
                hasDigitInParam = false
                csiLength = 0
                isDecPrivate = false
                hasCsiPrefix = false
            }
            ']' -> {
                state = State.OSC
                oscLength = 0
            }
            // ESC ( B / ESC ) 0 etc. choose a character set
            '(', ')', '*', '+', '%', '#', ' ' -> state = State.CHARSET
            else -> {
                state = State.NORMAL
                handleEscape(c)
            }
        }
    }

    private fun osc(c: Char) {
        oscLength++
        when {
            c == '\u001B' -> state = State.ESCAPE
            // Also ends a sequence without an end, so output cannot be swallowed for good
            c == '\u0007' || c == '\n' || oscLength > MAX_OSC_LENGTH -> state = State.NORMAL
        }
    }

    private fun csi(c: Char) {
        if (++csiLength > MAX_CSI_LENGTH) {
            state = State.NORMAL
            return
        }
        when {
            c.isDigit() -> {
                currentParam = minOf(MAX_CSI_PARAM_VALUE, currentParam * 10 + (c - '0'))
                hasDigitInParam = true
            }
            c == ';' || c == ':' -> {
                if (params.size < MAX_CSI_PARAMS) {
                    params.add(currentParam)
                    if (c == ':') colons = colons or (1 shl (params.size - 1))
                }
                currentParam = 0
                hasDigitInParam = false
            }
            c in '<'..'?' || c in ' '..'/' -> {
                // Intermediate bytes are skipped; '?' marks a DEC private mode (e.g. \x1b[?2004h)
                if (c == '?') isDecPrivate = true
                hasCsiPrefix = true
            }
            else -> {
                if (hasDigitInParam && params.size < MAX_CSI_PARAMS) params.add(currentParam)
                state = State.NORMAL
                if (isDecPrivate && (c == 'h' || c == 'l')) setPrivateMode(isOn = c == 'h')
                handleCSI(c)
            }
        }
    }

    private fun setPrivateMode(isOn: Boolean) {
        if (1 in params) applicationCursorKeys = isOn
        if (params.any { it == 1049 || it == 1047 || it == 47 }) {
            if (isOn) enterAlternateScreen() else leaveAlternateScreen()
        }
    }

    /** Moves the cursor inside the screen. Any move ends a pending line wrap. */
    private fun moveTo(row: Int, column: Int) {
        cursorY = row.coerceIn(0, rows - 1)
        cursorX = column.coerceIn(0, columns - 1)
        wrapPending = false
    }

    private fun printChar(c: Char) {
        if (wrapPending) {
            cursorX = 0
            lineFeed()
        }
        val row = grid[cursorY]
        row.chars[cursorX] = c
        row.styles[cursorX] = style
        row.changed()
        lastPrinted = c
        if (cursorX == columns - 1) wrapPending = true else cursorX++
    }

    private fun lineFeed() {
        wrapPending = false
        if (cursorY == scrollBottom) scrollOut(1) else cursorY = minOf(rows - 1, cursorY + 1)
    }

    private fun reverseLineFeed() {
        wrapPending = false
        if (cursorY == scrollTop) scrollDown(scrollTop, scrollBottom, 1) else cursorY = maxOf(0, cursorY - 1)
    }

    /** Scrolls like a full screen does: what leaves the top of the normal screen is kept. */
    private fun scrollOut(count: Int) {
        val lines = minOf(count, scrollBottom - scrollTop + 1)
        if (scrollTop == 0 && aside == null) keepLines(grid, lines)
        scrollUp(scrollTop, scrollBottom, lines)
    }

    /** Rows change places instead of being copied, which keeps fast output cheap. */
    private fun scrollUp(top: Int, bottom: Int, count: Int) = repeat(minOf(count, bottom - top + 1)) {
        moveRow(from = top, to = bottom)
    }

    private fun scrollDown(top: Int, bottom: Int, count: Int) = repeat(minOf(count, bottom - top + 1)) {
        moveRow(from = bottom, to = top)
    }

    /** Takes the row at [from] out, moves the rows up to [to] by one and puts the row back at [to], blank. */
    private fun moveRow(from: Int, to: Int) {
        val row = grid[from]
        val step = if (to >= from) 1 else -1
        var r = from
        while (r != to) {
            grid[r] = grid[r + step]
            r += step
        }
        grid[to] = row
        blankCells(to, 0, columns)
    }

    private fun blankCells(row: Int, from: Int, until: Int) {
        if (from < until) grid[row].blank(from, until, TerminalStyle.erased(style))
    }

    private fun blankRows(from: Int, until: Int) {
        for (r in from until until) blankCells(r, 0, columns)
    }

    /** Shifts the rest of the cursor line by [count] cells: to the right for inserted cells, to the left for deleted ones. */
    private fun shiftLine(count: Int, isInsert: Boolean) {
        val n = minOf(count, columns - cursorX)
        val source = if (isInsert) cursorX else cursorX + n
        val target = if (isInsert) cursorX + n else cursorX
        val end = source + columns - cursorX - n
        val row = grid[cursorY]
        row.chars.copyInto(row.chars, target, source, end)
        row.styles.copyInto(row.styles, target, source, end)
        row.changed()
        if (isInsert) blankCells(cursorY, cursorX, cursorX + n) else blankCells(cursorY, columns - n, columns)
        wrapPending = false
    }

    private fun handleEscape(c: Char) {
        when (c) {
            'D' -> lineFeed()
            'E' -> {
                cursorX = 0
                lineFeed()
            }
            'M' -> reverseLineFeed()
            '7' -> saveCursor()
            '8' -> restoreCursor()
            'c' -> {
                leaveAlternateScreen()
                clear()
            }
        }
    }

    private fun saveCursor() {
        savedCursor = Cursor(cursorX, cursorY, style)
    }

    private fun restoreCursor() {
        moveTo(savedCursor.y, savedCursor.x)
        style = savedCursor.style
    }

    private fun param(index: Int): Int = params.getOrElse(index) { 0 }

    /** The commands beyond colours and erasing that a terminal called `xterm-256color` has to know. */
    private fun handleEditingCSI(command: Char) {
        val count = maxOf(1, param(0))
        when (command) {
            'G', '`' -> moveTo(cursorY, count - 1)
            'd' -> moveTo(count - 1, cursorX)
            'E' -> moveTo(cursorY + count, 0)
            'F' -> moveTo(cursorY - count, 0)
            'Z' -> moveTo(cursorY, ((cursorX + 7) / 8 - count) * 8)
            '@' -> shiftLine(count, isInsert = true)
            'P' -> shiftLine(count, isInsert = false)
            'X' -> blankCells(cursorY, cursorX, minOf(columns, cursorX + count))
            'L' -> if (cursorY in scrollTop..scrollBottom) {
                scrollDown(cursorY, scrollBottom, count)
                moveTo(cursorY, 0)
            }
            'M' -> if (cursorY in scrollTop..scrollBottom) {
                scrollUp(cursorY, scrollBottom, count)
                moveTo(cursorY, 0)
            }
            'S' -> scrollOut(count)
            'T' -> scrollDown(scrollTop, scrollBottom, count)
            'b' -> repeat(minOf(count, columns * rows)) { printChar(lastPrinted) }
            's' -> saveCursor()
            'u' -> restoreCursor()
            'r' -> {
                val bottom = param(1).let { if (it == 0) rows else minOf(it, rows) }
                if (count < bottom) {
                    scrollTop = count - 1
                    scrollBottom = bottom - 1
                    moveTo(0, 0)
                }
            }
            // With a prefix this is no style: vim sends ESC [ > 4 ; 2 m to set up the keyboard
            'm' -> setStyle()
        }
    }

    private fun handleCSI(command: Char) {
        val p1 = param(0)
        if (!hasCsiPrefix) handleEditingCSI(command)
        when (command) {
            // Up and down stop at the edge of the scrolling lines when they start inside
            'A' -> moveTo(maxOf(if (cursorY >= scrollTop) scrollTop else 0, cursorY - maxOf(1, p1)), cursorX)
            'B' -> moveTo(minOf(if (cursorY <= scrollBottom) scrollBottom else rows - 1, cursorY + maxOf(1, p1)), cursorX)
            'C' -> moveTo(cursorY, cursorX + maxOf(1, p1))
            'D' -> moveTo(cursorY, cursorX - maxOf(1, p1))
            'H', 'f' -> moveTo(maxOf(1, p1) - 1, maxOf(1, param(1)) - 1)
            'J' -> eraseScreen(p1)
            'K' -> {
                wrapPending = false
                when (p1) {
                    0 -> blankCells(cursorY, cursorX, columns)
                    1 -> blankCells(cursorY, 0, cursorX + 1)
                    2 -> blankCells(cursorY, 0, columns)
                }
            }
        }
    }

    private fun eraseScreen(what: Int) {
        wrapPending = false
        when (what) {
            0 -> {
                blankCells(cursorY, cursorX, columns)
                blankRows(cursorY + 1, rows)
            }
            1 -> {
                blankRows(0, cursorY)
                blankCells(cursorY, 0, cursorX + 1)
            }
            2, 3 -> {
                blankRows(0, rows)
                moveTo(0, 0)
                if (what == 3) forgetSavedLines()
            }
        }
    }

    private fun setStyle() {
        if (params.isEmpty()) style = TerminalStyle.PLAIN
        var i = 0
        while (i < params.size) {
            var last = i
            while (last < params.size - 1 && colons and (1 shl last) != 0) last++
            val p = params[i]
            when {
                p == 38 || p == 48 -> last = setExtendedColor(i, last)
                p == 0 -> style = TerminalStyle.PLAIN
                p == 1 -> style = style or TerminalStyle.BOLD
                p == 4 -> setUnderline(isOn = last == i || params[i + 1] != 0)
                p == 7 -> style = style or TerminalStyle.INVERSE
                p == 21 -> setUnderline(isOn = true)
                p == 22 -> style = style and TerminalStyle.BOLD.inv()
                p == 24 -> setUnderline(isOn = false)
                p == 27 -> style = style and TerminalStyle.INVERSE.inv()
                p in 30..37 -> setColor(isForeground = true, TerminalStyle.tableColor(p - 30))
                p in 40..47 -> setColor(isForeground = false, TerminalStyle.tableColor(p - 40))
                p in 90..97 -> setColor(isForeground = true, TerminalStyle.tableColor(p - 90 + 8))
                p in 100..107 -> setColor(isForeground = false, TerminalStyle.tableColor(p - 100 + 8))
                p == 39 -> setColor(isForeground = true, TerminalStyle.DEFAULT_COLOR)
                p == 49 -> setColor(isForeground = false, TerminalStyle.DEFAULT_COLOR)
            }
            i = last + 1
        }
    }

    private fun setUnderline(isOn: Boolean) {
        style = if (isOn) style or TerminalStyle.UNDERLINE else style and TerminalStyle.UNDERLINE.inv()
    }

    private fun setColor(isForeground: Boolean, color: Int) {
        style = if (isForeground) TerminalStyle.withForeground(style, color) else TerminalStyle.withBackground(style, color)
    }

    /**
     * 38 (text) and 48 (background): `38;5;n` from the table of 256, `38;2;r;g;b` as red, green and blue. With colons
     * the parameters up to [groupEnd] belong together, and an extra one may stand before red.
     * Returns the last parameter it used, so that none is read as a style of its own.
     */
    private fun setExtendedColor(index: Int, groupEnd: Int): Int {
        val hasColons = groupEnd > index
        val mode = params.getOrNull(index + 1)
        val last = when {
            hasColons -> groupEnd
            mode == 5 -> index + 2
            mode == 2 -> index + 4
            else -> index
        }
        val color = when {
            last >= params.size -> null
            mode == 5 && last >= index + 2 -> params[index + 2].takeIf { it <= 255 }?.let(TerminalStyle::tableColor)
            mode == 2 && last >= index + 4 -> TerminalStyle.rgbColor(params[last - 2], params[last - 1], params[last])
            else -> null
        }
        if (color != null) setColor(isForeground = params[index] == 38, color)
        return last
    }

    /** What the screen and the saved lines show now. Unchanged lines are the same objects as in the frame before. */
    @Synchronized
    fun frame(): TerminalFrame {
        val screen = grid.map { it.line() }
        val screenWidth = maxOf(columns, screen.maxOf { it.width })
        if (aside != null) return TerminalFrame(emptyList(), screen, ALTERNATE_SCREEN_LINE, cursorY, screenWidth, isAlternateScreen = true)
        val before = savedCopy ?: saved.toList().also { copy ->
            savedCopy = copy
            savedWidth = copy.maxOfOrNull { it.width } ?: 0
        }
        return TerminalFrame(before, screen, screenLine - before.size, cursorY, maxOf(screenWidth, savedWidth), isAlternateScreen = false)
    }

    /** Plain text of the line the cursor is on. */
    @Synchronized
    fun cursorLineText(): String = String(grid[cursorY.coerceIn(0, rows - 1)].chars).trimEnd()

    /** Empties the screen and forgets the saved lines. A program on the alternate screen goes on. */
    @Synchronized
    fun clear() {
        style = TerminalStyle.PLAIN
        blankRows(0, rows)
        forgetSavedLines()
        moveTo(0, 0)
        resetMargins()
        savedCursor = Cursor(0, 0, TerminalStyle.PLAIN)
        state = State.NORMAL
    }

    internal companion object {
        /** Lines kept after they left the top of the screen. */
        const val MAX_SAVED_LINES = 2_000
        /** The lines of the alternate screen are numbered below zero, so they are never taken for others. */
        const val ALTERNATE_SCREEN_LINE = -1_000L
        private const val MAX_CSI_PARAMS = 32
        private const val MAX_CSI_PARAM_VALUE = 9999
        private const val MAX_CSI_LENGTH = 256
        private const val MAX_OSC_LENGTH = 512
    }
}
