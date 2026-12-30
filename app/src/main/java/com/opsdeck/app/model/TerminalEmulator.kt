package com.opsdeck.app.model

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString

/**
 * A lightweight VT100/ANSI Terminal Emulator for Android Compose.
 * Capable of maintaining a 2D text matrix and processing cursor and color escape sequences
 * so that interactive terminal apps (nano, htop, vim, bash prompts) render cleanly.
 */
class TerminalEmulator(columns: Int = 80, rows: Int = 24) {
    var columns: Int = columns.coerceIn(20, 240)
        private set
    var rows: Int = rows.coerceIn(2, 120)
        private set

    private var cursorX = 0
    @Volatile
    private var cursorY = 0

    /** The last column was written; the next character goes to the next line, but nothing moves until it comes. */
    private var wrapPending = false
    /** Lines that scroll (`ESC [ top ; bottom r`), both included. nano, vim and tmux keep their status line outside. */
    private var scrollTop = 0
    private var scrollBottom = this.rows - 1
    /** Column, row, foreground, background of `ESC 7`. */
    private var savedCursor = intArrayOf(0, 0, DEFAULT_FG, DEFAULT_BG)
    private var lastPrinted = ' '

    /** Row the cursor is on, so the UI can keep the active line in view instead of the bottom of the grid. */
    val cursorRow: Int get() = cursorY

    private var grid = Array(this.rows) { CharArray(this.columns) { ' ' } }
    private var fgGrid = Array(this.rows) { IntArray(this.columns) { DEFAULT_FG } }
    private var bgGrid = Array(this.rows) { IntArray(this.columns) }
    private var rowDirty = BooleanArray(this.rows) { true }
    private var cachedRowStrings = arrayOfNulls<AnnotatedString>(this.rows)

    private fun markRowDirty(row: Int) {
        if (row in 0 until rows) rowDirty[row] = true
    }

    private fun markAllRowsDirty() {
        rowDirty.fill(true)
    }

    /**
     * Dynamically resizes the VT100 terminal grid (e.g., 80x24 phone, 100x30 foldable, 120x36 tablet)
     * while preserving visible lines. When the lines no longer fit, those below the cursor go first, then the oldest at the top.
     */
    @Synchronized
    fun resize(newColumns: Int, newRows: Int) {
        val targetCols = newColumns.coerceIn(20, 240)
        val targetRows = newRows.coerceIn(2, 120)
        if (targetCols == columns && targetRows == rows) return

        val newGrid = Array(targetRows) { CharArray(targetCols) { ' ' } }
        val newFg = Array(targetRows) { IntArray(targetCols) { DEFAULT_FG } }
        val newBg = Array(targetRows) { IntArray(targetCols) }

        val droppedTop = maxOf(0, cursorY - (targetRows - 1))
        val copyRows = minOf(rows - droppedTop, targetRows)
        val copyCols = minOf(columns, targetCols)
        for (r in 0 until copyRows) {
            System.arraycopy(grid[r + droppedTop], 0, newGrid[r], 0, copyCols)
            System.arraycopy(fgGrid[r + droppedTop], 0, newFg[r], 0, copyCols)
            System.arraycopy(bgGrid[r + droppedTop], 0, newBg[r], 0, copyCols)
        }

        columns = targetCols
        rows = targetRows
        grid = newGrid
        fgGrid = newFg
        bgGrid = newBg
        rowDirty = BooleanArray(targetRows) { true }
        cachedRowStrings = arrayOfNulls(targetRows)
        cursorX = cursorX.coerceIn(0, targetCols - 1)
        cursorY = (cursorY - droppedTop).coerceIn(0, targetRows - 1)
        savedCursor[1] = maxOf(0, savedCursor[1] - droppedTop)
        wrapPending = false
        resetMargins()
    }

    private fun resetMargins() {
        scrollTop = 0
        scrollBottom = rows - 1
    }

    private var currentFg = DEFAULT_FG
    private var currentBg = DEFAULT_BG

    private var state = State.NORMAL
    private val params = ArrayList<Int>(8)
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
    @Volatile
    var isAlternateScreen = false
        private set

    /** A new shell always starts with normal cursor keys and scrolls the whole screen. */
    @Synchronized
    fun resetInputModes() {
        applicationCursorKeys = false
        isAlternateScreen = false
        wrapPending = false
        resetMargins()
    }

    enum class State { NORMAL, ESCAPE, CSI, OSC, CHARSET }

