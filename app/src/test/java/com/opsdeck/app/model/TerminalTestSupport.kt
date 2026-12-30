package com.opsdeck.app.model

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.buildAnnotatedString
import com.opsdeck.app.ui.terminal.toAnnotatedString

/** The screen as one text, without the lines that left it. */
internal fun TerminalEmulator.render(): AnnotatedString = buildAnnotatedString {
    val frame = frame()
    for (i in frame.screenStart until frame.size) {
        if (i > frame.screenStart) append('\n')
        append(frame[i].toAnnotatedString())
    }
}

internal fun TerminalEmulator.screenLines(): List<String> = render().text.lines().map { it.trimEnd() }

/** The lines that left the top of the screen, oldest first. */
internal fun TerminalEmulator.savedLines(): List<String> = frame().let { frame -> (0 until frame.screenStart).map { frame[it].text } }

internal fun TerminalFrame.allText(): String = (0 until size).joinToString("\n") { this[it].text }
