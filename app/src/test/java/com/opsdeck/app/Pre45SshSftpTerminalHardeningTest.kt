package com.opsdeck.app

import com.opsdeck.app.model.SftpClient
import com.opsdeck.app.model.SshEngine
import com.opsdeck.app.model.TerminalEmulator
import com.opsdeck.app.model.render
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM regression tests for Cycle 7/10 (1.0.0-pre.45) SSH, SFTP & Terminal hardening:
 * - [SftpClient.normalizeSafeRemotePath] resolves traversal segments (`/tmp/..`, `/.`, `/a/../..`) to `/` and rejects NUL bytes.
 * - [TerminalEmulator] recovers cleanly from unterminated CSI escape sequences without swallowing subsequent text.
 * - [SshEngine.StreamingUtf8Decoder] decodes 3-byte CJK and 4-byte emoji split byte-by-byte across PTY chunks.
 */
class Pre45SshSftpTerminalHardeningTest {

    @Test
    fun sftpClient_normalizeSafeRemotePath_blocksTraversalToRootAndNullBytes() {
        assertEquals("/", SftpClient.normalizeSafeRemotePath("/."))
        assertEquals("/", SftpClient.normalizeSafeRemotePath("/.."))
        assertEquals("/", SftpClient.normalizeSafeRemotePath("/tmp/.."))
        assertEquals("/", SftpClient.normalizeSafeRemotePath("/a/b/../.."))
        assertEquals("", SftpClient.normalizeSafeRemotePath("/tmp/bad\u0000name"))
        assertEquals("/var/log/app.log", SftpClient.normalizeSafeRemotePath(" //var//tmp/../log/./app.log/ "))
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
        val decoder = SshEngine.StreamingUtf8Decoder()
        val rebuilt = StringBuilder()
        for (i in rawBytes.indices) {
            rebuilt.append(decoder.decode(rawBytes, i, 1))
        }
        rebuilt.append(decoder.flush())
        assertEquals(original, rebuilt.toString())
    }
}