    @Synchronized
    fun append(text: String) {
        for (c in text) {
            when (state) {
                State.NORMAL -> {
                    when (c) {
                        '\u001B' -> state = State.ESCAPE
                        '\r' -> moveTo(cursorY, 0)
                        '\n' -> lineFeed()
                        '\b' -> moveTo(cursorY, cursorX - 1)
                        '\t' -> moveTo(cursorY, (cursorX + 8) / 8 * 8)
                        else -> if (c.code >= 32) printChar(c)
                    }
                }
                State.ESCAPE -> {
                    when (c) {
                        '[' -> {
                            state = State.CSI
                            params.clear()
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
                        // ESC ( B / ESC ) 0 etc. designate a character set; the next byte must not be printed
                        '(', ')', '*', '+', '%', '#', ' ' -> {
                            state = State.CHARSET
                        }
                        else -> {
                            state = State.NORMAL
                            handleEscape(c)
                        }
                    }
                }
                State.CHARSET -> {
                    state = State.NORMAL
                }
                State.OSC -> {
                    if (c == '\u0007' || c == '\n') {
                        state = State.NORMAL
                        oscLength = 0
                    } else if (c == '\u001B') {
                        state = State.ESCAPE
                        oscLength = 0
                    } else if (++oscLength > MAX_OSC_LENGTH) {
                        // Recover from unterminated OSC sequences so output cannot be swallowed indefinitely.
                        state = State.NORMAL
                        oscLength = 0
                    }
                }
                State.CSI -> {
                    if (++csiLength > MAX_CSI_LENGTH) {
                        state = State.NORMAL
                        csiLength = 0
                        continue
                    }
                    when {
                        c.isDigit() -> {
                            currentParam = minOf(MAX_CSI_PARAM_VALUE, currentParam * 10 + (c - '0'))
                            hasDigitInParam = true
                        }
                        c == ';' -> {
                            if (params.size < MAX_CSI_PARAMS) {
                                params.add(currentParam)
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
                            if (hasDigitInParam && params.size < MAX_CSI_PARAMS) {
                                params.add(currentParam)
                            }
                            if (isDecPrivate && (c == 'h' || c == 'l') && 1 in params) {
                                applicationCursorKeys = c == 'h'
                            }
                            if (isDecPrivate && (c == 'h' || c == 'l') && params.any { it == 1049 || it == 1047 || it == 47 }) {
                                isAlternateScreen = c == 'h'
                            }
                            handleCSI(c, params)
                            state = State.NORMAL
                        }
                    }
                }
            }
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
        grid[cursorY][cursorX] = c
        fgGrid[cursorY][cursorX] = currentFg
        bgGrid[cursorY][cursorX] = currentBg
        markRowDirty(cursorY)
        lastPrinted = c
        if (cursorX == columns - 1) wrapPending = true else cursorX++
    }

    private fun lineFeed() {
        wrapPending = false
        if (cursorY == scrollBottom) scrollUp(scrollTop, scrollBottom, 1) else cursorY = minOf(rows - 1, cursorY + 1)
    }

    private fun reverseLineFeed() {
        wrapPending = false
        if (cursorY == scrollTop) scrollDown(scrollTop, scrollBottom, 1) else cursorY = maxOf(0, cursorY - 1)
    }

    /**
     * Rotates row references instead of copying 23 * 80 * 3 array elements on every newline,
     * reducing scroll memory traffic by 23x under high-volume output.
     */
    private fun scrollUp(top: Int, bottom: Int, count: Int) = repeat(minOf(count, bottom - top + 1)) {
        moveRow(from = top, to = bottom)
    }

    private fun scrollDown(top: Int, bottom: Int, count: Int) = repeat(minOf(count, bottom - top + 1)) {
        moveRow(from = bottom, to = top)
    }

    /** Takes the row at [from] out, moves the rows up to [to] by one and puts the row back at [to], blank. */
    private fun moveRow(from: Int, to: Int) {
        val chars = grid[from]
        val fg = fgGrid[from]
        val bg = bgGrid[from]
        val step = if (to >= from) 1 else -1
        var r = from
        while (r != to) {
            grid[r] = grid[r + step]
            fgGrid[r] = fgGrid[r + step]
            bgGrid[r] = bgGrid[r + step]
            rowDirty[r] = rowDirty[r + step]
            cachedRowStrings[r] = cachedRowStrings[r + step]
            r += step
        }
        grid[to] = chars
        fgGrid[to] = fg
        bgGrid[to] = bg
        cachedRowStrings[to] = null
        blankCells(to, 0, columns)
    }

    private fun blankCells(row: Int, from: Int, until: Int) {
        if (from >= until) return
        grid[row].fill(' ', from, until)
        fgGrid[row].fill(DEFAULT_FG, from, until)
        bgGrid[row].fill(DEFAULT_BG, from, until)
        markRowDirty(row)
    }

    /** Shifts the rest of the cursor line by [count] cells: to the right for inserted cells, to the left for deleted ones. */
    private fun shiftLine(count: Int, isInsert: Boolean) {
        val n = minOf(count, columns - cursorX)
        val source = if (isInsert) cursorX else cursorX + n
        val target = if (isInsert) cursorX + n else cursorX
        val length = columns - cursorX - n
        for (row in arrayOf<Any>(grid[cursorY], fgGrid[cursorY], bgGrid[cursorY])) System.arraycopy(row, source, row, target, length)
        if (isInsert) blankCells(cursorY, cursorX, cursorX + n) else blankCells(cursorY, columns - n, columns)
        markRowDirty(cursorY)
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
                isAlternateScreen = false
                clear()
            }
        }
    }

    private fun saveCursor() {
        savedCursor = intArrayOf(cursorX, cursorY, currentFg, currentBg)
    }

    private fun restoreCursor() {
        moveTo(savedCursor[1], savedCursor[0])
        currentFg = savedCursor[2]
        currentBg = savedCursor[3]
    }

    /** The commands beyond colours and erasing that a terminal called `xterm-256color` has to know. */
    private fun handleEditingCSI(command: Char, params: List<Int>) {
        val p1 = params.getOrElse(0) { 0 }
        val count = maxOf(1, p1)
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
            'S' -> scrollUp(scrollTop, scrollBottom, count)
            'T' -> scrollDown(scrollTop, scrollBottom, count)
            'b' -> repeat(minOf(count, columns * rows)) { printChar(lastPrinted) }
            's' -> saveCursor()
            'u' -> restoreCursor()
            'r' -> {
                val bottom = params.getOrElse(1) { 0 }.let { if (it == 0) rows else minOf(it, rows) }
                if (count < bottom) {
                    scrollTop = count - 1
                    scrollBottom = bottom - 1
                    moveTo(0, 0)
                }
            }
        }
    }

