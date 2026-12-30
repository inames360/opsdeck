package com.opsdeck.app

import com.opsdeck.app.model.LogRedactor
import com.opsdeck.app.model.RemoteFiles
import com.opsdeck.app.model.SshQuickConnectParser
import com.opsdeck.app.model.SshStreamExecutor
import com.opsdeck.app.model.StreamingUtf8Decoder
import com.opsdeck.app.model.TerminalEmulator
import com.opsdeck.app.model.render
import com.opsdeck.app.ui.components.SftpPathHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream

/**
 * Pure-JVM regression tests for 1.0.0-pre.62 (Cycle 9/10):
 * Output / Input II — SSH Terminal I/O, SFTP File Transfer & Diagnostic Output.
 */
class Pre62TerminalAndSftpIoHardeningTest {

    @Test
    fun streamingUtf8Decoder_handlesSplitMultiByteAndTerminalClearResetsParserState() {
        val original = "OK 🚀 中文測試"
        val utf8 = original.toByteArray(Charsets.UTF_8)
        val decoder = StreamingUtf8Decoder()
        val rebuilt = StringBuilder()
        // Feed 1 byte at a time so every multi-byte UTF-8 codepoint is split across chunks
        for (b in utf8) {
            rebuilt.append(decoder.decode(byteArrayOf(b), 0, 1))
        }
        rebuilt.append(decoder.flush())
        assertEquals(original, rebuilt.toString())

        val term = TerminalEmulator(columns = 40, rows = 6)
        // Leave parser stuck mid-OSC sequence before clear()
        term.append("\u001B]0;unterminated-title")
        term.clear()
        term.append("fresh-line")
        val rendered = term.render().text
        assertTrue("clear() must reset mid-OSC state so fresh output renders", rendered.startsWith("fresh-line"))
    }

    @Test
    fun sshStreamExecutor_readStreamBounded_truncatesRunawayOutputSafely() {
        val payload = "A".repeat(4096).toByteArray(Charsets.UTF_8)
        val out = SshStreamExecutor.readStreamBounded(
            stream = ByteArrayInputStream(payload),
            maxChars = 128
        )
        assertTrue(out.startsWith("A".repeat(128)))
        assertTrue(out.endsWith("[Output truncated]"))
        assertTrue(out.length < 200)
    }

    @Test
    fun sftpPathHelper_validatesEntryNamesAndNormalizesNullBytePaths() {
        assertFalse(SftpPathHelper.isValidEntryName(""))
        assertFalse(SftpPathHelper.isValidEntryName("   "))
        assertFalse(SftpPathHelper.isValidEntryName("."))
        assertFalse(SftpPathHelper.isValidEntryName(".."))
        assertFalse(SftpPathHelper.isValidEntryName("../etc"))
        assertFalse(SftpPathHelper.isValidEntryName("sub/dir"))
        assertFalse(SftpPathHelper.isValidEntryName("sub\\dir"))
        assertFalse(SftpPathHelper.isValidEntryName("bad\u0000name"))
        assertTrue(SftpPathHelper.isValidEntryName("config.yaml"))
        assertTrue(SftpPathHelper.isValidEntryName("my_folder-01"))

        assertEquals("", RemoteFiles.normalizeSafeRemotePath("/etc/xray\u0000/bad"))
        assertEquals("/etc/xray", RemoteFiles.normalizeSafeRemotePath("/etc//foo/../xray/"))
    }

    @Test
    fun sshQuickConnectParser_rejectsShellMetacharactersAndLeadingHyphens() {
        assertNull(SshQuickConnectParser.parse("ssh root@198.51.100.1;whoami"))
        assertNull(SshQuickConnectParser.parse("ssh user|id@198.51.100.1"))
        assertNull(SshQuickConnectParser.parse("ssh root@-badhost"))
        assertNull(SshQuickConnectParser.parse("ssh -l -oProxyCommand=x 198.51.100.1"))

        val ok = SshQuickConnectParser.parse("ssh admin@198.51.100.25 -p 2222")
        assertNotNull(ok)
        assertEquals("admin", ok?.user)
        assertEquals("198.51.100.25", ok?.host)
        assertEquals(2222, ok?.port)
    }

    @Test
    fun logRedactor_scrubsPassphrases() {
        val raw = "passphrase=my-secret-phrase {\"passphrase\":\"top-secret\"}"
        val scrubbed = LogRedactor.redact(raw)
        assertFalse(scrubbed.contains("my-secret-phrase"))
        assertFalse(scrubbed.contains("top-secret"))
    }
}
