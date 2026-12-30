package com.opsdeck.app

import com.opsdeck.app.model.RemoteFiles
import com.opsdeck.app.model.StreamingUtf8Decoder
import com.opsdeck.app.model.TerminalEmulator
import com.opsdeck.app.model.render
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM regression tests for Cycle 7/10 (1.0.0-pre.45) SSH, SFTP & Terminal hardening:
 * - [RemoteFiles.normalizeSafeRemotePath] resolves traversal segments (`/tmp/..`, `/.`, `/a/../..`) to `/` and rejects NUL bytes.
 * - [TerminalEmulator] recovers cleanly from unterminated CSI escape sequences without swallowing subsequent text.
 * - [StreamingUtf8Decoder] decodes 3-byte CJK and 4-byte emoji split byte-by-byte across PTY chunks.
 */
class Pre45SshSftpTerminalHardeningTest {

    @Test
    fun sftpClient_normalizeSafeRemotePath_blocksTraversalToRootAndNullBytes() {
        assertEquals("/", RemoteFiles.normalizeSafeRemotePath("/."))
        assertEquals("/", RemoteFiles.normalizeSafeRemotePath("/.."))
        assertEquals("/", RemoteFiles.normalizeSafeRemotePath("/tmp/.."))
        assertEquals("/", RemoteFiles.normalizeSafeRemotePath("/a/b/../.."))
        assertEquals("", RemoteFiles.normalizeSafeRemotePath("/tmp/bad\u0000name"))
        assertEquals("/var/log/app.log", RemoteFiles.normalizeSafeRemotePath(" //var//tmp/../log/./app.log/ "))
    }

    @Test
    fun terminalEmulator_recoversFromUnterminatedCsiSequence() {
        val term = TerminalEmulator(columns = 40, rows = 4)
        val runawayCsi = "\u001B[" + "1;".repeat(200)
        term.append(runawayCsi + "RECOVERED")
        val text = term.render().text
        assertTrue("Terminal must recover from unterminated CSI and render subsequent text: $text", text.contains("RECOVERED"))
    }

    @Test
    fun streamingUtf8Decoder_handlesByteByByteSplitCjkAndEmoji() {
        val original = "你好 OpsDeck 🚀✅"
        val rawBytes = original.toByteArray(Charsets.UTF_8)
        val decoder = StreamingUtf8Decoder()
        val rebuilt = StringBuilder()
        for (i in rawBytes.indices) {
            rebuilt.append(decoder.decode(rawBytes, i, 1))
        }
        rebuilt.append(decoder.flush())
        assertEquals(original, rebuilt.toString())
    }
}