    private fun handleCSI(command: Char, params: List<Int>) {
        val p1 = params.getOrElse(0) { 0 }
        val p2 = params.getOrElse(1) { 0 }
        if (!hasCsiPrefix) handleEditingCSI(command, params)
        when (command) {
            // Up and down stop at the edge of the scrolling lines when they start inside
            'A' -> moveTo(maxOf(if (cursorY >= scrollTop) scrollTop else 0, cursorY - maxOf(1, p1)), cursorX)
            'B' -> moveTo(minOf(if (cursorY <= scrollBottom) scrollBottom else rows - 1, cursorY + maxOf(1, p1)), cursorX)
            'C' -> moveTo(cursorY, cursorX + maxOf(1, p1))
            'D' -> moveTo(cursorY, cursorX - maxOf(1, p1))
            'H', 'f' -> moveTo(maxOf(1, p1) - 1, maxOf(1, p2) - 1)
            'J' -> {
                wrapPending = false
                when (p1) {
                    0 -> {
                        for (c in cursorX until columns) {
                            grid[cursorY][c] = ' '
                            fgGrid[cursorY][c] = DEFAULT_FG
                            bgGrid[cursorY][c] = DEFAULT_BG
                        }
                        markRowDirty(cursorY)
                        for (r in cursorY + 1 until rows) {
                            grid[r].fill(' ')
                            fgGrid[r].fill(DEFAULT_FG)
                            bgGrid[r].fill(DEFAULT_BG)
                            markRowDirty(r)
                        }
                    }
                    1 -> {
                        for (r in 0 until cursorY) {
                            grid[r].fill(' ')
                            fgGrid[r].fill(DEFAULT_FG)
                            bgGrid[r].fill(DEFAULT_BG)
                            markRowDirty(r)
                        }
                        for (c in 0..cursorX) {
                            grid[cursorY][c] = ' '
                            fgGrid[cursorY][c] = DEFAULT_FG
                            bgGrid[cursorY][c] = DEFAULT_BG
                        }
                        markRowDirty(cursorY)
                    }
                    2, 3 -> {
                        for (r in 0 until rows) {
                            grid[r].fill(' ')
                            fgGrid[r].fill(DEFAULT_FG)
                            bgGrid[r].fill(DEFAULT_BG)
                        }
                        markAllRowsDirty()
                        cursorX = 0
                        cursorY = 0
                    }
                }
            }
            'K' -> {
                wrapPending = false
                when (p1) {
                    0 -> {
                        for (c in cursorX until columns) {
                            grid[cursorY][c] = ' '
                            fgGrid[cursorY][c] = DEFAULT_FG
                            bgGrid[cursorY][c] = DEFAULT_BG
                        }
                        markRowDirty(cursorY)
                    }
                    1 -> {
                        for (c in 0..cursorX) {
                            grid[cursorY][c] = ' '
                            fgGrid[cursorY][c] = DEFAULT_FG
                            bgGrid[cursorY][c] = DEFAULT_BG
                        }
                        markRowDirty(cursorY)
                    }
                    2 -> {
                        grid[cursorY].fill(' ')
                        fgGrid[cursorY].fill(DEFAULT_FG)
                        bgGrid[cursorY].fill(DEFAULT_BG)
                        markRowDirty(cursorY)
                    }
                }
            }
            'm' -> {
                if (params.isEmpty()) {
                    currentFg = DEFAULT_FG
                    currentBg = DEFAULT_BG
                } else {
                    var i = 0
                    while (i < params.size) {
                        val p = params[i]
                        when {
                            // Extended colours: 38/48;5;n or 38/48;2;r;g;b. Skip their operands so they aren't read as SGR codes.
                            p == 38 || p == 48 -> {
                                val mode = params.getOrNull(i + 1)
                                i += when (mode) {
                                    5 -> 2
                                    2 -> 4
                                    else -> 0
                                }
                            }
                            p == 0 -> { currentFg = DEFAULT_FG; currentBg = DEFAULT_BG }
                            p in 30..37 -> currentFg = parseColor(p)
                            p in 40..47 -> currentBg = parseColor(p - 10)
                            p in 90..97 -> currentFg = parseColor(p - 60)
                            p in 100..107 -> currentBg = parseColor(p - 70)
                            p == 39 -> currentFg = DEFAULT_FG
                            p == 49 -> currentBg = DEFAULT_BG
                        }
                        i++
                    }
                }
            }
        }
    }

