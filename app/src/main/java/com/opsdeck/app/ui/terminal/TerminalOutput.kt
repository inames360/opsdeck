package com.opsdeck.app.ui.terminal

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.SuggestionChipDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.opsdeck.app.model.PersistentTerminalSession
import com.opsdeck.app.model.TerminalFrame
import com.opsdeck.app.model.TerminalLine
import com.opsdeck.app.ui.theme.AppColors
import com.opsdeck.app.ui.theme.DarkAppPalette
import kotlin.math.abs
import kotlin.math.ceil

/**
 * The output of one tab, line by line: only visible lines are drawn, and only again when they change. The view follows
 * the output until the user scrolls away from its end.
 */
@Composable
internal fun TerminalOutput(session: PersistentTerminalSession, fontSizeSp: Int, modifier: Modifier = Modifier) {
    val frame = session.frame
    val density = LocalDensity.current
    // Whole pixels, so that the position of a line can be calculated and coloured lines leave no gap
    val lineHeightPx = with(density) { ceil((fontSizeSp + 2).sp.toPx()).toInt() }
    val textStyle = LocalTextStyle.current.merge(
        TextStyle(
            color = AppColors.terminalText,
            fontFamily = FontFamily.Monospace,
            fontSize = fontSizeSp.sp,
            lineHeight = (fontSizeSp + 2).sp,
            lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Proportional, LineHeightStyle.Trim.None)
        )
    )
    val measurer = rememberTextMeasurer()
    val cellWidthPx = remember(measurer, textStyle) { measurer.measure("0".repeat(MEASURED_CELLS), textStyle).size.width.toFloat() / MEASURED_CELLS }
    val list = remember(session) { LazyListState() }
    var viewportPx by remember { mutableIntStateOf(0) }
    val isReading by remember(session) { derivedStateOf { session.readingLine != null } }

    LaunchedEffect(frame, viewportPx, lineHeightPx, isReading) {
        if (viewportPx == 0) return@LaunchedEffect
        val reading = session.readingLine
        if (reading == null) {
            val position = followPositionPx(frame, viewportPx, lineHeightPx)
            list.scrollToItem(position / lineHeightPx, position % lineHeightPx)
        } else {
            // The list finds a line again only near its old place, and lines may have been dropped before it
            val index = (reading - frame.firstLine).coerceIn(0L, frame.size - 1L).toInt()
            if (!list.isScrollInProgress && list.firstVisibleItemIndex != index) list.scrollToItem(index, list.firstVisibleItemScrollOffset)
        }
    }

    Box(modifier = modifier.background(AppColors.terminalSurface)) {
        LazyColumn(
            state = list,
            modifier = Modifier
                .fillMaxSize()
                .onSizeChanged { viewportPx = it.height }
                .nestedScroll(remember(session, list, viewportPx, lineHeightPx) { ReadingPlace(session, list, viewportPx, lineHeightPx) })
                .horizontalScroll(rememberScrollState())
                .width(with(density) { (frame.columns * cellWidthPx).toDp() })
        ) {
            items(count = frame.size, key = { frame.firstLine + it }) { index ->
                TerminalLineText(line = frame[index], style = textStyle, heightPx = lineHeightPx)
            }
        }
        if (isReading) {
            SuggestionChip(
                onClick = { session.followOutput() },
                label = { Text("Jump to end", fontSize = 12.sp) },
                colors = SuggestionChipDefaults.suggestionChipColors(
                    containerColor = DarkAppPalette.surfaceVariant,
                    labelColor = DarkAppPalette.primary
                ),
                modifier = Modifier.align(Alignment.BottomEnd).padding(8.dp)
            )
        }
    }
}

@Composable
private fun TerminalLineText(line: TerminalLine, style: TextStyle, heightPx: Int) {
    val text = remember(line) { line.toAnnotatedString() }
    Text(
        text = text,
        style = style,
        softWrap = false,
        maxLines = 1,
        overflow = TextOverflow.Visible,
        modifier = Modifier.height(with(LocalDensity.current) { heightPx.toDp() })
    )
}

/** Notes where the user stops scrolling. Scrolling by the app itself does not come here. */
private class ReadingPlace(
    private val session: PersistentTerminalSession,
    private val list: LazyListState,
    private val viewportPx: Int,
    private val lineHeightPx: Int
) : NestedScrollConnection {
    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
        if (consumed.y != 0f) {
            val position = list.firstVisibleItemIndex * lineHeightPx + list.firstVisibleItemScrollOffset
            session.readingLine = readingLineAt(session.frame, position, viewportPx, lineHeightPx)
        }
        return Offset.Zero
    }
}

private const val MEASURED_CELLS = 40

/**
 * Pixels above the view while it follows the output: the line with the cursor is the last one that shows, or the screen
 * starts at the top when the cursor is further up. Empty rows below the cursor stay out of sight.
 */
internal fun followPositionPx(frame: TerminalFrame, viewportPx: Int, lineHeightPx: Int): Int {
    val cursorAtBottom = (frame.cursorLine + 1) * lineHeightPx - viewportPx
    return maxOf(frame.screenStart * lineHeightPx, cursorAtBottom).coerceIn(0, lastPositionPx(frame, viewportPx, lineHeightPx))
}

private fun lastPositionPx(frame: TerminalFrame, viewportPx: Int, lineHeightPx: Int): Int =
    (frame.size * lineHeightPx - viewportPx).coerceAtLeast(0)

/** The number of the line to stay at after the user scrolled to [positionPx], or null to follow the output. */
internal fun readingLineAt(frame: TerminalFrame, positionPx: Int, viewportPx: Int, lineHeightPx: Int): Long? {
    val tolerance = lineHeightPx / 2
    val isWhereOutputIs = abs(positionPx - followPositionPx(frame, viewportPx, lineHeightPx)) <= tolerance
    // In a program such as htop the end is a place like any other: the keys at the bottom, away from the cursor
    val isAtEnd = !frame.isAlternateScreen && positionPx >= lastPositionPx(frame, viewportPx, lineHeightPx) - tolerance
    return if (isWhereOutputIs || isAtEnd) null else frame.firstLine + positionPx / lineHeightPx
}
