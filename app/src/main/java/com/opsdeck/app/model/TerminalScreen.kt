package com.opsdeck.app.model

import androidx.compose.runtime.Immutable

/**
 * Colours and attributes of one cell in one Long, so a line needs a single number beside each character.
 * A colour is 0 for the default, an entry of the 256 colour table, or red, green and blue.
 */
object TerminalStyle {
    const val PLAIN = 0L
    const val DEFAULT_COLOR = 0
    const val BOLD = 1L shl 52
    const val UNDERLINE = 1L shl 53
    const val INVERSE = 1L shl 54

    private const val COLOR_BITS = 26
    private const val COLOR_MASK = (1L shl COLOR_BITS) - 1
    private const val BACKGROUND_MASK = COLOR_MASK shl COLOR_BITS
    private const val TABLE = 1 shl 24
    private const val RGB = 2 shl 24

    fun tableColor(index: Int): Int = TABLE or (index and 0xFF)
    fun rgbColor(red: Int, green: Int, blue: Int): Int =
        RGB or (red.coerceIn(0, 255) shl 16) or (green.coerceIn(0, 255) shl 8) or blue.coerceIn(0, 255)

    /** Entry of the 256 colour table, or null for another kind of colour. */
    fun tableIndex(color: Int): Int? = if (color and RGB == 0 && color and TABLE != 0) color and 0xFF else null
    fun rgbValue(color: Int): Int? = if (color and RGB != 0) color and 0xFFFFFF else null

    fun foreground(style: Long): Int = (style and COLOR_MASK).toInt()
    fun background(style: Long): Int = ((style shr COLOR_BITS) and COLOR_MASK).toInt()
    fun withForeground(style: Long, color: Int): Long = (style and COLOR_MASK.inv()) or color.toLong()
    fun withBackground(style: Long, color: Int): Long = (style and BACKGROUND_MASK.inv()) or (color.toLong() shl COLOR_BITS)

    /** What an erased cell gets: the background colour that is set, and nothing else. */
    fun erased(style: Long): Long = style and BACKGROUND_MASK

    /** True when a space with this style can be seen. */
    fun marksSpaces(style: Long): Boolean = style and (BACKGROUND_MASK or UNDERLINE or INVERSE) != 0L
}

/** One line as it is drawn, without the empty cells at its end. Never changes: a changed line is a new object. */
@Immutable
class TerminalLine private constructor(val text: String, private val styles: LongArray?) {
    /** Cells it takes. Chinese, Japanese and Korean characters are drawn two cells wide. */
    val width: Int = text.length + text.count { isWide(it) }

    fun styleAt(index: Int): Long = styles?.get(index) ?: TerminalStyle.PLAIN

    /** Calls [action] with the start, the end and the style of each part of the line that looks the same. */
    fun forEachPart(action: (start: Int, end: Int, style: Long) -> Unit) {
        var start = 0
        for (i in 1..text.length) {
            if (i == text.length || styleAt(i) != styleAt(start)) {
                action(start, i, styleAt(start))
                start = i
            }
        }
    }

    companion object {
        val EMPTY = TerminalLine("", null)

        internal fun of(chars: CharArray, styles: LongArray): TerminalLine {
            var length = chars.size
            while (length > 0 && chars[length - 1] == ' ' && !TerminalStyle.marksSpaces(styles[length - 1])) length--
            if (length == 0) return EMPTY
            val isPlain = (0 until length).all { styles[it] == TerminalStyle.PLAIN }
            return TerminalLine(String(chars, 0, length), if (isPlain) null else styles.copyOf(length))
        }

        private fun isWide(c: Char): Boolean = c.code >= 0x1100 && (
            c.code <= 0x115F || c.code in 0x2E80..0xA4CF || c.code in 0xAC00..0xD7A3 || c.code in 0xF900..0xFAFF ||
                c.code in 0xFE30..0xFE6F || c.code in 0xFF00..0xFF60 || c.code in 0xFFE0..0xFFE6
            )
    }
}

/**
 * The terminal at one moment: the lines that left the top, then the screen. A line keeps its number, [firstLine] plus
 * its index, while it moves up and out, so the view can hold on to it.
 */
@Immutable
class TerminalFrame internal constructor(
    private val saved: List<TerminalLine>,
    private val screen: List<TerminalLine>,
    val firstLine: Long,
    private val cursorRow: Int,
    /** Cells of the widest line, at least the width of the screen. */
    val columns: Int,
    val isAlternateScreen: Boolean
) {
    val size: Int get() = saved.size + screen.size
    /** Index of the first line of the screen. */
    val screenStart: Int get() = saved.size
    /** Index of the line with the cursor. */
    val cursorLine: Int get() = saved.size + cursorRow
    val isBlank: Boolean get() = saved.isEmpty() && screen.all { it.text.isBlank() }

    operator fun get(index: Int): TerminalLine = if (index < saved.size) saved[index] else screen[index - saved.size]

    /**
     * Where a user who reads at line number [line] stays: the same line, or the oldest one when that line was dropped.
     * Null when there is no such place any more: vim or tmux opened or closed, or the saved lines were erased.
     */
    fun placeOf(line: Long): Long? = when {
        (line < 0) != isAlternateScreen || line >= firstLine + size -> null
        line >= firstLine -> line
        else -> firstLine.takeIf { saved.isNotEmpty() }
    }

    companion object {
        val EMPTY = TerminalFrame(emptyList(), listOf(TerminalLine.EMPTY), 0L, 0, 0, isAlternateScreen = false)
    }
}
