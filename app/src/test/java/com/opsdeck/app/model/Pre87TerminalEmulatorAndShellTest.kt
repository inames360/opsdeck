package com.opsdeck.app.model

import com.opsdeck.app.domain.HostStartupCommandPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Pre87TerminalEmulatorAndShellTest {

    @Test
    fun streamingUtf8Decoder_handlesSplitMultiByteCjkBoxDrawingAndEmoji() {
        val sample = "中文─┌🚀OK"
        val raw = sample.toByteArray(Charsets.UTF_8)

        val decoder = SshEngine.StreamingUtf8Decoder()
        val out = StringBuilder()
        // Feed 1 byte at a time to split every multi-byte UTF-8 sequence across read chunks.
        for (i in raw.indices) {
            out.append(decoder.decode(raw, i, 1))
        }
        out.append(decoder.flush())

        assertEquals(sample, out.toString())
        assertFalse(out.toString().contains('\uFFFD'))
    }

    @Test
    fun streamingUtf8Decoder_resetDiscardsPartialSequence() {
        val decoder = SshEngine.StreamingUtf8Decoder()
        val emojiBytes = "🚀".toByteArray(Charsets.UTF_8)
        assertEquals("", decoder.decode(emojiBytes, 0, 2))
        decoder.reset()
        assertEquals("OK", decoder.decode("OK".toByteArray(Charsets.UTF_8), 0, 2) + decoder.flush())
    }

    @Test
    fun terminalEmulator_clampsExtremeDimensionsAndHandlesControlSequences() {
        val emu = TerminalEmulator(80, 24)
        emu.resize(5, 1)
        assertEquals(20, emu.columns)
        assertEquals(2, emu.rows)

        emu.resize(500, 300)
        assertEquals(240, emu.columns)
        assertEquals(120, emu.rows)

        emu.resize(80, 24)
        emu.append("hello\rworld\nnext")
        val rendered = emu.render().text
        assertTrue(rendered.contains("world"))
        assertTrue(rendered.contains("next"))
    }

    @Test
    fun sshInteractiveShellController_clampsPtySizeBounds() {
        assertEquals(40 to 12, SshInteractiveShellController.clampPtySize(10, 4))
        assertEquals(240 to 80, SshInteractiveShellController.clampPtySize(400, 200))
        assertEquals(100 to 30, SshInteractiveShellController.clampPtySize(100, 30))
    }

    @Test
    fun hostStartupCommandPolicy_sanitizesNewlinesAndControlChars() {
        val sanitized = HostStartupCommandPolicy.sanitizeCommand("tmux new -A -s main\nrm -rf /tmp\u0007")
        assertFalse(sanitized.contains('\n'))
        assertFalse(sanitized.contains('\r'))
        assertFalse(sanitized.contains('\u0007'))
        assertEquals("tmux new -A -s main rm -rf /tmp", sanitized)

        val updated = HostStartupCommandPolicy.updateForHost(
            emptyMap(),
            "edge-1",
            "htop\r\n"
        )
        assertEquals("htop", updated["edge-1"])
    }
}
