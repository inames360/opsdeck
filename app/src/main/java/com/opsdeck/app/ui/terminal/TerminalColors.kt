package com.opsdeck.app.ui.terminal

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import com.opsdeck.app.model.TerminalLine
import com.opsdeck.app.model.TerminalStyle
import kotlin.math.abs

/** The terminal is dark in both themes, so one set of colours does for both. */
private const val TEXT = 0xE2E8F0
/** Between the terminal surfaces of the two themes. */
private const val SURFACE = 0x0F172A

private val NAMED_COLORS = intArrayOf(
    0x000000, 0xEF4444, 0x10B981, 0xF59E0B, 0x38BDF8, 0xD946EF, 0x06B6D4, TEXT,
    0x64748B, 0xF87171, 0x34D399, 0xFBBF24, 0x7DD3FC, 0xE879F9, 0x22D3EE, 0xFFFFFF
)
private val CUBE_LEVELS = intArrayOf(0, 95, 135, 175, 215, 255)

/** Smallest difference in brightness, of 255, at which text can still be read. */
private const val MIN_DIFFERENCE = 40

internal fun TerminalLine.toAnnotatedString(): AnnotatedString = buildAnnotatedString {
    append(text)
    forEachPart { start, end, style -> if (style != TerminalStyle.PLAIN) addStyle(spanStyleOf(style), start, end) }
}

private fun spanStyleOf(style: Long): SpanStyle {
    val isInverse = style and TerminalStyle.INVERSE != 0L
    val foreground = TerminalStyle.foreground(style)
    val background = TerminalStyle.background(style)
    val text = valueOf(if (isInverse) background else foreground) ?: if (isInverse) SURFACE else TEXT
    val behind = valueOf(if (isInverse) foreground else background) ?: if (isInverse) TEXT else null
    // A picture drawn with block characters needs its exact colours
    val isExact = TerminalStyle.rgbValue(foreground) != null || TerminalStyle.rgbValue(background) != null
    return SpanStyle(
        color = opaque(if (isExact) text else readable(text, behind ?: SURFACE)),
        background = behind?.let(::opaque) ?: Color.Unspecified,
        fontWeight = if (style and TerminalStyle.BOLD != 0L) FontWeight.Bold else null,
        textDecoration = if (style and TerminalStyle.UNDERLINE != 0L) TextDecoration.Underline else null
    )
}

private fun opaque(rgb: Int): Color = Color(0xFF000000.toInt() or rgb)

/** Red, green and blue of a colour, or null for the default. */
private fun valueOf(color: Int): Int? = TerminalStyle.rgbValue(color) ?: TerminalStyle.tableIndex(color)?.let { index ->
    when {
        index < 16 -> NAMED_COLORS[index]
        index < 232 -> {
            val n = index - 16
            (CUBE_LEVELS[n / 36] shl 16) or (CUBE_LEVELS[n / 6 % 6] shl 8) or CUBE_LEVELS[n % 6]
        }
        else -> (8 + (index - 232) * 10) * 0x010101
    }
}

private fun brightness(rgb: Int): Int = ((rgb shr 16 and 0xFF) * 299 + (rgb shr 8 and 0xFF) * 587 + (rgb and 0xFF) * 114) / 1000

/** Black text on the dark terminal, or white on a white bar, moves away from the colour behind it. */
internal fun readable(text: Int, behind: Int): Int {
    if (abs(brightness(text) - brightness(behind)) >= MIN_DIFFERENCE) return text
    val target = if (brightness(behind) < 128) 0xFF else 0
    fun mix(shift: Int): Int = (((text shr shift and 0xFF) + target) / 2) shl shift
    return mix(16) or mix(8) or mix(0)
}