    private fun parseColor(code: Int): Int {
        return when (code) {
            30 -> 0xFF000000.toInt() // Black
            31 -> 0xFFEF4444.toInt() // Red (AccentRose)
            32 -> 0xFF10B981.toInt() // Green (AccentEmerald)
            33 -> 0xFFF59E0B.toInt() // Yellow (AccentAmber)
            34 -> 0xFF38BDF8.toInt() // Blue (AccentSky)
            35 -> 0xFFD946EF.toInt() // Magenta
            36 -> 0xFF06B6D4.toInt() // Cyan
            37 -> DEFAULT_FG         // White (TextPrimary)
            else -> DEFAULT_FG
        }
    }

    private fun buildRowAnnotatedString(r: Int): AnnotatedString = buildAnnotatedString {
        val rowChars = grid[r]
        val rowFg = fgGrid[r]
        val rowBg = bgGrid[r]
        var currentStart = 0
        var prevFg = rowFg[0]
        var prevBg = rowBg[0]

        for (c in 0 until columns) {
            val fg = rowFg[c]
            val bg = rowBg[c]
            if (fg != prevFg || bg != prevBg) {
                if (currentStart < c) {
                    addStyle(SpanStyle(color = Color(prevFg), background = Color(prevBg)), length, length + (c - currentStart))
                    append(String(rowChars, currentStart, c - currentStart))
                }
                prevFg = fg
                prevBg = bg
                currentStart = c
            }
        }
        if (currentStart < columns) {
            addStyle(SpanStyle(color = Color(prevFg), background = Color(prevBg)), length, length + (columns - currentStart))
            append(String(rowChars, currentStart, columns - currentStart))
        }
    }

    @Synchronized
    fun render(): AnnotatedString {
        for (r in 0 until rows) {
            if (rowDirty[r] || cachedRowStrings[r] == null) {
                cachedRowStrings[r] = buildRowAnnotatedString(r)
                rowDirty[r] = false
            }
        }
        return buildAnnotatedString {
            for (r in 0 until rows) {
                val cachedRow = cachedRowStrings[r] ?: buildRowAnnotatedString(r)
                append(cachedRow)
                if (r < rows - 1) append('\n')
            }
        }
    }

    /** Plain text of the line the cursor is on. */
    @Synchronized
    fun cursorLineText(): String = String(grid[cursorY.coerceIn(0, rows - 1)]).trimEnd()

    @Synchronized
    fun clear() {
        for (r in 0 until rows) {
            grid[r].fill(' ')
            fgGrid[r].fill(DEFAULT_FG)
            bgGrid[r].fill(DEFAULT_BG)
        }
        markAllRowsDirty()
        cachedRowStrings.fill(null)
        moveTo(0, 0)
        resetMargins()
        currentFg = DEFAULT_FG
        currentBg = DEFAULT_BG
        savedCursor = intArrayOf(0, 0, DEFAULT_FG, DEFAULT_BG)
        state = State.NORMAL
        params.clear()
        currentParam = 0
        hasDigitInParam = false
        oscLength = 0
        csiLength = 0
    }

    private companion object {
        const val MAX_CSI_PARAMS = 32
        const val MAX_CSI_PARAM_VALUE = 9999
        const val MAX_CSI_LENGTH = 256
        const val MAX_OSC_LENGTH = 512
        const val DEFAULT_FG = 0xFFE2E8F0.toInt()
        const val DEFAULT_BG = 0x00000000
    }
}
