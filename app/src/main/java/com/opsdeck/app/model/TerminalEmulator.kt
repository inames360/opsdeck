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
     * while preserving visible lines and clamping the cursor position.
     */
    @Synchronized
    fun resize(newColumns: Int, newRows: Int) {
        val targetCols = newColumns.coerceIn(20, 240)
        val targetRows = newRows.coerceIn(2, 120)
        if (targetCols == columns && targetRows == rows) return

        val newGrid = Array(targetRows) { CharArray(targetCols) { ' ' } }
        val newFg = Array(targetRows) { IntArray(targetCols) { DEFAULT_FG } }
        val newBg = Array(targetRows) { IntArray(targetCols) }

        val copyRows = minOf(rows, targetRows)
        val copyCols = minOf(columns, targetCols)
        for (r in 0 until copyRows) {
            System.arraycopy(grid[r], 0, newGrid[r], 0, copyCols)
            System.arraycopy(fgGrid[r], 0, newFg[r], 0, copyCols)
            System.arraycopy(bgGrid[r], 0, newBg[r], 0, copyCols)
        }

        columns = targetCols
        rows = targetRows
        grid = newGrid
        fgGrid = newFg
        bgGrid = newBg
        rowDirty = BooleanArray(targetRows) { true }
        cachedRowStrings = arrayOfNulls(targetRows)
        cursorX = cursorX.coerceIn(0, targetCols - 1)
        cursorY = cursorY.coerceIn(0, targetRows - 1)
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

    /** DECCKM (`ESC [ ? 1 h`): full-screen programs turn this on and then expect `ESC O A` arrow keys. */
    @Volatile
    var applicationCursorKeys = false
        private set

    /** A new shell always starts with normal cursor keys. */
    fun resetInputModes() {
        applicationCursorKeys = false
    }

    enum class State { NORMAL, ESCAPE, CSI, OSC, CHARSET }

    @Synchronized
    fun append(text: String) {
        for (c in text) {
            when (state) {
                State.NORMAL -> {
                    when (c) {
                        '\u001B' -> state = State.ESCAPE
                        '\r' -> cursorX = 0
                        '\n' -> {
                            cursorY++
                            checkScroll()
                        }
                        '\b' -> cursorX = maxOf(0, cursorX - 1)
                        '\t' -> {
                            cursorX = (cursorX + 8) / 8 * 8
                            if (cursorX >= columns) {
                                cursorX = 0
                                cursorY++
                                checkScroll()
                            }
                        }
                        else -> {
                            if (c.code >= 32) {
                                if (cursorY in 0 until rows && cursorX in 0 until columns) {
                                    grid[cursorY][cursorX] = c
                                    fgGrid[cursorY][cursorX] = currentFg
                                    bgGrid[cursorY][cursorX] = currentBg
                                    markRowDirty(cursorY)
                                }
                                cursorX++
                                if (cursorX >= columns) {
                                    cursorX = 0
                                    cursorY++
                                    checkScroll()
                                }
                            }
                        }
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
                        }
                        ']' -> {
                            state = State.OSC
                            oscLength = 0
                        }
                        // ESC ( B / ESC ) 0 etc. designate a character set; the next byte must not be printed
                        '(', ')', '*', '+' -> {
                            state = State.CHARSET
                        }
                        else -> {
                            state = State.NORMAL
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
                        c in '?'..'?' || c == '>' || c == '!' || c in ' '..'/' -> {
                            // Intermediate bytes are skipped; '?' marks a DEC private mode (e.g. \x1b[?2004h)
                            if (c == '?') isDecPrivate = true
                        }
                        else -> {
                            if (hasDigitInParam && params.size < MAX_CSI_PARAMS) {
                                params.add(currentParam)
                            }
                            if (isDecPrivate && (c == 'h' || c == 'l') && 1 in params) {
                                applicationCursorKeys = c == 'h'
                            }
                            handleCSI(c, params)
                            state = State.NORMAL
                        }
                    }
                }
            }
        }
    }

    /**
     * Rotates row references instead of copying 23 * 80 * 3 array elements on every newline,
     * reducing scroll memory traffic by 23x under high-volume output.
     */
    private fun checkScroll() {
        if (cursorY >= rows) {
            val recycledChars = grid[0]
            val recycledFg = fgGrid[0]
            val recycledBg = bgGrid[0]
            for (r in 1 until rows) {
                grid[r - 1] = grid[r]
                fgGrid[r - 1] = fgGrid[r]
                bgGrid[r - 1] = bgGrid[r]
                rowDirty[r - 1] = rowDirty[r]
                cachedRowStrings[r - 1] = cachedRowStrings[r]
            }
            recycledChars.fill(' ')
            recycledFg.fill(DEFAULT_FG)
            recycledBg.fill(DEFAULT_BG)
            grid[rows - 1] = recycledChars
            fgGrid[rows - 1] = recycledFg
            bgGrid[rows - 1] = recycledBg
            rowDirty[rows - 1] = true
            cachedRowStrings[rows - 1] = null
            cursorY = rows - 1
        }
    }

    private fun handleCSI(command: Char, params: List<Int>) {
        val p1 = params.getOrElse(0) { 0 }
        val p2 = params.getOrElse(1) { 0 }
        when (command) {
            'A' -> cursorY = maxOf(0, cursorY - maxOf(1, p1))
            'B' -> cursorY = minOf(rows - 1, cursorY + maxOf(1, p1))
            'C' -> cursorX = minOf(columns - 1, cursorX + maxOf(1, p1))
            'D' -> cursorX = maxOf(0, cursorX - maxOf(1, p1))
            'H', 'f' -> {
                cursorY = minOf(rows - 1, maxOf(0, (if (p1 == 0) 1 else p1) - 1))
                cursorX = minOf(columns - 1, maxOf(0, (if (p2 == 0) 1 else p2) - 1))
            }
            'J' -> {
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
        cursorX = 0
        cursorY = 0
        currentFg = DEFAULT_FG
        currentBg = DEFAULT_BG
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
